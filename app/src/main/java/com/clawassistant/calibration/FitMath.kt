package com.clawassistant.calibration

import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

enum class TapTargetMode(val label: String) {
    FEATURE("Cable"),
    LEFT_EDGE("Left"),
    RIGHT_EDGE("Right")
}

enum class FitQuality(val label: String) {
    FULL_OLS("FULL MODEL"),
    PARTIAL_PLANE("2-CAP FIT"),
    SINGLE_CAPTURE("1-CAP FIT")
}

data class CameraFit(
    val camera: CameraView,
    val h: Double,
    val a: Double,
    val b: Double,
    val p: Double,
    val q: Double,
    val nxSeparable: Boolean,
    val nySeparable: Boolean,
    val residualsByRowId: Map<Long, Double>,
    val outlierRowIds: List<Long>,
    val medianAbsResidual: Double,
    val quality: FitQuality = FitQuality.FULL_OLS
) {
    fun predict(sx: Double, nx: Int, sy: Double, ny: Int): Double =
        h + FitMath.axisDisplacement(a, p, sx, nx) + FitMath.axisDisplacement(b, q, sy, ny)

    fun effectiveIntercept(): Double = h - p - q
}

data class TwoCameraFitResult(
    val fitA: CameraFit?,
    val fitB: CameraFit?,
    val errorA: String? = null,
    val errorB: String? = null,
    val warnings: List<String> = emptyList(),
    val rmsPx: Double? = null,
    val scoreOutOf10: Double? = null,
    val cameraSeparation: Double? = null,
    val modelError: String? = null,
    val quality: FitQuality? = null
)

/**
 * Pure Kotlin V2 maths for Calibration & Fitting (Sections D1, D2, D3, D6, E1, E2, B.3, B.13),
 * plus progressive 1-capture & 2-capture fitting so a 1-button machine can run immediately
 * off 1 capture and upgrade automatically to full PDF D3 OLS as optional captures are added.
 */
object FitMath {

    private const val MIN_ROWS_PER_CAMERA = 6
    private const val MIN_DISTINCT_LENGTHS = 3
    private const val PIVOT_EPS = 1e-10
    private const val EPS_ABS_RESIDUAL = 1e-3

    /** Uses the clipped press law for the observed one-hold stages. */
    fun axisDisplacement(slope: Double, offset: Double, seconds: Double, presses: Int): Double {
        if (presses <= 0) return 0.0
        val linear = slope * seconds - offset * presses
        return if (linear * slope > 0.0) linear else 0.0
    }

    fun cameraSeparation(a: Double, b: Double, d: Double, e: Double): Double? {
        val angle = normalizedCameraDeterminant(a, b, d, e) ?: return null
        val products = abs(a * e) + abs(b * d)
        if (products <= PIVOT_EPS) return null
        return minOf(angle, abs(a * e - b * d) / products)
    }

    /** Edge + Ruler adjustment (Part 3 / B.13). Uses horizontal screen coordinate u only. */
    fun applyEdgeRuler(tapX: Double, mode: TapTargetMode, clawWidthPx: Double?): Double? = when (mode) {
        TapTargetMode.FEATURE -> tapX
        TapTargetMode.LEFT_EDGE -> clawWidthPx?.takeIf { it > 0.0 }?.let { tapX + it / 2.0 }
        TapTargetMode.RIGHT_EDGE -> clawWidthPx?.takeIf { it > 0.0 }?.let { tapX - it / 2.0 }
    }

    /** E1 Step 0: Tmax = elapsed hold - human stop reaction. */
    fun computeTmax(elapsedHoldSec: Double, humanStopReactionSec: Double): Double? =
        (elapsedHoldSec - humanStopReactionSec).takeIf { it.isFinite() && it > 0.0 }

    /** Sample standard deviation sigma over identical wobble test movements (E1 / D6). */
    fun computeWobbleSigma(movementsPx: List<Double>): Double? {
        if (movementsPx.size < 2) return null
        val mean = movementsPx.average()
        val sumSq = movementsPx.sumOf { (it - mean) * (it - mean) }
        return sqrt(sumSq / (movementsPx.size - 1))
    }

