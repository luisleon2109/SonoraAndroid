@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonora.musica

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/* Mis Listas, listas inteligentes y carpetas. */

/** Escrituras que deben terminar aunque la pantalla se cierre. */
private val io = MainScope()

private fun playlistSongs(id: Long): List<Pair<PlaylistItem, Song>> =
    Ui.playlistItems.filter { it.playlistId == id }.mapNotNull { item -> item.song.resolve(Ui.songs)?.let { item to it } }

enum class Smart(val title: String, val icon: ImageVector, val empty: String) {
    FAVORITES("Canciones favoritas", Icons.Rounded.Favorite, "Toca ♥ en cualquier canción para guardarla aquí."),
    TOP("Más escuchadas", Icons.Rounded.TrendingUp, "Aparecerán cuando escuches música."),
    RECENT("Añadidas recientemente", Icons.Rounded.NewReleases, "Todavía no hay canciones."),
    UNPLAYED("Sin escuchar", Icons.Rounded.VisibilityOff, "Ya escuchaste todo.");

    fun songs(): List<Song> = when (this) {
        FAVORITES -> Ui.favoriteSongs()
        TOP -> Ui.plays.sortedByDescending { it.count }.take(50).mapNotNull { it.song.resolve(Ui.songs) }.distinctBy { it.id }
        RECENT -> Ui.songs.sortedByDescending { it.added }.take(50)
        UNPLAYED -> {
            val heard = Ui.plays.mapTo(HashSet()) { it.key }
            Ui.songs.filter { it.id.toString() !in heard && (it.remoteId == null || it.remoteId !in heard) }
        }
    }
}

@Composable
fun PlaylistCover(p: Playlist, modifier: Modifier) {
    val shaped = modifier.clip(RoundedCornerShape(8.dp))
    val first = playlistSongs(p.id).firstOrNull()?.second
    val cover = p.cover.orEmpty()
    if (cover.isEmpty() && first != null) Cover(first, shaped, 8.dp)
    else Picture(cover, shaped.background(AccentGradient)) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = Color.White) }
}

/** Crear o editar: nombre, descripción y, al editar, portada. */
@Composable
private fun PlaylistDialog(current: Playlist?, onDismiss: () -> Unit, onSave: (String, String, String?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(current?.name.orEmpty()) }
    var description by remember { mutableStateOf(current?.description.orEmpty()) }
    var cover by remember { mutableStateOf(current?.cover) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch { savePicture(ctx, uri, "lista")?.let { cover = it } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        title = { Text(if (current == null) "Nueva playlist" else "Editar playlist") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true)
                OutlinedTextField(description, { description = it }, label = { Text("Descripción (opcional)") }, maxLines = 3)
                if (current != null) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                    Picture(cover.orEmpty(), Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(AccentGradient)) {
                        Icon(Icons.Rounded.Image, null, tint = Color.White)
                    }
                    TextButton(onClick = { pick.launch("image/*") }) { Text("Cambiar portada", color = Accent) }
                    if (cover != null) TextButton(onClick = { cover = null }) { Text("Quitar", color = Accent) }
                }
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim(), description.trim(), cover) }) { Text(if (current == null) "Crear" else "Guardar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

/** Elegir playlist para una canción, o crear una nueva con ella. */
@Composable
fun AddToPlaylistDialog() {
    val song = Ui.askPlaylist ?: return
    val ctx = LocalContext.current
    val dao = remember { SonoraDb.get(ctx).library() }
    var creating by remember { mutableStateOf(false) }
    fun done(name: String) { Ui.askPlaylist = null; toast(ctx, "Añadida a $name") }
    if (creating) {
        PlaylistDialog(null, { creating = false; Ui.askPlaylist = null }) { name, description, _ ->
            io.launch {
                val id = dao.insert(Playlist(name = name, description = description, created = System.currentTimeMillis()))
                dao.insert(PlaylistItem(playlistId = id, song = song.ref()))
            }
            done(name)
        }
        return
    }
    AlertDialog(
        onDismissRequest = { Ui.askPlaylist = null },
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        title = { Text("Agregar a playlist") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().clickable { creating = true }.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Add, null, tint = Accent)
                        Spacer(Modifier.width(10.dp))
                        Text("Nueva playlist…", color = Accent, fontWeight = FontWeight.SemiBold)
                    }
                }
                items(Ui.playlists, key = { it.id }) { p ->
                    Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().clickable {
                        val items = Ui.playlistItems.filter { it.playlistId == p.id }
                        if (items.any { it.song.songId == song.id }) toast(ctx, "Ya está en ${p.name}")
                        else {
                            val position = (items.maxOfOrNull { it.position } ?: -1) + 1
                            io.launch { dao.insert(PlaylistItem(playlistId = p.id, song = song.ref(), position = position)) }
                            done(p.name)
                        }
                        Ui.askPlaylist = null
                    }.padding(vertical = 14.dp))
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { Ui.askPlaylist = null }) { Text("Cancelar") } }
    )
}

