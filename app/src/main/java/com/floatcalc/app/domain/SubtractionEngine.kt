package com.floatcalc.app.domain

import com.floatcalc.app.domain.model.ArrowCalculation
import com.floatcalc.app.domain.model.NumberFormatStyle
import com.floatcalc.app.domain.model.Point2D
import com.floatcalc.app.domain.model.RecognizedNumber
import com.floatcalc.app.domain.model.ScreenRect
import com.floatcalc.app.domain.model.StrikeColumnBounds
import java.math.BigDecimal
import java.util.UUID

object SubtractionEngine {

    val ARROW_PALETTE = listOf(
        0xFF2563EB, // Cobalt Blue
        0xFF059669, // Emerald
        0xFFD97706, // Amber
        0xFFDC2626, // Crimson
        0xFF7C3AED, // Violet
        0xFF0891B2  // Cyan-Teal
    )

    /**
     * Exact directional subtraction: Start (A) - End (B).
     * Never reverses direction automatically.
     */
    fun subtract(a: BigDecimal, b: BigDecimal): BigDecimal {
        return a.subtract(b).stripTrailingZeros().let {
            if (it.scale() < 0) it.setScale(0) else it
        }
    }

    fun formatResult(
        value: BigDecimal,
        style: NumberFormatStyle = NumberFormatStyle.INDIAN,
        includePositivePlus: Boolean = true,
        isPercentage: Boolean = false
    ): String {
        val sign = when {
            value.compareTo(BigDecimal.ZERO) < 0 -> "-"
            value.compareTo(BigDecimal.ZERO) > 0 && includePositivePlus -> "+"
            else -> ""
        }
        val absPlain = value.abs().stripTrailingZeros().toPlainString()
        val parts = absPlain.split(".")
        val intPart = parts[0]
        val decPart = if (parts.size > 1) ".${parts[1]}" else ""

        val groupedInt = when (style) {
            NumberFormatStyle.INDIAN -> formatIndianGrouping(intPart)
            NumberFormatStyle.INTERNATIONAL -> formatInternationalGrouping(intPart)
        }
        val suffix = if (isPercentage) "%" else ""
        return "$sign$groupedInt$decPart$suffix"
    }

    private fun formatIndianGrouping(digits: String): String {
        if (digits.length <= 3) return digits
        val lastThree = digits.takeLast(3)
        val prefix = digits.dropLast(3)
        val groupedPrefix = prefix.reversed().chunked(2).joinToString(",").reversed()
        return "$groupedPrefix,$lastThree"
    }

    private fun formatInternationalGrouping(digits: String): String {
        if (digits.length <= 3) return digits
        return digits.reversed().chunked(3).joinToString(",").reversed()
    }

    /**
     * Computes the point on the outer padded border of [bounds] along the ray toward [targetPt],
     * so arrow tails and arrowheads touch the box edge without overlapping or hiding digits inside.
     */
    fun pointOnBoxEdge(bounds: ScreenRect, targetPt: Point2D, pad: Float = 4f): Point2D {
        val cx = bounds.centerX
        val cy = bounds.centerY
        val dx = targetPt.x - cx
        val dy = targetPt.y - cy
        if (dx == 0f && dy == 0f) return Point2D(cx, cy)

        val hw = bounds.width / 2f + pad
        val hh = bounds.height / 2f + pad
        val tx = if (dx != 0f) hw / kotlin.math.abs(dx) else Float.POSITIVE_INFINITY
        val ty = if (dy != 0f) hh / kotlin.math.abs(dy) else Float.POSITIVE_INFINITY
        val t = minOf(tx, ty)

        return Point2D(cx + dx * t, cy + dy * t)
    }

    fun computeEdgeEndpoints(
        startBounds: ScreenRect,
        endBounds: ScreenRect,
        pad: Float = 4f
    ): Pair<Point2D, Point2D> {
        val startCenter = Point2D(startBounds.centerX, startBounds.centerY)
        val endCenter = Point2D(endBounds.centerX, endBounds.centerY)
        val startPoint = pointOnBoxEdge(startBounds, endCenter, pad)
        val endPoint = pointOnBoxEdge(endBounds, startCenter, pad)
        return startPoint to endPoint
    }

    data class SmartArrowGeometry(
        val startPoint: Point2D,
        val endPoint: Point2D,
        val controlPoint: Point2D,
        val waypoints: List<Point2D>,
        val isArc: Boolean
    )

