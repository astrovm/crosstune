package com.astrovm.crosstune

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The songs scripts/matchcheck/collect.py kept, looked for on YouTube Music through the real [ExactMatcher], with
 * every service served what it answered then: see scripts/matchcheck/replay.py, which prepares MATCHCHECK_DIR and
 * judges what this writes. Skipped without MATCHCHECK_DIR, as what the services answered stays out of git.
 */
@RunWith(RobolectricTestRunner::class)
class MatchReplayTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeSpotify()
    private val missingLocalizations = ConcurrentHashMap.newKeySet<String>()
    private lateinit var dir: File
    private var proofs = JSONObject()
    private val missingProofs = ConcurrentHashMap.newKeySet<String>()
    private var aliases = JSONObject()
    private val missingAliases = ConcurrentHashMap.newKeySet<String>()
    private val aliasRequests = java.util.concurrent.atomic.AtomicInteger()

    @Test
    fun candidateSearchesNeedTheirOwnCapturedAnswers() {
        val song = JSONObject().put("query", "Song Artist").put("us", JSONArray())
        val request = Request.Builder().url("https://itunes.apple.com/search?country=JP&term=Candidate%20Artist").build()
        assertThrows(IOException::class.java) { answer(request, song, emptyMap(), false, false) }
        assertEquals(setOf("JP|Candidate Artist"), missingProofs)
        proofs.put("JP|Candidate Artist", JSONArray().put(JSONObject().put("trackId", 17)))
        val result = answer(request, song, emptyMap(), false, false).body.string()
        assertEquals(17, JSONObject(result).getJSONArray("results").getJSONObject(0).getInt("trackId"))
    }

    @Test
    fun regionalLookupsReturnOnlyTheRequestedTrackEvenWhenItComesSecond() {
        val us = JSONObject().put("trackId", 7).put("artistId", 23)
        val other = JSONObject().put("trackId", 8).put("artistId", 23)
        val native = JSONObject().put("KR", JSONArray().put(other))
        val song = JSONObject().put("us", JSONArray().put(us)).put("native", native)
        val request = Request.Builder().url("https://itunes.apple.com/lookup?id=7&country=KR").build()
        fun results(names: Boolean) = JSONObject(answer(request, song, emptyMap(), names, false).body.string()).getJSONArray("results")
        assertEquals(0, results(true).length())
        native.getJSONArray("KR").put(JSONObject().put("trackId", 7).put("artistName", "가짜밴드"))
        assertEquals("가짜밴드", results(true).getJSONObject(0).getString("artistName"))
        assertEquals(0, results(false).length())
    }

    @Test
    fun artistLookupsAreIndependentOfWhetherTheStoreHasTheSong() {
        val us = JSONObject().put("trackId", 7).put("artistId", 23)
        val song = JSONObject().put("us", JSONArray().put(us))
        val request = Request.Builder().url("https://itunes.apple.com/lookup?id=23&country=KR").build()
        assertThrows(IOException::class.java) { answer(request, song, emptyMap(), false, false) }
        assertEquals(setOf("artist:KR|23"), missingProofs)
        proofs.put("artist:KR|23", JSONArray().put(JSONObject().put("artistName", "아일릿")))
        val result = answer(request, song, emptyMap(), false, false).body.string()
        assertEquals("아일릿", JSONObject(result).getJSONArray("results").getJSONObject(0).getString("artistName"))
    }

    @Test
    fun probeRecordsAppQueriesByIndexAndWaitsForTheirAnswers() {
        dir = folder.root
        val plain = JSONObject().put("title", "Song").put("artist", "Artist").put("query", "Song Artist")
        val edition = JSONObject(plain.toString()).put("title", "Song (2024 Remaster)")
            .put("query", "Song (2024 Remaster) Artist")
        val songs = listOf(plain, edition)
        assertThrows(AssertionError::class.java) { readyQueries(songs, probe = false) }
        val out = File(dir, "app-queries.json")
        assertFalse(out.exists())
        assertFalse(readyQueries(songs, probe = true))
        val recorded = out.readText()
        val queries = JSONObject(recorded)
        assertEquals(setOf("1"), queries.keys().asSequence().toSet())
        assertEquals("Song Artist", queries.getJSONObject("1").getString("app"))
        assertEquals("Song (2024 Remaster) Artist", queries.getJSONObject("1").getString("captured"))

        edition.put("capturedQuery", edition.getString("query")).put("query", "Song Artist")
        assertTrue(readyQueries(songs, probe = true))
        assertEquals(recorded, out.readText())
        assertTrue(readyQueries(songs, probe = false))
    }

    @Test
    fun replay() {
        val given = System.getenv("MATCHCHECK_DIR")?.let(::File)
        assumeTrue(given != null && File(given, "replay.json").isFile)
        dir = requireNotNull(given)
        val probe = System.getenv("MATCHCHECK_PROBE") == "1"
        proofs = if (probe) JSONObject() else {
            File(dir, "candidate-proofs.json").takeIf(File::isFile)?.let { JSONObject(it.readText()) } ?: JSONObject()
        }
        aliases = if (probe) JSONObject() else {
            File(dir, "artist-aliases.json").takeIf(File::isFile)?.let { JSONObject(it.readText()) } ?: JSONObject()
        }
        val songs = JSONArray(File(dir, "replay.json").readText()).let { all -> (0 until all.length()).map(all::getJSONObject) }
        // A probe with mismatched queries only discovers what to capture, never plays back the old answers.
        if (!readyQueries(songs, probe)) return
        // Every answer is read now, once, and served from here: one that can't be read, missing or not allowed, would be
        // taken for a lookup that failed, and every song would open nothing, the same on main and the branch, which reads
        // as a pass. Read again later, one that went away meanwhile would do the same.
        val unread = mutableListOf<File>()
        val kept = songs.map { song ->
            KINDS.associateWith { kind -> keptAnswer(song, kind)?.let { file -> runCatching { file.readText() }.getOrElse { unread += file; null } } }
        }
        assertTrue("replay.json names answers that can't be read (${unread.size}), as ${unread.take(2)}: run replay.py prepare again", unread.isEmpty())
        val both = System.getenv("MATCHCHECK_BOTH") == "1"
        val down = System.getenv("MATCHCHECK_APPLE_DOWN") == "1"
        for (appleDown in if (both) listOf(false, true) else listOf(down)) {
            replay(songs, kept, appleDown, both)
        }
        File(dir, "missing-proofs.json").writeText(JSONArray(missingProofs.sorted()).toString())
        File(dir, "missing-aliases.json").writeText(JSONArray(missingAliases.sorted()).toString())
        if (System.getenv("MATCHCHECK_REQUIRE_PROOFS") == "1") assertTrue("Missing candidate Apple searches: $missingProofs", missingProofs.isEmpty())
        if (System.getenv("MATCHCHECK_REQUIRE_PROOFS") == "1") assertTrue("Missing artist aliases: $missingAliases", missingAliases.isEmpty())
    }

    private fun readyQueries(songs: List<JSONObject>, probe: Boolean): Boolean {
        val replacements = JSONObject()
        val wrong = songs.mapIndexedNotNull { index, song ->
            val app = searchQuery(MusicMetadata(song.getString("title"), song.getString("artist")))
            val prepared = song.getString("query")
            val captured = song.optString("capturedQuery", prepared)
            if (captured != app) replacements.put(index.toString(), JSONObject().put("captured", captured).put("app", app))
            index.takeIf { prepared != app }
        }
        if (probe) File(dir, "app-queries.json").writeText(replacements.toString())
        else assertTrue("captured queries differ from the app's searches at indices $wrong: run a probe and capture-queries", wrong.isEmpty())
        return wrong.isEmpty()
    }

    private fun replay(songs: List<JSONObject>, kept: List<Map<String, String?>>, appleDown: Boolean, both: Boolean) {
        val found = JSONObject()
        val shown = JSONObject()
        val requests = JSONObject()
        for (names in listOf(true, false)) {
            for (asked in listOf(false, true)) {
                val urls = JSONArray()
                val asks = JSONArray()
                val counts = JSONArray()
                songs.zip(kept).forEach { (song, answers) ->
                    val seen = JSONArray()
                    fake.requestedUrls.clear()
                    aliasRequests.set(0)
                    val unavailable = appleDown || !both && song.optBoolean("appleDown")
                    urls.put(find(song, answers, names, asked, seen, unavailable) ?: JSONObject.NULL)
                    asks.put(seen)
                    counts.put(fake.requestedUrls.size + aliasRequests.get())
                }
                val mode = "${if (names) "names" else "latin"}, ${if (asked) "asked" else "alone"}"
                found.put(mode, urls)
                shown.put(mode, asks)
                requests.put(mode, counts)
            }
        }
        found.put("shown", shown)
        found.put("missingLocalizations", JSONArray(missingLocalizations.sorted()))
        found.put("requests", requests)
        val label = System.getenv("MATCHCHECK_LABEL") ?: "head"
        val suffix = if (both) if (appleDown) "-down" else "-up" else ""
        File(dir, "replay-$label$suffix.json").writeText(found.toString())
    }

    /**
     * What [song] opens, with YouTube Music's kept [answers] served, and what ChatGPT was shown put in [seen], each time:
     * the rows, then what it picked.
     */
    private fun find(song: JSONObject, answers: Map<String, String?>, names: Boolean, asked: Boolean, seen: JSONArray, appleDown: Boolean): String? {
        val right = song.getJSONArray("right").let { ids -> (0 until ids.length()).map(ids::getString).toSet() }
        val shownNames = song.getJSONObject("names")
        val rightShown = right.mapNotNull { shownNames.optString(it).ifEmpty { null } }.toSet()
        fake.handler = { request -> answer(request, song, answers, names, appleDown) }
        // ChatGPT, when asked, picks the first right result it's shown, and none, -1, when it's shown none.
        val pick: suspend (MusicMetadata, List<String>, Boolean) -> Int? = { _, rows, _ ->
            rows.indexOfFirst { it in rightShown }.also { seen.put(JSONArray().put(JSONArray(rows)).put(it)) }
        }
        // Long whiles, as a busy machine is no answer from a service here: each answer is kept.
        val matcher = ExactMatcher(fake.client(), "US", pick = if (asked) pick else { _, _, _ -> null }, timeoutMs = WHILE_MS, pickTimeoutMs = WHILE_MS,
            artistAliases = { name -> aliasRequests.incrementAndGet(); aliases.optJSONArray(name)?.strings()?.toSet() ?: run { missingAliases += name; null } }, // MATCHCHECK_ARTIST_ALIASES
        )
        val metadata = MusicMetadata(song.getString("title"), song.getString("artist"), lengthMs = song.optLong("sourceLengthMs", if (song.has("sourceLengthMs")) 0 else song.optLong("lengthMs")).takeIf { it > 0 })
        return runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, metadata) }
    }

    private fun proof(key: String): JSONArray =
        proofs.optJSONArray(key) ?: throw IOException("not captured: $key").also { missingProofs += key }

    private fun answer(request: Request, song: JSONObject, answers: Map<String, String?>, names: Boolean, appleDown: Boolean): okhttp3.Response {
        val url = request.url
        if (url.host == "itunes.apple.com" && appleDown) throw IOException("Apple is down")
        return when {
            url.host == "itunes.apple.com" && url.encodedPath == "/search" -> {
                val term = url.queryParameter("term").orEmpty()
                val store = url.queryParameter("country").orEmpty()
                val results = if (term == song.optString("query", term)) {
                    if (store == "US") song.getJSONArray("us") else JSONArray()
                } else {
                    proof("$store|$term")
                }
                FakeSpotify.html(request, JSONObject().put("results", results).toString())
            }
            // A lookup in the US store names the song as its search did; the other stores, with their own names, when served.
            // Each by the song's id: one the store doesn't have is none.
            url.host == "itunes.apple.com" -> url.queryParameter("country").orEmpty().let { store ->
                val id = url.queryParameter("id")?.toLongOrNull()
                val us = song.getJSONArray("us").objects()
                // A store without the track can still name its artist by ID.
                if (id != null && us.any { it.positiveLong("artistId") == id }) proof("artist:$store|$id").optJSONObject(0)
                else if (store == "US") us.firstOrNull { it.optLong("trackId") == id }
                else if (names) song.getJSONObject("native").optJSONArray(store)?.objects()?.firstOrNull { it.optLong("trackId") == id }
                else null
            }?.let { FakeSpotify.html(request, JSONObject().put("results", JSONArray().put(it)).toString()) }
                ?: FakeSpotify.html(request, """{"results":[]}""")
            url.host == "api.deezer.com" -> FakeSpotify.html(request, JSONObject().put("data", song.getJSONArray(if (url.encodedPath == "/search/artist") "deezerArtists" else "deezer")).toString())
            url.host == "music.youtube.com" -> {
                val body = JSONObject(FakeSpotify.bodyOf(request))
                val language = body.getJSONObject("context").getJSONObject("client").optString("hl")
                val videos = body.optString("params") == VIDEOS
                val kind = if (videos) "videos" else "songs"
                val kept = if (language == "en") answers[kind] ?: "{}" else answers["$kind-$language"]
                    ?: throw IOException("No localized answer kept").also { missingLocalizations += "$language|${body.optString("query")}" }
                FakeSpotify.html(request, kept)
            }
            else -> throw IOException("not kept: $url")
        }
    }

    /**
     * Where YouTube Music's [kind] answer for [song] was kept, in [dir]; none when it never gave one. Older replay.json
     * files name it from the root, as they are.
     */
    private fun keptAnswer(song: JSONObject, kind: String): File? =
        song.takeUnless { it.isNull(kind) }?.getString(kind)?.let { path -> File(path).takeIf(File::isAbsolute) ?: File(dir, path) }

    private companion object {
        val KINDS = listOf("songs", "videos", "songs-ja", "songs-ko", "songs-zh-TW")
        const val VIDEOS = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="
        const val WHILE_MS = 60_000L
    }
}
