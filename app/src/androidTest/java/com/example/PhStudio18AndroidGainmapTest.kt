package com.example

import android.graphics.BitmapFactory
import com.example.domain.model.*
import com.example.restoration.FloatRestorationPatch
import com.example.restoration.RestorationAssetStore
import com.example.imageprocessing.ImageProcessingEngine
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
        assertIsoGainmap(GainMapMetadata(), floatArrayOf(4f, 4f, 4f))
    }

    @Test fun skiaReadsDistinctIsoRatiosForAllThreeChannels() {
        assertIsoGainmap(
            GainMapMetadata(isMultiChannel = true, gainMapMaxR = 1f, gainMapMaxG = 2f, gainMapMaxB = 3f),
            floatArrayOf(2f, 4f, 8f)
        )
    }

    @Test fun nativeDecoderReadsUltraHdrExportedInBands() {
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val store = com.example.hdr.HdrAssetStore(ctx, com.squareup.moshi.Moshi.Builder().build())
        val hdr = com.example.hdr.HdrImageBuffer.allocate(129, 95)
        for (i in 0 until hdr.pixelCount) {
            val sample = 0.15f + 5f * i / hdr.pixelCount
            hdr.r[i] = sample
            hdr.g[i] = sample * 0.85f
            hdr.b[i] = sample * 0.7f
        }
        val asset = store.saveFloatHdrAsset(hdr)
        val masks = com.example.aimask.AiMaskStore(ctx)
        val maskId = masks.saveMask(com.example.aimask.FloatMaskBuffer(16, 16,
            FloatArray(256) { (it / 16) / 15f }))
        val patches = RestorationAssetStore(ctx)
        val bounds = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
        val patchId = patches.savePatch(FloatRestorationPatch(2, 2, bounds,
            FloatArray(4) { 0.65f }, FloatArray(4) { 0.45f }, FloatArray(4) { 0.3f }, FloatArray(4) { 1f }))
        try {
            val edits = com.example.domain.model.AdjustmentSettings(
                effects = com.example.domain.model.EffectsSettings(clarity = 25f, dehaze = 12f, grainAmount = 9f),
                detail = com.example.domain.model.DetailSettings(sharpening = 24f, luminanceNoiseReduction = 18f, colorNoiseReduction = 12f),
                light = LightAdjustments(contrast = 15f),
                masks = MaskSettings(listOf(
                    MaskLayer("gradient", "Gradiente", MaskType.LINEAR_GRADIENT,
                        adjustments = LocalMaskAdjustments(exposure = 0.4f, sharpness = 15f)),
                    MaskLayer("background", "Fundo", MaskType.AI_BACKGROUND, aiMaskAssetId = maskId,
                        refinement = MaskRefinementSettings(edgeSmoothness = 20f),
                        adjustments = LocalMaskAdjustments(backgroundBlur = 35f))
                )),
                restoration = RestorationSettings(listOf(RestorationOperation("patch", "Retoque",
                    RestorationToolType.entries.first(), committedPatchAssetId = patchId, patchBoundsNorm = bounds))),
                crop = com.example.domain.model.CropSettings(rotationDegrees = 90, flipHorizontal = true),
                optical = com.example.domain.model.OpticalCorrectionSettings(
                    enabled = true,
                    distortion = com.example.domain.model.OpticalDistortionSettings(
                        manualDistortion = 12f, autoCrop = false
                    ),
                    chromaticAberration = com.example.domain.model.ChromaticAberrationSettings(
                        enabled = true, redCyan = 12f, blueYellow = -8f
                    ),
                    vignette = com.example.domain.model.OpticalVignetteSettings(enabled = true, amount = 15f)
                ),
                hdr = com.example.domain.model.HdrDevelopmentSettings(
                enabled = true, mode = com.example.domain.model.HdrProcessingMode.HDR, hdrAssetId = asset
            ))
            val settings = com.example.domain.model.ExportSettings(format = com.example.domain.model.ExportFormat.ULTRA_HDR_JPEG)
            val file = files.newFile()
            com.example.export.StreamingHdrExport.encode(ctx.cacheDir,
                com.example.export.StreamingHdrExport.Plan(129, 95, asset, store, edits, settings),
                file, {}, {}, ImageProcessingEngine(aiMaskResolver = masks, restorationAssetResolver = patches))
            val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
            try {
                assertEquals(95, bitmap.width)
                assertEquals(129, bitmap.height)
                assertEquals(95, bitmap.gainmap?.gainmapContents?.width)
                assertEquals(129, bitmap.gainmap?.gainmapContents?.height)
                assertTrue(bitmap.hasGainmap())
                assertTrue(requireNotNull(bitmap.gainmap).ratioMax[0] > 1f)
            } finally { bitmap.recycle() }
        } finally {
            masks.deleteMask(maskId)
            patches.deletePatch(patchId)
            store.deleteAsset(asset)
        }
    }

    private fun assertIsoGainmap(metadata: GainMapMetadata, expectedMax: FloatArray) {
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
        UltraHdrCodec.writeContainer(base, gain, metadata, file, null) {}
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
            assertArrayEquals(expectedMax, decoded.ratioMax, 0.001f)
        } finally { bitmap.recycle() }
    }
}
