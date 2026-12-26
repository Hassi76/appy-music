/* BitChord's choice of a song among search results (TrackMatcher, GPL-3.0-or-later), asked as PlaylistLink.pick does on Android. */
package com.appy.engine

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.TrackMatcher

class Hit(val id: String, val title: String, val artist: String, val seconds: Int)

class SongMatcher {
    /** What went wrong inside, if anything did: not the same as finding nothing. */
    var problem: String? = null
        private set

    /** The id of the hit that is [title] by [artist], or null. [seconds] is 0 when its length is not known. */
    fun pick(title: String, artist: String, seconds: Int, hits: List<Hit>): String? = runCatching {
        val candidates = hits.map { Song(it.id, it.title, it.artist, null, "${it.seconds / 60}:${(it.seconds % 60).toString().padStart(2, '0')}") }
        val target = TrackMatcher.Target(title, artist, seconds.takeIf { it > 0 })
        val best = TrackMatcher.best(candidates, target)
            // The last resort, the first hit, has to share the artist, so a stranger's song never gets in.
            ?: candidates.firstOrNull()?.takeIf { TrackMatcher.sharesArtist(artist, it.artist) && !TrackMatcher.isSevereMismatch(target.durationSec, TrackMatcher.secondsOf(it.durationText)) }
        best?.videoId
    }.onFailure { problem = it.toString() }.getOrNull()
}
