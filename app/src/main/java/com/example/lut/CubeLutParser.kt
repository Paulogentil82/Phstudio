package com.example.lut

import com.example.domain.model.ColorProfile
import com.example.domain.model.ParsedCubeLut
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.StringReader
import java.util.Locale

class CubeLutParseException(message: String) : IllegalArgumentException(message)

/**
 * Strict, memory-bounded parser for Adobe/Iridas .cube LUT files.
 *
 * Supports:
 * - 1D LUTs (`LUT_1D_SIZE` 2..65536)
 * - 3D LUTs (`LUT_3D_SIZE` 2..65, including 16³, 17³, 32³, 33³, 64³, 65³)
 * - Combined 1D + 3D .cube files (1D shaper samples followed by 3D lattice samples)
 * - `TITLE`, `DOMAIN_MIN`, `DOMAIN_MAX`, `#` comments, and whitespace variations
 *
 * Explicitly rejects unsupported declarations, corrupted sample counts, NaN/Inf values,
 * invalid domain ranges, and excessively large files with clear Brazilian Portuguese messages.
 */
object CubeLutParser {

    const val MAX_FILE_BYTES: Long = 24L * 1024L * 1024L // 24 MB safety limit
    const val MIN_1D_SIZE = 2
    const val MAX_1D_SIZE = 65_536
    const val MIN_3D_SIZE = 2
    const val MAX_3D_SIZE = 65 // 65^3 = 274,625 triplets (~3.3 MB float array)

    private val LOG_KEYWORDS = listOf(
        "s-log", "slog", "c-log", "clog", "v-log", "vlog", "f-log", "flog",
        "n-log", "nlog", "d-log", "dlog", "logc", "log-c", "arri log", "redlog",
        "log3g10", "acescct", "acescc", "davinci intermediate", "rec2020", "rec.2020",
        "pq", "hlg", "hdr10"
    )

    fun parse(content: String, fallbackName: String = "LUT Importada"): Result<ParsedCubeLut> {
        if (content.length.toLong() * 2L > MAX_FILE_BYTES * 2L) {
            return Result.failure(
                CubeLutParseException("Arquivo .cube excede o limite máximo de segurança (${MAX_FILE_BYTES / (1024 * 1024)} MB).")
            )
        }
        return parseReader(BufferedReader(StringReader(content)), fallbackName)
    }

