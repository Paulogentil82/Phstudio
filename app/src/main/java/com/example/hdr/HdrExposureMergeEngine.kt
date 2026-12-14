package com.example.hdr

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.example.domain.model.HdrExposureMergeSettings
import com.example.domain.model.HdrMergeSourceInfo
import com.example.domain.model.HdrTransferFunction
import com.example.imageprocessing.ImageDecoderUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Thrown when an HDR Exposure Merge request cannot be completed validly (e.g., <2 images,
 * unrelated scenes, missing alignment overlap, or insufficient exposure spread).
 */
class HdrExposureMergeException(message: String) : IllegalArgumentException(message)

/**
 * Per-bracket alignment & ghosting diagnostics returned by [HdrExposureMergeEngine].
 */
data class HdrBracketDiagnostics(
    val sourceIndex: Int,
    val relativeEv: Float,
    val shiftX: Int,
    val shiftY: Int,
    val alignmentCorrelation: Float,
    val ghostedPixelPercent: Float
)

/**
 * Complete result of genuine scene-linear HDR Exposure Merging.
 */
data class HdrExposureMergeResult(
    val mergedHdrBuffer: HdrImageBuffer,
    val previewSdrBitmap: Bitmap,
    val regeneratedGainMap: DecodedGainMap,
    val referenceIndex: Int,
    val exposureSpreadEv: Float,
    val peakHeadroomStops: Float,
    val brackets: List<HdrBracketDiagnostics>,
    val warningNotePt: String? = null
)

/**
 * Genuine scene-linear HDR Exposure Merging Engine ("Mesclar HDR") for PH Studio 1.7.
 *
 * Clearly distinguishes genuine scene-linear radiance reconstruction (producing true unbounded
 * `> 1.0f` HDR float buffers from exposure brackets) from SDR-only exposure fusion:
 * 1. Extracts exposure metadata (`exposureTime`, `fNumber`, `ISO`, `exposureBias`) from EXIF/DNG
 *    and computes true relative EV stops (`EV = log2(N^2 / t) - log2(ISO / 100)`).
 * 2. Validates inputs strictly (rejects <2 brackets, incompatible aspect ratios, unrelated scenes
 *    with low normalized cross-correlation, and insufficient exposure spread when required).
 * 3. Performs multiscale coarse-to-fine translational alignment (`alignToReference`) against the
 *    middle reference exposure.
 * 4. Performs motion detection & deghosting by comparing exposure-normalized linear radiance
 *    against the reference frame and down-weighting moving objects cleanly.
 * 5. Reconstructs true scene-linear radiance via hat-weighted linear exposure accumulation
 *    (`E = sum(w_k * (L_k / gain_k)) / sum(w_k)`), preserving >1.0f highlight headroom!
 */
object HdrExposureMergeEngine {

    private val LN2 = ln(2.0)

