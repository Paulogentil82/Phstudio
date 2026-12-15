package com.example.export

import com.example.domain.model.*
import com.example.hdr.*
import com.example.optics.OpticalCorrectionEngine
import com.example.raw.FloatRgbBuffer
import com.example.imageprocessing.ImageProcessingEngine
import com.example.imageprocessing.EffectsProcessor
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Original-size SDR PNG from a persisted HDR merge, and Ultra HDR JPEG using whole-image statistics and bounded bands. */
internal object StreamingHdrExport {
    data class Plan(val width: Int, val height: Int, val assetId: String, val store: HdrAssetStore,
                    val edits: AdjustmentSettings, val settings: ExportSettings) {
        val transform = OpticalCorrectionEngine.prepareTransform(width, height, edits.optical, edits.geometry, edits.crop)
    }

    fun plan(project: PhotoProject, edits: AdjustmentSettings, settings: ExportSettings, store: HdrAssetStore?): Plan? {
        val asset = edits.hdr.hdrAssetId ?: return null
        val width = project.original.width
        val height = project.original.height
        if (store == null || width <= 0 || height <= 0 ||
            width.toLong() * height < 12_000_000 ||
            2L * requiredHalo(edits, width, height) >= 262_144 / width ||
            settings.resolutionPreset != ResolutionPreset.ORIGINAL || settings.watermarkText.isNotBlank() ||
            settings.outputColorSpace != HdrColorSpace.SRGB ||
            edits.hdr.toneMappingAlgorithm == ToneMappingAlgorithm.LOCAL_ADAPTIVE ||
            abs(edits.hdr.localContrast / 100f) > 0.01f ||
            !store.matchesFloatHdrDimensions(asset, width, height)) return null
        when (settings.format) {
            ExportFormat.PNG -> if (edits.hdr.mode != HdrProcessingMode.HDR_TO_SDR ||
                !edits.copy(hdr = HdrDevelopmentSettings()).isNeutral()) return null
            ExportFormat.ULTRA_HDR_JPEG -> if (edits.hdr.mode != HdrProcessingMode.HDR ||
                !edits.rawDevelopment.isNeutral() || (edits.optical.enabled && !edits.optical.defringe.isNeutral()) ||
                !ColorManagementEngine.hasSamePrimaries(edits.hdr.workingColorSpace, HdrColorSpace.SRGB)) return null
            else -> return null
        }
        return Plan(width, height, asset, store, edits, settings)
    }

    private fun requiredHalo(edits: AdjustmentSettings, width: Int, height: Int): Int {
        val maskRadius = com.example.imageprocessing.MaskProcessor.dependencyRadius(edits.masks, width, height)
        val effectsRadius = EffectsProcessor.computeRequiredHalo(edits.effects, DetailSettings(), width, height)
        val denoiseRadius = EffectsProcessor.computeRequiredHalo(
            EffectsSettings(), edits.detail.copy(sharpening = 0f), width, height
        )
        val sharpenRadius = EffectsProcessor.computeRequiredHalo(
            EffectsSettings(), edits.detail.copy(luminanceNoiseReduction = 0f, colorNoiseReduction = 0f), width, height
        )
        // Effects and detail consume the results of the preceding filters.
        return maskRadius + effectsRadius + denoiseRadius + sharpenRadius
    }

