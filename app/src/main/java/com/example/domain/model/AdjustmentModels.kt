package com.example.domain.model

import com.squareup.moshi.JsonClass
import kotlin.math.abs

@JsonClass(generateAdapter = true)
data class LightAdjustments(
    val exposure: Float = 0f,      // -5.0 EV .. +5.0 EV
    val brightness: Float = 0f,    // -100 .. +100
    val contrast: Float = 0f,      // -100 .. +100
    val highlights: Float = 0f,    // -100 .. +100
    val shadows: Float = 0f,       // -100 .. +100
    val whites: Float = 0f,        // -100 .. +100
    val blacks: Float = 0f,        // -100 .. +100
    val gamma: Float = 0f          // -100 .. +100 (maps to 0.5..2.0)
) {
    fun isNeutral(): Boolean =
        exposure == 0f && brightness == 0f && contrast == 0f &&
            highlights == 0f && shadows == 0f && whites == 0f &&
            blacks == 0f && gamma == 0f

    fun scaled(factor: Float): LightAdjustments = LightAdjustments(
        exposure = (exposure * factor).coerceIn(-5f, 5f),
        brightness = (brightness * factor).coerceIn(-100f, 100f),
        contrast = (contrast * factor).coerceIn(-100f, 100f),
        highlights = (highlights * factor).coerceIn(-100f, 100f),
        shadows = (shadows * factor).coerceIn(-100f, 100f),
        whites = (whites * factor).coerceIn(-100f, 100f),
        blacks = (blacks * factor).coerceIn(-100f, 100f),
        gamma = (gamma * factor).coerceIn(-100f, 100f)
    )
}

@JsonClass(generateAdapter = true)
data class ColorAdjustments(
    val temperature: Float = 0f,   // -100 (cool) .. +100 (warm)
    val tint: Float = 0f,          // -100 (green) .. +100 (magenta)
    val vibrance: Float = 0f,      // -100 .. +100
    val saturation: Float = 0f,    // -100 .. +100
    val isBlackAndWhite: Boolean = false
) {
    fun isNeutral(): Boolean =
        temperature == 0f && tint == 0f && vibrance == 0f &&
            saturation == 0f && !isBlackAndWhite

    fun scaled(factor: Float): ColorAdjustments = ColorAdjustments(
        temperature = (temperature * factor).coerceIn(-100f, 100f),
        tint = (tint * factor).coerceIn(-100f, 100f),
        vibrance = (vibrance * factor).coerceIn(-100f, 100f),
        saturation = (saturation * factor).coerceIn(-100f, 100f),
        isBlackAndWhite = isBlackAndWhite && factor > 0.05f
    )
}

@JsonClass(generateAdapter = true)
data class CurvePoint(
    val x: Float, // 0f..1f
    val y: Float  // 0f..1f
)

@JsonClass(generateAdapter = true)
data class ToneCurve(
    val points: List<CurvePoint> = defaultPoints()
) {
    fun isNeutral(): Boolean =
        points.size == 2 &&
            abs(points[0].x) < 0.001f && abs(points[0].y) < 0.001f &&
            abs(points[1].x - 1f) < 0.001f && abs(points[1].y - 1f) < 0.001f

    fun scaled(factor: Float): ToneCurve {
        if (isNeutral()) return this
        return ToneCurve(
            points = points.map { pt ->
                val deltaY = pt.y - pt.x
                CurvePoint(pt.x, (pt.x + deltaY * factor).coerceIn(0f, 1f))
            }
        )
    }

    companion object {
        fun defaultPoints(): List<CurvePoint> = listOf(
            CurvePoint(0f, 0f),
            CurvePoint(1f, 1f)
        )
    }
}

@JsonClass(generateAdapter = true)
data class ToneCurveSettings(
    val master: ToneCurve = ToneCurve(),
    val red: ToneCurve = ToneCurve(),
    val green: ToneCurve = ToneCurve(),
    val blue: ToneCurve = ToneCurve()
) {
    fun isNeutral(): Boolean =
        master.isNeutral() && red.isNeutral() && green.isNeutral() && blue.isNeutral()

    fun scaled(factor: Float): ToneCurveSettings = ToneCurveSettings(
        master = master.scaled(factor),
        red = red.scaled(factor),
        green = green.scaled(factor),
        blue = blue.scaled(factor)
    )
}

