@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonora.musica

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* Inicio, Biblioteca, Buscar y Mi Perfil. */

private var libraryQuery by mutableStateOf("")
private var searchQuery by mutableStateOf("")

/** Imagen desde un archivo privado o un enlace; muestra fallback mientras tanto. */
@Composable
fun Picture(source: String, modifier: Modifier, fallback: @Composable () -> Unit) {
    val bmp by produceState<Bitmap?>(null, source) {
        value = if (source.isEmpty()) null else withContext(Dispatchers.IO) {
            try {
                if (source.startsWith("http")) Http.client.newCall(okhttp3.Request.Builder().url(source).build()).execute()
                    .use { r -> if (r.isSuccessful) BitmapFactory.decodeStream(r.body!!.byteStream()) else null }
                else BitmapFactory.decodeFile(source)
            } catch (_: Exception) { null }
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else fallback()
    }
}

@Composable
fun Avatar(source: String, name: String, size: androidx.compose.ui.unit.Dp) {
    Picture(source, Modifier.size(size).clip(CircleShape).background(AccentGradient)) {
        if (name.isBlank()) Icon(Icons.Rounded.Person, null, tint = Color.White, modifier = Modifier.size(size * .6f))
        else Text(initials(name), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * .36f).sp)
    }
}

/* ---------------- inicio ---------------- */

@Composable
fun HomeScreen(nav: Nav) {
    val songs = Ui.songs
    val recent = remember(songs) { songs.sortedByDescending { it.added }.take(15) }
    // agrupar una biblioteca grande es trabajo pesado: se hace fuera del hilo de la pantalla
    val artists by produceState(emptyList<Artist>(), songs) { value = withContext(Dispatchers.Default) { Library.artists(songs).take(15) } }
    val albums by produceState(emptyList<Album>(), songs) { value = withContext(Dispatchers.Default) { Library.albums(songs).shuffled().take(15) } }
    val pick = remember(songs) { songs.randomOrNull() }
    val downloaded = remember(Ui.downloads) { Ui.downloads.sortedByDescending { it.added }.take(15) }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item {
            LargeTitle("Inicio") {
                IconButton(onClick = { OnlineSearch.online = true; nav.tab(3) }) {
                    Icon(Icons.Rounded.SmartDisplay, "Buscar en YouTube", tint = Color(0xFFFF0033), modifier = Modifier.size(30.dp))
                }
                Box(Modifier.padding(horizontal = 4.dp).clip(CircleShape).clickable(onClickLabel = "Mi Perfil") { nav.sheet("profile") }) {
                    Avatar(Config.photo.value, Config.name.value, 32.dp)
                }
                IconButton(onClick = { nav.open(Scr.Settings) }) { Icon(Icons.Rounded.Settings, "Ajustes", tint = Accent) }
            }
        }
        if (Config.name.value.isNotBlank()) item { Text("Hola, ${Config.name.value}", color = mu(), modifier = Modifier.padding(start = 20.dp, bottom = 10.dp)) }
        if (!Ui.loaded) item { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } }
        else if (songs.isEmpty()) item { EmptyBox("No encontré canciones", "Busca en YouTube y descarga música, o guarda archivos MP3, M4A o FLAC en tu teléfono.") }
        if (pick != null) item {
            Box(Modifier.padding(horizontal = 20.dp).fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(16.dp)).clickable { Ui.playShuffled(songs) }) {
                Cover(pick, Modifier.fillMaxSize(), 0.dp, smart = false)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .75f)), startY = 120f)))
                Column(Modifier.align(Alignment.BottomStart).padding(18.dp)) {
                    Text("Mezcla aleatoria", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    Text("${songs.size} canciones · toca para escuchar", color = Color.White.copy(alpha = .85f), fontSize = 14.sp)
                }
            }
        }
        if (recent.isNotEmpty()) {
            item { SectionTitle("Añadido recientemente") }
            item { SongCarousel(recent) }
        }
        if (artists.isNotEmpty()) {
            item { SectionTitle("Artistas") { nav.open(Scr.Artists) } }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(artists, key = { it.name }) { a -> CardItem(a.cover, a.name, "", 120.dp, circle = true, label = a.name) { nav.open(Scr.ArtistD(a.name)) } }
                }
            }
        }
        if (albums.isNotEmpty()) {
            item { SectionTitle("Álbumes") { nav.open(Scr.Albums) } }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(albums, key = { it.id }) { a -> CardItem(a.cover, a.name, a.artist, 150.dp, label = a.name) { nav.open(Scr.AlbumD(a.id)) } }
                }
            }
        }
        if (Ui.playlists.isNotEmpty()) {
            item { SectionTitle("Tus listas") { nav.tab(2) } }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(Ui.playlists, key = { it.id }) { p ->
                        Column(Modifier.width(130.dp).clickable { nav.open(Scr.PlaylistD(p.id)) }) {
                            PlaylistCover(p, Modifier.size(130.dp))
                            Text(p.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        }
        if (downloaded.isNotEmpty()) {
            item { SectionTitle("Lo último que descargaste") { nav.open(Scr.Downloaded) } }
            item { SongCarousel(downloaded) }
        } else if (Ui.jobs.isNotEmpty()) item { SectionTitle("Descargas en curso") { nav.open(Scr.Downloaded) } }
    }
}

@Composable
private fun SongCarousel(list: List<Song>) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(list, key = { _, s -> s.id }) { i, s -> CardItem(s, s.title, s.artist, 150.dp) { Ui.play(list, i) } }
    }
}

