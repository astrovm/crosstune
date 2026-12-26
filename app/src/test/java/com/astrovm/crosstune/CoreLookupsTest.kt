package com.astrovm.crosstune

import java.io.File
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Holds the app to what the shared core in `core/` finds with the same answers from the web, as [CoreAnswersTest] does for what
 * they read. Each line of `core/tests/answers/NAME.jsonl.gz` is one lookup of the app's other tests: what was asked, what the
 * web said and what came of it. Every answer comes at once here, and a wait takes no time. A failing run writes the file as
 * the app now answers to `app/build/core-answers/`.
 */
@RunWith(RobolectricTestRunner::class)
class CoreLookupsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the app resolves each link as the shared core does`() = compare("resolver") { given, client, _ ->
        said(LinkResolver(client, Dispatchers.Unconfined, ServiceApis(client, "US", Dispatchers.Unconfined)).resolve(input(given)))
    }

    @Test
    fun `the app finds each song as the shared core does`() = compare("matcher") { given, client, told ->
        var found: Any? = null
        runTest { found = found(given, client, told) }
        found
    }

    @Test
    fun `the app translates each song as the shared core does`() = compare("translator") { given, client, _ ->
        val kept = folder.newFile().apply { writeText(given.getJSONArray("kept").toString()) }
        val cache = LookupCache(kept, Dispatchers.Unconfined, today = { given.getLong("now_ms") / LookupCache.DAY_MS })
        val lines = Translator(client, cache, Dispatchers.Unconfined).translate(given.getJSONArray("lines").strings(), given.getString("target"))
        cache.flush()
        JSONObject().put("lines", lines?.let { JSONArray(it.map { line -> line ?: JSONObject.NULL }) } ?: "failed").put("kept", JSONArray(kept.readText()))
    }

    @Test
    fun `the app finds each song's words as the shared core does`() = compare("lyrics") { given, client, told ->
        var found: Any? = null
        runTest { found = words(given, client, told) }
        found
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.words(given: JSONObject, client: OkHttpClient, told: Told): Any {
        val io = UnconfinedTestDispatcher(testScheduler)
        val youTubeMusicSong: (suspend (MusicMetadata) -> String?)? =
            if (given.getBoolean("has_youtube_music_song")) { song -> told.known("youtube_music_song", written(song)) as? String } else null
        val cache = given.optJSONArray("kept")?.let { kept(it) }
        val finder = LyricsFinder(client, "test", io, given.getLong("busy_pause_ms"), cache, youTubeMusicSong, matching = io)
        val song = song(given.getJSONObject("song"))
        val timeoutMs = given.getLong("timeout_ms")
        val found = when (given.getString("ask")) {
            "first_look" -> finder.firstLook(song, timeoutMs)
                .let { JSONObject().put("lyrics", said(it.lyrics)).put("final", it.final).put("fallback", it.fallback) }
            "retimed" -> said(finder.retimed(song, lyrics(given.getJSONObject("found")), timeoutMs))
            else -> said(finder.lyricsOf(song, timeoutMs))
        }
        return if (cache == null) found else JSONObject().put("found", found)
            .put("kept", JSONArray(cache.entries().map { (key, words) -> JSONArray(listOf(key, try { JSONObject(words) } catch (_: JSONException) { words })) }))
    }

    /** What earlier versions kept, each a version, the song it was for and its words. */
    private suspend fun kept(earlier: JSONArray): LookupCache {
        val cache = LookupCache(File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }, Dispatchers.Unconfined)
        (0 until earlier.length()).map(earlier::getJSONArray).forEach { cache.put("${it.getInt(0)}\u0000${RecordingKey.of(song(it.getJSONObject(1)))}", it.getString(2)) }
        return cache
    }

    private fun said(lyrics: LyricsFinder.Lyrics): Any = when (lyrics) {
        is LyricsFinder.Lyrics.Found -> JSONObject().put("words", lyrics.words).putOpt("length_ms", lyrics.lengthMs).putOpt("source", lyrics.source)
            .put("marked_instrumental", lyrics.markedInstrumental).put("times_borrowed", lyrics.timesBorrowed).put("retry_timing", lyrics.retryTiming)
            .put("lines", JSONArray(lyrics.lines.map(::said)))
        LyricsFinder.Lyrics.None -> "none"
        LyricsFinder.Lyrics.Instrumental -> "instrumental"
        LyricsFinder.Lyrics.LikelyInstrumental -> "likely_instrumental"
        LyricsFinder.Lyrics.Unavailable -> "unavailable"
    }

    private fun said(line: LyricLine): JSONObject = JSONObject().put("ms", line.timeMs).put("text", line.text).putOpt("end", line.endMs)
        .putOpt("words", line.words.takeIf { it.isNotEmpty() }?.let { words -> JSONArray(words.map { JSONArray(listOf(it.timeMs, it.text)) }) })

    private fun lyrics(said: JSONObject): LyricsFinder.Lyrics = LyricsFinder.Lyrics.Found(
        said.getString("words"), said.getJSONArray("lines").objects().map(::line), (said.opt("length_ms") as? Number)?.toLong(), said.nonBlankString("source"),
        said.getBoolean("marked_instrumental"), said.getBoolean("times_borrowed"), said.getBoolean("retry_timing")
    )

    private fun line(said: JSONObject): LyricLine {
        val words = said.optJSONArray("words")?.let { words -> (0 until words.length()).map(words::getJSONArray).map { TimedWord(it.getLong(0), it.getString(1)) } }
        return LyricLine(said.getLong("ms"), said.getString("text"), words.orEmpty(), (said.opt("end") as? Number)?.toLong())
    }

    private suspend fun TestScope.found(given: JSONObject, client: OkHttpClient, told: Told): Any? {
        val song = given.optJSONObject("song")?.let(::song) ?: MusicMetadata("", "")
        val target = given.nonBlankString("target")?.let(MusicService::valueOf)
        val matcher = matcher(given, client, told)
        return when (given.getString("ask")) {
            "is_music_video" -> matcher.isMusicVideo(given.getString("id"))
            "cover" -> matcher.cover(song)
            "radio_song" -> matcher.findRadioSong(song)?.let { JSONObject().put("url", it.url).putOpt("length_ms", it.lengthMs) }
            "youtube_queue" -> matcher.youtubeQueue(checkNotNull(target), song.tracks) {}
                ?.let { JSONObject().put("url", it.url).put("tracks", JSONArray(it.songs.map(::written))) }
            else -> said(matcher.lookup(
                checkNotNull(target), song, given.optJSONObject("retry")?.let(ExactMatcher.Retry::fromJson), given.nonBlankString("provisional"),
                given.optJSONObject("link")?.let(::link)
            ))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.matcher(given: JSONObject, client: OkHttpClient, told: Told): ExactMatcher {
        val io = UnconfinedTestDispatcher(testScheduler)
        val now = { given.optLong("now_ms") + currentTime }
        return ExactMatcher(
            client, given.optString("country"), io, missingForMs = given.optLong("missing_for_ms"), now = now, wallNow = now, lookupTime = testTimeSource,
            timeoutMs = given.optLong("timeout_ms", 5_000), pickTimeoutMs = given.optLong("pick_timeout_ms", 8_000),
            artistAliasTimeoutMs = given.optLong("alias_timeout_ms", 2_100), appleProofWaitMs = given.optLong("apple_wait_ms", 500),
            explicitWaitMs = given.optLong("explicit_wait_ms", 1_000),
            pick = { song, rows, videos ->
                (told.known("pick", JSONObject().put("song", written(song)).put("rows", JSONArray(rows)).put("videos", videos)) as? Number)?.toInt()
            },
            spotifyArtist = { told.known("spotify_artist", it) as? String },
            artistAliases = { (told.known("artist_aliases", it) as? JSONArray)?.strings()?.toSet() },
            linkedArtistIsrcs = { link, _ ->
                val asked = written(link)
                if (told.has("linked_artist_isrcs", asked)) (told.answer("linked_artist_isrcs", asked) as? JSONArray)?.strings() else emptyList()
            },
            spotifyAlbum = { told.known("spotify_album", written(it)) as? String }
        )
    }

    private fun said(found: ExactMatcher.Lookup): JSONObject {
        val match: Any = when (val match = found.match) {
            is ExactMatcher.Match.Found -> JSONObject().put("url", match.url).put("lasting", match.lasting)
            ExactMatcher.Match.WaitingForNames -> "waiting"
            ExactMatcher.Match.Missing -> "missing"
            ExactMatcher.Match.Failed -> "failed"
        }
        return JSONObject().put("match", match).putOpt("retry", found.retry?.toJson())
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

        fun has(what: String, asked: Any): Boolean = what to sorted(asked) in answers

        /** The answer, or null for a question the scene doesn't have too. */
        fun known(what: String, asked: Any): Any? = if (has(what, asked)) answer(what, asked) else null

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