enum class HslColorChannel(val centerHueDeg: Float) {
    RED(0f),
    ORANGE(30f),
    YELLOW(60f),
    GREEN(120f),
    AQUA(180f),
    BLUE(235f),
    PURPLE(275f),
    MAGENTA(320f)
}

@JsonClass(generateAdapter = true)
data class ColorChannelSettings(
    val hue: Float = 0f,        // -100 .. +100 (maps to -30°..+30°)
    val saturation: Float = 0f, // -100 .. +100
    val luminance: Float = 0f   // -100 .. +100
) {
    fun isNeutral(): Boolean = hue == 0f && saturation == 0f && luminance == 0f

    fun scaled(factor: Float): ColorChannelSettings = ColorChannelSettings(
        hue = (hue * factor).coerceIn(-100f, 100f),
        saturation = (saturation * factor).coerceIn(-100f, 100f),
        luminance = (luminance * factor).coerceIn(-100f, 100f)
    )
}

@JsonClass(generateAdapter = true)
data class HSLSettings(
    val red: ColorChannelSettings = ColorChannelSettings(),
    val orange: ColorChannelSettings = ColorChannelSettings(),
    val yellow: ColorChannelSettings = ColorChannelSettings(),
    val green: ColorChannelSettings = ColorChannelSettings(),
    val aqua: ColorChannelSettings = ColorChannelSettings(),
    val blue: ColorChannelSettings = ColorChannelSettings(),
    val purple: ColorChannelSettings = ColorChannelSettings(),
    val magenta: ColorChannelSettings = ColorChannelSettings()
) {
    fun get(channel: HslColorChannel): ColorChannelSettings = when (channel) {
        HslColorChannel.RED -> red
        HslColorChannel.ORANGE -> orange
        HslColorChannel.YELLOW -> yellow
        HslColorChannel.GREEN -> green
        HslColorChannel.AQUA -> aqua
        HslColorChannel.BLUE -> blue
        HslColorChannel.PURPLE -> purple
        HslColorChannel.MAGENTA -> magenta
    }

    fun withChannel(channel: HslColorChannel, value: ColorChannelSettings): HSLSettings = when (channel) {
        HslColorChannel.RED -> copy(red = value)
        HslColorChannel.ORANGE -> copy(orange = value)
        HslColorChannel.YELLOW -> copy(yellow = value)
        HslColorChannel.GREEN -> copy(green = value)
        HslColorChannel.AQUA -> copy(aqua = value)
        HslColorChannel.BLUE -> copy(blue = value)
        HslColorChannel.PURPLE -> copy(purple = value)
        HslColorChannel.MAGENTA -> copy(magenta = value)
    }

    fun isNeutral(): Boolean =
        red.isNeutral() && orange.isNeutral() && yellow.isNeutral() &&
            green.isNeutral() && aqua.isNeutral() && blue.isNeutral() &&
            purple.isNeutral() && magenta.isNeutral()

    fun scaled(factor: Float): HSLSettings = HSLSettings(
        red = red.scaled(factor),
        orange = orange.scaled(factor),
        yellow = yellow.scaled(factor),
        green = green.scaled(factor),
        aqua = aqua.scaled(factor),
        blue = blue.scaled(factor),
        purple = purple.scaled(factor),
        magenta = magenta.scaled(factor)
    )
}

@JsonClass(generateAdapter = true)
data class ColorWheelSettings(
    val hue: Float = 0f,        // 0..360 degrees
    val saturation: Float = 0f, // 0..100
    val luminance: Float = 0f   // -100..+100
) {
    fun isNeutral(): Boolean = saturation == 0f && luminance == 0f

    fun scaled(factor: Float): ColorWheelSettings = ColorWheelSettings(
        hue = hue,
        saturation = (saturation * factor).coerceIn(0f, 100f),
        luminance = (luminance * factor).coerceIn(-100f, 100f)
    )
}

