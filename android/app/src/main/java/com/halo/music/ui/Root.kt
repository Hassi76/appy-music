package com.halo.music.ui

import com.halo.music.glass.GlassButton
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.glass.LiquidBottomTab
import com.halo.music.glass.LiquidBottomTabs
import com.halo.music.glass.LocalGlass
import com.halo.music.glass.GlassMode
import com.halo.music.glass.blurEdge
import com.halo.music.glass.glass
import com.halo.music.glass.recordFor
import com.halo.music.library.Artwork
import com.halo.music.library.Song
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.launch

@Composable
fun Root(nav: Nav, user: com.halo.music.library.UserData, chosen: com.halo.music.library.Settings, onPlayerShown: (Boolean) -> Unit) {
    val app = HaloApp.get()
    val catalog by app.library.catalog.collectAsState()
    val now by app.player.now.collectAsState()
    val data = PageData(catalog, user, now, nav, chosen)
    val scope = rememberCoroutineScope()

    BackHandler(nav.playerOpen || nav.sheet != null || nav.stack.size > 1 || nav.tab != Tab.HOME) {
        when {
            nav.sheet != null -> nav.sheet = null
            nav.playerOpen -> nav.playerOpen = false
            !nav.back() -> nav.select(Tab.HOME)
        }
    }

    // Everything, recorded once more so a sheet can be glass over all of it.
    val everything = rememberLayerBackdrop()
    val pages = rememberLayerBackdrop()
    BoxWithConstraints(Modifier.fillMaxSize().background(palette.page)) {
        val height = constraints.maxHeight.toFloat()
        // 0: the player fills the screen. 1: it is down in the dock.
        val down = remember { Animatable(1f) }
        LaunchedEffect(nav.playerOpen) {
            onPlayerShown(nav.playerOpen)
            down.animateTo(if (nav.playerOpen) 0f else 1f, spring(0.9f, 330f, 0.0005f))
        }
        // Recorded only while a sheet needs it: a second copy of the whole screen is not free.
        val covered = nav.sheet != null
        val soft by androidx.compose.animation.core.animateFloatAsState(if (covered && LocalBlurEdges.current && LocalGlass.current.mode != GlassMode.OFF) 1f else 0f, tween(260))
        Box(Modifier.fillMaxSize().then(if (soft > 0.02f) Modifier.blur((13 * soft).dp) else Modifier).then(if (covered && LocalGlass.current.mode != GlassMode.OFF) Modifier.layerBackdrop(everything) else Modifier)) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (down.value < 0.002f) 0f else 1f }.recordFor(pages, user.settings.glassMode != 2 && (user.settings.dock == 0 || user.settings.dock == 4 || user.settings.dock == 2)).background(palette.page).graphicsLayer {
                val back = 1f - down.value.coerceIn(0f, 1f)
                scaleX = 1f - 0.06f * back; scaleY = 1f - 0.06f * back
            }.nestedScroll(remember(nav) { object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                private var run = 0f
                override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                    // A steady scroll one way, not a twitch, folds the bar or brings it back.
                    run = if (run * consumed.y < 0) consumed.y else run + consumed.y
                    if (run < -90) nav.folded = true else if (run > 60 || available.y > 0) nav.folded = false
                    return androidx.compose.ui.geometry.Offset.Zero
                }
            } })) { Pages(data) }
            Dock(data, pages, Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = ((down.value - 0.6f) / 0.4f).coerceIn(0f, 1f) })
            if (now.song != null && (nav.playerOpen || down.value < 0.999f)) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    translationY = height * down.value.coerceAtLeast(0f)
                    clip = true
                    shape = RoundedRectangle((38 * (down.value * 12).coerceIn(0f, 1f)).dp)
                }) {
                    NowPlayingScreen(
                        data,
                        onDrag = { scope.launch { down.snapTo((down.value + it / height).coerceIn(0f, 1f)) } },
                        onDragEnd = { speed ->
                            if (down.value > 0.22f || speed > 1_400f) nav.playerOpen = false
                            else scope.launch { down.animateTo(0f, spring(0.86f, 330f)) }
                        },
                    )
                }
            }
        }
        Sheets(data, everything)
    }
}

