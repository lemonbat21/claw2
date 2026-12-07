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
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.clawassistant.AppForegroundState
import com.clawassistant.MainActivity
import com.clawassistant.SettingsActivity
import com.clawassistant.audio.SoundFx
import com.clawassistant.calibration.CalTapRequest
import com.clawassistant.calibration.CalTask
import com.clawassistant.calibration.CalibrationSchedule
import com.clawassistant.calibration.CalibrationPlan
import com.clawassistant.calibration.CorrectionLearning
import com.clawassistant.calibration.FitQuality
import com.clawassistant.calibration.DragDotOverlayState
import com.clawassistant.calibration.DirectionPresses
import com.clawassistant.calibration.DirectionPresses.Axis
import com.clawassistant.calibration.FitMath
import com.clawassistant.calibration.RoundPlayState
import com.clawassistant.calibration.TapTargetMode
import com.clawassistant.calibration.TravelHold
import com.clawassistant.calibration.TwoCameraFitResult
import com.clawassistant.debug.DebugLogStore
import com.clawassistant.hud.AimStatus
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
import com.clawassistant.profiles.CorrectionModelBackup
import com.clawassistant.profiles.MachineProfile
import com.clawassistant.profiles.ProfileResult
import com.clawassistant.profiles.ProfileRules
import com.clawassistant.profiles.Profiles
import com.clawassistant.settings.HudPlacement
import com.clawassistant.settings.HudSettings
import com.clawassistant.settings.SettingsStore
import com.clawassistant.targeting.AimIssue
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
 * Coordinates the shared game control, two-camera measurements, timed play, and correction review.
 */
class OverlayService : Service(), HudView.Listener {

    companion object {
        const val ACTION_STOP = "com.clawassistant.action.STOP_HUD"
        private const val ACTION_SET_EDIT_ANCHORS = "com.clawassistant.action.SET_EDIT_ANCHORS"
        private const val ACTION_OPEN_CAL_PANEL = "com.clawassistant.action.OPEN_CAL_PANEL"
        private const val ACTION_OPEN_TOOLS_PANEL = "com.clawassistant.action.OPEN_TOOLS_PANEL"
        private const val ACTION_OPEN_PLAY_PANEL = "com.clawassistant.action.OPEN_PLAY_PANEL"
        private const val EXTRA_EDIT_ANCHORS = "edit_anchors"
        private const val CHANNEL_RUNNING = "claw_hud_running"
        private const val CHANNEL_ALERT = "claw_hud_alert"
        private const val NOTIF_RUNNING = 1
        private const val NOTIF_ALERT = 2
        private const val PERMISSION_CHECK_MS = 2000L
        private const val TIMER_TICK_MS = 100L
        private const val DOT_ANIM_TICK_MS = 50L
        private const val PLAY_TAP_MS = 100L
        private const val PRESS_DISPATCH_MS = 32L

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
            ContextCompat.startForegroundService(context,
                Intent(context, OverlayService::class.java)
                    .setAction(ACTION_SET_EDIT_ANCHORS)
                    .putExtra(EXTRA_EDIT_ANCHORS, edit)
            )
        }

        fun openCalibrationPanel(context: Context) {
            ContextCompat.startForegroundService(context,
                Intent(context, OverlayService::class.java).setAction(ACTION_OPEN_CAL_PANEL)
            )
        }

