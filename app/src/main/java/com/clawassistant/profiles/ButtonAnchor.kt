package com.clawassistant.profiles

/**
 * The seven on-screen game button anchors required by Claw Assistant V2.
 * Coordinates are stored in raw physical screen pixels so overlay rendering and
 * future gesture dispatch stay aligned regardless of status bar or cutout insets.
 */
enum class ButtonAnchor(val displayName: String, val shortLabel: String) {
    PLAY("Action (Play/X/Z)", "PLAY/X/Z"),
    LEFT("Left", "LEFT"),
    RIGHT("Right", "RIGHT"),
    FORWARD("Forward", "FWD"),
    BACK("Back", "BACK"),
    DROP("Drop", "DROP"),
    CAMERA_SWITCH("Camera Flip", "CAM")
}

data class AnchorPoint(val x: Float, val y: Float) {
    fun isInside(width: Int, height: Int): Boolean =
        x >= 0f && y >= 0f && x < width && y < height
}
