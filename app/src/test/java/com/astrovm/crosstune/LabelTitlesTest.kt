package com.astrovm.crosstune

import com.astrovm.crosstune.LyricsFinder.Lyrics
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A label's upload, titled "Film: Song Full Song | Singers", has the words of the song it names first (Issue #1325). */
@RunWith(RobolectricTestRunner::class)
class LabelTitlesTest {
    @Test
    fun aLabelsTitleIsReadInParts() {
        assertEquals(listOf("Fake Song", "Fake Film", "Fake Singer"), LabelTitles.parts("Fake Song | Fake Film |  | Fake Singer "))
        assertEquals(listOf("Fake Song|Fake Film"), LabelTitles.parts("Fake Song|Fake Film"))
        assertEquals(emptyList<String>(), LabelTitles.parts(" | "))
    }

    @Test
    fun theSongIsTheFirstPartWithoutWhatItSaysOfTheUpload() {
        for ((part, song) in listOf(
            "Fake Song Song With Telugu Lyrics" to "Fake Song",
            "Fake Tune With Hindi Lyrics" to "Fake Tune",
            "Fake Film: Fake Song Full Song" to "Fake Song",
            "Full Video: Fake Song" to "Fake Song",
            "Fake Song 8K Video" to "Fake Song",
            "Fake Song 4k video" to "Fake Song",
            "Fake Song HD Video" to "Fake Song",
            "Fake Song FULL VIDEO SONG" to "Fake Song",
            "Fake Song Full Audio Song" to "Fake Song",
            "Fake Song Full Video" to "Fake Song",
            "Fake Song Video Song" to "Fake Song",
            "Fake Song Audio Song" to "Fake Song",
            "Fake Song Lyrical Video" to "Fake Song",
            "Fake Song Lyrical" to "Fake Song",
            "Fake Song Video" to "Fake Song",
            "Fake Film: Part Two: Fake Song" to "Fake Song",
            "Fake  Song   Full Song" to "Fake Song",
            // A song named "Love Song" keeps its name: only what's said of the upload goes, once.
            "Fake Love Song Full Video" to "Fake Love Song",
            "Fake Love Song Full Video Song" to "Fake Love Song",
            "Fake Song Video Video" to "Fake Song Video"
        )) assertEquals(part, song, LabelTitles.song(part))
    }

    @Test
    fun aFirstPartWithNothingToLeaveOutIsNoOtherSong() {
        for (part in listOf("Fake Song", " Fake Song ", "Fake Love Song", "Fake Song With Lyrics", "Video", "Full Song", "Fake Film: ", "Fake Song Fullsong", "Full Video Song", "Fake Film: Full Video")) {
            assertNull(part, LabelTitles.song(part))
        }
    }

    private val fake = FakeSpotify()

    /** What YouTube Music was asked to find, as the song and its artist. */
    private val asked = mutableListOf<Pair<String, String>>()

    /** Each request's query values, from all services. */
    private val sentValues = mutableListOf<String>()

