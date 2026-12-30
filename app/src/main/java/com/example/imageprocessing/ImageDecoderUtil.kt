package com.example.imageprocessing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class DecodePolicy {
    /** Allows adaptive subsampling for interactive UI previews when constrained by memory. */
    ADAPTIVE_PREVIEW,
    /** Strict original-resolution decoding: NEVER silently reduces resolution on low memory. */
    STRICT_ORIGINAL
}

class InsufficientMemoryForDecodeException(
    val requestedWidth: Int,
    val requestedHeight: Int,
    val suggestedMaxEdge: Int,
    val estimatedRequiredBytes: Long,
    val availableHeapBytes: Long
) : RuntimeException(
    "Memória insuficiente para processar a foto na resolução original (${requestedWidth}×${requestedHeight} px). " +
        "Necessário ~${estimatedRequiredBytes / (1024 * 1024)} MB, disponível ~${availableHeapBytes / (1024 * 1024)} MB. " +
        "Você pode autorizar a exportação em ${suggestedMaxEdge} px."
)

data class DecodedImageMeta(
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val fileSizeBytes: Long
)

data class MemoryEstimate(
    val estimatedRequiredBytes: Long,
    val availableHeapBytes: Long,
    val isFeasible: Boolean,
    val suggestedMaxEdge: Int
)

object ImageDecoderUtil {

    private const val TILE_WORKING_OVERHEAD_BYTES = 28L * 1024L * 1024L

    /**
     * Estimates peak heap needed for source + tiled destination ARGB_8888 bitmaps + reusable tile buffers.
     */
    /** Reads a compressed source only when it fits the declared inspection budget. */
    internal fun readBounded(input: java.io.InputStream, limit: Int): ByteArray? {
        require(limit > 0)
        val output = java.io.ByteArrayOutputStream(minOf(limit, 65536))
        val chunk = ByteArray(65536)
        var remaining = limit
        while (remaining > 0) {
            val count = input.read(chunk, 0, minOf(chunk.size, remaining))
            if (count < 0) return output.toByteArray()
            if (count == 0) continue
            output.write(chunk, 0, count)
            remaining -= count
        }
        return if (input.read() == -1) output.toByteArray() else null
    }

    fun estimateExportMemory(
        width: Int,
        height: Int,
        availableHeapBytes: Long = queryAvailableHeapBytes()
    ): MemoryEstimate {
        val pixels = width.toLong().coerceAtLeast(1L) * height.toLong().coerceAtLeast(1L)
        // Source ARGB_8888 + destination ARGB_8888 + tiled float scratch overhead
        val bitmapPairBytes = pixels * 4L * 2L
        val required = bitmapPairBytes + TILE_WORKING_OVERHEAD_BYTES
        // Leave 15% safety headroom so ART GC does not thrash
        val safeBudget = (availableHeapBytes * 0.85).toLong().coerceAtLeast(32L * 1024L * 1024L)
        val feasible = required <= safeBudget

        val suggested = if (feasible) {
            max(width, height)
        } else {
            val usableForBitmaps = (safeBudget - TILE_WORKING_OVERHEAD_BYTES).coerceAtLeast(8L * 1024L * 1024L)
            val maxPixels = usableForBitmaps / 8L
            val scale = sqrt(maxPixels.toDouble() / pixels.toDouble()).coerceIn(0.15, 0.95)
            val rawEdge = (max(width, height) * scale).toInt()
            // Snap to clean photographic long-edge preset
            when {
                rawEdge >= 3840 -> 3840
                rawEdge >= 2160 -> 2160
                rawEdge >= 1440 -> 1440
                else -> rawEdge.coerceIn(1080, 3840)
            }
        }
        return MemoryEstimate(
            estimatedRequiredBytes = required,
            availableHeapBytes = availableHeapBytes,
            isFeasible = feasible,
            suggestedMaxEdge = suggested
        )
    }

