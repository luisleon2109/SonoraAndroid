package com.sonora.musica

import android.app.PendingIntent
import android.content.Context
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.PlaybackParameters
import android.provider.MediaStore
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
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
    private var features: PlayerFeatures? = null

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
            // Modo Drive: al conectar el Bluetooth elegido como coche
            val car = Config.carDevice.value
            if (car.isNotEmpty() && added.any { it.isSink && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && it.productName.toString() == car }) {
                Ui.carRequested = true
                Handler(Looper.getMainLooper()).postDelayed({ if (p.mediaItemCount > 0) { p.prepare(); p.play() } }, 1200)
            }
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
        Core.context = applicationContext
        Config.load(this)
        // Los enlaces "sonora://yt/<id>" se convierten en el enlace real justo antes de sonar.
        val data = ResolvingDataSource.Factory(DefaultDataSource.Factory(this, OkHttpDataSource.Factory(Http.client))) { spec ->
            if (spec.uri.scheme != "sonora") spec else {
                val kind = spec.uri.getQueryParameter("k")
                if (kind == "subs") return@Factory spec.withUri(subtitleUri(spec.uri.lastPathSegment!!))
                val s = YouTube.streams(spec.uri.lastPathSegment!!)
                val audio = s.audio(if (Config.hifi.value) 320 else 128, Config.language(), m4aOnly = false) ?: s.muxed
                val media = (if (kind == "video") s.video(Config.maxVideoHeight(this)) ?: s.muxed ?: audio else audio)!!
                spec.buildUpon().setUri(Uri.parse(media.url)).setHttpRequestHeaders(mapOf("User-Agent" to media.userAgent)).build()
            }
        }
        // el reductor de voz va dentro de la salida de audio, para canciones en línea y descargadas
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(VocalReducer()))
                    .build()
        }
        val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        fun build(main: Boolean) = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(SonoraSources(DefaultMediaSourceFactory(this).setDataSourceFactory(data)))
            .setAudioAttributes(attrs, main) // solo el principal pide el foco: pausa si entra una llamada u otra app usa el audio
            .setHandleAudioBecomingNoisy(main && Prefs.pauseOnUnplug(this)) // pausa al quitar audífonos
            .setWakeMode(if (main) C.WAKE_MODE_NETWORK else C.WAKE_MODE_NONE)
            .build()
        val player = build(true)

        features = PlayerFeatures(this, player) { build(false) }
        player.addListener(object : Player.Listener {
            private var retries = 0
            private var skipped = 0

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) { retries = 0; skipped = 0 }
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                Prefs.p(this@PlaybackService).edit().putInt("repeat", repeatMode).apply()
            }

            // La música no se detiene por una canción que falla: pide un enlace nuevo o pasa a la siguiente.
            override fun onPlayerError(error: PlaybackException) {
                val uri = player.currentMediaItem?.localConfiguration?.uri ?: return
                if (uri.scheme == "sonora" && error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && retries < 2) {
                    retries++
                    YouTube.forget(uri.lastPathSegment!!)
                    player.prepare()
                } else if (player.playWhenReady && player.hasNextMediaItem() && skipped < 3) {
                    skipped++ // con un límite: sin internet no debe recorrer toda la cola
                    retries = 0
                    Toast.makeText(this@PlaybackService, "No se pudo reproducir, pasando a la siguiente", Toast.LENGTH_SHORT).show()
                    player.seekToNextMediaItem()
                    player.prepare()
                }
            }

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

            // los widgets siguen a la canción, al Play/Pausa y a la carátula
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED,
                        Player.EVENT_TIMELINE_CHANGED, Player.EVENT_POSITION_DISCONTINUITY)) Widgets.update(this@PlaybackService)
            }
        })
        // la barra de progreso avanza cada pocos segundos mientras suena
        val widgetTick = object : Runnable {
            override fun run() {
                if (player.isPlaying) Widgets.update(this@PlaybackService)
                Handler(Looper.getMainLooper()).postDelayed(this, 10_000)
            }
        }
        Handler(Looper.getMainLooper()).postDelayed(widgetTick, 10_000)

        // Reproducción continua: por defecto toda la lista se repite.
        val prefs = Prefs.p(this)
        player.repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_ALL)
        player.playbackParameters = PlaybackParameters(prefs.getFloat("speed", 1f), prefs.getFloat("pitch", 1f))
        Core.player = player
        Core.context = applicationContext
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
                        // Solo la propia app puede indicar una ruta (online y descargas).
                        val own = item.requestMetadata.mediaUri.takeIf { controller.packageName == packageName }
                        if (own != null) item.buildUpon().setUri(own).build()
                        else if (id == null) item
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
        features?.release()
        Eq.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        Core.player = null
        Widgets.update(this)
        super.onDestroy()
    }
}

/** En modo video YouTube entrega imagen y sonido por separado: aquí se reproducen juntos. */
private class SonoraSources(private val base: MediaSource.Factory) : MediaSource.Factory by base {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val uri = mediaItem.localConfiguration?.uri
        if (uri?.scheme != "sonora" || uri.getQueryParameter("k") != "video") return base.createMediaSource(mediaItem)
        val audio = uri.buildUpon().clearQuery().appendQueryParameter("k", "audio").build()
        var picture = mediaItem
        if (Config.subtitles.value != "off") {
            val subtitles = uri.buildUpon().clearQuery().appendQueryParameter("k", "subs").build()
            picture = mediaItem.buildUpon().setSubtitleConfigurations(listOf(
                MediaItem.SubtitleConfiguration.Builder(subtitles)
                    .setMimeType(MimeTypes.APPLICATION_TTML)
                    .setLanguage(subtitleLanguage())
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
            )).build()
        }
        return MergingMediaSource(base.createMediaSource(picture), base.createMediaSource(mediaItem.buildUpon().setUri(audio).build()))
    }
}

private fun subtitleLanguage() = Config.subtitles.value.let { if (it == "device") java.util.Locale.getDefault().language else it }

/** El enlace del subtítulo pedido, o un subtítulo vacío si el video no lo tiene. */
private fun subtitleUri(videoId: String): Uri {
    val found = YouTube.streams(videoId).subtitle(subtitleLanguage())
    if (found != null) return Uri.parse(found.url)
    val empty = "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div></div></body></tt>"
    return Uri.parse("data:application/ttml+xml;base64," + android.util.Base64.encodeToString(empty.toByteArray(), android.util.Base64.NO_WRAP))
}
