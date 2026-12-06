package com.clawassistant

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.clawassistant.audio.SoundFx
import com.clawassistant.debug.DebugLogStore
import com.clawassistant.theme.HudTheme
import com.clawassistant.ui.UiHelpers

/** MS-DOS console log viewer for press timings, taps, and lifecycle diagnostics. */
class DebugLogsActivity : AppCompatActivity() {
    private lateinit var countLabel: TextView
    private lateinit var entriesText: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val refreshTask = object : Runnable {
        override fun run() {
            renderEntries()
            handler.postDelayed(this, 1_500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLogStore.info(this, "Debug log screen opened")
        buildUi()
        renderEntries()
    }

    override fun onResume() {
        super.onResume()
        SoundFx.onSetupActivityResumed(this)
        handler.post(refreshTask)
    }

    override fun onPause() {
        SoundFx.onSetupActivityPaused()
        handler.removeCallbacks(refreshTask)
        super.onPause()
    }

    private fun buildUi() {
        val pad = UiHelpers.dp(this, 14)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(HudTheme.BLACK)
        }
        column.addView(UiHelpers.terminalWindowBar(this, "C:\\BANANA\\EVENT.LOG") { finish() })

        countLabel = UiHelpers.label(this, "", HudTheme.SP_CAPTION, bold = true)
        column.addView(countLabel, UiHelpers.fullWidth(this, 10))

        entriesText = TextView(this).apply {
            setTextColor(HudTheme.GREEN)
            setTextSize(11f)
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            val p = UiHelpers.dp(this@DebugLogsActivity, 12)
            setPadding(p, p, p, p)
            background = UiHelpers.cardBackground(this@DebugLogsActivity)
        }
        val logScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(entriesText, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        column.addView(logScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply {
            topMargin = UiHelpers.dp(this@DebugLogsActivity, 8)
            bottomMargin = UiHelpers.dp(this@DebugLogsActivity, 10)
        })

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(
            UiHelpers.smallButton(this, "COPY LOG", 11f, SoundFx.Effect.CONFIRM) { copyEntries() },
            actionParams(end = true)
        )
        actions.addView(
            UiHelpers.smallButton(this, "CLEAR LOG", 11f, SoundFx.Effect.BACK) { confirmClear() },
            actionParams(start = true, end = true)
        )
        actions.addView(
            UiHelpers.smallButton(this, "< BACK", 11f, SoundFx.Effect.BACK) { finish() },
            actionParams(start = true)
        )
        column.addView(actions)
        setContentView(column)
    }

    private fun actionParams(start: Boolean = false, end: Boolean = false) =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (start) marginStart = UiHelpers.dp(this@DebugLogsActivity, 4)
            if (end) marginEnd = UiHelpers.dp(this@DebugLogsActivity, 4)
        }

    private fun renderEntries() {
        val entries = DebugLogStore.read(this)
        countLabel.text = "LATEST ${entries.size} EVENTS · AUTO-REFRESH (1.5s)"
        entriesText.text = entries.joinToString("\n").ifEmpty { "No events recorded yet." }
    }

    private fun copyEntries() {
        val content = DebugLogStore.read(this).joinToString("\n")
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Banana Boy debug log", content))
        Toast.makeText(this, "Debug log copied.", Toast.LENGTH_SHORT).show()
    }

    private fun confirmClear() {
        UiHelpers.confirmDialog(
            this,
            title = "CLEAR EVENT LOG",
            message = "Delete all locally stored diagnostic events?",
            positiveLabel = "CLEAR"
        ) {
            DebugLogStore.clear(this)
            DebugLogStore.info(this, "Diagnostic history cleared")
            renderEntries()
        }
    }
}
