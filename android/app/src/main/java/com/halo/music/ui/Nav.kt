package com.halo.music.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.halo.music.HaloApp
import com.halo.music.library.Song

enum class Tab { HOME, NEW, RADIO, LIBRARY, SEARCH }

sealed interface Route {
    data class Root(val tab: Tab) : Route
    data class AlbumPage(val id: Long) : Route
    data class ArtistPage(val name: String) : Route
    data class PlaylistPage(val id: Long) : Route
    data class GenrePage(val name: String) : Route
    /** A list of songs worked out from [kind], so it stays live while it is open. */
    data class SongsPage(val kind: SongKind) : Route
    data object Albums : Route
    data object Artists : Route
    data object Playlists : Route
    data object Genres : Route
    data object SettingsPage : Route
    data object GlassPage : Route
    data object LooksPage : Route
    data object AccountsPage : Route
    data object SpotifyPage : Route
    /** Imports the playlist behind a link; [shared] is what another app sent. */
    data class LinkPage(val shared: String = "") : Route
    data object YouTubePlaylists : Route
    data class YouTubeList(val id: String, val title: String) : Route
    data object SoundPage : Route
    data object SourcesPage : Route
    data object ConnectionPage : Route
    data object ReplayPage : Route
}

enum class SongKind(val title: String) { ALL("Songs"), ONLINE("YouTube Music"), FAVOURITES("Favourites"), RECENT("Recently Played"), ADDED("Latest Songs"), HEAVY("Heavy Rotation") }

/** What is asked of the listener over everything else. */
sealed interface Sheet {
    data class SongMenu(val song: Song, val queueUid: Long? = null, val playlist: Long? = null, val player: Boolean = false) : Sheet
    data object SleepTimer : Sheet
    data class PickPlaylist(val songs: List<Long>) : Sheet
    data class NamePlaylist(val songs: List<Long>) : Sheet
}

/** One back stack per tab, as the tab bar promises. */
class Nav(startTab: Int = 0) {
    var tab by mutableStateOf(Tab.entries.getOrElse(startTab) { Tab.HOME })
        private set
    private val stacks = mutableStateMapOf<Tab, List<Route>>()
    var playerOpen by mutableStateOf(false)
    var sheet by mutableStateOf<Sheet?>(null)
    /** Whether the last move went deeper, for the direction of the slide. */
    var forward = true
        private set

    val stack: List<Route> get() = stacks[tab] ?: listOf(Route.Root(tab))
    val route: Route get() = stack.last()

    fun open(route: Route) {
        playerOpen = false
        sheet = null
        if (route == this.route) return
        forward = true
        folded = false
        stacks[tab] = stack + route
    }

    fun back(): Boolean {
        if (stack.size < 2) return false
        forward = false
        folded = false
        stacks[tab] = stack.dropLast(1)
        return true
    }

    /** The bar has folded down to one button beside the song, as a page is read. */
    var folded by mutableStateOf(false)

    fun select(next: Tab) { tab = next; folded = false }
    fun toRoot() { folded = false; forward = false; stacks[tab] = listOf(Route.Root(tab)) }
}

fun play(songs: List<Song>, start: Int = 0, shuffle: Boolean = false) = HaloApp.get().player.play(songs, start, shuffle)
