package com.halo.music.glass

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/** A blur that grows down the picture, sampled on a spiral and turned per pixel so no pattern shows. */
private const val MELT = """
uniform shader content;
uniform float2 size;
uniform float radius;   // px at full strength
uniform float start;    // where the melt starts and is complete, as parts of the height
uniform float finish;
uniform float whole;    // 0..1, blur everywhere

float hash(float2 p) { return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453); }

half4 main(float2 xy) {
    float melt = max(smoothstep(start, finish, xy.y / size.y), whole);
    float r = radius * melt;
    if (r < 0.75) return content.eval(xy);
    float turn = hash(xy) * 6.2831853;
    half4 sum = half4(0.0);
    float total = 0.0;
    for (int i = 0; i < 12; i++) {
        float k = (float(i) + 0.5) / 12.0;
        float a = float(i) * 2.3999632 + turn;
        float w = exp(-2.2 * k);
        float2 at = clamp(xy + r * sqrt(k) * float2(cos(a), sin(a)), float2(0.5), size - 0.5);
        sum += content.eval(at) * half(w);
        total += w;
    }
    return sum / half(total);
}
"""

/** Melts the lower part of what it is put on; [all] spreads the blur over the whole of it. */
@Composable
fun Modifier.melt(strength: Float, all: () -> Float, from: Float = 0.5f, to: Float = 0.84f): Modifier {
    if (strength <= 0.01f) return this
    if (Build.VERSION.SDK_INT < 33) return if (all() > 0.05f) blur((22 * strength * all()).dp) else this
    val shader = remember { RuntimeShader(MELT) }
    return graphicsLayer {
        // Fully blurred, the platform's own blur does it for a fraction of the cost: it works on a shrunken copy.
        val spread = all()
        if (spread > 0.02f) {
            val r = (34.dp.toPx() * strength * spread).coerceAtLeast(0.5f)
            renderEffect = RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP).asComposeRenderEffect()
            clip = true
            return@graphicsLayer
        }
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("radius", 38.dp.toPx() * strength)
        shader.setFloatUniform("start", from)
        shader.setFloatUniform("finish", to)
        shader.setFloatUniform("whole", all())
        renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
        clip = true
    }
}

/**
 * A strip of [backdrop] that is blurred at one edge and clear at the other, so a list slides
 * under a page's title, or under the dock, instead of being cut off by it.
 */
@Composable
fun Modifier.blurEdge(backdrop: com.kyant.backdrop.Backdrop, page: Color, atTop: Boolean): Modifier {
    val glass = LocalGlass.current
    val solid = listOf(page, page.copy(alpha = 0.88f), page.copy(alpha = 0f))
    if (glass.mode != GlassMode.FULL) return drawBehind {
        drawRect(Brush.verticalGradient(if (atTop) solid else solid.reversed()))
    }
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val fade = listOf(Color.Black, Color.Black, Color.Transparent)
        drawRect(Brush.verticalGradient(if (atTop) fade else fade.reversed()), blendMode = BlendMode.DstIn)
    }.drawBackdrop(
        backdrop = backdrop, shape = { RectangleShape }, effects = { blur(13.dp.toPx()) },
        highlight = null, shadow = null, onDrawSurface = { drawRect(page.copy(alpha = 0.46f)) },
    )
}
