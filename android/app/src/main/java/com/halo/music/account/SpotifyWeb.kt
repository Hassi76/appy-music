/* Signing in through Spotify's own page and reading the player's pass follow BitChord's SpotifyLoginScreen and SpotifyToken (GPL-3.0-or-later). */
package com.halo.music.account

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import com.music.bitchord.data.spotify.SpotifyLibrary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * The listener's own Spotify library, reached the way open.spotify.com reaches it: they sign in on
 * Spotify's page, its session cookie (sp_dc) is kept encrypted on this phone, and the web player
 * itself is opened out of sight when a fresh pass is needed. Only playlists and Liked Songs are read.
 */
class SpotifyWeb(private val context: Context, private val secure: SecureStore) {
    private val _signedIn = MutableStateFlow(secure.get(KEY) != null)
    val signedIn: StateFlow<Boolean> = _signedIn
    private val gate = Mutex()
    private var pass: Pair<String, Long>? = null

    init { SpotifyLibrary.auth = SpotifyLibrary.Auth { SpotifyLibrary.Tokens(bearer(), null) } }

    fun signIn(cookie: String) {
        secure.put(KEY, cookie)
        pass = null
        _signedIn.value = true
    }

    fun signOut() {
        secure.put(KEY, null)
        pass = null
        _signedIn.value = false
        forgetPages()
    }

    suspend fun playlists(): List<SpotifyList> = reading { SpotifyLibrary.playlists().map { SpotifyList(if (it.id == SpotifyLibrary.LIKED_ID) SpotifyAccount.LIKED else it.id, it.name, 0, it.imageUrl) } }

    suspend fun tracks(id: String): List<SpotifyTrack> = reading {
        SpotifyLibrary.tracks(if (id == SpotifyAccount.LIKED) SpotifyLibrary.LIKED_ID else id).map { SpotifyTrack(it.title, it.artist, it.durationMs.toLong()) }
    }

    /** A pass can be turned away before its time. One fresh try, then it is said. */
    private suspend fun <T> reading(block: suspend () -> T): T = try { block() } catch (e: IllegalStateException) {
        pass = null
        try { block() } catch (again: IllegalStateException) { throw IOException(again.message ?: "Spotify did not answer. Try again.", again) }
    }

    private suspend fun bearer(): String = gate.withLock {
        pass?.takeIf { it.second > System.currentTimeMillis() + 60_000 }?.let { return it.first }
        val cookie = secure.get(KEY) ?: throw IOException("Sign in to Spotify first")
        val fresh = withContext(Dispatchers.Main) { harvest(cookie) } ?: throw IOException("Spotify did not let the app in. Check your connection, or sign in again.")
        pass = fresh
        fresh.first
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun harvest(cookie: String): Pair<String, Long>? {
        val found = CompletableDeferred<Pair<String, Long>>()
        val at = AtomicReference<String?>(null)
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setCookie(PLAYER, "sp_dc=$cookie; Domain=.spotify.com; Path=/; Secure; HttpOnly")
            flush()
        }
        // The player skips asking for a pass while an old one lies in its storage.
        ORIGINS.forEach { runCatching { WebStorage.getInstance().deleteOrigin(it) } }
        val web = WebView(context)
        return try {
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.userAgentString = AGENT
            web.addJavascriptInterface(Ear(found) { at.get() }, EAR)
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = !isSpotify(request.url.toString())
                override fun onPageStarted(view: WebView, url: String?, icon: Bitmap?) { at.set(url); view.evaluateJavascript(LISTEN, null) }
                override fun onPageFinished(view: WebView, url: String?) { at.set(url); view.evaluateJavascript(LISTEN, null) }
            }
            web.loadUrl(PLAYER)
            withTimeoutOrNull(25_000) { found.await() }
        } finally {
            web.removeJavascriptInterface(EAR)
            web.stopLoading()
            web.destroy()
        }
    }

    /** Hears the pass the player was given, and nothing from any page that is not Spotify's. */
    private class Ear(private val found: CompletableDeferred<Pair<String, Long>>, private val at: () -> String?) {
        @JavascriptInterface
        fun heard(body: String?) {
            if (body == null || !isSpotify(at())) return
            runCatching {
                val root = Json.parseToJsonElement(body).jsonObject
                fun text(name: String) = (root[name] as? JsonPrimitive)?.contentOrNull
                // A visitor's pass comes first now and then; it cannot see a library.
                if (text("isAnonymous") == "true") return
                val token = text("accessToken")?.ifBlank { null } ?: return
                found.complete(token to (text("accessTokenExpirationTimestampMs")?.toLongOrNull() ?: (System.currentTimeMillis() + 1_800_000)))
            }
        }
    }

    companion object {
        private const val KEY = "spotify-web"
        private const val EAR = "AppyEar"
        const val PLAYER = "https://open.spotify.com/"
        private val ORIGINS = listOf("https://open.spotify.com", "https://accounts.spotify.com")
        private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        internal fun isSpotify(url: String?): Boolean {
            val uri = runCatching { java.net.URI(url ?: return false) }.getOrNull() ?: return false
            val host = uri.host?.lowercase() ?: return false
            return uri.scheme == "https" && (host == "spotify.com" || host.endsWith(".spotify.com"))
        }

        /** The sp_dc cookie out of everything a page has set. */
        internal fun sessionIn(cookies: String?): String? = cookies?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("sp_dc=") }?.substringAfter('=')?.ifBlank { null }

        /** Signs the in-app browser out of Spotify, and leaves YouTube Music's session in it alone. */
        private fun forgetPages() {
            val jar = CookieManager.getInstance()
            ORIGINS.forEach { url ->
                jar.getCookie(url).orEmpty().split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }.forEach { name ->
                    jar.setCookie(url, "$name=; Max-Age=0; Path=/"); jar.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=.spotify.com")
                }
                runCatching { WebStorage.getInstance().deleteOrigin(url) }
            }
            jar.flush()
        }

        private val LISTEN = """(function () {
            if (window.__appy) return; window.__appy = true;
            var mine = function (u) { try { return String(u).indexOf('/api/token') !== -1; } catch (e) { return false; } };
            var tell = function (t) { try { $EAR.heard(t); } catch (e) {} };
            var f = window.fetch;
            if (f) window.fetch = function (input) {
                var r = f.apply(this, arguments);
                if (mine(input && input.url ? input.url : input)) r.then(function (a) { a.clone().text().then(tell).catch(function () {}); }).catch(function () {});
                return r;
            };
            var o = XMLHttpRequest.prototype.open, s = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open = function (m, u) { this.__u = u; return o.apply(this, arguments); };
            XMLHttpRequest.prototype.send = function () { var x = this; x.addEventListener('load', function () { if (mine(x.__u)) try { tell(x.responseText); } catch (e) {} }); return s.apply(this, arguments); };
        })();"""
    }
}
