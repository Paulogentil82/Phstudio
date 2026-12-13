package com.example.presets

import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ColorAdjustments
import com.example.domain.model.ColorChannelSettings
import com.example.domain.model.ColorGradingSettings
import com.example.domain.model.ColorWheelSettings
import com.example.domain.model.CurvePoint
import com.example.domain.model.DetailSettings
import com.example.domain.model.EffectsSettings
import com.example.domain.model.HSLSettings
import com.example.domain.model.LightAdjustments
import com.example.domain.model.Preset
import com.example.domain.model.PresetCategory
import com.example.domain.model.ToneCurve
import com.example.domain.model.ToneCurveSettings

/**
 * Curated library of 60 original PH Studio presets across 10 photographic categories.
 * Every preset is composed of real, structured image processing parameters.
 */
object BuiltInPresetsLibrary {

    private fun sCurve(lift: Float = 0f, mid: Float = 0f, high: Float = 0f): ToneCurve = ToneCurve(
        points = listOf(
            CurvePoint(0f, lift.coerceIn(0f, 0.2f)),
            CurvePoint(0.25f, (0.25f - mid * 0.08f + lift * 0.5f).coerceIn(0f, 1f)),
            CurvePoint(0.50f, (0.50f + high * 0.03f).coerceIn(0f, 1f)),
            CurvePoint(0.75f, (0.75f + mid * 0.08f + high * 0.04f).coerceIn(0f, 1f)),
            CurvePoint(1f, (1f - lift * 0.2f).coerceIn(0.8f, 1f))
        )
    )

