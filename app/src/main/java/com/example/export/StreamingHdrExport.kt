package com.example.export

import com.example.domain.model.*
import com.example.hdr.*
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Original-size SDR PNG from a persisted HDR merge, using a whole-image peak and bounded bands. */
internal object StreamingHdrExport {
    data class Plan(val width: Int, val height: Int, val assetId: String, val store: HdrAssetStore,
                    val edits: AdjustmentSettings, val settings: ExportSettings)

    fun plan(project: PhotoProject, edits: AdjustmentSettings, settings: ExportSettings, store: HdrAssetStore?): Plan? {
        val asset = edits.hdr.hdrAssetId ?: return null
        val width = project.original.width
        val height = project.original.height
        if (store == null || width <= 0 || height <= 0 ||
            width.toLong() * height < 12_000_000 ||
            settings.resolutionPreset != ResolutionPreset.ORIGINAL || settings.watermarkText.isNotBlank() ||
            settings.outputColorSpace != HdrColorSpace.SRGB ||
            edits.hdr.toneMappingAlgorithm == ToneMappingAlgorithm.LOCAL_ADAPTIVE ||
            abs(edits.hdr.localContrast / 100f) > 0.01f ||
            !edits.copy(hdr = HdrDevelopmentSettings()).isNeutral() ||
            !store.matchesFloatHdrDimensions(asset, width, height)) return null
        when (settings.format) {
            ExportFormat.PNG -> if (edits.hdr.mode != HdrProcessingMode.HDR_TO_SDR) return null
            ExportFormat.ULTRA_HDR_JPEG -> if (edits.hdr.mode != HdrProcessingMode.HDR ||
                !ColorManagementEngine.hasSamePrimaries(edits.hdr.workingColorSpace, HdrColorSpace.SRGB)) return null
            else -> return null
        }
        return Plan(width, height, asset, store, edits, settings)
    }

    fun encode(cache: File, plan: Plan, output: File, checkCancellation: () -> Unit, progress: (Float) -> Unit,
               copyExif: (File) -> Unit = {}) {
        plan.store.openFloatHdrRaster(plan.assetId, cache, checkCancellation).use { raster ->
            require(raster.width == plan.width && raster.height == plan.height)
            val bandRows = maxOf(1, minOf(32, 262_144 / raster.width))
            fun prepare(top: Int): HdrImageBuffer = HdrProcessingEngine.prepareLinear(
                raster.readBand(top, minOf(bandRows, raster.height - top), checkCancellation),
                plan.edits, creativeEngine = null, activeLut = null, applyCropAndGeometry = false,
                resamplingQuality = OpticalResamplingQuality.LANCZOS_EXPORT, checkCancellation = checkCancellation
            )
            var peak = 0f
            var channelPeak = 0f
            for (top in 0 until raster.height step bandRows) {
                val prepared = prepare(top)
                peak = maxOf(peak, prepared.maxLuminance(checkCancellation))
                channelPeak = maxOf(channelPeak, prepared.maxChannelValue())
                progress(0.4f * (top + 1) / raster.height)
            }
            if (plan.settings.format == ExportFormat.ULTRA_HDR_JPEG) {
                fun hdrBand(top: Int) = HdrProcessingEngine.toneMapHdr(
                    prepare(top), plan.edits.hdr, checkCancellation, peak, channelPeak
                )
                var hdrPeak = 0f
                for (top in 0 until raster.height step bandRows) {
                    hdrPeak = maxOf(hdrPeak, hdrBand(top).maxLuminance(checkCancellation))
                    progress(0.4f + 0.2f * (top + 1) / raster.height)
                }
                writeUltraHdr(cache, plan, output, bandRows, ::hdrBand, hdrPeak, copyExif, checkCancellation, progress)
                return
            }
            var band: HdrImageBuffer? = null
            var top = -bandRows
            val mapped = FloatArray(3)
            output.outputStream().use { out ->
                StreamingPngEncoder.encode(raster.width, raster.height, 8, out, checkCancellation = checkCancellation) { y, row ->
                    if (band == null || y >= top + bandRows) {
                        top = y
                        band = HdrProcessingEngine.toneMapToSdr(prepare(y), plan.edits.hdr, checkCancellation, peak)
                            .convertLinearSpaceTo(HdrColorSpace.SRGB, checkCancellation)
                    }
                    val pixels = checkNotNull(band)
                    val offset = (y - top) * raster.width
                    for (x in 0 until raster.width) {
                        val i = offset + x
                        GamutMappingEngine.mapLinearPixel(pixels.r[i], pixels.g[i], pixels.b[i],
                            HdrColorSpace.SRGB, plan.settings.gamutMappingIntent, mapped, upperLimit = 1f)
                        for (channel in 0..2) {
                            val encoded = ColorManagementEngine.fromLinear(mapped[channel].toDouble(),
                                HdrColorSpace.SRGB.defaultTransfer).toFloat().coerceIn(0f, 1f)
                            row[3 * x + channel] = (encoded * 255f + 0.5f).toInt().toByte()
                        }
                    }
                    progress(0.4f + 0.6f * (y + 1) / raster.height)
                }
            }
            check(output.inputStream().use {
                StreamingPngEncoder.verifyStructure(it, raster.width, raster.height, 8, checkCancellation)
            })
        }
    }
    private fun writeUltraHdr(
        cache: File, plan: Plan, output: File, bandRows: Int,
        hdrBand: (Int) -> HdrImageBuffer, hdrPeak: Float, copyExif: (File) -> Unit,
        checkCancellation: () -> Unit, progress: (Float) -> Unit
    ) {
        val scale = minOf(1f, 1024f / maxOf(plan.width, plan.height))
        val gainW = (plan.width * scale).roundToInt().coerceAtLeast(1)
        val gainH = (plan.height * scale).roundToInt().coerceAtLeast(1)
        val space = plan.edits.hdr.workingColorSpace
        val hdrSamples = HdrImageBuffer.allocate(gainW, gainH, space)
        val sdrSamples = HdrImageBuffer.allocate(gainW, gainH, space)
        fun sample(index: Int, samples: Int, length: Int): Int =
            (((index + 0.5f) / samples) * length - 0.5f).roundToInt().coerceIn(0, length - 1)
        val sampleX = IntArray(gainW) { sample(it, gainW, plan.width) }
        val primary = File.createTempFile("ph-hdr-base-", ".jpg", cache)
        try {
            var nextGainRow = 0
            var top = -bandRows
            var bitmap: android.graphics.Bitmap? = null
            val pixels = IntArray(plan.width)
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
                                val sourceY = sample(nextGainRow, gainH, plan.height)
                                if (sourceY >= top + hdr.height) break
                                for (x in 0 until gainW) {
                                    val from = (sourceY - top) * plan.width + sampleX[x]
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
                        checkNotNull(bitmap).getPixels(pixels, 0, plan.width, 0, y - top, plan.width, 1)
                        for (x in pixels.indices) {
                            val pixel = pixels[x]
                            row[3 * x] = (pixel ushr 16).toByte()
                            row[3 * x + 1] = (pixel ushr 8).toByte()
                            row[3 * x + 2] = pixel.toByte()
                        }
                        progress(0.6f + 0.35f * (y + 1) / plan.height)
                    }.encode(plan.width, plan.height, plan.settings.quality.coerceIn(75, 100))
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
