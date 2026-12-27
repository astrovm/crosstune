package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** Runs under Robolectric for the real org.json and Base64. */
@RunWith(RobolectricTestRunner::class)
class ServiceApisTest {

    private val fake = FakeSpotify()

    private fun apis(country: String = "AR") = ServiceApis(fake.client(), country, Dispatchers.Unconfined, nowSeconds = { 1_700_000_000 }, nonce = { "abc" })

    private fun url(request: Request) = request.url

    @Test
    fun tidalLooksUpByCodeWithItsWebTokenInTheCountrysCatalogue() {
        fake.handler = { request -> FakeSpotify.html(request, fixture("tidal-tracks-isrc")) }
        assertEquals(8, runBlocking { apis().tidalTracksByIsrc("GBARL9300135") }.size)
        val asked = fake.requestedUrls.single().toHttpUrl()
        assertEquals("/v1/tracks", asked.encodedPath)
        assertEquals("GBARL9300135", asked.queryParameter("isrc"))
        // All of a recording's releases, as TIDAL gives 10 unless asked.
        assertEquals("100", asked.queryParameter("limit"))
        assertEquals("AR", asked.queryParameter("countryCode"))
        assertEquals(ServiceApis.TIDAL_TOKEN, fake.requestHeaders.single { it.first == "x-tidal-token" }.second)
        // A phone with no country asks the US one.
        fake.handler = { request -> FakeSpotify.html(request, fixture("tidal-albums-upc")) }
        assertEquals(listOf(1550545L), runBlocking { apis(country = "").tidalAlbumsByUpc("724384960650") }.map { it.optLong("id") })
        val album = fake.requestedUrls.last().toHttpUrl()
        assertEquals("/v1/albums", album.encodedPath)
        assertEquals("724384960650", album.queryParameter("upc"))
        assertEquals("US", album.queryParameter("countryCode"))
    }

    /** What TIDAL really answered, trimmed, in test/resources/tidal/. */
    private fun fixture(name: String) = requireNotNull(javaClass.getResource("/tidal/$name.json")) { name }.readText()

    @Test
    fun whatAServiceLeavesBlankOrNullIsNotThere() {
        val tidalUrl = "https://tidal.com/browse/track/0"
        for (missing in listOf(" ", JSONObject.NULL)) {
            fun named(key: String) = JSONObject().put(key, missing)
            val song = JSONObject().put("title", "One").put("version", missing).put("artwork_url", missing).put("image", missing)
                .put("artist", missing).put("permalink_url", missing).put("url_slug", missing).put("uploader_url_slug", missing)
                .put("album", named("cover")).put("publisher_metadata", named("artist")).put("user", named("username"))
            assertEquals(MusicMetadata("One", "", url = tidalUrl), ServiceApis.tidalTrack(song))
            assertEquals(MusicMetadata("One", ""), ServiceApis.soundCloudTrack(song))
            assertEquals(MusicMetadata("One", "", artworkUrl = "cover"), ServiceApis.audiomackTrack(song, "", "cover"))
            // Whoever is named where another isn't is the artist, and the owner of its page.
            assertEquals("Band", ServiceApis.soundCloudTrack(song.put("user", JSONObject().put("username", "Band")))?.artist)
            song.put("artists", JSONArray(listOf(named("name"), JSONObject().put("name", "Singer")))).put("artist", named("name"))
            assertEquals("Singer", ServiceApis.tidalTrack(song)?.artist)
            assertEquals("", ServiceApis.tidalTrack(song.put("artists", JSONArray(listOf(named("name")))))?.artist)
            song.put("url_slug", "one")
            assertEquals("https://audiomack.com/band/song/one", ServiceApis.audiomackTrack(song, "band", null)?.url)
            assertNull(ServiceApis.audiomackTrack(song.put("uploader", named("url_slug")), "band", null)?.url)
            assertNull(ServiceApis.tidalTrack(named("title")))
            assertNull(ServiceApis.soundCloudTrack(named("title")))
            assertNull(ServiceApis.audiomackTrack(named("title"), "band", null))
        }
        val numbered = JSONObject().put("title", "One").put("version", 2)
        assertEquals("One (2)", ServiceApis.tidalTrack(numbered)?.title)
        // By that very name, it's a name, but no version of a song and no cover.
        val named = JSONObject().put("title", "null").put("version", "null").put("artwork_url", "null").put("image", "null")
            .put("album", JSONObject().put("cover", "null"))
        assertEquals(MusicMetadata("null", "", url = tidalUrl), ServiceApis.tidalTrack(named))
        assertEquals(MusicMetadata("null", ""), ServiceApis.soundCloudTrack(named))
        assertEquals(MusicMetadata("null", "", artworkUrl = "cover"), ServiceApis.audiomackTrack(named, "", "cover"))
    }

