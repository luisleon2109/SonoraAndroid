package com.sonora.musica

import android.app.PendingIntent
import android.content.ContentUris
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Servicio que mantiene la música sonando en segundo plano y con la pantalla bloqueada.
 * Media3 muestra solo los controles en la notificación y en la pantalla de bloqueo.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var pausedByUnplug = false
    private lateinit var audio: AudioManager

    private val headsetTypes = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        26 // TYPE_BLE_HEADSET
    )

    // Al conectar audífonos (cable o Bluetooth) vuelve a sonar si se había pausado al quitarlos.
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            val p = session?.player ?: return
            if (pausedByUnplug && Prefs.resumeOnConnect(this@PlaybackService) &&
                added.any { it.isSink && it.type in headsetTypes }
            ) {
                pausedByUnplug = false
                // pequeña espera para que el Bluetooth termine de conectarse
                Handler(Looper.getMainLooper()).postDelayed({ p.play() }, 700)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true // pausa si entra una llamada u otra app usa el audio
            )
            .setHandleAudioBecomingNoisy(Prefs.pauseOnUnplug(this)) // pausa al quitar audífonos
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                when {
                    !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> pausedByUnplug = true
                    !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> Sleep.cancel()
                    playWhenReady -> pausedByUnplug = false
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                Eq.attach(this@PlaybackService, audioSessionId)
            }
        })

        Core.player = player
        Eq.attach(this, player.audioSessionId)

        val open = packageManager.getLaunchIntentForPackage(packageName)
        val pi = PendingIntent.getActivity(
            this, 0, open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        session = MediaSession.Builder(this, player)
            .setSessionActivity(pi)
            .setCallback(object : MediaSession.Callback {
                // Convierte el id de cada canción en la ruta del archivo en el teléfono.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> {
                    val out = mediaItems.map { item ->
                        val id = item.mediaId.toLongOrNull()
                        if (id == null) item
                        else item.buildUpon()
                            .setUri(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id))
                            .build()
                    }.toMutableList()
                    return Futures.immediateFuture(out)
                }
            })
            .build()

        audio = getSystemService(AudioManager::class.java)
        audio.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        // si cierras la app deslizándola pero la música suena, sigue sonando
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        try { audio.unregisterAudioDeviceCallback(deviceCallback) } catch (_: Throwable) {}
        Sleep.cancel()
        Eq.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        Core.player = null
        super.onDestroy()
    }
}
