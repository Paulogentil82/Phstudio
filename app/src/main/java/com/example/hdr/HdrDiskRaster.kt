package com.example.hdr

import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrTransferFunction
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Private, seekable copy of a planar HDR asset. The caller owns its lifetime. */
internal class HdrDiskRaster private constructor(
    private val file: File,
    private val data: RandomAccessFile,
    val width: Int,
    val height: Int,
    private val colorSpace: HdrColorSpace,
    private val transfer: HdrTransferFunction,
    private val sceneReferred: Boolean,
    private val sdrWhite: Float,
    private val bitDepth: Int
) : Closeable {
    private val planeBytes = width.toLong() * height * 4

    fun readBand(top: Int, rows: Int, checkCancellation: () -> Unit = {}): HdrImageBuffer {
        require(rows > 0 && top in 0..height - rows && width.toLong() * rows <= MAX_BAND_PIXELS)
        val samples = width * rows
        val bytes = ByteArray(minOf(samples * 4, COPY_BYTES))
        val decoded = ByteBuffer.wrap(bytes).asFloatBuffer()
        fun readPlane(plane: Int): FloatArray {
            val result = FloatArray(samples)
            data.seek(plane * planeBytes + top.toLong() * width * 4)
            var written = 0
            while (written < samples) {
                checkCancellation()
                val count = minOf(samples - written, decoded.capacity())
                data.readFully(bytes, 0, count * 4)
                decoded.position(0)
                decoded.get(result, written, count)
                written += count
            }
            return result
        }
        return HdrImageBuffer(width, rows, readPlane(0), readPlane(1), readPlane(2),
            colorSpace, transfer, sceneReferred, sdrWhite, bitDepth)
    }

    fun maxLuminance(checkCancellation: () -> Unit = {}): Float {
        val rows = maxOf(1, MAX_BAND_PIXELS / width)
        var peak = 0f
        for (top in 0 until height step rows) {
            peak = maxOf(peak, readBand(top, minOf(rows, height - top), checkCancellation)
                .maxLuminance(checkCancellation))
        }
        return peak
    }

    override fun close() {
        try { data.close() } finally { file.delete() }
    }

    companion object {
        private const val COPY_BYTES = 64 * 1024
        private const val MAX_BAND_PIXELS = 262_144

        /** Copies the payload following the asset magic and version. */
        fun spool(input: DataInputStream, directory: File, checkCancellation: () -> Unit): HdrDiskRaster {
            val width = input.readInt()
            val height = input.readInt()
            require(width in 1..MAX_BAND_PIXELS && height > 0 &&
                width.toLong() * height <= HdrMemoryEstimator.MAX_HDR_PIXELS)
            val color = HdrColorSpace.valueOf(input.readUTF())
            val transfer = HdrTransferFunction.valueOf(input.readUTF())
            val scene = input.readBoolean()
            val white = input.readFloat().takeIf { it.isFinite() && it > 0f } ?: 1f
            val depth = input.readInt().coerceIn(8, 32)
            var remaining = width.toLong() * height * 12
            if (directory.usableSpace < remaining) throw IOException("Espaço insuficiente para o intermediário HDR.")
            val file = File.createTempFile("ph-hdr-", ".tmp", directory)
            try {
                val bytes = ByteArray(COPY_BYTES)
                file.outputStream().use { output ->
                    while (remaining > 0) {
                        checkCancellation()
                        val count = minOf(remaining, bytes.size.toLong()).toInt()
                        input.readFully(bytes, 0, count)
                        output.write(bytes, 0, count)
                        remaining -= count
                    }
                    check(input.read() == -1) { "Dados inesperados após o raster HDR." }
                }
                return HdrDiskRaster(file, RandomAccessFile(file, "r"), width, height, color, transfer, scene, white, depth)
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
        }
    }
}
