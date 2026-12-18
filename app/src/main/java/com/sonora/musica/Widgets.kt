package com.sonora.musica

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.util.Size
import android.view.View
import android.widget.RemoteViews
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.min

/* Los tres widgets de la pantalla de inicio. Los controla el servicio de reproducción. */

class CompactWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = Widgets.update(c)
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: android.os.Bundle?) = Widgets.update(c)
}
class MediumWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = Widgets.update(c)
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: android.os.Bundle?) = Widgets.update(c)
}
class LargeWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = Widgets.update(c)
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: android.os.Bundle?) = Widgets.update(c)
}

/** Botones de los widgets: actúan sobre el reproductor del servicio, sin abrir la app. */
class WidgetAction : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val p = Core.player ?: return
        when (intent.action) {
            Widgets.PLAY_PAUSE -> if (p.isPlaying) p.pause() else { if (p.playbackState == Player.STATE_IDLE) p.prepare(); p.play() }
            Widgets.NEXT -> p.seekToNextMediaItem()
            Widgets.PREV -> p.seekToPreviousMediaItem()
        }
    }
}

object Widgets {
    const val PLAY_PAUSE = "com.sonora.musica.WIDGET_PLAY_PAUSE"
    const val NEXT = "com.sonora.musica.WIDGET_NEXT"
    const val PREV = "com.sonora.musica.WIDGET_PREV"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val classes = listOf(CompactWidget::class.java, MediumWidget::class.java, LargeWidget::class.java)

    private class State(val title: String, val artist: String, val playing: Boolean, val progress: Int, val art: Bitmap?, val live: Boolean)

    private fun ids(ctx: Context) = AppWidgetManager.getInstance(ctx).let { m -> classes.associateWith { m.getAppWidgetIds(ComponentName(ctx, it)) } }

    /** ¿Hay algún widget puesto? Así el servicio no trabaja de más. */
    fun any(ctx: Context) = ids(ctx).values.any { it.isNotEmpty() }

    /** Redibuja los widgets con lo que suena ahora. Seguro de llamar muy seguido: junta las llamadas. */
    fun update(ctx: Context) {
        val app = ctx.applicationContext
        if (!any(app)) return
        // se leen los datos del reproductor en el hilo principal; la carátula y la base de datos, aparte
        val p = Core.player
        val item = p?.currentMediaItem
        val title = item?.mediaMetadata?.title?.toString()
        val artist = item?.mediaMetadata?.artist?.toString().orEmpty()
        val art = item?.mediaMetadata?.artworkUri
        val playing = p?.isPlaying == true
        val d = p?.duration ?: 0L
        val progress = if (d > 0) ((p!!.currentPosition * 1000) / d).toInt().coerceIn(0, 1000) else 0
        val prefs = Prefs.p(app)
        if (title != null) prefs.edit().putString("w_title", title).putString("w_artist", artist).apply()
        job?.cancel()
        job = scope.launch {
            val shownTitle = title ?: prefs.getString("w_title", null) ?: "Sonora"
            val shownArtist = if (title != null) artist else prefs.getString("w_artist", null) ?: "Toca para reproducir"
            val bmp = art?.let { loadArt(app, it.toString(), 256) }
            val state = State(shownTitle, shownArtist, playing, progress, bmp, p != null && item != null)
            val recent = try { recent(app) } catch (_: Exception) { emptyList() }
            val m = AppWidgetManager.getInstance(app)
            for ((cls, widgetIds) in ids(app)) for (id in widgetIds) {
                val views = when (cls) {
                    CompactWidget::class.java -> RemoteViews(app.packageName, R.layout.widget_compact).also { fillCard(app, it, state, controls = false) }
                    MediumWidget::class.java -> RemoteViews(app.packageName, R.layout.widget_medium).also { fillCard(app, it, state, controls = true) }
                    else -> RemoteViews(app.packageName, R.layout.widget_large).also { fillCard(app, it, state, controls = true); fillRecent(app, it, recent) }
                }
                views.setOnClickPendingIntent(R.id.root, open(app, 0))
                try { m.updateAppWidget(id, views) } catch (_: Exception) {}
            }
        }
    }

