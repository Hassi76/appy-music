package com.halo.music.library

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import com.halo.music.HaloApp
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.coroutines.launch

@Serializable
data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val track: Int,
    val year: Int,
    val addedAt: Long,
    val genre: String,
    /** A YouTube video id, for a song that is not one of the phone's own files. */
    val remoteId: String? = null,
    val thumb: String? = null,
) {
    val key: String get() = id.toString()
    val uri: Uri get() = if (remoteId != null) Uri.fromFile(HaloApp.get().youtube.file(this)) else ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
}

data class Album(val id: Long, val title: String, val artist: String, val year: Int, val songs: List<Song>) {
    val addedAt: Long = songs.maxOf { it.addedAt }
}

data class Artist(val name: String, val songs: List<Song>, val albums: List<Album>)

/** Everything on the device, grouped once per scan so screens only read lists. */
data class Catalog(
    val songs: List<Song> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val genres: Map<String, List<Song>> = emptyMap(),
    val loaded: Boolean = false,
    /** Songs met on YouTube Music that the listener has played or saved. */
    val online: List<Song> = emptyList(),
) {
    val byId: Map<Long, Song> = (songs + online).associateBy { it.id }
    val albumById: Map<Long, Album> = albums.associateBy { it.id }
    val artistByName: Map<String, Artist> = artists.associateBy { it.name }
}

/** The device's own music, read from MediaStore. Nothing here touches a network. */
class Library(private val context: Context, private val scope: CoroutineScope, store: UserStore) {
    private val _catalog = MutableStateFlow(Catalog())
    val catalog: StateFlow<Catalog> = combine(_catalog, store.data.map { it.online }.distinctUntilChanged()) { c, online -> c.copy(online = online) }
        .stateIn(scope, SharingStarted.Eagerly, Catalog(online = store.data.value.online))

    private var job: Job? = null
    private var observing = false

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh(settleMs = 1_500)
    }

    fun refresh(settleMs: Long = 0) {
        if (!observing) {
            observing = runCatching {
                context.contentResolver.registerContentObserver(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer,
                )
            }.isSuccess
        }
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            delay(settleMs)
            _catalog.value = group(runCatching(::scan).getOrDefault(emptyList()))
        }
    }

    private fun scan(): List<Song> {
        val columns = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.TRACK)
            add(MediaStore.Audio.Media.YEAR)
            add(MediaStore.Audio.Media.DATE_ADDED)
            if (Build.VERSION.SDK_INT >= 30) add(MediaStore.Audio.Media.GENRE)
        }.toTypedArray()
        val songs = ArrayList<Song>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            columns,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= $MIN_SONG_MS",
            null,
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                fun text(i: Int, fallback: String) =
                    c.getString(i)?.trim()?.takeIf { it.isNotEmpty() && it != MediaStore.UNKNOWN_STRING } ?: fallback
                songs += Song(
                    id = c.getLong(0),
                    title = text(1, "Untitled"),
                    artist = text(2, "Unknown Artist"),
                    album = text(3, "Unknown Album"),
                    albumId = c.getLong(4),
                    durationMs = c.getLong(5),
                    track = c.getInt(6),
                    year = c.getInt(7),
                    addedAt = c.getLong(8),
                    genre = if (columns.size > 9) text(9, "") else "",
                )
            }
        }
        return songs
    }

    private fun group(songs: List<Song>): Catalog {
        val albums = songs.groupBy { it.albumId }.map { (id, tracks) ->
            val ordered = tracks.sortedWith(compareBy({ it.track }, { it.title.lowercase() }))
            val artists = tracks.map { it.artist }.distinct()
            Album(
                id = id,
                title = tracks.first().album,
                artist = if (artists.size > 2) "Various Artists" else artists.joinToString(" & "),
                year = tracks.maxOf { it.year },
                songs = ordered,
            )
        }.sortedBy { it.title.lowercase() }
        val albumsById = albums.associateBy { it.id }
        val artists = songs.groupBy { it.artist }.map { (name, tracks) ->
            Artist(name, tracks, tracks.map { it.albumId }.distinct().mapNotNull(albumsById::get).sortedByDescending { it.year })
        }.sortedBy { it.name.lowercase() }
        val genres = songs.filter { it.genre.isNotEmpty() }.groupBy { it.genre }.toSortedMap()
        return Catalog(songs, albums, artists, genres, loaded = true)
    }

    private companion object {
        /** Shorter than this is a ringtone or a voice note. */
        const val MIN_SONG_MS = 20_000
    }
}
