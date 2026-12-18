package com.sonora.musica

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* Pantalla de Ajustes. */

private val io = MainScope()

@Composable
private fun Section(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Accent)
            Spacer(Modifier.width(14.dp))
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = mu())
        }
        if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), content = content)
    }
}

@Composable
private fun Switched(title: String, checked: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontSize = 16.sp)
            if (detail != null) Text(detail, fontSize = 13.sp, color = mu())
        }
        Switch(checked, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = Color.White, checkedBorderColor = Color.Transparent))
    }
}

@Composable
private fun <T> Choice(title: String, options: List<Pair<T, String>>, selected: T, detail: String? = null, onSelect: (T) -> Unit) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(title, fontSize = 16.sp)
        if (detail != null) Text(detail, fontSize = 13.sp, color = mu())
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, label) -> Chip(label, value == selected) { onSelect(value) } }
        }
    }
}

@Composable
private fun Action(title: String, detail: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, color = Accent)
            if (detail != null) Text(detail, fontSize = 13.sp, color = mu())
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = mu())
    }
}

@Composable
private fun Label(title: String) = Text(title, fontWeight = FontWeight.Bold, color = mu(), modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))

@Composable
private fun StatsCard() {
    val ctx = LocalContext.current
    val days = remember(Ui.plays) { Stats.days(ctx) }
    val numbers = listOf(
        "Canciones" to Ui.songs.size, "Reproducciones" to Ui.plays.sumOf { it.count },
        "Días" to days.size, "Racha" to Stats.streak(days, java.time.LocalDate.now())
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).clip(RoundedCornerShape(14.dp)).background(AccentGradient).padding(vertical = 16.dp)) {
        numbers.forEach { (label, value) ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$value", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                Text(label, color = Color.White.copy(alpha = .85f), fontSize = 11.sp, maxLines = 1)
            }
        }
    }
}

private val icons = listOf("gradient" to "IconDefault", "black" to "IconBlack", "pink" to "IconPink")

