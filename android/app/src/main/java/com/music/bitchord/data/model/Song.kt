package com.music.bitchord.data.model

/** The part of BitChord's song that its TrackMatcher reads. */
data class Song(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val durationText: String? = null,
    val albumName: String? = null,
    val isExplicit: Boolean? = null,
    val isVideo: Boolean = false,
)
