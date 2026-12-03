package com.abrothers.cashreader

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {
    private lateinit var settings: AppSettings
    private lateinit var speaker: Speaker
    private lateinit var voiceLabel: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        settings = AppSettings(this)
        speaker = Speaker(this)
        voiceLabel = findViewById(R.id.voiceLabel)

        val voices = try {
            assets.list("voices")?.sorted()?.takeIf { it.isNotEmpty() } ?: listOf("Fatima")
        } catch (e: Throwable) {
            ErrorLog.error(this, "List voices", e); listOf("Fatima")
        }
        val spinner = findViewById<Spinner>(R.id.voiceSpinner)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, voices)
        val current = voices.indexOf(settings.voice).let { if (it >= 0) it else 0 }
        spinner.setSelection(current)
        voiceLabel.text = "Select your voice: ${voices[current]}"
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                settings.voice = voices[position]
                voiceLabel.text = "Select your voice: ${voices[position]}"
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val flash = findViewById<CheckBox>(R.id.autoFlashCheck)
        flash.isChecked = settings.autoFlash
        flash.setOnCheckedChangeListener { _, checked -> settings.autoFlash = checked }

        val tts = findViewById<CheckBox>(R.id.ttsDefaultCheck)
        tts.isChecked = settings.ttsDefault
        tts.setOnCheckedChangeListener { _, checked -> settings.ttsDefault = checked }

        val guide = findViewById<CheckBox>(R.id.guideCheck)
        guide.isChecked = settings.guide
        guide.setOnCheckedChangeListener { _, checked -> settings.guide = checked }

        findViewById<Button>(R.id.testTtsButton).setOnClickListener {
            speaker.stop(); speaker.speakTts("100 rupees")
        }
        findViewById<Button>(R.id.testCustomButton).setOnClickListener {
            speaker.speakAmount(100, false, settings.voice)
        }
        findViewById<Button>(R.id.aboutButton).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
    }

    override fun onPause() {
        super.onPause()
        speaker.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        speaker.shutdown()
    }
}
