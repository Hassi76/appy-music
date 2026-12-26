package com.halo.music.ui

import kotlin.math.roundToInt
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.asImageBitmap
import android.graphics.Bitmap
import android.media.AudioManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.rememberCoroutineScope
import com.halo.music.glass.recordFor
import com.halo.music.glass.LocalGlass
import com.halo.music.glass.GlassMode
import com.halo.music.automix.BeatPhase
import kotlinx.coroutines.launch
import kotlin.math.exp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.glass.OilLens
import com.halo.music.glass.melt
import com.halo.music.glass.oilLensSupported
import com.halo.music.library.Artwork
import com.halo.music.library.Song
import com.halo.music.library.rememberCover
import com.halo.music.library.rememberCoverColors
import com.halo.music.player.MixView
import com.halo.music.player.Repeat
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.delay
import kotlin.math.abs

private enum class Pane { ART, LYRICS, QUEUE }

@Composable
fun NowPlayingScreen(data: PageData, onDrag: (Float) -> Unit, onDragEnd: (Float) -> Unit) = OnArtwork {
    val song = data.now.song ?: return@OnArtwork
    val player = HaloApp.get().player
    val mix by player.mix.collectAsState()
    var pane by rememberSaveable { mutableStateOf(Pane.ART) }
    val backdrop = rememberLayerBackdrop()
    val settings = data.user.settings
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(settings.keepAwake) { view.keepScreenOn = settings.keepAwake; onDispose { view.keepScreenOn = false } }

    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
            detectVerticalDragGestures(
                onDragStart = { tracker.resetTracking() },
                onDragEnd = { onDragEnd(tracker.calculateVelocity().y) },
                onDragCancel = { onDragEnd(0f) },
            ) { change, amount ->
                tracker.addPosition(change.uptimeMillis, change.position)
                onDrag(amount)
            }
        },
    ) {
        val found by produceState<String?>(null, song.id, settings.online, settings.onlineCanvas, settings.canvasOnMobile) {
            value = null
            if (settings.online && settings.onlineCanvas && (settings.canvasOnMobile || !HaloApp.get().youtube.metered())) value = com.halo.music.online.OnlineCanvas.find(song)
        }
        val canvas = data.user.canvases[song.id] ?: found
        // Lyrics and the queue are read over it, so there the whole video goes soft and dim.
        val reading by animateFloatAsState(if (pane == Pane.ART) 0f else 1f, tween(420))
        // The cover stays until the video is really showing.
        var live by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().recordFor(backdrop, LocalGlass.current.mode != GlassMode.OFF)) {
            Backdrop(song, data)
            mix?.let { m -> if (settings.mixAmbient && settings.backdrop != 3 && m.to.id != song.id) MixAmbient(m, Modifier.fillMaxSize()) }
        }
        if (canvas != null) {
            CanvasVideo(canvas, data.now.playing, Modifier.fillMaxSize().melt(if (!settings.blurEdges) 0f else settings.canvasBlur, { reading })) { live = it }
            if (live) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.22f + 0.24f * reading), 0.35f to Color.Black.copy(alpha = 0.42f * reading), 0.6f to Color.Black.copy(alpha = 0.16f + 0.3f * reading), 1f to Color.Black.copy(alpha = 0.62f))))
        }
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.padding(top = 6.dp, bottom = 4.dp).size(38.dp, 5.dp).clip(Capsule()).background(Color.White.copy(alpha = 0.4f)))
            Crossfade(pane, Modifier.weight(1f), tween(260)) { shown ->
                when (shown) {
                    Pane.ART -> ArtPane(song, data, mix, backdrop, canvas != null && live)
                    else -> Column(Modifier.fillMaxSize()) {
                        SmallHeader(song, data, backdrop) { pane = Pane.ART }
                        if (shown == Pane.LYRICS) LyricsPane(song, data.user.settings) else QueuePane(data, backdrop)
                    }
                }
            }
            Column(Modifier.padding(horizontal = 30.dp)) {
                Scrubber(song, mix)
                if (data.user.settings.stats) {
                    val stats by produceState("", song) { while (true) { value = player.stats(); delay(1_000) } }
                    Label(stats, Type.Caption, palette.dim, Modifier.fillMaxWidth(), align = androidx.compose.ui.text.style.TextAlign.Center)
                }
                Transport(data.now.playing)
                if (!settings.hideVolume) Volume()
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                    PaneButton(Icons.Lyrics, "Lyrics", pane == Pane.LYRICS) { pane = if (pane == Pane.LYRICS) Pane.ART else Pane.LYRICS }
                    val automix = data.user.settings.automix
                    PaneButton(Icons.Automix, if (automix) "Automix on" else "Automix off", automix) { HaloApp.get().store.settings { it.copy(automix = !automix) } }
                    PaneButton(Icons.Queue, "Queue", pane == Pane.QUEUE) { pane = if (pane == Pane.QUEUE) Pane.ART else Pane.QUEUE }
                }
            }
        }
    }
}

