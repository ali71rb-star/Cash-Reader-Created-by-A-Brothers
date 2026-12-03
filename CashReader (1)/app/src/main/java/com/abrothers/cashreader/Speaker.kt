package com.abrothers.cashreader

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Announces an amount, either with the recorded voice files (assets/voices/<Name>/<amount>.wav) or with Android TTS. */
class Speaker(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null

    @Volatile
    var busy = false
        private set

    init {
        try {
            tts = TextToSpeech(app) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    try { tts?.language = Locale.ENGLISH } catch (_: Throwable) { }
                } else {
                    ErrorLog.add(app, "TTS", "init failed, status=$status")
                }
            }
        } catch (e: Throwable) {
            ErrorLog.error(app, "TTS init", e)
        }
    }

    fun speakAmount(amount: Int, useTts: Boolean, voice: String, finished: (() -> Unit)? = null) {
        stop()
        if (!useTts) {
            if (playRecorded("voices/$voice/$amount.wav", finished)) return
            ErrorLog.add(app, "Voice", "Recorded voice '$voice' for $amount not available, using TTS")
        }
        speakTts("$amount rupees", finished)
    }

    fun playRecorded(path: String, finished: (() -> Unit)? = null): Boolean {
        busy = true
        val mp = AudioUtil.playAsset(app, path) {
            player = null
            busy = false
            finished?.invoke()
        }
        if (mp == null) { busy = false; return false }
        player = mp
        return true
    }

    fun speakTts(text: String, finished: (() -> Unit)? = null) {
        val t = tts
        if (t == null || !ttsReady) {
            ErrorLog.add(app, "TTS", "engine not ready")
            busy = false
            finished?.invoke()
            return
        }
        busy = true
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                main.post { busy = false; finished?.invoke() }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                main.post {
                    ErrorLog.add(app, "TTS", "speak error")
                    busy = false; finished?.invoke()
                }
            }
        })
        val result = t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cash_reader_utt")
        if (result != TextToSpeech.SUCCESS) {
            ErrorLog.add(app, "TTS", "speak() returned $result")
            busy = false
            finished?.invoke()
        }
    }

    fun stop() {
        busy = false
        try { tts?.stop() } catch (_: Throwable) { }
        player?.let {
            try { it.stop() } catch (_: Throwable) { }
            try { it.release() } catch (_: Throwable) { }
        }
        player = null
    }

    fun shutdown() {
        stop()
        try { tts?.shutdown() } catch (_: Throwable) { }
        tts = null
    }
}
