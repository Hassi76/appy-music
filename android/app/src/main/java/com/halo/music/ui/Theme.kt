package com.halo.music.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.halo.music.R
import com.halo.music.glass.AdaptiveGlass
import com.halo.music.glass.GlassMode
import com.halo.music.glass.LocalGlass
import com.halo.music.glass.rememberRimLight
import com.halo.music.library.Settings

@Immutable
data class Palette(
    val dark: Boolean,
    val page: Color,
    val card: Color,
    val field: Color,
    val text: Color,
    val dim: Color,
    val line: Color,
    val accent: Color,
)

private val Dark = Palette(true, Color.Black, Color(0xFF1C1C1E), Color(0xFF1F1F22), Color.White,
    Color(0x99EBEBF5), Color(0x33FFFFFF), Color(0xFFFF375F))
private val Light = Palette(false, Color.White, Color(0xFFF2F2F7), Color(0xFFEDEDF0), Color.Black,
    Color(0x993C3C43), Color(0x1F000000), Color(0xFFFF2D55))

val LocalPalette = staticCompositionLocalOf { Dark }
val LocalBlurEdges = staticCompositionLocalOf { true }
/** Animations are off: things appear rather than arrive. */
val LocalCalm = staticCompositionLocalOf { false }
val palette: Palette @Composable @ReadOnlyComposable get() = LocalPalette.current

private val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_semibold, FontWeight.Bold),
)

object Type {
    private fun style(size: Int, weight: FontWeight, tracking: Double = -0.012, line: Double = 1.22) =
        TextStyle(fontFamily = Inter, fontSize = size.sp, fontWeight = weight, letterSpacing = tracking.em, lineHeight = (size * line).sp)

    val Hero = style(33, FontWeight.Bold, -0.028)
    val Title = style(21, FontWeight.Bold, -0.02)
    val Headline = style(17, FontWeight.SemiBold)
    val Body = style(16, FontWeight.Normal)
    val Callout = style(14, FontWeight.Normal, -0.006)
    val Caption = style(12, FontWeight.Normal, 0.0)
    val Overline = style(11, FontWeight.SemiBold, 0.02)
    val Tab = style(10, FontWeight.SemiBold, 0.0)
    val Lyric = style(29, FontWeight.Bold, -0.024, 1.24)
}

@Composable
fun HaloTheme(settings: Settings, stain: Color?, accent: Color? = null, content: @Composable () -> Unit) {
    val look = settings.glass
    val dark = when (settings.theme) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val paints = settings.paints
    val plain = remember(dark, paints) {
        fun paint(name: String, plain: Color) = paints[name]?.let { Color(it.toInt()) } ?: plain
        val page = paints["page"]?.let { Color(it.toInt()) }
        // A page of the listener's own colour decides for itself whether it is a dark one.
        val base = if (page == null) (if (dark) Dark else Light) else if (page.luminance() < 0.35f) Dark else Light
        val text = paint("text", base.text)
        base.copy(page = page ?: base.page, card = paint("card", base.card), field = paint("field", base.field), text = text,
            dim = text.copy(alpha = 0.6f), line = text.copy(alpha = 0.18f), accent = paint("accent", base.accent))
    }
    val colors = remember(plain, accent) { if (accent == null) plain else plain.copy(accent = if (plain.dark) accent else androidx.compose.ui.graphics.lerp(accent, Color.Black, 0.3f)) }
    val pane = paints["glass"]?.let { Color(it.toInt()) }
    val mode = when { settings.glassMode == 2 -> GlassMode.OFF; settings.glassMode == 1 -> GlassMode.LIGHT; else -> GlassMode.FULL }
    val light = rememberRimLight(look.tilt && mode == GlassMode.FULL)
    val glass = remember(colors, look, stain, pane, mode) { AdaptiveGlass(!colors.dark, colors.accent, look, stain, light, pane, mode) }
    CompositionLocalProvider(LocalPalette provides colors, LocalGlass provides glass, LocalCalm provides settings.reduceMotion, LocalBlurEdges provides settings.blurEdges, content = content)
}

/** A page laid on artwork colour is always dark, whatever the phone is set to. */
@Composable
fun OnArtwork(content: @Composable () -> Unit) {
    val outer = LocalGlass.current
    val colors = Dark.copy(dim = Color.White.copy(alpha = 0.64f), line = Color.White.copy(alpha = 0.16f), accent = Color.White)
    val glass = remember(outer) { outer.with(accent = Color.White, isLight = false) }
    CompositionLocalProvider(LocalPalette provides colors, LocalGlass provides glass, content = content)
}