@JsonClass(generateAdapter = true)
data class ColorGradingSettings(
    val shadows: ColorWheelSettings = ColorWheelSettings(),
    val midtones: ColorWheelSettings = ColorWheelSettings(),
    val highlights: ColorWheelSettings = ColorWheelSettings(),
    val global: ColorWheelSettings = ColorWheelSettings(),
    val blending: Float = 50f,  // 0..100
    val balance: Float = 0f,    // -100..+100
    val intensity: Float = 100f // 0..100
) {
    fun isNeutral(): Boolean =
        shadows.isNeutral() && midtones.isNeutral() &&
            highlights.isNeutral() && global.isNeutral()

    fun scaled(factor: Float): ColorGradingSettings = copy(
        shadows = shadows.scaled(factor),
        midtones = midtones.scaled(factor),
        highlights = highlights.scaled(factor),
        global = global.scaled(factor)
    )
}

@JsonClass(generateAdapter = true)
data class EffectsSettings(
    val texture: Float = 0f,             // -100..+100
    val clarity: Float = 0f,             // -100..+100
    val dehaze: Float = 0f,              // -100..+100
    val vignetteAmount: Float = 0f,      // -100 (darken) .. +100 (brighten)
    val vignetteMidpoint: Float = 50f,   // 0..100
    val vignetteRoundness: Float = 0f,   // -100..+100
    val vignetteFeather: Float = 50f,    // 0..100
    val vignetteHighlights: Float = 50f, // 0..100
    val grainAmount: Float = 0f,         // 0..100
    val grainSize: Float = 35f,          // 0..100
    val grainRoughness: Float = 50f,     // 0..100
    val matte: Float = 0f,               // 0..100
    val softGlow: Float = 0f             // 0..100
) {
    fun isNeutral(): Boolean =
        texture == 0f && clarity == 0f && dehaze == 0f &&
            vignetteAmount == 0f && grainAmount == 0f &&
            matte == 0f && softGlow == 0f

    fun scaled(factor: Float): EffectsSettings = copy(
        texture = (texture * factor).coerceIn(-100f, 100f),
        clarity = (clarity * factor).coerceIn(-100f, 100f),
        dehaze = (dehaze * factor).coerceIn(-100f, 100f),
        vignetteAmount = (vignetteAmount * factor).coerceIn(-100f, 100f),
        grainAmount = (grainAmount * factor).coerceIn(0f, 100f),
        matte = (matte * factor).coerceIn(0f, 100f),
        softGlow = (softGlow * factor).coerceIn(0f, 100f)
    )
}

@JsonClass(generateAdapter = true)
data class DetailSettings(
    val sharpening: Float = 0f,             // 0..150
    val sharpeningRadius: Float = 1.0f,     // 0.5..3.0
    val detailEnhancement: Float = 25f,     // 0..100
    val sharpeningMasking: Float = 0f,      // 0..100
    val luminanceNoiseReduction: Float = 0f,// 0..100
    val colorNoiseReduction: Float = 0f     // 0..100
) {
    fun isNeutral(): Boolean =
        sharpening == 0f && luminanceNoiseReduction == 0f && colorNoiseReduction == 0f

    fun scaled(factor: Float): DetailSettings = copy(
        sharpening = (sharpening * factor).coerceIn(0f, 150f),
        luminanceNoiseReduction = (luminanceNoiseReduction * factor).coerceIn(0f, 100f),
        colorNoiseReduction = (colorNoiseReduction * factor).coerceIn(0f, 100f)
    )
}

enum class AspectRatioPreset(val labelPt: String, val ratio: Float?) {
    ORIGINAL("Original", null),
    FREE("Livre", null),
    SQUARE_1_1("1:1", 1f),
    IG_PORTRAIT_4_5("4:5", 4f / 5f),
    PHOTO_3_2("3:2", 3f / 2f),
    PHOTO_2_3("2:3", 2f / 3f),
    CLASSIC_4_3("4:3", 4f / 3f),
    WIDE_16_9("16:9", 16f / 9f),
    STORIES_9_16("9:16", 9f / 16f),
    CINEMA_21_9("21:9", 21f / 9f)
}

@JsonClass(generateAdapter = true)
data class CropSettings(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
    val aspectRatioPreset: AspectRatioPreset = AspectRatioPreset.ORIGINAL,
    val rotationDegrees: Int = 0,       // 0, 90, 180, 270
    val straightenDegrees: Float = 0f,  // -45..+45
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false
) {
    fun isNeutral(): Boolean =
        left <= 0.001f && top <= 0.001f && right >= 0.999f && bottom >= 0.999f &&
            rotationDegrees == 0 && abs(straightenDegrees) < 0.01f &&
            !flipHorizontal && !flipVertical
}

