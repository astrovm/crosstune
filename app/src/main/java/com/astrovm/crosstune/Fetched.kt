package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest

private val tempLock = Any()

/** Temp files and directories held by an in-flight download or unpack in this process. */
private val liveTempPaths: MutableSet<File> = HashSet()

/** Matches both the per-try `.part` files and legacy `<target>.part` files left by older versions. */
internal fun isFetchPartName(name: String, targetName: String): Boolean =
    (name.startsWith("part-") && name.endsWith(".part")) || name == "$targetName.part"

internal fun createTempFileTracked(prefix: String, suffix: String, dir: File?): File = synchronized(tempLock) {
    dir?.mkdirs()
    File.createTempFile(prefix, suffix, dir).also { liveTempPaths += it.absoluteFile.normalize() }
}

internal fun createTempDirTracked(prefix: String, dir: File): File = synchronized(tempLock) {
    dir.mkdirs()
    Files.createTempDirectory(dir.toPath(), prefix).toFile().also { liveTempPaths += it.absoluteFile.normalize() }
}

internal fun deleteTrackedTemp(temp: File) {
    try {
        temp.deleteRecursively()
    } finally {
        synchronized(tempLock) { liveTempPaths.remove(temp.absoluteFile.normalize()) }
    }
}

/**
 * Deletes leftover temp files or directories in [dir] matching [isTemp], skipping any held by a
 * live download or unpack in this process and never touching the published target.
 */
internal fun sweepStaleTemps(dir: File?, isTemp: (String) -> Boolean) {
    val stale = synchronized(tempLock) {
        dir?.listFiles()?.filter { isTemp(it.name) && it.absoluteFile.normalize() !in liveTempPaths }.orEmpty()
    }
    stale.forEach(File::deleteRecursively)
}

private const val MAX_PART_AGE_MS = 7L * 24 * 60 * 60 * 1_000

private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

/**
 * Each download has its own directory. UniDic's destination jar changes on every try, so the key
 * uses the original URL and pinned hash. The name also records the server's total (-1 if unknown).
 * That leaves a recoverable prefix even if Android kills the process in the middle of a write.
 */
internal class DownloadParts(private val dir: File, url: String, sha256: String, private val maxBytes: Long) {
    private val key = MessageDigest.getInstance("SHA-256").apply { update("$url\u0000$sha256".toByteArray()) }.hex()
    private val prefix = "resume-$key."

    /** Pick and claim under the same lock as cleanup. Two tries never append to the same file. */
    fun claim(): File = synchronized(tempLock) {
        val saved = sweep(published = false)
        if (saved == null) createTempFileTracked(prefix, ".-1.part", dir)
        else saved.also { liveTempPaths += it.absoluteFile.normalize() }
    }

    suspend fun release(part: File, resumeOnCancel: Boolean, published: () -> Boolean) {
        if (!resumeOnCancel && !currentCoroutineContext().isActive) part.delete()
        synchronized(tempLock) {
            liveTempPaths.remove(part.absoluteFile.normalize())
            sweep(published())
        }
    }

    /** Keep at most one idle prefix. A later try may have got further before both were interrupted. */
    fun sweep(published: Boolean, now: Long = System.currentTimeMillis()): File? = synchronized(tempLock) {
        val idle = dir.listFiles().orEmpty().filter {
            it.name.startsWith("resume-") && it.name.endsWith(".part") && it.absoluteFile.normalize() !in liveTempPaths
        }
        val best = if (published) null else idle.filter { usable(it, now) }.maxByOrNull(File::length)
        idle.filter { it != best }.forEach(File::delete)
        best
    }

    private fun usable(part: File, now: Long): Boolean {
        if (!part.name.startsWith(prefix) || !part.isFile || Files.isSymbolicLink(part.toPath())) return false
        val total = part.total()
        val limit = if (total == -1L) maxBytes else total
        return limit <= maxBytes && part.length() in 1..limit &&
            now - part.lastModified() in 0..MAX_PART_AGE_MS
    }
}

private fun File.total() = nameWithoutExtension.substringAfterLast('.').toLongOrNull() ?: 0L

