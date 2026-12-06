package com.clawassistant.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.clawassistant.MainActivity
import com.clawassistant.SettingsActivity
import com.clawassistant.audio.SoundFx
import com.clawassistant.calibration.CalTapRequest
import com.clawassistant.calibration.CalTask
import com.clawassistant.calibration.CalibrationSchedule
import com.clawassistant.calibration.DragDotOverlayState
import com.clawassistant.calibration.FitMath
import com.clawassistant.calibration.RoundPlayState
import com.clawassistant.calibration.TapTargetMode
import com.clawassistant.calibration.TwoCameraFitResult
import com.clawassistant.debug.DebugLogStore
import com.clawassistant.hud.HudPanelMode
import com.clawassistant.hud.HudState
import com.clawassistant.hud.HudStateHolder
import com.clawassistant.press.ClawAccessibilityService
import com.clawassistant.press.PressEngine
import com.clawassistant.press.PressMath
import com.clawassistant.press.PressRecord
import com.clawassistant.profiles.AnchorPoint
import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import com.clawassistant.profiles.ProfileResult
import com.clawassistant.profiles.ProfileRules
import com.clawassistant.profiles.Profiles
import com.clawassistant.settings.HudSettings
import com.clawassistant.settings.SettingsStore
import com.clawassistant.targeting.TargetMath
import com.clawassistant.targeting.TargetingSolution
import com.clawassistant.theme.HudTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Foreground service owning the compact floating HUD and full-screen pass-through overlay.
 * Handles 1-button anchors (PLAY/X/Z + CAM), Press Engine, 5-step visual calibration wizard
 * (including marking the prize from both cameras), two-camera targeting, live dot animation,
 * and drag-the-dot correction.
 */
class OverlayService : Service(), HudView.Listener {

    companion object {
        const val ACTION_STOP = "com.clawassistant.action.STOP_HUD"
        private const val ACTION_SET_EDIT_ANCHORS = "com.clawassistant.action.SET_EDIT_ANCHORS"
        private const val ACTION_OPEN_CAL_PANEL = "com.clawassistant.action.OPEN_CAL_PANEL"
        private const val ACTION_OPEN_PLAY_PANEL = "com.clawassistant.action.OPEN_PLAY_PANEL"
        private const val EXTRA_EDIT_ANCHORS = "edit_anchors"
        private const val CHANNEL_RUNNING = "claw_hud_running"
        private const val CHANNEL_ALERT = "claw_hud_alert"
        private const val NOTIF_RUNNING = 1
        private const val NOTIF_ALERT = 2
        private const val PERMISSION_CHECK_MS = 2000L
        private const val TIMER_TICK_MS = 100L
        private const val DOT_ANIM_TICK_MS = 50L
        private const val CAM_TAP_MS = 100L
        private const val PLAY_TAP_MS = 100L
        private const val TMAX_STEP_X_SEC = 0.4

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, OverlayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }

        fun setEditAnchorsMode(context: Context, edit: Boolean) {
            if (!isRunning) return
            context.startService(
                Intent(context, OverlayService::class.java)
                    .setAction(ACTION_SET_EDIT_ANCHORS)
                    .putExtra(EXTRA_EDIT_ANCHORS, edit)
            )
        }

        fun openCalibrationPanel(context: Context) {
            if (!isRunning) return
            context.startService(
                Intent(context, OverlayService::class.java).setAction(ACTION_OPEN_CAL_PANEL)
            )
        }

