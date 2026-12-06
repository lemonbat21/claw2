package com.clawassistant

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.clawassistant.audio.SoundFx
import com.clawassistant.settings.SettingsStore
import com.clawassistant.theme.HudTheme
import com.clawassistant.ui.UiHelpers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Remastered MS-DOS / Windows Terminal settings screen.
 * Uses custom DOS toggle pills and segmented controls rather than stock Android switches.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var store: SettingsStore
    private lateinit var opacityLabel: TextView
    private lateinit var opacityBar: SeekBar
    private lateinit var sizeControl: UiHelpers.SegmentedControl
    private lateinit var glowToggle: UiHelpers.ToggleControl
    private lateinit var setupMusicToggle: UiHelpers.ToggleControl
    private lateinit var sfxToggle: UiHelpers.ToggleControl
    private var settingsLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore(this)
        buildUi()
        loadCurrentValues()
    }

    override fun onResume() {
        super.onResume()
        SoundFx.onSetupActivityResumed(this)
    }

    override fun onPause() {
        SoundFx.onSetupActivityPaused()
        super.onPause()
    }

    private fun buildUi() {
        val pad = UiHelpers.dp(this, 14)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(HudTheme.BLACK)
        }
        val tint = ColorStateList.valueOf(HudTheme.GREEN)

        root.addView(UiHelpers.terminalWindowBar(this, "C:\\BANANA\\SETTINGS.INI") { finish() })

        val contentCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // HUD & terminal appearance
        contentCol.addView(
            UiHelpers.sectionCard(this, "HUD & TERMINAL LOOK") { body ->
                val opRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                opRow.addView(
                    UiHelpers.label(this, "Overlay Opacity", HudTheme.SP_BODY, bold = true),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
                opacityLabel = UiHelpers.label(this, "${HudTheme.OPACITY_DEFAULT}%", HudTheme.SP_BODY, bold = true)
                opRow.addView(opacityLabel)
                body.addView(opRow)

                opacityBar = SeekBar(this).apply {
                    max = HudTheme.OPACITY_MAX - HudTheme.OPACITY_MIN
                    progressTintList = tint
                    thumbTintList = tint
                    setPadding(0, UiHelpers.dp(this@SettingsActivity, 8), 0, UiHelpers.dp(this@SettingsActivity, 8))
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                            val percent = HudTheme.OPACITY_MIN + progress
                            opacityLabel.text = "$percent%"
                            if (fromUser) lifecycleScope.launch { store.setOpacity(percent) }
                        }
                        override fun onStartTrackingTouch(bar: SeekBar?) {}
                        override fun onStopTrackingTouch(bar: SeekBar?) {}
                    })
                }
                body.addView(opacityBar, UiHelpers.fullWidth(this, 4))

                sizeControl = UiHelpers.segmentedSelector(
                    this,
                    title = "HUD Window Size",
                    options = listOf("SMALL", "MEDIUM", "LARGE"),
                    initialIndex = 1
                ) { idx ->
                    if (settingsLoaded) lifecycleScope.launch { store.setSizeOption(idx) }
                }
                body.addView(sizeControl.view, UiHelpers.fullWidth(this, 8))

                glowToggle = UiHelpers.toggleRow(
                    this,
                    title = "CRT Phosphor Glow",
                    subtitle = "Soft fluorescent green border & reticle halo",
                    initialChecked = true
                ) { checked ->
                    if (settingsLoaded) {
                        HudTheme.fluorescentGlowEnabled = checked
                        lifecycleScope.launch { store.setFluorescentGlowEnabled(checked) }
                    }
                }
                body.addView(glowToggle.view, UiHelpers.fullWidth(this, 10))
            },
            UiHelpers.fullWidth(this, 10)
        )

        // Sound & music (music OFF by default)
        contentCol.addView(
            UiHelpers.sectionCard(this, "SOUND & MUSIC") { body ->
                setupMusicToggle = UiHelpers.toggleRow(
                    this,
                    title = "Background & Boot Music",
                    subtitle = "Muted by default (banana retro tracks)",
                    initialChecked = false
                ) { checked ->
                    if (settingsLoaded) {
                        lifecycleScope.launch { store.setSetupMusicEnabled(checked) }
                    }
                }
                body.addView(setupMusicToggle.view)

                sfxToggle = UiHelpers.toggleRow(
                    this,
                    title = "Terminal Key & Click SFX",
                    subtitle = "Retro mechanical beep on taps & saves",
                    initialChecked = true
                ) { checked ->
                    if (settingsLoaded) {
                        lifecycleScope.launch { store.setSfxEnabled(checked) }
                        if (checked) SoundFx.play(SoundFx.Effect.TOGGLE)
                    }
                }
                body.addView(sfxToggle.view, UiHelpers.fullWidth(this, 8))
            },
            UiHelpers.fullWidth(this, 10)
        )

        // Diagnostics & reset
        contentCol.addView(
            UiHelpers.sectionCard(this, "OVERLAY & LOGS") { body ->
                body.addView(UiHelpers.actionButton(this, "RESET HUD POSITION & SIZE") {
                    lifecycleScope.launch {
                        store.resetPosition()
                        Toast.makeText(this@SettingsActivity, "HUD placement reset.", Toast.LENGTH_SHORT).show()
                    }
                })
                body.addView(UiHelpers.smallButton(this, "OPEN DEBUG EVENT LOG", 12f) {
                    startActivity(Intent(this, DebugLogsActivity::class.java))
                }, UiHelpers.fullWidth(this, 8))
            },
            UiHelpers.fullWidth(this, 10)
        )

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(contentCol)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { bottomMargin = UiHelpers.dp(this@SettingsActivity, 8) })

        root.addView(UiHelpers.actionButton(this, "< RETURN TO CONSOLE", SoundFx.Effect.BACK) { finish() })
        setContentView(root)
    }

    private fun loadCurrentValues() {
        lifecycleScope.launch {
            val s = store.settings.first()
            opacityBar.progress = s.opacityPercent.coerceIn(HudTheme.OPACITY_MIN, HudTheme.OPACITY_MAX) -
                HudTheme.OPACITY_MIN
            opacityLabel.text = "${s.opacityPercent}%"
            sizeControl.setSelectedIndex(s.sizeOption.coerceIn(0, 2))
            glowToggle.setChecked(s.fluorescentGlowEnabled)
            setupMusicToggle.setChecked(s.setupMusicEnabled)
            sfxToggle.setChecked(s.sfxEnabled)
            settingsLoaded = true
        }
    }
}
