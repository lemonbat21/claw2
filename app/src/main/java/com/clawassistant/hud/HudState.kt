package com.clawassistant.hud

import com.clawassistant.calibration.RoundPlayState
import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.CameraView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class AimStatus { READY, ESTIMATE, BLOCKED, OUT_OF_REACH }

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
    val totalAnchors: Int = 1,
    val visibleAnchors: List<ButtonAnchor> = listOf(ButtonAnchor.PLAY),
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

    val calTaskLabel: String? = null,
    val calibrationProgress: String? = null,
    val calibrationWarning: String? = null,
    val calibrationStop: Boolean = false,
    val motionLabel: String? = null,
    val calScoreText: String? = null,
    val calRoundTimerText: String? = null,
    val calPrimaryLabel: String? = null,
    val calSecondaryLabel: String? = null,
    val calShowCancel: Boolean = false,
    val overlayPassThrough: Boolean = false,
    val calOutlierPrompt: String? = null,

    // Aim & Play
    val activeCameraView: CameraView = CameraView.A,
    val modelFitted: Boolean = false,
    val targetTxSec: Double? = null,
    val targetTySec: Double? = null,
    val targetBlockingError: String? = null,
    val targetWarning: String? = null,
    val targetNextStep: String? = null,
    val aimStatus: AimStatus? = null,
    val aimRecoveryLabel: String? = null,
    val shotHistory: String? = null,
    val learningNote: String? = null,
    val roundPlayState: RoundPlayState = RoundPlayState.IDLE,
    val playPrompt: String? = null,
    val playPrimaryLabel: String? = null,
    val playSecondaryLabel: String? = null,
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
