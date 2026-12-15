package com.example

import android.graphics.BitmapFactory
import com.example.domain.model.GainMapMetadata
import com.example.hdr.UltraHdrCodec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class PhStudio18AndroidGainmapTest {
    @get:Rule val files = TemporaryFolder(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test fun skiaReadsIsoMetadataWithXmpDisabled() {
        val base = files.newFile()
        val gain = files.newFile()
        fun writeJpeg(file: java.io.File, width: Int, height: Int) {
            val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try { file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, it)) } }
            finally { image.recycle() }
        }
        writeJpeg(base, 64, 40)
        writeJpeg(gain, 16, 10)
        val file = files.newFile()
        UltraHdrCodec.writeContainer(base, gain, GainMapMetadata(), file, null) {}
        val bytes = file.readBytes()
        val ascii = String(bytes, Charsets.ISO_8859_1)
        val header = "http://ns.adobe.com/xap/1.0/"
        val isoOnly = ascii.replace(header, "x".repeat(header.length)).toByteArray(Charsets.ISO_8859_1)
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(isoOnly, 0, isoOnly.size))
        try {
            assertTrue(bitmap.hasGainmap())
            val decoded = requireNotNull(bitmap.gainmap)
            assertEquals(16, decoded.gainmapContents.width)
            assertEquals(10, decoded.gainmapContents.height)
            assertEquals(4f, decoded.ratioMax[0], 0.001f)
        } finally { bitmap.recycle() }
    }
}
