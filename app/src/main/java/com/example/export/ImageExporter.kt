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
import com.example.imageprocessing.DecodePolicy
import com.example.imageprocessing.ImageDecoderUtil
import com.example.imageprocessing.ImageProcessingEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ExportResult(
    val outputUri: Uri,
    val displayName: String,
    val width: Int,
    val height: Int,
    val format: ExportFormat,
    val exifPreserved: Boolean
)

class ImageExporter(
    private val context: Context,
    private val engine: ImageProcessingEngine
) {

    /**
     * Computes expected output dimensions given source dimensions, crop/rotation, and export preset.
     */
    fun computeExpectedDimensions(
        sourceWidth: Int,
        sourceHeight: Int,
        adjustments: AdjustmentSettings,
        settings: ExportSettings
    ): Pair<Int, Int> {
        val rot90 = adjustments.crop.rotationDegrees % 180 != 0
        val baseW = if (rot90) sourceHeight else sourceWidth
        val baseH = if (rot90) sourceWidth else sourceHeight

        val leftPx = (adjustments.crop.left.coerceIn(0f, 0.95f) * baseW).roundToInt()
        val topPx = (adjustments.crop.top.coerceIn(0f, 0.95f) * baseH).roundToInt()
        val rightPx = (adjustments.crop.right.coerceIn(0.05f, 1f) * baseW).roundToInt()
        val bottomPx = (adjustments.crop.bottom.coerceIn(0.05f, 1f) * baseH).roundToInt()
        val cropW = (rightPx - leftPx).coerceAtLeast(1).coerceAtMost(baseW - leftPx)
        val cropH = (bottomPx - topPx).coerceAtLeast(1).coerceAtMost(baseH - topPx)

        val targetMaxEdge = resolveTargetMaxEdge(settings)
        if (targetMaxEdge != null) {
            val longEdge = max(cropW, cropH)
            if (longEdge > targetMaxEdge) {
                val scale = targetMaxEdge.toFloat() / longEdge.toFloat()
                return (cropW * scale).roundToInt().coerceAtLeast(1) to
                    (cropH * scale).roundToInt().coerceAtLeast(1)
            }
        }
        return cropW to cropH
    }

    suspend fun exportToGallery(
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        onProgress: (Float) -> Unit = {}
    ): Result<ExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rendered = renderForExport(project, adjustments, settings, onProgress)
            val tempFile = createUniqueTempFile(settings.format.extension)
            try {
                coroutineContext.ensureActive()
                onProgress(0.80f)
                val fileName = buildOutputFilename(project, settings)
                encodeBitmapToFile(rendered, tempFile, settings.format, settings.quality)

                val exifApplied = if (settings.preserveExif && settings.format.supportsExifPreservation) {
                    copyExifMetadata(Uri.parse(project.original.uriString), tempFile, settings.stripGps)
                } else false

                coroutineContext.ensureActive()
                onProgress(0.92f)
                val uri = saveFileToMediaStore(tempFile, fileName, settings.format.mimeType)
                onProgress(1f)
                ExportResult(
                    outputUri = uri,
                    displayName = fileName,
                    width = rendered.width,
                    height = rendered.height,
                    format = settings.format,
                    exifPreserved = exifApplied
                )
            } finally {
                rendered.recycle()
                tempFile.delete()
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
            val baseName = settings.filename.trim().ifEmpty {
                "${project.original.displayName.substringBeforeLast('.')}_PHStudio"
            }
            val safeName = "${sanitizeFilename(baseName)}_${UUID.randomUUID().toString().take(6)}.${settings.format.extension}"
            val outFile = File(File(context.cacheDir, "exports").apply { mkdirs() }, safeName)
            var succeeded = false
            try {
                coroutineContext.ensureActive()
                onProgress(0.85f)
                encodeBitmapToFile(rendered, outFile, settings.format, settings.quality)

                val exifApplied = if (settings.preserveExif && settings.format.supportsExifPreservation) {
                    copyExifMetadata(Uri.parse(project.original.uriString), outFile, settings.stripGps)
                } else false

                val shareUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    outFile
                )
                succeeded = true
                onProgress(1f)
                ExportResult(
                    outputUri = shareUri,
                    displayName = safeName,
                    width = rendered.width,
                    height = rendered.height,
                    format = settings.format,
                    exifPreserved = exifApplied
                )
            } finally {
                rendered.recycle()
                if (!succeeded) outFile.delete()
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
            val tempFile = createUniqueTempFile(settings.format.extension)
            try {
                coroutineContext.ensureActive()
                onProgress(0.84f)
                encodeBitmapToFile(rendered, tempFile, settings.format, settings.quality)

                val exifApplied = if (settings.preserveExif && settings.format.supportsExifPreservation) {
                    copyExifMetadata(Uri.parse(project.original.uriString), tempFile, settings.stripGps)
                } else false

                coroutineContext.ensureActive()
                context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                    tempFile.inputStream().use { input -> input.copyTo(out) }
                } ?: error("Não foi possível gravar no destino selecionado.")
                onProgress(1f)
                ExportResult(
                    outputUri = destinationUri,
                    displayName = buildOutputFilename(project, settings),
                    width = rendered.width,
                    height = rendered.height,
                    format = settings.format,
                    exifPreserved = exifApplied
                )
            } finally {
                rendered.recycle()
                tempFile.delete()
            }
        }
    }

    /**
     * Renders and exports directly to a local [outputFile] — useful for deterministic testing
     * and offline verification without MediaStore side effects.
     */
    suspend fun exportToFile(
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        outputFile: File,
        onProgress: (Float) -> Unit = {}
    ): Result<ExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rendered = renderForExport(project, adjustments, settings, onProgress)
            val tempFile = createUniqueTempFile(settings.format.extension)
            try {
                coroutineContext.ensureActive()
                onProgress(0.85f)
                encodeBitmapToFile(rendered, tempFile, settings.format, settings.quality)
                val exifApplied = if (settings.preserveExif && settings.format.supportsExifPreservation) {
                    copyExifMetadata(Uri.parse(project.original.uriString), tempFile, settings.stripGps)
                } else false
                coroutineContext.ensureActive()
                outputFile.parentFile?.mkdirs()
                tempFile.copyTo(outputFile, overwrite = true)
                onProgress(1f)
                ExportResult(
                    outputUri = Uri.fromFile(outputFile),
                    displayName = outputFile.name,
                    width = rendered.width,
                    height = rendered.height,
                    format = settings.format,
                    exifPreserved = exifApplied
                )
            } finally {
                rendered.recycle()
                tempFile.delete()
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
        onProgress(0.08f)
        val originalUri = Uri.parse(project.original.uriString)
        val targetMaxEdge = resolveTargetMaxEdge(settings)

        // When user requests original resolution (or active crop requiring full pixels), enforce STRICT_ORIGINAL
        val strictOriginal = (targetMaxEdge == null) || !adjustments.crop.isNeutral()
        val policy = if (strictOriginal) DecodePolicy.STRICT_ORIGINAL else DecodePolicy.ADAPTIVE_PREVIEW
        val decodeLimit = if (strictOriginal) null else targetMaxEdge

        val source = ImageDecoderUtil.decodeBitmap(
            context = context,
            uri = originalUri,
            maxLongEdge = decodeLimit,
            policy = policy
        ) ?: error("Não foi possível decodificar a fotografia original. O arquivo pode estar corrompido ou indisponível.")

        val decodedW = source.width
        val decodedH = source.height

        coroutineContext.ensureActive()
        onProgress(0.20f)
        val processed = try {
            engine.processBitmap(
                source = source,
                settings = adjustments,
                applyCropAndGeometry = true
            ) { tileFrac ->
                onProgress(0.20f + tileFrac * 0.48f)
            }
        } finally {
            source.recycle()
        }

        coroutineContext.ensureActive()
        onProgress(0.70f)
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

        // Strict output dimension validation when original resolution was requested
        if (targetMaxEdge == null) {
            val (expW, expH) = computeExpectedDimensions(decodedW, decodedH, adjustments, settings)
            if (abs(resized.width - expW) > 2 || abs(resized.height - expH) > 2) {
                resized.recycle()
                error("Dimensões de exportação inconsistentes: obtido ${resized.width}×${resized.height}, esperado ${expW}×${expH}.")
            }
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

    private fun resolveTargetMaxEdge(settings: ExportSettings): Int? = when (settings.resolutionPreset) {
        ResolutionPreset.ORIGINAL -> null
        ResolutionPreset.CUSTOM -> settings.customMaxLongEdgePx.coerceIn(256, 16000)
        else -> settings.resolutionPreset.maxLongEdgePx
    }

    private fun createUniqueTempFile(extension: String): File {
        val dir = File(context.cacheDir, "exports_tmp").apply { mkdirs() }
        return File(dir, "ph_export_${UUID.randomUUID()}.$extension")
    }

    private fun buildOutputFilename(project: PhotoProject, settings: ExportSettings): String {
        val base = settings.filename.trim().ifEmpty {
            "${project.original.displayName.substringBeforeLast('.')}_PHStudio"
        }
        return "${sanitizeFilename(base)}.${settings.format.extension}"
    }

    private fun sanitizeFilename(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").trim().ifEmpty { "PHStudio_Export" }

    private fun drawWatermark(bitmap: Bitmap, text: String) {
        val canvas = Canvas(bitmap)
        val shortEdge = min(bitmap.width, bitmap.height).toFloat()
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
            ExportFormat.WEBP_LOSSLESS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
        }
        val effectiveQuality = if (format.isLossless) 100 else quality.coerceIn(10, 100)
        FileOutputStream(file).use { out ->
            val ok = bitmap.compress(compressFormat, effectiveQuality, out)
            if (!ok) error("Falha na codificação da imagem no formato ${format.label}.")
        }
    }

    private fun copyExifMetadata(sourceUri: Uri, targetJpegFile: File, stripGps: Boolean): Boolean =
        runCatching {
            val srcExif = ImageDecoderUtil.openStream(context, sourceUri)?.use { ExifInterface(it) }
                ?: return@runCatching false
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

            val gpsTags = listOf(
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE,
                ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_TIMESTAMP,
                ExifInterface.TAG_GPS_DATESTAMP
            )
            if (stripGps) {
                for (tag in gpsTags) {
                    dstExif.setAttribute(tag, null)
                }
            } else {
                for (tag in gpsTags) {
                    srcExif.getAttribute(tag)?.let { dstExif.setAttribute(tag, it) }
                }
            }

            dstExif.setAttribute(ExifInterface.TAG_SOFTWARE, "PH Studio Android")
            dstExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            dstExif.saveAttributes()
            true
        }.getOrDefault(false)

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
