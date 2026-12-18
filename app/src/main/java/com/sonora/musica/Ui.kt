package com.sonora.musica

import android.content.Context
import android.net.Uri
import androidx.media3.common.text.CueGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import android.os.Bundle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/** Una canción en la cola. key no cambia al reordenar. */
data class QueueEntry(val index: Int, val id: Long, val key: String)

enum class SortBy(val label: String, val ascendingByDefault: Boolean) {
    ADDED("Más recientes", false), TITLE("Por nombre A–Z", true), MODIFIED("Por fecha", false), DURATION("Por duración", true)
}

/** Posición de cada canción en la lista original, para deshacer la mezcla. */
private const val ORDER = "q"
private val MediaItem.order get() = requestMetadata.extras?.getDouble(ORDER) ?: 0.0

private fun MediaItem.withOrder(q: Double): MediaItem = buildUpon()
    .setRequestMetadata(requestMetadata.buildUpon().setExtras(Bundle().apply { putDouble(ORDER, q) }).build())
    .build()

/** Estado de la pantalla, sincronizado con el reproductor del servicio. */
object Ui {
    var controller by mutableStateOf<Player?>(null)
        private set
    /** Canciones guardadas en el teléfono. */
    var device by mutableStateOf<List<Song>>(emptyList())
    var downloads by mutableStateOf<List<Song>>(emptyList())
    var jobs by mutableStateOf<List<Job>>(emptyList())
    /** Biblioteca completa: teléfono + descargas, sin repetir los archivos descargados. */
    val songs: List<Song> by derivedStateOf {
        if (downloads.isEmpty()) device.sortedBy { it.title.lowercase() } else {
            val own = downloads.mapNotNullTo(HashSet()) { d -> d.mediaId.takeIf { it > 0 } }
            (device.filterNot { it.id in own } + downloads).sortedBy { it.title.lowercase() }
        }
    }
    private val byId: Map<Long, Song> by derivedStateOf { songs.associateBy { it.id } }
    /** Resultados online que están en la cola. */
    private val extras = mutableStateMapOf<Long, Song>()

    var playlists by mutableStateOf<List<Playlist>>(emptyList())
    var playlistItems by mutableStateOf<List<PlaylistItem>>(emptyList())
    var bookmarks by mutableStateOf<List<Bookmark>>(emptyList())

