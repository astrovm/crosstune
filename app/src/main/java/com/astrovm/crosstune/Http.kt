package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.coroutines.executeAsync
import org.json.JSONException
import java.io.IOException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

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
internal val downloadClockMs = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }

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

/** A lookup that can stop waiting for a response while another page is still being read. */
internal class CancelBodyReads : AbstractCoroutineContextElement(CancelBodyReads) {
    companion object Key : CoroutineContext.Key<CancelBodyReads>
}

/**
 * Asks [this], hands the answer to [read], and closes it, all on [io]. Android stops the app for any
 * use of the network on the main thread, and closing an answer that wasn't read to its end, as an
 * error, a redirect or one too big isn't, still sends the server word to stop.
 */
internal suspend fun <T> Call.answer(io: CoroutineDispatcher, read: suspend (Response) -> T): T =
    withContext(io) {
        val response = executeAsync()
        if (coroutineContext[CancelBodyReads] == null) return@withContext response.use { read(it) }

        // executeAsync stops listening for cancellation at the headers. A child job can cancel
        // the socket even while this coroutine is blocked reading or closing the body.
        val reading = Job(coroutineContext.job)
        reading.invokeOnCompletion { cause -> if (cause != null) this@answer.cancel() }
        try {
            response.use { read(it) }
        } finally {
            reading.complete()
        }
    }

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
@JvmSynthetic // Called from Kotlin only, where this helper is inlined into the caller.
internal inline fun <T> answeredOr(fallback: T, block: () -> T): T = try {
    block()
} catch (_: IOException) {
    fallback
} catch (_: JSONException) {
    fallback
}

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** [MONTHS] as a pattern; written out, so the pattern tests read the patterns it's in. */
private const val MONTH = "Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec"
private const val TIME = """([0-9]{2}):([0-9]{2}):([0-9]{2})"""

/** One of HTTP's forms of a date, read by [regex], with the groups its [day], [month] and [year] are in; the time's hours, minutes and seconds are in [time] and the two after it. */
private class HttpDateForm(val regex: Regex, val day: Int, val month: Int, val year: Int, val time: Int)

private val IMF_FIXDATE = phoneRegex("""(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), ([0-9]{2}) ($MONTH) ([0-9]{4}) $TIME GMT""")
private val RFC_850 = phoneRegex("""(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday), ([0-9]{2})-($MONTH)-([0-9]{2}) $TIME GMT""")
private val ASCTIME = phoneRegex("""(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) ($MONTH) ([ 0-9][0-9]) $TIME ([0-9]{4})""")

/** HTTP's three forms of a date, as in the extension: IMF-fixdate, RFC 850 and asctime, each with its weekday. */
private val HTTP_DATES = listOf(
    HttpDateForm(IMF_FIXDATE, day = 1, month = 2, year = 3, time = 4),
    HttpDateForm(RFC_850, day = 1, month = 2, year = 3, time = 4),
    HttpDateForm(ASCTIME, day = 2, month = 1, year = 6, time = 3),
)

/**
 * The time [value] names, in ms since 1970, when it's an HTTP date in one of [HTTP_DATES]' forms, and none for anything
 * else, as in the extension: OkHttp's own reading takes most any date, as one in another time zone or on 32 October.
 * RFC 850's two-digit year more than 50 years after [now]'s is the century before, as HTTP asks. The weekday isn't
 * checked against the date, as it says nothing the date doesn't.
 */
internal fun httpDateMillis(value: String, now: Long): Long? =
    HTTP_DATES.firstNotNullOfOrNull { form -> form.regex.matchEntire(value)?.let { form.millis(it.groupValues, now) } }

private fun HttpDateForm.millis(fields: List<String>, now: Long): Long? {
    val written = fields[year]
    val thisYear = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).year
    val inCentury = thisYear - thisYear % 100 + written.toInt()
    val fullYear = when {
        written.length > 2 -> written.toInt()
        inCentury > thisYear + 50 -> inCentury - 100
        else -> inCentury
    }
    return try {
        LocalDateTime.of(fullYear, MONTHS.indexOf(fields[month]) + 1, fields[day].trim().toInt(), fields[time].toInt(), fields[time + 1].toInt(), fields[time + 2].toInt())
            .toInstant(ZoneOffset.UTC).toEpochMilli()
    } catch (_: DateTimeException) {
        // A day the month hasn't, as 32 October, or an hour, minute or second that isn't one.
        null
    }
}

/** iTunes Search API URL with the standard query parameters. */
internal fun itunesSearchUrl(term: String, entity: String, country: String = "us", limit: Int = 10): String =
    LyricsFinder.ITUNES_SEARCH_URL.toHttpUrl().newBuilder()
        .addQueryParameter("term", term)
        .addQueryParameter("country", country)
        .addQueryParameter("entity", entity)
        .addQueryParameter("limit", "$limit")
        .build().toString()

/** iTunes Lookup API URL for [id] in [country], optionally narrowed to [entity] and [limit]. */
internal fun itunesLookupUrl(id: Long, country: String, entity: String? = null, limit: Int? = null): String =
    LyricsFinder.ITUNES_LOOKUP_URL.toHttpUrl().newBuilder()
        .addQueryParameter("id", id.toString())
        .addQueryParameter("country", country)
        .apply {
            entity?.let { addQueryParameter("entity", it) }
            limit?.let { addQueryParameter("limit", "$it") }
        }.build().toString()
