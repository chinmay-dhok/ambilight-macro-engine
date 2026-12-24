package com.smarthome.ambilight

import android.graphics.Color
import android.media.Image

object ZoneExtractor {
    data class Rgb(val r: Int, val g: Int, val b: Int)

    data class ExtractedZones(
        val left: Rgb,
        val right: Rgb,
        val bottom: Rgb,
        val macroAvg: Rgb
    )

    fun extract(image: Image): ExtractedZones {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        val limit = buffer.limit()

        var rLeft = 0L; var gLeft = 0L; var bLeft = 0L; var countLeft = 0
        var rRight = 0L; var gRight = 0L; var bRight = 0L; var countRight = 0
        var rBottom = 0L; var gBottom = 0L; var bBottom = 0L; var countBottom = 0
        var rMacro = 0L; var gMacro = 0L; var bMacro = 0L; var countMacro = 0

        // Subsample grid across the 720p frame
        val step = Math.max(1, width / 36)

        // Safe boundaries (avoids top/bottom movie letterbox black bars)
        val safeTop = (height * 0.14).toInt()
        val safeBottom = (height * 0.86).toInt()
        val edgeLeft = (width * 0.18).toInt()
        val edgeRight = (width * 0.82).toInt()
        val bottomZoneTop = (height * 0.68).toInt()

        for (y in safeTop until safeBottom step step) {
            val rowOffset = y * rowStride
            for (x in 0 until width step step) {
                val index = rowOffset + x * pixelStride
                if (index + 2 >= limit) continue

                val r = buffer.get(index).toInt() and 0xFF
                val g = buffer.get(index + 1).toInt() and 0xFF
                val b = buffer.get(index + 2).toInt() and 0xFF

                // Skip dark noise/black margins so colors remain vibrant
                val brightness = r + g + b
                if (brightness < 20) continue

                // Overall Room Macro Average
                rMacro += r; gMacro += g; bMacro += b; countMacro++

                // Left Edge (Balcony Spotlight)
                if (x < edgeLeft) {
                    rLeft += r; gLeft += g; bLeft += b; countLeft++
                }

                // Right Edge (Bedroom Spotlight)
                if (x > edgeRight) {
                    rRight += r; gRight += g; bRight += b; countRight++
                }

                // Bottom Edge (Desk Lamp)
                if (y >= bottomZoneTop && x in edgeLeft..edgeRight) {
                    rBottom += r; gBottom += g; bBottom += b; countBottom++
                }
            }
        }

        val rawLeft = Rgb(safeAvg(rLeft, countLeft), safeAvg(gLeft, countLeft), safeAvg(bLeft, countLeft))
        val rawRight = Rgb(safeAvg(rRight, countRight), safeAvg(gRight, countRight), safeAvg(bRight, countRight))
        val rawBottom = Rgb(safeAvg(rBottom, countBottom), safeAvg(gBottom, countBottom), safeAvg(bBottom, countBottom))
        val rawMacro = Rgb(safeAvg(rMacro, countMacro), safeAvg(gMacro, countMacro), safeAvg(bMacro, countMacro))

        return ExtractedZones(
            left = boostVibrancy(rawLeft),
            right = boostVibrancy(rawRight),
            bottom = boostVibrancy(rawBottom),
            macroAvg = boostVibrancy(rawMacro)
        )
    }

    private fun boostVibrancy(rgb: Rgb): Rgb {
        if (rgb.r == 0 && rgb.g == 0 && rgb.b == 0) return rgb

        val hsv = FloatArray(3)
        Color.RGBToHSV(rgb.r, rgb.g, rgb.b, hsv)

        // Boost saturation by 45% for rich, vivid Ambilight colors (avoids muddy grey/browns)
        hsv[1] = Math.min(1.0f, hsv[1] * 1.45f)

        // Ensure a comfortable minimum brightness floor (20%) so lights don't plunge into complete darkness
        if (hsv[2] > 0.05f) {
            hsv[2] = Math.max(0.20f, Math.min(1.0f, hsv[2] * 1.15f))
        }

        val boosted = Color.HSVToColor(hsv)
        return Rgb(
            (boosted shr 16) and 0xFF,
            (boosted shr 8) and 0xFF,
            boosted and 0xFF
        )
    }

    private fun safeAvg(sum: Long, count: Int): Int {
        if (count == 0) return 0
        return (sum / count).toInt()
    }
}