@Composable
private fun Pages(data: PageData) {
    val saved = rememberSaveableStateHolder()
    val nav = data.nav
    val calm = LocalCalm.current
    AnimatedContent(
        nav.tab to nav.route,
        transitionSpec = {
            if (calm) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
            else if (initialState.first != targetState.first) fadeIn(tween(180)) togetherWith fadeOut(tween(120))
            else {
                val way = if (nav.forward) 1 else -1
                val slide = spring(1f, 380f, androidx.compose.ui.unit.IntOffset(1, 1))
                (slideInHorizontally(slide) { way * it / (if (way > 0) 1 else 4) } + fadeIn(tween(160))) togetherWith
                    (slideOutHorizontally(slide) { -way * it / (if (way > 0) 4 else 1) } + fadeOut(tween(220)))
            }
        },
        label = "pages",
    ) { (tab, route) ->
        saved.SaveableStateProvider("$tab/$route") {
            when (route) {
                is Route.Root -> when (route.tab) {
                    Tab.HOME -> HomePage(data)
                    Tab.NEW -> NewPage(data)
                    Tab.RADIO -> RadioPage(data)
                    Tab.LIBRARY -> LibraryPage(data)
                    Tab.SEARCH -> SearchPage(data)
                }
                is Route.AlbumPage -> AlbumPage(route.id, data)
                is Route.ArtistPage -> ArtistPage(route.name, data)
                is Route.PlaylistPage -> PlaylistPage(route.id, data)
                is Route.GenrePage -> GenrePage(route.name, data)
                is Route.SongsPage -> SongsPage(route.kind, data)
                Route.Albums -> AlbumsPage(data)
                Route.Artists -> ArtistsPage(data)
                Route.Playlists -> PlaylistsPage(data)
                Route.Genres -> GenresPage(data)
                Route.SettingsPage -> SettingsPage(data)
                Route.GlassPage -> GlassPage(data)
                Route.LooksPage -> LooksPage(data)
                Route.AccountsPage -> AccountsPage(data)
                Route.SpotifyPage -> SpotifyPage(data)
                is Route.LinkPage -> LinkPage(route.shared, data)
                Route.YouTubePlaylists -> YouTubePlaylistsPage(data)
                is Route.YouTubeList -> YouTubeListPage(route.id, route.title, data)
                Route.SoundPage -> SoundPage(data)
                Route.SourcesPage -> SourcesPage(data)
                Route.ConnectionPage -> ConnectionPage(data)
                Route.ReplayPage -> ReplayPage(data)
            }
        }
    }
}

// ---- Dock ----------------------------------------------------------------------

private val TabIcons = listOf(Icons.Home to "Home", Icons.New to "New", Icons.Radio to "Radio", Icons.Library to "Library", Icons.Search to "Search")

