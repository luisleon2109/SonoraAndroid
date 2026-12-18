package com.sonora.musica

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/* Importar playlists: YouTube / YouTube Music, Deezer, Spotify y archivos de Exportify. */

data class ImportedTrack(val title: String, val artist: String, val durationMs: Long, val videoId: String? = null, val art: String? = null) {
    /** La canción reproducible; sin videoId se buscará en YouTube al sonar. */
    fun ref(): SongRef {
        val id = videoId ?: YouTube.lookupId(title, artist, durationMs)
        return OnlineTrack(id, title, artist, durationMs, art ?: videoId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }).song().ref()
    }
}

data class ImportedList(val name: String, val tracks: List<ImportedTrack>)

private fun download(url: String): Pair<String, String> {
    val req = okhttp3.Request.Builder().url(url).header("User-Agent", Http.UA).build()
    Http.client.newCall(req).execute().use { r ->
        if (!r.isSuccessful) throw IOException("El servidor respondió ${r.code}")
        return r.request.url.toString() to r.body!!.string()
    }
}

/** Recorre todo el JSON y entrega cada objeto guardado bajo esa clave. */
internal fun findAll(node: Any?, key: String, out: MutableList<JSONObject> = ArrayList()): List<JSONObject> {
    when (node) {
        is JSONObject -> node.keys().forEach { k ->
            val v = node.get(k)
            if (k == key && v is JSONObject) out += v else findAll(v, key, out)
        }
        is JSONArray -> for (i in 0 until node.length()) findAll(node.get(i), key, out)
    }
    return out
}

object LinkImport {
    fun load(link: String, cookie: String?): ImportedList {
        var url = Regex("https?://\\S+").find(link)?.value ?: throw IOException("Pega un enlace que empiece por https://")
        if (url.contains("deezer.page.link") || url.contains("link.deezer.com")) url = download(url).first // enlace corto
        Regex("deezer\\.com/(?:[a-z]{2}/)?playlist/(\\d+)").find(url)?.let { return deezer(it.groupValues[1]) }
        Regex("open\\.spotify\\.com/(?:intl-[a-z]+/)?(?:embed/)?(playlist|album)/([A-Za-z0-9]+)").find(url)?.let {
            return spotify(it.groupValues[1], it.groupValues[2])
        }
        if (url.contains("youtu")) Regex("[?&]list=([A-Za-z0-9_-]+)").find(url)?.let {
            return YouTubeMusic(cookie).playlist(it.groupValues[1])
        }
        throw IOException("No reconozco ese enlace. Sirven playlists de YouTube, Deezer o Spotify.")
    }

    private fun deezer(id: String): ImportedList {
        val head = JSONObject(download("https://api.deezer.com/playlist/$id").second)
        if (head.has("error")) throw IOException("Deezer no muestra esa playlist (¿es privada?)")
        val tracks = ArrayList<ImportedTrack>()
        var next: String? = "https://api.deezer.com/playlist/$id/tracks?limit=100"
        while (next != null && tracks.size < 5000) {
            val page = JSONObject(download(next).second)
            val data = page.getJSONArray("data")
            for (i in 0 until data.length()) {
                val t = data.getJSONObject(i)
                tracks += ImportedTrack(t.getString("title"), t.getJSONObject("artist").getString("name"), t.optLong("duration") * 1000,
                    art = t.optJSONObject("album")?.optString("cover_big")?.ifEmpty { null })
            }
            next = page.optString("next").ifEmpty { null }
        }
        return ImportedList(head.getString("title"), tracks)
    }

    /** Sin cuenta, Spotify solo muestra las primeras canciones (hasta 100). Para listas largas: CSV. */
    private fun spotify(kind: String, id: String): ImportedList {
        val html = download("https://open.spotify.com/embed/$kind/$id").second
        val data = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)
            ?: throw IOException("Spotify cambió su página. Usa el archivo CSV de Exportify.")
        return parseSpotify(data)
    }

    internal fun parseSpotify(data: String): ImportedList {
        val entity = findAll(JSONObject(data), "entity").firstOrNull { it.has("trackList") }
            ?: throw IOException("Spotify no muestra esa lista (¿es privada?). Usa el archivo CSV de Exportify.")
        val list = entity.getJSONArray("trackList")
        return ImportedList(entity.optString("name", "Spotify"), (0 until list.length()).map {
            val t = list.getJSONObject(it)
            // Spotify separa los artistas con espacios irrompibles
            ImportedTrack(t.getString("title"), t.optString("subtitle").replace(' ', ' '), t.optLong("duration"))
        })
    }
}