    @Test
    fun aTidalListsSongsComePageByPageWithVersionsAndCovers() {
        fun track(id: Int) = JSONObject().put("id", id).put("title", "Song $id").put("artists", JSONArray().put(JSONObject().put("name", "Band")))
            .put("album", JSONObject().put("cover", "aa-bb-cc"))
        fake.handler = { request ->
            val offset = checkNotNull(request.url.queryParameter("offset")) { "Expected request.url.queryParameter(\"offset\") to be non-null" }.toInt()
            check(offset == 0 || offset == 100) { "Unexpected page at $offset" }
            val items = JSONArray((offset until minOf(offset + 100, 150)).map(::track))
            FakeSpotify.html(request, JSONObject().put("items", items).put("totalNumberOfItems", 150).toString())
        }
        val tracks = runBlocking { apis().tidalTracks(ItemType.PLAYLIST, "0f-uuid") }
        assertEquals(150, tracks.size)
        assertEquals(MusicMetadata("Song 0", "Band", artworkUrl = "https://resources.tidal.com/images/aa/bb/cc/320x320.jpg", url = "https://tidal.com/browse/track/0"), tracks.first())
        assertEquals(listOf("/v1/playlists/0f-uuid/tracks", "/v1/playlists/0f-uuid/tracks"), fake.requestedUrls.map { it.toHttpUrl().encodedPath })
        // An album's, with a song in another version and one with no name, which isn't a song.
        fake.handler = { request ->
            FakeSpotify.html(request, """{"items":[{"id":7,"title":"Song","version":"Remix","artist":{"name":"Solo"}},{"id":8,"title":""}],"totalNumberOfItems":2}""")
        }
        assertEquals(listOf(MusicMetadata("Song (Remix)", "Solo", url = "https://tidal.com/browse/track/7")), runBlocking { apis().tidalTracks(ItemType.ALBUM, "42") })
        assertTrue(fake.requestedUrls.last().contains("/v1/albums/42/tracks"))
    }

    @Test
    fun aTidalListsSongKeepsWhatTellsItsRecording() {
        fun read(rest: String) = ServiceApis.tidalTrack(JSONObject("""{"id":7,"title":"Song","artist":{"name":"Band"},$rest}"""))
        val song = MusicMetadata("Song", "Band", url = "https://tidal.com/browse/track/7")
        assertEquals(
            song.copy(lengthMs = 215_000, album = "Hits (Live)", explicit = false, isrc = "GBARL9300135"),
            read(""""isrc":" GBARL9300135 ","album":{"title":"Hits (Live)"},"explicit":false,"duration":215""")
        )
        assertEquals(song, read(""""isrc":"null","album":{"title":" "},"explicit":"no","duration":0"""))
    }

    @Test
    fun aTidalPageGivesNoMoreSongsThanWereAskedOfIt() {
        fake.handler = { request ->
            val items = JSONArray((0 until 130).map { JSONObject().put("id", it).put("title", "Song $it") })
            FakeSpotify.html(request, JSONObject().put("items", items).put("totalNumberOfItems", 200).toString())
        }
        val tracks = runBlocking { apis().tidalTracks(ItemType.PLAYLIST, "0f-uuid") }
        assertEquals(200, tracks.size)
        assertEquals("Song 99", tracks.last().title)
    }

    @Test
    fun aFullTidalPageEndsAtEitherTheReportedTotalOrTheAppsLimit() {
        fun fetch(total: Int, offsets: List<Int>, nameless: Set<Int> = emptySet()): List<MusicMetadata> {
            val asked = mutableListOf<Int>()
            fake.handler = { request ->
                val offset = checkNotNull(request.url.queryParameter("offset")).toInt()
                check(offsets.getOrNull(asked.size) == offset) { "Unexpected page at $offset for $total songs" }
                asked += offset
                val rows = JSONArray((offset until offset + 100).map { id ->
                    JSONObject().put("id", id).put("title", if (id in nameless) "" else "Song $id").put("artist", JSONObject().put("name", "Band"))
                })
                FakeSpotify.html(request, JSONObject().put("items", rows).put("totalNumberOfItems", total).toString())
            }
            return runBlocking { apis().tidalTracks(ItemType.PLAYLIST, "full-pages") }.also { assertEquals(offsets, asked) }
        }

        assertEquals("Song 99", fetch(100, listOf(0)).last().title)
        val long = fetch(700, listOf(0, 100, 200, 300, 400))
        assertEquals(500, long.size)
        assertEquals("Song 499", long.last().title)
        // A song with no name isn't one, but the next page still starts after it: none comes twice.
        val gap = fetch(200, listOf(0, 100), nameless = setOf(5))
        assertEquals((0 until 200).filter { it != 5 }.map { "Song $it" }, gap.map { it.title })
        // Pages of songs with no name end too.
        assertEquals(emptyList<MusicMetadata>(), fetch(200, listOf(0, 100), nameless = (0 until 200).toSet()))
    }

