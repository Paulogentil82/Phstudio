package com.example.hdr

import android.graphics.Bitmap
import android.graphics.Color
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.GamutMappingIntent
import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrLutPolicy
import com.example.domain.model.HdrPreviewMode
import com.example.domain.model.HdrProcessingMode
import com.example.domain.model.HdrTransferFunction
import com.example.domain.model.MaskOverlayMode
import com.example.domain.model.OpticalResamplingQuality
import com.example.domain.model.ParsedCubeLut
import com.example.imageprocessing.ImageProcessingEngine
import com.example.lut.LutProcessingEngine
import com.example.optics.OpticalCorrectionEngine
import com.example.optics.OpticalVignetteProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Complete result of a non-destructive PH Studio 1.7 HDR render pass.
 *
 * Always delivers BOTH the extended-range linear [hdrLinearBuffer] AND the tone-mapped
 * [sdrLinearBuffer] / [sdrBitmap] + freshly regenerated [regeneratedGainMap] aligned to the
 * final output dimensions — NEVER attaching a stale original gain map!
 */
data class HdrRenderResult(
    val hdrLinearBuffer: HdrImageBuffer,
    val sdrLinearBuffer: HdrImageBuffer,
    val sdrBitmap: Bitmap,
    val previewBitmap: Bitmap,
    val regeneratedGainMap: DecodedGainMap?,
    val histogram: HdrHistogramData,
    val softProofingStats: SoftProofingStats?
)

/**
 * Non-destructive extended-range HDR processing engine for PH Studio 1.7.
 *
 * Architectural guarantees:
 * 1. **Zero legacy SDR regression**: When `settings.hdr.isNeutral()` is `true`, callers keep using
 *    [ImageProcessingEngine] directly so legacy SDR projects remain bit-for-bit identical.
 * 2. **Extended float preservation (`> 1.0f`)**: Scene-linear HDR luminance from Ultra HDR gain-map
 *    reconstruction, RAW/DNG scene-linear development, or HDR Exposure Merge stays in 32-bit float
 *    without premature SDR `[0..1]` clipping through exposure, highlight recovery, optical/geometry
 *    warps (`allowExtendedRange = true`), and LUT policies.
 * 3. **Fresh gain map regeneration**: Whenever HDR mode is active and pixels/geometry change, a brand-new
 *    [DecodedGainMap] is generated from `(sdrLinearBuffer, hdrLinearBuffer)`.
 * 4. **Honest synthetic expansion separation**: Applying [HdrProcessingMode.CREATIVE_SDR_TONEMAP] to
 *    an SDR source applies a controlled synthetic highlight roll-out explicitly tagged as synthetic—
 *    never claiming native HDR capture.
 */
object HdrProcessingEngine {

    private val defaultCreativeEngine by lazy { ImageProcessingEngine() }

    suspend fun process(
        sourceLinear: HdrImageBuffer,
        settings: AdjustmentSettings,
        creativeEngine: ImageProcessingEngine? = null,
        activeLut: ParsedCubeLut? = null,
        displaySpace: HdrColorSpace = HdrColorSpace.SRGB,
        applyCropAndGeometry: Boolean = true,
        overlayMaskId: String? = null,
        overlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
        resamplingQuality: OpticalResamplingQuality = OpticalResamplingQuality.BICUBIC_REFINED,
        regenerateGainMap: Boolean = true,
        maxGainMapLongEdge: Int = 1024,
        onProgress: ((Float) -> Unit)? = null
    ): HdrRenderResult = withContext(Dispatchers.Default) {
        processSync(
            sourceLinear = sourceLinear,
            settings = settings,
            creativeEngine = creativeEngine,
            activeLut = activeLut,
            displaySpace = displaySpace,
            applyCropAndGeometry = applyCropAndGeometry,
            overlayMaskId = overlayMaskId,
            overlayMode = overlayMode,
            resamplingQuality = resamplingQuality,
            regenerateGainMap = regenerateGainMap,
            maxGainMapLongEdge = maxGainMapLongEdge,
            checkCancellation = { coroutineContext.ensureActive() },
            onProgress = onProgress
        )
    }