@Composable
fun PlaylistsScreen(nav: Nav) {
    val ctx = LocalContext.current
    var creating by remember { mutableStateOf(false) }
    if (creating) PlaylistDialog(null, { creating = false }) { name, description, _ ->
        creating = false
        io.launch { SonoraDb.get(ctx).library().insert(Playlist(name = name, description = description, created = System.currentTimeMillis())) }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 88.dp + LocalBottomInset.current)) {
            item { LargeTitle("Mis Listas") }
            item {
                Column(Modifier.padding(horizontal = 20.dp)) { Pill("Importar listas", Icons.Rounded.Download, Modifier.fillMaxWidth()) { nav.open(Scr.Import) } }
            }
            item { SectionTitle("Listas inteligentes") }
            items(Smart.entries, key = { it.name }) { smart ->
                ListRow({ nav.open(Scr.SmartD(smart)) }, smart.title, "${smart.songs().size} canciones") {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(AccentGradient), contentAlignment = Alignment.Center) {
                        Icon(smart.icon, null, tint = Color.White)
                    }
                }
            }
            item { SectionTitle("Mis playlists") }
            if (Ui.playlists.isEmpty()) item { EmptyBox("Aún no hay playlists", "Toca + para crear una o usa “Importar listas”.") }
            items(Ui.playlists, key = { it.id }) { p ->
                ListRow({ nav.open(Scr.PlaylistD(p.id)) }, p.name, "${playlistSongs(p.id).size} canciones") { PlaylistCover(p, Modifier.size(56.dp)) }
            }
        }
        FloatingActionButton(onClick = { creating = true }, containerColor = Accent, contentColor = Color.White,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 16.dp + LocalBottomInset.current)) {
            Icon(Icons.Rounded.Add, "Nueva playlist")
        }
    }
}

@Composable
private fun ListRow(onClick: () -> Unit, title: String, subtitle: String, leading: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        leading()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 13.sp, color = mu())
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = mu())
    }
}

/** "Descargar todo" con el avance conjunto de la lista. */
@Composable
fun DownloadAll(songs: List<Song>) {
    val ctx = LocalContext.current
    val remote = songs.filter { it.remoteId != null }.distinctBy { it.remoteId }
    if (remote.isEmpty()) return
    val ids = remote.mapTo(HashSet()) { it.remoteId }
    val done = remote.count { s -> s.downloaded || Ui.downloads.any { it.remoteId == s.remoteId } }
    val jobs = Ui.jobs.filter { it.videoId in ids }
    val active = jobs.filter { it.error == null }
    val failed = jobs.count { it.error != null }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        when {
            active.isNotEmpty() -> {
                val progress = (done + active.sumOf { it.percent } / 100f) / remote.size
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Descargando: $done de ${remote.size}", color = mu(), modifier = Modifier.weight(1f))
                    TextButton(onClick = { active.forEach { Downloads.cancel(ctx, it) } }) { Text("Cancelar", color = Accent) }
                }
                LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth(), color = Accent, trackColor = line())
            }
            done == remote.size -> Text("✓ Todo descargado", color = mu())
            else -> Pill("Descargar todo (${remote.size - done})", Icons.Rounded.Download, Modifier.fillMaxWidth()) {
                if (failed > 0) Downloads.clearFailed(ctx)
                val n = Downloads.startAll(ctx, songs)
                toast(ctx, if (n > 0) "Descargando $n canciones en segundo plano" else "Ya están en cola")
            }
        }
        if (failed > 0) Text("$failed no se pudieron descargar", color = Color(0xFFFF3B30), fontSize = 13.sp)
    }
}

