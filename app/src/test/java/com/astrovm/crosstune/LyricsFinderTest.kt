package com.astrovm.crosstune

import com.astrovm.crosstune.LyricsFinder.Lyrics
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Runs under Robolectric for the real org.json implementation. */
@RunWith(RobolectricTestRunner::class)
class LyricsFinderTest {

    private val fake = FakeSpotify()

    private fun respond(json: String) {
        fake.handler = { request: Request -> FakeSpotify.html(request, json) }
    }

    private fun answer(title: String, artist: String, lyrics: String, synced: String = "") =
        """{"trackName":${quote(title)},"artistName":${quote(artist)},"plainLyrics":${quote(lyrics)},"syncedLyrics":${quote(synced)}}"""

    private fun quote(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private fun finder() = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0)

    @Test
    fun wordsWithNowhereToBeKeptHadNoAccentsToGain() {
        assertNull(runBlocking { finder().beforeAccents(MusicMetadata("Song", "Band"), listOf(LyricLine(1_000, "Hello"))) })
    }

    private fun found(song: MusicMetadata) = runBlocking { finder().lyricsOf(song) }

    private fun words(song: MusicMetadata) = (found(song) as? Lyrics.Found)?.words

    @Test
    fun guestCreditDoesNotGiveAnotherBandsLyrics() {
        respond("[${answer("Song", "Lantern Band", "Wrong words")}]")
        assertNull(words(MusicMetadata("Song", "Corvo feat. Lantern")))
    }

    @Test
    fun lyricsSavedForABlankPlayerIdOnMainAreFoundWithOrWithoutALink() {
        val file = File.createTempFile("lyrics-blank-id", ".json").apply { delete(); deleteOnExit() }
        val cache = LookupCache(file, Dispatchers.Unconfined)
        for (id in listOf("", "  ")) {
            val mainKey = "${LyricsFinder.CACHE_VERSION}\u0000song\u0000band\u0000$id"
            runBlocking { cache.put(mainKey, """{"words":"Saved sheet","lines":[],"provisional":false}""") }
        }
        runBlocking { cache.save() }
        val finder = LyricsFinder(fake.client(), "test", cache = LookupCache(file, Dispatchers.Unconfined), busyPauseMs = 0)
        for (id in listOf("", "  ")) {
            for (url in listOf(null, "https://music.youtube.com/watch?v=abcdefghijk")) {
                val result = runBlocking { finder.firstLook(MusicMetadata("Song", "Band", recordingId = id, url = url)) }
                assertEquals("Saved sheet", (result.lyrics as Lyrics.Found).words)
                assertTrue(result.final)
                assertFalse(result.fallback)
            }
        }
        file.delete()
    }

    @Test
    fun duplicatedCopiesCannotOutvoteTheCurrentTimings() {
        val copy = lasting(answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = romaji), 309.0)
        remixTimedEarly(copy, copy, copy, storeSeconds = 318.483)
        assertEquals(SyncedLyrics.parse(early), (found(remix) as Lyrics.Found).lines)
    }

    @Test
    fun aSongLrclibSaysIsInstrumentalHasNoWordsUnlessACopyDoes() {
        val instrumental = """{"trackName":"Song","artistName":"Band","instrumental":true,"plainLyrics":null,"syncedLyrics":null}"""
        respond("[$instrumental]")
        assertEquals(Lyrics.Instrumental, found(song))
        // A copy with words is the song sung, so its words are taken.
        respond("[$instrumental,${answer("Song", "Band", "Sung after all")}]")
        assertEquals("Sung after all", words(song))
        // Another song's being instrumental says nothing of this one.
        respond("""[{"trackName":"Other","artistName":"Band","instrumental":true}]""")
        assertEquals(Lyrics.None, found(song))
    }

    /** LRCLIB's copy of [title] by [artist] marked instrumental, as it keeps one, with no words. */
    private fun instrumentalCopy(title: String = "Song", artist: String = "Band") =
        """{"trackName":${quote(title)},"artistName":${quote(artist)},"instrumental":true,"plainLyrics":null,"syncedLyrics":null}"""

    /** The words [answer] finds that LRCLIB's marks or the title say no one sings; null when it finds none so marked. */
    private fun heldBack(answer: Lyrics) = (answer as? Lyrics.Found)?.takeIf { it.markedInstrumental }?.words

    @Test
    fun aRecordingMostOfLrclibsCopiesMarkInstrumentalHoldsBackItsWords() {
        // Issue #861: some copies of an instrumental recording hold the song's words, sent for its name. The marks
        // can be wrong too, so the words are found, marked so, for a voice heard to settle it.
        respond("[${instrumentalCopy()},${instrumentalCopy()},${answer("Song", "Band", "Sung after all")}]")
        assertEquals("Sung after all", heldBack(found(song)))
        // Kept as found, so they're there offline, and still marked, so a voice is listened for again.
        val file = File.createTempFile("lyrics-marked", ".json").apply { delete(); deleteOnExit() }
        val kept = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        repeat(2) { assertEquals("Sung after all", heldBack(runBlocking { kept.lyricsOf(song) })) }
        file.delete()
        // Half of them is no more than a copy with words, as above.
        respond("[${instrumentalCopy()},${instrumentalCopy()},${answer("Song", "Band", "Sung after all")},${answer("Song", "Band", "Sung after all")}]")
        val half = found(song)
        assertEquals("Sung after all", (half as? Lyrics.Found)?.words)
        assertNull(heldBack(half))
    }

    @Test
    fun copiesAsLongAsTheRecordingPlayingAreItsOwn() {
        // Two marked copies as long as the song playing, the one three seconds off too, outnumber the one with words.
        val sung = lasting(answer("Song Title", "Band Name", "Words sung by the band"), 200.0)
        respond("[$sung,${lasting(instrumentalCopy("Song Title", "Band Name"), 200.0)},${lasting(instrumentalCopy("Song Title", "Band Name"), 203.0)}]")
        assertEquals("Words sung by the band", heldBack(found(MusicMetadata("Song Title", "Band Name", lengthMs = 200_000))))
    }

    @Test
    fun anotherRecordingsMarksSayNothingOfThisOne() {
        val sung = answer("Song Title", "Band Name", "Words sung by the band")
        // Copies tagged as instrumentals of the song are other recordings of it, here the only ones marked.
        respond("[$sung,${instrumentalCopy("Song Title (Inst.)", "Band Name")},${instrumentalCopy("Song Title (Instrumental)", "Band Name")}]")
        for (title in listOf("Song Title (feat. Guest)", "Song Title - 2011 Remaster")) assertEquals(title, "Words sung by the band", words(MusicMetadata(title, "Band Name")))
        // So are a tribute's and a lullaby record's, whose credits only hold the band's name.
        respond("[$sung,${instrumentalCopy("Song Title", "Band Name Piano Tribute")},${instrumentalCopy("Song Title", "Lullaby Renditions of Band Name")}]")
        assertEquals("Words sung by the band", words(MusicMetadata("Song Title", "Band Name")))
        // And a shorter take's, when the lengths say so.
        val short = lasting(instrumentalCopy("Song Title", "Band Name"), 95.0)
        respond("[${lasting(sung, 200.0)},$short,$short]")
        assertEquals("Words sung by the band", words(MusicMetadata("Song Title", "Band Name", lengthMs = 200_000)))
        // Not knowing how long the song playing is, they can't be told apart.
        assertEquals("Words sung by the band", heldBack(found(MusicMetadata("Song Title", "Band Name"))))
    }

    /** [answer] on the album [name], as LRCLIB says. */
    private fun onAlbum(answer: String, name: String) = answer.dropLast(1) + ""","albumName":${quote(name)}}"""

    @Test
    fun aCopyWhoseAlbumIsNullSaysNothingOfItsAlbum() {
        val sung = onAlbum(lasting(timedOnLrclib, 200.0), "Album")
        val marked = lasting(instrumentalCopy(), 200.0).dropLast(1) + ""","albumName":null}"""
        respond("[$sung,$marked,$marked]")
        assertEquals("First\nSecond", heldBack(found(song.copy(lengthMs = 200_000, album = "Album (Instrumentals)"))))
    }

    @Test
    fun copiesOnAnAlbumOfInstrumentalsAreAnotherRecordings() {
        // An album of instrumentals holds a recording named as the sung one, and as long: its marks say nothing of the song sung.
        val sung = onAlbum(lasting(timedOnLrclib, 200.0), "Album")
        val marked = listOf("Album (Instrumentals)", "Album (Instrumental Version)", "Album - Instrumental").map { onAlbum(lasting(instrumentalCopy(), 200.0), it) }
        for (lengthMs in listOf(200_000L, null)) {
            for (copies in listOf(listOf(sung) + marked.take(2), listOf(sung, sung) + marked)) {
                respond(copies.joinToString(",", "[", "]"))
                val answer = found(song.copy(lengthMs = lengthMs)) as? Lyrics.Found
                assertEquals("$lengthMs ${copies.size}", "First\nSecond", answer?.words)
                assertEquals(false, answer?.markedInstrumental)
            }
        }
        val differentAlbum = song.copy(lengthMs = 200_000, album = "Another Album (Instrumentals)")
        respond((listOf(sung) + marked).joinToString(",", "[", "]"))
        val answer = found(differentAlbum) as? Lyrics.Found
        assertEquals("First\nSecond", answer?.words)
        assertEquals(false, answer?.markedInstrumental)
    }

    @Test
    fun copiesOnAnOrdinaryAlbumStillCountForARecordingWithNoInstrumentalAlbum() {
        // No album of instrumentals is named for the song playing, so an ordinary album's name says nothing against a copy.
        val sung = onAlbum(lasting(timedOnLrclib, 200.0), "Album")
        val marked = onAlbum(lasting(instrumentalCopy(), 200.0), "Another Album")
        respond("[$sung,$marked,$marked]")
        assertEquals("First\nSecond", heldBack(found(song.copy(lengthMs = 200_000))))
        // Unless the recording playing is named as on an album of instrumentals: then only that album's copies are its own.
        assertEquals(null, heldBack(found(song.copy(lengthMs = 200_000, album = "Album (Instrumentals)"))))
    }

    @Test
    fun copiesWithNoAlbumNameStillCountByTheirLengthOnAnAlbumOfInstrumentals() {
        val album = "Album (Instrumentals)"
        val sung = onAlbum(lasting(timedOnLrclib, 200.0), "Album")
        // LRCLIB's instrumental copies often carry no album at all, or write the album's name a little differently.
        val blank = lasting(instrumentalCopy(), 200.0)
        val spelled = onAlbum(lasting(instrumentalCopy(), 200.0), "Album (Instrumental)")
        for (marked in listOf(listOf(blank, blank), listOf(blank, spelled))) {
            respond((listOf(sung) + marked).joinToString(",", "[", "]"))
            assertEquals("First\nSecond", heldBack(found(song.copy(lengthMs = 200_000, album = album))))
        }
        // A blank album is no excuse for another length.
        val longer = lasting(instrumentalCopy(), 320.0)
        respond("[$sung,$longer,$longer]")
        assertEquals(null, heldBack(found(song.copy(lengthMs = 200_000, album = album))))
    }

    @Test
    fun aSingleMarkedCopyOnTheSameInstrumentalAlbumHoldsBackItsWords() {
        val album = "Album (Instrumentals)"
        val sung = onAlbum(lasting(timedOnLrclib, 200.0), "Album")
        val sameAlbum = onAlbum(lasting(instrumentalCopy(), 200.0), album)
        val singular = onAlbum(lasting(instrumentalCopy(), 200.0), "Album (Instrumental)")
        // Issue #1089: one marked copy naming the same instrumental album confirms the recording is instrumental.
        for (copy in listOf(sameAlbum, singular)) {
            respond("[$sung,$copy]")
            assertEquals("First\nSecond", heldBack(found(song.copy(lengthMs = 200_000, album = album))))
        }
        // A sung copy on that same instrumental album ties the vote, so mixed albums stay unmarked.
        val sungOnSameAlbum = onAlbum(lasting(timedOnLrclib, 200.0), album)
        respond("[$sungOnSameAlbum,$sameAlbum]")
        assertEquals(null, heldBack(found(song.copy(lengthMs = 200_000, album = album))))
        // One copy with a blank album does not confirm the instrumental album on its own.
        val blank = lasting(instrumentalCopy(), 200.0)
        respond("[$sung,$blank]")
        assertEquals(null, heldBack(found(song.copy(lengthMs = 200_000, album = album))))
        // Playing the sung album (or with no album) never borrows a mark from an instrumental album.
        respond("[$sung,$sameAlbum]")
        for (playing in listOf(song.copy(lengthMs = 200_000), song.copy(lengthMs = 200_000, album = "Album"))) {
            assertEquals(null, heldBack(found(playing)))
        }
        // A karaoke album stays available to sing along to even with a confirmed single mark.
        val karaoke = "Album (Karaoke Version)"
        respond("[$sung,${onAlbum(lasting(instrumentalCopy(), 200.0), karaoke)}]")
        assertEquals(null, heldBack(found(song.copy(lengthMs = 200_000, album = karaoke))))
    }

    @Test
    fun untimedWordsInAWordlessGenreAreHeldForAVoiceCheck() {
        // Issue #921: untimed words (e.g. YouTube Music or LRCLIB plain) for a recording whose store genre is in
        // WORDLESS_GENRES are held for the voice check, while timed sheets and non-wordless genres show immediately.
        fun stub(
            genre: String?,
            lrclib: String = "[]",
            ytMusic: String? = null,
            storeTitle: String = "Song"
        ) {
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "lrclib.net" -> FakeSpotify.html(request, lrclib)
                    url.host == "itunes.apple.com" && url.encodedPath == "/search" -> {
                        val term = url.queryParameter("term").orEmpty()
                        val body = if (genre != null && storeTitle in term) {
                            """{"results":[{"trackId":7,"trackName":${quote(storeTitle)},"artistName":"Band","primaryGenreName":${quote(genre)},"trackTimeMillis":200000}]}"""
                        } else {
                            """{"results":[]}"""
                        }
                        FakeSpotify.html(request, body)
                    }
                    url.encodedPath == "/youtubei/v1/search" -> FakeSpotify.html(request, """{"videoId":"vid1"}""")
                    url.encodedPath == "/youtubei/v1/next" -> FakeSpotify.html(
                        request,
                        if (ytMusic != null) """{"tabs":[{"browseEndpoint":{"browseId":"MPLYt_words"}}]}""" else "{}"
                    )
                    url.encodedPath == "/youtubei/v1/browse" -> FakeSpotify.html(request, ytMusic ?: "{}")
                    else -> FakeSpotify.html(request, "{}")
                }
            }
        }

        // Reports 139, 140, 148: YouTube Music untimed words on a Jazz (or any WORDLESS_GENRES) recording.
        for (genre in LyricsFinder.WORDLESS_GENRES) {
            stub(genre, ytMusic = youTubeMusicPage("Standard words" to null))
            val answer = runBlocking { withYouTubeMusic().lyricsOf(song) } as Lyrics.Found
            assertEquals(genre, "Standard words", answer.words)
            assertEquals(genre, true, answer.markedInstrumental)
        }

        // Plain untimed LRCLIB words in a wordless genre are also held and kept marked in cache.
        stub("Jazz", lrclib = "[${answer("Song", "Band", "Plain standard words")}]")
        val file = File.createTempFile("lyrics-wordless", ".json").apply { delete(); deleteOnExit() }
        try {
            val cached = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
            repeat(2) {
                val answer = runBlocking { cached.lyricsOf(song) } as Lyrics.Found
                assertEquals("Plain standard words", answer.words)
                assertEquals(true, answer.markedInstrumental)
            }
        } finally {
            file.delete()
        }

        // Normal non-wordless untimed songs are never delayed.
        stub("Pop", lrclib = "[${answer("Song", "Band", "Pop untimed words")}]")
        val pop = found(song) as Lyrics.Found
        assertEquals("Pop untimed words", pop.words)
        assertEquals(false, pop.markedInstrumental)

        // Timed lyrics in a wordless genre are never delayed, even when the store lookup runs first.
        stub("Jazz", ytMusic = youTubeMusicPage("First sung line" to 10_000, "Second sung line" to 20_000))
        val timedJazz = runBlocking { withYouTubeMusic().lyricsOf(song) } as Lyrics.Found
        assertEquals("First sung line\nSecond sung line", timedJazz.words)
        assertEquals(false, timedJazz.markedInstrumental)

        // Sing-along / karaoke tracks in a wordless genre stay unmarked.
        val karaoke = MusicMetadata("Song (Karaoke)", "Band")
        stub("Jazz", lrclib = "[${answer("Song (Karaoke)", "Band", "Sing along words")}]", storeTitle = "Song (Karaoke)")
        val karaokeFound = found(karaoke) as Lyrics.Found
        assertEquals(false, karaokeFound.markedInstrumental)

        // A bare-title store genre does not leak onto a tagged title that is not listed itself.
        val tagged = MusicMetadata("Song (Live)", "Band")
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("track_name") == "Song" ->
                    FakeSpotify.html(request, "[${answer("Song", "Band", "Live untimed words")}]")
                url.host == "itunes.apple.com" && url.queryParameter("term") == "Song Band" ->
                    FakeSpotify.html(request, """{"results":[{"trackId":7,"trackName":"Song","artistName":"Band","primaryGenreName":"Jazz","trackTimeMillis":200000}]}""")
                else -> FakeSpotify.html(request, if (url.host == "lrclib.net") "[]" else """{"results":[]}""")
            }
        }
        val bare = found(tagged) as Lyrics.Found
        assertEquals("Live untimed words", bare.words)
        assertEquals(false, bare.markedInstrumental)
    }

    @Test
    fun offlineTheExactRecordingsWordsKeepTheirMarkOverANewerOtherRecordings() {
        val file = File.createTempFile("lyrics", ".json")
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            val played = song.copy(lengthMs = 200_000, recordingId = "app:instrumental")
            val other = played.copy(lengthMs = 201_000, recordingId = "app:sung")
            fake.handler = { throw IOException("offline") }
            runBlocking {
                cache.put("16\u0000${RecordingKey.of(played)}", """{"words":"Exact words","lines":[],"marked":true}""")
                cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(other)}", """{"words":"Other words","lines":[],"marked":false}""")
                val kept = finder.lyricsOf(played) as Lyrics.Found
                assertEquals("Exact words", kept.words)
                assertEquals(true, kept.markedInstrumental)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun offlineARecordingAsLongLendsItsWordsFirst() {
        val file = File.createTempFile("lyrics", ".json")
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            fake.handler = { throw IOException("offline") }
            suspend fun keep(words: String, lengthMs: Long?, saidMs: Long? = null) {
                val said = saidMs?.let { ""","length":$it""" }.orEmpty()
                cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(song.copy(lengthMs = lengthMs))}", """{"words":"$words","lines":[[1000,"$words"]]$said}""")
            }
            suspend fun shown(lengthMs: Long?): String? {
                val found = finder.lyricsOf(song.copy(lengthMs = lengthMs)) as? Lyrics.Found ?: return null
                // They say when they're sung only where it's known how long both are.
                assertEquals("${found.words} for $lengthMs", lengthMs != null && found.words != "Unknown", found.lines.isNotEmpty())
                return found.words
            }
            runBlocking {
                keep("Studio, before", 202_000)
                keep("Studio", 200_000)
                keep("Live", 300_000)
                // The sheet itself says how long its recording is, whatever the app said.
                keep("Edit", 400_000, saidMs = 150_000)
                assertEquals("Edit", shown(null))
                keep("Unknown", null)
                // As near both, the newest is it.
                assertEquals("Studio", shown(201_000))
                assertEquals("Studio, before", shown(201_001))
                assertEquals("Studio, before", shown(205_000))
                assertEquals("Live", shown(303_000))
                assertEquals("Edit", shown(151_000))
                // None is as long: the newest.
                assertEquals("Unknown", shown(401_000))
                assertEquals("Unknown", shown(303_001))
                // Nearer, words that don't say when they're sung still can't be followed.
                cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(song.copy(lengthMs = 300_500))}", """{"words":"Read","lines":[]}""")
                assertEquals("Live", shown(300_600))
                assertEquals("Read", (finder.lyricsOf(song.copy(lengthMs = 303_200)) as Lyrics.Found).words)
                // Nor can words sung past the song's end.
                cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(song.copy(lengthMs = 300_700))}", """{"words":"Longer","lines":[[1000,"Longer"],[330000,"Longer"]]}""")
                assertEquals("Live", shown(300_690))
            }
        } finally {
            file.delete()
        }
    }

    /** Their letters alone, they'd all be one song with no name, by one band with none. */
    @Test
    fun offlineASongNamedBySignsLendsNothingToAnother() {
        val file = File.createTempFile("lyrics", ".json")
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            fake.handler = { throw IOException("offline") }
            val note = MusicMetadata("♪", "Band", recordingId = "app:one", lengthMs = 200_000)
            runBlocking {
                cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.ofWords(note)}", """{"words":"Of the note","lines":[]}""")
                for (same in listOf(note, note.copy(recordingId = "app:two"), note.copy(recordingId = null, lengthMs = null))) {
                    assertEquals("$same", "Of the note", (finder.lyricsOf(same) as? Lyrics.Found)?.words)
                }
                for (other in listOf(note.copy(title = "★"), note.copy(title = "★", recordingId = null), note.copy(artist = "!!!"), note.copy(title = "Song"))) {
                    assertEquals("$other", Lyrics.Unavailable, finder.lyricsOf(other))
                }
            }
        } finally {
            file.delete()
        }
    }

    /** Before a name's signs were in the key, "♪" and "★" were kept under one. */
    @Test
    fun wordsKeptForASongNamedBySignsBeforeTheirSignsWereAreStillItsOwn() {
        val file = File.createTempFile("lyrics", ".json")
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            fake.handler = { throw IOException("offline") }
            val note = MusicMetadata("♪", "Band", recordingId = "app:one", lengthMs = 200_000)
            val unknown = note.copy(recordingId = null, lengthMs = null)
            fun wordsOf(song: MusicMetadata) = (runBlocking { finder.lyricsOf(song) } as? Lyrics.Found)?.words
            runBlocking {
                for (version in listOf(18, LyricsFinder.CACHE_VERSION)) {
                    cache.put("$version\u0000${RecordingKey.of(note)}", """{"words":"Of the note, $version","lines":[]}""")
                    assertEquals("Of the note, $version", wordsOf(note))
                }
                assertEquals(listOf(listOf("Of the note, ${LyricsFinder.CACHE_VERSION}")), finder.cachedLineSets(note).takeLast(1))
                // One that could be any song named by signs isn't said to be this one.
                cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(unknown)}", """{"words":"Of any","lines":[]}""")
                assertNull(wordsOf(unknown))
                assertNull(wordsOf(unknown.copy(title = "★")))
                assertNull(wordsOf(note.copy(title = "★", recordingId = "app:two")))
            }
        } finally {
            file.delete()
        }
    }

    /** The store says which of LRCLIB's copies is as long as the song. When it never does, the first is shown. */
    @Test
    fun wordsTheStoreNeverChoseAmongAreShownWhenTheTimeRunsOut() {
        fun copy(words: String, seconds: Int) =
            """{"trackName":"Song","artistName":"Band","duration":$seconds,"plainLyrics":"$words","syncedLyrics":"[00:01.00] $words\n[00:05.00] $words again"}"""
        val held = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com") held.await()
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[${copy("Live", 312)},${copy("Studio", 245)}]" else "{}")
        }
        try {
            val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, totalTimeoutMs = 2_000)
            assertEquals("Live", (runBlocking { finder.lyricsOf(MusicMetadata("Song", "Band")) } as? Lyrics.Found)?.words)
        } finally {
            held.countDown()
        }
    }

    /** LRCLIB's and NetEase's words are there at once, and YouTube Music never says which video the song is. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun foundInTime(lrclib: String, netEase: String, song: MusicMetadata, busyTimes: Int = 0): Lyrics {
        var look: Lyrics? = null
        var busy = busyTimes
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            fake.handler = { request ->
                FakeSpotify.html(request, when {
                    request.url.host == "lrclib.net" && busy-- > 0 -> """{"message":"The server is busy","statusCode":503}"""
                    request.url.host == "lrclib.net" -> lrclib
                    request.url.encodedPath == "/api/search/get" && netEase.isEmpty() -> """{"result":{}}"""
                    request.url.encodedPath == "/api/search/get" ->
                        """{"result":{"songs":[{"id":2,"name":"Song","artists":[{"name":"Band"}],"duration":200000}]}}"""
                    request.url.encodedPath == "/api/song/lyric" -> """{"lrc":{"lyric":${quote(netEase)}}}"""
                    else -> "{}"
                })
            }
            val finder = LyricsFinder(
                fake.inlineClient(), "test", dispatcher, busyPauseMs = 0, youTubeMusicSong = { awaitCancellation() }, matching = dispatcher, totalTimeoutMs = 900
            )
            look = finder.lyricsOf(song)
            assertEquals(900L, testScheduler.currentTime)
        }
        return checkNotNull(look)
    }

    @Test
    fun wordsFoundBeforeTheTimeRunsOutAreShown() {
        val played = song.copy(lengthMs = 200_000)
        val timed = "[00:01.00]Timed line\n[00:09.00]Another line"
        val plain = answer("Song", "Band", "Plain line\nAnother line")
        assertEquals(Lyrics.Unavailable, foundInTime("[]", "", played))
        assertEquals("Plain line\nAnother line", (foundInTime("[${lasting(plain, 200.0)}]", "", played) as Lyrics.Found).words)
        // LRCLIB's too when it was busy until the other places had said they have none.
        assertEquals("Plain line\nAnother line", (foundInTime("[${lasting(plain, 200.0)}]", "", played, busyTimes = 5) as Lyrics.Found).words)
        // The best timed, whichever came first.
        assertEquals("Timed line\nAnother line", (foundInTime("[${lasting(plain, 200.0)}]", timed, played) as Lyrics.Found).words)
        val timedLine = answer("Song", "Band", "", synced = "[00:01.00]LRCLIB's line\n[00:09.00]Another line")
        assertEquals("LRCLIB's line\nAnother line", (foundInTime("[${lasting(timedLine, 200.0)}]", "Plain line\nAnother line", played) as Lyrics.Found).words)
        // But first those of a recording as long as the song.
        assertEquals("Plain line\nAnother line", (foundInTime("[${lasting(timedLine, 300.0)}]", "Plain line\nAnother line", played) as Lyrics.Found).words)
    }

    @Test
    fun offlineAnotherTakeOnTheSameInstrumentalAlbumKeepsTheAlbumsMark() {
        val file = File.createTempFile("lyrics", ".json")
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            val kept = song.copy(lengthMs = 200_000, album = "Album (Instrumentals)")
            // The other app says the same recording is a second longer and spells the album in the singular.
            val played = kept.copy(lengthMs = 201_000, album = "Album (Instrumental)")
            fake.handler = { throw IOException("offline") }
            runBlocking {
                cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(kept)}", """{"words":"Studio words","lines":[],"marked":true}""")
                val borrowed = finder.lyricsOf(played) as Lyrics.Found
                assertEquals("Studio words", borrowed.words)
                assertEquals(true, borrowed.markedInstrumental)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun cachedSheetsOfAnInstrumentalAlbumStillHoldToTheLength() {
        val file = File.createTempFile("lyrics", ".json")
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            val album = "Album (Instrumentals)"
            runBlocking {
                for (length in listOf(200_000L, 320_000L)) {
                    val key = "${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(song.copy(lengthMs = length, album = album))}"
                    cache.put(key, """{"words":"Words at $length","lines":[]}""")
                }
                val sheets = finder.cachedLineSets(song.copy(lengthMs = 200_000, album = album))
                assertEquals(listOf(listOf("Words at 200000")), sheets)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun aKaraokeAlbumKeepsTheLyricsAvailableToSingWith() {
        val album = "Album (Karaoke Version)"
        val sung = onAlbum(lasting(timedOnLrclib, 200.0), "Album")
        val marked = onAlbum(lasting(instrumentalCopy(), 200.0), album)
        respond("[$sung,$marked,$marked]")
        val answer = found(song.copy(lengthMs = 200_000, album = album)) as? Lyrics.Found
        assertEquals("First\nSecond", answer?.words)
        assertEquals(false, answer?.markedInstrumental)
    }

    @Test
    fun offlineFallbackDoesNotBorrowBetweenASungAndAnInstrumentalAlbum() {
        val instrumental = song.copy(album = "Album (Instrumentals)")
        fake.handler = { throw IOException("offline") }
        for ((previous, playing) in listOf(instrumental to song, song to instrumental)) {
            val file = File.createTempFile("lyrics", ".json")
            try {
                val cache = LookupCache(file, Dispatchers.Unconfined)
                val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
                val key = "${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(previous)}"
                runBlocking {
                    cache.put(key, """{"words":"Other recording's words","lines":[],"marked":${previous.instrumentalAlbum != null}}""")
                    assertEquals(Lyrics.Unavailable, finder.lyricsOf(playing))
                }
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun offlineWordsFromAnotherRecordingKeepOnlyTheirWordsWhenAlbumsAreUnknown() {
        val file = File.createTempFile("lyrics", ".json")
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            val instrumental = song.copy(lengthMs = 200_000, recordingId = "app:instrumental")
            val sung = instrumental.copy(lengthMs = 201_000, recordingId = "app:sung")
            fake.handler = { throw IOException("offline") }
            runBlocking {
                // Version 17 NetEase words are rechecked online, but still lent offline without their mark.
                for (version in listOf(17, LyricsFinder.CACHE_VERSION)) {
                    cache.put("$version\u0000${RecordingKey.of(instrumental)}",
                        """{"words":"Version $version words","lines":[],"source":"netease","marked":true}""")
                    val kept = finder.lyricsOf(instrumental) as Lyrics.Found
                    val borrowed = finder.lyricsOf(sung) as Lyrics.Found
                    assertEquals("Version $version words", kept.words)
                    assertEquals(true, kept.markedInstrumental)
                    assertEquals(kept.words, borrowed.words)
                    assertEquals(false, borrowed.markedInstrumental)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun oneMarkedCopyGivesWayToWordsFoundElsewhere() {
        // A copy sent with no words may be marked so, as one of a sung song's ten is.
        everywhere("[${instrumentalCopy()}]", youTubeMusicPage("Words the video sings" to null))
        assertEquals("Words the video sings", (runBlocking { withYouTubeMusic().lyricsOf(song) } as Lyrics.Found).words)
    }

    @Test
    fun aRecordingLrclibMarksInstrumentalHoldsBackTheSongsWordsFromElsewhere() {
        val marked = "[${instrumentalCopy()},${instrumentalCopy()}]"
        // Report 88: YouTube Music gives an instrumental recording the words of the song it plays, untimed.
        everywhere(marked, youTubeMusicPage("Words someone else sings" to null))
        assertEquals("Words someone else sings", heldBack(runBlocking { withYouTubeMusic().lyricsOf(song) }))
        // And NetEase's, timed word by word or not.
        onNetEase("""{"lrc":{"lyric":"[00:10.00]Words someone else sings"},"yrc":{"lyric":"[10000,2000](10000,2000,0)Words"}}""") { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") marked else """{"results":[]}""")
        }
        assertEquals(true, heldBack(found(song))?.isNotEmpty())
        // The recording's own words, timed for it, are still the words sung in it.
        everywhere(marked, youTubeMusicPage("Own first" to 12_000, "Own second" to 15_500))
        val known = song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        assertEquals("Own first\nOwn second", (runBlocking { withYouTubeMusic().lyricsOf(known) } as Lyrics.Found).words)
    }

    /**
     * LRCLIB with [lrclib] for each title asked, YouTube Music with untimed [videoWords], and NetEase with a
     * song named [netEaseSong] by Band, which it marks as pure music.
     */
    private fun netEaseMarks(netEaseSong: String, videoWords: String? = null, lrclib: (String?) -> String = { "[]" }) {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, lrclib(url.queryParameter("track_name")))
                url.encodedPath == "/youtubei/v1/next" -> FakeSpotify.html(request, """{"tabs":[{"browseEndpoint":{"browseId":"MPLYt_words"}}]}""")
                url.encodedPath == "/youtubei/v1/browse" -> FakeSpotify.html(request, youTubeMusicPage(*listOfNotNull(videoWords?.let { it to null }).toTypedArray()))
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":2,"name":${quote(netEaseSong)},"artists":[{"name":"Band"}]}]}}""")
                url.host == "music.163.com" -> FakeSpotify.html(request, """{"pureMusic":true,"lrc":{"lyric":""}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
    }

    @Test
    fun anInstrumentalMarkFromElsewhereGivesWayToWords() {
        // NetEase marks a song of the same name pure music, which may be another recording of it.
        netEaseMarks("Song", videoWords = "Words the video sings")
        assertEquals("Words the video sings", (runBlocking { withYouTubeMusic().lyricsOf(song) } as Lyrics.Found).words)
        // With nothing else found, it's an instrumental, as before.
        netEaseMarks("Song")
        assertEquals(Lyrics.Instrumental, found(song))
    }

    @Test
    fun aMarkUnderOneOfTheTitlesNamesLeavesItsOtherNames() {
        val named = MusicMetadata("Song Title - Other Name", "Band")
        val sung = "[${answer("Other Name", "Band", "Words under the other name")}]"
        // NetEase marks its first name pure music; LRCLIB has the words under its second.
        netEaseMarks("Song Title") { title -> if (title == "Other Name") sung else "[]" }
        assertEquals("Words under the other name", words(named))
        // LRCLIB's own copies marked under its first name don't stop the second either.
        netEaseMarks("Nothing") { title ->
            when (title) {
                "Song Title" -> "[${instrumentalCopy("Song Title")},${instrumentalCopy("Song Title")}]"
                "Other Name" -> sung
                else -> "[]"
            }
        }
        val underAnotherName = found(named) as Lyrics.Found
        assertEquals("Words under the other name", underAnotherName.words)
        assertFalse(underAnotherName.markedInstrumental)
        // Marked under one of its names and nothing found under the others, its bare title's words may be another recording's.
        netEaseMarks("Nothing") { title ->
            when (title) {
                "Song (Piano Version)" -> "[${instrumentalCopy("Song (Piano Version)")},${instrumentalCopy("Song (Piano Version)")}]"
                "Song" -> "[${answer("Song", "Band", "Words of the song sung")}]"
                else -> "[]"
            }
        }
        assertEquals("Words of the song sung", heldBack(found(MusicMetadata("Song (Piano Version) - Other Name", "Band"))))
    }

    @Test
    fun aMarkUnderTheNamePlayedHoldsBackWordsUnderItsOtherNames() {
        val named = MusicMetadata("Song Title - Other Name", "Band")
        // LRCLIB's copies of the recording, under the very name it's played by, say no one sings in it:
        // words under one of its halves may be another song's.
        netEaseMarks("Nothing") { title ->
            when (title) {
                named.title -> "[${instrumentalCopy(named.title)},${instrumentalCopy(named.title)}]"
                "Other Name" -> "[${answer("Other Name", "Band", "Words under the other name")}]"
                else -> "[]"
            }
        }
        assertEquals("Words under the other name", heldBack(found(named)))
    }

    @Test
    fun lrclibsMarkUnderOneOfTheTitlesNamesBeatsAnotherServicesMarkUnderAnother() {
        val named = MusicMetadata("Song Title - Other Name", "Band")
        // NetEase marks its first name pure music, which may be another recording's; LRCLIB's copies of
        // this one, under its second, are marked too. It's LRCLIB's mark, heard for a voice.
        val lrclib = { title: String? -> if (title == "Other Name") "[${instrumentalCopy("Other Name")},${instrumentalCopy("Other Name")}]" else "[]" }
        netEaseMarks("Song Title", lrclib = lrclib)
        assertEquals(Lyrics.LikelyInstrumental, found(named))
        // YouTube Music's words for its name, untimed, may be the song's, sung elsewhere.
        netEaseMarks("Song Title", videoWords = "Words someone else sings", lrclib = lrclib)
        assertEquals("Words someone else sings", heldBack(runBlocking { withYouTubeMusic().lyricsOf(named) }))
    }

    @Test
    fun aRecordingLrclibMarksInstrumentalHoldsBackTheWordsUnderItsBareTitle() {
        // "Song" is the song sung; "Song (Piano Version)", the recording playing, has no one singing.
        fun lrclib(own: String) {
            fake.handler = { request ->
                FakeSpotify.html(request, when (request.url.queryParameter("track_name")) {
                    "Song (Piano Version)" -> own
                    "Song" -> "[${answer("Song", "Band", "Words of the song sung")}]"
                    else -> "[]"
                })
            }
        }
        lrclib("[${instrumentalCopy("Song (Piano Version)")},${instrumentalCopy("Song (Piano Version)")}]")
        assertEquals("Words of the song sung", heldBack(found(MusicMetadata("Song (Piano Version)", "Band"))))
        // One copy marked, or none at all, and the bare title's words are still taken.
        for (own in listOf("[${instrumentalCopy("Song (Piano Version)")}]", "[]")) {
            lrclib(own)
            assertEquals(own, "Words of the song sung", words(MusicMetadata("Song (Piano Version)", "Band")))
        }
    }

    @Test
    fun aTitleSayingNoOneSingsInItMarksItsWords() {
        respond("[${answer("Song (Instrumental)", "Band", "Words of the song sung")}]")
        // Its words are looked up as any song's, and found marked: they show unless a listen hears no one sing.
        for (title in listOf("Song (Instrumental)", "Song - Instrumental")) {
            assertEquals(title, "Words of the song sung", heldBack(found(MusicMetadata(title, "Band"))))
        }
        // With none found, it's likely an instrumental, heard for a voice as a genre's are.
        respond("[]")
        for (title in listOf("曲 (伴奏)", "曲 off vocal ver.", "曲 -OFF VOCAL ver.-")) assertEquals(title, Lyrics.LikelyInstrumental, found(MusicMetadata(title, "Band")))
        // Unreachable, nothing's known yet: a failed lookup isn't a song without words.
        respond("""{"message":"nothing here"}""")
        assertEquals(Lyrics.Unavailable, found(MusicMetadata("Song (Instrumental)", "Band")))
        // Kept marked, so the next look marks them too, offline as well.
        val file = File.createTempFile("lyrics-instrumental", ".json").apply { delete(); deleteOnExit() }
        val kept = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        val tagged = MusicMetadata("Song (Instrumental)", "Band")
        respond("[${answer("Song (Instrumental)", "Band", "Words of the song sung")}]")
        assertEquals("Words of the song sung", heldBack(runBlocking { kept.lyricsOf(tagged) }))
        fake.requestedUrls.clear()
        assertEquals("Words of the song sung", heldBack(runBlocking { kept.lyricsOf(tagged) }))
        assertEquals(emptyList<String>(), fake.requestedUrls)
        file.delete()
        // A song of that name is sung.
        respond("[${answer("Instrumental", "Band", "Words of the song sung")}]")
        assertEquals("Words of the song sung", words(MusicMetadata("Instrumental", "Band")))
    }

    @Test
    fun aTrackToSingAlongToIsNeverMarked() {
        // Review of PR #919: two copies of the karaoke recording marked, and the words of the song it's sung to, as on main.
        val karaoke = MusicMetadata("Hush (In the Style of Band)", "Party Tyme Karaoke")
        fake.handler = { request ->
            FakeSpotify.html(request, when {
                request.url.host != "lrclib.net" -> """{"results":[]}"""
                request.url.queryParameter("artist_name") == karaoke.artist -> "[${instrumentalCopy(karaoke.title, karaoke.artist)},${instrumentalCopy(karaoke.title, karaoke.artist)}]"
                request.url.queryParameter("track_name") == "Hush" -> "[${answer("Hush", "Band", "Words the band sings")}]"
                else -> "[]"
            })
        }
        val answer = found(karaoke) as Lyrics.Found
        assertEquals("Words the band sings", answer.words)
        assertEquals(false, answer.markedInstrumental)
        // Nor is one the title says no one sings, but sings along to.
        respond("[${answer("Song (Instrumental Karaoke)", "Band", "Words of the song sung")}]")
        assertEquals(false, (found(MusicMetadata("Song (Instrumental Karaoke)", "Band")) as Lyrics.Found).markedInstrumental)
    }

    /** LRCLIB, which has [songs], by song and artist, each with its own words, and finds them by any of their words. */
    private fun lrclibHas(vararg songs: Pair<String, String>, searches: MutableList<String> = mutableListOf()) {
        fun json(found: List<Pair<String, String>>) = found.joinToString(",", "[", "]") { (title, artist) -> answer(title, artist, "Words of $title") }
        fake.handler = { request ->
            val url = request.url
            val said = url.queryParameter("q")
            FakeSpotify.html(request, when {
                url.host != "lrclib.net" -> "{}"
                said != null -> json(songs.filter { (title, artist) -> said.split(' ').all { it in "$title $artist" } }).also { searches += said }
                else -> json(songs.filter { it == url.queryParameter("track_name") to url.queryParameter("artist_name") })
            })
        }
    }

    @Test
    fun aVideosTitleThatNamesTheArtistAndSongFindsTheirWords() {
        lrclibHas("夜の歌" to "FakeBand", "Lonely Road" to "Other Singer")
        // A fan's upload, by a channel that isn't the artist, either way around.
        assertEquals("Words of 夜の歌", words(MusicMetadata("FakeBand 夜の歌", "Fan Pics")))
        assertEquals("Words of 夜の歌", words(MusicMetadata("夜の歌 FakeBand", "Fan Pics")))
        // A song LRCLIB has by that name alone is someone else's: the title isn't theirs and their song.
        assertEquals(Lyrics.None, found(MusicMetadata("Lonely Road", "Fan Pics")))
        assertEquals(Lyrics.None, found(MusicMetadata("Lonely Road Other", "Fan Pics")))
    }

    @Test
    fun aFanVideosArtistNameCanContainAVersionWord() {
        fake.handler = { request ->
            val url = request.url
            val hit = url.queryParameter("q") == "Wings - Little Mix" ||
                (url.queryParameter("track_name") == "Wings" && url.queryParameter("artist_name") == "Little Mix")
            FakeSpotify.html(request, if (url.host == "lrclib.net" && hit) "[${answer("Wings", "Little Mix", "On my way")}]" else "[]")
        }
        assertEquals("On my way", words(MusicMetadata("Wings - Little Mix", "Fan Pics")))
    }

    @Test
    fun aVideosTitleThatsOnlyASongsTitleOrOnlyItsArtistDoesntNameIt() {
        // Names of nothing but signs, as the band !!! and the song "?" have, are nothing once read without them.
        lrclibHas("Wild Ones" to "!!!", "?" to "Arctic Monkeys")
        assertEquals(Lyrics.None, found(MusicMetadata("Wild Ones", "Fan Pics")))
        assertEquals(Lyrics.None, found(MusicMetadata("Arctic Monkeys", "Fan Pics")))
    }

    @Test
    fun aLocalTitleWithItsOwnArtistCreditAndVideoNoteFindsTheTimedSong() {
        val track = "Silver Kite"
        val credit = "Mira Vale, North Radio"
        val title = "$credit - $track"
        val player = "Mira Vale, Night Channel"
        val timed = "[00:02.00]Light above the roofs\n[00:05.00]A ribbon in the sky"
        val sheet = answer(track, credit, "Light above the roofs\nA ribbon in the sky", timed)
        val other = answer(track, "Mira Vale", "Words from a different recording")
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.host != "lrclib.net" -> "{}"
                url.queryParameter("q") == title -> "[$other,$sheet]"
                url.queryParameter("track_name") != track -> "[]"
                url.queryParameter("artist_name") == credit -> "[$sheet]"
                url.queryParameter("artist_name") == "Mira Vale" -> "[$other]"
                else -> "[]"
            })
        }
        val lyrics = found(MusicMetadata("$title (Video Lyric)", player, url = "file:///music/kite.ogg")) as? Lyrics.Found
        assertEquals(SyncedLyrics.withPauses(SyncedLyrics.parse(timed)), lyrics?.lines)
        assertEquals(Lyrics.None, found(MusicMetadata("$title (Club Remix)", player)))
    }

    @Test
    fun fossifyMusicPlayerRunsBothLocalFileLookupsAndStreamingAppsRunNeither() {
        val credit = "Mira Vale, North Radio"
        val videoTrack = "Silver Kite"
        val timedVideo = "[00:02.00]Light above the roofs\n[00:05.00]A ribbon in the sky"
        val videoSheet = answer(videoTrack, credit, "Light above the roofs\nA ribbon in the sky", timedVideo)
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.host != "lrclib.net" -> "{}"
                url.queryParameter("track_name") == videoTrack && url.queryParameter("artist_name") == credit -> "[$videoSheet]"
                else -> "[]"
            })
        }
        val fossifyVideo = MusicMetadata("$credit - $videoTrack (Video Lyric)", "Mira Vale, Night Channel", recordingId = "org.fossify.musicplayer:105")
        val streamedVideo = fossifyVideo.copy(recordingId = "com.spotify.music:105")
        assertEquals(SyncedLyrics.withPauses(SyncedLyrics.parse(timedVideo)), (found(fossifyVideo) as? Lyrics.Found)?.lines)
        assertEquals(Lyrics.None, found(streamedVideo))

        val artist = "Cloud Harbor"
        val title = "Winter X Tide (Night Drive)"
        val fossifyInitials = MusicMetadata("$artist - $title", artist, lengthMs = 358_999, recordingId = "org.fossify.musicplayer:105")
        val streamedInitials = fossifyInitials.copy(recordingId = "com.spotify.music:105")
        assertNotEquals(LyricsFinder.CACHE_VERSION, LyricsFinder.cacheVersion(fossifyInitials))
        assertEquals(LyricsFinder.CACHE_VERSION, LyricsFinder.cacheVersion(streamedInitials))

        val first = "The light is low beside the water"
        val second = "I count the boats beyond the harbor"
        val third = "The moon goes down behind the houses"
        val words = "$first\n$second\n$third"
        val sheet = "[${answer(title, artist, words)}]"
        val timed = youTubeMusicPage(first to 2_000, second to 7_000, third to 11_000)
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0)
        everywhere(sheet, timed, next = watching("5:59"))
        initialsSearch(artist)
        val fossifyFound = runBlocking { finder.lyricsOf(fossifyInitials) } as Lyrics.Found
        assertEquals(listOf(2_000L, 7_000L, 11_000L), fossifyFound.lines.map { it.timeMs })
        assertEquals(words, fossifyFound.words)

        fake.requestBodies.clear()
        everywhere(sheet, timed, next = watching("5:59"))
        initialsSearch(artist)
        val streamedFound = runBlocking { finder.lyricsOf(streamedInitials) } as Lyrics.Found
        assertTrue(streamedFound.lines.isEmpty())
        assertTrue(fake.requestBodies.none { "W X T" in it })
    }

    @Test
    fun aVideoTitlesNamesNeverMatchAcrossTheDashBetweenCreditAndSong() {
        val other = answer("Kite", "Cloud Harbor Silver", "Another song's words")
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.host != "lrclib.net" -> "{}"
                url.queryParameter("q") == "Cloud Harbor - Silver Kite" || url.queryParameter("track_name") == "Kite" -> "[$other]"
                url.queryParameter("track_name") == "Silver Kite" -> "[$other]"
                else -> "[]"
            })
        }
        assertEquals(Lyrics.None, found(MusicMetadata("Cloud Harbor - Silver Kite (Video Lyric)", "Fan Channel", url = "file:///music/kite.ogg")))
    }

    @Test
    fun aVideoTitleTakesOnlyACopyCreditingTheWholeArtist() {
        val track = "Silver Kite"
        val credit = "Mira Vale, North Radio"
        val full = answer(track, credit, "A ribbon in the sky", "[00:07.00]A ribbon in the sky")
        val partial = answer(track, "Mira Vale", "Words from another take", "[00:02.00]Words from another take")
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.host != "lrclib.net" -> "{}"
                url.queryParameter("q") == "$credit - $track" -> "[$full]"
                url.queryParameter("track_name") == track && url.queryParameter("artist_name") == credit -> "[$partial,$full]"
                else -> "[]"
            })
        }
        val playing = MusicMetadata("$credit - $track (Video Lyric)", "Mira Vale, Fan Channel", url = "file:///music/kite.ogg")
        assertEquals("A ribbon in the sky", words(playing))
    }

    @Test
    fun aLocalVideoTitleDoesNotSendItsNamesToAppleToChooseATake() {
        val title = "Silver Kite"
        val credit = "Cloud Harbor"
        fun copy(words: String, seconds: Int) =
            """{"trackName":"$title","artistName":"$credit","duration":$seconds,"plainLyrics":"$words","syncedLyrics":"[00:01.00] $words\n[00:05.00] $words again"}"""
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.host != "lrclib.net" -> "{}"
                url.queryParameter("track_name") == title && url.queryParameter("artist_name") == credit ->
                    "[${copy("First recording", 245)},${copy("Second recording", 312)}]"
                else -> "[]"
            })
        }
        val song = MusicMetadata("$credit - $title (Video Lyric)", "Video Channel", url = "file:///music/kite.ogg")
        assertEquals("First recording", words(song))
        // The ordinary lookup can ask Apple for the original tags, but not for the name taken from the title.
        assertTrue(fake.requestedUrls.none {
            val asked = it.toHttpUrl()
            asked.host == "itunes.apple.com" && asked.queryParameter("term") == "$title $credit"
        })
    }

    @Test
    fun aLabelsTitleInPartsFindsTheSongByWhicheverPartIsItsSinger() {
        val searches = mutableListOf<String>()
        lrclibHas("Fake Tune" to "Fake Singer", "Fake Tune" to "Fake Film", searches = searches)
        assertEquals("Words of Fake Tune", words(MusicMetadata("Fake Tune | Fake Singer | Some Film | Old Song", "Fake Label")))
        // The singer named after the film is found too; one past the parts asked about isn't.
        lrclibHas("Fake Tune" to "Fake Singer", searches = searches)
        assertEquals("Words of Fake Tune", words(MusicMetadata("Fake Tune | Other Film | Fake Singer", "Fake Label")))
        searches.clear()
        assertEquals(Lyrics.None, found(MusicMetadata("Fake Tune | A | B | C | Fake Singer", "Fake Label")))
        assertEquals(listOf("Fake Tune A", "Fake Tune B", "Fake Tune C"), searches)
    }

    @Test
    fun aCreditFoundInTheTitleIsNotAConfirmedCopyOfTheWords() {
        val checked = AtomicBoolean()
        fake.handler = { request ->
            val url = request.url
            when {
                url.host != "lrclib.net" -> FakeSpotify.html(request, "{}")
                url.queryParameter("q") == "Fake Tune Fake Singer" ->
                    FakeSpotify.html(request, "[${answer("Fake Tune", "Fake Singer", "Unconfirmed words")}]")
                else -> {
                    if (url.queryParameter("track_name") == "Fake Tune" && url.queryParameter("artist_name") == "Fake Singer") checked.set(true)
                    FakeSpotify.html(request, "[]")
                }
            }
        }
        assertEquals(Lyrics.None, found(MusicMetadata("Fake Tune | Fake Singer", "Fake Label")))
        assertTrue(checked.get())
    }

    @Test
    fun aBlankPartInALabelsTitleIsSkippedAndTheSongIsStillFound() {
        fake.handler = { request ->
            val url = request.url
            val said = url.queryParameter("q")
            val track = url.queryParameter("track_name") to url.queryParameter("artist_name")
            when {
                url.host != "lrclib.net" -> FakeSpotify.html(request, "{}")
                said == "Fake Tune Fake Singer" || track == "Fake Tune" to "Fake Singer" -> FakeSpotify.html(request, "[${answer("Fake Tune", "Fake Singer", "Words of Fake Tune")}]")
                // A blank part would ask for the song with no singer, and that answer is no use.
                said == "Fake Tune" || said?.endsWith(" ") == true -> FakeSpotify.html(request, "", code = 503)
                else -> FakeSpotify.html(request, "[]")
            }
        }
        assertEquals("Words of Fake Tune", words(MusicMetadata("Fake Tune |  | Fake Singer", "Fake Label")))
    }

    @Test
    fun aTitleThatNamesTheSingerFirstSkipsADifferentSong() {
        fake.handler = { request ->
            val url = request.url
            val said = url.queryParameter("q")
            val track = url.queryParameter("track_name") to url.queryParameter("artist_name")
            when {
                url.host != "lrclib.net" -> FakeSpotify.html(request, "{}")
                // Another song comes back first. It is not this one, so its words stay out.
                said == "Fake Singer Fake Tune" -> FakeSpotify.html(request, "[${answer("Other Tune", "Other Band", "Words of Other")},${answer("Fake Tune", "Fake Singer", "Words of Fake Tune")}]")
                track == "Fake Tune" to "Fake Singer" -> FakeSpotify.html(request, "[${answer("Fake Tune", "Fake Singer", "Words of Fake Tune")}]")
                track == "Other Tune" to "Other Band" -> FakeSpotify.html(request, "[${answer("Other Tune", "Other Band", "Words of Other")}]")
                else -> FakeSpotify.html(request, "[]")
            }
        }
        assertEquals("Words of Fake Tune", words(MusicMetadata("Fake Singer | Fake Tune", "Fake Label")))
    }

    @Test
    fun aSearchLrclibWontAnswerLeavesTheSongWithoutWords() {
        fake.handler = { request ->
            val url = request.url
            when {
                url.queryParameter("q") != null -> FakeSpotify.html(request, "", code = 503)
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                else -> FakeSpotify.html(request, "{}")
            }
        }
        assertEquals(Lyrics.None, found(MusicMetadata("FakeBand 夜の歌", "Fan Pics")))
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.queryParameter("q") != null) "{\"message\":\"busy\"}" else "[]") }
        assertEquals(Lyrics.None, found(MusicMetadata("FakeBand 夜の歌", "Fan Pics")))
        // An answer cut short is no answer either.
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.queryParameter("q") != null) "[{\"trackName\":" else "[]") }
        assertEquals(Lyrics.None, found(MusicMetadata("FakeBand 夜の歌", "Fan Pics")))
    }

    @Test
    fun timestampsAfterTheRecordingEndsAreNotTaken() {
        respond("[${lasting(answer("Song", "Band", "Readable words", synced = "[01:10.00]Too late"), 50.0)}]")
        val words = found(song) as Lyrics.Found
        assertEquals("Readable words", words.words)
        assertTrue(words.lines.isEmpty())
    }

    @Test
    fun eachRecordingHasItsOwnLyricsCache() {
        val file = File.createTempFile("lyrics-recording", ".json").apply { delete(); deleteOnExit() }
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        val one = song.copy(recordingId = "app:one", lengthMs = 200_000)
        respond("[${answer("Song", "Band", "First recording")}]")
        assertEquals("First recording", (runBlocking { finder.lyricsOf(one) } as Lyrics.Found).words)
        respond("[${answer("Song", "Band", "Second recording")}]")
        assertEquals("Second recording", (runBlocking { finder.lyricsOf(one.copy(recordingId = "app:two")) } as Lyrics.Found).words)
        assertEquals("First recording", (runBlocking { finder.lyricsOf(one) } as Lyrics.Found).words)
        assertEquals("Second recording", (runBlocking { finder.lyricsOf(one.copy(lengthMs = 250_000)) } as Lyrics.Found).words)
        file.delete()
    }

    @Test
    fun aSongGetsItsOwnWords() {
        respond("""[${answer("Dakare Ni Kita Onna", "Kingo Hamada", "夜が灯りを\n投げるBedで")}]""")
        assertEquals(Lyrics.Found("夜が灯りを\n投げるBedで", source = LyricsFinder.LRCLIB), found(MusicMetadata("Dakare Ni Kita Onna", "Kingo Hamada")))
        // LRCLIB is asked by title and artist; NetEase, asked at the same time, may come first.
        val asked = fake.requestedUrls.first { it.startsWith("https://lrclib.net/") }
        assertEquals("https://lrclib.net/api/search?track_name=Dakare%20Ni%20Kita%20Onna&artist_name=Kingo%20Hamada", asked)
        // LRCLIB turns away a request that doesn't name itself, so it must say who and which version.
        val agent = fake.requestHeaders.first { it.first == "User-Agent" }.second
        assertEquals("Crosstune/2.3.3 (https://github.com/astrovm/crosstune)", agent)
    }

    @Test
    fun ofTimedCopiesOfDifferentLengthsTheOneAsLongAsItWasHeardIsTaken() {
        fun copy(words: String, seconds: Int) =
            """{"trackName":"Song","artistName":"Band","duration":$seconds,"plainLyrics":"$words","syncedLyrics":"[00:01.00] $words\n[00:05.00] $words again"}"""
        fake.handler = { request -> FakeSpotify.html(request, "[${copy("Live", 312)},${copy("Studio", 245)}]") }
        assertEquals("Studio", words(MusicMetadata("Song", "Band", heardLengthMs = 245_300)))
        assertTrue(fake.requestedUrls.none { "itunes.apple.com" in it })
        // The app playing it knows its own recording better than a hearing does.
        assertEquals("Live", words(MusicMetadata("Song", "Band", lengthMs = 311_000, heardLengthMs = 245_300)))
    }

    @Test
    fun ofTimedCopiesTheFirstThatCanFollowTheSongIsTaken() {
        fun copy(words: String, seconds: Int?, last: String) =
            """{"trackName":"Song","artistName":"Band","duration":$seconds,"plainLyrics":"$words","syncedLyrics":"[00:01.00] $words\n[$last"}"""
        fun taken(lengthMs: Long?, vararg copies: String): String? {
            fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") copies.joinToString(",", "[", "]") else "{}") }
            return words(MusicMetadata("Song", "Band", lengthMs = lengthMs))
        }
        val inTime = copy("In time", null, "03:23.00] Last")
        // Timed past the song's end, it's another recording's, whether it says how long that one is or not.
        val late = copy("Late", null, "03:23.01] Last")
        assertEquals("In time", taken(200_000, late, inTime))
        assertEquals("In time", taken(200_000, copy("Late", 200, "03:23.01] Last"), copy("In time", 201, "03:20.00] Last")))
        assertEquals("In time", taken(200_000, copy("Longer", 204, "00:05.00] Last"), inTime))
        assertEquals("As long", taken(200_000, copy("As long", 203, "00:05.00] Last"), inTime))
        // What's timed with nothing sung ends no song.
        assertEquals("Blank end", taken(200_000, copy("Blank end", null, "05:00.00] "), inTime))
        // Nor does a note on how it's sung, but the last word of a line timed word by word does.
        assertEquals("Note at its end", taken(200_000, copy("Note at its end", null, "03:35.00] (x2)"), inTime))
        assertEquals("In time", taken(200_000, copy("Late", null, "03:10.00]<03:10.00>Very <03:35.00>last"), inTime))
        // With none that can, the first timed stays: its words are the song's.
        assertEquals("Late", taken(200_000, late, copy("Longer", 260, "00:05.00] Last")))
        // Not knowing how long the song is, the first timed is it.
        assertEquals("Late", taken(null, late, inTime))
    }

    @Test
    fun aMarkForTheMusicIsNoWords() {
        val song = MusicMetadata("Song", "Band")
        fun timed(ms: Long, text: String) = LyricLine(ms, text, listOf(TimedWord(ms, text)))
        for (mark in listOf("♪", "♫ Music ♫", "♪ (x2)")) {
            val lines = listOf(timed(1_000, "One"), timed(5_000, mark), timed(60_000, "Two"))
            val found = Lyrics.Found("One\n$mark\nTwo ♪", lines)
            val clean = LyricsFinder.cleaned(found, song)
            assertEquals(mark, "One\nTwo ♪", clean.words)
            // Where it's timed it's a pause.
            assertEquals(mark, listOf(lines[0], LyricLine(5_000, ""), lines[2]), clean.lines)
            // Even when only the timed lines have it.
            assertEquals(mark, LyricLine(5_000, ""), LyricsFinder.cleaned(found.copy(words = "One\nTwo"), song).lines[1])
        }
    }

    @Test
    fun aCreditInRareCharactersIsLeftOut() {
        val song = MusicMetadata("Hatsukoi", "Hiroko Mita")
        val sung = listOf("五月雨は緑色", "悲しくさせたよ")
        fun cleaned(lines: List<String>) = LyricsFinder.cleaned(Lyrics.Found(lines.joinToString("\n"), source = LyricsFinder.NETEASE), song).words.lines()
        // Each of these is two of Kotlin's characters.
        assertEquals(sung, cleaned(listOf("𠮷𠮷 : Someone") + sung))
        assertEquals(sung, cleaned(sung + listOf("𠮷𠮷 : Someone", "𠮷 : Another")))
        assertEquals(sung, cleaned(sung + listOf("Bass : Someone", "Drums : Another")))
        // A label of no letters is none, nor is a time, in styled digits either.
        for (times in listOf(listOf("7 : 30", "8 : 30"), listOf("When it's 𝟙𝟙: 𝟛𝟘", "When it's 𝟙𝟚: 𝟛𝟘"), listOf("♪ : la", "♫ : la"))) {
            assertEquals(sung + times, cleaned(sung + times))
        }
        assertEquals(listOf("♪ : la") + sung, cleaned(listOf("♪ : la") + sung))
    }

    @Test
    fun ofTimedCopiesOfDifferentLengthsTheOneAsLongAsTheSongIsTaken() {
        fun copy(words: String, seconds: Int) =
            """{"trackName":"Song","artistName":"Band","duration":$seconds,"plainLyrics":"$words","syncedLyrics":"[00:01.00] $words\n[00:05.00] $words again"}"""
        val copies = "[${copy("Live", 312)},${copy("Studio", 245)}]"
        var storeLength = 0
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com") {
                FakeSpotify.html(request, """{"results":[{"trackId":1,"trackName":"Song","artistName":"Band","trackTimeMillis":$storeLength}]}""")
            } else {
                FakeSpotify.html(request, copies)
            }
        }
        // As long as the app playing it says, give or take.
        assertEquals("Studio", words(MusicMetadata("Song", "Band", lengthMs = 246_500)))
        assertEquals("Live", words(MusicMetadata("Song", "Band", lengthMs = 311_000)))
        // Not said, the iTunes Store is asked how long it is, only because the copies differ.
        storeLength = 245_300
        fake.requestedUrls.clear()
        assertEquals("Studio", words(MusicMetadata("Song", "Band")))
        assertTrue(fake.requestedUrls.any { "itunes.apple.com" in it })
        // None that long, the first timed one is taken, as before.
        assertEquals("Live", words(MusicMetadata("Song", "Band", lengthMs = 100_000)))
        // Copies about as long as each other are the same take, so nothing's asked.
        fake.handler = { request -> FakeSpotify.html(request, "[${copy("One", 245)},${copy("Two", 247)}]") }
        fake.requestedUrls.clear()
        assertEquals("One", words(MusicMetadata("Song", "Band")))
        assertTrue(fake.requestedUrls.none { "itunes.apple.com" in it })
        // Three seconds apart still is.
        fake.handler = { request -> FakeSpotify.html(request, "[${copy("One", 245)},${copy("Two", 248)}]") }
        fake.requestedUrls.clear()
        assertEquals("One", words(MusicMetadata("Song", "Band")))
        assertTrue(fake.requestedUrls.none { "itunes.apple.com" in it })
    }

    /** The iTunes Store's songs named [title], as it answered a search for it alone, trimmed to what's read. */
    private fun storeSongs(title: String) = checkNotNull(javaClass.getResource("/itunes/${title.lowercase().replace(' ', '-')}.json")) { "Expected javaClass.getResource(\"/itunes/\${title.lowercase().replace(' ', '-')}.json\") to be non-null" }.readText()

    /** LRCLIB with [words] for songs by [artist] alone, the iTunes Store as it answered for [title]; nothing anywhere else. */
    private fun onlyBy(artist: String, title: String, words: String) {
        fake.handler = { request ->
            val asked = request.url.toString()
            when {
                request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == title -> FakeSpotify.html(request, storeSongs(title))
                request.url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                request.url.host == "lrclib.net" && (artist.replace(" ", "+") in asked || artist.replace(" ", "%20") in asked) -> FakeSpotify.html(request, "[$words]")
                else -> FakeSpotify.html(request, "[]")
            }
        }
    }

    /** LRCLIB has the original's words under its own name, and is busy when it's asked for the store's, to better them. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aCoverSaysItsWordsAreTheOriginalsWhenTheTimeRunsOutToo() {
        val rushed = (10..15).joinToString("\n") { "[00:01.$it]沈むように溶けてゆくように" }
        fun shown(title: String, artist: String, seconds: Double): Pair<String?, Int> {
            val copy = lasting(answer("夜に駆ける", "ヨアソビ", "", synced = rushed), seconds)
            var look: Lyrics? = null
            runTest {
                fake.handler = { request ->
                    val artist = request.url.queryParameter("artist_name")
                    when {
                        request.url.host == "itunes.apple.com" ->
                            FakeSpotify.html(request, """{"results":[{"kind":"song","trackId":7,"trackName":"夜に駆ける","artistName":"YOASOBI","trackTimeMillis":200000}]}""")
                        request.url.host != "lrclib.net" -> FakeSpotify.html(request, "{}")
                        artist == "YOASOBI" -> FakeSpotify.html(request, """{"message":"The server is busy","statusCode":503}""")
                        else -> FakeSpotify.html(request, if (artist == "ヨアソビ") "[$copy]" else "[]")
                    }
                }
                val clock = StandardTestDispatcher(testScheduler)
                val finder = LyricsFinder(fake.inlineClient(), "test", clock, busyPauseMs = 5_000, matching = clock, totalTimeoutMs = 900)
                look = finder.lyricsOf(MusicMetadata(title, artist, lengthMs = 200_000))
                assertEquals(900L, testScheduler.currentTime)
            }
            return (look as Lyrics.Found).let { it.source to it.lines.size }
        }
        // As when there was time: with the original's times only when it's as long.
        val cover = "夜に駆ける (In the Style of ヨアソビ)"
        assertEquals("lrclib, the original's" to 6, shown(cover, "Singer", 200.0))
        assertEquals("lrclib, the original's" to 0, shown(cover, "Singer", 261.0))
        // With none for the original, those of the singer its artist field names are its own.
        val ofNoOne = "夜に駆ける (In the Style of No One)"
        assertEquals("lrclib" to 6, shown(ofNoOne, "$ofNoOne - ヨアソビ", 200.0))
    }

    @Test
    fun aCoverWithNoWordsOfItsOwnHasTheOriginals() {
        // Auto report #21: an instrumental cover no one keeps words for, of a song whose first singer most of the store's songs of that name are by.
        val evanescence = lasting(answer("Bring Me to Life", "Evanescence", "Words the first band sang", synced = "[00:20.00]Words the first band sang"), 235.0)
        onlyBy("Evanescence", "Bring Me to Life", evanescence)
        val cover = MusicMetadata("Bring Me to Life (Cyberpunk Shamisen Cover)", "TOKYO SAMURAI SYNDICATE", lengthMs = 201_000)
        // The words, untimed, as they're timed for the original, which isn't as long, asked for by the original's name.
        assertEquals(Lyrics.Found("Words the first band sang", lengthMs = 235_000, source = "lrclib, the original's"), found(cover))
        assertTrue(fake.requestedUrls.any { it.startsWith("https://lrclib.net/api/search?track_name=Bring%20Me%20to%20Life&artist_name=Evanescence") })
        // Timed too, when it's as long.
        assertEquals(listOf(LyricLine(20_000, "Words the first band sang")), (found(cover.copy(lengthMs = 235_500)) as Lyrics.Found).lines)
        // A karaoke track names whose song it is.
        onlyBy("Evanescence", "nothing", evanescence)
        assertEquals("Words the first band sang", words(MusicMetadata("Bring Me to Life (In the Style of Evanescence) [Karaoke Version]", "Ameritz Karaoke")))
        // A title that doesn't say it's a cover is someone's own song.
        onlyBy("Evanescence", "Bring Me to Life", evanescence)
        assertEquals(Lyrics.None, found(MusicMetadata("Bring Me to Life", "TOKYO SAMURAI SYNDICATE")))
        // The store's answer cut off, whose song it covers isn't known.
        val store = fake.handler
        fake.handler = { request -> if (request.url.host == "itunes.apple.com") FakeSpotify.html(request, """{"results":[{"trackName":""") else store(request) }
        assertEquals(Lyrics.None, found(cover))
        // Nor with the store down.
        fake.handler = { request -> if (request.url.host == "itunes.apple.com") FakeSpotify.html(request, "", code = 503) else store(request) }
        assertEquals(Lyrics.None, found(cover))
    }

    @Test
    fun aCoverLrclibMarksInstrumentalHoldsBackTheOriginalsWords() {
        // All of a cello duo's copies of their cover are marked instrumental.
        val cover = MusicMetadata("Old Song (Cello Cover of First Singer)", "Cello Duo")
        fun lrclib(own: String) {
            fake.handler = { request ->
                when {
                    request.url.host != "lrclib.net" -> FakeSpotify.html(request, """{"results":[]}""")
                    request.url.queryParameter("artist_name") == "First Singer" -> FakeSpotify.html(request, "[${answer("Old Song", "First Singer", "Words the first singer sang")}]")
                    request.url.queryParameter("artist_name") == cover.artist -> FakeSpotify.html(request, own)
                    else -> FakeSpotify.html(request, "[]")
                }
            }
        }
        lrclib("[${instrumentalCopy(cover.title, cover.artist)},${instrumentalCopy(cover.title, cover.artist)}]")
        // Marked or not, the song it covers is sung, so its words show as they always did.
        val marked = found(cover) as Lyrics.Found
        assertEquals("Words the first singer sang", marked.words)
        assertEquals(false, marked.markedInstrumental)
        // One copy marked may be one sent with no words: the original's words, as before.
        lrclib("[${instrumentalCopy(cover.title, cover.artist)}]")
        assertEquals("Words the first singer sang", words(cover))
    }

    @Test
    fun theOriginalsSingerIsTheOneMostOfTheStoresSongsOfThatNameAreBy() {
        val cover = MusicMetadata("Song (Piano Cover)", "Pianist")
        /** The store's songs named "Song", so many by each artist, and LRCLIB's words by Band alone. */
        fun store(vararg byArtist: Pair<String, Int>): Boolean {
            var id = 0
            val songs = byArtist.flatMap { (artist, count) -> List(count) { """{"trackId":${++id},"trackName":"Song","artistName":"$artist"}""" } }
            onlyBy("Band", "Song", answer("Song", "Band", "La la la"))
            val lrclib = fake.handler
            fake.handler = { request -> if (request.url.host == "itunes.apple.com") FakeSpotify.html(request, """{"results":[${songs.joinToString(",")}]}""") else lrclib(request) }
            return found(cover) is Lyrics.Found
        }
        // Five of them are enough, with no one else singing it.
        assertTrue(store("Band" to 5))
        assertFalse(store("Band" to 4))
        // Someone else singing it too, three times as many of theirs.
        assertTrue(store("Band" to 6, "Other" to 2))
        assertFalse(store("Band" to 5, "Other" to 2))
    }

    /** Apple Music's credits for the store's song [id], as its page lists them. */
    private fun credits(id: Long) = checkNotNull(javaClass.getResource("/applemusic/$id.html")) { "Expected javaClass.getResource(\"/applemusic/\$id.html\") to be non-null" }.readText()

    @Test
    fun aCoverItsTitleDoesntSayIsOneHasTheOriginalsWordsWhenWrittenBySame() {
        // Auto report #11: Marc Strain's "Smalltown Boy" is Bronski Beat's song, which most of the store's songs of that name are by.
        onlyBy("Bronski Beat", "Smalltown Boy", lasting(answer("Smalltown Boy", "Bronski Beat", "Run away, turn away", synced = "[00:30.00]Run away, turn away"), 302.0))
        val store = fake.handler
        var ownCredits = credits(MARC_STRAIN)
        fake.handler = { request ->
            when {
                request.url.queryParameter("term") == "Smalltown Boy Marc Strain" ->
                    FakeSpotify.html(request, """{"results":[{"trackId":$MARC_STRAIN,"trackName":"Smalltown Boy","artistName":"Marc Strain","trackTimeMillis":205054}]}""")
                request.url.toString() == "${LyricsFinder.APPLE_MUSIC_SONG_URL}$MARC_STRAIN" -> FakeSpotify.html(request, ownCredits)
                request.url.toString() == "${LyricsFinder.APPLE_MUSIC_SONG_URL}$BRONSKI_BEAT" -> FakeSpotify.html(request, credits(BRONSKI_BEAT))
                else -> store(request)
            }
        }
        val cover = MusicMetadata("Smalltown Boy", "Marc Strain", lengthMs = 205_054)
        // Apple credits both to Jimmy Somerville and the rest, so it's a cover: the words, untimed, as the original is longer.
        assertEquals(Lyrics.Found("Run away, turn away", lengthMs = 302_000, source = "lrclib, the original's"), found(cover))
        // Written by someone else, it's their own song of that name, as Haley Reinhart's "Creep" isn't Stone Temple Pilots'.
        ownCredits = """{"name":"Marc Strain","roleNames":["Songwriter"]}"""
        assertEquals(Lyrics.None, found(cover))
        // Apple saying nothing of who wrote it, there's no telling: a singer of the original, credited for singing, isn't a writer.
        ownCredits = """{"name":"Jimmy Somerville","roleNames":["Vocals"]}"""
        assertEquals(Lyrics.None, found(cover))
        // Nor with Apple's page down.
        val pages = fake.handler
        fake.handler = { request -> if (request.url.host == "music.apple.com") FakeSpotify.html(request, "", code = 503) else pages(request) }
        ownCredits = credits(MARC_STRAIN)
        assertEquals(Lyrics.None, found(cover))
    }

    @Test
    fun aCoverSayingSoHasTheWordsOfASingerNotFarAheadWhenWrittenBySame() {
        // A store's count can come too close to tell by itself, here five to two, as it has for a reported song.
        val cover = MusicMetadata("Song (Shamisen Cover)", "Trio")
        onlyBy("Band", "Song", answer("Song", "Band", "La la la"))
        val lrclib = fake.handler
        val songs = (List(5) { """{"trackId":${100 + it},"trackName":"Song","artistName":"Band"}""" } + List(2) { """{"trackId":${200 + it},"trackName":"Song","artistName":"Other"}""" }).joinToString(",")
        var ownCredits = """{"name":"First Writer","roleNames":["Songwriter"]}"""
        fake.handler = { request ->
            val own = """{"results":[{"trackId":300,"trackName":"Song (Shamisen Cover)","artistName":"Trio"}]}"""
            when {
                request.url.queryParameter("term") == "Song (Shamisen Cover) Trio" -> FakeSpotify.html(request, own)
                request.url.queryParameter("term") == "Song Trio" -> FakeSpotify.html(request, own.replace(" (Shamisen Cover)", ""))
                request.url.queryParameter("term") == "Song" -> FakeSpotify.html(request, """{"results":[$songs]}""")
                request.url.toString() == "${LyricsFinder.APPLE_MUSIC_SONG_URL}300" -> FakeSpotify.html(request, ownCredits)
                request.url.toString() == "${LyricsFinder.APPLE_MUSIC_SONG_URL}100" -> FakeSpotify.html(request, """{"name":"First Writer","roleNames":["Songwriter"]}""")
                else -> lrclib(request)
            }
        }
        // With the same five to two split but no cover label, even a shared writer could mean a different song.
        assertEquals(Lyrics.None, found(cover.copy(title = "Song")))
        assertTrue(fake.requestedUrls.none { it.startsWith(LyricsFinder.APPLE_MUSIC_SONG_URL) })
        assertEquals(Lyrics.Found("La la la", source = "lrclib, the original's"), found(cover))
        // Written by others, it covers someone else's song of that name.
        ownCredits = """{"name":"Another Writer","roleNames":["Songwriter"]}"""
        assertEquals(Lyrics.None, found(cover))
    }

    @Test
    fun aCoverOfANameManySongsShareHasNoOnesWords() {
        // The store's songs named "Hello" are by many, none far ahead, Lionel Richie's 4 to Aqyila's 3: it's not known whose this covers.
        onlyBy("Adele", "Hello", answer("Hello", "Adele", "Hello, it's me"))
        assertEquals(Lyrics.None, found(MusicMetadata("Hello (Acoustic Cover)", "Someone")))
        onlyBy("Lionel Richie", "Hello", answer("Hello", "Lionel Richie", "Is it me you're looking for"))
        assertEquals(Lyrics.None, found(MusicMetadata("Hello (Acoustic Cover)", "Someone")))
    }

    @Test
    fun theWordsOfAnotherSongAreNeverTaken() {
        // Someone else's song of the same name is no use at all.
        val namesakes = listOf(
            answer("Downer", "Whitearmor", "Not this one"),
            answer("Downer", "The Cavemen", "Not this either")
        ).joinToString(",")
        respond("""[$namesakes]""")
        assertEquals(Lyrics.None, found(MusicMetadata("Downer", "Someone Else Entirely")))

        // Nor is a different artist's song whose name is close to this one's.
        respond("""[${answer("Love Me Tender", "Elvis Presley", "Wrong song")}]""")
        assertEquals(Lyrics.None, found(MusicMetadata("Love Me Do", "The Beatles")))

        // The right artist but the wrong song among several is still left out.
        val sameName = listOf(
            answer("Perfect Day", "The Cure", "Wrong"),
            answer("Perfect Day", "Brian Eno", "Wrong too")
        ).joinToString(",")
        respond("""[$sameName]""")
        assertEquals(Lyrics.None, found(MusicMetadata("Perfect World", "Van Halen")))
    }

    @Test
    fun timedWordsComeWithWhenEachLineIsSung() {
        // Among the song's own answers, one with timed words wins, so they can follow the song.
        val plainOnly = answer("Song", "Band", "Plain words")
        val timed = answer("Song", "Band", "First\nSecond", synced = "[00:01.00] First\n[00:02.50] \n[00:03.00] Second")
        respond("""[$plainOnly,$timed]""")
        assertEquals(
            Lyrics.Found("First\nSecond", listOf(LyricLine(1_000, "First"), LyricLine(3_000, "Second")), source = LyricsFinder.LRCLIB),
            found(MusicMetadata("Song", "Band"))
        )

        // Timed words alone are the words too, once their timings are taken off.
        respond("""[{"trackName":"Song","artistName":"Band","syncedLyrics":"[00:01.00] Only timed"}]""")
        assertEquals(Lyrics.Found("Only timed", listOf(LyricLine(1_000, "Only timed")), source = LyricsFinder.LRCLIB), found(MusicMetadata("Song", "Band")))
    }

    @Test
    fun anInstrumentalHasNoWordsRatherThanTheWordNull() {
        // LRCLIB sends an instrumental's words as null, not as an empty text.
        respond("""[{"trackName":"Flight","artistName":"Band","plainLyrics":null,"syncedLyrics":null}]""")
        assertEquals(Lyrics.None, found(MusicMetadata("Flight", "Band")))
    }

    @Test
    fun anotherSongWrittenInAnotherScriptIsNotTheSameSong() {
        // Neither title has a Latin word, which says nothing about whether they are the same song.
        respond("""[${answer("冬の歌", "Artist", "Wrong song")}]""")
        assertEquals(Lyrics.None, found(MusicMetadata("夏の歌", "Artist")))
        respond("""[${answer("夏の歌", "Artist", "夏")}]""")
        assertEquals("夏", words(MusicMetadata("夏の歌", "Artist")))
    }

    @Test
    fun aNameWrittenAnotherWayStillCountsAsTheSameSong() {
        // A title in another script, written out in letters, and an artist credited with a tag.
        respond("""[${answer("FUTARI NO NATSU MONOGATARI NEVER ENDING SUMMER", "Omega Tribe", "夏物語")}]""")
        assertEquals("夏物語", words(MusicMetadata("ふたりの夏物語 NEVER ENDING SUMMER", "S. Kiyotaka & Omega Tribe")))

        // "Randy" is inside "Randy Nota Loca", the same artist as the app already accepts.
        respond("""[${answer("Soy Una Gargola", "Randy Nota Loca", "Vengoñando")}]""")
        assertEquals("Vengoñando", words(MusicMetadata("Soy una Gargola", "Alex Gargolas, Randy Nota Loca")))

        // The video's title keeps the Japanese the song's own service leaves out.
        respond("""[${answer("Dakare Ni Kita Onna", "Kingo Hamada", "夜が灯りを")}]""")
        assertEquals("夜が灯りを", words(MusicMetadata("抱かれに来た女 - Dakare Ni Kita Onna", "Kingo Hamada")))
    }

    @Test
    fun theServiceOwnAnswerWinsOverACloseOne() {
        val candidates = listOf(
            answer("Love Me Do - 2003 Remaster", "The Beatles", "Close one"),
            answer("Love Me Do", "The Beatles", "The right one")
        ).joinToString(",")
        respond("""[$candidates]""")
        assertEquals("The right one", words(MusicMetadata("Love Me Do", "The Beatles")))
    }

    @Test
    fun nothingToShowAndNoAnswerBothSayThereAreNone() {
        // Only a song has words, and without an artist there's nothing to check an answer against.
        assertEquals(Lyrics.None, found(MusicMetadata("Album", "Artist", ItemType.ALBUM)))
        assertEquals(Lyrics.None, found(MusicMetadata("Song", "")))
        assertEquals(Lyrics.None, found(MusicMetadata("", "Artist")))

        // An answer with no words in it, or none at all.
        respond("""[${answer("Song", "Band", "")}]""")
        assertEquals(Lyrics.None, found(MusicMetadata("Song", "Band")))
        respond("""[]""")
        assertEquals(Lyrics.None, found(MusicMetadata("Song", "Band")))
        // An empty list is a real answer of "none"; an object naming an error is no answer at all.
        respond("""{"message":"nothing here"}""")
        assertEquals(Lyrics.Unavailable, found(MusicMetadata("Song", "Band")))

        // Entries that name no song are skipped rather than taken for one.
        val nameless = """{"artistName":"Band","plainLyrics":"Words"},"""
        respond("""[$nameless${answer("Song", "Band", "Words")}]""")
        assertEquals("Words", words(MusicMetadata("Song", "Band")))
        respond("""[null,"nope",7]""")
        assertEquals(Lyrics.None, found(MusicMetadata("Song", "Band")))

        // Timed words with nothing in them are no words either.
        respond("""[{"trackName":"Song","artistName":"Band","syncedLyrics":"[00:01.00] "}]""")
        assertEquals(Lyrics.None, found(MusicMetadata("Song", "Band")))
    }

    @Test
    fun aSongLrclibWasBusyForIsntSaidToHaveNoWords() {
        val song = MusicMetadata("Song", "Band")
        var busy = Int.MAX_VALUE
        // LRCLIB busy, and the other places without the song.
        fake.handler = { request: Request ->
            when {
                request.url.host == "lrclib.net" && busy-- > 0 -> FakeSpotify.html(request, """{"message":"The server is busy","statusCode":503}""")
                request.url.host == "lrclib.net" -> FakeSpotify.html(request, """[${answer("Song", "Band", "Words")}]""")
                request.url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        assertEquals(Lyrics.Unavailable, found(song))
        // Answering once the others have said they have none, its words come.
        busy = 5
        assertEquals("Words", words(song))

        // Saying it has none, it isn't asked again.
        fake.handler = { request: Request ->
            when {
                request.url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                request.url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        fake.requestedUrls.clear()
        assertEquals(Lyrics.None, found(MusicMetadata("Other", "Band")))
        assertEquals(1, fake.requestedUrls.count { it.startsWith("https://lrclib.net/") })
    }

    @Test
    fun aBusyOrMissingServiceSaysSoRatherThanClaimingThereAreNoWords() {
        // LRCLIB is often busy, and a lookup that failed is not a song without words.
        fake.handler = { throw IOException("offline") }
        assertEquals(Lyrics.Unavailable, found(MusicMetadata("Song", "Band")))
        // Asked again a few times, since LRCLIB turns away many lookups in a row when it's busy.
        assertEquals(5, fake.requestedUrls.count { it.startsWith("https://lrclib.net/") })

        // Busy for a few tries, then answering: the words still come.
        var busy = 3
        fake.handler = { request: Request ->
            if (request.url.host == "lrclib.net" && busy-- > 0) FakeSpotify.html(request, """{"message":"The server is busy","statusCode":503}""")
            else FakeSpotify.html(request, """[${answer("Song", "Band", "Words")}]""")
        }
        assertEquals("Words", words(MusicMetadata("Song", "Band")))

        respond("""[${answer("Song", "Band", "Words")}]""")
        fake.delayMillis = 300
        assertEquals(Lyrics.Unavailable, runBlocking { finder().lyricsOf(MusicMetadata("Song", "Band"), timeoutMs = 20L) })
        fake.delayMillis = 0

        // Its own error page isn't an answer either.
        respond("""{"message":"The server is busy","statusCode":503}""")
        assertEquals(Lyrics.Unavailable, found(MusicMetadata("Song", "Band")))

        respond("not json at all")
        assertEquals(Lyrics.Unavailable, found(MusicMetadata("Song", "Band")))
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun lrclibBusyIsAskedAgainAMomentLaterNotAtOnce() = kotlinx.coroutines.test.runTest {
        // LRCLIB busy all along: each try comes a pause after the one before, on the test's clock.
        val tries = mutableListOf<Long>()
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") {
                tries += testScheduler.currentTime
                FakeSpotify.html(request, """{"message":"The server is busy","statusCode":503}""")
            } else FakeSpotify.html(request, """{"results":[]}""")
        }
        val clock = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val finder = LyricsFinder(fake.inlineClient(), "test", clock, busyPauseMs = 1_000, matching = clock)
        assertEquals(Lyrics.Unavailable, finder.lyricsOf(MusicMetadata("Song", "Band")))
        assertEquals(listOf(0L, 1_000, 2_000, 3_000, 4_000), tries.distinct().take(5))
    }

    @Test
    fun wordsFoundAreKeptSoASongShownAgainNeedsNoLookup() {
        val file = File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }
        val kept = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        val timed = "[00:01.00] First\n[00:03.00] Second"
        respond("""[${answer("Song", "Band", "First\nSecond", timed)}]""")
        val first = runBlocking { kept.lyricsOf(MusicMetadata("Song", "Band")) }
        // Asked again, in another case, it comes from what was kept, timings and all.
        fake.handler = { throw IOException("offline") }
        assertEquals(first, runBlocking { kept.lyricsOf(MusicMetadata("song", "BAND")) })
        assertEquals(1, askedBesidesNetEase())

        // Kept on disk too, so they're there after the app starts again.
        val again = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        assertEquals(first, runBlocking { again.lyricsOf(MusicMetadata("Song", "Band")) })
        assertEquals(1, askedBesidesNetEase())

        // Neither a song without words nor one that couldn't be looked up is kept, so both are asked again.
        respond("[]")
        assertEquals(Lyrics.None, runBlocking { kept.lyricsOf(MusicMetadata("Quiet", "Band")) })
        fake.handler = { throw IOException("offline") }
        assertEquals(Lyrics.Unavailable, runBlocking { kept.lyricsOf(MusicMetadata("Quiet", "Band")) })
        assertEquals(Lyrics.Unavailable, runBlocking { kept.lyricsOf(MusicMetadata("Other", "Band")) })
        respond("""[${answer("Other", "Band", "Words")}]""")
        assertEquals("Words", (runBlocking { kept.lyricsOf(MusicMetadata("Other", "Band")) } as Lyrics.Found).words)
    }

    @Test
    fun offlineAnotherRecordingsKeptWordsShow() {
        val file = File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }
        val kept = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        respond("""[${answer("Song", "Band", "First\nSecond", "[00:01.00] First\n[00:03.00] Second")}]""")
        val first = runBlocking { kept.lyricsOf(MusicMetadata("Song", "Band", lengthMs = 200_000)) }
        // Played from another app, as another recording, with nothing reachable.
        fake.handler = { throw IOException("offline") }
        // They're timed for it, as long as its app said, which tells whether they can follow this one.
        val lent = (first as Lyrics.Found).copy(lengthMs = 200_000)
        assertEquals(lent, runBlocking { kept.lyricsOf(MusicMetadata("song", "BAND", lengthMs = 201_000, recordingId = "app:7")) })
        assertEquals(lent, runBlocking { kept.lyricsOf(MusicMetadata("Song", "Band", lengthMs = 400_000)) })
        // Its own words are as they were found.
        assertEquals(first, runBlocking { kept.lyricsOf(MusicMetadata("Song", "Band", lengthMs = 200_000)) })
        // Said to be another recording's, so they aren't shown as if they were this one's own.
        assertTrue(runBlocking { kept.firstLook(MusicMetadata("song", "BAND", lengthMs = 201_000, recordingId = "app:7")) }.fallback)
        // Not another song whose name starts the same.
        assertEquals(Lyrics.Unavailable, runBlocking { kept.lyricsOf(MusicMetadata("Song", "Ban")) })
        // Reachable, the recording's own are looked up.
        respond("""[${answer("Song", "Band", "Own words")}]""")
        assertEquals("Own words", (runBlocking { kept.lyricsOf(MusicMetadata("Song", "Band", lengthMs = 205_000)) } as Lyrics.Found).words)
    }

    /** Versions before kept a mark alone as words. */
    @Test
    fun aKeptSheetWithNothingSungIsLookedForAgain() {
        val cache = LookupCache(File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }, Dispatchers.Unconfined)
        val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
        respond("""[${answer("Song", "Band", "First\nSecond")}]""")
        for ((kept, shown) in listOf("♪" to "First\nSecond", "(x2)" to "First\nSecond", "" to "First\nSecond", "♪ La la" to "♪ La la")) {
            runBlocking { cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(song)}", """{"words":"$kept","lines":[[1000,"$kept"]]}""") }
            assertEquals(kept, shown, (runBlocking { finder.firstLook(song) }.lyrics as Lyrics.Found).words)
        }
        // Offline, a recording with words lends them, though one with none is nearer and newer.
        fake.handler = { throw IOException("offline") }
        for ((lengthMs, kept) in listOf(200_000L to "Third", 201_000L to "♪")) {
            runBlocking { cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(song.copy(lengthMs = lengthMs))}", """{"words":"$kept","lines":[]}""") }
        }
        assertEquals("Third", (runBlocking { finder.firstLook(song.copy(lengthMs = 201_500)) }.lyrics as Lyrics.Found).words)
    }

    @Test
    fun whatsLeftOutOfNetEasesWordsNowIsLeftOutOfOnesKeptBefore() {
        val file = File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }
        val cache = LookupCache(file, Dispatchers.Unconfined)
        val kept = { song: MusicMetadata, source: String ->
            val lines = org.json.JSONArray(listOf(listOf(0, "Song"), listOf(1_000, "Band"), listOf(2_000, "作词 : Someone"), listOf(4_000, "First"), listOf(9_000, ""), listOf(20_000, "Second"), listOf(25_000, "")))
            val words = org.json.JSONObject().put("words", "Song\nBand\n作词 : Someone\nFirst\n\nSecond").put("source", source).put("lines", lines)
            runBlocking { cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(song)}", words.toString()) }
        }
        kept(MusicMetadata("Song", "Band"), LyricsFinder.NETEASE)
        kept(MusicMetadata("Song", "Other band"), LyricsFinder.LRCLIB)
        fake.handler = { throw IOException("offline") }
        val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)

        // The heading and the credit go, and only the pause sung around stays.
        val netEase = runBlocking { finder.lyricsOf(MusicMetadata("Song", "Band")) } as Lyrics.Found
        assertEquals("First\n\nSecond", netEase.words)
        assertEquals(listOf(LyricLine(4_000, "First"), LyricLine(9_000, ""), LyricLine(20_000, "Second")), netEase.lines)
        // Words from anywhere else are kept as they are.
        val lrclib = runBlocking { finder.lyricsOf(MusicMetadata("Song", "Other band")) } as Lyrics.Found
        assertEquals("Song\nBand\n作词 : Someone\nFirst\n\nSecond", lrclib.words)
        assertEquals(7, lrclib.lines.size)
        assertEquals(emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun anEditionTagNamesNoOtherRecordingSoItsWordsAreTaken() {
        // The tag says which edition the words came from, not that they belong to another song.
        // One word on its own says too little to stand for a longer title, so a lone word is only
        // the whole title when the two titles are one once the tag is taken off: which is what
        // "Yesterday (2012 Remaster)" and "Yesterday" are.
        respond("""[${answer("Yesterday (2012 Remaster)", "The Beatles", "Yesterday's words")}]""")
        assertEquals("Yesterday's words", words(MusicMetadata("Yesterday", "The Beatles")))
        respond("""[${answer("Yesterday", "The Beatles", "Yesterday's words")}]""")
        assertEquals("Yesterday's words", words(MusicMetadata("Yesterday (2012 Remaster)", "The Beatles")))
    }

    @Test
    fun aSecondTrySucceedsWhereTheFirstWasBusy() {
        var calls = 0
        fake.handler = { request ->
            // Only LRCLIB's tries count: words with no timings are looked for elsewhere too.
            if (request.url.host == "lrclib.net") calls++
            if (calls == 1) throw IOException("offline")
            FakeSpotify.html(request, """[${answer("Song", "Band", "Words")}]""")
        }
        assertEquals(Lyrics.Found("Words", source = LyricsFinder.LRCLIB), found(MusicMetadata("Song", "Band")))
        // The second try, then once more for a timed copy of the words to time them by.
        assertEquals(3, calls)
    }

    /**
     * A Japanese song a music app names in Latin letters: LRCLIB and NetEase answer as given for each,
     * and iTunes knows it as 初恋 by 三田 寛子 when [ownNames].
     */
    private fun japaneseSong(lrclib: (String) -> String = { "[]" }, ownNames: Boolean = true, netEase: (String) -> String = { """{"result":{}}""" }, lyric: String = "", pureMusic: Boolean = false) {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, lrclib(url.queryParameter("track_name").orEmpty()))
                url.encodedPath == "/search" -> FakeSpotify.html(
                    request,
                    if (ownNames) """{"results":[{"trackId":7,"trackName":"Another Song","artistName":"Someone"},{"trackId":42,"trackName":"Hatsukoi","artistName":"三田 寛子"}]}""" else """{"results":[]}"""
                )
                url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"初恋","artistName":"三田 寛子"}]}""")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, netEase(url.queryParameter("s").orEmpty()))
                else -> FakeSpotify.html(request, """{"lrc":{"lyric":${quote(lyric)}},"pureMusic":$pureMusic}""")
            }
        }
    }

    private val hatsukoi = MusicMetadata("Hatsukoi", "Hiroko Mita")

    @Test
    fun aSongLrclibHasUnderItsOwnNamesIsFoundUnderThem() {
        japaneseSong(lrclib = { title -> if (title == "初恋") """[${answer("初恋", "三田 寛子", "五月雨は緑色")}]""" else "[]" })
        assertEquals(Lyrics.Found("五月雨は緑色", source = LyricsFinder.LRCLIB), found(hatsukoi))
        // The store that names it as music apps do, then the one in its own country, for that same recording.
        assertEquals(true, fake.requestedUrls.any { it.startsWith("https://itunes.apple.com/search?") && "country=us" in it })
        assertEquals(true, fake.requestedUrls.any { it == "https://itunes.apple.com/lookup?id=42&country=jp" })
    }

    /** LRCLIB's first answer gives way to a better one, whichever of the song's names it's under. */
    @Test
    fun wordsUnderTheSongsOwnNameAreBetteredAsAnyOthers() {
        fun timed(last: String) = "[00:30.00]夜の川を渡る\n[$last]灯りがひとつ"
        for ((seconds, plain, synced, givesWay) in listOf(
            listOf(200, "", timed("03:00.00"), false),
            listOf(260, "", timed("04:00.00"), true),
            listOf(200, "夜の川を渡る\n灯りがひとつ", "", true),
            listOf(200, "", "[00:30.00]kimi no koe ga kikoeru\n[03:00.00]boku wa zutto matte iru yo", true)
        )) for (onNetEase in listOf(true, false)) {
            val atHome = """[{"trackName":"初恋","artistName":"三田 寛子","duration":$seconds,"plainLyrics":${quote("$plain")},"syncedLyrics":${quote("$synced")}}]"""
            val songs = if (onNetEase) """{"id":1,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}],"duration":200000}""" else ""
            japaneseSong(lrclib = { if (it == "初恋") atHome else "[]" }, netEase = { """{"result":{"songs":[$songs]}}""" }, lyric = timed("03:01.00"))
            val source = if (onNetEase && givesWay == true) LyricsFinder.NETEASE else LyricsFinder.LRCLIB
            assertEquals("$seconds $plain $synced $onNetEase", source, (found(hatsukoi.copy(lengthMs = 200_000)) as Lyrics.Found).source)
        }
    }

    @Test
    fun untimedWordsGiveWayToOnesTimedUnderTheSongsOwnName() {
        val asPlayed = """[{"trackName":"Hatsukoi","artistName":"Hiroko Mita","duration":200,"plainLyrics":${quote("夜の川を渡る\n灯りがひとつ")}}]"""
        val latin = "[00:30.00]kimi no koe ga kikoeru\n[03:00.00]boku wa zutto matte iru yo"
        val atHome = """[{"trackName":"初恋","artistName":"三田 寛子","duration":200,"syncedLyrics":${quote(latin)}}]"""
        japaneseSong(
            lrclib = { if (it == "初恋") atHome else asPlayed },
            netEase = { """{"result":{"songs":[{"id":1,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}],"duration":200000}]}}""" },
            lyric = "[00:30.00]夜の川を渡る\n[03:01.00]灯りがひとつ"
        )
        val found = found(hatsukoi.copy(lengthMs = 200_000)) as Lyrics.Found
        assertEquals(LyricsFinder.LRCLIB to "kimi no koe ga kikoeru\nboku wa zutto matte iru yo", found.source to found.words)
    }

    @Test
    fun aStoresSongByNoOneIsNotTheOnePlaying() {
        for (artist in listOf("null", "\" \"", "\"\"")) {
            japaneseSong(lrclib = { title -> if (title == "初恋") """[${answer("初恋", "三田 寛子", "五月雨は緑色")}]""" else "[]" })
            val named = fake.handler
            fake.handler = { request ->
                if (request.url.encodedPath == "/search") FakeSpotify.html(request, """{"results":[{"trackId":42,"trackName":"Hatsukoi","artistName":$artist}]}""") else named(request)
            }
            assertEquals(artist, Lyrics.None, found(hatsukoi))
            assertFalse(artist, fake.requestedUrls.any { "/lookup" in it })
        }
    }

    @Test
    fun aRecordingItsOwnStoreGivesNoNameHasNoOtherNames() {
        for (nameless in listOf("""{"trackName":null,"artistName":"三田 寛子"}""", """{"trackName":"初恋","artistName":null}""")) {
            japaneseSong()
            val named = fake.handler
            fake.handler = { request -> if (request.url.encodedPath == "/lookup") FakeSpotify.html(request, """{"results":[$nameless]}""") else named(request) }
            assertEquals(nameless, Lyrics.None, found(hatsukoi))
            assertFalse(nameless, fake.requestedUrls.any { "null" in it })
        }
    }

    @Test
    fun aRecordingLrclibMarksInstrumentalUnderItsOwnNamesIsMarked() {
        // The store's own names are this very recording's, so their marks are as good as under the names given.
        japaneseSong(lrclib = { title -> if (title == "初恋") "[${instrumentalCopy("初恋", "三田 寛子")},${instrumentalCopy("初恋", "三田 寛子")}]" else "[]" })
        assertEquals(Lyrics.LikelyInstrumental, found(hatsukoi))
    }

    @Test
    fun aSongLrclibHasntComesFromNetEaseWithoutItsCredits() {
        val lrc = "[00:00.000] 作词 : 村下孝蔵\n[00:01.000] 作曲 : 村下孝蔵\n[00:16.000]五月雨は緑色\n[00:23.080]悲しくさせたよ"
        japaneseSong(
            netEase = { query -> if (query == "初恋 三田 寛子") """{"result":{"songs":[{"id":1,"name":"初恋","artists":[{"name":"村下孝蔵"}]},{"id":2,"name":"初恋","artists":[{"name":"三田寛子"}]}]}}""" else """{"result":{}}""" },
            lyric = lrc
        )
        assertEquals(
            Lyrics.Found("五月雨は緑色\n悲しくさせたよ", listOf(LyricLine(16_000, "五月雨は緑色"), LyricLine(23_080, "悲しくさせたよ")), source = LyricsFinder.NETEASE),
            found(hatsukoi)
        )
        // The words of its own singer's recording, not the namesake's.
        assertEquals(true, fake.requestedUrls.any { it.startsWith("https://music.163.com/api/song/lyric?id=2&") })
        assertEquals("https://music.163.com/", fake.requestHeaders.last { it.first == "Referer" }.second)
    }

    @Test
    fun theCreditsAndHeadingNetEaseOpensASongWithAreLeftOut() {
        val netEase = { _: String -> """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""" }
        val sung = listOf("五月雨は緑色", "Me : still here", "悲しくさせたよ")
        fun lrc(lines: List<String>) = lines.mapIndexed { index, line -> "[00:${10 + index}.000]$line" }.joinToString("\n")
        fun words(lines: List<String>) = Lyrics.Found(lines.joinToString("\n"), lines.mapIndexed { index, line -> LyricLine(10_000L + index * 1_000, line) }, source = LyricsFinder.NETEASE)
        // Credits in English, in Chinese for a Japanese song, a rap's own lyricist, then the song's name and its artist's.
        val opening = listOf("Producers: Someone", "Writers：A, B & C", "母帯工程師：Someone Else", "Rap作词 : 怜", "", "Vocal Directing Engineer: Them", "", "Hatsukoi", "", "Hiroko Mita")
        japaneseSong(netEase = netEase, lyric = lrc(opening + sung))
        assertEquals(words(sung).copy(lines = sung.mapIndexed { index, line -> LyricLine(20_000L + index * 1_000, line) }), found(hatsukoi))
        // Untimed, with the blank lines between them.
        japaneseSong(netEase = netEase, lyric = (opening + sung).joinToString("\n"))
        assertEquals(Lyrics.Found(sung.joinToString("\n"), source = LyricsFinder.NETEASE), found(hatsukoi))
        // Or both on one line, with what they're called in Chinese, and more credits after them.
        for (heading in listOf("Hatsukoi （初恋）-Hiroko Mita （三田寛子）", "Hiroko Mita - Hatsukoi")) {
            japaneseSong(netEase = netEase, lyric = lrc(listOf("作词 : 怜", "", heading, "Written by：A/B （C）") + sung))
            assertEquals(words(sung).copy(lines = sung.mapIndexed { index, line -> LyricLine(14_000L + index * 1_000, line) }), found(hatsukoi))
        }
        // A song that opens with its own name sings it.
        val named = listOf("Hatsukoi") + sung
        japaneseSong(netEase = netEase, lyric = lrc(named))
        assertEquals(words(named), found(hatsukoi))
        // Nor is a time, who sings a line, or a sentence before a colon, a credit.
        for (first in listOf("7:30 in the night", "Chorus : 五月雨は緑色", "I see the light: oh")) {
            japaneseSong(netEase = netEase, lyric = lrc(listOf(first) + sung))
            assertEquals(words(listOf(first) + sung), found(hatsukoi))
        }
    }

    @Test
    fun aNetEaseHeadingWithMoreAroundTheNamesIsLeftOut() {
        val sung = listOf("五月雨は緑色", "悲しくさせたよ")
        fun cleaned(title: String, vararg heading: String) =
            LyricsFinder.cleaned(Lyrics.Found((heading.toList() + sung).joinToString("\n"), source = LyricsFinder.NETEASE), MusicMetadata(title, "Hiroko Mita")).words
        val words = sung.joinToString("\n")
        // The name without what the store adds to it.
        assertEquals(words, cleaned("Hatsukoi (Remastered)", "Hatsukoi", "Hiroko Mita"))
        // The site's word for words, and a guest under it.
        assertEquals(words, cleaned("Hatsukoi", "Hiroko Mita - Hatsukoi lyrics", "（feat. Someone）"))
        // A name in Chinese with a rare character, which is two of Kotlin's.
        assertEquals(words, cleaned("Hatsukoi", "Hatsukoi - Hiroko Mita（𠮷田）"))
        // Names in Chinese whose brackets never close, with the guest and "Explicit", unspaced.
        assertEquals(words, cleaned("Hatsukoi (feat. Someone)", "Hatsukoi（feat.Someone（初恋（Explicit-HirokoMita（三田寛子"))
        // A sung line with both names in it is sung, and a guest without a heading isn't one.
        assertEquals((listOf("Hiroko Mita sings Hatsukoi") + sung).joinToString("\n"), cleaned("Hatsukoi", "Hiroko Mita sings Hatsukoi"))
        assertEquals((listOf("ft. Someone") + sung).joinToString("\n"), cleaned("Hatsukoi", "ft. Someone"))
    }

    @Test
    fun aHeadingThatWritesTheNamesInCompatibilityFormsIsLeftOut() {
        val sung = listOf("五月雨は緑色", "悲しくさせたよ")
        fun cleaned(song: MusicMetadata, heading: String) =
            LyricsFinder.cleaned(Lyrics.Found((listOf(heading) + sung).joinToString("\n"), source = LyricsFinder.NETEASE), song).words
        val words = sung.joinToString("\n")
        // "℃" is dropped in the credit and in the heading alike, and wide letters are narrow ones.
        assertEquals(words, cleaned(MusicMetadata("Hatsukoi", "℃-ute"), "℃-ute - Hatsukoi lyrics"))
        assertEquals(words, cleaned(MusicMetadata("Ｈａｔｓｕｋｏｉ", "Ｈｉｒｏｋｏ Ｍｉｔａ"), "Ｈｉｒｏｋｏ Ｍｉｔａ - Ｈａｔｓｕｋｏｉ"))
        // A tag in wide brackets is a tag, and the title's words are read narrow too, so a wide "Ｌｉｖｅ" is the heading's "Live".
        assertEquals(words, cleaned(MusicMetadata("Ｈａｔｓｕｋｏｉ（Ｌｉｖｅ）", "Ｈｉｒｏｋｏ Ｍｉｔａ"), "Ｈｉｒｏｋｏ Ｍｉｔａ - Ｈａｔｓｕｋｏｉ"))
        assertEquals(words, cleaned(MusicMetadata("Ｈａｔｓｕｋｏｉ (Ｌｉｖｅ)", "Ｈｉｒｏｋｏ Ｍｉｔａ"), "Ｈｉｒｏｋｏ Ｍｉｔａ - Ｈａｔｓｕｋｏｉ (Live)"))
    }

    @Test
    fun aHeadingIsLeftOutWhetherOrNotOneSideWritesASign() {
        val sung = listOf("五月雨は緑色", "悲しくさせたよ")
        fun cleaned(song: MusicMetadata, heading: String) =
            LyricsFinder.cleaned(Lyrics.Found((listOf(heading) + sung).joinToString("\n"), source = LyricsFinder.NETEASE), song).words
        val words = sung.joinToString("\n")
        // "™" and "℃" are signs, not the letters "TM" and "C", wherever they're written.
        assertEquals(words, cleaned(MusicMetadata("Hatsukoi", "Hiroko Mita"), "Hiroko Mita - Hatsukoi™ lyrics"))
        assertEquals(words, cleaned(MusicMetadata("Hatsukoi™", "Hiroko Mita"), "Hiroko Mita - Hatsukoi lyrics"))
        assertEquals(words, cleaned(MusicMetadata("100℃", "Hiroko Mita"), "Hiroko Mita - 100度 lyrics"))
        assertEquals(words, cleaned(MusicMetadata("Hatsukoi", "Hiroko Mita™"), "Hiroko Mita - Hatsukoi lyrics"))
    }

    @Test
    fun aHeadingOnItsOwnLinesWrittenWideIsLeftOutForANarrowCredit() {
        val sung = listOf("五月雨は緑色", "悲しくさせたよ")
        fun cleaned(vararg heading: String) =
            LyricsFinder.cleaned(Lyrics.Found((heading.toList() + sung).joinToString("\n"), source = LyricsFinder.NETEASE), MusicMetadata("Hatsukoi", "Hiroko Mita")).words
        val words = sung.joinToString("\n")
        // The name then the artist, the artist alone, and the name with the artist and a year under it.
        assertEquals(words, cleaned("Ｈａｔｓｕｋｏｉ", "Ｈｉｒｏｋｏ Ｍｉｔａ"))
        assertEquals(words, cleaned("Ｈｉｒｏｋｏ Ｍｉｔａ"))
        assertEquals(words, cleaned("Ｈａｔｓｕｋｏｉ", "Ｈｉｒｏｋｏ Ｍｉｔａ 1983"))
    }

    private val loudLines = "WE WALK WITH MIRA THROUGH THE NIGHT\nWE WAIT BY THE RIVER UNTIL DAWN"
    private val namedLines = "We walk\nWith Mira through the night\nWe wait by the river until dawn"
    private val recasedLines = "We walk with Mira through the night\nWe wait by the river until dawn"

    @Test
    fun wordsNetEaseAnswersWithNullAreNoWords() {
        onNetEase("""{"lrc":{"lyric":null},"yrc":{"lyric":null}}""") { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""") }
        assertNull(words(song))
    }

    @Test
    fun aNetEaseSheetWithNothingSungGivesWayToTheOther() {
        fun read(yrc: String, lrc: String): Lyrics {
            onNetEase("""{"yrc":{"lyric":${quote(yrc)}},"lrc":{"lyric":${quote(lrc)}}}""") { request ->
                FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
            }
            return found(song)
        }
        fun words(yrc: String, lrc: String) = (read(yrc, lrc) as Lyrics.Found).words
        val note = "[1000,900](1000,900,0)(x2)"
        val sung = "[1000,900](1000,900,0)Fly high"
        assertEquals("Fly on", words(note, "[00:01.00]Fly on"))
        assertEquals("Fly high", words(sung, "[00:01.00]Fly on"))
        assertEquals("Fly high", words(sung, "[00:01.00](x2)"))
        // With words in neither, there are none, and only a sheet that's all a mark says no one sings.
        assertEquals(Lyrics.None, read(note, "[00:01.00](x2)"))
        assertEquals(Lyrics.None, read(note, "[00:01.00][Instrumental]"))
        assertEquals(Lyrics.Instrumental, read("", "[00:01.00][Instrumental]"))
    }

    @Test
    fun aNetEaseLineTimedPastWhatANumberHoldsIsLeftOut() {
        val lines = listOf("[99999999999999999999,2000](0,500,0)Lost", "[1000,2000](1000,500,0)First (1500,500,0)line", "[4000,2000](99999999999999999999,500,0)Lost too")
        onNetEase("""{"yrc":{"lyric":${quote(lines.joinToString("\n"))}}}""") { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""") }
        assertEquals("First line", words(song))
    }

    @Test
    fun aNetEaseSheetTimedForTheSongComesBeforeOneSungPastItsEnd() {
        fun first(yrc: String, lrc: String, recordingMs: Long = 200_000): String? {
            onNetEase("""{"yrc":{"lyric":${quote(yrc)}},"lrc":{"lyric":${quote(lrc)}}}""", recordingMs) { request ->
                FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
            }
            return words(MusicMetadata("Song", "Band", lengthMs = 200_000))?.lines()?.first()
        }
        fun byWord(ms: Long) = "[10000,900](10000,900,0)Fly high\n[$ms,900]($ms,900,0)So high"
        val fits = "[00:10.00]Fly on\n[03:00.00]So on"
        assertEquals("Fly high", first(byWord(180_000), fits))
        assertEquals("Fly on", first(byWord(240_000), fits))
        // Neither fits, or the other has no times: word by word they're followed best.
        assertEquals("Fly high", first(byWord(240_000), "[00:10.00]Fly on\n[04:00.00]So on"))
        assertEquals("Fly high", first(byWord(240_000), "Fly on\nSo on"))
    }

    /** NetEase has the song, as [lyric] says, on a recording of [lengthMs]; elsewhere [others] answers. */
    private fun onNetEase(lyric: String, lengthMs: Long = 0, others: (Request) -> Response) {
        fake.handler = { request ->
            when {
                request.url.host != "music.163.com" -> others(request)
                request.url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":2,"name":"Song","duration":$lengthMs,"artists":[{"name":"Band"}]}]}}""")
                else -> FakeSpotify.html(request, lyric)
            }
        }
    }

    private val loudByWord = """{"yrc":{"lyric":${quote(loudLines.lines().mapIndexed { i, text ->
        "[${i * 10_000},9000]" + text.split(" ").mapIndexed { j, word -> "(${i * 10_000 + j * 500},500,0)$word " }.joinToString("")
    }.joinToString("\n"))}}}"""

    @Test
    fun capitalsBorrowNamesFromTheCopyAlreadyFetchedWithoutBorrowingLineStarts() {
        // LRCLIB's words have no timings, so they give way to NetEase's, in capitals, and are only a copy to learn from.
        var searches = 0
        onNetEase(loudByWord) { request ->
            if (request.url.host == "lrclib.net") {
                searches++
                FakeSpotify.html(request, "[${answer("Song", "Band", namedLines)}]")
            } else FakeSpotify.html(request, """{"results":[]}""")
        }
        val result = found(song) as Lyrics.Found
        assertEquals(recasedLines, result.words)
        assertEquals(result.words.lines(), result.lines.map { it.text.trim() })
        assertEquals("Mira ", result.lines.first().words[3].text)
        // Nothing more is asked for to learn it.
        assertEquals(1, searches)
        assertEquals(1, fake.requestedUrls.count { "/api/song/lyric" in it })
    }

    @Test
    fun capitalsBorrowNamesFromNetEaseWhenItIsntTheOneChosen() {
        val loud = loudLines.lines().mapIndexed { i, line -> "[00:${i + 10}.00]$line" }.joinToString("\n")
        val timed = namedLines.lines().mapIndexed { i, line -> "[00:${i + 10}.00]$line" }.joinToString("\n")
        onNetEase("""{"lrc":{"lyric":${quote(timed)}}}""") { request ->
            if (request.url.host == "lrclib.net") FakeSpotify.html(request, "[${answer("Song", "Band", loudLines, synced = loud)}]")
            else FakeSpotify.html(request, """{"results":[]}""")
        }
        val result = found(song) as Lyrics.Found
        assertEquals("lrclib", result.source)
        assertEquals(recasedLines, result.words)
    }

    @Test
    fun capitalsBorrowNamesFromYouTubeMusicWhenItIsntTheOneChosen() {
        everywhere("[]", youTubeMusicPage("We walk" to 1_000L, "With Mira through the night" to 12_000L, "We wait by the river until dawn" to 23_000L))
        val others = fake.handler
        onNetEase(loudByWord, others = others)
        val result = runBlocking { withYouTubeMusic().lyricsOf(song) } as Lyrics.Found
        assertEquals("netease", result.source)
        assertEquals(recasedLines, result.words)
    }

    @Test
    fun aCoverInCapitalsBorrowsNamesFromTheOriginalsCopies() {
        val cover = MusicMetadata("Song (In the Style of Band) [Karaoke Version]", "Ameritz Karaoke", lengthMs = 201_000)
        fake.handler = { request ->
            val asked = request.url.toString()
            when {
                request.url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                request.url.host == "lrclib.net" && "artist_name=Band" in asked -> FakeSpotify.html(request, "[${answer("Song", "Band", namedLines)}]")
                request.url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                request.url.encodedPath == "/api/search/get" && "Band" in asked ->
                    FakeSpotify.html(request, """{"result":{"songs":[{"id":2,"name":"Song","artists":[{"name":"Band"}]}]}}""")
                request.url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, loudByWord)
                else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
            }
        }
        val result = found(cover) as Lyrics.Found
        assertEquals("netease, the original's", result.source)
        assertEquals(recasedLines, result.words)
    }

    @Test
    fun capitalsWithNoOtherCopyStayInSentenceCase() {
        onNetEase(loudByWord) { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""") }
        assertEquals("We walk with mira through the night\nWe wait by the river until dawn", (found(song) as Lyrics.Found).words)
    }

    @Test
    fun halfTheMatchingLinesCannotOutvoteTwoDifferentWordBreaks() {
        val copy = Lyrics.Found("Bird song\nBird song\nBir d song")
        val chosen = Lyrics.Found("Birdsong")
        assertEquals(chosen, LyricsFinder.cleaned(chosen, song, listOf(copy)))
    }

    @Test
    fun repeatedOtherWordsCannotSupplySpacesForThisLine() {
        val text = "Birdsong"
        val copy = Lyrics.Found("Bird wing\nBird wing")
        assertEquals(text, LyricsFinder.cleaned(Lyrics.Found(text), song, listOf(copy)).words)
    }

    @Test
    fun aWholeCapitalSongAlsoNormalizesItsSingleWordLines() {
        val text = "WE WALK THROUGH THE NIGHT TOGETHER\nHELLO"
        val lines = text.lines().mapIndexed { index, line -> LyricLine(index * 1000L, line) }
        val result = LyricsFinder.cleaned(Lyrics.Found(text, lines), song)
        assertEquals("We walk through the night together\nHello", result.words)
        assertEquals(result.words.lines(), result.lines.map { it.text })
    }

    @Test
    fun capitalTimingLinesAreCleanedEvenWithoutPlainWords() {
        val result = LyricsFinder.cleaned(Lyrics.Found("", listOf(LyricLine(1000, "WE WALK THROUGH THE NIGHT"))), song)
        assertEquals("", result.words)
        assertEquals(listOf(LyricLine(1000, "We walk through the night")), result.lines)
    }

    @Test
    fun oneCopysCompoundWordPreferenceDoesNotOverrideTheChosenWords() {
        val text = "We wait in the staffroom\nWe lay out the tablecloth"
        val copy = Lyrics.Found("We wait in the staff room\nWe lay out the table cloth")
        assertEquals(text, LyricsFinder.cleaned(Lyrics.Found(text), song, listOf(copy, copy)).words)
    }

    @Test
    fun spelledOutAcronymsKeepTheirCapitalsBesideACapitalPhrase() {
        val text = "We stay at the Y M C A\nWe meet NASA tonight\nWe meet Mira AND WALK HOME"
        assertEquals("We stay at the Y M C A\nWe meet NASA tonight\nWe meet Mira and walk home",
            LyricsFinder.cleaned(Lyrics.Found(text), song).words)
    }

    @Test
    fun initialsAreNoCapitalPhrase() {
        // Each a letter and a stop, as spelled-out letters are: the line isn't in capitals.
        val text = "We meet J. R. tonight"
        assertEquals(text, LyricsFinder.cleaned(Lyrics.Found(text), song).words)
    }

    @Test
    fun aSongIsInCapitalsFromTwentyLettersNineInTenOfThemCapitals() {
        // One word a line, so no line has a capital phrase: only the song as a whole can be in capitals.
        fun cleaned(text: String) = LyricsFinder.cleaned(Lyrics.Found(text), song).words
        assertNotEquals("SUNSHINE\nEVERYWHERE\nOK", cleaned("SUNSHINE\nEVERYWHERE\nOK"))
        assertEquals("SUNSHINE\nEVERYWHERE\nO", cleaned("SUNSHINE\nEVERYWHERE\nO"))
        assertNotEquals("SUNSHINE\nEVERYWHEre\nOK", cleaned("SUNSHINE\nEVERYWHEre\nOK"))
        assertEquals("SUNSHINE\nEVERYWHere\nOK", cleaned("SUNSHINE\nEVERYWHere\nOK"))
    }

    @Test
    fun aCapitalPhraseCanStartALine() {
        assertEquals("Oh no I love you", LyricsFinder.cleaned(Lyrics.Found("OH NO I love you"), song).words)
    }

    @Test
    fun namesInCapitalsAreNoCapitalPhrase() {
        // Beside a word of one letter, spelled out, or in a list.
        for (text in listOf(
            "Down in LA I met her", "LA I love you", "So I MC tonight", "It's B-I-G P-O-P-P-A again", "Born in the U.S.A. OK then",
            "The FBI, CIA and the others", "The FBI, A CIA man"
        )) assertEquals(text, LyricsFinder.cleaned(Lyrics.Found(text), song).words)
        // A shouted phrase still is one, whatever is in it.
        for ((text, said) in listOf(
            "We sing\nMURDER, MURDER" to "We sing\nMurder, murder", "And I SAID I DO tonight" to "And I said I do tonight", "We sang OH, YEAH BABY tonight" to "We sang oh, yeah baby tonight",
            "We sang STOP I'M HERE tonight" to "We sang stop I'm here tonight", "The X-RAY IS on" to "The x-ray is on",
            "We go TO THE Y M C A tonight" to "We go to the y M C A tonight"
        )) assertEquals(said, LyricsFinder.cleaned(Lyrics.Found(text), song).words)
    }

    @Test
    fun aSongInCapitalsIsWrittenInItsOwnLanguagesSmallLetters() {
        fun cleaned(text: String) = LyricsFinder.cleaned(Lyrics.Found(text), song).words
        // Turkish has an I with a dot and one without, in small letters too.
        assertEquals("İkimiz bir ışık altında\nAdım adım yürüdük I", cleaned("İKİMİZ BİR IŞIK ALTINDA\nADIM ADIM YÜRÜDÜK I"))
        assertEquals("With you I sing in istanbul", cleaned("WITH YOU I SING IN İSTANBUL"))
        // Greek's last s of a word is another letter, which no word of one letter ends with.
        assertEquals("Ο κοσμος σου σ' αγαπα", cleaned("Ο ΚΟΣΜΟΣ ΣΟΥ Σ' ΑΓΑΠΑ"))
    }

    @Test
    fun nearlyCapitalCopiesCannotSupplyBrokenCapitals() {
        val text = "MESSAGE IN A BOTTLE\nMESSAGE IN A BOTTLe\nMESSAGE IN A BOTTLE"
        assertEquals("Message in a bottle\nMessage in a bottle\nMessage in a bottle",
            LyricsFinder.cleaned(Lyrics.Found(text), song).words)
    }

    @Test
    fun newSpacesDoNotSeparatePunctuationFromItsWord() {
        val text = "Blast off, we stay here\nRadio what is new?"
        val copy = Lyrics.Found(List(2) { "Blast off , we stay here\nRadio what is new ?" }.joinToString("\n"))
        assertEquals(text, LyricsFinder.cleaned(Lyrics.Found(text), song, listOf(copy)).words)
    }

    @Test
    fun savedSentenceCaseIsStillReadableOfflineDuringTheRefresh() {
        // Kept by the versions before, as each still holds words to show offline.
        for (version in listOf(15, 16)) {
            val file = File.createTempFile("lyrics-old-offline", ".json").apply { delete(); deleteOnExit() }
            val cache = LookupCache(file, Dispatchers.Unconfined)
            runBlocking { cache.put("$version\u0000${RecordingKey.of(song)}", """{"words":"We walk with mira through the night","lines":[],"provisional":false}""") }
            fake.handler = { throw IOException("offline") }
            val result = runBlocking { LyricsFinder(fake.client(), "test", cache = cache, busyPauseMs = 0).lyricsOf(song) } as Lyrics.Found
            assertEquals("$version", "We walk with mira through the night", result.words)
            file.delete()
        }
    }

    @Test
    fun savedSentenceCaseFromBeforeNameRestorationIsRefreshed() {
        val file = File.createTempFile("lyrics-old-case", ".json").apply { delete(); deleteOnExit() }
        val cache = LookupCache(file, Dispatchers.Unconfined)
        runBlocking {
            cache.put("15\u0000${RecordingKey.of(song)}", """{"words":"We walk with mira through the night","lines":[],"provisional":false}""")
            cache.save()
        }
        respond("[${answer("Song", "Band", "We walk with Mira through the night")}]")
        val finder = LyricsFinder(fake.client(), "test", cache = LookupCache(file, Dispatchers.Unconfined), busyPauseMs = 0)
        assertEquals("We walk with Mira through the night", (runBlocking { finder.lyricsOf(song) } as Lyrics.Found).words)
        file.delete()
    }

    @Test
    fun ownCapitalWordsWaitForLateCopiesWithoutLosingTheirTimings() {
        val named = "We walk with Mira through the night"
        everywhere("[${answer("Song", "Band", named)}]", youTubeMusicPage(named.uppercase() to 1000L))
        val others = fake.handler
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") Thread.sleep(100)
            others(request)
        }
        val video = song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        val result = runBlocking { withYouTubeMusic().firstLook(video) }
        assertTrue(result.final)
        assertEquals(named, (result.lyrics as Lyrics.Found).words)
        assertEquals(1000L, result.lyrics.lines.single().timeMs)
    }

    @Test
    fun aCapitalLineReadsLikeItsNeighborsAndKeepsTheirNames() {
        val text = "We walk with Mira through the night\nWE WALK WITH MIRA THROUGH THE NIGHT\nWe send NASA a message tonight"
        val found = Lyrics.Found(text, text.lines().mapIndexed { i, line ->
            LyricLine(i * 1000L, line, listOf(TimedWord(i * 1000L, line)))
        })
        val result = LyricsFinder.cleaned(found, song)
        val expected = "We walk with Mira through the night\nWe walk with Mira through the night\nWe send NASA a message tonight"
        assertEquals(expected, result.words)
        assertEquals(expected.lines(), result.lines.map { it.text })
        assertEquals(expected.lines(), result.lines.map { it.words.single().text })
        assertEquals(result, LyricsFinder.cleaned(result, song))
    }

    @Test
    fun spacingNeverChangesLettersPunctuationOrExistingWordBreaks() {
        fun clean(text: String, copy: String) = LyricsFinder.cleaned(Lyrics.Found(text), song, listOf(Lyrics.Found(copy))).words
        assertEquals("Send me a letter", clean("Sendme a letter", "Send me a letter\nSend me a letter"))
        assertEquals("Send me a letter", clean("Send me a letter", "Sendme a letter"))
        assertEquals("Sendme a letter", clean("Sendme a letter", "Send me a letter!"))
        assertEquals("Sendme a letter", clean("Sendme a letter", "Send me another letter"))
        assertEquals("", clean("", ""))
        assertEquals("五月雨は緑色", clean("五月雨は緑色", "五月雨は緑色"))
        assertEquals("Sendm e a letter", clean("Sendm e a letter", "Send me a le tter\nSend me a le tter"))
        assertEquals("Send\tme a letter", clean("Send\tme a letter", "Send me a letter"))
        assertEquals("Sendme a letter", clean("Sendme a letter", "Send me\na letter"))
    }

    @Test
    fun timedTextCanLearnItsSpacesFromItsOwnPlainWords() {
        assertEquals("Mira put on the red light", LyricsFinder.cleaned(Lyrics.Found("Mira PUT ON THE RED LIGHT"), song).words)
        val plain = "Send me a letter"
        val line = LyricLine(1000, "Sendme a letter", listOf(TimedWord(1000, "Sendme "), TimedWord(2000, "a letter")))
        val result = LyricsFinder.cleaned(Lyrics.Found(plain, listOf(line)), song)
        assertEquals(plain, result.lines.single().text)
        assertEquals(listOf(TimedWord(1000, "Send me "), TimedWord(2000, "a letter")), result.lines.single().words)
        assertEquals(plain, result.words)
    }

    @Test
    fun missingSpacesComeFromACopyWithTheSameLettersAndKeepWordTimes() {
        val line = LyricLine(1000, "SENDME A LETTER", listOf(TimedWord(1000, "SEND"), TimedWord(2000, "ME A LETTER")))
        val found = Lyrics.Found(line.text, listOf(line))
        val copy = Lyrics.Found("Send me a letter\nSend me a letter")
        val result = LyricsFinder.cleaned(found, song, listOf(copy))
        assertEquals("Send me a letter", result.words)
        assertEquals("Send me a letter", result.lines.single().text)
        assertEquals(listOf(TimedWord(1000, "Send"), TimedWord(2000, " me a letter")), result.lines.single().words)
        assertEquals(result, LyricsFinder.cleaned(result, song))
    }

    @Test
    fun restoredCapitalsKeepSplitWordTimingsAndSurviveCleaningAgain() {
        val text = "WE MEET MIRA BESIDE THE RIVER TONIGHT"
        val line = LyricLine(1000, text, listOf(TimedWord(1000, "WE MEET MI"), TimedWord(2000, "RA BESIDE THE RIVER TONIGHT")))
        val copy = Lyrics.Found("We meet Mira beside the river tonight")
        val result = LyricsFinder.cleaned(Lyrics.Found(text, listOf(line)), song, listOf(copy))
        assertEquals("We meet Mira beside the river tonight", result.words)
        assertEquals(result.words, result.lines.single().text)
        assertEquals(listOf(TimedWord(1000, "We meet Mi"), TimedWord(2000, "ra beside the river tonight")), result.lines.single().words)
        assertEquals(result, LyricsFinder.cleaned(result, song))
        assertEquals(copy, LyricsFinder.cleaned(copy, song, listOf(Lyrics.Found(text))))
        val plain = LyricsFinder.cleaned(Lyrics.Found(text), song, listOf(copy))
        assertEquals(result.words, plain.words)
        assertTrue(plain.lines.isEmpty())
    }

    @Test
    fun aSongInCapitalsReadsInSentenceCaseWordsAndAllAndItsSpacesBreak() {
        val nb = "\u00a0"
        fun line(ms: Long, vararg words: String) = LyricLine(ms, words.joinToString(nb), words.mapIndexed { i, word -> TimedWord(ms + i * 300L, if (i < words.size - 1) word + nb else word) })
        val lines = listOf(
            line(12_490, "THOUGH", "I'VE", "TRIED", "BEFORE.", "I'M", "HERE"),
            line(15_460, "OF", "THE", "FEELING", "I", "HAVE", "FOR", "HER"),
            line(17_980, "EVERY", "LITTLE", "THING", "SHE", "DOES", "IS", "MAGIC")
        )
        val found = LyricsFinder.cleaned(Lyrics.Found(lines.joinToString("\n") { it.text }, lines = lines, source = LyricsFinder.NETEASE), MusicMetadata("Every Little Thing She Does Is Magic", "The Police"))
        val said = listOf("Though I've tried before. I'm here", "Of the feeling I have for her", "Every little thing she does is magic")
        assertEquals(said, found.lines.map { it.text })
        assertEquals(said.joinToString("\n"), found.words)
        assertEquals(listOf("Though ", "I've ", "tried ", "before. ", "I'm ", "here"), found.lines[0].words.map { it.text })
        // A song that only shouts a line, any site's, keeps it as it is.
        val shout = listOf("Walking down the road", "HEY!", "Nobody calls me now")
        assertEquals(shout.joinToString("\n"), LyricsFinder.cleaned(Lyrics.Found(shout.joinToString("\n"), source = "lrclib"), MusicMetadata("Road", "Band")).words)
        // Nor does a song with no capitals to speak of change.
        assertEquals("五月雨は緑色", LyricsFinder.cleaned(Lyrics.Found("五月雨は緑色", source = "lrclib"), MusicMetadata("Satsuki", "Band")).words)
    }

    @Test
    fun aNameNetEaseHeadsASongWithAloneIsLeftOutWhenCreditsFollowIt() {
        val sung = listOf("Rain on the window", "Nobody calls")
        fun cleaned(song: MusicMetadata, vararg around: String, after: List<String> = emptyList()) =
            LyricsFinder.cleaned(Lyrics.Found((around.toList() + sung + after).joinToString("\n"), source = LyricsFinder.NETEASE), song).words
        val words = sung.joinToString("\n")
        // The name alone, then who wrote it, in any of the ways NetEase's contributors put it.
        assertEquals(words, cleaned(MusicMetadata("Calm Night", "The Band"), "CALM NIGHT", "words:Someone music:The Band"))
        assertEquals(words, cleaned(MusicMetadata("Calm Night", "The Band"), "CALM NIGHT", "（Some Writer / Another Writer）", "The Band（1972）"))
        assertEquals(words, cleaned(MusicMetadata("Calm Night", "The Band"), "\"Calm Night\"", "（Who is this, the night asks?）", "BY THEBANDOFFICIAL"))
        // A credit in Chinese with no colon, and the artist alone, as the first line.
        assertEquals(words, cleaned(MusicMetadata("Calm Night", "The Band"), "编曲 Someone"))
        assertEquals(words, cleaned(MusicMetadata("Calm Night", "The Band"), "The Band"))
        // The heading at both ends, the artist written with "And" for "+".
        assertEquals(words, cleaned(MusicMetadata("Calm Night", "Florence + the Band"), "Florence And The Band - Calm Night", after = listOf("Florence And The Band - Calm Night")))
        // What a contributor ends it with.
        for (end in listOf("END", "End", "THE END", "music...")) assertEquals(words, cleaned(MusicMetadata("Calm Night", "The Band"), after = listOf(end)))
        // The name alone, then the song, is sung.
        assertEquals((listOf("Calm Night") + sung).joinToString("\n"), cleaned(MusicMetadata("Calm Night", "The Band"), "Calm Night"))
        // A credit in English, the name and the artist with blank lines between them.
        assertEquals(words, cleaned(MusicMetadata("Calm Night", "The Band"), "Mixed by: Someone", "", "Calm Night", "", "The Band", ""))
        assertEquals(words, cleaned(MusicMetadata("Calm Night", "The Band"), "Mixed by: Someone", "", "Mastered by: Another"))
        // The name alone, a blank line, then the song, is sung too.
        assertEquals((listOf("Calm Night", "") + sung).joinToString("\n"), cleaned(MusicMetadata("Calm Night", "The Band"), "Calm Night", ""))
        // A year under the name is a note only beside the artist's name: with no artist known, it's sung.
        assertEquals((listOf("Calm Night", "Summer of 1985") + sung).joinToString("\n"), cleaned(MusicMetadata("Calm Night", ""), "Calm Night", "Summer of 1985"))
        // The names in Latin letters too, after those in Chinese, but nothing else in brackets.
        val sunny = MusicMetadata("晴天", "周杰伦")
        for (heading in listOf("晴天 - 周杰伦 (Jay Chou)", "晴天（Sunny Day）-周杰伦（Jay Chou", "周杰伦 (Jay Chou) - 晴天 (Explicit)"))
            assertEquals(heading, words, cleaned(sunny, heading))
        for (line in listOf("晴天 周杰伦 Jay Chou", "(Jay Chou) 晴天 - 周杰伦", "晴天 - 周杰伦 sings (Jay Chou)", "晴天 - 周杰伦 (ジェイ)", "晴天 - 周杰伦 (1979)"))
            assertEquals((listOf(line) + sung).joinToString("\n"), cleaned(sunny, line))
        assertEquals((listOf("Calm Night - The Band (Oh yeah)") + sung).joinToString("\n"), cleaned(MusicMetadata("Calm Night", "The Band"), "Calm Night - The Band (Oh yeah)"))
        // A song whose words are only its name keeps them.
        assertEquals("Calm Night", LyricsFinder.cleaned(Lyrics.Found("Calm Night", source = LyricsFinder.NETEASE), MusicMetadata("Calm Night", "The Band")).words)
    }

    @Test
    fun aNoteOnHowASongIsPlayedIsLeftOutOfItsWordsButSungWordsInBracketsStay() {
        val song = MusicMetadata("Message in a Bottle", "The Police")
        fun cleaned(vararg lines: String, source: String = LyricsFinder.NETEASE) =
            LyricsFinder.cleaned(Lyrics.Found(lines.joinToString("\n"), source = source), song).words
        // In either kind of bracket, with or without a space, after the words or on a line of its own.
        assertEquals("Sending out an sos\nA hundred", cleaned("Sending out an sos（repeat and fade）", "A hundred"))
        assertEquals("Sending out an sos\nA hundred", cleaned("Sending out an sos (repeat and fade)", "A hundred"))
        assertEquals("Sending out an sos\nA hundred", cleaned("Sending out an sos", "（Repeat and fade）", "A hundred"))
        assertEquals("Sending out an sos\n\nA hundred", cleaned("Sending out an sos", "(x2)", "", "A hundred"))
        // What other notes look like, from any site.
        for (note in listOf("(x2)", "(X2)", "(2x)", "（×4）", "(ｘ２)", "(Fade out)", "(fade-out)", "(Repeat to fade)", "(repeat chorus)", "(Repeat 2 times)", "(2 times)", "(Chorus x2)", "[Repeat and fade]", "【Fade out】")) {
            assertEquals("Sos\nA hundred", cleaned("Sos $note", "A hundred", source = "lrclib"))
        }
        // At the start, or between words, with the space it was set off by.
        assertEquals("Sending out an sos", cleaned("(x2) Sending out an sos"))
        assertEquals("Sending out an sos", cleaned("Sending (fade out) out an sos"))
        assertEquals("Sending out an sos", cleaned("Sending out (x2) (fade out) an sos"))
        // Sung words in brackets, and words a note could be but a singer says too.
        val sung = listOf(
            "(Every breath you take)", "I love you (I love you)", "Stayin' alive (ah, ah, ah, ah)", "Roar (repeat)", "Love me twice (twice)",
            "(repeat, repeat)", "(Repeat after me)", "Fade (fade away)", "(Again!)", "Time (2)", "Take it (out)", "Wait (in the dark)", "Roar (repeat!)", "Roar (...fade)", "(x)", "(fade)", "(fades)", "(times)", "()",
            "Sos (repeat and fade", "Sos repeat and fade)", "Sos repeat and fade"
        )
        assertEquals(sung.joinToString("\n"), cleaned(*sung.toTypedArray()))
        assertEquals(sung.joinToString("\n"), cleaned(*sung.toTypedArray(), source = "lrclib"))
    }

    @Test
    fun aNoteOnHowASongIsPlayedIsLeftOutOfTimedLinesAndWordsTimedOneByOneWithTheirTimes() {
        val song = MusicMetadata("Message in a Bottle", "The Police")
        fun word(ms: Long, text: String) = TimedWord(ms, text)
        val lines = listOf(
            LyricLine(1_000, "Just a castaway"),
            // The note apart from the words before it, and on a word with them.
            LyricLine(
                2_000, "Sending out an sos（repeat and fade）",
                listOf(word(2_000, "Sending "), word(2_300, "out "), word(2_600, "an "), word(2_900, "sos（repeat "), word(3_000, "and "), word(3_100, "fade）")), endMs = 3_500
            ),
            LyricLine(4_000, "Sending out an sos (x2)", listOf(word(4_000, "Sending "), word(4_300, "out "), word(4_600, "an "), word(4_900, "sos "), word(5_000, "(x2)")), endMs = 5_500),
            // A note first, then the words; a note that is all there is; and a pause, which stays.
            LyricLine(6_000, "(x2) Hello", listOf(word(6_000, "(x2) "), word(6_100, "Hello")), endMs = 6_900),
            LyricLine(7_000, "(fade out)", listOf(word(7_000, "(fade "), word(7_100, "out)"))),
            LyricLine(8_000, "（fade out）"),
            // Two notes before the words leave no space in front of them; a note after the first word only.
            LyricLine(10_000, "(x2) (fade out) Again", listOf(word(10_000, "(x2) "), word(10_100, "(fade "), word(10_200, "out) "), word(10_300, "Again"))),
            LyricLine(11_000, "Hello (x2)", listOf(word(11_000, "Hello "), word(11_100, "(x2)")), endMs = 11_500),
            // Lines whose text isn't their words joined are cut by their text.
            LyricLine(12_000, "Sos, again (x2)", listOf(word(12_000, "Sos,"), word(12_100, " (x2)"))),
            LyricLine(13_000, "Hello there", listOf(word(13_000, "Hello"), word(13_100, "there"))),
            // A note between words leaves its space with the word before.
            LyricLine(13_500, "Hello (x2) there", listOf(word(13_500, "Hello "), word(13_600, "(x2) "), word(13_700, "there"))),
            // A note first in the same word as the words after it.
            LyricLine(13_800, "(x2) Hello there", listOf(word(13_800, "(x2) Hello "), word(13_900, "there"))),
            LyricLine(14_000, ""),
            LyricLine(20_000, "I love you (I love you)", listOf(word(20_000, "I "), word(20_100, "love "), word(20_200, "you "), word(20_300, "(I "), word(20_400, "love "), word(20_500, "you)")))
        )
        val found = LyricsFinder.cleaned(Lyrics.Found(lines.joinToString("\n") { it.text }, lines, source = LyricsFinder.NETEASE), song)
        assertEquals(listOf("Just a castaway", "Sending out an sos", "Sending out an sos", "Hello", "Again", "Hello", "Sos, again", "Hello there", "Hello there", "Hello there", "", "I love you (I love you)"), found.lines.map { it.text })
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 6_000L, 10_000L, 11_000L, 12_000L, 13_000L, 13_500L, 13_800L, 14_000L, 20_000L), found.lines.map { it.timeMs })
        assertEquals("Just a castaway\nSending out an sos\nSending out an sos\nHello\nAgain\nHello\nSos, again\nHello there\nHello there\nHello there\n\nI love you (I love you)", found.words)
        assertEquals(listOf("Again"), found.lines[4].words.map { it.text })
        assertEquals(11_100L, found.lines[5].endMs)
        assertEquals(listOf("Hello"), found.lines[5].words.map { it.text })
        assertEquals(listOf("Sos,"), found.lines[6].words.map { it.text })
        assertEquals(listOf("Hello", "there"), found.lines[7].words.map { it.text })
        assertEquals(listOf("Hello ", "there"), found.lines[8].words.map { it.text })
        assertEquals(listOf("Hello ", "there"), found.lines[9].words.map { it.text })
        // The words keep their times and make up the line, as before.
        assertEquals(listOf("Sending ", "out ", "an ", "sos"), found.lines[1].words.map { it.text })
        assertEquals(listOf(2_000L, 2_300L, 2_600L, 2_900L), found.lines[1].words.map { it.timeMs })
        assertEquals(listOf("Sending ", "out ", "an ", "sos"), found.lines[2].words.map { it.text })
        // The line ends when its words do, where the note was timed apart from them; not guessed where it wasn't.
        assertEquals(listOf(3_500L, 5_000L, 6_900L), found.lines.slice(1..3).map { it.endMs })
        assertEquals(listOf("Hello"), found.lines[3].words.map { it.text })
        assertEquals(listOf(6_100L), found.lines[3].words.map { it.timeMs })
        for (line in found.lines.filter { it.words.isNotEmpty() && it.text.startsWith("Sos,").not() && it.text != "Hello there" }) assertEquals(line.text, line.words.joinToString("") { it.text })
        assertEquals(6, found.lines[11].words.size)
        // A different site's lines are cleaned the same.
        assertEquals("Hello", LyricsFinder.cleaned(Lyrics.Found("(x2) Hello", listOf(LyricLine(0, "(x2) Hello")), source = "lrclib"), song).lines.single().text)
    }

    @Test
    fun brokenTextIsMendedWhereItCanBe() {
        fun cleaned(words: String, source: String = LyricsFinder.NETEASE) = LyricsFinder.cleaned(Lyrics.Found(words, source = source), hatsukoi).words
        // An apostrophe stored escaped, and a lost character NetEase writes as 锟斤拷.
        assertEquals("Trouble is he's back again", cleaned("Trouble is he\\'s back again"))
        assertEquals("Don't look, I'm alright", cleaned("Don't锟斤拷锟斤拷look, I'm alright"))
        // Words NetEase has with apostrophes escaped have their commas as apostrophes, timed or not; one in a word stays.
        val commas = "Trouble is her only friend' and he\\'s back again\nDown' down' down'\nI'm watching you"
        val mended = "Trouble is her only friend, and he's back again\nDown, down, down,\nI'm watching you"
        assertEquals(mended, cleaned(commas))
        val timed = LyricsFinder.cleaned(Lyrics.Found(commas, commas.lines().mapIndexed { index, line -> LyricLine(index * 1_000L, line) }, source = LyricsFinder.NETEASE), hatsukoi)
        assertEquals(mended.lines(), timed.lines.map { it.text }.filter { it.isNotEmpty() })
        // With none escaped, an apostrophe ending a word is one.
        assertEquals("Goin' home", cleaned("Goin' home"))
        // UTF-8 read once as Latin-1 or Windows-1252, from any site, is read again right.
        assertEquals("El baraka daret aâlat\nIt’s mañana", cleaned("El baraka daret aÃ¢lat\nItâ€™s maÃ±ana", LyricsFinder.LRCLIB))
        // Words that only look so are left be.
        assertEquals("Ã la carte, Âme", cleaned("Ã la carte, Âme", LyricsFinder.LRCLIB))
    }

    @Test
    fun koreanWordsNetEaseKeepsGarbledAreNoWords() {
        val korean = "누군가 나를 좀 말려줘요\n어떻게 이렇게 당할수가 있나요"
        // As NetEase has some: the words' UTF-8 read as GBK.
        val garbled = String(korean.toByteArray(Charsets.UTF_8), charset("GBK"))
        val netEase = { _: String -> """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""" }
        japaneseSong(netEase = netEase, lyric = garbled)
        assertEquals(Lyrics.None, found(hatsukoi))
        // Chinese and Japanese words are words.
        for (words in listOf("五月雨は緑色\n悲しくさせたよ", "我们一起走过的路\n你还记得吗")) {
            japaneseSong(netEase = netEase, lyric = words)
            assertEquals(words, words(hatsukoi))
        }
    }

    @Test
    fun wordsAreGarbledKoreanOnlyWithEnoughChineseCharactersMostlyReadingBackAsKorean() {
        fun garbled(korean: String) = String(korean.toByteArray(Charsets.UTF_8), charset("GBK"))
        // Each pair of these syllables reads as 3 Chinese characters, and back as the 2 Korean ones.
        // 9 Chinese characters are too few to tell; 10 are enough, 6 of them reading back as Korean.
        assertFalse(readAsGbk(garbled("나나나다나라")))
        assertTrue(readAsGbk(garbled("나나나다나라") + "中"))
        // 4 of 10 reading back as Korean, the first and last syllables there are, is garbled; 4 of 11 isn't.
        assertTrue(readAsGbk(garbled("나가나힣") + "中文中文"))
        assertFalse(readAsGbk(garbled("나가나힣") + "中文中文中"))
        // The characters just past Korean's first and last syllables aren't Korean: 4 of 12 isn't garbled, where 5 would be.
        assertFalse(readAsGbk(garbled("나\uD7A4") + garbled("\uABFF나") + garbled("나나") + "中文中"))
    }

    @Test
    fun aCopyThatSaysNothingGivesWayToOneNearEnough() {
        val near = answer("Song (Remastered)", "Band", "", synced = "[00:01.00]Sung")
        fun taken(exact: String): Lyrics {
            fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[$exact,$near]" else "{}") }
            return found(MusicMetadata("Song", "Band"))
        }
        for ((plain, synced, wanted) in listOf(
            Triple("(x2)", "", "Sung"), Triple("", "[00:01.00](x2)", "Sung"), Triple("Own", "", "Own"), Triple("", "[00:01.00]Own", "Own")
        )) assertEquals("$plain $synced", wanted, (taken(answer("Song", "Band", plain, synced)) as Lyrics.Found).words)
        assertEquals(Lyrics.Instrumental, taken(instrumentalCopy()))
    }

    @Test
    fun anLrclibAnswerWithOnlyTheSongsNamesIsNoWords() {
        val header = "Artist: Hiroko Mita\nAlbum: First Album\nTitle: Hatsukoi"
        japaneseSong(lrclib = { title -> if (title == "Hatsukoi") """[${answer("Hatsukoi", "Hiroko Mita", header)}]""" else "[]" })
        assertEquals(Lyrics.None, found(hatsukoi))
        // Words under it are its words.
        japaneseSong(lrclib = { title -> if (title == "Hatsukoi") """[${answer("Hatsukoi", "Hiroko Mita", "$header\n五月雨は緑色")}]""" else "[]" })
        assertEquals("五月雨は緑色", words(hatsukoi))
        // Two of the names are a header too; one alone is a line like any.
        japaneseSong(lrclib = { title -> if (title == "Hatsukoi") """[${answer("Hatsukoi", "Hiroko Mita", "Artist: Hiroko Mita\nTitle: Hatsukoi\n五月雨は緑色")}]""" else "[]" })
        assertEquals("五月雨は緑色", words(hatsukoi))
        japaneseSong(lrclib = { title -> if (title == "Hatsukoi") """[${answer("Hatsukoi", "Hiroko Mita", "Title: Hatsukoi\n五月雨は緑色")}]""" else "[]" })
        assertEquals("Title: Hatsukoi\n五月雨は緑色", words(hatsukoi))
    }

    @Test
    fun aLyricsSitesAdIsLeftOut() {
        val ad = "{more Hiroko Mita lyrics at lyricsify.com/u/Someone}"
        // Found now.
        japaneseSong(lrclib = { title -> if (title == "初恋") """[${answer("初恋", "三田 寛子", "五月雨は緑色\n$ad")}]""" else "[]" })
        assertEquals(Lyrics.Found("五月雨は緑色", source = LyricsFinder.LRCLIB), found(hatsukoi))
        // Or kept from before, timed.
        val kept = Lyrics.Found("五月雨は緑色\n$ad", listOf(LyricLine(1_000, "五月雨は緑色"), LyricLine(2_000, ad)), source = LyricsFinder.LRCLIB)
        assertEquals(
            Lyrics.Found("五月雨は緑色", SyncedLyrics.withPauses(listOf(LyricLine(1_000, "五月雨は緑色"))), source = LyricsFinder.LRCLIB),
            LyricsFinder.cleaned(kept, hatsukoi)
        )
        // Words without one are kept as they are.
        val sung = Lyrics.Found("Meet me at the www\nsite.com is down", source = LyricsFinder.LRCLIB)
        assertSame(sung, LyricsFinder.cleaned(sung, hatsukoi))
    }

    @Test
    fun theCreditsNetEaseClosesASongWithAreLeftOut() {
        val netEase = { _: String -> """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""" }
        val credits = listOf("Lead Vocals : Hiroko Mita", "Recorded at Some Studio, and Another One", "", "Vocal, Rhythm, Synthesizer & String Arrangements : A Singer", "Published by A Publisher Limited", "Mastered at A Third Studio")
        // A sung line can look like one, and stays.
        val sung = listOf("五月雨は緑色", "Me : still here", "悲しくさせたよ")
        val lrc = (sung + "" + credits).mapIndexed { index, line -> "[00:${10 + index}.000]$line" }.joinToString("\n")
        japaneseSong(netEase = netEase, lyric = lrc)
        assertEquals(
            Lyrics.Found(sung.joinToString("\n"), sung.mapIndexed { index, line -> LyricLine(10_000L + index * 1_000, line) }, source = LyricsFinder.NETEASE),
            found(hatsukoi)
        )

        japaneseSong(netEase = netEase, lyric = (sung + credits).joinToString("\n"))
        assertEquals(Lyrics.Found(sung.joinToString("\n"), source = LyricsFinder.NETEASE), found(hatsukoi))

        // A duet's last lines, each with who sings it, are words.
        val duet = sung + listOf("Male : Stay with me", "Female : Never leave", "Both 2 : Together")
        japaneseSong(netEase = netEase, lyric = (duet + credits).joinToString("\n"))
        assertEquals(Lyrics.Found(duet.joinToString("\n"), source = LyricsFinder.NETEASE), found(hatsukoi))
        // One alone could be sung, but not who published it.
        japaneseSong(netEase = netEase, lyric = (sung + "Mastering : Someone").joinToString("\n"))
        assertEquals(Lyrics.Found((sung + "Mastering : Someone").joinToString("\n"), source = LyricsFinder.NETEASE), found(hatsukoi))
        for (publisher in listOf("SP：A Label", "OP : Another")) {
            japaneseSong(netEase = netEase, lyric = (sung + publisher).joinToString("\n"))
            assertEquals(Lyrics.Found(sung.joinToString("\n"), source = LyricsFinder.NETEASE), found(hatsukoi))
        }

        val byWord = (sung + credits).filter { it.isNotEmpty() }.mapIndexed { index, line -> "[${index * 1_000},900](${index * 1_000},900,0)$line" }.joinToString("\n")
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/api/search/get" -> FakeSpotify.html(request, netEase(""))
                "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":""},"yrc":{"lyric":${quote(byWord)}}}""")
                else -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
            }
        }
        assertEquals(sung, (found(hatsukoi) as Lyrics.Found).lines.map { it.text })
    }

    @Test
    fun moreLinesThanAnySongHasAreNoSongs() {
        fun read(kind: String, sheet: String): Lyrics {
            fake.handler = { request ->
                when (request.url.encodedPath) {
                    "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""")
                    "/api/song/lyric" -> FakeSpotify.html(request, """{"$kind":{"lyric":${quote(sheet)}}}""")
                    else -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
                }
            }
            return found(hatsukoi)
        }
        for ((kind, line) in listOf("lrc" to "Fly on", "lrc" to "[00:01.00]Fly on", "yrc" to "[1000,900](1000,900,0)Fly on")) {
            assertEquals(line, 10_000, (read(kind, List(10_000) { line }.joinToString("\n")) as Lyrics.Found).words.lines().size)
            assertEquals(line, Lyrics.None, read(kind, List(10_001) { line }.joinToString("\n")))
        }
        // Nor is a line sung that often, whose times aren't words either.
        assertEquals(Lyrics.None, read("lrc", "[00:01.00]".repeat(10_001) + "Fly on"))
    }

    @Test
    fun aClosingCreditNeedsNoSpaceBeforeItsColonAndATimeIsStillSung() {
        val netEase = { _: String -> """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""" }
        val sung = "五月雨は緑色"
        fun timed(lines: List<String>) = lines.mapIndexed { index, line -> "[00:${10 + index}.000]$line" }.joinToString("\n")
        // A player and a name, with either colon and no space around it, is still a closing credit.
        japaneseSong(netEase = netEase, lyric = timed(listOf(sung, "貝斯：Player One", "鼓:Player Two")))
        assertEquals(Lyrics.Found(sung, listOf(LyricLine(10_000, sung)), source = LyricsFinder.NETEASE), found(hatsukoi))
        // One such line can be sung, so it stays. The kanji is already the form Japan writes.
        japaneseSong(netEase = netEase, lyric = timed(listOf(sung, "貝斯：Player One")))
        assertEquals(
            Lyrics.Found("$sung\n貝斯：Player One", listOf(LyricLine(10_000, sung), LyricLine(11_000, "貝斯：Player One")), source = LyricsFinder.NETEASE),
            found(hatsukoi)
        )
        // Who played, with nothing sung before them, leaves no words: the first line is a credit like the rest.
        val players = listOf("Vocal, Rhythm, Synthesizer & String Arrangements : A Singer", "Lead Guitar And Backing Vocals : Another One")
        assertEquals("", LyricsFinder.cleaned(Lyrics.Found(players.joinToString("\n"), source = LyricsFinder.NETEASE), hatsukoi).words)
        // A time is a number before the colon, even two of them at the end.
        val times = listOf(sung, "7:30 in the night", "When it's 11:30 in the night")
        japaneseSong(netEase = netEase, lyric = timed(times))
        assertEquals(
            Lyrics.Found(times.joinToString("\n"), times.mapIndexed { index, line -> LyricLine(10_000L + index * 1_000, line) }, source = LyricsFinder.NETEASE),
            found(hatsukoi)
        )
        // Punctuation isn't who played, and neither is a colon with no label.
        val marks = listOf(sung, "???: still here", "!\u0021!: still here")
        japaneseSong(netEase = netEase, lyric = timed(marks))
        assertEquals(
            Lyrics.Found(marks.joinToString("\n"), marks.mapIndexed { index, line -> LyricLine(10_000L + index * 1_000, line) }, source = LyricsFinder.NETEASE),
            found(hatsukoi)
        )
        // The stamp's text is trimmed, so a colon with no label stays as a line.
        val blank = listOf(sung, ": Someone", ": Else")
        japaneseSong(netEase = netEase, lyric = timed(listOf(sung, " : Someone", "  : Else")))
        assertEquals(
            Lyrics.Found(blank.joinToString("\n"), blank.mapIndexed { index, line -> LyricLine(10_000L + index * 1_000, line) }, source = LyricsFinder.NETEASE),
            found(hatsukoi)
        )
    }

    @Test
    fun whatNetEaseOpensASongWithForAMomentIsntSung() {
        val netEase = { _: String -> """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""" }
        japaneseSong(netEase = netEase)
        // Timed word by word, a contributor's note first passes in 105 ms a word, far quicker than singing;
        // 150 ms a word is sung, and so is a quick line once the song has begun.
        val byWord = listOf(
            "[0,0](0,0,0) 作词 : Someone",
            "[1000,210](1000,105,0)Lucky (1105,105,0)guy",
            "[2000,300](2000,150,0)Hear (2150,150,0)me",
            "[3000,3000](3000,1500,0)I am woman, (4500,1500,0)hear me roar",
            "[7000,200](7000,100,0)Shayo (7100,100,0)shayo",
        ).joinToString("\n")
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/api/search/get" -> FakeSpotify.html(request, netEase(""))
                "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":""},"yrc":{"lyric":${quote(byWord)}}}""")
                else -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
            }
        }
        assertEquals(listOf("Hear me", "I am woman, hear me roar", "Shayo shayo"), (found(hatsukoi) as Lyrics.Found).lines.map { it.text }.filter { it.isNotEmpty() })
    }

    @Test
    fun whatNetEaseFillsASongsQuietPartsWithIsLeftOut() {
        val netEase = { _: String -> """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""" }
        // Its name in the intro, the parts' names, the artist's notes over two lines in a solo, and a dash at the end.
        val filler = listOf("♪三田寛子 - 初恋", "[Verse 1]", "五月雨は緑色", "【セルフライナーノーツ：上京後に", "書いた曲。】", "[Chorus: Someone]", "【A】悲しくさせたよ", "【Chorus】", "-")
        val sung = listOf("五月雨は緑色", "【A】悲しくさせたよ")
        japaneseSong(netEase = netEase, lyric = filler.mapIndexed { index, line -> "[00:${10 + index}.000]$line" }.joinToString("\n"))
        assertEquals(sung, (found(hatsukoi) as Lyrics.Found).lines.map { it.text })
        japaneseSong(netEase = netEase, lyric = filler.joinToString("\n"))
        assertEquals(Lyrics.Found(sung.joinToString("\n"), source = LyricsFinder.NETEASE), found(hatsukoi))
        val byWord = filler.mapIndexed { index, line -> "[${index * 1_000},900](${index * 1_000},900,0)$line" }.joinToString("\n")
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/api/search/get" -> FakeSpotify.html(request, netEase(""))
                "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":""},"yrc":{"lyric":${quote(byWord)}}}""")
                else -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
            }
        }
        assertEquals(sung, (found(hatsukoi) as Lyrics.Found).lines.map { it.text })
        // A note never closed may be words after all, so it's left be.
        japaneseSong(netEase = netEase, lyric = listOf("五月雨は緑色", "【open", "悲しくさせたよ").joinToString("\n"))
        assertEquals(Lyrics.Found("五月雨は緑色\n【open\n悲しくさせたよ", source = LyricsFinder.NETEASE), found(hatsukoi))
    }

    /** Made-up lines, as NetEase keeps a song's words timed a line at a time: accents and all. */
    private val accentedLines = "[00:10.00]Aquí estoy, niño\n[00:14.00]La canción, MAMÁ\n[00:18.00]Si me ves, sí\n[00:22.00]Está o ésta"

    /** The same lines timed word by word, as NetEase keeps them on some songs: each accented letter left out or written plain (report 190). */
    private fun lostAccents(first: String = "nio") = listOf(
        "[10000,3000](10000,600,0)Aqu (10600,600,0)estoy, (11200,600,0)$first",
        "[14000,3000](14000,600,0)La (14600,600,0)cancion, (15200,600,0)MAMA",
        "[18000,3000](18000,600,0)Si (18600,600,0)me (19200,600,0)ves, (19800,600,0)si",
        "[22000,3000](22000,600,0)Esta (22600,600,0)o (23200,600,0)esta"
    ).joinToString("\n")

    private fun netEaseLostAccents(byWord: String = lostAccents(), lines: String = accentedLines) =
        onNetEase("""{"lrc":{"lyric":${quote(lines)}},"yrc":{"lyric":${quote(byWord)}}}""") { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
        }

    private fun netEaseSpellingLines(lrc: String, vararg yrc: String) =
        netEaseSpellingLinesAt(lrc, *yrc.mapIndexed { index, line -> (10_000 + index * 4_000) to line }.toTypedArray())

    private fun netEaseSpellingLinesAt(lrc: String, vararg yrc: Pair<Int, String>) {
        val stamped = yrc.map { (start, line) ->
            "[$start,3000]" + line.split(' ').mapIndexed { word, text -> "(${start + word * 300},300,0)$text" }.joinToString(" ")
        }.joinToString("\n")
        netEaseLostAccents(stamped, lrc)
    }

    @Test
    fun netEaseSpellsTheSameWordPlainOrAccentedWhereItIsSung() {
        netEaseSpellingLines("[00:10.00]Si llamas voy\n[00:14.00]Hoy digo que sí", "Si llamas voy", "Hoy digo que si")
        assertEquals("Si llamas voy\nHoy digo que sí", words(song))
    }

    /** One word that could stand for each of a song's would make them fill the memory. */
    @Test
    fun netEasesWordLongerThanAnyIsPutInNoWordsPlace() {
        fun spelled(accents: Int): String? {
            netEaseSpellingLines("[00:10.00]${"é".repeat(accents)}a la la", "a la la")
            return words(song)
        }
        assertEquals("é".repeat(99) + "a la la", spelled(99))
        assertEquals("a la la", spelled(100))
    }

    @Test
    fun netEaseTakesTheAccentFromItsOwnPlaceInTheLine() {
        netEaseSpellingLines("[00:10.00]Por acá está la llave, y ésta la llevo", "Por aca esta la llave, y esta la llevo")
        val found = found(song) as Lyrics.Found
        assertEquals("Por acá está la llave, y ésta la llevo", found.words)
        assertEquals(TimedWord(10_600, "está "), found.lines.single().words[2])
        assertEquals(TimedWord(11_800, "ésta "), found.lines.single().words[6])
    }

    @Test
    fun netEaseLeavesAnAmbiguousWordPlainWhenLineBreaksDiffer() {
        // The one-word line can't be paired. The song uses both spellings, so the word stays as timed.
        netEaseSpellingLines(
            "[00:10.00]Si cae la\n[00:14.00]noche digo sí al viento",
            "Si cae la noche digo", "si", "al viento"
        )
        val found = found(song) as Lyrics.Found
        assertEquals("Si cae la noche digo\nsi\nal viento", found.words)
        assertEquals(listOf(TimedWord(14_000, "si")), found.lines[1].words)
    }

    @Test
    fun netEaseUsesTheSongWideRuleWhenATimedLineCannotPlaceTheWord() {
        // No paired word gives a spelling, but "côté" is the only possible spelling in the song.
        netEaseSpellingLines(
            "[00:10.00]Je garde le code ce soir\n[00:14.00]Je garde le coffre ce soir\n[00:18.00]Tu regardes le côté ce matin",
            "Je garde le cote ce soir"
        )
        assertEquals("Je garde le côté ce soir", words(song))
        // With more than one possible spelling, words from unpaired lines can't decide.
        netEaseSpellingLines(
            "[00:10.00]Mets le code en haut\n[00:14.00]Mets le coffre en bas\n[00:18.00]Mets le côté en biais\n[00:22.00]Il est coté",
            "Mets le cote en place donc"
        )
        assertEquals("Mets le cote en place donc", words(song))
    }

    @Test
    fun netEaseRepairsAnAccentEvenWhenOtherLinesShareItsNeighbors() {
        netEaseSpellingLines("[00:10.00]Ven aquí conmigo\n[00:14.00]Ven ya conmigo", "Ven aqui conmigo", "Ven ya conmigo")
        assertEquals("Ven aquí conmigo\nVen ya conmigo", words(song))
        netEaseSpellingLines("[00:10.00]Sí señor yo voy\n[00:14.00]Si vienes yo voy", "Si senor yo voy", "Si vienes yo voy")
        assertEquals("Sí señor yo voy\nSi vienes yo voy", words(song))
    }

    @Test
    fun netEaseKeepsThePlainSpellingFromItsOwnLine() {
        val lrc = "[00:10.00]Digo que si voy\n[00:14.00]Digo que sí voy"
        netEaseSpellingLines(lrc, "Repito que si voy")
        assertEquals("Repito que si voy", words(song))
        netEaseSpellingLines(lrc, "Digo que si voy")
        assertEquals("Digo que si voy", words(song))
    }

    @Test
    fun netEaseCanPairThreeWordsEvenWhenTheSameNeighborsFitBothSpellings() {
        netEaseSpellingLines("[00:10.00]Dime sí voy\n[00:14.00]Siempre dime si voy ahora", "Dime si voy")
        assertEquals("Dime sí voy", words(song))
    }

    @Test
    fun netEaseUsesThePairedLineEvenWhenOneWordIsMissing() {
        netEaseSpellingLines("[00:10.00]Que sí voy\n[00:14.00]Dime que si no voy", "Que si voy", "Dime que si voy")
        assertEquals("Que sí voy\nDime que si voy", words(song))
        // Keep the spelling at the place it is sung, even after the missing word and with different line times.
        netEaseSpellingLines("[00:10.720]Te digo ahora sí voy\n[00:14.00]Si vienes", "Te digo si voy")
        assertEquals("Te digo sí voy", words(song))
        netEaseSpellingLines("[00:10.00]Ahora te digo sí voy\n[00:14.00]Si vienes", "Te digo si voy")
        assertEquals("Te digo sí voy", words(song))
        netEaseSpellingLines("[00:10.00]Dime que sí voy ahora\n[00:14.00]Canta que si voy", "Dime que si voy")
        assertEquals("Dime que sí voy", words(song))
    }

    @Test
    fun netEaseKeepsEachRepeatedLineSpelledAsItIsSungEvenWithAMissingWord() {
        netEaseSpellingLines(
            "[00:10.00]Dime que sí voy ahora\n[00:14.00]Dime que si no voy ahora",
            "Dime que si voy ahora", "Dime que si voy ahora"
        )
        assertEquals("Dime que sí voy ahora\nDime que si voy ahora", words(song))
        netEaseSpellingLines(
            "[00:10.00]Dime que si no voy ahora\n[00:14.00]Dime que sí voy ahora",
            "Dime que si voy ahora", "Dime que si voy ahora"
        )
        assertEquals("Dime que si voy ahora\nDime que sí voy ahora", words(song))
        netEaseSpellingLines("[00:10.00]Dime si voy\n[00:14.00]Dime sí voy", "Dime si voy", "Dime si voy")
        assertEquals("Dime si voy\nDime sí voy", words(song))
        netEaseSpellingLinesAt(
            "[00:10.00]Dime que sí voy ahora\n[00:14.00]Dime que si no voy ahora",
            14_500 to "Dime que si voy ahora"
        )
        assertEquals("Dime que si voy ahora", words(song))
    }

    @Test
    fun netEasePairsCloseRepeatsInOrderDespiteASteadyOffset() {
        netEaseSpellingLinesAt("[00:09.80]Dime sí voy\n[00:10.60]Dime si voy", 9_200 to "Dime si voy", 10_000 to "Dime si voy")
        assertEquals("Dime sí voy\nDime si voy", words(song))
        netEaseSpellingLinesAt("[00:09.80]Dime si voy\n[00:10.60]Dime sí voy", 9_200 to "Dime si voy", 10_000 to "Dime si voy")
        assertEquals("Dime si voy\nDime sí voy", words(song))
    }

    @Test
    fun netEasePairsCloseRepeatsAtTheOneSecondBoundary() {
        netEaseSpellingLinesAt("[00:10.20]Dime sí voy\n[00:11.00]Dime si voy", 9_200 to "Dime si voy", 10_000 to "Dime si voy")
        assertEquals("Dime sí voy\nDime si voy", words(song))
    }

    @Test
    fun netEaseDoesNotReuseALineAcrossThreeRepeats() {
        netEaseSpellingLinesAt(
            "[00:09.80]Dime sí voy\n[00:10.60]Dime si voy\n[00:11.40]Dime sí voy",
            9_200 to "Dime si voy", 10_000 to "Dime si voy", 10_800 to "Dime si voy"
        )
        assertEquals("Dime sí voy\nDime si voy\nDime sí voy", words(song))
    }

    @Test
    fun netEasePairsCloseRepeatsInOrderDespiteAnExtraTimedLine() {
        netEaseSpellingLinesAt(
            "[00:09.80]Dime sí voy\n[00:10.60]Dime si voy",
            9_200 to "Dime si voy", 9_600 to "Todos quieren bailar", 10_000 to "Dime si voy"
        )
        assertEquals("Dime sí voy\nTodos quieren bailar\nDime si voy", words(song))
    }

    @Test
    fun netEaseDoesNotPairAcrossAnEarlierMatchWhenALineIsMissing() {
        netEaseSpellingLinesAt(
            "[00:09.80]Dime sí voy\n[00:10.25]Canta la luna\n[00:10.60]Dime si voy",
            9_800 to "Canta la luna", 10_000 to "Dime si voy"
        )
        assertEquals("Canta la luna\nDime si voy", words(song))
    }

    @Test
    fun netEaseLeavesBothRepeatsPlainWhenEitherCouldUseTheOnlyPair() {
        netEaseSpellingLinesAt(
            "[00:10.00]Dime sí voy\n[00:14.00]Si vienes hoy",
            9_600 to "Dime si voy", 10_400 to "Dime si voy"
        )
        assertEquals("Dime si voy\nDime si voy", words(song))
    }

    @Test
    fun netEaseLeavesATiePlainWithOnlyOneEligibleLine() {
        // "Si vienes" supplies the plain spelling but is too short to be a partner.
        netEaseSpellingLinesAt(
            "[00:10.00]Dime sí voy\n[00:14.00]Si vienes",
            9_600 to "Dime si voy", 10_400 to "Dime si voy"
        )
        assertEquals("Dime si voy\nDime si voy", words(song))
    }

    @Test
    fun netEasePairsRepeatsDespiteATimestampOnlyLine() {
        netEaseSpellingLines(
            "[00:10.00]Dime que sí voy ahora\n[00:12.00]\n[00:14.00]Dime que si no voy ahora",
            "Dime que si voy ahora", "Dime que si voy ahora"
        )
        assertEquals("Dime que sí voy ahora\nDime que si voy ahora", words(song))
    }

    @Test
    fun netEasePairsRepeatsDespiteAnExtraSungLine() {
        netEaseSpellingLines(
            "[00:10.00]Dime que sí voy ahora\n[00:12.00]Ahora todos juntos\n[00:14.00]Dime que si no voy ahora",
            "Dime que si voy ahora", "Dime que si voy ahora"
        )
        assertEquals("Dime que sí voy ahora\nDime que si voy ahora", words(song))
    }

    @Test
    fun netEasePairsRepeatsDespiteATimedAdLib() {
        netEaseSpellingLinesAt(
            "[00:10.00]Dime que sí voy ahora\n[00:14.00]Dime que si no voy ahora",
            10_000 to "Dime que si voy ahora", 12_000 to "Oh sigo cantando", 14_000 to "Dime que si voy ahora"
        )
        assertEquals("Dime que sí voy ahora\nOh sigo cantando\nDime que si voy ahora", words(song))
    }

    @Test
    fun netEasePairsRepeatsAfterAnEarlierLineSplits() {
        netEaseSpellingLinesAt(
            "[00:10.00]Yo sigo la luz al viento\n[00:14.00]Dime que sí voy ahora\n[00:18.00]Dime que si no voy ahora",
            10_000 to "Yo sigo la luz", 12_000 to "al viento", 14_000 to "Dime que si voy ahora", 18_000 to "Dime que si voy ahora"
        )
        assertEquals("Yo sigo la luz\nal viento\nDime que sí voy ahora\nDime que si voy ahora", words(song))
    }

    @Test
    fun netEaseDoesNotShiftRepeatsWhenOneLineIsMissingAndAnotherIsAdded() {
        netEaseSpellingLinesAt(
            "[00:10.00]Dime que sí voy ahora\n[00:14.00]Dime que si voy ahora\n[00:18.00]Seguimos por la calle",
            14_000 to "Dime que si voy ahora", 18_000 to "Seguimos por la calle", 22_000 to "Hasta que salga el sol"
        )
        assertEquals("Dime que si voy ahora\nSeguimos por la calle\nHasta que salga el sol", words(song))
    }

    @Test
    fun netEasePairsOnlyWithinOneSecond() {
        netEaseSpellingLines("[00:09.000]Dime que sí voy\n[00:14.00]Si vienes a casa", "Dime que si voy")
        assertEquals("Dime que sí voy", words(song))
        netEaseSpellingLines("[00:08.999]Dime que sí voy\n[00:14.00]Si vienes a casa", "Dime que si voy")
        assertEquals("Dime que si voy", words(song))
    }

    @Test
    fun netEaseDoesNotBreakATieBetweenEquallyNearLines() {
        netEaseSpellingLines("[00:09.50]Dime que sí voy\n[00:10.50]Dime que si no voy", "Dime que si voy")
        assertEquals("Dime que si voy", words(song))
        netEaseSpellingLines("[00:09.50]Dime que si no voy\n[00:10.50]Dime que sí voy", "Dime que si voy")
        assertEquals("Dime que si voy", words(song))
        // A tie at one time does not rule out a different line that's closer.
        netEaseSpellingLines(
            "[00:09.80]Dime que si voy\n[00:09.80]Dime que sí voy\n[00:10.05]Dime que sí voy ahora",
            "Dime que si voy"
        )
        assertEquals("Dime que sí voy", words(song))
    }

    @Test
    fun netEaseUsesTheNearestCompatibleLine() {
        netEaseSpellingLines(
            "[00:09.10]Dime que sí voy\n[00:10.00]Todos vamos detrás de la puerta\n" +
                "[00:10.40]Dime que si no voy\n[00:10.80]Dime que sí voy",
            "Dime que si voy"
        )
        assertEquals("Dime que si voy", words(song))
    }

    @Test
    fun netEaseUsesTheSongWideRuleWhenItsLineCopyHasNoTimes() {
        netEaseSpellingLines("Dime que sí voy\nDime que si voy\nVen aquí", "Dime que si voy", "Dime que si voy", "Ven aqui")
        assertEquals("Dime que si voy\nDime que si voy\nVen aquí", words(song))
    }

    @Test
    fun netEaseUsesThePairedLineWhenOnlyTheTimedCopyHasAnExtraWord() {
        netEaseSpellingLines(
            "[00:10.00]Seguro canta que sí voy hoy\n[00:14.00]Dime si voy",
            "Seguro canta que si voy hoy", "Dime que si voy"
        )
        assertEquals("Seguro canta que sí voy hoy\nDime que si voy", words(song))
    }

    @Test
    fun netEaseDoesNotPairALineWhenSkippingOneWordStillLeavesADifference() {
        netEaseSpellingLines(
            "[00:10.00]Ahora dime sí voy mañana\n[00:14.00]Si vienes te espero",
            "Dime si voy ahora"
        )
        assertEquals("Dime si voy ahora", words(song))
    }

    @Test
    fun netEaseRestoresAnAccentAfterAnExtraWordInTheTimedLine() {
        val lrc = "[00:10.00]Dime sí voy\n[00:14.00]Si vienes ahora"
        netEaseSpellingLines(lrc, "Dime ahora si voy")
        assertEquals("Dime ahora sí voy", words(song))
        netEaseSpellingLines(lrc, "Dime ahora si salgo")
        assertEquals("Dime ahora si salgo", words(song))
    }

    @Test
    fun netEasePairsEqualLengthLinesOnlyWhenEnoughOtherWordsMatch() {
        val lrc = "[00:10.00]Dime que sí voy ahora\n[00:14.00]Si vienes te espero"
        // The first word differs, but the rest of the line agrees.
        netEaseSpellingLines(lrc, "Cuenta que si voy ahora")
        assertEquals("Cuenta que sí voy ahora", words(song))
        netEaseSpellingLines(lrc, "Cuenta que si vuelvo ahora")
        assertEquals("Cuenta que si vuelvo ahora", words(song))
        // With a different word in a three-word line, only two words agree.
        netEaseSpellingLines("[00:10.00]Dime sí voy\n[00:14.00]Si vienes ahora", "Cuenta si voy")
        assertEquals("Cuenta si voy", words(song))
    }

    @Test
    fun netEaseDoesNotPairALineWhenItCannotPlaceTheMissingWord() {
        netEaseSpellingLines("[00:10.00]Digo que sí si voy ahora", "Digo que si voy ahora")
        assertEquals("Digo que si voy ahora", words(song))
    }

    @Test
    fun netEasePairsTheLineWhenAWordNextToTheAccentDiffers() {
        netEaseSpellingLines("[00:10.00]Seguro canta que sí voy hoy\n[00:14.00]Dime que si salgo", "Dime que si voy")
        assertEquals("Dime que si voy", words(song))
        // The word at the mismatch cannot supply a spelling. The song-wide rule still can.
        netEaseSpellingLines("[00:10.00]Dime que salgo hoy\n[00:14.00]Mañana voy aquí", "Dime que aqui hoy")
        assertEquals("Dime que aquí hoy", words(song))
    }

    @Test
    fun netEasePrefersTheNearestLineEvenWhenAnotherMatchesExactly() {
        netEaseSpellingLines(
            "[00:10.00]Dime que si no voy ahora\n[00:14.00]Dime que sí voy ahora\n[00:18.00]Dice que si voy ahora",
            "Dime que si voy ahora"
        )
        assertEquals("Dime que si voy ahora", words(song))
    }

    @Test
    fun netEaseDoesNotUseAMatchAtADifferentTime() {
        netEaseSpellingLines(
            "[00:10.00]Nada cambia por la noche\n[00:14.00]Dime sí voy\n[00:18.00]Hoy dime si voy otra vez",
            "Dime si voy", "Nada cambia por la noche", "Hoy dime si voy otra vez"
        )
        assertEquals("Dime si voy\nNada cambia por la noche\nHoy dime si voy otra vez", words(song))
        netEaseSpellingLines("[00:10.00]Si voy\n[00:14.00]Dime sí voy", "Dime si voy", "Si voy")
        assertEquals("Dime si voy\nSi voy", words(song))
    }

    @Test
    fun netEaseLeavesTheTimedWordsAloneIfEitherCopyHasTooManyWords() {
        val fill = "la ".repeat(2_046)
        val timed = "[10000,3000](10000,600,0)Ven (10600,600,0)aqui"
        netEaseLostAccents(timed, "[00:10.00] ${fill}Ven aquí")
        assertEquals("Ven aquí", words(song))
        netEaseLostAccents(timed, "[00:10.00] ${fill}Ven aquí hoy")
        assertEquals("Ven aqui", words(song))

        // These words are in one stamped piece, so the limit counts words, not stamps.
        netEaseLostAccents("[10000,3000](10000,600,0)${fill}Ven aqui hoy", "[00:10.00]Ven aquí")
        assertEquals("${fill}Ven aqui hoy", words(song))
    }

    @Test
    fun netEaseDoesNotGuessWhichAccentToUseWithoutATimedMatch() {
        // Neither word has a paired line. One can also be plain, and the other has two accented spellings.
        netEaseSpellingLines(
            "[00:10.00]Là monte la voile\n[00:14.00]Près du côté, écoute\n[00:18.00]Il est coté",
            "En bas la cote"
        )
        assertEquals("En bas la cote", words(song))
    }

    @Test
    fun netEaseDoesNotUseNeighboringWordsAloneWhenLinesDiffer() {
        // The words beside "si" match a different line. No compatible line is close in time.
        netEaseSpellingLines(
            "[00:10.00]Dime que si no vas\n[00:14.00]Canto digo que sí voy hoy\n[00:18.00]Quizá si voy hoy",
            "Dime que si voy hoy"
        )
        assertEquals("Dime que si voy hoy", words(song))
    }

    @Test
    fun wordsNetEaseTimesWordByWordAreSpelledAsItsLinesSpellThem() {
        netEaseLostAccents()
        val found = found(song) as Lyrics.Found
        // A letter left out or written plain is put back, in the word's own case, and each word keeps its time.
        assertEquals(
            listOf(TimedWord(10_000, "Aquí "), TimedWord(10_600, "estoy, "), TimedWord(11_200, "niño")),
            found.lines.first().words
        )
        assertEquals("Aquí estoy, niño\nLa canción, MAMÁ\nSi me ves, sí\nEstá o ésta", found.words)
        assertEquals(found.words, found.lines.joinToString("\n") { it.text })
        assertEquals(listOf(10_000L, 14_000L, 18_000L, 22_000L), found.lines.map { it.timeMs })

        // Words that kept an accented letter lost none, and are left as they are.
        netEaseLostAccents(lostAccents(first = "niño"))
        assertEquals("Aqu estoy, niño\nLa cancion, MAMA\nSi me ves, si\nEsta o esta", words(song))
    }

    @Test
    fun aOneLetterCapitalThatLostItsAccentedLetterKeepsOnlyItsFirstCapital() {
        // "Él" written "L": one capital is no word in capitals, so it reads "Él", not "ÉL".
        netEaseLostAccents("[10000,3000](10000,600,0)L (10600,600,0)canta, (11200,600,0)yo (11800,600,0)no", "[00:10.00]Él canta, yo no")
        assertEquals("Él canta, yo no", words(song))
    }

    @Test
    fun onlyWholeSungWordsOfNetEaseAreRespelledAndOnlyFromItsSungLines() {
        // A tag and a credit name "Åse", but no line sings it. The lines write the accent of "raboté" apart from its letter.
        val lines = "[ar: Åse]\n[00:01.00]作曲 : Åse\n[00:10.00]Wir machen das\n[00:14.00]Maß und groß\n[00:18.00]Hey iPhöne rabote\u0301"
        fun byWord(last: String) = listOf(
            // Its own credit names someone with an accent, which says nothing of the words sung.
            "[1000,100](1000,100,0)作曲 : José",
            // "machen" timed a syllable at a time: its "ma" is no word, though "Maß" is sung as "ma" next.
            "[10000,3000](10000,600,0)Wir (10600,300,0)ma(10900,300,0)chen (11200,600,0)das",
            "[14000,3000](14000,600,0)Ma (14600,600,0)und (15200,600,0)gro",
            "[18000,3000](18000,600,0)Ase (18600,600,0)iPhone (19200,600,0)$last"
        ).joinToString("\n")
        netEaseLostAccents(byWord("rabote"), lines)
        val found = found(song) as Lyrics.Found
        assertEquals("Wir machen das\nMaß und groß\nAse iPhöne rabot\u00e9", found.words)
        assertEquals(listOf(TimedWord(10_000, "Wir "), TimedWord(10_600, "ma"), TimedWord(10_900, "chen "), TimedWord(11_200, "das")), found.lines.first().words)
        // An accent written apart from its letter is one kept: nothing was lost.
        netEaseLostAccents(byWord("rabote\u0301"), lines)
        assertEquals("Wir machen das\nMa und gro\nAse iPhone rabote\u0301", words(song))
        // Untimed lines are read whole, but for their tags; a part's name in brackets opens a line that's sung. A sung
        // line closes them, as lines like "Label: name" at the end are credits.
        netEaseLostAccents("[10000,3000](10000,600,0)Ase (10600,600,0)gro (11200,600,0)asi (11800,600,0)aqu (12400,600,0)tu", "[ar: Åse]\nHey groß\n[Chorus: Ana] así [oh]\n[Spoken: aquí]\n[artist: Åse [live]]\n[ar: Ana] tú [oh]\nYa")
        assertEquals("Ase groß así aquí tú", words(song))
    }

    @Test
    fun aLongNetEaseTagIsLeftOutWithoutRunningOutOfStack() {
        // A pattern that may give back what it took goes a step deeper for each letter it reads. The tag is between
        // sung lines, as one on the first line is a credit, left out before it's read as a tag.
        netEaseLostAccents("[10000,3000](10000,600,0)aqu", "Hey\n[ar: ${"a".repeat(100_000)}]\naquí")
        assertEquals("aquí", words(song))
    }

    @Test
    fun aLongNetEaseWordIsSpelledWithoutRunningOutOfStack() {
        // So it does for each apostrophe in a word.
        val long = "a'".repeat(50_000) + "a"
        netEaseLostAccents("[10000,3000](10000,600,0)aqu (10600,600,0)$long", "aquí $long")
        assertEquals("aquí $long", words(song))
    }

    @Test
    fun aNetEaseLineWithMoreAccentsInARowThanUnicodeAllowsGivesNoSpellings() {
        // Putting 31 or more in order takes time on their square: seconds for a crafted line.
        val marks = "\u0315\u0300"
        netEaseLostAccents("[10000,3000](10000,600,0)tu (10600,600,0)asi", "Hey\ntú a${marks.repeat(16)}\nasí a${marks.repeat(15)}\nya")
        assertEquals("tu así", words(song))
    }

    @Test
    fun aNetEaseWordTimedWithTheMarkThatOpensItIsSpelledAsItsLineSpellsIt() {
        // "¡" opens the word in the same timed piece, right after a word that ends in a letter.
        netEaseLostAccents("[10000,3000](10000,600,0)Tu (10600,600,0)¡aqu!", "Hey\nTu, ¡aquí!\nya")
        assertEquals("Tu ¡aquí!", words(song))
    }

    @Test
    fun aNetEaseWordInQuotesIsSpelledAndOneTimedInPiecesAtItsApostropheIsNot() {
        // A quote has no letter on one side, so the word in it is whole. "d'aquí" is one word timed in two pieces, so
        // which piece the lost letter goes in can't be told, and both stay as they are.
        netEaseLostAccents(
            "[10000,3000](10000,500,0)Dijo (10500,300,0)'(10800,500,0)aqu(11300,300,0)', (11600,300,0)d'(11900,500,0)aqu",
            "Hey\nDijo 'aquí', d'aquí\nya"
        )
        assertEquals("Dijo 'aquí', d'aqu", words(song))
    }

    @Test
    fun aNetEaseWordThatLostALetterKeepsItsCapitals() {
        // A lost letter makes the word shorter, so its case is taken whole: all capitals past one letter, or a capital first.
        netEaseLostAccents("[10000,3000](10000,600,0)T (10600,600,0)AQU", "Hey\nTú, AQUÍ\nya")
        assertEquals("Tú AQUÍ", words(song))
    }

    @Test
    fun aRecordingNetEaseSaysIsInstrumentalKeepsNoneOfNetEasesOldWordsForIt() {
        onNetEase("""{"pureMusic":true,"lrc":{"lyric":""}}""") { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
        }
        val file = File.createTempFile("old-lyrics", ".json").apply { deleteOnExit() }
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            runBlocking {
                // NetEase's, kept twice for the recording, as an app updated over two versions keeps them.
                cache.put("17\u0000${RecordingKey.of(song)}", """{"words":"Older words","lines":[],"source":"netease"}""")
                cache.put("18\u0000${RecordingKey.of(song)}", """{"words":"Old words","lines":[],"source":"netease"}""")
                assertEquals(Lyrics.Instrumental, finder.lyricsOf(song))
                val online = fake.handler
                fake.handler = { throw IOException("offline") }
                assertEquals(Lyrics.Unavailable, finder.lyricsOf(song))
                // Another site's, kept before them, stay for it.
                cache.put("16\u0000${RecordingKey.of(song)}", """{"words":"Another site's words","lines":[],"source":"lrclib"}""")
                cache.put("18\u0000${RecordingKey.of(song)}", """{"words":"Old words","lines":[],"source":"netease"}""")
                fake.handler = online
                assertEquals(Lyrics.Instrumental, finder.lyricsOf(song))
                fake.handler = { throw IOException("offline") }
                assertEquals(Lyrics.Found("Another site's words", source = LyricsFinder.LRCLIB), finder.lyricsOf(song))
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun netEaseWordsKeptBeforeItsLostLettersWerePutBackAreLookedUpAgain() {
        netEaseLostAccents()
        val file = File.createTempFile("old-lyrics", ".json").apply { deleteOnExit() }
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            runBlocking {
                cache.put("18\u0000${RecordingKey.of(song)}", """{"words":"Aqu estoy, nio","lines":[],"source":"netease"}""")
                // Offline, they're still the words shown.
                val online = fake.handler
                fake.handler = { throw IOException("offline") }
                assertEquals(Lyrics.Found("Aqu estoy, nio", source = LyricsFinder.NETEASE), finder.lyricsOf(song))
                fake.handler = online
                assertEquals("Aquí estoy, niño", (finder.lyricsOf(song) as Lyrics.Found).lines.first().text)

                // Another site's words, kept then, are still good, on an album of instrumentals too, where they were kept under 19.
                val other = MusicMetadata("Other", "Band")
                val instrumental = MusicMetadata("Third", "Band", album = "Third (Instrumental)")
                assertTrue(instrumental.instrumentalAlbum != null)
                cache.put("18\u0000${RecordingKey.of(other)}", """{"words":"Kept words","lines":[],"source":"lrclib"}""")
                cache.put("19\u0000${RecordingKey.of(instrumental)}", """{"words":"Kept too","lines":[],"source":"lrclib"}""")
                val asked = fake.requestedUrls.size
                assertEquals(Lyrics.Found("Kept words", source = LyricsFinder.LRCLIB), finder.lyricsOf(other))
                assertEquals(Lyrics.Found("Kept too", source = LyricsFinder.LRCLIB), finder.lyricsOf(instrumental))
                assertEquals(asked, fake.requestedUrls.size)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun wordsNetEaseTimesWordByWordBeatOnesTimedALineAtATime() {
        val timed = "[00:16.00] 五月雨は緑色\n[00:23.08] 悲しくさせたよ"
        val byWord = "{\"t\":0,\"c\":[{\"tx\":\"作词: \"}]}\n[00:00.000] 作曲 : 村下孝蔵\n[16100,2000](16100,900,0)五月雨は(17000,800,0)緑色\n[23200,2000](23200,2000,0)悲しくさせたよ"
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[${answer("Hatsukoi", "Hiroko Mita", "五月雨は緑色\n悲しくさせたよ", timed)}]")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""")
                url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":${quote(timed)}},"yrc":{"lyric":${quote(byWord)}}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        val found = found(hatsukoi) as Lyrics.Found
        assertEquals("五月雨は緑色\n悲しくさせたよ", found.words)
        assertEquals(
            listOf(
                LyricLine(16_100, "五月雨は緑色", listOf(TimedWord(16_100, "五月雨は"), TimedWord(17_000, "緑色")), endMs = 18_100),
                LyricLine(23_200, "悲しくさせたよ", listOf(TimedWord(23_200, "悲しくさせたよ")), endMs = 25_200)
            ),
            found.lines
        )
        // Kept, they're the same next time, where each line ends too.
        val file = File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }
        val kept = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        val first = runBlocking { kept.lyricsOf(hatsukoi) }
        val handler = fake.handler
        fake.handler = { request -> FakeSpotify.html(request, "", code = 500) }
        assertEquals(first, runBlocking { LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined)).lyricsOf(hatsukoi) })
        fake.handler = handler
        assertEquals(true, fake.requestedUrls.any { it.startsWith("https://music.163.com/api/song/lyric?id=2&") && "lv=-1" in it && "yv=-1" in it })
        // Without them, the line-timed words from LRCLIB are the ones.
        val noWords = fake.handler
        fake.handler = { request -> if (request.url.encodedPath == "/api/song/lyric") FakeSpotify.html(request, """{"lrc":{"lyric":${quote(timed)}}}""") else noWords(request) }
        assertEquals(listOf(LyricLine(16_000, "五月雨は緑色"), LyricLine(23_080, "悲しくさせたよ")), (found(hatsukoi) as Lyrics.Found).lines)
    }

    @Test
    fun wordsTimedWordByWordAreKeptSo() {
        val file = File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }
        val byWord = "[1000,900](1000,400,0)Hello (1400,500,0)world"
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":2,"name":"Song","artists":[{"name":"Band"}]}]}}""")
                "/api/song/lyric" -> FakeSpotify.html(request, """{"yrc":{"lyric":${quote(byWord)}}}""")
                else -> FakeSpotify.html(request, "[]")
            }
        }
        val first = runBlocking { LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined)).lyricsOf(MusicMetadata("Song", "Band")) }
        assertEquals(listOf(TimedWord(1_000, "Hello "), TimedWord(1_400, "world")), (first as Lyrics.Found).lines.single().words)
        fake.handler = { throw IOException("offline") }
        assertEquals(first, runBlocking { LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined)).lyricsOf(MusicMetadata("Song", "Band")) })
    }

    @Test
    fun withOwnNamesNetEaseIsStillAskedUnderTheGivenOnes() {
        japaneseSong(
            netEase = { query -> if (query == "Hatsukoi Hiroko Mita") """{"result":{"songs":[{"id":3,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""" else """{"result":{"songs":[]}}""" },
            lyric = "Plain words, no timings"
        )
        assertEquals(Lyrics.Found("Plain words, no timings", source = LyricsFinder.NETEASE), found(hatsukoi))
    }

    @Test
    fun withOwnNamesNetEasesUntimedWordsUnderTheGivenOnesDontBetterLrclibsUntimedOnes() {
        japaneseSong(
            lrclib = { title -> if (title == "Hatsukoi") """[${answer("Hatsukoi", "Hiroko Mita", "LRCLIB's plain words")}]""" else "[]" },
            netEase = { query -> if (query == "Hatsukoi Hiroko Mita") """{"result":{"songs":[{"id":3,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""" else """{"result":{}}""" },
            lyric = "Plain words, no timings"
        )
        assertEquals(Lyrics.Found("LRCLIB's plain words", source = LyricsFinder.LRCLIB), found(hatsukoi))
    }

    @Test
    fun lrclibsUntimedWordsUnderOwnNamesDontBetterItsUntimedOnesUnderTheGivenOnes() {
        japaneseSong(lrclib = { title ->
            when (title) {
                "Hatsukoi" -> """[${answer("Hatsukoi", "Hiroko Mita", "LRCLIB's plain words")}]"""
                "初恋" -> """[${answer("初恋", "三田 寛子", "五月雨は緑色")}]"""
                else -> "[]"
            }
        })
        assertEquals(Lyrics.Found("LRCLIB's plain words", source = LyricsFinder.LRCLIB), found(hatsukoi))
    }

    @Test
    fun equallyTimedWordsUnderTheSongsOwnNamesWinOverRomaji() {
        val romaji = "kimi no koe ga kikoeru\nboku wa zutto matte iru yo\nyume wo miru"
        val sung = "君の声が聞こえる"
        japaneseSong(lrclib = { title ->
            when (title) {
                "Hatsukoi" -> """[${answer("Hatsukoi", "Hiroko Mita", romaji, "[00:01.00] kimi no koe ga kikoeru")}]"""
                "初恋" -> """[${answer("初恋", "三田 寛子", sung, "[00:01.00] $sung")}]"""
                else -> "[]"
            }
        })
        assertEquals(Lyrics.Found(sung, listOf(LyricLine(1_000, sung)), source = LyricsFinder.LRCLIB), found(hatsukoi))
    }

    @Test
    fun wordsTimedALineAtATimeUnderOwnNamesEndTheSearchForBetterTimedOnes() {
        japaneseSong(lrclib = { title ->
            when (title) {
                "Hatsukoi" -> """[${answer("Hatsukoi", "Hiroko Mita", "LRCLIB's plain words")}]"""
                "初恋" -> """[${answer("初恋", "三田 寛子", "五月雨は緑色\n悲しくさせたよ", "[00:16.00] 五月雨は緑色\n[00:23.08] 悲しくさせたよ")}]"""
                else -> "[]"
            }
        })
        assertEquals(listOf(LyricLine(16_000, "五月雨は緑色"), LyricLine(23_080, "悲しくさせたよ")), (found(hatsukoi) as Lyrics.Found).lines)
        // Timed well enough, so NetEase isn't asked under those names for words timed word by word.
        assertTrue(fake.requestedUrls.none { it.startsWith("https://music.163.com/") && it.toHttpUrl().queryParameter("s") == "初恋 三田 寛子" })
    }

    @Test
    fun ownNamesThatAreTheGivenOnesArentAskedAgain() {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[{"trackId":42,"trackName":"Hatsukoi","artistName":"Hiroko Mita"}]}""")
                url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"Hatsukoi","artistName":"Hiroko Mita"}]}""")
                else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
            }
        }
        assertEquals(Lyrics.None, found(hatsukoi))
        assertEquals(1, fake.requestedUrls.count { it.startsWith("https://lrclib.net/") })
        assertEquals(1, fake.requestedUrls.count { "/api/search/get" in it })
    }

    @Test
    fun ownNamesWithoutATitleArentUsed() {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[{"trackId":42,"trackName":"Hatsukoi","artistName":"Hiroko Mita"}]}""")
                url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"","artistName":"三田 寛子"}]}""")
                else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
            }
        }
        assertEquals(Lyrics.None, found(hatsukoi))
        assertEquals(1, fake.requestedUrls.count { it.startsWith("https://lrclib.net/") })
    }

    @Test
    fun onlyAToZAreLatinLetters() {
        assertEquals(listOf(true, true, true, true), listOf("a", "z", "A", "Z").map { it.hasLatin() })
        assertEquals(listOf(false, false, false, false, false), listOf("`", "{", "@", "[", "아일릿").map { it.hasLatin() })
    }

    @Test
    fun aSongGivenInItsOwnScriptIsFoundUnderItsNamesInLatinLetters() {
        // Korea's store credits Magnetic to 아일릿, LRCLIB to ILLIT, as the US store does.
        fun illit(us: String, lookup: String = """{"results":[]}""") {
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "lrclib.net" -> FakeSpotify.html(
                        request,
                        if (url.queryParameter("artist_name") == "ILLIT") """[${answer("Magnetic", "ILLIT", "Baby, I'm just trying to play it cool")}]""" else "[]"
                    )
                    url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[$us]}""")
                    url.encodedPath == "/lookup" -> FakeSpotify.html(request, lookup)
                    else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                }
            }
        }
        val words = Lyrics.Found("Baby, I'm just trying to play it cool", source = LyricsFinder.LRCLIB)
        val magnetic = MusicMetadata("Magnetic", "아일릿", lengthMs = 160_688)
        val otherAndIllit = """{"trackId":7,"trackName":"Magnetic","artistName":"Someone Else","trackTimeMillis":200000},""" +
            """{"trackId":42,"trackName":"Magnetic","artistName":"ILLIT","trackTimeMillis":163688}"""
        illit(otherAndIllit)
        assertEquals(words, found(magnetic))
        // The store's song by another name is only theirs when it's as long, give or take 3 seconds.
        assertEquals(Lyrics.None, found(magnetic.copy(lengthMs = 160_687)))
        assertEquals(Lyrics.None, found(magnetic.copy(lengthMs = null)))
        // And an artist given in Latin letters is that one.
        assertEquals(Lyrics.None, found(MusicMetadata("Magnetic", "Some Band", lengthMs = 160_688)))
        // The store naming it as given, its own country's names are asked for, as for a song given in Latin letters.
        illit("""{"trackId":42,"trackName":"Magnetic","artistName":"아일릿","trackTimeMillis":160688}""", lookup = """{"results":[{"trackName":"Magnetic","artistName":"ILLIT"}]}""")
        assertEquals(words, found(magnetic))
    }

    @Test
    fun anArtistInAnotherScriptIsTheOnePlayingUnlessTheSongIsAsLongAsAnother() {
        // The US store has a Magnetic by 랜턴, 160 s long, and Japan's names it Magnetic by ランタン, as LRCLIB does.
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, if (url.queryParameter("artist_name") == "ランタン") "[${answer("Magnetic", "ランタン", "Baby")}]" else "[]")
                url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[{"trackId":42,"trackName":"Magnetic","artistName":"랜턴","trackTimeMillis":160000}]}""")
                url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"Magnetic","artistName":"ランタン"}]}""")
                else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
            }
        }
        for ((length, theirs) in listOf(163_000L to true, 163_001L to false, 200_000L to false, null to true)) {
            assertEquals("$length", if (theirs) "Baby" else null, words(MusicMetadata("Magnetic", "Lantern", lengthMs = length)))
        }
    }

    /** Two names in one script can be told apart, so a song as long as the one playing isn't that one's by another. */
    @Test
    fun theArtistPlayingIsTheOneOfTheirName() {
        // The US store has a Magnetic by each of [artists], the first's under the ID 1; Japan's names it by a number after theirs.
        fun wordsOf(playing: String, vararg artists: String): String? {
            fake.handler = { request ->
                val url = request.url
                val songs = artists.mapIndexed { at, artist -> """{"trackId":${at + 1},"trackName":"Magnetic","artistName":${quote(artist)},"trackTimeMillis":160000}""" }
                when {
                    url.host == "lrclib.net" -> url.queryParameter("artist_name").orEmpty().let { name ->
                        FakeSpotify.html(request, if (name.startsWith("No. ")) "[${answer("Magnetic", name, "Sung by $name")}]" else "[]")
                    }
                    url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":${songs.joinToString(",", "[", "]")}}""")
                    url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"Magnetic","artistName":"No. ${url.queryParameter("id")}"}]}""")
                    else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                }
            }
            return words(MusicMetadata("Magnetic", playing, lengthMs = 160_000))
        }
        assertEquals("Sung by No. 2", wordsOf("田中太郎", "山田花子", "田中太郎"))
        assertEquals("Sung by No. 2", wordsOf("田中太郎", "Hanako", "田中太郎"))
        assertEquals("Sung by No. 2", wordsOf("田中太郎", "山田花子", "ハナコ"))
        assertEquals("Sung by No. 1", wordsOf("田中太郎", "ハナコ"))
        assertNull(wordsOf("田中太郎", "山田花子"))
        assertEquals("Sung by No. 3", wordsOf("Taro", "Hanako", "山田花子", "Taro"))
        assertEquals("Sung by No. 2", wordsOf("Taro", "Hanako", "山田花子"))
        assertNull(wordsOf("Taro", "Hanako"))
    }

    @Test
    fun aSongTheUsStoreTranslatesIsFoundWhenItsHomeStoreNamesItAsGiven() {
        // Korea's store has 체포하겠어 by 아일릿; the US store and LRCLIB, You're Under Arrest by ILLIT.
        fun illit(home: String) {
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "lrclib.net" -> FakeSpotify.html(
                        request,
                        if (url.queryParameter("track_name") == "You're Under Arrest") """[${answer("You're Under Arrest", "ILLIT", "Hands up")}]""" else "[]"
                    )
                    url.encodedPath == "/search" -> FakeSpotify.html(
                        request,
                        """{"results":[{"trackId":7,"trackName":"Rush","artistName":"ILLIT","trackTimeMillis":150000},{"trackId":42,"trackName":"You're Under Arrest","artistName":"ILLIT","trackTimeMillis":181912}]}"""
                    )
                    url.encodedPath == "/lookup" && url.queryParameter("country") == "KR" && url.queryParameter("id") == "42" -> FakeSpotify.html(request, """{"results":[$home]}""")
                    url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[]}""")
                    else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                }
            }
        }
        val words = Lyrics.Found("Hands up", source = LyricsFinder.LRCLIB)
        val arrest = MusicMetadata("체포하겠어", "아일릿", lengthMs = 181_000)
        illit("""{"trackName":"체포하겠어","artistName":"아일릿"}""")
        assertEquals(words, found(arrest))
        // Not knowing how long it is, the first the store found is the one checked.
        assertEquals(Lyrics.None, found(arrest.copy(lengthMs = null)))
        // Under other names at home, it's another song.
        illit("""{"trackName":"Magnetic","artistName":"아일릿"}""")
        assertEquals(Lyrics.None, found(arrest))
        illit("""{"trackName":"체포하겠어","artistName":"키키"}""")
        assertEquals(Lyrics.None, found(arrest))
        // A song given in Latin letters has no home store to ask.
        fake.requestedUrls.clear()
        assertEquals(Lyrics.None, found(MusicMetadata("Arrest", "Some Band", lengthMs = 181_000)))
        assertTrue(fake.requestedUrls.none { "/lookup" in it })
    }

    @Test
    fun namesAreCheckedInTheStoreOfTheCountryThatWritesThemSo() {
        assertEquals(listOf("KR", "KR", "JP", "JP", "TW", null), listOf("아일릿", "사랑 愛", "夜に駆ける", "ヨアソビ", "光年之外", "Magnetic").map(SongNames::homeStore))
    }

    @Test
    fun everyStoreThatWritesANamesScriptIsKnown() {
        val han = setOf("JP", "TW", "HK", "CN")
        assertEquals(
            listOf(setOf("KR"), han + "KR", setOf("JP") + han, setOf("JP"), han, emptySet()),
            listOf("아일릿", "사랑 愛", "夜に駆ける", "ヨアソビ", "米津玄師", "Magnetic").map(SongNames::storesWriting)
        )
        // A Japanese song as Korea's store writes its artist is still Japan's.
        assertEquals(setOf("JP", "KR"), SongNames.storesWriting("終わらない歌더 블루 하츠") - (han - "JP"))
    }

    @Test
    fun netEaseHavingNoSuchSongWithLrclibDownIsntNone() {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> throw IOException("down")
                url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                else -> FakeSpotify.html(request, """{"result":{"songs":[{"id":9,"name":"Another Song","artists":[{"name":"Band"}]}]}}""")
            }
        }
        // LRCLIB has most songs' words, so it isn't known the song has none.
        assertEquals(Lyrics.Unavailable, found(MusicMetadata("Song", "Band")))
        // Back once the others have been asked, with none either, it is.
        val down = fake.handler
        fake.handler = { request ->
            if (request.url.host == "lrclib.net" && fake.requestedUrls.any { it.startsWith("https://genius.com/") }) FakeSpotify.html(request, "[]") else down(request)
        }
        fake.requestedUrls.clear()
        assertEquals(Lyrics.None, found(MusicMetadata("Song", "Band")))
        // No result from NetEase at all gives no reason to ask LRCLIB that last time.
        val recovered = fake.handler
        fake.handler = { request ->
            if (request.url.encodedPath == "/api/search/get") FakeSpotify.html(request, """{"code":200}""") else recovered(request)
        }
        fake.requestedUrls.clear()
        assertEquals(Lyrics.Unavailable, found(MusicMetadata("Song", "Band")))
    }

    @Test
    fun withoutOwnNamesNetEaseIsAskedUnderTheGivenOnes() {
        japaneseSong(
            ownNames = false,
            netEase = { query -> if (query == "Hatsukoi Hiroko Mita") """{"result":{"songs":[{"id":3,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}""" else """{"result":{}}""" },
            lyric = "Plain words, no timings"
        )
        assertEquals(Lyrics.Found("Plain words, no timings", source = LyricsFinder.NETEASE), found(hatsukoi))
    }

    @Test
    fun anInstrumentalOnNetEaseSaysSoAndAnotherSongIsNone() {
        val ownSong = """{"result":{"songs":[{"id":2,"name":"初恋","artists":[{"name":"三田寛子"}]}]}}"""
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.000] 纯音乐，请欣赏")
        assertEquals(Lyrics.Instrumental, found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.000] 作词 : Someone")
        assertEquals(Lyrics.None, found(hatsukoi))
        // A composer's credit and no lyricist's, with no words, is how it keeps many recordings no one sings on, and
        // also some sung songs whose words it lacks: LRCLIB has the words of some. That says nothing, so it isn't instrumental.
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00-1] 作曲 : Someone")
        assertEquals(Lyrics.None, found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00-1] 作词 : Someone\n[00:00.00-1] 作曲 : Someone")
        assertEquals(Lyrics.None, found(hatsukoi))
        // It flags an instrumental itself, and then it credits its players, not only who wrote it.
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00] 作曲 : Someone\n[00:01.00] 大提琴 : Another\n[00:02.00] 钢琴 : Another", pureMusic = true)
        assertEquals(Lyrics.Instrumental, found(hatsukoi))
        // Words under a composer's credit are words, even when they're kept garbled and so don't count.
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00] 作曲 : Someone\n[00:05.00] Sung line")
        assertEquals("Sung line", (found(hatsukoi) as Lyrics.Found).words)
        val garbled = String("나는 너를 사랑해 나는 너를 사랑해".toByteArray(Charsets.UTF_8), charset("GBK"))
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00] 作曲 : Someone\n[00:05.00] $garbled")
        assertEquals(Lyrics.None, found(hatsukoi))
        // Credits of any kind are no words, whatever stamp they have, and a stamp is never part of the words.
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00-1] 编曲 : Someone\n[00:00.00-1] 制作人 : Another")
        assertEquals(Lyrics.None, found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00-1] 作曲 : Someone\n[00:07.50-1] Sung line")
        assertEquals("Sung line", (found(hatsukoi) as Lyrics.Found).words)
        japaneseSong(netEase = { """{"result":{"songs":[{"id":9,"name":"Another Song","artists":[{"name":"三田寛子"}]}]}}""" })
        assertEquals(Lyrics.None, found(hatsukoi))
    }

    @Test
    fun aCreditLabelOutsideTheKnownListIsStillNoWords() {
        val ownSong = """{"result":{"songs":[{"id":2,"name":"初恋","artists":[{"name":"三田寛子"}]}]}}"""
        // The label isn't one of the usual few. The line is still a credit: a short label, a colon, a name, and nothing is sung.
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00-1] 作词 : Ada Writer\n[00:00.00-1] 作曲 : Ada Writer\n[00:00.00-1] 制作人 : A Producer\n[00:01.000] 编程 : Player One")
        assertEquals(Lyrics.None, found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00-1] 作词 : Ada Writer\n[00:00.00-1] 作曲 : Ada Writer\n[00:01.000] 人声 : Singer One/Singer Two")
        assertEquals(Lyrics.None, found(hatsukoi))
    }

    @Test
    fun anInstrumentalMarkWithNoSungLineIsInstrumental() {
        val ownSong = """{"result":{"songs":[{"id":2,"name":"初恋","artists":[{"name":"三田寛子"}]}]}}"""
        // Credits, then the mark and nothing sung. The word alone, or in the other brackets, is the same mark.
        japaneseSong(netEase = { ownSong }, lyric = "作词 : Ada Writer\n作曲 : Ada Writer\n[Instrumental]")
        assertEquals(Lyrics.Instrumental, found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00-1] 作词 : Ada Writer\n[00:01.000] [Instrumental]")
        assertEquals(Lyrics.Instrumental, found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "（instrumental）")
        assertEquals(Lyrics.Instrumental, found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "(Instrumental)")
        assertEquals(Lyrics.Instrumental, found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "【instrumental】")
        assertEquals(Lyrics.Instrumental, found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "INSTRUMENTAL")
        assertEquals(Lyrics.Instrumental, found(hatsukoi))
        // A bracket that doesn't close is a line, not the mark.
        japaneseSong(netEase = { ownSong }, lyric = "(Instrumental]")
        assertEquals(Lyrics.Found("(Instrumental]", source = LyricsFinder.NETEASE), found(hatsukoi))
        // Word by word, the mark and nothing sung. The search names it as the lookup does, so no other store has to.
        val named = """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}]}]}}"""
        val byWord = "[0,1000](0,1000,0)[Instrumental]"
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/api/search/get" -> FakeSpotify.html(request, named)
                "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":""},"yrc":{"lyric":${quote(byWord)}}}""")
                else -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
            }
        }
        assertEquals(Lyrics.Instrumental, found(hatsukoi))
        // Garbled words beside the mark are still words, so another site is tried. The mark doesn't decide it.
        val garbled = String("나는 너를 사랑해 나는 너를 사랑해".toByteArray(Charsets.UTF_8), charset("GBK"))
        japaneseSong(netEase = { ownSong }, lyric = "[00:00.00] [Instrumental]\n[00:05.00] $garbled")
        assertEquals(Lyrics.None, found(hatsukoi))
    }

    @Test
    fun anInstrumentalMarkBetweenRealLinesIsOnlyABreak() {
        val ownSong = """{"result":{"songs":[{"id":2,"name":"初恋","artists":[{"name":"三田寛子"}]}]}}"""
        val sung = "First line of the song\nLove this instrumental part\nSecond line of the song"
        japaneseSong(netEase = { ownSong }, lyric = "First line of the song\n[Instrumental]\nLove this instrumental part\nSecond line of the song")
        assertEquals(Lyrics.Found(sung, source = LyricsFinder.NETEASE), found(hatsukoi))
        japaneseSong(netEase = { ownSong }, lyric = "[00:10.00] First line of the song\n[00:20.00] [Instrumental]\n[00:30.00] Love this instrumental part\n[00:40.00] Second line of the song")
        assertEquals(sung, (found(hatsukoi) as Lyrics.Found).words)
    }

    @Test
    fun aKeptInstrumentalMarkWithNoSungLineIsInstrumental() {
        val file = File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }
        val cache = LookupCache(file, Dispatchers.Unconfined)
        val song = MusicMetadata("Song", "Band")
        val creditSong = MusicMetadata("Quiet", "Band")
        fun keep(forSong: MusicMetadata, words: String) {
            val lines = org.json.JSONArray(words.lines().mapIndexed { index, line -> listOf(index * 1_000, line) })
            val kept = org.json.JSONObject().put("words", words).put("source", LyricsFinder.NETEASE).put("lines", lines)
            runBlocking { cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(forSong)}", kept.toString()) }
        }
        keep(song, "[Instrumental]")
        keep(creditSong, "作词 : Someone")
        fake.handler = { throw IOException("offline") }
        val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
        assertEquals(Lyrics.Instrumental, runBlocking { finder.lyricsOf(song) })
        assertEquals(emptyList<String>(), fake.requestedUrls)
        // A credit and nothing sung is none of the mark, nor words, so it's looked for again.
        assertEquals(Lyrics.Unavailable, runBlocking { finder.lyricsOf(creditSong) })
        // Another recording of it has words to lend, though it isn't as near.
        fun lasting(seconds: Int) = creditSong.copy(lengthMs = seconds * 1_000L)
        keep(lasting(202), "Sung")
        keep(lasting(201), "作词 : Someone")
        assertEquals("Sung", (runBlocking { finder.lyricsOf(lasting(200)) } as Lyrics.Found).words)
        respond("[${answer("Quiet", "Band", "Found now")}]")
        assertEquals("Found now", (runBlocking { finder.lyricsOf(creditSong) } as Lyrics.Found).words)
    }

    @Test
    fun noneAnywhereIsBelievedOverAPlaceThatWouldntAnswer() {
        // A store answer that isn't JSON is no names, and the rest still goes on.
        val sunshine = MusicMetadata("Sunshine Kiz", "Piper")
        piperSong(lengthMs = 187_000)
        val piper = fake.handler
        fake.handler = { request -> if (request.url.encodedPath == "/lookup") FakeSpotify.html(request, "{") else piper(request) }
        assertEquals("Sunroofを開けて", words(sunshine))
        // Nor is one it won't give at all.
        fake.handler = { request -> if (request.url.encodedPath == "/lookup") FakeSpotify.html(request, "busy", code = 503) else piper(request) }
        assertEquals("Sunroofを開けて", words(sunshine))
        // LRCLIB says none, NetEase is down: none.
        japaneseSong(netEase = { "not json" })
        assertEquals(Lyrics.None, found(hatsukoi))
        // Nothing answers at all: worth saying so.
        fake.handler = { request -> FakeSpotify.html(request, "busy", code = 503) }
        assertEquals(Lyrics.Unavailable, found(hatsukoi))
    }


    @Test
    fun noneKeptByAnEarlierVersionIsAskedAgain() {
        val file = File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }
        val cache = LookupCache(file, Dispatchers.Unconfined)
        runBlocking { cache.put("${SongNames.normalize("Old")}\u0000${SongNames.normalize("Band")}", "none") }
        val kept = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
        respond("""[${answer("Old", "Band", "Found now")}]""")
        assertEquals("Found now", (runBlocking { kept.lyricsOf(MusicMetadata("Old", "Band")) } as Lyrics.Found).words)
    }

    @Test
    fun aCoverByAnArtistInAnotherScriptDoesNotTakeTheOriginalNetEaseLyrics() {
        val cover = MusicMetadata("only my railgun (アニメ「とある科学の超電磁砲」より)", "ハルシオン", lengthMs = 255_000)
        japaneseSong(
            lrclib = { """[${instrumentalCopy(cover.title, cover.artist)}]""" },
            ownNames = false,
            netEase = { """{"result":{"songs":[{"id":8,"name":"only my railgun","artists":[{"name":"fripSide"}],"duration":254000,"album":{"name":"infinite synthesis"}}]}}""" },
            lyric = "[00:09.000]The original recording has words"
        )

        assertEquals(Lyrics.Instrumental, found(cover))
        assertFalse(fake.requestedUrls.any { "/api/song/lyric" in it })

        val file = File.createTempFile("old-lyrics", ".json")
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
            val key = "17\u0000${RecordingKey.of(cover)}"
            runBlocking {
                for (source in listOf(LyricsFinder.NETEASE, LyricsFinder.NETEASE + LyricsFinder.OF_THE_ORIGINAL)) {
                    cache.put(key, """{"words":"The original recording has words","lines":[[9000,"The original recording has words"]],"source":${quote(source)}}""")
                    cache.save()
                    assertEquals(Lyrics.Instrumental, finder.lyricsOf(cover))
                }

                val online = fake.handler
                fake.handler = { throw IOException("offline") }
                assertEquals(Lyrics.Unavailable, finder.lyricsOf(cover))
                val reopened = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
                assertEquals(Lyrics.Unavailable, reopened.lyricsOf(cover))
                fake.handler = online

                val asked = fake.requestedUrls.size
                cache.put(key, """{"words":"A different saved sheet","lines":[],"source":"youtube_music"}""")
                assertEquals(Lyrics.Found("A different saved sheet", source = LyricsFinder.YOUTUBE_MUSIC), finder.lyricsOf(cover))
                assertEquals(asked, fake.requestedUrls.size)

                val offline = MusicMetadata("Sunshine Kiz", "Piper", lengthMs = 187_000)
                cache.put("17\u0000${RecordingKey.of(offline)}", """{"words":"Offline words","lines":[],"source":"netease"}""")
                fake.handler = { throw IOException("offline") }
                assertEquals(Lyrics.Found("Offline words", source = LyricsFinder.NETEASE), finder.lyricsOf(offline))
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun matchingReadingsCanIdentifyAProperlyCreditedNetEaseRecording() {
        val song = MusicMetadata("Song", "Haru Shion", lengthMs = 200_000)
        fun credit(artist: String) {
            japaneseSong(
                ownNames = false,
                netEase = { """{"result":{"songs":[{"id":8,"name":"Song","artists":[{"name":${quote(artist)}}],"duration":200000}]}}""" },
                lyric = "[00:01.000]The words for this recording"
            )
        }

        credit("ハルシオン")
        assertEquals("The words for this recording", words(song))
        credit("三田 寛子")
        assertEquals(Lyrics.None, found(song))
        credit("Хару Шион")
        assertEquals(Lyrics.None, found(song))
        credit("ナツシオン")
        assertEquals(Lyrics.None, found(song.copy(artist = "ハルシオン")))
    }

    /** Sunshine Kiz, 3:07 long in the US store, which the Japanese one doesn't have; NetEase has it by パイパー, [lengthMs] long. */
    private fun piperSong(lengthMs: Long) {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[{"trackId":5,"trackName":"Sunshine Kiz","artistName":"Piper","trackTimeMillis":187000}]}""")
                url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[]}""")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":8,"name":"Sunshine Kiz","artists":[{"name":"パイパー"}],"duration":$lengthMs}]}}""")
                else -> FakeSpotify.html(request, """{"lrc":{"lyric":"[00:01.531]Sunroofを開けて"}}""")
            }
        }
    }

    @Test
    fun underItsOwnNamesNetEaseMayStillCreditTheArtistAsTheMusicAppDoes() {
        // 初恋 by "Hiroko Mita" there, not by 三田 寛子 as the Japanese store has it.
        japaneseSong(
            netEase = { query -> if (query == "初恋 三田 寛子") """{"result":{"songs":[{"id":5,"name":"初恋","artists":[{"name":"Hiroko Mita"}]}]}}""" else """{"result":{"songs":[]}}""" },
            lyric = "[00:01.00]五月雨は緑色"
        )
        assertEquals("五月雨は緑色", words(hatsukoi))
    }

    @Test
    fun aTitleInChineseWithAFilmNoteInBracketsIsTheSameSong() {
        respond("""[${answer("小幸运 (电影《我的少女时代》主题曲)", "田馥甄", "我听见雨滴落在青青草地")}]""")
        assertEquals("我听见雨滴落在青青草地", words(MusicMetadata("小幸运", "田馥甄")))
        // Another song of the artist's isn't it, nor a title that only starts alike.
        respond("""[${answer("小幸运吗 (电影主题曲)", "田馥甄", "别的歌")}]""")
        assertEquals(Lyrics.None, found(MusicMetadata("小幸运", "田馥甄")))
    }

    @Test
    fun anArtistOnlyWrittenInJapaneseOnNetEaseCountsForARecordingAsLong() {
        val sunshine = MusicMetadata("Sunshine Kiz", "Piper")
        piperSong(lengthMs = 187_000 + SAME_RECORDING_LENGTH_MS)
        assertEquals("Sunroofを開けて", words(sunshine))
        // A recording of another length is another song of that name.
        piperSong(lengthMs = 187_000 + SAME_RECORDING_LENGTH_MS + 1)
        assertEquals(Lyrics.None, found(sunshine))
        piperSong(lengthMs = 187_000 - SAME_RECORDING_LENGTH_MS - 1)
        assertEquals(Lyrics.None, found(sunshine))
    }

    @Test
    fun anArtistGivenInHangulThatNetEaseWritesInLatinLettersCountsForARecordingAsLong() {
        // 사계 by 양홍원, whom NetEase credits as YANGHONGWON and the US store as Young B.
        fun fourSeasons(lengthMs: Long) {
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                    url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                    url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":8,"name":"사계","artists":[{"name":"YANGHONGWON"}],"duration":$lengthMs}]}}""")
                    else -> FakeSpotify.html(request, """{"lrc":{"lyric":"[00:02.706]샤워한 듯이 풀려 힘이"}}""")
                }
            }
        }
        val song = MusicMetadata("사계", "양홍원", lengthMs = 193_628)
        fourSeasons(lengthMs = 193_628 + SAME_RECORDING_LENGTH_MS)
        assertEquals("샤워한 듯이 풀려 힘이", words(song))
        // A recording of another length is another song of that name.
        fourSeasons(lengthMs = 193_628 + SAME_RECORDING_LENGTH_MS + 1)
        assertEquals(Lyrics.None, found(song))
        // And an artist given in Latin letters is that one.
        fourSeasons(lengthMs = 193_628)
        assertEquals(Lyrics.None, found(song.copy(artist = "Some Band")))
    }

    @Test
    fun aJapaneseTitleNetEaseWritesWithChinasKanjiIsTheSameSong() {
        // YouTube Music's "終わらない夢 - Owaranai Yume"; NetEase writes it 终わらない夢.
        val song = MusicMetadata("終わらない夢 - Owaranai Yume", "Band", lengthMs = 200_000)
        japaneseSong(
            ownNames = false,
            netEase = { """{"result":{"songs":[{"id":3,"name":"终わらない夢","artists":[{"name":"BAND"}],"duration":260000}]}}""" },
            lyric = "[00:01.00]终わらない夢を見よう"
        )
        assertEquals("終わらない夢を見よう", words(song))
        assertTrue((found(song) as Lyrics.Found).lines.isNotEmpty())
        // As its own name would, however long, and not knowing how long, as for a song heard or a Spotify link.
        assertEquals("終わらない夢を見よう", words(song.copy(lengthMs = null)))
    }

    @Test
    fun aTitleWithKanjiJapanSimplifiedItsOwnWayOnlyCountsForARecordingAsLong() {
        // 楽 is how Japan writes 樂, China 乐: no way of writing one as the other, so only a recording as long counts.
        val song = MusicMetadata("楽しい夢", "Band", lengthMs = 200_000)
        japaneseSong(
            ownNames = false,
            netEase = { """{"result":{"songs":[{"id":3,"name":"乐しい夢","artists":[{"name":"Band"}],"duration":200000}]}}""" },
            lyric = "[00:01.00]乐しい夢を見よう"
        )
        assertEquals("楽しい夢を見よう", words(song))
        assertEquals(Lyrics.None, found(song.copy(lengthMs = null)))
        // A recording of another length is another song of that name.
        assertEquals(Lyrics.None, found(song.copy(lengthMs = 200_000 + SAME_RECORDING_LENGTH_MS + 1)))
        assertEquals("楽しい夢を見よう", words(song.copy(lengthMs = 200_000 + SAME_RECORDING_LENGTH_MS)))
        // Other kanji, written either way, are another song.
        assertFalse(SongNames.sameVersion(SongNames.asChinaWrites("東京物語"), SongNames.asChinaWrites("南京故事")))
        assertEquals("Song", SongNames.asChinaWrites("Song"))
    }

    @Test
    fun japaneseWordsNetEaseWritesChinasWayShowAsJapanWritesThem() {
        // NetEase writes 瞬間 as 瞬间 and 僕 as 仆, and ends each line with China's comma.
        fun netEase(name: String, byWord: String) {
            fake.handler = { request ->
                when (request.url.encodedPath) {
                    "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":3,"name":"$name","artists":[{"name":"Band"}],"duration":200000}]}}""")
                    "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":""},"yrc":{"lyric":${quote(byWord)}}}""")
                    else -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
                }
            }
        }
        // The last line is one word, which ends with that comma too.
        netEase("夢の歌", "[1000,2000](1000,900,0)真実の(1900,1100,0)瞬间は，\n[3000,2000](3000,900,0)仆や(3900,1100,0)君の(5000,500,0)，\n[6000,2000](6000,1500,0)梦は，")
        val japanese = found(MusicMetadata("夢の歌", "Band", lengthMs = 200_000)) as Lyrics.Found
        assertEquals(listOf("真実の瞬間は", "僕や君の", "夢は"), japanese.lines.map { it.text })
        assertEquals(listOf(listOf("真実の", "瞬間は"), listOf("僕や", "君の", ""), listOf("夢は")), japanese.lines.map { line -> line.words.map { it.text } })
        // Kept as found, before they're timed better, they show the same again.
        val file = File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }
        val kept = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        runBlocking { kept.firstLook(MusicMetadata("夢の歌", "Band")) }
        fake.handler = { throw IOException("offline") }
        assertEquals(japanese, runBlocking { kept.firstLook(MusicMetadata("夢の歌", "Band")) }.lyrics)

        // Chinese, which has no kana, is as China writes it.
        netEase("时间", "[1000,2000](1000,900,0)我爱你的(1900,1100,0)时间，")
        assertEquals(listOf("我爱你的时间，"), (found(MusicMetadata("时间", "Band", lengthMs = 200_000)) as Lyrics.Found).lines.map { it.text })
    }

    @Test
    fun untimedWordsCachedBeforeAlternateNamesWereCheckedAreLookedUpAgain() {
        val song = MusicMetadata("夜の歌 - Night Song", "Band")
        val file = File.createTempFile("lyrics-alternate", ".json").apply { delete(); deleteOnExit() }
        val cache = LookupCache(file, Dispatchers.Unconfined)
        runBlocking { cache.put("13\u0000${RecordingKey.of(song)}", """{"words":"古い歌","lines":[],"provisional":false}""") }
        respond("[${answer(song.title, song.artist, "架空の歌", "[00:01.00]架空の歌")}]")
        val result = runBlocking { LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache).lyricsOf(song) } as Lyrics.Found
        assertEquals(listOf(LyricLine(1000, "架空の歌")), result.lines)
        file.delete()
    }

    @Test
    fun untimedWordsUnderABilingualTitleGiveWayToTimingUnderEitherName() {
        for (title in listOf("夜の歌 - Night Song", "Night Song - 夜の歌", "Night Song - Evening Song")) {
            val names = SongNames.titleNames(title)
            for (timedName in names) {
                fake.requestedUrls.clear()
                fake.handler = { request ->
                    val name = request.url.queryParameter("track_name")
                    val body = when (request.url.host) {
                        "lrclib.net" -> if (name in names) "[${answer(name.orEmpty(), "Band", "架空の歌", if (name == timedName) "[00:01.00]架空の歌" else "")}]" else "[]"
                        "itunes.apple.com" -> """{"results":[]}"""
                        else -> """{"result":{"songs":[]}}"""
                    }
                    FakeSpotify.html(request, body)
                }
                val result = runBlocking { finder().firstLook(MusicMetadata(title, "Band", lengthMs = 213000)).lyrics } as Lyrics.Found
                assertEquals("$title / $timedName", listOf(LyricLine(1000, "架空の歌")), result.lines)
                val asked = fake.requestedUrls.filter { it.startsWith("https://lrclib.net/") }
                    .mapNotNull { it.toHttpUrl().queryParameter("track_name") }
                assertEquals(names.take(names.indexOf(timedName) + 1), asked)
            }
        }
    }

    @Test
    fun untimedAlternateNamesKeepTheFirstWordsAndSingleNamesAreNotRetried() {
        for (title in listOf("夜の歌 - Night Song", "Night Song", "夜の歌")) {
            fake.requestedUrls.clear()
            fake.handler = { request ->
                val name = request.url.queryParameter("track_name")
                val body = when (request.url.host) {
                    "lrclib.net" -> "[${answer(name.orEmpty(), "Band", if (name == title) "最初の歌" else "別の歌")}]"
                    "itunes.apple.com" -> """{"results":[]}"""
                    else -> """{"result":{"songs":[]}}"""
                }
                FakeSpotify.html(request, body)
            }
            assertEquals("最初の歌", (runBlocking { finder().firstLook(MusicMetadata(title, "Band")).lyrics } as Lyrics.Found).words)
            assertEquals(SongNames.titleNames(title), fake.requestedUrls.filter { it.startsWith("https://lrclib.net/") }
                .mapNotNull { it.toHttpUrl().queryParameter("track_name") })
        }
    }

    @Test
    fun wordsInRomajiUnderOneNameGiveWayToJapaneseUnderTheOther() {
        // LRCLIB has "僕の手 - Boku no Te" timed in romaji; NetEase has 僕の手, written 仆の手, timed in Japanese.
        val romaji = "[00:01.00] boku no te wo shirimasen ka\n[00:05.00] yukue fumei ni narimashita\n[00:09.00] ima sugu sagashi ni ikanai to"
        fun sites(japanese: String) {
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "lrclib.net" && url.queryParameter("track_name") == "僕の手 - Boku no Te" ->
                        FakeSpotify.html(request, """[${answer("僕の手 - Boku no Te", "Band", romaji.replace(Regex("""\[[^]]*] """), ""), romaji)}]""")
                    url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                    url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                    url.encodedPath == "/api/search/get" && url.queryParameter("s") == "僕の手 Band" ->
                        FakeSpotify.html(request, """{"result":{"songs":[{"id":6,"name":"仆の手","artists":[{"name":"Band"}],"duration":250000}]}}""")
                    url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                    url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":${quote(japanese)}}}""")
                    else -> FakeSpotify.html(request, "", code = 404)
                }
            }
        }
        val song = MusicMetadata("僕の手 - Boku no Te", "Band")
        sites("[00:01.00]僕の手を知りませんか\n[00:05.00]行方不明になりました")
        assertEquals("僕の手を知りませんか\n行方不明になりました", words(song))
        // Japanese not timed, or none at all, the romaji stays.
        sites("僕の手を知りませんか\n行方不明になりました")
        assertTrue(isRomaji(words(song).orEmpty()))
        sites("")
        assertTrue(isRomaji(words(song).orEmpty()))
    }

    @Test
    fun aVideosWholeTitleSaidAgainInJapaneseIsLookedUpUnderTheSongBeforeIt() {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("track_name") == "Plastic Love" ->
                    FakeSpotify.html(request, """[{"trackName":"Plastic Love","artistName":"Mariya Takeuchi","syncedLyrics":"[00:30.54] 突然のキスや"}]""")
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
            }
        }
        assertEquals("突然のキスや", words(MusicMetadata("Plastic Love  竹内 まりや - プラスティックラブ 1984", "Mariya Takeuchi")))
    }

    @Test
    fun aVideoNamedWithATagNoOneKeepsHasTheSongsWords() {
        val title = "Everybody Wants To Rule The World"
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("track_name") == title ->
                    FakeSpotify.html(request, """[{"trackName":"$title","artistName":"Tears For Fears","syncedLyrics":"[00:20.00] Welcome to your life"}]""")
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
            }
        }
        assertEquals("Welcome to your life", words(MusicMetadata("$title (Loop y Extendido)", "Tears For Fears")))
        // Under the whole title first, as it's usually right.
        val asked = fake.requestedUrls.filter { it.startsWith("https://lrclib.net/") }.mapNotNull { it.toHttpUrl().queryParameter("track_name") }
        assertEquals("$title (Loop y Extendido)", asked.first())
    }

    /** Under one of a title's names there can be the words of another recording, which go on past this one's end. */
    @Test
    fun wordsThatFitUnderOneNameBeatAnotherRecordingsUnderTheOther() {
        val song = MusicMetadata("ミステリー・ガール - Mystery Girl", "I Re'in For Re'in", lengthMs = 20_000)
        val native = "風の中で夢を見た\n君を待っている"
        val romaji = "kimi wa boku no sora ni\nanata wo matte iru yo"
        fun timed(title: String, words: String, last: Int) =
            answer(title, song.artist, words, words.lines().let { (one, two) -> "[00:01.00] $one\n[00:$last.00] $two" })
        fun found(vararg copies: Pair<String, Int>?): String? {
            val byName = listOf(song.title, "ミステリー・ガール", "Mystery Girl").zip(copies).toMap()
            fake.handler = { request ->
                val title = request.url.queryParameter("track_name").orEmpty()
                val copy = byName[title]?.let { (words, last) -> timed(title, words, last) }.orEmpty()
                FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[$copy]" else """{"results":[]}""")
            }
            return words(song)
        }
        val others = romaji.replace("kimi", "watashi")
        assertEquals(romaji, found(null, others to 40, romaji to 10))
        assertEquals(romaji, found(null, romaji to 10, native to 40))
        assertEquals(romaji, found(romaji to 10, native to 40, others to 10))
        assertEquals(romaji, found(native to 40, romaji to 10))
    }

    /** Words timed one by one are followed best, so the other name's, timed line by line, don't replace them. */
    @Test
    fun wordsTimedOneByOneUnderOneNameStayOverTheOthersTimedByLine() {
        val song = MusicMetadata("ミステリー・ガール - Mystery Girl", "Band")
        val native = answer("Mystery Girl", "Band", "風の中で夢を見た\n君を待っている", "[00:01.00] 風の中で夢を見た\n[00:05.00] 君を待っている")
        val byWord = "[1000,2000](1000,900,0)kaze (1900,900,0)no (2800,200,0)naka de\n[5000,2000](5000,900,0)kimi (5900,900,0)wo (6800,200,0)matte iru"
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.host == "lrclib.net" -> if (url.queryParameter("track_name") == "Mystery Girl") "[$native]" else "[]"
                url.queryParameter("s") == "ミステリー・ガール Band" -> """{"result":{"songs":[{"id":4,"name":"ミステリー・ガール","artists":[{"name":"Band"}]}]}}"""
                url.encodedPath == "/api/song/lyric" -> """{"yrc":{"lyric":${quote(byWord)}}}"""
                url.host == "music.163.com" -> """{"result":{"songs":[]}}"""
                else -> """{"results":[]}"""
            })
        }
        assertEquals("kaze no naka de\nkimi wo matte iru", words(song))
    }

    /** "Kite" on "Live at the Lake" is "Kite (Live)". */
    @Test
    fun aCopyMayLeaveItsVersionToItsAlbum() {
        fun words(album: String): String? {
            val copy = """{"trackName":"Kite","artistName":"Lake Choir","albumName":"$album","plainLyrics":"Fly on"}"""
            // Under the bare name any "Kite" does, so only the search by the whole one answers.
            fake.handler = { request ->
                FakeSpotify.html(request, if (request.url.queryParameter("track_name") == "Kite (Live)") "[$copy]" else if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
            }
            return words(MusicMetadata("Kite (Live)", "Lake Choir"))
        }
        assertEquals("Fly on", words("Live at the Lake"))
        assertNull(words("Lakes"))
    }

    /** "Live" in "Kite - Live" says which version it is, and can be another song's name. */
    @Test
    fun aVersionInATitleIsNoOtherSongsName() {
        fake.handler = { request ->
            val name = request.url.queryParameter("track_name").orEmpty()
            FakeSpotify.html(request, if (name.startsWith("Live")) "[${answer(name, "Band", "Words of another song")}]" else if (request.url.host == "lrclib.net") "[]" else """{"results":[]}""")
        }
        assertEquals(null, words(MusicMetadata("Kite - Live", "Band")))
        assertEquals(null, words(MusicMetadata("凧 - Live Version", "Band")))
        assertEquals("Words of another song", words(MusicMetadata("Live", "Band")))
    }

    @Test
    fun aTitleThatsTwoNamesIsLookedUpUnderEach() {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(
                    request,
                    if (url.queryParameter("s") == "ミステリー・ガール I Re'in For Re'in") """{"result":{"songs":[{"id":4,"name":"ミステリー・ガール","artists":[{"name":"I Re'in For Re'in"}]}]}}""" else """{"result":{"songs":[]}}"""
                )
                else -> FakeSpotify.html(request, """{"lrc":{"lyric":"[00:21.360]焼けつく アスファルト"}}""")
            }
        }
        assertEquals("焼けつく アスファルト", words(MusicMetadata("ミステリー・ガール - Mystery Girl", "I Re'in For Re'in")))
        // The whole title first, as it's usually right.
        val asked = fake.requestedUrls.filter { it.startsWith("https://lrclib.net/") }
        assertEquals(true, asked.first().contains("track_name=%E3%83%9F%E3%82%B9%E3%83%86%E3%83%AA%E3%83%BC%E3%83%BB%E3%82%AC%E3%83%BC%E3%83%AB%20-%20Mystery%20Girl"))
        // Found under neither name, it's none.
        fake.handler = { request ->
            when (request.url.host) {
                "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                "music.163.com" -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                else -> FakeSpotify.html(request, "[]")
            }
        }
        assertEquals(Lyrics.None, found(MusicMetadata("A - B", "Band")))
        // A title with more than one dash is one name, then, last, the name before its first.
        fake.requestedUrls.clear()
        assertEquals(Lyrics.None, found(MusicMetadata("A - B - C", "Band")))
        assertEquals(listOf("A - B - C", "A"), fake.requestedUrls.filter { it.startsWith("https://lrclib.net/") }.mapNotNull { it.toHttpUrl().queryParameter("track_name") })
    }


    @Test
    fun wordsThatReadAsRomajiAndAsKoreanAreRomajiAndEitherScriptWrittenInsteadIsNeither() {
        // Lines made up for the test: every word reads as both, with three of each language's little words.
        val both = "nae geu uri wa ga ni"
        assertEquals(true, isRomaji(both))
        assertEquals(true, isRomanizedKorean(both))
        assertEquals(Script.JAPANESE, romanizedScript(both))
        val korean = "nae geu uri neomu dasi saranghae"
        assertEquals(Script.KOREAN, romanizedScript(korean))
        assertEquals(Script.KOREAN, romanizedScript(korean.uppercase()))
        // With Hangul in it, it's Korean already; with kana, Japanese, which is neither in Latin letters.
        assertNull(romanizedScript("$korean 사랑"))
        assertEquals(Script.JAPANESE, romanizedScript("$both 사랑"))
        assertNull(romanizedScript("$both の"))
        assertNull(romanizedScript("I walked along the river tonight"))
        assertNull(romanizedScript(""))
    }

    @Test
    fun freshWordsAreCleanedAwayFromTheCaller() {
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") FakeSpotify.html(request, """[{"trackName":"Song","artistName":"Band","plainLyrics":"Fresh sheet (x2)"}]""")
            else FakeSpotify.html(request, """{"results":[]}""")
        }
        val matching = CountingDispatcher()
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, matching = matching)
        val result = runBlocking { finder.firstLook(MusicMetadata("Song", "Band", recordingId = "")) }
        // Cleaned of the note on how it's played, as shown.
        assertEquals("Fresh sheet", (result.lyrics as Lyrics.Found).words)
        // Lookup dispatches carry Answers in the context; cleaning runs in its own matching dispatch outside Answers.
        assertEquals(1, matching.outsideLookup.get())
    }

    /** Runs each block where it's sent, counting dispatches outside the Answers lookup context. */
    private class CountingDispatcher : CoroutineDispatcher() {
        val outsideLookup = AtomicInteger()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if ("Answers" !in context.toString()) outsideLookup.incrementAndGet()
            block.run()
        }
    }

    @Test
    fun aWordLongerThanAnyReadsAsNoLanguage() {
        // Nine words that read as Japanese among twelve that don't are too few, and a tenth makes them enough.
        val nine = "kimi wa boku no sora wo miru yume kaze" + " strength".repeat(12)
        assertFalse(isRomaji(nine))
        assertTrue(isRomaji("$nine ${"a".repeat(100)}"))
        assertFalse(isRomaji("$nine ${"a".repeat(101)}"))
        // Reading this one syllable by syllable would run out of stack.
        assertFalse(isRomaji("$nine ${"a".repeat(1_000_000)}"))
        assertFalse(isRomaji(""))
    }

    @Test
    fun romajiIsJapaneseInLatinLettersNotEnglish() {
        // Lines made up for the test.
        assertEquals(true, isRomaji("ashita no sora wa aoi kara\nkimi to aruku michi de\nboku wa zutto matte iru yo"))
        // Mixed with English, as many songs are, it's still romaji.
        assertEquals(true, isRomaji("Just summer night we drive\nkimi no koe ga kikoeru\nTake me far away\nmachi no akari ni yume wo miru"))
        assertEquals(false, isRomaji("I walked along the river tonight\nthinking about the things you said\nthe city lights were shining bright"))
        // Japanese syllables without its little words, or in Japanese already, isn't.
        assertEquals(false, isRomaji("sakura sakura yayoi no sora"))
        assertEquals(false, isRomaji("空は青い から 君と 歩く ni wa ga wo"))
        assertEquals(false, isRomaji(""))
        // Japanese is the kana blocks, U+3040 to U+30FF, and the kanji's, U+4E00 to U+9FFF, from end to end; just past them it isn't.
        val romaji = "ashita no sora wa aoi kara kimi to aruku michi de boku wa zutto matte iru yo"
        assertEquals(listOf(false, false, false, false), listOf('぀', 'ヿ', '一', '鿿').map { isRomaji("$romaji $it") })
        assertEquals(listOf(true, true, true, true), listOf('〿', '㄀', '䷿', 'ꀀ').map { isRomaji("$romaji $it") })
        // Just under half the words read as Japanese is enough, with three of its little words.
        val english = "street night black dream lights think world green stand river shout"
        assertEquals(true, isRomaji("ni wa ga sora kaze yume hana michi namida $english"))
        assertEquals(false, isRomaji("ni wa ga sora kaze yume hana michi cloud $english"))
        assertEquals(false, isRomaji("ni wa koe sora kaze yume hana michi namida $english"))
        // What's before the first word isn't one.
        assertEquals(true, isRomaji(", ni wa ga sora kaze yume hana michi namida $english"))
    }

    @Test
    fun koreanInLatinLettersIsToldFromRomajiAndOtherLanguages() {
        // Lines made up for the test.
        val korean = "neon nae mameul molla\ngeu ttae uri dasi mannal su isseulkka\nnaega neol bureul ttae"
        assertEquals(true, isRomanizedKorean(korean))
        assertEquals(Script.KOREAN, romanizedScript(korean))
        assertEquals(Script.JAPANESE, romanizedScript("ashita no sora wa aoi kara\nkimi to aruku michi de\nboku wa zutto matte iru yo"))
        assertEquals(false, isRomanizedKorean("ashita no sora wa aoi kara\nkimi to aruku michi de\nboku wa zutto matte iru yo"))
        assertNull(romanizedScript("I walked along the river tonight\nthinking about the things you said"))
        // Hindi reads as Korean syllables too, without its little words.
        assertEquals(false, isRomanizedKorean("main tera intezaar karta hoon\ndil ki baat kehni hai\nyeh raat bahut lambi hai"))
        // In Hangul or kana already, it isn't.
        assertEquals(false, isRomanizedKorean("넌 내 맘을 nae neon geu uri"))
        assertEquals(false, isRomanizedKorean("君と nae neon geu uri"))
        assertEquals(false, isRomanizedKorean(""))
        // Hangul is its syllables from the first, 가, to the last, 힣; just past them it isn't.
        assertEquals(listOf(false, false), listOf('가', '힣').map { isRomanizedKorean("$korean $it") })
        assertEquals(listOf(true, true), listOf('꯿', '힤').map { isRomanizedKorean("$korean $it") })
        // Just under half the words read as Korean is enough, with three of its little words.
        val english = "street night black dream lights think world green stand river shout"
        assertEquals(true, isRomanizedKorean("nae neon geu saram haneul baram kkum sarang nunmul $english"))
        assertEquals(false, isRomanizedKorean("nae neon geu saram haneul baram kkum sarang cloud $english"))
        assertEquals(false, isRomanizedKorean("nae neon gippeum saram haneul baram kkum sarang nunmul $english"))
        // What's before the first word isn't one.
        assertEquals(true, isRomanizedKorean(", nae neon geu saram haneul baram kkum sarang nunmul $english"))
    }

    @Test
    fun koreanInLatinLettersGivesWayToTheWordsInHangul() {
        val korean = "neon nae mameul molla\ngeu ttae uri dasi\nnaega neol bureul ttae"
        betterElsewhere(answer("Song", "Band", korean, "[00:01.00] neon nae mameul molla"), "[00:01.00]넌 내 맘을 몰라")
        assertEquals("넌 내 맘을 몰라", words(MusicMetadata("Song", "Band")))
        // Japanese elsewhere isn't the song's own script: LRCLIB's stays.
        betterElsewhere(answer("Song", "Band", korean, "[00:01.00] neon nae mameul molla"), "[00:01.00]君の声")
        assertEquals(korean, words(MusicMetadata("Song", "Band")))
        // Nor is Hangul for words in romaji.
        val romaji = "kimi no koe ga kikoeru\nboku wa zutto matte iru yo\nyume wo miru"
        betterElsewhere(answer("Song", "Band", romaji, "[00:01.00] kimi no koe ga kikoeru"), "[00:01.00]넌 내 맘을 몰라")
        assertEquals(romaji, words(MusicMetadata("Song", "Band")))
    }

    /** A song LRCLIB has only [lrclib], and NetEase has with [netEase] words, timed line by line or word by word, on a recording of [lengthMs]. */
    private fun betterElsewhere(lrclib: String, netEase: String, lengthMs: Long = 0) {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[$lrclib]")
                url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":1,"name":"Song","duration":$lengthMs,"artists":[{"name":"Band"}]}]}}""")
                else -> FakeSpotify.html(request, """{"${if (netEase.startsWith("[1000,")) "yrc" else "lrc"}":{"lyric":${quote(netEase)}}}""")
            }
        }
    }

    @Test
    fun romajiGivesWayToTheWordsInJapanese() {
        val romaji = "kimi no koe ga kikoeru\nboku wa zutto matte iru yo\nyume wo miru"
        betterElsewhere(answer("Song", "Band", romaji, "[00:01.00] kimi no koe ga kikoeru"), "[00:01.00]君の声が聞こえる")
        assertEquals("君の声が聞こえる", words(MusicMetadata("Song", "Band")))
        // Romaji elsewhere too isn't better: LRCLIB's stays.
        betterElsewhere(answer("Song", "Band", romaji, "[00:01.00] kimi no koe ga kikoeru"), "[00:01.00]kimi no koe")
        assertEquals(romaji, words(MusicMetadata("Song", "Band")))
    }

    @Test
    fun romajiTimedForTheSongStaysWhenTheJapaneseIsTimedForAnother() {
        val romaji = "kimi no koe ga kikoeru\nboku wa zutto matte iru yo\nyume wo miru"
        val song = MusicMetadata("Song", "Band", lengthMs = 200_000)
        val lrclib = lasting(answer("Song", "Band", romaji, "[00:01.00] kimi no koe ga kikoeru\n[03:00.00] yume wo miru"), 200.0)
        val goesOn = "[00:01.00]君の声が聞こえる\n[04:00.00]夢を見る"
        for (sheet in listOf(goesOn, "[1000,900](1000,900,0)君の声が聞こえる\n[240000,900](240000,900,0)夢を見る")) {
            betterElsewhere(lrclib, sheet, 200_000)
            assertEquals("kimi no koe ga kikoeru", words(song)?.lines()?.first())
        }
        betterElsewhere(lrclib, goesOn.replace("04:", "03:"), 200_000)
        assertEquals("君の声が聞こえる", words(song)?.lines()?.first())
    }

    @Test
    fun untimedWordsGiveWayToTimedOnes() {
        betterElsewhere(answer("Song", "Band", "First line"), "[00:02.00]First line")
        assertEquals(Lyrics.Found("First line", listOf(LyricLine(2_000, "First line")), source = LyricsFinder.NETEASE), found(MusicMetadata("Song", "Band")))
        // Untimed elsewhere too: LRCLIB's stays.
        betterElsewhere(answer("Song", "Band", "First line"), "Other words")
        assertEquals(Lyrics.Found("First line", source = LyricsFinder.LRCLIB), found(MusicMetadata("Song", "Band")))
        // Timed words that aren't romaji are taken straight away, with nothing else asked.
        fake.requestedUrls.clear()
        betterElsewhere(answer("Song", "Band", "First line", "[00:01.00] First line"), "[00:02.00]Other")
        assertEquals("First line", words(MusicMetadata("Song", "Band")))
        assertEquals(1, askedBesidesNetEase())
    }


    /** YouTube Music's lyrics page: [lines] as text to start time, or untimed where the time is null. */
    /** Requests made, besides the NetEase ones asked for words timed word by word. */
    private fun askedBesidesNetEase() = fake.requestedUrls.count { !it.startsWith("https://music.163.com/") }

    @Test
    fun aLineYouTubeMusicAnswersWithNullIsBlank() {
        val page = youTubeMusicPage("First line" to 1_000L, "null" to 3_000L, "Second line" to 9_000L).replace("\"null\"", "null")
        everywhere("[]", page)
        val found = runBlocking { withYouTubeMusic().lyricsOf(song) } as Lyrics.Found
        assertEquals("First line\nSecond line", found.words)
        assertEquals(listOf(LyricLine(1_000, "First line"), LyricLine(3_000, ""), LyricLine(9_000, "Second line")), found.lines)
    }

    @Test
    fun aKnownVideosTimesPastTheSongsEndGiveWayToOnesThatFit() {
        val known = song.copy(url = "https://music.youtube.com/watch?v=dQw4w9WgXcQ", lengthMs = 20_000)
        for ((last, source) in listOf(19_000L to LyricsFinder.YOUTUBE_MUSIC, 40_000L to LyricsFinder.LRCLIB)) {
            everywhere("[${timedOnLrclib.dropLast(1)},\"duration\":20}]", youTubeMusicPage("First" to 1_000L, "Second" to last))
            assertEquals("$last", source, (runBlocking { withYouTubeMusic("dQw4w9WgXcQ").lyricsOf(known) } as Lyrics.Found).source)
        }
    }

    @Test
    fun moreLinesThanAnySongHasOnYouTubeMusicAreNoSongs() {
        fun sung(lines: Int): Lyrics {
            everywhere("[]", youTubeMusicPage(*Array(lines) { "Sung" to null }))
            return runBlocking { withYouTubeMusic().lyricsOf(song) }
        }
        assertEquals(10_000, (sung(10_000) as Lyrics.Found).words.lines().size)
        assertEquals(Lyrics.None, sung(10_001))
    }

    private fun youTubeMusicPage(vararg lines: Pair<String, Long?>): String {
        val data = lines.joinToString(",") { (text, start) ->
            val cue = start?.let { ""","cueRange":{"startTimeMilliseconds":"$it","endTimeMilliseconds":"0"}""" }.orEmpty()
            """{"lyricLine":${quote(text)}$cue}"""
        }
        return """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[$data]}}}}}}}}}"""
    }

    /** LRCLIB answers [lrclib]; YouTube Music has the song with [page] for its words; nothing else has it. */
    private fun everywhere(lrclib: String, page: String?, next: String = """{"tabs":[{"browseEndpoint":{"browseId":"MPLYt_words"}}]}""") {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, lrclib)
                url.encodedPath == "/youtubei/v1/next" -> FakeSpotify.html(request, next)
                url.encodedPath == "/youtubei/v1/browse" -> page?.let { FakeSpotify.html(request, it) } ?: throw IOException("offline")
                url.host == "music.163.com" -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
    }

    private fun withYouTubeMusic(videoId: String? = "vid1") =
        LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, youTubeMusicSong = { videoId })

    private val song = MusicMetadata("Song", "Band")
    private val timedOnLrclib = answer("Song", "Band", "First\nSecond", synced = "[00:01.00] First\n[00:10.00] Second")

    private val reviewSong = MusicMetadata("Cloud Harbor - Winter X Tide", "Cloud Harbor", url = "file:///music/tide.ogg")
    private val reviewWords = "The light is low beside the water\nI count the boats beyond the harbor"

    private fun initialsSearch(artist: String, before: () -> Unit = {}) {
        val respond = fake.handler
        fake.handler = { request ->
            if (request.url.encodedPath == "/youtubei/v1/search" && "W X T" in FakeSpotify.bodyOf(request)) {
                before()
                fun column(runs: String) = """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[$runs]}}}"""
                val title = column("""{"text":"W X T"}""")
                val byline = column("""{"text":${quote(artist)},"navigationEndpoint":{"browseEndpoint":{"browseId":"UCband"}}},{"text":", "},
                    {"text":"Bay Duo"},{"text":" • "},{"text":"A release"},{"text":" • "},{"text":"2:20"}""")
                FakeSpotify.html(request, """{"rows":[{"musicResponsiveListItemRenderer":{"flexColumns":[$title,$byline],"playlistItemData":{"videoId":"vid1"}}}]}""")
            } else respond(request)
        }
    }

    private fun reviewInitialsCache(action: suspend (LookupCache) -> Unit) {
        val file = File.createTempFile("lyrics-local-review", ".json")
        try {
            runBlocking { action(LookupCache(file, Dispatchers.Unconfined)) }
        } finally {
            file.delete()
        }
    }

    @Test
    fun borrowedTimingNeverReplacesAVerseOrTimesTheLinesThatDiffer() = reviewInitialsCache { cache ->
        val playing = reviewSong.copy(lengthMs = 80_000)
        fun words(prefix: String, from: Int, end: Int) = (from until end).joinToString(" ") { "$prefix$it" }
        val lines = (0..9).map { row -> words(if (row == 5) "original" else "shared", row * 20, (row + 1) * 20) }
        val original = lines.joinToString("\n")
        val candidate = lines.mapIndexed { i, line -> (if (i == 5) words("replacement", 100, 120) else line) to (i + 1) * 5_000L }
        everywhere("[${answer("Winter X Tide", reviewSong.artist, original)}]", youTubeMusicPage(*candidate.toTypedArray()), watching("1:20"))
        initialsSearch(reviewSong.artist)
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
        val found = finder.lyricsOf(playing) as Lyrics.Found
        assertEquals(original, found.words)
        assertTrue(found.timesBorrowed)
        assertEquals(lines, found.lines.map { it.text })
        assertEquals(LyricLine.UNMATCHED_CUE, found.lines[5].timeMs)
        assertEquals(20_000L, found.lines[3].timeMs)
        assertEquals(-1, SyncedLyrics.indexAt(found.lines, 32_000, byEar = false))
        val adjusted = LyricsSync.adjust(found.lines, listOf(SyncPoint(20_000, 21_000)))
        assertEquals(LyricLine.UNMATCHED_CUE, adjusted[5].timeMs)
        val kept = finder.firstLook(playing)
        assertTrue(kept.final)
        assertEquals(found, kept.lyrics)
    }

    @Test
    fun aMissAfterTheInitialsUpgradeStillShowsWordsSavedBefore() = reviewInitialsCache { cache ->
        cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(reviewSong)}", """{"words":${quote(reviewWords)},"lines":[]}""")
        everywhere("[]", null)
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
        assertEquals(reviewWords, (finder.firstLook(reviewSong).lyrics as? Lyrics.Found)?.words)
    }

    @Test
    fun aMissAfterTheInitialsUpgradeStillShowsAnotherSitesWordsSavedLongBefore() = reviewInitialsCache { cache ->
        cache.put("18\u0000${RecordingKey.of(reviewSong)}", """{"words":${quote(reviewWords)},"source":"youtube_music","lines":[]}""")
        val shortArtist = MusicMetadata("Band - Winter X Tide", "Band", url = "file:///music/tide.ogg")
        cache.put("18\u0000${RecordingKey.of(shortArtist)}", """{"words":${quote(reviewWords)},"lines":[]}""")
        everywhere("[]", null)
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
        assertEquals(reviewWords, (finder.firstLook(reviewSong).lyrics as? Lyrics.Found)?.words)
        assertEquals(reviewWords, (finder.firstLook(shortArtist).lyrics as? Lyrics.Found)?.words)
    }

    @Test
    fun initialsCacheUpgradeDoesNotBringBackUncheckedNetEaseWords() = reviewInitialsCache { cache ->
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
        everywhere("[]", null)
        for (playing in listOf(
            reviewSong.copy(lengthMs = 140_000),
            MusicMetadata("Band - Winter X Tide", "Band", url = "file:///music/tide.ogg", lengthMs = 140_000)
        )) {
            val oldKey = "17\u0000${RecordingKey.of(playing)}"
            cache.put(oldKey, """{"words":"Old NetEase line","source":"netease","lines":[[1000,"Old NetEase line"]]}""")
            assertEquals(Lyrics.None, finder.firstLook(playing).lyrics)
            assertNull(cache.get("${LyricsFinder.cacheVersion(playing)}\u0000${RecordingKey.of(playing)}"))
        }
    }

    /** NetEase says the review song is instrumental; nothing else has words for it. */
    private fun netEaseSaysReviewSongIsInstrumental() {
        fake.handler = { request ->
            FakeSpotify.html(request, when {
                request.url.host == "lrclib.net" -> "[]"
                request.url.encodedPath == "/api/search/get" ->
                    """{"result":{"songs":[{"id":2,"name":${quote(reviewSong.title)},"artists":[{"name":${quote(reviewSong.artist)}}]}]}}"""
                request.url.host == "music.163.com" -> """{"pureMusic":true,"lrc":{"lyric":""}}"""
                else -> """{"results":[]}"""
            })
        }
    }

    @Test
    fun aRecordingNetEaseSaysIsInstrumentalKeepsNoneOfItsOldPlainWordsAfterTheInitialsUpgrade() = reviewInitialsCache { cache ->
        netEaseSaysReviewSongIsInstrumental()
        // NetEase's untimed words, kept before its checks, for a title the initials lookup reads.
        cache.put("18\u0000${RecordingKey.of(reviewSong)}", """{"words":"Old words","lines":[],"source":"netease"}""")
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
        assertEquals(Lyrics.Instrumental, finder.lyricsOf(reviewSong))
        fake.handler = { throw IOException("offline") }
        assertEquals(Lyrics.Unavailable, finder.lyricsOf(reviewSong))
    }

    @Test
    fun netEasesPlainWordsKeptJustBeforeTheInitialsUpgradeGoOnceItSaysTheRecordingIsInstrumental() = reviewInitialsCache { cache ->
        netEaseSaysReviewSongIsInstrumental()
        // Kept after NetEase's checks, so they aren't checked again, but the initials upgrade looks the song up again.
        cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(reviewSong)}", """{"words":"Old words","lines":[],"source":"netease"}""")
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
        assertEquals(Lyrics.Instrumental, finder.lyricsOf(reviewSong))
        fake.handler = { throw IOException("offline") }
        assertEquals(Lyrics.Unavailable, finder.lyricsOf(reviewSong))
    }

    @Test
    fun initialsTimingSkipsBorrowingWhenPlayerGivesNoLength() {
        val page = youTubeMusicPage(reviewWords.lines()[0] to 2_000, reviewWords.lines()[1] to 7_000)
        everywhere("[${answer("Winter X Tide", reviewSong.artist, reviewWords)}]", page, watching("2:20"))
        initialsSearch(reviewSong.artist)
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0)
        val noLength = reviewSong.copy(lengthMs = null, heardLengthMs = null)
        val found = runBlocking { finder.lyricsOf(noLength) } as Lyrics.Found
        assertTrue(found.lines.isEmpty())
    }

    @Test
    fun nonJsonInitialsReplySettlesPlainWordsWithoutRetrying() = reviewInitialsCache { cache ->
        val playing = reviewSong.copy(lengthMs = 140_000)
        everywhere("[${answer("Winter X Tide", playing.artist, reviewWords)}]", null)
        val respond = fake.handler
        fake.handler = { request ->
            if (request.url.encodedPath == "/youtubei/v1/search" && "W X T" in FakeSpotify.bodyOf(request)) {
                FakeSpotify.html(request, "<html>not json</html>")
            } else respond(request)
        }
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
        val found = finder.lyricsOf(playing) as Lyrics.Found
        assertTrue(found.lines.isEmpty())
        assertFalse(found.retryTiming)
        assertTrue(finder.firstLook(playing).final)
    }

    @Test
    fun aCoversOriginalWordsAreNotTimedByTheCoversInitials() = reviewInitialsCache { cache ->
        val playing = reviewSong.copy(lengthMs = 140_000)
        val page = youTubeMusicPage(reviewWords.lines()[0] to 2_000, reviewWords.lines()[1] to 7_000)
        everywhere("[]", page, watching("2:20"))
        initialsSearch(playing.artist)
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
        val original = Lyrics.Found(reviewWords, source = LyricsFinder.LRCLIB + LyricsFinder.OF_THE_ORIGINAL)
        assertEquals(Lyrics.Found(reviewWords, source = original.source), finder.retimed(playing, original))
        assertFalse(fake.requestBodies.any { "W X T" in it })
        // The cover's own words are.
        val own = Lyrics.Found(reviewWords, source = LyricsFinder.LRCLIB)
        assertEquals(listOf(2_000L, 7_000L), (finder.retimed(playing, own) as Lyrics.Found).lines.map { it.timeMs })
    }

    @Test
    fun aRejectedInitialsQueryDoesNotRepeatOnEveryOpen() {
        for (code in listOf(400, 404, 410, 422)) checkInitialsRetry(code, retry = false)
    }

    @Test
    fun aBusyInitialsSearchCanStillTimeTheWordsOnTheNextOpen() {
        for (code in listOf(408, 429, 503)) checkInitialsRetry(code, retry = true)
    }

    @Test
    fun anOfflineInitialsSearchCanStillTimeTheWordsOnTheNextOpen() {
        checkInitialsRetry(code = null, retry = true)
    }

    private fun checkInitialsRetry(code: Int?, retry: Boolean) = reviewInitialsCache { cache ->
        val playing = reviewSong.copy(lengthMs = 140_000)
        val page = youTubeMusicPage(reviewWords.lines()[0] to 2_000, reviewWords.lines()[1] to 7_000)
        everywhere("[${answer("Winter X Tide", playing.artist, reviewWords)}]", page, watching("2:20"))
        initialsSearch(playing.artist)
        val respond = fake.handler
        val searches = java.util.concurrent.atomic.AtomicInteger()
        fake.handler = { request ->
            val initials = request.url.encodedPath == "/youtubei/v1/search" && "W X T" in FakeSpotify.bodyOf(request)
            if (initials && (searches.incrementAndGet() == 1 || !retry)) {
                if (code == null) throw IOException("offline")
                FakeSpotify.html(request, "", code = code)
            } else respond(request)
        }
        suspend fun reopen() = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache).lyricsOf(playing) as Lyrics.Found
        val first = reopen()
        assertEquals(reviewWords, first.words)
        assertTrue(first.lines.isEmpty())
        assertEquals(1, searches.get())
        val later = reopen()
        assertEquals(reviewWords, later.words)
        assertEquals("HTTP $code", if (retry) listOf(2_000L, 7_000L) else emptyList(), later.lines.map { it.timeMs })
        assertEquals(later.lines, reopen().lines)
        assertEquals("HTTP $code", if (retry) 2 else 1, searches.get())
    }

    @Test
    fun aTimedOutInitialsSearchLeavesThePlainWordsToBeTimedNextTime() = reviewInitialsCache { cache ->
        val playing = reviewSong.copy(lengthMs = 140_000)
        val page = youTubeMusicPage(reviewWords.lines()[0] to 2_000, reviewWords.lines()[1] to 7_000)
        everywhere("[${answer("Winter X Tide", playing.artist, reviewWords)}]", page, watching("2:20"))
        // The first search is held past the lookup's time, as a slow network holds it.
        val searches = java.util.concurrent.atomic.AtomicInteger()
        val held = CountDownLatch(1)
        initialsSearch(playing.artist) { if (searches.getAndIncrement() == 0) held.await() }
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
        try {
            assertTrue((finder.lyricsOf(playing, timeoutMs = 1_500) as Lyrics.Found).lines.isEmpty())
        } finally {
            held.countDown()
        }
        assertEquals(1, searches.get())
        assertEquals(listOf(2_000L, 7_000L), (finder.lyricsOf(playing) as Lyrics.Found).lines.map { it.timeMs })
    }

    @Test
    fun anExactYouTubeMusicVideoIsAskedWithoutSearchingForInitials() {
        val page = youTubeMusicPage(reviewWords.lines()[0] to 2_000, reviewWords.lines()[1] to 7_000)
        everywhere("[${answer("Winter X Tide", reviewSong.artist, reviewWords)}]", page, watching("2:20"))
        initialsSearch(reviewSong.artist)
        val respond = fake.handler
        fake.handler = { request ->
            if (request.url.encodedPath == "/youtubei/v1/next" && "abcdefghijk" in FakeSpotify.bodyOf(request)) {
                FakeSpotify.html(request, "{}")
            } else respond(request)
        }
        val asked = mutableListOf<String>()
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, youTubeMusicSong = {
            asked += it.title
            "vid1"
        })
        val playing = reviewSong.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        val words = runBlocking { finder.lyricsOf(playing) } as Lyrics.Found
        assertEquals(reviewWords, words.words)
        assertEquals(emptyList<String>(), asked)
        assertTrue(words.lines.isEmpty())
        assertFalse(fake.requestBodies.any { "W X T" in it })
    }

    @Test
    fun initialsAreSearchedOnYouTubeMusicOnlyNotInTheLinkMatcher() {
        everywhere("[${answer("Winter X Tide", reviewSong.artist, reviewWords)}]", null)
        val matcher = ExactMatcher(fake.client(), country = "US")
        val asked = mutableListOf<String>()
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, youTubeMusicSong = {
            if (it.title != "W X T") null else {
                asked += it.title
                matcher.find(MusicService.YOUTUBE_MUSIC, it)?.substringAfter("watch?v=")
            }
        })
        assertEquals(reviewWords, (runBlocking { finder.lyricsOf(reviewSong.copy(lengthMs = 140_000)) } as Lyrics.Found).words)
        assertTrue(fake.requestBodies.any { "W X T" in it })
        assertFalse(fake.requestedUrls.any { "W%20X%20T" in it && !it.startsWith("https://music.youtube.com/") })
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun aLocalTitleCanGetTimingFromItsInitialsWhenTheWordsMatch() {
        val title = "Winter X Tide (Night Drive)"
        val artist = "Cloud Harbor"
        val playing = MusicMetadata("$artist - $title", artist, lengthMs = 140_000, url = "file:///music/tide.ogg")
        val first = "The light is low beside the water"
        val second = "I count the boats beyond the harbor"
        val third = "The moon goes down behind the houses"
        val words = "$first\n$second\n$third"
        val sheet = "[${answer(title, artist, words)}]"
        val timed = youTubeMusicPage(first to 2_000, second to 7_000, third to 11_000)
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, youTubeMusicSong = {
            "vid1".takeIf { _ -> it.title == "W X T" && it.artist == artist }
        })
        everywhere(sheet, timed, next = watching("2:20"))
        initialsSearch(artist)
        val found = runBlocking { finder.lyricsOf(playing) } as Lyrics.Found
        assertEquals(listOf(2_000L, 7_000L, 11_000L), found.lines.map { it.timeMs })
        assertEquals(words, found.words)

        // Each miss is final: the plain words are kept, with nothing to try again.
        fun missed() {
            val plain = runBlocking { finder.lyricsOf(playing) } as Lyrics.Found
            assertTrue(plain.lines.isEmpty())
            assertFalse(plain.retryTiming)
        }

        everywhere(sheet, timed, next = "{}")
        initialsSearch(artist)
        missed()

        everywhere(sheet, timed, next = watching("3:20"))
        initialsSearch(artist)
        missed()

        everywhere(sheet, timed, next = watching("2:20", type = "OMV"))
        initialsSearch(artist)
        missed()

        everywhere(sheet, youTubeMusicPage("Unrelated verse" to 2_000, "Different chorus" to 7_000), next = watching("2:20"))
        initialsSearch(artist)
        missed()
    }

    @Test
    fun aLocalTitleWithInitialsIsCheckedAgainWhenItsOldWordsHaveNoTiming() {
        val artist = "Cloud Harbor"
        val playing = MusicMetadata("$artist - Winter X Tide", artist, lengthMs = 140_000, recordingId = "in.krosbits.musicolet:test-track")
        val file = File.createTempFile("lyrics-initials", ".json").apply { delete(); deleteOnExit() }
        val cache = LookupCache(file, Dispatchers.Unconfined)
        val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache, youTubeMusicSong = {
            "vid1".takeIf { _ -> it.title == "W X T" }
        })
        val first = "The light is low beside the water"
        val middle = "I count the boats"
        val last = "beyond the harbor"
        val words = "$first\n$middle $last"
        val old = """{"words":${quote(words)},"lines":[]}"""
        try {
            runBlocking {
                val oldKey = "${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(playing)}"
                cache.put(oldKey, """{"words":${quote(words)},"lines":[[1000,${quote(first)}]]}""")
                assertEquals(listOf(1_000L), (finder.lyricsOf(playing) as Lyrics.Found).lines.map { it.timeMs })
                assertTrue(fake.requestedUrls.isEmpty())

                cache.put(oldKey, old)
                cache.put("18\u0000${RecordingKey.of(playing)}", old)
                fake.handler = { throw IOException("offline") }
                assertEquals(words, (finder.firstLook(playing).lyrics as Lyrics.Found).words)

                val sheet = "[${answer("Winter X Tide", artist, words)}]"
                everywhere(sheet, youTubeMusicPage(first to 2_000, middle to 7_000, last to 9_000), next = watching("2:20"))
                initialsSearch(artist)
                assertEquals(listOf(2_000L, 7_000L), (finder.lyricsOf(playing) as Lyrics.Found).lines.map { it.timeMs })
                assertTrue(finder.cachedLineSets(playing).contains(listOf(first, "$middle $last")))
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun anExactRecordingsOwnTimedLyricsBeatSearchResults() {
        everywhere("[$timedOnLrclib]", youTubeMusicPage("Own first" to 12_000, "Own second" to 15_500))
        val known = song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        assertEquals("Own first\nOwn second", (runBlocking { withYouTubeMusic().lyricsOf(known) } as Lyrics.Found).words)
    }

    @Test
    fun anExactRecordingsOwnTimedLyricsAreItsWordsWhateverLrclibMarks() {
        // Timed for this very video, they're sung in it, so LRCLIB's marks hold nothing back. In capitals, the other
        // copies are waited for, for their case, so their marks are seen.
        everywhere("[${instrumentalCopy()},${instrumentalCopy()}]", youTubeMusicPage("OWN FIRST LINE" to 12_000, "OWN SECOND LINE" to 15_500))
        val known = song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        val own = runBlocking { withYouTubeMusic().lyricsOf(known) } as Lyrics.Found
        assertEquals("own first line\nown second line", own.words.lowercase())
        assertEquals(false, own.markedInstrumental)
    }

    @Test
    fun anExactRecordingsOwnTimedLyricsAreShownWithoutWaitingForTheOthers() {
        everywhere("[$timedOnLrclib]", youTubeMusicPage("Own first" to 12_000, "Own second" to 15_500))
        val answers = fake.handler
        val held = CountDownLatch(1)
        // LRCLIB and NetEase answer late, as NetEase does: waiting for them would hold the words up.
        fake.handler = { request ->
            if (request.url.host in setOf("lrclib.net", "music.163.com")) held.await()
            answers(request)
        }
        val known = song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        try {
            val first = runBlocking { withTimeout(10_000) { withYouTubeMusic().firstLook(known, timeoutMs = 30_000) } }
            assertEquals("Own first\nOwn second", (first.lyrics as Lyrics.Found).words)
        } finally {
            held.countDown()
        }
    }

    @Test
    fun exactPlayingVideoIsUsedInsteadOfASearchMatch() {
        everywhere("[]", youTubeMusicPage("First" to 12_000, "Second" to 15_500))
        val known = song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        runBlocking { withYouTubeMusic("wrong000000").lyricsOf(known) }
        assertTrue(fake.requestBodies.any { it.contains("\"videoId\":\"abcdefghijk\"") })
        assertFalse(fake.requestBodies.any { it.contains("wrong000000") })
        fake.requestBodies.clear()
        runBlocking { finder().lyricsOf(known) }
        assertTrue(fake.requestBodies.any { it.contains("\"videoId\":\"abcdefghijk\"") })
    }

    @Test
    fun youTubeMusicsTimedWordsWin() {
        everywhere("[$timedOnLrclib]", youTubeMusicPage("♪" to 0, "Erste" to 12_000, "Zweite" to 15_500))
        assertEquals(
            // The note at the start is a pause, as it's long enough.
            Lyrics.Found("Erste\nZweite", listOf(LyricLine(0, ""), LyricLine(12_000, "Erste"), LyricLine(15_500, "Zweite")), source = LyricsFinder.YOUTUBE_MUSIC),
            runBlocking { withYouTubeMusic().lyricsOf(song) }
        )
        // The song's page is asked for by its video, and the words as YouTube Music's app, which gets them timed.
        val next = fake.requestBodies[fake.requestedUrls.indexOfFirst { it.startsWith("https://music.youtube.com/youtubei/v1/next") }]
        assertEquals(true, next.contains(""""videoId":"vid1${'"'}""") && next.contains("WEB_REMIX"))
        val browse = fake.requestBodies[fake.requestedUrls.indexOfFirst { it.startsWith("https://music.youtube.com/youtubei/v1/browse") }]
        assertEquals(true, browse.contains(""""browseId":"MPLYt_words${'"'}""") && browse.contains("ANDROID_MUSIC"))
    }

    /** YouTube Music's page for video vid1, a song [length] long, or a video, with a page for its words. */
    private fun watching(length: String, type: String = "ATV") =
        """{"tabs":[{"browseEndpoint":{"browseId":"MPLYt_words"}}],"panel":{"playlistPanelVideoRenderer":{"videoId":"vid1","title":{"runs":[{"text":"Song"}]},""" +
            """"longBylineText":{"runs":[{"text":"Band"}]},"lengthText":{"runs":[{"text":"$length"}]},"musicVideoType":"MUSIC_VIDEO_TYPE_$type"}}}"""

    @Test
    fun youTubeMusicsWordsForAnotherEditGiveWayToWordsForThisOne() {
        val edit = youTubeMusicPage("Erste" to 10_200, "Zweite" to 13_100)
        // LRCLIB's, timed for a recording as long as the one playing, 4:22.
        val asLong = timedOnLrclib.dropLast(1) + ""","duration":262}"""
        val lrclibWords = Lyrics.Found("First\nSecond", listOf(LyricLine(1_000, "First"), LyricLine(10_000, "Second")), 262_000, LyricsFinder.LRCLIB)
        val playing = song.copy(lengthMs = 262_000)
        everywhere("[$asLong]", edit, next = watching("2:54"))
        assertEquals(lrclibWords, runBlocking { withYouTubeMusic().lyricsOf(playing) })
        // Up to 3 seconds apart is the same recording, so YouTube Music's, as it's first.
        everywhere("[$asLong]", edit, next = watching("4:24"))
        assertEquals(264_000L, (runBlocking { withYouTubeMusic().lyricsOf(playing) } as Lyrics.Found).lengthMs)
        everywhere("[$asLong]", edit, next = watching("4:25"))
        assertEquals(LyricsFinder.YOUTUBE_MUSIC, (runBlocking { withYouTubeMusic().lyricsOf(playing) } as Lyrics.Found).source)
        // With nothing timed as well for this one, they stay, saying what they're timed for, so they can be put in time by hand.
        val untimed = answer("Song", "Band", "First\nSecond").dropLast(1) + ""","duration":262}"""
        val other = timedOnLrclib.dropLast(1) + ""","duration":174}"""
        listOf("[$untimed]", "[$other]", "[$timedOnLrclib]", "[]").forEach { lrclib ->
            everywhere(lrclib, edit, next = watching("2:54"))
            val found = runBlocking { withYouTubeMusic().lyricsOf(playing) } as Lyrics.Found
            assertEquals(lrclib, LyricsFinder.YOUTUBE_MUSIC to 174_000L, found.source to found.lengthMs)
            assertEquals(false, found.timedFor(playing.lengthMs))
        }
        // With no telling which edit plays, they're as good as any.
        everywhere("[$asLong]", edit, next = watching("2:54"))
        assertEquals(LyricsFinder.YOUTUBE_MUSIC, (runBlocking { withYouTubeMusic().lyricsOf(song) } as Lyrics.Found).source)
        // A video's length isn't its song's, which it may open with more than.
        everywhere("[$asLong]", edit, next = watching("2:54", type = "OMV"))
        assertEquals(LyricsFinder.YOUTUBE_MUSIC to null, (runBlocking { withYouTubeMusic().lyricsOf(playing) } as Lyrics.Found).let { it.source to it.lengthMs })
    }

    @Test
    fun youTubeMusicsUntimedWordsGiveWayToTimedOnes() {
        everywhere("[$timedOnLrclib]", youTubeMusicPage("Erste" to null, "Zweite" to null))
        assertEquals(Lyrics.Found("First\nSecond", listOf(LyricLine(1_000, "First"), LyricLine(10_000, "Second")), source = LyricsFinder.LRCLIB), runBlocking { withYouTubeMusic().lyricsOf(song) })
        // With none elsewhere, they're the words.
        everywhere("[]", youTubeMusicPage("Erste" to null, "♪" to null, "Zweite" to null))
        assertEquals(Lyrics.Found("Erste\nZweite", source = LyricsFinder.YOUTUBE_MUSIC), runBlocking { withYouTubeMusic().lyricsOf(song) })
    }

    @Test
    fun wordsTimedBadlyGiveWayToWordsTimedWell() {
        // Two lines of eight syllables each, in about half a second.
        val rushed = answer(
            "Song", "Band", "",
            synced = "[00:43.48] 金色のブレス\n[00:44.64] きらめいたピアス\n[00:45.20] Ah ブローした髪を\n[02:14.35] たそがれのワイン\n[02:14.99] Ah 振りまわす恋を\n[02:22.20] 楽しんで 罪さ"
        )
        everywhere("[$rushed]", youTubeMusicPage("街角のテレフォン" to 24_520, "流し目の彼女" to 28_160))
        assertEquals(listOf(LyricLine(24_520, "街角のテレフォン"), LyricLine(28_160, "流し目の彼女")), (runBlocking { withYouTubeMusic().lyricsOf(song) } as Lyrics.Found).lines)
        // Still timed, they beat untimed words: they mostly follow the song, and can be put in time by hand.
        everywhere("[$rushed]", youTubeMusicPage("街角のテレフォン" to null))
        assertEquals(6, (runBlocking { withYouTubeMusic().lyricsOf(song) } as Lyrics.Found).lines.size)
        // Timed badly, LRCLIB's words don't stop other places from being asked for timed ones.
        everywhere("[$rushed]", null)
        runBlocking { withYouTubeMusic().lyricsOf(song) }
        assertEquals(true, fake.requestedUrls.any { it.startsWith("https://music.163.com/api/search/get") })
    }

    @Test
    fun withoutYouTubeMusicsWordsTheOthersStillCount() {
        val lrclibWords = Lyrics.Found("First\nSecond", listOf(LyricLine(1_000, "First"), LyricLine(10_000, "Second")), source = LyricsFinder.LRCLIB)
        // Not on YouTube Music.
        everywhere("[$timedOnLrclib]", youTubeMusicPage("Erste" to 1))
        assertEquals(lrclibWords, runBlocking { withYouTubeMusic(videoId = null).lyricsOf(song) })
        // On it, but with no lyrics page, or a page that says there are none.
        everywhere("[$timedOnLrclib]", youTubeMusicPage("Erste" to 1), next = "{}")
        assertEquals(lrclibWords, runBlocking { withYouTubeMusic().lyricsOf(song) })
        everywhere("[$timedOnLrclib]", """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"musicMessageModel":{"text":"Lyrics not available"}}}}}}}}""")
        assertEquals(lrclibWords, runBlocking { withYouTubeMusic().lyricsOf(song) })
        everywhere("[$timedOnLrclib]", youTubeMusicPage("♪" to 0))
        assertEquals(lrclibWords, runBlocking { withYouTubeMusic().lyricsOf(song) })
        // Offline, an error, or something that isn't JSON.
        everywhere("[$timedOnLrclib]", null)
        assertEquals(lrclibWords, runBlocking { withYouTubeMusic().lyricsOf(song) })
        everywhere("[$timedOnLrclib]", "not json")
        assertEquals(lrclibWords, runBlocking { withYouTubeMusic().lyricsOf(song) })
        fake.handler = { request ->
            if (request.url.host == "music.youtube.com") FakeSpotify.html(request, "{}", code = 500) else FakeSpotify.html(request, "[$timedOnLrclib]")
        }
        assertEquals(lrclibWords, runBlocking { withYouTubeMusic().lyricsOf(song) })
        // Too slow to wait for.
        fake.handler = { request ->
            if (request.url.host == "music.youtube.com") Thread.sleep(2_000)
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[$timedOnLrclib]" else "{}")
        }
        assertEquals(lrclibWords, runBlocking { withYouTubeMusic().lyricsOf(song, timeoutMs = 500) })
        // Nowhere has them: none. YouTube Music having none doesn't mean the song has none, so with
        // LRCLIB not answering, that's what's said.
        everywhere("[]", null, next = "{}")
        assertEquals(Lyrics.None, runBlocking { withYouTubeMusic().lyricsOf(song) })
        fake.handler = { request ->
            if (request.url.host == "music.youtube.com") FakeSpotify.html(request, "{}") else FakeSpotify.html(request, "busy", code = 503)
        }
        assertEquals(Lyrics.Unavailable, runBlocking { withYouTubeMusic().lyricsOf(song) })
        // Nothing answers at all.
        fake.handler = { request -> FakeSpotify.html(request, "busy", code = 503) }
        assertEquals(Lyrics.Unavailable, runBlocking { withYouTubeMusic().lyricsOf(song) })
    }

    @Test
    fun wordsKeptBeforeYouTubeMusicWasAskedAreAskedAgain() {
        val file = File.createTempFile("lyrics", ".json").apply { delete(); deleteOnExit() }
        val cache = LookupCache(file, Dispatchers.Unconfined)
        val old = """{"words":"Old words","lines":[[1000,"Old words"]]}"""
        runBlocking { cache.put("${SongNames.normalize("Song")}\u0000${SongNames.normalize("Band")}", old) }
        val kept = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = cache)
        respond("[$timedOnLrclib]")
        assertEquals("First\nSecond", (runBlocking { kept.lyricsOf(song) } as Lyrics.Found).words)
    }

    /** Asphalt Lady's opening, timed by guesswork, as NetEase has it. */
    private val guessed = "[00:24.52] 街角のテレフォン\n[00:28.16] 流し目の彼女\n[00:33.40] Ah　グラビアみたいな\n[00:34.00] 長い脚　めまいさ\n" +
        "[00:43.48] 金色のブレス\n[00:44.64] きらめいたピアス\n[00:45.20] Ah　ブローした髪を\n[00:56.28] くびすじに跳ねた\n" +
        "[00:59.80] 誘いの言葉には　ウィンク\n[01:04.08] つれなく返すだけ　シャクだね\n[01:07.24] Shock!　君はアスファルト・レディ"

    /** The same, well timed in romaji, two lines at a time, under the song's bare name. */
    private val romaji = "[00:24.33] Machikado no terefuon nagashime no kanojo\n[00:31.82] Aah gurabia mitaina nagai ashi memaisa\n" +
        "[00:39.77] Kin'iro no buresu kirameita piasu\n[00:47.11] Aah buro- shita kami o ku Bisujini haneta\n" +
        "[00:55.81] Sasoi no kotoba ni wa whinku\n[01:03.53] Tsurenaku kaesu dake shaku da ne\n[01:12.20] Shock! kimi wa asufuaruto redi"

    private val remix = MusicMetadata("ASPHALT LADY (2018 Remix) (2024 Remaster)", "S.Kiyotaka & Omega Tribe")

    /** LRCLIB has the remix's words timed by guesswork, and [bare] under the song's bare name. */
    private fun remixWords(vararg bare: String) {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("track_name") == remix.title ->
                    FakeSpotify.html(request, "[${answer(remix.title, remix.artist, "", synced = guessed)}]")
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[${bare.joinToString(",")}]")
                url.host == "music.163.com" -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
    }

    @Test
    fun wordsTimedByGuessworkTakeTheTimesOfTheSameWordsWellTimedElsewhere() {
        remixWords(answer("Asphalt Lady", "Sugiyama Kiyotaka & Omega Tribe", "", synced = romaji))
        val found = found(remix) as Lyrics.Found
        // When each line is really sung, to a second or two: the words stay as they were, in Japanese.
        val sung = listOf(24_000L, 28_000L, 31_000L, 35_000L, 39_000L, 43_000L, 46_000L, 50_000L, 54_000L, 63_500L, 71_000L)
        assertEquals(SyncedLyrics.parse(guessed).map { it.text }, found.lines.map { it.text })
        found.lines.forEachIndexed { index, line -> assertTrue("${line.text} at ${line.timeMs}", abs(line.timeMs - sung[index]) <= 2_500) }
    }

    @Test
    fun untimedWordsWithABlankLineBetweenTheirPartsTakeACopysTimesForTheSungLinesOnly() {
        // LRCLIB has the song well timed in romaji, under its own name.
        val song = MusicMetadata("Asphalt Lady", "S.Kiyotaka & Omega Tribe")
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[${answer(song.title, song.artist, "", synced = romaji)}]" else """{"results":[]}""")
        }
        // The words as another place has them: in Japanese, untimed, with a line of one space between their parts.
        val sung = SyncedLyrics.parse(guessed).map { it.text }
        val untimed = Lyrics.Found((sung.take(4) + " " + sung.drop(4)).joinToString("\n"), source = LyricsFinder.NETEASE)
        val better = runBlocking { finder().retimed(song, untimed) } as Lyrics.Found
        assertEquals(untimed.words, better.words)
        // Each sung line gets a time, and the blank one is no line.
        assertEquals(sung, better.lines.map { it.text })
        assertEquals("${LyricsFinder.NETEASE}, timed by ${LyricsFinder.LRCLIB}", better.source)
    }

    @Test
    fun wordsTakeNoTimesFromACopyOfAnotherLength() {
        val sung = "First line of it\nSecond line of it"
        val timed = "[00:10.00] First line of it\n[00:15.00] Second line of it"
        fun copy(duration: String) = answer("Song", "Band", "", synced = timed).dropLast(1) + duration + "}"
        fun retimed(song: MusicMetadata, ofWordsMs: Long?, vararg copies: String): Lyrics.Found {
            fake.handler = { request ->
                FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[${copies.joinToString(",")}]" else """{"results":[]}""")
            }
            return runBlocking { finder().retimed(song, Lyrics.Found(sung, lengthMs = ofWordsMs, source = LyricsFinder.NETEASE)) } as Lyrics.Found
        }
        val song = MusicMetadata("Song", "Band")
        for ((playing, ofWordsMs, isTimed) in listOf(
            Triple(song.copy(lengthMs = 203_000), null, true),
            Triple(song.copy(lengthMs = 204_000), null, false),
            Triple(song.copy(heardLengthMs = 260_000), null, false),
            Triple(song, 197_000L, true),
            Triple(song, 196_000L, false),
            Triple(song.copy(lengthMs = 200_000), 260_000L, false),
            Triple(song, null, true)
        )) {
            val found = retimed(playing, ofWordsMs, copy(""","duration":200.0"""))
            assertEquals("$playing $ofWordsMs", isTimed, found.lines.isNotEmpty())
            // They're then of a recording as long as the copy's.
            assertEquals("$playing $ofWordsMs", if (isTimed) 200_000L else ofWordsMs, found.lengthMs)
        }
        // Past one of another length there may be one as long, and one that doesn't say may be.
        assertEquals(203_000L, retimed(song.copy(lengthMs = 204_000), null, copy(""","duration":200.0"""), copy(""","duration":203.0""")).lengthMs)
        val unsaid = retimed(song.copy(lengthMs = 204_000), null, copy(""))
        assertTrue(unsaid.lines.isNotEmpty())
        assertNull(unsaid.lengthMs)
    }

    @Test
    fun aLineIsKeptWithItsWordTimesAndItsEndOnlyWhereItHasThemAndReadBackTheSame() {
        val file = File.createTempFile("lyrics-lines", ".json").apply { delete(); deleteOnExit() }
        val song = MusicMetadata("Song", "Band")
        val found = Lyrics.Found(
            "One\nTwo\nThree\nFour\nFive",
            listOf(
                // An end at the very start is still an end.
                LyricLine(0, "One", endMs = 0),
                LyricLine(1_000, "Two"),
                LyricLine(2_000, "Three", listOf(TimedWord(2_000, "Three"))),
                LyricLine(3_000, "Four", endMs = 3_500),
                LyricLine(4_000, "Five", listOf(TimedWord(4_000, "Five")), endMs = 4_500)
            ),
            lengthMs = 5_000,
            source = LyricsFinder.LRCLIB
        )
        fun kept() = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        runBlocking { kept().keep(song, found) }
        assertEquals(LyricsFinder.FirstLook(found, final = true), runBlocking { kept().firstLook(song) })
        // A length of nothing is no length.
        runBlocking { kept().keep(song, found.copy(lengthMs = 0)) }
        assertEquals(LyricsFinder.FirstLook(found.copy(lengthMs = null), final = true), runBlocking { kept().firstLook(song) })
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anotherTakeUnderTheBareNameLendsNoTimes() {
        // A live take, a minute later throughout.
        val live = SyncedLyrics.parse(romaji).joinToString("\n") { "[${"%02d".format((it.timeMs + 60_000) / 60_000)}:${"%05.2f".format((it.timeMs + 60_000) % 60_000 / 1000.0)}] ${it.text}" }
        remixWords(answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = live))
        assertEquals(SyncedLyrics.parse(guessed), (found(remix) as Lyrics.Found).lines)
        // Nor does someone else's song of that name, another song, or words timed by guesswork too.
        remixWords(
            answer("Asphalt Lady", "Someone Else", "", synced = romaji),
            answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = "[00:24.00] Yesterday all my troubles\n[00:31.00] Seemed so far away\n[00:39.00] Now it looks as though"),
            answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = guessed)
        )
        assertEquals(SyncedLyrics.parse(guessed), (found(remix) as Lyrics.Found).lines)
        // LRCLIB not answering for the bare name, the words are as found.
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("track_name") == remix.title ->
                    FakeSpotify.html(request, "[${answer(remix.title, remix.artist, "", synced = guessed)}]")
                url.host == "lrclib.net" -> throw IOException("offline")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        assertEquals(SyncedLyrics.parse(guessed), (found(remix) as Lyrics.Found).lines)
    }

    /** [lrc]'s lines, each [byMs] later. */
    private fun shifted(lrc: String, byMs: Long) = SyncedLyrics.parse(lrc).joinToString("\n") {
        val at = it.timeMs + byMs
        "[${"%02d".format(at / 60_000)}:${"%05.2f".format(at % 60_000 / 1000.0)}] ${it.text}"
    }

    /** [answer] saying how long its recording lasts. */
    private fun lasting(answer: String, seconds: Double) = answer.dropLast(1) + ""","duration":$seconds}"""

    /** Asphalt Lady's opening, evenly timed but for another edit, 9 seconds early, as NetEase's other copy has it. */
    private val early = shifted(guessed.replace("[00:34.00]", "[00:35.60]").replace("[00:44.64]", "[00:42.80]"), -9_000)

    /** LRCLIB has the remix's words timed [early] under its full name, the store knows it [storeSeconds] long, and [bare] under its bare name. */
    private fun remixTimedEarly(vararg bare: String, storeSeconds: Double? = null) {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("track_name") == remix.title ->
                    FakeSpotify.html(request, "[${answer(remix.title, remix.artist, "", synced = early)}]")
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[${bare.joinToString(",")}]")
                url.encodedPath == "/search" && storeSeconds != null -> FakeSpotify.html(
                    request,
                    """{"results":[{"trackId":7,"trackName":"Asphalt Lady (2018 Remix) [2024 Remaster]","artistName":"S.Kiyotaka & Omega Tribe","trackTimeMillis":${(storeSeconds * 1000).toLong()}}]}"""
                )
                url.host == "music.163.com" -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
    }

    /** A longer take can have two copies that agree, with a last line sung after this one's end, where nothing would be followed. */
    @Test
    fun wordsTakeNoTimesPastTheEndOfTheSong() {
        // Their last lines are at 72.2 and 72.8 seconds.
        val copies = arrayOf(
            lasting(answer("Asphalt Lady", "Sugiyama Kiyotaka & Omega Tribe", "", synced = romaji), 78.0),
            lasting(answer("ASPHALT LADY", "S.Kiyotaka & Omega Tribe", "", synced = shifted(romaji, 600)), 79.0)
        )
        remixTimedEarly(*copies)
        val timed = SyncedLyrics.parse(early)
        for ((lengthMs, moves) in listOf(69_799L to false, 69_800L to true)) {
            for (song in listOf(remix.copy(lengthMs = lengthMs), remix.copy(heardLengthMs = lengthMs))) {
                assertEquals("$song", moves, (found(song) as Lyrics.Found).lines != timed)
            }
            // Or by the recording its words are of, when the song doesn't say.
            val own = Lyrics.Found(timed.joinToString("\n") { it.text }, timed, lengthMs = lengthMs, source = LyricsFinder.NETEASE)
            assertEquals("$lengthMs", moves, (runBlocking { finder().retimed(remix, own) } as Lyrics.Found).lines != timed)
        }
    }

    private val sungAt = listOf(24_000L, 28_000L, 31_000L, 35_000L, 39_000L, 43_000L, 46_000L, 50_000L, 54_000L, 63_500L, 71_000L)

    @Test
    fun wordsTimedForAnotherEditTakeTheTimesTwoCopiesAgreeOn() {
        val unmeasured = answer("Asphalt Lady", "Sugiyama Kiyotaka & Omega Tribe", "", synced = romaji)
        val copies = arrayOf(
            lasting(unmeasured, 309.0),
            lasting(answer("ASPHALT LADY", "S.Kiyotaka & Omega Tribe", "", synced = shifted(romaji, 600)), 312.0)
        )
        // One copy is exactly 15 seconds shorter and still counts.
        remixTimedEarly(*copies, storeSeconds = 324.0)
        val found = found(remix) as Lyrics.Found
        assertEquals(SyncedLyrics.parse(early).map { it.text }, found.lines.map { it.text })
        found.lines.forEachIndexed { index, line -> assertTrue("${line.text} at ${line.timeMs}", abs(line.timeMs - sungAt[index]) <= 2_500) }
        // One millisecond further apart, only one copy counts, so the original timing stays.
        remixTimedEarly(*copies, storeSeconds = 324.001)
        assertEquals(SyncedLyrics.parse(early), (found(remix) as Lyrics.Found).lines)
        // Without a length for the first copy there's no reason to rule it out.
        remixTimedEarly(unmeasured, copies[1], storeSeconds = 324.001)
        assertEquals(found, found(remix))
        // The song's own length, or what's heard of it, says it before a store does.
        for (song in listOf(remix.copy(lengthMs = 324_000), remix.copy(heardLengthMs = 324_000))) {
            remixTimedEarly(*copies, storeSeconds = 324.001)
            assertEquals("$song", found.lines, (found(song) as Lyrics.Found).lines)
        }
        for (song in listOf(remix.copy(lengthMs = 324_001), remix.copy(heardLengthMs = 324_001))) {
            remixTimedEarly(*copies, storeSeconds = 324.0)
            assertEquals("$song", SyncedLyrics.parse(early), (found(song) as Lyrics.Found).lines)
        }
    }

    @Test
    fun wordsSungPastTheRecordingsEndAreAnothers() {
        for ((lines, playing, timed) in listOf(
            Triple(listOf(LyricLine(203_000, "Sung")), 200_000L, true),
            Triple(listOf(LyricLine(203_001, "Sung")), 200_000L, false),
            Triple(listOf(LyricLine(203_001, "Sung")), null, true),
            Triple(listOf(LyricLine(1_000, "Sung"), LyricLine(203_001, " "), LyricLine(LyricLine.UNMATCHED_CUE, "Sung")), 200_000L, true),
            Triple(listOf(LyricLine(203_001, "Sung"), LyricLine(204_000, "")), 200_000L, false),
            Triple(emptyList(), 0L, true)
        )) {
            for (length in listOf(null, playing)) assertEquals("$lines $playing", timed, Lyrics.Found("Sung", lines, length).timedFor(playing))
        }
        // LRCLIB's, of no length it says, give way to ones as long as what plays.
        fun first(lengthMs: Long?): String? {
            fake.handler = { request ->
                val url = request.url
                FakeSpotify.html(request, when {
                    url.host == "lrclib.net" -> "[${answer("Song", "Band", "", synced = "[00:30.00]First of the whole\n[04:00.00]Last of the whole")}]"
                    url.encodedPath == "/api/search/get" -> """{"result":{"songs":[{"id":1,"name":"Song","artists":[{"name":"Band"}],"duration":200000}]}}"""
                    url.encodedPath == "/api/song/lyric" -> """{"lrc":{"lyric":${quote("[00:30.00]First of this one\n[03:00.00]Last of this one")}}}"""
                    else -> """{"results":[]}"""
                })
            }
            return words(song.copy(lengthMs = lengthMs))?.lines()?.first()
        }
        assertEquals("First of this one", first(200_000))
        assertEquals("First of the whole", first(260_000))
        assertEquals("First of the whole", first(null))
    }

    @Test
    fun aNoteOnHowItsSungIsNoWords() {
        for ((plain, timed) in listOf("(x2)" to "", "♪" to "", "♪♪\n♫ Music ♫" to "", "" to "[00:01.00]♪\n[00:09.00]♫", "" to "[00:01.00](x2)")) {
            everywhere("[${answer("Song", "Band", plain, synced = timed)}]", null)
            assertEquals("$plain $timed", Lyrics.None, found(song))
        }
        everywhere("[${answer("Song", "Band", "La la (x2)")}]", null)
        assertNotNull(words(song))
    }

    @Test
    fun noMoreCopiesAreReadThanASongCouldHave() {
        fun after(others: Int): Lyrics {
            everywhere((List(others) { answer("Another", "Band", "First line of it") } + answer("Song", "Band", "First line of it")).joinToString(",", "[", "]"), null)
            return found(song)
        }
        assertEquals("First line of it", (after(49) as? Lyrics.Found)?.words)
        assertEquals(Lyrics.None, after(50))
    }

    @Test
    fun aSongNamedBySignsAloneIsTheOneOfThoseSigns() {
        for (artist in listOf("Lake Choir", "Lake Choir, Second")) {
            val song = MusicMetadata("♪", artist)
            for ((title, found) in listOf("♪" to true, "★" to false, "♪♪" to false)) {
                everywhere("[${answer(title, artist, "First line of it")}]", null)
                assertEquals("$title by $artist", "First line of it".takeIf { found }, words(song))
            }
        }
    }

    @Test
    fun wordsKeptWithALengthOfNothingHaveNoLengthAndFitAnyTake() {
        val song = MusicMetadata("Kept", "Band", lengthMs = 200_000)
        fun kept(length: Long): Lyrics.Found {
            val cache = LookupCache(File.createTempFile("lyrics", ".json").apply { delete() }, Dispatchers.Unconfined)
            val json = JSONObject().put("words", "One").put("length", length).put("source", LyricsFinder.LRCLIB).put("lines", JSONArray().put(JSONArray().put(10_000).put("One")))
            runBlocking { cache.put("${LyricsFinder.cacheVersion(song)}\u0000${RecordingKey.of(song)}", json.toString()) }
            return runBlocking { LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache).firstLook(song) }.lyrics as Lyrics.Found
        }
        // A length of 0 says nothing: the words aren't said to be timed for another take of the song.
        val none = kept(0)
        assertNull(none.lengthMs)
        assertTrue(none.timedFor(song.lengthMs))
        // Any real length is kept, and tells.
        val short = kept(1)
        assertEquals(1L, short.lengthMs)
        assertFalse(short.timedFor(song.lengthMs))
    }

    @Test
    fun theWordsComeFirstAndTheirBetterTimesAfterAndAreKeptSo() {
        val copies = arrayOf(
            lasting(answer("Asphalt Lady", "Sugiyama Kiyotaka & Omega Tribe", "", synced = romaji), 309.0),
            lasting(answer("ASPHALT LADY", "S.Kiyotaka & Omega Tribe", "", synced = shifted(romaji, 600)), 312.0)
        )
        remixTimedEarly(*copies, storeSeconds = 318.483)
        val file = File.createTempFile("lyrics", ".json").apply { delete() }
        val finder = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        // First as found, to show at once.
        val first = runBlocking { finder.firstLook(remix) }
        assertEquals(LyricsFinder.FirstLook(Lyrics.Found(SyncedLyrics.parse(early).joinToString("\n") { it.text }, SyncedLyrics.parse(early), source = LyricsFinder.LRCLIB), final = false), first)
        // Kept at once as they are, so they show again with no lookup, still to be timed.
        val asked = fake.requestedUrls.size
        assertEquals(first, runBlocking { LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined)).firstLook(remix) })
        assertEquals(asked, fake.requestedUrls.size)
        // Then timed as the copies agree, and kept that way.
        val better = runBlocking { finder.retimed(remix, first.lyrics) } as Lyrics.Found
        better.lines.forEachIndexed { index, line -> assertTrue("${line.text} at ${line.timeMs}", abs(line.timeMs - sungAt[index]) <= 2_500) }
        // A report on them says whose timing they took.
        assertEquals("lrclib, timed by lrclib", better.source)
        val again = runBlocking { LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined)).firstLook(remix) }
        assertEquals(LyricsFinder.FirstLook(better, final = true), again)
        // Put in time by hand as first found, they're kept so for good instead, with no more lookups (Issue #1164).
        runBlocking { finder.keep(remix, first.lyrics) }
        val askedThen = fake.requestedUrls.size
        assertEquals(LyricsFinder.FirstLook(first.lyrics, final = true), runBlocking { LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined)).firstLook(remix) })
        assertEquals(askedThen, fake.requestedUrls.size)
        file.delete()
    }

    @Test
    fun wordsHeldBackForLrclibsMarksAreTimedAsShownWordsAre() {
        val copies = arrayOf(
            lasting(answer("Asphalt Lady", "Sugiyama Kiyotaka & Omega Tribe", "", synced = romaji), 309.0),
            lasting(answer("ASPHALT LADY", "S.Kiyotaka & Omega Tribe", "", synced = shifted(romaji, 600)), 312.0)
        )
        remixTimedEarly(*copies, storeSeconds = 318.483)
        val held = Lyrics.Found(SyncedLyrics.parse(early).joinToString("\n") { it.text }, SyncedLyrics.parse(early), source = LyricsFinder.LRCLIB, markedInstrumental = true)
        // They show unless a voice is listened for and none is heard, so they're timed as well as words shown at once, and stay marked.
        val better = runBlocking { finder().retimed(remix, held) } as Lyrics.Found
        assertEquals(true, better.markedInstrumental)
        val lines = better.lines
        assertEquals(sungAt.size, lines.size)
        lines.forEachIndexed { index, line -> assertTrue("${line.text} at ${line.timeMs}", abs(line.timeMs - sungAt[index]) <= 2_500) }
    }

    @Test
    fun wordsTimedWellAreKeptWithoutTwoCopiesAgainstThem() {
        // One copy alone.
        remixTimedEarly(answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = romaji))
        assertEquals(SyncedLyrics.parse(early), (found(remix) as Lyrics.Found).lines)
        // Two that agree with the words.
        remixTimedEarly(answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = shifted(romaji, -9_000)), answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = shifted(romaji, -8_500)))
        assertEquals(SyncedLyrics.parse(early), (found(remix) as Lyrics.Found).lines)
        // Two that disagree with each other.
        remixTimedEarly(answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = romaji), answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = shifted(romaji, 30_000)))
        assertEquals(SyncedLyrics.parse(early), (found(remix) as Lyrics.Found).lines)
        // Two for a recording much shorter than the song: a radio edit, say.
        val short = arrayOf(
            lasting(answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = romaji), 284.0),
            lasting(answer("Asphalt Lady", "S.Kiyotaka & Omega Tribe", "", synced = romaji), 250.0)
        )
        remixTimedEarly(*short, storeSeconds = 318.483)
        assertEquals(SyncedLyrics.parse(early), (found(remix) as Lyrics.Found).lines)
        // A song named without more has nothing under another name to check against.
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[${answer("Asphalt Lady", remix.artist, "", synced = early)}]" else """{"results":[]}""")
        }
        val before = fake.requestedUrls.size
        assertEquals(SyncedLyrics.parse(early), (found(MusicMetadata("Asphalt Lady", remix.artist)) as Lyrics.Found).lines)
        assertEquals(1, fake.requestedUrls.drop(before).count { it.startsWith("https://lrclib.net") })
    }

    @Test
    fun aRemixGetsTheWordsOfTheSameRemixNamedOtherwise() {
        val lyric = "[00:16.53]シルク・グレイの風をすりぬけ\n[00:30.85]光りはじめた　街は横文字"
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("track_name") == "Twilight Bay City (Remix)" -> FakeSpotify.html(request, "[]")
                // LRCLIB has only the original, on an album that isn't the remix's.
                url.host == "lrclib.net" -> FakeSpotify.html(request, """[{"trackName":"Twilight Bay City","artistName":"S.Kiyotaka & Omega Tribe","albumName":"NEVER ENDING SUMMER","plainLyrics":"Original words"}]""")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(
                    request,
                    """{"result":{"songs":[
                        {"id":1,"name":"Twilight Bay City","artists":[{"name":"S.Kiyotaka & Omega Tribe"}],"album":{"name":"NEVER ENDING SUMMER"}},
                        {"id":2,"name":"Twilight Bay City (2022 Remix)","artists":[{"name":"S.Kiyotaka & Omega Tribe"}],"album":{"name":"Never Ending Summer Remix"}}
                    ]}}"""
                )
                url.encodedPath == "/api/song/lyric" ->
                    FakeSpotify.html(request, if (url.queryParameter("id") == "2") """{"lrc":{"lyric":"$lyric"}}""" else """{"lrc":{"lyric":"[00:10.00]Wrong one"}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        val found = found(MusicMetadata("Twilight Bay City (Remix)", "S.Kiyotaka & Omega Tribe")) as Lyrics.Found
        assertEquals(listOf(LyricLine(16_530, "シルク・グレイの風をすりぬけ"), LyricLine(30_850, "光りはじめた　街は横文字")), found.lines)
    }

    @Test
    fun wordsKnowHowLongTheRecordingTheyAreTimedForLasts() {
        val timed = Lyrics.Found("Words", lengthMs = 295_000)
        // As long as the one playing, give or take.
        assertTrue(timed.timedFor(297_900))
        assertFalse(timed.timedFor(308_600))
        // With either length unknown there's no telling they aren't.
        assertTrue(timed.timedFor(null))
        assertTrue(Lyrics.Found("Words").timedFor(308_600))
    }

    private val twoTakes = "[${lasting(answer("Song", "Band", "", synced = "[00:01.00] First take one\n[00:10.00] First take two"), 295.0)}]"

    @Test
    fun aRecordingsOwnTimedWordsAreNotRetimedByCopiesOfAnotherEdit() {
        remixTimedEarly(
            lasting(answer("Asphalt Lady", "Sugiyama Kiyotaka & Omega Tribe", "", synced = romaji), 309.0),
            lasting(answer("ASPHALT LADY", "S.Kiyotaka & Omega Tribe", "", synced = shifted(romaji, 600)), 312.0),
            storeSeconds = 318.483
        )
        val others = fake.handler
        val own = SyncedLyrics.parse(early)
        val page = youTubeMusicPage(*own.map { it.text to it.timeMs }.toTypedArray())
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/youtubei/v1/next" -> FakeSpotify.html(request, """{"tabs":[{"browseEndpoint":{"browseId":"MPLYt_words"}}]}""")
                "/youtubei/v1/browse" -> FakeSpotify.html(request, page)
                else -> others(request)
            }
        }
        // Two copies of another edit agree on other times, which would time words found elsewhere, not the video's own.
        val video = remix.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        assertTrue(runBlocking { withYouTubeMusic().firstLook(video) }.final)
        val found = runBlocking { withYouTubeMusic().lyricsOf(video) } as Lyrics.Found
        assertEquals(own.map { it.timeMs to it.text }, found.lines.map { it.timeMs to it.text })
    }

    @Test
    fun anotherTakesWordsTimedWordByWordDoNotBeatThisOnesTimedALineAtATime() {
        val timed = "[00:16.00] 五月雨は緑色\n[00:23.08] 悲しくさせたよ"
        val byWord = "[16100,2000](16100,900,0)五月雨は(17000,800,0)緑色\n[23200,2000](23200,2000,0)悲しくさせたよ"
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[${lasting(answer("Hatsukoi", "Hiroko Mita", "五月雨は緑色\n悲しくさせたよ", timed), 200.0)}]")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":2,"name":"Hatsukoi","artists":[{"name":"Hiroko Mita"}],"duration":240000}]}}""")
                url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, """{"yrc":{"lyric":${quote(byWord)}}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        assertEquals(listOf(16_000L, 23_080L), (found(hatsukoi.copy(lengthMs = 200_000)) as Lyrics.Found).lines.map { it.timeMs })
        // Of a take no one knows the length of, they still win.
        assertEquals(listOf(16_100L, 23_200L), (found(hatsukoi) as Lyrics.Found).lines.map { it.timeMs })
    }

    /** NetEase times them word by word for a recording of 260 s; YouTube Music's, found by the name, line by line for this one. */
    @Test
    fun anotherTakesWordsTimedWordByWordDoNotBeatYouTubeMusicsOfThisOne() {
        val byWord = "[16100,2000](16100,900,0)Falling (17000,800,0)rain\n[23200,2000](23200,900,0)Over (24100,800,0)me"
        fun timesOf(lengthMs: Long, netEaseMs: Long, vararg own: Long?): List<Long> {
            everywhere("[]", youTubeMusicPage("Falling rain" to own[0], "Over me" to own[1]))
            val others = fake.handler
            fake.handler = { request ->
                when (request.url.encodedPath) {
                    "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":2,"name":"Song","artists":[{"name":"Band"}],"duration":$netEaseMs}]}}""")
                    "/api/song/lyric" -> FakeSpotify.html(request, """{"yrc":{"lyric":${quote(byWord)}}}""")
                    else -> others(request)
                }
            }
            return (runBlocking { withYouTubeMusic().lyricsOf(song.copy(lengthMs = lengthMs)) } as Lyrics.Found).lines.map { it.timeMs }
        }
        assertEquals(listOf(10_000L, 18_000L), timesOf(200_000, 260_000, 10_000, 18_000))
        // Of the take that plays, they win, and so they do over words with no times or ones that go on past its end.
        assertEquals(listOf(16_100L, 23_200L), timesOf(200_000, 200_000, 10_000, 18_000))
        assertEquals(listOf(16_100L, 23_200L), timesOf(200_000, 260_000, null, null))
        assertEquals(listOf(16_100L, 23_200L), timesOf(200_000, 260_000, 10_000, 240_000))
    }

    @Test
    fun wordsKeptForAnotherTakeOfTheSongAreLookedUpAgain() {
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> FakeSpotify.html(request, twoTakes)
                "music.163.com" -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        val file = File.createTempFile("lyrics", ".json").apply { delete() }
        fun finder() = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        fun look(lengthMs: Long?) = runBlocking { finder().firstLook(MusicMetadata("Song", "Band", lengthMs = lengthMs)).lyrics }
        // LRCLIB says how long the recording lasts, and it's kept with the words.
        val first = look(null) as Lyrics.Found
        assertEquals(295_000L, first.lengthMs)
        // Learning its length gives it a separate cache; further looks at that recording need no lookup.
        val asked = fake.requestedUrls.size
        assertEquals(first, look(296_000))
        assertTrue(fake.requestedUrls.size > asked)
        val known = fake.requestedUrls.size
        assertEquals(first, look(296_000))
        assertEquals(known, fake.requestedUrls.size)
        // For a longer one they're another take's, so it's asked about again.
        look(308_600)
        assertTrue(fake.requestedUrls.size > asked)
    }

    @Test
    fun wordsNoCopyIsTimedForAreKeptForTheRecordingTheyWereLookedUpFor() {
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> FakeSpotify.html(request, twoTakes)
                "music.163.com" -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        val file = File.createTempFile("lyrics", ".json").apply { delete() }
        fun finder() = LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined))
        fun look() = runBlocking { finder().firstLook(MusicMetadata("Song", "Band", lengthMs = 308_600)).lyrics }
        // Every copy is timed for a shorter take, so the closest is what that recording gets, and what's kept for it.
        val first = look() as Lyrics.Found
        assertEquals(295_000L, first.lengthMs)
        val asked = fake.requestedUrls.size
        assertTrue(asked > 0)
        assertEquals(first, look())
        assertEquals(asked, fake.requestedUrls.size)
    }

    @Test
    fun wordsTimedForARecordingAsLongButNotAsAnyTakeIsSungGiveWayToAnotherTakesWellTimedOnes() {
        val words = listOf("Every word I sing here", "Falls down around my feet", "Nothing left to say now", "Under the city lights", "Waiting for the morning", "Holding on to nothing", "Running from the thunder", "Calling out your name")
        val lrclib = words.mapIndexed { line, text -> 10_000L + line * 4_000L to text }
        fun sheet(lines: List<Pair<Long, String>>) = lines.joinToString("\n") { (ms, text) -> "[%02d:%02d.%02d]%s".format(ms / 60_000, ms / 1_000 % 60, ms % 1_000 / 10, text) }
        fun netEase(lines: List<Pair<Long, String>>): (Request) -> Response = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[${lasting(answer("Song", "Band", "", synced = sheet(lrclib)), 260.0)}]")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":1,"name":"Song","artists":[{"name":"Band"}],"duration":266000}]}}""")
                url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":${quote(sheet(lines))}}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        val playing = MusicMetadata("Song", "Band", lengthMs = 266_100)
        // NetEase's, for a recording as long as this one, is all over the place against LRCLIB's: a few
        // seconds later, then hardly, then more again. No take moves its lines like that, so it's timed
        // badly, not for this take, and LRCLIB's stay.
        val jumbled = listOf(13_000L, 19_500L, 20_200L, 27_000L, 27_600L, 33_500L, 34_100L, 42_000L)
        // With a line of its own to open with, as NetEase's sometimes have.
        fake.handler = netEase(listOf(8_000L to "Count us in before we start") + words.indices.map { jumbled[it] to words[it] })
        assertEquals(lrclib.map { (ms, text) -> LyricLine(ms, text) }, (found(playing) as Lyrics.Found).lines)
        // Six seconds later all through, as for a take with a longer intro, NetEase's are this take's.
        fake.handler = netEase(lrclib.map { (ms, text) -> ms + 6_000 to text })
        assertEquals(lrclib.map { (ms, text) -> LyricLine(ms + 6_000, text) }, (found(playing) as Lyrics.Found).lines)
    }

    /** LRCLIB with [lrclib], timed a line at a time, and NetEase with [netEase] word by word: when each line starts, and how long each of its words takes. */
    private fun rushedSheets(lrclib: List<Pair<Long, String>>, netEase: List<Triple<Long, Long, String>>) {
        val sheet = lrclib.joinToString("\n") { (ms, text) -> "[%02d:%02d.%02d]%s".format(ms / 60_000, ms / 1_000 % 60, ms % 1_000 / 10, text) }
        val byWord = netEase.joinToString("\n") { (start, wordMs, text) ->
            val words = text.split(' ')
            "[$start,${words.size * wordMs}]" + words.mapIndexed { at, word -> "(${start + at * wordMs},$wordMs,0)$word${if (at < words.lastIndex) " " else ""}" }.joinToString("")
        }
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[${lasting(answer("Song", "Band", "", synced = sheet), 260.0)}]")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":1,"name":"Song","artists":[{"name":"Band"}],"duration":260000}]}}""")
                url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":""},"yrc":{"lyric":${quote(byWord)}}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
    }

    private val rushedSong = MusicMetadata("Song", "Band", lengthMs = 260_000)

    private fun evenSheet(count: Int = sungWords.size) = sungWords.take(count).mapIndexed { line, text -> 10_000L + line * 4_000L to text }

    /** The words each as [evenSheet] has them, 200 ms later, unhurried, except as [rushed] says: a line's index, its start, and how long each of its words takes. */
    private fun netEaseSheet(count: Int = sungWords.size, shiftMs: Long = 200, vararg rushed: Triple<Int, Long, Long>) = sungWords.take(count).mapIndexed { line, text ->
        rushed.firstOrNull { it.first == line }?.let { Triple(it.second, it.third, text) } ?: Triple(10_000L + line * 4_000L + shiftMs, 400L, text)
    }

    @Test
    fun linesGoneByFasterThanAnyoneSingsStartWhereAnotherSheetHasThem() {
        // Seven words a second and more: timed late, in a hurry to catch up with the next line, as NetEase has Expresso Love.
        rushedSheets(evenSheet(), netEaseSheet(rushed = arrayOf(Triple(0, 15_000L, 160L), Triple(1, 15_900L, 100L))))
        val lines = (found(rushedSong) as Lyrics.Found).lines
        assertEquals(sungWords.indices.map { 10_200L + it * 4_000L }, lines.map { it.timeMs })
        // Their words spread out over the time they now have, up to the next line; the rest as they were.
        assertEquals(listOf(10_200L, 11_000L, 11_800L, 12_600L, 13_400L), lines[0].words.map { it.timeMs })
        assertEquals(14_200L, lines[0].endMs)
        assertEquals(listOf(14_200L, 14_640L, 15_080L, 15_520L, 15_960L), lines[1].words.map { it.timeMs })
        assertEquals(16_400L, lines[1].endMs)
        assertEquals(listOf(18_200L, 18_600L, 19_000L, 19_400L, 19_800L), lines[2].words.map { it.timeMs })
    }

    @Test
    fun timingSetByHandOnLinesPutBackWhereAnotherSheetHasThemHoldsForTheirWordsOnly() {
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("rushed-sync-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val points = listOf(SyncPoint(10_200, 11_000))
        // Unhurried, NetEase's own times: other words at them take what was set by hand.
        rushedSheets(evenSheet(), netEaseSheet())
        val own = found(rushedSong) as Lyrics.Found
        assertTrue(own.timesItsOwn)
        LyricsSyncStore(prefs).save(rushedSong, own.lines, points, byHand = true, ownTimes = own.timesItsOwn)
        assertEquals(points, LyricsSyncStore(prefs).load(rushedSong, own.lines.map { it.copy(text = it.text.uppercase()) }, ownTimes = true))
        // Rushed lines put back where LRCLIB's sheet has them: those times are LRCLIB's, still said to be NetEase's words.
        rushedSheets(evenSheet(), netEaseSheet(rushed = arrayOf(Triple(0, 15_000L, 160L), Triple(1, 15_900L, 100L))))
        val rushed = found(rushedSong) as Lyrics.Found
        assertEquals(LyricsFinder.NETEASE, rushed.source)
        assertFalse(rushed.timesItsOwn)
        LyricsSyncStore(prefs).save(rushedSong, rushed.lines, points, byHand = true, ownTimes = rushed.timesItsOwn)
        assertEquals(points, LyricsSyncStore(prefs).load(rushedSong, rushed.lines, ownTimes = rushed.timesItsOwn))
        assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs).load(rushedSong, rushed.lines.map { it.copy(text = it.text.uppercase()) }, ownTimes = true))
    }

    @Test
    fun linesPutBackWhereAnotherSheetHasThemAreStillBorrowedWhenReadBackFromTheCache() {
        rushedSheets(evenSheet(), netEaseSheet(rushed = arrayOf(Triple(0, 15_000L, 160L), Triple(1, 15_900L, 100L))))
        val file = File.createTempFile("lyrics", ".json").apply { delete() }
        val found = runBlocking { LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined)).lyricsOf(rushedSong) } as Lyrics.Found
        assertTrue(found.timesBorrowed)
        // After a restart, read back from the cache with nothing asked: NetEase's words, with times its own source doesn't say were borrowed.
        val asked = fake.requestedUrls.size
        val kept = runBlocking { LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0, cache = LookupCache(file, Dispatchers.Unconfined)).firstLook(rushedSong) }
        assertEquals(asked, fake.requestedUrls.size)
        assertEquals(LyricsFinder.FirstLook(found, final = true), kept)
        val read = kept.lyrics as Lyrics.Found
        assertEquals(LyricsFinder.NETEASE, read.source)
        assertFalse(read.timesItsOwn)
    }

    @Test
    fun aCopyLastingLessThanAMillisecondHasNoLength() {
        val song = MusicMetadata("Blink", "Band")
        fun lengthOf(seconds: Double): Long? {
            fake.handler = { request ->
                if (request.url.host == "lrclib.net") FakeSpotify.html(request, "[${lasting(answer("Blink", "Band", "", synced = "[00:01.00]One\n[00:02.00]Two"), seconds)}]")
                else FakeSpotify.html(request, """{"results":[]}""")
            }
            return (found(song) as Lyrics.Found).lengthMs
        }
        // Under a millisecond is no length at all, not one its lines go past.
        assertNull(lengthOf(0.0004))
        assertEquals(200_000L, lengthOf(200.0))
    }

    @Test
    fun anotherTakesSheetPutsRushedLinesBackBySoMuchLess() {
        // All six seconds later: the take is another, and the rushed line still comes back, as far from the rest as that sheet has it.
        rushedSheets(evenSheet(), netEaseSheet(shiftMs = 6_000, rushed = arrayOf(Triple(0, 20_000L, 160L))))
        assertEquals(sungWords.indices.map { 16_000L + it * 4_000L }, (found(rushedSong) as Lyrics.Found).lines.map { it.timeMs })
    }

    @Test
    fun linesThatOnlySeemRushedStayAsTimed() {
        fun times() = (found(rushedSong) as Lyrics.Found).lines.map { it.timeMs }
        val others = sungWords.indices.drop(1).map { 10_200L + it * 4_000L }
        // Rushed, but where the other sheet has them, near enough: Into the Groove opens with one sung on time.
        rushedSheets(evenSheet(), netEaseSheet(rushed = arrayOf(Triple(0, 11_700L, 160L))))
        assertEquals(listOf(11_700L) + others, times())
        // Off, but unhurried.
        rushedSheets(evenSheet(), netEaseSheet(rushed = arrayOf(Triple(0, 13_000L, 400L))))
        assertEquals(listOf(13_000L) + others, times())
        // Rushed and earlier than the other sheet has it: it isn't catching up with anything.
        rushedSheets(evenSheet().map { (ms, text) -> if (ms == 10_000L) 13_000L to text else ms to text }, netEaseSheet(rushed = arrayOf(Triple(0, 10_200L, 160L))))
        assertEquals(listOf(10_200L) + others, times())
    }

    @Test
    fun rushedLinesStayWithoutASheetToGoBy() {
        fun times() = (found(rushedSong) as Lyrics.Found).lines.map { it.timeMs }
        // Five lines in common aren't enough to tell where the rest are.
        rushedSheets(evenSheet(5), netEaseSheet(5, rushed = arrayOf(Triple(0, 13_000L, 160L))))
        assertEquals(listOf(13_000L) + (1..4).map { 10_200L + it * 4_000L }, times())
        // Nor is a sheet timed all over the place.
        val jumbled = listOf(0L, 6_500L, 200L, 7_000L, 600L, 6_500L, 100L, 8_000L, 300L)
        rushedSheets(evenSheet(), sungWords.indices.map { Triple(if (it == 0) 13_000L else 10_000L + it * 4_000L + jumbled[it], if (it == 0) 160L else 400L, sungWords[it]) })
        assertEquals(13_000L, times().first())
    }

    @Test
    fun sixLinesInCommonAreEnoughToTellWhereARushedLineBelongs() {
        // Five aren't (above); one more is.
        rushedSheets(evenSheet(6), netEaseSheet(6, rushed = arrayOf(Triple(0, 13_000L, 160L))))
        assertEquals(listOf(10_200L) + (1..5).map { 10_200L + it * 4_000L }, (found(rushedSong) as Lyrics.Found).lines.map { it.timeMs })
    }

    @Test
    fun aLineIsOnlyRushedWhenItsWordsGoByFasterThanTwoHundredMillisecondsEach() {
        fun times() = (found(rushedSong) as Lyrics.Found).lines.map { it.timeMs }
        val others = sungWords.indices.drop(1).map { 10_200L + it * 4_000L }
        // Exactly that is sung quickly, not hurried.
        rushedSheets(evenSheet(), netEaseSheet(rushed = arrayOf(Triple(0, 13_000L, 200L))))
        assertEquals(listOf(13_000L) + others, times())
        // A little faster is.
        rushedSheets(evenSheet(), netEaseSheet(rushed = arrayOf(Triple(0, 13_000L, 199L))))
        assertEquals(listOf(10_200L) + others, times())
    }

    /** LRCLIB with [lrclib], timed for a recording 6 seconds shorter than [anotherTake]'s, and NetEase with [netEase], as long as it. */
    private fun twoSheets(lrclib: List<Pair<Long, String>>, netEase: List<Pair<Long, String>>) {
        fun sheet(lines: List<Pair<Long, String>>) = lines.joinToString("\n") { (ms, text) -> "[%02d:%02d.%02d]%s".format(ms / 60_000, ms / 1_000 % 60, ms % 1_000 / 10, text) }
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[${lasting(answer("Song", "Band", "", synced = sheet(lrclib)), 260.0)}]")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{"songs":[{"id":1,"name":"Song","artists":[{"name":"Band"}],"duration":266000}]}}""")
                url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":${quote(sheet(netEase))}}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
    }

    private val anotherTake = MusicMetadata("Song", "Band", lengthMs = 266_100)

    private val sungWords = listOf("Every word I sing here", "Falls down around my feet", "Nothing left to say now", "Under the city lights", "Waiting for the morning", "Holding on to nothing", "Running from the thunder", "Calling out your name", "Singing till the sun comes")

    private fun takenLines() = (found(anotherTake) as Lyrics.Found).lines.map { it.timeMs to it.text }

    @Test
    fun wordsAreOnlyToldTimedApartWithSixLinesInCommon() {
        // Each line a few seconds later, then hardly: no take is sung like that.
        fun lines(count: Int) = sungWords.take(count).mapIndexed { line, text -> 10_000L + line * 4_000L to text }
        fun jumping(count: Int) = lines(count).mapIndexed { line, (ms, text) -> ms + (if (line % 2 == 0) 3_000 else 500) to text }
        twoSheets(lines(6), jumping(6))
        assertEquals(lines(6), takenLines())
        // Five lines are too few to tell a take from words timed badly, so NetEase's, as long as the recording, stay.
        twoSheets(lines(5), jumping(5))
        assertEquals(jumping(5), takenLines())
        // A line LRCLIB's open with that NetEase's lack leaves all six in common.
        val counted = listOf(6_000L to "Count us in before we start") + lines(6)
        twoSheets(counted, jumping(6))
        assertEquals(counted, takenLines())
    }

    /** So are those LRCLIB has under the names the store gives the song, and those it has under the ones it was asked for. */
    @Test
    fun lrclibsOwnCopiesAreToldTimedApartToo() {
        val lines = sungWords.take(6).mapIndexed { line, text -> 10_000L + line * 4_000L to text }
        fun sheet(lines: List<Pair<Long, String>>) = lines.joinToString("\n") { (ms, text) -> "[00:%02d.%02d]%s".format(ms / 1_000, ms % 1_000 / 10, text) }
        fun shown(underItsOwnNames: List<Pair<Long, String>>): List<Pair<Long, String>> {
            fake.handler = { request ->
                val url = request.url
                val (artist, copy) = if (url.queryParameter("artist_name") == "ILLIT") "ILLIT" to underItsOwnNames else "아일릿" to lines
                when {
                    url.host == "lrclib.net" -> FakeSpotify.html(request, "[${lasting(answer("Magnetic", artist, "", synced = sheet(copy)), if (artist == "ILLIT") 266.0 else 200.0)}]")
                    url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[{"trackId":42,"trackName":"Magnetic","artistName":"ILLIT","trackTimeMillis":266100}]}""")
                    else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                }
            }
            return (found(MusicMetadata("Magnetic", "아일릿", lengthMs = 266_100)) as Lyrics.Found).lines.map { it.timeMs to it.text }
        }
        val later = lines.map { (ms, text) -> ms + 3_000 to text }
        assertEquals(later, shown(later))
        val jumping = lines.mapIndexed { line, (ms, text) -> ms + (if (line % 2 == 0) 3_000 else 500) to text }
        assertEquals(lines, shown(jumping))
    }

    @Test
    fun ofTwoLinesInTheOtherOrderOnlyOneIsLinedUpTheLaterOfLrclibs() {
        // NetEase has LRCLIB's last two lines the other way around, so only one of them lines up, for six in common either
        // way: LRCLIB's later one, with NetEase's first. Then the gap jumps twice in five, from 3 s to 0.5 s and back, and
        // NetEase's stay; lined up by the other line, it would jump a third time.
        val lrclib = sungWords.take(7).mapIndexed { line, text -> 10_000L + line * 4_000L to text }
        val later = listOf(3_000L, 500, 3_000, 3_000, 3_000).mapIndexed { line, by -> lrclib[line].first + by to lrclib[line].second }
        val netEase = later + (37_000L to sungWords[6]) + (41_000L to sungWords[5])
        twoSheets(lrclib, netEase)
        assertEquals(netEase, takenLines())
    }

    @Test
    fun wordsAreToldTimedApartWhenTheGapBetweenThemJumpsMoreOftenThanNot() {
        val lrclib = sungWords.mapIndexed { line, text -> 10_000L + line * 4_000L to text } + (50_000L to "And that's where it ends")
        // NetEase's have a line to open with and one in the middle LRCLIB's don't, and lack LRCLIB's last.
        fun netEase(laterBy: List<Long>) = listOf(8_000L to "Count us in before we start") +
            sungWords.take(5).mapIndexed { line, text -> lrclib[line].first + laterBy[line] to text } + (35_500L to "A line only they have") +
            sungWords.drop(5).mapIndexed { line, text -> lrclib[line + 5].first + laterBy[line + 5] to text }
        // Six seconds later, then nine from the fifth line, back and forth: 4 of 8 gaps jump, as in a take cut here and there.
        val half = netEase(listOf(6_000L, 6_000, 6_000, 6_000, 6_000, 9_000, 6_000, 9_000, 6_000))
        twoSheets(lrclib, half)
        assertEquals(half, takenLines())
        // 5 of 8: more often than not, so no take is sung like that.
        twoSheets(lrclib, netEase(listOf(6_000L, 6_000, 6_000, 6_000, 9_000, 6_000, 9_000, 6_000, 9_000)))
        assertEquals(lrclib, takenLines())
        // A gap that moves by exactly 1.5 s doesn't jump.
        val close = netEase(listOf(6_000L, 6_000, 6_000, 6_000, 7_500, 6_000, 7_500, 6_000, 7_500))
        twoSheets(lrclib, close)
        assertEquals(close, takenLines())
    }

    @Test
    fun wordsInOtherLettersCantBeToldTimedApartSoTheOnesTimedForARecordingAsLongStay() {
        val words = listOf("ここにいて", "あなたのてを", "ゆびのさきが", "みゃくはくを", "すこしは", "ほらみどりの", "しあわせの", "なつにきらめいて")
        val lrclib = words.mapIndexed { line, text -> 10_000L + line * 4_000L to text }
        val jumbled = listOf(13_000L, 19_500L, 20_200L, 27_000L, 27_600L, 33_500L, 34_100L, 42_000L).zip(words)
        twoSheets(lrclib, jumbled)
        assertEquals(jumbled, takenLines())
    }

    @Test
    fun ofSeveralRecordingsOnNetEaseTheOneAsLongAsTheSongPlayingIsTaken() {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, twoTakes)
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(
                    request,
                    """{"result":{"songs":[{"id":1,"name":"Song","artists":[{"name":"Band"}],"duration":295000},{"id":2,"name":"Song","artists":[{"name":"Band"}],"duration":308500}]}}"""
                )
                url.encodedPath == "/api/song/lyric" -> {
                    val take = if (url.queryParameter("id") == "2") "Long" else "Short"
                    FakeSpotify.html(request, """{"lrc":{"lyric":${quote("[00:02.000]$take one\n[00:12.000]$take two")}}}""")
                }
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        // LRCLIB's words are timed for a recording 13 seconds shorter than this one, so NetEase's own take of it is taken.
        val long = found(MusicMetadata("Song", "Band", lengthMs = 311_500)) as Lyrics.Found
        assertEquals(listOf(LyricLine(2_000, "Long one"), LyricLine(12_000, "Long two")), long.lines)
        assertEquals(308_500L, long.lengthMs)
        // As long as LRCLIB's, they stay.
        val short = found(MusicMetadata("Song", "Band", lengthMs = 295_400)) as Lyrics.Found
        assertEquals(listOf(LyricLine(1_000, "First take one"), LyricLine(10_000, "First take two")), short.lines)
        // With no length to go by, there's no telling LRCLIB's aren't right.
        assertEquals(295_000L, (found(MusicMetadata("Song", "Band")) as Lyrics.Found).lengthMs)
        // Nothing as long anywhere: LRCLIB's stay, as the best there is.
        val none = found(MusicMetadata("Song", "Band", lengthMs = 340_000)) as Lyrics.Found
        assertEquals(295_000L, none.lengthMs)
        // The store knowing it as long as LRCLIB's take doesn't make that the one playing.
        val others = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.encodedPath == "/search") FakeSpotify.html(request, """{"results":[{"trackId":7,"trackName":"Song","artistName":"Band","trackTimeMillis":295000}]}""")
            else others(request)
        }
        assertEquals(308_500L, (found(MusicMetadata("Song", "Band", lengthMs = 308_600)) as Lyrics.Found).lengthMs)
    }

    @Test
    fun withNoLengthGivenTheStoresSaysWhichRecordingOnNetEaseIsPlaying() {
        var store = """"trackTimeMillis":308500"""
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[{"trackId":7,"trackName":"Song","artistName":"Band",$store}]}""")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(
                    request,
                    """{"result":{"songs":[{"id":1,"name":"Song","artists":[{"name":"Band"}],"duration":295000},{"id":2,"name":"Song","artists":[{"name":"Band"}],"duration":308500},{"id":3,"name":"Song","artists":[{"name":"Band"}]}]}}"""
                )
                url.encodedPath == "/api/song/lyric" -> FakeSpotify.html(request, """{"lrc":{"lyric":${quote("[00:02.000]Take ${url.queryParameter("id")}")}}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        assertEquals("Take 2", words(MusicMetadata("Song", "Band")))
        // A store's song with no length says nothing of it, so the first is taken, not one NetEase gives no length either.
        store = """"trackTimeMillis":0"""
        assertEquals("Take 1", words(MusicMetadata("Song", "Band")))
    }

    @Test
    fun aStoresSongWithoutAnIdIsntARecordingSoItsNamesArentAskedFor() {
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" -> FakeSpotify.html(request, if (url.queryParameter("track_name") == "初恋") """[${answer("初恋", "三田 寛子", "五月雨は緑色")}]""" else "[]")
                url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[{"trackName":"Hatsukoi","artistName":"Hiroko Mita"}]}""")
                url.encodedPath == "/lookup" -> FakeSpotify.html(request, """{"results":[{"trackName":"初恋","artistName":"三田 寛子"}]}""")
                else -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
            }
        }
        assertEquals(Lyrics.None, found(hatsukoi))
        assertTrue(fake.requestedUrls.none { it.startsWith("https://itunes.apple.com/lookup") })
    }

    @Test
    fun aMultiArtistCreditFindsTimedLyricsUnderItsLeadArtist() {
        val credit = "Nonpalidece, Fito Páez, Fabiana Cantilo & Dean Fraser"
        val song = MusicMetadata("Love Song", credit, lengthMs = 267_000)
        val shortTake = lasting(answer("Love Song", "Nonpalidece", "", synced = "[00:05.00] Short take one\n[00:15.00] Short take two"), 238.0)
        val rightTake = lasting(answer("Love Song", "Nonpalidece", "", synced = "[00:10.00] Escucha bien\n[00:20.00] Esta canción de amor"), 266.0)
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("artist_name") == credit -> FakeSpotify.html(request, "[]")
                url.host == "lrclib.net" && url.queryParameter("artist_name") == "Nonpalidece" -> FakeSpotify.html(request, "[$shortTake,$rightTake]")
                else -> FakeSpotify.html(request, "{}")
            }
        }
        val result = found(song) as Lyrics.Found
        assertEquals(LyricsFinder.LRCLIB, result.source)
        assertEquals(266_000L, result.lengthMs)
        assertEquals(listOf(LyricLine(10_000, "Escucha bien"), LyricLine(20_000, "Esta canción de amor")), result.lines)
        val asked = fake.requestedUrls.filter { it.startsWith("https://lrclib.net/") }.map { it.toHttpUrl().queryParameter("artist_name") }
        assertEquals(listOf(credit, "Nonpalidece"), asked)
    }

    @Test
    fun fullArtistWellTimedAndFittingMatchSkipsLeadArtistRequest() {
        val credit = "Nonpalidece, Fito Páez, Fabiana Cantilo & Dean Fraser"
        val song = MusicMetadata("Love Song", credit, lengthMs = 267_000)
        val full = lasting(answer("Love Song", credit, "", synced = "[00:10.00] Full credit one\n[00:20.00] Full credit two"), 266.0)
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("artist_name") == credit -> FakeSpotify.html(request, "[$full]")
                else -> FakeSpotify.html(request, "{}")
            }
        }
        val result = found(song) as Lyrics.Found
        assertEquals(listOf(LyricLine(10_000, "Full credit one"), LyricLine(20_000, "Full credit two")), result.lines)
        val asked = fake.requestedUrls.filter { it.startsWith("https://lrclib.net/") }.map { it.toHttpUrl().queryParameter("artist_name") }
        assertEquals(listOf(credit), asked)
    }

    @Test
    fun leadArtistMustNameTheSameTakeEvenWhenItLastsJustAsLong() {
        fun ask(title: String, vararg copies: String, plain: Boolean = true, credit: String = "Band feat. Guest"): String? {
            val full = lasting(answer(title, credit, "Plain full credit"), 267.0)
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "lrclib.net" && url.queryParameter("artist_name") == credit -> FakeSpotify.html(request, if (plain) "[$full]" else "[]")
                    url.host == "lrclib.net" -> FakeSpotify.html(request, copies.joinToString(",", "[", "]"))
                    else -> FakeSpotify.html(request, """{"results":[]}""")
                }
            }
            return words(MusicMetadata(title, credit, lengthMs = 267_000))
        }
        fun timed(title: String) = lasting(answer(title, "Band", "", synced = "[00:10.00] $title\n[00:20.00] Second line"), 267.0)
        for (title in listOf("Love Song (Live)", "Love Song - Remix")) {
            assertEquals("Plain full credit", ask("Love Song", timed(title)))
            assertEquals("Plain full credit", ask(title, timed("Love Song")))
            assertEquals("$title\nSecond line", ask(title, timed(title)))
            assertNull(ask(title, timed("Love Song"), plain = false))
        }
        for (album in listOf("Live", "Remix", "Acoustic", "Acústico", "Acústica", "Karaoke", "Instrumental", "Demo")) {
            assertNull(album, ask("Love Song", onAlbum(timed("Love Song"), album), plain = false))
        }
        for ((take, album) in listOf(
            "Live" to "En Vivo",
            "En Vivo" to "Live",
            "Ao Vivo" to "En Directo",
            "En Vivo 2012 Remaster" to "Live",
            "Acoustic" to "Hits (Acústico)",
            "Acústico" to "Hits (Acoustic)",
            "Acústica" to "Hits (Acoustic)",
            "Karaoke" to "Hits (Karaoke)",
            "Instrumental" to "Hits (Instrumental)",
            "Demo" to "Hits (Demo)"
        )) {
            val title = "Love Song ($take)"
            assertEquals("$take / $album", "$title\nSecond line", ask(title, onAlbum(timed(title), album)))
        }
        assertEquals("Love Song\nSecond line", ask("Love Song", onAlbum(timed("Love Song"), "Live Forever")))
        assertEquals("Love Song\nSecond line", ask("Love Song", onAlbum(timed("Love Song"), "Acoustic Forever")))
        val albums = listOf("Live!", "(Live)", "Concert (Live)", "Concert (Live at Wembley)", "Concert (Live) (Remastered)", "Concert (Live) - 24-bit Remaster",
            "Love Song (Remix) - Single", "Live at Wembley", "Live (Remastered)", "Unplugged",
            "Hits (Acoustic)", "Hits (Acústico)", "Hits (Acústica)", "Hits (Karaoke)", "Hits (Instrumental)", "Hits (Demo)")
        for (album in albums) {
            assertEquals(album, "Plain full credit", ask("Love Song", onAlbum(timed("Love Song"), album)))
        }
        assertEquals("Plain full credit", ask("Live Forever", onAlbum(timed("Live Forever"), "En Vivo")))
        assertEquals("Plain full credit", ask("Love Song (Live)", onAlbum(timed("Love Song (Live)"), "Concert (Live Remix)")))
        for (mix in listOf("Original Mix", "Album Mix", "Radio Mix")) {
            val title = "Love Song ($mix)"
            assertEquals("$title\nSecond line", ask("Love Song", timed(title)))
        }
        assertNull(ask("Love Song (Live)", timed("Love Song").replace("Band", "Live"), plain = false, credit = "Live feat. Guest"))
        val remix = "Love Song (Remix)"
        assertEquals("Plain full credit", ask(remix, timed("Love Song (Live Remix)")))
        assertEquals("Love Song\nSecond line", ask(remix, timed("Love Song (Live)"), onAlbum(timed("Love Song"), "Remix")))
        assertEquals("Love Song (Remastered)\nSecond line", ask("Love Song", timed("Love Song (Remastered)")))
    }

    @Test
    fun anInstrumentalAlbumStillCountsTaggedCopiesUnderTheLeadArtist() {
        val playing = requireNotNull(MetadataParsers.appleMusic(JSONObject(ACCORDIAN_INSTRUMENTAL_LOOKUP), ItemType.TRACK))
        val rows = accordianLyrics()
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.host != "lrclib.net" -> "{}"
                url.queryParameter("artist_name") == playing.artist -> "[]"
                else -> rows
            })
        }
        assertEquals("Hold the light\nOut in the rain", heldBack(found(playing)))
    }

    @Test
    fun aGuestNamedOnlyInTheOldAnswerCannotKeepTheWrongWords() {
        for (version in listOf(18, 20, 25)) checkGuestOnlyInAnswer(version)
        checkGuestOnlyInAnswer(18, artist = "Corvo", wrongCredit = "Fake Duo (with Corvo Band)")
        checkGuestOnlyInAnswer(18, artist = "AC/DC", wrongCredit = "DC")
        checkGuestOnlyInAnswer(18, source = LyricsFinder.LETRAS)
        checkGuestOnlyInAnswer(18, source = "${LyricsFinder.LRCLIB}+${LyricsFinder.YOUTUBE_MUSIC}")
        checkGuestOnlyInAnswer(18, artist = "Corvo feat. Lantern", wrongCredit = "Lantern Band", rightCredit = "Corvo")
        checkGuestOnlyInAnswer(18, title = "Song (feat. Corvo)", artist = "Sia", wrongCredit = "Corvo Lantern", rightCredit = "Sia")
    }

    private fun checkGuestOnlyInAnswer(
        version: Int,
        artist: String = "The Walkers",
        wrongCredit: String = "Fake Duo (with Walkers Band)",
        source: String = LyricsFinder.LRCLIB,
        rightCredit: String = artist,
        title: String = "Song"
    ) {
        val song = MusicMetadata(title, artist, lengthMs = 180_000)
        val cache = LookupCache(File.createTempFile("lyrics-credit", ".json").apply { deleteOnExit() }, Dispatchers.Unconfined)
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, cache = cache)
        runBlocking {
            val old = "$version\u0000${RecordingKey.of(song)}"
            val sheet = """{"words":"Wrong","source":${quote(source)},"length":180000,"lines":[[10000,"Wrong"]]}"""
            kotlinx.coroutines.withContext(Pinning("song")) { cache.put(old, sheet) }
            fake.handler = { throw IOException("offline") }
            val offline = finder.firstLook(song)
            assertEquals("Wrong", (offline.lyrics as Lyrics.Found).words)
            assertTrue(offline.fallback)
            val wrong = answer(song.title, wrongCredit, "Wrong", "[00:10.00] Wrong")
            val right = answer(song.title, rightCredit, "Right", "[00:10.00] Right")
            respond("[$wrong,$right]")
            assertEquals("Right", (finder.lyricsOf(song) as Lyrics.Found).words)
            assertEquals(sheet, cache.get(old))
            fake.requestedUrls.clear()
            assertEquals("Right", (finder.lyricsOf(song) as Lyrics.Found).words)
            assertTrue(fake.requestedUrls.isEmpty())
        }
    }

    @Test
    fun aPartialGuestMatchIsRefreshedWithoutLosingTheDownloadedSheet() {
        val song = MusicMetadata("Song", "Corvo feat. Lantern", lengthMs = 180_000)
        val cache = LookupCache(File.createTempFile("lyrics-guest", ".json").apply { deleteOnExit() }, Dispatchers.Unconfined)
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, cache = cache)
        runBlocking {
            val old = "24\u0000${RecordingKey.of(song)}"
            val sheet = """{"words":"Lantern Band","source":"lrclib","length":180000,"lines":[[10000,"Lantern Band"]]}"""
            // An older, well-timed sheet must not short-circuit the online check either.
            val older = "${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(song)}"
            cache.put(older, """{"words":"One\nTwo","length":180000,"lines":[[10000,"One"],[20000,"Two"]]}""")
            kotlinx.coroutines.withContext(Pinning("song")) { cache.put(old, sheet) }
            val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("guest-timing", Context.MODE_PRIVATE)
            val sync = LyricsSyncStore(preferences)
            val points = listOf(SyncPoint(10_000, 11_000))
            sync.save(song, listOf(LyricLine(10_000, "Lantern Band")), points, byHand = true, ownTimes = true)
            fake.handler = { throw IOException("offline") }
            val offline = finder.firstLook(song)
            assertTrue(offline.fallback)
            val downloaded = offline.lyrics as Lyrics.Found
            assertEquals("Lantern Band", downloaded.words)
            assertEquals(points, sync.load(song, downloaded.lines))
            respond("[${answer(song.title, "Lantern Band", "Wrong")},${answer(song.title, "Corvo", "Right", "[00:10.00] Right")}]")
            val refreshed = finder.lyricsOf(song) as Lyrics.Found
            assertEquals("Right", refreshed.words)
            assertEquals(points, sync.load(song, refreshed.lines, ownTimes = true))
            assertEquals(sheet, cache.get(old))
            assertTrue(cache.pinnedSize() > 0)
            fake.requestedUrls.clear()
            assertEquals("Right", (finder.lyricsOf(song) as Lyrics.Found).words)
            assertTrue(fake.requestedUrls.isEmpty())
        }
    }

    @Test
    fun aLeadArtistAnswerKeptBeforeCheckingTheTakeIsLookedUpAgain() {
        val song = MusicMetadata("Love Song", "Band feat. Guest", lengthMs = 267_000)
        val cache = LookupCache(File.createTempFile("lyrics-lead", ".json").apply { deleteOnExit() }, Dispatchers.Unconfined)
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, cache = cache)
        runBlocking {
            cache.put("23\u0000${RecordingKey.of(song)}", """{"words":"Live","source":"lrclib","length":267000,"lines":[[10000,"Live"]]}""")
            // A downloaded sheet stays available offline, without making the old answer final.
            fake.handler = { throw IOException("offline") }
            val offline = finder.firstLook(song)
            assertTrue(offline.fallback)
            assertEquals("Live", (offline.lyrics as Lyrics.Found).words)
            respond("[${answer(song.title, song.artist, "Studio")}]")
            assertEquals("Studio", (finder.lyricsOf(song) as Lyrics.Found).words)
            fake.requestedUrls.clear()
            assertEquals("Studio", (finder.lyricsOf(song) as Lyrics.Found).words)
            assertTrue(fake.requestedUrls.isEmpty())
        }
    }

    @Test
    fun fullArtistUntimedOrOtherTakeIsUpgradedByLeadArtistOnlyWhenBetter() {
        val credit = "Nonpalidece, Fito Páez & Fabiana Cantilo"
        val song = MusicMetadata("Love Song", credit, lengthMs = 267_000)
        val fullUntimed = lasting(answer("Love Song", credit, "Plain full credit"), 267.0)
        val fullRushed = lasting(
            answer(
                "Love Song", credit, "",
                synced = "[00:43.48] 金色のブレス\n[00:44.64] きらめいたピアス\n[00:45.20] Ah ブローした髪を\n[02:14.35] たそがれのワイン\n[02:14.99] Ah 振りまわす恋を\n[02:22.20] 楽しんで 罪さ"
            ),
            267.0
        )
        val fullOtherTake = lasting(answer("Love Song", credit, "", synced = "[00:05.00] Other take one\n[00:15.00] Other take two"), 238.0)
        val leadTimed = lasting(answer("Love Song", "Nonpalidece", "", synced = "[00:10.00] Timed lead one\n[00:20.00] Timed lead two"), 266.0)
        val leadTimedNoLength = answer("Love Song", "Nonpalidece", "", synced = "[00:10.00] Timed no length one\n[00:20.00] Timed no length two")
        val leadWrongTake = lasting(answer("Love Song", "Nonpalidece", "", synced = "[00:03.00] Wrong take one\n[00:13.00] Wrong take two"), 210.0)
        val leadUntimed = lasting(answer("Love Song", "Nonpalidece", "Plain lead credit"), 266.0)

        fun ask(fullBody: String, leadBody: String?): Lyrics {
            fake.requestedUrls.clear()
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "lrclib.net" && url.queryParameter("artist_name") == credit -> FakeSpotify.html(request, fullBody)
                    url.host == "lrclib.net" && url.queryParameter("artist_name") == "Nonpalidece" ->
                        leadBody?.let { FakeSpotify.html(request, it) } ?: throw IOException("lead down")
                    url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                    else -> FakeSpotify.html(request, """{"results":[]}""")
                }
            }
            return found(song)
        }

        // Untimed full-artist upgraded by well-timed fitting lead-artist.
        val upgradedUntimed = ask("[$fullUntimed]", "[$leadTimed]") as Lyrics.Found
        assertEquals(266_000L, upgradedUntimed.lengthMs)
        assertEquals("Timed lead one\nTimed lead two", upgradedUntimed.words)

        // Rushed full-artist upgraded by well-timed fitting lead-artist.
        val upgradedRushed = ask("[$fullRushed]", "[$leadTimed]") as Lyrics.Found
        assertEquals("Timed lead one\nTimed lead two", upgradedRushed.words)

        // Untimed full-artist upgraded even when lead-artist has no duration (still fits).
        val upgradedNoLength = ask("[$fullUntimed]", "[$leadTimedNoLength]") as Lyrics.Found
        assertEquals("Timed no length one\nTimed no length two", upgradedNoLength.words)

        // Untimed full-artist kept when lead-artist returns none, untimed, wrong take, or fails.
        for (leadBody in listOf("[]", "[$leadUntimed]", "[$leadWrongTake]", null)) {
            val kept = ask("[$fullUntimed]", leadBody) as Lyrics.Found
            assertEquals("Plain full credit", kept.words)
            assertTrue(kept.lines.isEmpty())
        }

        // Other-take full-artist upgraded by well-timed fitting lead-artist with matching length.
        val upgradedOtherTake = ask("[$fullOtherTake]", "[$leadTimed]") as Lyrics.Found
        assertEquals(266_000L, upgradedOtherTake.lengthMs)
        assertEquals("Timed lead one\nTimed lead two", upgradedOtherTake.words)

        // Other-take full-artist kept when lead-artist returns untimed, wrong take, or unknown-length timed copy.
        for (leadBody in listOf("[$leadUntimed]", "[$leadWrongTake]", "[$leadTimedNoLength]", "[]")) {
            val kept = ask("[$fullOtherTake]", leadBody) as Lyrics.Found
            assertEquals(238_000L, kept.lengthMs)
            assertEquals("Other take one\nOther take two", kept.words)
        }

        // Full-artist instrumental skips lead-artist request.
        val instrumental = """{"trackName":"Love Song","artistName":${quote(credit)},"instrumental":true,"plainLyrics":null,"syncedLyrics":null}"""
        assertEquals(Lyrics.Instrumental, ask("[$instrumental]", "[$leadTimed]"))
        assertEquals(listOf(credit), fake.requestedUrls.filter { it.startsWith("https://lrclib.net/") }.map { it.toHttpUrl().queryParameter("artist_name") })
    }

    @Test
    fun singleArtistCreditMakesOnlyOneLrclibRequest() {
        fake.handler = { request ->
            when {
                request.url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                request.url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        for (artist in listOf("Nonpalidece", "  Nonpalidece  ", "&TEAM", "X JAPAN", "!!!")) {
            fake.requestedUrls.clear()
            assertEquals(Lyrics.None, found(MusicMetadata("Unknown", artist)))
            assertEquals(artist, 1, fake.requestedUrls.count { it.startsWith("https://lrclib.net/") })
        }
    }

    @Test
    fun leadArtistFallbackPreservesUnavailableAndRejectsWrongArtists() {
        val credit = "Nonpalidece, Fito Páez & Dean Fraser"
        val song = MusicMetadata("Love Song", credit, lengthMs = 267_000)

        // Failure on the first LRCLIB call returns Unavailable without querying the lead artist.
        fake.handler = { request ->
            when {
                request.url.host == "lrclib.net" -> throw IOException("lrclib down")
                request.url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        fake.requestedUrls.clear()
        assertEquals(Lyrics.Unavailable, found(song))
        assertTrue(fake.requestedUrls.filter { it.startsWith("https://lrclib.net/") }.all { it.toHttpUrl().queryParameter("artist_name") == credit })

        // Empty list on full credit + failure on lead artist returns Unavailable rather than None.
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("artist_name") == credit -> FakeSpotify.html(request, "[]")
                url.host == "lrclib.net" && url.queryParameter("artist_name") == "Nonpalidece" -> throw IOException("lead down")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        assertEquals(Lyrics.Unavailable, found(song))

        // Wrong artist returned under the lead artist query is rejected by belongsTo.
        val wrongArtist = lasting(answer("Love Song", "Sara Bareilles", "", synced = "[00:10.00] Not this song\n[00:20.00] Wrong artist"), 267.0)
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("artist_name") == credit -> FakeSpotify.html(request, "[]")
                url.host == "lrclib.net" && url.queryParameter("artist_name") == "Nonpalidece" -> FakeSpotify.html(request, "[$wrongArtist]")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        assertEquals(Lyrics.None, found(song))
    }

    @Test
    fun multiArtistCachedUntimedLyricsAreUpgradedWhileTimedOnesStayCached() {
        val credit = "Nonpalidece, Fito Páez & Dean Fraser"
        val song = MusicMetadata("Love Song", credit, lengthMs = 267_000)
        val timed = lasting(answer("Love Song", "Nonpalidece", "", synced = "[00:10.00] Escucha bien\n[00:20.00] Esta canción"), 266.0)
        val file = File.createTempFile("lyrics-lead-cache", ".json").apply { delete(); deleteOnExit() }
        try {
            val cache = LookupCache(file, Dispatchers.Unconfined)
            val finder = LyricsFinder(fake.client(), "test", busyPauseMs = 0, cache = cache)
            val oldKey = "${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(song)}"
            runBlocking {
                // Already well-timed and fitting at CACHE_VERSION: kept with no network call.
                cache.put(oldKey, """{"words":"Cached one\nCached two","length":266000,"lines":[[10000,"Cached one"],[20000,"Cached two"]]}""")
                fake.requestedUrls.clear()
                assertEquals("Cached one\nCached two", (finder.firstLook(song).lyrics as Lyrics.Found).words)
                assertTrue(fake.requestedUrls.isEmpty())

                // Untimed at CACHE_VERSION: rechecked and upgraded via lead artist.
                cache.put(oldKey, """{"words":"Old untimed","lines":[]}""")
                fake.handler = { request ->
                    val url = request.url
                    when {
                        url.host == "lrclib.net" && url.queryParameter("artist_name") == credit -> FakeSpotify.html(request, "[]")
                        url.host == "lrclib.net" && url.queryParameter("artist_name") == "Nonpalidece" -> FakeSpotify.html(request, "[$timed]")
                        else -> FakeSpotify.html(request, "{}")
                    }
                }
                val upgraded = finder.firstLook(song).lyrics as Lyrics.Found
                assertEquals(LyricsFinder.LRCLIB, upgraded.source)
                assertEquals(listOf(LyricLine(10_000, "Escucha bien"), LyricLine(20_000, "Esta canción")), upgraded.lines)

                // Other-take timed sheet at CACHE_VERSION is also rechecked; a miss still keeps it.
                val otherSong = MusicMetadata("Other Song", credit, lengthMs = 267_000)
                cache.put(
                    "${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.of(otherSong)}",
                    """{"words":"Other take","length":238000,"lines":[[10000,"Other take"]]}"""
                )
                fake.handler = { request ->
                    when {
                        request.url.host == "lrclib.net" -> FakeSpotify.html(request, "[]")
                        request.url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                        else -> FakeSpotify.html(request, """{"results":[]}""")
                    }
                }
                fake.requestedUrls.clear()
                val preserved = finder.firstLook(otherSong).lyrics as Lyrics.Found
                assertEquals("Other take", preserved.words)
                assertTrue(fake.requestedUrls.isNotEmpty())

                // Earlier (v18) YouTube Music well-timed fitting sheet is kept with no network call.
                val earlierSong = MusicMetadata("Earlier Song", credit, lengthMs = 267_000)
                cache.put(
                    "18\u0000${RecordingKey.of(earlierSong)}",
                    """{"words":"Earlier one\nEarlier two","length":266000,"source":"youtube_music","lines":[[10000,"Earlier one"],[20000,"Earlier two"]]}"""
                )
                fake.requestedUrls.clear()
                assertEquals("Earlier one\nEarlier two", (finder.firstLook(earlierSong).lyrics as Lyrics.Found).words)
                assertTrue(fake.requestedUrls.isEmpty())
            }
        } finally {
            file.delete()
        }
    }

    /** What's found for [song] in [totalTimeoutMs] when [waitMs] go by before a request [answers] has none for is given up on, and NetEase has no words. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun foundWhenSomeNeverAnswer(
        song: MusicMetadata, waitMs: Long, totalTimeoutMs: Long, busyPauseMs: Long = 0, answers: (HttpUrl) -> String?
    ): Lyrics {
        var look: Lyrics? = null
        kotlinx.coroutines.test.runTest {
            fake.handler = { request ->
                val answer = if (request.url.host == "music.163.com") """{"result":{}}""" else answers(request.url)
                // One millisecond more, as what's due right then isn't run.
                if (answer == null) testScheduler.advanceTimeBy(waitMs + 1)
                FakeSpotify.html(request, answer.orEmpty())
            }
            val clock = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
            look = LyricsFinder(fake.inlineClient(), "test", clock, busyPauseMs = busyPauseMs, matching = clock, totalTimeoutMs = totalTimeoutMs).firstLook(song).lyrics
        }
        return checkNotNull(look)
    }

    @Test
    fun aStoreThatNeverSaysHowLongASongIsLosesNoWords() {
        val copies = listOf(200, 260).joinToString(",", "[", "]") {
            lasting(answer("Song", "Band", "", synced = "[00:10.00]Sung for $it\n[00:20.00]Second line of it"), it.toDouble())
        }
        // LRCLIB can be busy first too, so its own time runs out before the store's, or the whole lookup's does.
        for ((busy, totalMs) in listOf(0 to 30_000L, 1 to 30_000L, 1 to 10_000L)) {
            var tries = 0
            val look = foundWhenSomeNeverAnswer(song.copy(lengthMs = null), 5_000, totalMs, busyPauseMs = if (busy == 0) 0 else 8_000) {
                if (it.host != "lrclib.net") null else if (tries++ < busy) """{"message":"The server is busy","statusCode":503}""" else copies
            }
            assertEquals("$busy, $totalMs", "Sung for 200\nSecond line of it", (look as? Lyrics.Found)?.words)
        }
    }

    /** What LRCLIB has while the store is silent counts as its words, so other places aren't asked for theirs. */
    @Test
    fun lrclibsCopyIsTheSongsWhenItsTimeRunsOutBeforeTheStoreSays() {
        val copies = listOf(200, 260).joinToString(",", "[", "]") {
            lasting(answer("Song", "Band", "", synced = "[00:10.00]Sung for $it\n[00:20.00]Second line of it"), it.toDouble())
        }
        var tries = 0
        val asked = mutableSetOf<String>()
        val look = foundWhenSomeNeverAnswer(song.copy(lengthMs = null), 5_000, 60_000, busyPauseMs = 8_000) {
            asked += it.host
            if (it.host == "itunes.apple.com") null else if (it.host != "lrclib.net") "{}" else if (tries++ == 0) """{"message":"The server is busy","statusCode":503}""" else copies
        }
        assertEquals("Sung for 200\nSecond line of it", (look as? Lyrics.Found)?.words)
        assertEquals(asked.toString(), 2, tries)
        assertFalse(asked.toString(), asked.any { "letras" in it || "genius" in it })
    }

    /** Timed too fast to sing, so better times are looked for. */
    private fun tooFast(words: String) = (10..15).joinToString("\n") { "[00:01.$it]$words, in a line that goes by at once $it" }

    @Test
    fun aCopyTheStoreSaysIsAnotherTakesIsNotShownWhenTheTimeRunsOutLater() {
        val wellTimed = lasting(answer("Song", "Band", "", synced = "[00:10.00]Another take\n[00:20.00]Second line of it"), 260.0)
        val copies = "[$wellTimed,${lasting(answer("Song", "Band", "", synced = tooFast("This take's")), 200.0)}]"
        val look = foundWhenSomeNeverAnswer(song.copy(lengthMs = null), 900, 900) {
            when {
                it.host == "lrclib.net" -> copies
                it.host == "itunes.apple.com" && it.encodedPath == "/search" -> """{"results":[{"trackId":7,"trackName":"Song","artistName":"Band","trackTimeMillis":200000}]}"""
                else -> null
            }
        }
        assertEquals("This take's, in a line that goes by at once 10", (look as? Lyrics.Found)?.words?.lines()?.first())
    }

    @Test
    fun theLeadArtistsBadlyTimedCopyIsNoBetterThanTheWholeCreditsWords() {
        val song = MusicMetadata("Kite", "Lake Choir, Second, Third")
        val byLead = listOf(200, 260).joinToString(",", "[", "]") { lasting(answer("Kite", "Lake Choir", "", synced = tooFast("Sung for $it")), it.toDouble()) }
        var tries = 0
        // LRCLIB's time runs out while the store is asked which of the lead artist's copies it is, and the whole lookup's later.
        val look = foundWhenSomeNeverAnswer(song, 5_000, 15_000, busyPauseMs = 8_000) {
            when {
                it.host != "lrclib.net" -> null
                it.queryParameter("artist_name") == "Lake Choir" -> byLead
                tries++ == 0 -> """{"message":"The server is busy","statusCode":503}"""
                else -> "[${answer("Kite", song.artist, "First line of it")}]"
            }
        }
        assertEquals("First line of it", (look as? Lyrics.Found)?.words)
    }

    @Test
    fun wordsLrclibHasAreShownWhenTheTimeRunsOutAfterThem() {
        val song = MusicMetadata("Kite", "Lake Choir, Second, Third", lengthMs = 200_000)
        fun copy(artist: String) = "[${lasting(answer("Kite", artist, "First line of it"), 200.0)}]"
        // Found under the whole credit, and nothing said of the lead artist's.
        val whole = foundWhenSomeNeverAnswer(song, 900, 900) { if (it.queryParameter("artist_name") == song.artist) copy(song.artist) else null }
        assertEquals("First line of it", (whole as? Lyrics.Found)?.words)
        // Found under the lead artist, and the store says nothing.
        val lead = foundWhenSomeNeverAnswer(song, 900, 900) {
            if (it.host != "lrclib.net") null else if (it.queryParameter("artist_name") == "Lake Choir") copy("Lake Choir") else "[]"
        }
        assertEquals("First line of it", (lead as? Lyrics.Found)?.words)
    }

    /** A master whose song and singer only the stores tell apart: its words in full are found, and those of its other name are slow. */
    @Test
    fun aMastersWordsAreShownWhenTheTimeRunsOutForItsOtherNames() {
        val song = MusicMetadata("Copper Carousel (2021 Master)", "銅色の回転木馬 (2021 Master)")
        fun track(name: String, by: String) = """{"results":[{"trackName":"$name","artistName":"$by","trackId":71,"artistId":5,"trackTimeMillis":210000}]}"""
        val look = foundWhenSomeNeverAnswer(song, 900, 900) { url ->
            when {
                url.host == "itunes.apple.com" && url.queryParameter("term") == song.title -> track(song.title, "Lake Choir")
                url.host == "itunes.apple.com" && url.encodedPath == "/lookup" -> track(song.artist, "湖の合唱団")
                url.host == "itunes.apple.com" -> """{"results":[]}"""
                url.host != "lrclib.net" -> "{}"
                url.queryParameter("artist_name") != "Lake Choir" -> "[]"
                url.queryParameter("track_name") == "Copper Carousel" -> null
                else -> "[${lasting(answer(song.title, "Lake Choir", "A silver pine"), 210.0)}]"
            }
        }
        assertEquals("A silver pine", (look as? Lyrics.Found)?.words)
    }

    /** A note on how it's sung hides neither the words timed beside it nor another copy's. */
    @Test
    fun aNoteAloneDoesNotHideTheWords() {
        val timed = "[00:01.00]First line\n[00:09.00]Second line"
        for (copies in listOf(
            listOf(answer("Song", "Band", "(x2)", synced = timed)),
            listOf(answer("Song", "Band", "", synced = "[00:01.00](x2)"), answer("Song", "Band", "", synced = timed)),
            listOf(answer("Song", "Band", "(x2)"), answer("Song", "Band", "", synced = timed)),
        )) {
            fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") copies.joinToString(",", "[", "]") else "{}") }
            val look = found(song) as? Lyrics.Found
            assertEquals("$copies", "First line\nSecond line" to 2, look?.words to look?.lines?.size)
        }
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun lrclibTimeoutDuringLeadArtistFallbackKeepsFullArtistWords() = kotlinx.coroutines.test.runTest {
        val credit = "Nonpalidece, Fito Páez & Dean Fraser"
        val song = MusicMetadata("Love Song", credit, lengthMs = 267_000)
        val fullUntimed = lasting(answer("Love Song", credit, "Plain full credit"), 267.0)
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "lrclib.net" && url.queryParameter("artist_name") == credit -> FakeSpotify.html(request, "[$fullUntimed]")
                url.host == "lrclib.net" -> FakeSpotify.html(request, """{"message":"The server is busy","statusCode":503}""")
                url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        val clock = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val finder = LyricsFinder(fake.inlineClient(), "test", clock, busyPauseMs = 5_000, matching = clock)
        val kept = finder.lyricsOf(song) as Lyrics.Found
        assertEquals("Plain full credit", kept.words)

        // When the outer timeout fires on the first call with nothing found yet, it stays Unavailable.
        fake.handler = { request ->
            when {
                request.url.host == "lrclib.net" -> FakeSpotify.html(request, """{"message":"The server is busy","statusCode":503}""")
                request.url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        assertEquals(Lyrics.Unavailable, finder.lyricsOf(song))
    }

    @Test
    fun rejectedInstrumentalLeadArtistFallbackDoesNotMarkFullArtistWords() {
        val credit = "Nonpalidece, Fito Páez & Dean Fraser"
        val song = MusicMetadata("Love Song", credit, lengthMs = 267_000)
        val fullUntimed = lasting(answer("Love Song", credit, "Plain full credit"), 267.0)
        val leadInstrumental = lasting(instrumentalCopy("Love Song", "Nonpalidece"), 267.0)
        val leadTimed = lasting(answer("Love Song", "Nonpalidece", "", synced = "[00:10.00] Escucha bien\n[00:20.00] Esta canción"), 266.0)

        fun ask(fullBody: String, leadBody: String): Lyrics {
            fake.requestedUrls.clear()
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "lrclib.net" && url.queryParameter("artist_name") == credit -> FakeSpotify.html(request, fullBody)
                    url.host == "lrclib.net" && url.queryParameter("artist_name") == "Nonpalidece" -> FakeSpotify.html(request, leadBody)
                    url.encodedPath == "/api/search/get" -> FakeSpotify.html(request, """{"result":{}}""")
                    else -> FakeSpotify.html(request, """{"results":[]}""")
                }
            }
            return found(song)
        }

        // Rejected instrumental fallback keeps full-artist words without leaking Marks.marked onto them.
        val kept = ask("[$fullUntimed]", "[$leadInstrumental,$leadInstrumental]") as Lyrics.Found
        assertEquals("Plain full credit", kept.words)
        assertFalse(kept.markedInstrumental)

        // Chosen fallback with instrumental copies propagates Marks.marked to the chosen result.
        val markedFound = ask("[]", "[$leadInstrumental,$leadInstrumental,$leadTimed]") as Lyrics.Found
        assertEquals("Escucha bien\nEsta canción", markedFound.words)
        assertTrue(markedFound.markedInstrumental)

        // Chosen instrumental fallback when full credit had none stays LikelyInstrumental.
        assertEquals(Lyrics.LikelyInstrumental, ask("[]", "[$leadInstrumental,$leadInstrumental]"))
    }

    /** Were each line, note or word compared with the rest, these would take minutes. */
    @Test(timeout = 60_000)
    fun aLongSheetIsReadAtOnce() {
        fun cleaned(words: String) = LyricsFinder.cleaned(Lyrics.Found(words), song).words
        val lines = List(50_000) { "la" }.joinToString("\n")
        assertEquals(lines, cleaned(lines))
        assertEquals("Sung", cleaned("Sung" + " (x2)".repeat(50_000)))
        val hyphens = "a-".repeat(200_000)
        assertEquals(hyphens, cleaned(hyphens))
        val timed = LyricLine(0, "la (x2)", List(50_000) { TimedWord(0, "la") } + TimedWord(0, "(x2)"))
        assertEquals(50_000, LyricsFinder.cleaned(Lyrics.Found("la", listOf(timed)), song).lines.single().words.size)
        // LRCLIB takes a copy from anyone.
        for ((many, isTaken) in listOf(10_000 to true, 10_001 to false)) {
            respond("[${answer("Song", "Band", List(many) { "la" }.joinToString("\n"))}]")
            assertEquals(isTaken, words(song) != null)
        }
    }

    @Test
    fun leadArtistExtractsFirstArtistOnlyWhenCreditNamesMoreThanOne() {
        assertEquals("Nonpalidece", SongNames.leadArtist("Nonpalidece, Fito Páez, Fabiana Cantilo & Dean Fraser"))
        assertEquals("Band", SongNames.leadArtist("Band feat. Guest"))
        assertEquals("Band", SongNames.leadArtist("Band  feat. Guest"))
        assertEquals("Band", SongNames.leadArtist("Band featuring Guest"))
        assertEquals("Band", SongNames.leadArtist("Band (feat. Guest)"))
        assertEquals("Band", SongNames.leadArtist("Band ( feat. Guest)"))
        assertEquals("Band (UK)", SongNames.leadArtist("Band (UK) (feat. Guest)"))
        assertEquals("Band", SongNames.leadArtist("Band（feat. Guest）"))
        assertEquals("Band", SongNames.leadArtist("Band［feat. Guest］"))
        assertEquals("Lil Nas X", SongNames.leadArtist("Lil Nas X feat. Billy Ray Cyrus"))
        assertEquals("Lil Nas X", SongNames.leadArtist("Lil Nas X & Billy Ray Cyrus"))
        assertEquals("Static-X", SongNames.leadArtist("Static-X & Band"))
        assertEquals("&TEAM", SongNames.leadArtist("&TEAM & Band"))
        assertEquals("FTISLAND", SongNames.leadArtist("FTISLAND & Band"))
        assertEquals("Artist A", SongNames.leadArtist("Artist A with Artist B"))
        assertEquals("Zion", SongNames.leadArtist("Zion y Lennox"))
        assertEquals("A", SongNames.leadArtist("A，B"))
        assertEquals("A", SongNames.leadArtist("A ＆ B"))
        assertEquals("A", SongNames.leadArtist("A、B"))
        assertEquals("A", SongNames.leadArtist("A；B"))
        assertEquals("A", SongNames.leadArtist("A ＋ B"))
        assertEquals("A", SongNames.leadArtist("A ／ B"))
        assertNull(SongNames.leadArtist("Nonpalidece"))
        assertNull(SongNames.leadArtist("  Nonpalidece  "))
        assertNull(SongNames.leadArtist("&TEAM"))
        assertNull(SongNames.leadArtist("X JAPAN"))
        assertNull(SongNames.leadArtist("X Ambassadors"))
        assertNull(SongNames.leadArtist("  with Corvo"))
        assertNull(SongNames.leadArtist("Lil Nas X"))
        assertNull(SongNames.leadArtist("Static-X"))
        assertNull(SongNames.leadArtist("Generation X"))
        assertNull(SongNames.leadArtist("Corvo with "))
        assertNull(SongNames.leadArtist("Band feat."))
        assertNull(SongNames.leadArtist("Band feat. "))
        assertNull(SongNames.leadArtist("Band (feat.)"))
        assertNull(SongNames.leadArtist("Band (feat. Guest"))
        assertNull(SongNames.leadArtist("feat. Guest"))
        assertNull(SongNames.leadArtist("feat. Guest & Band"))
        assertNull(SongNames.leadArtist("(feat. Guest)"))
        assertNull(SongNames.leadArtist(""))
        assertNull(SongNames.leadArtist("&"))
        assertNull(SongNames.leadArtist("Band & "))
        assertNull(SongNames.leadArtist("!!! & Band"))
        assertNull(SongNames.leadArtist("Band & !!!"))
    }

    private companion object {
        /** Marc Strain's "Smalltown Boy" in the iTunes Store, and Bronski Beat's. */
        const val MARC_STRAIN = 1741946001L
        const val BRONSKI_BEAT = 1320069110L
    }
}