    fun processSync(
        sourceLinear: HdrImageBuffer,
        settings: AdjustmentSettings,
        creativeEngine: ImageProcessingEngine? = null,
        activeLut: ParsedCubeLut? = null,
        displaySpace: HdrColorSpace = HdrColorSpace.SRGB,
        applyCropAndGeometry: Boolean = true,
        overlayMaskId: String? = null,
        overlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
        resamplingQuality: OpticalResamplingQuality = OpticalResamplingQuality.BICUBIC_REFINED,
        regenerateGainMap: Boolean = true,
        maxGainMapLongEdge: Int = 1024,
        checkCancellation: () -> Unit = {},
        onProgress: ((Float) -> Unit)? = null
    ): HdrRenderResult {
        val (hdrOutputLinear, sdrOutputLinear) = renderLinear(
            sourceLinear, settings, creativeEngine, activeLut, applyCropAndGeometry,
            overlayMaskId, overlayMode, resamplingQuality, checkCancellation, onProgress
        )
        val hdrSettings = settings.hdr

        // 7. Compute extended HDR histogram on final HDR linear output
        val gamutCheckTarget = if (hdrSettings.softProofing.enabled) {
            hdrSettings.softProofing.targetColorSpace
        } else {
            displaySpace
        }
        val histogram = HdrHistogramProcessor.analyze(
            buffer = hdrOutputLinear,
            gamutCheckSpace = gamutCheckTarget,
            hdrCeilingStops = hdrSettings.maxLuminanceStops
        )

        // 8. Regenerate fresh pixel-aligned Ultra HDR gain map whenever HDR content exists
        val regeneratedGainMap: DecodedGainMap? = if (
            regenerateGainMap &&
            hdrSettings.mode != HdrProcessingMode.HDR_TO_SDR &&
            hdrSettings.mode != HdrProcessingMode.SDR &&
            hdrOutputLinear.hasExtendedHdrValues()
        ) {
            GainMapProcessor.generateGainMap(
                sdrLinear = sdrOutputLinear,
                hdrLinear = hdrOutputLinear,
                maxGainMapLongEdge = maxGainMapLongEdge,
                multiChannel = false,
                checkCancellation = checkCancellation
            )
        } else null

        // 9. Build SDR compatibility bitmap + preview bitmap (with optional Soft Proofing & diagnostic overlays)
        val sdrBitmap = sdrOutputLinear.toSdrBitmap(
            targetDisplaySpace = displaySpace,
            gamutIntent = hdrSettings.gamutMappingIntent,
            checkCancellation = checkCancellation
        )

        var softProofStats: SoftProofingStats? = null
        val previewBitmap: Bitmap = if (hdrSettings.softProofing.enabled ||
            hdrSettings.showClippingOverlay ||
            hdrSettings.showOutOfGamutOverlay
        ) {
            val res = renderPreviewWithDiagnostics(
                hdrBuf = hdrOutputLinear,
                sdrBuf = sdrOutputLinear,
                hdrSettings = hdrSettings,
                displaySpace = displaySpace,
                checkCancellation = checkCancellation
            )
            softProofStats = res.second
            res.first
        } else {
            sdrBitmap
        }

        onProgress?.invoke(1.0f)
        return HdrRenderResult(
            hdrLinearBuffer = hdrOutputLinear,
            sdrLinearBuffer = sdrOutputLinear,
            sdrBitmap = sdrBitmap,
            previewBitmap = previewBitmap,
            regeneratedGainMap = regeneratedGainMap,
            histogram = histogram,
            softProofingStats = softProofStats
        )
    }

    internal data class LinearRender(val hdr: HdrImageBuffer, val sdr: HdrImageBuffer)

    internal fun renderLinear(
        sourceLinear: HdrImageBuffer,
        settings: AdjustmentSettings,
        creativeEngine: ImageProcessingEngine?,
        activeLut: ParsedCubeLut?,
        applyCropAndGeometry: Boolean,
        overlayMaskId: String? = null,
        overlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
        resamplingQuality: OpticalResamplingQuality,
        checkCancellation: () -> Unit,
        onProgress: ((Float) -> Unit)? = null
    ): LinearRender {
        val working = prepareLinear(sourceLinear, settings, creativeEngine, activeLut,
            applyCropAndGeometry, overlayMaskId, overlayMode, resamplingQuality, checkCancellation, onProgress)
        val hdrSettings = settings.hdr
        // 6. Tone-map working HDR linear -> paired HDR output buffer AND SDR compatibility buffer
        val hdrOutputLinear: HdrImageBuffer = if (hdrSettings.mode == HdrProcessingMode.HDR_TO_SDR) {
            toneMapToSdr(working, hdrSettings, checkCancellation)
        } else {
            toneMapHdr(working, hdrSettings, checkCancellation)
        }
        val sdrOutputLinear = if (hdrSettings.mode == HdrProcessingMode.HDR_TO_SDR) hdrOutputLinear
            else toneMapHdrBase(hdrOutputLinear, hdrSettings, checkCancellation)
        onProgress?.invoke(0.82f)

        return LinearRender(hdrOutputLinear, sdrOutputLinear)
    }

