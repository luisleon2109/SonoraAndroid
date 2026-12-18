@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonora.musica

import android.Manifest
import android.app.Activity
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.collectLatest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

val Accent: Color get() = AccentColors.getOrElse(Config.accent.value) { AccentColors[0] }.second

/** Alto de la barra inferior y el minirreproductor, que flotan sobre las listas. */
val LocalBottomInset = compositionLocalOf { 0.dp }

@Composable fun listPadding() = PaddingValues(bottom = 16.dp + LocalBottomInset.current)

sealed class Scr {
    object Home : Scr()
    object Library : Scr()
    object Playlists : Scr()
    object Search : Scr()
    object Albums : Scr()
    object Artists : Scr()
    object Downloaded : Scr()
    object Folders : Scr()
    object Settings : Scr()
    object Rename : Scr()
    object Import : Scr()
    object Login : Scr()
    data class SmartD(val smart: Smart) : Scr()
    data class PlaylistD(val id: Long) : Scr()
    data class FolderD(val path: String) : Scr()
    data class AlbumD(val id: Long) : Scr()
    data class ArtistD(val name: String) : Scr()
}

class Nav(val open: (Scr) -> Unit, val back: () -> Unit, val sheet: (String) -> Unit, val label: String, val tab: (Int) -> Unit = {})

/** Borrados que deben terminar aunque el menú desaparezca. */
private val io = MainScope()

/* ---------------- utilidades ---------------- */

fun fmt(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }
fun initials(s: String) = s.trim().split(Regex("\\s+")).take(2).mapNotNull { it.firstOrNull()?.uppercase() }.joinToString("").ifEmpty { "♪" }
fun gradFor(s: String): Brush { val h = (abs(s.hashCode()) % 360).toFloat(); return Brush.linearGradient(listOf(Color.hsl(h, .8f, .55f), Color.hsl((h + 60f) % 360f, .7f, .35f))) }
fun darken(c: Color, k: Float) = Color(c.red * k, c.green * k, c.blue * k, 1f)
fun toast(ctx: Context, m: String) = Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()
fun sub(s: Song) = listOf(s.artist.ifBlank { "Sin artista" }, s.album).filter { it.isNotBlank() }.joinToString(" · ")

@Composable fun mu() = MaterialTheme.colorScheme.onSurfaceVariant
@Composable fun line() = MaterialTheme.colorScheme.outlineVariant

@Composable
fun rememberPosition(): State<Long> = produceState(0L, Ui.controller, Ui.isPlaying, Ui.currentId) {
    while (true) {
        value = Ui.controller?.currentPosition ?: 0L
        delay(if (Ui.isPlaying) 400 else 1000)
    }
}

/* ---------------- app ---------------- */

@Composable
fun SonoraApp() {
    val dark = when (Ui.theme) { "light" -> false; "dark", "amoled" -> true; else -> isSystemInDarkTheme() }
    val scheme = if (dark) {
        val (back, card) = when (Ui.theme) {
            "dark" -> Color(0xFF121214) to Color(0xFF232326)
            "amoled" -> Color.Black to Color(0xFF121214)
            else -> Color.Black to Color(0xFF1C1C1E)
        }
        darkColorScheme(
            primary = Accent, background = back, surface = back, surfaceVariant = card,
            onBackground = Color.White, onSurface = Color.White, onSurfaceVariant = Color(0xFF98989F),
            outlineVariant = Color(0xFF2C2C2E), surfaceContainerLow = card
        )
    } else lightColorScheme(
        primary = Accent, background = Color.White, surface = Color.White, surfaceVariant = Color(0xFFF2F2F7),
        onSurfaceVariant = Color(0xFF8A8A8E), outlineVariant = Color(0xFFD8D8DC), surfaceContainerLow = Color(0xFFF2F2F7)
    )
    val view = LocalView.current
    SideEffect {
        (view.context as? Activity)?.window?.let {
            val bars = WindowCompat.getInsetsController(it, view)
            bars.isAppearanceLightStatusBars = !dark
            bars.isAppearanceLightNavigationBars = !dark
        }
    }
    var splash by rememberSaveable { mutableStateOf(!Ui.splashDone) }
    MaterialTheme(colorScheme = scheme) {
        LibraryData()
        Box(Modifier.fillMaxSize()) {
            // la app se arma después del primer cuadro de la bienvenida, para no retrasarlo
            var ready by remember { mutableStateOf(!splash) }
            LaunchedEffect(Unit) { withFrameNanos {}; ready = true }
            if (ready) Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) { Gate() }
            AnimatedVisibility(splash, enter = EnterTransition.None, exit = fadeOut(tween(150))) {
                SonoraSplashScreen { splash = false; Ui.splashDone = true }
            }
        }
    }
}