    /** SoundCloud's home page, whose last script holds the key [key]. */
    private fun soundCloud(key: String = "a".repeat(32), api: (Request) -> okhttp3.Response) {
        fake.handler = { request ->
            when {
                request.url.toString() == ServiceApis.SOUNDCLOUD_URL -> FakeSpotify.html(
                    request,
                    """<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script><script crossorigin src="https://a-v2.sndcdn.com/assets/2.js"></script>"""
                )
                request.url.encodedPath == "/assets/2.js" -> FakeSpotify.html(request, """x={client_id:"$key"}""")
                request.url.host == "a-v2.sndcdn.com" -> FakeSpotify.html(request, "no key here")
                else -> api(request)
            }
        }
    }

    @Test
    fun soundCloudsKeyIsReadFromItsWebsiteOnceAndAgainWhenTurnedAway() {
        var refusals = 1
        soundCloud { request ->
            if (refusals > 0) {
                refusals--
                FakeSpotify.html(request, "", code = 401)
            } else {
                FakeSpotify.html(request, """{"collection":[{"title":"Song"}]}""")
            }
        }
        val apis = apis()
        assertEquals(1, runBlocking { apis.soundCloudSearch("tracks", "Song") }.size)
        // Turned away once, so the website was read twice; its last script first, the key then found.
        assertEquals(2, fake.requestedUrls.count { it == ServiceApis.SOUNDCLOUD_URL })
        assertTrue(fake.requestedUrls.none { it.endsWith("/1.js") })
        val search = fake.requestedUrls.last().toHttpUrl()
        assertEquals("a".repeat(32), search.queryParameter("client_id"))
        assertEquals("Song", search.queryParameter("q"))
        // Asked again, the key is kept.
        runBlocking { apis.soundCloudSearch("users", "Band") }
        assertEquals(2, fake.requestedUrls.count { it == ServiceApis.SOUNDCLOUD_URL })

        // Forbidden is turned away too.
        var forbidden = 1
        soundCloud { request ->
            if (forbidden-- > 0) FakeSpotify.html(request, "", code = 403) else FakeSpotify.html(request, """{"collection":[{"title":"Song"}]}""")
        }
        assertEquals(1, runBlocking { apis().soundCloudSearch("tracks", "Song") }.size)

        // Other refusals aren't the key's fault, and the website isn't read again for them.
        soundCloud { request -> FakeSpotify.html(request, "", code = 500) }
        fake.requestedUrls.clear()
        assertEquals(500, runCatching { runBlocking { apis().soundCloudSearch("tracks", "Song") } }.exceptionOrNull().let { (it as ServiceApis.ServiceException).code })
        assertEquals(1, fake.requestedUrls.count { it == ServiceApis.SOUNDCLOUD_URL })
        // No key to be found at all.
        fake.handler = { request -> FakeSpotify.html(request, "<html></html>") }
        assertTrue(runCatching { runBlocking { apis().soundCloudSearch("tracks", "Song") } }.exceptionOrNull() is IOException)
    }