    fun parse(inputStream: InputStream, fallbackName: String = "LUT Importada", knownByteSize: Long? = null): Result<ParsedCubeLut> {
        if (knownByteSize != null && knownByteSize > MAX_FILE_BYTES) {
            return Result.failure(
                CubeLutParseException(
                    "O arquivo LUT (${knownByteSize / (1024 * 1024)} MB) excede o limite suportado de ${MAX_FILE_BYTES / (1024 * 1024)} MB."
                )
            )
        }
        return parseReader(BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)), fallbackName)
    }

    private fun parseReader(reader: BufferedReader, fallbackName: String): Result<ParsedCubeLut> = runCatching {
        var title: String? = null
        var size1D = 0
        var size3D = 0
        var domainMin = floatArrayOf(0f, 0f, 0f)
        var domainMax = floatArrayOf(1f, 1f, 1f)
        var hasSeenData = false
        val commentHints = StringBuilder()

        var table1D: FloatArray? = null
        var table3D: FloatArray? = null
        var idx1D = 0
        var idx3D = 0
        var expected1D = 0
        var expected3D = 0
        var totalCharsRead = 0L
        var lineNumber = 0

        fun ensureBuffersAllocated() {
            if (table1D == null && size1D > 0) {
                expected1D = size1D * 3
                table1D = FloatArray(expected1D)
            }
            if (table3D == null && size3D > 0) {
                val triplets = size3D.toLong() * size3D.toLong() * size3D.toLong()
                if (triplets > MAX_3D_SIZE.toLong() * MAX_3D_SIZE.toLong() * MAX_3D_SIZE.toLong()) {
                    throw CubeLutParseException("Dimensão LUT 3D excessiva (${size3D}³). Máximo suportado: ${MAX_3D_SIZE}³.")
                }
                expected3D = (triplets * 3L).toInt()
                table3D = FloatArray(expected3D)
            }
        }

        reader.use { br ->
            while (true) {
                val rawLine = br.readLine() ?: break
                lineNumber++
                totalCharsRead += rawLine.length + 1
                if (totalCharsRead > MAX_FILE_BYTES) {
                    throw CubeLutParseException("O arquivo .cube excede o limite máximo permitido de ${MAX_FILE_BYTES / (1024 * 1024)} MB.")
                }

                // Strip UTF-8 BOM on first line if present
                val cleanLine = if (lineNumber == 1 && rawLine.startsWith("\uFEFF")) {
                    rawLine.substring(1)
                } else {
                    rawLine
                }

                val commentStart = cleanLine.indexOf('#')
                val line = if (commentStart >= 0) {
                    if (commentHints.length < 4096) {
                        commentHints.append(' ').append(cleanLine.substring(commentStart + 1))
                    }
                    cleanLine.substring(0, commentStart).trim()
                } else {
                    cleanLine.trim()
                }

                if (line.isEmpty()) continue

                val firstChar = line[0]
                val isNumericLine = firstChar.isDigit() || firstChar == '-' || firstChar == '+' || firstChar == '.'

                if (!isNumericLine) {
                    val tokens = splitTokens(line)
                    val keyword = tokens[0].uppercase(Locale.US)
                    if (hasSeenData) {
                        throw CubeLutParseException(
                            "Declaração '$keyword' encontrada após os dados numéricos na linha $lineNumber."
                        )
                    }
                    when (keyword) {
                        "TITLE" -> {
                            val rest = line.substring(tokens[0].length).trim()
                            title = rest.removeSurrounding("\"").trim().ifEmpty { null }
                        }

                        "LUT_1D_SIZE" -> {
                            if (size1D != 0) {
                                throw CubeLutParseException("Declaração LUT_1D_SIZE duplicada na linha $lineNumber.")
                            }
                            if (tokens.size != 2) {
                                throw CubeLutParseException("Formato inválido em LUT_1D_SIZE na linha $lineNumber.")
                            }
                            val parsed = tokens[1].toIntOrNull()
                                ?: throw CubeLutParseException("Valor inválido para LUT_1D_SIZE na linha $lineNumber.")
                            if (parsed !in MIN_1D_SIZE..MAX_1D_SIZE) {
                                throw CubeLutParseException(
                                    "Dimensão 1D ($parsed) fora do intervalo suportado ($MIN_1D_SIZE a $MAX_1D_SIZE)."
                                )
                            }
                            size1D = parsed
                        }

                        "LUT_3D_SIZE" -> {
                            if (size3D != 0) {
                                throw CubeLutParseException("Declaração LUT_3D_SIZE duplicada na linha $lineNumber.")
                            }
                            if (tokens.size != 2) {
                                throw CubeLutParseException("Formato inválido em LUT_3D_SIZE na linha $lineNumber.")
                            }
                            val parsed = tokens[1].toIntOrNull()
                                ?: throw CubeLutParseException("Valor inválido para LUT_3D_SIZE na linha $lineNumber.")
                            if (parsed !in MIN_3D_SIZE..MAX_3D_SIZE) {
                                throw CubeLutParseException(
                                    "Dimensão 3D (${parsed}³) fora do intervalo suportado (${MIN_3D_SIZE}³ a ${MAX_3D_SIZE}³)."
                                )
                            }
                            size3D = parsed
                        }

                        "DOMAIN_MIN" -> {
                            domainMin = parseTriple(tokens, 1, lineNumber, "DOMAIN_MIN")
                        }

                        "DOMAIN_MAX" -> {
                            domainMax = parseTriple(tokens, 1, lineNumber, "DOMAIN_MAX")
                        }

                        else -> {
                            throw CubeLutParseException(
                                "Diretiva .cube não suportada ('$keyword') na linha $lineNumber. Apenas formatos .cube padrão 1D/3D são suportados."
                            )
                        }
                    }
                } else {
                    if (size1D == 0 && size3D == 0) {
                        throw CubeLutParseException(
                            "Dados RGB encontrados na linha $lineNumber antes da declaração LUT_1D_SIZE ou LUT_3D_SIZE."
                        )
                    }
                    if (!hasSeenData) {
                        validateDomain(domainMin, domainMax)
                        ensureBuffersAllocated()
                        hasSeenData = true
                    }

                    val tokens = splitTokens(line)
                    if (tokens.size != 3) {
                        throw CubeLutParseException(
                            "Linha de amostra RGB inválida na linha $lineNumber (esperados 3 valores, encontrados ${tokens.size})."
                        )
                    }
                    val r = parseFiniteFloat(tokens[0], lineNumber)
                    val g = parseFiniteFloat(tokens[1], lineNumber)
                    val b = parseFiniteFloat(tokens[2], lineNumber)

                    val t1 = table1D
                    val t3 = table3D
                    if (t1 != null && idx1D < expected1D) {
                        t1[idx1D++] = r
                        t1[idx1D++] = g
                        t1[idx1D++] = b
                    } else if (t3 != null && idx3D < expected3D) {
                        t3[idx3D++] = r
                        t3[idx3D++] = g
                        t3[idx3D++] = b
                    } else {
                        throw CubeLutParseException(
                            "O arquivo .cube contém mais amostras RGB do que o declarado nas dimensões (linha $lineNumber)."
                        )
                    }
                }
            }
        }

        if (size1D == 0 && size3D == 0) {
            throw CubeLutParseException("Arquivo .cube inválido: nenhuma dimensão LUT_1D_SIZE ou LUT_3D_SIZE foi declarada.")
        }
        if (idx1D != expected1D) {
            throw CubeLutParseException(
                "Número de amostras 1D incompleto: esperadas ${expected1D / 3}, encontradas ${idx1D / 3}."
            )
        }
        if (idx3D != expected3D) {
            throw CubeLutParseException(
                "Número de amostras 3D incompleto: esperadas ${expected3D / 3}, encontradas ${idx3D / 3}."
            )
        }

        val resolvedTitle = title ?: fallbackName.substringBeforeLast('.').ifBlank { "LUT Importada" }
        val (inferredProfile, warnings) = inferColorProfileAndWarnings(
            title = resolvedTitle,
            comments = commentHints.toString(),
            domainMin = domainMin,
            domainMax = domainMax
        )

        ParsedCubeLut(
            title = resolvedTitle,
            size1D = size1D,
            table1D = table1D,
            size3D = size3D,
            table3D = table3D,
            domainMin = domainMin,
            domainMax = domainMax,
            inferredProfile = inferredProfile,
            warnings = warnings
        )
    }

    /** Serializes a [ParsedCubeLut] into standard .cube text for local export/sharing. */
    fun exportToCubeText(lut: ParsedCubeLut): String = buildString {
        appendLine("# Exported by PH Studio 1.2 (Offline)")
        appendLine("TITLE \"${lut.title.replace("\"", "'")}\"")
        if (lut.domainMin.any { it != 0f }) {
            appendLine(
                String.format(
                    Locale.US,
                    "DOMAIN_MIN %.6f %.6f %.6f",
                    lut.domainMin[0],
                    lut.domainMin[1],
                    lut.domainMin[2]
                )
            )
        }
        if (lut.domainMax.any { it != 1f }) {
            appendLine(
                String.format(
                    Locale.US,
                    "DOMAIN_MAX %.6f %.6f %.6f",
                    lut.domainMax[0],
                    lut.domainMax[1],
                    lut.domainMax[2]
                )
            )
        }
        if (lut.size1D > 0) appendLine("LUT_1D_SIZE ${lut.size1D}")
        if (lut.size3D > 0) appendLine("LUT_3D_SIZE ${lut.size3D}")
        appendLine()
        lut.table1D?.let { t1 ->
            var i = 0
            while (i < t1.size) {
                appendLine(String.format(Locale.US, "%.6f %.6f %.6f", t1[i], t1[i + 1], t1[i + 2]))
                i += 3
            }
        }
        lut.table3D?.let { t3 ->
            var i = 0
            while (i < t3.size) {
                appendLine(String.format(Locale.US, "%.6f %.6f %.6f", t3[i], t3[i + 1], t3[i + 2]))
                i += 3
            }
        }
    }

    private fun inferColorProfileAndWarnings(
        title: String,
        comments: String,
        domainMin: FloatArray,
        domainMax: FloatArray
    ): Pair<ColorProfile, List<String>> {
        val hay = "$title $comments".lowercase(Locale.US)
        val warnings = mutableListOf<String>()

        val detectedLog = LOG_KEYWORDS.firstOrNull { hay.contains(it) }
        val profile = when {
            detectedLog != null -> {
                warnings.add(
                    "Esta LUT indica curva/espaço '$detectedLog', que requer entrada Log/HDR não suportada nativamente para fotos sRGB no PH Studio."
                )
                ColorProfile.LOG_UNSUPPORTED
            }
            hay.contains("display p3") || hay.contains("p3-d65") || hay.contains("dci-p3") -> ColorProfile.DISPLAY_P3
            hay.contains("adobe rgb") || hay.contains("adobergb") -> ColorProfile.ADOBE_RGB
            hay.contains("linear") -> ColorProfile.LINEAR_RGB
            hay.contains("rec709") || hay.contains("rec.709") || hay.contains("bt.709") -> ColorProfile.REC_709
            else -> ColorProfile.SRGB
        }

        if (domainMin.any { it < -0.5f } || domainMax.any { it > 1.5f }) {
            warnings.add(
                "Domínio estendido detectado ([${domainMin.joinToString()}] a [${domainMax.joinToString()}]): valores fora de [0, 1] são normalizados com segurança para fotos SDR."
            )
        }
        return profile to warnings
    }

    private fun validateDomain(min: FloatArray, max: FloatArray) {
        for (c in 0..2) {
            if (!min[c].isFinite() || !max[c].isFinite() || min[c] >= max[c]) {
                throw CubeLutParseException(
                    "Domínio inválido (DOMAIN_MIN deve ser estritamente menor que DOMAIN_MAX em todos os canais RGB)."
                )
            }
        }
    }

    private fun parseTriple(tokens: List<String>, startIndex: Int, lineNumber: Int, label: String): FloatArray {
        if (tokens.size != startIndex + 3) {
            throw CubeLutParseException("Declaração $label inválida na linha $lineNumber (esperados 3 números).")
        }
        return floatArrayOf(
            parseFiniteFloat(tokens[startIndex], lineNumber),
            parseFiniteFloat(tokens[startIndex + 1], lineNumber),
            parseFiniteFloat(tokens[startIndex + 2], lineNumber)
        )
    }

    private fun parseFiniteFloat(token: String, lineNumber: Int): Float {
        val v = token.toFloatOrNull()
            ?: throw CubeLutParseException("Valor numérico inválido ('$token') na linha $lineNumber.")
        if (!v.isFinite()) {
            throw CubeLutParseException("Valor não finito (NaN/Inf) encontrado na linha $lineNumber.")
        }
        return v
    }

    private fun splitTokens(line: String): List<String> {
        val out = ArrayList<String>(4)
        var i = 0
        val n = line.length
        while (i < n) {
            while (i < n && line[i].isWhitespace()) i++
            if (i >= n) break
            val start = i
            while (i < n && !line[i].isWhitespace()) i++
            out.add(line.substring(start, i))
        }
        return out
    }
}
