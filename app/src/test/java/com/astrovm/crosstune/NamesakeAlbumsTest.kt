package com.astrovm.crosstune

import com.astrovm.crosstune.LyricsFinder.Lyrics
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** The store lists the pianist's pieces under longer titles, and singers under the pianist's name (Issue #1352). */
@RunWith(RobolectricTestRunner::class)
class NamesakeAlbumsTest {
    private fun results(vararg rows: JSONObject) = JSONObject().put("results", JSONArray(rows.toList())).toString()

    private fun artist(id: Long?, genre: String, amg: Long? = null, name: String = "Fake Trio") =
        JSONObject().put("wrapperType", "artist").put("artistName", name).put("artistId", id)
            .put("amgArtistId", amg).put("primaryGenreName", genre)

    private fun song(id: Long?, name: String = "Fake Trio", title: String = "Rain in D Major", genre: String = "Classical") =
        JSONObject().put("wrapperType", "track").put("kind", "song").put("trackId", 1234).put("trackName", title)
            .put("artistName", name).put("artistId", id).put("primaryGenreName", genre)

    private fun album(id: Long?, genre: String = "Classical", tracks: Int = 12, by: Long = 101) =
        JSONObject().put("wrapperType", "collection").put("collectionType", "Album").put("collectionId", id)
            .put("artistId", by).put("trackCount", tracks).put("primaryGenreName", genre)

    private val pianist = artist(101, "New Age", 501, "FAKÉ-TRIO")
    private val singer = artist(102, "Country")
    private val dj = artist(103, "Dance")
    private val namesakes = results(singer, pianist, dj)
    private val pieces = results(pianist, album(11, "Instrumental"), album(12, "Folk"), album(13, "Jazz"))

    /** Only [songs] and [retry] answer searches for this artist's recordings. A title-only search for a cover finds none. */
    private fun expect(
        expected: Lyrics,
        lookup: Boolean = false,
        artists: String = namesakes,
        songs: String = results(song(101)),
        albums: String? = pieces,
        title: String = "Rain Piano Solo",
        retry: String = songs,
        words: String = "[]"
    ) {
        val fake = FakeSpotify()
        fake.handler = { request ->
            val url = request.url
            val body = when (url.host) {
                "lrclib.net" -> words
                "itunes.apple.com" -> when (url.queryParameter("entity")) {
                    "musicArtist" -> artists
                    "album" -> albums ?: throw IOException("offline")
                    "song" -> when (url.queryParameter("term")) {
                        "$title Fake Trio" -> songs
                        title -> results()
                        else -> retry
                    }
                    else -> results()
                }
                else -> "{}"
            }
            FakeSpotify.html(request, body)
        }
        val answer = runBlocking { LyricsFinder(fake.inlineClient(), "test", busyPauseMs = 0).lyricsOf(MusicMetadata(title, "Fake Trio")) }
        assertEquals(title, expected, answer)
        val asked = fake.requestedUrls.filter { "itunes.apple.com" in it }
        val album = "https://itunes.apple.com/lookup?id=101&country=us&entity=album&limit=10"
        assertEquals(if (lookup) listOf(album) else emptyList(), asked.filter { "entity=album" in it })
        val searches = asked.count { "entity=song" in it && "Fake%20Trio" in it }
        assertEquals(title, if (title == "Rain (Live)" || ": 1." in title) 2 else 1, searches)
    }

    @Test
    fun thePianistsOtherPiecesAndAlbumsSettleATieInAnyOrder() {
        // The US store supplies a mix of namesakes and other artists. Only one namesake has an AMG profile.
        val other = artist(201, "Pop", 601, "Another Artist")
        val songs = results(song(201, "Another Artist"), song(101), song(101, "Fake Trio & Guests"))
        for (artists in listOf(results(pianist, singer, dj, other), results(singer, dj, other, pianist), namesakes)) {
            expect(Lyrics.LikelyInstrumental, lookup = true, artists = artists, songs = songs)
        }
        // An artist can have another name in the store's language and still have the very same ID.
        expect(Lyrics.LikelyInstrumental, lookup = true, songs = results(song(101, "Trío de Prueba")))
        // A wordless genre tied twice for first is also eligible.
        expect(Lyrics.LikelyInstrumental, lookup = true, artists = results(singer, artist(104, "New Age"), pianist, artist(105, "Country"), dj))
    }

    @Test
    fun anUnknownSongAndASingersSongNeverBorrowThePianistsAlbums() {
        val singerSong = song(102, "Fake-Trio", "Rain on Me", "Country")
        for (songs in listOf(results(), results(song(null)), results(song(0)), results(song(201, "Another Artist")),
            results(singerSong), results(song(101), singerSong), results(singerSong, song(101)))) {
            expect(Lyrics.None, songs = songs)
        }
        // A bare title could be someone else's recording.
        expect(Lyrics.None, title = "Rain (Live)", songs = results(), retry = results(song(101)))
        expect(Lyrics.None, title = "Rain (Live)", retry = results(singerSong))
        expect(Lyrics.None, title = "Rain (Live)", retry = results(song(101, title = "Rain", genre = "Pop")))
    }

    @Test
    fun onlyOneIdentifiedNamesakeWithTheWholeNameAndATopWordlessGenreCanBreakATie() {
        for (profile in listOf(
            artist(101, "Classical"), artist(101, "Classical", 0), artist(null, "Classical", 501), artist(0, "Classical", 501),
            artist(101, "Classical", 501, "The Fake Trio"), artist(101, "Pop", 501)
        )) expect(Lyrics.None, artists = results(profile, singer, dj))
        expect(Lyrics.None, artists = results(pianist, artist(102, "Country", 502), dj))
        expect(Lyrics.None, artists = results(pianist, singer, dj, artist(104, "Country"), artist(105, "Dance")))
        // The rules for two namesakes and for a clear lead still apply, with no album request.
        expect(Lyrics.None, artists = results(singer, pianist))
        expect(Lyrics.LikelyInstrumental, artists = results(pianist, singer))
        expect(Lyrics.LikelyInstrumental, artists = results(singer, pianist, artist(104, "New Age")))
        expect(Lyrics.None, artists = results(pianist, singer, artist(104, "Country")))
    }

    @Test
    fun twoDistinctAlbumsAndMoreThanHalfMustBeWordless() {
        val first = album(11)
        expect(Lyrics.LikelyInstrumental, lookup = true, albums = results(first, album(12, "Instrumental", tracks = 2)))
        expect(Lyrics.LikelyInstrumental, lookup = true, albums = results(first, album(12), album(13, "Pop"), album(13, "Pop")))
        expect(Lyrics.None, lookup = true, albums = results(first, album(12), album(13, "Folk"), album(14, "Pop")))
        expect(Lyrics.None, lookup = true, albums = results(first, album(12), album(13, "Folk"), album(14, "Pop"), album(15, "Pop")))
        // Apple's artist header, singles, collaborations under another ID and copies of an album get no vote.
        for (extra in listOf(pianist, first, album(null), album(0), album(12, tracks = 1), album(12, by = 102),
            album(12).put("wrapperType", "track"), album(12).put("collectionType", "Audiobook"))) {
            expect(Lyrics.None, lookup = true, albums = results(first, extra))
        }
        val ten = (1L..10).map { album(it, if (it <= 5) "Jazz" else "Pop") }
        expect(Lyrics.None, lookup = true, albums = results(pianist, *ten.toTypedArray(), album(11)))
    }

    @Test
    fun aFailedAlbumLookupLeavesTheSongUnclassifiedAndIsNotRetriedUnderAnotherTitle() {
        for (albums in listOf(null, "{", "[]", "{}", results())) {
            expect(Lyrics.None, lookup = true, title = "Rain (Live)", albums = albums)
        }
    }

    @Test
    fun aMovementSearchStillTriesBothSpellingsAndListensToBothAnswers() {
        val played = "Rain: 1. Andante"
        val named = "Rain: I. Andante"
        expect(Lyrics.None, title = played, retry = results(song(102, title = named, genre = "Pop")))
        expect(Lyrics.LikelyInstrumental, title = played, retry = results(song(101, title = named)))
        expect(Lyrics.None, title = played, retry = results(song(102)))
        expect(Lyrics.None, title = played, songs = results(song(102)), retry = results(song(101)))
        expect(Lyrics.None, title = played, songs = results(), retry = results(song(101)))
        expect(Lyrics.LikelyInstrumental, lookup = true, title = played, retry = results())
    }

    @Test
    fun wordsOrTheRecordingsOwnGenreWinBeforeAnyAlbumLookup() {
        expect(Lyrics.None, songs = results(song(101, title = "Rain Piano Solo", genre = "Pop")))
        expect(Lyrics.LikelyInstrumental, songs = results(song(101, title = "Rain Piano Solo")))
        val sung = """[{"trackName":"Rain Piano Solo","artistName":"Fake Trio","plainLyrics":"I hear the rain"}]"""
        expect(Lyrics.Found("I hear the rain", source = LyricsFinder.LRCLIB), words = sung)
        // Only the last search, for the names in the title, can find these words.
        val named = """[{"trackName":"Rain","artistName":"Piano Solo","plainLyrics":"I hear the rain"}]"""
        expect(Lyrics.Found("I hear the rain", source = LyricsFinder.LRCLIB), words = named)
    }
}
