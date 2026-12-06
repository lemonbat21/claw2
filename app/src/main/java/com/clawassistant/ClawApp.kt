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
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

/** Tracks whether any of this app's own Activities is currently in the foreground. */
object AppForegroundState {
    private val resumedCount = AtomicInteger(0)

    val isActivityResumed: Boolean
        get() = resumedCount.get() > 0

    internal fun onResumed() {
        resumedCount.incrementAndGet()
    }

    internal fun onPaused() {
        resumedCount.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
    }
}

/** Runs once when the app process starts. Makes sure the "Default" profile exists. */
class ClawApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = AppForegroundState.onResumed()
            override fun onActivityPaused(activity: Activity) = AppForegroundState.onPaused()
            override fun onActivityStopped(activity: Activity) = Unit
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
