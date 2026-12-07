package com.clawassistant.calibration

import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.AnchorPoint
import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure unit tests verifying Part 3 Calibration, D3 OLS fit, outliers, tau check, wobble, and score. */
class FitMathTest {

    private var rowId = 1L

    private fun tapRow(
        cam: CameraView,
        sx: Double,
        nx: Int,
        sy: Double,
        ny: Int,
        u: Double,
        tx: Double = sx,
        ty: Double = sy
    ) = CalibrationTapRow(
        id = rowId++,
        profileId = 1L,
        camera = cam,
        sxSec = sx,
        nxCount = nx,
        sySec = sy,
        nyCount = ny,
        uPx = u,
        txThisRoundSec = tx,
        tyThisRoundSec = ty,
        roundId = 1L,
        tapSource = "TEST",
        timestampMs = rowId * 1000L
    )

    private fun cameraFit(camera: CameraView, a: Double, b: Double) = CameraFit(
        camera = camera,
        h = 0.0,
        a = a,
        b = b,
        p = 0.0,
        q = 0.0,
        nxSeparable = false,
        nySeparable = false,
        residualsByRowId = emptyMap(),
        outlierRowIds = emptyList(),
        medianAbsResidual = 0.0
    )

    @Test
    fun fullFiveParameterD3FitRecoversExactConstants() {
        // True constants: h=120, a=210, p=21 (tauX=0.10s), b=40, q=6 (tauY=0.15s)
        fun trueU(sx: Double, nx: Int, sy: Double, ny: Int) =
            120.0 + 210.0 * sx - 21.0 * nx + 40.0 * sy - 6.0 * ny

        val combos = listOf(
            listOf(0.6, 1, 0.0, 0, 0.6, 0.0),
            listOf(1.2, 2, 0.0, 0, 1.2, 0.0),
            listOf(1.8, 1, 0.0, 0, 1.8, 0.0),
            listOf(0.6, 1, 0.6, 1, 0.6, 0.6),
            listOf(1.2, 2, 1.2, 2, 1.2, 1.2),
            listOf(1.8, 1, 1.8, 1, 1.8, 1.8),
            listOf(1.8, 2, 1.2, 1, 0.6, 1.2)
        )
        val rows = combos.map { c ->
            val sx = c[0] as Double
            val nx = c[1] as Int
            val sy = c[2] as Double
            val ny = c[3] as Int
            val tx = c[4] as Double
            val ty = c[5] as Double
            tapRow(CameraView.A, sx, nx, sy, ny, trueU(sx, nx, sy, ny), tx, ty)
        }

        val (fit, err) = FitMath.fitCamera(CameraView.A, rows, outlierMultiplier = 3.0)
        assertNull(err)
        assertNotNull(fit)
        assertEquals(120.0, fit!!.h, 1e-6)
        assertEquals(210.0, fit.a, 1e-6)
        assertEquals(21.0, fit.p, 1e-6)
        assertEquals(40.0, fit.b, 1e-6)
        assertEquals(6.0, fit.q, 1e-6)
        assertTrue(fit.outlierRowIds.isEmpty())
    }

    @Test
    fun singleButtonFourParameterModelRecoversTargetingInterceptAndSlopes() {
        // Single-button rounds always have nx=1, ny in {0, 1}.
        // True D2 params: h=150, a=220, p=22, b=35, q=7 -> targeting intercept c = h - p - q = 121.
        fun trueU(sx: Double, sy: Double, ny: Int) =
            150.0 + 220.0 * sx - 22.0 * 1 + 35.0 * sy - 7.0 * ny

        val rounds = listOf(0.6 to 1.2, 1.2 to 1.8, 1.8 to 0.6)
        val rows = buildList {
            for ((tx, ty) in rounds) {
                add(tapRow(CameraView.A, tx, 1, 0.0, 0, trueU(tx, 0.0, 0), tx, ty))
                add(tapRow(CameraView.A, tx, 1, ty, 1, trueU(tx, ty, 1), tx, ty))
            }
        }

        val (fit, err) = FitMath.fitCamera(CameraView.A, rows, outlierMultiplier = 3.0)
        assertNull(err)
        assertNotNull(fit)
        assertEquals(220.0, fit!!.a, 1e-6)
        assertEquals(35.0, fit.b, 1e-6)
        assertEquals(121.0, fit.effectiveIntercept(), 1e-6)
    }

