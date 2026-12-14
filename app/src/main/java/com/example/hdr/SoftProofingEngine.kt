package com.example.hdr

import com.example.domain.model.GamutMappingIntent
import com.example.domain.model.HdrColorSpace
import com.example.domain.model.SoftProofingSettings

/**
 * Result of soft proofing simulation including out-of-gamut coverage metrics.
 */
data class SoftProofingStats(
    val outOfGamutPixelCount: Int,
    val totalPixels: Int,
    val targetColorSpace: HdrColorSpace,
    val renderingIntent: GamutMappingIntent
) {
    val outOfGamutPercent: Float
        get() = if (totalPixels > 0) (outOfGamutPixelCount.toFloat() / totalPixels.toFloat()) * 100f else 0f
}

/**
 * Display-space Soft Proofing engine ("Prova de cores") for PH Studio 1.7.
 *
 * Truthful simulation pipeline:
 *   `Linear Working Space -> Target Profile Space -> Gamut Mapping -> Display Space (sRGB / Display P3)`
 *
 * Important technical note:
 * Simulates RGB color-space gamut limitations on the device display. It does NOT claim
 * hardware-calibrated CMYK/paper ink proofing (no CMYK ICC LUT / spectrophotometer calibration).
 */
object SoftProofingEngine {

    const val DISPLAY_SIMULATION_DISCLAIMER_PT =
        "Simulação em tela do espaço de cor alvo (RGB). Não substitui prova de impressão CMYK calibrada por espectrofotômetro."

    /**
     * Applies soft proofing in-place to a linear RGB pixel in [workingSpace], converting to
     * [settings.targetColorSpace], applying [settings.renderingIntent], optionally flagging
     * out-of-gamut pixels with a crisp magenta overlay, and converting back to [displaySpace]
     * linear RGB for preview.
     *
     * Returns `true` if the pixel exceeded [settings.targetColorSpace]'s gamut before mapping.
     */
    fun proofLinearPixel(
        r: Float,
        g: Float,
        b: Float,
        workingSpace: HdrColorSpace,
        displaySpace: HdrColorSpace,
        settings: SoftProofingSettings,
        outDisplayLinearRgb: FloatArray,
        scratchTarget: FloatArray = FloatArray(3),
        scratchMapped: FloatArray = FloatArray(3)
    ): Boolean {
        val toTarget = ColorManagementEngine.getConversionMatrixFloat(workingSpace, settings.targetColorSpace)
        ColorManagementEngine.applyMatrix3x3(r, g, b, toTarget, scratchTarget)

        val wasOutOfGamut = GamutMappingEngine.mapLinearPixel(
            r = scratchTarget[0],
            g = scratchTarget[1],
            b = scratchTarget[2],
            targetSpace = settings.targetColorSpace,
            intent = settings.renderingIntent,
            outRgb = scratchMapped,
            upperLimit = 1.0f
        )

        if (wasOutOfGamut && settings.showGamutWarning) {
            // Subtle high-visibility magenta/cyan warning tint blended with proofed luminance
            val toDisplay = ColorManagementEngine.getConversionMatrixFloat(settings.targetColorSpace, displaySpace)
            ColorManagementEngine.applyMatrix3x3(
                scratchMapped[0], scratchMapped[1], scratchMapped[2], toDisplay, outDisplayLinearRgb
            )
            outDisplayLinearRgb[0] = (outDisplayLinearRgb[0] * 0.35f + 0.65f).coerceIn(0f, 1f)
            outDisplayLinearRgb[1] = (outDisplayLinearRgb[1] * 0.20f).coerceIn(0f, 1f)
            outDisplayLinearRgb[2] = (outDisplayLinearRgb[2] * 0.35f + 0.65f).coerceIn(0f, 1f)
        } else {
            val toDisplay = ColorManagementEngine.getConversionMatrixFloat(settings.targetColorSpace, displaySpace)
            ColorManagementEngine.applyMatrix3x3(
                scratchMapped[0], scratchMapped[1], scratchMapped[2], toDisplay, outDisplayLinearRgb
            )
            outDisplayLinearRgb[0] = outDisplayLinearRgb[0].coerceIn(0f, 1f)
            outDisplayLinearRgb[1] = outDisplayLinearRgb[1].coerceIn(0f, 1f)
            outDisplayLinearRgb[2] = outDisplayLinearRgb[2].coerceIn(0f, 1f)
        }
        return wasOutOfGamut
    }
}