    /**
     * Inspects EXIF exposure parameters for a candidate bracket URI without loading full pixels.
     */
    fun inspectBracketMetadata(context: Context, uri: Uri, displayName: String): HdrMergeSourceInfo {
        var expTime: Double? = null
        var fNumber: Double? = null
        var iso: Int? = null
        var evBias: Float? = null

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                expTime = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, -1.0).takeIf { it > 0.0 }
                fNumber = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, -1.0).takeIf { it > 0.0 }
                iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, -1).takeIf { it > 0 }
                    ?: exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)?.toIntOrNull()?.takeIf { it > 0 }
                evBias = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_BIAS_VALUE, Double.NaN)
                    .takeIf { it.isFinite() }?.toFloat()
            }
        }

        val computedEv = computeAbsoluteEv(expTime, fNumber, iso)
        val complete = computedEv != null || evBias != null
        return HdrMergeSourceInfo(
            uriString = uri.toString(),
            displayName = displayName,
            exposureTimeSeconds = expTime,
            apertureFNumber = fNumber,
            isoSpeed = iso,
            exposureBiasEv = evBias,
            computedEv = computedEv,
            metadataComplete = complete
        )
    }

    /**
     * Computes photographic Exposure Value `EV_100 = log2(N^2 / t) - log2(ISO / 100)`.
     * Higher `EV_100` corresponds to darker (underexposed) frames when scene luminance is constant;
     * therefore relative brightness gain of frame `k` compared to reference is `2^(EV_ref - EV_k)`.
     */
    fun computeAbsoluteEv(exposureTimeSec: Double?, apertureF: Double?, iso: Int?): Float? {
        val t = exposureTimeSec?.takeIf { it > 0.0 } ?: return null
        val n = apertureF?.takeIf { it > 0.0 } ?: 2.0
        val isoVal = (iso ?: 100).coerceAtLeast(10).toDouble()
        val ev100 = (ln((n * n) / t) / LN2) - (ln(isoVal / 100.0) / LN2)
        return if (ev100.isFinite()) ev100.toFloat() else null
    }

    /**
     * Suspends on [Dispatchers.Default] to decode, align, analyze, deghost, and merge bracket URIs
     * into a genuine scene-linear [HdrExposureMergeResult].
     */
    suspend fun mergeFromUris(
        context: Context,
        sources: List<HdrMergeSourceInfo>,
        settings: HdrExposureMergeSettings = HdrExposureMergeSettings(),
        maxLongEdge: Int = 2048,
        onStageProgress: ((stagePt: String, progress: Float) -> Unit)? = null
    ): HdrExposureMergeResult = withContext(Dispatchers.Default) {
        if (sources.size < 2) {
            throw HdrExposureMergeException("Selecione pelo menos 2 fotografias com exposições diferentes para mesclar HDR.")
        }
        if (sources.size > 7) {
            throw HdrExposureMergeException("Máximo de 7 fotografias por mesclagem HDR suportado para segurança de memória.")
        }

        onStageProgress?.invoke("Carregando exposições…", 0.1f)
        val linearBuffers = mutableListOf<HdrImageBuffer>()
        val relEvOverrides = mutableListOf<Float?>()

        val activeCtx = coroutineContext
        val cancelCheck: () -> Unit = { activeCtx.ensureActive() }
        for ((idx, src) in sources.withIndex()) {
            activeCtx.ensureActive()
            val uri = Uri.parse(src.uriString)
            val bmp = ImageDecoderUtil.decodeBitmap(context, uri, maxLongEdge)
                ?: throw HdrExposureMergeException("Não foi possível decodificar '${src.displayName}'.")
            val lin = HdrImageBuffer.fromSdrBitmapLinear(bmp, checkCancellation = cancelCheck)
            bmp.recycle()
            linearBuffers.add(lin)
            // Brightness relative EV: if EV_100 is present, higher EV_100 = darker => brightness = -EV_100
            val brightEv = src.exposureBiasEv ?: src.computedEv?.let { -it }
            relEvOverrides.add(brightEv)
            onStageProgress?.invoke("Carregando exposições (${idx + 1}/${sources.size})…", 0.1f + 0.2f * (idx + 1) / sources.size)
        }

        mergeLinearBracketsSync(
            brackets = linearBuffers,
            explicitRelativeEvs = relEvOverrides,
            settings = settings,
            checkCancellation = cancelCheck,
            onStageProgress = onStageProgress
        )
    }

    /**
     * Core deterministic scene-linear exposure merger operating directly on linear [HdrImageBuffer]
     * brackets (ideal for both production execution and quantitative unit testing).
     *
     * [explicitRelativeEvs]: positive values mean brighter (overexposed) frames, negative mean darker
     * (underexposed) frames. Null entries are estimated from median luminance ratio against reference.
     */
    fun mergeLinearBracketsSync(
        brackets: List<HdrImageBuffer>,
        explicitRelativeEvs: List<Float?> = List(brackets.size) { null },
        settings: HdrExposureMergeSettings = HdrExposureMergeSettings(),
        checkCancellation: () -> Unit = {},
        onStageProgress: ((stagePt: String, progress: Float) -> Unit)? = null
    ): HdrExposureMergeResult {
        if (brackets.size < 2) {
            throw HdrExposureMergeException("São necessárias pelo menos 2 exposições para reconstrução HDR.")
        }
        val refW = brackets[0].width
        val refH = brackets[0].height
        for (i in 1 until brackets.size) {
            if (brackets[i].width != refW || brackets[i].height != refH) {
                val aspect0 = refW.toFloat() / refH.toFloat()
                val aspectI = brackets[i].width.toFloat() / brackets[i].height.toFloat()
                if (abs(aspect0 - aspectI) > 0.05f) {
                    throw HdrExposureMergeException(
                        "As fotografias selecionadas possuem proporções incompatíveis (${refW}×${refH} vs ${brackets[i].width}×${brackets[i].height})."
                    )
                }
                throw HdrExposureMergeException(
                    "As exposições selecionadas precisam ter a mesma resolução (${refW}×${refH} px) para alinhamento preciso."
                )
            }
        }

        HdrMemoryEstimator.requireWithinBudget(
            width = refW,
            height = refH,
            requiredBytes = HdrMemoryEstimator.estimateFloatBufferBytes(refW, refH) * 3L,
            operationLabelPt = "mesclagem HDR"
        )

        // 1. Analyze exposure levels & select middle bracket as reference
        onStageProgress?.invoke("Analisando exposição…", 0.35f)
        val lumW = ColorManagementEngine.luminanceWeights(brackets[0].colorSpace)
        val meanLums = brackets.map { computeMidtoneMeanLuminance(it, lumW) }
        val sortedByBrightness = meanLums.indices.sortedBy { meanLums[it] }
        val refIndex = sortedByBrightness[sortedByBrightness.size / 2]

        var metadataEstimatedWarning: String? = null
        val rawEvs = FloatArray(brackets.size)
        val allExplicit = explicitRelativeEvs.size == brackets.size && explicitRelativeEvs.all { it != null && it.isFinite() }
        if (allExplicit) {
            val refExplicit = explicitRelativeEvs[refIndex]!!
            for (i in brackets.indices) {
                rawEvs[i] = explicitRelativeEvs[i]!! - refExplicit
            }
        } else {
            metadataEstimatedWarning = "Metadados EXIF de exposição incompletos em uma ou mais fotos; diferença de EV estimada pela luminância."
            val refMean = meanLums[refIndex].coerceAtLeast(1e-4f)
            for (i in brackets.indices) {
                val ratio = (meanLums[i].coerceAtLeast(1e-4f) / refMean).coerceIn(1f / 32f, 32f)
                rawEvs[i] = (ln(ratio.toDouble()) / LN2).toFloat()
            }
        }

        val minEv = rawEvs.minOrNull() ?: 0f
        val maxEv = rawEvs.maxOrNull() ?: 0f
        val spreadEv = maxEv - minEv
        if (settings.requireTrueExposureSpread && spreadEv < settings.minExposureSpreadEv) {
            throw HdrExposureMergeException(
                "Diferença de exposição insuficiente (${"%.2f".format(spreadEv)} EV). Para reconstrução HDR real, utilize fotos com variação mínima de ${"%.1f".format(settings.minExposureSpreadEv)} EV."
            )
        }

        // 2. Multiscale alignment + scene similarity verification
        onStageProgress?.invoke("Alinhando imagens…", 0.50f)
        val refGray = extractNormalizedGrayscale(brackets[refIndex], lumW)
        val shiftsX = IntArray(brackets.size)
        val shiftsY = IntArray(brackets.size)
        val correlations = FloatArray(brackets.size) { 1.0f }

        for (i in brackets.indices) {
            checkCancellation()
            if (i == refIndex) continue
            val candGray = extractNormalizedGrayscale(brackets[i], lumW)
            val align = if (settings.autoAlign) {
                estimateTranslationShift(refGray, candGray, refW, refH, checkCancellation)
            } else {
                val corr = computeNcc(refGray, candGray, refW, refH, 0, 0)
                AlignmentEstimate(0, 0, corr)
            }
            shiftsX[i] = align.dx
            shiftsY[i] = align.dy
            correlations[i] = align.correlation

            if (align.correlation < 0.30f) {
                throw HdrExposureMergeException(
                    "As imagens selecionadas não pertencem à mesma cena (correlação de alinhamento muito baixa: ${"%.2f".format(align.correlation)})."
                )
            }
        }

        // 3. Scene-linear radiance reconstruction with motion detection & deghosting
        onStageProgress?.invoke("Reconstruindo radiância HDR…", 0.72f)
        val n = refW * refH
        val out = HdrImageBuffer.allocate(
            width = refW,
            height = refH,
            colorSpace = settings.workingColorSpace,
            transferFunction = HdrTransferFunction.LINEAR,
            isSceneReferred = true,
            sdrWhiteReference = 1.0f,
            sourceBitDepth = 16
        )

        val refBuf = brackets[refIndex]
        val gains = FloatArray(brackets.size) { idx -> 2.0.pow(rawEvs[idx].toDouble()).toFloat() }
        val ghostCounts = IntArray(brackets.size)
        // Tolerance in log2 exposure difference for motion detection
        val ghostThreshLog = 0.85f - settings.deghostingSensitivity.coerceIn(0f, 1f) * 0.45f // ~0.40..0.85 stops

        for (y in 0 until refH) {
            if ((y and 63) == 0) checkCancellation()
            val rowOff = y * refW
            for (x in 0 until refW) {
                val idx = rowOff + x
                val refR = refBuf.r[idx]
                val refG = refBuf.g[idx]
                val refB = refBuf.b[idx]
                val refY = max(1e-5f, lumW[0] * refR + lumW[1] * refG + lumW[2] * refB)
                val refValid = refY in 0.02f..0.90f

                var sumR = 0.0
                var sumG = 0.0
                var sumB = 0.0
                var wSum = 0.0

                for (k in brackets.indices) {
                    val sx = (x + shiftsX[k]).coerceIn(0, refW - 1)
                    val sy = (y + shiftsY[k]).coerceIn(0, refH - 1)
                    val sIdx = sy * refW + sx
                    val b = brackets[k]
                    val cr = max(0f, b.r[sIdx])
                    val cg = max(0f, b.g[sIdx])
                    val cb = max(0f, b.b[sIdx])
                    val cy = max(0f, lumW[0] * cr + lumW[1] * cg + lumW[2] * cb)

                    // Triangle hat weighting peaks in well-exposed linear midtones, drops near 0 and near 1.0 clip
                    val maxC = max(cr, max(cg, cb))
                    var wt = hatWeight(cy, maxC, rawEvs[k], minEv, maxEv).toDouble()
                    if (wt <= 1e-6) continue

                    // Scene-linear radiance estimate from bracket k
                    val invGain = 1.0 / gains[k].toDouble()
                    val radR = cr * invGain
                    val radG = cg * invGain
                    val radB = cb * invGain
                    val radY = max(1e-6, cy * invGain)

                    // Motion detection & deghosting against reference bracket when reference is unclipped
                    if (settings.enableDeghosting && k != refIndex && refValid) {
                        val diffStops = abs(ln(radY / refY.toDouble()) / LN2).toFloat()
                        if (diffStops > ghostThreshLog) {
                            ghostCounts[k]++
                            // Smoothly suppress ghosted bracket contribution toward 0
                            val excess = (diffStops - ghostThreshLog) / 0.5f
                            val ghostAtten = kotlin.math.exp((-excess * excess * 2.5f).toDouble())
                            wt *= ghostAtten
                        }
                    }

                    sumR += radR * wt
                    sumG += radG * wt
                    sumB += radB * wt
                    wSum += wt
                }

                if (wSum > 1e-7) {
                    out.r[idx] = (sumR / wSum).toFloat()
                    out.g[idx] = (sumG / wSum).toFloat()
                    out.b[idx] = (sumB / wSum).toFloat()
                } else {
                    // Fallback to darkest unclipped bracket or reference
                    out.r[idx] = refR
                    out.g[idx] = refG
                    out.b[idx] = refB
                }
            }
        }

        // Convert to requested working space if needed
        val finalHdr = out.convertLinearSpaceTo(settings.workingColorSpace, checkCancellation)

        // Generate SDR tone-mapped preview and aligned Ultra HDR gain map
        onStageProgress?.invoke("Gerando prévia e gain map Ultra HDR…", 0.90f)
        val sdrLinear = HdrToneMappingEngine.applyToneMapping(
            source = finalHdr,
            params = HdrToneMappingParams(targetPeakLinear = 1.0f),
            checkCancellation = checkCancellation
        )
        val sdrBitmap = sdrLinear.toSdrBitmap(checkCancellation = checkCancellation)
        val gainMap = GainMapProcessor.generateGainMap(
            sdrLinear = sdrLinear,
            hdrLinear = finalHdr,
            maxGainMapLongEdge = 1024,
            multiChannel = false,
            checkCancellation = checkCancellation
        )

        val diagnostics = brackets.indices.map { k ->
            HdrBracketDiagnostics(
                sourceIndex = k,
                relativeEv = rawEvs[k],
                shiftX = shiftsX[k],
                shiftY = shiftsY[k],
                alignmentCorrelation = correlations[k],
                ghostedPixelPercent = (ghostCounts[k].toFloat() / n.toFloat()) * 100f
            )
        }

        onStageProgress?.invoke("Concluído", 1.0f)
        return HdrExposureMergeResult(
            mergedHdrBuffer = finalHdr,
            previewSdrBitmap = sdrBitmap,
            regeneratedGainMap = gainMap,
            referenceIndex = refIndex,
            exposureSpreadEv = spreadEv,
            peakHeadroomStops = finalHdr.peakStopsAboveSdrWhite(),
            brackets = diagnostics,
            warningNotePt = metadataEstimatedWarning
        )
    }

    private fun hatWeight(y: Float, maxChannel: Float, ev: Float, minEv: Float, maxEv: Float): Float {
        // Hard-reject clipped highlights EXCEPT in the darkest bracket (so brightest highlights keep signal)
        if (maxChannel >= 0.985f && ev > minEv + 0.05f) return 0f
        // Down-weight noisy deep shadows EXCEPT in the brightest bracket
        if (y <= 0.005f && ev < maxEv - 0.05f) return 0.01f
        // Perceptual sRGB-space hat function peaks around midtones (sRGB 0.5 ~ linear 0.214)
        val s = ColorManagementEngine.linearToSrgb(y.coerceIn(0f, 1f).toDouble()).toFloat()
        val distFromMid = abs(s - 0.5f) * 2f // 0 at midtone, 1 at extremes
        val base = (1f - distFromMid * distFromMid).coerceIn(0.02f, 1f)
        return base * base
    }

    private fun computeMidtoneMeanLuminance(buf: HdrImageBuffer, lumW: FloatArray): Float {
        val step = max(1, min(buf.width, buf.height) / 64)
        var sum = 0.0
        var count = 0
        var y = 0
        while (y < buf.height) {
            val row = y * buf.width
            var x = 0
            while (x < buf.width) {
                val idx = row + x
                val l = lumW[0] * buf.r[idx] + lumW[1] * buf.g[idx] + lumW[2] * buf.b[idx]
                if (l in 0.005f..0.95f) {
                    sum += l
                    count++
                }
                x += step
            }
            y += step
        }
        return if (count > 0) (sum / count).toFloat() else 0.2f
    }

    private data class AlignmentEstimate(val dx: Int, val dy: Int, val correlation: Float)

    /**
     * Extracts a zero-mean unit-variance brightness-invariant grayscale map (using log-luminance)
     * so frames at different EVs align reliably via NCC.
     */
    private fun extractNormalizedGrayscale(buf: HdrImageBuffer, lumW: FloatArray): FloatArray {
        val n = buf.pixelCount
        val out = FloatArray(n)
        for (i in 0 until n) {
            val y = max(1e-4f, lumW[0] * buf.r[i] + lumW[1] * buf.g[i] + lumW[2] * buf.b[i])
            out[i] = ln(y.toDouble()).toFloat()
        }
        return out
    }

    /**
     * Coarse-to-fine 2-level translational alignment searching up to ±24 px in full resolution.
     */
    private fun estimateTranslationShift(
        ref: FloatArray,
        cand: FloatArray,
        w: Int,
        h: Int,
        checkCancellation: () -> Unit
    ): AlignmentEstimate {
        val coarseScale = if (max(w, h) >= 256) 4 else if (max(w, h) >= 96) 2 else 1
        val cw = (w / coarseScale).coerceAtLeast(16)
        val ch = (h / coarseScale).coerceAtLeast(16)
        val refC = downsampleGray(ref, w, h, cw, ch)
        val candC = downsampleGray(cand, w, h, cw, ch)

        val maxCoarseShift = (min(cw, ch) / 8).coerceIn(2, 8)
        var bestDxC = 0
        var bestDyC = 0
        var bestCorr = -2f

        for (dy in -maxCoarseShift..maxCoarseShift) {
            checkCancellation()
            for (dx in -maxCoarseShift..maxCoarseShift) {
                val c = computeNcc(refC, candC, cw, ch, dx, dy)
                if (c > bestCorr) {
                    bestCorr = c
                    bestDxC = dx
                    bestDyC = dy
                }
            }
        }

        if (coarseScale == 1) {
            return AlignmentEstimate(bestDxC, bestDyC, bestCorr)
        }

        // Refine at full resolution around coarse estimate
        val baseDx = bestDxC * coarseScale
        val baseDy = bestDyC * coarseScale
        var bestDx = baseDx
        var bestDy = baseDy
        var fineBest = -2f
        val refineRadius = coarseScale

        for (dy in (baseDy - refineRadius)..(baseDy + refineRadius)) {
            checkCancellation()
            for (dx in (baseDx - refineRadius)..(baseDx + refineRadius)) {
                val c = computeNcc(ref, cand, w, h, dx, dy, stride = max(1, min(w, h) / 96))
                if (c > fineBest) {
                    fineBest = c
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        return AlignmentEstimate(bestDx, bestDy, max(fineBest, bestCorr))
    }

    private fun downsampleGray(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val out = FloatArray(dw * dh)
        for (y in 0 until dh) {
            val sy = ((y + 0.5f) * sh / dh).toInt().coerceIn(0, sh - 1)
            val sRow = sy * sw
            val dRow = y * dw
            for (x in 0 until dw) {
                val sx = ((x + 0.5f) * sw / dw).toInt().coerceIn(0, sw - 1)
                out[dRow + x] = src[sRow + sx]
            }
        }
        return out
    }

    private fun computeNcc(
        a: FloatArray,
        b: FloatArray,
        w: Int,
        h: Int,
        dx: Int,
        dy: Int,
        stride: Int = 1
    ): Float {
        val xStart = max(0, -dx)
        val xEnd = min(w, w - dx)
        val yStart = max(0, -dy)
        val yEnd = min(h, h - dy)
        if (xEnd - xStart < 8 || yEnd - yStart < 8) return -1f

        var sumA = 0.0; var sumB = 0.0; var cnt = 0
        var y = yStart
        while (y < yEnd) {
            var x = xStart
            while (x < xEnd) {
                sumA += a[y * w + x]
                sumB += b[(y + dy) * w + (x + dx)]
                cnt++
                x += stride
            }
            y += stride
        }
        if (cnt < 16) return -1f
        val meanA = sumA / cnt
        val meanB = sumB / cnt

        var num = 0.0; var denA = 0.0; var denB = 0.0
        y = yStart
        while (y < yEnd) {
            var x = xStart
            while (x < xEnd) {
                val da = a[y * w + x] - meanA
                val db = b[(y + dy) * w + (x + dx)] - meanB
                num += da * db
                denA += da * da
                denB += db * db
                x += stride
            }
            y += stride
        }
        val denom = sqrt(denA * denB)
        return if (denom > 1e-9) (num / denom).toFloat() else 0f
    }
}
