package com.astrovm.crosstune

import com.astrovm.crosstune.LyricsFinder.Lyrics
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** Genius is the last source, for songs the usual services have no words for. */
@RunWith(RobolectricTestRunner::class)
class GeniusLyricsTest {
    private val fake = FakeSpotify()
    private val song = MusicMetadata("River Road", "The Walkers")
    private val pageUrl = "https://genius.com/The-walkers-river-road-lyrics"

    private fun hit(
        title: String = song.title, artists: String = song.artist, type: String = "song", instrumental: Boolean = false,
        path: String = "/The-walkers-river-road-lyrics", primary: String = artists
    ) = JSONObject().put("type", type).put(
        "result",
        JSONObject().put("title", title).put("artist_names", artists).put("primary_artist_names", primary).put("path", path).put("instrumental", instrumental)
    )

    private fun search(vararg hits: JSONObject) = JSONObject().put(
        "response",
        JSONObject().put("sections", JSONArray().put(JSONObject().put("type", "top_hit").put("hits", JSONArray(hits.toList()))))
    ).toString()

    private val words = """<div class="Lyrics__Container" data-lyrics-container="true" class="x">River Road Lyrics[Letra de "River Road"]<br/>[Verse 1: The Walkers]<br/>Walking down the river road<br/><a href="/1"><span>Singing to the morning light</span></a><br/><br/>[Chorus]<br/>Oh, oh &amp; home</div>""" +
        """<div data-lyrics-container="true"></div><div data-lyrics-container="true">Last light fades<br/>[Outro]</div>"""

