package com.example

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.core.AppContainer
import com.example.domain.model.GainMapMetadata
import com.example.editor.EditorViewModel
import com.example.export.StreamingJpegEncoder
import com.example.hdr.UltraHdrCodec
import java.io.File
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhStudio19HdrPreviewStabilityDeviceTest {
    @Test fun importAndOpenNineMegapixelUltraHdrWithoutFullSizePreview(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = AppContainer(context)
        val primary = File.createTempFile("ph-preview-primary-", ".jpg", context.cacheDir)
        val gain = File.createTempFile("ph-preview-gain-", ".jpg", context.cacheDir)
        val original = File.createTempFile("ph-preview-original-", ".jpg", context.cacheDir)
        val viewModels = ViewModelStore()
        var projectId: String? = null
        try {
            primary.outputStream().buffered().use { out ->
                StreamingJpegEncoder(out) { y, row ->
                    for (x in 0 until 4000) {
                        row[x * 3] = (24 + x * 200 / 3999).toByte()
                        row[x * 3 + 1] = (24 + y * 200 / 2251).toByte()
                        row[x * 3 + 2] = 90.toByte()
                    }
                }.encode(4000, 2252, 92)
            }
            val gm = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
            try {
                gm.eraseColor(android.graphics.Color.WHITE)
                gain.outputStream().use { assertTrue(gm.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            } finally { gm.recycle() }
            UltraHdrCodec.writeContainer(primary, gain, GainMapMetadata(), original, null) {}
            val project = container.projectRepository.importPhotos(listOf(Uri.fromFile(original))).single()
            projectId = project.id
            assertEquals(4000, project.original.width)
            assertEquals(2252, project.original.height)
            assertFalse(project.adjustments.hdr.isNeutral())

            lateinit var editor: EditorViewModel
            instrumentation.runOnMainSync {
                editor = ViewModelProvider(viewModels, object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        EditorViewModel(project.id, container) as T
                })[EditorViewModel::class.java]
            }
            val initial = withTimeout(60_000) {
                editor.uiState.first { !it.isLoading && (it.hdrHistogram != null || it.errorMessage != null) && !it.isRendering }
            }
            assertNull(initial.errorMessage)
            val preview = requireNotNull(initial.processedBitmap)
            assertTrue(maxOf(preview.width, preview.height) <= 1440)

            instrumentation.runOnMainSync {
                editor.updateAdjustmentsInteractive { it.copy(light = it.light.copy(contrast = 12f)) }
                editor.updateAdjustmentsInteractive { it.copy(light = it.light.copy(contrast = 22f)) }
                editor.commitAdjustment("Teste") { it.copy(light = it.light.copy(contrast = 28f)) }
            }
            val edited = withTimeout(60_000) {
                editor.uiState.first { it.adjustments.light.contrast == 28f && !it.isRendering && it.processedBitmap !== preview }
            }
            assertNull(edited.errorMessage)
            assertNotNull(edited.hdrHistogram)
        } finally {
            instrumentation.runOnMainSync { viewModels.clear() }
            projectId?.let { container.projectRepository.deleteProjects(listOf(it)) }
            container.applicationScope.cancel()
            original.delete()
            primary.delete()
            gain.delete()
        }
    }
}
