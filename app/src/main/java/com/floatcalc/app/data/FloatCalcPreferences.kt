package com.floatcalc.app.data

import android.content.Context
import android.content.SharedPreferences
import com.floatcalc.app.domain.model.FloatCalcSettings
import com.floatcalc.app.domain.model.NumberFormatStyle

class FloatCalcPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("floatcalc_prefs", Context.MODE_PRIVATE)

    fun loadSettings(): FloatCalcSettings {
        return FloatCalcSettings(
            snappingRadiusPx = prefs.getFloat("snapping_radius_px", 72f),
            arrowStrokeWidthPx = prefs.getFloat("arrow_stroke_px", 3.5f),
            drawButtonSizeDp = prefs.getInt("draw_btn_dp", 44),
            writeButtonScalePercent = prefs.getInt("write_btn_pct", 100),
            eraseButtonScalePercent = prefs.getInt("erase_btn_pct", 100),
            toolbarScalePercent = prefs.getInt("toolbar_scale_pct", 100),
            resultTextSizeSp = prefs.getInt("result_text_sp", 13),
            outputFormat = runCatching {
                NumberFormatStyle.valueOf(prefs.getString("output_format", "INDIAN") ?: "INDIAN")
            }.getOrDefault(NumberFormatStyle.INDIAN),
            liveTrackingDefault = prefs.getBoolean("live_tracking", true),
            showPositivePlusSign = prefs.getBoolean("show_plus", true),
            minConfidenceThreshold = prefs.getFloat("min_confidence", 0.72f),
            ocrIntervalMs = prefs.getLong("ocr_interval_ms", 120L),
            denseTableOcrMode = prefs.getBoolean("dense_table_ocr", true),
            volumeGainStarsEnabled = prefs.getBoolean("volume_stars_enabled", true),
            starSizePercent = prefs.getInt("star_size_pct", 100),
            liveClockEnabled = prefs.getBoolean("live_clock_enabled", true),
            clockSizePercent = prefs.getInt("clock_size_pct", 100),
            drawColorHex = prefs.getLong("draw_color_hex", 0xFF1E88E5L),
            writeColorHex = prefs.getLong("write_color_hex", 0xFFE53935L)
        )
    }

    fun saveSettings(s: FloatCalcSettings) {
        prefs.edit()
            .putFloat("snapping_radius_px", s.snappingRadiusPx)
            .putFloat("arrow_stroke_px", s.arrowStrokeWidthPx)
            .putInt("draw_btn_dp", s.drawButtonSizeDp)
            .putInt("write_btn_pct", s.writeButtonScalePercent)
            .putInt("erase_btn_pct", s.eraseButtonScalePercent)
            .putInt("toolbar_scale_pct", s.toolbarScalePercent)
            .putInt("result_text_sp", s.resultTextSizeSp)
            .putString("output_format", s.outputFormat.name)
            .putBoolean("live_tracking", s.liveTrackingDefault)
            .putBoolean("show_plus", s.showPositivePlusSign)
            .putFloat("min_confidence", s.minConfidenceThreshold)
            .putLong("ocr_interval_ms", s.ocrIntervalMs)
            .putBoolean("dense_table_ocr", s.denseTableOcrMode)
            .putBoolean("volume_stars_enabled", s.volumeGainStarsEnabled)
            .putInt("star_size_pct", s.starSizePercent)
            .putBoolean("live_clock_enabled", s.liveClockEnabled)
            .putInt("clock_size_pct", s.clockSizePercent)
            .putLong("draw_color_hex", s.drawColorHex)
            .putLong("write_color_hex", s.writeColorHex)
            .apply()
    }

    fun saveToolbarPosition(x: Int, y: Int, dockedEdge: String?) {
        prefs.edit()
            .putInt("toolbar_x", x)
            .putInt("toolbar_y", y)
            .putString("toolbar_dock_edge", dockedEdge)
            .apply()
    }

    fun loadToolbarX(defaultX: Int): Int = prefs.getInt("toolbar_x", defaultX)
    fun loadToolbarY(defaultY: Int): Int = prefs.getInt("toolbar_y", defaultY)
    fun loadDockedEdge(): String? = prefs.getString("toolbar_dock_edge", null)

    fun saveLocationCache(area: String?, city: String?) {
        prefs.edit()
            .putString("loc_area", area)
            .putString("loc_city", city)
            .apply()
    }

    fun loadLocationArea(): String? = prefs.getString("loc_area", null)
    fun loadLocationCity(): String? = prefs.getString("loc_city", null)
}
