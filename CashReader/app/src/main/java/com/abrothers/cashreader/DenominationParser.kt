package com.abrothers.cashreader

import android.graphics.Rect
import com.google.mlkit.vision.text.Text
import kotlin.math.min

/** Turns OCR text into a Pakistani rupee denomination (10, 20, 50, 100, 500, 1000, 5000), new or old note design. */
object DenominationParser {
    private val VALID = setOf(10, 20, 50, 100, 500, 1000, 5000)
    private val FIVE_SET = setOf(5, 50, 500, 5000)   // OCR often drops or garbles zeros
    private val ONE_SET = setOf(1, 10, 100, 1000)
    // Letters OCR often confuses with digits on worn / old notes
    private val OCR_FIX = mapOf('O' to '0', 'Q' to '0', 'D' to '0', 'I' to '1', 'L' to '1', '|' to '1', 'S' to '5')

    data class Piece(val text: String, val size: Int, val isLine: Boolean, val ratio: Float = 0f)

    /** amount = detected denomination; confirmed = the printed words (e.g. FIVE THOUSAND) agree with it. */
    data class Result(val amount: Int?, val confirmed: Boolean)

    fun pieces(text: Text): List<Piece> {
        val out = ArrayList<Piece>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                for (el in line.elements) {
                    val b = el.boundingBox ?: continue
                    out.add(Piece(el.text, min(b.width(), b.height()), false, maxOf(b.width(), b.height()).toFloat() / maxOf(1, min(b.width(), b.height()))))
                }
            }
        }
        return out
    }

    /** Box around all recognised text, used to tell the user where to move the note. */
    fun bounds(text: Text): Rect? {
        var r: Rect? = null
        for (block in text.textBlocks) {
            for (line in block.lines) {
                for (el in line.elements) {
                    val b = el.boundingBox ?: continue
                    if (r == null) r = Rect(b) else r.union(b)
                }
            }
        }
        return r
    }

    private fun rawNumber(raw: String): Int? {
        var s = raw.uppercase().replace(" ", "").replace(",", "")
        s = s.removePrefix("RS.").removePrefix("RS").removePrefix("PKR")
        s = s.trim('.', '/', '-', '_', ':', ';', '*', '~')
        if (s.isEmpty() || s.length > 6 || s.none { it.isDigit() }) return null
        val fixed = StringBuilder()
        for (c in s) {
            val d = if (c.isDigit()) c else (OCR_FIX[c] ?: return null)
            fixed.append(d)
        }
        return fixed.toString().toIntOrNull()
    }

    /** minNumeral: numerals smaller than this (pixels) are noise (serial numbers, upside-down garbage) and are ignored. */
    /** Weak clues read from the note (used together with the colour). */
    data class Hints(
        val context: Boolean,   // words like STATE BANK PAKISTAN RUPEES seen -> a note is really in front of the camera
        val thousand: Boolean, val hundred: Boolean, val five: Boolean, val one: Boolean,
        val twenty: Boolean, val ten: Boolean
    )

    fun hints(pieces: List<Piece>, minSize: Int = 20): Hints {
        var context = false; var thousand = false; var hundred = false
        var five = false; var one = false; var twenty = false; var ten = false
        for (p in pieces) {
            if (p.size < minSize) continue
            val letters = p.text.uppercase().filter { it.isLetter() }
            if (letters.contains("PAKIST") || letters.contains("STATE") || letters.contains("TATE") ||
                letters.contains("BANK") || letters.contains("RUPEE") || letters.contains("UPEES")) context = true
            if (letters.length >= 4 && (letters.endsWith("SAND") || letters.contains("THOU") || letters.contains("OUSA"))) thousand = true
            if (letters.contains("NDRED") || letters.contains("HUNDR") || letters.contains("UNDRE")) hundred = true
            if (letters.startsWith("FIVE") || letters.startsWith("FVE") || letters.startsWith("FIV") || letters.startsWith("FİV")) five = true
            if (letters == "ONE") one = true
            if (letters == "TWENTY") twenty = true
            if (letters == "TEN") ten = true
            val v = rawNumber(p.text)
            if (v != null && p.size >= 40) {
                if (v in FIVE_SET) five = true
                if (v in ONE_SET) one = true
                if (v == 20 || v == 2) twenty = true
            }
        }
        return Hints(context, thousand, hundred, five, one, twenty, ten)
    }

    fun analyze(pieces: List<Piece>, minNumeral: Int = 40, minSize: Int = 10): Result {
        var thousand = false
        var hundred = false
        var five = false
        var one = false
        val nums = ArrayList<Pair<Int, Int>>()      // value, size on screen
        val words = HashMap<Int, Float>()           // FIFTY / TWENTY / TEN
        for (p in pieces) {
            if (p.size < minSize) continue
            val letters = p.text.uppercase().filter { it.isLetter() }
            // partial words are fine: FVETHOUSAND, USAND, SAND, THOU, DUSAND ...
            if (letters.length >= 4 && (letters.endsWith("SAND") || letters.contains("THOU") || letters.contains("OUSA"))) {
                thousand = true
            } else if (letters.contains("NDRED") || letters.contains("HUNDR") || letters.contains("UNDRE")) {
                hundred = true
            }
            if (letters.startsWith("FIVE") || letters.startsWith("FVE") || letters.startsWith("FIV") || letters.startsWith("FİV")) five = true
            if (letters == "ONE") one = true
            when (letters) {
                "FIFTY" -> words[50] = (words[50] ?: 0f) + p.size * 0.8f
                "TWENTY" -> words[20] = (words[20] ?: 0f) + p.size * 0.8f
                "TEN" -> words[10] = (words[10] ?: 0f) + p.size * 0.8f
            }
            if (p.size >= minNumeral) rawNumber(p.text)?.let { nums.add(it to p.size) }
        }

        // The words THOUSAND / HUNDRED settle the family; the numerals (even damaged ones) settle 1 or 5.
        if (thousand || hundred) {
            val fiveAmount = if (thousand) 5000 else 500
            val oneAmount = if (thousand) 1000 else 100
            val winner: Int? = when {
                five -> fiveAmount
                one -> oneAmount
                else -> nums.filter { it.first in FIVE_SET || it.first in ONE_SET }
                    .maxByOrNull { it.second }
                    ?.let { if (it.first in FIVE_SET) fiveAmount else oneAmount }
            }
            if (winner != null) return Result(winner, true)
        }

        val scores = HashMap<Int, Float>()
        for ((v, s) in nums) if (v in VALID) scores[v] = (scores[v] ?: 0f) + s
        for ((v, s) in words) scores[v] = (scores[v] ?: 0f) + s
        val top = scores.maxByOrNull { it.value }?.key
        return Result(top, top != null && words.containsKey(top))
    }
}
