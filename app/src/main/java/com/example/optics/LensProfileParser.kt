package com.example.optics

import com.example.domain.model.OpticalDistortionModel
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Security-hardened parser & serializer for:
 * 1. **Lensfun XML** (`<lensdatabase>`) profiles (distortions `poly3`, `poly5`, `ptlens`, `none`;
 *    TCA `linear`, `poly3`; vignetting `pa`; camera crop factors & mounts).
 * 2. **PH Studio Custom Lens Profile JSON v1** (versioned JSON with SHA-256 integrity checksum).
 *
 * Security hardening (treats every imported file as untrusted input):
 * - Maximum file size limit (`2 MB`) and maximum XML element/profile limits.
 * - XML DOCTYPE / external entity (XXE) processing strictly disabled.
 * - Rejects non-finite (`NaN`/`Infinity`) and physically unstable coefficients.
 */
object LensProfileParser {

    const val MAX_PROFILE_FILE_BYTES = 2 * 1024 * 1024 // 2 MB
    const val MAX_XML_NODES = 60_000
    const val MAX_PROFILES_PER_FILE = 500
    const val MAX_RADIAL_COEFF = 2.0f
    const val MAX_TANGENTIAL_COEFF = 0.5f
    const val MAX_VIG_COEFF = 4.0f
    const val CURRENT_JSON_SCHEMA_VERSION = 1

    @JsonClass(generateAdapter = true)
    data class CustomLensProfileDocument(
        val schemaVersion: Int = CURRENT_JSON_SCHEMA_VERSION,
        val exportedBy: String = "PH Studio 1.6",
        val checksumSha256: String = "",
        val profiles: List<LensProfile> = emptyList()
    )

    data class ParsedLensfunDatabase(
        val cameras: List<CameraProfile>,
        val lenses: List<LensProfile>,
        val unsupportedModelNotes: List<String>
    )

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val docAdapter = moshi.adapter(CustomLensProfileDocument::class.java).indent("  ")
    private val profileAdapter = moshi.adapter(LensProfile::class.java)