    val all: List<Preset> by lazy {
        listOf(
            // =========================================================================
            // 1. NATURAL (6)
            // =========================================================================
            Preset(
                id = "nat_balance",
                name = "Equilíbrio Natural",
                category = PresetCategory.NATURAL,
                description = "Recuperação equilibrada de realces e sombras mantendo fidelidade cromática.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.10f, contrast = 10f, highlights = -18f, shadows = 18f, whites = 8f, blacks = -6f),
                    color = ColorAdjustments(temperature = 4f, vibrance = 12f),
                    effects = EffectsSettings(clarity = 8f),
                    detail = DetailSettings(sharpening = 18f)
                )
            ),
            Preset(
                id = "nat_soft_light",
                name = "Luz Suave",
                category = PresetCategory.NATURAL,
                description = "Transições luminosas delicadas com contraste reduzido e atmosfera serena.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.18f, contrast = -12f, highlights = -22f, shadows = 26f, whites = -6f, blacks = 8f),
                    color = ColorAdjustments(temperature = 8f, tint = 4f, vibrance = 8f, saturation = -6f),
                    effects = EffectsSettings(clarity = -10f, softGlow = 14f)
                )
            ),
            Preset(
                id = "nat_true_colors",
                name = "Cores Reais",
                category = PresetCategory.NATURAL,
                description = "Microcontraste limpo e pureza tonal sem desvios artificiais.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 14f, highlights = -10f, shadows = 10f, whites = 10f, blacks = -10f),
                    color = ColorAdjustments(vibrance = 16f, saturation = 4f),
                    effects = EffectsSettings(texture = 12f, clarity = 10f),
                    detail = DetailSettings(sharpening = 24f, sharpeningMasking = 30f)
                )
            ),
            Preset(
                id = "nat_clean_image",
                name = "Imagem Limpa",
                category = PresetCategory.NATURAL,
                description = "Brancos cristalinos, baixa granulação e equilíbrio neutro para uso editorial.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.22f, brightness = 6f, contrast = 12f, highlights = -14f, shadows = 20f, whites = 16f, blacks = -4f),
                    color = ColorAdjustments(temperature = -4f, vibrance = 10f),
                    detail = DetailSettings(sharpening = 20f, luminanceNoiseReduction = 15f, colorNoiseReduction = 20f)
                )
            ),
            Preset(
                id = "nat_daylight",
                name = "Luz do Dia",
                category = PresetCategory.NATURAL,
                description = "Luminosidade aberta inspirada em luz solar direta com frescor natural.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.25f, contrast = 8f, highlights = -20f, shadows = 24f, whites = 12f),
                    color = ColorAdjustments(temperature = 6f, vibrance = 18f),
                    hsl = HSLSettings(blue = ColorChannelSettings(saturation = 10f, luminance = -8f))
                )
            ),
            Preset(
                id = "nat_warm",
                name = "Natural Quente",
                category = PresetCategory.NATURAL,
                description = "Aquecimento orgânico de fim de tarde sem exagerar a saturação.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.12f, contrast = 8f, highlights = -15f, shadows = 14f),
                    color = ColorAdjustments(temperature = 18f, tint = 5f, vibrance = 14f, saturation = -4f),
                    colorGrading = ColorGradingSettings(
                        highlights = ColorWheelSettings(hue = 42f, saturation = 14f)
                    )
                )
            ),

            // =========================================================================
            // 2. CINEMATIC (6)
            // =========================================================================
            Preset(
                id = "cin_blue",
                name = "Azul Cinematográfico",
                category = PresetCategory.CINEMATIC,
                description = "Sombras frias em ciano-azulado profundo e contraste dramático de cinema.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.10f, contrast = 24f, highlights = -24f, shadows = 12f, blacks = -14f),
                    color = ColorAdjustments(temperature = -16f, tint = -4f, vibrance = 10f, saturation = -10f),
                    curves = ToneCurveSettings(master = sCurve(lift = 0.03f, mid = 0.65f)),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 212f, saturation = 38f, luminance = -8f),
                        highlights = ColorWheelSettings(hue = 46f, saturation = 12f)
                    ),
                    effects = EffectsSettings(clarity = 14f, vignetteAmount = -26f, grainAmount = 14f)
                )
            ),
            Preset(
                id = "cin_teal_orange",
                name = "Teal & Orange",
                category = PresetCategory.CINEMATIC,
                description = "Separação cromática clássica de cinema com pele quente e sombras azul-petróleo.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 22f, highlights = -20f, shadows = 18f, blacks = -10f),
                    color = ColorAdjustments(temperature = 8f, vibrance = 18f, saturation = -6f),
                    hsl = HSLSettings(
                        orange = ColorChannelSettings(hue = -6f, saturation = 16f, luminance = 8f),
                        aqua = ColorChannelSettings(hue = -12f, saturation = 24f, luminance = -10f),
                        blue = ColorChannelSettings(hue = -18f, saturation = 20f, luminance = -16f)
                    ),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 196f, saturation = 40f),
                        highlights = ColorWheelSettings(hue = 36f, saturation = 28f),
                        blending = 62f
                    ),
                    effects = EffectsSettings(clarity = 16f, vignetteAmount = -22f)
                )
            ),
            Preset(
                id = "cin_dark_cinema",
                name = "Cinema Sombrio",
                category = PresetCategory.CINEMATIC,
                description = "Baixa chave intensa, pretos aveludados e atmosfera densa.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.35f, contrast = 28f, highlights = -30f, shadows = -14f, blacks = -18f),
                    color = ColorAdjustments(temperature = -8f, saturation = -22f, vibrance = 10f),
                    curves = ToneCurveSettings(master = sCurve(lift = 0.04f, mid = 0.8f)),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 218f, saturation = 26f, luminance = -12f),
                        midtones = ColorWheelSettings(hue = 200f, saturation = 10f)
                    ),
                    effects = EffectsSettings(clarity = 20f, dehaze = 14f, vignetteAmount = -38f, grainAmount = 18f)
                )
            ),
            Preset(
                id = "cin_golden_cinema",
                name = "Cinema Dourado",
                category = PresetCategory.CINEMATIC,
                description = "Realces âmbar quentes e sombras profundas com estética anamórfica.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.05f, contrast = 20f, highlights = -26f, shadows = 16f, blacks = -10f),
                    color = ColorAdjustments(temperature = 22f, tint = 6f, vibrance = 14f, saturation = -8f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 225f, saturation = 18f),
                        highlights = ColorWheelSettings(hue = 44f, saturation = 38f)
                    ),
                    effects = EffectsSettings(clarity = 10f, vignetteAmount = -24f, softGlow = 16f, grainAmount = 12f)
                )
            ),
            Preset(
                id = "cin_urban_film",
                name = "Filme Urbano",
                category = PresetCategory.CINEMATIC,
                description = "Verdes desaturados, sombras esverdeadas sutis e textura cinematográfica.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 18f, highlights = -22f, shadows = 20f, blacks = -8f),
                    color = ColorAdjustments(temperature = -6f, tint = -8f, saturation = -16f, vibrance = 12f),
                    hsl = HSLSettings(
                        green = ColorChannelSettings(hue = -18f, saturation = -35f, luminance = -12f),
                        yellow = ColorChannelSettings(hue = -10f, saturation = -20f)
                    ),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 168f, saturation = 24f),
                        highlights = ColorWheelSettings(hue = 48f, saturation = 14f)
                    ),
                    effects = EffectsSettings(clarity = 14f, matte = 14f, grainAmount = 22f, vignetteAmount = -20f)
                )
            ),
            Preset(
                id = "cin_midnight",
                name = "Meia-Noite",
                category = PresetCategory.CINEMATIC,
                description = "Estética noturna em índigo profundo com realces frios destacados.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.25f, contrast = 26f, highlights = 10f, shadows = -10f, blacks = -20f),
                    color = ColorAdjustments(temperature = -24f, tint = 10f, vibrance = 16f, saturation = -12f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 232f, saturation = 44f, luminance = -10f),
                        highlights = ColorWheelSettings(hue = 195f, saturation = 20f)
                    ),
                    effects = EffectsSettings(dehaze = 18f, vignetteAmount = -34f, grainAmount = 16f)
                )
            ),

            // =========================================================================
            // 3. PORTRAIT (6)
            // =========================================================================
            Preset(
                id = "por_natural",
                name = "Retrato Natural",
                category = PresetCategory.PORTRAIT,
                description = "Realce suave de tons de pele preservando textura autêntica.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.14f, contrast = 6f, highlights = -18f, shadows = 22f, blacks = -4f),
                    color = ColorAdjustments(temperature = 6f, tint = 3f, vibrance = 10f, saturation = -4f),
                    hsl = HSLSettings(orange = ColorChannelSettings(saturation = -6f, luminance = 10f)),
                    effects = EffectsSettings(texture = -6f, clarity = -6f)
                )
            ),
            Preset(
                id = "por_soft",
                name = "Retrato Suave",
                category = PresetCategory.PORTRAIT,
                description = "Luminosidade envolvente com contraste leve e brilho difuso delicado.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.22f, contrast = -10f, highlights = -26f, shadows = 30f, whites = -8f),
                    color = ColorAdjustments(temperature = 10f, tint = 6f, saturation = -10f, vibrance = 8f),
                    hsl = HSLSettings(orange = ColorChannelSettings(saturation = -8f, luminance = 12f)),
                    effects = EffectsSettings(texture = -12f, clarity = -14f, softGlow = 18f, matte = 10f)
                )
            ),
            Preset(
                id = "por_studio_light",
                name = "Luz de Estúdio",
                category = PresetCategory.PORTRAIT,
                description = "Modelagem tonal precisa e nitidez controlada para retratos de alto impacto.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.08f, contrast = 20f, highlights = -12f, shadows = 14f, whites = 14f, blacks = -12f),
                    color = ColorAdjustments(temperature = 2f, vibrance = 8f, saturation = -6f),
                    effects = EffectsSettings(clarity = 10f, vignetteAmount = -20f),
                    detail = DetailSettings(sharpening = 28f, sharpeningMasking = 45f)
                )
            ),
            Preset(
                id = "por_warm",
                name = "Retrato Quente",
                category = PresetCategory.PORTRAIT,
                description = "Luz dourada acolhedora com equilíbrio gentil nos laranjas e amarelos.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.15f, contrast = 8f, highlights = -20f, shadows = 20f),
                    color = ColorAdjustments(temperature = 18f, tint = 6f, vibrance = 12f, saturation = -6f),
                    hsl = HSLSettings(
                        orange = ColorChannelSettings(hue = -4f, saturation = -4f, luminance = 8f),
                        yellow = ColorChannelSettings(saturation = -14f)
                    ),
                    colorGrading = ColorGradingSettings(
                        highlights = ColorWheelSettings(hue = 42f, saturation = 20f)
                    ),
                    effects = EffectsSettings(vignetteAmount = -14f)
                )
            ),
            Preset(
                id = "por_editorial",
                name = "Retrato Editorial",
                category = PresetCategory.PORTRAIT,
                description = "Contraste refinado, saturação contida e tonalidade de revista contemporânea.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 22f, highlights = -16f, shadows = 12f, blacks = -12f),
                    color = ColorAdjustments(temperature = -4f, tint = 2f, saturation = -16f, vibrance = 10f),
                    curves = ToneCurveSettings(master = sCurve(lift = 0.03f, mid = 0.5f)),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 215f, saturation = 16f),
                        highlights = ColorWheelSettings(hue = 38f, saturation = 10f)
                    ),
                    effects = EffectsSettings(clarity = 8f, grainAmount = 10f, vignetteAmount = -18f)
                )
            ),
            Preset(
                id = "por_classic",
                name = "Retrato Clássico",
                category = PresetCategory.PORTRAIT,
                description = "Equilíbrio atemporal com vinheta sutil e contraste harmonioso.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.06f, contrast = 14f, highlights = -14f, shadows = 16f, blacks = -8f),
                    color = ColorAdjustments(temperature = 10f, tint = 2f, saturation = -8f, vibrance = 10f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 32f, saturation = 12f)
                    ),
                    effects = EffectsSettings(matte = 8f, vignetteAmount = -24f, grainAmount = 8f)
                )
            ),

            // =========================================================================
            // 4. LANDSCAPE (6)
            // =========================================================================
            Preset(
                id = "lnd_vibrant",
                name = "Paisagem Vibrante",
                category = PresetCategory.LANDSCAPE,
                description = "Cores vivas e céu profundo com máxima nitidez de detalhes naturais.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 18f, highlights = -28f, shadows = 24f, whites = 14f, blacks = -10f),
                    color = ColorAdjustments(temperature = 4f, vibrance = 30f, saturation = 8f),
                    hsl = HSLSettings(
                        blue = ColorChannelSettings(saturation = 20f, luminance = -16f),
                        green = ColorChannelSettings(saturation = 14f)
                    ),
                    effects = EffectsSettings(clarity = 18f, dehaze = 16f),
                    detail = DetailSettings(sharpening = 30f, sharpeningMasking = 35f)
                )
            ),
            Preset(
                id = "lnd_mountain",
                name = "Montanha",
                category = PresetCategory.LANDSCAPE,
                description = "Ar cristalino, desembaçamento atmosférico e textura mineral marcante.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 24f, highlights = -22f, shadows = 18f, whites = 16f, blacks = -14f),
                    color = ColorAdjustments(temperature = -10f, vibrance = 18f, saturation = -4f),
                    hsl = HSLSettings(blue = ColorChannelSettings(saturation = 18f, luminance = -18f)),
                    effects = EffectsSettings(texture = 22f, clarity = 24f, dehaze = 26f, vignetteAmount = -16f),
                    detail = DetailSettings(sharpening = 34f, sharpeningMasking = 30f)
                )
            ),
            Preset(
                id = "lnd_forest",
                name = "Floresta",
                category = PresetCategory.LANDSCAPE,
                description = "Verdes esmeralda profundos, sombras úmidas e atmosfera orgânica.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.08f, contrast = 16f, highlights = -24f, shadows = 20f, blacks = -12f),
                    color = ColorAdjustments(temperature = 4f, tint = -6f, vibrance = 16f, saturation = -6f),
                    hsl = HSLSettings(
                        green = ColorChannelSettings(hue = 14f, saturation = 16f, luminance = -18f),
                        yellow = ColorChannelSettings(hue = -12f, saturation = -14f, luminance = -8f)
                    ),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 152f, saturation = 20f)
                    ),
                    effects = EffectsSettings(clarity = 14f, dehaze = 12f, vignetteAmount = -22f)
                )
            ),
            Preset(
                id = "lnd_ocean",
                name = "Oceano",
                category = PresetCategory.LANDSCAPE,
                description = "Turquesas translúcidos e azuis marinhos ricos com realces limpos.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.08f, contrast = 16f, highlights = -20f, shadows = 18f, whites = 12f),
                    color = ColorAdjustments(temperature = -12f, vibrance = 24f),
                    hsl = HSLSettings(
                        aqua = ColorChannelSettings(hue = -8f, saturation = 28f, luminance = -6f),
                        blue = ColorChannelSettings(hue = -6f, saturation = 24f, luminance = -12f)
                    ),
                    effects = EffectsSettings(clarity = 16f, dehaze = 18f)
                )
            ),
            Preset(
                id = "lnd_golden_hour",
                name = "Hora Dourada",
                category = PresetCategory.LANDSCAPE,
                description = "Luz baixa dourada com realces suaves e sombras quentes envolventes.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.12f, contrast = 12f, highlights = -28f, shadows = 26f, whites = 8f),
                    color = ColorAdjustments(temperature = 28f, tint = 8f, vibrance = 22f),
                    hsl = HSLSettings(
                        orange = ColorChannelSettings(saturation = 18f, luminance = 6f),
                        yellow = ColorChannelSettings(hue = -12f, saturation = 20f)
                    ),
                    colorGrading = ColorGradingSettings(
                        highlights = ColorWheelSettings(hue = 40f, saturation = 34f),
                        shadows = ColorWheelSettings(hue = 24f, saturation = 16f)
                    ),
                    effects = EffectsSettings(softGlow = 14f, vignetteAmount = -14f)
                )
            ),
            Preset(
                id = "lnd_sunset",
                name = "Pôr do Sol",
                category = PresetCategory.LANDSCAPE,
                description = "Céu incendiado em âmbar e magenta com silhuetas profundas.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.05f, contrast = 22f, highlights = -34f, shadows = 14f, blacks = -14f),
                    color = ColorAdjustments(temperature = 30f, tint = 18f, vibrance = 28f, saturation = 6f),
                    hsl = HSLSettings(
                        red = ColorChannelSettings(saturation = 18f),
                        orange = ColorChannelSettings(saturation = 24f),
                        purple = ColorChannelSettings(saturation = 20f)
                    ),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 258f, saturation = 24f),
                        highlights = ColorWheelSettings(hue = 28f, saturation = 36f)
                    ),
                    effects = EffectsSettings(dehaze = 14f, vignetteAmount = -20f)
                )
            ),

            // =========================================================================
            // 5. BLACK AND WHITE (6)
            // =========================================================================
            Preset(
                id = "bw_classic",
                name = "Mono Clássico",
                category = PresetCategory.BLACK_AND_WHITE,
                description = "Preto e branco balanceado com escala tonal rica e contraste fiel.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 18f, highlights = -12f, shadows = 14f, whites = 12f, blacks = -12f),
                    color = ColorAdjustments(isBlackAndWhite = true),
                    effects = EffectsSettings(clarity = 12f, grainAmount = 10f)
                )
            ),
            Preset(
                id = "bw_high_contrast",
                name = "Alto Contraste",
                category = PresetCategory.BLACK_AND_WHITE,
                description = "Pretos profundos e brancos brilhantes de forte impacto gráfico.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 48f, highlights = 14f, shadows = -20f, whites = 26f, blacks = -28f),
                    color = ColorAdjustments(isBlackAndWhite = true),
                    curves = ToneCurveSettings(master = sCurve(mid = 0.85f)),
                    effects = EffectsSettings(clarity = 26f, vignetteAmount = -20f)
                )
            ),
            Preset(
                id = "bw_soft",
                name = "Mono Suave",
                category = PresetCategory.BLACK_AND_WHITE,
                description = "Meios-tons aveludados e pretos levemente elevados para estética delicada.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.16f, contrast = -12f, highlights = -18f, shadows = 26f, blacks = 10f),
                    color = ColorAdjustments(isBlackAndWhite = true),
                    effects = EffectsSettings(matte = 22f, clarity = -6f, grainAmount = 12f)
                )
            ),
            Preset(
                id = "bw_noir",
                name = "Noir",
                category = PresetCategory.BLACK_AND_WHITE,
                description = "Inspirado no cinema policial clássico com sombras fechadas e vinheta densa.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.30f, contrast = 42f, highlights = 10f, shadows = -32f, blacks = -32f),
                    color = ColorAdjustments(isBlackAndWhite = true),
                    effects = EffectsSettings(clarity = 28f, vignetteAmount = -48f, grainAmount = 26f)
                )
            ),
            Preset(
                id = "bw_silver_film",
                name = "Filme Prateado",
                category = PresetCategory.BLACK_AND_WHITE,
                description = "Textura de película gelatinosa de prata com grão orgânico e microcontraste.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 24f, highlights = -16f, shadows = 12f, whites = 18f, blacks = -14f),
                    color = ColorAdjustments(isBlackAndWhite = true),
                    curves = ToneCurveSettings(master = sCurve(lift = 0.04f, mid = 0.55f)),
                    effects = EffectsSettings(texture = 14f, clarity = 16f, grainAmount = 34f, grainSize = 42f, grainRoughness = 62f)
                )
            ),
            Preset(
                id = "bw_dramatic",
                name = "Mono Dramático",
                category = PresetCategory.BLACK_AND_WHITE,
                description = "Microcontraste acentuado e desembaçamento intenso para céus e arquitetura.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.15f, contrast = 34f, highlights = -26f, shadows = 18f, whites = 24f, blacks = -22f),
                    color = ColorAdjustments(isBlackAndWhite = true),
                    effects = EffectsSettings(texture = 22f, clarity = 36f, dehaze = 24f, vignetteAmount = -30f),
                    detail = DetailSettings(sharpening = 32f)
                )
            ),

            // =========================================================================
            // 6. VINTAGE AND ANALOG (6)
            // =========================================================================
            Preset(
                id = "vin_70",
                name = "Vintage 70",
                category = PresetCategory.VINTAGE,
                description = "Tons amarelados nostálgicos, pretos esmaecidos e grão de filme 35mm.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = -6f, highlights = -20f, shadows = 18f, blacks = 14f),
                    color = ColorAdjustments(temperature = 24f, tint = 8f, saturation = -18f),
                    curves = ToneCurveSettings(master = sCurve(lift = 0.07f, mid = 0.25f)),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 45f, saturation = 22f),
                        highlights = ColorWheelSettings(hue = 52f, saturation = 26f)
                    ),
                    effects = EffectsSettings(matte = 26f, grainAmount = 30f, grainSize = 48f, vignetteAmount = -24f)
                )
            ),
            Preset(
                id = "vin_90",
                name = "Retrô 90",
                category = PresetCategory.VINTAGE,
                description = "Estética de câmera compacta dos anos 90 com sombras verde-magenta.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 14f, highlights = -14f, shadows = 16f, blacks = 8f),
                    color = ColorAdjustments(temperature = 6f, tint = -10f, saturation = -8f, vibrance = 10f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 158f, saturation = 24f),
                        highlights = ColorWheelSettings(hue = 335f, saturation = 14f)
                    ),
                    effects = EffectsSettings(matte = 16f, grainAmount = 26f, vignetteAmount = -18f)
                )
            ),
            Preset(
                id = "vin_analog",
                name = "Filme Analógico",
                category = PresetCategory.VINTAGE,
                description = "Curva suave de negativo colorido com pele natural e granulação fina.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.12f, contrast = 10f, highlights = -24f, shadows = 22f, blacks = 6f),
                    color = ColorAdjustments(temperature = 12f, tint = 4f, vibrance = 12f, saturation = -10f),
                    hsl = HSLSettings(green = ColorChannelSettings(hue = 10f, saturation = -18f)),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 185f, saturation = 14f),
                        highlights = ColorWheelSettings(hue = 44f, saturation = 18f)
                    ),
                    effects = EffectsSettings(matte = 14f, grainAmount = 24f, grainSize = 36f)
                )
            ),
            Preset(
                id = "vin_faded",
                name = "Filme Desbotado",
                category = PresetCategory.VINTAGE,
                description = "Pretos lavados, baixo contraste e paleta desbotada pelo tempo.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.10f, contrast = -18f, highlights = -22f, shadows = 28f, blacks = 18f),
                    color = ColorAdjustments(temperature = 10f, saturation = -26f, vibrance = 6f),
                    curves = ToneCurveSettings(master = sCurve(lift = 0.10f, mid = -0.2f)),
                    effects = EffectsSettings(matte = 38f, grainAmount = 22f, vignetteAmount = -12f)
                )
            ),
            Preset(
                id = "vin_warm",
                name = "Vintage Quente",
                category = PresetCategory.VINTAGE,
                description = "Brilho âmbar aconchegante com sombras chocolate e textura clássica.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 8f, highlights = -18f, shadows = 16f, blacks = 8f),
                    color = ColorAdjustments(temperature = 28f, tint = 10f, saturation = -14f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 28f, saturation = 28f),
                        highlights = ColorWheelSettings(hue = 46f, saturation = 28f)
                    ),
                    effects = EffectsSettings(matte = 20f, softGlow = 12f, grainAmount = 20f, vignetteAmount = -26f)
                )
            ),
            Preset(
                id = "vin_chrome",
                name = "Retrô Chrome",
                category = PresetCategory.VINTAGE,
                description = "Slide positivo clássico com vermelhos marcantes e azuis densos.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 26f, highlights = -14f, shadows = -8f, whites = 12f, blacks = -14f),
                    color = ColorAdjustments(temperature = 6f, vibrance = 18f, saturation = -4f),
                    hsl = HSLSettings(
                        red = ColorChannelSettings(saturation = 22f, luminance = -8f),
                        blue = ColorChannelSettings(hue = -10f, saturation = 14f, luminance = -16f),
                        green = ColorChannelSettings(saturation = -16f, luminance = -10f)
                    ),
                    effects = EffectsSettings(clarity = 14f, grainAmount = 18f, vignetteAmount = -20f)
                )
            ),

            // =========================================================================
            // 7. SPORTS (6)
            // =========================================================================
            Preset(
                id = "spt_editorial",
                name = "Esporte Editorial",
                category = PresetCategory.SPORTS,
                description = "Presença muscular, nitidez cirúrgica e contraste de campanha esportiva.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 26f, highlights = -18f, shadows = 20f, whites = 16f, blacks = -14f),
                    color = ColorAdjustments(temperature = -4f, vibrance = 14f, saturation = -10f),
                    effects = EffectsSettings(texture = 20f, clarity = 28f, dehaze = 12f, vignetteAmount = -22f),
                    detail = DetailSettings(sharpening = 38f, sharpeningMasking = 35f)
                )
            ),
            Preset(
                id = "spt_action",
                name = "Contraste de Ação",
                category = PresetCategory.SPORTS,
                description = "Alto impacto visual para congelamento de movimento ao ar livre.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 32f, highlights = -24f, shadows = 22f, whites = 18f, blacks = -18f),
                    color = ColorAdjustments(vibrance = 22f, saturation = 4f),
                    effects = EffectsSettings(texture = 18f, clarity = 30f, dehaze = 18f),
                    detail = DetailSettings(sharpening = 42f, sharpeningMasking = 25f)
                )
            ),
            Preset(
                id = "spt_gym",
                name = "Iluminação Academia",
                category = PresetCategory.SPORTS,
                description = "Neutraliza luz artificial fluorescente e realça definição e volume.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.10f, contrast = 28f, highlights = -20f, shadows = 18f, blacks = -16f),
                    color = ColorAdjustments(temperature = -10f, tint = 8f, saturation = -18f, vibrance = 10f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 212f, saturation = 22f)
                    ),
                    effects = EffectsSettings(texture = 22f, clarity = 34f, vignetteAmount = -30f),
                    detail = DetailSettings(sharpening = 36f, luminanceNoiseReduction = 18f)
                )
            ),
            Preset(
                id = "spt_performance",
                name = "Cor Performance",
                category = PresetCategory.SPORTS,
                description = "Cores energéticas para uniformes, pistas e equipamentos esportivos.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.08f, contrast = 20f, highlights = -18f, shadows = 20f, whites = 12f),
                    color = ColorAdjustments(vibrance = 30f, saturation = 10f),
                    effects = EffectsSettings(clarity = 20f, dehaze = 10f),
                    detail = DetailSettings(sharpening = 32f)
                )
            ),
            Preset(
                id = "spt_dynamic",
                name = "Esporte Dinâmico",
                category = PresetCategory.SPORTS,
                description = "Recuperação agressiva de sombras e microcontraste dramático.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 24f, highlights = -30f, shadows = 34f, whites = 14f, blacks = -16f),
                    color = ColorAdjustments(temperature = -6f, vibrance = 18f, saturation = -6f),
                    effects = EffectsSettings(texture = 16f, clarity = 32f, dehaze = 16f, vignetteAmount = -24f),
                    detail = DetailSettings(sharpening = 34f)
                )
            ),
            Preset(
                id = "spt_dark",
                name = "Esporte Dark",
                category = PresetCategory.SPORTS,
                description = "Atmosfera intensa de arena com sombras fechadas e foco central.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.28f, contrast = 34f, highlights = -12f, shadows = -16f, blacks = -24f),
                    color = ColorAdjustments(temperature = -8f, saturation = -24f, vibrance = 12f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 218f, saturation = 28f, luminance = -8f)
                    ),
                    effects = EffectsSettings(clarity = 30f, vignetteAmount = -44f, grainAmount = 12f),
                    detail = DetailSettings(sharpening = 36f)
                )
            ),

            // =========================================================================
            // 8. URBAN (6)
            // =========================================================================
            Preset(
                id = "urb_contrast",
                name = "Contraste Urbano",
                category = PresetCategory.URBAN,
                description = "Fotografia de rua marcante com linhas firmes e sombras profundas.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 28f, highlights = -20f, shadows = 14f, whites = 14f, blacks = -18f),
                    color = ColorAdjustments(temperature = -6f, saturation = -14f, vibrance = 12f),
                    effects = EffectsSettings(texture = 18f, clarity = 26f, vignetteAmount = -24f),
                    detail = DetailSettings(sharpening = 30f)
                )
            ),
            Preset(
                id = "urb_concrete",
                name = "Concreto",
                category = PresetCategory.URBAN,
                description = "Paleta arquitetônica fria e minimalista realçando concreto e aço.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 20f, highlights = -18f, shadows = 18f, blacks = -10f),
                    color = ColorAdjustments(temperature = -14f, saturation = -34f, vibrance = 6f),
                    hsl = HSLSettings(
                        yellow = ColorChannelSettings(saturation = -40f),
                        green = ColorChannelSettings(saturation = -45f)
                    ),
                    effects = EffectsSettings(texture = 20f, clarity = 24f, dehaze = 12f)
                )
            ),
            Preset(
                id = "urb_street_night",
                name = "Rua Noturna",
                category = PresetCategory.URBAN,
                description = "Luzes de néon e postes urbanos contrastando com sombras frias limpas.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.10f, contrast = 24f, highlights = -24f, shadows = 22f, blacks = -16f),
                    color = ColorAdjustments(temperature = -14f, tint = 12f, vibrance = 24f),
                    hsl = HSLSettings(
                        orange = ColorChannelSettings(saturation = 22f, luminance = 6f),
                        aqua = ColorChannelSettings(saturation = 28f),
                        magenta = ColorChannelSettings(saturation = 24f)
                    ),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 222f, saturation = 34f)
                    ),
                    effects = EffectsSettings(clarity = 16f, vignetteAmount = -28f),
                    detail = DetailSettings(luminanceNoiseReduction = 24f, colorNoiseReduction = 30f)
                )
            ),
            Preset(
                id = "urb_city_lights",
                name = "Luzes da Cidade",
                category = PresetCategory.URBAN,
                description = "Brilho sutil nas luzes noturnas com contraste cinematográfico de metrópole.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 22f, highlights = -14f, shadows = 16f, blacks = -14f),
                    color = ColorAdjustments(temperature = -8f, tint = 8f, vibrance = 26f, saturation = 4f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 210f, saturation = 28f),
                        highlights = ColorWheelSettings(hue = 36f, saturation = 22f)
                    ),
                    effects = EffectsSettings(softGlow = 20f, clarity = 12f, vignetteAmount = -22f)
                )
            ),
            Preset(
                id = "urb_metropolitan",
                name = "Metropolitano",
                category = PresetCategory.URBAN,
                description = "Elegância urbana moderna com sombras azul-ardósia e realces neutros.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 18f, highlights = -18f, shadows = 16f, blacks = -10f),
                    color = ColorAdjustments(temperature = -10f, saturation = -20f, vibrance = 14f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 215f, saturation = 20f),
                        midtones = ColorWheelSettings(hue = 210f, saturation = 8f)
                    ),
                    effects = EffectsSettings(clarity = 18f, dehaze = 12f, matte = 10f)
                )
            ),
            Preset(
                id = "urb_industrial",
                name = "Industrial",
                category = PresetCategory.URBAN,
                description = "Estética bruta com microcontraste forte, tons metálicos e grão marcante.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = -0.14f, contrast = 30f, highlights = -22f, shadows = 12f, blacks = -18f),
                    color = ColorAdjustments(temperature = -8f, tint = -6f, saturation = -28f),
                    effects = EffectsSettings(texture = 26f, clarity = 32f, dehaze = 18f, grainAmount = 22f, vignetteAmount = -28f)
                )
            ),

            // =========================================================================
            // 9. MINIMALIST (6)
            // =========================================================================
            Preset(
                id = "min_clean_white",
                name = "Branco Limpo",
                category = PresetCategory.MINIMALIST,
                description = "Alta chave luminosa com brancos puros e sombras leves e limpas.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.35f, brightness = 10f, contrast = 8f, highlights = -12f, shadows = 28f, whites = 22f, blacks = 8f),
                    color = ColorAdjustments(temperature = -6f, saturation = -14f, vibrance = 6f),
                    effects = EffectsSettings(clarity = 6f)
                )
            ),
            Preset(
                id = "min_neutral",
                name = "Neutro",
                category = PresetCategory.MINIMALIST,
                description = "Minimalismo equilibrado sem dominante cromática e contraste gentil.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.10f, contrast = 4f, highlights = -16f, shadows = 16f),
                    color = ColorAdjustments(saturation = -18f, vibrance = 4f),
                    effects = EffectsSettings(matte = 10f)
                )
            ),
            Preset(
                id = "min_soft_pastel",
                name = "Pastel Suave",
                category = PresetCategory.MINIMALIST,
                description = "Cores etéreas e delicadas com baixa saturação e luz arejada.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.28f, contrast = -16f, highlights = -24f, shadows = 32f, blacks = 14f),
                    color = ColorAdjustments(temperature = 6f, tint = 8f, saturation = -22f, vibrance = 14f),
                    effects = EffectsSettings(clarity = -12f, matte = 18f, softGlow = 12f)
                )
            ),
            Preset(
                id = "min_matte",
                name = "Matte",
                category = PresetCategory.MINIMALIST,
                description = "Acabamento fosco contemporâneo com pretos suavizados e tons contidos.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 10f, highlights = -20f, shadows = 16f, blacks = 16f),
                    color = ColorAdjustments(saturation = -20f, vibrance = 8f),
                    curves = ToneCurveSettings(master = sCurve(lift = 0.08f, mid = 0.25f)),
                    effects = EffectsSettings(matte = 34f, vignetteAmount = -12f)
                )
            ),
            Preset(
                id = "min_light_editorial",
                name = "Editorial Claro",
                category = PresetCategory.MINIMALIST,
                description = "Estética de galeria de arte com luz aberta e microcontraste limpo.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.24f, contrast = 12f, highlights = -18f, shadows = 24f, whites = 14f),
                    color = ColorAdjustments(temperature = 4f, saturation = -16f, vibrance = 8f),
                    effects = EffectsSettings(texture = 8f, clarity = 6f, matte = 8f),
                    detail = DetailSettings(sharpening = 22f)
                )
            ),
            Preset(
                id = "min_minimal_color",
                name = "Cor Mínima",
                category = PresetCategory.MINIMALIST,
                description = "Quase monocromático, preservando apenas traços sutis das cores principais.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 16f, highlights = -14f, shadows = 14f, blacks = -8f),
                    color = ColorAdjustments(saturation = -56f, vibrance = 14f),
                    effects = EffectsSettings(clarity = 12f, matte = 12f)
                )
            ),

            // =========================================================================
            // 10. TRAVEL (6)
            // =========================================================================
            Preset(
                id = "trv_tropical",
                name = "Tropical",
                category = PresetCategory.TRAVEL,
                description = "Águas turquesa vibrantes, folhagens frescas e luz solar enérgica.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.14f, contrast = 14f, highlights = -22f, shadows = 24f, whites = 10f),
                    color = ColorAdjustments(temperature = 10f, vibrance = 26f, saturation = 4f),
                    hsl = HSLSettings(
                        aqua = ColorChannelSettings(hue = -10f, saturation = 30f, luminance = 4f),
                        green = ColorChannelSettings(hue = 8f, saturation = 18f, luminance = -8f),
                        blue = ColorChannelSettings(hue = -14f, saturation = 20f)
                    ),
                    effects = EffectsSettings(clarity = 12f, dehaze = 10f)
                )
            ),
            Preset(
                id = "trv_desert",
                name = "Deserto",
                category = PresetCategory.TRAVEL,
                description = "Terracotas e dourados áridos com céu azul intenso e contraste seco.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 18f, highlights = -26f, shadows = 18f, whites = 10f, blacks = -8f),
                    color = ColorAdjustments(temperature = 24f, tint = 8f, vibrance = 18f, saturation = -6f),
                    hsl = HSLSettings(
                        orange = ColorChannelSettings(hue = -8f, saturation = 20f),
                        yellow = ColorChannelSettings(hue = -14f, saturation = 12f),
                        blue = ColorChannelSettings(saturation = 14f, luminance = -18f)
                    ),
                    effects = EffectsSettings(clarity = 18f, dehaze = 14f, matte = 10f)
                )
            ),
            Preset(
                id = "trv_mediterranean",
                name = "Mediterrâneo",
                category = PresetCategory.TRAVEL,
                description = "Brancos ensolarados, azuis cobalto profundos e calor costeiro.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.18f, contrast = 16f, highlights = -18f, shadows = 22f, whites = 16f),
                    color = ColorAdjustments(temperature = 8f, vibrance = 22f),
                    hsl = HSLSettings(
                        blue = ColorChannelSettings(saturation = 28f, luminance = -14f),
                        aqua = ColorChannelSettings(saturation = 20f),
                        yellow = ColorChannelSettings(saturation = -10f)
                    ),
                    effects = EffectsSettings(clarity = 14f, dehaze = 12f)
                )
            ),
            Preset(
                id = "trv_summer",
                name = "Verão",
                category = PresetCategory.TRAVEL,
                description = "Luz radiante e vibrante com sombras abertas e cores alegres.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.22f, contrast = 12f, highlights = -20f, shadows = 26f, whites = 12f),
                    color = ColorAdjustments(temperature = 16f, tint = 4f, vibrance = 26f, saturation = 6f),
                    colorGrading = ColorGradingSettings(
                        highlights = ColorWheelSettings(hue = 45f, saturation = 20f)
                    ),
                    effects = EffectsSettings(clarity = 8f, softGlow = 8f)
                )
            ),
            Preset(
                id = "trv_winter",
                name = "Inverno",
                category = PresetCategory.TRAVEL,
                description = "Atmosfera gélida e límpida com brancos frios e azuis cristalinos.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(exposure = 0.16f, contrast = 16f, highlights = -14f, shadows = 18f, whites = 18f, blacks = -6f),
                    color = ColorAdjustments(temperature = -22f, tint = 2f, vibrance = 14f, saturation = -12f),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 210f, saturation = 24f),
                        highlights = ColorWheelSettings(hue = 200f, saturation = 10f)
                    ),
                    effects = EffectsSettings(clarity = 14f, dehaze = 14f)
                )
            ),
            Preset(
                id = "trv_adventure",
                name = "Aventura",
                category = PresetCategory.TRAVEL,
                description = "Estilo expedição com verdes musgo, laranjas terrosos e alto microcontraste.",
                adjustments = AdjustmentSettings(
                    light = LightAdjustments(contrast = 22f, highlights = -26f, shadows = 22f, blacks = -12f),
                    color = ColorAdjustments(temperature = 10f, vibrance = 18f, saturation = -8f),
                    hsl = HSLSettings(
                        green = ColorChannelSettings(hue = -14f, saturation = -18f, luminance = -14f),
                        orange = ColorChannelSettings(saturation = 18f),
                        blue = ColorChannelSettings(hue = -12f, saturation = 10f, luminance = -14f)
                    ),
                    colorGrading = ColorGradingSettings(
                        shadows = ColorWheelSettings(hue = 198f, saturation = 20f),
                        highlights = ColorWheelSettings(hue = 40f, saturation = 18f)
                    ),
                    effects = EffectsSettings(texture = 16f, clarity = 22f, dehaze = 16f, vignetteAmount = -20f)
                )
            )
        )
    }
}
