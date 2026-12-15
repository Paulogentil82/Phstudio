package com.example.export

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.example.domain.model.*
import com.example.imageprocessing.ImageProcessingEngine
import com.example.raw.*
import java.io.File
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

/** Original-size SDR export from seekable DNG strips. */
internal object StreamingRawExport {
    data class Plan(val uri: Uri, val width: Int, val height: Int, val edits: AdjustmentSettings, val settings: ExportSettings)

    private fun <T> withChannel(context: Context, uri: Uri, block: (FileChannel) -> T): T {
        val fd = requireNotNull(context.contentResolver.openFileDescriptor(uri, "r"))
        return ParcelFileDescriptor.AutoCloseInputStream(fd).use { block(it.channel) }
    }

    fun plan(context: Context, project: PhotoProject, edits: AdjustmentSettings, settings: ExportSettings): Plan? {
        val raw = edits.rawDevelopment
        if (!project.original.isRaw || project.original.width.toLong() * project.original.height < 12_000_000 ||
            settings.resolutionPreset != ResolutionPreset.ORIGINAL || settings.watermarkText.isNotBlank() ||
            settings.outputColorSpace != HdrColorSpace.SRGB ||
            settings.format !in setOf(ExportFormat.PNG, ExportFormat.PNG_16BIT, ExportFormat.TIFF_16BIT, ExportFormat.JPEG) ||
            raw.whiteBalanceMode == RawWhiteBalanceMode.AUTO || !edits.geometry.isNeutral() || !edits.crop.isNeutral() ||
            !edits.optical.isNeutral() || !edits.detail.isNeutral() || !edits.effects.isNeutral() ||
            !edits.hdr.isNeutral() || !edits.masks.isNeutral() || !edits.restoration.isNeutral()) return null
        val uri = Uri.parse(project.original.uriString)
        return try {
            withChannel(context, uri) { channel ->
                DngBinaryDecoderBackend.openStrips(channel)?.let { source ->
                    Plan(uri, source.width, source.height, edits, settings)
                }
            }
        } catch (_: java.io.IOException) { null } catch (_: RawDecodeException) { null }
    }

    fun encode(context: Context, engine: ImageProcessingEngine, plan: Plan, output: File,
               checkCancellation: () -> Unit, progress: (Float) -> Unit) {
        val depth = if (plan.settings.format.isHighBitDepth16) 16 else 8
        StreamingPngEncoder.validateDimensions(plan.width, plan.height, depth)
        val bytes = plan.width.toLong() * plan.height * 3 * depth / 8
        require(output.absoluteFile.parentFile!!.usableSpace >= bytes + bytes / 50 + 16_777_216) {
            "Espaço insuficiente para a exportação RAW."
        }
        val rt = Runtime.getRuntime()
        val free = rt.maxMemory() - rt.totalMemory() + rt.freeMemory()
        val budget = minOf(32L shl 20, (free - (24L shl 20)) / 2)
        val raw = plan.edits.rawDevelopment
        val noiseReduction = raw.rawColorNoiseReduction > 1f || raw.rawLuminanceNoiseReduction > 1f
        val bytesPerPixel = if (noiseReduction) 128L else 96L
        val rows = minOf(64, ((budget / (bytesPerPixel * plan.width)).toInt() - 16) / 2 * 2)
        require(rows >= 2) { "Memória insuficiente para desenvolver as faixas RAW." }
        withChannel(context, plan.uri) { channel ->
            val source = requireNotNull(DngBinaryDecoderBackend.openStrips(channel))
            require(source.width == plan.width && source.height == plan.height)
            var stripe: FloatRgbBuffer? = null
            var top = 0
            var end = 0
            val fill: (Int, ByteArray) -> Unit = { y, dst ->
                checkCancellation()
                if (y >= end) {
                    top = maxOf(0, y - 8)
                    end = minOf(plan.height, y + rows)
                    val frame = source.read(top, minOf(plan.height, end + 8) - top)
                    val developed = RawProcessingEngine.developSync(frame, plan.edits.rawDevelopment,
                        checkCancellation = checkCancellation)
                    stripe = engine.processExportStripe(developed, plan.edits, plan.height, top, checkCancellation)
                }
                val image = checkNotNull(stripe)
                val channels = arrayOf(image.r, image.g, image.b)
                var k = 0
                for (x in 0 until plan.width) for (ch in channels) {
                    val sample = (ch[(y - top) * plan.width + x].coerceIn(0f, 1f) *
                        (if (depth == 16) 65535 else 255)).roundToInt()
                    if (depth == 16) dst[k++] = (sample ushr 8).toByte()
                    dst[k++] = sample.toByte()
                }
                progress((y + 1f) / plan.height)
            }
            output.outputStream().buffered().use { out ->
                when (plan.settings.format) {
                    ExportFormat.TIFF_16BIT -> StreamingTiffEncoder.encode(plan.width, plan.height, out, checkCancellation, fill)
                    ExportFormat.JPEG -> StreamingJpegEncoder(out, fill).encode(plan.width, plan.height, plan.settings.quality.coerceIn(10,100))
                    else -> StreamingPngEncoder.encode(plan.width, plan.height, depth, out, checkCancellation = checkCancellation, fillRow = fill)
                }
            }
        }
    }
}
