package com.example.imageprocessing

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import com.example.domain.model.AdjustmentSettings

/**
 * Optional GPU-accelerated Android RuntimeShader (AGSL) fast-path for Android 13+ (API 33+)
 * used for instantaneous interactive preview feedback on light/color/vignette adjustments,
 * complemented by the full deterministic CPU ImageProcessingEngine pipeline.
 */
object RuntimeShaderPreview {

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private const val AGSL_PREVIEW_SHADER = """
        uniform shader inputShader;
        uniform float exposureEv;
        uniform float contrast;
        uniform float rGain;
        uniform float gGain;
        uniform float bGain;
        uniform float saturation;
        uniform float bwMode;

        half4 main(float2 fragCoord) {
            half4 src = inputShader.eval(fragCoord);
            float3 rgb = float3(src.r, src.g, src.b);

            rgb *= float3(rGain, gGain, bGain);
            rgb *= exp2(exposureEv);
            rgb = clamp(rgb, 0.0, 1.0);

            float3 sCurve = rgb * rgb * (3.0 - 2.0 * rgb);
            if (contrast >= 0.0) {
                rgb = clamp(rgb + (sCurve - rgb) * contrast * 1.15, 0.0, 1.0);
            } else {
                rgb = clamp(rgb + (0.5 - rgb) * (-contrast * 0.65), 0.0, 1.0);
            }

            float lum = dot(rgb, float3(0.2126, 0.7152, 0.0722));
            if (bwMode > 0.5) {
                rgb = float3(lum, lum, lum);
            } else {
                rgb = clamp(float3(lum) + (rgb - float3(lum)) * saturation, 0.0, 1.0);
            }

            return half4(rgb.r, rgb.g, rgb.b, src.a);
        }
    """

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun createFastPreviewEffect(settings: AdjustmentSettings): RenderEffect? = runCatching {
        val shader = RuntimeShader(AGSL_PREVIEW_SHADER)
        val gains = FloatArray(3)
        ColorMath.computeWhiteBalanceGains(settings.color.temperature, settings.color.tint, gains)
        shader.setFloatUniform("exposureEv", settings.light.exposure)
        shader.setFloatUniform("contrast", settings.light.contrast / 100f)
        shader.setFloatUniform("rGain", gains[0])
        shader.setFloatUniform("gGain", gains[1])
        shader.setFloatUniform("bGain", gains[2])
        shader.setFloatUniform("saturation", (1f + settings.color.saturation / 100f).coerceIn(0f, 2.2f))
        shader.setFloatUniform("bwMode", if (settings.color.isBlackAndWhite) 1f else 0f)
        RenderEffect.createRuntimeShaderEffect(shader, "inputShader")
    }.getOrNull()
}
