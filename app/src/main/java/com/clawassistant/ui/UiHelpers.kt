package com.clawassistant.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.clawassistant.R
import com.clawassistant.audio.SoundFx
import com.clawassistant.theme.HudTheme

/**
 * Shared MS-DOS / Windows-Terminal Banana Console styling system.
 * Provides consistent touch targets, mechanical key-press animations, custom DOS toggles,
 * segmented selectors, terminal window headers, and dark-framed dialogs.
 */
object UiHelpers {

    private val typeHandler = Handler(Looper.getMainLooper())
    private val activeTypeRunnables = java.util.WeakHashMap<TextView, Runnable>()
    private val releaseInterpolator = OvershootInterpolator(1.6f)

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /** Standard monospace console green label. */
    fun label(
        context: Context,
        text: String,
        sizeSp: Float,
        bold: Boolean = false,
        color: Int = HudTheme.GREEN
    ): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        typeface = if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
        if (bold) letterSpacing = 0.03f
        if (bold && HudTheme.fluorescentGlowEnabled) {
            setShadowLayer(
                dp(context, 4).toFloat(), 0f, 0f,
                Color.argb(110, Color.red(color), Color.green(color), Color.blue(color))
            )
        }
    }

    /** Crisp 1px terminal horizontal rule divider. */
    fun terminalDivider(context: Context): View = View(context).apply {
        setBackgroundColor(HudTheme.BORDER_SUBTLE)
    }

    /** Attaches responsive mechanical key-press depression & spring release animation. */
    fun attachPressAnimation(view: View) {
        val pressDropPx = dp(view.context, 2).toFloat()
        view.setOnTouchListener { v, event ->
            if (!v.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(0.965f)
                        .scaleY(0.965f)
                        .translationY(pressDropPx)
                        .setDuration(55L)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationY(0f)
                        .setDuration(120L)
                        .setInterpolator(releaseInterpolator)
                        .start()
                }
            }
            false // Keep normal click / ripple / StateListDrawable working cleanly
        }
    }

    /** Primary full-size tactile MS-DOS console button (min 48dp touch height). */
    fun actionButton(
        context: Context,
        text: String,
        sound: SoundFx.Effect = SoundFx.Effect.CLICK,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        this.text = text
        setTextColor(HudTheme.GREEN)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        letterSpacing = 0.04f
        gravity = Gravity.CENTER
        minHeight = dp(context, HudTheme.BTN_PRIMARY_MIN_H_DP)
        val padH = dp(context, 14)
        val padV = dp(context, 12)
        setPadding(padH, padV, padH, padV)
        background = tactileButtonBackground(context, primary = true)
        if (HudTheme.fluorescentGlowEnabled) {
            setShadowLayer(dp(context, 3).toFloat(), 0f, 0f, Color.argb(105, 53, 235, 69))
        }
        isClickable = true
        isFocusable = true
        attachPressAnimation(this)
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            SoundFx.play(sound)
            onClick()
        }
    }

    /** Secondary compact tactile button (min 44dp touch height). */
    fun smallButton(
        context: Context,
        text: String,
        sizeSp: Float = 12f,
        sound: SoundFx.Effect = SoundFx.Effect.CLICK,
        onClick: () -> Unit
    ): TextView = actionButton(context, text, sound, onClick).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        minHeight = dp(context, HudTheme.BTN_SMALL_MIN_H_DP)
        val pH = dp(context, 12)
        val pV = dp(context, 10)
        setPadding(pH, pV, pH, pV)
        background = tactileButtonBackground(context, primary = false)
    }

    /** Styles a button as selected/active (used for tabs and segmented selectors). */
    fun setPillSelected(button: TextView, selected: Boolean) {
        val ctx = button.context
        button.setTextColor(if (selected) HudTheme.GREEN_BRIGHT else HudTheme.GREEN_DIM)
        button.background = GradientDrawable().apply {
            setColor(if (selected) HudTheme.SURFACE_PRESSED else HudTheme.BLACK)
            setStroke(
                dp(ctx, if (selected) 2 else 1).coerceAtLeast(1),
                if (selected) HudTheme.GREEN else HudTheme.BORDER_SUBTLE
            )
            cornerRadius = dp(ctx, 2).toFloat()
        }
    }

    /** Builds pressed / enabled / disabled MS-DOS bevel drawables with optional phosphor halo. */
    fun tactileButtonBackground(context: Context, primary: Boolean): Drawable {
        val radius = dp(context, 2).toFloat()
        val strokePx = dp(context, 1).coerceAtLeast(1)

        fun makeState(fill: Int, border: Int, glowColor: Int?): Drawable {
            val core = GradientDrawable().apply {
                setColor(fill)
                setStroke(strokePx, border)
                cornerRadius = radius
            }
            if (glowColor == null || !HudTheme.fluorescentGlowEnabled) return core
            val halo = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(context, 2).coerceAtLeast(2), glowColor)
                cornerRadius = radius + dp(context, 1)
            }
            return LayerDrawable(arrayOf(halo, core)).apply {
                val inset = dp(context, 1).coerceAtLeast(1)
                setLayerInset(1, inset, inset, inset, inset)
            }
        }

        val glowNormal = Color.argb(70, 53, 235, 69)
        val glowPressed = Color.argb(145, 46, 230, 197)

        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed, android.R.attr.state_enabled),
                makeState(HudTheme.SURFACE_PRESSED, HudTheme.CYAN, glowPressed)
            )
            addState(
                intArrayOf(-android.R.attr.state_enabled),
                makeState(HudTheme.BLACK, HudTheme.BORDER_SUBTLE, null)
            )
            addState(
                intArrayOf(),
                makeState(
                    if (primary) HudTheme.SURFACE_ELEVATED else HudTheme.SURFACE,
                    if (primary) HudTheme.GREEN else HudTheme.GREEN_DIM,
                    if (primary) glowNormal else null
                )
            )
        }
    }

    fun setButtonEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.36f
        if (!enabled) {
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationY = 0f
        }
    }

    /** Windows Terminal / MS-DOS Banana window header bar. */
    fun terminalWindowBar(
        context: Context,
        titlePath: String,
        onBack: (() -> Unit)? = null
    ): LinearLayout {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = dp(context, 10)
            val padV = dp(context, 8)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(HudTheme.BANANA_SURFACE)
                setStroke(dp(context, 1).coerceAtLeast(1), HudTheme.BANANA_ACCENT)
                cornerRadius = dp(context, 2).toFloat()
            }
        }

        val bananaIcon = ImageView(context).apply {
            setImageResource(R.drawable.banana_bubble)
            contentDescription = "Banana icon"
            scaleType = ImageView.ScaleType.FIT_CENTER
            val p = dp(context, 2)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                setColor(HudTheme.BLACK)
                setStroke(dp(context, 1).coerceAtLeast(1), HudTheme.BANANA_ACCENT)
                cornerRadius = dp(context, 2).toFloat()
            }
        }
        bar.addView(bananaIcon, LinearLayout.LayoutParams(dp(context, 24), dp(context, 24)).apply {
            marginEnd = dp(context, 8)
        })

        val titleTv = label(context, titlePath, HudTheme.SP_CARD_TITLE, bold = true, color = HudTheme.GREEN)
        bar.addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        if (onBack != null) {
            val backBtn = smallButton(context, "< BACK", 12f, SoundFx.Effect.BACK, onBack).apply {
                minHeight = dp(context, 40)
                val h = dp(context, 12)
                val v = dp(context, 8)
                setPadding(h, v, h, v)
            }
            bar.addView(backBtn)
        } else {
            val chrome = label(context, "V2", 12f, bold = true, color = HudTheme.BANANA_ACCENT)
            bar.addView(chrome)
        }
        return bar
    }

    /** Framed MS-DOS card section with boxed title and crisp divider. */
    fun sectionCard(
        context: Context,
        title: String,
        subtitle: String? = null,
        buildBody: (LinearLayout) -> Unit
    ): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground(context)
            val pad = dp(context, 14)
            setPadding(pad, pad, pad, pad)
        }
        card.addView(label(context, "═> $title", HudTheme.SP_CARD_TITLE, bold = true, color = HudTheme.GREEN))
        if (subtitle != null) {
            card.addView(
                label(context, subtitle, HudTheme.SP_CAPTION, color = HudTheme.GREEN_SOFT).apply {
                    setPadding(0, dp(context, 3), 0, 0)
                }
            )
        }
        card.addView(
            terminalDivider(context),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(context, 1).coerceAtLeast(1)
            ).apply {
                topMargin = dp(context, 8)
                bottomMargin = dp(context, 10)
            }
        )
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
        }
        buildBody(body)
        card.addView(body)
        return card
    }

    /** Custom MS-DOS terminal toggle row with clean [ ON ] / [ OFF ] button. */
    class ToggleControl(val view: LinearLayout, val setChecked: (Boolean) -> Unit)

    fun toggleRow(
        context: Context,
        title: String,
        subtitle: String? = null,
        initialChecked: Boolean = false,
        onChanged: (Boolean) -> Unit
    ): ToggleControl {
        var state = initialChecked
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = dp(context, 10)
            val padV = dp(context, 8)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(HudTheme.BLACK)
                setStroke(dp(context, 1).coerceAtLeast(1), HudTheme.BORDER_SUBTLE)
                cornerRadius = dp(context, 2).toFloat()
            }
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        textCol.addView(label(context, title, HudTheme.SP_BODY, color = HudTheme.GREEN))
        if (subtitle != null) {
            textCol.addView(label(context, subtitle, HudTheme.SP_MICRO, color = HudTheme.GREEN_SOFT))
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(context, 10)
        })

        lateinit var pill: TextView
        fun renderState() {
            pill.text = if (state) "[ ON ]" else "[ OFF ]"
            pill.setTextColor(if (state) HudTheme.GREEN_BRIGHT else HudTheme.GREEN_DIM)
            pill.background = GradientDrawable().apply {
                setColor(if (state) HudTheme.SURFACE_PRESSED else HudTheme.SURFACE)
                setStroke(
                    dp(context, 1).coerceAtLeast(1),
                    if (state) HudTheme.GREEN else HudTheme.BORDER_SUBTLE
                )
                cornerRadius = dp(context, 2).toFloat()
            }
        }
        pill = smallButton(context, "", 11f, SoundFx.Effect.TOGGLE) {
            state = !state
            renderState()
            onChanged(state)
        }.apply {
            minWidth = dp(context, 74)
            minHeight = dp(context, 38)
        }
        renderState()
        row.addView(pill)

        return ToggleControl(row) { checked ->
            state = checked
            renderState()
        }
    }

    /** Custom MS-DOS segmented pill selector (e.g. [ SMALL ] [ MEDIUM ] [ LARGE ]). */
    class SegmentedControl(val view: LinearLayout, val setSelectedIndex: (Int) -> Unit)

    fun segmentedSelector(
        context: Context,
        title: String,
        options: List<String>,
        initialIndex: Int = 0,
        onSelected: (Int) -> Unit
    ): SegmentedControl {
        var current = initialIndex.coerceIn(0, (options.size - 1).coerceAtLeast(0))
        val container = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        container.addView(label(context, title, HudTheme.SP_CAPTION, bold = true, color = HudTheme.GREEN_SOFT))

        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val buttons = mutableListOf<TextView>()

        fun updateSelection(index: Int) {
            current = index.coerceIn(0, (buttons.size - 1).coerceAtLeast(0))
            buttons.forEachIndexed { idx, btn -> setPillSelected(btn, idx == current) }
        }

        options.forEachIndexed { idx, text ->
            val btn = smallButton(context, text, 11f, SoundFx.Effect.TOGGLE) {
                updateSelection(idx)
                onSelected(idx)
            }
            buttons += btn
            row.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = dp(context, 6)
            })
        }
        updateSelection(current)
        container.addView(row, fullWidth(context, 6))
        return SegmentedControl(container, ::updateSelection)
    }

    /** Framed console-green input box with focus highlight. */
    fun editField(context: Context, hintText: String, numeric: Boolean, multiline: Boolean = false): EditText =
        EditText(context).apply {
            hint = hintText
            setTextColor(HudTheme.GREEN)
            setHintTextColor(HudTheme.GREEN_DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            minHeight = dp(context, 44)
            val pH = dp(context, 10)
            val pV = dp(context, 8)
            setPadding(pH, pV, pH, pV)

            fun applyBorder(focused: Boolean) {
                background = GradientDrawable().apply {
                    setColor(HudTheme.BLACK)
                    setStroke(
                        dp(context, 1).coerceAtLeast(1),
                        if (focused) HudTheme.GREEN else HudTheme.GREEN_DIM
                    )
                    cornerRadius = dp(context, 2).toFloat()
                }
            }
            applyBorder(false)
            setOnFocusChangeListener { _, hasFocus -> applyBorder(hasFocus) }
            backgroundTintList = ColorStateList.valueOf(HudTheme.GREEN)
            inputType = when {
                numeric -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (multiline) {
                minLines = 3
                gravity = Gravity.TOP or Gravity.START
            }
        }

    /** Terminal card frame with subtle corner border & optional phosphor glow. */
    fun cardBackground(context: Context): Drawable {
        val radius = dp(context, 2).toFloat()
        val stroke = dp(context, 1).coerceAtLeast(1)
        val core = GradientDrawable().apply {
            setColor(HudTheme.SURFACE)
            setStroke(stroke, HudTheme.GREEN_DIM)
            cornerRadius = radius
        }
        if (!HudTheme.fluorescentGlowEnabled) return core
        val halo = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(dp(context, 2).coerceAtLeast(2), Color.argb(44, 53, 235, 69))
            cornerRadius = radius + dp(context, 1)
        }
        return LayerDrawable(arrayOf(halo, core)).apply {
            val inset = dp(context, 1).coerceAtLeast(1)
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    /** Custom MS-DOS green-on-black confirmation popup dialog. */
    fun confirmDialog(
        context: Context,
        title: String,
        message: String,
        positiveLabel: String,
        negativeLabel: String = "CANCEL",
        onConfirm: () -> Unit
    ) {
        var dialog: AlertDialog? = null
        val content = sectionCard(context, title) { body ->
            body.addView(label(context, message, HudTheme.SP_BODY, color = HudTheme.GREEN_SOFT))
            val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val cancelBtn = smallButton(context, negativeLabel, 11f, SoundFx.Effect.BACK) {
                dialog?.dismiss()
            }
            val okBtn = actionButton(context, positiveLabel, SoundFx.Effect.CONFIRM) {
                dialog?.dismiss()
                onConfirm()
            }.apply { minHeight = dp(context, HudTheme.BTN_SMALL_MIN_H_DP) }
            btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(context, 6)
            })
            btnRow.addView(okBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(context, 6)
            })
            body.addView(btnRow, fullWidth(context, 14))
        }
        dialog = AlertDialog.Builder(context).setView(content).create().apply {
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            show()
        }
    }

    /** Custom MS-DOS green-on-black text prompt dialog. */
    fun inputDialog(
        context: Context,
        title: String,
        hint: String,
        positiveLabel: String,
        onConfirm: (String) -> Unit
    ) {
        var dialog: AlertDialog? = null
        val input = editField(context, hint, numeric = false)
        val content = sectionCard(context, title) { body ->
            body.addView(input)
            val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val cancelBtn = smallButton(context, "CANCEL", 11f, SoundFx.Effect.BACK) {
                dialog?.dismiss()
            }
            val okBtn = actionButton(context, positiveLabel, SoundFx.Effect.CONFIRM) {
                dialog?.dismiss()
                onConfirm(input.text.toString())
            }.apply { minHeight = dp(context, HudTheme.BTN_SMALL_MIN_H_DP) }
            btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(context, 6)
            })
            btnRow.addView(okBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(context, 6)
            })
            body.addView(btnRow, fullWidth(context, 14))
        }
        dialog = AlertDialog.Builder(context).setView(content).create().apply {
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            show()
        }
    }

    fun fullWidth(context: Context, topMarginDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(context, topMarginDp) }

    /** Reveals text onto [view] with a fast DOS typewriter effect and optional subtle ticks. */
    fun typewrite(
        view: TextView,
        fullText: String,
        playTicks: Boolean = true,
        intervalMs: Long = 16L,
        charsPerStep: Int = 3
    ) {
        val prevTarget = view.tag as? String
        if (prevTarget == fullText && view.text.toString() == fullText) return
        activeTypeRunnables.remove(view)?.let { typeHandler.removeCallbacks(it) }
        view.tag = fullText
        if (fullText.length <= 2) {
            view.text = fullText
            return
        }
        var cursor = 0
        val runnable = object : Runnable {
            override fun run() {
                if ((view.tag as? String) != fullText) return
                cursor = (cursor + charsPerStep).coerceAtMost(fullText.length)
                view.text = fullText.substring(0, cursor)
                if (playTicks && cursor < fullText.length) {
                    SoundFx.play(SoundFx.Effect.TYPE_TICK)
                }
                if (cursor < fullText.length) {
                    typeHandler.postDelayed(this, intervalMs)
                } else {
                    activeTypeRunnables.remove(view)
                }
            }
        }
        activeTypeRunnables[view] = runnable
        view.text = ""
        typeHandler.post(runnable)
    }
}
