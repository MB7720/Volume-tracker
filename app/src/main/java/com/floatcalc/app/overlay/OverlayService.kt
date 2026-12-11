package com.floatcalc.app.overlay

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.location.Geocoder
import android.location.LocationManager
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.floatcalc.app.data.FloatCalcDatabase
import com.floatcalc.app.data.FloatCalcPreferences
import com.floatcalc.app.data.SavedCalculationEntity
import com.floatcalc.app.domain.SubtractionEngine
import com.floatcalc.app.domain.model.ArrowCalculation
import com.floatcalc.app.domain.model.FloatCalcSettings
import com.floatcalc.app.domain.model.FreehandStroke
import com.floatcalc.app.domain.model.OcrState
import com.floatcalc.app.domain.model.OverlayInteractionMode
import com.floatcalc.app.domain.model.OverlayToolMode
import com.floatcalc.app.domain.model.Point2D
import com.floatcalc.app.domain.model.RecognitionStatusState
import com.floatcalc.app.domain.model.RecognizedNumber
import com.floatcalc.app.domain.model.ScreenRect
import com.floatcalc.app.domain.model.ToolColorPalette
import com.floatcalc.app.service.ScreenCaptureService
import com.floatcalc.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW = "com.floatcalc.app.overlay.SHOW"
        const val ACTION_HIDE = "com.floatcalc.app.overlay.HIDE"

        private val _mode = MutableStateFlow(OverlayInteractionMode.HIDDEN)
        val mode: StateFlow<OverlayInteractionMode> = _mode.asStateFlow()

        private val _arrows = MutableStateFlow<List<ArrowCalculation>>(emptyList())
        val arrows: StateFlow<List<ArrowCalculation>> = _arrows.asStateFlow()

        private val _strokes = MutableStateFlow<List<FreehandStroke>>(emptyList())
        val strokes: StateFlow<List<FreehandStroke>> = _strokes.asStateFlow()

        private val _settings = MutableStateFlow(FloatCalcSettings())
        val settingsState: StateFlow<FloatCalcSettings> = _settings.asStateFlow()

        fun updateSettings(updated: FloatCalcSettings) {
            _settings.value = updated
        }
    }

    private data class HistoryEntry(
        val arrows: List<ArrowCalculation>,
        val strokes: List<FreehandStroke>
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private lateinit var prefs: FloatCalcPreferences

    private lateinit var canvasView: ArrowOverlayView
    private lateinit var canvasParams: WindowManager.LayoutParams

    private lateinit var fabView: ImageView
    private lateinit var fabParams: WindowManager.LayoutParams

    private lateinit var toolbarView: LinearLayout
    private lateinit var toolbarParams: WindowManager.LayoutParams

    private lateinit var statusBarView: LinearLayout
    private lateinit var statusBarParams: WindowManager.LayoutParams
    private lateinit var statusDotView: View
    private lateinit var statusTextView: TextView
    private lateinit var statusStopBtn: Button
    private lateinit var clockTextView: TextView

    private lateinit var colorPopupView: LinearLayout
    private lateinit var colorPopupParams: WindowManager.LayoutParams
    private lateinit var colorPopupTitle: TextView
    private lateinit var colorSwatchesRow: LinearLayout

    private lateinit var gearPopupView: LinearLayout
    private lateinit var gearPopupParams: WindowManager.LayoutParams
    private lateinit var gearStarPreview: TextView
    private lateinit var gearStarSeek: SeekBar
    private lateinit var gearSnapLabel: TextView
    private lateinit var gearSnapSeek: SeekBar
    private lateinit var gearClockLabel: TextView
    private lateinit var gearClockSeek: SeekBar
    private lateinit var gearRecentContainer: LinearLayout

    private var settings = _settings.value
    private var activeToolMode = OverlayToolMode.ARROW
    private var activeColorMenu: String? = null // "write" or "draw"
    private var gearPopupOpen = false
    private var isToolbarVertical = false
    private var dockedToolbarEdge: String? = null

    private lateinit var toolbarDragHandle: TextView
    private lateinit var toolbarScrollView: HorizontalScrollView
    private lateinit var toolbarButtonsContainer: LinearLayout
    private lateinit var toolbarDockTab: TextView

    private val modeButtons = mutableMapOf<String, Button>()
    private var recActionBtn: Button? = null
    private var recStopBtn: Button? = null
    private var liveToggleBtn: Button? = null
    private var starsToggleBtn: Button? = null
    private var resultsToggleBtn: Button? = null

    private var latestStrikeHeaderBounds: ScreenRect? = null
    private var locationAreaCityLabel: String = "Local"
    private var clockTickerJob: Job? = null
    private var recentCalcCache: List<SavedCalculationEntity> = emptyList()

    private val undoStack = ArrayDeque<HistoryEntry>()
    private val redoStack = ArrayDeque<HistoryEntry>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = FloatCalcPreferences(this)
        val savedSettings = prefs.loadSettings()
        _settings.value = savedSettings
        settings = savedSettings

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        initCanvasOverlay()
        initTopStatusAndClockStrip()
        initFloatingButton()
        initCompactToolbar()
        initColorPopup()
        initGearPopup()
        refreshCachedLocationLabel()
        startClockTicker()
        observeLiveOcr()
    }

    private fun displayBounds(): Rect = windowManager.maximumWindowMetrics.bounds

    private fun safeSystemInsets(): android.graphics.Insets =
        windowManager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
            android.view.WindowInsets.Type.systemBars()
        )

    private fun displayDensity(): Float =
        (resources.configuration.densityDpi.takeIf { it > 0 } ?: 320) / 160f

    private fun reclampOverlaysToBounds() {
        val bounds = displayBounds()
        val insets = safeSystemInsets()
        val minX = insets.left + 8
        val minY = insets.top + 8
        val maxRight = (bounds.width() - insets.right - 8).coerceAtLeast(minX + 48)
        val maxBottom = (bounds.height() - insets.bottom - 12).coerceAtLeast(minY + 48)

        val fabW = fabView.width.takeIf { it > 0 } ?: fabParams.width.coerceAtLeast(64)
        val fabH = fabView.height.takeIf { it > 0 } ?: fabParams.height.coerceAtLeast(64)
        fabParams.x = fabParams.x.coerceIn(minX, (maxRight - fabW).coerceAtLeast(minX))
        fabParams.y = fabParams.y.coerceIn(minY, (maxBottom - fabH).coerceAtLeast(minY))
        runCatching { windowManager.updateViewLayout(fabView, fabParams) }

        val edge = dockedToolbarEdge
        if (edge != null) {
            dockToolbarToSide(edge)
        } else {
            val tbW = toolbarView.width.takeIf { it > 0 } ?: (bounds.width() / 2)
            val tbH = toolbarView.height.takeIf { it > 0 } ?: 72
            toolbarParams.x = toolbarParams.x.coerceIn(minX, (maxRight - tbW).coerceAtLeast(minX))
            toolbarParams.y = toolbarParams.y.coerceIn(minY, (maxBottom - tbH).coerceAtLeast(minY))
            runCatching { windowManager.updateViewLayout(toolbarView, toolbarParams) }
        }
        repositionPopups()
        updateExclusionZones()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        toolbarView.post { reclampOverlaysToBounds() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                _mode.value = OverlayInteractionMode.HIDDEN
                canvasView.visibility = View.GONE
                statusBarView.visibility = View.GONE
                toolbarView.visibility = View.GONE
                fabView.visibility = View.GONE
                colorPopupView.visibility = View.GONE
                gearPopupView.visibility = View.GONE
                activeColorMenu = null
                gearPopupOpen = false
            }
            else -> {
                _mode.value = OverlayInteractionMode.NORMAL_PASS_THROUGH
                canvasView.visibility = View.VISIBLE
                statusBarView.visibility = View.VISIBLE
                fabView.visibility = View.VISIBLE
                toolbarView.visibility = View.VISIBLE
                if (dockedToolbarEdge != null) {
                    expandDockedToolbar()
                }
                toolbarView.post { reclampOverlaysToBounds() }
                applyCanvasTouchMode(drawing = false)
                refreshCachedLocationLabel()
            }
        }
        return START_STICKY
    }

    private fun overlayWindowType(): Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun persistUpdatedSettings(next: FloatCalcSettings) {
        settings = next
        _settings.value = next
        prefs.saveSettings(next)
    }

    private fun initCanvasOverlay() {
        canvasView = ArrowOverlayView(this).apply {
            snappingRadiusPx = settings.snappingRadiusPx
            arrowStrokeWidthPx = settings.arrowStrokeWidthPx
            resultTextSizeSp = settings.resultTextSizeSp.toFloat()
            outputFormat = settings.outputFormat
            showPositivePlusSign = settings.showPositivePlusSign
            drawColorHex = settings.drawColorHex
            writeColorHex = settings.writeColorHex
            volumeStarsEnabled = settings.volumeGainStarsEnabled
            starSizePercent = settings.starSizePercent

            onArrowCompleted = { startNum, endNum ->
                if (startNum.isLowConfidence || endNum.isLowConfidence) {
                    Toast.makeText(
                        this@OverlayService,
                        "Low OCR confidence detected (${startNum.rawText} / ${endNum.rawText}). Tap arrow in host app to verify.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                if (!showResults) {
                    showResults = true
                    updateToolbarModeHighlight()
                }
                pushHistory(HistoryEntry(_arrows.value, _strokes.value))
                val strikeCol = SubtractionEngine.detectStrikeColumn(recognizedNumbers, latestStrikeHeaderBounds)
                val next = SubtractionEngine.buildArrowCalculation(
                    startNumber = startNum,
                    endNumber = endNum,
                    existingArrows = _arrows.value,
                    outputFormat = settings.outputFormat,
                    includePositivePlus = settings.showPositivePlusSign,
                    liveTracking = settings.liveTrackingDefault,
                    allNumbers = recognizedNumbers,
                    viewportWidth = width.takeIf { it > 0 }?.toFloat(),
                    strikeColumn = strikeCol,
                    viewportHeight = height.takeIf { it > 0 }?.toFloat()
                )
                _arrows.value = _arrows.value + next
                arrows = _arrows.value
                selectedArrowId = next.id
            }
            onArrowMissingEndpoint = { msg ->
                Toast.makeText(this@OverlayService, msg, Toast.LENGTH_SHORT).show()
            }
            onStrokeCompleted = { points ->
                if (points.size >= 2) {
                    pushHistory(HistoryEntry(_arrows.value, _strokes.value))
                    val stroke = FreehandStroke(
                        id = "stroke_${System.currentTimeMillis()}",
                        points = points,
                        colorHex = settings.writeColorHex,
                        widthPx = maxOf(4f, settings.arrowStrokeWidthPx * 1.8f)
                    )
                    _strokes.value = _strokes.value + stroke
                    strokes = _strokes.value
                }
            }
            onEraseTargets = { hitArrowIds, hitStrokeIds, pushSnapshot ->
                if (hitArrowIds.isNotEmpty() || hitStrokeIds.isNotEmpty()) {
                    if (pushSnapshot) {
                        pushHistory(HistoryEntry(_arrows.value, _strokes.value))
                    }
                    if (hitArrowIds.isNotEmpty()) {
                        val arrowSet = hitArrowIds.toSet()
                        _arrows.value = _arrows.value.filterNot { it.id in arrowSet }
                        arrows = _arrows.value
                        if (selectedArrowId in arrowSet) {
                            selectedArrowId = null
                        }
                    }
                    if (hitStrokeIds.isNotEmpty()) {
                        val strokeSet = hitStrokeIds.toSet()
                        _strokes.value = _strokes.value.filterNot { it.id in strokeSet }
                        strokes = _strokes.value
                    }
                }
            }
            onEndpointRetargeted = { arrowId, isStart, newNumber ->
                pushHistory(HistoryEntry(_arrows.value, _strokes.value))
                val vw = width.takeIf { it > 0 }?.toFloat()
                val vh = height.takeIf { it > 0 }?.toFloat()
                val strikeCol = SubtractionEngine.detectStrikeColumn(recognizedNumbers, latestStrikeHeaderBounds)
                val existing = _arrows.value
                _arrows.value = existing.mapIndexed { idx, arrow ->
                    if (arrow.id != arrowId) arrow
                    else {
                        val sNum = if (isStart) newNumber else arrow.startNumber
                        val eNum = if (isStart) arrow.endNumber else newNumber
                        val diff = SubtractionEngine.subtract(sNum.value, eNum.value)
                        val isPct = sNum.isPercentage && eNum.isPercentage
                        val formatted = SubtractionEngine.formatResult(
                            diff,
                            settings.outputFormat,
                            settings.showPositivePlusSign,
                            isPercentage = isPct
                        )
                        val arcLane = existing.take(idx).count { it.isArc }
                        val geom = SubtractionEngine.computeSmartArrowGeometry(
                            startBounds = sNum.bounds,
                            endBounds = eNum.bounds,
                            allNumbers = recognizedNumbers,
                            startId = sNum.id,
                            endId = eNum.id,
                            pad = 4f,
                            viewportWidth = vw,
                            sameColLaneIndex = arcLane,
                            strikeColumn = strikeCol
                        )
                        val updated = arrow.copy(
                            startNumber = sNum,
                            endNumber = eNum,
                            startPoint = geom.startPoint,
                            endPoint = geom.endPoint,
                            controlPoint = geom.controlPoint,
                            waypoints = geom.waypoints,
                            isArc = geom.isArc,
                            difference = diff,
                            formattedResult = formatted
                        )
                        val others = existing.filterIndexed { oIdx, _ -> oIdx != idx }
                        SubtractionEngine.resolveLabelCollision(updated, others, recognizedNumbers, vw, strikeCol, vh)
                    }
                }
                arrows = _arrows.value
            }
        }

        canvasParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        canvasView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val wChanged = (right - left) != (oldRight - oldLeft)
            val hChanged = (bottom - top) != (oldBottom - oldTop)
            if (wChanged || hChanged) {
                canvasView.post { reclampOverlaysToBounds() }
            }
        }
        windowManager.addView(canvasView, canvasParams)
    }

    private fun initTopStatusAndClockStrip() {
        statusBarView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 18f
                setColor(0xDD0F172A.toInt())
                setStroke(2, 0xFF334155.toInt())
            }
            setPadding(16, 6, 16, 6)
        }

        statusDotView = View(this).apply {
            val sz = (8 * displayDensity()).toInt().coerceAtLeast(10)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                marginEnd = 10
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF94A3B8.toInt())
            }
        }

        statusTextView = TextView(this).apply {
            text = "Not detected"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 10, 0)
        }

        statusStopBtn = Button(this).apply {
            text = "Stop"
            textSize = 10f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 10f
                setColor(0xFFDC2626.toInt())
            }
            setPadding(12, 2, 12, 2)
            visibility = View.GONE
            setOnClickListener {
                startService(Intent(this@OverlayService, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_STOP
                })
            }
        }

        clockTextView = TextView(this).apply {
            text = ""
            textSize = 11f
            setTextColor(0xFFBAE6FD.toInt())
            setPadding(12, 0, 0, 0)
            visibility = if (settings.liveClockEnabled) View.VISIBLE else View.GONE
        }

        statusBarView.addView(statusDotView)
        statusBarView.addView(statusTextView)
        statusBarView.addView(statusStopBtn)
        statusBarView.addView(clockTextView)

        statusBarParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (8 * displayDensity()).toInt()
        }
        windowManager.addView(statusBarView, statusBarParams)
    }

    private fun refreshCachedLocationLabel() {
        val cachedArea = prefs.loadLocationArea()
        val cachedCity = prefs.loadLocationCity()
        if (!cachedCity.isNullOrBlank()) {
            locationAreaCityLabel = if (!cachedArea.isNullOrBlank() && cachedArea != cachedCity) {
                "$cachedArea, $cachedCity"
            } else {
                cachedCity
            }
        }
        val hasCoarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCoarse) return

        scope.launch(Dispatchers.IO) {
            runCatching {
                val lm = getSystemService(LOCATION_SERVICE) as LocationManager
                val providers = lm.getProviders(true)
                val loc = providers.firstNotNullOfOrNull { lm.getLastKnownLocation(it) } ?: return@runCatching
                @Suppress("DEPRECATION")
                val list = Geocoder(this@OverlayService, Locale.getDefault())
                    .getFromLocation(loc.latitude, loc.longitude, 1)
                val addr = list?.firstOrNull()
                val area = addr?.subLocality ?: addr?.thoroughfare
                val city = addr?.locality ?: addr?.subAdminArea ?: addr?.adminArea
                if (!city.isNullOrBlank()) {
                    prefs.saveLocationCache(area, city)
                    withContext(Dispatchers.Main) {
                        locationAreaCityLabel = if (!area.isNullOrBlank() && area != city) "$area, $city" else city
                    }
                }
            }
        }
    }

    private fun startClockTicker() {
        clockTickerJob?.cancel()
        clockTickerJob = scope.launch {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            while (isActive) {
                if (settings.liveClockEnabled) {
                    clockTextView.visibility = View.VISIBLE
                    clockTextView.textSize = 11f * (settings.clockSizePercent.coerceIn(70, 150) / 100f)
                    clockTextView.text = "| ${fmt.format(Date())} · $locationAreaCityLabel"
                } else {
                    clockTextView.visibility = View.GONE
                }
                delay(1000L)
            }
        }
    }

    private fun createPenDrawable(): Drawable = object : Drawable() {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val s = minOf(w, h)
            val ox = b.left + (w - s) / 2f
            val oy = b.top + (h - s) / 2f
            strokePaint.strokeWidth = (s * 0.11f).coerceAtLeast(2.5f)

            val path = Path().apply {
                moveTo(ox + s * 0.72f, oy + s * 0.16f)
                lineTo(ox + s * 0.84f, oy + s * 0.28f)
                lineTo(ox + s * 0.34f, oy + s * 0.78f)
                lineTo(ox + s * 0.16f, oy + s * 0.84f)
                lineTo(ox + s * 0.22f, oy + s * 0.66f)
                close()
            }
            canvas.drawPath(path, strokePaint)
            canvas.drawLine(
                ox + s * 0.60f, oy + s * 0.28f,
                ox + s * 0.72f, oy + s * 0.40f,
                strokePaint
            )
        }

        override fun setAlpha(alpha: Int) {
            strokePaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            strokePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun initFloatingButton() {
        fabView = ImageView(this).apply {
            setImageDrawable(createPenDrawable())
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Draw"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF0F172A.toInt())
                setStroke(4, 0xFF2563EB.toInt())
            }
        }

        fabParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 32
            y = 320
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        fabView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = fabParams.x
                    initialY = fabParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val bounds = displayBounds()
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    val maxX = (bounds.width() - fabView.width).coerceAtLeast(0)
                    val maxY = (bounds.height() - fabView.height).coerceAtLeast(0)
                    fabParams.x = (initialX + dx).coerceIn(0, maxX)
                    fabParams.y = (initialY + dy).coerceIn(0, maxY)
                    windowManager.updateViewLayout(fabView, fabParams)
                    updateExclusionZones()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleDrawingMode()
                    true
                }
                else -> false
            }
        }
        windowManager.addView(fabView, fabParams)
        applyFabSize(settings.drawButtonSizeDp)
    }

    private fun applyFabSize(sizeDp: Int) {
        val density = displayDensity()
        val px = (sizeDp.coerceIn(28, 76) * density).toInt()
        val pad = (px * 0.27f).toInt().coerceAtLeast(8)
        fabParams.width = px
        fabParams.height = px
        fabView.setPadding(pad, pad, pad, pad)
        runCatching { windowManager.updateViewLayout(fabView, fabParams) }
    }

    private fun makeToolbarButton(label: String, textColor: Int = Color.WHITE, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(textColor)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(12, 6, 12, 6)
            setOnClickListener { onClick() }
        }
    }

    private fun initCompactToolbar() {
        val bounds = displayBounds()
        val density = displayDensity()
        toolbarView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 24f
                setColor(0xEE0F172A.toInt())
            }
            setPadding(10, 6, 10, 6)
        }

        toolbarDragHandle = TextView(this).apply {
            text = "⋮⋮"
            textSize = 14f
            setTextColor(0xFF94A3B8.toInt())
            setPadding(14, 8, 14, 8)
        }

        toolbarDockTab = TextView(this).apply {
            text = "✎"
            textSize = 14f
            setTextColor(0xFF60A5FA.toInt())
            setPadding(14, 10, 14, 10)
            visibility = View.GONE
        }

        toolbarScrollView = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                weight = 1f
            }
        }

        toolbarButtonsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        modeButtons.clear()

        val drawBtn = makeToolbarButton("Draw") {
            toggleColorPopup(null)
            selectToolMode(OverlayToolMode.ARROW)
        }
        val writeBtn = makeToolbarButton("Write") {
            val wasActive = _mode.value == OverlayInteractionMode.DRAWING && activeToolMode == OverlayToolMode.WRITE
            selectToolMode(OverlayToolMode.WRITE)
            toggleColorPopup(if (wasActive && activeColorMenu == "write") null else "write")
        }
        val eraseBtn = makeToolbarButton("Erase") {
            toggleColorPopup(null)
            selectToolMode(OverlayToolMode.ERASE)
        }
        val doneBtn = makeToolbarButton("Interact") {
            toggleColorPopup(null)
            applyCanvasTouchMode(false)
        }

        modeButtons["Draw"] = drawBtn
        modeButtons["Write"] = writeBtn
        modeButtons["Erase"] = eraseBtn
        modeButtons["Interact"] = doneBtn

        recActionBtn = makeToolbarButton("Rec", 0xFF86EFAC.toInt()) {
            when (ScreenCaptureService.ocrState.value) {
                OcrState.RUNNING -> startService(Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_PAUSE
                })
                OcrState.PAUSED -> startService(Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_RESUME
                })
                else -> {
                    Toast.makeText(this, "Approve screen capture permission in FloatCalc.", Toast.LENGTH_SHORT).show()
                    startActivity(Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    })
                }
            }
        }

        recStopBtn = makeToolbarButton("Stop", 0xFFFDA4AF.toInt()) {
            startService(Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_STOP
            })
        }

        liveToggleBtn = makeToolbarButton("Live") {
            val next = settings.copy(liveTrackingDefault = !settings.liveTrackingDefault)
            persistUpdatedSettings(next)
            updateToolbarModeHighlight()
        }

        starsToggleBtn = makeToolbarButton("Stars") {
            val next = settings.copy(volumeGainStarsEnabled = !settings.volumeGainStarsEnabled)
            persistUpdatedSettings(next)
            ScreenCaptureService.updateVolumeStarsEnabled(next.volumeGainStarsEnabled)
            canvasView.volumeStarsEnabled = next.volumeGainStarsEnabled
            if (!next.volumeGainStarsEnabled) canvasView.volumeStarBadges = emptyList()
            updateToolbarModeHighlight()
        }

        resultsToggleBtn = makeToolbarButton("Results") {
            canvasView.showResults = !canvasView.showResults
            updateToolbarModeHighlight()
        }

        val orderedButtons = listOf(
            drawBtn,
            writeBtn,
            eraseBtn,
            doneBtn,
            recActionBtn!!,
            recStopBtn!!,
            liveToggleBtn!!,
            starsToggleBtn!!,
            makeToolbarButton("Undo") { undo() },
            makeToolbarButton("Redo") { redo() },
            makeToolbarButton("Del") { deleteSelected() },
            makeToolbarButton("Clear All", 0xFFFDA4AF.toInt()) { clearAll() },
            resultsToggleBtn!!,
            makeToolbarButton("Hide") {
                canvasView.visibility = if (canvasView.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            },
            makeToolbarButton("⚙") { toggleGearPopup() },
            makeToolbarButton("↔") {
                isToolbarVertical = !isToolbarVertical
                toolbarView.orientation = if (isToolbarVertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                toolbarButtonsContainer.orientation = toolbarView.orientation
                windowManager.updateViewLayout(toolbarView, toolbarParams)
                updateExclusionZones()
            },
            makeToolbarButton("Dock") { dockToolbarToNearestSide() },
            makeToolbarButton("Close", 0xFFFCA5A5.toInt()) {
                startService(Intent(this, OverlayService::class.java).apply { action = ACTION_HIDE })
            }
        )

        orderedButtons.forEach { toolbarButtonsContainer.addView(it) }
        toolbarScrollView.addView(toolbarButtonsContainer)

        toolbarView.addView(toolbarDragHandle)
        toolbarView.addView(toolbarDockTab)
        toolbarView.addView(toolbarScrollView)

        val insets = safeSystemInsets()
        val safeW = (bounds.width() - insets.left - insets.right).coerceAtLeast(240)
        val minX = insets.left + 8
        val minY = insets.top + 8
        val defaultX = (insets.left + safeW / 12).coerceAtLeast(minX)
        val defaultY = (bounds.height() - insets.bottom - (96 * density).toInt()).coerceAtLeast(minY + 120)
        val maxStartX = (bounds.width() - insets.right - 220).coerceAtLeast(minX)
        val maxStartY = (bounds.height() - insets.bottom - 84).coerceAtLeast(minY)
        toolbarParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.loadToolbarX(defaultX).coerceIn(minX, maxStartX)
            y = prefs.loadToolbarY(defaultY).coerceIn(minY, maxStartY)
        }

        attachToolbarDragListener(toolbarDragHandle, expandOnTap = false)
        attachToolbarDragListener(toolbarDockTab, expandOnTap = true)

        windowManager.addView(toolbarView, toolbarParams)
        prefs.loadDockedEdge()?.let { dockToolbarToSide(it) }
        toolbarView.post { reclampOverlaysToBounds() }
        applyToolbarScale(
            settings.toolbarScalePercent,
            settings.writeButtonScalePercent,
            settings.eraseButtonScalePercent
        )
        updateToolbarModeHighlight()
    }

    private fun initColorPopup() {
        colorPopupView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 20f
                setColor(0xF00F172A.toInt())
                setStroke(2, 0xFF334155.toInt())
            }
            setPadding(16, 10, 16, 10)
            visibility = View.GONE
        }

        colorPopupTitle = TextView(this).apply {
            text = "Text Colour"
            textSize = 11f
            setTextColor(0xFFCBD5E1.toInt())
            setPadding(0, 0, 12, 0)
        }

        val swatchScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        colorSwatchesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        swatchScroll.addView(colorSwatchesRow)

        colorPopupView.addView(colorPopupTitle)
        colorPopupView.addView(swatchScroll)

        colorPopupParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 180
        }
        windowManager.addView(colorPopupView, colorPopupParams)
    }

    private fun toggleColorPopup(target: String?) {
        activeColorMenu = target
        if (target == null) {
            colorPopupView.visibility = View.GONE
            return
        }
        gearPopupOpen = false
        gearPopupView.visibility = View.GONE

        colorPopupTitle.text = if (target == "write") "Text Colour" else "Arrow Colour"
        val currentHex = if (target == "write") settings.writeColorHex else settings.drawColorHex
        val density = displayDensity()
        val circlePx = (28 * density).toInt().coerceAtLeast(48)

        colorSwatchesRow.removeAllViews()
        ToolColorPalette.COLORS.forEach { option ->
            val selected = option.colorHex == currentHex
            val btn = Button(this).apply {
                text = if (selected) "✓" else ""
                textSize = 13f
                setTextColor(Color.WHITE)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(circlePx, circlePx).apply {
                    marginEnd = 10
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(option.colorHex.toInt())
                    setStroke(if (selected) 5 else 2, if (selected) Color.WHITE else 0x66FFFFFF)
                }
                setOnClickListener {
                    val updated = if (target == "write") {
                        settings.copy(writeColorHex = option.colorHex)
                    } else {
                        settings.copy(drawColorHex = option.colorHex)
                    }
                    persistUpdatedSettings(updated)
                    canvasView.drawColorHex = updated.drawColorHex
                    canvasView.writeColorHex = updated.writeColorHex
                    toggleColorPopup(null)
                }
            }
            colorSwatchesRow.addView(btn)
        }
        repositionPopups()
        colorPopupView.visibility = View.VISIBLE
    }

    private fun initGearPopup() {
        val density = displayDensity()
        gearPopupView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 20f
                setColor(0xF20F172A.toInt())
                setStroke(2, 0xFF334155.toInt())
            }
            setPadding(24, 18, 24, 18)
            visibility = View.GONE
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "Toolbar Settings"
            textSize = 13f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = makeToolbarButton("✕", 0xFF94A3B8.toInt()) { toggleGearPopup(false) }
        headerRow.addView(title)
        headerRow.addView(closeBtn)

        gearStarPreview = TextView(this).apply {
            text = "Star Size (${settings.starSizePercent}%):  *** ** *"
            textSize = 12f
            setTextColor(0xFFFBBF24.toInt())
            setPadding(0, 12, 0, 4)
        }
        gearStarSeek = SeekBar(this).apply {
            max = 130
            progress = (settings.starSizePercent - 70).coerceIn(0, 130)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val pct = (70 + p).coerceIn(70, 200)
                    gearStarPreview.text = "Star Size ($pct%):  *** ** *"
                    gearStarPreview.textSize = 12f * (pct / 100f)
                    if (fromUser) {
                        val updated = settings.copy(starSizePercent = pct)
                        persistUpdatedSettings(updated)
                        canvasView.starSizePercent = pct
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }

        gearSnapLabel = TextView(this).apply {
            text = "Snapping Radius: ${settings.snappingRadiusPx.toInt()} px"
            textSize = 11f
            setTextColor(0xFFCBD5E1.toInt())
            setPadding(0, 12, 0, 4)
        }
        gearSnapSeek = SeekBar(this).apply {
            max = 96
            progress = (settings.snappingRadiusPx.toInt() - 24).coerceIn(0, 96)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val px = (24 + p).toFloat()
                    gearSnapLabel.text = "Snapping Radius: ${px.toInt()} px"
                    if (fromUser) {
                        val updated = settings.copy(snappingRadiusPx = px)
                        persistUpdatedSettings(updated)
                        canvasView.snappingRadiusPx = px
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }

        gearClockLabel = TextView(this).apply {
            text = "Clock Size: ${settings.clockSizePercent}%"
            textSize = 11f
            setTextColor(0xFFBAE6FD.toInt())
            setPadding(0, 12, 0, 4)
        }
        gearClockSeek = SeekBar(this).apply {
            max = 80
            progress = (settings.clockSizePercent - 70).coerceIn(0, 80)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val pct = (70 + p).coerceIn(70, 150)
                    gearClockLabel.text = "Clock Size: $pct%"
                    if (fromUser) {
                        persistUpdatedSettings(settings.copy(clockSizePercent = pct))
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }

        val recentTitle = TextView(this).apply {
            text = "Recent Calculations"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(0, 14, 0, 4)
        }
        gearRecentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        gearPopupView.addView(headerRow)
        gearPopupView.addView(gearStarPreview)
        gearPopupView.addView(gearStarSeek)
        gearPopupView.addView(gearSnapLabel)
        gearPopupView.addView(gearSnapSeek)
        gearPopupView.addView(gearClockLabel)
        gearPopupView.addView(gearClockSeek)
        gearPopupView.addView(recentTitle)
        gearPopupView.addView(gearRecentContainer)

        gearPopupParams = WindowManager.LayoutParams(
            (280 * density).toInt().coerceAtLeast(420),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 140
        }
        windowManager.addView(gearPopupView, gearPopupParams)
    }

    private fun toggleGearPopup(explicit: Boolean? = null) {
        gearPopupOpen = explicit ?: !gearPopupOpen
        if (gearPopupOpen) {
            toggleColorPopup(null)
            refreshGearRecentList()
            repositionPopups()
            gearPopupView.visibility = View.VISIBLE
        } else {
            gearPopupView.visibility = View.GONE
        }
    }

    private fun refreshGearRecentList() {
        gearRecentContainer.removeAllViews()
        val entries = _arrows.value.takeLast(4).reversed().map {
            "${it.startNumber.rawText} − ${it.endNumber.rawText} = ${it.formattedResult}"
        }.ifEmpty {
            recentCalcCache.take(4).map { "${it.startRaw} − ${it.endRaw} = ${it.formattedResult}" }
        }

        if (entries.isEmpty()) {
            gearRecentContainer.addView(TextView(this).apply {
                text = "No calculations yet."
                textSize = 11f
                setTextColor(0xFF94A3B8.toInt())
            })
        } else {
            entries.forEach { row ->
                gearRecentContainer.addView(TextView(this).apply {
                    text = row
                    textSize = 11f
                    setTextColor(0xFFE2E8F0.toInt())
                    setPadding(0, 2, 0, 2)
                })
            }
        }
    }

    private fun repositionPopups() {
        val bounds = displayBounds()
        val density = displayDensity()
        val maxColorX = (bounds.width() - (320 * density).toInt()).coerceAtLeast(8)
        colorPopupParams.x = toolbarParams.x.coerceIn(8, maxColorX)
        colorPopupParams.y = (toolbarParams.y - (58 * density).toInt()).coerceAtLeast(48)
        runCatching { windowManager.updateViewLayout(colorPopupView, colorPopupParams) }

        val maxGearX = (bounds.width() - gearPopupParams.width).coerceAtLeast(8)
        gearPopupParams.x = toolbarParams.x.coerceIn(8, maxGearX)
        gearPopupParams.y = (toolbarParams.y - (320 * density).toInt()).coerceAtLeast(48)
        runCatching { windowManager.updateViewLayout(gearPopupView, gearPopupParams) }
    }

    private fun applyToolbarScale(
        scalePercent: Int,
        writeScalePercent: Int = settings.writeButtonScalePercent,
        eraseScalePercent: Int = settings.eraseButtonScalePercent
    ) {
        val scale = scalePercent.coerceIn(70, 140) / 100f
        val writeFactor = writeScalePercent.coerceIn(70, 180) / 100f
        val eraseFactor = eraseScalePercent.coerceIn(70, 180) / 100f

        val tbPadH = (10 * scale).toInt().coerceAtLeast(6)
        val tbPadV = (6 * scale).toInt().coerceAtLeast(4)
        toolbarView.setPadding(tbPadH, tbPadV, tbPadH, tbPadV)

        toolbarDragHandle.textSize = 14f * scale
        toolbarDragHandle.setPadding(
            (14 * scale).toInt(), (8 * scale).toInt(),
            (14 * scale).toInt(), (8 * scale).toInt()
        )
        toolbarDockTab.textSize = 14f * scale
        toolbarDockTab.setPadding(
            (14 * scale).toInt(), (10 * scale).toInt(),
            (14 * scale).toInt(), (10 * scale).toInt()
        )

        for (i in 0 until toolbarButtonsContainer.childCount) {
            val child = toolbarButtonsContainer.getChildAt(i)
            if (child is Button) {
                val itemFactor = when (child.text?.toString()) {
                    "Write" -> writeFactor
                    "Erase" -> eraseFactor
                    else -> 1f
                }
                val eff = scale * itemFactor
                child.textSize = 11f * eff
                child.setPadding(
                    (12 * eff).toInt().coerceAtLeast(4),
                    (6 * eff).toInt().coerceAtLeast(2),
                    (12 * eff).toInt().coerceAtLeast(4),
                    (6 * eff).toInt().coerceAtLeast(2)
                )
            }
        }
        runCatching { windowManager.updateViewLayout(toolbarView, toolbarParams) }
    }

    private fun attachToolbarDragListener(handle: View, expandOnTap: Boolean) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        handle.setOnTouchListener { _, event ->
            val bounds = displayBounds()
            val insets = safeSystemInsets()
            val minX = insets.left + 8
            val minY = insets.top + 8
            val maxRight = (bounds.width() - insets.right - 8).coerceAtLeast(minX + 64)
            val maxBottom = (bounds.height() - insets.bottom - 12).coerceAtLeast(minY + 48)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = toolbarParams.x
                    initialY = toolbarParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    val maxX = (maxRight - toolbarView.width).coerceAtLeast(minX)
                    val maxY = (maxBottom - toolbarView.height).coerceAtLeast(minY)
                    toolbarParams.x = (initialX + dx).coerceIn(minX, maxX)
                    toolbarParams.y = (initialY + dy).coerceIn(minY, maxY)
                    windowManager.updateViewLayout(toolbarView, toolbarParams)
                    repositionPopups()
                    updateExclusionZones()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && expandOnTap) {
                        expandDockedToolbar()
                    } else if (moved) {
                        prefs.saveToolbarPosition(toolbarParams.x, toolbarParams.y, dockedToolbarEdge)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun dockToolbarToNearestSide() {
        toggleColorPopup(null)
        toggleGearPopup(false)
        val bounds = displayBounds()
        val dLeft = toolbarParams.x
        val dRight = (bounds.width() - (toolbarParams.x + toolbarView.width)).coerceAtLeast(0)
        val dTop = toolbarParams.y
        val dBottom = (bounds.height() - (toolbarParams.y + toolbarView.height)).coerceAtLeast(0)
        val best = minOf(dLeft, dRight, dTop, dBottom)
        val side = when (best) {
            dLeft -> "LEFT"
            dRight -> "RIGHT"
            dTop -> "TOP"
            else -> "BOTTOM"
        }
        dockToolbarToSide(side)
    }

    private fun dockToolbarToSide(side: String) {
        dockedToolbarEdge = side
        toolbarDragHandle.visibility = View.GONE
        toolbarScrollView.visibility = View.GONE
        toolbarDockTab.visibility = View.VISIBLE
        toolbarDockTab.text = when (side) {
            "LEFT" -> "✎ Bar ▸"
            "RIGHT" -> "◂ ✎ Bar"
            "TOP" -> "✎ Bar ▾"
            else -> "✎ Bar ▴"
        }
        val bounds = displayBounds()
        val insets = safeSystemInsets()
        val minX = insets.left + 8
        val minY = insets.top + 8
        val tabW = toolbarDockTab.measuredWidth.takeIf { it > 0 } ?: 132
        val tabH = toolbarDockTab.measuredHeight.takeIf { it > 0 } ?: 72
        val maxX = (bounds.width() - insets.right - tabW - 8).coerceAtLeast(minX)
        val maxY = (bounds.height() - insets.bottom - tabH - 12).coerceAtLeast(minY)
        when (side) {
            "LEFT" -> {
                toolbarParams.x = minX
                toolbarParams.y = toolbarParams.y.coerceIn(minY, maxY)
            }
            "RIGHT" -> {
                toolbarParams.x = maxX
                toolbarParams.y = toolbarParams.y.coerceIn(minY, maxY)
            }
            "TOP" -> {
                toolbarParams.x = toolbarParams.x.coerceIn(minX, maxX)
                toolbarParams.y = minY
            }
            "BOTTOM" -> {
                toolbarParams.x = toolbarParams.x.coerceIn(minX, maxX)
                toolbarParams.y = maxY
            }
        }
        prefs.saveToolbarPosition(toolbarParams.x, toolbarParams.y, side)
        windowManager.updateViewLayout(toolbarView, toolbarParams)
        updateExclusionZones()
    }

    private fun expandDockedToolbar() {
        dockedToolbarEdge = null
        toolbarDockTab.visibility = View.GONE
        toolbarDragHandle.visibility = View.VISIBLE
        toolbarScrollView.visibility = View.VISIBLE
        prefs.saveToolbarPosition(toolbarParams.x, toolbarParams.y, null)
        windowManager.updateViewLayout(toolbarView, toolbarParams)
        toolbarView.post { reclampOverlaysToBounds() }
        updateExclusionZones()
    }

    private fun selectToolMode(mode: OverlayToolMode) {
        activeToolMode = mode
        canvasView.toolMode = mode
        applyCanvasTouchMode(drawing = true)
    }

    private fun toggleDrawingMode() {
        val next = _mode.value != OverlayInteractionMode.DRAWING
        applyCanvasTouchMode(next)
    }

    private fun applyCanvasTouchMode(drawing: Boolean) {
        _mode.value = if (drawing) OverlayInteractionMode.DRAWING else OverlayInteractionMode.NORMAL_PASS_THROUGH
        canvasView.isDrawingEnabled = drawing
        canvasView.toolMode = activeToolMode
        canvasParams.flags = if (drawing) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        windowManager.updateViewLayout(canvasView, canvasParams)
        updateToolbarModeHighlight()
        updateExclusionZones()
    }

    private fun stylePill(btn: Button, active: Boolean, activeColor: Int, inactiveTextColor: Int = 0xFFCBD5E1.toInt()) {
        if (active) {
            btn.background = GradientDrawable().apply {
                cornerRadius = 14f
                setColor(activeColor)
            }
            btn.setTextColor(Color.WHITE)
        } else {
            btn.setBackgroundColor(Color.TRANSPARENT)
            btn.setTextColor(inactiveTextColor)
        }
    }

    private fun updateToolbarModeHighlight() {
        val isDrawing = _mode.value == OverlayInteractionMode.DRAWING
        val activeLabel = if (!isDrawing) "Interact" else when (activeToolMode) {
            OverlayToolMode.ARROW -> "Draw"
            OverlayToolMode.WRITE -> "Write"
            OverlayToolMode.ERASE -> "Erase"
        }
        modeButtons.forEach { (label, btn) ->
            val isActive = label == activeLabel
            val fill = when (label) {
                "Draw" -> 0xFF2563EB.toInt()
                "Write" -> 0xFFE11D48.toInt()
                "Erase" -> 0xFFD97706.toInt()
                else -> 0xFF334155.toInt()
            }
            stylePill(btn, isActive, fill)
        }
        liveToggleBtn?.let { stylePill(it, settings.liveTrackingDefault, 0xFF059669.toInt()) }
        starsToggleBtn?.let { stylePill(it, settings.volumeGainStarsEnabled, 0xFFD97706.toInt()) }
        resultsToggleBtn?.let { stylePill(it, canvasView.showResults, 0xFF2563EB.toInt()) }

        val ocrState = ScreenCaptureService.ocrState.value
        recActionBtn?.let { btn ->
            when (ocrState) {
                OcrState.RUNNING -> {
                    btn.text = "Pause"
                    stylePill(btn, true, 0xFF059669.toInt())
                }
                OcrState.PAUSED -> {
                    btn.text = "Resume"
                    stylePill(btn, true, 0xFFD97706.toInt())
                }
                else -> {
                    btn.text = "Rec"
                    stylePill(btn, false, 0xFF059669.toInt(), 0xFF86EFAC.toInt())
                }
            }
        }
        recStopBtn?.visibility =
            if (ocrState == OcrState.RUNNING || ocrState == OcrState.PAUSED) View.VISIBLE else View.GONE
    }

    private fun observeLiveOcr() {
        val dao = FloatCalcDatabase.getInstance(this).calculationDao()
        scope.launch {
            dao.observeRecent().collect { recentCalcCache = it }
        }
        scope.launch {
            _settings.collect { updated ->
                settings = updated
                canvasView.snappingRadiusPx = updated.snappingRadiusPx
                canvasView.arrowStrokeWidthPx = updated.arrowStrokeWidthPx
                canvasView.resultTextSizeSp = updated.resultTextSizeSp.toFloat()
                canvasView.outputFormat = updated.outputFormat
                canvasView.showPositivePlusSign = updated.showPositivePlusSign
                canvasView.drawColorHex = updated.drawColorHex
                canvasView.writeColorHex = updated.writeColorHex
                canvasView.volumeStarsEnabled = updated.volumeGainStarsEnabled
                canvasView.starSizePercent = updated.starSizePercent
                ScreenCaptureService.updateOcrInterval(updated.ocrIntervalMs)
                ScreenCaptureService.updateDenseTableOcrMode(updated.denseTableOcrMode)
                ScreenCaptureService.updateVolumeStarsEnabled(updated.volumeGainStarsEnabled)
                applyFabSize(updated.drawButtonSizeDp)
                applyToolbarScale(
                    updated.toolbarScalePercent,
                    updated.writeButtonScalePercent,
                    updated.eraseButtonScalePercent
                )
                updateToolbarModeHighlight()
            }
        }
        scope.launch {
            ScreenCaptureService.ocrState.collect { ocr ->
                statusStopBtn.visibility =
                    if (ocr == OcrState.RUNNING || ocr == OcrState.PAUSED) View.VISIBLE else View.GONE
                updateToolbarModeHighlight()
            }
        }
        scope.launch {
            ScreenCaptureService.recognitionStatus.collect { status ->
                val dotColor = when (status) {
                    RecognitionStatusState.RECOGNITION_ON -> 0xFF34D399.toInt()
                    RecognitionStatusState.OPTION_CHAIN_NOT_VISIBLE,
                    RecognitionStatusState.DELAYED -> 0xFFFBBF24.toInt()
                    RecognitionStatusState.MARKET_CLOSED -> 0xFF38BDF8.toInt()
                    RecognitionStatusState.NOT_DETECTED -> 0xFF94A3B8.toInt()
                }
                (statusDotView.background as? GradientDrawable)?.setColor(dotColor)
                val updatedAt = ScreenCaptureService.lastDataUpdatedMs.value
                val dataStr = if (updatedAt != null && status == RecognitionStatusState.RECOGNITION_ON) {
                    " · ${SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(updatedAt))}"
                } else {
                    ""
                }
                statusTextView.text = "${status.label}$dataStr"
            }
        }
        scope.launch {
            ScreenCaptureService.volumeStarBadges.collect { rawBadges ->
                canvasView.volumeStarBadges = if (settings.volumeGainStarsEnabled) {
                    rawBadges.map { it.copy(volumeBounds = mapScreenRectToCanvas(it.volumeBounds)) }
                } else {
                    emptyList()
                }
            }
        }
        scope.launch {
            ScreenCaptureService.strikeHeaderBounds.collect { headerBounds ->
                latestStrikeHeaderBounds = headerBounds?.let { mapScreenRectToCanvas(it) }
                canvasView.strikeColumn = SubtractionEngine.detectStrikeColumn(
                    canvasView.recognizedNumbers,
                    latestStrikeHeaderBounds
                )
            }
        }
        scope.launch {
            ScreenCaptureService.recognizedNumbers.collect { rawNumbers ->
                val numbers = rawNumbers.map { it.copy(bounds = mapScreenRectToCanvas(it.bounds)) }
                canvasView.recognizedNumbers = numbers
                canvasView.strikeColumn = SubtractionEngine.detectStrikeColumn(numbers, latestStrikeHeaderBounds)
                if (numbers.isNotEmpty() && _arrows.value.any { settings.liveTrackingDefault || it.liveTrackingEnabled }) {
                    recalculateLiveTrackedArrows(numbers)
                }
            }
        }
    }

    private fun mapScreenRectToCanvas(rect: ScreenRect): ScreenRect {
        val (projW, projH) = ScreenCaptureService.captureDimensions.value
        val viewW = canvasView.width
        val viewH = canvasView.height
        val loc = IntArray(2)
        canvasView.getLocationOnScreen(loc)
        val scaleX = if (projW > 0 && viewW > 0 && projW != viewW) viewW.toFloat() / projW.toFloat() else 1f
        val scaleY = if (projH > 0 && viewH > 0 && projH != viewH) viewH.toFloat() / projH.toFloat() else 1f
        val ox = loc[0].toFloat()
        val oy = loc[1].toFloat()
        if (ox == 0f && oy == 0f && scaleX == 1f && scaleY == 1f) return rect
        return ScreenRect(
            left = rect.left * scaleX - ox,
            top = rect.top * scaleY - oy,
            right = rect.right * scaleX - ox,
            bottom = rect.bottom * scaleY - oy
        )
    }

    private suspend fun recalculateLiveTrackedArrows(numbers: List<RecognizedNumber>) {
        val currentArrows = _arrows.value
        if (currentArrows.isEmpty()) return
        val vw = canvasView.width.takeIf { it > 0 }?.toFloat() ?: displayBounds().width().toFloat()
        val vh = canvasView.height.takeIf { it > 0 }?.toFloat() ?: displayBounds().height().toFloat()
        val headerBounds = latestStrikeHeaderBounds
        val currentSettings = settings

        val result = withContext(Dispatchers.Default) {
            val strikeCol = SubtractionEngine.detectStrikeColumn(numbers, headerBounds)
            val updatedArrows = mutableListOf<ArrowCalculation>()
            var changed = false

            currentArrows.forEach { arrow ->
                if (!currentSettings.liveTrackingDefault && !arrow.liveTrackingEnabled) {
                    updatedArrows += arrow
                    return@forEach
                }
                val updatedStart = SubtractionEngine.findTrackedCellNumber(
                    arrow.startNumber,
                    numbers
                ) ?: arrow.startNumber
                val updatedEnd = SubtractionEngine.findTrackedCellNumber(
                    arrow.endNumber,
                    numbers
                ) ?: arrow.endNumber

                if (updatedStart.value == arrow.startNumber.value &&
                    updatedEnd.value == arrow.endNumber.value &&
                    updatedStart.rawText == arrow.startNumber.rawText &&
                    updatedEnd.rawText == arrow.endNumber.rawText
                ) {
                    updatedArrows += arrow
                    return@forEach
                }

                changed = true
                val diff = SubtractionEngine.subtract(updatedStart.value, updatedEnd.value)
                val isPct = updatedStart.isPercentage && updatedEnd.isPercentage
                val formatted = SubtractionEngine.formatResult(
                    diff,
                    currentSettings.outputFormat,
                    currentSettings.showPositivePlusSign,
                    isPercentage = isPct
                )
                val arcLane = updatedArrows.count { it.isArc }
                val geom = SubtractionEngine.computeSmartArrowGeometry(
                    startBounds = updatedStart.bounds,
                    endBounds = updatedEnd.bounds,
                    allNumbers = numbers,
                    startId = updatedStart.id,
                    endId = updatedEnd.id,
                    pad = 4f,
                    viewportWidth = vw,
                    sameColLaneIndex = arcLane,
                    strikeColumn = strikeCol
                )
                val candidate = arrow.copy(
                    startNumber = updatedStart,
                    endNumber = updatedEnd,
                    startPoint = geom.startPoint,
                    endPoint = geom.endPoint,
                    controlPoint = geom.controlPoint,
                    waypoints = geom.waypoints,
                    isArc = geom.isArc,
                    difference = diff,
                    formattedResult = formatted
                )
                updatedArrows += SubtractionEngine.resolveLabelCollision(
                    candidate,
                    updatedArrows,
                    numbers,
                    vw,
                    strikeCol,
                    vh
                )
            }
            if (changed) updatedArrows else null
        }

        if (result != null) {
            _arrows.value = result
            canvasView.arrows = result
        }
    }

    private fun recordViewZone(view: View, zones: MutableList<ScreenRect>) {
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        zones += ScreenRect(
            loc[0].toFloat(),
            loc[1].toFloat(),
            (loc[0] + view.width).toFloat(),
            (loc[1] + view.height).toFloat()
        )
    }

    private fun updateExclusionZones() {
        val zones = mutableListOf<ScreenRect>()
        recordViewZone(fabView, zones)
        recordViewZone(toolbarView, zones)
        recordViewZone(statusBarView, zones)
        recordViewZone(colorPopupView, zones)
        recordViewZone(gearPopupView, zones)
        ScreenCaptureService.updateExclusionZones(zones)
    }

    private fun pushHistory(snapshot: HistoryEntry) {
        undoStack.addLast(snapshot)
        if (undoStack.size > 30) undoStack.removeFirst()
        redoStack.clear()
    }

    private fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(HistoryEntry(_arrows.value, _strokes.value))
        _arrows.value = prev.arrows
        _strokes.value = prev.strokes
        canvasView.arrows = prev.arrows
        canvasView.strokes = prev.strokes
    }

    private fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(HistoryEntry(_arrows.value, _strokes.value))
        _arrows.value = next.arrows
        _strokes.value = next.strokes
        canvasView.arrows = next.arrows
        canvasView.strokes = next.strokes
    }

    private fun deleteSelected() {
        val id = canvasView.selectedArrowId ?: return
        pushHistory(HistoryEntry(_arrows.value, _strokes.value))
        _arrows.value = _arrows.value.filterNot { it.id == id }
        canvasView.arrows = _arrows.value
        canvasView.selectedArrowId = null
    }

    private fun clearAll() {
        canvasView.clearActiveTransientState()
        if (_arrows.value.isEmpty() && _strokes.value.isEmpty()) return
        pushHistory(HistoryEntry(_arrows.value, _strokes.value))
        _arrows.value = emptyList()
        _strokes.value = emptyList()
        canvasView.arrows = emptyList()
        canvasView.strokes = emptyList()
    }

    override fun onDestroy() {
        clockTickerJob?.cancel()
        scope.cancel()
        runCatching { windowManager.removeView(canvasView) }
        runCatching { windowManager.removeView(statusBarView) }
        runCatching { windowManager.removeView(fabView) }
        runCatching { windowManager.removeView(toolbarView) }
        runCatching { windowManager.removeView(colorPopupView) }
        runCatching { windowManager.removeView(gearPopupView) }
        super.onDestroy()
    }
}