    /** Spread of endpoint positions for identical programmed moves in independent rounds. */
    fun repeatWobble(rows: List<CalibrationTapRow>): Double? {
        val spreads = rows.filter { !it.dropped && it.nxCount == 1 && it.nyCount in 0..1 }
            .groupBy { Triple(it.camera, roundKey(it.sxSec), roundKey(it.sySec)) }
            .values.mapNotNull { samples ->
                val repeats = samples.distinctBy { it.roundId }
                if (repeats.size >= 3) computeWobbleSigma(repeats.map { it.uPx }) else null
            }
        return spreads.takeIf { it.isNotEmpty() }?.let(::median)
    }

    /** D6 RMS over the newest N pooled residuals across both cameras. */
    fun computeRms(residualsPx: List<Double>, windowSize: Int): Double? {
        if (residualsPx.isEmpty() || windowSize <= 0) return null
        val recent = residualsPx.takeLast(windowSize)
        val meanSq = recent.sumOf { it * it } / recent.size.toDouble()
        return sqrt(meanSq)
    }

    /** D6 clamped score out of 10 = clamp(10 * (1 - RMS / W), 0, 10). */
    fun computeScore(rmsPx: Double?, prizeWidthPx: Double?): Double? {
        if (rmsPx == null || prizeWidthPx == null || prizeWidthPx <= 0.0) return null
        val raw = 10.0 * (1.0 - rmsPx / prizeWidthPx)
        return raw.coerceIn(0.0, 10.0)
    }

    /** Normalizes each verified miss to its own prize width before pooling the window. */
    fun verifiedScore(rows: List<CalibrationTapRow>, profile: MachineProfile): Double? {
        val misses = rows.asSequence().filter { !it.dropped }.mapNotNull { row ->
            val width = row.predictionPrizeWidthPx ?: profile.prizeWidthPx
            val miss = row.predictionMissPx
            if (width == null || width <= 0.0 || miss == null) null else miss / width
        }.toList()
        return computeScore(computeRms(misses, profile.scoreWindowSize), 1.0)
    }

    /**
     * Normalized determinant of the two camera axis-slope rows.
     * Values near zero mean both views project X and Z in nearly the same direction.
     */
    fun normalizedCameraDeterminant(fitA: CameraFit, fitB: CameraFit): Double? =
        normalizedCameraDeterminant(fitA.a, fitA.b, fitB.a, fitB.b)

    private fun normalizedCameraDeterminant(a: Double, b: Double, d: Double, e: Double): Double? {
        val normA = kotlin.math.hypot(a, b)
        val normB = kotlin.math.hypot(d, e)
        if (!normA.isFinite() || !normB.isFinite() || normA <= PIVOT_EPS || normB <= PIVOT_EPS) {
            return null
        }
        val determinant = abs(a * e - b * d)
        return (determinant / (normA * normB)).takeIf { it.isFinite() }
    }

    fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    /**
     * Strict PDF Section E2 least-squares fit (requires >=6 moving taps and >=3 lengths per axis).
     */
    fun fitCamera(
        camera: CameraView,
        allRows: List<CalibrationTapRow>,
        outlierMultiplier: Double
    ): Pair<CameraFit?, String?> {
        val active = allRows.filter { it.camera == camera && !it.dropped }
        val movingRows = active.filter { it.nxCount > 0 || it.nyCount > 0 }
        if (movingRows.size < MIN_ROWS_PER_CAMERA) {
            return null to "Camera ${camera.name}: need at least $MIN_ROWS_PER_CAMERA taps (have ${movingRows.size})."
        }

        val xLengths = movingRows.filter { it.nxCount > 0 }
            .map { roundKey(it.txThisRoundSec.takeIf { v -> v > 0.0 } ?: it.sxSec) }
            .distinct()
        val yLengths = movingRows.filter { it.nyCount > 0 }
            .map { roundKey(it.tyThisRoundSec.takeIf { v -> v > 0.0 } ?: it.sySec) }
            .distinct()
        if (xLengths.size < MIN_DISTINCT_LENGTHS || yLengths.size < MIN_DISTINCT_LENGTHS) {
            return null to "Camera ${camera.name}: need at least $MIN_DISTINCT_LENGTHS different press lengths per axis (X=${xLengths.size}, Z=${yLengths.size})."
        }

        return solveFullOls(camera, movingRows, outlierMultiplier)
    }