/** Archivos CSV de Exportify, sueltos o dentro de un ZIP. */
object CsvImport {
    fun rows(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        val s = text.removePrefix("\uFEFF")
        while (i < s.length) {
            val c = s[i]
            if (quoted) {
                if (c != '"') cell.append(c)
                else if (s.getOrNull(i + 1) == '"') { cell.append('"'); i++ }
                else quoted = false
            } else when (c) {
                '"' -> quoted = true
                ',' -> { row.add(cell.toString()); cell.setLength(0) }
                '\n' -> { row.add(cell.toString()); cell.setLength(0); rows.add(row); row = ArrayList() }
                '\r' -> {}
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); rows.add(row) }
        return rows
    }

    fun parse(fileName: String, text: String): ImportedList {
        val rows = rows(text)
        val header = rows.firstOrNull()?.map { it.trim().lowercase() } ?: throw IOException("El archivo está vacío")
        fun column(vararg names: String) = names.firstNotNullOfOrNull { n -> header.indexOf(n).takeIf { it >= 0 } }
        val title = column("track name", "title", "name") ?: throw IOException("No parece un CSV de Exportify (falta “Track Name”)")
        val artist = column("artist name(s)", "artist name", "artist")
        val duration = column("duration (ms)", "track duration (ms)")
        val tracks = rows.drop(1).mapNotNull { r ->
            val t = r.getOrNull(title)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ImportedTrack(t, artist?.let { r.getOrNull(it) }.orEmpty().replace(";", ", "), duration?.let { r.getOrNull(it)?.toLongOrNull() } ?: 0)
        }
        val name = fileName.substringAfterLast('/').substringBeforeLast('.').replace('_', ' ')
        return ImportedList(if (name.equals("Liked Songs", true)) "Canciones favoritas" else name, tracks)
    }

    fun read(fileName: String, input: InputStream): List<ImportedList> {
        val buffered = input.buffered()
        buffered.mark(4)
        val zip = buffered.read() == 'P'.code && buffered.read() == 'K'.code
        buffered.reset()
        if (!zip) return listOf(parse(fileName, buffered.readBytes().decodeToString()))
        val out = ArrayList<ImportedList>()
        ZipInputStream(buffered).use { z ->
            while (out.size < 500) {
                val entry = z.nextEntry ?: break
                if (!entry.isDirectory && entry.name.endsWith(".csv", true)) out += parse(entry.name, z.readBytes().decodeToString())
            }
        }
        if (out.isEmpty()) throw IOException("El ZIP no contiene archivos CSV")
        return out
    }
}

class SessionExpired : IOException("Tu sesión de YouTube Music caducó. Vuelve a iniciar sesión.")

/** Mensaje en español para mostrar, sin detalles técnicos de Java. */
fun friendly(e: Throwable): String = when (e) {
    is java.net.UnknownHostException, is java.net.SocketException, is java.io.InterruptedIOException, is javax.net.ssl.SSLException ->
        "Sin conexión. Revisa tu internet e inténtalo de nuevo."
    is IOException -> e.message ?: "No se pudo completar. Inténtalo de nuevo."
    else -> "YouTube Music respondió algo inesperado. Inténtalo de nuevo."
}

data class MusicPlaylist(val id: String, val name: String, val detail: String, val art: String?)

/**
 * La misma API que usa la web de YouTube Music. Con la cookie de sesión muestra tu biblioteca;
 * sin ella, solo playlists públicas.
 */
class YouTubeMusic(private val cookie: String?) {
    private val origin = "https://music.youtube.com"

