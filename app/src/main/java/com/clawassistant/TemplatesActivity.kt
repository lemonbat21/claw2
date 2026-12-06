package com.clawassistant

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.clawassistant.audio.SoundFx
import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.MachineProfile
import com.clawassistant.profiles.ProfileRepository
import com.clawassistant.profiles.ProfileResult
import com.clawassistant.profiles.ProfileRules
import com.clawassistant.profiles.Profiles
import com.clawassistant.theme.HudTheme
import com.clawassistant.ui.UiHelpers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * MS-DOS / Windows Terminal profile directory: create, switch active, edit, duplicate, delete.
 */
class TemplatesActivity : AppCompatActivity() {

    private lateinit var repo: ProfileRepository
    private lateinit var listColumn: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = Profiles.get(this)
        buildUi()

        lifecycleScope.launch {
            repo.ensureDefaultProfile()
            combine(repo.observeProfiles(), repo.observeActiveProfile()) { profiles, active ->
                profiles to active?.id
            }.collect { (profiles, activeId) ->
                renderList(profiles, activeId)
            }
        }
    }

    private fun buildUi() {
        val pad = UiHelpers.dp(this, 14)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(HudTheme.BLACK)
        }

        root.addView(UiHelpers.terminalWindowBar(this, "C:\\BANANA\\PROFILES.DAT") { finish() })

        root.addView(
            UiHelpers.actionButton(this, "+ NEW MACHINE PROFILE", SoundFx.Effect.CONFIRM) { showNewDialog() },
            UiHelpers.fullWidth(this, 10)
        )

        listColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(listColumn)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply {
            topMargin = UiHelpers.dp(this@TemplatesActivity, 6)
            bottomMargin = UiHelpers.dp(this@TemplatesActivity, 8)
        })

        root.addView(UiHelpers.actionButton(this, "< RETURN TO CONSOLE", SoundFx.Effect.BACK) { finish() })
        setContentView(root)
    }

    private fun renderList(profiles: List<MachineProfile>, activeId: Long?) {
        listColumn.removeAllViews()
        val canDelete = ProfileRules.canDelete(profiles.size)
        for (p in profiles) {
            listColumn.addView(buildCard(p, p.id == activeId, canDelete), UiHelpers.fullWidth(this, 10))
        }
    }

    override fun onResume() {
        super.onResume()
        SoundFx.onSetupActivityResumed(this)
    }

    override fun onPause() {
        SoundFx.onSetupActivityPaused()
        super.onPause()
    }

    private fun buildCard(p: MachineProfile, isActive: Boolean, canDelete: Boolean): LinearLayout {
        val placed = p.placedAnchorCount()
        val total = p.visibleAnchors().size
        val fitted = p.isModelFitted()
        val header = if (isActive) "${p.name} [ACTIVE]" else p.name
        val subtitle = "Buttons: $placed/$total  ·  Model: ${if (fitted) "READY" else "NEEDS CAL"}  ·  Presses: ${p.calPressLengthsSec}"

        return UiHelpers.sectionCard(this, header, subtitle) { body ->
            val setActive = UiHelpers.smallButton(this, if (isActive) "ACTIVE ✓" else "SET ACTIVE", 12f, SoundFx.Effect.CONFIRM) {
                lifecycleScope.launch { repo.setActive(p.id) }
            }
            UiHelpers.setButtonEnabled(setActive, !isActive)

            val edit = UiHelpers.smallButton(this, "TUNING", 12f, SoundFx.Effect.JUMP) {
                startActivity(
                    Intent(this, ProfileEditActivity::class.java)
                        .putExtra(ProfileEditActivity.EXTRA_PROFILE_ID, p.id)
                )
            }
            val duplicate = UiHelpers.smallButton(this, "DUPLICATE", 12f) {
                lifecycleScope.launch { showIfError(repo.duplicate(p.id)) }
            }
            val delete = UiHelpers.smallButton(this, "DELETE", 12f, SoundFx.Effect.BACK) { confirmDelete(p) }
            UiHelpers.setButtonEnabled(delete, canDelete)

            body.addView(buttonRow(setActive, edit))
            body.addView(buttonRow(duplicate, delete), UiHelpers.fullWidth(this, 6))
        }
    }

    private fun buttonRow(left: View, right: View): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = UiHelpers.dp(this@TemplatesActivity, 4)
        })
        row.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiHelpers.dp(this@TemplatesActivity, 4)
        })
        return row
    }

    private fun showNewDialog() {
        UiHelpers.inputDialog(
            this,
            title = "NEW MACHINE PROFILE",
            hint = "Enter profile name",
            positiveLabel = "CREATE"
        ) { name ->
            lifecycleScope.launch { showIfError(repo.create(name)) }
        }
    }

    private fun confirmDelete(p: MachineProfile) {
        UiHelpers.confirmDialog(
            this,
            title = "DELETE PROFILE",
            message = "Delete \"${p.name}\" and all saved anchors/calibration rows? This cannot be undone.",
            positiveLabel = "DELETE"
        ) {
            lifecycleScope.launch { showIfError(repo.delete(p.id)) }
        }
    }

    private fun showIfError(result: ProfileResult<*>) {
        if (result is ProfileResult.Error) {
            Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
        }
    }
}