    /**
     * Progressive fit for live usage: uses full PDF D3/E2 OLS when >=6 varied taps/camera exist,
     * and gracefully falls back to 2-capture plane/line or 1-capture baseline when fewer taps exist.
     */
    fun fitCameraProgressive(
        camera: CameraView,
        allRows: List<CalibrationTapRow>,
        outlierMultiplier: Double,
        checkOutliers: Boolean = true
    ): Pair<CameraFit?, String?> {
        val active = allRows.filter { it.camera == camera && !it.dropped }
        val homeRows = active.filter { it.nxCount == 0 && it.nyCount == 0 }
        val movingRows = active.filter { it.nxCount > 0 || it.nyCount > 0 }

        if (movingRows.isEmpty()) {
            return null to "Cam ${if (camera == CameraView.A) "1" else "2"}: capture 1 round (X + Z) to calibrate."
        }

        val xLengths = movingRows.filter { it.nxCount > 0 }
            .map { roundKey(it.txThisRoundSec.takeIf { v -> v > 0.0 } ?: it.sxSec) }
            .distinct()
        val yLengths = movingRows.filter { it.nyCount > 0 }
            .map { roundKey(it.tyThisRoundSec.takeIf { v -> v > 0.0 } ?: it.sySec) }
            .distinct()

        // Full PDF E2 OLS when full data requirement is met
        if (movingRows.size >= MIN_ROWS_PER_CAMERA &&
            xLengths.size >= MIN_DISTINCT_LENGTHS &&
            yLengths.size >= MIN_DISTINCT_LENGTHS
        ) {
            val (full, _) = solveFullOls(camera, active, outlierMultiplier, checkOutliers)
            if (full != null) return full to null
        }

        // Progressive 2D plane fit when >=3 points (including optional home rows) have non-collinear (Sx, Sy)
        val combined = homeRows + movingRows
        if (combined.size >= 3) {
            val planeDesign = Array(combined.size) { i ->
                val r = combined[i]
                doubleArrayOf(1.0, r.sxSec, r.sySec)
            }
            val u = DoubleArray(combined.size) { i -> combined[i].uPx }
            val c = solveOrdinaryLeastSquares(planeDesign, u)
            if (c != null && abs(c[1]) + abs(c[2]) > 1e-4) {
                val residuals = LinkedHashMap<Long, Double>(combined.size)
                for (r in combined) {
                    residuals[r.id] = r.uPx - (c[0] + c[1] * r.sxSec + c[2] * r.sySec)
                }
                val medAbs = median(residuals.values.map { abs(it) })
                return CameraFit(
                    camera = camera,
                    h = c[0],
                    a = c[1],
                    b = c[2],
                    p = 0.0,
                    q = 0.0,
                    nxSeparable = false,
                    nySeparable = false,
                    residualsByRowId = residuals,
                    outlierRowIds = emptyList(),
                    medianAbsResidual = medAbs,
                    quality = if (combined.size == 3 && homeRows.size == 1 &&
                        movingRows.any { it.nyCount == 0 } && movingRows.any { it.nyCount > 0 }
                    ) FitQuality.SINGLE_CAPTURE else FitQuality.PARTIAL_PLANE
                ) to null
            }
        }

        return null to "Camera ${camera.name}: need three independent positions. Capture the start, after X, and after Z, or add a varied game."
    }

