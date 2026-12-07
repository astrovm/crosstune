package com.astrovm.crosstune

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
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
internal const val COVER_MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000L

/** Each address is looked at once in this long, due or not, so one that fails isn't tried again at every draw. */
internal const val COVER_LOOK_EVERY_MS = 60 * 60 * 1000L

/**
 * Downloads cover art with the app's HTTP client and keeps the last few in memory, and, given a
 * [cacheDir], on disk, so Recent shows its covers straight away after the app restarts.
 * Artwork is decoration, so any failure just means no image.
 *
 * A cover on disk shows as it is, never held up by the network. Some addresses keep the same one
 * after the picture changes (a YouTube video's thumbnail does), so, given [checks], one older than
 * [COVER_MAX_AGE_MS] is asked about again in the background, as long as it may be (a network that costs no
 * data): the server answers "not modified" in a few bytes, or sends the new picture, which then
 * replaces the old one on disk and on screen ([refreshed], and [CoverChecks.onChanged]). Offline, on a
 * metered network or on any failure, the old cover stays, without a word. Each address is looked
 * at once an hour at most, however often it's drawn, and one a server says is gone, or answers with
 * something that isn't a picture, waits its week again.
 *
 * The ask carries the date the server gave the cover (`If-Modified-Since`), the same for everyone, and
 * never an ETag back: a server can make that one different for each phone, and read it like a cookie.
 * Without a date, or with a server that ignores it, the answer is the whole cover, and the bytes are compared.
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

    /**
     * The client that asks about old covers. It gives up where one that retries would try again, as the network
     * was only read once, before the first try, and a retry could go out on mobile data.
     */
    @VisibleForTesting
    internal val checkClient: OkHttpClient by lazy { client.newBuilder().retryOnConnectionFailure(false).build() }

    /** Waits for the asks started so far; for tests that look at what they did. */
    @VisibleForTesting
    internal suspend fun checksDone() {
        checks?.scope?.coroutineContext?.job?.children?.toList()?.joinAll()
    }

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
        writeWhole(to, from.readBytes())
        // With the age it had, and the date the server gave it, so it's asked about when it's due.
        to.setLastModified(from.lastModified())
        writeDate(to, readDate(from))
        true
    } catch (_: IOException) {
        // Not copied, it's downloaded instead.
        false
    }

    /** Lets go of [url]'s cover, no song kept offline needing it anymore. */
    suspend fun letGo(url: String) {
        withContext(ioDispatcher) { keptFile(url)?.let { it.delete(); dateFile(it).delete() } }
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
                decode(bytes)?.also { if (file != null) save(file, bytes, prune, response.header("Last-Modified")) }
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun readCached(file: File): Bitmap? =
        if (file.isFile) file.readBytes().let(::decode) else null

    /** Keeps the newest covers: a few long playlists' worth, besides Recent; all of those kept offline, not [prune]d. */
    private fun save(file: File, bytes: ByteArray, prune: Boolean, date: String?) {
        try {
            writeWhole(file, bytes)
            writeDate(file, date)
            if (prune) file.parentFile?.let(::pruneOld)
        } catch (_: IOException) {
            // A cover that isn't kept is just downloaded again next time.
        }
    }

    /**
     * Writes a cover beside itself and moves it into place, so what reads it (a widget, the next start) sees
     * the old cover or the new one whole, and a process that dies mid-write leaves no cut cover behind.
     */
    private fun writeWhole(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val part = File.createTempFile(file.name, PART_SUFFIX, file.parentFile)
        try {
            part.writeBytes(bytes)
            if (!part.renameTo(file)) throw IOException("Could not put ${file.name} in place")
        } finally {
            part.delete()
        }
    }

    /** Drops the oldest covers past [MAX_ON_DISK], with the date kept of each; those files aren't covers, so aren't counted. */
    private fun pruneOld(dir: File) {
        val files = dir.listFiles().orEmpty()
        // What a write that was cut short left, an hour on.
        files.filter { it.name.endsWith(PART_SUFFIX) && clock() - it.lastModified() >= COVER_LOOK_EVERY_MS }.forEach(File::delete)
        val covers = files.filterNot { it.name.endsWith(DATE_SUFFIX) || it.name.endsWith(PART_SUFFIX) }
        covers.sortedByDescending(File::lastModified).drop(MAX_ON_DISK).forEach { it.delete(); dateFile(it).delete() }
    }

    /**
     * Asks the server again about [url]'s cover when the one on disk is older than [COVER_MAX_AGE_MS], in the
     * background, with the date it gave the cover: for the same picture the answer can be a 304 with none in it.
     */
    private fun checkAgain(url: String) {
        val checks = checks ?: return
        // A cover kept as a file, not fetched from anywhere, has nothing to ask.
        val httpUrl = url.toHttpUrlOrNull() ?: return
        val now = clock()
        synchronized(looked) {
            if (looked[url]?.let { now - it < COVER_LOOK_EVERY_MS } == true) return
            looked.put(url, now)
        }
        checks.scope.launch { askAgain(checks, url, httpUrl, now) }
    }

    /** The copies of [url]'s cover on disk now: the kept one first, as it's the one shown. */
    private fun copies(url: String): List<File> = listOfNotNull(keptFile(url), cachedFile(url)).filter(File::isFile)

    /** Asks the server about the cover on disk, if it's due; one found changed is replaced, and [CoverChecks.onChanged] says so. */
    private suspend fun askAgain(checks: CoverChecks, url: String, httpUrl: HttpUrl, now: Long) {
        val due = withContext(ioDispatcher) { copies(url).firstOrNull()?.takeIf { now - it.lastModified() >= COVER_MAX_AGE_MS } } ?: return
        if (!checks.mayCheck()) return
        val changed = try {
            val request = Request.Builder().url(httpUrl).get().apply { readDate(due)?.let { header("If-Modified-Since", it) } }.build()
            checkClient.newCall(request).answer(ioDispatcher) { response ->
                when {
                    // Not changed, or gone for good: asked again in a week, not at every start.
                    response.code == NOT_MODIFIED || response.code in CLIENT_ERRORS -> { startAgain(url, now); false }
                    !response.isSuccessful -> false
                    else -> replace(url, response.body.bytesAtMost(), response.header("Last-Modified"), now)
                }
            }
        } catch (_: IOException) {
            false
        }
        if (changed) checks.onChanged()
    }

    /** What's on disk for [url] is as new as [now] says, so it's due again in a week. */
    private fun startAgain(url: String, now: Long) {
        copies(url).forEach { it.setLastModified(now) }
    }

    /**
     * Puts a cover that came again over every copy of it on disk now, one that was let go of or pruned meanwhile
     * staying gone; whether any picture was another.
     */
    private fun replace(url: String, bytes: ByteArray, date: String?, now: Long): Boolean {
        val bitmap = decode(bytes)
        if (bitmap == null) {
            // Not a picture: asked again in a week.
            startAgain(url, now)
            return false
        }
        var changed = false
        copies(url).forEach { file ->
            if (!file.readBytes().contentEquals(bytes)) {
                writeWhole(file, bytes)
                changed = true
            }
            writeDate(file, date)
            file.setLastModified(now)
        }
        if (changed) {
            cache.put(url, bitmap.asImageBitmap())
            colors.remove(url)
            refreshes.tryEmit(url)
        }
        return changed
    }

    /** The file beside a cover that has the date its server gave it, to ask with. */
    private fun dateFile(file: File): File = File(file.path + DATE_SUFFIX)

    private fun readDate(file: File): String? = dateFile(file).takeIf(File::isFile)?.readText()?.ifEmpty { null }

    private fun writeDate(file: File, date: String?) {
        if (date == null) dateFile(file).delete() else dateFile(file).writeText(date)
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
        val CLIENT_ERRORS = 400..499
        const val DATE_SUFFIX = ".modified"
        const val PART_SUFFIX = ".part"
        const val MAX_SIZE_PX = 400
    }
}
