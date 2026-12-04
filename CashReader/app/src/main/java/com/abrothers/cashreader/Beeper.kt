package com.abrothers.cashreader

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper

/** Plays assets/beep.wav every 5 seconds while running (not while a voice is speaking). */
class Beeper(private val context: Context, private val canBeep: () -> Boolean) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var player: MediaPlayer? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (canBeep()) {
                player = AudioUtil.playAsset(context.applicationContext, "beep.wav") { player = null }
            }
            handler.postDelayed(this, INTERVAL_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        handler.post(tick)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
        player?.let {
            try { it.stop() } catch (_: Throwable) { }
            try { it.release() } catch (_: Throwable) { }
        }
        player = null
    }

    companion object { const val INTERVAL_MS = 5000L }
}
