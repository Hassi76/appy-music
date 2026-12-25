package com.halo.music.account

import com.halo.music.library.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** Scrobbles to Last.fm through its official API, with a key the listener makes there. The password is only ever typed on Last.fm's own page. */
class LastFm(private val secure: SecureStore) {
    private var waiting: String? = null
    val connected get() = secure.get("lastfm-session") != null

    /** Keeps the key and secret, and returns the page on which the listener allows the app. */
    suspend fun begin(key: String, secret: String): String = withContext(Dispatchers.IO) {
        secure.put("lastfm-key", key.trim()); secure.put("lastfm-secret", secret.trim())
        val token = call("auth.getToken")["token"]!!.jsonPrimitive.content
        waiting = token
        "https://www.last.fm/api/auth/?api_key=${key.trim()}&token=$token"
    }

    /** Once the listener has said yes there. */
    suspend fun finish() = withContext(Dispatchers.IO) {
        val token = waiting ?: throw IOException("Open Last.fm first")
        secure.put("lastfm-session", call("auth.getSession", mapOf("token" to token))["session"]!!.jsonObject["key"]!!.jsonPrimitive.content)
        waiting = null
    }

    fun disconnect() = listOf("lastfm-session", "lastfm-key", "lastfm-secret").forEach { secure.put(it, null) }

    suspend fun playing(song: Song) = send("track.updateNowPlaying", song, emptyMap())
    suspend fun played(song: Song, startedAt: Long) = send("track.scrobble", song, mapOf("timestamp" to "${startedAt / 1000}"))

    private suspend fun send(method: String, song: Song, extra: Map<String, String>) = withContext(Dispatchers.IO) {
        val session = secure.get("lastfm-session") ?: return@withContext
        val length = if (song.durationMs > 0) mapOf("duration" to "${song.durationMs / 1000}") else emptyMap()
        runCatching { call(method, mapOf("artist" to song.artist, "track" to song.title, "sk" to session) + length + extra, post = true) }
        Unit
    }

    private fun call(method: String, extra: Map<String, String> = emptyMap(), post: Boolean = false): JsonObject {
        val values = extra + mapOf("method" to method, "api_key" to (secure.get("lastfm-key") ?: throw IOException("No API key")))
        val body = (values + mapOf("api_sig" to signature(values, secure.get("lastfm-secret").orEmpty()), "format" to "json")).entries
            .joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val c = URL("https://ws.audioscrobbler.com/2.0/" + if (post) "" else "?$body").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "AppyMusic")
        if (post) { c.requestMethod = "POST"; c.doOutput = true; c.outputStream.use { it.write(body.encodeToByteArray()) } }
        val text = (if (c.responseCode >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().decodeToString() }.orEmpty()
        val answer = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrElse { throw IOException("Last.fm answered ${c.responseCode}") }
        answer["message"]?.let { if ("error" in answer) throw IOException(it.jsonPrimitive.content) }
        return answer
    }

    companion object {
        /** Last.fm's own recipe: every value in order of its name, then the secret, hashed. */
        internal fun signature(values: Map<String, String>, secret: String) = MessageDigest.getInstance("MD5")
            .digest((values.toSortedMap().entries.joinToString("") { it.key + it.value } + secret).encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}
