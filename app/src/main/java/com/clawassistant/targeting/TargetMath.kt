package com.clawassistant.targeting

import com.clawassistant.calibration.FitMath
import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import com.clawassistant.profiles.ProfileRules
import kotlin.math.abs

data class TargetingSolution(
    val allowed: Boolean,
    val txSec: Double? = null,
    val tySec: Double? = null,
    val cameraSeparation: Double? = null,
    val blockingError: String? = null,
    val warning: String? = null
)

data class TrimSolution(
    val zxSec: Double?,
    val zySec: Double?,
    val holdXSec: Double?,
    val holdYSec: Double?,
    val warning: String? = null
)

/**
 * Pure Kotlin V2 maths for Two-Camera Targeting (D4/E3), Animated Dot Prediction (D7),
 * Drag-the-dot Correction Outliers (E4), Trim Press (D8), and 3x3 Coverage Grid.
 */
object TargetMath {

    private const val EPS = 1e-10

    /**
     * D4 & E3: Solves Tx, Ty before GO once both prize taps PA and PB exist.
     * Applies exact check order:
     *   1. Cameras too alike: |Δ| / (|a*e| + |b*d|) < camerasTooAlikeLimit -> stop & warn
     *   2. Out of reach: Tx < 0 or Ty < 0 or > Tmax -> stop & warn (Rule B.15)
     *   3. Outside calibrated range: outside [0.7 * minCal .. 1.3 * maxCal] -> warn, still allow
     */
    fun solveTargeting(
        profile: MachineProfile,
        calibrationRows: List<CalibrationTapRow>
    ): TargetingSolution {
        val pA = profile.prizeTapAx ?: return TargetingSolution(false, blockingError = "Tap prize in Camera 1 first.")
        val pB = profile.prizeTapBx ?: return TargetingSolution(false, blockingError = "Tap prize in Camera 2 first.")

        val hA = profile.hA; val a = profile.a; val b = profile.b; val pA0 = profile.pA; val qA = profile.qA
        val hB = profile.hB; val d = profile.d; val e = profile.e; val pB0 = profile.pB; val qB = profile.qB
        if (hA == null || a == null || b == null || pA0 == null || qA == null ||
            hB == null || d == null || e == null || pB0 == null || qB == null
        ) {
            return TargetingSolution(false, blockingError = "Finish calibration fit before aiming.")
        }

        val cA = hA - pA0 - qA
        val cB = hB - pB0 - qB
        val rA = pA - cA
        val rB = pB - cB

        val delta = a * e - b * d
        val denom = abs(a * e) + abs(b * d)
        val separation = if (denom > EPS) abs(delta) / denom else 0.0

        // Check 1: Cameras too alike
        if (denom <= EPS || separation < profile.camerasTooAlikeLimit) {
            return TargetingSolution(
                allowed = false,
                cameraSeparation = separation,
                blockingError = "Cameras too alike (${String.format("%.2f", separation)} < ${profile.camerasTooAlikeLimit})."
            )
        }

        val tx = (e * rA - b * rB) / delta
        val ty = (a * rB - d * rA) / delta
        if (!tx.isFinite() || !ty.isFinite()) {
            return TargetingSolution(false, blockingError = "Target calculation failed.")
        }

        // Check 2: Out of reach (never press outside 0..Tmax per Rule B.15)
        if (tx < 0.0 || ty < 0.0) {
            return TargetingSolution(
                allowed = false,
                txSec = tx,
                tySec = ty,
                cameraSeparation = separation,
                blockingError = "Out of reach (negative hold time)."
            )
        }
        val tmaxX = profile.tmaxXSec
        val tmaxY = profile.tmaxYSec
        if ((tmaxX != null && tx > tmaxX) || (tmaxY != null && ty > tmaxY)) {
            return TargetingSolution(
                allowed = false,
                txSec = tx,
                tySec = ty,
                cameraSeparation = separation,
                blockingError = "Out of reach (exceeds machine wall Tmax)."
            )
        }

        // Check 3: Outside calibrated range (warn, still allowed)
        val (minX, maxX, minY, maxY) = calibratedRange(profile, calibrationRows)
        val outX = tx < profile.outsideRangeMinMultiplier * minX || tx > profile.outsideRangeMaxMultiplier * maxX
        val outY = ty < profile.outsideRangeMinMultiplier * minY || ty > profile.outsideRangeMaxMultiplier * maxY
        val warning = if (outX || outY) "Outside calibrated range — shot will extrapolate." else null

        return TargetingSolution(
            allowed = true,
            txSec = tx,
            tySec = ty,
            cameraSeparation = separation,
            warning = warning
        )
    }

    /** D2 prediction û for camera [view] given total holds (Sx, nx, Sy, ny). */
    fun predictU(
        profile: MachineProfile,
        view: CameraView,
        sxSec: Double,
        nxCount: Int,
        sySec: Double,
        nyCount: Int
    ): Double? {
        return when (view) {
            CameraView.A -> {
                val h = profile.hA ?: return null
                val a = profile.a ?: return null
                val b = profile.b ?: return null
                val p = profile.pA ?: return null
                val q = profile.qA ?: return null
                h + a * sxSec - p * nxCount + b * sySec - q * nyCount
            }
            CameraView.B -> {
                val h = profile.hB ?: return null
                val d = profile.d ?: return null
                val e = profile.e ?: return null
                val p = profile.pB ?: return null
                val q = profile.qB ?: return null
                h + d * sxSec - p * nxCount + e * sySec - q * nyCount
            }
        }
    }