@JsonClass(generateAdapter = true)
data class GeometrySettings(
    val verticalPerspective: Float = 0f,       // -45..+45 (backward-compatible with -100..+100)
    val horizontalPerspective: Float = 0f,     // -45..+45
    val rotationDegrees: Float = 0f,           // -45..+45 fine leveling/rotation
    val aspectRatioCorrection: Float = 0f,     // -100..+100
    val horizontalShift: Float = 0f,           // -100..+100
    val verticalShift: Float = 0f,             // -100..+100
    val scale: Float = 1.0f,                   // 0.7..1.6
    val autoCrop: Boolean = true,
    val constrainBounds: Boolean = true,
    val gridOpacity: Float = 0.45f,            // 0..1 overlay opacity
    val guidedLines: List<GeometryGuideLine> = emptyList(),
    /** Optional 9-element row-major forward rectifying homography solved from [guidedLines]. */
    val guidedHomography: List<Float> = emptyList()
) {
    fun isNeutral(): Boolean =
        abs(verticalPerspective) < 0.01f &&
            abs(horizontalPerspective) < 0.01f &&
            abs(rotationDegrees) < 0.01f &&
            abs(aspectRatioCorrection) < 0.05f &&
            abs(horizontalShift) < 0.05f &&
            abs(verticalShift) < 0.05f &&
            abs(scale - 1.0f) < 0.001f &&
            guidedHomography.size != 9
}

enum class MaskType(val displayLabelPt: String, val isAiMask: Boolean = false) {
    LINEAR_GRADIENT("Gradiente Linear"),
    RADIAL_GRADIENT("Gradiente Radial"),
    BRUSH("Pincel Manual"),
    LUMINANCE_RANGE("Luminância"),
    COLOR_RANGE("Faixa de Cor"),
    AI_SUBJECT("Assunto IA", isAiMask = true),
    AI_PERSON("Pessoa IA", isAiMask = true),
    AI_BACKGROUND("Fundo IA", isAiMask = true),
    AI_SKY("Céu", isAiMask = true),
    AI_OBJECT("Objeto IA", isAiMask = true),
    COMPOSITE("Composta", isAiMask = true)
}

enum class MaskCompositionOp(val labelPt: String, val symbol: String) {
    ADD("Somar", "+"),
    SUBTRACT("Subtrair", "−"),
    INTERSECT("Interseção", "∩")
}

enum class MaskOverlayMode(val labelPt: String) {
    RED_TINT("Rubi"),
    GREEN_TINT("Verde"),
    BLACK_WHITE_ALPHA("Alfa P/B"),
    OUTLINE("Contorno")
}

@JsonClass(generateAdapter = true)
data class BrushPoint(
    val x: Float,      // 0..1
    val y: Float,      // 0..1
    val radius: Float, // 0.02..0.25 normalized
    val feather: Float = 0.5f,
    val isEraser: Boolean = false
)

@JsonClass(generateAdapter = true)
data class MaskRefinementSettings(
    val featherRadius: Float = 0f,     // 0..24 px in mask space
    val expandContract: Float = 0f,    // -12..+12 px morphological erode/dilate
    val edgeSmoothness: Float = 0f,    // 0..100 guided edge-aware refinement
    val threshold: Float = 0.5f,       // 0.05..0.95 confidence midpoint
    val contrast: Float = 0f,          // -100..+100 matte edge crispness
    val density: Float = 100f          // 0..100 overall mask density
) {
    fun isDefault(): Boolean =
        featherRadius == 0f && expandContract == 0f && edgeSmoothness == 0f &&
            abs(threshold - 0.5f) < 0.001f && contrast == 0f && abs(density - 100f) < 0.01f
}

