package com.astrovm.crosstune

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest

/** Where covers are kept, in the app's cache. */
internal const val ARTWORK_DIR = "artwork"

/** Where an old cover is asked about again, out of sight, and what's done when its picture changed. */
internal class CoverChecks(
    val scope: CoroutineScope,
    /** Whether it may be asked now: on a network that costs no data, as the big downloads wait for. */
    val mayCheck: () -> Boolean,
    /** Told once a cover's picture changed, e.g. for the widgets to draw it. */
    val onChanged: suspend () -> Unit
)

/** A cover on disk is asked about again once it's this old: covers rarely change, and each ask costs a request. */
internal const val MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000L

/** Each address is looked at once in this long, due or not, so one that fails isn't tried again at every draw. */
internal const val LOOK_EVERY_MS = 60 * 60 * 1000L

/**
 * Downloads cover art with the app's HTTP client and keeps the last few in memory, and, given a
 * [cacheDir], on disk, so Recent shows its covers straight away after the app restarts.
 * Artwork is decoration, so any failure just means no image.
 *
 * A cover on disk shows as it is, never held up by the network. Some addresses keep the same one
 * after the picture changes (a YouTube video's thumbnail does), so, given [checks], one older than
 * [MAX_AGE_MS] is asked about again in the background, as long as it may be (a network that costs no
 * data): the server answers "not modified" in a few bytes, or sends the new picture, which then
 * replaces the old one on disk and on screen ([refreshed], and [CoverChecks.onChanged]). Offline, on a
 * metered network or on any failure, the old cover stays, without a word. Each address is looked
 * at once an hour at most, however often it's drawn.
 */
