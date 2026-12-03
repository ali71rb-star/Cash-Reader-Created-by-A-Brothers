package com.abrothers.cashreader

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        findViewById<TextView>(R.id.aboutText).text =
            "Cash Reader\nCreated by A Brothers\nVersion 1.0\n\n" +
            "Cash Reader helps blind and visually impaired people identify Pakistani currency notes " +
            "(Rs 10, 20, 50, 100, 500, 1000 and 5000).\n\n" +
            "Hold a note in front of the camera. The app announces the amount aloud and also shows " +
            "it on the screen together with a picture of the note.\n\n" +
            "A short beep sounds every 5 seconds while the app is scanning.\n\n" +
            "If something does not work, open Settings > Error Log, copy the log and send it to the developer."
    }
}
