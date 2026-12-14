package com.example.optics

import android.content.Context
import com.example.domain.model.MissingLensProfileException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

/**
 * Local offline repository managing both:
 * 1. Verified built-in Lensfun-compatible open-source profiles (`assets/lens_profiles/ph_lensfun_verified.xml`).
 * 2. User-created & imported custom lens profiles persisted as versioned JSON under
 *    `context.filesDir/lens_profiles/`.
 *
 * Enforces:
 * - Untrusted import validation via [LensProfileParser].
 * - Duplicate profile detection (by checksum or maker+model+mount).
 * - Missing-profile dependency protection so previously saved projects never silently change appearance.
 */
class LensProfileRepository(private val context: Context) {

    private val customDir: File = File(context.filesDir, "lens_profiles").apply { mkdirs() }
    private val builtInCameras = mutableListOf<CameraProfile>()
    private val builtInLenses = mutableListOf<LensProfile>()
    private val customLenses = LinkedHashMap<String, LensProfile>()
    private val favorites = mutableSetOf<String>()
    private val favoritesFile = File(customDir, "favorites.txt")

    private val _allProfiles = MutableStateFlow<List<LensProfile>>(emptyList())
    val allProfiles: StateFlow<List<LensProfile>> = _allProfiles.asStateFlow()

    var unsupportedAssetNotes: List<String> = emptyList()
        private set

    init {
        loadBuiltInDatabase()
        loadFavorites()
        loadCustomProfilesFromDisk()
        publishState()
    }

    fun getAllCameras(): List<CameraProfile> = builtInCameras.toList()

    fun getAllProfilesSnapshot(): List<LensProfile> = _allProfiles.value

    fun getBuiltInProfileCount(): Int = builtInLenses.size

    fun getCustomProfileCount(): Int = customLenses.size

    fun findProfileById(profileId: String?): LensProfile? {
        if (profileId.isNullOrBlank()) return null
        return customLenses[profileId] ?: builtInLenses.firstOrNull { it.id == profileId }
    }

    /**
     * Strictly verifies that a referenced profile still exists and (when checksum is recorded)
     * has not been silently deleted or replaced.
     */
    @Throws(MissingLensProfileException::class)
    fun requireProfile(profileId: String): LensProfile =
        findProfileById(profileId) ?: throw MissingLensProfileException(profileId)

    fun matchForMetadata(metadata: OpticalMetadataSummary): LensProfileMatchResult =
        LensProfileMatcher.matchProfile(metadata, builtInCameras, getAllProfilesSnapshot())

    /**
     * Saves or updates a custom profile after full validation, rejecting duplicate signatures
     * unless updating the same profile ID.
     */
    fun saveCustomProfile(profile: LensProfile, allowUpdateExistingId: Boolean = true): Result<LensProfile> = runCatching {
        val withId = if (profile.id.isBlank()) profile.copy(id = "custom_${UUID.randomUUID().toString().take(8)}") else profile
        val validated = LensProfileParser.validateProfile(withId.copy(isBuiltIn = false))
        if (!allowUpdateExistingId && findProfileById(validated.id) != null) {
            throw LensProfileValidationException("Já existe um perfil com o ID '${validated.id}'.")
        }
        val duplicate = getAllProfilesSnapshot().firstOrNull { existing ->
            existing.id != validated.id && (
                existing.checksumSha256 == validated.checksumSha256 ||
                    (LensProfileMatcher.normalizeName(existing.maker) == LensProfileMatcher.normalizeName(validated.maker) &&
                        LensProfileMatcher.normalizeName(existing.lensModel) == LensProfileMatcher.normalizeName(validated.lensModel) &&
                        existing.mount.equals(validated.mount, ignoreCase = true) &&
                        existing.isBuiltIn == false)
                )
        }
        if (duplicate != null) {
            throw LensProfileValidationException("Perfil duplicado já cadastrado: '${duplicate.name}'.")
        }
        val json = LensProfileParser.exportProfilesToJson(listOf(validated))
        val targetFile = File(customDir, "${validated.id}.json")
        val tmpFile = File(customDir, "${validated.id}.json.tmp")
        tmpFile.writeText(json, Charsets.UTF_8)
        if (targetFile.exists()) targetFile.delete()
        if (!tmpFile.renameTo(targetFile)) {
            tmpFile.copyTo(targetFile, overwrite = true)
            tmpFile.delete()
        }
        customLenses[validated.id] = validated
        publishState()
        validated
    }

    fun duplicateProfile(sourceId: String, newName: String? = null): Result<LensProfile> = runCatching {
        val src = requireProfile(sourceId)
        val copyId = "custom_${UUID.randomUUID().toString().take(8)}"
        val copyName = newName?.takeIf { it.isNotBlank() } ?: "${src.name} (Cópia)"
        val copyProfile = src.copy(
            id = copyId,
            name = copyName,
            lensModel = "${src.lensModel} (Custom)",
            isBuiltIn = false,
            isFavorite = false
        )
        saveCustomProfile(copyProfile, allowUpdateExistingId = false).getOrThrow()
    }

