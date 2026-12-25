/*
 * The optics follow "Apple Music, Made by Code" by Travis Fischer
 * (https://github.com/transitive-bullshit/apple-music-effect, MIT): a dome of oil with the
 * profile H (1 - crown r^2 - shoulder r^4)(1 - rho^flat)^edge, whose footprint grows from a
 * circle into a squircle, refracted per wavelength so its steep rim splits into a spectrum.
 * Rewritten for AGSL with two pictures: the dome carries the new cover in over the old one.
 */
package com.halo.music.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ShaderBrush

val oilLensSupported: Boolean get() = Build.VERSION.SDK_INT >= 33

private const val OIL = """
uniform shader under;
uniform shader over;
uniform float2 size;
uniform float p;      // how far the dome has spread, 0..1
uniform float time;   // seconds, for the ripples

const float DEPTH = 0.42;

float footprint(float2 q, float n) {
    q = abs(q) + 1e-5;
    return pow(pow(q.x, n) + pow(q.y, n), 1.0 / n);
}

// The oil's height at q (the cover spans -1..1), for a dome of radius R.
float oil(float2 q, float R, float n, float H, float settle) {
    float rho = footprint(q, n) / R;
    float r = length(q) / R;
    float h = 0.0;
    if (rho < 1.0) {
        float crown = mix(0.55, 0.10, settle);
        float shoulder = mix(0.28, 0.05, settle);
        float level = mix(5.0, 26.0, settle);
        float edge = mix(0.55, 0.35, settle);
        h = H * max(0.05, 1.0 - crown * r * r - shoulder * r * r * r * r) * pow(1.0 - pow(rho, level), edge);
    }
    // The displaced oil leaves as rings outside the rim.
    float out1 = max(0.0, rho - 1.0) * R;
    float ring = exp(-out1 * 5.0) * step(1.0, rho) * (1.0 - settle);
    return h + 0.018 * ring * sin(out1 * 26.0 - time * 9.0);
}

half4 main(float2 xy) {
    float2 q = (xy / size) * 2.0 - 1.0;
    float grow = smoothstep(0.0, 1.0, p);
    float R = mix(0.02, 1.75, grow);
    float n = mix(2.0, 3.3, smoothstep(0.15, 0.7, p));
    float settle = smoothstep(0.45, 1.0, p);
    float H = 0.62 * smoothstep(0.0, 0.12, p) * (1.0 - smoothstep(0.55, 1.0, p));

    float e = 0.006;
    float h = oil(q, R, n, H, settle);
    float2 slope = float2(
        oil(q + float2(e, 0.0), R, n, H, settle) - oil(q - float2(e, 0.0), R, n, H, settle),
        oil(q + float2(0.0, e), R, n, H, settle) - oil(q - float2(0.0, e), R, n, H, settle)) / (2.0 * e);
    // Oil meets glass at a contact angle: past it the surface gets no steeper.
    float steep = length(slope);
    slope *= min(1.0, 2.2 / max(steep, 1e-4));
    float3 N = normalize(float3(-slope, 1.0));

    float rho = footprint(q, n) / R;
    float inside = 1.0 - smoothstep(0.985, 1.005, rho);

    // Seven wavelengths, violet to red, each bent by its own index (Cauchy, around 1.47).
    float3 sum = float3(0.0);
    float3 total = float3(0.0);
    for (int i = 0; i < 7; i++) {
        float t = float(i) / 6.0;
        float um = mix(0.42, 0.68, t);
        float ior = 1.405 + 0.0195 / (um * um);
        float3 ray = refract(float3(0.0, 0.0, -1.0), N, 1.0 / ior);
        float2 hit = q + ray.xy / max(-ray.z, 0.15) * (DEPTH + h);
        float2 at = clamp((hit * 0.5 + 0.5) * size, float2(1.0), size - 1.0);
        float3 weight = max(float3(0.0), float3(
            1.0 - abs(t - 0.88) * 2.6 + 0.35 * max(0.0, 1.0 - t * 6.0),
            1.0 - abs(t - 0.50) * 3.0,
            1.0 - abs(t - 0.16) * 3.2));
        float3 color = mix(float3(under.eval(at).rgb), float3(over.eval(at).rgb), inside);
        sum += color * weight;
        total += weight;
    }
    float3 color = sum / total;

    // The studio in the surface: a softbox above, and walls that only steep oil can see.
    float3 light = normalize(float3(-0.35, -0.65, 0.75));
    float glint = pow(max(dot(N, light), 0.0), 60.0);
    float fresnel = pow(1.0 - N.z, 3.0);
    float live = 1.0 - smoothstep(0.75, 1.0, p);
    color += live * (0.55 * glint * step(0.02, steep) + 0.35 * fresnel);
    return half4(half3(clamp(color, 0.0, 1.0)), 1.0);
}
"""

@RequiresApi(33)
private class OilPainter(under: Bitmap, over: Bitmap) {
    private val pictures = listOf(under, over).map { it to BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    private val shader = RuntimeShader(OIL)
    val brush = ShaderBrush(shader)

    fun update(width: Float, height: Float, progress: Float, time: Float) {
        pictures.forEach { (bitmap, picture) ->
            // Centre-crop, as the cover behind it is drawn.
            val scale = maxOf(width / bitmap.width, height / bitmap.height)
            picture.setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate((width - bitmap.width * scale) / 2, (height - bitmap.height * scale) / 2)
            })
        }
        shader.setInputShader("under", pictures[0].second)
        shader.setInputShader("over", pictures[1].second)
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("p", progress)
        shader.setFloatUniform("time", time)
    }
}

/** [over] arriving on [under] through a spreading lens of oil. [progress] is read while drawing. */
@RequiresApi(33)
@Composable
fun OilLens(under: Bitmap, over: Bitmap, progress: () -> Float, time: () -> Float, modifier: Modifier = Modifier) {
    // AGSL samples through the GPU canvas; hardware bitmaps are fine there.
    val painter = remember(under, over) { OilPainter(under, over) }
    Canvas(modifier) {
        painter.update(size.width, size.height, progress().coerceIn(0f, 1f), time())
        drawRect(painter.brush)
    }
}
