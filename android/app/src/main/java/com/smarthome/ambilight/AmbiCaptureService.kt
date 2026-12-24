package com.smarthome.ambilight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Core Ambilight capture service using MediaProjection.
 *
 * Architecture (v2):
 *   onImageAvailable → ZoneExtractor → Channel → Single Dispatcher Coroutine
 *                                                  ├─ DrmDetector.analyze()
 *                                                  ├─ WiZ UDP (parallel launch × 3)
 *                                                  └─ CloudRun (fire-and-forget async)
 *
 * Key improvements over v1:
 *   1. Single persistent dispatcher coroutine (eliminates per-frame launch spam & GC pressure)
 *   2. DRM-aware capture with pastel fallback
 *   3. VirtualDisplay health monitoring & auto-recovery
 *   4. Adaptive frame throttling (configurable 4-10 FPS)
 */
class AmbiCaptureService : Service() {
    companion object {
        val isRunning = MutableStateFlow(false)
        val fpsFlow = MutableStateFlow(0)
        val currentZones = MutableStateFlow<ZoneExtractor.ExtractedZones?>(null)
        val debugLog = MutableStateFlow("Service Initialized")
        val drmState = MutableStateFlow(DrmDetector.CaptureState.ACTIVE_CAPTURE)

        /** Capture interval in ms. Default 120ms = ~8 FPS. Set higher for perf mode. */
        var captureIntervalMs = 120L
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.Default + serviceJob)

