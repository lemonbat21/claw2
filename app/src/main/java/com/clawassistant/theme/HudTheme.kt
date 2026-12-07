package com.clawassistant.theme

import android.graphics.Color

/** Dark surfaces, blue actions, and high-contrast status colours shared by the app and HUD. */
object HudTheme {
    // Console green phosphor palette
    val GREEN: Int = Color.parseColor("#E8EFFC")
    val GREEN_BRIGHT: Int = Color.parseColor("#F6F8FF")
    val GREEN_SOFT: Int = Color.parseColor("#B0BED2")
    val GREEN_DIM: Int = Color.parseColor("#687A94")
    val CYAN: Int = Color.parseColor("#93B6FF")

    // Subtle muted banana-bronze chrome accents
    val BANANA_ACCENT: Int = Color.parseColor("#B1C8EF")
    val BANANA_SURFACE: Int = Color.parseColor("#142137")

    // Deep CRT surfaces
    val BLACK: Int = Color.parseColor("#0B111C")
    val SURFACE: Int = Color.parseColor("#131C2B")
    val SURFACE_ELEVATED: Int = Color.parseColor("#1D2A40")
    val SURFACE_PRESSED: Int = Color.parseColor("#274367")
    val BORDER_SUBTLE: Int = Color.parseColor("#354664")

    // Status indicators
    val RED: Int = Color.parseColor("#FF929C")
    val AMBER: Int = Color.parseColor("#FFD085")

    // Fluorescent phosphor halo toggle (synced from SettingsStore)
    @Volatile
    var fluorescentGlowEnabled: Boolean = false

    // Floating HUD width presets in dp (height wraps content cleanly so zero space is wasted)
    val SIZE_WIDTH_DP = intArrayOf(280, 322, 368)
    val SIZE_HEIGHT_DP = intArrayOf(120, 132, 148)
    val TEXT_SCALE = floatArrayOf(0.92f, 1.0f, 1.14f)

    const val MIN_WIDTH_DP = 256
    const val MIN_HEIGHT_DP = 100
    const val BUBBLE_DP = 56

    // App screen typography scale (sp)
    const val SP_TITLE = 22f
    const val SP_CARD_TITLE = 17f
    const val SP_BODY = 14f
    const val SP_CAPTION = 12f
    const val SP_MICRO = 11f

    // Floating HUD typography scale (sp at medium size)
    const val SP_LABEL = 12.5f
    const val SP_STATUS = 11f
    const val SP_BUTTON = 11.5f
    const val SP_BUBBLE = 18f

    // Comfortable touch target heights (dp)
    const val BTN_PRIMARY_MIN_H_DP = 52
    const val BTN_SMALL_MIN_H_DP = 44
    const val HUD_BTN_MIN_H_DP = 42

    // Opacity limits (percent)
    const val OPACITY_MIN = 35
    const val OPACITY_MAX = 100
    const val OPACITY_DEFAULT = 90
}
