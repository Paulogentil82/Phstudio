package com.example.raw

import com.example.lut.ColorSpaceConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Deterministic, scene-linear high-bit-depth RAW development engine for PH Studio 1.3.
 *
 * Processing pipeline (strictly high-precision 32-bit float — zero premature 8-bit quantization):
 * 1. LinearizationTable (if present in DNG)
 * 2. Per-channel Black Level subtraction (with optional user fine offset) & White Level normalization
 *    (preserving full headroom above 1.0f for highlight recovery!)
 * 3. Hot/defective pixel filtering (Bayer CFA only)
 * 4. Camera-space RAW White Balance multipliers (As Shot, Auto, Presets, Kelvin+Tint, or RAW Eyedropper)
 * 5. Demosaicing (Bilinear / Malvar-He-Cutler / Directional AHD) — skipped for Linear DNG!
 * 6. Highlight Reconstruction (distinguishing recoverable unclipped highlights, partially clipped 1-2
 *    channel highlights, and fully clipped 3-channel white)
 * 7. Camera RGB -> Selected Scene-Linear Working Color Space (ProPhoto / P3 / Adobe RGB / Linear sRGB)
 * 8. Scene-linear RAW Exposure Compensation (`2^EV`)
 * 9. Scene-linear RAW Noise Reduction (luma + chroma edge-preserving smoothing)
 * 10. Working Color Space -> Linear sRGB -> PH Studio Camera Profile + Smooth Highlight-Preserving
 *     Tone Mapping -> Display-referred Float sRGB [0..1]
 * 11. ActiveArea / DefaultCrop & Orientation applied directly in float precision.
 */
object RawProcessingEngine {

    /**
     * Suspends on [Dispatchers.Default] and develops [frame] into a display-referred float RGB buffer
     * ready for [com.example.imageprocessing.ImageProcessingEngine.processFloatBuffer] or 16-bit export.
     */
    suspend fun develop(
        frame: RawDecodedFrame,
        settings: RawDevelopmentSettings,
        forFastInteractivePreview: Boolean = false,
        maxLongEdge: Int? = null,
        preserveExtendedHdrHeadroom: Boolean = false,
        onProgress: ((Float) -> Unit)? = null
    ): FloatRgbBuffer = withContext(Dispatchers.Default) {
        developSync(
            frame = frame,
            settings = settings,
            forFastInteractivePreview = forFastInteractivePreview,
            maxLongEdge = maxLongEdge,
            preserveExtendedHdrHeadroom = preserveExtendedHdrHeadroom,
            checkCancellation = { coroutineContext.ensureActive() },
            onProgress = onProgress
        )
    }

