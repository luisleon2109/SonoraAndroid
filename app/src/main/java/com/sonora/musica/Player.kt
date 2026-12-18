@file:OptIn(ExperimentalMaterial3Api::class)

package com.sonora.musica

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/* Controles del reproductor, herramientas, cola, velocidad, marcadores, karaoke y modo coche. */

val Coral = Color(0xFFC62376)
val Purple = Color(0xFFA239CA)
val AccentGradient = Brush.linearGradient(listOf(Purple, Coral))

@Composable
private fun ModeButton(icon: ImageVector, desc: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .then(if (on) Modifier.background(AccentGradient) else Modifier.background(Color.White.copy(alpha = .10f)))
            .clickable(onClickLabel = desc, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, desc, tint = if (on) Color.White else Color.White.copy(alpha = .6f), modifier = Modifier.size(24.dp)) }
}

/** Aleatorio · anterior · pausa · siguiente · repetición. */
@Composable
fun Transport() {
    val white = Color.White
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            ModeButton(Icons.Rounded.Shuffle, "Aleatorio", Ui.shuffle) { Ui.toggleShuffle() }
            IconButton(onClick = { Ui.prev() }, Modifier.size(64.dp)) { Icon(Icons.Rounded.FastRewind, "Anterior", tint = white, modifier = Modifier.size(42.dp)) }
            IconButton(onClick = { Ui.toggle() }, Modifier.size(80.dp)) {
                if (Ui.buffering) CircularProgressIndicator(Modifier.size(46.dp), color = white, strokeWidth = 3.dp)
                else Icon(if (Ui.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Reproducir o pausar", tint = white, modifier = Modifier.size(60.dp))
            }
            IconButton(onClick = { Ui.next() }, Modifier.size(64.dp)) { Icon(Icons.Rounded.FastForward, "Siguiente", tint = white, modifier = Modifier.size(42.dp)) }
            ModeButton(
                if (Ui.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                "Modo de repetición", Ui.repeat != Player.REPEAT_MODE_OFF
            ) { Ui.cycleRepeat() }
        }
        Text(repeatLabel() + if (Ui.shuffle) " · Aleatorio" else "", color = white.copy(alpha = .6f), fontSize = 12.sp)
    }
}

fun repeatLabel() = when (Ui.repeat) {
    Player.REPEAT_MODE_ALL -> "Continuo"
    Player.REPEAT_MODE_ONE -> "Repetir una canción"
    else -> "Sin bucle"
}

@Composable
private fun ToolRow(icon: ImageVector, label: String, value: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).height(50.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, fontSize = 17.sp, modifier = Modifier.weight(1f))
        if (value != null) Text(value, color = mu(), fontSize = 14.sp)
    }
}