@Composable
private fun Backdrop(song: Song, data: PageData) = when (data.user.settings.backdrop) {
    2 -> Box(Modifier.fillMaxSize().background(rememberPageColor(song)))
    3 -> Box(Modifier.fillMaxSize().background(Color.Black))
    4 -> MeshGradient(song, data.now.playing && data.user.settings.movingBackdrop, Modifier.fillMaxSize())
    else -> FluidArtwork(song, data.now.playing && data.user.settings.backdrop == 0 && data.user.settings.movingBackdrop, Modifier.fillMaxSize())
}

/** The cover, blown up and slowly turning: the room the player sits in. It was blurred once, when it was made. */
@Composable
private fun FluidArtwork(song: Song, moving: Boolean, modifier: Modifier) {
    val colors by rememberCoverColors(song)
    var turn by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        var last = androidx.compose.runtime.withFrameNanos { it }
        // Thirty steps a second are plenty for something this soft and slow.
        while (true) androidx.compose.runtime.withFrameNanos { if (it - last > 30_000_000) { turn += ((it - last) / 1e9f).coerceAtMost(0.1f) * 5f; last = it } }
    }
    val art = HaloApp.get().artwork
    val soft by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, song.albumId) { art.softOf(song)?.let { value = it.asImageBitmap() } }
    Box(modifier.background(colors.base).clipToBounds()) {
        Crossfade(soft, Modifier.fillMaxSize(), tween(900), label = "backdrop") { image ->
            if (image != null) Box(Modifier.fillMaxSize().drawBehind {
                val side = (maxOf(size.width, size.height) * 1.7f).roundToInt()
                val at = androidx.compose.ui.unit.IntOffset(((size.width - side) / 2).roundToInt(), ((size.height - side) / 2).roundToInt())
                val whole = androidx.compose.ui.unit.IntSize(side, side)
                rotate(turn) { drawImage(image, dstOffset = at, dstSize = whole) }
                rotate(120f - turn * 1.4f) { drawImage(image, dstOffset = at, dstSize = whole, alpha = 0.5f) }
            })
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.26f), Color.Black.copy(alpha = 0.44f)))))
    }
}