/** Mantiene al día descargas, playlists y marcadores. */
@Composable
private fun LibraryData() {
    val ctx = LocalContext.current.applicationContext
    LaunchedEffect(Unit) { Downloads.songs(ctx).collect { Ui.downloads = it } }
    LaunchedEffect(Unit) { Downloads.jobs(ctx).collect { Ui.jobs = it } }
    LaunchedEffect(Unit) { SonoraDb.get(ctx).library().playlists().collect { Ui.playlists = it } }
    LaunchedEffect(Unit) { SonoraDb.get(ctx).library().items().collect { Ui.playlistItems = it } }
    LaunchedEffect(Unit) { SonoraDb.get(ctx).library().bookmarks().collect { Ui.bookmarks = it } }
    LaunchedEffect(Unit) { SonoraDb.get(ctx).library().favorites().collect { Ui.favorites = it } }
    LaunchedEffect(Unit) { SonoraDb.get(ctx).library().plays().collect { Ui.plays = it } }
    // cualquier cambio en la música del teléfono actualiza la lista al momento
    DisposableEffect(Unit) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = Library.changed()
        }
        ctx.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
        ctx.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        onDispose { ctx.contentResolver.unregisterContentObserver(observer) }
    }
}

/** "Volver a buscar canciones": registra archivos nuevos y relee MediaStore. */
suspend fun rescan(ctx: Context) {
    toast(ctx, "Buscando canciones…")
    Library.scanNewFiles(ctx)
    Art.forgetMissing()
    Ui.device = Library.load(ctx)
    Library.changed()
    toast(ctx, "${Ui.device.size} canciones encontradas")
}

@Composable
fun Gate() {
    val ctx = LocalContext.current
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(has(perm)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = has(perm)
        Library.changed()
    }
    // se piden después de la bienvenida, para que no tapen la animación
    LaunchedEffect(Ui.splashDone) {
        if (!Ui.splashDone) return@LaunchedEffect
        val missing = buildList {
            add(perm)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.filterNot { has(it) }
        if (!granted || (Build.VERSION.SDK_INT <= 28 && missing.isNotEmpty())) launcher.launch(missing.toTypedArray())
    }
    LaunchedEffect(granted) {
        if (granted) Library.changes.collectLatest {
            if (it > 0) delay(500) // agrupa las ráfagas de cambios
            Ui.device = Library.load(ctx)
            Ui.loaded = true
        }
    }
    if (granted) MainScaffold() else Column(
        Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(96.dp).clip(RoundedCornerShape(22.dp)).background(Brush.linearGradient(listOf(Accent, Color(0xFF8A5CFF)))), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.MusicNote, null, tint = Color.White, modifier = Modifier.size(56.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text("Bienvenido a Sonora", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(8.dp))
        Text("Para mostrar tus canciones, Sonora necesita permiso para leer la música de tu teléfono.", textAlign = TextAlign.Center, color = mu())
        Spacer(Modifier.height(24.dp))
        Button(onClick = { if (has(perm)) granted = true else launcher.launch(arrayOf(perm)) }, colors = ButtonDefaults.buttonColors(containerColor = Accent), modifier = Modifier.fillMaxWidth().height(50.dp)) {
            Text("Permitir acceso a mi música", fontWeight = FontWeight.SemiBold)
        }
        TextButton(onClick = {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)))
        }) { Text("Abrir ajustes del teléfono", color = Accent) }
    }
}

@Composable
fun MainScaffold() {
    val labels = listOf("Inicio", "Biblioteca", "Mis Listas", "Buscar")
    var tab by remember { mutableIntStateOf(0) }
    val stacks = remember { listOf(Scr.Home, Scr.Library, Scr.Playlists, Scr.Search).map { mutableStateListOf<Scr>(it) } }
    var npOpen by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var overlay by remember { mutableStateOf<String?>(null) }
    val stack = stacks[tab]
    val nav = Nav(
        open = { npOpen = false; sheet = null; stack.add(it) },
        back = { if (stack.size > 1) stack.removeAt(stack.lastIndex) },
        sheet = { sheet = it },
        label = if (stack.size > 2) "Atrás" else labels[tab],
        tab = { npOpen = false; sheet = null; tab = it }
    )

    BackHandler(enabled = sheet != null || npOpen || stack.size > 1) {
        when {
            sheet != null -> sheet = null
            npOpen -> npOpen = false
            else -> stack.removeAt(stack.lastIndex)
        }
    }

    val ctx = LocalContext.current
    val error = Ui.error
    LaunchedEffect(error) {
        if (error == null) return@LaunchedEffect
        delay(1500) // el servicio reintenta solo; solo avisa si no se recuperó
        if (Ui.controller?.playerError != null) toast(ctx, "No se pudo reproducir. Revisa tu conexión.")
    }
    LaunchedEffect(Ui.carRequested) {
        if (Ui.carRequested) { overlay = "car"; Ui.carRequested = false }
    }
    LaunchedEffect(Ui.controller, Ui.loaded) { if (Ui.loaded) Ui.restoreLast(ctx) }
    LaunchedEffect(Ui.pendingPlay, Ui.controller, Ui.loaded) {
        val ref = Ui.pendingPlay ?: return@LaunchedEffect
        if (!Ui.loaded || Ui.controller == null) return@LaunchedEffect
        Ui.pendingPlay = null
        ref.resolve(Ui.songs)?.let { if (it.online) Radio.start(it) else Ui.play(listOf(it)) }
    }
    // guarda en qué punto va la canción, por si el sistema cierra la app
    LaunchedEffect(Ui.isPlaying) { while (Ui.isPlaying) { delay(5000); Ui.savePosition() } }
    CoverPicker()
    DownloadDialog()
    DeleteDialog()
    AddToPlaylistDialog()

    var bottom by remember { mutableIntStateOf(0) }
    val inset = with(androidx.compose.ui.platform.LocalDensity.current) { bottom.toDp() }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalBottomInset provides inset) { ScreenHost(stack.last(), nav) }
        Column(Modifier.align(Alignment.BottomCenter).onSizeChanged { bottom = it.height }) {
            MiniPlayer { npOpen = true }
            BottomBar(tab, labels) { i -> if (i == tab) { while (stack.size > 1) stack.removeAt(stack.lastIndex) } else tab = i }
        }
        AnimatedVisibility(npOpen, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            NowPlaying(onClose = { npOpen = false }, nav = nav, overlay = { overlay = it })
        }
        when (overlay) {
            "karaoke" -> Karaoke { overlay = null }
            "car" -> CarMode { overlay = null }
        }
    }

    if (sheet != null) {
        ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = MaterialTheme.colorScheme.background) {
            when (sheet) {
                "timer" -> TimerSheet { sheet = null }
                "eq" -> EqSheet()
                "queue" -> QueueSheet()
                "speed" -> SpeedSheet()
                "bookmarks" -> BookmarksSheet()
                "tools" -> ToolsSheet(nav, { sheet = it }, { overlay = it }) { sheet = null }
                "profile" -> ProfileSheet { sheet = null; stacks[tab].add(Scr.Login) }
            }
        }
    }
}

