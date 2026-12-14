package com.sonora.musica

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore
import android.content.Context
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaExtractor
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

/** Una descarga en curso o fallida. */
data class Job(val id: UUID, val videoId: String, val video: Boolean, val title: String, val percent: Int, val error: String?)

object Downloads {
    private const val TAG = "descarga"
    private const val FOLDER = "Sonora"
    private val migrating = Mutex()

    private fun dao(ctx: Context) = SonoraDb.get(ctx).downloads()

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

    private fun toSongs(ctx: Context, list: List<Download>): List<Song> {
        val audio = names(ctx, false, list.filter { !it.video }.mapNotNull { mediaId(it) })
        val video = names(ctx, true, list.filter { it.video }.mapNotNull { mediaId(it) })
        return list.mapNotNull { d ->
            val media = mediaId(d)
            val uri = if (media == null) {
                if (!File(d.path).exists()) return@mapNotNull null
                Uri.fromFile(File(d.path))
            } else {
                // el nombre debe coincidir: tras reinstalar, un id antiguo puede ser de otro archivo
                val name = (if (d.video) video else audio)[media] ?: return@mapNotNull null
                if (!name.startsWith(fileBase(d.artist, d.title).take(40))) return@mapNotNull null
                Uri.parse(d.path)
            }
            Song(
                id = -d.rowId, title = d.title, artist = d.artist, album = "", albumId = -d.rowId,
                duration = d.durationMs, added = d.added, track = 0, year = 0, uri = uri,
                remoteId = d.videoId, artUrl = d.thumb, video = d.video, modified = d.added,
                folder = if (d.video) "Movies/$FOLDER" else "Music/$FOLDER", mediaId = media ?: 0
            )
        }
    }

    /** Descargas cuyo archivo sigue existiendo. Se vuelve a comprobar cuando cambia MediaStore. */
    fun songs(ctx: Context): Flow<List<Song>> =
        dao(ctx).all().combine(Library.changes) { list, _ -> toSongs(ctx, list) }.flowOn(Dispatchers.IO)

    /** Pasa las descargas privadas de la versión anterior a las carpetas públicas. */
    suspend fun migrate(ctx: Context) = withContext(Dispatchers.IO + NonCancellable) {
        // si se interrumpiera a medias quedarían archivos duplicados
        migrating.withLock { for (d in dao(ctx).list()) {
            if (d.path.startsWith("content:")) continue
            val file = File(d.path)
            if (!file.exists()) continue
            try {
                val uri = publish(ctx, file, fileBase(d.artist, d.title), d.video)
                dao(ctx).setPath(d.rowId, uri.toString())
                file.delete()
            } catch (_: Exception) {} // se queda donde está y se reintenta la próxima vez
        } }
    }

    suspend fun add(ctx: Context, d: Download) = dao(ctx).insert(d)

    /** Devuelve false si Android no permite borrar el archivo. */
    suspend fun delete(ctx: Context, song: Song): Boolean = withContext(Dispatchers.IO) {
        val d = dao(ctx).byId(-song.id) ?: return@withContext false
        try {
            if (d.path.startsWith("content:")) ctx.contentResolver.delete(Uri.parse(d.path), null, null)
            else File(d.path).delete()
        } catch (_: SecurityException) {
            return@withContext false
        }
        d.thumb?.let { File(it).delete() }
        dao(ctx).delete(d.rowId)
        true
    }

    fun start(ctx: Context, s: Song, video: Boolean) {
        val videoId = s.remoteId ?: return
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("videoId" to videoId, "title" to s.title, "artist" to s.artist,
                "duration" to s.duration, "thumb" to s.artUrl, "video" to video))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .addTag(TAG)
            .addTag("id:$videoId")
            .addTag(if (video) "video" else "audio")
            .addTag("title:${s.title}")
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("$videoId-$video", ExistingWorkPolicy.KEEP, request)
    }

    fun jobs(ctx: Context): Flow<List<Job>> = WorkManager.getInstance(ctx).getWorkInfosByTagFlow(TAG).map { infos ->
        infos.filter { it.state != WorkInfo.State.SUCCEEDED && it.state != WorkInfo.State.CANCELLED }.map { w ->
            fun tag(prefix: String) = w.tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix).orEmpty()
            Job(
                w.id, tag("id:"), "video" in w.tags, tag("title:"), w.progress.getInt("percent", 0),
                if (w.state == WorkInfo.State.FAILED) w.outputData.getString("error") ?: "No se pudo descargar" else null
            )
        }
    }

    fun cancel(ctx: Context, job: Job) {
        WorkManager.getInstance(ctx).cancelWorkById(job.id)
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
        val dir = Downloads.dir(ctx)
        val ext = if (video) "mp4" else "m4a"
        val artist = inputData.getString("artist").orEmpty()
        val part = File(dir, "$videoId-$ext.part")
        val partVideo = File(dir, "$videoId-$ext.v.part")
        val partAudio = File(dir, "$videoId-$ext.a.part")

        // Si Android no permite pasar a primer plano en este momento, se descarga igual.
        try { setForeground(foreground(title, 0)) } catch (_: Exception) {}
        try {
            val s = YouTube.streams(videoId, fresh = true)
            if (video && s.video != null && s.audio != null) {
                // 720p: YouTube entrega imagen y sonido por separado y aquí se unen en un .mp4
                YouTube.fetch(s.video, partVideo, { d, t -> progress(title, d, t, 0, 80) }, { isStopped })
                YouTube.fetch(s.audio, partAudio, { d, t -> progress(title, d, t, 80, 15) }, { isStopped })
                mux(partVideo, partAudio, part)
            } else {
                val media = (if (video) s.muxed else s.audio ?: s.muxed)
                    ?: return@withContext fail("Este video no tiene un formato descargable")
                YouTube.fetch(media, part, { d, t -> progress(title, d, t, 0, 95) }, { isStopped })
            }
            val saved = Downloads.publish(ctx, part, Downloads.fileBase(artist, title), video)

            val thumb = File(dir, "$videoId-$ext.jpg")
            inputData.getString("thumb")?.let { url ->
                try {
                    Http.client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                        if (r.isSuccessful) thumb.writeBytes(r.body!!.bytes())
                    }
                } catch (_: IOException) {}
            }
            Downloads.add(ctx, Download(
                videoId = videoId, title = title, artist = artist,
                durationMs = inputData.getLong("duration", 0), path = saved.toString(),
                thumb = thumb.takeIf { it.exists() }?.absolutePath, video = video,
                added = System.currentTimeMillis() / 1000
            ))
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

    private fun fail(message: String?) = Result.failure(workDataOf("error" to (message ?: "No se pudo descargar")))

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