@Composable
fun PlaylistScreen(id: Long, nav: Nav) {
    val ctx = LocalContext.current
    val p = Ui.playlists.firstOrNull { it.id == id }
    if (p == null) { Column(Modifier.statusBarsPadding()) { BackRow(nav) }; return }
    val dao = remember { SonoraDb.get(ctx).library() }
    val entries = playlistSongs(id)
    val songs = entries.map { it.second }
    var editing by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }

    fun move(from: Int, to: Int) {
        if (to !in entries.indices) return
        val all = Ui.playlistItems.filter { it.playlistId == id }.toMutableList()
        val a = all.indexOfFirst { it.itemId == entries[from].first.itemId }
        val b = all.indexOfFirst { it.itemId == entries[to].first.itemId }
        if (a < 0 || b < 0) return
        all[a] = all[b].also { all[b] = all[a] }
        io.launch { all.forEachIndexed { i, item -> if (item.position != i) dao.setPosition(item.itemId, i) } }
    }

    if (details) PlaylistDialog(p, { details = false }) { name, description, cover ->
        details = false
        io.launch { dao.updatePlaylist(id, name, description, cover) }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        title = { Text("¿Eliminar “${p.name}”?") },
        text = { Text("Solo se borra la lista. Las canciones descargadas se quedan en tu teléfono.") },
        confirmButton = { TextButton(onClick = { confirm = false; nav.back(); io.launch { dao.deleteItems(id); dao.deletePlaylist(id) } }) { Text("Eliminar") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } }
    )
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { BackRow(nav) }
                TextButton(onClick = { editing = !editing }) { Text(if (editing) "Listo" else "Editar", color = Accent, fontWeight = FontWeight.SemiBold) }
                IconButton(onClick = { confirm = true }) { Icon(Icons.Rounded.Delete, "Eliminar playlist", tint = Accent) }
            }
        }
        item {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                PlaylistCover(p, Modifier.size(190.dp))
            }
        }
        item { LargeTitle(p.name) }
        if (p.description.isNotEmpty()) item { Text(p.description, color = mu(), modifier = Modifier.padding(horizontal = 20.dp)) }
        if (editing) item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Pill("Nombre, descripción y portada", Icons.Rounded.Edit, Modifier.fillMaxWidth()) { details = true }
            }
        } else {
            item { PlayShuffle(songs) }
            item { DownloadAll(songs) }
        }
        if (songs.isEmpty()) item { EmptyBox("Playlist vacía", "Usa + o ⋯ › Agregar a playlist en cualquier canción.") }
        itemsIndexed(entries, key = { _, e -> e.first.itemId }) { i, (item, song) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SongRow(song, null, nav) { Ui.play(songs, i) } }
                if (editing) {
                    SmallButton(Icons.Rounded.KeyboardArrowUp, "Subir", mu()) { move(i, i - 1) }
                    SmallButton(Icons.Rounded.KeyboardArrowDown, "Bajar", mu()) { move(i, i + 1) }
                    SmallButton(Icons.Rounded.RemoveCircleOutline, "Quitar de la playlist", Color(0xFFFF3B30)) { io.launch { dao.deleteItem(item.itemId) } }
                }
            }
        }
    }
}

@Composable
fun SmallButton(icon: ImageVector, description: String, tint: Color, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) { Icon(icon, description, tint = tint, modifier = Modifier.size(22.dp)) }
}

@Composable
fun SmartScreen(smart: Smart, nav: Nav) {
    val songs = smart.songs()
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item { LargeTitle(smart.title) }
        item { PlayShuffle(songs) }
        item { DownloadAll(songs) }
        if (songs.isEmpty()) item { EmptyBox("Nada por aquí", smart.empty) }
        itemsIndexed(songs, key = { _, s -> s.id }) { i, s -> SongRow(s, null, nav) { Ui.play(songs, i) } }
    }
}

@Composable
fun FoldersScreen(nav: Nav) {
    val folders = remember(Ui.songs) { Library.folders(Ui.songs) }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item { LargeTitle("Carpetas") }
        items(folders, key = { it.path }) { f ->
            Row(Modifier.fillMaxWidth().clickable { nav.open(Scr.FolderD(f.path)) }.padding(horizontal = 20.dp).height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Folder, null, tint = Accent, modifier = Modifier.size(34.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${f.songs.size} canciones · ${f.path}", fontSize = 13.sp, color = mu(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Rounded.ChevronRight, null, tint = mu())
            }
        }
    }
}
