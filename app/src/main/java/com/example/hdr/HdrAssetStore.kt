package com.example.hdr

import android.content.Context
import com.example.domain.model.GainMapMetadata
import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrTransferFunction
import com.squareup.moshi.Moshi
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Persistent local storage for PH Studio 1.7 HDR assets:
 * - Merged HDR float radiance buffers (`.phhdr`, gzipped 32-bit float RGB + color space header)
 * - Ultra HDR gain map caches (`.phgm`, gzipped float gain map + JSON metadata)
 *
 * Protected from orphan pruning across active projects, undo/redo history, saved versions,
 * and duplicated projects (matching [com.example.masks.AiMaskStore] and
 * [com.example.restoration.RestorationAssetStore] lifecycle guarantees).
 */
class HdrAssetStore(context: Context, private val moshi: Moshi) {

    private val dir: File = File(context.filesDir, "hdr_assets").apply { mkdirs() }
    private val gainMapMetaAdapter = moshi.adapter(GainMapMetadata::class.java)

    /**
     * Persists an unbounded 32-bit float [HdrImageBuffer] (e.g., from HDR Exposure Merge)
     * atomically and returns its unique asset ID.
     */
    fun saveFloatHdrAsset(buffer: HdrImageBuffer, preferredId: String? = null): String {
        val id = preferredId?.takeIf { it.isNotBlank() } ?: "hdr_${UUID.randomUUID().toString().take(12)}"
        val target = File(dir, "$id.phhdr")
        val tmp = File(dir, "$id.phhdr.tmp")
        DataOutputStream(BufferedOutputStream(GZIPOutputStream(FileOutputStream(tmp)))).use { out ->
            out.writeInt(MAGIC_PHHDR)
            out.writeInt(VERSION_1)
            out.writeInt(buffer.width)
            out.writeInt(buffer.height)
            out.writeUTF(buffer.colorSpace.name)
            out.writeUTF(buffer.transferFunction.name)
            out.writeBoolean(buffer.isSceneReferred)
            out.writeFloat(buffer.sdrWhiteReference)
            out.writeInt(buffer.sourceBitDepth)
            for (i in 0 until buffer.pixelCount) out.writeFloat(buffer.r[i])
            for (i in 0 until buffer.pixelCount) out.writeFloat(buffer.g[i])
            for (i in 0 until buffer.pixelCount) out.writeFloat(buffer.b[i])
        }
        atomicReplace(tmp, target)
        return id
    }

    /** Loads a persisted float HDR asset or returns `null` if missing/corrupted. */
    fun loadFloatHdrAsset(assetId: String?, maxLongEdge: Int? = null): HdrImageBuffer? {
        if (assetId.isNullOrBlank()) return null
        val file = File(dir, "$assetId.phhdr")
        if (!file.isFile) return null
        return runCatching {
            DataInputStream(BufferedInputStream(GZIPInputStream(FileInputStream(file)))).use { inp ->
                val magic = inp.readInt()
                val version = inp.readInt()
                if (magic != MAGIC_PHHDR || version != VERSION_1) return null
                val w = inp.readInt()
                val h = inp.readInt()
                if (w <= 0 || h <= 0 || w.toLong() * h.toLong() > HdrMemoryEstimator.MAX_HDR_PIXELS) return null
                val cs = runCatching { HdrColorSpace.valueOf(inp.readUTF()) }.getOrDefault(HdrColorSpace.LINEAR_EXTENDED_SRGB)
                val tf = runCatching { HdrTransferFunction.valueOf(inp.readUTF()) }.getOrDefault(HdrTransferFunction.LINEAR)
                val isScene = inp.readBoolean()
                val sdrWhite = inp.readFloat().takeIf { it.isFinite() && it > 0f } ?: 1f
                val bitDepth = inp.readInt().coerceIn(8, 32)
                val maxEdge = maxLongEdge?.coerceAtLeast(1) ?: maxOf(w, h)
                val scale = minOf(1f, maxEdge.toFloat() / maxOf(w, h))
                val outW = (w * scale).toInt().coerceAtLeast(1)
                val outH = (h * scale).toInt().coerceAtLeast(1)
                val result = HdrImageBuffer.allocate(outW, outH, cs, tf, isScene, sdrWhite, bitDepth)
                if (outW == w && outH == h) {
                    for (channel in listOf(result.r, result.g, result.b)) {
                        for (i in channel.indices) channel[i] = inp.readFloat()
                    }
                } else {
                    val row = ByteArray(Math.multiplyExact(w, 4))
                    val samples = java.nio.ByteBuffer.wrap(row).asFloatBuffer()
                    val sourceX = IntArray(outW) { x ->
                        ((x + 0.5f) * w / outW - 0.5f).toInt().coerceIn(0, w - 1)
                    }
                    for (channel in listOf(result.r, result.g, result.b)) {
                        var targetY = 0
                        for (y in 0 until h) {
                            inp.readFully(row)
                            if (targetY < outH &&
                                ((targetY + 0.5f) * h / outH - 0.5f).toInt().coerceIn(0, h - 1) == y) {
                                for (x in 0 until outW) channel[targetY * outW + x] = samples[sourceX[x]]
                                targetY++
                            }
                        }
                    }
                }
                result
            }
        }.getOrNull()
    }

