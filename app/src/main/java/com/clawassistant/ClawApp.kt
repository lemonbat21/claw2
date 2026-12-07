package com.clawassistant

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import com.clawassistant.audio.SoundFx
import com.clawassistant.debug.DebugLogStore
import com.clawassistant.profiles.Profiles
import com.clawassistant.settings.SettingsStore
import com.clawassistant.theme.HudTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.system.exitProcess

/** Keeps the game overlay off our own activities and Android settings they open. */
object AppForegroundState {
    private var startedActivities = 0
    private var lookingAtSystemSettings = false
    private val suspended = MutableStateFlow(false)
    val overlaySuspended = suspended.asStateFlow()

    fun openSystemSettings(activity: Activity, intent: android.content.Intent) {
        lookingAtSystemSettings = true
        publish()
        try {
            activity.startActivity(intent)
        } catch (failure: RuntimeException) {
            lookingAtSystemSettings = false
            publish()
            throw failure
        }
    }

    internal fun onStarted() {
        startedActivities++
        publish()
    }

    internal fun onStopped() {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        publish()
    }

    internal fun onResumed() {
        lookingAtSystemSettings = false
        publish()
    }

    private fun publish() {
        suspended.value = startedActivities > 0 || lookingAtSystemSettings
    }
}

/** Runs once when the app process starts. Makes sure the "Default" profile exists. */
class ClawApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = AppForegroundState.onStarted()
            override fun onActivityResumed(activity: Activity) = AppForegroundState.onResumed()
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = AppForegroundState.onStopped()
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        installCrashLogger()
        SoundFx.init(this)
        DebugLogStore.info(this, "App process started", "Android API ${Build.VERSION.SDK_INT}")
        appScope.launch {
            SettingsStore(this@ClawApp).settings.collect { s ->
                HudTheme.fluorescentGlowEnabled = s.fluorescentGlowEnabled
            }
        }
        appScope.launch {
            try {
                Profiles.get(this@ClawApp).ensureDefaultProfile()
            } catch (e: Exception) {
                DebugLogStore.error(this@ClawApp, "Default profile initialization failed", error = e)
            }
        }
    }

    private fun installCrashLogger() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                DebugLogStore.fatal(
                    this,
                    "Uncaught app crash on thread ${thread.name}",
                    error
                )
            } catch (loggingError: Throwable) {
                Log.e("ClawCrash", "Could not save the crash to the in-app log", loggingError)
            } finally {
                if (previousHandler != null) {
                    previousHandler.uncaughtException(thread, error)
                } else {
                    Process.killProcess(Process.myPid())
                    exitProcess(10)
                }
            }
        }
    }
}