        fun openPlayPanel(context: Context) {
            ContextCompat.startForegroundService(context,
                Intent(context, OverlayService::class.java).setAction(ACTION_OPEN_PLAY_PANEL)
            )
        }
        fun openToolsPanel(context: Context) {
            ContextCompat.startForegroundService(context,
                Intent(context, OverlayService::class.java).setAction(ACTION_OPEN_TOOLS_PANEL))
        }
    }

    private data class PendingOutlier(
        val tapId: Long, val prompt: String, val correction: CalibrationTapRow? = null,
        val refitRoundId: Long? = null
    )

    private data class CalibrationMark(val task: CalTask, val camera: CameraView)
    private data class ManualHold(val axis: Axis, var stopRequested: Boolean = false)

    private data class DotAnimSegment(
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
    private var controlPatch: View? = null
    private var controlPoint: AnchorPoint? = null
    private var dispatchingControl = false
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
    private var windowsHidden: Boolean? = null

    private var calTask = CalTask.IDLE
    private var calRoundIndex = 0
    private var nextCalibration: CalibrationPlan? = null
    private var calibrationIsLive = false
    private var manualHold: ManualHold? = null
    private var lastCalibrationMark: CalibrationMark? = null
    private var addedHomeMarks = false
    private var learntXLimit: Double? = null
    private var learntZLimit: Double? = null
    private var learningNote: String? = null
    private var calibrationNotice: String? = null
    private var recentMisses: List<Double> = emptyList()
    private var activeRoundId = 0L
    private var roundTxSec = 0.0
    private var roundTySec = 0.0
    private var roundSxSec = 0.0
    private var roundSySec = 0.0
    private var roundGoNanos: Long? = null
    private var directionPresses = DirectionPresses()
    private var session = 0L
    private var roundProfile: MachineProfile? = null
    private val calibrationSamples = mutableListOf<CalibrationTapRow>()
    private var widthFirstEdgeU: Double? = null
    private var resumeTapTaskAfterRuler: CalTask? = null
    private val reviewedOutlierTapIds = mutableSetOf<Long>()
    private var activeOutlier: PendingOutlier? = null
    private var busy = false

    private var activeCameraView = CameraView.A
    private var requestedCamera = CameraView.A
    private var cameraReadyStartsX = false
    private var afterCameraSwitch: (() -> Unit)? = null
    private var aimReady = false
    private var aimA: AnchorPoint? = null
    private var aimWidth: Double? = null
    private var armedShot: TargetingSolution? = null
    private var roundPlayState = RoundPlayState.IDLE
    private val dotAnimations = mutableMapOf<CameraView, MutableList<DotAnimSegment>>()
    private var dragPredictedU = 0.0
    private var dragCurrentU = 0.0
    private val correctionSamples = mutableListOf<CalibrationTapRow>()

    private var startX = 0
    private var startY = 0
    private var startW = 0
    private var lastPlacement: HudPlacement? = null
    private var lastLandscape: Boolean? = null
    private var hudIsPill = false
    private var hudPillLabel: String? = null
    private var motionExpanded = false
    private var dragMoved = false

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
            if (roundGoNanos != null) {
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
                if (changedProfile) {
                    resetRound()
                    aimReady = false
                    profileTaps = emptyList()
                    calRoundIndex = 0
                    learningNote = null
                    calibrationNotice = null
                    reviewedOutlierTapIds.clear()
                    tapsJob?.cancel()
                }
                if (changedProfile && profile != null) {
                    tapsJob = serviceScope.launch {
                        repo.observeTaps(profile.id).collect { rows ->
                            profileTaps = rows
                            syncRoundProgressFromTaps(rows)
                            publishHudAndOverlayState()
                        }
                    }
                }
                refreshCalibrationPlan()
                publishHudAndOverlayState()
            }
        }
        serviceScope.launch {
            AppForegroundState.overlaySuspended.collect { suspended ->
                if (suspended && (roundGoNanos != null || manualHold != null || dispatchingControl)) {
                    abortRound("Game interrupted. Start a fresh round when you return.")
                } else {
                    publishHudAndOverlayState()
                }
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
                if (roundInProgress()) return START_STICKY
                editAnchorsMode = intent.getBooleanExtra(EXTRA_EDIT_ANCHORS, false)
                if (editAnchorsMode) {
                    anchorsVisible = true
                    panelMode = HudPanelMode.CALIBRATE
                    if (latestSettings.minimised) serviceScope.launch { store.setMinimised(false) }
                }
                publishHudAndOverlayState()
            }
            ACTION_OPEN_CAL_PANEL -> {
                onSelectPanelMode(HudPanelMode.CALIBRATE)
            }
            ACTION_OPEN_TOOLS_PANEL -> onSelectPanelMode(HudPanelMode.TOOLS)
            ACTION_OPEN_PLAY_PANEL -> {
                onSelectPanelMode(HudPanelMode.AIM_PLAY)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        val finishingHold = manualHold != null && PressEngine.isPressing.value
        releaseManualIfActive()
        handler.removeCallbacksAndMessages(null)
        removeControlPatch()
        serviceScope.cancel()
        anchorOverlay?.let { runCatching { windowManager.removeView(it) } }
        hud?.let { view ->
            view.listener = null
            if (finishingHold) {
                handler.postDelayed({ runCatching { windowManager.removeView(view) } }, 120L)
            } else runCatching { windowManager.removeView(view) }
        }
        anchorOverlay = null
        hud = null
        isRunning = false
        DebugLogStore.info(this, "V2 overlay stopped")
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (roundInProgress()) abortRound("Screen changed. Finish the game and check the button position.")
        applySettings(latestSettings)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun syncRoundProgressFromTaps(rows: List<CalibrationTapRow>) {
        calRoundIndex = rows.filter { !it.dropped && it.tapSource.startsWith("CAL_") && it.nyCount > 0 }
            .groupBy { it.roundId }.count { (_, samples) -> samples.map { it.camera }.distinct().size == 2 }
        recentMisses = CorrectionLearning.recentMissesPx(rows)
        refreshCalibrationPlan()
    }

    private fun refreshCalibrationPlan() {
        nextCalibration = activeProfile?.let { CalibrationSchedule.suggest(it, profileTaps) }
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
            onTogglePassThrough = {
                overlayPassThrough = true
                toast("Tap game freely — tap BACK TO TAP on HUD when ready")
                publishHudAndOverlayState()
            }
            onProtectedAnchorTapped = { anchor ->
                if (anchor == ButtonAnchor.CAMERA_SWITCH) {
                    handleQuickFlipCamera()
                } else {
                    toast("Tap the prize or claw away from the game control.")
                }
            }
            onDragDotMoved = { newU ->
                if (activeOutlier == null && !busy) {
                    dragCurrentU = newU
                    publishOverlayOnly()
                }
            }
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
            x = screen.x - dp(HudTheme.SIZE_WIDTH_DP[1]) - dp(8)
            y = dp(8)
        }
        hud = HudView(this).apply {
            listener = this@OverlayService
            addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                val oldY = hudParams.y
                keepInsideScreen()
                if (hudParams.y != oldY) view.post {
                    if (view.isAttachedToWindow) windowManager.updateViewLayout(view, hudParams)
                }
            }
        }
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
        fun claw(camera: CameraView, checkpoint: String, canSkip: Boolean = false) =
            CalTapRequest("Tap the ${feature.lowercase()} $checkpoint.", camera, true, canSkip, requireConfirm = true)
        fun prize(prompt: String, camera: CameraView) =
            CalTapRequest(prompt, camera, false, false, requireConfirm = true)
        return when (calTask) {
            CalTask.HOME_A -> claw(CameraView.A, "when the claw stops at its starting position", canSkip = true)
            CalTask.HOME_B -> claw(CameraView.B, "at the start", canSkip = true)
            CalTask.AFTER_X_A -> claw(CameraView.A, "after X")
            CalTask.AFTER_X_B -> claw(CameraView.B, "after X")
            CalTask.AFTER_Z_A -> claw(CameraView.A, "after Z")
            CalTask.AFTER_Z_B -> claw(CameraView.B, "after Z")
            CalTask.PRIZE_LEFT_EDGE -> prize("Mark the prize's left edge.", CameraView.A)
            CalTask.PRIZE_RIGHT_EDGE -> prize("Mark the prize's right edge.", CameraView.A)
            CalTask.AIM_B -> prize("Mark the same prize in Camera 2.", CameraView.B)
            CalTask.CLAW_LEFT_EDGE -> prize("Mark the claw's left edge.", activeCameraView)
            CalTask.CLAW_RIGHT_EDGE -> prize("Mark the claw's right edge.", activeCameraView)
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
        val needsTouch = !AppForegroundState.overlaySuspended.value && !overlayPassThrough &&
            (editAnchorsMode || currentTapRequest() != null || currentDragDotState() != null)
        if (needsTouch == lastOverlayTouchable) return
        lastOverlayTouchable = needsTouch
        anchorParams.flags = if (needsTouch) touchableOverlayFlags() else passThroughFlags()
        anchorParams.alpha = if (needsTouch || Build.VERSION.SDK_INT < 31) 1f else
            getSystemService(android.hardware.input.InputManager::class.java).maximumObscuringOpacityForTouch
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
        val hidden = AppForegroundState.overlaySuspended.value
        if (hidden != windowsHidden) {
            windowsHidden = hidden
            anchorOverlay?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            hud?.let { view ->
                view.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
                val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                hudParams.flags = if (hidden) flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else flags
                runCatching { windowManager.updateViewLayout(view, hudParams) }
            }
        }
        if (hidden) {
            removeControlPatch()
            updateAnchorWindowTouchable()
            return
        }
        val tapReq = if (editAnchorsMode || overlayPassThrough) null else currentTapRequest()
        val dragDot = if (editAnchorsMode || overlayPassThrough) null else currentDragDotState()
        updateAnchorWindowTouchable()
        val (liveU, liveY) = computeLiveDot(p)
        updateControlPatch(p)
        val firstEdge = widthFirstEdgeU?.toFloat()
            .takeIf { calTask == CalTask.PRIZE_RIGHT_EDGE || calTask == CalTask.CLAW_RIGHT_EDGE }

        anchorOverlay?.setState(
            profile = p,
            editMode = editAnchorsMode,
            markersVisible = editAnchorsMode || (anchorsVisible && panelMode == HudPanelMode.TOOLS),
            activeCamera = activeCameraView,
            showTargetingGuides = panelMode == HudPanelMode.AIM_PLAY && aimReady && calTask == CalTask.IDLE,
            tapRequest = tapReq,
            liveDotU = liveU,
            liveDotY = liveY,
            dragDotState = dragDot,
            firstEdgePreviewX = firstEdge
        )
    }

    private enum class ControlAction(val description: String) {
        PLAY("Play"), X("Hold X once"), Z("Hold Z once")
    }

    private fun controlAction(profile: MachineProfile): ControlAction? {
        if (busy || activeOutlier != null || editAnchorsMode || !usableControlPins(profile)) return null
        return when (panelMode) {
            HudPanelMode.CALIBRATE -> when (calTask) {
                CalTask.WAIT_PLAY -> ControlAction.PLAY
                CalTask.WAIT_X -> ControlAction.X
                CalTask.WAIT_Z -> ControlAction.Z.takeUnless { zHoldCannotFit() }
                else -> null
            }
            HudPanelMode.AIM_PLAY -> if (calTask != CalTask.IDLE) null else when (roundPlayState) {
                RoundPlayState.IDLE -> ControlAction.PLAY.takeIf {
                    aimReady && evaluateAim(profile).allowed
                }
                RoundPlayState.WAIT_X -> ControlAction.X.takeUnless { targetedXCannotFit() }
                RoundPlayState.WAIT_Z -> ControlAction.Z.takeUnless { targetedZCannotFit() }
                else -> null
            }
            else -> null
        }
    }

    private fun updateControlPatch(profile: MachineProfile?) {
        val p = roundProfile ?: profile
        val point = p?.anchorPoint(ButtonAnchor.PLAY)
        if (p == null || point == null || !isOnScreen(point) || !p.singleButtonMode || editAnchorsMode || dispatchingControl ||
            !PressEngine.isServiceReady()
        ) {
            removeControlPatch()
            return
        }
        val action = controlAction(p)
        if (action == null && !roundInProgress() && panelMode != HudPanelMode.AIM_PLAY) {
            removeControlPatch()
            return
        }
        if (point != controlPoint) removeControlPatch()
        val patch = controlPatch ?: View(this).also { view ->
            val size = dp(44)
            val params = WindowManager.LayoutParams(
                size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                touchableOverlayFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                x = (point.x - size / 2).roundToInt()
                y = (point.y - size / 2).roundToInt()
                if (Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            view.setOnClickListener { onSharedControlTap() }
            windowManager.addView(view, params)
            controlPoint = point
            controlPatch = view
        }
        val label = action?.description ?: "Control waiting for the current step"
        if (patch.contentDescription != label) {
            patch.contentDescription = label
            patch.background = action?.let {
                GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(2), HudTheme.CYAN)
                }
            }
        }
    }

    private fun removeControlPatch() {
        controlPatch?.let { runCatching { windowManager.removeViewImmediate(it) } }
        controlPatch = null
        controlPoint = null
    }

    private fun onSharedControlTap() {
        val p = roundProfile ?: activeProfile ?: return
        if (!p.singleButtonMode || dispatchingControl || AppForegroundState.overlaySuspended.value ||
            expireTimedRoundIfNeeded()
        ) return
        val action = controlAction(p)
        if (action == null) {
            if (!roundInProgress() && panelMode == HudPanelMode.AIM_PLAY) {
                toast("Mark a reachable prize in both cameras before playing.")
            }
            return
        }
        when (panelMode) {
            HudPanelMode.CALIBRATE -> when (action) {
                ControlAction.PLAY -> startCalibrationPlay(p)
                ControlAction.X -> beginCalibrationX()
                ControlAction.Z -> beginCalibrationZ()
            }
            HudPanelMode.AIM_PLAY -> when (action) {
                ControlAction.PLAY -> startTargetedPlay(p, evaluateAim(p))
                ControlAction.X -> beginTargetedX()
                ControlAction.Z -> beginTargetedZ()
            }
            else -> Unit
        }
    }

    private fun computeLiveDot(p: MachineProfile?): Pair<Double?, Float?> {
        if (p == null || !p.isModelFitted()) return null to null
        if (panelMode != HudPanelMode.AIM_PLAY) return null to null
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val lagNanos = (p.dotLagSec * 1_000_000_000).toLong()
        val segments = dotAnimations[activeCameraView].orEmpty()
        val seg = segments.lastOrNull { it.startNanos + lagNanos <= nowNanos }
        val u = if (seg != null) TargetMath.animatedDotPosition(
            seg.uStart, seg.uEnd, seg.startNanos, seg.endNanos, nowNanos, p.dotLagSec
        ) else segments.firstOrNull()?.uStart
        val y = when (activeCameraView) {
            CameraView.A -> p.lastTapYaPx ?: p.prizeTapAy
            CameraView.B -> p.lastTapYbPx ?: p.prizeTapBy
        }
        return u to y
    }

    private fun publishHudAndOverlayState() {
        publishOverlayOnly()
        val p = activeProfile
        val readyAccess = accessibilityReady || PressEngine.isServiceReady()
        val pinsReady = p != null && usableControlPins(p)
        val targeting = if (p != null && pinsReady && aimReady && p.isModelFitted() && calTask == CalTask.IDLE &&
            roundPlayState !in listOf(RoundPlayState.DRAG_DOT_A, RoundPlayState.DRAG_DOT_B, RoundPlayState.SAVING)) {
            armedShot ?: evaluateAim(p)
        } else null
        val currentTap = currentTapRequest()
        val camera = cameraName(activeCameraView)
        val prompt = when {
            editAnchorsMode -> "Tap the game’s Play button, then lock the pin."
            activeOutlier != null -> activeOutlier?.prompt
            calTask == CalTask.CAMERA_SWITCH -> if (cameraReadyStartsX)
                "Switch to Camera 1. Confirm when the game shows X."
                else "Switch to ${cameraName(requestedCamera)}."
            calTask == CalTask.CAMERA_SETTLE -> "Waiting for the camera…"
            calTask == CalTask.REVIEW_CALIBRATION -> "Save your measurements to finish calibration."
            manualHold?.stopRequested == true -> "Releasing the control…"
            manualHold != null -> "Watch the claw. Tap Stop at the end of travel."
            currentTap != null -> "${currentTap.camera?.let(::cameraName) ?: camera} · ${currentTap.prompt}"
            calTask == CalTask.WAIT_PLAY -> "Tap Play when the game is ready."
            calTask == CalTask.WAIT_X -> if (calibrationIsLive) "When the game shows X, start the hold."
                else "When the game shows X, start the suggested hold."
            calTask == CalTask.WAIT_Z -> if (calibrationIsLive) "When the game shows Z, start the hold."
                else "When the game shows Z, start the suggested hold."
            roundPlayState == RoundPlayState.WAIT_X -> if (targetedXCannotFit())
                "Too little time for both holds. Finish or reset this game."
                else "When X is ready, tap the game control."
            roundPlayState == RoundPlayState.WAIT_Z -> if (targetedZCannotFit())
                "Too little time for Z. Finish or reset this game."
                else "When Z is ready, tap the same control."
            panelMode == HudPanelMode.AIM_PLAY && p?.singleButtonMode == true &&
                targeting?.allowed == true && roundPlayState == RoundPlayState.IDLE ->
                "Tap the outlined game control to play."
            roundPlayState == RoundPlayState.DRAG_DOT_A || roundPlayState == RoundPlayState.DRAG_DOT_B ->
                "$camera · Align the dot with the claw."
            calTask == CalTask.SAVING || busy -> "Saving measurements…"
            calTask == CalTask.HOLD_X || roundPlayState == RoundPlayState.HOLDING_X -> "Holding X…"
            calTask == CalTask.HOLD_Z || roundPlayState == RoundPlayState.HOLDING_Z -> "Holding Z…"
            roundPlayState == RoundPlayState.STARTING -> "Pressing Play…"
            roundPlayState == RoundPlayState.GAP_XZ -> "Waiting for Z…"
            calTask == CalTask.SETTLE_X || calTask == CalTask.SETTLE_Z ||
                roundPlayState == RoundPlayState.SETTLING -> "Waiting for the claw and video to settle…"
            p?.requiredAnchorsPlaced() != true -> "Place the game control pin."
            !pinsReady -> "A control pin is off-screen. Place it again for this screen."
            !readyAccess -> "Enable the Accessibility service in the app."
            panelMode == HudPanelMode.CALIBRATE && calibrationNotice != null -> calibrationNotice
            panelMode == HudPanelMode.CALIBRATE && p.isModelFitted() -> "Calibration saved. You can aim now or refine it with another game."
            panelMode == HudPanelMode.CALIBRATE -> "Hold X and Z to measure travel. Mark the claw in each camera when prompted."
            p.isModelFitted() -> "Mark a prize in both cameras."
            else -> "Calibrate in one game to start aiming."
        }
        val calPrimary = when {
            busy || activeOutlier != null -> null
            calTask == CalTask.CAMERA_SWITCH -> if (cameraReadyStartsX) "Camera 1 ready · Hold X"
                else "${cameraName(requestedCamera)} ready"
            manualHold != null -> if (manualHold?.stopRequested == true) null else "Stop ${manualHold?.axis}"
            calTask == CalTask.WAIT_PLAY -> "Play"
            calTask == CalTask.WAIT_X -> "X ready · Hold"
            calTask == CalTask.WAIT_Z -> "Z ready · Hold".takeUnless { zHoldCannotFit() }
            calTask == CalTask.REVIEW_CALIBRATION -> "Save calibration"
            calTask != CalTask.IDLE -> null
            editAnchorsMode -> "Lock pin".takeIf { pinsReady }
            !pinsReady -> "Place control"
            p?.isModelFitted() == true -> "Aim & play"
            else -> "Start calibration"
        }
        val playPrimary = when {
            busy || activeOutlier != null -> null
            calTask == CalTask.CAMERA_SWITCH -> "${cameraName(requestedCamera)} ready"
            calTask != CalTask.IDLE -> null
            roundPlayState == RoundPlayState.WAIT_X -> "Hold X once"
                .takeIf { p?.singleButtonMode == false && !targetedXCannotFit() }
            roundPlayState in listOf(RoundPlayState.DRAG_DOT_A, RoundPlayState.DRAG_DOT_B) -> "Confirm claw position"
            roundPlayState != RoundPlayState.IDLE -> null
            !pinsReady -> "Place control"
            p?.isModelFitted() != true -> "Calibrate"
            targeting?.allowed == true -> "Press Play".takeIf { p.singleButtonMode == false }
            targeting != null -> "Mark prize again"
            else -> "Mark prize"
        }
        val score = p?.let { FitMath.verifiedScore(profileTaps, it) }
        val quality = when {
            score != null -> String.format(Locale.US, "%.1f/10 · %s", score,
                p.wobbleSigmaPx?.let { String.format(Locale.US, "±%.0f px", it) } ?: "wobble unmeasured")
            p?.isModelFitted() == true -> "Score pending"
            else -> null
        }
        val motionLabel = when {
            manualHold != null -> null
            calTask == CalTask.HOLD_X || roundPlayState == RoundPlayState.HOLDING_X -> "Moving X"
            calTask == CalTask.HOLD_Z || roundPlayState == RoundPlayState.HOLDING_Z -> "Moving Z"
            calTask == CalTask.PRESSING_PLAY || roundPlayState == RoundPlayState.STARTING -> "Starting"
            calTask == CalTask.SETTLE_X || calTask == CalTask.SETTLE_Z ||
                roundPlayState == RoundPlayState.SETTLING || roundPlayState == RoundPlayState.GAP_XZ -> "Settling"
            else -> null
        }
        val aimStatus = targeting?.let {
            when {
                it.issue in listOf(AimIssue.TRAVEL_LIMIT, AimIssue.NEED_LONGER_HOLD, AimIssue.SHORT_HOLD) -> AimStatus.OUT_OF_REACH
                !it.allowed -> AimStatus.BLOCKED
                it.warning != null || p?.modelProvisional != false || recentMisses.isEmpty() -> AimStatus.ESTIMATE
                else -> AimStatus.READY
            }
        }
        val aimRecoveryLabel = if (roundPlayState == RoundPlayState.IDLE) when (targeting?.issue) {
            AimIssue.NEED_LONGER_HOLD -> "Calibrate longer"
            AimIssue.CAMERAS, AimIssue.CALIBRATE -> "Open calibration"
            else -> null
        } else null
        applyHudLayout(latestSettings, motionLabel)
        HudStateHolder.update {
            HudState(
                profileName = p?.name ?: "Default",
                singleButtonMode = p?.singleButtonMode ?: true,
                placedAnchors = p?.placedAnchorCount() ?: 0,
                totalAnchors = p?.visibleAnchors()?.size ?: 1,
                visibleAnchors = p?.visibleAnchors() ?: listOf(ButtonAnchor.PLAY),
                panelMode = panelMode,
                editAnchorsMode = editAnchorsMode,
                anchorsVisible = anchorsVisible,
                accessibilityReady = readyAccess,
                isPressing = isPressing,
                lastPressSummary = latestPress?.shortSummary(),
                lastPressWithinTarget = latestPress?.takeIf { it.failureReason == null }?.withinTarget,
                calTaskLabel = prompt,
                calibrationProgress = calibrationProgress(),
                calibrationWarning = if (zHoldCannotFit()) "Too little time for Z. Start a fresh game." else null,
                motionLabel = motionLabel,
                calibrationStop = manualHold?.stopRequested == false,
                calScoreText = quality,
                calRoundTimerText = remainingRoundSec()?.let { String.format(Locale.US, "%.0fs remaining", it.coerceAtLeast(0.0)) },
                calPrimaryLabel = calPrimary,
                calSecondaryLabel = when {
                    canRedoCalibrationMark() -> "Redo last mark"
                    calTask == CalTask.IDLE && !busy && p?.isModelFitted() == true -> "Refine calibration"
                    else -> null
                },
                calShowCancel = roundInProgress() || editAnchorsMode,
                overlayPassThrough = overlayPassThrough,
                calOutlierPrompt = activeOutlier?.prompt,
                activeCameraView = activeCameraView,
                modelFitted = p?.isModelFitted() == true,
                targetTxSec = targeting?.txSec,
                targetTySec = targeting?.tySec,
                targetBlockingError = targeting?.blockingError,
                targetWarning = targeting?.warning ?: "Limited calibration · confirm the claw after the shot."
                    .takeIf { aimStatus == AimStatus.ESTIMATE },
                aimStatus = aimStatus,
                targetNextStep = targeting?.nextStep,
                aimRecoveryLabel = aimRecoveryLabel,
                shotHistory = recentMisses.takeIf { it.isNotEmpty() && !roundInProgress() }
                    ?.joinToString(prefix = "Recent misses (px) · ", separator = " → ") {
                        String.format(Locale.US, "%.1f", it)
                    },
                learningNote = learningNote.takeIf { !roundInProgress() },
                roundPlayState = roundPlayState,
                playPrompt = prompt,
                playPrimaryLabel = playPrimary,
                playSecondaryLabel = when {
                    busy || activeOutlier != null -> null
                    roundPlayState in listOf(RoundPlayState.DRAG_DOT_A, RoundPlayState.DRAG_DOT_B) -> "Skip view"
                    !roundInProgress() && lastCorrectionRows().isNotEmpty() -> "Undo last fix"
                    else -> null
                },
                dotLagSec = p?.dotLagSec ?: 0.0,
                statusText = prompt ?: ""
            )
        }
    }

    private fun cameraName(camera: CameraView): String = if (camera == CameraView.A) "Camera 1" else "Camera 2"

    // ---------- Settings & Sizing ----------

    private fun applySettings(s: HudSettings) {
        hud?.applyStyle(s.opacityPercent, s.sizeOption)
        applyHudLayout(s, HudStateHolder.state.value.motionLabel)
    }

    private fun landscape(): Boolean =
        resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    private fun applyHudLayout(s: HudSettings, motion: String?) {
        val view = hud ?: return
        if (motion == null) motionExpanded = false
        val landscape = landscape()
        val placement = if (landscape) s.landscape else s.portrait
        val showPill = manualHold == null && (s.minimised || (motion != null && !motionExpanded))
        val pillLabel = motion?.takeIf { showPill }
        val changed = hudIsPill != showPill || hudPillLabel != pillLabel
        if (dragMoved && !changed && lastLandscape == landscape) return
        hudIsPill = showPill
        hudPillLabel = pillLabel
        view.showPill(showPill, pillLabel)
        val screen = screenSize()
        val panelWidth = (placement.widthPx.takeIf { it > 0 } ?: dp(HudTheme.SIZE_WIDTH_DP[s.sizeOption]))
            .coerceAtMost(screen.x)
        val pillWidth = dp(if (pillLabel == null) HudTheme.BUBBLE_DP else 104)
        val width = if (showPill) pillWidth else panelWidth
        val height = if (showPill) dp(if (pillLabel == null) HudTheme.BUBBLE_DP else 48)
            else WindowManager.LayoutParams.WRAP_CONTENT
        val needsPosition = changed || lastPlacement != placement || lastLandscape != landscape
        lastPlacement = placement
        lastLandscape = landscape
        if (!needsPosition && hudParams.width == width && hudParams.height == height) return
        hudParams.width = width
        hudParams.height = height
        if (needsPosition) {
            val panelX = placement.x.takeIf { it >= 0 } ?: (screen.x - panelWidth - dp(12))
            val panelY = placement.y.takeIf { it >= 0 } ?: dp(12)
            if (showPill) {
                val useLeft = placement.pillX.takeIf { it >= 0 }?.let { it < screen.x / 2 }
                    ?: (panelX + panelWidth / 2 < screen.x / 2)
                hudParams.x = if (useLeft) dp(8) else screen.x - pillWidth - dp(8)
                hudParams.y = placement.pillY.takeIf { it >= 0 } ?: panelY
            } else {
                hudParams.x = panelX
                hudParams.y = panelY
            }
        }
        keepInsideScreen()
        runCatching { windowManager.updateViewLayout(view, hudParams) }
    }

    override fun onGestureStart() {
        startX = hudParams.x
        startY = hudParams.y
        startW = hudParams.width
        dragMoved = false
    }

    override fun onDrag(totalDx: Int, totalDy: Int) {
        val view = hud ?: return
        dragMoved = true
        hudParams.x = startX + totalDx
        hudParams.y = startY + totalDy
        keepInsideScreen()
        windowManager.updateViewLayout(view, hudParams)
    }

    override fun onResize(totalDx: Int, totalDy: Int) {
        val view = hud ?: return
        if (hudIsPill) return
        dragMoved = true
        val screen = screenSize()
        hudParams.width = (startW + totalDx).coerceIn(dp(HudTheme.MIN_WIDTH_DP).coerceAtMost(screen.x), screen.x)
        keepInsideScreen()
        windowManager.updateViewLayout(view, hudParams)
    }

    override fun onGestureEnd() {
        if (!dragMoved) return
        dragMoved = false
        val landscape = landscape()
        val pill = hudIsPill
        if (pill) {
            val width = screenSize().x
            hudParams.x = if (hudParams.x + hudParams.width / 2 < width / 2) dp(8)
                else width - hudParams.width - dp(8)
            hud?.let { windowManager.updateViewLayout(it, hudParams) }
        }
        val x = hudParams.x
        val y = hudParams.y
        val w = hudParams.width
        serviceScope.launch { store.savePlacement(landscape, pill, x, y, w) }
    }

    override fun onMinimise() {
        motionExpanded = false
        serviceScope.launch { store.setMinimised(true) }
    }

    override fun onExpand() {
        motionExpanded = true
        if (latestSettings.minimised) serviceScope.launch { store.setMinimised(false) }
        else applySettings(latestSettings)
    }

    override fun onSelectPanelMode(mode: HudPanelMode) {
        if (busy) return
        if (roundInProgress()) abortRound()
        editAnchorsMode = false
        panelMode = mode
        if (mode == HudPanelMode.CALIBRATE || mode == HudPanelMode.AIM_PLAY) {
            if (latestSettings.minimised) serviceScope.launch { store.setMinimised(false) }
        }
        publishHudAndOverlayState()
    }

    override fun onToggleEditAnchors() {
        if (roundInProgress()) return
        editAnchorsMode = !editAnchorsMode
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
        if (roundInProgress() || editAnchorsMode || dispatchingControl || AppForegroundState.overlaySuspended.value) {
            toast("Finish setup or the current round before testing a press.")
            return
        }
        val profile = activeProfile ?: return
        val point = profile.anchorPoint(anchor)
        if (point == null) {
            toast("${anchor.displayName} is not placed yet.")
            return
        }
        val durationMs = PressMath.secondsToMillis(profile.pressTestHoldSec)
        pressOnce(profile, anchor, durationMs) { record ->
            SoundFx.play(if (record.withinTarget) SoundFx.Effect.CONFIRM else SoundFx.Effect.BACK)
        }
    }

    // ---------- Calibration and play ----------

    override fun onCalPrimaryAction() {
        val p = activeProfile ?: return
        if (busy || activeOutlier != null || expireTimedRoundIfNeeded()) return
        when (calTask) {
            CalTask.IDLE -> when {
                editAnchorsMode -> {
                    editAnchorsMode = false
                    publishHudAndOverlayState()
                }
                !usableControlPins(p) -> onToggleEditAnchors()
                p.isModelFitted() -> onSelectPanelMode(HudPanelMode.AIM_PLAY)
                else -> startCalibration(p)
            }
            CalTask.CAMERA_SWITCH -> confirmCamera()
            CalTask.WAIT_PLAY -> startCalibrationPlay(roundProfile ?: p)
            CalTask.WAIT_X -> beginCalibrationX()
            CalTask.WAIT_Z -> beginCalibrationZ()
            CalTask.HOLD_X, CalTask.HOLD_Z -> onStopCalibrationHold()
            CalTask.REVIEW_CALIBRATION -> finishCalibration()
            else -> Unit
        }
    }

    override fun onCalSecondaryAction() {
        val p = activeProfile ?: return
        if (canRedoCalibrationMark()) {
            val last = lastCalibrationMark ?: return
            val nx = if (roundSxSec > 0) 1 else 0
            val nz = if (roundSySec > 0) 1 else 0
            calibrationSamples.removeAll { it.camera == last.camera && it.nxCount == nx && it.nyCount == nz }
            lastCalibrationMark = null
            requestCamera(last.camera) { calTask = last.task }
        } else if (!roundInProgress()) startCalibration(p, live = false)
    }

    override fun onAimRecovery() {
        val p = activeProfile ?: return
        if (roundInProgress()) return
        val target = evaluateAim(p)
        val plan = if (target.issue == AimIssue.NEED_LONGER_HOLD)
            CalibrationSchedule.suggest(p, profileTaps, target.extendX, target.extendZ) else null
        onSelectPanelMode(HudPanelMode.CALIBRATE)
        when (target.issue) {
            AimIssue.NEED_LONGER_HOLD -> {
                if (plan != null) startCalibration(p, live = false, requestedPlan = plan)
                else toast("Choose a nearer prize or edit the safe hold lengths in Profiles.")
            }
            AimIssue.CAMERAS, AimIssue.CALIBRATE -> startCalibration(p)
            else -> Unit
        }
    }

    private fun evaluateAim(p: MachineProfile): TargetingSolution {
        val result = TargetMath.solveTargeting(p, profileTaps)
        val x = result.txSec ?: return result
        val z = result.tySec ?: return result
        return if (result.allowed && targetedHoldBudget(p, x, z) > p.roundTimerSec) {
            result.copy(allowed = false, issue = AimIssue.TIMER, warning = null,
                blockingError = "The holds exceed the round timer.", nextStep = "Choose a nearer prize.")
        } else result
    }

    private fun targetedHoldBudget(p: MachineProfile, x: Double, z: Double): Double {
        val axisTime = (PressMath.secondsToMillis(x) + PressMath.secondsToMillis(z) + 2 * PRESS_DISPATCH_MS) / 1000.0
        val drop = if (p.singleButtonMode) 0.0 else p.settleBeforeDropSec + (PLAY_TAP_MS + PRESS_DISPATCH_MS) / 1000.0
        return axisTime + p.axisGapSec + drop
    }

    private fun calibrationProgress(): String? {
        if (panelMode != HudPanelMode.CALIBRATE || roundProfile == null) return null
        val home = calibrationSamples.count { it.nxCount == 0 }
        val x = calibrationSamples.count { it.nxCount == 1 && it.nyCount == 0 }
        val z = calibrationSamples.count { it.nyCount == 1 }
        val marks = if (addedHomeMarks) "Start $home/2 · X $x/2 · Z $z/2" else "X $x/2 · Z $z/2"
        return if (!calibrationIsLive && calTask in listOf(CalTask.WAIT_PLAY, CalTask.CAMERA_SWITCH) && x + z == 0)
            String.format(Locale.US, "Suggested X %.2fs · Z %.2fs", roundTxSec, roundTySec)
        else marks
    }

    private fun canRedoCalibrationMark(): Boolean {
        if (busy || lastCalibrationMark == null || manualHold != null) return false
        if (calTask == CalTask.CAMERA_SWITCH && remainingRoundSec()?.let { it <= 0 } == true) return false
        return calTask in listOf(CalTask.CAMERA_SWITCH, CalTask.WAIT_X, CalTask.WAIT_Z, CalTask.REVIEW_CALIBRATION)
    }

    override fun onCalCancelTask() = onSelectPanelMode(HudPanelMode.COMPACT)

    override fun onResumeTapCatch() {
        overlayPassThrough = false
        publishHudAndOverlayState()
    }

    private fun handleQuickFlipCamera() {
        // Manual camera confirmation keeps the recorded view aligned with the actual game.
        toast("Finish this measurement before switching cameras.")
    }

    override fun onPlayPrimaryAction() {
        val p = activeProfile ?: return
        if (busy || activeOutlier != null) return
        when {
            calTask == CalTask.CAMERA_SWITCH -> confirmCamera()
            calTask != CalTask.IDLE -> Unit
            roundPlayState == RoundPlayState.WAIT_X -> if (!p.singleButtonMode) beginTargetedX()
            roundPlayState in listOf(RoundPlayState.DRAG_DOT_A, RoundPlayState.DRAG_DOT_B) -> saveDragDotFix()
            roundPlayState != RoundPlayState.IDLE -> Unit
            !usableControlPins(p) -> {
                onSelectPanelMode(HudPanelMode.CALIBRATE)
                onToggleEditAnchors()
            }
            !p.isModelFitted() -> onSelectPanelMode(HudPanelMode.CALIBRATE)
            else -> {
                val target = evaluateAim(p)
                if (!aimReady || !target.allowed) {
                    startAim(p)
                    return
                }
                if (!p.singleButtonMode) startTargetedPlay(p, target)
            }
        }
    }

    private fun startTargetedPlay(p: MachineProfile, target: TargetingSolution) {
        if (!target.allowed) return
        if (!ensureReadyForPress(p)) return
        newRound(p)
        armedShot = target
        roundPlayState = RoundPlayState.STARTING
        publishHudAndOverlayState()
        pressPlay(p) {
            startRoundTimer()
            roundPlayState = RoundPlayState.WAIT_X
            publishHudAndOverlayState()
        }
    }

    override fun onPlaySecondaryAction() {
        if (activeOutlier != null || busy) return
        if (roundPlayState in listOf(RoundPlayState.DRAG_DOT_A, RoundPlayState.DRAG_DOT_B)) {
            advanceAfterDragDot()
        } else if (!roundInProgress()) {
            undoLastCorrection()
        }
    }

    override fun onReAimPrize() {
        if (!roundInProgress()) activeProfile?.takeIf { it.isModelFitted() }?.let(::startAim)
    }

    override fun onDotLagChanged(lagSec: Double) {
        val p = activeProfile ?: return
        if (roundInProgress()) return
        serviceScope.launch {
            val repo = Profiles.get(this@OverlayService)
            val latest = repo.getProfile(p.id) ?: return@launch
            repo.update(latest.copy(dotLagSec = lagSec.coerceIn(0.0, 2.0)))
        }
    }

    private fun newRound(p: MachineProfile) {
        resetRound()
        activeRoundId = System.currentTimeMillis()
        roundProfile = p
    }

    private fun requestCamera(camera: CameraView, startsX: Boolean = false, next: () -> Unit) {
        requestedCamera = camera
        cameraReadyStartsX = startsX
        afterCameraSwitch = next
        calTask = CalTask.CAMERA_SWITCH
        publishHudAndOverlayState()
    }

    private fun confirmCamera() {
        val next = afterCameraSwitch ?: return
        afterCameraSwitch = null
        cameraReadyStartsX = false
        activeCameraView = requestedCamera
        calTask = CalTask.CAMERA_SETTLE
        publishHudAndOverlayState()
        val p = roundProfile ?: activeProfile ?: return abortRound()
        scheduleAfter(p.cameraSwitchWaitSec) {
            calTask = CalTask.IDLE
            next()
            publishHudAndOverlayState()
        }
    }

    private fun startCalibration(
        p: MachineProfile,
        live: Boolean = true,
        requestedPlan: CalibrationPlan? = null
    ) {
        if (!ensureReadyForPress(p)) return
        val plan = if (live) null else requestedPlan ?: nextCalibration
        if (!live && plan == null) {
            toast("No suggested hold fits the travel limits and round timer.")
            return
        }
        newRound(p)
        aimReady = false
        calibrationNotice = null
        calibrationIsLive = live
        roundTxSec = plan?.xSec ?: 0.0
        roundTySec = plan?.zSec ?: 0.0
        // Start from the displayed front camera. Changing views is only needed for a measurement.
        activeCameraView = CameraView.A
        calTask = CalTask.WAIT_PLAY
        publishHudAndOverlayState()
    }

    private fun startCalibrationPlay(p: MachineProfile) {
        calTask = CalTask.PRESSING_PLAY
        publishHudAndOverlayState()
        pressPlay(p) {
            startRoundTimer()
            val hasHome = CameraView.entries.all { camera ->
                profileTaps.any { !it.dropped && it.camera == camera && it.nxCount == 0 && it.nyCount == 0 }
            }
            addedHomeMarks = !hasHome
            if (!hasHome) requestCamera(CameraView.A) { calTask = CalTask.HOME_A }
            else {
                calTask = CalTask.WAIT_X
                publishHudAndOverlayState()
            }
        }
    }

    private fun beginCalibrationX() {
        val p = roundProfile ?: return
        lastCalibrationMark = null
        calTask = CalTask.HOLD_X
        if (calibrationIsLive) startManualCalibrationHold(p, Axis.X)
        else {
            publishHudAndOverlayState()
            moveAxis(p, Axis.X, roundTxSec) { captureAfterX(p) }
        }
    }

    private fun captureAfterX(p: MachineProfile) {
        calTask = CalTask.SETTLE_X
        publishHudAndOverlayState()
        scheduleAfter(maxOf(p.waitBeforeTapSec, p.axisGapSec)) {
            if (activeCameraView == CameraView.A) {
                calTask = CalTask.AFTER_X_A
                publishHudAndOverlayState()
            } else requestCamera(CameraView.A) { calTask = CalTask.AFTER_X_A }
        }
    }

    private fun beginCalibrationZ() {
        val p = roundProfile ?: return
        if (zHoldCannotFit()) {
            abortRound("Too little time for Z. Start a fresh game.")
            return
        }
        lastCalibrationMark = null
        calTask = CalTask.HOLD_Z
        if (calibrationIsLive) startManualCalibrationHold(p, Axis.Z)
        else {
            publishHudAndOverlayState()
            moveAxis(p, Axis.Z, roundTySec) { captureAfterZ(p) }
        }
    }

    private fun captureAfterZ(p: MachineProfile) {
        calTask = CalTask.SETTLE_Z
        publishHudAndOverlayState()
        finishMotion(p) {
            calTask = CalTask.AFTER_Z_B
            publishHudAndOverlayState()
        }
    }

    private fun zHoldCannotFit(): Boolean {
        if (calTask !in listOf(CalTask.WAIT_Z, CalTask.AFTER_X_A, CalTask.AFTER_X_B, CalTask.CAMERA_SWITCH) ||
            panelMode != HudPanelMode.CALIBRATE || roundSxSec <= 0 || roundSySec > 0
        ) return false
        val p = roundProfile ?: return false
        val remaining = remainingRoundSec() ?: return false
        val required = if (calibrationIsLive) {
            0.58 + (if (p.tmaxYSec == null) p.humanStopReactionSec else 0.0)
        } else (PressMath.secondsToMillis(roundTySec) + PRESS_DISPATCH_MS) / 1000.0
        val drop = if (p.singleButtonMode) 0.0 else p.settleBeforeDropSec + (PLAY_TAP_MS + PRESS_DISPATCH_MS) / 1000.0
        return remaining < required + drop
    }

    private fun startManualCalibrationHold(p: MachineProfile, axis: Axis) {
        val anchor = (if (axis == Axis.X) CalibrationSchedule.xAnchor(p) else CalibrationSchedule.yAnchor(p))
            ?: return abortRound("Place the control pin first.")
        val point = p.anchorPoint(anchor) ?: return abortRound("Place the control pin first.")
        if (!directionPresses.take(axis)) return abortRound("This direction was already used.")
        val declaredLimit = if (axis == Axis.X) p.tmaxXSec else p.tmaxYSec
        val reserve = if (axis == Axis.X) maxOf(p.waitBeforeTapSec, p.axisGapSec) + p.cameraSwitchWaitSec + 0.5 else 0.0
        val drop = if (p.singleButtonMode) 0.0 else p.settleBeforeDropSec + PLAY_TAP_MS / 1000.0
        val available = (remainingRoundSec() ?: p.roundTimerSec) - reserve - drop - 0.15
        val limitMs = TravelHold.limitMs(available, declaredLimit)
            ?: return abortRound("Too little time for this hold. Start a fresh game.")
        val hold = ManualHold(axis)
        val currentSession = session
        manualHold = hold
        dispatchingControl = true
        removeControlPatch()
        publishHudAndOverlayState()
        // Let the initiating touch finish and let the new HUD layout reach the window manager.
        handler.postDelayed({
            if (session != currentSession || manualHold !== hold) return@postDelayed
            if (AppForegroundState.overlaySuspended.value) return@postDelayed abortRound("Return to the game and start again.")
            if (!isOnScreen(point)) return@postDelayed abortRound("The control pin is off-screen. Place it again.")
            if (hold.stopRequested || hudCovers(point)) {
                abortRound(if (hold.stopRequested) "The hold was stopped before it started. Start a fresh game."
                    else "Move the panel away from the game control and start again.")
                return@postDelayed
            }
            val started = PressEngine.startContinuousHold(this, anchor, point, limitMs) { elapsed, cancelled ->
                // Android may report a cancellation before the Stop touch is delivered to the HUD.
                handler.postDelayed(finishHold@{
                    dispatchingControl = false
                    if (session != currentSession || manualHold !== hold || hud == null) {
                        if (hud != null) publishHudAndOverlayState()
                        return@finishHold
                    }
                    manualHold = null
                    val travel = TravelHold.measurementSec(elapsed, limitMs, declaredLimit, hold.stopRequested,
                        cancelled, p.humanStopReactionSec)
                    if (travel == null) {
                        val message = when {
                            hold.stopRequested -> "The hold was too short to measure travel. Start a fresh game."
                            cancelled -> "Hold interrupted. Start a fresh game and use Stop to end the hold."
                            else -> "The hold reached the round time limit. Start a fresh game."
                        }
                        abortRound(message)
                        return@finishHold
                    }
                    if (axis == Axis.X) {
                        roundSxSec = travel
                        if (declaredLimit == null) learntXLimit = travel
                        captureAfterX(p)
                    } else {
                        roundSySec = travel
                        if (declaredLimit == null) learntZLimit = travel
                        captureAfterZ(p)
                    }
                }, if (cancelled) 150L else 0L)
            }
            if (!started) abortRound("The hold could not start. Check Accessibility and start a fresh game.")
        }, 80L)
    }

    override fun onStopCalibrationHold() {
        val hold = manualHold ?: return
        if (hold.stopRequested) return
        hold.stopRequested = true
        releaseManualIfActive()
        publishHudAndOverlayState()
    }

    private fun releaseManualIfActive() {
        if (manualHold == null || !PressEngine.isPressing.value) return
        val view = hud ?: return
        PressEngine.stopContinuousHold {
            if (!view.isAttachedToWindow || !view.isShown || !Settings.canDrawOverlays(this) ||
                AppForegroundState.overlaySuspended.value
            ) null else {
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                // Use the HUD's upper-left padding at the current window position.
                AnchorPoint(location[0] + dp(3).toFloat(), location[1] + dp(3).toFloat()).takeIf(::isOnScreen)
            }
        }
    }

    private fun startAim(p: MachineProfile) {
        resetRound()
        aimReady = false
        roundProfile = p
        requestCamera(CameraView.A) {
            calTask = CalTask.PRIZE_LEFT_EDGE
        }
    }

    private fun handleCalibrationSkipTap() {
        if (calTask == CalTask.HOME_A) advanceHome(CameraView.A)
        else if (calTask == CalTask.HOME_B) advanceHome(CameraView.B)
        publishHudAndOverlayState()
    }

    private fun advanceHome(camera: CameraView) {
        when (camera) {
            CameraView.A -> requestCamera(CameraView.B) { calTask = CalTask.HOME_B }
            CameraView.B -> requestCamera(CameraView.A, startsX = true) { beginCalibrationX() }
        }
    }

    private fun handleCalibrationScreenTap(rawX: Float, rawY: Float, mode: TapTargetMode) {
        if (expireTimedRoundIfNeeded() || busy) return
        val p = roundProfile ?: return
        val request = currentTapRequest() ?: return
        val x = rawX.toDouble()
        DebugLogStore.info(this, "MEASUREMENT", "round=$activeRoundId camera=$activeCameraView step=$calTask u=$x")
        when (calTask) {
            CalTask.PRIZE_LEFT_EDGE, CalTask.CLAW_LEFT_EDGE -> {
                widthFirstEdgeU = x
                calTask = if (calTask == CalTask.PRIZE_LEFT_EDGE) CalTask.PRIZE_RIGHT_EDGE else CalTask.CLAW_RIGHT_EDGE
            }
            CalTask.PRIZE_RIGHT_EDGE, CalTask.CLAW_RIGHT_EDGE -> {
                val left = widthFirstEdgeU ?: return
                if (x <= left) {
                    toast("Mark the edge to the right of the first point.")
                    return
                }
                widthFirstEdgeU = null
                if (calTask == CalTask.PRIZE_RIGHT_EDGE) {
                    aimA = AnchorPoint(((x + left) / 2).toFloat(), rawY)
                    aimWidth = x - left
                    requestCamera(CameraView.B) { calTask = CalTask.AIM_B }
                } else {
                    val resume = resumeTapTaskAfterRuler ?: return
                    resumeTapTaskAfterRuler = null
                    roundProfile = if (activeCameraView == CameraView.A) p.copy(clawWidthPx = x - left)
                        else p.copy(clawWidthCamBPx = x - left)
                    calTask = resume
                }
            }
            CalTask.AIM_B -> {
                val front = aimA ?: return
                val width = aimWidth ?: return
                saveMeasurements(p, emptyList(), refit = false, update = {
                    it.copy(prizeTapAx = front.x.toDouble(), prizeTapAy = front.y,
                        prizeTapBx = x, prizeTapBy = rawY, prizeWidthPx = width)
                }) { aimReady = true }
            }
            else -> {
                val camera = request.camera ?: return
                val u = FitMath.applyEdgeRuler(x, mode, p.clawWidth(camera))
                if (u == null) {
                    resumeTapTaskAfterRuler = calTask
                    calTask = CalTask.CLAW_LEFT_EDGE
                    toast("With the claw fully visible, mark both edges first.")
                    publishHudAndOverlayState()
                    return
                }
                val nx = if (roundSxSec > 0) 1 else 0
                val nz = if (roundSySec > 0) 1 else 0
                lastCalibrationMark = CalibrationMark(calTask, camera)
                calibrationSamples += CalibrationTapRow(
                    profileId = p.id, camera = camera, sxSec = roundSxSec, nxCount = nx,
                    sySec = roundSySec, nyCount = nz, uPx = u,
                    txThisRoundSec = roundSxSec, tyThisRoundSec = roundSySec, roundId = activeRoundId,
                    tapSource = "CAL_${mode.name}", timestampMs = System.currentTimeMillis()
                )
                roundProfile = if (camera == CameraView.A) p.copy(lastTapYaPx = rawY) else p.copy(lastTapYbPx = rawY)
                when (calTask) {
                    CalTask.HOME_A, CalTask.HOME_B -> advanceHome(camera)
                    CalTask.AFTER_X_A -> requestCamera(CameraView.B) { calTask = CalTask.AFTER_X_B }
                    CalTask.AFTER_X_B -> calTask = CalTask.WAIT_Z
                    CalTask.AFTER_Z_B -> requestCamera(CameraView.A) { calTask = CalTask.AFTER_Z_A }
                    CalTask.AFTER_Z_A -> calTask = CalTask.REVIEW_CALIBRATION
                    else -> Unit
                }
            }
        }
        publishHudAndOverlayState()
    }

    private fun finishCalibration() {
        val current = roundProfile ?: return
        val xLimit = learntXLimit
        val zLimit = learntZLimit
        saveMeasurements(current, calibrationSamples.toList(), refit = true, update = {
            it.copy(lastTapYaPx = current.lastTapYaPx, lastTapYbPx = current.lastTapYbPx,
                clawWidthPx = current.clawWidthPx, clawWidthCamBPx = current.clawWidthCamBPx,
                tmaxXSec = it.tmaxXSec ?: xLimit, tmaxYSec = it.tmaxYSec ?: zLimit)
        })
    }

    private fun isOnScreen(point: AnchorPoint): Boolean {
        val screen = screenSize()
        return point.isInside(screen.x, screen.y)
    }

    private fun hudCovers(point: AnchorPoint): Boolean {
        val view = hud?.takeIf { it.isShown } ?: return false
        val origin = IntArray(2)
        view.getLocationOnScreen(origin)
        return point.x >= origin[0] && point.x < origin[0] + view.width &&
            point.y >= origin[1] && point.y < origin[1] + view.height
    }

    private fun pressPlay(p: MachineProfile, next: () -> Unit) {
        if (!directionPresses.start()) return
        pressOnce(p, ButtonAnchor.PLAY, PLAY_TAP_MS) { next() }
    }

    private fun beginTargetedX() {
        val p = roundProfile ?: return
        val x = armedShot?.txSec ?: return
        if (targetedXCannotFit()) return abortRound("Too little time for both holds. Start a fresh game.")
        roundPlayState = RoundPlayState.HOLDING_X
        publishHudAndOverlayState()
        moveAxis(p, Axis.X, x, animate = true) {
            roundPlayState = RoundPlayState.GAP_XZ
            publishHudAndOverlayState()
            scheduleAfter(p.axisGapSec) {
                if (p.singleButtonMode) {
                    roundPlayState = RoundPlayState.WAIT_Z
                    publishHudAndOverlayState()
                } else beginTargetedZ()
            }
        }
    }

    private fun targetedXCannotFit(): Boolean {
        val p = roundProfile ?: return false
        val x = armedShot?.txSec ?: return false
        val z = armedShot?.tySec ?: return false
        val remaining = remainingRoundSec() ?: return false
        return targetedHoldBudget(p, x, z) > remaining
    }

    private fun targetedZCannotFit(): Boolean {
        val p = roundProfile ?: return false
        val hold = armedShot?.tySec ?: return false
        val remaining = remainingRoundSec() ?: return false
        val drop = if (p.singleButtonMode) 0.0 else p.settleBeforeDropSec + (PLAY_TAP_MS + PRESS_DISPATCH_MS) / 1000.0
        return (PressMath.secondsToMillis(hold) + PRESS_DISPATCH_MS) / 1000.0 + drop > remaining
    }

    private fun beginTargetedZ() {
        val p = roundProfile ?: return
        val z = armedShot?.tySec ?: return
        if (targetedZCannotFit()) return abortRound("Too little time for Z. Start a fresh game.")
        roundPlayState = RoundPlayState.HOLDING_Z
        publishHudAndOverlayState()
        moveAxis(p, Axis.Z, z, animate = true) {
            roundPlayState = RoundPlayState.SETTLING
            publishHudAndOverlayState()
            finishMotion(p) { enterDragDot(activeCameraView) }
        }
    }

    private fun finishMotion(p: MachineProfile, next: () -> Unit) {
        if (p.singleButtonMode) {
            // Releasing Z triggers the drop on the shared control.
            stopRoundTimer()
            scheduleAfter(p.waitBeforeTapSec, next)
        } else {
            scheduleAfter(p.settleBeforeDropSec) {
                pressOnce(p, ButtonAnchor.DROP, PLAY_TAP_MS) {
                    stopRoundTimer()
                    scheduleAfter(p.waitBeforeTapSec, next)
                }
            }
        }
    }

    private fun moveAxis(p: MachineProfile, axis: Axis, seconds: Double, animate: Boolean = false, next: () -> Unit) {
        val anchor = (if (axis == Axis.X) CalibrationSchedule.xAnchor(p) else CalibrationSchedule.yAnchor(p))
            ?: return abortRound("Place the control pin first.")
        val duration = PressMath.secondsToMillis(seconds)
        if (!directionPresses.take(axis)) return abortRound("This direction was already used. Start a new game.")
        if (animate) startDotAnimation(p, axis, duration)
        pressOnce(p, anchor, duration) { record ->
            // Callback elapsed time includes Android dispatch and callback overhead.
            // A completed gesture's programmed duration is the hold the model can reproduce.
            val hold = record.requestedMs / 1000.0
            if (axis == Axis.X) roundSxSec = hold else roundSySec = hold
            if (animate) publishOverlayOnly()
            next()
        }
    }

    private fun pressOnce(p: MachineProfile, anchor: ButtonAnchor, durationMs: Long, next: (PressRecord) -> Unit) {
        if (expireTimedRoundIfNeeded()) return
        if (remainingRoundSec()?.let { (durationMs + PRESS_DISPATCH_MS) / 1000.0 > it } == true) {
            abortRound("Too little round time left for this hold. Start a fresh game.")
            return
        }
        val point = p.anchorPoint(anchor) ?: return abortRound("Place the ${anchor.displayName} pin first.")
        val currentSession = session
        dispatchingControl = true
        removeControlPatch()
        val dispatch = Runnable {
            if (currentSession != session || expireTimedRoundIfNeeded()) {
                dispatchingControl = false
                publishHudAndOverlayState()
                return@Runnable
            }
            val problem = when {
                AppForegroundState.overlaySuspended.value -> "Return to the game before pressing the control."
                !isOnScreen(point) -> "The control pin is off-screen. Place it again."
                hudCovers(point) -> "Move the panel away from the game control and start again."
                else -> null
            }
            if (problem != null) {
                dispatchingControl = false
                abortRound(problem)
                return@Runnable
            }
            PressEngine.press(this, anchor, point, durationMs, p.pressAccuracyTargetMs) { record ->
                handler.post {
                    dispatchingControl = false
                    if (hud == null) return@post
                    if (currentSession != session || expireTimedRoundIfNeeded()) {
                        publishHudAndOverlayState()
                        return@post
                    }
                    if (record.cancelled || record.failureReason != null) {
                        abortRound("The hold was interrupted. Finish or reset this game before starting again.")
                    } else next(record)
                }
            }
        }
        // Give Android one frame to remove the touch window before injecting at the same point.
        handler.postDelayed(dispatch, PRESS_DISPATCH_MS)
    }

    private fun startDotAnimation(p: MachineProfile, axis: Axis, durationMs: Long) {
        val start = SystemClock.elapsedRealtimeNanos()
        val hold = durationMs / 1000.0
        for (camera in CameraView.entries) {
            val from = TargetMath.predictU(p, camera, roundSxSec, if (axis == Axis.X) 0 else 1, 0.0, 0) ?: continue
            val to = if (axis == Axis.X) TargetMath.predictU(p, camera, hold, 1, 0.0, 0)
                else TargetMath.predictU(p, camera, roundSxSec, 1, hold, 1)
            dotAnimations.getOrPut(camera, ::mutableListOf).add(
                DotAnimSegment(from, to ?: from, start, start + durationMs * 1_000_000)
            )
        }
        handler.removeCallbacks(dotAnimTick)
        handler.post(dotAnimTick)
    }

    private fun enterDragDot(camera: CameraView) {
        val p = roundProfile ?: return
        val prediction = TargetMath.predictU(p, camera, roundSxSec, 1, roundSySec, 1)
            ?: return abortRound("No prediction is available for this camera.")
        dragPredictedU = prediction
        dragCurrentU = prediction
        roundPlayState = if (camera == CameraView.A) RoundPlayState.DRAG_DOT_A else RoundPlayState.DRAG_DOT_B
        publishHudAndOverlayState()
    }

    private fun saveDragDotFix() {
        if (busy || activeOutlier != null || calTask != CalTask.IDLE) return
        val p = roundProfile ?: return
        val camera = when (roundPlayState) {
            RoundPlayState.DRAG_DOT_A -> CameraView.A
            RoundPlayState.DRAG_DOT_B -> CameraView.B
            else -> return
        }
        val miss = dragCurrentU - dragPredictedU
        DebugLogStore.info(this, "CORRECTION",
            "round=$activeRoundId camera=$camera predicted=$dragPredictedU measured=$dragCurrentU miss=$miss")
        val row = CalibrationTapRow(
            profileId = p.id, camera = camera, sxSec = roundSxSec, nxCount = 1,
            sySec = roundSySec, nyCount = 1, uPx = dragCurrentU, txThisRoundSec = roundSxSec,
            tyThisRoundSec = roundSySec, roundId = activeRoundId, tapSource = "DRAG_DOT",
            timestampMs = System.currentTimeMillis(), predictionMissPx = miss, predictionPrizeWidthPx = p.prizeWidthPx
        )
        val recent = profileTaps.filter { !it.dropped && it.camera == camera }
            .mapNotNull { it.predictionMissPx }.takeLast(p.scoreWindowSize)
        if (TargetMath.isCorrectionOutlier(miss, recent, p.outlierMedianMultiplier)) {
            activeOutlier = PendingOutlier(0, String.format(Locale.US, "This mark is %+.0f px from the prediction. Keep it?", miss), row)
            publishHudAndOverlayState()
        } else {
            correctionSamples += row
            advanceAfterDragDot()
        }
    }

    private fun advanceAfterDragDot() {
        if (activeOutlier != null || busy || calTask != CalTask.IDLE ||
            roundPlayState !in listOf(RoundPlayState.DRAG_DOT_A, RoundPlayState.DRAG_DOT_B)
        ) return
        val p = roundProfile ?: return
        // Every shot starts review on the camera that was already on screen.
        val first = correctionReviewStart ?: activeCameraView.also { correctionReviewStart = it }
        if (activeCameraView == first) {
            roundPlayState = RoundPlayState.SAVING
            requestCamera(if (first == CameraView.A) CameraView.B else CameraView.A) { enterDragDot(requestedCamera) }
        } else {
            val samples = correctionSamples.toList()
            val x = roundSxSec
            val z = roundSySec
            saveMeasurements(p, samples, refit = samples.isNotEmpty(), update = {
                it.copy(coverageMask = TargetMath.updateCoverageMask(
                    it.coverageMask, x, z, it.tmaxXSec, it.tmaxYSec
                ))
            })
        }
    }

    private var correctionReviewStart: CameraView? = null

    private fun lastCorrectionRows(): List<CalibrationTapRow> {
        val rows = profileTaps.filter { !it.dropped && it.tapSource == "DRAG_DOT" }
        val lastRound = rows.lastOrNull()?.roundId ?: return emptyList()
        return rows.filter { it.roundId == lastRound }
    }

    private fun undoLastCorrection() {
        val p = activeProfile ?: return
        val rows = lastCorrectionRows()
        if (rows.isEmpty()) return
        val backup = p.correctionBackup?.takeIf { it.roundId == rows.first().roundId }
        saveMeasurements(p, emptyList(), refit = backup == null, removeIds = rows.map { it.id },
            update = { backup?.restore(it) ?: it }) {
            learningNote = when {
                backup != null -> "Previous calibration restored."
                activeProfile?.isModelFitted() == true -> "Last correction removed."
                else -> "Last correction removed. Take more calibration marks before aiming."
            }
        }
    }

    override fun onCalOutlierDecision(drop: Boolean) {
        val review = activeOutlier ?: return
        activeOutlier = null
        if (review.correction != null) {
            if (!drop) correctionSamples += review.correction
            advanceAfterDragDot()
        } else {
            val p = activeProfile ?: return
            reviewedOutlierTapIds += review.tapId
            saveMeasurements(p, emptyList(), refit = true, removeIds = if (drop) listOf(review.tapId) else emptyList(),
                correctionRoundId = review.refitRoundId)
        }
    }

    private fun saveMeasurements(
        profile: MachineProfile,
        samples: List<CalibrationTapRow>,
        refit: Boolean,
        removeIds: List<Long> = emptyList(),
        correctionRoundId: Long? = samples.firstOrNull { it.tapSource == "DRAG_DOT" }?.roundId,
        update: (MachineProfile) -> MachineProfile = { it },
        done: () -> Unit = {}
    ) {
        val currentSession = session
        busy = true
        calTask = CalTask.SAVING
        publishHudAndOverlayState()
        serviceScope.launch {
            val repo = Profiles.get(this@OverlayService)
            try {
                val reviewed = reviewedOutlierTapIds.toSet()
                var rows = emptyList<CalibrationTapRow>()
                var fit: TwoCameraFitResult? = null
                var flagged: PendingOutlier? = null
                var keptPrevious = false
                val updated = repo.updateCalibration(profile.id, samples, removeIds) { old, saved ->
                    rows = saved
                    val next = update(old)
                    fit = if (refit) FitMath.fitBoth(saved, next) else null
                    flagged = fit?.let { firstOutlier(it, saved, reviewed) }?.copy(refitRoundId = correctionRoundId)
                    val score = FitMath.verifiedScore(saved, next)
                    val result = fit
                    val correctionPresent = correctionRoundId != null &&
                        saved.any { it.roundId == correctionRoundId && it.tapSource == "DRAG_DOT" }
                    val backup = if (correctionPresent && correctionRoundId != null)
                        old.correctionBackup?.takeIf { it.roundId == correctionRoundId }
                            ?: CorrectionModelBackup.capture(old, correctionRoundId)
                        else if (refit && flagged == null) null else next.correctionBackup
                    val scored = next.copy(calibrationScore = score, correctionBackup = backup)
                    keptPrevious = flagged == null && correctionPresent && correctionRoundId != null && old.isModelFitted() &&
                        CorrectionLearning.worsensValidation(old, saved, correctionRoundId)
                    if (result != null && flagged == null && !keptPrevious) {
                        if (removeIds.isNotEmpty() && (result.fitA == null || result.fitB == null || result.modelError != null))
                            scored.withoutFit()
                        else applyFit(scored, result, saved)
                    } else scored
                }
                if (currentSession != session) return@launch
                if (updated == null) {
                    abortRound("The machine profile was removed.")
                    return@launch
                }
                activeProfile = updated
                profileTaps = rows
                syncRoundProgressFromTaps(rows)
                resetRound()
                activeOutlier = flagged
                if (correctionRoundId != null && flagged == null) {
                    learningNote = if (keptPrevious) "Previous calibration kept. The new fit scored worse on earlier shots."
                        else "Correction saved. You can undo the last fix."
                }
                if (flagged == null && !keptPrevious) fit?.let(::reportFit)
                done()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DebugLogStore.warning(this@OverlayService, "SAVE_FAILED", error.javaClass.simpleName)
                if (currentSession == session) abortRound("Couldn't save the measurements.")
            } finally {
                if (currentSession == session) {
                    busy = false
                    publishHudAndOverlayState()
                } else if (!busy) {
                    publishHudAndOverlayState()
                }
            }
        }
    }

    private fun firstOutlier(
        fit: TwoCameraFitResult,
        rows: List<CalibrationTapRow>,
        reviewed: Set<Long>
    ): PendingOutlier? {
        val id = listOfNotNull(fit.fitA, fit.fitB).flatMap { it.outlierRowIds }
            .firstOrNull { it !in reviewed } ?: return null
        val row = rows.firstOrNull { it.id == id } ?: return null
        return PendingOutlier(id, "A stored mark in ${cameraName(row.camera)} is far from the fit. Keep it?")
    }

    private fun applyFit(p: MachineProfile, fit: TwoCameraFitResult, rows: List<CalibrationTapRow>): MachineProfile {
        val a = fit.fitA
        val b = fit.fitB
        if (a == null || b == null || fit.modelError != null) return p
        return p.copy(
            hA = a.h, a = a.a, b = a.b, pA = a.p, qA = a.q,
            hB = b.h, d = b.a, e = b.b, pB = b.p, qB = b.q,
            calibrationScore = fit.scoreOutOf10,
            modelProvisional = fit.quality != FitQuality.FULL_OLS,
            wobbleSigmaPx = FitMath.repeatWobble(rows)
        )
    }

    private fun reportFit(fit: TwoCameraFitResult) {
        val problem = fit.modelError ?: listOfNotNull(fit.errorA, fit.errorB).joinToString(" · ")
        if (problem.isNotBlank()) {
            calibrationNotice = if (fit.modelError != null) "Use two different camera views, then try calibration again."
                else "More marks needed. If the claw is hidden at the start, capture another game with different holds."
            toast(problem)
        } else calibrationNotice = null
        fit.warnings.forEach { DebugLogStore.warning(this, "FIT_WARN", it) }
        fit.warnings.firstOrNull()?.let(::toast)
    }

    private fun ensureReadyForPress(p: MachineProfile): Boolean {
        if (!PressEngine.isServiceReady() || PressEngine.isPressing.value) {
            toast("Enable Accessibility and wait for any active gesture to finish.")
            return false
        }
        if (AppForegroundState.overlaySuspended.value) {
            toast("Return to the game first.")
            return false
        }
        if (!p.requiredAnchorsPlaced()) {
            toast("Place and lock the control pin first.")
            return false
        }
        if (!usableControlPins(p)) {
            toast("A control pin is off-screen. Reposition the pins for this screen.")
            return false
        }
        return true
    }

    private fun usableControlPins(p: MachineProfile): Boolean =
        p.requiredAnchorsPlaced() && p.visibleAnchors().all { p.anchorPoint(it)?.let(::isOnScreen) == true }

    private fun roundInProgress(): Boolean =
        busy || activeOutlier != null || calTask != CalTask.IDLE || roundPlayState != RoundPlayState.IDLE

    private fun resetRound() {
        session++
        releaseManualIfActive()
        if (manualHold != null) dispatchingControl = false
        manualHold = null
        lastCalibrationMark = null
        addedHomeMarks = false
        learntXLimit = null
        learntZLimit = null
        calibrationIsLive = false
        pendingTaskRunnable?.let(handler::removeCallbacks)
        pendingTaskRunnable = null
        handler.removeCallbacks(dotAnimTick)
        stopRoundTimer()
        overlayPassThrough = false
        afterCameraSwitch = null
        cameraReadyStartsX = false
        calTask = CalTask.IDLE
        roundPlayState = RoundPlayState.IDLE
        roundProfile = null
        roundSxSec = 0.0
        roundSySec = 0.0
        directionPresses = DirectionPresses()
        calibrationSamples.clear()
        correctionSamples.clear()
        correctionReviewStart = null
        dotAnimations.clear()
        activeOutlier = null
        widthFirstEdgeU = null
        resumeTapTaskAfterRuler = null
        aimA = null
        aimWidth = null
        busy = false
        if (armedShot != null) aimReady = false
        armedShot = null
    }

    private fun abortRound(message: String = "Round cancelled. Finish or reset the game before starting again.") {
        resetRound()
        aimReady = false
        toast(message)
        publishHudAndOverlayState()
    }

    private fun scheduleAfter(seconds: Double, action: () -> Unit) {
        pendingTaskRunnable?.let(handler::removeCallbacks)
        val currentSession = session
        val task = Runnable {
            pendingTaskRunnable = null
            if (session == currentSession && !expireTimedRoundIfNeeded()) action()
        }
        pendingTaskRunnable = task
        handler.postDelayed(task, PressMath.secondsToMillis(seconds).coerceAtLeast(0L))
    }

    private fun startRoundTimer() {
        roundGoNanos = SystemClock.elapsedRealtimeNanos()
        handler.post(roundTimerTick)
    }

    private fun stopRoundTimer() {
        roundGoNanos = null
        handler.removeCallbacks(roundTimerTick)
    }

    private fun remainingRoundSec(): Double? {
        val start = roundGoNanos ?: return null
        val limit = roundProfile?.roundTimerSec ?: return null
        return limit - (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000_000.0
    }

    private fun expireTimedRoundIfNeeded(): Boolean {
        if (remainingRoundSec()?.let { it <= 0.0 } != true) return false
        abortRound("Round timer expired. Start a fresh game.")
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
        val hudH = if (hudParams.height > 0) hudParams.height else (hud?.height ?: 0).takeIf { it > 0 } ?: dp(160)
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
            .setContentText("Game controls are active")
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