    @Test
    fun aSoundCloudSetsSongsAreAllReadInItsOrder() {
        fun track(id: Int, artist: String? = null) = JSONObject().put("id", id).put("title", "Song $id")
            .put("user", JSONObject().put("username", "uploader"))
            .put("permalink_url", "https://soundcloud.com/uploader/song-$id")
            .apply { artist?.let { put("publisher_metadata", JSONObject().put("artist", it)) } }
        val ids = (1..60).toList()
        soundCloud { request ->
            when (request.url.encodedPath) {
                // The first two in full, the rest by number.
                "/resolve" -> FakeSpotify.html(
                    request,
                    JSONObject().put("tracks", JSONArray(ids.map { if (it <= 2) track(it, "Band").put("artwork_url", "https://i1.sndcdn.com/a-large.jpg") else JSONObject().put("id", it) })).toString()
                )
                // In any order.
                else -> FakeSpotify.html(request, JSONArray(checkNotNull(request.url.queryParameter("ids")) { "Expected request.url.queryParameter(\"ids\") to be non-null" }.split(",").map { track(it.toInt()) }.reversed()).toString())
            }
        }
        val tracks = runBlocking { apis().soundCloudTracks("https://soundcloud.com/uploader/sets/party") }
        assertEquals(ids.map { "Song $it" }, tracks.map { it.title })
        assertEquals(MusicMetadata("Song 1", "Band", artworkUrl = "https://i1.sndcdn.com/a-t500x500.jpg", url = "https://soundcloud.com/uploader/song-1"), tracks.first())
        // Credited to no one, a song is by whoever uploaded it.
        assertEquals("uploader", tracks.last().artist)
        assertEquals("uploader", ServiceApis.soundCloudTrack(track(3, " "))?.artist)
        val batches = fake.requestedUrls.filter { it.contains("/tracks?") }.map { checkNotNull(it.toHttpUrl().queryParameter("ids")) { "Expected it.toHttpUrl().queryParameter(\"ids\") to be non-null" }.split(",").size }
        assertEquals(listOf(50, 8), batches)
        assertEquals("https://soundcloud.com/uploader/sets/party", fake.requestedUrls.first { it.contains("/resolve") }.toHttpUrl().queryParameter("url"))
        // A set that isn't one has no songs; a batch that isn't a list adds none.
        soundCloud { request ->
            if (request.url.encodedPath == "/resolve") FakeSpotify.html(request, """{"tracks":[{"id":1}]}""") else FakeSpotify.html(request, "{}")
        }
        assertEquals(emptyList<MusicMetadata>(), runBlocking { apis().soundCloudTracks("https://soundcloud.com/uploader/sets/party") })
        soundCloud { request -> FakeSpotify.html(request, "[]") }
        assertEquals(emptyList<MusicMetadata>(), runBlocking { apis().soundCloudTracks("https://soundcloud.com/uploader/sets/party") })
    }

    @Test
    fun audiomackRequestsAreSignedAsItsWebsiteSignsThem() {
        val signed = apis().signed("GET", "https://api.audiomack.com/v1/search", mapOf("q" to "lose yourself", "show" to "songs", "limit" to "10")).toMap()
        // The same signature any OAuth 1.0 library gives for these fields.
        assertEquals("dfreO/7OGDNPsk6qznX8JJ1+4P0=", signed["oauth_signature"])
        assertEquals(ServiceApis.AUDIOMACK_KEY, signed["oauth_consumer_key"])
        assertEquals("1700000000", signed["oauth_timestamp"])
        // Unfixed, each is signed at the time, in seconds, with a new one-off string.
        val before = System.currentTimeMillis() / 1000
        val real = ServiceApis(fake.client(), "AR", Dispatchers.Unconfined)
        val now = real.signed("GET", "https://api.audiomack.com/v1/search", emptyMap()).toMap()
        assertTrue(checkNotNull(now["oauth_timestamp"]).toLong() in before..System.currentTimeMillis() / 1000)
        assertTrue(checkNotNull(now["oauth_nonce"]).matches(Regex("[0-9a-f]{32}")))
        assertTrue(now["oauth_nonce"] != real.signed("GET", "https://api.audiomack.com/v1/search", emptyMap()).toMap()["oauth_nonce"])

        fake.handler = { request -> FakeSpotify.html(request, """{"results":[{"title":"Song"}]}""") }
        assertEquals(1, runBlocking { apis().audiomackSearch("songs", "Song") }.size)
        val asked = fake.requestedUrls.single().toHttpUrl()
        assertEquals("songs", asked.queryParameter("show"))
        assertTrue(checkNotNull(asked.queryParameter("oauth_signature")) { "Expected asked.queryParameter(\"oauth_signature\") to be non-null" }.isNotEmpty())
    }