@Composable
private fun Dock(data: PageData, backdrop: Backdrop, modifier: Modifier) {
    val nav = data.nav
    val page = palette.page
    // With glass switched off the floating bar keeps its shape and turns solid.
    if (data.user.settings.dock == 3 || (data.user.settings.dock == 0 || data.user.settings.dock == 4) && LocalGlass.current.mode == GlassMode.OFF) return PillBar(data, backdrop, modifier)
    if (data.user.settings.dock != 0 && data.user.settings.dock != 4) return NormalBar(data, backdrop, modifier)
    // The soft edge is its own layer behind the bars, or it would fade them too.
    Box(modifier.fillMaxWidth()) {
    Box(Modifier.matchParentSize().then(if (LocalBlurEdges.current) Modifier.blurEdge(backdrop, page, atTop = false) else Modifier.background(Brush.verticalGradient(listOf(page.copy(alpha = 0f), page.copy(alpha = 0.55f))))))
    Column(
        Modifier.fillMaxWidth()
            .navigationBarsPadding().padding(start = 21.dp, end = 21.dp, top = 30.dp, bottom = 8.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        val glass = LocalGlass.current
        val song = data.now.song
        if (data.user.settings.dock == 4) {
            AnimatedVisibility(song != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) { song?.let { MiniPlayer(it, data, backdrop) } }
            LiquidBottomTabs(
                selectedTabIndex = remember { { nav.tab.ordinal } }, onTabSelected = { nav.select(Tab.entries[it]) }, onTabReselected = { nav.toRoot() },
                backdrop = backdrop, tabsCount = TabIcons.size, glass = glass, lensed = data.user.settings.tabLens,
            ) {
                TabIcons.forEachIndexed { index, (icon, name) ->
                    val on = index == nav.tab.ordinal
                    val color = if (on) glass.accent else glass.contentColor
                    LiquidBottomTab({ nav.select(Tab.entries[index]) }) {
                        HopGlyph(icon, on, 25.dp, color)
                        if (data.user.settings.tabLabels) Label(name, Type.Tab, color)
                    }
                }
            }
            return@Column
        }
        val calm = LocalCalm.current
        // Folded, the song sits between the open tab and Search on a single row; a scroll up or a tap brings the bar back.
        AnimatedContent(nav.folded && song != null, transitionSpec = {
            if (calm) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
            else (fadeIn(tween(220, 60)) + slideInVertically(spring(0.86f, 420f)) { if (targetState) -it / 4 else it / 5 }) togetherWith fadeOut(tween(130))
        }, contentAlignment = Alignment.BottomCenter, label = "dock") { folded ->
            if (folded && song != null) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                val (icon, name) = TabIcons[nav.tab.ordinal]
                GlassButton(name, backdrop, { nav.folded = false }, Modifier.size(54.dp)) { Glyph(icon, 24.dp, glass.accent) }
                Box(Modifier.weight(1f)) { MiniPlayer(song, data, backdrop) }
                if (nav.tab != Tab.SEARCH) GlassButton("Search", backdrop, { nav.select(Tab.SEARCH) }, Modifier.size(54.dp)) { Glyph(Icons.Search, 23.dp, glass.contentColor) }
            } else Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                AnimatedVisibility(song != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) { song?.let { MiniPlayer(it, data, backdrop) } }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    // Search stands apart, as on the iPhone.
                    val main = TabIcons.dropLast(1)
                    var last by remember { androidx.compose.runtime.mutableIntStateOf(nav.tab.ordinal.coerceAtMost(main.lastIndex)) }
                    LaunchedEffect(nav.tab) { if (nav.tab != Tab.SEARCH) last = nav.tab.ordinal }
                    LiquidBottomTabs(
                        selectedTabIndex = remember { { if (nav.tab == Tab.SEARCH) last else nav.tab.ordinal } },
                        onTabSelected = { if (nav.tab != Tab.SEARCH || it != last) nav.select(Tab.entries[it]) },
                        onTabReselected = { if (nav.tab == Tab.SEARCH) nav.select(Tab.entries[it]) else nav.toRoot() },
                        backdrop = backdrop, tabsCount = main.size, glass = glass, modifier = Modifier.weight(1f), chosen = nav.tab != Tab.SEARCH, lensed = data.user.settings.tabLens,
                    ) {
                        main.forEachIndexed { index, (icon, name) ->
                            val on = index == nav.tab.ordinal
                            val color = if (on) glass.accent else glass.contentColor
                            LiquidBottomTab({ nav.select(Tab.entries[index]) }) {
                                HopGlyph(icon, on, 25.dp, color)
                                if (data.user.settings.tabLabels) Label(name, Type.Tab, color)
                            }
                        }
                    }
                    val searching = nav.tab == Tab.SEARCH
                    GlassButton("Search", backdrop, { if (searching) nav.toRoot() else nav.select(Tab.SEARCH) }, Modifier.size(62.dp)) { HopGlyph(Icons.Search, searching, 25.dp, if (searching) glass.accent else glass.contentColor) }
                }
            }
        }
    }
    }
}

