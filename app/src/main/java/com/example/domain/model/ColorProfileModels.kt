package com.example.domain.model

import com.squareup.moshi.JsonClass

/**
 * Extensible color profile model for PH Studio 1.2+.
 *
 * Processing status is explicitly encoded via [isSupportedForProcessing] so unsupported
 * encodings (camera Log curves, future RAW profiles, future HDR PQ/HLG) are never
 * silently misprocessed or falsely advertised as complete.
 */
@JsonClass(generateAdapter = false)
enum class ColorProfile(
    val labelPt: String,
    val shortLabel: String,
    val isSupportedForProcessing: Boolean,
    val transferSummaryPt: String
) {
    SRGB(
        labelPt = "sRGB (Padrão Web / Android)",
        shortLabel = "sRGB",
        isSupportedForProcessing = true,
        transferSummaryPt = "Curva sRGB padrão IEC 61966-2-1 com gamut sRGB."
    ),
    REC_709(
        labelPt = "Rec.709 (Vídeo / Cinema SDR)",
        shortLabel = "Rec.709",
        isSupportedForProcessing = true,
        transferSummaryPt = "Primárias Rec.709 (compatíveis com sRGB) e função de transferência BT.709."
    ),
    DISPLAY_P3(
        labelPt = "Display P3 (Wide Gamut)",
        shortLabel = "P3",
        isSupportedForProcessing = true,
        transferSummaryPt = "Gamut ampliado Display P3 convertido via matriz linear XYZ D65 com mapeamento seguro."
    ),
    ADOBE_RGB(
        labelPt = "Adobe RGB (1998)",
        shortLabel = "AdobeRGB",
        isSupportedForProcessing = true,
        transferSummaryPt = "Gama 2.2 e primárias Adobe RGB (1998) convertidas via matriz linear XYZ D65."
    ),
    LINEAR_RGB(
        labelPt = "RGB Linear (Cena Linear)",
        shortLabel = "Linear",
        isSupportedForProcessing = true,
        transferSummaryPt = "Luz linear (gama 1.0) com primárias sRGB/Rec.709."
    ),
    LOG_UNSUPPORTED(
        labelPt = "Log de Câmera (Não suportado)",
        shortLabel = "Log",
        isSupportedForProcessing = false,
        transferSummaryPt = "Curvas Log proprietárias (S-Log, V-Log, C-Log, LogC) requerem perfil técnico dedicado ainda não suportado."
    ),
    FUTURE_RAW(
        labelPt = "Perfil RAW de Câmera (Planejado)",
        shortLabel = "RAW",
        isSupportedForProcessing = false,
        transferSummaryPt = "Reservado para fase futura de revelação RAW/DNG."
    ),
    FUTURE_HDR(
        labelPt = "HDR PQ / HLG (Planejado)",
        shortLabel = "HDR",
        isSupportedForProcessing = false,
        transferSummaryPt = "Reservado para fluxo futuro de grande alcance dinâmico (10-bit/HDR)."
    );

    companion object {
        val selectableLutProfiles: List<ColorProfile> = listOf(
            SRGB,
            REC_709,
            DISPLAY_P3,
            ADOBE_RGB,
            LINEAR_RGB,
            LOG_UNSUPPORTED
        )
    }
}
