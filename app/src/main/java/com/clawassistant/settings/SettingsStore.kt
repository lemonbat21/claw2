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

data class HudPlacement(
    val x: Int = -1,
    val y: Int = -1,
    val widthPx: Int = -1,
    val pillX: Int = -1,
    val pillY: Int = -1
)

/** Saved HUD appearance and audio preferences. */
data class HudSettings(
    val opacityPercent: Int = HudTheme.OPACITY_DEFAULT,
    val sizeOption: Int = 1, // 0 small, 1 medium, 2 large
    val portrait: HudPlacement = HudPlacement(),
    val landscape: HudPlacement = HudPlacement(),
    val minimised: Boolean = false,
    val setupMusicEnabled: Boolean = false,
    val sfxEnabled: Boolean = true,
    val fluorescentGlowEnabled: Boolean = false
)

private object Keys {
    val OPACITY = intPreferencesKey("opacity")
    val SIZE = intPreferencesKey("size_option")
    val POS_X = intPreferencesKey("pos_x")
    val POS_Y = intPreferencesKey("pos_y")
    val WIDTH = intPreferencesKey("width_px")
    val LAND_X = intPreferencesKey("land_x")
    val LAND_Y = intPreferencesKey("land_y")
    val LAND_WIDTH = intPreferencesKey("land_width_px")
    val PILL_X = intPreferencesKey("pill_x")
    val PILL_Y = intPreferencesKey("pill_y")
    val LAND_PILL_X = intPreferencesKey("land_pill_x")
    val LAND_PILL_Y = intPreferencesKey("land_pill_y")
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
                portrait = HudPlacement(p[Keys.POS_X] ?: -1, p[Keys.POS_Y] ?: -1, p[Keys.WIDTH] ?: -1,
                    p[Keys.PILL_X] ?: -1, p[Keys.PILL_Y] ?: -1),
                landscape = HudPlacement(p[Keys.LAND_X] ?: -1, p[Keys.LAND_Y] ?: -1, p[Keys.LAND_WIDTH] ?: -1,
                    p[Keys.LAND_PILL_X] ?: -1, p[Keys.LAND_PILL_Y] ?: -1),
                minimised = p[Keys.MINIMISED] ?: false,
                setupMusicEnabled = p[Keys.SETUP_MUSIC] ?: false,
                sfxEnabled = p[Keys.SFX] ?: true,
                fluorescentGlowEnabled = p[Keys.FLUORESCENT_GLOW] ?: false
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
            it.remove(Keys.LAND_WIDTH)
        }
    }

    suspend fun savePlacement(landscape: Boolean, pill: Boolean, x: Int, y: Int, width: Int) {
        appContext.clawDataStore.edit { p ->
            if (pill) {
                p[if (landscape) Keys.LAND_PILL_X else Keys.PILL_X] = x
                p[if (landscape) Keys.LAND_PILL_Y else Keys.PILL_Y] = y
            } else {
                p[if (landscape) Keys.LAND_X else Keys.POS_X] = x
                p[if (landscape) Keys.LAND_Y else Keys.POS_Y] = y
                p[if (landscape) Keys.LAND_WIDTH else Keys.WIDTH] = width
            }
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
            for (key in listOf(Keys.POS_X, Keys.POS_Y, Keys.WIDTH, Keys.LAND_X, Keys.LAND_Y, Keys.LAND_WIDTH,
                Keys.PILL_X, Keys.PILL_Y, Keys.LAND_PILL_X, Keys.LAND_PILL_Y)) it.remove(key)
            it[Keys.MINIMISED] = false
        }
    }
}
