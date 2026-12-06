package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Fetches [url] into [file], and keeps it only when it's the very file it was tried with, by its
 * [sha256] and at most [maxBytes] bytes: one cut short, oversized or changed is no use. Written to
 * a unique part file per try, so overlapping tries never corrupt each other and [file] is whole or
 * not there. Stops immediately when the coroutine is cancelled, when [keepGoing] turns false (e.g.
 * Wi-Fi drops to mobile data), or when transfer progress falls below [DOWNLOAD_MIN_BYTES_PER_SECOND].
 */
internal suspend fun OkHttpClient.fetchChecked(
    url: String,
    sha256: String,
    file: File,
    maxBytes: Long,
    keepGoing: () -> Boolean,
): Boolean = fetchChecked(url, sha256, file, maxBytes, keepGoing, DOWNLOAD_READ_TIMEOUT_MS, ::downloadClockMs)

/** Same as [fetchChecked], with injectable [readTimeoutMs] and [clockMs] for deterministic tests. */
internal suspend fun OkHttpClient.fetchChecked(
    url: String,
    sha256: String,
    file: File,
    maxBytes: Long,
    keepGoing: () -> Boolean,
    readTimeoutMs: Long,
    clockMs: () -> Long,
): Boolean {
    if (!keepGoing()) return false
    file.parentFile?.mkdirs()
    val part = File.createTempFile("part-${file.name}.", ".part", file.parentFile)
    val call = downloadClient(maxBytes, keepGoing, readTimeoutMs).newCall(Request.Builder().url(url).build())
    return try {
        call.executeCancellable { response ->
            val length = response.body.contentLength()
            if (!response.isSuccessful || length > maxBytes) return@executeCancellable false
            copyHashed(response.body.byteStream(), part, sha256, maxBytes, keepGoing, clockMs) && part.renameTo(file)
        }
    } catch (_: IOException) {
        currentCoroutineContext().ensureActive()
        false
    } finally {
        part.delete()
    }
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

/**
 * Copies [input] into [part], returning true only when the whole stream matches [sha256] without
 * exceeding [maxBytes], losing [keepGoing], or dropping below [DOWNLOAD_MIN_BYTES_PER_SECOND].
 */
private fun copyHashed(
    input: InputStream,
    part: File,
    sha256: String,
    maxBytes: Long,
    keepGoing: () -> Boolean,
    clockMs: () -> Long,
): Boolean {
    val digest = MessageDigest.getInstance("SHA-256")
    var written = 0L
    var windowStartMs = clockMs()
    var windowBytes = 0L
    part.outputStream().use { out ->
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
            if (written > maxBytes || !keepGoing() || tooSlow) return false
            if (elapsedMs >= DOWNLOAD_PROGRESS_WINDOW_MS) {
                windowStartMs = nowMs
                windowBytes = 0L
            }
            digest.update(buffer, 0, read)
            out.write(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) } == sha256
}

private const val BUFFER = 64 * 1024
