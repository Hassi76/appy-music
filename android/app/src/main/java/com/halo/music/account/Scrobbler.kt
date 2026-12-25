package com.halo.music.account

import com.halo.music.library.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.addJsonObject
import java.net.HttpURLConnection
import java.net.URL

/** Sends what was played to ListenBrainz, with the listener's own token. */
class Scrobbler(private val secure: SecureStore) {
    var token: String?
        get() = secure.get("listenbrainz")
        set(value) = secure.put("listenbrainz", value?.trim()?.ifEmpty { null })

    /** Whether ListenBrainz accepts [candidate]. */
    suspend fun check(candidate: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("https://api.listenbrainz.org/1/validate-token").openConnection() as HttpURLConnection
            c.setRequestProperty("Authorization", "Token ${candidate.trim()}")
            c.responseCode == 200 && c.inputStream.use { it.readBytes().decodeToString() }.replace(" ", "").contains("\"valid\":true")
        }.getOrDefault(false)
    }

    suspend fun played(song: Song, startedAt: Long) = send(song, "single", startedAt)
    suspend fun playing(song: Song) = send(song, "playing_now", null)

    private suspend fun send(song: Song, type: String, at: Long?) = withContext(Dispatchers.IO) {
        val token = token ?: return@withContext
        runCatching {
            val body = buildJsonObject {
                put("listen_type", type)
                putJsonArray("payload") {
                    addJsonObject {
                        if (at != null) put("listened_at", at / 1000)
                        putJsonObject("track_metadata") {
                            put("artist_name", song.artist); put("track_name", song.title)
                            if (song.remoteId == null) put("release_name", song.album)
                            putJsonObject("additional_info") { put("media_player", "Appy Music"); if (song.durationMs > 0) put("duration_ms", song.durationMs) }
                        }
                    }
                }
            }
            val c = URL("https://api.listenbrainz.org/1/submit-listens").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("Authorization", "Token $token")
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().encodeToByteArray()) }
            c.responseCode
        }
        Unit
    }
}
