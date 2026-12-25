package com.halo.music

import android.app.Application
import android.util.Log
import com.halo.music.account.GoogleAccount
import com.halo.music.account.Scrobbler
import com.halo.music.account.SecureStore
import com.halo.music.account.SpotifyAccount
import com.halo.music.account.SpotifyList
import com.halo.music.automix.SongAnalyzer
import com.halo.music.library.Artwork
import com.halo.music.library.Library
import com.halo.music.library.Song
import com.halo.music.library.UserStore
import com.halo.music.online.YouTubeMusic
import com.halo.music.player.HaloPlayer
import com.music.bitchord.playback.smart.AnalysisLog
import com.music.bitchord.playback.smart.incomingRateBetween
import com.music.bitchord.playback.smart.stretchReachable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.random.Random

class HaloApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val store by lazy { UserStore(this, scope) }
    val library by lazy { Library(this, scope, store) }
    val youtube by lazy { YouTubeMusic(this) }
    private val secure by lazy { SecureStore(this) }
    val sources by lazy { com.halo.music.online.Sources(secure) { store.data.value.settings.everySource } }
    val lastFm by lazy { com.halo.music.account.LastFm(secure) }
    var proxyPassword: String?
        get() = secure.get("proxy")
        set(value) { secure.put("proxy", value?.ifEmpty { null }); routeProxy() }

    private fun routeProxy() = com.halo.music.online.ProxyRoute.apply(store.data.value.settings, proxyPassword)
    val google by lazy { GoogleAccount(secure, youtube) }
    val spotify by lazy { SpotifyAccount(secure) }
    val scrobbler by lazy { Scrobbler(secure) }
    val artwork by lazy { Artwork(this) }
    val analyzer by lazy { SongAnalyzer(this) }
    val player by lazy { HaloPlayer(this, analyzer, store, youtube, scope, ::keepGoing) }

    class Importing(val title: String, val about: String, val part: Float)
    private val _importing = MutableStateFlow<Importing?>(null)
    val importing: StateFlow<Importing?> = _importing

    /** Finds each of a Spotify playlist's songs on YouTube Music and saves them as a playlist here. */
    fun importSpotify(list: SpotifyList) {
        if (_importing.value?.part?.let { it < 1f } == true) return
        scope.launch {
            _importing.value = Importing(list.name, "Reading the playlist…", 0f)
            try {
                val tracks = spotify.tracks(list.id)
                val found = ArrayList<Song>()
                tracks.forEachIndexed { i, track ->
                    _importing.value = Importing(list.name, "${i + 1} of ${tracks.size}: ${track.title}", i.toFloat() / tracks.size)
                    // The right song is about the same length; anything else is a remix, a live cut or a cover.
                    val hits = runCatching { youtube.search("${track.title} ${track.artist}") }.getOrDefault(emptyList()).take(6)
                    (hits.firstOrNull { kotlin.math.abs(it.durationMs - track.durationMs) < 4_000 } ?: hits.firstOrNull { kotlin.math.abs(it.durationMs - track.durationMs) < 15_000 })?.let(found::add)
                }
                found.forEach(store::remember)
                store.createPlaylist(list.name, found.map { it.id }.distinct())
                _importing.value = Importing(list.name, "Saved ${found.size} of ${tracks.size} songs to your playlists", 1f)
            } catch (e: Exception) {
                _importing.value = Importing(list.name, e.message ?: "The import stopped", 1f)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        if (store.data.value.settings.performance) store.settings { it.untangled() }
        // Set before anything is asked of the network, so nothing slips out beside it.
        routeProxy()
        scope.launch { store.data.map { d -> d.settings.let { listOf(it.proxyKind, it.proxyHost, it.proxyPort, it.proxyUser) } }.distinctUntilChanged().collect { routeProxy() } }
        scope.launch { player.now.map { it.song?.id to it.playing }.distinctUntilChanged().collect { com.halo.music.player.PlayerWidget.draw(this@HaloApp) } }
        AnalysisLog.install { message, error -> if (error != null) Log.w("HaloAnalysis", message, error) else Log.d("HaloAnalysis", message) }
        scope.launch { store.data.map { it.settings }.distinctUntilChanged().collect(player::applySound) }
        // Scrobble what is playing now, and then again once it counts as a listen.
        scope.launch { player.now.map { it.song to it.playing }.distinctUntilChanged().collect { (song, playing) -> if (song != null && playing) { scrobbler.playing(song); lastFm.playing(song) } } }
        player.onListen = { song, startedAt -> scope.launch { scrobbler.played(song, startedAt); lastFm.played(song, startedAt) } }
        scope.launch {
            val catalog = library.catalog.first { it.loaded && it.byId.isNotEmpty() }
            player.restore(store.data.value.queue, catalog.byId)
        }
    }

    /** The next songs for Autoplay: YouTube's own suggestions for an online song, the nearest of your own otherwise. */
    private suspend fun keepGoing(queue: List<Song>): List<Song> {
        val last = queue.lastOrNull() ?: return emptyList()
        if (last.remoteId != null) return if (store.data.value.settings.online) youtube.similar(last) else emptyList()
        val picks = ArrayList<Song>()
        repeat(5) { nearest(picks.lastOrNull() ?: last, queue + picks)?.let(picks::add) }
        return picks
    }

    /** Close in genre and artist, mixable in tempo, and not just heard. */
    private fun nearest(last: Song, queue: List<Song>): Song? {
        val recent = queue.takeLast(60).mapTo(HashSet()) { it.id }
        val favourites = store.data.value.favourites
        val tempo = analyzer.analysisFor(last).bpm
        return library.catalog.value.songs.asSequence()
            .filter { it.id !in recent }
            .map { song ->
                var score = Random.nextDouble() * 2
                if (song.genre.isNotEmpty() && song.genre == last.genre) score += 2
                if (song.artist == last.artist) score += 1
                if (song.id in favourites) score += 0.7
                song to score
            }
            .sortedByDescending { it.second }.take(12)
            .maxByOrNull { (song, score) ->
                val bpm = analyzer.analysisFor(song).bpm
                val fits = tempo > 0 && bpm > 0 && stretchReachable(tempo, bpm)
                score + if (fits) 2 - 10 * kotlin.math.abs(incomingRateBetween(tempo, bpm) - 1) else 0.0
            }?.first
    }

    companion object {
        private lateinit var instance: HaloApp
        fun get(): HaloApp = instance
    }
}
