package com.example.hdr

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import android.view.WindowManager
import com.example.domain.model.HdrDisplayStatus
import com.example.domain.model.HdrPreviewMode

/**
 * Hardware HDR & Wide Color Gamut display capabilities queried truthfully from Android Display APIs.
 */
data class HdrDisplayReport(
    val isHdrCapable: Boolean,
    val isWideColorGamut: Boolean,
    val supportsUltraHdrGainmapApi: Boolean,
    val currentHdrSdrRatio: Float,        // 1.0f when SDR or unavailable; >1.0f when HDR headroom available
    val maxLuminanceNitsReported: Float?, // Null if Display.HdrCapabilities does not report physical luminance
    val supportedHdrTypesPt: List<String>,
    val status: HdrDisplayStatus
) {
    val summaryPt: String
        get() = when {
            isHdrCapable && supportsUltraHdrGainmapApi ->
                "Display HDR + Ultra HDR suportado (razão HDR/SDR atual: ${"%.2f".format(currentHdrSdrRatio)}x)."
            isHdrCapable ->
                "Display HDR suportado (modo ampla gama/float; API nativa Gainmap requer Android 14+)."
            isWideColorGamut ->
                "Display de ampla gama de cores (sem HDR de hardware ativo; prévia em SDR mapeado)."
            else ->
                "Display SDR padrão (prévia HDR renderizada via mapeamento tonal SDR)."
        }
}

/**
 * Display capability detector, dynamic `window.colorMode` manager, and HDR/SDR preview bitmap
 * presenter for PH Studio 1.7.
 */
object HdrDisplayCapabilities {

    @Suppress("DEPRECATION")
    fun query(context: Context, isHdrEditingActive: Boolean = false, previewMode: HdrPreviewMode = HdrPreviewMode.HDR_ACTIVE): HdrDisplayReport {
        val display: Display? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display
            } else {
                (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay
            }
        }.getOrNull()

        val isWideGamut = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.resources.configuration.isScreenWideColorGamut || (display?.isWideColorGamut == true)
        } else {
            false
        }

        val hdrCaps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) display?.hdrCapabilities else null
        val isHdrDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            (display?.isHdr == true) || ((hdrCaps?.supportedHdrTypes?.isNotEmpty()) == true)
        } else {
            (hdrCaps?.supportedHdrTypes?.isNotEmpty()) == true
        }

        val supportsGainmapApi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val hdrSdrRatio = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && display != null) {
            runCatching {
                if (display.isHdrSdrRatioAvailable) display.hdrSdrRatio else 1.0f
            }.getOrDefault(1.0f)
        } else {
            if (isHdrDisplay) 2.0f else 1.0f
        }

        val maxLumNits = hdrCaps?.desiredMaxLuminance?.takeIf { it > 0f && it.isFinite() }
        val types = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && hdrCaps != null) {
            for (t in hdrCaps.supportedHdrTypes) {
                when (t) {
                    Display.HdrCapabilities.HDR_TYPE_HDR10 -> types.add("HDR10")
                    Display.HdrCapabilities.HDR_TYPE_HLG -> types.add("HLG")
                    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> types.add("Dolby Vision")
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> types.add("HDR10+")
                }
            }
        }

        val status = when {
            !isHdrDisplay -> HdrDisplayStatus.HDR_UNAVAILABLE
            isHdrEditingActive && previewMode == HdrPreviewMode.HDR_ACTIVE -> HdrDisplayStatus.HDR_ACTIVE
            else -> HdrDisplayStatus.SDR_PREVIEW
        }

        return HdrDisplayReport(
            isHdrCapable = isHdrDisplay,
            isWideColorGamut = isWideGamut,
            supportsUltraHdrGainmapApi = supportsGainmapApi,
            currentHdrSdrRatio = hdrSdrRatio.coerceAtLeast(1.0f),
            maxLuminanceNitsReported = maxLumNits,
            supportedHdrTypesPt = types.distinct(),
            status = status
        )
    }

    /**
     * Dynamically enables `ActivityInfo.COLOR_MODE_HDR` while viewing genuine HDR content on
     * supported devices, and cleanly restores `ActivityInfo.COLOR_MODE_DEFAULT` when exiting HDR
     * or switching back to SDR preview.
     */
    fun applyWindowHdrColorMode(activity: Activity?, enableHdr: Boolean) {
        if (activity == null) return
        val window = activity.window ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val targetMode = if (enableHdr) {
                ActivityInfo.COLOR_MODE_HDR
            } else {
                ActivityInfo.COLOR_MODE_DEFAULT
            }
            if (window.colorMode != targetMode) {
                window.colorMode = targetMode
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val targetMode = if (enableHdr) {
                ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
            } else {
                ActivityInfo.COLOR_MODE_DEFAULT
            }
            if (window.colorMode != targetMode) {
                window.colorMode = targetMode
            }
        }
    }

    /**
     * Builds the optimal display [Bitmap] for the current [previewMode] and hardware capabilities:
     * - On Android 14+ HDR displays in [HdrPreviewMode.HDR_ACTIVE] with a valid regenerated
     *   [gainMap], attaches `android.graphics.Gainmap` directly to the SDR base bitmap for genuine
     *   hardware Ultra HDR display!
     * - On Android 8–13 wide/HDR displays in [HdrPreviewMode.HDR_ACTIVE], renders `RGBA_F16` extended
     *   sRGB when requested.
     * - In SDR modes or on SDR displays, delivers the cleanly tone-mapped SDR compatibility bitmap.
     */
    fun buildDisplayBitmap(
        sdrBitmap: Bitmap,
        hdrBuffer: HdrImageBuffer?,
        gainMap: DecodedGainMap?,
        report: HdrDisplayReport,
        previewMode: HdrPreviewMode
    ): Bitmap {
        if (previewMode != HdrPreviewMode.HDR_ACTIVE || !report.isHdrCapable) {
            return sdrBitmap
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && gainMap != null) {
            val androidGm = GainMapProcessor.toAndroidGainmap(gainMap)
            if (androidGm != null) {
                val mutableOrCopy = sdrBitmap.copy(Bitmap.Config.ARGB_8888, true)
                mutableOrCopy.gainmap = androidGm
                return mutableOrCopy
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hdrBuffer != null && hdrBuffer.hasExtendedHdrValues()) {
            return runCatching { hdrBuffer.toRgbaF16HdrBitmap() }.getOrDefault(sdrBitmap)
        }
        return sdrBitmap
    }
}