/** Set the total before writing, including when a range is the first answer to give one. */
private fun File.withTotal(total: Long): File = synchronized(tempLock) {
    if (total == total()) return this
    val named = File(parentFile, nameWithoutExtension.substringBeforeLast('.') + ".$total.part")
    Files.move(toPath(), named.toPath())
    liveTempPaths.remove(absoluteFile.normalize())
    liveTempPaths += named.absoluteFile.normalize()
    named
}

/** Only a single range from the requested byte to the end can complete the saved file. */
private fun Response.rangeTotal(part: File, maxBytes: Long): Long? {
    val offset = part.length()
    val range = headers("Content-Range").singleOrNull() ?: return null
    val total = range.substringAfterLast('/').toLongOrNull() ?: return null
    if (offset == 0L || total <= offset || total > maxBytes) return null
    if (range != "bytes $offset-${total - 1}/$total") return null
    val expected = part.total()
    val length = body.contentLength()
    if (expected != -1L && expected != total) return null
    return total.takeIf { length == -1L || length == total - offset }
}

internal val syncDownload: (FileOutputStream) -> Unit = { it.fd.sync() }

/**
 * Fetches [url] into [file], and keeps it only when it's the very file it was tried with, by its
 * [sha256] and at most [maxBytes] bytes: one cut short, oversized or changed is no use. Written to
 * a unique part file per try, so overlapping tries never corrupt each other and [file] is whole or
 * not there. Stops immediately when the coroutine is cancelled, when [keepGoing] turns false (e.g.
 * the network becomes metered), or when transfer progress falls below [DOWNLOAD_MIN_BYTES_PER_SECOND].
 */
internal suspend fun OkHttpClient.fetchChecked(
    url: String,
    sha256: String,
    file: File,
    maxBytes: Long,
    keepGoing: () -> Boolean,
    readTimeoutMs: Long = DOWNLOAD_READ_TIMEOUT_MS,
    clockMs: () -> Long = downloadClockMs,
    sync: (FileOutputStream) -> Unit = syncDownload,
    hasRoom: (Long) -> Boolean = { true },
    // A caller replacing an older file cannot tell a successful install by its presence.
    installed: () -> Boolean = { false },
    resumeOnCancel: Boolean = false,
    publish: suspend (File) -> Boolean = { it.renameTo(file) },
): Boolean {
    if (!keepGoing()) return false
    val parent = file.absoluteFile.parentFile ?: return false
    val parts = DownloadParts(parent, url, sha256, maxBytes)
    sweepStaleTemps(parent) { isFetchPartName(it, file.name) }
    var part = try {
        parts.claim()
    } catch (_: IOException) {
        return false
    }
    var published = false
    try {
        val savedComplete = part.savedComplete(sha256, keepGoing)
        // Count only bytes this attempt owns. Another writer's prefix cannot save us any space.
        if (!hasRoom(part.length())) return false
        val verified = savedComplete || downloadToPart(
            url, sha256, maxBytes, keepGoing, readTimeoutMs, clockMs, part
        ) { part = it }
        if (!verified) return false
        published = part.publishVerified(keepGoing, sync, publish)
        return published
    } catch (_: IOException) {
        currentCoroutineContext().ensureActive()
        return false
    } finally {
        // Another instance can finish while this call is still waiting for bytes.
        parts.release(part, resumeOnCancel) { published || installed() }
    }
}

private fun File.savedComplete(sha256: String, keepGoing: () -> Boolean): Boolean {
    if (length() != total()) return false
    if (prefixDigest(keepGoing).hex() == sha256) return true
    writeBytes(byteArrayOf())
    return false
}

private suspend fun File.publishVerified(
    keepGoing: () -> Boolean,
    sync: (FileOutputStream) -> Unit,
    publish: suspend (File) -> Boolean,
): Boolean {
    if (!syncPart(this, sync)) {
        delete()
        return false
    }
    currentCoroutineContext().ensureActive()
    if (!keepGoing()) return false
    val published = try {
        publish(this)
    } catch (_: IOException) {
        false
    }
    if (!published) delete()
    return published
}

