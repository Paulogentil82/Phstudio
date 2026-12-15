package com.example.hdr

import com.example.domain.model.HdrTransferFunction
import com.example.domain.model.ToneMappingAlgorithm
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Parameters controlling the PH Studio 1.7 HDR Tone Mapping Engine.
 */
data class HdrToneMappingParams(
    val algorithm: ToneMappingAlgorithm = ToneMappingAlgorithm.BT2390_EETF,
    val exposureEv: Float = 0f,
    val highlightCompression: Float = 0.35f,  // 0..1
    val localContrast: Float = 0f,            // -0.5..1.0
    val colorPreservation: Float = 0.75f,     // 0..1 (1 = pure luminance-ratio, 0 = per-channel)
    val sdrWhitePoint: Float = 1.0f,          // 0.6..1.4
    val targetPeakLinear: Float = 1.0f,       // 1.0 for SDR target, >1.0 for HDR peak limit
    val intensity: Float = 1.0f,              // 0..1
    val clipProtection: Boolean = true
)

/**
 * Numerically validated, monotonic HDR Tone Mapping Engine for PH Studio 1.7.
 *
 * Implements five operators:
 * - [ToneMappingAlgorithm.REINHARD_EXTENDED]: luminance-extended Reinhard with adjustable white point.
 * - [ToneMappingAlgorithm.FILMIC_ACES]: smooth ACES RRT/ODT fitted curve with natural highlight roll-off.
 * - [ToneMappingAlgorithm.HABLE_UNCHARTED]: classic filmic shoulder/toe curve normalized to white point.
 * - [ToneMappingAlgorithm.BT2390_EETF]: ITU-R BT.2390 Hermite-spline EETF compressing smoothly above knee.
 * - [ToneMappingAlgorithm.LOCAL_ADAPTIVE]: edge-preserving multi-scale local contrast + BT.2390 highlight roll-off.
 *
 * All scalar curve operators are strictly monotonically non-decreasing for `x >= 0`, preserve
 * zero black (`f(0) == 0`), and avoid hue twists via configurable luminance-ratio color preservation.
 */
object HdrToneMappingEngine {

    /**
     * Evaluates the pure scalar tone-mapping curve `L_in >= 0 -> L_out in [0..targetPeak]`
     * for unit tests, monotonicity verification, and pixel evaluation.
     */
    fun evalScalarCurve(
        xInput: Double,
        algorithm: ToneMappingAlgorithm,
        targetPeak: Double = 1.0,
        highlightCompression: Double = 0.35,
        whitePointInput: Double = 4.0
    ): Double {
        val x = max(0.0, xInput)
        if (x <= 0.0) return 0.0
        val peak = max(0.1, targetPeak)
        val comp = highlightCompression.coerceIn(0.0, 1.0)
        // Effective source white increases with lower compression and higher headroom
        val Lw = max(peak * 1.15, whitePointInput * (1.2 - 0.5 * comp))

        return when (algorithm) {
            ToneMappingAlgorithm.REINHARD_EXTENDED -> {
                // Extended Reinhard normalized to [0..peak]
                val u = x / peak
                val uWhite = max(1.25, Lw / peak)
                val mapped = (u * (1.0 + u / (uWhite * uWhite))) / (1.0 + u)
                (mapped * peak).coerceIn(0.0, peak)
            }

            ToneMappingAlgorithm.FILMIC_ACES -> {
                // Narkowicz ACES fitted curve, scaled so peak is approached asymptotically without dipping
                val u = (x / peak) * (0.85 + 0.35 * comp)
                val a = 2.51
                val b = 0.03
                val c = 2.43
                val d = 0.59
                val e = 0.14
                val mapped = ((u * (a * u + b)) / (u * (c * u + d) + e)).coerceIn(0.0, 1.0)
                mapped * peak
            }

            ToneMappingAlgorithm.HABLE_UNCHARTED -> {
                fun hable(v: Double): Double {
                    val A = 0.15; val B = 0.50; val C = 0.10; val D = 0.20; val E = 0.02; val F = 0.30
                    return ((v * (A * v + C * B) + D * E) / (v * (A * v + B) + D * F)) - E / F
                }
                val u = (x / peak) * (1.4 + 0.6 * comp)
                val wScale = max(1e-6, hable(max(2.0, Lw / peak) * (1.4 + 0.6 * comp)))
                val mapped = (hable(u) / wScale).coerceIn(0.0, 1.0)
                mapped * peak
            }

            ToneMappingAlgorithm.BT2390_EETF,
            ToneMappingAlgorithm.LOCAL_ADAPTIVE -> {
                // ITU-R BT.2390 Hermite-spline EETF operating in normalized luminance domain:
                // Linear 1:1 below knee KS; smooth C1 monotonic Hermite roll-off from KS to peak.
                val ks = (peak * (0.82 - 0.38 * comp)).coerceIn(0.25 * peak, 0.90 * peak)
                if (x <= ks) {
                    x
                } else {
                    val maxSrc = max(Lw, peak * 2.0)
                    val span = max(1e-5, maxSrc - ks)
                    val t = ((x - ks) / span).coerceIn(0.0, 1.0)
                    val t2 = t * t
                    val t3 = t2 * t
                    // Hermite spline: P(0) = ks, P'(0) = 1.0 (in t-units: span), P(1) = peak, P'(1) = 0
                    // Clamp initial tangent <= 2*(peak - ks) so the spline is GUARANTEED strictly monotonic!
                    val m0 = min(span, 2.5 * (peak - ks))
                    val p = (2.0 * t3 - 3.0 * t2 + 1.0) * ks +
                        (t3 - 2.0 * t2 + t) * m0 +
                        (-2.0 * t3 + 3.0 * t2) * peak
                    p.coerceIn(ks, peak)
                }
            }
        }
    }

