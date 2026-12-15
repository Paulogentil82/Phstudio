package com.example

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.LightAdjustments
import com.example.export.BaselineJpegProbe
import com.example.export.StreamingPngExport
import com.example.imageprocessing.ImageProcessingEngine
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** Must run on Android; validates the real regional decoder rather than a mocked bitmap backend. */
@RunWith(AndroidJUnit4::class)
class PhStudio18RegionalExportDeviceTest {
    @Test
    fun ordinaryJpegRegionalStripesMatchLegacyReferenceWithinCodecTolerance() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("ph18-source-", ".jpg", context.cacheDir)
        val output = File.createTempFile("ph18-output-", ".png", context.cacheDir)
        val original = Bitmap.createBitmap(256, 192, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until original.height) for (x in 0 until original.width) {
                original.setPixel(x, y, android.graphics.Color.rgb(x, y, (x+y) and 255))
            }
            source.outputStream().use { assertTrue(original.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            // Some platform JPEG encoders attach ICC metadata. Remove APP1/APP2 from this synthetic
            // fixture ONLY, not from user photos, to exercise the deliberately narrow baseline route.
            val jpeg = source.readBytes()
            val cleaned = java.io.ByteArrayOutputStream()
            cleaned.write(jpeg, 0, 2)
            var pos = 2
            while (pos + 4 <= jpeg.size && (jpeg[pos].toInt() and 255) == 255) {
                val marker = jpeg[pos+1].toInt() and 255
                if (marker == 0xDA || marker == 0xD9) break
                val len = ((jpeg[pos+2].toInt() and 255) shl 8) or (jpeg[pos+3].toInt() and 255)
                require(len >= 2 && pos + 2 + len <= jpeg.size)
                if (marker != 0xE1 && marker != 0xE2) cleaned.write(jpeg, pos, len+2)
                pos += len+2
            }
            cleaned.write(jpeg, pos, jpeg.size-pos)
            source.writeBytes(cleaned.toByteArray())
            assertEquals(BaselineJpegProbe.Dimensions(256, 192), source.inputStream().use { BaselineJpegProbe.inspect(it) })
            val beforeHash = MessageDigest.getInstance("SHA-256").digest(source.readBytes())
            val engine = ImageProcessingEngine()
            val adjustments = AdjustmentSettings(light = LightAdjustments(exposure = 0.4f, contrast = 13f))
            StreamingPngExport.encode(context, engine, StreamingPngExport.Plan(Uri.fromFile(source), 256, 192, 8, 32, adjustments), output)
            val full = requireNotNull(BitmapFactory.decodeFile(source.path))
            val expected = engine.processBitmapSync(full, adjustments, applyCropAndGeometry = false, strictRequireLut = true)
            val actual = requireNotNull(BitmapFactory.decodeFile(output.path))
            try {
                assertEquals(expected.width, actual.width)
                assertEquals(expected.height, actual.height)
                var error = 0L
                var maxError = 0
                for (y in 0 until actual.height) for (x in 0 until actual.width) {
                    val p = expected.getPixel(x, y)
                    val q = actual.getPixel(x, y)
                    for (shift in listOf(0, 8, 16)) {
                        val diff = kotlin.math.abs(((p ushr shift) and 255) - ((q ushr shift) and 255))
                        error += diff
                        maxError = maxOf(maxError, diff)
                    }
                }
                // Regional platform JPEG decoders can differ slightly at MCU edges. Measure explicitly.
                assertTrue("MAE=$error, max=$maxError", error.toDouble() / (256 * 192 * 3) <= 1.0)
                assertTrue("Max channel error=$maxError", maxError <= 12)
                assertArrayEquals(beforeHash, MessageDigest.getInstance("SHA-256").digest(source.readBytes()))
            } finally {
                actual.recycle(); expected.recycle(); full.recycle()
            }
        } finally {
            original.recycle(); source.delete(); output.delete()
        }
    }
}
