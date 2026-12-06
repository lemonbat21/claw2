package com.clawassistant

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.clawassistant.settings.SettingsStore
import com.clawassistant.theme.HudTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Boot greeting: 4-second low-FPS fade-in from black to "lucky banana boy" over a
 * low-FPS stepped solid rainbow RGB backlight (plus 04 Map music only if enabled in Settings),
 * then launches MainActivity with an MS-DOS boot caption.
 */
class SplashActivity : AppCompatActivity() {

    companion object {
        private const val TOTAL_DURATION_MS = 4_000L
        private const val FADE_IN_MS = 950L
        private const val FADE_OUT_START_MS = 3_300L
        private const val TICK_INTERVAL_MS = 125L

        private val RAINBOW_COLORS = intArrayOf(
            Color.rgb(255, 24, 24),
            Color.rgb(255, 145, 0),
            Color.rgb(255, 235, 0),
            Color.rgb(57, 255, 20),
            Color.rgb(0, 240, 208),
            Color.rgb(40, 110, 255),
            Color.rgb(210, 40, 255)
        )
    }

    private lateinit var root: FrameLayout
    private lateinit var rgbBacklight: View
    private lateinit var splashImage: ImageView
    private lateinit var bootText: TextView
    private var mediaPlayer: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var startUptimeMs = 0L
    private var frameIndex = 0
    private var finished = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (finished) return
            val elapsed = SystemClock.uptimeMillis() - startUptimeMs
            if (elapsed >= TOTAL_DURATION_MS) {
                launchMainMenu()
                return
            }

            val brightness = when {
                elapsed < FADE_IN_MS -> {
                    val step = ((elapsed.toFloat() / FADE_IN_MS) * 7f).toInt().coerceIn(0, 7)
                    step / 7f
                }
                elapsed >= FADE_OUT_START_MS -> {
                    val rem = ((TOTAL_DURATION_MS - elapsed).toFloat() / (TOTAL_DURATION_MS - FADE_OUT_START_MS))
                        .coerceIn(0f, 1f)
                    val step = (rem * 6f).toInt().coerceIn(0, 6)
                    step / 6f
                }
                else -> 1f
            }

            val baseColor = RAINBOW_COLORS[frameIndex % RAINBOW_COLORS.size]
            val dimmed = Color.rgb(
                (Color.red(baseColor) * brightness * 0.68f).roundToInt().coerceIn(0, 255),
                (Color.green(baseColor) * brightness * 0.68f).roundToInt().coerceIn(0, 255),
                (Color.blue(baseColor) * brightness * 0.68f).roundToInt().coerceIn(0, 255)
            )
            rgbBacklight.setBackgroundColor(dimmed)
            if (rgbBacklight.visibility != View.VISIBLE) rgbBacklight.visibility = View.VISIBLE
            splashImage.alpha = brightness
            bootText.alpha = brightness
            val dots = ".".repeat((frameIndex % 3) + 1).padEnd(3, ' ')
            bootText.text = "C:\\BANANA\\V2> BOOTING TERMINAL$dots  [TAP TO SKIP]"

            if (elapsed >= FADE_OUT_START_MS) {
                val vol = 0.55f * brightness
                try {
                    mediaPlayer?.setVolume(vol, vol)
                } catch (_: IllegalStateException) {
                }
            }

            frameIndex++
            handler.postDelayed(this, TICK_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        rgbBacklight = View(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.INVISIBLE
        }
        splashImage = ImageView(this).apply {
            setImageResource(R.drawable.lucky_banana_boy)
            contentDescription = "Lucky Banana Boy splash art"
            scaleType = ImageView.ScaleType.FIT_CENTER
            alpha = 0f
        }
        bootText = TextView(this).apply {
            setTextColor(HudTheme.GREEN)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.CENTER
            alpha = 0f
        }

        val frame = FrameLayout(this).apply {
            addView(rgbBacklight, FrameLayout.LayoutParams(0, 0))
            addView(splashImage, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
            addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                positionBacklightBehindText(right - left, bottom - top)
            }
        }
        val pad = (resources.displayMetrics.density * 20).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(frame, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ))
            addView(bootText, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (resources.displayMetrics.density * 10).toInt() })
        }
        root.addView(column, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        root.setOnClickListener { launchMainMenu() }
        setContentView(root)

        // Respect music toggle (OFF by default) before playing splash music
        lifecycleScope.launch {
            val s = SettingsStore(this@SplashActivity).settings.first()
            if (s.setupMusicEnabled && !finished) {
                startSplashMusic()
            }
        }
        startUptimeMs = SystemClock.uptimeMillis()
        handler.post(tickRunnable)
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        stopSplashMusic()
        super.onDestroy()
    }

    private fun startSplashMusic() {
        try {
            val mp = MediaPlayer.create(this, R.raw.music_04_map) ?: return
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setVolume(0.45f, 0.45f)
            mp.setOnErrorListener { _, _, _ ->
                stopSplashMusic()
                true
            }
            mp.start()
            mediaPlayer = mp
        } catch (_: RuntimeException) {
            stopSplashMusic()
        }
    }

    private fun stopSplashMusic() {
        val mp = mediaPlayer ?: return
        mediaPlayer = null
        try {
            if (mp.isPlaying) mp.stop()
            mp.release()
        } catch (_: IllegalStateException) {
        }
    }

    private fun positionBacklightBehindText(frameW: Int, frameH: Int) {
        val drawable = splashImage.drawable ?: return
        if (frameW <= 0 || frameH <= 0 || drawable.intrinsicWidth <= 0 || drawable.intrinsicHeight <= 0) return
        val scale = minOf(
            frameW.toFloat() / drawable.intrinsicWidth,
            frameH.toFloat() / drawable.intrinsicHeight
        )
        val drawW = (drawable.intrinsicWidth * scale).roundToInt()
        val drawH = (drawable.intrinsicHeight * scale).roundToInt()
        val drawLeft = (frameW - drawW) / 2
        val drawTop = (frameH - drawH) / 2

        // Cover only the lower banner cutout region ("lucky" and "ALWAYS win") inside the rendered art
        val bandLeft = drawLeft + (drawW * 0.14f).roundToInt()
        val bandRight = drawLeft + (drawW * 0.86f).roundToInt()
        val bandTop = drawTop + (drawH * 0.63f).roundToInt()
        val bandBottom = drawTop + (drawH * 0.96f).roundToInt()

        val lp = (rgbBacklight.layoutParams as FrameLayout.LayoutParams).apply {
            width = (bandRight - bandLeft).coerceAtLeast(1)
            height = (bandBottom - bandTop).coerceAtLeast(1)
            leftMargin = bandLeft
            topMargin = bandTop
            gravity = Gravity.TOP or Gravity.START
        }
        rgbBacklight.layoutParams = lp
    }

    private fun launchMainMenu() {
        if (finished) return
        finished = true
        handler.removeCallbacks(tickRunnable)
        stopSplashMusic()
        startActivity(Intent(this, MainActivity::class.java))
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        finish()
    }
}
