package com.example.raw

import java.io.ByteArrayOutputStream

/**
 * Genuine ITU-T T.81 Lossless JPEG (SOF3 / 0xFFC3) decoder (and companion encoder for tests).
 *
 * Adobe DNG files commonly store Bayer CFA and Linear RAW tiles/strips using Lossless JPEG
 * compression (`Compression = 7`) with 8..16-bit sample precision, Huffman coding (`DHT`),
 * and predictors 1..7 (`SOS`).
 */
object LosslessJpegDecoder {

    private class HuffmanTable(
        val maxCode: IntArray,
        val minCode: IntArray,
        val valPtr: IntArray,
        val symbols: IntArray
    )

    private class BitReader(private val data: ByteArray, startOffset: Int, private val endOffset: Int) {
        var pos: Int = startOffset
        private var bitBuf: Int = 0
        private var bitCount: Int = 0
        var hitMarker: Int = 0

        fun resetBits() {
            bitBuf = 0
            bitCount = 0
        }

        private fun nextByte(): Int {
            if (pos >= endOffset) return 0
            val b = data[pos++].toInt() and 0xFF
            if (b == 0xFF) {
                while (pos < endOffset && (data[pos].toInt() and 0xFF) == 0xFF) {
                    pos++
                }
                if (pos >= endOffset) return 0
                val next = data[pos++].toInt() and 0xFF
                if (next == 0x00) {
                    return 0xFF
                }
                if (next in 0xD0..0xD7) {
                    // Restart marker encountered
                    hitMarker = next
                    return 0
                }
                // EOI or other marker
                hitMarker = next
                return 0
            }
            return b
        }

        fun readBit(): Int {
            if (bitCount == 0) {
                bitBuf = nextByte()
                bitCount = 8
            }
            bitCount--
            return (bitBuf ushr bitCount) and 1
        }

        fun readBits(count: Int): Int {
            var v = 0
            for (i in 0 until count) {
                v = (v shl 1) or readBit()
            }
            return v
        }

        fun decodeHuffman(table: HuffmanTable): Int {
            var code = 0
            for (len in 1..16) {
                code = (code shl 1) or readBit()
                if (code <= table.maxCode[len]) {
                    val idx = table.valPtr[len] + (code - table.minCode[len])
                    if (idx in table.symbols.indices) {
                        return table.symbols[idx]
                    }
                    throw RawDecodeException("Tabela Huffman Lossless JPEG corrompida (índice fora dos limites).")
                }
            }
            throw RawDecodeException("Código Huffman Lossless JPEG inválido.")
        }

        fun consumeRestartMarkerIfNeeded() {
            resetBits()
            if (hitMarker in 0xD0..0xD7) {
                hitMarker = 0
                return
            }
            while (pos + 1 < endOffset) {
                if ((data[pos].toInt() and 0xFF) == 0xFF) {
                    val m = data[pos + 1].toInt() and 0xFF
                    if (m in 0xD0..0xD7) {
                        pos += 2
                        return
                    }
                    if (m == 0xD9) return
                }
                pos++
            }
        }
    }

    data class DecodedLjpeg(
        val width: Int,
        val height: Int,
        val components: Int,
        val precision: Int,
        val samples: IntArray // interleaved: (y * width + x) * components + c
    )