        fun openPlayPanel(context: Context) {
            if (!isRunning) return
            context.startService(
                Intent(context, OverlayService::class.java).setAction(ACTION_OPEN_PLAY_PANEL)
            )
        }
    }

    private data class PendingOutlier(val tapId: Long, val prompt: String)

    private data class DotAnimSegment(
        val camera: CameraView,
        val uStart: Double,
        val uEnd: Double,
        val startNanos: Long,
        val endNanos: Long
    )

    private lateinit var windowManager: WindowManager
    private lateinit var store: SettingsStore
    private lateinit var hudParams: WindowManager.LayoutParams
    private lateinit var anchorParams: WindowManager.LayoutParams
    private var hud: HudView? = null
    private var anchorOverlay: AnchorOverlayView? = null

    @Volatile
    private var latestSettings = HudSettings()
    @Volatile
    private var activeProfile: MachineProfile? = null
    private var profileTaps: List<CalibrationTapRow> = emptyList()

    private var panelMode = HudPanelMode.COMPACT
    private var editAnchorsMode = false
    private var anchorsVisible = true
    private var overlayPassThrough = false
    private var accessibilityReady = false
    private var isPressing = false
    private var latestPress: PressRecord? = null
    private var lastOverlayTouchable: Boolean? = null

    // Calibration wizard state
    private var calStepIndex = 1
    private var calTask = CalTask.IDLE
    private var calRoundIndex = 0
    private var activeRoundId = 0L
    private var roundTxSec = 0.0
    private var roundTySec = 0.0
    private var roundSxSec = 0.0
    private var roundSySec = 0.0
    private var roundNx = 0
    private var roundNy = 0
    private var roundGoNanos: Long? = null
    private var stepHoldStartNanos: Long? = null
    private var widthFirstEdgeU: Double? = null
    private var prizeFirstEdgeY: Float? = null
    private var resumeTapTaskAfterRuler: CalTask? = null
    private val wobbleSamplesPx = mutableListOf<Double>()
    private var wobbleTargetCount = 3
    private val reviewedOutlierTapIds = mutableSetOf<Long>()
    private var activeOutlier: PendingOutlier? = null

    // Aim & Play state
    private var activeCameraView = CameraView.A
    private var roundPlayState = RoundPlayState.IDLE
    private var shotSxSec = 0.0
    private var shotSySec = 0.0
    private var dotAnimCamA: DotAnimSegment? = null
    private var dotAnimCamB: DotAnimSegment? = null
    private var dragPredictedU = 0.0
    private var dragCurrentU = 0.0
    private val lastCorrectionTapIds = mutableListOf<Long>()
    private val recentMissesPx = mutableListOf<Double>()

    private var startX = 0
    private var startY = 0
    private var startW = 0
    private var lastAppliedPosX: Int? = null
    private var lastAppliedPosY: Int? = null
    private var lastAppliedMinimised: Boolean? = null
    private var lastAppliedSizeOption: Int? = null

    private val handler = Handler(Looper.getMainLooper())
    private var pendingTaskRunnable: Runnable? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tapsJob: kotlinx.coroutines.Job? = null

    private val permissionWatch = object : Runnable {
        override fun run() {
            if (!Settings.canDrawOverlays(this@OverlayService)) {
                showPermissionLostNotification()
                stopSelf()
                return
            }
            handler.postDelayed(this, PERMISSION_CHECK_MS)
        }
    }

    private val roundTimerTick = object : Runnable {
        override fun run() {
            if (expireTimedRoundIfNeeded()) return
            if (roundGoNanos != null || stepHoldStartNanos != null) {
                publishHudAndOverlayState()
                handler.postDelayed(this, TIMER_TICK_MS)
            }
        }
    }

    private val dotAnimTick = object : Runnable {
        override fun run() {
            if (roundPlayState == RoundPlayState.HOLDING_X ||
                roundPlayState == RoundPlayState.GAP_XZ ||
                roundPlayState == RoundPlayState.HOLDING_Z ||
                roundPlayState == RoundPlayState.SETTLING
            ) {
                publishOverlayOnly()
                handler.postDelayed(this, DOT_ANIM_TICK_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        store = SettingsStore(this)
        createNotificationChannels()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIF_RUNNING,
                buildRunningNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_RUNNING, buildRunningNotification())
        }

        if (!Settings.canDrawOverlays(this)) {
            showPermissionLostNotification()
            stopSelf()
            return
        }

        addAnchorOverlay()
        addHudWindow()

        serviceScope.launch {
            store.settings.collect { settings ->
                latestSettings = settings
                HudTheme.fluorescentGlowEnabled = settings.fluorescentGlowEnabled
                hud?.refreshGlow()
                applySettings(settings)
                anchorOverlay?.invalidate()
            }
        }
        serviceScope.launch {
            val repo = Profiles.get(this@OverlayService)
            repo.ensureDefaultProfile()
            repo.observeActiveProfile().collect { profile ->
                val changedProfile = profile?.id != activeProfile?.id
                activeProfile = profile
                if (changedProfile && profile != null) {
                    syncInitialWizardStep(profile)
                    tapsJob?.cancel()
                    tapsJob = serviceScope.launch {
                        repo.observeTaps(profile.id).collect { rows ->
                            profileTaps = rows
                            syncRoundProgressFromTaps(rows)
                            publishHudAndOverlayState()
                        }
                    }
                }
                publishHudAndOverlayState()
            }
        }
        serviceScope.launch {
            ClawAccessibilityService.connected.collect { connected ->
                accessibilityReady = connected
                publishHudAndOverlayState()
            }
        }
        serviceScope.launch {
            PressEngine.isPressing.collect { pressing ->
                isPressing = pressing
                publishHudAndOverlayState()
            }
        }
        serviceScope.launch {
            PressEngine.latestPress.collect { rec ->
                latestPress = rec
                publishHudAndOverlayState()
            }
        }
        serviceScope.launch {
            HudStateHolder.state.collect { state -> hud?.showState(state) }
        }
        handler.postDelayed(permissionWatch, PERMISSION_CHECK_MS)
        DebugLogStore.info(this, "V2 overlay started")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_SET_EDIT_ANCHORS -> {
                editAnchorsMode = intent.getBooleanExtra(EXTRA_EDIT_ANCHORS, false)
                if (editAnchorsMode) {
                    anchorsVisible = true
                    panelMode = HudPanelMode.COMPACT
                }
                publishHudAndOverlayState()
            }
            ACTION_OPEN_CAL_PANEL -> {
                editAnchorsMode = false
                panelMode = HudPanelMode.CALIBRATE
                activeProfile?.let { syncInitialWizardStep(it) }
                publishHudAndOverlayState()
            }
            ACTION_OPEN_PLAY_PANEL -> {
                editAnchorsMode = false
                panelMode = HudPanelMode.AIM_PLAY
                publishHudAndOverlayState()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        anchorOverlay?.let { runCatching { windowManager.removeView(it) } }
        hud?.let { runCatching { windowManager.removeView(it) } }
        anchorOverlay = null
        hud = null
        isRunning = false
        DebugLogStore.info(this, "V2 overlay stopped")
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        hud?.let { view ->
            keepInsideScreen()
            runCatching { windowManager.updateViewLayout(view, hudParams) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun syncRoundProgressFromTaps(rows: List<CalibrationTapRow>) {
        if (calTask != CalTask.IDLE) return
        val completedRounds = rows
            .filter { !it.dropped && it.tapSource.startsWith("CAL_") && it.nyCount > 0 }
            .map { it.roundId }
            .distinct()
            .size
        calRoundIndex = completedRounds
    }

    private fun syncInitialWizardStep(p: MachineProfile) {
        calStepIndex = when {
            !p.requiredAnchorsPlaced() -> 1
            p.prizeTapAx == null || p.prizeTapBx == null || p.prizeWidthPx == null -> 2
            p.tmaxXSec == null || p.tmaxYSec == null -> 3
            !p.isModelFitted() -> 4
            else -> 5
        }
    }

    // ---------- Windows & Pass-through ----------

    private fun addAnchorOverlay() {
        anchorParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            passThroughFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        anchorOverlay = AnchorOverlayView(this).apply {
            onAnchorMoved = { anchor, point -> persistAnchor(anchor, point) }
            onEditDoneClicked = {
                editAnchorsMode = false
                if (panelMode == HudPanelMode.CALIBRATE && activeProfile?.requiredAnchorsPlaced() == true && calStepIndex == 1) {
                    calStepIndex = 2
                }
                publishHudAndOverlayState()
            }
            onCalibrationTap = { rawX, rawY, mode ->
                overlayPassThrough = false
                handleCalibrationScreenTap(rawX, rawY, mode)
            }
            onCalibrationSkipTap = {
                overlayPassThrough = false
                handleCalibrationSkipTap()
            }
            onCalibrationCancel = { resetCalTask("CANCELLED") }
            onQuickFlipCamera = { handleQuickFlipCamera() }
            onTogglePassThrough = {
                overlayPassThrough = true
                toast("Tap game freely — tap BACK TO TAP on HUD when ready")
                publishHudAndOverlayState()
            }
            onProtectedAnchorTapped = { anchor ->
                if (anchor == ButtonAnchor.CAMERA_SWITCH) {
                    handleQuickFlipCamera()
                } else {
                    toast("Tap the prize/claw — not the PLAY button!")
                }
            }
            onDragDotMoved = { newU ->
                dragCurrentU = newU
                publishOverlayOnly()
            }
            onDragDotSave = { saveDragDotFix() }
            onDragDotSkip = { advanceAfterDragDot(saved = false) }
        }
        windowManager.addView(anchorOverlay, anchorParams)
    }

    private fun addHudWindow() {
        val screen = screenSize()
        hudParams = WindowManager.LayoutParams(
            dp(HudTheme.SIZE_WIDTH_DP[1]),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screen.x - dp(HudTheme.SIZE_WIDTH_DP[1]) - dp(12)
            y = dp(148)
        }
        hud = HudView(this).apply { listener = this@OverlayService }
        windowManager.addView(hud, hudParams)
    }

    private fun passThroughFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun touchableOverlayFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun currentTapRequest(): CalTapRequest? {
        val feature = activeProfile?.clawTapFeature ?: MachineProfile.DEFAULT_CLAW_TAP_FEATURE
        return when (calTask) {
            CalTask.PRIZE_CAM_A_LEFT -> CalTapRequest(
                prompt = "CAM 1: TAP LEFT EDGE OF PRIZE → ✓ SAVE",
                camera = CameraView.A, allowEdgeRuler = false, allowSkip = false, showPrizeHint = true, requireConfirm = true
            )
            CalTask.PRIZE_CAM_A_RIGHT -> CalTapRequest(
                prompt = "CAM 1: TAP RIGHT EDGE OF PRIZE → ✓ SAVE",
                camera = CameraView.A, allowEdgeRuler = false, allowSkip = false, showPrizeHint = true, requireConfirm = true
            )
            CalTask.PRIZE_CAM_B -> CalTapRequest(
                prompt = "CAM 2: PAINT CENTRE OF PRIZE → ✓ SAVE",
                camera = CameraView.B, allowEdgeRuler = false, allowSkip = false, showPrizeHint = true, requireConfirm = true
            )
            CalTask.AIM_CAM_A -> CalTapRequest(
                prompt = "CAM 1: PAINT PRIZE CENTRE → ✓ SAVE",
                camera = CameraView.A, allowEdgeRuler = false, allowSkip = false, showPrizeHint = true, requireConfirm = true
            )
            CalTask.AIM_CAM_B -> CalTapRequest(
                prompt = "CAM 2: PAINT PRIZE CENTRE → ✓ SAVE",
                camera = CameraView.B, allowEdgeRuler = false, allowSkip = false, showPrizeHint = true, requireConfirm = true
            )
            CalTask.ROUND_TAP_X_A -> CalTapRequest(
                prompt = "CAM 1: TAP ${feature.uppercase()} (AFTER X)",
                camera = CameraView.A, allowEdgeRuler = true, allowSkip = true
            )
            CalTask.ROUND_TAP_X_B -> CalTapRequest(
                prompt = "CAM 2: TAP ${feature.uppercase()} (AFTER X)",
                camera = CameraView.B, allowEdgeRuler = true, allowSkip = true
            )
            CalTask.ROUND_TAP_Y_FIRST -> CalTapRequest(
                prompt = "CAM 2: TAP ${feature.uppercase()} (AFTER Z)",
                camera = CameraView.B, allowEdgeRuler = true, allowSkip = true
            )
            CalTask.ROUND_TAP_Y_SECOND -> CalTapRequest(
                prompt = "CAM 1: TAP ${feature.uppercase()} (AFTER Z)",
                camera = CameraView.A, allowEdgeRuler = true, allowSkip = true
            )
            CalTask.WOBBLE_TAP -> CalTapRequest(
                prompt = "WOBBLE ${wobbleSamplesPx.size + 1}/$wobbleTargetCount: TAP CLAW IN CAM 1",
                camera = CameraView.A, allowEdgeRuler = true, allowSkip = false
            )
            CalTask.MEASURE_CLAW_WIDTH_LEFT -> CalTapRequest(
                prompt = "CLAW RULER 1/2: TAP LEFT EDGE OF CLAW",
                camera = null, allowEdgeRuler = false, allowSkip = false
            )
            CalTask.MEASURE_CLAW_WIDTH_RIGHT -> CalTapRequest(
                prompt = "CLAW RULER 2/2: TAP RIGHT EDGE OF CLAW",
                camera = null, allowEdgeRuler = false, allowSkip = false
            )
            CalTask.MEASURE_PRIZE_WIDTH_LEFT -> CalTapRequest(
                prompt = "PRIZE WIDTH 1/2: TAP LEFT EDGE OF PRIZE",
                camera = null, allowEdgeRuler = false, allowSkip = false
            )
            CalTask.MEASURE_PRIZE_WIDTH_RIGHT -> CalTapRequest(
                prompt = "PRIZE WIDTH 2/2: TAP RIGHT EDGE OF PRIZE",
                camera = null, allowEdgeRuler = false, allowSkip = false
            )
            else -> null
        }
    }

    private fun currentDragDotState(): DragDotOverlayState? {
        val p = activeProfile ?: return null
        val cam = when (roundPlayState) {
            RoundPlayState.DRAG_DOT_A -> CameraView.A
            RoundPlayState.DRAG_DOT_B -> CameraView.B
            else -> return null
        }
        val dotY = when (cam) {
            CameraView.A -> p.lastTapYaPx ?: p.prizeTapAy
            CameraView.B -> p.lastTapYbPx ?: p.prizeTapBy
        } ?: (screenSize().y * 0.45f)
        return DragDotOverlayState(
            camera = cam,
            predictedU = dragPredictedU,
            currentU = dragCurrentU,
            dotY = dotY,
            missPx = dragCurrentU - dragPredictedU
        )
    }

    private fun updateAnchorWindowTouchable() {
        val overlay = anchorOverlay ?: return
        val needsTouch = !overlayPassThrough &&
            (editAnchorsMode || currentTapRequest() != null || currentDragDotState() != null)
        if (needsTouch == lastOverlayTouchable) return
        lastOverlayTouchable = needsTouch
        anchorParams.flags = if (needsTouch) touchableOverlayFlags() else passThroughFlags()
        runCatching { windowManager.updateViewLayout(overlay, anchorParams) }
        val hudView = hud
        if (hudView != null) {
            runCatching {
                windowManager.removeViewImmediate(hudView)
                windowManager.addView(hudView, hudParams)
            }
        }
    }

    private fun persistAnchor(anchor: ButtonAnchor, point: AnchorPoint) {
        val rx = point.x.roundToInt()
        val ry = point.y.roundToInt()
        DebugLogStore.info(this, "Anchor placed", "${anchor.displayName} x=$rx y=$ry")
        serviceScope.launch {
            val repo = Profiles.get(this@OverlayService)
            when (val res = repo.saveAnchor(anchor, point)) {
                is ProfileResult.Ok -> activeProfile = res.value
                is ProfileResult.Error -> toast(res.message)
            }
            publishHudAndOverlayState()
        }
    }

    private fun publishOverlayOnly() {
        val p = activeProfile
        val tapReq = if (editAnchorsMode) null else currentTapRequest()
        val dragDot = if (editAnchorsMode) null else currentDragDotState()
        updateAnchorWindowTouchable()
        val (liveU, liveY) = computeLiveDot(p)
        val firstEdge = if (calTask == CalTask.PRIZE_CAM_A_RIGHT ||
            calTask == CalTask.MEASURE_CLAW_WIDTH_RIGHT ||
            calTask == CalTask.MEASURE_PRIZE_WIDTH_RIGHT
        ) widthFirstEdgeU?.toFloat() else null

        anchorOverlay?.setState(
            profile = p,
            editMode = editAnchorsMode,
            markersVisible = anchorsVisible,
            activeCamera = activeCameraView,
            showTargetingGuides = panelMode == HudPanelMode.AIM_PLAY || calStepIndex == 2,
            tapRequest = tapReq,
            liveDotU = liveU,
            liveDotY = liveY,
            dragDotState = dragDot,
            firstEdgePreviewX = firstEdge
        )
    }

    private fun computeLiveDot(p: MachineProfile?): Pair<Double?, Float?> {
        if (p == null || !p.isModelFitted()) return null to null
        if (panelMode != HudPanelMode.AIM_PLAY) return null to null
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val seg = if (activeCameraView == CameraView.A) dotAnimCamA else dotAnimCamB
        val u = if (seg != null && (roundPlayState == RoundPlayState.HOLDING_X ||
                roundPlayState == RoundPlayState.GAP_XZ ||
                roundPlayState == RoundPlayState.HOLDING_Z ||
                roundPlayState == RoundPlayState.SETTLING)
        ) {
            TargetMath.animatedDotPosition(
                seg.uStart, seg.uEnd, seg.startNanos, seg.endNanos, nowNanos, p.dotLagSec
            )
        } else {
            TargetMath.predictU(p, activeCameraView, shotSxSec, if (shotSxSec > 0) 1 else 0, shotSySec, if (shotSySec > 0) 1 else 0)
        }
        val y = when (activeCameraView) {
            CameraView.A -> p.lastTapYaPx ?: p.prizeTapAy
            CameraView.B -> p.lastTapYbPx ?: p.prizeTapBy
        }
        return u to y
    }

    private fun publishHudAndOverlayState() {
        publishOverlayOnly()

        val p = activeProfile
        val visibleAnchors = p?.visibleAnchors() ?: listOf(ButtonAnchor.PLAY, ButtonAnchor.CAMERA_SWITCH)
        val placed = p?.placedAnchorCount() ?: 0
        val total = visibleAnchors.size
        val readyAccess = accessibilityReady || PressEngine.isServiceReady()

        val targeting: TargetingSolution? = if (p != null && p.isModelFitted()) {
            TargetMath.solveTargeting(p, profileTaps)
        } else null

        val calScore = formatScoreSummary(p)
        val calStepTitle = buildCalStepTitle()
        val calTaskLabel = buildCalTaskLabel(p)
        val calPrimary = buildCalPrimaryLabel(p)
        val calSecondary = buildCalSecondaryLabel(p)
        val timerText = buildRoundTimerText(p)

        val (playPrimary, playSecondary) = buildPlayLabels(p, targeting)

        val status = when {
            editAnchorsMode -> "Drag buttons over game -> tap LOCK"
            isPressing -> "Holding button…"
            p?.requiredAnchorsPlaced() != true -> "Tap BUTTONS to place Action button"
            !readyAccess -> "Enable Accessibility in App"
            p.isModelFitted() -> "Calibrated · Tap AIM/PLAY to shoot"
            else -> "Tap CALIBRATE for 5-step setup"
        }

        val activeCount = profileTaps.count { !it.dropped }
        val covA = profileTaps.count { !it.dropped && it.camera == CameraView.A }
        val covB = profileTaps.count { !it.dropped && it.camera == CameraView.B }

        HudStateHolder.update {
            HudState(
                profileName = p?.name ?: "Default",
                singleButtonMode = p?.singleButtonMode ?: true,
                placedAnchors = placed,
                totalAnchors = total,
                visibleAnchors = visibleAnchors,
                panelMode = panelMode,
                editAnchorsMode = editAnchorsMode,
                anchorsVisible = anchorsVisible,
                accessibilityReady = readyAccess,
                isPressing = isPressing,
                testHoldSec = p?.pressTestHoldSec ?: 1.0,
                lastPressSummary = latestPress?.shortSummary(),
                lastPressWithinTarget = latestPress?.let { rec ->
                    if (rec.failureReason != null) null else rec.withinTarget
                },
                calStepIndex = calStepIndex,
                calStepTitle = calStepTitle,
                calTaskLabel = calTaskLabel,
                calCoverageText = if (activeCount > 0) CalibrationSchedule.dataCoverageSummary(profileTaps) else null,
                calScoreText = calScore,
                calRoundTimerText = timerText,
                calPrimaryLabel = calPrimary,
                calSecondaryLabel = calSecondary,
                calStopOnDown = calTask == CalTask.TMAX_X_HOLDING || calTask == CalTask.TMAX_Y_HOLDING,
                calShowCancel = calTask != CalTask.IDLE,
                overlayPassThrough = overlayPassThrough,
                calOutlierPrompt = activeOutlier?.prompt,
                calCanFitNow = covA >= 6 && covB >= 6,
                activeCameraView = activeCameraView,
                prizeCamAReady = p?.prizeTapAx != null,
                prizeCamBReady = p?.prizeTapBx != null,
                modelFitted = p?.isModelFitted() == true,
                targetTxSec = targeting?.txSec,
                targetTySec = targeting?.tySec,
                targetBlockingError = targeting?.blockingError,
                targetWarning = targeting?.warning,
                roundPlayState = roundPlayState,
                playPrimaryLabel = playPrimary,
                playSecondaryLabel = playSecondary,
                canUndoCorrection = lastCorrectionTapIds.isNotEmpty(),
                coverageGridText = TargetMath.formatCoverageGrid(p?.coverageMask ?: 0),
                dotLagSec = p?.dotLagSec ?: 0.0,
                statusText = status
            )
        }
    }

    private fun buildPlayLabels(p: MachineProfile?, targeting: TargetingSolution?): Pair<String?, String?> {
        if (p == null) return null to null
        if (calTask == CalTask.AIM_SWITCH_TO_B) {
            return "CAM 2 READY" to "CANCEL"
        }
        return when (roundPlayState) {
            RoundPlayState.IDLE -> when {
                !p.isModelFitted() -> "GO TO CALIBRATE" to null
                p.prizeTapAx == null || p.prizeTapBx == null -> "MARK PRIZE (CAM 1 & 2)" to null
                targeting == null || !targeting.allowed -> "RE-AIM PRIZE" to null
                else -> "▶ TAP PLAY IN GAME" to "ALREADY AT GO (X)"
            }
            RoundPlayState.WAIT_GO -> {
                val tx = targeting?.txSec ?: 0.0
                val ty = targeting?.tySec ?: 0.0
                String.format(Locale.US, "▶ GO — MOVE X %.2fs → Z %.2fs", tx, ty) to "RESET"
            }
            RoundPlayState.HOLDING_X -> "MOVING X…" to null
            RoundPlayState.GAP_XZ -> "SWITCHING TO Z…" to null
            RoundPlayState.HOLDING_Z -> "MOVING Z → DROP…" to null
            RoundPlayState.SETTLING -> "SETTLING…" to "DRAG DOT NOW"
            RoundPlayState.DRAG_DOT_A -> "SAVE CAM 1 DOT" to if (lastCorrectionTapIds.isNotEmpty()) "UNDO LAST" else "SKIP FIX"
            RoundPlayState.SWITCH_DOT_B -> "CAM 2 READY" to "SKIP CAM 2"
            RoundPlayState.DRAG_DOT_B -> "SAVE CAM 2 DOT" to if (lastCorrectionTapIds.isNotEmpty()) "UNDO LAST" else "SKIP FIX"
        }
    }

    private fun formatScoreSummary(p: MachineProfile?): String? {
        if (p == null) return null
        val sigma = p.wobbleSigmaPx
        val score = p.calibrationScore
        return when {
            score != null && sigma != null ->
                String.format(Locale.US, "%.1f/10 ±%.0fpx", score, sigma)
            score != null ->
                String.format(Locale.US, "%.1f/10", score)
            sigma != null ->
                String.format(Locale.US, "±%.0fpx", sigma)
            else -> null
        }
    }

    private fun buildCalStepTitle(): String = when (calStepIndex) {
        1 -> "STEP 1/5 · PLACE PLAY/X/Z & CAM"
        2 -> "STEP 2/5 · SEE PRIZE IN BOTH CAMS"
        3 -> "STEP 3/5 · WALL LIMITS (Tmax)"
        4 -> "STEP 4/5 · CALIBRATION ROUNDS"
        else -> "STEP 5/5 · WOBBLE & FIT"
    }

    private fun buildCalTaskLabel(p: MachineProfile?): String? {
        if (calTask == CalTask.IDLE) {
            return when (calStepIndex) {
                1 -> if (editAnchorsMode) "Drag PLAY/X/Z & CAM onto game buttons"
                else if (p?.requiredAnchorsPlaced() == true) "Buttons placed! Proceed to Step 2"
                else "Place your 1 Action button (PLAY/X/Z)"
                2 -> {
                    val p1 = if (p?.prizeTapAx != null) "Cam1 ✓" else "Cam1 —"
                    val p2 = if (p?.prizeTapBx != null) "Cam2 ✓" else "Cam2 —"
                    val w = p?.prizeWidthPx?.let { "W=${it.roundToInt()}px" } ?: "W=—"
                    "Show prize from each camera ($p1 · $p2 · $w)"
                }
                3 -> {
                    val tx = p?.tmaxXSec?.let { "${ProfileRules.formatNumber(it)}s" } ?: "—"
                    val tz = p?.tmaxYSec?.let { "${ProfileRules.formatNumber(it)}s" } ?: "—"
                    "Wall limits: X=$tx · Z=$tz"
                }
                4 -> {
                    val done = (calRoundIndex).coerceAtMost(3)
                    "Run 3 quick X→Z rounds ($done/3 done)"
                }
                else -> {
                    val covA = profileTaps.count { !it.dropped && it.camera == CameraView.A }
                    val covB = profileTaps.count { !it.dropped && it.camera == CameraView.B }
                    if (covA < 6 || covB < 6) {
                        "Need >=6 taps/cam for Fit (Cam1:$covA/6, Cam2:$covB/6)"
                    } else {
                        val w = p?.wobbleSigmaPx?.let { "±${it.roundToInt()}px" } ?: "not run"
                        "Wobble: $w · Score: ${formatScoreSummary(p) ?: "—"}"
                    }
                }
            }
        }
        return when (calTask) {
            CalTask.PRIZE_CAM_A_LEFT -> "CAM 1: Tap LEFT edge of prize"
            CalTask.PRIZE_CAM_A_RIGHT -> "CAM 1: Tap RIGHT edge of prize"
            CalTask.PRIZE_SWITCH_TO_B -> "Flip to CAM 2 (Side view)"
            CalTask.PRIZE_CAM_B -> "CAM 2: Tap center of prize"
            CalTask.AIM_CAM_A -> "CAM 1: Tap prize"
            CalTask.AIM_SWITCH_TO_B -> "Flip to CAM 2"
            CalTask.AIM_CAM_B -> "CAM 2: Tap prize"
            CalTask.TMAX_X_WAIT_GO -> "1) Tap PLAY in game. 2) Tap [START X] (don't hold). 3) Tap [STOP] at wall."
            CalTask.TMAX_X_HOLDING -> "HOLDING X… tap [STOP AT WALL] when claw touches right wall"
            CalTask.TMAX_Y_WAIT_GO -> "Still in round? Tap [START Z]. New round? Tap [STEP X → Z]."
            CalTask.TMAX_Y_STEP_X_HOLDING -> "Stepping X briefly to enter Z…"
            CalTask.TMAX_Y_HOLDING -> "HOLDING Z… tap [STOP AT WALL] when claw touches back wall"
            CalTask.ROUND_WAIT_GO -> String.format(
                Locale.US, "Round %d/3 (X=%.1fs, Z=%.1fs): tap GO at X",
                calRoundIndex + 1, roundTxSec, roundTySec
            )
            CalTask.ROUND_HOLD_X -> String.format(Locale.US, "Holding X %.1fs (release → Z)…", roundTxSec)
            CalTask.ROUND_SETTLE_X -> "Settling after X… (tap claw next)"
            CalTask.ROUND_TAP_X_A -> "CAM 1: Tap claw feature"
            CalTask.ROUND_SWITCH_TO_B -> "Switching to CAM 2…"
            CalTask.ROUND_TAP_X_B -> "CAM 2: Tap claw feature"
            CalTask.ROUND_HOLD_Y -> String.format(Locale.US, "Holding Z %.1fs (release → drop)…", roundTySec)
            CalTask.ROUND_SETTLE_Y -> "Settling after drop…"
            CalTask.ROUND_TAP_Y_FIRST -> "CAM 2: Tap claw feature"
            CalTask.ROUND_SWITCH_AFTER_Y -> "Switching back to CAM 1…"
            CalTask.ROUND_TAP_Y_SECOND -> "CAM 1: Tap claw feature"
            CalTask.WOBBLE_WAIT_GO -> "Wobble ${wobbleSamplesPx.size + 1}/$wobbleTargetCount: tap GO at X"
            CalTask.WOBBLE_HOLD -> "Wobble holding ${p?.wobbleTestPressSec ?: 0.6}s…"
            CalTask.WOBBLE_SETTLE -> "Wobble settling…"
            CalTask.WOBBLE_TAP -> "CAM 1: Tap claw for wobble sample"
            CalTask.MEASURE_CLAW_WIDTH_LEFT -> "Tap LEFT edge of claw"
            CalTask.MEASURE_CLAW_WIDTH_RIGHT -> "Tap RIGHT edge of claw"
            CalTask.MEASURE_PRIZE_WIDTH_LEFT -> "Tap LEFT edge of prize"
            CalTask.MEASURE_PRIZE_WIDTH_RIGHT -> "Tap RIGHT edge of prize"
            CalTask.IDLE -> null
        }
    }

    private fun buildCalPrimaryLabel(p: MachineProfile?): String? {
        if (calTask == CalTask.IDLE) {
            return when (calStepIndex) {
                1 -> if (editAnchorsMode) "✓ LOCK BUTTONS"
                else if (p?.requiredAnchorsPlaced() == true) "NEXT: SEE PRIZE →"
                else "PLACE ACTION BUTTON"
                2 -> "🎯 MARK PRIZE (CAM 1 & 2)"
                3 -> if (p?.tmaxXSec == null) "▶ MEASURE X WALL" else "▶ MEASURE Z WALL"
                4 -> "▶ START ROUND ${(calRoundIndex % 3) + 1}"
                else -> {
                    val covA = profileTaps.count { !it.dropped && it.camera == CameraView.A }
                    val covB = profileTaps.count { !it.dropped && it.camera == CameraView.B }
                    when {
                        covA < 6 || covB < 6 -> "▶ DO ANOTHER ROUND"
                        p?.wobbleSigmaPx == null -> "▶ RUN WOBBLE (3×)"
                        else -> "✓ RUN FIT & PLAY"
                    }
                }
            }
        }
        return when (calTask) {
            CalTask.PRIZE_SWITCH_TO_B, CalTask.ROUND_SWITCH_TO_B -> "CAM 2 READY"
            CalTask.ROUND_SWITCH_AFTER_Y -> "CAM 1 READY"
            CalTask.TMAX_X_WAIT_GO -> "▶ START X HOLD"
            CalTask.TMAX_Y_WAIT_GO -> "▶ START Z HOLD"
            CalTask.TMAX_X_HOLDING, CalTask.TMAX_Y_HOLDING -> "■ STOP AT WALL"
            CalTask.ROUND_WAIT_GO, CalTask.WOBBLE_WAIT_GO -> "▶ GO (X READY)"
            CalTask.ROUND_SETTLE_X, CalTask.ROUND_SETTLE_Y, CalTask.WOBBLE_SETTLE -> "TAP NOW"
            else -> null
        }
    }

    private fun buildCalSecondaryLabel(p: MachineProfile?): String? {
        if (calTask == CalTask.IDLE) {
            return when (calStepIndex) {
                1 -> if (editAnchorsMode) null else if (p?.requiredAnchorsPlaced() == true) "EDIT PINS" else null
                2 -> if (p?.prizeTapAx != null && p.prizeTapBx != null) "NEXT: WALLS →" else null
                3 -> if (p?.tmaxXSec != null && p.tmaxYSec != null) "NEXT: ROUNDS →" else if (p?.tmaxXSec != null) "RE-DO X WALL" else null
                4 -> "NEXT: FIT →"
                else -> "RE-RUN WOBBLE"
            }
        }
        return when (calTask) {
            CalTask.TMAX_X_WAIT_GO, CalTask.ROUND_WAIT_GO, CalTask.WOBBLE_WAIT_GO -> "TAP PLAY FIRST"
            CalTask.TMAX_Y_WAIT_GO -> "▶ STEP X → Z"
            CalTask.PRIZE_CAM_A_LEFT, CalTask.PRIZE_CAM_A_RIGHT, CalTask.PRIZE_CAM_B,
            CalTask.AIM_CAM_A, CalTask.AIM_CAM_B -> if (overlayPassThrough) null else "✋ TOUCH GAME"
            else -> null
        }
    }

    private fun buildRoundTimerText(p: MachineProfile?): String? {
        val holdStart = stepHoldStartNanos
        if (holdStart != null) {
            val sec = (SystemClock.elapsedRealtimeNanos() - holdStart) / 1_000_000_000.0
            return String.format(Locale.US, "Hold: %.1fs", sec)
        }
        val goStart = roundGoNanos ?: return null
        val limit = p?.roundTimerSec ?: 30.0
        val elapsed = (SystemClock.elapsedRealtimeNanos() - goStart) / 1_000_000_000.0
        val rem = (limit - elapsed).coerceAtLeast(0.0)
        return String.format(Locale.US, "Round: %.1fs", rem)
    }

    // ---------- Settings & Sizing ----------

    private fun applySettings(s: HudSettings) {
        val view = hud ?: return
        view.applyStyle(s.opacityPercent, s.sizeOption, s.minimised)

        val sizeOptionChanged = lastAppliedSizeOption != null && lastAppliedSizeOption != s.sizeOption
        lastAppliedSizeOption = s.sizeOption
        val sizeIndex = s.sizeOption.coerceIn(0, 2)
        val expandedW = if (s.widthPx > 0 && !sizeOptionChanged) s.widthPx else dp(HudTheme.SIZE_WIDTH_DP[sizeIndex])
        hudParams.width = if (s.minimised) dp(HudTheme.BUBBLE_DP) else expandedW
        hudParams.height = if (s.minimised) dp(HudTheme.BUBBLE_DP) else WindowManager.LayoutParams.WRAP_CONTENT

        val posChanged = s.posX != lastAppliedPosX || s.posY != lastAppliedPosY
        val minChanged = s.minimised != lastAppliedMinimised
        if (s.posX >= 0 && s.posY >= 0 && (posChanged || minChanged || sizeOptionChanged)) {
            hudParams.x = s.posX
            hudParams.y = s.posY
        }
        lastAppliedPosX = s.posX
        lastAppliedPosY = s.posY
        lastAppliedMinimised = s.minimised

        keepInsideScreen()
        runCatching { windowManager.updateViewLayout(view, hudParams) }
    }

    // ---------- HudView.Listener ----------

    override fun onGestureStart() {
        startX = hudParams.x
        startY = hudParams.y
        startW = hudParams.width
    }

    override fun onDrag(totalDx: Int, totalDy: Int) {
        val view = hud ?: return
        hudParams.x = startX + totalDx
        hudParams.y = startY + totalDy
        keepInsideScreen()
        windowManager.updateViewLayout(view, hudParams)
    }

    override fun onResize(totalDx: Int, totalDy: Int) {
        val view = hud ?: return
        val screen = screenSize()
        hudParams.width = (startW + totalDx).coerceIn(dp(HudTheme.MIN_WIDTH_DP), screen.x)
        keepInsideScreen()
        windowManager.updateViewLayout(view, hudParams)
    }

    override fun onGestureEnd() {
        val s = latestSettings
        val w = if (s.minimised) s.widthPx else hudParams.width
        serviceScope.launch { store.savePlacement(hudParams.x, hudParams.y, w, s.heightPx) }
    }

    override fun onMinimise() {
        serviceScope.launch { store.setMinimised(true) }
    }

    override fun onExpand() {
        serviceScope.launch { store.setMinimised(false) }
    }

    override fun onSelectPanelMode(mode: HudPanelMode) {
        if (editAnchorsMode) {
            editAnchorsMode = false
        }
        if (calTask != CalTask.IDLE) resetCalTask()
        overlayPassThrough = false
        panelMode = mode
        if (mode == HudPanelMode.CALIBRATE) {
            activeProfile?.let { syncInitialWizardStep(it) }
        }
        publishHudAndOverlayState()
    }

    override fun onToggleEditAnchors() {
        if (calTask != CalTask.IDLE) resetCalTask()
        overlayPassThrough = false
        editAnchorsMode = !editAnchorsMode
        if (editAnchorsMode) {
            anchorsVisible = true
        }
        publishHudAndOverlayState()
    }

    override fun onToggleMarksVisible() {
        if (editAnchorsMode) {
            toast("Tap LOCK first to hide pins.")
            return
        }
        anchorsVisible = !anchorsVisible
        publishHudAndOverlayState()
    }

    override fun onTestPressAnchor(anchor: ButtonAnchor) {
        if (editAnchorsMode) {
            toast("Tap LOCK before running a press.")
            return
        }
        val profile = activeProfile ?: return
        val point = profile.anchorPoint(anchor)
        if (point == null) {
            toast("${anchor.displayName} is not placed yet.")
            return
        }
        val durationMs = PressMath.secondsToMillis(profile.pressTestHoldSec)
        val started = PressEngine.press(
            context = this,
            anchor = anchor,
            point = point,
            durationMs = durationMs,
            targetToleranceMs = profile.pressAccuracyTargetMs
        ) { record ->
            handler.post {
                if (record.withinTarget) SoundFx.play(SoundFx.Effect.CONFIRM)
                else SoundFx.play(SoundFx.Effect.BACK)
            }
        }
        if (!started && !PressEngine.isServiceReady()) {
            toast("Enable Accessibility Service first.")
        }
    }

    // ---------- Calibration Wizard Actions ----------

    override fun onCalJumpStep(stepIndex: Int) {
        if (calTask != CalTask.IDLE) resetCalTask()
        overlayPassThrough = false
        editAnchorsMode = false
        calStepIndex = stepIndex.coerceIn(1, 5)
        if (calStepIndex == 5) {
            val p = activeProfile
            val covA = profileTaps.count { !it.dropped && it.camera == CameraView.A }
            val covB = profileTaps.count { !it.dropped && it.camera == CameraView.B }
            if (p != null && covA >= 6 && covB >= 6) {
                reviewedOutlierTapIds.clear()
                activeOutlier = null
                runFitAndSave(p)
            }
        }
        publishHudAndOverlayState()
    }

    override fun onCalPrimaryAction() {
        if (expireTimedRoundIfNeeded()) return
        val p = activeProfile ?: return

        if (calTask == CalTask.IDLE) {
            when (calStepIndex) {
                1 -> {
                    if (editAnchorsMode) {
                        editAnchorsMode = false
                        if (p.requiredAnchorsPlaced()) calStepIndex = 2
                    } else if (p.requiredAnchorsPlaced()) {
                        calStepIndex = 2
                    } else {
                        editAnchorsMode = true
                        anchorsVisible = true
                    }
                    publishHudAndOverlayState()
                }
                2 -> startMarkPrizeInBothCameras(p, isCalibrationStep = true)
                3 -> startStep3WallLimits(p, forceX = p.tmaxXSec == null)
                4 -> startCalibrationRound(p)
                5 -> {
                    val covA = profileTaps.count { !it.dropped && it.camera == CameraView.A }
                    val covB = profileTaps.count { !it.dropped && it.camera == CameraView.B }
                    if (covA < 6 || covB < 6) {
                        calStepIndex = 4
                        startCalibrationRound(p)
                    } else if (p.wobbleSigmaPx == null) {
                        startWobbleFlow(p)
                    } else {
                        reviewedOutlierTapIds.clear()
                        activeOutlier = null
                        runFitAndSave(p, switchToPlayWhenDone = true)
                    }
                }
            }
            return
        }

        when (calTask) {
            CalTask.TMAX_X_WAIT_GO -> startTmaxXHold(p)
            CalTask.TMAX_Y_WAIT_GO -> startTmaxYHold(p, stepXFirst = false)
            CalTask.TMAX_X_HOLDING, CalTask.TMAX_Y_HOLDING -> onCalStopWallHold()
            CalTask.PRIZE_SWITCH_TO_B -> {
                pendingTaskRunnable?.let { handler.removeCallbacks(it) }
                activeCameraView = CameraView.B
                calTask = CalTask.PRIZE_CAM_B
                publishHudAndOverlayState()
            }
            CalTask.ROUND_WAIT_GO -> startRoundAfterGo(p)
            CalTask.ROUND_SWITCH_TO_B -> {
                pendingTaskRunnable?.let { handler.removeCallbacks(it) }
                activeCameraView = CameraView.B
                calTask = CalTask.ROUND_TAP_X_B
                publishHudAndOverlayState()
            }
            CalTask.ROUND_SWITCH_AFTER_Y -> {
                pendingTaskRunnable?.let { handler.removeCallbacks(it) }
                activeCameraView = CameraView.A
                calTask = CalTask.ROUND_TAP_Y_SECOND
                publishHudAndOverlayState()
            }
            CalTask.WOBBLE_WAIT_GO -> startWobbleAfterGo(p)
            CalTask.ROUND_SETTLE_X -> advanceImmediatelyFromSettle(CalTask.ROUND_TAP_X_A)
            CalTask.ROUND_SETTLE_Y -> advanceImmediatelyFromSettle(CalTask.ROUND_TAP_Y_FIRST)
            CalTask.WOBBLE_SETTLE -> advanceImmediatelyFromSettle(CalTask.WOBBLE_TAP)
            else -> Unit
        }
    }

    override fun onCalSecondaryAction() {
        val p = activeProfile ?: return
        if (calTask == CalTask.IDLE) {
            when (calStepIndex) {
                1 -> {
                    editAnchorsMode = !editAnchorsMode
                    if (editAnchorsMode) anchorsVisible = true
                }
                2 -> calStepIndex = 3
                3 -> if (p.tmaxXSec != null && p.tmaxYSec != null) calStepIndex = 4 else startStep3WallLimits(p, forceX = true)
                4 -> calStepIndex = 5
                5 -> startWobbleFlow(p)
            }
            publishHudAndOverlayState()
            return
        }

        when (calTask) {
            CalTask.TMAX_X_WAIT_GO, CalTask.ROUND_WAIT_GO, CalTask.WOBBLE_WAIT_GO -> pressPlayButtonOnce(p)
            CalTask.TMAX_Y_WAIT_GO -> startTmaxYHold(p, stepXFirst = true)
            CalTask.PRIZE_CAM_A_LEFT, CalTask.PRIZE_CAM_A_RIGHT, CalTask.PRIZE_CAM_B,
            CalTask.AIM_CAM_A, CalTask.AIM_CAM_B -> {
                overlayPassThrough = true
                toast("Tap game freely — tap BACK TO TAP on HUD when ready")
                publishHudAndOverlayState()
            }
            else -> Unit
        }
    }

    override fun onCalStopWallHold() {
        if ((calTask == CalTask.TMAX_X_HOLDING || calTask == CalTask.TMAX_Y_HOLDING) && pendingTaskRunnable != null) {
            resetCalTask("Hold stopped before starting")
            return
        }
        val safeX = hudParams.x + (hudParams.width.coerceAtLeast(dp(120)) / 2f)
        val safeY = hudParams.y + dp(18).toFloat()
        PressEngine.stopContinuousHold(safeX, safeY)
    }

    override fun onResumeTapCatch() {
        overlayPassThrough = false
        publishHudAndOverlayState()
    }

    private fun handleQuickFlipCamera() {
        val p = activeProfile ?: return
        val camPoint = p.anchorPoint(ButtonAnchor.CAMERA_SWITCH)
        if (camPoint != null && PressEngine.isServiceReady()) {
            PressEngine.press(this, ButtonAnchor.CAMERA_SWITCH, camPoint, CAM_TAP_MS, p.pressAccuracyTargetMs) {
                handler.post {
                    activeCameraView = if (activeCameraView == CameraView.A) CameraView.B else CameraView.A
                    toast("Camera flipped!")
                    publishHudAndOverlayState()
                }
            }
        } else {
            overlayPassThrough = true
            toast("CAM pin not placed — tap game camera button, then BACK TO TAP")
            publishHudAndOverlayState()
        }
    }

    override fun onCalOutlierDecision(drop: Boolean) {
        val outlier = activeOutlier ?: return
        val p = activeProfile ?: return
        activeOutlier = null
        if (drop) {
            DebugLogStore.info(this, "CAL_OUTLIER", "drop tapId=${outlier.tapId}")
            serviceScope.launch {
                Profiles.get(this@OverlayService).setTapDropped(outlier.tapId, true)
                reviewedOutlierTapIds += outlier.tapId
                runFitAndSave(p)
            }
        } else {
            DebugLogStore.info(this, "CAL_OUTLIER", "keep tapId=${outlier.tapId}")
            reviewedOutlierTapIds += outlier.tapId
            runFitAndSave(p)
        }
    }

    override fun onCalCancelTask() {
        onCalStopWallHold()
        if (calTask != CalTask.IDLE) {
            resetCalTask("STOPPED")
        } else {
            overlayPassThrough = false
            panelMode = HudPanelMode.COMPACT
            publishHudAndOverlayState()
        }
    }

    // ---------- Aim & Play Actions ----------

    override fun onPlayPrimaryAction() {
        val p = activeProfile ?: return
        if (calTask == CalTask.AIM_SWITCH_TO_B) {
            pendingTaskRunnable?.let { handler.removeCallbacks(it) }
            activeCameraView = CameraView.B
            calTask = CalTask.AIM_CAM_B
            publishHudAndOverlayState()
            return
        }
        when (roundPlayState) {
            RoundPlayState.IDLE -> {
                if (!p.isModelFitted()) {
                    panelMode = HudPanelMode.CALIBRATE
                    syncInitialWizardStep(p)
                    publishHudAndOverlayState()
                    return
                }
                val sol = TargetMath.solveTargeting(p, profileTaps)
                if (p.prizeTapAx == null || p.prizeTapBx == null || !sol.allowed) {
                    startMarkPrizeInBothCameras(p, isCalibrationStep = false)
                    return
                }
                if (!ensureReadyForAutoPress(p)) return
                pressPlayButtonOnce(p) {
                    roundPlayState = RoundPlayState.WAIT_GO
                    publishHudAndOverlayState()
                }
            }
            RoundPlayState.WAIT_GO -> executeTargetedMove(p)
            RoundPlayState.SETTLING -> {
                pendingTaskRunnable?.let { handler.removeCallbacks(it) }
                enterDragDotForCamera(CameraView.A)
            }
            RoundPlayState.DRAG_DOT_A -> saveDragDotFix()
            RoundPlayState.SWITCH_DOT_B -> {
                pendingTaskRunnable?.let { handler.removeCallbacks(it) }
                enterDragDotForCamera(CameraView.B)
            }
            RoundPlayState.DRAG_DOT_B -> saveDragDotFix()
            else -> Unit
        }
    }

    override fun onPlaySecondaryAction() {
        val p = activeProfile ?: return
        if (calTask == CalTask.AIM_SWITCH_TO_B) {
            resetCalTask()
            return
        }
        when (roundPlayState) {
            RoundPlayState.IDLE -> {
                if (p.isModelFitted() && p.prizeTapAx != null && p.prizeTapBx != null) {
                    roundPlayState = RoundPlayState.WAIT_GO
                    publishHudAndOverlayState()
                }
            }
            RoundPlayState.WAIT_GO -> {
                roundPlayState = RoundPlayState.IDLE
                publishHudAndOverlayState()
            }
            RoundPlayState.SETTLING -> {
                pendingTaskRunnable?.let { handler.removeCallbacks(it) }
                enterDragDotForCamera(CameraView.A)
            }
            RoundPlayState.DRAG_DOT_A, RoundPlayState.DRAG_DOT_B -> {
                if (lastCorrectionTapIds.isNotEmpty()) undoLastCorrection()
                else advanceAfterDragDot(saved = false)
            }
            RoundPlayState.SWITCH_DOT_B -> {
                roundPlayState = RoundPlayState.IDLE
                publishHudAndOverlayState()
            }
            else -> Unit
        }
    }

    override fun onReAimPrize() {
        val p = activeProfile ?: return
        startMarkPrizeInBothCameras(p, isCalibrationStep = false)
    }

    override fun onToggleActiveCamera() {
        activeCameraView = if (activeCameraView == CameraView.A) CameraView.B else CameraView.A
        publishHudAndOverlayState()
    }

    override fun onDotLagChanged(lagSec: Double) {
        val p = activeProfile ?: return
        val clamped = lagSec.coerceIn(0.0, 2.0)
        serviceScope.launch {
            val updated = p.copy(dotLagSec = clamped)
            if (Profiles.get(this@OverlayService).update(updated) is ProfileResult.Ok) {
                activeProfile = updated
            }
            publishHudAndOverlayState()
        }
    }

    // ---------- Calibration Step Helpers ----------

    private fun startMarkPrizeInBothCameras(p: MachineProfile, isCalibrationStep: Boolean) {
        resetCalTask()
        activeCameraView = CameraView.A
        widthFirstEdgeU = null
        prizeFirstEdgeY = null
        calTask = if (isCalibrationStep || p.prizeWidthPx == null) {
            CalTask.PRIZE_CAM_A_LEFT
        } else {
            CalTask.AIM_CAM_A
        }
        publishHudAndOverlayState()
    }

    private fun startStep3WallLimits(p: MachineProfile, forceX: Boolean) {
        if (!ensureReadyForAutoPress(p)) return
        resetCalTask()
        calTask = if (forceX || p.tmaxXSec == null) CalTask.TMAX_X_WAIT_GO else CalTask.TMAX_Y_WAIT_GO
        publishHudAndOverlayState()
    }

    private fun startCalibrationRound(p: MachineProfile) {
        if (!ensureReadyForAutoPress(p)) return
        resetCalTask()
        val pairs = CalibrationSchedule.buildPairs(p)
        val pair = pairs[calRoundIndex % pairs.size]
        roundTxSec = pair.first
        roundTySec = pair.second
        activeRoundId = System.currentTimeMillis()
        roundSxSec = 0.0
        roundSySec = 0.0
        roundNx = 0
        roundNy = 0
        activeCameraView = CameraView.A
        calTask = CalTask.ROUND_WAIT_GO
        publishHudAndOverlayState()
    }

    private fun startWobbleFlow(p: MachineProfile) {
        if (!ensureReadyForAutoPress(p)) return
        resetCalTask()
        wobbleSamplesPx.clear()
        wobbleTargetCount = p.wobbleTestCount
        activeCameraView = CameraView.A
        calTask = CalTask.WOBBLE_WAIT_GO
        publishHudAndOverlayState()
    }

    private fun pressPlayButtonOnce(p: MachineProfile, onDone: (() -> Unit)? = null) {
        val playAnchor = p.anchorPoint(ButtonAnchor.PLAY)
        if (playAnchor == null) {
            toast("Place the PLAY/X/Z button first.")
            return
        }
        PressEngine.press(this, ButtonAnchor.PLAY, playAnchor, PLAY_TAP_MS, p.pressAccuracyTargetMs) { rec ->
            handler.post {
                if (rec.cancelled || rec.failureReason != null) {
                    toast("Failed to press Play")
                } else {
                    SoundFx.play(SoundFx.Effect.NEXT)
                    onDone?.invoke()
                }
            }
        }
    }

    private fun switchToCamera(target: CameraView, p: MachineProfile, nextTask: CalTask) {
        activeCameraView = target
        val camPoint = p.anchorPoint(ButtonAnchor.CAMERA_SWITCH)
        val waitTask = when {
            nextTask == CalTask.PRIZE_CAM_B -> CalTask.PRIZE_SWITCH_TO_B
            nextTask == CalTask.AIM_CAM_B -> CalTask.AIM_SWITCH_TO_B
            nextTask == CalTask.ROUND_TAP_X_B -> CalTask.ROUND_SWITCH_TO_B
            nextTask == CalTask.ROUND_TAP_Y_SECOND -> CalTask.ROUND_SWITCH_AFTER_Y
            else -> nextTask
        }
        if (camPoint != null && PressEngine.isServiceReady()) {
            calTask = waitTask
            publishHudAndOverlayState()
            PressEngine.press(this, ButtonAnchor.CAMERA_SWITCH, camPoint, CAM_TAP_MS, p.pressAccuracyTargetMs) { rec ->
                handler.post {
                    if (rec.cancelled || rec.failureReason != null) {
                        publishHudAndOverlayState()
                        return@post
                    }
                    scheduleAfter(PressMath.secondsToMillis(p.cameraSwitchWaitSec)) {
                        if (calTask == waitTask) {
                            calTask = nextTask
                            SoundFx.play(SoundFx.Effect.NEXT)
                            publishHudAndOverlayState()
                        }
                    }
                }
            }
        } else {
            calTask = waitTask
            publishHudAndOverlayState()
        }
    }

    private fun startTmaxXHold(p: MachineProfile) {
        val anchor = CalibrationSchedule.xAnchor(p) ?: return toast("Place PLAY/X/Z button first.")
        val point = p.anchorPoint(anchor) ?: return
        calTask = CalTask.TMAX_X_HOLDING
        stepHoldStartNanos = SystemClock.elapsedRealtimeNanos()
        handler.post(roundTimerTick)
        publishHudAndOverlayState()

        // Slight delay ensures physical finger lift completes before Accessibility hold starts.
        scheduleAfter(80L) {
            if (calTask != CalTask.TMAX_X_HOLDING) return@scheduleAfter
            stepHoldStartNanos = SystemClock.elapsedRealtimeNanos()
            val started = PressEngine.startContinuousHold(this, anchor, point) { elapsedSec, cancelled ->
                handler.post {
                    stepHoldStartNanos = null
                    if (cancelled && elapsedSec < 0.35) {
                        resetCalTask("Hold didn't start — tap START X (don't hold finger down)")
                        return@post
                    }
                    val tmax = FitMath.computeTmax(elapsedSec, p.humanStopReactionSec)
                    if (tmax == null) {
                        resetCalTask("Hold too short (${String.format(Locale.US, "%.2fs", elapsedSec)}) — wait until wall")
                        return@post
                    }
                    serviceScope.launch {
                        val repo = Profiles.get(this@OverlayService)
                        val updated = (activeProfile ?: p).copy(tmaxXSec = tmax)
                        if (repo.update(updated) is ProfileResult.Ok) activeProfile = updated
                        DebugLogStore.info(
                            this@OverlayService, "TMAX_X",
                            String.format(Locale.US, "elapsed=%.3fs Tmax_x=%.3fs", elapsedSec, tmax)
                        )
                        calTask = if (updated.tmaxYSec == null) CalTask.TMAX_Y_WAIT_GO else {
                            calStepIndex = 4
                            CalTask.IDLE
                        }
                        SoundFx.play(SoundFx.Effect.SPARKLE)
                        toast(String.format(Locale.US, "X Wall Tmax = %.2fs", tmax))
                        publishHudAndOverlayState()
                    }
                }
            }
            if (!started) resetCalTask("FAILED TO START HOLD")
        }
    }

    private fun startTmaxYHold(p: MachineProfile, stepXFirst: Boolean) {
        val xAnchor = CalibrationSchedule.xAnchor(p) ?: return toast("Place PLAY/X/Z button first.")
        val xPoint = p.anchorPoint(xAnchor) ?: return
        val yAnchor = CalibrationSchedule.yAnchor(p) ?: return toast("Place PLAY/X/Z button first.")
        val yPoint = p.anchorPoint(yAnchor) ?: return

        if (!stepXFirst) {
            beginContinuousZHold(p, yAnchor, yPoint)
            return
        }

        calTask = CalTask.TMAX_Y_STEP_X_HOLDING
        publishHudAndOverlayState()

        val stepXMs = PressMath.secondsToMillis(TMAX_STEP_X_SEC)
        val ok = PressEngine.press(this, xAnchor, xPoint, stepXMs, p.pressAccuracyTargetMs) { rec ->
            handler.post axisStepCallback@{
                if (rec.cancelled || rec.failureReason != null) {
                    resetCalTask("Tmax Z X-STEP FAILED")
                    return@axisStepCallback
                }
                scheduleAfter(PressMath.secondsToMillis(p.axisGapSec)) {
                    val latest = activeProfile ?: p
                    beginContinuousZHold(latest, yAnchor, yPoint)
                }
            }
        }
        if (!ok) resetCalTask("ACCESSIBILITY NOT READY")
    }

    private fun beginContinuousZHold(p: MachineProfile, yAnchor: ButtonAnchor, yPoint: AnchorPoint) {
        calTask = CalTask.TMAX_Y_HOLDING
        stepHoldStartNanos = SystemClock.elapsedRealtimeNanos()
        handler.post(roundTimerTick)
        publishHudAndOverlayState()

        scheduleAfter(80L) {
            if (calTask != CalTask.TMAX_Y_HOLDING) return@scheduleAfter
            stepHoldStartNanos = SystemClock.elapsedRealtimeNanos()
            val startedZ = PressEngine.startContinuousHold(this, yAnchor, yPoint) { elapsedSec, cancelled ->
                handler.post zHoldCallback@{
                    stepHoldStartNanos = null
                    if (cancelled && elapsedSec < 0.35) {
                        resetCalTask("Hold didn't start — tap START Z (don't hold finger down)")
                        return@zHoldCallback
                    }
                    val tmax = FitMath.computeTmax(elapsedSec, p.humanStopReactionSec)
                    if (tmax == null) {
                        resetCalTask("Hold too short (${String.format(Locale.US, "%.2fs", elapsedSec)}) — wait until wall")
                        return@zHoldCallback
                    }
                    serviceScope.launch {
                        val repo = Profiles.get(this@OverlayService)
                        val updated = (activeProfile ?: p).copy(tmaxYSec = tmax)
                        if (repo.update(updated) is ProfileResult.Ok) activeProfile = updated
                        DebugLogStore.info(
                            this@OverlayService, "TMAX_Z",
                            String.format(Locale.US, "elapsed=%.3fs Tmax_z=%.3fs", elapsedSec, tmax)
                        )
                        calTask = CalTask.IDLE
                        calStepIndex = 4
                        SoundFx.play(SoundFx.Effect.SPARKLE)
                        toast(String.format(Locale.US, "Z Wall Tmax = %.2fs", tmax))
                        publishHudAndOverlayState()
                    }
                }
            }
            if (!startedZ) resetCalTask("FAILED TO START Z HOLD")
        }
    }

    private fun startRoundAfterGo(p: MachineProfile) {
        val xAnchor = CalibrationSchedule.xAnchor(p) ?: return toast("Place PLAY/X/Z button first.")
        val xPoint = p.anchorPoint(xAnchor) ?: return

        roundGoNanos = SystemClock.elapsedRealtimeNanos()
        handler.post(roundTimerTick)
        roundSxSec = 0.0
        roundSySec = 0.0
        roundNx = 0
        roundNy = 0
        calTask = CalTask.ROUND_HOLD_X
        if (!canStartTimedHold(roundTxSec)) return
        publishHudAndOverlayState()

        val txMs = PressMath.secondsToMillis(roundTxSec)
        val ok = PressEngine.press(this, xAnchor, xPoint, txMs, p.pressAccuracyTargetMs) { rec ->
            handler.post {
                if (calTask != CalTask.ROUND_HOLD_X || roundGoNanos == null) return@post
                if (rec.cancelled || rec.failureReason != null) {
                    resetCalTask("X HOLD FAILED")
                    return@post
                }
                val measuredTx = rec.measuredMs / 1_000.0
                roundTxSec = measuredTx
                roundSxSec += measuredTx
                roundNx += 1
                calTask = CalTask.ROUND_SETTLE_X
                publishHudAndOverlayState()
                scheduleAfter(PressMath.secondsToMillis(p.waitBeforeTapSec)) {
                    activeCameraView = CameraView.A
                    calTask = CalTask.ROUND_TAP_X_A
                    SoundFx.play(SoundFx.Effect.NEXT)
                    publishHudAndOverlayState()
                }
            }
        }
        if (!ok) resetCalTask("PRESS X FAILED")
    }

    private fun startWobbleAfterGo(p: MachineProfile) {
        val xAnchor = CalibrationSchedule.xAnchor(p) ?: return toast("Place PLAY/X/Z button first.")
        val xPoint = p.anchorPoint(xAnchor) ?: return

        roundGoNanos = SystemClock.elapsedRealtimeNanos()
        handler.post(roundTimerTick)
        calTask = CalTask.WOBBLE_HOLD
        if (!canStartTimedHold(p.wobbleTestPressSec)) return
        publishHudAndOverlayState()

        val holdMs = PressMath.secondsToMillis(p.wobbleTestPressSec)
        val ok = PressEngine.press(this, xAnchor, xPoint, holdMs, p.pressAccuracyTargetMs) { rec ->
            handler.post {
                if (calTask != CalTask.WOBBLE_HOLD || roundGoNanos == null) return@post
                if (rec.cancelled || rec.failureReason != null) {
                    resetCalTask("WOBBLE HOLD FAILED")
                    return@post
                }
                calTask = CalTask.WOBBLE_SETTLE
                publishHudAndOverlayState()
                scheduleAfter(PressMath.secondsToMillis(p.waitBeforeTapSec)) {
                    activeCameraView = CameraView.A
                    calTask = CalTask.WOBBLE_TAP
                    SoundFx.play(SoundFx.Effect.NEXT)
                    publishHudAndOverlayState()
                }
            }
        }
        if (!ok) resetCalTask("WOBBLE FAILED")
    }

    private fun advanceImmediatelyFromSettle(next: CalTask) {
        pendingTaskRunnable?.let { handler.removeCallbacks(it) }
        pendingTaskRunnable = null
        calTask = next
        publishHudAndOverlayState()
    }

    private fun handleCalibrationScreenTap(rawX: Float, rawY: Float, mode: TapTargetMode) {
        if (expireTimedRoundIfNeeded()) return
        val p = activeProfile ?: return
        val nowMs = System.currentTimeMillis()
        when (calTask) {
            CalTask.PRIZE_CAM_A_LEFT -> {
                widthFirstEdgeU = rawX.toDouble()
                prizeFirstEdgeY = rawY
                calTask = CalTask.PRIZE_CAM_A_RIGHT
                publishHudAndOverlayState()
            }
            CalTask.PRIZE_CAM_A_RIGHT -> {
                val first = widthFirstEdgeU ?: return
                val widthPx = abs(rawX.toDouble() - first)
                if (widthPx <= 4.0) {
                    toast("Tap both left and right edges of the prize.")
                    return
                }
                val centerX = (first + rawX.toDouble()) / 2.0
                val centerY = ((prizeFirstEdgeY ?: rawY) + rawY) / 2f
                widthFirstEdgeU = null
                prizeFirstEdgeY = null
                serviceScope.launch {
                    val updated = (activeProfile ?: p).copy(
                        prizeTapAx = centerX,
                        prizeTapAy = centerY,
                        prizeWidthPx = widthPx
                    )
                    if (Profiles.get(this@OverlayService).update(updated) is ProfileResult.Ok) activeProfile = updated
                    switchToCamera(CameraView.B, updated, CalTask.PRIZE_CAM_B)
                }
            }
            CalTask.PRIZE_CAM_B -> {
                serviceScope.launch {
                    val updated = (activeProfile ?: p).copy(
                        prizeTapBx = rawX.toDouble(),
                        prizeTapBy = rawY
                    )
                    if (Profiles.get(this@OverlayService).update(updated) is ProfileResult.Ok) activeProfile = updated
                    DebugLogStore.info(
                        this@OverlayService, "PRIZE_MARKED",
                        String.format(Locale.US, "PA=%.1f PB=%.1f W=%.1f", updated.prizeTapAx ?: 0.0, rawX, updated.prizeWidthPx ?: 0.0)
                    )
                    SoundFx.play(SoundFx.Effect.SPARKLE)
                    calTask = CalTask.IDLE
                    calStepIndex = if (updated.tmaxXSec == null || updated.tmaxYSec == null) 3 else 4
                    switchToCameraIfNeededBackToA(updated)
                    toast("Prize marked on both cameras!")
                    publishHudAndOverlayState()
                }
            }
            CalTask.AIM_CAM_A -> {
                serviceScope.launch {
                    val updated = (activeProfile ?: p).copy(
                        prizeTapAx = rawX.toDouble(),
                        prizeTapAy = rawY
                    )
                    if (Profiles.get(this@OverlayService).update(updated) is ProfileResult.Ok) activeProfile = updated
                    switchToCamera(CameraView.B, updated, CalTask.AIM_CAM_B)
                }
            }
            CalTask.AIM_CAM_B -> {
                serviceScope.launch {
                    val updated = (activeProfile ?: p).copy(
                        prizeTapBx = rawX.toDouble(),
                        prizeTapBy = rawY
                    )
                    if (Profiles.get(this@OverlayService).update(updated) is ProfileResult.Ok) activeProfile = updated
                    calTask = CalTask.IDLE
                    panelMode = HudPanelMode.AIM_PLAY
                    roundPlayState = RoundPlayState.IDLE
                    SoundFx.play(SoundFx.Effect.SPARKLE)
                    switchToCameraIfNeededBackToA(updated)
                    publishHudAndOverlayState()
                }
            }
            CalTask.MEASURE_CLAW_WIDTH_LEFT -> {
                widthFirstEdgeU = rawX.toDouble()
                calTask = CalTask.MEASURE_CLAW_WIDTH_RIGHT
                publishHudAndOverlayState()
            }
            CalTask.MEASURE_CLAW_WIDTH_RIGHT -> {
                val first = widthFirstEdgeU ?: return
                val widthPx = abs(rawX.toDouble() - first)
                if (widthPx <= 2.0) {
                    toast("Edges too close — tap both sides of the claw.")
                    return
                }
                widthFirstEdgeU = null
                serviceScope.launch {
                    val updated = (activeProfile ?: p).copy(clawWidthPx = widthPx)
                    if (Profiles.get(this@OverlayService).update(updated) is ProfileResult.Ok) activeProfile = updated
                    DebugLogStore.info(this@OverlayService, "CLAW_WIDTH", String.format(Locale.US, "W_claw=%.1fpx", widthPx))
                    val resume = resumeTapTaskAfterRuler
                    resumeTapTaskAfterRuler = null
                    if (resume != null) {
                        calTask = resume
                        toast("Claw width saved (${widthPx.roundToInt()}px) — now tap edge")
                        publishHudAndOverlayState()
                    } else {
                        resetCalTask("CLAW WIDTH SAVED (${widthPx.roundToInt()}px)")
                    }
                }
            }
            CalTask.MEASURE_PRIZE_WIDTH_LEFT -> {
                widthFirstEdgeU = rawX.toDouble()
                calTask = CalTask.MEASURE_PRIZE_WIDTH_RIGHT
                publishHudAndOverlayState()
            }
            CalTask.MEASURE_PRIZE_WIDTH_RIGHT -> {
                val first = widthFirstEdgeU ?: return
                val widthPx = abs(rawX.toDouble() - first)
                if (widthPx <= 2.0) {
                    toast("Edges too close — tap both sides of the prize.")
                    return
                }
                widthFirstEdgeU = null
                serviceScope.launch {
                    val updated = (activeProfile ?: p).copy(prizeWidthPx = widthPx)
                    if (Profiles.get(this@OverlayService).update(updated) is ProfileResult.Ok) activeProfile = updated
                    resetCalTask("PRIZE WIDTH SAVED (${widthPx.roundToInt()}px)")
                }
            }
            CalTask.ROUND_TAP_X_A, CalTask.ROUND_TAP_X_B,
            CalTask.ROUND_TAP_Y_FIRST, CalTask.ROUND_TAP_Y_SECOND -> {
                val u = FitMath.applyEdgeRuler(rawX.toDouble(), mode, p.clawWidthPx)
                if (u == null) {
                    resumeTapTaskAfterRuler = calTask
                    widthFirstEdgeU = null
                    calTask = CalTask.MEASURE_CLAW_WIDTH_LEFT
                    toast("Quick 2-tap Claw Ruler first so edge mode knows claw width")
                    publishHudAndOverlayState()
                    return
                }
                val cam = if (calTask == CalTask.ROUND_TAP_X_A || calTask == CalTask.ROUND_TAP_Y_SECOND) {
                    CameraView.A
                } else CameraView.B
                val row = CalibrationTapRow(
                    profileId = p.id,
                    camera = cam,
                    sxSec = roundSxSec,
                    nxCount = roundNx,
                    sySec = roundSySec,
                    nyCount = roundNy,
                    uPx = u,
                    txThisRoundSec = roundTxSec,
                    tyThisRoundSec = roundTySec,
                    roundId = activeRoundId,
                    tapSource = "CAL_${mode.name}",
                    timestampMs = nowMs
                )
                serviceScope.launch {
                    val repo = Profiles.get(this@OverlayService)
                    repo.addTap(row)
                    val updatedY = if (cam == CameraView.A) (activeProfile ?: p).copy(lastTapYaPx = rawY)
                    else (activeProfile ?: p).copy(lastTapYbPx = rawY)
                    if (repo.update(updatedY) is ProfileResult.Ok) activeProfile = updatedY
                }
                advanceAfterRoundTap(p)
            }
            CalTask.WOBBLE_TAP -> {
                val u = FitMath.applyEdgeRuler(rawX.toDouble(), mode, p.clawWidthPx) ?: run {
                    resumeTapTaskAfterRuler = CalTask.WOBBLE_TAP
                    widthFirstEdgeU = null
                    calTask = CalTask.MEASURE_CLAW_WIDTH_LEFT
                    toast("Measure claw width first")
                    publishHudAndOverlayState()
                    return
                }
                wobbleSamplesPx += u
                if (wobbleSamplesPx.size >= wobbleTargetCount) {
                    val sigma = FitMath.computeWobbleSigma(wobbleSamplesPx)
                    serviceScope.launch {
                        val updated = (activeProfile ?: p).copy(wobbleSigmaPx = sigma)
                        if (Profiles.get(this@OverlayService).update(updated) is ProfileResult.Ok) activeProfile = updated
                        SoundFx.play(SoundFx.Effect.SPARKLE)
                        calTask = CalTask.IDLE
                        calStepIndex = 5
                        toast("Wobble ±${sigma?.roundToInt() ?: 0}px saved!")
                        runFitAndSave(updated, switchToPlayWhenDone = true)
                    }
                } else {
                    calTask = CalTask.WOBBLE_WAIT_GO
                    roundGoNanos = null
                    publishHudAndOverlayState()
                }
            }
            else -> Unit
        }
    }

    private fun switchToCameraIfNeededBackToA(p: MachineProfile) {
        activeCameraView = CameraView.A
        val camPoint = p.anchorPoint(ButtonAnchor.CAMERA_SWITCH) ?: return
        if (PressEngine.isServiceReady()) {
            PressEngine.press(this, ButtonAnchor.CAMERA_SWITCH, camPoint, CAM_TAP_MS, p.pressAccuracyTargetMs)
        }
    }

    private fun handleCalibrationSkipTap() {
        if (expireTimedRoundIfNeeded()) return
        val p = activeProfile ?: return
        advanceAfterRoundTap(p)
    }

    private fun advanceAfterRoundTap(p: MachineProfile) {
        if (expireTimedRoundIfNeeded()) return
        when (calTask) {
            CalTask.ROUND_TAP_X_A -> switchToCamera(CameraView.B, p, CalTask.ROUND_TAP_X_B)
            CalTask.ROUND_TAP_X_B -> startYMoveInRound(p)
            CalTask.ROUND_TAP_Y_FIRST -> switchToCamera(CameraView.A, p, CalTask.ROUND_TAP_Y_SECOND)
            CalTask.ROUND_TAP_Y_SECOND -> {
                calRoundIndex++
                SoundFx.play(SoundFx.Effect.SPARKLE)
                roundGoNanos = null
                handler.removeCallbacks(roundTimerTick)
                calTask = CalTask.IDLE
                val pairsCount = CalibrationSchedule.buildPairs(p).size
                if (calRoundIndex >= pairsCount) {
                    calStepIndex = 5
                    toast("All $pairsCount rounds done! Now Wobble & Fit")
                } else {
                    toast("Round $calRoundIndex/$pairsCount done!")
                }
                publishHudAndOverlayState()
            }
            else -> Unit
        }
    }

    private fun startYMoveInRound(p: MachineProfile) {
        if (expireTimedRoundIfNeeded()) return
        val yAnchor = CalibrationSchedule.yAnchor(p) ?: return resetCalTask("Z BUTTON NOT SET")
        val yPoint = p.anchorPoint(yAnchor) ?: return resetCalTask("Z BUTTON NOT SET")
        calTask = CalTask.ROUND_HOLD_Y
        if (!canStartTimedHold(roundTySec)) return
        publishHudAndOverlayState()

        val tyMs = PressMath.secondsToMillis(roundTySec)
        val ok = PressEngine.press(this, yAnchor, yPoint, tyMs, p.pressAccuracyTargetMs) { rec ->
            handler.post {
                if (calTask != CalTask.ROUND_HOLD_Y || roundGoNanos == null) return@post
                if (rec.cancelled || rec.failureReason != null) {
                    resetCalTask("Z HOLD FAILED")
                    return@post
                }
                val measuredTy = rec.measuredMs / 1_000.0
                roundTySec = measuredTy
                roundSySec += measuredTy
                roundNy += 1
                calTask = CalTask.ROUND_SETTLE_Y
                publishHudAndOverlayState()
                scheduleAfter(PressMath.secondsToMillis(p.settleBeforeDropSec)) {
                    activeCameraView = CameraView.B
                    calTask = CalTask.ROUND_TAP_Y_FIRST
                    SoundFx.play(SoundFx.Effect.NEXT)
                    publishHudAndOverlayState()
                }
            }
        }
        if (!ok) resetCalTask("PRESS Z FAILED")
    }

    // ---------- Gameplay Shot & Drag-the-Dot ----------

    private fun executeTargetedMove(p: MachineProfile) {
        val sol = TargetMath.solveTargeting(p, profileTaps)
        if (!sol.allowed || sol.txSec == null || sol.tySec == null) {
            toast(sol.blockingError ?: "Target out of reach")
            roundPlayState = RoundPlayState.IDLE
            publishHudAndOverlayState()
            return
        }
        val xAnchor = CalibrationSchedule.xAnchor(p) ?: return
        val xPoint = p.anchorPoint(xAnchor) ?: return
        val yAnchor = CalibrationSchedule.yAnchor(p) ?: return
        val yPoint = p.anchorPoint(yAnchor) ?: return

        val txSec = sol.txSec
        val tySec = sol.tySec
        shotSxSec = 0.0
        shotSySec = 0.0
        roundPlayState = RoundPlayState.HOLDING_X

        // Schedule live dot animation for X move on both cameras
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val txNanos = (txSec * 1_000_000_000.0).toLong()
        dotAnimCamA = DotAnimSegment(
            CameraView.A,
            uStart = TargetMath.predictU(p, CameraView.A, 0.0, 0, 0.0, 0) ?: (p.hA ?: 0.0),
            uEnd = TargetMath.predictU(p, CameraView.A, txSec, 1, 0.0, 0) ?: (p.hA ?: 0.0),
            startNanos = nowNanos,
            endNanos = nowNanos + txNanos
        )
        dotAnimCamB = DotAnimSegment(
            CameraView.B,
            uStart = TargetMath.predictU(p, CameraView.B, 0.0, 0, 0.0, 0) ?: (p.hB ?: 0.0),
            uEnd = TargetMath.predictU(p, CameraView.B, txSec, 1, 0.0, 0) ?: (p.hB ?: 0.0),
            startNanos = nowNanos,
            endNanos = nowNanos + txNanos
        )
        handler.post(dotAnimTick)
        publishHudAndOverlayState()

        PressEngine.press(this, xAnchor, xPoint, PressMath.secondsToMillis(txSec), p.pressAccuracyTargetMs) { recX ->
            handler.post xDone@{
                if (recX.cancelled || recX.failureReason != null) {
                    roundPlayState = RoundPlayState.IDLE
                    publishHudAndOverlayState()
                    toast("X move failed")
                    return@xDone
                }
                shotSxSec = recX.measuredMs / 1_000.0
                roundPlayState = RoundPlayState.GAP_XZ
                publishHudAndOverlayState()

                scheduleAfter(PressMath.secondsToMillis(p.axisGapSec)) {
                    val latest = activeProfile ?: p
                    roundPlayState = RoundPlayState.HOLDING_Z
                    val zStartNanos = SystemClock.elapsedRealtimeNanos()
                    val tyNanos = (tySec * 1_000_000_000.0).toLong()
                    dotAnimCamA = DotAnimSegment(
                        CameraView.A,
                        uStart = TargetMath.predictU(latest, CameraView.A, shotSxSec, 1, 0.0, 0) ?: 0.0,
                        uEnd = TargetMath.predictU(latest, CameraView.A, shotSxSec, 1, tySec, 1) ?: 0.0,
                        startNanos = zStartNanos,
                        endNanos = zStartNanos + tyNanos
                    )
                    dotAnimCamB = DotAnimSegment(
                        CameraView.B,
                        uStart = TargetMath.predictU(latest, CameraView.B, shotSxSec, 1, 0.0, 0) ?: 0.0,
                        uEnd = TargetMath.predictU(latest, CameraView.B, shotSxSec, 1, tySec, 1) ?: 0.0,
                        startNanos = zStartNanos,
                        endNanos = zStartNanos + tyNanos
                    )
                    publishHudAndOverlayState()

                    PressEngine.press(this, yAnchor, yPoint, PressMath.secondsToMillis(tySec), latest.pressAccuracyTargetMs) { recZ ->
                        handler.post zDone@{
                            if (recZ.cancelled || recZ.failureReason != null) {
                                roundPlayState = RoundPlayState.IDLE
                                publishHudAndOverlayState()
                                toast("Z move failed")
                                return@zDone
                            }
                            shotSySec = recZ.measuredMs / 1_000.0
                            roundPlayState = RoundPlayState.SETTLING
                            lastCorrectionTapIds.clear()
                            publishHudAndOverlayState()

                            // Update 3x3 coverage grid
                            val newMask = TargetMath.updateCoverageMask(
                                latest.coverageMask, shotSxSec, shotSySec, latest.tmaxXSec, latest.tmaxYSec
                            )
                            serviceScope.launch {
                                val updated = (activeProfile ?: latest).copy(coverageMask = newMask)
                                if (Profiles.get(this@OverlayService).update(updated) is ProfileResult.Ok) {
                                    activeProfile = updated
                                }
                            }

                            scheduleAfter(PressMath.secondsToMillis(latest.waitBeforeTapSec)) {
                                enterDragDotForCamera(CameraView.A)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun enterDragDotForCamera(cam: CameraView) {
        val p = activeProfile ?: return
        activeCameraView = cam
        val pred = TargetMath.predictU(p, cam, shotSxSec, 1, shotSySec, 1) ?: (p.prizeTapAx ?: 300.0)
        dragPredictedU = pred
        dragCurrentU = pred
        roundPlayState = if (cam == CameraView.A) RoundPlayState.DRAG_DOT_A else RoundPlayState.DRAG_DOT_B
        SoundFx.play(SoundFx.Effect.NEXT)
        publishHudAndOverlayState()
    }

    private fun saveDragDotFix() {
        val p = activeProfile ?: return
        val cam = if (roundPlayState == RoundPlayState.DRAG_DOT_A) CameraView.A else CameraView.B
        val miss = dragCurrentU - dragPredictedU
        if (TargetMath.isCorrectionOutlier(miss, recentMissesPx, p.outlierMedianMultiplier)) {
            toast(String.format(Locale.US, "Large fix (%+.0fpx) — saved; Undo available", miss))
        }
        recentMissesPx += miss
        if (recentMissesPx.size > 12) recentMissesPx.removeAt(0)

        val row = CalibrationTapRow(
            profileId = p.id,
            camera = cam,
            sxSec = shotSxSec,
            nxCount = 1,
            sySec = shotSySec,
            nyCount = 1,
            uPx = dragCurrentU,
            txThisRoundSec = shotSxSec,
            tyThisRoundSec = shotSySec,
            roundId = System.currentTimeMillis(),
            tapSource = "DRAG_DOT",
            timestampMs = System.currentTimeMillis()
        )
        serviceScope.launch {
            val id = Profiles.get(this@OverlayService).addTap(row)
            lastCorrectionTapIds += id
            DebugLogStore.info(
                this@OverlayService, "DRAG_DOT",
                String.format(Locale.US, "cam=%s pred=%.1f drag=%.1f miss=%+.1f", cam.name, dragPredictedU, dragCurrentU, miss)
            )
            advanceAfterDragDot(saved = true)
        }
    }

    private fun advanceAfterDragDot(saved: Boolean) {
        val p = activeProfile ?: return
        if (roundPlayState == RoundPlayState.DRAG_DOT_A) {
            val camPoint = p.anchorPoint(ButtonAnchor.CAMERA_SWITCH)
            activeCameraView = CameraView.B
            if (camPoint != null && PressEngine.isServiceReady()) {
                roundPlayState = RoundPlayState.SWITCH_DOT_B
                publishHudAndOverlayState()
                PressEngine.press(this, ButtonAnchor.CAMERA_SWITCH, camPoint, CAM_TAP_MS, p.pressAccuracyTargetMs) {
                    handler.post {
                        scheduleAfter(PressMath.secondsToMillis(p.cameraSwitchWaitSec)) {
                            if (roundPlayState == RoundPlayState.SWITCH_DOT_B) {
                                enterDragDotForCamera(CameraView.B)
                            }
                        }
                    }
                }
            } else {
                roundPlayState = RoundPlayState.SWITCH_DOT_B
                publishHudAndOverlayState()
            }
        } else {
            roundPlayState = RoundPlayState.IDLE
            switchToCameraIfNeededBackToA(p)
            if (saved && lastCorrectionTapIds.isNotEmpty()) {
                runFitAndSave(p, switchToPlayWhenDone = false)
            } else {
                publishHudAndOverlayState()
            }
        }
    }

    private fun undoLastCorrection() {
        if (lastCorrectionTapIds.isEmpty()) return
        val p = activeProfile ?: return
        val toRemove = lastCorrectionTapIds.toList()
        lastCorrectionTapIds.clear()
        serviceScope.launch {
            val repo = Profiles.get(this@OverlayService)
            for (id in toRemove) repo.deleteTap(id)
            roundPlayState = RoundPlayState.IDLE
            toast("Last dot correction undone")
            runFitAndSave(p, switchToPlayWhenDone = false)
        }
    }

    // ---------- Fit & Save ----------

    private fun runFitAndSave(profile: MachineProfile, switchToPlayWhenDone: Boolean = false) {
        serviceScope.launch {
            val repo = Profiles.get(this@OverlayService)
            val rows = repo.getTaps(profile.id)
            val res: TwoCameraFitResult = FitMath.fitBoth(rows, profile)
            if (res.fitA == null || res.fitB == null) {
                val msg = listOfNotNull(res.errorA, res.errorB).joinToString(" | ")
                toast(msg)
                DebugLogStore.warning(this@OverlayService, "FIT_INCOMPLETE", msg)
                return@launch
            }
            if (res.modelError != null) {
                toast(res.modelError)
                DebugLogStore.warning(this@OverlayService, "FIT_REJECTED", res.modelError)
                return@launch
            }

            val flagged = mutableListOf<PendingOutlier>()
            collectOutliers(res.fitA.camera, res.fitA.outlierRowIds, res.fitA.residualsByRowId, res.fitA.medianAbsResidual, rows, flagged)
            collectOutliers(res.fitB.camera, res.fitB.outlierRowIds, res.fitB.residualsByRowId, res.fitB.medianAbsResidual, rows, flagged)
            val nextOutlier = flagged.firstOrNull { it.tapId !in reviewedOutlierTapIds }
            if (nextOutlier != null) {
                activeOutlier = nextOutlier
                publishHudAndOverlayState()
                return@launch
            }

            val updated = (activeProfile ?: profile).copy(
                hA = res.fitA.h, a = res.fitA.a, b = res.fitA.b, pA = res.fitA.p, qA = res.fitA.q,
                hB = res.fitB.h, d = res.fitB.a, e = res.fitB.b, pB = res.fitB.p, qB = res.fitB.q,
                calibrationScore = res.scoreOutOf10
            )
            if (repo.update(updated) is ProfileResult.Ok) activeProfile = updated
            res.warnings.forEach { w ->
                DebugLogStore.warning(this@OverlayService, "FIT_WARN", w)
                toast(w)
            }
            SoundFx.play(SoundFx.Effect.FANFARE)
            toast(
                if (res.scoreOutOf10 != null) String.format(Locale.US, "Fit saved: %.1f/10", res.scoreOutOf10)
                else "Fit saved!"
            )
            if (switchToPlayWhenDone) {
                panelMode = HudPanelMode.AIM_PLAY
            }
            publishHudAndOverlayState()
        }
    }

    private fun collectOutliers(
        cam: CameraView,
        ids: List<Long>,
        residuals: Map<Long, Double>,
        medianAbs: Double,
        rows: List<CalibrationTapRow>,
        out: MutableList<PendingOutlier>
    ) {
        val byId = rows.associateBy { it.id }
        for (id in ids) {
            val row = byId[id] ?: continue
            val resPx = residuals[id] ?: 0.0
            val idx = rows.indexOf(row) + 1
            val camNum = if (cam == CameraView.A) "1" else "2"
            out += PendingOutlier(
                tapId = id,
                prompt = String.format(
                    Locale.US,
                    "Tap #%d (Cam %s) is %+.0fpx off vs %.0fpx median. Keep or drop?",
                    idx, camNum, resPx, medianAbs
                )
            )
        }
    }

    private fun ensureReadyForAutoPress(p: MachineProfile): Boolean {
        if (!PressEngine.isServiceReady()) {
            toast("Enable Accessibility Service in the app first.")
            return false
        }
        if (CalibrationSchedule.xAnchor(p) == null || CalibrationSchedule.yAnchor(p) == null) {
            toast("Place the PLAY/X/Z button first.")
            return false
        }
        return true
    }

    private fun resetCalTask(statusNote: String? = null) {
        pendingTaskRunnable?.let { handler.removeCallbacks(it) }
        pendingTaskRunnable = null
        handler.removeCallbacks(roundTimerTick)
        overlayPassThrough = false
        roundGoNanos = null
        stepHoldStartNanos = null
        widthFirstEdgeU = null
        prizeFirstEdgeY = null
        resumeTapTaskAfterRuler = null
        calTask = CalTask.IDLE
        publishHudAndOverlayState()
        if (statusNote != null) toast(statusNote)
    }

    private fun scheduleAfter(delayMs: Long, action: () -> Unit) {
        pendingTaskRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            pendingTaskRunnable = null
            action()
        }
        pendingTaskRunnable = r
        handler.postDelayed(r, delayMs.coerceAtLeast(0L))
    }

    private fun expireTimedRoundIfNeeded(): Boolean {
        val startedAt = roundGoNanos ?: return false
        val limitSec = activeProfile?.roundTimerSec ?: 30.0
        val elapsedSec = (SystemClock.elapsedRealtimeNanos() - startedAt) / 1_000_000_000.0
        if (elapsedSec < limitSec) return false
        resetCalTask("ROUND TIMER EXPIRED")
        return true
    }

    private fun canStartTimedHold(holdSec: Double): Boolean {
        val startedAt = roundGoNanos ?: return true
        val limitSec = activeProfile?.roundTimerSec ?: 30.0
        val elapsedSec = (SystemClock.elapsedRealtimeNanos() - startedAt) / 1_000_000_000.0
        if (elapsedSec >= limitSec) {
            resetCalTask("ROUND TIMER EXPIRED")
            return false
        }
        if (holdSec > limitSec - elapsedSec) {
            resetCalTask("NOT ENOUGH ROUND TIME")
            return false
        }
        return true
    }

    override fun onOpenApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onOpenSettings() {
        startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---------- Helpers & Notifications ----------

    private fun keepInsideScreen() {
        val screen = screenSize()
        val hudW = hudParams.width.coerceAtLeast(1)
        val hudH = if (hudParams.height > 0) hudParams.height else dp(180)
        hudParams.x = hudParams.x.coerceIn(0, (screen.x - hudW).coerceAtLeast(0))
        hudParams.y = hudParams.y.coerceIn(0, (screen.y - hudH).coerceAtLeast(0))
    }

    private fun screenSize(): Point {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = windowManager.currentWindowMetrics.bounds
            return Point(b.width(), b.height())
        }
        @Suppress("DEPRECATION")
        val pt = Point()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealSize(pt)
        return pt
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun createNotificationChannels() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_RUNNING, "Floating HUD", NotificationManager.IMPORTANCE_LOW)
        )
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "HUD alerts", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun buildRunningNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopHud = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_RUNNING)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Claw Assistant V2 Overlay")
            .setContentText("HUD active — touches pass through when locked")
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(0, "STOP", stopHud)
            .build()
    }

    private fun showPermissionLostNotification() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val openApp = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Overlay permission removed")
            .setContentText("Re-allow Display over other apps to show the HUD.")
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        mgr.notify(NOTIF_ALERT, n)
    }
}
