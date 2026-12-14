package com.sonora.musica

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RoboConfig
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Importación, estadísticas, copia de seguridad y base de datos. */
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [34])
class FeatureTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before fun closeDatabase() {
        SonoraDb::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        ctx.deleteDatabase("sonora.db")
    }

    /** La base de la versión 2.0, con datos, debe abrirse sin perder nada. */
    @Test fun migraLasListasDeLaVersion2() = runBlocking {
        val song = "`songId` INTEGER NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `remoteId` TEXT, `artUrl` TEXT"
        ctx.getDatabasePath("sonora.db").parentFile!!.mkdirs()
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath("sonora.db"), null).use { db ->
            db.execSQL("CREATE TABLE `downloads` (`rowId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `videoId` TEXT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `path` TEXT NOT NULL, `thumb` TEXT, `video` INTEGER NOT NULL, `added` INTEGER NOT NULL)")
            db.execSQL("CREATE UNIQUE INDEX `index_downloads_videoId_video` ON `downloads` (`videoId`, `video`)")
            db.execSQL("CREATE TABLE `playlists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `created` INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE `playlist_items` (`itemId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `playlistId` INTEGER NOT NULL, $song)")
            db.execSQL("CREATE INDEX `index_playlist_items_playlistId` ON `playlist_items` (`playlistId`)")
            db.execSQL("CREATE TABLE `bookmarks` (`markId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, $song, `positionMs` INTEGER NOT NULL, `created` INTEGER NOT NULL)")
            db.execSQL("INSERT INTO playlists VALUES (1,'Manejar','',5)")
            db.execSQL("INSERT INTO playlist_items VALUES (1,1,3,'Tema','Alguien',1000,NULL,NULL)")
            db.version = 2
        }
        val dao = SonoraDb.get(ctx).library()
        assertEquals("Manejar", dao.playlistsNow().single().name)
        assertEquals("Tema", dao.itemsNow().single().song.title)
        dao.insert(Favorite(testSong(1).ref()))
        dao.insert(Play("1", testSong(1).ref(), 1, 1))
        assertEquals(1, dao.favoritesNow().size)
    }

    @Test fun copiaDeSeguridadIdaYVuelta() = runBlocking {
        val dao = SonoraDb.get(ctx).library()
        val id = dao.insert(Playlist(name = "Viaje", description = "d", created = 1))
        dao.insert(PlaylistItem(playlistId = id, song = testSong(1).ref()))
        dao.insert(Favorite(testSong(2).ref()))
        dao.insert(Play("1", testSong(1).ref(), 4, 9))
        Prefs.p(ctx).edit().putString("profile_name", "Ana").putInt("fade", 5).putString("yt_name", "secreto").apply()
        val text = Backup.export(ctx, emptyList())
        assert("secreto" !in text)
        closeDatabase()
        Prefs.p(ctx).edit().clear().apply()
        Backup.import(ctx, text)
        Backup.import(ctx, text) // importar dos veces no duplica
        Ui.load(ctx)
        val restored = SonoraDb.get(ctx).library()
        assertEquals(1, restored.playlistsNow().size)
        assertEquals(1, restored.itemsNow().size)
        assertEquals(4, restored.playsNow().single().count)
        assertEquals(1, restored.favoritesNow().size)
        assertEquals("Ana", Config.name.value)
        assertEquals(5, Config.fade.value)
    }

    @Test fun csvDeExportifyYZip() {
        val csv = "\uFEFF\"Track URI\",\"Track Name\",\"Artist Name(s)\",\"Duration (ms)\"\r\n\"x\",\"Hola, \"\"mundo\"\"\",\"A;B\",\"1000\"\r\n\"y\",\"Dos\nlíneas\",\"C\",\"\"\r\n"
        val list = CsvImport.parse("Mi_lista.csv", csv)
        assertEquals("Mi lista", list.name)
        assertEquals(ImportedTrack("Hola, \"mundo\"", "A, B", 1000), list.tracks[0])
        assertEquals("Dos\nlíneas", list.tracks[1].title)
        val bytes = java.io.ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                for (name in listOf("uno.csv", "Liked_Songs.csv")) { z.putNextEntry(ZipEntry(name)); z.write(csv.toByteArray()); z.closeEntry() }
            }
        }.toByteArray()
        assertEquals(listOf("uno", "Canciones favoritas"), CsvImport.read("x.zip", bytes.inputStream()).map { it.name })
    }

    @Test fun cancionImportadaSinVideoSeReproduceEnLinea() {
        val song = ImportedTrack("¿Qué? / #1", "AC/DC", 200_000).ref().resolve(emptyList())!!
        assertEquals(true, song.online)
        assertEquals("q:200000:AC/DC ¿Qué? / #1", song.uri.lastPathSegment)
        assertEquals(song.uri.lastPathSegment, song.item().localConfiguration!!.uri.lastPathSegment)
    }

    @Test fun rachaYPresetPorGenero() {
        val today = LocalDate.of(2026, 3, 10)
        assertEquals(3, Stats.streak(setOf("2026-03-08", "2026-03-09", "2026-03-10", "2026-03-01"), today))
        assertEquals(1, Stats.streak(setOf("2026-03-09"), today))
        assertEquals(0, Stats.streak(setOf("2026-03-07"), today))
        val presets = listOf("Normal", "Classical", "Dance", "Rock", "Pop", "Hip Hop")
        assertEquals(3, presetFor("Alternative Rock", presets))
        assertEquals(5, presetFor("Hip-Hop", presets))
        assertEquals(-1, presetFor("Podcast", presets))
    }

    @Test fun eliminarDescargaPrivadaBorraArchivoYRegistro() = runBlocking {
        val file = java.io.File(Downloads.library(ctx), "abc.m4a").apply { writeText("x") }
        Downloads.add(ctx, Download(videoId = "abc", title = "T", artist = "A", durationMs = 1, path = file.absolutePath, thumb = null, video = false, added = 1))
        val song = Downloads.songs(ctx).first().single()
        assertEquals(true, song.downloaded)
        assertEquals(0L, song.mediaId) // aún no está en el dispositivo
        assertEquals(Deletion.Done, Downloads.delete(ctx, song))
        assertEquals(false, file.exists())
        assertEquals(0, SonoraDb.get(ctx).downloads().list().size)
    }

    @Test fun compartirArchivoPrivadoOEnlace() {
        val online = OnlineTrack("abc", "Tema", "Banda", 1000, null).song()
        Ui.downloads = emptyList()
        assertEquals("Tema — Banda\nhttps://music.youtube.com/watch?v=abc", shareIntent(ctx, online).getStringExtra(android.content.Intent.EXTRA_TEXT))
        // el archivo interno (FileProvider) no se puede probar en Windows: compara rutas con "/"
        val public = android.net.Uri.parse("content://media/external/audio/media/9")
        Ui.downloads = listOf(online.copy(id = -1, uri = public))
        val send = shareIntent(ctx, online)
        assertEquals("audio/*", send.type)
        assertEquals(public, send.clipData!!.getItemAt(0).uri)
        assert(send.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        Ui.downloads = emptyList()
    }

    @Test fun respuestaDeCuentaIncompleta() {
        assertEquals("" to "", YouTubeMusic.parseAccount(org.json.JSONObject("{}")))
        assertEquals("" to "", YouTubeMusic.parseAccount(org.json.JSONObject("""{"a":{"activeAccountHeaderRenderer":{}}}""")))
        val expired = org.json.JSONObject("""{"p":[{"key":"logged_in","value":"0"}]}""")
        assert(runCatching { YouTubeMusic.parseAccount(expired) }.exceptionOrNull() is SessionExpired)
    }

    @Test fun firmaDeSesion() {
        val h = YouTubeMusic.authorization("A=1; SAPISID=abc/def", 1000)!!
        assert(h.matches(Regex("SAPISIDHASH 1000_[0-9a-f]{40}"))) { h }
        assertEquals(null, YouTubeMusic.authorization("A=1", 1000))
    }

    @Test fun importacionesReales() {
        assumeTrue(System.getenv("SONORA_LIVE") == "1")
        for (link in listOf(
            "https://www.deezer.com/es/playlist/908622995",
            "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=x",
            "https://music.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"
        )) {
            val list = LinkImport.load(link, null)
            println("${list.name}: ${list.tracks.size} → ${list.tracks.take(2)}")
            assert(list.tracks.size >= 40) { link }
            assert(list.tracks.all { it.title.isNotBlank() && it.artist.isNotBlank() }) { link }
        }
        val music = YouTube.search("bohemian rhapsody queen", music = true).tracks
        println(music.take(3).map { "${it.title} — ${it.uploader} ${it.durationMs}" })
        assert(music.isNotEmpty())
        // una canción de la que solo se sabe el nombre
        val s = YouTube.streams(YouTube.lookupId("Bohemian Rhapsody", "Queen", 355_000))
        assert(s.audio(128, "", true) != null)
    }
}