    fun quadBezierPoint(p0: Point2D, c: Point2D, p1: Point2D, t: Float): Point2D {
        val u = 1f - t
        return Point2D(
            x = u * u * p0.x + 2f * u * t * c.x + t * t * p1.x,
            y = u * u * p0.y + 2f * u * t * c.y + t * t * p1.y
        )
    }

    fun getArrowLabelAnchor(
        startPoint: Point2D,
        controlPoint: Point2D,
        endPoint: Point2D,
        isArc: Boolean
    ): Point2D {
        if (isArc) {
            return quadBezierPoint(startPoint, controlPoint, endPoint, 0.5f)
        }
        return Point2D((startPoint.x + endPoint.x) / 2f, (startPoint.y + endPoint.y) / 2f)
    }

    fun sampleArrowFromEnd(
        startPoint: Point2D,
        controlPoint: Point2D,
        endPoint: Point2D,
        isArc: Boolean,
        fromStart: Boolean,
        distancePx: Float
    ): Point2D {
        val approxLen = if (isArc) {
            (kotlin.math.hypot(controlPoint.x - startPoint.x, controlPoint.y - startPoint.y) +
                kotlin.math.hypot(endPoint.x - controlPoint.x, endPoint.y - controlPoint.y) +
                kotlin.math.hypot(endPoint.x - startPoint.x, endPoint.y - startPoint.y)) / 2f
        } else {
            kotlin.math.hypot(endPoint.x - startPoint.x, endPoint.y - startPoint.y)
        }.coerceAtLeast(1f)

        val tDist = minOf(0.42f, distancePx / approxLen)
        val t = if (fromStart) tDist else 1f - tDist

        return if (isArc) {
            quadBezierPoint(startPoint, controlPoint, endPoint, t)
        } else {
            Point2D(
                x = startPoint.x + (endPoint.x - startPoint.x) * t,
                y = startPoint.y + (endPoint.y - startPoint.y) * t
            )
        }
    }

