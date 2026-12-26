/*
 * Converted from Dm-code-prog/liquid-glass (https://github.com/Dm-code-prog/liquid-glass),
 * src/tab-bar/shader.ts, src/core/glsl.ts and src/tab-bar/metrics.ts.
 * MIT License, Copyright (c) 2026 Dimitry Kozlov.
 *
 * GLSL to AGSL, split in two because Android draws the bar and its lens as separate layers:
 * GLASS is glass() with its tone, bent rim and lit edge; LENS is the lifted lens. All numbers
 * are points, measured by that project on Apple's own bar in the iOS 26.5 simulator.
 */
package com.halo.music.glass

import android.os.Build
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.runtimeShaderEffect

internal val measuredGlassSupported: Boolean get() = Build.VERSION.SDK_INT >= 33

private const val SHAPES = """
uniform shader content;
uniform float2 size;     // px
uniform float2 offset;   // px, where the layer's picture starts
uniform float dpr;

const float3 LUMA = float3(0.2126, 0.7152, 0.0722);
const float SMOOTH = 0.72;

float3 look(float2 q) { return float3(content.eval(clamp(q * dpr, float2(0.5), size - 0.5) - offset).rgb); }

// Apple's capsule: how far outside it a point is, and the way out. Its ends ease into the long sides.
float3 shape(float2 p, float2 halves) {
    float r = min(halves.x, halves.y);
    float2 a = abs(p);
    float2 q = a - (halves - r);
    float sd = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
    float2 n = (q.x > 0.0 && q.y > 0.0) ? normalize(q) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
    float xi = min(SMOOTH, (halves.x - r) / r);
    if (xi > 0.01) {
        float beta = radians(45.0 * xi);
        float from = halves.x - a.x;
        float leave = (1.0 + xi) * r;
        float join = r - r * sin(beta);
        if (from > join && from < leave) {
            float span = leave - join;
            float k = r * tan(beta * 0.5) * cos(beta) / span;
            float at = (leave - from) / span;
            float t = at;
            for (int i = 0; i < 4; i++) {
                float f = (1.0 - k) * (2.0 * t - t * t - t * t * t) + t * t * t - at;
                float df = (1.0 - k) * (2.0 - 2.0 * t - 3.0 * t * t) + 3.0 * t * t;
                t = clamp(t - f / df, 0.0, 1.0);
            }
            float deep = r * (1.0 - cos(beta));
            float slope = 3.0 * deep * t * t / (span * ((1.0 - k) * (2.0 - 2.0 * t - 3.0 * t * t) + 3.0 * t * t));
            float level = inversesqrt(1.0 + slope * slope);
            float eased = (deep * t * t * t - (halves.y - a.y)) * level;
            if (eased > sd) { sd = eased; n = float2(slope * level, level); }
        }
    }
    return float3(sd, n * sign(p + 1e-6));
}
"""

