package com.halo.music.glass

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import com.halo.music.library.GlassLook
import com.kyant.shapes.Capsule
import kotlin.math.abs

/** How much work the glass may be: everything, one bend and a lit rim over a small blur, blur and tint only, or a plain solid pane. */
enum class GlassMode { FULL, OPTIMISED, LIGHT, OFF }

/**
 * One kind of glass, built from the listener's [look]: grade the picture behind it, blur it,
 * bend the edges, then lay a thin tint on top. [stain] colours the tint; [light] is where
 * the rim light comes from, in degrees, and is read while drawing.
 */
@Stable
class AdaptiveGlass(
    val isLight: Boolean, val accent: Color, val look: GlassLook,
    private val stain: Color? = null, private val light: () -> Float = { 45f },
    /** A colour of the listener's own for the glass. */
    private val pane: Color? = null,
    /** Blur and tint only: no bending, no measuring. */
    val mode: GlassMode = GlassMode.FULL,
) {
    val contentColor: Color = if (isLight) Color.Black else Color.White
    val measured = look.measured && measuredGlassSupported && mode == GlassMode.FULL
    private val plain = mode != GlassMode.FULL
    /** The quick shader lays on its own tint and rim. */
    private val quick = mode == GlassMode.OPTIMISED && measuredGlassSupported

    /** [reach] scales the bent edge down for small panes, and [press] fades it in under a finger. */
    fun BackdropEffectScope.effects(press: Float = 1f, reach: Float = 1f, corner: Float = 0f) {
        if (mode == GlassMode.OFF) return
        if (mode == GlassMode.LIGHT) { blur(6.dp.toPx()); return }
        if (mode == GlassMode.OPTIMISED) return quickGlass(this@AdaptiveGlass, corner, light())
        if (measured) return measuredGlass(this@AdaptiveGlass, corner, light())
        colorControls(brightness = look.brightness, contrast = 1f, saturation = look.saturation)
        if (look.blur > 0.2f) blur(look.blur.dp.toPx())
        // The bevel cannot be wider than half the pane.
        val bevel = (look.bevel.dp.toPx() * reach).coerceAtMost(size.minDimension / 2)
        lens(bevel * press, look.refraction.dp.toPx() * reach * press, look.dome, look.prism)
    }

    val tint: Color = run {
        val own = pane ?: if (isLight) Color(0xFFFAFAFA) else Color(0xFF141416)
        val toned = if (stain == null) own else lerp(own, stain, look.stain * if (isLight) 0.45f else 0.7f)
        if (mode == GlassMode.OFF) return@run (if (isLight) lerp(toned, Color.Black, 0.03f) else lerp(toned, Color.White, 0.07f)).copy(alpha = 1f)
        toned.copy(alpha = (look.tint + (if (plain) 0.22f else 0f) + if (isLight) 0.08f else 0f).coerceIn(0f, 1f))
    }
    /** The measured shader tones the glass itself, so only a stain is left to lay on it. */
    val drawSurface: DrawScope.() -> Unit = {
        if (!measured && !quick) drawRect(tint) else {
            if (pane != null) drawRect(pane.copy(alpha = 0.3f))
            if (stain != null) drawRect(stain.copy(alpha = look.stain * 0.35f))
        }
    }

    /** What the selection does to the bar under it while it is lifted. */
    fun BackdropEffectScope.selection(lift: Float) {
        val strength = (look.refraction / if (look.measured) 32f else 24f).coerceIn(0.6f, 2f)
        if (mode == GlassMode.OFF) return
        if (look.measured && measuredGlassSupported) measuredLens(lift, strength)
        else lens(10.dp.toPx() * lift, 14.dp.toPx() * lift * strength, chromaticAberration = true)
    }

    fun highlight(alpha: Float = 1f): Highlight {
        val base = Highlight.Default
        val strength = if (measured || quick) 0f else look.rim * alpha
        val style = base.style
        return base.copy(
            width = base.width * strength.coerceIn(1f, 2f), alpha = (base.alpha * strength).coerceIn(0f, 1f),
            style = if (style is HighlightStyle.Default) style.copy(angle = light()) else style,
        )
    }

    fun shadow(): Shadow = Shadow(radius = (if (plain) 8.dp else 14.dp) * look.shadow.coerceAtLeast(0.1f), color = Color.Black.copy(alpha = (0.12f * look.shadow).coerceIn(0f, 0.5f)))

    fun with(accent: Color, isLight: Boolean) = AdaptiveGlass(isLight, accent, look, stain, light, pane, mode)
}

val LocalGlass = staticCompositionLocalOf { AdaptiveGlass(isLight = false, accent = Color.White, look = GlassLook()) }

/** The angle of the rim light: fixed, or following gravity when the look asks for it. */
@Composable
fun rememberRimLight(follow: Boolean): () -> Float {
    val angle = remember { mutableFloatStateOf(45f) }
    val context = LocalContext.current
    DisposableEffect(follow) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val gravity = if (follow) sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) else null
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                // Sideways lean swings the light most; a nod moves it a little. Smoothed, and still at rest.
                val target = 45f + event.values[0] * 14f + (event.values[1] - 6f) * 5f
                val next = angle.floatValue + (target - angle.floatValue) * 0.16f
                if (abs(next - angle.floatValue) > 0.15f) angle.floatValue = next
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (gravity != null) sensors.registerListener(listener, gravity, SensorManager.SENSOR_DELAY_UI) else angle.floatValue = 45f
        onDispose { sensors.unregisterListener(listener) }
    }
    return remember { { angle.floatValue } }
}

/** Records a page for the glass over it, only while there is glass to read it: the copy costs a second drawing of everything. */
fun Modifier.recordFor(backdrop: LayerBackdrop, needed: Boolean): Modifier = if (needed) layerBackdrop(backdrop) else this

/** A pane of glass over [backdrop]. [reach] is how deep the bent edge runs: small panes want a shallow one. */
@Composable
fun Modifier.glass(
    backdrop: Backdrop,
    glass: AdaptiveGlass = LocalGlass.current,
    shape: Shape = Capsule(),
    reach: Float = 0.7f,
    tint: Color? = null,
    corner: Float = 0f,
    scale: () -> Float = { 1f },
): Modifier = if (glass.mode == GlassMode.OFF) graphicsLayer { val s = scale(); scaleX = s; scaleY = s }.clip(shape).background(glass.tint).then(if (tint != null) Modifier.background(tint) else Modifier) else drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = { with(glass) { effects(reach = reach, corner = corner) } },
    highlight = { glass.highlight() },
    shadow = { glass.shadow() },
    layerBlock = { val s = scale(); scaleX = s; scaleY = s },
    onDrawSurface = { if (tint != null) drawRect(tint) else glass.drawSurface(this) },
)

/** A pressable pane that swells under the finger, on the measured iOS press spring. */
@Composable
fun GlassButton(
    label: String,
    backdrop: Backdrop,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    glass: AdaptiveGlass = LocalGlass.current,
    tint: Color? = null,
    reach: Float = 0.5f,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 1f + 0.12f * glass.look.jelly else 1f, spring(dampingRatio = 0.63f, stiffness = 511f))
    Box(
        modifier
            .glass(backdrop, glass, Capsule(), reach, tint, scale = { scale })
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
        content = content,
    )
}
