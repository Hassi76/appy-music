/* The sign-in flow and the page probe follow BitChord's YtMusicLoginScreen (GPL-3.0-or-later). */
package com.halo.music.account

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.halo.music.HaloApp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Google's own sign-in page, in a window of its own. The app never sees what is typed there; once
 * YouTube Music itself is showing, the listener confirms the account and the session is kept.
 */
class LoginActivity : ComponentActivity() {
    private lateinit var web: WebView
    private lateinit var confirm: TextView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        fun button(label: String, color: Int, action: () -> Unit) = TextView(this).apply {
            text = label; textSize = 16f; setTextColor(color); typeface = Typeface.DEFAULT_BOLD
            setPadding(pad, pad, pad, pad); setOnClickListener { action() }
        }
        confirm = button("Use This Account", Color.parseColor("#FF375F")) { capture() }.apply { isEnabled = false; alpha = 0.35f }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#141416"))
            addView(button("Cancel", Color.WHITE) { finish() })
            addView(TextView(this@LoginActivity).apply { gravity = Gravity.CENTER; setTextColor(Color.GRAY); textSize = 12f; tag = "host" }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(confirm)
        }
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    // Always show whose page this is: a password is about to be typed into it.
                    bar.findViewWithTag<TextView>("host").text = android.net.Uri.parse(url.orEmpty()).host.orEmpty()
                    val ready = url?.startsWith(MUSIC) == true
                    confirm.isEnabled = ready
                    confirm.alpha = if (ready) 1f else 0.35f
                }
            }
            loadUrl(LOGIN)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#141416"))
            addView(bar)
            addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) { if (web.canGoBack()) web.goBack() else finish() }
    }

    private fun capture() {
        val cookies = CookieManager.getInstance().getCookie(MUSIC).orEmpty()
        web.evaluateJavascript(PROBE) { raw ->
            val page = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
            fun text(name: String) = (page?.get(name) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            if (text("loggedIn") != "true" || !cookies.contains("SAPISID")) {
                android.widget.Toast.makeText(this, "Not signed in yet. Finish signing in first.", android.widget.Toast.LENGTH_LONG).show()
                return@evaluateJavascript
            }
            HaloApp.get().google.signIn(GoogleSession(cookies, text("pageId"), text("dataSyncId"), text("authUser") ?: "0", text("visitorData"), text("clientVersion")))
            finish()
        }
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    companion object {
        private const val MUSIC = "https://music.youtube.com"
        private const val LOGIN = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&prompt=select_account&continue=https%3A%2F%2Fmusic.youtube.com%2F"
        private const val PROBE = """(function () { try {
            if (!window.ytcfg || !window.ytcfg.get) return null;
            var get = function (k) { var v = window.ytcfg.get(k); return (v === undefined || v === null || v === '') ? null : String(v); };
            return { loggedIn: String(!!window.ytcfg.get('LOGGED_IN')), pageId: get('DELEGATED_SESSION_ID'), dataSyncId: get('DATASYNC_ID'),
                authUser: get('SESSION_INDEX'), visitorData: get('VISITOR_DATA'), clientVersion: get('INNERTUBE_CLIENT_VERSION') };
        } catch (e) { return null; } })()"""

        /** Forgets Google's cookies in the in-app browser, so the next sign-in starts clean. */
        fun forget() = runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            android.webkit.WebStorage.getInstance().deleteAllData()
        }
    }
}