/** Hoja "⋮" del reproductor: todo lo avanzado, fuera de la pantalla principal. */
@Composable
fun ToolsSheet(nav: Nav, open: (String) -> Unit, overlay: (String) -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    val s = Ui.current() ?: return
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
        Text(s.title, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(s.artist.ifBlank { "Sin artista" }, color = mu(), maxLines = 1, modifier = Modifier.padding(bottom = 12.dp))
        Group {
            ToolRow(Icons.Rounded.Mic, "Karaoke y letra") { close(); overlay("karaoke") }
            ToolRow(Icons.AutoMirrored.Rounded.QueueMusic, "Cola de reproducción") { open("queue") }
            ToolRow(Icons.AutoMirrored.Rounded.PlaylistAdd, "Agregar a playlist") { close(); Ui.askPlaylist = s }
            ToolRow(if (Ui.isFav(s)) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                if (Ui.isFav(s)) "Quitar de Favoritas" else "Añadir a Favoritas") { Ui.toggleFav(ctx, s) }
            val local = localCopy(s)
            if (s.online && local == null) ToolRow(Icons.Rounded.Download, "Descargar") { close(); Ui.askDownload = s }
            if (local != null && local.downloaded && local.mediaId == 0L) ToolRow(Icons.Rounded.SaveAlt, "Guardar en el dispositivo") { close(); saveToDevice(ctx, local) }
            if (local != null) ToolRow(Icons.Rounded.Delete, "Eliminar del teléfono") { close(); Ui.askDelete = local }
            ToolRow(Icons.Rounded.Share, "Compartir") { share(ctx, s); close() }
            ToolRow(Icons.Rounded.Image, if (Art.hasArt(s)) "Cambiar carátula" else "Poner carátula") { close(); Ui.askCover = s }
        }
        Group {
            ToolRow(Icons.Rounded.GraphicEq, "Ecualizador") { open("eq") }
            ToolRow(Icons.Rounded.Speed, "Velocidad y tono", "%.2fx".format(Ui.speed)) { open("speed") }
            ToolRow(Icons.Rounded.Bedtime, "Temporizador de apagado", if (Sleep.active) "Activo" else null) { open("timer") }
            ToolRow(Icons.Rounded.Bookmark, "Marcadores") { open("bookmarks") }
            ToolRow(Icons.Rounded.DirectionsCar, "Modo coche") { close(); overlay("car") }
        }
        if (!s.online && s.artist.isNotBlank()) Group { ToolRow(Icons.Rounded.Person, "Ir al artista") { close(); nav.open(Scr.ArtistD(s.artist)) } }
    }
}

@Composable
fun SpeedSheet() {
    val ctx = LocalContext.current
    Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
        SheetHeader("Velocidad y tono")
        ValueSlider("Velocidad", "%.2fx".format(Ui.speed), Ui.speed, 0.5f..2f) { Ui.setSpeed(ctx, it, Ui.pitch) }
        ValueSlider("Tono", "%.2fx".format(Ui.pitch), Ui.pitch, 0.5f..1.5f) { Ui.setSpeed(ctx, Ui.speed, it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.75f, 1f, 1.25f, 1.5f).forEach { v ->
                FilterChip(selected = Ui.speed == v, onClick = { Ui.setSpeed(ctx, v, Ui.pitch) }, label = { Text("${v}x") },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Accent, selectedLabelColor = Color.White))
            }
        }
        TextButton(onClick = { Ui.setSpeed(ctx, 1f, 1f) }) { Text("Restablecer", color = Accent) }
    }
}

@Composable
private fun ValueSlider(label: String, shown: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row { Text(label, Modifier.weight(1f)); Text(shown, color = Accent, fontWeight = FontWeight.SemiBold) }
    // pasos de 0.05
    Slider(value, { onChange((it * 20).roundToInt() / 20f) }, valueRange = range, colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent))
}

@Composable
fun BookmarksSheet() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { SonoraDb.get(ctx).library() }
    val current = Ui.current()
    Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
        SheetHeader("Marcadores")
        if (current != null) {
            val pos by rememberPosition()
            Group {
                GroupRow("Guardar este momento", trailing = fmt(pos), last = true) {
                    val at = Ui.controller?.currentPosition ?: 0L
                    scope.launch { dao.insert(Bookmark(song = current.ref(), positionMs = at, created = System.currentTimeMillis())) }
                }
            }
        }
        if (Ui.bookmarks.isEmpty()) Text("Guarda un momento de una canción para volver a él cuando quieras.", color = mu())
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            itemsIndexed(Ui.bookmarks, key = { _, b -> b.markId }) { _, b ->
                Row(Modifier.fillMaxWidth().clickable {
                    val song = if (Ui.current()?.title == b.song.title) Ui.current() else b.song.resolve(Ui.songs)
                    if (song != null) Ui.playAt(song, b.positionMs) else toast(ctx, "Esa canción ya no está")
                }.height(58.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(fmt(b.positionMs), color = Accent, fontWeight = FontWeight.Bold, modifier = Modifier.width(58.dp))
                    Column(Modifier.weight(1f)) {
                        Text(b.song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(b.song.artist.ifBlank { "Sin artista" }, color = mu(), fontSize = 13.sp, maxLines = 1)
                    }
                    IconButton(onClick = { scope.launch { dao.deleteBookmark(b.markId) } }) { Icon(Icons.Rounded.Close, "Borrar marcador", tint = mu()) }
                }
            }
        }
    }
}

