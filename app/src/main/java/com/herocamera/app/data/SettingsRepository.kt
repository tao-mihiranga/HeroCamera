package com.herocamera.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.herocamera.app.camera.PhotographicStyle
import com.herocamera.app.domain.AspectChoice
import com.herocamera.app.domain.GridType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "hero_camera_settings")

data class UserSettings(
    val style: PhotographicStyle = PhotographicStyle.STANDARD,
    val styleIntensity: Float = 1f,
    val lightCorrectionEnabled: Boolean = true,
    val aiAutoIsoEnabled: Boolean = true,
    val softwareEisEnabled: Boolean = true,
    val sceneOptimizerEnabled: Boolean = true,
    val autoHdrEnabled: Boolean = false,
    val autoEnhanceAfterCapture: Boolean = false,
    val qualityWarningEnabled: Boolean = true,
    val gridType: GridType = GridType.THIRDS,
    val aspectChoice: AspectChoice = AspectChoice.FULL,
    val ghostOpacity: Float = 0.35f,
    val ghostVisibleByDefault: Boolean = true,
    val mirrorSelfieEnabled: Boolean = true,
    val compareAfterCapture: Boolean = true,
    val videoAudioEnabled: Boolean = true
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val STYLE = stringPreferencesKey("style")
        val STYLE_INTENSITY = floatPreferencesKey("style_intensity")
        val LIGHT_CORRECTION = booleanPreferencesKey("light_correction")
        val AI_AUTO_ISO = booleanPreferencesKey("ai_auto_iso")
        val SOFTWARE_EIS = booleanPreferencesKey("software_eis")
        val SCENE_OPTIMIZER = booleanPreferencesKey("scene_optimizer")
        val AUTO_HDR = booleanPreferencesKey("auto_hdr")
        val AUTO_ENHANCE = booleanPreferencesKey("auto_enhance")
        val QUALITY_WARNING = booleanPreferencesKey("quality_warning")
        val GRID = stringPreferencesKey("grid")
        val ASPECT = stringPreferencesKey("aspect")
        val GHOST_OPACITY = floatPreferencesKey("ghost_opacity")
        val GHOST_VISIBLE = booleanPreferencesKey("ghost_visible")
        val MIRROR_SELFIE = booleanPreferencesKey("mirror_selfie")
        val COMPARE_AFTER = booleanPreferencesKey("compare_after")
        val VIDEO_AUDIO = booleanPreferencesKey("video_audio")
    }

    val settings: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        UserSettings(
            style = runCatching { PhotographicStyle.valueOf(prefs[Keys.STYLE] ?: "") }.getOrDefault(PhotographicStyle.STANDARD),
            styleIntensity = prefs[Keys.STYLE_INTENSITY] ?: 1f,
            lightCorrectionEnabled = prefs[Keys.LIGHT_CORRECTION] ?: true,
            aiAutoIsoEnabled = prefs[Keys.AI_AUTO_ISO] ?: true,
            softwareEisEnabled = prefs[Keys.SOFTWARE_EIS] ?: true,
            sceneOptimizerEnabled = prefs[Keys.SCENE_OPTIMIZER] ?: true,
            autoHdrEnabled = prefs[Keys.AUTO_HDR] ?: false,
            autoEnhanceAfterCapture = prefs[Keys.AUTO_ENHANCE] ?: false,
            qualityWarningEnabled = prefs[Keys.QUALITY_WARNING] ?: true,
            gridType = runCatching { GridType.valueOf(prefs[Keys.GRID] ?: "") }.getOrDefault(GridType.THIRDS),
            aspectChoice = runCatching { AspectChoice.valueOf(prefs[Keys.ASPECT] ?: "") }.getOrDefault(AspectChoice.FULL),
            ghostOpacity = prefs[Keys.GHOST_OPACITY] ?: 0.35f,
            ghostVisibleByDefault = prefs[Keys.GHOST_VISIBLE] ?: true,
            mirrorSelfieEnabled = prefs[Keys.MIRROR_SELFIE] ?: true,
            compareAfterCapture = prefs[Keys.COMPARE_AFTER] ?: true,
            videoAudioEnabled = prefs[Keys.VIDEO_AUDIO] ?: true
        )
    }

    suspend fun setStyle(style: PhotographicStyle) = edit { it[Keys.STYLE] = style.name }
    suspend fun setStyleIntensity(value: Float) = edit { it[Keys.STYLE_INTENSITY] = value.coerceIn(0f, 1f) }
    suspend fun setLightCorrection(value: Boolean) = edit { it[Keys.LIGHT_CORRECTION] = value }
    suspend fun setAiAutoIso(value: Boolean) = edit { it[Keys.AI_AUTO_ISO] = value }
    suspend fun setSoftwareEis(value: Boolean) = edit { it[Keys.SOFTWARE_EIS] = value }
    suspend fun setSceneOptimizer(value: Boolean) = edit { it[Keys.SCENE_OPTIMIZER] = value }
    suspend fun setAutoHdr(value: Boolean) = edit { it[Keys.AUTO_HDR] = value }
    suspend fun setAutoEnhance(value: Boolean) = edit { it[Keys.AUTO_ENHANCE] = value }
    suspend fun setQualityWarning(value: Boolean) = edit { it[Keys.QUALITY_WARNING] = value }
    suspend fun setGrid(value: GridType) = edit { it[Keys.GRID] = value.name }
    suspend fun setAspect(value: AspectChoice) = edit { it[Keys.ASPECT] = value.name }
    suspend fun setGhostOpacity(value: Float) = edit { it[Keys.GHOST_OPACITY] = value.coerceIn(0f, 1f) }
    suspend fun setGhostVisible(value: Boolean) = edit { it[Keys.GHOST_VISIBLE] = value }
    suspend fun setMirrorSelfie(value: Boolean) = edit { it[Keys.MIRROR_SELFIE] = value }
    suspend fun setCompareAfter(value: Boolean) = edit { it[Keys.COMPARE_AFTER] = value }
    suspend fun setVideoAudio(value: Boolean) = edit { it[Keys.VIDEO_AUDIO] = value }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.dataStore.edit(block)
    }
}