/** The bar other apps have: full width, fixed to the foot, with the song on a strip above it. Solid and free of glass, unless it is the frosted one. */
@Composable
private fun NormalBar(data: PageData, backdrop: Backdrop, modifier: Modifier) {
    val nav = data.nav
    val glass = LocalGlass.current
    val line = palette.line
    val solid = palette.card
    Column(
        modifier.fillMaxWidth().then(
            if (data.user.settings.dock == 1 || glass.mode == GlassMode.OFF) Modifier.background(solid)
            else Modifier.drawBackdrop(backdrop, { androidx.compose.ui.graphics.RectangleShape }, { blur(18.dp.toPx()) }, highlight = null, shadow = null, onDrawSurface = { drawRect(solid.copy(alpha = 0.72f)) }),
        ).navigationBarsPadding(),
    ) {
        Box(Modifier.fillMaxWidth().height(0.7.dp).background(line))
        data.now.song?.let { song ->
            MiniPlayer(song, data, backdrop, bare = true)
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(0.7.dp).background(line))
        }
        Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
            TabIcons.forEachIndexed { index, (icon, name) ->
                val on = index == nav.tab.ordinal
                val color by androidx.compose.animation.animateColorAsState(if (on) palette.accent else palette.dim, tween(180))
                Column(
                    Modifier.weight(1f).press { if (on) nav.toRoot() else nav.select(Tab.entries[index]) }.semantics { contentDescription = name },
                    Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally,
                ) {
                    HopGlyph(icon, index == nav.tab.ordinal, 25.dp, color)
                    if (data.user.settings.tabLabels) Label(name, Type.Tab, color)
                }
            }
        }
    }
}

/** The normal bar as a floating pill: solid, with nothing behind it read or blurred. */
@Composable
private fun PillBar(data: PageData, backdrop: Backdrop, modifier: Modifier) {
    val nav = data.nav
    val page = palette.page
    val pill = Modifier.fillMaxWidth().clip(Capsule()).background(palette.line).padding(0.7.dp).clip(Capsule()).background(palette.card)
    Column(
        modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(page.copy(alpha = 0f), page.copy(alpha = 0.85f))))
            .navigationBarsPadding().padding(start = 21.dp, end = 21.dp, top = 30.dp, bottom = 8.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        data.now.song?.let { Box(pill) { MiniPlayer(it, data, backdrop, bare = true) } }
        Row(pill.height(62.dp).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TabIcons.forEachIndexed { index, (icon, name) ->
                val on = index == nav.tab.ordinal
                val color by androidx.compose.animation.animateColorAsState(if (on) palette.accent else palette.dim, tween(180))
                val under by androidx.compose.animation.animateColorAsState(if (on) palette.text.copy(alpha = 0.10f) else Color.Transparent, tween(180))
                Column(
                    Modifier.weight(1f).height(54.dp).clip(Capsule()).background(under)
                        .press { if (on) nav.toRoot() else nav.select(Tab.entries[index]) }.semantics { contentDescription = name },
                    Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
                ) {
                    HopGlyph(icon, on, 24.dp, color)
                    if (data.user.settings.tabLabels) Label(name, Type.Tab, color)
                }
            }
        }
    }
}

