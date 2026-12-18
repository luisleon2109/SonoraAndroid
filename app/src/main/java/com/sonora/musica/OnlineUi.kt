@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonora.musica

import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page
import java.io.IOException

/** Estado de la búsqueda en YouTube. Vive fuera de la pantalla para no perderse al cambiar de pestaña. */
object OnlineSearch {
    var online by mutableStateOf(false)
    var offline by mutableStateOf(true)
    var videos by mutableStateOf(false)
    private var music = true
    var results by mutableStateOf<List<Song>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var searched by mutableStateOf("")
        private set
    var next by mutableStateOf<Page?>(null)
        private set
    private val scope = MainScope()
    private var job: kotlinx.coroutines.Job? = null

    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        searched = q
        music = !videos
        results = emptyList()
        next = null
        load(q, null)
    }

    fun more() { if (!loading) load(searched, next ?: return) }

    fun retry() { if (results.isEmpty()) search(searched) else more() }

    fun clear() {
        job?.cancel()
        results = emptyList(); searched = ""; next = null; error = null; loading = false
    }

    private fun load(query: String, page: Page?) {
        job?.cancel()
        loading = true
        error = null
        job = scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { YouTube.search(query, page, music) }
                results = (results + r.tracks.map { it.song() }).distinctBy { it.id }
                next = r.next
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: IOException) {
                error = "Revisa tu conexión a internet e inténtalo de nuevo."
            } catch (e: Exception) {
                error = e.message ?: "YouTube no respondió como se esperaba."
            }
            loading = false
        }
    }
}

fun LazyListScope.onlineResults(nav: Nav) {
    val results = OnlineSearch.results
    // "online-" evita claves repetidas con los resultados del teléfono
    itemsIndexed(results, key = { _, s -> "online-${s.id}" }) { i, s ->
        OnlineRow(s, nav) { Ui.useVideo(OnlineSearch.videos); Ui.play(results, i) }
    }
    if (OnlineSearch.loading) item {
        Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
    }
    val error = OnlineSearch.error
    if (error != null) item {
        EmptyBox("No se pudo buscar", error)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TextButton(onClick = { OnlineSearch.retry() }) { Text("Reintentar", color = Accent) } }
    } else if (!OnlineSearch.loading && OnlineSearch.searched.isNotEmpty()) {
        if (results.isEmpty()) item { EmptyBox("Sin resultados", "YouTube no encontró nada para “${OnlineSearch.searched}”.") }
        else if (OnlineSearch.next != null) item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TextButton(onClick = { OnlineSearch.more() }) { Text("Ver más resultados", color = Accent) } }
        }
    }
}

@Composable
private fun OnlineRow(s: Song, nav: Nav, onClick: () -> Unit) {
    val on = Ui.currentId == s.id
    Column {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp, end = 4.dp).height(66.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(s, Modifier.size(52.dp), 6.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 18.sp, color = if (on) Accent else MaterialTheme.colorScheme.onBackground)
                Text("${s.artist} · ${fmt(s.duration)}", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = mu())
            }
            DownloadButton(s)
            SmallButton(Icons.Rounded.Add, "Agregar a playlist", mu()) { Ui.askPlaylist = s }
            FavoriteButton(s)
            SongMenu(s, nav, MaterialTheme.colorScheme.onBackground)
        }
        HorizontalDivider(Modifier.padding(start = 84.dp), thickness = 0.5.dp, color = line())
    }
}

@Composable
private fun DownloadButton(s: Song) {
    val job = Ui.jobs.firstOrNull { it.videoId == s.remoteId && it.error == null }
    val done = Ui.downloads.any { it.remoteId == s.remoteId }
    IconButton(onClick = { Ui.askDownload = s }, modifier = Modifier.size(36.dp)) {
        if (job != null) CircularProgressIndicator(progress = { job.percent / 100f }, Modifier.size(22.dp), color = Accent, strokeWidth = 2.5.dp, trackColor = line())
        else Icon(if (done) Icons.Rounded.DownloadDone else Icons.Rounded.Download, "Descargar", tint = if (done) Accent else mu())
    }
}