    @Test
    fun outlierDetectionFlagsFarOffTapAndCleanlyRefitsWhenDropped() {
        val rounds = listOf(0.6 to 1.2, 1.2 to 1.8, 1.8 to 0.6, 1.0 to 1.4)
        val rows = mutableListOf<CalibrationTapRow>()
        for ((tx, ty) in rounds) {
            rows += tapRow(CameraView.B, tx, 1, 0.0, 0, 300.0 + 25.0 * tx, tx, ty)
            val bad = if (tx == 1.2) 85.0 else 0.0
            rows += tapRow(CameraView.B, tx, 1, ty, 1, 300.0 + 25.0 * tx + 240.0 * ty + bad, tx, ty)
        }

        val (fit1, err1) = FitMath.fitCamera(CameraView.B, rows, outlierMultiplier = 3.0)
        assertNull(err1)
        assertNotNull(fit1)
        assertTrue(fit1!!.outlierRowIds.isNotEmpty())

        // Drop flagged outliers and refit cleanly
        val cleaned = rows.map { if (it.id in fit1.outlierRowIds) it.copy(dropped = true) else it }
        val (fit2, err2) = FitMath.fitCamera(CameraView.B, cleaned, outlierMultiplier = 3.0)
        assertNull(err2)
        assertNotNull(fit2)
        val flaggedRows = rows.filter { it.id in fit1.outlierRowIds }
            .joinToString { "sx=${it.sxSec},sy=${it.sySec},ny=${it.nyCount},u=${it.uPx}" }
        assertEquals("Flagged rows: $flaggedRows", 25.0, fit2!!.a, 1e-6)
        assertEquals(240.0, fit2.b, 1e-6)
    }

    @Test
    fun requiresAtLeastSixRowsAndThreeDistinctLengthsPerAxis() {
        val tooFew = listOf(
            tapRow(CameraView.A, 0.6, 1, 0.0, 0, 200.0),
            tapRow(CameraView.A, 1.2, 1, 0.0, 0, 320.0),
            tapRow(CameraView.A, 1.8, 1, 0.0, 0, 440.0)
        )
        val (_, errFew) = FitMath.fitCamera(CameraView.A, tooFew, 3.0)
        assertNotNull(errFew)

        val sameLengths = List(6) {
            tapRow(CameraView.A, 1.0, 1, 1.0, 1, 300.0)
        }
        val (_, errVar) = FitMath.fitCamera(CameraView.A, sameLengths, 3.0)
        assertNotNull(errVar)
    }

    @Test
    fun tauDisagreementTriggersWarningAcrossCameras() {
        // Cam A: tauX = 0.05s (p=10, a=200); Cam B: tauX = 0.35s (p=70, d=200) -> diff 0.30s > 0.15s
        fun uA(sx: Double, nx: Int, sy: Double, ny: Int) = 100.0 + 200.0 * sx - 10.0 * nx + 20.0 * sy - 2.0 * ny
        fun uB(sx: Double, nx: Int, sy: Double, ny: Int) = 100.0 + 200.0 * sx - 70.0 * nx + 20.0 * sy - 2.0 * ny

        val combos = listOf(
            listOf(0.6, 1, 0.6, 1),
            listOf(1.2, 2, 0.6, 1),
            listOf(1.8, 1, 1.2, 2),
            listOf(0.6, 2, 1.8, 1),
            listOf(1.2, 1, 1.8, 2),
            listOf(1.8, 2, 1.2, 1)
        )
        val rows = combos.flatMap { c ->
            val sx = c[0] as Double; val nx = c[1] as Int; val sy = c[2] as Double; val ny = c[3] as Int
            listOf(
                tapRow(CameraView.A, sx, nx, sy, ny, uA(sx, nx, sy, ny), sx, sy),
                tapRow(CameraView.B, sx, nx, sy, ny, uB(sx, nx, sy, ny), sx, sy)
            )
        }
        val res = FitMath.fitBoth(rows, MachineProfile(prizeWidthPx = 80.0))
        assertTrue(res.warnings.isNotEmpty())
        assertTrue(res.modelError != null)
        assertEquals(0.0, res.cameraSeparation!!, 1e-6)
    }

    @Test
    fun normalizedCameraDeterminantAcceptsDistinctViewsAndRejectsParallelViews() {
        val viewA = cameraFit(CameraView.A, a = 200.0, b = 20.0)
        val distinctViewB = cameraFit(CameraView.B, a = 20.0, b = 200.0)
        val parallelViewB = cameraFit(CameraView.B, a = 100.0, b = 10.0)

        assertEquals(
            0.9801980198,
            FitMath.normalizedCameraDeterminant(viewA, distinctViewB)!!,
            1e-8
        )
        assertEquals(
            0.0,
            FitMath.normalizedCameraDeterminant(viewA, parallelViewB)!!,
            1e-8
        )
        assertNull(FitMath.normalizedCameraDeterminant(viewA, cameraFit(CameraView.B, 0.0, 0.0)))
    }