    internal fun toneMapHdr(
        working: HdrImageBuffer, hdrSettings: com.example.domain.model.HdrDevelopmentSettings, checkCancellation: () -> Unit,
        globalLuminance: Float? = null, globalChannelPeak: Float? = null
    ): HdrImageBuffer {
        val sdrWhite = hdrSettings.sdrWhitePoint.coerceIn(0.6f, 1.4f)
        val maxLinearCeiling = 2.0.pow(hdrSettings.maxLuminanceStops.coerceIn(0.5f, 4.0f).toDouble()).toFloat() * sdrWhite
        return HdrToneMappingEngine.mapInBands(
                source = working,
                reuseInput = true,
                params = HdrToneMappingParams(
                    algorithm = hdrSettings.toneMappingAlgorithm,
                    highlightCompression = (hdrSettings.toneCompression / 100f * 0.45f).coerceIn(0f, 1f),
                    localContrast = (hdrSettings.localContrast / 100f).coerceIn(-0.5f, 1f),
                    colorPreservation = (hdrSettings.colorPreservation / 100f).coerceIn(0f, 1f),
                    sdrWhitePoint = sdrWhite,
                    targetPeakLinear = maxLinearCeiling,
                    intensity = if (abs(hdrSettings.localContrast) > 1f || (globalChannelPeak ?: working.maxChannelValue()) > maxLinearCeiling) {
                        (hdrSettings.toneMappingIntensity / 100f).coerceIn(0f, 1f)
                    } else 0f,
                    clipProtection = hdrSettings.clipProtection
                ),
                checkCancellation = checkCancellation,
                globalMaxLuminance = globalLuminance
            )
    }

    internal fun toneMapHdrBase(
        hdrOutputLinear: HdrImageBuffer, hdrSettings: com.example.domain.model.HdrDevelopmentSettings, checkCancellation: () -> Unit,
        globalLuminance: Float? = null
    ): HdrImageBuffer {
        val sdrWhite = hdrSettings.sdrWhitePoint.coerceIn(0.6f, 1.4f)
        return HdrToneMappingEngine.mapInBands(
                reuseInput = false,
                source = hdrOutputLinear,
                params = HdrToneMappingParams(
                    algorithm = hdrSettings.toneMappingAlgorithm,
                    highlightCompression = (hdrSettings.toneCompression / 100f).coerceIn(0f, 1f),
                    localContrast = 0f, // Already applied once in hdrOutputLinear
                    colorPreservation = (hdrSettings.colorPreservation / 100f).coerceIn(0f, 1f),
                    sdrWhitePoint = sdrWhite,
                    targetPeakLinear = 1.0f,
                    intensity = (hdrSettings.toneMappingIntensity / 100f).coerceIn(0f, 1f),
                    clipProtection = true
                ),
                checkCancellation = checkCancellation,
                globalMaxLuminance = globalLuminance
            )
    }

    internal fun toneMapToSdr(
        working: HdrImageBuffer,
        hdrSettings: com.example.domain.model.HdrDevelopmentSettings,
        checkCancellation: () -> Unit,
        globalMaxLuminance: Float? = null
    ): HdrImageBuffer {
        val sdrWhite = hdrSettings.sdrWhitePoint.coerceIn(0.6f, 1.4f)
        return HdrToneMappingEngine.mapInBands(
                source = working,
                reuseInput = true,
                params = HdrToneMappingParams(
                    algorithm = hdrSettings.toneMappingAlgorithm,
                    highlightCompression = (hdrSettings.toneCompression / 100f).coerceIn(0f, 1f),
                    localContrast = (hdrSettings.localContrast / 100f).coerceIn(-0.5f, 1f),
                    colorPreservation = (hdrSettings.colorPreservation / 100f).coerceIn(0f, 1f),
                    sdrWhitePoint = sdrWhite,
                    targetPeakLinear = 1.0f,
                    intensity = (hdrSettings.toneMappingIntensity / 100f).coerceIn(0f, 1f),
                    clipProtection = hdrSettings.clipProtection
                ),
                checkCancellation = checkCancellation,
                globalMaxLuminance = globalMaxLuminance
            )
    }