    private fun solveFullOls(
        camera: CameraView,
        rows: List<CalibrationTapRow>,
        outlierMultiplier: Double,
        checkOutliers: Boolean = true
    ): Pair<CameraFit?, String?> {
        val nxDistinct = rows.map { it.nxCount }.distinct().size
        val nyDistinct = rows.map { it.nyCount }.distinct().size
        val nxEqualNyEverywhere = rows.all { it.nxCount == it.nyCount }
        val nxVary = nxDistinct >= 2 && !nxEqualNyEverywhere
        val nyVary = nyDistinct >= 2 && !nxEqualNyEverywhere

        val h: Double
        val a: Double
        val p: Double
        val b: Double
        val q: Double

        if (nxVary && nyVary) {
            val design = Array(rows.size) { i ->
                val r = rows[i]
                doubleArrayOf(1.0, r.sxSec, r.nxCount.toDouble(), r.sySec, r.nyCount.toDouble())
            }
            val u = DoubleArray(rows.size) { i -> rows[i].uPx }
            val c = solveOrdinaryLeastSquares(design, u)
                ?: return null to "Camera ${camera.name}: presses are too similar (X^T X cannot be inverted). Add more varied presses."
            h = c[0]; a = c[1]; p = -c[2]; b = c[3]; q = -c[4]
        } else if (!nxVary && nyVary) {
            val design = Array(rows.size) { i ->
                val r = rows[i]
                doubleArrayOf(1.0, r.sxSec, r.sySec, r.nyCount.toDouble())
            }
            val u = DoubleArray(rows.size) { i -> rows[i].uPx }
            val c = solveOrdinaryLeastSquares(design, u)
                ?: return null to "Camera ${camera.name}: presses are too similar (X^T X cannot be inverted). Add more varied presses."
            h = c[0]; a = c[1]; p = 0.0; b = c[2]; q = -c[3]
        } else if (nxVary && !nyVary) {
            val design = Array(rows.size) { i ->
                val r = rows[i]
                doubleArrayOf(1.0, r.sxSec, r.nxCount.toDouble(), r.sySec)
            }
            val u = DoubleArray(rows.size) { i -> rows[i].uPx }
            val c = solveOrdinaryLeastSquares(design, u)
                ?: return null to "Camera ${camera.name}: presses are too similar (X^T X cannot be inverted). Add more varied presses."
            h = c[0]; a = c[1]; p = -c[2]; b = c[3]; q = 0.0
        } else {
            val design = Array(rows.size) { i ->
                val r = rows[i]
                doubleArrayOf(1.0, r.sxSec, r.sySec)
            }
            val u = DoubleArray(rows.size) { i -> rows[i].uPx }
            val c = solveOrdinaryLeastSquares(design, u)
                ?: return null to "Camera ${camera.name}: presses are too similar (X^T X cannot be inverted). Add more varied presses."
            h = c[0]; a = c[1]; p = 0.0; b = c[2]; q = 0.0
        }

        val residuals = LinkedHashMap<Long, Double>(rows.size)
        for (r in rows) {
            val pred = h + a * r.sxSec - p * r.nxCount + b * r.sySec - q * r.nyCount
            residuals[r.id] = r.uPx - pred
        }

        val absList = residuals.values.map { abs(it) }
        val medAbs = median(absList)
        val design = rows.map { designRow(it, nxVary, nyVary) }
        val reviewIndices = if (checkOutliers) rows.indices else IntRange.EMPTY
        val outlierCandidates = reviewIndices.mapNotNull { heldOutIndex ->
            val trainingRows = rows.indices.filter { it != heldOutIndex }
            val trainingDesign = Array(trainingRows.size) { i -> design[trainingRows[i]] }
            val trainingTargets = DoubleArray(trainingRows.size) { i -> rows[trainingRows[i]].uPx }
            val coefficients = solveOrdinaryLeastSquares(trainingDesign, trainingTargets) ?: return@mapNotNull null
            val trainingMedian = median(trainingRows.map { index ->
                abs(rows[index].uPx - dot(design[index], coefficients))
            })
            val heldOutResidual = abs(
                rows[heldOutIndex].uPx - dot(design[heldOutIndex], coefficients)
            )
            if (heldOutResidual > outlierMultiplier * trainingMedian.coerceAtLeast(EPS_ABS_RESIDUAL) &&
                trainingMedian * outlierMultiplier < medAbs
            ) {
                Triple(heldOutIndex, trainingMedian, heldOutResidual)
            } else {
                null
            }
        }
        val outliers = outlierCandidates
            .minWithOrNull(compareBy<Triple<Int, Double, Double>> { it.second }.thenByDescending { it.third })
            ?.first
            ?.let { listOf(rows[it].id) }
            ?: emptyList()

        return CameraFit(
            camera = camera,
            h = h,
            a = a,
            b = b,
            p = p,
            q = q,
            nxSeparable = nxVary,
            nySeparable = nyVary,
            residualsByRowId = residuals,
            outlierRowIds = outliers,
            medianAbsResidual = medAbs,
            quality = if (nxVary && nyVary) FitQuality.FULL_OLS else FitQuality.PARTIAL_PLANE
        ) to null
    }

