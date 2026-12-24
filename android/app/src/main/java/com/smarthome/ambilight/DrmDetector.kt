package com.smarthome.ambilight

import android.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Smart DRM detection engine that distinguishes between:
 *   - Normal screen capture (colors changing, variance present)
 *   - Dark movie scenes (low brightness but color variance > 0)
 *   - DRM-blocked content (uniform near-black with zero variance for consecutive frames)
 *
 * When DRM is detected, generates soft pastel fallback colors derived from the
 * last known good color palette so the room lighting stays related to the video's
 * color profile rather than going pitch black or to a random glow.
 */
object DrmDetector {

    enum class CaptureState {
        ACTIVE_CAPTURE,   // Normal screen capture working
        DARK_SCENE,       // Legitimately dark movie/show scene
        DRM_DETECTED      // DRM secure surface blocked capture
    }

    val captureState = MutableStateFlow(CaptureState.ACTIVE_CAPTURE)

    // Configurable thresholds
    private const val WINDOW_SIZE = 10
    private const val DRM_TRIGGER_THRESHOLD = 7          // frames out of WINDOW_SIZE that must be black
    private const val BLACK_BRIGHTNESS_CEILING = 8       // max avg RGB to consider "black"
    private const val VARIANCE_FLOOR = 3.0f              // color variance below this = uniform
    private const val DARK_SCENE_BRIGHTNESS_CEILING = 35 // below this = dark, but can have variance
    private const val MAX_PALETTE_HISTORY = 5

    // Pastel generation settings
    private const val PASTEL_SATURATION = 0.28f   // soft, desaturated
    private const val PASTEL_VALUE = 0.85f         // bright but not blinding
    private const val PASTEL_HUE_DRIFT = 8.0f      // degrees to drift per cycle
    private const val PASTEL_CYCLE_FRAMES = 60     // frames per full pastel shift

    private data class FrameSignature(
        val avgBrightness: Float,
        val colorVariance: Float,
        val timestamp: Long
    )

    private val frameWindow = ArrayDeque<FrameSignature>(WINDOW_SIZE + 2)
    private val goodPaletteHistory = ArrayDeque<List<ZoneExtractor.Rgb>>(MAX_PALETTE_HISTORY + 2)
    private var pastelPhase = 0

    /**
     * Analyze the latest extracted zones and determine the capture state.
     * Call this every frame from the capture loop.
     *
     * @return The current capture state after analysis
     */
    fun analyze(zones: ZoneExtractor.ExtractedZones): CaptureState {
        val allColors = listOf(zones.left, zones.right, zones.bottom, zones.macroAvg)

        val avgBrightness = allColors.map { (it.r + it.g + it.b) / 3.0f }.average().toFloat()
        val colorVariance = calculateVariance(allColors)

        val sig = FrameSignature(avgBrightness, colorVariance, System.currentTimeMillis())
        frameWindow.addLast(sig)
        if (frameWindow.size > WINDOW_SIZE) frameWindow.removeFirst()

        // Store good palettes when capture is working normally
        if (avgBrightness > DARK_SCENE_BRIGHTNESS_CEILING && colorVariance > VARIANCE_FLOOR) {
            goodPaletteHistory.addLast(allColors)
            if (goodPaletteHistory.size > MAX_PALETTE_HISTORY) goodPaletteHistory.removeFirst()
        }

        // Need enough frames to make a determination
        if (frameWindow.size < 5) {
            captureState.value = CaptureState.ACTIVE_CAPTURE
            return CaptureState.ACTIVE_CAPTURE
        }

        val blackFrameCount = frameWindow.count {
            it.avgBrightness < BLACK_BRIGHTNESS_CEILING && it.colorVariance < VARIANCE_FLOOR
        }

        val state = when {
            // Many consecutive uniform-black frames = DRM is blocking capture
            blackFrameCount >= DRM_TRIGGER_THRESHOLD -> CaptureState.DRM_DETECTED

            // Dark but with color variance = legitimate dark scene (e.g. night scene in movie)
            avgBrightness < DARK_SCENE_BRIGHTNESS_CEILING && colorVariance > VARIANCE_FLOOR ->
                CaptureState.DARK_SCENE

            // Normal capture
            else -> CaptureState.ACTIVE_CAPTURE
        }

        captureState.value = state
        return state
    }

    /**
     * Generate soft pastel fallback zones derived from the last known good palette.
     * Each call advances the pastel phase slightly, creating a gentle drifting effect
     * that stays related to the original video color profile.
     */
    fun generatePastelFallback(): ZoneExtractor.ExtractedZones {
        pastelPhase++

        val basePalette = goodPaletteHistory.lastOrNull()
            ?: listOf(
                ZoneExtractor.Rgb(180, 160, 220),  // soft lavender
                ZoneExtractor.Rgb(160, 200, 220),  // soft sky
                ZoneExtractor.Rgb(200, 180, 160),  // soft peach
                ZoneExtractor.Rgb(180, 200, 180)   // soft sage
            )

        // Derive base hues from the last good palette
        val hues = basePalette.map { extractHue(it) }

        // Generate pastel variants with gentle drift
        val driftOffset = (pastelPhase % PASTEL_CYCLE_FRAMES) * (PASTEL_HUE_DRIFT / PASTEL_CYCLE_FRAMES)

        val pastelLeft = hueToPasstel(hues.getOrElse(0) { 270f } + driftOffset)
        val pastelRight = hueToPasstel(hues.getOrElse(1) { 200f } + driftOffset * 1.3f)
        val pastelBottom = hueToPasstel(hues.getOrElse(2) { 30f } + driftOffset * 0.7f)
        val pastelMacro = hueToPasstel(hues.getOrElse(3) { 150f } + driftOffset * 1.1f)

        return ZoneExtractor.ExtractedZones(
            left = pastelLeft,
            right = pastelRight,
            bottom = pastelBottom,
            macroAvg = pastelMacro
        )
    }

    /**
     * Reset detector state. Call when stopping the capture service.
     */
    fun reset() {
        frameWindow.clear()
        goodPaletteHistory.clear()
        pastelPhase = 0
        captureState.value = CaptureState.ACTIVE_CAPTURE
    }

    // --- Private Helpers ---

    private fun calculateVariance(colors: List<ZoneExtractor.Rgb>): Float {
        if (colors.isEmpty()) return 0f

        val avgR = colors.map { it.r }.average().toFloat()
        val avgG = colors.map { it.g }.average().toFloat()
        val avgB = colors.map { it.b }.average().toFloat()

        return colors.map { color ->
            val dr = color.r - avgR
            val dg = color.g - avgG
            val db = color.b - avgB
            dr * dr + dg * dg + db * db
        }.average().toFloat().let { kotlin.math.sqrt(it.toDouble()).toFloat() }
    }

    private fun extractHue(rgb: ZoneExtractor.Rgb): Float {
        val hsv = FloatArray(3)
        Color.RGBToHSV(rgb.r, rgb.g, rgb.b, hsv)
        return hsv[0] // 0-360 hue
    }

    private fun hueToPasstel(hue: Float): ZoneExtractor.Rgb {
        val normalizedHue = ((hue % 360f) + 360f) % 360f
        val hsv = floatArrayOf(normalizedHue, PASTEL_SATURATION, PASTEL_VALUE)
        val color = Color.HSVToColor(hsv)
        return ZoneExtractor.Rgb(
            (color shr 16) and 0xFF,
            (color shr 8) and 0xFF,
            color and 0xFF
        )
    }
}
