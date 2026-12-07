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
import com.clawassistant.hud.AimStatus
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
 * generous >=42dp touch targets, readable 11-13sp terminal text, guided calibration and two-camera aim and play.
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
        fun onCalPrimaryAction()
        fun onStopCalibrationHold()
        fun onAimRecovery()
        fun onCalSecondaryAction()
        fun onCalOutlierDecision(drop: Boolean)
        fun onCalCancelTask()
        fun onResumeTapCatch()
        // Aim & Play
        fun onPlayPrimaryAction()
        fun onPlaySecondaryAction()
        fun onReAimPrize()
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
    private lateinit var bubbleIcon: TextView
    private val bubbleStatus = TextView(context)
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
    private val calTitleText = TextView(context)
    private val calMetaText = TextView(context)
    private val calWarningText = TextView(context)
    private var stopOnDown = false
    private val calOutlierRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val calKeepBtn = TextView(context)
    private val calDropBtn = TextView(context)
    private val calPrimaryBtn = TextView(context)
    private val calActionRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val calSecondaryBtn = TextView(context)
    private val calCloseBtn = TextView(context)

    // Aim & Play views
    private val playSection = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val playSummaryText = TextView(context)
    private val playWarningText = TextView(context)
    private val aimStatusText = TextView(context)
    private val shotHistoryText = TextView(context)
    private val recoveryBtn = TextView(context)
    private val playKeepBtn = TextView(context)
    private val playDiscardBtn = TextView(context)
    private val playReviewRow = LinearLayout(context)
    private val playActions = LinearLayout(context)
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

        styleText(dragLabel, "Claw Assistant", bold = true)
        dragLabel.maxLines = 1
        dragLabel.ellipsize = android.text.TextUtils.TruncateAt.END
        dragLabel.setGestureTouch(
            onMove = { dx, dy -> listener?.onDrag(dx, dy) },
            onDoubleTap = { listener?.onMinimise() }
        )
        titleBar.addView(dragLabel, LinearLayout.LayoutParams(0, WRAP, 1f))

        styleText(scorePill, "", bold = true, color = HudTheme.CYAN)
        scorePill.maxLines = 2
        scorePill.setPadding(dp(6), 0, dp(6), 0)
        scorePill.setGestureTouch(
            onMove = { dx, dy -> listener?.onDrag(dx, dy) },
            onDoubleTap = { listener?.onMinimise() }
        )
        titleBar.addView(scorePill)

        hudButton(minimiseBtn, "—", SoundFx.Effect.BACK, minH = 34) {
            listener?.onMinimise()
        }
        minimiseBtn.contentDescription = "Minimise floating panel"
        minimiseBtn.setPadding(dp(10), dp(4), dp(10), dp(4))
        titleBar.addView(minimiseBtn, LinearLayout.LayoutParams(WRAP, WRAP))
    }

    private fun buildCompactSection() {
        compactSection.setPadding(dp(10), dp(6), dp(10), dp(4))

        styleText(compactStatus, "READY", bold = true)
        compactStatus.gravity = Gravity.CENTER_VERTICAL
        compactSection.addView(compactStatus, LinearLayout.LayoutParams(MATCH, WRAP))

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hudButton(compactEditBtn, "Controls", SoundFx.Effect.TOGGLE) { listener?.onToggleEditAnchors() }
        hudButton(compactCalBtn, "Calibrate", SoundFx.Effect.JUMP) {
            listener?.onSelectPanelMode(HudPanelMode.CALIBRATE)
        }
        hudButton(compactPlayBtn, "Aim & play", SoundFx.Effect.CONFIRM) {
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

        styleText(calTitleText, "", bold = true)
        calSection.addView(calTitleText, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        styleText(calMetaText, "", color = HudTheme.GREEN_SOFT)
        calMetaText.visibility = GONE
        calSection.addView(calMetaText, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(3) })

        styleText(calWarningText, "", color = HudTheme.AMBER)
        calSection.addView(calWarningText, LinearLayout.LayoutParams(MATCH, WRAP))

        // Outlier prompt buttons
        calOutlierRow.visibility = GONE
        hudButton(calKeepBtn, "✓ KEEP TAP", SoundFx.Effect.CONFIRM) { listener?.onCalOutlierDecision(false) }
        hudButton(calDropBtn, "✕ DROP TAP", SoundFx.Effect.BACK) { listener?.onCalOutlierDecision(true) }
        calOutlierRow.addView(calKeepBtn, weightParams(1f, end = 4))
        calOutlierRow.addView(calDropBtn, weightParams(1f))
        calSection.addView(calOutlierRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        hudButton(calPrimaryBtn, "Continue", SoundFx.Effect.CONFIRM, minH = 44) {
            if (passThroughActive) listener?.onResumeTapCatch() else listener?.onCalPrimaryAction()
        }
        calPrimaryBtn.setOnTouchListener { _, event ->
            if (stopOnDown && event.actionMasked == MotionEvent.ACTION_DOWN) {
                listener?.onStopCalibrationHold()
                true
            } else false
        }
        calSection.addView(calPrimaryBtn, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        // Secondary + Fit + Exit row
        hudButton(calSecondaryBtn, "OPTION", SoundFx.Effect.CLICK) { listener?.onCalSecondaryAction() }
        hudButton(calCloseBtn, "EXIT", SoundFx.Effect.BACK) { listener?.onCalCancelTask() }
        calActionRow.addView(calSecondaryBtn, weightParams(1.2f, end = 4))
        calActionRow.addView(calCloseBtn, weightParams(0.8f))
        calSection.addView(calActionRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
    }

    private fun buildPlaySection() {
        playSection.setPadding(dp(10), dp(6), dp(10), dp(4))
        playSection.visibility = GONE

        styleText(playSummaryText, "Mark a prize in both cameras.", bold = true)
        playSection.addView(playSummaryText, LinearLayout.LayoutParams(MATCH, WRAP))

        styleText(aimStatusText, "", bold = true, color = HudTheme.CYAN)
        playSection.addView(aimStatusText, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })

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

        hudButton(recoveryBtn, "", SoundFx.Effect.JUMP) { listener?.onAimRecovery() }
        playSection.addView(recoveryBtn, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        styleText(shotHistoryText, "", color = HudTheme.GREEN_SOFT)
        playSection.addView(shotHistoryText, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        hudButton(playKeepBtn, "Keep mark", SoundFx.Effect.CONFIRM) { listener?.onCalOutlierDecision(false) }
        hudButton(playDiscardBtn, "Discard", SoundFx.Effect.BACK) { listener?.onCalOutlierDecision(true) }
        playReviewRow.addView(playKeepBtn, weightParams(1f, end = 4))
        playReviewRow.addView(playDiscardBtn, weightParams(1f))
        playSection.addView(playReviewRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        hudButton(playSecondaryBtn, "Undo", SoundFx.Effect.BACK) { listener?.onPlaySecondaryAction() }
        hudButton(playReAimBtn, "Change prize", SoundFx.Effect.JUMP) { listener?.onReAimPrize() }
        hudButton(playBackBtn, "Back", SoundFx.Effect.BACK) {
            listener?.onSelectPanelMode(HudPanelMode.COMPACT)
        }
        playActions.addView(playSecondaryBtn, weightParams(1f, end = 4))
        playActions.addView(playReAimBtn, weightParams(1f, end = 4))
        playActions.addView(playBackBtn, weightParams(0.85f))
        playSection.addView(playActions, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
    }

    private fun buildToolsSection() {
        toolsSection.setPadding(dp(10), dp(6), dp(10), dp(4))
        toolsSection.visibility = GONE

        val testLabel = TextView(context)
        styleText(testLabel, "TEST PRESS & DISPLAY:", bold = true, color = HudTheme.GREEN_SOFT)
        toolsSection.addView(testLabel, LinearLayout.LayoutParams(MATCH, WRAP))

        toolsTestRow.orientation = LinearLayout.HORIZONTAL
        toolsSection.addView(toolsTestRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        styleText(compactPressSummary, "", color = HudTheme.GREEN_SOFT)
        compactPressSummary.visibility = GONE
        toolsSection.addView(compactPressSummary, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = dp(2)
        })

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
        bubbleIcon = TextView(context).apply {
            text = "⌃"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(HudTheme.CYAN)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        styleText(bubbleStatus, "", bold = true, color = HudTheme.CYAN)
        bubbleStatus.gravity = Gravity.CENTER
        bubble.addView(bubbleIcon, LayoutParams(MATCH, MATCH))
        bubble.addView(bubbleStatus, LayoutParams(MATCH, MATCH))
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
        passThroughActive = state.overlayPassThrough
        stopOnDown = state.calibrationStop

        dragLabel.text = state.profileName
        scorePill.text = state.calScoreText ?: ""
        scorePill.visibility = if (state.calScoreText == null) GONE else VISIBLE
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
        if (summary != null && state.panelMode == HudPanelMode.TOOLS) {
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
        compactEditBtn.text = if (state.editAnchorsMode) "Lock" else "Controls"
        styleHudButton(compactEditBtn, highlighted = state.editAnchorsMode)
        styleHudButton(compactCalBtn, highlighted = false)
        styleHudButton(compactPlayBtn, highlighted = state.modelFitted)
    }

    private fun renderCalibrate(state: HudState) {
        calTitleText.text = state.calTaskLabel.orEmpty()
        calTitleText.setTextColor(if (state.calOutlierPrompt != null) HudTheme.AMBER else HudTheme.GREEN_BRIGHT)

        setOptionalText(calWarningText, state.calibrationWarning)
        val metaParts = listOfNotNull(state.calibrationProgress, state.calRoundTimerText)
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
                calPrimaryBtn.text = "Resume marking"
                styleHudButton(calPrimaryBtn, highlighted = true)
            } else if (state.calPrimaryLabel != null) {
                calPrimaryBtn.visibility = VISIBLE
                calPrimaryBtn.text = state.calPrimaryLabel
                styleHudButton(calPrimaryBtn, highlighted = true, danger = state.calibrationStop)
            } else {
                calPrimaryBtn.visibility = GONE
            }
            if (state.calSecondaryLabel != null) {
                calSecondaryBtn.visibility = VISIBLE
                calSecondaryBtn.text = state.calSecondaryLabel
            } else {
                calSecondaryBtn.visibility = GONE
            }
            calCloseBtn.text = if (state.calShowCancel) "Cancel" else "Done"
        }
    }

    private fun renderPlay(state: HudState) {
        val hold = if (state.targetTxSec != null && state.targetTySec != null && state.targetBlockingError == null)
            String.format(Locale.US, "X %.2fs · Z %.2fs", state.targetTxSec, state.targetTySec) else null
        playSummaryText.text = listOfNotNull(state.playPrompt, state.calRoundTimerText).joinToString("\n")
        playSummaryText.setTextColor(if (state.calOutlierPrompt != null) HudTheme.AMBER else HudTheme.GREEN_BRIGHT)
        val status = when (state.aimStatus) {
            AimStatus.READY -> "Ready"
            AimStatus.ESTIMATE -> "Estimate"
            AimStatus.BLOCKED -> "Check setup"
            AimStatus.OUT_OF_REACH -> "Out of reach"
            null -> null
        }
        setOptionalText(aimStatusText, status?.let { listOfNotNull(it, hold).joinToString(" · ") })
        aimStatusText.setTextColor(when (state.aimStatus) {
            AimStatus.READY -> HudTheme.CYAN
            AimStatus.ESTIMATE -> HudTheme.AMBER
            else -> HudTheme.RED
        })
        val warning = listOfNotNull(state.targetBlockingError ?: state.targetWarning, state.targetNextStep)
            .joinToString(" ").takeIf { it.isNotBlank() && state.calOutlierPrompt == null }
        setOptionalText(playWarningText, warning)
        playWarningText.setTextColor(if (state.targetBlockingError != null) HudTheme.RED else HudTheme.AMBER)
        setOptionalText(shotHistoryText, listOfNotNull(state.shotHistory, state.learningNote)
            .joinToString("\n").takeIf { it.isNotBlank() })
        setOptionalText(recoveryBtn, state.aimRecoveryLabel)

        val primary = if (state.overlayPassThrough) "Resume marking" else state.playPrimaryLabel
        playPrimaryBtn.visibility = if (primary != null) VISIBLE else GONE
        playPrimaryBtn.text = primary
        styleHudButton(playPrimaryBtn, highlighted = true)
        playReviewRow.visibility = if (state.calOutlierPrompt == null) GONE else VISIBLE
        playActions.visibility = if (state.calOutlierPrompt == null) VISIBLE else GONE
        playSecondaryBtn.visibility = if (state.playSecondaryLabel != null) VISIBLE else GONE
        playSecondaryBtn.text = state.playSecondaryLabel
        playReAimBtn.visibility = if (state.targetTxSec != null && state.targetBlockingError == null &&
            state.roundPlayState == com.clawassistant.calibration.RoundPlayState.IDLE) VISIBLE else GONE
        playBackBtn.text = if (state.calShowCancel) "Cancel" else "Back"
    }

    private fun setOptionalText(view: TextView, text: String?) {
        view.text = text
        view.visibility = if (text == null) GONE else VISIBLE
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

    fun applyStyle(opacityPercent: Int, sizeOption: Int) {
        backgroundAlpha = opacityPercent / 100f
        currentScale = HudTheme.TEXT_SCALE[sizeOption.coerceIn(0, 2)]
        applyVisualStyle()
        applyTextSizes()

    }

    fun showPill(visible: Boolean, label: String?) {
        panel.visibility = if (visible) GONE else VISIBLE
        bubble.visibility = if (visible) VISIBLE else GONE
        bubbleIcon.visibility = if (label == null) VISIBLE else GONE
        bubbleStatus.visibility = if (label == null) GONE else VISIBLE
        bubbleStatus.text = label
        bubble.contentDescription = if (label == null) "Expand game controls" else "$label. Expand game controls."
    }

    private fun applyTextSizes() {
        val s = currentScale
        dragLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        scorePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        minimiseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_LABEL * s)
        compactStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_LABEL * s)
        compactPressSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        calTitleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_LABEL * s)
        calWarningText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        aimStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_LABEL * s)
        shotHistoryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        calMetaText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        playSummaryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_LABEL * s)
        playWarningText.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)
        toolsLagLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, HudTheme.SP_STATUS * s)

        val btnSp = HudTheme.SP_BUTTON * s
        listOf(
            compactEditBtn, compactCalBtn, compactPlayBtn, compactToolsBtn,
            calKeepBtn, calDropBtn, calPrimaryBtn, calSecondaryBtn, calCloseBtn,
            recoveryBtn, playKeepBtn, playDiscardBtn, playPrimaryBtn, playSecondaryBtn, playReAimBtn, playBackBtn,
            toolsMarksBtn, toolsAppBtn, toolsSettingsBtn, toolsBackBtn
        ).forEach { it.setTextSize(TypedValue.COMPLEX_UNIT_SP, btnSp) }

        toolsTestButtons.values.forEach { it.setTextSize(TypedValue.COMPLEX_UNIT_SP, btnSp) }
    }

    fun refreshGlow() = applyVisualStyle()

    private fun applyVisualStyle() {
        val strokePx = dp(2).coerceAtLeast(1)
        val glowBorder = if (HudTheme.fluorescentGlowEnabled) HudTheme.GREEN else HudTheme.GREEN_DIM
        val orbBorder = if (HudTheme.fluorescentGlowEnabled) HudTheme.GREEN else HudTheme.BANANA_ACCENT
        panel.background = panelBox(strokePx, dp(14), glowBorder)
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
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        maxLines = 2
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
                    danger -> Color.argb(255, 75, 24, 38)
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
            cornerRadius = dp(9).toFloat()
        }
    }

    private fun styleText(view: TextView, text: String, bold: Boolean = false, color: Int = HudTheme.GREEN) {
        view.text = text
        view.setTextColor(color)
        view.typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
    }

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
