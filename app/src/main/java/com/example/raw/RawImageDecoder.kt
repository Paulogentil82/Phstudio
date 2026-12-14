package com.example.raw

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.imageprocessing.ImageDecoderUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * Orchestrates RAW/DNG format identification, compatibility analysis, embedded thumbnail extraction
 * (library browsing ONLY), and full-resolution sensor decoding via modular backends.
 */
object RawImageDecoder {

    private val RAW_EXTENSIONS = setOf("dng", "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef", "raw")
    private val RAW_MIME_HINTS = listOf(
        "image/x-adobe-dng",
        "image/dng",
        "image/x-dcraw",
        "image/x-canon-cr2",
        "image/x-canon-cr3",
        "image/x-nikon-nef",
        "image/x-sony-arw",
        "image/x-fuji-raf",
        "image/x-olympus-orf",
        "image/x-panasonic-rw2",
        "image/x-pentax-pef"
    )

    fun isRawFilenameOrMime(displayName: String?, mimeType: String?): Boolean {
        val ext = displayName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext in RAW_EXTENSIONS) return true
        val mime = mimeType?.lowercase().orEmpty()
        return RAW_MIME_HINTS.any { mime.contains(it) } || mime.contains("dng")
    }

    /**
     * Classifies a file from header magic bytes + filename extension before full decode.
     */
    fun detectFormatFromHeader(bytes: ByteArray, displayName: String? = null): RawFormat {
        val ext = displayName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (bytes.size >= 16) {
            // Fujifilm RAF magic "FUJIFILMCCD-RAW "
            if (String(bytes, 0, 15, Charsets.US_ASCII) == "FUJIFILMCCD-RAW") {
                return RawFormat.RAF
            }
            // Canon CR3 ISO-BMFF ftypcrx
            if (bytes.size >= 12 &&
                bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
                bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte() &&
                bytes[8] == 'c'.code.toByte() && bytes[9] == 'r'.code.toByte() &&
                bytes[10] == 'x'.code.toByte()
            ) {
                return RawFormat.CR3
            }
            // Olympus ORF "IIRO" or "IIRS"
            if (bytes[0] == 0x49.toByte() && bytes[1] == 0x49.toByte() &&
                bytes[2] == 0x52.toByte() && (bytes[3] == 0x4F.toByte() || bytes[3] == 0x53.toByte())
            ) {
                return RawFormat.ORF
            }
            // Panasonic RW2 "II\x55\x00"
            if (bytes[0] == 0x49.toByte() && bytes[1] == 0x49.toByte() &&
                (bytes[2].toInt() and 0xFF) == 0x55 && bytes[3] == 0x00.toByte()
            ) {
                return RawFormat.RW2
            }
            // Canon CR2 TIFF + "CR" at offset 8
            if ((bytes[0] == 0x49.toByte() && bytes[1] == 0x49.toByte() ||
                    bytes[0] == 0x4D.toByte() && bytes[1] == 0x4D.toByte()) &&
                bytes[8] == 'C'.code.toByte() && bytes[9] == 'R'.code.toByte()
            ) {
                return RawFormat.CR2
            }
        }

        // Standard TIFF-based formats: inspect DNG tags first
        val isTiffHeader = bytes.size >= 8 &&
            ((bytes[0] == 0x49.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 42.toByte() && bytes[3] == 0.toByte()) ||
                (bytes[0] == 0x4D.toByte() && bytes[1] == 0x4D.toByte() && bytes[2] == 0.toByte() && bytes[3] == 42.toByte()))

        if (isTiffHeader) {
            // If DNG inspection finds valid CFA/LinearRaw DNG structure, treat as DNG
            val dngCheck = runCatching { DngBinaryDecoderBackend.inspect(bytes) }.getOrNull()
            if (dngCheck != null && dngCheck.metadata != null && ext in setOf("", "dng", "tif", "tiff")) {
                return dngCheck.format
            }
        }

        return when (ext) {
            "dng" -> RawFormat.DNG_BAYER
            "cr2" -> RawFormat.CR2
            "cr3" -> RawFormat.CR3
            "nef" -> RawFormat.NEF
            "arw" -> RawFormat.ARW
            "raf" -> RawFormat.RAF
            "orf" -> RawFormat.ORF
            "rw2" -> RawFormat.RW2
            "pef" -> RawFormat.PEF
            else -> RawFormat.UNSUPPORTED
        }
    }

    /**
     * Produces a transparent compatibility report for any RAW/DNG byte array.
     */
    fun analyzeCompatibility(bytes: ByteArray, displayName: String? = null): RawCompatibilityReport {
        val detected = detectFormatFromHeader(bytes, displayName)
        if (detected == RawFormat.DNG_BAYER || detected == RawFormat.DNG_LINEAR) {
            return DngBinaryDecoderBackend.inspect(bytes)
        }
        if (detected == RawFormat.UNSUPPORTED) {
            return RawCompatibilityReport(
                isRawFile = false,
                isDecodable = false,
                format = RawFormat.UNSUPPORTED,
                compression = RawCompressionType.UNKNOWN,
                summaryPt = "Formato de arquivo não reconhecido como RAW/DNG suportado.",
                unsupportedReasonPt = "O arquivo selecionado não possui assinatura RAW/DNG válida."
            )
        }
        val reason = if (!NativeLibRawBackend.isNativeLibRawAvailable) {
            "${detected.labelPt} detectado, porém este build foi compilado sem o módulo nativo LibRaw (NDK). " +
                "Converta para Adobe DNG (.dng) ou compile com o backend NDK LibRaw para revelação RAW completa. " +
                "O PH Studio não simula edição RAW a partir de prévia JPEG embutida."
        } else {
            "${detected.labelPt} não pôde ser decodificado."
        }
        return RawCompatibilityReport(
            isRawFile = true,
            isDecodable = false,
            format = detected,
            compression = RawCompressionType.PROPRIETARY_UNSUPPORTED,
            summaryPt = "${detected.labelPt} (requer backend nativo LibRaw)",
            unsupportedReasonPt = reason
        )
    }

    suspend fun inspectUri(context: Context, uri: Uri, displayName: String? = null): RawCompatibilityReport =
        withContext(Dispatchers.IO) {
            coroutineContext.ensureActive()
            val bytes = readBoundedUriBytes(context, uri)
            analyzeCompatibility(bytes, displayName)
        }

    /**
     * Extracts ONLY the embedded JPEG thumbnail for fast gallery grid display.
     * NEVER used as the source for RAW development or RAW export.
     */
    suspend fun extractEmbeddedThumbnailOnly(context: Context, uri: Uri): ByteArray? =
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = readBoundedUriBytes(context, uri)
                DngBinaryDecoderBackend.extractEmbeddedPreviewOnly(bytes)
            }.getOrNull()
        }

    /**
     * Decodes ONLY the embedded JPEG thumbnail into a scaled Bitmap for quick library browsing or
     * temporary loading state — NEVER used as the input for RAW development or export.
     */
    suspend fun extractEmbeddedThumbnailBitmapOnly(
        context: Context,
        uri: Uri,
        maxLongEdge: Int = 480
    ): Bitmap? = withContext(Dispatchers.IO) {
        val jpegBytes = extractEmbeddedThumbnailOnly(context, uri) ?: return@withContext null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
            val longEdge = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (longEdge / (sample * 2) >= maxLongEdge) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)
        }.getOrNull()
    }

    /**
     * Decodes full-resolution RAW sensor samples from a URI on a background dispatcher.
     */
    suspend fun decodeFromUri(
        context: Context,
        uri: Uri,
        displayName: String? = null,
        availableHeapOverride: Long? = null
    ): RawDecodedFrame = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val bytes = readBoundedUriBytes(context, uri)
        decodeFromBytes(
            bytes = bytes,
            displayName = displayName,
            availableHeapOverride = availableHeapOverride,
            checkCancellation = { coroutineContext.ensureActive() }
        )
    }

    fun decodeFromBytes(
        bytes: ByteArray,
        displayName: String? = null,
        availableHeapOverride: Long? = null,
        checkCancellation: () -> Unit = {}
    ): RawDecodedFrame {
        checkCancellation()
        val report = analyzeCompatibility(bytes, displayName)
        if (!report.isDecodable) {
            throw UnsupportedRawFormatException(
                format = report.format,
                compression = report.compression,
                message = report.unsupportedReasonPt ?: report.summaryPt
            )
        }
        return DngBinaryDecoderBackend.decode(
            bytes = bytes,
            availableHeapOverride = availableHeapOverride,
            checkCancellation = checkCancellation
        )
    }

    fun readBoundedUriBytes(context: Context, uri: Uri): ByteArray {
        val stream = ImageDecoderUtil.openStream(context, uri)
            ?: throw RawDecodeException("Não foi possível abrir o arquivo RAW original.")
        return stream.use { readBoundedStream(it, RawMemoryEstimator.MAX_RAW_FILE_BYTES) }
    }

    fun readBoundedFileBytes(file: File): ByteArray {
        if (!file.exists() || !file.canRead()) {
            throw RawDecodeException("Arquivo RAW não encontrado ou inacessível.")
        }
        if (file.length() > RawMemoryEstimator.MAX_RAW_FILE_BYTES) {
            throw RawDecodeException("Arquivo RAW excede o limite de segurança de ${RawMemoryEstimator.MAX_RAW_FILE_BYTES / (1024 * 1024)} MB.")
        }
        return file.readBytes()
    }

    private fun readBoundedStream(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw RawDecodeException("Arquivo RAW excede o limite de segurança de ${maxBytes / (1024 * 1024)} MB.")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }
}
