package com.example.aimask

import android.content.Context
import java.io.File
import java.util.UUID

/**
 * Resolution interface injected into [com.example.imageprocessing.ImageProcessingEngine] so
 * both interactive previews and full-resolution / 16-bit RAW exports resolve persisted AI mattes.
 */
fun interface AiMaskResolver {
    fun resolveMask(assetId: String): FloatMaskBuffer?
}

/**
 * Thread-safe persistent store + bounded LRU cache for AI-generated alpha mattes.
 *
 * Mattes are stored as compact lossless PNGs in `filesDir/ai_masks/<assetId>.png` so Room rows
 * and Undo/Redo history snapshots stay lightweight while preserving full non-destructive edits
 * across app restarts.
 */
class AiMaskStore(
    private val storageDir: File?,
    private val maxMemoryEntries: Int = 32
) : AiMaskResolver {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, "ai_masks"))

    private val lock = Any()
    private val memoryCache = object : LinkedHashMap<String, FloatMaskBuffer>(maxMemoryEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatMaskBuffer>?): Boolean =
            size > maxMemoryEntries
    }

    /**
     * Saves [buffer] persistently under a unique or explicit [assetId] and caches it in memory.
     */
    fun saveMask(buffer: FloatMaskBuffer, assetId: String = "aimask_${UUID.randomUUID()}"): String {
        val cleanId = sanitizeId(assetId)
        storageDir?.let { dir ->
            dir.mkdirs()
            buffer.writeToPngFile(File(dir, "$cleanId.png"))
        }
        synchronized(lock) {
            memoryCache[cleanId] = buffer.copy()
        }
        return cleanId
    }

    override fun resolveMask(assetId: String): FloatMaskBuffer? {
        if (assetId.isBlank()) return null
        val cleanId = sanitizeId(assetId)
        synchronized(lock) {
            memoryCache[cleanId]?.let { return it }
        }
        val file = storageDir?.let { File(it, "$cleanId.png") } ?: return null
        val loaded = FloatMaskBuffer.fromPngFile(file) ?: return null
        synchronized(lock) {
            memoryCache[cleanId] = loaded
        }
        return loaded
    }

    fun hasMask(assetId: String): Boolean {
        if (assetId.isBlank()) return false
        val cleanId = sanitizeId(assetId)
        synchronized(lock) {
            if (memoryCache.containsKey(cleanId)) return true
        }
        val file = storageDir?.let { File(it, "$cleanId.png") } ?: return false
        return file.exists() && file.length() > 0L
    }

    fun deleteMask(assetId: String) {
        val cleanId = sanitizeId(assetId)
        synchronized(lock) {
            memoryCache.remove(cleanId)
        }
        storageDir?.let { File(it, "$cleanId.png").delete() }
    }

    /**
     * Deletes persisted AI mask files that are no longer referenced by any active project or history entry.
     * Returns the number of orphaned files cleaned up.
     */
    fun pruneOrphans(referencedAssetIds: Set<String>): Int {
        val dir = storageDir ?: return 0
        val files = dir.listFiles() ?: return 0
        val cleanRefs = referencedAssetIds.map { sanitizeId(it) }.toSet()
        var deleted = 0
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".png")) continue
            val id = file.name.removeSuffix(".png")
            if (id !in cleanRefs) {
                if (file.delete()) {
                    synchronized(lock) { memoryCache.remove(id) }
                    deleted++
                }
            }
        }
        return deleted
    }

    fun getTotalDiskUsageBytes(): Long {
        val dir = storageDir ?: return 0L
        return dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    }

    fun clearMemoryCache() {
        synchronized(lock) { memoryCache.clear() }
    }

    private fun sanitizeId(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9_\\-]"), "_")
}
