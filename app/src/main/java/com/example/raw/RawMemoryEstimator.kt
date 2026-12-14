package com.example.raw

import com.example.imageprocessing.ImageDecoderUtil
import com.example.imageprocessing.InsufficientMemoryForDecodeException
import kotlin.math.max
import kotlin.math.sqrt

data class RawMemoryBudgetReport(
    val width: Int,
    val height: Int,
    val fileBytes: Long,
    val sensorBufferBytes: Long,
    val floatRgbBufferBytes: Long,
    val scratchAndOutputBytes: Long,
    val totalEstimatedBytes: Long,
    val availableHeapBytes: Long,
    val isFeasible: Boolean,
    val suggestedMaxEdge: Int
)

/**
 * Overflow-safe memory estimator for high-bit-depth RAW/DNG decoding, demosaicing, float-precision
 * processing, and 8-bit/16-bit export.
 *
 * Never silently falls back to embedded JPEG previews or silent resolution reductions when
 * memory is insufficient; instead throws [InsufficientMemoryForDecodeException] with clear
 * memory diagnostics and a safe suggested long edge.
 */
object RawMemoryEstimator {

    const val MAX_RAW_FILE_BYTES: Long = 220L * 1024L * 1024L // 220 MB safety bound
    const val MAX_RAW_DIMENSION: Int = 20_000                 // 20,000 px max axis
    const val MAX_RAW_PIXELS: Long = 220_000_000L             // 220 MP ceiling

    private const val TILE_SCRATCH_OVERHEAD_BYTES = 16L * 1024L * 1024L

    fun validateDimensions(width: Int, height: Int) {
        if (width <= 0 || height <= 0) {
            throw RawDecodeException("Dimensões RAW inválidas: ${width}×${height}.")
        }
        if (width > MAX_RAW_DIMENSION || height > MAX_RAW_DIMENSION) {
            throw RawDecodeException("Dimensões RAW excedem o limite de segurança ($MAX_RAW_DIMENSION px).")
        }
        val pixels = try {
            Math.multiplyExact(width.toLong(), height.toLong())
        } catch (_: ArithmeticException) {
            throw RawDecodeException("Overflow de dimensões ao validar arquivo RAW.")
        }
        if (pixels > MAX_RAW_PIXELS) {
            throw RawDecodeException("Resolução RAW excede o limite de segurança (${MAX_RAW_PIXELS / 1_000_000L} MP).")
        }
    }

    fun estimate(
        width: Int,
        height: Int,
        samplesPerPixel: Int,
        fileSizeBytes: Long,
        for16BitExport: Boolean = false,
        availableHeapBytes: Long = ImageDecoderUtil.queryAvailableHeapBytes()
    ): RawMemoryBudgetReport {
        validateDimensions(width, height)
        val pixels = Math.multiplyExact(width.toLong(), height.toLong())
        val sensorBytes = Math.multiplyExact(pixels, samplesPerPixel.coerceIn(1, 3).toLong() * 4L)
        val floatRgbBytes = Math.multiplyExact(pixels, 12L) // 3 x Float (4 bytes)
        val outputBytes = if (for16BitExport) {
            Math.multiplyExact(pixels, 6L) // 3 x 16-bit RGB
        } else {
            Math.multiplyExact(pixels, 4L) // ARGB_8888
        }
        val scratchAndOut = outputBytes + TILE_SCRATCH_OVERHEAD_BYTES
        val total = fileSizeBytes.coerceAtLeast(0L) + sensorBytes + floatRgbBytes + scratchAndOut

        val safeBudget = (availableHeapBytes * 0.82).toLong().coerceAtLeast(32L * 1024L * 1024L)
        val feasible = total <= safeBudget

        val suggestedEdge = if (feasible) {
            max(width, height)
        } else {
            val bytesPerPixel = samplesPerPixel.coerceIn(1, 3) * 4L + 12L + if (for16BitExport) 6L else 4L
            val usable = (safeBudget - TILE_SCRATCH_OVERHEAD_BYTES - fileSizeBytes.coerceAtMost(safeBudget / 3))
                .coerceAtLeast(8L * 1024L * 1024L)
            val maxPixels = usable / bytesPerPixel.coerceAtLeast(1L)
            val scale = sqrt(maxPixels.toDouble() / pixels.toDouble()).coerceIn(0.15, 0.95)
            val rawEdge = (max(width, height) * scale).toInt()
            when {
                rawEdge >= 3840 -> 3840
                rawEdge >= 2160 -> 2160
                rawEdge >= 1440 -> 1440
                else -> rawEdge.coerceIn(1080, 3840)
            }
        }

        return RawMemoryBudgetReport(
            width = width,
            height = height,
            fileBytes = fileSizeBytes,
            sensorBufferBytes = sensorBytes,
            floatRgbBufferBytes = floatRgbBytes,
            scratchAndOutputBytes = scratchAndOut,
            totalEstimatedBytes = total,
            availableHeapBytes = availableHeapBytes,
            isFeasible = feasible,
            suggestedMaxEdge = suggestedEdge
        )
    }

    fun requireWithinBudget(
        width: Int,
        height: Int,
        samplesPerPixel: Int,
        fileSizeBytes: Long,
        for16BitExport: Boolean = false,
        availableHeapOverride: Long? = null
    ): RawMemoryBudgetReport {
        val report = estimate(
            width = width,
            height = height,
            samplesPerPixel = samplesPerPixel,
            fileSizeBytes = fileSizeBytes,
            for16BitExport = for16BitExport,
            availableHeapBytes = availableHeapOverride ?: ImageDecoderUtil.queryAvailableHeapBytes()
        )
        if (!report.isFeasible) {
            throw InsufficientMemoryForDecodeException(
                requestedWidth = width,
                requestedHeight = height,
                suggestedMaxEdge = report.suggestedMaxEdge,
                estimatedRequiredBytes = report.totalEstimatedBytes,
                availableHeapBytes = report.availableHeapBytes
            )
        }
        return report
    }
}
