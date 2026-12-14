package com.example.xmp

import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ColorAdjustments
import com.example.domain.model.ColorChannelSettings
import com.example.domain.model.ColorGradingSettings
import com.example.domain.model.ColorWheelSettings
import com.example.domain.model.CurvePoint
import com.example.domain.model.DetailSettings
import com.example.domain.model.EffectsSettings
import com.example.domain.model.HSLSettings
import com.example.domain.model.HslColorChannel
import com.example.domain.model.LightAdjustments
import com.example.domain.model.Preset
import com.example.domain.model.PresetCategory
import com.example.domain.model.PresetSourceType
import com.example.domain.model.SyncCategory
import com.example.domain.model.ToneCurve
import com.example.domain.model.ToneCurveSettings
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs

/**
 * Secure, offline XMP preset parser for PH Studio 1.2.
 *
 * Security hardening:
 * - Rejects DOCTYPE / ENTITY declarations and external entity references prior to XML parsing (XXE protection).
 * - Caps raw XMP file size to prevent memory exhaustion / billion-laughs XML attacks.
 *
 * Transparency & photographic honesty:
 * - Maps supported Camera Raw / Lightroom-compatible parameters with documented conversion rules.
 * - Explicitly distinguishes directly mapped (`IMPORTED`) vs mathematically approximated (`APPROXIMATED`)
 *   vs unsupported (`UNSUPPORTED`) parameters (Camera profiles, Looks, AI masks, Calibration, Lens profiles,
 *   Point Color, HDR Gain Map, Upright, etc.) and reports missing external dependencies.
 */
object XmpPresetParser {

    const val MAX_XMP_BYTES = 5 * 1024 * 1024 // 5 MB

    private val FORBIDDEN_XML_PATTERNS = listOf(
        Regex("<!\\s*DOCTYPE", RegexOption.IGNORE_CASE),
        Regex("<!\\s*ENTITY", RegexOption.IGNORE_CASE),
        Regex("<!\\s*ELEMENT", RegexOption.IGNORE_CASE),
        Regex("<!\\s*ATTLIST", RegexOption.IGNORE_CASE)
    )

    private val IGNORED_METADATA_KEYS = setOf(
        "PresetType", "Cluster", "UUID", "SupportsAmount", "SupportsAmount2",
        "SupportsColor", "SupportsMonochrome", "SupportsHighDynamicRange",
        "SupportsNormalDynamicRange", "SupportsSceneReferred", "SupportsOutputReferred",
        "RequiresRGBTables", "CameraModelRestriction", "Copyright", "ContactInfo",
        "Version", "ProcessVersion", "HasSettings", "HasCrop", "AlreadyApplied",
        "ToneCurveName", "ToneCurveName2012", "Group", "Name", "ShortName",
        "SortName", "Description", "WhiteBalance", "AutoLateralCA", "RawFileName",
        "about", "parseType", "lang"
    )

    private val KNOWN_UNSUPPORTED_PREFIXES_OR_KEYS = mapOf(
        "CameraProfile" to "Perfil de câmera proprietário (não suportado nesta versão)",
        "CameraProfileDigest" to "Assinatura de perfil de câmera proprietário",
        "Look" to "Look/Perfil criativo proprietário (requer perfil externo)",
        "MaskGroupBasedCorrections" to "Máscaras avançadas / IA do Lightroom não são importadas",
        "CircularGradientBasedCorrections" to "Máscaras radiais herdadas do Lightroom",
        "GradientBasedCorrections" to "Máscaras lineares herdadas do Lightroom",
        "PaintBasedCorrections" to "Pincéis locais do Lightroom",
        "RetouchAreas" to "Correções locais / remoção de manchas",
        "PointColors" to "Cor de Ponto (Point Color) proprietária",
        "LensBlur" to "Desfoque de Lente sintético",
        "HDREditMode" to "Edição HDR (planejada para versão futura)",
        "HDRMaxValue" to "Alcance máximo HDR",
        "ShadowTint" to "Calibração de câmera (ShadowTint)",
        "RedHue" to "Calibração primária de câmera (Vermelho Matiz)",
        "RedSaturation" to "Calibração primária de câmera (Vermelho Saturação)",
        "GreenHue" to "Calibração primária de câmera (Verde Matiz)",
        "GreenSaturation" to "Calibração primária de câmera (Verde Saturação)",
        "BlueHue" to "Calibração primária de câmera (Azul Matiz)",
        "BlueSaturation" to "Calibração primária de câmera (Azul Saturação)",
        "LensProfileEnable" to "Perfil de correção óptica de lente",
        "LensProfileName" to "Perfil de lente específico",
        "LensManualDistortionAmount" to "Distorção óptica manual de lente",
        "DefringePurpleAmount" to "Remoção de aberração cromática roxa",
        "DefringeGreenAmount" to "Remoção de aberração cromática verde",
        "PerspectiveUpright" to "Geometria Upright automática",
        "PerspectiveVertical" to "Geometria de perspectiva XMP",
        "PerspectiveHorizontal" to "Geometria de perspectiva XMP",
        "ParametricShadows" to "Curva paramétrica (Sombras)",
        "ParametricDarks" to "Curva paramétrica (Escuros)",
        "ParametricLights" to "Curva paramétrica (Claros)",
        "ParametricHighlights" to "Curva paramétrica (Realces)",
        "CropTop" to "Corte XMP não aplicado automaticamente por segurança",
        "CropLeft" to "Corte XMP não aplicado automaticamente por segurança",
        "CropRight" to "Corte XMP não aplicado automaticamente por segurança",
        "CropBottom" to "Corte XMP não aplicado automaticamente por segurança"
    )

