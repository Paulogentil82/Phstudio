package com.example

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.domain.model.*
import com.example.editor.ExportBottomSheet
import com.example.editor.ExportUiState
import com.example.export.ExportResult
import com.example.export.ImageExporter
import com.example.hdr.HdrAssetStore
import com.example.hdr.HdrImageBuffer
import com.example.imageprocessing.ImageProcessingEngine
import com.squareup.moshi.Moshi
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhStudio19GalleryDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun exportSheetSavesJpegAndUltraHdrToGallery() {
        val context = compose.activity.applicationContext
        val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
        val power = context.getSystemService(android.os.PowerManager::class.java)
        org.junit.Assume.assumeTrue("Desbloqueie a tela para validar a interface.", power.isInteractive && !keyguard.isKeyguardLocked)
        verifyGallery(viaUi = true)
    }

    @Test fun exportedJpegAndUltraHdrArePublishedInMediaStore() {
        verifyGallery(viaUi = false)
    }

    private fun verifyGallery(viaUi: Boolean) {
        val context = compose.activity.applicationContext
        val resolver = context.contentResolver
        val store = HdrAssetStore(context, Moshi.Builder().build())
        val hdr = HdrImageBuffer.allocate(129, 95)
        for (i in 0 until hdr.pixelCount) {
            val value = 0.1f + 4f * i / hdr.pixelCount
            hdr.r[i] = value
            hdr.g[i] = value * 0.9f
            hdr.b[i] = value * 0.8f
        }
        val asset = store.saveFloatHdrAsset(hdr)
        val original = File.createTempFile("ph-gallery-test-", ".jpg", context.cacheDir)
        val created = mutableListOf<Uri>()
        try {
            val bitmap = hdr.toSdrBitmap()
            try {
                original.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally { bitmap.recycle() }
            val edits = AdjustmentSettings(hdr = HdrDevelopmentSettings(enabled = true,
                mode = HdrProcessingMode.HDR, hdrAssetId = asset))
            val project = PhotoProject(id = "gallery-export-test", original = OriginalImageReference(
                uriString = Uri.fromFile(original).toString(), displayName = original.name,
                mimeType = "image/jpeg", width = hdr.width, height = hdr.height
            ), adjustments = edits)
            val result = AtomicReference<Result<ExportResult>?>(null)
            val exporter = ImageExporter(context, ImageProcessingEngine(), store)
            if (viaUi) compose.setContent {
                val scope = rememberCoroutineScope()
                MaterialTheme {
                    ExportBottomSheet(project, ApplicationPreferences(), ExportUiState(),
                        onExportToGallery = { settings -> scope.launch {
                            result.set(exporter.exportToGallery(project, edits, settings))
                        } },
                        onExportForShare = { _, _ -> }, onExportToCustomUri = { _, _ -> },
                        onApproveReducedResolution = {}, onDismissInsufficientMemory = {}, onCancelExport = {},
                        onDismiss = {}
                    )
                }
            }
            if (viaUi) compose.onNodeWithText("Fechar").assertIsDisplayed()
            for (format in listOf(ExportFormat.JPEG, ExportFormat.ULTRA_HDR_JPEG)) {
                val saved = if (viaUi) {
                    result.set(null)
                    compose.onNodeWithTag("export_format_${format.name.lowercase()}").performScrollTo().performClick()
                    compose.onNodeWithTag("export_save_gallery_button").performScrollTo().performClick()
                    compose.waitUntil(30_000) { result.get() != null }
                    requireNotNull(result.get()).getOrThrow()
                } else kotlinx.coroutines.runBlocking {
                    exporter.exportToGallery(project, edits, ExportSettings(format = format)).getOrThrow()
                }
                created += saved.outputUri
                assertEquals(format, saved.format)
                resolver.query(saved.outputUri,
                    arrayOf(MediaStore.Images.Media.IS_PENDING, MediaStore.Images.Media.RELATIVE_PATH),
                    null, null, null)?.use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0, cursor.getInt(0))
                    assertTrue(cursor.getString(1).contains("PH Studio"))
                } ?: error("Registro da Galeria ausente.")
                val decoded = requireNotNull(resolver.openInputStream(saved.outputUri)?.use { BitmapFactory.decodeStream(it) })
                try {
                    assertEquals(hdr.width, decoded.width)
                    assertEquals(hdr.height, decoded.height)
                    if (android.os.Build.VERSION.SDK_INT >= 34) {
                        assertEquals(format == ExportFormat.ULTRA_HDR_JPEG, decoded.hasGainmap())
                    }
                } finally { decoded.recycle() }
            }
        } finally {
            created.forEach { resolver.delete(it, null, null) }
            original.delete()
            store.deleteAsset(asset)
        }
    }
}
