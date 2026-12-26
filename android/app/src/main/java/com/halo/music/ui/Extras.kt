package com.halo.music.ui

import android.view.TextureView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.halo.music.HaloApp
import com.halo.music.library.Artwork
import com.halo.music.library.Settings
import com.halo.music.player.Equalizer
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.delay

/** Rises and fades in, a beat after the one before it. */
@Composable
fun Modifier.appear(index: Int): Modifier {
    if (LocalCalm.current) return this
    // Once is enough: a card that scrolls away and comes back is simply there.
    var seen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (seen) return this
    val at = remember { Animatable(0f) }
    LaunchedEffect(Unit) { delay(45L * index.coerceAtMost(7)); at.animateTo(1f, spring(0.78f, 260f)); seen = true }
    return graphicsLayer {
        alpha = at.value.coerceIn(0f, 1f)
        translationY = (1 - at.value) * 34.dp.toPx()
        val s = 0.94f + 0.06f * at.value
        scaleX = s; scaleY = s
    }
}

/** A silent video on a loop, cropped to fill: the song's Canvas. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun CanvasVideo(uri: String, playing: Boolean, modifier: Modifier = Modifier, onLive: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    var shape by remember(uri) { mutableStateOf<Float?>(null) }
    var ready by remember(uri) { mutableStateOf(false) }
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            // Canvases often carry a sound track; decoding it would be wasted work.
            trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            addListener(object : Player.Listener {
                override fun onVideoSizeChanged(size: VideoSize) { if (size.height > 0) shape = size.width * size.pixelWidthHeightRatio / size.height }
                override fun onRenderedFirstFrame() { ready = true }
                override fun onPlayerError(error: PlaybackException) { android.util.Log.w("Canvas", "Cannot play $uri", error); ready = false }
            })
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
        }
    }
    LaunchedEffect(playing, player) { player.playWhenReady = playing }
    LaunchedEffect(ready) { onLive(ready) }
    DisposableEffect(uri) { onDispose { onLive(false); player.release() } }
    // The view itself takes the video's shape and overhangs the screen, so nothing is ever stretched.
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.graphicsLayer { alpha = if (ready) 1f else 0f; clip = true }, Alignment.Center) {
        val screen = maxWidth / maxHeight
        val video = shape ?: screen
        val width = if (video > screen) maxHeight * video else maxWidth
        val height = if (video > screen) maxHeight else maxWidth / video
        key(uri) { AndroidView({ TextureView(it).also(player::setVideoTextureView) }, Modifier.requiredSize(width, height)) }
    }
}

private fun edit(change: (Settings) -> Settings) = HaloApp.get().store.settings(change)

@Composable
fun LooksPage(data: PageData) {
    val s = data.chosen
    val context = LocalContext.current
    var icon by remember { mutableStateOf(AppIcon.current(context)) }
    InnerPage("Customise", data) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Group("APP ICON") {
                    Column(Modifier.padding(14.dp), Arrangement.spacedBy(14.dp)) {
                        AppIcon.entries.chunked(4).forEach { row ->
                            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                                row.forEach { choice ->
                                    Column(Modifier.press { AppIcon.use(context, choice); icon = choice }, Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                                        Box(Modifier.size(64.dp).clip(RoundedRectangle(17.dp)).background(if (icon == choice) palette.accent else palette.line).padding(if (icon == choice) 3.dp else 1.dp)) {
                                            IconArt(choice, Modifier.fillMaxSize().clip(RoundedRectangle(if (icon == choice) 14.dp else 16.dp)))
                                        }
                                        Label(choice.title, Type.Caption, if (icon == choice) palette.text else palette.dim)
                                    }
                                }
                                repeat(4 - row.size) { Spacer(Modifier.size(64.dp)) }
                            }
                        }
                    }
                }
                Group("COLOUR") {
                    Choice("Theme", listOf(0 to "System", 1 to "Light", 2 to "Dark"), s.theme) { v -> edit { it.copy(theme = v) } }
                    Toggle("Accent From Cover", "Buttons and highlights take the colour of the song that is playing.", s.coverAccent) { v -> edit { it.copy(coverAccent = v) } }
                    ColorEditor(data)
                }
                Group("NOW PLAYING") {
                    Choice("Background", listOf(0 to "Fluid", 4 to "Mesh", 1 to "Blur", 2 to "Colour", 3 to "Black"), s.backdrop) { v -> edit { it.copy(backdrop = v) } }
                    Choice("Cover", listOf(0 to "Square", 1 to "Record"), s.coverShape) { v -> edit { it.copy(coverShape = v) } }
                    Knob("Cover Corners", s.coverCorner, 0f..60f) { v -> edit { it.copy(coverCorner = v) } }
                    Choice("Cover Change in a Mix", listOf(0 to "Oil Lens", 1 to "Dissolve", 2 to "Slide", 3 to "Flip"), s.mixCover) { v -> edit { it.copy(mixCover = v) } }
                    Knob("Canvas Blur", s.canvasBlur, 0f..1.5f) { v -> edit { it.copy(canvasBlur = v) } }
                    Toggle("Hide Volume Bar", "Leaves more room for the cover.", s.hideVolume) { v -> edit { it.copy(hideVolume = v) } }
                    Toggle("Keep Screen On", "While the player is open.", s.keepAwake) { v -> edit { it.copy(keepAwake = v) } }
                    Knob("Lyrics Size", s.lyricSize, 0.6f..1.5f) { v -> edit { it.copy(lyricSize = v) } }
                }
                Group("AUTO OPTIMISE") {
                    val level by HaloApp.get().performance.level.collectAsState()
                    Toggle("Auto Optimise", "Watches for dropped frames and lightens other effects until scrolling is smooth. The liquid glass stays; only the slowest phones move it to a quicker version. Your choices below are kept.", s.autoOptimise) { v -> edit { it.copy(autoOptimise = v) } }
                    if (s.autoOptimise) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Label("Right Now")
                        Label(com.halo.music.Performance.NAMES[level], Type.Callout, palette.dim)
                    }
                }
                Group("HEAVY EFFECTS") {
                    Toggle("All Effects", "Everything below at once. Off is the lightest the app gets, for slower phones.", s.allEffects) { v -> edit { it.withEffects(v) } }
                    Toggle("Liquid Glass", "Off, bars, buttons and menus are solid.", s.glassMode != 2) { v -> edit { it.withGlass(v) } }
                    if (s.glassMode != 2) Choice("Glass Detail", listOf(0 to "Full", 3 to "Optimised", 1 to "Light"), s.glassMode) { v -> edit { it.copy(glassMode = v) } }
                    Toggle("Soft Edges", "Pages blur as they slide under the title, the tab bar and menus.", s.blurEdges) { v -> edit { it.copy(blurEdges = v) } }
                    Toggle("Animations", "Pages slide and cards rise into place.", !s.reduceMotion) { v -> edit { it.copy(reduceMotion = !v) } }
                    Toggle("Moving Background", "The colours behind the player drift.", s.movingBackdrop) { v -> edit { it.copy(movingBackdrop = v) } }
                    Toggle("Beat Pulse", "The cover moves with the beat Automix found.", s.beatPulse) { v -> edit { it.copy(beatPulse = v) } }
                    Toggle("Mix Colours", "The next song's colours spread through the page during a mix.", s.mixAmbient) { v -> edit { it.copy(mixAmbient = v) } }
                    Toggle("Lyrics Word Fill", "Each word lights up as it is sung.", s.lyricMotion) { v -> edit { it.copy(lyricMotion = v) } }
                    Toggle("Lyrics Soft Focus", "Blurs the lines around the one being sung.", s.lyricBlur) { v -> edit { it.copy(lyricBlur = v) } }
                    Toggle("Scrolling Titles", "Long titles glide past instead of being cut short.", s.marquee) { v -> edit { it.copy(marquee = v) } }
                    Toggle("Canvas Videos", "Looping videos behind the player, for the songs that have one.", s.onlineCanvas) { v -> edit { it.copy(onlineCanvas = v) } }
                    Toggle("Full-Size Covers", "Off, artwork is about half the size and uses less memory.", !s.smallCovers) { v -> edit { it.copy(smallCovers = !v) } }
                }
                Group("PERFORMANCE") {
                    Choice("Automix Power", listOf(0 to "Efficient", 1 to "Balanced", 2 to "Fast"), s.automixPower) { v -> edit { it.copy(automixPower = v) } }
                    val rates = remember { (context as? android.app.Activity)?.let { com.halo.music.screenModes(it) }.orEmpty().map { Math.round(it.refreshRate) }.distinct().sorted() }
                    val top = rates.lastOrNull() ?: 60
                    Toggle("High Refresh Rate", if (top > 60) "Up to $top Hz on this screen. Android may lower it when the phone is hot or low on battery." else "This phone's screen runs at $top Hz, so there is nothing faster to ask for.", s.highRefresh) { v -> edit { it.copy(highRefresh = v) } }
                    if (s.highRefresh && rates.size > 1) Choice("Refresh Rate", rates.takeLast(4).map { it to "$it Hz" }, if (s.refreshRate in rates) s.refreshRate else top) { v -> edit { it.copy(refreshRate = v) } }
                    Row(Modifier.fillMaxWidth().press {
                        runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))) }
                    }.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                            Label("Battery Settings")
                            Label("If music stops in the background, open Battery there and choose Unrestricted.", Type.Caption, palette.dim, lines = 3)
                        }
                        Glyph(Icons.Chevron, 14.dp, palette.dim)
                    }
                }
                Group("LYRICS") {
                    Toggle("Word by Word", "Waits a moment longer for a source that times every word.", s.wordLyrics) { v -> edit { it.copy(wordLyrics = v) } }
                    Knob("Timing   %+.1f s".format(s.lyricsOffsetMs / 1000f), s.lyricsOffsetMs.toFloat(), -3000f..3000f) { v -> edit { it.copy(lyricsOffsetMs = Math.round(v / 100) * 100) } }
                    com.music.bitchord.data.lyrics.LyricsSource.offered.filterNot { it.name.startsWith("YOUTUBE") }.forEach { source ->
                        Toggle(source.label, source.detail, source.name !in s.lyricsOff) { on -> edit { it.copy(lyricsOff = if (on) it.lyricsOff - source.name else it.lyricsOff + source.name) } }
                    }
                }
                Group("LAYOUT") {
                    Choice("Tab Bar", listOf(0 to "Glass", 4 to "Original", 1 to "Normal", 3 to "Pill", 2 to "Frosted"), s.dock) { v -> edit { it.copy(dock = v) } }
                    Choice("Open On", Tab.entries.map { it.ordinal to it.name.lowercase().replaceFirstChar(Char::uppercase) }, s.startTab) { v -> edit { it.copy(startTab = v) } }
                    Choice("Album Grid", listOf(2 to "2 across", 3 to "3 across"), s.gridColumns) { v -> edit { it.copy(gridColumns = v) } }
                    Toggle("Tab Names", "Shows names under the tab bar icons.", s.tabLabels) { v -> edit { it.copy(tabLabels = v) } }
                }
            }
        }
    }
}

@Composable
internal fun IconArt(icon: AppIcon, modifier: Modifier) {
    val context = LocalContext.current
    val picture = remember(icon) {
        android.graphics.Bitmap.createBitmap(192, 192, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
            val canvas = android.graphics.Canvas(b)
            // Launchers crop an adaptive icon to its middle two thirds.
            listOf(icon.background, icon.foreground).forEach { id -> context.getDrawable(id)!!.apply { setBounds(-48, -48, 240, 240) }.draw(canvas) }
        }
    }
    androidx.compose.foundation.Image(picture.asImageBitmap(), null, modifier)
}

private val EqPresets = listOf("Flat" to listOf(0f, 0f, 0f, 0f, 0f), "Bass" to listOf(7f, 4f, 0f, 0f, 1f), "Vocal" to listOf(-2f, 0f, 4f, 3f, 0f),
    "Treble" to listOf(0f, 0f, 0f, 4f, 6f), "Rock" to listOf(5f, 2f, -1f, 3f, 4f), "Night" to listOf(-5f, -1f, 2f, 1f, -2f), "Loud" to listOf(6f, 2f, 0f, 2f, 6f))

@Composable
fun SoundPage(data: PageData) {
    val s = data.chosen
    InnerPage("Sound", data) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Group("MUSIC QUALITY") {
                    val levels = listOf(0 to "Low", 2 to "Normal", 1 to "High", 3 to "Lossless")
                    Choice("Streaming on Wi-Fi", levels, s.wifiQuality) { v -> edit { it.copy(wifiQuality = v) } }
                    Choice("Streaming on Mobile Data", levels, s.mobileQuality) { v -> edit { it.copy(mobileQuality = v) } }
                    Choice("Downloads", levels, s.downloadQuality) { v -> edit { it.copy(downloadQuality = v) } }
                    Label("About 70, 128 and 160 kbps, or 0.5, 1 and 1.2 MB a minute. 160 is the most YouTube Music gives without Premium. Lossless plays FLAC when one of your Music Sources has the song, and High when none does. Songs already saved keep the quality they came in, and your own files always play as they are.",
                        Type.Caption, palette.dim, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), lines = 9)
                    Toggle("Show Quality in Player", "Codec, sample rate and bitrate under the scrubber.", s.stats) { v -> edit { it.copy(stats = v) } }
                }
                Group("EQUALISER") {
                    Toggle("Equaliser", "Five bands, on both sides of a mix.", s.equalizer) { v -> edit { it.copy(equalizer = v) } }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), Arrangement.spacedBy(6.dp)) {
                        EqPresets.forEach { (name, bands) ->
                            val on = s.bands == bands
                            Box(Modifier.weight(1f).height(32.dp).press { edit { it.copy(equalizer = true, bands = bands) } }.clip(Capsule()).background(if (on) palette.accent else palette.text.copy(alpha = 0.08f)), Alignment.Center) {
                                Label(name, Type.Caption, if (on) Color.White else palette.text)
                            }
                        }
                    }
                    Equalizer.FREQUENCIES.forEachIndexed { i, f ->
                        Knob("${if (f >= 1000) "%.1f kHz".format(f / 1000) else "${f.toInt()} Hz"}   %+.0f dB".format(s.bands[i]), s.bands[i], -12f..12f) { v ->
                            edit { it.copy(equalizer = true, bands = it.bands.toMutableList().apply { set(i, Math.round(v).toFloat()) }) }
                        }
                    }
                }
                Group("PLAYBACK") {
                    Knob("Speed   ${"%.2f".format(s.speed)}×", s.speed, 0.5f..2f) { v -> edit { it.copy(speed = Math.round(v * 20) / 20f) } }
                    Knob("Pitch   %+.0f".format(s.pitch), s.pitch, -6f..6f) { v -> edit { it.copy(pitch = Math.round(v).toFloat()) } }
                    Knob("Balance", s.balance, -1f..1f) { v -> edit { it.copy(balance = if (kotlin.math.abs(v) < 0.08f) 0f else v) } }
                    Knob("Karaoke   ${Math.round(s.karaoke * 100)}%", s.karaoke, 0f..1f) { v -> edit { it.copy(karaoke = if (v < 0.04f) 0f else v) } }
                    Toggle("Mono", "Plays both channels in both ears.", s.mono) { v -> edit { it.copy(mono = v) } }
                    Toggle("Even Loudness", "Turns loud songs down to match the rest, once they are measured.", s.normalize) { v -> edit { it.copy(normalize = v) } }
                    Toggle("Stop With the App", "Swiping the app away stops the music.", s.stopWithApp) { v -> edit { it.copy(stopWithApp = v) } }
                    Toggle("Skip Silence", "Jumps over quiet gaps inside songs.", s.skipSilence) { v -> edit { it.copy(skipSilence = v) } }
                }
            }
        }
    }
}

@Composable
fun ReplayPage(data: PageData) {
    val plays = data.user.plays
    val songs = remember(data.catalog, plays) { plays.entries.sortedByDescending { it.value }.mapNotNull { data.catalog.byId[it.key] } }
    val artists = remember(songs) { songs.groupBy { it.artist }.mapValues { e -> e.value.sumOf { plays[it.id] ?: 0 } }.entries.sortedByDescending { it.value } }
    OnArtwork {
        InnerPage("Replay", data, rememberPageColor(songs.firstOrNull())) {
            item {
                Column(Modifier.fillMaxWidth().padding(24.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                    Label("${data.user.listenedMs / 60_000}", Type.Hero.copy(fontSize = Type.Hero.fontSize * 2.4f, lineHeight = Type.Hero.lineHeight * 2.4f))
                    Label("minutes listened", Type.Headline, palette.dim)
                    Spacer(Modifier.height(14.dp))
                    Label("${plays.values.sum()} plays  ·  ${count(artists.size, "artist")}  ·  ${count(songs.size, "song")}", Type.Body)
                }
            }
            if (songs.isEmpty()) item { Label("Play some music and your year builds up here.", Type.Body, palette.dim, Modifier.padding(24.dp), 2) }
            item { SectionTitle("Top Artists") }
            artists.take(5).forEachIndexed { i, (name, n) -> item("a$i") {
                Row(Modifier.appear(i).fillMaxWidth().clickable(null, null) { data.nav.open(Route.ArtistPage(name)) }.padding(horizontal = 20.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    Label("${i + 1}", Type.Title, palette.dim)
                    Cover(songs.first { it.artist == name }, Artwork.THUMB, Modifier.size(52.dp).clip(CircleShape), 0.dp, false)
                    Label(name, Type.Headline, modifier = Modifier.weight(1f))
                    Label(count(n, "play"), Type.Callout, palette.dim)
                }
            } }
            item { SectionTitle("Top Songs") }
            songs.take(20).forEachIndexed { i, song -> item("s$i") {
                SongRow(song, { play(songs, i) }, { data.nav.sheet = Sheet.SongMenu(song) }, Modifier.appear(i), data.now.song?.id == song.id, data.now.playing, subtitle = "${song.artist} · ${count(plays[song.id] ?: 0, "play")}")
            } }
        }
    }
}

@Composable
fun SleepSheet(data: PageData) {
    val player = HaloApp.get().player
    val at by player.sleepAt.collectAsState()
    val left = at?.takeIf { it != Long.MAX_VALUE }?.let { (it - android.os.SystemClock.elapsedRealtime()) / 60_000 + 1 }
    Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp)) {
        Label("Sleep Timer", Type.Headline)
        Label(if (at == Long.MAX_VALUE) "Stops after this song." else if (left != null) "Stops in $left min." else "Music fades out when the time is up.", Type.Callout, palette.dim)
        listOf(listOf(5, 15, 30), listOf(45, 60, 90)).forEach { row ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                row.forEach { m -> Pill("$m min", null, Modifier.weight(1f), palette.text, palette.text.copy(alpha = 0.1f)) { player.sleepIn(m); data.nav.sheet = null } }
            }
        }
        Pill("After This Song", null, Modifier.fillMaxWidth(), palette.text, palette.text.copy(alpha = 0.1f)) { player.sleepIn(0); data.nav.sheet = null }
        if (at != null) Pill("Turn Off", null, Modifier.fillMaxWidth(), Color.White, palette.accent) { player.sleepIn(null); data.nav.sheet = null }
    }
}