@Composable
private fun ArtPane(song: Song, data: PageData, mix: MixView?, backdrop: Backdrop, canvas: Boolean) {
    val settings = data.user.settings
    val app = HaloApp.get()
    val playing = data.now.playing
    val calm = LocalCalm.current
    // Settles without a wobble: a big picture that bounces looks nervous.
    val scale by animateFloatAsState(if (playing) 1f else 0.82f, if (calm) tween(0) else spring(0.86f, 190f))
    val lift by animateFloatAsState(if (playing) 1f else 0.35f, tween(420))
    val scope = rememberCoroutineScope()
    val slide = remember { Animatable(0f) }
    // The song [slide] was moved for. Once another one is playing the offset no longer counts, in that same frame.
    var slidFor by remember { mutableStateOf(song.id) }
    val offset = { if (slidFor == song.id) slide.value else 0f }
    val sliding by remember(song.id) { androidx.compose.runtime.derivedStateOf { slidFor == song.id && abs(slide.value) > 0.5f } }
    var swiped by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(song.id) { slide.snapTo(0f); slidFor = song.id; delay(600); swiped = null }
    // One clock for the record's turn and the beat.
    var turn by remember { mutableFloatStateOf(0f) }
    var pulse by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(song, playing, settings.coverShape, settings.beatPulse) {
        if (!playing || settings.coverShape == 0 && !settings.beatPulse) {
            // Breathes out instead of dropping.
            androidx.compose.animation.core.animate(pulse, 0f, animationSpec = tween(260)) { v, _ -> pulse = v }
            return@LaunchedEffect
        }
        val analysis = app.analyzer.analysisFor(song)
        var last = androidx.compose.runtime.withFrameNanos { it }
        while (true) androidx.compose.runtime.withFrameNanos {
            if (settings.coverShape == 1) turn = (turn + (it - last) / 1e9f * 22f) % 360f
            val step = ((it - last) / 1e9f).coerceIn(0f, 0.05f)
            last = it
            if (settings.beatPulse && analysis.isUsable) BeatPhase.at(analysis, app.player.positionMs / 1000.0)?.let { (since, beat) ->
                // Swells over the first tenth of a second and falls away after, and follows that rather than jumping to it.
                val rise = (since / 0.1).coerceIn(0.0, 1.0)
                val target = (rise * rise * (3 - 2 * rise) * exp(-(since - 0.1).coerceAtLeast(0.0) * 3.2 / beat.coerceIn(0.35, 1.0))).toFloat()
                pulse += (target - pulse) * (1f - exp(-step * 16f))
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
            detectHorizontalDragGestures(onDragEnd = {
                val x = slide.value
                val now = app.player.now.value
                val way = if (x < 0) -1 else 1
                val beside = now.queue.getOrNull(now.index - way)?.song
                scope.launch {
                    if (abs(x) > size.width * 0.18f && beside != null) {
                        // The next cover is already drawn beside this one, so it simply arrives.
                        slide.animateTo(way * (size.width + COVER_GAP.toPx()), spring(1f, 420f))
                        swiped = beside.id
                        now.queue.getOrNull(now.index - way)?.let { app.player.show(it.uid) }
                        delay(700)
                    }
                    slide.animateTo(0f, spring(0.9f, 300f))
                }
            }, onDragCancel = { scope.launch { slide.animateTo(0f, spring(0.9f, 300f)) } }) { change, by ->
                change.consume()
                val now = app.player.now.value
                // Nothing on that side: it gives a little, like the end of a list.
                val end = now.queue.getOrNull(now.index - (if (slide.value + by < 0) -1 else 1)) == null
                scope.launch { slide.snapTo(slide.value + if (end) by * 0.28f else by) }
            }
        }, Alignment.Center) {
            val side = minOf(maxWidth, maxHeight - 20.dp)
            val record = settings.coverShape == 1
            val shape = if (record) androidx.compose.foundation.shape.CircleShape else RoundedRectangle(settings.coverCorner.dp)
            val corner = if (record) 0.dp else settings.coverCorner.dp
            val span = constraints.maxWidth + with(androidx.compose.ui.platform.LocalDensity.current) { COVER_GAP.toPx() }
            // The covers on either side, only while there is a finger bringing them in.
            if (!canvas && sliding) listOf(-1, 1).forEach { by ->
                data.now.queue.getOrNull(data.now.index + by)?.song?.let { near ->
                    Box(Modifier.size(side).graphicsLayer {
                        translationX = offset() + by * span
                        val s = scale * (1f - 0.08f * (abs(translationX) / span).coerceIn(0f, 1f))
                        scaleX = s; scaleY = s
                    }.clip(shape)) { Cover(near, Artwork.FULL, Modifier.fillMaxSize(), corner, border = false) }
                }
            }
            if (!canvas) Box(Modifier.size(side).graphicsLayer {
                translationX = offset()
                val s = scale * (1f + 0.02f * pulse) * (1f - 0.08f * (abs(offset()) / span).coerceIn(0f, 1f))
                scaleX = s; scaleY = s
                rotationZ = if (record) turn else 0f
                shadowElevation = 26.dp.toPx() * lift
                this.shape = shape
                clip = true
            }) {
                // A swipe has already shown the new cover; any other change melts one into the next.
                AnimatedContent(song, Modifier.fillMaxSize(), transitionSpec = {
                    if (calm || swiped == targetState.id || initialState.albumId == targetState.albumId) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
                    else (fadeIn(tween(420)) + scaleIn(tween(520, easing = androidx.compose.animation.core.FastOutSlowInEasing), 1.08f)) togetherWith fadeOut(tween(420, 60))
                }, label = "cover") { shown -> Cover(shown, Artwork.FULL, Modifier.fillMaxSize(), corner, border = false) }
                if (mix != null) MixCover(mix, settings.mixCover)
                if (record) Box(Modifier.align(Alignment.Center).size(side * 0.17f).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0xFF111113)), Alignment.Center) {
                    Box(Modifier.size(side * 0.04f).clip(androidx.compose.foundation.shape.CircleShape).background(Color.White.copy(alpha = 0.7f)))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            // The new song's name rises into place as the old one leaves.
            AnimatedContent(song, Modifier.weight(1f), transitionSpec = {
                (slideInVertically(spring(0.8f, 300f)) { it / 2 } + fadeIn(tween(260))) togetherWith (slideOutVertically(tween(200)) { -it / 2 } + fadeOut(tween(160)))
            }) { shown ->
                Column {
                    Label(shown.title, Type.Title, modifier = if (settings.marquee) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier)
                    Label(shown.artist, Type.Title.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), palette.dim,
                        Modifier.clickable(null, null, shown.artist in data.catalog.artistByName) { data.nav.open(Route.ArtistPage(shown.artist)) })
                }
            }
            SongButtons(song, data, backdrop)
        }
    }
}

