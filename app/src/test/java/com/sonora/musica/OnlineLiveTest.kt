package com.sonora.musica

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Prueba contra YouTube real. Solo corre si se define SONORA_LIVE=1. */
class OnlineLiveTest {
    @Test
    fun buscaResuelveYDescarga() {
        assumeTrue(System.getenv("SONORA_LIVE") == "1")
        val page = YouTube.search("big buck bunny")
        println("resultados=${page.tracks.size} siguiente=${page.next != null}")
        page.tracks.take(4).forEach { println("  ${it.videoId} ${it.durationMs / 1000}s ${it.title} — ${it.uploader}") }
        assertTrue(page.tracks.isNotEmpty())

        val t = page.tracks.first()
        val s = YouTube.streams(t.videoId)
        val audio = s.audio(128, "", m4aOnly = true)
        val video = s.video(720)
        println("audios=${s.audios.map { "${it.kbps}${if (it.m4a) "m4a" else "opus"}" }} videos=${s.videos.map { it.height }} subs=${s.subtitles.size}")
        for ((name, m) in listOf("audio" to audio, "video" to video, "muxed" to s.muxed)) {
            if (m == null) continue
            println("$name client=${Regex("[?&]c=([^&]+)").find(m.url)?.groupValues?.get(1)}")
            // así pide ExoPlayer: rango abierto
            val req = okhttp3.Request.Builder().url(m.url).header("User-Agent", m.userAgent).header("Range", "bytes=0-").build()
            val t0 = System.currentTimeMillis()
            Http.client.newCall(req).execute().use { r ->
                var n = 0L
                val buf = ByteArray(65536)
                val input = r.body!!.byteStream()
                while (n < 1_500_000 && System.currentTimeMillis() - t0 < 15000) { val k = input.read(buf); if (k < 0) break; n += k }
                println("$name abierto: HTTP ${r.code} $n bytes en ${System.currentTimeMillis() - t0} ms")
            }
        }
        val f = File.createTempFile("sonora", ".m4a")
        val t0 = System.currentTimeMillis()
        YouTube.fetch(audio!!, f, { _, _ -> })
        println("descarga audio: ${f.length()} bytes en ${System.currentTimeMillis() - t0} ms")
        assertTrue(f.length() > 100_000)
        f.delete()
    }
}