    var loaded by mutableStateOf(false)
    var splashDone by mutableStateOf(false)
    var isPlaying by mutableStateOf(false)
        private set
    var currentId by mutableStateOf<Long?>(null)
        private set
    var duration by mutableLongStateOf(0L)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_ALL)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var pitch by mutableFloatStateOf(1f)
        private set
    var upcoming by mutableStateOf<List<QueueEntry>>(emptyList())
        private set
    var favs by mutableStateOf<Set<Long>>(emptySet())
        private set
    var videoMode by mutableStateOf(false)
        private set
    var videoAspect by mutableFloatStateOf(16f / 9f)
        private set
    var buffering by mutableStateOf(false)
        private set
    var error by mutableStateOf<PlaybackException?>(null)
        private set

    var favorites by mutableStateOf<List<Favorite>>(emptyList())
    var plays by mutableStateOf<List<Play>>(emptyList())
    /** El Bluetooth del coche se conectó: abrir el modo coche. */
    var carRequested by mutableStateOf(false)
    /** Canciones ya sonadas, antes de la actual en la cola. */
    var history by mutableStateOf<List<QueueEntry>>(emptyList())
        private set
    var subtitle by mutableStateOf("")
        private set

    var askDownload by mutableStateOf<Song?>(null)
    var askPlaylist by mutableStateOf<Song?>(null)
    var askDelete by mutableStateOf<Song?>(null)
    var askCover by mutableStateOf<Song?>(null)
    /** Canción pedida desde un widget. */
    var pendingPlay by mutableStateOf<SongRef?>(null)
    var theme by mutableStateOf("system")
        private set
    var sortBy by mutableStateOf(SortBy.ADDED)
        private set
    var ascending by mutableStateOf(false)
        private set

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            sync()
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) saveQueue()
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) Radio.extendIfNeeded()
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && !player.isPlaying) savePosition()
        }
        override fun onCues(cueGroup: CueGroup) {
            subtitle = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n")
        }
    }

    fun attach(c: Player) {
        controller = c
        c.addListener(listener)
        videoTrack(true)
        sync()
    }

    fun detach() {
        savePosition()
        videoTrack(false) // en segundo plano solo se necesita el sonido
        controller?.removeListener(listener)
        controller = null
    }

    private fun videoTrack(enabled: Boolean) {
        val c = controller as? MediaController ?: return
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled).build()
    }

    fun load(ctx: Context) {
        val p = Prefs.p(ctx)
        favs = p.getStringSet("favs", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()
        shuffle = p.getBoolean("shuffle", false)
        theme = p.getString("theme", "system")!!
        Config.load(ctx)
        sortBy = SortBy.entries.firstOrNull { it.name == p.getString("sort", null) } ?: SortBy.ADDED
        ascending = p.getBoolean("sort_asc", sortBy.ascendingByDefault)
    }

    fun setTheme(ctx: Context, value: String) {
        theme = value
        Prefs.p(ctx).edit().putString("theme", value).apply()
    }

    fun setSort(ctx: Context, by: SortBy, asc: Boolean) {
        sortBy = by
        ascending = asc
        Prefs.p(ctx).edit().putString("sort", by.name).putBoolean("sort_asc", asc).apply()
    }

    fun sorted(list: List<Song>): List<Song> {
        val out = when (sortBy) {
            SortBy.ADDED -> list.sortedBy { it.added }
            SortBy.TITLE -> list.sortedBy { it.title.lowercase() }
            SortBy.MODIFIED -> list.sortedBy { it.modified }
            SortBy.DURATION -> list.sortedBy { it.duration }
        }
        return if (ascending) out else out.asReversed()
    }

    fun sync() {
        val c = controller ?: return
        isPlaying = c.isPlaying
        currentId = c.currentMediaItem?.mediaId?.toLongOrNull()
        duration = c.duration.takeIf { it > 0 } ?: current()?.duration ?: 0L
        repeat = c.repeatMode
        speed = c.playbackParameters.speed
        pitch = c.playbackParameters.pitch
        buffering = c.playbackState == Player.STATE_BUFFERING
        error = c.playerError
        val size = c.videoSize
        if (size.width > 0 && size.height > 0) videoAspect = size.width * size.pixelWidthHeightRatio / size.height

        val out = ArrayList<QueueEntry>()
        val seen = HashMap<String, Int>()
        val start = c.currentMediaItemIndex
        if (c.mediaItemCount > 0) {
            for (i in start until minOf(c.mediaItemCount, start + 300)) {
                val m = c.getMediaItemAt(i)
                val base = "${m.mediaId}:${m.order}"
                val n = (seen[base] ?: 0) + 1
                seen[base] = n
                out += QueueEntry(i, m.mediaId.toLongOrNull() ?: 0L, "$base:$n")
            }
        }
        upcoming = out
        history = (maxOf(0, start - 30) until minOf(start, c.mediaItemCount)).map {
            QueueEntry(it, c.getMediaItemAt(it).mediaId.toLongOrNull() ?: 0L, "antes:$it")
        }
    }

    fun current(): Song? = currentId?.let { song(it) }
    fun song(id: Long): Song? = byId[id] ?: extras[id]

    private fun remember(list: List<Song>) = list.forEach { if (it.online) extras[it.id] = it }

    private fun saveShuffle(on: Boolean) {
        shuffle = on
        Core.context?.let { Prefs.p(it).edit().putBoolean("shuffle", on).apply() }
    }

    /**
     * Pone la lista en la cola. Mezclar reordena la cola de verdad: ninguna canción se repite
     * hasta terminar la lista y "A continuación" muestra exactamente lo que va a sonar.
     */
    fun play(list: List<Song>, index: Int = 0, shuffled: Boolean = shuffle) {
        val c = controller ?: return
        if (list.isEmpty()) return
        Radio.stop()
        saveShuffle(shuffled)
        remember(list)
        val start = index.coerceIn(0, list.size - 1)
        if (list[start].video) videoMode = true
        var items = list.mapIndexed { i, s -> s.item(videoMode).withOrder(i.toDouble()) }
        if (shuffled) items = listOf(items[start]) + items.filterIndexed { i, _ -> i != start }.shuffled()
        c.shuffleModeEnabled = false
        c.setMediaItems(items, if (shuffled) 0 else start, 0L)
        c.prepare()
        c.play()
    }

    /** Botón "Aleatoria": empieza por una canción al azar. */
    fun playShuffled(list: List<Song>) {
        if (list.isNotEmpty()) play(list, Random.nextInt(list.size), true)
    }

    fun toggleShuffle() {
        val on = !shuffle
        saveShuffle(on)
        val c = controller ?: return
        val count = c.mediaItemCount
        if (count < 2) return
        val current = c.currentMediaItemIndex
        val playing = c.getMediaItemAt(current).order
        val others = (0 until count).filter { it != current }.map { c.getMediaItemAt(it) }
        c.moveMediaItem(current, 0) // la que suena no se interrumpe
        if (on) c.replaceMediaItems(1, count, others.shuffled())
        else {
            val (before, after) = others.sortedBy { it.order }.partition { it.order < playing }
            c.removeMediaItems(1, count)
            c.addMediaItems(after)
            c.addMediaItems(0, before)
        }
    }

    /** Continuo (toda la lista) → repetir una → lineal. */
    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
                else -> Player.REPEAT_MODE_ALL
            }
        }
    }

    /** Cómo sonará lo siguiente que se toque en la búsqueda. */
    fun useVideo(video: Boolean) { videoMode = video }

    /** Cambia entre solo audio y video sin perder la posición. */
    fun changeVideoMode(video: Boolean) {
        if (video == videoMode) return
        videoMode = video
        val c = controller ?: return
        val queue = List(c.mediaItemCount) { c.getMediaItemAt(it) }
        val inQueue = queue.map { m -> m.mediaId.toLongOrNull()?.let { song(it) } }
        if (inQueue.none { it?.online == true }) return // los archivos locales no cambian
        val items = inQueue.mapIndexed { i, s -> s?.item(video)?.withOrder(queue[i].order) ?: queue[i] }
        c.setMediaItems(items, c.currentMediaItemIndex, c.currentPosition)
        c.prepare()
    }

    /** Quita de la cola una canción que se borró. */
    fun removeFromQueue(id: Long) {
        val c = controller ?: return
        for (i in c.mediaItemCount - 1 downTo 0) if (c.getMediaItemAt(i).mediaId == id.toString()) c.removeMediaItem(i)
    }

    fun moveInQueue(from: Int, to: Int) {
        val c = controller ?: return
        if (from in 0 until c.mediaItemCount && to in 0 until c.mediaItemCount) c.moveMediaItem(from, to)
    }

    fun toggle() {
        val c = controller ?: return
        if (c.isPlaying) { c.pause(); return }
        if (c.mediaItemCount == 0) { playShuffled(songs); return }
        if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    fun next() { controller?.seekToNext(); recover() }

    /** Gesto del mini reproductor: siempre la canción anterior, no el inicio de la actual. */
    fun previousSong() { controller?.seekToPreviousMediaItem(); recover() }
    fun prev() { controller?.seekToPrevious(); recover() }

    /** Después de un error el reproductor queda detenido hasta prepararlo otra vez. */
    fun recover() {
        controller?.let { if (it.playerError != null) it.prepare() }
    }

    /** Toca una canción (la agrega si hace falta) en una posición concreta. Para los marcadores. */
    fun playAt(s: Song, positionMs: Long) {
        val c = controller ?: return
        if (currentId != s.id) play(listOf(s))
        c.seekTo(positionMs)
        recover()
        c.play()
    }

    fun playNext(s: Song) {
        val c = controller ?: return
        val playing = c.currentMediaItem
        if (playing == null) { play(listOf(s)); return }
        remember(listOf(s))
        val here = playing.order
        val following = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).order }.filter { it > here }.minOrNull() ?: (here + 1)
        c.addMediaItem(c.currentMediaItemIndex + 1, s.item(videoMode).withOrder((here + following) / 2))
    }

    /** Agrega varias al final de la cola, en ese orden. */
    fun enqueueMany(list: List<Song>) {
        val c = controller ?: return
        if (list.isEmpty() || c.mediaItemCount == 0) return
        remember(list)
        val last = (0 until c.mediaItemCount).maxOf { c.getMediaItemAt(it).order }
        c.addMediaItems(list.mapIndexed { i, s -> s.item(videoMode).withOrder(last + 1 + i) })
    }

    fun enqueue(s: Song) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) { play(listOf(s)); return }
        remember(listOf(s))
        val last = (0 until c.mediaItemCount).maxOf { c.getMediaItemAt(it).order }
        c.addMediaItem(s.item(videoMode).withOrder(last + 1))
    }

    fun setSpeed(ctx: Context, newSpeed: Float, newPitch: Float) {
        controller?.playbackParameters = PlaybackParameters(newSpeed, newPitch)
        Prefs.p(ctx).edit().putFloat("speed", newSpeed).putFloat("pitch", newPitch).apply()
    }

    fun isFav(s: Song) = s.id in favs || (s.remoteId != null && favorites.any { it.song.remoteId == s.remoteId })

    /** Favoritas de la biblioteca y las marcadas en YouTube. */
    fun favoriteSongs(): List<Song> =
        (songs.filter { it.id in favs } + favorites.mapNotNull { it.song.resolve(songs) }).distinctBy { it.id }

    fun toggleFav(ctx: Context, s: Song) {
        val add = !isFav(s)
        val same = if (s.remoteId == null) setOf(s.id)
            else favorites.filter { it.song.remoteId == s.remoteId }.map { it.song.songId }.toSet() + s.id
        favs = if (add) favs + s.id else favs - same
        Prefs.p(ctx).edit().putStringSet("favs", favs.map { it.toString() }.toSet()).apply()
        val app = ctx.applicationContext
        io.launch {
            val dao = SonoraDb.get(app).library()
            if (add) dao.insert(Favorite(s.ref())) else {
                dao.deleteFavorite(s.id, s.remoteId)
                same.forEach { dao.deleteFavorite(it, s.remoteId) }
            }
        }
        if (add && s.online && Config.downloadOnFavorite.value) Downloads.start(app, s, false)
    }

    /* ---- recordar lo último que sonaba ---- */

    private var restored = false

    /** Guarda la cola alrededor de la canción actual. */
    fun saveQueue() {
        val c = controller ?: return
        val ctx = Core.context ?: return
        val n = c.mediaItemCount
        if (n == 0 || !restored) return
        val cur = c.currentMediaItemIndex
        val arr = JSONArray()
        var curId = 0L
        for (i in maxOf(0, cur - 20) until minOf(n, cur + 200)) {
            val m = c.getMediaItemAt(i)
            val id = m.mediaId.toLongOrNull() ?: continue
            val s = song(id) ?: continue
            if (i == cur) curId = id
            arr.put(JSONObject().put("id", s.id).put("t", s.title).put("a", s.artist).put("d", s.duration)
                .put("r", s.remoteId ?: JSONObject.NULL).put("u", s.artUrl ?: JSONObject.NULL).put("o", m.order))
        }
        Prefs.p(ctx).edit().putString("q_json", arr.toString()).putLong("q_cur", curId).putLong("q_pos", c.currentPosition.coerceAtLeast(0)).apply()
    }

    fun savePosition() {
        val c = controller ?: return
        val ctx = Core.context ?: return
        if (c.mediaItemCount == 0 || !restored) return
        Prefs.p(ctx).edit().putLong("q_pos", c.currentPosition.coerceAtLeast(0)).apply()
    }

    /** Al abrir la app sin música en la cola, deja la última canción lista en pausa. */
    fun restoreLast(ctx: Context) {
        val c = controller ?: return
        if (restored) return
        restored = true
        if (c.mediaItemCount > 0) return
        val p = Prefs.p(ctx)
        val json = p.getString("q_json", null) ?: return
        try {
            val arr = JSONArray(json)
            val items = ArrayList<MediaItem>()
            val songsInQueue = ArrayList<Song>()
            var index = 0
            val curId = p.getLong("q_cur", 0L)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ref = SongRef(o.getLong("id"), o.getString("t"), o.getString("a"), o.getLong("d"),
                    o.optString("r").takeIf { it.isNotEmpty() && it != "null" }, o.optString("u").takeIf { it.isNotEmpty() && it != "null" })
                val s = ref.resolve(songs) ?: continue
                if (o.getLong("id") == curId) index = items.size
                songsInQueue += s
                items += s.item(false).withOrder(o.optDouble("o", i.toDouble()))
            }
            if (items.isEmpty()) return
            remember(songsInQueue)
            val pos = if (curId != 0L) p.getLong("q_pos", 0L) else 0L
            c.shuffleModeEnabled = false
            c.setMediaItems(items, index, pos)
            c.playWhenReady = false
            if (!songsInQueue[index].online) c.prepare()
        } catch (_: Exception) {}
    }

    /** Una carátula nueva: cambia la imagen de la notificación y de la cola sin cortar la música. */
    fun coverChanged(s: Song) {
        Art.forget(s)
        val c = controller ?: return
        val art = Covers.customFile(s)?.let { Uri.fromFile(it) } ?: return
        for (i in 0 until c.mediaItemCount) {
            val m = c.getMediaItemAt(i)
            if (m.mediaId != s.id.toString()) continue
            val fresh = m.buildUpon().setMediaMetadata(m.mediaMetadata.buildUpon().setArtworkUri(art).build()).build()
            if (i == c.currentMediaItemIndex) {
                val pos = c.currentPosition
                c.replaceMediaItem(i, fresh)
                c.seekTo(i, pos)
            } else c.replaceMediaItem(i, fresh)
        }
    }

    private val io by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
}
