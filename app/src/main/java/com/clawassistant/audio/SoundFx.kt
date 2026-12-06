package com.clawassistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.clawassistant.R
import com.clawassistant.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Retro terminal sound-effects player and low-volume setup music controller. */
object SoundFx {
    enum class Effect {
        CLICK,
        NEXT,
        CONFIRM,
        BACK,
        TOGGLE,
        JUMP,
        FANFARE,
        POWER_ON,
        TYPE_TICK,
        SPARKLE
    }

    @Volatile
    var sfxEnabled: Boolean = true
    @Volatile
    var setupMusicEnabled: Boolean = false

    private var pool: SoundPool? = null
    private val soundIds = HashMap<Effect, Int>()
    private val loaded = HashSet<Int>()
    private var lastTickUptimeMs = 0L

    private val handler = Handler(Looper.getMainLooper())
    private var setupResumedCount = 0
    private var setupPlayer: MediaPlayer? = null
    private var appContextRef: Context? = null
    private val pauseMusicRunnable = Runnable { stopSetupMusicInternal() }
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var settingsObserving = false

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        ensurePool(appCtx)
        if (!settingsObserving) {
            settingsObserving = true
            val store = SettingsStore(appCtx)
            settingsScope.launch {
                store.settings.collect { s ->
                    sfxEnabled = s.sfxEnabled
                    val wasEnabled = setupMusicEnabled
                    setupMusicEnabled = s.setupMusicEnabled
                    if (wasEnabled && !setupMusicEnabled) {
                        stopSetupMusicInternal()
                    } else if (!wasEnabled && setupMusicEnabled && setupResumedCount > 0) {
                        startSetupMusicInternal(appCtx)
                    }
                }
            }
        }
    }

    private fun ensurePool(appCtx: Context) {
        if (pool != null) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val sp = SoundPool.Builder()
            .setMaxStreams(6)
            .setAudioAttributes(attrs)
            .build()
        sp.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) synchronized(loaded) { loaded += sampleId }
        }
        soundIds[Effect.CLICK] = sp.load(appCtx, R.raw.sfx_click, 1)
        soundIds[Effect.NEXT] = sp.load(appCtx, R.raw.sfx_next, 1)
        soundIds[Effect.CONFIRM] = sp.load(appCtx, R.raw.sfx_confirm, 1)
        soundIds[Effect.BACK] = sp.load(appCtx, R.raw.sfx_back, 1)
        soundIds[Effect.TOGGLE] = sp.load(appCtx, R.raw.sfx_toggle, 1)
        soundIds[Effect.JUMP] = sp.load(appCtx, R.raw.sfx_jump, 1)
        soundIds[Effect.FANFARE] = sp.load(appCtx, R.raw.sfx_fanfare, 1)
        soundIds[Effect.POWER_ON] = sp.load(appCtx, R.raw.sfx_power_on, 1)
        soundIds[Effect.TYPE_TICK] = sp.load(appCtx, R.raw.sfx_type_tick, 1)
        soundIds[Effect.SPARKLE] = sp.load(appCtx, R.raw.sfx_sparkle, 1)
        pool = sp
    }

    fun play(effect: Effect, volume: Float? = null) {
        if (!sfxEnabled) return
        val sp = pool ?: run {
            appContextRef?.let(::ensurePool)
            pool
        } ?: return
        val id = soundIds[effect] ?: return
        val ready = synchronized(loaded) { loaded.contains(id) }
        if (!ready) return
        if (effect == Effect.TYPE_TICK) {
            val now = SystemClock.uptimeMillis()
            if (now - lastTickUptimeMs < 60L) return
            lastTickUptimeMs = now
        }
        val vol = volume ?: when (effect) {
            Effect.TYPE_TICK -> 0.16f
            Effect.POWER_ON -> 0.45f
            Effect.FANFARE, Effect.SPARKLE -> 0.55f
            else -> 0.45f
        }
        sp.play(id, vol, vol, 1, 0, 1f)
    }

    fun onSetupActivityResumed(context: Context) {
        val appCtx = context.applicationContext
        init(appCtx)
        setupResumedCount += 1
        handler.removeCallbacks(pauseMusicRunnable)
        if (setupMusicEnabled) {
            startSetupMusicInternal(appCtx)
        }
    }

    fun onSetupActivityPaused() {
        setupResumedCount = (setupResumedCount - 1).coerceAtLeast(0)
        if (setupResumedCount == 0) {
            // Brief grace period so transitions between setup Activities stay seamless.
            handler.removeCallbacks(pauseMusicRunnable)
            handler.postDelayed(pauseMusicRunnable, 350L)
        }
    }

    private fun startSetupMusicInternal(appCtx: Context) {
        val existing = setupPlayer
        if (existing != null) {
            try {
                if (!existing.isPlaying) existing.start()
            } catch (_: IllegalStateException) {
            }
            return
        }
        try {
            val mp = MediaPlayer.create(appCtx, R.raw.music_setup_slow) ?: return
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.isLooping = true
            mp.setVolume(0.20f, 0.20f)
            mp.setOnErrorListener { failed, _, _ ->
                if (setupPlayer === failed) stopSetupMusicInternal()
                true
            }
            mp.start()
            setupPlayer = mp
        } catch (_: RuntimeException) {
            stopSetupMusicInternal()
        }
    }

    private fun stopSetupMusicInternal() {
        val mp = setupPlayer ?: return
        setupPlayer = null
        try {
            if (mp.isPlaying) mp.stop()
            mp.release()
        } catch (_: IllegalStateException) {
        }
    }
}
