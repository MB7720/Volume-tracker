package com.floatcalc.app.domain

import com.floatcalc.app.domain.model.NumberFormatStyle
import com.floatcalc.app.domain.model.RecognizedNumber
import com.floatcalc.app.domain.model.ScreenRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class SubtractionEngineTest {

    @Test
    fun testCase1_indianNumbers_negativeDifference() {
        val a = OcrNumberParser.parseToken("82,614", ScreenRect(0f, 0f, 100f, 40f), 0.98f)!!
        val b = OcrNumberParser.parseToken("1,33,824", ScreenRect(200f, 0f, 320f, 40f), 0.98f)!!
        val diff = SubtractionEngine.subtract(a.value, b.value)
        assertEquals(BigDecimal("-51210"), diff)
        assertEquals("-51,210", SubtractionEngine.formatResult(diff, NumberFormatStyle.INDIAN))
    }

    @Test
    fun testCase2_reversedDirection_positiveDifference() {
        val a = OcrNumberParser.parseToken("1,33,824", ScreenRect(200f, 0f, 320f, 40f), 0.98f)!!
        val b = OcrNumberParser.parseToken("82,614", ScreenRect(0f, 0f, 100f, 40f), 0.98f)!!
        val diff = SubtractionEngine.subtract(a.value, b.value)
        assertEquals(BigDecimal("51210"), diff)
        assertEquals("+51,210", SubtractionEngine.formatResult(diff, NumberFormatStyle.INDIAN, includePositivePlus = true))
    }

    @Test
    fun testCase3_largeIndianNumbers() {
        val a = OcrNumberParser.parseToken("12,57,467", ScreenRect(0f, 0f, 120f, 40f), 0.97f)!!
        val b = OcrNumberParser.parseToken("1,39,292", ScreenRect(200f, 0f, 320f, 40f), 0.97f)!!
        val diff = SubtractionEngine.subtract(a.value, b.value)
        assertEquals(BigDecimal("1118175"), diff)
        assertEquals("11,18,175", SubtractionEngine.formatResult(diff, NumberFormatStyle.INDIAN, includePositivePlus = false))
    }

    @Test
    fun testCase4_decimalPrecision() {
        val a = OcrNumberParser.parseToken("25,876.9", ScreenRect(0f, 0f, 100f, 40f), 0.96f)!!
        val b = OcrNumberParser.parseToken("25,848.5", ScreenRect(200f, 0f, 300f, 40f), 0.96f)!!
        val diff = SubtractionEngine.subtract(a.value, b.value)
        assertEquals(BigDecimal("28.4"), diff)
        assertEquals("28.4", SubtractionEngine.formatResult(diff, NumberFormatStyle.INDIAN, includePositivePlus = false))
    }

    @Test
    fun testCase5_negativeMinusPositive() {
        val a = OcrNumberParser.parseToken("-8,277", ScreenRect(0f, 0f, 100f, 40f), 0.96f)!!
        val b = OcrNumberParser.parseToken("3,560", ScreenRect(200f, 0f, 300f, 40f), 0.96f)!!
        val diff = SubtractionEngine.subtract(a.value, b.value)
        assertEquals(BigDecimal("-11837"), diff)
        assertEquals("-11,837", SubtractionEngine.formatResult(diff, NumberFormatStyle.INDIAN))
    }

    @Test
    fun testSnapping_outsideRadiusReturnsNull_andClosestSelected() {
        val n1 = RecognizedNumber("1", "82,614", BigDecimal("82614"), ScreenRect(100f, 100f, 180f, 140f), 0.95f)
        val n2 = RecognizedNumber("2", "1,33,824", BigDecimal("133824"), ScreenRect(220f, 100f, 320f, 140f), 0.95f)

        val hit1 = SubtractionEngine.findNearestNumber(195f, 120f, listOf(n1, n2), snappingRadiusPx = 40f)
        assertEquals("1", hit1?.id)

        val miss = SubtractionEngine.findNearestNumber(600f, 600f, listOf(n1, n2), snappingRadiusPx = 60f)
        assertNull(miss)
    }

    @Test
    fun testOverlappingArrowLabelsRepositionAndEndpointsStayAtBoxEdges() {
        val a = RecognizedNumber("1", "100", BigDecimal("100"), ScreenRect(0f, 0f, 60f, 40f), 0.95f)
        val b = RecognizedNumber("2", "40", BigDecimal("40"), ScreenRect(300f, 0f, 360f, 40f), 0.95f)
        val arrow1 = SubtractionEngine.buildArrowCalculation(a, b, emptyList())
        val arrow2 = SubtractionEngine.buildArrowCalculation(b, a, listOf(arrow1))
        assertTrue(arrow1.startPoint.x > a.bounds.right)
        assertTrue(arrow1.endPoint.x < b.bounds.left)
        assertNotEquals(arrow1.labelOffset, arrow2.labelOffset)
    }

    @Test
    fun testSameColumnRoutesArcOutsideColumnAndCrossColumnDirect() {
        val leftTop = RecognizedNumber("leftTop", "12,049", BigDecimal("12049"), ScreenRect(90f, 40f, 150f, 56f), 0.98f)
        val leftMid = RecognizedNumber("leftMid", "18,420", BigDecimal("18420"), ScreenRect(90f, 82f, 150f, 98f), 0.98f)
        val leftBot = RecognizedNumber("leftBot", "24,110", BigDecimal("24110"), ScreenRect(90f, 124f, 150f, 140f), 0.98f)
        val top = RecognizedNumber("top", "1,83,849", BigDecimal("183849"), ScreenRect(192f, 40f, 262f, 56f), 0.98f)
        val mid = RecognizedNumber("mid", "8,91,652", BigDecimal("891652"), ScreenRect(192f, 82f, 262f, 98f), 0.98f)
        val bot = RecognizedNumber("bot", "12,21,227", BigDecimal("1221227"), ScreenRect(192f, 124f, 262f, 140f), 0.98f)
        val rightMid = RecognizedNumber("rightMid", "3,14,200", BigDecimal("314200"), ScreenRect(292f, 82f, 352f, 98f), 0.98f)
        val rightEdge = RecognizedNumber("rightEdge", "4,90,554", BigDecimal("490554"), ScreenRect(420f, 40f, 490f, 56f), 0.98f)
        val all = listOf(leftTop, leftMid, leftBot, top, mid, bot, rightMid, rightEdge)

        val sameColArrow = SubtractionEngine.buildArrowCalculation(
            startNumber = top,
            endNumber = bot,
            existingArrows = emptyList(),
            allNumbers = all,
            viewportWidth = 600f
        )
        val arcMid = SubtractionEngine.getArrowLabelAnchor(
            sameColArrow.startPoint,
            sameColArrow.controlPoint,
            sameColArrow.endPoint,
            sameColArrow.isArc
        )
        assertTrue(sameColArrow.isArc)
        assertTrue(sameColArrow.controlPoint.x < top.bounds.left)
        assertTrue(arcMid.x < mid.bounds.left)
        assertTrue(arcMid.x >= leftMid.bounds.right)

        val badgeCx = arcMid.x + sameColArrow.labelOffset.x
        val badgeCy = arcMid.y + sameColArrow.labelOffset.y
        val badgeHalfW = maxOf(26f, sameColArrow.formattedResult.length * 3.6f + 10f)
        val badgeHalfH = 11f
        val badgeHidesNeighbor = all.any { n ->
            val ox = maxOf(0f, minOf(badgeCx + badgeHalfW, n.bounds.right) - maxOf(badgeCx - badgeHalfW, n.bounds.left))
            val oy = maxOf(0f, minOf(badgeCy + badgeHalfH, n.bounds.bottom) - maxOf(badgeCy - badgeHalfH, n.bounds.top))
            ox * oy > 0f
        }
        assertFalse(badgeHidesNeighbor)

        val crossColArrow = SubtractionEngine.buildArrowCalculation(
            startNumber = top,
            endNumber = rightEdge,
            existingArrows = listOf(sameColArrow),
            allNumbers = all,
            viewportWidth = 600f
        )
        assertFalse(crossColArrow.isArc)
        assertTrue(crossColArrow.startPoint.x > top.bounds.right)
        assertTrue(crossColArrow.endPoint.x < rightEdge.bounds.left)
    }

    @Test
    fun testOptionChainKeepsArcsInsideAndLabelsNearArrows() {
        val cChg1 = RecognizedNumber("cChg1", "82,614", BigDecimal("82614"), ScreenRect(36f, 44f, 96f, 60f), 0.98f)
        val cChg2 = RecognizedNumber("cChg2", "1,33,824", BigDecimal("133824"), ScreenRect(36f, 124f, 96f, 140f), 0.98f)
        val cOi1 = RecognizedNumber("cOi1", "12,21,227", BigDecimal("1221227"), ScreenRect(124f, 44f, 184f, 60f), 0.98f)
        val cOi2 = RecognizedNumber("cOi2", "14,10,500", BigDecimal("1410500"), ScreenRect(124f, 124f, 184f, 140f), 0.98f)
        val s1 = RecognizedNumber("s1", "22850.0", BigDecimal("22850.0"), ScreenRect(320f, 44f, 380f, 60f), 0.99f)
        val s2 = RecognizedNumber("s2", "22900.0", BigDecimal("22900.0"), ScreenRect(320f, 84f, 380f, 100f), 0.99f)
        val s3 = RecognizedNumber("s3", "22950.0", BigDecimal("22950.0"), ScreenRect(320f, 124f, 380f, 140f), 0.99f)
        val pOi1 = RecognizedNumber("pOi1", "4,90,554", BigDecimal("490554"), ScreenRect(516f, 44f, 576f, 60f), 0.98f)
        val pOi2 = RecognizedNumber("pOi2", "6,83,321", BigDecimal("683321"), ScreenRect(516f, 124f, 576f, 140f), 0.98f)
        val pChg1 = RecognizedNumber("pChg1", "55,100", BigDecimal("55100"), ScreenRect(604f, 44f, 664f, 60f), 0.98f)
        val pChg2 = RecognizedNumber("pChg2", "91,400", BigDecimal("91400"), ScreenRect(604f, 124f, 664f, 140f), 0.98f)
        val all = listOf(cChg1, cChg2, cOi1, cOi2, s1, s2, s3, pOi1, pOi2, pChg1, pChg2)

        val strikeCol = SubtractionEngine.detectStrikeColumn(all)!!
        val callArc = SubtractionEngine.buildArrowCalculation(cChg1, cChg2, emptyList(), allNumbers = all, viewportWidth = 700f, strikeColumn = strikeCol, viewportHeight = 600f)
        val putArc = SubtractionEngine.buildArrowCalculation(pChg1, pChg2, listOf(callArc), allNumbers = all, viewportWidth = 700f, strikeColumn = strikeCol, viewportHeight = 600f)
        val crossArrow = SubtractionEngine.buildArrowCalculation(cOi1, pOi1, listOf(callArc, putArc), allNumbers = all, viewportWidth = 700f, strikeColumn = strikeCol, viewportHeight = 600f)

        assertTrue(callArc.isArc && callArc.controlPoint.x >= 36f)
        assertTrue(putArc.isArc && putArc.controlPoint.x <= 664f)

        val callAnchor = SubtractionEngine.getArrowLabelAnchor(callArc.startPoint, callArc.controlPoint, callArc.endPoint, callArc.isArc)
        val putAnchor = SubtractionEngine.getArrowLabelAnchor(putArc.startPoint, putArc.controlPoint, putArc.endPoint, putArc.isArc)
        val crossAnchor = SubtractionEngine.getArrowLabelAnchor(crossArrow.startPoint, crossArrow.controlPoint, crossArrow.endPoint, crossArrow.isArc)

        val callBadgeX = callAnchor.x + callArc.labelOffset.x
        val putBadgeX = putAnchor.x + putArc.labelOffset.x
        val crossBadgeY = crossAnchor.y + crossArrow.labelOffset.y

        assertTrue(kotlin.math.hypot(callArc.labelOffset.x, callArc.labelOffset.y) <= 65f)
        assertTrue(callBadgeX >= 36f && callBadgeX < 220f)
        assertTrue(kotlin.math.hypot(putArc.labelOffset.x, putArc.labelOffset.y) <= 65f)
        assertTrue(putBadgeX <= 664f && putBadgeX > 480f)
        assertTrue(kotlin.math.hypot(crossArrow.labelOffset.x, crossArrow.labelOffset.y) <= 55f)
        assertTrue(crossBadgeY >= 17f && crossBadgeY <= 580f)
    }

    @Test
    fun testVolumeGainStarsRankingAndIndianFormatting() {
        assertEquals(337052L, OptionChainTracker.parseIndianVolumeInteger("3,37,052"))
        assertNull(OptionChainTracker.parseIndianVolumeInteger("30.98%"))
        assertNull(OptionChainTracker.parseIndianVolumeInteger("73.01"))
        assertTrue(OptionChainTracker.containsSensitiveText("OTP: 482910 Account Bal 45,000"))

        val base = com.floatcalc.app.domain.model.OptionChainSnapshot(
            detected = true,
            rows = listOf(
                com.floatcalc.app.domain.model.OptionChainRowSnapshot(
                    strike = "25900.0",
                    strikeValue = 25900.0,
                    strikeBounds = ScreenRect(320f, 40f, 380f, 58f),
                    call = com.floatcalc.app.domain.model.OptionChainSideMetrics(
                        volume = 10000L,
                        volumeRaw = "10,000",
                        volumeBounds = ScreenRect(220f, 40f, 290f, 58f)
                    ),
                    put = com.floatcalc.app.domain.model.OptionChainSideMetrics(
                        volume = 50000L,
                        volumeRaw = "50,000",
                        volumeBounds = ScreenRect(410f, 40f, 480f, 58f)
                    )
                ),
                com.floatcalc.app.domain.model.OptionChainRowSnapshot(
                    strike = "25950.0",
                    strikeValue = 25950.0,
                    strikeBounds = ScreenRect(320f, 80f, 380f, 98f),
                    call = com.floatcalc.app.domain.model.OptionChainSideMetrics(
                        volume = 20000L,
                        volumeRaw = "20,000",
                        volumeBounds = ScreenRect(220f, 80f, 290f, 98f)
                    ),
                    put = com.floatcalc.app.domain.model.OptionChainSideMetrics(
                        volume = 60000L,
                        volumeRaw = "60,000",
                        volumeBounds = ScreenRect(410f, 80f, 480f, 98f)
                    )
                ),
                com.floatcalc.app.domain.model.OptionChainRowSnapshot(
                    strike = "26000.0",
                    strikeValue = 26000.0,
                    strikeBounds = ScreenRect(320f, 120f, 380f, 138f),
                    call = com.floatcalc.app.domain.model.OptionChainSideMetrics(
                        volume = 30000L,
                        volumeRaw = "30,000",
                        volumeBounds = ScreenRect(220f, 120f, 290f, 138f)
                    ),
                    put = com.floatcalc.app.domain.model.OptionChainSideMetrics(
                        volume = 70000L,
                        volumeRaw = "70,000",
                        volumeBounds = ScreenRect(410f, 120f, 480f, 138f)
                    )
                ),
                com.floatcalc.app.domain.model.OptionChainRowSnapshot(
                    strike = "26050.0",
                    strikeValue = 26050.0,
                    strikeBounds = ScreenRect(320f, 160f, 380f, 178f),
                    call = com.floatcalc.app.domain.model.OptionChainSideMetrics(
                        volume = 40000L,
                        volumeRaw = "40,000",
                        volumeBounds = ScreenRect(220f, 160f, 290f, 178f)
                    ),
                    put = com.floatcalc.app.domain.model.OptionChainSideMetrics(
                        volume = 80000L,
                        volumeRaw = "80,000",
                        volumeBounds = ScreenRect(410f, 160f, 480f, 178f)
                    )
                )
            )
        )

        val tick2 = base.copy(
            rows = listOf(
                base.rows[0].copy(
                    call = base.rows[0].call.copy(volume = 15000L), // +5000 -> ***
                    put = base.rows[0].put.copy(volume = 50200L)    // +200 -> none
                ),
                base.rows[1].copy(
                    call = base.rows[1].call.copy(volume = 21000L), // +1000 -> *
                    put = base.rows[1].put.copy(volume = 64000L)    // +4000 -> ***
                ),
                base.rows[2].copy(
                    call = base.rows[2].call.copy(volume = 33000L), // +3000 -> **
                    put = base.rows[2].put.copy(volume = 74000L)    // +4000 -> *** (tie)
                ),
                base.rows[3].copy(
                    call = base.rows[3].call.copy(volume = 40400L), // +400 -> none
                    put = base.rows[3].put.copy(volume = 81500L)    // +1500 -> **
                )
            )
        )

        val res1 = OptionChainTracker.computeVolumeGainTick(OptionChainTracker.State(), base, "2026-12-10")
        val res2 = OptionChainTracker.computeVolumeGainTick(res1.nextState, tick2, "2026-12-10")

        val map = res2.badges.associate { it.key to it.starText }
        assertEquals("***", map["CE:25900.0"])
        assertEquals("**", map["CE:26000.0"])
        assertEquals("*", map["CE:25950.0"])
        assertNull(map["CE:26050.0"])
        assertEquals("***", map["PE:25950.0"])
        assertEquals("***", map["PE:26000.0"])
        assertEquals("**", map["PE:26050.0"])

        assertEquals(
            com.floatcalc.app.domain.model.RecognitionStatusState.OPTION_CHAIN_NOT_VISIBLE,
            OptionChainTracker.evaluateStatus(ocrActive = true, detected = false, autoPausedNotVisible = true)
        )
        assertEquals(
            com.floatcalc.app.domain.model.RecognitionStatusState.RECOGNITION_ON,
            OptionChainTracker.evaluateStatus(ocrActive = true, detected = true, autoPausedNotVisible = false)
        )
    }
}
