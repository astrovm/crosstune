package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.coroutines.executeAsync
import org.json.JSONException
import java.io.IOException
import java.util.concurrent.TimeUnit

/** No lookup should keep the user waiting longer than this, however slowly a server answers. */
private const val CALL_TIMEOUT_SECONDS = 20L

/** Reaching the server for a big file should not hang longer than a lookup. */
internal const val DOWNLOAD_CONNECT_TIMEOUT_MS = 20_000L

/** A big file can take minutes on a slow link, so silence only fails it once it reaches the progress window. */
internal const val DOWNLOAD_READ_TIMEOUT_MS = 60_000L

/**
 * Sustained-progress floor for big downloads: 2 KB/s (16 kbit/s, 120 KB per minute). Low enough
 * that a steady EDGE link (~10-15 KB/s) or a slow link with brief dips still finishes, while a
 * server trickling bytes every 59 s (~0.02 B/s) fails after one minute and total call time stays
 * bounded.
 */
internal const val DOWNLOAD_MIN_BYTES_PER_SECOND = 2_000L

/** How long a big download gets before sustained progress must meet [DOWNLOAD_MIN_BYTES_PER_SECOND]. */
internal const val DOWNLOAD_PROGRESS_WINDOW_MS = 60_000L

/** Pages and API responses are far smaller; anything bigger isn't what Crosstune asked for. */
internal const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

internal fun httpClient(): OkHttpClient =
    OkHttpClient.Builder().callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()

/** Monotonic milliseconds for tracking download progress without relying on Android's SystemClock. */
internal fun downloadClockMs(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

/**
 * Total call timeout for a file of at most [maxBytes] bytes: connect budget plus transfer time at
 * [DOWNLOAD_MIN_BYTES_PER_SECOND], never shorter than [DOWNLOAD_READ_TIMEOUT_MS] for tiny files.
 */
internal fun downloadCallTimeoutMs(maxBytes: Long): Long =
    maxOf(DOWNLOAD_READ_TIMEOUT_MS, DOWNLOAD_CONNECT_TIMEOUT_MS + maxBytes * 1_000L / DOWNLOAD_MIN_BYTES_PER_SECOND)

/**
 * Derives a client for big files, like UniDic (46 MB) and the speech model (32 MB): a total call
 * timeout sized for [maxBytes] at [DOWNLOAD_MIN_BYTES_PER_SECOND] so a slow link can finish without
 * hanging forever, connect and read timeouts to fail silent transfers, and a network check before
 * each connection (including redirects) so automatic downloads stop if the network becomes metered.
 */
internal fun OkHttpClient.downloadClient(
    maxBytes: Long,
    keepGoing: () -> Boolean,
    readTimeoutMs: Long,
): OkHttpClient = newBuilder()
    .callTimeout(downloadCallTimeoutMs(maxBytes), TimeUnit.MILLISECONDS)
    .connectTimeout(DOWNLOAD_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
    .dns { host ->
        if (!keepGoing()) throw IOException("Download stopped because the network is no longer allowed")
        dns.lookup(host)
    }
    .addNetworkInterceptor { chain ->
        if (!keepGoing()) throw IOException("Download stopped because the network is no longer allowed")
        chain.proceed(chain.request())
    }
    .build()

/**
 * Asks [this], hands the answer to [read], and closes it, all on [io]. Android stops the app for any
 * use of the network on the main thread, and closing an answer that wasn't read to its end, as an
 * error, a redirect or one too big isn't, still sends the server word to stop.
 */
internal suspend fun <T> Call.answer(io: CoroutineDispatcher, read: suspend (Response) -> T): T =
    withContext(io) { executeAsync().use { read(it) } }

/** Like [ResponseBody.bytes], but fails instead of reading more than [maxBytes] into memory. */
internal fun ResponseBody.bytesAtMost(maxBytes: Long = MAX_RESPONSE_BYTES): ByteArray {
    val source = source()
    if (source.request(maxBytes + 1)) throw IOException("Response is larger than $maxBytes bytes")
    return source.buffer.readByteArray()
}

/** Like [ResponseBody.string], but fails instead of reading more than [maxBytes] into memory. */
internal fun ResponseBody.stringAtMost(maxBytes: Long = MAX_RESPONSE_BYTES): String =
    String(bytesAtMost(maxBytes), contentType()?.charset() ?: Charsets.UTF_8)

/**
 * [block]'s answer, or [fallback] when the network fails or what came back isn't the JSON it should be:
 * only those two, so a lookup that's cancelled still stops, and any other error still shows.
 */
internal inline fun <T> answeredOr(fallback: T, block: () -> T): T = try {
    block()
} catch (_: IOException) {
    fallback
} catch (_: JSONException) {
    fallback
}
