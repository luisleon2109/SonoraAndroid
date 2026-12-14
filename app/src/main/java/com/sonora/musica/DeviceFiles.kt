package com.sonora.musica

import android.app.Activity
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/* Guardar en el dispositivo y eliminar del teléfono. */

private val io = MainScope()
/** La canción que espera el permiso de Android para borrarse. */
private var pending: Song? = null

/** La copia que hay en el teléfono de esta canción, o null si solo existe en línea. */
fun localCopy(s: Song): Song? = if (s.online) Ui.downloads.firstOrNull { it.remoteId == s.remoteId } else s

fun saveToDevice(ctx: Context, s: Song) {
    val app = ctx.applicationContext
    io.launch {
        toast(app, if (Downloads.export(app, s)) "Guardada en el dispositivo" else "No se pudo guardar. Revisa el espacio libre.")
    }
}

/** Las opciones de archivo del menú de una canción. */
@Composable
fun DeviceItems(s: Song, close: () -> Unit) {
    val ctx = LocalContext.current
    val local = localCopy(s) ?: return
    if (local.downloaded && local.mediaId == 0L) DropdownMenuItem(
        text = { Text("Guardar en el dispositivo") }, leadingIcon = { Icon(Icons.Rounded.SaveAlt, null) },
        onClick = { close(); saveToDevice(ctx, local) }
    )
    DropdownMenuItem(text = { Text("Eliminar del teléfono") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) },
        onClick = { close(); Ui.askDelete = local })
}

/** Confirmación propia y, si hace falta, el permiso del sistema. Vive en la pantalla principal. */
@Composable
fun DeleteDialog() {
    val ctx = LocalContext.current.applicationContext

    fun forget(s: Song) {
        Ui.removeFromQueue(s.id)
        if (s.remoteId == null) {
            // archivo del teléfono: no queda nada a lo que volver
            if (Ui.isFav(s)) Ui.toggleFav(ctx, s)
            Ui.device = Ui.device.filterNot { it.id == s.id }
            io.launch { SonoraDb.get(ctx).library().forgetSong(s.id) }
        }
        Library.changed()
        toast(ctx, "Eliminada")
    }

    var consent by remember { mutableStateOf<Deletion.NeedsConsent?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val s = pending
        pending = null
        if (s != null && result.resultCode == Activity.RESULT_OK) io.launch {
            if (Downloads.delete(ctx, s) == Deletion.Done) forget(s) else toast(ctx, "No se pudo eliminar")
        }
    }
    LaunchedEffect(consent) {
        val request = consent ?: return@LaunchedEffect
        consent = null
        launcher.launch(IntentSenderRequest.Builder(request.request).build())
    }

    val s = Ui.askDelete ?: return
    val where = when {
        !s.downloaded -> "Se borrará el archivo de tu teléfono. No se puede deshacer."
        s.mediaId > 0 -> "Se borrarán la descarga de Sonora y el archivo guardado en tu teléfono."
        else -> "Se borrará la descarga y se liberará su espacio."
    }
    AlertDialog(
        onDismissRequest = { Ui.askDelete = null },
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        title = { Text("¿Eliminar “${s.title}”?") },
        text = { Text(where) },
        confirmButton = {
            TextButton(onClick = {
                Ui.askDelete = null
                io.launch {
                    when (val result = Downloads.delete(ctx, s)) {
                        Deletion.Done -> forget(s)
                        is Deletion.NeedsConsent -> { pending = s; consent = result }
                        Deletion.Failed -> toast(ctx, "Android no permite borrar ese archivo")
                    }
                }
            }) { Text("Eliminar", color = Color(0xFFFF3B30)) }
        },
        dismissButton = { TextButton(onClick = { Ui.askDelete = null }) { Text("Cancelar") } }
    )
}
