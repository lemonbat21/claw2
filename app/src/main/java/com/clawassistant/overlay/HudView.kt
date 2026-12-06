package com.clawassistant.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.clawassistant.R
import com.clawassistant.audio.SoundFx
import com.clawassistant.hud.HudPanelMode
import com.clawassistant.hud.HudState
import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.ProfileRules
import com.clawassistant.theme.HudTheme
import com.clawassistant.ui.UiHelpers
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/**
 * Remastered compact floating HUD: wraps its content with zero wasted empty space,
 * generous >=42dp touch targets, readable 11-13sp terminal text, 5-step visual
 * Calibration Wizard, and 2-camera Aim & Play runner.
 */
class HudView(context: Context) : FrameLayout(context) {

    interface Listener {
        fun onGestureStart()
        fun onDrag(totalDx: Int, totalDy: Int)
        fun onResize(totalDx: Int, totalDy: Int)
        fun onGestureEnd()
        fun onMinimise()
        fun onExpand()
        fun onSelectPanelMode(mode: HudPanelMode)
        fun onToggleEditAnchors()
        fun onToggleMarksVisible()
        fun onTestPressAnchor(anchor: ButtonAnchor)
        // Calibration wizard
        fun onCalJumpStep(stepIndex: Int)
        fun onCalPrimaryAction()
        fun onCalSecondaryAction()
        fun onCalStopWallHold()
        fun onCalOutlierDecision(drop: Boolean)
        fun onCalCancelTask()
        fun onResumeTapCatch()
        // Aim & Play
        fun onPlayPrimaryAction()
        fun onPlaySecondaryAction()
        fun onReAimPrize()
        fun onToggleActiveCamera()
        fun onDotLagChanged(lagSec: Double)
        fun onOpenApp()
        fun onOpenSettings()
    }

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var lastRenderedState: HudState? = null
    private var currentScale = 1.0f

    private val panel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val bubble = FrameLayout(context)
    private val titleBar = LinearLayout(context)
    private val dragLabel = TextView(context)
    private val scorePill = TextView(context)
    private val minimiseBtn = TextView(context)

    // Compact mode views
    private val compactSection = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val compactStatus = TextView(context)
    private val compactPressSummary = TextView(context)
    private val compactEditBtn = TextView(context)
    private val compactCalBtn = TextView(context)
    private val compactPlayBtn = TextView(context)
    private val compactToolsBtn = TextView(context)

    // Calibration wizard views
    private val calSection = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val calStepChips = mutableListOf<TextView>()
    private val calTitleText = TextView(context)
    private val calMetaText = TextView(context)
    private val calOutlierRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val calKeepBtn = TextView(context)
    private val calDropBtn = TextView(context)
    private val calPrimaryBtn = TextView(context)
    private val calActionRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val calSecondaryBtn = TextView(context)
    private val calFitBtn = TextView(context)
    private val calCloseBtn = TextView(context)

    // Aim & Play views
    private val playSection = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val playSummaryText = TextView(context)
    private val playWarningText = TextView(context)
    private val playCamBtn = TextView(context)
    private val playPrimaryBtn = TextView(context)
    private val playSecondaryBtn = TextView(context)
    private val playReAimBtn = TextView(context)
    private val playBackBtn = TextView(context)

    // Tools drawer views
    private val toolsSection = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val toolsTestRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val toolsTestButtons = LinkedHashMap<ButtonAnchor, TextView>()
    private val toolsMarksBtn = TextView(context)
    private val toolsLagLabel = TextView(context)
    private val toolsLagBar = SeekBar(context)
    private val toolsAppBtn = TextView(context)
    private val toolsSettingsBtn = TextView(context)
    private val toolsBackBtn = TextView(context)

    private val resizeHandle = WidthResizeView(context)
    private var backgroundAlpha = HudTheme.OPACITY_DEFAULT / 100f
    private var updatingSeekBar = false
    private var stopOnDownActive = false
    private var passThroughActive = false

