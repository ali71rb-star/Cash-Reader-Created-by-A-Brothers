package com.abrothers.cashreader

import android.content.Context

class AppSettings(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("cash_reader", Context.MODE_PRIVATE)

    var voice: String
        // "Female" was the old name of the voice that is now called "Fatima"
        get() = (p.getString("voice", "Fatima") ?: "Fatima").let { if (it == "Female") "Fatima" else it }
        set(v) { p.edit().putString("voice", v).apply() }

    var autoFlash: Boolean
        get() = p.getBoolean("autoFlash", false)
        set(v) { p.edit().putBoolean("autoFlash", v).apply() }

    var ttsDefault: Boolean
        get() = p.getBoolean("ttsDefault", false)
        set(v) { p.edit().putBoolean("ttsDefault", v).apply() }

    var logEnabled: Boolean
        get() = p.getBoolean("logEnabled", false)
        set(v) { p.edit().putBoolean("logEnabled", v).apply() }

    /** Package name of the chosen TTS engine; empty = the phone's default engine. */
    var ttsEngine: String
        get() = p.getString("ttsEngine", "") ?: ""
        set(v) { p.edit().putString("ttsEngine", v).apply() }

    /** "en" (English) or "ur" (Urdu) */
    var ttsLang: String
        get() = p.getString("ttsLang", "en") ?: "en"
        set(v) { p.edit().putString("ttsLang", v).apply() }
}
