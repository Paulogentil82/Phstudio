package com.example

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ExportFormat
import com.example.export.ExifStripeMapping
import com.example.export.StreamingPngExport
import com.example.export.StreamingTiffEncoder
import com.example.imageprocessing.ImageDecoderUtil
import com.example.imageprocessing.ImageProcessingEngine
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class PhStudio18OrientedExportDeviceTest {
    @Test fun rotatedRegionalPngAndTiffPreserveDimensionsAndOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("ph18-oriented-", ".jpg", context.cacheDir)
        val png = File.createTempFile("ph18-oriented-", ".png", context.cacheDir)
        val tiff = File.createTempFile("ph18-oriented-", ".tif", context.cacheDir)
        val bitmap = Bitmap.createBitmap(96,64,Bitmap.Config.ARGB_8888)
        try {
            for(y in 0 until bitmap.height) for(x in 0 until bitmap.width)
                bitmap.setPixel(x,y,android.graphics.Color.rgb(x*2,y*3,(x+y) and 255))
            val encoded=ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,95,it)) }.toByteArray()
            // Strip ancillary metadata only from this synthetic fixture so it passes the SDR probe.
            val clean=ByteArrayOutputStream(); clean.write(encoded,0,2)
            var p=2
            while(p+4<=encoded.size && (encoded[p].toInt() and 255)==255) {
                val marker=encoded[p+1].toInt() and 255
                if(marker==0xDA || marker==0xD9) break
                val len=((encoded[p+2].toInt() and 255) shl 8) or (encoded[p+3].toInt() and 255)
                require(len>=2 && p+2+len<=encoded.size)
                if(marker!=0xE1 && marker!=0xE2) clean.write(encoded,p,len+2)
                p+=len+2
            }
            clean.write(encoded,p,encoded.size-p)
            for(orientation in 1..8) {
                source.writeBytes(clean.toByteArray())
                ExifInterface(source.path).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION,orientation.toString());saveAttributes()
                }
                val sha=MessageDigest.getInstance("SHA-256").digest(source.readBytes())
                val map=ExifStripeMapping(96,64,orientation)
                val uri=Uri.fromFile(source);val engine=ImageProcessingEngine()
                val plan=StreamingPngExport.Plan(uri,map.width,map.height,8,16,AdjustmentSettings(),ExportFormat.PNG,96,64,orientation)
                StreamingPngExport.encode(context,engine,plan,png)
                val reference=requireNotNull(ImageDecoderUtil.decodeBitmap(context,uri,null))
                val actual=requireNotNull(BitmapFactory.decodeFile(png.path))
                try {
                    assertEquals(reference.width,actual.width);assertEquals(reference.height,actual.height)
                    var error=0L
                    for(y in 0 until actual.height) for(x in 0 until actual.width) for(shift in listOf(0,8,16))
                        error+=kotlin.math.abs(((reference.getPixel(x,y) ushr shift) and 255)-((actual.getPixel(x,y) ushr shift) and 255))
                    assertTrue("EXIF $orientation MAE=$error",error.toDouble()/(actual.width*actual.height*3)<=1.0)
                } finally { reference.recycle();actual.recycle() }
                StreamingPngExport.encode(context,engine,plan.copy(format=ExportFormat.TIFF_16BIT,bitDepth=16),tiff)
                assertTrue(StreamingTiffEncoder.verifyFile(tiff,map.width,map.height))
                assertArrayEquals(sha,MessageDigest.getInstance("SHA-256").digest(source.readBytes()))
            }
        } finally { bitmap.recycle();source.delete();png.delete();tiff.delete() }
    }
}
