package com.floatcalc.app.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process
import android.view.Display
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.floatcalc.app.domain.OptionChainTracker
import com.floatcalc.app.domain.model.LockedVolumeColumns
import com.floatcalc.app.domain.model.OcrHeaderToken
import com.floatcalc.app.domain.model.OcrState
import com.floatcalc.app.domain.model.OptionChainSnapshot
import com.floatcalc.app.domain.model.RecognitionStatusState
import com.floatcalc.app.domain.model.RecognizedNumber
import com.floatcalc.app.domain.model.ScreenRect
import com.floatcalc.app.domain.model.VolumeGainLogEntry
import com.floatcalc.app.domain.model.VolumeGainStarBadge
import com.floatcalc.app.ocr.LiveOcrProcessor
import com.floatcalc.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class ScreenCaptureService : Service() {

    companion object {
        const val ACTION_START = "com.floatcalc.app.action.START_CAPTURE"
        const val ACTION_STOP = "com.floatcalc.app.action.STOP_CAPTURE"
        const val ACTION_PAUSE = "com.floatcalc.app.action.PAUSE_CAPTURE"
        const val ACTION_RESUME = "com.floatcalc.app.action.RESUME_CAPTURE"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "floatcalc_capture_channel"
        private const val AUTO_PAUSE_RECHECK_MS = 1400L

        private val _ocrState = MutableStateFlow(OcrState.IDLE)
        val ocrState: StateFlow<OcrState> = _ocrState.asStateFlow()

        private val _recognizedNumbers = MutableStateFlow<List<RecognizedNumber>>(emptyList())
        val recognizedNumbers: StateFlow<List<RecognizedNumber>> = _recognizedNumbers.asStateFlow()

        private val _strikeHeaderBounds = MutableStateFlow<ScreenRect?>(null)
        val strikeHeaderBounds: StateFlow<ScreenRect?> = _strikeHeaderBounds.asStateFlow()

        private val _optionChainSnapshot = MutableStateFlow<OptionChainSnapshot?>(null)
        val optionChainSnapshot: StateFlow<OptionChainSnapshot?> = _optionChainSnapshot.asStateFlow()

        private val _recognitionStatus = MutableStateFlow(RecognitionStatusState.NOT_DETECTED)
        val recognitionStatus: StateFlow<RecognitionStatusState> = _recognitionStatus.asStateFlow()

        private val _lastDataUpdatedMs = MutableStateFlow<Long?>(null)
        val lastDataUpdatedMs: StateFlow<Long?> = _lastDataUpdatedMs.asStateFlow()

        private val _lastTickDelayMs = MutableStateFlow(0L)
        val lastTickDelayMs: StateFlow<Long> = _lastTickDelayMs.asStateFlow()

        private val _ignoredOtherTokensCount = MutableStateFlow(0)
        val ignoredOtherTokensCount: StateFlow<Int> = _ignoredOtherTokensCount.asStateFlow()

        private val _volumeStarBadges = MutableStateFlow<List<VolumeGainStarBadge>>(emptyList())
        val volumeStarBadges: StateFlow<List<VolumeGainStarBadge>> = _volumeStarBadges.asStateFlow()

        private val _volumeGainLogs = MutableStateFlow<List<VolumeGainLogEntry>>(emptyList())
        val volumeGainLogs: StateFlow<List<VolumeGainLogEntry>> = _volumeGainLogs.asStateFlow()

        private val _ocrIntervalMs = MutableStateFlow(120L)
        fun updateOcrInterval(intervalMs: Long) {
            _ocrIntervalMs.value = intervalMs.coerceIn(60L, 1500L)
        }

        @Volatile
        private var denseTableOcrEnabled = true
        fun updateDenseTableOcrMode(enabled: Boolean) {
            denseTableOcrEnabled = enabled
        }

        @Volatile
        private var volumeStarsEnabled = true
        fun updateVolumeStarsEnabled(enabled: Boolean) {
            volumeStarsEnabled = enabled
            if (!enabled) {
                _volumeStarBadges.value = emptyList()
            }
        }

        private val _activeResolution = MutableStateFlow("")
        val activeResolution: StateFlow<String> = _activeResolution.asStateFlow()

        private val _captureDimensions = MutableStateFlow(0 to 0)
        val captureDimensions: StateFlow<Pair<Int, Int>> = _captureDimensions.asStateFlow()

        private val _overlayExclusionZones = MutableStateFlow<List<ScreenRect>>(emptyList())
        fun updateExclusionZones(zones: List<ScreenRect>) {
            _overlayExclusionZones.value = zones
        }
    }

    private data class OcrBitmapTile(
        val bitmap: Bitmap,
        val coordScale: Float,
        val originOffsetX: Float,
        val originOffsetY: Float
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private val ocrProcessor = LiveOcrProcessor()
    private val isProcessingFrame = AtomicBoolean(false)
    private val pendingFrame = AtomicBoolean(false)
    private val cooldownScheduled = AtomicBoolean(false)
    @Volatile private var lastProcessedMs = 0L
    @Volatile private var lastMedianTokenHeightPx = 0f
    @Volatile private var lockedTokenHeightPx = 0f
    @Volatile private var captureWidth = 0
    @Volatile private var captureHeight = 0
    @Volatile private var captureDensityDpi = 0
    @Volatile private var isManualPaused = false
    @Volatile private var autoPausedNotVisible = false
    @Volatile private var consecutiveMissedFrames = 0
    @Volatile private var lockedVolumeColumns: LockedVolumeColumns? = null
    @Volatile private var volumeTrackerState = OptionChainTracker.State()
    @Volatile private var lastDataSignature: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        createNotificationChannel()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Re-detect Volume columns cleanly on rotation or screen size change
        lockedVolumeColumns = null
        autoPausedNotVisible = false
        consecutiveMissedFrames = 0
        if (virtualDisplay != null) {
            captureHandler?.post { syncDisplayDimensionsFromWindowMetrics() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptureGracefully(OcrState.IDLE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                isManualPaused = true
                _ocrState.value = OcrState.PAUSED
                return START_STICKY
            }
            ACTION_RESUME -> {
                isManualPaused = false
                autoPausedNotVisible = false
                lockedVolumeColumns = null
                consecutiveMissedFrames = 0
                _ocrState.value = OcrState.RUNNING
                pendingFrame.set(true)
                captureHandler?.post { handleNewImage(imageReader, captureWidth, captureHeight) }
                return START_STICKY
            }
            ACTION_START -> {
                isManualPaused = false
                autoPausedNotVisible = false
                lockedVolumeColumns = null
                consecutiveMissedFrames = 0
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    _ocrState.value = OcrState.PERMISSION_REVOKED
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundCompat()
                startProjection(resultCode, resultData)
            }
        }
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )
    }

    private fun currentTabletDisplayMetrics(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val bounds = wm.maximumWindowMetrics.bounds
        val densityDpi = resources.configuration.densityDpi.takeIf { it > 0 } ?: 320
        return Triple(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1), densityDpi)
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, data) ?: run {
            _ocrState.value = OcrState.PERMISSION_REVOKED
            stopSelf()
            return
        }

        mediaProjection = projection
        captureThread = HandlerThread("FloatCalcCaptureThread", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply {
            start()
        }
        captureHandler = Handler(captureThread!!.looper)

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopCaptureGracefully(OcrState.PERMISSION_REVOKED)
                stopSelf()
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    lockedVolumeColumns = null
                    autoPausedNotVisible = false
                    val (_, _, densityDpi) = currentTabletDisplayMetrics()
                    resizeVirtualDisplay(width, height, densityDpi)
                }
            }

            override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                if (isVisible && !isManualPaused && imageReader != null) {
                    lockedVolumeColumns = null
                    autoPausedNotVisible = false
                    handleNewImage(imageReader, captureWidth, captureHeight)
                }
            }
        }, captureHandler)

        val (width, height, density) = currentTabletDisplayMetrics()
        captureWidth = width
        captureHeight = height
        captureDensityDpi = density
        _activeResolution.value = "${width}x${height}"
        _captureDimensions.value = width to height

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ reader ->
                handleNewImage(reader, captureWidth, captureHeight)
            }, captureHandler)
        }

        virtualDisplay = projection.createVirtualDisplay(
            "FloatCalcVolumeReader",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            captureHandler
        )

        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    lockedVolumeColumns = null
                    syncDisplayDimensionsFromWindowMetrics()
                }
            }
        }
        displayListener = listener
        displayManager?.registerDisplayListener(listener, captureHandler)

        _ocrState.value = OcrState.RUNNING
    }

    private fun syncDisplayDimensionsFromWindowMetrics() {
        val (width, height, density) = currentTabletDisplayMetrics()
        resizeVirtualDisplay(width, height, density)
    }

    private fun resizeVirtualDisplay(newWidth: Int, newHeight: Int, newDensity: Int) {
        val vd = virtualDisplay ?: return
        if (newWidth <= 0 || newHeight <= 0) return
        if (newWidth == captureWidth && newHeight == captureHeight && newDensity == captureDensityDpi) return

        captureWidth = newWidth
        captureHeight = newHeight
        captureDensityDpi = newDensity
        lastMedianTokenHeightPx = 0f
        lockedTokenHeightPx = 0f
        lockedVolumeColumns = null
        autoPausedNotVisible = false
        consecutiveMissedFrames = 0
        _activeResolution.value = "${newWidth}x${newHeight}"
        _captureDimensions.value = newWidth to newHeight

        val oldReader = imageReader
        val nextReader = ImageReader.newInstance(newWidth, newHeight, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ reader ->
                handleNewImage(reader, captureWidth, captureHeight)
            }, captureHandler)
        }
        imageReader = nextReader
        vd.resize(newWidth, newHeight, newDensity)
        vd.surface = nextReader.surface
        runCatching { oldReader?.close() }
        pendingFrame.set(true)
    }

    private fun createDenseContrastPaint(denseMode: Boolean): Paint {
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (denseMode) {
            val satMatrix = ColorMatrix().apply { setSaturation(0.28f) }
            val c = 1.18f
            val t = -10f
            val contrastMatrix = ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            satMatrix.postConcat(contrastMatrix)
            paint.colorFilter = ColorMatrixColorFilter(satMatrix)
        }
        return paint
    }

    private fun buildScaledTile(
        source: Bitmap,
        cropX: Int,
        cropY: Int,
        cropW: Int,
        cropH: Int,
        scaleFactor: Float,
        paint: Paint
    ): OcrBitmapTile {
        val safeX = cropX.coerceIn(0, (source.width - 1).coerceAtLeast(0))
        val safeY = cropY.coerceIn(0, (source.height - 1).coerceAtLeast(0))
        val safeW = cropW.coerceIn(1, (source.width - safeX).coerceAtLeast(1))
        val safeH = cropH.coerceIn(1, (source.height - safeY).coerceAtLeast(1))
        val targetW = (safeW * scaleFactor).toInt().coerceAtLeast(1)
        val targetH = (safeH * scaleFactor).toInt().coerceAtLeast(1)
        val tileBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tileBitmap)
        val srcRect = android.graphics.Rect(safeX, safeY, safeX + safeW, safeY + safeH)
        val dstRect = android.graphics.Rect(0, 0, targetW, targetH)
        canvas.drawBitmap(source, srcRect, dstRect, paint)
        return OcrBitmapTile(
            bitmap = tileBitmap,
            coordScale = safeW.toFloat() / targetW.toFloat(),
            originOffsetX = safeX.toFloat(),
            originOffsetY = safeY.toFloat()
        )
    }

    private fun handleNewImage(reader: ImageReader?, screenWidth: Int, screenHeight: Int) {
        if (reader == null || screenWidth <= 0 || screenHeight <= 0) return

        if (isManualPaused) {
            pendingFrame.set(false)
            runCatching { reader.acquireLatestImage()?.close() }
            return
        }

        if (isProcessingFrame.get()) {
            pendingFrame.set(true)
            return
        }

        // Drop cadence during auto-pause ("Option chain not visible") to save battery
        val intervalMs = if (autoPausedNotVisible) AUTO_PAUSE_RECHECK_MS else _ocrIntervalMs.value
        val now = System.currentTimeMillis()
        val elapsed = now - lastProcessedMs
        if (elapsed < intervalMs) {
            pendingFrame.set(true)
            if (cooldownScheduled.compareAndSet(false, true)) {
                captureHandler?.postDelayed({
                    cooldownScheduled.set(false)
                    if (!isManualPaused && pendingFrame.compareAndSet(true, false)) {
                        handleNewImage(imageReader, captureWidth, captureHeight)
                    }
                }, (intervalMs - elapsed).coerceAtLeast(10L))
            }
            return
        }

        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        if (!isProcessingFrame.compareAndSet(false, true)) {
            image.close()
            pendingFrame.set(true)
            return
        }
        val tickStartMs = now
        lastProcessedMs = now
        pendingFrame.set(false)

        var fullBitmap: Bitmap? = null
        val tiles = mutableListOf<OcrBitmapTile>()
        val lockedSnapshot = lockedVolumeColumns
        val isDiscoveryPass =
            lockedSnapshot == null ||
                lockedSnapshot.screenWidth != screenWidth ||
                lockedSnapshot.screenHeight != screenHeight

        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenWidth
            val padPixels = if (rowPadding > 0 && pixelStride > 0) rowPadding / pixelStride else 0

            val rawCaptured = if (padPixels == 0) {
                Bitmap.createBitmap(screenWidth, screenHeight, Bitmap.Config.ARGB_8888).also {
                    it.copyPixelsFromBuffer(buffer)
                }
            } else {
                val rawBitmap = Bitmap.createBitmap(
                    screenWidth + padPixels,
                    screenHeight,
                    Bitmap.Config.ARGB_8888
                )
                rawBitmap.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, screenWidth, screenHeight)
                if (rawBitmap != cropped) rawBitmap.recycle()
                cropped
            }
            fullBitmap = rawCaptured

            // Protect banking / OTP / secure screens immediately
            if (isFrameProtectedBlack(rawCaptured)) {
                rawCaptured.recycle()
                fullBitmap = null
                lockedVolumeColumns = null
                autoPausedNotVisible = true
                _ocrState.value = OcrState.PROTECTED_CONTENT
                _recognitionStatus.value = RecognitionStatusState.OPTION_CHAIN_NOT_VISIBLE
                _recognizedNumbers.value = emptyList()
                _volumeStarBadges.value = emptyList()
                isProcessingFrame.set(false)
                return
            }

            val denseMode = denseTableOcrEnabled
            val paint = createDenseContrastPaint(denseMode)

            if (isDiscoveryPass) {
                // Header discovery pass ONLY (extracts STRIKE & VOLUME headers, discards everything else),
                // then immediately recycles full frame before running ML Kit.
                val maxDim = maxOf(screenWidth, screenHeight).toFloat()
                val headerCropH = if (autoPausedNotVisible) (screenHeight * 0.42f).toInt().coerceAtLeast(160) else screenHeight
                val discScale = minOf(1.1f, 1920f / maxDim.coerceAtLeast(1f))
                tiles += buildScaledTile(rawCaptured, 0, 0, screenWidth, headerCropH, discScale, paint)
                rawCaptured.recycle()
                fullBitmap = null
            } else {
                // Locked Volume-Only Crop Mode: crop ONLY Call Volume, Strike, and Put Volume vertical strips.
                // Nothing outside those 3 strips is passed to ML Kit OCR!
                val tinyTextDetected = denseMode && lastMedianTokenHeightPx in 1f..16.5f
                val stripScale = when {
                    tinyTextDetected -> 1.85f
                    denseMode && maxOf(screenWidth, screenHeight) < 2200 -> 1.45f
                    else -> 1.15f
                }

                val cols = listOfNotNull(
                    lockedSnapshot!!.callVol?.let {
                        val pad = maxOf(14, (it.right - it.left).toInt() / 4)
                        (it.left - pad).toInt() to (it.right + pad).toInt()
                    },
                    run {
                        val s = lockedSnapshot.strike
                        val pad = maxOf(10, (s.right - s.left).toInt() / 5)
                        (s.left - pad).toInt() to (s.right + pad).toInt()
                    },
                    lockedSnapshot.putVol?.let {
                        val pad = maxOf(14, (it.right - it.left).toInt() / 4)
                        (it.left - pad).toInt() to (it.right + pad).toInt()
                    }
                )

                for ((rawLeft, rawRight) in cols) {
                    val left = rawLeft.coerceIn(0, screenWidth - 2)
                    val right = rawRight.coerceIn(left + 1, screenWidth)
                    tiles += buildScaledTile(
                        source = rawCaptured,
                        cropX = left,
                        cropY = 0,
                        cropW = right - left,
                        cropH = screenHeight,
                        scaleFactor = stripScale,
                        paint = paint
                    )
                }

                // Immediately delete captured screen frame from memory BEFORE OCR runs
                rawCaptured.recycle()
                fullBitmap = null
            }
        } catch (_: Exception) {
            fullBitmap?.recycle()
            tiles.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
            isProcessingFrame.set(false)
            return
        } finally {
            image.close()
        }

        if (tiles.isEmpty()) {
            isProcessingFrame.set(false)
            return
        }

        serviceScope.launch {
            try {
                val allNumbers = mutableListOf<RecognizedNumber>()
                val allHeaders = mutableListOf<OcrHeaderToken>()
                val exclusions = _overlayExclusionZones.value

                for (tile in tiles) {
                    val frame = ocrProcessor.processFrameWithHeaders(
                        bitmap = tile.bitmap,
                        overlayExclusionZones = exclusions,
                        coordScale = tile.coordScale,
                        originOffsetX = tile.originOffsetX,
                        originOffsetY = tile.originOffsetY,
                        discoveryOnly = isDiscoveryPass
                    )
                    allNumbers += frame.numbers
                    allHeaders += frame.headers
                }

                if (isDiscoveryPass) {
                    val discovered = OptionChainTracker.detectLockedVolumeColumns(
                        headers = allHeaders,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight
                    )
                    if (discovered != null) {
                        lockedVolumeColumns = discovered
                        lockedTokenHeightPx = 0f
                        consecutiveMissedFrames = 0
                        autoPausedNotVisible = false
                        _strikeHeaderBounds.value = ScreenRect(
                            discovered.strike.left,
                            0f,
                            discovered.strike.right,
                            40f
                        )
                        _recognitionStatus.value = RecognitionStatusState.RECOGNITION_ON
                        if (!isManualPaused) _ocrState.value = OcrState.RUNNING
                        // Immediately schedule locked-column crop pass
                        pendingFrame.set(true)
                    } else {
                        consecutiveMissedFrames++
                        if (consecutiveMissedFrames >= 2) {
                            autoPausedNotVisible = true
                            _ocrState.value = OcrState.PAUSED
                            _recognitionStatus.value = RecognitionStatusState.OPTION_CHAIN_NOT_VISIBLE
                            _recognizedNumbers.value = emptyList()
                            _optionChainSnapshot.value = null
                            _volumeStarBadges.value = emptyList()
                            _strikeHeaderBounds.value = null
                        }
                    }
                } else {
                    val mergedNumbers = if (tiles.size > 1) {
                        ocrProcessor.deduplicateNumbers(allNumbers)
                    } else {
                        allNumbers
                    }

                    val currentMedianH = if (mergedNumbers.isNotEmpty()) {
                        val sortedH = mergedNumbers.map { it.bounds.height }.sorted()
                        sortedH[sortedH.size / 2]
                    } else {
                        0f
                    }
                    lastMedianTokenHeightPx = currentMedianH

                    // Detect browser pinch/zoom change -> unlock so next frame re-discovers columns cleanly
                    val zoomChanged = lockedTokenHeightPx > 1f &&
                        currentMedianH > 1f &&
                        abs(currentMedianH - lockedTokenHeightPx) / lockedTokenHeightPx > 0.24f
                    if (zoomChanged) {
                        lockedVolumeColumns = null
                        lockedTokenHeightPx = 0f
                        pendingFrame.set(true)
                        return@launch
                    } else if (lockedTokenHeightPx <= 1f && currentMedianH > 1f) {
                        lockedTokenHeightPx = currentMedianH
                    }

                    val snapshot = OptionChainTracker.extractSnapshot(
                        numbers = mergedNumbers,
                        headers = allHeaders,
                        lockedColumns = lockedSnapshot,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight
                    )
                    _optionChainSnapshot.value = snapshot
                    _ignoredOtherTokensCount.value = snapshot.ignoredOtherColumnTokens

                    if (snapshot.detected) {
                        consecutiveMissedFrames = 0
                        autoPausedNotVisible = false
                        val (volumeOnlyNumbers, _) = OptionChainTracker.filterNumbersToLockedColumns(
                            mergedNumbers,
                            snapshot.lockedColumns ?: lockedSnapshot!!
                        )
                        _recognizedNumbers.value = volumeOnlyNumbers

                        val nowMs = System.currentTimeMillis()
                        val sig = snapshot.rows.joinToString("|") {
                            "${it.strike}:${it.call.volume}:${it.put.volume}"
                        }
                        if (sig.isNotEmpty() && sig != lastDataSignature) {
                            lastDataSignature = sig
                            _lastDataUpdatedMs.value = nowMs
                        }

                        if (volumeStarsEnabled) {
                            val tickRes = OptionChainTracker.computeVolumeGainTick(volumeTrackerState, snapshot)
                            volumeTrackerState = tickRes.nextState
                            _volumeStarBadges.value = tickRes.badges
                            if (tickRes.changed) {
                                _volumeGainLogs.value = tickRes.nextState.logs
                            }
                        } else {
                            volumeTrackerState = OptionChainTracker.State()
                            _volumeStarBadges.value = emptyList()
                        }

                        _lastTickDelayMs.value = (System.currentTimeMillis() - tickStartMs).coerceAtLeast(1L)
                        _recognitionStatus.value = OptionChainTracker.evaluateStatus(
                            ocrActive = !isManualPaused,
                            detected = true,
                            autoPausedNotVisible = false
                        )
                        if (!isManualPaused) _ocrState.value = OcrState.RUNNING
                    } else {
                        // Missed option chain rows inside locked strips -> unlock to re-detect scroll/switch
                        consecutiveMissedFrames++
                        lockedVolumeColumns = null
                        if (consecutiveMissedFrames >= 2) {
                            autoPausedNotVisible = true
                            _ocrState.value = OcrState.PAUSED
                            _recognitionStatus.value = RecognitionStatusState.OPTION_CHAIN_NOT_VISIBLE
                            _recognizedNumbers.value = emptyList()
                            _volumeStarBadges.value = emptyList()
                        } else {
                            pendingFrame.set(true)
                        }
                    }
                }
            } catch (_: Exception) {
                _ocrState.value = OcrState.ERROR
                _recognitionStatus.value = RecognitionStatusState.NOT_DETECTED
            } finally {
                // Recycle all temporary cropped tile bitmaps immediately
                tiles.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
                isProcessingFrame.set(false)
                if (!isManualPaused && pendingFrame.compareAndSet(true, false)) {
                    captureHandler?.post {
                        handleNewImage(imageReader, captureWidth, captureHeight)
                    }
                }
            }
        }
    }

    private fun isFrameProtectedBlack(bitmap: Bitmap): Boolean {
        val stepX = (bitmap.width / 8).coerceAtLeast(1)
        val stepY = (bitmap.height / 8).coerceAtLeast(1)
        for (x in stepX until bitmap.width step stepX) {
            for (y in stepY until bitmap.height step stepY) {
                if ((bitmap.getPixel(x, y) and 0x00FFFFFF) != 0) {
                    return false
                }
            }
        }
        return true
    }

    private fun stopCaptureGracefully(nextState: OcrState) {
        _ocrState.value = nextState
        isManualPaused = false
        autoPausedNotVisible = false
        lockedVolumeColumns = null
        consecutiveMissedFrames = 0
        _recognizedNumbers.value = emptyList()
        _strikeHeaderBounds.value = null
        _optionChainSnapshot.value = null
        _volumeStarBadges.value = emptyList()
        _recognitionStatus.value = RecognitionStatusState.NOT_DETECTED
        _activeResolution.value = ""
        pendingFrame.set(false)
        cooldownScheduled.set(false)
        captureHandler?.removeCallbacksAndMessages(null)
        displayListener?.let { listener ->
            runCatching { displayManager?.unregisterDisplayListener(listener) }
        }
        displayListener = null
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
        captureThread?.quitSafely()
        captureThread = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FloatCalc Volume Recognition",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active while FloatCalc reads Option Chain Volume columns locally on device."
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FloatCalc Recognition ON")
            .setContentText("Reading Option Chain Volume columns only. Zero frames saved, offline.")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
            .build()
    }

    override fun onDestroy() {
        stopCaptureGracefully(OcrState.IDLE)
        ocrProcessor.close()
        serviceScope.cancel()
        super.onDestroy()
    }
}