@Composable
fun ScreenHost(scr: Scr, nav: Nav) {
    val songs = Ui.songs
    when (scr) {
        Scr.Home -> HomeScreen(nav)
        Scr.Library -> LibraryScreen(nav)
        Scr.Search -> SearchScreen(nav)
        Scr.Playlists -> PlaylistsScreen(nav)
        is Scr.SmartD -> SmartScreen(scr.smart, nav)
        is Scr.PlaylistD -> PlaylistScreen(scr.id, nav)
        Scr.Folders -> FoldersScreen(nav)
        is Scr.FolderD -> SongListScreen(Folder(scr.path, emptyList()).name, remember(songs, scr.path, Ui.sortBy, Ui.ascending) { Ui.sorted(songs.filter { it.folder == scr.path }) }, nav)
        Scr.Albums -> AlbumsScreen(nav)
        Scr.Artists -> ArtistsScreen(nav)
        Scr.Downloaded -> DownloadsScreen(nav)
        Scr.Settings -> SettingsScreen(nav)
        Scr.Rename -> RenameScreen(nav)
        Scr.Import -> ImportScreen(nav)
        Scr.Login -> LoginScreen(nav)
        is Scr.AlbumD -> AlbumScreen(scr.id, nav)
        is Scr.ArtistD -> ArtistScreen(scr.name, nav)
    }
}

/* ---------------- piezas comunes ---------------- */

@Composable
fun Cover(s: Song?, modifier: Modifier, corner: Dp = 6.dp, label: String? = null, circle: Boolean = false, smart: Boolean = true) {
    val ctx = LocalContext.current
    val shape = if (circle) CircleShape else RoundedCornerShape(corner)
    val bmp by produceState(s?.let { Art.peek(it) }, s?.albumId, Art.version) { value = s?.let { Art.load(ctx, it) } }
    val name = label ?: s?.let { it.album.ifBlank { it.title } } ?: "♪"
    BoxWithConstraints(modifier.clip(shape).background(gradFor(name)), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) Text(initials(name), color = Color.White.copy(alpha = .92f), fontWeight = FontWeight.ExtraBold, fontSize = (maxWidth.value * .3f).sp)
        else {
            val ratio = b.width.toFloat() / b.height
            // cuadrada o casi: llena el recuadro. Rectangular (miniaturas 16:9): se ve completa sobre un fondo suave de sí misma
            if (!smart || circle || ratio in 0.85f..1.15f) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else {
                val soft = remember(b) { softBackdrop(b) }
                Image(soft, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium)
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .18f)))
                Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        }
    }
}

/** Versión diminuta del centro de la imagen: al estirarla queda como un desenfoque, sin costo al desplazarse. */
private fun softBackdrop(b: Bitmap): ImageBitmap {
    val side = minOf(b.width, b.height)
    val square = Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
    return Bitmap.createScaledBitmap(square, 12, 12, true).asImageBitmap()
}

@Composable
fun LargeTitle(text: String, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        action?.invoke()
    }
}

@Composable
fun BackRow(nav: Nav) {
    Row(Modifier.padding(start = 4.dp, top = 4.dp).height(44.dp).clip(RoundedCornerShape(10.dp)).clickable { nav.back() }.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.ChevronLeft, null, tint = Accent, modifier = Modifier.size(34.dp))
        Text(nav.label, color = Accent, fontSize = 17.sp)
    }
}

@Composable
fun SectionTitle(t: String, more: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(t, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (more != null) TextButton(onClick = more) { Text("Ver todo", color = Accent, fontSize = 16.sp) }
    }
}

