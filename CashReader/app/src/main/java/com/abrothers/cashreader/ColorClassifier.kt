package com.abrothers.cashreader

import android.graphics.Color
import android.graphics.ImageFormat
import android.media.Image

/**
 * Colour side of the detection. Every Pakistani note has one main colour:
 *  Rs 10 green, Rs 20 orange / burgundy (old: brown), Rs 50 purple (old: purple + red), Rs 100 red (old: red + orange),
 *  Rs 500 deep green, Rs 1000 blue, Rs 5000 brown / mustard.
 * The colour never depends on the way the note is held, so it also works for upside-down or sideways notes.
 */
object ColorClassifier {
    enum class C { GREEN, BLUE, PURPLE, RED, ORANGE }

    class Result(
        val fractions: FloatArray,      // share of each colour class among coloured pixels (order of C)
        val coloured: Float,            // share of the sampled centre area that is clearly coloured
        val dominant: C?,               // main colour, or null when unclear
        val dominantCoverage: Float
    ) {
        fun describe(): String =
            "G=%.2f B=%.2f P=%.2f R=%.2f O=%.2f coloured=%.2f".format(
                fractions[0], fractions[1], fractions[2], fractions[3], fractions[4], coloured
            )
    }

    private val ALLOWED: Map<Int, Set<C>> = mapOf(
        10 to setOf(C.GREEN),
        20 to setOf(C.RED, C.ORANGE),
        50 to setOf(C.PURPLE, C.RED),
        100 to setOf(C.RED, C.ORANGE),
        500 to setOf(C.GREEN),
        1000 to setOf(C.BLUE),
        5000 to setOf(C.ORANGE, C.RED)
    )

    fun compatible(amount: Int, c: C): Boolean = ALLOWED[amount]?.contains(c) ?: true

    private fun classify(h: Float): C = when {
        h < 15f || h >= 325f -> C.RED
        h < 75f -> C.ORANGE          // orange, brown, mustard, olive
        h < 190f -> C.GREEN
        h < 255f -> C.BLUE
        else -> C.PURPLE
    }

    /** Looks at the middle of the camera picture (YUV frame) and finds the main colour. */
    fun analyze(img: Image): Result? {
        if (img.format != ImageFormat.YUV_420_888 || img.planes.size < 3) return null
        val w = img.width
        val h = img.height
        val yP = img.planes[0]
        val uP = img.planes[1]
        val vP = img.planes[2]
        val yB = yP.buffer
        val uB = uP.buffer
        val vB = vP.buffer
        val x0 = (w * 0.2f).toInt()
        val x1 = (w * 0.8f).toInt()
        val y0 = (h * 0.2f).toInt()
        val y1 = (h * 0.8f).toInt()
        val steps = 24
        val counts = IntArray(5)
        var coloured = 0
        var total = 0
        val hsv = FloatArray(3)
        for (i in 0 until steps) {
            for (j in 0 until steps) {
                val x = x0 + (x1 - x0) * i / steps
                val y = y0 + (y1 - y0) * j / steps
                val yi = y * yP.rowStride + x * yP.pixelStride
                val ui = (y / 2) * uP.rowStride + (x / 2) * uP.pixelStride
                val vi = (y / 2) * vP.rowStride + (x / 2) * vP.pixelStride
                if (yi >= yB.limit() || ui >= uB.limit() || vi >= vB.limit()) continue
                val yy = yB.get(yi).toInt() and 0xFF
                val uu = (uB.get(ui).toInt() and 0xFF) - 128
                val vv = (vB.get(vi).toInt() and 0xFF) - 128
                val r = (yy + 1.370705f * vv).toInt().coerceIn(0, 255)
                val g = (yy - 0.337633f * uu - 0.698001f * vv).toInt().coerceIn(0, 255)
                val b = (yy + 1.732446f * uu).toInt().coerceIn(0, 255)
                total++
                Color.RGBToHSV(r, g, b, hsv)
                if (hsv[1] >= 0.22f && hsv[2] >= 0.15f) {
                    coloured++
                    counts[classify(hsv[0]).ordinal]++
                }
            }
        }
        if (total == 0) return null
        val fr = FloatArray(5) { if (coloured > 0) counts[it].toFloat() / coloured else 0f }
        val colouredShare = coloured.toFloat() / total
        var top = 0
        for (k in 1 until 5) if (counts[k] > counts[top]) top = k
        val coverage = counts[top].toFloat() / total
        val dominant = if (colouredShare >= 0.25f && fr[top] >= 0.45f && coverage >= 0.2f) C.values()[top] else null
        return Result(fr, colouredShare, dominant, coverage)
    }

    /**
     * Amount from colour (+ small hints read from the note). Blue and purple are unique. Green, red and orange are shared by
     * several notes, so they also need a hint from the printed text (e.g. THOUSAND, FIVE, a "5" or "1").
     * Returns (amount, weight).
     */
    fun amountFor(c: C, h: DenominationParser.Hints): Pair<Int, Int>? = when (c) {
        C.BLUE -> 1000 to 1
        C.PURPLE -> 50 to 1
        C.GREEN -> when {
            h.five && !h.thousand -> 500 to 2
            h.ten || (h.one && !h.five) -> 10 to 2
            else -> null
        }
        C.ORANGE -> when {
            h.thousand -> 5000 to 2
            h.twenty -> 20 to 2
            h.hundred -> (if (h.five) 500 else 100) to 2
            h.five -> 5000 to 2
            else -> null
        }
        C.RED -> when {
            h.hundred -> (if (h.five) 500 else 100) to 2
            h.twenty -> 20 to 2
            h.one && !h.thousand -> 100 to 2
            else -> null
        }
    }
}
