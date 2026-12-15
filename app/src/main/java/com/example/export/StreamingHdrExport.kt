package com.example.export

import com.example.domain.model.*
import com.example.hdr.*
import java.io.File
import kotlin.math.abs

/** Original-size SDR PNG from a persisted HDR merge, using a whole-image peak and bounded bands. */
internal object StreamingHdrExport {
    data class Plan(val width: Int, val height: Int, val assetId: String, val store: HdrAssetStore,
                    val edits: AdjustmentSettings, val settings: ExportSettings)

    fun plan(project: PhotoProject, edits: AdjustmentSettings, settings: ExportSettings, store: HdrAssetStore?): Plan? {
        val asset = edits.hdr.hdrAssetId ?: return null
        val width = project.original.width
        val height = project.original.height
        if (store == null || width <= 0 || height <= 0 ||
            width.toLong() * height < 12_000_000 || settings.format != ExportFormat.PNG ||
            settings.resolutionPreset != ResolutionPreset.ORIGINAL || settings.watermarkText.isNotBlank() ||
            settings.outputColorSpace != HdrColorSpace.SRGB || edits.hdr.mode != HdrProcessingMode.HDR_TO_SDR ||
            edits.hdr.toneMappingAlgorithm == ToneMappingAlgorithm.LOCAL_ADAPTIVE ||
            abs(edits.hdr.localContrast / 100f) > 0.01f ||
            !edits.copy(hdr = HdrDevelopmentSettings()).isNeutral() ||
            !store.matchesFloatHdrDimensions(asset, width, height)) return null
        return Plan(width, height, asset, store, edits, settings)
    }

    fun encode(cache: File, plan: Plan, output: File, checkCancellation: () -> Unit, progress: (Float) -> Unit) {
        plan.store.openFloatHdrRaster(plan.assetId, cache, checkCancellation).use { raster ->
            require(raster.width == plan.width && raster.height == plan.height)
            val bandRows = maxOf(1, minOf(32, 262_144 / raster.width))
            fun prepare(top: Int): HdrImageBuffer = HdrProcessingEngine.prepareLinear(
                raster.readBand(top, minOf(bandRows, raster.height - top), checkCancellation),
                plan.edits, creativeEngine = null, activeLut = null, applyCropAndGeometry = false,
                resamplingQuality = OpticalResamplingQuality.LANCZOS_EXPORT, checkCancellation = checkCancellation
            )
            var peak = 0f
            for (top in 0 until raster.height step bandRows) {
                peak = maxOf(peak, prepare(top).maxLuminance(checkCancellation))
                progress(0.4f * (top + 1) / raster.height)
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
}