    internal fun prepareLinear(
        sourceLinear: HdrImageBuffer,
        settings: AdjustmentSettings,
        creativeEngine: ImageProcessingEngine?,
        activeLut: ParsedCubeLut?,
        applyCropAndGeometry: Boolean,
        overlayMaskId: String? = null,
        overlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
        resamplingQuality: OpticalResamplingQuality,
        checkCancellation: () -> Unit,
        onProgress: ((Float) -> Unit)? = null,
        globalCreativeLuminance: Float? = null,
        bandTop: Int = 0,
        fullImageHeight: Int = sourceLinear.height
    ): HdrImageBuffer {
        checkCancellation()
        onProgress?.invoke(0.05f)

        val engine = creativeEngine ?: defaultCreativeEngine
        val resolvedLut = activeLut ?: if (!settings.lut.isNeutral()) {
            engine.lutEngine.resolveLut(settings.lut.lutId)
        } else null
        val hdrSettings = settings.hdr
        val workingSpace = hdrSettings.workingColorSpace

        // 1. Convert source into selected wide-gamut linear working space (unclamped!)
        var working = sourceLinear.convertLinearSpaceTo(workingSpace, checkCancellation)
        val n = working.pixelCount
        val lumW = ColorManagementEngine.luminanceWeights(workingSpace)

        // 2. Optional Creative SDR Expansion (explicitly synthetic when expanding SDR source)
        if (hdrSettings.mode == HdrProcessingMode.CREATIVE_SDR_TONEMAP && !working.hasExtendedHdrValues()) {
            val boostStops = (hdrSettings.maxLuminanceStops.coerceIn(0.5f, 2.5f) *
                (hdrSettings.highlightIntensity / 100f).coerceIn(0f, 1.5f)).coerceIn(0f, 2.5f)
            val peakGain = 2.0.pow(boostStops.toDouble()).toFloat()
            for (i in 0 until n) {
                if ((i and 65535) == 0) checkCancellation()
                val y = max(0f, lumW[0] * working.r[i] + lumW[1] * working.g[i] + lumW[2] * working.b[i])
                if (y > 0.65f) {
                    val t = ((y - 0.65f) / 0.35f).coerceIn(0f, 1f)
                    val mult = 1f + (peakGain - 1f) * t * t
                    working.r[i] *= mult
                    working.g[i] *= mult
                    working.b[i] *= mult
                }
            }
        }

        // 3. Scene-Linear HDR Exposure, Highlight Recovery, HDR Highlights & Highlight Intensity
        val expGain = 2.0.pow((hdrSettings.hdrExposureEv + settings.light.exposure * 0.0f).toDouble()).toFloat()
        val sdrWhite = hdrSettings.sdrWhitePoint.coerceIn(0.6f, 1.4f)
        val recovery = (hdrSettings.highlightRecovery / 100f).coerceIn(0f, 1f)
        val hdrHighlights = (hdrSettings.hdrHighlights / 100f).coerceIn(-1f, 1f)
        val hlIntensity = (hdrSettings.highlightIntensity / 100f).coerceIn(0f, 2f)
        val balanceShift = (hdrSettings.hdrSdrBalance / 100f).coerceIn(-1f, 1f)
        val maxLinearCeiling = 2.0.pow(hdrSettings.maxLuminanceStops.coerceIn(0.5f, 4.0f).toDouble()).toFloat() * sdrWhite

        for (i in 0 until n) {
            if ((i and 65535) == 0) checkCancellation()
            var r = max(0f, working.r[i] * expGain)
            var g = max(0f, working.g[i] * expGain)
            var b = max(0f, working.b[i] * expGain)
            val y = max(0f, lumW[0] * r + lumW[1] * g + lumW[2] * b)

            // Apply highlight shaping ONLY on extended HDR range (> sdrWhite * 0.85) so shadows/midtones stay anchored
            if (y > sdrWhite * 0.85f) {
                val excess = (y - sdrWhite * 0.85f)
                var targetY = y

                // Highlight recovery pulls extreme peaks smoothly down toward recoverable range
                if (recovery > 0.005f && y > sdrWhite) {
                    val aboveWhite = y - sdrWhite
                    val pulled = sdrWhite + aboveWhite / (1f + recovery * 1.4f * (aboveWhite / sdrWhite))
                    targetY = y + (pulled - y) * recovery
                }

                // HDR Highlights slider (-1..+1) shapes upper highlight headroom
                if (abs(hdrHighlights) > 0.005f) {
                    val factor = 2.0.pow((hdrHighlights * 0.85).toDouble()).toFloat()
                    targetY = sdrWhite * 0.85f + (targetY - sdrWhite * 0.85f) * factor
                }

                // Highlight intensity scales headroom above SDR diffuse white
                if (targetY > sdrWhite && abs(hlIntensity - 1f) > 0.005f) {
                    targetY = sdrWhite + (targetY - sdrWhite) * hlIntensity
                }

                // HDR/SDR balance shifts headroom subtly
                if (targetY > sdrWhite && abs(balanceShift) > 0.005f) {
                    val balMult = (1f + balanceShift * 0.45f).coerceIn(0.35f, 1.85f)
                    targetY = sdrWhite + (targetY - sdrWhite) * balMult
                }

                val scale = if (y > 1e-6f) (targetY / y).coerceIn(0.1f, 8f) else 1f
                r *= scale; g *= scale; b *= scale
            }

            // Preserve extended HDR headroom up to maxLinearCeiling if clipProtection enabled
            if (hdrSettings.clipProtection) {
                val maxCh = max(r, max(g, b))
                if (maxCh > maxLinearCeiling) {
                    val s = maxLinearCeiling / maxCh
                    r *= s; g *= s; b *= s
                }
            }

            working.r[i] = r
            working.g[i] = g
            working.b[i] = b
        }
        onProgress?.invoke(0.25f)

        // 4. Integrate existing PH Studio non-HDR adjustments (Light/Color/Curves/HSL/Grading/Masks/Effects/Detail/Restoration)
        // while PRESERVING the extended HDR highlight ratio (`hdrRatio = Y_hdr / Y_sdr_base`) so highlights > 1.0 are NEVER clipped!
        val hasCoreCreativeEdits = !settings.light.isNeutral() ||
            !settings.color.isNeutral() ||
            !settings.curves.isNeutral() ||
            !settings.hsl.isNeutral() ||
            !settings.colorGrading.isNeutral() ||
            !settings.effects.isNeutral() ||
            !settings.detail.isNeutral() ||
            !settings.masks.isNeutral() ||
            !settings.restoration.isNeutral()

        val hasLut = resolvedLut != null && settings.lut.intensity > 0.5f && hdrSettings.lutPolicy != HdrLutPolicy.BYPASS_UNSUPPORTED

        if (hasCoreCreativeEdits || hasLut || overlayMaskId != null) {
            // Compress HDR working buffer softly to a clean [0..1] display-referred base, apply creative edits,
            // and restore exact linear highlight headroom ratio above SDR diffuse white!
            val baseSdrBuf = HdrToneMappingEngine.mapInBands(
                reuseInput = false,
                source = working,
                params = HdrToneMappingParams(
                    algorithm = hdrSettings.toneMappingAlgorithm,
                    highlightCompression = (hdrSettings.toneCompression / 100f).coerceIn(0f, 1f),
                    colorPreservation = (hdrSettings.colorPreservation / 100f).coerceIn(0f, 1f),
                    sdrWhitePoint = sdrWhite,
                    targetPeakLinear = 1.0f,
                    intensity = 1.0f,
                    clipProtection = true
                ),
                checkCancellation = checkCancellation,
                globalMaxLuminance = globalCreativeLuminance
            )

            // Record per-pixel HDR/SDR linear ratio before creative SDR grading
            val ratioY = FloatArray(n)
            for (i in 0 until n) {
                val yHdr = max(1e-5f, lumW[0] * working.r[i] + lumW[1] * working.g[i] + lumW[2] * working.b[i])
                val ySdr = max(1e-5f, lumW[0] * baseSdrBuf.r[i] + lumW[1] * baseSdrBuf.g[i] + lumW[2] * baseSdrBuf.b[i])
                ratioY[i] = (yHdr / ySdr).coerceIn(1.0f, maxLinearCeiling)
            }

            // Convert base SDR linear to sRGB [0..1] FloatRgbBuffer for PH Studio's float creative engine
            val srgbLinearBase = baseSdrBuf.convertLinearSpaceTo(HdrColorSpace.LINEAR_SRGB, checkCancellation)
            val srgbEncoded = com.example.raw.FloatRgbBuffer.allocate(working.width, working.height)
            for (i in 0 until n) {
                srgbEncoded.r[i] = ColorManagementEngine.linearToSrgb(srgbLinearBase.r[i].toDouble()).toFloat()
                srgbEncoded.g[i] = ColorManagementEngine.linearToSrgb(srgbLinearBase.g[i].toDouble()).toFloat()
                srgbEncoded.b[i] = ColorManagementEngine.linearToSrgb(srgbLinearBase.b[i].toDouble()).toFloat()
            }

            // Strip geometry/crop/optical/LUT here (geometry/optics run single-pass below in unclamped float!)
            val creativeOnlySettings = settings.copy(
                crop = com.example.domain.model.CropSettings(),
                geometry = com.example.domain.model.GeometrySettings(),
                optical = com.example.domain.model.OpticalCorrectionSettings(),
                lut = if (hasLut && hdrSettings.lutPolicy == HdrLutPolicy.SDR_CREATIVE_COMPRESSED) {
                    settings.lut
                } else {
                    com.example.domain.model.LutSettings()
                }
            )
            val gradedSrgb = if (hasCoreCreativeEdits || overlayMaskId != null || (hasLut && hdrSettings.lutPolicy == HdrLutPolicy.SDR_CREATIVE_COMPRESSED)) {
                if (bandTop != 0 || fullImageHeight != sourceLinear.height) {
                    engine.processExportStripe(srgbEncoded, creativeOnlySettings, fullImageHeight, bandTop, checkCancellation)
                } else engine.processFloatBufferSync(
                    source = srgbEncoded,
                    settings = creativeOnlySettings,
                    applyCropAndGeometry = false,
                    overlayMaskId = overlayMaskId,
                    overlayMode = overlayMode,
                    strictRequireLut = false,
                    resamplingQuality = resamplingQuality,
                    checkCancellation = checkCancellation
                )
            } else {
                srgbEncoded
            }

            // Convert graded SDR back to linear working space and restore HDR highlight headroom!
            val gradedLinSrgb = HdrImageBuffer.allocate(working.width, working.height, HdrColorSpace.LINEAR_SRGB)
            for (i in 0 until n) {
                gradedLinSrgb.r[i] = ColorManagementEngine.srgbToLinear(gradedSrgb.r[i].toDouble()).toFloat()
                gradedLinSrgb.g[i] = ColorManagementEngine.srgbToLinear(gradedSrgb.g[i].toDouble()).toFloat()
                gradedLinSrgb.b[i] = ColorManagementEngine.srgbToLinear(gradedSrgb.b[i].toDouble()).toFloat()
            }
            val gradedWorking = gradedLinSrgb.convertLinearSpaceTo(workingSpace, checkCancellation)
            for (i in 0 until n) {
                val boost = ratioY[i]
                working.r[i] = gradedWorking.r[i] * boost
                working.g[i] = gradedWorking.g[i] * boost
                working.b[i] = gradedWorking.b[i] * boost
            }

            // If LUT policy is HDR_COMPATIBLE or SCENE_LINEAR, apply LUT directly preserving >1.0 headroom
            if (hasLut && (hdrSettings.lutPolicy == HdrLutPolicy.HDR_COMPATIBLE || hdrSettings.lutPolicy == HdrLutPolicy.SCENE_LINEAR)) {
                applyExtendedRangeLut(
                    buf = working,
                    lutEngine = engine.lutEngine,
                    lut = resolvedLut!!,
                    lutSettings = settings.lut,
                    policy = hdrSettings.lutPolicy,
                    checkCancellation = checkCancellation
                )
            }
        }
        onProgress?.invoke(0.50f)

        // 5. Optical vignette (if enabled) in linear HDR float space + Single-pass unclamped optical/perspective/crop warp!
        if (!settings.optical.isNeutral() && !settings.optical.vignette.isNeutral()) {
            OpticalVignetteProcessor.applyOpticalVignetteTile(
                rBuf = working.r,
                gBuf = working.g,
                bBuf = working.b,
                tileW = working.width,
                tileH = working.height,
                originX = 0,
                originY = bandTop,
                fullW = working.width,
                fullH = fullImageHeight,
                settings = settings.optical.vignette,
                isAlreadyLinear = true
            )
        }
        if (applyCropAndGeometry && (!settings.optical.isNeutral() || !settings.geometry.isNeutral() || !settings.crop.isNeutral())) {
            val warpedFloat = OpticalCorrectionEngine.applyComposedToFloatBufferSync(
                source = working.toFloatRgbBuffer(),
                optical = settings.optical,
                geometry = settings.geometry,
                crop = settings.crop,
                quality = resamplingQuality,
                allowExtendedRange = true, // CRITICAL: NEVER clip >1.0 HDR highlights during optical/crop warp!
                checkCancellation = checkCancellation
            )
            working = HdrImageBuffer(
                width = warpedFloat.width,
                height = warpedFloat.height,
                r = warpedFloat.r,
                g = warpedFloat.g,
                b = warpedFloat.b,
                colorSpace = workingSpace,
                transferFunction = HdrTransferFunction.LINEAR,
                isSceneReferred = true,
                sdrWhiteReference = sdrWhite,
                sourceBitDepth = working.sourceBitDepth
            )
        }
        onProgress?.invoke(0.68f)

        return working
    }

