package com.sonora.musica

import android.annotation.SuppressLint
import android.content.Context
import android.provider.OpenableColumns
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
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
import java.io.IOException

/* Importar listas y sesión de YouTube Music. */

private const val MUSIC_URL = "https://music.youtube.com"

/** La sesión queda guardada por el propio WebView (CookieManager). */
object Account {
    var connected by mutableStateOf(false)
        private set

    fun cookie(): String? = try {
        CookieManager.getInstance().getCookie(MUSIC_URL)?.takeIf { "SAPISID=" in it || "__Secure-3PAPISID=" in it }
    } catch (_: Exception) { null } // teléfonos sin WebView

    fun check() { connected = cookie() != null }

    /** Devuelve false si la sesión ya no sirve y hay que iniciar otra vez. */
    suspend fun refresh(ctx: Context): Boolean {
        check()
        val cookie = cookie() ?: return expired(ctx)
        return try {
            val (name, photo) = withContext(Dispatchers.IO) { YouTubeMusic(cookie).account() }
            Config.accountName.value = name
            Config.accountPhoto.value = photo
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: SessionExpired) {
            expired(ctx)
        } catch (e: Exception) {
            toast(ctx, friendly(e))
            true
        }
    }

    /** Borra la sesión vieja para que el WebView pida los datos de nuevo. */
    private fun expired(ctx: Context): Boolean {
        signOut()
        toast(ctx, "Tu sesión de YouTube Music caducó. Vuelve a iniciar sesión.")
        return false
    }

    fun signOut() {
        CookieManager.getInstance().removeAllCookies { check() }
        CookieManager.getInstance().flush()
        Config.accountName.value = ""
        Config.accountPhoto.value = ""
        connected = false
    }
}

/** La importación sigue aunque se cambie de pantalla. */
object Importer {
    var busy by mutableStateOf<String?>(null)
        private set
    private val scope = MainScope()

    fun run(ctx: Context, message: String, load: suspend () -> List<ImportedList>) {
        if (busy != null) return
        val app = ctx.applicationContext
        busy = message
        scope.launch {
            try {
                val lists = withContext(Dispatchers.IO) { load() }
                val total = save(app, lists)
                toast(app, if (lists.size == 1) "“${lists[0].name}” importada: $total canciones" else "${lists.size} listas importadas: $total canciones")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(app, friendly(e))
            } finally {
                busy = null
            }
        }
    }

    /** Guarda las listas; si una canción ya está en el teléfono, usa ese archivo. */
    private suspend fun save(ctx: Context, lists: List<ImportedList>): Int {
        val dao = SonoraDb.get(ctx).library()
        val local = Ui.songs.associateBy { "${it.title}|${it.artist}".lowercase() }
        return withContext(Dispatchers.IO) {
            var total = 0
            for (list in lists) {
                val refs = list.tracks.map { local["${it.title}|${it.artist}".lowercase()]?.ref() ?: it.ref() }.distinctBy { it.songId }
                val id = dao.playlistsNow().firstOrNull { it.name == list.name }?.id
                    ?: dao.insert(Playlist(name = list.name, description = "Importada", created = System.currentTimeMillis()))
                val have = dao.itemsNow().filter { it.playlistId == id }
                val ids = have.map { it.song.songId }.toSet()
                val fresh = refs.filter { it.songId !in ids }
                dao.insertAll(fresh.mapIndexed { i, ref -> PlaylistItem(playlistId = id, song = ref, position = have.size + i) })
                total += fresh.size
            }
            total
        }
    }
}

