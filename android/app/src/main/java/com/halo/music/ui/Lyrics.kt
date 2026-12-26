package com.halo.music.ui

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.drawText
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.library.Settings
import com.halo.music.library.Song
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.sin

class SongLyrics(val source: String, val lines: List<LyricLine>, val timed: Boolean)

private val Stamp = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

private fun fromFile(raw: String): SongLyrics {
    val timed = raw.lines().flatMap { line ->
        val text = line.replace(Stamp, "").trim()
        Stamp.findAll(line).map { m ->
            val (min, sec, frac) = m.destructured
            LyricLine(min.toLong() * 60_000 + sec.toLong() * 1000 + (frac.padEnd(3, '0').take(3).toLongOrNull() ?: 0), text)
        }.toList()
    }.filter { it.text.isNotEmpty() }.sortedBy { it.timeMs }
    if (timed.isNotEmpty()) return SongLyrics("In the file", timed, true)
    return SongLyrics("In the file", raw.lines().map { LyricLine(0, it.trim()) }, false)
}

/** The file's own lyrics first, then BitChord's sources, all asked at once and taken in order of quality. */
object LyricsFinder {
    private val found = ConcurrentHashMap<Long, SongLyrics>()

    suspend fun find(song: Song, settings: Settings): SongLyrics? {
        val key = song.id * 31 + settings.lyricsOff.hashCode() + if (settings.online) 1 else 0
        found[key]?.let { return it }
        // The tags are only readable once the file is open, a moment after the song starts.
        repeat(if (song.remoteId != null) 1 else if (settings.online) 4 else 10) {
            HaloApp.get().player.embeddedLyrics()?.let { raw -> return fromFile(raw).also { found[key] = it } }
            delay(150)
        }
        if (!settings.online) return null
        val asked = LyricsSource.offered.filter { it.name !in settings.lyricsOff }.toSet()
        val result = runCatching {
            LyricsRepository.lyrics(
                videoId = song.remoteId?.takeUnless(com.halo.music.online.Sources::isSource) ?: "local-${song.id}", title = song.title, artist = song.artist, durationMs = song.durationMs,
                album = song.album.takeIf { song.remoteId == null && it != "Unknown Album" }, sources = asked, prioritizeSyllableSync = settings.wordLyrics,
            )
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() ?: return null
        val timed = result.lines.any { it.timeMs > 0 }
        return SongLyrics(result.source.label, result.lines, timed).also { found[key] = it }
    }
}

@Composable
fun LyricsPane(song: Song, settings: Settings) {
    val player = HaloApp.get().player
    val state by produceState<Result<SongLyrics?>?>(null, song, settings.online, settings.lyricsOff, settings.wordLyrics) {
        value = null
        value = Result.success(LyricsFinder.find(song, settings))
    }
    val lyrics = state?.getOrNull()
    if (state == null) return SearchingLyrics()
    if (lyrics == null || lyrics.lines.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(40.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Label("No Lyrics", Type.Title)
            Label("Not in the file, and none of the online sources had them.", Type.Body, palette.dim, Modifier.padding(top = 6.dp), 3, androidx.compose.ui.text.style.TextAlign.Center)
        }
        return
    }
    // One clock for the whole pane, read only while the line being sung is drawn. It runs on the
    // screen's own time and is eased toward the player's, whose position arrives in small steps.
    val clock = remember { mutableLongStateOf(player.positionMs) }
    LaunchedEffect(song, settings.lyricsOffsetMs, settings.lyricMotion) {
        var at = player.positionMs.toDouble()
        var last = 0L
        while (true) {
            if (!settings.lyricMotion) { delay(60); at = player.positionMs.toDouble() }
            else withFrameMillis { frame ->
                val step = if (last == 0L) 0L else (frame - last).coerceIn(0, 100)
                last = frame
                val real = player.positionMs.toDouble()
                val guess = if (player.now.value.playing) at + step else real
                at = if (abs(real - guess) > 220) real else guess + (real - guess) * 0.08
            }
            clock.longValue = at.toLong() + settings.lyricsOffsetMs
        }
    }
    val lines = lyrics.lines
    val now by remember(lines) { derivedStateOf { if (!lyrics.timed) -1 else lines.indexOfLast { it.timeMs <= clock.longValue + 120 } } }
    val scroll = rememberLazyListState()
    // A finger on the list holds it still, and for a moment after. The page's own scrolling does not count.
    val finger by scroll.interactionSource.collectIsDraggedAsState()
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(finger) { if (finger) held = true else if (held) { delay(2_600); held = false } }
    LaunchedEffect(now, held) {
        if (now < 0 || held) return@LaunchedEffect
        val rest = scroll.layoutInfo.viewportSize.height * 0.18f
        val line = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.index == now }
        if (line != null) scroll.animateScrollBy(line.offset - rest, tween(620, easing = GLIDE)) else scroll.animateScrollToItem(now, -rest.toInt())
    }
    val base = if (lyrics.timed) Type.Lyric else Type.Title
    val style = remember(base, settings.lyricSize) { base.copy(fontSize = base.fontSize * settings.lyricSize, lineHeight = base.lineHeight * settings.lyricSize, color = Color.White) }

