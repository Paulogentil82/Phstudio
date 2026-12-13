package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.example.domain.model.ThemeMode

private val PhStudioDarkColorScheme = darkColorScheme(
    primary = CobaltAccent,
    onPrimary = OnCobalt,
    primaryContainer = CobaltContainerDark,
    onPrimaryContainer = StudioTextPrimary,
    secondary = Color(0xFF60A5FA),
    onSecondary = ObsidianBg,
    secondaryContainer = ElevatedControl,
    onSecondaryContainer = StudioTextPrimary,
    tertiary = SignalAmber,
    onTertiary = ObsidianBg,
    background = ObsidianBg,
    onBackground = StudioTextPrimary,
    surface = CharcoalSurface,
    onSurface = StudioTextPrimary,
    surfaceVariant = SlatePanel,
    onSurfaceVariant = StudioTextSecondary,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = Color(0xFF14161A),
    surfaceContainer = CharcoalSurface,
    surfaceContainerHigh = SlatePanel,
    surfaceContainerHighest = ElevatedControl,
    outline = HairlineDivider,
    outlineVariant = Color(0xFF23252C),
    error = SignalRed,
    onError = Color.White
)

private val PhStudioLightColorScheme = lightColorScheme(
    primary = CobaltAccent,
    onPrimary = OnCobalt,
    primaryContainer = CobaltContainerLight,
    onPrimaryContainer = LightTextPrimary,
    secondary = CobaltAccentPressed,
    onSecondary = Color.White,
    secondaryContainer = LightPanel,
    onSecondaryContainer = LightTextPrimary,
    background = LightCanvasBg,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightPanel,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = LightCanvasBg,
    surfaceContainer = LightSurface,
    surfaceContainerHigh = LightPanel,
    surfaceContainerHighest = Color(0xFFE2E5EC),
    outline = LightDivider,
    outlineVariant = Color(0xFFE5E7EB),
    error = SignalRed,
    onError = Color.White
)

val PhStudioShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

@Composable
fun PhStudioTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val useDarkTheme = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val colorScheme = if (useDarkTheme) PhStudioDarkColorScheme else PhStudioLightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !useDarkTheme
                    isAppearanceLightNavigationBars = !useDarkTheme
                }
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = PhStudioTypography,
        shapes = PhStudioShapes,
        content = content
    )
}
