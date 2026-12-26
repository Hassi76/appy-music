package com.halo.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.account.Feed
import com.halo.music.account.FeedItem
import com.halo.music.account.Shelf
import com.halo.music.library.Artwork
import com.halo.music.library.Catalog
import com.halo.music.library.Song
import com.halo.music.library.UserData
import com.halo.music.library.rememberCoverColors
import com.kyant.shapes.RoundedRectangle
import kotlin.random.Random

/** One tall card at the top of Home: why it is there, what it is, and what a tap does. */
private class Pick(val title: String, val reason: String, val about: String, val covers: List<Song>, val open: () -> Unit)

private fun mix(title: String, reason: String, songs: List<Song>) =
    Pick(title, reason, songs.map { it.artist }.distinct().take(3).joinToString(", "), songs.distinctBy { it.albumId }.take(4)) { play(songs) }

/** Mixes made from what has been played and kept, from the phone and from YouTube Music alike. */
private fun mixes(catalog: Catalog, user: UserData, online: Boolean): List<Pick> = buildList {
    // Seeded by the day, so a mix holds still until tomorrow.
    val day = System.currentTimeMillis() / 86_400_000
    fun List<Song>.today(salt: Int) = shuffled(Random(day * 31 + salt)).take(50)
    val every = if (online) catalog.songs + catalog.online else catalog.songs
    fun known(id: Long) = catalog.byId[id]?.takeIf { online || it.remoteId == null }
    val favourites = every.filter { it.id in user.favourites }
    if (favourites.size >= 3) add(mix("Favourites Mix", "Made for You", favourites.today(1)))
    val heavy = user.plays.entries.sortedByDescending { it.value }.mapNotNull { known(it.key) }.take(40)
    if (heavy.size >= 4) add(mix("Heavy Rotation", "What you play most", heavy))
    if (online) user.history.mapNotNull(::known).distinctBy { it.artist.substringBefore(',').trim().lowercase() }.take(3).forEach { song ->
        add(Pick("${song.artist.substringBefore(',')} Station", "Because you played ${song.artist.substringBefore(',')}", "Songs like ${song.title}", listOf(song)) { HaloApp.get().player.radio(song) })
    }
    catalog.genres.entries.sortedByDescending { it.value.size }.take(if (online) 1 else 4).forEachIndexed { i, (genre, songs) -> if (songs.size >= 3) add(mix("$genre Mix", "From your library", songs.today(10 + i))) }
    val unheard = catalog.songs.filter { it.id !in user.plays }
    if (unheard.size >= 5) add(mix("Discovery Mix", "Not played yet", unheard.today(2)))
    if (isEmpty() && catalog.songs.isNotEmpty()) add(mix("Everything Mix", "Your whole library", catalog.songs.today(3)))
}

@Composable
fun HomePage(data: PageData) {
    val app = HaloApp.get()
    val catalog = data.catalog
    val online = data.user.settings.online
    val feed by app.homeFeed.state.collectAsState()
    val session by app.google.session.collectAsState()
    LaunchedEffect(online, session) { if (online) app.homeFeed.refresh() }
    val shelves = if (online) feed.shelves else emptyList()
    val cards = shelves.filter { it.items.first().song == null }
    val made = remember(catalog, data.user.favourites, data.user.history.firstOrNull(), online) { mixes(catalog, data.user, online) }
    val picks = remember(made, cards) {
        // Two of the listener's own, then one from YouTube Music, and so on until both run out.
        val theirs = cards.firstOrNull()?.let { shelf -> shelf.items.take(6).map { Pick(it.title, shelf.title, it.subtitle, listOf(it.picture())) { data.nav.open(Route.YouTubeList(it.browseId!!, it.title)) } } }.orEmpty()
        (0 until maxOf((made.size + 1) / 2, theirs.size)).flatMap { i -> made.drop(i * 2).take(2) + theirs.drop(i).take(1) }.take(12)
    }
    val recent = remember(catalog, data.user.history, online) { data.user.history.mapNotNull { catalog.byId[it] }.filter { online || it.remoteId == null }.take(20) }
    val artists = remember(catalog, data.user.plays) { catalog.artists.sortedByDescending { a -> a.songs.sumOf { (data.user.plays[it.id] ?: 0) * 10 } + a.songs.size }.take(10) }

    RootPage("Home", data, Icons.Person) {
        if (online && data.chosen.updateCheck) item("update") { UpdateCard(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
        if (!online && catalog.songs.isEmpty()) { item { EmptyLibrary(catalog.loaded, data) }; return@RootPage }
        if (picks.isEmpty() && online && feed.busy) { item("waiting") { Skeleton() }; return@RootPage }
        if (picks.isNotEmpty()) item("picks") {
            Column {
                SectionTitle("Top Picks for You")
                val row = rememberLazyListState()
                LazyRow(state = row, contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(picks, key = { i, it -> "$i ${it.title}" }) { index, it -> Box(Modifier.appear(index)) { PickCard(it, index, row) } }
                }
            }
        }
        if (recent.isNotEmpty()) item("recent") {
            Column {
                SectionTitle("Recently Played", { data.nav.open(Route.SongsPage(SongKind.RECENT)) })
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(recent, key = { i, it -> "$i ${it.id}" }) { i, song ->
                        CoverCard(song, song.title, song.artist, Modifier.appear(i).width(158.dp), onLong = { data.nav.sheet = Sheet.SongMenu(song) }) { play(recent, i) }
                    }
                }
            }
        }
        if (online) feedShelves(shelves.drop(if (cards.isNotEmpty() && shelves.first() === cards.first()) 1 else 0), feed, data) { app.homeFeed.refresh(now = true) }
        if (artists.isNotEmpty()) item("artists") {
            Column {
                SectionTitle(if (online) "Artists on This Phone" else "Artists You Have", { data.nav.open(Route.Artists) })
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(artists, key = { _, it -> it.name }) { i, artist -> CoverCard(artist.songs.first(), artist.name, "", Modifier.appear(i).width(118.dp), round = true) { data.nav.open(Route.ArtistPage(artist.name)) } }
                }
            }
        }
        artists.filter { it.albums.size > 1 }.take(2).forEach { artist ->
            item("more-${artist.name}") {
                Column {
                    SectionTitle("More from ${artist.name}", { data.nav.open(Route.ArtistPage(artist.name)) })
                    AlbumShelf(artist.albums, data)
                }
            }
        }
    }
}