    /**
     * Detects the central Strike Price column of an Option Chain (using an explicit STRIKE header
     * when scanned, or by clustering stacked central vertical numbers flanked by Call/Put columns).
     * Isolates the dense table pane so split-screen neighbor apps (launcher, charts, chat) never
     * skew table bounds or center alignment.
     */
    fun detectStrikeColumn(
        allNumbers: List<RecognizedNumber>,
        explicitStrikeHeader: ScreenRect? = null
    ): StrikeColumnBounds? {
        if (allNumbers.isEmpty()) return null

        val avgW = (allNumbers.sumOf { it.bounds.width.toDouble() } / allNumbers.size).toFloat().coerceAtLeast(12f)
        val colTolerance = maxOf(14f, avgW * 0.7f)
        data class ColCluster(var left: Float, var right: Float, var centerSum: Float, var count: Int)
        val clusters = mutableListOf<ColCluster>()

        for (n in allNumbers) {
            val cx = n.bounds.centerX
            var matched: ColCluster? = null
            var bestDist = Float.POSITIVE_INFINITY
            for (c in clusters) {
                val d = kotlin.math.abs(cx - c.centerSum / c.count)
                if (d <= colTolerance && d < bestDist) {
                    bestDist = d
                    matched = c
                }
            }
            if (matched != null) {
                matched.left = minOf(matched.left, n.bounds.left)
                matched.right = maxOf(matched.right, n.bounds.right)
                matched.centerSum += cx
                matched.count += 1
            } else {
                clusters += ColCluster(n.bounds.left, n.bounds.right, cx, 1)
            }
        }

        // Ignore scattered single-token numbers (status bar clocks, split-screen icons, wallpapers)
        // when at least 3 multi-row columns exist, then group into contiguous horizontal table panes.
        val multiRowClusters = clusters.filter { it.count >= 2 }
        val activeClusters = (if (multiRowClusters.size >= 3) multiRowClusters else clusters)
            .sortedBy { it.left }
        if (activeClusters.isEmpty()) return null

        val paneGapThreshold = maxOf(180f, avgW * 5f)
        val panes = mutableListOf<MutableList<ColCluster>>()
        for (c in activeClusters) {
            val currentPane = panes.lastOrNull()
            if (currentPane == null || c.left - currentPane.last().right > paneGapThreshold) {
                panes += mutableListOf(c)
            } else {
                currentPane += c
            }
        }

        val chosenPane = if (explicitStrikeHeader != null) {
            panes.firstOrNull { pane ->
                explicitStrikeHeader.right >= pane.minOf { it.left } - paneGapThreshold * 0.4f &&
                    explicitStrikeHeader.left <= pane.maxOf { it.right } + paneGapThreshold * 0.4f
            } ?: panes.maxByOrNull { p -> p.sumOf { it.count } }
        } else {
            panes.maxByOrNull { p -> p.sumOf { it.count } }
        } ?: return null

        val paneLeft = chosenPane.minOf { it.left }
        val paneRight = chosenPane.maxOf { it.right }
        val paneNumbers = allNumbers.filter {
            it.bounds.right >= paneLeft - 6f && it.bounds.left <= paneRight + 6f
        }
        if (paneNumbers.isEmpty()) return null

        val tableLeft = paneNumbers.minOf { it.bounds.left }
        val tableRight = paneNumbers.maxOf { it.bounds.right }
        val tableWidth = tableRight - tableLeft
        val tableMidX = (tableLeft + tableRight) / 2f

        if (explicitStrikeHeader != null) {
            val pad = maxOf(8f, avgW * 0.25f)
            val matching = paneNumbers.filter { n ->
                n.bounds.right >= explicitStrikeHeader.left - pad &&
                    n.bounds.left <= explicitStrikeHeader.right + pad
            }
            val left = if (matching.isNotEmpty()) matching.minOf { it.bounds.left } else explicitStrikeHeader.left
            val right = if (matching.isNotEmpty()) matching.maxOf { it.bounds.right } else explicitStrikeHeader.right
            val hasLeft = paneNumbers.any { it.bounds.right < left - 4f }
            val hasRight = paneNumbers.any { it.bounds.left > right + 4f }
            if (hasLeft && hasRight) {
                return StrikeColumnBounds(
                    left = left,
                    right = right,
                    centerX = (left + right) / 2f,
                    tableLeft = tableLeft,
                    tableRight = tableRight
                )
            }
        }

        if (paneNumbers.size < 5 || tableWidth <= 0f) return null

        val maxCenterOffset = maxOf(36f, tableWidth * 0.14f)
        var bestCluster: ColCluster? = null
        var bestCenterDist = Float.POSITIVE_INFINITY
        for (c in chosenPane) {
            if (c.count < 3) continue
            val cx = c.centerSum / c.count
            val dist = kotlin.math.abs(cx - tableMidX)
            if (dist > maxCenterOffset) continue
            val hasLeft = paneNumbers.any { it.bounds.right < c.left - 4f }
            val hasRight = paneNumbers.any { it.bounds.left > c.right + 4f }
            if (!hasLeft || !hasRight) continue
            if (dist < bestCenterDist) {
                bestCenterDist = dist
                bestCluster = c
            }
        }

        val hit = bestCluster ?: return null
        return StrikeColumnBounds(
            left = hit.left,
            right = hit.right,
            centerX = (hit.left + hit.right) / 2f,
            tableLeft = tableLeft,
            tableRight = tableRight
        )
    }

