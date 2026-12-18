package com.sonora.musica

import android.app.Activity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/** Duración total de la animación antes de pasar a Inicio. */
private const val SPLASH_END_MS = 1800L

/** Igual que `splash_window`: de morado (abajo a la izquierda) a coral (arriba a la derecha), pasando por magenta. */
private val SplashColors = listOf(Color(0xFF6300F5), Color(0xFFC62376), Color(0xFFFA653A))

/** Barras del ecualizador/ondas: altura relativa de cada una. */
private val WaveHeights = floatArrayOf(.45f, .8f, 1f, .65f, .9f, .5f)

@Composable
fun SonoraSplashScreen(onFinished: () -> Unit) {
    val view = LocalView.current

    // pantalla completa: sin barras del sistema mientras dura
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    val scale = remember { Animatable(.85f) }
    val alpha = remember { Animatable(0f) }
    val textAlpha = remember { Animatable(0f) }
    val bars = remember { Animatable(0f) }      // 0..1: las barras crecen
    val breathe = remember { Animatable(1f) }   // respiración final

    LaunchedEffect(Unit) {
        coroutineScope {
            launch2 { alpha.animateTo(1f, tween(450, easing = FastOutSlowInEasing)) }
            launch2 { scale.animateTo(1f, spring(dampingRatio = .55f, stiffness = Spring.StiffnessLow)) }
            launch2 { bars.animateTo(1f, tween(800, delayMillis = 100, easing = FastOutSlowInEasing)) }
            launch2 { textAlpha.animateTo(1f, tween(500, delayMillis = 450, easing = FastOutSlowInEasing)) }
            launch2 {
                delay(900)
                breathe.animateTo(1.05f, tween(400, easing = FastOutSlowInEasing))
                breathe.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
            }
            delay(SPLASH_END_MS)
        }
        onFinished()
    }

    Box(
        Modifier.fillMaxSize()
            .drawBehind {
                drawRect(Brush.linearGradient(SplashColors, start = Offset(0f, size.height), end = Offset(size.width, 0f)))
            }
            .clickable(interactionSource = null, indication = null) {},
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.graphicsLayer {
                val s = scale.value * breathe.value
                scaleX = s; scaleY = s; this.alpha = alpha.value
            },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Canvas(Modifier.size(width = 120.dp, height = 84.dp)) {
                val n = WaveHeights.size
                val w = size.width / (n * 2 - 1)
                for (i in 0 until n) {
                    // cada barra arranca un poco después que la anterior
                    val p = ((bars.value * (n + 2) - i) / 3f).coerceIn(0f, 1f)
                    val h = size.height * WaveHeights[i] * p
                    val x = i * 2 * w + w / 2
                    drawLine(Color.White, Offset(x, (size.height - h) / 2), Offset(x, (size.height + h) / 2), strokeWidth = w, cap = StrokeCap.Round)
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(
                "sonora",
                color = Color.White,
                style = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp),
                modifier = Modifier.graphicsLayer { this.alpha = textAlpha.value }
            )
        }
    }
}

private fun kotlinx.coroutines.CoroutineScope.launch2(block: suspend () -> Unit) = async { block() }
