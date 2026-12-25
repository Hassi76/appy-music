package com.halo.music.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The library as a file, and the way the app reaches the internet. */
@Composable
fun ConnectionPage(data: PageData) {
    val app = HaloApp.get()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = data.user.settings
    fun report(done: String, work: () -> Unit) { scope.launch {
        val result = withContext(Dispatchers.IO) { runCatching(work) }
        Toast.makeText(context, if (result.isSuccess) done else result.exceptionOrNull()?.message ?: "That did not work", Toast.LENGTH_LONG).show()
    } }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { to ->
        if (to != null) report("Backup saved") { context.contentResolver.openOutputStream(to, "wt")!!.use { it.write(app.store.export().encodeToByteArray()) } }
    }
    var found by remember { mutableStateOf<String?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from ->
        if (from != null) report("Backup read. Tap Replace to use it.") { found = context.contentResolver.openInputStream(from)!!.use { it.readBytes().decodeToString() } }
    }
    InnerPage("Backup and Proxy", data) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Group("BACKUP") {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                        Label("Playlists, favourites, history and settings in one file. Accounts, passwords and sources are left out, and so are the songs themselves.", Type.Caption, palette.dim, lines = 4)
                        Pill("Save a Backup", null, Modifier.fillMaxWidth(), Color.White, palette.accent) { save.launch("appy-music-backup.json") }
                        if (found == null) Pill("Restore a Backup", null, Modifier.fillMaxWidth(), palette.text) { open.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
                        else {
                            Label("This replaces the playlists, favourites, history and settings that are here now.", Type.Callout, lines = 3)
                            Pill("Replace What Is Here", null, Modifier.fillMaxWidth()) { val text = found!!; found = null; report("Restored") { app.store.restore(text) } }
                            Pill("Cancel", null, Modifier.fillMaxWidth(), palette.text) { found = null }
                        }
                    }
                }
                Group("PROXY") {
                    var host by remember { mutableStateOf(s.proxyHost) }
                    var port by remember { mutableStateOf(if (s.proxyPort > 0) "${s.proxyPort}" else "") }
                    var user by remember { mutableStateOf(s.proxyUser) }
                    var password by remember { mutableStateOf("") }
                    Choice("Use", listOf(0 to "None", 1 to "HTTP", 2 to "SOCKS5"), s.proxyKind) { v -> app.store.settings { it.copy(proxyKind = v) } }
                    if (s.proxyKind != 0) Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp)) {
                        Label(if (s.proxyHost.isBlank() || s.proxyPort == 0) "Not in use until an address is saved." else "Everything but sign-in pages and servers at home goes through ${s.proxyHost}.", Type.Caption, palette.dim, lines = 3)
                        Input(host, "Address") { host = it.trim() }
                        Input(port, "Port", keyboard = KeyboardType.Number) { v -> port = v.filter(Char::isDigit).take(5) }
                        Input(user, "User name, if it has one") { user = it.trim() }
                        Input(password, "Password, if it has one", secret = true) { password = it }
                        Pill("Save", null, Modifier.fillMaxWidth(), Color.White, palette.accent) {
                            app.store.settings { it.copy(proxyHost = host, proxyPort = port.toIntOrNull() ?: 0, proxyUser = user) }
                            if (password.isNotEmpty() || user.isEmpty()) app.proxyPassword = password
                            Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }
}
