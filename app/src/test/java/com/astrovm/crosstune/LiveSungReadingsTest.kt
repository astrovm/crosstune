package com.astrovm.crosstune

import com.astrovm.crosstune.songcheck.LiveSungReadings
import com.astrovm.crosstune.songcheck.LiveSungReadings.CheckResult
import com.astrovm.crosstune.songcheck.LiveSungReadings.ExpectedReading
import com.astrovm.crosstune.songcheck.LiveSungReadings.SongCheckCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class LiveSungReadingsTest {

    private val fake = FakeSpotify()
    private val wink = LiveSungReadings.SONGS.first()

    private fun ruby(kanji: String, kana: String) =
        """<span class="ruby"><span class="rb">$kanji</span><span class="rt" data-nosnippet>$kana</span></span>"""

    private fun search(rows: List<Pair<String, String>>) = if (rows.isEmpty()) {
        """<section class="contentBox"><p class="noItem">歌詞が見つかりませんでした</p></section>"""
    } else {
        """<table class="searchResult">""" + rows.joinToString("") { (page, by) ->
            """<tr><td><p class="searchResult__title"><a href="$page">Song</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">$by</a></p></td></tr>"""
        } + "</table>"
    }

    private val winkPage = """<div class="hiragana" >
        Car Radio${ruby("流", "なが")}れる せつなすぎるバラードが<br />
        ${ruby("友達", "ともだち")}のライン こわしたの<br />
        ${ruby("彼女", "かのじょ")}の${ruby("存在", "こと")}なら ${ruby("初", "はじ")}めから${ruby("百", "ひゃく")}も${ruby("承知", "しょうち")}よ<br />
        ${ruby("都会", "まち")}のりんかくが ${ruby("葡萄色", "ぶどういろ")}に${ruby("変", "か")}わるまでに<br />
        あなたに${ruby("本気", "ほんき")}を${ruby("感染", "うつ")}したい<br />
        </div>"""

    @Test
    fun checkSongVerifiesExpectedSungReadingsAndFlagsMissingOrBrokenOnes() = runBlocking {
        fake.handler = { request ->
            when {
                request.url.encodedPath == "/search" && request.url.queryParameter("title") == "愛が止まらない" ->
                    FakeSpotify.html(request, search(listOf("/lyric/ya15052139/" to "Wink")))
                request.url.encodedPath == "/search" -> FakeSpotify.html(request, search(emptyList()))
                request.url.encodedPath == "/lyric/ya15052139/" -> FakeSpotify.html(request, winkPage)
                else -> FakeSpotify.html(request, "", code = 404)
            }
        }
        assertEquals(LiveSungReadings.OK, LiveSungReadings.checkSong(SungReadings(fake.client(), null, Dispatchers.Unconfined), wink))

        // If UtaTen loses 都会->まち and returns dictionary とかい, checkSong flags the missing reading.
        val wrongMachi = winkPage.replace(ruby("都会", "まち"), ruby("都会", "とかい"))
        fake.handler = { request ->
            when {
                request.url.encodedPath == "/search" && request.url.queryParameter("title") == "愛が止まらない" ->
                    FakeSpotify.html(request, search(listOf("/lyric/ya15052139/" to "Wink")))
                request.url.encodedPath == "/search" -> FakeSpotify.html(request, search(emptyList()))
                request.url.encodedPath == "/lyric/ya15052139/" -> FakeSpotify.html(request, wrongMachi)
                else -> FakeSpotify.html(request, "", code = 404)
            }
        }
        assertEquals("missing 都会->まち", LiveSungReadings.checkSong(SungReadings(fake.client(), null, Dispatchers.Unconfined), wink))

        // If UtaTen returns the expected ReadingFix but the corrected romanized output does not match, checkSong still flags it.
        val wrongRomanized = wink.copy(expected = listOf(ExpectedReading(line = 3, kanji = "都会", kana = "まち", romanized = "tokai no")))
        fake.handler = { request ->
            when {
                request.url.encodedPath == "/search" && request.url.queryParameter("title") == "愛が止まらない" ->
                    FakeSpotify.html(request, search(listOf("/lyric/ya15052139/" to "Wink")))
                request.url.encodedPath == "/search" -> FakeSpotify.html(request, search(emptyList()))
                request.url.encodedPath == "/lyric/ya15052139/" -> FakeSpotify.html(request, winkPage)
                else -> FakeSpotify.html(request, "", code = 404)
            }
        }
        assertEquals("missing 都会->まち", LiveSungReadings.checkSong(SungReadings(fake.client(), null, Dispatchers.Unconfined), wrongRomanized))

        // If UtaTen search returns empty, checkSong reports "no readings".
        fake.handler = { request -> FakeSpotify.html(request, search(emptyList())) }
        assertEquals("no readings", LiveSungReadings.checkSong(SungReadings(fake.client(), null, Dispatchers.Unconfined), wink))

        // If UtaTen fails or markup breaks (kanji without rubies), checkSong reports "no answer".
        fake.handler = { throw IOException("offline") }
        assertEquals("no answer", LiveSungReadings.checkSong(SungReadings(fake.client(), null, Dispatchers.Unconfined), wink))
    }

    @Test
    fun runChecksRetriesOnlyFailingSongsAndStopsEarlyWhenAllPass() = runBlocking {
        val songA = SongCheckCase("A", "ArtistA", listOf("都会"), listOf(ExpectedReading(0, "都会", "まち", "machi")))
        val songB = SongCheckCase("B", "ArtistB", listOf("存在"), listOf(ExpectedReading(0, "存在", "こと", "koto")))
        val attempts = mutableMapOf<String, Int>()
        val pauses = mutableListOf<Long>()
        val results = LiveSungReadings.runChecks(
            songs = listOf(songA, songB),
            check = { song ->
                val n = (attempts[song.title] ?: 0) + 1
                attempts[song.title] = n
                if (song.title == "A" || n >= 2) LiveSungReadings.OK else "no answer"
            },
            pause = { pauses += it },
            retries = 2,
            pauseMs = 1_000L,
        )
        assertEquals(listOf(LiveSungReadings.OK), results[0].outcomes)
        assertEquals(listOf("no answer", LiveSungReadings.OK), results[1].outcomes)
        assertEquals(listOf(1_000L), pauses)
        assertTrue(results.all(CheckResult::passed))

        // Exhausting all retries pauses exactly `retries` times and leaves the song failed.
        val exhaustedPauses = mutableListOf<Long>()
        val exhausted = LiveSungReadings.runChecks(
            songs = listOf(songA),
            check = { "no answer" },
            pause = { exhaustedPauses += it },
            retries = 2,
            pauseMs = 500L,
        )
        assertEquals(listOf("no answer", "no answer", "no answer"), exhausted.single().outcomes)
        assertEquals(listOf(500L, 500L), exhaustedPauses)
        assertFalse(exhausted.single().passed)
    }

    @Test
    fun summarizeBuildsHealthyAndRegressionReportsWithStableSongsKey() {
        val songA = LiveSungReadings.SONGS[0]
        val songB = LiveSungReadings.SONGS[1]
        val runUrl = "https://github.com/astrovm/crosstune/actions/runs/12345"
        val healthy = LiveSungReadings.summarize(listOf(CheckResult(songA, listOf(LiveSungReadings.OK))), runUrl = runUrl)
        assertEquals(LiveSungReadings.HEALTHY, healthy.status)
        assertFalse(healthy.toJson().has("songsKey"))
        assertTrue(runUrl in healthy.body)

        val reg1 = LiveSungReadings.summarize(
            listOf(
                CheckResult(songA, listOf("no answer", "no answer", "no answer")),
                CheckResult(songB, listOf("missing 宇宙->そら", "missing 宇宙->そら", "missing 宇宙->そら")),
            ),
            runUrl = runUrl,
        )
        val reg2 = LiveSungReadings.summarize(
            listOf(
                CheckResult(songB, listOf("no readings")),
                CheckResult(songA, listOf("missing 都会->まち")),
            ),
        )
        assertEquals(LiveSungReadings.REGRESSION, reg1.status)
        assertEquals(64, reg1.songsKey.length)
        assertEquals(reg1.songsKey, reg2.songsKey)
        assertTrue(LiveSungReadings.ISSUE_MARKER in reg1.body)
        assertTrue("${LiveSungReadings.KEY_PREFIX}${reg1.songsKey} -->" in reg1.body)
        assertTrue(songA.label in reg1.body)
        assertTrue("Workflow run: $runUrl" in reg1.body)
        assertNotEquals(reg1.songsKey, LiveSungReadings.keyFor(listOf(songA)))
    }
}
