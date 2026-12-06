package com.clawassistant.calibration

import com.clawassistant.profiles.CalibrationTapRow
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

enum class TapTargetMode(val label: String) {
    FEATURE("FEATURE"),
    LEFT_EDGE("L-EDGE"),
    RIGHT_EDGE("R-EDGE")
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
        h + a * sx - p * nx + b * sy - q * ny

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

    /**
     * Normalized determinant of the two camera axis-slope rows.
     * Values near zero mean both views project X and Z in nearly the same direction.
     */
    fun normalizedCameraDeterminant(fitA: CameraFit, fitB: CameraFit): Double? {
        val normA = sqrt(fitA.a * fitA.a + fitA.b * fitA.b)
        val normB = sqrt(fitB.a * fitB.a + fitB.b * fitB.b)
        if (!normA.isFinite() || !normB.isFinite() || normA <= PIVOT_EPS || normB <= PIVOT_EPS) {
            return null
        }
        val determinant = abs(fitA.a * fitB.b - fitA.b * fitB.a)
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
        outlierMultiplier: Double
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
            val (full, err) = solveFullOls(camera, movingRows, outlierMultiplier)
            if (full != null) return full to null
            if (err != null && movingRows.size >= MIN_ROWS_PER_CAMERA) {
                // Fall through to 2D plane if OLS matrix was rank-deficient in nx/ny
            }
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
                    quality = FitQuality.PARTIAL_PLANE
                ) to null
            }
        }

        // 2+ varied moving captures without home: fit primary axis per camera (A->X, B->Z)
        if (movingRows.size >= 2) {
            val primaryCoords = movingRows.map { r -> if (camera == CameraView.A) r.sxSec else r.sySec }
            if (primaryCoords.distinctBy { roundKey(it) }.size >= 2) {
                val design1d = Array(movingRows.size) { i -> doubleArrayOf(1.0, primaryCoords[i]) }
                val u = DoubleArray(movingRows.size) { i -> movingRows[i].uPx }
                val c = solveOrdinaryLeastSquares(design1d, u)
                if (c != null) {
                    val a = if (camera == CameraView.A) c[1] else 0.0
                    val b = if (camera == CameraView.B) c[1] else 0.0
                    val residuals = LinkedHashMap<Long, Double>(movingRows.size)
                    for (r in movingRows) {
                        residuals[r.id] = r.uPx - (c[0] + a * r.sxSec + b * r.sySec)
                    }
                    return CameraFit(
                        camera = camera,
                        h = c[0],
                        a = a,
                        b = b,
                        p = 0.0,
                        q = 0.0,
                        nxSeparable = false,
                        nySeparable = false,
                        residualsByRowId = residuals,
                        outlierRowIds = emptyList(),
                        medianAbsResidual = median(residuals.values.map { abs(it) }),
                        quality = FitQuality.PARTIAL_PLANE
                    ) to null
                }
            }
        }

        // Minimum 1-capture mode: 1 idle home tap + 1 moving round (X + Z)
        if (homeRows.isNotEmpty() && movingRows.isNotEmpty()) {
            val h = homeRows.map { it.uPx }.average()
            val sample = movingRows.last()
            val primarySec = if (camera == CameraView.A) sample.sxSec else sample.sySec
            if (primarySec <= 0.05) {
                return null to "Cam ${if (camera == CameraView.A) "1" else "2"}: hold duration too short for 1-capture fit."
            }
            val slope = (sample.uPx - h) / primarySec
            if (!slope.isFinite() || abs(slope) < 1e-3) {
                return null to "Cam ${if (camera == CameraView.A) "1" else "2"}: claw didn't move enough on primary axis — add another calibration."
            }
            val a = if (camera == CameraView.A) slope else 0.0
            val b = if (camera == CameraView.B) slope else 0.0
            return CameraFit(
                camera = camera,
                h = h,
                a = a,
                b = b,
                p = 0.0,
                q = 0.0,
                nxSeparable = false,
                nySeparable = false,
                residualsByRowId = mapOf(sample.id to 0.0),
                outlierRowIds = emptyList(),
                medianAbsResidual = 0.0,
                quality = FitQuality.SINGLE_CAPTURE
            ) to null
        }

        return null to "Cam ${if (camera == CameraView.A) "1" else "2"}: tap idle claw at Start OR add 1 more varied calibration."
    }

    private fun solveFullOls(
        camera: CameraView,
        rows: List<CalibrationTapRow>,
        outlierMultiplier: Double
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
        val outlierCandidates = rows.indices.mapNotNull { heldOutIndex ->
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
            quality = FitQuality.FULL_OLS
        ) to null
    }

    /**
     * Fits both cameras progressively (1-capture minimum up to full PDF D3 OLS),
     * runs D4 camera-separation check, D3 tau agreement check, and D6 pooled RMS & score.
     */
    fun fitBoth(
        allRows: List<CalibrationTapRow>,
        profile: MachineProfile,
        allowProgressive: Boolean = true
    ): TwoCameraFitResult {
        val (fitA, errA) = if (allowProgressive) {
            fitCameraProgressive(CameraView.A, allRows, profile.outlierMedianMultiplier)
        } else {
            fitCamera(CameraView.A, allRows, profile.outlierMedianMultiplier)
        }
        val (fitB, errB) = if (allowProgressive) {
            fitCameraProgressive(CameraView.B, allRows, profile.outlierMedianMultiplier)
        } else {
            fitCamera(CameraView.B, allRows, profile.outlierMedianMultiplier)
        }
        val warnings = mutableListOf<String>()
        var cameraSeparation: Double? = null
        var modelError: String? = null

        if (fitA != null && fitB != null) {
            cameraSeparation = normalizedCameraDeterminant(fitA, fitB)
            if (cameraSeparation == null || cameraSeparation <= profile.camerasTooAlikeLimit) {
                modelError = String.format(
                    java.util.Locale.US,
                    "Camera views are too similar (normalized determinant %s; must be > %.2f). Recalibrate with distinct views.",
                    cameraSeparation?.let { String.format(java.util.Locale.US, "%.3f", it) } ?: "unavailable",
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

        val orderedActive = allRows.filter { !it.dropped && (it.nxCount > 0 || it.nyCount > 0) }
        val pooledResiduals = orderedActive.mapNotNull { row ->
            when (row.camera) {
                CameraView.A -> fitA?.residualsByRowId?.get(row.id)
                CameraView.B -> fitB?.residualsByRowId?.get(row.id)
            }
        }
        val rms = computeRms(pooledResiduals, profile.scoreWindowSize)
        val score = computeScore(rms, profile.prizeWidthPx)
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

    /**
     * Solves c = (X^T X)^(-1) X^T u via Gaussian elimination with partial pivoting.
     * Returns null if X^T X is singular or ill-conditioned.
     */
    fun solveOrdinaryLeastSquares(x: Array<DoubleArray>, u: DoubleArray): DoubleArray? {
        if (x.isEmpty()) return null
        val n = x.size
        val cols = x[0].size
        if (n < cols) return null

        val ata = Array(cols) { DoubleArray(cols) }
        val atu = DoubleArray(cols)
        for (i in 0 until n) {
            val row = x[i]
            val target = u[i]
            for (r in 0 until cols) {
                atu[r] += row[r] * target
                for (c in 0 until cols) {
                    ata[r][c] += row[r] * row[c]
                }
            }
        }

        val aug = Array(cols) { r ->
            DoubleArray(cols + 1) { c -> if (c < cols) ata[r][c] else atu[r] }
        }

        for (col in 0 until cols) {
            var pivotRow = col
            var bestVal = abs(aug[col][col])
            for (r in col + 1 until cols) {
                val candidate = abs(aug[r][col])
                if (candidate > bestVal) {
                    bestVal = candidate
                    pivotRow = r
                }
            }
            if (!bestVal.isFinite() || bestVal < PIVOT_EPS) return null

            if (pivotRow != col) {
                val tmp = aug[col]
                aug[col] = aug[pivotRow]
                aug[pivotRow] = tmp
            }

            val pivot = aug[col][col]
            for (c in col..cols) aug[col][c] /= pivot

            for (r in 0 until cols) {
                if (r == col) continue
                val factor = aug[r][col]
                if (factor == 0.0) continue
                for (c in col..cols) {
                    aug[r][c] -= factor * aug[col][c]
                }
            }
        }

        val result = DoubleArray(cols) { r -> aug[r][cols] }
        if (result.any { !it.isFinite() }) return null
        return result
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