    private fun applyExtendedRangeLut(
        buf: HdrImageBuffer,
        lutEngine: LutProcessingEngine,
        lut: ParsedCubeLut,
        lutSettings: com.example.domain.model.LutSettings,
        policy: HdrLutPolicy,
        checkCancellation: () -> Unit
    ) {
        val n = buf.pixelCount
        val intensity = (lutSettings.intensity / 100f).coerceIn(0f, 1f)
        if (intensity <= 0.0001f) return

        // Normalize pixels by max(1, peak) so >1.0 HDR luminance is preserved across LUT evaluation!
        val peakArr = FloatArray(n)
        val tmpR = FloatArray(n)
        val tmpG = FloatArray(n)
        val tmpB = FloatArray(n)
        for (i in 0 until n) {
            if ((i and 65535) == 0) checkCancellation()
            val r = buf.r[i]; val g = buf.g[i]; val b = buf.b[i]
            val peak = max(1f, max(r, max(g, b)))
            peakArr[i] = peak
            val nr = (r / peak).coerceIn(0f, 1f)
            val ng = (g / peak).coerceIn(0f, 1f)
            val nb = (b / peak).coerceIn(0f, 1f)
            if (policy == HdrLutPolicy.SCENE_LINEAR) {
                tmpR[i] = nr; tmpG[i] = ng; tmpB[i] = nb
            } else {
                tmpR[i] = ColorManagementEngine.linearToSrgb(nr.toDouble()).toFloat()
                tmpG[i] = ColorManagementEngine.linearToSrgb(ng.toDouble()).toFloat()
                tmpB[i] = ColorManagementEngine.linearToSrgb(nb.toDouble()).toFloat()
            }
        }
        lutEngine.applyLutFloat(
            rBuf = tmpR,
            gBuf = tmpG,
            bBuf = tmpB,
            count = n,
            settings = lutSettings.copy(intensity = 100f),
            preloadedLut = lut,
            strictRequireLut = false
        )
        for (i in 0 until n) {
            if ((i and 65535) == 0) checkCancellation()
            val peak = peakArr[i]
            val lr = if (policy == HdrLutPolicy.SCENE_LINEAR) tmpR[i] else ColorManagementEngine.srgbToLinear(tmpR[i].toDouble()).toFloat()
            val lg = if (policy == HdrLutPolicy.SCENE_LINEAR) tmpG[i] else ColorManagementEngine.srgbToLinear(tmpG[i].toDouble()).toFloat()
            val lb = if (policy == HdrLutPolicy.SCENE_LINEAR) tmpB[i] else ColorManagementEngine.srgbToLinear(tmpB[i].toDouble()).toFloat()
            buf.r[i] = buf.r[i] + (lr * peak - buf.r[i]) * intensity
            buf.g[i] = buf.g[i] + (lg * peak - buf.g[i]) * intensity
            buf.b[i] = buf.b[i] + (lb * peak - buf.b[i]) * intensity
        }
    }

