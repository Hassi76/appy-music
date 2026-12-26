package com.halo.music.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.halo.music.library.Artwork
import com.halo.music.library.Song
import com.halo.music.library.rememberCover
import com.halo.music.library.rememberCoverColors
import com.kyant.shapes.RoundedRectangle

@Composable
fun Label(
    text: String,
    style: TextStyle = Type.Body,
    color: Color = palette.text,
    modifier: Modifier = Modifier,
    lines: Int = 1,
    align: TextAlign = TextAlign.Unspecified,
) = BasicText(text, modifier, style.copy(color = color, textAlign = align), maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
fun Glyph(icon: ImageVector, size: Dp = 22.dp, color: Color = palette.text, modifier: Modifier = Modifier) =
    Image(icon, contentDescription = null, modifier.size(size), colorFilter = ColorFilter.tint(color))

/** An icon that turns into another by shrinking away as the new one springs up. */
@Composable
fun SwapGlyph(icon: ImageVector, size: Dp, color: Color = palette.text) {
    if (LocalCalm.current) return Glyph(icon, size, color)
    androidx.compose.animation.AnimatedContent(icon, transitionSpec = {
        (scaleIn(spring(0.55f, 480f), 0.4f) + fadeIn(tween(110))) togetherWith (scaleOut(tween(120), 0.4f) + fadeOut(tween(90)))
    }, label = "swap") { Glyph(it, size, color) }
}

/** An icon that hops when it becomes the chosen one. */
@Composable
fun HopGlyph(icon: ImageVector, on: Boolean, size: Dp, color: Color) {
    val hop = remember { androidx.compose.animation.core.Animatable(1f) }
    val calm = LocalCalm.current
    var was by remember { androidx.compose.runtime.mutableStateOf(on) }
    androidx.compose.runtime.LaunchedEffect(on) {
        if (on && !was && !calm) { hop.animateTo(0.82f, tween(70)); hop.animateTo(1f, spring(0.42f, 420f)) }
        was = on
    }
    Glyph(icon, size, color, Modifier.graphicsLayer { scaleX = hop.value; scaleY = hop.value; translationY = (hop.value - 1f) * -14.dp.toPx() })
}

/** Presses down a little, like everything that opens something. */
@Composable
fun Modifier.press(onLong: (() -> Unit)? = null, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (down) 0.96f else 1f, spring(0.63f, 511f))
    val haptics = LocalHapticFeedback.current
    return graphicsLayer { scaleX = scale; scaleY = scale }.combinedClickable(
        source, indication = null, onClick = onClick,
        onLongClick = onLong?.let { { haptics.performHapticFeedback(HapticFeedbackType.LongPress); it() } },
    )
}

/** Cover art, or a colour of its own with a note on it when the file carries none. */
@Composable
fun Cover(song: Song?, px: Int, modifier: Modifier = Modifier, corner: Dp = 8.dp, border: Boolean = true) {
    val cover by rememberCover(song, px)
    val shape = remember(corner) { RoundedRectangle(corner) }
    val hairline = if (palette.dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.08f)
    Box(modifier.clip(shape)) {
        val image = cover
        if (image != null) {
            Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            val colors = remember(song?.album) { Artwork.placeholderColors(song?.album ?: "") }
            Box(
                Modifier.fillMaxSize().background(Brush.linearGradient(listOf(colors.vivid, colors.base))),
                Alignment.Center,
            ) {
                Image(Icons.Note, null, Modifier.fillMaxSize(0.42f), colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.75f)))
            }
        }
        if (border) Box(Modifier.fillMaxSize().drawBehind {
            drawRoundRect(hairline, size = size, cornerRadius = CornerRadius(corner.toPx()),
                style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
        })
    }
}

@Composable
fun SectionTitle(text: String, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(null, null, onClick = onClick) else Modifier)
            .padding(start = 20.dp, end = 20.dp, top = 26.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(text, Type.Title)
        if (onClick != null) Glyph(Icons.Chevron, 16.dp, palette.dim, Modifier.padding(start = 3.dp))
    }
}