    fun decode(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset,
               maxSamples: Int = Int.MAX_VALUE): DecodedLjpeg {
        val end = offset + length
        if (offset < 0 || length < 4 || end > bytes.size) {
            throw RawDecodeException("Segmento Lossless JPEG truncado.")
        }
        var p = offset
        if ((bytes[p].toInt() and 0xFF) != 0xFF || (bytes[p + 1].toInt() and 0xFF) != 0xD8) {
            throw RawDecodeException("Marcador SOI (0xFFD8) ausente no segmento Lossless JPEG.")
        }
        p += 2

        val huffmanTables = arrayOfNulls<HuffmanTable>(4)
        var precision = 0
        var height = 0
        var width = 0
        var numComponents = 0
        var compIds = IntArray(0)
        var restartInterval = 0

        var sosStart = -1
        var predictor = 1
        var pointTransform = 0
        var scanCompToTable = IntArray(0)

        while (p + 1 < end) {
            if ((bytes[p].toInt() and 0xFF) != 0xFF) {
                p++
                continue
            }
            while (p < end && (bytes[p].toInt() and 0xFF) == 0xFF) p++
            if (p >= end) break
            val marker = bytes[p++].toInt() and 0xFF

            if (marker == 0xD9) break // EOI
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD8) continue

            if (p + 2 > end) throw RawDecodeException("Marcador Lossless JPEG truncado.")
            val segLen = readU16BE(bytes, p)
            if (segLen < 2 || p + segLen > end) {
                throw RawDecodeException("Comprimento inválido em segmento Lossless JPEG.")
            }
            val segDataStart = p + 2
            val segDataEnd = p + segLen

            when (marker) {
                0xC4 -> { // DHT
                    var hp = segDataStart
                    while (hp < segDataEnd) {
                        val tcTh = bytes[hp++].toInt() and 0xFF
                        val tableId = tcTh and 0x0F
                        if (tableId > 3 || hp + 16 > segDataEnd) {
                            throw RawDecodeException("Tabela DHT Lossless JPEG inválida.")
                        }
                        val counts = IntArray(17)
                        var totalSyms = 0
                        for (i in 1..16) {
                            counts[i] = bytes[hp++].toInt() and 0xFF
                            totalSyms += counts[i]
                        }
                        if (hp + totalSyms > segDataEnd) {
                            throw RawDecodeException("Símbolos DHT truncados no Lossless JPEG.")
                        }
                        val syms = IntArray(totalSyms) { bytes[hp++].toInt() and 0xFF }
                        huffmanTables[tableId] = buildHuffmanTable(counts, syms)
                    }
                }
                0xC3 -> { // SOF3 (Lossless Huffman)
                    if (segLen < 8) throw RawDecodeException("Cabeçalho SOF3 inválido.")
                    precision = bytes[segDataStart].toInt() and 0xFF
                    height = readU16BE(bytes, segDataStart + 1)
                    width = readU16BE(bytes, segDataStart + 3)
                    numComponents = bytes[segDataStart + 5].toInt() and 0xFF
                    if (precision !in 2..16 || width <= 0 || height <= 0 || numComponents !in 1..4) {
                        throw RawDecodeException("Parâmetros SOF3 não suportados (precisão=$precision, ${width}x${height}, comp=$numComponents).")
                    }
                    compIds = IntArray(numComponents)
                    for (c in 0 until numComponents) {
                        val base = segDataStart + 6 + c * 3
                        if (base + 2 >= segDataEnd) throw RawDecodeException("Componente SOF3 truncado.")
                        compIds[c] = bytes[base].toInt() and 0xFF
                    }
                }
                0xDD -> { // DRI
                    if (segLen >= 4) {
                        restartInterval = readU16BE(bytes, segDataStart)
                    }
                }
                0xDA -> { // SOS
                    val ns = bytes[segDataStart].toInt() and 0xFF
                    if (ns != numComponents || segDataStart + 1 + ns * 2 + 3 > segDataEnd) {
                        throw RawDecodeException("Cabeçalho SOS Lossless JPEG inconsistente.")
                    }
                    scanCompToTable = IntArray(ns)
                    for (c in 0 until ns) {
                        val tdTa = bytes[segDataStart + 1 + c * 2 + 1].toInt() and 0xFF
                        scanCompToTable[c] = (tdTa ushr 4) and 0x0F
                    }
                    predictor = bytes[segDataStart + 1 + ns * 2].toInt() and 0xFF
                    pointTransform = bytes[segDataStart + 1 + ns * 2 + 2].toInt() and 0x0F
                    sosStart = segDataEnd
                    break
                }
            }
            p = segDataEnd
        }

        if (sosStart < 0 || width <= 0 || height <= 0 || numComponents <= 0) {
            throw RawDecodeException("Fluxo Lossless JPEG (SOF3/SOS) incompleto.")
        }

