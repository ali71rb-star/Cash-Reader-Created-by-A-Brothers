package com.abrothers.cashreader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class ErrorLogActivity : AppCompatActivity() {
    private lateinit var logText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_error_log)
        logText = findViewById(R.id.logText)
        findViewById<Button>(R.id.copyButton).setOnClickListener { copy() }
        findViewById<Button>(R.id.refreshButton).setOnClickListener { refresh() }
        findViewById<Button>(R.id.clearButton).setOnClickListener {
            ErrorLog.clear(this); refresh()
        }
        refresh()
    }

    private fun refresh() {
        val log = ErrorLog.read(this)
        logText.text = if (log.isBlank()) "No errors recorded." else log
    }

    private fun header(): String =
        "Cash Reader 1.0\nDevice: ${Build.MANUFACTURER} ${Build.MODEL}\nAndroid: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n"

    /** Recent system log lines of this app only (an app can read just its own logcat). */
    private fun logcat(): String = try {
        val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "150"))
        proc.inputStream.bufferedReader().use { it.readText() }
    } catch (e: Throwable) { "" }

    private fun copy() {
        val log = ErrorLog.read(this)
        val system = logcat()
        val all = header() + (if (log.isBlank()) "No errors recorded.\n" else log) +
            (if (system.isBlank()) "" else "\n--- logcat ---\n$system")
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Cash Reader error log", all))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }
}
