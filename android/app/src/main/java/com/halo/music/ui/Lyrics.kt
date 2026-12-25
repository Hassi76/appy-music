package com.halo.music.ui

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
    // One clock for the whole pane. Only the line being sung reads it while drawing.
    val clock = remember { mutableLongStateOf(player.positionMs) }
    LaunchedEffect(song, settings.lyricsOffsetMs, settings.lyricMotion) {
        while (true) {
            if (!settings.lyricMotion) delay(60) else withFrameMillis { }
            clock.longValue = player.positionMs + settings.lyricsOffsetMs
        }
    }
    val lines = lyrics.lines
    val now by remember(lines) { derivedStateOf { if (!lyrics.timed) -1 else lines.indexOfLast { it.timeMs <= clock.longValue + 120 } } }
    val scroll = rememberLazyListState()
    LaunchedEffect(now) { if (now >= 0 && !scroll.isScrollInProgress) scroll.animateScrollToItem(now, -110) }
    val touched by remember { derivedStateOf { scroll.isScrollInProgress } }
    val base = if (lyrics.timed) Type.Lyric else Type.Title
    val style = base.copy(fontSize = base.fontSize * settings.lyricSize, lineHeight = base.lineHeight * settings.lyricSize)

    LazyColumn(Modifier.fillMaxSize().fadeEdges(), scroll, PaddingValues(start = 28.dp, end = 28.dp, top = 26.dp, bottom = 240.dp)) {
        itemsIndexed(lines) { index, line ->
            val away = if (now < 0) 0 else abs(index - now)
            val active = index == now
            // Lines ease into place one after another, nearest first.
            val focus by animateFloatAsState(if (active || !lyrics.timed) 1f else 0f, spring(0.82f, 190f))
            val fade by animateFloatAsState(if (active || !lyrics.timed) 1f else (0.42f - away * 0.045f).coerceAtLeast(0.14f), tween(320))
            val soft by animateFloatAsState(if (!settings.lyricBlur || touched || active || !lyrics.timed) 0f else (away * 1.3f).coerceAtMost(6.5f), tween(380))
            Column(
                Modifier.fillMaxWidth()
                    .graphicsLayer {
                        val s = 0.95f + 0.05f * focus
                        scaleX = s; scaleY = s; transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .then(if (soft > 0.3f) Modifier.blur(soft.dp, BlurredEdgeTreatment.Unbounded) else Modifier)
                    .then(if (lyrics.timed) Modifier.clickable(null, null) { player.scrubTo(line.timeMs) } else Modifier)
                    .padding(vertical = if (lyrics.timed) 11.dp else 4.dp),
            ) {
                when {
                    line.isGap -> if (active) GapDots(clock, line.timeMs, lines.getOrNull(index + 1)?.timeMs ?: (line.timeMs + 4_000)) else Box(Modifier.height(8.dp))
                    active && line.isWordSynced && settings.lyricMotion -> SungLine(line, clock, style)
                    else -> Label(line.text, style, Color.White, Modifier.graphicsLayer { alpha = fade }, lines = 10)
                }
                line.background?.let { Label(it.text, Type.Headline, Color.White, Modifier.padding(top = 4.dp).graphicsLayer { alpha = fade * 0.62f }, lines = 4) }
            }
        }
        item { Label("Lyrics: ${lyrics.source}", Type.Caption, palette.dim, Modifier.padding(top = 26.dp)) }
    }
}

/** Every word fills from left to right as it is sung, lifts while it lasts, and glows when it is held. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SungLine(line: LyricLine, clock: State<Long>, style: TextStyle) {
    FlowRow {
        line.words.forEachIndexed { index, word ->
            // A provider that splits inside a word leaves no space after the piece.
            val span = line.wordSpans[index]
            val spaced = line.text.getOrNull(span.last + 1)?.isWhitespace() ?: false
            SungWord(line, index, word, if (spaced) word.text + " " else word.text, clock, style)
        }
    }
}

@Composable
private fun SungWord(line: LyricLine, index: Int, word: LyricWord, text: String, clock: State<Long>, style: TextStyle) {
    val held = ((word.endMs - word.startMs - 700) / 1_300f).coerceIn(0f, 1f)
    Box(Modifier.graphicsLayer {
        val lift = line.wordLift(index, clock.value)
        translationY = -lift * 5.dp.toPx()
        val s = 1f + 0.05f * lift * held
        scaleX = s; scaleY = s
    }) {
        Label(text, style, Color.White.copy(alpha = 0.36f))
        val glow = if (held > 0f) style.copy(shadow = androidx.compose.ui.graphics.Shadow(Color.White.copy(alpha = 0.55f * held), Offset.Zero, 26f)) else style
        Label(text, glow, Color.White, Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            val sung = (word.charsSungAt(clock.value) / word.text.length.coerceAtLeast(1)).coerceIn(0f, 1f)
            if (sung <= 0f) return@drawWithContent
            drawContent()
            if (sung < 1f) {
                val edge = 16.dp.toPx()
                val x = (size.width + edge) * sung
                drawRect(Brush.horizontalGradient(0f to Color.Black, 1f to Color.Transparent, startX = x - edge, endX = x), blendMode = BlendMode.DstIn)
            }
        })
    }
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
