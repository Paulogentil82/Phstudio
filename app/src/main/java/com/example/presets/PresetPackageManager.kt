package com.example.presets

import android.content.Context
import com.example.data.repository.LutRepository
import com.example.data.repository.PresetRepository
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.LutCategory
import com.example.domain.model.LutDescriptor
import com.example.domain.model.Preset
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@JsonClass(generateAdapter = true)
data class PackageLutReference(
    val id: String,
    val name: String,
    val categoryName: String,
    val fileName: String,
    val sha256: String
)

@JsonClass(generateAdapter = true)
data class PhStudioPackageManifest(
    val format: String = FORMAT_ID,
    val packageVersion: Int = CURRENT_PACKAGE_VERSION,
    val appVersion: String = "1.2.0",
    val exportedAt: Long = System.currentTimeMillis(),
    val presetsCount: Int = 0,
    val lutsCount: Int = 0,
    val presetsFileSha256: String = "",
    val embeddedLuts: List<PackageLutReference> = emptyList()
) {
    companion object {
        const val FORMAT_ID = "ph_studio_portable_package"
        const val CURRENT_PACKAGE_VERSION = 1
    }
}

data class PackageImportResult(
    val presetsImported: Int,
    val presetsDuplicated: Int,
    val lutsImported: Int,
    val lutsDuplicated: Int,
    val warnings: List<String> = emptyList()
)

class PackageValidationException(message: String) : Exception(message)

/**
 * Portable, self-contained PH Studio preset & LUT package exporter and hardened importer (`.zip`).
 *
 * Package structure:
 * - `manifest.json`: format/version metadata + SHA-256 checksums for all payload files.
 * - `presets.json`: PH Studio preset bundle (`PresetExportEnvelope`).
 * - `luts/<id>.cube`: optional embedded custom `.cube` LUT files referenced by presets or exported explicitly.
 *
 * Security hardening:
 * - Strict zip-slip path traversal rejection (rejects `..`, leading `/`, `\`, or non-allowlisted paths).
 * - Entry count limit (`MAX_ENTRIES = 60`), single-entry limit (`MAX_SINGLE_ENTRY_BYTES = 16 MB`),
 *   and total uncompressed limit (`MAX_TOTAL_UNCOMPRESSED_BYTES = 32 MB`) to mitigate zip-bombs.
 * - Mandatory SHA-256 verification of `presets.json` and every embedded `.cube` file against `manifest.json`.
 */
