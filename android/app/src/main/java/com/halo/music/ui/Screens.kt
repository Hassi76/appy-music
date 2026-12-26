package com.halo.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row as BaseRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.glass.GlassButton
import com.halo.music.glass.GlassMode
import com.halo.music.glass.LocalGlass
import com.halo.music.glass.recordFor
import com.halo.music.glass.blurEdge
import com.halo.music.library.Album
import com.halo.music.library.Artist
import com.halo.music.library.Artwork
import com.halo.music.library.Catalog
import com.halo.music.library.GlassLook
import com.halo.music.library.Playlist
import com.halo.music.library.Song
import com.halo.music.library.UserData
import com.halo.music.library.rememberCoverColors
import com.halo.music.player.NowPlaying
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/** Room under every page for the mini player and the tab bar. */
val DockSpace = 176.dp

/** [chosen] is what the listener set; [user]'s settings are that, less what Auto Optimise is leaving out. */
class PageData(val catalog: Catalog, val user: UserData, val now: NowPlaying, val nav: Nav, val chosen: com.halo.music.library.Settings)

@Composable
private fun topInset() = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

/** A root page: the big title scrolls with the list, and one glass button floats over it. */
@Composable
internal fun RootPage(title: String, data: PageData, corner: ImageVector = Icons.More, content: LazyListScope.() -> Unit) {
    val backdrop = rememberLayerBackdrop()
    val page = palette.page
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 20 } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().recordFor(backdrop, LocalGlass.current.mode != GlassMode.OFF).background(page), list,
            contentPadding = PaddingValues(top = topInset() + 14.dp, bottom = DockSpace),
        ) {
            item(key = "title") { Label(title, Type.Hero, modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 10.dp, end = 80.dp)) }
            content()
        }
        if (scrolled) TopBlur(backdrop, page, 26.dp)
        RoundGlass(corner, "Settings", backdrop, Modifier.align(Alignment.TopEnd).padding(top = topInset() + 16.dp, end = 20.dp)) {
            data.nav.open(Route.SettingsPage)
        }
    }
}

/** What scrolls under the top of a page goes soft there. */
@Composable
private fun TopBlur(backdrop: Backdrop, page: Color, below: androidx.compose.ui.unit.Dp) {
    if (LocalBlurEdges.current) Box(Modifier.fillMaxWidth().height(topInset() + below).blurEdge(backdrop, page, atTop = true))
    else Box(Modifier.fillMaxWidth().height(topInset() + below).background(Brush.verticalGradient(0f to page, 0.7f to page.copy(alpha = 0.92f), 1f to page.copy(alpha = 0f))))
}

@Composable
fun RoundGlass(icon: ImageVector, label: String, backdrop: Backdrop, modifier: Modifier = Modifier, active: Boolean = false, onClick: () -> Unit) {
    val p = palette
    GlassButton(label, backdrop, onClick, modifier.size(42.dp), tint = if (active) p.text.copy(alpha = 0.86f) else null) {
        SwapGlyph(icon, 20.dp, if (active) p.page else p.text)
    }
}

/** A pushed page: back on the left, whatever it needs on the right. */
@Composable
internal fun InnerPage(
    title: String, data: PageData, background: Color = palette.page,
    actions: @Composable RowScope.(Backdrop) -> Unit = {},
    showTitle: Boolean = true,
    content: LazyListScope.() -> Unit,
) {
    val backdrop = rememberLayerBackdrop()
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    // The keyboard pushes the page up, so the field being typed in is never under it.
    Box(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(
            Modifier.fillMaxSize().recordFor(backdrop, LocalGlass.current.mode != GlassMode.OFF).background(background), list,
            contentPadding = PaddingValues(top = if (showTitle) topInset() + 68.dp else 0.dp, bottom = DockSpace), content = content,
        )
        if (showTitle || scrolled) TopBlur(backdrop, background, 84.dp)
        Row(
            Modifier.fillMaxWidth().padding(top = topInset() + 10.dp, start = 16.dp, end = 16.dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically,
        ) {
            RoundGlass(Icons.Back, "Back", backdrop) { data.nav.back() }
            if (showTitle || scrolled) Label(title, Type.Headline, modifier = Modifier.weight(1f).padding(horizontal = 12.dp), align = TextAlign.Center)
            Row(Modifier.widthIn(min = 42.dp), Arrangement.spacedBy(10.dp, Alignment.End)) { actions(backdrop) }
        }
    }
}

@Composable
private fun Row(
    modifier: Modifier, arrangement: Arrangement.Horizontal = Arrangement.Start,
    alignment: Alignment.Vertical = Alignment.CenterVertically, content: @Composable RowScope.() -> Unit,
) = BaseRow(modifier, arrangement, alignment, content)

private fun LazyListScope.songRows(songs: List<Song>, data: PageData, playlist: Long? = null, numbered: Boolean = false, subtitle: (Song) -> String? = { it.artist }) {
    itemsIndexed(songs, key = { i, s -> "song-$i-${s.id}" }) { index, song ->
        SongRow(
            song,
            onClick = { play(songs, index) },
            onMore = { data.nav.sheet = Sheet.SongMenu(song, playlist = playlist) },
            current = data.now.song?.id == song.id, playing = data.now.playing,
            number = if (numbered) song.track % 1000 else null, subtitle = subtitle(song),
        )
    }
}

@Composable
internal fun AlbumShelf(albums: List<Album>, data: PageData) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(albums, key = { _, it -> it.id }) { index, album ->
            CoverCard(album.songs.first(), album.title, album.artist, Modifier.appear(index).width(158.dp)) { data.nav.open(Route.AlbumPage(album.id)) }
        }
    }
}

// ---- Home ------------------------------------------------------------------