@Composable
fun ImportScreen(nav: Nav) {
    val ctx = LocalContext.current
    var link by remember { mutableStateOf("") }
    var playlists by remember { mutableStateOf<List<MusicPlaylist>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val chosen = remember { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(Unit) { Account.check() }
    LaunchedEffect(Account.connected, attempt) {
        if (!Account.connected) return@LaunchedEffect
        error = null
        try {
            playlists = withContext(Dispatchers.IO) { YouTubeMusic(Account.cookie()).library() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendly(e)
        }
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Importer.run(ctx, "Leyendo el archivo…") {
            val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Spotify.csv"
            ctx.contentResolver.openInputStream(uri)?.use { CsvImport.read(name, it) } ?: throw IOException("No pude abrir el archivo")
        }
    }
    val selected = playlists.orEmpty().filter { chosen[it.id] == true }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item { LargeTitle("Importar listas") }
        val busy = Importer.busy
        if (busy != null) item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text(busy, color = mu())
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp), color = Accent)
            }
        }

        item { SectionTitle("Mis playlists de YouTube Music") }
        if (!Account.connected) item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text("Inicia sesión una vez para ver tus listas creadas y guardadas.", color = mu(), modifier = Modifier.padding(bottom = 8.dp))
                Pill("Conectar mi cuenta", Icons.Rounded.Login, Modifier.fillMaxWidth()) { nav.open(Scr.Login) }
            }
        } else if (error != null) item {
            EmptyBox("No se pudo cargar", error!!)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = { attempt++ }) { Text("Reintentar", color = Accent) }
                TextButton(onClick = { Account.signOut(); nav.open(Scr.Login) }) { Text("Iniciar sesión otra vez", color = Accent) }
            }
        } else if (playlists == null) item {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
        } else {
            items(playlists.orEmpty(), key = { it.id }) { p ->
                val on = chosen[p.id] == true
                Row(Modifier.fillMaxWidth().clickable { chosen[p.id] = !on }.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Picture(p.art.orEmpty(), Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(AccentGradient)) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = Color.White)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (p.detail.isNotBlank()) Text(p.detail, fontSize = 13.sp, color = mu(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Checkbox(on, { chosen[p.id] = it }, colors = CheckboxDefaults.colors(checkedColor = Accent))
                }
            }
            item {
                Button(enabled = selected.isNotEmpty() && busy == null, colors = ButtonDefaults.buttonColors(containerColor = Accent),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    onClick = {
                        val wanted = selected
                        chosen.clear()
                        Importer.run(ctx, "Importando de YouTube Music…") {
                            val api = YouTubeMusic(Account.cookie())
                            wanted.map { api.playlist(it.id).copy(name = it.name) }
                        }
                    }) { Text(if (selected.isEmpty()) "Marca las listas que quieras" else "Importar ${selected.size}") }
            }
        }

        item { SectionTitle("Pegar enlace") }
        item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                OutlinedTextField(link, { link = it }, label = { Text("Enlace de Deezer, YouTube o Spotify") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Pill("Importar enlace", Icons.Rounded.Link, Modifier.fillMaxWidth()) {
                    if (link.isNotBlank()) {
                        val url = link
                        link = ""
                        Importer.run(ctx, "Leyendo el enlace…") { listOf(LinkImport.load(url, Account.cookie())) }
                    }
                }
                Text("De Spotify, un enlace solo entrega las primeras 100 canciones. Para listas largas usa el CSV.", color = mu(), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }

        item { SectionTitle("Archivo de Spotify (Exportify)") }
        item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Pill("Elegir CSV o ZIP", Icons.Rounded.UploadFile, Modifier.fillMaxWidth()) { file.launch(arrayOf("*/*")) }
            }
        }
    }
}

/** Inicio de sesión de Google dentro de un WebView. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(nav: Nav) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var done by remember { mutableStateOf(false) }
    fun finish() {
        if (done) return
        done = true
        CookieManager.getInstance().flush()
        scope.launch { Account.refresh(ctx); nav.back() }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(bottom = LocalBottomInset.current)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { BackRow(nav) }
            TextButton(onClick = { finish() }) { Text("Listo", color = Accent, fontWeight = FontWeight.Bold) }
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().setAcceptCookie(true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (url.startsWith(MUSIC_URL) && Account.cookie() != null) finish()
                        }
                    }
                    loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F")
                }
            },
            onRelease = { it.destroy() }
        )
    }
}

/** Cuenta conectada, con refrescar y cerrar sesión. */
@Composable
fun AccountCard(connect: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { Account.check() }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (Account.connected) {
            Avatar(Config.accountPhoto.value, Config.accountName.value, 44.dp)
            Spacer(Modifier.width(12.dp))
            Text(Config.accountName.value.ifBlank { "Cuenta conectada" }, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = { scope.launch { if (!Account.refresh(ctx)) connect() } }) { Icon(Icons.Rounded.Refresh, "Refrescar cuenta", tint = Accent) }
            IconButton(onClick = { Account.signOut() }) { Icon(Icons.Rounded.Logout, "Cerrar sesión", tint = Accent) }
        } else {
            Text("Sin conectar", color = mu(), modifier = Modifier.weight(1f))
            TextButton(onClick = connect) { Text("Conectar", color = Accent) }
        }
    }
}