    /**
     * YouTube Music has [words] for each song and artist it knows, LRCLIB and the rest nothing, and the store [artists]
     * under [label]. A song by [stalled] is never matched: its lookup goes on until it's stopped. The whole lookup gets [totalMs].
     */
    private fun finder(
        words: Map<Pair<String, String>, List<Pair<String, Long>>>,
        artists: String = """{"results":[]}""",
        stalled: String? = null,
        totalMs: Long = LyricsFinder.TOTAL_TIMEOUT_MS
    ): LyricsFinder {
        fake.handler = { request ->
            val url = request.url
            synchronized(sentValues) { url.queryParameterNames.forEach { sentValues += url.queryParameterValues(it).filterNotNull() } }
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                url.encodedPath == "/youtubei/v1/next" -> {
                    val video = sent(request).getString("videoId")
                    FakeSpotify.html(request, """{"tabs":[{"browseEndpoint":{"browseId":"MPLYt_$video"}}]}""")
                }
                url.encodedPath == "/youtubei/v1/browse" -> {
                    val page = sent(request).getString("browseId").removePrefix("MPLYt_")
                    FakeSpotify.html(request, page(words.entries.elementAt(page.toInt()).value))
                }
                url.host == "music.163.com" -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                url.host == "itunes.apple.com" && url.queryParameter("entity") == "musicArtist" -> FakeSpotify.html(request, artists)
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        return LyricsFinder(fake.client(), "test", busyPauseMs = 0, youTubeMusicSong = { song ->
            synchronized(asked) { asked += song.title to song.artist }
            if (song.artist == stalled) awaitCancellation()
            words.keys.indexOf(song.title to song.artist).takeIf { it >= 0 }?.toString()
        }, totalTimeoutMs = totalMs)
    }

    private fun sent(request: okhttp3.Request) = JSONObject(okio.Buffer().also { checkNotNull(request.body) { "Expected a body" }.writeTo(it) }.readUtf8())

    private fun page(lines: List<Pair<String, Long>>): String {
        val data = lines.joinToString(",") { (text, start) ->
            """{"lyricLine":${JSONObject.quote(text)},"cueRange":{"startTimeMilliseconds":"$start","endTimeMilliseconds":"0"}}"""
        }
        return """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[$data]}}}}}}}}}"""
    }

    private val sung = listOf("First fake line" to 12_000L, "Second fake line" to 15_500L)

    private fun LyricsFinder.wordsOf(title: String, artist: String) = (runBlocking { lyricsOf(MusicMetadata(title, artist)) } as? Lyrics.Found)?.words

    @Test
    fun aFilmSongFromALabelsChannelHasItsSingersWords() {
        // Report 150's shape: the film before a colon, "Full Song" after, and the singers in the next part.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer, Other Singer") to sung))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Film: Fake Song Full Song | Fake Singer, Other Singer", "Fake-Label"))
    }

    @Test
    fun aSongWithLyricsOnScreenHasThePlayersSingersWords() {
        // Report 138's shape: the singer is the player's artist, and the title's next parts are the film, actors and channel.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung))
        val title = "Fake Song Song With Telugu Lyrics | Fake Film | Fake Actor, Other Actor | Fake Channel"
        assertEquals("First fake line\nSecond fake line", finder.wordsOf(title, "Fake Singer"))
        // Report 137's: no singer named anywhere, so none is found.
        assertEquals(Lyrics.None, runBlocking { finder.lyricsOf(MusicMetadata(title, "Fake Channel")) })
    }

    @Test
    fun theSingerThePlayerNamesWinsOverTheTitlesFilm() {
        // A film's name may be credited with another take: the player's artist, named nowhere in the title, goes first.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung, ("Fake Song" to "Fake Film") to listOf("Another fake song" to 9_000L)))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Song Full Song | Fake Film | Fake Actor", "Fake Singer"))
        assertTrue(("Fake Song" to "Fake Film") !in asked)
    }

    @Test
    fun aChannelTheTitleNamesGoesInItsPlace() {
        // The player's artist is the title's last part, the channel: the title's order holds, and the film's take wins.
        val finder = finder(mapOf(("Fake Song" to "Fake Channel") to sung, ("Fake Song" to "Fake Film") to listOf("Another fake song" to 9_000L)))
        assertEquals("Another fake song", finder.wordsOf("Fake Song Full Song | Fake Film | Fake Actor | Fake Channel", "Fake Channel"))
        assertEquals(listOf("Fake Film"), asked.filter { it.first == "Fake Song" }.map { it.second })
    }

    @Test
    fun aClassicalChannelsPlayingOfASungSongStaysLikelyAnInstrumental() {
        // A piano channel filed as Classical plays a song its title names: the singer's words aren't the piece, so it
        // stays likely an instrumental, and a voice heard on the phone turns it back (Issue #839).
        val classical = """{"results":[{"artistName":"Fake Piano","primaryGenreName":"Classical"}]}"""
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung), classical)
        assertEquals(Lyrics.LikelyInstrumental, runBlocking { finder.lyricsOf(MusicMetadata("Fake Song Video | Fake Singer | Fake Piano", "Fake Piano")) })
        assertTrue(asked.none { it.first == "Fake Song" })
    }

    @Test
    fun theNextArtistsAreNotAskedOnceOneHasWords() {
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Song Full Song | Fake Singer | Fake Film | Fake Actor", "Fake-Label"))
        assertEquals(listOf("Fake-Label", "Fake Singer"), asked.filter { it.first == "Fake Song" }.map { it.second })
    }

    @Test
    fun aLabelSongWithNoWordsIsAskedOfYouTubeMusicAloneByFourArtistsAtMost() {
        val finder = finder(emptyMap())
        assertEquals(Lyrics.None, runBlocking { finder.lyricsOf(MusicMetadata("Fake Song Full Song | Fake Singer | Fake Film | Fake Actor | Fake Channel", "Fake-Label")) })
        assertEquals(listOf("Fake-Label", "Fake Singer", "Fake Film", "Fake Actor"), asked.filter { it.first == "Fake Song" }.map { it.second })
        // LRCLIB, the store, NetEase and the rest aren't asked for the song alone.
        assertTrue(sentValues.isNotEmpty() && "Fake Song" !in sentValues)
    }

    @Test
    fun aLabelSongStillLookedForWhenTimeRunsOutLeavesWhatWasFound() {
        // The singer's lookup never ends: the whole lookup's time runs out, and "no words" stays, not "unavailable".
        val finder = finder(emptyMap(), stalled = "Fake Singer", totalMs = 3_000)
        assertEquals(Lyrics.None, runBlocking { finder.lyricsOf(MusicMetadata("Fake Song Full Song | Fake Singer", "Fake-Label")) })
        assertTrue(("Fake Song" to "Fake Singer") in asked)
    }

    @Test
    fun aTitleWithNothingToLeaveOutIsNotAskedAgain() {
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung))
        assertEquals(Lyrics.None, runBlocking { finder.lyricsOf(MusicMetadata("Fake Song | Fake Singer", "Fake-Label")) })
        assertEquals(listOf("Fake Song | Fake Singer" to "Fake-Label"), asked.distinct())
        // Nor is a title in one part.
        asked.clear()
        assertEquals(Lyrics.None, runBlocking { finder.lyricsOf(MusicMetadata("Fake Song Full Song", "Fake-Label")) })
        assertEquals(listOf("Fake Song Full Song" to "Fake-Label"), asked.distinct())
    }
}
