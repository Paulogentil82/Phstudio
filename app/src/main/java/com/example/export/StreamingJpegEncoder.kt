package com.example.export

import androidx.annotation.Keep
import java.io.IOException
import java.io.OutputStream

/** One sequential RGB8 scan. The caller owns the stream and temporary file. */
@Keep
internal class StreamingJpegEncoder(
    private val output: OutputStream,
    private val readRow: (Int, ByteArray) -> Unit
) {
    fun fill(y: Int, row: ByteArray) = readRow(y, row)
    fun write(chunk: ByteArray, size: Int) = output.write(chunk, 0, size)

    private external fun encodeRows(width: Int, height: Int, quality: Int): Boolean

    fun encode(width: Int, height: Int, quality: Int) {
        require(width in 1..65535 && height in 1..65535 && quality in 1..100)
        if (!encodeRows(width, height, quality)) throw IOException("Falha na codificação JPEG incremental.")
    }

    companion object {
        init { System.loadLibrary("phstudio_jpeg") }
    }
}
