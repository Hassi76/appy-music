/* Spotify reading and song matching after BitChord's SpotifyImporter (GPL-3.0-or-later). */
package com.halo.music.online

import com.halo.music.library.Song
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger
import com.music.bitchord.data.model.Song as Candidate

/** One row of somebody's playlist. [song] is there already when the list came from YouTube. */
class LinkedTrack(val title: String, val artist: String, val durationMs: Long, val song: Song? = null, val thumb: String? = null)

/** A playlist read from its link. [cutShort] when the service only showed its beginning. */
class LinkedList(val service: String, val name: String, val tracks: List<LinkedTrack>, val cutShort: Boolean = false)

/**
 * Reads a public playlist or album from the link anyone can share, without an account:
 * Spotify, Apple Music, Amazon Music, JioSaavn, Deezer, YouTube and YouTube Music.
 */
object PlaylistLink {
    enum class Service(val title: String) { SPOTIFY("Spotify"), APPLE("Apple Music"), DEEZER("Deezer"), JIOSAAVN("JioSaavn"), AMAZON("Amazon Music"), YOUTUBE("YouTube") }

    /** Where a link leads. [id] is what the service calls the list; [album] when it is a release. */
    data class Place(val service: Service, val id: String, val album: Boolean, val url: String)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val MOST = 12 shl 20

    /** The first link in [text]: apps share theirs with words around it. */
    fun linkIn(text: String): String? =
        Regex("spotify:(?:playlist|album):[A-Za-z0-9]{22}").find(text)?.value
            ?: Regex("https?://[^\\s\"<>]+", RegexOption.IGNORE_CASE).find(text)?.value?.trimEnd('.', ',', ')')
            ?: Regex("(?i)(?:[a-z0-9-]+\\.)+(?:com|link|fi|be)/[^\\s\"<>]+").find(text)?.value?.let { "https://$it" }

    private fun URI.isAt(domain: String) = host?.lowercase().let { it == domain || it?.endsWith(".$domain") == true }
    private val AMAZON = Regex("music\\.amazon\\.(?:com|in|ca|de|fr|it|es|co\\.uk|co\\.jp|com\\.br|com\\.mx|com\\.au)")
    private val SHORT = listOf("spotify.link", "spoti.fi", "link.deezer.com", "deezer.page.link")

    /** What [link] points at, or null when it is no playlist or album this can read. */
    fun place(link: String): Place? {
        Regex("spotify:(playlist|album):([A-Za-z0-9]{22})").matchEntire(link)?.let { return Place(Service.SPOTIFY, it.groupValues[2], it.groupValues[1] == "album", link) }
        val uri = runCatching { URI(link) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        val path = uri.path.orEmpty()
        return when {
            uri.isAt("spotify.com") -> Regex("/(playlist|album)/([A-Za-z0-9]{22})(?:/|$)").find(path)?.let { Place(Service.SPOTIFY, it.groupValues[2], it.groupValues[1] == "album", link) }
            uri.isAt("music.apple.com") -> Regex("/(playlist|album)/(?:[^/]+/)?([A-Za-z0-9._-]+)/?$").find(path)?.let { Place(Service.APPLE, it.groupValues[2], it.groupValues[1] == "album", "https://music.apple.com$path") }
            uri.isAt("deezer.com") -> Regex("/(playlist|album)/(\\d+)").find(path)?.let { Place(Service.DEEZER, it.groupValues[2], it.groupValues[1] == "album", link) }
            // Every country's shop has its own address, and a list opens at the one it was shared from.
            AMAZON.matches(uri.host?.lowercase().orEmpty()) -> Regex("/(user-playlists|playlists|albums)/([A-Za-z0-9]{8,60})(?:/|$)").find(path)?.let { Place(Service.AMAZON, it.groupValues[2], it.groupValues[1] == "albums", "https://${uri.host.lowercase()}/embed/${it.groupValues[2]}") }
            uri.isAt("jiosaavn.com") -> path.trim('/').split('/').let { p ->
                val album = "album" in p.dropLast(1)
                if (album || "featured" in p.dropLast(1) || "playlist" in p.dropLast(1)) Place(Service.JIOSAAVN, p.last(), album, link) else null
            }
            uri.isAt("youtube.com") || uri.isAt("youtu.be") -> Regex("(?:^|&)list=([A-Za-z0-9_-]+)").find(uri.rawQuery.orEmpty())?.let { Place(Service.YOUTUBE, it.groupValues[1], false, "https://www.youtube.com/playlist?list=${it.groupValues[1]}") }
            else -> null
        }
    }

    /** Reads the list behind whatever was pasted. [youtube] opens a YouTube list. */
    suspend fun read(text: String, youtube: suspend (Place) -> LinkedList): LinkedList = withContext(Dispatchers.IO) {
        val link = linkIn(text) ?: throw IOException("Paste a playlist link first")
        val short = runCatching { URI(link) }.getOrNull()?.let { uri -> SHORT.any { uri.isAt(it) } } == true
        val place = place(if (short) unfold(link) else link)
            ?: throw IOException("That is not a playlist this can read. Use a Spotify, Apple Music, Amazon Music, YouTube, JioSaavn or Deezer playlist link.")
        val list = when (place.service) {
            Service.SPOTIFY -> spotify(place)
            Service.APPLE -> apple(get(place.url))
            Service.DEEZER -> deezer(place)
            Service.JIOSAAVN -> JioSaavn.list(place)
            Service.AMAZON -> amazon(get(place.url))
            Service.YOUTUBE -> youtube(place)
        }
        if (list.tracks.isEmpty()) throw IOException("There are no songs in that playlist, or it is private")
        list
    }

    // ---- Asking ----

    /** Follows a short link by hand, and only to the services themselves. */
    private fun unfold(link: String): String {
        var at = link.replaceFirst(Regex("^http:", RegexOption.IGNORE_CASE), "https:")
        repeat(6) {
            if (place(at) != null) return at
            val c = open(at)
            val next = c.getHeaderField("Location")
            if (c.responseCode !in 300..399 || next == null) {
                val page = if (c.responseCode == 200) body(c) else ""
                return Regex("https://(?:open\\.spotify\\.com|www\\.deezer\\.com)/[^\\s\"'<>\\\\]*(?:playlist|album)/[A-Za-z0-9]+").find(page)?.value ?: at
            }
            at = URL(URL(at), next).toString()
            val uri = runCatching { URI(at) }.getOrNull()
            if (uri?.scheme != "https" || (SHORT + listOf("spotify.com", "deezer.com", "app.link")).none { uri.isAt(it) }) return link
        }
        return at
    }

    private fun open(url: String, headers: Map<String, String> = emptyMap()) = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 12_000
        readTimeout = 20_000
        setRequestProperty("User-Agent", AGENT)
        setRequestProperty("Accept-Language", "en")
        headers.forEach(::setRequestProperty)
    }

