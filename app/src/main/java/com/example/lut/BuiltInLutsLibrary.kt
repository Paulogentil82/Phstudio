package com.example.lut

import com.example.domain.model.ColorProfile
import com.example.domain.model.LutCategory
import com.example.domain.model.LutDescriptor
import com.example.domain.model.LutType
import com.example.domain.model.ParsedCubeLut
import com.example.imageprocessing.ColorMath
import kotlin.math.pow

/**
 * Collection of 20 original, mathematically synthesized 17³ 3D photographic LUTs for PH Studio 1.2.
 *
 * Each LUT is generated deterministically in sRGB [0, 1] using custom analytic tone curves,
 * luminance-weighted split-toning, filmic shoulder roll-off, and chromatic matrix shifts —
 * zero copyrighted or third-party LUT assets are included.
 */
object BuiltInLutsLibrary {

    const val BUILTIN_LUT_SIZE = 17

    private data class BuiltInLutSpec(
        val descriptor: LutDescriptor,
        val transform: (r: Float, g: Float, b: Float, out: FloatArray) -> Unit
    )

    private val specs: List<BuiltInLutSpec> = listOf(
        spec(
            id = "lut_cinema_blue",
            name = "Cinema Blue",
            category = LutCategory.CINEMATIC,
            description = "Sombras azuladas frias com meios-tons cinematográficos e realces controlados."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            val s = sCurve(r, 0.22f)
            val sg = sCurve(g, 0.20f)
            val sb = sCurve(b, 0.24f)
            val shW = (1f - lum).pow(1.6f)
            val hiW = lum.pow(1.8f)
            out[0] = (s - 0.045f * shW + 0.015f * hiW).coerceIn(0f, 1f)
            out[1] = (sg + 0.005f * shW + 0.010f * hiW).coerceIn(0f, 1f)
            out[2] = (sb + 0.085f * shW - 0.015f * hiW).coerceIn(0f, 1f)
            applySaturation(out, 0.92f)
        },
        spec(
            id = "lut_teal_orange",
            name = "Teal and Orange",
            category = LutCategory.CINEMATIC,
            description = "Separação clássica de cinema: azul-petróleo nas sombras e âmbar quente nos realces."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            val shW = (1f - lum).pow(1.5f)
            val hiW = lum.pow(1.3f)
            out[0] = (sCurve(r, 0.28f) - 0.06f * shW + 0.085f * hiW).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.24f) + 0.025f * shW + 0.025f * hiW).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.26f) + 0.075f * shW - 0.065f * hiW).coerceIn(0f, 1f)
            applySaturation(out, 1.06f)
        },
        spec(
            id = "lut_golden_cinema",
            name = "Golden Cinema",
            category = LutCategory.CINEMATIC,
            description = "Realces dourados quentes com contraste fílmico suave e sombras ricas."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            val hiW = lum.pow(1.25f)
            val shW = (1f - lum).pow(1.7f)
            out[0] = (sCurve(r, 0.24f) + 0.075f * hiW + 0.015f * shW).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.22f) + 0.042f * hiW).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.24f) - 0.055f * hiW + 0.02f * shW).coerceIn(0f, 1f)
            applyMatteLift(out, 0.025f)
        },
        spec(
            id = "lut_nordic_film",
            name = "Nordic Film",
            category = LutCategory.ANALOG_FILM,
            description = "Paleta escandinava contida, cianos suaves, verdes dessaturados e pretos limpos."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            out[0] = (sCurve(r, 0.16f) - 0.025f * (1f - lum)).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.16f) + 0.012f * (1f - lum)).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.18f) + 0.045f * (1f - lum)).coerceIn(0f, 1f)
            applySaturation(out, 0.80f)
            applyMatteLift(out, 0.03f)
        },
        spec(
            id = "lut_urban_noir",
            name = "Urban Noir",
            category = LutCategory.URBAN,
            description = "Alto contraste urbano com sombras frias profundas e saturação seletiva reduzida."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            val shW = (1f - lum).pow(1.4f)
            out[0] = (sCurve(r, 0.45f) - 0.04f * shW).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.45f) - 0.01f * shW).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.45f) + 0.05f * shW).coerceIn(0f, 1f)
            applySaturation(out, 0.65f)
        },
        spec(
            id = "lut_classic_analog",
            name = "Classic Analog",
            category = LutCategory.ANALOG_FILM,
            description = "Estética de filme negativo 35 mm com sombras levemente esverdeadas e realces cremosos."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            val shW = (1f - lum).pow(1.6f)
            val hiW = lum.pow(1.4f)
            out[0] = (sCurve(r, 0.18f) + 0.045f * hiW - 0.01f * shW).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.16f) + 0.025f * hiW + 0.025f * shW).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.20f) - 0.035f * hiW + 0.015f * shW).coerceIn(0f, 1f)
            applyMatteLift(out, 0.04f)
            applySaturation(out, 0.94f)
        },
        spec(
            id = "lut_vintage_chrome",
            name = "Vintage Chrome",
            category = LutCategory.ANALOG_FILM,
            description = "Inspiração em filme positivo com vermelhos firmes, azuis densos e contraste marcante."
        ) { r, g, b, out ->
            out[0] = sCurve((r * 1.04f).coerceIn(0f, 1f), 0.34f)
            out[1] = sCurve((g * 0.99f).coerceIn(0f, 1f), 0.32f)
            out[2] = sCurve((b * 0.94f + 0.02f).coerceIn(0f, 1f), 0.36f)
            applySaturation(out, 1.08f)
        },
        spec(
            id = "lut_warm_editorial",
            name = "Warm Editorial",
            category = LutCategory.EDITORIAL,
            description = "Tom editorial quente e refinado com contraste moderado e branco marfim."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            out[0] = (sCurve(r, 0.20f) + 0.045f * lum).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.20f) + 0.020f * lum).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.22f) - 0.035f * lum).coerceIn(0f, 1f)
            applySaturation(out, 0.93f)
            applyMatteLift(out, 0.02f)
        },
        spec(
            id = "lut_cool_editorial",
            name = "Cool Editorial",
            category = LutCategory.EDITORIAL,
            description = "Paleta editorial limpa com neutralidade fria e realces perolados."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            out[0] = (sCurve(r, 0.22f) - 0.025f * (1f - lum)).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.22f) + 0.005f * lum).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.24f) + 0.042f * (1f - lum) + 0.012f * lum).coerceIn(0f, 1f)
            applySaturation(out, 0.88f)
        },
        spec(
            id = "lut_neutral_portrait",
            name = "Neutral Portrait",
            category = LutCategory.PORTRAIT,
            description = "Curva tonal equilibrada para retratos, com transição suave de realces e fidelidade de cor."
        ) { r, g, b, out ->
            out[0] = (sCurve(r, 0.14f) * 1.015f).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.14f) * 1.005f).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.15f) * 0.992f).coerceIn(0f, 1f)
            applySaturation(out, 0.96f)
        },
        spec(
            id = "lut_golden_landscape",
            name = "Golden Landscape",
            category = LutCategory.LANDSCAPE,
            description = "Realça luz dourada de pôr do sol em paisagens mantendo profundidade nos céus."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            val hiW = lum.pow(1.2f)
            out[0] = (sCurve(r, 0.26f) + 0.065f * hiW).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.25f) + 0.032f * hiW).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.26f) - 0.040f * hiW + 0.025f * (1f - lum)).coerceIn(0f, 1f)
            applySaturation(out, 1.12f)
        },
        spec(
            id = "lut_forest_film",
            name = "Forest Film",
            category = LutCategory.LANDSCAPE,
            description = "Verdes profundos de mata e sombras densas com atmosfera orgânica de filme."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            val greenDominance = (g - maxOf(r, b)).coerceAtLeast(0f)
            out[0] = (sCurve(r, 0.22f) - 0.04f * greenDominance + 0.015f * lum).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.22f) + 0.035f * (1f - lum) - 0.03f * greenDominance).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.24f) + 0.015f * (1f - lum) - 0.02f * lum).coerceIn(0f, 1f)
            applySaturation(out, 0.90f)
            applyMatteLift(out, 0.025f)
        },
        spec(
            id = "lut_ocean_film",
            name = "Ocean Film",
            category = LutCategory.LANDSCAPE,
            description = "Azuis aquáticos vibrantes com realces claros e sombras limpas."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            out[0] = (sCurve(r, 0.20f) - 0.035f * (1f - lum)).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.20f) + 0.030f * lum).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.22f) + 0.065f * (0.4f + 0.6f * lum)).coerceIn(0f, 1f)
            applySaturation(out, 1.05f)
        },
        spec(
            id = "lut_desert_tone",
            name = "Desert Tone",
            category = LutCategory.LANDSCAPE,
            description = "Tons quentes de areia, terracota suave e azuis dessaturados para sol intenso."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            out[0] = (sCurve(r, 0.18f) + 0.055f * (0.3f + 0.7f * lum)).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.18f) + 0.022f * lum).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.20f) - 0.055f * lum).coerceIn(0f, 1f)
            applySaturation(out, 0.88f)
            applyMatteLift(out, 0.03f)
        },
        spec(
            id = "lut_night_city",
            name = "Night City",
            category = LutCategory.URBAN,
            description = "Realces neon preservados, sombras índigo profundas e contraste noturno."
        ) { r, g, b, out ->
            val lum = ColorMath.luminance(r, g, b)
            val shW = (1f - lum).pow(1.6f)
            val hiW = lum.pow(1.7f)
            out[0] = (sCurve(r, 0.34f) - 0.03f * shW + 0.055f * hiW).coerceIn(0f, 1f)
            out[1] = (sCurve(g, 0.32f) + 0.01f * shW + 0.025f * hiW).coerceIn(0f, 1f)
            out[2] = (sCurve(b, 0.35f) + 0.095f * shW + 0.040f * hiW).coerceIn(0f, 1f)
            applySaturation(out, 1.10f)
        },
        spec(
            id = "lut_soft_matte",
            name = "Soft Matte",
            category = LutCategory.EDITORIAL,
            description = "Pretos suavemente elevados com acabamento fosco contemporâneo e cores calmas."
        ) { r, g, b, out ->
            out[0] = sCurve(r, 0.10f)
            out[1] = sCurve(g, 0.10f)
            out[2] = sCurve(b, 0.10f)
            applySaturation(out, 0.86f)
            applyMatteLift(out, 0.075f)
            out[0] = (out[0] * 0.96f + 0.01f).coerceIn(0f, 1f)
            out[1] = (out[1] * 0.96f + 0.008f).coerceIn(0f, 1f)
            out[2] = (out[2] * 0.96f + 0.005f).coerceIn(0f, 1f)
        },
        spec(
            id = "lut_classic_monochrome",
            name = "Classic Monochrome",
            category = LutCategory.BLACK_AND_WHITE,
            description = "Preto e branco clássico balanceado com filtro amarelo suave e gradação tonal ampla."
        ) { r, g, b, out ->
            val gray = sCurve((0.30f * r + 0.60f * g + 0.10f * b).coerceIn(0f, 1f), 0.32f)
            out[0] = gray
            out[1] = gray
            out[2] = gray
        },
        spec(
            id = "lut_silver_monochrome",
            name = "Silver Monochrome",
            category = LutCategory.BLACK_AND_WHITE,
            description = "Prata gelatinosa de alto impacto com contraste dramático e realces luminosos."
        ) { r, g, b, out ->
            val gray = sCurve((0.36f * r + 0.56f * g + 0.08f * b).coerceIn(0f, 1f), 0.52f)
            out[0] = (gray * 0.99f).coerceIn(0f, 1f)
            out[1] = gray
            out[2] = (gray * 1.02f).coerceIn(0f, 1f)
        },
        spec(
            id = "lut_sports_contrast",
            name = "Sports Contrast",
            category = LutCategory.SPORTS,
            description = "Microcontraste enérgico, cores vivas e resposta limpa para ação e esportes."
        ) { r, g, b, out ->
            out[0] = sCurve(r, 0.36f)
            out[1] = sCurve(g, 0.36f)
            out[2] = sCurve(b, 0.36f)
            applySaturation(out, 1.15f)
        },
        spec(
            id = "lut_studio_neutral",
            name = "Studio Neutral",
            category = LutCategory.PORTRAIT,
            description = "Referência neutra de estúdio com curva limpa, contraste preciso e cores fiéis."
        ) { r, g, b, out ->
            out[0] = sCurve(r, 0.10f)
            out[1] = sCurve(g, 0.10f)
            out[2] = sCurve(b, 0.10f)
            applySaturation(out, 1.02f)
        }
    )

    val allDescriptors: List<LutDescriptor> = specs.map { it.descriptor }

    private val specMap: Map<String, BuiltInLutSpec> = specs.associateBy { it.descriptor.id }

    fun findDescriptor(id: String): LutDescriptor? = specMap[id]?.descriptor

    /**
     * Synthesizes a 17³ [ParsedCubeLut] deterministically for a built-in LUT ID.
     */
    fun generateParsedLut(id: String): ParsedCubeLut? {
        val spec = specMap[id] ?: return null
        val n = BUILTIN_LUT_SIZE
        val table = FloatArray(n * n * n * 3)
        val out = FloatArray(3)
        val inv = 1f / (n - 1).toFloat()
        var ptr = 0
        for (bi in 0 until n) {
            val b = bi * inv
            for (gi in 0 until n) {
                val g = gi * inv
                for (ri in 0 until n) {
                    val r = ri * inv
                    spec.transform(r, g, b, out)
                    table[ptr++] = out[0].coerceIn(0f, 1f)
                    table[ptr++] = out[1].coerceIn(0f, 1f)
                    table[ptr++] = out[2].coerceIn(0f, 1f)
                }
            }
        }
        return ParsedCubeLut(
            title = spec.descriptor.name,
            size1D = 0,
            table1D = null,
            size3D = n,
            table3D = table,
            domainMin = floatArrayOf(0f, 0f, 0f),
            domainMax = floatArrayOf(1f, 1f, 1f),
            inferredProfile = ColorProfile.SRGB
        )
    }

    private fun spec(
        id: String,
        name: String,
        category: LutCategory,
        description: String,
        transform: (r: Float, g: Float, b: Float, out: FloatArray) -> Unit
    ): BuiltInLutSpec = BuiltInLutSpec(
        descriptor = LutDescriptor(
            id = id,
            name = name,
            category = category,
            description = description,
            type = LutType.LUT_3D,
            size1D = 0,
            size3D = BUILTIN_LUT_SIZE,
            inputColorProfile = ColorProfile.SRGB,
            isBuiltIn = true,
            isFavorite = false
        ),
        transform = transform
    )

    private fun sCurve(v: Float, strength: Float): Float {
        val x = v.coerceIn(0f, 1f)
        val sc = x * x * (3f - 2f * x)
        return (x + (sc - x) * strength).coerceIn(0f, 1f)
    }

    private fun applySaturation(rgb: FloatArray, factor: Float) {
        val lum = ColorMath.luminance(rgb[0], rgb[1], rgb[2])
        rgb[0] = (lum + (rgb[0] - lum) * factor).coerceIn(0f, 1f)
        rgb[1] = (lum + (rgb[1] - lum) * factor).coerceIn(0f, 1f)
        rgb[2] = (lum + (rgb[2] - lum) * factor).coerceIn(0f, 1f)
    }

    private fun applyMatteLift(rgb: FloatArray, lift: Float) {
        val scale = 1f - lift * 0.7f
        rgb[0] = (lift + rgb[0] * scale).coerceIn(0f, 1f)
        rgb[1] = (lift + rgb[1] * scale).coerceIn(0f, 1f)
        rgb[2] = (lift + rgb[2] * scale).coerceIn(0f, 1f)
    }
}