internal class ArtworkLoader(
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val cacheDir: File? = null,
    /** Where the covers of songs kept offline go, never dropped, away from the app's cache Android may clear. */
    private val keptDir: File? = null,
    /** How an old cover is asked about again; with none, a cover on disk is never asked about. */
    private val checks: CoverChecks? = null,
    private val clock: () -> Long = System::currentTimeMillis
) : Covers {
    /** Sized by memory rather than count, since a playlist's covers come by the hundred. */
    private val cache = object : LruCache<String, ImageBitmap>(MAX_CACHED_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * BYTES_PER_PIXEL
    }

    /** The color each cover leans to, once worked out. */
    private val colors = LruCache<String, Color>(MAX_COLORS)

    /** When each address was last looked at, in [clock]'s time. */
    private val looked = LruCache<String, Long>(MAX_LOOKED)

    private val refreshes = MutableSharedFlow<String>(extraBufferCapacity = MAX_PENDING_REFRESHES, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override val refreshed: SharedFlow<String> = refreshes

    override fun cover(url: String): ImageBitmap? = cache[url]

    override fun color(url: String): Color? = colors[url]

    override fun keepColor(url: String, color: Color) {
        colors.put(url, color)
    }

    suspend fun load(url: String): ImageBitmap? {
        cache[url]?.let { cover -> checkAgain(url); return cover }
        // A cover a music app showed, kept here as a file; none other is read.
        if (url.startsWith("file:")) return withContext(ioDispatcher) { kept(url)?.let(::readCached) }?.let { bitmap -> bitmap.asImageBitmap().also { cache.put(url, it) } }
        val file = cachedFile(url)
        val onDisk = withContext(ioDispatcher) { keptFile(url)?.let(::readCached) ?: file?.let(::readCached) }
        val bitmap = (onDisk ?: download(url, file) ?: return null).asImageBitmap().also { cache.put(url, it) }
        // After it's in memory, so a newer picture that comes back at once isn't written over by this one.
        if (onDisk != null) checkAgain(url)
        return bitmap
    }

    private fun keptFile(url: String): File? = keptDir?.let { File(it, fileName(url)) }

    private fun cachedFile(url: String): File? = cacheDir?.let { File(it, fileName(url)) }

    /** Keeps [url]'s cover for a song kept offline, downloading it unless it's already here; whether it's kept. */
    suspend fun keep(url: String): Boolean {
        val kept = keptFile(url) ?: return false
        if (withContext(ioDispatcher) { kept.isFile }) return true
        val cached = cachedFile(url)
        val copied = cached != null && withContext(ioDispatcher) { cached.isFile && copy(cached, kept) }
        return copied || download(url, kept, prune = false) != null
    }

    private fun copy(from: File, to: File): Boolean = try {
        from.copyTo(to, overwrite = true)
        // With the age it had, and what the server said of it, so it's asked about when it's due.
        to.setLastModified(from.lastModified())
        val validators = validatorsFile(from)
        if (validators.isFile) validators.copyTo(validatorsFile(to), overwrite = true) else validatorsFile(to).delete()
        true
    } catch (_: IOException) {
        // Not copied, it's downloaded instead.
        false
    }

    /** Lets go of [url]'s cover, no song kept offline needing it anymore. */
    suspend fun letGo(url: String) {
        withContext(ioDispatcher) { keptFile(url)?.let { it.delete(); validatorsFile(it).delete() } }
    }

    /** How many bytes the covers of songs kept offline take. */
    suspend fun keptSize(): Long = withContext(ioDispatcher) { keptDir?.listFiles()?.sumOf(File::length) ?: 0L }

    /** The file [url] names, when it's one kept with the covers. */
    private fun kept(url: String): File? {
        val dir = (cacheDir ?: return null).canonicalFile
        val file = runCatching { File(URI(url)).canonicalFile }.getOrNull() ?: return null
        return file.takeIf { it.parentFile == dir }
    }

    private suspend fun download(url: String, file: File?, prune: Boolean = true): Bitmap? {
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        val request = Request.Builder().url(httpUrl).get().build()
        return try {
            client.newCall(request).answer(ioDispatcher) { response ->
                if (!response.isSuccessful) return@answer null
                val bytes = response.body.bytesAtMost()
                decode(bytes)?.also { if (file != null) save(file, bytes, prune, Validators.of(response)) }
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun readCached(file: File): Bitmap? =
        if (file.isFile) file.readBytes().let(::decode) else null

    /** Keeps the newest covers: a few long playlists' worth, besides Recent; all of those kept offline, not [prune]d. */
    private fun save(file: File, bytes: ByteArray, prune: Boolean, validators: Validators) {
        try {
            val dir = file.parentFile
            dir?.mkdirs()
            file.writeBytes(bytes)
            validators.writeTo(validatorsFile(file))
            if (prune && dir != null) pruneOld(dir)
        } catch (_: IOException) {
            // A cover that isn't kept is just downloaded again next time.
        }
    }

    /** Drops the oldest covers past [MAX_ON_DISK], with what the server said of each; those files aren't covers, so aren't counted. */
    private fun pruneOld(dir: File) {
        val covers = dir.listFiles().orEmpty().filterNot { it.name.endsWith(VALIDATORS_SUFFIX) }
        covers.sortedByDescending(File::lastModified).drop(MAX_ON_DISK).forEach { it.delete(); validatorsFile(it).delete() }
    }

    /**
     * Asks the server again about [url]'s cover when the one on disk is older than [MAX_AGE_MS], in the
     * background. The conditional request says what the server sent along with the cover (its ETag, its
     * Last-Modified), so for the same picture the answer is a 304 with no picture in it.
     */
    private fun checkAgain(url: String) {
        val checks = checks ?: return
        // A cover kept as a file, not fetched from anywhere, has nothing to ask.
        val httpUrl = url.toHttpUrlOrNull() ?: return
        val now = clock()
        synchronized(looked) {
            if (looked[url]?.let { now - it < LOOK_EVERY_MS } == true) return
            looked.put(url, now)
        }
        checks.scope.launch { askAgain(checks, url, httpUrl, now) }
    }

    /** Asks the server about the cover on disk, if it's due; one found changed is replaced, and [CoverChecks.onChanged] says so. */
    private suspend fun askAgain(checks: CoverChecks, url: String, httpUrl: HttpUrl, now: Long) {
        val shown = withContext(ioDispatcher) {
            val files = listOfNotNull(keptFile(url), cachedFile(url)).filter(File::isFile)
            files.takeIf { it.isNotEmpty() && now - it.first().lastModified() >= MAX_AGE_MS }
        } ?: return
        if (!checks.mayCheck()) return
        val changed = try {
            val sent = Validators.of(validatorsFile(shown.first()))
            val request = Request.Builder().url(httpUrl).get().apply {
                sent.etag?.let { header("If-None-Match", it) }
                sent.modified?.let { header("If-Modified-Since", it) }
            }.build()
            client.newCall(request).answer(ioDispatcher) { response ->
                when {
                    response.code == NOT_MODIFIED -> { shown.forEach { it.setLastModified(now) }; false }
                    !response.isSuccessful -> false
                    else -> replace(url, shown, response.body.bytesAtMost(), Validators.of(response), now)
                }
            }
        } catch (_: IOException) {
            false
        }
        if (changed) checks.onChanged()
    }

    /** Puts a cover that came again over the ones on disk; whether its picture is another. */
    private fun replace(url: String, files: List<File>, bytes: ByteArray, validators: Validators, now: Long): Boolean {
        val bitmap = decode(bytes) ?: return false
        val changed = !files.first().readBytes().contentEquals(bytes)
        files.forEach { file ->
            if (changed) save(file, bytes, prune = false, validators) else validators.writeTo(validatorsFile(file))
            file.setLastModified(now)
        }
        if (changed) {
            cache.put(url, bitmap.asImageBitmap())
            colors.remove(url)
            refreshes.tryEmit(url)
        }
        return changed
    }

    private fun validatorsFile(file: File): File = File(file.path + VALIDATORS_SUFFIX)

    /** What a server said of a cover, to ask it later if that's still so: its ETag and its Last-Modified. */
    private class Validators(val etag: String?, val modified: String?) {
        fun writeTo(file: File) {
            if (etag == null && modified == null) file.delete() else file.writeText("${etag.orEmpty()}\n${modified.orEmpty()}")
        }

        companion object {
            fun of(response: Response) = Validators(response.header("ETag"), response.header("Last-Modified"))

            fun of(file: File): Validators {
                val lines = file.takeIf(File::isFile)?.readText()?.lines().orEmpty()
                return Validators(lines.getOrNull(0)?.ifEmpty { null }, lines.getOrNull(1)?.ifEmpty { null })
            }
        }
    }

    private fun fileName(url: String): String =
        MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Covers are shown at most ~100dp, so large ones (Deezer's are 1000px) are sampled down to save memory. */
    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= MAX_SIZE_PX) sampleSize *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sampleSize })
    }

    private companion object {
        /** Room for the result, Recent and a screenful or two of a playlist's songs. */
        const val MAX_CACHED_BYTES = 24 * 1024 * 1024
        const val BYTES_PER_PIXEL = 4
        const val MAX_ON_DISK = 600
        const val MAX_COLORS = 200
        const val MAX_LOOKED = 1000
        const val MAX_PENDING_REFRESHES = 64
        const val NOT_MODIFIED = 304
        const val VALIDATORS_SUFFIX = ".validators"
        const val MAX_SIZE_PX = 400
    }
}
