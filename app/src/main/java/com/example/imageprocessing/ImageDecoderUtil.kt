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

data class DecodedImageMeta(
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val fileSizeBytes: Long
)

object ImageDecoderUtil {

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
     * If [maxLongEdge] is null, decodes at full original resolution (with OOM protection).
     */
    fun decodeBitmap(context: Context, uri: Uri, maxLongEdge: Int?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var sampleSize = 1
        if (maxLongEdge != null && maxLongEdge > 0) {
            val longEdge = max(srcW, srcH)
            while (longEdge / (sampleSize * 2) >= maxLongEdge) {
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
            // Graceful fallback to half-size on constrained devices
            opts.inSampleSize = sampleSize * 2
            openStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } ?: return null

        val oriented = applyExifOrientation(decoded, readExifOrientation(context, uri))

        if (maxLongEdge != null && maxLongEdge > 0) {
            val curLong = max(oriented.width, oriented.height)
            if (curLong > maxLongEdge) {
                val scale = maxLongEdge.toFloat() / curLong.toFloat()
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
        val ext = when {
            mime.contains("png", ignoreCase = true) -> "png"
            mime.contains("webp", ignoreCase = true) -> "webp"
            mime.contains("heif", ignoreCase = true) || mime.contains("heic", ignoreCase = true) -> "heic"
            else -> "jpg"
        }
        val destFile = File(dir, "$projectId.$ext")
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            }
        }
        return if (destFile.exists() && destFile.length() > 0L) Uri.fromFile(destFile) else uri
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