    private fun open(ctx: Context, code: Int, extras: Intent.() -> Unit = {}): PendingIntent {
        val i = (ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: Intent(ctx, MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply(extras)
        return PendingIntent.getActivity(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(ctx: Context, action: String): PendingIntent =
        PendingIntent.getBroadcast(ctx, action.hashCode(), Intent(action).setClass(ctx, WidgetAction::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun fillCard(ctx: Context, v: RemoteViews, s: State, controls: Boolean) {
        v.setTextViewText(R.id.title, s.title)
        v.setTextViewText(R.id.artist, s.artist)
        if (s.art != null) v.setImageViewBitmap(R.id.art, rounded(s.art, 0.16f)) else v.setImageViewResource(R.id.art, R.drawable.widget_art_default)
        v.setImageViewResource(R.id.play, if (s.playing) R.drawable.ic_w_pause else R.drawable.ic_w_play)
        // sin servicio activo no hay nada que controlar: el botón abre la app, que deja lista la última canción
        v.setOnClickPendingIntent(R.id.play, if (s.live) action(ctx, PLAY_PAUSE) else open(ctx, 1))
        if (controls) {
            v.setProgressBar(R.id.progress, 1000, s.progress, false)
            v.setOnClickPendingIntent(R.id.prev, if (s.live) action(ctx, PREV) else open(ctx, 1))
            v.setOnClickPendingIntent(R.id.next, if (s.live) action(ctx, NEXT) else open(ctx, 1))
        }
    }

    private class Recent(val ref: SongRef, val art: Bitmap?)

    private suspend fun recent(ctx: Context): List<Recent> {
        val plays = SonoraDb.get(ctx).library().playsNow().sortedByDescending { it.last }.distinctBy { it.song.remoteId ?: it.song.songId }.take(4)
        return plays.map { Recent(it.song, loadSongArt(ctx, it.song)) }
    }

    private fun fillRecent(ctx: Context, v: RemoteViews, list: List<Recent>) {
        val cells = listOf(R.id.r0 to (R.id.r0_art to R.id.r0_title), R.id.r1 to (R.id.r1_art to R.id.r1_title),
            R.id.r2 to (R.id.r2_art to R.id.r2_title), R.id.r3 to (R.id.r3_art to R.id.r3_title))
        v.setTextViewText(R.id.recent_label, if (list.isEmpty()) "Reproduce algo para ver tus recientes" else "Recientes")
        cells.forEachIndexed { i, (cell, ids) ->
            val r = list.getOrNull(i)
            v.setViewVisibility(cell, if (r == null) View.INVISIBLE else View.VISIBLE)
            if (r == null) return@forEachIndexed
            v.setTextViewText(ids.second, r.ref.title)
            if (r.art != null) v.setImageViewBitmap(ids.first, rounded(r.art, 0.16f)) else v.setImageViewResource(ids.first, R.drawable.widget_art_default)
            v.setOnClickPendingIntent(cell, open(ctx, 10 + i) {
                putExtra("play_id", r.ref.songId); putExtra("play_title", r.ref.title); putExtra("play_artist", r.ref.artist)
                putExtra("play_dur", r.ref.durationMs); putExtra("play_remote", r.ref.remoteId); putExtra("play_art", r.ref.artUrl)
            })
        }
    }

    /* ---- carátulas ---- */

    private fun loadSongArt(ctx: Context, s: SongRef): Bitmap? {
        val custom = File(ctx.filesDir, "covers/${s.remoteId?.let { "y$it" } ?: "m${s.songId}"}.jpg")
        if (custom.exists()) loadArt(ctx, custom.absolutePath, 160)?.let { return it }
        s.artUrl?.let { u -> loadArt(ctx, u, 160)?.let { return it } }
        if (s.remoteId == null && s.songId > 0 && Build.VERSION.SDK_INT >= 29) try {
            return square(ctx.contentResolver.loadThumbnail(ContentUris.withAppendedId(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, s.songId), Size(160, 160), null), 160)
        } catch (_: Exception) {}
        return null
    }

    /** Carga una carátula (archivo o enlace) ya recortada en cuadro y de tamaño pequeño, como exige un widget. */
    private fun loadArt(ctx: Context, location: String, size: Int): Bitmap? = try {
        val raw = Uri.parse(location).let { u ->
            val path = if (u.scheme == "file") u.path!! else location
            if (path.startsWith("http")) {
                var got: Bitmap? = null
                for (candidate in thumbnailChain(path, false)) {
                    got = try {
                        Http.client.newCall(okhttp3.Request.Builder().url(candidate).build()).execute()
                            .use { r -> if (r.isSuccessful) Art.decode(r.body!!.bytes(), size) else null }
                    } catch (_: java.io.IOException) { null }
                    if (got != null) break
                }
                got
            } else BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 2 })
        }
        raw?.let { square(it, size) }
    } catch (_: Exception) { null }

    private fun square(b: Bitmap, size: Int): Bitmap {
        val side = min(b.width, b.height)
        val crop = Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
        return if (side > size) Bitmap.createScaledBitmap(crop, size, size, true) else crop
    }

    /** Esquinas redondeadas dibujadas en el propio bitmap: funciona en todas las versiones de Android. */
    private fun rounded(b: Bitmap, radius: Float): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = b.width * radius
        c.drawRoundRect(RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()), r, r, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        c.drawBitmap(b, 0f, 0f, paint)
        return out
    }
}
