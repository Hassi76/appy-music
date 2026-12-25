package com.halo.music.account

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

@Serializable
data class SpotifySession(val clientId: String, val access: String, val refresh: String, val expiresAt: Long)

class SpotifyList(val id: String, val name: String, val count: Int, val image: String?)
class SpotifyTrack(val title: String, val artist: String, val durationMs: Long)

/**
 * Spotify through its published Web API and its own login page in the phone's browser (OAuth with
 * PKCE). The app only ever holds a token that can read playlists and Liked Songs, nothing more.
 */
class SpotifyAccount(private val secure: SecureStore) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _session = MutableStateFlow(secure.get("spotify")?.let { runCatching { json.decodeFromString<SpotifySession>(it) }.getOrNull() })
    val session: StateFlow<SpotifySession?> = _session

    private fun keep(session: SpotifySession?) {
        secure.put("spotify", session?.let { json.encodeToString(SpotifySession.serializer(), it) })
        _session.value = session
    }

    fun signOut() = keep(null)

    /** Opens Spotify's page. The answer comes back to [finish] through [REDIRECT]. */
    fun start(context: Context, clientId: String) {
        val verifier = random(64)
        val state = random(16)
        // Kept on disk: Android may drop the app while the browser is in front.
        secure.put("spotify-pending", "$clientId $verifier $state")
        val challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray()), FLAGS)
        val url = Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId).appendQueryParameter("response_type", "code").appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("scope", "playlist-read-private playlist-read-collaborative user-library-read")
            .appendQueryParameter("code_challenge_method", "S256").appendQueryParameter("code_challenge", challenge).appendQueryParameter("state", state).build()
        context.startActivity(Intent(Intent.ACTION_VIEW, url))
    }

    suspend fun finish(answer: Uri) = withContext(Dispatchers.IO) {
        val (clientId, verifier, state) = secure.get("spotify-pending")?.split(' ')?.takeIf { it.size == 3 } ?: throw IOException("Start the Spotify sign-in again")
        secure.put("spotify-pending", null)
        // An answer to a question this app did not ask is not trusted.
        if (answer.getQueryParameter("state") != state) throw IOException("Start the Spotify sign-in again")
        val code = answer.getQueryParameter("code") ?: throw IOException("Spotify sign-in was cancelled")
        token(clientId, mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to REDIRECT, "client_id" to clientId, "code_verifier" to verifier), "")
    }

    private fun token(clientId: String, form: Map<String, String>, oldRefresh: String) {
        val c = URL("https://accounts.spotify.com/api/token").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 12_000; c.readTimeout = 15_000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { out -> out.write(form.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }.encodeToByteArray()) }
        if (c.responseCode != 200) {
            if (c.responseCode == 400 && oldRefresh.isNotEmpty()) keep(null)
            throw IOException("Spotify refused the sign-in (${c.responseCode}). Check the client ID and redirect address.")
        }
        val root = json.parseToJsonElement(c.inputStream.use { it.readBytes().decodeToString() }).jsonObject
        keep(SpotifySession(clientId, root.text("access_token")!!, root.text("refresh_token") ?: oldRefresh, System.currentTimeMillis() + (root.text("expires_in")?.toLongOrNull() ?: 3600) * 1000))
    }

    private fun get(url: String): JsonObject {
        var s = _session.value ?: throw IOException("Not signed in to Spotify")
        if (System.currentTimeMillis() > s.expiresAt - 60_000) {
            token(s.clientId, mapOf("grant_type" to "refresh_token", "refresh_token" to s.refresh, "client_id" to s.clientId), s.refresh)
            s = _session.value!!
        }
        repeat(3) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 12_000; c.readTimeout = 15_000
            c.setRequestProperty("Authorization", "Bearer ${s.access}")
            when (c.responseCode) {
                200 -> return json.parseToJsonElement(c.inputStream.use { it.readBytes().decodeToString() }).jsonObject
                429 -> Thread.sleep(((c.getHeaderField("Retry-After")?.toLongOrNull() ?: 2) * 1000).coerceAtMost(15_000))
                else -> throw HttpFailure(c.responseCode)
            }
        }
        throw IOException("Spotify is busy. Try again in a minute.")
    }

    private class HttpFailure(val code: Int) : IOException("Spotify answered $code")

    suspend fun playlists(): List<SpotifyList> = withContext(Dispatchers.IO) {
        val lists = ArrayList<SpotifyList>()
        lists += SpotifyList(LIKED, "Liked Songs", get("$API/me/tracks?limit=1").text("total")?.toIntOrNull() ?: 0, null)
        var next: String? = "$API/me/playlists?limit=50"
        while (next != null) {
            val page = get(next)
            (page["items"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.forEach { p ->
                val holder = (p["items"] ?: p["tracks"]) as? JsonObject
                lists += SpotifyList(p.text("id") ?: return@forEach, p.text("name").orEmpty(), holder?.text("total")?.toIntOrNull() ?: 0,
                    ((p["images"] as? JsonArray)?.firstOrNull() as? JsonObject)?.text("url"))
            }
            next = page.text("next")
        }
        lists
    }

    suspend fun tracks(id: String): List<SpotifyTrack> = withContext(Dispatchers.IO) {
        val tracks = ArrayList<SpotifyTrack>()
        // Spotify renamed this address; older apps are still answered at the old one.
        var next: String? = if (id == LIKED) "$API/me/tracks?limit=50" else "$API/playlists/$id/items?limit=50"
        while (next != null) {
            val page = try { get(next) } catch (e: HttpFailure) {
                if (e.code in setOf(403, 404) && next!!.contains("/items?")) get("$API/playlists/$id/tracks?limit=50") else throw e
            }
            (page["items"] as? JsonArray).orEmpty().forEach { entry ->
                val t = (entry as? JsonObject)?.let { it["track"] ?: it["item"] } as? JsonObject ?: return@forEach
                val artists = (t["artists"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.text("name") }
                tracks += SpotifyTrack(t.text("name") ?: return@forEach, artists.joinToString(", "), t.text("duration_ms")?.toLongOrNull() ?: 0)
            }
            next = page.text("next")
        }
        tracks
    }

    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
    private fun random(bytes: Int) = Base64.encodeToString(ByteArray(bytes).also(SecureRandom()::nextBytes), FLAGS)

    companion object {
        const val REDIRECT = "appymusic://spotify"
        const val LIKED = "liked"
        private const val API = "https://api.spotify.com/v1"
        private const val FLAGS = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
    }
}
