package com.halo.music.online

import android.util.Log
import android.util.Xml
import com.halo.music.account.SecureStore
import com.halo.music.library.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** What a source speaks: BitChord's addon protocol, the Subsonic one (Navidrome, Airsonic, Gonic…), or a WebDAV folder of files. */
@Serializable
enum class SourceKind(val title: String) { ADDON("Addon"), SUBSONIC("Navidrome / Subsonic"), WEBDAV("WebDAV Folder"), ARCHIVE("Internet Archive") }

/** A place songs come from that the listener set up. The password is not here: it is kept encrypted, under [id]. */
@Serializable
data class MusicSource(val id: String, val kind: SourceKind, val name: String, val url: String, val user: String = "", val on: Boolean = true)

/** What a source handed over, in the words shown to the listener. */
class Delivered(val format: String, val kbps: Int)

/**
 * The listener's own sources. A song from one carries a remoteId of "src:<source>:<track>",
 * and is saved to the phone before it plays like any other, so Automix works on it.
 */
class Sources(private val secure: SecureStore, private val list: () -> List<MusicSource>) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    /** Every audio file a WebDAV folder holds, listed once per run. */
    private val folders = ConcurrentHashMap<String, List<Song>>()
    /** Links an addon put straight into its search results. */
    private val direct = ConcurrentHashMap<String, String>()

    fun active() = list().filter { it.on }
    private fun of(remote: String) = parts(remote)?.let { (source, track) -> list().firstOrNull { it.id == source }?.let { s -> s to track } }

    fun setPassword(source: String, value: String?) = secure.put("source-$source", value?.ifEmpty { null })
    private fun password(source: MusicSource) = secure.get("source-${source.id}").orEmpty()

    fun forget(source: String) { setPassword(source, null); folders.remove(source) }

    /** Asks every source at once. One that fails is left out, unless they all do. */
    suspend fun search(query: String, among: List<MusicSource> = active()): List<Song> = coroutineScope {
        val answers = among.map { s -> async(Dispatchers.IO) { runCatching { search(s, query) }.onFailure { if (it is CancellationException) throw it; Log.w(TAG, "${s.name}: ${it.message}") } } }.awaitAll()
        if (answers.isNotEmpty() && answers.all { it.isFailure }) throw answers.first().exceptionOrNull()!!
        val lists = answers.mapNotNull { it.getOrNull() }
        (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }.distinctBy { it.id }
    }

    private suspend fun search(source: MusicSource, query: String): List<Song> = when (source.kind) {
        SourceKind.ARCHIVE -> archive(source, query)
        SourceKind.ADDON -> read(source, address(source, "search", mapOf("q" to query, "quality" to addonQuality(source)))).list("tracks").mapNotNull { t ->
            val id = t.text("id") ?: return@mapNotNull null
            t.text("streamURL")?.let { direct["${source.id}:$id"] = it }
            song(source, id, t.text("title") ?: return@mapNotNull null, t.text("artist").orEmpty(), t.text("album").orEmpty(), ((t.text("duration")?.toDoubleOrNull() ?: 0.0) * 1000).toLong(), t.text("artworkURL") ?: t.text("albumArtworkURL"))
        }
        SourceKind.SUBSONIC -> subsonic(source, "search3", mapOf("query" to query, "songCount" to "50", "artistCount" to "0", "albumCount" to "0")).obj("searchResult3").list("song").mapNotNull { t ->
            song(source, t.text("id") ?: return@mapNotNull null, t.text("title").orEmpty(), t.text("artist").orEmpty(), t.text("album").orEmpty(), (t.text("duration")?.toLongOrNull() ?: 0) * 1000, t.text("coverArt")?.let { "src:${source.id}:$it" })
        }
        SourceKind.WEBDAV -> {
            val words = plain(query).split(' ').filter { it.isNotEmpty() }
            folder(source).filter { s -> plain("${s.artist} ${s.title} ${s.album}").let { text -> words.all { it in text } } }.take(80)
        }
    }

    /** Concerts and albums the Internet Archive gives away as FLAC, with their artists' leave. */
    private suspend fun archive(source: MusicSource, query: String): List<Song> = coroutineScope {
        val words = plain(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return@coroutineScope emptyList()
        val ask = "(${words.joinToString(" AND ")}) AND mediatype:(audio OR etree) AND collection:(etree OR netlabels) AND format:Flac"
        val found = read(source, address(source, "advancedsearch.php", mapOf("q" to ask, "fl[]" to "identifier", "sort[]" to "downloads desc", "rows" to "8", "output" to "json"))).obj("response").list("docs").mapNotNull { it.text("identifier") }
        val lists = found.map { id -> async(Dispatchers.IO) { runCatching { archived(source, id, words) }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList()) } }.awaitAll()
        // Songs that were asked for by name come first, then a few from each recording.
        lists.flatMap { list -> list.filter { it.second } }.map { it.first } + lists.flatMap { list -> list.filterNot { it.second }.take(5) }.map { it.first }
    }

    private fun archived(source: MusicSource, id: String, words: List<String>): List<Pair<Song, Boolean>> {
        val item = read(source, address(source, "metadata/${escape(id)}"))
        val about = item.obj("metadata")
        if (about.flag("access-restricted-item")) return emptyList()
        val artist = about.first("creator").orEmpty()
        val asked = words.filterNot { it in plain(artist).split(' ') }
        return item.list("files").filter { f -> f.text("name").orEmpty().endsWith(".flac", true) && !f.flag("private") }.map { f ->
            val name = f.text("name")!!
            val title = f.text("title") ?: named(name).second
            song(source, "$id/$name", title, artist, about.first("title").orEmpty(), length(f.text("length")), "https://archive.org/services/img/$id") to (asked.isNotEmpty() && plain(title).let { t -> asked.all { it in t } })
        }
    }

    /** Whether [source] answers, and in what words to say so. */
    suspend fun test(source: MusicSource): String = withContext(Dispatchers.IO) {
        when (source.kind) {
            SourceKind.ADDON -> {
                val manifest = read(source, address(source, "manifest.json"))
                if (manifest.flag("bitchordAuth")) throw IOException("This addon only serves the BitChord app itself")
                val can = (manifest["resources"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                if (can.isNotEmpty() && "search" !in can) throw IOException("This addon cannot be searched")
                "Connected to ${manifest.text("name") ?: "the addon"}"
            }
            SourceKind.SUBSONIC -> { subsonic(source, "ping"); "Connected" }
            SourceKind.ARCHIVE -> "Always there"
            SourceKind.WEBDAV -> { folders.remove(source.id); "Connected, ${folder(source).size} songs found" }
        }
    }

    fun coverUrl(ref: String): HttpURLConnection? = of(ref)?.let { (source, id) -> open(source, subsonicUrl(source, "getCoverArt", mapOf("id" to id, "size" to "1000"))) }

    /** Saves [remote] into [to]. [quality] is one of the levels in Settings; 3 asks for the original. */
    fun download(remote: String, quality: Int, to: File): Delivered {
        val (source, track) = of(remote) ?: throw IOException("Its source has been removed")
        val part = File(to.path + ".part")
        val stated: Pair<String, Int>
        val connection = when (source.kind) {
            SourceKind.ARCHIVE -> {
                fun at(name: String) = source.url + "/download/" + name.split('/').joinToString("/") { escape(it) }
                stated = "FLAC" to 0
                // Most recordings have an MP3 beside each FLAC, for when data matters more.
                val light = if (quality == 0 || quality == 2) runCatching { open(source, at(track.dropLast(5) + ".mp3")).takeIf { it.responseCode == 200 } }.getOrNull() else null
                light ?: open(source, at(track))
            }
            SourceKind.WEBDAV -> { stated = track.substringAfterLast('.') to 0; open(source, base(source).protocolAndHost() + track) }
            SourceKind.SUBSONIC -> {
                // "raw" is the server's own file, untouched. Anything else asks it to make a smaller one.
                stated = "" to 0
                open(source, subsonicUrl(source, "stream", if (quality == 3) mapOf("id" to track, "format" to "raw") else mapOf("id" to track, "maxBitRate" to when (quality) { 0 -> "96"; 2 -> "192"; else -> "320" })))
            }
            SourceKind.ADDON -> {
                val answer = runCatching { read(source, address(source, "stream/" + escape(track), mapOf("quality" to addonQuality(source, quality)))) }.getOrElse { e ->
                    JsonObject(mapOf("url" to JsonPrimitive(direct["${source.id}:$track"] ?: throw e)))
                }
                answer.text("error")?.let { throw IOException(it) }
                val kind = listOf("manifest", "mediaType", "format").firstNotNullOfOrNull { answer.text(it) }.orEmpty().lowercase()
                val locked = answer.text("encrypted").let { it != null && it != "false" && it != "none" && it.isNotBlank() }
                if (locked || kind in setOf("hls", "m3u8", "dash", "mpd")) throw IOException("${source.name} sent a kind of stream Appy Music cannot save")
                stated = (answer.text("codec") ?: answer.text("format")).orEmpty() to (answer.text("bitrate")?.toDoubleOrNull()?.let { if (it > 3_000) it / 1000 else it }?.toInt() ?: 0)
                open(null, answer.text("url")?.ifBlank { null } ?: throw IOException("${source.name} has no stream for this song"))
            }
        }
        if (connection.responseCode !in 200..299) throw IOException("${source.name} answered ${connection.responseCode}")
        val type = connection.contentType.orEmpty()
        // A Subsonic server reports a failure as a page of text with a cheerful 200.
        if (type.startsWith("text/") || "json" in type || "xml" in type) throw IOException("${source.name} did not send audio")
        connection.inputStream.use { input -> part.outputStream().use(input::copyTo) }
        val expected = connection.contentLengthLong
        if (part.length() == 0L || expected > 0 && part.length() < expected) { part.delete(); throw IOException("The download was cut short") }
        val format = sniff(part) ?: stated.first.ifBlank { type.substringAfter('/') }
        if (!part.renameTo(to)) throw IOException("Could not save the song")
        return Delivered(format.uppercase(), stated.second)
    }

    /** The same recording as [wanted] in one of the sources, for playing a YouTube song in better quality. */
    suspend fun match(wanted: Song): Song? {
        // The archive holds concerts, never the record that was asked for.
        val own = active().filter { it.kind != SourceKind.ARCHIVE }.ifEmpty { return null }
        val found = runCatching { search("${wanted.title} ${wanted.artist}", own) }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
        return found.firstOrNull { same(wanted, it) }
    }

    // ---- Subsonic ------------------------------------------------------------

    private fun subsonicUrl(source: MusicSource, method: String, extra: Map<String, String> = emptyMap()): String {
        // The password itself is never sent: only a hash of it with a fresh salt.
        val salt = java.util.UUID.randomUUID().toString().take(12)
        val token = MessageDigest.getInstance("MD5").digest((password(source) + salt).encodeToByteArray()).joinToString("") { "%02x".format(it) }
        return address(source, "rest/$method.view", mapOf("u" to source.user, "t" to token, "s" to salt, "v" to "1.16.1", "c" to "AppyMusic", "f" to "json") + extra)
    }

    private fun subsonic(source: MusicSource, method: String, extra: Map<String, String> = emptyMap()): JsonObject {
        val answer = read(source, subsonicUrl(source, method, extra)).obj("subsonic-response")
        if (answer.text("status") != "ok") throw IOException(answer.obj("error").text("message") ?: "The server refused")
        return answer
    }

    // ---- WebDAV --------------------------------------------------------------

    private fun folder(source: MusicSource): List<Song> = folders.getOrPut(source.id) {
        val songs = ArrayList<Song>()
        val seen = HashSet<String>()
        val waiting = ArrayDeque(listOf(base(source).path.ifEmpty { "/" }))
        while (waiting.isNotEmpty() && songs.size < 5_000 && seen.size < 2_000) {
            val at = waiting.removeFirst()
            if (!seen.add(at.trimEnd('/'))) continue
            entries(source, at).forEach { (path, isFolder) ->
                if (path.trimEnd('/') == at.trimEnd('/')) return@forEach
                if (isFolder) waiting += path
                else if (path.substringAfterLast('.').lowercase() in AUDIO) named(path).let { (artist, title, album) -> songs += song(source, path, title, artist, album, 0, null) }
            }
        }
        songs
    }

    private fun entries(source: MusicSource, path: String): List<Pair<String, Boolean>> {
        val request = okhttp3.Request.Builder().url(base(source).protocolAndHost() + path).header("Depth", "1")
            .method("PROPFIND", okhttp3.RequestBody.create(null, PROPFIND)).header("Content-Type", "application/xml")
            .apply { if (source.user.isNotEmpty()) header("Authorization", okhttp3.Credentials.basic(source.user, password(source))) }.build()
        check(request.url.toString())
        return http.newCall(request).execute().use { answer ->
            if (answer.code == 401) throw IOException("Wrong name or password")
            if (!answer.isSuccessful) throw IOException("The server answered ${answer.code}")
            val out = ArrayList<Pair<String, Boolean>>()
            val xml = Xml.newPullParser().apply { setInput(answer.body!!.charStream()) }
            var href = ""; var isFolder = false
            while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                val tag = (xml.name ?: "").substringAfter(':').lowercase()
                if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) when (tag) {
                    "response" -> { href = ""; isFolder = false }
                    "href" -> href = xml.nextText().trim()
                    "collection" -> isFolder = true
                } else if (xml.eventType == org.xmlpull.v1.XmlPullParser.END_TAG && tag == "response" && href.isNotEmpty()) {
                    out += (if (href.startsWith("http")) URL(href).path else href) to isFolder
                }
            }
            out
        }
    }

    private val http by lazy { okhttp3.OkHttpClient.Builder().followRedirects(false).build() }

    // ---- Asking ----------------------------------------------------------------

    private fun addonQuality(source: MusicSource, quality: Int = 3) = when (quality) { 0 -> "LOW"; 3 -> "LOSSLESS"; else -> "HIGH" }

    private fun base(source: MusicSource) = URL(source.url)

    private fun address(source: MusicSource, path: String, query: Map<String, String> = emptyMap()) =
        source.url.trimEnd('/').removeSuffix("/manifest.json") + "/" + path + if (query.isEmpty()) "" else query.entries.joinToString("&", "?") { "${it.key}=${escape(it.value)}" }

    private fun read(source: MusicSource, url: String): JsonObject {
        val c = open(source, url)
        if (c.responseCode == 401 || c.responseCode == 403) throw IOException("${source.name} refused the sign-in")
        if (c.responseCode !in 200..299) throw IOException("${source.name} answered ${c.responseCode}")
        return runCatching { json.parseToJsonElement(c.inputStream.use { it.readBytes().decodeToString() }) as JsonObject }.getOrElse { throw IOException("${source.name} sent something unexpected") }
    }

    /** [source] is null for a link an addon gave out: the listener's password must not follow it there. */
    private fun open(source: MusicSource?, url: String): HttpURLConnection {
        check(url)
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            setRequestProperty("User-Agent", "AppyMusic")
            if (source?.kind == SourceKind.WEBDAV && source.user.isNotEmpty()) {
                instanceFollowRedirects = false
                setRequestProperty("Authorization", okhttp3.Credentials.basic(source.user, password(source)))
            }
        }
    }

    /** Plain http only inside the listener's own network, where a home server has no certificate. */
    private fun check(url: String) {
        val u = URL(url)
        if (u.protocol == "https") return
        val near = u.protocol == "http" && runCatching { InetAddress.getAllByName(u.host).all { it.isSiteLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress } }.getOrDefault(false)
        if (!near) throw IOException("Use an https address: this one would send everything unprotected")
    }

    private fun song(source: MusicSource, id: String, title: String, artist: String, album: String, durationMs: Long, thumb: String?): Song {
        val remote = "src:${source.id}:$id"
        val key = songId(remote)
        return Song(key, title, artist.ifBlank { source.name }, album.ifBlank { source.name }, key, durationMs, 0, 0, 0, "", remote, thumb)
    }

    companion object {
        private const val TAG = "Sources"
        /** Built in, and on until the listener says otherwise. */
        val ARCHIVE = MusicSource("archive", SourceKind.ARCHIVE, "Internet Archive", "https://archive.org")

        /** "3:45", "1:02:03" or "225.4", in milliseconds. */
        internal fun length(text: String?): Long {
            val parts = text?.split(':')?.map { it.toDoubleOrNull() ?: return 0 } ?: return 0
            return (parts.fold(0.0) { sum, part -> sum * 60 + part } * 1000).toLong()
        }
        private val AUDIO = setOf("flac", "alac", "wav", "aif", "aiff", "m4a", "mp3", "ogg", "opus", "aac")
        private const val PROPFIND = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""

        /** Negative, so it can never meet a MediaStore id, and the same every time for the same song. */
        fun songId(remote: String): Long {
            var hash = 7L
            remote.forEach { hash = hash * 31 + it.code }
            return -(hash and Long.MAX_VALUE) - 1
        }

        fun isSource(remote: String?) = remote != null && remote.startsWith("src:")
        internal fun parts(remote: String): Pair<String, String>? = remote.split(':', limit = 3).takeIf { it.size == 3 && it[0] == "src" }?.let { it[1] to it[2] }

        /** A name a file can have, whatever is in the id. YouTube's ids are left as they were. */
        fun fileName(remote: String) = if (!isSource(remote)) remote else "s" + MessageDigest.getInstance("SHA-256").digest(remote.encodeToByteArray()).take(16).joinToString("") { "%02x".format(it) }

        /** "/Music/Artist/Album/03 - Title.flac", or "Artist - Title.flac", as artist, title and album. */
        internal fun named(path: String): Triple<String, String, String> {
            val steps = path.trim('/').split('/').map { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it) }
            val name = steps.last().substringBeforeLast('.').replace('_', ' ').replace(Regex("^\\d{1,3}\\s*[-. ]\\s*"), "").trim()
            val album = steps.getOrNull(steps.size - 2).orEmpty()
            val split = name.split(" - ", limit = 2)
            return if (split.size == 2) Triple(split[0].trim(), split[1].trim(), album) else Triple(steps.getOrNull(steps.size - 3).orEmpty(), name, album)
        }

        internal fun plain(text: String) = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        private fun core(title: String) = plain(title.replace(Regex("(?i)[(\\[](feat|ft|with|official|audio|video|lyric)[^)\\]]*[)\\]]"), "").replace(Regex("(?i)\\s(feat|ft)\\.? .*$"), ""))

        /** Same title, a shared artist, and a length that says it is the same recording rather than a live cut or a remix. */
        internal fun same(a: Song, b: Song): Boolean {
            if (core(a.title) != core(b.title) || core(a.title).isEmpty()) return false
            if (a.durationMs <= 0 || b.durationMs <= 0 || abs(a.durationMs - b.durationMs) > 3_000) return false
            fun names(s: String) = s.split(Regex("(?i),|&| x | feat\\.? | and ")).map(::plain).filter { it.isNotEmpty() }.toSet()
            return names(a.artist).intersect(names(b.artist)).isNotEmpty()
        }

        /** What a file is by its first bytes, whatever its name says. */
        internal fun sniff(file: File): String? {
            val head = ByteArray(12).also { b -> file.inputStream().use { it.read(b) } }
            val text = String(head, Charsets.ISO_8859_1)
            return when {
                text.startsWith("fLaC") -> "FLAC"
                text.startsWith("RIFF") -> "WAV"
                text.startsWith("OggS") -> "OGG"
                text.startsWith("ID3") || head[0] == 0xFF.toByte() && head[1].toInt() and 0xE6 == 0xE2 -> "MP3"
                text.startsWith("FORM") -> "AIFF"
                else -> null
            }
        }

        private fun escape(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
        private fun URL.protocolAndHost() = "$protocol://$host${if (port > 0) ":$port" else ""}"
        private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.first(name: String) = text(name) ?: (this[name] as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull }
        private fun JsonObject.flag(name: String) = text(name).let { it == "true" || it == "1" }
        private fun JsonObject.obj(name: String) = this[name] as? JsonObject ?: JsonObject(emptyMap())
        private fun JsonObject.list(name: String) = (this[name] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    }
}
