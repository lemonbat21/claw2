package com.clawassistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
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
import com.clawassistant.calibration.FitMath
import com.clawassistant.debug.DebugLogStore
import com.clawassistant.overlay.OverlayService
import com.clawassistant.press.ClawAccessibilityService
import com.clawassistant.press.PressEngine
import com.clawassistant.press.PressMath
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
 * clear 1-button (PLAY -> X -> Z + CAM) progress checklist, collapsed permissions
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

    // Tab 1: Home
    private lateinit var checklistText: TextView
    private lateinit var permStatus: TextView
    private lateinit var permButtonsRow: LinearLayout
    private lateinit var permOverlayBtn: TextView
    private lateinit var permNotifBtn: TextView
    private lateinit var permAccessBtn: TextView
    private lateinit var overlayBtn: TextView
    private lateinit var quickAnchorsBtn: TextView
    private lateinit var quickCalBtn: TextView
    private lateinit var quickPlayBtn: TextView

    // Tab 2: Buttons, Press Test & Model
    private lateinit var anchorsTitle: TextView
    private lateinit var anchorsList: LinearLayout
    private lateinit var editAnchorsBtn: TextView
    private lateinit var clearAnchorsBtn: TextView
    private lateinit var testSelectorRow: LinearLayout
    private val testAnchorPills = LinkedHashMap<ButtonAnchor, TextView>()
    private lateinit var pressStatus: TextView
    private lateinit var runPressTestBtn: TextView
    private lateinit var pressHistoryList: LinearLayout
    private lateinit var calStatus: TextView
    private lateinit var calModelSummary: TextView
    private lateinit var openCalOverlayBtn: TextView
    private lateinit var runFitBtn: TextView
    private lateinit var clearCalBtn: TextView

    private var activeTab = 0
    private var selectedTestAnchor = ButtonAnchor.PLAY
    private var renderedTestAnchors: List<ButtonAnchor> = emptyList()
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
                if (changed && profile != null) {
                    tapsJob?.cancel()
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
        startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        )
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && !notificationsGranted()) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings()
        }
    }

    private fun openNotificationSettings() {
        startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        )
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun buildUi() {
        val pad = UiHelpers.dp(this, 14)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(HudTheme.BLACK)
            setPadding(pad, pad, pad, pad)
        }

        // 1. Clean top window bar
        root.addView(UiHelpers.terminalWindowBar(this, "CLAW ASSISTANT V2"))

        // 2. Machine summary card
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = UiHelpers.dp(this@MainActivity, 12)
            setPadding(p, p, p, p)
            background = UiHelpers.cardBackground(this@MainActivity)
        }
        val mascot = ImageView(this).apply {
            setImageResource(R.drawable.banana_boy_logo)
            contentDescription = "Banana Boy mascot"
            scaleType = ImageView.ScaleType.FIT_CENTER
            val framePad = UiHelpers.dp(this@MainActivity, 2)
            setPadding(framePad, framePad, framePad, framePad)
            background = GradientDrawable().apply {
                setColor(HudTheme.BANANA_SURFACE)
                setStroke(UiHelpers.dp(this@MainActivity, 1).coerceAtLeast(1), HudTheme.BANANA_ACCENT)
                cornerRadius = UiHelpers.dp(this@MainActivity, 4).toFloat()
            }
        }
        headerCard.addView(mascot, LinearLayout.LayoutParams(UiHelpers.dp(this, 52), UiHelpers.dp(this, 52)).apply {
            marginEnd = UiHelpers.dp(this@MainActivity, 12)
        })

        val headerTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        profileChip = UiHelpers.label(this, "Machine: Default ▾", HudTheme.SP_CARD_TITLE, bold = true).apply {
            isClickable = true
            UiHelpers.attachPressAnimation(this)
            setOnClickListener {
                SoundFx.play(SoundFx.Effect.JUMP)
                startActivity(Intent(this@MainActivity, TemplatesActivity::class.java))
            }
        }
        readinessStrip = UiHelpers.label(this, "", HudTheme.SP_CAPTION, color = HudTheme.GREEN_SOFT)
        scoreBadge = UiHelpers.label(this, "", HudTheme.SP_CAPTION, bold = true)
        headerTextCol.addView(profileChip)
        headerTextCol.addView(readinessStrip, UiHelpers.fullWidth(this, 3))
        headerTextCol.addView(scoreBadge, UiHelpers.fullWidth(this, 2))
        headerCard.addView(headerTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(headerCard, UiHelpers.fullWidth(this, 10))

        // 3. Clean 2-tab workspace switcher
        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tabLabels = listOf("HOME & OVERLAY", "MODEL & TEST")
        tabButtons.clear()
        tabLabels.forEachIndexed { idx, label ->
            val btn = UiHelpers.smallButton(this, label, 12f, SoundFx.Effect.TOGGLE) {
                switchTab(idx)
            }.apply { minHeight = UiHelpers.dp(this@MainActivity, 46) }
            tabButtons += btn
            tabBar.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = UiHelpers.dp(this@MainActivity, 8)
            })
        }
        root.addView(tabBar, UiHelpers.fullWidth(this, 10))

        // 4. Scrollable tab body
        val bodyContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tabHome = buildHomeTab()
        tabModel = buildModelTab()
        bodyContainer.addView(tabHome)
        bodyContainer.addView(tabModel)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(bodyContainer)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply {
            topMargin = UiHelpers.dp(this@MainActivity, 10)
            bottomMargin = UiHelpers.dp(this@MainActivity, 10)
        })

        // 5. Clean bottom navigation bar
        val dock = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dockItems = listOf(
            "PROFILES" to { startActivity(Intent(this, TemplatesActivity::class.java)) },
            "TUNING" to {
                activeProfile?.id?.let { id ->
                    startActivity(Intent(this, ProfileEditActivity::class.java).putExtra(ProfileEditActivity.EXTRA_PROFILE_ID, id))
                } ?: toast("Profile loading…")
            },
            "SETTINGS" to { startActivity(Intent(this, SettingsActivity::class.java)) },
            "LOGS" to { startActivity(Intent(this, DebugLogsActivity::class.java)) }
        )
        dockItems.forEachIndexed { idx, (label, click) ->
            val btn = UiHelpers.smallButton(this, label, 11.5f, SoundFx.Effect.CLICK, click).apply {
                minHeight = UiHelpers.dp(this@MainActivity, 46)
                val pH = UiHelpers.dp(this@MainActivity, 4)
                setPadding(pH, UiHelpers.dp(this@MainActivity, 8), pH, UiHelpers.dp(this@MainActivity, 8))
            }
            dock.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = UiHelpers.dp(this@MainActivity, 6)
            })
        }
        root.addView(dock)

        setContentView(root)
        switchTab(activeTab, animate = false)
    }

    private fun buildHomeTab(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL

        // Permissions card
        val permCard = UiHelpers.sectionCard(this@MainActivity, "PERMISSIONS") { body ->
            permStatus = UiHelpers.label(this@MainActivity, "", HudTheme.SP_BODY, bold = true)
            body.addView(permStatus)

            permButtonsRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            permOverlayBtn = UiHelpers.smallButton(this@MainActivity, "OVERLAY", 11.5f) { requestOverlayPermission() }
            permNotifBtn = UiHelpers.smallButton(this@MainActivity, "NOTIFS", 11.5f) { requestNotificationPermission() }
            permAccessBtn = UiHelpers.smallButton(this@MainActivity, "ACCESS", 11.5f) { openAccessibilitySettings() }
            permButtonsRow.addView(permOverlayBtn, rowWeightParams(end = true))
            permButtonsRow.addView(permNotifBtn, rowWeightParams(start = true, end = true))
            permButtonsRow.addView(permAccessBtn, rowWeightParams(start = true))
            body.addView(permButtonsRow, UiHelpers.fullWidth(this@MainActivity, 10))
        }
        addView(permCard)

        // Overlay launcher + quick shortcuts
        val launchCard = UiHelpers.sectionCard(
            this@MainActivity,
            "FLOATING OVERLAY",
            "1-Button flow: PLAY -> hold X -> release turns into Z -> release drops."
        ) { body ->
            overlayBtn = UiHelpers.actionButton(this@MainActivity, "", SoundFx.Effect.POWER_ON) {
                toggleOverlay()
            }.apply { minHeight = UiHelpers.dp(this@MainActivity, 56) }
            body.addView(overlayBtn)

            val quickRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            quickAnchorsBtn = UiHelpers.smallButton(this@MainActivity, "BUTTONS", 12f, SoundFx.Effect.JUMP) {
                launchEditAnchorsOnOverlay()
            }
            quickCalBtn = UiHelpers.smallButton(this@MainActivity, "CALIBRATE", 12f, SoundFx.Effect.JUMP) {
                launchCalibrationOnOverlay()
            }
            quickPlayBtn = UiHelpers.smallButton(this@MainActivity, "AIM / PLAY", 12f, SoundFx.Effect.CONFIRM) {
                launchPlayOnOverlay()
            }
            quickRow.addView(quickAnchorsBtn, rowWeightParams(end = true))
            quickRow.addView(quickCalBtn, rowWeightParams(start = true, end = true))
            quickRow.addView(quickPlayBtn, rowWeightParams(start = true))
            body.addView(quickRow, UiHelpers.fullWidth(this@MainActivity, 10))
        }
        addView(launchCard, UiHelpers.fullWidth(this@MainActivity, 10))

        // Visual 3-step setup checklist
        val guideCard = UiHelpers.sectionCard(this@MainActivity, "QUICK CHECKLIST") { body ->
            checklistText = UiHelpers.label(this@MainActivity, "", HudTheme.SP_BODY, color = HudTheme.GREEN_SOFT)
            body.addView(checklistText)
        }
        addView(guideCard, UiHelpers.fullWidth(this@MainActivity, 10))
    }

    private fun buildModelTab(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL

        val anchorsCard = UiHelpers.sectionCard(
            this@MainActivity,
            "GAME BUTTON PINS",
            "Only your active game buttons are shown."
        ) { body ->
            anchorsTitle = UiHelpers.label(this@MainActivity, "", HudTheme.SP_CAPTION, bold = true)
            body.addView(anchorsTitle)
            anchorsList = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            body.addView(anchorsList, UiHelpers.fullWidth(this@MainActivity, 6))

            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            editAnchorsBtn = UiHelpers.smallButton(this@MainActivity, "EDIT IN OVERLAY", 12f, SoundFx.Effect.JUMP) {
                launchEditAnchorsOnOverlay()
            }
            clearAnchorsBtn = UiHelpers.smallButton(this@MainActivity, "CLEAR PINS", 12f, SoundFx.Effect.BACK) {
                confirmClearAnchors()
            }
            row.addView(editAnchorsBtn, rowWeightParams(end = true))
            row.addView(clearAnchorsBtn, rowWeightParams(start = true))
            body.addView(row, UiHelpers.fullWidth(this@MainActivity, 10))
        }
        addView(anchorsCard)

        val pressCard = UiHelpers.sectionCard(
            this@MainActivity,
            "PRESS ACCURACY TEST",
            "Checks Accessibility hold timing (±40ms target)."
        ) { body ->
            pressStatus = UiHelpers.label(this@MainActivity, "", HudTheme.SP_CAPTION, bold = true)
            body.addView(pressStatus)

            testSelectorRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            body.addView(testSelectorRow, UiHelpers.fullWidth(this@MainActivity, 8))

            runPressTestBtn = UiHelpers.actionButton(this@MainActivity, "", SoundFx.Effect.CLICK) {
                runPressTest(selectedTestAnchor)
            }
            body.addView(runPressTestBtn, UiHelpers.fullWidth(this@MainActivity, 8))

            pressHistoryList = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            body.addView(pressHistoryList, UiHelpers.fullWidth(this@MainActivity, 8))
        }
        addView(pressCard, UiHelpers.fullWidth(this@MainActivity, 10))

        val modelCard = UiHelpers.sectionCard(
            this@MainActivity,
            "TWO-CAMERA MODEL",
            "Hold-second speed, dead time, wall limits, & wobble."
        ) { body ->
            calStatus = UiHelpers.label(this@MainActivity, "", HudTheme.SP_CAPTION, bold = true)
            body.addView(calStatus)
            calModelSummary = UiHelpers.label(this@MainActivity, "", HudTheme.SP_BODY, color = HudTheme.GREEN_SOFT)
            body.addView(calModelSummary, UiHelpers.fullWidth(this@MainActivity, 8))

            openCalOverlayBtn = UiHelpers.actionButton(this@MainActivity, "OPEN CALIBRATION WIZARD", SoundFx.Effect.JUMP) {
                launchCalibrationOnOverlay()
            }
            body.addView(openCalOverlayBtn, UiHelpers.fullWidth(this@MainActivity, 10))

            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            runFitBtn = UiHelpers.smallButton(this@MainActivity, "RUN FIT", 12f, SoundFx.Effect.SPARKLE) {
                runFitFromApp()
            }
            clearCalBtn = UiHelpers.smallButton(this@MainActivity, "RESET MODEL", 12f, SoundFx.Effect.BACK) {
                confirmClearCalibration()
            }
            row.addView(runFitBtn, rowWeightParams(end = true))
            row.addView(clearCalBtn, rowWeightParams(start = true))
            body.addView(row, UiHelpers.fullWidth(this@MainActivity, 8))
        }
        addView(modelCard, UiHelpers.fullWidth(this@MainActivity, 10))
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

    private fun rebuildTestSelectorIfNeeded(anchors: List<ButtonAnchor>) {
        if (renderedTestAnchors == anchors) return
        renderedTestAnchors = anchors
        if (selectedTestAnchor !in anchors && anchors.isNotEmpty()) {
            selectedTestAnchor = anchors.first()
        }
        testSelectorRow.removeAllViews()
        testAnchorPills.clear()
        anchors.forEachIndexed { idx, anchor ->
            val pill = UiHelpers.smallButton(this, anchor.shortLabel, 11.5f, SoundFx.Effect.TOGGLE) {
                selectedTestAnchor = anchor
                refresh()
            }.apply {
                minHeight = UiHelpers.dp(this@MainActivity, 42)
                val p = UiHelpers.dp(this@MainActivity, 4)
                setPadding(p, p, p, p)
            }
            testAnchorPills[anchor] = pill
            testSelectorRow.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = UiHelpers.dp(this@MainActivity, 4)
            })
        }
    }

    private fun refresh() {
        if (!::overlayBtn.isInitialized) return
        val profile = activeProfile
        val visibleAnchors = profile?.visibleAnchors() ?: listOf(ButtonAnchor.PLAY, ButtonAnchor.CAMERA_SWITCH)
        val placed = profile?.placedAnchorCount() ?: 0
        val total = visibleAnchors.size
        val ovOk = overlayGranted()
        val notifOk = notificationsGranted()
        val accOk = accessibilityConnected || PressEngine.isServiceReady()
        val running = OverlayService.isRunning

        profileChip.text = "Machine: ${profile?.name ?: "--"} ▾"
        val modeTag = if (profile?.singleButtonMode != false) "1-Btn" else "Multi-Btn"
        readinessStrip.text = "$modeTag · Buttons $placed/$total · Overlay ${if (running) "ON" else "OFF"}"

        val scoreStr = formatScore(profile)
        scoreBadge.text = scoreStr
        scoreBadge.setTextColor(if (profile?.calibrationScore != null) HudTheme.CYAN else HudTheme.GREEN)

        // Checklist
        val btnDone = profile?.requiredAnchorsPlaced() == true
        val prizeDone = profile?.prizeTapAx != null && profile.prizeTapBx != null
        val wallDone = profile?.tmaxXSec != null && profile.tmaxYSec != null
        val fitDone = profile?.isModelFitted() == true
        val nextPrompt = when {
            !ovOk || !notifOk || !accOk -> "NEXT: Grant missing permissions above."
            !running -> "NEXT: Tap START FLOATING HUD, then open your game."
            !btnDone -> "NEXT: Tap BUTTONS and drag PLAY/X/Z + CAM onto game."
            !prizeDone || !wallDone || !fitDone -> "NEXT: Tap CALIBRATE on the HUD for the 5-step setup."
            else -> "NEXT: Ready! Tap AIM / PLAY on the HUD to shoot."
        }
        checklistText.text = buildString {
            append("$nextPrompt\n\n")
            append("${mark(btnDone)} 1. Place Buttons ($placed/$total)\n")
            append("${mark(prizeDone)} 2. Mark Prize in Cam 1 & Cam 2\n")
            append("${mark(wallDone)} 3. Measure Wall Limits (Tmax X/Z)\n")
            append("${mark(fitDone)} 4. 3 Calibration Rounds + Fit")
        }

        val allPerms = ovOk && notifOk && accOk
        permStatus.text = if (allPerms) "✓ All permissions ready" else "Grant missing permissions:"
        permStatus.setTextColor(if (allPerms) HudTheme.GREEN else HudTheme.AMBER)
        permButtonsRow.visibility = if (allPerms) View.GONE else View.VISIBLE
        UiHelpers.setButtonEnabled(permOverlayBtn, !ovOk)
        UiHelpers.setButtonEnabled(permNotifBtn, !notifOk)
        UiHelpers.setButtonEnabled(permAccessBtn, !accOk)

        overlayBtn.text = if (running) "■ STOP FLOATING HUD" else "► START FLOATING HUD"
        UiHelpers.setButtonEnabled(overlayBtn, ovOk && notifOk)
        UiHelpers.setButtonEnabled(quickAnchorsBtn, running)
        UiHelpers.setButtonEnabled(quickCalBtn, running && accOk)
        UiHelpers.setButtonEnabled(quickPlayBtn, running && accOk && fitDone)
        UiHelpers.setButtonEnabled(editAnchorsBtn, running)
        UiHelpers.setButtonEnabled(openCalOverlayBtn, running && accOk)

        // Tab 2: Visible anchors & press check
        anchorsTitle.text = "PLACED PINS: $placed OF $total"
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

        rebuildTestSelectorIfNeeded(visibleAnchors)
        testAnchorPills.forEach { (anchor, pill) ->
            UiHelpers.setPillSelected(pill, anchor == selectedTestAnchor)
        }
        val holdSec = profile?.pressTestHoldSec ?: 1.0
        val tolMs = profile?.pressAccuracyTargetMs ?: 40
        val anchorSet = profile?.anchorPoint(selectedTestAnchor) != null
        runPressTestBtn.text = "TEST ${selectedTestAnchor.shortLabel} (${ProfileRules.formatNumber(holdSec)}s)"
        UiHelpers.setButtonEnabled(runPressTestBtn, accOk && anchorSet)
        pressStatus.text = when {
            !accOk -> "Enable Accessibility Service to test presses."
            !anchorSet -> "Place ${selectedTestAnchor.displayName} in overlay first."
            else -> "Target tolerance: ±$tolMs ms"
        }
        pressStatus.setTextColor(if (accOk && anchorSet) HudTheme.GREEN else HudTheme.AMBER)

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
        UiHelpers.setButtonEnabled(runFitBtn, profileTaps.count { !it.dropped } >= 12)
        UiHelpers.setButtonEnabled(clearCalBtn, profileTaps.isNotEmpty() || fitDone || profile?.tmaxXSec != null || prizeDone)
    }

    private fun mark(ok: Boolean): String = if (ok) "✓" else "○"

    private fun formatScore(p: MachineProfile?): String = when {
        p?.calibrationScore != null && p.wobbleSigmaPx != null ->
            String.format(Locale.US, "Score: %.1f/10 ± %.0f px", p.calibrationScore, p.wobbleSigmaPx)
        p?.calibrationScore != null ->
            String.format(Locale.US, "Score: %.1f/10", p.calibrationScore)
        p?.wobbleSigmaPx != null ->
            String.format(Locale.US, "Wobble: ± %.0f px", p.wobbleSigmaPx)
        else -> "Not calibrated yet"
    }

    private fun launchEditAnchorsOnOverlay() {
        if (!OverlayService.isRunning) {
            toast("Start the floating HUD first.")
            return
        }
        OverlayService.setEditAnchorsMode(this, true)
        moveTaskToBack(true)
    }

    private fun launchCalibrationOnOverlay() {
        if (!OverlayService.isRunning) {
            toast("Start the floating HUD first.")
            return
        }
        OverlayService.openCalibrationPanel(this)
        moveTaskToBack(true)
    }

    private fun launchPlayOnOverlay() {
        if (!OverlayService.isRunning) {
            toast("Start the floating HUD first.")
            return
        }
        OverlayService.openPlayPanel(this)
        moveTaskToBack(true)
    }

    private fun fmt(v: Double?): String = ProfileRules.formatNumber(v)

    private fun runFitFromApp() {
        val profile = activeProfile ?: return
        lifecycleScope.launch {
            val repo = Profiles.get(this@MainActivity)
            val rows = repo.getTaps(profile.id)
            val res = FitMath.fitBoth(rows, profile)
            if (res.fitA == null || res.fitB == null) {
                toast(listOfNotNull(res.errorA, res.errorB).joinToString("\n"))
                return@launch
            }
            if (res.modelError != null) {
                toast(res.modelError)
                DebugLogStore.warning(this@MainActivity, "FIT_REJECTED", res.modelError)
                return@launch
            }
            if (res.fitA.outlierRowIds.isNotEmpty() || res.fitB.outlierRowIds.isNotEmpty()) {
                toast("Outliers detected — open HUD CALIBRATE -> RUN FIT to review.")
                return@launch
            }
            val updated = profile.copy(
                hA = res.fitA.h, a = res.fitA.a, b = res.fitA.b, pA = res.fitA.p, qA = res.fitA.q,
                hB = res.fitB.h, d = res.fitB.a, e = res.fitB.b, pB = res.fitB.p, qB = res.fitB.q,
                calibrationScore = res.scoreOutOf10
            )
            repo.update(updated)
            res.warnings.forEach { w ->
                DebugLogStore.warning(this@MainActivity, "FIT_WARN", w)
                toast(w)
            }
            SoundFx.play(SoundFx.Effect.FANFARE)
            toast("Model fitted cleanly.")
        }
    }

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

    private fun runPressTest(anchor: ButtonAnchor) {
        val profile = activeProfile ?: return
        val point = profile.anchorPoint(anchor)
        if (point == null) {
            toast("${anchor.displayName} is not placed yet.")
            return
        }
        val durationMs = PressMath.secondsToMillis(profile.pressTestHoldSec)
        PressEngine.press(
            context = this,
            anchor = anchor,
            point = point,
            durationMs = durationMs,
            targetToleranceMs = profile.pressAccuracyTargetMs
        ) { rec ->
            runOnUiThread {
                if (rec.withinTarget) SoundFx.play(SoundFx.Effect.CONFIRM)
                else SoundFx.play(SoundFx.Effect.BACK)
                refresh()
            }
        }
    }

    private fun toggleOverlay() {
        if (!overlayGranted() || !notificationsGranted()) {
            toast("Allow Display over other apps and Notifications first.")
            return
        }
        if (OverlayService.isRunning) {
            SoundFx.play(SoundFx.Effect.BACK)
            OverlayService.stop(this)
        } else {
            OverlayService.start(this)
        }
        handler.postDelayed({ refresh() }, 350)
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
