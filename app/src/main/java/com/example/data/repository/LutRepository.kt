package com.example.data.repository

import android.content.Context
import com.example.data.database.FavoriteBuiltInLutEntity
import com.example.data.database.ImportHistoryDao
import com.example.data.database.ImportHistoryEntity
import com.example.data.database.ImportedLutEntity
import com.example.data.database.LutDao
import com.example.domain.model.ColorProfile
import com.example.domain.model.LutCategory
import com.example.domain.model.LutDescriptor
import com.example.domain.model.LutType
import com.example.domain.model.ParsedCubeLut
import com.example.data.database.PhotoProjectDao
import com.example.data.database.PresetDao
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.LutDependencyUsage
import com.example.lut.BuiltInLutsLibrary
import com.example.lut.CubeLutParser
import com.example.lut.LutProcessingEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

data class LutImportOutcome(
    val descriptor: LutDescriptor,
    val wasDuplicate: Boolean,
    val warnings: List<String> = emptyList()
)

class LutRepository(
    private val context: Context,
    private val lutDao: LutDao,
    private val importHistoryDao: ImportHistoryDao,
    private val lutEngine: LutProcessingEngine
) {
    private val lutStorageDir: File
        get() = File(context.filesDir, "luts").apply { mkdirs() }

    init {
        // Wire synchronous resolver for ImageProcessingEngine so imported LUTs load seamlessly
        lutEngine.lutLoader = { lutId ->
            loadImportedLutSync(lutId)
        }
    }

    val allLuts: Flow<List<LutDescriptor>> = combine(
        lutDao.observeImportedLuts(),
        lutDao.observeFavoriteBuiltInLutIds()
    ) { importedEntities, favBuiltInIds ->
        val favSet = favBuiltInIds.toSet()
        val builtIns = BuiltInLutsLibrary.allDescriptors.map { desc ->
            desc.copy(isFavorite = desc.id in favSet)
        }
        val imported = importedEntities.map { it.toDescriptor() }
        imported + builtIns
    }

    suspend fun getAllImportedDescriptorsOnce(): List<LutDescriptor> = withContext(Dispatchers.IO) {
        lutDao.getAllImportedLutsOnce().map { it.toDescriptor() }
    }

    suspend fun getImportedDescriptorById(id: String): LutDescriptor? = withContext(Dispatchers.IO) {
        lutDao.getImportedLutById(id)?.toDescriptor()
    }

    /**
     * Imports a `.cube` LUT from a raw stream, validates structure/dimensions/values, detects
     * duplicates by SHA-256, persists an internal copy under `filesDir/luts/`, and logs history.
     */
    suspend fun importCubeLut(
        inputStream: InputStream,
        displayName: String,
        category: LutCategory = LutCategory.CUSTOM,
        preferredId: String? = null,
        sourceSummary: String = "Arquivo .cube (SAF)"
    ): Result<LutImportOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val rawBytes = readBoundedBytes(inputStream, CubeLutParser.MAX_FILE_BYTES.toInt())
            if (rawBytes.isEmpty()) {
                error("O arquivo .cube selecionado está vazio.")
            }
            val sha256 = sha256Hex(rawBytes)

            // Duplicate detection by SHA-256
            val existing = lutDao.findImportedLutBySha256(sha256)
            if (existing != null && File(existing.filePath).exists()) {
                val existingDesc = existing.toDescriptor()
                importHistoryDao.insertRecord(
                    ImportHistoryEntity(
                        id = "imp_${UUID.randomUUID()}",
                        itemType = "LUT",
                        itemName = existingDesc.name,
                        sourceSummary = sourceSummary,
                        status = "DUPLICADO",
                        details = "LUT idêntico já importado (SHA-256 correspondente).",
                        importedAt = System.currentTimeMillis()
                    )
                )
                return@runCatching LutImportOutcome(
                    descriptor = existingDesc,
                    wasDuplicate = true,
                    warnings = existingDesc.warnings
                )
            }

            val parsed = CubeLutParser.parse(
                inputStream = java.io.ByteArrayInputStream(rawBytes),
                fallbackName = displayName,
                knownByteSize = rawBytes.size.toLong()
            ).getOrThrow()

            val id = preferredId?.takeIf { it.isNotBlank() && isSafeId(it) }
                ?: "lut_usr_${UUID.randomUUID()}"
            val targetFile = File(lutStorageDir, "$id.cube")
            targetFile.writeBytes(rawBytes)

            val entity = ImportedLutEntity(
                id = id,
                name = parsed.title.ifBlank { displayName.removeSuffix(".cube") },
                categoryName = category.name,
                customCategoryName = null,
                description = buildString {
                    append(parsed.type.labelPt)
                    if (parsed.size1D > 0) append(" • 1D ${parsed.size1D}")
                    if (parsed.size3D > 0) append(" • 3D ${parsed.size3D}³")
                    append(" • Perfil: ${parsed.inferredProfile.shortLabel}")
                },
                lutType = parsed.type.name,
                size1D = parsed.size1D,
                size3D = parsed.size3D,
                domainMinJson = parsed.domainMin.joinToString(","),
                domainMaxJson = parsed.domainMax.joinToString(","),
                inputColorProfile = parsed.inferredProfile.name,
                filePath = targetFile.absolutePath,
                sha256 = sha256,
                isFavorite = false,
                warningsText = parsed.warnings.joinToString("\n"),
                createdAt = System.currentTimeMillis()
            )
            lutDao.upsertImportedLut(entity)
            lutEngine.putCachedLut(id, parsed)

            importHistoryDao.insertRecord(
                ImportHistoryEntity(
                    id = "imp_${UUID.randomUUID()}",
                    itemType = "LUT",
                    itemName = entity.name,
                    sourceSummary = sourceSummary,
                    status = if (parsed.warnings.isEmpty()) "IMPORTADO" else "IMPORTADO_COM_AVISO",
                    details = buildString {
                        append(entity.description)
                        if (parsed.warnings.isNotEmpty()) {
                            append(" • Aviso: ${parsed.warnings.first()}")
                        }
                    },
                    importedAt = System.currentTimeMillis()
                )
            )

            LutImportOutcome(
                descriptor = entity.toDescriptor(),
                wasDuplicate = false,
                warnings = parsed.warnings
            )
        }
    }

    suspend fun toggleFavorite(descriptor: LutDescriptor) = withContext(Dispatchers.IO) {
        if (descriptor.isBuiltIn) {
            if (descriptor.isFavorite) {
                lutDao.removeFavoriteBuiltInLut(descriptor.id)
            } else {
                lutDao.addFavoriteBuiltInLut(FavoriteBuiltInLutEntity(descriptor.id))
            }
        } else {
            lutDao.setImportedLutFavorite(descriptor.id, !descriptor.isFavorite)
        }
    }

    suspend fun renameImportedLut(id: String, newName: String) = withContext(Dispatchers.IO) {
        val clean = newName.trim()
        if (clean.isEmpty()) return@withContext
        lutDao.renameImportedLut(id, clean)
    }

    suspend fun updateImportedLutCategory(
        id: String,
        category: LutCategory,
        customCategoryName: String? = null
    ) = withContext(Dispatchers.IO) {
        lutDao.updateImportedLutCategory(
            id = id,
            categoryName = category.name,
            customCategoryName = customCategoryName?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    suspend fun deleteImportedLut(id: String) = withContext(Dispatchers.IO) {
        val entity = lutDao.getImportedLutById(id)
        if (entity != null) {
            runCatching { File(entity.filePath).delete() }
        }
        lutDao.deleteImportedLut(id)
        lutEngine.evict(id)
    }

    /**
     * Relinks a missing or deleted LUT by storing a validated `.cube` file under the exact
     * existing [lutId], restoring every photo project and custom preset referencing that ID.
     */
    suspend fun relinkImportedLut(
        lutId: String,
        inputStream: InputStream,
        displayName: String,
        sourceSummary: String = "Revinculação .cube (SAF)"
    ): Result<LutDescriptor> = withContext(Dispatchers.IO) {
        runCatching {
            require(lutId.isNotBlank() && isSafeId(lutId)) { "Identificador de LUT inválido para revinculação." }
            val rawBytes = readBoundedBytes(inputStream, CubeLutParser.MAX_FILE_BYTES.toInt())
            if (rawBytes.isEmpty()) error("O arquivo .cube selecionado está vazio.")

            val parsed = CubeLutParser.parse(
                inputStream = java.io.ByteArrayInputStream(rawBytes),
                fallbackName = displayName,
                knownByteSize = rawBytes.size.toLong()
            ).getOrThrow()

            val targetFile = File(lutStorageDir, "$lutId.cube")
            targetFile.writeBytes(rawBytes)
            val sha256 = sha256Hex(rawBytes)

            val existing = lutDao.getImportedLutById(lutId)
            val entity = ImportedLutEntity(
                id = lutId,
                name = parsed.title.ifBlank { displayName.removeSuffix(".cube") },
                categoryName = existing?.categoryName ?: LutCategory.CUSTOM.name,
                customCategoryName = existing?.customCategoryName,
                description = buildString {
                    append(parsed.type.labelPt)
                    if (parsed.size1D > 0) append(" • 1D ${parsed.size1D}")
                    if (parsed.size3D > 0) append(" • 3D ${parsed.size3D}³")
                    append(" • Perfil: ${parsed.inferredProfile.shortLabel}")
                },
                lutType = parsed.type.name,
                size1D = parsed.size1D,
                size3D = parsed.size3D,
                domainMinJson = parsed.domainMin.joinToString(","),
                domainMaxJson = parsed.domainMax.joinToString(","),
                inputColorProfile = parsed.inferredProfile.name,
                filePath = targetFile.absolutePath,
                sha256 = sha256,
                isFavorite = existing?.isFavorite ?: false,
                warningsText = parsed.warnings.joinToString("\n"),
                createdAt = existing?.createdAt ?: System.currentTimeMillis()
            )
            lutDao.upsertImportedLut(entity)
            lutEngine.evict(lutId)
            lutEngine.putCachedLut(lutId, parsed)

            importHistoryDao.insertRecord(
                ImportHistoryEntity(
                    id = "imp_${UUID.randomUUID()}",
                    itemType = "LUT",
                    itemName = entity.name,
                    sourceSummary = sourceSummary,
                    status = "REVINCULADO",
                    details = "LUT revinculado ao ID existente ($lutId).",
                    importedAt = System.currentTimeMillis()
                )
            )
            entity.toDescriptor()
        }
    }

    /**
     * Audits all photo projects and custom presets that reference [lutId] so the UI can warn the
     * user explicitly before deleting a LUT that active edits depend on.
     */
    suspend fun findLutDependents(
        lutId: String,
        projectDao: PhotoProjectDao,
        presetDao: PresetDao,
        serializer: AdjustmentJsonSerializer
    ): LutDependencyUsage = withContext(Dispatchers.IO) {
        val affectedProjects = projectDao.getAllProjectsOnce().mapNotNull { entity ->
            val adj = serializer.deserializeAdjustments(entity.adjustmentsJson)
            if (adj.lut.lutId == lutId) entity.displayName else null
        }
        val affectedPresets = presetDao.getAllCustomPresetsOnce().mapNotNull { entity ->
            val preset = serializer.deserializePreset(entity.presetJson)
            if (preset?.adjustments?.lut?.lutId == lutId) entity.name else null
        }
        LutDependencyUsage(
            lutId = lutId,
            referencingProjectNames = affectedProjects,
            referencingPresetNames = affectedPresets
        )
    }

    suspend fun deleteImportedLuts(ids: List<String>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        ids.forEach { id ->
            lutDao.getImportedLutById(id)?.let { entity ->
                runCatching { File(entity.filePath).delete() }
            }
            lutEngine.evict(id)
        }
        lutDao.deleteImportedLutsByIds(ids)
    }

    /**
     * Reads raw `.cube` text for any built-in or imported LUT so it can be exported/shared
     * or bundled inside a portable PH Studio package.
     */
    suspend fun readCubeBytesForLut(descriptor: LutDescriptor): ByteArray? = withContext(Dispatchers.IO) {
        if (descriptor.isBuiltIn) {
            val parsed = BuiltInLutsLibrary.generateParsedLut(descriptor.id) ?: return@withContext null
            CubeLutParser.exportToCubeText(parsed).toByteArray(Charsets.UTF_8)
        } else {
            val file = descriptor.filePath?.let { File(it) } ?: return@withContext null
            if (file.exists() && file.canRead()) file.readBytes() else null
        }
    }

    suspend fun exportLutToCacheFile(descriptor: LutDescriptor): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = readCubeBytesForLut(descriptor)
                ?: error("Arquivo LUT indisponível para exportação.")
            val shareDir = File(context.cacheDir, "shared_luts").apply { mkdirs() }
            val safeName = descriptor.name
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .trim('_')
                .ifEmpty { descriptor.id }
            val outFile = File(shareDir, "$safeName.cube")
            outFile.writeBytes(bytes)
            outFile
        }
    }

    private fun loadImportedLutSync(lutId: String): ParsedCubeLut? {
        val entity = runCatching {
            runBlocking(Dispatchers.IO) { lutDao.getImportedLutById(lutId) }
        }.getOrNull() ?: return null
        val file = File(entity.filePath)
        if (!file.exists() || !file.canRead()) return null
        return CubeLutParser.parse(
            inputStream = file.inputStream(),
            fallbackName = entity.name,
            knownByteSize = file.length()
        ).getOrNull()
    }

    private fun ImportedLutEntity.toDescriptor(): LutDescriptor {
        val parsedMin = domainMinJson.split(",").mapNotNull { it.trim().toFloatOrNull() }
            .takeIf { it.size == 3 } ?: listOf(0f, 0f, 0f)
        val parsedMax = domainMaxJson.split(",").mapNotNull { it.trim().toFloatOrNull() }
            .takeIf { it.size == 3 } ?: listOf(1f, 1f, 1f)
        val warnings = warningsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return LutDescriptor(
            id = id,
            name = name,
            category = runCatching { LutCategory.valueOf(categoryName) }.getOrDefault(LutCategory.CUSTOM),
            customCategoryName = customCategoryName,
            description = description,
            type = runCatching { LutType.valueOf(lutType) }.getOrDefault(LutType.LUT_3D),
            size1D = size1D,
            size3D = size3D,
            domainMin = parsedMin,
            domainMax = parsedMax,
            inputColorProfile = runCatching { ColorProfile.valueOf(inputColorProfile) }.getOrDefault(ColorProfile.SRGB),
            filePath = filePath,
            sha256 = sha256,
            isBuiltIn = false,
            isFavorite = isFavorite,
            warnings = warnings,
            createdAt = createdAt
        )
    }

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
        val buffer = ByteArray(16 * 1024)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw com.example.lut.CubeLutParseException(
                    "O arquivo LUT excede o limite de segurança de ${maxBytes / (1024 * 1024)} MB."
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun isSafeId(id: String): Boolean =
        id.matches(Regex("^[a-zA-Z0-9_-]{3,80}$"))

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