private const val GLASS = SHAPES + """
uniform float3 warp;     // the rim: how deep it bends, how far at the edge, how it falls off
uniform float light;     // 1 light glass, 0 dark
uniform float open;      // scales how much of the page comes through
uniform float chroma;    // and how much of its colour
uniform float rim;
uniform float2 sun;      // where the rim light comes from
uniform float corner;    // a rounded pane's corner, or 0 for a capsule

float3 pane(float2 p, float2 halves) {
    if (corner <= 0.0 || corner >= min(halves.x, halves.y)) return shape(p, halves);
    float2 q = abs(p) - (halves - corner);
    float sd = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - corner;
    float side = clamp(0.5 + (q.x - q.y) / (2.0 * corner), 0.0, 1.0);
    float2 n = (q.x > 0.0 && q.y > 0.0) ? normalize(q) : normalize(float2(side, 1.0 - side));
    return float3(sd, n * sign(p + 1e-6));
}

half4 main(float2 xy) {
    float2 q = (xy + offset) / dpr;
    float2 whole = size / dpr;
    float2 halves = whole * 0.5;
    float3 edge = pane(q - halves, halves);
    float depth = -edge.x;

    // The page's mean brightness, 0..255, from three places under the pane.
    float mean = 0.0;
    for (int i = 0; i < 3; i++) {
        float x = (float(i) + 0.5) / 3.0;
        mean += dot(look(whole * float2(x, i == 1 ? 0.7 : 0.3)), LUMA);
    }
    mean *= 255.0 / 3.0;

    // What the glass adds and lets through by that brightness (TONE and CHROMA in metrics.ts, as straight runs).
    float addDark = mean < 72.0 ? 18.0 : mix(18.0, 87.0, clamp((mean - 72.0) / 168.0, 0.0, 1.0));
    float gainDark = mean < 76.0 ? mix(0.243, 0.376, mean / 76.0) : mix(0.376, 0.094, clamp((mean - 76.0) / 164.0, 0.0, 1.0));
    float addLight = mix(161.0, 223.0, clamp((mean - 45.0) / 210.0, 0.0, 1.0));
    float gainLight = mean < 128.0 ? mix(0.215, 0.301, clamp((mean - 45.0) / 83.0, 0.0, 1.0)) : mix(0.301, 0.117, clamp((mean - 128.0) / 127.0, 0.0, 1.0));
    float add = mix(addDark, addLight, light) / 255.0;
    float gain = mix(gainDark, gainLight, light) * open;
    float keep = mix(0.72 - 0.0012 * mean, 0.28 + 0.0018 * mean, light) * chroma;

    // The rim bends the page: at the very edge it shows what lies well inside.
    // Away from it nothing is bent, which is most of the pane.
    float fall = depth >= warp.x ? 0.0 : pow(clamp(1.0 - depth / warp.x, 0.0, 1.0), warp.z);
    float3 behind = fall <= 0.0 ? float3(content.eval(xy).rgb) : look(q + edge.yz * fall * warp.y);
    float luma = dot(behind, LUMA);
    float3 color = clamp(add + gain * luma + keep * (behind - luma), 0.0, 1.0);

    // The lit edge: a hairline a point wide, brightest where it faces along the light.
    float line = step(0.0, depth) * step(depth, 1.0) * (1.0 - 0.709 * depth);
    float most = max(color.r, max(color.g, color.b));
    float2 lamp = mix(float2(0.1012, 0.3116), float2(0.651, -0.64), light);
    float3 white = max(float3(0.0), lamp.x + lamp.y * color);
    float3 tinted = max(0.0, lamp.x + lamp.y * most) * color / max(most, 0.004);
    color += rim * line * 1.41421 * abs(dot(edge.yz, sun)) * mix(tinted, white, light);
    return half4(half3(clamp(color, 0.0, 1.0)), 1.0);
}
"""

private const val LENS = SHAPES + """
uniform float lift;      // 0 a flat capsule, 1 a lens
uniform float strength;

half4 main(float2 xy) {
    float2 q = (xy + offset) / dpr;
    float2 halves = size / dpr * 0.5;
    float2 local = q - halves;
    float3 edge = shape(local, halves);
    float depth = -edge.x;
    float2 way = edge.yz;
    if (lift <= 0.001) return content.eval(xy);

    // Behind the lens is seen from further out, but its very rim looks in at itself: one closed, rounded curve.
    float2 oval = normalize(local / (halves * halves) + 1e-6);
    float2 outward = normalize(mix(way, oval, 0.92));
    float risen = smoothstep(0.0, 1.0, pow(clamp(depth / 5.04, 0.0, 1.0), 1.3));
    float far = mix(-4.87, 3.57, risen) * (1.0 - smoothstep(6.92, 14.4, depth));
    // And what lies on the bar is seen from further in, as a round bevel bends light.
    float t = clamp(1.0 - depth / 10.93, 0.0, 1.0);
    float slope = 7.24 * t / sqrt(1.1835 - t * t);
    float2 aim = normalize(mix(way, normalize(local + 1e-6), 0.363));
    float2 back = q + (outward * far - aim * slope) * lift * strength;

    // Near the rim it spreads into a spectrum along it, red bent more than green and blue less.
    float2 along = float2(outward.y, -outward.x) * 1.78 * strength;
    float fan = clamp(1.57 - depth / 8.4, 0.0, 1.3) * lift;
    float3 seen = float3(0.0);
    if (fan > 0.0) {
        seen += float3(0.21, 0.07, 0.0) * look(back - 2.0 * along);
        seen += float3(0.32, 0.14, 0.105) * look(back - along);
        seen += float3(0.105, 0.14, 0.32) * look(back + along);
        seen += float3(0.0, 0.07, 0.21) * look(back + 2.0 * along);
        seen *= fan;
    }
    float3 middle = float3(1.0) - fan * float3(0.635, 0.42, 0.635);
    float2 part = (outward * far - aim * slope) * 0.09 * lift * strength;
    seen += middle * float3(look(back + part).r, look(back).g, look(back - part).b);

    // Its veil of light, and the hairline half a point in, tinged green above and below.
    seen = mix(seen, float3(0.7216), mix(0.092, 0.126, smoothstep(0.0, 12.0, depth)) * 0.5 * lift);
    float line = exp(-pow((depth - 0.45) / 0.38, 2.0));
    float upright = way.y * way.y;
    float3 glint = mix(float3(1.0), float3(0.5, 1.0, 0.85), upright);
    float lightness = 0.2 * abs(way.x + way.y) + 0.28 + 0.17 * upright;
    float3 lacking = max(seen.r, max(seen.g, seen.b)) - seen;
    seen = mix(seen, float3(1.0) - 0.7 * lacking, lift * line * lightness * glint);
    return half4(half3(clamp(seen, 0.0, 1.0)), 1.0);
}
"""