private suspend fun OkHttpClient.downloadToPart(
    url: String,
    sha256: String,
    maxBytes: Long,
    keepGoing: () -> Boolean,
    readTimeoutMs: Long,
    clockMs: () -> Long,
    part: File,
    onPartRenamed: (File) -> Unit,
): Boolean {
    var current = part
    val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
    if (current.length() > 0) request.header("Range", "bytes=${current.length()}-")
    val call = downloadClient(maxBytes, keepGoing, readTimeoutMs).newCall(request.build())
    return call.executeCancellable { response ->
        val total = response.downloadTotal(current, maxBytes) ?: return@executeCancellable false
        current = current.withTotal(total).also(onPartRenamed)
        val allowed = { !call.isCanceled() && keepGoing() }
        val checked = copyHashed(response.body.byteStream(), current, sha256, maxBytes, total, allowed, clockMs)
        if (!checked) {
            current.delete()
            return@executeCancellable false
        }
        current = current.withTotal(current.length()).also(onPartRenamed)
        true
    }
}

private fun syncPart(part: File, sync: (FileOutputStream) -> Unit): Boolean = try {
    FileOutputStream(part, true).use(sync)
    true
} catch (_: IOException) {
    false
}

/** A full response replaces any prefix. A rejected range forces a fresh request next time. */
private fun Response.downloadTotal(part: File, maxBytes: Long): Long? {
    val total = when {
        code == 416 -> null
        code != 200 && code != 206 -> return null // A temporary failure can still be retried at this offset.
        headers("Content-Encoding").any { !it.equals("identity", ignoreCase = true) } -> null
        code == 206 -> rangeTotal(part, maxBytes)
        body.contentLength() > maxBytes || header("Content-Range") != null -> null
        else -> {
            if (part.length() != 0L) part.writeBytes(byteArrayOf())
            body.contentLength()
        }
    }
    if (total == null) part.delete()
    return total
}

private suspend fun <T> Call.executeCancellable(block: (Response) -> T): T = coroutineScope {
    // Cancel the OkHttp call synchronously on coroutine cancellation so blocking socket reads unblock at once.
    val canceller = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            cancel()
        }
    }
    try {
        execute().use(block)
    } finally {
        canceller.cancel()
    }
}

/** The saved bytes are untrusted. Hash them again before adding any bytes from the new response. */
private fun File.prefixDigest(keepGoing: () -> Boolean): MessageDigest {
    val digest = MessageDigest.getInstance("SHA-256")
    if (length() != 0L) forEachBlock(BUFFER) { bytes, count ->
        if (!keepGoing()) throw IOException("Download stopped")
        digest.update(bytes, 0, count)
    }
    return digest
}

/**
 * Copies [input] into [part] and returns true only when the whole stream matches [sha256] without
 * exceeding [maxBytes], losing [keepGoing], or dropping below [DOWNLOAD_MIN_BYTES_PER_SECOND].
 */
private fun copyHashed(
    input: InputStream,
    part: File,
    sha256: String,
    maxBytes: Long,
    total: Long,
    keepGoing: () -> Boolean,
    clockMs: () -> Long,
): Boolean {
    val digest = part.prefixDigest(keepGoing)
    val limit = if (total == -1L) maxBytes else total
    val offset = part.length()
    var written = offset
    // Only bytes arriving over the network count towards the progress floor.
    var windowStartMs = clockMs()
    var windowBytes = 0L
    FileOutputStream(part, true).use { out ->
        val buffer = ByteArray(BUFFER)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            written += read
            windowBytes += read
            val nowMs = clockMs()
            val elapsedMs = nowMs - windowStartMs
            val tooSlow = elapsedMs >= DOWNLOAD_PROGRESS_WINDOW_MS &&
                windowBytes * 1_000L < DOWNLOAD_MIN_BYTES_PER_SECOND * elapsedMs
            if (written > limit) return false
            if (tooSlow || !keepGoing()) throw IOException("Download stopped")
            if (elapsedMs >= DOWNLOAD_PROGRESS_WINDOW_MS) {
                windowStartMs = nowMs
                windowBytes = 0L
            }
            digest.update(buffer, 0, read)
            out.write(buffer, 0, read)
        }
    }
    // A short body can be resumed. An empty range would ask for the same bytes forever.
    if (written < total && written > offset) throw IOException("Incomplete download")
    return digest.hex() == sha256
}

private const val BUFFER = 64 * 1024