    @Test
    fun singlePlayAnchorIsPreferredForBothXAndZMovement() {
        val profile = MachineProfile(
            playX = 100f,
            playY = 200f,
            rightX = 300f,
            rightY = 400f,
            forwardX = 500f,
            forwardY = 600f
        )

        assertEquals(ButtonAnchor.PLAY, CalibrationSchedule.xAnchor(profile))
        assertEquals(ButtonAnchor.PLAY, CalibrationSchedule.yAnchor(profile))
        assertEquals(AnchorPoint(100f, 200f), profile.anchorPoint(ButtonAnchor.PLAY))
    }

    @Test
    fun edgeRulerWobbleTmaxAndScoreFormulasMatchSpec() {
        assertEquals(540.0, FitMath.applyEdgeRuler(500.0, TapTargetMode.LEFT_EDGE, 80.0)!!, 1e-6)
        assertEquals(460.0, FitMath.applyEdgeRuler(500.0, TapTargetMode.RIGHT_EDGE, 80.0)!!, 1e-6)
        assertNull(FitMath.applyEdgeRuler(500.0, TapTargetMode.LEFT_EDGE, null))

        assertEquals(3.7, FitMath.computeTmax(4.0, 0.3)!!, 1e-6)

        val sigma = FitMath.computeWobbleSigma(listOf(100.0, 104.0, 102.0))!!
        assertEquals(2.0, sigma, 1e-6)

        val rms = FitMath.computeRms(listOf(8.0, -8.0, 8.0, -8.0), windowSize = 8)!!
        assertEquals(8.0, rms, 1e-6)
        assertEquals(9.0, FitMath.computeScore(rms, prizeWidthPx = 80.0)!!, 1e-6)
        assertEquals(0.0, FitMath.computeScore(200.0, prizeWidthPx = 80.0)!!, 1e-6)
    }

    @Test
    fun oneRoundRecoversBothCrossCameraSlopesFromThreePositions() {
        val rows = listOf(
            tapRow(CameraView.A, 0.0, 0, 0.0, 0, 150.0),
            tapRow(CameraView.B, 0.0, 0, 0.0, 0, 120.0),
            tapRow(CameraView.A, 1.2, 1, 0.0, 0, 390.0),
            tapRow(CameraView.B, 1.2, 1, 0.0, 0, 96.0),
            tapRow(CameraView.A, 1.2, 1, 1.2, 1, 426.0),
            tapRow(CameraView.B, 1.2, 1, 1.2, 1, 312.0)
        )
        val profile = MachineProfile(prizeWidthPx = 80.0)
        val fit = FitMath.fitBoth(rows, profile)
        assertNull(fit.modelError)
        assertNull(fit.scoreOutOf10)
        assertEquals(FitQuality.SINGLE_CAPTURE, fit.quality)
        assertEquals(200.0, fit.fitA!!.a, 1e-6)
        assertEquals(30.0, fit.fitA!!.b, 1e-6)
        assertEquals(-20.0, fit.fitB!!.a, 1e-6)
        assertEquals(180.0, fit.fitB!!.b, 1e-6)

        val withoutIntermediate = rows.filter { it.nxCount == it.nyCount }
        val underdetermined = FitMath.fitBoth(withoutIntermediate, profile)
        assertNull(underdetermined.fitA)
        assertNull(underdetermined.fitB)

        val verified = rows + rows.last().copy(
            id = 99, predictionMissPx = 16.0, predictionPrizeWidthPx = 80.0, tapSource = "DRAG_DOT"
        )
        assertEquals(8.0, FitMath.fitBoth(verified, profile).scoreOutOf10!!, 1e-6)
        assertEquals(8.0, FitMath.verifiedScore(verified, profile.copy(prizeWidthPx = 40.0))!!, 1e-6)
    }