    /**
     * Computes outer-edge arrow geometry:
     * - Same-column numbers (Call-to-Call or Put-to-Put stacked vertically) are connected with a
     *   smooth curved ARC staying inside the Option Chain whenever possible and capped to adjacent
     *   column clearance so middle & neighbor digits stay visible.
     * - Cross-column numbers connect with a direct straight line from outer box edge to outer box edge.
     */
    fun computeSmartArrowGeometry(
        startBounds: ScreenRect,
        endBounds: ScreenRect,
        allNumbers: List<RecognizedNumber> = emptyList(),
        startId: String? = null,
        endId: String? = null,
        pad: Float = 4f,
        viewportWidth: Float? = null,
        sameColLaneIndex: Int = 0,
        strikeColumn: StrikeColumnBounds? = detectStrikeColumn(allNumbers)
    ): SmartArrowGeometry {
        val startCenter = Point2D(startBounds.centerX, startBounds.centerY)
        val endCenter = Point2D(endBounds.centerX, endBounds.centerY)
        val (straightStart, straightEnd) = computeEdgeEndpoints(startBounds, endBounds, pad)
        val straightControl = Point2D(
            (straightStart.x + straightEnd.x) / 2f,
            (straightStart.y + straightEnd.y) / 2f
        )

        val dx = endCenter.x - startCenter.x
        val dy = endCenter.y - startCenter.y
        val wMax = maxOf(startBounds.width, endBounds.width)
        val hMax = maxOf(startBounds.height, endBounds.height)
        val horizontalOverlap = minOf(startBounds.right, endBounds.right) - maxOf(startBounds.left, endBounds.left)

        val isSameColumn = (kotlin.math.abs(dx) < maxOf(wMax * 0.85f, 24f) || horizontalOverlap > 0f) &&
            kotlin.math.abs(dy) > maxOf(hMax * 0.5f, 8f)

        if (!isSameColumn) {
            return SmartArrowGeometry(
                startPoint = straightStart,
                endPoint = straightEnd,
                controlPoint = straightControl,
                waypoints = listOf(straightStart, straightEnd),
                isArc = false
            )
        }

        val relevantBoxes = if (allNumbers.isNotEmpty()) allNumbers.map { it.bounds } else listOf(startBounds, endBounds)
        val minTableLeft = (relevantBoxes.minOf { it.left }).coerceAtMost(minOf(startBounds.left, endBounds.left))
        val maxTableRight = (relevantBoxes.maxOf { it.right }).coerceAtLeast(maxOf(startBounds.right, endBounds.right))
        val tableMidX = (minTableLeft + maxTableRight) / 2f

        val avgX = (startCenter.x + endCenter.x) / 2f
        val defaultLeft = avgX < tableMidX

        val spanTop = minOf(startBounds.top, endBounds.top) - 10f
        val spanBottom = maxOf(startBounds.bottom, endBounds.bottom) + 10f
        val colLeft = minOf(startBounds.left, endBounds.left)
        val colRight = maxOf(startBounds.right, endBounds.right)

        val spanNeighbors = allNumbers.filter { n ->
            n.id != startId &&
                n.id != endId &&
                n.bounds.bottom >= spanTop &&
                n.bounds.top <= spanBottom
        }
        val leftNeighbors = spanNeighbors.filter { it.bounds.right <= colLeft + 4f }
        val rightNeighbors = spanNeighbors.filter { it.bounds.left >= colRight - 4f }

        val hasLeftNeighbor = leftNeighbors.isNotEmpty()
        val hasRightNeighbor = rightNeighbors.isNotEmpty()

        val leftEdgeStart = colLeft - pad
        val rightEdgeStart = colRight + pad

        val leftGap = if (hasLeftNeighbor) {
            maxOf(8f, leftEdgeStart - leftNeighbors.maxOf { it.bounds.right })
        } else {
            maxOf(16f, leftEdgeStart - 8f)
        }
        val rightGap = if (hasRightNeighbor) {
            maxOf(8f, rightNeighbors.minOf { it.bounds.left } - rightEdgeStart)
        } else {
            maxOf(16f, (viewportWidth ?: (rightEdgeStart + 80f)) - rightEdgeStart - 8f)
        }

        val routeLeft = if (strikeColumn != null) {
            when {
                !hasLeftNeighbor && hasRightNeighbor && rightGap >= 14f -> false
                hasLeftNeighbor && !hasRightNeighbor && leftGap >= 14f -> true
                avgX < strikeColumn.centerX -> leftGap > rightGap + 18f && hasLeftNeighbor
                else -> !(rightGap > leftGap + 18f && hasRightNeighbor)
            }
        } else {
            when {
                !hasLeftNeighbor && hasRightNeighbor -> true
                hasLeftNeighbor && !hasRightNeighbor && rightGap >= 36f -> false
                defaultLeft -> rightGap <= leftGap + 24f
                else -> leftGap > rightGap + 24f
            }
        }

        val p0 = if (routeLeft) Point2D(startBounds.left - pad, startCenter.y) else Point2D(startBounds.right + pad, startCenter.y)
        val p1 = if (routeLeft) Point2D(endBounds.left - pad, endCenter.y) else Point2D(endBounds.right + pad, endCenter.y)

        val chosenGap = if (routeLeft) leftGap else rightGap
        val hasNeighborOnSide = if (routeLeft) hasLeftNeighbor else hasRightNeighbor

        val laneBow = (sameColLaneIndex % 4) * 10f
        val desiredBow = (kotlin.math.abs(dy) * 0.34f).coerceIn(24f, 56f) + laneBow
        // On a quadratic Bezier from p0 to p1, peak horizontal reach at t=0.5 is 0.5 * bow.
        // Cap bow so peak reach stays strictly inside the gap before the nearest adjacent column.
        val maxSafeBow = if (hasNeighborOnSide) {
            maxOf(18f, (chosenGap - 4f) * 2f)
        } else {
            maxOf(24f, (chosenGap - 4f) * 2f)
        }
        val bow = minOf(desiredBow, maxSafeBow)

        val cx = if (routeLeft) {
            maxOf(8f, minOf(p0.x, p1.x) - bow)
        } else {
            minOf((viewportWidth ?: (maxOf(p0.x, p1.x) + bow + 16f)) - 8f, maxOf(p0.x, p1.x) + bow)
        }
        val cy = (p0.y + p1.y) / 2f

        return SmartArrowGeometry(
            startPoint = p0,
            endPoint = p1,
            controlPoint = Point2D(cx, cy),
            waypoints = listOf(p0, p1),
            isArc = true
        )
    }

