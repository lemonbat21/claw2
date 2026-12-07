package com.clawassistant.targeting

import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for two-camera prize targeting, dot prediction/animation, outliers, and coverage grid. */
class TargetMathTest {

    private fun fittedProfile(): MachineProfile = MachineProfile(
        hA = 120.0, a = 200.0, b = 20.0, pA = 20.0, qA = 2.0,
        hB = 100.0, d = 15.0, e = 180.0, pB = 1.5, qB = 18.0,
        tmaxXSec = 3.0, tmaxYSec = 3.0,
        prizeTapAx = 318.0, prizeTapBx = 275.5
    )

    @Test
    fun solveTargetingRecoversExactTxAndTy() {
        // cA = 120 - 20 - 2 = 98; rA = 318 - 98 = 220 -> 200*1.0 + 20*1.0 = 220
        // cB = 100 - 1.5 - 18 = 80.5; rB = 275.5 - 80.5 = 195
        val p = fittedProfile().copy(prizeTapBx = 275.5)
        val rows = listOf(
            CalibrationTapRow(1, 1, CameraView.A, 0.6, 1, 0.6, 1, 200.0, 0.6, 0.6, 1, "TEST", 1),
            CalibrationTapRow(2, 1, CameraView.A, 1.8, 1, 1.8, 1, 400.0, 1.8, 1.8, 2, "TEST", 2)
        )
        val sol = TargetMath.solveTargeting(p, rows)
        assertTrue(sol.allowed)
        assertNull(sol.blockingError)
        assertNull(sol.warning)
        assertEquals(1.0, sol.txSec!!, 1e-6)
        assertEquals(1.0, sol.tySec!!, 1e-6)
    }

    @Test
    fun solveTargetingBlocksOutOfReachAndCamerasTooAlike() {
        val outOfReach = fittedProfile().copy(prizeTapAx = 1200.0, prizeTapBx = 275.5)
        val sol1 = TargetMath.solveTargeting(outOfReach, emptyList())
        assertFalse(sol1.allowed)
        assertNotNull(sol1.blockingError)

        val tooAlike = fittedProfile().copy(d = 200.0, e = 20.0)
        val sol2 = TargetMath.solveTargeting(tooAlike, emptyList())
        assertFalse(sol2.allowed)
        assertTrue(sol2.blockingError!!.contains("too alike", ignoreCase = true))
    }

    @Test
    fun predictUAndAnimatedDotInterpolateWithLag() {
        val p = fittedProfile()
        val u = TargetMath.predictU(p, CameraView.A, 1.0, 1, 1.0, 1)!!
        assertEquals(318.0, u, 1e-6)

        val start = 1_000_000_000L
        val end = 2_000_000_000L
        // With 0.5s dot lag, animation runs from 1.5s to 2.5s; at 2.0s it is halfway
        val mid = TargetMath.animatedDotPosition(100.0, 300.0, start, end, 2_000_000_000L, 0.5)
        assertEquals(200.0, mid, 1e-6)
        assertEquals(100.0, TargetMath.animatedDotPosition(100.0, 300.0, start, end, 1_200_000_000L, 0.5), 1e-6)
        assertEquals(300.0, TargetMath.animatedDotPosition(100.0, 300.0, start, end, 2_600_000_000L, 0.5), 1e-6)
    }

    @Test
    fun singleButtonTargetUsesObservedLimitsAndRejectsImpossibleShortHolds() {
        val p = fittedProfile().copy(tmaxXSec = null, tmaxYSec = null)
        val sample = CalibrationTapRow(1, 1, CameraView.A, 1.2, 1, 1.2, 1, 200.0,
            1.2, 1.2, 1, "TEST", 1)
        assertFalse(TargetMath.solveTargeting(p, emptyList()).allowed)
        assertTrue(TargetMath.solveTargeting(p, listOf(sample)).allowed)
        assertFalse(TargetMath.solveTargeting(p.copy(prizeTapAx = 400.0), listOf(sample)).allowed)
        val subDeadTime = p.copy(prizeTapAx = 128.0, prizeTapBx = 261.25)
        assertFalse(TargetMath.solveTargeting(subDeadTime, listOf(sample)).allowed)
        assertEquals(120.0, TargetMath.predictU(p, CameraView.A, 0.05, 1, 0.0, 0)!!, 1e-6)
        assertNull(TargetMath.solveTrim(p, 200.0, 200.0))
    }

    @Test
    fun almostParallelCamerasAreRejectedEvenWhenTheProductRatioIsOne() {
        val p = fittedProfile().copy(a = 200.0, b = 0.0, d = 200.0, e = 1.0)
        assertFalse(TargetMath.solveTargeting(p, emptyList()).allowed)
    }

    @Test
    fun coverageGridAndOutlierCheckWork() {
        var mask = 0
        mask = TargetMath.updateCoverageMask(mask, 0.1, 0.1, 3.0, 3.0)
        mask = TargetMath.updateCoverageMask(mask, 2.9, 2.9, 3.0, 3.0)
        assertEquals("3x3 Grid: 2/9", TargetMath.formatCoverageGrid(mask))

        assertTrue(TargetMath.isCorrectionOutlier(45.0, listOf(4.0, -5.0, 6.0, -4.0), 3.0))
        assertFalse(TargetMath.isCorrectionOutlier(8.0, listOf(4.0, -5.0, 6.0, -4.0), 3.0))
    }
}
