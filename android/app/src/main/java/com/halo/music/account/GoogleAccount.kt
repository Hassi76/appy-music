/* Request shape and signing after BitChord's Innertube client (GPL-3.0-or-later). */
package com.halo.music.account

import com.halo.music.library.Song
import com.halo.music.online.YouTubeMusic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

@Serializable
data class GoogleSession(
    val cookie: String, val pageId: String?, val dataSyncId: String?, val authUser: String,
    val visitorData: String?, val clientVersion: String?,
)

/** One tile of a feed: a song to play, or a playlist or album to open. */
class FeedItem(val title: String, val subtitle: String, val thumb: String?, val song: Song?, val browseId: String?)
class Shelf(val title: String, val items: List<FeedItem>)

/** The listener's own YouTube Music: home feed, playlists and likes. */
class GoogleAccount(private val secure: SecureStore, private val youtube: YouTubeMusic) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _session = MutableStateFlow(secure.get("google")?.let { runCatching { json.decodeFromString<GoogleSession>(it) }.getOrNull() })
    val session: StateFlow<GoogleSession?> = _session

    fun signIn(session: GoogleSession) {
        secure.put("google", json.encodeToString(GoogleSession.serializer(), session))
        _session.value = session
    }

    fun signOut() {
        secure.put("google", null)
        LoginActivity.forget()
        _session.value = null
    }

    suspend fun home(): List<Shelf> = withContext(Dispatchers.IO) { shelves(browse("FEmusic_home")) }

    suspend fun playlists(): List<FeedItem> = withContext(Dispatchers.IO) {
        val items = ArrayList<FeedItem>()
        walk(browse("FEmusic_liked_playlists")) { name, node -> if (name == "musicTwoRowItemRenderer") tile(node)?.takeIf { it.browseId?.startsWith("VL") == true }?.let(items::add) }
        listOf(FeedItem("Liked Music", "Songs you liked on YouTube Music", null, null, "VLLM")) + items.filter { it.browseId != "VLLM" }
    }

    /** Every song of a playlist or album, a page at a time. */
    suspend fun songs(browseId: String): List<Song> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<Long, Song>()
        var page = browse(browseId)
        // An album's rows carry no cover of their own; the page's does for all of them.
        val cover = biggest(page)
        repeat(40) {
            walk(page) { name, node -> if (name == "musicResponsiveListItemRenderer") row(node, cover)?.let { found.putIfAbsent(it.id, it) } }
            val next = continuation(page) ?: return@withContext found.values.toList()
            page = post("browse") { put("continuation", next) }
        }
        found.values.toList()
    }

    suspend fun like(videoId: String, liked: Boolean) = withContext(Dispatchers.IO) {
        post(if (liked) "like/like" else "like/removelike") { putJsonObject("target") { put("videoId", videoId) } }
        Unit
    }

    // ---- Requests ----

    private fun browse(id: String) = post("browse") { put("browseId", id) }

    private fun post(path: String, body: JsonObjectBuilder.() -> Unit): JsonObject {
        val s = _session.value ?: throw IOException("Not signed in")
        val version = s.clientVersion ?: "1.20250101.01.00"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") { put("clientName", "WEB_REMIX"); put("clientVersion", version); put("hl", "en"); s.visitorData?.let { put("visitorData", it) } }
                putJsonObject("user") { (s.pageId ?: s.dataSyncId?.substringBefore("||"))?.let { put("onBehalfOfUser", it) } }
            }
            body()
        }
        val c = URL("$ORIGIN/youtubei/v1/$path?prettyPrint=false").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 12_000
        c.readTimeout = 20_000
        mapOf(
            "Content-Type" to "application/json", "Origin" to ORIGIN, "X-Origin" to ORIGIN, "Referer" to "$ORIGIN/", "Cookie" to s.cookie,
            "Authorization" to signature(s.cookie), "X-Goog-AuthUser" to s.authUser, "X-YouTube-Client-Name" to "67", "X-YouTube-Client-Version" to version,
            "User-Agent" to YouTubeMusic.USER_AGENT,
        ).forEach(c::setRequestProperty)
        s.pageId?.let { c.setRequestProperty("X-Goog-PageId", it) }
        s.visitorData?.let { c.setRequestProperty("X-Goog-Visitor-Id", it) }
        c.outputStream.use { it.write(payload.toString().encodeToByteArray()) }
        if (c.responseCode == 401 || c.responseCode == 403) throw IOException("YouTube Music asked you to sign in again")
        if (c.responseCode != 200) throw IOException("YouTube Music answered ${c.responseCode}")
        return json.parseToJsonElement(c.inputStream.use { it.readBytes().decodeToString() }).jsonObject
    }

    /** Google's own scheme for its web pages: a dated hash of one cookie, so the cookie proves itself. */
    private fun signature(cookie: String): String {
        val jar = cookie.split(';').associate { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
        val sid = listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID").firstNotNullOfOrNull { jar[it]?.ifEmpty { null } } ?: throw IOException("Not signed in")
        val now = System.currentTimeMillis() / 1000
        val hash = MessageDigest.getInstance("SHA-1").digest("$now $sid $ORIGIN".encodeToByteArray()).joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${now}_$hash"
    }

    // ---- Reading pages. Found by renderer name wherever it sits, because the nesting changes often. ----

    private fun walk(e: JsonElement, visit: (String, JsonObject) -> Unit) {
        when (e) {
            is JsonArray -> e.forEach { walk(it, visit) }
            is JsonObject -> e.forEach { (name, value) -> if (value is JsonObject) visit(name, value); walk(value, visit) }
            else -> Unit
        }
    }

    private fun first(e: JsonElement, name: String): JsonElement? = when (e) {
        is JsonArray -> e.firstNotNullOfOrNull { first(it, name) }
        is JsonObject -> e[name] ?: e.values.firstNotNullOfOrNull { first(it, name) }
        else -> null
    }

    private fun JsonElement?.string() = (this as? JsonPrimitive)?.contentOrNull
    private fun runs(e: JsonElement?): String = ((e as? JsonObject)?.get("runs") as? JsonArray).orEmpty().joinToString("") { (it as? JsonObject)?.get("text").string().orEmpty() }

    private fun biggest(e: JsonElement): String? = (first(e, "thumbnails") as? JsonArray)?.lastOrNull()?.let { (it as? JsonObject)?.get("url").string() }

    private fun continuation(page: JsonObject): String? {
        var token: String? = null
        walk(page) { name, node -> if (name == "continuationItemRenderer") token = first(node, "token").string() ?: token }
        return token
    }

    private fun shelves(page: JsonObject): List<Shelf> {
        val shelves = ArrayList<Shelf>()
        walk(page) { name, node ->
            if (name == "musicCarouselShelfRenderer") {
                val title = node["header"]?.let { first(it, "title") }.let(::runs)
                val items = (node["contents"] as? JsonArray).orEmpty().mapNotNull { entry ->
                    val o = entry as? JsonObject
                    (o?.get("musicTwoRowItemRenderer") as? JsonObject)?.let(::tile)
                        ?: (o?.get("musicResponsiveListItemRenderer") as? JsonObject)?.let { row(it, null) }?.let { FeedItem(it.title, it.artist, it.thumb, it, null) }
                }
                if (items.isNotEmpty()) shelves += Shelf(title, items)
            }
        }
        return shelves
    }

    private fun tile(node: JsonObject): FeedItem? {
        val title = runs(node["title"]).ifEmpty { return null }
        val subtitle = runs(node["subtitle"])
        val thumb = node["thumbnailRenderer"]?.let(::biggest)
        val go = node["navigationEndpoint"] as? JsonObject
        val video = go?.get("watchEndpoint")?.let { first(it, "videoId") }.string()
        val browse = go?.get("browseEndpoint")?.let { first(it, "browseId") }.string()
        val song = video?.let { youtube.online(it, title, subtitle.split(" • ").firstOrNull { p -> p != "Song" && p != "Video" }.orEmpty(), 0, thumb) }
        // Artist and podcast pages have no list of songs to open.
        return if (song == null && browse?.let { it.startsWith("VL") || it.startsWith("MPRE") } != true) null else FeedItem(title, subtitle, thumb, song, browse)
    }

    private fun row(node: JsonObject, cover: String?): Song? {
        val video = (node["playlistItemData"] as? JsonObject)?.get("videoId").string() ?: node["overlay"]?.let { first(it, "videoId") }.string() ?: return null
        val columns = (node["flexColumns"] as? JsonArray).orEmpty().map { runs(first(it, "text")) }
        val title = columns.firstOrNull()?.ifEmpty { null } ?: return null
        val length = (node["fixedColumns"] as? JsonArray)?.firstOrNull()?.let { runs(first(it, "text")) }.orEmpty()
        val ms = length.split(':').mapNotNull { it.toLongOrNull() }.fold(0L) { sum, part -> sum * 60 + part } * 1000
        return youtube.online(video, title, columns.getOrNull(1).orEmpty().split(" • ").first(), ms, node["thumbnail"]?.let(::biggest) ?: cover)
    }

    private companion object { const val ORIGIN = "https://music.youtube.com" }
}
