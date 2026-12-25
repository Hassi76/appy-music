package com.halo.music.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.halo.music.HaloApp
import com.halo.music.glass.LocalGlass
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** A finger's hold on something that slides: where it is (0..1 of the way) and how lifted. */
private class Slide(start: Float) {
    val at = Animatable(start)
    val lift = Animatable(0f)
    val stretch = Animatable(0f)
}

private val Travel = spring<Float>(0.8f, 420f)
private val Follow = spring<Float>(0.85f, 3_000f)
private val Press = spring<Float>(0.63f, 511f)

/**
 * The gesture every glass control shares. A tap goes where [onTap] says; a drag moves the thumb
 * with the finger from anywhere on the control and [onDrop] decides where it settles.
 */
@Composable
private fun Modifier.slides(slide: Slide, key: Any?, travel: (width: Float) -> Float, onTap: (Float) -> Unit, onDrag: (Float) -> Unit = {}, onDrop: (Float) -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val tap by rememberUpdatedState(onTap)
    val drag by rememberUpdatedState(onDrag)
    val drop by rememberUpdatedState(onDrop)
    val room by rememberUpdatedState(travel)
    return pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val from = slide.at.value
            var to = from
            var moved = false
            var lastX = down.position.x
            scope.launch { slide.lift.animateTo(1f, Press) }
            val ended = horizontalDrag(down.id) { change ->
                val dx = change.position.x - down.position.x
                if (moved || abs(dx) > 6.dp.toPx()) {
                    moved = true
                    change.consume()
                    to = (from + dx / room(size.width.toFloat())).coerceIn(0f, 1f)
                    val speed = change.position.x - lastX
                    scope.launch { slide.at.animateTo(to, Follow) }
                    scope.launch { slide.stretch.animateTo((speed / 40f).coerceIn(-0.25f, 0.25f), Follow); slide.stretch.animateTo(0f, spring(0.3f, 300f)) }
                    drag(to)
                }
                lastX = change.position.x
            }
            scope.launch { slide.lift.animateTo(0f, Press) }
            if (moved) drop(to) else if (ended) tap(down.position.x / size.width)
        }
    }
}

/** The thumb: a plain capsule at rest, a lens of glass over [backdrop] while it is held. */
@Composable
private fun Thumb(slide: Slide, backdrop: Backdrop, rest: Color, modifier: Modifier, grow: Float = 0.22f, always: Float = 0f) {
    val glass = LocalGlass.current
    Box(modifier.drawBackdrop(
        backdrop = backdrop,
        shape = { Capsule() },
        effects = { with(glass) { selection(maxOf(always, slide.lift.value)) } },
        highlight = { glass.highlight(maxOf(always, slide.lift.value)) },
        shadow = { Shadow(radius = 8.dp, color = Color.Black.copy(alpha = 0.10f + 0.10f * slide.lift.value.coerceIn(0f, 1f))) },
        layerBlock = {
            val s = 1f + grow * slide.lift.value * glass.look.jelly.coerceAtLeast(0.4f)
            scaleX = s * (1f + abs(slide.stretch.value)); scaleY = s * (1f - abs(slide.stretch.value) * 0.6f)
        },
        onDrawSurface = { drawRect(rest.copy(alpha = rest.alpha * (1f - slide.lift.value * 0.88f).coerceIn(0f, 1f))) },
    ))
}

/** A segmented control: tap a name, or drag the thumb across them. */
@Composable
fun GlassChoice(options: List<Pair<Int, String>>, value: Int, modifier: Modifier = Modifier, height: Dp = 36.dp, onChange: (Int) -> Unit) {
    val chosen = options.indexOfFirst { it.first == value }
    val index = chosen.coerceAtLeast(0)
    val last = options.lastIndex.coerceAtLeast(1)
    val slide = remember { Slide(index / last.toFloat()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(index, last) { slide.at.animateTo(index / last.toFloat(), Travel) }
    val track = palette.text.copy(alpha = 0.08f)
    val solid = palette.card
    fun choose(i: Int) {
        val to = i.coerceIn(0, options.lastIndex)
        scope.launch { slide.at.animateTo(to / last.toFloat(), Travel) }
        if (to != chosen) onChange(options[to].first)
    }
    BoxWithConstraints(modifier.fillMaxWidth().height(height).slides(slide, options.size, { it * last / options.size }, { choose((it * options.size).toInt()) }) { choose((it * last).roundToInt()) }) {
        val width = maxWidth / options.size
        val px = with(LocalDensity.current) { width.toPx() }
        Box(Modifier.fillMaxSize().clip(Capsule()).background(solid).background(track)) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                options.forEachIndexed { i, (_, name) ->
                    Box(Modifier.weight(1f).semantics { role = Role.RadioButton; stateDescription = if (i == chosen) "Selected" else ""; onClick { choose(i); true } }, Alignment.Center) {
                        Label(name, Type.Callout, if (i == chosen) palette.text else palette.dim)
                    }
                }
            }
        }
        if (chosen >= 0) Box(Modifier.graphicsLayer { translationX = slide.at.value * px * last; val s = 1f - 0.03f * slide.lift.value; scaleX = s; scaleY = s }
            .width(width).fillMaxHeight().padding(3.dp).clip(Capsule()).background(palette.text.copy(alpha = 0.16f)))
    }
}