@Composable
private fun MiniPlayer(song: Song, data: PageData, backdrop: Backdrop, bare: Boolean = false) {
    val player = HaloApp.get().player
    val mix by player.mix.collectAsState()
    val loading by player.loading.collectAsState()
    Row(
        Modifier.fillMaxWidth().then(if (bare) Modifier else Modifier.glass(backdrop, reach = 0.85f))
            .pointerInput(Unit) {
                var x = 0f; var y = 0f
                detectDragGestures(onDragStart = { x = 0f; y = 0f }, onDragEnd = {
                    when {
                        y < -24.dp.toPx() -> data.nav.playerOpen = true
                        x < -60.dp.toPx() -> player.next()
                        x > 60.dp.toPx() -> player.previous()
                    }
                }) { change, by -> change.consume(); x += by.x; y += by.y }
            }
            .clickable(null, null, onClickLabel = "Open player") { data.nav.playerOpen = true }
            .height(54.dp).padding(start = 12.dp, end = 10.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Crossfade(song, Modifier.size(36.dp), tween(320), label = "mini") { Cover(it, Artwork.THUMB, Modifier.fillMaxSize(), 8.dp) }
        Column(Modifier.weight(1f)) {
            Label(song.title, Type.Callout.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
            Row(Modifier, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                if (mix != null) Glyph(Icons.Automix, 12.dp, palette.accent)
                Label(if (mix != null) "Mixing" else if (loading) "Loading…" else song.artist, Type.Caption, if (mix != null) palette.accent else palette.dim)
            }
        }
        DockKey(if (data.now.playing) Icons.Pause else Icons.Play, if (data.now.playing) "Pause" else "Play") { player.toggle() }
        DockKey(Icons.Forward, "Next") { player.next() }
    }
}

@Composable
private fun DockKey(icon: ImageVector, label: String, onClick: () -> Unit) =
    Box(Modifier.size(42.dp).press(onClick = onClick).semantics { contentDescription = label }, Alignment.Center) { SwapGlyph(icon, 25.dp) }

// ---- Sheets --------------------------------------------------------------------

@Composable
private fun Sheets(data: PageData, backdrop: Backdrop) {
    val nav = data.nav
    // Held through the exit animation, when the sheet itself is already gone.
    var last by remember { mutableStateOf<Sheet?>(null) }
    nav.sheet?.let { last = it }
    AnimatedVisibility(nav.sheet != null, enter = fadeIn(tween(180)), exit = fadeOut(tween(180))) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.34f)).clickable(null, null) { nav.sheet = null })
    }
    Box(Modifier.fillMaxSize().imePadding().navigationBarsPadding().padding(14.dp), Alignment.BottomCenter) {
        AnimatedVisibility(
            nav.sheet != null,
            enter = slideInVertically(spring(0.78f, 420f)) { it / 3 } + scaleIn(spring(0.78f, 420f), 0.86f) + fadeIn(tween(120)),
            exit = slideOutVertically(tween(180)) { it / 4 } + scaleOut(tween(180), 0.92f) + fadeOut(tween(150)),
        ) {
            val glass = LocalGlass.current
            Column(
                Modifier.fillMaxWidth()
                    .glass(backdrop, shape = RoundedRectangle(34.dp), reach = 0.95f, tint = glass.tint.copy(alpha = if (glass.measured) 0.66f else (glass.tint.alpha + 0.28f).coerceIn(0.5f, 0.9f)),
                        corner = with(androidx.compose.ui.platform.LocalDensity.current) { 34.dp.toPx() })
                    .clickable(null, null) { }.padding(vertical = 10.dp),
            ) {
                when (val sheet = last) {
                    is Sheet.SongMenu -> SongMenu(sheet, data)
                    is Sheet.PickPlaylist -> PickPlaylist(sheet, data)
                    is Sheet.NamePlaylist -> NamePlaylist(sheet, data)
                    Sheet.SleepTimer -> SleepSheet(data)
                    null -> Unit
                }
            }
        }
    }
}

@Composable
private fun MenuItem(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(null, null, onClick = onClick).padding(horizontal = 22.dp).height(48.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Glyph(icon, 21.dp)
        Label(text)
    }
}

