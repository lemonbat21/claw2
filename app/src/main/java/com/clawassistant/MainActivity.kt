package com.clawassistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.clawassistant.audio.SoundFx
import com.clawassistant.calibration.CalibrationSchedule
import com.clawassistant.debug.DebugLogStore
import com.clawassistant.overlay.OverlayService
import com.clawassistant.press.ClawAccessibilityService
import com.clawassistant.press.PressEngine
import com.clawassistant.press.PressRecord
import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.MachineProfile
import com.clawassistant.profiles.ProfileRules
import com.clawassistant.profiles.Profiles
import com.clawassistant.targeting.TargetMath
import com.clawassistant.theme.HudTheme
import com.clawassistant.ui.UiHelpers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Remastered intuitive 2-tab Console Home ([1] HOME, [2] MODEL & TEST) with
 * clear single-control progress checklist, collapsed permissions
 * when ready, and generous touch targets.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val STATE_TAB = "active_tab"
    }

    private lateinit var profileChip: TextView
    private lateinit var readinessStrip: TextView
    private lateinit var scoreBadge: TextView

    private val tabButtons = mutableListOf<TextView>()
    private lateinit var tabHome: LinearLayout
    private lateinit var tabModel: LinearLayout

    private lateinit var setupTitle: TextView
    private lateinit var checklistText: TextView
    private lateinit var overlayBtn: TextView
    private lateinit var stopOverlayBtn: TextView
    private lateinit var notificationBtn: TextView

    // Tab 2: Buttons, Press Test & Model
    private lateinit var anchorsTitle: TextView
    private lateinit var anchorsList: LinearLayout
    private lateinit var editAnchorsBtn: TextView
    private lateinit var clearAnchorsBtn: TextView
    private lateinit var pressStatus: TextView
    private lateinit var runPressTestBtn: TextView
    private lateinit var pressHistoryList: LinearLayout
    private lateinit var calStatus: TextView
    private lateinit var calModelSummary: TextView
    private lateinit var openCalOverlayBtn: TextView
    private lateinit var clearCalBtn: TextView

    private var activeTab = 0
    private var activeProfile: MachineProfile? = null
    private var profileTaps: List<CalibrationTapRow> = emptyList()
    private var tapsJob: Job? = null
    private var accessibilityConnected = false
    private var pressHistory: List<PressRecord> = emptyList()
    private val handler = Handler(Looper.getMainLooper())

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted && Build.VERSION.SDK_INT >= 33 &&
                !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                openNotificationSettings()
            }
            refresh()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            activeTab = savedInstanceState.getInt(STATE_TAB, 0).coerceIn(0, 1)
        }
        DebugLogStore.info(this, "V2 home opened")
        buildUi()

        lifecycleScope.launch {
            val repo = Profiles.get(this@MainActivity)
            repo.ensureDefaultProfile()
            repo.observeActiveProfile().collect { profile ->
                val changed = profile?.id != activeProfile?.id
                activeProfile = profile
                if (changed) {
                    tapsJob?.cancel()
                    profileTaps = emptyList()
                }
                if (changed && profile != null) {
                    tapsJob = lifecycleScope.launch {
                        repo.observeTaps(profile.id).collect { rows ->
                            profileTaps = rows
                            refresh()
                        }
                    }
                }
                refresh()
            }
        }
        lifecycleScope.launch {
            ClawAccessibilityService.connected.collect { connected ->
                accessibilityConnected = connected
                refresh()
            }
        }
        lifecycleScope.launch {
            PressEngine.history.collect { list ->
                pressHistory = list
                refresh()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_TAB, activeTab)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        SoundFx.onSetupActivityResumed(this)
        if (::overlayBtn.isInitialized) {
            overlayBtn.background = UiHelpers.tactileButtonBackground(this, primary = true)
        }
        refresh()
    }

    override fun onPause() {
        SoundFx.onSetupActivityPaused()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun overlayGranted(): Boolean = Settings.canDrawOverlays(this)

    private fun notificationsGranted(): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    private fun requestOverlayPermission() {
        AppForegroundState.openSystemSettings(this,
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && !notificationsGranted()) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings()
        }
    }

    private fun openNotificationSettings() {
        AppForegroundState.openSystemSettings(this,
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    private fun openAccessibilitySettings() {
        AppForegroundState.openSystemSettings(this, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun buildUi() {
        val pad = UiHelpers.dp(this, 20)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(HudTheme.BLACK)
            setPadding(pad, pad, pad, pad)
        }

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        header.addView(UiHelpers.label(this, "Claw Assistant", 27f, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(UiHelpers.smallButton(this, "Settings", 13f) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        root.addView(header)

        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabButtons.clear()
        listOf("Play", "Advanced").forEachIndexed { idx, label ->
            val button = UiHelpers.smallButton(this, label, 14f, SoundFx.Effect.TOGGLE) { switchTab(idx) }
            tabButtons += button
            tabBar.addView(button, rowWeightParams(start = idx > 0, end = idx == 0))
        }
        root.addView(tabBar, UiHelpers.fullWidth(this, 18))

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tabHome = buildHomeTab()
        tabModel = buildModelTab()
        body.addView(tabHome)
        body.addView(tabModel)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(body)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = UiHelpers.dp(this@MainActivity, 14) })
        setContentView(root)
        switchTab(activeTab, animate = false)
    }

    private fun buildHomeTab(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val next = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            background = UiHelpers.cardBackground(this@MainActivity)
            val padding = UiHelpers.dp(this@MainActivity, 18)
            setPadding(padding, padding, padding, padding)
        }
        setupTitle = UiHelpers.label(this@MainActivity, "", 22f, bold = true)
        checklistText = UiHelpers.label(this@MainActivity, "", 15f, color = HudTheme.GREEN_SOFT)
        next.addView(setupTitle)
        next.addView(checklistText, UiHelpers.fullWidth(this@MainActivity, 8))
        overlayBtn = UiHelpers.actionButton(this@MainActivity, "") { performSetupStep() }
        next.addView(overlayBtn, UiHelpers.fullWidth(this@MainActivity, 16))
        addView(next)

        addView(UiHelpers.sectionCard(this@MainActivity, "Machine profile") { body ->
            profileChip = UiHelpers.label(this@MainActivity, "", 17f, bold = true)
            readinessStrip = UiHelpers.label(this@MainActivity, "", 13f, color = HudTheme.GREEN_SOFT)
            scoreBadge = UiHelpers.label(this@MainActivity, "", 13f)
            body.addView(profileChip)
            body.addView(readinessStrip, UiHelpers.fullWidth(this@MainActivity, 4))
            body.addView(scoreBadge, UiHelpers.fullWidth(this@MainActivity, 4))
            body.addView(UiHelpers.smallButton(this@MainActivity, "Manage profiles", 13f) {
                startActivity(Intent(this@MainActivity, TemplatesActivity::class.java))
            }, UiHelpers.fullWidth(this@MainActivity, 10))
        }, UiHelpers.fullWidth(this@MainActivity, 12))

        stopOverlayBtn = UiHelpers.smallButton(this@MainActivity, "Stop overlay", 13f) {
            OverlayService.stop(this@MainActivity)
            handler.postDelayed(::refresh, 250)
        }
        addView(stopOverlayBtn, UiHelpers.fullWidth(this@MainActivity, 12))
    }

    private fun performSetupStep() {
        when {
            !overlayGranted() -> requestOverlayPermission()
            !accessibilityConnected && !PressEngine.isServiceReady() -> openAccessibilitySettings()
            activeProfile == null -> Unit
            activeProfile?.requiredAnchorsPlaced() != true -> launchEditAnchorsOnOverlay()
            activeProfile?.isModelFitted() != true -> launchCalibrationOnOverlay()
            else -> launchPlayOnOverlay()
        }
    }

    private fun buildModelTab(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL

        val anchorsCard = UiHelpers.sectionCard(
            this@MainActivity,
            "Control placement"
        ) { body ->
            anchorsTitle = UiHelpers.label(this@MainActivity, "", HudTheme.SP_CAPTION, bold = true)
            body.addView(anchorsTitle)
            anchorsList = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            body.addView(anchorsList, UiHelpers.fullWidth(this@MainActivity, 6))

            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            editAnchorsBtn = UiHelpers.smallButton(this@MainActivity, "Place controls", 12f, SoundFx.Effect.JUMP) {
                launchEditAnchorsOnOverlay()
            }
            clearAnchorsBtn = UiHelpers.smallButton(this@MainActivity, "Clear controls", 12f, SoundFx.Effect.BACK) {
                confirmClearAnchors()
            }
            row.addView(editAnchorsBtn, rowWeightParams(end = true))
            row.addView(clearAnchorsBtn, rowWeightParams(start = true))
            body.addView(row, UiHelpers.fullWidth(this@MainActivity, 10))
        }
        addView(anchorsCard)

        val pressCard = UiHelpers.sectionCard(
            this@MainActivity,
            "Gesture timing",
            "Checks Accessibility hold timing (±40ms target)."
        ) { body ->
            pressStatus = UiHelpers.label(this@MainActivity, "", HudTheme.SP_CAPTION, bold = true)
            body.addView(pressStatus)

            runPressTestBtn = UiHelpers.actionButton(this@MainActivity, "Open test controls in game") {
                OverlayService.openToolsPanel(this@MainActivity)
                moveTaskToBack(true)
            }
            body.addView(runPressTestBtn, UiHelpers.fullWidth(this@MainActivity, 8))

            pressHistoryList = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            body.addView(pressHistoryList, UiHelpers.fullWidth(this@MainActivity, 8))
        }
        addView(pressCard, UiHelpers.fullWidth(this@MainActivity, 10))

        val modelCard = UiHelpers.sectionCard(
            this@MainActivity,
            "Calibration data",
            "Review measured movement and travel limits."
        ) { body ->
            calStatus = UiHelpers.label(this@MainActivity, "", HudTheme.SP_CAPTION, bold = true)
            body.addView(calStatus)
            calModelSummary = UiHelpers.label(this@MainActivity, "", HudTheme.SP_BODY, color = HudTheme.GREEN_SOFT)
            body.addView(calModelSummary, UiHelpers.fullWidth(this@MainActivity, 8))

            openCalOverlayBtn = UiHelpers.actionButton(this@MainActivity, "Open calibration", SoundFx.Effect.JUMP) {
                launchCalibrationOnOverlay()
            }
            body.addView(openCalOverlayBtn, UiHelpers.fullWidth(this@MainActivity, 10))

            clearCalBtn = UiHelpers.smallButton(this@MainActivity, "Reset calibration", 12f, SoundFx.Effect.BACK) {
                confirmClearCalibration()
            }
            body.addView(clearCalBtn, UiHelpers.fullWidth(this@MainActivity, 8))
        }
        addView(modelCard, UiHelpers.fullWidth(this@MainActivity, 10))
        addView(UiHelpers.sectionCard(this@MainActivity, "Utilities") { body ->
            body.addView(UiHelpers.smallButton(this@MainActivity, "Edit current profile", 13f) {
                activeProfile?.id?.let { id ->
                    startActivity(Intent(this@MainActivity, ProfileEditActivity::class.java)
                        .putExtra(ProfileEditActivity.EXTRA_PROFILE_ID, id))
                }
            }, UiHelpers.fullWidth(this@MainActivity, 0))
            body.addView(UiHelpers.smallButton(this@MainActivity, "Open event log", 13f) {
                startActivity(Intent(this@MainActivity, DebugLogsActivity::class.java))
            }, UiHelpers.fullWidth(this@MainActivity, 8))
            notificationBtn = UiHelpers.smallButton(this@MainActivity, "Enable overlay notification", 13f) {
                requestNotificationPermission()
            }
            body.addView(notificationBtn, UiHelpers.fullWidth(this@MainActivity, 8))
        }, UiHelpers.fullWidth(this@MainActivity, 12))
    }

    private fun switchTab(index: Int, animate: Boolean = true) {
        activeTab = index.coerceIn(0, 1)
        tabButtons.forEachIndexed { idx, btn -> UiHelpers.setPillSelected(btn, idx == activeTab) }
        val views = listOf(tabHome, tabModel)
        views.forEachIndexed { idx, v ->
            val show = idx == activeTab
            v.visibility = if (show) View.VISIBLE else View.GONE
            if (show && animate) {
                v.alpha = 0f
                v.animate().alpha(1f).setDuration(140L).start()
            } else if (show) {
                v.alpha = 1f
            }
        }
    }

    private fun refresh() {
        if (!::overlayBtn.isInitialized) return
        val profile = activeProfile
        val visibleAnchors = profile?.visibleAnchors() ?: listOf(ButtonAnchor.PLAY)
        val placed = profile?.placedAnchorCount() ?: 0
        val total = visibleAnchors.size
        val ovOk = overlayGranted()
        val accOk = accessibilityConnected || PressEngine.isServiceReady()
        val running = OverlayService.isRunning
        val btnDone = profile?.requiredAnchorsPlaced() == true
        val fitDone = profile?.isModelFitted() == true

        profileChip.text = profile?.name ?: "Loading…"
        readinessStrip.text = if (profile?.singleButtonMode != false) "One button for Play, X, and Z" else "Separate game controls"
        scoreBadge.text = formatScore(profile)
        scoreBadge.setTextColor(if (fitDone) HudTheme.CYAN else HudTheme.GREEN_SOFT)

        val step = when {
            !ovOk -> Triple("Show controls over your game", "Allow Claw Assistant to display its floating controls.",
                "Allow overlay")
            !accOk -> Triple("Enable game control", "In Android Accessibility, turn on Claw Assistant so it can hold the game button.",
                "Open Accessibility")
            !btnDone -> Triple("Place the game control", "Open your game, then tap directly on its Play button to place the pin.",
                "Place control")
            !fitDone -> Triple("Calibrate in one game", "Hold each direction to the end of travel and mark the claw when prompted.",
                "Open calibration")
            else -> Triple("Ready to play", "Open the game and mark a prize in both camera views.",
                "Aim & play")
        }
        setupTitle.text = step.first
        checklistText.text = step.second
        overlayBtn.text = step.third
        UiHelpers.setButtonEnabled(overlayBtn, profile != null || !ovOk || !accOk)
        stopOverlayBtn.visibility = if (running) View.VISIBLE else View.GONE
        notificationBtn.visibility = if (notificationsGranted()) View.GONE else View.VISIBLE
        UiHelpers.setButtonEnabled(editAnchorsBtn, ovOk)
        UiHelpers.setButtonEnabled(openCalOverlayBtn, ovOk && accOk)

        // Tab 2: Visible anchors & press check
        anchorsTitle.text = "Placed controls · $placed of $total"
        anchorsList.removeAllViews()
        for (anchor in visibleAnchors) {
            val pt = profile?.anchorPoint(anchor)
            val text = if (pt != null) {
                "✓ ${anchor.displayName.padEnd(18)} (${pt.x.roundToInt()}, ${pt.y.roundToInt()})"
            } else {
                "○ ${anchor.displayName.padEnd(18)} [NOT PLACED]"
            }
            anchorsList.addView(
                UiHelpers.label(
                    this, text, HudTheme.SP_BODY,
                    color = if (pt != null) HudTheme.GREEN else HudTheme.AMBER
                ).apply { setPadding(0, UiHelpers.dp(this@MainActivity, 3), 0, UiHelpers.dp(this@MainActivity, 3)) }
            )
        }
        UiHelpers.setButtonEnabled(clearAnchorsBtn, placed > 0)

        val anchorSet = placed > 0
        val hold = ProfileRules.formatNumber(profile?.pressTestHoldSec ?: 1.0)
        val tolerance = profile?.pressAccuracyTargetMs ?: 40
        UiHelpers.setButtonEnabled(runPressTestBtn, ovOk && accOk && anchorSet)
        pressStatus.text = when {
            !ovOk || !accOk -> "Finish setup on the Play tab to enable gesture tests."
            !anchorSet -> "Place a control pin first."
            else -> "Test hold: ${hold}s · Tolerance: ±${tolerance}ms"
        }
        pressStatus.setTextColor(if (ovOk && accOk && anchorSet) HudTheme.GREEN else HudTheme.AMBER)

        pressHistoryList.removeAllViews()
        if (pressHistory.isEmpty()) {
            pressHistoryList.addView(
                UiHelpers.label(this, "No press tests logged yet.", HudTheme.SP_CAPTION, color = HudTheme.GREEN_DIM)
            )
        } else {
            for (rec in pressHistory.take(4)) {
                pressHistoryList.addView(
                    UiHelpers.label(
                        this,
                        rec.shortSummary(),
                        HudTheme.SP_CAPTION,
                        color = when {
                            rec.failureReason != null || rec.cancelled -> HudTheme.RED
                            rec.withinTarget -> HudTheme.GREEN
                            else -> HudTheme.AMBER
                        }
                    ).apply { setPadding(0, UiHelpers.dp(this@MainActivity, 2), 0, UiHelpers.dp(this@MainActivity, 2)) }
                )
            }
        }

        // Model readout
        val cov = CalibrationSchedule.dataCoverageSummary(profileTaps)
        val grid = TargetMath.formatCoverageGrid(profile?.coverageMask ?: 0)
        calStatus.text = "$cov  ·  $grid"
        calStatus.setTextColor(if (fitDone) HudTheme.GREEN else HudTheme.AMBER)
        calModelSummary.text = if (profile != null) {
            buildString {
                append("Walls : X=${fmt(profile.tmaxXSec)}s   Z=${fmt(profile.tmaxYSec)}s\n")
                append("Cam 1 : a=${fmt(profile.a)}  b=${fmt(profile.b)}  h=${fmt(profile.hA)}\n")
                append("Cam 2 : d=${fmt(profile.d)}  e=${fmt(profile.e)}  h=${fmt(profile.hB)}\n")
                append("Prize : W=${fmt(profile.prizeWidthPx)}px  P1=${fmt(profile.prizeTapAx)}  P2=${fmt(profile.prizeTapBx)}")
            }
        } else ""
        UiHelpers.setButtonEnabled(clearCalBtn, profileTaps.isNotEmpty() || fitDone || profile?.tmaxXSec != null || profile?.prizeTapAx != null)
    }

    private fun formatScore(p: MachineProfile?): String = when {
        p?.calibrationScore != null && p.wobbleSigmaPx != null ->
            String.format(Locale.US, "Score: %.1f/10 ± %.0f px", p.calibrationScore, p.wobbleSigmaPx)
        p?.calibrationScore != null ->
            String.format(Locale.US, "Score: %.1f/10", p.calibrationScore)
        p?.wobbleSigmaPx != null ->
            String.format(Locale.US, "Wobble: ± %.0f px", p.wobbleSigmaPx)
        p?.isModelFitted() == true -> "Ready · score pending"
        else -> "Calibration needed"
    }

    private fun launchEditAnchorsOnOverlay() {
        OverlayService.setEditAnchorsMode(this, true)
        moveTaskToBack(true)
    }

    private fun launchCalibrationOnOverlay() {
        OverlayService.openCalibrationPanel(this)
        moveTaskToBack(true)
    }

    private fun launchPlayOnOverlay() {
        OverlayService.openPlayPanel(this)
        moveTaskToBack(true)
    }

    private fun fmt(v: Double?): String = ProfileRules.formatNumber(v)

    private fun confirmClearCalibration() {
        val profile = activeProfile ?: return
        UiHelpers.confirmDialog(
            this,
            title = "RESET CALIBRATION",
            message = "Delete saved taps, wall limits, prize marks, and model for \"${profile.name}\"?",
            positiveLabel = "RESET"
        ) {
            lifecycleScope.launch {
                Profiles.get(this@MainActivity).clearCalibration(profile.id)
                DebugLogStore.info(this@MainActivity, "Cleared calibration", profile.name)
            }
        }
    }

    private fun confirmClearAnchors() {
        val profile = activeProfile ?: return
        UiHelpers.confirmDialog(
            this,
            title = "CLEAR BUTTON PINS",
            message = "Reset all saved button coordinates for \"${profile.name}\"?",
            positiveLabel = "CLEAR"
        ) {
            lifecycleScope.launch {
                Profiles.get(this@MainActivity).clearAnchors(profile.id)
                DebugLogStore.info(this@MainActivity, "Cleared anchors", profile.name)
            }
        }
    }

    private fun rowWeightParams(start: Boolean = false, end: Boolean = false) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (start) marginStart = UiHelpers.dp(this@MainActivity, 4)
            if (end) marginEnd = UiHelpers.dp(this@MainActivity, 4)
        }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
