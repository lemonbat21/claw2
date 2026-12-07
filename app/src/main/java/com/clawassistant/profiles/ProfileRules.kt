package com.clawassistant.profiles

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Pure Kotlin validation and formatting rules for V2 profiles,
 * anchor coordinates, and Section F starting settings.
 */
object ProfileRules {
    const val MAX_NAME_LENGTH = 40
    const val MAX_HOLD_SEC = 60.0
    const val MIN_CAL_LENGTHS = 3

    private val displayFormat = DecimalFormat("0.##", DecimalFormatSymbols(Locale.US))

    fun validateName(name: String, otherNames: List<String>): String? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "Please enter a name"
        if (trimmed.length > MAX_NAME_LENGTH) return "Name is too long (max $MAX_NAME_LENGTH characters)"
        if (otherNames.any { it.trim().equals(trimmed, ignoreCase = true) }) {
            return "A profile called \"$trimmed\" already exists"
        }
        return null
    }

    /** Parses comma-separated calibration hold lengths in seconds; null if invalid. */
    fun parseCalibrationPressLengths(raw: String): List<Double>? {
        val parts = raw.split(',').map { it.trim().replace(',', '.') }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val values = parts.map { it.toDoubleOrNull() ?: return null }
        if (values.any { !it.isFinite() || it <= 0.0 || it > MAX_HOLD_SEC }) return null
        if (values.distinct().size < MIN_CAL_LENGTHS) return null
        return values
    }

    fun validateNumbers(p: MachineProfile): String? {
        // Validate button anchors (either both X and Y set >= 0, or both null)
        val anchorPairs = listOf(
            ButtonAnchor.PLAY to (p.playX to p.playY),
            ButtonAnchor.LEFT to (p.leftX to p.leftY),
            ButtonAnchor.RIGHT to (p.rightX to p.rightY),
            ButtonAnchor.FORWARD to (p.forwardX to p.forwardY),
            ButtonAnchor.BACK to (p.backX to p.backY),
            ButtonAnchor.DROP to (p.dropX to p.dropY),
            ButtonAnchor.CAMERA_SWITCH to (p.cameraSwitchX to p.cameraSwitchY)
        )
        for ((anchor, coords) in anchorPairs) {
            val (x, y) = coords
            if ((x == null) != (y == null)) {
                return "${anchor.displayName} anchor needs both X and Y coordinates"
            }
            if (x != null && y != null) {
                if (!x.isFinite() || x < 0f || !y.isFinite() || y < 0f) {
                    return "${anchor.displayName} coordinates must be finite and >= 0"
                }
            }
        }

        if (parseCalibrationPressLengths(p.calPressLengthsSec) == null) {
            return "Calibration press lengths must list at least $MIN_CAL_LENGTHS different positive hold times (in s)"
        }

        checkPositive("Warm-up press (s)", p.warmUpPressSec, MAX_HOLD_SEC)?.let { return it }
        checkPositive("Wobble test press (s)", p.wobbleTestPressSec, MAX_HOLD_SEC)?.let { return it }
        if (p.wobbleTestCount !in 2..20) return "Wobble test count must be between 2 and 20"
        checkNonNegative("Wait before each tap (s)", p.waitBeforeTapSec, MAX_HOLD_SEC)?.let { return it }
        checkNonNegative("Camera switch wait (s)", p.cameraSwitchWaitSec, MAX_HOLD_SEC)?.let { return it }
        checkNonNegative("Settle before Drop (s)", p.settleBeforeDropSec, MAX_HOLD_SEC)?.let { return it }
        checkNonNegative("Gap between X and Y press (s)", p.axisGapSec, MAX_HOLD_SEC)?.let { return it }
        if (!p.travelBudgetPercent.isFinite() || p.travelBudgetPercent <= 0.0 || p.travelBudgetPercent > 100.0) {
            return "Travel budget (%) must be between 1 and 100"
        }
        if (p.colorPatchSizePx !in 1..51) return "Colour patch size must be between 1 and 51 px"
        if (p.colorReadyFrames !in 1..30) return "Colour ready frames must be between 1 and 30"
        if (p.colorSampleFps !in 1..120) return "Colour sample FPS must be between 1 and 120"
        if (!p.camerasTooAlikeLimit.isFinite() || p.camerasTooAlikeLimit <= 0.0 || p.camerasTooAlikeLimit >= 1.0) {
            return "Cameras-too-alike limit must be between 0 and 1"
        }
        checkPositive("tau agreement limit (s)", p.tauAgreementLimitSec, 10.0)?.let { return it }
        checkPositive("Outlier rule multiplier", p.outlierMedianMultiplier, 20.0)?.let { return it }
        if (p.scoreWindowSize !in 1..50) return "Score window must be between 1 and 50 taps"
        if (!p.outsideRangeMinMultiplier.isFinite() || p.outsideRangeMinMultiplier <= 0.0 ||
            p.outsideRangeMinMultiplier > 1.0
        ) {
            return "Outside-range min multiplier must be in (0, 1]"
        }
        if (!p.outsideRangeMaxMultiplier.isFinite() || p.outsideRangeMaxMultiplier < 1.0 ||
            p.outsideRangeMaxMultiplier > 5.0
        ) {
            return "Outside-range max multiplier must be in [1, 5]"
        }
        if (!p.dotLagSec.isFinite() || p.dotLagSec < 0.0 || p.dotLagSec > 2.0) {
            return "Dot lag must be between 0 and 2 s"
        }
        if (p.pressAccuracyTargetMs !in 1..500) {
            return "Press accuracy target must be between 1 and 500 ms"
        }
        checkPositive("Part 2 test press hold (s)", p.pressTestHoldSec, MAX_HOLD_SEC)?.let { return it }
        p.tmaxXSec?.let { checkPositive("X travel limit", it, MAX_HOLD_SEC)?.let { message -> return message } }
        p.tmaxYSec?.let { checkPositive("Z travel limit", it, MAX_HOLD_SEC)?.let { message -> return message } }
        checkPositive("Round timer (s)", p.roundTimerSec, 300.0)?.let { return it }
        checkNonNegative("Human stop reaction (s)", p.humanStopReactionSec, 5.0)?.let { return it }
        checkNonNegative("Min trim hold (s)", p.minTrimHoldSec, 2.0)?.let { return it }
        checkNonNegative("Grey timeout margin (s)", p.greyTimeoutMarginSec, 10.0)?.let { return it }
        if (p.clawTapFeature.trim().isEmpty()) {
            return "Claw tap feature cannot be empty"
        }
        return null
    }

    private fun checkPositive(label: String, value: Double, max: Double): String? {
        if (!value.isFinite() || value <= 0.0) return "$label must be greater than 0"
        if (value > max) return "$label is too big (max ${formatNumber(max)})"
        return null
    }

    private fun checkNonNegative(label: String, value: Double, max: Double): String? {
        if (!value.isFinite() || value < 0.0) return "$label must be 0 or higher"
        if (value > max) return "$label is too big (max ${formatNumber(max)})"
        return null
    }

    fun validate(p: MachineProfile, otherNames: List<String>): String? =
        validateName(p.name, otherNames) ?: validateNumbers(p)

    fun canDelete(profileCount: Int): Boolean = profileCount > 1

    fun nextActiveAfterDelete(profiles: List<MachineProfile>, deletedId: Long): Long? =
        profiles.firstOrNull { it.id != deletedId }?.id

    fun uniqueCopyName(base: String, existing: List<String>): String {
        val root = base.trim().take(MAX_NAME_LENGTH - 8)
        var candidate = "$root copy"
        var n = 2
        while (existing.any { it.trim().equals(candidate, ignoreCase = true) }) {
            candidate = "$root copy $n"
            n++
        }
        return candidate
    }

    fun formatNumber(value: Double?): String {
        if (value == null || !value.isFinite()) return "--"
        return displayFormat.format(value)
    }

    fun editableNumber(value: Double?): String {
        if (value == null || !value.isFinite()) return ""
        return displayFormat.format(value)
    }
}
