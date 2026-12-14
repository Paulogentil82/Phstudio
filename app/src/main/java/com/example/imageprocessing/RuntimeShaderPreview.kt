package com.example.imageprocessing

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import com.example.domain.model.AdjustmentSettings

/**
 * GPU-accelerated Android RuntimeShader (AGSL) preview path for Android 13+ (API 33+).
 * Mirrors the exact mathematical pipeline of [ColorMath] (sRGB<->Linear exposure with filmic
 * shoulder roll-off, luminance-preserving white balance, gamma, brightness, tonal masks,
 * S-curve contrast, skin-protected vibrance, saturation, and B&W) to maintain visual parity
 * with the CPU engine while avoiding double-application of adjustments.
 */
object RuntimeShaderPreview {

    @Volatile
    private var shaderDisabledByRuntimeError: Boolean = false

    fun isSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !shaderDisabledByRuntimeError

    /**
     * Returns true when the current [settings] can be rendered purely on GPU via RuntimeShader
     * directly from the original bitmap without needing multi-pass CPU stages (RAW development,
     * curves, HSL, color grading, LUT, spatial effects, detail, masks, crop, or perspective).
     */
    fun supportsFullSettingsOnGpu(
        settings: AdjustmentSettings,
        isRaw: Boolean = false
    ): Boolean =
        !isRaw &&
            isSupported() &&
            settings.rawDevelopment.isNeutral() &&
            settings.curves.isNeutral() &&
            settings.hsl.isNeutral() &&
            settings.colorGrading.isNeutral() &&
            settings.lut.isNeutral() &&
            settings.effects.isNeutral() &&
            settings.detail.isNeutral() &&
            settings.masks.isNeutral() &&
            settings.restoration.isNeutral() &&
            settings.optical.isNeutral() &&
            settings.hdr.isNeutral() &&
            settings.crop.isNeutral() &&
            settings.geometry.isNeutral()

