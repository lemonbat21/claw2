package com.clawassistant.calibration

import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import kotlin.math.sqrt

object CorrectionLearning {
    private const val CORRECTION_SOURCE = "DRAG_DOT"
    private const val VALIDATION_ROUNDS = 2

    private fun corrections(rows: List<CalibrationTapRow>): List<List<CalibrationTapRow>> =
        rows.filter { !it.dropped && it.tapSource == CORRECTION_SOURCE }
            .groupBy { it.roundId }.toSortedMap().values.toList()

    /** Each number is the RMS miss from the prediction made before that shot's refit. */
    fun recentMissesPx(rows: List<CalibrationTapRow>, count: Int = 3): List<Double> =
        corrections(rows).mapNotNull { round ->
            val misses = round.mapNotNull { it.predictionMissPx?.takeIf(Double::isFinite) }
            FitMath.computeRms(misses, misses.size)
        }.takeLast(count)

    /**
     * Withhold the same recent two-camera shots from both fits. Compare a baseline
     * trained without the latest correction against a candidate that includes it.
     */
    fun worsensValidation(profile: MachineProfile, rows: List<CalibrationTapRow>, newestRound: Long): Boolean {
        val holdouts = corrections(rows).filter { round ->
            round.first().roundId < newestRound && round.map { it.camera }.toSet().size == CameraView.entries.size
        }.takeLast(VALIDATION_ROUNDS)
        if (holdouts.size < VALIDATION_ROUNDS) return false

        val validation = holdouts.flatten()
        val heldOutIds = validation.map { it.roundId }.toSet()
        val training = rows.filter { it.roundId !in heldOutIds }
        val baseline = FitMath.fitBoth(training.filter { it.roundId != newestRound }, profile, checkOutliers = false)
        val candidate = FitMath.fitBoth(training, profile, checkOutliers = false)
        val previousError = validationError(baseline, validation) ?: return false
        val nextError = validationError(candidate, validation) ?: return true
        return nextError > previousError + 1e-6
    }

    private fun validationError(fit: TwoCameraFitResult, validation: List<CalibrationTapRow>): Double? {
        val a = fit.fitA ?: return null
        val b = fit.fitB ?: return null
        if (fit.modelError != null) return null
        return sqrt(validation.map { row ->
            val camera = if (row.camera == CameraView.A) a else b
            val predicted = camera.predict(row.sxSec, row.nxCount, row.sySec, row.nyCount)
            val miss = (row.uPx - predicted) / (row.predictionPrizeWidthPx?.takeIf { it > 0.0 } ?: 1.0)
            miss * miss
        }.average()).takeIf(Double::isFinite)
    }
}
