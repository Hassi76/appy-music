package com.halo.music.ui

import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.account.LoginActivity
import com.halo.music.online.LinkedList
import com.halo.music.online.PlaylistLink
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Brings over the playlist behind a link: paste it, look it over, and choose where it goes. */
@Composable
fun LinkPage(shared: String, data: PageData) {
    val app = HaloApp.get()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val google by app.google.session.collectAsState()
    val progress by app.importing.collectAsState()
    var link by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<LinkedList?>(null) }
    var name by remember { mutableStateOf("") }
    var trouble by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf<Job?>(null) }
    var toApp by remember { mutableStateOf(true) }
    var toYouTube by remember { mutableStateOf(false) }
    val busy = progress?.let { it.part < 1f } == true

    fun read(text: String) {
        link = PlaylistLink.linkIn(text) ?: text.trim(); list = null; trouble = null
        focus.clearFocus()
        app.importSeen()
        reading?.cancel()
        reading = scope.launch {
            try { app.readLink(link).let { list = it; name = it.name } } catch (e: CancellationException) { throw e } catch (e: Exception) { trouble = PlaylistLink.said(e) }
            reading = null
        }
    }
    LaunchedEffect(shared) { if (shared.isNotBlank()) read(shared) }

    InnerPage("Import From a Link", data) {
        item("link") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Group("PLAYLIST LINK") {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                        Label("In Spotify, Apple Music, Amazon Music, YouTube, JioSaavn or Deezer, open a playlist or album, tap Share and copy its link. The playlist has to be public.", Type.Caption, palette.dim, lines = 4)
                        Input(link, "https://…") { link = it }
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                            Pill("Paste", null, Modifier.weight(1f), palette.text) {
                                val text = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.take(2_000)
                                if (text.isNullOrBlank()) Toast.makeText(context, "Nothing is copied yet", Toast.LENGTH_SHORT).show() else read(text)
                            }
                            Pill(if (reading != null) "Reading…" else "Open", null, Modifier.weight(1f), Color.White, palette.accent) { if (reading == null) read(link) }
                        }
                        trouble?.let { Label(it, Type.Callout, palette.dim, lines = 4) }
                    }
                }
            }
        }
        progress?.let { p -> item("progress") { ImportCard(p, data) } }
        list?.let { found ->
            item("where") {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Group("${found.service.uppercase()} · ${count(found.tracks.size, "song").uppercase()}") {
                        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                            Input(name, "Playlist name", keyboard = KeyboardType.Text) { name = it }
                            if (found.cutShort) Label("${found.service} only showed the first ${found.tracks.size} songs of this playlist.", Type.Caption, palette.dim, lines = 2)
                        }
                        Toggle("Save in Appy Music", "Goes to Library, then Playlists.", toApp) { toApp = it }
                        if (google != null) Toggle("Save to My YouTube Account", "Makes a private playlist in your YouTube Music.", toYouTube) { toYouTube = it }
                        else Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(10.dp)) {
                            Label("Sign in to also save it to your YouTube account.", Type.Caption, palette.dim, lines = 2)
                            Pill("Sign In With YT Music", null, Modifier.fillMaxWidth(), palette.text) { context.startActivity(Intent(context, LoginActivity::class.java)) }
                        }
                        Column(Modifier.padding(16.dp)) {
                            val ready = !busy && (toApp || toYouTube && google != null)
                            Pill(if (busy) "Importing…" else "Import ${count(found.tracks.size, "Song")}", null, Modifier.fillMaxWidth(), Color.White, if (ready) palette.accent else palette.accent.copy(alpha = 0.4f)) {
                                if (ready) app.importLink(found, name.trim(), toApp, toYouTube && google != null)
                                else if (!busy) Toast.makeText(context, "Choose where to save it", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    Group("SONGS") {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
                            found.tracks.take(PREVIEW).forEach { t -> Column { Label(t.title); if (t.artist.isNotEmpty()) Label(t.artist, Type.Caption, palette.dim) } }
                            if (found.tracks.size > PREVIEW) Label("and ${found.tracks.size - PREVIEW} more", Type.Callout, palette.dim)
                        }
                    }
                }
            }
        }
    }
}

private const val PREVIEW = 20

/** How an import is going, and what came of it. */
@Composable
internal fun ImportCard(p: HaloApp.Importing, data: PageData) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp).fillMaxWidth().clip(RoundedRectangle(20.dp)).background(palette.card).padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Label(p.title, Type.Headline)
        Label(p.about, Type.Callout, palette.dim, lines = 4)
        if (p.part < 1f) Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedRectangle(3.dp)).background(palette.line)) { Box(Modifier.fillMaxWidth(p.part).height(5.dp).background(palette.accent)) }
        if (p.part < 1f) Pill("Stop", null, Modifier.fillMaxWidth(), palette.text) { HaloApp.get().stopImport() }
        if (p.missed.isNotEmpty()) Label("Not found: " + p.missed.take(8).joinToString(", ") + if (p.missed.size > 8) " and ${p.missed.size - 8} more" else "", Type.Caption, palette.dim, lines = 6)
        p.playlist?.let { id -> Pill("Open Playlist", null, Modifier.fillMaxWidth(), Color.White, palette.accent) { data.nav.open(Route.PlaylistPage(id)) } }
    }
}