    private fun body(c: HttpURLConnection): String = c.inputStream.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val some = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(some)
            if (n < 0) break
            out.write(some, 0, n)
            if (out.size() > MOST) throw IOException("That page is too big to read")
        }
        out.toByteArray().decodeToString()
    }

    internal fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        var c = open(url, headers)
        // Only a step within the same service, as from one country's address to another's.
        if (c.responseCode in 300..399) c.getHeaderField("Location")?.let { URL(URL(url), it) }?.takeIf { it.protocol == "https" && it.host == URL(url).host }?.let { c = open(it.toString(), headers) }
        return when (c.responseCode) {
            200 -> body(c)
            403, 404 -> throw IOException("That playlist is private, or the link is wrong")
            429 -> throw IOException("Too many requests. Try again in a minute.")
            else -> throw IOException("${URL(url).host} answered ${c.responseCode}")
        }
    }

    // ---- Spotify ----

    private const val PAGE = 100
    private const val PLAYLIST_QUERY = "19ff1327c29e99c208c86d7a9d8f1929cfdf3d3202a0ff4253c821f1901aa94d"

    private fun spotify(place: Place): LinkedList {
        val (list, token) = embed(get("https://open.spotify.com/embed/${if (place.album) "album" else "playlist"}/${place.id}"))
        if (list.tracks.size < PAGE || place.album) return list
        // The page stops at 100 songs. The same page's own visitor pass opens the rest.
        val rest = token?.let { runCatching { rest(place.id, it, list.tracks.size) }.getOrNull() }
        return LinkedList(list.service, list.name, list.tracks + rest.orEmpty(), cutShort = rest == null)
    }

    /** Spotify's page for showing a list on other sites, and the visitor pass that comes with it. */
    internal fun embed(html: String): Pair<LinkedList, String?> {
        val data = script(html, "__NEXT_DATA__") ?: throw IOException("Spotify's page has changed, so this link cannot be read")
        val props = data.at("props", "pageProps")
        val entity = props.at("state", "data", "entity") as? JsonObject ?: throw IOException("That playlist is private, or the link is wrong")
        val tracks = (entity["trackList"] as? JsonArray).orEmpty().mapNotNull { t ->
            val title = t.text("title")?.trim()?.ifEmpty { null } ?: return@mapNotNull null
            LinkedTrack(title, t.text("subtitle").orEmpty().replace('\u00a0', ' ').trim(), t.text("duration")?.toLongOrNull() ?: 0)
        }
        return LinkedList(Service.SPOTIFY.title, entity.text("name") ?: entity.text("title") ?: "Spotify Playlist", tracks) to props.at("state", "settings", "session").text("accessToken")
    }

    private fun rest(id: String, token: String, from: Int): List<LinkedTrack> {
        val out = ArrayList<LinkedTrack>()
        var offset = from
        while (offset < 10_000) {
            val variables = """{"uri":"spotify:playlist:$id","offset":$offset,"limit":$PAGE,"enableWatchFeedEntrypoint":false}"""
            val extensions = """{"persistedQuery":{"version":1,"sha256Hash":"$PLAYLIST_QUERY"}}"""
            val page = json.parseToJsonElement(get(
                "https://api-partner.spotify.com/pathfinder/v1/query?operationName=fetchPlaylist&variables=${escape(variables)}&extensions=${escape(extensions)}",
                mapOf("Authorization" to "Bearer $token", "App-platform" to "WebPlayer", "Accept" to "application/json"),
            ))
            val content = page.at("data", "playlistV2", "content") ?: throw IOException("Spotify sent something unexpected")
            val (some, seen) = pageOf(content)
            out += some
            offset += seen
            if (seen == 0 || offset >= (content.text("totalCount")?.toIntOrNull() ?: 0)) break
        }
        return out
    }

    /** The songs on one page of the rest, and how many rows it had, for podcasts and local files are skipped. */
    internal fun pageOf(content: JsonElement): Pair<List<LinkedTrack>, Int> {
        val items = (content.at("items") as? JsonArray).orEmpty()
        return items.mapNotNull { item ->
            val data = item.at("itemV2", "data")
            val title = data.text("name")?.trim()?.ifEmpty { null } ?: return@mapNotNull null
            val artists = (data.at("artists", "items") as? JsonArray).orEmpty().mapNotNull { it.at("profile").text("name") }
            if (artists.isEmpty()) return@mapNotNull null
            LinkedTrack(title, artists.joinToString(", "), (data.at("trackDuration") ?: data.at("duration")).text("totalMilliseconds")?.toLongOrNull() ?: 0)
        } to items.size
    }

    // ---- Apple Music and Deezer ----

    internal fun apple(html: String): LinkedList {
        val data = script(html, "serialized-server-data") ?: throw IOException("Apple Music's page has changed, so this link cannot be read")
        val tracks = ArrayList<LinkedTrack>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonArray -> e.forEach(::walk)
                is JsonObject -> {
                    val title = e.text("title")
                    val ms = e.text("duration")?.toLongOrNull()
                    if (title != null && ms != null && "artistName" in e) tracks += LinkedTrack(title, e.text("artistName").orEmpty(), ms) else e.values.forEach(::walk)
                }
                else -> Unit
            }
        }
        walk(data)
        val named = Regex("<meta[^>]*property=\"og:title\"[^>]*content=\"([^\"]*)\"").find(html)?.groupValues?.get(1).orEmpty()
        return LinkedList(Service.APPLE.title, plain(named).removeSuffix(" on Apple Music").ifBlank { "Apple Music Playlist" }, tracks.distinctBy { Triple(it.title, it.artist, it.durationMs) })
    }

    /** Amazon's page for showing a list on other sites. It has every song, though not how long they are. */
    internal fun amazon(html: String): LinkedList {
        fun inside(row: String, name: String) = Regex("class=\"$name[^\"]*\"[^>]*>\\s*(?:<a[^>]*>)?\\s*([^<]*)").find(row)?.groupValues?.get(1)?.let(::plain)?.replace(Regex("\\s+"), " ").orEmpty()
        val tracks = html.split(Regex("<li[^>]*class=\"trackItem")).drop(1).mapNotNull { row ->
            // Amazon marks its editions in the title itself, which no other service does.
            LinkedTrack(inside(row, "trackListTitle").replace(Regex("\\s*\\[(?:Explicit|Clean)]", RegexOption.IGNORE_CASE), "").ifBlank { return@mapNotNull null }, inside(row, "trackListArtist"), 0)
        }
        val name = Regex("id=\"contentTitle\"[^>]*>([^<]*)").find(html)?.groupValues?.get(1)?.let(::plain).orEmpty()
        val said = Regex("(\\d+) songs?\\b").find(html.substringBefore("tracksContainer"))?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return LinkedList(Service.AMAZON.title, name.ifBlank { "Amazon Music Playlist" }, tracks, cutShort = said > tracks.size)
    }

    private fun deezer(place: Place): LinkedList {
        val at = "https://api.deezer.com/${if (place.album) "album" else "playlist"}/${place.id}"
        val about = json.parseToJsonElement(get(at))
        if (about.at("error") != null) throw IOException("That playlist is private, or the link is wrong")
        val tracks = ArrayList<LinkedTrack>()
        while (tracks.size < 10_000) {
            val page = json.parseToJsonElement(get("$at/tracks?limit=$PAGE&index=${tracks.size}"))
            val some = deezerPage(page)
            tracks += some
            if (some.isEmpty() || page.text("next") == null) break
        }
        return LinkedList(Service.DEEZER.title, about.text("title") ?: "Deezer Playlist", tracks)
    }

    internal fun deezerPage(page: JsonElement) = (page.at("data") as? JsonArray).orEmpty().mapNotNull { t ->
        LinkedTrack(t.text("title") ?: return@mapNotNull null, t.at("artist").text("name").orEmpty(), (t.text("duration")?.toLongOrNull() ?: 0) * 1000)
    }

    // ---- Matching ----

    /** What came of looking for a track. [failed] when the search itself did not work, which says nothing about the song. */
    class Looked(val song: Song?, val failed: Boolean = false)

    /**
     * Every track's song on YouTube Music, in the playlist's order. Four are looked up at a time,
     * as BitChord does. A search that fails is tried again, and once more at the end by itself.
     * [progress] also hears whether searches are being refused, as YouTube does after a few hundred.
     */
    suspend fun match(tracks: List<LinkedTrack>, search: suspend (String) -> List<Song>, waits: List<Long> = listOf(1_000, 3_000, 8_000), progress: (Int, String, Boolean) -> Unit): List<Looked> = coroutineScope {
        val gate = Semaphore(4)
        val done = AtomicInteger()
        val refused = AtomicInteger()
        val first = tracks.map { track ->
            async(Dispatchers.IO) {
                track.song?.let { Looked(it) } ?: gate.withPermit { look(track, search, waits) { ok -> if (ok) refused.set(0) else if (refused.incrementAndGet() >= 4) progress(done.get(), track.title, true) }.also { progress(done.incrementAndGet(), track.title, refused.get() >= 4) } }
            }
        }.awaitAll()
        first.mapIndexed { i, looked -> if (looked.failed) look(tracks[i], search, waits.take(1)) {} else looked }
    }

    private suspend fun look(track: LinkedTrack, search: suspend (String) -> List<Song>, waits: List<Long>, answered: (Boolean) -> Unit): Looked {
        val query = "${track.title} ${track.artist}".trim()
        for (wait in waits + null) {
            try { return Looked(pick(track, search(query).also { answered(true) })) } catch (e: CancellationException) { throw e } catch (_: Exception) { answered(false); if (wait != null) delay(wait) }
        }
        return Looked(null, failed = true)
    }

    /** [e] in words for the listener. */
    fun said(e: Exception): String = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException, is javax.net.ssl.SSLException, is java.net.SocketException -> "The connection dropped. Check the internet and try again."
        else -> e.message ?: "That did not work. Try again."
    }

    /** BitChord's choice among [hits]. Its last resort, the first hit, has to share the artist here, so a stranger's song never gets in. */
    internal fun pick(track: LinkedTrack, hits: List<Song>): Song? {
        val candidates = hits.map { Candidate(it.id.toString(), it.title, it.artist, null, (it.durationMs / 1000).let { s -> "${s / 60}:${"%02d".format(java.util.Locale.ROOT, s % 60)}" }) }
        val target = TrackMatcher.Target(track.title, track.artist, (track.durationMs / 1000).toInt().takeIf { it > 0 })
        val best = TrackMatcher.best(candidates, target)
            ?: candidates.firstOrNull()?.takeIf { TrackMatcher.sharesArtist(track.artist, it.artist) && !TrackMatcher.isSevereMismatch(target.durationSec, TrackMatcher.secondsOf(it.durationText)) }
        return best?.let { b -> hits.first { it.id.toString() == b.videoId } }
    }

    // ---- Reading ----

    private fun script(html: String, id: String): JsonElement? =
        Regex("<script[^>]*id=\"$id\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).find(html)?.let { runCatching { json.parseToJsonElement(it.groupValues[1]) }.getOrNull() }

    private fun JsonElement?.at(vararg path: String): JsonElement? = path.fold(this) { e, name -> (e as? JsonObject)?.get(name) }
    private fun JsonElement?.text(name: String): String? = (at(name) as? JsonPrimitive)?.contentOrNull
    private fun escape(text: String) = URLEncoder.encode(text, "UTF-8")
    internal fun plain(html: String) = html.replace(Regex("&#(x?)([0-9a-fA-F]{1,6});")) { m -> m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: m.value }.replace("&quot;", "\"").replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace("\u200e", "").trim()
}