    fun queryAvailableHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        val used = rt.totalMemory() - rt.freeMemory()
        return (rt.maxMemory() - used).coerceAtLeast(16L * 1024L * 1024L)
    }

    fun queryMetadata(context: Context, uri: Uri): DecodedImageMeta {
        var name = "Foto_${System.currentTimeMillis()}.jpg"
        var size = 0L
        val mime = context.contentResolver.getType(uri) ?: "image/jpeg"

        if (uri.scheme == "file") {
            val file = File(uri.path ?: "")
            if (file.exists()) {
                name = file.name
                size = file.length()
            }
        } else {
            runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) cursor.getString(nameIdx)?.let { name = it }
                        if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                    }
                }
            }
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }

        val exifOrientation = readExifOrientation(context, uri)
        val rotated = exifOrientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            exifOrientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSVERSE

        val outW = if (rotated) bounds.outHeight else bounds.outWidth
        val outH = if (rotated) bounds.outWidth else bounds.outHeight

        return DecodedImageMeta(
            displayName = name,
            mimeType = mime,
            width = max(0, outW),
            height = max(0, outH),
            fileSizeBytes = size
        )
    }

    /**
     * Decodes a URI into an sRGB ARGB_8888 Bitmap respecting EXIF orientation.
     * Under [DecodePolicy.STRICT_ORIGINAL], NEVER silently downscales on low memory — throws
     * [InsufficientMemoryForDecodeException] instead so the user must explicitly approve any resize.
     */
    fun decodeBitmap(
        context: Context,
        uri: Uri,
        maxLongEdge: Int?,
        policy: DecodePolicy = DecodePolicy.ADAPTIVE_PREVIEW,
        availableHeapOverride: Long? = null
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        val effectiveMaxEdge = if (policy == DecodePolicy.STRICT_ORIGINAL) null else maxLongEdge

        if (policy == DecodePolicy.STRICT_ORIGINAL) {
            val estimate = estimateExportMemory(
                width = srcW,
                height = srcH,
                availableHeapBytes = availableHeapOverride ?: queryAvailableHeapBytes()
            )
            if (!estimate.isFeasible) {
                throw InsufficientMemoryForDecodeException(
                    requestedWidth = srcW,
                    requestedHeight = srcH,
                    suggestedMaxEdge = estimate.suggestedMaxEdge,
                    estimatedRequiredBytes = estimate.estimatedRequiredBytes,
                    availableHeapBytes = estimate.availableHeapBytes
                )
            }
        }

        var sampleSize = 1
        if (effectiveMaxEdge != null && effectiveMaxEdge > 0) {
            val longEdge = max(srcW, srcH)
            while (longEdge / (sampleSize * 2) >= effectiveMaxEdge) {
                sampleSize *= 2
            }
        }

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }
        }

        val decoded = try {
            openStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: OutOfMemoryError) {
            if (policy == DecodePolicy.STRICT_ORIGINAL) {
                val est = estimateExportMemory(srcW, srcH)
                throw InsufficientMemoryForDecodeException(
                    requestedWidth = srcW,
                    requestedHeight = srcH,
                    suggestedMaxEdge = est.suggestedMaxEdge,
                    estimatedRequiredBytes = est.estimatedRequiredBytes,
                    availableHeapBytes = est.availableHeapBytes
                )
            }
            // Adaptive preview mode may safely step down sampling to keep editor responsive
            opts.inSampleSize = sampleSize * 2
            openStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } ?: return null

        val oriented = try {
            applyExifOrientation(decoded, readExifOrientation(context, uri))
        } catch (_: OutOfMemoryError) {
            decoded.recycle()
            if (policy == DecodePolicy.STRICT_ORIGINAL) {
                val est = estimateExportMemory(srcW, srcH)
                throw InsufficientMemoryForDecodeException(
                    requestedWidth = srcW,
                    requestedHeight = srcH,
                    suggestedMaxEdge = est.suggestedMaxEdge,
                    estimatedRequiredBytes = est.estimatedRequiredBytes,
                    availableHeapBytes = est.availableHeapBytes
                )
            }
            return null
        }

        if (effectiveMaxEdge != null && effectiveMaxEdge > 0) {
            val curLong = max(oriented.width, oriented.height)
            if (curLong > effectiveMaxEdge) {
                val scale = effectiveMaxEdge.toFloat() / curLong.toFloat()
                val newW = (oriented.width * scale).roundToInt().coerceAtLeast(1)
                val newH = (oriented.height * scale).roundToInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(oriented, newW, newH, true)
                if (scaled !== oriented) oriented.recycle()
                return scaled
            }
        }

        return oriented
    }

    /**
     * Copies a source image stream into app-private read-only original storage if a persistable
     * URI grant is unavailable, ensuring non-destructive projects always reopen reliably without
     * ever altering the user's gallery file.
     */
    fun ensureDurableOriginalUri(context: Context, uri: Uri, projectId: String): Uri {
        if (uri.scheme == "file") return uri

        val persistableGranted = runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        }.getOrDefault(false)

        if (persistableGranted) return uri

        val dir = File(context.filesDir, "originals").apply { mkdirs() }
        val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
        val queriedName = runCatching {
            var display: String? = null
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) display = c.getString(0)
            }
            display
        }.getOrNull() ?: uri.lastPathSegment
        val rawExt = queriedName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val ext = when {
            rawExt in setOf("dng", "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef") -> rawExt
            mime.contains("dng", ignoreCase = true) -> "dng"
            mime.contains("png", ignoreCase = true) -> "png"
            mime.contains("webp", ignoreCase = true) -> "webp"
            mime.contains("heif", ignoreCase = true) || mime.contains("heic", ignoreCase = true) -> "heic"
            else -> "jpg"
        }
        val destFile = File(dir, "$projectId.$ext")
        val partial = File.createTempFile("ph-original-", ".part", dir)
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw java.io.IOException("Não foi possível abrir a fotografia original.")
            input.use {
                FileOutputStream(partial).use { output -> it.copyTo(output) }
            }
            if (partial.length() == 0L || !partial.renameTo(destFile)) {
                throw java.io.IOException("Não foi possível salvar a fotografia original no armazenamento interno.")
            }
            return Uri.fromFile(destFile)
        } finally {
            partial.delete()
        }
    }

    fun readExifOrientation(context: Context, uri: Uri): Int = runCatching {
        openStream(context, uri)?.use { input ->
            ExifInterface(input).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    fun openStream(context: Context, uri: Uri) = when (uri.scheme) {
        "file" -> File(uri.path ?: "").takeIf { it.exists() }?.inputStream()
        else -> context.contentResolver.openInputStream(uri)
    }

    fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }
}