@Composable
internal fun EmptyLibrary(loaded: Boolean, data: PageData) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 44.dp, vertical = 110.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!loaded) { PlayingBars(true, palette.dim, Modifier.size(34.dp, 26.dp)); return }
        Glyph(Icons.Note, 52.dp, palette.dim)
        Spacer(Modifier.height(18.dp))
        Label("No music on this phone yet", Type.Title, align = TextAlign.Center, lines = 2)
        Spacer(Modifier.height(8.dp))
        val home = androidx.compose.ui.platform.LocalContext.current as? com.halo.music.MainActivity
        if (home?.allowed == false) {
            Label("Let Appy Music see your audio files to play them here.", Type.Body, palette.dim, lines = 4, align = TextAlign.Center)
            Spacer(Modifier.height(22.dp))
            Pill("Allow", null) { home.requestAccess() }
        } else {
            Label("Copy songs into the Music or Download folder. They show up here on their own.", Type.Body, palette.dim, lines = 4, align = TextAlign.Center)
            Spacer(Modifier.height(22.dp))
            Pill("Scan Again", null) { HaloApp.get().library.refresh() }
        }
    }
}

@Composable
fun Pill(text: String, icon: ImageVector?, modifier: Modifier = Modifier, color: Color = palette.accent, background: Color = palette.field, onClick: () -> Unit) {
    Row(
        modifier.height(48.dp).press(onClick = onClick).clip(Capsule()).background(background).sheen().padding(horizontal = 24.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Glyph(icon, 18.dp, color)
        Label(text, Type.Headline, color)
    }
}

// ---- New -------------------------------------------------------------------

@Composable
fun NewPage(data: PageData) {
    val albums = remember(data.catalog) { data.catalog.albums.sortedByDescending { it.addedAt } }
    val latest = remember(data.catalog) { data.catalog.songs.sortedByDescending { it.addedAt }.take(24) }
    val online = data.user.settings.online
    val feed by HaloApp.get().newFeed.state.collectAsState()
    val session by HaloApp.get().google.session.collectAsState()
    androidx.compose.runtime.LaunchedEffect(online, session) { if (online) HaloApp.get().newFeed.refresh() }
    RootPage("New", data) {
        if (online) {
            val first = feed.shelves.firstOrNull { it.items.first().song == null }
            if (first == null && feed.busy) { item("waiting") { Skeleton() }; return@RootPage }
            if (first != null) item("released") {
                val fresh = first.items.take(10)
                HorizontalPager(rememberPagerState { fresh.size }, contentPadding = PaddingValues(start = 20.dp, end = 44.dp), pageSpacing = 12.dp) { page ->
                    val it = fresh[page]
                    Column(Modifier.press { openItem(it, data) }) {
                        Label("NEW RELEASE", Type.Overline, palette.dim)
                        Label(it.title, Type.Title)
                        Label(it.subtitle, Type.Title, palette.dim)
                        Spacer(Modifier.height(8.dp))
                        Cover(it.picture(), Artwork.FULL, Modifier.fillMaxWidth().aspectRatio(1.1f), 12.dp)
                    }
                }
            }
            feedShelves(feed.shelves.map { if (it === first) com.halo.music.account.Shelf("More New Music", it.items.drop(10)) else it }.filter { it.items.isNotEmpty() }, feed, data) { HaloApp.get().newFeed.refresh(now = true) }
            if (data.catalog.songs.isEmpty()) return@RootPage
            item("phone") { SectionTitle("New on This Phone", { data.nav.open(Route.SongsPage(SongKind.ADDED)) }) }
        } else if (data.catalog.songs.isEmpty()) { item { EmptyLibrary(data.catalog.loaded, data) }; return@RootPage }
        item("hero") {
            val hero = albums.take(8)
            val pager = rememberPagerState { hero.size }
            HorizontalPager(pager, contentPadding = PaddingValues(start = 20.dp, end = 44.dp), pageSpacing = 12.dp) { page ->
                val album = hero[page]
                Column(Modifier.press { data.nav.open(Route.AlbumPage(album.id)) }) {
                    Label(if (album.songs.size > 3) "ADDED ALBUM" else "ADDED SONG", Type.Overline, palette.dim)
                    Label(album.title, Type.Title)
                    Label(album.artist, Type.Title, palette.dim)
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().aspectRatio(1.32f)) {
                        Cover(album.songs.first(), Artwork.FULL, Modifier.fillMaxSize(), 12.dp)
                        Box(Modifier.fillMaxSize().clip(RoundedRectangle(12.dp)).background(Brush.verticalGradient(0.6f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f))))
                        Label("${count(album.songs.size, "song")}, ${album.songs.sumOf { it.durationMs }.asClock()}", Type.Callout, Color.White, Modifier.align(Alignment.BottomStart).padding(14.dp))
                    }
                }
            }
        }
        item("latest") {
            Column {
                SectionTitle("Latest Songs", { data.nav.open(Route.SongsPage(SongKind.ADDED)) })
                val columns = latest.chunked(4)
                val pager = rememberPagerState { columns.size }
                HorizontalPager(pager, contentPadding = PaddingValues(end = 40.dp), pageSize = PageSize.Fill, verticalAlignment = Alignment.Top) { page ->
                    Column {
                        columns[page].forEachIndexed { row, song ->
                            SongRow(song, { play(latest, page * 4 + row) }, { data.nav.sheet = Sheet.SongMenu(song) },
                                current = data.now.song?.id == song.id, playing = data.now.playing, line = row < columns[page].lastIndex)
                        }
                    }
                }
            }
        }
        item("albums") {
            Column {
                SectionTitle("Newest Albums", { data.nav.open(Route.Albums) })
                AlbumShelf(albums.take(14), data)
            }
        }
    }
}

// ---- Radio -----------------------------------------------------------------

private class Station(val title: String, val about: String, val songs: List<Song>, val start: () -> Unit = { play(songs, shuffle = true) })