    /**
     * Finds the closest valid RecognizedNumber within snappingRadiusPx of (x, y).
     * Prefers direct hit inside bounding box, then minimum Euclidean distance to box edges.
     */
    fun findNearestNumber(
        x: Float,
        y: Float,
        candidates: List<RecognizedNumber>,
        snappingRadiusPx: Float
    ): RecognizedNumber? {
        if (candidates.isEmpty()) return null

        val insideHits = candidates.filter { it.bounds.contains(x, y, padding = 0f) }
        if (insideHits.isNotEmpty()) {
            return insideHits.minByOrNull {
                kotlin.math.hypot(it.bounds.centerX - x, it.bounds.centerY - y)
            }
        }

        return candidates
            .map { it to it.bounds.distanceToPoint(x, y) }
            .filter { it.second <= snappingRadiusPx }
            .minByOrNull { it.second }
            ?.first
    }

    /**
     * Cell-locked matching for live tracking on dense multi-column market tables (e.g. 21-column LTP screens).
     * Keeps each tracked endpoint locked inside its cell row/column so momentary OCR jitter never
     * jumps into an adjacent column or stacked sub-line.
     */
    fun findTrackedCellNumber(
        previous: RecognizedNumber,
        candidates: List<RecognizedNumber>,
        maxDriftPx: Float = 26f
    ): RecognizedNumber? {
        if (candidates.isEmpty()) return null
        val prevCx = previous.bounds.centerX
        val prevCy = previous.bounds.centerY
        val prevW = previous.bounds.width.coerceAtLeast(1f)
        val prevH = previous.bounds.height.coerceAtLeast(1f)

        val maxDy = minOf(maxDriftPx, maxOf(prevH * 0.55f, 8f))
        val padX = minOf(8f, prevW * 0.25f)
        val maxDx = minOf(maxDriftPx, maxOf(prevW * 0.6f, 14f))

        var best: RecognizedNumber? = null
        var bestDist = Float.POSITIVE_INFINITY

        for (c in candidates) {
            val dy = kotlin.math.abs(c.bounds.centerY - prevCy)
            if (dy > maxDy) continue
            val overlapsX = c.bounds.right >= previous.bounds.left - padX &&
                c.bounds.left <= previous.bounds.right + padX
            val dx = kotlin.math.abs(c.bounds.centerX - prevCx)
            if (!overlapsX || dx > maxDx) continue

            val dist = kotlin.math.hypot(dx, dy * 1.5f)
            if (dist < bestDist) {
                bestDist = dist
                best = c
            }
        }
        return best
    }

