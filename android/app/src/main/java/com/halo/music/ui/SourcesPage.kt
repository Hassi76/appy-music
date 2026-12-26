package com.halo.music.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.online.MusicSource
import com.halo.music.online.SourceKind
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.launch

@Composable
internal fun Input(value: String, hint: String, secret: Boolean = false, keyboard: KeyboardType = KeyboardType.Uri, onChange: (String) -> Unit) = BasicTextField(
    value, onChange, Modifier.fillMaxWidth().clip(RoundedRectangle(13.dp)).background(palette.text.copy(alpha = 0.08f)).padding(13.dp),
    textStyle = Type.Body.copy(color = palette.text), singleLine = true, cursorBrush = SolidColor(palette.accent),
    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false),
    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    decorationBox = { field -> if (value.isEmpty()) Label(hint, Type.Body, palette.dim); field() },
)

/** Where songs come from besides the phone and YouTube Music. */
@Composable
fun SourcesPage(data: PageData) {
    val app = HaloApp.get()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sources = data.chosen.sources
    InnerPage("Music Sources", data) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Group("LOSSLESS") {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                        Label("Play FLAC from places of your own", Type.Body, lines = 2)
                        Label("Search them under Lossless, or choose Lossless in Sound: a YouTube Music song then plays from here when the same recording is found, and from YouTube Music when it is not. Lossless songs are 20 to 40 MB each and are saved before they play.", Type.Caption, palette.dim, lines = 9)
                    }
                }
                Group("BUILT IN") {
                    Toggle("Internet Archive", "Free FLAC: concerts by bands that allow taping, and labels that give their music away. No account. It does not have chart albums.", data.chosen.freeLossless) { on -> app.store.settings { it.copy(freeLossless = on) } }
                    Toggle("JioSaavn", "Search JioSaavn's songs, charts and playlists. It is not a lossless source: songs play from YouTube Music, or from a lossless source above when it has them.", data.chosen.jioSaavn) { on -> app.store.settings { it.copy(jioSaavn = on) } }
                }
                sources.forEach { source ->
                    Group(source.kind.title.uppercase()) {
                        Toggle(source.name, source.url.substringAfter("://").substringBefore('/'), source.on) { on -> app.store.settings { s -> s.copy(sources = s.sources.map { if (it.id == source.id) it.copy(on = on) else it }) } }
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(10.dp)) {
                            Pill("Test", null, Modifier.fillMaxWidth(), palette.text) {
                                scope.launch { Toast.makeText(context, runCatching { app.sources.test(source) }.getOrElse { it.message ?: "It did not answer" }, Toast.LENGTH_LONG).show() }
                            }
                            Pill("Remove", null, Modifier.fillMaxWidth()) { app.sources.forget(source.id); app.store.settings { s -> s.copy(sources = s.sources.filter { it.id != source.id }) } }
                        }
                    }
                }
                Group("ADD A SOURCE") {
                    var kind by remember { mutableStateOf(SourceKind.ADDON) }
                    var name by remember { mutableStateOf("") }
                    var url by remember { mutableStateOf("") }
                    var user by remember { mutableStateOf("") }
                    var password by remember { mutableStateOf("") }
                    var status by remember { mutableStateOf("") }
                    Choice("Kind", listOf(0 to "Addon", 1 to "Navidrome", 2 to "WebDAV"), kind.ordinal) { kind = SourceKind.entries[it]; status = "" }
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp)) {
                        Label(when (kind) {
                            SourceKind.ADDON -> "The address of an addon that speaks BitChord's addon protocol. What it plays is up to whoever runs it, so only add ones you trust."
                            SourceKind.SUBSONIC -> "Your own Navidrome, Airsonic, Gonic or other Subsonic server."
                            else -> "A folder of music on a NAS, Nextcloud or any WebDAV server. Songs are named from their files and folders."
                        }, Type.Caption, palette.dim, lines = 4)
                        Input(name, "Name") { name = it }
                        Input(url, if (kind == SourceKind.ADDON) "https://…/manifest.json" else "https://…") { url = it.trim() }
                        if (kind != SourceKind.ADDON) {
                            Input(user, "User name") { user = it.trim() }
                            Input(password, "Password", secret = true) { password = it }
                        }
                        if (status.isNotEmpty()) Label(status, Type.Callout, palette.dim, lines = 4)
                        Pill("Add", null, Modifier.fillMaxWidth(), Color.White, palette.accent) {
                            if (status == "Checking…") return@Pill
                            val address = if ("://" in url) url else "https://$url"
                            val source = MusicSource(java.util.UUID.randomUUID().toString().take(8), kind, name.ifBlank { address.substringAfter("://").substringBefore('/') }, address, user)
                            status = "Checking…"
                            scope.launch {
                                app.sources.setPassword(source.id, password)
                                runCatching { app.sources.test(source) }.onSuccess {
                                    app.store.settings { s -> s.copy(sources = s.sources + source) }
                                    status = it; name = ""; url = ""; user = ""; password = ""
                                }.onFailure { app.sources.forget(source.id); status = it.message ?: "It did not answer" }
                            }
                        }
                    }
                }
            }
        }
    }
}