    LazyColumn(Modifier.fillMaxSize().fadeEdges(), scroll, PaddingValues(start = 28.dp, end = 28.dp, top = 26.dp, bottom = 320.dp)) {
        itemsIndexed(lines, key = { i, _ -> i }, contentType = { _, line -> if (line.isGap) 0 else 1 }) { index, line ->
            val away = if (now < 0) 0 else abs(index - now)
            val active = index == now
            // All three are read while drawing, so a change of line moves layers and lays nothing out again.
            val focus = animateFloatAsState(if (active || !lyrics.timed) 1f else 0f, tween(420, easing = GLIDE))
            val fade = animateFloatAsState(if (active || !lyrics.timed) 1f else (0.46f - away * 0.05f).coerceAtLeast(0.16f), tween(360))
            val soft = animateFloatAsState(if (!settings.lyricBlur || held || active || !lyrics.timed) 0f else (away * 1.1f).coerceAtMost(4.4f), tween(420))
            Column(
                Modifier.fillMaxWidth()
                    .graphicsLayer {
                        val s = 0.95f + 0.05f * focus.value
                        scaleX = s; scaleY = s; transformOrigin = TransformOrigin(0f, 0.5f)
                        // In whole steps: a new blur is only made when it would look different.
                        val r = soft.value.roundToInt().dp.toPx()
                        renderEffect = if (r > 0f) androidx.compose.ui.graphics.BlurEffect(r, r, androidx.compose.ui.graphics.TileMode.Decal) else null
                    }
                    .then(if (lyrics.timed) Modifier.clickable(null, null) { player.scrubTo(line.timeMs) } else Modifier)
                    .padding(vertical = if (lyrics.timed) 11.dp else 4.dp),
            ) {
                if (line.isGap) { if (active) GapDots(clock, line.timeMs, lines.getOrNull(index + 1)?.timeMs ?: (line.timeMs + 4_000)) else Box(Modifier.height(8.dp)) }
                else LyricText(line, clock, style, singing = active && line.isWordSynced && settings.lyricMotion, glow = !settings.autoOptimise || settings.glassMode == 0) { fade.value }
                line.background?.let { Label(it.text, Type.Headline, Color.White, Modifier.padding(top = 4.dp).graphicsLayer { alpha = fade.value * 0.62f }, lines = 4) }
            }
        }
        item { Label("Lyrics: ${lyrics.source}", Type.Caption, palette.dim, Modifier.padding(top = 26.dp)) }
    }
}

/** How the page glides: away quickly, and a long settle. */
private val GLIDE = androidx.compose.animation.core.CubicBezierEasing(0.3f, 0.05f, 0.15f, 1f)

/** Where a word was laid out. One that wraps has a piece on each row. */
private class Piece(val word: Int, val box: androidx.compose.ui.geometry.Rect, val from: Float, val to: Float)

private fun pieces(line: LyricLine, layout: androidx.compose.ui.text.TextLayoutResult): List<Piece> = line.words.indices.flatMap { w ->
    val span = line.wordSpans[w].let { it.first.coerceAtLeast(0)..it.last.coerceAtMost(layout.layoutInput.text.length - 1) }
    if (span.isEmpty()) return@flatMap emptyList()
    val length = span.last - span.first + 1f
    span.groupBy { layout.getLineForOffset(it) }.values.map { chars ->
        val boxes = chars.map(layout::getBoundingBox)
        Piece(w, androidx.compose.ui.geometry.Rect(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom }), (chars.first() - span.first) / length, (chars.last() + 1 - span.first) / length)
    }
}