/** The space between two covers while one follows the other. */
private val COVER_GAP = 28.dp

@Composable
private fun SongButtons(song: Song, data: PageData, backdrop: Backdrop) {
    val loved = song.id in data.user.favourites
    RoundGlass(if (loved) Icons.StarFill else Icons.Star, if (loved) "Remove from favourites" else "Add to favourites", backdrop, Modifier.size(36.dp)) { HaloApp.get().store.toggleFavourite(song.id) }
    RoundGlass(Icons.More, "More", backdrop, Modifier.size(36.dp)) { data.nav.sheet = Sheet.SongMenu(song, player = true) }
}

/** The covers changing over, in the listener's chosen way. Drawn over the current one for as long as the mix lasts. */
@Composable
private fun MixCover(mix: MixView, style: Int) {
    if (style == 0 && oilLensSupported) return MixLens(mix)
    val p by animateFloatAsState(mix.progress, tween(70, easing = LinearEasing))
    val ease = { p * p * (3 - 2 * p) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Cover(mix.from, Artwork.FULL, Modifier.fillMaxSize().graphicsLayer {
            when (style) {
                2 -> { translationX = -size.width * 0.35f * ease(); alpha = 1f - 0.6f * ease() }
                3 -> { rotationY = 180f * ease(); cameraDistance = 14f * density; alpha = if (ease() < 0.5f) 1f else 0f }
                else -> { val s = 1f + 0.12f * ease(); scaleX = s; scaleY = s }
            }
        }, 0.dp, false)
        Cover(mix.to, Artwork.FULL, Modifier.fillMaxSize().graphicsLayer {
            when (style) {
                2 -> translationX = size.width * (1 - ease())
                3 -> { rotationY = -180f + 180f * ease(); cameraDistance = 14f * density; alpha = if (ease() < 0.5f) 0f else 1f }
                else -> { alpha = ease(); val s = 1.12f - 0.12f * ease(); scaleX = s; scaleY = s }
            }
        }, 0.dp, false)
    }
}

