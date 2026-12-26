package com.halo.music.online

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.net.URLEncoder

/**
 * JioSaavn's catalogue, from what its website shows anyone: search, charts, playlists and albums.
 * Names only. Its audio links are locked, and are left alone: a song found here plays from the
 * listener's lossless sources or YouTube Music.
 */
object JioSaavn {
    class Chart(val title: String, val about: String, val thumb: String?, val link: String)

    private const val API = "https://www.jiosaavn.com/api.php?_format=json&_marker=0&api_version=4&ctx=web6dot0"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun search(query: String): List<LinkedTrack> = withContext(Dispatchers.IO) {
        tracks(ask("search.getResults&n=40&p=1&q=${URLEncoder.encode(query, "UTF-8")}").at("results"))
    }

    suspend fun charts(): List<Chart> = withContext(Dispatchers.IO) {
        (ask("content.getCharts") as? JsonArray).orEmpty().mapNotNull { c ->
            Chart(PlaylistLink.plain(c.text("title") ?: return@mapNotNull null), "JioSaavn chart", big(c.text("image")), c.text("perma_url") ?: return@mapNotNull null)
        }
    }

    internal fun list(place: PlaylistLink.Place): LinkedList {
        val token = URLEncoder.encode(place.id, "UTF-8")
        val found = ArrayList<LinkedTrack>()
        var name = "JioSaavn Playlist"
        var page = 1
        while (page <= 40) {
            val root = ask("webapi.get&token=$token&type=${if (place.album) "album" else "playlist"}&n=50&p=$page")
            val some = tracks(root.at("list"))
            if (page == 1) name = PlaylistLink.plain(root.text("title") ?: throw IOException("That playlist is private, or the link is wrong"))
            found += some
            if (some.isEmpty() || place.album || found.size >= (root.text("list_count")?.toIntOrNull() ?: 0)) break
            page++
        }
        return LinkedList(PlaylistLink.Service.JIOSAAVN.title, name, found.distinctBy { Triple(it.title, it.artist, it.durationMs) })
    }

    internal fun tracks(rows: JsonElement?): List<LinkedTrack> = (rows as? JsonArray).orEmpty().mapNotNull { r ->
        if (r.text("type").let { it != null && it != "song" }) return@mapNotNull null
        val more = r.at("more_info")
        val artists = (more.at("artistMap", "primary_artists") as? JsonArray).orEmpty().mapNotNull { it.text("name") }
        LinkedTrack(PlaylistLink.plain(r.text("title") ?: return@mapNotNull null), PlaylistLink.plain(artists.joinToString(", ").ifEmpty { r.text("subtitle").orEmpty().substringBefore(" - ") }),
            (more.text("duration")?.toLongOrNull() ?: 0) * 1000, thumb = big(r.text("image")))
    }

    private fun big(image: String?) = image?.replace("http://", "https://")?.replace(Regex("-(50x50|150x150)\\."), "-500x500.")
    private fun ask(call: String) = json.parseToJsonElement(PlaylistLink.get("$API&__call=$call"))
    private fun JsonElement?.at(vararg path: String): JsonElement? = path.fold(this) { e, name -> (e as? JsonObject)?.get(name) }
    private fun JsonElement?.text(name: String): String? = (at(name) as? JsonPrimitive)?.contentOrNull
}
