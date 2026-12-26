package com.astrovm.crosstune

import java.io.File
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Holds the app to what the shared core in `core/` finds with the same answers from the web, as [CoreAnswersTest] does for what
 * they read. Each line of `core/tests/answers/NAME.jsonl.gz` is one lookup of the app's other tests: what was asked, what the
 * web said and what came of it. Every answer comes at once here. A failing run writes the file as the app now answers to
 * `app/build/core-answers/`.
 */
@RunWith(RobolectricTestRunner::class)
class CoreLookupsTest {
    @Test
    fun `the app resolves each link as the shared core does`() = compare("resolver") { given, client, _ ->
        said(LinkResolver(client, Dispatchers.Unconfined, ServiceApis(client, "US", Dispatchers.Unconfined)).resolve(input(given)))
    }

    /** Plays each lookup of a file, and holds what comes of it to what the file keeps. */
    private fun compare(name: String, play: suspend (JSONObject, OkHttpClient, Told) -> Any?) {
        val scenes = GZIPInputStream(File("../core/tests/answers/$name.jsonl.gz").inputStream()).bufferedReader().use { it.readLines() }.map(::JSONObject)
        val played = scenes.parallelStream().map { scene ->
            scene.put("found", runBlocking { play(scene.getJSONObject("given").put("ask", scene.getString("ask")), Web(scene).client, Told(scene)) } ?: JSONObject.NULL)
        }.toList()
        val differ = played.filter { sorted(it.get("found")) != sorted(it.get("said")) }
        if (differ.isNotEmpty()) {
            val now = File("build/core-answers/$name.jsonl.gz").apply { parentFile?.mkdirs() }
            GZIPOutputStream(now.outputStream()).bufferedWriter().use { file ->
                played.forEach { scene ->
                    val given = scene.getJSONObject("given").apply { remove("ask") }
                    file.write("${JSONObject(scene.toString()).put("given", given).put("said", scene.get("found")).apply { remove("found") }}\n")
                }
            }
        }
        val shown = differ.take(20).joinToString("\n") { "${it.get("test")} given ${it.get("given")}: the app finds ${it.get("found")}, the core ${it.get("said")}" }
        assertEquals("", if (differ.isEmpty()) "" else "${differ.size} of ${scenes.size} differ:\n$shown")
    }

    private fun input(given: JSONObject): LinkInput = when {
        given.has("link") -> LinkInput.Link(link(given.getJSONObject("link")))
        given.has("short") -> LinkInput.ShortLink(given.getString("short"))
        given.has("shazam") -> LinkInput.ShazamTrack(given.getString("shazam"))
        else -> LinkInput.RecognizedSong(given.getString("url"), song(given.getJSONObject("song")))
    }

    private fun said(resolution: Resolution): JSONObject = when (resolution) {
        is Resolution.Resolved -> JSONObject().put("link", written(resolution.link)).put("song", written(resolution.metadata))
        is Resolution.Failed -> JSONObject().put("failed", resolution.error.name).putOpt("link", resolution.link?.let(::written))
    }

    private fun song(said: JSONObject): MusicMetadata = MusicMetadata(
        said.getString("title"), said.getString("artist"), ItemType.valueOf(said.getString("item")), artworkUrl = said.nonBlankString("artwork"),
        tracks = said.optJSONArray("tracks").objects().map(::song), url = said.nonBlankString("url"), trackCount = (said.opt("track_count") as? Number)?.toInt(),
        lengthMs = (said.opt("length_ms") as? Number)?.toLong(), recordingId = said.nonBlankString("recording_id"),
        heardLengthMs = (said.opt("heard_length_ms") as? Number)?.toLong(), unnamed = said.optBoolean("unnamed"), album = said.opt("album") as? String,
        explicit = said.opt("explicit") as? Boolean, isrc = said.nonBlankString("isrc"), upc = said.nonBlankString("upc"),
        editionUnread = said.optBoolean("edition_unread"), releaseType = said.nonBlankString("release_type"), playedBy = said.nonBlankString("played_by")
    )

