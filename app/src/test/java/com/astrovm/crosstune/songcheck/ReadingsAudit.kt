package com.astrovm.crosstune.songcheck

import com.astrovm.crosstune.ChordFinder
import com.astrovm.crosstune.ExactMatcher
import com.astrovm.crosstune.LineReading
import com.astrovm.crosstune.LyricsFinder
import com.astrovm.crosstune.MusicMetadata
import com.astrovm.crosstune.MusicService
import com.astrovm.crosstune.ReadingFix
import com.astrovm.crosstune.Readings
import com.astrovm.crosstune.Ruby
import com.astrovm.crosstune.Script
import com.astrovm.crosstune.SungReadings
import com.astrovm.crosstune.TestUniDic
import com.astrovm.crosstune.httpClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.MessageDigest

/**
 * The readings the app shows on each song's lines, beside how UtaTen says they're sung, for
 * scripts/readingsaudit/readingsaudit.py to compare. Not part of the unit tests: the script runs it
 * through Gradle's `songCheck` task, with `-PsongcheckTest` naming it.
 *
 * Each song's words, and whether it has timing and chords, are looked up once and kept in
 * `found/`; the readings are worked out again on every run, so a change to them is measured on
 * the same words. UtaTen's pages are kept in `http/`, asked a second apart, so a run asks it nothing twice.
 * The readings go in the folder the script names with `-PreadingsauditOut`, as what they are depends on the checkout's code.
 */
@RunWith(RobolectricTestRunner::class)
class ReadingsAudit {

    private val dir = File(System.getProperty("songcheck.dir") ?: "build/songcheck")
    private val pages = mutableMapOf<String, String>()
    private var lastAsked = 0L
    private val client = httpClient().newBuilder().addInterceptor(::kept).build()
    private val matcher = ExactMatcher(client, country = "JP")
    private val lyrics = LyricsFinder(
        client,
        "songcheck",
        youTubeMusicSong = { song -> matcher.find(MusicService.YOUTUBE_MUSIC, song)?.substringAfter("watch?v=", "")?.ifEmpty { null } }
    )
    private val chords = ChordFinder(client)
    private val sungReadings = SungReadings(client)

    private object PinnedLyrics

