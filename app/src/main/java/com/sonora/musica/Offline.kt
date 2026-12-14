package com.sonora.musica

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.RecoverableSecurityException
import android.content.IntentSender
import android.content.ContentValues
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore
import android.content.Context
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.TimeUnit

/* Descargas en segundo plano y biblioteca sin conexión. */

/** Resultado de borrar: a veces Android pide que el usuario lo confirme. */
sealed class Deletion {
    object Done : Deletion()
    object Failed : Deletion()
    class NeedsConsent(val request: IntentSender) : Deletion()
}

/** Una descarga en curso o fallida. */
data class Job(val id: UUID, val videoId: String, val video: Boolean, val title: String, val percent: Int, val error: String?, val batch: Boolean)

object Downloads {
    private const val TAG = "descarga"
    private const val FOLDER = "Sonora"
    private val exporting = Mutex()

    private fun dao(ctx: Context) = SonoraDb.get(ctx).downloads()

    /** Las descargas viven aquí: privadas, invisibles para otros reproductores. */
    fun library(ctx: Context) = File(ctx.filesDir, "musica").apply { mkdirs() }

    /** Carpeta privada: archivos temporales y carátulas. */
    fun dir(ctx: Context) = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "descargas").apply { mkdirs() }

    /** Nombre "Artista - Título": así cualquier reproductor lo identifica. */
    fun fileBase(artist: String, title: String): String =
        (if (artist.isBlank()) title else "$artist - $title")
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').limitBytes(160).trim().ifEmpty { "Sonora" }

    /** Los nombres de archivo se limitan en bytes (un emoji o un kanji ocupan varios). */
    private fun String.limitBytes(max: Int): String {
        var out = take(max)
        while (out.toByteArray().size > max) out = out.dropLast(if (out.last().isLowSurrogate()) 2 else 1)
        return out
    }

    private fun collection(video: Boolean): Uri = when {
        Build.VERSION.SDK_INT >= 29 && video -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        Build.VERSION.SDK_INT >= 29 -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        video -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    }

    /** Copia el archivo a Música/Sonora o Películas/Sonora, visible para todo el teléfono. */
    suspend fun publish(ctx: Context, source: File, base: String, video: Boolean): Uri = withContext(Dispatchers.IO) {
        val ext = if (video) "mp4" else "m4a"
        val folder = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC
        val resolver = ctx.contentResolver
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$base.$ext")
                put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "audio/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1) // oculto hasta que esté completo
            }
            val uri = resolver.insert(collection(video), values) ?: throw IOException("No se pudo crear el archivo")
            try {
                resolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } }
                    ?: throw IOException("No se pudo escribir el archivo")
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) {
                resolver.delete(uri, null, null)
                throw e
            }
            uri
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(folder), FOLDER).apply { mkdirs() }
            var target = File(dir, "$base.$ext")
            var n = 1
            while (target.exists()) target = File(dir, "$base (${n++}).$ext")
            source.copyTo(target)
            suspendCancellableCoroutine { cont ->
                MediaScannerConnection.scanFile(ctx, arrayOf(target.absolutePath), null) { _, uri ->
                    if (uri != null) cont.resume(uri) else cont.resumeWithException(IOException("Android no registró el archivo"))
                }
            }
        }
    }

    /** Ids de MediaStore que siguen existiendo, con su nombre de archivo. */
    private fun names(ctx: Context, video: Boolean, ids: List<Long>): Map<Long, String> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, String>()
        try {
            ctx.contentResolver.query(
                collection(video), arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns._ID} IN (${ids.joinToString(",")})", null, null
            )?.use { c -> while (c.moveToNext()) out[c.getLong(0)] = c.getString(1).orEmpty() }
        } catch (_: Exception) {}
        return out
    }

    private fun mediaId(d: Download) = if (d.path.startsWith("content:")) Uri.parse(d.path).lastPathSegment?.toLongOrNull() else null

    /** La dirección pública de una descarga (la propia si es antigua, o la exportada). */
    private fun publicUri(d: Download) = if (d.path.startsWith("content:")) d.path else d.exported

    private fun toSongs(ctx: Context, list: List<Download>): List<Song> {
        fun ids(video: Boolean) = list.filter { it.video == video }.mapNotNull { publicUri(it)?.let { u -> Uri.parse(u).lastPathSegment?.toLongOrNull() } }
        val audio = names(ctx, false, ids(false))
        val video = names(ctx, true, ids(true))
        return list.mapNotNull { d ->
            // el nombre debe coincidir: tras reinstalar, un id antiguo puede ser de otro archivo
            val media = publicUri(d)?.let { Uri.parse(it).lastPathSegment?.toLongOrNull() }
                ?.takeIf { (if (d.video) video else audio)[it]?.startsWith(fileBase(d.artist, d.title).take(40)) == true }
            val private = !d.path.startsWith("content:") && File(d.path).exists()
            val uri = when {
                private -> Uri.fromFile(File(d.path))
                media != null -> Uri.parse(publicUri(d))
                else -> return@mapNotNull null
            }
            Song(
                id = -d.rowId, title = d.title, artist = d.artist, album = "", albumId = -d.rowId,
                duration = d.durationMs, added = d.added, track = 0, year = 0, uri = uri,
                remoteId = d.videoId, artUrl = d.thumb, video = d.video, modified = d.added,
                folder = if (media == null) "En la app" else if (d.video) "Movies/$FOLDER" else "Music/$FOLDER",
                mediaId = media ?: 0 // 0 = solo dentro de la app
            )
        }
    }

    /** Descargas cuyo archivo sigue existiendo. Se vuelve a comprobar cuando cambia MediaStore. */
    fun songs(ctx: Context): Flow<List<Song>> =
        dao(ctx).all().combine(Library.changes) { list, _ -> toSongs(ctx, list) }.flowOn(Dispatchers.IO)

    /** Copia una descarga privada a la carpeta pública del teléfono. false si no se pudo. */
    suspend fun export(ctx: Context, song: Song): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        exporting.withLock {
            val d = dao(ctx).byId(-song.id) ?: return@withLock false
            if (toSongs(ctx, listOf(d)).any { it.mediaId > 0 }) return@withLock true // ya estaba
            try {
                val uri = publish(ctx, File(d.path), fileBase(d.artist, d.title), d.video)
                dao(ctx).setExported(d.rowId, uri.toString())
                true
            } catch (_: Exception) { false }
        }
    }

    suspend fun add(ctx: Context, d: Download) = dao(ctx).insert(d)

    suspend fun markExported(ctx: Context, videoId: String, video: Boolean, uri: Uri) {
        dao(ctx).list().firstOrNull { it.videoId == videoId && it.video == video }?.let { dao(ctx).setExported(it.rowId, uri.toString()) }
    }

    /**
     * Borra la canción del teléfono: la copia pública (MediaStore) y la privada.
     * La pública va primero: si el usuario no da permiso, no se borra nada.
     */
    suspend fun delete(ctx: Context, song: Song): Deletion = withContext(Dispatchers.IO) {
        val d = if (song.id < 0) dao(ctx).byId(-song.id) ?: return@withContext Deletion.Done else null
        // solo la copia que de verdad es esta canción (mediaId verificado por nombre)
        val public = when {
            d == null -> song.uri
            song.mediaId > 0 -> publicUri(d)?.let { Uri.parse(it) }
            else -> null
        }
        if (public != null) {
            val result = deletePublic(ctx, public)
            if (result != Deletion.Done) return@withContext result
        }
        if (d != null) {
            if (!d.path.startsWith("content:")) File(d.path).delete()
            d.thumb?.let { File(it).delete() }
            dao(ctx).delete(d.rowId)
        }
        Deletion.Done
    }

    private fun deletePublic(ctx: Context, uri: Uri): Deletion {
        fun exists() = ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
        return try {
            if (ctx.contentResolver.delete(uri, null, null) > 0 || !exists()) Deletion.Done else Deletion.Failed
        } catch (e: SecurityException) {
            when {
                Build.VERSION.SDK_INT >= 30 -> Deletion.NeedsConsent(MediaStore.createDeleteRequest(ctx.contentResolver, listOf(uri)).intentSender)
                Build.VERSION.SDK_INT == 29 && e is RecoverableSecurityException -> Deletion.NeedsConsent(e.userAction.actionIntent.intentSender)
                else -> Deletion.Failed
            }
        } catch (_: Exception) { Deletion.Failed }
    }

    /** lane >= 0: parte de una descarga en lote; las de un mismo carril van una tras otra. */
    fun start(ctx: Context, s: Song, video: Boolean, lane: Int = -1, toDevice: Boolean = false) {
        val videoId = s.remoteId ?: return
        val batch = lane >= 0
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("videoId" to videoId, "title" to s.title, "artist" to s.artist,
                "duration" to s.duration, "thumb" to s.artUrl, "video" to video, "batch" to batch, "device" to toDevice))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (Config.wifiOnly.value) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .addTag(TAG)
            .addTag("id:$videoId")
            .addTag(if (video) "video" else "audio")
            .addTag("title:${s.title}")
            .apply { if (batch) addTag("lote") }
            .build()
        val manager = WorkManager.getInstance(ctx)
        if (batch) manager.enqueueUniqueWork("lote-$lane", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        else manager.enqueueUniqueWork("$videoId-$video", ExistingWorkPolicy.KEEP, request)
    }

    /** "Descargar todo": audio de todas las que aún no estén ni descargadas ni en cola. */
    fun startAll(ctx: Context, songs: List<Song>): Int {
        val pending = songs.filter { s ->
            s.remoteId != null && Ui.downloads.none { it.remoteId == s.remoteId } && Ui.jobs.none { it.videoId == s.remoteId && it.error == null }
        }.distinctBy { it.remoteId }
        pending.forEachIndexed { i, s -> start(ctx, s, false, i % 2) }
        return pending.size
    }

    fun jobs(ctx: Context): Flow<List<Job>> = WorkManager.getInstance(ctx).getWorkInfosByTagFlow(TAG).map { infos ->
        infos.filter {
            it.state != WorkInfo.State.CANCELLED && (it.state != WorkInfo.State.SUCCEEDED || it.outputData.getString("error") != null)
        }.map { w ->
            fun tag(prefix: String) = w.tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix).orEmpty()
            Job(
                w.id, tag("id:"), "video" in w.tags, tag("title:"), w.progress.getInt("percent", 0),
                w.outputData.getString("error") ?: if (w.state == WorkInfo.State.FAILED) "No se pudo descargar" else null, "lote" in w.tags
            )
        }
    }

    /** Cancelar una del lote detiene el lote entero. */
    fun cancel(ctx: Context, job: Job) {
        val manager = WorkManager.getInstance(ctx)
        if (job.batch) manager.cancelAllWorkByTag("lote") else manager.cancelWorkById(job.id)
    }

    /** Descargas cortadas o que ya no se pueden leer: se borran y se bajan otra vez. Devuelve cuántas. */
    suspend fun repair(ctx: Context): Int = withContext(Dispatchers.IO) {
        var repaired = 0
        for (d in dao(ctx).list()) {
            val length = try {
                val r = MediaMetadataRetriever()
                try {
                    if (d.path.startsWith("content:")) r.setDataSource(ctx, Uri.parse(d.path)) else r.setDataSource(d.path)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                } finally { r.release() }
            } catch (_: Exception) { 0L }
            if (length > 0 && (d.durationMs <= 0 || length >= d.durationMs * 9 / 10 - 2000)) continue
            val song = Song(-d.rowId, d.title, d.artist, "", -d.rowId, d.durationMs, d.added, 0, 0, Uri.EMPTY, d.videoId, d.thumb)
            try { publicUri(d)?.let { ctx.contentResolver.delete(Uri.parse(it), null, null) } } catch (_: Exception) {}
            if (!d.path.startsWith("content:")) File(d.path).delete()
            dao(ctx).delete(d.rowId)
            start(ctx, song, d.video, toDevice = publicUri(d) != null)
            repaired++
        }
        repaired
    }

    /** Cambia título y artista, y el nombre del archivo. */
    suspend fun rename(ctx: Context, song: Song, title: String, artist: String): Boolean = withContext(Dispatchers.IO) {
        val d = dao(ctx).byId(-song.id) ?: return@withContext false
        val public = publicUri(d)
        if (public != null && song.mediaId > 0) try {
            val name = fileBase(artist, title) + if (d.video) ".mp4" else ".m4a"
            ctx.contentResolver.update(Uri.parse(public), ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }, null, null)
        } catch (_: Exception) {
            return@withContext false
        }
        dao(ctx).rename(d.rowId, title, artist)
        Library.changed()
        true
    }

    /** Quita de la lista las descargas terminadas o fallidas. */
    fun clearFailed(ctx: Context) {
        WorkManager.getInstance(ctx).pruneWork()
    }
}

