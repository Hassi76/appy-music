package com.music.bitchord.data

import okhttp3.OkHttpClient

/** The one HTTP client the lyrics sources share. */
object Http {
    val client: OkHttpClient by lazy { OkHttpClient() }
}