    fun encode(cache: File, plan: Plan, output: File, checkCancellation: () -> Unit, progress: (Float) -> Unit,
               engine: ImageProcessingEngine? = null,
               copyExif: (File) -> Unit = {}) {
        for (layer in plan.edits.masks.layers) {
            if (!layer.enabled || layer.adjustments.isNeutral()) continue
            for (asset in layer.referencedAiMaskAssetIds()) {
                checkCancellation()
                check(engine?.aiMaskResolver?.resolveMask(asset) != null) {
                    "Máscara de IA indisponível para a exportação."
                }
            }
        }
        plan.store.openFloatHdrRaster(plan.assetId, cache, checkCancellation).use { raster ->
            require(raster.width == plan.width && raster.height == plan.height)
            val halo = requiredHalo(plan.edits, raster.width, raster.height)
            val maxRows = 262_144 / raster.width
            require(2L * halo < maxRows)
            val bandRows = minOf(32, maxRows - 2 * halo)
            val baseEdits = AdjustmentSettings(hdr = plan.edits.hdr)
            fun prepare(top: Int, edits: AdjustmentSettings, global: Float? = null): HdrImageBuffer {
                val rows = minOf(bandRows, raster.height - top)
                val start = if (global == null) top else maxOf(0, top - halo)
                val end = if (global == null) top + rows else minOf(raster.height, top + rows + halo)
                val prepared = HdrProcessingEngine.prepareLinear(
                    raster.readBand(start, end - start, checkCancellation),
                    edits, creativeEngine = engine, activeLut = null, applyCropAndGeometry = false,
                    resamplingQuality = OpticalResamplingQuality.LANCZOS_EXPORT, checkCancellation = checkCancellation,
                    globalCreativeLuminance = global, bandTop = start, fullImageHeight = raster.height
                )
                if (prepared.height == rows) return prepared
                val from = (top - start) * raster.width
                val until = from + rows * raster.width
                return HdrImageBuffer(raster.width, rows, prepared.r.copyOfRange(from, until),
                    prepared.g.copyOfRange(from, until), prepared.b.copyOfRange(from, until),
                    prepared.colorSpace, prepared.transferFunction, prepared.isSceneReferred,
                    prepared.sdrWhiteReference, prepared.sourceBitDepth)
            }
            val hasCreative = !plan.edits.copy(hdr = HdrDevelopmentSettings(), crop = CropSettings(),
                geometry = GeometrySettings(), optical = OpticalCorrectionSettings()).isNeutral()
            val creativePeak = if (hasCreative) (0 until raster.height step bandRows).maxOf {
                prepare(it, baseEdits).maxLuminance(checkCancellation)
            } else null
            val transform = plan.transform
            val disk = if (transform.isNeutral) null else DiskRgbImage.create(cache, raster.width, raster.height, 0)
            disk.use {
                if (disk != null) {
                    for (top in 0 until raster.height step bandRows) {
                        val rgb = prepare(top, plan.edits, creativePeak).toFloatRgbBuffer()
                        for (y in 0 until rgb.height) {
                            checkCancellation()
                            disk.writeRow(top + y, rgb, y * rgb.width)
                        }
                    }
                }
                val outWidth = transform.outWidth
                val outHeight = transform.outHeight
                val outputBandRows = minOf(bandRows, maxOf(1, 262_144 / outWidth))
                fun prepareOutput(top: Int): HdrImageBuffer {
                    if (disk == null) return prepare(top, plan.edits, creativePeak)
                    val rows = minOf(outputBandRows, outHeight - top)
                    val result = HdrImageBuffer.allocate(outWidth, rows, plan.edits.hdr.workingColorSpace)
                    val row = FloatRgbBuffer.allocate(outWidth, 1)
                    for (y in 0 until rows) {
                        checkCancellation()
                        disk.warpRow(transform, top + y, row, allowExtendedRange = true)
                        row.r.copyInto(result.r, y * outWidth)
                        row.g.copyInto(result.g, y * outWidth)
                        row.b.copyInto(result.b, y * outWidth)
                    }
                    return result
                }
                var peak = 0f
                var channelPeak = 0f
                for (top in 0 until outHeight step outputBandRows) {
                    val prepared = prepareOutput(top)
                    peak = maxOf(peak, prepared.maxLuminance(checkCancellation))
                    channelPeak = maxOf(channelPeak, prepared.maxChannelValue())
                    progress(0.4f * (top + 1) / outHeight)
                }
                if (plan.settings.format == ExportFormat.ULTRA_HDR_JPEG) {
                    fun hdrBand(top: Int) = HdrProcessingEngine.toneMapHdr(
                        prepareOutput(top), plan.edits.hdr, checkCancellation, peak, channelPeak
                    )
                    var hdrPeak = 0f
                    for (top in 0 until outHeight step outputBandRows) {
                        hdrPeak = maxOf(hdrPeak, hdrBand(top).maxLuminance(checkCancellation))
                        progress(0.4f + 0.2f * (top + 1) / outHeight)
                    }
                    writeUltraHdr(cache, plan, output, outputBandRows, ::hdrBand, hdrPeak, copyExif, checkCancellation, progress)
                    return
                }
                var band: HdrImageBuffer? = null
                var top = -bandRows
                val mapped = FloatArray(3)
                output.outputStream().use { out ->
                    StreamingPngEncoder.encode(outWidth, outHeight, 8, out, checkCancellation = checkCancellation) { y, row ->
                        if (band == null || y >= top + outputBandRows) {
                            top = y
                            band = HdrProcessingEngine.toneMapToSdr(prepareOutput(y), plan.edits.hdr, checkCancellation, peak)
                                .convertLinearSpaceTo(HdrColorSpace.SRGB, checkCancellation)
                        }
                        val pixels = checkNotNull(band)
                        val offset = (y - top) * outWidth
                        for (x in 0 until outWidth) {
                            val i = offset + x
                            GamutMappingEngine.mapLinearPixel(pixels.r[i], pixels.g[i], pixels.b[i],
                                HdrColorSpace.SRGB, plan.settings.gamutMappingIntent, mapped, upperLimit = 1f)
                            for (channel in 0..2) {
                                val encoded = ColorManagementEngine.fromLinear(mapped[channel].toDouble(),
                                    HdrColorSpace.SRGB.defaultTransfer).toFloat().coerceIn(0f, 1f)
                                row[3 * x + channel] = (encoded * 255f + 0.5f).toInt().toByte()
                            }
                        }
                        progress(0.4f + 0.6f * (y + 1) / outHeight)
                    }
                }
                check(output.inputStream().use {
                    StreamingPngEncoder.verifyStructure(it, outWidth, outHeight, 8, checkCancellation)
                })
            }
        }
    }
    private fun writeUltraHdr(
        cache: File, plan: Plan, output: File, bandRows: Int,
        hdrBand: (Int) -> HdrImageBuffer, hdrPeak: Float, copyExif: (File) -> Unit,
        checkCancellation: () -> Unit, progress: (Float) -> Unit
    ) {
        val scale = minOf(1f, 1024f / maxOf(plan.transform.outWidth, plan.transform.outHeight))
        val gainW = (plan.transform.outWidth * scale).roundToInt().coerceAtLeast(1)
        val gainH = (plan.transform.outHeight * scale).roundToInt().coerceAtLeast(1)
        val space = plan.edits.hdr.workingColorSpace
        val hdrSamples = HdrImageBuffer.allocate(gainW, gainH, space)
        val sdrSamples = HdrImageBuffer.allocate(gainW, gainH, space)
        fun sample(index: Int, samples: Int, length: Int): Int =
            (((index + 0.5f) / samples) * length - 0.5f).roundToInt().coerceIn(0, length - 1)
        val sampleX = IntArray(gainW) { sample(it, gainW, plan.transform.outWidth) }
        val primary = File.createTempFile("ph-hdr-base-", ".jpg", cache)
        try {
            var nextGainRow = 0
            var top = -bandRows
            var bitmap: android.graphics.Bitmap? = null
            val pixels = IntArray(plan.transform.outWidth)
            try {
                primary.outputStream().buffered().use { out ->
                    StreamingJpegEncoder(out) { y, row ->
                        checkCancellation()
                        if (bitmap == null || y >= top + bandRows) {
                            bitmap?.recycle()
                            bitmap = null
                            top = y
                            val hdr = hdrBand(top)
                            val sdr = HdrProcessingEngine.toneMapHdrBase(hdr, plan.edits.hdr, checkCancellation, hdrPeak)
                            while (nextGainRow < gainH) {
                                val sourceY = sample(nextGainRow, gainH, plan.transform.outHeight)
                                if (sourceY >= top + hdr.height) break
                                for (x in 0 until gainW) {
                                    val from = (sourceY - top) * plan.transform.outWidth + sampleX[x]
                                    val to = nextGainRow * gainW + x
                                    hdrSamples.r[to] = hdr.r[from]
                                    hdrSamples.g[to] = hdr.g[from]
                                    hdrSamples.b[to] = hdr.b[from]
                                    sdrSamples.r[to] = sdr.r[from]
                                    sdrSamples.g[to] = sdr.g[from]
                                    sdrSamples.b[to] = sdr.b[from]
                                }
                                nextGainRow++
                            }
                            bitmap = sdr.toSdrBitmap(HdrColorSpace.SRGB, plan.edits.hdr.gamutMappingIntent, checkCancellation)
                        }
                        checkNotNull(bitmap).getPixels(pixels, 0, plan.transform.outWidth, 0, y - top, plan.transform.outWidth, 1)
                        for (x in pixels.indices) {
                            val pixel = pixels[x]
                            row[3 * x] = (pixel ushr 16).toByte()
                            row[3 * x + 1] = (pixel ushr 8).toByte()
                            row[3 * x + 2] = pixel.toByte()
                        }
                        progress(0.6f + 0.35f * (y + 1) / plan.transform.outHeight)
                    }.encode(plan.transform.outWidth, plan.transform.outHeight, plan.settings.quality.coerceIn(75, 100))
                }
            } finally { bitmap?.recycle() }
            check(nextGainRow == gainH)
            copyExif(primary)
            val gainMap = GainMapProcessor.generateGainMap(sdrSamples, hdrSamples, checkCancellation = checkCancellation)
            val gain = File.createTempFile("ph-hdr-gain-", ".jpg", cache)
            try {
                val image = gainMap.toGainMapBitmap()
                try {
                    gain.outputStream().use {
                        check(image.compress(android.graphics.Bitmap.CompressFormat.JPEG, plan.settings.quality.coerceIn(85, 98), it))
                    }
                } finally { image.recycle() }
                val profile = if (plan.settings.embedIccProfile) IccProfileManager.generateIccProfile(HdrColorSpace.SRGB) else null
                UltraHdrCodec.writeContainer(primary, gain, gainMap.metadata, output, profile, checkCancellation)
                progress(1f)
            } finally { gain.delete() }
        } finally { primary.delete() }
    }

}
