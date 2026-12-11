package com.floatcalc.app.ocr

import android.graphics.Bitmap
import com.floatcalc.app.domain.OcrNumberParser
import com.floatcalc.app.domain.OptionChainTracker
import com.floatcalc.app.domain.model.LiveOcrFrame
import com.floatcalc.app.domain.model.OcrHeaderToken
import com.floatcalc.app.domain.model.RecognizedNumber
import com.floatcalc.app.domain.model.ScreenRect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class LiveOcrProcessor {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    // Discover ONLY Strike and Call/Put Volume headers; ignore all other column headers
    private val headerKeywordRegex = Regex(
        "^(STRIKE|VOLUME|VOL|CALL\\s+VOL(?:UME)?|PUT\\s+VOL(?:UME)?)$",
        RegexOption.IGNORE_CASE
    )

    suspend fun processFrame(
        bitmap: Bitmap,
        overlayExclusionZones: List<ScreenRect>,
        minConfidenceThreshold: Float = 0.72f,
        coordScale: Float = 1f
    ): List<RecognizedNumber> = processFrameWithHeaders(
        bitmap = bitmap,
        overlayExclusionZones = overlayExclusionZones,
        minConfidenceThreshold = minConfidenceThreshold,
        coordScale = coordScale
    ).numbers

    /**
     * Runs local on-device ML Kit OCR on cropped column Bitmap tiles.
     * - When [discoveryOnly] is true, extracts ONLY STRIKE / VOLUME headers to lock column coordinates
     *   and ignores all numbers/text elsewhere on the screen.
     * - Rejects percentages (%), sensitive text (OTP, passwords, balances, account numbers),
     *   and overlay exclusion zones (stars, arrows, result badges).
     */
    suspend fun processFrameWithHeaders(
        bitmap: Bitmap,
        overlayExclusionZones: List<ScreenRect>,
        minConfidenceThreshold: Float = 0.72f,
        coordScale: Float = 1f,
        originOffsetX: Float = 0f,
        originOffsetY: Float = 0f,
        discoveryOnly: Boolean = false
    ): LiveOcrFrame = suspendCancellableCoroutine { cont ->
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val frameWidth = (bitmap.width * coordScale).toInt()
        recognizer.process(inputImage)
            .addOnSuccessListener { visionText ->
                val extracted = mutableListOf<RecognizedNumber>()
                val headers = mutableListOf<OcrHeaderToken>()
                fun mapRect(left: Int, top: Int, right: Int, bottom: Int) = ScreenRect(
                    left.toFloat() * coordScale + originOffsetX,
                    top.toFloat() * coordScale + originOffsetY,
                    right.toFloat() * coordScale + originOffsetX,
                    bottom.toFloat() * coordScale + originOffsetY
                )

                for (block in visionText.textBlocks) {
                    for (line in block.lines) {
                        val cleanLine = line.text.trim()
                        if (OptionChainTracker.containsSensitiveText(cleanLine)) {
                            continue
                        }
                        val lineBox = line.boundingBox
                        if (lineBox != null) {
                            val lineRect = mapRect(lineBox.left, lineBox.top, lineBox.right, lineBox.bottom)
                            if (!isInsideExcludedOverlay(lineRect, overlayExclusionZones) &&
                                headerKeywordRegex.matches(cleanLine)
                            ) {
                                headers.add(OcrHeaderToken(cleanLine, lineRect))
                            }
                        }

                        if (discoveryOnly) {
                            for (element in line.elements) {
                                val box = element.boundingBox ?: continue
                                val rect = mapRect(box.left, box.top, box.right, box.bottom)
                                if (isInsideExcludedOverlay(rect, overlayExclusionZones)) continue
                                val cleanEl = element.text.trim()
                                if (headerKeywordRegex.matches(cleanEl) &&
                                    headers.none { it.bounds.intersects(rect) && it.text.equals(cleanEl, ignoreCase = true) }
                                ) {
                                    headers.add(OcrHeaderToken(cleanEl, rect))
                                }
                            }
                            continue
                        }

                        val elements = line.elements
                        if (elements.isEmpty()) {
                            val box = line.boundingBox ?: continue
                            val rect = mapRect(box.left, box.top, box.right, box.bottom)
                            if (isInsideExcludedOverlay(rect, overlayExclusionZones)) continue
                            val conf = line.confidence ?: 0.85f
                            extracted += OcrNumberParser.extractAllFromLine(
                                lineText = line.text,
                                lineBounds = rect,
                                confidence = conf,
                                minConfidenceThreshold = minConfidenceThreshold
                            )
                        } else {
                            var idx = 0
                            while (idx < elements.size) {
                                val element = elements[idx]
                                val nextElement = elements.getOrNull(idx + 1)
                                val nextText = nextElement?.text?.trim()
                                val box = element.boundingBox
                                if (box == null) {
                                    idx++
                                    continue
                                }
                                val rect = mapRect(box.left, box.top, box.right, box.bottom)
                                if (isInsideExcludedOverlay(rect, overlayExclusionZones)) {
                                    idx++
                                    continue
                                }

                                val cleanEl = element.text.trim()
                                if (headerKeywordRegex.matches(cleanEl) &&
                                    headers.none { it.bounds.intersects(rect) && it.text.equals(cleanEl, ignoreCase = true) }
                                ) {
                                    headers.add(OcrHeaderToken(cleanEl, rect))
                                }

                                if (cleanEl.contains("%") ||
                                    (nextText != null && nextText.startsWith("%")) ||
                                    (cleanEl == "(" && elements.getOrNull(idx + 2)?.text?.trim()?.startsWith("%") == true)
                                ) {
                                    idx++
                                    continue
                                }
                                val conf = element.confidence ?: 0.88f
                                if (OcrNumberParser.countMatches(element.text) > 1) {
                                    extracted += OcrNumberParser.extractAllFromLine(
                                        lineText = element.text,
                                        lineBounds = rect,
                                        confidence = conf,
                                        minConfidenceThreshold = minConfidenceThreshold
                                    )
                                } else {
                                    OcrNumberParser.parseToken(
                                        rawText = element.text,
                                        bounds = rect,
                                        confidence = conf,
                                        minConfidenceThreshold = minConfidenceThreshold
                                    )?.let { extracted.add(it) }
                                }
                                idx++
                            }
                        }
                    }
                }
                if (cont.isActive) {
                    cont.resume(LiveOcrFrame(extracted, headers, frameWidth))
                }
            }
            .addOnFailureListener { error ->
                if (cont.isActive) cont.resumeWithException(error)
            }
    }

    fun deduplicateNumbers(items: List<RecognizedNumber>): List<RecognizedNumber> {
        if (items.size <= 1) return items
        val result = mutableListOf<RecognizedNumber>()
        for (candidate in items) {
            val dupIdx = result.indexOfFirst { existing ->
                val ox = maxOf(0f, minOf(existing.bounds.right, candidate.bounds.right) - maxOf(existing.bounds.left, candidate.bounds.left))
                val oy = maxOf(0f, minOf(existing.bounds.bottom, candidate.bounds.bottom) - maxOf(existing.bounds.top, candidate.bounds.top))
                val inter = ox * oy
                val minArea = minOf(
                    existing.bounds.width * existing.bounds.height,
                    candidate.bounds.width * candidate.bounds.height
                ).coerceAtLeast(1f)
                inter / minArea > 0.45f
            }
            if (dupIdx < 0) {
                result += candidate
            } else {
                val existing = result[dupIdx]
                if (candidate.confidence > existing.confidence ||
                    (candidate.confidence == existing.confidence && candidate.rawText.length > existing.rawText.length)
                ) {
                    result[dupIdx] = candidate
                }
            }
        }
        return result
    }

    private fun isInsideExcludedOverlay(
        rect: ScreenRect,
        exclusionZones: List<ScreenRect>
    ): Boolean {
        return exclusionZones.any { zone ->
            zone.contains(rect.centerX, rect.centerY)
        }
    }

    fun close() {
        recognizer.close()
    }
}
