package com.example.hdr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.example.domain.model.GainMapMetadata
import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrImageMetadata
import com.example.domain.model.HdrSourceKind
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.max

/**
 * Decoded Ultra HDR JPEG containing the SDR primary rendition, aligned gain map, and verified metadata.
 */
data class DecodedUltraHdrImage(
    val sdrBitmap: Bitmap,
    val gainMap: DecodedGainMap,
    val metadata: HdrImageMetadata
)

/**
 * Self-contained, genuine Android Ultra HDR v1.0 / ISO 21496-1 JPEG codec for PH Studio 1.7.
 *
 * Detection & parsing are performed strictly from binary JPEG structure (APP1 XMP `hdrgm:` +
 * `Container:Directory`, APP2 `MPF\0` Multi-Picture Format directory, APP2 `ICC_PROFILE`, and
 * concatenated secondary Gain Map JPEG)—NEVER inferred from file extension!
 *
 * Works deterministically across all Android APIs (API 24–36) and Robolectric JVM tests, while
 * remaining fully compliant with Android 14+ native `BitmapFactory` / `Gainmap` decoders.
 */
object UltraHdrCodec {

    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
    private const val MAX_GAIN_MAP_JPEG_BYTES = 16 * 1024 * 1024 // 16 MB safety bound

    /**
     * Inspects raw JPEG bytes to determine truthful HDR / Ultra HDR / embedded ICC metadata.
     * Ordinary JPEGs return `isUltraHdr = false`, `hasGainMap = false`, `sourceKind = SDR_STANDARD`
     * (or `WIDE_GAMUT_SDR` if an embedded wide-gamut ICC profile is present).
     */
    fun inspectJpegBytes(jpegBytes: ByteArray): HdrImageMetadata {
        if (!isJpeg(jpegBytes)) {
            return HdrImageMetadata(
                sourceKind = HdrSourceKind.SDR_STANDARD,
                diagnosticNotePt = "Arquivo não é JPEG padrão."
            )
        }

        // 1. Inspect embedded ICC profile (APP2 ICC_PROFILE)
        var detectedSpace = HdrColorSpace.SRGB
        var iccName: String? = null
        var iccSupported = true
        val iccBytes = IccProfileManager.extractIccFromJpeg(jpegBytes)
        if (iccBytes != null) {
            runCatching { IccProfileManager.parseAndValidate(iccBytes) }
                .onSuccess { parsed ->
                    iccName = parsed.description
                    detectedSpace = parsed.inferredSpace ?: HdrColorSpace.SRGB
                    iccSupported = true
                }
                .onFailure {
                    iccName = "Perfil ICC não suportado"
                    iccSupported = false
                }
        }

        // 2. Inspect Ultra HDR structure: primary XMP Container:Directory + secondary Gain Map JPEG
        val primaryEnd = findPrimaryJpegEndOffset(jpegBytes)
        val primaryXmp = extractXmpStrings(jpegBytes, 0, primaryEnd)
        val secondaryOffset = locateSecondaryGainMapOffset(jpegBytes, primaryEnd, primaryXmp)

        if (secondaryOffset != null && secondaryOffset < jpegBytes.size - 4) {
            val secondaryLen = jpegBytes.size - secondaryOffset
            if (secondaryLen <= MAX_GAIN_MAP_JPEG_BYTES && isJpegAt(jpegBytes, secondaryOffset)) {
                val secondaryXmp = extractXmpStrings(jpegBytes, secondaryOffset, jpegBytes.size)
                val parsedMeta = parseGainMapXmpMetadata(secondaryXmp + primaryXmp)
                if (parsedMeta != null && parsedMeta.isValid()) {
                    return HdrImageMetadata(
                        sourceKind = HdrSourceKind.ULTRA_HDR_GAIN_MAP,
                        isUltraHdr = true,
                        hasGainMap = true,
                        gainMapMetadata = parsedMeta,
                        detectedColorSpace = detectedSpace,
                        embeddedIccProfileName = iccName,
                        embeddedIccSupported = iccSupported,
                        bitDepthPerChannel = 8,
                        estimatedHeadroomStops = parsedMeta.maxHeadroomStops,
                        diagnosticNotePt = String.format(
                            Locale.US,
                            "JPEG Ultra HDR verificado (gain map +%.2f EV).",
                            parsedMeta.maxHeadroomStops
                        )
                    )
                }
            }
        }

        val kind = if (detectedSpace.isWideGamut) HdrSourceKind.WIDE_GAMUT_SDR else HdrSourceKind.SDR_STANDARD
        return HdrImageMetadata(
            sourceKind = kind,
            isUltraHdr = false,
            hasGainMap = false,
            gainMapMetadata = null,
            detectedColorSpace = detectedSpace,
            embeddedIccProfileName = iccName,
            embeddedIccSupported = iccSupported,
            bitDepthPerChannel = 8,
            estimatedHeadroomStops = 0f,
            diagnosticNotePt = if (detectedSpace.isWideGamut) {
                "JPEG SDR com perfil de ampla gama (${detectedSpace.labelPt})."
            } else {
                "JPEG SDR padrão (sem gain map Ultra HDR)."
            }
        )
    }

