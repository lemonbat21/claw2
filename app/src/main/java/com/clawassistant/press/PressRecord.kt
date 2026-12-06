package com.clawassistant.press

import com.clawassistant.profiles.ButtonAnchor
import kotlin.math.abs

/**
 * Timestamped record of a single injected gesture press (Section E7).
 */
data class PressRecord(
    val id: Long,
    val anchor: ButtonAnchor,
    val screenX: Float,
    val screenY: Float,
    val requestedMs: Long,
    val tReqNanos: Long,
    val tDoneNanos: Long,
    val tReqWallMs: Long,
    val tDoneWallMs: Long,
    val measuredMs: Double,
    val errorMs: Double,
    val targetToleranceMs: Int,
    val withinTarget: Boolean,
    val cancelled: Boolean,
    val failureReason: String? = null
) {
    fun shortSummary(): String {
        if (failureReason != null) return "${anchor.shortLabel}: FAILED ($failureReason)"
        val req = requestedMs
        val actual = kotlin.math.round(measuredMs).toLong()
        val err = kotlin.math.round(errorMs).toLong()
        val sign = if (err >= 0) "+" else ""
        val status = when {
            cancelled -> "CANCELLED"
            withinTarget -> "PASS"
            else -> "OUT (±${targetToleranceMs}ms)"
        }
        return "${anchor.shortLabel} ${req}ms -> ${actual}ms (${sign}${err}ms) $status"
    }
}

/** Pure Kotlin press timing math and validation (unit-testable without Android). */
object PressMath {
    const val MIN_GESTURE_MS = 1L
    const val MAX_GESTURE_MS = 60_000L

    fun validateDurationMs(durationMs: Long): String? {
        if (durationMs < MIN_GESTURE_MS) return "Hold must be at least $MIN_GESTURE_MS ms"
        if (durationMs > MAX_GESTURE_MS) return "Hold cannot exceed $MAX_GESTURE_MS ms"
        return null
    }

    fun secondsToMillis(seconds: Double): Long = kotlin.math.round(seconds * 1_000.0).toLong()

    fun measurePress(
        id: Long,
        anchor: ButtonAnchor,
        screenX: Float,
        screenY: Float,
        requestedMs: Long,
        tReqNanos: Long,
        tDoneNanos: Long,
        tReqWallMs: Long,
        tDoneWallMs: Long,
        targetToleranceMs: Int,
        cancelled: Boolean
    ): PressRecord {
        val elapsedNanos = (tDoneNanos - tReqNanos).coerceAtLeast(0L)
        val measuredMs = elapsedNanos / 1_000_000.0
        val errorMs = measuredMs - requestedMs.toDouble()
        val withinTarget = !cancelled && abs(errorMs) <= targetToleranceMs.toDouble()
        return PressRecord(
            id = id,
            anchor = anchor,
            screenX = screenX,
            screenY = screenY,
            requestedMs = requestedMs,
            tReqNanos = tReqNanos,
            tDoneNanos = tDoneNanos,
            tReqWallMs = tReqWallMs,
            tDoneWallMs = tDoneWallMs,
            measuredMs = measuredMs,
            errorMs = errorMs,
            targetToleranceMs = targetToleranceMs,
            withinTarget = withinTarget,
            cancelled = cancelled
        )
    }
}
