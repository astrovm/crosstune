package com.astrovm.crosstune

import com.astrovm.crosstune.LyricsFinder.Lyrics
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import kotlin.random.Random

/** Letras is the last source when the usual services have no words. */
@RunWith(RobolectricTestRunner::class)
class LetrasLyricsTest {
    private val fake = FakeSpotify()
    private val song = MusicMetadata("River Road", "The Walkers")
    private val pageUrl = "https://www.letras.com/walkers/12345"

    private fun doc(title: String = song.title, artist: String = song.artist, type: String = "2") = JSONObject()
        .put("t", type).put("txt", title).put("art", artist).put("dns", "walkers").put("url", "12345")

    private fun search(vararg docs: JSONObject) = "LetrasSug(${JSONObject().put("response", JSONObject().put("docs", JSONArray(docs.toList())))})\n"

    private fun respond(results: String = search(doc()), page: String = "<div class=\"lyric-content\"><p>Walking down the river road<br>Singing to the morning light</p></div>", unavailableElsewhere: Boolean = false, pageCode: Int = 200) {
        fake.handler = { request ->
            when (request.url.host) {
                "solr.sscdn.co" -> FakeSpotify.html(request, results)
                "www.letras.com" -> FakeSpotify.html(request, page, code = pageCode)
                else -> {
                    if (unavailableElsewhere) throw IOException("offline")
                    FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else "{}")
                }
            }
        }
    }

    private fun lookup(timeoutMs: Long = 20_000) = runBlocking {
        LyricsFinder(fake.client(), "test", busyPauseMs = 0).firstLook(song, timeoutMs).lyrics
    }

    /** NetEase having the song with [lyric], and Letras answering with [results]. */
    private fun netEaseHas(lyric: String, results: String = search(doc())) {
        respond(results)
        val others = fake.handler
        fake.handler = { request ->
            when {
                request.url.host != "music.163.com" -> others(request)
                request.url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, JSONObject().put("lrc", JSONObject().put("lyric", lyric)).toString())
                else -> FakeSpotify.html(request, """{"result":{"songs":[{"id":2,"name":"River Road","artists":[{"name":"The Walkers"}]}]}}""")
            }
        }
    }

    private val netEasesCopy = "Walkin down the rivr road\nSinging"

    @Test
    fun guestCreditCannotSupplyTheWordsOfABandInsideItsName() {
        respond(search(doc(artist = "Fake Duo (with Walkers Band)")))
        assertEquals(Lyrics.None, lookup())
        respond(search(doc(artist = "Fake Duo (with Walkers)")))
        assertTrue(lookup() is Lyrics.Found)
    }

    @Test
    fun moreLinesThanAnySongHasAreNoSongs() {
        fun page(lines: Int) = "<div class=\"lyric-content\"><p>${List(lines) { "Sung" }.joinToString("<br>")}</p></div>"
        respond(page = page(10_000))
        assertEquals(10_000, (lookup() as Lyrics.Found).words.lines().size)
        respond(page = page(10_001))
        assertEquals(Lyrics.None, lookup())
    }

    @Test
    fun netEasesUntimedCopyGivesWayToLetras() {
        netEaseHas(netEasesCopy)
        assertEquals(Lyrics.Found("Walking down the river road\nSinging to the morning light", source = LyricsFinder.LETRAS), lookup())
    }

    @Test
    fun netEasesUntimedCopyStandsInWhenLetrasHasNone() {
        netEaseHas(netEasesCopy, search())
        assertEquals(Lyrics.Found(netEasesCopy, source = LyricsFinder.NETEASE), lookup())
    }

    @Test
    fun netEasesTimedCopyBeatsLetrasWithoutAskingIt() {
        netEaseHas("[00:05.00] Walkin down the rivr road\n[00:10.00] Singing\n[00:15.00] To the morning light")
        val found = lookup() as Lyrics.Found
        assertEquals(LyricsFinder.NETEASE, found.source)
        assertEquals(3, found.lines.size)
        assertTrue(fake.requestedUrls.none { it.startsWith("https://solr.sscdn.co/") })
    }

    /** The Japanese store naming the song in its own script, which NetEase doesn't have it under. */
    private fun storeHasOwnNames() {
        val others = fake.handler
        fake.handler = { request ->
            when {
                request.url.host != "itunes.apple.com" && request.url.queryParameter("s")?.contains("川の道") == true -> FakeSpotify.html(request, """{"result":{}}""")
                request.url.encodedPath == "/search" && request.url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[{"trackId":42,"trackName":"River Road","artistName":"The Walkers"}]}""")
                request.url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"川の道","artistName":"歩く人"}]}""")
                else -> others(request)
            }
        }
    }

    @Test
    fun netEasesUntimedCopyUnderTheGivenNamesGivesWayToLetrasToo() {
        netEaseHas(netEasesCopy)
        storeHasOwnNames()
        assertEquals(Lyrics.Found("Walking down the river road\nSinging to the morning light", source = LyricsFinder.LETRAS), lookup())
        assertTrue(fake.requestedUrls.any { "川の道" in java.net.URLDecoder.decode(it, "UTF-8") && "163.com" in it })
    }

    @Test
    fun netEasesTimedCopyUnderTheGivenNamesBeatsLetrasWithoutAskingIt() {
        netEaseHas("[00:05.00] Walkin down the rivr road\n[00:10.00] Singing\n[00:15.00] To the morning light")
        storeHasOwnNames()
        assertEquals(LyricsFinder.NETEASE, (lookup() as Lyrics.Found).source)
        assertTrue(fake.requestedUrls.none { it.startsWith("https://solr.sscdn.co/") })
    }

    @Test
    fun aMatchingSearchResultSuppliesItsOwnPageAndPreservesLinesAndEntities() {
        respond(
            search(doc(type = "1"), doc(title = "Different Road"), doc(artist = "Someone Else"), doc()),
            "<div class=\"lyric-content other-class\"><p>Walking &amp; singing<br/>On the r&iacute;ver<br />&#x1F3B5; &lt;home&gt;</p> <p>Second verse &#99999999999;</p></div>"
        )
        assertEquals(Lyrics.Found("Walking & singing\nOn the ríver\n🎵 <home>\n\nSecond verse &#99999999999;", source = LyricsFinder.LETRAS), lookup())
        assertEquals(listOf(pageUrl), fake.requestedUrls.filter { it.startsWith("https://www.letras.com/") })
        val asked = fake.requestedUrls.first { it.startsWith("https://solr.sscdn.co/") }.toHttpUrl()
        assertEquals("River Road The Walkers", asked.queryParameter("q"))
        assertEquals("json", asked.queryParameter("wt"))
        assertTrue(fake.requestHeaders.any { it.first == "Sec-Fetch-Mode" && it.second == "navigate" })
        assertTrue(fake.requestHeaders.any { it.first == "Accept-Language" && it.second.startsWith("es-AR") })
    }

    @Test
    fun aPageForAComputersBrowserHasItsWordsInAnotherBox() {
        val ad = """<div id="pub_3" class="--lyric"><div id="pub_3_ad"></div></div>"""
        respond(page = """<div class="lyric"><div class="lyric-original"><p>Walking down the river road<br/>Singing</p>$ad<p>To the morning light</p></div></div><div class="lyric-info">Written by someone</div>""")
        assertEquals(Lyrics.Found("Walking down the river road\nSinging\n\nTo the morning light", source = LyricsFinder.LETRAS), lookup())
        // With both boxes in it, a page's first are the computer's, wherever each is.
        respond(page = """<div class="lyric-content"><p>Of the phone</p></div><div class="lyric-original g-1"><p>Of the computer</p></div>""")
        assertEquals(Lyrics.Found("Of the computer", source = LyricsFinder.LETRAS), lookup())
    }

    @Test
    fun anArtistCreditWithAGuestMatchesButOtherSongsNeverDo() {
        respond(search(doc(artist = "The Walkers feat. A Singer")))
        assertTrue(lookup() is Lyrics.Found)
        for (results in listOf(search(), search(doc(artist = "Someone Else")), search(doc(title = "Another Song")), search(doc(type = "1")))) {
            fake.requestedUrls.clear()
            respond(results)
            assertEquals(Lyrics.None, lookup())
            assertTrue(fake.requestedUrls.none { it.startsWith("https://www.letras.com/") })
        }
    }

    @Test
    fun aSearchWithNoSuchSongIsAnAnswerEvenWhenNoOtherServiceGivesOne() {
        // Everything is down but Letras, which answers that it has no such song, and LRCLIB, which comes back once Letras has been asked.
        fake.handler = { request ->
            when {
                request.url.host == "solr.sscdn.co" -> FakeSpotify.html(request, search(doc(title = "Another Song")))
                request.url.host == "lrclib.net" && fake.requestedUrls.any { "solr.sscdn.co" in it } -> FakeSpotify.html(request, "[]")
                else -> throw IOException("offline")
            }
        }
        assertEquals(Lyrics.None, lookup())
    }

    @Test
    fun aSongFiledUnderTheGuestItsTitleCreditsMatches() {
        respond(search(doc(artist = "A Singer")))
        assertTrue(runBlocking { LyricsFinder(fake.client(), "test", busyPauseMs = 0).firstLook(MusicMetadata("River Road (feat. A Singer)", "The Walkers"), 20_000).lyrics } is Lyrics.Found)
    }

    @Test
    fun theAdsBetweenVersesAreLeftOutAndAllTheWordsKept() {
        val ad = """<div id="pub_22" data-refresh="20" class="--betweenLyrics"><div id="pub_22_ad_refresh" class="an-cnt-r"><div id="pub_22_ad" class="an-cnt-f"></div></div></div>"""
        respond(page = """<div class="lyric-content font --lyrics"><p>Walking down the river road<br/>Singing</p>$ad<p>To the morning light<br/>And home</p></div><div class="lyric-info">Written by someone</div>""")
        assertEquals(Lyrics.Found("Walking down the river road\nSinging\n\nTo the morning light\nAnd home", source = LyricsFinder.LETRAS), lookup())
        // One that never ends leaves the page as it is.
        respond(page = """<div class="lyric-content"><p>Walking down the river road</p></div><div id="pub_9">""")
        assertEquals(Lyrics.Found("Walking down the river road", source = LyricsFinder.LETRAS), lookup())
    }

    @Test
    fun aSongShownWithLetrassTranslationBesideItHasItsOwnWordsOnly() {
        val ad = """<div id="pub_22" class="--betweenLyrics"><div id="pub_22_ad"></div></div>"""
        respond(
            page = """<div class="lyric-content font --lyrics"><p class="lyric-disclaimer" data-auto-translation="true">Traducción automática</p>""" +
                """<div class="lyric-translation"><div class="lyric-translation-left"><strong>River Road</strong> <p><span>Walking down the river road</span><br/><span>Singing</span><br/></p>""" +
                """$ad<p><span>To the morning light</span><br/></p></div>""" +
                """<div class="lyric-translation-right"><h3 class="lyric-songTranslationName">Camino del río</h3><p><span>Caminando por el camino del río</span></p></div></div></div>"""
        )
        assertEquals(Lyrics.Found("Walking down the river road\nSinging\n\nTo the morning light", source = LyricsFinder.LETRAS), lookup())
    }

    @Test
    fun encodedWordsRoundTripAcrossLineAndVerseBreaks() {
        val random = Random(207)
        val alphabet = "abc ñé日本&<>\"'"
        repeat(30) {
            val lines = List(3) { List(20) { alphabet[random.nextInt(alphabet.length)] }.joinToString("").trim() }
            val encoded = lines.map { line -> line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;") }
            respond(page = "<div class=\"lyric-content\"><p>${encoded[0]}<br/>${encoded[1]}</p><p>${encoded[2]}</p></div>")
            assertEquals(Lyrics.Found("${lines[0]}\n${lines[1]}\n\n${lines[2]}", source = LyricsFinder.LETRAS), lookup())
        }
    }

    @Test
    fun anInstrumentalsPageSaysSo() {
        // As Letras writes it, in the page's own language.
        respond(page = "<div class=\"lyric-content font --lyrics\"><div class=\"instrumental-lyric --mobile\"><i class=\"instrumental-image\"></i><div class=\"instrumental-text\"><h2 class=\"instrumental-title\">Canción Instrumental</h2><p class=\"instrumental-description\">Esta canción no tiene letra</p></div></div></div>")
        assertEquals(Lyrics.Instrumental, lookup())
    }

    @Test
    fun aPageWithoutWordsOrWithOnlyWhitespaceHasNone() {
        for (page in listOf("<html>Instrumental</html>", "<div class=\"lyric-content\"><p> </p></div>")) {
            respond(page = page)
            assertEquals(Lyrics.None, lookup())
        }
    }

    @Test
    fun brokenOrBlockedResponsesAreUnavailable() {
        for (results in listOf("LetrasSug({broken})", "LetrasSug({})")) {
            respond(results = results, unavailableElsewhere = true)
            assertEquals(Lyrics.Unavailable, lookup())
        }
        for (code in listOf(403, 500)) {
            respond(unavailableElsewhere = true, pageCode = code)
            assertEquals(Lyrics.Unavailable, lookup())
        }
        fake.handler = { throw IOException("offline") }
        assertEquals(Lyrics.Unavailable, lookup())
        respond(unavailableElsewhere = true)
        val answer = fake.handler
        fake.handler = { request -> if (request.url.host == "solr.sscdn.co") FakeSpotify.html(request, "Blocked", code = 403) else answer(request) }
        assertEquals(Lyrics.Unavailable, lookup())
        fake.delayMillis = 80
        assertEquals(Lyrics.Unavailable, lookup(timeoutMs = 10))
    }

    @Test
    fun wordsAlreadyFoundWinOverAnUntimedFallback() {
        respond()
        val answer = fake.handler
        var timed = ""
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") FakeSpotify.html(request, JSONArray().put(JSONObject()
                .put("trackName", song.title).put("artistName", song.artist).put("plainLyrics", "Words already found").put("syncedLyrics", timed)).toString())
            else answer(request)
        }
        assertEquals(Lyrics.Found("Words already found", source = LyricsFinder.LRCLIB), lookup())
        // Untimed words from Letras couldn't better them, so it isn't asked.
        assertTrue(fake.requestedUrls.none { it.startsWith("https://solr.sscdn.co/") })
        fake.requestedUrls.clear()
        timed = "[00:01.00] Words already found\n[00:04.00] Singing again"
        assertTrue(lookup() is Lyrics.Found)
        assertTrue(fake.requestedUrls.none { it.startsWith("https://solr.sscdn.co/") })
    }
}