    @Test
    fun variedRoundsLearnDeadTimeAndImproveTheProvisionalProjection() {
        fun a(x: Double, z: Double) = 100 + 200 * (x - 0.12).coerceAtLeast(0.0) +
            25 * (z - 0.1).coerceAtLeast(0.0)
        fun b(x: Double, z: Double) = 130 + 20 * (x - 0.12).coerceAtLeast(0.0) +
            180 * (z - 0.1).coerceAtLeast(0.0)
        val home = listOf(tapRow(CameraView.A, 0.0, 0, 0.0, 0, a(0.0, 0.0)),
            tapRow(CameraView.B, 0.0, 0, 0.0, 0, b(0.0, 0.0)))
        val captures = listOf(1.2 to 1.2, 0.6 to 1.8, 1.8 to 0.6).mapIndexed { round, (x, z) ->
            listOf(
                tapRow(CameraView.A, x, 1, 0.0, 0, a(x, 0.0)),
                tapRow(CameraView.B, x, 1, 0.0, 0, b(x, 0.0)),
                tapRow(CameraView.A, x, 1, z, 1, a(x, z)),
                tapRow(CameraView.B, x, 1, z, 1, b(x, z))
            ).map { it.copy(roundId = round.toLong() + 1) }
        }
        val first = FitMath.fitBoth(home + captures.first(), MachineProfile())
        val learned = FitMath.fitBoth(home + captures.flatten(), MachineProfile())
        assertEquals(FitQuality.SINGLE_CAPTURE, first.quality)
        assertEquals(FitQuality.FULL_OLS, learned.quality)
        val actual = a(0.8, 1.0)
        val initialError = kotlin.math.abs(first.fitA!!.predict(0.8, 1, 1.0, 1) - actual)
        assertTrue(initialError > 1.0)
        assertEquals(actual, learned.fitA!!.predict(0.8, 1, 1.0, 1), 1e-6)
        assertEquals(0.12, learned.fitA!!.let { it.p / it.a }, 1e-6)
    }

    @Test
    fun sharedControlOnlyAcceptsPlayThenXThenZ() {
        val round = DirectionPresses()
        assertTrue(!round.take(DirectionPresses.Axis.X))
        assertTrue(!round.take(DirectionPresses.Axis.Z))
        assertTrue(round.start())
        assertTrue(!round.start())
        assertTrue(!round.take(DirectionPresses.Axis.Z))
        assertTrue(round.take(DirectionPresses.Axis.X))
        assertTrue(!round.take(DirectionPresses.Axis.X))
        assertTrue(round.take(DirectionPresses.Axis.Z))
        assertTrue(!round.take(DirectionPresses.Axis.Z))
        assertTrue(!round.take(DirectionPresses.Axis.X))
        assertTrue(!round.start())
        assertTrue(DirectionPresses().start())
    }

    @Test
    fun completeEndpointsAloneEstimateAPlaneWithoutClaimingDeadTime() {
        // Every moving capture has 1 X hold and 1 Z hold (nx=1, ny=1)
        fun uA(sx: Double, sy: Double) = 130.0 + 210.0 * sx + 25.0 * sy
        fun uB(sx: Double, sy: Double) = 110.0 + 15.0 * sx + 190.0 * sy

        val twoCaps = listOf(
            tapRow(CameraView.A, 0.0, 0, 0.0, 0, uA(0.0, 0.0), 0.0, 0.0),
            tapRow(CameraView.B, 0.0, 0, 0.0, 0, uB(0.0, 0.0), 0.0, 0.0),
            tapRow(CameraView.A, 0.6, 1, 1.2, 1, uA(0.6, 1.2), 0.6, 1.2),
            tapRow(CameraView.B, 0.6, 1, 1.2, 1, uB(0.6, 1.2), 0.6, 1.2),
            tapRow(CameraView.A, 1.8, 1, 0.6, 1, uA(1.8, 0.6), 1.8, 0.6),
            tapRow(CameraView.B, 1.8, 1, 0.6, 1, uB(1.8, 0.6), 1.8, 0.6)
        )
        val partial = FitMath.fitBoth(twoCaps, MachineProfile(prizeWidthPx = 80.0), allowProgressive = true)
        assertEquals(FitQuality.PARTIAL_PLANE, partial.quality)
        assertEquals(210.0, partial.fitA!!.a, 1e-6)
        assertEquals(25.0, partial.fitA!!.b, 1e-6)
        assertEquals(15.0, partial.fitB!!.a, 1e-6)
        assertEquals(190.0, partial.fitB!!.b, 1e-6)

        val fullPairs = listOf(1.2 to 1.2, 0.6 to 1.8, 1.8 to 0.6, 0.6 to 0.6, 1.2 to 1.8, 1.8 to 1.2)
        val fullRows = fullPairs.flatMap { (tx, ty) ->
            listOf(
                tapRow(CameraView.A, tx, 1, ty, 1, uA(tx, ty), tx, ty),
                tapRow(CameraView.B, tx, 1, ty, 1, uB(tx, ty), tx, ty)
            )
        }
        val full = FitMath.fitBoth(fullRows, MachineProfile(prizeWidthPx = 80.0), allowProgressive = true)
        assertEquals(FitQuality.PARTIAL_PLANE, full.quality)
        assertNull(full.modelError)
        assertEquals(210.0, full.fitA!!.a, 1e-6)
        assertEquals(25.0, full.fitA!!.b, 1e-6)
        assertEquals(190.0, full.fitB!!.b, 1e-6)
    }
}
