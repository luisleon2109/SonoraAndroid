package com.sonora.musica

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

/**
 * audio: solo sonido (.m4a). video: solo imagen (.mp4 H.264, hasta 720p). muxed: .mp4 con ambos (baja calidad).
 */
class Streams(val audio: Media?, val video: Media?, val muxed: Media?) {
    val fetchedAt = System.currentTimeMillis()
}

object YouTube {
    private val cache = ConcurrentHashMap<String, Streams>()

    /** Los enlaces de YouTube caducan; no se reutilizan más de una hora. */
    private const val TTL = 60 * 60 * 1000L

    init {
        NewPipe.init(OkDownloader, Localization("es", "ES"), ContentCountry("US"))
    }

    private fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"

    fun search(query: String, page: Page? = null): SearchPage {
        val ex = ServiceList.YouTube.getSearchExtractor(query, listOf("videos"), "")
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
            StreamInfo.getInfo(ServiceList.YouTube, watchUrl(videoId))
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("No se pudo abrir el video: ${e.message}", e)
        }
        val audio = info.audioStreams
            .filter { usable(it) && it.format == MediaFormat.M4A }
            // si hay doblajes, se prefiere la pista original
            .sortedWith(compareBy({ it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }, { it.averageBitrate }))
            .lastOrNull()
        val video = info.videoOnlyStreams
            .filter { usable(it) && it.format == MediaFormat.MPEG_4 && it.codec.orEmpty().startsWith("avc") && it.height <= 720 }
            .maxByOrNull { it.height }
        val muxed = info.videoStreams
            .filter { usable(it) && it.format == MediaFormat.MPEG_4 }
            .maxByOrNull { it.height }
        val out = Streams(audio?.let { media(it.content) }, video?.let { media(it.content) }, muxed?.let { media(it.content) })
        if (out.audio == null && out.muxed == null) throw IOException("YouTube no entregó ningún formato reproducible para este video")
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