/** Endless shuffles built from what is on the phone; Automix runs them together. */
@Composable
fun RadioPage(data: PageData) {
    val analyzer = HaloApp.get().analyzer
    val measured by analyzer.version.collectAsState()
    val catalog = data.catalog
    val online = data.user.settings.online
    val feed by HaloApp.get().homeFeed.state.collectAsState()
    androidx.compose.runtime.LaunchedEffect(online) { if (online) HaloApp.get().homeFeed.refresh() }
    val stations = remember(catalog, measured / 8, online, feed, data.user.history.firstOrNull()) {
        buildList {
            // One tap starts a song, and YouTube Music keeps going with others like it.
            if (online) {
                val played = data.user.history.mapNotNull { catalog.byId[it] }.distinctBy { it.artist }.take(8).map { "Because you played it" to it }
                val fresh = feed.shelves.flatMap { shelf -> shelf.items.mapNotNull { it.song }.map { shelf.title to it } }.distinctBy { it.second.artist }.take(14)
                (played + fresh).distinctBy { it.second.artist.substringBefore(',').trim().lowercase() }.forEach { (why, song) -> add(Station("${song.artist.substringBefore(',')} Station", why, listOf(song)) { HaloApp.get().player.radio(song) }) }
            }
            if (catalog.songs.isNotEmpty()) add(Station("Your Station", "Everything you have, mixed", catalog.songs))
            // Tempo is only known for measured songs, so these grow as Automix works through the library.
            val tempo = catalog.songs.mapNotNull { s -> analyzer.analysisFor(s).takeIf { it.isUsable }?.let { s to it.bpm } }
            listOf(Triple("Slow Burn", "Under 95 BPM", 40.0..95.0), Triple("Steady Groove", "95 to 118 BPM", 95.0..118.0), Triple("Full Speed", "Over 118 BPM", 118.0..220.0))
                .forEach { (title, about, range) ->
                    val songs = tempo.filter { it.second in range }.map { it.first }
                    if (songs.size >= 3) add(Station(title, about, songs))
                }
            catalog.genres.entries.sortedByDescending { it.value.size }.take(6).forEach { (g, s) -> if (s.size >= 3) add(Station("$g Radio", count(s.size, "song"), s)) }
            catalog.songs.filter { it.year > 1900 }.groupBy { it.year / 10 * 10 }.toSortedMap(reverseOrder()).forEach { (d, s) -> if (s.size >= 3) add(Station("${d}s Radio", count(s.size, "song"), s)) }
            catalog.artists.sortedByDescending { it.songs.size }.take(8).forEach { if (it.songs.size >= 3) add(Station("${it.name} Radio", "And more like it", it.songs)) }
        }
    }
    RootPage("Radio", data) {
        if (stations.isEmpty()) { item { if (online && feed.busy) Skeleton(short = true) else EmptyLibrary(catalog.loaded, data) }; return@RootPage }
        stations.firstOrNull()?.let { first ->
            item("yours") {
                val colors by rememberCoverColors(data.now.song ?: first.songs.first())
                Column(
                    Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth().press { first.start() }
                        .clip(RoundedRectangle(18.dp)).background(Brush.linearGradient(listOf(colors.vivid, colors.base))).padding(20.dp),
                ) {
                    Glyph(Icons.Radio, 34.dp, Color.White)
                    Spacer(Modifier.height(54.dp))
                    Label(first.title, Type.Hero, Color.White)
                    Label(first.about, Type.Body, Color.White.copy(alpha = 0.75f))
                }
            }
        }
        item("heading") { SectionTitle("Stations") }
        itemsIndexed(stations.drop(1), key = { i, it -> "$i ${it.title}" }) { _, station ->
            Row(Modifier.fillMaxWidth().press { station.start() }.padding(horizontal = 20.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp)) {
                Cover(station.songs.first(), Artwork.THUMB, Modifier.size(64.dp), 10.dp)
                Column(Modifier.weight(1f)) {
                    Label(station.title, Type.Headline)
                    Label(station.about, Type.Callout, palette.dim)
                }
                Box(Modifier.size(34.dp).clip(Capsule()).background(palette.field), Alignment.Center) { Glyph(Icons.Play, 14.dp, palette.accent) }
            }
        }
    }
}

// ---- Library -----------------------------------------------------------------

@Composable
private fun Category(icon: ImageVector, title: String, onClick: () -> Unit) {
    val line = palette.line
    Row(Modifier.fillMaxWidth().clickable(null, null, onClick = onClick).padding(horizontal = 20.dp), Arrangement.spacedBy(16.dp)) {
        Glyph(icon, 24.dp, palette.accent)
        Column(Modifier.weight(1f)) {
            Row(Modifier.height(52.dp).fillMaxWidth(), Arrangement.SpaceBetween) {
                Label(title, Type.Title.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal))
                Glyph(Icons.Chevron, 14.dp, palette.dim)
            }
            Box(Modifier.fillMaxWidth().height(0.7.dp).background(line))
        }
    }
}

private class PinView(val title: String, val cover: Song?, val round: Boolean, val route: Route)

private fun pinView(pin: String, catalog: Catalog, user: UserData): PinView? {
    val id = pin.substringAfter(':')
    return when (pin.substringBefore(':')) {
        "album" -> catalog.albumById[id.toLong()]?.let { PinView(it.title, it.songs.first(), false, Route.AlbumPage(it.id)) }
        "artist" -> catalog.artistByName[id]?.let { PinView(it.name, it.songs.first(), true, Route.ArtistPage(it.name)) }
        "playlist" -> user.playlists.find { it.id == id.toLong() }?.let { PinView(it.name, it.songs.firstNotNullOfOrNull(catalog.byId::get), false, Route.PlaylistPage(it.id)) }
        else -> null
    }
}

