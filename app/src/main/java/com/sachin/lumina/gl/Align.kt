package com.sachin.lumina.gl

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Luma plane of a (downscaled) frame. */
class Gray(val w: Int, val h: Int, val data: ByteArray)

/** A frame prepared for alignment: coarse (1/4) and fine edge maps. Edges, not brightness, so bracketed exposures still match. */
class Prep(val gray: Gray, val coarse: Gray, val coarseEdges: ByteArray, val fineEdges: ByteArray)

/**
 * Global translation estimator for handheld bursts: coarse exhaustive search on a 1/4-scale edge map,
 * refined on the finer edge map with sub-pixel interpolation. Small motion between burst frames is
 * overwhelmingly translation, and anything this misses is rejected per-pixel on the GPU (ghost weights).
 */
object Align {

    fun decodeGray(jpeg: ByteArray, sample: Int): Gray? {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        val g = ByteArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            val y = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8
            g[i] = y.toByte()
        }
        return Gray(w, h, g)
    }

    private fun down4(g: Gray): Gray {
        val w = g.w / 4
        val h = g.h / 4
        val o = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var s = 0
                for (j in 0 until 4) {
                    val ro = (y * 4 + j) * g.w + x * 4
                    for (i in 0 until 4) s += g.data[ro + i].toInt() and 255
                }
                o[y * w + x] = (s shr 4).toByte()
            }
        }
        return Gray(w, h, o)
    }

    private fun edges(g: Gray): ByteArray {
        val w = g.w
        val h = g.h
        val d = g.data
        val o = ByteArray(w * h)
        for (y in 1 until h - 1) {
            val r = y * w
            for (x in 1 until w - 1) {
                val i = r + x
                val gx = (d[i + 1].toInt() and 255) - (d[i - 1].toInt() and 255)
                val gy = (d[i + w].toInt() and 255) - (d[i - w].toInt() and 255)
                val m = (if (gx < 0) -gx else gx) + (if (gy < 0) -gy else gy)
                o[i] = (if (m > 255) 255 else m).toByte()
            }
        }
        return o
    }

    fun prepare(g: Gray): Prep {
        val c = down4(g)
        return Prep(g, c, edges(c), edges(g))
    }

    /** Edge energy of each frame on the noise-averaged coarse map: higher = sharper (motion-blurred frames score low). */
    fun sharpnessScores(preps: List<Prep>): DoubleArray {
        val out = DoubleArray(preps.size)
        for ((i, p) in preps.withIndex()) {
            val w = p.coarse.w
            val h = p.coarse.h
            var s = 0.0
            for (y in h / 4 until h * 3 / 4 step 2) {
                for (x in w / 4 until w * 3 / 4 step 2) {
                    val e = (p.coarseEdges[y * w + x].toInt() and 255).toDouble()
                    s += e * e
                }
            }
            out[i] = s
        }
        return out
    }

    private fun sad(
        r: ByteArray, c: ByteArray, w: Int, dx: Int, dy: Int,
        x0: Int, y0: Int, x1: Int, y1: Int, step: Int,
    ): Long {
        var s = 0L
        var y = y0
        while (y < y1) {
            val ro = y * w
            val co = (y + dy) * w + dx
            var x = x0
            while (x < x1) {
                val d = (r[ro + x].toInt() and 255) - (c[co + x].toInt() and 255)
                s += if (d < 0) -d else d
                x += step
            }
            y += step
        }
        return s
    }

    /** Shift (in fine-gray pixels) such that cur(x + shift) matches ref(x). */
    fun estimate(ref: Prep, cur: Prep): FloatArray {
        // ---- coarse: whole image at 1/4 scale
        val cw = ref.coarse.w
        val ch = ref.coarse.h
        val range = 6
        val m = range + 2
        var best = Long.MAX_VALUE
        var bx = 0
        var by = 0
        for (dy in -range..range) {
            for (dx in -range..range) {
                val s = sad(ref.coarseEdges, cur.coarseEdges, cw, dx, dy, m, m, cw - m, ch - m, 2)
                if (s < best) { best = s; bx = dx; by = dy }
            }
        }

        // ---- fine: central region of the finer edge map, around the coarse answer
        val w = ref.gray.w
        val h = ref.gray.h
        val x0 = w / 4
        val x1 = w * 3 / 4
        val y0 = h / 4
        val y1 = h * 3 / 4
        val cx = bx * 4
        val cy = by * 4
        val rb = 5
        val n = 2 * rb + 1
        val grid = Array(n) { LongArray(n) }
        var fb = Long.MAX_VALUE
        var bi = 0
        var bj = 0
        for (j in -rb..rb) {
            for (i in -rb..rb) {
                val s = sad(ref.fineEdges, cur.fineEdges, w, cx + i, cy + j, x0, y0, x1, y1, 2)
                grid[j + rb][i + rb] = s
                if (s < fb) { fb = s; bi = i; bj = j }
            }
        }

        // no meaningful improvement over "no motion" -> trust no motion (flat scenes)
        val zero = sad(ref.fineEdges, cur.fineEdges, w, 0, 0, x0, y0, x1, y1, 2)
        if (zero <= (fb * 1.02).toLong()) return floatArrayOf(0f, 0f)

        var sx = 0f
        var sy = 0f
        if (bi > -rb && bi < rb) {
            val a = grid[bj + rb][bi + rb - 1].toDouble()
            val b = grid[bj + rb][bi + rb].toDouble()
            val c = grid[bj + rb][bi + rb + 1].toDouble()
            val den = a - 2 * b + c
            if (den > 0) sx = (0.5 * (a - c) / den).toFloat().coerceIn(-0.5f, 0.5f)
        }
        if (bj > -rb && bj < rb) {
            val a = grid[bj + rb - 1][bi + rb].toDouble()
            val b = grid[bj + rb][bi + rb].toDouble()
            val c = grid[bj + rb + 1][bi + rb].toDouble()
            val den = a - 2 * b + c
            if (den > 0) sy = (0.5 * (a - c) / den).toFloat().coerceIn(-0.5f, 0.5f)
        }
        return floatArrayOf(cx + bi + sx, cy + bj + sy)
    }
}