/* ---------------- biblioteca ---------------- */

/** Todas las canciones del teléfono y las descargas, en una sola lista. */
@Composable
fun LibraryScreen(nav: Nav) {
    val songs = Ui.songs
    val q = libraryQuery.trim()
    val list = remember(songs, Ui.sortBy, Ui.ascending, q) { Ui.sorted(if (q.isEmpty()) songs else songs.filter { Library.matches(it, q) }) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item(key = "titulo") {
            LargeTitle("Biblioteca") {
                SortMenu()
                IconButton(onClick = { scope.launch { rescan(ctx) } }) { Icon(Icons.Rounded.Refresh, "Volver a buscar canciones", tint = Accent) }
            }
        }
        item(key = "buscar") { SearchField(libraryQuery, "Buscar en tu biblioteca", { libraryQuery = it }) }
        item(key = "botones") { PlayShuffle(list) }
        if (list.isNotEmpty()) item(key = "cuenta") {
            Text("${list.size} canciones · ${Ui.sortBy.label}", color = mu(), fontSize = 13.sp, modifier = Modifier.padding(start = 20.dp, top = 4.dp, bottom = 4.dp))
        }
        else if (Ui.loaded) item(key = "vacio") {
            if (q.isEmpty()) EmptyBox("Tu biblioteca está vacía", "Descarga música desde Buscar o copia archivos a tu teléfono.")
            else EmptyBox("Sin resultados", "Nada en tu biblioteca coincide con “$q”.")
        }
        itemsIndexed(list, key = { _, s -> s.id }) { i, s -> SongRow(s, null, nav) { Ui.play(list, i) } }
    }
}

/* ---------------- buscar ---------------- */

@Composable
fun SearchScreen(nav: Nav) {
    val q = searchQuery.trim()
    val online = OnlineSearch.online
    val offline = OnlineSearch.offline
    val videos = OnlineSearch.videos
    val songs = Ui.songs
    val local = remember(q, songs, offline, videos) {
        if (!offline || q.isEmpty()) emptyList() else songs.filter { (videos || !it.video) && Library.matches(it, q) }
    }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { LargeTitle("Buscar") }
        item {
            SearchField(searchQuery, if (online) "Canciones y artistas" else "Buscar en tu teléfono",
                { searchQuery = it; if (it.isEmpty()) OnlineSearch.clear() },
                if (online) ({ OnlineSearch.search(searchQuery) }) else null)
        }
        item {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("En línea", online) { OnlineSearch.online = !online; if (!online) OnlineSearch.search(searchQuery) }
                Chip("Sin conexión", offline) { OnlineSearch.offline = !offline }
                Chip("Videos", videos) { OnlineSearch.videos = !videos; if (online) OnlineSearch.search(searchQuery) }
            }
        }
        if (!online && !offline) item { EmptyBox("Elige dónde buscar", "Activa “En línea”, “Sin conexión” o ambos.") }
        else if (q.isEmpty()) item {
            EmptyBox("¿Qué quieres escuchar?", if (online) "Escribe y toca la lupa del teclado para buscar en YouTube." else "Los resultados de tu teléfono aparecen mientras escribes.")
        }
        if (offline && q.isNotEmpty()) {
            if (online) item { SectionTitle("En tu teléfono") }
            if (local.isEmpty()) item { Text("Sin coincidencias en tu teléfono.", color = mu(), modifier = Modifier.padding(20.dp)) }
            itemsIndexed(local, key = { _, s -> s.id }) { i, s -> SongRow(s, null, nav, quick = true) { Ui.play(local, i) } }
        }
        if (online && q.isNotEmpty()) {
            if (offline) item { SectionTitle("En línea") }
            onlineResults(nav)
        }
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(text, fontSize = 14.sp) },
        leadingIcon = if (selected) ({ Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }) else null,
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Accent, selectedLabelColor = Color.White, selectedLeadingIconColor = Color.White))
}

/* ---------------- perfil ---------------- */

@Composable
fun ProfileSheet(connect: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val path = savePicture(ctx, uri, "perfil")
            if (path != null) Config.photo.value = path else toast(ctx, "No pude usar esa imagen")
        }
    }
    Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 28.dp).navigationBarsPadding()) {
        SheetHeader("Mi Perfil")
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.clip(CircleShape).clickable { pick.launch("image/*") }) { Avatar(Config.photo.value, Config.name.value, 108.dp) }
            TextButton(onClick = { pick.launch("image/*") }) { Text("Elegir foto", color = Accent) }
        }
        OutlinedTextField(Config.name.value, { Config.name.value = it.take(40) }, label = { Text("Tu nombre") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp))
        Text("Cuenta de YouTube Music", fontWeight = FontWeight.SemiBold, color = mu(), modifier = Modifier.padding(bottom = 6.dp))
        AccountCard(connect)
    }
}