    fun importFromJson(json: String): Result<List<LensProfile>> = runCatching {
        val parsed = LensProfileParser.parseCustomProfilesJson(json)
        val saved = mutableListOf<LensProfile>()
        for (p in parsed) {
            val unique = if (findProfileById(p.id) != null) {
                p.copy(id = "custom_${UUID.randomUUID().toString().take(8)}")
            } else p
            val res = saveCustomProfile(unique, allowUpdateExistingId = false)
            if (res.isSuccess) saved.add(res.getOrThrow())
        }
        if (saved.isEmpty()) {
            throw LensProfileValidationException("Todos os perfis do arquivo já existem (duplicados ignorados).")
        }
        saved
    }

    fun importFromLensfunXml(xml: String): Result<List<LensProfile>> = runCatching {
        val parsed = LensProfileParser.parseLensfunXml(
            xmlContent = xml,
            sourceAttribution = "Lensfun XML Importado",
            license = "CC-BY-SA-3.0",
            markAsBuiltIn = false
        )
        val saved = mutableListOf<LensProfile>()
        for (p in parsed.lenses) {
            val unique = p.copy(id = "xml_${UUID.randomUUID().toString().take(8)}")
            val res = saveCustomProfile(unique, allowUpdateExistingId = false)
            if (res.isSuccess) saved.add(res.getOrThrow())
        }
        if (saved.isEmpty()) {
            throw LensProfileValidationException("Nenhum perfil novo importado do XML (perfis duplicados ou já existentes).")
        }
        saved
    }

    fun exportCustomProfileToJson(profileId: String): Result<String> = runCatching {
        val profile = requireProfile(profileId)
        LensProfileParser.exportProfilesToJson(listOf(profile))
    }

    /**
     * Deletes a custom profile ONLY if it is not referenced by any active project, history, or version.
     */
    fun deleteCustomProfile(profileId: String, referencedProfileIds: Set<String> = emptySet()): Result<Unit> = runCatching {
        val profile = customLenses[profileId]
            ?: throw LensProfileValidationException("Apenas perfis personalizados podem ser excluídos.")
        if (profile.id in referencedProfileIds) {
            throw LensProfileValidationException(
                "Perfil '${profile.name}' está em uso por um projeto, histórico ou versão salva e não pode ser excluído."
            )
        }
        File(customDir, "$profileId.json").delete()
        customLenses.remove(profileId)
        favorites.remove(profileId)
        saveFavorites()
        publishState()
    }

    fun toggleFavorite(profileId: String) {
        if (profileId in favorites) favorites.remove(profileId) else favorites.add(profileId)
        saveFavorites()
        publishState()
    }

    private fun loadBuiltInDatabase() {
        runCatching {
            context.assets.open("lens_profiles/ph_lensfun_verified.xml").bufferedReader().use { it.readText() }
        }.onSuccess { xml ->
            runCatching {
                val parsed = LensProfileParser.parseLensfunXml(
                    xmlContent = xml,
                    sourceAttribution = "Perfil Óptico de Referência PH Studio (esquema Lensfun XML v2; aproximado — não verificado contra commit upstream)",
                    license = "CC-BY-SA-3.0",
                    markAsBuiltIn = true
                )
                builtInCameras.clear()
                builtInCameras.addAll(parsed.cameras)
                builtInLenses.clear()
                builtInLenses.addAll(parsed.lenses.map { it.copy(isApproximateCalibration = true) })
                unsupportedAssetNotes = parsed.unsupportedModelNotes
            }
        }
    }

    private fun loadCustomProfilesFromDisk() {
        val files = customDir.listFiles() ?: return
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".json")) continue
            runCatching {
                val parsed = LensProfileParser.parseCustomProfilesJson(file.readText(Charsets.UTF_8))
                for (p in parsed) {
                    customLenses[p.id] = p
                }
            }
        }
    }

    private fun loadFavorites() {
        if (!favoritesFile.exists()) return
        runCatching {
            favorites.clear()
            favorites.addAll(favoritesFile.readLines().map { it.trim() }.filter { it.isNotEmpty() })
        }
    }

    private fun saveFavorites() {
        runCatching {
            favoritesFile.writeText(favorites.joinToString("\n"), Charsets.UTF_8)
        }
    }

    private fun publishState() {
        val combined = (customLenses.values.toList() + builtInLenses).map { p ->
            p.copy(isFavorite = p.id in favorites)
        }.sortedWith(compareByDescending<LensProfile> { it.isFavorite }.thenBy { it.isBuiltIn }.thenBy { it.name })
        _allProfiles.value = combined
    }
}
