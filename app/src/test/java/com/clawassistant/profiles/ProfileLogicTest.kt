package com.clawassistant.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure unit tests for V2 profile anchors, defaults, and validation rules. */
class ProfileLogicTest {

    @Test
    fun screenBoundsRejectStaleOrInvalidControlPins() {
        assertTrue(AnchorPoint(1079f, 2399f).isInside(1080, 2400))
        assertFalse(AnchorPoint(1080f, 100f).isInside(1080, 2400))
        assertFalse(AnchorPoint(1079f, 2399f).isInside(2400, 1080))
        assertFalse(AnchorPoint(-1f, 100f).isInside(1080, 2400))
        assertFalse(AnchorPoint(Float.NaN, 100f).isInside(1080, 2400))
    }

    @Test
    fun oneButtonAndSevenAnchorModesWorkAndClearCleanly() {
        var oneBtn = MachineProfile(name = "1Btn")
        assertTrue(oneBtn.singleButtonMode)
        assertEquals(listOf(ButtonAnchor.PLAY), oneBtn.visibleAnchors())
        assertEquals(0, oneBtn.placedAnchorCount())
        assertFalse(oneBtn.requiredAnchorsPlaced())

        oneBtn = oneBtn.withAnchor(ButtonAnchor.PLAY, AnchorPoint(500f, 1600f))
        assertTrue(oneBtn.requiredAnchorsPlaced())
        assertEquals(1, oneBtn.placedAnchorCount())
        oneBtn = oneBtn.withAnchor(ButtonAnchor.CAMERA_SWITCH, AnchorPoint(900f, 1400f))
        assertEquals(1, oneBtn.placedAnchorCount())
        assertTrue(oneBtn.allAnchorsPlaced())

        var sevenBtn = MachineProfile(name = "Test", singleButtonMode = false)
        assertEquals(0, sevenBtn.placedAnchorCount())
        assertFalse(sevenBtn.allAnchorsPlaced())

        ButtonAnchor.values().forEachIndexed { index, anchor ->
            sevenBtn = sevenBtn.withAnchor(anchor, AnchorPoint(100f + index, 200f + index))
        }
        assertEquals(7, sevenBtn.placedAnchorCount())
        assertTrue(sevenBtn.allAnchorsPlaced())
        assertEquals(AnchorPoint(100f, 200f), sevenBtn.anchorPoint(ButtonAnchor.PLAY))
        assertEquals(AnchorPoint(106f, 206f), sevenBtn.anchorPoint(ButtonAnchor.CAMERA_SWITCH))

        val cleared = sevenBtn.clearAllAnchors()
        assertEquals(0, cleared.placedAnchorCount())
        assertNull(cleared.anchorPoint(ButtonAnchor.PLAY))
    }

    @Test
    fun defaultProfileContainsSectionFStartingValues() {
        val p = MachineProfile()
        assertEquals("0.6, 1.2, 1.8", p.calPressLengthsSec)
        assertEquals(1.0, p.warmUpPressSec, 1e-6)
        assertEquals(0.6, p.wobbleTestPressSec, 1e-6)
        assertEquals(3, p.wobbleTestCount)
        assertEquals(2.5, p.waitBeforeTapSec, 1e-6)
        assertEquals(1.0, p.cameraSwitchWaitSec, 1e-6)
        assertEquals(1.0, p.settleBeforeDropSec, 1e-6)
        assertEquals(0.2, p.axisGapSec, 1e-6)
        assertEquals(85.0, p.travelBudgetPercent, 1e-6)
        assertEquals(9, p.colorPatchSizePx)
        assertEquals(3, p.colorReadyFrames)
        assertEquals(20, p.colorSampleFps)
        assertEquals(0.15, p.camerasTooAlikeLimit, 1e-6)
        assertEquals(0.15, p.tauAgreementLimitSec, 1e-6)
        assertEquals(3.0, p.outlierMedianMultiplier, 1e-6)
        assertEquals(8, p.scoreWindowSize)
        assertEquals(0.7, p.outsideRangeMinMultiplier, 1e-6)
        assertEquals(1.3, p.outsideRangeMaxMultiplier, 1e-6)
        assertEquals(0.0, p.dotLagSec, 1e-6)
        assertEquals(40, p.pressAccuracyTargetMs)
        assertEquals(1.0, p.pressTestHoldSec, 1e-6)
        assertEquals(30.0, p.roundTimerSec, 1e-6)
        assertNull(ProfileRules.validateNumbers(p))
    }

    @Test
    fun partialOrNegativeAnchorCoordinatesAreRejected() {
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(playX = 50f)))
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(leftX = -1f, leftY = 20f)))
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(dropX = Float.NaN, dropY = 10f)))
        assertNull(ProfileRules.validateNumbers(MachineProfile(playX = 50f, playY = 120f)))
    }

    @Test
    fun calibrationPressLengthsRequireAtLeastThreeDistinctPositiveValues() {
        assertNull(ProfileRules.parseCalibrationPressLengths("0.6, 1.2"))
        assertNull(ProfileRules.parseCalibrationPressLengths("0.6, 0.6, 1.2"))
        assertNull(ProfileRules.parseCalibrationPressLengths("0, 1.0, 2.0"))
        assertNotNull(ProfileRules.parseCalibrationPressLengths("0.5, 1.0, 1.5"))
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(calPressLengthsSec = "0.6, 1.2")))
    }

    @Test
    fun dotLagAndSectionFBoundsAreValidated() {
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(dotLagSec = -0.1)))
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(dotLagSec = 2.5)))
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(camerasTooAlikeLimit = 1.0)))
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(travelBudgetPercent = 0.0)))
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(scoreWindowSize = 0)))
        assertNotNull(ProfileRules.validateNumbers(MachineProfile(pressTestHoldSec = 0.0)))
    }

    @Test
    fun nameAndDeleteAndCopyRulesWork() {
        assertNotNull(ProfileRules.validateName("", emptyList()))
        assertNotNull(ProfileRules.validateName("Default", listOf("default")))
        assertNull(ProfileRules.validateName("Arcade 1", listOf("Default")))
        assertFalse(ProfileRules.canDelete(1))
        assertTrue(ProfileRules.canDelete(2))
        assertEquals(
            "Default copy 2",
            ProfileRules.uniqueCopyName("Default", listOf("Default", "Default copy"))
        )
    }

    @Test
    fun numberFormattingWorks() {
        assertEquals("--", ProfileRules.formatNumber(null))
        assertEquals("0.6", ProfileRules.formatNumber(0.6))
        assertEquals("", ProfileRules.editableNumber(null))
        assertEquals("2.5", ProfileRules.editableNumber(2.5))
    }
}
