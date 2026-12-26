package com.halo.music.online

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.halo.music.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A newer version, and the file of it that suits this phone. */
@Serializable
data class Update(val version: String, val notes: List<String>, val url: String, val bytes: Long, val sha256: String?)

/**
 * Looks for a newer Appy Music among the project's own releases, fetches it when asked, and hands it to
 * Android to install. A file is only offered when its checksum fits and it is this app, signed by the same key.
 */
class Updates(private val context: Context, private val scope: CoroutineScope) {
    sealed interface State {
        data object None : State
        data object Looking : State
        /** Asked for by hand, and there is nothing newer. */
        data object Latest : State
        class Found(val update: Update) : State
        class Fetching(val update: Update, val part: Float) : State
        class Ready(val update: Update, val file: File) : State
        class Failed(val update: Update?, val why: String) : State
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val kept = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val folder = File(context.cacheDir, "updates")
    private val _state = MutableStateFlow<State>(State.None)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    /** Once in a while as the app opens. Says nothing when it fails, or when this version was put off. */
    fun glance() {
        if (job?.isActive == true || _state.value !is State.None) return
        job = scope.launch {
            val known = kept.getString("found", null)?.let { runCatching { json.decodeFromString<Update>(it) }.getOrNull() }?.takeIf { newer(it.version, BuildConfig.VERSION_NAME) }
            if (known == null) withContext(Dispatchers.IO) { folder.deleteRecursively() }
            val due = System.currentTimeMillis() - kept.getLong("looked", 0) !in 0..EVERY
            val found = if (due) try { look() } catch (e: CancellationException) { throw e } catch (_: Exception) { known } else known
            if (found != null && found.version != kept.getString("later", null)) _state.value = State.Found(found)
        }
    }

    /** Asked for by hand: always looks, and always answers. */
    fun check() {
        if (job?.isActive == true) return
        job = scope.launch {
            _state.value = State.Looking
            _state.value = try { look()?.let { State.Found(it) } ?: State.Latest } catch (e: CancellationException) { throw e } catch (e: Exception) { State.Failed(null, PlaylistLink.said(e)) }
        }
    }

    fun later(update: Update) {
        kept.edit().putString("later", update.version).apply()
        _state.value = State.None
    }

    private suspend fun look(): Update? = withContext(Dispatchers.IO) {
        val found = pick(PlaylistLink.get(BuildConfig.UPDATES, mapOf("Accept" to "application/vnd.github+json")), BuildConfig.VERSION_NAME, Build.SUPPORTED_ABIS.toList())
        kept.edit().putLong("looked", System.currentTimeMillis()).putString("found", found?.let { json.encodeToString(Update.serializer(), it) }).apply()
        found
    }

    fun fetch(update: Update) {
        if (job?.isActive == true) return
        job = scope.launch {
            _state.value = State.Fetching(update, 0f)
            _state.value = try {
                State.Ready(update, withContext(Dispatchers.IO) { save(update) { part -> ensureActive(); _state.value = State.Fetching(update, part) } })
            } catch (e: CancellationException) {
                _state.value = State.Found(update)
                throw e
            } catch (e: Exception) { State.Failed(update, PlaylistLink.said(e)) }
        }
    }

    fun stop() { job?.cancel() }

