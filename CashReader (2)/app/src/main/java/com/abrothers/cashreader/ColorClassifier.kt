package com.abrothers.cashreader

import android.graphics.Color
import android.graphics.ImageFormat
import android.media.Image

object ColorClassifier {
    enum class C { GREEN, BLUE, PURPLE, RED, ORANGE }

    class Result(
        val fractions: FloatArray,
        val coloured: Float,
        val dominant: C?,
        val dominantCoverage: Float,
        val meanHue: Float
    ) {
        fun fractionOf(c: C): Float = fractions[c.ordinal]

        fun describe(): String =
            "G=%.2f B=%.2f P=%.2f R=%.2f O=%.2f coloured=%.2f hue=%.0f".format(
                fractions[0], fractions[1], fractions[2], fractions[3], fractions[4], coloured, meanHue
            )
    }

    private val ALLOWED: Map<Int, Set<C>> = mapOf(
        10 to setOf(C.GREEN),
        20 to setOf(C.RED, C.ORANGE),
        50 to setOf(C.PURPLE, C.RED),
        100 to setOf(C.RED, C.ORANGE),
        500 to setOf(C.GREEN, C.ORANGE, C.RED),
        1000 to setOf(C.BLUE),
        5000 to setOf(C.ORANGE, C.RED)
    )

    fun compatible(amount: Int, c: C): Boolean = ALLOWED[amount]?.contains(c) ?: true

    private fun classify(h: Float): C = when {
        h < 15f || h >= 325f -> C.RED
        h < 75f -> C.ORANGE
        h < 190f -> C.GREEN
        h < 255f -> C.BLUE
        else -> C.PURPLE
    }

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
        val hueSum = FloatArray(5)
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
                    val cls = classify(hsv[0]).ordinal
                    counts[cls]++
                    hueSum[cls] += if (hsv[0] > 180f) hsv[0] - 360f else hsv[0]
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
        val mean = if (counts[top] > 0) hueSum[top] / counts[top] else 0f
        return Result(fr, colouredShare, dominant, coverage, if (mean < 0f) mean + 360f else mean)
    }

    fun amountFor(c: C, h: DenominationParser.Hints, frac: Float): Pair<Int, Int>? = when (c) {
        C.BLUE -> if (h.thousand && h.one && !h.five && frac >= 0.75f) 1000 to 2 else null
        C.PURPLE -> if (frac >= 0.75f) 50 to 1 else null
        C.GREEN -> when {
            h.hundred && h.five -> 500 to 2
            h.ten -> 10 to 2
            else -> null
        }
        C.ORANGE -> when {
            h.thousand && h.five && !h.one -> 5000 to 2
            h.hundred && h.five -> 500 to 2
            h.twenty -> 20 to 2
            else -> null
        }
        C.RED -> when {
            h.hundred && h.five -> 500 to 2
            h.hundred && !h.thousand -> 100 to 2
            h.twenty -> 20 to 2
            else -> null
        }
    }
}
