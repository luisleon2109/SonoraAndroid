package com.sonora.musica

import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer

/** Objetos compartidos dentro de la app (el servicio y la pantalla viven en el mismo proceso). */
object Core {
    var player: ExoPlayer? = null
    /** Contexto de la aplicación (no de una pantalla). */
    var context: Context? = null
}

object Prefs {
    fun p(ctx: Context): SharedPreferences = ctx.getSharedPreferences("sonora", Context.MODE_PRIVATE)
    fun pauseOnUnplug(ctx: Context) = p(ctx).getBoolean("pause_unplug", true)
    fun resumeOnConnect(ctx: Context) = p(ctx).getBoolean("resume_connect", true)
}

/** Ecualizador del sistema conectado a la sesión de audio del reproductor. */
object Eq {
    var eq: Equalizer? = null
        private set
    var bass: BassBoost? = null
        private set
    private var sessionId = 0
    var version by mutableLongStateOf(0L)
        private set

    fun attach(ctx: Context, id: Int) {
        if (id == 0 || id == C.AUDIO_SESSION_ID_UNSET || id == sessionId) return
        release()
        sessionId = id
        try {
            eq = Equalizer(0, id)
            bass = try { BassBoost(0, id) } catch (e: Throwable) { null }
            restore(ctx)
        } catch (e: Throwable) {
            eq = null
        }
        version++
    }

    private fun restore(ctx: Context) {
        val p = Prefs.p(ctx)
        val e = eq ?: return
        val on = p.getBoolean("eq_on", false)
        e.setEnabled(on)
        val preset = p.getInt("eq_preset", -1)
        if (preset >= 0 && preset < e.numberOfPresets) {
            try { e.usePreset(preset.toShort()) } catch (_: Throwable) {}
        } else {
            for (b in 0 until e.numberOfBands) {
                val lv = p.getInt("eq_b$b", Int.MIN_VALUE)
                if (lv != Int.MIN_VALUE) try { e.setBandLevel(b.toShort(), lv.toShort()) } catch (_: Throwable) {}
            }
        }
        bass?.let {
            try {
                it.setEnabled(on)
                if (it.strengthSupported) it.setStrength(p.getInt("bass", 0).toShort())
            } catch (_: Throwable) {}
        }
    }

    fun setOn(ctx: Context, on: Boolean) {
        try { eq?.setEnabled(on); bass?.setEnabled(on) } catch (_: Throwable) {}
        Prefs.p(ctx).edit().putBoolean("eq_on", on).apply()
        version++
    }

    fun usePreset(ctx: Context, i: Int) {
        try { eq?.usePreset(i.toShort()) } catch (_: Throwable) {}
        val ed = Prefs.p(ctx).edit().putInt("eq_preset", i)
        eq?.let { e -> for (b in 0 until e.numberOfBands) ed.putInt("eq_b$b", e.getBandLevel(b.toShort()).toInt()) }
        ed.apply()
        version++
    }

    fun setBand(ctx: Context, band: Int, level: Int) {
        try { eq?.setBandLevel(band.toShort(), level.toShort()) } catch (_: Throwable) {}
        Prefs.p(ctx).edit().putInt("eq_b$band", level).putInt("eq_preset", -1).apply()
    }

    fun setBass(ctx: Context, s: Int) {
        try { bass?.setStrength(s.toShort()) } catch (_: Throwable) {}
        Prefs.p(ctx).edit().putInt("bass", s).apply()
    }

    fun reset(ctx: Context) {
        val e = eq ?: return
        for (b in 0 until e.numberOfBands) setBand(ctx, b, 0)
        setBass(ctx, 0)
        version++
    }

    fun release() {
        try { eq?.release() } catch (_: Throwable) {}
        try { bass?.release() } catch (_: Throwable) {}
        eq = null; bass = null; sessionId = 0
    }
}

/** Temporizador para apagar la música. Baja el volumen suavemente los últimos 15 segundos. */
object Sleep {
    private val h = Handler(Looper.getMainLooper())
    var endAt by mutableLongStateOf(0L)
        private set
    var endOfSong by mutableStateOf(false)
        private set
    val active get() = endAt > 0L || endOfSong

    private val tick = object : Runnable {
        override fun run() {
            if (endAt == 0L) return
            val p = Core.player
            val r = endAt - SystemClock.elapsedRealtime()
            if (r <= 0) {
                p?.pause()
                p?.volume = 1f
                endAt = 0L
                return
            }
            p?.volume = if (r < 15_000) r / 15_000f else 1f
            h.postDelayed(this, 250)
        }
    }

    fun start(minutes: Int) {
        cancel()
        endAt = SystemClock.elapsedRealtime() + minutes * 60_000L
        h.post(tick)
    }

    fun startEndOfSong() {
        cancel()
        endOfSong = true
        Core.player?.pauseAtEndOfMediaItems = true
    }

    fun remainingMs() = if (endAt == 0L) 0L else (endAt - SystemClock.elapsedRealtime()).coerceAtLeast(0)

    fun cancel() {
        h.removeCallbacks(tick)
        endAt = 0L
        endOfSong = false
        Core.player?.let { it.volume = 1f; it.pauseAtEndOfMediaItems = false }
    }
}