    private fun save(update: Update, progress: (Float) -> Unit): File {
        folder.mkdirs()
        val file = File(folder, "AppyMusic-${update.version}.apk")
        if (file.exists() && fits(file, update)) return file.also(::mine)
        folder.listFiles()?.forEach { it.delete() }
        if (folder.usableSpace < update.bytes * 2) throw IOException("There is not enough free space. ${update.bytes * 2 shr 20} MB is needed.")
        val part = File(file.path + ".part")
        val c = URL(update.url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        if (c.responseCode != 200) throw IOException("The download did not start (${c.responseCode}). Try again later.")
        c.inputStream.use { input -> part.outputStream().use { out ->
            val some = ByteArray(1 shl 16)
            var done = 0L
            var told = 0L
            while (true) {
                val n = input.read(some)
                if (n < 0) break
                out.write(some, 0, n)
                done += n
                if (done > update.bytes + 1_000_000) throw IOException("The download is not the file that was announced")
                if (done - told > 400_000) { told = done; progress((done.toFloat() / update.bytes).coerceIn(0f, 1f)) }
            }
        } }
        if (!fits(part, update)) { part.delete(); throw IOException("The download was damaged on the way. Try again.") }
        if (!part.renameTo(file)) throw IOException("The update could not be saved")
        return file.also(::mine)
    }

    private fun fits(file: File, update: Update): Boolean {
        if (file.length() != update.bytes) return false
        val wanted = update.sha256 ?: return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val some = ByteArray(1 shl 16); while (true) { val n = input.read(some); if (n < 0) break; digest.update(some, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it) } == wanted
    }

    /** Android checks this as well, but only after asking; a stranger's file should not get that far. */
    private fun mine(file: File) {
        val manager = context.packageManager
        val theirs = manager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
        val own = manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val same = theirs != null && theirs.packageName == context.packageName && theirs.longVersionCode > own.longVersionCode &&
            theirs.signingInfo?.apkContentsSigners?.toSet() == own.signingInfo?.apkContentsSigners?.toSet()
        if (!same) { file.delete(); throw IOException("That file is not a newer Appy Music from the same maker, so it was thrown away") }
    }

    /** Opens Android's own "update this app?" question, or first the page where the listener allows it to be asked. */
    fun install(from: Context, file: File) {
        val go = if (!context.packageManager.canRequestPackageInstalls()) Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        else Intent(Intent.ACTION_VIEW).setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.updates", file), "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        from.startActivity(go)
    }

    companion object {
        private const val EVERY = 12 * 3_600_000L

        private fun numbers(version: String) = Regex("\\d+").findAll(version.substringBefore('-')).map { it.value.toIntOrNull() ?: 0 }.toList()

        internal fun newer(one: String, than: String): Boolean {
            val a = numbers(one); val b = numbers(than)
            for (i in 0 until maxOf(a.size, b.size)) { val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
            return false
        }

        /** The newest finished release with something for Android in it: one made only for the PC or iPhone is no update here. */
        internal fun pick(releases: String, current: String, abis: List<String>): Update? {
            val all = Json.parseToJsonElement(releases) as? JsonArray ?: return null
            fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
            return all.filterIsInstance<JsonObject>().filter { it.text("draft") != "true" && it.text("prerelease") != "true" }.mapNotNull { r ->
                val version = r.text("tag_name")?.removePrefix("v") ?: return@mapNotNull null
                val files = (r["assets"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                fun named(end: String) = files.firstOrNull { it.text("name").orEmpty().endsWith(end) }
                val fitting = when { "arm64-v8a" in abis -> named("-Android-arm64.apk"); "armeabi-v7a" in abis -> named("-Android-armv7.apk"); else -> null } ?: named("-Android.apk") ?: return@mapNotNull null
                val url = fitting.text("browser_download_url")?.takeIf { it.startsWith("https://github.com/") || BuildConfig.UPDATES.startsWith("http://") } ?: return@mapNotNull null
                Update(version, notes(r.text("body").orEmpty()), url, fitting.text("size")?.toLongOrNull() ?: return@mapNotNull null, fitting.text("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"))
            }.filter { newer(it.version, current) }.maxWithOrNull { a, b -> if (newer(a.version, b.version)) 1 else if (newer(b.version, a.version)) -1 else 0 }
        }

        /** What is new, in up to four plain lines. */
        internal fun notes(body: String): List<String> = body.lineSequence().map { it.trim() }.filter { it.startsWith("- ") || it.startsWith("* ") }
            .map { it.drop(2).replace(Regex("\\[([^]]*)]\\([^)]*\\)"), "$1").replace(Regex("[*_`]"), "").trim() }.filter { it.isNotEmpty() }.take(4).toList()
    }
}