/** A switch with a glass thumb that can be flicked as well as tapped. */
@Composable
fun GlassSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    val slide = remember { Slide(if (on) 1f else 0f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(on) { slide.at.animateTo(if (on) 1f else 0f, Travel) }
    val back = rememberLayerBackdrop()
    val off = lerp(palette.card, palette.text, 0.2f)
    val lit = palette.accent
    fun set(next: Boolean) {
        scope.launch { slide.at.animateTo(if (next) 1f else 0f, Travel) }
        if (next != on) onChange(next)
    }
    val room = with(LocalDensity.current) { 22.dp.toPx() }
    Box(Modifier.size(62.dp, 30.dp).slides(slide, Unit, { room }, { set(!on) }) { set(it > 0.5f) }
        .semantics { role = Role.Switch; stateDescription = if (on) "On" else "Off"; onClick { set(!on); true } }) {
        Box(Modifier.fillMaxSize().layerBackdrop(back).clip(Capsule()).drawBehind { drawRect(lerp(off, lit, slide.at.value.coerceIn(0f, 1f))) }.sheen(0.7f))
        // Clear glass even at rest: the track's colour shows through it, under a sheen and a lit rim.
        Thumb(slide, back, Color.White.copy(alpha = 0.34f), Modifier.padding(3.dp).graphicsLayer { translationX = room * slide.at.value }.size(34.dp, 24.dp), grow = 0.42f, always = 0.8f)
        Box(Modifier.padding(3.dp).graphicsLayer {
            translationX = room * slide.at.value
            val s = 1f + 0.42f * slide.lift.value; scaleX = s; scaleY = s
        }.size(34.dp, 24.dp).clip(Capsule()).sheen(1.5f))
    }
}

/** A slider with a glass thumb. */
@Composable
fun GlassSlider(value: Float, label: String, modifier: Modifier = Modifier, track: Brush? = null, onChange: (Float) -> Unit) {
    val slide = remember { Slide(value) }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(value) { if (!held) slide.at.snapTo(value) }
    val back = rememberLayerBackdrop()
    val scope = rememberCoroutineScope()
    val rail = palette.text.copy(alpha = 0.14f)
    val fill = palette.accent
    val card = palette.card
    val thumb = with(LocalDensity.current) { 32.dp.toPx() }
    BoxWithConstraints(modifier.height(44.dp).semantics { contentDescription = label }.slides(slide, Unit, { it - thumb },
        onTap = { val to = it.coerceIn(0f, 1f); scope.launch { slide.at.animateTo(to, Travel) }; onChange(to) },
        onDrag = { held = true; onChange(it) }) { held = false }) {
        val room = constraints.maxWidth - thumb
        Box(Modifier.fillMaxSize().layerBackdrop(back).background(card).drawBehind {
            val h = (if (track == null) 5.dp else 12.dp).toPx()
            val top = (size.height - h) / 2
            if (track != null) drawRoundRect(brush = track, topLeft = Offset(0f, top), size = Size(size.width, h), cornerRadius = CornerRadius(h / 2))
            else {
                drawRoundRect(rail, Offset(0f, top), Size(size.width, h), CornerRadius(h / 2))
                drawRoundRect(fill, Offset(0f, top), Size(thumb / 2 + room * slide.at.value, h), CornerRadius(h / 2))
            }
        })
        Thumb(slide, back, Color.White, Modifier.align(Alignment.CenterStart).graphicsLayer { translationX = room * slide.at.value }.size(32.dp, 21.dp), grow = 0.5f)
    }
}

/** A glass finish for buttons that sit inside a page: a sheen from above and a rim lit from the corner. */
fun Modifier.sheen(strength: Float = 1f): Modifier = drawWithContent {
    val r = CornerRadius(size.height / 2)
    drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.17f * strength), Color.Transparent, Color.White.copy(alpha = 0.05f * strength))), cornerRadius = r)
    drawContent()
    val w = 1.dp.toPx()
    drawRoundRect(
        Brush.linearGradient(0f to Color.White.copy(alpha = 0.6f * strength), 0.35f to Color.White.copy(alpha = 0.06f), 0.7f to Color.White.copy(alpha = 0.06f), 1f to Color.White.copy(alpha = 0.42f * strength)),
        Offset(w / 2, w / 2), Size(size.width - w, size.height - w), r, style = Stroke(w),
    )
}

// ---- Colours -------------------------------------------------------------------