    /**
     * Synchronous development entrypoint for deterministic tests and export orchestration.
     *
     * When [preserveExtendedHdrHeadroom] is `true`, Stage 10 preserves true unbounded scene-linear
     * float values (`> 1.0f`) in [settings.workingColorSpace] without compressing or clamping into
     * display-referred SDR `[0..1]`, enabling genuine HDR RAW development in PH Studio 1.7.
     * Legacy SDR projects leave [preserveExtendedHdrHeadroom] = `false` for bit-exact parity.
     */
    fun developSync(
        frame: RawDecodedFrame,
        settings: RawDevelopmentSettings,
        forFastInteractivePreview: Boolean = false,
        maxLongEdge: Int? = null,
        preserveExtendedHdrHeadroom: Boolean = false,
        checkCancellation: () -> Unit = {},
        onProgress: ((Float) -> Unit)? = null
    ): FloatRgbBuffer {
        checkCancellation()
        onProgress?.invoke(0.05f)

        val meta = frame.metadata
        val w = frame.width
        val h = frame.height
        val linTable = frame.linearizationTable

        // Compute per-channel black & white levels (0=R, 1=G, 2=B)
        val blR = blackLevelForChannel(meta, 0) + settings.blackLevelOffset
        val blG = blackLevelForChannel(meta, 1) + settings.blackLevelOffset
        val blB = blackLevelForChannel(meta, 2) + settings.blackLevelOffset

        val wlR = whiteLevelForChannel(meta, 0, frame.bitDepth)
        val wlG = whiteLevelForChannel(meta, 1, frame.bitDepth)
        val wlB = whiteLevelForChannel(meta, 2, frame.bitDepth)

        val invSpanR = 1f / (wlR - blR).coerceAtLeast(1f)
        val invSpanG = 1f / (wlG - blG).coerceAtLeast(1f)
        val invSpanB = 1f / (wlB - blB).coerceAtLeast(1f)

        // Stage 1–5: Normalize + White Balance + Demosaic (or unpack Linear DNG directly)
        val autoNeutral = if (settings.whiteBalanceMode == RawWhiteBalanceMode.AUTO) {
            estimateAutoWbNeutral(frame, blR, blG, blB, invSpanR, invSpanG, invSpanB)
        } else null

        val wbGains = RawColorScience.computeCameraWbMultipliers(meta, settings, autoNeutral)
        val wbR = wbGains[0]
        val wbG = wbGains[1]
        val wbB = wbGains[2]

        // Effective sensor clip limits in balanced camera space (for truthful highlight reconstruction)
        val clipLimitR = wbR
        val clipLimitG = wbG
        val clipLimitB = wbB

        val linearBuffer: FloatRgbBuffer = if (frame.isLinearRgb) {
            // Linear DNG: already 3-channel RGB — NEVER demosaic!
            val buf = FloatRgbBuffer.allocate(
                width = w,
                height = h,
                sourceBitDepth = frame.bitDepth,
                isSceneLinear = true,
                workingColorSpace = settings.workingColorSpace
            )
            val src = frame.samples
            val count = w * h
            for (i in 0 until count) {
                if ((i and 65535) == 0) checkCancellation()
                val base = i * 3
                val rawR = applyLinTable(src[base], linTable)
                val rawG = applyLinTable(src[base + 1], linTable)
                val rawB = applyLinTable(src[base + 2], linTable)

                buf.r[i] = max(0f, (rawR - blR) * invSpanR) * wbR
                buf.g[i] = max(0f, (rawG - blG) * invSpanG) * wbG
                buf.b[i] = max(0f, (rawB - blB) * invSpanB) * wbB
            }
            onProgress?.invoke(0.40f)
            buf
        } else {
            // Bayer CFA RAW: normalize, suppress hot pixels, apply WB on sensor plane, then demosaic
            val count = w * h
            val cfa = FloatArray(count)
            val src = frame.samples
            val pat = frame.bayerPattern
            for (y in 0 until h) {
                if ((y and 63) == 0) checkCancellation()
                val rowOff = y * w
                for (x in 0 until w) {
                    val idx = rowOff + x
                    val rawSample = applyLinTable(src[idx], linTable)
                    val ch = pat.channelAt(x, y)
                    cfa[idx] = when (ch) {
                        0 -> max(0f, (rawSample - blR) * invSpanR) * wbR
                        2 -> max(0f, (rawSample - blB) * invSpanB) * wbB
                        else -> max(0f, (rawSample - blG) * invSpanG) * wbG
                    }
                }
            }
            onProgress?.invoke(0.20f)

            if (!forFastInteractivePreview) {
                RawDemosaicing.suppressHotPixels(cfa, w, h)
            }

            val demosaicMethod = if (forFastInteractivePreview) {
                RawDemosaicMethod.BILINEAR_FAST
            } else {
                settings.demosaicMethod
            }

            val demosaiced = RawDemosaicing.demosaic(
                cfa = cfa,
                width = w,
                height = h,
                pattern = pat,
                method = demosaicMethod,
                sourceBitDepth = frame.bitDepth,
                checkCancellation = checkCancellation
            )
            onProgress?.invoke(0.45f)
            demosaiced
        }

        checkCancellation()

        // Stage 6: Highlight Reconstruction in balanced camera space (before matrix & tone map)
        if (settings.highlightRecoveryMode != RawHighlightRecoveryMode.OFF && settings.highlightRecovery > 0.5f) {
            applyHighlightReconstruction(
                buf = linearBuffer,
                clipR = clipLimitR,
                clipG = clipLimitG,
                clipB = clipLimitB,
                strength = (settings.highlightRecovery / 100f).coerceIn(0f, 1f),
                mode = settings.highlightRecoveryMode,
                checkCancellation = checkCancellation
            )
        }
        onProgress?.invoke(0.55f)

        // Stage 7 & 8: Camera RGB -> Scene-Linear Working Space + Linear Exposure (2^EV)
        val effectiveKelvin = when (settings.whiteBalanceMode) {
            RawWhiteBalanceMode.AS_SHOT -> meta.asShotKelvin
            RawWhiteBalanceMode.CUSTOM, RawWhiteBalanceMode.AUTO -> settings.kelvin
            else -> settings.whiteBalanceMode.presetKelvin ?: settings.kelvin
        }
        val camToWorking = RawColorScience.buildCameraToWorkingMatrix(
            metadata = meta,
            effectiveKelvin = effectiveKelvin,
            workingColorSpace = settings.workingColorSpace
        )
        val expGain = 2.0.pow(settings.exposureEv.coerceIn(-5f, 5f).toDouble()).toFloat()
        val rgb = FloatArray(3)
        val pixelCount = linearBuffer.pixelCount

        for (i in 0 until pixelCount) {
            if ((i and 65535) == 0) checkCancellation()
            ColorSpaceConverter.applyMatrix3x3(
                linearBuffer.r[i],
                linearBuffer.g[i],
                linearBuffer.b[i],
                camToWorking,
                rgb
            )
            // Keep scene-linear headroom > 1.0f intact! Only clamp negative out-of-gamut noise.
            linearBuffer.r[i] = max(0f, rgb[0] * expGain)
            linearBuffer.g[i] = max(0f, rgb[1] * expGain)
            linearBuffer.b[i] = max(0f, rgb[2] * expGain)
        }
        onProgress?.invoke(0.70f)

        // Stage 9: Scene-Linear RAW Noise Reduction (before nonlinear tone mapping)
        val lumaNr = (settings.rawLuminanceNoiseReduction / 100f).coerceIn(0f, 1f)
        val chromaNr = (settings.rawColorNoiseReduction / 100f).coerceIn(0f, 1f)
        if (!forFastInteractivePreview && (lumaNr > 0.01f || chromaNr > 0.01f)) {
            applyLinearRawNoiseReduction(linearBuffer, lumaNr, chromaNr, checkCancellation)
        }
        onProgress?.invoke(0.80f)

        // Stage 10:
        // - Standard SDR path: Working Color Space -> Linear sRGB -> PH Camera Profile + Tone Mapping -> Display Float sRGB [0..1]
        // - Extended HDR path (PH Studio 1.7): keep true scene-linear unbounded values (> 1.0f) in workingColorSpace!
        if (!preserveExtendedHdrHeadroom) {
            for (i in 0 until pixelCount) {
                if ((i and 65535) == 0) checkCancellation()
                rgb[0] = linearBuffer.r[i]
                rgb[1] = linearBuffer.g[i]
                rgb[2] = linearBuffer.b[i]
                RawColorScience.workingLinearToSrgbLinear(rgb, settings.workingColorSpace)
                RawColorScience.applyCameraProfileAndToneMap(rgb, settings.cameraProfile, settings.toneMappingMode)
                linearBuffer.r[i] = rgb[0]
                linearBuffer.g[i] = rgb[1]
                linearBuffer.b[i] = rgb[2]
            }
        }

        // Stage 11: Apply DNG ActiveArea / DefaultCrop, Orientation, and optional preview resize in float precision
        var result = applyDngCrop(linearBuffer, meta)
        result = result.applyOrientation(meta.orientation)
        if (maxLongEdge != null && maxLongEdge > 0) {
            result = result.downsampleToMaxEdge(maxLongEdge)
        }
        onProgress?.invoke(1.0f)
        return result
    }

