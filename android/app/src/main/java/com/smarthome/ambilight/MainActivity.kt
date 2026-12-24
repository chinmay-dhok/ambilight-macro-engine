package com.smarthome.ambilight

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PorterDuff
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val REQUEST_CODE = 100
    private val uiScope = CoroutineScope(Dispatchers.Main)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val logHistory = StringBuilder()

    // Action Buttons
    private lateinit var btnToggleEngine: Button
    private lateinit var btnTestAll: Button
    private lateinit var btnTestCloud: Button
    private lateinit var btnToggleLogs: Button
    private lateinit var btnPerfMode: Button

    // Scene Mode Buttons
    private lateinit var btnSceneFullSync: Button
    private lateinit var btnSceneMovie: Button
    private lateinit var btnSceneGaming: Button
    private lateinit var btnSceneRelax: Button

    // Status
    private lateinit var statusDot: View
    private lateinit var statusBadgeText: TextView
    private lateinit var statusSummaryText: TextView
    private lateinit var fpsCounter: TextView

    // Capture Status & DRM Indicator
    private lateinit var captureStatusIcon: ImageView
    private lateinit var captureStatusText: TextView

    // Color Orbs
    private lateinit var colorBalcony: ImageView
    private lateinit var colorBedroom: ImageView
    private lateinit var colorLamp: ImageView
    private lateinit var colorWipro: ImageView

    // Per-Device Status
    private lateinit var statusBalcony: TextView
    private lateinit var statusBedroom: TextView
    private lateinit var statusLamp: TextView
    private lateinit var statusWipro: TextView

    // Ambient Bar
    private lateinit var ambientLeft: View
    private lateinit var ambientMacro: View
    private lateinit var ambientBottom: View
    private lateinit var ambientRight: View

    // Logs
    private lateinit var logScrollView: ScrollView
    private lateinit var consoleText: TextView

    private val OFF_COLOR = Color.parseColor("#252A38")

    // Scene mode state
    private var currentScene = SceneMode.FULL_SYNC
    private var isHighPerfMode = false

    private enum class SceneMode {
        FULL_SYNC, MOVIE, GAMING, RELAX
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        setupListeners()
        observeEngineState()

        updateStatusSummary("System Ready. Select 'Start Ambilight' to begin screen synchronization.")
        appendLog("App initialized. Ready for Ambilight sync.")
    }

    private fun initViews() {
        // Action buttons
        btnToggleEngine = findViewById(R.id.btnToggleEngine)
        btnTestAll = findViewById(R.id.btnTestAll)
        btnTestCloud = findViewById(R.id.btnTestCloud)
        btnToggleLogs = findViewById(R.id.btnToggleLogs)
        btnPerfMode = findViewById(R.id.btnPerfMode)

        // Scene mode buttons
        btnSceneFullSync = findViewById(R.id.btnSceneFullSync)
        btnSceneMovie = findViewById(R.id.btnSceneMovie)
        btnSceneGaming = findViewById(R.id.btnSceneGaming)
        btnSceneRelax = findViewById(R.id.btnSceneRelax)

        // Status
        statusDot = findViewById(R.id.statusDot)
        statusBadgeText = findViewById(R.id.statusBadgeText)
        statusSummaryText = findViewById(R.id.statusSummaryText)
        fpsCounter = findViewById(R.id.fpsCounter)

        // Capture/DRM status
        captureStatusIcon = findViewById(R.id.captureStatusIcon)
        captureStatusText = findViewById(R.id.captureStatusText)

        // Color orbs
        colorBalcony = findViewById(R.id.colorBalcony)
        colorBedroom = findViewById(R.id.colorBedroom)
        colorLamp = findViewById(R.id.colorLamp)
        colorWipro = findViewById(R.id.colorWipro)

        // Per-device status labels
        statusBalcony = findViewById(R.id.statusBalcony)
        statusBedroom = findViewById(R.id.statusBedroom)
        statusLamp = findViewById(R.id.statusLamp)
        statusWipro = findViewById(R.id.statusWipro)

        // Ambient bar
        ambientLeft = findViewById(R.id.ambientLeft)
        ambientMacro = findViewById(R.id.ambientMacro)
        ambientBottom = findViewById(R.id.ambientBottom)
        ambientRight = findViewById(R.id.ambientRight)

        // Logs
        logScrollView = findViewById(R.id.logScrollView)
        consoleText = findViewById(R.id.consoleText)

        resetAllVisuals()
        updateSceneSelection(SceneMode.FULL_SYNC)
    }

    private fun setupListeners() {
        // Master Toggle Button
        btnToggleEngine.setOnClickListener {
            if (AmbiCaptureService.isRunning.value) {
                stopAmbiEngine()
            } else {
                startAmbiEnginePrompt()
            }
        }

        // Test All Lights Button
        btnTestAll.setOnClickListener {
            updateStatusSummary("⚡ Sending test pulse to all 4 smart lights...")
            appendLog("Sending test pulse to WiZ lights and Cloud Run...")
            uiScope.launch {
                WizUdpDispatcher.testLight("192.168.1.101")
                WizUdpDispatcher.testLight("192.168.1.102")
                WizUdpDispatcher.testLight("192.168.1.103")
                val (success, cloudMsg) = CloudRunDispatcher.testPing()

                val resultMsg = if (success) {
                    "⚡ Test Complete: 3 WiZ lights (UDP) pulsed, $cloudMsg"
                } else {
                    "⚡ Test Finished: WiZ pulsed, $cloudMsg"
                }
                updateStatusSummary(resultMsg)
                appendLog(resultMsg)

                // Flash visual orbs warm amber briefly
                val amber = Color.rgb(255, 180, 80)
                setAllVisualColors(amber, amber, amber, amber)
            }
        }

        // Ping Cloud Run Button
        btnTestCloud.setOnClickListener {
            updateStatusSummary("☁ Pinging Cloud Run backend...")
            appendLog("Sending ping to Cloud Run /scene/sync...")
            uiScope.launch {
                val (success, msg) = CloudRunDispatcher.testPing()
                updateStatusSummary(msg)
                appendLog(msg)
                if (success) {
                    val amber = Color.rgb(255, 180, 80)
                    colorWipro.setColorFilter(amber, PorterDuff.Mode.SRC_IN)
                    ambientMacro.setBackgroundColor(amber)
                    statusWipro.text = "✓ Connected"
                    statusWipro.setTextColor(Color.parseColor("#81C995"))
                }
            }
        }

        // Toggle Expandable Diagnostic Logs — FIXED for D-pad accessibility
        btnToggleLogs.setOnClickListener {
            if (logScrollView.visibility == View.VISIBLE) {
                logScrollView.visibility = View.GONE
                btnToggleLogs.text = getString(R.string.btn_view_logs)
            } else {
                logScrollView.visibility = View.VISIBLE
                btnToggleLogs.text = getString(R.string.btn_hide_logs)
                logScrollView.post { logScrollView.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }

        // Performance Mode Toggle
        btnPerfMode.setOnClickListener {
            isHighPerfMode = !isHighPerfMode
            if (isHighPerfMode) {
                AmbiCaptureService.captureIntervalMs = 250L // ~4 FPS
                btnPerfMode.text = getString(R.string.perf_high)
                appendLog("Performance mode: High Perf (4 FPS) — minimum TV load")
            } else {
                AmbiCaptureService.captureIntervalMs = 120L // ~8 FPS
                btnPerfMode.text = getString(R.string.perf_balanced)
                appendLog("Performance mode: Balanced (8 FPS)")
            }
        }

        // Scene Mode Buttons
        btnSceneFullSync.setOnClickListener { selectScene(SceneMode.FULL_SYNC) }
        btnSceneMovie.setOnClickListener { selectScene(SceneMode.MOVIE) }
        btnSceneGaming.setOnClickListener { selectScene(SceneMode.GAMING) }
        btnSceneRelax.setOnClickListener { selectScene(SceneMode.RELAX) }

        // Interactive Device Cards
        findViewById<View>(R.id.cardBalcony).setOnClickListener {
            uiScope.launch {
                updateStatusSummary("Pulsing Balcony Light (192.168.1.101)...")
                WizUdpDispatcher.testLight("192.168.1.101")
                appendLog("Balcony Light: Test pulse sent via UDP.")
                statusBalcony.text = "✓ Pulsed"
                statusBalcony.setTextColor(Color.parseColor("#81C995"))
            }
        }

        findViewById<View>(R.id.cardBedroom).setOnClickListener {
            uiScope.launch {
                updateStatusSummary("Pulsing Bedroom Spot (192.168.1.102)...")
                WizUdpDispatcher.testLight("192.168.1.102")
                appendLog("Bedroom Spot: Test pulse sent via UDP.")
                statusBedroom.text = "✓ Pulsed"
                statusBedroom.setTextColor(Color.parseColor("#81C995"))
            }
        }

        findViewById<View>(R.id.cardLamp).setOnClickListener {
            uiScope.launch {
                updateStatusSummary("Pulsing Desk Lamp (192.168.1.103)...")
                WizUdpDispatcher.testLight("192.168.1.103")
                appendLog("Desk Lamp: Test pulse sent via UDP.")
                statusLamp.text = "✓ Pulsed"
                statusLamp.setTextColor(Color.parseColor("#81C995"))
            }
        }

        findViewById<View>(R.id.cardWipro).setOnClickListener {
            uiScope.launch {
                updateStatusSummary("Pinging Cloud Run (Wipro Tubelight)...")
                val (_, msg) = CloudRunDispatcher.testPing()
                updateStatusSummary(msg)
                appendLog(msg)
                statusWipro.text = "✓ Pinged"
                statusWipro.setTextColor(Color.parseColor("#81C995"))
            }
        }
    }

    // --- Scene Mode Management ---

    private fun selectScene(scene: SceneMode) {
        currentScene = scene
        updateSceneSelection(scene)

        when (scene) {
            SceneMode.FULL_SYNC -> {
                appendLog("Scene: Full Sync — Direct screen color mapping")
                AmbiCaptureService.captureIntervalMs = if (isHighPerfMode) 250L else 120L
            }
            SceneMode.MOVIE -> {
                appendLog("Scene: Movie — Enhanced saturation, letterbox-optimized")
                AmbiCaptureService.captureIntervalMs = if (isHighPerfMode) 250L else 150L
            }
            SceneMode.GAMING -> {
                appendLog("Scene: Gaming — Fast response, vivid colors")
                AmbiCaptureService.captureIntervalMs = 80L // Faster for gaming
            }
            SceneMode.RELAX -> {
                appendLog("Scene: Relax — Soft pastel ambient glow")
                AmbiCaptureService.captureIntervalMs = 300L // Slow for relaxation
            }
        }
    }

    private fun updateSceneSelection(selected: SceneMode) {
        val buttons = mapOf(
            SceneMode.FULL_SYNC to btnSceneFullSync,
            SceneMode.MOVIE to btnSceneMovie,
            SceneMode.GAMING to btnSceneGaming,
            SceneMode.RELAX to btnSceneRelax
        )

        buttons.forEach { (scene, btn) ->
            btn.isSelected = (scene == selected)
            btn.setTextColor(
                if (scene == selected) Color.WHITE
                else Color.parseColor("#9AA0A6")
            )
        }
    }

    // --- Engine Control ---

    private fun startAmbiEnginePrompt() {
        appendLog("Requesting MediaProjection screen capture permission...")
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(projectionManager.createScreenCaptureIntent(), REQUEST_CODE)
    }

    private fun stopAmbiEngine() {
        stopService(Intent(this, AmbiCaptureService::class.java))
        appendLog("Ambilight Engine stopped by user.")
        updateStatusSummary("Engine Stopped. All lights in standby.")
        updateCaptureStatus(DrmDetector.CaptureState.ACTIVE_CAPTURE, false)
        resetAllVisuals()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE) {
            if (resultCode == RESULT_OK && data != null) {
                appendLog("Screen capture permission granted (RESULT_OK). Starting foreground service...")
                updateStatusSummary("Starting background capture service...")
                val intent = Intent(this, AmbiCaptureService::class.java).apply {
                    putExtra("RESULT_CODE", resultCode)
                    putExtra("RESULT_DATA", data)
                }
                startForegroundService(intent)
            } else {
                appendLog("ERROR: Permission Denied by user (code: $resultCode)")
                updateStatusSummary("Permission was cancelled or denied.")
            }
        }
    }

    // --- State Observation ---

    private fun observeEngineState() {
        // Observe Running state
        uiScope.launch {
            AmbiCaptureService.isRunning.collect { running ->
                if (running) {
                    btnToggleEngine.text = getString(R.string.btn_stop_ambilight)
                    btnToggleEngine.setBackgroundResource(R.drawable.bg_action_button_danger)
                    statusDot.setBackgroundColor(Color.parseColor("#81C995"))
                    statusBadgeText.text = getString(R.string.status_live_sync)
                    statusBadgeText.setTextColor(Color.parseColor("#81C995"))
                    updateStatusSummary("🟢 Live capture active. Synchronizing 4 smart lights.")
                    updateCaptureStatus(DrmDetector.CaptureState.ACTIVE_CAPTURE, true)
                } else {
                    btnToggleEngine.text = getString(R.string.btn_start_ambilight)
                    btnToggleEngine.setBackgroundResource(R.drawable.bg_action_button_primary)
                    statusDot.setBackgroundColor(Color.parseColor("#9AA0A6"))
                    statusBadgeText.text = getString(R.string.status_standby)
                    statusBadgeText.setTextColor(Color.parseColor("#9AA0A6"))
                    fpsCounter.text = "FPS: 0"
                    resetDeviceStatuses()
                }
            }
        }

        // Observe FPS
        uiScope.launch {
            AmbiCaptureService.fpsFlow.collect { fps ->
                if (AmbiCaptureService.isRunning.value) {
                    fpsCounter.text = "FPS: $fps"
                }
            }
        }

        // Observe Logs
        uiScope.launch {
            AmbiCaptureService.debugLog.collect { msg ->
                appendLog(msg)
            }
        }

        // Observe DRM State
        uiScope.launch {
            AmbiCaptureService.drmState.collect { state ->
                if (AmbiCaptureService.isRunning.value) {
                    updateCaptureStatus(state, true)

                    when (state) {
                        DrmDetector.CaptureState.DRM_DETECTED -> {
                            statusBadgeText.text = getString(R.string.status_pastel)
                            statusBadgeText.setTextColor(Color.parseColor("#F28B82"))
                        }
                        DrmDetector.CaptureState.DARK_SCENE -> {
                            statusBadgeText.text = getString(R.string.status_live_sync)
                            statusBadgeText.setTextColor(Color.parseColor("#81C995"))
                        }
                        DrmDetector.CaptureState.ACTIVE_CAPTURE -> {
                            statusBadgeText.text = getString(R.string.status_live_sync)
                            statusBadgeText.setTextColor(Color.parseColor("#81C995"))
                        }
                    }
                }
            }
        }

        // Observe Live Extracted Color Zones
        uiScope.launch {
            AmbiCaptureService.currentZones.collect { zones ->
                if (zones != null) {
                    val cBalcony = Color.rgb(zones.left.r, zones.left.g, zones.left.b)
                    val cBedroom = Color.rgb(zones.right.r, zones.right.g, zones.right.b)
                    val cLamp = Color.rgb(zones.bottom.r, zones.bottom.g, zones.bottom.b)
                    val cWipro = Color.rgb(zones.macroAvg.r, zones.macroAvg.g, zones.macroAvg.b)

                    setAllVisualColors(cBalcony, cBedroom, cLamp, cWipro)

                    // Update per-device status when syncing
                    if (AmbiCaptureService.isRunning.value) {
                        updateDeviceStatus(statusBalcony, zones.left)
                        updateDeviceStatus(statusBedroom, zones.right)
                        updateDeviceStatus(statusLamp, zones.bottom)
                        updateDeviceStatus(statusWipro, zones.macroAvg)
                    }
                }
            }
        }

        // Observe WiZ dispatcher status
        uiScope.launch {
            WizUdpDispatcher.lastStatus.collect { status ->
                if (status.contains("Error")) {
                    appendLog("⚠ $status")
                }
            }
        }

        // Observe Cloud Run dispatcher status
        uiScope.launch {
            CloudRunDispatcher.lastStatus.collect { status ->
                if (status.contains("Error")) {
                    appendLog("⚠ $status")
                }
            }
        }
    }

    // --- Visual Updates ---

    private fun updateCaptureStatus(state: DrmDetector.CaptureState, isEngineRunning: Boolean) {
        if (!isEngineRunning) {
            captureStatusText.text = getString(R.string.capture_idle)
            captureStatusIcon.setImageResource(R.drawable.ic_screen_capture)
            captureStatusText.setTextColor(Color.parseColor("#5F6368"))
            return
        }

        when (state) {
            DrmDetector.CaptureState.ACTIVE_CAPTURE -> {
                captureStatusText.text = getString(R.string.capture_active)
                captureStatusIcon.setImageResource(R.drawable.ic_screen_capture)
                captureStatusText.setTextColor(Color.parseColor("#81C995"))
            }
            DrmDetector.CaptureState.DRM_DETECTED -> {
                captureStatusText.text = getString(R.string.capture_drm_detected)
                captureStatusIcon.setImageResource(R.drawable.ic_drm_lock)
                captureStatusText.setTextColor(Color.parseColor("#F28B82"))
            }
            DrmDetector.CaptureState.DARK_SCENE -> {
                captureStatusText.text = getString(R.string.capture_dark_scene)
                captureStatusIcon.setImageResource(R.drawable.ic_screen_capture)
                captureStatusText.setTextColor(Color.parseColor("#FDD663"))
            }
        }
    }

    private fun updateDeviceStatus(statusView: TextView, rgb: ZoneExtractor.Rgb) {
        val hex = String.format("#%02X%02X%02X", rgb.r, rgb.g, rgb.b)
        statusView.text = hex
        statusView.setTextColor(Color.parseColor("#80FFFFFF"))
    }

    private fun setAllVisualColors(balcony: Int, bedroom: Int, lamp: Int, wipro: Int) {
        // Circular live orbs on cards
        colorBalcony.setColorFilter(balcony, PorterDuff.Mode.SRC_IN)
        colorBedroom.setColorFilter(bedroom, PorterDuff.Mode.SRC_IN)
        colorLamp.setColorFilter(lamp, PorterDuff.Mode.SRC_IN)
        colorWipro.setColorFilter(wipro, PorterDuff.Mode.SRC_IN)

        // Panoramic ambient blend bar
        ambientLeft.setBackgroundColor(balcony)
        ambientRight.setBackgroundColor(bedroom)
        ambientBottom.setBackgroundColor(lamp)
        ambientMacro.setBackgroundColor(wipro)
    }

    private fun resetAllVisuals() {
        setAllVisualColors(OFF_COLOR, OFF_COLOR, OFF_COLOR, OFF_COLOR)
    }

    private fun resetDeviceStatuses() {
        val defaultColor = Color.parseColor("#5F6368")
        statusBalcony.text = "—"
        statusBalcony.setTextColor(defaultColor)
        statusBedroom.text = "—"
        statusBedroom.setTextColor(defaultColor)
        statusLamp.text = "—"
        statusLamp.setTextColor(defaultColor)
        statusWipro.text = "—"
        statusWipro.setTextColor(defaultColor)
    }

    private fun updateStatusSummary(msg: String) {
        statusSummaryText.text = msg
    }

    private fun appendLog(msg: String) {
        val timestamp = timeFormat.format(Date())
        logHistory.append("[$timestamp] $msg\n")
        consoleText.text = logHistory.toString()
        if (logScrollView.visibility == View.VISIBLE) {
            logScrollView.post {
                logScrollView.fullScroll(ScrollView.FOCUS_DOWN)
            }
        }
    }
}
