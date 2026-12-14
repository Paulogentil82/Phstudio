package com.example.optics

import com.example.domain.model.DefringeSettings
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Edge-aware **Defringe ("Remover franjas")** processor for PH Studio 1.6.
 *
 * Targets longitudinal/axial purple and green high-contrast highlight fringes WITHOUT globally
 * desaturating legitimate purple or green photographic subjects:
 * - Computes local Sobel luminance edge magnitude AND local bright-highlight proximity within a
 *   3-pixel neighborhood. Uniformly colored purple flowers or green foliage have low luminance edge
 *   contrast and therefore receive zero modification.
 * - Replaces chromatic fringe spill toward the edge-neutral luminance while preserving crisp detail.
 * - Supports interactive eyedropper hue sampling ([sampleFringeHueDegrees]) and optional preview
 *   overlay highlighting affected fringe pixels.
 */
object DefringeProcessor {

    /**
     * Applies edge-aware purple & green defringing in-place on a 32-bit float tile `(tileW, tileH)`.
     */
    fun applyDefringeTile(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        tileW: Int,
        tileH: Int,
        settings: DefringeSettings,
        showOverlay: Boolean = settings.showAffectedOverlay
    ) {
        if (settings.isNeutral() || tileW < 3 || tileH < 3) return
        val intensity = (settings.intensity / 100f).coerceIn(0f, 2f)
        val purpleStrength = ((settings.purpleAmount / 100f) * intensity).coerceIn(0f, 1.6f)
        val greenStrength = ((settings.greenAmount / 100f) * intensity).coerceIn(0f, 1.6f)
        if (purpleStrength <= 0.001f && greenStrength <= 0.001f) return

        val count = tileW * tileH
        val luma = FloatArray(count)
        for (i in 0 until count) {
            luma[i] = 0.2126f * rBuf[i] + 0.7152f * gBuf[i] + 0.0722f * bBuf[i]
        }

        // Edge sensitivity 0..100 maps threshold from 0.22 (strictest high-contrast edges) down to 0.045
        val edgeThresh = 0.22f - (settings.edgeSensitivity.coerceIn(0f, 100f) / 100f) * 0.175f

        val pMin = settings.purpleHueMin.coerceIn(200f, 320f)
        val pMax = settings.purpleHueMax.coerceIn(pMin + 5f, 358f)
        val gMin = settings.greenHueMin.coerceIn(55f, 145f)
        val gMax = settings.greenHueMax.coerceIn(gMin + 5f, 200f)

        val outR = rBuf.copyOf()
        val outG = gBuf.copyOf()
        val outB = bBuf.copyOf()

        for (y in 1 until tileH - 1) {
            val row = y * tileW
            val prevRow = row - tileW
            val nextRow = row + tileW
            for (x in 1 until tileW - 1) {
                val idx = row + x
                val r = rBuf[idx]
                val g = gBuf[idx]
                val b = bBuf[idx]

                val cMax = max(r, max(g, b))
                val cMin = min(r, min(g, b))
                val delta = cMax - cMin
                if (delta < 0.04f) continue // Already neutral gray

                // Compute HSV hue in [0..360)
                val hue = rgbToHueDegrees(r, g, b, cMax, delta)
                val pWeight = if (purpleStrength > 0.001f) hueRangeWeight(hue, pMin, pMax, 18f) * purpleStrength else 0f
                val gWeight = if (greenStrength > 0.001f) hueRangeWeight(hue, gMin, gMax, 18f) * greenStrength else 0f
                val hueWeight = max(pWeight, gWeight)
                if (hueWeight <= 0.001f) continue

                // Compute 3x3 Sobel luminance gradient AND local luminance contrast span
                val tl = luma[prevRow + x - 1]; val tc = luma[prevRow + x]; val tr = luma[prevRow + x + 1]
                val ml = luma[row + x - 1]; val mc = luma[idx]; val mr = luma[row + x + 1]
                val bl = luma[nextRow + x - 1]; val bc = luma[nextRow + x]; val br = luma[nextRow + x + 1]

                val gx = -tl + tr - 2f * ml + 2f * mr - bl + br
                val gy = -tl - 2f * tc - tr + bl + 2f * bc + br
                val gradMag = (abs(gx) + abs(gy)) * 0.25f

                val localMaxL = max(max(max(tl, tc), max(tr, ml)), max(max(mc, mr), max(bl, max(bc, br))))
                val localMinL = min(min(min(tl, tc), min(tr, ml)), min(min(mc, mr), min(bl, min(bc, br))))
                val localContrast = localMaxL - localMinL

                val edgeMetric = max(gradMag, localContrast * 0.85f)
                if (edgeMetric < edgeThresh) continue

                // Smooth ramp above edge threshold so transition into flat areas is artifact-free
                val edgeGate = ((edgeMetric - edgeThresh) / (edgeThresh * 0.45f + 0.03f)).coerceIn(0f, 1f)
                val sat = delta / cMax.coerceAtLeast(1e-4f)
                val fringeFactor = (hueWeight * edgeGate * (0.65f + 0.35f * sat)).coerceIn(0f, 1f)
                if (fringeFactor <= 0.01f) continue

                if (showOverlay) {
                    // Diagnostic overlay: vivid amber for purple fringe, vivid cyan for green fringe
                    val isPurple = pWeight >= gWeight
                    val ovR = if (isPurple) 1.0f else 0.0f
                    val ovG = if (isPurple) 0.65f else 0.92f
                    val ovB = if (isPurple) 0.05f else 0.95f
                    val a = (fringeFactor * 0.80f).coerceIn(0.25f, 0.85f)
                    outR[idx] = r * (1f - a) + ovR * a
                    outG[idx] = g * (1f - a) + ovG * a
                    outB[idx] = b * (1f - a) + ovB * a
                } else {
                    // Replace fringe chroma toward luminance-preserving local neutral while preserving detail
                    val targetR = mc
                    val targetG = mc
                    val targetB = mc
                    outR[idx] = (r * (1f - fringeFactor) + targetR * fringeFactor).coerceAtLeast(0f)
                    outG[idx] = (g * (1f - fringeFactor) + targetG * fringeFactor).coerceAtLeast(0f)
                    outB[idx] = (b * (1f - fringeFactor) + targetB * fringeFactor).coerceAtLeast(0f)
                }
            }
        }

        System.arraycopy(outR, 0, rBuf, 0, count)
        System.arraycopy(outG, 0, gBuf, 0, count)
        System.arraycopy(outB, 0, bBuf, 0, count)
    }

