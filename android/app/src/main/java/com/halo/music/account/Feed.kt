package com.halo.music.account

import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One of YouTube Music's pages as last seen. It is kept on disk, so the app opens onto it and freshens it behind. */
class Feed(private val scope: CoroutineScope, private val file: File, private val who: () -> String?, private val read: suspend () -> List<Shelf>) {
    class State(val shelves: List<Shelf> = emptyList(), val busy: Boolean = false, val trouble: String? = null)

    @Serializable
    private class Kept(val who: String?, val at: Long, val shelves: List<Shelf>)

    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(State(busy = true))
    val state: StateFlow<State> = _state
    private var seen: Kept? = null
    private var job: Job? = null

    /** Shows what there is, and asks again when it is old, somebody else's, or [now]. */
    fun refresh(now: Boolean = false) {
        if (job?.isActive == true) return
        job = scope.launch {
            val owner = who()
            if (seen == null) seen = withContext(Dispatchers.IO) { runCatching { json.decodeFromString<Kept>(AtomicFile(file).readFully().decodeToString()) }.getOrNull() }
            val kept = seen?.takeIf { it.who == owner && it.shelves.isNotEmpty() }
            _state.value = State(kept?.shelves.orEmpty(), busy = kept == null)
            if (!now && kept != null && System.currentTimeMillis() - kept.at < FRESH) return@launch
            try {
                val fresh = read().filter { it.items.isNotEmpty() }
                if (fresh.isEmpty()) throw java.io.IOException("YouTube Music sent nothing. Try again.")
                val keep = Kept(owner, System.currentTimeMillis(), fresh)
                seen = keep
                _state.value = State(fresh)
                withContext(Dispatchers.IO) {
                    val out = AtomicFile(file)
                    val stream = out.startWrite()
                    runCatching { stream.write(json.encodeToString(Kept.serializer(), keep).encodeToByteArray()) }.onSuccess { out.finishWrite(stream) }.onFailure { out.failWrite(stream) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = State(kept?.shelves.orEmpty(), trouble = com.halo.music.online.PlaylistLink.said(e))
            }
        }
    }

    private companion object { const val FRESH = 30 * 60_000L }
}
