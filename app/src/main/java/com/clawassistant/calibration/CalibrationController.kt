package com.clawassistant.calibration

import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import com.clawassistant.profiles.ProfileRules

enum class CalTask {
    IDLE,
    // Quick 1-capture idle claw reference (start/home)
    IDLE_HOME_CAM_A,
    IDLE_HOME_SWITCH_TO_B,
    IDLE_HOME_CAM_B,
    // 1-hold-X + 1-hold-Z round -> single capture at end (Cam 1 & Cam 2)
    ROUND_WAIT_GO,
    ROUND_HOLD_X,
    ROUND_GAP_XZ,
    ROUND_HOLD_Y,
    ROUND_SETTLE_DROP,
    ROUND_TAP_END_A,
    ROUND_SWITCH_END_TO_B,
    ROUND_TAP_END_B,
    // Wall limits (optional Tmax X and Tmax Z)
    TMAX_X_WAIT_GO,
    TMAX_X_HOLDING,
    TMAX_Y_WAIT_GO,
    TMAX_Y_STEP_X_HOLDING,
    TMAX_Y_HOLDING,
    // Optional wobble & rulers
    WOBBLE_WAIT_GO,
    WOBBLE_HOLD,
    WOBBLE_SETTLE,
    WOBBLE_TAP,
    MEASURE_CLAW_WIDTH_LEFT,
    MEASURE_CLAW_WIDTH_RIGHT,
    MEASURE_PRIZE_WIDTH_LEFT,
    MEASURE_PRIZE_WIDTH_RIGHT,
    // Prize marking (in both cameras)
    PRIZE_CAM_A_LEFT,
    PRIZE_CAM_A_RIGHT,
    PRIZE_SWITCH_TO_B,
    PRIZE_CAM_B,
    AIM_CAM_A,
    AIM_SWITCH_TO_B,
    AIM_CAM_B
}

enum class RoundPlayState {
    IDLE,
    WAIT_GO,
    HOLDING_X,
    GAP_XZ,
    HOLDING_Z,
    SETTLING,
    DRAG_DOT_A,
    SWITCH_DOT_B,
    DRAG_DOT_B
}

data class CalTapRequest(
    val prompt: String,
    val camera: CameraView?,
    val allowEdgeRuler: Boolean,
    val allowSkip: Boolean,
    val showPrizeHint: Boolean = false,
    val requireConfirm: Boolean = false
)

data class DragDotOverlayState(
    val camera: CameraView,
    val predictedU: Double,
    val currentU: Double,
    val dotY: Float,
    val missPx: Double
)

/**
 * Computes planned (Tx, Ty) calibration pairs from the profile's editable press lengths.
 * Starts with the middle balanced pair (e.g. 1.2s, 1.2s) so 1-capture minimum calibration
 * lands cleanly in the mid-field, followed by distinct off-diagonal pairs for optional rounds.
 */
object CalibrationSchedule {
    fun buildPairs(profile: MachineProfile): List<Pair<Double, Double>> {
        val raw = ProfileRules.parseCalibrationPressLengths(profile.calPressLengthsSec)
            ?: listOf(0.6, 1.2, 1.8)
        val sorted = raw.sorted()
        val budgetX = profile.tmaxXSec?.let { it * (profile.travelBudgetPercent / 100.0) }
        val budgetY = profile.tmaxYSec?.let { it * (profile.travelBudgetPercent / 100.0) }
        fun clampX(v: Double) = if (budgetX != null && budgetX > 0.0) v.coerceAtMost(budgetX) else v
        fun clampY(v: Double) = if (budgetY != null && budgetY > 0.0) v.coerceAtMost(budgetY) else v

        val mid = sorted[sorted.size / 2]
        val list = mutableListOf(clampX(mid) to clampY(mid))
        val n = sorted.size
        for (i in 0 until n) {
            val pair = clampX(sorted[i]) to clampY(sorted[(i + 1) % n])
            if (pair !in list) list += pair
        }
        return list
    }

    /** A single PLAY control drives both axes in 1-button mode; separate controls are fallback. */
    fun xAnchor(profile: MachineProfile): ButtonAnchor? =
        if (profile.singleButtonMode || profile.anchorPoint(ButtonAnchor.PLAY) != null) {
            if (profile.anchorPoint(ButtonAnchor.PLAY) != null) ButtonAnchor.PLAY else null
        } else if (profile.anchorPoint(ButtonAnchor.RIGHT) != null) {
            ButtonAnchor.RIGHT
        } else null

    fun yAnchor(profile: MachineProfile): ButtonAnchor? =
        if (profile.singleButtonMode || profile.anchorPoint(ButtonAnchor.PLAY) != null) {
            if (profile.anchorPoint(ButtonAnchor.PLAY) != null) ButtonAnchor.PLAY else null
        } else if (profile.anchorPoint(ButtonAnchor.FORWARD) != null) {
            ButtonAnchor.FORWARD
        } else null

    fun dataCoverageSummary(rows: List<CalibrationTapRow>): String {
        val active = rows.filter { !it.dropped }
        val moving = active.filter { it.nxCount > 0 || it.nyCount > 0 }
        val homeCount = active.count { it.nxCount == 0 && it.nyCount == 0 }
        val aCount = moving.count { it.camera == CameraView.A }
        val bCount = moving.count { it.camera == CameraView.B }
        return if (homeCount > 0) "Caps: C1=$aCount C2=$bCount (+Home)"
        else "Caps: C1=$aCount C2=$bCount"
    }
}
