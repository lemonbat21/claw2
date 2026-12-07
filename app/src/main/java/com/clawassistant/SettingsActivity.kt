package com.clawassistant

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.clawassistant.audio.SoundFx
import com.clawassistant.settings.PrivateDnsSettings
import com.clawassistant.settings.PrivateDnsSettings.Mode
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
    private lateinit var dnsStatus: TextView
    private lateinit var dnsHelp: TextView
    private lateinit var dnsEditor: LinearLayout
    private lateinit var dnsMode: UiHelpers.SegmentedControl
    private lateinit var dnsHostname: EditText
    private var chosenDnsMode = Mode.AUTOMATIC

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore(this)
        buildUi()
        loadCurrentValues()
    }

    override fun onResume() {
        super.onResume()
        SoundFx.onSetupActivityResumed(this)
        if (PrivateDnsSettings.supported) refreshDns()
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

        root.addView(UiHelpers.terminalWindowBar(this, "Settings") { finish() })

        val contentCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        if (PrivateDnsSettings.supported) {
            contentCol.addView(buildPrivateDnsCard(), UiHelpers.fullWidth(this, 10))
        }

        // HUD & terminal appearance
        contentCol.addView(
            UiHelpers.sectionCard(this, "Overlay appearance") { body ->
                val opRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                opRow.addView(
                    UiHelpers.label(this, "Overlay opacity", HudTheme.SP_BODY, bold = true),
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
                    title = "Panel size",
                    options = listOf("SMALL", "MEDIUM", "LARGE"),
                    initialIndex = 1
                ) { idx ->
                    if (settingsLoaded) lifecycleScope.launch { store.setSizeOption(idx) }
                }
                body.addView(sizeControl.view, UiHelpers.fullWidth(this, 8))

                glowToggle = UiHelpers.toggleRow(
                    this,
                    title = "Highlight outlines",
                    subtitle = "Adds a soft highlight to overlay controls",
                    initialChecked = false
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
            UiHelpers.sectionCard(this, "Sound") { body ->
                setupMusicToggle = UiHelpers.toggleRow(
                    this,
                    title = "Background music",
                    subtitle = "Play music while the app is open",
                    initialChecked = false
                ) { checked ->
                    if (settingsLoaded) {
                        lifecycleScope.launch { store.setSetupMusicEnabled(checked) }
                    }
                }
                body.addView(setupMusicToggle.view)

                sfxToggle = UiHelpers.toggleRow(
                    this,
                    title = "Button sounds",
                    subtitle = "Play a sound on taps and saves",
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
            UiHelpers.sectionCard(this, "Maintenance") { body ->
                body.addView(UiHelpers.actionButton(this, "Reset panel position and size") {
                    lifecycleScope.launch {
                        store.resetPosition()
                        Toast.makeText(this@SettingsActivity, "HUD placement reset.", Toast.LENGTH_SHORT).show()
                    }
                })
                body.addView(UiHelpers.smallButton(this, "Open event log", 12f) {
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

        root.addView(UiHelpers.actionButton(this, "Done", SoundFx.Effect.BACK) { finish() })
        setContentView(root)
    }

    private fun buildPrivateDnsCard() = UiHelpers.sectionCard(this, "Private DNS") { body ->
        dnsStatus = UiHelpers.label(this, "", HudTheme.SP_BODY, bold = true)
        body.addView(dnsStatus)
        dnsEditor = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dnsMode = UiHelpers.segmentedSelector(this, "DNS mode", Mode.entries.map { it.label }) { index ->
            chosenDnsMode = Mode.entries[index]
            dnsHostname.visibility = if (chosenDnsMode == Mode.CUSTOM) View.VISIBLE else View.GONE
        }
        dnsEditor.addView(dnsMode.view, UiHelpers.fullWidth(this, 8))
        dnsHostname = UiHelpers.editField(this, "DNS provider hostname", numeric = false).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        dnsEditor.addView(dnsHostname, UiHelpers.fullWidth(this, 8))
        dnsEditor.addView(UiHelpers.actionButton(this, "Apply Private DNS") { applyDns() },
            UiHelpers.fullWidth(this, 8))
        body.addView(dnsEditor)
        dnsHelp = UiHelpers.label(this, "", HudTheme.SP_CAPTION, color = HudTheme.GREEN_SOFT)
        body.addView(dnsHelp, UiHelpers.fullWidth(this, 8))
        body.addView(UiHelpers.smallButton(this, "Open Android network settings", 12f) { openDnsSettings() },
            UiHelpers.fullWidth(this, 8))
    }

    private fun refreshDns() {
        val state = PrivateDnsSettings.read(this)
        val current = state?.mode?.label ?: "Unavailable"
        dnsStatus.text = if (state?.mode == Mode.CUSTOM && !state.hostname.isNullOrBlank()) {
            "Current · $current · ${state.hostname}"
        } else "Current · $current"

        val writable = PrivateDnsSettings.canChange(this)
        dnsEditor.visibility = if (writable) View.VISIBLE else View.GONE
        dnsHelp.text = when {
            PrivateDnsSettings.restricted(this) -> "Private DNS is managed by your device administrator."
            writable -> "Applies to Android's Private DNS for the whole device."
            else -> "Choose Private DNS in Android settings. Direct switching in this app requires an ADB grant."
        }
        chosenDnsMode = state?.mode ?: Mode.AUTOMATIC
        dnsMode.setSelectedIndex(chosenDnsMode.ordinal)
        dnsHostname.setText(state?.hostname.orEmpty())
        dnsHostname.visibility = if (chosenDnsMode == Mode.CUSTOM) View.VISIBLE else View.GONE
        dnsHostname.error = null
    }

    private fun applyDns() {
        val input = dnsHostname.text.toString()
        if (chosenDnsMode == Mode.CUSTOM && PrivateDnsSettings.providerHostname(input) == null) {
            dnsHostname.error = "Enter a provider hostname, for example dns.example.com"
            return
        }
        val saved = PrivateDnsSettings.apply(this, chosenDnsMode, input)
        if (saved) refreshDns()
        if (!PrivateDnsSettings.canChange(this)) refreshDns()
        Toast.makeText(this,
            if (saved) "Private DNS saved" else "Android couldn't save Private DNS. Open network settings to check.",
            Toast.LENGTH_SHORT).show()
    }

    private fun openDnsSettings() {
        for (action in listOf(Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS)) {
            try {
                AppForegroundState.openSystemSettings(this, Intent(action))
                return
            } catch (_: ActivityNotFoundException) {
                // Some manufacturers only expose the general Settings activity.
            } catch (_: SecurityException) {
                // Try the general Settings activity if the network page is restricted.
            }
        }
        Toast.makeText(this, "Open Android Settings and search for Private DNS.", Toast.LENGTH_LONG).show()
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
