package com.astrovm.crosstune

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Runs under Robolectric for the real org.json. */
@RunWith(RobolectricTestRunner::class)
class MusicBrainzTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeSpotify()
    private val song = MusicMetadata("De Música Ligera", "Soda Stereo")

    private val app: Context = ApplicationProvider.getApplicationContext()

    /** A fake request should never spend longer than this waiting for its turn. */
    private fun <T> ask(block: suspend () -> T): T = runBlocking { withTimeout(3_000L) { block() } }

    @Test
    fun bandCreditOnMusicBrainzIsLookedUpWhole() {
        val asked = listOf("AC/DC", "Simon & Garfunkel", "X/Y").map { credit ->
            answering(emptyList())
            fake.requestedUrls.clear()
            facts(MusicMetadata("Song", credit))
            fake.requestedUrls.first().toHttpUrl().queryParameter("query").orEmpty().substringAfter("artist:\"").substringBefore('"')
        }
        assertEquals(listOf("AC/DC", "Simon & Garfunkel", "X"), asked)
        fake.requestedUrls.clear()
        assertNull(facts(song.copy(artist = "&")))
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun onlyKnownBandsNeedANewReleaseLookup() {
        val file = File(folder.root, "musicbrainz.json")
        val old = LookupCache(file, Dispatchers.Unconfined)
        val credits = listOf("AC/DC", "AC/DC & Guest", "AC/DC [with Guest]", "Ann/Bea")
        for (artist in credits) ask { old.keep("release|Song|$artist", """{"year":1979}""") }
        answering(listOf(recording("band", "1980", title = "Song", credit = "AC/DC")))
        for (artist in listOf("AC/DC", "AC/DC & Guest", "AC/DC [with Guest]")) {
            assertEquals(artist, 1980, facts(MusicMetadata("Song", artist))?.year)
        }
        assertEquals(1979, facts(MusicMetadata("Song", "Ann/Bea"))?.year)
    }

    @Test
    fun aGroupsYearIsNotTheYearAnArtistNamedForPartOfItRecordedTheSong() {
        answering(listOf(recording("other", "1979", credit = "DC"), recording("band", "1980", credit = "AC/DC")))
        assertEquals(1980, facts(song.copy(artist = "AC/DC"))?.year)
    }

    @Test
    fun anArtistAliasRequiresOneExactArtistAndIgnoresSearchHints() = ask {
        val response = """{"artists":[{"id":"artist-1","name":"米津玄師","aliases":[{"name":"Kenshi Yonezu","type":"Artist name"},{"name":"Unrelated","type":"Search hint"}]}]}"""
        fake.handler = { request -> FakeSpotify.html(request, response) }
        val service = brainz()
        assertEquals(setOf("米津玄師", "Kenshi Yonezu"), service.matcherArtistAliases("米津玄師"))
        assertEquals(setOf("米津玄師", "Kenshi Yonezu"), service.artistAliases("米津玄師"))
        assertEquals(1, fake.requestedUrls.size)
        val ambiguous = """{"artists":[{"id":"artist-1","name":"Same"},{"id":"artist-2","name":"Same"}]}"""
        fake.handler = { request -> FakeSpotify.html(request, ambiguous) }
        assertEquals(emptySet<String>(), service.artistAliases("Same"))
        fake.handler = { request -> FakeSpotify.html(request, """{"artists":[{"name":"No ID"}]}""") }
        assertEquals(emptySet<String>(), service.artistAliases("No ID"))
    }

    @Test
    fun aFailedArtistAliasSearchIsRetried() = ask {
        val service = brainz()
        assertEquals(emptySet<String>(), service.artistAliases(""))
        fake.handler = { throw IOException("offline") }
        assertNull(service.artistAliases("米津玄師"))
        for (answer in listOf("not json", "{}")) {
            fake.handler = { request -> FakeSpotify.html(request, answer) }
            assertNull(answer, service.artistAliases("米津玄師"))
        }
        fake.handler = { request -> FakeSpotify.html(request, """{"artists":[{"id":"artist-1","name":"米津玄師"}]}""") }
        assertEquals(setOf("米津玄師"), service.artistAliases("米津玄師"))
    }

    private fun brainz(
        file: File = File(folder.root, "musicbrainz.json"), gapMs: Long = 0, turn: MusicBrainz.Turn = MusicBrainz.Turn(), busyWaitMs: Long = 0,
        wallClock: () -> Long = System::currentTimeMillis
    ) = MusicBrainz(fake.client(), "2.3.3", LookupCache(file, Dispatchers.Unconfined), turn, Dispatchers.Unconfined, gapMs, busyWaitMs, wallClock, againAfterMs = listOf(0L, 0L, 0L))

    /** An app other than [app], as the next test's is. */
    private fun anotherApp(): Context = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
    }

    private fun group(title: String, date: String, secondary: List<String>? = null, id: String = title) = JSONObject()
        .put("id", id).put("title", title).put("primary-type", "Album").put("first-release-date", date)
        .apply { secondary?.let { put("secondary-types", JSONArray(it)) } }

    private fun release(group: JSONObject) = JSONObject().put("title", group.getString("title")).put("release-group", group)

    private fun recording(
        id: String,
        date: String?,
        title: String = "De música ligera",
        credit: String = "Soda Stereo",
        note: String = "",
        on: List<JSONObject> = listOf(group("Una parte de la euforia", "1991", listOf("Compilation"))),
        aliases: List<String> = emptyList()
    ) = JSONObject().put("id", id).put("title", title).put("disambiguation", note)
        .put("artist-credit", JSONArray().put(JSONObject().put("name", credit).put("joinphrase", "").put("artist", JSONObject().put("name", credit).put("aliases", JSONArray(aliases.map { JSONObject().put("name", it) })))))
        .put("releases", JSONArray(on.map(::release)))
        .apply { date?.let { put("first-release-date", it) } }

    /** MusicBrainz answering a search with [recordings], and each recording's releases with [albums]. */
    private fun answering(recordings: List<JSONObject>, albums: Map<String, List<JSONObject>> = emptyMap()) {
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/ws/2/recording" -> JSONObject().put("recordings", JSONArray(recordings))
                else -> JSONObject().put("releases", JSONArray(albums[request.url.queryParameter("recording")].orEmpty().map(::release)))
            }
            FakeSpotify.html(request, body.toString())
        }
    }

    private fun facts(song: MusicMetadata = this.song, brainz: MusicBrainz = brainz()) = ask { brainz.release(song) }

    @Test
    fun aSearchAsksForTheWholeFirstNameOfTheCredit() {
        // "FT" starts a name here, and "featuring" is one marker, not "feat" and "uring" (in every width). An "x" with no
        // name before it is part of the name: main asked for "JAPAN". A guest's credit alone asks for the guest, as on main.
        val credits = listOf("FTISLAND", "ＦＴＩＳＬＡＮＤ", "Fake Band featuring Corvo", "Fake Band ｆｅａｔｕｒｉｎｇ Corvo", "feat Corvo", "Ｘ ＪＡＰＡＮ feat. Corvo")
        val asked = credits.map { credit ->
            answering(emptyList())
            fake.requestedUrls.clear()
            facts(MusicMetadata("Fake Song", credit))
            fake.requestedUrls.first().toHttpUrl().queryParameter("query").orEmpty().substringAfter("artist:\"").substringBefore('"')
        }
        assertEquals(listOf("FTISLAND", "ＦＴＩＳＬＡＮＤ", "Fake Band", "Fake Band", "Corvo", "Ｘ ＪＡＰＡＮ"), asked)
    }

    @Test
    fun theYearIsTheEarliestRecordingsAndTheAlbumIsThePlainOneItCameOutOn() {
        val studio = group("Canción animal", "1990-09")
        answering(
            listOf(
                recording("remix", "2017-03-10", note = "SEP7IMO DIA"),
                recording("live", "1997-12-16", note = "live, 1997-09-20: Estadio River Plate"),
                recording("studio", "1990"),
                recording("other-live", "2008", on = listOf(group("Me verás volver", "2008", listOf("Live"))))
            ),
            mapOf("studio" to listOf(group("Una parte de la euforia", "1991", listOf("Compilation")), studio, group("Canción animal", "1990-09", id = "again"), group("Canción animal (30 años)", "2020")))
        )
        assertEquals(ReleaseFacts(1990, "Canción animal"), facts())
        val search = fake.requestedUrls.first().toHttpUrl()
        assertEquals("https://musicbrainz.org/ws/2/recording", search.toString().substringBefore('?'))
        assertEquals("recording:\"De Música Ligera\" AND artist:\"Soda Stereo\" AND status:official AND primarytype:(album OR single OR ep)", search.queryParameter("query"))
        assertEquals("100", search.queryParameter("limit"))
        val albums = fake.requestedUrls.last().toHttpUrl()
        assertEquals("/ws/2/release", albums.encodedPath)
        assertEquals(listOf("studio", "official", "album", "release-groups", "100"), listOf("recording", "status", "type", "inc", "limit").map { albums.queryParameter(it) })
        // It says who is asking, with a way to be told about a problem.
        assertEquals("Crosstune/2.3.3 (https://github.com/astrovm/crosstune)", fake.requestHeaders.first { it.first == "User-Agent" }.second)
    }

    @Test
    fun theFirstOfTwoArtistsWrittenWithASlashIsAskedFor() {
        // Issue #1474: "川村ミナ/Blue Sky Band" credits two artists; the first is searched for, and a recording of hers is the song.
        answering(listOf(recording("studio", "1990", title = "Song", credit = "川村ミナ")))
        assertEquals(1990, facts(MusicMetadata("Song", "川村ミナ/Blue Sky Band"))?.year)
        assertEquals("artist:\"川村ミナ\"", fake.requestedUrls.first().toHttpUrl().queryParameter("query")?.substringAfter(" AND ")?.substringBefore(" AND "))
    }

    @Test
    fun aSongIsAskedAboutOnceAndRemembersWhenThereWasNoAnswer() {
        answering(listOf(recording("studio", "1990")), mapOf("studio" to listOf(group("Canción animal", "1990"))))
        val file = File(folder.root, "musicbrainz.json")
        assertEquals(ReleaseFacts(1990, "Canción animal"), facts(brainz = brainz(file)))
        val asked = fake.requestedUrls.size
        // Also after the app starts again.
        assertEquals(ReleaseFacts(1990, "Canción animal"), facts(brainz = brainz(file)))
        assertEquals(asked, fake.requestedUrls.size)
        // A song it found nothing for gets none again, without asking.
        val unknown = MusicMetadata("Unknown", "Nobody")
        answering(emptyList())
        assertNull(facts(unknown, brainz(file)))
        val askedForIt = fake.requestedUrls.size
        assertNull(facts(unknown, brainz(file)))
        assertEquals(askedForIt, fake.requestedUrls.size)
    }

    @Test
    fun aYearWithoutAPlainAlbumIsGivenAloneAndTheNextRecordingFromThatYearIsLookedAt() {
        answering(
            listOf(recording("a", "1990"), recording("b", "1990-05"), recording("c", "1990-08"), recording("d", "1990-09"), recording("e", "1991")),
            mapOf(
                // Compilations, live and soundtrack albums are another's; so is one that came out years after.
                "a" to listOf(group("Hits", "1990", listOf("Compilation")), group("En vivo", "1990", listOf("Live")), group("Later", "1995")),
                "b" to listOf(group("Film", "1990", listOf("Soundtrack")), group("No date", "")),
                "c" to listOf(group("Canción animal", "1990-09")),
                "d" to listOf(group("Never asked", "1990"))
            )
        )
        assertEquals(ReleaseFacts(1990, "Canción animal"), facts())
        // The first three of that year only.
        assertEquals(listOf("a", "b", "c"), fake.requestedUrls.drop(1).map { it.toHttpUrl().queryParameter("recording") })
        answering(listOf(recording("a", "1990", title = "Other")), mapOf("a" to listOf(group("Hits", "1990", listOf("Compilation")))))
        assertEquals(ReleaseFacts(1990, null), facts(MusicMetadata("Other", "Soda Stereo"), brainz(File(folder.root, "other.json"))))
    }

    @Test
    fun anAlbumTheYearAfterCountsAndTwoAlbumsOutTheSameDayAreNone() {
        answering(listOf(recording("a", "1990")), mapOf("a" to listOf(group("Second", "1991-02"), group("Third", "1992"))))
        assertEquals(ReleaseFacts(1990, "Second"), facts())
        answering(listOf(recording("a", "1990", title = "Another")), mapOf("a" to listOf(group("First", "1990-04"), group("Other", "1990-04"), group("Second", "1990-05"))))
        assertEquals(ReleaseFacts(1990, null), facts(MusicMetadata("Another", "Soda Stereo"), brainz(File(folder.root, "tie.json"))))
        // The same album twice, as two editions of it, isn't two.
        answering(listOf(recording("a", "1990", title = "Third")), mapOf("a" to listOf(group("First", "1990-04", id = "one"), group("First", "1990-04", id = "two"))))
        assertEquals(ReleaseFacts(1990, "First"), facts(MusicMetadata("Third", "Soda Stereo"), brainz(File(folder.root, "twice.json"))))
    }

    @Test
    fun aRecordingOfAnotherSongArtistOrTakeIsNotTheSong() {
        answering(
            listOf(
                recording("other-song", "1980", title = "De música ligera (remix)"),
                recording("other-title", "1981", title = "Persiana americana"),
                recording("other-artist", "1982", credit = "Soda Stereo Tribute"),
                recording("no-date", null),
                recording("live-only", "1983", on = listOf(group("En vivo", "1983", listOf("Live")), group("En vivo 2", "1984", listOf("Live", "Compilation")))),
                recording("noted", "1992", note = "radio edit"),
                recording("studio", "1991")
            ),
            mapOf("studio" to listOf(group("Canción animal", "1991")))
        )
        assertEquals(ReleaseFacts(1991, "Canción animal"), facts())
        // Nothing left is no answer.
        answering(listOf(recording("noted", "1984", title = "Another", note = "live")))
        assertNull(facts(MusicMetadata("Another", "Soda Stereo"), brainz(File(folder.root, "none.json"))))
    }

    @Test
    fun aNotedRecordingFromBeforeTheFirstOneLeavesItUnsure() {
        // The year of one that came out in 1992 with a note, and the next in 1995 without, isn't known.
        answering(listOf(recording("explicit", "1992", note = "explicit"), recording("plain", "1995")), mapOf("plain" to listOf(group("Canción animal", "1995"))))
        assertNull(facts())
        // The same year, or after, isn't a doubt.
        answering(listOf(recording("explicit", "1995", note = "explicit"), recording("plain", "1995")), mapOf("plain" to listOf(group("Canción animal", "1995"))))
        assertEquals(ReleaseFacts(1995, "Canción animal"), facts(brainz = brainz(File(folder.root, "same.json"))))
    }

    @Test
    fun theSongMayBeCreditedWithGuestsOrBySomeOtherNameOfItsArtist() {
        answering(
            listOf(recording("a", "2019", title = "真夜中のドア 〜stay with me〜", credit = "松原みき", aliases = listOf("Miki Matsubara")), recording("b", "2018", credit = "Daft Punk feat. Pharrell Williams")),
            mapOf("a" to listOf(group("Pocket Park", "2019")))
        )
        assertEquals(ReleaseFacts(2019, "Pocket Park"), facts(MusicMetadata("真夜中のドア〜stay with me", "Miki Matsubara")))
        assertEquals(ReleaseFacts(2018, null), facts(MusicMetadata("De Música Ligera", "Pharrell Williams"), brainz(File(folder.root, "guest.json"))))
    }

    @Test
    fun anOtherNameWrittenWideIsReadAsTheCreditIs() {
        answering(listOf(recording("a", "1979", credit = "松原みき", aliases = listOf("Ｍｉｋｉ Ｍａｔｓｕｂａｒａ"))), mapOf("a" to listOf(group("Pocket Park", "1980"))))
        assertEquals(ReleaseFacts(1979, "Pocket Park"), facts(MusicMetadata("De música ligera", "Ｍｉｋｉ Ｍａｔｓｕｂａｒａ")))
        assertEquals(ReleaseFacts(1979, "Pocket Park"), facts(MusicMetadata("De música ligera", "Miki Matsubara")))
    }

    @Test
    fun aCreditWithoutItsArtistsEntryCountsByTheNameItsCreditedAs() {
        val bare = recording("bare", "1990").put("artist-credit", JSONArray().put(JSONObject().put("name", "Soda Stereo").put("joinphrase", "")))
        answering(listOf(bare), mapOf("bare" to listOf(group("Canción animal", "1990"))))
        assertEquals(ReleaseFacts(1990, "Canción animal"), facts())
    }

    @Test
    fun theQuestionNamesTheFirstArtistAndNotTheEditionOrQuotes() {
        answering(listOf(recording("studio", "1990", title = "Song \"One\"", credit = "A")))
        facts(MusicMetadata("Song \"One\" - Remastered 2012", "A \\ B & C feat. D"))
        assertEquals("recording:\"Song One\" AND artist:\"A  B\" AND status:official AND primarytype:(album OR single OR ep)", fake.requestedUrls.single().toHttpUrl().queryParameter("query"))
    }

    @Test
    fun withoutAnArtistOrATitleNothingIsAsked() {
        assertNull(facts(MusicMetadata("Song", " ")))
        assertNull(facts(MusicMetadata(" ", "Band")))
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun whenMusicBrainzCantAnswerThereIsNoAnswerAndItIsAskedAgainNextTime() {
        val brainz = brainz()
        listOf<(Request) -> Response>(
            { FakeSpotify.html(it, "", code = 503) },
            { FakeSpotify.html(it, "<html>busy</html>") },
            { FakeSpotify.html(it, "[]") },
            { throw IOException("offline") }
        ).forEach { failing ->
            fake.handler = failing
            assertNull(facts(brainz = brainz))
        }
        // A search that works but whose albums don't, is the same.
        fake.handler = { request -> if (request.url.encodedPath.endsWith("recording")) FakeSpotify.html(request, JSONObject().put("recordings", JSONArray().put(recording("studio", "1990"))).toString()) else FakeSpotify.html(request, "", code = 503) }
        assertNull(facts(brainz = brainz))
        answering(listOf(recording("studio", "1990")), mapOf("studio" to listOf(group("Canción animal", "1990"))))
        assertEquals(ReleaseFacts(1990, "Canción animal"), facts(brainz = brainz))
    }

    /** MusicBrainz knowing artists by name, each an id to their name, and the links it keeps of each, by id. */
    private fun knowing(artists: List<Pair<String, String>>, links: Map<String, List<String>> = emptyMap()) {
        fake.handler = { request ->
            val body = if (request.url.encodedPath == "/ws/2/artist") {
                JSONObject().put("artists", JSONArray(artists.map { (id, name) -> JSONObject().put("id", id).put("name", name) }))
            } else {
                JSONObject().put("relations", JSONArray(links[request.url.pathSegments.last()].orEmpty().map { JSONObject().put("url", JSONObject().put("resource", it)) }))
            }
            FakeSpotify.html(request, body.toString())
        }
    }

    private val ashanti = MusicMetadata(
        "We Wish You A Merry Christmas", "Ashanti", url = "https://www.deezer.com/track/1121639",
        lengthMs = 95_000, album = "Ashanti's Christmas", isrc = "USDJ20301176", explicit = false
    )
    private val spotifyAlbum = "2cCgsczHC4dG2TSSPSxzL5"
    private val spotifySong = "40Csl9mJYjxBlu4pl2CHTG"
    private val christmasRecording = "d91c4c18-6c3d-4a43-80bc-f32599db4a9f"

    private fun albumSearch(code: String = "USDJ20301176", id: String = christmasRecording) =
        JSONObject().put("id", id).put("isrcs", JSONArray().put(code)).put("title", ashanti.title)
            .put("artist-credit", JSONArray().put(JSONObject().put("name", ashanti.artist)))
            .put("length", 95_827)

    private fun edition(album: String = "Ashanti’s Christmas", id: String = spotifyAlbum, status: String = "Official") =
        JSONObject().put("title", album).put("status", status).put(
            "relations", JSONArray().put(JSONObject().put("url", JSONObject().put("resource", "https://open.spotify.com/album/$id")))
        )

    private fun albumTrack(credit: String = ashanti.artist, title: String = ashanti.title, seconds: Int = 96, explicit: Boolean = false) =
        FakeSpotify.artistPage(credit, Triple(title, spotifySong, seconds))
            .replace("\"duration\"", "\"isExplicit\":$explicit,\"duration\"")

    private fun spotifyAlbumLookup(
        recordings: List<JSONObject> = listOf(albumSearch()), releases: List<JSONObject> = listOf(edition()),
        songs: String = albumTrack(), requests: MutableList<String> = mutableListOf()
    ): ExactMatcher {
        fake.handler = { request ->
            val url = request.url
            requests.add(url.encodedPath)
            val reply = when (url.host) {
                "labs.api.listenbrainz.org" -> """[{"spotify_track_ids":[]}]"""
                "api.deezer.com" -> """{"error":{"code":800}}"""
                "musicbrainz.org" -> when (url.pathSegments.last()) {
                    "recording" -> {
                        assertTrue(url.queryParameter("query").orEmpty().contains(ashanti.title))
                        assertTrue(url.queryParameter("query").orEmpty().contains(ashanti.artist))
                        assertFalse(url.toString().contains("USDJ20301176"))
                        JSONObject().put("recordings", JSONArray(recordings)).toString()
                    }
                    "release" -> {
                        assertEquals(christmasRecording, url.queryParameter("recording"))
                        assertEquals("url-rels", url.queryParameter("inc"))
                        JSONObject().put("releases", JSONArray(releases)).toString()
                    }
                    else -> error("Unexpected request $url")
                }
                "open.spotify.com" -> {
                    assertEquals("/embed/album/$spotifyAlbum", url.encodedPath)
                    songs
                }
                else -> error("Unexpected request $url")
            }
            FakeSpotify.html(request, reply)
        }
        return ExactMatcher(fake.client(), "AR", missingForMs = 1_800_000L, spotifyAlbum = brainz()::spotifyAlbum)
    }

    @Test
    fun spotifyCanFindAnOlderSongOnItsOwnAlbumWithoutSendingTheRecordingCode() = ask {
        val requests = mutableListOf<String>()
        val matcher = spotifyAlbumLookup(
            recordings = listOf(albumSearch("other"), albumSearch(), albumSearch()),
            releases = listOf(edition("Hits for Kids"), edition(), edition()), requests = requests
        )
        assertEquals("https://open.spotify.com/track/$spotifySong", matcher.findForList(MusicService.SPOTIFY, ashanti))
        assertEquals(1, requests.count { it.endsWith("/recording") })
        assertEquals(1, requests.count { it.endsWith("/release") })
        assertEquals(1, requests.count { it.startsWith("/embed/album/") })
    }

    @Test
    fun spotifyCanFindTheAlbumByItsSignEvenWhenTheEditionsHaveTheSameName() = ask {
        for (suffix in listOf("", " (Deluxe)")) {
            val song = ashanti.copy(album = "÷$suffix")
            val releases = listOf(edition("+$suffix", id = "1cCgsczHC4dG2TSSPSxzL5"), edition("÷$suffix"))
            val matcher = spotifyAlbumLookup(releases = releases)
            assertEquals(song.album, "https://open.spotify.com/track/$spotifySong", matcher.findForList(MusicService.SPOTIFY, song))
            assertNull(spotifyAlbumLookup(releases = releases.take(1)).findForList(MusicService.SPOTIFY, song))
        }
    }

    @Test
    fun missingSpotifyMetadataDoesNotHoldBackARecordingOnceItIsNamed() = ask {
        for (early in listOf(ashanti.copy(isrc = null), ashanti.copy(album = null), ashanti.copy(explicit = true))) {
            val matcher = spotifyAlbumLookup()
            assertNull(matcher.findForList(MusicService.SPOTIFY, early))
            assertEquals("https://open.spotify.com/track/$spotifySong", matcher.findForList(MusicService.SPOTIFY, ashanti))
        }
    }

    @Test
    fun anAlbumIsNotGuessedFromAnUnrelatedRecordingOrAnAmbiguousRelease() = ask {
        val other = "3f553abe-a205-4560-9cb5-3631b495bd72"
        for (rows in listOf(
            listOf(albumSearch("wrong")), listOf(albumSearch().put("id", "")), listOf(albumSearch(), albumSearch(id = other)),
            listOf(albumSearch().put("title", "Other")), listOf(albumSearch().put("artist-credit", JSONArray()))
        )) {
            val requests = mutableListOf<String>()
            assertNull(spotifyAlbumLookup(recordings = rows, requests = requests).findForList(MusicService.SPOTIFY, ashanti))
            assertFalse(requests.any { it.endsWith("/release") })
        }
        for (rows in listOf(
            listOf(edition("Hits for Kids")), listOf(edition(status = "Bootleg")), listOf(edition(id = "bad")),
            listOf(edition(), edition(id = "50o3Wm98DQENFLiiX3zd5B")),
            listOf(edition().put("relations", JSONArray().put(JSONObject()))),
            listOf(edition().put("relations", JSONArray().put(JSONObject().put("url", JSONObject().put("resource", "https://www.deezer.com/album/123"))))),
            listOf(edition().put("relations", JSONArray().put(JSONObject().put("url", JSONObject().put("resource", "https://open.spotify.com/track/$spotifySong")))))
        )) {
            val requests = mutableListOf<String>()
            assertNull(spotifyAlbumLookup(releases = rows, requests = requests).findForList(MusicService.SPOTIFY, ashanti))
            assertFalse(requests.any { it.startsWith("/embed/album/") })
        }
        for (item in listOf(ashanti.copy(isrc = null), ashanti.copy(album = null), ashanti.copy(lengthMs = null))) {
            val requests = mutableListOf<String>()
            assertNull(spotifyAlbumLookup(requests = requests).findForList(MusicService.SPOTIFY, item))
            assertFalse(requests.any { it.endsWith("/recording") })
        }
    }

    @Test
    fun theSpotifyAlbumMustNameTheSameArtistAndSongAtTheRightLengthAndEdition() = ask {
        for (songs in listOf(
            albumTrack(credit = "Ashanti's Band"), albumTrack(title = "We Wish You A Merry Christmas (Live)"),
            albumTrack(seconds = 130), albumTrack(explicit = true), albumTrack().replace(spotifySong, "bad"),
            FakeSpotify.artistPage(ashanti.artist, Triple(ashanti.title, spotifySong, 95), Triple(ashanti.title, "4UjYZS6Jbt3lee27qmiNOu", 96))
                .replace("\"duration\"", "\"isExplicit\":false,\"duration\"")
        )) assertNull(spotifyAlbumLookup(songs = songs).findForList(MusicService.SPOTIFY, ashanti))
        assertEquals(ExactMatcher.Match.Failed, spotifyAlbumLookup(songs = "Busy").lookFor(MusicService.SPOTIFY, ashanti))
    }

    @Test
    fun aCopyOnTheSpotifyAlbumWithoutItsOwnLinkIsNotAnotherCopy() = ask {
        val noLink = "NoLink"
        fun songs(vararg ids: String) = FakeSpotify.artistPage(ashanti.artist, *ids.map { Triple(ashanti.title, it, 96) }.toTypedArray())
            .replace("\"uri\":\"spotify:track:$noLink\",", "").replace("\"duration\"", "\"isExplicit\":false,\"duration\"")
        assertEquals("https://open.spotify.com/track/$spotifySong", spotifyAlbumLookup(songs = songs(noLink, spotifySong)).findForList(MusicService.SPOTIFY, ashanti))
        assertNull(spotifyAlbumLookup(songs = songs(noLink)).findForList(MusicService.SPOTIFY, ashanti))
    }

    @Test
    fun aSpotifyAlbumIsLookedUpOnlyWithACodeAnAlbumALengthAndAnArtist() = ask {
        fake.handler = { request -> error("Unexpected request ${request.url}") }
        for (song in listOf(
            ashanti.copy(isrc = " "), ashanti.copy(album = " "), ashanti.copy(lengthMs = 0), ashanti.copy(lengthMs = -95_000), ashanti.copy(artist = " ")
        )) assertNull(song.toString(), brainz().spotifyAlbum(song))
    }

    private fun spotifyArtist(name: String, file: File = File(folder.root, "musicbrainz.json")) = ask { brainz(file).spotifyArtist(name) }

    @Test
    fun anArtistsSpotifyIdIsFromTheLinksMusicBrainzKeepsOfTheArtistOfThatName() {
        knowing(
            listOf("tribute" to "Stella Lefty Tribute", "her" to "STELLA LEFTY"),
            mapOf("her" to listOf("https://www.instagram.com/stellalefty/", "https://open.spotify.com/artist/6hp2uD84OrQ3u3ukmTjLz2"))
        )
        assertEquals("6hp2uD84OrQ3u3ukmTjLz2", spotifyArtist("Stella Lefty"))
        assertEquals("artist:\"Stella Lefty\"", fake.requestedUrls.first().toHttpUrl().queryParameter("query"))
        assertEquals("https://musicbrainz.org/ws/2/artist/her?inc=url-rels", fake.requestedUrls.last())
        // Kept, also after the app starts again, and so is having none.
        val asked = fake.requestedUrls.size
        assertEquals("6hp2uD84OrQ3u3ukmTjLz2", spotifyArtist("Stella Lefty"))
        assertEquals(asked, fake.requestedUrls.size)
        knowing(listOf("nobody" to "Nobody"), mapOf("nobody" to listOf("https://www.instagram.com/nobody/")))
        assertNull(spotifyArtist("Nobody"))
        assertNull(spotifyArtist("Nobody"))
        assertEquals(asked + 2, fake.requestedUrls.size)
        // No artist of that name is none too.
        assertNull(spotifyArtist("Somebody Else"))
        assertEquals(asked + 3, fake.requestedUrls.size)
        // No answer isn't kept: it's asked again.
        fake.handler = { request -> FakeSpotify.html(request, "", code = 503) }
        assertThrows(IOException::class.java) { spotifyArtist("Later") }
        // Nor is an answer that isn't MusicBrainz's, as a captive Wi-Fi page.
        fake.handler = { request -> FakeSpotify.html(request, "<html>Sign in</html>") }
        assertThrows(JSONException::class.java) { spotifyArtist("Later") }
        knowing(listOf("later" to "Later"), mapOf("later" to listOf("https://open.spotify.com/artist/1LaterAAAAAAAAAAAAAAAA")))
        assertEquals("1LaterAAAAAAAAAAAAAAAA", spotifyArtist("Later"))
    }

    @Test
    fun aSpotifyListDoesNotAskMusicBrainzAgainAfterARateLimit() = ask {
        var calls = 0
        fake.handler = { request ->
            if (request.url.host == "labs.api.listenbrainz.org") FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
            else {
                calls++
                FakeSpotify.html(request, "", code = 429)
            }
        }
        val matcher = ExactMatcher(fake.client(), "AR", spotifyArtist = brainz()::spotifyArtist)
        assertNull(matcher.findForList(MusicService.SPOTIFY, song))
        assertEquals(1, calls)
    }

    @Test
    fun aBusySpotifyArtistLookupDoesNotHideTheSongOnRetry() = ask {
        knowing(listOf("her" to "Stella Lefty"), mapOf("her" to listOf("https://open.spotify.com/artist/6hp2uD84OrQ3u3ukmTjLz2")))
        val answer = fake.handler
        var busy = true
        var calls = 0
        fake.handler = { request ->
            when (request.url.host) {
                "labs.api.listenbrainz.org" -> FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
                "open.spotify.com" -> FakeSpotify.html(request, FakeSpotify.artistPage("Stella Lefty", Triple("Boston", "2QihEF7BIfPCJjkB0c4Rrv", 170)))
                else -> {
                    calls++
                    if (busy) FakeSpotify.html(request, "", code = 503) else answer(request)
                }
            }
        }
        val brainz = brainz()
        val matcher = ExactMatcher(fake.client(), "AR", spotifyArtist = brainz::spotifyArtist, missingForMs = 1_800_000L)
        val boston = MusicMetadata("Boston", "Stella Lefty", lengthMs = 170_000)
        assertEquals(ExactMatcher.Match.Failed, matcher.lookFor(MusicService.SPOTIFY, boston))
        assertEquals(4, calls)
        busy = false
        assertEquals("https://open.spotify.com/track/2QihEF7BIfPCJjkB0c4Rrv", matcher.find(MusicService.SPOTIFY, boston))
        assertEquals(6, calls)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun requestsKeepToTheOneASecondMusicBrainzAllowsAlsoFromAnotherOfItsUsers() = runTest {
        knowing(listOf("her" to "Stella Lefty"))
        val times = mutableListOf<Long>()
        val answer = fake.handler
        fake.handler = { request ->
            times += testScheduler.currentTime
            answer(request)
        }
        // One turn, as the app's own lookups and its queue's share, timed by the test's clock.
        val turn = MusicBrainz.Turn(testScheduler.timeSource)
        brainz(gapMs = 1_100L, turn = turn).spotifyArtist("Stella Lefty")
        brainz(File(folder.root, "queue.json"), gapMs = 1_100L, turn = turn).spotifyArtist("Stella Lefty")
        assertEquals(listOf(0L, 1_100L, 2_200L, 3_300L), times)
    }

    @Test
    fun anotherAppTakesItsOwnTurnsAtMusicBrainz() {
        assertSame(MainActivity.musicBrainzTurn(app), MainActivity.musicBrainzTurn(app))
        assertNotSame(MainActivity.musicBrainzTurn(app), MainActivity.musicBrainzTurn(anotherApp()))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun anAskTheLastAppLeftUnderWayHoldsNoneOfTheNextAppsUp() = runTest {
        knowing(emptyList())
        var asked = 0
        val answer = fake.handler
        fake.handler = { request -> asked++; answer(request) }
        // The last app has just asked, and its next ask never ended, as a test's left when its main looper is let go.
        val left = MainActivity.musicBrainzTurn(app)
        left.waitFor(MusicBrainz.ASK_GAP_MS.milliseconds)
        left.asking.lock()
        val next = brainz(gapMs = MusicBrainz.ASK_GAP_MS, turn = MainActivity.musicBrainzTurn(anotherApp()))
        assertNull(next.spotifyArtist("Stella Lefty"))
        assertEquals(1, asked)
        // Asked at once, with no wait for the gap after the last app's ask.
        assertEquals(0, testScheduler.currentTime)
    }

    /** MusicBrainz answering its URL lookup with [urls] and its recording search with [recordings]. */
    private fun linking(urls: () -> Response?, recordings: () -> Response? = { null }) {
        fake.handler = { request ->
            val answer = if (request.url.encodedPath == "/ws/2/url") urls() else recordings()
            answer ?: FakeSpotify.html(request, tidalFixture(if (request.url.encodedPath == "/ws/2/url") "musicbrainz-url-spotify-love" else "musicbrainz-recordings-isrc-love"))
        }
    }

    private fun answer(body: String, code: Int = 200) = FakeSpotify.html(Request.Builder().url("https://musicbrainz.org/ws/2/").build(), body, code = code)

    /** The codes for the artist page [url] of an artist called [name]. */
    private fun linkedIsrcs(url: String, brainz: MusicBrainz = brainz(), name: String = "Love") =
        runBlocking { brainz.linkedArtistIsrcs(requireNotNull(MusicLinks.linkFor(url))) { SongNames.normalize(it) == SongNames.normalize(name) } }

    private val love = "https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"

    @Test
    fun anArtistsPageElsewhereGivesTheCodesOfTheOneArtistMusicBrainzLinksItTo() {
        // What MusicBrainz answered on 2026-12-06 for Spotify's page of Love, Arthur Lee's band, and the band's recordings with a code.
        linking({ null })
        val isrcs = listOf("USEE10180966", "USEE10180954", "USEE10180962", "USEE10609238", "USRH10802825")
        assertEquals(isrcs, linkedIsrcs(love))
        val (lookup, search) = fake.requestedUrls.map { it.toHttpUrl() }
        assertEquals(listOf(love), lookup.queryParameterValues("resource"))
        assertEquals("artist-rels", lookup.queryParameter("inc"))
        assertEquals("arid:34ec9a8d-c65b-48fd-bcdd-aad2f72fdb47 AND isrc:*", search.queryParameter("query"))
        assertEquals("10", search.queryParameter("limit"))
        assertEquals(
            listOf("Crosstune/2.3.3 (https://github.com/astrovm/crosstune)"),
            fake.requestHeaders.filter { it.first == "User-Agent" }.map { it.second }.distinct()
        )
        // Kept, also after the app starts again, and checked against the name looked for each time.
        fake.requestedUrls.clear()
        assertEquals(isrcs, linkedIsrcs(love))
        assertEquals(emptyList<String>(), linkedIsrcs(love, name = "Lovely"))
        assertEquals(emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun aCodeMusicBrainzGivesTwiceOrBlankIsTakenOnce() {
        val credit = JSONObject(tidalFixture("musicbrainz-recordings-isrc-love")).getJSONArray("recordings").getJSONObject(0).getJSONArray("artist-credit")
        val recordings = JSONObject().put("recordings", JSONArray()
            .put(JSONObject().put("artist-credit", credit).put("isrcs", JSONArray(listOf(" USEE10180966 ", ""))))
            .put(JSONObject().put("artist-credit", credit).put("isrcs", JSONArray(listOf("USEE10180966", "USEE10180954"))))
            .put(JSONObject().put("artist-credit", credit)))
        linking({ null }, { answer(recordings.toString()) })
        assertEquals(listOf("USEE10180966", "USEE10180954"), linkedIsrcs(love))
    }

    @Test
    fun anAppleMusicArtistIsAskedUnderEachStorefrontMusicBrainzMayKeepThemUnder() {
        // What MusicBrainz answered on 2026-12-06 for Queen's Apple Music page under three storefronts: a list, of the one it keeps.
        linking({ answer(tidalFixture("musicbrainz-url-apple-queen")) }, { answer(tidalFixture("musicbrainz-recordings-isrc-queen")) })
        assertEquals(
            listOf("GBCEE8600032", "GBCEG7900005", "GBCEG0100023", "GBCEG7900016", "GBCEG0100034", "GBCEE8900004", "GBUM71106211", "GBUM71805981"),
            linkedIsrcs("https://music.apple.com/ar/artist/queen/3296287", name = "Queen")
        )
        assertEquals(
            listOf(
                "https://music.apple.com/ar/artist/3296287", "https://itunes.apple.com/ar/artist/id3296287",
                "https://music.apple.com/us/artist/3296287", "https://itunes.apple.com/us/artist/id3296287",
                "https://music.apple.com/gb/artist/3296287", "https://itunes.apple.com/gb/artist/id3296287"
            ),
            fake.requestedUrls.first().toHttpUrl().queryParameterValues("resource")
        )
        assertEquals("arid:0383dadf-2a4e-4d10-a46a-e9e041da8eb3 AND isrc:*", fake.requestedUrls.last().toHttpUrl().queryParameter("query"))
    }

    @Test
    fun onlyAnArtistsPageOnSpotifyAppleMusicOrYouTubeMusicIsAskedAbout() {
        assertEquals(
            listOf("https://music.youtube.com/channel/UCs1lMnTZ5QWnvlSGSaeod2g", "https://www.youtube.com/channel/UCs1lMnTZ5QWnvlSGSaeod2g"),
            MusicBrainz.artistPages(MusicLink(MusicService.YOUTUBE_MUSIC, ItemType.ARTIST, "UCs1lMnTZ5QWnvlSGSaeod2g", ""))
        )
        // An Apple Music link with no storefront, as none is made, is asked under the US's and the UK's.
        assertEquals(
            listOf("https://music.apple.com/us/artist/4049", "https://itunes.apple.com/us/artist/id4049", "https://music.apple.com/gb/artist/4049", "https://itunes.apple.com/gb/artist/id4049"),
            MusicBrainz.artistPages(MusicLink(MusicService.APPLE_MUSIC, ItemType.ARTIST, "4049", ""))
        )
        // Another service's page is asked nothing about.
        assertEquals(emptyList<String>(), linkedIsrcs("https://soundcloud.com/love"))
        assertEquals(emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun aPageMusicBrainzLinksToNoOneOrToTwoGivesNoCodesAndIsAskedAgainNextTime() {
        val linked = JSONObject(tidalFixture("musicbrainz-url-spotify-love"))
        val relation = linked.getJSONArray("relations").getJSONObject(0)
        val other = JSONObject(relation.toString()).put("artist", JSONObject(relation.getJSONObject("artist").toString()).put("id", "28abfefb-cceb-4605-8330-a53b6d161403"))
        val twice = JSONObject(linked.toString()).put("relations", JSONArray().put(relation).put(other))
        val unnamed = JSONObject(linked.toString()).put("relations", JSONArray().put(JSONObject(relation.toString()).put("artist", JSONObject().put("id", " "))))
        for ((what, answer) in listOf(
            "not found" to { answer(tidalFixture("musicbrainz-not-found"), code = 404) },
            "none of the pages" to { answer(tidalFixture("musicbrainz-url-none")) },
            "two artists" to { answer(twice.toString()) },
            "no artist's id" to { answer(unnamed.toString()) },
        )) {
            linking(answer)
            val brainz = brainz(File(folder.root, "$what.json"))
            fake.requestedUrls.clear()
            assertEquals(what, emptyList<String>(), linkedIsrcs(love, brainz))
            assertEquals(what, 1, fake.requestedUrls.size)
            // Not kept: the matcher keeps its own miss for a while, and MusicBrainz may link the page after that.
            assertEquals(what, emptyList<String>(), linkedIsrcs(love, brainz))
            assertEquals(what, 2, fake.requestedUrls.size)
        }
    }

    @Test
    fun onlyALinkThatIsTheArtistsOwnPageNamesThem() {
        val linked = JSONObject(tidalFixture("musicbrainz-url-spotify-love"))
        val relation = linked.getJSONArray("relations").getJSONObject(0)
        fun with(change: (JSONObject) -> Unit) =
            JSONObject(linked.toString()).put("relations", JSONArray().put(JSONObject(relation.toString()).also(change))).toString()
        for ((what, answer) in listOf(
            "a page of another kind" to with { it.put("type", "fanpage") },
            "a page no longer theirs" to with { it.put("ended", true) },
            "an artist of another name" to with { it.put("artist", JSONObject(relation.getJSONObject("artist").toString()).put("name", "Lovely")) },
        )) {
            linking({ answer(answer) })
            assertEquals(what, emptyList<String>(), linkedIsrcs(love, brainz(File(folder.root, "$what.json"))))
        }
        // The kinds MusicBrainz keeps artists' own pages on Spotify, Apple Music, iTunes, YouTube and YouTube Music under, as on 2026-12-06.
        for (type in listOf("free streaming", "streaming", "purchase for download", "youtube", "youtube music")) {
            linking({ answer(with { it.put("type", type) }) })
            assertEquals(type, "USEE10180966", linkedIsrcs(love, brainz(File(folder.root, "$type.json")))?.first())
        }
    }

    @Test
    fun onlyRecordingsOfTheArtistAloneGiveCodes() {
        val recordings = JSONObject(tidalFixture("musicbrainz-recordings-isrc-love")).getJSONArray("recordings").objects()
        val arthur = JSONObject().put("name", "Arthur Lee").put("artist", JSONObject().put("id", "8b33b5a6-d4ab-4a5f-8c2a-e0bd5e0e2fb3").put("name", "Arthur Lee"))
        // The band with Arthur Lee, then Arthur Lee alone.
        recordings[0].put("artist-credit", JSONArray(recordings[0].getJSONArray("artist-credit").objects() + arthur))
        recordings[1].put("artist-credit", JSONArray().put(arthur))
        linking({ null }, { answer(JSONObject().put("recordings", JSONArray(recordings)).toString()) })
        assertEquals(listOf("USEE10180962", "USEE10609238", "USRH10802825"), linkedIsrcs(love))
    }

    /** The app's own MusicBrainz, at its own pace, on the test's clock. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.atItsPace() = MusicBrainz(
        fake.client(), "2.3.3", LookupCache(File(folder.root, "musicbrainz.json"), Dispatchers.Unconfined), MusicBrainz.Turn(testScheduler.timeSource),
        Dispatchers.Unconfined, againAfterMs = MusicBrainz.AGAIN_AFTER_MS
    )

    /** A busy MusicBrainz, asking to be left alone for [retryAfter]. */
    private fun busy(retryAfter: String) = answer(tidalFixture("musicbrainz-busy"), code = 503).newBuilder().header("Retry-After", retryAfter).build()

    /** When, on the test's clock, each request goes from now on. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.timed(): List<Long> {
        val times = mutableListOf<Long>()
        val answer = fake.handler
        fake.handler = { request -> times += testScheduler.currentTime; answer(request) }
        return times
    }

    private suspend fun MusicBrainz.loveIsrcs() = linkedArtistIsrcs(requireNotNull(MusicLinks.linkFor(love))) { SongNames.normalize(it) == "love" }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aBusyMusicBrainzIsAskedAgainAfterWaitsThatGrow() = runTest {
        // Busy twice for Love's page, asking for a second each time, as it did one lookup in three.
        var busyFor = 2
        linking({ if (busyFor-- > 0) busy("1") else null })
        val times = timed()
        assertEquals("USEE10180966", atItsPace().loveIsrcs()?.first())
        // Asked again after 1.1 s, then 2.2 s, longer than the second it asks for; then the recordings, at the usual gap.
        assertEquals(listOf(0L, 1_100L, 3_300L, 4_400L), times)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aMusicBrainzBusyFourTimesInARowIsNoAnswerAndTheNextAskStillKeepsThePace() = runTest {
        // Asking for a second each time, and for 3 s the last time.
        val asks = mutableListOf("1", "1", "1", "3")
        linking({ busy(asks.removeAt(0)) })
        val times = timed()
        val brainz = atItsPace()
        assertNull(brainz.loveIsrcs())
        // Asked three more times, the last after 4.4 s, and then left alone for as long as it asks, as no wait is left to grow.
        assertEquals(listOf(0L, 1_100L, 3_300L, 7_700L), times)
        linking({ null })
        val next = timed()
        assertEquals("USEE10180966", brainz.loveIsrcs()?.first())
        assertEquals(listOf(10_700L, 11_800L), next)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aBusyMusicBrainzAskingForLongerThanTheGrowingWaitIsLeftAloneThatLong() = runTest {
        // Three seconds the first time, longer than the 1.1 s; a second the next, shorter than the 2.2 s.
        val asks = mutableListOf("3", "1")
        linking({ asks.removeFirstOrNull()?.let(::busy) })
        val times = timed()
        assertEquals("USEE10180966", atItsPace().loveIsrcs()?.first())
        assertEquals(listOf(0L, 3_000L, 5_200L, 6_300L), times)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLookupGivenUpOnWhileItWaitsToAskABusyMusicBrainzAgainAsksNoMore() = runTest {
        linking({ busy("1") })
        val times = timed()
        val turn = MusicBrainz.Turn(testScheduler.timeSource)
        val brainz = MusicBrainz(
            fake.client(), "2.3.3", LookupCache(File(folder.root, "musicbrainz.json"), Dispatchers.Unconfined), turn,
            Dispatchers.Unconfined, againAfterMs = MusicBrainz.AGAIN_AFTER_MS
        )
        val start = testScheduler.timeSource.markNow()
        // The caller's own time runs out 2 s in, during the 2.2 s wait after the second ask.
        val lookup = async { withTimeoutOrNull(2_000) { brainz.loveIsrcs() } }
        // Each busy answer comes back on OkHttp's own thread, so the test's clock is moved on by hand, once the turn
        // says when the next ask may go, and not by runTest while the answer is on its way.
        fun answeredUntil(ms: Long) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (turn.next?.minus(start) != ms.milliseconds) {
                assertTrue("next ask at ${turn.next?.minus(start)}, not at $ms ms", System.nanoTime() < deadline)
                testScheduler.runCurrent()
                Thread.sleep(1)
            }
        }
        answeredUntil(1_100)
        testScheduler.advanceTimeBy(1_100)
        testScheduler.runCurrent()
        answeredUntil(3_300)
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertNull(lookup.await())
        assertEquals(listOf(0L, 1_100L), times)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLookupGivenUpOnWhileItWaitsInLineHoldsNoWait() = runTest {
        // MusicBrainz busy for an hour: the first lookup is told to come back then, and a second waits in line behind it.
        linking({ busy("3600") })
        val times = timed()
        val turn = MusicBrainz.Turn(testScheduler.timeSource)
        // Its answers read on the test's scheduler, so once the turn says to wait the hour, what follows runs at once.
        val brainz = MusicBrainz(
            fake.client(), "2.3.3", LookupCache(File(folder.root, "musicbrainz.json"), Dispatchers.Unconfined), turn,
            StandardTestDispatcher(testScheduler), againAfterMs = MusicBrainz.AGAIN_AFTER_MS
        )
        val start = testScheduler.timeSource.markNow()
        val asking = async { brainz.loveIsrcs() }
        val waiting = async { brainz.loveIsrcs() }
        // The busy answer comes back on OkHttp's own thread, and is read once the test runs it.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (turn.next?.minus(start) != 3_600.seconds) {
            assertTrue("next ask at ${turn.next?.minus(start)}", System.nanoTime() < deadline)
            testScheduler.runCurrent()
            Thread.sleep(1)
        }
        // The first now waits out its hour, and the second waits in line.
        testScheduler.runCurrent()
        // Both given up on: the second in line, the first during its hour.
        waiting.cancel()
        asking.cancel()
        testScheduler.runCurrent()
        assertFalse(turn.asking.isLocked)
        // Nothing is left waiting: however long the clock may go on, there's nothing to run.
        testScheduler.advanceUntilIdle()
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(listOf(0L), times)
    }

    @Test
    fun aBusyMusicBrainzIsLeftAloneForAsLongAsItAsks() {
        val times = mutableListOf<Long>()
        knowing(listOf("her" to "Stella Lefty"))
        val answer = fake.handler
        fake.handler = { request ->
            times += System.nanoTime()
            if (times.size == 1) FakeSpotify.html(request, tidalFixture("musicbrainz-busy"), code = 503).newBuilder().header("Retry-After", "1").build() else answer(request)
        }
        val brainz = brainz()
        assertNull(runBlocking { brainz.spotifyArtist("Stella Lefty") })
        assertNull(runBlocking { brainz.spotifyArtist("Stella Lefty") })
        assertTrue("${(times[1] - times[0]) / 1_000_000} ms between them", times[1] - times[0] >= 1_000_000_000)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aBusyMusicBrainzThatDoesntSayForHowLongIsLeftAloneAWhileByAClockThatOnlyGoesOn() = runTest {
        knowing(listOf("her" to "Stella Lefty"))
        val times = mutableListOf<Long>()
        val answer = fake.handler
        fake.handler = { request ->
            times += testScheduler.currentTime
            if (times.size == 1) FakeSpotify.html(request, tidalFixture("musicbrainz-busy"), code = 503) else answer(request)
        }
        // Timed by the test's own clock, which only goes on, as the phone's monotonic one does, so the wall clock isn't read.
        val brainz = brainz(gapMs = MusicBrainz.ASK_GAP_MS, turn = MusicBrainz.Turn(testScheduler.timeSource), busyWaitMs = MusicBrainz.BUSY_WAIT_MS)
        assertNull(brainz.spotifyArtist("Stella Lefty"))
        assertNull(brainz.spotifyArtist("Stella Lefty"))
        assertEquals(listOf(0L, MusicBrainz.BUSY_WAIT_MS, MusicBrainz.BUSY_WAIT_MS + MusicBrainz.ASK_GAP_MS), times)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aBusyMusicBrainzThatAsksForNoWaitIsAskedAgainAtTheUsualGap() = runTest {
        knowing(listOf("her" to "Stella Lefty"))
        val times = mutableListOf<Long>()
        val answer = fake.handler
        fake.handler = { request ->
            times += testScheduler.currentTime
            if (times.size == 1) FakeSpotify.html(request, tidalFixture("musicbrainz-busy"), code = 503).newBuilder().header("Retry-After", "0").build() else answer(request)
        }
        val brainz = brainz(gapMs = MusicBrainz.ASK_GAP_MS, turn = MusicBrainz.Turn(testScheduler.timeSource), busyWaitMs = MusicBrainz.BUSY_WAIT_MS)
        assertNull(brainz.spotifyArtist("Stella Lefty"))
        assertNull(brainz.spotifyArtist("Stella Lefty"))
        // "Retry-After: 0" is a wait MusicBrainz names, not a missing one, so the 2 s for a busy MusicBrainz that names none don't apply.
        assertEquals(listOf(0L, MusicBrainz.ASK_GAP_MS), times.take(2))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aBusyMusicBrainzThatNamesWhenToComeBackIsLeftAloneUntilThen() = runTest {
        knowing(listOf("her" to "Stella Lefty"))
        for ((retryAfter, wait) in listOf(
            "Wed, 21 Oct 2030 07:28:03 GMT" to 3_000L,
            "Wed, 21 Oct 2030 07:27:00 GMT" to MusicBrainz.ASK_GAP_MS,
            // Half a minute after a phone clock two hours behind: a minute at most, as a date hangs on the phone's clock.
            "Wed, 21 Oct 2030 09:28:30 GMT" to MusicBrainz.MAX_DATE_WAIT_MS,
            // Seconds don't: an hour is an hour, and two are held to one.
            "3600" to 3_600_000L,
            "7200" to MusicBrainz.MAX_SECONDS_WAIT_MS,
            // As are more seconds than a number on the phone can hold, on either side of the most it can.
            "9223372036854775807" to MusicBrainz.MAX_SECONDS_WAIT_MS,
            "9223372036854775808" to MusicBrainz.MAX_SECONDS_WAIT_MS,
            "999999999999999999999999" to MusicBrainz.MAX_SECONDS_WAIT_MS,
        )) {
            // A time to come back at is waited for, up to a minute for a date or an hour for seconds; one gone by is no wait, only the usual gap, not the 2 s for none named.
            assertEquals(retryAfter, wait, askedAgainAfter(retryAfter))
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aRetryAfterThatsNeitherSecondsNorADateIsReadAsNotSaid() = runTest {
        knowing(listOf("her" to "Stella Lefty"))
        // Only digits are seconds, and only an HTTP date is a date: anything else gets the 2 s for none named, as in the extension.
        // "1/2" and "1:00" hold the characters just before "0" and just after "9".
        for (retryAfter in listOf("-1", "1.5", "", "+5", "2030-10-21", "1/2", "1:00")) {
            assertEquals(retryAfter, MusicBrainz.BUSY_WAIT_MS, askedAgainAfter(retryAfter))
        }
        assertEquals(3_000L, askedAgainAfter("Wed, 21 Oct 2030 07:28:03 GMT"))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aDateToComeBackAtIsReadOnlyInHttpsThreeFormsStrictlyAsInTheExtension() = runTest {
        knowing(listOf("her" to "Stella Lefty"))
        // At Wed, 21 Oct 2030 07:28:00 GMT: 3 s ahead is waited out, one gone by is only the usual gap, and anything that
        // isn't one of HTTP's dates gets the 2 s for none named, where OkHttp's own reading takes any time zone and more.
        val waits = listOf(
            // HTTP's three forms: IMF-fixdate, RFC 850 and asctime, whose day of the month can be one digit after a space.
            "Mon, 21 Oct 2030 07:28:03 GMT" to 3_000L,
            "Monday, 21-Oct-30 07:28:03 GMT" to 3_000L,
            "Mon Oct 21 07:28:03 2030" to 3_000L,
            "Mon Oct  1 07:28:03 2030" to MusicBrainz.ASK_GAP_MS,
            // RFC 850's two-digit year more than 50 years ahead is the century before: 2080 is ahead, 2081 is 1981.
            "Monday, 21-Oct-80 07:28:03 GMT" to MusicBrainz.MAX_DATE_WAIT_MS,
            "Monday, 21-Oct-81 07:28:03 GMT" to MusicBrainz.ASK_GAP_MS,
            // No weekday, no time, another time zone, lowercase, more after it, a two-digit year where four go, or a day,
            // hour or second that isn't one.
            "21 Oct 2030 07:28:03 GMT" to MusicBrainz.BUSY_WAIT_MS,
            "Jan 1 2030" to MusicBrainz.BUSY_WAIT_MS,
            "Mon, 21 Oct 2030 07:28:03 PST" to MusicBrainz.BUSY_WAIT_MS,
            "Mon, 21 Oct 2030 07:28:03 +0100" to MusicBrainz.BUSY_WAIT_MS,
            "mon, 21 oct 2030 07:28:03 gmt" to MusicBrainz.BUSY_WAIT_MS,
            "Mon, 21 Oct 2030 07:28:03 GMT and on" to MusicBrainz.BUSY_WAIT_MS,
            "Mon, 21 Oct 30 07:28:03 GMT" to MusicBrainz.BUSY_WAIT_MS,
            "Mon, 32 Oct 2030 07:28:03 GMT" to MusicBrainz.BUSY_WAIT_MS,
            "Fri, 29 Feb 2030 07:28:03 GMT" to MusicBrainz.BUSY_WAIT_MS,
            "Mon, 21 Oct 2030 24:00:00 GMT" to MusicBrainz.BUSY_WAIT_MS,
            "Mon, 21 Oct 2030 07:60:00 GMT" to MusicBrainz.BUSY_WAIT_MS,
            "Mon, 21 Oct 2030 07:28:60 GMT" to MusicBrainz.BUSY_WAIT_MS,
        )
        assertEquals(waits, waits.map { (retryAfter) -> retryAfter to askedAgainAfter(retryAfter) })
    }

    /**
     * How long after a busy answer saying [retryAfter] MusicBrainz is asked again, on the test's clock, with the phone's
     * time of day at Wed, 21 Oct 2030 07:28:00 GMT when it's asked first.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.askedAgainAfter(retryAfter: String): Long {
        val day = 1_918_798_080_000L
        val times = mutableListOf<Long>()
        val answer = fake.handler
        fake.handler = { request ->
            times += testScheduler.currentTime
            if (times.size == 1) FakeSpotify.html(request, tidalFixture("musicbrainz-busy"), code = 503).newBuilder().header("Retry-After", retryAfter).build() else answer(request)
        }
        try {
            val start = testScheduler.currentTime
            val brainz = brainz(
                File(folder.root, "${retryAfter.hashCode()}.json"), gapMs = MusicBrainz.ASK_GAP_MS, turn = MusicBrainz.Turn(testScheduler.timeSource),
                busyWaitMs = MusicBrainz.BUSY_WAIT_MS, wallClock = { day + testScheduler.currentTime - start }
            )
            assertNull(brainz.spotifyArtist("Stella Lefty"))
            assertNull(brainz.spotifyArtist("Stella Lefty"))
            assertEquals(retryAfter, start, times.first())
            return times[1] - start
        } finally {
            fake.handler = answer
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aDateToComeBackAtIsTakenAgainstThePhonesTimeOfDay() = runTest {
        knowing(listOf("her" to "Stella Lefty"))
        // Ten seconds from now by the phone's clock, to the second, as a date is written.
        val date = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("GMT") }.format(java.util.Date(System.currentTimeMillis() + 10_000))
        val times = mutableListOf<Long>()
        val answer = fake.handler
        fake.handler = { request ->
            times += testScheduler.currentTime
            if (times.size == 1) FakeSpotify.html(request, tidalFixture("musicbrainz-busy"), code = 503).newBuilder().header("Retry-After", date).build() else answer(request)
        }
        // The app's own MusicBrainz, with the clock it's given by default.
        val brainz = MusicBrainz(
            fake.client(), "2.3.3", LookupCache(File(folder.root, "musicbrainz.json"), Dispatchers.Unconfined), MusicBrainz.Turn(testScheduler.timeSource),
            Dispatchers.Unconfined, MusicBrainz.ASK_GAP_MS, MusicBrainz.BUSY_WAIT_MS
        )
        assertNull(brainz.spotifyArtist("Stella Lefty"))
        assertNull(brainz.spotifyArtist("Stella Lefty"))
        assertTrue("$date: ${times.take(2)}", times[1] - times[0] in 8_000L..10_000L)
    }

    @Test
    fun twoAsksAtOnceKeepToTheOneASecond() {
        knowing(listOf("her" to "Stella Lefty"))
        val times = mutableListOf<Long>()
        val answer = fake.handler
        fake.handler = { request -> synchronized(times) { times += System.nanoTime() }; answer(request) }
        val turn = MusicBrainz.Turn()
        runBlocking(Dispatchers.Default) {
            listOf("Stella Lefty", "Stella").map { name -> async { brainz(File(folder.root, "$name.json"), gapMs = 150, turn = turn).spotifyArtist(name) } }.awaitAll()
        }
        val sorted = times.sorted()
        assertTrue(sorted.zipWithNext { a, b -> (b - a) / 1_000_000 }.toString(), sorted.zipWithNext().all { (a, b) -> b - a >= 140_000_000 })
    }

    @Test
    fun whenMusicBrainzCantSayWhoAPageIsThereIsNoAnswerAndItIsAskedAgain() {
        val brainz = brainz()
        for ((what, urls, recordings) in listOf<Triple<String, () -> Response?, () -> Response?>>(
            Triple("busy", { answer(tidalFixture("musicbrainz-busy"), code = 503) }, { null }),
            Triple("offline", { throw IOException("offline") }, { null }),
            Triple("a sign-in page", { answer("<html>Sign in</html>") }, { null }),
            Triple("busy for the recordings", { null }, { answer(tidalFixture("musicbrainz-busy"), code = 503) }),
            // A 404 is "none" only for a page looked up.
            Triple("no recording search", { null }, { answer(tidalFixture("musicbrainz-not-found"), code = 404) }),
        )) {
            linking(urls, recordings)
            assertNull(what, linkedIsrcs(love, brainz))
        }
        linking({ null })
        assertEquals("USEE10180966", linkedIsrcs(love, brainz)?.first())
    }

    @Test
    fun requestsKeepToTheOneASecondMusicBrainzAllows() {
        val times = mutableListOf<Long>()
        fake.handler = { request ->
            times += System.nanoTime()
            FakeSpotify.html(request, JSONObject().put("recordings", JSONArray().put(recording("studio", "1990"))).put("releases", JSONArray()).toString())
        }
        facts(brainz = brainz(gapMs = 150))
        assertEquals(2, times.size)
        assertTrue("${(times[1] - times[0]) / 1_000_000} ms between them", times[1] - times[0] >= 140_000_000)
    }
}
