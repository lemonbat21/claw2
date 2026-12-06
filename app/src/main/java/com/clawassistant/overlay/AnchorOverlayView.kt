package com.clawassistant.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.clawassistant.audio.SoundFx
import com.clawassistant.calibration.CalTapRequest
import com.clawassistant.calibration.DragDotOverlayState
import com.clawassistant.calibration.TapTargetMode
import com.clawassistant.profiles.AnchorPoint
import com.clawassistant.profiles.ButtonAnchor
import com.clawassistant.profiles.CameraView
import com.clawassistant.profiles.MachineProfile
import com.clawassistant.theme.HudTheme
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Full-screen overlay showing only the active profile's anchors (PLAY/X/Z + CAM in 1-button mode),
 * visual prize reticles, live predicted claw dot, drag-the-dot correction UI, and tap catcher.
 *
 * When not in editMode, tapRequest, or dragDotMode, OverlayService sets FLAG_NOT_TOUCHABLE
 * so all touches pass straight through to the game underneath.
 */
class AnchorOverlayView(context: Context) : View(context) {

    var onAnchorMoved: ((ButtonAnchor, AnchorPoint) -> Unit)? = null
    var onEditDoneClicked: (() -> Unit)? = null
    var onCalibrationTap: ((rawX: Float, rawY: Float, mode: TapTargetMode) -> Unit)? = null
    var onCalibrationSkipTap: (() -> Unit)? = null
    var onCalibrationCancel: (() -> Unit)? = null
    var onQuickFlipCamera: (() -> Unit)? = null
    var onTogglePassThrough: (() -> Unit)? = null
    var onProtectedAnchorTapped: ((ButtonAnchor) -> Unit)? = null
    var onDragDotMoved: ((newU: Double) -> Unit)? = null
    var onDragDotSave: (() -> Unit)? = null
    var onDragDotSkip: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val handleRadiusPx = 25f * density
    private val hitRadiusPx = 44f * density
    private val fingerOffsetPx = 42f * density
    private val screenLoc = IntArray(2)

    private val pillRects = HashMap<ButtonAnchor, RectF>()
    private var doneEditRect: RectF? = null
    private val tapModeRects = HashMap<TapTargetMode, RectF>()
    private var confirmTapRect: RectF? = null
    private var flipCamRect: RectF? = null
    private var passThroughRect: RectF? = null
    private var skipRect: RectF? = null
    private var cancelTapRect: RectF? = null

    private var nudgeLeftRect: RectF? = null
    private var nudgeRightRect: RectF? = null
    private var saveDotRect: RectF? = null
    private var skipDotRect: RectF? = null

    private var profile: MachineProfile? = null
    private var editMode: Boolean = false
    private var markersVisible: Boolean = true
    private var activeCamera: CameraView = CameraView.A
    private var showTargetingGuides: Boolean = false
    private var tapRequest: CalTapRequest? = null
    private var tapMode: TapTargetMode = TapTargetMode.FEATURE
    private var liveDotU: Double? = null
    private var liveDotY: Float? = null
    private var dragDotState: DragDotOverlayState? = null
    private var firstEdgePreviewX: Float? = null

    private var selectedAnchor: ButtonAnchor = ButtonAnchor.PLAY
    private var draggingAnchor: ButtonAnchor? = null
    private var dragRawX: Float = 0f
    private var dragRawY: Float = 0f
    private var draggingDot: Boolean = false