    /**
     * Computes a deterministic SHA-256 checksum over the canonical profile calibration payload.
     */
    fun computeProfileChecksum(profile: LensProfile): String {
        val canonical = profileAdapter.toJson(profile.copy(checksumSha256 = "", isFavorite = false))
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    /**
     * Validates all numerical coefficients, ranges, and coordinate bounds of [profile].
     * Throws [LensProfileValidationException] on any malformed or unstable value.
     */
    @Throws(LensProfileValidationException::class)
    fun validateProfile(profile: LensProfile): LensProfile {
        if (profile.id.isBlank() || profile.id.length > 128) {
            throw LensProfileValidationException("ID do perfil de lente inválido.")
        }
        if (profile.name.isBlank() || profile.lensModel.isBlank()) {
            throw LensProfileValidationException("Nome e modelo da lente são obrigatórios no perfil.")
        }
        if (!profile.cropFactor.isFinite() || profile.cropFactor !in 0.25f..15.0f) {
            throw LensProfileValidationException("Fator de corte inválido (${profile.cropFactor}).")
        }
        if (!profile.opticalCenterX.isFinite() || profile.opticalCenterX !in 0.30f..0.70f ||
            !profile.opticalCenterY.isFinite() || profile.opticalCenterY !in 0.30f..0.70f
        ) {
            throw LensProfileValidationException("Centro óptico fora do intervalo seguro (0.30..0.70).")
        }
        for (d in profile.distortionPoints) {
            if (!d.focalMm.isFinite() || d.focalMm !in 0.5f..2500f) {
                throw LensProfileValidationException("Distância focal de distorção inválida (${d.focalMm}).")
            }
            val radials = floatArrayOf(d.k1, d.k2, d.k3)
            if (radials.any { !it.isFinite() || abs(it) > MAX_RADIAL_COEFF }) {
                throw LensProfileValidationException("Coeficientes radiais fora do limite seguro (±$MAX_RADIAL_COEFF).")
            }
            if (!d.p1.isFinite() || !d.p2.isFinite() || abs(d.p1) > MAX_TANGENTIAL_COEFF || abs(d.p2) > MAX_TANGENTIAL_COEFF) {
                throw LensProfileValidationException("Coeficientes tangenciais fora do limite seguro (±$MAX_TANGENTIAL_COEFF).")
            }
        }
        for (t in profile.tcaPoints) {
            if (!t.focalMm.isFinite() || t.focalMm !in 0.5f..2500f) {
                throw LensProfileValidationException("Distância focal TCA inválida.")
            }
            if (!t.vr0.isFinite() || t.vr0 !in 0.90f..1.10f || !t.vb0.isFinite() || t.vb0 !in 0.90f..1.10f ||
                !t.vr1.isFinite() || abs(t.vr1) > 0.1f || !t.vr2.isFinite() || abs(t.vr2) > 0.1f ||
                !t.vb1.isFinite() || abs(t.vb1) > 0.1f || !t.vb2.isFinite() || abs(t.vb2) > 0.1f
            ) {
                throw LensProfileValidationException("Coeficientes de aberração cromática fora do limite seguro.")
            }
        }
        for (v in profile.vignettePoints) {
            if (!v.focalMm.isFinite() || v.focalMm !in 0.5f..2500f || !v.aperture.isFinite() || v.aperture !in 0.5f..64f) {
                throw LensProfileValidationException("Parâmetros de vinheta óptica inválidos.")
            }
            if (!v.k1.isFinite() || abs(v.k1) > MAX_VIG_COEFF ||
                !v.k2.isFinite() || abs(v.k2) > MAX_VIG_COEFF ||
                !v.k3.isFinite() || abs(v.k3) > MAX_VIG_COEFF
            ) {
                throw LensProfileValidationException("Coeficientes de vinheta fora do limite seguro.")
            }
        }
        val expectedChecksum = computeProfileChecksum(profile)
        return profile.copy(checksumSha256 = expectedChecksum)
    }

    /**
     * Serializes one or more custom profiles into the versioned PH Studio JSON v1 format.
     */
    fun exportProfilesToJson(profiles: List<LensProfile>): String {
        val validated = profiles.map { validateProfile(it) }
        val base = CustomLensProfileDocument(
            schemaVersion = CURRENT_JSON_SCHEMA_VERSION,
            exportedBy = "PH Studio 1.6",
            checksumSha256 = "",
            profiles = validated
        )
        val body = docAdapter.toJson(base)
        val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
        return docAdapter.toJson(base.copy(checksumSha256 = hex))
    }

    /**
     * Parses and validates a PH Studio Custom Lens Profile JSON document (untrusted input).
     */
    @Throws(LensProfileValidationException::class)
    fun parseCustomProfilesJson(json: String): List<LensProfile> {
        if (json.toByteArray(Charsets.UTF_8).size > MAX_PROFILE_FILE_BYTES) {
            throw LensProfileValidationException("Arquivo JSON excede o limite de 2 MB.")
        }
        val trimmed = json.trim()
        if (trimmed.isEmpty()) throw LensProfileValidationException("Arquivo JSON vazio.")

        val doc = try {
            docAdapter.fromJson(trimmed)
        } catch (t: Throwable) {
            // Also accept a single LensProfile JSON object for convenience
            val single = runCatching { profileAdapter.fromJson(trimmed) }.getOrNull()
                ?: throw LensProfileValidationException("JSON de perfil de lente malformado: ${t.localizedMessage ?: "erro de sintaxe"}")
            return listOf(validateProfile(single.copy(isBuiltIn = false)))
        } ?: throw LensProfileValidationException("Documento de perfis inválido.")

        if (doc.schemaVersion < 1 || doc.schemaVersion > CURRENT_JSON_SCHEMA_VERSION) {
            throw LensProfileValidationException("Versão de schema de perfil não suportada (${doc.schemaVersion}).")
        }
        if (doc.profiles.size > MAX_PROFILES_PER_FILE) {
            throw LensProfileValidationException("Número de perfis excede o limite seguro ($MAX_PROFILES_PER_FILE).")
        }
        if (doc.profiles.isEmpty()) {
            throw LensProfileValidationException("Nenhum perfil encontrado no arquivo JSON.")
        }
        return doc.profiles.map { validateProfile(it.copy(isBuiltIn = false)) }
    }

    /**
     * Parses a Lensfun-compatible XML database with strict XXE/DTD hardening and bounds checking.
     */
    @Throws(LensProfileValidationException::class)
    fun parseLensfunXml(
        xmlContent: String,
        sourceAttribution: String = "Lensfun XML",
        license: String = "CC-BY-SA-3.0",
        markAsBuiltIn: Boolean = false
    ): ParsedLensfunDatabase {
        if (xmlContent.toByteArray(Charsets.UTF_8).size > MAX_PROFILE_FILE_BYTES) {
            throw LensProfileValidationException("Arquivo XML Lensfun excede o limite seguro de 2 MB.")
        }
        // Reject DOCTYPE / ENTITY declarations upfront to eliminate XXE / billion-laughs vectors
        if (xmlContent.contains("<!DOCTYPE", ignoreCase = true) ||
            xmlContent.contains("<!ENTITY", ignoreCase = true)
        ) {
            throw LensProfileValidationException("Declarações DOCTYPE/ENTITY não são permitidas por segurança.")
        }

        val factory = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xmlContent))

