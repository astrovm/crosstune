package com.astrovm.crosstune

import android.graphics.Bitmap
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-memory stand-in for Spotify's web endpoints so tests never touch the network.
 */
class FakeSpotify : Interceptor {
    val requestedUrls: MutableList<String> = CopyOnWriteArrayList()

    /** What each request sent, empty for a GET. */
    val requestBodies: MutableList<String> = CopyOnWriteArrayList()

    /** The headers of each request, for a test of what a request says about itself. */
    val requestHeaders: MutableList<Pair<String, String>> = CopyOnWriteArrayList()

    @Volatile
    var handler: (Request) -> Response = { request -> html(request, "") }

    /**
     * Each call is answered by the [handler] set when the app made it, not the one set when it reaches this fake, maybe
     * later, on a thread of its own: a test that changes [handler] can't change the answer to a call already out. Set it
     * before anything is asked. Off, as by default, a call gets whatever [handler] is set by then.
     */
    @Volatile
    var answerAsAsked = false

    private val handlerWhenAsked: MutableMap<Call, (Request) -> Response> = Collections.synchronizedMap(WeakHashMap())

    private val started = AtomicInteger()
    private val ended = AtomicInteger()

    /**
     * Calls the app has asked through [client] or [inlineClient], counted as each starts: before this fake records its
     * URL in [requestedUrls], which happens only once the call reaches it.
     */
    val callsStarted: Int get() = started.get()

    /** Those of [callsStarted] that are over, answered or failed. */
    val callsEnded: Int get() = ended.get()

    /** Calls asked that aren't over yet: none once all the app asked is answered. */
    val callsOut: Int get() = ended.get().let { over -> started.get() - over }

    /** Made with each call, on the thread that makes it; told when it's asked, on that thread too, and when it's over. */
    private val asked = EventListener.Factory { call ->
        if (answerAsAsked) handlerWhenAsked[call] = handler
        object : EventListener() {
            override fun callStart(call: Call) {
                started.incrementAndGet()
            }

            override fun callEnd(call: Call) {
                ended.incrementAndGet()
            }

            override fun callFailed(call: Call, ioe: IOException) {
                ended.incrementAndGet()
            }
        }
    }

    /** How long each answer takes to arrive, for a test of a lookup that runs out of time. */
    @Volatile
    var delayMillis: Long = 0

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Some tests wait for a URL before reading its body. Publish the body first.
        val body = bodyOf(request)
        synchronized(this) {
            requestBodies += body
            requestedUrls += request.url.toString()
        }
        request.headers.forEach { (name, value) -> requestHeaders += name to value }
        if (delayMillis > 0) Thread.sleep(delayMillis)
        return (handlerWhenAsked.remove(chain.call()) ?: handler)(request)
    }

    fun client(): OkHttpClient = base.newBuilder().dispatcher(Dispatcher(requestThreads)).eventListenerFactory(asked).addInterceptor(this).build()

    /**
     * A client that answers on the thread that asks, at once, so a lookup started on the main looper ends
     * within the looper's idle, before a test moves the clock, with no thread of its own to wait for.
     */
    fun inlineClient(): OkHttpClient = OkHttpClient.Builder().dispatcher(Dispatcher(Inline)).eventListenerFactory(asked).addInterceptor(this).build()

    /** Runs each task as it's handed over, on that thread. */
    private object Inline : AbstractExecutorService() {
        override fun execute(command: Runnable) = command.run()
        override fun shutdown() = Unit
        override fun shutdownNow(): List<Runnable> = emptyList()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    companion object {
        // Each test can make several clients. Reuse their threads instead of leaving thousands
        // idle for OkHttp's keep-alive period while the rest of the suite starts.
        private val requestThreads = Executors.newCachedThreadPool { task -> Thread(task, "Fake HTTP").apply { isDaemon = true } }

        // A client made from nothing reads and indexes every certificate Android trusts. One made from this one keeps
        // what this one read: made from nothing each time, they took 6% of the unit tests' processor time on CI.
        private val base = OkHttpClient()
        private val HTML = "text/html; charset=utf-8".toMediaType()

        /**
         * What [request] sent, empty for a GET. A handler reads this rather than the last of [requestBodies],
         * which may be another request's when lookups run at the same time.
         */
        fun bodyOf(request: Request): String = request.body?.let { body -> Buffer().also(body::writeTo).readUtf8() }.orEmpty()

        fun html(request: Request, body: String, finalUrl: String? = null, code: Int = 200): Response {
            val servedRequest = finalUrl?.let { request.newBuilder().url(it).build() } ?: request
            return Response.Builder()
                .request(servedRequest)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Status $code")
                .body(body.toResponseBody(HTML))
                .build()
        }

        fun brokenBody(request: Request): Response {
            val failing = object : ForwardingSource(Buffer()) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    throw IOException("stream reset")
                }
            }
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(failing.buffer().asResponseBody(HTML, -1))
                .build()
        }

        /** Spotify's embedded page of an artist, with their most played [songs] by title, id and seconds, each credited to [credit]. */
        fun artistPage(credit: String, vararg songs: Triple<String, String, Int>): String = """<script id="__NEXT_DATA__" type="application/json">""" +
            """{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[""" +
            songs.joinToString(",") { (title, id, seconds) -> """{"title":"$title","subtitle":"$credit","uri":"spotify:track:$id","duration":${seconds * 1000}}""" } +
            "]}}}}}}</script>"

        fun trackPage(title: String?, description: String?, image: String? = null): String = buildString {
            append("<html><head>")
            if (title != null) append("<meta property=\"og:title\" content=\"$title\"/>")
            if (description != null) append("<meta property=\"og:description\" content=\"$description\"/>")
            if (image != null) append("<meta property=\"og:image\" content=\"$image\"/>")
            append("</head><body></body></html>")
        }

        /** A small real PNG, so decoding behaves as it would on a device. */
        fun png(size: Int = 4): ByteArray = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()

        fun image(request: Request, bytes: ByteArray, code: Int = 200): Response = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Status $code")
            .body(bytes.toResponseBody("image/png".toMediaType()))
            .build()
    }
}
