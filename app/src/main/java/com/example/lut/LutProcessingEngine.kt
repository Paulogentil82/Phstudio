package com.example.lut

import com.example.domain.model.ColorProfile
import com.example.domain.model.LutInterpolationMode
import com.example.domain.model.LutSettings
import com.example.domain.model.ParsedCubeLut
import java.util.LinkedHashMap

/**
 * Modular, float-precision 1D/3D LUT processing engine compatible with [com.example.imageprocessing.ImageProcessingEngine].
 *
 * Features:
 * - Bounded memory-aware LRU cache (default 16 MB) for parsed LUT tables.
 * - Optional external loader callback for user-imported `.cube` files; resolves all 20 built-in LUTs automatically.
 * - Exact input domain normalization (`DOMAIN_MIN` / `DOMAIN_MAX`) with safe clamping.
 * - Full support for 1D, 3D, and combined 1D+3D LUTs.
 * - Both Trilinear and Tetrahedral (6-simplex) 3D interpolation in 32-bit float precision.
 * - Optional input color-profile round-trip conversion (sRGB, Rec.709, Display P3, Adobe RGB, Linear RGB).
 * - Linear intensity blending (0% = guaranteed no-op, 100% = full LUT transform).
 */
class LutProcessingEngine(
    private val maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES
) {
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, ParsedCubeLut>(16, 0.75f, true) {}
    private var currentCacheBytes: Long = 0L

    /**
     * External resolver injected by [com.example.data.repository.LutRepository] to load user-imported `.cube` files by ID.
     */
    @Volatile
    var lutLoader: ((String) -> ParsedCubeLut?)? = null

    fun putCachedLut(id: String, lut: ParsedCubeLut) {
        val bytes = lut.approximateMemoryBytes.coerceAtLeast(1024L)
        if (bytes > maxCacheBytes) return
        synchronized(cacheLock) {
            cache.remove(id)?.let { currentCacheBytes -= it.approximateMemoryBytes.coerceAtLeast(1024L) }
            cache[id] = lut
            currentCacheBytes += bytes
            trimCacheLocked()
        }
    }

    fun evict(id: String) {
        synchronized(cacheLock) {
            cache.remove(id)?.let {
                currentCacheBytes = (currentCacheBytes - it.approximateMemoryBytes.coerceAtLeast(1024L)).coerceAtLeast(0L)
            }
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            cache.clear()
            currentCacheBytes = 0L
        }
    }

    fun cachedBytes(): Long = synchronized(cacheLock) { currentCacheBytes }

    fun resolveLut(lutId: String?): ParsedCubeLut? {
        if (lutId.isNullOrBlank()) return null
        synchronized(cacheLock) {
            cache[lutId]?.let { return it }
        }
        val loaded = BuiltInLutsLibrary.generateParsedLut(lutId)
            ?: lutLoader?.invoke(lutId)
            ?: return null
        putCachedLut(lutId, loaded)
        return loaded
    }

    private fun trimCacheLocked() {
        val iterator = cache.entries.iterator()
        while (currentCacheBytes > maxCacheBytes && iterator.hasNext()) {
            val eldest = iterator.next()
            currentCacheBytes = (currentCacheBytes - eldest.value.approximateMemoryBytes.coerceAtLeast(1024L)).coerceAtLeast(0L)
            iterator.remove()
        }
    }

    fun isLutResolvable(lutId: String?): Boolean {
        if (lutId.isNullOrBlank()) return true
        return resolveLut(lutId) != null
    }

    /**
     * Applies [settings] in-place to float RGB tile buffers (`0f..1f` working sRGB).
     * Guaranteed no-op when intensity <= 0.01% or lutId is null/blank.
     *
     * When [strictRequireLut] is true (used by export and strict validation), throws
     * [com.example.domain.model.MissingLutDependencyException] instead of silently skipping
     * an unresolvable LUT dependency.
     */
    fun applyLutFloat(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        count: Int,
        settings: LutSettings,
        preloadedLut: ParsedCubeLut? = null,
        strictRequireLut: Boolean = false
    ) {
        if (settings.isNeutral()) return
        val lut = preloadedLut ?: resolveLut(settings.lutId)
        if (lut == null) {
            if (strictRequireLut && !settings.lutId.isNullOrBlank()) {
                throw com.example.domain.model.MissingLutDependencyException(settings.lutId)
            }
            return
        }
        val strength = (settings.intensity / 100f).coerceIn(0f, 1f)
        if (strength <= 0.0001f) return

        val inProfile = settings.inputColorProfile
        val outProfile = settings.effectiveOutputColorProfile
        val inTransfer = settings.effectiveInputTransferFunction
        val outTransfer = settings.effectiveOutputTransferFunction

        val convertInput = (inProfile != ColorProfile.SRGB || inTransfer != com.example.domain.model.TransferFunction.SRGB) &&
            inProfile.isSupportedForProcessing && inTransfer.isSupportedForProcessing
        val convertOutput = (outProfile != ColorProfile.SRGB || outTransfer != com.example.domain.model.TransferFunction.SRGB) &&
            outProfile.isSupportedForProcessing && outTransfer.isSupportedForProcessing
        val useTetrahedral = settings.interpolation == LutInterpolationMode.TETRAHEDRAL

        val table1D = lut.table1D
        val size1D = lut.size1D
        val table3D = lut.table3D
        val size3D = lut.size3D

        val minR = lut.domainMin[0]
        val minG = lut.domainMin[1]
        val minB = lut.domainMin[2]
        val invRangeR = 1f / (lut.domainMax[0] - minR).coerceAtLeast(1e-6f)
        val invRangeG = 1f / (lut.domainMax[1] - minG).coerceAtLeast(1e-6f)
        val invRangeB = 1f / (lut.domainMax[2] - minB).coerceAtLeast(1e-6f)

        val rgb = FloatArray(3)
        val outRgb = FloatArray(3)

        for (i in 0 until count) {
            val origR = rBuf[i]
            val origG = gBuf[i]
            val origB = bBuf[i]

            rgb[0] = origR
            rgb[1] = origG
            rgb[2] = origB

            if (convertInput) {
                ColorSpaceConverter.srgbToProfile(rgb, inProfile, inTransfer)
            }

            // Normalize input domain [domainMin..domainMax] -> [0..1]
            var r = ((rgb[0] - minR) * invRangeR).coerceIn(0f, 1f)
            var g = ((rgb[1] - minG) * invRangeG).coerceAtLeast(0f).coerceAtMost(1f)
            var b = ((rgb[2] - minB) * invRangeB).coerceIn(0f, 1f)

            // 1D LUT stage (independent per-channel linear interpolation)
            if (table1D != null && size1D >= 2) {
                r = eval1DChannel(table1D, size1D, 0, r).coerceIn(0f, 1f)
                g = eval1DChannel(table1D, size1D, 1, g).coerceIn(0f, 1f)
                b = eval1DChannel(table1D, size1D, 2, b).coerceIn(0f, 1f)
            }

            // 3D LUT stage
            if (table3D != null && size3D >= 2) {
                if (useTetrahedral) {
                    eval3DTetrahedral(table3D, size3D, r, g, b, outRgb)
                } else {
                    eval3DTrilinear(table3D, size3D, r, g, b, outRgb)
                }
                rgb[0] = outRgb[0]
                rgb[1] = outRgb[1]
                rgb[2] = outRgb[2]
            } else {
                rgb[0] = r
                rgb[1] = g
                rgb[2] = b
            }

            if (convertOutput) {
                ColorSpaceConverter.profileToSrgb(rgb, outProfile, outTransfer)
            }

            val finalR = rgb[0].coerceIn(0f, 1f)
            val finalG = rgb[1].coerceIn(0f, 1f)
            val finalB = rgb[2].coerceIn(0f, 1f)

            if (strength >= 0.9999f) {
                rBuf[i] = finalR
                gBuf[i] = finalG
                bBuf[i] = finalB
            } else {
                rBuf[i] = (origR + (finalR - origR) * strength).coerceIn(0f, 1f)
                gBuf[i] = (origG + (finalG - origG) * strength).coerceIn(0f, 1f)
                bBuf[i] = (origB + (finalB - origB) * strength).coerceIn(0f, 1f)
            }
        }
    }

    /**
     * Convenience helper for single-pixel evaluation (used by color-science & interpolation unit tests).
     */
    fun applySinglePixel(
        rgb: FloatArray,
        lut: ParsedCubeLut,
        settings: LutSettings
    ) {
        val rBuf = floatArrayOf(rgb[0])
        val gBuf = floatArrayOf(rgb[1])
        val bBuf = floatArrayOf(rgb[2])
        applyLutFloat(rBuf, gBuf, bBuf, 1, settings, preloadedLut = lut)
        rgb[0] = rBuf[0]
        rgb[1] = gBuf[0]
        rgb[2] = bBuf[0]
    }

    private fun eval1DChannel(table: FloatArray, size: Int, channel: Int, value: Float): Float {
        val maxIdx = size - 1
        val pos = value.coerceIn(0f, 1f) * maxIdx
        val i0 = pos.toInt().coerceIn(0, maxIdx)
        val i1 = (i0 + 1).coerceAtMost(maxIdx)
        val frac = pos - i0
        val v0 = table[i0 * 3 + channel]
        val v1 = table[i1 * 3 + channel]
        return v0 + (v1 - v0) * frac
    }

    private fun eval3DTrilinear(
        table: FloatArray,
        size: Int,
        r: Float,
        g: Float,
        b: Float,
        out: FloatArray
    ) {
        val maxIdx = size - 1
        val rf = r * maxIdx
        val gf = g * maxIdx
        val bf = b * maxIdx

        val r0 = rf.toInt().coerceIn(0, maxIdx)
        val g0 = gf.toInt().coerceIn(0, maxIdx)
        val b0 = bf.toInt().coerceIn(0, maxIdx)
        val r1 = (r0 + 1).coerceAtMost(maxIdx)
        val g1 = (g0 + 1).coerceAtMost(maxIdx)
        val b1 = (b0 + 1).coerceAtMost(maxIdx)

        val dr = rf - r0
        val dg = gf - g0
        val db = bf - b0

        val i000 = ((b0 * size + g0) * size + r0) * 3
        val i100 = ((b0 * size + g0) * size + r1) * 3
        val i010 = ((b0 * size + g1) * size + r0) * 3
        val i110 = ((b0 * size + g1) * size + r1) * 3
        val i001 = ((b1 * size + g0) * size + r0) * 3
        val i101 = ((b1 * size + g0) * size + r1) * 3
        val i011 = ((b1 * size + g1) * size + r0) * 3
        val i111 = ((b1 * size + g1) * size + r1) * 3

        for (c in 0..2) {
            val c00 = table[i000 + c] + (table[i100 + c] - table[i000 + c]) * dr
            val c10 = table[i010 + c] + (table[i110 + c] - table[i010 + c]) * dr
            val c01 = table[i001 + c] + (table[i101 + c] - table[i001 + c]) * dr
            val c11 = table[i011 + c] + (table[i111 + c] - table[i011 + c]) * dr

            val c0 = c00 + (c10 - c00) * dg
            val c1 = c01 + (c11 - c01) * dg
            out[c] = c0 + (c1 - c0) * db
        }
    }

    /**
     * Standard 6-simplex tetrahedral 3D LUT interpolation.
     * Preserves neutral gray axis linearity and minimizes hue distortion compared to trilinear.
     */
    private fun eval3DTetrahedral(
        table: FloatArray,
        size: Int,
        r: Float,
        g: Float,
        b: Float,
        out: FloatArray
    ) {
        val maxIdx = size - 1
        val rf = r * maxIdx
        val gf = g * maxIdx
        val bf = b * maxIdx

        val r0 = rf.toInt().coerceIn(0, maxIdx)
        val g0 = gf.toInt().coerceIn(0, maxIdx)
        val b0 = bf.toInt().coerceIn(0, maxIdx)
        val r1 = (r0 + 1).coerceAtMost(maxIdx)
        val g1 = (g0 + 1).coerceAtMost(maxIdx)
        val b1 = (b0 + 1).coerceAtMost(maxIdx)

        val dr = rf - r0
        val dg = gf - g0
        val db = bf - b0

        val i000 = ((b0 * size + g0) * size + r0) * 3
        val i111 = ((b1 * size + g1) * size + r1) * 3

        if (dr >= dg) {
            if (dg >= db) {
                // Tetra 1: dr >= dg >= db
                val i100 = ((b0 * size + g0) * size + r1) * 3
                val i110 = ((b0 * size + g1) * size + r1) * 3
                for (c in 0..2) {
                    val v000 = table[i000 + c]
                    val v100 = table[i100 + c]
                    val v110 = table[i110 + c]
                    val v111 = table[i111 + c]
                    out[c] = v000 + (v100 - v000) * dr + (v110 - v100) * dg + (v111 - v110) * db
                }
            } else if (dr >= db) {
                // Tetra 2: dr >= db > dg
                val i100 = ((b0 * size + g0) * size + r1) * 3
                val i101 = ((b1 * size + g0) * size + r1) * 3
                for (c in 0..2) {
                    val v000 = table[i000 + c]
                    val v100 = table[i100 + c]
                    val v101 = table[i101 + c]
                    val v111 = table[i111 + c]
                    out[c] = v000 + (v100 - v000) * dr + (v101 - v100) * db + (v111 - v101) * dg
                }
            } else {
                // Tetra 3: db > dr >= dg
                val i001 = ((b1 * size + g0) * size + r0) * 3
                val i101 = ((b1 * size + g0) * size + r1) * 3
                for (c in 0..2) {
                    val v000 = table[i000 + c]
                    val v001 = table[i001 + c]
                    val v101 = table[i101 + c]
                    val v111 = table[i111 + c]
                    out[c] = v000 + (v001 - v000) * db + (v101 - v001) * dr + (v111 - v101) * dg
                }
            }
        } else {
            if (dr >= db) {
                // Tetra 4: dg > dr >= db
                val i010 = ((b0 * size + g1) * size + r0) * 3
                val i110 = ((b0 * size + g1) * size + r1) * 3
                for (c in 0..2) {
                    val v000 = table[i000 + c]
                    val v010 = table[i010 + c]
                    val v110 = table[i110 + c]
                    val v111 = table[i111 + c]
                    out[c] = v000 + (v010 - v000) * dg + (v110 - v010) * dr + (v111 - v110) * db
                }
            } else if (dg >= db) {
                // Tetra 5: dg >= db > dr
                val i010 = ((b0 * size + g1) * size + r0) * 3
                val i011 = ((b1 * size + g1) * size + r0) * 3
                for (c in 0..2) {
                    val v000 = table[i000 + c]
                    val v010 = table[i010 + c]
                    val v011 = table[i011 + c]
                    val v111 = table[i111 + c]
                    out[c] = v000 + (v010 - v000) * dg + (v011 - v010) * db + (v111 - v011) * dr
                }
            } else {
                // Tetra 6: db > dg > dr
                val i001 = ((b1 * size + g0) * size + r0) * 3
                val i011 = ((b1 * size + g1) * size + r0) * 3
                for (c in 0..2) {
                    val v000 = table[i000 + c]
                    val v001 = table[i001 + c]
                    val v011 = table[i011 + c]
                    val v111 = table[i111 + c]
                    out[c] = v000 + (v001 - v000) * db + (v011 - v001) * dg + (v111 - v011) * dr
                }
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_CACHE_BYTES: Long = 16L * 1024L * 1024L
    }
}
