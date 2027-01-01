package com.astrovm.crosstune

import com.astrovm.crosstune.LyricsFinder.Lyrics
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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
    fun aTakeTagInTheTitleBlocksInitialsEvenWhenTheArtistNameHasIt() {
        assertNull(LabelTitles.initials("Live Harbor - Winter X Tide (Live)", "Live Harbor"))
    }

    @Test
    fun aLabelsTitleIsReadInParts() {
        assertEquals(listOf("Fake Song", "Fake Film", "Fake Singer"), LabelTitles.parts("Fake Song | Fake Film |  | Fake Singer "))
        assertEquals(listOf("Fake Song", "Fake Film", "Fake Singer"), LabelTitles.parts("Fake Song | Fake Film| Fake Singer"))
        assertEquals(listOf("Fake Song|Fake Film"), LabelTitles.parts("Fake Song|Fake Film"))
        assertEquals(emptyList<String>(), LabelTitles.parts(" | "))
        assertEquals(false, LabelTitles.isMultiPart("Fake Song | Fake Singer"))
        assertEquals(true, LabelTitles.isMultiPart("Fake Song | Fake Film| Fake Singer"))
    }

    @Test
    fun anInitialedReleaseIsTriedOnlyForTheArtistAndWithoutAnotherTake() {
        val artist = "Cloud Harbor"
        assertEquals("W X T", LabelTitles.initials("Cloud Harbor - Winter × Tide (Night Drive)", artist))
        // A rare letter takes two characters.
        assertEquals("𠮷 X Q", LabelTitles.initials("Cloud Harbor - 𠮷野家 x queen", artist))
        assertNull(LabelTitles.initials("Winter X Tide", artist))
        assertNull(LabelTitles.initials("Cloud Harbor - Winter X Tide", "A Different Band"))
        assertNull(LabelTitles.initials("? - Winter X Tide", "?"))
        assertNull(LabelTitles.initials("Cloud Harbor - Winter Tide", artist))
        assertNull(LabelTitles.initials("Cloud Harbor - Winter X Tide (Club Remix)", artist))
    }

    @Test
    fun onlyAWholeVideoNoteAtTheEndOfTheTitleIsRemoved() {
        assertEquals("Fake Song", LabelTitles.withoutVideoNote("Fake Song  (VIDEO LYRIC) "))
        assertEquals("Fake Song (Lyric Video) Again", LabelTitles.withoutVideoNote("Fake Song (Lyric Video) Again"))
        assertEquals("Fake Song(Official Video)", LabelTitles.withoutVideoNote("Fake Song(Official Video)"))
        assertEquals("Fake Song (Remix)", LabelTitles.withoutVideoNote("Fake Song (Remix)"))
        // A title that is only the note, after a space, leaves nothing.
        assertEquals("", LabelTitles.withoutVideoNote(" (Lyric Video)"))
    }

    @Test
    fun aVideoFileNamesTheArtistAndSongOnlyWhenBothHaveLettersOrDigits() {
        assertEquals("Cloud Harbor" to "Silver Kite", LabelTitles.videoFileNames("Cloud Harbor - Silver Kite (Lyric Video)"))
        assertEquals("4 Seasons" to "1999", LabelTitles.videoFileNames("4 Seasons - 1999 (Official Video)"))
        assertNull(LabelTitles.videoFileNames("!! - Silver Kite (Lyric Video)"))
        assertNull(LabelTitles.videoFileNames("Cloud Harbor - ?! (Lyric Video)"))
        assertNull(LabelTitles.videoFileNames("Cloud Harbor - Silver Kite"))
    }

    @Test
    fun aOneLetterArtistBeforeTheDashCanHaveAnInitialedRelease() {
        assertEquals("W X T", LabelTitles.initials("A - Winter X Tide", "A"))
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

    /** Each request's host, from all services. */
    private val hosts = mutableListOf<String>()

    /**
     * YouTube Music has [words] for each song and artist it knows, LRCLIB and the rest nothing, and the store [artists]
     * under [label]. A song by [stalled] is never matched: its lookup goes on until it's stopped. The whole lookup gets
     * [totalMs], and runs on [dispatcher], with requests answered at once on it, when one is given.
     */
    private fun finder(
        words: Map<Pair<String, String>, List<Pair<String, Long>>>,
        artists: String = """{"results":[]}""",
        stalled: String? = null,
        totalMs: Long = LyricsFinder.TOTAL_TIMEOUT_MS,
        dispatcher: CoroutineDispatcher? = null
    ): LyricsFinder {
        fake.handler = { request ->
            val url = request.url
            synchronized(hosts) { hosts += url.host }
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
        val song: suspend (MusicMetadata) -> String? = { song ->
            synchronized(asked) { asked += song.title to song.artist }
            if (song.artist == stalled) awaitCancellation()
            words.keys.indexOf(song.title to song.artist).takeIf { it >= 0 }?.toString()
        }
        return if (dispatcher == null) {
            LyricsFinder(fake.client(), "test", busyPauseMs = 0, youTubeMusicSong = song, totalTimeoutMs = totalMs)
        } else {
            LyricsFinder(fake.inlineClient(), "test", dispatcher, busyPauseMs = 0, youTubeMusicSong = song, matching = dispatcher, totalTimeoutMs = totalMs)
        }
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
    fun anOrdinaryTitleAndOneArtistDoNotNameAnotherSong() {
        val finder = finder(mapOf(("Home" to "Fake Band") to sung, ("Stacks" to "Fake Band") to sung))
        for (title in listOf("Home Video", "Re: Stacks", "Home Lyrical")) {
            asked.clear()
            assertNull(title, finder.wordsOf("$title | Fake Band", "Fake Channel"))
            assertEquals(listOf("$title | Fake Band" to "Fake Channel"), asked.distinct())
        }
    }

    @Test
    fun aLabelsFourthCreditCanNameTheSinger() {
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung))
        val credits = " | Fake Film | First Actor | Second Actor | Fake Singer | Fake Channel"
        for (first in listOf("Full Video: Fake Song", "Fake Song 8K Video")) {
            asked.clear()
            assertEquals("First fake line\nSecond fake line", finder.wordsOf(first + credits, "Fake Label"))
            assertEquals(listOf("Fake Label", "Fake Film", "First Actor", "Second Actor", "Fake Singer"),
                asked.filter { it.first == "Fake Song" }.map { it.second })
        }
    }

    @Test
    fun aFourthCreditCanNameTheSingerThroughTheFilmAlbum() {
        fun row(title: String, artist: String, id: String): String {
            fun column(text: String) = """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$text"}]}}}"""
            val details = "$artist • Copper Sky • 3:40"
            return """{"musicResponsiveListItemRenderer":{"flexColumns":[${column(title)},${column(details)}],"playlistItemData":{"videoId":"$id"}}}"""
        }
        val client = fake.inlineClient()
        val matcher = ExactMatcher(client, country = "US")
        val finder = LyricsFinder(client, "test", busyPauseMs = 0, youTubeMusicSong = { song ->
            matcher.find(MusicService.YOUTUBE_MUSIC, song)?.substringAfter("watch?v=")
        })
        fun words(video: MusicMetadata, artists: String, rows: List<String>): Lyrics {
            fake.handler = { request ->
                val url = request.url
                val answer = when {
                    url.host == "lrclib.net" -> "[]"
                    url.host == "music.163.com" -> """{"result":{"songs":[]}}"""
                    url.host == "itunes.apple.com" && url.queryParameter("entity") == "song" && url.queryParameter("term") == "Silver Kite Mira Vale" ->
                        """{"results":[{"trackId":7,"trackName":"Silver Kite","artistName":"$artists","collectionName":"Copper Sky","trackTimeMillis":220000}]}"""
                    url.encodedPath == "/youtubei/v1/search" && sent(request).optString("params") == YouTubeMusicApi.SONGS ->
                        """{"contents":[${rows.joinToString(",")}]}"""
                    url.encodedPath == "/youtubei/v1/next" -> """{"browseId":"MPLYt_${sent(request).getString("videoId")}"}"""
                    url.encodedPath == "/youtubei/v1/browse" ->
                        page(if (sent(request).getString("browseId") == "MPLYt_film") sung else listOf("Wrong recording" to 0L))
                    else -> """{"results":[]}"""
                }
                FakeSpotify.html(request, answer)
            }
            return runBlocking { finder.lyricsOf(video) }
        }
        // Only the film album credits the fourth name on the upload together with the singer on YouTube Music.
        val others = listOf(row("Silver Kite", "Lake Choir", "other"), row("Silver Kite (Remix)", "Cloud Harbor", "remix"))
        val songs = others + row("Silver Kite", "Cloud Harbor", "film")
        val both = "Mira Vale & Cloud Harbor"
        val credits = " | Copper Sky | First Actor | Second Actor | Mira Vale | Director"
        for (first in listOf("Full Video: Silver Kite", "Silver Kite 8K Video")) {
            val video = checkNotNull(MetadataParsers.youtubeVideo(first + credits, "Fake Label"))
            assertEquals(first, Lyrics.None, words(video, "Mira Vale", songs))
            assertEquals(first, Lyrics.None, words(video, both, others))
            val found = words(video, both, songs) as? Lyrics.Found
            assertEquals(first, sung, found?.lines?.map { it.text to it.timeMs })
        }
    }

    @Test
    fun aVideosQualityComesAfterTheUploadWords() {
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung))
        val title = "Fake Song Full Video Song 4k 60fps | Fake Film | First Actor | Second Actor | Fake Singer"
        val video = checkNotNull(MetadataParsers.youtubeVideo(title, "Fake Channel"))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf(video.title, video.artist))
    }

    @Test
    fun aVideosQualityIsNotAnUploadByItself() {
        for (quality in listOf("4K", "8k", "HD", "60FPS", "4k 60fps")) {
            assertEquals("Fake Song", LabelTitles.song("Fake Song Full Video Song $quality"))
            assertNull(LabelTitles.song("Fake Song $quality"))
            assertNull(LabelTitles.song("Full Video Song $quality"))
        }
        assertNull(LabelTitles.song("Fake Song Full Video Song 4k Remix"))
        assertNull(LabelTitles.song("Fake Song Full Video Song 4k60"))
        assertEquals("Fake Song 4K", LabelTitles.song("Fake Song 4K Full Video"))
        assertEquals("Fake Song 4K", LabelTitles.song("Fake Film: Fake Song 4K"))
    }

    @Test
    fun aTwoPartTitleNeedsAMultiWordUploadPhraseWhileAMultiPartLabelCanCutShorterShapes() {
        assertNull(LabelTitles.song(listOf("Fake Song Full Song")))
        assertNull(LabelTitles.song(listOf("Home Video", "Fake Band")))
        assertNull(LabelTitles.song(listOf("Re: Stacks", "Fake Band")))
        assertNull(LabelTitles.song(listOf("Fake Song - Fake Film", "Fake Band")))
        assertEquals("Fake Song", LabelTitles.song(listOf("Fake Song Full Song", "Fake Band")))
        assertEquals("Fake Song", LabelTitles.song(listOf("Fake Song Video", "Fake Film", "Fake Singer")))
        assertEquals("Fake Song", LabelTitles.song(listOf("Full Video: Fake Song", "Fake Film", "Fake Singer")))
        assertEquals("Fake Song", LabelTitles.song(listOf("Fake Song - Fake Film", "Fake Actor", "Fake Singer")))
        assertEquals("Fake Song", LabelTitles.song(listOf("Fake Song  - Fake Film", "Fake Actor", "Fake Singer")))
        assertEquals("Fake Song", LabelTitles.song(listOf("Fake Song – Fake Film", "Fake Actor", "Fake Singer")))
        assertEquals("Fake Song", LabelTitles.song(listOf("Fake Song — Fake Film", "Fake Actor", "Fake Singer")))
        assertEquals("Fake Song", LabelTitles.song(listOf("Fake Song - First – Second", "Fake Actor", "Fake Singer")))
        assertEquals("Go", LabelTitles.song(listOf("Go - Fake Film", "Fake Actor", "Fake Singer")))
        assertEquals("Fake Song (Live (2023)", LabelTitles.song(listOf("Fake Song (Live (2023) - Fake Film", "Fake Actor", "Fake Singer")))
        assertEquals("Fake Song (Live - 2023)", LabelTitles.song(listOf("Fake Song (Live - 2023) - Fake Film", "Fake Actor", "Fake Singer")))
        assertNull(LabelTitles.song(listOf(" - Fake Film", "Fake Actor", "Fake Singer")))
        assertNull(LabelTitles.song(listOf("Fake Song (Live - 2023)", "Fake Film", "Fake Singer")))
        assertNull(LabelTitles.song(listOf("Fake Song (Live - )", "Fake Film", "Fake Singer")))
        assertNull(LabelTitles.song(listOf("Fake Song", "Fake Film", "Fake Singer")))
    }

    @Test
    fun anArtistsOwnMultiPartUploadStillSplitsAtItsDash() {
        for (channel in listOf("Fake Band", "Fake BandVEVO")) {
            val video = checkNotNull(MetadataParsers.youtubeVideo("Fake Band - Fake Song | Live Session | Fake Venue", channel))
            assertEquals("Fake Song | Live Session | Fake Venue", video.title)
            assertEquals("Fake Band", video.artist)
        }
    }

    @Test
    fun aLabelsSongBeforeItsFilmsDashHasTheNamedSingersWords() {
        val singers = "Fake Composer, Fake Singer, Fake Writer"
        val finder = finder(mapOf(("Fake Song" to singers) to sung))
        val title = "Fake Song - Fake Film | First Actor, Second Actor| $singers"
        val video = checkNotNull(MetadataParsers.youtubeVideo(title, "Fake Channel"))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf(video.title, video.artist))
    }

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
        // Report 137's: no singer named anywhere and no soundtrack entry to confirm one.
        assertEquals(Lyrics.None, runBlocking { finder.lyricsOf(MusicMetadata(title, "Fake Channel")) })
    }

    private val upload = "Copper Kite Song With Hindi Lyrics | Blue Hill | First Actor, Second Actor | Sky Label"
    private val soundtrack = """{"trackName":"Copper Kite","artistName":"Mira Vale","collectionName":"Blue Hill (Original Motion Picture Soundtrack)","trackId":1,"trackTimeMillis":210000}"""

    private fun channelWords(
        title: String = upload, channel: String = "Sky Label", track: String = soundtrack, length: String = "3:30",
        videoTitle: String = "Copper Kite", videoArtist: String = "Mira Vale"
    ): String? {
        val finder = finder(mapOf(("Copper Kite" to "Mira Vale") to sung))
        val other = fake.handler
        fake.handler = { request ->
            when {
                request.url.queryParameter("term") == "Copper Kite Blue Hill" -> FakeSpotify.html(request, """{"results":[$track]}""")
                request.url.encodedPath == "/youtubei/v1/next" -> FakeSpotify.html(request,
                    """{"browseId":"MPLYt_0","playlistPanelVideoRenderer":{"videoId":"0","title":{"runs":[{"text":"$videoTitle"}]},
                        "longBylineText":{"runs":[{"text":"$videoArtist"}]},"musicVideoType":"MUSIC_VIDEO_TYPE_ATV","lengthText":{"runs":[{"text":"$length"}]}}}""")
                else -> other(request)
            }
        }
        return finder.wordsOf(title, channel)
    }

    @Test
    fun aChannelCanNameASongOnItsFilmsSoundtrack() {
        assertEquals("First fake line\nSecond fake line", channelWords())
        assertEquals("Mira Vale", asked.last().second)
        for (suffix in listOf(" - EP", " - Single")) {
            assertEquals("First fake line\nSecond fake line", channelWords(track = soundtrack.replace("Soundtrack)", "Soundtrack)$suffix")))
        }
        for (track in listOf(
            "", soundtrack.replace("Blue Hill", "Silver Hill"), soundtrack.replace("Copper Kite", "Copper Kite (Live)"),
            "$soundtrack,${soundtrack.replace("Mira Vale", "Lake Choir")}", soundtrack.replace("Mira Vale", "Lake Choir")
        )) assertNull(channelWords(track = track))
        assertNull(channelWords(length = "4:01"))
        assertNull(channelWords(length = ""))
    }

    @Test
    fun theVideoMustConfirmTheSoundtrackCreditEvenAtTheSameLength() {
        assertNull(channelWords(videoTitle = "Copper Kite (Live)"))
        assertNull(channelWords(videoArtist = "Lake Choir"))
        assertNull(channelWords(videoTitle = ""))
    }

    @Test
    fun anOrdinaryCreditCannotBeReplacedWithASoundtrackArtist() {
        assertEquals("First fake line\nSecond fake line", channelWords(title = upload.replace("Song With Hindi Lyrics", "song with hindi lyrics")))
        assertNull(channelWords(channel = "First Actor"))
        assertNull(channelWords(title = upload.replace(", Second Actor", "")))
        assertNull(channelWords(title = upload.replace(" Song With Hindi Lyrics", "")))
        assertNull(channelWords(title = upload.replace("Song With Hindi Lyrics", "Full Video")))
        assertNull(channelWords(title = upload.replace("Song With Hindi Lyrics", "With Hindi Lyrics")))
        assertNull(channelWords(title = upload.replace("Song With Hindi Lyrics", "Song With Hindi Lyrics 4K")))
        assertNull(channelWords(title = upload.replace("Song With Hindi Lyrics", "Song With 2 Lyrics")))
        assertEquals(1, asked.count { it.second == "Mira Vale" })
    }

    @Test
    fun aLineSungByTheNamedArtistsCanIdentifyTheirYouTubeMusicLyrics() {
        val line = "Amber windows shimmer"
        val title = "Summer Pines (From Blue Hill - A New Dawn) Extended"
        val artist = "Mira Vale & Lake Choir"
        val words = mapOf((title to artist) to listOf("Falling stars" to 5_000L, line to 11_000L))
        val finder = finder(words)
        assertEquals("Falling stars\n$line", finder.wordsOf(line, "$title - $artist"))
        assertNull(finder.wordsOf("Amber windows shiver", "$title - $artist"))
        assertNull(finder.wordsOf(line, "$title – Topic"))
        assertTrue(asked.none { it.second == "Topic" })
    }

    @Test
    fun theSingerThePlayerNamesWinsOverTheTitlesFilm() {
        // A film's name may be credited with another take: the player's artist, named nowhere in the title, goes first.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung, ("Fake Song" to "Fake Film") to listOf("Another fake song" to 9_000L)))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Song Full Song | Fake Film | Fake Actor", "Fake Singer"))
        assertTrue(("Fake Song" to "Fake Film") !in asked)
    }

    @Test
    fun aSingerTheTitleNamesLastStillGoesFirst() {
        // The singer's own channel names the singer last, after the film, whose name may be credited with another take.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung, ("Fake Song" to "Fake Film") to listOf("Another fake song" to 9_000L)))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Song Full Video | Fake Film | Fake Singer", "Fake Singer"))
        assertEquals(listOf("Fake Singer"), asked.filter { it.first == "Fake Song" }.map { it.second })
    }

    @Test
    fun aChannelTheTitleNamesIsAskedFirstThenTheOtherParts() {
        // The player's artist is the channel the title names, which has no take of its own: it costs one lookup, and
        // three other parts are still asked, the singer after it among them.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Song Full Song | Fake Film | Fake Channel | Fake Actor | Fake Singer", "Fake Channel"))
        assertEquals(listOf("Fake Channel", "Fake Film", "Fake Actor", "Fake Singer"), asked.filter { it.first == "Fake Song" }.map { it.second })
    }

    @Test
    fun aPartThatHoldsMoreThanThePlayersArtistIsStillAsked() {
        // The singer's own channel is the singer's name and more: the title's singer is another name, still asked.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Song Full Video | Fake Film | Fake Singer", "Fake Singer Official"))
        assertEquals(listOf("Fake Singer Official", "Fake Film", "Fake Singer"), asked.filter { it.first == "Fake Song" }.map { it.second })
    }

    @Test
    fun aPartWithThePlayersArtistAmongSeveralIsStillAsked() {
        // The player names one singer, the title two: the two are credited together, so the part is asked as it is.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer, Other Singer") to sung))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Song Full Song | Fake Film | Fake Singer, Other Singer", "Fake Singer"))
        assertEquals(listOf("Fake Singer", "Fake Film", "Fake Singer, Other Singer"), asked.filter { it.first == "Fake Song" }.map { it.second })
    }

    @Test
    fun aPartWithTheSingerAndAFeaturedNameIsStillAsked() {
        // The title credits the player's singer with another, as a feature: the two are credited together, so it's asked.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer (feat. Other Singer)") to sung))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Song Full Song | Fake Film | Fake Singer (feat. Other Singer)", "Fake Singer"))
        assertEquals(listOf("Fake Singer", "Fake Film", "Fake Singer (feat. Other Singer)"), asked.filter { it.first == "Fake Song" }.map { it.second })
    }

    @Test
    fun thePlayersArtistWrittenOtherwiseIsNotAskedTwiceAndANamelessPartNotAtAll() {
        // The title writes the player's singer in capitals and with an accent, and has a part of notes alone.
        val finder = finder(emptyMap())
        assertEquals(null, finder.wordsOf("Fake Song Full Song | ♪ ♪ | FAKE SÍNGER | Fake Film", "Fake Singer"))
        assertEquals(listOf("Fake Singer", "Fake Film"), asked.filter { it.first == "Fake Song" }.map { it.second })
    }

    @Test
    fun aPlayersArtistWithNoNameIsNotAskedAndLeavesEveryPart() {
        // Marks alone name no one: asked under them, another artist's song of that name could be taken.
        val finder = finder(mapOf(("Fake Song" to "Fake Singer") to sung))
        assertEquals("First fake line\nSecond fake line", finder.wordsOf("Fake Song Full Song | Fake Singer | Fake Film", "♪♪"))
        assertEquals(listOf("Fake Singer"), asked.filter { it.first == "Fake Song" }.map { it.second })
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
    fun aLabelSongWithNoWordsIsAskedOfYouTubeMusicAloneByFiveArtistsAtMost() {
        val parts = " | Fake Singer | Fake Film | First Actor | Second Actor | Fake Channel"
        assertEquals(Lyrics.None, runBlocking { finder(emptyMap()).lyricsOf(MusicMetadata("Fake Song Full Song$parts", "Fake-Label")) })
        assertEquals(
            listOf("Fake-Label", "Fake Singer", "Fake Film", "First Actor", "Second Actor"),
            asked.filter { it.first == "Fake Song" }.map { it.second }
        )
        // LRCLIB, the store, NetEase and the rest get the same requests as for a title with nothing to leave out.
        val label = hosts.groupingBy { it }.eachCount()
        hosts.clear()
        assertEquals(Lyrics.None, runBlocking { finder(emptyMap()).lyricsOf(MusicMetadata("Fake Song Fullsong$parts", "Fake-Label")) })
        assertTrue(label.isNotEmpty())
        assertEquals(hosts.groupingBy { it }.eachCount(), label)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLabelSongStillLookedForWhenTimeRunsOutLeavesWhatWasFound() = runTest {
        // The singer's lookup never ends: the whole lookup's time runs out, and "no words" stays, not "unavailable".
        val finder = finder(emptyMap(), stalled = "Fake Singer", totalMs = 3_000, dispatcher = StandardTestDispatcher(testScheduler))
        assertEquals(Lyrics.None, finder.lyricsOf(MusicMetadata("Fake Song Full Song | Fake Singer", "Fake-Label")))
        assertTrue(("Fake Song" to "Fake Singer") in asked)
        assertEquals(3_000L, testScheduler.currentTime)
    }

    /** Each dash is read against all that comes after it, so a title of thousands would take minutes. */
    @Test
    fun aSongIsNamedAfterTwentyDashesAtMost() {
        for ((dashes, isFound) in listOf(0 to true, 19 to true, 20 to false)) {
            val song = "Song (${" - ".repeat(dashes)})"
            assertEquals("$dashes", song.takeIf { isFound }, LabelTitles.song(LabelTitles.parts("$song - Film | Singer | Label")))
        }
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

    /** A film's dash is looked for past those inside a version's brackets, and past 20 of them the title is no label's. */
    @Test
    fun aFilmsDashIsLookedForPastAVersionsOwn() {
        fun song(dashes: Int) = LabelTitles.song(listOf("Song (Remix${" - a".repeat(dashes)}) - Film", "Singer", "Label"))
        assertEquals("Song (Remix${" - a".repeat(19)})", song(19))
        assertNull(song(20))
        assertNull(song(21))
    }
}