        val sampleCount = width.toLong() * height * numComponents
        if (sampleCount > maxSamples) throw RawDecodeException("Segmento JPEG sem perdas excede o limite de amostras.")
        val totalSamples = sampleCount.toInt()
        val out = IntArray(totalSamples)
        val reader = BitReader(bytes, sosStart, end)
        val initPred = 1 shl (precision - pointTransform - 1)
        val maxVal = (1 shl precision) - 1
        var mcuCounter = 0

        for (y in 0 until height) {
            for (x in 0 until width) {
                val restartNow = restartInterval > 0 && mcuCounter > 0 && (mcuCounter % restartInterval == 0)
                if (restartNow) {
                    reader.consumeRestartMarkerIfNeeded()
                }
                val isRestartStart = (x == 0 && y == 0) || restartNow

                for (c in 0 until numComponents) {
                    val table = huffmanTables[scanCompToTable[c]]
                        ?: throw RawDecodeException("Tabela Huffman ${scanCompToTable[c]} ausente no Lossless JPEG.")
                    val ssss = reader.decodeHuffman(table)
                    val diff = when (ssss) {
                        0 -> 0
                        16 -> -32768
                        in 1..15 -> {
                            val bits = reader.readBits(ssss)
                            if (bits < (1 shl (ssss - 1))) {
                                bits - ((1 shl ssss) - 1)
                            } else {
                                bits
                            }
                        }
                        else -> throw RawDecodeException("Categoria de diferença Lossless JPEG inválida: $ssss")
                    }

                    val pred = when {
                        isRestartStart -> initPred
                        y == 0 -> out[(y * width + (x - 1)) * numComponents + c]
                        x == 0 -> out[((y - 1) * width + x) * numComponents + c]
                        else -> {
                            val ra = out[(y * width + (x - 1)) * numComponents + c]
                            val rb = out[((y - 1) * width + x) * numComponents + c]
                            val rc = out[((y - 1) * width + (x - 1)) * numComponents + c]
                            when (predictor) {
                                1 -> ra
                                2 -> rb
                                3 -> rc
                                4 -> ra + rb - rc
                                5 -> ra + ((rb - rc) shr 1)
                                6 -> rb + ((ra - rc) shr 1)
                                7 -> (ra + rb) shr 1
                                else -> ra
                            }
                        }
                    }

                    val rawVal = (pred + diff) and 0xFFFF
                    val finalVal = (rawVal shl pointTransform).coerceIn(0, maxVal)
                    out[(y * width + x) * numComponents + c] = finalVal
                }
                mcuCounter++
            }
        }