@Composable
fun PlayShuffle(list: List<Song>) {
    if (list.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Pill("Reproducir", Icons.Rounded.PlayArrow, Modifier.weight(1f)) { Ui.play(list, 0, false) }
        Pill("Aleatoria", Icons.Rounded.Shuffle, Modifier.weight(1f)) { Ui.playShuffled(list) }
    }
}

@Composable
fun Pill(t: String, ic: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.height(48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(ic, null, tint = Accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(6.dp))
        Text(t, color = Accent, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable
fun SongRow(s: Song, number: Int?, nav: Nav, quick: Boolean = false, onClick: () -> Unit) {
    val on = Ui.currentId == s.id
    Column {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp, end = 4.dp).height(62.dp), verticalAlignment = Alignment.CenterVertically) {
            if (number != null) Text("$number", color = if (on) Accent else mu(), modifier = Modifier.width(26.dp), textAlign = TextAlign.Center)
            else Cover(s, Modifier.size(48.dp), 5.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp, color = if (on) Accent else MaterialTheme.colorScheme.onBackground)
                Text(if (number != null) s.artist.ifBlank { "Sin artista" } else sub(s), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = mu())
            }
            if (quick) {
                    SmallButton(Icons.AutoMirrored.Rounded.PlaylistAdd, "Agregar a playlist", mu()) { Ui.askPlaylist = s }
                    FavoriteButton(s)
                } else if (Ui.isFav(s)) Icon(Icons.Rounded.Favorite, "Favorita", tint = Accent, modifier = Modifier.size(14.dp))
            if (s.video) Icon(Icons.Rounded.Videocam, "Video", tint = mu(), modifier = Modifier.padding(start = 6.dp).size(16.dp))
            if (number != null) Text(fmt(s.duration), color = mu(), fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp))
            SongMenu(s, nav, MaterialTheme.colorScheme.onBackground)
        }
        HorizontalDivider(Modifier.padding(start = if (number != null) 58.dp else 80.dp), thickness = 0.5.dp, color = line())
    }
}

@Composable
fun FavoriteButton(s: Song) {
    val ctx = LocalContext.current
    val on = Ui.isFav(s)
    SmallButton(if (on) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (on) "Quitar de favoritas" else "Favorita", if (on) Accent else mu()) { Ui.toggleFav(ctx, s) }
}

@Composable
fun SongMenu(s: Song, nav: Nav, tint: Color) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreHoriz, "Más opciones", tint = tint) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Reproducir a continuación") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, null) },
                onClick = { Ui.playNext(s); open = false; toast(ctx, "Sonará a continuación") })
            DropdownMenuItem(text = { Text("Reproducir después") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) },
                onClick = { Ui.enqueue(s); open = false; toast(ctx, "Añadida a la cola") })
            DropdownMenuItem(text = { Text("Agregar a playlist") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) },
                onClick = { open = false; Ui.askPlaylist = s })
            val fav = Ui.isFav(s)
            DropdownMenuItem(text = { Text(if (fav) "Quitar de Favoritas" else "Añadir a Favoritas") }, leadingIcon = { Icon(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null) },
                onClick = { Ui.toggleFav(ctx, s); open = false })
            if (s.artist.isNotBlank() && !s.online) DropdownMenuItem(text = { Text("Ir al artista") }, leadingIcon = { Icon(Icons.Rounded.Person, null) },
                onClick = { open = false; nav.open(Scr.ArtistD(s.artist)) })
            if (s.online) DropdownMenuItem(text = { Text("Descargar") }, leadingIcon = { Icon(Icons.Rounded.Download, null) },
                onClick = { open = false; Ui.askDownload = s })
            DeviceItems(s) { open = false }
            DropdownMenuItem(text = { Text("Compartir") }, leadingIcon = { Icon(Icons.Rounded.Share, null) },
                onClick = { open = false; share(ctx, s) })
            DropdownMenuItem(text = { Text(if (Art.hasArt(s)) "Cambiar carátula" else "Poner carátula") }, leadingIcon = { Icon(Icons.Rounded.Image, null) },
                onClick = { open = false; Ui.askCover = s })
            if (s.remoteId == null && !s.video) DropdownMenuItem(text = { Text("Ir al álbum") }, leadingIcon = { Icon(Icons.Rounded.Album, null) },
                onClick = { open = false; nav.open(Scr.AlbumD(s.albumId)) })
        }
    }
}