    private const val AGSL_PREVIEW_SHADER = """
        uniform shader inputShader;
        uniform float rGain;
        uniform float gGain;
        uniform float bGain;
        uniform float exposureEv;
        uniform float gammaVal;
        uniform float brightnessVal;
        uniform float highlightsVal;
        uniform float shadowsVal;
        uniform float whitesVal;
        uniform float blacksVal;
        uniform float contrastVal;
        uniform float vibranceVal;
        uniform float saturationVal;
        uniform float bwMode;

        float srgbToLinear(float c) {
            return (c <= 0.04045) ? (c / 12.92) : pow((c + 0.055) / 1.055, 2.4);
        }

        float linearToSrgb(float c) {
            float cl = clamp(c, 0.0, 1.0);
            return (cl <= 0.0031308) ? (cl * 12.92) : (1.055 * pow(cl, 1.0 / 2.4) - 0.055);
        }

        float filmicLinearScale(float v) {
            if (v <= 0.0) return 0.0;
            if (v <= 0.72) return v;
            float excess = v - 0.72;
            return clamp(0.72 + 0.28 * (excess / (excess + 0.28)), 0.0, 1.0);
        }

        float sCurveContrast(float v, float c) {
            float x = clamp(v, 0.0, 1.0);
            float sc = x * x * (3.0 - 2.0 * x);
            if (c >= 0.0) {
                return clamp(x + (sc - x) * c * 1.15, 0.0, 1.0);
            } else {
                return clamp(x + (0.5 - x) * (-c * 0.65), 0.0, 1.0);
            }
        }

        half4 main(float2 fragCoord) {
            half4 src = inputShader.eval(fragCoord);
            float a = float(src.a);
            if (a <= 0.0001) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }
            // Unpremultiply alpha for accurate color math
            float r = clamp(float(src.r) / a, 0.0, 1.0);
            float g = clamp(float(src.g) / a, 0.0, 1.0);
            float b = clamp(float(src.b) / a, 0.0, 1.0);

            // 1. White Balance
            r = clamp(r * rGain, 0.0, 1.0);
            g = clamp(g * gGain, 0.0, 1.0);
            b = clamp(b * bGain, 0.0, 1.0);

            // 2. Linear-light Exposure with smooth filmic shoulder
            if (abs(exposureEv) > 0.001) {
                float evMult = exp2(exposureEv);
                r = linearToSrgb(filmicLinearScale(srgbToLinear(r) * evMult));
                g = linearToSrgb(filmicLinearScale(srgbToLinear(g) * evMult));
                b = linearToSrgb(filmicLinearScale(srgbToLinear(b) * evMult));
            }

            // 3. Gamma
            if (abs(gammaVal) > 0.01) {
                float gammaExp = exp2(-gammaVal / 100.0);
                r = pow(clamp(r, 0.0, 1.0), gammaExp);
                g = pow(clamp(g, 0.0, 1.0), gammaExp);
                b = pow(clamp(b, 0.0, 1.0), gammaExp);
            }

            // 4. Brightness
            if (abs(brightnessVal) > 0.01) {
                float br = (brightnessVal / 100.0) * 0.35;
                r = clamp(r + br * (1.0 - r * 0.45) * (0.35 + 0.65 * r), 0.0, 1.0);
                g = clamp(g + br * (1.0 - g * 0.45) * (0.35 + 0.65 * g), 0.0, 1.0);
                b = clamp(b + br * (1.0 - b * 0.45) * (0.35 + 0.65 * b), 0.0, 1.0);
            }

            // 5. Region-based tonal masks
            if (abs(highlightsVal) > 0.01 || abs(shadowsVal) > 0.01 ||
                abs(whitesVal) > 0.01 || abs(blacksVal) > 0.01) {
                float lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                float deltaLum = 0.0;

                if (abs(shadowsVal) > 0.01) {
                    float sm = (1.0 - smoothstep(0.05, 0.58, lum)) * smoothstep(0.0, 0.03, lum + 0.02);
                    deltaLum += (shadowsVal / 100.0) * 0.36 * sm;
                }
                if (abs(highlightsVal) > 0.01) {
                    float hm = smoothstep(0.42, 0.95, lum);
                    deltaLum += (highlightsVal / 100.0) * 0.36 * hm;
                }
                if (abs(blacksVal) > 0.01) {
                    float bm = 1.0 - smoothstep(0.0, 0.30, lum);
                    deltaLum += (blacksVal / 100.0) * 0.25 * bm;
                }
                if (abs(whitesVal) > 0.01) {
                    float wm = smoothstep(0.70, 1.0, lum);
                    deltaLum += (whitesVal / 100.0) * 0.25 * wm;
                }

                if (abs(deltaLum) > 0.00001) {
                    float targetLum = clamp(lum + deltaLum, 0.0, 1.0);
                    if (lum > 0.0001) {
                        float ratio = targetLum / lum;
                        r = clamp(r * ratio * 0.65 + (r + deltaLum) * 0.35, 0.0, 1.0);
                        g = clamp(g * ratio * 0.65 + (g + deltaLum) * 0.35, 0.0, 1.0);
                        b = clamp(b * ratio * 0.65 + (b + deltaLum) * 0.35, 0.0, 1.0);
                    } else {
                        r = clamp(r + deltaLum, 0.0, 1.0);
                        g = clamp(g + deltaLum, 0.0, 1.0);
                        b = clamp(b + deltaLum, 0.0, 1.0);
                    }
                }
            }

            // 6. S-curve Contrast
            if (abs(contrastVal) > 0.01) {
                float c = clamp(contrastVal / 100.0, -1.0, 1.0);
                r = sCurveContrast(r, c);
                g = sCurveContrast(g, c);
                b = sCurveContrast(b, c);
            }

            // 7. Vibrance, Saturation & B&W
            if (bwMode > 0.5) {
                float gray = clamp(0.2126 * r + 0.7152 * g + 0.0722 * b, 0.0, 1.0);
                r = gray;
                g = gray;
                b = gray;
            } else {
                if (abs(vibranceVal) > 0.01) {
                    float maxC = max(r, max(g, b));
                    float minC = min(r, min(g, b));
                    float avg = (r + g + b) / 3.0;
                    float sat = maxC - minC;
                    float skinProt = (r > g && g > b && (r - b) > 0.05) ? 0.45 : 1.0;
                    float amt = (vibranceVal / 100.0) * (1.0 - sat) * skinProt * 0.85;
                    r = clamp(r + (r - avg) * amt, 0.0, 1.0);
                    g = clamp(g + (g - avg) * amt, 0.0, 1.0);
                    b = clamp(b + (b - avg) * amt, 0.0, 1.0);
                }
                if (abs(saturationVal) > 0.01) {
                    float lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                    float factor = clamp(1.0 + saturationVal / 100.0, 0.0, 2.2);
                    r = clamp(lum + (r - lum) * factor, 0.0, 1.0);
                    g = clamp(lum + (g - lum) * factor, 0.0, 1.0);
                    b = clamp(lum + (b - lum) * factor, 0.0, 1.0);
                }
            }

            return half4(r * a, g * a, b * a, a);
        }
    """

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun createPreviewEffect(settings: AdjustmentSettings): RenderEffect? {
        if (!isSupported()) return null
        return try {
            val shader = RuntimeShader(AGSL_PREVIEW_SHADER)
            val gains = FloatArray(3)
            ColorMath.computeWhiteBalanceGains(settings.color.temperature, settings.color.tint, gains)
            shader.setFloatUniform("rGain", gains[0])
            shader.setFloatUniform("gGain", gains[1])
            shader.setFloatUniform("bGain", gains[2])
            shader.setFloatUniform("exposureEv", settings.light.exposure)
            shader.setFloatUniform("gammaVal", settings.light.gamma)
            shader.setFloatUniform("brightnessVal", settings.light.brightness)
            shader.setFloatUniform("highlightsVal", settings.light.highlights)
            shader.setFloatUniform("shadowsVal", settings.light.shadows)
            shader.setFloatUniform("whitesVal", settings.light.whites)
            shader.setFloatUniform("blacksVal", settings.light.blacks)
            shader.setFloatUniform("contrastVal", settings.light.contrast)
            shader.setFloatUniform("vibranceVal", settings.color.vibrance)
            shader.setFloatUniform("saturationVal", settings.color.saturation)
            shader.setFloatUniform("bwMode", if (settings.color.isBlackAndWhite) 1f else 0f)
            RenderEffect.createRuntimeShaderEffect(shader, "inputShader")
        } catch (_: Throwable) {
            // Permanently fall back to deterministic CPU path for this session if GPU shader fails
            shaderDisabledByRuntimeError = true
            null
        }
    }

    internal fun resetRuntimeFallbackForTest() {
        shaderDisabledByRuntimeError = false
    }
}