    internal fun matchesFloatHdrDimensions(assetId: String, width: Int, height: Int): Boolean {
        if (assetId.isBlank() || File(assetId).name != assetId) return false
        return try {
            DataInputStream(BufferedInputStream(GZIPInputStream(FileInputStream(File(dir, "$assetId.phhdr"))))).use {
                it.readInt() == MAGIC_PHHDR && it.readInt() == VERSION_1 &&
                    it.readInt() == width && it.readInt() == height
            }
        } catch (_: java.io.IOException) {
            false
        }
    }

    internal fun openFloatHdrRaster(assetId: String, scratchDirectory: File, checkCancellation: () -> Unit = {}): HdrDiskRaster {
        require(File(assetId).name == assetId && assetId.isNotBlank())
        val file = File(dir, "$assetId.phhdr")
        DataInputStream(BufferedInputStream(GZIPInputStream(FileInputStream(file)))).use { input ->
            require(input.readInt() == MAGIC_PHHDR && input.readInt() == VERSION_1)
            return HdrDiskRaster.spool(input, scratchDirectory, checkCancellation)
        }
    }

    /** Persists a [DecodedGainMap] alongside its validated [GainMapMetadata]. */
    fun saveGainMapAsset(gainMap: DecodedGainMap, preferredId: String? = null): String {
        val id = preferredId?.takeIf { it.isNotBlank() } ?: "gm_${UUID.randomUUID().toString().take(12)}"
        val target = File(dir, "$id.phgm")
        val tmp = File(dir, "$id.phgm.tmp")
        val metaJson = gainMapMetaAdapter.toJson(gainMap.metadata)
        DataOutputStream(BufferedOutputStream(GZIPOutputStream(FileOutputStream(tmp)))).use { out ->
            out.writeInt(MAGIC_PHGM)
            out.writeInt(VERSION_1)
            out.writeInt(gainMap.width)
            out.writeInt(gainMap.height)
            out.writeBoolean(gainMap.isMultiChannel)
            out.writeUTF(metaJson)
            for (i in 0 until gainMap.pixelCount) out.writeFloat(gainMap.r[i])
            if (gainMap.isMultiChannel) {
                for (i in 0 until gainMap.pixelCount) out.writeFloat(gainMap.g[i])
                for (i in 0 until gainMap.pixelCount) out.writeFloat(gainMap.b[i])
            }
        }
        atomicReplace(tmp, target)
        return id
    }

    /** Loads a persisted [DecodedGainMap] or returns `null` if missing/corrupted. */
    fun loadGainMapAsset(assetId: String?): DecodedGainMap? {
        if (assetId.isNullOrBlank()) return null
        val file = File(dir, "$assetId.phgm")
        if (!file.isFile) return null
        return runCatching {
            DataInputStream(BufferedInputStream(GZIPInputStream(FileInputStream(file)))).use { inp ->
                val magic = inp.readInt()
                val version = inp.readInt()
                if (magic != MAGIC_PHGM || version != VERSION_1) return null
                val w = inp.readInt()
                val h = inp.readInt()
                if (w <= 0 || h <= 0 || w.toLong() * h.toLong() > HdrMemoryEstimator.MAX_HDR_PIXELS) return null
                val multi = inp.readBoolean()
                val metaJson = inp.readUTF()
                val meta = gainMapMetaAdapter.fromJson(metaJson) ?: return null
                if (!meta.isValid()) return null
                val n = w * h
                val r = FloatArray(n) { inp.readFloat() }
                val g = if (multi) FloatArray(n) { inp.readFloat() } else r.copyOf()
                val b = if (multi) FloatArray(n) { inp.readFloat() } else r.copyOf()
                DecodedGainMap(w, h, multi, r, g, b, meta)
            }
        }.getOrNull()
    }

    fun hasAsset(assetId: String?): Boolean {
        if (assetId.isNullOrBlank()) return false
        return File(dir, "$assetId.phhdr").isFile || File(dir, "$assetId.phgm").isFile
    }

    /**
     * Deletes ONLY unreferenced HDR assets not present in [referencedAssetIds].
     * Returns number of reclaimed files.
     */
    fun pruneOrphanedAssets(referencedAssetIds: Set<String>): Int {
        val files = dir.listFiles() ?: return 0
        var removed = 0
        for (f in files) {
            if (!f.isFile) continue
            val stem = f.name.removeSuffix(".phhdr").removeSuffix(".phgm").removeSuffix(".tmp")
            if (stem !in referencedAssetIds) {
                if (f.delete()) removed++
            }
        }
        return removed
    }

    fun deleteAsset(assetId: String): Boolean {
        val f1 = File(dir, "$assetId.phhdr")
        val f2 = File(dir, "$assetId.phgm")
        val d1 = if (f1.exists()) f1.delete() else false
        val d2 = if (f2.exists()) f2.delete() else false
        return d1 || d2
    }

    fun totalDiskUsageBytes(): Long =
        dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    private fun atomicReplace(tmp: File, target: File) {
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    companion object {
        private const val MAGIC_PHHDR = 0x50484844 // "PHHD"
        private const val MAGIC_PHGM = 0x5048474D  // "PHGM"
        private const val VERSION_1 = 1
    }
}
