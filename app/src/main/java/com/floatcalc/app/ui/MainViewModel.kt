package com.floatcalc.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.floatcalc.app.data.FloatCalcDatabase
import com.floatcalc.app.data.FloatCalcPreferences
import com.floatcalc.app.data.SavedCalculationEntity
import com.floatcalc.app.domain.model.ArrowCalculation
import com.floatcalc.app.domain.model.FloatCalcSettings
import com.floatcalc.app.domain.model.OcrState
import com.floatcalc.app.domain.model.OptionChainSnapshot
import com.floatcalc.app.domain.model.OverlayInteractionMode
import com.floatcalc.app.domain.model.RecognitionStatusState
import com.floatcalc.app.domain.model.VolumeGainLogEntry
import com.floatcalc.app.overlay.OverlayService
import com.floatcalc.app.service.ScreenCaptureService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val dao = FloatCalcDatabase.getInstance(application).calculationDao()
    private val prefs = FloatCalcPreferences(application)

    val ocrState: StateFlow<OcrState> = ScreenCaptureService.ocrState
    val overlayMode: StateFlow<OverlayInteractionMode> = OverlayService.mode
    val activeArrows: StateFlow<List<ArrowCalculation>> = OverlayService.arrows
    val optionChainSnapshot: StateFlow<OptionChainSnapshot?> = ScreenCaptureService.optionChainSnapshot
    val recognitionStatus: StateFlow<RecognitionStatusState> = ScreenCaptureService.recognitionStatus
    val lastDataUpdatedMs: StateFlow<Long?> = ScreenCaptureService.lastDataUpdatedMs
    val volumeGainLogs: StateFlow<List<VolumeGainLogEntry>> = ScreenCaptureService.volumeGainLogs

    val recentCalculations: StateFlow<List<SavedCalculationEntity>> = dao.observeRecent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _settings = MutableStateFlow(prefs.loadSettings())
    val settings: StateFlow<FloatCalcSettings> = _settings.asStateFlow()

    init {
        OverlayService.updateSettings(_settings.value)
        ScreenCaptureService.updateVolumeStarsEnabled(_settings.value.volumeGainStarsEnabled)

        viewModelScope.launch {
            OverlayService.settingsState.collect { svcSettings ->
                if (_settings.value != svcSettings) {
                    _settings.value = svcSettings
                    prefs.saveSettings(svcSettings)
                }
            }
        }

        viewModelScope.launch {
            OverlayService.arrows.collectLatest { arrows ->
                arrows.lastOrNull()?.let { latest ->
                    dao.insert(
                        SavedCalculationEntity(
                            id = latest.id,
                            startRaw = latest.startNumber.rawText,
                            endRaw = latest.endNumber.rawText,
                            formattedResult = latest.formattedResult,
                            createdAtMs = latest.createdAtMs
                        )
                    )
                }
            }
        }
    }

    fun updateSettings(updated: FloatCalcSettings) {
        _settings.value = updated
        prefs.saveSettings(updated)
        OverlayService.updateSettings(updated)
        ScreenCaptureService.updateVolumeStarsEnabled(updated.volumeGainStarsEnabled)
    }

    fun saveLocationLabel(area: String?, city: String?) {
        prefs.saveLocationCache(area, city)
    }

    fun clearHistory() {
        viewModelScope.launch {
            dao.clearAll()
        }
    }
}
