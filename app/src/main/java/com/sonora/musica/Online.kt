package com.sonora.musica

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/* Motor online: YouTube sin llaves de API. Sin dependencias de Android para poder probarlo en la PC. */

object Http {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}

private object OkDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val b = okhttp3.Request.Builder()
            .url(request.url())
            .method(request.httpMethod(), request.dataToSend()?.toRequestBody())
            .header("User-Agent", Http.UA)
        request.headers().forEach { (name, values) ->
            b.removeHeader(name)
            values.forEach { b.addHeader(name, it) }
        }
        Http.client.newCall(b.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("YouTube pide verificar que no eres un robot. Prueba más tarde.", request.url())
            return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
        }
    }
}

data class OnlineTrack(val videoId: String, val title: String, val uploader: String, val durationMs: Long, val thumbnail: String?)

class SearchPage(val tracks: List<OnlineTrack>, val next: Page?)

/** Un archivo de audio o video en los servidores de YouTube. */
data class Media(val url: String, val userAgent: String)

class AudioOption(val media: Media, val kbps: Int, val m4a: Boolean, val language: String?, val original: Boolean)
class VideoOption(val media: Media, val height: Int)
class SubtitleOption(val language: String, val url: String, val auto: Boolean)

/**
 * audios: solo sonido. videos: solo imagen (.mp4 H.264). muxed: .mp4 con ambos (baja calidad).
 */
class Streams(val audios: List<AudioOption>, val videos: List<VideoOption>, val muxed: Media?, val subtitles: List<SubtitleOption>) {
    val fetchedAt = System.currentTimeMillis()

    /**
     * La pista con la tasa más parecida a la pedida. m4aOnly para descargas (.m4a).
     * Si hay doblajes se usa el idioma preferido y, si no existe, la pista original.
     */
    fun audio(kbps: Int, language: String, m4aOnly: Boolean): Media? {
        val usable = audios.filter { !m4aOnly || it.m4a }
        val inLanguage = usable.filter { it.language != null && it.language == language }
        val pool = inLanguage.ifEmpty { usable.filter { it.original }.ifEmpty { usable } }
        return pool.minByOrNull { kotlin.math.abs(it.kbps - kbps) * 10 + if (it.m4a) 0 else 1 }?.media
    }

    /** El mejor video que no pase del alto pedido (o el más pequeño que haya). */
    fun video(maxHeight: Int): Media? =
        (videos.filter { it.height <= maxHeight }.maxByOrNull { it.height } ?: videos.minByOrNull { it.height })?.media

    fun subtitle(language: String): SubtitleOption? =
        subtitles.filter { it.language.substringBefore('-') == language }.minByOrNull { if (it.auto) 1 else 0 }
}

fun kbpsFor(quality: AudioQuality) = when (quality) { AudioQuality.LOW -> 60; AudioQuality.NORMAL -> 128; AudioQuality.HIGH -> 320 }

object YouTube {
    private val cache = ConcurrentHashMap<String, Streams>()

    /** Los enlaces de YouTube caducan; no se reutilizan más de una hora. */
    private const val TTL = 60 * 60 * 1000L

    init {
        NewPipe.init(OkDownloader, Localization("es", "ES"), ContentCountry("US"))
    }

    /** El motor se configura al usar este objeto; llamar antes de tocar NewPipe desde fuera. */
    fun ready() = Unit

    private fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"

    /**
     * Id para una canción importada de la que solo se conoce el nombre:
     * se busca en YouTube la primera vez que suena o se descarga.
     */
    fun lookupId(title: String, artist: String, durationMs: Long) = "q:$durationMs:${"$artist $title".trim()}"

    private val found = ConcurrentHashMap<String, String>()

    private fun videoIdFor(id: String): String {
        if (!id.startsWith("q:")) return id
        found[id]?.let { return it }
        val (_, ms, query) = id.split(":", limit = 3)
        val wanted = ms.toLong()
        val results = search(query, music = true).tracks.ifEmpty { search(query).tracks }.take(6)
        // la duración distingue la versión original de directos y remezclas
        val best = results.firstOrNull { wanted <= 0 || kotlin.math.abs(it.durationMs - wanted) < 8000 }
            ?: results.firstOrNull() ?: throw IOException("No encontré “$query” en YouTube")
        return best.videoId.also { found[id] = it }
    }

    /** music = true busca solo canciones (catálogo de YouTube Music). */
    fun search(query: String, page: Page? = null, music: Boolean = false): SearchPage {
        val ex = ServiceList.YouTube.getSearchExtractor(query, listOf(if (music) "music_songs" else "videos"), "")
        val items = if (page == null) { ex.fetchPage(); ex.initialPage } else ex.getPage(page)
        val tracks = items.items.filterIsInstance<StreamInfoItem>()
            .filter { it.streamType == StreamType.VIDEO_STREAM && it.duration > 0 }
            .map {
                OnlineTrack(
                    videoId = ServiceList.YouTube.streamLHFactory.fromUrl(it.url).id,
                    title = it.name,
                    uploader = it.uploaderName.orEmpty().removeSuffix(" - Topic"),
                    durationMs = it.duration * 1000,
                    thumbnail = it.thumbnails.maxByOrNull { t -> t.height }?.url
                )
            }
        return SearchPage(tracks, items.nextPage)
    }

    private fun usable(s: Stream) = s.isUrl && s.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP

    /** YouTube exige el mismo "navegador" que se usó para pedir el enlace. */
    private fun media(url: String) = Media(
        url, when {
            YoutubeParsingHelper.isVisionOsStreamingUrl(url) -> YoutubeParsingHelper.getVisionOsUserAgent(Localization("es", "ES"))
            else -> Http.UA
        }
    )

    @Synchronized
    fun streams(videoId: String, fresh: Boolean = false): Streams {
        if (!fresh) cache[videoId]?.let { if (System.currentTimeMillis() - it.fetchedAt < TTL) return it }
        val info = try {
            StreamInfo.getInfo(ServiceList.YouTube, watchUrl(videoIdFor(videoId)))
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("No se pudo abrir el video: ${e.message}", e)
        }
        val audios = info.audioStreams
            .filter { usable(it) && (it.format == MediaFormat.M4A || it.format == MediaFormat.WEBMA_OPUS) }
            .map {
                AudioOption(media(it.content), it.averageBitrate, it.format == MediaFormat.M4A, it.audioLocale?.language,
                    it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL)
            }
        val videos = info.videoOnlyStreams
            .filter { usable(it) && it.format == MediaFormat.MPEG_4 && it.codec.orEmpty().startsWith("avc") && it.height <= 1080 }
            .map { VideoOption(media(it.content), it.height) }
        val muxed = info.videoStreams
            .filter { usable(it) && it.format == MediaFormat.MPEG_4 }
            .maxByOrNull { it.height }
        val subtitles = info.subtitles.filter { it.isUrl && it.format == MediaFormat.TTML }
            .map { SubtitleOption(it.languageTag, it.content, it.isAutoGenerated) }
        val out = Streams(audios, videos, muxed?.let { media(it.content) }, subtitles)
        if (audios.none { it.m4a } && out.muxed == null) throw IOException("YouTube no entregó ningún formato reproducible para este video")
        cache[videoId] = out
        return out
    }

    fun forget(videoId: String) { cache.remove(videoId) }

    /** Descarga por partes: YouTube frena mucho las descargas que piden el archivo completo de una vez. */
    fun fetch(media: Media, target: File, onProgress: (done: Long, total: Long) -> Unit, isCancelled: () -> Boolean = { false }) {
        val chunk = 4L * 1024 * 1024
        var done = 0L
        var total = -1L
        RandomAccessFile(target, "rw").use { out ->
            out.setLength(0)
            val buf = ByteArray(64 * 1024)
            while (total < 0 || done < total) {
                val req = okhttp3.Request.Builder().url(media.url)
                    .header("User-Agent", media.userAgent)
                    .header("Range", "bytes=$done-${done + chunk - 1}")
                    .build()
                val before = done
                Http.client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("El servidor respondió ${r.code}")
                    if (total < 0) total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                        ?: r.body!!.contentLength()
                    r.body!!.byteStream().use { input ->
                        while (true) {
                            if (isCancelled()) throw IOException("Descarga cancelada")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                }
                if (done == before) throw IOException("La descarga se cortó")
                if (total <= 0) break
            }
        }
    }
}

/**
 * Radio: al tocar una canción desde Buscar, lo que sigue viene de "Siguientes" de YouTube Music
 * (otros temas del mismo estilo), no de los demás resultados que repiten el texto buscado.
 */
object Radio {
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    private val heard = HashSet<String>()      // ids ya sonados o encolados
    private val titles = ArrayList<String>()   // títulos normalizados
    private var job: kotlinx.coroutines.Job? = null
    var active = false
        private set

    private fun norm(t: String) = t.lowercase()
        .replace(Regex("[(\\[].*?[)\\]]"), " ")
        .replace(Regex("(?i)\\b(official|video|audio|lyrics?|letra|en vivo|live|remaster(ed)?|hd|hq)\\b"), " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun repeated(title: String): Boolean {
        val n = norm(title)
        if (n.isEmpty()) return false
        return titles.any { it == n || (it.length >= 6 && n.length >= 6 && (it.contains(n) || n.contains(it))) }
    }

    private fun note(s: Song) { s.remoteId?.let { heard += it }; titles += norm(s.title) }

    /** Empieza a sonar solo esta canción y llena la cola con su radio. */
    fun start(s: Song) {
        Ui.play(listOf(s))
        active = true
        heard.clear(); titles.clear()
        note(s)
        fill(s)
    }

    fun stop() { active = false; job?.cancel() }

    /** Al acercarse al final de la cola, pide más a partir de la canción que suena. */
    fun extendIfNeeded() {
        if (!active) return
        val c = Ui.controller ?: return
        val cur = Ui.current() ?: return
        cur.remoteId?.let { if (it !in heard) { heard += it; titles += norm(cur.title) } }
        if (c.mediaItemCount - 1 - c.currentMediaItemIndex <= 2) fill(cur)
    }

    private fun fill(seed: Song) {
        val id = seed.remoteId?.takeIf { !it.startsWith("q:") } ?: return
        if (job?.isActive == true) return
        job = scope.launch {
            val tracks = try {
                withContext(Dispatchers.IO) { YouTubeMusic(null).radio(id) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return@launch }
            val fresh = ArrayList<Song>()
            for (t in tracks) {
                if (t.videoId in heard || repeated(t.title) || t.durationMs <= 0) continue
                heard += t.videoId; titles += norm(t.title)
                fresh += t.song()
                if (fresh.size >= 25) break
            }
            if (active && fresh.isNotEmpty()) Ui.enqueueMany(fresh)
        }
    }
}