    @Test
    fun anAudiomackAlbumsSongsShareItsCoverAndUploader() {
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                """{"results":{"image":"https://i.audiomack.com/a.webp","uploader":{"url_slug":"band"},"tracks":[
                    {"title":"One","artist":"Band","url_slug":"one"},
                    {"title":"Two","artist":"Band","url_slug":"two","uploader_url_slug":"label","image":"https://i.audiomack.com/two.webp"},
                    {"title":""}
                ]}}"""
            )
        }
        assertEquals(
            listOf(
                MusicMetadata("One", "Band", artworkUrl = "https://i.audiomack.com/a.webp", url = "https://audiomack.com/band/song/one"),
                MusicMetadata("Two", "Band", artworkUrl = "https://i.audiomack.com/two.webp", url = "https://audiomack.com/label/song/two")
            ),
            runBlocking { apis().audiomackTracks(ItemType.ALBUM, "band/record") }
        )
        assertEquals("/v1/music/album/band/record", fake.requestedUrls.single().toHttpUrl().encodedPath)
        // A playlist's songs each name their own uploader; a song with no name to link to, or no uploader, has no link.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                """{"results":{"tracks":[{"title":"Three","artist":"Other","uploader":{"url_slug":"other"},"url_slug":"three"},{"title":"Four","artist":"X"},
                    {"title":"Five","artist":"X","uploader":{"url_slug":"other"}},{"title":"Six","artist":"X","url_slug":"six"}]}}"""
            )
        }
        val playlist = runBlocking { apis().audiomackTracks(ItemType.PLAYLIST, "dj/mix") }
        assertEquals(listOf("https://audiomack.com/other/song/three", null, null, null), playlist.map { it.url })
        assertEquals("/v1/playlist/dj/mix", fake.requestedUrls.last().toHttpUrl().encodedPath)
        // An uploader and a cover left out aren't the songs'.
        fake.handler = { request ->
            FakeSpotify.html(request, """{"results":{"image":"null","uploader":{"url_slug":null},"tracks":[{"title":"Seven","artist":"X","url_slug":"seven"}]}}""")
        }
        assertEquals(listOf(MusicMetadata("Seven", "X")), runBlocking { apis().audiomackTracks(ItemType.PLAYLIST, "dj/mix") })
        // Something else than a list's answer.
        fake.handler = { request -> FakeSpotify.html(request, "[]") }
        assertTrue(runCatching { runBlocking { apis().audiomackTracks(ItemType.ALBUM, "band/record") } }.exceptionOrNull() is org.json.JSONException)
        // Nothing listed.
        fake.handler = { request -> FakeSpotify.html(request, """{"errorcode":1003}""") }
        assertEquals(emptyList<MusicMetadata>(), runBlocking { apis().audiomackTracks(ItemType.PLAYLIST, "dj/mix") })
    }

    @Test
    fun prestoSongsAreAskedOfTheApiBehindItsApp() {
        fake.handler = { request -> FakeSpotify.html(request, """{"payload":{"works":[{"artistData":[{"artistName":"Miles Davis"}],"tracks":[{"trackTitle":"Davis, M: So What","duration":"9:07"}]}]}}""") }
        assertEquals(
            listOf(MusicMetadata("So What", "Miles Davis", artworkUrl = "https://img/m.jpg", lengthMs = 547_000)),
            runBlocking { apis().prestoTracks("8269533", MusicMetadata("Kind Of Blue", "Miles Davis", ItemType.ALBUM, "https://img/m.jpg")) }
        )
        assertEquals("${Presto.API}/tracks/8269533", fake.requestedUrls.single())
        // Something else than an album's answer.
        fake.handler = { request -> FakeSpotify.html(request, "[]") }
        assertTrue(runCatching { runBlocking { apis().prestoTracks("8269533", MusicMetadata("Kind Of Blue", "Miles Davis", ItemType.ALBUM)) } }.exceptionOrNull() is org.json.JSONException)
    }

    @Test
    fun aSpotifyAlbumThatIsGoneListsNoSongsButAnUnreadablePageIsAFailure() {
        val id = "2cCgsczHC4dG2TSSPSxzL5"
        for (code in listOf(404, 410)) {
            fake.handler = { request -> FakeSpotify.html(request, "Gone", code = code) }
            assertEquals(emptyList<MusicMetadata>(), runBlocking { apis().spotifyAlbumSongs(id) })
        }
        assertEquals("https://open.spotify.com/embed/album/$id", fake.requestedUrls.last())
        // A page without its song list, or a busy Spotify, must not read as an album with no songs.
        for (code in listOf(200, 429)) {
            fake.handler = { request -> FakeSpotify.html(request, "<html></html>", code = code) }
            assertTrue(runCatching { runBlocking { apis().spotifyAlbumSongs(id) } }.exceptionOrNull() is IOException)
        }
    }
}
