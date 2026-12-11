package com.floatcalc.app.domain

import com.floatcalc.app.domain.model.NumberFormatStyle
import com.floatcalc.app.domain.model.RecognizedNumber
import com.floatcalc.app.domain.model.ScreenRect
import java.math.BigDecimal
import java.util.UUID

object OcrNumberParser {

    private val CURRENCY_CHARS = setOf('₹', '$', '€', '£', '¥')
    private val CANDIDATE_REGEX = Regex(
        """[+\-−–]?\s*[₹$€£¥]?\s*\d[\d,]*(?:\.\d+)?\s*%?"""
    )
    private val DATE_TOKEN_REGEX = Regex("""^\d{1,4}[-/]\d{1,2}[-/]\d{2,4}$""")
    private val TIME_TOKEN_REGEX = Regex("""^\d{1,2}:\d{2}(?::\d{2})?$""")

    private val INDIAN_GROUP_REGEX = Regex("""^\d{1,2}(?:,\d{2})*,\d{3}(?:\.\d+)?$""")
    private val INTL_GROUP_REGEX = Regex("""^\d{1,3}(?:,\d{3})+(?:\.\d+)?$""")

    fun countMatches(text: String): Int = CANDIDATE_REGEX.findAll(text).count()

    /**
     * Parses a raw OCR token into a structured RecognizedNumber separating
     * the exact numeric BigDecimal value from display formatting.
     */
    fun parseToken(
        rawText: String,
        bounds: ScreenRect,
        confidence: Float,
        minConfidenceThreshold: Float = 0.72f,
        id: String = UUID.randomUUID().toString()
    ): RecognizedNumber? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.contains("%")) return null
        if (DATE_TOKEN_REGEX.matches(trimmed) || TIME_TOKEN_REGEX.matches(trimmed)) return null

        // Reject alphanumeric tickers/labels like 5G, NIFTY50, V2
        if (trimmed.any { it.isLetter() }) return null

        val match = CANDIDATE_REGEX.find(trimmed) ?: return null
        val matchedText = match.value.trim()
        if (matchedText.isEmpty()) return null

        // Reject dashed/slashed multi-part date fragments inside a token
        if (Regex("""\d[-/]\d.*[-/]\d""").containsMatchIn(trimmed)) return null

        // Normalize Unicode minus dashes ('−', '–') to ASCII '-'
        var working = matchedText
            .replace('−', '-')
            .replace('–', '-')
            .replace(" ", "")

        val isNegative = working.startsWith("-") || (trimmed.startsWith("(") && trimmed.endsWith(")"))
        if (working.startsWith("-") || working.startsWith("+")) {
            working = working.substring(1)
        }

        var currencySymbol: String? = null
        if (working.isNotEmpty() && working.first() in CURRENCY_CHARS) {
            currencySymbol = working.first().toString()
            working = working.substring(1)
        }

        // Ignore percentage values completely so only actual numerical values are tracked and subtracted
        if (working.endsWith("%") || matchedText.contains("%")) {
            return null
        }

        if (working.isEmpty() || !working.any { it.isDigit() }) return null

        val formatStyle = detectFormatStyle(working)
        val cleanNumericString = working.replace(",", "")

        val parsedValue = try {
            val base = BigDecimal(cleanNumericString)
            if (isNegative && base.compareTo(BigDecimal.ZERO) != 0) base.negate() else base
        } catch (_: NumberFormatException) {
            return null
        }

        // Heuristic confidence penalty when OCR mixes punctuation ambiguously
        val suspiciousFormatting = working.contains(",") &&
            !INDIAN_GROUP_REGEX.matches(working) &&
            !INTL_GROUP_REGEX.matches(working)
        val adjustedConfidence = if (suspiciousFormatting) confidence * 0.85f else confidence

        return RecognizedNumber(
            id = id,
            rawText = matchedText,
            value = parsedValue,
            bounds = bounds,
            confidence = adjustedConfidence,
            isPercentage = false,
            currencySymbol = currencySymbol,
            detectedFormat = formatStyle,
            isLowConfidence = adjustedConfidence < minConfidenceThreshold
        )
    }

    private val INLINE_DATE_REGEX = Regex("""\b\d{1,4}[-/]\d{1,2}[-/]\d{2,4}\b""")
    private val INLINE_TIME_REGEX = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val INLINE_PCT_REGEX = Regex("""\(?\s*[+\-−–]?\s*\d[\d,]*(?:\.\d+)?\s*%\)?""")
    private val INLINE_ALPHA_NUM_REGEX = Regex("""\b(?:[A-Za-z]+\d+|\d+[A-Za-z]+)\w*\b""")

    /**
     * Extracts multiple numbers from a single OCR text line if numbers are separated by whitespace.
     */
    fun extractAllFromLine(
        lineText: String,
        lineBounds: ScreenRect,
        confidence: Float,
        minConfidenceThreshold: Float = 0.72f
    ): List<RecognizedNumber> {
        val trimmedLine = lineText.trim()
        if (DATE_TOKEN_REGEX.matches(trimmedLine) || TIME_TOKEN_REGEX.matches(trimmedLine)) {
            return emptyList()
        }
        // Replace non-numeric date/time/percentage/alphanumeric spans with same-length spaces
        // so proportional X bounds for remaining numbers stay exact.
        val masked = StringBuilder(lineText)
        listOf(INLINE_DATE_REGEX, INLINE_TIME_REGEX, INLINE_PCT_REGEX, INLINE_ALPHA_NUM_REGEX).forEach { rx ->
            rx.findAll(lineText).forEach { m ->
                for (i in m.range) masked[i] = ' '
            }
        }
        val cleanedLine = masked.toString()
        val matches = CANDIDATE_REGEX.findAll(cleanedLine).toList()
        if (matches.isEmpty()) return emptyList()
        val totalLen = lineText.length.coerceAtLeast(1)

        return matches.mapNotNull { match ->
            val startFrac = match.range.first.toFloat() / totalLen
            val endFrac = (match.range.last + 1).toFloat() / totalLen
            val subBounds = ScreenRect(
                left = lineBounds.left + lineBounds.width * startFrac,
                top = lineBounds.top,
                right = lineBounds.left + lineBounds.width * endFrac,
                bottom = lineBounds.bottom
            )
            parseToken(
                rawText = match.value,
                bounds = subBounds,
                confidence = confidence,
                minConfidenceThreshold = minConfidenceThreshold
            )
        }
    }

    private fun detectFormatStyle(unsignedToken: String): NumberFormatStyle {
        val integerPart = unsignedToken.substringBefore('.')
        return if (INDIAN_GROUP_REGEX.matches(integerPart)) {
            NumberFormatStyle.INDIAN
        } else {
            NumberFormatStyle.INTERNATIONAL
        }
    }
}
