package com.example.restoration

import android.content.Context
import com.example.domain.model.CorruptedRestorationAssetException
import com.example.domain.model.MissingRestorationAssetException
import com.example.domain.model.NormalizedRect
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * High-precision 32-bit float reconstructed RGBA patch bound to a canonical normalized ROI.
 *
 * Storing the reconstructed ROI in 32-bit float preserves full scene-linear / 16-bit RAW dynamic
 * range without 8-bit quantization, and guarantees exact reproducible rendering across preview,
 * app restart, and full-resolution 8-bit / 16-bit PNG & TIFF export.
 */
class FloatRestorationPatch(
    val width: Int,
    val height: Int,
    val boundsNorm: NormalizedRect,
    val r: FloatArray,
    val g: FloatArray,
    val b: FloatArray,
    val alpha: FloatArray,
    val algorithmId: String = "ph_restoration_v1",
    val formatVersion: Int = FORMAT_VERSION
) {
    init {
        val n = width * height
        require(width > 0 && height > 0) { "Patch dimensions must be positive" }
        require(r.size == n && g.size == n && b.size == n && alpha.size == n) {
            "Patch channel buffer sizes must match width * height"
        }
    }

    /**
     * Bilinear samples the patch at canonical normalized coordinates `(nx, ny)`.
     * Writes `[r, g, b, alpha]` into [outRgba] and returns `true` if inside patch bounds with alpha > 0.
     */
    fun sampleCanonicalBilinear(nx: Float, ny: Float, outRgba: FloatArray): Boolean {
        if (nx < boundsNorm.left || nx > boundsNorm.right || ny < boundsNorm.top || ny > boundsNorm.bottom) {
            return false
        }
        val bw = boundsNorm.width
        val bh = boundsNorm.height
        if (bw <= 1e-6f || bh <= 1e-6f) return false

        val fx = ((nx - boundsNorm.left) / bw).coerceIn(0f, 1f) * (width - 1)
        val fy = ((ny - boundsNorm.top) / bh).coerceIn(0f, 1f) * (height - 1)
        val x0 = floor(fx).toInt().coerceIn(0, width - 1)
        val y0 = floor(fy).toInt().coerceIn(0, height - 1)
        val x1 = min(width - 1, x0 + 1)
        val y1 = min(height - 1, y0 + 1)
        val tx = fx - x0
        val ty = fy - y0
        val itx = 1f - tx
        val ity = 1f - ty

        val i00 = y0 * width + x0
        val i10 = y0 * width + x1
        val i01 = y1 * width + x0
        val i11 = y1 * width + x1

        val w00 = itx * ity
        val w10 = tx * ity
        val w01 = itx * ty
        val w11 = tx * ty

        val a = alpha[i00] * w00 + alpha[i10] * w10 + alpha[i01] * w01 + alpha[i11] * w11
        if (a <= 0.0005f) return false

        outRgba[0] = r[i00] * w00 + r[i10] * w10 + r[i01] * w01 + r[i11] * w11
        outRgba[1] = g[i00] * w00 + g[i10] * w10 + g[i01] * w01 + g[i11] * w11
        outRgba[2] = b[i00] * w00 + b[i10] * w10 + b[i01] * w01 + b[i11] * w11
        outRgba[3] = a.coerceIn(0f, 1f)
        return true
    }

    companion object {
        const val MAGIC_HEADER = 0x50485231 // "PHR1"
        const val FORMAT_VERSION = 1
    }
}

/**
 * Read-only resolver interface injected into [com.example.imageprocessing.ImageProcessingEngine]
 * so the processing engine remains cleanly decoupled from Android storage.
 */
interface RestorationAssetResolver {
    fun resolvePatch(assetId: String): FloatRestorationPatch?

    @Throws(MissingRestorationAssetException::class, CorruptedRestorationAssetException::class)
    fun resolvePatchStrict(assetId: String): FloatRestorationPatch
}

/**
 * Atomic, checksum-verified, offline persistent store for PH Studio 1.5 restoration patches.
 *
 * Storage layout: `context.filesDir/restoration_assets/<uuid>.phr`
 * Binary layout:
 * - Magic `PHR1` (4B) + Version (4B) + SHA-256 of payload (32B) + Zlib-compressed float payload
 *
 * Protected from temporary thumbnail cache clearing; supports explicit orphan pruning that
 * respects active projects, editing history, Undo/Redo, and saved versions.
 */
