package com.sonora.musica

import android.app.Activity
import android.view.LayoutInflater
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

/** Duración de la bienvenida; desde poco antes del final el video es el logo quieto. */
private const val SPLASH_END_MS = 3000L

/** De morado (abajo a la izquierda) a rojo coral (arriba a la derecha), pasando por magenta. */
private val SplashColors = listOf(Color(0xFF6300F5), Color(0xFFC62376), Color(0xFFFA653A))

/** Colores del fondo del propio video, de izquierda a derecha (medidos en sus fotogramas). */
private val VideoColors = listOf(Color(0xFF6B19A3), Color(0xFF912383), Color(0xFFBC2668), Color(0xFFD53F58), Color(0xFFE75D4F))

private fun ContentDrawScope.drawVideoBand() {
    val half = size.width * 9f / 16f * 1.7f
    val top = size.height / 2 - half
    val layer = Paint()
    drawIntoCanvas { it.saveLayer(Rect(0f, top, size.width, top + half * 2), layer) }
    drawRect(Brush.horizontalGradient(VideoColors), Offset(0f, top), Size(size.width, half * 2))
    drawRect(
        Brush.verticalGradient(0f to Color.Transparent, .3f to Color.Black, .7f to Color.Black, 1f to Color.Transparent, startY = top, endY = top + half * 2),
        Offset(0f, top), Size(size.width, half * 2), blendMode = BlendMode.DstIn
    )
    drawIntoCanvas { it.restore() }
}

@Composable
fun SonoraSplashScreen(onFinished: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current

    // pantalla completa: sin barras del sistema mientras dura
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    // completamente muda: sin audio, sin pedir el foco y sin tocar la música de otras apps
    val player = remember {
        ExoPlayer.Builder(ctx).build().apply {
            volume = 0f
            setAudioAttributes(AudioAttributes.DEFAULT, false)
            trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            setMediaItem(MediaItem.fromUri("android.resource://${ctx.packageName}/${R.raw.splash_sonora}"))
            prepare()
            play()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }

    // el video se muestra recién cuando pinta su primer cuadro; antes se ve el primer fotograma estático
    var firstFrame by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        val l = object : androidx.media3.common.Player.Listener {
            override fun onRenderedFirstFrame() { firstFrame = true }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    // entra a Inicio en cuanto el video llega a 3 s o termina; el tope evita quedarse si no pudiera reproducirse
    LaunchedEffect(player) {
        val start = android.os.SystemClock.uptimeMillis()
        while (player.currentPosition < SPLASH_END_MS && player.playbackState != androidx.media3.common.Player.STATE_ENDED &&
            player.playerError == null && android.os.SystemClock.uptimeMillis() - start < SPLASH_END_MS + 500
        ) delay(16)
        onFinished()
    }

    Box(
        Modifier.fillMaxSize()
            .drawBehind {
                drawRect(Brush.linearGradient(SplashColors, start = Offset(0f, size.height / 2 + size.width * .3f), end = Offset(size.width, size.height / 2 - size.width * .3f)))
            }
            // alrededor del video el fondo toma sus mismos colores, para que no se note dónde empieza
            .drawWithContent {
                drawVideoBand()
                drawContent()
            }
            .clickable(interactionSource = null, indication = null) {},
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                // los bordes de arriba y abajo se desvanecen en el degradado
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        Brush.verticalGradient(0f to Color.Transparent, .28f to Color.Black, .72f to Color.Black, 1f to Color.Transparent),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            // el primer fotograma se ve de inmediato, mientras el video se prepara
            Image(painterResource(R.drawable.splash_frame), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            AndroidView(
                factory = { context ->
                    (LayoutInflater.from(context).inflate(R.layout.splash_player, null) as PlayerView).apply {
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        this.player = player
                    }
                },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (firstFrame) 1f else 0f }
            )
        }
    }
}
