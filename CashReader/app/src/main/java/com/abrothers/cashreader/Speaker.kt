package com.abrothers.cashreader

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Announces an amount, either with the recorded voice files (assets/voices/<Name>/<amount>.wav) or with the
 * phone's TTS (engine and language chosen in Settings: English or Urdu).
 */
class Speaker(context: Context) {
    private val app = context.applicationContext
    private val settings = AppSettings(app)
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var engineInUse = ""
    private var player: MediaPlayer? = null

    @Volatile
    var busy = false
        private set

    init { createTts(settings.ttsEngine) }

    private fun createTts(engine: String) {
        try { tts?.shutdown() } catch (_: Throwable) { }
        ttsReady = false
        engineInUse = engine
        try {
            val listener = TextToSpeech.OnInitListener { status ->
                if (status == TextToSpeech.SUCCESS) ttsReady = true
                else ErrorLog.add(app, "TTS", "init failed, status=$status engine='${engine}'")
            }
            tts = if (engine.isEmpty()) TextToSpeech(app, listener) else TextToSpeech(app, listener, engine)
        } catch (e: Throwable) {
            ErrorLog.error(app, "TTS init", e)
        }
    }

    /** Use another TTS engine (package name). */
    fun setEngine(pkg: String) {
        stop()
        createTts(pkg)
    }

    /** Call when coming back from Settings: switches engine if it was changed there. */
    fun syncEngine() {
        if (settings.ttsEngine != engineInUse) createTts(settings.ttsEngine)
    }

    /** All TTS engines installed on the phone. */
    fun engines(): List<TextToSpeech.EngineInfo> = try {
        if (ttsReady) tts?.engines ?: emptyList() else emptyList()
    } catch (e: Throwable) {
        ErrorLog.error(app, "TTS engines", e); emptyList()
    }

    private fun locale(code: String): Locale = if (code == "ur") Locale("ur", "PK") else Locale.ENGLISH

    fun languageAvailable(code: String): Boolean {
        val t = tts ?: return false
        if (!ttsReady) return false
        return try { t.isLanguageAvailable(locale(code)) >= TextToSpeech.LANG_AVAILABLE } catch (_: Throwable) { false }
    }

    fun speakAmount(amount: Int, useTts: Boolean, voice: String, finished: (() -> Unit)? = null) {
        stop()
        if (!useTts) {
            if (playRecorded("voices/$voice/$amount.wav", finished)) return
            ErrorLog.add(app, "Voice", "Recorded voice '$voice' for $amount not available, using TTS")
        }
        say(Phrases.amountEn(amount), Phrases.amountUr(amount), finished)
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

    /** Speaks with TTS in the language chosen in Settings (English text or Urdu text). */
    fun say(en: String, ur: String, finished: (() -> Unit)? = null) {
        val t = tts
        if (t == null || !ttsReady) {
            ErrorLog.add(app, "TTS", "engine not ready")
            busy = false
            finished?.invoke()
            return
        }
        var text = en
        try {
            if (settings.ttsLang == "ur") {
                if (languageAvailable("ur")) {
                    t.setLanguage(locale("ur"))
                    text = ur
                } else {
                    ErrorLog.add(app, "TTS", "Urdu voice not available in engine '${engineInUse.ifEmpty { "default" }}', speaking English")
                    t.setLanguage(Locale.ENGLISH)
                }
            } else {
                t.setLanguage(Locale.ENGLISH)
            }
        } catch (e: Throwable) {
            ErrorLog.error(app, "TTS language", e)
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