/** The bar's glass. [corner] is in px; 0 means a capsule. */
internal fun BackdropEffectScope.measuredGlass(glass: AdaptiveGlass, corner: Float, sun: Float) {
    val look = glass.look
    if (look.blur > 0.2f) blur(look.blur.dp.toPx())
    val angle = Math.toRadians(sun.toDouble())
    runtimeShaderEffect("MeasuredGlass", GLASS, "content") {
        setFloatUniform("size", size.width, size.height)
        setFloatUniform("offset", -padding, -padding)
        setFloatUniform("dpr", density)
        setFloatUniform("warp", look.bevel.coerceAtLeast(1f), -look.refraction, 1f)
        setFloatUniform("light", if (glass.isLight) 1f else 0f)
        // At the default tint this is the measured glass; less tint lets more of the page through.
        setFloatUniform("open", (1f + (0.6f - look.tint) * 2f).coerceIn(0.2f, 2.6f))
        setFloatUniform("chroma", look.saturation / 2f)
        setFloatUniform("rim", look.rim)
        setFloatUniform("sun", kotlin.math.cos(angle).toFloat(), kotlin.math.sin(angle).toFloat())
        setFloatUniform("corner", corner / density)
    }
}

private const val QUICK = """
uniform shader content;
uniform float2 size;
uniform float2 offset;
uniform float dpr;
uniform float corner;
uniform float2 warp;     // how wide the bent rim is, and how far it looks inward
uniform float2 sun;
uniform float rim;
uniform float4 tint;
uniform float chroma;

half4 main(float2 xy) {
    float2 p = (xy + offset - size * 0.5) / dpr;
    float2 halves = size / dpr * 0.5;
    float r = corner <= 0.0 ? min(halves.x, halves.y) : min(corner, min(halves.x, halves.y));
    float2 q = abs(p) - (halves - r);
    float2 out2 = max(q, float2(0.0));
    float reach = length(out2);
    float depth = r - reach - min(max(q.x, q.y), 0.0);
    float2 way = (reach > 0.001 ? out2 / reach : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0))) * sign(p + 1e-6);
    float t = clamp(1.0 - depth / warp.x, 0.0, 1.0);
    float2 at = clamp(xy + offset - way * t * t * warp.y * dpr, float2(0.5), size - 0.5) - offset;
    float3 c = float3(content.eval(at).rgb);
    float luma = dot(c, float3(0.2126, 0.7152, 0.0722));
    c = mix(float3(luma), c, chroma);
    c = mix(c, tint.rgb, tint.a);
    float line = step(0.0, depth) * clamp(1.6 - depth, 0.0, 1.0);
    c += rim * line * (0.10 + 0.42 * abs(dot(way, sun)));
    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
}
"""

/**
 * Glass for middling phones: a small blur, then one look at the page per pixel where the measured
 * shader takes four and works out Apple's exact curve. It still bends at the rim and catches the light.
 */
internal fun BackdropEffectScope.quickGlass(glass: AdaptiveGlass, corner: Float, sun: Float) {
    val look = glass.look
    blur(look.blur.coerceIn(2f, 5f).dp.toPx())
    if (!measuredGlassSupported) return
    val angle = Math.toRadians(sun.toDouble())
    runtimeShaderEffect("QuickGlass", QUICK, "content") {
        setFloatUniform("size", size.width, size.height)
        setFloatUniform("offset", -padding, -padding)
        setFloatUniform("dpr", density)
        setFloatUniform("corner", corner / density)
        setFloatUniform("warp", (look.bevel * 1.2f).coerceIn(6f, 16f), (look.refraction * 0.7f).coerceAtMost(26f))
        setFloatUniform("sun", kotlin.math.cos(angle).toFloat(), kotlin.math.sin(angle).toFloat())
        setFloatUniform("rim", look.rim * if (glass.isLight) 0.9f else 0.6f)
        glass.tint.let { setFloatUniform("tint", it.red, it.green, it.blue, (it.alpha - 0.18f).coerceIn(0.1f, 0.9f)) }
        setFloatUniform("chroma", look.saturation.coerceIn(1f, 1.8f))
    }
}

/** The selection under a finger. */
internal fun BackdropEffectScope.measuredLens(lift: Float, strength: Float) =
    runtimeShaderEffect("MeasuredLens", LENS, "content") {
        setFloatUniform("size", size.width, size.height)
        setFloatUniform("offset", -padding, -padding)
        setFloatUniform("dpr", density)
        setFloatUniform("lift", lift.coerceIn(0f, 1f))
        setFloatUniform("strength", strength)
    }