    /**
     * Samples a 7x7 region directly from unpacked sensor samples to compute true camera-space
     * RAW White Balance multipliers (R/G/B gains) for the RAW eyedropper tool.
     */
    fun sampleRawWhiteBalanceMultipliers(
        frame: RawDecodedFrame,
        normalizedX: Float,
        normalizedY: Float
    ): FloatArray {
        val meta = frame.metadata
        val w = frame.width
        val h = frame.height
        val cx = (normalizedX.coerceIn(0f, 1f) * (w - 1)).toInt()
        val cy = (normalizedY.coerceIn(0f, 1f) * (h - 1)).toInt()

        val blR = blackLevelForChannel(meta, 0)
        val blG = blackLevelForChannel(meta, 1)
        val blB = blackLevelForChannel(meta, 2)
        val invR = 1f / (whiteLevelForChannel(meta, 0, frame.bitDepth) - blR).coerceAtLeast(1f)
        val invG = 1f / (whiteLevelForChannel(meta, 1, frame.bitDepth) - blG).coerceAtLeast(1f)
        val invB = 1f / (whiteLevelForChannel(meta, 2, frame.bitDepth) - blB).coerceAtLeast(1f)

        var sumR = 0.0; var cntR = 0
        var sumG = 0.0; var cntG = 0
        var sumB = 0.0; var cntB = 0

        for (dy in -4..4) {
            val y = (cy + dy).coerceIn(0, h - 1)
            for (dx in -4..4) {
                val x = (cx + dx).coerceIn(0, w - 1)
                if (frame.isLinearRgb) {
                    val base = (y * w + x) * 3
                    sumR += max(0f, (applyLinTable(frame.samples[base], frame.linearizationTable) - blR) * invR)
                    sumG += max(0f, (applyLinTable(frame.samples[base + 1], frame.linearizationTable) - blG) * invG)
                    sumB += max(0f, (applyLinTable(frame.samples[base + 2], frame.linearizationTable) - blB) * invB)
                    cntR++; cntG++; cntB++
                } else {
                    val v = applyLinTable(frame.samples[y * w + x], frame.linearizationTable)
                    when (frame.bayerPattern.channelAt(x, y)) {
                        0 -> { sumR += max(0f, (v - blR) * invR); cntR++ }
                        2 -> { sumB += max(0f, (v - blB) * invB); cntB++ }
                        else -> { sumG += max(0f, (v - blG) * invG); cntG++ }
                    }
                }
            }
        }

        val avgR = (if (cntR > 0) sumR / cntR else 0.5).toFloat().coerceAtLeast(1e-4f)
        val avgG = (if (cntG > 0) sumG / cntG else 0.5).toFloat().coerceAtLeast(1e-4f)
        val avgB = (if (cntB > 0) sumB / cntB else 0.5).toFloat().coerceAtLeast(1e-4f)

        return floatArrayOf(
            (avgG / avgR).coerceIn(0.25f, 6f),
            1.0f,
            (avgG / avgB).coerceIn(0.25f, 6f)
        )
    }