@Composable
fun CardItem(s: Song, title: String, subtitle: String, width: Dp?, circle: Boolean = false, label: String? = null, onClick: () -> Unit) {
    val m = if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()
    Column(m.clickable(onClick = onClick), horizontalAlignment = if (circle) Alignment.CenterHorizontally else Alignment.Start) {
        Cover(s, Modifier.fillMaxWidth().aspectRatio(1f), 8.dp, label, circle)
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        if (subtitle.isNotBlank()) Text(subtitle, fontSize = 13.sp, color = mu(), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun EmptyBox(title: String, text: String) {
    Column(Modifier.fillMaxWidth().padding(20.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(text, color = mu(), textAlign = TextAlign.Center)
    }
}

/* ---------------- pantallas ---------------- */

@Composable
fun SortMenu() {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, "Ordenar por", tint = Accent) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            Text("Ordenar por", color = mu(), fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            SortBy.entries.forEach { by ->
                DropdownMenuItem(text = { Text(by.label) },
                    trailingIcon = { if (Ui.sortBy == by) Icon(Icons.Rounded.Check, null, tint = Accent) },
                    onClick = { Ui.setSort(ctx, by, by.ascendingByDefault); open = false })
            }
            HorizontalDivider()
            listOf(true to "Ascendente", false to "Descendente").forEach { (asc, label) ->
                DropdownMenuItem(text = { Text(label) },
                    trailingIcon = { if (Ui.ascending == asc) Icon(Icons.Rounded.Check, null, tint = Accent) },
                    onClick = { Ui.setSort(ctx, Ui.sortBy, asc); open = false })
            }
        }
    }
}

@Composable
fun SearchField(value: String, hint: String, onChange: (String) -> Unit, onSearch: (() -> Unit)? = null) {
    val keyboard = LocalSoftwareKeyboardController.current
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = true,
        textStyle = TextStyle(color = MaterialTheme.colorScheme.onBackground, fontSize = 17.sp),
        cursorBrush = SolidColor(Accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onSearch?.invoke() }),
        decorationBox = { inner ->
            Row(Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(42.dp).clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, "Buscar", tint = mu(), modifier = Modifier.clickable(enabled = onSearch != null) { keyboard?.hide(); onSearch?.invoke() })
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(hint, color = mu(), fontSize = 17.sp)
                    inner()
                }
                if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Rounded.Cancel, "Borrar", tint = mu()) }
            }
        }
    )
}

@Composable
fun SongListScreen(title: String, list: List<Song>, nav: Nav) {
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item { LargeTitle(title) }
        item { PlayShuffle(list) }
        if (list.isEmpty()) item { EmptyBox("Nada por aquí", "No hay canciones.") }
        itemsIndexed(list, key = { _, s -> s.id }) { i, s -> SongRow(s, null, nav) { Ui.play(list, i) } }
    }
}

@Composable
fun AlbumsScreen(nav: Nav) {
    val all = Ui.songs
    val albums by produceState(emptyList<Album>(), all) { value = withContext(Dispatchers.Default) { Library.albums(all) } }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item { LargeTitle("Álbumes") }
        items(albums.chunked(2), key = { it.first().id }) { pair ->
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { a -> Box(Modifier.weight(1f)) { CardItem(a.cover, a.name, a.artist, null, label = a.name) { nav.open(Scr.AlbumD(a.id)) } } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun ArtistsScreen(nav: Nav) {
    val all = Ui.songs
    val artists by produceState(emptyList<Artist>(), all) { value = withContext(Dispatchers.Default) { Library.artists(all) } }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item { LargeTitle("Artistas") }
        items(artists, key = { it.name }) { a ->
            Column {
                Row(Modifier.fillMaxWidth().clickable { nav.open(Scr.ArtistD(a.name)) }.padding(horizontal = 20.dp).height(72.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(a.cover, Modifier.size(56.dp), circle = true, label = a.name)
                    Spacer(Modifier.width(14.dp))
                    Text(a.name, fontSize = 17.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Rounded.ChevronRight, null, tint = mu())
                }
                HorizontalDivider(Modifier.padding(start = 90.dp), thickness = 0.5.dp, color = line())
            }
        }
    }
}

@Composable
fun AlbumScreen(id: Long, nav: Nav) {
    val a = remember(Ui.songs, id) { Library.albums(Ui.songs).firstOrNull { it.id == id } }
    if (a == null) { LaunchedEffect(Unit) { nav.back() }; return }
    val mins = (a.songs.sumOf { it.duration } / 60000).coerceAtLeast(1)
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(a.cover, Modifier.size(250.dp).shadow(16.dp, RoundedCornerShape(10.dp)), 10.dp, a.name)
                Spacer(Modifier.height(16.dp))
                Text(a.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                if (a.artist.isNotBlank()) Text(a.artist, color = Accent, fontSize = 20.sp, modifier = Modifier.clickable { nav.open(Scr.ArtistD(a.artist)) })
                val info = listOfNotNull(if (a.year > 0) "${a.year}" else null, "${a.songs.size} canciones, $mins min").joinToString(" · ")
                Text(info, color = mu(), fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            }
        }
        item { PlayShuffle(a.songs) }
        itemsIndexed(a.songs, key = { _, s -> s.id }) { i, s -> SongRow(s, if (s.track > 0) s.track else i + 1, nav) { Ui.play(a.songs, i) } }
    }
}

@Composable
fun ArtistScreen(name: String, nav: Nav) {
    val songs = remember(Ui.songs, name) { Ui.songs.filter { it.artist == name } }
    val albums = remember(songs) { Library.albums(songs) }
    if (songs.isEmpty()) { LaunchedEffect(Unit) { nav.back() }; return }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(songs.first(), Modifier.size(200.dp), circle = true, label = name)
                Spacer(Modifier.height(14.dp))
                Text(name, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 20.dp))
                Text("${songs.size} canciones", color = mu(), fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            }
        }
        item { PlayShuffle(songs) }
        if (albums.size > 1 || (albums.size == 1 && albums[0].songs.size != songs.size)) {
            item { SectionTitle("Álbumes") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(albums, key = { it.id }) { a -> CardItem(a.cover, a.name, if (a.year > 0) "${a.year}" else "", 150.dp, label = a.name) { nav.open(Scr.AlbumD(a.id)) } }
                }
            }
        }
        item { SectionTitle("Canciones") }
        itemsIndexed(songs, key = { _, s -> s.id }) { i, s -> SongRow(s, null, nav) { Ui.play(songs, i) } }
    }
}

