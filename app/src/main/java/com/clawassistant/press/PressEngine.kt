package com.clawassistant.press

import android.content.Context
import android.os.SystemClock
import com.clawassistant.debug.DebugLogStore
import com.clawassistant.profiles.AnchorPoint
import com.clawassistant.profiles.ButtonAnchor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Dispatches timed Accessibility gestures at saved anchors and logs requested vs. measured holds (E7).
 */
object PressEngine {
    private const val MAX_HISTORY = 40

    private val nextId = AtomicLong(1L)
    private val _isPressing = MutableStateFlow(false)
    val isPressing: StateFlow<Boolean> = _isPressing

    private val _latestPress = MutableStateFlow<PressRecord?>(null)
    val latestPress: StateFlow<PressRecord?> = _latestPress

    private val _history = MutableStateFlow<List<PressRecord>>(emptyList())
    val history: StateFlow<List<PressRecord>> = _history

    fun isServiceReady(): Boolean = ClawAccessibilityService.instance != null

    /**
     * Presses [anchor] at raw screen coordinates [point] for [durationMs] ms.
     * Logs anchor, T_ms, t_req, t_done, and (t_done - t_req) with timestamps.
     */
    fun press(
        context: Context,
        anchor: ButtonAnchor,
        point: AnchorPoint,
        durationMs: Long,
        targetToleranceMs: Int,
        onResult: ((PressRecord) -> Unit)? = null
    ): Boolean {
        val service = ClawAccessibilityService.instance
        if (service == null) {
            recordFailure(
                context, anchor, point, durationMs, targetToleranceMs,
                "Accessibility service not enabled", onResult
            )
            return false
        }
        PressMath.validateDurationMs(durationMs)?.let { reason ->
            recordFailure(context, anchor, point, durationMs, targetToleranceMs, reason, onResult)
            return false
        }
        if (!_isPressing.compareAndSet(false, true)) {
            recordFailure(
                context, anchor, point, durationMs, targetToleranceMs,
                "Another press is already running", onResult
            )
            return false
        }

        val id = nextId.getAndIncrement()
        val tReqNanos = SystemClock.elapsedRealtimeNanos()
        val tReqWallMs = System.currentTimeMillis()

        val dispatched = service.dispatchHold(point.x, point.y, durationMs) { cancelled ->
            val tDoneNanos = SystemClock.elapsedRealtimeNanos()
            val tDoneWallMs = System.currentTimeMillis()
            _isPressing.value = false

            val record = PressMath.measurePress(
                id = id,
                anchor = anchor,
                screenX = point.x,
                screenY = point.y,
                requestedMs = durationMs,
                tReqNanos = tReqNanos,
                tDoneNanos = tDoneNanos,
                tReqWallMs = tReqWallMs,
                tDoneWallMs = tDoneWallMs,
                targetToleranceMs = targetToleranceMs,
                cancelled = cancelled
            )
            publishRecord(context, record)
            onResult?.invoke(record)
        }

        if (!dispatched) {
            _isPressing.value = false
            recordFailure(
                context, anchor, point, durationMs, targetToleranceMs,
                "dispatchGesture returned false", onResult
            )
            return false
        }
        return true
    }

    /** Starts a continuous hold for Step 0 Tmax measurement until [stopContinuousHold] is called. */
    fun startContinuousHold(
        context: Context,
        anchor: ButtonAnchor,
        point: AnchorPoint,
        maximumMs: Long,
        onComplete: (elapsedSec: Double, cancelled: Boolean) -> Unit
    ): Boolean {
        val service = ClawAccessibilityService.instance ?: return false
        if (!_isPressing.compareAndSet(false, true)) return false
        val ok = service.startContinuousHold(point.x, point.y, maximumMs) { elapsedSec, cancelled ->
            _isPressing.value = false
            DebugLogStore.info(
                context,
                "CONTINUOUS_HOLD",
                String.format(
                    Locale.US,
                    "anchor=%s elapsed=%.3fs cancelled=%s",
                    anchor.displayName, elapsedSec, cancelled
                )
            )
            onComplete(elapsedSec, cancelled)
        }
        if (!ok) _isPressing.value = false
        return ok
    }

    fun stopContinuousHold(releaseTarget: () -> AnchorPoint?) {
        ClawAccessibilityService.instance?.stopContinuousHold(releaseTarget)
    }

    private fun publishRecord(context: Context, record: PressRecord) {
        _latestPress.value = record
        _history.value = (listOf(record) + _history.value).take(MAX_HISTORY)
        val status = when {
            record.cancelled -> "CANCELLED"
            record.withinTarget -> "PASS"
            else -> "OUT_OF_TOLERANCE"
        }
        val details = String.format(
            Locale.US,
            "anchor=%s xy=(%.0f,%.0f) T_ms=%d t_req_ms=%.3f t_done_ms=%.3f hold_ms=%.2f err_ms=%+.2f tol=±%dms %s",
            record.anchor.displayName,
            record.screenX,
            record.screenY,
            record.requestedMs,
            record.tReqNanos / 1_000_000.0,
            record.tDoneNanos / 1_000_000.0,
            record.measuredMs,
            record.errorMs,
            record.targetToleranceMs,
            status
        )
        DebugLogStore.info(context, "PRESS", details)
    }

    private fun recordFailure(
        context: Context,
        anchor: ButtonAnchor,
        point: AnchorPoint,
        durationMs: Long,
        targetToleranceMs: Int,
        reason: String,
        onResult: ((PressRecord) -> Unit)?
    ) {
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val nowWall = System.currentTimeMillis()
        val failed = PressRecord(
            id = nextId.getAndIncrement(),
            anchor = anchor,
            screenX = point.x,
            screenY = point.y,
            requestedMs = durationMs,
            tReqNanos = nowNanos,
            tDoneNanos = nowNanos,
            tReqWallMs = nowWall,
            tDoneWallMs = nowWall,
            measuredMs = 0.0,
            errorMs = -durationMs.toDouble(),
            targetToleranceMs = targetToleranceMs,
            withinTarget = false,
            cancelled = false,
            failureReason = reason
        )
        _latestPress.value = failed
        _history.value = (listOf(failed) + _history.value).take(MAX_HISTORY)
        DebugLogStore.warning(
            context,
            "PRESS_FAIL",
            "anchor=${anchor.displayName} T_ms=$durationMs reason=$reason"
        )
        onResult?.invoke(failed)
    }
}