/** YouTube Music's shelves: songs as pages of four, everything else as covers. */
internal fun LazyListScope.feedShelves(shelves: List<Shelf>, feed: Feed.State, data: PageData, again: () -> Unit) {
    shelves.forEachIndexed { at, shelf ->
        item("feed-$at-${shelf.title}") {
            Column {
                SectionTitle(shelf.title)
                val songs = shelf.items.mapNotNull { it.song }
                if (songs.size >= 4 && songs.size == shelf.items.size) SongPages(songs, data) { HaloApp.get().player.radio(songs[it]) }
                // Every third shelf of covers is a larger one, so the page has a rhythm to it.
                else CoverShelf(shelf.items, data, big = at % 3 == 2)
            }
        }
    }
    if (feed.busy) item("feed-busy") { Skeleton(short = true) }
    feed.trouble?.let { why -> item("feed-trouble") {
        Column(Modifier.fillMaxWidth().padding(36.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
            Label(why, Type.Callout, palette.dim, lines = 3, align = TextAlign.Center)
            Pill("Try Again", null, onClick = again)
        }
    } }
}

@Composable
private fun CoverShelf(items: List<FeedItem>, data: PageData, big: Boolean) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(items) { i, item -> CoverCard(item.picture(), item.title, item.subtitle, Modifier.appear(i).width(if (big) 216.dp else 158.dp)) { openItem(item, data) } }
    }
}

/** Songs four to a page, the next page peeking in. */
@Composable
internal fun SongPages(songs: List<Song>, data: PageData, onPlay: (Int) -> Unit) {
    val pages = songs.chunked(4)
    HorizontalPager(rememberPagerState { pages.size }, contentPadding = PaddingValues(end = 40.dp), verticalAlignment = Alignment.Top) { page ->
        Column {
            pages[page].forEachIndexed { row, song ->
                SongRow(song, { onPlay(page * 4 + row) }, { data.nav.sheet = Sheet.SongMenu(song) }, current = data.now.song?.id == song.id, playing = data.now.playing, line = row < pages[page].lastIndex)
            }
        }
    }
}

@Composable
private fun PickCard(pick: Pick, index: Int, row: LazyListState) {
    val lead = pick.covers.first()
    val colors by rememberCoverColors(lead)
    val calm = LocalCalm.current
    Column(Modifier.width(252.dp)) {
        Label(pick.reason, Type.Callout, palette.dim, Modifier.padding(bottom = 7.dp))
        Column(Modifier.clip(RoundedRectangle(16.dp)).background(colors.base).press { pick.open() }) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clipToBounds()) {
                // The picture lags a little behind its card as the row moves, which gives it depth.
                Box(Modifier.fillMaxSize().graphicsLayer {
                    if (calm) return@graphicsLayer
                    val x = row.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.offset ?: 0
                    scaleX = 1.14f; scaleY = 1.14f
                    translationX = (-x * 0.07f).coerceIn(-size.width * 0.07f, size.width * 0.07f)
                }) {
                    if (pick.covers.size == 4) Column {
                        pick.covers.chunked(2).forEach { pair -> Row(Modifier.weight(1f)) { pair.forEach { Cover(it, Artwork.CARD, Modifier.weight(1f).fillMaxSize(), 0.dp, false) } } }
                    } else Cover(lead, Artwork.CARD, Modifier.fillMaxSize(), 0.dp, false)
                }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to colors.base)))
            }
            Column(Modifier.fillMaxWidth().height(86.dp).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Label(pick.title, Type.Headline, Color.White)
                Label(pick.about, Type.Callout, Color.White.copy(alpha = 0.7f), lines = 2, align = TextAlign.Center)
            }
        }
    }
}

/** The shape of a page before it has arrived, with light passing over it. */
@Composable
internal fun Skeleton(short: Boolean = false) {
    val calm = LocalCalm.current
    val time = if (calm) null else frameSeconds()
    val pane = palette.field
    val glint = palette.text.copy(alpha = 0.07f)
    @Composable fun Block(modifier: Modifier) = Box(modifier.clip(RoundedRectangle(12.dp)).background(pane))
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, top = 26.dp).clipToBounds().drawWithContent {
        drawContent()
        time?.let { val x = (it.value * 0.75f % 1.6f - 0.3f) * size.width; drawRect(Brush.linearGradient(listOf(Color.Transparent, glint, Color.Transparent), Offset(x - 160f, 0f), Offset(x + 160f, 90f))) }
    }, Arrangement.spacedBy(14.dp)) {
        if (!short) {
            Block(Modifier.size(190.dp, 22.dp))
            Row(Modifier.clipToBounds(), Arrangement.spacedBy(12.dp)) { repeat(2) { Block(Modifier.size(252.dp, 338.dp)) } }
            Spacer(Modifier.height(4.dp))
        }
        Block(Modifier.size(150.dp, 22.dp))
        Row(Modifier.clipToBounds(), Arrangement.spacedBy(12.dp)) { repeat(3) { Block(Modifier.size(158.dp)) } }
    }
}
