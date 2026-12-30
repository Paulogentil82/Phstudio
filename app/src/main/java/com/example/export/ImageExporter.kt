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
    val bitDepthPerChannel: Int = if (format.isHighBitDepth16) 16 else 8,
    val isUltraHdrVerified: Boolean = false,
    val outputColorSpaceLabel: String = "sRGB",
    val iccProfileEmbedded: Boolean = false
)

class ImageExporter(
    private val context: Context,
    private val engine: ImageProcessingEngine,
    private val hdrAssetStore: com.example.hdr.HdrAssetStore? = null
) {

    private class RenderedExportPayload(
        val floatBuffer: FloatRgbBuffer?,
        val bitmap: Bitmap?,
        val width: Int,
        val height: Int,
        val regeneratedGainMap: com.example.hdr.DecodedGainMap? = null,
        val outputColorSpace: com.example.domain.model.HdrColorSpace = com.example.domain.model.HdrColorSpace.SRGB,
        val iccProfileBytes: ByteArray? = null,
        val hdrStripPlan: StreamingHdrExport.Plan? = null,
        val rawStripPlan: StreamingRawExport.Plan? = null,
        val streamingPngPlan: StreamingPngExport.Plan? = null,
        val streamingProgress: ((Float) -> Unit)? = null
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
                val isUltraHdr = encodePayloadToFile(
                    payload = rendered,
                    file = tempFile,
                    format = settings.format,
                    quality = settings.quality,
                    sourceUriForExif = if (settings.preserveExif && settings.format.supportsExifPreservation) {
                        Uri.parse(project.original.uriString)
                    } else null,
                    stripGps = settings.stripGps
                )

                val exifApplied = if (settings.preserveExif && settings.format.supportsExifPreservation && settings.format != ExportFormat.ULTRA_HDR_JPEG) {
                    copyExifMetadata(Uri.parse(project.original.uriString), tempFile, settings.stripGps)
                } else settings.preserveExif && settings.format == ExportFormat.ULTRA_HDR_JPEG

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
                    exifPreserved = exifApplied,
                    isUltraHdrVerified = isUltraHdr,
                    outputColorSpaceLabel = rendered.outputColorSpace.labelPt,
                    iccProfileEmbedded = rendered.iccProfileBytes != null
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
                val isUltraHdr = encodePayloadToFile(
                    payload = rendered,
                    file = outFile,
                    format = settings.format,
                    quality = settings.quality,
                    sourceUriForExif = if (settings.preserveExif && settings.format.supportsExifPreservation) {
                        Uri.parse(project.original.uriString)
                    } else null,
                    stripGps = settings.stripGps
                )

                val exifApplied = if (settings.preserveExif && settings.format.supportsExifPreservation && settings.format != ExportFormat.ULTRA_HDR_JPEG) {
                    copyExifMetadata(Uri.parse(project.original.uriString), outFile, settings.stripGps)
                } else settings.preserveExif && settings.format == ExportFormat.ULTRA_HDR_JPEG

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
                    exifPreserved = exifApplied,
                    isUltraHdrVerified = isUltraHdr,
                    outputColorSpaceLabel = rendered.outputColorSpace.labelPt,
                    iccProfileEmbedded = rendered.iccProfileBytes != null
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
            requireDifferentDestination(Uri.parse(project.original.uriString), destinationUri)
            val rendered = renderForExport(project, adjustments, settings, onProgress)
            val tempFile = createUniqueTempFile(settings.format.extension)
            try {
                coroutineContext.ensureActive()
                onProgress(0.84f)
                val isUltraHdr = encodePayloadToFile(
                    payload = rendered,
                    file = tempFile,
                    format = settings.format,
                    quality = settings.quality,
                    sourceUriForExif = if (settings.preserveExif && settings.format.supportsExifPreservation) {
                        Uri.parse(project.original.uriString)
                    } else null,
                    stripGps = settings.stripGps
                )

                val exifApplied = if (settings.preserveExif && settings.format.supportsExifPreservation && settings.format != ExportFormat.ULTRA_HDR_JPEG) {
                    copyExifMetadata(Uri.parse(project.original.uriString), tempFile, settings.stripGps)
                } else settings.preserveExif && settings.format == ExportFormat.ULTRA_HDR_JPEG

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
                    exifPreserved = exifApplied,
                    isUltraHdrVerified = isUltraHdr,
                    outputColorSpaceLabel = rendered.outputColorSpace.labelPt,
                    iccProfileEmbedded = rendered.iccProfileBytes != null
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
            requireDifferentDestination(Uri.parse(project.original.uriString), Uri.fromFile(outputFile))
            val rendered = renderForExport(project, adjustments, settings, onProgress)
            val tempFile = createUniqueTempFile(settings.format.extension)
            try {
                coroutineContext.ensureActive()
                onProgress(0.85f)
                val isUltraHdr = encodePayloadToFile(
                    payload = rendered,
                    file = tempFile,
                    format = settings.format,
                    quality = settings.quality,
                    sourceUriForExif = if (settings.preserveExif && settings.format.supportsExifPreservation) {
                        Uri.parse(project.original.uriString)
                    } else null,
                    stripGps = settings.stripGps
                )
                val exifApplied = if (settings.preserveExif && settings.format.supportsExifPreservation && settings.format != ExportFormat.ULTRA_HDR_JPEG) {
                    copyExifMetadata(Uri.parse(project.original.uriString), tempFile, settings.stripGps)
                } else settings.preserveExif && settings.format == ExportFormat.ULTRA_HDR_JPEG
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
                    exifPreserved = exifApplied,
                    isUltraHdrVerified = isUltraHdr,
                    outputColorSpaceLabel = rendered.outputColorSpace.labelPt,
                    iccProfileEmbedded = rendered.iccProfileBytes != null
                )
            } finally {
                rendered.release()
                tempFile.delete()
            }
        }
    }

    private fun requireDifferentDestination(source: Uri, destination: Uri) {
        val sameFile = source.scheme == "file" && destination.scheme == "file" &&
            File(requireNotNull(source.path)).canonicalFile == File(requireNotNull(destination.path)).canonicalFile
        require(source.normalizeScheme() != destination.normalizeScheme() && !sameFile) {
            "Selecione um destino diferente da fotografia original."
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

        // PH 1.8 foundation: the planner admits only verified-by-header baseline JPEG
        // inputs and coordinate-independent SDR operations. All other projects retain v1.7.
        StreamingRawExport.plan(context, project, adjustments, settings)?.let { plan ->
            return RenderedExportPayload(null, null, plan.width, plan.height, rawStripPlan = plan,
                streamingProgress = { fraction -> onProgress(0.2f + 0.71f * fraction) })
        }
        StreamingPngExport.planOrNull(context, project, adjustments, settings)?.let { plan ->
            onProgress(0.20f)
            return RenderedExportPayload(
                floatBuffer = null, bitmap = null, width = plan.transform.outWidth, height = plan.transform.outHeight,
                streamingPngPlan = plan, iccProfileBytes = plan.icc,
                streamingProgress = { fraction -> onProgress(0.85f + fraction * 0.06f) }
            )
        }

        StreamingHdrExport.plan(project, adjustments, settings, hdrAssetStore)?.let { plan ->
            return RenderedExportPayload(null, null, plan.transform.outWidth, plan.transform.outHeight, hdrStripPlan = plan,
                iccProfileBytes = if (settings.format == ExportFormat.ULTRA_HDR_JPEG && settings.embedIccProfile)
                    com.example.hdr.IccProfileManager.generateIccProfile(plan.settings.outputColorSpace) else null,
                streamingProgress = { fraction -> onProgress(0.2f + 0.71f * fraction) })
        }

        val effectiveColorSpace = resolveEffectiveOutputColorSpace(settings)
        val wantsHdrPipeline = settings.format == ExportFormat.ULTRA_HDR_JPEG ||
            !adjustments.hdr.isNeutral() ||
            effectiveColorSpace != com.example.domain.model.HdrColorSpace.SRGB

        if (wantsHdrPipeline) {
            return renderHdrOrWideGamutForExport(project, adjustments, settings, effectiveColorSpace, onProgress)
        }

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

    private fun resolveEffectiveOutputColorSpace(settings: ExportSettings): com.example.domain.model.HdrColorSpace {
        val supported = settings.format.supportedOutputColorSpaces()
        return if (settings.outputColorSpace in supported) settings.outputColorSpace else supported.first()
    }

    /**
     * Genuine PH Studio 1.7 HDR / Ultra HDR / Wide-Gamut export pipeline:
     * - Loads true scene-linear float source from persisted HDR merge asset, RAW scene-linear development,
     *   Ultra HDR JPEG gain-map reconstruction, or linear wide-gamut decode.
     * - Executes [com.example.hdr.HdrProcessingEngine] preserving >1.0 highlight headroom and
     *   regenerating a fresh pixel-aligned gain map after all edits & geometric warps.
     * - Encodes into Ultra HDR JPEG (verified!), wide-gamut JPEG with ICC, or 16-bit PNG/TIFF with ICC.
     */
    private suspend fun renderHdrOrWideGamutForExport(
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        outputColorSpace: com.example.domain.model.HdrColorSpace,
        onProgress: (Float) -> Unit
    ): RenderedExportPayload {
        coroutineContext.ensureActive()
        onProgress(0.08f)
        val originalUri = Uri.parse(project.original.uriString)
        val targetMaxEdge = resolveTargetMaxEdge(settings)

        val activeCtx = coroutineContext
        val cancelCheck: () -> Unit = { activeCtx.ensureActive() }
        // 1. Acquire true linear source buffer
        val sourceLinear: com.example.hdr.HdrImageBuffer = when {
            !adjustments.hdr.hdrAssetId.isNullOrBlank() && hdrAssetStore?.hasAsset(adjustments.hdr.hdrAssetId) == true -> {
                hdrAssetStore.loadFloatHdrAsset(adjustments.hdr.hdrAssetId)
                    ?: error("Ativo HDR persistido não encontrado ou corrompido.")
            }
            project.original.isRaw -> {
                val rawFrame = RawImageDecoder.decodeFromUri(context, originalUri)
                val developed = RawProcessingEngine.develop(
                    frame = rawFrame,
                    settings = adjustments.rawDevelopment,
                    maxLongEdge = null,
                    preserveExtendedHdrHeadroom = true
                ) { rawFrac -> onProgress(0.08f + rawFrac * 0.25f) }
                com.example.hdr.HdrImageBuffer.fromFloatRgbBuffer(developed, com.example.domain.model.HdrTransferFunction.LINEAR)
            }
            else -> {
                val rawBytes = ImageDecoderUtil.openStream(context, originalUri)?.use { it.readBytes() }
                val ultra = rawBytes?.let { com.example.hdr.UltraHdrCodec.decodeUltraHdrJpeg(it, maxLongEdge = null) }
                if (ultra != null) {
                    val sdrLin = com.example.hdr.HdrImageBuffer.fromSdrBitmapLinear(
                        ultra.sdrBitmap,
                        sourceSpace = ultra.metadata.detectedColorSpace,
                        checkCancellation = cancelCheck
                    )
                    ultra.sdrBitmap.recycle()
                    com.example.hdr.GainMapProcessor.reconstructHdr(sdrLin, ultra.gainMap, checkCancellation = cancelCheck)
                } else {
                    val strictOriginal = (targetMaxEdge == null) || !adjustments.crop.isNeutral()
                    val bmp = ImageDecoderUtil.decodeBitmap(
                        context = context,
                        uri = originalUri,
                        maxLongEdge = if (strictOriginal) null else targetMaxEdge,
                        policy = if (strictOriginal) DecodePolicy.STRICT_ORIGINAL else DecodePolicy.ADAPTIVE_PREVIEW
                    ) ?: error("Não foi possível decodificar a fotografia original.")
                    try {
                        val detectedSpace = rawBytes?.let { com.example.hdr.UltraHdrCodec.inspectJpegBytes(it).detectedColorSpace }
                            ?: com.example.domain.model.HdrColorSpace.SRGB
                        com.example.hdr.HdrImageBuffer.fromSdrBitmapLinear(
                            bmp,
                            sourceSpace = detectedSpace,
                            checkCancellation = cancelCheck
                        )
                    } finally {
                        bmp.recycle()
                    }
                }
            }
        }

        val decodedW = sourceLinear.width
        val decodedH = sourceLinear.height
        val activeLut = if (!adjustments.lut.isNeutral()) {
            engine.lutEngine.resolveLut(adjustments.lut.lutId)
                ?: throw MissingLutDependencyException(adjustments.lut.lutId ?: "")
        } else null

        // For export, disable visual overlays (soft proofing warning / clipping overlay) so final file is clean
        val exportAdj = adjustments.copy(
            hdr = adjustments.hdr.copy(
                enabled = true,
                mode = if (settings.format == ExportFormat.ULTRA_HDR_JPEG && adjustments.hdr.mode == com.example.domain.model.HdrProcessingMode.SDR) {
                    if (sourceLinear.hasExtendedHdrValues()) com.example.domain.model.HdrProcessingMode.HDR
                    else com.example.domain.model.HdrProcessingMode.CREATIVE_SDR_TONEMAP
                } else adjustments.hdr.mode,
                showClippingOverlay = false,
                showOutOfGamutOverlay = false,
                softProofing = adjustments.hdr.softProofing.copy(enabled = false)
            )
        )

        val render = withContext(Dispatchers.Default) {
            com.example.hdr.HdrProcessingEngine.renderLinear(
                sourceLinear = sourceLinear,
                settings = exportAdj,
                creativeEngine = engine,
                activeLut = activeLut,
                applyCropAndGeometry = true,
                resamplingQuality = com.example.domain.model.OpticalResamplingQuality.LANCZOS_EXPORT,
                checkCancellation = cancelCheck
            ) { frac -> onProgress(0.33f + frac * 0.42f) }
        }

        val iccBytes = if (settings.embedIccProfile && (outputColorSpace != com.example.domain.model.HdrColorSpace.SRGB || settings.format == ExportFormat.ULTRA_HDR_JPEG || settings.format.isHighBitDepth16)) {
            com.example.hdr.IccProfileManager.generateIccProfile(outputColorSpace)
        } else null

        if (settings.format == ExportFormat.ULTRA_HDR_JPEG) {
            val gainMap = com.example.hdr.GainMapProcessor.generateGainMap(render.sdr, render.hdr,
                checkCancellation = cancelCheck)
            var sdrBmp = render.sdr.toSdrBitmap(outputColorSpace, exportAdj.hdr.gamutMappingIntent, cancelCheck)

            if (targetMaxEdge != null && max(sdrBmp.width, sdrBmp.height) > targetMaxEdge) {
                val scale = targetMaxEdge.toFloat() / max(sdrBmp.width, sdrBmp.height).toFloat()
                val nw = (sdrBmp.width * scale).roundToInt().coerceAtLeast(1)
                val nh = (sdrBmp.height * scale).roundToInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(sdrBmp, nw, nh, true)
                if (scaled !== sdrBmp) sdrBmp.recycle()
                sdrBmp = scaled
            }
            if (settings.watermarkText.isNotBlank()) {
                val mutable = if (sdrBmp.isMutable) sdrBmp else sdrBmp.copy(Bitmap.Config.ARGB_8888, true).also { sdrBmp.recycle() }
                drawWatermark(mutable, settings.watermarkText.trim())
                sdrBmp = mutable
            }

            return RenderedExportPayload(
                floatBuffer = null,
                bitmap = sdrBmp,
                width = sdrBmp.width,
                height = sdrBmp.height,
                regeneratedGainMap = gainMap,
                outputColorSpace = outputColorSpace,
                iccProfileBytes = iccBytes
            )
        }

        // Convert SDR tone-mapped linear buffer to requested outputColorSpace with gamut mapping for 16-bit PNG/TIFF or 8-bit JPEG
        val targetLinear = render.sdr.convertLinearSpaceTo(outputColorSpace, cancelCheck)
        val encodedFloat = FloatRgbBuffer.allocate(targetLinear.width, targetLinear.height, sourceBitDepth = 16)
        val mapped = FloatArray(3)
        val dstTf = outputColorSpace.defaultTransfer
        for (i in 0 until targetLinear.pixelCount) {
            com.example.hdr.GamutMappingEngine.mapLinearPixel(
                targetLinear.r[i], targetLinear.g[i], targetLinear.b[i],
                outputColorSpace, settings.gamutMappingIntent, mapped, upperLimit = 1.0f
            )
            encodedFloat.r[i] = com.example.hdr.ColorManagementEngine.fromLinear(mapped[0].toDouble(), dstTf).toFloat().coerceIn(0f, 1f)
            encodedFloat.g[i] = com.example.hdr.ColorManagementEngine.fromLinear(mapped[1].toDouble(), dstTf).toFloat().coerceIn(0f, 1f)
            encodedFloat.b[i] = com.example.hdr.ColorManagementEngine.fromLinear(mapped[2].toDouble(), dstTf).toFloat().coerceIn(0f, 1f)
        }

        val resizedFloat = if (targetMaxEdge != null) encodedFloat.downsampleToMaxEdge(targetMaxEdge) else encodedFloat
        if (targetMaxEdge == null) {
            val (expW, expH) = computeExpectedDimensions(decodedW, decodedH, adjustments, settings)
            if (abs(resizedFloat.width - expW) > 2 || abs(resizedFloat.height - expH) > 2) {
                error("Dimensões de exportação inconsistentes: obtido ${resizedFloat.width}×${resizedFloat.height}, esperado ${expW}×${expH}.")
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
                height = resizedFloat.height,
                outputColorSpace = outputColorSpace,
                iccProfileBytes = iccBytes
            )
        }

        val bmp = resizedFloat.toDisplayBitmap8Bit()
        if (settings.watermarkText.isNotBlank()) {
            drawWatermark(bmp, settings.watermarkText.trim())
        }
        return RenderedExportPayload(
            floatBuffer = null,
            bitmap = bmp,
            width = bmp.width,
            height = bmp.height,
            outputColorSpace = outputColorSpace,
            iccProfileBytes = iccBytes
        )
    }

    private suspend fun encodePayloadToFile(
        payload: RenderedExportPayload,
        file: File,
        format: ExportFormat,
        quality: Int,
        sourceUriForExif: Uri? = null,
        stripGps: Boolean = true
    ): Boolean {
        payload.hdrStripPlan?.let { plan ->
            val ctx = coroutineContext
            StreamingHdrExport.encode(context.cacheDir, plan, file, { ctx.ensureActive() }, payload.streamingProgress ?: {}, engine) { primary ->
                if (sourceUriForExif != null) copyExifMetadata(sourceUriForExif, primary, stripGps)
            }
            return format == ExportFormat.ULTRA_HDR_JPEG
        }
        payload.rawStripPlan?.let { plan ->
            val ctx = coroutineContext
            StreamingRawExport.encode(context, engine, plan, file, { ctx.ensureActive() }, payload.streamingProgress ?: {})
            return false
        }
        payload.streamingPngPlan?.let { plan ->
            val exportContext = coroutineContext
            StreamingPngExport.encode(
                context = context, engine = engine, plan = plan, outputFile = file,
                checkCancellation = { exportContext.ensureActive() },
                onProgress = payload.streamingProgress ?: {}
            )
            return false // standard SDR PNG, not Ultra HDR
        }
        if (format == ExportFormat.ULTRA_HDR_JPEG) {
            val bitmap = payload.bitmap ?: error("Imagem base SDR indisponível para Ultra HDR.")
            val gainMap = payload.regeneratedGainMap ?: error("Gain map Ultra HDR não foi gerado.")
            val primaryTemp = createUniqueTempFile("jpg")
            val ctx = coroutineContext
            try {
                primaryTemp.outputStream().buffered().use { out ->
                    // getPixels converts wide-gamut Android bitmaps to sRGB. Preserve the existing
                    // wide-gamut bitmap codec for those exports.
                    if (bitmap.width.toLong() * bitmap.height >= 1_000_000 && payload.outputColorSpace == com.example.domain.model.HdrColorSpace.SRGB) {
                        val pixels = IntArray(bitmap.width)
                        StreamingJpegEncoder(out) { y, row ->
                            ctx.ensureActive()
                            bitmap.getPixels(pixels, 0, pixels.size, 0, y, pixels.size, 1)
                            for (x in pixels.indices) {
                                row[3*x] = (pixels[x] ushr 16).toByte()
                                row[3*x+1] = (pixels[x] ushr 8).toByte()
                                row[3*x+2] = pixels[x].toByte()
                            }
                        }.encode(bitmap.width, bitmap.height, quality.coerceIn(75, 100))
                    } else {
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(75, 100), out))
                    }
                }
                if (sourceUriForExif != null) copyExifMetadata(sourceUriForExif, primaryTemp, stripGps)
                val gainFile = createUniqueTempFile("jpg")
                try {
                    gainFile.outputStream().buffered().use { out ->
                        if (gainMap.pixelCount < 65536) {
                            val gm = gainMap.toGainMapBitmap()
                            try { check(gm.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(85, 98), out)) }
                            finally { gm.recycle() }
                        } else StreamingJpegEncoder(out) { y, row ->
                            ctx.ensureActive()
                            fun encode(v: Float) = (v.coerceIn(0f, 1f) * 255 + 0.5f).toInt().toByte()
                            for (x in 0 until gainMap.width) {
                                val i = y * gainMap.width + x
                                val r = encode(gainMap.r[i])
                                row[3*x] = r
                                row[3*x+1] = if (gainMap.isMultiChannel) encode(gainMap.g[i]) else r
                                row[3*x+2] = if (gainMap.isMultiChannel) encode(gainMap.b[i]) else r
                            }
                        }.encode(gainMap.width, gainMap.height, quality.coerceIn(85, 98))
                    }
                    com.example.hdr.UltraHdrCodec.writeContainer(primaryTemp, gainFile, gainMap.metadata,
                        file, payload.iccProfileBytes) { ctx.ensureActive() }
                } finally {
                    gainFile.delete()
                }
            } finally {
                primaryTemp.delete()
            }
            return true
        }
        if (format == ExportFormat.PNG_16BIT) {
            val buf = payload.floatBuffer ?: error("Buffer de alta profundidade indisponível para PNG 16-bit.")
            FileOutputStream(file).use { out ->
                Png16BitEncoder.encode(
                    buffer = buf,
                    output = out,
                    iccProfile = payload.iccProfileBytes,
                    iccProfileName = payload.outputColorSpace.labelPt,
                    checkCancellation = { /* checked by caller */ }
                )
            }
            return false
        }
        if (format == ExportFormat.TIFF_16BIT) {
            val buf = payload.floatBuffer ?: error("Buffer de alta profundidade indisponível para TIFF 16-bit.")
            FileOutputStream(file).use { out ->
                Tiff16BitEncoder.encode(
                    buffer = buf,
                    output = out,
                    iccProfile = payload.iccProfileBytes,
                    checkCancellation = { /* checked by caller */ }
                )
            }
            return false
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
            ExportFormat.PNG_16BIT, ExportFormat.TIFF_16BIT, ExportFormat.ULTRA_HDR_JPEG ->
                error("Formato especial tratado separadamente.")
        }
        val effectiveQuality = if (format.isLossless) 100 else quality.coerceIn(10, 100)
        if (format == ExportFormat.JPEG && payload.iccProfileBytes != null) {
            val baos = java.io.ByteArrayOutputStream()
            val ok = bitmap.compress(compressFormat, effectiveQuality, baos)
            if (!ok) error("Falha na codificação da imagem no formato ${format.label}.")
            val withIcc = com.example.hdr.IccProfileManager.embedIccInJpeg(baos.toByteArray(), payload.iccProfileBytes)
            file.writeBytes(withIcc)
        } else {
            FileOutputStream(file).use { out ->
                val ok = bitmap.compress(compressFormat, effectiveQuality, out)
                if (!ok) error("Falha na codificação da imagem no formato ${format.label}.")
            }
        }
        return false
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

            dstExif.setAttribute(ExifInterface.TAG_SOFTWARE, "PH Studio Android 1.7")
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
