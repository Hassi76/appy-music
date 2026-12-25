package com.halo.music.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import com.halo.music.HaloApp
import com.halo.music.library.Song
import com.halo.music.player.MixView
import kotlin.math.cos
import kotlin.math.sin

/**
 * Four colours from the cover, drifting through each other. Drawn as soft radial washes, so it
 * needs no blur and costs far less than one. The paths follow BitChord's mesh: speeds that never
 * line up, so it does not visibly loop.
 */
@Composable
fun MeshGradient(song: Song, moving: Boolean, modifier: Modifier = Modifier, beat: () -> Float = { 0f }) {
    val art = HaloApp.get().artwork
    val targets by produceState(listOf(Color(0xFF3A1C71), Color(0xFFD76D77), Color(0xFF2B5876), Color(0xFF8A5A3C)), song.albumId) { value = art.meshOf(song) }
    val colors = targets.map { animateColorAsState(it, tween(1_400)).value }
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) withFrameNanos { phase += (it - last) / 1e9f * 0.22f; last = it }
    }
    Canvas(modifier) {
        drawRect(Color(colors[0].red * 0.34f, colors[0].green * 0.34f, colors[0].blue * 0.34f))
        val spots = listOf(
            Offset(0.24f + 0.20f * sin(phase), 0.20f + 0.13f * cos(phase * 1.27f)),
            Offset(0.80f + 0.18f * cos(phase * 0.83f), 0.34f + 0.16f * sin(phase * 1.11f)),
            Offset(0.22f + 0.17f * cos(phase * 1.31f), 0.72f + 0.14f * sin(phase * 0.71f)),
            Offset(0.78f + 0.20f * sin(phase * 0.93f), 0.86f + 0.12f * cos(phase * 1.43f)),
        )
        val pulse = 1f + 0.07f * beat()
        spots.forEachIndexed { i, at ->
            val center = Offset(at.x * size.width, at.y * size.height)
            val radius = size.height * (0.46f + 0.05f * i) * pulse
            drawCircle(Brush.radialGradient(0f to colors[i].copy(alpha = 0.95f), 0.45f to colors[i].copy(alpha = 0.5f), 1f to colors[i].copy(alpha = 0f), center = center, radius = radius), radius, center)
        }
    }
}

/** The next song's room, spreading out from behind the cover as the mix goes on. */
@Composable
fun MixAmbient(mix: MixView, modifier: Modifier = Modifier) {
    // After the handoff the page behind is already the new song's.
    Box(modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val p = mix.progress
        val radius = size.height * 1.15f * p.coerceAtLeast(0.001f)
        drawRect(Brush.radialGradient(0f to Color.Black, 0.55f to Color.Black, 1f to Color.Transparent, center = Offset(size.width / 2, size.height * 0.36f), radius = radius), blendMode = BlendMode.DstIn)
    }) { MeshGradient(mix.to, true, Modifier.fillMaxSize()) }
}

/** Text with a band of light running through it. */
@Composable
fun ShimmerLabel(text: String, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier) {
    val time = frameSeconds()
    Label(text, style, Color.White, modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val x = ((time.value * 0.55f) % 1.4f - 0.2f) * size.width
        drawRect(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White, Color.White.copy(alpha = 0.55f)), Offset(x - size.width * 0.25f, 0f), Offset(x + size.width * 0.25f, 0f)), blendMode = BlendMode.DstIn)
    }, align = TextAlign.Center)
}
