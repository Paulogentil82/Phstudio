package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.example.data.database.PhStudioDatabase
import com.example.data.database.PhotoProjectEntity
import com.example.data.repository.ProjectRepository
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.BrushPoint
import com.example.domain.model.ColorAdjustments
import com.example.domain.model.ColorChannelSettings
import com.example.domain.model.ColorGradingSettings
import com.example.domain.model.ColorWheelSettings
import com.example.domain.model.CropSettings
import com.example.domain.model.CurvePoint
import com.example.domain.model.DetailSettings
import com.example.domain.model.EditHistory
import com.example.domain.model.EditHistoryEntry
import com.example.domain.model.EffectsSettings
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportSettings
import com.example.domain.model.GeometrySettings
import com.example.domain.model.HSLSettings
import com.example.domain.model.LightAdjustments
import com.example.domain.model.LocalMaskAdjustments
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskSettings
import com.example.domain.model.MaskType
import com.example.domain.model.OriginalImageReference
import com.example.domain.model.PhotoProject
import com.example.domain.model.ResolutionPreset
import com.example.domain.model.ToneCurve
import com.example.domain.model.ToneCurveSettings
import com.example.export.ImageExporter
import com.example.imageprocessing.DecodePolicy
import com.example.imageprocessing.ImageDecoderUtil
import com.example.imageprocessing.ImageProcessingEngine
import com.example.imageprocessing.InsufficientMemoryForDecodeException
import com.example.imageprocessing.RuntimeShaderPreview
import com.example.presets.BuiltInPresetsLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhStudioAuditTest {

    private val engine = ImageProcessingEngine()

    private fun createRichTestBitmap(width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val fy = y.toFloat() / (height - 1).coerceAtLeast(1)
            for (x in 0 until width) {
                val fx = x.toFloat() / (width - 1).coerceAtLeast(1)
                val r = ((fx * 210f + 25f).toInt()).coerceIn(0, 255)
                val g = ((fy * 210f + 20f).toInt()).coerceIn(0, 255)
                val b = (((1f - fx * 0.6f) * 190f + 30f).toInt()).coerceIn(0, 255)
                pixels[y * width + x] = Color.rgb(r, g, b)
            }
        }
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun meanRgb(bitmap: Bitmap): Triple<Double, Double, Double> {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        for (px in pixels) {
            sr += (px ushr 16) and 0xFF
            sg += (px ushr 8) and 0xFF
            sb += px and 0xFF
        }
        val n = pixels.size.toDouble().coerceAtLeast(1.0)
        return Triple(sr / n, sg / n, sb / n)
    }

    @Test
    fun `all 60 built-in presets apply cleanly, scale from 0 to 200 percent, and preserve user crop and masks`() {
        val src = createRichTestBitmap(24, 24)
        val userCrop = CropSettings(left = 0.1f, top = 0.15f, right = 0.85f, bottom = 0.9f, rotationDegrees = 90)
        val userGeo = GeometrySettings(verticalPerspective = 12f)
        val userMask = MaskSettings(
            layers = listOf(MaskLayer(id = "m1", name = "Test", type = MaskType.LINEAR_GRADIENT))
        )
        val baseUser = AdjustmentSettings(crop = userCrop, geometry = userGeo, masks = userMask)

        assertEquals(60, BuiltInPresetsLibrary.all.size)
        for (preset in BuiltInPresetsLibrary.all) {
            assertFalse("Preset ${preset.id} must not be neutral", preset.adjustments.isNeutral())

            val merged = baseUser.applySelectedCategories(preset.adjustments, preset.includedCategories)
            assertEquals("Preset ${preset.id} must preserve crop", userCrop, merged.crop)
            assertEquals("Preset ${preset.id} must preserve geometry", userGeo, merged.geometry)
            assertEquals("Preset ${preset.id} must preserve masks", userMask, merged.masks)

            val atZero = engine.processBitmapSync(src, preset.adjustments.scaledForPreset(0f), applyCropAndGeometry = false)
            val atFull = engine.processBitmapSync(src, preset.adjustments.scaledForPreset(100f), applyCropAndGeometry = false)
            val atDouble = engine.processBitmapSync(src, preset.adjustments.scaledForPreset(200f), applyCropAndGeometry = false)

            assertEquals("Preset ${preset.id} at 0% must equal original", src.getPixel(12, 12), atZero.getPixel(12, 12))
            var diffPixels = 0
            for (y in 0 until 24 step 3) {
                for (x in 0 until 24 step 3) {
                    if (src.getPixel(x, y) != atFull.getPixel(x, y)) diffPixels++
                }
            }
            assertTrue("Preset ${preset.id} at 100% must visibly modify image", diffPixels > 0)
            assertEquals(24, atDouble.width)
            assertEquals(24, atDouble.height)
            atZero.recycle()
            atFull.recycle()
            atDouble.recycle()
        }
        src.recycle()
    }

    @Test
    fun `tiled processing with spatial halo produces seamless parity with single-pass processing`() = runBlocking {
        val src = createRichTestBitmap(100, 100)
        val complexSettings = AdjustmentSettings(
            light = LightAdjustments(exposure = 0.45f, contrast = 18f, highlights = -25f, shadows = 30f),
            color = ColorAdjustments(temperature = 16f, vibrance = 20f),
            effects = EffectsSettings(
                texture = 35f,
                clarity = 40f,
                dehaze = 25f,
                vignetteAmount = -35f,
                grainAmount = 22f,
                grainSize = 35f,
                softGlow = 15f
            ),
            detail = DetailSettings(sharpening = 35f, sharpeningRadius = 1.2f, luminanceNoiseReduction = 18f, colorNoiseReduction = 20f),
            masks = MaskSettings(
                layers = listOf(
                    MaskLayer(
                        id = "lin1",
                        name = "Sky",
                        type = MaskType.LINEAR_GRADIENT,
                        startX = 0.5f,
                        startY = 0.0f,
                        endX = 0.5f,
                        endY = 0.7f,
                        adjustments = LocalMaskAdjustments(exposure = -0.6f, contrast = 15f)
                    )
                )
            )
        )

        val singlePassEngine = ImageProcessingEngine(tileSize = 1024, tilePixelThreshold = Long.MAX_VALUE)
        val tiledEngine = ImageProcessingEngine(tileSize = 32, tilePixelThreshold = 100L)

        val singleOut = singlePassEngine.processBitmap(src, complexSettings, applyCropAndGeometry = false)
        var lastProgress = 0f
        val tiledOut = tiledEngine.processBitmap(src, complexSettings, applyCropAndGeometry = false) { p ->
            lastProgress = p
        }

        assertEquals(1f, lastProgress, 0.01f)
        assertEquals(singleOut.width, tiledOut.width)
        assertEquals(singleOut.height, tiledOut.height)

        var maxChannelDiff = 0
        for (y in 0 until 100) {
            for (x in 0 until 100) {
                val p1 = singleOut.getPixel(x, y)
                val p2 = tiledOut.getPixel(x, y)
                val dr = abs(Color.red(p1) - Color.red(p2))
                val dg = abs(Color.green(p1) - Color.green(p2))
                val db = abs(Color.blue(p1) - Color.blue(p2))
                maxChannelDiff = maxOf(maxChannelDiff, dr, dg, db)
            }
        }
        assertTrue(
            "Tiled halo processing must match single-pass seamlessly across tile seams (max diff=$maxChannelDiff)",
            maxChannelDiff <= 2
        )

        src.recycle()
        singleOut.recycle()
        tiledOut.recycle()
    }

    @Test
    fun `high-resolution tiled processing completes cleanly and respects coroutine cancellation`() = runBlocking {
        // 2400x1800 = 4.32 MP (> 2 MP threshold -> exercises multi-tile pipeline)
        val largeBmp = createRichTestBitmap(2400, 1800)
        val settings = AdjustmentSettings(
            light = LightAdjustments(exposure = 0.3f, contrast = 15f),
            effects = EffectsSettings(clarity = 20f, vignetteAmount = -20f)
        )
        val progressEvents = mutableListOf<Float>()
        val out = engine.processBitmap(largeBmp, settings, applyCropAndGeometry = false) { p ->
            progressEvents.add(p)
        }
        assertEquals(2400, out.width)
        assertEquals(1800, out.height)
        assertTrue("Expected multiple tile progress updates, got ${progressEvents.size}", progressEvents.size >= 4)
        assertEquals(1f, progressEvents.last(), 0.01f)
        out.recycle()

        // Verify cancellation inside tiled loop
        var cancelled = false
        val job = launch {
            try {
                engine.processBitmap(largeBmp, settings, applyCropAndGeometry = false) { p ->
                    if (p > 0.1f) cancel("Cancel mid-processing")
                }
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        job.join()
        assertTrue("Tiled processing must honor cancellation mid-flight", cancelled)
        largeBmp.recycle()
    }

    @Test
    fun `preview and full-resolution processing produce consistent tone and color`() = runBlocking {
        val full = createRichTestBitmap(640, 480)
        val preview = Bitmap.createScaledBitmap(full, 320, 240, true)
        val settings = AdjustmentSettings(
            light = LightAdjustments(exposure = 0.6f, contrast = 22f, highlights = -20f, shadows = 25f),
            color = ColorAdjustments(temperature = 18f, tint = -8f, vibrance = 25f),
            hsl = HSLSettings(red = ColorChannelSettings(saturation = 20f, luminance = 10f)),
            colorGrading = ColorGradingSettings(
                shadows = ColorWheelSettings(hue = 215f, saturation = 25f),
                highlights = ColorWheelSettings(hue = 42f, saturation = 20f)
            ),
            effects = EffectsSettings(clarity = 25f, vignetteAmount = -25f),
            detail = DetailSettings(sharpening = 25f)
        )

        val outFull = engine.processBitmap(full, settings, applyCropAndGeometry = false)
        val outPreview = engine.processBitmap(preview, settings, applyCropAndGeometry = false)

        val (fr, fg, fb) = meanRgb(outFull)
        val (pr, pg, pb) = meanRgb(outPreview)
        assertTrue("Red mean parity failed: full=$fr preview=$pr", abs(fr - pr) < 4.5)
        assertTrue("Green mean parity failed: full=$fg preview=$pg", abs(fg - pg) < 4.5)
        assertTrue("Blue mean parity failed: full=$fb preview=$pb", abs(fb - pb) < 4.5)

        full.recycle()
        preview.recycle()
        outFull.recycle()
        outPreview.recycle()
    }

    @Test
    fun `GPU RuntimeShader routing enables only for supported Light and Color settings`() {
        RuntimeShaderPreview.resetRuntimeFallbackForTest()
        assertTrue(RuntimeShaderPreview.isSupported())

        val lightAndColorOnly = AdjustmentSettings(
            light = LightAdjustments(exposure = 0.8f, contrast = 20f, highlights = -30f, shadows = 35f),
            color = ColorAdjustments(temperature = 15f, tint = -5f, vibrance = 25f, saturation = 10f)
        )
        assertTrue(RuntimeShaderPreview.supportsFullSettingsOnGpu(lightAndColorOnly))

        // Adding any CPU-only stage must disable pure GPU fast path so adjustments are never skipped or double-applied
        assertFalse(
            RuntimeShaderPreview.supportsFullSettingsOnGpu(
                lightAndColorOnly.copy(
                    curves = ToneCurveSettings(
                        master = ToneCurve(listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.65f), CurvePoint(1f, 1f)))
                    )
                )
            )
        )
        assertFalse(
            RuntimeShaderPreview.supportsFullSettingsOnGpu(
                lightAndColorOnly.copy(hsl = HSLSettings(blue = ColorChannelSettings(saturation = 30f)))
            )
        )
        assertFalse(
            RuntimeShaderPreview.supportsFullSettingsOnGpu(
                lightAndColorOnly.copy(effects = EffectsSettings(clarity = 20f))
            )
        )
        assertFalse(
            RuntimeShaderPreview.supportsFullSettingsOnGpu(
                lightAndColorOnly.copy(detail = DetailSettings(sharpening = 25f))
            )
        )
        assertFalse(
            RuntimeShaderPreview.supportsFullSettingsOnGpu(
                lightAndColorOnly.copy(crop = CropSettings(rotationDegrees = 90))
            )
        )
        assertFalse(
            RuntimeShaderPreview.supportsFullSettingsOnGpu(
                lightAndColorOnly.copy(
                    masks = MaskSettings(
                        listOf(
                            MaskLayer(
                                id = "m",
                                name = "M",
                                type = MaskType.RADIAL_GRADIENT,
                                adjustments = LocalMaskAdjustments(exposure = 0.5f)
                            )
                        )
                    )
                )
            )
        )
    }

    @Test
    fun `strict original decoding rejects low memory explicitly instead of silent downscale`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "strict_orig_test.png")
        val bmp = createRichTestBitmap(1600, 1200)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        try {
            // 1600x1200 requires ~15 MB bitmaps + 28 MB tile overhead = ~43 MB; simulate tight 32 MB heap
            try {
                ImageDecoderUtil.decodeBitmap(
                    context = context,
                    uri = Uri.fromFile(file),
                    maxLongEdge = null,
                    policy = DecodePolicy.STRICT_ORIGINAL,
                    availableHeapOverride = 32L * 1024L * 1024L
                )
                fail("Expected InsufficientMemoryForDecodeException under STRICT_ORIGINAL policy")
            } catch (e: InsufficientMemoryForDecodeException) {
                assertEquals(1600, e.requestedWidth)
                assertEquals(1200, e.requestedHeight)
                assertTrue("Suggested fallback edge should be valid: ${e.suggestedMaxEdge}", e.suggestedMaxEdge in 1080..3840)
            }

            // Memory estimation for 50 MP / 108 MP / 200 MP against realistic heap budgets
            val est12Mp = ImageDecoderUtil.estimateExportMemory(4000, 3000, availableHeapBytes = 512L * 1024L * 1024L)
            assertTrue("12 MP should be feasible on 512 MB heap", est12Mp.isFeasible)

            val est200Mp = ImageDecoderUtil.estimateExportMemory(16320, 12240, availableHeapBytes = 512L * 1024L * 1024L)
            assertFalse("200 MP full ARGB pair must be flagged infeasible on 512 MB heap", est200Mp.isFeasible)
            assertTrue(est200Mp.suggestedMaxEdge in 1080..3840)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `corrupt image import does not create an unusable project`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PhStudioDatabase::class.java).build()
        val source = File.createTempFile("ph-corrupt-", ".jpg", context.cacheDir)
        try {
            source.writeBytes(byteArrayOf(1, 2, 3, 4))
            val repo = ProjectRepository(context, db.photoProjectDao(), db.albumDao(), db.projectVersionDao(),
                AdjustmentJsonSerializer(), engine)
            assertTrue(runCatching { repo.importPhotos(listOf(Uri.fromFile(source))) }.isFailure)
            assertTrue(repo.allProjects.first().isEmpty())
        } finally {
            source.delete()
            db.close()
        }
    }

    @Test
    fun `SDR streaming reserves halo for guided mask and local sharpening`() {
        val layer = com.example.domain.model.MaskLayer("manual", "Gradiente", com.example.domain.model.MaskType.LINEAR_GRADIENT,
            refinement = com.example.domain.model.MaskRefinementSettings(edgeSmoothness = 80f),
            adjustments = com.example.domain.model.LocalMaskAdjustments(sharpness = 30f))
        val settings = AdjustmentSettings(masks = com.example.domain.model.MaskSettings(listOf(layer)))
        val plan = com.example.export.StreamingPngExport.Plan(Uri.parse("file:///tmp/test.jpg"), 4000, 3000, 8, 32, settings)
        assertTrue(plan.halo >= com.example.imageprocessing.MaskProcessor.dependencyRadius(settings.masks, 4000, 3000))
    }

    @Test
    fun `export rejects destinations that point to the original`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = File.createTempFile("ph-original-", ".png", context.cacheDir)
        val bitmap = createRichTestBitmap(40, 24)
        try {
            source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val originalBytes = source.readBytes()
            val uri = Uri.fromFile(source)
            val project = PhotoProject("protect-original", OriginalImageReference(
                uriString = uri.toString(), displayName = source.name, mimeType = "image/png",
                width = 40, height = 24
            ))
            val settings = ExportSettings(format = ExportFormat.JPEG)
            val exporter = ImageExporter(context, engine)
            assertTrue(exporter.exportToFile(project, AdjustmentSettings(), settings, source).isFailure)
            assertArrayEquals(originalBytes, source.readBytes())
            assertTrue(exporter.exportToCustomUri(project, AdjustmentSettings(), settings, uri).isFailure)
            assertArrayEquals(originalBytes, source.readBytes())
        } finally {
            bitmap.recycle()
            source.delete()
        }
    }

    @Test
    fun `export validates exact original and cropped dimensions across JPEG PNG WebP and WebP Lossless and cleans temp files`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val srcFile = File(context.cacheDir, "export_src_test.png")
        val srcBmp = createRichTestBitmap(200, 120)
        FileOutputStream(srcFile).use { srcBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        srcBmp.recycle()

        val project = PhotoProject(
            id = "p_export",
            original = OriginalImageReference(
                uriString = Uri.fromFile(srcFile).toString(),
                displayName = "export_src_test.png",
                mimeType = "image/png",
                width = 200,
                height = 120,
                fileSizeBytes = srcFile.length()
            ),
            adjustments = AdjustmentSettings()
        )
        val exporter = ImageExporter(context, engine)
        val tmpDir = File(context.cacheDir, "exports_tmp")
        tmpDir.listFiles()?.forEach { it.delete() }

        val outFiles = mutableListOf<File>()
        try {
            // Test all 4 formats at exact ORIGINAL resolution
            for (fmt in ExportFormat.entries) {
                val outFile = File(context.cacheDir, "out_${fmt.name}.${fmt.extension}")
                outFiles.add(outFile)
                val res = exporter.exportToFile(
                    project = project,
                    adjustments = AdjustmentSettings(light = LightAdjustments(exposure = 0.25f)),
                    settings = ExportSettings(
                        format = fmt,
                        quality = 92,
                        resolutionPreset = ResolutionPreset.ORIGINAL,
                        preserveExif = true,
                        stripGps = true
                    ),
                    outputFile = outFile
                ).getOrThrow()

                assertEquals("Format $fmt width mismatch", 200, res.width)
                assertEquals("Format $fmt height mismatch", 120, res.height)
                assertTrue("Output file missing for $fmt", outFile.exists() && outFile.length() > 0L)

                if (fmt == ExportFormat.TIFF_16BIT) {
                    val tiffBytes = outFile.readBytes()
                    assertTrue("TIFF header too short", tiffBytes.size > 64)
                    assertEquals('I'.code, tiffBytes[0].toInt() and 0xFF)
                    assertEquals('I'.code, tiffBytes[1].toInt() and 0xFF)
                    val bb = java.nio.ByteBuffer.wrap(tiffBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    assertEquals(42, bb.getShort(2).toInt() and 0xFFFF)
                    val ifdOff = bb.getInt(4)
                    val entryCount = bb.getShort(ifdOff).toInt() and 0xFFFF
                    var tiffW = -1
                    var tiffH = -1
                    var bpsOff = -1
                    for (i in 0 until entryCount) {
                        val e = ifdOff + 2 + i * 12
                        val tag = bb.getShort(e).toInt() and 0xFFFF
                        val valueOrOff = bb.getInt(e + 8)
                        when (tag) {
                            256 -> tiffW = valueOrOff
                            257 -> tiffH = valueOrOff
                            258 -> bpsOff = valueOrOff
                        }
                    }
                    assertEquals(200, tiffW)
                    assertEquals(120, tiffH)
                    assertTrue(bpsOff > 0)
                    assertEquals(16, bb.getShort(bpsOff).toInt() and 0xFFFF)
                } else {
                    val decoded = BitmapFactory.decodeFile(outFile.absolutePath)
                    assertNotNull("Decoded bitmap null for $fmt", decoded)
                    assertEquals(200, decoded.width)
                    assertEquals(120, decoded.height)
                    decoded.recycle()
                }
            }

            // Test cropped original-resolution export (50% x 50% crop -> exact 100x60)
            val croppedOut = File(context.cacheDir, "out_cropped.png")
            outFiles.add(croppedOut)
            val cropAdj = AdjustmentSettings(crop = CropSettings(left = 0.25f, top = 0.25f, right = 0.75f, bottom = 0.75f))
            val cropRes = exporter.exportToFile(
                project = project,
                adjustments = cropAdj,
                settings = ExportSettings(format = ExportFormat.PNG, resolutionPreset = ResolutionPreset.ORIGINAL),
                outputFile = croppedOut
            ).getOrThrow()
            assertEquals(100, cropRes.width)
            assertEquals(60, cropRes.height)

            // Verify zero leftover temporary files
            val leftovers = tmpDir.listFiles()?.size ?: 0
            assertEquals("Temporary export directory must be clean", 0, leftovers)
        } finally {
            srcFile.delete()
            outFiles.forEach { it.delete() }
        }
    }

    @Test
    fun `EXIF orientation is respected, camera metadata preserved, GPS stripped, and original file never altered`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val srcFile = File(context.cacheDir, "exif_gps_src.jpg")
        val outFile = File(context.cacheDir, "exif_gps_out.jpg")

        // Create a landscape 160x100 JPEG tagged with ORIENTATION_ROTATE_90 (so upright is 100x160)
        val rawBmp = createRichTestBitmap(160, 100)
        FileOutputStream(srcFile).use { rawBmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        rawBmp.recycle()

        val srcExif = ExifInterface(srcFile.absolutePath)
        srcExif.setAttribute(ExifInterface.TAG_MAKE, "Samsung")
        srcExif.setAttribute(ExifInterface.TAG_MODEL, "TestCamera")
        srcExif.setAttribute(ExifInterface.TAG_F_NUMBER, "1.7")
        srcExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
        srcExif.setLatLong(-23.5505, -46.6333)
        srcExif.saveAttributes()

        val originalSha256 = sha256(srcFile)

        try {
            val project = PhotoProject(
                id = "p_exif",
                original = OriginalImageReference(
                    uriString = Uri.fromFile(srcFile).toString(),
                    displayName = "exif_gps_src.jpg",
                    mimeType = "image/jpeg",
                    width = 100,
                    height = 160,
                    fileSizeBytes = srcFile.length()
                ),
                adjustments = AdjustmentSettings()
            )
            val exporter = ImageExporter(context, engine)
            val result = exporter.exportToFile(
                project = project,
                adjustments = AdjustmentSettings(light = LightAdjustments(contrast = 15f)),
                settings = ExportSettings(
                    format = ExportFormat.JPEG,
                    quality = 94,
                    resolutionPreset = ResolutionPreset.ORIGINAL,
                    preserveExif = true,
                    stripGps = true
                ),
                outputFile = outFile
            ).getOrThrow()

            // Upright oriented dimensions (rotated 90 degrees from 160x100 -> 100x160)
            assertEquals(100, result.width)
            assertEquals(160, result.height)
            assertTrue(result.exifPreserved)

            val outExif = ExifInterface(outFile.absolutePath)
            assertEquals("Samsung", outExif.getAttribute(ExifInterface.TAG_MAKE))
            assertEquals("TestCamera", outExif.getAttribute(ExifInterface.TAG_MODEL))
            assertEquals("1.7", outExif.getAttribute(ExifInterface.TAG_F_NUMBER))
            assertEquals(
                ExifInterface.ORIENTATION_NORMAL,
                outExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, -1)
            )
            assertNull("GPS latitude must be stripped", outExif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
            assertNull("GPS longitude must be stripped", outExif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE))

            // Original photograph bytes must remain 100% untouched
            assertEquals("Original source file must never be mutated", originalSha256, sha256(srcFile))
        } finally {
            srcFile.delete()
            outFile.delete()
        }
    }

    @Test
    fun `corrupted image file fails gracefully without crashing`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val corruptFile = File(context.cacheDir, "corrupt_image.jpg")
        corruptFile.writeBytes(byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x00, 0x7F))
        val outFile = File(context.cacheDir, "corrupt_out.jpg")
        try {
            val decoded = ImageDecoderUtil.decodeBitmap(context, Uri.fromFile(corruptFile), 1080)
            assertNull("Corrupted image should decode to null cleanly", decoded)

            val project = PhotoProject(
                id = "p_corrupt",
                original = OriginalImageReference(
                    uriString = Uri.fromFile(corruptFile).toString(),
                    displayName = "corrupt_image.jpg",
                    mimeType = "image/jpeg",
                    width = 100,
                    height = 100,
                    fileSizeBytes = 6L
                ),
                adjustments = AdjustmentSettings()
            )
            val res = ImageExporter(context, engine).exportToFile(
                project = project,
                adjustments = AdjustmentSettings(),
                settings = ExportSettings(),
                outputFile = outFile
            )
            assertTrue("Exporting corrupted file must return graceful Result.failure", res.isFailure)
        } finally {
            corruptFile.delete()
            outFile.delete()
        }
    }

    @Test
    fun `Room MIGRATION_1_2 preserves existing v1 projects and persists multi-step editing history`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "ph_studio_migration_test_${System.currentTimeMillis()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // 1. Create a genuine v1 SQLite database containing an existing user project
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `photo_projects` (
                                `id` TEXT NOT NULL,
                                `originalUri` TEXT NOT NULL,
                                `displayName` TEXT NOT NULL,
                                `mimeType` TEXT NOT NULL,
                                `width` INTEGER NOT NULL,
                                `height` INTEGER NOT NULL,
                                `fileSizeBytes` INTEGER NOT NULL,
                                `adjustmentsJson` TEXT NOT NULL,
                                `isFavorite` INTEGER NOT NULL,
                                `createdAt` INTEGER NOT NULL,
                                `modifiedAt` INTEGER NOT NULL,
                                `thumbnailPath` TEXT,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO photo_projects (
                                id, originalUri, displayName, mimeType, width, height, fileSizeBytes,
                                adjustmentsJson, isFavorite, createdAt, modifiedAt, thumbnailPath
                            ) VALUES (
                                'legacy_proj_1', 'file:///tmp/legacy.jpg', 'legacy.jpg', 'image/jpeg',
                                4000, 3000, 999999, '{}', 1, 1000, 2000, NULL
                            )
                            """.trimIndent()
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val rawDb = helper.writableDatabase
        // 2. Apply MIGRATION_1_2 directly and verify existing row survives with new columns
        PhStudioDatabase.MIGRATION_1_2.migrate(rawDb)
        rawDb.query("SELECT id, displayName, isFavorite, historyJson, historyIndex FROM photo_projects WHERE id = 'legacy_proj_1'").use { cursor ->
            assertTrue("Legacy v1 row must survive migration", cursor.moveToFirst())
            assertEquals("legacy_proj_1", cursor.getString(0))
            assertEquals("legacy.jpg", cursor.getString(1))
            assertEquals(1, cursor.getInt(2))
            assertEquals("", cursor.getString(3))
            assertEquals(-1, cursor.getInt(4))
        }
        helper.close()
        dbFile.delete()

        // 3. Verify ProjectRepository persists and restores multi-step Undo/Redo history across restarts
        val serializer = AdjustmentJsonSerializer()
        val roomDb = Room.inMemoryDatabaseBuilder(context, PhStudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = ProjectRepository(
                context = context,
                projectDao = roomDb.photoProjectDao(),
                albumDao = roomDb.albumDao(),
                versionDao = roomDb.projectVersionDao(),
                serializer = serializer,
                engine = engine
            )
            val adj0 = AdjustmentSettings()
            val adj1 = adj0.copy(light = LightAdjustments(exposure = 0.5f))
            val adj2 = adj1.copy(light = adj1.light.copy(contrast = 25f))
            val adj3 = adj2.copy(color = ColorAdjustments(temperature = 18f))

            roomDb.photoProjectDao().upsertProject(
                PhotoProjectEntity(
                    id = "hist_proj",
                    originalUri = "file:///tmp/hist.jpg",
                    displayName = "hist.jpg",
                    mimeType = "image/jpeg",
                    width = 1000,
                    height = 800,
                    fileSizeBytes = 50000L,
                    adjustmentsJson = serializer.serializeAdjustments(adj0),
                    isFavorite = false,
                    createdAt = 100L,
                    modifiedAt = 100L,
                    thumbnailPath = null
                )
            )

            val history = EditHistory(
                entries = listOf(
                    EditHistoryEntry("Estado inicial", 100L, adj0),
                    EditHistoryEntry("Exposição", 200L, adj1),
                    EditHistoryEntry("Contraste", 300L, adj2),
                    EditHistoryEntry("Temperatura", 400L, adj3)
                ),
                currentIndex = 2
            )
            repo.saveProjectStateImmediate("hist_proj", adj2, history)

            val reloaded = repo.getProject("hist_proj")!!
            assertEquals(4, reloaded.editHistory.entries.size)
            assertEquals(2, reloaded.editHistory.currentIndex)
            assertTrue(reloaded.editHistory.canUndo)
            assertTrue(reloaded.editHistory.canRedo)
            assertEquals(0.5f, reloaded.adjustments.light.exposure, 0.001f)
            assertEquals(25f, reloaded.adjustments.light.contrast, 0.001f)
            assertEquals("Temperatura", reloaded.editHistory.entries[3].label)
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun `all 5 local mask types and mask inversion selectively target intended pixels`() {
        val w = 64
        val h = 64
        val uniform = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(110, 110, 110))
        }
        val boost = LocalMaskAdjustments(exposure = 1.2f)

        // 1. Linear gradient (top bright, bottom untouched)
        val lin = engine.processBitmapSync(
            uniform,
            AdjustmentSettings(
                masks = MaskSettings(
                    listOf(
                        MaskLayer(
                            id = "lin", name = "L", type = MaskType.LINEAR_GRADIENT,
                            startX = 0.5f, startY = 0.1f, endX = 0.5f, endY = 0.9f,
                            adjustments = boost
                        )
                    )
                )
            ),
            applyCropAndGeometry = false
        )
        assertTrue(Color.red(lin.getPixel(32, 4)) > Color.red(lin.getPixel(32, 60)) + 30)

        // Inverted linear gradient flips affected side
        val linInv = engine.processBitmapSync(
            uniform,
            AdjustmentSettings(
                masks = MaskSettings(
                    listOf(
                        MaskLayer(
                            id = "lin_i", name = "LI", type = MaskType.LINEAR_GRADIENT,
                            startX = 0.5f, startY = 0.1f, endX = 0.5f, endY = 0.9f,
                            inverted = true,
                            adjustments = boost
                        )
                    )
                )
            ),
            applyCropAndGeometry = false
        )
        assertTrue(Color.red(linInv.getPixel(32, 60)) > Color.red(linInv.getPixel(32, 4)) + 30)

        // 2. Radial gradient (center boosted, corner untouched)
        val rad = engine.processBitmapSync(
            uniform,
            AdjustmentSettings(
                masks = MaskSettings(
                    listOf(
                        MaskLayer(
                            id = "rad", name = "R", type = MaskType.RADIAL_GRADIENT,
                            centerX = 0.5f, centerY = 0.5f, radiusX = 0.25f, radiusY = 0.25f,
                            adjustments = boost
                        )
                    )
                )
            ),
            applyCropAndGeometry = false
        )
        assertTrue(Color.red(rad.getPixel(32, 32)) > Color.red(rad.getPixel(2, 2)) + 30)

        // 3. Brush stroke mask (painted center boosted, far corner untouched)
        val brush = engine.processBitmapSync(
            uniform,
            AdjustmentSettings(
                masks = MaskSettings(
                    listOf(
                        MaskLayer(
                            id = "br", name = "B", type = MaskType.BRUSH,
                            brushPoints = listOf(BrushPoint(0.5f, 0.5f, radius = 0.18f, feather = 0.3f)),
                            adjustments = boost
                        )
                    )
                )
            ),
            applyCropAndGeometry = false
        )
        assertTrue(Color.red(brush.getPixel(32, 32)) > Color.red(brush.getPixel(2, 2)) + 30)

        // 4. Luminance range mask (left dark 45, right bright 200)
        val splitLum = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = if (x < 32) 45 else 200
                splitLum.setPixel(x, y, Color.rgb(v, v, v))
            }
        }
        val lumOut = engine.processBitmapSync(
            splitLum,
            AdjustmentSettings(
                masks = MaskSettings(
                    listOf(
                        MaskLayer(
                            id = "lum", name = "Lum", type = MaskType.LUMINANCE_RANGE,
                            lumMin = 0.0f, lumMax = 0.35f, feather = 0.1f,
                            adjustments = boost
                        )
                    )
                )
            ),
            applyCropAndGeometry = false
        )
        // 45/255 lifted by +1.2 EV in linear light -> ~70 sRGB
        assertTrue("Dark left half should brighten significantly (got ${Color.red(lumOut.getPixel(8, 32))})", Color.red(lumOut.getPixel(8, 32)) >= 66)
        assertTrue("Bright right half should stay near 200", abs(Color.red(lumOut.getPixel(56, 32)) - 200) < 5)

        // 5. Color range mask (left red, right blue -> target red hue 0°)
        val splitColor = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                splitColor.setPixel(x, y, if (x < 32) Color.rgb(180, 45, 45) else Color.rgb(45, 65, 190))
            }
        }
        val colOut = engine.processBitmapSync(
            splitColor,
            AdjustmentSettings(
                masks = MaskSettings(
                    listOf(
                        MaskLayer(
                            id = "col", name = "Col", type = MaskType.COLOR_RANGE,
                            targetHueDeg = 0f, hueToleranceDeg = 30f,
                            adjustments = LocalMaskAdjustments(saturation = -90f)
                        )
                    )
                )
            ),
            applyCropAndGeometry = false
        )
        val redArea = colOut.getPixel(8, 32)
        val blueArea = colOut.getPixel(56, 32)
        assertTrue("Targeted red region should be desaturated", (Color.red(redArea) - Color.green(redArea)) < 35)
        assertTrue("Untargeted blue region should stay saturated", (Color.blue(blueArea) - Color.red(blueArea)) > 130)

        listOf(uniform, lin, linInv, rad, brush, splitLum, lumOut, splitColor, colOut).forEach { it.recycle() }
    }

    @Test
    fun `invalid JSON preset imports and unsupported schema versions fail safely`() {
        val serializer = AdjustmentJsonSerializer()

        assertTrue(serializer.importPresetBundle("not valid json {{{").isFailure)
        assertTrue(serializer.importPresetBundle("""{"version": 99, "presets": []}""").isFailure)
        assertTrue(serializer.importPresetBundle("""{"version": 1, "presets": []}""").isFailure)
        assertTrue(
            serializer.importPresetBundle(
                """{"version": 1, "presets": [{"id": "x", "name": "   ", "category": "CUSTOM"}]}"""
            ).isFailure
        )
    }
}