    fun buildArrowCalculation(
        startNumber: RecognizedNumber,
        endNumber: RecognizedNumber,
        existingArrows: List<ArrowCalculation>,
        outputFormat: NumberFormatStyle = NumberFormatStyle.INDIAN,
        includePositivePlus: Boolean = true,
        liveTracking: Boolean = false,
        allNumbers: List<RecognizedNumber> = emptyList(),
        viewportWidth: Float? = null,
        strikeColumn: StrikeColumnBounds? = detectStrikeColumn(allNumbers),
        overrideColorHex: Long? = null,
        viewportHeight: Float? = null
    ): ArrowCalculation {
        val diff = subtract(startNumber.value, endNumber.value)
        val isPct = startNumber.isPercentage && endNumber.isPercentage
        val formatted = formatResult(
            value = diff,
            style = outputFormat,
            includePositivePlus = includePositivePlus,
            isPercentage = isPct
        )
        val color = overrideColorHex ?: ARROW_PALETTE[existingArrows.size % ARROW_PALETTE.size]
        val arcLaneCount = existingArrows.count { it.isArc }
        val geom = computeSmartArrowGeometry(
            startBounds = startNumber.bounds,
            endBounds = endNumber.bounds,
            allNumbers = allNumbers,
            startId = startNumber.id,
            endId = endNumber.id,
            pad = 4f,
            viewportWidth = viewportWidth,
            sameColLaneIndex = arcLaneCount,
            strikeColumn = strikeColumn
        )

        val base = ArrowCalculation(
            id = UUID.randomUUID().toString(),
            startPoint = geom.startPoint,
            endPoint = geom.endPoint,
            startNumber = startNumber,
            endNumber = endNumber,
            difference = diff,
            formattedResult = formatted,
            colorHex = color,
            controlPoint = geom.controlPoint,
            waypoints = geom.waypoints,
            isArc = geom.isArc,
            liveTrackingEnabled = liveTracking
        )
        return resolveLabelCollision(base, existingArrows, allNumbers, viewportWidth, strikeColumn, viewportHeight)
    }