/** The two covers of a mix, one arriving on the other through the oil. */
@Composable
private fun MixLens(mix: MixView) {
    if (android.os.Build.VERSION.SDK_INT < 33) return
    val art = HaloApp.get().artwork
    val covers by produceState<Pair<Bitmap, Bitmap>?>(null, mix.from.id, mix.to.id) {
        val from = art.load(mix.from, Artwork.FULL)
        val to = art.load(mix.to, Artwork.FULL)
        value = if (from != null && to != null) from to to else null
    }
    val pair = covers ?: return
    val progress by animateFloatAsState(mix.progress, tween(70, easing = LinearEasing))
    val time = frameSeconds()
    OilLens(pair.first, pair.second, { progress }, { time.value }, Modifier.fillMaxSize())
}

@Composable
private fun SmallHeader(song: Song, data: PageData, backdrop: Backdrop, onArt: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Cover(song, Artwork.CARD, Modifier.size(66.dp).press(onClick = onArt), 9.dp)
        Column(Modifier.weight(1f)) {
            Label(song.title, Type.Headline)
            Label(song.artist, Type.Body, palette.dim)
        }
        SongButtons(song, data, backdrop)
    }
}

// ---- Controls ------------------------------------------------------------------

/** A fat bar that swells while it is held, reporting where it is let go. */
@Composable
private fun Bar(value: () -> Float, label: String, modifier: Modifier = Modifier, marks: () -> Pair<Float, Float>? = { null }, onHold: (Float?) -> Unit = {}, live: Boolean = false, onSet: (Float) -> Unit) {
    var held by remember { mutableStateOf<Float?>(null) }
    val height by animateDpAsState(if (held != null) 13.dp else 7.dp, spring(0.63f, 511f))
    Box(
        modifier.fillMaxWidth().height(34.dp).semantics { contentDescription = label }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val start = value()
                fun at(x: Float) = (start + (x - down.position.x) / size.width).coerceIn(0f, 1f)
                held = start
                onHold(start)
                val ended = horizontalDrag(down.id) { change ->
                    change.consume()
                    held = at(change.position.x)
                    onHold(held)
                    if (live) onSet(held!!)
                }
                // A tap that never moved goes to where it landed.
                val last = held ?: start
                if (ended) onSet(if (abs(last - start) < 0.002f) (down.position.x / size.width).coerceIn(0f, 1f) else last)
                held = null
                onHold(null)
            }
        }.drawBehind {
            val h = height.toPx()
            val top = (size.height - h) / 2
            val r = CornerRadius(h / 2)
            val path = androidx.compose.ui.graphics.Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, top, size.width, top + h, r)) }
            drawContext.canvas.save()
            drawContext.canvas.clipPath(path)
            drawRect(Color.White.copy(alpha = 0.24f), Offset(0f, top), Size(size.width, h))
            // Where the next mix will happen.
            marks()?.let { (from, to) -> drawRect(Color.White.copy(alpha = 0.26f), Offset(size.width * from, top), Size(size.width * (to - from), h)) }
            drawRect(Color.White.copy(alpha = if (held != null) 1f else 0.82f), Offset(0f, top), Size(size.width * (held ?: value()), h))
            drawContext.canvas.restore()
        },
    )
}

