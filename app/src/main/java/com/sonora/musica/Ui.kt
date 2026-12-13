package com.sonora.musica

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlin.random.Random

/** Estado de la pantalla, sincronizado con el reproductor del servicio. */
object Ui {
    var controller by mutableStateOf<MediaController?>(null)
        private set
    var songs by mutableStateOf<List<Song>>(emptyList())
    var loaded by mutableStateOf(false)
    var isPlaying by mutableStateOf(false)
        private set
    var currentId by mutableStateOf<Long?>(null)
        private set
    var duration by mutableLongStateOf(0L)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
        private set
    /** Pares (posición en la cola, id de canción) en el orden en que van a sonar. */
    var upcoming by mutableStateOf<List<Pair<Int, Long>>>(emptyList())
        private set
    var favs by mutableStateOf<Set<Long>>(emptySet())
        private set

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = sync()
    }

    fun attach(c: MediaController) {
        controller = c
        c.addListener(listener)
        sync()
    }

    fun detach() {
        controller?.removeListener(listener)
        controller = null
    }

    fun loadFavs(ctx: Context) {
        favs = Prefs.p(ctx).getStringSet("favs", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()
    }

    fun sync() {
        val c = controller ?: return
        isPlaying = c.isPlaying
        currentId = c.currentMediaItem?.mediaId?.toLongOrNull()
        duration = c.duration.coerceAtLeast(0)
        shuffle = c.shuffleModeEnabled
        repeat = c.repeatMode
        val tl = c.currentTimeline
        val out = ArrayList<Pair<Int, Long>>()
        var i = c.currentMediaItemIndex
        if (!tl.isEmpty && i != C.INDEX_UNSET && i < c.mediaItemCount) {
            out += i to (c.getMediaItemAt(i).mediaId.toLongOrNull() ?: 0L)
            var n = 0
            while (n < 300) {
                i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
                if (i == C.INDEX_UNSET) break
                out += i to (c.getMediaItemAt(i).mediaId.toLongOrNull() ?: 0L)
                n++
            }
        }
        upcoming = out
    }

    fun current(): Song? = currentId?.let { id -> songs.firstOrNull { it.id == id } }
    fun song(id: Long): Song? = songs.firstOrNull { it.id == id }

    fun play(list: List<Song>, index: Int = 0, shuffled: Boolean = false) {
        val c = controller ?: return
        if (list.isEmpty()) return
        val start = if (shuffled) Random.nextInt(list.size) else index.coerceIn(0, list.size - 1)
        c.setMediaItems(list.map { it.item() }, start, 0L)
        c.shuffleModeEnabled = shuffled
        c.prepare()
        c.play()
    }

    fun toggle() {
        val c = controller ?: return
        if (c.isPlaying) { c.pause(); return }
        if (c.mediaItemCount == 0) { play(songs, 0, true); return }
        if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    fun next() = controller?.seekToNext()
    fun prev() = controller?.seekToPrevious()

    fun playNext(s: Song) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) { play(listOf(s)); return }
        c.addMediaItem(c.currentMediaItemIndex + 1, s.item())
    }

    fun enqueue(s: Song) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) { play(listOf(s)); return }
        c.addMediaItem(s.item())
    }

    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }

    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    fun toggleFav(ctx: Context, id: Long) {
        favs = if (id in favs) favs - id else favs + id
        Prefs.p(ctx).edit().putStringSet("favs", favs.map { it.toString() }.toSet()).apply()
    }
}