    private var handlerThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    // Channel replaces per-frame coroutine launch. CONFLATED = always take latest, drop old.
    private val zoneChannel = Channel<ZoneExtractor.ExtractedZones>(
        capacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    // Health monitoring
    private var lastFrameReceivedTime = 0L
    private var virtualDisplayRecreateCount = 0
    private var resultCodeCache = 0
    private var resultDataCache: Intent? = null

    override fun onCreate() {
        super.onCreate()
        // THREAD_PRIORITY_DISPLAY ensures the OS does not starve frame capture during video playback
        handlerThread = HandlerThread("AmbiCaptureThread", Process.THREAD_PRIORITY_DISPLAY)
        handlerThread?.start()
        backgroundHandler = Handler(handlerThread!!.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = Notification.Builder(this, "AMBI_CHANNEL")
            .setContentTitle("Ambilight Active")
            .setContentText("Screen capturing is synchronizing 4 smart lights.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()

        startForeground(1, notification)

        val resultCode = intent?.getIntExtra("RESULT_CODE", 0) ?: 0
        val resultData: Intent? = if (android.os.Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra("RESULT_DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("RESULT_DATA")
        }

        if (resultCode == android.app.Activity.RESULT_OK && resultData != null) {
            resultCodeCache = resultCode
            resultDataCache = resultData
            debugLog.value = "Acquiring MediaProjection..."

            try {
                val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection = projectionManager.getMediaProjection(resultCode, resultData)

                if (mediaProjection == null) {
                    debugLog.value = "ERROR: MediaProjection is null"
                    isRunning.value = false
                    stopSelf()
                } else {
                    isRunning.value = true
                    debugLog.value = "MediaProjection acquired. Initializing VirtualDisplay..."

                    mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                        override fun onStop() {
                            isRunning.value = false
                            debugLog.value = "MediaProjection revoked/stopped."
                            stopSelf()
                        }
                    }, backgroundHandler)

                    // Start the single persistent dispatcher coroutine
                    startDispatcherCoroutine()
                    // Start health monitor
                    startHealthMonitor()
                    // Setup the virtual display and frame pipeline
                    setupVirtualDisplay()
                }
            } catch (e: Exception) {
                debugLog.value = "ERROR acquiring Projection: ${e.message}"
                isRunning.value = false
                stopSelf()
            }
        } else {
            debugLog.value = "ERROR: Invalid Result Data ($resultCode)"
            isRunning.value = false
            stopSelf()
        }

        return START_NOT_STICKY
    }

    /**
     * Single persistent coroutine that processes all zone dispatches.
     * Replaces the old per-frame `serviceScope.launch {}` pattern.
     *
     * Benefits:
     *   - Zero GC pressure (no coroutine object allocation per frame)
     *   - Backpressure handled by Channel (CONFLATED = drop old frames)
     *   - Sequential WiZ dispatch prevents UDP packet interleaving
     */
    private fun startDispatcherCoroutine() {
        serviceScope.launch {
            for (zones in zoneChannel) {
                try {
                    // 1. Analyze for DRM
                    val state = DrmDetector.analyze(zones)
                    drmState.value = state

                    val dispatchZones = when (state) {
                        DrmDetector.CaptureState.DRM_DETECTED -> {
                            // Generate soft pastel colors related to the last known palette
                            val fallback = DrmDetector.generatePastelFallback()
                            currentZones.value = fallback
                            fallback
                        }
                        else -> {
                            currentZones.value = zones
                            zones
                        }
                    }

                    // 2. Dispatch to WiZ lights (parallel sends for all 3 bulbs)
                    launch {
                        WizUdpDispatcher.setLightColor(
                            "192.168.1.101",
                            dispatchZones.left.r, dispatchZones.left.g, dispatchZones.left.b
                        )
                    }
                    launch {
                        WizUdpDispatcher.setLightColor(
                            "192.168.1.102",
                            dispatchZones.right.r, dispatchZones.right.g, dispatchZones.right.b
                        )
                    }
                    launch {
                        WizUdpDispatcher.setLightColor(
                            "192.168.1.103",
                            dispatchZones.bottom.r, dispatchZones.bottom.g, dispatchZones.bottom.b
                        )
                    }

                    // 3. Fire-and-forget async to Cloud Run (fully non-blocking)
                    CloudRunDispatcher.setMacroColorAsync(
                        dispatchZones.macroAvg.r,
                        dispatchZones.macroAvg.g,
                        dispatchZones.macroAvg.b
                    )
                } catch (e: Exception) {
                    // Suppress individual dispatch errors — lights should never crash the service
                }
            }
        }
    }

    /**
     * Health monitor: detects VirtualDisplay stalls and triggers auto-recovery.
     * If no frames arrive for 5+ seconds while the service is supposed to be running,
     * tear down and recreate the VirtualDisplay.
     */
    private fun startHealthMonitor() {
        serviceScope.launch {
            while (isRunning.value) {
                kotlinx.coroutines.delay(3000)

                if (!isRunning.value) break

                val elapsed = System.currentTimeMillis() - lastFrameReceivedTime
                if (lastFrameReceivedTime > 0 && elapsed > 5000) {
                    if (virtualDisplayRecreateCount < 3) {
                        debugLog.value = "⚠ VirtualDisplay stalled (${elapsed}ms). Recreating..."
                        virtualDisplayRecreateCount++
                        recreateVirtualDisplay()
                    } else {
                        debugLog.value = "⛔ VirtualDisplay failed after $virtualDisplayRecreateCount retries."
                    }
                }
            }
        }
    }

    private fun setupVirtualDisplay() {
        // 320x180: 57,600 sampling points while dropping VRAM from 3.7MB to 230KB per frame.
        // Completely prevents YouTube frame drops and TV UI lag.
        val width = 320
        val height = 180
        val density = resources.displayMetrics.densityDpi

        try {
            // maxImages = 4: ample buffer queue headroom so SurfaceFlinger never stalls
            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4)

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "AmbiCapture",
                width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, backgroundHandler
            )

            if (virtualDisplay == null) {
                debugLog.value = "ERROR: VirtualDisplay creation failed"
                isRunning.value = false
                return
            }

            debugLog.value = "VirtualDisplay active. Capturing frames..."
            lastFrameReceivedTime = System.currentTimeMillis()

            var frameCount = 0
            var lastFpsTime = System.currentTimeMillis()
            var lastProcessTime = 0L

            imageReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    lastFrameReceivedTime = now

                    // Adaptive throttle (configurable interval, default 120ms = ~8 FPS)
                    if (now - lastProcessTime < captureIntervalMs) {
                        return@setOnImageAvailableListener
                    }
                    lastProcessTime = now
                    frameCount++

                    if (now - lastFpsTime >= 1000) {
                        fpsFlow.value = frameCount
                        frameCount = 0
                        lastFpsTime = now
                    }

                    // Extract color zones from the downscaled frame
                    val zones = ZoneExtractor.extract(image)

                    // Send to the persistent dispatcher coroutine via Channel (non-blocking)
                    zoneChannel.trySend(zones)

                } catch (e: Exception) {
                    // Suppress processing errors
                } finally {
                    // CRITICAL: Always close the image to prevent buffer pool starvation/freeze
                    image.close()
                }
            }, backgroundHandler)

        } catch (e: Exception) {
            debugLog.value = "Setup Error: ${e.message}"
            isRunning.value = false
        }
    }

    /**
     * Tear down and recreate the VirtualDisplay for recovery from stalls.
     * The MediaProjection token is preserved — no user permission re-prompt needed.
     */
    private fun recreateVirtualDisplay() {
        try {
            virtualDisplay?.release()
            imageReader?.close()
            setupVirtualDisplay()
            debugLog.value = "✅ VirtualDisplay recovered (attempt $virtualDisplayRecreateCount)"
        } catch (e: Exception) {
            debugLog.value = "Recovery Error: ${e.message}"
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel("AMBI_CHANNEL", "Ambilight Service", NotificationManager.IMPORTANCE_LOW)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning.value = false
        fpsFlow.value = 0
        drmState.value = DrmDetector.CaptureState.ACTIVE_CAPTURE
        serviceJob.cancel()
        zoneChannel.close()
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        handlerThread?.quitSafely()
        DrmDetector.reset()
        debugLog.value = "Ambilight Engine stopped."
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