/** Four bars that dance while the song on this row is the one playing. */
@Composable
fun PlayingBars(moving: Boolean, color: Color, modifier: Modifier = Modifier) {
    val time = if (moving) frameSeconds() else null
    Box(modifier.drawBehind {
        val t = time?.value ?: 0f
        val width = size.width / 7
        repeat(4) { i ->
            val level = if (time == null) 0.25f
            else 0.3f + 0.7f * kotlin.math.abs(kotlin.math.sin(t * (4.1f + i * 1.3f) + i * 1.7f))
            val h = size.height * level
            drawRoundRect(color, Offset(i * width * 2, (size.height - h) / 2), Size(width, h), CornerRadius(width / 2))
        }
    })
}

@Composable
fun SongRow(
    song: Song,
    onClick: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    current: Boolean = false,
    playing: Boolean = false,
    number: Int? = null,
    subtitle: String? = song.artist,
    line: Boolean = true,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val inset = if (number != null) 34.dp else 60.dp
    val colour = palette.line
    Row(
        modifier.fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onMore, interactionSource = null, indication = null)
            .drawBehind {
                if (line) drawLine(colour, Offset((20.dp + inset).toPx(), size.height), Offset(size.width - 20.dp.toPx(), size.height), 0.7.dp.toPx())
            }
            .padding(start = 20.dp, end = 8.dp)
            .height(if (number != null && subtitle == null) 50.dp else 60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Box(Modifier.width(inset)) {
                if (current) PlayingBars(playing, palette.accent, Modifier.size(18.dp, 14.dp))
                else Label("$number", Type.Body, palette.dim)
            }
        } else {
            Box(Modifier.padding(end = 12.dp).size(48.dp), Alignment.Center) {
                Cover(song, Artwork.THUMB, Modifier.fillMaxSize(), 7.dp)
                if (current) {
                    Box(Modifier.fillMaxSize().clip(RoundedRectangle(7.dp)).background(Color.Black.copy(alpha = 0.5f)))
                    PlayingBars(playing, Color.White, Modifier.size(20.dp, 16.dp))
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Label(song.title, Type.Body, if (current) palette.accent else palette.text)
            if (subtitle != null) Label(subtitle, Type.Callout, palette.dim)
        }
        trailing()
        Box(
            Modifier.size(44.dp).clickable(null, null, role = Role.Button, onClick = onMore)
                .semantics { contentDescription = "More for ${song.title}" },
            Alignment.Center,
        ) { Glyph(Icons.More, 18.dp, palette.dim) }
    }
}

/** A cover with two lines under it, for shelves and grids. */
@Composable
fun CoverCard(
    song: Song?, title: String, subtitle: String, modifier: Modifier = Modifier,
    round: Boolean = false, onLong: (() -> Unit)? = null, onClick: () -> Unit,
) {
    Column(modifier.press(onLong, onClick), horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start) {
        Cover(song, Artwork.CARD, Modifier.fillMaxWidth().aspectRatio(1f).then(if (round) Modifier.clip(CircleShape) else Modifier),
            corner = if (round) 0.dp else 12.dp, border = !round)
        Spacer(Modifier.height(7.dp))
        Label(title, Type.Callout)
        if (subtitle.isNotEmpty()) Label(subtitle, Type.Callout, palette.dim)
    }
}

/** The cover's colours, crossfading as the song changes. */
@Composable
fun rememberPageColor(song: Song?, amount: Float = 1f): Color {
    val colors by rememberCoverColors(song)
    val target = lerp(Color.Black, colors.base, amount)
    return androidx.compose.animation.animateColorAsState(target, tween(600)).value
}

@Composable
fun Fading(key: Any?, modifier: Modifier = Modifier, content: @Composable (Any?) -> Unit) =
    Crossfade(key, modifier, tween(300), label = "fading") { content(it) }

/** Seconds since this first appeared, ticking once a frame. */
@Composable
fun frameSeconds(): androidx.compose.runtime.State<Float> = androidx.compose.runtime.produceState(0f) {
    val start = androidx.compose.runtime.withFrameNanos { it }
    while (true) androidx.compose.runtime.withFrameNanos { value = (it - start) / 1e9f }
}

fun Long.asClock(): String {
    val s = (this / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun count(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