/** Cola: lo que viene, en orden. Se arrastra desde ≡ para reordenar. */
@Composable
fun QueueSheet() {
    val up = Ui.upcoming
    Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
        SheetHeader("A continuación")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            Toggle("Aleatorio", Icons.Rounded.Shuffle, Ui.shuffle, Modifier.weight(1f)) { Ui.toggleShuffle() }
            Toggle(repeatLabel(), if (Ui.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                Ui.repeat != Player.REPEAT_MODE_OFF, Modifier.weight(1f)) { Ui.cycleRepeat() }
        }
        if (up.isEmpty()) Text("La cola está vacía.", color = mu())
        val past = if (Config.queueHistory.value) Ui.history else emptyList()
        LazyColumn(Modifier.heightIn(max = 520.dp), state = rememberLazyListState(initialFirstVisibleItemIndex = past.size)) {
            itemsIndexed(past, key = { _, e -> e.key }) { _, e ->
                val s = Ui.song(e.id) ?: return@itemsIndexed
                Column(Modifier.fillMaxWidth().clickable { Ui.controller?.seekToDefaultPosition(e.index); Ui.recover(); Ui.controller?.play() }.padding(vertical = 8.dp)) {
                    Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = mu())
                    Text("Ya sonó · " + s.artist.ifBlank { "Sin artista" }, fontSize = 13.sp, color = mu(), maxLines = 1)
                }
            }
            itemsIndexed(up, key = { _, e -> e.key }) { k, e ->
                val s = Ui.song(e.id) ?: return@itemsIndexed
                val entry by rememberUpdatedState(e)
                var drag by remember { mutableFloatStateOf(0f) }
                var dragging by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().zIndex(if (dragging) 1f else 0f).graphicsLayer { translationY = drag }
                    .background(if (dragging) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                    .clickable { Ui.controller?.seekToDefaultPosition(e.index); Ui.recover(); Ui.controller?.play() }.height(60.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Cover(s, Modifier.size(44.dp), 5.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (k == 0) Accent else MaterialTheme.colorScheme.onBackground)
                        Text(s.artist.ifBlank { "Sin artista" }, fontSize = 13.sp, color = mu(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (k == 0) Text("Sonando", color = Accent, fontSize = 13.sp)
                    else {
                        IconButton(onClick = { Ui.controller?.removeMediaItem(e.index) }) { Icon(Icons.Rounded.Close, "Quitar", tint = mu()) }
                        Icon(Icons.Rounded.DragHandle, "Arrastrar para reordenar", tint = mu(), modifier = Modifier.size(40.dp).padding(8.dp)
                            .pointerInput(e.key) {
                                val row = 60.dp.toPx()
                                detectDragGestures(
                                    onDragStart = { dragging = true },
                                    onDragEnd = { dragging = false; drag = 0f },
                                    onDragCancel = { dragging = false; drag = 0f }
                                ) { change, amount ->
                                    change.consume()
                                    drag += amount.y
                                    val here = entry.index
                                    val first = (Ui.upcoming.firstOrNull()?.index ?: 0) + 1
                                    if (drag > row / 2 && here < (Ui.upcoming.lastOrNull()?.index ?: here)) { Ui.moveInQueue(here, here + 1); drag -= row }
                                    else if (drag < -row / 2 && here > first) { Ui.moveInQueue(here, here - 1); drag += row }
                                }
                            })
                    }
                }
            }
        }
        if (Ui.repeat == Player.REPEAT_MODE_ALL && up.isNotEmpty()) Text("Al terminar, la lista vuelve a empezar.", color = mu(), fontSize = 13.sp)
    }
}

/* ---------------- karaoke ---------------- */

private fun lyricsFile(dir: File, s: Song) =
    File(dir, "letras").apply { mkdirs() }.resolve("${(s.remoteId ?: "${s.title}|${s.artist}").hashCode()}.lrc")

class LyricsState(val text: MutableState<String?>, val status: MutableState<String>, val attempt: MutableIntState)

/** La letra de la canción: primero la guardada y, si no, se busca en línea. */
@Composable
fun rememberLyrics(s: Song): LyricsState {
    val ctx = LocalContext.current
    val state = remember(s.id) { LyricsState(mutableStateOf(null), mutableStateOf("Buscando la letra…"), mutableIntStateOf(0)) }
    LaunchedEffect(s.id, state.attempt.intValue) {
        state.status.value = "Buscando la letra…"
        try {
            state.text.value = withContext(Dispatchers.IO) {
                val file = lyricsFile(ctx.filesDir, s)
                if (file.exists()) file.readText()
                else Lyrics.search(s.title, s.artist, s.duration)?.also { file.writeText(it) }
            }
            if (state.text.value == null) state.status.value = "No encontré la letra de esta canción."
        } catch (e: IOException) {
            state.status.value = "Sin conexión. Puedes cargar un archivo .lrc."
        } catch (e: org.json.JSONException) {
            state.status.value = "El servicio de letras respondió algo inesperado."
        }
    }
    return state
}

/** Las dos líneas que suenan, debajo de la carátula. */
@Composable
fun LyricLine(s: Song) {
    val text = rememberLyrics(s).text.value
    val lines = remember(text) { text?.let { Lyrics.parse(it) }.orEmpty() }
    val pos by rememberPosition()
    val now = Lyrics.indexAt(lines, pos + 250)
    Column(Modifier.fillMaxWidth().height(56.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (lines.isNotEmpty()) {
            Text(lines.getOrNull(now)?.text?.ifBlank { "♪" } ?: "♪", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(lines.getOrNull(now + 1)?.text.orEmpty(), color = Color.White.copy(alpha = .45f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun Karaoke(close: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val s = Ui.current()
    BackHandler(onBack = close)
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    if (s == null) { LaunchedEffect(Unit) { close() }; return }

    val lyrics = rememberLyrics(s)
    var text by lyrics.text
    val status by lyrics.status
    var attempt by lyrics.attempt
    val scope = rememberCoroutineScope()
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val read = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(200_000).decodeToString() }
                        ?.takeIf { it.isNotBlank() }?.also { lyricsFile(ctx.filesDir, s).writeText(it) }
                } catch (_: IOException) { null }
            }
            if (read != null) text = read else toast(ctx, "No pude leer ese archivo")
        }
    }

    val lines = remember(text) { text?.let { Lyrics.parse(it) }.orEmpty() }
    val pos by rememberPosition()
    val now = Lyrics.indexAt(lines, pos + 250)
    val list = rememberLazyListState()
    LaunchedEffect(now, lines) { if (lines.isNotEmpty()) list.animateScrollToItem((now - 2).coerceAtLeast(0)) }

    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF3B0A5C), Color(0xFF14041F))))
        .clickable(enabled = false) {}.statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(s.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(s.artist.ifBlank { "Sin artista" }, color = Color.White.copy(alpha = .6f), maxLines = 1)
            }
            IconButton(onClick = { import.launch(arrayOf("*/*")) }) { Icon(Icons.Rounded.UploadFile, "Cargar archivo .lrc", tint = Color.White) }
            IconButton(onClick = { lyricsFile(ctx.filesDir, s).delete(); text = null; attempt++ }) { Icon(Icons.Rounded.Refresh, "Buscar de nuevo", tint = Color.White) }
            IconButton(onClick = close) { Icon(Icons.Rounded.Close, "Cerrar", tint = Color.White) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val plain = text
            if (lines.isNotEmpty()) LazyColumn(state = list, contentPadding = PaddingValues(vertical = 24.dp)) {
                itemsIndexed(lines, key = { i, _ -> i }) { i, l ->
                    Text(l.text.ifBlank { "♪" }, fontSize = if (i == now) 30.sp else 24.sp, fontWeight = FontWeight.ExtraBold,
                        color = Color.White.copy(alpha = if (i == now) 1f else .35f), lineHeight = 36.sp,
                        modifier = Modifier.fillMaxWidth().clickable { Ui.controller?.seekTo(l.ms) }.padding(vertical = 10.dp))
                }
            } else if (plain != null) Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Esta letra no está sincronizada.", color = Color.White.copy(alpha = .5f), fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp))
                Text(plain, color = Color.White, fontSize = 20.sp, lineHeight = 30.sp)
            } else Text(status, color = Color.White.copy(alpha = .7f), textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center))
        }
        VocalControl()
        Transport()
    }
}