    private fun post(endpoint: String, body: JSONObject, query: String = ""): JSONObject {
        YouTube.ready() // sin esto NewPipe no tiene con qué conectarse (NullPointerException)
        val version = YoutubeParsingHelper.getYoutubeMusicClientVersion()
        body.put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", version).put("hl", "es")))
        val request = okhttp3.Request.Builder()
            .url("$origin/youtubei/v1/$endpoint?prettyPrint=false$query")
            .header("User-Agent", Http.UA)
            .header("Origin", origin)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        if (cookie != null) {
            request.header("Cookie", cookie)
            authorization(cookie, System.currentTimeMillis() / 1000)?.let { request.header("Authorization", it).header("X-Goog-AuthUser", "0") }
        }
        Http.client.newCall(request.build()).execute().use { r ->
            if (r.code == 401 || r.code == 403) throw SessionExpired()
            if (!r.isSuccessful) throw IOException("YouTube Music respondió ${r.code}")
            return JSONObject(r.body?.string().orEmpty().ifEmpty { "{}" })
        }
    }

    /** "Siguientes" de YouTube Music: la radio del tema (RDAMVM), con canciones del mismo estilo. */
    fun radio(videoId: String): List<OnlineTrack> {
        val body = JSONObject().put("videoId", videoId).put("playlistId", "RDAMVM$videoId").put("isAudioOnly", true)
            .put("watchEndpointMusicSupportedConfigs", JSONObject().put("watchEndpointMusicConfig",
                JSONObject().put("hasPersistentPlaylistPanel", true).put("musicVideoType", "MUSIC_VIDEO_TYPE_ATV")))
        return findAll(post("next", body), "playlistPanelVideoRenderer").mapNotNull { r ->
            val id = r.optString("videoId").ifEmpty { return@mapNotNull null }
            val title = r.optJSONObject("title")?.let { text(it) }.orEmpty().ifEmpty { return@mapNotNull null }
            val artist = runs(r.optJSONObject("longBylineText")).firstOrNull().orEmpty().removeSuffix(" - Topic")
            val ms = seconds(runs(r.optJSONObject("lengthText")).joinToString("")) * 1000
            OnlineTrack(id, title, artist, ms, thumbnail(r.optJSONObject("thumbnail")))
        }
    }

    /** Primera página de browseId y todas las que sigan. */
    private fun pages(browseId: String, each: (JSONObject) -> Unit) {
        var response = post("browse", JSONObject().put("browseId", browseId))
        var count = 0
        val seen = HashSet<String>()
        while (true) {
            each(response)
            val token = continuation(response) ?: break
            if (++count >= 100 || !seen.add(token)) break
            response = post("browse", JSONObject().put("continuation", token), "&ctoken=$token&continuation=$token")
        }
    }

    private fun continuation(response: JSONObject): String? {
        findAll(response, "continuationItemRenderer").firstNotNullOfOrNull { item ->
            findAll(item, "continuationCommand").firstOrNull()?.optString("token")?.ifEmpty { null }
        }?.let { return it }
        // formato antiguo: solo el de la propia lista, no el de las sugerencias
        for (key in listOf("musicPlaylistShelfRenderer", "musicPlaylistShelfContinuation", "gridRenderer", "gridContinuation")) {
            val shelf = findAll(response, key).firstOrNull() ?: continue
            val next = shelf.optJSONArray("continuations")?.optJSONObject(0)?.optJSONObject("nextContinuationData")
            return next?.optString("continuation")?.ifEmpty { null }
        }
        return null
    }

    fun playlist(listId: String): ImportedList {
        var name = "YouTube"
        val tracks = ArrayList<ImportedTrack>()
        pages("VL$listId") { page ->
            val header = findAll(page, "musicResponsiveHeaderRenderer").firstOrNull() ?: findAll(page, "musicDetailHeaderRenderer").firstOrNull()
            header?.optJSONObject("title")?.let { name = text(it) }
            tracks += parseTracks(page)
        }
        if (listId == "LM") name = "Canciones favoritas"
        if (tracks.isEmpty()) throw IOException("No encontré canciones. Si la lista es privada, conecta tu cuenta.")
        return ImportedList(name, tracks)
    }

    /** Las playlists creadas y guardadas en tu cuenta. */
    fun library(): List<MusicPlaylist> {
        val out = ArrayList<MusicPlaylist>()
        out += MusicPlaylist("LM", "Canciones favoritas", "Las que te gustan", null)
        pages("FEmusic_liked_playlists") { page -> out += parsePlaylists(page) }
        return out.distinctBy { it.id }
    }