@JsonClass(generateAdapter = true)
data class MaskSubComponent(
    val id: String,
    val name: String,
    val type: MaskType,
    val operation: MaskCompositionOp = MaskCompositionOp.ADD,
    val inverted: Boolean = false,
    val aiMaskAssetId: String? = null,
    val startX: Float = 0.5f,
    val startY: Float = 0.0f,
    val endX: Float = 0.5f,
    val endY: Float = 0.65f,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val radiusX: Float = 0.35f,
    val radiusY: Float = 0.35f,
    val feather: Float = 0.5f,
    val lumMin: Float = 0.55f,
    val lumMax: Float = 1.0f,
    val targetHueDeg: Float = 210f,
    val hueToleranceDeg: Float = 35f,
    val brushPoints: List<BrushPoint> = emptyList()
)

@JsonClass(generateAdapter = true)
data class LocalMaskAdjustments(
    val exposure: Float = 0f,           // -4..+4 EV
    val contrast: Float = 0f,           // -100..+100
    val highlights: Float = 0f,         // -100..+100
    val shadows: Float = 0f,            // -100..+100
    val whites: Float = 0f,             // -100..+100
    val blacks: Float = 0f,             // -100..+100
    val temperature: Float = 0f,        // -100..+100
    val tint: Float = 0f,               // -100..+100
    val vibrance: Float = 0f,           // -100..+100
    val saturation: Float = 0f,         // -100..+100
    val clarity: Float = 0f,            // -100..+100
    val dehaze: Float = 0f,             // -100..+100
    val sharpness: Float = 0f,          // 0..100
    val backgroundBlur: Float = 0f,     // 0..100 optical depth/background bokeh blur
    val bokehHighlightBoost: Float = 25f, // 0..100 specular highlight bokeh boost
    val blurEdgeProtection: Float = 80f   // 0..100 foreground edge protection against halos
) {
    fun hasColorOrToneAdjustments(): Boolean =
        exposure != 0f || contrast != 0f || highlights != 0f || shadows != 0f ||
            whites != 0f || blacks != 0f || temperature != 0f || tint != 0f ||
            vibrance != 0f || saturation != 0f || clarity != 0f || dehaze != 0f ||
            sharpness != 0f

    fun hasBackgroundBlur(): Boolean = backgroundBlur > 0.5f

    fun isNeutral(): Boolean = !hasColorOrToneAdjustments() && !hasBackgroundBlur()
}

@JsonClass(generateAdapter = true)
data class MaskLayer(
    val id: String,
    val name: String,
    val type: MaskType,
    val enabled: Boolean = true,
    val inverted: Boolean = false,
    val opacity: Float = 1f, // 0..1
    // Linear gradient endpoints (normalized 0..1)
    val startX: Float = 0.5f,
    val startY: Float = 0.0f,
    val endX: Float = 0.5f,
    val endY: Float = 0.65f,
    // Radial gradient geometry (normalized 0..1)
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val radiusX: Float = 0.35f,
    val radiusY: Float = 0.35f,
    val feather: Float = 0.5f,
    // Luminance range (0..1)
    val lumMin: Float = 0.55f,
    val lumMax: Float = 1.0f,
    // Color range (hue degrees 0..360, tolerance 10..90)
    val targetHueDeg: Float = 210f,
    val hueToleranceDeg: Float = 35f,
    // Manual brush points (for MaskType.BRUSH)
    val brushPoints: List<BrushPoint> = emptyList(),
    // PH Studio 1.4: Intelligent AI mask reference, refinement, brush touch-up & composition
    val aiMaskAssetId: String? = null,
    val aiMaskSourceLabel: String? = null,
    val aiMaskCoveragePercent: Int? = null,
    val refinement: MaskRefinementSettings = MaskRefinementSettings(),
    val components: List<MaskSubComponent> = emptyList(),
    val refinementBrushPoints: List<BrushPoint> = emptyList(),
    val adjustments: LocalMaskAdjustments = LocalMaskAdjustments()
) {
    fun referencedAiMaskAssetIds(): Set<String> = buildSet {
        if (!aiMaskAssetId.isNullOrBlank()) add(aiMaskAssetId)
        for (c in components) {
            if (!c.aiMaskAssetId.isNullOrBlank()) add(c.aiMaskAssetId)
        }
    }
}

