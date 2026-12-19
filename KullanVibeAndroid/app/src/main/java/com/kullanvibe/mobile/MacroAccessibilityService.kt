package com.kullanvibe.mobile

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Android-side replacement for the Delta Lua macro playback.
 * Uses the public AccessibilityService gesture-dispatch API.
 */
class MacroAccessibilityService : AccessibilityService() {

    private data class Tap(
        val timeMs: Long,
        val rx: Float,
        val ry: Float,
        val holdMs: Long
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager

    private var panel: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var captureView: View? = null
    private var captureParams: WindowManager.LayoutParams? = null
    private var statusText: TextView? = null
    private var countText: TextView? = null
    private var recButton: Button? = null
    private var playButton: Button? = null
    private var speedText: TextView? = null

    private val taps = mutableListOf<Tap>()
    private var recording = false
    private var playing = false
    private var recordStartMs = 0L
    private var speed = 1.0
    private var playbackGeneration = 0
    private var lastError: String? = null

    private val prefs by lazy {
        getSharedPreferences("kullan_vibe_macro", Context.MODE_PRIVATE)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        loadTaps()
        createCaptureOverlay()
        createControlPanel()
        refreshPanel("Ready")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // No screen contents are read. The service only uses touch gesture dispatch.
    }

    override fun onInterrupt() {
        stopEverything()
        refreshPanel("Interrupted")
    }

    override fun onDestroy() {
        stopEverything()
        removeCaptureOverlay()
        removeControlPanel()
        super.onDestroy()
    }

    private fun createCaptureOverlay() {
        if (captureView != null) return

        val view = object : View(this) {
            private var downX = 0f
            private var downY = 0f
            private var lastX = 0f
            private var lastY = 0f
            private var downAt = 0L
            private var gesturePath = Path()
            private var multiTouch = false

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (!recording) return false

                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        lastX = downX
                        lastY = downY
                        downAt = event.eventTime
                        multiTouch = false
                        gesturePath = Path().apply { moveTo(downX, downY) }
                        return true
                    }

                    MotionEvent.ACTION_POINTER_DOWN -> {
                        multiTouch = true
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (event.pointerCount > 1) multiTouch = true
                        lastX = event.rawX
                        lastY = event.rawY
                        gesturePath.lineTo(lastX, lastY)
                        return true
                    }

                    MotionEvent.ACTION_UP -> {
                        lastX = event.rawX
                        lastY = event.rawY
                        gesturePath.lineTo(lastX, lastY)
                        val heldMs = (event.eventTime - downAt).coerceIn(40L, 10_000L)
                        val moved = hypot((lastX - downX).toDouble(), (lastY - downY).toDouble())

                        if (!multiTouch && moved <= TAP_MOVE_TOLERANCE_PX) {
                            val size = screenSize()
                            val elapsed = (downAt - recordStartMs).coerceAtLeast(0L)
                            if (taps.size < MAX_TAPS && size.x > 0 && size.y > 0) {
                                taps.add(
                                    Tap(
                                        timeMs = elapsed,
                                        rx = (downX / size.x).coerceIn(0f, 1f),
                                        ry = (downY / size.y).coerceIn(0f, 1f),
                                        holdMs = heldMs
                                    )
                                )
                                refreshPanel("Recording · ${taps.size} taps")
                            }
                        }

                        if (multiTouch) {
                            refreshPanel("Two-finger gestures aren't recorded")
                            setCaptureTouchable(true)
                        } else {
                            forwardCapturedGesture(gesturePath, heldMs)
                        }
                        return true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        setCaptureTouchable(true)
                        return true
                    }
                }
                return true
            }
        }

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }

        try {
            windowManager.addView(view, params)
            captureView = view
            captureParams = params
        } catch (e: Exception) {
            lastError = "Capture overlay: ${e.message ?: "failed"}"
        }
    }

    private fun createControlPanel() {
        if (panel != null) return

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = roundedBackground(0xEE171B24.toInt(), dp(12))
            elevation = dp(12).toFloat()
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "KULLAN VIBE"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(32), 1f))
        val close = makeButton("×")
        close.setOnClickListener {
            stopEverything()
            disableSelf()
        }
        header.addView(close, LinearLayout.LayoutParams(dp(42), dp(32)))
        root.addView(header)

        title.setOnTouchListener { _, event ->
            val params = panelParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = params.x
                    dragStartY = params.y
                    dragTouchX = event.rawX
                    dragTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = dragStartX + (event.rawX - dragTouchX).toInt()
                    params.y = dragStartY + (event.rawY - dragTouchY).toInt()
                    try { panel?.let { windowManager.updateViewLayout(it, params) } } catch (_: Exception) {}
                    true
                }
                else -> true
            }
        }

        statusText = TextView(this).apply {
            text = "Ready"
            textSize = 12f
            setTextColor(0xFFB8C0CC.toInt())
            setPadding(dp(4), dp(2), dp(4), dp(5))
        }
        root.addView(statusText)

        countText = TextView(this).apply {
            text = "0 taps"
            textSize = 11f
            setTextColor(0xFF8E99AA.toInt())
            setPadding(dp(4), 0, dp(4), dp(6))
        }
        root.addView(countText)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        recButton = makeButton("REC").apply {
            setTextColor(0xFFFF7A86.toInt())
            setOnClickListener {
                if (recording) finishRecording() else startRecording()
            }
        }
        playButton = makeButton("PLAY").apply {
            setTextColor(0xFF70E49A.toInt())
            setOnClickListener { startPlayback() }
        }
        val stop = makeButton("STOP").apply { setOnClickListener { stopEverything(); refreshPanel("Stopped") } }
        actions.addView(recButton, weightedButtonParams())
        actions.addView(playButton, weightedButtonParams())
        actions.addView(stop, weightedButtonParams())
        root.addView(actions)

        val settings = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(5), 0, 0)
        }
        val clear = makeButton("CLEAR").apply {
            setOnClickListener {
                if (recording || playing) return@setOnClickListener
                taps.clear()
                saveTaps()
                refreshPanel("Cleared")
            }
        }
        val slower = makeButton("−").apply {
            setOnClickListener {
                speed = (speed - 0.5).coerceAtLeast(0.5)
                refreshPanel(if (recording) "Recording" else if (playing) "Looping" else "Ready")
            }
        }
        speedText = TextView(this).apply {
            text = "1.0x"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        val faster = makeButton("+").apply {
            setOnClickListener {
                speed = (speed + 0.5).coerceAtMost(5.0)
                refreshPanel(if (recording) "Recording" else if (playing) "Looping" else "Ready")
            }
        }
        settings.addView(clear, LinearLayout.LayoutParams(0, dp(36), 1.4f))
        settings.addView(slower, LinearLayout.LayoutParams(0, dp(36), 0.7f))
        settings.addView(speedText, LinearLayout.LayoutParams(0, dp(36), 0.8f))
        settings.addView(faster, LinearLayout.LayoutParams(0, dp(36), 0.7f))
        root.addView(settings)

        val params = WindowManager.LayoutParams(
            dp(270),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(90)
        }

        try {
            windowManager.addView(root, params)
            panel = root
            panelParams = params
        } catch (e: Exception) {
            lastError = "Control panel: ${e.message ?: "failed"}"
        }
    }

    private var dragStartX = 0
    private var dragStartY = 0
    private var dragTouchX = 0f
    private var dragTouchY = 0f

    private fun startRecording() {
        if (playing) stopPlayback()
        taps.clear()
        recordStartMs = SystemClock.uptimeMillis()
        recording = true
        setCaptureTouchable(true)
        refreshPanel("Recording · 0 taps")
    }

    private fun finishRecording() {
        if (!recording) return
        recording = false
        setCaptureTouchable(false)
        taps.sortBy { it.timeMs }
        saveTaps()
        refreshPanel("Saved ${taps.size} taps")
    }

    private fun startPlayback() {
        if (recording) finishRecording()
        if (playing) return
        if (taps.isEmpty()) {
            refreshPanel("Record something first")
            return
        }

        playing = true
        playbackGeneration++
        val token = playbackGeneration
        setCaptureTouchable(false)
        var remaining = START_COUNTDOWN_SECONDS
        refreshPanel("Starting in ${remaining}s")

        val countdown = object : Runnable {
            override fun run() {
                if (!playing || token != playbackGeneration) return
                remaining--
                if (remaining > 0) {
                    refreshPanel("Starting in ${remaining}s")
                    mainHandler.postDelayed(this, 1_000L)
                } else {
                    refreshPanel("Looping")
                    val base = SystemClock.uptimeMillis()
                    scheduleTap(0, base, token)
                }
            }
        }
        mainHandler.postDelayed(countdown, 1_000L)
    }

    private fun scheduleTap(index: Int, loopStartMs: Long, token: Int) {
        if (!playing || token != playbackGeneration) return

        if (index >= taps.size) {
            val loopLength = max(100L, macroDurationMs())
            val nextLoopStart = loopStartMs + (loopLength / speed).toLong() + LOOP_GAP_MS
            val delay = (nextLoopStart - SystemClock.uptimeMillis()).coerceAtLeast(0L)
            mainHandler.postDelayed({ scheduleTap(0, nextLoopStart, token) }, delay)
            return
        }

        val tap = taps[index]
        val target = loopStartMs + (tap.timeMs / speed).toLong()
        val delay = (target - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        mainHandler.postDelayed({
            if (!playing || token != playbackGeneration) return@postDelayed
            dispatchStoredTap(tap, token) {
                scheduleTap(index + 1, loopStartMs, token)
            }
        }, delay)
    }

    private fun dispatchStoredTap(tap: Tap, token: Int, onDone: () -> Unit) {
        val size = screenSize()
        val x = (tap.rx * size.x).coerceIn(0f, (size.x - 1).coerceAtLeast(1).toFloat())
        val y = (tap.ry * size.y).coerceIn(0f, (size.y - 1).coerceAtLeast(1).toFloat())
        val path = Path().apply { moveTo(x, y); lineTo(x, y) }
        val duration = (tap.holdMs / speed).toLong().coerceIn(40L, 10_000L)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
            .build()

        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (playing && token == playbackGeneration) onDone()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (playing && token == playbackGeneration) {
                    stopPlayback()
                    refreshPanel("Android cancelled a tap")
                }
            }
        }, mainHandler)

        if (!accepted && playing && token == playbackGeneration) {
            stopPlayback()
            refreshPanel("Android rejected a tap")
        }
    }

    private fun forwardCapturedGesture(path: Path, durationMs: Long) {
        setCaptureTouchable(false)
        val safePath = Path(path)
        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    safePath,
                    0L,
                    durationMs.coerceIn(40L, 10_000L)
                )
            )
            .build()

        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (recording) setCaptureTouchable(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (recording) setCaptureTouchable(true)
            }
        }, mainHandler)

        if (!accepted && recording) {
            setCaptureTouchable(true)
            refreshPanel("Could not forward touch")
        }
    }

    private fun stopPlayback() {
        playing = false
        playbackGeneration++
    }

    private fun stopEverything() {
        if (recording) finishRecording()
        stopPlayback()
        setCaptureTouchable(false)
    }

    private fun setCaptureTouchable(touchable: Boolean) {
        val view = captureView ?: return
        val params = captureParams ?: return
        val base = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        params.flags = if (touchable) base else base or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    private fun refreshPanel(message: String) {
        statusText?.text = lastError ?: message
        countText?.text = "${taps.size} taps"
        recButton?.text = if (recording) "DONE" else "REC"
        playButton?.text = if (playing) "PLAYING" else "PLAY"
        speedText?.text = String.format(java.util.Locale.US, "%.1fx", speed)
    }

    private fun saveTaps() {
        val array = JSONArray()
        taps.forEach { tap ->
            array.put(
                JSONObject()
                    .put("t", tap.timeMs)
                    .put("rx", tap.rx.toDouble())
                    .put("ry", tap.ry.toDouble())
                    .put("h", tap.holdMs)
            )
        }
        prefs.edit().putString("taps", array.toString()).apply()
    }

    private fun loadTaps() {
        taps.clear()
        val raw = prefs.getString("taps", null) ?: return
        try {
            val array = JSONArray(raw)
            for (i in 0 until min(array.length(), MAX_TAPS)) {
                val item = array.getJSONObject(i)
                taps.add(
                    Tap(
                        timeMs = item.optLong("t", 0L).coerceAtLeast(0L),
                        rx = item.optDouble("rx", 0.5).toFloat().coerceIn(0f, 1f),
                        ry = item.optDouble("ry", 0.5).toFloat().coerceIn(0f, 1f),
                        holdMs = item.optLong("h", 60L).coerceIn(40L, 10_000L)
                    )
                )
            }
            taps.sortBy { it.timeMs }
        } catch (_: Exception) {
            taps.clear()
        }
    }

    private fun macroDurationMs(): Long = taps.maxOfOrNull { it.timeMs + it.holdMs } ?: 100L

    @Suppress("DEPRECATION")
    private fun screenSize(): Point {
        val point = Point()
        try {
            windowManager.defaultDisplay.getRealSize(point)
        } catch (_: Exception) {
            val metrics = resources.displayMetrics
            point.x = metrics.widthPixels
            point.y = metrics.heightPixels
        }
        return Point(point.x.coerceAtLeast(1), point.y.coerceAtLeast(1))
    }

    private fun removeCaptureOverlay() {
        captureView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        captureView = null
        captureParams = null
    }

    private fun removeControlPanel() {
        panel?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        panel = null
        panelParams = null
    }

    private fun makeButton(label: String): Button = Button(this).apply {
        text = label
        textSize = 11f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = roundedBackground(0xFF303744.toInt(), dp(7))
        minHeight = dp(32)
        minimumHeight = dp(32)
        setPadding(dp(4), 0, dp(4), 0)
    }

    private fun weightedButtonParams() = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
        marginEnd = dp(4)
    }

    private fun roundedBackground(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val MAX_TAPS = 2_000
        private const val TAP_MOVE_TOLERANCE_PX = 24f
        private const val START_COUNTDOWN_SECONDS = 3
        private const val LOOP_GAP_MS = 100L
    }
}
