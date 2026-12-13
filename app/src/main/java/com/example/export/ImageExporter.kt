package com.example.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportSettings
import com.example.domain.model.PhotoProject
import com.example.domain.model.ResolutionPreset
import com.example.imageprocessing.ImageDecoderUtil
import com.example.imageprocessing.ImageProcessingEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

data class ExportResult(
    val outputUri: Uri,
    val displayName: String,
    val width: Int,
    val height: Int,
    val format: ExportFormat
)

class ImageExporter(
    private val context: Context,
    private val engine: ImageProcessingEngine
) {

    suspend fun exportToGallery(
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        onProgress: (Float) -> Unit = {}
    ): Result<ExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rendered = renderForExport(project, adjustments, settings, onProgress)
            try {
                onProgress(0.80f)
                val baseName = settings.filename.trim().ifEmpty {
                    "${project.original.displayName.substringBeforeLast('.')}_PHStudio"
                }
                val fileName = "$baseName.${settings.format.extension}"

                // Write to a temporary file first so we can apply EXIF metadata accurately
                val tempFile = File(context.cacheDir, "exports/$fileName").apply {
                    parentFile?.mkdirs()
                }
                encodeBitmapToFile(rendered, tempFile, settings.format, settings.quality)

                if (settings.preserveExif && settings.format == ExportFormat.JPEG) {
                    copyExifMetadata(Uri.parse(project.original.uriString), tempFile, settings.stripGps)
                }

                onProgress(0.90f)
                val uri = saveFileToMediaStore(tempFile, fileName, settings.format.mimeType)
                tempFile.delete()
                onProgress(1f)
                ExportResult(
                    outputUri = uri,
                    displayName = fileName,
                    width = rendered.width,
                    height = rendered.height,
                    format = settings.format
                )
            } finally {
                rendered.recycle()
            }
        }
    }

    suspend fun exportToShareUri(
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        onProgress: (Float) -> Unit = {}
    ): Result<ExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rendered = renderForExport(project, adjustments, settings, onProgress)
            try {
                onProgress(0.85f)
                val baseName = settings.filename.trim().ifEmpty {
                    "${project.original.displayName.substringBeforeLast('.')}_PHStudio"
                }
                val fileName = "$baseName.${settings.format.extension}"
                val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
                val outFile = File(exportDir, fileName)
                encodeBitmapToFile(rendered, outFile, settings.format, settings.quality)

                if (settings.preserveExif && settings.format == ExportFormat.JPEG) {
                    copyExifMetadata(Uri.parse(project.original.uriString), outFile, settings.stripGps)
                }

                val shareUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    outFile
                )
                onProgress(1f)
                ExportResult(
                    outputUri = shareUri,
                    displayName = fileName,
                    width = rendered.width,
                    height = rendered.height,
                    format = settings.format
                )
            } finally {
                rendered.recycle()
            }
        }
    }

    suspend fun exportToCustomUri(
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        destinationUri: Uri,
        onProgress: (Float) -> Unit = {}
    ): Result<ExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rendered = renderForExport(project, adjustments, settings, onProgress)
            try {
                onProgress(0.85f)
                val tempFile = File(context.cacheDir, "exports/saf_${System.currentTimeMillis()}.${settings.format.extension}").apply {
                    parentFile?.mkdirs()
                }
                encodeBitmapToFile(rendered, tempFile, settings.format, settings.quality)
                if (settings.preserveExif && settings.format == ExportFormat.JPEG) {
                    copyExifMetadata(Uri.parse(project.original.uriString), tempFile, settings.stripGps)
                }
                context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                    tempFile.inputStream().use { input -> input.copyTo(out) }
                } ?: error("Não foi possível gravar no destino selecionado.")
                tempFile.delete()
                onProgress(1f)
                ExportResult(
                    outputUri = destinationUri,
                    displayName = settings.filename.ifBlank { project.original.displayName },
                    width = rendered.width,
                    height = rendered.height,
                    format = settings.format
                )
            } finally {
                rendered.recycle()
            }
        }
    }

    private suspend fun renderForExport(
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        onProgress: (Float) -> Unit
    ): Bitmap {
        coroutineContext.ensureActive()
        onProgress(0.15f)
        val originalUri = Uri.parse(project.original.uriString)
        // Decode at full original resolution — never silently downscale unless user requested a resolution preset
        val targetMaxEdge = when (settings.resolutionPreset) {
            ResolutionPreset.ORIGINAL -> null
            ResolutionPreset.CUSTOM -> settings.customMaxLongEdgePx.coerceIn(256, 12000)
            else -> settings.resolutionPreset.maxLongEdgePx
        }
        // If cropping is active, decode full-res first so the cropped region maintains maximum clarity
        val decodeLimit = if (adjustments.crop.isNeutral()) targetMaxEdge else null
        val source = ImageDecoderUtil.decodeBitmap(context, originalUri, maxLongEdge = decodeLimit)
            ?: error("Não foi possível decodificar a fotografia original para exportação.")

        coroutineContext.ensureActive()
        onProgress(0.35f)
        val processed = try {
            engine.processBitmap(source, adjustments, applyCropAndGeometry = true)
        } finally {
            source.recycle()
        }

        coroutineContext.ensureActive()
        onProgress(0.65f)
        val resized = if (targetMaxEdge != null) {
            val longEdge = max(processed.width, processed.height)
            if (longEdge > targetMaxEdge) {
                val scale = targetMaxEdge.toFloat() / longEdge.toFloat()
                val nw = (processed.width * scale).roundToInt().coerceAtLeast(1)
                val nh = (processed.height * scale).roundToInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(processed, nw, nh, true)
                if (scaled !== processed) processed.recycle()
                scaled
            } else {
                processed
            }
        } else {
            processed
        }

        if (settings.watermarkText.isNotBlank()) {
            val mutable = if (resized.isMutable) resized else resized.copy(Bitmap.Config.ARGB_8888, true).also {
                resized.recycle()
            }
            drawWatermark(mutable, settings.watermarkText.trim())
            return mutable
        }

        return resized
    }

    private fun drawWatermark(bitmap: Bitmap, text: String) {
        val canvas = Canvas(bitmap)
        val shortEdge = kotlin.math.min(bitmap.width, bitmap.height).toFloat()
        val textSize = (shortEdge * 0.032f).coerceIn(18f, 160f)
        val pad = (shortEdge * 0.03f).coerceIn(16f, 120f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 245, 245, 245)
            this.textSize = textSize
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
            setShadowLayer(textSize * 0.16f, 0f, textSize * 0.06f, Color.argb(170, 0, 0, 0))
        }
        canvas.drawText(text, bitmap.width - pad, bitmap.height - pad, paint)
    }

    private fun encodeBitmapToFile(bitmap: Bitmap, file: File, format: ExportFormat, quality: Int) {
        val compressFormat = when (format) {
            ExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
            ExportFormat.PNG -> Bitmap.CompressFormat.PNG
            ExportFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
        }
        FileOutputStream(file).use { out ->
            val ok = bitmap.compress(compressFormat, quality.coerceIn(10, 100), out)
            if (!ok) error("Falha na codificação da imagem no formato ${format.label}.")
        }
    }

    private fun copyExifMetadata(sourceUri: Uri, targetJpegFile: File, stripGps: Boolean) {
        runCatching {
            val srcExif = ImageDecoderUtil.openStream(context, sourceUri)?.use { ExifInterface(it) }
                ?: return@runCatching
            val dstExif = ExifInterface(targetJpegFile.absolutePath)

            val tagsToPreserve = listOf(
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_EXPOSURE_TIME,
                ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_FOCAL_LENGTH,
                ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                ExifInterface.TAG_LENS_MODEL,
                ExifInterface.TAG_WHITE_BALANCE,
                ExifInterface.TAG_FLASH,
                ExifInterface.TAG_ARTIST,
                ExifInterface.TAG_COPYRIGHT
            )
            for (tag in tagsToPreserve) {
                srcExif.getAttribute(tag)?.let { dstExif.setAttribute(tag, it) }
            }

            if (!stripGps) {
                val gpsTags = listOf(
                    ExifInterface.TAG_GPS_LATITUDE,
                    ExifInterface.TAG_GPS_LATITUDE_REF,
                    ExifInterface.TAG_GPS_LONGITUDE,
                    ExifInterface.TAG_GPS_LONGITUDE_REF,
                    ExifInterface.TAG_GPS_ALTITUDE,
                    ExifInterface.TAG_GPS_ALTITUDE_REF
                )
                for (tag in gpsTags) {
                    srcExif.getAttribute(tag)?.let { dstExif.setAttribute(tag, it) }
                }
            }
            dstExif.setAttribute(ExifInterface.TAG_SOFTWARE, "PH Studio Android")
            dstExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            dstExif.saveAttributes()
        }
    }

    private fun saveFileToMediaStore(sourceFile: File, displayName: String, mimeType: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PH Studio")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Não foi possível criar o arquivo na galeria (MediaStore).")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            } ?: error("Não foi possível abrir o fluxo de gravação no MediaStore.")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
            }
            return uri
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }
}
