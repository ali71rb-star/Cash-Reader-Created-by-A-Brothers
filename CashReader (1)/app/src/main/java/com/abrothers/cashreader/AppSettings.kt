package com.abrothers.cashreader

import android.content.Context

class AppSettings(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("cash_reader", Context.MODE_PRIVATE)

    var voice: String
        get() = p.getString("voice", "Female") ?: "Female"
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
}
