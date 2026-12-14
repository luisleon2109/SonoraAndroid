package com.sonora.musica

import android.content.Context
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

fun testSong(id: Long, title: String = "Canción $id") =
    Song(id, title, "Artista", "Álbum", id, 200_000 + id * 1000, id, 0, 0, Uri.parse("content://media/external/audio/media/$id"), modified = 100 - id)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LogicTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var player: ExoPlayer
    private val list = (1L..30L).map { testSong(it) }

    @Before fun setUp() {
        Core.context = ctx
        player = ExoPlayer.Builder(ctx).build()
        player.repeatMode = Player.REPEAT_MODE_ALL
        Ui.device = list
        Ui.attach(player)
    }

    @After fun tearDown() { Ui.detach(); player.release() }

    private fun queue() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId.toLong() }

    @Test fun reproducirRespetaElOrden() {
        Ui.play(list, 4, false)
        assertEquals((1L..30L).toList(), queue())
        assertEquals(4, player.currentMediaItemIndex)
    }

    @Test fun aleatoriaIncluyeTodoSinRepetirYEmpiezaPorLaElegida() {
        Ui.play(list, 7, true)
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(8L, queue()[0])
        assertEquals((1L..30L).toSet(), queue().toSet())
        assertEquals(30, queue().size)
        assert(queue() != (1L..30L).toList())
    }

    @Test fun quitarAleatorioRecuperaElOrdenSinCambiarLaCancion() {
        Ui.play(list, 0, false)
        player.seekToDefaultPosition(11)
        Ui.toggleShuffle()
        assertEquals("12", player.currentMediaItem!!.mediaId)
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals((1L..30L).toSet(), queue().toSet())
        Ui.toggleShuffle()
        assertEquals((1L..30L).toList(), queue())
        assertEquals("12", player.currentMediaItem!!.mediaId)
        assertEquals(11, player.currentMediaItemIndex)
    }

    @Test fun agregarAContinuacionYAlFinalSobreviveAlAleatorio() {
        Ui.play(list.take(5), 1, false)
        Ui.playNext(list[20])
        Ui.enqueue(list[25])
        assertEquals(listOf(1L, 2L, 21L, 3L, 4L, 5L, 26L), queue())
        Ui.toggleShuffle()
        Ui.toggleShuffle()
        assertEquals(listOf(1L, 2L, 21L, 3L, 4L, 5L, 26L), queue())
    }

    @Test fun repeticionCicla() {
        Ui.cycleRepeat(); assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
        Ui.cycleRepeat(); assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
        Ui.cycleRepeat(); assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
    }

    @Test fun ordenar() {
        Ui.setSort(ctx, SortBy.TITLE, true)
        assertEquals("Canción 1", Ui.sorted(list).first().title)
        Ui.setSort(ctx, SortBy.DURATION, false)
        assertEquals(30L, Ui.sorted(list).first().id)
        Ui.setSort(ctx, SortBy.MODIFIED, false)
        assertEquals(1L, Ui.sorted(list).first().id)
        Ui.load(ctx)
        assertEquals(SortBy.MODIFIED, Ui.sortBy)
    }

    /** La base de la versión instalada (solo descargas) debe abrirse sin perder nada. */
    @Test fun migraLaBaseDeLaVersionAnterior() = runBlocking {
        // otra prueba pudo dejar la base abierta
        SonoraDb::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        ctx.deleteDatabase("sonora.db")
        ctx.getDatabasePath("sonora.db").parentFile!!.mkdirs()
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath("sonora.db"), null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `downloads` (`rowId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `videoId` TEXT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `path` TEXT NOT NULL, `thumb` TEXT, `video` INTEGER NOT NULL, `added` INTEGER NOT NULL)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_downloads_videoId_video` ON `downloads` (`videoId`, `video`)")
            db.execSQL("INSERT INTO downloads VALUES (7,'abc','Vieja','Alguien',1000,'/x/y.m4a',NULL,0,5)")
            db.version = 1
        }
        val db = SonoraDb.get(ctx)
        assertEquals("Vieja", db.downloads().list().single().title)
        val id = db.library().insert(Playlist(name = "P", description = "", created = 1))
        db.library().insert(PlaylistItem(playlistId = id, song = testSong(1).ref()))
        db.library().insert(Bookmark(song = testSong(1).ref(), positionMs = 5, created = 1))
    }

    @Test fun referenciasDePlaylist() {
        assertEquals(3L, testSong(3).ref().resolve(list)!!.id)
        val online = OnlineTrack("vid", "Tema", "Canal", 1000, null).song()
        assertEquals(true, online.ref().resolve(list)!!.online)
        assertEquals(null, testSong(99).ref().resolve(list))
    }

    @Test fun letras() {
        val lines = Lyrics.parse("[ar:x]\n[00:12.50]Hola\n[00:05]Antes\n[01:02.300][02:00.00]Coro")
        assertEquals(listOf(5000L, 12500L, 62300L, 120000L), lines.map { it.ms })
        assertEquals("Hola", lines[1].text)
        assertEquals(-1, Lyrics.indexAt(lines, 100))
        assertEquals(1, Lyrics.indexAt(lines, 13000))
        assertEquals("Bohemian Rhapsody" to "Queen", Lyrics.clean("Queen - Bohemian Rhapsody (Official Video Remastered)", "Queen Official"))
        assertEquals("Tema (en vivo)" to "Banda", Lyrics.clean("Tema (en vivo) [Video Oficial]", "Banda - Topic"))
        assertEquals("AC_DC - T_N_T", Downloads.fileBase("AC/DC", "T:N:T"))
        assert(Downloads.fileBase("歌手", "曲".repeat(100) + "🎵".repeat(50)).toByteArray().size <= 160)
        assert(Downloads.fileBase("", "🎵".repeat(100)).toByteArray().size <= 160)
    }

    @Test fun letraReal() {
        assumeTrue(System.getenv("SONORA_LIVE") == "1")
        val found = Lyrics.search("Queen - Bohemian Rhapsody (Official Video)", "Queen Official", 355_000)!!
        assert(Lyrics.parse(found).size > 20) { found.take(200) }
    }
}
