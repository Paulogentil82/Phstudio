package com.example.export

import com.example.domain.model.OpticalResamplingQuality
import com.example.optics.ImageResampler
import com.example.optics.OpticalCorrectionEngine
import com.example.raw.FloatRgbBuffer
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Private, sequentially written float RGB raster. Each cached tile includes the Lanczos support. */
internal class DiskRgbImage private constructor(
    private val file: File, private val data: RandomAccessFile,
    val width: Int, val height: Int
) : Closeable {
    private val row = ByteBuffer.allocate(width * 12).order(ByteOrder.LITTLE_ENDIAN)
    private var rowsWritten = 0
    private data class Tile(val left: Int, val top: Int, val rgb: FloatRgbBuffer)
    private val cache = object : LinkedHashMap<Int, Tile>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Tile>?) = size > 16
    }
    private val coords = FloatArray(6)
    private val scratch = FloatArray(2)

    fun writeRow(y: Int, source: FloatRgbBuffer, start: Int) {
        require(y == rowsWritten && y < height && start >= 0 && start <= source.pixelCount - width)
        row.clear()
        for (i in start until start + width) {
            row.putFloat(source.r[i])
            row.putFloat(source.g[i])
            row.putFloat(source.b[i])
        }
        data.write(row.array())
        rowsWritten++
    }

    private fun tile(x: Int, y: Int): Tile {
        val tx = x / 128
        val ty = y / 128
        val key = ty * ((width + 127) / 128) + tx
        return cache.getOrPut(key) {
            val left = maxOf(0, tx * 128 - 3)
            val top = maxOf(0, ty * 128 - 3)
            val w = minOf(width, (tx + 1) * 128 + 3) - left
            val h = minOf(height, (ty + 1) * 128 + 3) - top
            val rgb = FloatRgbBuffer.allocate(w, h)
            for (dy in 0 until h) {
                data.seek(((top + dy).toLong() * width + left) * 12)
                data.readFully(row.array(), 0, w * 12)
                row.rewind()
                for (i in dy * w until (dy + 1) * w) {
                    rgb.r[i] = row.float
                    rgb.g[i] = row.float
                    rgb.b[i] = row.float
                }
            }
            Tile(left, top, rgb)
        }
    }

    fun warpRow(transform: OpticalCorrectionEngine.ComposedGeometricTransform, y: Int, out: FloatRgbBuffer,
                allowExtendedRange: Boolean = false) {
        check(rowsWritten == height)
        require(transform.srcWidth == width && transform.srcHeight == height && out.width == transform.outWidth)
        val maxValue = if (allowExtendedRange) Float.MAX_VALUE else 1f
        val channels = arrayOf(out.r, out.g, out.b)
        for (x in 0 until out.width) {
            val inside = transform.mapFinalToCanonicalRgb(x.toFloat(), y.toFloat(), coords, scratch) &&
                coords[2] in -0.5f..(width - 0.5f) && coords[3] in -0.5f..(height - 0.5f)
            for (c in 0..2) {
                val index = if (transform.hasTca) 2 * c else 2
                channels[c][x] = if (inside) {
                    val sx = coords[index].coerceIn(0f, width - 1f)
                    val sy = coords[index + 1].coerceIn(0f, height - 1f)
                    val tile = tile(sx.toInt(), sy.toInt())
                    val rgb = tile.rgb
                    val channel = when (c) { 0 -> rgb.r; 1 -> rgb.g; else -> rgb.b }
                    ImageResampler.sampleChannel(channel, rgb.width, rgb.height, sx - tile.left, sy - tile.top,
                        OpticalResamplingQuality.LANCZOS_EXPORT, clampToEdge = true).coerceIn(0f, maxValue)
                } else 0f
            }
        }
    }

    override fun close() {
        try { data.close() } finally {
            cache.clear()
            file.delete()
        }
    }

    companion object {
        fun create(dir: File, width: Int, height: Int, reserve: Long): DiskRgbImage {
            StreamingPngEncoder.validateDimensions(width, height, 16)
            require(reserve >= 0 && dir.usableSpace - reserve >= width.toLong() * height * 12) {
                "Espaço insuficiente para o intermediário RGB."
            }
            val file = File.createTempFile("ph-rgb-", ".tmp", dir)
            try {
                return DiskRgbImage(file, RandomAccessFile(file, "rw"), width, height)
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
        }
    }
}