class PresetPackageManager(
    private val context: Context,
    private val serializer: AdjustmentJsonSerializer,
    private val presetRepository: PresetRepository,
    private val lutRepository: LutRepository
) {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val manifestAdapter = moshi.adapter(PhStudioPackageManifest::class.java).indent("  ")

    suspend fun exportPackageToStream(
        presets: List<Preset>,
        luts: List<LutDescriptor>,
        outputStream: OutputStream
    ): Result<PhStudioPackageManifest> = withContext(Dispatchers.IO) {
        runCatching {
            if (presets.isEmpty() && luts.isEmpty()) {
                throw PackageValidationException("Selecione ao menos uma predefinição ou LUT para exportar.")
            }

            // Collect any custom LUTs referenced by the exported presets too
            val referencedLutIds = presets.mapNotNull { it.adjustments.lut.lutId }
                .filter { it.isNotBlank() && !it.startsWith("lut_bi_") }
                .toSet()

            val lutMap = LinkedHashMap<String, LutDescriptor>()
            luts.forEach { lutMap[it.id] = it }
            for (refId in referencedLutIds) {
                if (refId !in lutMap) {
                    lutRepository.getImportedDescriptorById(refId)?.let { lutMap[refId] = it }
                }
            }

            val presetsBytes = if (presets.isNotEmpty()) {
                serializer.exportPresetBundle(presets).toByteArray(Charsets.UTF_8)
            } else {
                ByteArray(0)
            }
            val presetsSha = if (presetsBytes.isNotEmpty()) sha256Hex(presetsBytes) else ""

            val embeddedLutPayloads = mutableListOf<Pair<PackageLutReference, ByteArray>>()
            for (lut in lutMap.values) {
                val cubeBytes = lutRepository.readCubeBytesForLut(lut) ?: continue
                val safeId = lut.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64)
                val relPath = "luts/$safeId.cube"
                val ref = PackageLutReference(
                    id = lut.id,
                    name = lut.name,
                    categoryName = lut.category.name,
                    fileName = relPath,
                    sha256 = sha256Hex(cubeBytes)
                )
                embeddedLutPayloads += ref to cubeBytes
            }

            val manifest = PhStudioPackageManifest(
                presetsCount = presets.size,
                lutsCount = embeddedLutPayloads.size,
                presetsFileSha256 = presetsSha,
                embeddedLuts = embeddedLutPayloads.map { it.first }
            )
            val manifestBytes = manifestAdapter.toJson(manifest).toByteArray(Charsets.UTF_8)

            ZipOutputStream(outputStream.buffered()).use { zos ->
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write(manifestBytes)
                zos.closeEntry()

                if (presetsBytes.isNotEmpty()) {
                    zos.putNextEntry(ZipEntry("presets.json"))
                    zos.write(presetsBytes)
                    zos.closeEntry()
                }

                for ((ref, bytes) in embeddedLutPayloads) {
                    zos.putNextEntry(ZipEntry(ref.fileName))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }

            manifest
        }
    }

    suspend fun exportPackageToCacheFile(
        presets: List<Preset>,
        luts: List<LutDescriptor>,
        fileName: String = "PH_Studio_Pacote.zip"
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "shared_packages").apply { mkdirs() }
            val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .let { if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip" }
            val outFile = File(dir, safeName)
            outFile.outputStream().use { os ->
                exportPackageToStream(presets, luts, os).getOrThrow()
            }
            outFile
        }
    }

    /**
     * Validates and imports a portable PH Studio `.zip` package with full integrity and security checks.
     */
    suspend fun importPackageFromStream(
        inputStream: InputStream,
        sourceSummary: String = "Pacote PH Studio (.zip)"
    ): Result<PackageImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val extractedEntries = LinkedHashMap<String, ByteArray>()
            var entryCount = 0
            var totalUncompressed = 0L

            ZipInputStream(inputStream.buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val rawName = entry.name

                    // Reject zip-slip traversal, absolute paths, or Windows separators
                    validateArchiveEntryPath(rawName)

                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }

                    entryCount++
                    if (entryCount > MAX_ENTRIES) {
                        throw PackageValidationException(
                            "Pacote rejeitado: excede o limite de $MAX_ENTRIES arquivos."
                        )
                    }

                    validateAllowedEntry(rawName)

                    val entryBytes = readBoundedEntry(zis, MAX_SINGLE_ENTRY_BYTES)
                    totalUncompressed += entryBytes.size
                    if (totalUncompressed > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                        throw PackageValidationException(
                            "Pacote rejeitado: tamanho descomprimido excede ${MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)} MB."
                        )
                    }

                    extractedEntries[rawName] = entryBytes
                    zis.closeEntry()
                }
            }

            val manifestBytes = extractedEntries["manifest.json"]
                ?: throw PackageValidationException("Pacote inválido: arquivo manifest.json ausente.")

            val manifest = runCatching {
                manifestAdapter.fromJson(manifestBytes.toString(Charsets.UTF_8))
            }.getOrNull()
                ?: throw PackageValidationException("Pacote inválido: manifest.json corrompido.")

            if (manifest.format != PhStudioPackageManifest.FORMAT_ID) {
                throw PackageValidationException("Formato de pacote não reconhecido: ${manifest.format}")
            }
            if (manifest.packageVersion < 1 || manifest.packageVersion > PhStudioPackageManifest.CURRENT_PACKAGE_VERSION) {
                throw PackageValidationException("Versão de pacote não suportada (v${manifest.packageVersion}).")
            }

            // Verify SHA-256 of presets.json before touching database
            val presetsBytes = extractedEntries["presets.json"]
            if (manifest.presetsCount > 0) {
                if (presetsBytes == null) {
                    throw PackageValidationException("Pacote incompleto: presets.json ausente.")
                }
                val actualSha = sha256Hex(presetsBytes)
                if (!actualSha.equals(manifest.presetsFileSha256, ignoreCase = true)) {
                    throw PackageValidationException("Falha na verificação de integridade SHA-256 de presets.json.")
                }
            }

            // Verify SHA-256 of every embedded LUT before importing anything
            for (lutRef in manifest.embeddedLuts) {
                validateArchiveEntryPath(lutRef.fileName)
                val lutBytes = extractedEntries[lutRef.fileName]
                    ?: throw PackageValidationException("Pacote incompleto: LUT \"${lutRef.name}\" ausente.")
                val actualSha = sha256Hex(lutBytes)
                if (!actualSha.equals(lutRef.sha256, ignoreCase = true)) {
                    throw PackageValidationException("Falha na verificação SHA-256 do LUT \"${lutRef.name}\".")
                }
            }

            // Import LUTs first so presets referencing them resolve cleanly
            var lutsImported = 0
            var lutsDuplicated = 0
            val warnings = mutableListOf<String>()

            for (lutRef in manifest.embeddedLuts) {
                val lutBytes = extractedEntries[lutRef.fileName] ?: continue
                val cat = runCatching { LutCategory.valueOf(lutRef.categoryName) }
                    .getOrDefault(LutCategory.CUSTOM)
                val res = lutRepository.importCubeLut(
                    inputStream = ByteArrayInputStream(lutBytes),
                    displayName = lutRef.name,
                    category = cat,
                    preferredId = lutRef.id,
                    sourceSummary = sourceSummary
                ).getOrThrow()
                if (res.wasDuplicate) lutsDuplicated++ else lutsImported++
                warnings += res.warnings
            }

            // Import presets
            var presetsImported = 0
            var presetsDuplicated = 0
            if (presetsBytes != null && presetsBytes.isNotEmpty()) {
                val presetOutcome = presetRepository.importPresetsWithDeduplication(
                    json = presetsBytes.toString(Charsets.UTF_8),
                    sourceSummary = sourceSummary
                ).getOrThrow()
                presetsImported = presetOutcome.importedCount
                presetsDuplicated = presetOutcome.duplicateCount
            }

            presetRepository.recordHistory(
                itemType = "PACKAGE",
                itemName = "Pacote PH Studio",
                sourceSummary = sourceSummary,
                status = "IMPORTADO",
                details = "$presetsImported predefinição(ões), $lutsImported LUT(s) importado(s); $presetsDuplicated/${lutsDuplicated} duplicados."
            )

            PackageImportResult(
                presetsImported = presetsImported,
                presetsDuplicated = presetsDuplicated,
                lutsImported = lutsImported,
                lutsDuplicated = lutsDuplicated,
                warnings = warnings
            )
        }
    }

    private fun validateArchiveEntryPath(name: String) {
        if (name.isBlank() ||
            name.startsWith("/") ||
            name.startsWith("\\") ||
            name.contains("\\") ||
            name.contains("..") ||
            name.contains("\u0000")
        ) {
            throw PackageValidationException("Pacote rejeitado por caminho de arquivo inseguro: $name")
        }
        val virtualBase = File("/ph_studio_sandbox").canonicalFile
        val resolved = File(virtualBase, name).canonicalFile
        if (!resolved.path.startsWith(virtualBase.path + File.separator)) {
            throw PackageValidationException("Pacote rejeitado por tentativa de traversal de diretório: $name")
        }
    }

    private fun validateAllowedEntry(name: String) {
        val allowed = name == "manifest.json" ||
            name == "presets.json" ||
            (name.startsWith("luts/") && name.endsWith(".cube", ignoreCase = true) && name.count { it == '/' } == 1)
        if (!allowed) {
            throw PackageValidationException("Arquivo não permitido no pacote PH Studio: $name")
        }
    }

    private fun readBoundedEntry(zis: ZipInputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = zis.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw PackageValidationException(
                    "Entrada do pacote excede o limite de segurança de ${maxBytes / (1024 * 1024)} MB."
                )
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MAX_ENTRIES = 60
        const val MAX_SINGLE_ENTRY_BYTES = 16 * 1024 * 1024 // 16 MB
        const val MAX_TOTAL_UNCOMPRESSED_BYTES = 32L * 1024L * 1024L // 32 MB
    }
}
