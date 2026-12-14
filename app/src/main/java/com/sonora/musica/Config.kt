package com.sonora.musica

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate

/* Ajustes, estadísticas, perfil y copia de seguridad. */

/** Un ajuste guardado que además refresca la pantalla al cambiar. */
class Setting<T : Any>(private val key: String, private val default: T) {
    private var state by mutableStateOf(default)

    var value: T
        get() = state
        set(v) {
            state = v
            val ed = Core.context?.let { Prefs.p(it).edit() } ?: return
            when (v) {
                is Boolean -> ed.putBoolean(key, v)
                is Int -> ed.putInt(key, v)
                else -> ed.putString(key, v.toString())
            }
            ed.apply()
        }

    @Suppress("UNCHECKED_CAST")
    fun load(p: SharedPreferences) { state = (p.all[key] as? T)?.takeIf { it.javaClass == default.javaClass } ?: default }
}

val AccentColors = listOf(
    "Rosa" to Color(0xFFFF2D55), "Magenta" to Color(0xFFC62376), "Púrpura" to Color(0xFFA239CA),
    "Coral" to Color(0xFFFA653A), "Azul" to Color(0xFF0A84FF), "Verde" to Color(0xFF30B158)
)

enum class AudioQuality(val label: String) { LOW("Baja"), NORMAL("Normal ~128"), HIGH("Alta") }

object Config {
    // reproducción
    val carDevice = Setting("car_device", "")
    val fade = Setting("fade", 0)
    val normalize = Setting("normalize", false)
    val eqByGenre = Setting("eq_genre", false)
    val skipSilence = Setting("skip_silence", false)
    // apariencia
    val queueHistory = Setting("queue_history", false)
    val hideStatusBar = Setting("hide_status", false)
    val lyricsUnderCover = Setting("lyrics_cover", false)
    val icon = Setting("icon", "gradient")
    val accent = Setting("accent", 0)
    val glass = Setting("glass", true)
    // sonido
    val hifi = Setting("hifi", false)
    val audioLanguage = Setting("audio_lang", "")
    // descargas
    val downloadOnFavorite = Setting("download_fav", false)
    val quality = Setting("quality", AudioQuality.NORMAL.name)
    // video
    val autoplayVideo = Setting("video_autoplay", true)
    val resumeVideo = Setting("video_resume", false)
    val subtitles = Setting("subtitles", "off")
    val wifiOnly = Setting("wifi_only", false)
    val mobileHeight = Setting("mobile_height", 0)
    val lockedPlayback = Setting("locked_playback", true)
    // perfil
    val name = Setting("profile_name", "")
    val photo = Setting("profile_photo", "")
    val accountName = Setting("yt_name", "")
    val accountPhoto = Setting("yt_photo", "")

    private val all = listOf(
        carDevice, fade, normalize, eqByGenre, skipSilence, queueHistory, hideStatusBar, lyricsUnderCover, icon, accent, glass,
        hifi, audioLanguage, downloadOnFavorite, quality, autoplayVideo, resumeVideo, subtitles, wifiOnly, mobileHeight,
        lockedPlayback, name, photo, accountName, accountPhoto
    )

    fun load(ctx: Context) { val p = Prefs.p(ctx); all.forEach { it.load(p) } }

    val audioQuality get() = AudioQuality.entries.firstOrNull { it.name == quality.value } ?: AudioQuality.NORMAL

    /** "" = la pista original del video. */
    fun language(): String = audioLanguage.value

    /** Alto máximo de video según la red. Con datos, "automática" es 480p. */
    fun maxVideoHeight(ctx: Context): Int {
        val metered = ctx.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
        return if (!metered) 1080 else mobileHeight.value.takeIf { it > 0 } ?: 480
    }
}

/** Reproducciones y días de uso. */
object Stats {
    private const val KEY = "days"

    fun markToday(ctx: Context) {
        val p = Prefs.p(ctx)
        val days = p.getStringSet(KEY, emptySet())!!
        val today = LocalDate.now().toString()
        if (today !in days) p.edit().putStringSet(KEY, days + today).apply()
    }

    fun days(ctx: Context): Set<String> = Prefs.p(ctx).getStringSet(KEY, emptySet())!!

    /** Días seguidos escuchando. Sigue viva si ayer hubo música y hoy todavía no. */
    fun streak(days: Set<String>, today: LocalDate): Int {
        var day = if (today.toString() in days) today else today.minusDays(1)
        var n = 0
        while (day.toString() in days) { n++; day = day.minusDays(1) }
        return n
    }
}

/** Copia la imagen elegida en la galería a una carpeta privada y devuelve su ruta. */
suspend fun savePicture(ctx: Context, uri: Uri, prefix: String): String? = withContext(Dispatchers.IO) {
    try {
        val dir = File(ctx.filesDir, "imagenes").apply { mkdirs() }
        val bitmap = if (android.os.Build.VERSION.SDK_INT >= 28) android.graphics.ImageDecoder.decodeBitmap(
            android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val largest = maxOf(info.size.width, info.size.height)
            if (largest > 800) d.setTargetSampleSize(largest / 800 + 1)
        } else ctx.contentResolver.openInputStream(uri)!!.use {
            android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 })!!
        }
        val file = File(dir, "$prefix-${System.currentTimeMillis()}.jpg")
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        file.absolutePath
    } catch (_: Exception) { null }
}

