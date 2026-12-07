package com.clawassistant.calibration

import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.CorrectionModelBackup
import com.clawassistant.profiles.MachineProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationFlowTest {
    private val profile = MachineProfile()
    private fun sample(camera: CameraView, round: Long, x: Double, z: Double, u: Double, correction: Boolean = false) =
        CalibrationTapRow(profileId = 1, camera = camera, sxSec = x, nxCount = if (x > 0) 1 else 0,
            sySec = z, nyCount = if (z > 0) 1 else 0, uPx = u, txThisRoundSec = x,
            tyThisRoundSec = z, roundId = round, tapSource = if (correction) "DRAG_DOT" else "CAL_FEATURE",
            timestampMs = round, predictionMissPx = 8.0.takeIf { correction }, predictionPrizeWidthPx = 80.0)

    @Test
    fun wallMeasurementRequiresAnIntentionalStopAndLeavesReactionAllowance() {
        val cap = TravelHold.limitMs(12.0, null)!!
        assertEquals(12_000L, cap)
        assertNull(TravelHold.measurementSec(4.0, cap, null, false, true, 0.3))
        assertNull(TravelHold.measurementSec(12.0, cap, null, false, false, 0.3))
        assertEquals(3.7, TravelHold.measurementSec(4.0, cap, null, true, true, 0.3)!!, 1e-8)
        assertNull(TravelHold.measurementSec(0.31, cap, null, true, true, 0.3))
        assertNull(TravelHold.limitMs(0.49, null))
        assertEquals(2.0, TravelHold.measurementSec(2.03, 2000, 2.0, false, false, 0.3)!!, 1e-8)
    }

    @Test
    fun suggestionPrefersUnmeasuredLengthsAndHonoursTravelAndTime() {
        assertEquals(CalibrationPlan(1.2, 1.2), CalibrationSchedule.suggest(profile, emptyList()))
        val earlier = CameraView.entries.flatMap {
            listOf(sample(it, 1, 1.2, 0.0, 120.0), sample(it, 1, 1.2, 1.2, 200.0))
        }
        val next = CalibrationSchedule.suggest(profile, earlier)!!
        assertTrue(next.xSec != 1.2 && next.zSec != 1.2)
        assertEquals(1.8, CalibrationSchedule.suggest(profile, earlier, extendX = true)!!.xSec, 1e-8)
        val limited = profile.copy(tmaxXSec = 1.0, tmaxYSec = 0.8)
        val withinLimits = CalibrationSchedule.suggest(limited, earlier)!!
        assertTrue(withinLimits.xSec <= 0.85 && withinLimits.zSec <= 0.68)
        assertNull(CalibrationSchedule.suggest(limited, earlier, extendX = true))
        assertNull(CalibrationSchedule.suggest(profile.copy(roundTimerSec = 1.0), emptyList()))
    }

    @Test
    fun poorCorrectionIsDetectedOnEarlierShotsAndPreviousFitCanBeRestored() {
        fun point(camera: CameraView, x: Double, z: Double) =
            if (camera == CameraView.A) 100 + 200 * x + 30 * z else 110 + 20 * x + 150 * z
        val rows = CameraView.entries.flatMap { camera ->
            listOf(
                sample(camera, 1, 0.0, 0.0, point(camera, 0.0, 0.0)),
                sample(camera, 1, 1.2, 0.0, point(camera, 1.2, 0.0)),
                sample(camera, 1, 1.2, 1.2, point(camera, 1.2, 1.2)),
                sample(camera, 2, 0.6, 1.0, point(camera, 0.6, 1.0), true),
                sample(camera, 3, 0.9, 1.1, point(camera, 0.9, 1.1), true),
                sample(camera, 4, 1.0, 0.4, point(camera, 1.0, 0.4), true)
            )
        }
        assertFalse(CorrectionLearning.worsensValidation(profile, rows, 4))
        val regressed = rows.map { if (it.roundId == 4L && it.camera == CameraView.B) it.copy(uPx = it.uPx + 80) else it }
        assertTrue(CorrectionLearning.worsensValidation(profile, regressed, 4))
        assertEquals(listOf(8.0, 8.0, 8.0), CorrectionLearning.recentMissesPx(regressed))

        val initial = profile.copy(hA = 100.0, a = 200.0, b = 30.0, pA = 0.0, qA = 0.0,
            hB = 110.0, d = 20.0, e = 150.0, pB = 0.0, qB = 0.0)
        val checkpoint = CorrectionModelBackup.capture(initial, 4)!!
        val current = initial.copy(a = 190.0, prizeWidthPx = 70.0, correctionBackup = checkpoint)
        assertEquals(initial.copy(prizeWidthPx = 70.0), checkpoint.restore(current))
    }
}
