package com.sachin.lumina.cam

import android.graphics.Bitmap
import com.sachin.lumina.gl.FilterParams
import kotlin.math.abs
import kotlin.math.max

/**
 * "AI Enhance": looks at the photo's histogram and colour balance and picks the correction a
 * photo editor would: set black/white points, brighten or darken to a pleasing mean, open shadows,
 * rescue blown highlights, neutralise a colour cast and add a little vibrance.
 * It runs on a small copy of the photo (a few ms); the correction is then applied at full resolution on the GPU.
 */
object AutoEnhance {

    fun analyze(src: Bitmap, base: FilterParams, night: Boolean = false, evBias: Float = 0f): FilterParams {
        val longSide = max(src.width, src.height)
        val k = 200f / longSide
        val w = (src.width * k).toInt().coerceAtLeast(8)
        val h = (src.height * k).toInt().coerceAtLeast(8)
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== src) small.recycle()

        val hist = IntArray(256)
        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        var sat = 0.0
        for (c in px) {
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val l = ((0.2126f * r + 0.7152f * g + 0.0722f * b)).toInt().coerceIn(0, 255)
            hist[l]++
            sr += r; sg += g; sb += b
            val mx = max(r, max(g, b)); val mn = minOf(r, minOf(g, b))
            sat += (mx - mn) / 255.0
        }
        val n = px.size.toDouble()
        fun pct(p: Double): Float {
            val target = n * p
            var acc = 0
            for (i in 0..255) {
                acc += hist[i]
                if (acc >= target) return i.toFloat()
            }
            return 255f
        }
        val p005 = pct(0.005)
        val p10 = pct(0.10)
        val p99 = pct(0.99)
        val p995 = pct(0.995)
        var meanL = 0f
        for (i in 0..255) meanL += i * hist[i]
        meanL = meanL / px.size / 255f

        // levels: only stretch when there is real headroom, and never aggressively
        val black = (p005 / 255f * 0.85f).coerceIn(0f, 0.07f)
        val white = (p995 / 255f).coerceIn(0.88f, 1f)

        // exposure toward a pleasing mean luminance (skip when the scene is intentionally dark/bright)
        val expo = ((0.44f - meanL) * (if (night) 1.9f else 1.5f)).coerceIn(-0.45f, (if (night) 1.4f else 0.55f) + evBias)

        val shadows = (if (p10 < 50f) 0.15f + (50f - p10) / 50f * 0.45f else 0.12f) + (if (night) 0.2f else 0f)
        val highlights = if (p99 > 242f) -0.3f else -0.12f

        // gentle grey-world white balance, damped because skies / foliage legitimately skew colour
        val avgR = (sr / n).toFloat()
        val avgG = (sg / n).toFloat()
        val avgB = (sb / n).toFloat()
        // night scenes are lit by orange / green street lamps: correct that cast harder
        val wbK = if (night) 0.7f else 0.45f
        val wbMax = if (night) 0.2f else 0.12f
        val temp = ((avgB - avgR) / 255f * wbK).coerceIn(-wbMax, wbMax)
        val tint = ((avgG - (avgR + avgB) / 2f) / 255f * 0.35f).coerceIn(-wbMax / 2f, wbMax / 2f)

        val meanSat = (sat / n).toFloat()
        val satBoost = if (meanSat < 0.25f) 1.1f else 1.04f

        return base.copy(
            exposure = base.exposure + expo,
            blackPoint = max(base.blackPoint, black),
            whitePoint = minOf(base.whitePoint, white),
            shadows = base.shadows + shadows,
            highlights = base.highlights + highlights,
            temperature = base.temperature + temp,   // bluish cast -> warm up, yellowish cast -> cool down
            tint = base.tint + tint,
            saturation = base.saturation * satBoost,
            vibrance = base.vibrance + 0.18f,
            clarity = base.clarity + 0.15f,
            sharpen = base.sharpen + 0.1f,
        )
    }

    @Suppress("unused")
    private fun near(a: Float, b: Float) = abs(a - b) < 0.001f
}