@JsonClass(generateAdapter = true)
data class MaskSettings(
    val layers: List<MaskLayer> = emptyList()
) {
    fun isNeutral(): Boolean =
        layers.none { it.enabled && !it.adjustments.isNeutral() }

    fun maxBackgroundBlurStrength(): Float =
        layers.filter { it.enabled && it.adjustments.hasBackgroundBlur() }
            .maxOfOrNull { it.adjustments.backgroundBlur } ?: 0f

    fun allReferencedAiMaskAssetIds(): Set<String> = buildSet {
        for (layer in layers) addAll(layer.referencedAiMaskAssetIds())
    }
}

@JsonClass(generateAdapter = true)
data class AdjustmentSettings(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val rawDevelopment: com.example.raw.RawDevelopmentSettings = com.example.raw.RawDevelopmentSettings(),
    val light: LightAdjustments = LightAdjustments(),
    val color: ColorAdjustments = ColorAdjustments(),
    val curves: ToneCurveSettings = ToneCurveSettings(),
    val hsl: HSLSettings = HSLSettings(),
    val colorGrading: ColorGradingSettings = ColorGradingSettings(),
    val lut: LutSettings = LutSettings(),
    val effects: EffectsSettings = EffectsSettings(),
    val detail: DetailSettings = DetailSettings(),
    val crop: CropSettings = CropSettings(),
    val geometry: GeometrySettings = GeometrySettings(),
    val optical: OpticalCorrectionSettings = OpticalCorrectionSettings(),
    val masks: MaskSettings = MaskSettings(),
    val restoration: RestorationSettings = RestorationSettings(),
    val hdr: HdrDevelopmentSettings = HdrDevelopmentSettings(),
    val appliedPresetId: String? = null,
    val presetIntensity: Float = 100f, // 0..200%
    /** Optional absolute Kelvin extracted from XMP for direct RAW white balance routing without double correction. */
    val xmpRawKelvin: Int? = null,
    /** Optional tint extracted from XMP (-150..+150) for direct RAW white balance routing. */
    val xmpRawTint: Float? = null
) {
    fun isNeutral(): Boolean =
        rawDevelopment.isNeutral() &&
            light.isNeutral() && color.isNeutral() && curves.isNeutral() &&
            hsl.isNeutral() && colorGrading.isNeutral() && lut.isNeutral() &&
            effects.isNeutral() && detail.isNeutral() && crop.isNeutral() &&
            geometry.isNeutral() && optical.isNeutral() && masks.isNeutral() &&
            restoration.isNeutral() && hdr.isNeutral()

    fun scaledForPreset(intensityPercent: Float): AdjustmentSettings {
        val factor = (intensityPercent / 100f).coerceIn(0f, 2f)
        return copy(
            light = light.scaled(factor),
            color = color.scaled(factor),
            curves = curves.scaled(factor),
            hsl = hsl.scaled(factor),
            colorGrading = colorGrading.scaled(factor),
            lut = lut.scaled(factor),
            effects = effects.scaled(factor),
            detail = detail.scaled(factor),
            presetIntensity = intensityPercent
        )
    }

    fun applySelectedCategories(
        source: AdjustmentSettings,
        categories: Set<SyncCategory>
    ): AdjustmentSettings = copy(
        rawDevelopment = if (SyncCategory.RAW_DEVELOPMENT in categories) source.rawDevelopment else rawDevelopment,
        light = if (SyncCategory.LIGHT in categories) source.light else light,
        color = if (SyncCategory.COLOR in categories) source.color else color,
        curves = if (SyncCategory.CURVES in categories) source.curves else curves,
        hsl = if (SyncCategory.HSL in categories) source.hsl else hsl,
        colorGrading = if (SyncCategory.COLOR_GRADING in categories) source.colorGrading else colorGrading,
        lut = if (SyncCategory.LUT in categories) source.lut else lut,
        effects = if (SyncCategory.EFFECTS in categories) source.effects else effects,
        detail = if (SyncCategory.DETAIL in categories) source.detail else detail,
        crop = if (SyncCategory.CROP_GEOMETRY in categories) source.crop else crop,
        geometry = if (SyncCategory.CROP_GEOMETRY in categories) source.geometry else geometry,
        optical = if (SyncCategory.OPTICS in categories) source.optical else optical,
        hdr = if (SyncCategory.HDR in categories) source.hdr else hdr
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}
