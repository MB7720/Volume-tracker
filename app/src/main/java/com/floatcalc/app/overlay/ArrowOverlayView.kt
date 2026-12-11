package com.floatcalc.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.floatcalc.app.domain.SubtractionEngine
import com.floatcalc.app.domain.model.ArrowCalculation
import com.floatcalc.app.domain.model.FreehandStroke
import com.floatcalc.app.domain.model.NumberFormatStyle
import com.floatcalc.app.domain.model.OverlayToolMode
import com.floatcalc.app.domain.model.Point2D
import com.floatcalc.app.domain.model.RecognizedNumber
import com.floatcalc.app.domain.model.StrikeColumnBounds
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class ArrowOverlayView(context: Context) : View(context) {

    var recognizedNumbers: List<RecognizedNumber> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    var arrows: List<ArrowCalculation> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    var selectedArrowId: String? = null
        set(value) {
            field = value
            invalidate()
        }

    var showResults: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var isDrawingEnabled: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var toolMode: OverlayToolMode = OverlayToolMode.ARROW
        set(value) {
            field = value
            activeStrokePoints.clear()
            eraserCursor = null
            eraseSnapshotPushedThisGesture = false
            invalidate()
        }

    var strokes: List<FreehandStroke> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    fun clearActiveTransientState() {
        activeStrokePoints.clear()
        dragStart = null
        dragCurrent = null
        snappedStart = null
        snappedEnd = null
        draggingArrowHandle = null
        eraserCursor = null
        eraseSnapshotPushedThisGesture = false
        selectedArrowId = null
        invalidate()
    }

    var strikeColumn: StrikeColumnBounds? = null
        set(value) {
            field = value
            invalidate()
        }

    var snappingRadiusPx: Float = 72f

    var arrowStrokeWidthPx: Float = 3.5f
        set(value) {
            field = value.coerceIn(1.5f, 14f)
            invalidate()
        }

    var resultTextSizeSp: Float = 13f
        set(value) {
            field = value.coerceIn(9f, 22f)
            invalidate()
        }

    var outputFormat: NumberFormatStyle = NumberFormatStyle.INDIAN
    var showPositivePlusSign: Boolean = true

    var drawColorHex: Long = 0xFF1E88E5L
        set(value) {
            field = value
            invalidate()
        }

    var writeColorHex: Long = 0xFFE53935L
        set(value) {
            field = value
            invalidate()
        }

    var volumeStarsEnabled: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var starSizePercent: Int = 100
        set(value) {
            field = value.coerceIn(70, 200)
            invalidate()
        }

    var volumeStarBadges: List<com.floatcalc.app.domain.model.VolumeGainStarBadge> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    var onArrowCompleted: ((RecognizedNumber, RecognizedNumber) -> Unit)? = null
    var onArrowMissingEndpoint: ((String) -> Unit)? = null
    var onArrowSelected: ((String?) -> Unit)? = null
    var onEndpointRetargeted: ((String, Boolean, RecognizedNumber) -> Unit)? = null
    var onStrokeCompleted: ((List<Point2D>) -> Unit)? = null
    var onEraseTargets: ((List<String>, List<String>, Boolean) -> Unit)? = null

    private var dragStart: Point2D? = null
    private var dragCurrent: Point2D? = null
    private var snappedStart: RecognizedNumber? = null
    private var snappedEnd: RecognizedNumber? = null
    private var draggingArrowHandle: Pair<String, Boolean>? = null // arrowId, isStartHandle
    private val activeStrokePoints = mutableListOf<Point2D>()
    private var eraserCursor: Point2D? = null
    private var eraseSnapshotPushedThisGesture: Boolean = false

    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        strokeCap = Paint.Cap.BUTT
    }

    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val snapHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = 0xFF1E88E5.toInt()
    }

    private val arrowBoxBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val arrowBoxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 36f
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val connectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(8f, 10f), 0f)
    }

    private val writeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val starTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFakeBoldText = true
        textAlign = Paint.Align.LEFT
        setShadowLayer(2f, 0f, 1f, Color.WHITE)
    }

    private val eraserFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x33F59E0B
    }

    private val eraserRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = 0xFFF59E0B.toInt()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isDrawingEnabled) return false

        val x = event.x
        val y = event.y

        if (toolMode == OverlayToolMode.WRITE) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeStrokePoints.clear()
                    activeStrokePoints.add(Point2D(x, y))
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val last = activeStrokePoints.lastOrNull()
                    if (last == null || hypot(x - last.x, y - last.y) >= 3f) {
                        activeStrokePoints.add(Point2D(x, y))
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val last = activeStrokePoints.lastOrNull()
                    if (last == null || hypot(x - last.x, y - last.y) >= 2f) {
                        activeStrokePoints.add(Point2D(x, y))
                    }
                    if (activeStrokePoints.size >= 2) {
                        onStrokeCompleted?.invoke(activeStrokePoints.toList())
                    }
                    activeStrokePoints.clear()
                    invalidate()
                    return true
                }
            }
            return true
        }

        if (toolMode == OverlayToolMode.ERASE) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    eraserCursor = Point2D(x, y)
                    eraseSnapshotPushedThisGesture = false
                    performEraseAt(x, y)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    eraserCursor = Point2D(x, y)
                    performEraseAt(x, y)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    eraserCursor = null
                    eraseSnapshotPushedThisGesture = false
                    invalidate()
                    return true
                }
            }
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Check if user grabbed an existing arrow endpoint handle to edit it
                val handle = findEndpointHandle(x, y)
                if (handle != null) {
                    draggingArrowHandle = handle
                    selectedArrowId = handle.first
                    onArrowSelected?.invoke(handle.first)
                    return true
                }

                // Begin drawing a new arrow (tap-to-select is resolved on ACTION_UP if no drag happened)
                dragStart = Point2D(x, y)
                dragCurrent = Point2D(x, y)
                snappedStart = SubtractionEngine.findNearestNumber(x, y, recognizedNumbers, snappingRadiusPx)
                snappedEnd = null
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (draggingArrowHandle != null) {
                    dragCurrent = Point2D(x, y)
                    snappedEnd = SubtractionEngine.findNearestNumber(x, y, recognizedNumbers, snappingRadiusPx)
                    invalidate()
                    return true
                }
                if (dragStart != null) {
                    dragCurrent = Point2D(x, y)
                    snappedEnd = SubtractionEngine.findNearestNumber(x, y, recognizedNumbers, snappingRadiusPx)
                    invalidate()
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val endX = if (event.actionMasked == MotionEvent.ACTION_CANCEL) dragCurrent?.x ?: x else x
                val endY = if (event.actionMasked == MotionEvent.ACTION_CANCEL) dragCurrent?.y ?: y else y

                val activeHandle = draggingArrowHandle
                if (activeHandle != null) {
                    val target = snappedEnd ?: SubtractionEngine.findNearestNumber(endX, endY, recognizedNumbers, snappingRadiusPx)
                    if (target != null) {
                        onEndpointRetargeted?.invoke(activeHandle.first, activeHandle.second, target)
                    }
                    draggingArrowHandle = null
                    dragCurrent = null
                    snappedEnd = null
                    invalidate()
                    return true
                }

                val startNum = snappedStart ?: dragStart?.let {
                    SubtractionEngine.findNearestNumber(it.x, it.y, recognizedNumbers, snappingRadiusPx)
                }
                val endNum = snappedEnd ?: SubtractionEngine.findNearestNumber(endX, endY, recognizedNumbers, snappingRadiusPx)
                val dragDist = if (dragStart != null) {
                    hypot(endX - dragStart!!.x, endY - dragStart!!.y)
                } else {
                    0f
                }

                if (startNum != null && endNum != null && startNum.id != endNum.id) {
                    onArrowCompleted?.invoke(startNum, endNum)
                } else if (event.actionMasked != MotionEvent.ACTION_CANCEL && dragDist <= 28f) {
                    val tappedArrow = findTappedArrow(endX, endY)
                    if (tappedArrow != null) {
                        selectedArrowId = tappedArrow.id
                        onArrowSelected?.invoke(tappedArrow.id)
                    }
                } else if (dragStart != null && dragDist > 28f) {
                    val msg = when {
                        startNum == null && endNum == null -> "Draw from one recognized number to another."
                        startNum == null -> "Arrow tail did not land near a recognized number."
                        endNum == null -> "Arrowhead did not reach a recognized number."
                        else -> "Start and end point to the same number."
                    }
                    onArrowMissingEndpoint?.invoke(msg)
                }

                dragStart = null
                dragCurrent = null
                snappedStart = null
                snappedEnd = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Volume Gain Stars beside Volume cells without covering any digits
        if (volumeStarsEnabled && volumeStarBadges.isNotEmpty()) {
            val scale = starSizePercent.coerceIn(70, 200) / 100f
            starTextPaint.textSize = 26f * scale
            val fm = starTextPaint.fontMetrics
            for (badge in volumeStarBadges) {
                if (badge.starText.isEmpty()) continue
                starTextPaint.color = when (badge.stars) {
                    3 -> 0xFFD97706.toInt()
                    2 -> 0xFFEA580C.toInt()
                    else -> 0xFFF59E0B.toInt()
                }
                val bx = badge.volumeBounds.right + 5f
                val by = badge.volumeBounds.centerY - (fm.ascent + fm.descent) / 2f
                canvas.drawText(badge.starText, bx, by, starTextPaint)
            }
        }

        // Surround subtracted number cells with their arrow's matching color
        val cellRingCounts = mutableMapOf<String, Int>()
        for (arrow in arrows) {
            val isSelected = arrow.id == selectedArrowId
            val arrowColor = arrow.colorHex.toInt()
            arrowBoxBorderPaint.color = arrowColor
            arrowBoxBorderPaint.strokeWidth = if (isSelected) 5.5f else 4f
            arrowBoxFillPaint.color = (arrowColor and 0x00FFFFFF) or (if (isSelected) 0x24000000 else 0x12000000)

            for (cell in listOf(arrow.startNumber, arrow.endNumber)) {
                val prevCount = cellRingCounts[cell.id] ?: 0
                cellRingCounts[cell.id] = prevCount + 1
                val basePad = (cell.bounds.height * 0.16f).coerceIn(2f, 4.5f)
                val pad = basePad + prevCount * 4.5f
                val corner = (cell.bounds.height * 0.3f).coerceIn(4f, 10f)
                canvas.drawRoundRect(
                    cell.bounds.left - pad,
                    cell.bounds.top - pad,
                    cell.bounds.right + pad,
                    cell.bounds.bottom + pad,
                    corner,
                    corner,
                    arrowBoxFillPaint
                )
                canvas.drawRoundRect(
                    cell.bounds.left - pad,
                    cell.bounds.top - pad,
                    cell.bounds.right + pad,
                    cell.bounds.bottom + pad,
                    corner,
                    corner,
                    arrowBoxBorderPaint
                )
            }
        }

        // Draw finalized arrows
        for (arrow in arrows) {
            val isSelected = arrow.id == selectedArrowId
            drawArrow(
                canvas = canvas,
                start = arrow.startPoint,
                control = arrow.controlPoint,
                end = arrow.endPoint,
                isArc = arrow.isArc,
                color = arrow.colorHex.toInt(),
                strokeWidth = if (isSelected) arrowStrokeWidthPx * 1.4f else arrowStrokeWidthPx
            )

            if (showResults) {
                if (isSelected && hypot(arrow.labelOffset.x, arrow.labelOffset.y) > 48f) {
                    val anchor = SubtractionEngine.getArrowLabelAnchor(
                        arrow.startPoint,
                        arrow.controlPoint,
                        arrow.endPoint,
                        arrow.isArc
                    )
                    connectorPaint.color = (arrow.colorHex.toInt() and 0x00FFFFFF) or 0xB8000000.toInt()
                    canvas.drawLine(
                        anchor.x,
                        anchor.y,
                        anchor.x + arrow.labelOffset.x,
                        anchor.y + arrow.labelOffset.y,
                        connectorPaint
                    )
                }
                drawResultLabel(canvas, arrow, isSelected)
            }
        }

        // Draw active drag preview
        val activeDrawColor = SubtractionEngine.ARROW_PALETTE[arrows.size % SubtractionEngine.ARROW_PALETTE.size].toInt()
        val start = dragStart
        val current = dragCurrent
        if (start != null && current != null) {
            val sSnap = snappedStart
            val eSnap = snappedEnd
            if (sSnap != null && eSnap != null) {
                val arcLaneCount = arrows.count { it.isArc }
                val effectiveStrike = strikeColumn ?: SubtractionEngine.detectStrikeColumn(recognizedNumbers)
                val geom = SubtractionEngine.computeSmartArrowGeometry(
                    startBounds = sSnap.bounds,
                    endBounds = eSnap.bounds,
                    allNumbers = recognizedNumbers,
                    startId = sSnap.id,
                    endId = eSnap.id,
                    pad = 4f,
                    viewportWidth = width.takeIf { it > 0 }?.toFloat(),
                    sameColLaneIndex = arcLaneCount,
                    strikeColumn = effectiveStrike
                )
                drawArrow(
                    canvas = canvas,
                    start = geom.startPoint,
                    control = geom.controlPoint,
                    end = geom.endPoint,
                    isArc = geom.isArc,
                    color = activeDrawColor,
                    strokeWidth = arrowStrokeWidthPx * 1.15f
                )
                if (sSnap.id != eSnap.id) {
                    val diff = SubtractionEngine.subtract(sSnap.value, eSnap.value)
                    val previewText = SubtractionEngine.formatResult(
                        value = diff,
                        style = outputFormat,
                        includePositivePlus = showPositivePlusSign,
                        isPercentage = sSnap.isPercentage && eSnap.isPercentage
                    )
                    val previewAnchor = SubtractionEngine.getArrowLabelAnchor(
                        geom.startPoint,
                        geom.controlPoint,
                        geom.endPoint,
                        geom.isArc
                    )
                    val previewCalc = ArrowCalculation(
                        id = "preview",
                        startPoint = geom.startPoint,
                        endPoint = geom.endPoint,
                        startNumber = sSnap,
                        endNumber = eSnap,
                        difference = diff,
                        formattedResult = previewText,
                        colorHex = activeDrawColor.toLong(),
                        controlPoint = geom.controlPoint,
                        waypoints = geom.waypoints,
                        isArc = geom.isArc
                    )
                    val resolvedPreview = SubtractionEngine.resolveLabelCollision(
                        candidate = previewCalc,
                        others = arrows,
                        allNumbers = recognizedNumbers,
                        viewportWidth = width.takeIf { it > 0 }?.toFloat(),
                        strikeColumn = effectiveStrike,
                        viewportHeight = height.takeIf { it > 0 }?.toFloat()
                    )
                    drawFloatingLabelPill(
                        canvas = canvas,
                        cx = previewAnchor.x + resolvedPreview.labelOffset.x,
                        cy = previewAnchor.y + resolvedPreview.labelOffset.y,
                        text = previewText,
                        isArc = geom.isArc,
                        bgColor = activeDrawColor,
                        borderColor = Color.WHITE
                    )
                }
            } else {
                val sPt = sSnap?.let { SubtractionEngine.pointOnBoxEdge(it.bounds, current) } ?: start
                val ePt = eSnap?.let { SubtractionEngine.pointOnBoxEdge(it.bounds, start) } ?: current
                val midPt = Point2D((sPt.x + ePt.x) / 2f, (sPt.y + ePt.y) / 2f)
                drawArrow(canvas, sPt, midPt, ePt, isArc = false, color = activeDrawColor, strokeWidth = arrowStrokeWidthPx * 1.15f)
            }
        }

        snapHighlightPaint.color = activeDrawColor
        snappedStart?.let {
            canvas.drawRoundRect(it.bounds.left - 6f, it.bounds.top - 6f, it.bounds.right + 6f, it.bounds.bottom + 6f, 10f, 10f, snapHighlightPaint)
        }
        snappedEnd?.let {
            canvas.drawRoundRect(it.bounds.left - 6f, it.bounds.top - 6f, it.bounds.right + 6f, it.bounds.bottom + 6f, 10f, 10f, snapHighlightPaint)
        }

        // Draw finalized freehand pen strokes
        for (stroke in strokes) {
            drawFreehandStroke(canvas, stroke.points, stroke.colorHex.toInt(), stroke.widthPx)
        }

        // Draw live freehand writing preview using selected Write colour
        if (activeStrokePoints.size >= 2) {
            drawFreehandStroke(canvas, activeStrokePoints, writeColorHex.toInt(), maxOf(4f, arrowStrokeWidthPx * 1.8f))
        }

        // Draw eraser cursor halo while erasing
        if (isDrawingEnabled && toolMode == OverlayToolMode.ERASE) {
            eraserCursor?.let { cur ->
                canvas.drawCircle(cur.x, cur.y, 40f, eraserFillPaint)
                canvas.drawCircle(cur.x, cur.y, 40f, eraserRingPaint)
            }
        }
    }

    private fun drawFreehandStroke(canvas: Canvas, points: List<Point2D>, color: Int, widthPx: Float) {
        if (points.size < 2) return
        writeStrokePaint.color = color
        writeStrokePaint.strokeWidth = widthPx
        val path = Path().apply {
            moveTo(points[0].x, points[0].y)
            for (i in 1 until points.size) {
                lineTo(points[i].x, points[i].y)
            }
        }
        canvas.drawPath(path, writeStrokePaint)
    }

    private fun drawArrow(
        canvas: Canvas,
        start: Point2D,
        control: Point2D,
        end: Point2D,
        isArc: Boolean,
        color: Int,
        strokeWidth: Float
    ) {
        arrowPaint.color = color
        arrowPaint.strokeWidth = strokeWidth
        arrowPaint.strokeJoin = Paint.Join.ROUND
        headPaint.color = color

        val refPt = if (isArc) control else start
        val tanDx = end.x - refPt.x
        val tanDy = end.y - refPt.y
        val tanLen = hypot(tanDx, tanDy).coerceAtLeast(1f)
        val scale = kotlin.math.sqrt((strokeWidth / 3.5f).coerceIn(0.4f, 4f).toDouble())
        val lineTrim = minOf((9f * scale).toFloat(), tanLen * 0.35f)
        val lineEndX = end.x - (tanDx / tanLen) * lineTrim
        val lineEndY = end.y - (tanDy / tanLen) * lineTrim

        val shaftPath = Path().apply {
            moveTo(start.x, start.y)
            if (isArc) {
                quadTo(control.x, control.y, lineEndX, lineEndY)
            } else {
                lineTo(lineEndX, lineEndY)
            }
        }
        canvas.drawPath(shaftPath, arrowPaint)

        val angle = atan2(tanDy.toDouble(), tanDx.toDouble())
        val headLength = (14.0 * scale).coerceIn(7.0, 42.0)
        val headAngle = Math.toRadians(28.0)

        val x1 = (end.x - headLength * cos(angle - headAngle)).toFloat()
        val y1 = (end.y - headLength * sin(angle - headAngle)).toFloat()
        val x2 = (end.x - headLength * cos(angle + headAngle)).toFloat()
        val y2 = (end.y - headLength * sin(angle + headAngle)).toFloat()

        val path = Path().apply {
            moveTo(end.x, end.y)
            lineTo(x1, y1)
            lineTo(x2, y2)
            close()
        }
        canvas.drawPath(path, headPaint)
    }

    private fun drawResultLabel(canvas: Canvas, arrow: ArrowCalculation, isSelected: Boolean) {
        val anchor = SubtractionEngine.getArrowLabelAnchor(
            arrow.startPoint,
            arrow.controlPoint,
            arrow.endPoint,
            arrow.isArc
        )
        drawFloatingLabelPill(
            canvas = canvas,
            cx = anchor.x + arrow.labelOffset.x,
            cy = anchor.y + arrow.labelOffset.y,
            text = arrow.formattedResult,
            isArc = arrow.isArc,
            bgColor = 0xFF0F172A.toInt(),
            borderColor = if (isSelected) Color.WHITE else arrow.colorHex.toInt()
        )
    }

    private fun drawFloatingLabelPill(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        text: String,
        isArc: Boolean,
        bgColor: Int,
        borderColor: Int
    ) {
        val textScale = (resultTextSizeSp / 13f).coerceIn(0.65f, 1.8f)
        labelTextPaint.textSize = (if (isArc) 30f else 36f) * textScale
        val textWidth = labelTextPaint.measureText(text)
        val padX = (if (isArc) 14f else 22f) * textScale
        val halfW = textWidth / 2f + padX
        val halfH = (if (isArc) 21f else 26f) * textScale

        val clampedCx = if (width > 0 && width > halfW * 2f + 12f) {
            cx.coerceIn(halfW + 6f, width - halfW - 6f)
        } else {
            cx
        }
        val clampedCy = if (height > 0 && height > halfH * 2f + 12f) {
            cy.coerceIn(halfH + 6f, height - halfH - 6f)
        } else {
            cy
        }

        val rect = RectF(clampedCx - halfW, clampedCy - halfH, clampedCx + halfW, clampedCy + halfH)

        labelBgPaint.color = bgColor
        labelBorderPaint.color = borderColor
        canvas.drawRoundRect(rect, 10f, 10f, labelBgPaint)
        canvas.drawRoundRect(rect, 10f, 10f, labelBorderPaint)

        val fm = labelTextPaint.fontMetrics
        val baseline = clampedCy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, clampedCx, baseline, labelTextPaint)
        labelTextPaint.textSize = 36f
    }

    private fun findEndpointHandle(x: Float, y: Float): Pair<String, Boolean>? {
        val selected = arrows.firstOrNull { it.id == selectedArrowId } ?: return null
        val startHandle = SubtractionEngine.sampleArrowFromEnd(
            selected.startPoint, selected.controlPoint, selected.endPoint, selected.isArc, fromStart = true, distancePx = 30f
        )
        val endHandle = SubtractionEngine.sampleArrowFromEnd(
            selected.startPoint, selected.controlPoint, selected.endPoint, selected.isArc, fromStart = false, distancePx = 30f
        )

        if (hypot(startHandle.x - x, startHandle.y - y) <= 32f) {
            return selected.id to true
        }
        if (hypot(endHandle.x - x, endHandle.y - y) <= 32f) {
            return selected.id to false
        }
        return null
    }

    private fun findTappedArrow(x: Float, y: Float): ArrowCalculation? {
        return arrows.reversed().firstOrNull { arrow ->
            val anchor = SubtractionEngine.getArrowLabelAnchor(
                arrow.startPoint,
                arrow.controlPoint,
                arrow.endPoint,
                arrow.isArc
            )
            val cx = anchor.x + arrow.labelOffset.x
            val cy = anchor.y + arrow.labelOffset.y
            hypot(cx - x, cy - y) <= 72f
        }
    }

    private fun distToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 0.0001f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    private fun performEraseAt(x: Float, y: Float) {
        val hitArrows = mutableListOf<String>()
        val hitRadiusPx = 40f

        for (arrow in arrows) {
            val anchor = SubtractionEngine.getArrowLabelAnchor(
                arrow.startPoint,
                arrow.controlPoint,
                arrow.endPoint,
                arrow.isArc
            )
            val badgeX = anchor.x + arrow.labelOffset.x
            val badgeY = anchor.y + arrow.labelOffset.y
            if (hypot(badgeX - x, badgeY - y) <= 64f) {
                hitArrows += arrow.id
                continue
            }

            if (arrow.isArc) {
                var prevX = arrow.startPoint.x
                var prevY = arrow.startPoint.y
                var hit = false
                for (i in 1..16) {
                    val t = i / 16f
                    val u = 1f - t
                    val sx = u * u * arrow.startPoint.x + 2f * u * t * arrow.controlPoint.x + t * t * arrow.endPoint.x
                    val sy = u * u * arrow.startPoint.y + 2f * u * t * arrow.controlPoint.y + t * t * arrow.endPoint.y
                    if (distToSegment(x, y, prevX, prevY, sx, sy) <= hitRadiusPx) {
                        hit = true
                        break
                    }
                    prevX = sx
                    prevY = sy
                }
                if (hit) hitArrows += arrow.id
            } else {
                if (distToSegment(x, y, arrow.startPoint.x, arrow.startPoint.y, arrow.endPoint.x, arrow.endPoint.y) <= hitRadiusPx) {
                    hitArrows += arrow.id
                }
            }
        }

        val hitStrokes = mutableListOf<String>()
        for (stroke in strokes) {
            for (i in 1 until stroke.points.size) {
                val p0 = stroke.points[i - 1]
                val p1 = stroke.points[i]
                if (distToSegment(x, y, p0.x, p0.y, p1.x, p1.y) <= hitRadiusPx) {
                    hitStrokes += stroke.id
                    break
                }
            }
        }

        if (hitArrows.isNotEmpty() || hitStrokes.isNotEmpty()) {
            onEraseTargets?.invoke(hitArrows, hitStrokes, !eraseSnapshotPushedThisGesture)
            eraseSnapshotPushedThisGesture = true
        }
    }
}