/** The parts of the app that can be recoloured, by the key they are saved under. */
val Paints = listOf("accent" to "Accent", "page" to "Background", "card" to "Cards", "field" to "Buttons", "text" to "Text", "glass" to "Glass")

private val Looks = listOf(
    "Default" to emptyMap(),
    "Midnight" to mapOf("page" to 0xFF070B1C, "card" to 0xFF111936, "field" to 0xFF18224A, "accent" to 0xFF6C8CFF),
    "Forest" to mapOf("page" to 0xFF06130D, "card" to 0xFF0F241A, "field" to 0xFF163325, "accent" to 0xFF4BD48A),
    "Plum" to mapOf("page" to 0xFF140818, "card" to 0xFF25122D, "field" to 0xFF341A3F, "accent" to 0xFFE07BFF),
    "Ember" to mapOf("page" to 0xFF160A05, "card" to 0xFF2A160D, "field" to 0xFF3B2013, "accent" to 0xFFFF8A3D),
    "Paper" to mapOf("page" to 0xFFF6F0E4, "card" to 0xFFEBE2D0, "field" to 0xFFE0D5BE, "text" to 0xFF2B2418, "accent" to 0xFFC2452D),
    "Rose" to mapOf("page" to 0xFFFFF1F4, "card" to 0xFFFFE1E8, "field" to 0xFFFFD2DD, "text" to 0xFF3D1420, "accent" to 0xFFE8365D),
)

/** Pick a part of the app, then its hue, richness and brightness. */
@Composable
fun ColorEditor(data: PageData) {
    val store = HaloApp.get().store
    val custom = data.user.settings.paints
    var part by remember { mutableStateOf("accent") }
    val now = when (part) {
        "page" -> palette.page; "card" -> palette.card; "field" -> palette.field; "text" -> palette.text
        "glass" -> custom["glass"]?.let { Color(it.toInt()) } ?: palette.card
        else -> palette.accent
    }
    // Held here, because a grey has no hue of its own to come back to.
    var hsv by remember(part) { mutableStateOf(FloatArray(3).also { android.graphics.Color.colorToHSV(now.toArgb(), it) }) }
    fun paint(h: Float = hsv[0], s: Float = hsv[1], v: Float = hsv[2]) {
        hsv = floatArrayOf(h, s, v)
        val color = android.graphics.Color.HSVToColor(hsv).toLong() and 0xFFFFFFFFL
        store.settings { it.copy(paints = it.paints + (part to color)) }
    }
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(10.dp)) {
        Looks.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                row.forEach { (name, paints) ->
                    val on = custom == paints
                    val base = Color((paints["page"] ?: 0xFF1C1C1E).toInt())
                    Column(Modifier.weight(1f).press { store.settings { it.copy(paints = paints) } }, Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally) {
                        Row(Modifier.fillMaxWidth().height(40.dp).clip(Capsule()).background(base).sheen(if (on) 1.6f else 0.8f), Arrangement.Center, Alignment.CenterVertically) {
                            Box(Modifier.size(16.dp).clip(CircleShape).background(Color((paints["accent"] ?: 0xFFFF2D55).toInt())))
                        }
                        Label(name, Type.Caption, if (on) palette.text else palette.dim)
                    }
                }
                repeat(4 - row.size) { Box(Modifier.weight(1f)) }
            }
        }
        GlassChoice(Paints.mapIndexed { i, p -> i to p.second }.take(3), Paints.indexOfFirst { it.first == part }) { part = Paints[it].first }
        GlassChoice(Paints.mapIndexed { i, p -> i to p.second }.drop(3), Paints.indexOfFirst { it.first == part }) { part = Paints[it].first }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).clip(CircleShape).background(now).sheen())
            Label("Editing ${Paints.first { it.first == part }.second.lowercase()}", modifier = Modifier.weight(1f))
            if (part in custom) Label("Reset", Type.Callout, palette.accent, Modifier.press { store.settings { it.copy(paints = it.paints - part) } }.padding(8.dp))
        }
        val hues = remember { Brush.horizontalGradient((0..12).map { Color.hsv((it * 30f).coerceAtMost(359.9f), 0.85f, 1f) }) }
        GlassSlider(hsv[0] / 360f, "Hue", Modifier.fillMaxWidth(), hues) { paint(h = it * 359.9f, s = if (hsv[1] < 0.05f) 0.6f else hsv[1], v = if (hsv[2] < 0.05f) 0.3f else hsv[2]) }
        GlassSlider(hsv[1], "Richness", Modifier.fillMaxWidth(), Brush.horizontalGradient(listOf(Color.hsv(hsv[0], 0f, hsv[2]), Color.hsv(hsv[0], 1f, hsv[2])))) { paint(s = it) }
        GlassSlider(hsv[2], "Brightness", Modifier.fillMaxWidth(), Brush.horizontalGradient(listOf(Color.Black, Color.hsv(hsv[0], hsv[1], 1f)))) { paint(v = it) }
    }
}