class RestorationAssetStore(
    context: Context,
    private val maxInMemoryEntries: Int = 20
) : RestorationAssetResolver {

    private val storageDir: File = File(context.filesDir, "restoration_assets").apply { mkdirs() }
    private val lock = Any()
    private val lruCache = object : LinkedHashMap<String, FloatRestorationPatch>(maxInMemoryEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatRestorationPatch>?): Boolean =
            size > maxInMemoryEntries
    }

    /**
     * Atomically writes [patch] to app-managed local storage with embedded SHA-256 integrity hash
     * and returns its unique asset ID.
     */
    fun savePatch(patch: FloatRestorationPatch, explicitId: String? = null): String {
        val assetId = explicitId?.takeIf { isValidAssetId(it) } ?: UUID.randomUUID().toString()
        val encodedBytes = encodeBinaryWithChecksum(patch)
        val finalFile = fileForAsset(assetId)
        val tempFile = File(storageDir, "$assetId.tmp.${UUID.randomUUID().toString().take(6)}")

        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(encodedBytes)
                fos.fd.sync()
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }

        synchronized(lock) {
            lruCache[assetId] = patch
        }
        return assetId
    }

    override fun resolvePatch(assetId: String): FloatRestorationPatch? =
        runCatching { resolvePatchStrict(assetId) }.getOrNull()

    @Throws(MissingRestorationAssetException::class, CorruptedRestorationAssetException::class)
    override fun resolvePatchStrict(assetId: String): FloatRestorationPatch {
        if (!isValidAssetId(assetId)) {
            throw CorruptedRestorationAssetException(assetId, "Identificador de ativo inválido.")
        }
        synchronized(lock) {
            lruCache[assetId]?.let { return it }
        }
        val file = fileForAsset(assetId)
        if (!file.exists() || !file.isFile) {
            throw MissingRestorationAssetException(assetId)
        }
        val bytes = try {
            file.readBytes()
        } catch (t: Throwable) {
            throw CorruptedRestorationAssetException(assetId, t.localizedMessage ?: "Falha de leitura")
        }
        val decoded = decodeBinaryAndVerifyChecksum(assetId, bytes)
        synchronized(lock) {
            lruCache[assetId] = decoded
        }
        return decoded
    }

    fun assetExists(assetId: String): Boolean =
        isValidAssetId(assetId) && fileForAsset(assetId).let { it.exists() && it.isFile }

    fun deletePatch(assetId: String) {
        if (!isValidAssetId(assetId)) return
        synchronized(lock) { lruCache.remove(assetId) }
        fileForAsset(assetId).delete()
    }

    fun getTotalDiskUsageBytes(): Long {
        val files = storageDir.listFiles() ?: return 0L
        var total = 0L
        for (f in files) {
            if (f.isFile) total += f.length()
        }
        return total
    }

    fun getStoredAssetCount(): Int =
        storageDir.listFiles()?.count { it.isFile && it.name.endsWith(".phr") } ?: 0

    /**
     * Deletes unreferenced `.phr` files and stale `.tmp.*` files while strictly preserving
     * every asset ID present in [referencedAssetIds].
     */
    fun pruneOrphans(referencedAssetIds: Set<String>): Int {
        val files = storageDir.listFiles() ?: return 0
        var removed = 0
        for (file in files) {
            if (!file.isFile) continue
            if (file.name.contains(".tmp.")) {
                if (file.delete()) removed++
                continue
            }
            if (!file.name.endsWith(".phr")) continue
            val id = file.name.removeSuffix(".phr")
            if (id !in referencedAssetIds) {
                synchronized(lock) { lruCache.remove(id) }
                if (file.delete()) removed++
            }
        }
        return removed
    }

    fun clearMemoryCache() {
        synchronized(lock) { lruCache.clear() }
    }

    fun fileForAsset(assetId: String): File = File(storageDir, "$assetId.phr")

    private fun isValidAssetId(id: String): Boolean =
        id.isNotBlank() && id.length <= 96 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    private fun encodeBinaryWithChecksum(patch: FloatRestorationPatch): ByteArray {
        val payloadBos = ByteArrayOutputStream(max(256, patch.width * patch.height * 4))
        DeflaterOutputStream(payloadBos, Deflater(Deflater.BEST_SPEED)).use { zos ->
            DataOutputStream(zos).use { dos ->
                dos.writeInt(patch.width)
                dos.writeInt(patch.height)
                dos.writeFloat(patch.boundsNorm.left)
                dos.writeFloat(patch.boundsNorm.top)
                dos.writeFloat(patch.boundsNorm.right)
                dos.writeFloat(patch.boundsNorm.bottom)
                dos.writeUTF(patch.algorithmId.take(64))
                val n = patch.width * patch.height
                for (i in 0 until n) dos.writeFloat(patch.r[i])
                for (i in 0 until n) dos.writeFloat(patch.g[i])
                for (i in 0 until n) dos.writeFloat(patch.b[i])
                for (i in 0 until n) dos.writeFloat(patch.alpha[i])
            }
        }
        val compressedPayload = payloadBos.toByteArray()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(compressedPayload)

        val finalBos = ByteArrayOutputStream(8 + 32 + 4 + compressedPayload.size)
        DataOutputStream(finalBos).use { dos ->
            dos.writeInt(FloatRestorationPatch.MAGIC_HEADER)
            dos.writeInt(patch.formatVersion)
            dos.write(sha256)
            dos.writeInt(compressedPayload.size)
            dos.write(compressedPayload)
        }
        return finalBos.toByteArray()
    }

    private fun decodeBinaryAndVerifyChecksum(assetId: String, rawBytes: ByteArray): FloatRestorationPatch {
        if (rawBytes.size < 44) {
            throw CorruptedRestorationAssetException(assetId, "Arquivo truncado (${rawBytes.size} bytes).")
        }
        try {
            DataInputStream(ByteArrayInputStream(rawBytes)).use { dis ->
                val magic = dis.readInt()
                if (magic != FloatRestorationPatch.MAGIC_HEADER) {
                    throw CorruptedRestorationAssetException(assetId, "Cabeçalho PHR1 inválido.")
                }
                val version = dis.readInt()
                if (version != FloatRestorationPatch.FORMAT_VERSION) {
                    throw CorruptedRestorationAssetException(assetId, "Versão de formato não suportada ($version).")
                }
                val expectedHash = ByteArray(32)
                dis.readFully(expectedHash)
                val payloadLen = dis.readInt()
                if (payloadLen <= 0 || payloadLen > MAX_PAYLOAD_BYTES || payloadLen > rawBytes.size - 44) {
                    throw CorruptedRestorationAssetException(assetId, "Tamanho de payload inválido ($payloadLen).")
                }
                val compressedPayload = ByteArray(payloadLen)
                dis.readFully(compressedPayload)

                val actualHash = MessageDigest.getInstance("SHA-256").digest(compressedPayload)
                if (!expectedHash.contentEquals(actualHash)) {
                    throw CorruptedRestorationAssetException(assetId, "Verificação de integridade SHA-256 falhou.")
                }

                InflaterInputStream(ByteArrayInputStream(compressedPayload)).use { zis ->
                    DataInputStream(zis).use { pdis ->
                        val w = pdis.readInt()
                        val h = pdis.readInt()
                        if (w <= 0 || h <= 0 || w.toLong() * h.toLong() > MAX_PATCH_PIXELS) {
                            throw CorruptedRestorationAssetException(assetId, "Dimensões de patch inválidas (${w}x${h}).")
                        }
                        val left = pdis.readFloat()
                        val top = pdis.readFloat()
                        val right = pdis.readFloat()
                        val bottom = pdis.readFloat()
                        val algo = pdis.readUTF()
                        val n = w * h
                        val r = FloatArray(n) { pdis.readFloat() }
                        val g = FloatArray(n) { pdis.readFloat() }
                        val b = FloatArray(n) { pdis.readFloat() }
                        val a = FloatArray(n) { pdis.readFloat() }
                        return FloatRestorationPatch(
                            width = w,
                            height = h,
                            boundsNorm = NormalizedRect(left, top, right, bottom),
                            r = r,
                            g = g,
                            b = b,
                            alpha = a,
                            algorithmId = algo,
                            formatVersion = version
                        )
                    }
                }
            }
        } catch (e: CorruptedRestorationAssetException) {
            throw e
        } catch (t: Throwable) {
            throw CorruptedRestorationAssetException(assetId, t.localizedMessage ?: "Erro ao decodificar patch.")
        }
    }

    companion object {
        private const val MAX_PATCH_PIXELS = 25_000_000L
        private const val MAX_PAYLOAD_BYTES = 128 * 1024 * 1024
    }
}
