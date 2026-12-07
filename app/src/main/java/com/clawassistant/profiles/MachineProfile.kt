package com.clawassistant.profiles

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * V2 machine profile saved in Room.
 * Stores movable button anchors (shared Play / control by default),
 * every Section F tunable constant, and all Section 7 fitted model/round fields.
 */
@Entity(tableName = "profiles")
data class MachineProfile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String = "Default",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val notes: String = "",
    val singleButtonMode: Boolean = true,

    // Button anchors (raw screen pixels; null until placed)
    val playX: Float? = null,
    val playY: Float? = null,
    val leftX: Float? = null,
    val leftY: Float? = null,
    val rightX: Float? = null,
    val rightY: Float? = null,
    val forwardX: Float? = null,
    val forwardY: Float? = null,
    val backX: Float? = null,
    val backY: Float? = null,
    val dropX: Float? = null,
    val dropY: Float? = null,
    val cameraSwitchX: Float? = null,
    val cameraSwitchY: Float? = null,

    // Section F: Starting values — every constant visible, editable, and saved per profile
    val calPressLengthsSec: String = DEFAULT_CAL_PRESS_LENGTHS,
    val warmUpPressSec: Double = 1.0,
    val wobbleTestPressSec: Double = 0.6,
    val wobbleTestCount: Int = 3,
    val waitBeforeTapSec: Double = 2.5,
    val cameraSwitchWaitSec: Double = 1.0,
    val settleBeforeDropSec: Double = 1.0,
    val axisGapSec: Double = 0.2,
    val travelBudgetPercent: Double = 85.0,
    val colorPatchSizePx: Int = 9,
    val colorReadyFrames: Int = 3,
    val colorSampleFps: Int = 20,
    val camerasTooAlikeLimit: Double = 0.15,
    val tauAgreementLimitSec: Double = 0.15,
    val outlierMedianMultiplier: Double = 3.0,
    val scoreWindowSize: Int = 8,
    val outsideRangeMinMultiplier: Double = 0.7,
    val outsideRangeMaxMultiplier: Double = 1.3,
    val dotLagSec: Double = 0.0,
    val pressAccuracyTargetMs: Int = 40,
    val pressTestHoldSec: Double = 1.0,
    val roundTimerSec: Double = 30.0,
    val humanStopReactionSec: Double = 0.3,
    val minTrimHoldSec: Double = 0.05,
    val greyTimeoutMarginSec: Double = 1.0,

    // Section 7: Fitted two-camera model & round state
    val tmaxXSec: Double? = null,
    val tmaxYSec: Double? = null,
    val hA: Double? = null,
    val a: Double? = null,
    val b: Double? = null,
    val pA: Double? = null,
    val qA: Double? = null,
    val hB: Double? = null,
    val d: Double? = null,
    val e: Double? = null,
    val pB: Double? = null,
    val qB: Double? = null,
    val wobbleSigmaPx: Double? = null,
    val calibrationScore: Double? = null,
    val clawWidthPx: Double? = null,
    val clawTapFeature: String = DEFAULT_CLAW_TAP_FEATURE,
    val greyPatchSat: Double? = null,
    val pinkPatchSat: Double? = null,
    val usualGreyTimeSec: Double? = null,
    val greySamplesCsv: String = "",
    val prizeWidthPx: Double? = null,

    // Active round targets & visual dot heights (Parts 4-6)
    val prizeTapAx: Double? = null,
    val prizeTapAy: Float? = null,
    val prizeTapBx: Double? = null,
    val prizeTapBy: Float? = null,
    val lastTapYaPx: Float? = null,
    val lastTapYbPx: Float? = null,
    val coverageMask: Int = 0,
    val clawWidthCamBPx: Double? = null,
    val modelProvisional: Boolean = true,
    @Embedded(prefix = "prior_") val correctionBackup: CorrectionModelBackup? = null
) {
    companion object {
        const val DEFAULT_CAL_PRESS_LENGTHS = "0.6, 1.2, 1.8"
        const val DEFAULT_CLAW_TAP_FEATURE = "Cable"
    }

    fun clawWidth(camera: CameraView): Double? =
        if (camera == CameraView.A) clawWidthPx else clawWidthCamBPx

    fun visibleAnchors(): List<ButtonAnchor> =
        if (singleButtonMode) listOf(ButtonAnchor.PLAY)
        else ButtonAnchor.values().toList()

    fun requiredAnchorsPlaced(): Boolean =
        if (singleButtonMode) anchorPoint(ButtonAnchor.PLAY) != null
        else allAnchorsPlaced()

    fun withoutFit(): MachineProfile = copy(
        hA = null, a = null, b = null, pA = null, qA = null,
        hB = null, d = null, e = null, pB = null, qB = null,
        wobbleSigmaPx = null, calibrationScore = null, modelProvisional = true, correctionBackup = null
    )

    fun isModelFitted(): Boolean =
        hA != null && a != null && b != null && pA != null && qA != null &&
            hB != null && d != null && e != null && pB != null && qB != null

    fun anchorPoint(anchor: ButtonAnchor): AnchorPoint? {
        val pair: Pair<Float?, Float?> = when (anchor) {
            ButtonAnchor.PLAY -> playX to playY
            ButtonAnchor.LEFT -> leftX to leftY
            ButtonAnchor.RIGHT -> rightX to rightY
            ButtonAnchor.FORWARD -> forwardX to forwardY
            ButtonAnchor.BACK -> backX to backY
            ButtonAnchor.DROP -> dropX to dropY
            ButtonAnchor.CAMERA_SWITCH -> cameraSwitchX to cameraSwitchY
        }
        val x = pair.first ?: return null
        val y = pair.second ?: return null
        return AnchorPoint(x, y)
    }

    fun withAnchor(anchor: ButtonAnchor, point: AnchorPoint?): MachineProfile = when (anchor) {
        ButtonAnchor.PLAY -> copy(playX = point?.x, playY = point?.y)
        ButtonAnchor.LEFT -> copy(leftX = point?.x, leftY = point?.y)
        ButtonAnchor.RIGHT -> copy(rightX = point?.x, rightY = point?.y)
        ButtonAnchor.FORWARD -> copy(forwardX = point?.x, forwardY = point?.y)
        ButtonAnchor.BACK -> copy(backX = point?.x, backY = point?.y)
        ButtonAnchor.DROP -> copy(dropX = point?.x, dropY = point?.y)
        ButtonAnchor.CAMERA_SWITCH -> copy(cameraSwitchX = point?.x, cameraSwitchY = point?.y)
    }

    fun clearAllAnchors(): MachineProfile = copy(
        playX = null, playY = null,
        leftX = null, leftY = null,
        rightX = null, rightY = null,
        forwardX = null, forwardY = null,
        backX = null, backY = null,
        dropX = null, dropY = null,
        cameraSwitchX = null, cameraSwitchY = null
    )

    fun placedAnchorCount(): Int = visibleAnchors().count { anchorPoint(it) != null }

    fun allAnchorsPlaced(): Boolean = visibleAnchors().all { anchorPoint(it) != null }
}

/** Exact model used before a correction, stored with the same transaction as its measurements. */
data class CorrectionModelBackup(
    val roundId: Long,
    val hA: Double, val a: Double, val b: Double, val pA: Double, val qA: Double,
    val hB: Double, val d: Double, val e: Double, val pB: Double, val qB: Double,
    val wobbleSigmaPx: Double?,
    val modelProvisional: Boolean
) {
    fun restore(profile: MachineProfile): MachineProfile = profile.copy(
        hA = hA, a = a, b = b, pA = pA, qA = qA,
        hB = hB, d = d, e = e, pB = pB, qB = qB,
        wobbleSigmaPx = wobbleSigmaPx, modelProvisional = modelProvisional, correctionBackup = null
    )

    companion object {
        fun capture(p: MachineProfile, roundId: Long): CorrectionModelBackup? {
            return CorrectionModelBackup(
                roundId, p.hA ?: return null, p.a ?: return null, p.b ?: return null,
                p.pA ?: return null, p.qA ?: return null, p.hB ?: return null,
                p.d ?: return null, p.e ?: return null, p.pB ?: return null, p.qB ?: return null,
                p.wobbleSigmaPx, p.modelProvisional
            )
        }
    }
}