@Composable
private fun Scrubber(song: Song, mix: MixView?) {
    val app = HaloApp.get()
    val player = app.player
    val upcoming by player.upcoming.collectAsState()
    val measured by app.analyzer.version.collectAsState()
    val busy by app.analyzer.busyWith.collectAsState()
    var held by remember { mutableStateOf<Float?>(null) }
    val position by produceState(player.positionMs, song) {
        while (true) { value = player.positionMs; delay(100) }
    }
    val duration = player.durationMs.coerceAtLeast(1)
    Bar({ (position.toFloat() / duration).coerceIn(0f, 1f) }, "Position", marks = {
        upcoming?.let { it.startMs.toFloat() / duration to (it.endMs.toFloat() / duration).coerceAtMost(1f) }
    }, onHold = { held = it }) { player.scrubTo((it * duration).toLong()) }
    val shown = held?.let { (it * duration).toLong() } ?: position
    Box(Modifier.fillMaxWidth().height(18.dp)) {
        Label(shown.asClock(), Type.Caption, palette.dim, Modifier.align(Alignment.CenterStart))
        Label("-" + (duration - shown).asClock(), Type.Caption, palette.dim, Modifier.align(Alignment.CenterEnd))
        val analysis = remember(song, measured) { app.analyzer.analysisFor(song) }
        val loading by player.loading.collectAsState()
        val status = when {
            loading -> if (com.halo.music.online.Sources.isSource(song.remoteId)) "Loading in full quality" else "Loading from YouTube Music"
            mix != null -> "Mixing into ${mix.to.title}"
            busy == song.key -> "Listening for the beat"
            analysis.isUsable -> listOf("${analysis.bpm.toInt()} BPM", analysis.key.takeIf { analysis.keyConfidence >= 0.25 }.orEmpty()).filter { it.isNotEmpty() }.joinToString("  ·  ")
            else -> ""
        }
        Crossfade(status, Modifier.align(Alignment.Center), tween(400)) { text ->
            Row(Modifier, Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                if (text.startsWith("Mixing")) Glyph(Icons.Automix, 14.dp, Color.White)
                if (text.startsWith("Mixing")) ShimmerLabel(text, Type.Caption, Modifier.widthIn(max = 190.dp)) else Label(text, Type.Caption, palette.dim)
            }
        }
    }
}

@Composable
private fun Transport(playing: Boolean) {
    val player = HaloApp.get().player
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        Key(Icons.Backward, "Previous", 40.dp) { player.previous() }
        Key(if (playing) Icons.Pause else Icons.Play, if (playing) "Pause" else "Play", 52.dp) { player.toggle() }
        Key(Icons.Forward, "Next", 40.dp) { player.next() }
    }
}

/** Skips lurch the way they go; play and pause spin into each other. */
@Composable
private fun Key(icon: ImageVector, label: String, size: Dp, onClick: () -> Unit) {
    val scope = rememberCoroutineScope()
    val nudge = remember { Animatable(0f) }
    val way = when (icon) { Icons.Forward -> 1f; Icons.Backward -> -1f; else -> 0f }
    Box(Modifier.size(76.dp).press {
        onClick()
        if (way != 0f) scope.launch { nudge.animateTo(way * 15f, tween(90)); nudge.animateTo(0f, spring(0.38f, 420f)) }
    }.graphicsLayer { translationX = nudge.value.dp.toPx() }.semantics { contentDescription = label; role = Role.Button }, Alignment.Center) {
        AnimatedContent(icon, transitionSpec = {
            (scaleIn(spring(0.55f, 480f), 0.4f) + fadeIn(tween(110))) togetherWith (scaleOut(tween(120), 0.4f) + fadeOut(tween(90)))
        }) { Glyph(it, size, Color.White) }
    }
}

@Composable
private fun Volume() {
    val audio = LocalContext.current.getSystemService(AudioManager::class.java)
    val most = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).toFloat()
    val level by produceState(audio.getStreamVolume(AudioManager.STREAM_MUSIC) / most) {
        while (true) { value = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / most; delay(300) }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Glyph(Icons.VolumeLow, 16.dp, palette.dim)
        Bar({ level }, "Volume", Modifier.weight(1f), live = true) { audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(it * most), 0) }
        Glyph(Icons.VolumeHigh, 18.dp, palette.dim)
    }
}

