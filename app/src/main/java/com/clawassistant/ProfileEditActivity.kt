package com.clawassistant

import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * MS-DOS / Windows Terminal editor for profile identity, anchors, and all Section F settings.
 * Uses cleanly grouped cards and a pinned bottom SAVE / CANCEL bar.
 */
class ProfileEditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PROFILE_ID = "profile_id"
    }

    private lateinit var repo: ProfileRepository
    private var profileId = -1L

    private lateinit var nameField: EditText
    private lateinit var notesField: EditText
    private lateinit var singleButtonToggle: UiHelpers.ToggleControl
    private var singleButtonValue: Boolean = true
    private lateinit var anchorsSummary: TextView

    private lateinit var calPressLengthsField: EditText
    private lateinit var warmUpPressField: EditText
    private lateinit var wobbleTestPressField: EditText
    private lateinit var wobbleTestCountField: EditText
    private lateinit var waitBeforeTapField: EditText
    private lateinit var cameraSwitchWaitField: EditText
    private lateinit var settleBeforeDropField: EditText
    private lateinit var axisGapField: EditText
    private lateinit var travelBudgetField: EditText
    private lateinit var colorPatchSizeField: EditText
    private lateinit var colorReadyFramesField: EditText
    private lateinit var colorSampleFpsField: EditText
    private lateinit var camerasTooAlikeField: EditText
    private lateinit var tauAgreementField: EditText
    private lateinit var outlierMultiplierField: EditText
    private lateinit var scoreWindowField: EditText
    private lateinit var outsideMinField: EditText
    private lateinit var outsideMaxField: EditText
    private lateinit var dotLagField: EditText
    private lateinit var pressAccuracyField: EditText
    private lateinit var pressTestHoldField: EditText
    private lateinit var roundTimerField: EditText
    private lateinit var humanReactionField: EditText
    private lateinit var minTrimField: EditText
    private lateinit var greyMarginField: EditText
    private lateinit var tapFeatureField: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = Profiles.get(this)
        profileId = intent.getLongExtra(EXTRA_PROFILE_ID, -1L)
        buildUi()

        lifecycleScope.launch {
            val profile = repo.getProfile(profileId)
            if (profile == null) {
                toast("Profile not found")
                finish()
                return@launch
            }
            fill(profile)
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

    private fun buildUi() {
        val pad = UiHelpers.dp(this, 14)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(HudTheme.BLACK)
        }

        root.addView(UiHelpers.terminalWindowBar(this, "C:\\BANANA\\EDIT_PRM.CFG") { finish() })

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Group 1: Identity
        column.addView(UiHelpers.sectionCard(this, "MACHINE IDENTITY") { body ->
            nameField = labeledTextField(body, "Profile name", "Default")
            notesField = labeledTextField(body, "Notes", "Machine notes", multiline = true)
            tapFeatureField = labeledTextField(body, "Claw tap feature", "Cable")
            singleButtonToggle = UiHelpers.toggleRow(
                this,
                title = "1-Button Mode (PLAY -> X -> Z)",
                subtitle = "One button turns into X, then Z on release, plus Camera flip",
                initialChecked = true
            ) { checked ->
                singleButtonValue = checked
            }
            body.addView(singleButtonToggle.view, UiHelpers.fullWidth(this, 10))
        }, UiHelpers.fullWidth(this, 10))

        // Group 2: Saved Anchors
        column.addView(UiHelpers.sectionCard(this, "SAVED BUTTON PINS") { body ->
            anchorsSummary = UiHelpers.label(this, "", HudTheme.SP_BODY, color = HudTheme.GREEN_SOFT)
            body.addView(anchorsSummary)
            body.addView(
                UiHelpers.smallButton(this, "CLEAR BUTTON PINS", 12f, SoundFx.Effect.BACK) {
                    confirmClearAnchors()
                },
                UiHelpers.fullWidth(this, 10)
            )
        }, UiHelpers.fullWidth(this, 10))

        // Group 3: Calibration Schedule & Press Tests
        column.addView(UiHelpers.sectionCard(this, "CALIBRATION & PRESS TESTS") { body ->
            calPressLengthsField = labeledTextField(body, "Calibration press lengths [s, >=3 comma-sep]", "0.6, 1.2, 1.8")
            warmUpPressField = labeledNumericField(body, "Warm-up press on X [s]")
            wobbleTestPressField = labeledNumericField(body, "Wobble test press on X [s]")
            wobbleTestCountField = labeledNumericField(body, "Wobble test count")
            pressTestHoldField = labeledNumericField(body, "Part 2 test press hold [s]")
            pressAccuracyField = labeledNumericField(body, "Press accuracy target [+/- ms]")
            travelBudgetField = labeledNumericField(body, "Travel budget per round [% of Tmax]")
            roundTimerField = labeledNumericField(body, "Game round timer [s]")
        }, UiHelpers.fullWidth(this, 10))

        // Group 4: Waits & Delays
        column.addView(UiHelpers.sectionCard(this, "SETTLE & SWITCH DELAYS") { body ->
            waitBeforeTapField = labeledNumericField(body, "Wait before each tap [s]")
            cameraSwitchWaitField = labeledNumericField(body, "Camera switch wait [s]")
            settleBeforeDropField = labeledNumericField(body, "Settle before Drop [s]")
            axisGapField = labeledNumericField(body, "Gap between X and Y press [s]")
            humanReactionField = labeledNumericField(body, "Step 0 stop human reaction [s]")
            minTrimField = labeledNumericField(body, "Minimum trim hold [s]")
            dotLagField = labeledNumericField(body, "Dot animation lag [s, 0..2]")
        }, UiHelpers.fullWidth(this, 10))

        // Group 5: Fit Limits & Colour Patch (Part 7 settings)
        column.addView(UiHelpers.sectionCard(this, "FIT CHECKS & READY PATCH") { body ->
            camerasTooAlikeField = labeledNumericField(body, "Cameras-too-alike limit")
            tauAgreementField = labeledNumericField(body, "Tau agreement limit [s]")
            outlierMultiplierField = labeledNumericField(body, "Outlier rule [x median residual]")
            scoreWindowField = labeledNumericField(body, "Score window [newest taps]")
            outsideMinField = labeledNumericField(body, "Outside-range min multiplier")
            outsideMaxField = labeledNumericField(body, "Outside-range max multiplier")
            colorPatchSizeField = labeledNumericField(body, "Colour patch size [px]")
            colorReadyFramesField = labeledNumericField(body, "Colour ready frames")
            colorSampleFpsField = labeledNumericField(body, "Colour sample FPS")
            greyMarginField = labeledNumericField(body, "Grey timeout margin [s]")
        }, UiHelpers.fullWidth(this, 10))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(column)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { bottomMargin = UiHelpers.dp(this@ProfileEditActivity, 8) })

        // Pinned sticky SAVE / CANCEL bar
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val saveBtn = UiHelpers.actionButton(this, "SAVE CHANGES", SoundFx.Effect.CONFIRM) { save() }
        val cancelBtn = UiHelpers.smallButton(this, "CANCEL", 11.5f, SoundFx.Effect.BACK) { finish() }.apply {
            minHeight = UiHelpers.dp(this@ProfileEditActivity, HudTheme.BTN_PRIMARY_MIN_H_DP)
        }
        buttons.addView(saveBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f).apply {
            marginEnd = UiHelpers.dp(this@ProfileEditActivity, 6)
        })
        buttons.addView(cancelBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(buttons)

        setContentView(root)
    }

    private fun labeledNumericField(parent: LinearLayout, label: String): EditText {
        parent.addView(
            UiHelpers.label(this, label, HudTheme.SP_CAPTION, color = HudTheme.GREEN_SOFT),
            UiHelpers.fullWidth(this, 8)
        )
        return UiHelpers.editField(this, label, numeric = true).also {
            parent.addView(it, UiHelpers.fullWidth(this, 4))
        }
    }

    private fun labeledTextField(
        parent: LinearLayout,
        label: String,
        hint: String,
        multiline: Boolean = false
    ): EditText {
        parent.addView(
            UiHelpers.label(this, label, HudTheme.SP_CAPTION, color = HudTheme.GREEN_SOFT),
            UiHelpers.fullWidth(this, 8)
        )
        return UiHelpers.editField(this, hint, numeric = false, multiline = multiline).also {
            parent.addView(it, UiHelpers.fullWidth(this, 4))
        }
    }

    private fun fill(p: MachineProfile) {
        nameField.setText(p.name)
        notesField.setText(p.notes)
        singleButtonValue = p.singleButtonMode
        singleButtonToggle.setChecked(p.singleButtonMode)
        renderAnchorsSummary(p)

        calPressLengthsField.setText(p.calPressLengthsSec)
        warmUpPressField.setText(ProfileRules.editableNumber(p.warmUpPressSec))
        wobbleTestPressField.setText(ProfileRules.editableNumber(p.wobbleTestPressSec))
        wobbleTestCountField.setText(p.wobbleTestCount.toString())
        waitBeforeTapField.setText(ProfileRules.editableNumber(p.waitBeforeTapSec))
        cameraSwitchWaitField.setText(ProfileRules.editableNumber(p.cameraSwitchWaitSec))
        settleBeforeDropField.setText(ProfileRules.editableNumber(p.settleBeforeDropSec))
        axisGapField.setText(ProfileRules.editableNumber(p.axisGapSec))
        travelBudgetField.setText(ProfileRules.editableNumber(p.travelBudgetPercent))
        colorPatchSizeField.setText(p.colorPatchSizePx.toString())
        colorReadyFramesField.setText(p.colorReadyFrames.toString())
        colorSampleFpsField.setText(p.colorSampleFps.toString())
        camerasTooAlikeField.setText(ProfileRules.editableNumber(p.camerasTooAlikeLimit))
        tauAgreementField.setText(ProfileRules.editableNumber(p.tauAgreementLimitSec))
        outlierMultiplierField.setText(ProfileRules.editableNumber(p.outlierMedianMultiplier))
        scoreWindowField.setText(p.scoreWindowSize.toString())
        outsideMinField.setText(ProfileRules.editableNumber(p.outsideRangeMinMultiplier))
        outsideMaxField.setText(ProfileRules.editableNumber(p.outsideRangeMaxMultiplier))
        dotLagField.setText(ProfileRules.editableNumber(p.dotLagSec))
        pressAccuracyField.setText(p.pressAccuracyTargetMs.toString())
        pressTestHoldField.setText(ProfileRules.editableNumber(p.pressTestHoldSec))
        roundTimerField.setText(ProfileRules.editableNumber(p.roundTimerSec))
        humanReactionField.setText(ProfileRules.editableNumber(p.humanStopReactionSec))
        minTrimField.setText(ProfileRules.editableNumber(p.minTrimHoldSec))
        greyMarginField.setText(ProfileRules.editableNumber(p.greyTimeoutMarginSec))
        tapFeatureField.setText(p.clawTapFeature)
    }

    private fun renderAnchorsSummary(p: MachineProfile) {
        anchorsSummary.text = p.visibleAnchors().joinToString("\n") { a ->
            val pt = p.anchorPoint(a)
            if (pt != null) "✓ ${a.displayName.padEnd(18)} (${pt.x.roundToInt()}, ${pt.y.roundToInt()})"
            else "○ ${a.displayName.padEnd(18)} [UNSET]"
        }
    }

    private fun parseDouble(field: EditText, label: String): Double? {
        val v = field.text.toString().trim().replace(',', '.').toDoubleOrNull()
        if (v == null) toast("$label must be a valid number")
        return v
    }

    private fun parseInt(field: EditText, label: String): Int? {
        val v = field.text.toString().trim().toIntOrNull()
        if (v == null) toast("$label must be a whole number")
        return v
    }

    private fun save() {
        val warmUp = parseDouble(warmUpPressField, "Warm-up press") ?: return
        val wobbleSec = parseDouble(wobbleTestPressField, "Wobble test press") ?: return
        val wobbleCount = parseInt(wobbleTestCountField, "Wobble test count") ?: return
        val waitTap = parseDouble(waitBeforeTapField, "Wait before tap") ?: return
        val camWait = parseDouble(cameraSwitchWaitField, "Camera switch wait") ?: return
        val settleDrop = parseDouble(settleBeforeDropField, "Settle before Drop") ?: return
        val axisGap = parseDouble(axisGapField, "Gap between X and Y") ?: return
        val travelBudget = parseDouble(travelBudgetField, "Travel budget") ?: return
        val patchPx = parseInt(colorPatchSizeField, "Colour patch size") ?: return
        val readyFrames = parseInt(colorReadyFramesField, "Colour ready frames") ?: return
        val sampleFps = parseInt(colorSampleFpsField, "Colour sample FPS") ?: return
        val tooAlike = parseDouble(camerasTooAlikeField, "Cameras-too-alike limit") ?: return
        val tauAgree = parseDouble(tauAgreementField, "Tau agreement limit") ?: return
        val outlierMult = parseDouble(outlierMultiplierField, "Outlier multiplier") ?: return
        val scoreWin = parseInt(scoreWindowField, "Score window") ?: return
        val outMin = parseDouble(outsideMinField, "Outside-range min") ?: return
        val outMax = parseDouble(outsideMaxField, "Outside-range max") ?: return
        val dotLag = parseDouble(dotLagField, "Dot lag") ?: return
        val pressAcc = parseInt(pressAccuracyField, "Press accuracy target") ?: return
        val testHold = parseDouble(pressTestHoldField, "Test press hold") ?: return
        val roundTimer = parseDouble(roundTimerField, "Round timer") ?: return
        val humanReact = parseDouble(humanReactionField, "Human stop reaction") ?: return
        val minTrim = parseDouble(minTrimField, "Min trim hold") ?: return
        val greyMargin = parseDouble(greyMarginField, "Grey timeout margin") ?: return

        lifecycleScope.launch {
            val latest = repo.getProfile(profileId)
            if (latest == null) {
                toast("Profile not found")
                finish()
                return@launch
            }
            val updated = latest.copy(
                name = nameField.text.toString().trim(),
                notes = notesField.text.toString(),
                singleButtonMode = singleButtonValue,
                calPressLengthsSec = calPressLengthsField.text.toString().trim(),
                warmUpPressSec = warmUp,
                wobbleTestPressSec = wobbleSec,
                wobbleTestCount = wobbleCount,
                waitBeforeTapSec = waitTap,
                cameraSwitchWaitSec = camWait,
                settleBeforeDropSec = settleDrop,
                axisGapSec = axisGap,
                travelBudgetPercent = travelBudget,
                colorPatchSizePx = patchPx,
                colorReadyFrames = readyFrames,
                colorSampleFps = sampleFps,
                camerasTooAlikeLimit = tooAlike,
                tauAgreementLimitSec = tauAgree,
                outlierMedianMultiplier = outlierMult,
                scoreWindowSize = scoreWin,
                outsideRangeMinMultiplier = outMin,
                outsideRangeMaxMultiplier = outMax,
                dotLagSec = dotLag,
                pressAccuracyTargetMs = pressAcc,
                pressTestHoldSec = testHold,
                roundTimerSec = roundTimer,
                humanStopReactionSec = humanReact,
                minTrimHoldSec = minTrim,
                greyTimeoutMarginSec = greyMargin,
                clawTapFeature = tapFeatureField.text.toString().trim()
            )
            when (val res = repo.update(updated)) {
                is ProfileResult.Ok -> finish()
                is ProfileResult.Error -> toast(res.message)
            }
        }
    }

    private fun confirmClearAnchors() {
        UiHelpers.confirmDialog(
            this,
            title = "CLEAR BUTTON PINS",
            message = "Removes saved button coordinates from this profile.",
            positiveLabel = "CLEAR"
        ) {
            lifecycleScope.launch {
                when (val res = repo.clearAnchors(profileId)) {
                    is ProfileResult.Ok -> renderAnchorsSummary(res.value)
                    is ProfileResult.Error -> toast(res.message)
                }
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