    /**
     * Truthful highlight reconstruction in white-balanced camera space:
     * - Unclipped pixels (all channels below sensor clip): untouched (full raw headroom preserved).
     * - Partially clipped pixels (1 or 2 channels clipped): reconstructs clipped channels from
     *   unclipped channel ratios ([RawHighlightRecoveryMode.COLOR_RECONSTRUCT]) or softly desaturates
     *   toward the luminance ceiling ([RawHighlightRecoveryMode.CLIP_SAFE]) to eliminate pink/magenta casts.
     * - Fully clipped pixels (all 3 channels clipped): cleanly mapped to neutral white at the maximum
     *   clip ceiling so no artificial chroma artifact appears.
     */
    private fun applyHighlightReconstruction(
        buf: FloatRgbBuffer,
        clipR: Float,
        clipG: Float,
        clipB: Float,
        strength: Float,
        mode: RawHighlightRecoveryMode,
        checkCancellation: () -> Unit
    ) {
        val minClip = min(clipR, min(clipG, clipB))
        val threshR = clipR * 0.985f
        val threshG = clipG * 0.985f
        val threshB = clipB * 0.985f

        val rArr = buf.r
        val gArr = buf.g
        val bArr = buf.b
        val n = buf.pixelCount

        for (i in 0 until n) {
            if ((i and 65535) == 0) checkCancellation()
            val r = rArr[i]
            val g = gArr[i]
            val b = bArr[i]

            val cR = r >= threshR
            val cG = g >= threshG
            val cB = b >= threshB
            val clippedCount = (if (cR) 1 else 0) + (if (cG) 1 else 0) + (if (cB) 1 else 0)
            if (clippedCount == 0) continue

            if (clippedCount == 3) {
                // Fully clipped in all 3 sensor channels -> neutral white at balanced ceiling
                val neutralPeak = max(r, max(g, b))
                rArr[i] = r + (neutralPeak - r) * strength
                gArr[i] = g + (neutralPeak - g) * strength
                bArr[i] = b + (neutralPeak - b) * strength
            } else {
                // Partially clipped (1 or 2 channels clipped while at least 1 channel holds real detail!)
                val unclippedMax = max(
                    if (!cR) r else 0f,
                    max(if (!cG) g else 0f, if (!cB) b else 0f)
                )
                val unclippedCount = 3 - clippedCount
                val unclippedMean = (
                    (if (!cR) r else 0f) +
                        (if (!cG) g else 0f) +
                        (if (!cB) b else 0f)
                    ) / unclippedCount.coerceAtLeast(1)
                val targetLum = max(minClip, unclippedMax)
                if (mode == RawHighlightRecoveryMode.CLIP_SAFE) {
                    // Blend smoothly toward neutral luminance ceiling to prevent magenta highlight cast
                    rArr[i] = r + (min(r, targetLum) - r) * strength
                    gArr[i] = g + (min(g, targetLum) - g) * strength
                    bArr[i] = b + (min(b, targetLum) - b) * strength
                } else {
                    // COLOR_RECONSTRUCT:
                    // - If unclipped channel(s) exceed a clipped channel (e.g., G clipped at 1.0 while R/B > 1.0),
                    //   extrapolate the clipped channel upward using unclipped luminance headroom to remove magenta casts.
                    // - If a high-WB-gain channel clipped (e.g., R clipped at wbR while G/B remain unclipped below it),
                    //   smoothly compress the clipped chromatic excess toward unclipped channel detail to preserve
                    //   highlight roll-off without false neon plateaus.
                    val headroom = max(0f, unclippedMax - minClip)
                    val upwardRecon = minClip + headroom * 1.15f

                    fun reconstructClipped(valClipped: Float): Float {
                        return if (unclippedMax > valClipped) {
                            max(valClipped, upwardRecon)
                        } else {
                            // Smooth chromatic roll-off anchored to unclipped channel mean
                            val anchor = max(unclippedMean, min(valClipped, minClip))
                            anchor + (valClipped - anchor) * 0.55f
                        }
                    }

                    if (cR) rArr[i] = r + (reconstructClipped(r) - r) * strength
                    if (cG) gArr[i] = g + (reconstructClipped(g) - g) * strength
                    if (cB) bArr[i] = b + (reconstructClipped(b) - b) * strength
                }
            }
        }
    }