@Composable
fun LibraryPage(data: PageData) {
    val nav = data.nav
    val recent = remember(data.catalog) { data.catalog.albums.sortedByDescending { it.addedAt }.take(40) }
    val pins = remember(data.catalog, data.user) { data.user.pins.mapNotNull { pinView(it, data.catalog, data.user) } }
    RootPage("Library", data) {
        if (pins.isNotEmpty()) item("pins") {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
                pins.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                        row.forEach { pin -> CoverCard(pin.cover, pin.title, "", Modifier.weight(1f), pin.round) { nav.open(pin.route) } }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        item("categories") {
            Column {
                Category(Icons.Playlist, "Playlists") { nav.open(Route.Playlists) }
                Category(Icons.Person, "Artists") { nav.open(Route.Artists) }
                Category(Icons.Album, "Albums") { nav.open(Route.Albums) }
                Category(Icons.Note, "Songs") { nav.open(Route.SongsPage(SongKind.ALL)) }
                if (data.user.settings.online) Category(Icons.Play, "From YT Music") { nav.open(Route.SongsPage(SongKind.ONLINE)) }
                if (data.user.settings.online && HaloApp.get().google.session.collectAsState().value != null) Category(Icons.Playlist, "YT Music Playlists") { nav.open(Route.YouTubePlaylists) }
                Category(Icons.StarFill, "Favourites") { nav.open(Route.SongsPage(SongKind.FAVOURITES)) }
                if (data.catalog.genres.isNotEmpty()) Category(Icons.Genre, "Genres") { nav.open(Route.Genres) }
            }
        }
        if (recent.isEmpty()) item { EmptyLibrary(data.catalog.loaded, data) }
        else {
            item("added") { SectionTitle("Recently Added") }
            albumGrid(recent, data)
        }
    }
}

private fun LazyListScope.albumGrid(albums: List<Album>, data: PageData) {
    val across = data.user.settings.gridColumns
    itemsIndexed(albums.chunked(across), key = { _, row -> "grid-${row.first().id}" }) { index, row ->
        Row(Modifier.appear(index).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(if (across > 2) 12.dp else 16.dp), Alignment.Top) {
            row.forEach { album -> CoverCard(album.songs.first(), album.title, album.artist, Modifier.weight(1f)) { data.nav.open(Route.AlbumPage(album.id)) } }
            repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
fun AlbumsPage(data: PageData) = InnerPage("Albums", data) { albumGrid(data.catalog.albums, data) }

@Composable
fun ArtistsPage(data: PageData) = InnerPage("Artists", data) {
    items(data.catalog.artists, key = { it.name }) { artist ->
        Row(Modifier.fillMaxWidth().clickable(null, null) { data.nav.open(Route.ArtistPage(artist.name)) }.padding(horizontal = 20.dp, vertical = 6.dp), Arrangement.spacedBy(14.dp)) {
            Cover(artist.songs.first(), Artwork.THUMB, Modifier.size(52.dp).clip(Capsule()), 0.dp, false)
            Column(Modifier.weight(1f)) {
                Label(artist.name)
                Label(count(artist.songs.size, "song"), Type.Callout, palette.dim)
            }
            Glyph(Icons.Chevron, 14.dp, palette.dim)
        }
    }
}

@Composable
fun GenresPage(data: PageData) = InnerPage("Genres", data) {
    item { Column { data.catalog.genres.forEach { (name, _) -> Category(Icons.Genre, name) { data.nav.open(Route.GenrePage(name)) } } } }
}

@Composable
fun PlaylistsPage(data: PageData) = InnerPage("Playlists", data, actions = { RoundGlass(Icons.Plus, "New playlist", it) { data.nav.sheet = Sheet.NamePlaylist(emptyList()) } }) {
    item("new") {
        Row(Modifier.fillMaxWidth().press { data.nav.sheet = Sheet.NamePlaylist(emptyList()) }.padding(horizontal = 20.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(72.dp).clip(RoundedRectangle(10.dp)).background(palette.field), Alignment.Center) { Glyph(Icons.Plus, 26.dp, palette.accent) }
            Label("New Playlist", Type.Body, palette.accent)
        }
    }
    item("link") {
        Row(Modifier.fillMaxWidth().press { data.nav.open(Route.LinkPage()) }.padding(horizontal = 20.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(72.dp).clip(RoundedRectangle(10.dp)).background(palette.field), Alignment.Center) { Glyph(Icons.Playlist, 26.dp, palette.accent) }
            Column(Modifier.weight(1f)) {
                Label("Import From a Link", Type.Body, palette.accent)
                Label("Spotify, Apple, Amazon, YouTube and more", Type.Callout, palette.dim)
            }
        }
    }
    items(data.user.playlists, key = { it.id }) { list ->
        PlaylistRow(list, data.catalog) { data.nav.open(Route.PlaylistPage(list.id)) }
    }
}

@Composable
fun PlaylistRow(list: Playlist, catalog: Catalog, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().press(onClick = onClick).padding(horizontal = 20.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp)) {
        Cover(list.songs.firstNotNullOfOrNull(catalog.byId::get), Artwork.THUMB, Modifier.size(72.dp), 10.dp)
        Column(Modifier.weight(1f)) {
            Label(list.name)
            Label(count(list.songs.size, "song"), Type.Callout, palette.dim)
        }
        Glyph(Icons.Chevron, 14.dp, palette.dim)
    }
}

@Composable
private fun PlayShuffle(songs: List<Song>, color: Color = palette.accent, background: Color = palette.field) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
        Pill("Play", Icons.Play, Modifier.weight(1f), color, background) { play(songs) }
        Pill("Shuffle", Icons.Shuffle, Modifier.weight(1f), color, background) { play(songs, shuffle = true) }
    }
}

@Composable
fun SongsPage(kind: SongKind, data: PageData) {
    val catalog = data.catalog
    val user = data.user
    val songs = remember(kind, catalog, user.favourites, user.history) {
        when (kind) {
            SongKind.ALL -> catalog.songs
            SongKind.ONLINE -> catalog.online
            SongKind.FAVOURITES -> (catalog.songs + catalog.online).filter { it.id in user.favourites }
            SongKind.RECENT -> user.history.mapNotNull(catalog.byId::get)
            SongKind.ADDED -> catalog.songs.sortedByDescending { it.addedAt }
            SongKind.HEAVY -> user.plays.entries.sortedByDescending { it.value }.mapNotNull { catalog.byId[it.key] }
        }
    }
    InnerPage(kind.title, data) {
        if (songs.isEmpty()) item {
            Label(if (kind == SongKind.FAVOURITES) "Tap the star on a song to keep it here." else "Nothing here yet.", Type.Body, palette.dim,
                Modifier.fillMaxWidth().padding(40.dp), 3, TextAlign.Center)
        } else {
            item("play") { PlayShuffle(songs) }
            songRows(songs, data)
        }
    }
}

@Composable
fun GenrePage(name: String, data: PageData) {
    val songs = data.catalog.genres[name].orEmpty()
    InnerPage(name, data) {
        item("play") { PlayShuffle(songs) }
        songRows(songs, data)
    }
}

// ---- Album, playlist and artist ------------------------------------------------

/** Album and playlist share a page: cover, names, two buttons, songs, on the cover's own colour. */
@Composable
private fun RecordPage(
    title: String, subtitle: String, detail: String, songs: List<Song>, data: PageData, pin: String,
    numbered: Boolean, playlist: Long? = null, onSubtitle: (() -> Unit)? = null, footer: LazyListScope.() -> Unit = {},
) = OnArtwork {
    val lead = songs.firstOrNull()
    val color = rememberPageColor(lead)
    val store = HaloApp.get().store
    InnerPage(title, data, color, showTitle = false, actions = {
        RoundGlass(Icons.Pin, if (pin in data.user.pins) "Unpin" else "Pin", it, active = pin in data.user.pins) { store.togglePin(pin) }
        if (playlist != null) RoundGlass(Icons.Trash, "Delete playlist", it) { data.nav.back(); store.deletePlaylist(playlist) }
    }) {
        item("header") {
            Column(Modifier.fillMaxWidth().padding(top = topInset() + 66.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(lead, Artwork.FULL, Modifier.fillMaxWidth(0.66f).aspectRatio(1f), 12.dp)
                Spacer(Modifier.height(18.dp))
                Label(title, Type.Title, modifier = Modifier.padding(horizontal = 28.dp), lines = 2, align = TextAlign.Center)
                Label(subtitle, Type.Title.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), palette.text.copy(alpha = 0.85f),
                    Modifier.padding(horizontal = 28.dp).then(if (onSubtitle != null) Modifier.clickable(null, null, onClick = onSubtitle) else Modifier), align = TextAlign.Center)
                Label(detail, Type.Caption, palette.dim, Modifier.padding(top = 4.dp, bottom = 8.dp))
                if (songs.isNotEmpty()) PlayShuffle(songs, Color.White, Color.White.copy(alpha = 0.14f))
            }
        }
        songRows(songs, data, playlist, numbered) { if (numbered && it.artist == subtitle) null else it.artist }
        item("total") {
            Label("${count(songs.size, "song")}, ${count((songs.sumOf { it.durationMs } / 60_000).toInt(), "minute")}", Type.Callout, palette.dim, Modifier.padding(20.dp))
        }
        footer()
    }
}

@Composable
fun AlbumPage(id: Long, data: PageData) {
    val album = data.catalog.albumById[id] ?: return Gone(data)
    val artist = data.catalog.artistByName[album.songs.first().artist]
    val others = artist?.albums.orEmpty().filter { it.id != id }
    RecordPage(
        album.title, album.artist,
        listOf(album.songs.first().genre, album.year.takeIf { it > 0 }?.toString().orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "),
        album.songs, data, "album:$id", numbered = album.songs.all { it.track > 0 },
        onSubtitle = artist?.let { { data.nav.open(Route.ArtistPage(it.name)) } },
    ) {
        if (others.isNotEmpty()) item("others") {
            Column {
                SectionTitle("More by ${artist!!.name}")
                AlbumShelf(others, data)
            }
        }
    }
}

@Composable
fun PlaylistPage(id: Long, data: PageData) {
    val list = data.user.playlists.find { it.id == id } ?: return Gone(data)
    val songs = remember(list, data.catalog) { list.songs.mapNotNull(data.catalog.byId::get) }
    RecordPage(list.name, "Your playlist", if (songs.isEmpty()) "Add songs from any song's menu" else "", songs, data, "playlist:$id", false, playlist = id)
}

/** The file behind an open page can be deleted while it is open. */
@Composable
private fun Gone(data: PageData) = InnerPage("", data) {
    item { Label("This is no longer on your phone.", Type.Body, palette.dim, Modifier.fillMaxWidth().padding(60.dp), 2, TextAlign.Center) }
}

@Composable
fun ArtistPage(name: String, data: PageData) {
    val artist: Artist = data.catalog.artistByName[name] ?: return Gone(data)
    val store = HaloApp.get().store
    val pin = "artist:$name"
    val top = remember(artist, data.user.plays) { artist.songs.sortedByDescending { data.user.plays[it.id] ?: 0 } }
    OnArtwork {
        val color = rememberPageColor(artist.songs.first())
        InnerPage(name, data, color, showTitle = false, actions = {
            RoundGlass(Icons.Pin, if (pin in data.user.pins) "Unpin" else "Pin", it, active = pin in data.user.pins) { store.togglePin(pin) }
        }) {
            item("hero") {
                Box(Modifier.fillMaxWidth()) {
                    Cover(artist.songs.first(), Artwork.FULL, Modifier.fillMaxWidth().aspectRatio(0.96f), 0.dp, false)
                    Box(Modifier.fillMaxWidth().aspectRatio(0.96f).background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to color)))
                    Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Label(name, Type.Hero.copy(fontSize = androidx.compose.ui.unit.TextUnit(42f, androidx.compose.ui.unit.TextUnitType.Sp), lineHeight = androidx.compose.ui.unit.TextUnit(46f, androidx.compose.ui.unit.TextUnitType.Sp)),
                            modifier = Modifier.padding(horizontal = 24.dp), lines = 2, align = TextAlign.Center)
                        Spacer(Modifier.height(14.dp))
                        Row(Modifier, Arrangement.spacedBy(22.dp)) {
                            SideButton(Icons.Shuffle) { play(artist.songs, shuffle = true) }
                            Box(Modifier.size(66.dp).press { play(top) }.clip(Capsule()).background(Color.White), Alignment.Center) { Glyph(Icons.Play, 28.dp, color) }
                            SideButton(Icons.Radio) { play((artist.songs + data.catalog.genres[artist.songs.first().genre].orEmpty()).distinct(), shuffle = true) }
                        }
                    }
                }
            }
            item("top") { SectionTitle("Top Songs") }
            songRows(top.take(if (artist.albums.size > 1) 5 else top.size), data) { it.album }
            if (artist.albums.isNotEmpty()) {
                item("albumsTitle") { SectionTitle("Albums") }
                albumGrid(artist.albums, data)
            }
        }
    }
}

