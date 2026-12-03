package com.abrothers.cashreader

import com.google.mlkit.vision.text.Text
import kotlin.math.min

/** Turns OCR text into a Pakistani rupee denomination (10, 20, 50, 100, 500, 1000, 5000). */
object DenominationParser {
    private val VALID = setOf(10, 20, 50, 100, 500, 1000, 5000)
    private val WORDS = listOf(
        Regex("\\bfive\\s+thousand\\b") to 5000,
        Regex("\\bone\\s+thousand\\b") to 1000,
        Regex("\\bfive\\s+hundred\\b") to 500,
        Regex("\\bone\\s+hundred\\b") to 100,
        Regex("\\bfifty\\b") to 50,
        Regex("\\btwenty\\b") to 20,
        Regex("\\bten\\b") to 10
    )

    data class Piece(val text: String, val size: Int, val isLine: Boolean)

    fun pieces(text: Text): List<Piece> {
        val out = ArrayList<Piece>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                line.boundingBox?.let { out.add(Piece(line.text, min(it.width(), it.height()), true)) }
                for (el in line.elements) {
                    el.boundingBox?.let { out.add(Piece(el.text, min(it.width(), it.height()), false)) }
                }
            }
        }
        return out
    }

    fun numberValue(raw: String): Int? {
        var s = raw.uppercase().replace(" ", "").replace(",", "")
        s = s.removePrefix("RS.").removePrefix("RS").removePrefix("PKR")
        s = s.trim('.', '/', '-')
        if (s.isEmpty() || !s.all { it.isDigit() }) return null
        val v = s.toIntOrNull() ?: return null
        return if (v in VALID) v else null
    }

    /** Biggest printed numerals win: scores are summed by on-screen size of the matching text. */
    fun best(pieces: List<Piece>, minSize: Int = 14): Int? {
        val scores = HashMap<Int, Float>()
        for (p in pieces) {
            if (p.size < minSize) continue
            if (!p.isLine) {
                numberValue(p.text)?.let { scores[it] = (scores[it] ?: 0f) + p.size }
            } else {
                val low = p.text.lowercase()
                for ((rx, v) in WORDS) {
                    if (rx.containsMatchIn(low)) { scores[v] = (scores[v] ?: 0f) + p.size * 0.8f; break }
                }
            }
        }
        return scores.maxByOrNull { it.value }?.key
    }
}
