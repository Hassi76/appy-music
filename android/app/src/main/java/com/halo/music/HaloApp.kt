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
import com.halo.music.online.LinkedList
import com.halo.music.online.LinkedTrack
import com.halo.music.online.PlaylistLink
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
import kotlinx.coroutines.isActive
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
    /** Which account a kept page belongs to, without keeping the account itself. */
    private fun owner() = google.session.value?.let { (it.dataSyncId ?: it.cookie).hashCode().toString() }
    val homeFeed by lazy { com.halo.music.account.Feed(scope, java.io.File(filesDir, "home-feed.json"), ::owner) { google.home() } }
    val newFeed by lazy { com.halo.music.account.Feed(scope, java.io.File(filesDir, "new-feed.json"), ::owner) { google.explore() } }
    val spotifyWeb by lazy { com.halo.music.account.SpotifyWeb(this, secure) }
    val spotify by lazy { SpotifyAccount(secure) }
    val scrobbler by lazy { Scrobbler(secure) }
    val artwork by lazy { Artwork(this) }
    val performance by lazy { Performance(this) }
    val updates by lazy { com.halo.music.online.Updates(this, scope) }
    val analyzer by lazy { SongAnalyzer(this) }
    val player by lazy { HaloPlayer(this, analyzer, store, youtube, scope, ::keepGoing) }

    /** How an import is going. [playlist] is the one it made here, and [missed] the songs it could not find. */
    class Importing(val title: String, val about: String, val part: Float, val playlist: Long? = null, val missed: List<String> = emptyList())
    private val _importing = MutableStateFlow<Importing?>(null)
    val importing: StateFlow<Importing?> = _importing
    private val busyImporting get() = _importing.value?.part?.let { it < 1f } == true

    fun importSpotify(list: SpotifyList) = bring(list.name, toApp = true, toYouTube = false) {
        LinkedList("Spotify", list.name, (if (spotifyWeb.signedIn.value) spotifyWeb.tracks(list.id) else spotify.tracks(list.id)).map { LinkedTrack(it.title, it.artist, it.durationMs) })
    }

    suspend fun spotifyLists(): List<SpotifyList> = if (spotifyWeb.signedIn.value) spotifyWeb.playlists() else spotify.playlists()

    /** Plays a song known only by name: its recording on YouTube Music, or in full quality where a source has it. False when nothing matches. */
    suspend fun playNamed(track: LinkedTrack): Boolean {
        val song = PlaylistLink.match(listOf(track), youtube::search) { _, _, _ -> }.first().let { if (it.failed) throw java.net.ConnectException() else it.song } ?: return false
        player.radio(song)
        return true
    }

    /** What is behind a pasted or shared playlist link. */
    suspend fun readLink(text: String): LinkedList = PlaylistLink.read(text) { place ->
        try { youtube.playlist(place.url) } catch (e: java.io.IOException) {
            // A private list of the listener's own opens through their account.
            if (google.session.value == null) throw e
            val songs = google.songs("VL${place.id}")
            LinkedList("YouTube", "YouTube Playlist", songs.map { LinkedTrack(it.title, it.artist, it.durationMs, it) })
        }
    }

    fun importLink(list: LinkedList, name: String, toApp: Boolean, toYouTube: Boolean) = bring(name.ifBlank { list.name }, toApp, toYouTube) { list }

    /** Finds each song on YouTube Music, then saves the playlist here, in the listener's YouTube account, or both. */
    private fun bring(name: String, toApp: Boolean, toYouTube: Boolean, read: suspend () -> LinkedList) {
        if (busyImporting) return
        _importing.value = Importing(name, "Reading the playlist…", 0f)
        importJob = scope.launch {
            try {
                val tracks = read().tracks
                val looked = PlaylistLink.match(tracks, youtube::search) { done, title, slow -> if (coroutineContext.isActive) _importing.value = Importing(name, "$done of ${tracks.size}: $title" + if (slow) "\nYouTube is limiting searches right now, so this is going slowly. You can keep using the app." else "", done * 0.98f / tracks.size) }
                val found = looked.mapNotNull { it.song }.distinctBy { it.id }
                val dropped = looked.count { it.failed }
                val missed = tracks.filterIndexed { i, _ -> looked[i].song == null && !looked[i].failed }.map { if (it.artist.isBlank()) it.title else "${it.title} by ${it.artist}" }
                if (found.isEmpty()) throw java.io.IOException(if (dropped > 0) "The connection dropped. Check the internet and try again." else "None of these songs are on YouTube Music.")
                var made: Long? = null
                val said = ArrayList<String>()
                if (toApp) { store.remember(found); made = store.createPlaylist(name, found.map { it.id }); said += "Saved ${found.size} of ${tracks.size} songs in Appy Music." }
                if (toYouTube) {
                    _importing.value = Importing(name, "Saving to your YouTube account…", 0.99f)
                    said += try { google.createPlaylist(name, found.mapNotNull { it.remoteId }); "Added ${found.size} of ${tracks.size} songs to your YouTube account." }
                    catch (e: Exception) { "Not saved to YouTube. ${PlaylistLink.said(e)}" }
                }
                if (dropped > 0) said += "${if (dropped == 1) "1 song" else "$dropped songs"} could not be looked up because the connection dropped."
                _importing.value = Importing(name, said.joinToString(" "), 1f, made, missed)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _importing.value = null
                throw e
            } catch (e: Exception) {
                _importing.value = Importing(name, PlaylistLink.said(e), 1f)
            }
        }
    }

    private var importJob: kotlinx.coroutines.Job? = null

    /** Gives up the import that is going on. Nothing of it is kept. */
    fun stopImport() { importJob?.cancel() }

    /** Clears the last result, once it has been read. */
    fun importSeen() { if (!busyImporting) _importing.value = null }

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