    private fun written(song: MusicMetadata): JSONObject = JSONObject().put("title", song.title).put("artist", song.artist).put("item", song.type.name)
        .putOpt("artwork", song.artworkUrl).putOpt("url", song.url).putOpt("track_count", song.trackCount).putOpt("length_ms", song.lengthMs)
        .putOpt("recording_id", song.recordingId).putOpt("heard_length_ms", song.heardLengthMs).putOpt("unnamed", true.takeIf { song.unnamed })
        .putOpt("album", song.album).putOpt("explicit", song.explicit).putOpt("isrc", song.isrc).putOpt("upc", song.upc)
        .putOpt("edition_unread", true.takeIf { song.editionUnread }).putOpt("release_type", song.releaseType).putOpt("played_by", song.playedBy)
        .putOpt("tracks", song.tracks.takeIf { it.isNotEmpty() }?.let { JSONArray(it.map(::written)) })

    private fun link(said: JSONObject): MusicLink = MusicLink(
        said.nonBlankString("service")?.let(MusicService::valueOf), ItemType.valueOf(said.getString("item")), said.getString("id"), said.getString("url"),
        region = said.nonBlankString("region"), frontend = said.nonBlankString("frontend")?.let(Frontend::valueOf), frontendUrl = said.nonBlankString("frontend_url")
    )

    private fun written(link: MusicLink): JSONObject = JSONObject().putOpt("service", link.service?.name).put("item", link.type.name).put("id", link.id)
        .put("url", link.url).putOpt("region", link.region).putOpt("frontend_url", link.frontendUrl).putOpt("frontend", link.frontend?.name)

    /** What a scene's MusicBrainz and ChatGPT said, the last of it again for a question asked again. */
    private class Told(scene: JSONObject) {
        private val answers = scene.getJSONArray("told").objects().groupByTo(HashMap()) { it.getString("what") to sorted(it.opt("asked")) }

        fun answer(what: String, asked: Any): Any? = synchronized(answers) {
            val told = answers[what to sorted(asked)] ?: throw IOException("Nothing told of $what $asked")
            (if (told.size > 1) told.removeAt(0) else told.first()).opt("answer")?.takeUnless { it == JSONObject.NULL }
        }
    }

    /** The web as one scene has it, on the thread that asks. */
    private class Web(scene: JSONObject) : Interceptor {
        private val answers = scene.getJSONArray("web").objects().groupByTo(HashMap()) { key(it.getString("url"), it.opt("body") as? String) }
        val client: OkHttpClient = OkHttpClient.Builder().dispatcher(Dispatcher(Inline)).addInterceptor(this).build()

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val heard = synchronized(answers) {
                val heard = answers[key(request.url.toString(), request.body?.let { body -> Buffer().also(body::writeTo).readUtf8() })]
                    ?: throw IOException("Nothing heard from ${request.url}")
                if (heard.size > 1) heard.removeAt(0) else heard.first()
            }
            if (!heard.has("status")) throw IOException("No answer from ${request.url}")
            val landed = Request.Builder().url(heard.optString("landed").ifEmpty { request.url.toString() }).build()
            return Response.Builder().request(landed).protocol(Protocol.HTTP_1_1).code(heard.getInt("status")).message("")
                .apply { heard.nonBlankString("location")?.let { header("Location", it) } }.body(heard.getString("body_back").toResponseBody()).build()
        }

        /** A request by its address and what it sends, whatever the order of that. Not how it's signed, which no two are alike in. */
        private fun key(url: String, body: String?): String {
            val asked = url.substringAfter('?', "").split('&').filterNot { it.startsWith("oauth_") }.joinToString("&")
            val sent = body?.let { try { sorted(JSONObject(it)) } catch (_: JSONException) { it } }
            return "${url.substringBefore('?')}?$asked ${sent.orEmpty()}"
        }
    }

    private object Inline : AbstractExecutorService() {
        override fun execute(command: Runnable) = command.run()
        override fun shutdown() = Unit
        override fun shutdownNow(): List<Runnable> = emptyList()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private companion object {
        /** JSON with the keys of its objects in order, so two that say the same are alike. */
        fun sorted(value: Any?): String = when (value) {
            is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { "$it:${sorted(value.opt(it))}" }
            is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { sorted(value.opt(it)) }
            is String -> JSONObject.quote(value)
            else -> value.toString()
        }
    }
}