/**
 * One line of the song. Sung or not it is the same text, laid out once, so nothing shifts as its turn
 * comes. While it is sung each word fills from left to right, lifts while it lasts and glows when it is
 * held: all painted from that one layout, with no layer of its own for any word.
 */
@Composable
private fun LyricText(line: LyricLine, clock: State<Long>, style: TextStyle, singing: Boolean, glow: Boolean, fade: () -> Float) {
    var layout by remember(line, style) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val parts = remember(line, layout, singing) { layout?.takeIf { singing }?.let { pieces(line, it) } }
    BasicText(line.text, Modifier.graphicsLayer { alpha = if (singing) 1f else fade() }.drawWithContent {
        val text = layout
        if (parts == null || text == null) return@drawWithContent drawContent()
        val t = clock.value
        val edge = 18.dp.toPx()
        parts.forEach { p ->
            val word = line.words[p.word]
            val lift = line.wordLift(p.word, t)
            val whole = (word.charsSungAt(t) / word.text.length.coerceAtLeast(1)).coerceIn(0f, 1f)
            val sung = ((whole - p.from) / (p.to - p.from).coerceAtLeast(0.001f)).coerceIn(0f, 1f)
            val rise = lift * 4.dp.toPx()
            translate(top = -rise) {
                clipRect(p.box.left - 3f, p.box.top - 8f, p.box.right + 3f, p.box.bottom + 8f) {
                    if (sung < 1f) drawText(text, Color.White.copy(alpha = 0.36f))
                    if (sung > 0f) {
                        val x = p.box.left + (p.box.width + edge) * sung
                        if (sung >= 1f) drawText(text, Color.White) else drawText(text, Brush.horizontalGradient(0f to Color.White, 1f to Color.Transparent, startX = x - edge, endX = x))
                    }
                }
                val kept = ((word.endMs - word.startMs - 700) / 1_300f).coerceIn(0f, 1f)
                if (glow && kept > 0f && lift > 0.05f) clipRect(p.box.left - 24f, p.box.top - 24f, p.box.left + p.box.width * sung + 12f, p.box.bottom + 24f) {
                    drawText(text, Color.White.copy(alpha = 0.5f * lift), shadow = androidx.compose.ui.graphics.Shadow(Color.White.copy(alpha = 0.5f * kept * lift), Offset.Zero, 22f))
                }
            }
        }
    }, style, onTextLayout = { layout = it })
}

/** Three dots that breathe and fill through an instrumental break. */
@Composable
private fun GapDots(clock: State<Long>, from: Long, to: Long) {
    Row(Modifier.padding(vertical = 10.dp).graphicsLayer {
        val s = 1f + 0.10f * sin(clock.value / 420f)
        scaleX = s; scaleY = s; transformOrigin = TransformOrigin(0f, 0.5f)
    }, Arrangement.spacedBy(9.dp)) {
        repeat(3) { i ->
            Box(Modifier.size(13.dp).drawBehind {
                val through = ((clock.value - from).toFloat() / (to - from).coerceAtLeast(1)).coerceIn(0f, 1f)
                drawCircle(Color.White.copy(alpha = 0.25f + 0.75f * (through * 3 - i).coerceIn(0f, 1f)))
            })
        }
    }
}

@Composable
private fun SearchingLyrics() {
    val time = frameSeconds()
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 30.dp), Arrangement.spacedBy(20.dp)) {
        listOf(0.8f, 0.55f, 0.9f, 0.65f, 0.75f).forEachIndexed { i, width ->
            Box(Modifier.fillMaxWidth(width).height(24.dp).drawBehind {
                val x = ((time.value * 0.7f - i * 0.12f) % 1.6f) * size.width
                drawRoundRect(Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.10f)), x - size.width * 0.4f, x + size.width * 0.4f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx()))
            })
        }
    }
}

/** Fades a list out at both ends instead of cutting it. */
internal fun Modifier.fadeEdges() = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.05f to Color.Black, 0.88f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
}
