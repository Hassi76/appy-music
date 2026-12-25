package com.halo.music.online

import com.halo.music.library.Settings
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/** Sends everything the app asks the internet through the listener's proxy. Sign-in pages use the phone's own network. */
object ProxyRoute {
    private val system: ProxySelector? = ProxySelector.getDefault()

    /** 0 is none, 1 HTTP, 2 SOCKS5. */
    fun apply(settings: Settings, password: String?) {
        val host = settings.proxyHost.trim()
        if (settings.proxyKind == 0 || host.isEmpty() || settings.proxyPort !in 1..65535) {
            ProxySelector.setDefault(system)
            Authenticator.setDefault(null)
            return
        }
        // Unresolved, so the proxy looks its own name up again if the network changes.
        val proxy = Proxy(if (settings.proxyKind == 2) Proxy.Type.SOCKS else Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, settings.proxyPort))
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?) = listOf(if (uri != null && nearby(uri.host.orEmpty())) Proxy.NO_PROXY else proxy)
            override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) = Unit
        })
        Authenticator.setDefault(if (settings.proxyUser.isEmpty()) null else object : Authenticator() {
            // Only the proxy is told the password, never a site that asks for one.
            override fun getPasswordAuthentication() = if (requestingHost.equals(host, true) && requestingPort == settings.proxyPort) PasswordAuthentication(settings.proxyUser, password.orEmpty().toCharArray()) else null
        })
    }

    /** A server at home is reached directly. */
    internal fun nearby(host: String) = host == "localhost" || host.endsWith(".local") || Regex("(127|10)(\\.\\d{1,3}){3}|(192\\.168|172\\.(1[6-9]|2\\d|3[01]))(\\.\\d{1,3}){2}").matches(host)
}