@Composable
private fun SongMenu(sheet: Sheet.SongMenu, data: PageData) {
    val nav = data.nav
    val song = sheet.song
    val player = HaloApp.get().player
    val store = HaloApp.get().store
    val scope = rememberCoroutineScope()
    LaunchedEffect(song.id) { store.remember(song) }
    fun then(action: () -> Unit): () -> Unit = { nav.sheet = null; action() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
        Cover(song, Artwork.THUMB, Modifier.size(54.dp), 10.dp)
        Column(Modifier.weight(1f)) {
            Label(song.title, Type.Headline)
            Label("${song.artist} · ${song.album}", Type.Callout, palette.dim)
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp).height(0.7.dp).background(palette.line))
    MenuItem(Icons.PlayNext, "Play Next", then { player.playNext(song) })
    MenuItem(Icons.Radio, "Start Radio", then { player.radio(song) })
    MenuItem(Icons.Queue, "Add to Queue", then { player.addToQueue(song) })
    MenuItem(Icons.Playlist, "Add to Playlist") { nav.sheet = Sheet.PickPlaylist(listOf(song.id)) }
    val loved = song.id in data.user.favourites
    MenuItem(if (loved) Icons.StarFill else Icons.Star, if (loved) "Remove from Favourites" else "Favourite", then { store.toggleFavourite(song.id) })
    if (sheet.player) {
        MenuItem(Icons.Moon, "Sleep Timer") { nav.sheet = Sheet.SleepTimer }
        MenuItem(Icons.Genre, "Sound", then { nav.open(Route.SoundPage) })
        val context = androidx.compose.ui.platform.LocalContext.current
        val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                store.setCanvas(song.id, uri.toString())
            }
            nav.sheet = null
        }
        if (song.id in data.user.canvases) MenuItem(Icons.Video, "Remove Canvas", then { store.setCanvas(song.id, null) })
        else MenuItem(Icons.Video, "Choose a Canvas Video") { pick.launch(arrayOf("video/*")) }
    }
    if (song.remoteId == null) MenuItem(Icons.Album, "Go to Album", then { nav.open(Route.AlbumPage(song.albumId)) })
    if (song.artist in data.catalog.artistByName) MenuItem(Icons.Person, "Go to Artist", then { nav.open(Route.ArtistPage(song.artist)) })
    if (song.remoteId != null) {
        val youtube = HaloApp.get().youtube
        var state by remember { mutableStateOf(if (youtube.isKept(song)) "Remove Download" else "Download") }
        MenuItem(if (state == "Remove Download") Icons.Trash else Icons.Plus, state) {
            if (state == "Remove Download") { youtube.forget(song); state = "Download" }
            else if (state != "Downloading…") {
                state = "Downloading…"
                scope.launch { state = runCatching { youtube.keep(song) }.fold({ "Remove Download" }, { if (it is com.halo.music.online.NeedsWifi) "Download Needs Wi-Fi" else "Download Failed, Try Again" }) }
            }
        }
    }
    sheet.playlist?.let { MenuItem(Icons.Trash, "Remove from Playlist", then { store.removeFromPlaylist(it, song.id) }) }
}

@Composable
private fun PickPlaylist(sheet: Sheet.PickPlaylist, data: PageData) {
    Label("Add to Playlist", Type.Headline, modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp))
    MenuItem(Icons.Plus, "New Playlist") { data.nav.sheet = Sheet.NamePlaylist(sheet.songs) }
    LazyColumn(Modifier.heightIn(max = 380.dp)) {
        items(data.user.playlists, key = { it.id }) { list ->
            PlaylistRow(list, data.catalog) { HaloApp.get().store.addToPlaylist(list.id, sheet.songs); data.nav.sheet = null }
        }
    }
}

@Composable
private fun NamePlaylist(sheet: Sheet.NamePlaylist, data: PageData) {
    var name by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
        Label("New Playlist", Type.Headline)
        BasicTextField(
            name, { name = it.take(60) }, Modifier.fillMaxWidth().focusRequester(focus).clip(RoundedRectangle(14.dp)).background(palette.text.copy(alpha = 0.09f)).padding(14.dp),
            textStyle = Type.Body.copy(color = palette.text), singleLine = true, cursorBrush = SolidColor(palette.accent),
            decorationBox = { field -> if (name.isEmpty()) Label("Playlist name", Type.Body, palette.dim); field() },
        )
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
            Pill("Cancel", null, Modifier.weight(1f), palette.text, palette.text.copy(alpha = 0.1f)) { data.nav.sheet = null }
            Pill("Create", null, Modifier.weight(1f), Color.White, if (name.isBlank()) palette.accent.copy(alpha = 0.4f) else palette.accent) {
                if (name.isBlank()) return@Pill
                val id = HaloApp.get().store.createPlaylist(name.trim(), sheet.songs)
                data.nav.sheet = null
                if (sheet.songs.isEmpty()) data.nav.open(Route.PlaylistPage(id))
            }
        }
    }
}