@Composable
fun DownloadDialog() {
    val s = Ui.askDownload ?: return
    val ctx = LocalContext.current
    fun choose(video: Boolean) {
        Ui.askDownload = null
        when {
            Ui.downloads.any { it.remoteId == s.remoteId && it.video == video } -> toast(ctx, "Ya está en tu Biblioteca")
            else -> { Downloads.start(ctx, s, video); toast(ctx, "Descargando. La verás en tu Biblioteca") }
        }
    }
    AlertDialog(
        onDismissRequest = { Ui.askDownload = null },
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        title = { Text("Descargar") },
        text = {
            Column {
                Text(s.title, color = mu(), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Toggle("Audio .m4a", Icons.Rounded.MusicNote, true, Modifier.weight(1f)) { choose(false) }
                    Toggle("Video .mp4", Icons.Rounded.Videocam, true, Modifier.weight(1f)) { choose(true) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { Ui.askDownload = null }) { Text("Cancelar", color = Accent) } }
    )
}

/** Descargas: primero lo que se está bajando y luego lo guardado. */
@Composable
fun DownloadsScreen(nav: Nav) {
    val ctx = LocalContext.current
    val jobs = Ui.jobs
    val all = Ui.songs
    val list = remember(all, Ui.sortBy, Ui.ascending) { Ui.sorted(all.filter { it.downloaded || it.folder.startsWith("Music/Sonora") || it.folder.startsWith("Movies/Sonora") }) }
    val videoPermission = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_VIDEO else null
    var canSeeVideos by remember {
        mutableStateOf(videoPermission == null || ctx.checkSelfPermission(videoPermission) == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { canSeeVideos = it; Library.changed() }
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item { LargeTitle("Descargas") { SortMenu() } }
        itemsIndexed(jobs, key = { _, j -> j.id }) { _, j ->
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(j.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
                    val kind = if (j.video) "Video" else "Audio"
                    Text(if (j.error != null) "$kind · ${j.error}" else if (j.percent == 0) "$kind · En espera…" else "$kind · ${j.percent}%",
                        fontSize = 13.sp, color = if (j.error != null) Color(0xFFFF3B30) else mu(), maxLines = 2)
                    if (j.error == null) LinearProgressIndicator(progress = { j.percent / 100f }, Modifier.fillMaxWidth().padding(top = 6.dp), color = Accent, trackColor = line())
                }
                IconButton(onClick = { if (j.error == null) Downloads.cancel(ctx, j) else Downloads.clearFailed(ctx) }) {
                    Icon(Icons.Rounded.Close, if (j.error == null) "Cancelar" else "Quitar", tint = mu())
                }
            }
        }
        if (list.isNotEmpty()) item { PlayShuffle(list) }
        else if (jobs.isEmpty()) item { EmptyBox("Nada descargado", "Busca en YouTube y toca el botón de descarga. Todo lo que bajes se puede escuchar sin internet.") }
        itemsIndexed(list, key = { _, s -> s.id }) { i, s -> SongRow(s, null, nav) { Ui.play(list, i) } }
        if (!canSeeVideos) item {
            TextButton(onClick = { ask.launch(videoPermission!!) }, Modifier.padding(horizontal = 8.dp)) {
                Text("Mostrar videos de una instalación anterior", color = Accent)
            }
        }
    }
}

/** Imagen del video. El sonido sigue saliendo del servicio en segundo plano. */
@Composable
fun VideoSurface(modifier: Modifier) {
    val controller = Ui.controller ?: return
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
        key(controller) {
            AndroidView(
                factory = { TextureView(it).apply { keepScreenOn = true; controller.setVideoTextureView(this) } },
                onRelease = { controller.clearVideoTextureView(it) },
                modifier = Modifier.aspectRatio(Ui.videoAspect)
            )
        }
        if (Ui.buffering) CircularProgressIndicator(color = Accent)
        if (Ui.subtitle.isNotEmpty()) Text(Ui.subtitle, color = Color.White, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp).background(Color.Black.copy(alpha = .6f)).padding(horizontal = 6.dp))
    }
}

@Composable
fun AudioVideoSwitch() {
    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = .14f)).padding(3.dp)) {
        listOf(false to "Audio", true to "Video").forEach { (video, label) ->
            val on = Ui.videoMode == video
            Text(label, color = if (on) Color.Black else Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Color.White else Color.Transparent)
                    .clickable { Ui.changeVideoMode(video) }.padding(horizontal = 22.dp, vertical = 6.dp))
        }
    }
}
