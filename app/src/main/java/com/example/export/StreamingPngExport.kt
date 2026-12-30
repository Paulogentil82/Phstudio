package com.example.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportSettings
import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrSourceKind
import com.example.domain.model.PhotoProject
import com.example.domain.model.ResolutionPreset
import com.example.imageprocessing.ImageDecoderUtil
import com.example.imageprocessing.ImageProcessingEngine
import com.example.raw.FloatRgbBuffer
import com.example.optics.OpticalCorrectionEngine
import java.io.File
import java.io.FileOutputStream

/** First out-of-core route: standard SDR baseline JPEG -> original-size sRGB PNG 8/16 or TIFF 16. */
internal object StreamingPngExport {
    private const val MIN_PIXELS = 24_000_000L
    private const val MIB = 1024L * 1024L
    private const val MAX_STRIPE_PIXELS = 1_048_576L
    private const val BYTES_PER_WORKING_PIXEL = 64L // conservative managed working-set estimate, not measured

    data class Plan(
        val sourceUri: Uri,
        val width: Int,
        val height: Int,
        val bitDepth: Int,
        val stripeRows: Int,
        val adjustments: AdjustmentSettings,
        val format: ExportFormat = if (bitDepth == 16) ExportFormat.PNG_16BIT else ExportFormat.PNG,
        val rawWidth: Int = width,
        val rawHeight: Int = height,
        val orientation: Int = 1,
        val quality: Int = 92,
        val icc: ByteArray? = null
    ) {
        val transform = OpticalCorrectionEngine.prepareTransform(width, height, adjustments.optical,
            adjustments.geometry, adjustments.crop)
        val halo = requiredHalo(adjustments, width, height)
    }

    /** Deliberately whitelist only coordinate-independent creative stages. */
    fun supportsAdjustments(a: AdjustmentSettings): Boolean =
        a.rawDevelopment.isNeutral() && a.detail.isNeutral() &&
            a.masks.maxBackgroundBlurStrength() == 0f && a.masks.layers.none { it.enabled && it.type.isAiMask } &&
            a.hdr.isNeutral()

    private fun requiredHalo(a: AdjustmentSettings, width: Int, height: Int): Int =
        com.example.imageprocessing.MaskProcessor.dependencyRadius(a.masks, width, height) +
            com.example.imageprocessing.EffectsProcessor.computeRequiredHalo(a.effects, a.detail, width, height) +
            if (a.optical.enabled && !a.optical.defringe.isNeutral()) 4 else 0

