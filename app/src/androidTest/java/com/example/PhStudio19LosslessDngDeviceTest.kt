package com.example

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.domain.model.*
import com.example.export.ImageExporter
import com.example.export.StreamingPngEncoder
import com.example.export.StreamingRawExport
import com.example.imageprocessing.ImageProcessingEngine
import com.example.raw.DngBinaryDecoderBackend
import com.example.raw.LosslessJpegDecoder
import com.example.raw.RawDevelopmentSettings
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhStudio19LosslessDngDeviceTest {
    @Test
    fun losslessBayerStripsExportAtOriginalResolution(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("ph-lossless-", ".dng", context.cacheDir)
        val output = File.createTempFile("ph-lossless-", ".png", context.cacheDir)
        try {
            val width = 4000
            val height = 3000
            writeFixture(source, width, height, 24)
            source.inputStream().use {
                val raster = requireNotNull(DngBinaryDecoderBackend.openStrips(it.channel))
                val band = raster.read(22, 4)
                for (y in 0 until 4) for (x in 0 until width) {
                    assertEquals(sensorSample(x, 22 + y, 24), band.samples[y * width + x])
                }
            }
            val edits = AdjustmentSettings(rawDevelopment = RawDevelopmentSettings(rawColorNoiseReduction = 0f))
            val settings = ExportSettings(format = ExportFormat.PNG)
            val project = PhotoProject(id = "lossless-dng-test", original = OriginalImageReference(
                uriString = Uri.fromFile(source).toString(), displayName = "lossless.dng",
                mimeType = "image/x-adobe-dng", width = width, height = height, isRaw = true
            ), adjustments = edits)
            assertNotNull(StreamingRawExport.plan(context, project, edits, settings))
            val result = ImageExporter(context, ImageProcessingEngine())
                .exportToFile(project, edits, settings, output).getOrThrow()
            assertEquals(width, result.width)
            assertEquals(height, result.height)
            assertTrue(output.inputStream().use { StreamingPngEncoder.verifyStructure(it, width, height, 8) })
            val preview = requireNotNull(BitmapFactory.decodeFile(output.path, BitmapFactory.Options().apply {
                inSampleSize = 32
            }))
            try {
                assertEquals(width / 32, preview.width)
                assertNotEquals(preview.getPixel(3, 3), preview.getPixel(preview.width - 4, preview.height - 4))
            } finally { preview.recycle() }
        } finally {
            source.delete()
            output.delete()
        }
    }

    private fun sensorSample(x: Int, y: Int, rows: Int): Int =
        512 + x * 3 + 8 * (y % rows) + 180 * ((y / rows) % 2)

    private fun writeFixture(file: File, width: Int, height: Int, rows: Int) {
        val count = height / rows
        val encoded = Array(2) { variant ->
            val samples = IntArray(width * rows) { i -> sensorSample(i % width, variant * rows + i / width, rows) }
            LosslessJpegDecoder.encode(samples, width, rows, components = 1, precision = 14)
        }
        val entries = 13
        val offsets = 8 + 2 + entries * 12 + 4
        val lengths = offsets + count * 4
        val header = ByteBuffer.allocate(lengths + count * 4).order(ByteOrder.LITTLE_ENDIAN)
        header.putShort(0x4949).putShort(42).putInt(8).putShort(entries.toShort())
        fun tag(id: Int, type: Int, count: Int, value: Int) {
            header.putShort(id.toShort()).putShort(type.toShort()).putInt(count).putInt(value)
        }
        tag(256, 4, 1, width)
        tag(257, 4, 1, height)
        tag(258, 3, 1, 14)
        tag(259, 3, 1, 7)
        tag(262, 3, 1, 32803)
        tag(273, 4, count, offsets)
        tag(274, 3, 1, 1)
        tag(277, 3, 1, 1)
        tag(278, 4, 1, rows)
        tag(279, 4, count, lengths)
        tag(33421, 3, 2, 0x00020002)
        tag(33422, 1, 4, 0x02010100)
        tag(50706, 1, 4, 0x00000401)
        header.putInt(0)
        var cursor = header.capacity()
        repeat(count) {
            header.putInt(cursor)
            cursor += encoded[it % 2].size
        }
        repeat(count) { header.putInt(encoded[it % 2].size) }
        file.outputStream().buffered().use { out ->
            out.write(header.array())
            repeat(count) { out.write(encoded[it % 2]) }
        }
    }
}