    /**
     * Applies full HDR tone mapping to a linear [HdrImageBuffer], returning a new linear [HdrImageBuffer]
     * whose peak luminance is mapped cleanly into `[0..params.targetPeakLinear]`.
     */
    fun applyToneMapping(
        source: HdrImageBuffer,
        params: HdrToneMappingParams,
        checkCancellation: () -> Unit = {}
    ): HdrImageBuffer = mapInBands(source, params, reuseInput = false, checkCancellation)

    internal fun mapInBands(
        source: HdrImageBuffer,
        params: HdrToneMappingParams,
        reuseInput: Boolean,
        checkCancellation: () -> Unit,
        globalMaxLuminance: Float? = null
    ): HdrImageBuffer {
        val w = source.width
        val h = source.height
        val n = source.pixelCount
        val out = if (reuseInput) {
            HdrImageBuffer(w, h, source.r, source.g, source.b, source.colorSpace,
                HdrTransferFunction.LINEAR, params.targetPeakLinear > 1.05f,
                params.sdrWhitePoint, source.sourceBitDepth)
        } else HdrImageBuffer.allocate(
            width = w,
            height = h,
            colorSpace = source.colorSpace,
            transferFunction = HdrTransferFunction.LINEAR,
            isSceneReferred = params.targetPeakLinear > 1.05f,
            sdrWhiteReference = params.sdrWhitePoint,
            sourceBitDepth = source.sourceBitDepth
        )

        val expGain = 2.0.pow(params.exposureEv.toDouble())
        val whiteAnchor = 1.0 / params.sdrWhitePoint.coerceIn(0.5f, 2.0f).toDouble()
        val combinedGain = expGain * whiteAnchor
        val lumW = ColorManagementEngine.luminanceWeights(source.colorSpace)
        val peakObserved = max((globalMaxLuminance ?: source.maxLuminance(checkCancellation)).toDouble() * combinedGain, params.targetPeakLinear * 1.5)

        // Optional edge-preserving local log-luminance detail layer for LOCAL_ADAPTIVE or localContrast != 0
        val useLocalContrast = abs(params.localContrast) > 0.01f || params.algorithm == ToneMappingAlgorithm.LOCAL_ADAPTIVE
        val localBaseLogY: FloatArray? = if (useLocalContrast && w >= 4 && h >= 4) {
            computeEdgeAwareBaseLogLuminance(source, combinedGain.toFloat(), lumW, checkCancellation)
        } else null

        val colorPres = params.colorPreservation.coerceIn(0f, 1f).toDouble()
        val intensity = params.intensity.coerceIn(0f, 1f).toDouble()
        val targetPeak = params.targetPeakLinear.coerceAtLeast(0.5f).toDouble()
        val comp = params.highlightCompression.coerceIn(0f, 1f).toDouble()
        val localStrength = if (params.algorithm == ToneMappingAlgorithm.LOCAL_ADAPTIVE) {
            (0.25f + params.localContrast * 0.65f).coerceIn(-0.4f, 0.9f)
        } else {
            (params.localContrast * 0.65f).coerceIn(-0.4f, 0.9f)
        }

        val bandPixels = maxOf(w, (65536 / w) * w)
        for (bandStart in 0 until n step bandPixels) {
            checkCancellation()
            for (i in bandStart until min(n, bandStart + bandPixels)) {
                var r = max(0.0, source.r[i] * combinedGain)
                var g = max(0.0, source.g[i] * combinedGain)
                var b = max(0.0, source.b[i] * combinedGain)

                var y = max(0.0, lumW[0] * r + lumW[1] * g + lumW[2] * b)
                if (localBaseLogY != null && y > 1e-6) {
                    val logY = ln(y + 1e-4)
                    val base = localBaseLogY[i].toDouble()
                    val detail = (logY - base).coerceIn(-1.2, 1.2)
                    val boost = exp(detail * localStrength.toDouble()).coerceIn(0.45, 2.2)
                    r *= boost; g *= boost; b *= boost; y *= boost
                }

                if (intensity <= 1e-4) {
                    out.r[i] = if (params.clipProtection) min(r, targetPeak).toFloat() else r.toFloat()
                    out.g[i] = if (params.clipProtection) min(g, targetPeak).toFloat() else g.toFloat()
                    out.b[i] = if (params.clipProtection) min(b, targetPeak).toFloat() else b.toFloat()
                    continue
                }

                // 1. Pure luminance-ratio tone mapping (preserves hue & saturation cleanly)
                val yMapped = evalScalarCurve(y, params.algorithm, targetPeak, comp, peakObserved)
                val lumScale = if (y > 1e-7) yMapped / y else 0.0
                val lrR = r * lumScale
                val lrG = g * lumScale
                val lrB = b * lumScale

                // 2. Per-channel tone mapping (gentle highlight desaturation toward white at extreme peaks)
                val pcR = evalScalarCurve(r, params.algorithm, targetPeak, comp, peakObserved)
                val pcG = evalScalarCurve(g, params.algorithm, targetPeak, comp, peakObserved)
                val pcB = evalScalarCurve(b, params.algorithm, targetPeak, comp, peakObserved)

                // Blend per-channel & luminance-preserving according to colorPreservation
                var tmR = pcR + (lrR - pcR) * colorPres
                var tmG = pcG + (lrG - pcG) * colorPres
                var tmB = pcB + (lrB - pcB) * colorPres

                // Blend with untonemapped by intensity
                var finR = r + (tmR - r) * intensity
                var finG = g + (tmG - g) * intensity
                var finB = b + (tmB - b) * intensity

                if (params.clipProtection) {
                    val maxC = max(finR, max(finG, finB))
                    if (maxC > targetPeak) {
                        // Preserve chroma ratio while pulling peak cleanly into targetPeak
                        val s = targetPeak / maxC
                        finR *= s; finG *= s; finB *= s
                    }
                }

                out.r[i] = max(0.0, finR).toFloat()
                out.g[i] = max(0.0, finG).toFloat()
                out.b[i] = max(0.0, finB).toFloat()
            }

        }
        return out
    }