    /**
     * Edge-preserving 3x3 bilateral-style noise reduction in scene-linear working space,
     * operating in bounded horizontal strips (128 rows + 1-row halo) to avoid allocating
     * six full-frame working FloatArrays on high-megapixel RAW files.
     */
    private fun applyLinearRawNoiseReduction(
        buf: FloatRgbBuffer,
        lumaStrength: Float,
        chromaStrength: Float,
        checkCancellation: () -> Unit
    ) {
        val w = buf.width
        val h = buf.height
        if (w < 3 || h < 3) return

        val stripRows = min(h, 128)
        val maxBandH = min(h, stripRows + 2)
        val bandY = FloatArray(maxBandH * w)
        val bandCb = FloatArray(maxBandH * w)
        val bandCr = FloatArray(maxBandH * w)
        val outY = FloatArray(stripRows * w)
        val outCb = FloatArray(stripRows * w)
        val outCr = FloatArray(stripRows * w)

        val previousY = FloatArray(w)
        val previousCb = FloatArray(w)
        val previousCr = FloatArray(w)

        val lumaSigma = 0.015f + lumaStrength * 0.08f
        val chromaSigma = 0.04f + chromaStrength * 0.22f

        var yStart = 0
        while (yStart < h) {
            checkCancellation()
            val yEnd = min(h, yStart + stripRows)
            val srcTop = max(0, yStart - 1)
            val srcBottom = min(h, yEnd + 1)
            val bandH = srcBottom - srcTop

            // Populate Y/Cb/Cr for this bounded strip + 1-row halo
            if (yStart > 0) {
                previousY.copyInto(bandY)
                previousCb.copyInto(bandCb)
                previousCr.copyInto(bandCr)
            }
            for (by in (if (yStart == 0) 0 else 1) until bandH) {
                val srcRow = (srcTop + by) * w
                val dstRow = by * w
                for (px in 0 until w) {
                    val sIdx = srcRow + px
                    val dIdx = dstRow + px
                    val r = buf.r[sIdx]
                    val g = buf.g[sIdx]
                    val b = buf.b[sIdx]
                    val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    bandY[dIdx] = y
                    bandCb[dIdx] = b - y
                    bandCr[dIdx] = r - y
                }
            }

            val localRows = yEnd - yStart
            for (ly in 0 until localRows) {
                val py = yStart + ly
                if ((py and 63) == 0) checkCancellation()
                val by = py - srcTop
                val outRow = ly * w
                val bandRow = by * w

                if (py == 0 || py == h - 1) {
                    System.arraycopy(bandY, bandRow, outY, outRow, w)
                    System.arraycopy(bandCb, bandRow, outCb, outRow, w)
                    System.arraycopy(bandCr, bandRow, outCr, outRow, w)
                    continue
                }

                // Preserve left & right border pixels
                outY[outRow] = bandY[bandRow]
                outCb[outRow] = bandCb[bandRow]
                outCr[outRow] = bandCr[bandRow]
                outY[outRow + w - 1] = bandY[bandRow + w - 1]
                outCb[outRow + w - 1] = bandCb[bandRow + w - 1]
                outCr[outRow + w - 1] = bandCr[bandRow + w - 1]

                for (px in 1 until w - 1) {
                    val bIdx = bandRow + px
                    val yc = bandY[bIdx]
                    val cbc = bandCb[bIdx]
                    val crc = bandCr[bIdx]

                    var sumY = 0f; var wSumY = 0f
                    var sumCb = 0f; var sumCr = 0f; var wSumC = 0f

                    for (dy in -1..1) {
                        val nRow = (by + dy) * w
                        for (dx in -1..1) {
                            val nIdx = nRow + (px + dx)
                            val ny = bandY[nIdx]
                            val diffY = abs(ny - yc)

                            if (lumaStrength > 0.01f) {
                                val wt = 1f / (1f + (diffY / lumaSigma) * (diffY / lumaSigma))
                                sumY += ny * wt
                                wSumY += wt
                            }
                            if (chromaStrength > 0.01f) {
                                val wtC = 1f / (1f + (diffY / chromaSigma) * (diffY / chromaSigma))
                                sumCb += bandCb[nIdx] * wtC
                                sumCr += bandCr[nIdx] * wtC
                                wSumC += wtC
                            }
                        }
                    }

                    val oIdx = outRow + px
                    outY[oIdx] = if (lumaStrength > 0.01f && wSumY > 0f) {
                        val filteredY = sumY / wSumY
                        yc + (filteredY - yc) * (lumaStrength * 0.75f)
                    } else yc

                    if (chromaStrength > 0.01f && wSumC > 0f) {
                        val filteredCb = sumCb / wSumC
                        val filteredCr = sumCr / wSumC
                        outCb[oIdx] = cbc + (filteredCb - cbc) * (chromaStrength * 0.85f)
                        outCr[oIdx] = crc + (filteredCr - crc) * (chromaStrength * 0.85f)
                    } else {
                        outCb[oIdx] = cbc
                        outCr[oIdx] = crc
                    }
                }
            }

            // The next strip needs the original upper halo before the filtered row replaces it.
            if (yEnd < h) {
                val lastSourceRow = (yEnd - 1 - srcTop) * w
                bandY.copyInto(previousY, 0, lastSourceRow, lastSourceRow + w)
                bandCb.copyInto(previousCb, 0, lastSourceRow, lastSourceRow + w)
                bandCr.copyInto(previousCr, 0, lastSourceRow, lastSourceRow + w)
            }

            // Write filtered strip back to buffer in-place
            for (ly in 0 until localRows) {
                val dstRow = (yStart + ly) * w
                val outRow = ly * w
                for (px in 0 until w) {
                    val oIdx = outRow + px
                    val dIdx = dstRow + px
                    val y = outY[oIdx]
                    val r = max(0f, y + outCr[oIdx])
                    val b = max(0f, y + outCb[oIdx])
                    val g = max(0f, (y - 0.2126f * r - 0.0722f * b) / 0.7152f)
                    buf.r[dIdx] = r
                    buf.g[dIdx] = g
                    buf.b[dIdx] = b
                }
            }

            yStart = yEnd
        }
    }

