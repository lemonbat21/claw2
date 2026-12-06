package com.clawassistant.hud

import com.clawassistant.calibration.RoundPlayState
import com.clawassistant.calibration.TapTargetMode
import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.CameraView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class HudPanelMode {
    COMPACT,
    CALIBRATE,
    AIM_PLAY,
    PRESETS,
    TOOLS
}

data class PresetChip(
    val id: Long,
    val name: String,
    val isActive: Boolean
)

/** Live state shown by the unified Top HUD + Top-Right Info Pill. */
data class HudState(
    val profileName: String = "Default",
    val singleButtonMode: Boolean = true,
    val placedAnchors: Int = 0,
    val totalAnchors: Int = 2,
    val visibleAnchors: List<ButtonAnchor> = listOf(ButtonAnchor.PLAY, ButtonAnchor.CAMERA_SWITCH),
    val panelMode: HudPanelMode = HudPanelMode.COMPACT,
    val editAnchorsMode: Boolean = false,
    val anchorsVisible: Boolean = true,
    val accessibilityReady: Boolean = false,
    val isPressing: Boolean = false,
    val testHoldSec: Double = 1.0,
    val lastPressSummary: String? = null,
    val lastPressWithinTarget: Boolean? = null,

    // Top-right corner live info pill (below the Top HUD bar)
    val infoLatencyText: String = "LAT: --",
    val infoLatencyGood: Boolean? = null,
    val infoModelText: String = "UNCALIBRATED",
    val infoTargetText: String? = null,

    // Calibration wizard (1=Pins, 2=1-Capture+Optional Rounds, 3=Optional Walls)
    val calStepIndex: Int = 1,
    val calStepTitle: String = "1. PLACE BUTTONS",
    val calTaskLabel: String? = null,
    val calCoverageText: String? = null,
    val calScoreText: String? = null,
    val calRoundTimerText: String? = null,
    val calPrimaryLabel: String? = null,
    val calSecondaryLabel: String? = null,
    val calExtraLabel: String? = null,
    val calStopOnDown: Boolean = false,
    val calShowCancel: Boolean = false,
    val overlayPassThrough: Boolean = false,
    val calOutlierPrompt: String? = null,

    // Active tap-catcher controls integrated directly into the Top HUD
    val tapPrompt: String? = null,
    val tapRequireConfirm: Boolean = false,
    val tapHasDraft: Boolean = false,
    val tapAllowEdgeRuler: Boolean = false,
    val tapAllowSkip: Boolean = false,
    val tapMode: TapTargetMode = TapTargetMode.FEATURE,
    val hasClawWidth: Boolean = false,

    // Aim & Play
    val activeCameraView: CameraView = CameraView.A,
    val prizeCamAReady: Boolean = false,
    val prizeCamBReady: Boolean = false,
    val modelFitted: Boolean = false,
    val targetTxSec: Double? = null,
    val targetTySec: Double? = null,
    val targetBlockingError: String? = null,
    val targetWarning: String? = null,
    val roundPlayState: RoundPlayState = RoundPlayState.IDLE,
    val playPrimaryLabel: String? = null,
    val playSecondaryLabel: String? = null,
    val canUndoCorrection: Boolean = false,
    val coverageGridText: String = "Grid 0/9",
    val dotLagSec: Double = 0.0,

    // Presets quick bar
    val presets: List<PresetChip> = emptyList(),

    val statusText: String = "PLACE ACTION BUTTON"
)

object HudStateHolder {
    private val _state = MutableStateFlow(HudState())
    val state: StateFlow<HudState> = _state

    fun update(change: (HudState) -> HudState) {
        _state.update(change)
    }
}