    private fun respond(results: String = search(hit()), page: String = words, pageCode: Int = 200) {
        fake.handler = { request ->
            when (request.url.host) {
                "genius.com" -> if (request.url.encodedPath == "/api/search/multi") FakeSpotify.html(request, results) else FakeSpotify.html(request, page, code = pageCode)
                else -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else "{}")
            }
        }
    }

    private fun lookup(timeoutMs: Long = 20_000, of: MusicMetadata = song) = runBlocking {
        LyricsFinder(fake.client(), "test", busyPauseMs = 0).firstLook(of, timeoutMs).lyrics
    }

    @Test
    fun moreLinesThanAnySongHasAreNoSongs() {
        fun page(lines: Int) = "<div data-lyrics-container=\"true\">${List(lines) { "Sung" }.joinToString("<br/>")}</div>"
        respond(page = page(10_000))
        assertEquals(10_000, (lookup() as Lyrics.Found).words.lines().size)
        respond(page = page(10_001))
        assertEquals(Lyrics.None, lookup())
    }

    @Test
    fun guestCreditCannotSupplyTheWordsOfABandInsideItsName() {
        respond(search(hit(artists = "Fake Duo (with Walkers Band)")))
        assertEquals(Lyrics.None, lookup())
        respond(search(hit(artists = "Fake Duo (with Walkers)")))
        assertTrue(lookup() is Lyrics.Found)
    }

    @Test
    fun aSongWithNoPageOfItsOwnHasNoWords() {
        for (path in listOf(JSONObject.NULL, "", " ", "The-walkers-river-road-lyrics", "https://genius.com/x")) {
            val hit = hit()
            hit.getJSONObject("result").put("path", path)
            respond(search(hit))
            assertEquals("$path", Lyrics.None, lookup())
        }
    }

    @Test
    fun aGuestCreditInTheTitleCanBeThePrimaryArtistOnGenius() {
        val title = "River Road (feat. Guest)"
        respond(search(hit(title = title, artists = "", primary = "Guest")))
        assertTrue(lookup(of = song.copy(title = title)) is Lyrics.Found)
    }

    @Test
    fun aMatchingSearchResultSuppliesItsPageWithoutItsHeaderAndVerseTags() {
        respond(search(hit(type = "article"), hit(title = "Different Road"), hit(artists = "Someone Else"), hit()))
        assertEquals(
            Lyrics.Found("Walking down the river road\nSinging to the morning light\n\nOh, oh & home\nLast light fades", source = LyricsFinder.GENIUS),
            lookup()
        )
        assertEquals(listOf(pageUrl), fake.requestedUrls.filter { it.startsWith("https://genius.com/") && "/api/" !in it })
        assertEquals("River Road The Walkers", fake.requestedUrls.first { "/api/search/multi" in it }.toHttpUrl().queryParameter("q"))
        // It asks as a phone's browser does.
        assertTrue(fake.requestHeaders.any { it.first == "User-Agent" && "Mobile Safari" in it.second })
    }

    @Test
    fun aSongOnlyCreditedToOneOfItsArtistsIsTheirsStill() {
        respond(search(hit(artists = "The Walkers & Someone", primary = "The Walkers")))
        assertEquals(LyricsFinder.GENIUS, (lookup() as Lyrics.Found).source)
        respond(search(hit(artists = "Someone Else & The Walkers", primary = "Someone Else")))
        assertEquals(LyricsFinder.GENIUS, (lookup() as Lyrics.Found).source)
    }

    @Test
    fun aSongUnderAnotherScriptCanMatchItsLatinNameAndArtist() {
        respond(search(hit(title = "별빛 (River Road)", artists = "걷는 사람 (The Walkers)")))
        assertEquals(LyricsFinder.GENIUS, (lookup() as Lyrics.Found).source)
        respond(search(hit(title = "별빛 (River Rood)", artists = "걷는 사람 (The Walkers)")))
        assertEquals(LyricsFinder.GENIUS, (lookup() as Lyrics.Found).source)
        // A name in Japan's script can be one rare character, which is two of Kotlin's.
        respond(search(hit(title = "𠮷 (River Road)", artists = "걷는 사람 (The Walkers)")))
        assertEquals(LyricsFinder.GENIUS, (lookup() as Lyrics.Found).source)
        respond(search(hit(title = "별빛 (River Rood)", artists = "Someone Else")))
        assertEquals(Lyrics.None, lookup())
        respond(search(hit(title = "별빛 (River Road) (Live)", artists = "걷는 사람 (The Walkers)")))
        assertEquals(Lyrics.None, lookup())
    }

    @Test
    fun aLatinNameInTheOwnScriptsTitleIsOnlyTakenWhenItIsTheOneAndOnly() {
        val korean = "걷는 사람 (The Walkers)"
        // Two different pages under one name: not known which is the song.
        respond(search(hit(title = "별빛 (River Road)", artists = korean, path = "/a"), hit(title = "달빛 (River Road)", artists = korean, path = "/b")))
        assertEquals(Lyrics.None, lookup())
        // The same page listed twice is one.
        respond(search(hit(title = "별빛 (River Road)", artists = korean, path = "/a"), hit(title = "별빛 (River Road)", artists = korean, path = "/a")))
        assertEquals(LyricsFinder.GENIUS, (lookup() as Lyrics.Found).source)
        // A Latin name before brackets is not another script's, and a short or wrong-length name is not guessed at.
        respond(search(hit(title = "River Rood (Live)", artists = korean)))
        assertEquals(Lyrics.None, lookup())
        respond(search(hit(title = "별빛 (River Roads Home)", artists = korean)))
        assertEquals(Lyrics.None, lookup())
        respond(search(hit(title = "별빛 (Rivr)", artists = korean)))
        assertEquals(Lyrics.None, lookup(of = MusicMetadata("River", song.artist)))
        // A title in another script has no Latin spelling to compare.
        respond(search(hit(title = "별빛 (Byeolbit)", artists = korean)))
        assertEquals(Lyrics.None, lookup(of = MusicMetadata("별빛", song.artist)))
    }

    @Test
    fun aLatinNameOnlyPassesForTheSongWhenItIsTheSameWithinOneLetterAndTheLengthsAllowIt() {
        val korean = "걷는 사람 (The Walkers)"
        fun found(wanted: String, genius: String): Boolean {
            respond(search(hit(title = "별빛 ($genius)", artists = korean)))
            return lookup(of = MusicMetadata(wanted, song.artist)) is Lyrics.Found
        }
        // Every kind of letter and digit a title can have, and its first and last: a, z, 0 and 9.
        assertTrue(found("Azaz 0909", "Azaz 0909"))
        assertTrue(found("Azaz 0909 b", "Azaz 0909 c"))
        // From 7 letters on, one letter off is a typo: from 6 down, it is another name.
        assertTrue(found("abcdefg", "abcdefh"))
        assertFalse(found("abcdef", "abcdeg"))
        // One letter missing or one more is a typo as well; two are not.
        assertTrue(found("abcdefgh", "abcdefg"))
        assertTrue(found("abcdefgh", "abcdefghi"))
        assertFalse(found("abcdefgh", "abcdef"))
        assertFalse(found("abcdefgh", "abcdefghij"))
        // And up to 256 letters long.
        assertTrue(found("a".repeat(256), "a".repeat(255) + "b"))
        assertFalse(found("a".repeat(257), "a".repeat(256) + "b"))
        // A name with no letters or digits is no name to compare.
        assertFalse(found("?!", "!?"))
        // A name in Latin letters before the brackets is not a name in another script.
        respond(search(hit(title = "Moonlight (River Road)", artists = korean)))
        assertEquals(Lyrics.None, lookup())
        // Its own script's part saying it is another version of the song.
        respond(search(hit(title = "별빛 Live (River Road)", artists = korean)))
        assertEquals(Lyrics.None, lookup())
    }

    @Test
    fun aSearchWithNoSongOfTheArtistsIsAnAnswerEvenWhenNoOtherServiceGivesOne() {
        // Everything is down but Genius, which answers that it has no such song, and LRCLIB, which comes back once Genius has been asked.
        fake.handler = { request ->
            when {
                request.url.host == "genius.com" -> FakeSpotify.html(request, search(hit(title = "Other")))
                request.url.host == "lrclib.net" && fake.requestedUrls.any { "genius.com/api/search" in it } -> FakeSpotify.html(request, "[]")
                else -> throw IOException("offline")
            }
        }
        assertEquals(Lyrics.None, lookup())
        // So is the song's with no page to read.
        val others = fake.handler
        fake.handler = { request -> if (request.url.host == "genius.com") FakeSpotify.html(request, search(hit(path = ""))) else others(request) }
        fake.requestedUrls.clear()
        assertEquals(Lyrics.None, lookup())
    }

    @Test
    fun aSongItMarksAsInstrumentalHasNoWords() {
        respond(search(hit(instrumental = true)))
        assertEquals(Lyrics.Instrumental, lookup())
        assertTrue(fake.requestedUrls.none { it == pageUrl })
    }

    @Test
    fun aSongItDoesntHaveOrACrowdOfOthersIsNone() {
        respond(search(hit(title = "Other"), hit(type = "lyric"), hit(artists = "")))
        assertEquals(Lyrics.None, lookup())
        respond("""{"response":{"sections":[{"hits":[]}]}}""")
        assertEquals(Lyrics.None, lookup())
    }

    @Test
    fun aPageWithoutWordsOrAPathIsNone() {
        respond(page = "<html><div>Nothing</div><div data-lyrics-container=\"true\">River Road Lyrics<br/>[Verse]</div></html>")
        assertEquals(Lyrics.None, lookup())
        respond(search(hit(path = "")))
        assertEquals(Lyrics.None, lookup())
    }

    @Test
    fun aPageThatEndsMidBoxStillGivesItsWords() {
        respond(page = "<div data-lyrics-container=\"true\">Walking home")
        assertEquals(Lyrics.Found("Walking home", source = LyricsFinder.GENIUS), lookup())
    }

    @Test
    fun aBoxThatDoesntOpenWithTheNameKeepsItsFirstLine() {
        respond(page = "<div data-lyrics-container=\"true\">River Road is where we walk<br/>Home again</div>")
        assertEquals(Lyrics.Found("River Road is where we walk\nHome again", source = LyricsFinder.GENIUS), lookup())
    }

    @Test
    fun aServiceThatIsDownOrAnswersBadlyIsNotAnAnswer() {
        respond(pageCode = 500)
        assertEquals(Lyrics.None, lookup())
        respond("not json")
        assertEquals(Lyrics.None, lookup())
        respond("{}")
        assertEquals(Lyrics.None, lookup())
        fake.handler = { request -> if (request.url.host == "genius.com") throw IOException("offline") else FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else "{}") }
        assertEquals(Lyrics.None, lookup())
    }

    @Test
    fun itIsNotAskedWhenAnotherServiceHasTheWords() {
        respond()
        val others = fake.handler
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") FakeSpotify.html(request, """[{"trackName":"River Road","artistName":"The Walkers","plainLyrics":"Walking down\nthe road","duration":200}]""") else others(request)
        }
        assertEquals(LyricsFinder.LRCLIB, (lookup() as Lyrics.Found).source)
        assertTrue(fake.requestedUrls.none { it.startsWith("https://genius.com/") })
    }

    @Test
    fun aSongGivenInLatinLettersIsLookedUpUnderItsOwnNamesToo() {
        // Genius keeps it under the Japanese store's names, which the usual services don't have it under.
        val results = search(hit(title = "川の道", artists = "歩く人", path = "/Walkers-kawa-lyrics"))
        respond(results.replace("川の道", "River Road").replace("歩く人", "Nobody"), page = words.replace("River Road Lyrics", "川の道 Lyrics").replace("\"River Road\"", "\"川の道\""))
        val others = fake.handler
        fake.handler = { request ->
            when {
                request.url.host == "genius.com" && request.url.encodedPath == "/api/search/multi" ->
                    FakeSpotify.html(request, if (request.url.queryParameter("q")?.contains("川の道") == true) results else search())
                request.url.host == "itunes.apple.com" && request.url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[{"trackId":42,"trackName":"River Road","artistName":"The Walkers"}]}""")
                request.url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"川の道","artistName":"歩く人"}]}""")
                else -> others(request)
            }
        }
        assertEquals(Lyrics.Found("Walking down the river road\nSinging to the morning light\n\nOh, oh & home\nLast light fades", source = LyricsFinder.GENIUS), lookup())
        assertTrue(fake.requestedUrls.any { it == "https://genius.com/Walkers-kawa-lyrics" })
    }

    @Test
    fun timedWordsInRomajiGiveWayToItsInTheSongsOwnScriptUnderItsOwnNames() {
        val romaji = JSONObject().put("trackName", song.title).put("artistName", song.artist)
            .put("plainLyrics", "ashita no sora wa aoi kara\nkimi to aruku michi de\nboku wa zutto matte iru yo")
            .put("syncedLyrics", "[00:01.00] ashita no sora wa aoi kara\n[00:05.00] kimi to aruku michi de\n[00:09.00] boku wa zutto matte iru yo")
        val results = search(hit(title = "川の道", artists = "歩く人", path = "/Walkers-kawa-lyrics"))
        respond(results, page = """<div data-lyrics-container="true">川の道 Lyrics<br/>明日の空は青いから<br/>君と歩く道で</div>""")
        val others = fake.handler
        fake.handler = { request ->
            when {
                request.url.host == "lrclib.net" -> FakeSpotify.html(request, if ("River" in request.url.toString()) "[$romaji]" else "[]")
                request.url.host == "genius.com" && request.url.encodedPath == "/api/search/multi" ->
                    FakeSpotify.html(request, if (request.url.queryParameter("q")?.contains("川の道") == true) results else search())
                request.url.host == "itunes.apple.com" && request.url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[{"trackId":42,"trackName":"River Road","artistName":"The Walkers"}]}""")
                request.url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"川の道","artistName":"歩く人"}]}""")
                else -> others(request)
            }
        }
        val found = lookup() as Lyrics.Found
        assertEquals("明日の空は青いから\n君と歩く道で", found.words)
        assertEquals(LyricsFinder.GENIUS, found.source)
        // And under the given names, for a song the store has no names of its own for.
        respond(page = """<div data-lyrics-container="true">明日の空は青いから<br/>君と歩く道で</div>""")
        val given = fake.handler
        fake.handler = { request -> if (request.url.host == "lrclib.net") FakeSpotify.html(request, if ("River" in request.url.toString()) "[$romaji]" else "[]") else given(request) }
        assertEquals(Lyrics.Found("明日の空は青いから\n君と歩く道で", source = LyricsFinder.GENIUS), lookup())
    }

    @Test
    fun theLanguageMenuAndNameAPageOpensItsWordsWithAreNotWords() {
        // A song with translations opens with a menu in a box marked as not part of the words, then the name and its note.
        respond(
            page = """<div data-lyrics-container="true"><div data-exclude-from-selection="true" class="Header"><div><button><span>Translations</span></button>""" +
                """<span>Romanization</span></div><h2>River Road Lyrics</h2></div>[Letra de "River Road"]<br/>[Verse 1]<br/>Walking down the river road""" +
                """<div data-exclude-from-selection="true"></div><br/>Home</div>"""
        )
        assertEquals(Lyrics.Found("Walking down the river road\nHome", source = LyricsFinder.GENIUS), lookup())
    }

    @Test
    fun aBoxThatHoldsAnotherBoxKeepsAllItsWordsAndNothingAfterIt() {
        respond(page = "<div data-lyrics-container=\"true\">River Road Lyrics<br/>One<br/><div>Two</div><br/>Three</div><div>Footer</div>")
        assertEquals(Lyrics.Found("One\nTwo\nThree", source = LyricsFinder.GENIUS), lookup())
    }

    @Test
    fun anArtistIsOneOfTheFirstOnesNamesOrNoneAtAll() {
        // Named only as the song's primary artist.
        respond(search(hit(artists = "Someone Else", primary = "The Walkers")))
        assertEquals(LyricsFinder.GENIUS, (lookup() as Lyrics.Found).source)
        // Naming none is not naming any, so it can't be the song's.
        val unnamed = JSONObject().put("type", "song").put("result", JSONObject().put("title", song.title).put("artist_names", "Someone Else").put("path", "/x"))
        respond(search(unnamed))
        assertEquals(Lyrics.None, lookup())
        // Nor is JSON's null someone called that, or a song.
        fun without(vararg names: String) = hit().apply { names.forEach { getJSONObject("result").put(it, JSONObject.NULL) } }
        respond(search(without("artist_names", "primary_artist_names")))
        assertEquals(Lyrics.None, lookup(of = MusicMetadata(song.title, "Null")))
        respond(search(without("title")))
        assertEquals(Lyrics.None, lookup(of = MusicMetadata("Null", song.artist)))
        // Not even for a band named in signs only, as !!! is, which reads as no name at all.
        respond(search(hit(artists = "")))
        assertEquals(Lyrics.None, lookup(of = MusicMetadata(song.title, "!!!")))
    }

    @Test
    fun itIsNotAskedForWordsThatOnlyNeedTimingEither() {
        // LRCLIB has them untimed: Genius's are untimed too, so they can't be better.
        respond()
        val others = fake.handler
        fake.handler = { request ->
            when {
                request.url.host == "lrclib.net" -> FakeSpotify.html(request, """[{"trackName":"River Road","artistName":"The Walkers","plainLyrics":"Walking down\nthe road","duration":200}]""")
                request.url.host == "itunes.apple.com" && request.url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[{"trackId":42,"trackName":"River Road","artistName":"The Walkers"}]}""")
                request.url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"川の道","artistName":"歩く人"}]}""")
                else -> others(request)
            }
        }
        assertEquals(LyricsFinder.LRCLIB, (lookup() as Lyrics.Found).source)
        assertTrue(fake.requestedUrls.any { it.startsWith("https://itunes.apple.com/lookup") })
        assertTrue(fake.requestedUrls.none { it.startsWith("https://genius.com/") })
    }
}