    /** Nombre y foto de la cuenta conectada; cualquiera puede venir vacío. */
    fun account(): Pair<String, String> = parseAccount(post("account/account_menu", JSONObject()))

    companion object {
        /** Firma que la web de Google añade a cada petición con sesión. */
        fun authorization(cookie: String, seconds: Long): String? {
            val values = cookie.split(";").associate { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
            val secret = values["SAPISID"] ?: values["__Secure-3PAPISID"] ?: return null
            val hash = MessageDigest.getInstance("SHA-1").digest("$seconds $secret https://music.youtube.com".toByteArray())
            return "SAPISIDHASH ${seconds}_" + hash.joinToString("") { "%02x".format(it) }
        }

        internal fun parseAccount(response: JSONObject): Pair<String, String> {
            val header = findAll(response, "activeAccountHeaderRenderer").firstOrNull()
            if (header == null && Regex("\"logged_in\",\"value\":\"0\"|\"value\":\"0\",\"key\":\"logged_in\"").containsMatchIn(response.toString()))
                throw SessionExpired()
            val name = header?.optJSONObject("accountName")?.let { text(it) }.orEmpty()
            return name to thumbnail(header?.optJSONObject("accountPhoto")).orEmpty()
        }

        private fun runs(o: JSONObject?): List<String> {
            val runs = o?.optJSONArray("runs") ?: return emptyList()
            return (0 until runs.length()).map { runs.optJSONObject(it)?.optString("text").orEmpty() }
        }

        private fun text(o: JSONObject) = runs(o).joinToString("").ifEmpty { o.optString("simpleText") }

        private fun thumbnail(o: JSONObject?): String? {
            if (o == null) return null
            val direct = o.optJSONArray("thumbnails") ?: findAll(o, "thumbnail").firstNotNullOfOrNull { it.optJSONArray("thumbnails") }
            return direct?.let { it.optJSONObject(it.length() - 1)?.optString("url") }
        }

        private fun seconds(clock: String): Long =
            if (!clock.matches(Regex("[\\d:]+"))) 0 else clock.split(":").fold(0L) { total, part -> total * 60 + part.toLong() }

        internal fun parseTracks(page: JSONObject): List<ImportedTrack> {
            // solo la lista, sin las sugerencias que vienen debajo
            val scope: Any = findAll(page, "musicPlaylistShelfRenderer").firstOrNull()
                ?: findAll(page, "musicPlaylistShelfContinuation").firstOrNull() ?: page
            return findAll(scope, "musicResponsiveListItemRenderer").mapNotNull { item ->
                val videoId = item.optJSONObject("playlistItemData")?.optString("videoId")?.ifEmpty { null } ?: return@mapNotNull null
                fun column(list: String, renderer: String, i: Int) =
                    runs(item.optJSONArray(list)?.optJSONObject(i)?.optJSONObject(renderer)?.optJSONObject("text"))
                val title = column("flexColumns", "musicResponsiveListItemFlexColumnRenderer", 0).joinToString("")
                if (title.isEmpty()) return@mapNotNull null
                val artist = column("flexColumns", "musicResponsiveListItemFlexColumnRenderer", 1).joinToString("").substringBefore(" • ")
                val duration = seconds(column("fixedColumns", "musicResponsiveListItemFixedColumnRenderer", 0).joinToString(""))
                ImportedTrack(title, artist.removeSuffix(" - Topic"), duration * 1000, videoId, thumbnail(item.optJSONObject("thumbnail")))
            }
        }

        internal fun parsePlaylists(page: JSONObject): List<MusicPlaylist> =
            findAll(page, "musicTwoRowItemRenderer").mapNotNull { item ->
                val id = findAll(item.optJSONObject("navigationEndpoint"), "browseEndpoint").firstOrNull()?.optString("browseId").orEmpty()
                if (!id.startsWith("VL")) return@mapNotNull null // "Nueva playlist" y otros accesos
                MusicPlaylist(id.removePrefix("VL"), text(item.getJSONObject("title")),
                    item.optJSONObject("subtitle")?.let { text(it) }.orEmpty(), thumbnail(item.optJSONObject("thumbnailRenderer")))
            }
    }
}
