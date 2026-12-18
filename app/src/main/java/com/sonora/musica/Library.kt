package com.sonora.musica

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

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
    val uri: Uri,
    /** Id del video de YouTube (resultados online y descargas). */
    val remoteId: String? = null,
    /** Carátula: enlace web u archivo local. */
    val artUrl: String? = null,
    /** Archivo con imagen. */
    val video: Boolean = false,
    val modified: Long = 0,
    /** Carpeta del teléfono donde está el archivo. */
    val folder: String = "",
    /** Id en MediaStore de una descarga (0 si no aplica). */
    val mediaId: Long = 0
) {
    val online get() = uri.scheme == "sonora"
    val downloaded get() = remoteId != null && !online
    val hasVideo get() = online || video

    fun item(videoMode: Boolean = false): MediaItem {
        val target = if (online) uri.buildUpon().clearQuery().appendQueryParameter("k", if (videoMode) "video" else "audio").build() else uri
        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(target)
            // el control remoto no envía la ruta; va aquí para que el servicio la recupere
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(target).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist.ifBlank { null })
                    .setAlbumTitle(album.ifBlank { null })
                    .setArtworkUri((Covers.customFile(this)?.absolutePath ?: artUrl)?.let { if (it.startsWith("http")) Uri.parse(upgradeGoogleThumbnail(it)) else Uri.fromFile(File(it)) })
                    .build()
            )
            .build()
    }
}

/** Un resultado de YouTube como canción reproducible. El id es negativo y estable. */
fun OnlineTrack.song(): Song {
    val id = -((1L shl 62) + (videoId.fold(1125899906842597L) { h, c -> 31 * h + c.code } and ((1L shl 61) - 1)))
    return Song(id, title, uploader, "", id, durationMs, 0, 0, 0, Uri.parse("sonora://yt/" + Uri.encode(videoId)), videoId, thumbnail)
}

data class Album(val id: Long, val name: String, val artist: String, val year: Int, val songs: List<Song>) {
    val cover get() = songs.first()
}

data class Artist(val name: String, val songs: List<Song>) {
    val cover get() = songs.first()
}

data class Folder(val path: String, val songs: List<Song>) {
    val name get() = path.substringAfterLast('/').ifEmpty { "Almacenamiento" }
}

object Library {
    private fun clean(s: String?) = s?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown>" } ?: ""

    /** Sube cada vez que hay que volver a leer MediaStore. */
    val changes = MutableStateFlow(0)
    fun changed() { changes.value++ }

    /** Lee las canciones del teléfono y los videos guardados en Movies/Sonora. */
    suspend fun load(ctx: Context): List<Song> = withContext(Dispatchers.IO) {
        (audio(ctx) + videos(ctx)).distinctBy { it.id }
    }

    @Suppress("DEPRECATION")
    private fun folderOf(path: String?): String {
        val dir = path?.substringBeforeLast('/', "") ?: return ""
        return dir.removePrefix(Environment.getExternalStorageDirectory().absolutePath).trim('/')
    }

    @Suppress("DEPRECATION")
    private fun audio(ctx: Context): List<Song> {
        val out = ArrayList<Song>()
        val col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.DATA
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
                        uri = ContentUris.withAppendedId(col, id),
                        modified = c.getLong(10),
                        folder = folderOf(c.getString(11))
                    )
                }
            }
        } catch (_: Exception) {}
        return out
    }

    /** Videos descargados con Sonora (también los de una instalación anterior, si hay permiso). */
    @Suppress("DEPRECATION")
    private fun videos(ctx: Context): List<Song> {
        val out = ArrayList<Song>()
        val col = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DATE_MODIFIED, MediaStore.Video.Media.DATA
        )
        try {
            ctx.contentResolver.query(col, proj, "${MediaStore.Video.Media.DATA} LIKE ?", arrayOf("%/Movies/Sonora/%"), null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val file = clean(c.getString(1)).substringBeforeLast('.')
                    val m = Regex("^(.+?)\\s+-\\s+(.+)$").find(file)
                    out += Song(
                        id = id, title = m?.groupValues?.get(2) ?: file, artist = m?.groupValues?.get(1).orEmpty(), album = "",
                        albumId = -(1L shl 40) - id, duration = c.getLong(2), added = c.getLong(3), track = 0, year = 0,
                        uri = ContentUris.withAppendedId(col, id), video = true, modified = c.getLong(4), folder = folderOf(c.getString(5))
                    )
                }
            }
        } catch (_: Exception) {}
        return out
    }

    private val audioExtensions = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")

    /** Busca archivos que Android todavía no ha registrado y le pide que los escanee. */
    @Suppress("DEPRECATION")
    suspend fun scanNewFiles(ctx: Context) = withContext(Dispatchers.IO) {
        val known = HashSet<String>()
        try {
            ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)
                ?.use { c -> while (c.moveToNext()) c.getString(0)?.let { known += it } }
        } catch (_: Exception) {}
        val root = Environment.getExternalStorageDirectory()
        val fresh = root.walkTopDown().maxDepth(5)
            .onEnter { it == root || (it.name != "Android" && !it.name.startsWith(".") && !File(it, ".nomedia").exists()) }
            .filter { it.isFile && it.extension.lowercase() in audioExtensions && it.absolutePath !in known }
            .take(500).map { it.absolutePath }.toList()
        if (fresh.isNotEmpty()) {
            val pending = AtomicInteger(fresh.size)
            withTimeoutOrNull(15_000) {
                suspendCancellableCoroutine { cont ->
                    MediaScannerConnection.scanFile(ctx, fresh.toTypedArray(), null) { _, _ ->
                        if (pending.decrementAndGet() == 0 && cont.isActive) cont.resume(Unit)
                    }
                }
            }
        }
    }

    fun albums(songs: List<Song>): List<Album> =
        songs.filter { !it.downloaded && !it.video }.groupBy { it.albumId }.map { (id, l) ->
            val s = l.sortedBy { it.track }
            Album(id, s[0].album.ifBlank { s[0].title }, s[0].artist, s[0].year, s)
        }.sortedBy { it.name.lowercase() }

    fun artists(songs: List<Song>): List<Artist> =
        songs.filter { it.artist.isNotBlank() }.groupBy { it.artist }
            .map { (n, l) -> Artist(n, l) }.sortedBy { it.name.lowercase() }

    fun folders(songs: List<Song>): List<Folder> =
        songs.groupBy { it.folder }.map { (p, l) -> Folder(p, l) }.sortedBy { it.name.lowercase() }

    fun matches(s: Song, query: String) = "${s.title} ${s.artist} ${s.album}".contains(query.trim(), ignoreCase = true)
}