    /**
     * Fits both cameras progressively (1-capture minimum up to full PDF D3 OLS),
     * runs D4 camera-separation check, D3 tau agreement check, and D6 pooled RMS & score.
     */
    fun fitBoth(
        allRows: List<CalibrationTapRow>,
        profile: MachineProfile,
        allowProgressive: Boolean = true,
        checkOutliers: Boolean = true
    ): TwoCameraFitResult {
        val (fitA, errA) = if (allowProgressive) {
            fitCameraProgressive(CameraView.A, allRows, profile.outlierMedianMultiplier, checkOutliers)
        } else {
            fitCamera(CameraView.A, allRows, profile.outlierMedianMultiplier)
        }
        val (fitB, errB) = if (allowProgressive) {
            fitCameraProgressive(CameraView.B, allRows, profile.outlierMedianMultiplier, checkOutliers)
        } else {
            fitCamera(CameraView.B, allRows, profile.outlierMedianMultiplier)
        }
        val warnings = mutableListOf<String>()
        var cameraSeparation: Double? = null
        var modelError: String? = null

        if (fitA != null && fitB != null) {
            cameraSeparation = cameraSeparation(fitA.a, fitA.b, fitB.a, fitB.b) ?: 0.0
            if (cameraSeparation < profile.camerasTooAlikeLimit) {
                modelError = String.format(
                    java.util.Locale.US,
                    "Camera views are too similar (normalized determinant %s; must be > %.2f). Recalibrate with distinct views.",
                    String.format(java.util.Locale.US, "%.3f", cameraSeparation),
                    profile.camerasTooAlikeLimit
                )
            }
            if (fitA.nxSeparable && fitB.nxSeparable &&
                abs(fitA.a) > PIVOT_EPS && abs(fitB.a) > PIVOT_EPS
            ) {
                val tauXa = fitA.p / fitA.a
                val tauXb = fitB.p / fitB.a
                if (abs(tauXa - tauXb) > profile.tauAgreementLimitSec) {
                    warnings += "X dead-time estimates disagree across cameras (${formatSec(tauXa)}s vs ${formatSec(tauXb)}s). Check taps or mapping."
                }
            }
            if (fitA.nySeparable && fitB.nySeparable &&
                abs(fitA.b) > PIVOT_EPS && abs(fitB.b) > PIVOT_EPS
            ) {
                val tauYa = fitA.q / fitA.b
                val tauYb = fitB.q / fitB.b
                if (abs(tauYa - tauYb) > profile.tauAgreementLimitSec) {
                    warnings += "Y/Z dead-time estimates disagree across cameras (${formatSec(tauYa)}s vs ${formatSec(tauYb)}s). Check taps or mapping."
                }
            }
        }

        val observedMisses = allRows.filter { !it.dropped }
            .sortedWith(compareBy(CalibrationTapRow::timestampMs, CalibrationTapRow::id))
            .mapNotNull { it.predictionMissPx }
        val rms = computeRms(observedMisses, profile.scoreWindowSize)
        val score = verifiedScore(allRows.sortedWith(compareBy(CalibrationTapRow::timestampMs, CalibrationTapRow::id)), profile)
        val overallQuality = when {
            fitA == null || fitB == null -> null
            fitA.quality == FitQuality.SINGLE_CAPTURE || fitB.quality == FitQuality.SINGLE_CAPTURE -> FitQuality.SINGLE_CAPTURE
            fitA.quality == FitQuality.PARTIAL_PLANE || fitB.quality == FitQuality.PARTIAL_PLANE -> FitQuality.PARTIAL_PLANE
            else -> FitQuality.FULL_OLS
        }

        return TwoCameraFitResult(
            fitA = fitA,
            fitB = fitB,
            errorA = errA,
            errorB = errB,
            warnings = warnings,
            rmsPx = rms,
            scoreOutOf10 = score,
            cameraSeparation = cameraSeparation,
            modelError = modelError,
            quality = overallQuality
        )
    }

