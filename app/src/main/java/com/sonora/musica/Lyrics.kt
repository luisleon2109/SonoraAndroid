package com.sonora.musica

import org.json.JSONArray
import java.io.IOException
import java.net.URLEncoder
import kotlin.math.abs

/* Letras sincronizadas (formato LRC). Se buscan en lrclib.net, un servicio libre sin cuentas ni llaves. */

data class LyricLine(val ms: Long, val text: String)

object Lyrics {
    private val stamp = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")

    /** Líneas con tiempo, en orden. Vacío si el texto no está sincronizado. */
    fun parse(lrc: String): List<LyricLine> {
        val offset = Regex("\\[offset:\\s*([+-]?\\d+)]", RegexOption.IGNORE_CASE).find(lrc)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        return lrc.lineSequence().flatMap { line ->
            val marks = stamp.findAll(line).toList()
            val text = stamp.replace(line, "").trim()
            marks.asSequence().map { m ->
                val (min, sec, frac) = m.destructured
                val ms = if (frac.isEmpty()) 0L else frac.padEnd(3, '0').toLong()
                LyricLine((min.toLong() * 60_000 + sec.toLong() * 1000 + ms - offset).coerceAtLeast(0), text)
            }
        }.sortedBy { it.ms }.toList()
    }

    /** Índice de la línea que se está cantando; -1 antes de la primera. */
    fun indexAt(lines: List<LyricLine>, positionMs: Long): Int = lines.indexOfLast { it.ms <= positionMs }

    private val noise = Regex(
        "[(\\[【][^)\\]】]*(official|oficial|video|audio|lyric|letra|visualizer|remaster|\\bhd\\b|\\b4k\\b|clip|\\bmv\\b)[^)\\]】]*[)\\]】]",
        RegexOption.IGNORE_CASE
    )

    /** Los títulos de YouTube traen "Artista - Canción (Official Video)": se deja solo artista y canción. */
    fun clean(title: String, artist: String): Pair<String, String> {
        var t = noise.replace(title, "").substringBefore(" | ").trim()
        var a = artist.removeSuffix(" - Topic").replace(Regex("(?i)\\s*VEVO$|\\s*official$|\\s*oficial$"), "").trim()
        val parts = t.split(Regex("\\s+[-–—]\\s+"), limit = 2)
        if (parts.size == 2) {
            a = parts[0].trim()
            t = parts[1].trim()
        }
        return t.ifEmpty { title } to a
    }

    private fun get(url: String): JSONArray {
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", "Sonora").build()
        Http.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("El servicio de letras respondió ${r.code}")
            return JSONArray(r.body!!.string())
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Devuelve la letra (LRC si hay versión sincronizada, si no texto simple) o null. */
    fun search(title: String, artist: String, durationMs: Long): String? {
        val (t, a) = clean(title, artist)
        var found = get("https://lrclib.net/api/search?track_name=${enc(t)}&artist_name=${enc(a)}")
        if (found.length() == 0) found = get("https://lrclib.net/api/search?q=${enc("$a $t".trim())}")
        val all = (0 until found.length()).map { found.getJSONObject(it) }
        fun text(key: String) = all
            .filter { !it.isNull(key) && it.optString(key).isNotBlank() }
            .minByOrNull { abs(it.optDouble("duration", 0.0) - durationMs / 1000.0) }
            // una versión con otra duración quedaría desincronizada
            ?.takeIf { key == "plainLyrics" || durationMs <= 0 || abs(it.optDouble("duration", 0.0) - durationMs / 1000.0) < 12 }
            ?.getString(key)
        return text("syncedLyrics") ?: text("plainLyrics")
    }
}
