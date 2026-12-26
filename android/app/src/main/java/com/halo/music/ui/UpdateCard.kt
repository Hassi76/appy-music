package com.halo.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.online.Updates.State
import com.kyant.shapes.RoundedRectangle

/** Says that a newer version is out, fetches it and hands it to Android. Draws nothing while there is none. */
@Composable
internal fun UpdateCard(modifier: Modifier = Modifier, asked: Boolean = false) {
    val updates = HaloApp.get().updates
    val state by updates.state.collectAsState()
    val context = LocalContext.current
    val update = when (val s = state) { is State.Found -> s.update; is State.Fetching -> s.update; is State.Ready -> s.update; is State.Failed -> s.update; else -> null }
    if (update == null && !(asked && state is State.Failed)) return
    Column(modifier.fillMaxWidth().clip(RoundedRectangle(20.dp)).background(palette.card).padding(16.dp), Arrangement.spacedBy(10.dp)) {
        if (update != null) {
            Label("Appy Music ${update.version} is out", Type.Headline)
            update.notes.forEach { Label("•  $it", Type.Callout, palette.dim, lines = 2) }
        }
        when (val s = state) {
            is State.Found -> Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                if (!asked) Pill("Later", null, Modifier.weight(1f), palette.text) { updates.later(s.update) }
                Pill("Download ${s.update.bytes shr 20} MB", null, Modifier.weight(if (asked) 1f else 1.7f), Color.White, palette.accent) { updates.fetch(s.update) }
            }
            is State.Fetching -> {
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedRectangle(3.dp)).background(palette.line)) { Box(Modifier.fillMaxWidth(s.part).height(5.dp).background(palette.accent)) }
                Pill("Stop  ·  ${(s.part * 100).toInt()}%", null, Modifier.fillMaxWidth(), palette.text) { updates.stop() }
            }
            is State.Ready -> {
                Label("Downloaded and checked. Android asks once more before it updates; your playlists and settings stay.", Type.Caption, palette.dim, lines = 3)
                Pill("Install Update", null, Modifier.fillMaxWidth(), Color.White, palette.accent) { updates.install(context, s.file) }
            }
            is State.Failed -> {
                Label(s.why, Type.Callout, palette.dim, lines = 3)
                Pill("Try Again", null, Modifier.fillMaxWidth(), Color.White, palette.accent) { s.update?.let(updates::fetch) ?: updates.check() }
            }
            else -> Unit
        }
    }
}
