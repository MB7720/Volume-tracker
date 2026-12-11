package com.floatcalc.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.floatcalc.app.domain.OptionChainTracker
import com.floatcalc.app.domain.model.OcrState
import com.floatcalc.app.domain.model.OverlayInteractionMode
import com.floatcalc.app.overlay.OverlayService
import com.floatcalc.app.service.ScreenCaptureService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var hasOverlayPermission by mutableStateOf(false)
    private var hasLocationPermission by mutableStateOf(false)

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_START
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        }
    }

    private val notificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        launchMediaProjectionDialog()
    }

    private val locationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasLocationPermission = granted
        if (granted) {
            resolveDeviceCityOnBackground()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshPermissions()
        setContent {
            MaterialTheme {
                FloatCalcHostScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        hasOverlayPermission = Settings.canDrawOverlays(this)
        hasLocationPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (hasLocationPermission) {
            resolveDeviceCityOnBackground()
        }
    }

    private fun resolveDeviceCityOnBackground() {
        Thread {
            runCatching {
                val lm = getSystemService(LOCATION_SERVICE) as LocationManager
                val loc = lm.getProviders(true).firstNotNullOfOrNull { lm.getLastKnownLocation(it) } ?: return@runCatching
                @Suppress("DEPRECATION")
                val addr = Geocoder(this, Locale.getDefault()).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
                val area = addr?.subLocality ?: addr?.thoroughfare
                val city = addr?.locality ?: addr?.subAdminArea ?: addr?.adminArea
                if (!city.isNullOrBlank()) {
                    viewModel.saveLocationLabel(area, city)
                }
            }
        }.start()
    }

    private fun requestOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun requestLocationPermission() {
        locationLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun startFloatingOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            requestOverlayPermission()
            return
        }
        startService(Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_SHOW
        })
    }

    private fun stopFloatingOverlay() {
        startService(Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_HIDE
        })
    }

    private fun startScreenRecognition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchMediaProjectionDialog()
        }
    }

    private fun launchMediaProjectionDialog() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun stopScreenRecognition() {
        startService(Intent(this, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_STOP
        })
    }

    @Composable
    private fun FloatCalcHostScreen() {
        val ocrState by viewModel.ocrState.collectAsState()
        val overlayMode by viewModel.overlayMode.collectAsState()
        val recent by viewModel.recentCalculations.collectAsState()
        val settings by viewModel.settings.collectAsState()
        val snapshot by viewModel.optionChainSnapshot.collectAsState()
        val recStatus by viewModel.recognitionStatus.collectAsState()
        val lastUpdatedMs by viewModel.lastDataUpdatedMs.collectAsState()
        val volumeLogs by viewModel.volumeGainLogs.collectAsState()
        val captureResolution by ScreenCaptureService.activeResolution.collectAsState()

        Scaffold { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.TopCenter
            ) {
                LazyColumn(
                    modifier = Modifier
                        .widthIn(max = 840.dp)
                        .fillMaxSize()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item {
                        Text(
                            text = "FloatCalc Tablet",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "On-device option chain monitor, Volume Gain Stars & floating subtraction overlay.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    item {
                        HorizontalDivider()
                        Spacer(Modifier.height(12.dp))
                        Text("Permissions & Live Status", fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text("Overlay Permission: ${if (hasOverlayPermission) "Granted" else "Required (Display over other apps)"}")
                        Text("Location Permission (Clock City): ${if (hasLocationPermission) "Granted" else "Optional · Tap to grant"}")
                        Text("Floating Mode: ${if (overlayMode == OverlayInteractionMode.HIDDEN) "Stopped" else "Active"}")
                        val resSuffix = if (captureResolution.isNotEmpty()) " ($captureResolution · Auto-Rotate Sync)" else ""
                        Text("Tablet Screen Recognition (API 31+): ${ocrState.name}$resSuffix")
                        val updatedText = lastUpdatedMs?.let {
                            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(it))
                        } ?: "—"
                        Text("Option Chain Status: ${recStatus.label} · Last data update: $updatedText")
                        if (ocrState == OcrState.PROTECTED_CONTENT) {
                            Text("Protected screen detected: Android blocks capture on secure banking/DRM views.")
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!hasOverlayPermission) {
                                OutlinedButton(onClick = { requestOverlayPermission() }) {
                                    Text("Grant Overlay Permission")
                                }
                            }
                            if (!hasLocationPermission) {
                                OutlinedButton(onClick = { requestLocationPermission() }) {
                                    Text("Allow Location for Clock")
                                }
                            }
                        }
                    }

                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { startFloatingOverlay() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Start Floating Mode")
                            }
                            OutlinedButton(
                                onClick = { stopFloatingOverlay() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Stop Floating Mode")
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { startScreenRecognition() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Start Screen Recognition")
                            }
                            OutlinedButton(
                                onClick = { stopScreenRecognition() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Stop Recognition")
                            }
                        }
                    }

                    if (snapshot != null && snapshot!!.detected) {
                        val s = snapshot!!
                        item {
                            HorizontalDivider()
                            Spacer(Modifier.height(12.dp))
                            Text("Volume-Only Recognition Lock", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Columns Read: Call & Put Volume (Strike-matched) · Rows: ${s.rows.size} · Ignored non-vol tokens: ${s.ignoredOtherColumnTokens} · Frames saved: 0 · Offline",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }

                    item {
                        HorizontalDivider()
                        Spacer(Modifier.height(12.dp))
                        Text("Settings", fontWeight = FontWeight.SemiBold)

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Volume Gain Stars (CE/PE Separate)")
                            Switch(
                                checked = settings.volumeGainStarsEnabled,
                                onCheckedChange = { viewModel.updateSettings(settings.copy(volumeGainStarsEnabled = it)) }
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Star Size: ${settings.starSizePercent}%")
                            Text(
                                text = "***  **  *",
                                color = Color(0xFFD97706),
                                fontWeight = FontWeight.Bold,
                                fontSize = (15f * (settings.starSizePercent / 100f)).sp
                            )
                        }
                        Slider(
                            value = settings.starSizePercent.toFloat(),
                            onValueChange = {
                                val snapped = ((it / 10f).toInt() * 10).coerceIn(70, 200)
                                viewModel.updateSettings(settings.copy(starSizePercent = snapped))
                            },
                            valueRange = 70f..200f
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Live Clock on Overlay")
                            Switch(
                                checked = settings.liveClockEnabled,
                                onCheckedChange = { viewModel.updateSettings(settings.copy(liveClockEnabled = it)) }
                            )
                        }
                        Text("Clock Size: ${settings.clockSizePercent}%")
                        Slider(
                            value = settings.clockSizePercent.toFloat(),
                            onValueChange = {
                                val snapped = ((it / 10f).toInt() * 10).coerceIn(70, 150)
                                viewModel.updateSettings(settings.copy(clockSizePercent = snapped))
                            },
                            valueRange = 70f..150f
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Live Tracking Mode (recalculate when numbers update)")
                            Switch(
                                checked = settings.liveTrackingDefault,
                                onCheckedChange = { viewModel.updateSettings(settings.copy(liveTrackingDefault = it)) }
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Dense Market Table OCR (High-Contrast Tablet Mode)")
                            Switch(
                                checked = settings.denseTableOcrMode,
                                onCheckedChange = { viewModel.updateSettings(settings.copy(denseTableOcrMode = it)) }
                            )
                        }
                        Text("Arrow Thickness: ${String.format("%.1f", settings.arrowStrokeWidthPx)} px")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(onClick = {
                                val next = (settings.arrowStrokeWidthPx - 1f).coerceAtLeast(1.5f)
                                viewModel.updateSettings(settings.copy(arrowStrokeWidthPx = next))
                            }) { Text("−") }
                            Slider(
                                value = settings.arrowStrokeWidthPx,
                                onValueChange = { viewModel.updateSettings(settings.copy(arrowStrokeWidthPx = it)) },
                                valueRange = 1.5f..14f,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                val next = (settings.arrowStrokeWidthPx + 1f).coerceAtMost(14f)
                                viewModel.updateSettings(settings.copy(arrowStrokeWidthPx = next))
                            }) { Text("+") }
                        }
                        Text("Draw Button Size (Pen): ${settings.drawButtonSizeDp} dp")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(onClick = {
                                val next = (settings.drawButtonSizeDp - 4).coerceAtLeast(28)
                                viewModel.updateSettings(settings.copy(drawButtonSizeDp = next))
                            }) { Text("−") }
                            Slider(
                                value = settings.drawButtonSizeDp.toFloat(),
                                onValueChange = { viewModel.updateSettings(settings.copy(drawButtonSizeDp = it.toInt())) },
                                valueRange = 28f..76f,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                val next = (settings.drawButtonSizeDp + 4).coerceAtMost(76)
                                viewModel.updateSettings(settings.copy(drawButtonSizeDp = next))
                            }) { Text("+") }
                        }
                        Text("Write Button Size: ${settings.writeButtonScalePercent}%")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(onClick = {
                                val next = (settings.writeButtonScalePercent - 10).coerceAtLeast(70)
                                viewModel.updateSettings(settings.copy(writeButtonScalePercent = next))
                            }) { Text("−") }
                            Slider(
                                value = settings.writeButtonScalePercent.toFloat(),
                                onValueChange = {
                                    val snapped = ((it / 10f).toInt() * 10).coerceIn(70, 180)
                                    viewModel.updateSettings(settings.copy(writeButtonScalePercent = snapped))
                                },
                                valueRange = 70f..180f,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                val next = (settings.writeButtonScalePercent + 10).coerceAtMost(180)
                                viewModel.updateSettings(settings.copy(writeButtonScalePercent = next))
                            }) { Text("+") }
                        }
                        Text("Erase Button Size: ${settings.eraseButtonScalePercent}%")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(onClick = {
                                val next = (settings.eraseButtonScalePercent - 10).coerceAtLeast(70)
                                viewModel.updateSettings(settings.copy(eraseButtonScalePercent = next))
                            }) { Text("−") }
                            Slider(
                                value = settings.eraseButtonScalePercent.toFloat(),
                                onValueChange = {
                                    val snapped = ((it / 10f).toInt() * 10).coerceIn(70, 180)
                                    viewModel.updateSettings(settings.copy(eraseButtonScalePercent = snapped))
                                },
                                valueRange = 70f..180f,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                val next = (settings.eraseButtonScalePercent + 10).coerceAtMost(180)
                                viewModel.updateSettings(settings.copy(eraseButtonScalePercent = next))
                            }) { Text("+") }
                        }
                        Text("Control Toolbar Size: ${settings.toolbarScalePercent}%")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(onClick = {
                                val next = (settings.toolbarScalePercent - 10).coerceAtLeast(70)
                                viewModel.updateSettings(settings.copy(toolbarScalePercent = next))
                            }) { Text("−") }
                            Slider(
                                value = settings.toolbarScalePercent.toFloat(),
                                onValueChange = {
                                    val snapped = ((it / 10f).toInt() * 10).coerceIn(70, 140)
                                    viewModel.updateSettings(settings.copy(toolbarScalePercent = snapped))
                                },
                                valueRange = 70f..140f,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                val next = (settings.toolbarScalePercent + 10).coerceAtMost(140)
                                viewModel.updateSettings(settings.copy(toolbarScalePercent = next))
                            }) { Text("+") }
                        }
                        Text("Result Number Size: ${settings.resultTextSizeSp} sp")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(onClick = {
                                val next = (settings.resultTextSizeSp - 1).coerceAtLeast(9)
                                viewModel.updateSettings(settings.copy(resultTextSizeSp = next))
                            }) { Text("−") }
                            Slider(
                                value = settings.resultTextSizeSp.toFloat(),
                                onValueChange = {
                                    val next = it.toInt().coerceIn(9, 22)
                                    viewModel.updateSettings(settings.copy(resultTextSizeSp = next))
                                },
                                valueRange = 9f..22f,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                val next = (settings.resultTextSizeSp + 1).coerceAtMost(22)
                                viewModel.updateSettings(settings.copy(resultTextSizeSp = next))
                            }) { Text("+") }
                        }
                        Text("Snapping Radius: ${settings.snappingRadiusPx.toInt()} px")
                        Slider(
                            value = settings.snappingRadiusPx,
                            onValueChange = { viewModel.updateSettings(settings.copy(snappingRadiusPx = it)) },
                            valueRange = 36f..140f
                        )
                    }

                    if (volumeLogs.isNotEmpty()) {
                        item {
                            HorizontalDivider()
                            Spacer(Modifier.height(12.dp))
                            Text("Volume Gain Stars Log", fontWeight = FontWeight.SemiBold)
                        }
                        items(volumeLogs.take(20)) { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "${entry.timestamp} · ${entry.strike} ${entry.side.name}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "${OptionChainTracker.formatIndianInteger(entry.oldVolume)} → ${OptionChainTracker.formatIndianInteger(entry.newVolume)} (+${OptionChainTracker.formatIndianInteger(entry.gain)}) ${entry.starText}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }

                    item {
                        HorizontalDivider()
                        Spacer(Modifier.height(12.dp))
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Recent Calculations", fontWeight = FontWeight.SemiBold)
                            if (recent.isNotEmpty()) {
                                OutlinedButton(onClick = { viewModel.clearHistory() }) {
                                    Text("Clear")
                                }
                            }
                        }
                    }

                    if (recent.isEmpty()) {
                        item {
                            Text("No calculations yet. Start Floating Mode & Screen Recognition, open Chrome, and draw an arrow between two numbers.")
                        }
                    } else {
                        items(recent) { item ->
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Text("${item.startRaw} − ${item.endRaw} = ${item.formattedResult}", fontWeight = FontWeight.Medium)
                                HorizontalDivider(modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
