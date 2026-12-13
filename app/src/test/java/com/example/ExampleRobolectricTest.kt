package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.database.PhStudioDatabase
import com.example.data.database.PhotoProjectEntity
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ColorAdjustments
import com.example.domain.model.ColorChannelSettings
import com.example.domain.model.CropSettings
import com.example.domain.model.CurvePoint
import com.example.domain.model.EffectsSettings
import com.example.domain.model.HSLSettings
import com.example.domain.model.LightAdjustments
import com.example.domain.model.PresetCategory
import com.example.domain.model.ToneCurve
import com.example.domain.model.ToneCurveSettings
import com.example.histogram.HistogramAnalyzer
import com.example.imageprocessing.ImageProcessingEngine
import com.example.imageprocessing.ToneCurveMath
import com.example.presets.BuiltInPresetsLibrary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private val engine = ImageProcessingEngine()

    private fun createSyntheticGradientBitmap(width: Int = 64, height: Int = 64): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val r = (x * 255) / (width - 1)
                val g = (y * 255) / (height - 1)
                val b = 128
                bmp.setPixel(x, y, Color.rgb(r, g, b))
            }
        }
        return bmp
    }

    @Test
    fun `app identity and pt-BR resources are configured`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("PH Studio", context.getString(R.string.app_name))
        assertEquals("Biblioteca", context.getString(R.string.nav_library))
        assertEquals("Predefinições", context.getString(R.string.nav_presets))
        assertEquals("Configurações", context.getString(R.string.nav_settings))
    }

    @Test
    fun `built-in preset library contains 60 original presets across 10 categories`() {
        val all = BuiltInPresetsLibrary.all
        assertEquals(60, all.size)
        val nonCustomCategories = PresetCategory.entries.filter { it != PresetCategory.CUSTOM }
        assertEquals(10, nonCustomCategories.size)
        for (cat in nonCustomCategories) {
            assertEquals("Category $cat must have 6 presets", 6, all.count { it.category == cat })
        }
        assertEquals(60, all.map { it.id }.distinct().size)
    }

    @Test
    fun `neutral adjustments preserve original image pixels identically`() {
        val src = createSyntheticGradientBitmap()
        val out = engine.processBitmapSync(src, AdjustmentSettings())
        assertEquals(src.width, out.width)
        assertEquals(src.height, out.height)
        for (y in 0 until src.height step 4) {
            for (x in 0 until src.width step 4) {
                assertEquals(src.getPixel(x, y), out.getPixel(x, y))
            }
        }
        // Verify source bitmap was never mutated
        assertEquals(Color.rgb(0, 0, 128), src.getPixel(0, 0))
    }

    @Test
    fun `exposure increase brightens midtone pixels and decrease darkens them`() {
        val src = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(100, 100, 100))
        }
        val brighter = engine.processBitmapSync(
            src,
            AdjustmentSettings(light = LightAdjustments(exposure = 1.0f))
        )
        val darker = engine.processBitmapSync(
            src,
            AdjustmentSettings(light = LightAdjustments(exposure = -1.0f))
        )
        val bRed = Color.red(brighter.getPixel(8, 8))
        val dRed = Color.red(darker.getPixel(8, 8))
        // Physically accurate linear-light sRGB: 100/255 -> +1 EV ≈ 138, -1 EV ≈ 72
        assertTrue("Expected linear-light +1 EV ($bRed) in 130..146", bRed in 130..146)
        assertTrue("Expected linear-light -1 EV ($dRed) in 64..78", dRed in 64..78)
    }

    @Test
    fun `highlights and shadows selectively target their respective tonal regions`() {
        val src = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                // Left half dark shadows (40), right half bright highlights (220)
                val v = if (x < 8) 40 else 220
                src.setPixel(x, y, Color.rgb(v, v, v))
            }
        }
        val shadowLift = engine.processBitmapSync(
            src,
            AdjustmentSettings(light = LightAdjustments(shadows = 80f))
        )
        val darkDelta = Color.red(shadowLift.getPixel(2, 8)) - 40
        val brightDelta = abs(Color.red(shadowLift.getPixel(12, 8)) - 220)
        assertTrue("Shadows should lift significantly ($darkDelta)", darkDelta > 20)
        assertTrue("Highlights should remain largely unaffected ($brightDelta < $darkDelta)", brightDelta < darkDelta / 2)
    }

    @Test
    fun `temperature shifts red-blue balance warmly and coolly`() {
        val src = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(128, 128, 128))
        }
        val warm = engine.processBitmapSync(src, AdjustmentSettings(color = ColorAdjustments(temperature = 60f)))
        val cool = engine.processBitmapSync(src, AdjustmentSettings(color = ColorAdjustments(temperature = -60f)))

        val warmPx = warm.getPixel(4, 4)
        val coolPx = cool.getPixel(4, 4)
        assertTrue("Warm temp should make R > B", Color.red(warmPx) > Color.blue(warmPx) + 15)
        assertTrue("Cool temp should make B > R", Color.blue(coolPx) > Color.red(coolPx) + 15)
    }

    @Test
    fun `HSL red saturation affects red pixels without altering pure blue pixels`() {
        val src = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        for (y in 0 until 8) {
            for (x in 0 until 16) {
                src.setPixel(x, y, if (x < 8) Color.rgb(210, 40, 40) else Color.rgb(40, 60, 220))
            }
        }
        val out = engine.processBitmapSync(
            src,
            AdjustmentSettings(hsl = HSLSettings(red = ColorChannelSettings(saturation = -100f)))
        )
        val desatRed = out.getPixel(2, 4)
        val preservedBlue = out.getPixel(12, 4)
        assertTrue(
            "Red channel should become nearly neutral gray",
            abs(Color.red(desatRed) - Color.green(desatRed)) < 10
        )
        assertTrue(
            "Blue channel should retain strong blue dominance",
            Color.blue(preservedBlue) - Color.red(preservedBlue) > 150
        )
    }

    @Test
    fun `tone curve LUT maps midtones predictably and stays monotonic`() {
        val liftedCurve = ToneCurve(
            listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.72f), CurvePoint(1f, 1f))
        )
        val lut = ToneCurveMath.buildLut(liftedCurve)
        assertEquals(0f, lut[0], 0.001f)
        assertEquals(1f, lut[255], 0.001f)
        assertTrue("Midtone should be lifted near 0.72, got ${lut[128]}", lut[128] > 0.68f)
        for (i in 1..255) {
            assertTrue("LUT should remain non-decreasing at $i", lut[i] >= lut[i - 1] - 1e-4f)
        }
    }

    @Test
    fun `vignette darkens corners more than center and grain is deterministic`() {
        val src = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(160, 160, 160))
        }
        val vig = engine.processBitmapSync(
            src,
            AdjustmentSettings(effects = EffectsSettings(vignetteAmount = -80f))
        )
        val centerL = Color.red(vig.getPixel(32, 32))
        val cornerL = Color.red(vig.getPixel(1, 1))
        assertTrue("Corner ($cornerL) should be darker than center ($centerL)", cornerL < centerL - 30)

        val grainSettings = AdjustmentSettings(effects = EffectsSettings(grainAmount = 45f, grainSize = 40f))
        val grainA = engine.processBitmapSync(src, grainSettings)
        val grainB = engine.processBitmapSync(src, grainSettings)
        assertEquals(grainA.getPixel(20, 25), grainB.getPixel(20, 25))
    }

    @Test
    fun `non-destructive crop and 90-degree rotation produce accurate dimensions`() {
        val src = Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(90, 120, 150))
        }
        val cropped = engine.processBitmapSync(
            src,
            AdjustmentSettings(crop = CropSettings(left = 0.2f, top = 0.1f, right = 0.7f, bottom = 0.6f))
        )
        assertEquals(50, cropped.width)
        assertEquals(30, cropped.height)

        val rotated = engine.processBitmapSync(
            src,
            AdjustmentSettings(crop = CropSettings(rotationDegrees = 90))
        )
        assertEquals(60, rotated.width)
        assertEquals(100, rotated.height)
    }

    @Test
    fun `preset intensity scales from 0 percent neutral to 100 percent full effect`() {
        val src = createSyntheticGradientBitmap(32, 32)
        val preset = BuiltInPresetsLibrary.all.first { it.id == "cin_teal_orange" }
        val atZero = engine.processBitmapSync(src, preset.adjustments.scaledForPreset(0f))
        val atFull = engine.processBitmapSync(src, preset.adjustments.scaledForPreset(100f))

        assertEquals(src.getPixel(16, 16), atZero.getPixel(16, 16))
        assertNotEquals(src.getPixel(16, 16), atFull.getPixel(16, 16))
    }

    @Test
    fun `histogram analyzer computes real pixel distribution and clipping`() {
        val whiteBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val hist = HistogramAnalyzer.analyze(whiteBmp)
        assertTrue("All-white image should report ~100% highlight clipping", hist.highlightClippingPercent > 99f)
        assertEquals(0f, hist.shadowClippingPercent, 0.1f)
    }

    @Test
    fun `preset JSON serialization round-trip and Room project persistence work offline`() = runBlocking {
        val serializer = AdjustmentJsonSerializer()
        val preset = BuiltInPresetsLibrary.all.first()
        val json = serializer.exportPresetBundle(listOf(preset))
        val imported = serializer.importPresetBundle(json).getOrThrow()
        assertEquals(1, imported.size)
        assertEquals(preset.name, imported.first().name)
        assertEquals(preset.adjustments.light.contrast, imported.first().adjustments.light.contrast, 0.01f)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PhStudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val savedAdj = AdjustmentSettings(
                light = LightAdjustments(exposure = 0.75f, contrast = 22f),
                color = ColorAdjustments(temperature = 14f, saturation = 10f)
            )
            val entity = PhotoProjectEntity(
                id = "proj_test_1",
                originalUri = "file:///tmp/sample.jpg",
                displayName = "sample.jpg",
                mimeType = "image/jpeg",
                width = 4000,
                height = 3000,
                fileSizeBytes = 123456L,
                adjustmentsJson = serializer.serializeAdjustments(savedAdj),
                isFavorite = true,
                createdAt = 1000L,
                modifiedAt = 2000L,
                thumbnailPath = null
            )
            db.photoProjectDao().upsertProject(entity)
            val reloaded = db.photoProjectDao().getProjectById("proj_test_1")!!
            val restoredAdj = serializer.deserializeAdjustments(reloaded.adjustmentsJson)
            assertEquals(0.75f, restoredAdj.light.exposure, 0.001f)
            assertEquals(22f, restoredAdj.light.contrast, 0.001f)
            assertEquals(14f, restoredAdj.color.temperature, 0.001f)
            assertTrue(reloaded.isFavorite)
        } finally {
            db.close()
        }
    }
}
