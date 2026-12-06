package com.clawassistant.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.clawassistant.hud.HudState
import com.clawassistant.theme.HudTheme

/**
 * Compact click-through readout docked in the top-right corner directly under the Top HUD bar.
 * Displays live press latency, calibration/score status, and computed X/Z hold times.
 */
class TopRightInfoPillView(context: Context) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private val latencyView = TextView(context)
    private val modelView = TextView(context)
    private val targetView = TextView(context)
    private var lastOpacity = HudTheme.OPACITY_DEFAULT

    init {
        orientation = VERTICAL
        gravity = Gravity.END
        setPadding(dp(10), dp(6), dp(10), dp(6))
        applyStyle(HudTheme.OPACITY_DEFAULT, 1)

        styleLine(latencyView, "LAT: --", HudTheme.GREEN_SOFT, bold = true)
        styleLine(modelView, "UNCALIBRATED", HudTheme.CYAN, bold = true)
        styleLine(targetView, "", HudTheme.GREEN_BRIGHT, bold = true)
        targetView.visibility = GONE

        addView(latencyView)
        addView(modelView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
        addView(targetView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
    }

    fun showState(state: HudState) {
        latencyView.text = state.infoLatencyText
        latencyView.setTextColor(
            when (state.infoLatencyGood) {
                true -> HudTheme.GREEN_BRIGHT
                false -> HudTheme.AMBER
                null -> HudTheme.GREEN_SOFT
            }
        )
        modelView.text = state.infoModelText
        modelView.setTextColor(if (state.modelFitted) HudTheme.CYAN else HudTheme.AMBER)

        if (state.infoTargetText != null) {
            targetView.visibility = VISIBLE
            targetView.text = state.infoTargetText
        } else {
            targetView.visibility = GONE
        }
    }

    fun applyStyle(opacityPercent: Int, sizeOption: Int) {
        lastOpacity = opacityPercent
        val scale = HudTheme.TEXT_SCALE[sizeOption.coerceIn(0, 2)]
        latencyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        modelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        targetView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        val a = ((opacityPercent / 100f) * 235).toInt().coerceIn(90, 245)
        val border = if (HudTheme.fluorescentGlowEnabled) HudTheme.GREEN_DIM else HudTheme.BORDER_SUBTLE
        background = GradientDrawable().apply {
            setColor(Color.argb(a, 5, 11, 7))
            setStroke(dp(1).coerceAtLeast(1), border)
            cornerRadius = dp(6).toFloat()
        }
    }

    fun refreshGlow() = applyStyle(lastOpacity, 1)

    private fun styleLine(tv: TextView, text: String, color: Int, bold: Boolean) {
        tv.text = text
        tv.setTextColor(color)
        tv.typeface = if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
        tv.maxLines = 1
    }

    private fun dp(v: Int): Int = (v * density).toInt()
}