    /**
     * D7: Interpolates the dot position along a straight line from [uStart] to [uEnd]
     * between [pressStartNanos + D] and [pressEndNanos + D].
     */
    fun animatedDotPosition(
        uStart: Double,
        uEnd: Double,
        pressStartNanos: Long,
        pressEndNanos: Long,
        nowNanos: Long,
        dotLagSec: Double
    ): Double {
        val lagNanos = (dotLagSec * 1_000_000_000.0).toLong()
        val animStart = pressStartNanos + lagNanos
        val animEnd = pressEndNanos + lagNanos
        if (nowNanos <= animStart || animEnd <= animStart) return uStart
        if (nowNanos >= animEnd) return uEnd
        val t = (nowNanos - animStart).toDouble() / (animEnd - animStart).toDouble()
        return uStart + (uEnd - uStart) * t.coerceIn(0.0, 1.0)
    }

    /**
     * E4: Checks whether a drag-the-dot miss m is above outlierMultiplier * median(recent |m|).
     */
    fun isCorrectionOutlier(
        missPx: Double,
        recentMissesPx: List<Double>,
        outlierMultiplier: Double
    ): Boolean {
        if (recentMissesPx.size < 2) return false
        val med = FitMath.median(recentMissesPx.map { abs(it) })
        if (med <= 1e-3) return abs(missPx) > 1.0
        return abs(missPx) > outlierMultiplier * med
    }

    /**
     * D8: Solves trim press (zx, zy) from current tapped claw position (uANow, uBNow).
     * Skips an axis if |z| < minTrimHoldSec or z < 0 (never reverse).
     */
    fun solveTrim(
        profile: MachineProfile,
        uANow: Double,
        uBNow: Double
    ): TrimSolution? {
        val pA = profile.prizeTapAx ?: return null
        val pB = profile.prizeTapBx ?: return null
        val a = profile.a ?: return null
        val b = profile.b ?: return null
        val d = profile.d ?: return null
        val e = profile.e ?: return null
        val delta = a * e - b * d
        val denom = abs(a * e) + abs(b * d)
        if (denom <= EPS || abs(delta) / denom < profile.camerasTooAlikeLimit) {
            return TrimSolution(null, null, null, null, "Cameras too alike to trim.")
        }

        val rA = pA - uANow
        val rB = pB - uBNow
        val zx = (e * rA - b * rB) / delta
        val zy = (a * rB - d * rA) / delta

        val tauX = averageTau(profile.pA, a, profile.pB, d)
        val tauY = averageTau(profile.qA, b, profile.qB, e)

        val holdX = if (zx >= profile.minTrimHoldSec) zx + tauX else null
        val holdY = if (zy >= profile.minTrimHoldSec) zy + tauY else null
        return TrimSolution(zx, zy, holdX, holdY)
    }

    /** Marks the 3x3 sector bit (0..8) for (Tx/TmaxX, Ty/TmaxY). */
    fun updateCoverageMask(currentMask: Int, tx: Double, ty: Double, tmaxX: Double?, tmaxY: Double?): Int {
        val fx = if (tmaxX != null && tmaxX > 0.0) (tx / tmaxX).coerceIn(0.0, 0.999) else 0.5
        val fy = if (tmaxY != null && tmaxY > 0.0) (ty / tmaxY).coerceIn(0.0, 0.999) else 0.5
        val col = (fx * 3.0).toInt().coerceIn(0, 2)
        val row = (fy * 3.0).toInt().coerceIn(0, 2)
        val bit = row * 3 + col
        return currentMask or (1 shl bit)
    }

    fun formatCoverageGrid(mask: Int): String {
        val filled = Integer.bitCount(mask and 0x1FF)
        return "3x3 Grid: $filled/9"
    }

    private fun averageTau(p1: Double?, s1: Double, p2: Double?, s2: Double): Double {
        val t1 = if (p1 != null && abs(s1) > EPS) p1 / s1 else 0.0
        val t2 = if (p2 != null && abs(s2) > EPS) p2 / s2 else 0.0
        return (t1 + t2) / 2.0
    }

    private fun calibratedRange(
        profile: MachineProfile,
        rows: List<CalibrationTapRow>
    ): List<Double> {
        val fallback = ProfileRules.parseCalibrationPressLengths(profile.calPressLengthsSec)
            ?: listOf(0.6, 1.2, 1.8)
        val active = rows.filter { !it.dropped }
        val xs = active.filter { it.nxCount > 0 }.mapNotNull { it.txThisRoundSec.takeIf { v -> v > 0.0 } }
            .ifEmpty { fallback }
        val ys = active.filter { it.nyCount > 0 }.mapNotNull { it.tyThisRoundSec.takeIf { v -> v > 0.0 } }
            .ifEmpty { fallback }
        return listOf(xs.min(), xs.max(), ys.min(), ys.max())
    }
}
