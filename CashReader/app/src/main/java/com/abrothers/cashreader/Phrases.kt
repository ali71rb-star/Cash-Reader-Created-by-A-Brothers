package com.abrothers.cashreader

/** Everything the app says with TTS, in English and Urdu. */
object Phrases {
    fun amountEn(a: Int) = "You have $a rupees"
    fun amountUr(a: Int) = "آپ کے پاس ${urduWords(a)} روپے ہیں"

    private fun urduWords(a: Int) = when (a) {
        10 -> "دس"
        20 -> "بیس"
        50 -> "پچاس"
        100 -> "ایک سو"
        500 -> "پانچ سو"
        1000 -> "ایک ہزار"
        5000 -> "پانچ ہزار"
        else -> a.toString()
    }

    fun amount(a: Int, lang: String) = if (lang == "ur") amountUr(a) else amountEn(a)

    fun flashEn(on: Boolean) = if (on) "Flashlight on" else "Flashlight off"
    fun flashUr(on: Boolean) = if (on) "فلیش لائٹ آن ہے" else "فلیش لائٹ بند ہے"

    const val NO_FLASH_EN = "No flashlight available"
    const val NO_FLASH_UR = "فلیش لائٹ موجود نہیں ہے"

    fun languageName(code: String) = if (code == "ur") "Urdu" else "English"
}
