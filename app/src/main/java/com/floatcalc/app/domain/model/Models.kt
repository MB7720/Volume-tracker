package com.floatcalc.app.domain.model

import java.math.BigDecimal

data class ScreenRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun contains(x: Float, y: Float, padding: Float = 0f): Boolean {
        return x >= left - padding && x <= right + padding &&
            y >= top - padding && y <= bottom + padding
    }

    fun distanceToPoint(x: Float, y: Float): Float {
        val dx = when {
            x < left -> left - x
            x > right -> x - right
            else -> 0f
        }
        val dy = when {
            y < top -> top - y
            y > bottom -> y - bottom
            else -> 0f
        }
        return kotlin.math.hypot(dx, dy)
    }

    fun intersects(other: ScreenRect): Boolean {
        return left < other.right && right > other.left &&
            top < other.bottom && bottom > other.top
    }
}

enum class NumberFormatStyle {
    INDIAN,
    INTERNATIONAL
}

data class RecognizedNumber(
    val id: String,
    val rawText: String,
    val value: BigDecimal,
    val bounds: ScreenRect,
    val confidence: Float,
    val isPercentage: Boolean = false,
    val currencySymbol: String? = null,
    val detectedFormat: NumberFormatStyle = NumberFormatStyle.INDIAN,
    val isLowConfidence: Boolean = false,
    val manuallyCorrected: Boolean = false
)

data class Point2D(val x: Float, val y: Float)

data class ArrowCalculation(
    val id: String,
    val startPoint: Point2D,
    val endPoint: Point2D,
    val startNumber: RecognizedNumber,
    val endNumber: RecognizedNumber,
    val difference: BigDecimal,
    val formattedResult: String,
    val colorHex: Long,
    val controlPoint: Point2D = Point2D((startPoint.x + endPoint.x) / 2f, (startPoint.y + endPoint.y) / 2f),
    val waypoints: List<Point2D> = listOf(startPoint, endPoint),
    val isArc: Boolean = false,
    val labelOffset: Point2D = Point2D(0f, 0f),
    val liveTrackingEnabled: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

enum class OcrState {
    IDLE,
    RUNNING,
    PAUSED,
    PROTECTED_CONTENT,
    PERMISSION_REVOKED,
    ERROR
}

enum class OverlayInteractionMode {
    HIDDEN,
    NORMAL_PASS_THROUGH,
    DRAWING
}

enum class OverlayToolMode {
    ARROW,
    WRITE,
    ERASE
}

data class FreehandStroke(
    val id: String,
    val points: List<Point2D>,
    val colorHex: Long = 0xFFE53935L,
    val widthPx: Float = 5f
)

data class ToolColorOption(
    val name: String,
    val colorHex: Long
)

object ToolColorPalette {
    val COLORS = listOf(
        ToolColorOption("Black", 0xFF000000L),
        ToolColorOption("Dark Grey", 0xFF444444L),
        ToolColorOption("Red", 0xFFE53935L),
        ToolColorOption("Blue", 0xFF1E88E5L),
        ToolColorOption("Green", 0xFF2E7D32L),
        ToolColorOption("Orange", 0xFFFB8C00L),
        ToolColorOption("Purple", 0xFF8E24AAL),
        ToolColorOption("Pink", 0xFFEC407AL)
    )
}

data class FloatCalcSettings(
    val snappingRadiusPx: Float = 72f,
    val arrowStrokeWidthPx: Float = 3.5f,
    val drawButtonSizeDp: Int = 44,
    val writeButtonScalePercent: Int = 100,
    val eraseButtonScalePercent: Int = 100,
    val toolbarScalePercent: Int = 100,
    val resultTextSizeSp: Int = 13,
    val outputFormat: NumberFormatStyle = NumberFormatStyle.INDIAN,
    val liveTrackingDefault: Boolean = true,
    val showPositivePlusSign: Boolean = true,
    val minConfidenceThreshold: Float = 0.72f,
    val ocrIntervalMs: Long = 120L,
    val denseTableOcrMode: Boolean = true,
    val volumeGainStarsEnabled: Boolean = true,
    val starSizePercent: Int = 100,
    val liveClockEnabled: Boolean = true,
    val clockSizePercent: Int = 100,
    val drawColorHex: Long = 0xFF1E88E5L,
    val writeColorHex: Long = 0xFFE53935L
)

data class OcrHeaderToken(
    val text: String,
    val bounds: ScreenRect
)

data class StrikeColumnBounds(
    val left: Float,
    val right: Float,
    val centerX: Float,
    val tableLeft: Float,
    val tableRight: Float
)

data class LiveOcrFrame(
    val numbers: List<RecognizedNumber>,
    val headers: List<OcrHeaderToken>,
    val frameWidth: Int
)

enum class OptionSide {
    CE,
    PE
}

enum class RecognitionStatusState(val label: String) {
    RECOGNITION_ON("Recognition ON"),
    OPTION_CHAIN_NOT_VISIBLE("Option chain not visible"),
    DELAYED("Delayed"),
    MARKET_CLOSED("Market closed"),
    NOT_DETECTED("Not detected")
}

data class ColumnHorizontalRange(
    val left: Float,
    val right: Float,
    val centerX: Float
)

data class LockedVolumeColumns(
    val callVol: ColumnHorizontalRange?,
    val strike: ColumnHorizontalRange,
    val putVol: ColumnHorizontalRange?,
    val screenWidth: Int,
    val screenHeight: Int,
    val medianRowGap: Float = 34f
)

data class OptionChainSideMetrics(
    val volume: Long? = null,
    val volumeRaw: String? = null,
    val volumeBounds: ScreenRect? = null
)

data class OptionChainRowSnapshot(
    val strike: String,
    val strikeValue: Double,
    val strikeBounds: ScreenRect,
    val call: OptionChainSideMetrics,
    val put: OptionChainSideMetrics
)

data class OptionChainSnapshot(
    val detected: Boolean,
    val lockedColumns: LockedVolumeColumns? = null,
    val rows: List<OptionChainRowSnapshot> = emptyList(),
    val strikeColumn: StrikeColumnBounds? = null,
    val ignoredOtherColumnTokens: Int = 0
)

/** Minimal memory structure: strike, side, old volume, and new volume only */
data class TrackedVolumeMemory(
    val strike: String,
    val side: OptionSide,
    val oldVolume: Long,
    val newVolume: Long
)

data class VolumeGainStarBadge(
    val key: String,
    val strike: String,
    val side: OptionSide,
    val oldVolume: Long,
    val newVolume: Long,
    val gain: Long,
    val stars: Int,
    val starText: String,
    val volumeBounds: ScreenRect
)

data class VolumeGainLogEntry(
    val id: String,
    val tickNumber: Int,
    val timestamp: String,
    val strike: String,
    val side: OptionSide,
    val oldVolume: Long,
    val newVolume: Long,
    val gain: Long,
    val stars: Int,
    val starText: String
)
