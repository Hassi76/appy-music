package com.halo.music.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import com.halo.music.automix.Cutoffs
import com.music.bitchord.playback.TransitionFilter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Five peaking filters, shared by both decks so a mix keeps its tone. */
object Equalizer {
    val FREQUENCIES = floatArrayOf(60f, 230f, 910f, 3_600f, 14_000f)
    /** Null while flat or off, so the decks can skip the work. */
    @Volatile var gains: FloatArray? = null
        private set

    fun set(on: Boolean, bands: List<Float>) {
        gains = if (on && bands.any { it != 0f }) FloatArray(5) { bands.getOrElse(it) { 0f } } else null
    }
}

/** Left and right gains, and whether the two are summed. */
object Placement {
    @Volatile var left = 1f
    @Volatile var right = 1f
    @Volatile var mono = false
    /** How much of what both ears share, which is mostly the singer, is taken out. */
    @Volatile var karaoke = 0f
    val plain get() = left == 1f && right == 1f && !mono && karaoke == 0f
}

private class EqualizerFilter(private val channels: Int, private val rate: Int) {
    private var made: FloatArray? = null
    private val c = Array(5) { FloatArray(5) }
    private val z = FloatArray(channels * 10)
    private var trim = 1f

    fun prepare(gains: FloatArray) {
        if (made === gains) return
        made = gains
        // Boosts are paid for up front, so a loud master does not clip.
        trim = 10f.pow(-maxOf(0f, gains.max()) * 0.7f / 20)
        gains.forEachIndexed { i, db ->
            val a = 10.0.pow(db / 40.0)
            val w = 2 * Math.PI * minOf(Equalizer.FREQUENCIES[i].toDouble(), rate * 0.45) / rate
            val alpha = sin(w) / (2 * 0.9)
            val a0 = 1 + alpha / a
            c[i][0] = ((1 + alpha * a) / a0).toFloat()
            c[i][1] = (-2 * cos(w) / a0).toFloat()
            c[i][2] = ((1 - alpha * a) / a0).toFloat()
            c[i][3] = c[i][1]
            c[i][4] = ((1 - alpha / a) / a0).toFloat()
        }
    }

    fun run(channel: Int, input: Float): Float {
        var x = input * trim
        for (i in 0 until 5) {
            val at = (channel * 5 + i) * 2
            val k = c[i]
            val y = k[0] * x + z[at]
            z[at] = k[1] * x - k[3] * y + z[at + 1]
            z[at + 1] = k[2] * x - k[4] * y
            x = y
        }
        return x
    }
}

/** BitChord's transition filter (24 dB/octave high- and low-pass), run on 16-bit PCM. */
@OptIn(UnstableApi::class)
class MixProcessor : BaseAudioProcessor() {
    private val filter = TransitionFilter()
    private var channels = 0
    private var equalizer: EqualizerFilter? = null
    private var bass = 0f
    private var glide = 0f

    fun aim(cutoffs: Cutoffs) = filter.setCutoffs(cutoffs.lowPass, cutoffs.highPass)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        channels = inputAudioFormat.channelCount
        filter.configure(channels, inputAudioFormat.sampleRate)
        equalizer = EqualizerFilter(channels, inputAudioFormat.sampleRate)
        // Kick and bass sit in the middle with the voice, so what is under 160 Hz is left alone.
        glide = (1 - kotlin.math.exp(-2 * Math.PI * 160 / inputAudioFormat.sampleRate)).toFloat()
        bass = 0f
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0 || channels == 0) return
        val output = replaceOutputBuffer(size)
        val eq = Equalizer.gains?.let { gains -> equalizer?.also { it.prepare(gains) } }
        val placed = channels == 2 && !Placement.plain
        if (filter.parked && eq == null && !placed) {
            output.put(inputBuffer)
        } else {
            inputBuffer.order(ByteOrder.nativeOrder())
            output.order(ByteOrder.nativeOrder())
            var left = size / (2 * channels)
            while (left > 0) {
                val block = minOf(left, TransitionFilter.GLIDE_FRAMES)
                filter.advance()
                repeat(block) {
                    if (placed) {
                        var l = filter.filter(0, inputBuffer.short / 32768f)
                        var r = filter.filter(1, inputBuffer.short / 32768f)
                        if (eq != null) { l = eq.run(0, l); r = eq.run(1, r) }
                        val less = Placement.karaoke
                        if (less > 0f) {
                            val middle = (l + r) / 2
                            bass += (middle - bass) * glide
                            val voice = (middle - bass) * less
                            l -= voice; r -= voice
                        }
                        if (Placement.mono) { l = (l + r) / 2; r = l }
                        output.putShort((l * Placement.left * 32768f).toInt().coerceIn(-32768, 32767).toShort())
                        output.putShort((r * Placement.right * 32768f).toInt().coerceIn(-32768, 32767).toShort())
                    } else for (channel in 0 until channels) {
                        var sample = filter.filter(channel, inputBuffer.short / 32768f)
                        if (eq != null) sample = eq.run(channel, sample)
                        output.putShort((sample * 32768f).toInt().coerceIn(-32768, 32767).toShort())
                    }
                }
                left -= block
            }
        }
        output.flip()
    }
}

