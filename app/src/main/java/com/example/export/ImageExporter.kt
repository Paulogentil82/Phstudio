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
import com.example.domain.model.MissingLutDependencyException
import com.example.domain.model.PhotoProject
import com.example.domain.model.ResolutionPreset
import com.example.imageprocessing.DecodePolicy
import com.example.imageprocessing.ImageDecoderUtil
import com.example.imageprocessing.ImageProcessingEngine
import com.example.raw.FloatRgbBuffer
import com.example.raw.RawImageDecoder
import com.example.raw.RawMemoryEstimator
import com.example.raw.RawProcessingEngine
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
    val exifPreserved: Boolean,
    val bitDepthPerChannel: Int = if (format.isHighBitDepth16) 16 else 8
)

class ImageExporter(
    private val context: Context,
    private val engine: ImageProcessingEngine
) {

    private class RenderedExportPayload(
        val floatBuffer: FloatRgbBuffer?,
        val bitmap: Bitmap?,
        val width: Int,
        val height: Int
    ) {
        fun release() {
            bitmap?.recycle()
        }
    }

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
                encodePayloadToFile(rendered, tempFile, settings.format, settings.quality)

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
                rendered.release()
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
                encodePayloadToFile(rendered, outFile, settings.format, settings.quality)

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
                rendered.release()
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
                encodePayloadToFile(rendered, tempFile, settings.format, settings.quality)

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
                rendered.release()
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
                encodePayloadToFile(rendered, tempFile, settings.format, settings.quality)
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
                rendered.release()
                tempFile.delete()
            }
        }
    }

    private suspend fun renderForExport(
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        onProgress: (Float) -> Unit
    ): RenderedExportPayload {
        coroutineContext.ensureActive()

        // Explicit missing-LUT guard BEFORE heavy decoding: never silently drop a referenced LUT on export!
        if (!adjustments.lut.isNeutral() && !engine.lutEngine.isLutResolvable(adjustments.lut.lutId)) {
            throw MissingLutDependencyException(adjustments.lut.lutId ?: "")
        }

        // Explicit restoration asset integrity guard: never silently export missing/corrupted restoration data!
        if (!adjustments.restoration.isNeutral()) {
            com.example.restoration.ImageRestorationEngine.validateRestorationAssetsStrict(
                adjustments.restoration,
                engine.restorationAssetResolver
            )
        }

        // Explicit custom lens profile integrity guard: never silently drop a deleted custom profile on export!
        engine.validateLensProfileStrict(adjustments)

        if (project.original.isRaw) {
            return renderRawForExport(project, adjustments, settings, onProgress)
        }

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

        // If user exports a non-RAW photo to 16-bit PNG/TIFF, run the full creative pipeline in 32-bit float
        if (settings.format.isHighBitDepth16) {
            val floatSrc = try {
                bitmapToFloatRgbBuffer(source)
            } finally {
                source.recycle()
            }
            val processedFloat = engine.processFloatBuffer(
                source = floatSrc,
                settings = adjustments,
                applyCropAndGeometry = true,
                strictRequireLut = true,
                resamplingQuality = com.example.domain.model.OpticalResamplingQuality.LANCZOS_EXPORT
            ) { tileFrac ->
                onProgress(0.20f + tileFrac * 0.48f)
            }
            coroutineContext.ensureActive()
            onProgress(0.70f)
            val resizedFloat = if (targetMaxEdge != null) {
                processedFloat.downsampleToMaxEdge(targetMaxEdge)
            } else {
                processedFloat
            }
            if (targetMaxEdge == null) {
                val (expW, expH) = computeExpectedDimensions(decodedW, decodedH, adjustments, settings)
                if (abs(resizedFloat.width - expW) > 2 || abs(resizedFloat.height - expH) > 2) {
                    error("Dimensões de exportação inconsistentes: obtido ${resizedFloat.width}×${resizedFloat.height}, esperado ${expW}×${expH}.")
                }
            }
            if (settings.watermarkText.isNotBlank()) {
                blendWatermarkOntoFloatBuffer(resizedFloat, settings.watermarkText.trim())
            }
            return RenderedExportPayload(
                floatBuffer = resizedFloat,
                bitmap = null,
                width = resizedFloat.width,
                height = resizedFloat.height
            )
        }

        val processed = try {
            engine.processBitmap(
                source = source,
                settings = adjustments,
                applyCropAndGeometry = true,
                strictRequireLut = true,
                resamplingQuality = com.example.domain.model.OpticalResamplingQuality.LANCZOS_EXPORT,
                allowDefringeOverlay = false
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

        val finalBmp = if (settings.watermarkText.isNotBlank()) {
            val mutable = if (resized.isMutable) resized else resized.copy(Bitmap.Config.ARGB_8888, true).also {
                resized.recycle()
            }
            drawWatermark(mutable, settings.watermarkText.trim())
            mutable
        } else {
            resized
        }

        return RenderedExportPayload(
            floatBuffer = null,
            bitmap = finalBmp,
            width = finalBmp.width,
            height = finalBmp.height
        )
    }

    /**
     * Genuine full-resolution RAW/DNG export path:
     * 1. Decodes original sensor data via [RawImageDecoder] (NEVER embedded JPEG preview).
     * 2. Validates memory budget upfront via [RawMemoryEstimator.requireWithinBudget].
     * 3. Develops scene-linear 32-bit float RGB buffer via [RawProcessingEngine.develop].
     * 4. Executes all creative adjustments, LUTs, masks, effects, detail, and crop in 32-bit float.
     * 5. Keeps 32-bit float directly into 16-bit PNG/TIFF encoders, or converts to 8-bit ONLY at final step.
     */
    private suspend fun renderRawForExport(
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        onProgress: (Float) -> Unit
    ): RenderedExportPayload {
        coroutineContext.ensureActive()
        onProgress(0.06f)
        val originalUri = Uri.parse(project.original.uriString)
        val targetMaxEdge = resolveTargetMaxEdge(settings)

        // Pre-validate memory budget when metadata dimensions are known
        project.original.rawMetadata?.let { meta ->
            if (meta.rawWidth > 0 && meta.rawHeight > 0) {
                RawMemoryEstimator.requireWithinBudget(
                    width = meta.rawWidth,
                    height = meta.rawHeight,
                    samplesPerPixel = if (meta.isLinearDng) 3 else 1,
                    fileSizeBytes = project.original.fileSizeBytes,
                    for16BitExport = settings.format.isHighBitDepth16
                )
            }
        }

        val rawFrame = RawImageDecoder.decodeFromUri(context, originalUri)
        RawMemoryEstimator.requireWithinBudget(
            width = rawFrame.width,
            height = rawFrame.height,
            samplesPerPixel = rawFrame.samplesPerPixel,
            fileSizeBytes = project.original.fileSizeBytes,
            for16BitExport = settings.format.isHighBitDepth16
        )

        coroutineContext.ensureActive()
        onProgress(0.20f)
        val developed = RawProcessingEngine.develop(
            frame = rawFrame,
            settings = adjustments.rawDevelopment,
            maxLongEdge = null
        ) { rawFrac ->
            onProgress(0.20f + rawFrac * 0.25f)
        }
        val decodedW = developed.width
        val decodedH = developed.height

        coroutineContext.ensureActive()
        val processedFloat = engine.processFloatBuffer(
            source = developed,
            settings = adjustments,
            applyCropAndGeometry = true,
            strictRequireLut = true,
            resamplingQuality = com.example.domain.model.OpticalResamplingQuality.LANCZOS_EXPORT
        ) { tileFrac ->
            onProgress(0.45f + tileFrac * 0.27f)
        }

        coroutineContext.ensureActive()
        onProgress(0.74f)
        val resizedFloat = if (targetMaxEdge != null) {
            processedFloat.downsampleToMaxEdge(targetMaxEdge)
        } else {
            processedFloat
        }

        if (targetMaxEdge == null) {
            val (expW, expH) = computeExpectedDimensions(decodedW, decodedH, adjustments, settings)
            if (abs(resizedFloat.width - expW) > 2 || abs(resizedFloat.height - expH) > 2) {
                error("Dimensões de exportação RAW inconsistentes: obtido ${resizedFloat.width}×${resizedFloat.height}, esperado ${expW}×${expH}.")
            }
        }

        if (settings.format.isHighBitDepth16) {
            if (settings.watermarkText.isNotBlank()) {
                blendWatermarkOntoFloatBuffer(resizedFloat, settings.watermarkText.trim())
            }
            return RenderedExportPayload(
                floatBuffer = resizedFloat,
                bitmap = null,
                width = resizedFloat.width,
                height = resizedFloat.height
            )
        }

        // Convert to 8-bit ONLY at the final step for JPEG/PNG 8-bit/WebP
        val bmp = resizedFloat.toDisplayBitmap8Bit()
        if (settings.watermarkText.isNotBlank()) {
            drawWatermark(bmp, settings.watermarkText.trim())
        }
        return RenderedExportPayload(
            floatBuffer = null,
            bitmap = bmp,
            width = bmp.width,
            height = bmp.height
        )
    }

    private fun bitmapToFloatRgbBuffer(bitmap: Bitmap): FloatRgbBuffer {
        val w = bitmap.width
        val h = bitmap.height
        val buf = FloatRgbBuffer.allocate(w, h)
        val row = IntArray(w)
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            val off = y * w
            for (x in 0 until w) {
                val p = row[x]
                buf.r[off + x] = ((p ushr 16) and 0xFF) / 255f
                buf.g[off + x] = ((p ushr 8) and 0xFF) / 255f
                buf.b[off + x] = (p and 0xFF) / 255f
            }
        }
        return buf
    }

    private fun blendWatermarkOntoFloatBuffer(buffer: FloatRgbBuffer, text: String) {
        val overlay = Bitmap.createBitmap(buffer.width, buffer.height, Bitmap.Config.ARGB_8888)
        try {
            drawWatermark(overlay, text)
            val w = buffer.width
            val h = buffer.height
            val row = IntArray(w)
            for (y in 0 until h) {
                overlay.getPixels(row, 0, w, 0, y, w, 1)
                val off = y * w
                for (x in 0 until w) {
                    val p = row[x]
                    val a = ((p ushr 24) and 0xFF) / 255f
                    if (a > 0.001f) {
                        val wr = ((p ushr 16) and 0xFF) / 255f
                        val wg = ((p ushr 8) and 0xFF) / 255f
                        val wb = (p and 0xFF) / 255f
                        val invA = 1f - a
                        buffer.r[off + x] = (buffer.r[off + x] * invA + wr * a).coerceIn(0f, 1f)
                        buffer.g[off + x] = (buffer.g[off + x] * invA + wg * a).coerceIn(0f, 1f)
                        buffer.b[off + x] = (buffer.b[off + x] * invA + wb * a).coerceIn(0f, 1f)
                    }
                }
            }
        } finally {
            overlay.recycle()
        }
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

    private suspend fun encodePayloadToFile(
        payload: RenderedExportPayload,
        file: File,
        format: ExportFormat,
        quality: Int
    ) {
        if (format == ExportFormat.PNG_16BIT) {
            val buf = payload.floatBuffer ?: error("Buffer de alta profundidade indisponível para PNG 16-bit.")
            FileOutputStream(file).use { out ->
                Png16BitEncoder.encode(
                    buffer = buf,
                    output = out,
                    checkCancellation = { /* checked by caller */ }
                )
            }
            return
        }
        if (format == ExportFormat.TIFF_16BIT) {
            val buf = payload.floatBuffer ?: error("Buffer de alta profundidade indisponível para TIFF 16-bit.")
            FileOutputStream(file).use { out ->
                Tiff16BitEncoder.encode(
                    buffer = buf,
                    output = out,
                    checkCancellation = { /* checked by caller */ }
                )
            }
            return
        }

        val bitmap = payload.bitmap ?: error("Imagem renderizada indisponível para exportação.")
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
            ExportFormat.PNG_16BIT, ExportFormat.TIFF_16BIT -> error("Formato 16-bit tratado separadamente.")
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

            dstExif.setAttribute(ExifInterface.TAG_SOFTWARE, "PH Studio Android 1.6")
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