    /**
     * Samples the hue at `(nx, ny)` for the interactive Defringe Eyedropper and returns updated
     * [DefringeSettings] tuned around the sampled purple or green fringe hue.
     */
    fun sampleAndConfigureFromPixel(
        r: Float,
        g: Float,
        b: Float,
        current: DefringeSettings
    ): Pair<DefringeSettings, String> {
        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val delta = cMax - cMin
        if (delta < 0.05f) {
            return current to "Área amostrada é neutra; toque diretamente sobre uma franja roxa ou verde."
        }
        val hue = rgbToHueDegrees(r, g, b, cMax, delta)
        return if (hue in 60f..195f) {
            val hMin = (hue - 32f).coerceIn(55f, 145f)
            val hMax = (hue + 32f).coerceIn(hMin + 15f, 200f)
            current.copy(
                enabled = true,
                greenAmount = max(current.greenAmount, 55f),
                greenHueMin = hMin,
                greenHueMax = hMax,
                sampledHueDegrees = hue
            ) to "Franja verde amostrada (${hue.toInt()}°). Faixa verde ajustada automaticamente."
        } else {
            val clampedHue = if (hue < 60f) 335f else hue.coerceIn(215f, 345f)
            val hMin = (clampedHue - 35f).coerceIn(200f, 315f)
            val hMax = (clampedHue + 35f).coerceIn(hMin + 15f, 358f)
            current.copy(
                enabled = true,
                purpleAmount = max(current.purpleAmount, 55f),
                purpleHueMin = hMin,
                purpleHueMax = hMax,
                sampledHueDegrees = clampedHue
            ) to "Franja roxa/magenta amostrada (${clampedHue.toInt()}°). Faixa roxa ajustada automaticamente."
        }
    }

    internal fun rgbToHueDegrees(r: Float, g: Float, b: Float, cMax: Float, delta: Float): Float {
        if (delta <= 1e-6f) return 0f
        var h = when (cMax) {
            r -> ((g - b) / delta) % 6f
            g -> ((b - r) / delta) + 2f
            else -> ((r - g) / delta) + 4f
        } * 60f
        if (h < 0f) h += 360f
        return h
    }

    private fun hueRangeWeight(hue: Float, minDeg: Float, maxDeg: Float, featherDeg: Float): Float {
        if (hue in minDeg..maxDeg) return 1f
        val dMin = angularDistance(hue, minDeg)
        val dMax = angularDistance(hue, maxDeg)
        val d = min(dMin, dMax)
        if (d >= featherDeg) return 0f
        val t = 1f - d / featherDeg
        return t * t * (3f - 2f * t)
    }

    private fun angularDistance(a: Float, b: Float): Float {
        val diff = abs(a - b) % 360f
        return if (diff > 180f) 360f - diff else diff
    }
}