        return DecodedLjpeg(
            width = width,
            height = height,
            components = numComponents,
            precision = precision,
            samples = out
        )
    }

    /**
     * Genuine ITU-T T.81 Lossless JPEG encoder (SOF3, Predictor 1) used by deterministic tests to
     * build authentic Lossless-JPEG-compressed DNG files.
     */
    fun encode(
        samples: IntArray,
        width: Int,
        height: Int,
        components: Int,
        precision: Int = 14
    ): ByteArray {
        require(precision in 8..16)
        require(components in 1..4)
        require(samples.size >= width * height * components)

        // Build simple valid canonical Huffman table covering SSSS = 0..16
        // Code lengths: 1..15 have 1 symbol each except length 16 has 2 symbols (total 17 symbols)
        val counts = IntArray(17)
        for (len in 1..15) counts[len] = 1
        counts[16] = 2
        val symbols = IntArray(17) { it } // 0..16

        // Compute code values for each symbol 0..16
        val symCode = IntArray(17)
        val symLen = IntArray(17)
        var code = 0
        var symIdx = 0
        for (len in 1..16) {
            for (k in 0 until counts[len]) {
                val s = symbols[symIdx++]
                symCode[s] = code
                symLen[s] = len
                code++
            }
            code = code shl 1
        }

        val out = ByteArrayOutputStream()
        // SOI
        out.write(0xFF); out.write(0xD8)

        // DHT (table 0)
        val dhtLen = 2 + 1 + 16 + symbols.size
        out.write(0xFF); out.write(0xC4)
        out.write((dhtLen shr 8) and 0xFF); out.write(dhtLen and 0xFF)
        out.write(0x00) // DC table 0
        for (i in 1..16) out.write(counts[i])
        for (s in symbols) out.write(s)

        // SOF3
        val sofLen = 8 + components * 3
        out.write(0xFF); out.write(0xC3)
        out.write((sofLen shr 8) and 0xFF); out.write(sofLen and 0xFF)
        out.write(precision)
        out.write((height shr 8) and 0xFF); out.write(height and 0xFF)
        out.write((width shr 8) and 0xFF); out.write(width and 0xFF)
        out.write(components)
        for (c in 0 until components) {
            out.write(c + 1) // compId
            out.write(0x11)  // 1x1 sampling
            out.write(0x00)
        }

        // SOS (Predictor 1, Pt = 0)
        val sosLen = 6 + components * 2
        out.write(0xFF); out.write(0xDA)
        out.write((sosLen shr 8) and 0xFF); out.write(sosLen and 0xFF)
        out.write(components)
        for (c in 0 until components) {
            out.write(c + 1)
            out.write(0x00) // table 0
        }
        out.write(1) // predictor = 1 (Ra)
        out.write(0)
        out.write(0) // Pt = 0

        // Entropy stream
        var bitBuf = 0
        var bitCount = 0
        fun emitBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                bitBuf = (bitBuf shl 1) or ((value ushr i) and 1)
                bitCount++
                if (bitCount == 8) {
                    val b = bitBuf and 0xFF
                    out.write(b)
                    if (b == 0xFF) out.write(0x00) // byte stuffing
                    bitBuf = 0
                    bitCount = 0
                }
            }
        }

        val initPred = 1 shl (precision - 1)
        for (y in 0 until height) {
            for (x in 0 until width) {
                for (c in 0 until components) {
                    val actual = samples[(y * width + x) * components + c]
                    val pred = when {
                        x == 0 && y == 0 -> initPred
                        y == 0 -> samples[(y * width + (x - 1)) * components + c]
                        x == 0 -> samples[((y - 1) * width + x) * components + c]
                        else -> samples[(y * width + (x - 1)) * components + c] // predictor 1
                    }
                    var diff = actual - pred
                    if (diff < -32768) diff += 65536
                    if (diff > 32767) diff -= 65536

                    if (diff == 0) {
                        emitBits(symCode[0], symLen[0])
                    } else if (diff == -32768) {
                        emitBits(symCode[16], symLen[16])
                    } else {
                        val absD = if (diff < 0) -diff else diff
                        val ssss = 32 - Integer.numberOfLeadingZeros(absD)
                        emitBits(symCode[ssss], symLen[ssss])
                        val encoded = if (diff < 0) diff + ((1 shl ssss) - 1) else diff
                        emitBits(encoded, ssss)
                    }
                }
            }
        }
        if (bitCount > 0) {
            val pad = (bitBuf shl (8 - bitCount)) or ((1 shl (8 - bitCount)) - 1)
            out.write(pad and 0xFF)
            if ((pad and 0xFF) == 0xFF) out.write(0x00)
        }

        // EOI
        out.write(0xFF); out.write(0xD9)
        return out.toByteArray()
    }

    private fun buildHuffmanTable(counts: IntArray, symbols: IntArray): HuffmanTable {
        val minCode = IntArray(17)
        val maxCode = IntArray(17) { -1 }
        val valPtr = IntArray(17)
        var code = 0
        var symIdx = 0
        for (len in 1..16) {
            if (counts[len] > 0) {
                valPtr[len] = symIdx
                minCode[len] = code
                code += counts[len] - 1
                maxCode[len] = code
                symIdx += counts[len]
                code++
            }
            code = code shl 1
        }
        return HuffmanTable(maxCode, minCode, valPtr, symbols)
    }

    private fun readU16BE(data: ByteArray, off: Int): Int =
        ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
}