@Composable
private fun PaneButton(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).press(onClick = onClick).clip(Capsule()).background(if (on) Color.White.copy(alpha = 0.24f) else Color.Transparent).then(if (on) Modifier.sheen() else Modifier)
            .semantics { contentDescription = label; role = Role.Button }, Alignment.Center,
    ) { Glyph(icon, 23.dp, Color.White.copy(alpha = if (on) 1f else 0.62f)) }
}

// ---- Queue ---------------------------------------------------------------------

@Composable
private fun QueuePane(data: PageData, backdrop: Backdrop) {
    val player = HaloApp.get().player
    val store = HaloApp.get().store
    val now = data.now
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp), Arrangement.spacedBy(9.dp)) {
            Chip(Icons.Shuffle, "Shuffle", now.shuffle, Modifier.weight(1f)) { player.toggleShuffle() }
            Chip(if (now.repeat == Repeat.ONE) Icons.RepeatOne else Icons.Repeat, "Repeat", now.repeat != Repeat.OFF, Modifier.weight(1f)) { player.cycleRepeat() }
            Chip(Icons.Infinity, "Autoplay", data.user.settings.autoplay, Modifier.weight(1f)) { store.settings { it.copy(autoplay = !it.autoplay) } }
            Chip(Icons.Automix, "Automix", data.user.settings.automix, Modifier.weight(1f)) { store.settings { it.copy(automix = !it.automix) } }
        }
        Label("Playing Next", Type.Headline, modifier = Modifier.padding(start = 28.dp, top = 18.dp, bottom = 4.dp))
        val next = remember(now.queue, now.index) { now.queue.drop(now.index + 1) }
        if (next.isEmpty()) Label("Nothing after this song.", Type.Body, palette.dim, Modifier.padding(horizontal = 28.dp, vertical = 10.dp))
        LazyColumn(Modifier.fillMaxSize().fadeEdges(), contentPadding = PaddingValues(top = 6.dp, bottom = 40.dp)) {
            itemsIndexed(next, key = { _, q -> q.uid }) { _, item ->
                Row(
                    Modifier.animateItem().fillMaxWidth().clickable(null, null) { player.jumpTo(item.uid) }.padding(start = 28.dp, end = 14.dp).height(60.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Cover(item.song, Artwork.THUMB, Modifier.size(46.dp), 7.dp)
                    Column(Modifier.weight(1f)) {
                        Label(item.song.title)
                        Label(item.song.artist, Type.Callout, palette.dim)
                    }
                    Box(Modifier.size(36.dp).clickable(null, null) { player.remove(item.uid) }.semantics { contentDescription = "Remove ${item.song.title}" }, Alignment.Center) { Glyph(Icons.Close, 13.dp, palette.dim) }
                    Box(Modifier.size(40.dp).semantics { contentDescription = "Reorder ${item.song.title}" }.pointerInput(item.uid) {
                        val row = 60.dp.toPx()
                        var moved = 0f
                        detectVerticalDragGestures(onDragStart = { moved = 0f }) { change, amount ->
                            change.consume()
                            moved += amount
                            while (abs(moved) > row * 0.6f) {
                                val way = if (moved > 0) 1 else -1
                                player.move(item.uid, way)
                                moved -= way * row
                            }
                        }
                    }, Alignment.Center) {
                        Column(Modifier, Arrangement.spacedBy(4.dp)) { repeat(3) { Box(Modifier.size(18.dp, 2.dp).clip(Capsule()).background(palette.dim)) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun Chip(icon: ImageVector, label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.height(38.dp).press(onClick = onClick).clip(Capsule()).background(Color.White.copy(alpha = if (on) 0.88f else 0.16f)).sheen()
        .semantics { contentDescription = label; role = Role.Button }, Alignment.Center) {
        Glyph(icon, 20.dp, if (on) Color(0xFF26262A) else Color.White)
    }
}