    private fun renderPreviewWithDiagnostics(
        hdrBuf: HdrImageBuffer,
        sdrBuf: HdrImageBuffer,
        hdrSettings: com.example.domain.model.HdrDevelopmentSettings,
        displaySpace: HdrColorSpace,
        checkCancellation: () -> Unit
    ): Pair<Bitmap, SoftProofingStats?> {
        val w = sdrBuf.width
        val h = sdrBuf.height
        val n = sdrBuf.pixelCount
        val pixels = IntArray(n)
        val outLin = FloatArray(3)
        val scratchTarget = FloatArray(3)
        val scratchMapped = FloatArray(3)
        val toDisplay = ColorManagementEngine.getConversionMatrixFloat(sdrBuf.colorSpace, displaySpace)
        val dstTf = displaySpace.defaultTransfer
        val hdrCeiling = 2.0.pow(hdrSettings.maxLuminanceStops.toDouble()).toFloat() * hdrSettings.sdrWhitePoint
        var oogCount = 0

        for (i in 0 until n) {
            if ((i and 65535) == 0) checkCancellation()
            val sr = sdrBuf.r[i]; val sg = sdrBuf.g[i]; val sb = sdrBuf.b[i]
            val hr = hdrBuf.r[i]; val hg = hdrBuf.g[i]; val hb = hdrBuf.b[i]

            if (hdrSettings.softProofing.enabled) {
                val oog = SoftProofingEngine.proofLinearPixel(
                    r = sr, g = sg, b = sb,
                    workingSpace = sdrBuf.colorSpace,
                    displaySpace = displaySpace,
                    settings = hdrSettings.softProofing,
                    outDisplayLinearRgb = outLin,
                    scratchTarget = scratchTarget,
                    scratchMapped = scratchMapped
                )
                if (oog) oogCount++
            } else {
                ColorManagementEngine.applyMatrix3x3(sr, sg, sb, toDisplay, scratchTarget)
                val oog = GamutMappingEngine.mapLinearPixel(
                    scratchTarget[0], scratchTarget[1], scratchTarget[2],
                    displaySpace, hdrSettings.gamutMappingIntent, outLin, upperLimit = 1.0f
                )
                if (oog) oogCount++
                if (oog && hdrSettings.showOutOfGamutOverlay) {
                    outLin[0] = (outLin[0] * 0.3f + 0.7f).coerceIn(0f, 1f)
                    outLin[1] = (outLin[1] * 0.2f).coerceIn(0f, 1f)
                    outLin[2] = (outLin[2] * 0.3f + 0.7f).coerceIn(0f, 1f)
                }
            }

            if (hdrSettings.showClippingOverlay) {
                val maxH = max(hr, max(hg, hb))
                val minH = min(hr, min(hg, hb))
                if (maxH >= hdrCeiling * 0.99f) {
                    // Red clipping indicator for HDR peak clip
                    outLin[0] = 1f; outLin[1] = 0.08f; outLin[2] = 0.08f
                } else if (maxH > hdrSettings.sdrWhitePoint * 1.02f && hdrSettings.previewMode == HdrPreviewMode.SDR_TONE_MAPPED) {
                    // Amber tint showing pixels carrying HDR headroom above SDR white
                    outLin[0] = (outLin[0] * 0.5f + 0.5f).coerceIn(0f, 1f)
                    outLin[1] = (outLin[1] * 0.5f + 0.35f).coerceIn(0f, 1f)
                    outLin[2] = (outLin[2] * 0.4f).coerceIn(0f, 1f)
                } else if (minH <= 0.001f && maxH <= 0.002f) {
                    // Blue clipping indicator for crushed blacks
                    outLin[0] = 0.05f; outLin[1] = 0.22f; outLin[2] = 1f
                }
            }

            val ri = (ColorManagementEngine.fromLinear(outLin[0].toDouble(), dstTf) * 255.0 + 0.5).toInt().coerceIn(0, 255)
            val gi = (ColorManagementEngine.fromLinear(outLin[1].toDouble(), dstTf) * 255.0 + 0.5).toInt().coerceIn(0, 255)
            val bi = (ColorManagementEngine.fromLinear(outLin[2].toDouble(), dstTf) * 255.0 + 0.5).toInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        val stats = if (hdrSettings.softProofing.enabled) {
            SoftProofingStats(
                outOfGamutPixelCount = oogCount,
                totalPixels = n,
                targetColorSpace = hdrSettings.softProofing.targetColorSpace,
                renderingIntent = hdrSettings.softProofing.renderingIntent
            )
        } else null
        return bmp to stats
    }
}