@Composable
private fun SideButton(icon: ImageVector, onClick: () -> Unit) =
    Box(Modifier.size(44.dp).press(onClick = onClick).clip(Capsule()).background(Color.White.copy(alpha = 0.16f)).sheen(), Alignment.Center) { Glyph(icon, 19.dp, Color.White) }

// ---- Search ------------------------------------------------------------------

private val Tiles = listOf(0xFFE3B505, 0xFFF2558C, 0xFF5E8BFF, 0xFFE0861A, 0xFF0DBB78, 0xFFF4602F, 0xFFE6317E, 0xFF9067E0, 0xFF18A5B8, 0xFFBEBB1F).map { Color(it) }

@Composable
fun SearchPage(data: PageData) {
    var query by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val catalog = data.catalog
    val q = query.trim().lowercase()
    val songs = remember(q, catalog) { if (q.isEmpty()) emptyList() else catalog.songs.filter { q in it.title.lowercase() || q in it.artist.lowercase() || q in it.album.lowercase() }.sortedBy { !it.title.lowercase().startsWith(q) }.take(80) }
    val artists = remember(q, catalog) { if (q.isEmpty()) emptyList() else catalog.artists.filter { q in it.name.lowercase() }.take(8) }
    val albums = remember(q, catalog) { if (q.isEmpty()) emptyList() else catalog.albums.filter { q in it.title.lowercase() }.take(12) }
    val groups = remember(catalog) {
        catalog.genres.entries.sortedByDescending { it.value.size }.map { (name, list) -> Triple(name, list, Route.GenrePage(name) as Route) }
            .ifEmpty { catalog.artists.sortedByDescending { it.songs.size }.take(20).map { Triple(it.name, it.songs, Route.ArtistPage(it.name)) } }
    }
    // 0 the phone's own songs, 1 YouTube Music, 2 the listener's sources, 3 JioSaavn's catalogue.
    val any = data.user.settings.online
    var where by rememberSaveable { mutableStateOf(if (any) 1 else 0) }
    val own = any && data.user.settings.everySource.any { it.on }
    val jio = any && data.user.settings.jioSaavn
    val online = where == 1 && any || where == 2 && own || where == 3 && jio
    var named by remember { mutableStateOf(emptyList<com.halo.music.online.LinkedTrack>()) }
    var charts by remember { mutableStateOf(emptyList<com.halo.music.online.JioSaavn.Chart>()) }
    var starting by remember { mutableStateOf<com.halo.music.online.LinkedTrack?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(where, jio) { if (where == 3 && jio && charts.isEmpty()) runCatching { com.halo.music.online.JioSaavn.charts() }.onSuccess { charts = it } }
    var found by remember { mutableStateOf(emptyList<Song>()) }
    var status by remember { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(q, where, online) {
        found = emptyList()
        named = emptyList()
        status = if (where == 3) "Search JioSaavn's catalogue. Songs play from YouTube Music, or in lossless when one of your sources has them." else if (where == 2) "Free FLAC recordings from the Internet Archive, and anything in your Music Sources." else "Search millions of songs. They are saved on your phone as they play, so Automix works on them too."
        if (!online || q.length < 2) return@LaunchedEffect
        kotlinx.coroutines.delay(450)
        status = "Searching…"
        try {
            if (where == 3) named = com.halo.music.online.JioSaavn.search(q) else found = if (where == 2) HaloApp.get().sources.search(q) else HaloApp.get().youtube.search(q)
            if (found.isEmpty() && named.isEmpty()) status = "Nothing found."
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("Search", "YouTube Music search failed", e)
            status = if (where == 3) "JioSaavn did not answer. Check your connection." else if (where == 2) "Lossless did not answer: ${e.message}" else "Couldn't reach YouTube Music. Check your connection."
        }
    }
    RootPage("Search", data) {
        item("field") {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth().height(46.dp).clip(RoundedRectangle(13.dp)).background(palette.field).padding(horizontal = 12.dp), Arrangement.spacedBy(9.dp)) {
                Glyph(Icons.Search, 19.dp, palette.dim)
                BasicTextField(
                    query, { query = it }, Modifier.weight(1f), textStyle = Type.Body.copy(color = palette.text), singleLine = true,
                    cursorBrush = SolidColor(palette.accent), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    decorationBox = { field -> if (query.isEmpty()) Label("Artists, Songs, Albums", Type.Body, palette.dim); field() },
                )
                if (query.isNotEmpty()) Box(Modifier.size(28.dp).clickable(null, null) { query = "" }, Alignment.Center) { Glyph(Icons.Close, 14.dp, palette.dim) }
            }
        }
        if (any) item("where") {
            GlassChoice(listOfNotNull(1 to "YT Music", 0 to "My Music", (2 to "Lossless").takeIf { own }, (3 to "JioSaavn").takeIf { jio }), if (online) where else 0, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), 40.dp) { where = it }
        }
        if (online) {
            when {
                where == 3 && named.isNotEmpty() -> itemsIndexed(named, key = { i, _ -> "js-$i" }) { _, track ->
                    val song = remember(track) { HaloApp.get().youtube.online("js-${track.title}-${track.artist}", track.title, track.artist, track.durationMs, track.thumb) }
                    Row(Modifier.fillMaxWidth().press {
                        if (starting == null) scope.launch {
                            focus.clearFocus()
                            starting = track
                            val said = try { if (HaloApp.get().playNamed(track)) null else "YouTube Music does not have this song" } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { com.halo.music.online.PlaylistLink.said(e) }
                            starting = null
                            if (said != null) android.widget.Toast.makeText(context, said, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }.padding(horizontal = 20.dp, vertical = 6.dp), Arrangement.spacedBy(12.dp)) {
                        Cover(song, Artwork.THUMB, Modifier.size(48.dp), 7.dp)
                        Column(Modifier.weight(1f)) { Label(track.title); Label(track.artist, Type.Callout, palette.dim) }
                        if (starting === track) PlayingBars(true, palette.accent, Modifier.size(20.dp, 16.dp))
                    }
                }
                where == 3 && q.isEmpty() && charts.isNotEmpty() -> itemsIndexed(charts, key = { i, c -> "$i ${c.link}" }) { i, chart ->
                    Row(Modifier.appear(i).fillMaxWidth().press { data.nav.open(Route.LinkPage(chart.link)) }.padding(horizontal = 20.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp)) {
                        Cover(remember(chart) { HaloApp.get().youtube.online("jc-${chart.link}", chart.title, "", 0, chart.thumb) }, Artwork.THUMB, Modifier.size(64.dp), 10.dp)
                        Column(Modifier.weight(1f)) { Label(chart.title); Label(chart.about, Type.Callout, palette.dim) }
                        Glyph(Icons.Chevron, 14.dp, palette.dim)
                    }
                }
                found.isNotEmpty() -> itemsIndexed(found, key = { i, s -> "yt-$i-${s.id}" }) { _, song ->
                    // One tap starts the song and a station of songs like it.
                    SongRow(song, { HaloApp.get().player.radio(song) }, { data.nav.sheet = Sheet.SongMenu(song) }, current = data.now.song?.id == song.id, playing = data.now.playing)
                }
                else -> item("status") { Label(status, Type.Body, palette.dim, Modifier.fillMaxWidth().padding(50.dp), 3, TextAlign.Center) }
            }
        } else if (q.isEmpty()) {
            itemsIndexed(groups.chunked(2)) { row, pair ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp), Arrangement.spacedBy(10.dp)) {
                    pair.forEachIndexed { i, (name, list, route) -> SearchTile(name, list.first(), Tiles[(row * 2 + i) % Tiles.size], Modifier.weight(1f)) { data.nav.open(route) } }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        } else {
            if (songs.isEmpty() && artists.isEmpty() && albums.isEmpty()) item("none") {
                Column(Modifier.fillMaxWidth().padding(top = 90.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Label("No Results", Type.Title)
                    Label("Nothing on this phone matches “${query.trim()}”.", Type.Body, palette.dim, Modifier.padding(horizontal = 40.dp, vertical = 6.dp), 2, TextAlign.Center)
                }
            }
            if (artists.isNotEmpty()) item("artists") {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(14.dp)) {
                    artists.forEach { a -> CoverCard(a.songs.first(), a.name, "", Modifier.width(88.dp), round = true) { focus.clearFocus(); data.nav.open(Route.ArtistPage(a.name)) } }
                }
            }
            if (albums.isNotEmpty()) item("albums") { AlbumShelf(albums, data) }
            if (songs.isNotEmpty()) item("gap") { Spacer(Modifier.height(10.dp)) }
            songRows(songs, data)
        }
    }
}

@Composable
private fun SearchTile(name: String, song: Song, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.aspectRatio(1.72f).press(onClick = onClick).clip(RoundedRectangle(10.dp)).background(color)) {
        // The cover leans out of the corner, washed in the tile's colour.
        Box(Modifier.align(Alignment.CenterEnd).padding(start = 40.dp).aspectRatio(1f).graphicsLayer { translationX = size.width * 0.16f; rotationZ = 14f }) {
            Cover(song, Artwork.CARD, Modifier.fillMaxSize(), 8.dp, false)
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0.1f to color, 0.75f to color.copy(alpha = 0.3f))))
        Label(name, Type.Headline, Color.White, Modifier.align(Alignment.BottomStart).padding(11.dp), 2)
    }
}

