package com.abrothers.cashreader

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer

object AudioUtil {
    /** Plays a file from the assets folder. Returns the player, or null if it could not start. */
    fun playAsset(context: Context, path: String, onFinished: () -> Unit): MediaPlayer? {
        var mp: MediaPlayer? = null
        return try {
            val afd = context.assets.openFd(path)
            val player = MediaPlayer()
            mp = player
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            } finally {
                afd.close()
            }
            player.setOnCompletionListener { m -> m.release(); onFinished() }
            player.setOnErrorListener { m, what, extra ->
                ErrorLog.add(context, "MediaPlayer", "error what=$what extra=$extra path=$path")
                m.release(); onFinished(); true
            }
            player.prepare()
            player.start()
            player
        } catch (e: Throwable) {
            ErrorLog.error(context, "Play $path", e)
            try { mp?.release() } catch (_: Throwable) { }
            null
        }
    }
}
