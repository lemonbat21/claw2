package com.clawassistant.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.clawassistant.theme.HudTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.clawDataStore: DataStore<Preferences> by preferencesDataStore(name = "claw_settings")

/** Saved HUD appearance and audio preferences. */
data class HudSettings(
    val opacityPercent: Int = HudTheme.OPACITY_DEFAULT,
    val sizeOption: Int = 1, // 0 small, 1 medium, 2 large
    val posX: Int = -1,
    val posY: Int = -1,
    val widthPx: Int = -1,
    val heightPx: Int = -1,
    val minimised: Boolean = false,
    val setupMusicEnabled: Boolean = false,
    val sfxEnabled: Boolean = true,
    val fluorescentGlowEnabled: Boolean = true
)

private object Keys {
    val OPACITY = intPreferencesKey("opacity")
    val SIZE = intPreferencesKey("size_option")
    val POS_X = intPreferencesKey("pos_x")
    val POS_Y = intPreferencesKey("pos_y")
    val WIDTH = intPreferencesKey("width_px")
    val HEIGHT = intPreferencesKey("height_px")
    val MINIMISED = booleanPreferencesKey("minimised")
    val SETUP_MUSIC = booleanPreferencesKey("setup_music_v2_enabled")
    val SFX = booleanPreferencesKey("sfx_enabled")
    val FLUORESCENT_GLOW = booleanPreferencesKey("fluorescent_glow_enabled")
    val ACTIVE_PROFILE = longPreferencesKey("active_profile_id")
}

/** Thin wrapper around DataStore for HUD placement, style, and active profile id. */
class SettingsStore(context: Context) {
    private val appContext = context.applicationContext

    val settings: Flow<HudSettings> = appContext.clawDataStore.data
        .map { p ->
            HudSettings(
                opacityPercent = p[Keys.OPACITY] ?: HudTheme.OPACITY_DEFAULT,
                sizeOption = (p[Keys.SIZE] ?: 1).coerceIn(0, 2),
                posX = p[Keys.POS_X] ?: -1,
                posY = p[Keys.POS_Y] ?: -1,
                widthPx = p[Keys.WIDTH] ?: -1,
                heightPx = p[Keys.HEIGHT] ?: -1,
                minimised = p[Keys.MINIMISED] ?: false,
                setupMusicEnabled = p[Keys.SETUP_MUSIC] ?: false,
                sfxEnabled = p[Keys.SFX] ?: true,
                fluorescentGlowEnabled = p[Keys.FLUORESCENT_GLOW] ?: true
            )
        }
        .distinctUntilChanged()

    val activeProfileId: Flow<Long> = appContext.clawDataStore.data
        .map { p -> p[Keys.ACTIVE_PROFILE] ?: -1L }
        .distinctUntilChanged()

    suspend fun setActiveProfileId(id: Long) {
        appContext.clawDataStore.edit { it[Keys.ACTIVE_PROFILE] = id }
    }

    suspend fun setOpacity(percent: Int) {
        appContext.clawDataStore.edit { it[Keys.OPACITY] = percent }
    }

    /** Changing size preset resets any manual resize dimensions. */
    suspend fun setSizeOption(option: Int) {
        appContext.clawDataStore.edit {
            it[Keys.SIZE] = option.coerceIn(0, 2)
            it.remove(Keys.WIDTH)
            it.remove(Keys.HEIGHT)
        }
    }

    suspend fun savePlacement(x: Int, y: Int, w: Int, h: Int) {
        appContext.clawDataStore.edit {
            it[Keys.POS_X] = x
            it[Keys.POS_Y] = y
            it[Keys.WIDTH] = w
            it[Keys.HEIGHT] = h
        }
    }

    suspend fun setMinimised(minimised: Boolean) {
        appContext.clawDataStore.edit { it[Keys.MINIMISED] = minimised }
    }

    suspend fun setSetupMusicEnabled(enabled: Boolean) {
        appContext.clawDataStore.edit { it[Keys.SETUP_MUSIC] = enabled }
    }

    suspend fun setSfxEnabled(enabled: Boolean) {
        appContext.clawDataStore.edit { it[Keys.SFX] = enabled }
    }

    suspend fun setFluorescentGlowEnabled(enabled: Boolean) {
        appContext.clawDataStore.edit { it[Keys.FLUORESCENT_GLOW] = enabled }
    }

    suspend fun resetPosition() {
        appContext.clawDataStore.edit {
            it.remove(Keys.POS_X)
            it.remove(Keys.POS_Y)
            it.remove(Keys.WIDTH)
            it.remove(Keys.HEIGHT)
            it[Keys.MINIMISED] = false
        }
    }
}
