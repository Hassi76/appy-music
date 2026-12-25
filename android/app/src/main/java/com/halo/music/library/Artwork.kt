package com.halo.music.library

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import com.halo.music.HaloApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** Two colours pulled from a cover: a deep one to lay a page on, and a lively one. */
data class CoverColors(val base: Color, val vivid: Color)

/** Cover art out of the files themselves, cached at the few sizes the app draws. */
class Artwork(private val context: Context) {
    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 6).coerceAtMost(96L shl 20).toInt(),
    ) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** Albums with no cover, so a scroll does not reopen their files. */
    private val missing = ConcurrentHashMap.newKeySet<Long>()
    private val colors = ConcurrentHashMap<Long, CoverColors>()
    private val gate = Semaphore(4)

    fun cached(song: Song?, px: Int): Bitmap? = song?.let { cache.get("${it.albumId}@$px") }

    /** Covers on disk, and a fresh start for the ones in memory. */
    fun clear() {
        cache.evictAll()
        java.io.File(context.cacheDir, "art").listFiles().orEmpty().forEach { it.delete() }
    }

    /** Smaller Covers trims the big sizes; list thumbnails are small already. */
    private fun decoded(px: Int) = if (px > THUMB && HaloApp.get().store.data.value.settings.smallCovers) px * 11 / 20 else px

    suspend fun load(song: Song?, px: Int): Bitmap? {
        if (song == null || song.albumId in missing) return null
        cached(song, px)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                cached(song, px) ?: if (song.remoteId != null) remote(song, px) else runCatching {
                    context.contentResolver.loadThumbnail(song.uri, decoded(px).let { Size(it, it) }, null)
                }.getOrNull()?.also { cache.put("${song.albumId}@$px", it) }
                    ?: run { if (song.remoteId == null) missing += song.albumId; null }
            }
        }
    }

    /** An online cover, kept on disk. A failure is not remembered: the network may come back. */
    private fun remote(song: Song, px: Int): Bitmap? = runCatching {
        val file = java.io.File(context.cacheDir, "art/${com.halo.music.online.Sources.fileName(song.remoteId!!)}").apply { parentFile!!.mkdirs() }
        if (!file.exists()) {
            val url = song.thumb!!.replace(Regex("=w\\d+-h\\d+"), "=w1000-h1000")
            val part = java.io.File(file.path + ".part")
            // A source's own covers need its sign-in, which is added on the way out and never kept.
            val stream = if (url.startsWith("src:")) HaloApp.get().sources.coverUrl(url)!!.inputStream else java.net.URL(url).openStream()
            stream.use { input -> part.outputStream().use(input::copyTo) }
            part.renameTo(file)
        }
        android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(file)) { decoder, info, _ ->
            val scale = decoded(px).toFloat() / minOf(info.size.width, info.size.height)
            if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
        }
    }.getOrNull()?.also { cache.put("${song.albumId}@$px", it) }

    suspend fun colorsOf(song: Song?): CoverColors {
        if (song == null) return FALLBACK
        colors[song.albumId]?.let { return it }
        val bitmap = load(song, THUMB) ?: return placeholderColors(song.album)
        return withContext(Dispatchers.Default) {
            runCatching { extract(bitmap) }.getOrDefault(FALLBACK).also { colors[song.albumId] = it }
        }
    }

    private val meshes = ConcurrentHashMap<Long, List<Color>>()

    /** Four colours for a gradient: the cover's quarters, made a little richer. */
    suspend fun meshOf(song: Song): List<Color> {
        meshes[song.albumId]?.let { return it }
        val bitmap = load(song, THUMB)
        if (bitmap == null) return placeholderColors(song.album).let { listOf(it.base, it.vivid, it.base, it.vivid) }
        return withContext(Dispatchers.Default) {
            val small = Bitmap.createScaledBitmap(bitmap.copy(Bitmap.Config.ARGB_8888, false), 16, 16, true)
            listOf(0 to 0, 8 to 0, 0 to 8, 8 to 8).map { (x0, y0) ->
                // The most colourful few pixels of each quarter, averaged: a plain mean goes muddy.
                val hsv = FloatArray(3)
                val best = (0 until 64).map { small.getPixel(x0 + it % 8, y0 + it / 8) }
                    .sortedByDescending { android.graphics.Color.colorToHSV(it, hsv); hsv[1] * (0.35f + hsv[2]) }.take(14)
                val mean = android.graphics.Color.rgb(best.sumOf { android.graphics.Color.red(it) } / 14, best.sumOf { android.graphics.Color.green(it) } / 14, best.sumOf { android.graphics.Color.blue(it) } / 14)
                android.graphics.Color.colorToHSV(mean, hsv)
                hsv[1] = (hsv[1] * 1.2f).coerceAtMost(0.85f); hsv[2] = hsv[2].coerceIn(0.22f, 0.74f)
                Color(android.graphics.Color.HSVToColor(hsv))
            }.also { meshes[song.albumId] = it }
        }
    }

    /** A 12-step hue histogram, weighted toward saturated mid-tones. */
    private fun extract(source: Bitmap): CoverColors {
        val software = source.copy(Bitmap.Config.ARGB_8888, false)
        val small = Bitmap.createScaledBitmap(software, 24, 24, true)
        val weight = FloatArray(12)
        val sums = Array(12) { FloatArray(3) }
        val hsv = FloatArray(3)
        val grey = FloatArray(3)
        for (y in 0 until 24) for (x in 0 until 24) {
            val p = small.getPixel(x, y)
            android.graphics.Color.colorToHSV(p, hsv)
            val r = android.graphics.Color.red(p) / 255f
            val g = android.graphics.Color.green(p) / 255f
            val b = android.graphics.Color.blue(p) / 255f
            grey[0] += r; grey[1] += g; grey[2] += b
            val w = hsv[1] * hsv[1] * (1f - kotlin.math.abs(hsv[2] - 0.6f))
            val bin = (hsv[0] / 30f).toInt() % 12
            weight[bin] += w
            sums[bin][0] += r * w; sums[bin][1] += g * w; sums[bin][2] += b * w
        }
        val best = weight.indices.maxBy { weight[it] }
        val mean = Color(grey[0] / 576f, grey[1] / 576f, grey[2] / 576f)
        val vivid = if (weight[best] > 12f) {
            Color(sums[best][0] / weight[best], sums[best][1] / weight[best], sums[best][2] / weight[best])
        } else mean
        return CoverColors(base = vivid.withValue(0.42f), vivid = vivid.withValue(0.85f))
    }

    companion object {
        const val THUMB = 160
        const val CARD = 480
        const val FULL = 1200
        val FALLBACK = CoverColors(Color(0xFF3A3A42), Color(0xFFB8B8C2))

        /** A stable colour pair for an album with no cover. */
        fun placeholderColors(seed: String): CoverColors {
            val hue = ((seed.hashCode() and 0x7fffffff) % 360).toFloat()
            return CoverColors(Color.hsv(hue, 0.45f, 0.42f), Color.hsv(hue, 0.5f, 0.85f))
        }

        private fun Color.withValue(value: Float): Color {
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(toArgb(), hsv)
            hsv[1] = hsv[1].coerceAtMost(0.78f)
            hsv[2] = value
            return Color(android.graphics.Color.HSVToColor(hsv))
        }
    }
}

@Composable
fun rememberCover(song: Song?, px: Int): State<ImageBitmap?> {
    val art = HaloApp.get().artwork
    return produceState(art.cached(song, px)?.asImageBitmap(), song?.albumId, px) {
        if (value == null || art.cached(song, px) == null) value = art.load(song, px)?.asImageBitmap()
        else value = art.cached(song, px)?.asImageBitmap()
    }
}

@Composable
fun rememberCoverColors(song: Song?): State<CoverColors> {
    val art = HaloApp.get().artwork
    return produceState(Artwork.FALLBACK, song?.albumId) { value = art.colorsOf(song) }
}
