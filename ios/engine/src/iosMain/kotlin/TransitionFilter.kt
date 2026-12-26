package com.music.bitchord.playback

/** Where the transition filter counts as open. The filter itself runs in C++ on iPhone (AppyEffect.mm). */
class TransitionFilter private constructor() {
    companion object {
        const val OPEN_HZ = 20_000f
        const val OFF_HZ = 20f
    }
}