    init {
        buildTitleBar()
        buildCompactSection()
        buildCalSection()
        buildPlaySection()
        buildToolsSection()

        panel.addView(titleBar, LinearLayout.LayoutParams(MATCH, WRAP))
        panel.addView(compactSection, LinearLayout.LayoutParams(MATCH, WRAP))
        panel.addView(calSection, LinearLayout.LayoutParams(MATCH, WRAP))
        panel.addView(playSection, LinearLayout.LayoutParams(MATCH, WRAP))
        panel.addView(toolsSection, LinearLayout.LayoutParams(MATCH, WRAP))

        val footerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(4), dp(3))
        }
        resizeHandle.setGestureTouch(onMove = { dx, dy -> listener?.onResize(dx, dy) })
        footerRow.addView(resizeHandle, LinearLayout.LayoutParams(dp(22), dp(14)))
        panel.addView(footerRow, LinearLayout.LayoutParams(MATCH, WRAP))

        addView(panel, LayoutParams(MATCH, WRAP))
        buildMinimisedBubble()
        addView(bubble, LayoutParams(MATCH, MATCH))

        applyVisualStyle()
    }

    private fun buildTitleBar() {
        titleBar.orientation = LinearLayout.HORIZONTAL
        titleBar.gravity = Gravity.CENTER_VERTICAL
        titleBar.setPadding(dp(10), dp(7), dp(8), dp(7))

        val miniBanana = ImageView(context).apply {
            setImageResource(R.drawable.banana_bubble)
            contentDescription = "Banana HUD"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        titleBar.addView(miniBanana, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
            marginEnd = dp(6)
        })

        styleText(dragLabel, "Default", bold = true)
        dragLabel.maxLines = 1
        dragLabel.setGestureTouch(
            onMove = { dx, dy -> listener?.onDrag(dx, dy) },
            onDoubleTap = { listener?.onMinimise() }
        )
        titleBar.addView(dragLabel, LinearLayout.LayoutParams(0, WRAP, 1f))

        styleText(scorePill, "--/10", bold = true, color = HudTheme.CYAN)
        scorePill.setPadding(dp(6), 0, dp(6), 0)
        scorePill.setGestureTouch(
            onMove = { dx, dy -> listener?.onDrag(dx, dy) },
            onDoubleTap = { listener?.onMinimise() }
        )
        titleBar.addView(scorePill)

        hudButton(minimiseBtn, "—", SoundFx.Effect.BACK, minH = 34) {
            listener?.onMinimise()
        }
        minimiseBtn.setPadding(dp(10), dp(4), dp(10), dp(4))
        titleBar.addView(minimiseBtn, LinearLayout.LayoutParams(WRAP, WRAP))
    }

    private fun buildCompactSection() {
        compactSection.setPadding(dp(10), dp(6), dp(10), dp(4))

        styleText(compactStatus, "READY", bold = true)
        compactStatus.gravity = Gravity.CENTER_VERTICAL
        compactSection.addView(compactStatus, LinearLayout.LayoutParams(MATCH, WRAP))

        styleText(compactPressSummary, "", color = HudTheme.GREEN_SOFT)
        compactPressSummary.visibility = GONE
        compactSection.addView(compactPressSummary, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = dp(2)
        })

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hudButton(compactEditBtn, "BUTTONS", SoundFx.Effect.TOGGLE) { listener?.onToggleEditAnchors() }
        hudButton(compactCalBtn, "CALIBRATE", SoundFx.Effect.JUMP) {
            listener?.onSelectPanelMode(HudPanelMode.CALIBRATE)
        }
        hudButton(compactPlayBtn, "AIM/PLAY", SoundFx.Effect.CONFIRM) {
            listener?.onSelectPanelMode(HudPanelMode.AIM_PLAY)
        }
        hudButton(compactToolsBtn, "⚙", SoundFx.Effect.CLICK) {
            listener?.onSelectPanelMode(HudPanelMode.TOOLS)
        }

        row.addView(compactEditBtn, weightParams(1f, end = 4))
        row.addView(compactCalBtn, weightParams(1.1f, end = 4))
        row.addView(compactPlayBtn, weightParams(1.1f, end = 4))
        row.addView(compactToolsBtn, LinearLayout.LayoutParams(dp(44), WRAP))
        compactSection.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
    }

    private fun buildCalSection() {
        calSection.setPadding(dp(10), dp(6), dp(10), dp(4))
        calSection.visibility = GONE

        // Visual 5-step progress bar
        val stepsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val stepLabels = listOf("1.BTN", "2.PRZ", "3.WAL", "4.RND", "5.FIT")
        calStepChips.clear()
        stepLabels.forEachIndexed { idx, label ->
            val stepNum = idx + 1
            val chip = TextView(context)
            hudButton(chip, label, SoundFx.Effect.TOGGLE, minH = 34) {
                listener?.onCalJumpStep(stepNum)
            }
            chip.setPadding(dp(2), dp(4), dp(2), dp(4))
            calStepChips += chip
            stepsRow.addView(chip, weightParams(1f, end = if (idx < stepLabels.lastIndex) 3 else 0))
        }
        calSection.addView(stepsRow, LinearLayout.LayoutParams(MATCH, WRAP))

        styleText(calTitleText, "STEP 1/5", bold = true)
        calSection.addView(calTitleText, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        styleText(calMetaText, "", color = HudTheme.GREEN_SOFT)
        calMetaText.visibility = GONE
        calSection.addView(calMetaText, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(3) })

        // Outlier prompt buttons
        calOutlierRow.visibility = GONE
        hudButton(calKeepBtn, "✓ KEEP TAP", SoundFx.Effect.CONFIRM) { listener?.onCalOutlierDecision(false) }
        hudButton(calDropBtn, "✕ DROP TAP", SoundFx.Effect.BACK) { listener?.onCalOutlierDecision(true) }
        calOutlierRow.addView(calKeepBtn, weightParams(1f, end = 4))
        calOutlierRow.addView(calDropBtn, weightParams(1f))
        calSection.addView(calOutlierRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        // Big primary wizard action (supports instant ACTION_DOWN stop during wall holds)
        hudButton(calPrimaryBtn, "NEXT STEP", SoundFx.Effect.CONFIRM, minH = 46) {
            if (passThroughActive) {
                listener?.onResumeTapCatch()
            } else if (!stopOnDownActive) {
                listener?.onCalPrimaryAction()
            }
        }
        calPrimaryBtn.setOnTouchListener { v, event ->
            if (stopOnDownActive && event.actionMasked == MotionEvent.ACTION_DOWN) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                SoundFx.play(SoundFx.Effect.BACK)
                listener?.onCalStopWallHold()
                return@setOnTouchListener true
            }
            false
        }
        calSection.addView(calPrimaryBtn, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        // Secondary + Fit + Exit row
        hudButton(calSecondaryBtn, "OPTION", SoundFx.Effect.CLICK) { listener?.onCalSecondaryAction() }
        hudButton(calFitBtn, "RUN FIT", SoundFx.Effect.SPARKLE) { listener?.onCalJumpStep(5) }
        hudButton(calCloseBtn, "EXIT", SoundFx.Effect.BACK) { listener?.onCalCancelTask() }
        calActionRow.addView(calSecondaryBtn, weightParams(1.2f, end = 4))
        calActionRow.addView(calFitBtn, weightParams(1f, end = 4))
        calActionRow.addView(calCloseBtn, weightParams(0.8f))
        calSection.addView(calActionRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
    }

    private fun buildPlaySection() {
        playSection.setPadding(dp(10), dp(6), dp(10), dp(4))
        playSection.visibility = GONE

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        styleText(playSummaryText, "Mark prize in Cam 1 & 2", bold = true)
        headerRow.addView(playSummaryText, LinearLayout.LayoutParams(0, WRAP, 1f))

        hudButton(playCamBtn, "CAM 1", SoundFx.Effect.TOGGLE, minH = 36) {
            listener?.onToggleActiveCamera()
        }
        playCamBtn.setPadding(dp(10), dp(4), dp(10), dp(4))
        headerRow.addView(playCamBtn, LinearLayout.LayoutParams(WRAP, WRAP))
        playSection.addView(headerRow, LinearLayout.LayoutParams(MATCH, WRAP))

        styleText(playWarningText, "", color = HudTheme.AMBER)
        playWarningText.visibility = GONE
        playSection.addView(playWarningText, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(3) })

        hudButton(playPrimaryBtn, "MARK PRIZE", SoundFx.Effect.CONFIRM, minH = 46) {
            if (passThroughActive) {
                listener?.onResumeTapCatch()
            } else {
                listener?.onPlayPrimaryAction()
            }
        }
        playSection.addView(playPrimaryBtn, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        hudButton(playSecondaryBtn, "UNDO", SoundFx.Effect.BACK) { listener?.onPlaySecondaryAction() }
        hudButton(playReAimBtn, "RE-AIM", SoundFx.Effect.JUMP) { listener?.onReAimPrize() }
        hudButton(playBackBtn, "BACK", SoundFx.Effect.BACK) {
            listener?.onSelectPanelMode(HudPanelMode.COMPACT)
        }
        row.addView(playSecondaryBtn, weightParams(1f, end = 4))
        row.addView(playReAimBtn, weightParams(1f, end = 4))
        row.addView(playBackBtn, weightParams(0.85f))
        playSection.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
    }

    private fun buildToolsSection() {
        toolsSection.setPadding(dp(10), dp(6), dp(10), dp(4))
        toolsSection.visibility = GONE

        val testLabel = TextView(context)
        styleText(testLabel, "TEST PRESS & DISPLAY:", bold = true, color = HudTheme.GREEN_SOFT)
        toolsSection.addView(testLabel, LinearLayout.LayoutParams(MATCH, WRAP))

        toolsTestRow.orientation = LinearLayout.HORIZONTAL
        toolsSection.addView(toolsTestRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        styleText(toolsLagLabel, "Dot Video Lag: 0.00s", color = HudTheme.GREEN_SOFT)
        toolsSection.addView(toolsLagLabel, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        val tint = ColorStateList.valueOf(HudTheme.CYAN)
        toolsLagBar.apply {
            max = 200 // 0.00s .. 2.00s in 0.01s steps
            progressTintList = tint
            thumbTintList = tint
            setPadding(0, dp(4), 0, dp(4))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val sec = progress / 100.0
                    toolsLagLabel.text = String.format(Locale.US, "Dot Video Lag: %.2fs", sec)
                    if (fromUser && !updatingSeekBar) listener?.onDotLagChanged(sec)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        toolsSection.addView(toolsLagBar, LinearLayout.LayoutParams(MATCH, WRAP))

        val utilRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        hudButton(toolsMarksBtn, "HIDE PINS", SoundFx.Effect.TOGGLE) { listener?.onToggleMarksVisible() }
        hudButton(toolsAppBtn, "APP", SoundFx.Effect.CLICK) { listener?.onOpenApp() }
        hudButton(toolsSettingsBtn, "SETTINGS", SoundFx.Effect.CLICK) { listener?.onOpenSettings() }
        hudButton(toolsBackBtn, "BACK", SoundFx.Effect.BACK) {
            listener?.onSelectPanelMode(HudPanelMode.COMPACT)
        }
        utilRow.addView(toolsMarksBtn, weightParams(1.1f, end = 4))
        utilRow.addView(toolsAppBtn, weightParams(0.8f, end = 4))
        utilRow.addView(toolsSettingsBtn, weightParams(1f, end = 4))
        utilRow.addView(toolsBackBtn, weightParams(0.8f))
        toolsSection.addView(utilRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
    }

    private fun buildMinimisedBubble() {
        val bubbleIcon = ImageView(context).apply {
            setImageResource(R.drawable.banana_bubble)
            contentDescription = "Expand Banana HUD"
            scaleType = ImageView.ScaleType.FIT_CENTER
            val p = dp(9)
            setPadding(p, p, p, p)
        }
        bubble.addView(bubbleIcon, LayoutParams(MATCH, MATCH))
        bubble.visibility = GONE
        bubble.setGestureTouch(
            onMove = { dx, dy -> listener?.onDrag(dx, dy) },
            onTap = {
                bubble.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                SoundFx.play(SoundFx.Effect.CONFIRM)
                listener?.onExpand()
            }
        )
    }

    fun showState(state: HudState) {
        if (state == lastRenderedState) return
        lastRenderedState = state
        stopOnDownActive = state.calStopOnDown
        passThroughActive = state.overlayPassThrough

        dragLabel.text = "${state.profileName.take(10)} · ${state.placedAnchors}/${state.totalAnchors}"
        scorePill.text = state.calScoreText
            ?: if (state.accessibilityReady) "READY" else "NO ACC"
        scorePill.setTextColor(
            when {
                !state.accessibilityReady -> HudTheme.RED
                state.calScoreText != null -> HudTheme.CYAN
                else -> HudTheme.GREEN
            }
        )

        compactSection.visibility = if (state.panelMode == HudPanelMode.COMPACT) VISIBLE else GONE
        calSection.visibility = if (state.panelMode == HudPanelMode.CALIBRATE) VISIBLE else GONE
        playSection.visibility = if (state.panelMode == HudPanelMode.AIM_PLAY) VISIBLE else GONE
        toolsSection.visibility = if (state.panelMode == HudPanelMode.TOOLS) VISIBLE else GONE

        renderCompact(state)
        renderCalibrate(state)
        renderPlay(state)
        renderTools(state)
        applyTextSizes()
    }

    private fun renderCompact(state: HudState) {
        compactStatus.text = state.statusText
        compactStatus.setTextColor(
            when {
                state.editAnchorsMode || state.isPressing -> HudTheme.CYAN
                !state.accessibilityReady -> HudTheme.AMBER
                else -> HudTheme.GREEN_BRIGHT
            }
        )
        val summary = state.lastPressSummary
        if (summary != null) {
            compactPressSummary.visibility = VISIBLE
            compactPressSummary.text = summary
            compactPressSummary.setTextColor(
                when (state.lastPressWithinTarget) {
                    true -> HudTheme.GREEN_SOFT
                    false -> HudTheme.RED
                    null -> HudTheme.AMBER
                }
            )
        } else {
            compactPressSummary.visibility = GONE
        }
        compactEditBtn.text = if (state.editAnchorsMode) "LOCK" else "BUTTONS"
        styleHudButton(compactEditBtn, highlighted = state.editAnchorsMode)
        styleHudButton(compactCalBtn, highlighted = false)
        styleHudButton(compactPlayBtn, highlighted = state.modelFitted)
    }

    private fun renderCalibrate(state: HudState) {
        calStepChips.forEachIndexed { idx, chip ->
            val stepNum = idx + 1
            val current = stepNum == state.calStepIndex
            val done = stepNum < state.calStepIndex
            styleHudButton(chip, highlighted = current, dim = !current && !done)
        }
        calTitleText.text = state.calOutlierPrompt ?: state.calTaskLabel ?: state.calStepTitle
        calTitleText.setTextColor(if (state.calOutlierPrompt != null) HudTheme.AMBER else HudTheme.GREEN_BRIGHT)

        val metaParts = listOfNotNull(state.calRoundTimerText, state.calCoverageText)
        if (metaParts.isNotEmpty()) {
            calMetaText.visibility = VISIBLE
            calMetaText.text = metaParts.joinToString(" · ")
            calMetaText.setTextColor(if (state.calRoundTimerText != null) HudTheme.CYAN else HudTheme.GREEN_SOFT)
        } else {
            calMetaText.visibility = GONE
        }

        if (state.calOutlierPrompt != null) {
            calOutlierRow.visibility = VISIBLE
            calPrimaryBtn.visibility = GONE
            calActionRow.visibility = GONE
        } else {
            calOutlierRow.visibility = GONE
            calActionRow.visibility = VISIBLE
            if (state.overlayPassThrough) {
                calPrimaryBtn.visibility = VISIBLE
                calPrimaryBtn.text = "🎯 BACK TO TAP"
                styleHudButton(calPrimaryBtn, highlighted = true)
            } else if (state.calPrimaryLabel != null) {
                calPrimaryBtn.visibility = VISIBLE
                calPrimaryBtn.text = state.calPrimaryLabel
                styleHudButton(calPrimaryBtn, highlighted = true, danger = state.calStopOnDown)
            } else {
                calPrimaryBtn.visibility = GONE
            }
            if (state.calSecondaryLabel != null) {
                calSecondaryBtn.visibility = VISIBLE
                calSecondaryBtn.text = state.calSecondaryLabel
            } else {
                calSecondaryBtn.visibility = GONE
            }
            calFitBtn.visibility = if (state.calCanFitNow) VISIBLE else GONE
            calCloseBtn.text = if (state.calShowCancel) "CANCEL" else "DONE"
        }
    }

    private fun renderPlay(state: HudState) {
        val camLabel = if (state.activeCameraView.name == "A") "CAM 1" else "CAM 2"
        playCamBtn.text = camLabel
        styleHudButton(playCamBtn, highlighted = true)

        val prizeStr = "P1:${okMark(state.prizeCamAReady)} P2:${okMark(state.prizeCamBReady)}"
        val holdStr = if (state.targetTxSec != null && state.targetTySec != null) {
            String.format(Locale.US, "X=%.2fs Z=%.2fs", state.targetTxSec, state.targetTySec)
        } else {
            state.coverageGridText
        }
        playSummaryText.text = "$prizeStr · $holdStr"
        playSummaryText.setTextColor(if (state.targetTxSec != null) HudTheme.CYAN else HudTheme.GREEN_BRIGHT)

        val warn = state.targetBlockingError ?: state.targetWarning
        if (warn != null) {
            playWarningText.visibility = VISIBLE
            playWarningText.text = warn
            playWarningText.setTextColor(if (state.targetBlockingError != null) HudTheme.RED else HudTheme.AMBER)
        } else {
            playWarningText.visibility = GONE
        }

        if (state.overlayPassThrough) {
            playPrimaryBtn.visibility = VISIBLE
            playPrimaryBtn.text = "🎯 BACK TO TAP"
            styleHudButton(playPrimaryBtn, highlighted = true)
        } else if (state.playPrimaryLabel != null) {
            playPrimaryBtn.visibility = VISIBLE
            playPrimaryBtn.text = state.playPrimaryLabel
            styleHudButton(playPrimaryBtn, highlighted = true)
        } else {
            playPrimaryBtn.visibility = GONE
        }

        if (state.playSecondaryLabel != null) {
            playSecondaryBtn.visibility = VISIBLE
            playSecondaryBtn.text = state.playSecondaryLabel
        } else {
            playSecondaryBtn.visibility = GONE
        }
        playReAimBtn.visibility = if (state.playSecondaryLabel == null) VISIBLE else GONE
    }

    private fun renderTools(state: HudState) {
        val anchors = state.visibleAnchors
        if (toolsTestButtons.keys.toList() != anchors) {
            toolsTestRow.removeAllViews()
            toolsTestButtons.clear()
            anchors.forEachIndexed { idx, anchor ->
                val b = TextView(context)
                hudButton(b, "TEST ${anchor.shortLabel}", SoundFx.Effect.CLICK) {
                    listener?.onTestPressAnchor(anchor)
                }
                toolsTestButtons[anchor] = b
                toolsTestRow.addView(
                    b,
                    weightParams(1f, end = if (idx < anchors.lastIndex) 4 else 0)
                )
            }
        }
        toolsMarksBtn.text = if (state.anchorsVisible) "HIDE PINS" else "SHOW PINS"
        styleHudButton(toolsMarksBtn, highlighted = !state.anchorsVisible)

        updatingSeekBar = true
        val progress = (state.dotLagSec * 100.0).roundToInt().coerceIn(0, 200)
        if (toolsLagBar.progress != progress) toolsLagBar.progress = progress
        toolsLagLabel.text = String.format(Locale.US, "Dot Video Lag: %.2fs", state.dotLagSec)
        updatingSeekBar = false
    }

    fun applyStyle(opacityPercent: Int, sizeOption: Int, minimised: Boolean) {
        backgroundAlpha = opacityPercent / 100f
        currentScale = HudTheme.TEXT_SCALE[sizeOption.coerceIn(0, 2)]
        applyVisualStyle()
        applyTextSizes()

        panel.visibility = if (minimised) GONE else VISIBLE
        bubble.visibility = if (minimised) VISIBLE else GONE
    }

    private fun applyTextSizes() {
        val s = currentScale
        dragLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        scorePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        minimiseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_LABEL * s)
        compactStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_LABEL * s)
        compactPressSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        calTitleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_LABEL * s)
        calMetaText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        playSummaryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_LABEL * s)
        playWarningText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        toolsLagLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)

        val btnSp = HudTheme.SP_BUTTON * s
        listOf(
            compactEditBtn, compactCalBtn, compactPlayBtn, compactToolsBtn,
            calKeepBtn, calDropBtn, calPrimaryBtn, calSecondaryBtn, calFitBtn, calCloseBtn,
            playCamBtn, playPrimaryBtn, playSecondaryBtn, playReAimBtn, playBackBtn,
            toolsMarksBtn, toolsAppBtn, toolsSettingsBtn, toolsBackBtn
        ).forEach { it.setTextSize(TypedValue.COMPLEX_UNIT_SP, btnSp) }

        calStepChips.forEach { it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f * s) }
        toolsTestButtons.values.forEach { it.setTextSize(TypedValue.COMPLEX_UNIT_SP, btnSp) }
    }

    fun refreshGlow() = applyVisualStyle()

    private fun applyVisualStyle() {
        val strokePx = dp(2).coerceAtLeast(1)
        val glowBorder = if (HudTheme.fluorescentGlowEnabled) HudTheme.GREEN else HudTheme.GREEN_DIM
        val orbBorder = if (HudTheme.fluorescentGlowEnabled) HudTheme.GREEN else HudTheme.BANANA_ACCENT
        panel.background = panelBox(strokePx, dp(6), glowBorder)
        bubble.background = panelBox(strokePx, dp(28), orbBorder)
        val barAlpha = (backgroundAlpha * 255).toInt().coerceIn(70, 255)
        titleBar.setBackgroundColor(Color.argb(barAlpha, 20, 21, 8))
    }

    private fun panelBox(strokePx: Int, radiusPx: Int, borderColor: Int) = GradientDrawable().apply {
        val a = (backgroundAlpha * 255).toInt().coerceIn(60, 255)
        setColor(Color.argb(a, 5, 10, 6))
        setStroke(strokePx, borderColor)
        cornerRadius = radiusPx.toFloat()
    }

    private fun hudButton(
        view: TextView,
        label: String,
        sound: SoundFx.Effect,
        minH: Int = HudTheme.HUD_BTN_MIN_H_DP,
        onClick: () -> Unit
    ): TextView = view.apply {
        text = label
        setTextColor(HudTheme.GREEN)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        gravity = Gravity.CENTER
        maxLines = 1
        minHeight = dp(minH)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        styleHudButton(this, highlighted = false)
        isClickable = true
        UiHelpers.attachPressAnimation(this)
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            SoundFx.play(sound)
            onClick()
        }
    }

    private fun styleHudButton(view: TextView, highlighted: Boolean, dim: Boolean = false, danger: Boolean = false) {
        view.setTextColor(
            when {
                danger -> HudTheme.RED
                highlighted -> HudTheme.CYAN
                dim -> HudTheme.GREEN_SOFT
                else -> HudTheme.GREEN
            }
        )
        view.background = GradientDrawable().apply {
            setColor(
                when {
                    danger -> Color.argb(230, 62, 14, 14)
                    highlighted -> HudTheme.SURFACE_PRESSED
                    else -> HudTheme.SURFACE_ELEVATED
                }
            )
            setStroke(
                dp(if (highlighted || danger) 2 else 1).coerceAtLeast(1),
                when {
                    danger -> HudTheme.RED
                    highlighted -> HudTheme.CYAN
                    dim -> HudTheme.BORDER_SUBTLE
                    HudTheme.fluorescentGlowEnabled -> HudTheme.GREEN
                    else -> HudTheme.GREEN_DIM
                }
            )
            cornerRadius = dp(4).toFloat()
        }
    }

    private fun styleText(view: TextView, text: String, bold: Boolean = false, color: Int = HudTheme.GREEN) {
        view.text = text
        view.setTextColor(color)
        view.typeface = if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
    }

    private fun okMark(ready: Boolean): String = if (ready) "✓" else "—"

    private fun weightParams(weight: Float = 1f, end: Int = 0) =
        LinearLayout.LayoutParams(0, WRAP, weight).apply {
            if (end > 0) marginEnd = dp(end)
        }

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun View.setGestureTouch(
        onMove: (totalDx: Int, totalDy: Int) -> Unit,
        onTap: (() -> Unit)? = null,
        onDoubleTap: (() -> Unit)? = null
    ) {
        var downX = 0f
        var downY = 0f
        var dragging = false
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onTap?.invoke()
                return onTap != null
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                onDoubleTap?.invoke()
                return onDoubleTap != null
            }
        })
        setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    listener?.onGestureStart()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) onMove(dx.toInt(), dy.toInt())
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    listener?.onGestureEnd()
                    true
                }
                else -> false
            }
        }
    }

    private class WidthResizeView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = HudTheme.GREEN_DIM
            strokeWidth = 2f * resources.displayMetrics.density
        }
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawLine(w * 0.35f, h * 0.85f, w * 0.9f, h * 0.25f, paint)
            canvas.drawLine(w * 0.62f, h * 0.85f, w * 0.9f, h * 0.52f, paint)
        }
    }
}