    fun parse(content: String, fallbackName: String = "Preset XMP"): XmpCompatibilityReport {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) {
            throw XmpParseException("O arquivo XMP está vazio.")
        }
        if (bytes.size > MAX_XMP_BYTES) {
            throw XmpParseException("O arquivo XMP excede o limite de segurança de 5 MB.")
        }

        val sanitizedText = content.removePrefix("\uFEFF").trim()
        if (!sanitizedText.contains("<") || !sanitizedText.contains(">")) {
            throw XmpParseException("O arquivo não contém estrutura XML/XMP válida.")
        }

        // Strict XXE / DTD rejection before invoking XML parser
        for (pattern in FORBIDDEN_XML_PATTERNS) {
            if (pattern.containsMatchIn(sanitizedText)) {
                throw XmpParseException("Arquivo XMP rejeitado por conter declarações DTD/ENTITY não permitidas por segurança.")
            }
        }

        val attrs = LinkedHashMap<String, String>()
        val lists = LinkedHashMap<String, MutableList<String>>()
        val detectedComplexElements = LinkedHashMap<String, String>()
        var extractedName: String? = null
        var extractedGroup: String? = null
        var lookName: String? = null
        var cameraProfileName: String? = null

        try {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
                runCatching { setFeature(XmlPullParser.FEATURE_VALIDATION, false) }
            }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(sanitizedText))

            var foundRdfOrXmp = false
            val elementStack = ArrayDeque<String>()
            var activeListKey: String? = null
            var inAltName = false
            var inAltGroup = false
            var insideLook = false

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val localName = parser.name ?: ""
                        elementStack.addLast(localName)

                        if (localName.equals("xmpmeta", ignoreCase = true) ||
                            localName.equals("RDF", ignoreCase = true) ||
                            localName.equals("Description", ignoreCase = true)
                        ) {
                            foundRdfOrXmp = true
                        }

                        if (localName == "Name") inAltName = true
                        if (localName == "Group") inAltGroup = true
                        if (localName == "Look") {
                            insideLook = true
                            detectedComplexElements["Look"] = "Presente"
                        }

                        // Detect complex unsupported subtrees
                        if (localName in setOf(
                                "MaskGroupBasedCorrections",
                                "CircularGradientBasedCorrections",
                                "GradientBasedCorrections",
                                "PaintBasedCorrections",
                                "RetouchAreas",
                                "PointColors",
                                "LensBlur"
                            )
                        ) {
                            detectedComplexElements[localName] = "Bloco presente no XMP"
                        }

                        // Detect curve sequence containers
                        if (localName.startsWith("ToneCurvePV2012") || localName == "ToneCurve") {
                            activeListKey = localName
                            lists.getOrPut(localName) { mutableListOf() }
                        }

                        // Extract attributes on Description or nested Look Description
                        if (localName == "Description" || localName == "Look") {
                            for (i in 0 until parser.attributeCount) {
                                val attrName = parser.getAttributeName(i) ?: continue
                                val attrVal = parser.getAttributeValue(i) ?: continue
                                if (insideLook) {
                                    if (attrName == "Name") {
                                        lookName = attrVal
                                    }
                                    continue
                                }
                                if (attrName == "CameraProfile") {
                                    cameraProfileName = attrVal
                                }
                                attrs[attrName] = attrVal
                            }
                        }
                    }

                    XmlPullParser.TEXT -> {
                        val text = parser.text?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            val current = elementStack.lastOrNull()
                            if (current == "li") {
                                when {
                                    inAltName && extractedName == null -> extractedName = text
                                    inAltGroup && extractedGroup == null -> extractedGroup = text
                                    activeListKey != null -> lists[activeListKey]?.add(text)
                                }
                            } else if (current != null && !insideLook &&
                                current !in setOf("RDF", "Description", "xmpmeta", "Seq", "Alt", "Bag")
                            ) {
                                if (current == "CameraProfile") cameraProfileName = text
                                attrs.putIfAbsent(current, text)
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        val localName = parser.name ?: ""
                        if (localName == "Name") inAltName = false
                        if (localName == "Group") inAltGroup = false
                        if (localName == "Look") insideLook = false
                        if (localName == activeListKey) activeListKey = null
                        if (elementStack.isNotEmpty()) elementStack.removeLast()
                    }
                }
                eventType = parser.next()
            }

            if (!foundRdfOrXmp) {
                throw XmpParseException("Estrutura RDF/XMP não encontrada no arquivo.")
            }
        } catch (e: XmpParseException) {
            throw e
        } catch (e: Exception) {
            throw XmpParseException("Falha ao interpretar XML do arquivo XMP: ${e.message ?: "formato inválido"}")
        }

        val presetName = (extractedName ?: attrs["Name"] ?: fallbackName)
            .removeSuffix(".xmp").removeSuffix(".XMP").trim().ifEmpty { "Preset XMP" }

        return mapParsedXmpToReport(
            presetName = presetName,
            groupName = extractedGroup,
            rawText = sanitizedText,
            attrs = attrs,
            lists = lists,
            complexElements = detectedComplexElements,
            lookName = lookName,
            cameraProfileName = cameraProfileName
        )
    }

    private fun mapParsedXmpToReport(
        presetName: String,
        groupName: String?,
        rawText: String,
        attrs: Map<String, String>,
        lists: Map<String, List<String>>,
        complexElements: Map<String, String>,
        lookName: String?,
        cameraProfileName: String?
    ): XmpCompatibilityReport {
        val imported = mutableListOf<XmpParameterReportItem>()
        val approximated = mutableListOf<XmpParameterReportItem>()
        val unsupported = mutableListOf<XmpParameterReportItem>()
        val ignored = mutableListOf<XmpParameterReportItem>()
        val missingDependencies = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        var light = LightAdjustments()
        var color = ColorAdjustments()
        var curves = ToneCurveSettings()
        var hsl = HSLSettings()
        var grading = ColorGradingSettings()
        var effects = EffectsSettings()
        var detail = DetailSettings()
        var xmpRawKelvin: Int? = null
        var xmpRawTint: Float? = null
        val includedCategories = mutableSetOf<SyncCategory>()

        // Temporary accumulators for split toning / color grading
        var splitShadowHue: Float? = null
        var splitShadowSat: Float? = null
        var splitHighlightHue: Float? = null
        var splitHighlightSat: Float? = null
        var splitBalance: Float? = null

        var cgShadowHue: Float? = null
        var cgShadowSat: Float? = null
        var cgShadowLum: Float? = null
        var cgMidHue: Float? = null
        var cgMidSat: Float? = null
        var cgMidLum: Float? = null
        var cgHighHue: Float? = null
        var cgHighSat: Float? = null
        var cgHighLum: Float? = null
        var cgGlobalHue: Float? = null
        var cgGlobalSat: Float? = null
        var cgGlobalLum: Float? = null
        var cgBlending: Float? = null
        var cgBalance: Float? = null

        fun recordImported(key: String, label: String, raw: String, note: String = "") {
            imported += XmpParameterReportItem(key, label, raw, XmpParameterStatus.IMPORTED, note)
        }

        fun recordApprox(key: String, label: String, raw: String, note: String) {
            approximated += XmpParameterReportItem(key, label, raw, XmpParameterStatus.APPROXIMATED, note)
        }

        fun recordUnsupported(key: String, label: String, raw: String, note: String) {
            unsupported += XmpParameterReportItem(key, label, raw, XmpParameterStatus.UNSUPPORTED, note)
        }

        fun parseF(raw: String): Float? = raw.trim().removePrefix("+").toFloatOrNull()

        // 1. Process scalar attributes
        for ((key, raw) in attrs) {
            if (key in IGNORED_METADATA_KEYS) {
                ignored += XmpParameterReportItem(key, key, raw, XmpParameterStatus.IGNORED_METADATA)
                continue
            }

            // HSL 24 channels: HueAdjustment*, SaturationAdjustment*, LuminanceAdjustment*
            val hslMapped = mapHslAttribute(key, raw, hsl)
            if (hslMapped != null) {
                hsl = hslMapped.first
                includedCategories += SyncCategory.HSL
                recordImported(key, hslMapped.second, raw, "Mapeado diretamente (-100..+100)")
                continue
            }

            when (key) {
                // Light
                "Exposure2012", "Exposure" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        light = light.copy(exposure = v.coerceIn(-5f, 5f))
                        includedCategories += SyncCategory.LIGHT
                        recordImported(key, "Exposição (EV)", raw, "Mapeado diretamente em EV (-5..+5)")
                    }
                }
                "Contrast2012", "Contrast" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        light = light.copy(contrast = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.LIGHT
                        recordImported(key, "Contraste", raw, "Mapeado diretamente (-100..+100)")
                    }
                }
                "Highlights2012", "HighlightRecovery" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        light = light.copy(highlights = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.LIGHT
                        recordImported(key, "Realces", raw, "Mapeado diretamente (-100..+100)")
                    }
                }
                "Shadows2012", "FillLight" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        light = light.copy(shadows = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.LIGHT
                        recordImported(key, "Sombras", raw, "Mapeado diretamente (-100..+100)")
                    }
                }
                "Whites2012" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        light = light.copy(whites = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.LIGHT
                        recordImported(key, "Brancos", raw, "Mapeado diretamente (-100..+100)")
                    }
                }
                "Blacks2012", "Shadows" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        light = light.copy(blacks = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.LIGHT
                        recordImported(key, "Pretos", raw, "Mapeado diretamente (-100..+100)")
                    }
                }

                // White Balance & Color
                "IncrementalTemperature" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        color = color.copy(temperature = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.COLOR
                        recordImported(key, "Temperatura (Relativa)", raw, "Mapeado diretamente (-100..+100)")
                    }
                }
                "Temperature" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        if (v > 1000f) {
                            // Absolute Kelvin value from RAW preset:
                            // Stored verbatim for direct RAW development routing AND mapped to relative sRGB for JPEG/PNG/HEIC
                            xmpRawKelvin = v.toInt().coerceIn(2000, 12000)
                            val mapped = (((v - 5500f) / 3500f) * 100f).coerceIn(-100f, 100f)
                            color = color.copy(temperature = mapped)
                            includedCategories += SyncCategory.COLOR
                            recordApprox(
                                key,
                                "Temperatura (Kelvin RAW)",
                                "${v.toInt()} K",
                                "Aplicada diretamente em Kelvin na revelação RAW; aproximada em escala relativa para JPEG/PNG/HEIC (${mapped.toInt()})"
                            )
                        } else {
                            color = color.copy(temperature = v.coerceIn(-100f, 100f))
                            includedCategories += SyncCategory.COLOR
                            recordImported(key, "Temperatura", raw, "Mapeado diretamente (-100..+100)")
                        }
                    }
                }
                "IncrementalTint", "Tint" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        xmpRawTint = v.coerceIn(-150f, 150f)
                        val mapped = (v / 1.5f).coerceIn(-100f, 100f)
                        color = color.copy(tint = mapped)
                        includedCategories += SyncCategory.COLOR
                        if (abs(v) > 100f) {
                            recordApprox(key, "Matiz (Tint)", raw, "Aplicada diretamente no RAW (-150..+150) e reescalada para -100..+100 em 8-bit")
                        } else {
                            recordImported(key, "Matiz (Tint)", raw, "Mapeado para -100..+100")
                        }
                    }
                }
                "Vibrance" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        color = color.copy(vibrance = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.COLOR
                        recordImported(key, "Vibração", raw, "Mapeado diretamente (-100..+100)")
                    }
                }
                "Saturation" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        color = color.copy(saturation = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.COLOR
                        recordImported(key, "Saturação", raw, "Mapeado diretamente (-100..+100)")
                    }
                }
                "ConvertToGrayscale" -> {
                    val bw = raw.equals("True", ignoreCase = true)
                    color = color.copy(isBlackAndWhite = bw)
                    includedCategories += SyncCategory.COLOR
                    recordImported(key, "Preto e Branco", raw, "Ativa conversão monocromática")
                }

                // Effects
                "Clarity2012", "Clarity" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        effects = effects.copy(clarity = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordApprox(key, "Claridade", raw, "Aproximado pelo filtro de contraste local do PH Studio")
                    }
                }
                "Texture" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        effects = effects.copy(texture = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordApprox(key, "Textura", raw, "Aproximado pelo filtro de microtextura do PH Studio")
                    }
                }
                "Dehaze" -> {
                    val v = parseF(raw)
                    if (v != null) {
                        effects = effects.copy(dehaze = v.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordApprox(key, "Desembaçar", raw, "Aproximado pelo modelo de contraste atmosférico do PH Studio")
                    }
                }
                "GrainAmount" -> {
                    parseF(raw)?.let {
                        effects = effects.copy(grainAmount = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordImported(key, "Granulação (Intensidade)", raw)
                    }
                }
                "GrainSize" -> {
                    parseF(raw)?.let {
                        effects = effects.copy(grainSize = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordImported(key, "Granulação (Tamanho)", raw)
                    }
                }
                "GrainFrequency" -> {
                    parseF(raw)?.let {
                        effects = effects.copy(grainRoughness = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordImported(key, "Granulação (Aspereza)", raw)
                    }
                }
                "PostCropVignetteAmount" -> {
                    parseF(raw)?.let {
                        effects = effects.copy(vignetteAmount = it.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordImported(key, "Vinheta (Intensidade)", raw)
                    }
                }
                "PostCropVignetteMidpoint" -> {
                    parseF(raw)?.let {
                        effects = effects.copy(vignetteMidpoint = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordImported(key, "Vinheta (Ponto médio)", raw)
                    }
                }
                "PostCropVignetteRoundness" -> {
                    parseF(raw)?.let {
                        effects = effects.copy(vignetteRoundness = it.coerceIn(-100f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordImported(key, "Vinheta (Arredondamento)", raw)
                    }
                }
                "PostCropVignetteFeather" -> {
                    parseF(raw)?.let {
                        effects = effects.copy(vignetteFeather = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordImported(key, "Vinheta (Difusão)", raw)
                    }
                }
                "PostCropVignetteHighlightContrast" -> {
                    parseF(raw)?.let {
                        effects = effects.copy(vignetteHighlights = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.EFFECTS
                        recordImported(key, "Vinheta (Realces)", raw)
                    }
                }

                // Detail
                "Sharpness" -> {
                    parseF(raw)?.let {
                        detail = detail.copy(sharpening = it.coerceIn(0f, 150f))
                        includedCategories += SyncCategory.DETAIL
                        recordImported(key, "Nitidez", raw)
                    }
                }
                "SharpenRadius" -> {
                    parseF(raw)?.let {
                        detail = detail.copy(sharpeningRadius = it.coerceIn(0.5f, 3.0f))
                        includedCategories += SyncCategory.DETAIL
                        recordImported(key, "Nitidez (Raio)", raw)
                    }
                }
                "SharpenDetail" -> {
                    parseF(raw)?.let {
                        detail = detail.copy(detailEnhancement = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.DETAIL
                        recordImported(key, "Nitidez (Detalhe)", raw)
                    }
                }
                "SharpenEdgeMasking" -> {
                    parseF(raw)?.let {
                        detail = detail.copy(sharpeningMasking = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.DETAIL
                        recordImported(key, "Nitidez (Máscara de borda)", raw)
                    }
                }
                "LuminanceSmoothing" -> {
                    parseF(raw)?.let {
                        detail = detail.copy(luminanceNoiseReduction = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.DETAIL
                        recordApprox(key, "Redução de Ruído (Luminância)", raw, "Aproximado pelo filtro de redução de ruído do PH Studio")
                    }
                }
                "ColorNoiseReduction" -> {
                    parseF(raw)?.let {
                        detail = detail.copy(colorNoiseReduction = it.coerceIn(0f, 100f))
                        includedCategories += SyncCategory.DETAIL
                        recordApprox(key, "Redução de Ruído (Cor)", raw, "Aproximado pelo filtro cromático do PH Studio")
                    }
                }

                // Split Toning (legacy) & Color Grading (modern)
                "SplitToningShadowHue" -> parseF(raw)?.let { splitShadowHue = it; recordImported(key, "Split Toning (Sombras Matiz)", raw) }
                "SplitToningShadowSaturation" -> parseF(raw)?.let { splitShadowSat = it; recordImported(key, "Split Toning (Sombras Saturação)", raw) }
                "SplitToningHighlightHue" -> parseF(raw)?.let { splitHighlightHue = it; recordImported(key, "Split Toning (Realces Matiz)", raw) }
                "SplitToningHighlightSaturation" -> parseF(raw)?.let { splitHighlightSat = it; recordImported(key, "Split Toning (Realces Saturação)", raw) }
                "SplitToningBalance" -> parseF(raw)?.let { splitBalance = it; recordImported(key, "Split Toning (Equilíbrio)", raw) }

                "ColorGradeShadowHue" -> parseF(raw)?.let { cgShadowHue = it; recordImported(key, "Color Grading (Sombras Matiz)", raw) }
                "ColorGradeShadowSat" -> parseF(raw)?.let { cgShadowSat = it; recordImported(key, "Color Grading (Sombras Saturação)", raw) }
                "ColorGradeShadowLum" -> parseF(raw)?.let { cgShadowLum = it; recordImported(key, "Color Grading (Sombras Luminância)", raw) }
                "ColorGradeMidtoneHue" -> parseF(raw)?.let { cgMidHue = it; recordImported(key, "Color Grading (Meios-tons Matiz)", raw) }
                "ColorGradeMidtoneSat" -> parseF(raw)?.let { cgMidSat = it; recordImported(key, "Color Grading (Meios-tons Saturação)", raw) }
                "ColorGradeMidtoneLum" -> parseF(raw)?.let { cgMidLum = it; recordImported(key, "Color Grading (Meios-tons Luminância)", raw) }
                "ColorGradeHighlightHue" -> parseF(raw)?.let { cgHighHue = it; recordImported(key, "Color Grading (Realces Matiz)", raw) }
                "ColorGradeHighlightSat" -> parseF(raw)?.let { cgHighSat = it; recordImported(key, "Color Grading (Realces Saturação)", raw) }
                "ColorGradeHighlightLum" -> parseF(raw)?.let { cgHighLum = it; recordImported(key, "Color Grading (Realces Luminância)", raw) }
                "ColorGradeGlobalHue" -> parseF(raw)?.let { cgGlobalHue = it; recordImported(key, "Color Grading (Global Matiz)", raw) }
                "ColorGradeGlobalSat" -> parseF(raw)?.let { cgGlobalSat = it; recordImported(key, "Color Grading (Global Saturação)", raw) }
                "ColorGradeGlobalLum" -> parseF(raw)?.let { cgGlobalLum = it; recordImported(key, "Color Grading (Global Luminância)", raw) }
                "ColorGradeBlending" -> parseF(raw)?.let { cgBlending = it; recordImported(key, "Color Grading (Mesclagem)", raw) }
                "ColorGradeBalance" -> parseF(raw)?.let { cgBalance = it; recordImported(key, "Color Grading (Equilíbrio)", raw) }

                else -> {
                    val knownNote = KNOWN_UNSUPPORTED_PREFIXES_OR_KEYS[key]
                        ?: KNOWN_UNSUPPORTED_PREFIXES_OR_KEYS.entries.firstOrNull { key.startsWith(it.key) }?.value
                    if (knownNote != null) {
                        recordUnsupported(key, key, raw, knownNote)
                    } else if (isLikelyMetadataAttribute(key)) {
                        ignored += XmpParameterReportItem(key, key, raw, XmpParameterStatus.IGNORED_METADATA)
                    } else {
                        recordUnsupported(key, key, raw, "Parâmetro XMP proprietário ou sem equivalente direto no PH Studio")
                    }
                }
            }
        }

        // Consolidate Split Toning / Color Grading
        val hasAnyGrading = listOf(
            splitShadowHue, splitShadowSat, splitHighlightHue, splitHighlightSat, splitBalance,
            cgShadowHue, cgShadowSat, cgShadowLum, cgMidHue, cgMidSat, cgMidLum,
            cgHighHue, cgHighSat, cgHighLum, cgGlobalHue, cgGlobalSat, cgGlobalLum,
            cgBlending, cgBalance
        ).any { it != null }

        if (hasAnyGrading) {
            grading = ColorGradingSettings(
                shadows = ColorWheelSettings(
                    hue = (cgShadowHue ?: splitShadowHue ?: 0f).coerceIn(0f, 360f),
                    saturation = (cgShadowSat ?: splitShadowSat ?: 0f).coerceIn(0f, 100f),
                    luminance = (cgShadowLum ?: 0f).coerceIn(-100f, 100f)
                ),
                midtones = ColorWheelSettings(
                    hue = (cgMidHue ?: 0f).coerceIn(0f, 360f),
                    saturation = (cgMidSat ?: 0f).coerceIn(0f, 100f),
                    luminance = (cgMidLum ?: 0f).coerceIn(-100f, 100f)
                ),
                highlights = ColorWheelSettings(
                    hue = (cgHighHue ?: splitHighlightHue ?: 0f).coerceIn(0f, 360f),
                    saturation = (cgHighSat ?: splitHighlightSat ?: 0f).coerceIn(0f, 100f),
                    luminance = (cgHighLum ?: 0f).coerceIn(-100f, 100f)
                ),
                global = ColorWheelSettings(
                    hue = (cgGlobalHue ?: 0f).coerceIn(0f, 360f),
                    saturation = (cgGlobalSat ?: 0f).coerceIn(0f, 100f),
                    luminance = (cgGlobalLum ?: 0f).coerceIn(-100f, 100f)
                ),
                blending = (cgBlending ?: 50f).coerceIn(0f, 100f),
                balance = (cgBalance ?: splitBalance ?: 0f).coerceIn(-100f, 100f)
            )
            includedCategories += SyncCategory.COLOR_GRADING
        }

        // 2. Process Tone Curves (ToneCurvePV2012, Red, Green, Blue)
        fun parseCurvePoints(items: List<String>): ToneCurve? {
            val pts = items.mapNotNull { entry ->
                val parts = entry.split(",")
                if (parts.size != 2) return@mapNotNull null
                val x = parts[0].trim().toFloatOrNull() ?: return@mapNotNull null
                val y = parts[1].trim().toFloatOrNull() ?: return@mapNotNull null
                CurvePoint((x / 255f).coerceIn(0f, 1f), (y / 255f).coerceIn(0f, 1f))
            }.sortedBy { it.x }
            return if (pts.size >= 2) ToneCurve(pts) else null
        }

        for ((curveKey, items) in lists) {
            val parsedCurve = parseCurvePoints(items) ?: continue
            when (curveKey) {
                "ToneCurvePV2012", "ToneCurve" -> {
                    curves = curves.copy(master = parsedCurve)
                    includedCategories += SyncCategory.CURVES
                    recordImported(curveKey, "Curva de Tons (Master)", "${parsedCurve.points.size} pontos")
                }
                "ToneCurvePV2012Red" -> {
                    curves = curves.copy(red = parsedCurve)
                    includedCategories += SyncCategory.CURVES
                    recordImported(curveKey, "Curva de Tons (Vermelho)", "${parsedCurve.points.size} pontos")
                }
                "ToneCurvePV2012Green" -> {
                    curves = curves.copy(green = parsedCurve)
                    includedCategories += SyncCategory.CURVES
                    recordImported(curveKey, "Curva de Tons (Verde)", "${parsedCurve.points.size} pontos")
                }
                "ToneCurvePV2012Blue" -> {
                    curves = curves.copy(blue = parsedCurve)
                    includedCategories += SyncCategory.CURVES
                    recordImported(curveKey, "Curva de Tons (Azul)", "${parsedCurve.points.size} pontos")
                }
            }
        }

        // 3. Process complex unsupported elements & missing dependencies
        for ((elem, desc) in complexElements) {
            val note = KNOWN_UNSUPPORTED_PREFIXES_OR_KEYS[elem] ?: desc
            recordUnsupported(elem, elem, desc, note)
        }

        if (!lookName.isNullOrBlank()) {
            missingDependencies += "Perfil/Look criativo externo: \"$lookName\""
            warnings += "Este XMP referencia o Look \"$lookName\", que não é incluído nem replicado automaticamente no PH Studio."
        }
        if (!cameraProfileName.isNullOrBlank() &&
            !cameraProfileName.equals("Adobe Standard", ignoreCase = true) &&
            !cameraProfileName.equals("Embedded", ignoreCase = true)
        ) {
            missingDependencies += "Perfil de câmera: \"$cameraProfileName\""
        }

        if (imported.isEmpty() && approximated.isEmpty()) {
            warnings += "Nenhum parâmetro de edição compatível foi encontrado neste arquivo XMP."
        }

        val adjustments = AdjustmentSettings(
            light = light,
            color = color,
            curves = curves,
            hsl = hsl,
            colorGrading = grading,
            effects = effects,
            detail = detail,
            xmpRawKelvin = xmpRawKelvin,
            xmpRawTint = xmpRawTint
        )

        val sha256 = sha256Hex(rawText.toByteArray(Charsets.UTF_8))
        val description = buildString {
            append("Importado via XMP")
            if (!groupName.isNullOrBlank()) append(" • Grupo: $groupName")
            val total = imported.size + approximated.size + unsupported.size
            if (total > 0) {
                append(" • ${imported.size} importados")
                if (approximated.isNotEmpty()) append(", ${approximated.size} aproximados")
                if (unsupported.isNotEmpty()) append(", ${unsupported.size} não suportados")
            }
        }

        val convertedPreset = Preset(
            id = "xmp_${UUID.randomUUID()}",
            name = presetName,
            category = PresetCategory.CUSTOM,
            customCategoryName = groupName?.trim()?.takeIf { it.isNotEmpty() } ?: "XMP",
            description = description,
            adjustments = adjustments,
            isBuiltIn = false,
            isFavorite = false,
            sourceType = PresetSourceType.XMP_IMPORTED,
            contentHash = sha256,
            createdAt = System.currentTimeMillis(),
            includedCategories = includedCategories.ifEmpty {
                setOf(SyncCategory.LIGHT, SyncCategory.COLOR)
            }
        )

        return XmpCompatibilityReport(
            presetName = presetName,
            groupName = groupName,
            sourceSha256 = sha256,
            importedParameters = imported,
            approximatedParameters = approximated,
            unsupportedParameters = unsupported,
            ignoredMetadata = ignored,
            missingDependencies = missingDependencies,
            warnings = warnings,
            convertedAdjustments = adjustments,
            convertedPreset = convertedPreset
        )
    }

    private fun mapHslAttribute(
        key: String,
        raw: String,
        current: HSLSettings
    ): Pair<HSLSettings, String>? {
        val value = raw.trim().removePrefix("+").toFloatOrNull()?.coerceIn(-100f, 100f) ?: return null
        val (component, suffix) = when {
            key.startsWith("HueAdjustment") -> "hue" to key.removePrefix("HueAdjustment")
            key.startsWith("SaturationAdjustment") -> "sat" to key.removePrefix("SaturationAdjustment")
            key.startsWith("LuminanceAdjustment") -> "lum" to key.removePrefix("LuminanceAdjustment")
            else -> return null
        }
        val (channel, channelLabel) = when (suffix) {
            "Red" -> HslColorChannel.RED to "Vermelho"
            "Orange" -> HslColorChannel.ORANGE to "Laranja"
            "Yellow" -> HslColorChannel.YELLOW to "Amarelo"
            "Green" -> HslColorChannel.GREEN to "Verde"
            "Aqua" -> HslColorChannel.AQUA to "Ciano"
            "Blue" -> HslColorChannel.BLUE to "Azul"
            "Purple" -> HslColorChannel.PURPLE to "Roxo"
            "Magenta" -> HslColorChannel.MAGENTA to "Magenta"
            else -> return null
        }
        val prev = current.get(channel)
        val updatedChannel: ColorChannelSettings = when (component) {
            "hue" -> prev.copy(hue = value)
            "sat" -> prev.copy(saturation = value)
            else -> prev.copy(luminance = value)
        }
        val compLabel = when (component) {
            "hue" -> "Matiz"
            "sat" -> "Saturação"
            else -> "Luminância"
        }
        return current.withChannel(channel, updatedChannel) to "HSL $channelLabel ($compLabel)"
    }

    private fun isLikelyMetadataAttribute(key: String): Boolean {
        val lower = key.lowercase()
        return lower.startsWith("xmlns") ||
            lower.contains("version") ||
            lower.contains("uuid") ||
            lower.contains("digest") ||
            lower.startsWith("supports") ||
            lower == "schema"
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