/* ---------------- reproductor ---------------- */

@Composable
fun MiniPlayer(onOpen: () -> Unit) {
    val s = Ui.current() ?: return
    val pos by rememberPosition()
    val frac = if (Ui.duration > 0) (pos.toFloat() / Ui.duration).coerceIn(0f, 1f) else 0f
    val scope = rememberCoroutineScope()
    val shift = remember { Animatable(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    Box(Modifier.padding(horizontal = 8.dp, vertical = 6.dp).fillMaxWidth().height(62.dp).shadow(8.dp, RoundedCornerShape(14.dp))
        .clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant).onSizeChanged { width = it.width.toFloat() }
        .clickable(onClick = onOpen)
        // izquierda: siguiente · derecha: anterior. El toque normal sigue abriendo el reproductor
        .pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragEnd = {
                    val go = shift.value
                    scope.launch {
                        if (kotlin.math.abs(go) > width * .25f) {
                            val dir = if (go < 0) -1f else 1f
                            shift.animateTo(dir * width, tween(120))
                            if (dir < 0) Ui.next() else Ui.previousSong()
                            shift.snapTo(-dir * width * .5f)
                        }
                        shift.animateTo(0f, tween(180))
                    }
                },
                onDragCancel = { scope.launch { shift.animateTo(0f, tween(150)) } }
            ) { change, dx -> change.consume(); scope.launch { shift.snapTo(shift.value + dx) } }
        }) {
        Row(Modifier.fillMaxSize().graphicsLayer {
            translationX = shift.value
            alpha = (1f - kotlin.math.abs(shift.value) / width * 1.4f).coerceIn(0f, 1f)
        }.padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(s, Modifier.size(46.dp), 7.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(s.artist.ifBlank { "Sin artista" }, fontSize = 13.sp, color = mu(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (Sleep.active) Icon(Icons.Rounded.Bedtime, "Temporizador activo", tint = Accent, modifier = Modifier.size(16.dp))
            if (Ui.buffering) CircularProgressIndicator(Modifier.size(18.dp), color = Accent, strokeWidth = 2.dp)
            IconButton(onClick = { Ui.toggle() }) { Icon(if (Ui.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Reproducir o pausar", modifier = Modifier.size(30.dp)) }
            IconButton(onClick = { Ui.next() }) { Icon(Icons.Rounded.FastForward, "Siguiente", modifier = Modifier.size(28.dp)) }
        }
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(frac).height(2.dp).background(Accent))
    }
}

@Composable
fun BottomBar(tab: Int, labels: List<String>, onTab: (Int) -> Unit) {
    val icons = listOf(Icons.Rounded.Home, Icons.Rounded.LibraryMusic, Icons.AutoMirrored.Rounded.QueueMusic, Icons.Rounded.Search)
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background.copy(alpha = if (Config.glass.value) .94f else 1f))) {
        HorizontalDivider(thickness = 0.5.dp, color = line())
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(56.dp)) {
            labels.forEachIndexed { i, l ->
                val c = if (i == tab) Accent else mu()
                Column(Modifier.weight(1f).fillMaxHeight().clickable { onTab(i) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(icons[i], null, tint = c)
                    Text(l, fontSize = 11.sp, color = c, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
fun ThinSlider(value: Float, onChange: (Float) -> Unit, onDone: (Float) -> Unit, modifier: Modifier = Modifier) {
    var w by remember { mutableIntStateOf(1) }
    var last by remember { mutableFloatStateOf(value) }
    val ch by rememberUpdatedState(onChange)
    val dn by rememberUpdatedState(onDone)
    Box(modifier.fillMaxWidth().height(30.dp).onSizeChanged { w = it.width.coerceAtLeast(1) }
        .pointerInput(Unit) { detectTapGestures { o -> val f = (o.x / w).coerceIn(0f, 1f); ch(f); dn(f) } }
        .pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragStart = { o -> last = (o.x / w).coerceIn(0f, 1f); ch(last) },
                onDragEnd = { dn(last) },
                onDragCancel = { dn(last) }
            ) { change, _ -> last = (change.position.x / w).coerceIn(0f, 1f); ch(last) }
        }, contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = .24f))) {
            Box(Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).fillMaxHeight().background(Color.White.copy(alpha = .82f)))
        }
    }
}

@Composable
fun NowPlaying(onClose: () -> Unit, nav: Nav, overlay: (String) -> Unit) {
    val ctx = LocalContext.current
    val s = Ui.current()
    if (s == null) { LaunchedEffect(Unit) { onClose() }; return }
    val bmp by produceState(Art.peek(s, true), s.albumId, Art.version) { value = Art.load(ctx, s, big = true) }
    val base by produceState(Color(0xFF3A3A3C), bmp, s.albumId) {
        val b = bmp
        value = if (b != null) withContext(Dispatchers.Default) { Color(Palette.from(b).generate().getDominantColor(0xFF3A3A3C.toInt())) }
        else Color.hsl((abs(s.album.ifBlank { s.title }.hashCode()) % 360).toFloat(), .45f, .34f)
    }
    val bg by animateColorAsState(darken(base, .62f), label = "fondo")
    var drag by remember { mutableFloatStateOf(0f) }
    val white = Color.White
    val view = LocalView.current
    val hideStatus = Config.hideStatusBar.value
    DisposableEffect(hideStatus) {
        val bars = (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        if (hideStatus) bars?.hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        onDispose { if (hideStatus) bars?.show(androidx.core.view.WindowInsetsCompat.Type.statusBars()) }
    }

    Box(Modifier.fillMaxSize().offset { IntOffset(0, drag.roundToInt()) }
        .background(Brush.verticalGradient(listOf(bg, darken(bg, .4f))))
        .pointerInput(Unit) {
            detectVerticalDragGestures(onDragEnd = { if (drag > 280f) onClose(); drag = 0f }, onDragCancel = { drag = 0f }) { _, d -> drag = (drag + d).coerceAtLeast(0f) }
        }) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 26.dp)) {
            Box(Modifier.fillMaxWidth().height(34.dp).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                Box(Modifier.size(40.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(white.copy(alpha = .45f)))
            }
            if (s.hasVideo) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { AudioVideoSwitch() }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                val side = min(maxWidth.value, maxHeight.value).dp
                val scale by animateFloatAsState(if (Ui.isPlaying) 1f else .8f, spring(dampingRatio = .6f), label = "portada")
                if (s.hasVideo && Ui.videoMode) VideoSurface(Modifier.fillMaxSize())
                else Cover(s, Modifier.size(side).graphicsLayer { scaleX = scale; scaleY = scale }.shadow(24.dp, RoundedCornerShape(12.dp)), 12.dp)
            }
            if (Config.lyricsUnderCover.value && !(s.hasVideo && Ui.videoMode)) LyricLine(s)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.title, color = white, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.artist.ifBlank { "Sin artista" }, color = white.copy(alpha = .62f), fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val fav = Ui.isFav(s)
                Box(Modifier.padding(end = 8.dp).size(38.dp).clip(CircleShape).background(white.copy(alpha = .16f)).clickable { Ui.toggleFav(ctx, s) }, contentAlignment = Alignment.Center) {
                    Icon(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Favorita", tint = white, modifier = Modifier.size(20.dp))
                }
                Box(Modifier.size(38.dp).clip(CircleShape).background(white.copy(alpha = .16f)).clickable { nav.sheet("tools") }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.MoreVert, "Más opciones", tint = white, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.height(18.dp))
            val pos by rememberPosition()
            var dragging by remember { mutableStateOf<Float?>(null) }
            val dur = Ui.duration.takeIf { it > 0 } ?: s.duration
            val shown = dragging?.let { (it * dur).toLong() } ?: pos
            ThinSlider(if (dur > 0) shown.toFloat() / dur else 0f, onChange = { dragging = it }, onDone = { Ui.controller?.seekTo((it * dur).toLong()); dragging = null })
            Row(Modifier.fillMaxWidth()) {
                Text(fmt(shown), color = white.copy(alpha = .55f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("-" + fmt(dur - shown), color = white.copy(alpha = .55f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Transport()
            VolumeRow()
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp), horizontalArrangement = Arrangement.SpaceAround) {
                BottomBtn(Icons.Rounded.Mic, "Karaoke y letra", false) { overlay("karaoke") }
                if (s.online) BottomBtn(Icons.Rounded.Download, "Descargar", false) { Ui.askDownload = s }
                BottomBtn(Icons.AutoMirrored.Rounded.QueueMusic, "Cola de reproducción", false) { nav.sheet("queue") }
            }
        }
    }
}

@Composable
fun VolumeRow() {
    val ctx = LocalContext.current
    val am = remember { ctx.getSystemService(AudioManager::class.java) }
    val max = remember { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var vol by remember { mutableFloatStateOf(am.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()) }
    var touching by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) { delay(700); if (!touching) vol = am.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat() }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Rounded.VolumeMute, null, tint = Color.White.copy(alpha = .6f), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        ThinSlider(vol, onChange = { touching = true; vol = it; am.setStreamVolume(AudioManager.STREAM_MUSIC, (it * max).roundToInt(), 0) },
            onDone = { touching = false }, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(10.dp))
        Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = Color.White.copy(alpha = .6f), modifier = Modifier.size(22.dp))
    }
}

@Composable
fun BottomBtn(ic: ImageVector, desc: String, on: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(56.dp, 44.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Color.White.copy(alpha = .18f) else Color.Transparent).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(ic, desc, tint = if (on) Color.White else Color.White.copy(alpha = .65f), modifier = Modifier.size(26.dp))
    }
}

/* ---------------- hojas ---------------- */

@Composable
fun SheetHeader(t: String) { Text(t, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 14.dp)) }