    private var previewTapRawX: Float? = null
    private var previewTapRawY: Float? = null
    private var confirmedDraftX: Float? = null
    private var confirmedDraftY: Float? = null

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
    }
    private val dashedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        pathEffect = DashPathEffect(floatArrayOf(7f * density, 5f * density), 0f)
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f * density
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = 11.5f * density
        textAlign = Paint.Align.CENTER
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(232, 4, 8, 5)
    }
    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val bannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = 12f * density
        color = HudTheme.GREEN_BRIGHT
        textAlign = Paint.Align.CENTER
    }
    private val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(238, 12, 22, 14)
    }
    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val verticalLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        color = HudTheme.CYAN
    }
    private val verticalLineGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f * density
        color = Color.argb(95, 46, 230, 197)
    }
    private val ghostLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        color = Color.argb(145, 240, 180, 41)
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    }

    fun setState(
        profile: MachineProfile?,
        editMode: Boolean,
        markersVisible: Boolean,
        activeCamera: CameraView,
        showTargetingGuides: Boolean,
        tapRequest: CalTapRequest?,
        liveDotU: Double? = null,
        liveDotY: Float? = null,
        dragDotState: DragDotOverlayState? = null,
        firstEdgePreviewX: Float? = null
    ) {
        this.profile = profile
        this.editMode = editMode
        this.markersVisible = markersVisible
        this.activeCamera = activeCamera
        this.showTargetingGuides = showTargetingGuides
        if (this.tapRequest != tapRequest) {
            previewTapRawX = null
            previewTapRawY = null
            confirmedDraftX = null
            confirmedDraftY = null
            if (tapRequest == null || !tapRequest.allowEdgeRuler) {
                tapMode = TapTargetMode.FEATURE
            }
        }
        this.tapRequest = tapRequest
        this.liveDotU = liveDotU
        this.liveDotY = liveDotY
        this.dragDotState = dragDotState
        this.firstEdgePreviewX = firstEdgePreviewX
        if (!editMode) draggingAnchor = null
        if (dragDotState == null) draggingDot = false
        val anchors = profile?.visibleAnchors() ?: listOf(ButtonAnchor.PLAY, ButtonAnchor.CAMERA_SWITCH)
        if (selectedAnchor !in anchors && anchors.isNotEmpty()) {
            selectedAnchor = anchors.first()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = profile ?: return
        getLocationOnScreen(screenLoc)

        if (editMode || markersVisible) {
            val visibleAnchors = p.visibleAnchors()
            val ordered = visibleAnchors.sortedBy { it == selectedAnchor || it == draggingAnchor }
            for (anchor in ordered) {
                val saved = p.anchorPoint(anchor)
                if (!editMode && saved == null) continue

                val rawPoint = when {
                    draggingAnchor == anchor -> AnchorPoint(dragRawX, dragRawY)
                    saved != null -> saved
                    else -> defaultStagingPoint(anchor)
                }
                val cx = rawPoint.x - screenLoc[0]
                val cy = rawPoint.y - screenLoc[1]
                val isDragging = draggingAnchor == anchor
                val isPlaced = saved != null || isDragging
                val isSelected = editMode && anchor == selectedAnchor

                drawAnchor(canvas, anchor, cx, cy, rawPoint, isPlaced, isDragging, isSelected)
            }
        }

        if ((showTargetingGuides || dragDotState != null || liveDotU != null) && !editMode) {
            drawPrizeMarker(canvas, p, activeCamera)
        }

        val drag = dragDotState
        if (drag != null && !editMode) {
            drawDragDotOverlay(canvas, drag)
        } else if (liveDotU != null && !editMode) {
            drawLivePredictionDot(canvas, liveDotU!!, liveDotY ?: (height * 0.45f))
        }

        firstEdgePreviewX?.let { edgeRawX ->
            val lx = edgeRawX - screenLoc[0]
            canvas.drawLine(lx, 120f * density, lx, height.toFloat(), ghostLinePaint)
            drawLabelBadge(canvas, lx, 152f * density, "LEFT EDGE", HudTheme.AMBER)
        }

        if (editMode) {
            drawEditHeaderAndPills(canvas, p)
        } else {
            tapRequest?.let { drawTapCatcherOverlay(canvas, p, it) }
        }
    }

    private fun drawPrizeMarker(canvas: Canvas, profile: MachineProfile, cam: CameraView) {
        val px = if (cam == CameraView.A) profile.prizeTapAx else profile.prizeTapBx
        val py = if (cam == CameraView.A) profile.prizeTapAy else profile.prizeTapBy
        if (px == null || py == null) return

        val cx = px.toFloat() - screenLoc[0]
        val cy = py - screenLoc[1]
        val camTag = if (cam == CameraView.A) "CAM 1 PRIZE" else "CAM 2 PRIZE"

        val r = 18f * density
        ringPaint.color = HudTheme.AMBER
        canvas.drawCircle(cx, cy, r, ringPaint)

        crosshairPaint.color = HudTheme.AMBER
        canvas.drawLine(cx - r - 6f * density, cy, cx + r + 6f * density, cy, crosshairPaint)
        canvas.drawLine(cx, cy - r - 6f * density, cx, cy + r + 6f * density, crosshairPaint)

        // Draw prize width bracket on Cam 1 if calibrated
        val wPx = profile.prizeWidthPx
        if (cam == CameraView.A && wPx != null && wPx > 4.0) {
            val halfW = (wPx / 2.0).toFloat()
            canvas.drawLine(cx - halfW, cy - 12f * density, cx - halfW, cy + 12f * density, ringPaint)
            canvas.drawLine(cx + halfW, cy - 12f * density, cx + halfW, cy + 12f * density, ringPaint)
        }

        drawLabelBadge(canvas, cx, cy - r - 18f * density, camTag, HudTheme.AMBER)
    }

    private fun drawLivePredictionDot(canvas: Canvas, uPx: Double, yPx: Float) {
        val lx = uPx.toFloat() - screenLoc[0]
        val ly = (yPx - screenLoc[1]).coerceIn(130f * density, height - 60f * density)

        if (HudTheme.fluorescentGlowEnabled) {
            canvas.drawLine(lx, 96f * density, lx, height.toFloat(), verticalLineGlowPaint)
        }
        canvas.drawLine(lx, 96f * density, lx, height.toFloat(), verticalLinePaint)

        fillPaint.color = HudTheme.CYAN
        canvas.drawCircle(lx, ly, 10f * density, fillPaint)
        ringPaint.color = HudTheme.BLACK
        canvas.drawCircle(lx, ly, 10f * density, ringPaint)
        drawLabelBadge(canvas, lx, ly - 24f * density, "CLAW DOT", HudTheme.CYAN)
    }

    private fun drawDragDotOverlay(canvas: Canvas, drag: DragDotOverlayState) {
        val topMargin = 38f * density
        val bannerRect = RectF(12f * density, topMargin, width - 12f * density, topMargin + 40f * density)
        canvas.drawRoundRect(bannerRect, 4f * density, 4f * density, headerBgPaint)
        badgeBorderPaint.color = HudTheme.CYAN
        canvas.drawRoundRect(bannerRect, 4f * density, 4f * density, badgeBorderPaint)
        val camStr = if (drag.camera == CameraView.A) "CAM 1 (FRONT)" else "CAM 2 (SIDE)"
        val missSign = if (drag.missPx >= 0) "+" else ""
        val bannerText = "$camStr: DRAG DOT TO CLAW (${missSign}${drag.missPx.roundToInt()}px)"
        val textY = bannerRect.centerY() - (bannerPaint.descent() + bannerPaint.ascent()) / 2f
        canvas.drawText(bannerText, bannerRect.centerX(), textY, bannerPaint)

        // Control chips below banner
        val barTop = bannerRect.bottom + 8f * density
        val barBottom = barTop + 44f * density
        val gap = 6f * density
        val totalW = width - 24f * density
        val weights = floatArrayOf(0.8f, 0.8f, 1.4f, 0.9f)
        val totalWeight = weights.sum()
        val usableW = totalW - gap * (weights.size - 1)
        var x = 12f * density

        val lRect = RectF(x, barTop, x + usableW * (weights[0] / totalWeight), barBottom)
        nudgeLeftRect = lRect
        drawChip(canvas, lRect, "← 4px", HudTheme.GREEN, false)
        x = lRect.right + gap

        val rRect = RectF(x, barTop, x + usableW * (weights[1] / totalWeight), barBottom)
        nudgeRightRect = rRect
        drawChip(canvas, rRect, "4px →", HudTheme.GREEN, false)
        x = rRect.right + gap

        val sRect = RectF(x, barTop, x + usableW * (weights[2] / totalWeight), barBottom)
        saveDotRect = sRect
        drawChip(canvas, sRect, "✓ SAVE FIX", HudTheme.CYAN, true)
        x = sRect.right + gap

        val kRect = RectF(x, barTop, x + usableW * (weights[3] / totalWeight), barBottom)
        skipDotRect = kRect
        drawChip(canvas, kRect, "SKIP", HudTheme.AMBER, false)

        val ly = (drag.dotY - screenLoc[1]).coerceIn(barBottom + 44f * density, height - 70f * density)
        val ghostX = drag.predictedU.toFloat() - screenLoc[0]
        val curX = drag.currentU.toFloat() - screenLoc[0]

        // Ghost dot + faint connecting miss line
        canvas.drawLine(ghostX, barBottom + 10f * density, ghostX, height.toFloat(), ghostLinePaint)
        fillPaint.color = Color.argb(145, 240, 180, 41)
        canvas.drawCircle(ghostX, ly, 8f * density, fillPaint)
        if (abs(curX - ghostX) > 2f) {
            canvas.drawLine(ghostX, ly, curX, ly, ghostLinePaint)
        }

        // Current draggable dot
        if (HudTheme.fluorescentGlowEnabled) {
            canvas.drawLine(curX, barBottom + 10f * density, curX, height.toFloat(), verticalLineGlowPaint)
        }
        canvas.drawLine(curX, barBottom + 10f * density, curX, height.toFloat(), verticalLinePaint)
        val drawY = if (draggingDot) (ly - fingerOffsetPx).coerceAtLeast(barBottom + 24f * density) else ly
        fillPaint.color = HudTheme.CYAN
        canvas.drawCircle(curX, drawY, 13f * density, fillPaint)
        ringPaint.color = HudTheme.BLACK
        canvas.drawCircle(curX, drawY, 13f * density, ringPaint)
        drawLabelBadge(canvas, curX, drawY - 26f * density, "DRAG TO CLAW", HudTheme.CYAN)
    }

    private fun drawTapCatcherOverlay(canvas: Canvas, profile: MachineProfile, req: CalTapRequest) {
        val topMargin = 38f * density
        val bannerRect = RectF(12f * density, topMargin, width - 12f * density, topMargin + 40f * density)
        canvas.drawRoundRect(bannerRect, 4f * density, 4f * density, headerBgPaint)
        badgeBorderPaint.color = HudTheme.GREEN
        canvas.drawRoundRect(bannerRect, 4f * density, 4f * density, badgeBorderPaint)
        val textY = bannerRect.centerY() - (bannerPaint.descent() + bannerPaint.ascent()) / 2f
        canvas.drawText(req.prompt, bannerRect.centerX(), textY, bannerPaint)

        tapModeRects.clear()
        confirmTapRect = null
        flipCamRect = null
        passThroughRect = null
        skipRect = null
        cancelTapRect = null

        val gap = 6f * density
        val totalW = width - 24f * density
        val row1Top = bannerRect.bottom + 8f * density
        val row1Bottom = row1Top + 42f * density
        var guideTop = row1Bottom + 8f * density

        if (req.allowEdgeRuler) {
            // Row 1: Target mode chips (3 spacious chips)
            val modes = TapTargetMode.values()
            val modeW = (totalW - gap * (modes.size - 1)) / modes.size
            modes.forEachIndexed { i, mode ->
                val left = 12f * density + i * (modeW + gap)
                val rect = RectF(left, row1Top, left + modeW, row1Bottom)
                tapModeRects[mode] = rect
                val enabled = mode == TapTargetMode.FEATURE || (profile.clawWidthPx ?: 0.0) > 0.0
                val selected = tapMode == mode
                val color = when {
                    !enabled -> HudTheme.GREEN_DIM
                    selected -> HudTheme.CYAN
                    else -> HudTheme.GREEN
                }
                val label = if (mode != TapTargetMode.FEATURE && !enabled) "${mode.label}?" else mode.label
                drawChip(canvas, rect, label, color, selected)
            }

            // Row 2: Flip / Game / Skip / Cancel (spacious 2nd row)
            val row2Top = row1Bottom + 6f * density
            val row2Bottom = row2Top + 40f * density
            guideTop = row2Bottom + 8f * density

            val row2Count = if (req.allowSkip) 4 else 3
            val w2 = (totalW - gap * (row2Count - 1)) / row2Count
            var col = 0

            val fRect = RectF(12f * density + col * (w2 + gap), row2Top, 12f * density + col * (w2 + gap) + w2, row2Bottom)
            flipCamRect = fRect
            drawChip(canvas, fRect, "🔄 FLIP", HudTheme.GREEN, false)
            col++

            val pRect = RectF(12f * density + col * (w2 + gap), row2Top, 12f * density + col * (w2 + gap) + w2, row2Bottom)
            passThroughRect = pRect
            drawChip(canvas, pRect, "✋ GAME", HudTheme.AMBER, false)
            col++

            if (req.allowSkip) {
                val sRect = RectF(12f * density + col * (w2 + gap), row2Top, 12f * density + col * (w2 + gap) + w2, row2Bottom)
                skipRect = sRect
                drawChip(canvas, sRect, "SKIP", HudTheme.AMBER, false)
                col++
            }
            val cRect = RectF(12f * density + col * (w2 + gap), row2Top, 12f * density + col * (w2 + gap) + w2, row2Bottom)
            cancelTapRect = cRect
            drawChip(canvas, cRect, "CANCEL", HudTheme.RED, false)
        } else {
            // Single spacious row (3-4 chips max)
            val count = (if (req.requireConfirm) 1 else 0) + 2 + (if (req.allowSkip) 1 else 0) + 1
            val chipW = (totalW - gap * (count - 1)) / count
            var idx = 0

            if (req.requireConfirm) {
                val hasDraft = confirmedDraftX != null
                val left = 12f * density + idx * (chipW + gap)
                val rect = RectF(left, row1Top, left + chipW, row1Bottom)
                confirmTapRect = if (hasDraft) rect else null
                drawChip(
                    canvas,
                    rect,
                    if (hasDraft) "✓ SAVE" else "TAP ITEM",
                    if (hasDraft) HudTheme.CYAN else HudTheme.GREEN_DIM,
                    hasDraft
                )
                idx++
            }

            val flipLeft = 12f * density + idx * (chipW + gap)
            val fRect = RectF(flipLeft, row1Top, flipLeft + chipW, row1Bottom)
            flipCamRect = fRect
            drawChip(canvas, fRect, "🔄 FLIP", HudTheme.GREEN, false)
            idx++

            val passLeft = 12f * density + idx * (chipW + gap)
            val pRect = RectF(passLeft, row1Top, passLeft + chipW, row1Bottom)
            passThroughRect = pRect
            drawChip(canvas, pRect, "✋ GAME", HudTheme.AMBER, false)
            idx++

            if (req.allowSkip) {
                val left = 12f * density + idx * (chipW + gap)
                val rect = RectF(left, row1Top, left + chipW, row1Bottom)
                skipRect = rect
                drawChip(canvas, rect, "SKIP", HudTheme.AMBER, false)
                idx++
            }
            val cancelLeft = 12f * density + idx * (chipW + gap)
            val cRect = RectF(cancelLeft, row1Top, cancelLeft + chipW, row1Bottom)
            cancelTapRect = cRect
            drawChip(canvas, cRect, "CANCEL", HudTheme.RED, false)
        }

        // Vertical laser guide + crosshair for either live finger drag OR confirmed prize draft
        val uRaw = previewTapRawX ?: confirmedDraftX
        val yRaw = previewTapRawY ?: confirmedDraftY
        if (uRaw != null && yRaw != null) {
            val lx = uRaw - screenLoc[0]
            val ly = yRaw - screenLoc[1]
            if (HudTheme.fluorescentGlowEnabled) {
                canvas.drawLine(lx, guideTop, lx, height.toFloat(), verticalLineGlowPaint)
            }
            canvas.drawLine(lx, guideTop, lx, height.toFloat(), verticalLinePaint)
            if (req.requireConfirm) {
                val r = 16f * density
                ringPaint.color = HudTheme.CYAN
                canvas.drawCircle(lx, ly, r, ringPaint)
                crosshairPaint.color = HudTheme.CYAN
                canvas.drawLine(lx - r - 6f * density, ly, lx + r + 6f * density, ly, crosshairPaint)
                canvas.drawLine(lx, ly - r - 6f * density, lx, ly + r + 6f * density, crosshairPaint)
            }
            val badgeText = if (req.requireConfirm && previewTapRawX == null) {
                "TAP ✓ SAVE ABOVE (u=${uRaw.roundToInt()})"
            } else {
                "u=${uRaw.roundToInt()}px"
            }
            val by = (ly - 42f * density).coerceAtLeast(guideTop + 18f * density)
            drawLabelBadge(canvas, lx, by, badgeText, HudTheme.CYAN)
        }
    }

    private fun drawChip(canvas: Canvas, rect: RectF, text: String, color: Int, selected: Boolean) {
        fillPaint.color = if (selected) Color.argb(232, 16, 48, 42) else Color.argb(225, 4, 9, 5)
        canvas.drawRoundRect(rect, 4f * density, 4f * density, fillPaint)
        badgeBorderPaint.color = color
        canvas.drawRoundRect(rect, 4f * density, 4f * density, badgeBorderPaint)
        labelPaint.color = color
        val y = rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2f
        canvas.drawText(text, rect.centerX(), y, labelPaint)
    }

    private fun drawLabelBadge(canvas: Canvas, cx: Float, cy: Float, text: String, color: Int) {
        val tw = labelPaint.measureText(text)
        val halfW = tw / 2f + 8f * density
        val safeCx = cx.coerceIn(halfW + 6f * density, (width - halfW - 6f * density).coerceAtLeast(halfW + 6f * density))
        val rect = RectF(safeCx - halfW, cy - 11f * density, safeCx + halfW, cy + 11f * density)
        canvas.drawRoundRect(rect, 3f * density, 3f * density, badgeBgPaint)
        badgeBorderPaint.color = color
        canvas.drawRoundRect(rect, 3f * density, 3f * density, badgeBorderPaint)
        labelPaint.color = color
        val baseY = rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2f
        canvas.drawText(text, rect.centerX(), baseY, labelPaint)
    }

    private fun drawEditHeaderAndPills(canvas: Canvas, profile: MachineProfile) {
        val topMargin = 38f * density
        val bannerRect = RectF(12f * density, topMargin, width - 12f * density, topMargin + 40f * density)
        canvas.drawRoundRect(bannerRect, 4f * density, 4f * density, headerBgPaint)
        badgeBorderPaint.color = HudTheme.BANANA_ACCENT
        canvas.drawRoundRect(bannerRect, 4f * density, 4f * density, badgeBorderPaint)
        val textY = bannerRect.centerY() - (bannerPaint.descent() + bannerPaint.ascent()) / 2f
        val msg = if (profile.singleButtonMode) {
            "SELECT PIN ABOVE & TAP/DRAG ON GAME BUTTON"
        } else {
            "SELECT PIN & TAP/DRAG ON GAME BUTTON"
        }
        canvas.drawText(msg, bannerRect.centerX(), textY, bannerPaint)

        pillRects.clear()
        val anchors = profile.visibleAnchors()
        val gap = 6f * density
        val totalW = width - 24f * density
        val count = anchors.size + 1 // +1 for DONE button
        val pillW = (totalW - gap * (count - 1)) / count
        val pillTop = bannerRect.bottom + 8f * density
        val pillBottom = pillTop + 42f * density

        anchors.forEachIndexed { idx, anchor ->
            val left = 12f * density + idx * (pillW + gap)
            val rect = RectF(left, pillTop, left + pillW, pillBottom)
            pillRects[anchor] = rect

            val isSelected = anchor == selectedAnchor
            val isPlaced = profile.anchorPoint(anchor) != null
            val color = when {
                isSelected -> HudTheme.CYAN
                isPlaced -> HudTheme.GREEN
                else -> HudTheme.AMBER
            }
            drawChip(canvas, rect, anchor.shortLabel, color, isSelected)
        }

        val doneLeft = 12f * density + anchors.size * (pillW + gap)
        val dRect = RectF(doneLeft, pillTop, doneLeft + pillW, pillBottom)
        doneEditRect = dRect
        drawChip(canvas, dRect, "✓ DONE", HudTheme.GREEN_BRIGHT, true)
    }

    private fun drawAnchor(
        canvas: Canvas,
        anchor: ButtonAnchor,
        cx: Float,
        cy: Float,
        rawPoint: AnchorPoint,
        isPlaced: Boolean,
        isDragging: Boolean,
        isSelected: Boolean
    ) {
        val mainColor = when {
            isDragging || isSelected -> HudTheme.CYAN
            isPlaced -> HudTheme.GREEN
            else -> HudTheme.AMBER
        }
        val alpha = if (editMode || isDragging) 240 else 160
        val r = handleRadiusPx

        fillPaint.color = Color.argb(
            if (editMode) 56 else 26,
            Color.red(mainColor), Color.green(mainColor), Color.blue(mainColor)
        )
        canvas.drawCircle(cx, cy, r, fillPaint)

        if (HudTheme.fluorescentGlowEnabled) {
            glowPaint.color = Color.argb(
                if (editMode) 90 else 45,
                Color.red(mainColor), Color.green(mainColor), Color.blue(mainColor)
            )
            canvas.drawCircle(cx, cy, r, glowPaint)
        }

        val strokePaint = if (isPlaced) ringPaint else dashedRingPaint
        strokePaint.color = Color.argb(alpha, Color.red(mainColor), Color.green(mainColor), Color.blue(mainColor))
        canvas.drawCircle(cx, cy, r, strokePaint)

        crosshairPaint.color = strokePaint.color
        val innerGap = 6f * density
        val outerArm = r + 6f * density
        canvas.drawLine(cx - outerArm, cy, cx - innerGap, cy, crosshairPaint)
        canvas.drawLine(cx + innerGap, cy, cx + outerArm, cy, crosshairPaint)
        canvas.drawLine(cx, cy - outerArm, cx, cy - innerGap, crosshairPaint)
        canvas.drawLine(cx, cy + innerGap, cx, cy + outerArm, crosshairPaint)

        val tagText = if (isDragging) {
            "${anchor.shortLabel} (${rawPoint.x.roundToInt()},${rawPoint.y.roundToInt()})"
        } else if (isPlaced) {
            anchor.shortLabel
        } else {
            "${anchor.shortLabel}*"
        }
        val tagOffsetY = if (isDragging) {
            -(r + 24f * density)
        } else if (cy + r + 26f * density > height) {
            -(r + 18f * density)
        } else {
            r + 18f * density
        }
        drawLabelBadge(canvas, cx, cy + tagOffsetY, tagText, strokePaint.color)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = profile ?: return false
        getLocationOnScreen(screenLoc)

        if (!editMode && dragDotState != null) {
            return handleDragDotEvent(event)
        }
        if (!editMode && tapRequest != null) {
            return handleTapCatchEvent(event, p)
        }
        if (!editMode) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                doneEditRect?.let { rect ->
                    if (rect.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.CONFIRM)
                        onEditDoneClicked?.invoke()
                        return true
                    }
                }
                for ((anchor, rect) in pillRects) {
                    if (rect.contains(event.x, event.y)) {
                        selectedAnchor = anchor
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.TOGGLE)
                        invalidate()
                        return true
                    }
                }
                // Tap anywhere below the top bar moves the selected pin if user didn't grab another pin
                val targetAnchor = findNearestAnchor(p, event.rawX, event.rawY) ?: selectedAnchor
                selectedAnchor = targetAnchor
                draggingAnchor = targetAnchor
                dragRawX = event.rawX.coerceIn(screenLoc[0].toFloat(), (screenLoc[0] + width).toFloat())
                dragRawY = event.rawY.coerceIn(screenLoc[1].toFloat(), (screenLoc[1] + height).toFloat())
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                SoundFx.play(SoundFx.Effect.CLICK)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val anchor = draggingAnchor ?: return false
                dragRawX = event.rawX.coerceIn(screenLoc[0].toFloat(), (screenLoc[0] + width).toFloat())
                dragRawY = event.rawY.coerceIn(screenLoc[1].toFloat(), (screenLoc[1] + height).toFloat())
                if (draggingAnchor == anchor) invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val anchor = draggingAnchor ?: return false
                val finalPoint = AnchorPoint(
                    event.rawX.coerceIn(screenLoc[0].toFloat(), (screenLoc[0] + width).toFloat()),
                    event.rawY.coerceIn(screenLoc[1].toFloat(), (screenLoc[1] + height).toFloat())
                )
                draggingAnchor = null
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                SoundFx.play(SoundFx.Effect.CONFIRM)
                onAnchorMoved?.invoke(anchor, finalPoint)
                invalidate()
                return true
            }
        }
        return false
    }

    private fun handleDragDotEvent(event: MotionEvent): Boolean {
        val drag = dragDotState ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                nudgeLeftRect?.let {
                    if (it.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.CLICK)
                        onDragDotMoved?.invoke((drag.currentU - 4.0).coerceIn(0.0, width.toDouble()))
                        return true
                    }
                }
                nudgeRightRect?.let {
                    if (it.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.CLICK)
                        onDragDotMoved?.invoke((drag.currentU + 4.0).coerceIn(0.0, width.toDouble()))
                        return true
                    }
                }
                saveDotRect?.let {
                    if (it.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.CONFIRM)
                        onDragDotSave?.invoke()
                        return true
                    }
                }
                skipDotRect?.let {
                    if (it.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.NEXT)
                        onDragDotSkip?.invoke()
                        return true
                    }
                }
                draggingDot = true
                onDragDotMoved?.invoke(event.rawX.toDouble().coerceIn(0.0, (screenLoc[0] + width).toDouble()))
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingDot) {
                    onDragDotMoved?.invoke(event.rawX.toDouble().coerceIn(0.0, (screenLoc[0] + width).toDouble()))
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingDot) {
                    draggingDot = false
                    onDragDotMoved?.invoke(event.rawX.toDouble().coerceIn(0.0, (screenLoc[0] + width).toDouble()))
                    return true
                }
            }
        }
        return false
    }

    private fun handleTapCatchEvent(event: MotionEvent, profile: MachineProfile): Boolean {
        val req = tapRequest ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                confirmTapRect?.let { rect ->
                    if (rect.contains(event.x, event.y)) {
                        val cx = confirmedDraftX ?: return true
                        val cy = confirmedDraftY ?: return true
                        confirmedDraftX = null
                        confirmedDraftY = null
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.CONFIRM)
                        invalidate()
                        onCalibrationTap?.invoke(cx, cy, tapMode)
                        return true
                    }
                }
                for ((mode, rect) in tapModeRects) {
                    if (rect.contains(event.x, event.y)) {
                        tapMode = mode
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.TOGGLE)
                        invalidate()
                        return true
                    }
                }
                flipCamRect?.let { rect ->
                    if (rect.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.TOGGLE)
                        onQuickFlipCamera?.invoke()
                        return true
                    }
                }
                passThroughRect?.let { rect ->
                    if (rect.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.TOGGLE)
                        onTogglePassThrough?.invoke()
                        return true
                    }
                }
                skipRect?.let { rect ->
                    if (rect.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.NEXT)
                        onCalibrationSkipTap?.invoke()
                        return true
                    }
                }
                cancelTapRect?.let { rect ->
                    if (rect.contains(event.x, event.y)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        SoundFx.play(SoundFx.Effect.BACK)
                        onCalibrationCancel?.invoke()
                        return true
                    }
                }

                // Never allow tapping the saved CAM or PLAY button anchors to place a prize/claw marker!
                val camPt = profile.anchorPoint(ButtonAnchor.CAMERA_SWITCH)
                if (camPt != null && hypot(event.rawX - camPt.x, event.rawY - camPt.y) <= hitRadiusPx) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    SoundFx.play(SoundFx.Effect.TOGGLE)
                    onProtectedAnchorTapped?.invoke(ButtonAnchor.CAMERA_SWITCH)
                    return true
                }
                val playPt = profile.anchorPoint(ButtonAnchor.PLAY)
                if (playPt != null && hypot(event.rawX - playPt.x, event.rawY - playPt.y) <= hitRadiusPx) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    SoundFx.play(SoundFx.Effect.BACK)
                    onProtectedAnchorTapped?.invoke(ButtonAnchor.PLAY)
                    return true
                }

                previewTapRawX = event.rawX
                previewTapRawY = event.rawY
                if (req.requireConfirm) {
                    confirmedDraftX = event.rawX
                    confirmedDraftY = event.rawY
                }
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (previewTapRawX != null) {
                    previewTapRawX = event.rawX
                    previewTapRawY = event.rawY
                    if (req.requireConfirm) {
                        confirmedDraftX = event.rawX
                        confirmedDraftY = event.rawY
                    }
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                val finalX = previewTapRawX?.let { event.rawX }
                val finalY = previewTapRawY?.let { event.rawY }
                previewTapRawX = null
                previewTapRawY = null
                if (req.requireConfirm) {
                    if (finalX != null && finalY != null) {
                        confirmedDraftX = finalX
                        confirmedDraftY = finalY
                    }
                    invalidate()
                    return true
                }
                invalidate()
                if (finalX != null && finalY != null) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    SoundFx.play(SoundFx.Effect.CONFIRM)
                    onCalibrationTap?.invoke(finalX, finalY, tapMode)
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                previewTapRawX = null
                previewTapRawY = null
                invalidate()
                return true
            }
        }
        return false
    }

    private fun findNearestAnchor(profile: MachineProfile, rawX: Float, rawY: Float): ButtonAnchor? {
        val visible = profile.visibleAnchors()
        val ordered = listOfNotNull(selectedAnchor.takeIf { it in visible }) + visible.filter { it != selectedAnchor }
        var bestAnchor: ButtonAnchor? = null
        var bestDist = Float.MAX_VALUE
        for (anchor in ordered) {
            val pt = profile.anchorPoint(anchor) ?: defaultStagingPoint(anchor)
            val dist = hypot(rawX - pt.x, rawY - pt.y)
            if (dist <= hitRadiusPx) {
                if (anchor == selectedAnchor) return anchor
                if (dist < bestDist) {
                    bestDist = dist
                    bestAnchor = anchor
                }
            }
        }
        return bestAnchor
    }

    private fun defaultStagingPoint(anchor: ButtonAnchor): AnchorPoint {
        val w = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        val h = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        val ox = screenLoc[0].toFloat()
        val oy = screenLoc[1].toFloat()
        val row1Y = oy + h * 0.72f
        val row2Y = oy + h * 0.62f
        return when (anchor) {
            ButtonAnchor.PLAY -> AnchorPoint(ox + w * 0.50f, row1Y)
            ButtonAnchor.CAMERA_SWITCH -> AnchorPoint(ox + w * 0.82f, row2Y)
            ButtonAnchor.DROP -> AnchorPoint(ox + w * 0.78f, row1Y)
            ButtonAnchor.LEFT -> AnchorPoint(ox + w * 0.16f, row2Y)
            ButtonAnchor.FORWARD -> AnchorPoint(ox + w * 0.39f, row2Y)
            ButtonAnchor.BACK -> AnchorPoint(ox + w * 0.61f, row2Y)
            ButtonAnchor.RIGHT -> AnchorPoint(ox + w * 0.84f, row2Y)
        }
    }
}
