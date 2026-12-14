package com.sonora.musica

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Dibuja cada pantalla y la guarda en build/pantallas para revisarla. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w392dp-h830dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun shot(name: String, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Color.Black, surface = Color.Black)) {
                Surface(Modifier.fillMaxSize(), color = Color.Black) { content() }
            }
        }
        rule.mainClock.advanceTimeBy(1500)
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            val dir = File("build/pantallas").apply { mkdirs() }
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    private fun prepare(): ExoPlayer {
        Core.context = rule.activity
        val songs = listOf("Cielo de papel", "Marea alta", "Luz de enero", "Camino al sur", "Ruido blanco")
            .mapIndexed { i, t -> testSong(i + 1L, t).copy(folder = if (i < 3) "Music" else "Download") }
        lateinit var player: ExoPlayer
        rule.runOnUiThread {
            player = ExoPlayer.Builder(rule.activity).build()
            Ui.device = songs
            Ui.loaded = true
            Ui.attach(player)
            Ui.play(songs, 0, false)
            player.pause()
            Ui.playlists = listOf(Playlist(1, "Para manejar", "Las de siempre", 0))
            Ui.playlistItems = songs.take(3).mapIndexed { i, s -> PlaylistItem(i + 1L, 1, s.ref()) }
        }
        return player
    }

    private val nav = Nav({}, {}, {}, "Biblioteca")

    @Test fun biblioteca() { prepare(); shot("biblioteca") { LibraryScreen(nav) } }
    @Test fun reproductor() { prepare(); shot("reproductor") { NowPlaying({}, nav) {} } }
    @Test fun herramientas() { prepare(); shot("herramientas") { ToolsSheet(nav, {}, {}) {} } }
    @Test fun cola() { prepare(); shot("cola") { QueueSheet() } }
    @Test fun playlist() { prepare(); shot("playlist") { PlaylistScreen(1, nav) } }
    @Test fun coche() { prepare(); shot("coche") { CarMode {} } }
    @Test fun inicio() { prepare(); shot("inicio") { HomeScreen(nav) } }
    @Test fun listas() { prepare(); shot("listas") { PlaylistsScreen(nav) } }
    @Test fun buscar() { prepare(); shot("buscar") { OnlineSearch.online = true; SearchScreen(nav) } }
    @Test fun importar() { prepare(); shot("importar") { ImportScreen(nav) } }
    @Test fun ajustes() { prepare(); shot("ajustes") { SettingsScreen(nav) } }
    @Test fun perfil() { prepare(); shot("perfil") { ProfileSheet {} } }
    @Test fun principal() { prepare(); shot("principal") { MainScaffold() } }
}