private fun setIcon(ctx: Context, name: String) {
    Config.icon.value = name
    val pm = ctx.packageManager
    // primero se activa el nuevo, para que la app nunca se quede sin icono
    icons.sortedByDescending { it.first == name }.forEach { (id, alias) ->
        pm.setComponentEnabledSetting(
            ComponentName(ctx.packageName, "com.sonora.musica.$alias"),
            if (id == name) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
    }
}

@Composable
fun SettingsScreen(nav: Nav) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val scope = rememberCoroutineScope()
    val prefs = Prefs.p(ctx)
    var pause by remember { mutableStateOf(Prefs.pauseOnUnplug(ctx)) }
    var resume by remember { mutableStateOf(Prefs.resumeOnConnect(ctx)) }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) io.launch {
            try {
                val text = Backup.export(app, Ui.songs)
                withContext(Dispatchers.IO) { app.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }
                toast(app, "Copia guardada")
            } catch (e: Exception) { toast(app, "No se pudo exportar: ${e.message}") }
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) io.launch {
            try {
                val text = withContext(Dispatchers.IO) { app.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } }
                Backup.import(app, text)
                Ui.load(app)
                toast(app, "Copia restaurada")
            } catch (e: Exception) { toast(app, "No se pudo importar: ${e.message}") }
        }
    }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item { LargeTitle("Ajustes") }
        item { StatsCard() }

        item {
            Section("Reproducción", Icons.Rounded.PlayCircle) {
                Label("Modo Drive")
                val am = ctx.getSystemService(AudioManager::class.java)
                val connected = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }.map { it.productName.toString() }
                val options = (listOf("") + connected + Config.carDevice.value).distinct()
                Choice("Coche (Bluetooth)", options.map { it to it.ifEmpty { "Desactivado" } }, Config.carDevice.value,
                    "Con el coche conectado, elígelo aquí. La próxima vez se abre el modo coche y sigue la música, si Sonora está activa.") { Config.carDevice.value = it }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text("Crossfade", Modifier.weight(1f), fontSize = 16.sp)
                    Text(if (Config.fade.value == 0) "Desactivado" else "${Config.fade.value} s", color = Accent, fontWeight = FontWeight.SemiBold)
                }
                Text("La canción que termina baja mientras entra la siguiente", fontSize = 13.sp, color = mu())
                Slider(Config.fade.value.toFloat(), { Config.fade.value = it.toInt() }, valueRange = 0f..12f, steps = 11,
                    colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent))
                Switched("Normalización de volumen", Config.normalize.value, "Android 9 o superior") { Config.normalize.value = it }
                Switched("Preset de EQ por género", Config.eqByGenre.value, "Usa el género del archivo (Android 11 o superior)") { Config.eqByGenre.value = it }
                Switched("Omitir silencios", Config.skipSilence.value) { Config.skipSilence.value = it }
                Switched("Pausar al quitar los audífonos", pause) { pause = it; prefs.edit().putBoolean("pause_unplug", it).apply(); Core.player?.setHandleAudioBecomingNoisy(it) }
                Switched("Seguir sonando al conectarlos", resume) { resume = it; prefs.edit().putBoolean("resume_connect", it).apply() }
                Action("Ecualizador") { nav.sheet("eq") }
                Action("Temporizador", if (Sleep.active) "Activo" else null) { nav.sheet("timer") }
            }
        }

        item {
            Section("Apariencia", Icons.Rounded.Palette) {
                Label("Diseño")
                Switched("Historial de cola", Config.queueHistory.value, "Muestra en la cola lo que ya sonó") { Config.queueHistory.value = it }
                Switched("Ocultar barra de estado en el reproductor", Config.hideStatusBar.value) { Config.hideStatusBar.value = it }
                Switched("Letra debajo de la carátula", Config.lyricsUnderCover.value) { Config.lyricsUnderCover.value = it }
                Text("Ícono de la app", fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    icons.forEach { (id, _) ->
                        val brush = when (id) {
                            "black" -> Brush.linearGradient(listOf(Color.Black, Color.Black))
                            "pink" -> Brush.linearGradient(listOf(Color(0xFFC62376), Color(0xFFC62376)))
                            else -> Brush.linearGradient(listOf(Color(0xFF6300F5), Color(0xFFC62376), Color(0xFFFA653A)))
                        }
                        Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(brush)
                            .border(if (Config.icon.value == id) 3.dp else 0.5.dp, if (Config.icon.value == id) Accent else line(), RoundedCornerShape(14.dp))
                            .clickable { if (Config.icon.value != id) { setIcon(app, id); toast(ctx, "El ícono cambia en unos segundos") } },
                            contentAlignment = Alignment.Center) { Icon(Icons.Rounded.MusicNote, "Ícono $id", tint = Color.White) }
                    }
                }
                Label("Tema y color")
                Choice("Tema", listOf("system" to "Sistema", "light" to "Claro", "dark" to "Oscuro", "amoled" to "AMOLED"), Ui.theme) { Ui.setTheme(ctx, it) }
                Text("Color de acento", fontSize = 16.sp)
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AccentColors.forEachIndexed { i, (name, color) ->
                        Box(Modifier.size(36.dp).clip(CircleShape).background(color).clickable(onClickLabel = name) { Config.accent.value = i }, contentAlignment = Alignment.Center) {
                            if (Config.accent.value == i) Icon(Icons.Rounded.Check, name, tint = Color.White)
                        }
                    }
                }
                Switched("Barra inferior translúcida", Config.glass.value) { Config.glass.value = it }
            }
        }

        item {
            Section("Sonido y calidad", Icons.Rounded.GraphicEq) {
                Switched("Audio en línea de máxima calidad", Config.hifi.value, "La mejor pista que ofrezca YouTube (con pérdida, hasta ~160 kbps)") { Config.hifi.value = it }
                Choice("Idioma del audio", listOf("" to "Original", java.util.Locale.getDefault().language to "Del teléfono", "es" to "Español", "en" to "Inglés").distinctBy { it.first },
                    Config.audioLanguage.value, "Solo para videos con doblaje") { Config.audioLanguage.value = it }
            }
        }

        item {
            Section("Descargas", Icons.Rounded.Download) {
                if (Build.VERSION.SDK_INT >= 30) {
                    var granted by remember { mutableStateOf(Environment.isExternalStorageManager()) }
                    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { granted = Environment.isExternalStorageManager(); Library.changed() }
                    Action("Acceso a todos los archivos", if (granted) "Concedido" else "Permite renombrar y reparar archivos de instalaciones anteriores") {
                        try {
                            ask.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + ctx.packageName)))
                        } catch (_: Exception) { toast(ctx, "Actívalo desde los ajustes del teléfono") }
                    }
                }
                Switched("Descargar al marcar favorito", Config.downloadOnFavorite.value) { Config.downloadOnFavorite.value = it }
                Choice("Calidad de audio", listOf(AudioQuality.LOW to "Baja ~65", AudioQuality.NORMAL to "Normal ~128", AudioQuality.HIGH to "Alta"), Config.audioQuality,
                    "En .m4a YouTube suele ofrecer ~48 o ~128 kbps") { Config.quality.value = it.name }
                Text("Las descargas quedan dentro de Sonora. Con ⋮ › Guardar en el dispositivo se copian a Music/Sonora o Movies/Sonora.", color = mu(), fontSize = 13.sp)
            }
        }

        item {
            Section("Video", Icons.Rounded.Videocam) {
                Switched("Reproducción automática", Config.autoplayVideo.value, "Pasar al siguiente video al terminar") { Config.autoplayVideo.value = it }
                Switched("Continuar donde me quedé", Config.resumeVideo.value) { Config.resumeVideo.value = it }
                Choice("Subtítulos por defecto", listOf("off" to "Desactivados", "device" to "Idioma del teléfono", "es" to "Español", "en" to "Inglés"), Config.subtitles.value) { Config.subtitles.value = it }
                Switched("Descargar solo con Wi-Fi", Config.wifiOnly.value) { Config.wifiOnly.value = it }
                Choice("Calidad máxima con datos móviles", listOf(0 to "Automática", 360 to "360p", 480 to "480p", 720 to "720p", 1080 to "1080p"), Config.mobileHeight.value) { Config.mobileHeight.value = it }
                Switched("Seguir con el celular bloqueado", Config.lockedPlayback.value) { Config.lockedPlayback.value = it }
            }
        }

        item {
            Section("Mantenimiento de biblioteca", Icons.Rounded.Build) {
                var working by remember { mutableStateOf(false) }
                Action("Reparar canciones dañadas", if (working) "Revisando…" else "Vuelve a descargar las que estén cortadas") {
                    if (!working) {
                        working = true
                        scope.launch {
                            val n = Downloads.repair(app)
                            working = false
                            toast(app, if (n == 0) "Todas las descargas están bien" else "Descargando de nuevo $n canciones")
                        }
                    }
                }
                Action("Escanear biblioteca") { scope.launch { rescan(ctx) } }
                Action("Renombrar archivos") { nav.open(Scr.Rename) }
                Action("Carpetas") { nav.open(Scr.Folders) }
            }
        }

        item {
            Section("Copia de seguridad", Icons.Rounded.Backup) {
                Text("Playlists, favoritos, estadísticas, perfil y ecualizador. No incluye los archivos de música ni tu sesión.", color = mu(), fontSize = 13.sp)
                Action("Exportar") { export.launch("sonora-copia-${java.time.LocalDate.now()}.json") }
                Action("Importar") { restore.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
            }
        }

        item {
            Section("Cuentas", Icons.Rounded.AccountCircle) {
                Text("YouTube Music", modifier = Modifier.padding(bottom = 6.dp))
                AccountCard { nav.open(Scr.Login) }
            }
        }
    }
}

