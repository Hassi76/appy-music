package com.halo.music.player

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.halo.music.automix.BeatPhase
import com.halo.music.automix.Cutoffs
import com.halo.music.automix.MixRender
import com.halo.music.automix.SongAnalyzer
import com.halo.music.library.SavedQueue
import com.halo.music.library.Settings
import com.halo.music.library.Song
import com.halo.music.library.UserStore
import com.halo.music.online.YouTubeMusic
import com.music.bitchord.playback.smart.CrossfadeMode
import com.music.bitchord.playback.smart.MIN_BEATMATCH_CONFIDENCE
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.playback.smart.TransitionPlan
import com.music.bitchord.playback.smart.TransitionStyle
import com.music.bitchord.playback.smart.TransitionTrackInfo
import com.music.bitchord.playback.smart.incomingRateBetween
import com.music.bitchord.playback.smart.planTransition
import com.music.bitchord.playback.smart.rmsFromLevel
import com.music.bitchord.playback.smart.stretchReachable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A song's place in the queue; the same song queued twice is two of these. */
class QueueItem(val uid: Long, val song: Song)

enum class Repeat { OFF, ALL, ONE }

data class NowPlaying(
    val queue: List<QueueItem> = emptyList(),
    val index: Int = 0,
    val playing: Boolean = false,
    val repeat: Repeat = Repeat.OFF,
    val shuffle: Boolean = false,
) {
    val item: QueueItem? get() = queue.getOrNull(index)
    val song: Song? get() = item?.song
}

/** The blend being heard, for the screen: [progress] runs 0..1 across the overlap. */
data class MixView(val from: Song, val to: Song, val progress: Float, val style: TransitionStyle, val beatMatched: Boolean)

/** Where the next mix will start on the current song, once it is planned. */
data class UpcomingMix(val startMs: Long, val endMs: Long, val style: TransitionStyle, val beatMatched: Boolean)

/**
 * Two decks behind one [Player], so the lock screen and the notification see an
 * ordinary queue while one song is mixed into the next.
 */