    /** UtaTen's answers from `http/` when they're there, else asked at most once a second and kept; the rest goes as it is. */
    private fun kept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url.toString()
        if (request.url.host != "utaten.com" || request.method != "GET") return chain.proceed(request)
        val file = pageFile(url)
        val pinned = request.tag(PinnedLyrics::class.java) != null
        val cached = file.takeIf(File::isFile)?.readText()
        val body = if (cached != null && (!pinned || SungReadings.linesOf(cached).isNotEmpty())) cached else {
            if (cached != null) check(file.delete()) { "Could not remove a cached page without lyrics: $file" }
            val wait = lastAsked + ASK_EVERY_MS - System.currentTimeMillis()
            if (wait > 0) Thread.sleep(wait)
            lastAsked = System.currentTimeMillis()
            val response = chain.proceed(request)
            if (!response.isSuccessful) return response
            // The search can answer with nothing. A pinned page must have lyrics for a later run to use it.
            response.body.string().also {
                if (it.isNotBlank() && (!pinned || SungReadings.linesOf(it).isNotEmpty())) {
                    file.parentFile?.mkdirs()
                    file.writeText(it)
                }
            }
        }
        if ("/lyric/" in url) pages[url] = body
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody("text/html".toMediaType())).build()
    }

    private fun pageFile(url: String): File =
        File(dir, "http/" + MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })

    @Test
    fun aPinnedPageIsCachedOnlyWhenItHasLyrics() {
        val url = "${SungReadings.SITE_URL}/lyric/audit-cache-fixture/"
        val file = pageFile(url)
        val noLyrics = "<html>Please wait</html>"
        val lyrics = """<div class="hiragana">おもひで</div>"""
        val request = Request.Builder().url(url).tag(PinnedLyrics::class.java, PinnedLyrics).build()
        var asks = 0
        val fake = OkHttpClient.Builder().addInterceptor(::kept).addInterceptor { chain ->
            val body = if (asks++ == 0) noLyrics else lyrics
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("text/html".toMediaType())).build()
        }.build()
        fun read() = fake.newCall(request).execute().use { it.body.string() }
        check(!file.exists()) { "The audit fixture would overwrite $file" }
        try {
            file.parentFile?.mkdirs()
            file.writeText(noLyrics)
            // A bad cached response and the next bad response must both be discarded.
            assertEquals(noLyrics, read())
            assertFalse(file.exists())
            assertEquals(lyrics, read())
            assertEquals(lyrics, read())
            assertEquals(2, asks)
        } finally {
            file.delete()
        }
    }

    @Test
    fun songs() = runBlocking {
        val songs = JSONArray(File(dir, "songs.json").readText())
        // The script names a new folder for each run, and puts it in place once every song is in it: Issue #1399.
        val out = File(checkNotNull(System.getProperty("readingsaudit.out")) { "Run it with readingsaudit.py run, which names the folder" })
            .apply { mkdirs() }
        for (i in 0 until songs.length()) {
            val song = songs.getJSONObject(i)
            val reference = pinnedPage(song)
            val found = reference?.let { (_, truth) ->
                val lines = truth.map { line -> line.joinToString("") { it.text } }
                JSONObject().put("lyrics", "found").put("source", "UtaTen").put("lines", JSONArray(lines))
            } ?: found(song)
            File(out, "${song.getString("id")}.json").writeText(read(song, found, reference).toString())
            println("readingsaudit ${i + 1}/${songs.length()} ${song.getString("artist")} - ${song.getString("title")}")
        }
    }

    /** The reference page keeps the old kana even when other lyric sources use its modern spelling. */
    private fun pinnedPage(song: JSONObject): Pair<String, List<List<Ruby>>>? {
        val id = song.optString("utatenPage").ifEmpty { return null }
        val url = "${SungReadings.SITE_URL}/lyric/$id/"
        val request = Request.Builder().url(url).header("User-Agent", SungReadings.BROWSER)
            .tag(PinnedLyrics::class.java, PinnedLyrics).build()
        return client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "UtaTen returned ${response.code} for $url" }
            val truth = SungReadings.linesOf(response.body.string())
            check(truth.isNotEmpty()) { "UtaTen has no lyrics for $url" }
            url to truth
        }
    }

    /** The song's words, and whether they're timed and have chords, from `found/`, or looked up and kept there. */
    private suspend fun found(song: JSONObject): JSONObject {
        val file = File(dir, "found/${song.getString("id")}.json")
        if (file.exists()) return JSONObject(file.readText())
        val metadata = metadata(song)
        val report = JSONObject()
        val answer = runCatching { lyrics.lyricsOf(metadata) }.onFailure { report.put("error", it.toString()) }.getOrNull()
        report.put("lyrics", answer?.let { checkNotNull(it::class.simpleName) { "Expected it::class.simpleName to be non-null" }.lowercase() } ?: "error")
        if (answer is LyricsFinder.Lyrics.Found) {
            val lines = answer.lines.map { it.text }.ifEmpty { answer.words.lines() }
            report.put("source", answer.source).put("timed", answer.lines.isNotEmpty()).put("lines", JSONArray(lines))
            report.put("chords", runCatching { checkNotNull(chords.chordsOf(metadata, lines)::class.simpleName) { "Expected chords.chordsOf(metadata, lines)::class.simpleName to be non-null" }.lowercase() }.getOrElse { "error" })
        }
        checkNotNull(file.parentFile) { "Expected file.parentFile to be non-null" }.mkdirs()
        file.writeText(report.toString())
        // The services are free; asked a song at a time, with a breath between.
        delay(PAUSE_MS)
        return report
    }

    private fun metadata(song: JSONObject) = MusicMetadata(song.getString("title"), song.getString("artist"))

    /** Each line as the app reads it, with the built-in dictionary alone, with UniDic, and as shown, after UtaTen's fixes; and UtaTen's line for it. */
    private suspend fun read(song: JSONObject, found: JSONObject, reference: Pair<String, List<List<Ruby>>>?): JSONObject {
        val report = JSONObject(song.toString())
        listOf("lyrics", "source", "timed", "chords", "error").forEach { key -> found.opt(key)?.let { report.put(key, it) } }
        val lines = found.optJSONArray("lines")?.let { array -> (0 until array.length()).map(array::getString) } ?: return report
        if (Readings.displayScriptOf(lines) != Script.JAPANESE) return report.put("script", Readings.displayScriptOf(lines)?.name)
        val builtIn = Readings.of(lines, Script.JAPANESE)
        // Read as once UniDic is on the phone, as it is for most who read it, the fixes too.
        Readings.uniDic = TestUniDic.tokenizer
        val uniDic: List<LineReading>
        val shown: List<LineReading>
        var fixes: List<ReadingFix>? = null
        try {
            uniDic = Readings.of(lines, Script.JAPANESE)
            if (reference != null) {
                fixes = SungReadings.matched(lines, uniDic, reference.second)
            } else {
                pages.clear()
                // Asked again if UtaTen took longer than the app waits, now that what it answered is kept.
                for (attempt in 1..TRIES) {
                    fixes = sungReadings.of(metadata(song), lines, uniDic)
                    if (fixes != null) break
                }
            }
            shown = fixes?.takeIf { it.isNotEmpty() }?.let { Readings.corrected(uniDic, it) } ?: uniDic
        } finally {
            Readings.uniDic = null
        }
        val theirs = reference ?: utaTen(lines, uniDic)
        report.put("script", "JAPANESE").put("sungFixes", fixes?.size ?: -1).put("utaten", theirs?.first)
        report.put("lines", JSONArray(lines.indices.map { i ->
            JSONObject().put("text", lines[i]).put("builtIn", parts(builtIn[i])).put("uniDic", parts(uniDic[i])).put("shown", parts(shown[i]))
                .put("truth", theirs?.second?.get(i)?.let(::rubies))
        }))
        return report
    }

    /**
     * The page of UtaTen's the app read that's most like the song, and its line most like each of
     * ours, as [SungReadings.matched] picks them; null when the app read none.
     */
    private fun utaTen(lines: List<String>, read: List<LineReading>): Pair<String, List<List<Ruby>?>>? = pages.map { (url, page) ->
        val theirs = SungReadings.linesOf(page)
        val written = theirs.map { line -> letters(line.joinToString("") { it.text }) }
        val said = theirs.map { line -> letters(line.joinToString("") { it.reading ?: it.text }) }
        url to lines.indices.map { index ->
            val likeness = theirs.indices.map { maxOf(SungReadings.alike(letters(lines[index]), written[it]), SungReadings.alike(letters(read[index].reading), said[it])) }
            likeness.indices.maxByOrNull { likeness[it] }?.takeIf { likeness[it] >= SungReadings.ALIKE }?.let { theirs[it] }
        }
    }.maxByOrNull { (_, matched) -> matched.count { it != null } }

    private fun letters(text: String) = Readings.hiragana(text.filter(Char::isLetterOrDigit).lowercase())

    private fun parts(line: LineReading) = rubies(line.parts)

    private fun rubies(parts: List<Ruby>) = JSONArray(parts.map { JSONArray().put(it.text).put(it.reading ?: JSONObject.NULL) })

    private companion object {
        const val PAUSE_MS = 1_500L
        const val ASK_EVERY_MS = 1_000L
        const val TRIES = 4
    }
}
