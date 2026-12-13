package com.sonora.musica

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val duration: Long,
    val added: Long,
    val track: Int,
    val year: Int,
    val uri: Uri
) {
    fun item(): MediaItem = MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist.ifBlank { null })
                .setAlbumTitle(album.ifBlank { null })
                .build()
        )
        .build()
}

data class Album(val id: Long, val name: String, val artist: String, val year: Int, val songs: List<Song>) {
    val cover get() = songs.first()
}

data class Artist(val name: String, val songs: List<Song>) {
    val cover get() = songs.first()
}

object Library {
    private fun clean(s: String?) = s?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown>" } ?: ""

    /** Lee todas las canciones guardadas en el teléfono. */
    suspend fun load(ctx: Context): List<Song> = withContext(Dispatchers.IO) {
        val out = ArrayList<Song>()
        val col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        val sel = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        try {
            ctx.contentResolver.query(col, proj, sel, arrayOf("20000"), null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    var title = clean(c.getString(1))
                    var artist = clean(c.getString(2))
                    val file = clean(c.getString(9)).substringBeforeLast('.')
                    // Si el archivo no tiene datos, los saca del nombre: "Artista - Canción.mp3"
                    val m = Regex("^(.+?)\\s+[-–—]\\s+(.+)$").find(file)
                    if (artist.isEmpty() && m != null) {
                        artist = m.groupValues[1].replace(Regex("^\\d{1,3}[\\s.-]+"), "").trim()
                        if (title.isEmpty() || title == file) title = m.groupValues[2].trim()
                    }
                    if (title.isEmpty()) title = file.ifEmpty { "Canción" }
                    out += Song(
                        id = id,
                        title = title,
                        artist = artist,
                        album = clean(c.getString(3)),
                        albumId = c.getLong(4),
                        duration = c.getLong(5),
                        added = c.getLong(6),
                        track = c.getInt(7) % 1000,
                        year = c.getInt(8),
                        uri = ContentUris.withAppendedId(col, id)
                    )
                }
            }
        } catch (_: Throwable) {}
        out.sortedBy { it.title.lowercase() }
    }

    fun albums(songs: List<Song>): List<Album> =
        songs.groupBy { it.albumId }.map { (id, l) ->
            val s = l.sortedBy { it.track }
            Album(id, s[0].album.ifBlank { s[0].title }, s[0].artist, s[0].year, s)
        }.sortedBy { it.name.lowercase() }

    fun artists(songs: List<Song>): List<Artist> =
        songs.filter { it.artist.isNotBlank() }.groupBy { it.artist }
            .map { (n, l) -> Artist(n, l) }.sortedBy { it.name.lowercase() }
}

/** Carga las carátulas que vienen dentro de los archivos de música. */
object Art {
    private val cache = LruCache<Long, Bitmap>(120)
    private val missing = HashSet<Long>()

    suspend fun load(ctx: Context, s: Song): Bitmap? = withContext(Dispatchers.IO) {
        cache.get(s.albumId)?.let { return@withContext it }
        if (s.albumId in missing) return@withContext null
        val b = try {
            if (Build.VERSION.SDK_INT >= 29) {
                ctx.contentResolver.loadThumbnail(s.uri, Size(600, 600), null)
            } else {
                val u = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), s.albumId)
                ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it) }
            }
        } catch (_: Throwable) { null }
        if (b != null) cache.put(s.albumId, b) else missing.add(s.albumId)
        b
    }
}