/** One of the player's two turntables. */
@OptIn(UnstableApi::class)
class Deck(context: Context, private val handler: Handler, private val listener: Listener) {
    interface Listener {
        fun onChanged(deck: Deck)
        fun onEnded(deck: Deck)
        fun onFailed(deck: Deck, error: PlaybackException)
    }

    private val mix = MixProcessor()
    var item: QueueItem? = null
        private set

    val exo: ExoPlayer = ExoPlayer.Builder(context, object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(mix))
                // Tempo runs through Sonic, not the AudioTrack: phones crackle when the track's own speed moves.
                .setEnableAudioTrackPlaybackParams(false)
                .setEnableFloatOutput(false)
                // A short buffer, so a filter move is heard close to when it is made.
                .setAudioTrackBufferSizeProvider(
                    DefaultAudioTrackBufferSizeProvider.Builder()
                        .setMinPcmBufferDurationUs(FILTER_LEAD_MS * 1_000)
                        .setMaxPcmBufferDurationUs(FILTER_LEAD_MS * 1_000)
                        .build(),
                )
                .build()
    })
        // Both decks play at once in a mix, so focus belongs to the player above them.
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            false,
        )
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    init {
        exo.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = listener.onChanged(this@Deck)
            override fun onPlaybackStateChanged(state: Int) {
                // Posted: the player must finish its own callbacks before a deck is reloaded.
                if (state == Player.STATE_ENDED) {
                    val ended = item
                    handler.post { if (item === ended && exo.playbackState == Player.STATE_ENDED) listener.onEnded(this@Deck) }
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                handler.post { listener.onFailed(this@Deck, error) }
            }
        })
    }

    fun load(next: QueueItem, positionMs: Long, play: Boolean, volume: Float = 1f, speed: Float = 1f) {
        item = next
        mix.aim(Cutoffs.OPEN)
        fader = volume
        setRate(speed)
        exo.setMediaItem(MediaItem.fromUri(next.song.uri), positionMs.coerceAtLeast(0))
        exo.playWhenReady = play
        exo.prepare()
    }

    fun clear() {
        item = null
        exo.playWhenReady = false
        exo.stop()
        exo.clearMediaItems()
        setRate(1f)
        fader = 1f
        mix.aim(Cutoffs.OPEN)
    }

    fun aim(cutoffs: Cutoffs) = mix.aim(cutoffs)

    private var rate = 1f
    /** The listener's own speed, under whatever a mix asks for. */
    var listening = 1f
        set(value) { if (field != value) { field = value; setRate(rate) } }

    var pitch = 1f
        set(value) { if (field != value) { field = value; setRate(rate) } }

    fun setRate(rate: Float) {
        this.rate = rate
        val wanted = androidx.media3.common.PlaybackParameters(rate * listening, pitch)
        if (exo.playbackParameters != wanted) exo.playbackParameters = wanted
    }

    /** The mix's fader, under which [gain] levels a loud or quiet song. */
    var fader = 1f
        set(value) { field = value; exo.volume = value * gain }
    var gain = 1f
        set(value) { field = value; exo.volume = fader * value }


    val seconds: Double get() = exo.currentPosition / 1000.0

    companion object {
        /** The sink's buffer: how far ahead of the speaker the filters run. */
        const val FILTER_LEAD_MS = 250
    }
}