    private fun rectOverlapArea(a: ScreenRect, b: ScreenRect): Float {
        val ox = maxOf(0f, minOf(a.right, b.right) - maxOf(a.left, b.left))
        val oy = maxOf(0f, minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))
        return ox * oy
    }

    /**
     * Places the subtracted result label directly on or beside its own arrow (straight or arc),
     * avoiding recognized numbers and existing arrow labels while staying inside table/screen bounds.
     */
    fun resolveLabelCollision(
        candidate: ArrowCalculation,
        others: List<ArrowCalculation>,
        allNumbers: List<RecognizedNumber> = emptyList(),
        viewportWidth: Float? = null,
        strikeColumn: StrikeColumnBounds? = detectStrikeColumn(allNumbers),
        viewportHeight: Float? = null
    ): ArrowCalculation {
        val anchor = getArrowLabelAnchor(
            candidate.startPoint,
            candidate.controlPoint,
            candidate.endPoint,
            candidate.isArc
        )

        val boxScale = (maxOf(candidate.startNumber.bounds.height, candidate.endNumber.bounds.height) / 28f)
            .coerceIn(1f, 2.0f)
        val charLen = candidate.formattedResult.length.coerceAtLeast(6)
        val halfW = maxOf(26f, charLen * 3.6f + 10f) * boxScale
        val halfH = (if (candidate.isArc) 11f else 13f) * boxScale

        val keepInsideStrikeTable = strikeColumn != null &&
            (strikeColumn.tableRight - strikeColumn.tableLeft) >= halfW * 2f + 8f &&
            minOf(candidate.startPoint.x, candidate.endPoint.x) >= strikeColumn.tableLeft - 12f &&
            maxOf(candidate.startPoint.x, candidate.endPoint.x) <= strikeColumn.tableRight + 12f

        fun clampX(rawCx: Float): Float {
            var cx = rawCx
            if (keepInsideStrikeTable && strikeColumn != null) {
                val minTableX = strikeColumn.tableLeft + halfW + 2f
                val maxTableX = strikeColumn.tableRight - halfW - 2f
                if (minTableX <= maxTableX) {
                    cx = cx.coerceIn(minTableX, maxTableX)
                }
            }
            if (viewportWidth != null && viewportWidth > halfW * 2f + 8f) {
                cx = cx.coerceIn(halfW + 4f, viewportWidth - halfW - 4f)
            }
            return cx
        }

        fun clampY(rawCy: Float): Float {
            val minSafeY = halfH + 4f
            return if (viewportHeight != null && viewportHeight > minSafeY + halfH + 4f) {
                rawCy.coerceIn(minSafeY, viewportHeight - halfH - 4f)
            } else {
                maxOf(minSafeY, rawCy)
            }
        }

        fun countLabelCollisions(cx: Float, cy: Float): Float {
            var count = 0f
            for (other in others) {
                val oMid = getArrowLabelAnchor(
                    other.startPoint,
                    other.controlPoint,
                    other.endPoint,
                    other.isArc
                )
                val omx = oMid.x + other.labelOffset.x
                val omy = oMid.y + other.labelOffset.y
                if (kotlin.math.abs(cx - omx) < halfW * 1.9f && kotlin.math.abs(cy - omy) < halfH * 2.2f) {
                    count += 1f
                }
            }
            return count
        }

        if (!candidate.isArc) {
            val dx = candidate.endPoint.x - candidate.startPoint.x
            val dy = candidate.endPoint.y - candidate.startPoint.y
            val len = kotlin.math.hypot(dx, dy).coerceAtLeast(1f)
            val ux = dx / len
            val uy = dy / len
            val nx = -uy
            val ny = ux

            val tSamples = floatArrayOf(0.5f, 0.42f, 0.58f, 0.34f, 0.66f)
            val perpShifts = floatArrayOf(
                0f, 18f * boxScale, -18f * boxScale,
                28f * boxScale, -28f * boxScale,
                40f * boxScale, -40f * boxScale
            )

            var bestOffset = Point2D(0f, 0f)
            var bestScore = Float.POSITIVE_INFINITY

            for (t in tSamples) {
                val bx = candidate.startPoint.x + dx * t
                val by = candidate.startPoint.y + dy * t
                for (perp in perpShifts) {
                    val cx = clampX(bx + nx * perp)
                    val cy = clampY(by + ny * perp)
                    val box = ScreenRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)

                    var numOverlap = 0f
                    for (num in allNumbers) {
                        numOverlap += rectOverlapArea(box, num.bounds)
                    }

                    val labelCollision = countLabelCollisions(cx, cy)
                    val distPenalty = kotlin.math.hypot(cx - anchor.x, cy - anchor.y) * 1.1f +
                        kotlin.math.abs(perp) * 1.2f +
                        kotlin.math.abs(t - 0.5f) * 40f
                    val score = labelCollision * 1_000_000f + numOverlap * 35f + distPenalty

                    if (score < bestScore) {
                        bestScore = score
                        bestOffset = Point2D(cx - anchor.x, cy - anchor.y)
                        if (labelCollision == 0f && numOverlap == 0f && t == 0.5f && perp == 0f) {
                            return candidate.copy(labelOffset = bestOffset)
                        }
                    }
                }
            }
            return candidate.copy(labelOffset = bestOffset)
        }

        val outerDir = if (candidate.controlPoint.x <= (candidate.startPoint.x + candidate.endPoint.x) / 2f) -1f else 1f
        val tSamples = floatArrayOf(0.5f, 0.38f, 0.62f, 0.28f, 0.72f, 0.18f, 0.82f)
        val dyShifts = floatArrayOf(0f, -14f * boxScale, 14f * boxScale, -22f * boxScale, 22f * boxScale, -32f * boxScale, 32f * boxScale)
        val dxShifts = floatArrayOf(0f, outerDir * 14f * boxScale, -outerDir * 14f * boxScale, outerDir * 28f * boxScale, -outerDir * 28f * boxScale)

        var bestOffset = Point2D(0f, 0f)
        var bestScore = Float.POSITIVE_INFINITY

        for (t in tSamples) {
            val pt = quadBezierPoint(candidate.startPoint, candidate.controlPoint, candidate.endPoint, t)
            for (dy in dyShifts) {
                for (dx in dxShifts) {
                    val cx = clampX(pt.x + dx)
                    val cy = clampY(pt.y + dy)
                    val box = ScreenRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)

                    var numOverlap = 0f
                    for (num in allNumbers) {
                        numOverlap += rectOverlapArea(box, num.bounds)
                    }

                    val labelCollision = countLabelCollisions(cx, cy)
                    val distPenalty = kotlin.math.hypot(cx - anchor.x, cy - anchor.y) * 0.4f
                    val score = labelCollision * 1_000_000f + numOverlap * 120f + distPenalty

                    if (score < bestScore) {
                        bestScore = score
                        bestOffset = Point2D(cx - anchor.x, cy - anchor.y)
                        if (numOverlap == 0f && labelCollision == 0f && t == 0.5f && dy == 0f && dx == 0f) {
                            return candidate.copy(labelOffset = bestOffset)
                        }
                    }
                }
            }
        }

        return candidate.copy(labelOffset = bestOffset)
    }
}