    private fun estimateAutoWbNeutral(
        frame: RawDecodedFrame,
        blR: Float, blG: Float, blB: Float,
        invR: Float, invG: Float, invB: Float
    ): FloatArray {
        val w = frame.width
        val h = frame.height
        val step = max(2, min(w, h) / 64)
        var sumR = 0.0; var cntR = 0
        var sumG = 0.0; var cntG = 0
        var sumB = 0.0; var cntB = 0

        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                if (frame.isLinearRgb) {
                    val base = (y * w + x) * 3
                    val r = max(0f, (applyLinTable(frame.samples[base], frame.linearizationTable) - blR) * invR)
                    val g = max(0f, (applyLinTable(frame.samples[base + 1], frame.linearizationTable) - blG) * invG)
                    val b = max(0f, (applyLinTable(frame.samples[base + 2], frame.linearizationTable) - blB) * invB)
                    if (g in 0.04f..0.92f) {
                        sumR += r; sumG += g; sumB += b
                        cntR++; cntG++; cntB++
                    }
                } else {
                    val v = applyLinTable(frame.samples[y * w + x], frame.linearizationTable)
                    when (frame.bayerPattern.channelAt(x, y)) {
                        0 -> {
                            val r = max(0f, (v - blR) * invR)
                            if (r in 0.02f..0.92f) { sumR += r; cntR++ }
                        }
                        2 -> {
                            val b = max(0f, (v - blB) * invB)
                            if (b in 0.02f..0.92f) { sumB += b; cntB++ }
                        }
                        else -> {
                            val g = max(0f, (v - blG) * invG)
                            if (g in 0.02f..0.92f) { sumG += g; cntG++ }
                        }
                    }
                }
                x += step
            }
            y += step
        }

        val mr = (if (cntR > 0) sumR / cntR else 0.5).toFloat().coerceAtLeast(1e-4f)
        val mg = (if (cntG > 0) sumG / cntG else 0.5).toFloat().coerceAtLeast(1e-4f)
        val mb = (if (cntB > 0) sumB / cntB else 0.5).toFloat().coerceAtLeast(1e-4f)
        return floatArrayOf(mr / mg, 1.0f, mb / mg)
    }

    private fun applyDngCrop(buf: FloatRgbBuffer, meta: RawImageMetadata): FloatRgbBuffer {
        var left = 0
        var top = 0
        var cropW = buf.width
        var cropH = buf.height

        if (meta.activeArea.size == 4) {
            val aaTop = meta.activeArea[0].coerceIn(0, buf.height - 1)
            val aaLeft = meta.activeArea[1].coerceIn(0, buf.width - 1)
            val aaBottom = meta.activeArea[2].coerceIn(aaTop + 1, buf.height)
            val aaRight = meta.activeArea[3].coerceIn(aaLeft + 1, buf.width)
            left = aaLeft
            top = aaTop
            cropW = aaRight - aaLeft
            cropH = aaBottom - aaTop
        }
        if (meta.defaultCropOrigin.size >= 2 && meta.defaultCropSize.size >= 2) {
            val ox = meta.defaultCropOrigin[0].toInt().coerceAtLeast(0)
            val oy = meta.defaultCropOrigin[1].toInt().coerceAtLeast(0)
            val cw = meta.defaultCropSize[0].toInt().coerceAtLeast(1)
            val ch = meta.defaultCropSize[1].toInt().coerceAtLeast(1)
            left = (left + ox).coerceIn(0, buf.width - 1)
            top = (top + oy).coerceIn(0, buf.height - 1)
            cropW = cw.coerceIn(1, buf.width - left)
            cropH = ch.coerceIn(1, buf.height - top)
        }
        return if (left == 0 && top == 0 && cropW == buf.width && cropH == buf.height) {
            buf
        } else {
            buf.cropRegion(left, top, cropW, cropH)
        }
    }

    private inline fun applyLinTable(sample: Int, linTable: IntArray?): Float {
        if (linTable == null) return sample.toFloat()
        val idx = sample.coerceIn(0, linTable.lastIndex)
        return linTable[idx].toFloat()
    }

    private fun blackLevelForChannel(meta: RawImageMetadata, channel: Int): Float {
        val bl = meta.blackLevels
        if (bl.isEmpty()) return 0f
        if (bl.size == 1) return bl[0]
        if (bl.size == 3) return bl[channel.coerceIn(0, 2)]
        // 4-element 2x2 Bayer black level array mapped by pattern
        if (bl.size >= 4 && !meta.isLinearDng) {
            return when (meta.bayerPattern) {
                BayerPattern.RGGB -> when (channel) {
                    0 -> bl[0]
                    2 -> bl[3]
                    else -> (bl[1] + bl[2]) * 0.5f
                }
                BayerPattern.BGGR -> when (channel) {
                    2 -> bl[0]
                    0 -> bl[3]
                    else -> (bl[1] + bl[2]) * 0.5f
                }
                BayerPattern.GRBG -> when (channel) {
                    0 -> bl[1]
                    2 -> bl[2]
                    else -> (bl[0] + bl[3]) * 0.5f
                }
                BayerPattern.GBRG -> when (channel) {
                    2 -> bl[1]
                    0 -> bl[2]
                    else -> (bl[0] + bl[3]) * 0.5f
                }
                BayerPattern.NONE_LINEAR -> bl[channel.coerceIn(0, 2)]
            }
        }
        return bl[0]
    }

    private fun whiteLevelForChannel(meta: RawImageMetadata, channel: Int, bitDepth: Int): Float {
        val fallback = ((1 shl bitDepth.coerceIn(8, 16)) - 1).toFloat()
        val wl = meta.whiteLevels
        if (wl.isEmpty()) return fallback
        if (wl.size == 1) return wl[0].coerceAtLeast(1f)
        return wl[channel.coerceIn(0, wl.lastIndex)].coerceAtLeast(1f)
    }
}
