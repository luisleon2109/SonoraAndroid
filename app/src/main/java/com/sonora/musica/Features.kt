package com.sonora.musica

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* Funciones de los ajustes que viven junto al reproductor, en el servicio. */

/** Iguala el volumen: comprime los picos y sube lo que suena bajo. Android 9 o superior. */
object Loudness {
    private var effect: Any? = null

    fun attach(sessionId: Int, on: Boolean) {
        release()
        if (on && Build.VERSION.SDK_INT >= 28 && sessionId != 0) try { effect = create(sessionId) } catch (_: Throwable) {}
    }

    @androidx.annotation.RequiresApi(28)
    private fun create(sessionId: Int): DynamicsProcessing {
        val config = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, false, 0, true, 1, false, 0, true).build()
        return DynamicsProcessing(0, sessionId, config).apply {
            setMbcBandAllChannelsTo(0, DynamicsProcessing.MbcBand(true, 20000f, 10f, 150f, 3f, -22f, 6f, -80f, 1f, 0f, 6f))
            setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f))
            enabled = true
        }
    }

    fun release() {
        if (Build.VERSION.SDK_INT >= 28) try { (effect as DynamicsProcessing?)?.release() } catch (_: Throwable) {}
        effect = null
    }
}

/** Elige el preset del ecualizador que corresponde al género. */
fun presetFor(genre: String, presets: List<String>): Int {
    val g = genre.lowercase()
    val wanted = when {
        listOf("metal").any { it in g } -> "heavy metal"
        listOf("rock", "punk", "grunge").any { it in g } -> "rock"
        listOf("hip", "rap", "trap", "reggaet", "urban").any { it in g } -> "hip hop"
        listOf("electr", "dance", "house", "techno", "edm", "cumbia", "salsa", "bachata", "merengue").any { it in g } -> "dance"
        listOf("classic", "clásic", "orchestr").any { it in g } -> "classical"
        listOf("jazz", "blues", "soul").any { it in g } -> "jazz"
        listOf("folk", "acoust", "country").any { it in g } -> "folk"
        "pop" in g -> "pop"
        else -> return -1
    }
    return presets.indexOfFirst { it.lowercase() == wanted }
}

private val MediaItem.sonoraKind get() = localConfiguration?.uri?.takeIf { it.scheme == "sonora" }?.getQueryParameter("k")

class PlayerFeatures(private val context: Context, private val player: ExoPlayer) : Player.Listener {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var listened = 0L
    private var counted = false
    private var lastTick = SystemClock.elapsedRealtime()
    private var fading = false

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (player.isPlaying) listened += now - lastTick
            lastTick = now
            count()
            fade()
            video()
            handler.postDelayed(this, 200)
        }
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!Config.lockedPlayback.value && isVideo()) player.pause()
        }
    }

    // los ajustes se aplican al momento, sin reiniciar la música
    private val onSetting = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "skip_silence" || key == "normalize") apply()
    }

    init {
        player.addListener(this)
        apply()
        Prefs.p(context).registerOnSharedPreferenceChangeListener(onSetting)
        ContextCompat.registerReceiver(context, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        handler.post(tick)
    }

    private fun apply() {
        player.skipSilenceEnabled = Config.skipSilence.value
        Loudness.attach(player.audioSessionId, Config.normalize.value)
    }

    fun release() {
        handler.removeCallbacks(tick)
        scope.cancel()
        Prefs.p(context).unregisterOnSharedPreferenceChangeListener(onSetting)
        try { context.unregisterReceiver(screenOff) } catch (_: Exception) {}
        Loudness.release()
    }

    override fun onAudioSessionIdChanged(audioSessionId: Int) = Loudness.attach(audioSessionId, Config.normalize.value)

    private fun isVideo(): Boolean {
        val item = player.currentMediaItem ?: return false
        return item.sonoraKind == "video" || player.videoSize.width > 0
    }

    /** Una reproducción cuenta al escuchar 30 segundos (o la mitad, si es más corta). */
    private fun count() {
        if (counted) return
        val item = player.currentMediaItem ?: return
        val duration = player.duration.takeIf { it > 0 } ?: return
        if (listened < minOf(30_000, duration / 2)) return
        counted = true
        Stats.markToday(context)
        val meta = item.mediaMetadata
        val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
        val id = item.mediaId.toLongOrNull() ?: return
        val art = meta.artworkUri?.toString()
        val ref = SongRef(id, meta.title?.toString().orEmpty(), meta.artist?.toString().orEmpty(), duration,
            uri?.takeIf { it.scheme == "sonora" }?.lastPathSegment, art?.takeIf { it.startsWith("http") })
        scope.launch(Dispatchers.IO) {
            val dao = SonoraDb.get(context).library()
            val key = ref.remoteId ?: item.mediaId
            dao.insert(Play(key, ref, (dao.play(key)?.count ?: 0) + 1, System.currentTimeMillis()))
        }
    }

    /** Fundido de salida al terminar y de entrada al empezar (no mezcla dos canciones a la vez). */
    private fun fade() {
        val length = Config.fade.value * 1000L
        val sleeping = Sleep.endAt > 0 && Sleep.remainingMs() < 15_000 // el temporizador manda
        if (sleeping) return
        val duration = player.duration
        if (length == 0L || duration <= length * 2) {
            if (fading) { player.volume = 1f; fading = false }
            return
        }
        val position = player.currentPosition
        player.volume = (minOf(position, duration - position) / length.toFloat()).coerceIn(0.05f, 1f)
        fading = true
    }

    private fun video() {
        val video = isVideo()
        // sin reproducción automática, cada video se detiene al terminar
        val stop = Sleep.endOfSong || (video && !Config.autoplayVideo.value)
        if (player.pauseAtEndOfMediaItems != stop) player.pauseAtEndOfMediaItems = stop
        if (video && Config.resumeVideo.value && player.isPlaying) {
            val id = player.currentMediaItem?.mediaId ?: return
            val position = player.currentPosition
            val left = player.duration - position
            val p = context.getSharedPreferences("posiciones", Context.MODE_PRIVATE)
            if (position > 10_000 && left > 10_000) p.edit().putLong(id, position).apply() else if (p.contains(id)) p.edit().remove(id).apply()
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        listened = 0
        counted = false
        if (mediaItem == null) return
        if (Config.resumeVideo.value && mediaItem.sonoraKind != "audio" && player.currentPosition < 1000) {
            val saved = context.getSharedPreferences("posiciones", Context.MODE_PRIVATE).getLong(mediaItem.mediaId, 0)
            if (saved > 0) player.seekTo(saved)
        }
        if (Config.eqByGenre.value) applyGenre(mediaItem)
    }

    private fun applyGenre(item: MediaItem) {
        val id = item.mediaId.toLongOrNull()?.takeIf { it > 0 } ?: return
        if (Build.VERSION.SDK_INT < 30) return
        scope.launch {
            val genre = withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.query(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                        arrayOf(MediaStore.Audio.Media.GENRE), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                } catch (_: Exception) { null }
            } ?: return@launch
            val eq = Eq.eq ?: return@launch
            val index = presetFor(genre, (0 until eq.numberOfPresets).map { eq.getPresetName(it.toShort()) })
            if (index >= 0) { Eq.setOn(context, true); Eq.usePreset(context, index) }
        }
    }
}