    fun planOrNull(
        context: Context,
        project: PhotoProject,
        adjustments: AdjustmentSettings,
        settings: ExportSettings,
        minimumPixels: Long = MIN_PIXELS
    ): Plan? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || project.original.isRaw ||
            !project.original.mimeType.equals("image/jpeg", ignoreCase = true) ||
            settings.resolutionPreset != ResolutionPreset.ORIGINAL ||
            settings.format !in setOf(ExportFormat.JPEG, ExportFormat.PNG, ExportFormat.PNG_16BIT, ExportFormat.TIFF_16BIT) ||
            settings.outputColorSpace != HdrColorSpace.SRGB || settings.watermarkText.isNotBlank() ||
            !supportsAdjustments(adjustments)) return null
        project.original.hdrMetadata?.let { meta ->
            if (meta.isUltraHdr || meta.hasGainMap || meta.sourceKind != HdrSourceKind.SDR_STANDARD ||
                meta.detectedColorSpace != HdrColorSpace.SRGB || meta.bitDepthPerChannel != 8) return null
        }
        val width = project.original.width
        val height = project.original.height
        if (width <= 0 || height <= 0) return null
        val pixels = width.toLong() * height.toLong()
        if (pixels < minimumPixels && ImageDecoderUtil.estimateExportMemory(width, height).isFeasible) return null
        val bitDepth = if (settings.format.isHighBitDepth16) 16 else 8
        if (width > StreamingPngEncoder.MAX_DIMENSION || height > StreamingPngEncoder.MAX_DIMENSION ||
            pixels > StreamingPngEncoder.MAX_PIXELS) return null
        val uri = Uri.parse(project.original.uriString)
        val dimensions = try {
            ImageDecoderUtil.openStream(context, uri)?.use { BaselineJpegProbe.inspect(it) }
        } catch (_: java.io.IOException) { null } catch (_: SecurityException) { null } ?: return null
        val orientation = try {
            ImageDecoderUtil.openStream(context, uri)?.use { input ->
                ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: return null
        } catch (_: java.io.IOException) { return null } catch (_: SecurityException) { return null }
        val normalizedOrientation = try { ExifStripeMapping.normalize(orientation) } catch (_: IllegalArgumentException) { return null }
        val mapping = ExifStripeMapping(dimensions.width, dimensions.height, normalizedOrientation)
        if (mapping.width != width || mapping.height != height) return null
        val runtime = Runtime.getRuntime()
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        val workingBudget = minOf(64 * MIB, (available - 32 * MIB).coerceAtLeast(0L) / 2)
        val stripePixels = minOf(MAX_STRIPE_PIXELS, workingBudget / BYTES_PER_WORKING_PIXEL)
        val stripeRows = minOf(height.toLong(), 256L, (stripePixels / width) - 2 * requiredHalo(adjustments, width, height)).toInt()
        if (stripeRows < 1) return null
        return Plan(uri, width, height, bitDepth, stripeRows, adjustments, settings.format, dimensions.width, dimensions.height, normalizedOrientation, settings.quality.coerceIn(10, 100),
            if (bitDepth == 16 && settings.embedIccProfile) com.example.hdr.IccProfileManager.generateIccProfile(HdrColorSpace.SRGB) else null)
    }

    /** Output must be a caller-owned temporary/new file; never pass the original URI's file. */
    @Suppress("DEPRECATION")
    fun encode(
        context: Context,
        engine: ImageProcessingEngine,
        plan: Plan,
        outputFile: File,
        checkCancellation: () -> Unit = {},
        onProgress: (Float) -> Unit = {}
    ) {
        checkCancellation()
        StreamingPngEncoder.validateDimensions(plan.width, plan.height, plan.bitDepth)
        val mapping = ExifStripeMapping(plan.rawWidth, plan.rawHeight, plan.orientation)
        require(mapping.width == plan.width && mapping.height == plan.height)
        require(plan.format in setOf(ExportFormat.JPEG, ExportFormat.PNG, ExportFormat.PNG_16BIT, ExportFormat.TIFF_16BIT) &&
            plan.bitDepth == (if (plan.format.isHighBitDepth16) 16 else 8)) { "Formato de exportação incompatível." }
        require(supportsAdjustments(plan.adjustments) && plan.stripeRows in 1..minOf(256, plan.height) &&
            plan.width.toLong() * minOf(plan.height, plan.stripeRows + 2 * plan.halo) <= MAX_STRIPE_PIXELS) { "Plano de exportação incompatível." }
        require(plan.sourceUri.scheme != "file" || File(plan.sourceUri.path.orEmpty()).canonicalFile != outputFile.canonicalFile) {
            "O arquivo original não pode ser sobrescrito."
        }
        val outW = plan.transform.outWidth
        val outH = plan.transform.outHeight
        StreamingPngEncoder.validateDimensions(outW, outH, plan.bitDepth)
        val rawBytes = outW.toLong() * outH * (if (plan.bitDepth == 16) 6 else 3)
        val estimatedWorstOutput = if (plan.format == ExportFormat.TIFF_16BIT) {
            StreamingTiffEncoder.expectedBytes(outW, outH) + 16 * MIB
        } else rawBytes + rawBytes / 100 + plan.height + 16 * MIB
        val availableDisk = outputFile.parentFile?.usableSpace ?: 0L
        require(availableDisk >= estimatedWorstOutput) { "Espaço insuficiente para exportação em blocos." }
        // Re-probe before encoding: refuse a changed source instead of dropping HDR/ICC metadata.
        val sourceDimensions = ImageDecoderUtil.openStream(context, plan.sourceUri)?.use { BaselineJpegProbe.inspect(it) }
        require(sourceDimensions != null && sourceDimensions.width == plan.rawWidth && sourceDimensions.height == plan.rawHeight) {
            "A fotografia original mudou ou não é compatível com a exportação em blocos."
        }
        val currentOrientation = ImageDecoderUtil.openStream(context, plan.sourceUri)?.use { input ->
            ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: error("Não foi possível verificar a orientação da fotografia.")
        require(ExifStripeMapping.normalize(currentOrientation) == plan.orientation) {
            "A orientação da fotografia não é compatível com esta exportação em blocos."
        }
        val descriptor = context.contentResolver.openFileDescriptor(plan.sourceUri, "r")
            ?: error("Não foi possível abrir a fotografia original para leitura regional.")
        val started = android.os.SystemClock.elapsedRealtime()
        var peakSampledHeap = 0L
        try {
            descriptor.use { fd ->
                val decoder = BitmapRegionDecoder.newInstance(fd.fileDescriptor, false)
                    ?: error("Decodificação regional indisponível para esta fotografia.")
                try {
                    require(decoder.width == plan.rawWidth && decoder.height == plan.rawHeight) { "Dimensões da fotografia original alteradas." }
                    var stripe: FloatRgbBuffer? = null
                    var firstRow = -1
                    var endRow = -1
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = 1
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
                    }
                    FileOutputStream(outputFile).use { out ->
                        fun loadStripe(y: Int): FloatRgbBuffer {
                            checkCancellation()
                            if (stripe == null || y >= endRow) {
                                checkCancellation()
                                stripe = null // allow previous stripe to be collected before next decode
                                firstRow = maxOf(0, y - plan.halo)
                                endRow = minOf(plan.height, y + plan.stripeRows)
                                val bottom = minOf(plan.height, endRow + plan.halo)
                                val bounds = mapping.boundsForRows(firstRow, bottom)
                                val region = decoder.decodeRegion(Rect(bounds.left, bounds.top, bounds.right, bounds.bottom), opts)
                                    ?: error("Não foi possível ler a região ${y}–${bottom} da fotografia.")
                                val source = try {
                                    require(region.width == bounds.width && region.height == bounds.height) { "Decodificador regional retornou dimensões incorretas." }
                                    val pixels = IntArray(region.width * region.height)
                                    region.getPixels(pixels, 0, region.width, 0, 0, region.width, region.height)
                                    FloatRgbBuffer.allocate(plan.width, bottom - firstRow).also { buf ->
                                        for (localY in 0 until buf.height) {
                                            checkCancellation()
                                            val offset = localY * plan.width
                                            for (x in 0 until plan.width) {
                                                val sx = mapping.sourceX(x, firstRow + localY) - bounds.left
                                                val sy = mapping.sourceY(x, firstRow + localY) - bounds.top
                                                val p = pixels[sy * region.width + sx]
                                                buf.r[offset + x] = ((p ushr 16) and 255) / 255f
                                                buf.g[offset + x] = ((p ushr 8) and 255) / 255f
                                                buf.b[offset + x] = (p and 255) / 255f
                                            }
                                        }
                                    }
                                } finally {
                                    region.recycle()
                                }
                                stripe = engine.processExportStripe(source, plan.adjustments, plan.height, firstRow, checkCancellation)
                                val runtime = Runtime.getRuntime()
                                peakSampledHeap = maxOf(peakSampledHeap, runtime.totalMemory() - runtime.freeMemory())
                            }
                            return checkNotNull(stripe)
                        }
                        val disk = if (plan.transform.isNeutral) null else DiskRgbImage.create(
                            context.cacheDir, plan.width, plan.height,
                            estimatedWorstOutput
                        )
                        disk.use {
                            if (disk != null) {
                                for (y in 0 until plan.height) {
                                    val buf = loadStripe(y)
                                    disk.writeRow(y, buf, (y - firstRow) * plan.width)
                                }
                                stripe = null
                            }
                            val warped = if (disk != null) FloatRgbBuffer.allocate(outW, 1) else null
                            val fillRow: (Int, ByteArray) -> Unit = { y, bytes ->
                                checkCancellation()
                                val buf = if (warped != null && disk != null) {
                                    disk.warpRow(plan.transform, y, warped)
                                    warped
                                } else loadStripe(y)
                                val offset = if (warped != null) 0 else (y - firstRow) * plan.width
                                var b = 0
                                val max = if (plan.bitDepth == 16) 65_535 else 255
                                for (x in 0 until outW) {
                                    val i = offset + x
                                    val r = quantize(buf.r[i], max)
                                    val g = quantize(buf.g[i], max)
                                    val blue = quantize(buf.b[i], max)
                                    if (plan.bitDepth == 16) {
                                        bytes[b++] = (r ushr 8).toByte(); bytes[b++] = r.toByte()
                                        bytes[b++] = (g ushr 8).toByte(); bytes[b++] = g.toByte()
                                        bytes[b++] = (blue ushr 8).toByte(); bytes[b++] = blue.toByte()
                                    } else {
                                        bytes[b++] = r.toByte(); bytes[b++] = g.toByte(); bytes[b++] = blue.toByte()
                                    }
                                }
                                if ((y and 31) == 0 || y + 1 == outH) onProgress((y + 1).toFloat() / outH)
                            }
                            if (plan.format == ExportFormat.JPEG) {
                                val buffered = out.buffered()
                                StreamingJpegEncoder(buffered, fillRow).encode(outW, outH, plan.quality)
                                buffered.flush()
                            } else if (plan.format == ExportFormat.TIFF_16BIT) {
                                StreamingTiffEncoder.encodeWithProfile(outW, outH, out, plan.icc, checkCancellation, fillRow)
                            } else {
                                StreamingPngEncoder.encode(outW, outH, plan.bitDepth, out,
                                    checkCancellation = checkCancellation, icc = plan.icc, fillRow = fillRow)
                            }
                        }
                    }
                    checkCancellation()
                    val valid = if (plan.format == ExportFormat.JPEG) {
                        outputFile.inputStream().use { BaselineJpegProbe.inspect(it) } ==
                            BaselineJpegProbe.Dimensions(outW, outH) &&
                            java.io.RandomAccessFile(outputFile, "r").use {
                                it.seek(it.length() - 2)
                                it.readUnsignedShort() == 0xffd9
                            }
                    } else if (plan.format == ExportFormat.TIFF_16BIT) {
                        StreamingTiffEncoder.verifyFile(outputFile, outW, outH, plan.icc)
                    } else outputFile.inputStream().use {
                        StreamingPngEncoder.verifyStructure(it, outW, outH, plan.bitDepth, checkCancellation)
                    }
                    require(valid) { "Falha na verificação estrutural do arquivo exportado." }
                } finally {
                    decoder.recycle()
                }
            }
        } catch (failure: Throwable) {
            outputFile.delete()
            throw failure
        }
    }

    private fun quantize(v: Float, max: Int): Int = (v.coerceIn(0f, 1f) * max + 0.5f).toInt().coerceIn(0, max)
}