/** Voz del artista: 100 % original, 0 % casi solo instrumental. Al salir del karaoke vuelve al sonido original. */
@Composable
private fun VocalControl() {
    var level by remember { mutableFloatStateOf(Vocal.level) }
    var before by remember { mutableFloatStateOf(1f) }
    DisposableEffect(Unit) { onDispose { Vocal.level = 1f } }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = {
            if (level > 0.05f) { before = level; level = 0f } else level = before.coerceAtLeast(0.5f)
            Vocal.level = level
        }) { Icon(if (level > 0.05f) Icons.Rounded.Mic else Icons.Rounded.MicOff, "Voz del artista", tint = if (level > 0.05f) Color.White else Accent) }
        Text("Voz", color = Color.White.copy(alpha = .8f), fontSize = 14.sp)
        Slider(level, { level = it; Vocal.level = it }, Modifier.weight(1f).padding(horizontal = 8.dp), valueRange = 0f..1f,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Accent, inactiveTrackColor = Color.White.copy(alpha = .25f)))
        Text("${(level * 100).roundToInt()}%", color = Color.White.copy(alpha = .8f), fontSize = 14.sp, modifier = Modifier.width(42.dp), textAlign = TextAlign.End)
    }
}

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < max) {
        val n = read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/* ---------------- modo coche ---------------- */

@Composable
fun CarMode(close: () -> Unit) {
    val view = LocalView.current
    val s = Ui.current()
    BackHandler(onBack = close)
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    Column(Modifier.fillMaxSize().background(Color.Black).clickable(enabled = false) {}.statusBarsPadding().navigationBarsPadding().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Modo coche", color = Color.White.copy(alpha = .6f), modifier = Modifier.weight(1f))
            IconButton(onClick = close, Modifier.size(64.dp)) { Icon(Icons.Rounded.Close, "Salir del modo coche", tint = Color.White, modifier = Modifier.size(36.dp)) }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(s?.title ?: "Nada sonando", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center, maxLines = 3, lineHeight = 40.sp)
            Text(s?.artist.orEmpty(), color = Color.White.copy(alpha = .65f), fontSize = 22.sp, textAlign = TextAlign.Center, maxLines = 1)
        }
        Box(Modifier.size(180.dp).clip(CircleShape).background(AccentGradient).clickable { Ui.toggle() }, contentAlignment = Alignment.Center) {
            Icon(if (Ui.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Reproducir o pausar", tint = Color.White, modifier = Modifier.size(110.dp))
        }
        Row(Modifier.fillMaxWidth().height(120.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf(Triple(Icons.Rounded.FastRewind, "Anterior", { Ui.prev(); Unit }), Triple(Icons.Rounded.FastForward, "Siguiente", { Ui.next(); Unit })).forEach { (icon, desc, action) ->
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = .14f)).clickable(onClick = action),
                    contentAlignment = Alignment.Center) { Icon(icon, desc, tint = Color.White, modifier = Modifier.size(72.dp)) }
            }
        }
    }
}
