package com.sonora.musica

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity() {
    private var controllerFuture: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Core.context = applicationContext
        Ui.load(this)
        playFromWidget(intent)
        setContent { SonoraApp() }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        playFromWidget(intent)
    }

    /** Un acceso rápido del widget grande: se reproduce en cuanto la biblioteca esté lista. */
    private fun playFromWidget(i: android.content.Intent?) {
        if (i == null) return
        val id = i.getLongExtra("play_id", 0L)
        if (id == 0L) return
        Ui.pendingPlay = SongRef(id, i.getStringExtra("play_title").orEmpty(), i.getStringExtra("play_artist").orEmpty(),
            i.getLongExtra("play_dur", 0L), i.getStringExtra("play_remote"), i.getStringExtra("play_art"))
        i.removeExtra("play_id")
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        controllerFuture = f
        f.addListener({
            try { Ui.attach(f.get()) } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        Ui.detach()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }
}