/** Exporta e importa todo lo que no es música. No incluye la sesión de YouTube. */
object Backup {
    /** Ajustes que viajan en la copia. */
    private val keys = listOf(
        "fade", "normalize", "eq_genre", "skip_silence", "queue_history", "hide_status", "lyrics_cover", "accent", "glass", "hifi",
        "audio_lang", "download_fav", "quality", "video_autoplay", "video_resume", "subtitles", "wifi_only", "mobile_height",
        "locked_playback", "profile_name", "theme", "sort", "sort_asc", "bass", "eq_on", "eq_preset"
    )

    private fun SongRef.json() = JSONObject().put("id", songId).put("title", title).put("artist", artist)
        .put("ms", durationMs).put("remote", remoteId).put("art", artUrl?.takeIf { it.startsWith("http") })

    private fun JSONObject.ref() = SongRef(
        getLong("id"), getString("title"), optString("artist"), optLong("ms"),
        if (isNull("remote")) null else getString("remote"), if (isNull("art")) null else getString("art")
    )

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    suspend fun export(ctx: Context, library: List<Song>): String = withContext(Dispatchers.IO) {
        val dao = SonoraDb.get(ctx).library()
        val p = Prefs.p(ctx)
        val prefs = JSONObject()
        p.all.filterKeys { it in keys || it.startsWith("eq_b") }.forEach { (k, v) -> prefs.put(k, v) }
        val items = dao.itemsNow().groupBy { it.playlistId }
        val favIds = p.getStringSet("favs", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()
        val favorites = (dao.favoritesNow().map { it.song } + library.filter { it.id in favIds }.map { it.ref() }).distinctBy { it.songId }
        val photo = File(p.getString("profile_photo", "")!!)
        JSONObject()
            .put("sonora", 1)
            .put("prefs", prefs)
            .put("photo", if (photo.isFile) Base64.encodeToString(photo.readBytes(), Base64.NO_WRAP) else null)
            .put("favorites", JSONArray(favorites.map { it.json() }))
            .put("playlists", JSONArray(dao.playlistsNow().map { pl ->
                JSONObject().put("name", pl.name).put("description", pl.description)
                    .put("songs", JSONArray(items[pl.id].orEmpty().map { it.song.json() }))
            }))
            .put("plays", JSONArray(dao.playsNow().map { it.song.json().put("key", it.key).put("count", it.count).put("last", it.last) }))
            .put("days", JSONArray(Stats.days(ctx).toList()))
            .toString()
    }

    /** Suma la copia a lo que ya hay. Después hay que llamar a Ui.load para aplicar los ajustes. */
    suspend fun import(ctx: Context, text: String) = withContext(Dispatchers.IO) {
        val json = JSONObject(text)
        if (json.optInt("sonora") != 1) throw IOException("No es una copia de Sonora")
        val dao = SonoraDb.get(ctx).library()
        val p = Prefs.p(ctx)
        val ed = p.edit()
        val prefs = json.getJSONObject("prefs")
        prefs.keys().forEach { k ->
            if (k !in keys && !k.startsWith("eq_b")) return@forEach
            when (val v = prefs.get(k)) {
                is Boolean -> ed.putBoolean(k, v)
                is Int -> ed.putInt(k, v)
                else -> ed.putString(k, v.toString())
            }
        }
        if (!json.isNull("photo")) {
            val file = File(ctx.filesDir, "imagenes").apply { mkdirs() }.resolve("perfil-copia.jpg")
            file.writeBytes(Base64.decode(json.getString("photo"), Base64.NO_WRAP))
            ed.putString("profile_photo", file.absolutePath)
        }
        ed.putStringSet("days", Stats.days(ctx) + json.getJSONArray("days").let { a -> (0 until a.length()).map { a.getString(it) } })
        ed.apply()
        json.getJSONArray("favorites").objects().forEach { dao.insert(Favorite(it.ref())) }
        val existing = dao.playlistsNow()
        val items = dao.itemsNow()
        json.getJSONArray("playlists").objects().forEach { o ->
            val name = o.getString("name")
            val id = existing.firstOrNull { it.name == name }?.id
                ?: dao.insert(Playlist(name = name, description = o.optString("description"), created = System.currentTimeMillis()))
            val have = items.filter { it.playlistId == id }.map { it.song.title to it.song.artist }.toSet()
            dao.insertAll(o.getJSONArray("songs").objects().map { it.ref() }.filter { it.title to it.artist !in have }
                .mapIndexed { i, ref -> PlaylistItem(playlistId = id, song = ref, position = have.size + i) })
        }
        json.getJSONArray("plays").objects().forEach { o ->
            val key = o.getString("key")
            val before = dao.play(key)
            if (before == null || before.count < o.getInt("count")) dao.insert(Play(key, o.ref(), o.getInt("count"), o.getLong("last")))
        }
    }
}