@Composable
fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant), content = content)
}

@Composable
fun GroupRow(t: String, color: Color = Color.Unspecified, trailing: String? = null, last: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).height(50.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(t, fontSize = 17.sp, color = color, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, color = Accent, fontWeight = FontWeight.SemiBold)
    }
    if (!last) HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = line())
}

@Composable
fun SwitchRow(t: String, v: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(t, fontSize = 17.sp, modifier = Modifier.weight(1f))
        Switch(v, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Color(0xFF34C759), checkedThumbColor = Color.White, checkedBorderColor = Color.Transparent))
    }
}

@Composable
fun TimerSheet(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var left by remember { mutableLongStateOf(Sleep.remainingMs()) }
    LaunchedEffect(Unit) { while (true) { left = Sleep.remainingMs(); delay(1000) } }
    val opts = listOf(5 to "5 minutos", 10 to "10 minutos", 15 to "15 minutos", 30 to "30 minutos", 45 to "45 minutos", 60 to "1 hora", 90 to "1 hora 30 min", 120 to "2 horas")
    Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
        SheetHeader("Temporizador")
        if (Sleep.active) Text(
            if (Sleep.endOfSong) "La música se detendrá al terminar esta canción." else "La música se detendrá en ${fmt(left)}. El volumen baja suavemente al final.",
            color = mu(), modifier = Modifier.padding(bottom = 12.dp)
        )
        Group {
            opts.forEach { (m, n) -> GroupRow(n) { Sleep.start(m); toast(ctx, "Se apagará en $n"); onDone() } }
            GroupRow("Al terminar la canción", trailing = if (Sleep.endOfSong) "✓" else null, last = true) { Sleep.startEndOfSong(); toast(ctx, "Se apagará al terminar la canción"); onDone() }
        }
        if (Sleep.active) Group { GroupRow("Apagar temporizador", color = Color(0xFFFF3B30), last = true) { Sleep.cancel(); toast(ctx, "Temporizador apagado"); onDone() } }
    }
}

