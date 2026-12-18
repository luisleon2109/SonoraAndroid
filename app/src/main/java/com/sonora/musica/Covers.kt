package com.sonora.musica

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.roundToInt

/** Carátulas elegidas por la persona y descarga de portadas en alta resolución. */
object Covers {
    private val known: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var scanned = false

    /** Las canciones de YouTube comparten carátula (audio, video, descarga); las del teléfono usan su id. */
    fun key(s: Song) = s.remoteId?.let { "y$it" } ?: "m${s.id}"

    private fun dir(ctx: Context) = File(ctx.filesDir, "covers").apply { mkdirs() }
    fun file(ctx: Context, s: Song) = File(dir(ctx), "${key(s)}.jpg")

    private fun scan(ctx: Context) {
        if (scanned) return
        dir(ctx).list()?.forEach { known += it.removeSuffix(".jpg") }
        scanned = true
    }

    /** ¿Tiene una carátula elegida? Rápido: no toca el disco después de la primera vez. */
    fun has(s: Song): Boolean {
        val ctx = Core.context ?: return false
        scan(ctx)
        return key(s) in known
    }

    fun customFile(s: Song): File? = Core.context?.takeIf { has(s) }?.let { file(it, s) }

    /** Recorta al centro la imagen elegida, la deja en buena calidad y la guarda. */
    suspend fun set(ctx: Context, s: Song, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@withContext false
            val src = Art.decode(bytes, 1080) ?: return@withContext false
            val side = min(src.width, src.height)
            val square = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
            val out = if (side > 1080) Bitmap.createScaledBitmap(square, 1080, 1080, true) else square
            val f = file(ctx, s)
            f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            scan(ctx)
            known += key(s)
            Art.forget(s)
            true
        } catch (_: Exception) { false }
    }

    /** Direcciones de la portada de mayor a menor calidad. */
    fun candidates(url: String?, videoId: String?): List<String> {
        val out = ArrayList<String>()
        if (url != null && (url.contains("googleusercontent.com") || url.contains("ggpht.com")) && Regex("=[wsh]\\d").containsMatchIn(url))
            out += url.replace(Regex("=[wsh]\\d.*$"), "=w1080-h1080-l90-rj")
        else if (videoId != null && (url == null || url.contains("ytimg.com"))) {
            out += "https://i.ytimg.com/vi/$videoId/maxresdefault.jpg"
            out += "https://i.ytimg.com/vi/$videoId/hq720.jpg"
        }
        url?.let { out += it }
        if (videoId != null) out += "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        return out.distinct()
    }

    /** Baja la mejor portada disponible. Nunca lanza error: devuelve null si no hay ninguna. */
    suspend fun fetchBest(url: String?, videoId: String?): ByteArray? = withContext(Dispatchers.IO) {
        for (c in candidates(url, videoId)) {
            try {
                Http.client.newCall(okhttp3.Request.Builder().url(c).build()).execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val b = r.body!!.bytes()
                    if (b.size > 4000) return@withContext b
                }
            } catch (_: Exception) {}
        }
        null
    }
}

/** Selector de imágenes de la galería. Uno solo para toda la app: las filas no registran el suyo. */
@Composable
fun CoverPicker() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf<Song?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val s = target
        target = null
        if (uri != null && s != null) scope.launch {
            if (Covers.set(ctx, s, uri)) { Ui.coverChanged(s); toast(ctx, "Carátula guardada") } else toast(ctx, "No se pudo usar esa imagen")
        }
    }
    LaunchedEffect(Ui.askCover) {
        val s = Ui.askCover ?: return@LaunchedEffect
        Ui.askCover = null
        target = s
        pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
}

private val googleSize = Regex("=[wsh]\\d.*$")
private val ytimg = Regex("^https?://i\\.ytimg\\.com/vi(?:_webp)?/([\\w-]{11})/")

private fun isGoogleThumb(url: String) = (url.contains("googleusercontent.com") || url.contains("ggpht.com")) && googleSize.containsMatchIn(url)

/** Miniaturas de YouTube Music (=w120-h120, =s120…) pedidas a 800 px. Las demás no se tocan. */
fun upgradeGoogleThumbnail(url: String): String = if (isGoogleThumb(url)) url.replace(googleSize, "=w800-h800-l90-rj") else url

/** La versión de más resolución de una miniatura: 800 px en YouTube Music y maxresdefault en YouTube. */
fun upgradeThumbnailUrl(url: String): String {
    if (isGoogleThumb(url)) return upgradeGoogleThumbnail(url)
    return ytimg.find(url)?.let { "https://i.ytimg.com/vi/${it.groupValues[1]}/maxresdefault.jpg" } ?: url
}

/**
 * Direcciones para probar en orden. Si un video no tiene maxresdefault se cae a hq720, sddefault o la original.
 * En listas (pequeñas) no se baja la imagen enorme: solo se evitan las miniaturas de 120 px.
 */
fun thumbnailChain(url: String, big: Boolean): List<String> {
    if (isGoogleThumb(url)) return listOf(upgradeGoogleThumbnail(url), url)
    val id = ytimg.find(url)?.groupValues?.get(1) ?: return listOf(url)
    val base = "https://i.ytimg.com/vi/$id"
    return if (big) listOf("$base/maxresdefault.jpg", "$base/hq720.jpg", "$base/sddefault.jpg", url, "$base/hqdefault.jpg").distinct()
    else listOf("$base/hq720.jpg", url).distinct()
}