        val cameras = mutableListOf<CameraProfile>()
        val lenses = mutableListOf<LensProfile>()
        val unsupportedNotes = mutableListOf<String>()

        var inCamera = false
        var camMaker = ""
        var camModel = ""
        var camMount = "Generic"
        var camCrop = 1.0f

        var inLens = false
        var lensId = ""
        var lensMaker = ""
        var lensModel = ""
        var lensMount = "Generic"
        var lensCrop = 1.0f
        var lensNotes = ""
        var distList = mutableListOf<DistortionCalibrationPoint>()
        var tcaList = mutableListOf<TcaCalibrationPoint>()
        var vigList = mutableListOf<VignetteCalibrationPoint>()

        var currentTag = ""
        var nodeCount = 0

        try {
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (++nodeCount > MAX_XML_NODES) {
                    throw LensProfileValidationException("XML excede o limite seguro de elementos ($MAX_XML_NODES).")
                }
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.lowercase()
                        currentTag = tag
                        when (tag) {
                            "camera" -> {
                                inCamera = true
                                camMaker = ""; camModel = ""; camMount = "Generic"; camCrop = 1.0f
                            }
                            "lens" -> {
                                inLens = true
                                lensId = parser.getAttributeValue(null, "id") ?: ""
                                lensMaker = ""; lensModel = ""; lensMount = "Generic"; lensCrop = 1.0f; lensNotes = ""
                                distList = mutableListOf()
                                tcaList = mutableListOf()
                                vigList = mutableListOf()
                            }
                            "distortion" -> if (inLens) {
                                val modelAttr = (parser.getAttributeValue(null, "model") ?: "none").lowercase()
                                val focal = parser.getAttributeValue(null, "focal")?.toFloatOrNull()
                                if (focal != null && focal.isFinite() && focal > 0f) {
                                    when (modelAttr) {
                                        "poly3" -> {
                                            val k1 = parser.getAttributeValue(null, "k1")?.toFloatOrNull() ?: 0f
                                            distList.add(DistortionCalibrationPoint(focal, OpticalDistortionModel.LENSFUN_POLY3, k1 = k1))
                                        }
                                        "poly5" -> {
                                            val k1 = parser.getAttributeValue(null, "k1")?.toFloatOrNull() ?: 0f
                                            val k2 = parser.getAttributeValue(null, "k2")?.toFloatOrNull() ?: 0f
                                            distList.add(DistortionCalibrationPoint(focal, OpticalDistortionModel.LENSFUN_POLY5, k1 = k1, k2 = k2))
                                        }
                                        "ptlens" -> {
                                            val a = parser.getAttributeValue(null, "a")?.toFloatOrNull() ?: 0f
                                            val b = parser.getAttributeValue(null, "b")?.toFloatOrNull() ?: 0f
                                            val c = parser.getAttributeValue(null, "c")?.toFloatOrNull() ?: 0f
                                            distList.add(DistortionCalibrationPoint(focal, OpticalDistortionModel.LENSFUN_PTLENS, k1 = a, k2 = b, k3 = c))
                                        }
                                        "brown_conrady" -> {
                                            val k1 = parser.getAttributeValue(null, "k1")?.toFloatOrNull() ?: 0f
                                            val k2 = parser.getAttributeValue(null, "k2")?.toFloatOrNull() ?: 0f
                                            val k3 = parser.getAttributeValue(null, "k3")?.toFloatOrNull() ?: 0f
                                            val p1 = parser.getAttributeValue(null, "p1")?.toFloatOrNull() ?: 0f
                                            val p2 = parser.getAttributeValue(null, "p2")?.toFloatOrNull() ?: 0f
                                            distList.add(DistortionCalibrationPoint(focal, OpticalDistortionModel.BROWN_CONRADY, k1, k2, k3, p1, p2))
                                        }
                                        "none" -> Unit
                                        else -> unsupportedNotes.add("Modelo de distorção não suportado: $modelAttr ($lensModel)")
                                    }
                                }
                            }
                            "tca" -> if (inLens) {
                                val modelAttr = (parser.getAttributeValue(null, "model") ?: "").lowercase()
                                val focal = parser.getAttributeValue(null, "focal")?.toFloatOrNull()
                                if (focal != null && focal.isFinite() && focal > 0f) {
                                    when (modelAttr) {
                                        "linear" -> {
                                            val kr = parser.getAttributeValue(null, "kr")?.toFloatOrNull() ?: 1f
                                            val kb = parser.getAttributeValue(null, "kb")?.toFloatOrNull() ?: 1f
                                            tcaList.add(TcaCalibrationPoint(focal, vr0 = kr, vb0 = kb))
                                        }
                                        "poly3" -> {
                                            val vr = parser.getAttributeValue(null, "vr")?.toFloatOrNull() ?: 1f
                                            val cr = parser.getAttributeValue(null, "cr")?.toFloatOrNull() ?: 0f
                                            val br = parser.getAttributeValue(null, "br")?.toFloatOrNull() ?: 0f
                                            val vb = parser.getAttributeValue(null, "vb")?.toFloatOrNull() ?: 1f
                                            val cb = parser.getAttributeValue(null, "cb")?.toFloatOrNull() ?: 0f
                                            val bb = parser.getAttributeValue(null, "bb")?.toFloatOrNull() ?: 0f
                                            tcaList.add(TcaCalibrationPoint(focal, vr0 = vr, vr1 = cr, vr2 = br, vb0 = vb, vb1 = cb, vb2 = bb))
                                        }
                                        else -> unsupportedNotes.add("Modelo TCA não suportado: $modelAttr ($lensModel)")
                                    }
                                }
                            }
                            "vignetting" -> if (inLens) {
                                val modelAttr = (parser.getAttributeValue(null, "model") ?: "").lowercase()
                                val focal = parser.getAttributeValue(null, "focal")?.toFloatOrNull()
                                val aperture = parser.getAttributeValue(null, "aperture")?.toFloatOrNull()
                                val dist = parser.getAttributeValue(null, "distance")?.toFloatOrNull() ?: 1000f
                                if (modelAttr == "pa" && focal != null && aperture != null) {
                                    val k1 = parser.getAttributeValue(null, "k1")?.toFloatOrNull() ?: 0f
                                    val k2 = parser.getAttributeValue(null, "k2")?.toFloatOrNull() ?: 0f
                                    val k3 = parser.getAttributeValue(null, "k3")?.toFloatOrNull() ?: 0f
                                    vigList.add(VignetteCalibrationPoint(focal, aperture, dist, k1, k2, k3))
                                } else if (modelAttr.isNotEmpty() && modelAttr != "none") {
                                    unsupportedNotes.add("Modelo de vinheta não suportado: $modelAttr ($lensModel)")
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val txt = parser.text?.trim().orEmpty()
                        if (txt.isNotEmpty()) {
                            if (inCamera) {
                                when (currentTag) {
                                    "maker" -> camMaker = txt
                                    "model" -> camModel = txt
                                    "mount" -> camMount = txt
                                    "cropfactor" -> camCrop = txt.toFloatOrNull() ?: 1.0f
                                }
                            } else if (inLens) {
                                when (currentTag) {
                                    "maker" -> lensMaker = txt
                                    "model" -> lensModel = txt
                                    "mount" -> lensMount = txt
                                    "cropfactor" -> lensCrop = txt.toFloatOrNull() ?: 1.0f
                                    "notes" -> lensNotes = txt
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        when (parser.name.lowercase()) {
                            "camera" -> {
                                if (inCamera && camMaker.isNotBlank() && camModel.isNotBlank() && camCrop in 0.25f..15f) {
                                    cameras.add(CameraProfile(camMaker, camModel, camMount, camCrop))
                                }
                                inCamera = false
                            }
                            "lens" -> {
                                if (inLens && lensModel.isNotBlank() && lenses.size < MAX_PROFILES_PER_FILE) {
                                    val focals = (distList.map { it.focalMm } + tcaList.map { it.focalMm } + vigList.map { it.focalMm })
                                    val resolvedId = lensId.ifBlank {
                                        "lf_${(lensMaker + "_" + lensModel).lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')}"
                                    }
                                    val rawProfile = LensProfile(
                                        id = resolvedId,
                                        name = if (lensMaker.isNotBlank() && !lensModel.startsWith(lensMaker, ignoreCase = true)) {
                                            "$lensMaker $lensModel"
                                        } else lensModel,
                                        maker = lensMaker.ifBlank { "Genérico" },
                                        lensModel = lensModel,
                                        mount = lensMount,
                                        cropFactor = lensCrop,
                                        minFocalMm = focals.minOrNull() ?: 0f,
                                        maxFocalMm = focals.maxOrNull() ?: 0f,
                                        distortionPoints = distList.sortedBy { it.focalMm },
                                        tcaPoints = tcaList.sortedBy { it.focalMm },
                                        vignettePoints = vigList.sortedWith(compareBy({ it.focalMm }, { it.aperture })),
                                        sourceAttribution = sourceAttribution,
                                        license = license,
                                        notes = lensNotes,
                                        isBuiltIn = markAsBuiltIn
                                    )
                                    lenses.add(validateProfile(rawProfile))
                                }
                                inLens = false
                            }
                        }
                        currentTag = ""
                    }
                }
                eventType = parser.next()
            }
        } catch (v: LensProfileValidationException) {
            throw v
        } catch (t: Throwable) {
            throw LensProfileValidationException("Falha ao interpretar XML Lensfun: ${t.localizedMessage ?: "formato inválido"}")
        }

        if (lenses.isEmpty() && cameras.isEmpty()) {
            throw LensProfileValidationException("XML Lensfun não contém câmeras nem lentes válidas.")
        }
        return ParsedLensfunDatabase(cameras, lenses, unsupportedNotes.distinct())
    }
}