class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private val notificationId = id.hashCode()
    private var lastPercent = -1

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val videoId = inputData.getString("videoId") ?: return@withContext Result.failure()
        val title = inputData.getString("title").orEmpty()
        val video = inputData.getBoolean("video", false)
        val ctx = applicationContext
        Core.context = ctx
        Config.load(ctx) // puede ejecutarse sin que la app esté abierta
        val dir = Downloads.dir(ctx)
        val ext = if (video) "mp4" else "m4a"
        val artist = inputData.getString("artist").orEmpty()
        // las canciones importadas aún sin video usan la búsqueda como id: no sirve de nombre de archivo
        val key = if (videoId.startsWith("q:")) "q" + videoId.hashCode() else videoId
        val part = File(dir, "$key-$ext.part")
        val partVideo = File(dir, "$key-$ext.v.part")
        val partAudio = File(dir, "$key-$ext.a.part")

        // Si Android no permite pasar a primer plano en este momento, se descarga igual.
        try { setForeground(foreground(title, 0)) } catch (_: Exception) {}
        try {
            val s = YouTube.streams(videoId, fresh = true)
            val quality = if (video) AudioQuality.NORMAL else Config.audioQuality
            val audio = s.audio(kbpsFor(quality), Config.language(), m4aOnly = true)
            val picture = if (video) s.video(Config.maxVideoHeight(ctx)) else null
            if (picture != null && audio != null) {
                // 720p: YouTube entrega imagen y sonido por separado y aquí se unen en un .mp4
                YouTube.fetch(picture, partVideo, { d, t -> progress(title, d, t, 0, 80) }, { isStopped })
                YouTube.fetch(audio, partAudio, { d, t -> progress(title, d, t, 80, 15) }, { isStopped })
                mux(partVideo, partAudio, part)
            } else {
                val media = (if (video) s.muxed else audio ?: s.muxed)
                    ?: return@withContext fail("Este video no tiene un formato descargable")
                YouTube.fetch(media, part, { d, t -> progress(title, d, t, 0, 95) }, { isStopped })
            }
            val saved = File(Downloads.library(ctx), "$key.$ext")
            part.copyTo(saved, overwrite = true)

            val thumb = File(dir, "$key-$ext.jpg")
            inputData.getString("thumb")?.let { url ->
                try {
                    Http.client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                        if (r.isSuccessful) thumb.writeBytes(r.body!!.bytes())
                    }
                } catch (_: IOException) {}
            }
            Downloads.add(ctx, Download(
                videoId = videoId, title = title, artist = artist,
                durationMs = inputData.getLong("duration", 0), path = saved.absolutePath,
                thumb = thumb.takeIf { it.exists() }?.absolutePath, video = video,
                added = System.currentTimeMillis() / 1000
            ))
            // al reparar una canción que estaba en el dispositivo, vuelve a quedar allí
            if (inputData.getBoolean("device", false)) try {
                Downloads.publish(ctx, saved, Downloads.fileBase(artist, title), video).let { Downloads.markExported(ctx, videoId, video, it) }
            } catch (_: Exception) {}
            Result.success()
        } catch (e: IOException) {
            YouTube.forget(videoId) // el siguiente intento pide un enlace nuevo
            if (runAttemptCount < 3 && !isStopped) Result.retry() else fail(e.message)
        } catch (e: Exception) {
            fail(e.message)
        } finally {
            part.delete(); partVideo.delete(); partAudio.delete()
            applicationContext.getSystemService(NotificationManager::class.java).cancel(notificationId)
        }
    }

    // en un lote, un fallo no debe cancelar las siguientes
    private fun fail(message: String?): Result {
        val data = workDataOf("error" to (message ?: "No se pudo descargar"))
        return if (inputData.getBoolean("batch", false)) Result.success(data) else Result.failure(data)
    }

    private fun progress(title: String, done: Long, total: Long, from: Int, span: Int) {
        if (total <= 0) return
        val percent = from + (done * span / total).toInt()
        if (percent < lastPercent + 2 && percent >= lastPercent) return
        lastPercent = percent
        setProgressAsync(workDataOf("percent" to percent))
        applicationContext.getSystemService(NotificationManager::class.java)
            .notify(notificationId, notification(title, percent))
    }

    private fun notification(title: String, percent: Int) = NotificationCompat.Builder(applicationContext, "descargas")
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle("Descargando")
        .setContentText(title)
        .setProgress(100, percent, percent == 0)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()

    private fun foreground(title: String, percent: Int): ForegroundInfo {
        applicationContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("descargas", "Descargas", NotificationManager.IMPORTANCE_LOW))
        val n = notification(title, percent)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(notificationId, n)
    }

    /** Une la pista de imagen y la de sonido sin recodificar. */
    private fun mux(video: File, audio: File, out: File) {
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val inputs = listOf(video, audio).map { file -> MediaExtractor().apply { setDataSource(file.absolutePath) } }
        try {
            var bufferSize = 2 * 1024 * 1024
            val tracks = inputs.mapIndexed { i, ex ->
                val prefix = if (i == 0) "video/" else "audio/"
                val index = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith(prefix) }
                val format = ex.getTrackFormat(index)
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                    bufferSize = maxOf(bufferSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                ex.selectTrack(index)
                muxer.addTrack(format)
            }
            muxer.start()
            val buffer = ByteBuffer.allocate(bufferSize)
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (isStopped) throw IOException("Descarga cancelada")
                // se intercalan las muestras según su tiempo
                val i = inputs.indices.filter { inputs[it].sampleTime >= 0 }.minByOrNull { inputs[it].sampleTime } ?: break
                val size = inputs[i].readSampleData(buffer, 0)
                if (size < 0) break
                val key = inputs[i].sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                info.set(0, size, inputs[i].sampleTime, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(tracks[i], buffer, info)
                inputs[i].advance()
            }
            muxer.stop()
        } finally {
            inputs.forEach { it.release() }
            muxer.release()
        }
    }
}