    /** Scaled QR least squares. Returns null when independent coefficients cannot be estimated. */
    fun solveOrdinaryLeastSquares(x: Array<DoubleArray>, u: DoubleArray): DoubleArray? {
        val cols = x.firstOrNull()?.size ?: return null
        if (cols == 0 || x.size < cols || u.size != x.size ||
            x.any { it.size != cols || it.any { value -> !value.isFinite() } } ||
            u.any { !it.isFinite() }
        ) return null

        val vectors = Array(cols) { col -> DoubleArray(x.size) { row -> x[row][col] } }
        val scale = DoubleArray(cols) { sqrt(dot(vectors[it], vectors[it])) }
        val upper = Array(cols) { DoubleArray(cols) }
        val projected = DoubleArray(cols)
        for (col in vectors.indices) {
            if (scale[col] <= PIVOT_EPS || !scale[col].isFinite()) return null
            val v = vectors[col]
            for (row in v.indices) v[row] /= scale[col]
            for (prev in 0 until col) {
                val q = vectors[prev]
                val projection = dot(q, v)
                upper[prev][col] = projection
                for (row in v.indices) v[row] -= projection * q[row]
            }
            val norm = sqrt(dot(v, v))
            if (norm <= PIVOT_EPS) return null
            upper[col][col] = norm
            for (row in v.indices) v[row] /= norm
            projected[col] = dot(v, u)
        }
        val result = DoubleArray(cols)
        for (col in cols - 1 downTo 0) {
            val remainder = (col + 1 until cols).sumOf { upper[col][it] * result[it] }
            result[col] = (projected[col] - remainder) / upper[col][col]
        }
        return DoubleArray(cols) { result[it] / scale[it] }.takeIf { it.all(Double::isFinite) }
    }

    private fun roundKey(v: Double): Long = (v * 1000.0).roundToLong()

    private fun designRow(row: CalibrationTapRow, nxVary: Boolean, nyVary: Boolean): DoubleArray = when {
        nxVary && nyVary -> doubleArrayOf(
            1.0, row.sxSec, row.nxCount.toDouble(), row.sySec, row.nyCount.toDouble()
        )
        !nxVary && nyVary -> doubleArrayOf(1.0, row.sxSec, row.sySec, row.nyCount.toDouble())
        nxVary && !nyVary -> doubleArrayOf(
            1.0, row.sxSec, row.nxCount.toDouble(), row.sySec
        )
        else -> doubleArrayOf(1.0, row.sxSec, row.sySec)
    }

    private fun dot(left: DoubleArray, right: DoubleArray): Double =
        left.indices.sumOf { left[it] * right[it] }

    private fun formatSec(v: Double): String = String.format(java.util.Locale.US, "%.2f", v)
}
