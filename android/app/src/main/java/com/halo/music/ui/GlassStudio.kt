package com.halo.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.glass.glass
import com.halo.music.library.Artwork
import com.halo.music.library.GlassLook
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlin.math.roundToInt

@Composable
fun GlassPage(data: PageData) {
    val look = data.user.settings.glass
    fun set(change: (GlassLook) -> GlassLook) = HaloApp.get().store.settings { it.copy(glass = change(it.glass)) }
    InnerPage("Liquid Glass", data) {
        item("preview") { Preview(data) }
        item("presets") {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp), Arrangement.spacedBy(9.dp)) {
                GlassLook.PRESETS.forEach { (name, preset) ->
                    val on = preset == look
                    Box(
                        Modifier.height(38.dp).press { set { preset } }.clip(Capsule()).background(if (on) palette.accent else palette.field).sheen().padding(horizontal = 18.dp),
                        Alignment.Center,
                    ) { Label(name, Type.Callout, if (on) Color.White else palette.text) }
                }
            }
        }
        item("knobs") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Group("SHAPE") {
                    Knob("Refraction", look.refraction, 0f..64f) { v -> set { it.copy(refraction = v) } }
                    Knob("Edge Width", look.bevel, 4f..31f) { v -> set { it.copy(bevel = v) } }
                    Knob("Jelly", look.jelly, 0f..2.5f) { v -> set { it.copy(jelly = v) } }
                    Toggle("iOS 26 Optics", "The measured liquid-glass shader. Off uses the general one, where Dome and Prism work.", look.measured) { v -> set { it.copy(measured = v) } }
                    Toggle("Dome", "Curves the whole pane like a drop, not only its edge.", look.dome) { v -> set { it.copy(dome = v) } }
                }
                Group("COLOUR") {
                    Knob("Blur", look.blur, 0f..30f) { v -> set { it.copy(blur = v) } }
                    Knob("Tint", look.tint, 0f..0.9f) { v -> set { it.copy(tint = v) } }
                    Knob("Artwork Stain", look.stain, 0f..1f) { v -> set { it.copy(stain = v) } }
                    Knob("Saturation", look.saturation, 0f..2.5f) { v -> set { it.copy(saturation = v) } }
                    Knob("Brightness", look.brightness, -0.3f..0.3f) { v -> set { it.copy(brightness = v) } }
                }
                Group("LIGHT") {
                    Toggle("Prism Edge", "Splits the bent edge into a rainbow.", look.prism) { v -> set { it.copy(prism = v) } }
                    Toggle("Tilt Light", "The shine on the rim moves as you tilt the phone.", look.tilt) { v -> set { it.copy(tilt = v) } }
                    Knob("Rim Light", look.rim, 0f..2f) { v -> set { it.copy(rim = v) } }
                    Knob("Shadow", look.shadow, 0f..3f) { v -> set { it.copy(shadow = v) } }
                }
                Label("Bent edges, prism and dome need Android 13 or later. Lower blur and refraction if an older phone feels slow.", Type.Caption, palette.dim, Modifier.padding(16.dp), 3)
            }
        }
    }
}

/** A lens to drag over the listener's own covers. */
@Composable
private fun Preview(data: PageData) {
    val covers = remember(data.catalog) { data.catalog.albums.take(6).map { it.songs.first() } }
    val backdrop = rememberLayerBackdrop()
    var at by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(230.dp).clip(RoundedRectangle(24.dp)).background(palette.card)) {
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(palette.card)) {
            Row(Modifier.fillMaxHeight()) {
                covers.chunked(2).forEach { pair ->
                    Column(Modifier.weight(1f)) { pair.forEach { Cover(it, Artwork.CARD, Modifier.weight(1f).fillMaxSize(), 0.dp, false) } }
                }
            }
            Label("Appy", Type.Hero, Color.White, Modifier.align(Alignment.Center))
        }
        Box(
            Modifier.align(Alignment.Center).offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }
                .size(196.dp, 92.dp).glass(backdrop, reach = 1f)
                .pointerInput(Unit) { detectDragGestures { change, by -> change.consume(); at += by } }
                .semantics { contentDescription = "Glass preview, drag to move" },
            Alignment.Center,
        ) { Label("Drag me", Type.Headline) }
    }
}

@Composable
internal fun Knob(title: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    val span = range.endInclusive - range.start
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(52.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Label(title, modifier = Modifier.weight(0.42f))
        GlassSlider(((value - range.start) / span).coerceIn(0f, 1f), title, Modifier.weight(0.58f)) { onChange(range.start + span * it) }
    }
}
