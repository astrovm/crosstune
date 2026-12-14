package com.astrovm.crosstune

import com.astrovm.crosstune.LyricsFinder.Lyrics
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** What each lyrics service may send back that isn't what it should: a part missing, the wrong kind, or too little. Nothing is made up from it. */
@RunWith(RobolectricTestRunner::class)
class LyricsFinderShapesTest {

    private val fake = FakeSpotify()
    private val song = MusicMetadata("初恋", "三田寛子")
    private val lrc = "[00:16.000]五月雨は緑色\n[00:23.080]悲しくさせたよ"

    private fun quote(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    /** Each service answers with what it's given; the ones not given nothing. */
    private fun route(
        lrclib: String = "[]",
        search: String = """{"result":{}}""",
        lyric: String = "{}",
        lookup: String = """{"results":[]}""",
        next: String? = null,
        browse: String = "{}"
    ) {
        fake.handler = { request: Request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, lrclib)
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, search)
                url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, lyric)
                url.encodedPath == "/lookup" -> FakeSpotify.html(request, lookup)
                url.encodedPath == "/youtubei/v1/next" -> next?.let { FakeSpotify.html(request, it) } ?: throw IOException("offline")
                url.encodedPath == "/youtubei/v1/browse" -> FakeSpotify.html(request, browse)
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
    }

    private fun lookUp(metadata: MusicMetadata = song, finder: LyricsFinder = LyricsFinder(fake.client(), "test", busyPauseMs = 0)) =
        runBlocking { finder.lyricsOf(metadata) }

    private fun netEaseSong(extra: String = "", artists: String = """[{"name":"三田寛子"}]""", name: String = "初恋") =
        """{"result":{"songs":[{"id":2,"name":"$name","artists":$artists$extra}]}}"""

    private fun words(result: Lyrics) = (result as? Lyrics.Found)?.words

    private val doubledTitle = MusicMetadata("夜空色", "夜空色 - 星の声")

    /** Only the search with this exact credit can find the song. */
    private fun onlyUnder(artist: String, named: String = doubledTitle.title, by: String = artist) {
        route(lyric = """{"lrc":{"lyric":"[00:03.00]one\n[00:06.00]two"}}""")
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.queryParameter("s") == "${doubledTitle.title} $artist") {
                FakeSpotify.html(request, netEaseSong(name = named, artists = """[{"name":"$by"}]"""))
            } else answer(request)
        }
    }

    @Test
    fun aPlayerMayRepeatTheSongTitleBeforeTheArtist() {
        onlyUnder("星の声")
        for (dash in listOf(" - ", " – ", " — ")) {
            val result = lookUp(doubledTitle.copy(artist = "夜空色${dash}星の声")) as Lyrics.Found
            assertEquals("one\ntwo", result.words)
            assertEquals(listOf(3_000L, 6_000L), result.lines.map { it.timeMs })
        }
    }

    @Test
    fun theWholeCreditHasTheFirstChanceEvenWhenTheSongHasTheSameName() {
        onlyUnder(doubledTitle.artist)
        assertEquals("one\ntwo", words(lookUp(doubledTitle)))
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().queryParameter("s") == "夜空色 星の声" })
    }

    @Test
    fun takingOffTheTitleStillChecksTheSingerAndTheTake() {
        onlyUnder("星の声", by = "別の歌手")
        assertEquals(Lyrics.None, lookUp(doubledTitle))
        onlyUnder("星の声", named = "夜空色 (Live)")
        assertEquals(Lyrics.None, lookUp(doubledTitle))
    }

    @Test
    fun anUnrelatedCreditOrRecordingNoteIsNotASinger() {
        for ((credit, artist) in listOf("夜空 - 星の声" to "星の声", "星の声" to "歌手", "夜空色 – Topic" to "Topic") +
            listOf("Topic", "Live", "Unknown Artist", "群星", "♪").map { "夜空色 - $it" to it }) {
            onlyUnder(artist)
            assertEquals(credit, Lyrics.None, lookUp(doubledTitle.copy(artist = credit)))
            assertTrue(credit, fake.requestedUrls.none { it.toHttpUrl().queryParameter("s") == "夜空色 $artist" })
        }
    }

    @Test
    fun answersLrclibSendsThatArentSongsOrHaveNoNamesAreLeftOut() {
        val named = """{"trackName":"初恋","artistName":"三田寛子","plainLyrics":"Words"}"""
        route(lrclib = """[1,"two",null,{"trackName":"初恋"},{"artistName":"三田寛子"},{"trackName":5,"artistName":"三田寛子"},{"trackName":" ","artistName":"x"},$named]""")
        assertEquals("Words", words(lookUp()))
    }

    @Test
    fun wordsThatArentTextOrTimesThatArentNumbersAreNotTaken() {
        route(lrclib = """[{"trackName":"初恋","artistName":"三田寛子","plainLyrics":5,"syncedLyrics":["x"],"duration":"long"}]""")
        assertEquals(Lyrics.None, lookUp())
        route(lrclib = """[{"trackName":"初恋","artistName":"三田寛子","plainLyrics":"  ","syncedLyrics":" ","duration":-3}]""")
        assertEquals(Lyrics.None, lookUp())
        route(lrclib = """[{"trackName":"初恋","artistName":"三田寛子","plainLyrics":"Kept","duration":0}]""")
        assertEquals(Lyrics.Found("Kept", source = LyricsFinder.LRCLIB), lookUp())
    }

    @Test
    fun timedWordsWithNoWordsOtherwiseAreTheWords() {
        route(lrclib = """[{"trackName":"初恋","artistName":"三田寛子","plainLyrics":null,"syncedLyrics":${quote(lrc)},"duration":200}]""")
        val found = lookUp() as Lyrics.Found
        assertEquals("五月雨は緑色\n悲しくさせたよ", found.words)
        assertEquals(2, found.lines.size)
        assertEquals(200_000L, found.lengthMs)
    }

    @Test
    fun aNetEaseSearchWithoutResultsOrSongsOrTheRightOnesIsNone() {
        route(search = "[]")
        assertEquals(Lyrics.None, lookUp())
        route(search = """{"result":{"songs":[]}}""")
        assertEquals(Lyrics.None, lookUp())
        route(search = """{"result":{"songs":[1,null,{"id":3,"name":"初恋"}]}}""")
        assertEquals(Lyrics.None, lookUp())
        route(search = netSong(artists = """[1,null,{"nome":"x"},{"name":"Someone"}]"""))
        assertEquals(Lyrics.None, lookUp())
        route(search = netSong(artists = "5"))
        assertEquals(Lyrics.None, lookUp())
    }

    private fun netSong(artists: String = """[{"name":"三田寛子"}]""", extra: String = "") = netEaseSong(extra, artists)

    @Test
    fun aNetEaseSongOfAnotherAlbumOrNoneIsTheSameSongWhenItsNameIs() {
        route(search = netSong(extra = ""","album":{"name":"初恋"}"""), lyric = """{"lrc":{"lyric":${quote(lrc)}}}""")
        assertEquals("五月雨は緑色\n悲しくさせたよ", words(lookUp()))
        route(search = netSong(extra = ""","album":5"""), lyric = """{"lrc":{"lyric":${quote(lrc)}}}""")
        assertEquals("五月雨は緑色\n悲しくさせたよ", words(lookUp()))
    }

    /** The first hit and lyric format in the extension's NetEase fixtures. */
    private fun toto(title: String, lines: String, lrclib: String = "[]") {
        val hit = """{"id":2016009,"name":"$title","duration":295000,"artists":[{"name":"TOTO"}],"album":{"name":"Africa"}}"""
        route(
            lrclib = lrclib,
            search = """{"result":{"songs":[$hit]},"code":200}""",
            lyric = """{"sgc":false,"lrc":{"version":1,"lyric":${quote(lines)}},"code":200}"""
        )
    }

    @Test
    fun aSongNamedAfterItsBandCanHaveJustOneHeadingLineOnNetEase() {
        fun read(title: String, lines: String): Lyrics {
            toto(title, lines)
            return lookUp(MusicMetadata(title, "TOTO"))
        }

        // With the instrumental mark removed, only one line remains.
        assertEquals(Lyrics.Instrumental, read("TOTO", "[00:00.00]TOTO\n[00:01.00][Instrumental]"))
        val sung = "Paper boats along the river"
        val expected = Lyrics.Found(sung, listOf(LyricLine(10_500, sung)), lengthMs = 295_000, source = LyricsFinder.NETEASE)
        assertEquals(expected, read("TOTO", "[00:00.00]TOTO\n[00:01.00]\n[00:02.00]TOTO\n[00:10.50]$sung"))
        assertEquals(expected, read("Africa", "[00:00.00]TOTO\n[00:01.00]Africa\n[00:10.50]$sung"))
    }

    @Test
    fun aNoteUnderTheTitleCanFollowABlankLineAndTheVerseAndChorusAreSung() {
        val verse = "Verse: Paper boats along the river"
        val chorus = "Chorus: We sang until the morning came"
        toto("Africa", "[00:00.00]Africa\n[00:01.00]\n[00:02.00](Some Writer)\n[00:10.50]$verse\n[00:15.50]$chorus")
        val lines = listOf(LyricLine(10_500, verse), LyricLine(15_500, chorus))
        assertEquals(Lyrics.Found("$verse\n$chorus", lines, lengthMs = 295_000, source = LyricsFinder.NETEASE), lookUp(MusicMetadata("Africa", "TOTO")))
    }

    @Test
    fun theRecordingPlayingWinsEvenWhenOnlyOneCopyHasTimes() {
        val playing = MusicMetadata("Africa", "TOTO", lengthMs = 295_000)
        val sung = "Paper boats along the river"
        fun first(liveTimes: String?, studio: String): Lyrics {
            val live = """{"id":2,"name":"Africa","trackName":"Africa","artistName":"Toto","albumName":"Live in Somewhere",
                "duration":340.0,"instrumental":false,"hasWordSync":false,"plainLyrics":"$sung","syncedLyrics":${liveTimes?.let(::quote)}}"""
            toto("Africa", studio, lrclib = "[$live]")
            return runBlocking { LyricsFinder(fake.client(), "test", busyPauseMs = 0).firstLook(playing).lyrics }
        }

        val words = Lyrics.Found(sung, lengthMs = 295_000, source = LyricsFinder.NETEASE)
        val timed = words.copy(lines = listOf(LyricLine(10_500, sung)))
        assertEquals(timed, first("[00:40.50] $sung", "[00:10.50]$sung"))
        assertEquals(timed, first(null, "[00:10.50]$sung"))
        assertEquals(words, first("[00:40.50] $sung", sung))
    }

    @Test
    fun aNetEaseLyricThatIsntAnObjectOrHasNoWordsIsNone() {
        route(search = netSong(), lyric = "[]")
        assertEquals(Lyrics.None, lookUp())
        route(search = netSong(), lyric = "{}")
        assertEquals(Lyrics.None, lookUp())
        route(search = netSong(), lyric = """{"lrc":5,"yrc":5}""")
        assertEquals(Lyrics.None, lookUp())
        route(search = netSong(), lyric = """{"lrc":{},"yrc":{}}""")
        assertEquals(Lyrics.None, lookUp())
        route(search = netSong(), lyric = """{"lrc":{"lyric":""},"yrc":{"lyric":"not timed"}}""")
        assertEquals(Lyrics.None, lookUp())
    }

    @Test
    fun aNetEaseSongsLengthIsKeptWhenItSaysAndNotWhenItDoesnt() {
        route(search = netSong(extra = ""","duration":201000"""), lyric = """{"lrc":{"lyric":${quote(lrc)}}}""")
        assertEquals(201_000L, (lookUp() as Lyrics.Found).lengthMs)
        route(search = netSong(extra = ""","duration":0"""), lyric = """{"lrc":{"lyric":${quote(lrc)}}}""")
        assertEquals(null, (lookUp() as Lyrics.Found).lengthMs)
    }

    @Test
    fun theStoresOwnNamesNeedBeAnswerWithBothNamesAndOtherThanTheGiven() {
        val given = MusicMetadata("Hatsukoi", "Hiroko Mita")
        val found = """{"results":[{"trackId":42,"trackName":"Hatsukoi","artistName":"Hiroko Mita"}]}"""
        for (own in listOf(
            "[]", "{}", """{"results":[]}""", """{"results":[5]}""", """{"results":[{}]}""",
            """{"results":[{"trackName":"初恋"}]}""", """{"results":[{"artistName":"三田寛子"}]}""", """{"results":[{"trackName":" ","artistName":" "}]}""",
            """{"results":[{"trackName":"Hatsukoi","artistName":"Hiroko Mita"}]}"""
        )) {
            route(search = """{"result":{}}""", lookup = own)
            fake.requestedUrls.clear()
            val before = fake.handler
            fake.handler = { request -> if (request.url.encodedPath == "/search") FakeSpotify.html(request, found) else before(request) }
            assertEquals(Lyrics.None, lookUp(given))
            // Not their names, so nothing is asked of NetEase under them.
            assertTrue(fake.requestedUrls.none { it.startsWith("https://music.163.com/") && "%E5%88%9D%E6%81%8B" in it })
        }
    }

    @Test
    fun aStoreNamingTheSongAtHomeOtherwiseIsNotTheSameSong() {
        val given = MusicMetadata("初恋", "三田寛子")
        for (home in listOf("""{"results":[]}""", """{"results":[{"trackName":"別の曲","artistName":"三田寛子"}]}""", """{"results":[{"trackName":"初恋","artistName":"誰か"}]}""")) {
            route(lookup = home, search = netSong())
            assertEquals(Lyrics.None, lookUp(given))
        }
    }

    @Test
    fun youTubeMusicPageMissingAnyPartOfTheWayHasNoWords() {
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, youTubeMusicSong = { "vid1" })
        val page = """{"tabs":[{"browseEndpoint":{"browseId":"MPLYt_words"}}]}"""
        // The song has no lyrics page.
        route(next = "{}")
        assertEquals(Lyrics.None, lookUp(finder = finder))
        for (browse in listOf(
            "{}", """{"contents":{}}""", """{"contents":{"elementRenderer":{}}}""", """{"contents":{"elementRenderer":{"newElement":{}}}}""",
            """{"contents":{"elementRenderer":{"newElement":{"type":{}}}}}""", """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{}}}}}}""",
            """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{}}}}}}}""",
            """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{}}}}}}}}""",
            """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{"lyricsData":{}}}}}}}}}""",
            """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[]}}}}}}}}}""",
            """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[{"lyricLine":"♪"},{"lyricLine":" "},3]}}}}}}}}}"""
        )) {
            route(next = page, browse = browse)
            assertEquals(Lyrics.None, lookUp(finder = finder))
        }
    }

    @Test
    fun youTubeMusicLinesWithoutAllTheirTimesAreTheWordsUntimedAndOnesTimedAreInOrder() {
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, youTubeMusicSong = { "vid1" })
        val next = """{"tabs":[{"browseEndpoint":{"browseId":"MPLYt_words"}}]}"""
        fun page(lines: String) = """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[$lines]}}}}}}}}}"""
        route(next = next, browse = page("""{"lyricLine":"One","cueRange":{"startTimeMilliseconds":"1000"}},{"lyricLine":"Two"}"""))
        assertEquals(Lyrics.Found("One\nTwo", source = LyricsFinder.YOUTUBE_MUSIC), lookUp(finder = finder))
        route(next = next, browse = page("""{"lyricLine":"One","cueRange":{"startTimeMilliseconds":"soon"}},{"lyricLine":"Two","cueRange":{}}"""))
        assertEquals(Lyrics.Found("One\nTwo", source = LyricsFinder.YOUTUBE_MUSIC), lookUp(finder = finder))
        route(next = next, browse = page("""{"lyricLine":"Late","cueRange":{"startTimeMilliseconds":"9000"}},{"lyricLine":"♪","cueRange":{"startTimeMilliseconds":"500"}},{"lyricLine":"Early","cueRange":{"startTimeMilliseconds":"1000"}}"""))
        val timed = lookUp(finder = finder) as Lyrics.Found
        assertEquals("Late\nEarly", timed.words)
        assertEquals(listOf("Early", "Late"), timed.lines.map { it.text }.filter { it != "♪" })
    }
}
