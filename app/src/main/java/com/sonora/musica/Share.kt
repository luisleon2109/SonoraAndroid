package com.sonora.musica

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/* Compartir: el archivo si la canción está en el teléfono; si no, su enlace. */

fun shareIntent(ctx: Context, s: Song): Intent {
    // de una canción en línea ya descargada se envía el archivo (el de audio, si hay audio y video)
    val local = if (!s.online) s else Ui.downloads.filter { it.remoteId == s.remoteId }.minByOrNull { if (it.video) 1 else 0 }
    val send = Intent(Intent.ACTION_SEND)
    if (local == null) {
        val id = s.remoteId.orEmpty()
        // las importadas que aún no tienen video asignado llevan a la búsqueda
        val link = if (id.startsWith("q:")) "https://music.youtube.com/search?q=" + Uri.encode("${s.artist} ${s.title}".trim())
        else "https://music.youtube.com/watch?v=$id"
        val name = listOf(s.title, s.artist).filter { it.isNotBlank() }.joinToString(" — ")
        return send.setType("text/plain").putExtra(Intent.EXTRA_TEXT, "$name\n$link")
    }
    val uri = if (local.uri.scheme != "file") local.uri else {
        val file = File(local.uri.path!!)
        // el archivo interno se llama como su id: quien lo reciba ve "Artista - Título"
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file, "${Downloads.fileBase(local.artist, local.title)}.${file.extension}")
    }
    return send.setType(if (local.video) "video/*" else "audio/*")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri(local.title, uri) } // para que el permiso pase por el selector
}

fun share(ctx: Context, s: Song) {
    try {
        ctx.startActivity(Intent.createChooser(shareIntent(ctx, s), "Compartir canción"))
    } catch (_: Exception) {
        toast(ctx, "No se pudo compartir esta canción")
    }
}
