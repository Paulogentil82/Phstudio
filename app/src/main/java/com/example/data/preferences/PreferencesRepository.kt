package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.ApplicationPreferences
import com.example.domain.model.ExportFormat
import com.example.domain.model.LutInterpolationMode
import com.example.domain.model.PreviewQuality
import com.example.domain.model.ResolutionPreset
import com.example.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.phStudioDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "ph_studio_preferences"
)

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val PREVIEW_QUALITY = stringPreferencesKey("preview_quality")
        val EXPORT_FORMAT = stringPreferencesKey("export_format")
        val EXPORT_QUALITY = intPreferencesKey("export_quality")
        val EXPORT_RESOLUTION = stringPreferencesKey("export_resolution")
        val PRESERVE_EXIF = booleanPreferencesKey("preserve_exif")
        val STRIP_GPS = booleanPreferencesKey("strip_gps")
        val GPU_ACCEL = booleanPreferencesKey("gpu_accel")
        val HAPTICS = booleanPreferencesKey("haptics")
        val AUTO_SAVE = booleanPreferencesKey("auto_save")
        val LUT_INTERPOLATION = stringPreferencesKey("lut_interpolation")
    }

    val preferences: Flow<ApplicationPreferences> = context.phStudioDataStore.data.map { prefs ->
        ApplicationPreferences(
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.DARK,
            previewQuality = prefs[Keys.PREVIEW_QUALITY]?.let { runCatching { PreviewQuality.valueOf(it) }.getOrNull() }
                ?: PreviewQuality.BALANCED,
            defaultExportFormat = prefs[Keys.EXPORT_FORMAT]?.let { runCatching { ExportFormat.valueOf(it) }.getOrNull() }
                ?: ExportFormat.JPEG,
            defaultExportQuality = prefs[Keys.EXPORT_QUALITY] ?: 92,
            defaultExportResolution = prefs[Keys.EXPORT_RESOLUTION]?.let { runCatching { ResolutionPreset.valueOf(it) }.getOrNull() }
                ?: ResolutionPreset.ORIGINAL,
            preserveExifByDefault = prefs[Keys.PRESERVE_EXIF] ?: true,
            stripGpsByDefault = prefs[Keys.STRIP_GPS] ?: true,
            gpuAccelerationEnabled = prefs[Keys.GPU_ACCEL] ?: true,
            hapticFeedbackEnabled = prefs[Keys.HAPTICS] ?: true,
            autoSaveEnabled = prefs[Keys.AUTO_SAVE] ?: true,
            defaultLutInterpolation = prefs[Keys.LUT_INTERPOLATION]
                ?.let { runCatching { LutInterpolationMode.valueOf(it) }.getOrNull() }
                ?: LutInterpolationMode.TETRAHEDRAL
        )
    }

    suspend fun updateThemeMode(mode: ThemeMode) {
        context.phStudioDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun updatePreviewQuality(quality: PreviewQuality) {
        context.phStudioDataStore.edit { it[Keys.PREVIEW_QUALITY] = quality.name }
    }

    suspend fun updateDefaultExportFormat(format: ExportFormat) {
        context.phStudioDataStore.edit { it[Keys.EXPORT_FORMAT] = format.name }
    }

    suspend fun updateDefaultExportQuality(quality: Int) {
        context.phStudioDataStore.edit { it[Keys.EXPORT_QUALITY] = quality.coerceIn(10, 100) }
    }

    suspend fun updateDefaultExportResolution(preset: ResolutionPreset) {
        context.phStudioDataStore.edit { it[Keys.EXPORT_RESOLUTION] = preset.name }
    }

    suspend fun updatePreserveExif(preserve: Boolean) {
        context.phStudioDataStore.edit { it[Keys.PRESERVE_EXIF] = preserve }
    }

    suspend fun updateStripGps(strip: Boolean) {
        context.phStudioDataStore.edit { it[Keys.STRIP_GPS] = strip }
    }

    suspend fun updateGpuAcceleration(enabled: Boolean) {
        context.phStudioDataStore.edit { it[Keys.GPU_ACCEL] = enabled }
    }

    suspend fun updateHapticFeedback(enabled: Boolean) {
        context.phStudioDataStore.edit { it[Keys.HAPTICS] = enabled }
    }

    suspend fun updateAutoSave(enabled: Boolean) {
        context.phStudioDataStore.edit { it[Keys.AUTO_SAVE] = enabled }
    }

    suspend fun updateDefaultLutInterpolation(mode: LutInterpolationMode) {
        context.phStudioDataStore.edit { it[Keys.LUT_INTERPOLATION] = mode.name }
    }

    suspend fun resetAll() {
        context.phStudioDataStore.edit { it.clear() }
    }
}