    /**
     * Computes a fast, separable edge-aware bilateral base layer in log-luminance space so
     * local contrast enhances micro-texture without introducing bright/dark edge halos.
     */
    private fun computeEdgeAwareBaseLogLuminance(
        src: HdrImageBuffer,
        gain: Float,
        lumW: FloatArray,
        checkCancellation: () -> Unit
    ): FloatArray {
        val w = src.width
        val h = src.height
        val n = src.pixelCount
        val logY = FloatArray(n)
        for (i in 0 until n) {
            val y = max(0f, (lumW[0] * src.r[i] + lumW[1] * src.g[i] + lumW[2] * src.b[i]) * gain)
            logY[i] = ln(y.toDouble() + 1e-4).toFloat()
        }

        val radius = (min(w, h) / 48).coerceIn(2, 8)
        val rangeSigma = 0.45f
        val invRange2 = 1f / (2f * rangeSigma * rangeSigma)
        val tmp = FloatArray(n)
        val base = FloatArray(n)

        // Horizontal edge-aware pass
        for (y in 0 until h) {
            if ((y and 63) == 0) checkCancellation()
            val row = y * w
            for (x in 0 until w) {
                val center = logY[row + x]
                var sum = 0f; var wSum = 0f
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                for (nx in x0..x1) {
                    val v = logY[row + nx]
                    val d = v - center
                    val wt = exp((-d * d * invRange2).toDouble()).toFloat()
                    sum += v * wt
                    wSum += wt
                }
                tmp[row + x] = if (wSum > 0f) sum / wSum else center
            }
        }

        // Vertical edge-aware pass
        for (y in 0 until h) {
            if ((y and 63) == 0) checkCancellation()
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            val row = y * w
            for (x in 0 until w) {
                val center = tmp[row + x]
                var sum = 0f; var wSum = 0f
                for (ny in y0..y1) {
                    val v = tmp[ny * w + x]
                    val d = v - center
                    val wt = exp((-d * d * invRange2).toDouble()).toFloat()
                    sum += v * wt
                    wSum += wt
                }
                base[row + x] = if (wSum > 0f) sum / wSum else center
            }
        }
        return base
    }
}
