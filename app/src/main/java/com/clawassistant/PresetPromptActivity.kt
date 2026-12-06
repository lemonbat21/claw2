package com.clawassistant

import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.clawassistant.audio.SoundFx
import com.clawassistant.profiles.ProfileResult
import com.clawassistant.profiles.Profiles
import com.clawassistant.theme.HudTheme
import com.clawassistant.ui.UiHelpers
import kotlinx.coroutines.launch

/**
 * Lightweight translucent popup launched from the overlay HUD to save the current
 * calibrated machine setup as a named preset without leaving the game.
 */
class PresetPromptActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = Profiles.get(this)
        val pad = UiHelpers.dp(this, 20)
        val root = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            setPadding(pad, pad, pad, pad)
        }

        val input = UiHelpers.editField(this, "Preset name (e.g. Plush Left)", numeric = false)
        val card = UiHelpers.sectionCard(
            this,
            "SAVE MACHINE PRESET",
            "Saves your current button pins, calibration & settings as a new preset."
        ) { body ->
            body.addView(input, UiHelpers.fullWidth(this, 4))

            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val cancelBtn = UiHelpers.smallButton(this, "CANCEL", 12f, SoundFx.Effect.BACK) {
                finish()
            }
            val saveBtn = UiHelpers.actionButton(this, "SAVE PRESET", SoundFx.Effect.CONFIRM) {
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) {
                    Toast.makeText(this, "Enter a preset name", Toast.LENGTH_SHORT).show()
                    return@actionButton
                }
                lifecycleScope.launch {
                    val current = repo.getActiveProfile()
                    if (current == null) {
                        finish()
                        return@launch
                    }
                    when (val dup = repo.duplicate(current.id)) {
                        is ProfileResult.Ok -> {
                            when (val ren = repo.rename(dup.value.id, raw)) {
                                is ProfileResult.Ok -> {
                                    repo.setActive(dup.value.id)
                                    Toast.makeText(this@PresetPromptActivity, "Preset \"$raw\" saved!", Toast.LENGTH_SHORT).show()
                                    finish()
                                }
                                is ProfileResult.Error -> {
                                    repo.delete(dup.value.id)
                                    Toast.makeText(this@PresetPromptActivity, ren.message, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        is ProfileResult.Error -> {
                            Toast.makeText(this@PresetPromptActivity, dup.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            row.addView(cancelBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiHelpers.dp(this@PresetPromptActivity, 8)
            })
            row.addView(saveBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f))
            body.addView(row, UiHelpers.fullWidth(this, 12))
        }

        root.addView(card, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))
        setContentView(root)
    }
}
