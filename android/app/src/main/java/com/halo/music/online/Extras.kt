package com.halo.music.online

import com.halo.music.library.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

private fun get(url: String): String? = runCatching {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 10_000
    connection.readTimeout = 12_000
    connection.setRequestProperty("User-Agent", "AppyMusic/1.2")
    if (connection.responseCode == 200) connection.inputStream.use { it.readBytes().decodeToString() } else null
}.getOrNull()

private fun JsonObject.text(vararg names: String) = names.firstNotNullOfOrNull { (this[it] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }.orEmpty()

/** Lower case, without brackets, features or punctuation, for comparing names. */
private fun String.plain() = lowercase().replace(Regex("""[(\[].*?[)\]]|\bfeat\.?.*|\bft\.? .*"""), "").replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

/** Looping artwork videos from the community list BitChord reads. The whole list is fetched; no song is named to it. */
object OnlineCanvas {
    private class Entry(val song: String, val artist: String, val url: String)
    @Volatile private var entries: List<Entry>? = null

    suspend fun find(song: Song): String? = withContext(Dispatchers.IO) {
        val list = entries ?: load().also { if (it.isNotEmpty()) entries = it }
        val title = song.title.plain()
        val artist = song.artist.plain()
        if (title.isEmpty() || artist.isEmpty()) return@withContext null
        list.firstOrNull { it.song == title && (it.artist in artist || artist in it.artist) }?.url
    }

    private fun load(): List<Entry> {
        val out = ArrayList<Entry>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonArray -> e.forEach(::walk)
                is JsonObject -> {
                    val url = e.text("url", "canvas", "canvasUrl", "video")
                    val song = e.text("song", "title", "name").plain()
                    val artist = e.text("artist", "artists").plain()
                    if (url.startsWith("https://") && song.isNotEmpty() && artist.isNotEmpty()) out += Entry(song, artist, url)
                    else e.values.forEach(::walk)
                }
                else -> Unit
            }
        }
        get("https://vivimusicanvas.mkmdevilmi.workers.dev/canvas.json")?.let { body -> runCatching { walk(json.parseToJsonElement(body)) } }
        return out
    }
}
