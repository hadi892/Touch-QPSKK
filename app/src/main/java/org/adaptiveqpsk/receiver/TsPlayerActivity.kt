package org.adaptiveqpsk.receiver

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File

class TsPlayerActivity : ComponentActivity() {
    private var player: ExoPlayer? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("ts_path") ?: run { finish(); return }
        val file = File(path)
        if (!file.exists() || file.length() < 188L) { finish(); return }
        val view = PlayerView(this)
        setContentView(view)
        player = ExoPlayer.Builder(this).build().also {
            view.player = it
            it.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            it.prepare()
            it.playWhenReady = true
        }
    }
    override fun onStop() {
        player?.release()
        player = null
        super.onStop()
    }
}
