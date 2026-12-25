package com.halo.music.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.account.FeedItem
import com.halo.music.account.LoginActivity
import com.halo.music.account.Shelf
import com.halo.music.account.SpotifyAccount
import com.halo.music.account.SpotifyList
import com.halo.music.library.Artwork
import com.halo.music.library.Song
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What a page loading from the network is up to. */
private sealed interface Load<out T> {
    data object Busy : Load<Nothing>
    class Failed(val why: String) : Load<Nothing>
    class Done<T>(val value: T) : Load<T>
}

@Composable
private fun <T> load(vararg keys: Any?, block: suspend () -> T): Load<T> {
    var state by remember(*keys) { mutableStateOf<Load<T>>(Load.Busy) }
    LaunchedEffect(*keys) {
        state = try { Load.Done(block()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Load.Failed(e.message ?: "Something went wrong") }
    }
    return state
}

@Composable
private fun Field(value: String, hint: String, onChange: (String) -> Unit) = BasicTextField(
    value, onChange, Modifier.fillMaxWidth().clip(RoundedRectangle(13.dp)).background(palette.text.copy(alpha = 0.08f)).padding(13.dp),
    textStyle = Type.Body.copy(color = palette.text), singleLine = true, cursorBrush = SolidColor(palette.accent),
    decorationBox = { field -> if (value.isEmpty()) Label(hint, Type.Body, palette.dim); field() },
)

@Composable
fun AccountsPage(data: PageData) {
    val app = HaloApp.get()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val google by app.google.session.collectAsState()
    val spotify by app.spotify.session.collectAsState()
    InnerPage("Accounts", data) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Group("YOUTUBE MUSIC") {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                        Label(if (google != null) "Signed in" else "Your home feed, playlists and likes")
                        Label(if (google != null) "Your playlists are in the Library, and your feed is on Home." else "Sign in on Google's own page. The app never sees your password; the session is kept encrypted on this phone.", Type.Caption, palette.dim, lines = 5)
                        Label("This uses YouTube Music unofficially, so Google could sign you out or limit the account. A spare account is safer.", Type.Caption, palette.dim, lines = 4)
                        if (google == null) Pill("Sign In With Google", null, Modifier.fillMaxWidth(), Color.White, palette.accent) { context.startActivity(Intent(context, LoginActivity::class.java)) }
                        else Pill("Sign Out", null, Modifier.fillMaxWidth(), palette.text) { app.google.signOut() }
                    }
                }
                Group("SPOTIFY") {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                        if (spotify != null) {
                            Label("Connected")
                            Label("Bring playlists over: each song is matched on YouTube Music.", Type.Caption, palette.dim, lines = 3)
                            Pill("Import Playlists", null, Modifier.fillMaxWidth(), Color.White, palette.accent) { data.nav.open(Route.SpotifyPage) }
                            Pill("Disconnect", null, Modifier.fillMaxWidth(), palette.text) { app.spotify.signOut() }
                        } else {
                            var id by remember { mutableStateOf("") }
                            Label("Connect with Spotify's official login")
                            Label("1. Open the Spotify developer page and create an app with the Web API.\n2. Add this redirect address:  ${SpotifyAccount.REDIRECT}\n3. Paste the app's Client ID here. Spotify may ask for a Premium account to create one.", Type.Caption, palette.dim, lines = 9)
                            Pill("Open Developer Page", null, Modifier.fillMaxWidth(), palette.text) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developer.spotify.com/dashboard"))) }
                            Field(id, "Client ID") { id = it.trim() }
                            Pill("Connect Spotify", null, Modifier.fillMaxWidth(), Color.White, if (id.length == 32) palette.accent else palette.accent.copy(alpha = 0.4f)) {
                                if (id.length == 32) app.spotify.start(context, id) else Toast.makeText(context, "A Client ID is 32 letters and numbers", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                Group("LAST.FM") {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                        var connected by remember { mutableStateOf(app.lastFm.connected) }
                        var key by remember { mutableStateOf("") }
                        var secret by remember { mutableStateOf("") }
                        var asked by remember { mutableStateOf(false) }
                        fun attempt(work: suspend () -> Unit) { scope.launch { runCatching { work() }.onFailure { Toast.makeText(context, it.message ?: "Last.fm did not answer", Toast.LENGTH_LONG).show() } } }
                        Label(if (connected) "Scrobbling" else "Scrobble to your Last.fm profile")
                        if (connected) Pill("Disconnect", null, Modifier.fillMaxWidth(), palette.text) { app.lastFm.disconnect(); connected = false }
                        else {
                            Label("Make a free API account at last.fm/api, then paste its key and shared secret. You sign in on Last.fm's own page.", Type.Caption, palette.dim, lines = 4)
                            Pill("Open Last.fm API Page", null, Modifier.fillMaxWidth(), palette.text) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.last.fm/api/account/create"))) }
                            Input(key, "API key") { key = it.trim() }
                            Input(secret, "Shared secret", secret = true) { secret = it.trim() }
                            Pill(if (asked) "I Have Allowed It" else "Connect", null, Modifier.fillMaxWidth(), Color.White, palette.accent) {
                                if (asked) attempt { app.lastFm.finish(); connected = true; asked = false }
                                else if (key.length == 32 && secret.length == 32) attempt { val page = app.lastFm.begin(key, secret); asked = true; context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
                                else Toast.makeText(context, "The key and the secret are 32 letters and numbers each", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                Group("LISTENBRAINZ") {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                        var connected by remember { mutableStateOf(app.scrobbler.token != null) }
                        var token by remember { mutableStateOf("") }
                        Label(if (connected) "Scrobbling" else "Keep a listening history online")
                        if (connected) Pill("Stop Scrobbling", null, Modifier.fillMaxWidth(), palette.text) { app.scrobbler.token = null; connected = false }
                        else {
                            Label("Paste your user token from listenbrainz.org/settings. Titles and artists you play are sent there.", Type.Caption, palette.dim, lines = 3)
                            Field(token, "User token") { token = it }
                            Pill("Connect", null, Modifier.fillMaxWidth(), Color.White, palette.accent) {
                                scope.launch {
                                    if (app.scrobbler.check(token)) { app.scrobbler.token = token; connected = true }
                                    else Toast.makeText(context, "ListenBrainz did not accept that token", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A picture from the web in the app's own frame, borrowing a song's place in the artwork cache. */
private fun FeedItem.picture(): Song = song ?: HaloApp.get().youtube.online("pic-${browseId}", title, "", 0, thumb)

/** The listener's own YouTube Music shelves, under the ones made from their files. */
@Composable
fun HomeFeed(data: PageData) {
    val app = HaloApp.get()
    val session by app.google.session.collectAsState()
    if (session == null || !data.user.settings.online) return
    when (val feed = load(session) { app.google.home() }) {
        Load.Busy -> PlayingBars(true, palette.dim, Modifier.padding(24.dp).size(30.dp, 22.dp))
        is Load.Failed -> Label(feed.why, Type.Callout, palette.dim, Modifier.padding(20.dp), 3)
        is Load.Done -> Column { feed.value.forEach { FeedShelf(it, data) } }
    }
}

@Composable
private fun FeedShelf(shelf: Shelf, data: PageData) {
    SectionTitle(shelf.title)
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(shelf.items) { i, item -> CoverCard(item.picture(), item.title, item.subtitle, Modifier.appear(i).width(150.dp)) { open(item, data) } }
    }
}

private fun open(item: FeedItem, data: PageData) {
    if (item.song != null) HaloApp.get().player.radio(item.song) else item.browseId?.let { data.nav.open(Route.YouTubeList(it, item.title)) }
}

@Composable
fun YouTubePlaylistsPage(data: PageData) {
    val lists = load(Unit) { HaloApp.get().google.playlists() }
    InnerPage("YouTube Playlists", data) {
        when (lists) {
            Load.Busy -> item { Waiting() }
            is Load.Failed -> item { Trouble(lists.why) }
            is Load.Done -> itemsIndexed(lists.value) { i, item ->
                Row(Modifier.appear(i).fillMaxWidth().press { open(item, data) }.padding(horizontal = 20.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    Cover(item.picture(), Artwork.THUMB, Modifier.size(68.dp), 10.dp)
                    Column(Modifier.weight(1f)) { Label(item.title); Label(item.subtitle, Type.Callout, palette.dim) }
                    Glyph(Icons.Chevron, 14.dp, palette.dim)
                }
            }
        }
    }
}

@Composable
fun YouTubeListPage(id: String, title: String, data: PageData) {
    val songs = load(id) { HaloApp.get().google.songs(id) }
    InnerPage(title, data) {
        when (songs) {
            Load.Busy -> item { Waiting() }
            is Load.Failed -> item { Trouble(songs.why) }
            is Load.Done -> {
                val list = songs.value
                if (list.isEmpty()) item { Trouble("Nothing playable in here.") } else item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
                        Pill("Play", Icons.Play, Modifier.weight(1f)) { play(list) }
                        Pill("Shuffle", Icons.Shuffle, Modifier.weight(1f)) { play(list, shuffle = true) }
                    }
                }
                itemsIndexed(list) { i, song -> SongRow(song, { play(list, i) }, { data.nav.sheet = Sheet.SongMenu(song) }, current = data.now.song?.id == song.id, playing = data.now.playing) }
            }
        }
    }
}

@Composable
fun SpotifyPage(data: PageData) {
    val app = HaloApp.get()
    val lists = load(Unit) { app.spotify.playlists() }
    val progress by app.importing.collectAsState()
    InnerPage("Spotify", data) {
        progress?.let { p -> item {
            Column(Modifier.padding(20.dp).fillMaxWidth().clip(RoundedRectangle(20.dp)).background(palette.card).padding(16.dp), Arrangement.spacedBy(6.dp)) {
                Label(p.title, Type.Headline)
                Label(p.about, Type.Callout, palette.dim, lines = 2)
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedRectangle(3.dp)).background(palette.line)) { Box(Modifier.fillMaxWidth(p.part).height(5.dp).background(palette.accent)) }
            }
        } }
        when (lists) {
            Load.Busy -> item { Waiting() }
            is Load.Failed -> item { Trouble(lists.why) }
            is Load.Done -> itemsIndexed(lists.value) { i, list: SpotifyList ->
                Row(Modifier.appear(i).fillMaxWidth().padding(horizontal = 20.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    Cover(app.youtube.online("sp-${list.id}", list.name, "", 0, list.image), Artwork.THUMB, Modifier.size(60.dp), 10.dp)
                    Column(Modifier.weight(1f)) { Label(list.name); Label(count(list.count, "song"), Type.Callout, palette.dim) }
                    Pill("Import", null) { app.importSpotify(list) }
                }
            }
        }
    }
}

@Composable
private fun Waiting() = Box(Modifier.fillMaxWidth().padding(60.dp), Alignment.Center) { PlayingBars(true, palette.dim, Modifier.size(34.dp, 26.dp)) }

@Composable
private fun Trouble(text: String) = Label(text, Type.Body, palette.dim, Modifier.fillMaxWidth().padding(40.dp), 5, TextAlign.Center)
