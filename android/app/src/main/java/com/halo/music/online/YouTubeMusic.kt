package com.halo.music.online

import android.content.Context
import android.util.Log
import com.halo.music.HaloApp
import com.halo.music.library.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Downloads are set to wait for Wi-Fi, and there is none. */
class NeedsWifi : IOException("Downloads are set to Wi-Fi only")

/**
 * YouTube Music through NewPipeExtractor, the library BitChord uses. A song is saved to the
 * phone before it plays, so Automix can measure it like any other file.
 */
class YouTubeMusic(private val context: Context) {
    private val cache = File(context.cacheDir, "yt").apply { mkdirs() }
    private val kept = File(context.filesDir, "yt").apply { mkdirs() }
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val related = ConcurrentHashMap<String, List<Song>>()
    /** The bitrate each saved song came in, in kbps. */
    private val rates by lazy { context.getSharedPreferences("yt-rates", Context.MODE_PRIVATE) }

    private val started by lazy { NewPipe.init(Http, Localization("en", "US"), ContentCountry("US")) }

    suspend fun search(query: String): List<Song> = withContext(Dispatchers.IO) {
        started
        val extractor = ServiceList.YouTube.getSearchExtractor(query, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
        extractor.fetchPage()
        songs(extractor.initialPage.items)
    }

    private fun songs(items: List<InfoItem>): List<Song> = items.filterIsInstance<StreamInfoItem>()
        .filter { it.duration in 30..1_200 }
        .map { item ->
            val id = item.url.substringAfter("v=").substringBefore('&')
            val thumb = item.thumbnails.maxByOrNull { it.height }?.url
            online(id, item.name, item.uploaderName.orEmpty().removeSuffix(" - Topic"), item.duration * 1000, thumb)
        }.distinctBy { it.id }

    /** A public playlist from its link, a page at a time. */
    suspend fun playlist(url: String): LinkedList = withContext(Dispatchers.IO) {
        started
        val info = try { PlaylistInfo.getInfo(ServiceList.YouTube, url) } catch (e: Exception) { throw IOException("That playlist is private, or the link is wrong", e) }
        val items = ArrayList<InfoItem>(info.relatedItems)
        var next = info.nextPage
        while (next != null && items.size < 5_000) {
            val more = PlaylistInfo.getMoreItems(ServiceList.YouTube, url, next)
            if (more.items.isEmpty()) break
            items += more.items
            next = more.nextPage
        }
        LinkedList("YouTube", info.name.removePrefix("Album - "), songs(items).map { LinkedTrack(it.title, it.artist, it.durationMs, it) }, cutShort = next != null)
    }

    /** A song that lives on YouTube. The same video always gets the same id. */
    fun online(id: String, title: String, artist: String, durationMs: Long, thumb: String?): Song {
        val key = Sources.songId(id)
        return Song(key, title, artist.ifEmpty { "YouTube Music" }, "YouTube Music", key, durationMs, 0, 0, 0, "", id, thumb)
    }

    fun file(song: Song): File = Sources.fileName(song.remoteId!!).let { name -> File(kept, name).takeIf { it.exists() } ?: File(cache, name) }
    fun isReady(song: Song) = song.remoteId == null || file(song).exists()
    fun isKept(song: Song) = song.remoteId != null && File(kept, Sources.fileName(song.remoteId)).exists()

    /** Songs like [song]: what YouTube suggests after it, and more by the same artist when that is thin. */
    suspend fun similar(song: Song): List<Song> = withContext(Dispatchers.IO) {
        started
        val near = song.remoteId?.takeUnless(Sources::isSource)?.let { id ->
            related[id] ?: runCatching { songs(StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id").relatedItems) }
                .getOrDefault(emptyList()).also { related[id] = it }
        }.orEmpty().filter { it.durationMs in 90_000..480_000 && !Regex("(?i)\\b(mix|playlist|full album|reaction|lyrics compilation|hour)\\b").containsMatchIn(it.title) }
        // Search answers with proper Music tracks, which mix better than whatever video is trending.
        val same = runCatching { search(song.artist) }.getOrDefault(emptyList())
        val radio = runCatching { search("${song.title} ${song.artist} radio similar songs") }.getOrDefault(emptyList())
        val plain = song.title.lowercase()
        (0 until maxOf(near.size, same.size, radio.size)).flatMap { listOfNotNull(near.getOrNull(it), same.getOrNull(it), radio.getOrNull(it)) }
            .distinctBy { it.id }.filter { plain !in it.title.lowercase() && it.id != song.id }.take(12)
    }

    suspend fun keep(song: Song) {
        val settings = HaloApp.get().store.data.value.settings
        if (settings.downloadOnWifiOnly && metered()) throw NeedsWifi()
        val id = Sources.fileName(song.remoteId!!)
        withContext(Dispatchers.IO) {
            locks.getOrPut(id) { Mutex() }.withLock {
                started
                val to = File(kept, id)
                if (to.exists()) return@withLock
                val streamed = File(cache, id)
                // A song streamed at a lower quality than downloads ask for is fetched again.
                if (streamed.exists() && enough(rates.getInt(id, 160), settings.downloadQuality)) {
                    val part = File(kept, "$id.part")
                    streamed.copyTo(part, overwrite = true)
                    part.renameTo(to)
                } else save(song, settings.downloadQuality, to)
            }
        }
    }

    fun forget(song: Song) { File(kept, Sources.fileName(song.remoteId!!)).delete() }

    /** Saves [song]'s audio, once however many callers ask. */
    suspend fun fetch(song: Song): Unit = withContext(Dispatchers.IO) {
        val id = Sources.fileName(song.remoteId ?: return@withContext)
        locks.getOrPut(id) { Mutex() }.withLock {
            started
            // Played again, so it is not the next to be dropped.
            if (isReady(song)) { file(song).setLastModified(System.currentTimeMillis()); return@withLock }
            val settings = HaloApp.get().store.data.value.settings
            save(song, if (metered()) settings.mobileQuality else settings.wifiQuality, File(cache, id))
            trim()
        }
    }

    /** Downloads [song] at [quality] into [to], which appears only when it is whole. */
    private suspend fun save(song: Song, quality: Int, to: File) {
            val id = song.remoteId!!
            val sources = HaloApp.get().sources
            if (Sources.isSource(id)) return note(song, to.name, sources.download(id, quality, to))
            if (quality == 3) sources.match(song)?.let { better ->
                runCatching { note(song, to.name, sources.download(better.remoteId!!, 3, to)) }
                    .onSuccess { return }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("YouTubeMusic", "No lossless ${song.title}: ${it.message}") }
            }
            var tries = 0
            while (true) try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
            related[id] = runCatching { songs(info.relatedItems).filter { it.durationMs < 600_000 } }.getOrDefault(emptyList())
            val streams = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            val stream = withinRate(streams, ceiling(quality)) { it.averageBitrate }
                ?: throw IOException("No audio stream for $id")
            val part = File(to.path + ".part")
            download(stream.content, part)
            if (!part.renameTo(to)) throw IOException("Could not save $id")
            rates.edit().putInt(id, stream.averageBitrate).apply()
            Log.i("YouTubeMusic", "${song.title}: ${stream.averageBitrate} kbps ${stream.format?.name}")
            return
            } catch (e: IOException) {
                // YouTube sometimes refuses an address it has just handed out. A fresh one usually works.
                if (++tries >= 3) throw e
                Thread.sleep(700L * tries)
            }
    }

    private fun note(song: Song, name: String, got: Delivered) {
        val lossless = got.format in setOf("FLAC", "WAV", "AIFF", "ALAC")
        rates.edit().putInt(name, if (lossless) 1_411 else got.kbps).apply()
        Log.i("YouTubeMusic", "${song.title}: ${got.format} ${if (got.kbps > 0) "${got.kbps} kbps " else ""}from a source")
    }

    /** In ranges: YouTube slows a request for the whole file to about playing speed. */
    private fun download(url: String, to: File) {
        to.outputStream().use { out ->
            var at = 0L
            while (true) {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Range", "bytes=$at-${at + CHUNK - 1}")
                val code = connection.responseCode
                if (code == 416) break
                if (code !in 200..206) throw IOException("HTTP $code")
                val got = connection.inputStream.use { it.copyTo(out) }
                at += got
                val total = connection.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
                if (code == 200 || got == 0L || total != null && at >= total) break
            }
        }
    }

    /** On mobile data, or a Wi-Fi network that is counted like it. */
    fun metered(): Boolean = context.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered

    fun cachedBytes(): Long = cache.listFiles().orEmpty().sumOf { it.length() }

    /** Drops streamed songs, except downloads and what is in the queue. */
    fun clearCache(queue: List<Song>) {
        val busy = queue.mapNotNullTo(HashSet()) { it.remoteId?.let(Sources::fileName) }
        cache.listFiles().orEmpty().filter { it.name.removeSuffix(".part") !in busy }.forEach { it.delete() }
    }

    private fun trim() {
        val limit = HaloApp.get().store.data.value.settings.cacheMb.toLong() shl 20
        val files = cache.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        var size = 0L
        files.forEach { size += it.length(); if (size > limit) it.delete() }
    }

    private object Http : Downloader() {
        override fun execute(request: Request): Response {
            val connection = URL(request.url()).openConnection() as HttpURLConnection
            connection.requestMethod = request.httpMethod()
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            request.headers().forEach { (name, values) ->
                connection.setRequestProperty(name, values.joinToString(if (name.equals("Cookie", true)) "; " else ", "))
            }
            request.dataToSend()?.let { data ->
                connection.doOutput = true
                connection.outputStream.use { it.write(data) }
            }
            val code = connection.responseCode
            val body = (if (code >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            return Response(code, connection.responseMessage, connection.headerFields.filterKeys { it != null }, body, connection.url.toString())
        }
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        private const val CHUNK = 1L shl 20

        internal fun ceiling(quality: Int) = when (quality) { 0 -> 80; 2 -> 140; else -> 170 }

        /** Whether a song at [rate] kbps is as good as [quality] would fetch. 100 and 150 sit between YouTube's own steps. */
        internal fun enough(rate: Int, quality: Int) = rate >= when (quality) { 0 -> 0; 2 -> 100; 3 -> 600; else -> 150 }

        /** The best of [all] that is within [ceiling] kbps, or the lightest there is when none are. */
        internal fun <T> withinRate(all: List<T>, ceiling: Int, rate: (T) -> Int): T? =
            all.filter { rate(it) <= ceiling }.maxByOrNull(rate) ?: all.minByOrNull(rate)
    }
}