/** Cambiar título y artista de las descargas (y el nombre del archivo). */
@Composable
fun RenameScreen(nav: Nav) {
    val ctx = LocalContext.current.applicationContext
    var editing by remember { mutableStateOf<Song?>(null) }
    val song = editing
    if (song != null) {
        var title by remember(song.id) { mutableStateOf(song.title) }
        var artist by remember(song.id) { mutableStateOf(song.artist) }
        AlertDialog(
            onDismissRequest = { editing = null },
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            title = { Text("Renombrar") },
            text = {
                Column {
                    OutlinedTextField(title, { title = it }, label = { Text("Título") }, singleLine = true)
                    OutlinedTextField(artist, { artist = it }, label = { Text("Artista") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = title.isNotBlank(), onClick = {
                    editing = null
                    io.launch { toast(ctx, if (Downloads.rename(ctx, song, title.trim(), artist.trim())) "Renombrada" else "Android no permitió renombrar ese archivo") }
                }) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancelar") } }
        )
    }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = listPadding()) {
        item { BackRow(nav) }
        item { LargeTitle("Renombrar") }
        if (Ui.downloads.isEmpty()) item { EmptyBox("Sin descargas", "Aquí aparecen las canciones que descargues con Sonora.") }
        items(Ui.downloads, key = { it.id }) { s ->
            Row(Modifier.fillMaxWidth().clickable { editing = s }.padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.artist.ifBlank { "Sin artista" }, color = mu(), fontSize = 13.sp, maxLines = 1)
                }
                Icon(Icons.Rounded.Edit, "Renombrar", tint = Accent)
            }
        }
    }
}
