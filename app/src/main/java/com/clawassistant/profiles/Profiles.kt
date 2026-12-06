package com.clawassistant.profiles

import android.content.Context
import com.clawassistant.settings.SettingsStore

/** One shared ProfileRepository for the whole app. Use Profiles.get(context). */
object Profiles {
    @Volatile
    private var instance: ProfileRepository? = null

    fun get(context: Context): ProfileRepository =
        instance ?: synchronized(this) {
            instance ?: RoomProfileRepository(
                ClawDatabase.get(context),
                SettingsStore(context)
            ).also { instance = it }
        }
}