@OptIn(UnstableApi::class)
class HaloPlayer(
    private val context: Context,
    private val analyzer: SongAnalyzer,
    private val store: UserStore,
    private val youtube: YouTubeMusic,
    private val scope: CoroutineScope,
    /** One more song to keep going with, when the queue runs out. */
    private val autoplay: suspend (List<Song>) -> List<Song>,
) : SimpleBasePlayer(Looper.getMainLooper()), Deck.Listener {

    private val handler = Handler(Looper.getMainLooper())
    private var active = Deck(context, handler, this)
    private var spare = Deck(context, handler, this)

    private val _now = MutableStateFlow(NowPlaying())
    val now: StateFlow<NowPlaying> = _now
    private val _mix = MutableStateFlow<MixView?>(null)
    val mix: StateFlow<MixView?> = _mix
    private val _upcoming = MutableStateFlow<UpcomingMix?>(null)
    val upcoming: StateFlow<UpcomingMix?> = _upcoming

    private val settings: Settings get() = store.data.value.settings
    private var nextUid = 1L
    private var playWhenReady = false
    /** The order before shuffling, by uid. */
    private var ordered: List<QueueItem>? = null
    private var countedUid = -1L
    /** Told once a song has been heard long enough to count, and when it began. */
    var onListen: (Song, Long) -> Unit = { _, _ -> }
    private var windowStart = 0
    private var fetching: Job? = null
    private var ahead: Job? = null
    private var aheadFor: List<Long> = emptyList()
    private val _loading = MutableStateFlow(false)
    /** The current song is still on its way from YouTube Music. */
    val loading: StateFlow<Boolean> = _loading

    // ---- Queue ---------------------------------------------------------------

    fun play(songs: List<Song>, start: Int = 0, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        val items = songs.map { QueueItem(nextUid++, it) }
        val queue = if (shuffle) {
            ordered = items
            items.shuffled()
        } else {
            ordered = null
            items
        }
        setNow { it.copy(queue = queue, index = start.coerceIn(queue.indices), shuffle = shuffle) }
        startCurrent(0, play = true)
    }

    fun playNext(song: Song) = insert(song, _now.value.index + 1)
    fun addToQueue(song: Song) = insert(song, _now.value.queue.size)

    private fun insert(song: Song, at: Int) {
        if (_now.value.queue.isEmpty()) return play(listOf(song))
        val item = QueueItem(nextUid++, song)
        ordered = ordered?.plus(item)
        setNow { it.copy(queue = it.queue.toMutableList().apply { add(at.coerceAtMost(size), item) }) }
        queueChanged()
    }

    fun remove(uid: Long) {
        val state = _now.value
        val at = state.queue.indexOfFirst { it.uid == uid }
        if (at < 0 || at == state.index) return
        ordered = ordered?.filter { it.uid != uid }
        setNow { it.copy(queue = it.queue.filter { q -> q.uid != uid }, index = if (at < it.index) it.index - 1 else it.index) }
        queueChanged()
    }

    fun move(uid: Long, by: Int) {
        val state = _now.value
        val from = state.queue.indexOfFirst { it.uid == uid }
        val to = from + by
        if (from <= state.index || to <= state.index || to > state.queue.lastIndex) return
        setNow { it.copy(queue = it.queue.toMutableList().apply { add(to, removeAt(from)) }) }
        queueChanged()
    }

    fun jumpTo(uid: Long) {
        val at = _now.value.queue.indexOfFirst { it.uid == uid }
        if (at >= 0) goTo(at)
    }

    fun toggleShuffle() {
        val state = _now.value
        val current = state.item ?: return
        if (state.shuffle) {
            val original = ordered ?: state.queue
            setNow { it.copy(queue = original, index = original.indexOfFirst { q -> q.uid == current.uid }.coerceAtLeast(0), shuffle = false) }
            ordered = null
        } else {
            ordered = state.queue
            setNow { it.copy(queue = listOf(current) + (it.queue - current).shuffled(), index = 0, shuffle = true) }
        }
        queueChanged()
    }

    fun cycleRepeat() {
        setNow { it.copy(repeat = Repeat.entries[(it.repeat.ordinal + 1) % Repeat.entries.size]) }
        queueChanged()
    }

    fun toggle() = if (playWhenReady) setPlaying(false) else setPlaying(true)

    fun next() {
        val state = _now.value
        val target = nextIndex(state) ?: return
        goTo(target)
    }

    fun previous() {
        val state = _now.value
        if (active.exo.currentPosition > 3_000 || state.index == 0) scrubTo(0) else goTo(state.index - 1)
    }

    /** Moves within the current song. A mix under way is dropped: the listener has said where they want to be. */
    fun scrubTo(ms: Long) {
        dropMix()
        active.exo.seekTo(ms.coerceIn(0, (durationMs - 500).coerceAtLeast(0)))
        invalidateState()
        schedule()
    }

    val positionMs: Long get() = active.exo.currentPosition.coerceAtLeast(0)
    val durationMs: Long get() = active.exo.duration.takeIf { it > 0 } ?: _now.value.song?.durationMs ?: 0

    /** Lyrics tagged into the current file (ID3 USLT, Vorbis LYRICS or MP4 lyrics), if there are any. */
    fun embeddedLyrics(): String? = active.exo.currentTracks.groups.asSequence()
        .flatMap { group -> (0 until group.length).asSequence().map(group::getTrackFormat) }
        .mapNotNull { it.metadata }
        .flatMap { metadata -> (0 until metadata.length()).asSequence().map(metadata::get) }
        .firstNotNullOfOrNull { entry ->
            when (entry) {
                is VorbisComment -> entry.value.takeIf { entry.key.uppercase() in setOf("LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS") }
                is TextInformationFrame -> entry.values.firstOrNull().takeIf { entry.id == "USLT" }
                is BinaryFrame -> if (entry.id == "USLT") usltText(entry.data) else null
                else -> null
            }
        }?.takeIf { it.isNotBlank() }

    /** Encoding byte, three letters of language, a terminated description, then the words. */
    private fun usltText(data: ByteArray): String? = runCatching {
        val wide = data[0].toInt() in 1..2
        val charset = when (data[0].toInt()) { 0 -> Charsets.ISO_8859_1; 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; else -> Charsets.UTF_8 }
        var at = 4
        if (wide) { while (data[at].toInt() != 0 || data[at + 1].toInt() != 0) at += 2; at += 2 } else { while (data[at].toInt() != 0) at++; at++ }
        String(data, at, data.size - at, charset).trimEnd('\u0000')
    }.getOrNull()

    /** Puts the last session's queue back, paused where it was left. */
    fun restore(saved: SavedQueue, byId: Map<Long, Song>) {
        if (_now.value.queue.isNotEmpty()) return
        val current = saved.songs.getOrNull(saved.index)?.let(byId::get)
        val songs = saved.songs.mapNotNull(byId::get)
        if (songs.isEmpty()) return
        val index = if (current == null) 0 else saved.songs.take(saved.index).count { it in byId }
        setNow { it.copy(queue = songs.map { s -> QueueItem(nextUid++, s) }, index = index) }
        startCurrent(if (current == null) 0 else saved.positionMs, play = false)
    }

    fun savePlace() {
        val state = _now.value
        // A whole-library queue is kept as a window: the file is rewritten often.
        val from = (state.index - 50).coerceAtLeast(0)
        val songs = state.queue.drop(from).take(500).map { it.song.id }
        store.saveQueue(SavedQueue(songs, state.index - from, positionMs))
    }

    private fun setNow(change: (NowPlaying) -> NowPlaying) { _now.value = change(_now.value) }

    /** The queue moved under a planned mix: whatever was cued up may no longer be next. */
    private fun queueChanged() {
        val stage = this.stage
        if (stage is Stage.Armed && stage.item.uid != nextIndex(_now.value)?.let { _now.value.queue[it].uid }) dropMix()
        lookAhead()
        invalidateState()
        schedule()
    }

    private fun nextIndex(state: NowPlaying): Int? = when {
        state.index < state.queue.lastIndex -> state.index + 1
        state.repeat == Repeat.ALL && state.queue.isNotEmpty() -> 0
        else -> null
    }

    private fun goTo(index: Int) {
        setNow { it.copy(index = index) }
        startCurrent(0, play = true)
    }

    private fun startCurrent(positionMs: Long, play: Boolean) {
        dropMix()
        val item = _now.value.item ?: return
        if (play) playWhenReady = focus.request()
        if (!playWhenReady) focus.idle()
        store.remember(item.song)
        if (youtube.isReady(item.song)) {
            _loading.value = false
            active.load(item, positionMs, play = playWhenReady)
            return started()
        }
        // An online song is saved first; whatever is current when it lands is what plays.
        active.clear()
        _loading.value = true
        publishPlaying()
        invalidateState()
        fetching?.cancel()
        fetching = scope.launch {
            val fetched = runCatching { youtube.fetch(item.song) }.onFailure { Log.w(TAG, "Could not fetch ${item.song.title}", it) }
            if (_now.value.item?.uid != item.uid) return@launch
            _loading.value = false
            if (fetched.isFailure) {
                android.widget.Toast.makeText(context, "Couldn't load ${item.song.title}: ${fetched.exceptionOrNull()?.message ?: "no connection"}", android.widget.Toast.LENGTH_LONG).show()
                setPlaying(false)
            } else {
                active.load(item, positionMs, play = playWhenReady)
                started()
            }
        }
    }

    /** Bookkeeping for a song that has just become the current one. */
    private fun started() {
        extendQueue()
        lookAhead()
        publishPlaying()
        invalidateState()
        savePlace()
        schedule()
    }

    private var extending: Job? = null

    /** Keeps similar songs coming: tops the queue up before the last few have been reached. */
    private fun extendQueue() {
        val state = _now.value
        if (!settings.autoplay || state.repeat != Repeat.OFF || state.queue.size - state.index > KEEP_AHEAD || extending?.isActive == true) return
        extending = scope.launch {
            val more = runCatching { autoplay(state.queue.map { it.song }) }.onFailure { Log.w(TAG, "Autoplay found nothing", it) }.getOrDefault(emptyList())
            val have = _now.value.queue.mapTo(HashSet()) { it.song.id }
            val fresh = more.filter { it.id !in have }
            if (fresh.isEmpty() || _now.value.queue.isEmpty()) return@launch
            setNow { it.copy(queue = it.queue + fresh.map { s -> QueueItem(nextUid++, s) }) }
            ordered = ordered?.plus(_now.value.queue.takeLast(fresh.size))
            Log.i(TAG, "Autoplay added ${fresh.size}")
            queueChanged()
        }
    }

    private var nextTry = 0L

    /** Tries again for songs to play next, and for their files, when the network let the last attempt down. */
    private fun keepSupplied() {
        val clock = SystemClock.elapsedRealtime()
        if (clock < nextTry) return
        nextTry = clock + 12_000
        val state = _now.value
        if (state.queue.size - state.index <= KEEP_AHEAD) extendQueue()
        if (state.queue.getOrNull(state.index + 1)?.song?.let(youtube::isReady) == false) lookAhead()
    }

    /** Plays [song] and then whatever is like it. */
    fun radio(song: Song) = play(listOf(song))

    /** Measures the current song and the two after it, so a plan is ready long before it is needed. */
    private fun lookAhead() {
        val state = _now.value
        val missing = (state.index + 1..state.index + 2).mapNotNull { state.queue.getOrNull(it)?.song }.filterNot(youtube::isReady)
        // A queue that changed under a fetch wants something else now.
        val wanted = missing.map { it.id }
        if (missing.isNotEmpty() && (ahead?.isActive != true || wanted != aheadFor)) ahead?.cancel().also { aheadFor = wanted }.let { ahead = scope.launch {
            missing.forEach { song ->
                runCatching { youtube.fetch(song) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w(TAG, "Could not fetch ahead ${song.title}: ${it.message}") }
                // The next song can be measured while the one after it is still arriving.
                measureAhead()
            }
            measureAhead()
        } }
        measureAhead()
    }

    private fun measureAhead() {
        if (!settings.automix) return
        val state = _now.value
        analyzer.prepare((state.index..state.index + 2).mapNotNull { state.queue.getOrNull(it)?.song }.filter(youtube::isReady))
    }

    // ---- Mixing --------------------------------------------------------------

    private sealed interface Stage {
        data object Idle : Stage

        /** The next song is loaded and silent. [plan] is null when it will simply start when this one ends. */
        class Armed(val item: QueueItem, val index: Int, val plan: Mix?) : Stage

        class Blending(val item: QueueItem, val index: Int, val mix: Mix, val fromSong: Song, var handedOff: Boolean = false) : Stage
    }

    private class Mix(
        val plan: TransitionPlan,
        val render: MixRender,
        val start: Double,
        val end: Double,
        val cue: Double,
        /** Seconds of silent running before the blend, in which the beats are lined up. */
        val preroll: Double,
        val outgoing: TrackAnalysis,
        val incoming: TrackAnalysis,
    ) {
        val inRate = plan.incomingPlaybackRate
        val outRate = plan.outgoingPlaybackRate
        /** Seconds of the incoming song that pass for each second of the outgoing one. */
        val ratio = inRate / outRate
        val beatMatched = sharesBeat(plan, outgoing, incoming)
        val rampSteps = if (abs(outRate - 1) < 1e-4) 0 else ceil(abs(outRate - 1) / TEMPO_STEP).toInt()
        val rampBeat = if (outgoing.bpm > 0) 60 / outgoing.bpm else 0.5
        var rampStep = 0

        val errors = ArrayList<Double>()
        var nudgeUntil = 0L
        var quietUntil = 0L
        var rolling = false
    }

    private var stage: Stage = Stage.Idle

    // ---- Sleep timer, speed and sound ------------------------------------------

    /** When to stop: a clock time, the end of this song ([Long.MAX_VALUE]), or null. */
    private val _sleepAt = MutableStateFlow<Long?>(null)
    val sleepAt: StateFlow<Long?> = _sleepAt

    fun sleepIn(minutes: Int?) {
        _sleepAt.value = when (minutes) {
            null -> null
            0 -> Long.MAX_VALUE
            else -> SystemClock.elapsedRealtime() + minutes * 60_000L
        }
        if (stage == Stage.Idle) active.fader = 1f
        if (minutes == 0) dropMix()
    }

    /** The last seconds before sleep fade out rather than stop. */
    private fun driveSleep() {
        val at = _sleepAt.value ?: return
        val left = if (at == Long.MAX_VALUE) return else at - SystemClock.elapsedRealtime()
        if (left <= 0) {
            _sleepAt.value = null
            setPlaying(false)
            if (stage == Stage.Idle) active.fader = 1f
        } else if (left < SLEEP_FADE_MS && stage == Stage.Idle) active.fader = left / SLEEP_FADE_MS.toFloat()
    }

    /** Applies the listener's sound settings to both decks. */
    fun applySound(settings: Settings) {
        Equalizer.set(settings.equalizer, settings.bands)
        listOf(active, spare).forEach {
            it.listening = settings.speed
            it.exo.skipSilenceEnabled = settings.skipSilence
            it.pitch = Math.pow(2.0, settings.pitch / 12.0).toFloat()
        }
        Placement.left = (1f - settings.balance).coerceAtMost(1f)
        Placement.right = (1f + settings.balance).coerceAtMost(1f)
        Placement.mono = settings.mono
        Placement.karaoke = settings.karaoke
        level()
    }

    /** Turns loud masters down to a common level. Quiet ones are left alone rather than pushed into clipping. */
    private fun level() = listOf(active, spare).forEach { deck ->
        val levels = deck.item?.song?.takeIf { settings.normalize }?.let { analyzer.analysisFor(it).levelWindows }.orEmpty()
        val rms = levels.flatMap { it.values.asIterable() }.map { rmsFromLevel(it.toDouble()) }.filter { it > 0.01 }
        val loud = if (rms.isEmpty()) 0.0 else kotlin.math.sqrt(rms.sumOf { it * it } / rms.size)
        val gain = if (loud > 0) (TARGET_RMS / loud).coerceIn(0.35, 1.0).toFloat() else 1f
        // Moved a little at a time: a song may be measured while it is playing.
        deck.gain = if (abs(deck.gain - gain) < 0.02f || deck.fader == 0f) gain else deck.gain + (gain - deck.gain) * 0.12f
    }

    /** What is actually coming out, for the curious. */
    fun stats(): String {
        val format = active.exo.audioFormat ?: return ""
        val rate = format.bitrate.takeIf { it > 0 } ?: format.averageBitrate
        return listOfNotNull(
            format.sampleMimeType?.substringAfter('/')?.removePrefix("mpeg")?.ifEmpty { "MP3" }?.uppercase()?.replace("MP4A-LATM", "AAC"),
            "${format.sampleRate / 1000f} kHz", rate.takeIf { it > 0 }?.let { "${it / 1000} kbps" },
            if (format.channelCount == 2) "Stereo" else "${format.channelCount} ch",
        ).joinToString("  ·  ")
    }

    private val tick = Runnable {
        runCatching(::onTick).onFailure { Log.e(TAG, "Tick failed", it) }
        schedule()
    }

    private fun schedule() {
        handler.removeCallbacks(tick)
        if (!playWhenReady || _now.value.queue.isEmpty()) return
        val close = stage.let { it is Stage.Blending || it is Stage.Armed && it.plan != null }
        handler.postDelayed(tick, if (close) FADE_TICK_MS else IDLE_TICK_MS)
    }

    private fun onTick() {
        countPlay()
        driveSleep()
        level()
        keepSupplied()
        ease.step()
        when (val s = stage) {
            Stage.Idle -> considerNext()
            is Stage.Armed -> s.plan?.let { approach(s, it) }
            is Stage.Blending -> blend(s)
        }
    }

    private fun considerNext() {
        val state = _now.value
        val current = state.item ?: return
        // Stopping after this song means nothing may be mixed into it.
        if (_sleepAt.value == Long.MAX_VALUE) { _upcoming.value = null; return }
        val nextAt = if (state.repeat == Repeat.ONE) null else nextIndex(state)
        val next = nextAt?.let { state.queue[it] }
        if (next == null || active.exo.playbackState != Player.STATE_READY || !youtube.isReady(next.song)) {
            _upcoming.value = null
            return
        }
        val position = active.seconds
        val duration = durationMs / 1000.0
        val plan = plan(current.song, next.song, state.shuffle, position, duration)
        _upcoming.value = plan?.let {
            UpcomingMix((it.transitionStart * 1000).toLong(), (it.transitionEnd * 1000).toLong(), it.transitionStyle,
                sharesBeat(it, analyzer.analysisFor(current.song), analyzer.analysisFor(next.song)))
        }
        if (plan == null) {
            if (duration - position < GAPLESS_LEAD) arm(Stage.Armed(next, nextAt, null), 0.0)
            return
        }
        val ramp = plan.outgoingPlaybackRate.let { rate ->
            if (abs(rate - 1) < 1e-4) 0.0 else ceil(abs(rate - 1) / TEMPO_STEP) * plan.beatSeconds.coerceAtLeast(0.3)
        }
        if (position < plan.transitionStart - ramp - ARM_LEAD) return

        // Arriving late (a seek into the last seconds) still mixes, over what is left.
        val start = maxOf(plan.transitionStart, position + LATE_START)
        if (plan.transitionEnd - start < MIN_BLEND && plan.transitionStyle != TransitionStyle.GAPLESS) {
            if (duration - position < GAPLESS_LEAD) arm(Stage.Armed(next, nextAt, null), 0.0)
            return
        }
        val ratio = plan.incomingPlaybackRate / plan.outgoingPlaybackRate
        val cue = plan.incomingCueTime + (start - plan.transitionStart) * ratio
        // Armed late, there is only time for a short run-in; what is left has to cover loading the file.
        val preroll = minOf(PREROLL, cue / plan.incomingPlaybackRate, start - position - LOAD_TIME).coerceAtLeast(0.0)
        val mix = Mix(
            plan, MixRender(plan), start, plan.transitionEnd, cue, preroll,
            analyzer.analysisFor(current.song), analyzer.analysisFor(next.song),
        )
        Log.i(TAG, "Mix ${current.song.title} -> ${next.song.title}: ${plan.reason} ${plan.transitionStyle} " +
            "at ${"%.1f".format(start)}s for ${"%.1f".format(mix.end - start)}s, cue ${"%.1f".format(cue)}s, " +
            "rates ${"%.3f".format(mix.outRate)}/${"%.3f".format(mix.inRate)}, clash ${"%.2f".format(plan.vocalOverlap)}")
        arm(Stage.Armed(next, nextAt, mix), cue - preroll * plan.incomingPlaybackRate)
    }

    private fun arm(armed: Stage.Armed, at: Double) {
        spare.load(armed.item, (at * 1000).toLong(), play = false, volume = if (armed.plan == null) 1f else 0f,
            speed = armed.plan?.inRate?.toFloat() ?: 1f)
        stage = armed
    }

    private fun plan(from: Song, to: Song, shuffled: Boolean, position: Double, duration: Double): TransitionPlan? {
        val s = settings
        if (!s.automix && s.crossfadeSeconds == 0) return null
        val inOrder = !shuffled && from.albumId == to.albumId && to.track == from.track + 1
        if (!s.automix && inOrder) return null
        return planTransition(
            analysis = analyzer.analysisFor(from),
            nextAnalysis = analyzer.analysisFor(to),
            currentTrack = from.info(),
            nextTrack = to.info(),
            currentTime = position,
            duration = duration,
            fadeSeconds = (if (s.crossfadeSeconds == 0) 6 else s.crossfadeSeconds).toDouble(),
            mode = if (s.automix) CrossfadeMode.SMART else CrossfadeMode.STANDARD,
            albumSequential = inOrder,
            advanced = s.automix,
            phraseBars = s.phraseBars,
        ).takeIf { !it.blocked && it.transitionEnd > it.transitionStart }
    }

    private fun Song.info() = TransitionTrackInfo(key, durationMs, title, artist, album, albumId.toString())

    /** The seconds before the blend: bring the tempo up, then roll the next song silently and line it up. */
    private fun approach(armed: Stage.Armed, mix: Mix) {
        val position = active.seconds
        if (mix.rampStep < mix.rampSteps) {
            val from = mix.start - mix.rampSteps * mix.rampBeat
            val due = ((position - from) / mix.rampBeat + 1).toInt().coerceIn(0, mix.rampSteps)
            if (due > mix.rampStep) {
                ease.cancel()
                mix.rampStep = due
                active.setRate((1 + (mix.outRate - 1) * due / mix.rampSteps).toFloat())
            }
        }
        if (!mix.rolling && position >= mix.start - mix.preroll * mix.outRate) {
            mix.rolling = true
            mix.quietUntil = SystemClock.elapsedRealtime() + 350
            spare.exo.playWhenReady = true
        }
        if (mix.rolling) align(mix, active, spare, SILENT_NUDGE)
        if (position >= mix.start && mix.rolling) {
            val from = _now.value.song ?: return
            stage = Stage.Blending(armed.item, armed.index, mix, from).also(::blend)
        }
    }

    private fun blend(s: Stage.Blending) {
        val out = if (s.handedOff) spare else active
        val into = if (s.handedOff) active else spare
        val span = s.mix.end - s.mix.start
        val ended = out.exo.playbackState == Player.STATE_ENDED || out.exo.playbackState == Player.STATE_IDLE
        val progress = if (ended) 1f else ((out.seconds - s.mix.start) / span).toFloat().coerceIn(0f, 1f)

        val levels = s.mix.render.levels(progress)
        into.fader = levels.incoming
        out.fader = levels.outgoing
        // The filters sit ahead of the sink's buffer, so they are aimed at when they will be heard.
        val filters = s.mix.render.filters((progress + Deck.FILTER_LEAD_MS / 1000f / span.toFloat()).coerceAtMost(1f))
        into.aim(filters.incoming)
        out.aim(filters.outgoing)
        if (progress < 0.35f) align(s.mix, out, into, HEARD_NUDGE)
        else if (s.mix.nudgeUntil != 0L) endNudge(s.mix, into)

        _mix.value = MixView(s.fromSong, s.item.song, progress, s.mix.plan.transitionStyle, s.mix.beatMatched)
        if (!s.handedOff && progress >= s.mix.render.handoffAt) {
            s.handedOff = true
            takeOver(s.item)
        }
        if (progress >= 1f) finish(s)
    }

    /** The incoming deck becomes the player: from here on it is the song on screen. */
    private fun takeOver(item: QueueItem) {
        val old = active
        active = spare
        spare = old
        _upcoming.value = null
        setNow { it.copy(index = it.queue.indexOfFirst { q -> q.uid == item.uid }.coerceAtLeast(0)) }
        started()
    }

    private fun finish(s: Stage.Blending) {
        stage = Stage.Idle
        _mix.value = null
        spare.clear()
        active.fader = 1f
        active.aim(Cutoffs.OPEN)
        ease.begin(s.mix.inRate, s.mix.incoming)
    }

    /** Ends any mix now, leaving [active] alone at its own tempo. */
    private fun dropMix() {
        val was = stage
        stage = Stage.Idle
        _mix.value = null
        _upcoming.value = null
        ease.cancel()
        if (was != Stage.Idle) {
            spare.clear()
            active.fader = 1f
            active.aim(Cutoffs.OPEN)
        }
        active.setRate(1f)
    }

    /**
     * Rides the incoming song's speed for a moment to put its beats on the outgoing
     * ones: measure (the median of a few readings), nudge for exactly long enough to
     * close the gap, wait for the buffer to play it out, measure again.
     */
    private fun align(mix: Mix, out: Deck, into: Deck, nudge: Double) {
        val clock = SystemClock.elapsedRealtime()
        if (mix.nudgeUntil != 0L) {
            if (clock >= mix.nudgeUntil) endNudge(mix, into)
            return
        }
        if (!mix.beatMatched || clock < mix.quietUntil || !out.exo.isPlaying || !into.exo.isPlaying) return
        // Sampled together, incoming first and last, so a slow read does not look like drift.
        val before = into.seconds
        val outAt = out.seconds
        val inAt = (before + into.seconds) / 2
        val linear = inAt - (mix.cue + (outAt - mix.start) * mix.ratio)
        mix.errors += BeatPhase.error(mix.outgoing, outAt, mix.incoming, inAt, mix.ratio, linear)
        if (mix.errors.size < 5) return
        val error = mix.errors.sorted()[2]
        mix.errors.clear()
        Log.d(TAG, "Beat error ${(error * 1000).roundToInt()} ms")
        if (abs(error) < 0.008) {
            mix.quietUntil = clock + 500
            return
        }
        into.setRate((mix.inRate * if (error > 0) 1 - nudge else 1 + nudge).toFloat())
        mix.nudgeUntil = clock + (abs(error) / (mix.inRate * nudge) * 1000).toLong().coerceIn(1, 1_500)
    }

    private fun endNudge(mix: Mix, into: Deck) {
        into.setRate(mix.inRate.toFloat())
        mix.nudgeUntil = 0
        mix.quietUntil = SystemClock.elapsedRealtime() + 400
    }

    /** Walks a beat-matched song back to its own tempo, a step per beat, too small to hear. */
    private val ease = object {
        private var rate = 1.0
        private var stepSize = 0.0
        private var beatMs = 500L
        private var nextAt = 0L
        private var running = false

        fun begin(from: Double, analysis: TrackAnalysis) {
            if (abs(from - 1) < 1e-4) return active.setRate(1f)
            rate = from
            stepSize = (from - 1) / ceil(abs(from - 1) / TEMPO_STEP)
            beatMs = if (analysis.bpm > 0) (60_000 / analysis.bpm).toLong() else 500
            nextAt = active.exo.currentPosition + beatMs
            running = true
            active.setRate(rate.toFloat())
        }

        fun step() {
            if (!running || stage is Stage.Blending || active.exo.currentPosition < nextAt) return
            rate -= stepSize
            nextAt += beatMs
            if (abs(rate - 1) < 1e-4) {
                rate = 1.0
                running = false
            }
            active.setRate(rate.toFloat())
        }

        fun cancel() { running = false }
    }

    private var heardAt = 0L
    private var heard = 0L

    private fun countPlay() {
        val clock = SystemClock.elapsedRealtime()
        if (clock - heardAt < 2_000) heard += clock - heardAt
        heardAt = clock
        if (heard > 20_000) { store.listened(heard); heard = 0 }
        val item = _now.value.item ?: return
        if (countedUid != item.uid && positionMs > minOf(30_000, durationMs / 2)) {
            countedUid = item.uid
            store.played(item.song.id)
            onListen(item.song, System.currentTimeMillis() - positionMs)
        }
    }

    // ---- Deck events ---------------------------------------------------------

    override fun onChanged(deck: Deck) {
        if (deck === active) {
            publishPlaying()
            invalidateState()
        }
    }

    override fun onEnded(deck: Deck) {
        if (deck !== active) return
        val state = _now.value
        if (_sleepAt.value == Long.MAX_VALUE) {
            _sleepAt.value = null
            active.exo.seekTo(0)
            return setPlaying(false)
        }
        if (state.repeat == Repeat.ONE) {
            countedUid = -1
            active.exo.seekTo(0)
            return
        }
        when (val s = stage) {
            is Stage.Armed -> {
                // Nothing to blend (or the blend never got its turn): the next song is loaded, so just start it.
                stage = Stage.Idle
                spare.fader = 1f
                spare.setRate(1f)
                if (s.plan != null) spare.exo.seekTo(0)
                spare.exo.playWhenReady = playWhenReady
                takeOver(s.item)
                spare.clear()
            }
            is Stage.Blending -> blend(s)
            Stage.Idle -> {
                val next = nextIndex(state)
                if (next != null) goTo(next) else {
                    active.exo.seekTo(0)
                    setPlaying(false)
                }
            }
        }
    }

    override fun onFailed(deck: Deck, error: PlaybackException) {
        Log.w(TAG, "Could not play ${deck.item?.song?.title}", error)
        val state = _now.value
        if (deck !== active) {
            // The next song is unreadable: take it out and let the one after it be cued instead.
            val bad = deck.item?.uid
            dropMix()
            if (bad != null) remove(bad)
            return
        }
        val next = nextIndex(state)
        if (next != null && next != state.index && state.queue.size > 1) {
            val bad = state.item!!.uid
            setNow { it.copy(index = next) }
            remove(bad)
            startCurrent(0, play = playWhenReady)
        } else setPlaying(false)
    }

    // ---- Play, pause and audio focus -------------------------------------------

    private fun setPlaying(play: Boolean) {
        if (play && _now.value.item == null) return
        playWhenReady = play && focus.request()
        if (!playWhenReady) focus.idle()
        if (playWhenReady && active.item != null && active.exo.playbackState == Player.STATE_IDLE) active.exo.prepare()
        active.exo.playWhenReady = playWhenReady
        val s = stage
        spare.exo.playWhenReady = playWhenReady && (s is Stage.Blending || s is Stage.Armed && s.plan?.rolling == true)
        publishPlaying()
        invalidateState()
        if (!playWhenReady) savePlace()
        schedule()
    }

    private fun publishPlaying() {
        if (_now.value.playing != playWhenReady) setNow { it.copy(playing = playWhenReady) }
    }

    private val focus = object : AudioManager.OnAudioFocusChangeListener {
        private val manager = context.getSystemService(AudioManager::class.java)
        private var held = false
        private var resume = false
        private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setOnAudioFocusChangeListener(this, handler)
            .build()
        private val noisy = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = setPlaying(false)
        }
        private var listening = false

        fun request(): Boolean {
            resume = false
            if (!held) held = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (held && !listening) {
                ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    ContextCompat.RECEIVER_NOT_EXPORTED)
                listening = true
            }
            return held
        }

        /** Headphones coming out only matters while something is playing. */
        fun idle() {
            if (listening) context.unregisterReceiver(noisy)
            listening = false
        }

        override fun onAudioFocusChange(change: Int) {
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    held = false
                    setPlaying(false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (playWhenReady) {
                    setPlaying(false)
                    resume = true
                }
                AudioManager.AUDIOFOCUS_GAIN -> if (resume) setPlaying(true)
            }
        }
    }

    // ---- The Player the system sees ----------------------------------------------

    override fun getState(): State {
        val state = _now.value
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setRepeatMode(when (state.repeat) {
                Repeat.OFF -> Player.REPEAT_MODE_OFF
                Repeat.ALL -> Player.REPEAT_MODE_ALL
                Repeat.ONE -> Player.REPEAT_MODE_ONE
            })
            .setShuffleModeEnabled(state.shuffle)
        if (state.queue.isEmpty()) return builder.setPlaybackState(Player.STATE_IDLE).build()
        // A window of the queue: the whole library shuffled is thousands of items for the system to copy.
        windowStart = (state.index - 10).coerceAtLeast(0)
        val items = state.queue.subList(windowStart, minOf(state.queue.size, windowStart + 40)).map { it.data() }
        val deck = active.exo
        return builder
            .setPlaylist(items)
            .setCurrentMediaItemIndex(state.index - windowStart)
            .setContentPositionMs { deck.currentPosition.coerceAtLeast(0) }
            .setPlaybackState(if (deck.playbackState == Player.STATE_READY) Player.STATE_READY else Player.STATE_BUFFERING)
            .build()
    }

    private val datas = HashMap<Long, MediaItemData>()

    private fun QueueItem.data(): MediaItemData {
        if (datas.size > 400) datas.clear()
        return datas.getOrPut(uid) {
            val metadata = MediaMetadata.Builder()
                .setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album)
                .setArtworkUri(if (song.thumb != null) Uri.parse(song.thumb) else ContentUris.withAppendedId(ALBUM_ART, song.albumId))
                .setIsPlayable(true).setIsBrowsable(false)
                .build()
            MediaItemData.Builder(uid)
                .setMediaItem(MediaItem.Builder().setMediaId(song.key).setUri(song.uri).setMediaMetadata(metadata).build())
                .setMediaMetadata(metadata)
                .setDurationUs(song.durationMs * 1000)
                .setIsSeekable(true)
                .build()
        }
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> = done { setPlaying(playWhenReady) }
    override fun handlePrepare(): ListenableFuture<*> = done { }
    override fun handleStop(): ListenableFuture<*> = done { setPlaying(false) }
    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> =
        done { if (shuffleModeEnabled != _now.value.shuffle) toggleShuffle() }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> = done {
        setNow { it.copy(repeat = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> Repeat.ONE
            Player.REPEAT_MODE_ALL -> Repeat.ALL
            else -> Repeat.OFF
        }) }
        queueChanged()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> = done {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> previous()
            else -> {
                val target = windowStart + mediaItemIndex
                val ms = if (positionMs == androidx.media3.common.C.TIME_UNSET) 0 else positionMs
                if (target == _now.value.index || mediaItemIndex < 0) scrubTo(ms)
                else if (target in _now.value.queue.indices) goTo(target)
            }
        }
    }

    private inline fun done(action: () -> Unit): ListenableFuture<*> {
        action()
        return Futures.immediateVoidFuture()
    }

    private companion object {
        const val TAG = "HaloPlayer"

        /** Whether both grids are trusted and the planned speeds bring them to one tempo. */
        fun sharesBeat(plan: TransitionPlan, from: TrackAnalysis, to: TrackAnalysis): Boolean =
            (plan.transitionStyle == TransitionStyle.DJ_BLEND || plan.transitionStyle == TransitionStyle.DJ_FILTER) &&
                from.beatConfidence >= MIN_BEATMATCH_CONFIDENCE && to.beatConfidence >= MIN_BEATMATCH_CONFIDENCE &&
                stretchReachable(from.bpm, to.bpm) &&
                abs(plan.incomingPlaybackRate / plan.outgoingPlaybackRate / incomingRateBetween(from.bpm, to.bpm) - 1) < 0.002

        val ALBUM_ART: Uri = Uri.parse("content://media/external/audio/albumart")

        /** About -15 dBFS. */
        const val TARGET_RMS = 0.178
        const val SLEEP_FADE_MS = 6_000L
        const val FADE_TICK_MS = 30L
        const val IDLE_TICK_MS = 250L
        /** Seconds before a blend at which the next song is loaded. */
        const val ARM_LEAD = 6.0
        const val KEEP_AHEAD = 3
        const val GAPLESS_LEAD = 8.0
        const val PREROLL = 2.5
        const val LATE_START = 1.2
        const val LOAD_TIME = 0.6
        const val MIN_BLEND = 1.5
        /** The largest tempo step per beat: under what anyone hears as the tempo moving. */
        const val TEMPO_STEP = 0.0075
        const val SILENT_NUDGE = 0.25
        const val HEARD_NUDGE = 0.03

        val COMMANDS: Player.Commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_SET_SHUFFLE_MODE,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
        ).build()
    }
}
