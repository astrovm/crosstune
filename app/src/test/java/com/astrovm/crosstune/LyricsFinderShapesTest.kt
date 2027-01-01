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

    private val line = "Copper lanterns drift"
    private val credit = MusicMetadata("Paper Meadow (From Blue Hill - A New Dawn) Extended", "Mira Vale, North Quay & Star Loom")
    private val caption = MusicMetadata(line, "${credit.title} - ${credit.artist}")

    private fun sheet(song: MusicMetadata, words: String, seconds: Int = 210) =
        """{"trackName":"${song.title}","artistName":"${song.artist}","duration":$seconds,"plainLyrics":${quote(words)}}"""

    @Test
    fun theWholeLineInThePlayerConfirmsTheSongInTheCredit() {
        val verse = "Along the glass tide\n$line\nBeyond the orchard"
        route(lrclib = "[${sheet(credit, verse)}]")
        for (title in listOf(line, "Along the glass tide")) {
            val played = checkNotNull(MetadataParsers.sessionSong(title, caption.artist))
            assertEquals(verse, words(lookUp(played)))
        }
    }

    @Test
    fun aShortPhraseOrOnlyPartOfALineIsInsufficient() {
        for (short in listOf("One red sky", "Silver meadows", credit.artist, credit.title.lowercase())) {
            route()
            val other = fake.handler
            fake.handler = { request ->
                if (request.url.queryParameter("track_name") == credit.title && request.url.queryParameter("artist_name") == credit.artist) {
                    FakeSpotify.html(request, "[${sheet(credit, "Old verse\n$short")}]")
                } else other(request)
            }
            assertEquals(short, Lyrics.None, lookUp(caption.copy(title = short)))
        }
        // Ten letters are enough, those that take two of Kotlin's characters too.
        for ((exact, isEnough) in listOf("Red sky dawn" to true, "𠮷𠮷𠮷𠮷 𠮷𠮷𠮷 𠮷𠮷𠮷" to true, "𠮷𠮷𠮷 𠮷𠮷𠮷 𠮷𠮷𠮷" to false)) {
            route(lrclib = "[${sheet(credit, exact)}]")
            assertEquals(exact, exact.takeIf { isEnough }, words(lookUp(caption.copy(title = exact))))
        }
        for (verse in listOf("$line tonight", "When $line", "Copper lanterns\ndrift", "Copper lanterns dríft")) {
            route(lrclib = "[${sheet(credit, verse)}]")
            assertEquals(verse, Lyrics.None, lookUp(caption))
        }
    }

    @Test
    fun aLyricLineCannotChangeAValidMatchOrProveAnotherTake() {
        route(lrclib = "[${sheet(credit, line)},${sheet(caption, "Player wins")}]")
        assertEquals("Player wins", words(lookUp(caption)))
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().queryParameter("track_name") == credit.title })
        for (copy in listOf(credit.copy(artist = "North Quay"), credit.copy(title = "${credit.title} (Live)"), credit)) {
            route(lrclib = "[${sheet(copy, line)}]")
            assertEquals(Lyrics.None, lookUp(caption.copy(lengthMs = if (copy == credit) 250_000 else 210_000)))
        }
    }

    @Test
    fun aTimedSheetMustContainTheLineBeingShownToo() {
        for (timed in listOf("Another line", line)) {
            val sheet = sheet(credit, line).dropLast(1) + ""","syncedLyrics":"[00:05.00]Across the trees\n[00:12.00]$timed"}"""
            route(lrclib = "[$sheet]")
            val found = lookUp(caption)
            if (timed == line) assertEquals(line, (found as Lyrics.Found).lines.last().text)
            else assertEquals(Lyrics.None, found)
        }
    }

    @Test
    fun anInstrumentalAlbumCheckComesBeforeAPlayerLine() {
        val player = caption.copy(artist = "Copper Gate - Lake Choir")
        val artist = player.artist
        val track = """{"wrapperType":"track","kind":"song","trackName":"A Different Track","trackId":5,"artistName":"$artist","artistId":51}"""
        val profiles = """{"results":[{"artistName":"$artist","artistId":51,"amgArtistId":9,"primaryGenreName":"New Age"},
            {"artistName":"$artist","artistId":52,"primaryGenreName":"Rock"},{"artistName":"$artist","artistId":53,"primaryGenreName":"Pop"}]}"""
        fun album(id: Int) = """{"wrapperType":"collection","collectionType":"Album","collectionId":$id,"artistId":51,"trackCount":5,"primaryGenreName":"Jazz"}"""
        for (instrumental in listOf(true, false)) {
            val albums = if (instrumental) """{"results":[${album(1)},${album(2)}]}""" else "{}"
            route(lrclib = "[${sheet(MusicMetadata("Copper Gate", "Lake Choir"), line)}]")
            val other = fake.handler
            fake.handler = { request ->
                when (request.url.queryParameter("entity")) {
                    "musicArtist" -> FakeSpotify.html(request, profiles)
                    "album" -> FakeSpotify.html(request, albums)
                    "song" -> FakeSpotify.html(request, """{"results":[$track]}""")
                    else -> other(request)
                }
            }
            val result = lookUp(player)
            if (instrumental) assertEquals(Lyrics.LikelyInstrumental, result) else assertEquals(line, words(result))
        }
    }

    private val master = MusicMetadata("Copper Carousel (2021 Master)", "Lake Choir")
    private val translated = master.copy(artist = "銅色の回転木馬 (2021 Master)")
    private val us = """{"trackName":"${master.title}","artistName":"Lake Choir","trackId":71,"artistId":5,"trackTimeMillis":210000}"""
    private val japan = """{"trackName":"${translated.artist}","artistName":"湖の合唱団","trackId":71,"artistId":5,"trackTimeMillis":210000}"""

    private fun masterWords(
        played: MusicMetadata = translated, search: String = us, home: String = """{"results":[$japan]}""",
        song: MusicMetadata = master, seconds: Int = 210
    ): String? {
        route(lrclib = "[${sheet(song, "A silver pine", seconds)}]")
        val other = fake.handler
        fake.handler = { request ->
            val url = request.url
            when {
                url.queryParameter("term") == played.title && url.queryParameter("country") == "us" && url.queryParameter("entity") == "song" ->
                    FakeSpotify.html(request, """{"results":[$search]}""")
                url.encodedPath == "/lookup" && url.queryParameter("country") == "jp" && url.queryParameter("id") == "71" ->
                    FakeSpotify.html(request, home)
                else -> other(request)
            }
        }
        return words(lookUp(played))
    }

    @Test
    fun oneMasterUnderBothNamesCanSupplyTheMissingSinger() {
        assertEquals("A silver pine", masterWords())
        assertEquals(1, fake.requestedUrls.count { it.toHttpUrl().queryParameter("term") == master.title })
        assertEquals(null, masterWords(seconds = 188))
        assertEquals(null, masterWords(seconds = 0))
        assertEquals(null, masterWords(played = translated.copy(lengthMs = 245_000)))
        assertEquals(null, masterWords(song = master.copy(artist = "North Quay")))
    }

    @Test
    fun bothStoresMustIdentifyTheSameTrackAndArtistWithTheExactTitles() {
        for (bad in listOf(
            "", "$us,$us", us.replace("2021", "1998"), us.replace("71", "0"), us.replace(":5,", ":0,"), us.replace("210000", "0"),
            us.replace("Lake Choir", ""), us.replace("Lake Choir", "Unknown Artist"), us.replace("Lake Choir", "♪")
        )) {
            assertEquals(null, masterWords(search = bad))
        }
        for (bad in listOf(
            "[]", "{}", """{"results":[]}""", """{"results":[$japan,$japan]}""",
            """{"results":[${japan.replace("71", "72")}]}""", """{"results":[${japan.replace(":5,", ":6,")}]}""",
            """{"results":[${japan.replace("2021", "1998")}]}"""
        )) {
            assertEquals(null, masterWords(home = bad))
        }
    }

    @Test
    fun aMasterNeedsBothScriptsAndTheSameYearBeforeAskingForItsOtherTitle() {
        assertEquals(
            "A silver pine",
            masterWords(
                played = MusicMetadata("Copper Carousel (2009 Master)", "銅色の回転木馬 (2009 Master)"),
                search = us.replace("2021", "2009"),
                home = """{"results":[${japan.replace("2021", "2009")}]}""",
                song = master.copy(title = "Copper Carousel (2009 Master)")
            )
        )
        for (played in listOf(
            translated.copy(artist = translated.artist.replace("2021", "2022")),
            translated.copy(artist = "Silver Harbor (2021 Master)"),
            translated.copy(title = "七色の街 (2021 Master)"),
            MusicMetadata("Copper Carousel (2021 Master) Extra", "銅色の回転木馬 (2021 Master) Extra"),
            MusicMetadata("Copper Carousel (12021 Master)", "銅色の回転木馬 (12021 Master)"),
            MusicMetadata("Copper Carousel (20/9 Master)", "銅色の回転木馬 (20/9 Master)"),
            MusicMetadata("Copper Carousel (20:9 Master)", "銅色の回転木馬 (20:9 Master)"),
            MusicMetadata("Copper Carousel (202a Master)", "銅色の回転木馬 (202a Master)")
        )) {
            fake.requestedUrls.clear()
            assertEquals(null, masterWords(played, search = us.replace(master.title, played.title)))
            assertTrue(fake.requestedUrls.none { it.toHttpUrl().encodedPath == "/lookup" })
        }
    }

    private fun timedSheet(song: MusicMetadata, words: String, synced: String, seconds: Int = 210) =
        sheet(song, words, seconds).dropLast(1) + ""","syncedLyrics":${quote(synced)}}"""

    private fun masterWordsFromJapan(
        usSearch: String = """{"trackName":"Copper Carousel Cover","artistName":"Other Band","trackId":99,"artistId":8,"trackTimeMillis":210000}""",
        jpSearch: String = japan,
        usLookup: String = """{"results":[$us]}""",
        jpLookup: String = """{"results":[]}""",
        lrclib: (String?, String?) -> String = { title, artist ->
            if (title == "Copper Carousel" && artist == "Lake Choir") {
                "[${sheet(MusicMetadata("Copper☆Carousel", "Lake Choir"), "A silver pine")}]"
            } else "[]"
        }
    ): Lyrics {
        route()
        val other = fake.handler
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, lrclib(url.queryParameter("track_name"), url.queryParameter("artist_name")))
                url.queryParameter("term") == translated.title && url.queryParameter("country") == "us" && url.queryParameter("entity") == "song" ->
                    FakeSpotify.html(request, """{"results":[$usSearch]}""")
                url.queryParameter("term") == translated.artist && url.queryParameter("country") == "jp" && url.queryParameter("entity") == "song" ->
                    FakeSpotify.html(request, """{"results":[$jpSearch]}""")
                url.encodedPath == "/lookup" && url.queryParameter("country") == "us" && url.queryParameter("id") == "71" ->
                    FakeSpotify.html(request, usLookup)
                url.encodedPath == "/lookup" && url.queryParameter("country") == "jp" ->
                    FakeSpotify.html(request, jpLookup)
                else -> other(request)
            }
        }
        return lookUp(translated)
    }

    @Test
    fun aMasterMissingFromUsSearchCanBeConfirmedFromJapanSearchAndUsLookup() {
        val unrelatedJp = """{"trackName":"別の曲","artistName":"別の歌手","trackId":72,"artistId":6,"trackTimeMillis":210000}"""
        assertEquals("A silver pine", words(masterWordsFromJapan(jpSearch = "$unrelatedJp,$japan")))
        // Even if the US search has an unrelated exact-title match that fails JP lookup, the JP search still confirms the real pair.
        assertEquals(
            "A silver pine",
            words(masterWordsFromJapan(usSearch = us.replace("71", "88"), jpLookup = """{"results":[${japan.replace("71", "88").replace(":5,", ":6,")}]}"""))
        )
        for (bad in listOf("", "$japan,$japan", japan.replace("2021", "1998"), japan.replace("71", "0"), japan.replace(":5,", ":0,"))) {
            assertEquals(null, words(masterWordsFromJapan(jpSearch = bad)))
        }
        for (bad in listOf(
            "[]", "{}", """{"results":[]}""", """{"results":[$us,$us]}""",
            """{"results":[${us.replace("71", "72")}]}""", """{"results":[${us.replace(":5,", ":6,")}]}""",
            """{"results":[${us.replace("2021", "1998")}]}""", """{"results":[${us.replace("210000", "0")}]}""",
            """{"results":[${us.replace("Lake Choir", "")}]}""", """{"results":[${us.replace("Lake Choir", "Unknown Artist")}]}"""
        )) {
            assertEquals(null, words(masterWordsFromJapan(usLookup = bad)))
        }
    }

    @Test
    fun aMasterFallsBackFromExactTitleToBareAndJapaneseCreditsAndPrefersJapaneseAndTimed() {
        // Well-timed words in the song's own script stop early without querying bare or Japanese titles.
        fake.requestedUrls.clear()
        val exactTimed = masterWordsFromJapan { title, artist ->
            if (title == master.title && artist == "Lake Choir") {
                "[${timedSheet(master, "五月雨は緑色\n悲しくさせたよ", lrc)}]"
            } else "[]"
        } as Lyrics.Found
        assertEquals("五月雨は緑色\n悲しくさせたよ", exactTimed.words)
        assertEquals(2, exactTimed.lines.size)
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().queryParameter("track_name") == "Copper Carousel" && it.toHttpUrl().queryParameter("artist_name") == "Lake Choir" })
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().queryParameter("track_name") == "銅色の回転木馬" && it.toHttpUrl().queryParameter("artist_name") == "Lake Choir" })

        // Untimed words under the master title still upgrade to synced words under the bare title.
        val upgraded = masterWordsFromJapan { title, artist ->
            when {
                title == master.title && artist == "Lake Choir" -> "[${sheet(master, "Old plain line")}]"
                title == "Copper Carousel" && artist == "Lake Choir" ->
                    "[${timedSheet(MusicMetadata("Copper Carousel", "Lake Choir"), "Better timed line\nSecond timed line", "[00:05.00]Better timed line\n[00:12.00]Second timed line")}]"
                else -> "[]"
            }
        } as Lyrics.Found
        assertEquals("Better timed line\nSecond timed line", upgraded.words)
        assertEquals(2, upgraded.lines.size)

        // Romaji under the bare Latin title gives way to Japanese words under the bare Japanese title.
        val romajiWords = "kimi wa boku no sora ni\nanata wo matte iru yo"
        val romajiLrc = "[00:05.00]kimi wa boku no sora ni\n[00:12.00]anata wo matte iru yo"
        val ownScript = masterWordsFromJapan { title, artist ->
            when {
                title == "Copper Carousel" && artist == "Lake Choir" ->
                    "[${timedSheet(MusicMetadata("Copper☆Carousel", "Lake Choir"), romajiWords, romajiLrc, 210)}]"
                title == "銅色の回転木馬" && artist == "Lake Choir" ->
                    "[${timedSheet(MusicMetadata("銅色の回転木馬", "Lake Choir"), "五月雨は緑色\n悲しくさせたよ", lrc, 209)}]"
                else -> "[]"
            }
        }
        assertEquals("五月雨は緑色\n悲しくさせたよ", words(ownScript))

        // When only the Japanese store artist has words, that verified artist is tried too.
        val byJapaneseArtist = masterWordsFromJapan { title, artist ->
            if (title == "銅色の回転木馬" && artist == "湖の合唱団") {
                "[${sheet(MusicMetadata("銅色の回転木馬", "湖の合唱団"), "五月雨は緑色")}]"
            } else "[]"
        }
        assertEquals("五月雨は緑色", words(byJapaneseArtist))

        // An invalid Japanese store artist is ignored, and a duplicate artist is not queried twice.
        fake.requestedUrls.clear()
        assertEquals(
            null,
            words(masterWordsFromJapan(jpSearch = japan.replace("湖の合唱団", "Unknown Artist")) { title, artist ->
                if (title == "銅色の回転木馬" && artist == "Unknown Artist") {
                    "[${sheet(MusicMetadata("銅色の回転木馬", "Unknown Artist"), "Wrong words")}]"
                } else "[]"
            })
        )
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().queryParameter("artist_name") == "Unknown Artist" })

        fake.requestedUrls.clear()
        assertEquals(null, words(masterWordsFromJapan(jpSearch = japan.replace("湖の合唱団", "")) { _, _ -> "[]" }))
        assertEquals(
            1,
            fake.requestedUrls.count {
                it.toHttpUrl().queryParameter("track_name") == "銅色の回転木馬" && it.toHttpUrl().queryParameter("artist_name") == "Lake Choir"
            }
        )

        fake.requestedUrls.clear()
        assertEquals(null, words(masterWordsFromJapan(jpSearch = japan.replace("湖の合唱団", "Lake Choir")) { _, _ -> "[]" }))
        assertEquals(
            1,
            fake.requestedUrls.count {
                it.toHttpUrl().queryParameter("track_name") == "銅色の回転木馬" && it.toHttpUrl().queryParameter("artist_name") == "Lake Choir"
            }
        )
    }

    @Test
    fun aSoundtrackCanMatchAWholeWordPrefixOfAnUploadTitle() {
        fun soundtrackWords(
            uploadSong: String,
            tracks: String,
            lrclibSong: MusicMetadata = MusicMetadata("Copper Kite", "Mira Vale"),
            seconds: Int = 302
        ): String? {
            val title = "$uploadSong Song With Telugu Lyrics | Blue Hill | First Actor, Second Actor | Sky Label"
            route(lrclib = "[${sheet(lrclibSong, "First fake line\nSecond fake line", seconds)}]")
            val other = fake.handler
            fake.handler = { request ->
                val url = request.url
                if (url.queryParameter("term") == "$uploadSong Blue Hill" && url.queryParameter("entity") == "song") {
                    FakeSpotify.html(request, """{"results":[$tracks]}""")
                } else other(request)
            }
            return words(lookUp(MusicMetadata(title, "Sky Label")))
        }
        fun ost(name: String, artist: String = "Mira Vale", album: String = "Blue Hill (Original Motion Picture Soundtrack)", ms: Int = 302480) =
            """{"trackName":"$name","artistName":"$artist","collectionName":"$album","trackId":11,"trackTimeMillis":$ms}"""

        val unrelated = ost("Other Track", artist = "Lake Choir")
        assertEquals("First fake line\nSecond fake line", soundtrackWords("Copper Kite Silver Moon", "${ost("Copper Kite")},$unrelated"))
        assertEquals("First fake line\nSecond fake line", soundtrackWords("copper kite silver moon", ost("Copper Kite")))
        // Boundary: one word needs at least six letters; two words can be shorter.
        assertEquals("First fake line\nSecond fake line", soundtrackWords("Silver Dawn", ost("Silver"), MusicMetadata("Silver", "Mira Vale")))
        assertEquals(null, soundtrackWords("Amber Dawn", ost("Amber"), MusicMetadata("Amber", "Mira Vale")))
        assertEquals("First fake line\nSecond fake line", soundtrackWords("Oh My Dawn", ost("Oh My"), MusicMetadata("Oh My", "Mira Vale")))
        // A prefix must end on a word boundary, count only letter words, and cannot drop a version or alternate-track suffix.
        assertEquals(null, soundtrackWords("A - Dawn", ost("A -"), MusicMetadata("A -", "Mira Vale")))
        assertEquals(null, soundtrackWords("Silverlight Dawn", ost("Silver"), MusicMetadata("Silver", "Mira Vale")))
        assertEquals(null, soundtrackWords("Copper Kite (Live)", ost("Copper Kite")))
        assertEquals(null, soundtrackWords("Live Forever (Live)", ost("Live Forever"), MusicMetadata("Live Forever", "Mira Vale")))
        assertEquals(null, soundtrackWords("Copper Kite (Reprise)", ost("Copper Kite")))
        assertEquals(null, soundtrackWords("Copper Kite (Female Version)", ost("Copper Kite")))
        assertEquals(null, soundtrackWords("Copper Kite Part 2", ost("Copper Kite")))
        // Exact match wins over a prefix; ambiguous exact or ambiguous prefix matches are rejected.
        val exactTrack = ost("Copper Kite Silver Moon", artist = "North Quay")
        assertEquals(
            "First fake line\nSecond fake line",
            soundtrackWords("Copper Kite Silver Moon", "${ost("Copper Kite")},$exactTrack", MusicMetadata("Copper Kite Silver Moon", "North Quay"))
        )
        assertEquals(
            null,
            soundtrackWords("Copper Kite Silver Moon", "${ost("Copper Kite")},$exactTrack,${ost("Copper Kite Silver Moon", artist = "Lake Choir")}")
        )
        assertEquals(null, soundtrackWords("Copper Kite Silver Moon", "${ost("Copper Kite")},${ost("Copper Kite Silver")}"))
        assertEquals(null, soundtrackWords("Copper Kite Silver Moon", ost("Copper Kite", album = "Silver Hill (Original Motion Picture Soundtrack)")))
        assertEquals(null, soundtrackWords("Copper Kite Silver Moon", ost("Copper Kite", ms = 0)))
        assertEquals(null, soundtrackWords("Copper Kite Silver Moon", ost("Copper Kite", artist = "Unknown Artist")))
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
            """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[{"lyricLine":"♪"},{"lyricLine":"♫ Music ♫"},{"lyricLine":" "},3]}}}}}}}}}"""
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
        route(next = next, browse = page("""{"lyricLine":"Late","cueRange":{"startTimeMilliseconds":"9000"}},{"lyricLine":"♫ Music ♫","cueRange":{"startTimeMilliseconds":"500"}},{"lyricLine":"Early","cueRange":{"startTimeMilliseconds":"1000"}}"""))
        val timed = lookUp(finder = finder) as Lyrics.Found
        assertEquals("Late\nEarly", timed.words)
        assertEquals(listOf("Early", "Late"), timed.lines.map { it.text })
    }
}
