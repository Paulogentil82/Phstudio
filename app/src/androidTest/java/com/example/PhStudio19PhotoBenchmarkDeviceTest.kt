package com.example

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.core.AppContainer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportSettings
import com.example.imageprocessing.ImageDecoderUtil
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhStudio19PhotoBenchmarkDeviceTest {
    @Test fun exportPhotographicFixturesAtOriginalSize(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("Execute com -e phstudioBenchmark true e as fotos no cache privado.",
            InstrumentationRegistry.getArguments().getString("phstudioBenchmark") == "true")
        val machine = AppContainer(context)
        try {
            for ((width, height) in listOf(4000 to 3000, 8160 to 6120, 12000 to 9000, 16320 to 12240)) {
                val source = File(context.cacheDir, "review-photo-input/${width}x${height}.jpg")
                check(source.isFile) { "Fixture ausente: ${source.name}" }
                val importStart = SystemClock.elapsedRealtime()
                val project = machine.projectRepository.importPhotos(listOf(Uri.fromFile(source))).single()
                val importMs = SystemClock.elapsedRealtime() - importStart
                val destination = File.createTempFile("ph-bench-", ".jpg", context.cacheDir)
                val initialDisk = context.cacheDir.usableSpace
                val running = AtomicBoolean(true)
                var maxHeap = 0L
                var maxPss = 0L
                var maxDisk = 0L
                val sampler = thread(name = "ph-bench-sampler") {
                    val runtime = Runtime.getRuntime()
                    while (running.get()) {
                        maxHeap = maxOf(maxHeap, runtime.totalMemory() - runtime.freeMemory())
                        maxPss = maxOf(maxPss, Debug.getPss() * 1024L)
                        maxDisk = maxOf(maxDisk, initialDisk - context.cacheDir.usableSpace)
                        try { Thread.sleep(500) } catch (_: InterruptedException) { break }
                    }
                }
                try {
                    assertEquals(width, project.original.width)
                    assertEquals(height, project.original.height)
                    val start = SystemClock.elapsedRealtime()
                    val result = machine.imageExporter.exportToFile(project, AdjustmentSettings(),
                        ExportSettings(format = ExportFormat.JPEG, quality = 92, preserveExif = false), destination).getOrThrow()
                    val elapsed = SystemClock.elapsedRealtime() - start
                    assertEquals(width, result.width)
                    assertEquals(height, result.height)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(destination.path, bounds)
                    assertEquals(width, bounds.outWidth)
                    assertEquals(height, bounds.outHeight)
                    running.set(false)
                    sampler.interrupt()
                    sampler.join()
                    val row = "PH_BENCH,$width,$height,$importMs,$elapsed,$maxHeap,$maxPss,$maxDisk,${destination.length()}"
                    Log.i("PHStudioBenchmark", row)
                    println(row)
                } finally {
                    running.set(false)
                    sampler.interrupt()
                    sampler.join()
                    destination.delete()
                    machine.projectRepository.deleteProjects(listOf(project.id))
                }
            }
        } finally { machine.applicationScope.cancel() }
    }
}
