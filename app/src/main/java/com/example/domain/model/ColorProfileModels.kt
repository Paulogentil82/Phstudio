package com.example.domain.model

import com.squareup.moshi.JsonClass

/**
 * Explicit opto-electronic transfer function (OETF/EOTF) model so LUTs and RAW working spaces
 * can specify input and output transfer encodings independently from primaries.
 */
@JsonClass(generateAdapter = false)
enum class TransferFunction(
    val labelPt: String,
    val shortLabel: String,
    val isSupportedForProcessing: Boolean
) {
    SRGB("Curva sRGB (IEC 61966-2-1)", "sRGB", true),
    BT_709("Curva BT.709 (Rec.709)", "BT.709", true),
    GAMMA_2_2("Gama 2.2 (Adobe RGB)", "γ 2.2", true),
    GAMMA_1_8("Gama 1.8 (ROMM / ProPhoto)", "γ 1.8", true),
    LINEAR("Cena Linear (γ 1.0)", "Linear", true),
    LOG_UNSUPPORTED("Curva Log (Não suportada)", "Log", false)
}

/**
 * Extensible color profile model for PH Studio 1.2 / 1.3+.
 *
 * Processing status is explicitly encoded via [isSupportedForProcessing] so unsupported
 * encodings (camera Log curves, future HDR PQ/HLG) are never silently misprocessed or
 * falsely advertised as complete.
 */
@JsonClass(generateAdapter = false)
enum class ColorProfile(
    val labelPt: String,
    val shortLabel: String,
    val isSupportedForProcessing: Boolean,
    val defaultTransferFunction: TransferFunction,
    val transferSummaryPt: String
) {
    SRGB(
        labelPt = "sRGB (Padrão Web / Android)",
        shortLabel = "sRGB",
        isSupportedForProcessing = true,
        defaultTransferFunction = TransferFunction.SRGB,
        transferSummaryPt = "Curva sRGB padrão IEC 61966-2-1 com gamut sRGB."
    ),
    REC_709(
        labelPt = "Rec.709 (Vídeo / Cinema SDR)",
        shortLabel = "Rec.709",
        isSupportedForProcessing = true,
        defaultTransferFunction = TransferFunction.BT_709,
        transferSummaryPt = "Primárias Rec.709 (compatíveis com sRGB) e função de transferência BT.709."
    ),
    DISPLAY_P3(
        labelPt = "Display P3 (Wide Gamut)",
        shortLabel = "P3",
        isSupportedForProcessing = true,
        defaultTransferFunction = TransferFunction.SRGB,
        transferSummaryPt = "Gamut ampliado Display P3 convertido via matriz linear XYZ D65 com mapeamento seguro."
    ),
    ADOBE_RGB(
        labelPt = "Adobe RGB (1998)",
        shortLabel = "AdobeRGB",
        isSupportedForProcessing = true,
        defaultTransferFunction = TransferFunction.GAMMA_2_2,
        transferSummaryPt = "Gama 2.2 e primárias Adobe RGB (1998) convertidas via matriz linear XYZ D65."
    ),
    PROPHOTO_RGB(
        labelPt = "ProPhoto RGB (ROMM)",
        shortLabel = "ProPhoto",
        isSupportedForProcessing = true,
        defaultTransferFunction = TransferFunction.GAMMA_1_8,
        transferSummaryPt = "Gamut amplo ProPhoto/ROMM RGB adaptado via Bradford D50↔D65 com curva gama 1.8."
    ),
    LINEAR_RGB(
        labelPt = "RGB Linear (Cena Linear)",
        shortLabel = "Linear",
        isSupportedForProcessing = true,
        defaultTransferFunction = TransferFunction.LINEAR,
        transferSummaryPt = "Luz linear (gama 1.0) com primárias sRGB/Rec.709."
    ),
    LOG_UNSUPPORTED(
        labelPt = "Log de Câmera (Não suportado)",
        shortLabel = "Log",
        isSupportedForProcessing = false,
        defaultTransferFunction = TransferFunction.LOG_UNSUPPORTED,
        transferSummaryPt = "Curvas Log proprietárias (S-Log, V-Log, C-Log, LogC) requerem perfil técnico dedicado ainda não suportado."
    ),
    FUTURE_RAW(
        labelPt = "RAW Linear de Câmera (Use o painel RAW)",
        shortLabel = "RAW",
        isSupportedForProcessing = false,
        defaultTransferFunction = TransferFunction.LINEAR,
        transferSummaryPt = "Perfis de câmera DNG são aplicados no motor de revelação RAW antes dos LUTs criativos."
    ),
    FUTURE_HDR(
        labelPt = "HDR PQ / HLG (Planejado)",
        shortLabel = "HDR",
        isSupportedForProcessing = false,
        defaultTransferFunction = TransferFunction.LOG_UNSUPPORTED,
        transferSummaryPt = "Reservado para fluxo futuro de grande alcance dinâmico (10-bit/HDR)."
    );

    companion object {
        val selectableLutProfiles: List<ColorProfile> = listOf(
            SRGB,
            REC_709,
            DISPLAY_P3,
            ADOBE_RGB,
            PROPHOTO_RGB,
            LINEAR_RGB,
            LOG_UNSUPPORTED
        )
    }
}
