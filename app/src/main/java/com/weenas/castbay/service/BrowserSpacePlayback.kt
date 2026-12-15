package com.weenas.castbay.service

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import android.content.Context
import java.io.File

/** The player and all commands are confined to the main thread. */
internal object BrowserSpacePlayback {
    var player: ExoPlayer? = null
        private set
    fun open(context: Context, file: File): ExoPlayer {
        close()
        return ExoPlayer.Builder(context.applicationContext).build().also {
            player = it
            it.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
            it.prepare()
            it.play()
        }
    }
    fun control(action: String) {
        when (action) {
            "pause" -> player?.pause()
            "resume" -> player?.play()
            "stop" -> close()
        }
    }
    fun close() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { close() }
            return
        }
        player?.release()
        player = null
    }
}
