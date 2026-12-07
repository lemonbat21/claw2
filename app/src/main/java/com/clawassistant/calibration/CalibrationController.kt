package com.clawassistant.calibration

import com.clawassistant.press.PressMath
import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import com.clawassistant.profiles.ProfileRules

enum class CalTask {
    IDLE,
    CAMERA_SWITCH, CAMERA_SETTLE,
    PRESSING_PLAY, REVIEW_CALIBRATION,
    HOME_A, HOME_B,
    WAIT_PLAY, WAIT_X,
    HOLD_X, SETTLE_X, AFTER_X_A, AFTER_X_B,
    WAIT_Z, HOLD_Z, SETTLE_Z, AFTER_Z_B, AFTER_Z_A,
    CLAW_LEFT_EDGE, CLAW_RIGHT_EDGE,
    PRIZE_LEFT_EDGE, PRIZE_RIGHT_EDGE,
    AIM_B,
    SAVING
}

enum class RoundPlayState {
    IDLE, STARTING, WAIT_X, HOLDING_X, GAP_XZ, WAIT_Z, HOLDING_Z, SETTLING,
    DRAG_DOT_A, DRAG_DOT_B, SAVING
}

/** Each round spends X and Z in order. Dispatch consumes the slot even if the gesture fails. */
class DirectionPresses {
    enum class Axis { X, Z }
    private var played = false
    private var next: Axis? = Axis.X

    fun start(): Boolean {
        if (played) return false
        played = true
        return true
    }

    fun take(axis: Axis): Boolean {
        if (!played || next != axis) return false
        next = if (axis == Axis.X) Axis.Z else null
        return true
    }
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

/** A sampled wall hold is valid after Stop, or when it ends at an already known travel limit. */
object TravelHold {
    fun limitMs(availableSec: Double, knownLimitSec: Double?): Long? {
        val seconds = minOf(availableSec, knownLimitSec ?: 45.0, 45.0)
        return (seconds * 1000).toLong().takeIf { it >= 500 }
    }

    fun measurementSec(
        elapsedSec: Double,
        limitMs: Long,
        knownLimitSec: Double?,
        stopRequested: Boolean,
        cancelled: Boolean,
        stopReactionSec: Double
    ): Double? {
        val cap = limitMs / 1000.0
        if (!stopRequested) return knownLimitSec?.takeIf { !cancelled && PressMath.secondsToMillis(it) <= limitMs }
        val measured = minOf(elapsedSec, cap)
        val travel = if (knownLimitSec == null) FitMath.computeTmax(measured, stopReactionSec) else measured
        return travel?.takeIf { it.isFinite() && it >= 0.05 }
    }
}

data class CalibrationPlan(val xSec: Double, val zSec: Double)

object CalibrationSchedule {
    /**
     * Use balanced holds for the first game. After that, fill unmeasured axis lengths
     * in both views, then try pairs away from previously measured endpoints.
     */
    fun suggest(
        profile: MachineProfile,
        rows: List<CalibrationTapRow>,
        extendX: Boolean = false,
        extendZ: Boolean = false
    ): CalibrationPlan? {
        val lengths = ProfileRules.parseCalibrationPressLengths(profile.calPressLengthsSec)
            ?: listOf(0.6, 1.2, 1.8)
        fun candidates(limit: Double?): List<Long> = lengths.map { length ->
            val rounded = PressMath.secondsToMillis(length)
            if (limit == null) rounded else minOf(rounded,
                kotlin.math.floor(limit * profile.travelBudgetPercent * 10).toLong())
        }.filter { PressMath.validateDurationMs(it) == null }.distinct().sorted()

        val xs = candidates(profile.tmaxXSec)
        val zs = candidates(profile.tmaxYSec)
        if (xs.isEmpty() || zs.isEmpty()) return null
        val available = xs.flatMap { x -> zs.mapNotNull { z ->
            val seconds = (x + z) / 1000.0
            val afterX = maxOf(profile.waitBeforeTapSec, profile.axisGapSec) + profile.cameraSwitchWaitSec
            val drop = if (profile.singleButtonMode) 0.0 else profile.settleBeforeDropSec + 0.1
            if (seconds + afterX + drop <= profile.roundTimerSec) x to z else null
        } }
        val active = rows.filter { !it.dropped && it.nxCount == 1 }
        val xMarks = CameraView.entries.associateWith { camera ->
            active.filter { it.camera == camera && it.nyCount == 0 }
                .map { PressMath.secondsToMillis(it.sxSec) }.toSet()
        }
        val zMarks = CameraView.entries.associateWith { camera ->
            active.filter { it.camera == camera && it.nyCount == 1 }
                .map { PressMath.secondsToMillis(it.sySec) }.toSet()
        }
        val endpoints = active.filter { it.nyCount == 1 }.map {
            PressMath.secondsToMillis(it.sxSec) to PressMath.secondsToMillis(it.sySec)
        }
        val maxX = active.maxOfOrNull { PressMath.secondsToMillis(it.sxSec) } ?: 0
        val maxZ = endpoints.maxOfOrNull { it.second } ?: 0
        val middleX = xs[xs.size / 2]
        val middleZ = zs[zs.size / 2]
        val xSpan = (xs.last() - xs.first()).coerceAtLeast(1).toDouble()
        val zSpan = (zs.last() - zs.first()).coerceAtLeast(1).toDouble()
        val choice = available.filter { (x, z) -> (!extendX || x > maxX) && (!extendZ || z > maxZ) }
            .maxWithOrNull(compareBy<Pair<Long, Long>> { (x, z) ->
                xMarks.values.count { x !in it } + zMarks.values.count { z !in it }
            }.thenBy { (x, z) ->
                endpoints.minOfOrNull { (eachX, eachZ) ->
                    kotlin.math.hypot((x - eachX) / xSpan, (z - eachZ) / zSpan)
                } ?: 0.0
            }.thenByDescending { pair -> endpoints.count { it == pair } }
                .thenByDescending { (x, z) -> kotlin.math.abs(x - middleX) + kotlin.math.abs(z - middleZ) })
        return choice?.let { CalibrationPlan(it.first / 1000.0, it.second / 1000.0) }
    }

    /** A single PLAY control drives both axes in 1-button mode; separate controls are fallback. */
    fun xAnchor(profile: MachineProfile): ButtonAnchor? =
        if (profile.singleButtonMode) {
            if (profile.anchorPoint(ButtonAnchor.PLAY) != null) ButtonAnchor.PLAY else null
        } else if (profile.anchorPoint(ButtonAnchor.RIGHT) != null) {
            ButtonAnchor.RIGHT
        } else null

    fun yAnchor(profile: MachineProfile): ButtonAnchor? =
        if (profile.singleButtonMode) {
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
