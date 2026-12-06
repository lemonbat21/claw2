package com.clawassistant.press

import com.clawassistant.profiles.ButtonAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for pure Part 2 press timing and validation math. */
class PressMathTest {

    @Test
    fun secondsToMillisRoundsCleanly() {
        assertEquals(1000L, PressMath.secondsToMillis(1.0))
        assertEquals(600L, PressMath.secondsToMillis(0.6))
        assertEquals(1250L, PressMath.secondsToMillis(1.25))
    }

    @Test
    fun durationBoundsMatchAccessibilityGestureLimits() {
        assertNotNull(PressMath.validateDurationMs(0L))
        assertNotNull(PressMath.validateDurationMs(-100L))
        assertNotNull(PressMath.validateDurationMs(60_001L))
        assertNull(PressMath.validateDurationMs(1L))
        assertNull(PressMath.validateDurationMs(1_000L))
        assertNull(PressMath.validateDurationMs(60_000L))
    }

    @Test
    fun measurePressPassesWithinToleranceAndFailsOutside() {
        val pass = PressMath.measurePress(
            id = 1L,
            anchor = ButtonAnchor.RIGHT,
            screenX = 500f,
            screenY = 1200f,
            requestedMs = 1000L,
            tReqNanos = 10_000_000_000L,
            tDoneNanos = 11_018_000_000L,
            tReqWallMs = 100L,
            tDoneWallMs = 1118L,
            targetToleranceMs = 40,
            cancelled = false
        )
        assertEquals(1018.0, pass.measuredMs, 1e-6)
        assertEquals(18.0, pass.errorMs, 1e-6)
        assertTrue(pass.withinTarget)

        val fail = PressMath.measurePress(
            id = 2L,
            anchor = ButtonAnchor.RIGHT,
            screenX = 500f,
            screenY = 1200f,
            requestedMs = 1000L,
            tReqNanos = 20_000_000_000L,
            tDoneNanos = 21_065_000_000L,
            tReqWallMs = 200L,
            tDoneWallMs = 1265L,
            targetToleranceMs = 40,
            cancelled = false
        )
        assertEquals(65.0, fail.errorMs, 1e-6)
        assertFalse(fail.withinTarget)
    }

    @Test
    fun cancelledPressNeverCountsAsWithinTarget() {
        val cancelled = PressMath.measurePress(
            id = 3L,
            anchor = ButtonAnchor.PLAY,
            screenX = 100f,
            screenY = 100f,
            requestedMs = 1000L,
            tReqNanos = 1_000_000_000L,
            tDoneNanos = 2_000_000_000L,
            tReqWallMs = 0L,
            tDoneWallMs = 1000L,
            targetToleranceMs = 40,
            cancelled = true
        )
        assertFalse(cancelled.withinTarget)
        assertTrue(cancelled.shortSummary().contains("CANCELLED"))
    }
}
