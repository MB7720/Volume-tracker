package com.floatcalc.app.domain

import com.floatcalc.app.domain.model.NumberFormatStyle
import com.floatcalc.app.domain.model.ScreenRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class OcrNumberParserTest {

    private val box = ScreenRect(0f, 0f, 100f, 32f)

    @Test
    fun parsesIndianAndInternationalNumbers() {
        val indian = OcrNumberParser.parseToken("12,57,467", box, 0.95f)!!
        assertEquals(BigDecimal("1257467"), indian.value)
        assertEquals(NumberFormatStyle.INDIAN, indian.detectedFormat)

        val intl = OcrNumberParser.parseToken("82,614", box, 0.95f)!!
        assertEquals(BigDecimal("82614"), intl.value)
    }

    @Test
    fun ignoresPercentagesAndParsesCurrencyAndUnicodeNegative() {
        assertNull(OcrNumberParser.parseToken("87.82%", box, 0.94f))
        assertNull(OcrNumberParser.parseToken("100.00%", box, 0.98f))

        val curr = OcrNumberParser.parseToken("₹1,33,824", box, 0.94f)!!
        assertEquals(BigDecimal("133824"), curr.value)
        assertEquals("₹", curr.currencySymbol)

        val neg = OcrNumberParser.parseToken("−8,277", box, 0.92f)!!
        assertEquals(BigDecimal("-8277"), neg.value)
    }

    @Test
    fun flagsLowConfidenceReadings() {
        val low = OcrNumberParser.parseToken("25,876.9", box, 0.55f, minConfidenceThreshold = 0.72f)!!
        assertTrue(low.isLowConfidence)

        val high = OcrNumberParser.parseToken("25,876.9", box, 0.91f, minConfidenceThreshold = 0.72f)!!
        assertFalse(high.isLowConfidence)
    }

    @Test
    fun extractsMultipleNumbersFromTableRowLine() {
        val items = OcrNumberParser.extractAllFromLine("82,614   25,876.9   1,33,824", ScreenRect(0f, 0f, 300f, 30f), 0.95f)
        assertEquals(3, items.size)
        assertEquals(BigDecimal("82614"), items[0].value)
        assertEquals(BigDecimal("25876.9"), items[1].value)
        assertEquals(BigDecimal("133824"), items[2].value)
    }

    @Test
    fun ignoresNonNumericText() {
        assertNotNull(OcrNumberParser.parseToken("0", box, 0.95f))
        assertNull(OcrNumberParser.parseToken("NIFTY CE OI", box, 0.95f))
    }
}
