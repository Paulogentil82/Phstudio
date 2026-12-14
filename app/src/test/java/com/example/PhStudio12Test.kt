package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.database.PhStudioDatabase
import com.example.data.repository.LutRepository
import com.example.data.repository.PresetRepository
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ColorProfile
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportSettings
import com.example.domain.model.LutCategory
import com.example.domain.model.LutInterpolationMode
import com.example.domain.model.LutSettings
import com.example.domain.model.LutType
import com.example.domain.model.OriginalImageReference
import com.example.domain.model.PhotoProject
import com.example.domain.model.PresetSourceType
import com.example.domain.model.ResolutionPreset
import com.example.domain.model.SyncCategory
import com.example.export.ImageExporter
import com.example.imageprocessing.ImageProcessingEngine
import com.example.imageprocessing.RuntimeShaderPreview
import com.example.lut.BuiltInLutsLibrary
import com.example.lut.ColorSpaceConverter
import com.example.lut.CubeLutParseException
import com.example.lut.CubeLutParser
import com.example.lut.LutProcessingEngine
import com.example.presets.PackageValidationException
import com.example.presets.PresetPackageManager
import com.example.xmp.XmpParseException
import com.example.xmp.XmpPresetParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhStudio12Test {

    private fun createTestBitmap(width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val fy = y.toFloat() / (height - 1).coerceAtLeast(1)
            for (x in 0 until width) {
                val fx = x.toFloat() / (width - 1).coerceAtLeast(1)
                val r = (fx * 220f + 20f).toInt().coerceIn(0, 255)
                val g = (fy * 210f + 20f).toInt().coerceIn(0, 255)
                val b = ((1f - fx * 0.5f) * 200f + 25f).toInt().coerceIn(0, 255)
                pixels[y * width + x] = Color.rgb(r, g, b)
            }
        }
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    private fun buildCube3DText(
        size: Int,
        title: String = "Test 3D",
        domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
        domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
        transform: (Float, Float, Float) -> Triple<Float, Float, Float> = { r, g, b -> Triple(r, g, b) }
    ): String {
        val sb = StringBuilder()
        sb.appendLine("# PH Studio test LUT")
        sb.appendLine("TITLE \"$title\"")
        sb.appendLine("DOMAIN_MIN ${domainMin[0]} ${domainMin[1]} ${domainMin[2]}")
        sb.appendLine("DOMAIN_MAX ${domainMax[0]} ${domainMax[1]} ${domainMax[2]}")
        sb.appendLine("LUT_3D_SIZE $size")
        val maxIdx = (size - 1).toFloat()
        for (b in 0 until size) {
            val bf = b / maxIdx
            for (g in 0 until size) {
                val gf = g / maxIdx
                for (r in 0 until size) {
                    val rf = r / maxIdx
                    val (or, og, ob) = transform(rf, gf, bf)
                    sb.appendLine("%.6f %.6f %.6f".format(java.util.Locale.US, or, og, ob))
                }
            }
        }
        return sb.toString()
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

    @Test
    fun `valid 1D, 3D (16 17 33), and combined 1D+3D cube LUTs parse accurately`() {
        // 1D LUT
        val cube1d = """
            # 1D invert test
            TITLE "Invert 1D"
            LUT_1D_SIZE 4
            1.0 1.0 1.0
            0.666667 0.666667 0.666667
            0.333333 0.333333 0.333333
            0.0 0.0 0.0
        """.trimIndent()
        val parsed1D = CubeLutParser.parse(cube1d).getOrThrow()
        assertEquals(LutType.LUT_1D, parsed1D.type)
        assertEquals(4, parsed1D.size1D)
        assertEquals(0, parsed1D.size3D)
        assertEquals("Invert 1D", parsed1D.title)

        // 3D LUTs across 16³, 17³, 33³
        for (dim in listOf(16, 17, 33)) {
            val text = buildCube3DText(dim, title = "Cube $dim")
            val parsed = CubeLutParser.parse(text).getOrThrow()
            assertEquals(LutType.LUT_3D, parsed.type)
            assertEquals(dim, parsed.size3D)
            assertEquals(dim * dim * dim * 3, parsed.table3D!!.size)
        }

        // Combined 1D + 3D LUT
        val combinedText = buildString {
            appendLine("TITLE \"Combined 1D 3D\"")
            appendLine("LUT_1D_SIZE 2")
            appendLine("LUT_3D_SIZE 2")
            // 2 entries for 1D (identity)
            appendLine("0.0 0.0 0.0")
            appendLine("1.0 1.0 1.0")
            // 8 entries for 3D (identity)
            for (b in 0..1) for (g in 0..1) for (r in 0..1) {
                appendLine("$r.0 $g.0 $b.0")
            }
        }
        val combined = CubeLutParser.parse(combinedText).getOrThrow()
        assertEquals(LutType.COMBINED_1D_3D, combined.type)
        assertEquals(2, combined.size1D)
        assertEquals(2, combined.size3D)
    }

    @Test
    fun `invalid cube LUT files are rejected with clear pt-BR errors and Log LUTs trigger explicit warning`() {
        val invalidCases = listOf(
            "" to "empty",
            "TITLE \"Bad\"\nLUT_3D_SIZE 2\n0.0 0.0 0.0\n" to "missing rows",
            "TITLE \"Bad\"\nLUT_3D_SIZE 2\nUNKNOWN_DIRECTIVE 123\n" to "unknown directive",
            "TITLE \"Bad\"\nLUT_3D_SIZE 99\n0.0 0.0 0.0\n" to "dimension > 65",
            "TITLE \"Bad\"\nDOMAIN_MIN 1.0 1.0 1.0\nDOMAIN_MAX 0.5 0.5 0.5\nLUT_1D_SIZE 2\n0 0 0\n1 1 1\n" to "invalid domain",
            "TITLE \"Bad\"\nLUT_1D_SIZE 2\nNaN 0.0 0.0\n1.0 1.0 1.0\n" to "NaN sample"
        )
        for ((payload, label) in invalidCases) {
            val res = CubeLutParser.parse(payload)
            assertTrue("Expected failure for case: $label", res.isFailure)
            assertTrue("Expected CubeLutParseException for case: $label", res.exceptionOrNull() is CubeLutParseException)
            assertTrue("Error message must be non-empty for $label", !res.exceptionOrNull()?.message.isNullOrBlank())
        }

        // Log curve detection
        val slogCube = buildCube3DText(size = 4, title = "Sony S-Log3 to Rec709")
        val parsedLog = CubeLutParser.parse(slogCube).getOrThrow()
        assertEquals(ColorProfile.LOG_UNSUPPORTED, parsedLog.inferredProfile)
        assertTrue("Log LUT must emit explicit user warning", parsedLog.warnings.isNotEmpty())
    }

    @Test
    fun `identity 3D LUT preserves colors exactly under both Trilinear and Tetrahedral interpolation`() {
        val identityLut = CubeLutParser.parse(buildCube3DText(size = 17, title = "Identity")).getOrThrow()
        val lutEngine = LutProcessingEngine()
        val samples = listOf(
            floatArrayOf(0f, 0f, 0f),
            floatArrayOf(1f, 1f, 1f),
            floatArrayOf(0.5f, 0.5f, 0.5f),
            floatArrayOf(0.23f, 0.67f, 0.89f),
            floatArrayOf(0.81f, 0.14f, 0.42f),
            floatArrayOf(0.37f, 0.72f, 0.19f)
        )

        for (mode in LutInterpolationMode.entries) {
            val settings = LutSettings(lutId = "id", intensity = 100f, interpolation = mode)
            for (s in samples) {
                val rgb = s.copyOf()
                lutEngine.applySinglePixel(rgb, identityLut, settings)
                assertEquals("Mode $mode R mismatch", s[0], rgb[0], 1e-4f)
                assertEquals("Mode $mode G mismatch", s[1], rgb[1], 1e-4f)
                assertEquals("Mode $mode B mismatch", s[2], rgb[2], 1e-4f)
            }
        }
    }

    @Test
    fun `trilinear and tetrahedral interpolation accurately reproduce known color transform and intensity blending`() {
        // Known affine transform: outR = 0.2 + 0.6*r, outG = 0.1 + 0.7*g + 0.1*r, outB = 0.05 + 0.8*b
        val affineLut = CubeLutParser.parse(
            buildCube3DText(size = 9, title = "Affine Test") { r, g, b ->
                Triple(
                    (0.2f + 0.6f * r).coerceIn(0f, 1f),
                    (0.1f + 0.7f * g + 0.1f * r).coerceIn(0f, 1f),
                    (0.05f + 0.8f * b).coerceIn(0f, 1f)
                )
            }
        ).getOrThrow()
        val lutEngine = LutProcessingEngine()
        val inR = 0.35f
        val inG = 0.62f
        val inB = 0.48f
        val expectedR = 0.2f + 0.6f * inR
        val expectedG = 0.1f + 0.7f * inG + 0.1f * inR
        val expectedB = 0.05f + 0.8f * inB

        // Both interpolation modes must reproduce exact affine transform at non-grid points
        for (mode in LutInterpolationMode.entries) {
            val full = floatArrayOf(inR, inG, inB)
            lutEngine.applySinglePixel(full, affineLut, LutSettings(lutId = "aff", intensity = 100f, interpolation = mode))
            assertEquals(expectedR, full[0], 1e-3f)
            assertEquals(expectedG, full[1], 1e-3f)
            assertEquals(expectedB, full[2], 1e-3f)
        }

        // Intensity 0% = guaranteed no-op
        val atZero = floatArrayOf(inR, inG, inB)
        lutEngine.applySinglePixel(atZero, affineLut, LutSettings(lutId = "aff", intensity = 0f))
        assertEquals(inR, atZero[0], 1e-6f)
        assertEquals(inG, atZero[1], 1e-6f)
        assertEquals(inB, atZero[2], 1e-6f)

        // Intensity 50% = exact linear midpoint between original and 100%
        val atHalf = floatArrayOf(inR, inG, inB)
        lutEngine.applySinglePixel(atHalf, affineLut, LutSettings(lutId = "aff", intensity = 50f))
        assertEquals((inR + expectedR) * 0.5f, atHalf[0], 1e-3f)
        assertEquals((inG + expectedG) * 0.5f, atHalf[1], 1e-3f)
        assertEquals((inB + expectedB) * 0.5f, atHalf[2], 1e-3f)
    }

    @Test
    fun `input domain normalization and clamping handle non-standard DOMAIN_MIN and DOMAIN_MAX`() {
        // LUT domain [0.2, 0.8] mapped to identity [0, 1]
        val lut = CubeLutParser.parse(
            buildCube3DText(
                size = 5,
                title = "Domain Test",
                domainMin = floatArrayOf(0.2f, 0.2f, 0.2f),
                domainMax = floatArrayOf(0.8f, 0.8f, 0.8f)
            )
        ).getOrThrow()
        val lutEngine = LutProcessingEngine()
        val settings = LutSettings(lutId = "dom", intensity = 100f)

        // Midpoint 0.5 in [0.2, 0.8] normalizes to 0.5 -> output 0.5
        val mid = floatArrayOf(0.5f, 0.5f, 0.5f)
        lutEngine.applySinglePixel(mid, lut, settings)
        assertEquals(0.5f, mid[0], 1e-3f)

        // Input below domainMin (0.1 < 0.2) clamps safely to 0.0
        val low = floatArrayOf(0.1f, 0.1f, 0.1f)
        lutEngine.applySinglePixel(low, lut, settings)
        assertEquals(0.0f, low[0], 1e-3f)

        // Input above domainMax (0.95 > 0.8) clamps safely to 1.0
        val high = floatArrayOf(0.95f, 0.95f, 0.95f)
        lutEngine.applySinglePixel(high, lut, settings)
        assertEquals(1.0f, high[0], 1e-3f)
    }

    @Test
    fun `color space conversions round-trip accurately across all supported ColorProfiles`() {
        val supportedProfiles = listOf(
            ColorProfile.SRGB,
            ColorProfile.REC_709,
            ColorProfile.LINEAR_RGB,
            ColorProfile.DISPLAY_P3,
            ColorProfile.ADOBE_RGB
        )
        val testColor = floatArrayOf(0.45f, 0.62f, 0.28f)
        for (profile in supportedProfiles) {
            assertTrue(profile.isSupportedForProcessing)
            val rgb = testColor.copyOf()
            ColorSpaceConverter.srgbToProfile(rgb, profile)
            ColorSpaceConverter.profileToSrgb(rgb, profile)
            assertEquals("Round-trip R failed for $profile", testColor[0], rgb[0], 2e-3f)
            assertEquals("Round-trip G failed for $profile", testColor[1], rgb[1], 2e-3f)
            assertEquals("Round-trip B failed for $profile", testColor[2], rgb[2], 2e-3f)
        }
        assertFalse(ColorProfile.LOG_UNSUPPORTED.isSupportedForProcessing)
        assertFalse(ColorProfile.FUTURE_RAW.isSupportedForProcessing)
        assertFalse(ColorProfile.FUTURE_HDR.isSupportedForProcessing)
    }

    @Test
    fun `all 20 built-in LUTs generate cleanly, modify pixels visibly, respect 0 percent no-op, and disable GPU fast-path`() {
        assertEquals(20, BuiltInLutsLibrary.allDescriptors.size)
        val engine = ImageProcessingEngine()
        val src = createTestBitmap(24, 24)

        for (desc in BuiltInLutsLibrary.allDescriptors) {
            val activeSettings = AdjustmentSettings(
                lut = LutSettings(lutId = desc.id, intensity = 100f)
            )
            // Must route to deterministic CPU LUT pipeline (no double application or skipped LUT)
            assertFalse("Active LUT ${desc.id} must disable GPU-only fast path", RuntimeShaderPreview.supportsFullSettingsOnGpu(activeSettings))

            val zeroOut = engine.processBitmapSync(
                src,
                AdjustmentSettings(lut = LutSettings(lutId = desc.id, intensity = 0f)),
                applyCropAndGeometry = false
            )
            assertEquals("LUT ${desc.id} at 0% must equal original", src.getPixel(12, 12), zeroOut.getPixel(12, 12))

            val fullOut = engine.processBitmapSync(src, activeSettings, applyCropAndGeometry = false)
            var diffs = 0
            for (y in 0 until 24 step 2) {
                for (x in 0 until 24 step 2) {
                    if (src.getPixel(x, y) != fullOut.getPixel(x, y)) diffs++
                }
            }
            assertTrue("Built-in LUT ${desc.id} must visibly transform test image", diffs > 0)
            zeroOut.recycle()
            fullOut.recycle()
        }
        src.recycle()
    }

    @Test
    fun `LUT tiled processing matches single-pass seamlessly and export with LUT preserves original photo`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val src = createTestBitmap(96, 96)
        val settings = AdjustmentSettings(
            lut = LutSettings(
                lutId = BuiltInLutsLibrary.allDescriptors.first().id,
                intensity = 85f,
                interpolation = LutInterpolationMode.TETRAHEDRAL
            )
        )

        val singleEngine = ImageProcessingEngine(tileSize = 1024, tilePixelThreshold = Long.MAX_VALUE)
        val tiledEngine = ImageProcessingEngine(tileSize = 32, tilePixelThreshold = 100L)
        val singleOut = singleEngine.processBitmap(src, settings, applyCropAndGeometry = false)
        val tiledOut = tiledEngine.processBitmap(src, settings, applyCropAndGeometry = false)

        var maxDiff = 0
        for (y in 0 until 96) {
            for (x in 0 until 96) {
                val p1 = singleOut.getPixel(x, y)
                val p2 = tiledOut.getPixel(x, y)
                maxDiff = maxOf(
                    maxDiff,
                    abs(Color.red(p1) - Color.red(p2)),
                    abs(Color.green(p1) - Color.green(p2)),
                    abs(Color.blue(p1) - Color.blue(p2))
                )
            }
        }
        assertTrue("Tiled LUT rendering must be seamless (maxDiff=$maxDiff)", maxDiff <= 1)

        // Export with LUT and verify original file SHA-256 is untouched
        val srcFile = File(context.cacheDir, "lut_export_src.png")
        val outFile = File(context.cacheDir, "lut_export_out.png")
        try {
            FileOutputStream(srcFile).use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val origHash = sha256(srcFile)
            val project = PhotoProject(
                id = "p_lut",
                original = OriginalImageReference(
                    uriString = Uri.fromFile(srcFile).toString(),
                    displayName = "lut_export_src.png",
                    mimeType = "image/png",
                    width = 96,
                    height = 96,
                    fileSizeBytes = srcFile.length()
                )
            )
            val exportRes = ImageExporter(context, singleEngine).exportToFile(
                project = project,
                adjustments = settings,
                settings = ExportSettings(format = ExportFormat.PNG, resolutionPreset = ResolutionPreset.ORIGINAL),
                outputFile = outFile
            ).getOrThrow()

            assertEquals(96, exportRes.width)
            assertEquals(96, exportRes.height)
            assertEquals("Original file must remain untouched after LUT export", origHash, sha256(srcFile))
        } finally {
            srcFile.delete()
            outFile.delete()
            src.recycle()
            singleOut.recycle()
            tiledOut.recycle()
        }
    }

    @Test
    fun `XMP parser maps supported parameters, reports unsupported ones transparently, and blocks XXE`() {
        val sampleXmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about=""
                  xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
                  crs:Exposure2012="+0.75"
                  crs:Contrast2012="+22"
                  crs:Highlights2012="-40"
                  crs:Shadows2012="+35"
                  crs:Whites2012="+12"
                  crs:Blacks2012="-18"
                  crs:Temperature="6900"
                  crs:Tint="+15"
                  crs:Vibrance="+18"
                  crs:Saturation="-6"
                  crs:Clarity2012="+20"
                  crs:Texture="+15"
                  crs:Dehaze="+10"
                  crs:HueAdjustmentOrange="-8"
                  crs:SaturationAdjustmentBlue="-25"
                  crs:LuminanceAdjustmentGreen="+14"
                  crs:ColorGradeShadowHue="215"
                  crs:ColorGradeShadowSat="28"
                  crs:ColorGradeHighlightHue="42"
                  crs:ColorGradeHighlightSat="18"
                  crs:Sharpness="45"
                  crs:LuminanceSmoothing="18"
                  crs:GrainAmount="25"
                  crs:PostCropVignetteAmount="-30"
                  crs:CameraProfile="Camera Vivid v2"
                  crs:RedHue="+12">
                  <crs:Name><rdf:Alt><rdf:li xml:lang="x-default">Cinema Sunset XMP</rdf:li></rdf:Alt></crs:Name>
                  <crs:ToneCurvePV2012>
                    <rdf:Seq>
                      <rdf:li>0, 12</rdf:li>
                      <rdf:li>128, 136</rdf:li>
                      <rdf:li>255, 245</rdf:li>
                    </rdf:Seq>
                  </crs:ToneCurvePV2012>
                  <crs:Look>
                    <rdf:Description crs:Name="Adobe Color Look"/>
                  </crs:Look>
                  <crs:MaskGroupBasedCorrections/>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val report = XmpPresetParser.parse(sampleXmp)
        assertEquals("Cinema Sunset XMP", report.presetName)
        assertEquals(PresetSourceType.XMP_IMPORTED, report.convertedPreset.sourceType)

        // Verify mapped values
        val adj = report.convertedAdjustments
        assertEquals(0.75f, adj.light.exposure, 0.01f)
        assertEquals(22f, adj.light.contrast, 0.01f)
        assertEquals(-40f, adj.light.highlights, 0.01f)
        assertEquals(35f, adj.light.shadows, 0.01f)
        assertEquals(12f, adj.light.whites, 0.01f)
        assertEquals(-18f, adj.light.blacks, 0.01f)
        assertTrue("Kelvin 6900K must map to warm positive temp", adj.color.temperature > 25f)
        assertEquals(10f, adj.color.tint, 0.1f)
        assertEquals(18f, adj.color.vibrance, 0.01f)
        assertEquals(-6f, adj.color.saturation, 0.01f)
        assertEquals(-8f, adj.hsl.orange.hue, 0.01f)
        assertEquals(-25f, adj.hsl.blue.saturation, 0.01f)
        assertEquals(14f, adj.hsl.green.luminance, 0.01f)
        assertEquals(215f, adj.colorGrading.shadows.hue, 0.01f)
        assertEquals(28f, adj.colorGrading.shadows.saturation, 0.01f)
        assertEquals(3, adj.curves.master.points.size)
        assertEquals(45f, adj.detail.sharpening, 0.01f)
        assertEquals(25f, adj.effects.grainAmount, 0.01f)
        assertEquals(-30f, adj.effects.vignetteAmount, 0.01f)

        // Verify unsupported items & missing dependencies are explicitly reported (never silently ignored)
        val unsupportedKeys = report.unsupportedParameters.map { it.xmpKey }.toSet()
        assertTrue("CameraProfile must be flagged unsupported", "CameraProfile" in unsupportedKeys)
        assertTrue("Calibration RedHue must be flagged unsupported", "RedHue" in unsupportedKeys)
        assertTrue("Look must be flagged unsupported", "Look" in unsupportedKeys)
        assertTrue("MaskGroupBasedCorrections must be flagged unsupported", "MaskGroupBasedCorrections" in unsupportedKeys)
        assertTrue("Missing dependencies must list Look and CameraProfile", report.missingDependencies.size >= 2)
        assertTrue("Compatibility percent must be < 100 when unsupported items exist", report.compatibilityPercent in 40..95)

        // Security: XXE / DOCTYPE payload must be strictly rejected
        val xxePayload = """
            <?xml version="1.0"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description>&xxe;</rdf:Description></rdf:RDF></x:xmpmeta>
        """.trimIndent()
        try {
            XmpPresetParser.parse(xxePayload)
            fail("Expected XmpParseException for XXE DOCTYPE payload")
        } catch (e: XmpParseException) {
            assertTrue(e.message!!.contains("DTD", ignoreCase = true) || e.message!!.contains("segurança", ignoreCase = true))
        }
    }

    @Test
    fun `portable package round-trip preserves presets and embedded LUTs, detects duplicates, and rejects zip-slip or tampering`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PhStudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val serializer = AdjustmentJsonSerializer()
        val lutEngine = LutProcessingEngine()
        val presetRepo = PresetRepository(db.presetDao(), serializer, db.importHistoryDao())
        val lutRepo = LutRepository(context, db.lutDao(), db.importHistoryDao(), lutEngine)
        val pkgManager = PresetPackageManager(context, serializer, presetRepo, lutRepo)

        try {
            // 1. Import a custom .cube LUT and verify duplicate detection
            val cubeBytes = buildCube3DText(size = 5, title = "Meu LUT Cinema") { r, g, b ->
                Triple((r * 1.05f).coerceIn(0f, 1f), g, (b * 0.92f).coerceIn(0f, 1f))
            }.toByteArray(Charsets.UTF_8)

            val firstImport = lutRepo.importCubeLut(
                ByteArrayInputStream(cubeBytes),
                displayName = "Meu_LUT.cube",
                category = LutCategory.CINEMATIC
            ).getOrThrow()
            assertFalse(firstImport.wasDuplicate)

            val dupImport = lutRepo.importCubeLut(
                ByteArrayInputStream(cubeBytes),
                displayName = "Meu_LUT_Copy.cube"
            ).getOrThrow()
            assertTrue("Identical LUT SHA-256 must be detected as duplicate", dupImport.wasDuplicate)

            // 2. Create a custom preset referencing that custom LUT
            val customPreset = presetRepo.createCustomPreset(
                name = "Look Cinema Completo",
                description = "Inclui LUT personalizado",
                customCategoryName = "Projetos",
                adjustments = AdjustmentSettings(
                    lut = LutSettings(lutId = firstImport.descriptor.id, intensity = 80f)
                ),
                includedCategories = setOf(SyncCategory.LIGHT, SyncCategory.LUT)
            )

            // 3. Export portable .zip package
            val zipOut = ByteArrayOutputStream()
            val manifest = pkgManager.exportPackageToStream(
                presets = listOf(customPreset),
                luts = listOf(firstImport.descriptor),
                outputStream = zipOut
            ).getOrThrow()
            assertEquals(1, manifest.presetsCount)
            assertEquals(1, manifest.lutsCount)
            val zipBytes = zipOut.toByteArray()

            // 4. Restore into a fresh Room DB and verify both preset and LUT return intact
            val db2 = Room.inMemoryDatabaseBuilder(context, PhStudioDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            try {
                val presetRepo2 = PresetRepository(db2.presetDao(), serializer, db2.importHistoryDao())
                val lutRepo2 = LutRepository(context, db2.lutDao(), db2.importHistoryDao(), LutProcessingEngine())
                val pkgManager2 = PresetPackageManager(context, serializer, presetRepo2, lutRepo2)

                val importRes = pkgManager2.importPackageFromStream(ByteArrayInputStream(zipBytes)).getOrThrow()
                assertEquals(1, importRes.presetsImported)
                assertEquals(1, importRes.lutsImported)

                val restoredPresets = presetRepo2.getAllCustomPresetsOnce()
                assertEquals(1, restoredPresets.size)
                assertEquals("Look Cinema Completo", restoredPresets.first().name)
                assertEquals(firstImport.descriptor.id, restoredPresets.first().adjustments.lut.lutId)

                // Second restore of same package detects duplicates cleanly
                val secondRes = pkgManager2.importPackageFromStream(ByteArrayInputStream(zipBytes)).getOrThrow()
                assertEquals(0, secondRes.presetsImported)
                assertEquals(1, secondRes.presetsDuplicated)
                assertEquals(0, secondRes.lutsImported)
                assertEquals(1, secondRes.lutsDuplicated)

                // 5. Security: zip-slip traversal package must be rejected
                val evilZip = ByteArrayOutputStream()
                ZipOutputStream(evilZip).use { zos ->
                    zos.putNextEntry(ZipEntry("../evil.txt"))
                    zos.write("attack".toByteArray())
                    zos.closeEntry()
                }
                val slipResult = pkgManager2.importPackageFromStream(ByteArrayInputStream(evilZip.toByteArray()))
                assertTrue("Zip-slip traversal must fail validation", slipResult.isFailure)
                assertTrue(slipResult.exceptionOrNull() is PackageValidationException)

                // 6. Security: tampered SHA-256 checksum must be rejected
                val tamperedZip = ByteArrayOutputStream()
                ZipOutputStream(tamperedZip).use { zos ->
                    zos.putNextEntry(ZipEntry("manifest.json"))
                    zos.write(
                        """{"format":"ph_studio_portable_package","packageVersion":1,"presetsCount":1,"lutsCount":0,"presetsFileSha256":"0000deadbeef","embeddedLuts":[]}"""
                            .toByteArray()
                    )
                    zos.closeEntry()
                    zos.putNextEntry(ZipEntry("presets.json"))
                    zos.write(serializer.exportPresetBundle(listOf(customPreset)).toByteArray())
                    zos.closeEntry()
                }
                val tamperResult = pkgManager2.importPackageFromStream(ByteArrayInputStream(tamperedZip.toByteArray()))
                assertTrue("Tampered SHA-256 package must be rejected", tamperResult.isFailure)
            } finally {
                db2.close()
            }
        } finally {
            lutRepo.getAllImportedDescriptorsOnce().forEach { lut ->
                lut.filePath?.let { File(it).delete() }
            }
            db.close()
        }
    }

    @Test
    fun `Room MIGRATION_2_3 preserves existing v2 projects, editing history, and custom presets non-destructively`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "ph_studio_mig23_${System.currentTimeMillis()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create genuine v2 schema with existing user data
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `photo_projects` (
                                `id` TEXT NOT NULL, `originalUri` TEXT NOT NULL, `displayName` TEXT NOT NULL,
                                `mimeType` TEXT NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL,
                                `fileSizeBytes` INTEGER NOT NULL, `adjustmentsJson` TEXT NOT NULL,
                                `isFavorite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL,
                                `modifiedAt` INTEGER NOT NULL, `thumbnailPath` TEXT,
                                `historyJson` TEXT NOT NULL DEFAULT '', `historyIndex` INTEGER NOT NULL DEFAULT -1,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `albums` (
                                `id` TEXT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `project_album_cross_ref` (
                                `projectId` TEXT NOT NULL, `albumId` TEXT NOT NULL,
                                PRIMARY KEY(`projectId`, `albumId`),
                                FOREIGN KEY(`projectId`) REFERENCES `photo_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                                FOREIGN KEY(`albumId`) REFERENCES `albums`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_album_cross_ref_albumId` ON `project_album_cross_ref` (`albumId`)")
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `project_versions` (
                                `id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL,
                                `createdAt` INTEGER NOT NULL, `adjustmentsJson` TEXT NOT NULL,
                                PRIMARY KEY(`id`),
                                FOREIGN KEY(`projectId`) REFERENCES `photo_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_versions_projectId` ON `project_versions` (`projectId`)")
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `custom_presets` (
                                `id` TEXT NOT NULL, `name` TEXT NOT NULL, `categoryName` TEXT NOT NULL,
                                `customCategoryName` TEXT, `description` TEXT NOT NULL, `presetJson` TEXT NOT NULL,
                                `isFavorite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `favorite_builtin_presets` (
                                `presetId` TEXT NOT NULL, PRIMARY KEY(`presetId`)
                            )
                            """.trimIndent()
                        )

                        // Insert existing v2 user project and custom preset
                        db.execSQL(
                            """
                            INSERT INTO photo_projects VALUES (
                                'v2_proj_1', 'file:///tmp/photo.jpg', 'photo.jpg', 'image/jpeg',
                                4000, 3000, 2500000, '{}', 1, 1000, 2000, NULL, '{"entries":[],"currentIndex":0}', 0
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO custom_presets VALUES (
                                'v2_preset_1', 'Meu Preset v2', 'CUSTOM', 'Casamento', 'Preset antigo', '{}', 1, 1500
                            )
                            """.trimIndent()
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()
        helper.close()

        // Open with Room v4 + MIGRATION_1_2 -> MIGRATION_2_3 -> MIGRATION_3_4 to validate full Room schema verification!
        val migratedDb = Room.databaseBuilder(context, PhStudioDatabase::class.java, dbName)
            .addMigrations(
                PhStudioDatabase.MIGRATION_1_2,
                PhStudioDatabase.MIGRATION_2_3,
                PhStudioDatabase.MIGRATION_3_4
            )
            .allowMainThreadQueries()
            .build()

        try {
            val proj = migratedDb.photoProjectDao().getProjectById("v2_proj_1")
            assertNotNull("Existing v2 project must survive MIGRATION_2_3", proj)
            assertEquals("photo.jpg", proj!!.displayName)
            assertEquals(0, proj.historyIndex)

            val presets = migratedDb.presetDao().getAllCustomPresetsOnce()
            assertEquals(1, presets.size)
            assertEquals("Meu Preset v2", presets.first().name)
            assertEquals("CUSTOM", presets.first().sourceType)

            // Confirm new v3 tables are writable & readable
            assertTrue(migratedDb.lutDao().getAllImportedLutsOnce().isEmpty())
            assertTrue(migratedDb.importHistoryDao().observeRecentImports().first().isEmpty())
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }
}
