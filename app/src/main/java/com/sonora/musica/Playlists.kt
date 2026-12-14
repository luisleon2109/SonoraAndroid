@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonora.musica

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/* Playlists y carpetas. */

/** Escrituras que deben terminar aunque la pantalla se cierre. */
private val io = MainScope()

private fun playlistSongs(id: Long): List<Pair<PlaylistItem, Song>> =
    Ui.playlistItems.filter { it.playlistId == id }.mapNotNull { item -> item.song.resolve(Ui.songs)?.let { item to it } }

@Composable
private fun NewPlaylistDialog(onDismiss: () -> Unit, onCreate: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        title = { Text("Nueva playlist") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true)
                OutlinedTextField(description, { description = it }, label = { Text("Descripción (opcional)") }, maxLines = 3)
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onCreate(name.trim(), description.trim()) }) { Text("Crear") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

/** Desde el menú ⋮ de una canción: elegir playlist o crear una nueva con ella. */
@Composable
fun AddToPlaylistDialog() {
    val song = Ui.askPlaylist ?: return
    val ctx = LocalContext.current
    val dao = remember { SonoraDb.get(ctx).library() }
    var creating by remember { mutableStateOf(false) }
    fun done(name: String) { Ui.askPlaylist = null; toast(ctx, "Añadida a $name") }
    if (creating) {
        NewPlaylistDialog({ creating = false; Ui.askPlaylist = null }) { name, description ->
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
                        if (Ui.playlistItems.any { it.playlistId == p.id && it.song.songId == song.id }) toast(ctx, "Ya está en ${p.name}")
                        else io.launch { dao.insert(PlaylistItem(playlistId = p.id, song = song.ref())) }.also { done(p.name) }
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
    if (creating) NewPlaylistDialog({ creating = false }) { name, description ->
        creating = false
        io.launch { SonoraDb.get(ctx).library().insert(Playlist(name = name, description = description, created = System.currentTimeMillis())) }
    }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            LargeTitle("Playlists") {
                IconButton(onClick = { creating = true }) { Icon(Icons.Rounded.Add, "Nueva playlist", tint = Accent) }
            }
        }
        if (Ui.playlists.isEmpty()) item { EmptyBox("Aún no hay playlists", "Toca + para crear una, o usa ⋮ en cualquier canción.") }
        items(Ui.playlists, key = { it.id }) { p ->
            val songs = playlistSongs(p.id)
            Row(Modifier.fillMaxWidth().clickable { nav.open(Scr.PlaylistD(p.id)) }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val first = songs.firstOrNull()?.second
                if (first != null) Cover(first, Modifier.size(60.dp), 8.dp)
                else Box(Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)).background(AccentGradient), contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = Color.White)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${songs.size} canciones", fontSize = 13.sp, color = mu())
                }
                Icon(Icons.Rounded.ChevronRight, null, tint = mu())
            }
        }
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
    var confirm by remember { mutableStateOf(false) }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("¿Eliminar “${p.name}”?") },
        text = { Text("Las canciones no se borran.") },
        confirmButton = { TextButton(onClick = { confirm = false; nav.back(); io.launch { dao.deleteItems(id); dao.deletePlaylist(id) } }) { Text("Eliminar") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } }
    )
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item { BackRow(nav) }
        item { LargeTitle(p.name) { IconButton(onClick = { confirm = true }) { Icon(Icons.Rounded.Delete, "Eliminar playlist", tint = Accent) } } }
        if (p.description.isNotEmpty()) item { Text(p.description, color = mu(), modifier = Modifier.padding(horizontal = 20.dp)) }
        item { PlayShuffle(songs) }
        if (songs.isEmpty()) item { EmptyBox("Playlist vacía", "Usa ⋮ › Agregar a playlist en cualquier canción.") }
        itemsIndexed(entries, key = { _, e -> e.first.itemId }) { i, (item, song) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SongRow(song, null, nav) { Ui.play(songs, i) } }
                IconButton(onClick = { io.launch { dao.deleteItem(item.itemId) } }) { Icon(Icons.Rounded.RemoveCircleOutline, "Quitar de la playlist", tint = mu()) }
            }
        }
    }
}

@Composable
fun FoldersScreen(nav: Nav) {
    val folders = remember(Ui.songs) { Library.folders(Ui.songs) }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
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