/** Carga las carátulas fuera del hilo de la pantalla, reducidas al tamaño que se necesita. */
object Art {
    private const val SMALL = 480
    private const val BIG = 1080
    private val cache = object : LruCache<Long, Bitmap>(64 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount / 1024
    }
    private val missing: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val upgraded: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Sube cuando cambia una carátula, para que las pantallas la vuelvan a leer. */
    var version by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    fun forgetMissing() = missing.clear()
    fun isMissing(s: Song) = s.albumId in missing
    fun hasArt(s: Song) = Covers.has(s) || s.artUrl != null || !isMissing(s)

    private fun slot(s: Song, big: Boolean): Long {
        val base = if (Covers.has(s)) Covers.key(s).hashCode().toLong() or (1L shl 50) else s.albumId
        return if (big) base xor (1L shl 55) else base
    }

    /** Lo que ya está en memoria, para pintar sin esperar. */
    fun peek(s: Song, big: Boolean = false): Bitmap? = cache.get(slot(s, big))

    fun forget(s: Song) {
        cache.remove(slot(s, false)); cache.remove(slot(s, true))
        missing.remove(s.albumId)
        version++
    }

    fun decode(bytes: ByteArray, short: Int): Bitmap? = shrink(bytes.size, short, { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) })
    private fun decodeFile(path: String, short: Int): Bitmap? = shrink(0, short, { BitmapFactory.decodeFile(path, it) })

    private fun shrink(@Suppress("UNUSED_PARAMETER") size: Int, short: Int, read: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        read(bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= short) sample *= 2
        val b = read(BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val side = minOf(b.width, b.height)
        if (side <= short) return b
        val f = short.toFloat() / side
        return Bitmap.createScaledBitmap(b, (b.width * f).roundToInt(), (b.height * f).roundToInt(), true)
    }

    suspend fun load(ctx: Context, s: Song, big: Boolean = false): Bitmap? = withContext(Dispatchers.IO) {
        val slot = slot(s, big)
        cache.get(slot)?.let { return@withContext it }
        if (s.albumId in missing && !Covers.has(s)) return@withContext null
        val short = if (big) BIG else SMALL
        val custom = Covers.customFile(s)
        val art = s.artUrl
        val b = try {
            if (custom != null) decodeFile(custom.absolutePath, short)
            else if (art != null && art.startsWith("http")) {
                var got: Bitmap? = null
                for (u in thumbnailChain(art, big)) {
                    got = try {
                        Http.client.newCall(okhttp3.Request.Builder().url(u).build()).execute()
                            .use { r -> if (r.isSuccessful) decode(r.body!!.bytes(), short) else null }
                    } catch (e: java.io.IOException) { null }
                    if (got != null) break
                }
                got
            } else if (art != null) {
                var f = decodeFile(art, short)
                // las descargas antiguas guardaron una miniatura pequeña: se cambia por la de alta resolución
                if ((f == null || minOf(f.width, f.height) < 400) && s.remoteId != null && upgraded.add(s.remoteId)) {
                    Covers.fetchBest(null, s.remoteId)?.let { bytes ->
                        try { File(art).writeBytes(bytes) } catch (_: Exception) {}
                        f = decode(bytes, short)
                    }
                }
                f
            } else if (s.remoteId != null) {
                null
            } else if (Build.VERSION.SDK_INT >= 29) {
                ctx.contentResolver.loadThumbnail(s.uri, Size(short, short), null)
            } else {
                val u = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), s.albumId)
                ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it) }
            }
        } catch (_: Exception) { null }
        if (b != null) cache.put(slot, b) else if (s.remoteId == null) missing.add(s.albumId) // sin internet se reintenta luego
        b
    }
}