@Composable
fun EqSheet() {
    val ctx = LocalContext.current
    val v = Eq.version
    val e = Eq.eq
    Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
        SheetHeader("Ecualizador")
        if (e == null) {
            Text("El ecualizador se activa cuando empieza a sonar la música. Reproduce una canción y vuelve a abrirlo.", color = mu())
            return@Column
        }
        var on by remember(v) { mutableStateOf(try { e.enabled } catch (_: Throwable) { false }) }
        var preset by remember(v) { mutableIntStateOf(Prefs.p(ctx).getInt("eq_preset", -1)) }
        val levels = remember(v) { mutableStateListOf<Float>().apply { for (b in 0 until e.numberOfBands) add(e.getBandLevel(b.toShort()).toFloat()) } }
        val range = e.bandLevelRange
        val lo = range[0].toFloat()
        val hi = range[1].toFloat()
        Group { SwitchRow("Activar ecualizador", on) { on = it; Eq.setOn(ctx, it) } }
        Text("Estilos", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            items(e.numberOfPresets.toInt()) { i ->
                FilterChip(selected = preset == i, onClick = {
                    if (!on) { on = true; Eq.setOn(ctx, true) }
                    Eq.usePreset(ctx, i); preset = i
                    for (b in 0 until e.numberOfBands) levels[b] = e.getBandLevel(b.toShort()).toFloat()
                }, label = { Text(e.getPresetName(i.toShort())) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Accent, selectedLabelColor = Color.White))
            }
        }
        for (b in 0 until e.numberOfBands) {
            val hz = e.getCenterFreq(b.toShort()) / 1000
            val label = if (hz >= 1000) "${String.format(java.util.Locale.US, "%.1f", hz / 1000f).removeSuffix(".0")} kHz" else "$hz Hz"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 13.sp, color = mu(), modifier = Modifier.width(64.dp))
                Slider(value = levels[b], onValueChange = {
                    if (!on) { on = true; Eq.setOn(ctx, true) }
                    levels[b] = it; preset = -1; Eq.setBand(ctx, b, it.roundToInt())
                }, valueRange = lo..hi, modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent))
                Text("%+.0f dB".format(levels[b] / 100f), fontSize = 13.sp, color = mu(), modifier = Modifier.width(54.dp), textAlign = TextAlign.End)
            }
        }
        val bass = Eq.bass
        if (bass != null && bass.strengthSupported) {
            var bs by remember { mutableFloatStateOf(Prefs.p(ctx).getInt("bass", 0).toFloat()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Graves", fontSize = 13.sp, color = mu(), modifier = Modifier.width(64.dp))
                Slider(value = bs, onValueChange = { bs = it; Eq.setBass(ctx, it.roundToInt()) }, valueRange = 0f..1000f, modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent))
                Text("${(bs / 10).roundToInt()}%", fontSize = 13.sp, color = mu(), modifier = Modifier.width(54.dp), textAlign = TextAlign.End)
            }
        }
        TextButton(onClick = { Eq.reset(ctx); preset = -1 }) { Text("Restablecer", color = Accent) }
    }
}

@Composable
fun Toggle(t: String, ic: ImageVector, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.height(46.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Accent else MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(ic, null, tint = if (on) Color.White else MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(t, color = if (on) Color.White else MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.SemiBold)
    }
}

