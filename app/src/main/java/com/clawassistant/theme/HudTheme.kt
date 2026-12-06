package com.clawassistant.theme

import android.graphics.Color

/**
 * Single palette & sizing spec for the remastered Claw Assistant V2 terminal UI.
 * Comfortable console phosphor green on deep CRT black, clear cyan highlights,
 * and generous touch-target / typography sizing across app menus and floating HUD.
 */
object HudTheme {
    // Console green phosphor palette
    val GREEN: Int = Color.parseColor("#35EB45")
    val GREEN_BRIGHT: Int = Color.parseColor("#7BFF86")
    val GREEN_SOFT: Int = Color.parseColor("#A5E8AC")
    val GREEN_DIM: Int = Color.parseColor("#2A7234")
    val CYAN: Int = Color.parseColor("#2EE6C5")

    // Subtle muted banana-bronze chrome accents
    val BANANA_ACCENT: Int = Color.parseColor("#B5A032")
    val BANANA_SURFACE: Int = Color.parseColor("#141508")

    // Deep CRT surfaces
    val BLACK: Int = Color.parseColor("#040805")
    val SURFACE: Int = Color.parseColor("#09120B")
    val SURFACE_ELEVATED: Int = Color.parseColor("#102115")
    val SURFACE_PRESSED: Int = Color.parseColor("#1B4226")
    val BORDER_SUBTLE: Int = Color.parseColor("#1E5028")

    // Status indicators
    val RED: Int = Color.parseColor("#FF5C5C")
    val AMBER: Int = Color.parseColor("#F0B429")

    // Fluorescent phosphor halo toggle (synced from SettingsStore)
    @Volatile
    var fluorescentGlowEnabled: Boolean = true

    // Floating HUD width presets in dp (height wraps content cleanly so zero space is wasted)
    val SIZE_WIDTH_DP = intArrayOf(280, 322, 368)
    val SIZE_HEIGHT_DP = intArrayOf(120, 132, 148)
    val TEXT_SCALE = floatArrayOf(0.92f, 1.0f, 1.14f)

    const val MIN_WIDTH_DP = 256
    const val MIN_HEIGHT_DP = 100
    const val BUBBLE_DP = 56

    // App screen typography scale (sp)
    const val SP_TITLE = 17f
    const val SP_CARD_TITLE = 15f
    const val SP_BODY = 13.5f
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