// ---- Settings ------------------------------------------------------------------

@Composable
fun SettingsPage(data: PageData) {
    val store = HaloApp.get().store
    val analyzer = HaloApp.get().analyzer
    val s = data.chosen
    val version by analyzer.version.collectAsState()
    val busy by analyzer.busyWith.collectAsState()
    val measured = remember(version, data.catalog) { data.catalog.songs.count(analyzer::isMeasured) }
    InnerPage("Settings", data) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Group("YOUR APP") {
                    Entry("Accounts", "YouTube Music, Spotify, Last.fm and ListenBrainz") { data.nav.open(Route.AccountsPage) }
                    Entry("Music Sources", "Lossless from addons, Navidrome and WebDAV") { data.nav.open(Route.SourcesPage) }
                    Entry("Backup and Proxy", "Save your library, or route the app") { data.nav.open(Route.ConnectionPage) }
                    Entry("Customise", "App icon, colours, player and layout") { data.nav.open(Route.LooksPage) }
                    Entry("Sound", "Quality, equaliser, speed and skip silence") { data.nav.open(Route.SoundPage) }
                    Entry("Sleep Timer", "Fade out after a while") { data.nav.sheet = Sheet.SleepTimer }
                    Entry("Replay", "What you have played most") { data.nav.open(Route.ReplayPage) }
                }
                Group("AUTOMIX") {
                    Toggle("Automix", "Reads tempo, key and vocals on the phone, then mixes one song into the next like a DJ.", s.automix) { v -> store.settings { it.copy(automix = v) } }
                    Choice("Mix Length", listOf(0 to "Auto", 8 to "8 bars", 16 to "16 bars"), s.phraseBars) { v -> store.settings { it.copy(phraseBars = v) } }
                    Choice(if (s.automix) "Fallback Crossfade" else "Crossfade", listOf(0 to "Off", 3 to "3 s", 6 to "6 s", 9 to "9 s", 12 to "12 s"), s.crossfadeSeconds) { v -> store.settings { it.copy(crossfadeSeconds = v) } }
                    Toggle("Autoplay", "Keep going with similar songs when the queue ends.", s.autoplay) { v -> store.settings { it.copy(autoplay = v) } }
                }
                Group("ANALYSIS") {
                    Line("$measured of ${count(data.catalog.songs.size, "song")} measured", if (busy != null) "Listening to ${data.catalog.byId[busy?.toLongOrNull()]?.title ?: "a song"}…" else "Songs are measured as they come up in the queue. Measuring them all takes a while, so leave the phone charging.")
                    if (measured < data.catalog.songs.size) Action("Measure Everything Now") { analyzer.measureAll(data.catalog.songs) }
                    if (busy != null) Action("Stop Measuring") { analyzer.stopMeasuringAll() }
                }
                Group("APPEARANCE") {
                    Toggle("Use Liquid Glass", "Off, every bar, button and menu is solid, which is easier on slower phones.", s.glassMode != 2) { on ->
                        store.settings { it.withGlass(on) }
                    }
                    if (s.glassMode != 2) {
                        Toggle("Smooth Glass", "The same liquid glass, moving to a quicker version only when a phone cannot keep up. Off, it is always the original, whatever it costs.", !s.keepGlass) { on -> store.settings { it.copy(keepGlass = !on, glassMode = if (on) it.glassMode else 0) } }
                        if (s.dock == 0 || s.dock == 4) Toggle("Glass on Tap and Slide", "The tab bar's bubble turns into a lens when you tap a tab or slide along the bar.", s.tabLens) { on -> store.settings { it.copy(tabLens = on) } }
                    }
                    Toggle("Auto Optimise", "Lightens other effects by itself while frames are being dropped, so scrolling stays smooth. The glass stays.", s.autoOptimise) { on -> store.settings { it.copy(autoOptimise = on) } }
                    Row(Modifier.fillMaxWidth().clickable(null, null) { data.nav.open(Route.GlassPage) }.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                            Label("Glass Look")
                            Label("Eight looks, and a slider for everything in them.", Type.Caption, palette.dim)
                        }
                        Label(GlassLook.PRESETS.firstOrNull { it.second == s.glass }?.first ?: "Custom", Type.Callout, palette.dim)
                        Glyph(Icons.Chevron, 14.dp, palette.dim)
                    }
                }
                Group("MUSIC") {
                    Toggle("Local Music Only", "Plays just the songs on this phone, and the app contacts nothing. Off, YouTube Music fills Home, New, Radio and Search, and lyrics sources are sent the title, artist and length.", s.localOnly) { v -> store.settings { it.copy(online = !v) } }
                    Toggle("Automatic Canvas", "Looping videos from a community list, for the songs it covers.", s.onlineCanvas) { v -> store.settings { it.copy(onlineCanvas = v) } }
                }
                Group("DATA AND STORAGE") {
                    Toggle("Download on Wi-Fi Only", "Saves mobile data. Playing a song still uses whichever connection you have.", s.downloadOnWifiOnly) { v -> store.settings { it.copy(downloadOnWifiOnly = v) } }
                    Toggle("Canvas on Mobile Data", "Looping videos use far more data than the song does.", s.canvasOnMobile) { v -> store.settings { it.copy(canvasOnMobile = v) } }
                    Choice("Keep Streamed Songs Up To", listOf(200 to "200 MB", 500 to "500 MB", 800 to "800 MB", 2000 to "2 GB"), s.cacheMb) { v -> store.settings { it.copy(cacheMb = v) } }
                    var kept by remember { mutableStateOf("") }
                    androidx.compose.runtime.LaunchedEffect(Unit) { kept = "${withContext(kotlinx.coroutines.Dispatchers.IO) { HaloApp.get().youtube.cachedBytes() } shr 20} MB" }
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    Row(Modifier.fillMaxWidth().clickable(null, null) {
                        scope.launch {
                            val app = HaloApp.get()
                            val queue = app.player.now.value.queue.map { it.song }
                            withContext(kotlinx.coroutines.Dispatchers.IO) { app.youtube.clearCache(queue); app.artwork.clear() }
                            kept = "Cleared"
                        }
                    }.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(14.dp)) {
                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                            Label("Clear Streamed Songs and Covers")
                            Label("Your downloads and the queue stay.", Type.Caption, palette.dim)
                        }
                        Label(kept, Type.Callout, palette.dim)
                    }
                }
                Group("UPDATES") {
                    val updates = HaloApp.get().updates
                    val update by updates.state.collectAsState()
                    Toggle("Tell Me About Updates", "Asks Appy Music's page on GitHub twice a day at most whether there is a newer version. Not while Local Music Only is on.", s.updateCheck) { v -> store.settings { it.copy(updateCheck = v) } }
                    Action(when (update) { com.halo.music.online.Updates.State.Looking -> "Looking…"; com.halo.music.online.Updates.State.Latest -> "You Have the Newest Version"; else -> "Check for Updates Now" }) { updates.check() }
                }
                UpdateCard(Modifier.padding(top = 12.dp), asked = true)
                Group("ABOUT") {
                    Line("Appy Music ${com.halo.music.BuildConfig.VERSION_NAME}", "Your files, playlists and history stay on this phone. YouTube Music access is unofficial and may stop working when YouTube changes something.")
                }
            }
        }
    }
}

