package com.clawassistant.press

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Minimal gesture-only AccessibilityService for V2 Press Engine & Calibration.
 * Never inspects window content or reads screen pixels.
 */
class ClawAccessibilityService : AccessibilityService() {

    companion object {
        private const val CONTINUOUS_MAX_MS = 45_000L
        private const val CANCEL_FALLBACK_DELAY_MS = 40L
        private const val CANCEL_TAP_MS = 12L

        @Volatile
        var instance: ClawAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected
    }

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var continuousActive = false

    @Volatile
    private var continuousStopRequested = false

    @Volatile
    private var continuousStartNanos = 0L

    @Volatile
    private var continuousStopNanos = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        continuousActive = false
        continuousStopRequested = true
        handler.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
        _connected.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        continuousActive = false
        continuousStopRequested = true
        handler.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
        _connected.value = false
        super.onDestroy()
    }

    /**
     * Dispatches a single touch-and-hold gesture at raw screen coordinates ([x], [y])
     * held for [durationMs] milliseconds.
     */
    fun dispatchHold(
        x: Float,
        y: Float,
        durationMs: Long,
        onComplete: (cancelled: Boolean) -> Unit
    ): Boolean {
        val clampedMs = durationMs.coerceIn(PressMath.MIN_GESTURE_MS, PressMath.MAX_GESTURE_MS)
        val path = buildPointPath(x, y)
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onComplete(false)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onComplete(true)
                }
            },
            null
        )
    }

    /**
     * Starts a single continuous hold stroke (up to [maxDurationMs]) for Step 0 Tmax.
     * Avoids chained `continueStroke` discontinuities that some devices cancel immediately.
     * Calling [stopContinuousHold] stops the hold cleanly and reports the exact hold duration
     * without treating user-requested stops as failures.
     */
    fun startContinuousHold(
        x: Float,
        y: Float,
        maxDurationMs: Long = CONTINUOUS_MAX_MS,
        onFinished: (elapsedSec: Double, cancelled: Boolean) -> Unit
    ): Boolean {
        if (continuousActive) return false
        continuousActive = true
        continuousStopRequested = false
        continuousStartNanos = SystemClock.elapsedRealtimeNanos()
        continuousStopNanos = 0L

        val clampedMs = maxDurationMs.coerceIn(500L, PressMath.MAX_GESTURE_MS)
        val stroke = GestureDescription.StrokeDescription(buildPointPath(x, y), 0L, clampedMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val ok = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    handler.removeCallbacksAndMessages(null)
                    val endNanos = if (continuousStopRequested && continuousStopNanos > 0L) {
                        continuousStopNanos
                    } else {
                        SystemClock.elapsedRealtimeNanos()
                    }
                    continuousActive = false
                    val elapsedSec = (endNanos - continuousStartNanos).coerceAtLeast(0L) / 1_000_000_000.0
                    onFinished(elapsedSec, false)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    handler.removeCallbacksAndMessages(null)
                    val wasStop = continuousStopRequested
                    val endNanos = if (wasStop && continuousStopNanos > 0L) {
                        continuousStopNanos
                    } else {
                        SystemClock.elapsedRealtimeNanos()
                    }
                    continuousActive = false
                    val elapsedSec = (endNanos - continuousStartNanos).coerceAtLeast(0L) / 1_000_000_000.0
                    // A physical tap on STOP cancels the active gesture immediately; treat as clean stop.
                    onFinished(elapsedSec, !wasStop)
                }
            },
            handler
        )
        if (!ok) {
            continuousActive = false
            continuousStopRequested = false
        }
        return ok
    }

    /**
     * Stops the active continuous hold. If the user's touch didn't already cancel the injected
     * gesture within [CANCEL_FALLBACK_DELAY_MS], dispatches a tiny no-op gesture at [safeCancelX],
     * [safeCancelY] (inside the HUD header) so the game button is released without re-tapping it.
     */
    fun stopContinuousHold(safeCancelX: Float? = null, safeCancelY: Float? = null) {
        if (!continuousActive || continuousStopRequested) return
        continuousStopRequested = true
        continuousStopNanos = SystemClock.elapsedRealtimeNanos()

        if (safeCancelX != null && safeCancelY != null) {
            handler.postDelayed({
                if (!continuousActive) return@postDelayed
                val cancelStroke = GestureDescription.StrokeDescription(
                    buildPointPath(safeCancelX, safeCancelY),
                    0L,
                    CANCEL_TAP_MS
                )
                val cancelGesture = GestureDescription.Builder().addStroke(cancelStroke).build()
                dispatchGesture(cancelGesture, null, handler)
            }, CANCEL_FALLBACK_DELAY_MS)
        }
    }

    private fun buildPointPath(x: Float, y: Float): Path = Path().apply {
        moveTo(x, y)
        lineTo(x + 0.1f, y)
    }
}