    /**
     * Decodes a genuine Ultra HDR JPEG into `(sdrBitmap, gainMap, metadata)`, synchronizing
     * EXIF orientation between primary SDR image and gain map so they align pixel-for-pixel.
     * Returns `null` if the file is NOT a valid Ultra HDR JPEG or if metadata/gain map is corrupt.
     */
    fun decodeUltraHdrJpeg(
        jpegBytes: ByteArray,
        maxLongEdge: Int? = null
    ): DecodedUltraHdrImage? {
        val meta = inspectJpegBytes(jpegBytes)
        if (!meta.isUltraHdr || meta.gainMapMetadata == null) return null

        val primaryEnd = findPrimaryJpegEndOffset(jpegBytes)
        val primaryXmp = extractXmpStrings(jpegBytes, 0, primaryEnd)
        val secondaryOffset = locateSecondaryGainMapOffset(jpegBytes, primaryEnd, primaryXmp) ?: return null
        val secondaryLen = jpegBytes.size - secondaryOffset
        if (secondaryLen < 4 || secondaryLen > MAX_GAIN_MAP_JPEG_BYTES || !isJpegAt(jpegBytes, secondaryOffset)) {
            return null
        }

        // Decode EXIF orientation from primary JPEG
        val exifOrientation = runCatching {
            ExifInterface(ByteArrayInputStream(jpegBytes, 0, primaryEnd))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        // Decode primary SDR bitmap with optional safe downsampling
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, primaryEnd, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var inSample = 1
        if (maxLongEdge != null && maxLongEdge > 0) {
            val maxDim = max(bounds.outWidth, bounds.outHeight)
            while (maxDim / inSample > maxLongEdge) {
                inSample *= 2
            }
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = inSample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }
        val rawPrimary = BitmapFactory.decodeByteArray(jpegBytes, 0, primaryEnd, decodeOpts) ?: return null
        val orientedPrimary = try {
            applyExifOrientation(rawPrimary, exifOrientation)
        } catch (failure: Throwable) {
            rawPrimary.recycle()
            throw failure
        }
        if (orientedPrimary !== rawPrimary) rawPrimary.recycle()
        var primaryTransferred = false
        try {
            val gmBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpegBytes, secondaryOffset, secondaryLen, gmBounds)
            if (gmBounds.outWidth <= 0 || gmBounds.outHeight <= 0) return null
            val gmOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                if (maxLongEdge != null && maxLongEdge > 0) {
                    while (max(gmBounds.outWidth, gmBounds.outHeight) / inSampleSize.coerceAtLeast(1) > maxLongEdge) {
                        inSampleSize = inSampleSize.coerceAtLeast(1) * 2
                    }
                }
            }
            val rawGm = BitmapFactory.decodeByteArray(jpegBytes, secondaryOffset, secondaryLen, gmOpts) ?: return null
            val orientedGm = try {
                applyExifOrientation(rawGm, exifOrientation)
            } catch (failure: Throwable) {
                rawGm.recycle()
                throw failure
            }
            if (orientedGm !== rawGm) rawGm.recycle()
            val gainMap = try {
                runCatching { DecodedGainMap.fromBitmap(orientedGm, meta.gainMapMetadata) }.getOrNull() ?: return null
            } finally {
                orientedGm.recycle()
            }
            primaryTransferred = true
            return DecodedUltraHdrImage(orientedPrimary, gainMap, meta.copy(gainMapMetadata = gainMap.metadata))
        } finally {
            if (!primaryTransferred) orientedPrimary.recycle()
        }
    }

    /**
     * Encodes a genuine Android Ultra HDR v1.0 JPEG containing:
     * 1. Primary SDR JPEG (with optional APP2 ICC profile, APP1 XMP `Container:Directory` + `hdrgm:Version="1.0"`,
     *    and APP2 `MPF\0` Multi-Picture Format directory pointing to exact secondary offset & length).
     * 2. Secondary Gain Map JPEG (carrying APP1 XMP `hdrgm:` parameters matching [gainMap.metadata]).
     */
    fun encodeUltraHdrJpeg(
        sdrBitmap: Bitmap,
        gainMap: DecodedGainMap,
        quality: Int = 94,
        iccProfile: ByteArray? = null
    ): ByteArray {
        val rawPrimaryStream = ByteArrayOutputStream()
        sdrBitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(60, 100), rawPrimaryStream)
        return encodeUltraHdrFromPrimaryJpeg(
            primaryJpegInput = rawPrimaryStream.toByteArray(),
            gainMap = gainMap,
            gainMapQuality = quality.coerceIn(85, 98),
            iccProfile = iccProfile
        )
    }

    /**
     * Packages an already-compressed primary SDR JPEG (e.g. one that already has EXIF tags written)
     * together with a freshly generated [gainMap] into a valid Android Ultra HDR v1.0 JPEG.
     */
    fun encodeUltraHdrFromPrimaryJpeg(
        primaryJpegInput: ByteArray,
        gainMap: DecodedGainMap,
        gainMapQuality: Int = 92,
        iccProfile: ByteArray? = null
    ): ByteArray {
        require(gainMap.metadata.isValid()) { "Metadados de gain map inválidos para exportação Ultra HDR." }

        // 1. Compress secondary Gain Map JPEG and inject hdrgm XMP metadata
        val gmBmp = gainMap.toGainMapBitmap()
        val rawGmStream = ByteArrayOutputStream()
        gmBmp.compress(Bitmap.CompressFormat.JPEG, gainMapQuality.coerceIn(85, 98), rawGmStream)
        gmBmp.recycle()
        val gmXmp = buildGainMapSecondaryXmp(gainMap.metadata)
        val secondaryJpeg = injectApp1XmpAfterSoi(rawGmStream.toByteArray(), gmXmp)

        // 2. Start from provided primary SDR JPEG (preserving any EXIF APP1 already present)
        var primaryJpeg = primaryJpegInput

        // Optional ICC profile on primary JPEG (e.g., Display P3 or sRGB)
        if (iccProfile != null && iccProfile.size >= IccProfileManager.MIN_ICC_HEADER_BYTES) {
            primaryJpeg = IccProfileManager.embedIccInJpeg(primaryJpeg, iccProfile)
        }

        // 3. Inject Primary Container XMP declaring Primary + GainMap with exact secondary byte length
        val primaryXmp = buildPrimaryContainerXmp(secondaryJpeg.size)
        primaryJpeg = injectApp1XmpAfterSoi(primaryJpeg, primaryXmp)

        // 4. Inject APP2 MPF directory pointing to exact secondary JPEG offset & length
        val primaryWithMpf = injectMpfSegment(primaryJpeg, secondaryJpeg.size)

        // 5. Concatenate primary + secondary into single Ultra HDR JPEG
        val out = ByteArrayOutputStream(primaryWithMpf.size + secondaryJpeg.size)
        out.write(primaryWithMpf)
        out.write(secondaryJpeg)
        return out.toByteArray()
    }

    /**
     * Post-export verification confirming that generated Ultra HDR bytes parse back cleanly
     * with a valid gain map and valid metadata.
     */
    fun verifyUltraHdrBytes(bytes: ByteArray): Boolean {
        val meta = inspectJpegBytes(bytes)
        if (!meta.isUltraHdr || !meta.hasGainMap) return false
        val gmMeta = meta.gainMapMetadata ?: return false
        if (!gmMeta.isValid()) return false
        val primaryEnd = findPrimaryJpegEndOffset(bytes)
        val xmp = extractXmpStrings(bytes, 0, primaryEnd)
        val secOff = locateSecondaryGainMapOffset(bytes, primaryEnd, xmp) ?: return false
        return secOff in primaryEnd until (bytes.size - 4) && isJpegAt(bytes, secOff)
    }

    // =========================================================================
    // XMP & MPF PARSING / GENERATION HELPERS
    // =========================================================================

    /** Writes only small metadata segments in memory. The primary and gain JPEG stay on disk. */
    internal fun writeContainer(
        primary: File, gain: File, metadata: GainMapMetadata, output: File, icc: ByteArray?,
        checkCancellation: () -> Unit
    ) {
        require(metadata.isValid() && !metadata.baseRenditionIsHdr)
        val soi = byteArrayOf(0xff.toByte(), 0xd8.toByte())
        fun isoSegment(payload: ByteArray): ByteArray {
            val name = "urn:iso:std:iso:ts:21496:-1\u0000".toByteArray(Charsets.US_ASCII)
            return ByteArrayOutputStream().also { bytes ->
                DataOutputStream(bytes).apply {
                    writeShort(0xffe2)
                    writeShort(2 + name.size + payload.size)
                    write(name)
                    write(payload)
                }
            }.toByteArray()
        }
        val fields = ByteArrayOutputStream()
        DataOutputStream(fields).use { data ->
            data.writeInt(0) // Version zero, minimum and writer
            data.writeByte(if (metadata.isMultiChannel) 0xc0 else 0x40)
            fun fraction(value: Float) {
                val n = kotlin.math.round(value.toDouble() * 1_000_000)
                require(n >= Int.MIN_VALUE && n <= Int.MAX_VALUE)
                data.writeInt(n.toInt())
                data.writeInt(1_000_000)
            }
            fraction(metadata.hdrCapacityMin)
            fraction(metadata.hdrCapacityMax)
            val channels = listOf(
                listOf(metadata.gainMapMinR, metadata.gainMapMaxR, metadata.gammaR, metadata.offsetSdrR, metadata.offsetHdrR),
                listOf(metadata.gainMapMinG, metadata.gainMapMaxG, metadata.gammaG, metadata.offsetSdrG, metadata.offsetHdrG),
                listOf(metadata.gainMapMinB, metadata.gainMapMaxB, metadata.gammaB, metadata.offsetSdrB, metadata.offsetHdrB)
            )
            channels.take(if (metadata.isMultiChannel) 3 else 1).forEach { it.forEach(::fraction) }
        }
        val gainHeader = injectApp1XmpAfterSoi(soi, buildGainMapSecondaryXmp(metadata)) + isoSegment(fields.toByteArray())
        val gainSize = Math.toIntExact(gain.length() - 2 + gainHeader.size)
        require(gainSize in 4..MAX_GAIN_MAP_JPEG_BYTES)
        var primaryHeader = injectApp1XmpAfterSoi(soi, buildPrimaryContainerXmp(gainSize))
        if (icc != null) primaryHeader = IccProfileManager.embedIccInJpeg(primaryHeader, icc)
        primaryHeader += isoSegment(ByteArray(4))
        // Android may already have attached an ICC profile. Replace its chunks as one set.
        val omitted = ArrayList<LongRange>()
        if (icc != null) RandomAccessFile(primary, "r").use { raf ->
            require(raf.readUnsignedShort() == 0xffd8)
            while (true) {
                val start = raf.filePointer
                require(raf.readUnsignedByte() == 0xff)
                var marker = raf.readUnsignedByte()
                while (marker == 0xff) marker = raf.readUnsignedByte()
                if (marker == 0xda || marker == 0xd9) break
                val length = raf.readUnsignedShort()
                val end = raf.filePointer + length - 2
                require(length >= 2 && end <= raf.length())
                if (marker == 0xe2 && length >= 16) {
                    val tag = ByteArray(12)
                    raf.readFully(tag)
                    if (tag.contentEquals("ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII))) omitted += start until end
                }
                raf.seek(end)
            }
        }
        val primaryTail = Math.toIntExact(primary.length() - 2 - omitted.sumOf { it.last - it.first + 1 })
        primaryHeader = injectMpfSegment(primaryHeader, gainSize, primaryTail)
        output.outputStream().buffered().use { out ->
            val transfer = ByteArray(65536)
            fun appendJpeg(file: File, header: ByteArray, skip: List<LongRange> = emptyList()) {
                DataInputStream(file.inputStream().buffered()).use { input ->
                    require(input.readUnsignedShort() == 0xffd8)
                    out.write(header)
                    var position = 2L
                    fun copyTo(end: Long) {
                        while (position < end) {
                            checkCancellation()
                            val count = minOf(transfer.size.toLong(), end - position).toInt()
                            input.readFully(transfer, 0, count)
                            out.write(transfer, 0, count)
                            position += count
                        }
                    }
                    for (range in skip) {
                        copyTo(range.first)
                        val count = Math.toIntExact(range.last - range.first + 1)
                        require(input.skipBytes(count) == count)
                        position += count
                    }
                    copyTo(file.length())
                }
            }
            appendJpeg(primary, primaryHeader, omitted)
            appendJpeg(gain, gainHeader)
        }
        RandomAccessFile(output, "r").use { raf ->
            val split = primaryHeader.size.toLong() + primaryTail
            require(raf.length() == split + gainSize)
            raf.seek(split - 2)
            require(raf.readInt() == 0xffd9ffd8.toInt())
            raf.seek(raf.length() - 2)
            require(raf.readUnsignedShort() == 0xffd9)
        }
    }

    private fun buildPrimaryContainerXmp(gainMapLengthBytes: Int): String = """
        <x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="PH Studio 1.7 Ultra HDR">
         <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
          <rdf:Description rdf:about=""
            xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
            xmlns:Container="http://ns.google.com/photos/1.0/container/"
            xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
            hdrgm:Version="1.0">
           <Container:Directory>
            <rdf:Seq>
             <rdf:li rdf:parseType="Resource">
              <Container:Item
                Item:Semantic="Primary"
                Item:Mime="image/jpeg"/>
             </rdf:li>
             <rdf:li rdf:parseType="Resource">
              <Container:Item
                Item:Semantic="GainMap"
                Item:Mime="image/jpeg"
                Item:Length="$gainMapLengthBytes"/>
             </rdf:li>
            </rdf:Seq>
           </Container:Directory>
          </rdf:Description>
         </rdf:RDF>
        </x:xmpmeta>
    """.trimIndent()

    private fun buildGainMapSecondaryXmp(m: GainMapMetadata): String {
        fun fmt(v: Float): String = String.format(Locale.US, "%.6f", v)
        return if (!m.isMultiChannel) {
            """
            <x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="PH Studio 1.7 Ultra HDR">
             <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
              <rdf:Description rdf:about=""
                xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
                hdrgm:Version="${m.version}"
                hdrgm:GainMapMin="${fmt(m.gainMapMinR)}"
                hdrgm:GainMapMax="${fmt(m.gainMapMaxR)}"
                hdrgm:Gamma="${fmt(m.gammaR)}"
                hdrgm:OffsetSDR="${fmt(m.offsetSdrR)}"
                hdrgm:OffsetHDR="${fmt(m.offsetHdrR)}"
                hdrgm:HDRCapacityMin="${fmt(m.hdrCapacityMin)}"
                hdrgm:HDRCapacityMax="${fmt(m.hdrCapacityMax)}"
                hdrgm:BaseRenditionIsHDR="${if (m.baseRenditionIsHdr) "True" else "False"}"/>
             </rdf:RDF>
            </x:xmpmeta>
            """.trimIndent()
        } else {
            """
            <x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="PH Studio 1.7 Ultra HDR">
             <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
              <rdf:Description rdf:about=""
                xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
                hdrgm:Version="${m.version}"
                hdrgm:HDRCapacityMin="${fmt(m.hdrCapacityMin)}"
                hdrgm:HDRCapacityMax="${fmt(m.hdrCapacityMax)}"
                hdrgm:BaseRenditionIsHDR="${if (m.baseRenditionIsHdr) "True" else "False"}">
               <hdrgm:GainMapMin><rdf:Seq><rdf:li>${fmt(m.gainMapMinR)}</rdf:li><rdf:li>${fmt(m.gainMapMinG)}</rdf:li><rdf:li>${fmt(m.gainMapMinB)}</rdf:li></rdf:Seq></hdrgm:GainMapMin>
               <hdrgm:GainMapMax><rdf:Seq><rdf:li>${fmt(m.gainMapMaxR)}</rdf:li><rdf:li>${fmt(m.gainMapMaxG)}</rdf:li><rdf:li>${fmt(m.gainMapMaxB)}</rdf:li></rdf:Seq></hdrgm:GainMapMax>
               <hdrgm:Gamma><rdf:Seq><rdf:li>${fmt(m.gammaR)}</rdf:li><rdf:li>${fmt(m.gammaG)}</rdf:li><rdf:li>${fmt(m.gammaB)}</rdf:li></rdf:Seq></hdrgm:Gamma>
               <hdrgm:OffsetSDR><rdf:Seq><rdf:li>${fmt(m.offsetSdrR)}</rdf:li><rdf:li>${fmt(m.offsetSdrG)}</rdf:li><rdf:li>${fmt(m.offsetSdrB)}</rdf:li></rdf:Seq></hdrgm:OffsetSDR>
               <hdrgm:OffsetHDR><rdf:Seq><rdf:li>${fmt(m.offsetHdrR)}</rdf:li><rdf:li>${fmt(m.offsetHdrG)}</rdf:li><rdf:li>${fmt(m.offsetHdrB)}</rdf:li></rdf:Seq></hdrgm:OffsetHDR>
              </rdf:Description>
             </rdf:RDF>
            </x:xmpmeta>
            """.trimIndent()
        }
    }

    private fun parseGainMapXmpMetadata(xmpBlocks: List<String>): GainMapMetadata? {
        val combined = xmpBlocks.joinToString("\n")
        if (!combined.contains("hdr-gain-map", ignoreCase = true) && !combined.contains("hdrgm:")) {
            return null
        }

        val gainMax = parseTripleOrScalar(combined, "GainMapMax") ?: return null
        val gainMin = parseTripleOrScalar(combined, "GainMapMin") ?: floatArrayOf(0f, 0f, 0f)
        val gamma = parseTripleOrScalar(combined, "Gamma") ?: floatArrayOf(1f, 1f, 1f)
        val offSdr = parseTripleOrScalar(combined, "OffsetSDR") ?: floatArrayOf(1f / 64f, 1f / 64f, 1f / 64f)
        val offHdr = parseTripleOrScalar(combined, "OffsetHDR") ?: floatArrayOf(1f / 64f, 1f / 64f, 1f / 64f)
        val capMin = parseScalarAttr(combined, "HDRCapacityMin") ?: 0f
        val capMax = parseScalarAttr(combined, "HDRCapacityMax") ?: maxOf(gainMax[0], gainMax[1], gainMax[2])
        val baseHdr = Regex("""hdrgm:BaseRenditionIsHDR\s*=\s*"([^"]+)"""").find(combined)?.groupValues?.get(1)
            ?.equals("true", ignoreCase = true) ?: false
        val version = Regex("""hdrgm:Version\s*=\s*"([^"]+)"""").find(combined)?.groupValues?.get(1) ?: "1.0"
        val isMulti = (gainMax[0] != gainMax[1] || gainMax[0] != gainMax[2] ||
            gainMin[0] != gainMin[1] || gainMin[0] != gainMin[2])

        val meta = GainMapMetadata(
            version = version,
            gainMapMinR = gainMin[0], gainMapMinG = gainMin[1], gainMapMinB = gainMin[2],
            gainMapMaxR = gainMax[0], gainMapMaxG = gainMax[1], gainMapMaxB = gainMax[2],
            gammaR = gamma[0], gammaG = gamma[1], gammaB = gamma[2],
            offsetSdrR = offSdr[0], offsetSdrG = offSdr[1], offsetSdrB = offSdr[2],
            offsetHdrR = offHdr[0], offsetHdrG = offHdr[1], offsetHdrB = offHdr[2],
            hdrCapacityMin = capMin,
            hdrCapacityMax = capMax,
            baseRenditionIsHdr = baseHdr,
            isMultiChannel = isMulti
        )
        return if (meta.isValid()) meta else null
    }

    private fun parseScalarAttr(xmp: String, name: String): Float? {
        val attrMatch = Regex("""hdrgm:$name\s*=\s*"([^"]+)"""").find(xmp)
        if (attrMatch != null) return attrMatch.groupValues[1].trim().toFloatOrNull()
        val elemMatch = Regex("""<hdrgm:$name>\s*([^<]+?)\s*</hdrgm:$name>""").find(xmp)
        return elemMatch?.groupValues?.get(1)?.trim()?.toFloatOrNull()
    }

    private fun parseTripleOrScalar(xmp: String, name: String): FloatArray? {
        // First check <hdrgm:Name><rdf:Seq><rdf:li>...</rdf:li>...</rdf:Seq></hdrgm:Name>
        val seqRegex = Regex("""<hdrgm:$name>([\s\S]*?)</hdrgm:$name>""")
        val seqMatch = seqRegex.find(xmp)
        if (seqMatch != null) {
            val body = seqMatch.groupValues[1]
            val items = Regex("""<rdf:li>\s*([^<]+?)\s*</rdf:li>""").findAll(body)
                .mapNotNull { it.groupValues[1].trim().toFloatOrNull() }
                .toList()
            if (items.size >= 3) return floatArrayOf(items[0], items[1], items[2])
            if (items.size == 1) return floatArrayOf(items[0], items[0], items[0])
        }
        val scalar = parseScalarAttr(xmp, name) ?: return null
        return floatArrayOf(scalar, scalar, scalar)
    }

    private fun injectApp1XmpAfterSoi(jpeg: ByteArray, xmpXml: String): ByteArray {
        val xmpBytes = XMP_HEADER.toByteArray(Charsets.US_ASCII) + xmpXml.toByteArray(Charsets.UTF_8)
        val segLen = 2 + xmpBytes.size
        require(segLen <= 65535) { "XMP payload exceeds JPEG APP1 limit" }
        val out = ByteArrayOutputStream(jpeg.size + segLen + 2)
        out.write(jpeg, 0, 2) // SOI
        out.write(0xFF)
        out.write(0xE1)
        out.write((segLen ushr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write(xmpBytes)
        out.write(jpeg, 2, jpeg.size - 2)
        return out.toByteArray()
    }

    /**
     * Injects a spec-compliant APP2 `MPF\0` (Multi-Picture Format) header into the primary JPEG
     * so Android 14+ / Ultra HDR decoders can seek directly to the secondary Gain Map JPEG.
     */
    private fun injectMpfSegment(primaryJpeg: ByteArray, secondaryLength: Int, tailBytes: Int = 0): ByteArray {
        // Insert right after APP0/APP1 segments
        var insertAt = 2
        var pos = 2
        while (pos + 4 <= primaryJpeg.size && (primaryJpeg[pos].toInt() and 0xFF) == 0xFF) {
            val marker = primaryJpeg[pos + 1].toInt() and 0xFF
            if (marker != 0xE0 && marker != 0xE1 && marker != 0xE2) break
            val segLen = ((primaryJpeg[pos + 2].toInt() and 0xFF) shl 8) or (primaryJpeg[pos + 3].toInt() and 0xFF)
            if (segLen < 2 || pos + 2 + segLen > primaryJpeg.size) break
            pos += 2 + segLen
            insertAt = pos
        }

        // Fixed 92-byte MPF payload: "MPF\0" (4) + Big-Endian TIFF header (8) + IFD0 (2 + 3*12 + 4 = 42) + 2 MPEntries (32) = 86 bytes
        val mpfPayloadSize = 4 + 8 + 2 + 3 * 12 + 4 + 2 * 16 // 86 bytes
        val mpfSegmentTotalBytes = 2 + 2 + mpfPayloadSize    // 90 bytes
        val finalPrimarySize = Math.addExact(primaryJpeg.size + mpfSegmentTotalBytes, tailBytes)
        // MPF secondary offset is relative to the MP Endian field (which starts at insertAt + 8)
        val mpEndianAbsoluteOffset = insertAt + 8
        val secondaryRelativeOffset = finalPrimarySize - mpEndianAbsoluteOffset

        val mpf = ByteBuffer.allocate(mpfPayloadSize).order(ByteOrder.BIG_ENDIAN)
        mpf.put("MPF\u0000".toByteArray(Charsets.US_ASCII)) // 0..3
        // MP Header (offset 0 of TIFF space starts at byte 4)
        mpf.put('M'.code.toByte()); mpf.put('M'.code.toByte()) // Big-Endian
        mpf.putShort(42)
        mpf.putInt(8) // Offset to first IFD
        // MP Index IFD (3 tags)
        mpf.putShort(3)
        // Tag 0xB000: MPFVersion = "0100"
        mpf.putShort(0xB000.toShort()); mpf.putShort(7); mpf.putInt(4)
        mpf.put("0100".toByteArray(Charsets.US_ASCII))
        // Tag 0xB001: NumberOfImages = 2
        mpf.putShort(0xB001.toShort()); mpf.putShort(4); mpf.putInt(1); mpf.putInt(2)
        // Tag 0xB002: MPEntry (2 entries * 16 = 32 bytes), located at offset 8 + 2 + 36 + 4 = 50
        mpf.putShort(0xB002.toShort()); mpf.putShort(7); mpf.putInt(32); mpf.putInt(50)
        // Next IFD offset = 0
        mpf.putInt(0)
        // MPEntry 0 (Primary image): attribute = 0x030000 (Baseline MP Primary), size = finalPrimarySize, offset = 0
        mpf.putInt(0x00030000); mpf.putInt(finalPrimarySize); mpf.putInt(0); mpf.putShort(0); mpf.putShort(0)
        // MPEntry 1 (Gain Map image): attribute = 0x000000, size = secondaryLength, offset = secondaryRelativeOffset
        mpf.putInt(0x00000000); mpf.putInt(secondaryLength); mpf.putInt(secondaryRelativeOffset); mpf.putShort(0); mpf.putShort(0)

        val segLen = 2 + mpfPayloadSize
        val out = ByteArrayOutputStream(primaryJpeg.size + mpfSegmentTotalBytes)
        out.write(primaryJpeg, 0, insertAt)
        out.write(0xFF); out.write(0xE2)
        out.write((segLen ushr 8) and 0xFF); out.write(segLen and 0xFF)
        out.write(mpf.array())
        out.write(primaryJpeg, insertAt, primaryJpeg.size - insertAt)
        return out.toByteArray()
    }

    private fun extractXmpStrings(bytes: ByteArray, start: Int, end: Int): List<String> {
        val result = mutableListOf<String>()
        if (end - start < 4 || !isJpegAt(bytes, start)) return result
        var pos = start + 2
        while (pos + 4 <= end) {
            if ((bytes[pos].toInt() and 0xFF) != 0xFF) break
            while (pos < end && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= end) break
            val marker = bytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xD9 || marker == 0xDA) break
            if (marker == 0x01 || marker in 0xD0..0xD7) continue
            if (pos + 2 > end) break
            val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > end) break
            val payloadStart = pos + 2
            val payloadLen = segLen - 2
            if (marker == 0xE1 && payloadLen > XMP_HEADER.length && startsWithAscii(bytes, payloadStart, XMP_HEADER)) {
                val xml = String(bytes, payloadStart + XMP_HEADER.length, payloadLen - XMP_HEADER.length, Charsets.UTF_8)
                result.add(xml)
            }
            pos += segLen
        }
        return result
    }

    private fun findPrimaryJpegEndOffset(bytes: ByteArray): Int {
        if (bytes.size < 4 || !isJpeg(bytes)) return bytes.size
        var pos = 2
        while (pos + 2 <= bytes.size) {
            if ((bytes[pos].toInt() and 0xFF) != 0xFF) {
                pos++
                continue
            }
            while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= bytes.size) break
            val marker = bytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xD9) return pos // EOI of primary JPEG
            if (marker == 0x01 || marker in 0xD0..0xD7) continue
            if (marker == 0xDA) {
                // Scan entropy-coded data until unescaped 0xFF 0xD9 (EOI)
                while (pos + 1 < bytes.size) {
                    if ((bytes[pos].toInt() and 0xFF) == 0xFF) {
                        val next = bytes[pos + 1].toInt() and 0xFF
                        if (next == 0xD9) return pos + 2
                        if (next != 0x00 && next !in 0xD0..0xD7 && next != 0xFF) {
                            // Another marker (rare in baseline)
                            break
                        }
                    }
                    pos++
                }
                continue
            }
            if (pos + 2 > bytes.size) break
            val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > bytes.size) break
            pos += segLen
        }
        return bytes.size
    }

    private fun locateSecondaryGainMapOffset(
        bytes: ByteArray,
        primaryEnd: Int,
        primaryXmp: List<String>
    ): Int? {
        // Method 1: Container:Directory Item:Semantic="GainMap" Item:Length="N"
        val combined = primaryXmp.joinToString("\n")
        val itemRegex = Regex("""Item:Semantic\s*=\s*"GainMap"[\s\S]{0,160}?Item:Length\s*=\s*"(\d+)"""")
        val revRegex = Regex("""Item:Length\s*=\s*"(\d+)"[\s\S]{0,160}?Item:Semantic\s*=\s*"GainMap"""")
        val declaredLen = (itemRegex.find(combined)?.groupValues?.get(1)
            ?: revRegex.find(combined)?.groupValues?.get(1))?.toIntOrNull()
        if (declaredLen != null && declaredLen in 32..bytes.size) {
            val candidate = bytes.size - declaredLen
            if (candidate >= primaryEnd - 2 && isJpegAt(bytes, candidate)) {
                return candidate
            }
        }
        // Method 2: Concatenated JPEG right after primary EOI (when primary XMP references hdr-gain-map)
        if (primaryEnd < bytes.size - 4 && isJpegAt(bytes, primaryEnd) &&
            (combined.contains("hdr-gain-map", ignoreCase = true) || combined.contains("GainMap"))
        ) {
            return primaryEnd
        }
        return null
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(270f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }

    private fun isJpeg(bytes: ByteArray): Boolean = isJpegAt(bytes, 0)

    private fun isJpegAt(bytes: ByteArray, offset: Int): Boolean =
        offset >= 0 && offset + 3 < bytes.size &&
            (bytes[offset].toInt() and 0xFF) == 0xFF &&
            (bytes[offset + 1].toInt() and 0xFF) == 0xD8 &&
            (bytes[offset + 2].toInt() and 0xFF) == 0xFF

    private fun startsWithAscii(bytes: ByteArray, offset: Int, prefix: String): Boolean {
        if (offset + prefix.length > bytes.size) return false
        for (i in prefix.indices) {
            if ((bytes[offset + i].toInt() and 0xFF) != prefix[i].code) return false
        }
        return true
    }
}