@Composable
private fun Entry(title: String, about: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(null, null, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) { Label(title); Label(about, Type.Caption, palette.dim) }
        Glyph(Icons.Chevron, 14.dp, palette.dim)
    }
}

@Composable
internal fun Group(title: String, content: @Composable () -> Unit) {
    Label(title, Type.Overline, palette.dim, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedRectangle(20.dp)).background(palette.card).padding(vertical = 5.dp)) { content() }
}

@Composable
private fun Line(title: String, about: String) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(3.dp)) {
    Label(title)
    Label(about, Type.Caption, palette.dim, lines = 14)
}

@Composable
private fun Action(title: String, onClick: () -> Unit) =
    Label(title, Type.Body, palette.accent, Modifier.fillMaxWidth().clickable(null, null, onClick = onClick).padding(horizontal = 16.dp, vertical = 13.dp))

@Composable
internal fun Toggle(title: String, about: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(null, null, role = androidx.compose.ui.semantics.Role.Switch) { onChange(!on) }.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            Label(title)
            Label(about, Type.Caption, palette.dim, lines = 4)
        }
        GlassSwitch(on, onChange)
    }
}

@Composable
internal fun Choice(title: String, options: List<Pair<Int, String>>, value: Int, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(9.dp)) {
        Label(title)
        GlassChoice(options, value, onChange = onChange)
    }
}
