package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An album link opens its own edition on TIDAL, explicit or clean, from each link that says which (Issue #1368). What
 * Deezer, TIDAL, Apple and Spotify answered for Kendrick Lamar's DAMN. on 2026-12-06, trimmed: Deezer's search lists
 * the explicit edition first, so before this every link opened it. Runs under Robolectric for org.json.
 */
@RunWith(RobolectricTestRunner::class)
class AlbumEditionTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeSpotify()

    /** A barcode TIDAL fails for, as offline, and one it has nothing under. */
    private var failing = ""
    private var missing = ""

    /** What TIDAL has under the clean edition's barcode, which a test can change. */
    private var tidalUnderClean = tidalFixture("tidal-albums-upc-damn-clean")

    /** The Spotify embed page, which a test can change. */
    private var spotifyEmbed = page("spotify-embed-album-damn.html")

    init {
        fake.handler = ::answer
    }

    private fun answer(request: Request): Response {
        val url = request.url
        val body = when (url.host) {
            "api.deezer.com" -> when (url.encodedPath) {
                "/album/$DEEZER_CLEAN" -> tidalFixture("deezer-album-damn-clean")
                "/album/$DEEZER_EXPLICIT" -> tidalFixture("deezer-album-damn-explicit")
                "/search/album" -> tidalFixture("deezer-search-album-damn")
                // Made up: the clean edition again under another barcode, as a reissue.
                "/album/$DEEZER_REISSUE" -> tidalFixture("deezer-album-damn-clean").replace(UPC_CLEAN, UPC_REISSUE)
                else -> """{"error":{"type":"DataException","message":"no data","code":800}}"""
            }
            "itunes.apple.com" -> tidalFixture("itunes-lookup-album-damn-${if (url.queryParameter("id") == APPLE_CLEAN) "clean" else "explicit"}")
            "open.spotify.com" -> when (url.encodedPath) {
                "/embed/album/$SPOTIFY_CLEAN_ID" -> page("spotify-embed-album-damn-clean.html")
                "/album/$SPOTIFY_CLEAN_ID" -> page("spotify-album-damn-clean.html")
                else -> if (url.encodedPath.startsWith("/embed/")) spotifyEmbed else page("spotify-album-damn.html")
            }
            "api.tidal.com" -> when (url.queryParameter("upc")) {
                failing -> throw IOException("offline")
                missing -> NOTHING_ON_TIDAL
                UPC_CLEAN -> tidalUnderClean
                UPC_EXPLICIT -> tidalFixture("tidal-albums-upc-damn-explicit")
                UPC_REISSUE -> """{"items":[{"id":1,"title":"DAMN.","explicit":false,"artists":[{"name":"Kendrick Lamar"}]}]}"""
                else -> NOTHING_ON_TIDAL
            }
            else -> throw AssertionError("Not asked in this test: $url")
        }
        return FakeSpotify.html(request, body)
    }

    private fun page(name: String) = requireNotNull(javaClass.getResource("/tidal/$name")) { name }.readText()

    private fun metadata(link: String): MusicMetadata = runBlocking {
        val input = checkNotNull(MusicLinks.parse(link)) { "Expected a link: $link" }
        (LinkResolver(fake.client()).resolve(input) as Resolution.Resolved).metadata
    }

    private fun onTidal(link: String, matcher: ExactMatcher = ExactMatcher(fake.client(), "US")): ExactMatcher.Match =
        runBlocking { matcher.lookFor(MusicService.TIDAL, metadata(link)) }

    // US storefront, 2026-12-16. Every barcode returned the same three Apple collections.
    // Only the deluxe edition adds Live Life (US Album Edit) after Get Up.
    @Test
    fun misfitsStandardAndDeluxeOpenTheirOwnAlbumsOnBothServices() = runBlocking {
        val replies = JSONObject(tidalFixture("misfits"))
        val client = fake.inlineClient()
        val matcher = ExactMatcher(client, "US", Dispatchers.Unconfined, cache = LookupCache(folder.newFile(), Dispatchers.Unconfined))
        val resolver = LinkResolver(client, Dispatchers.Unconfined)
        fake.handler = { request -> FakeSpotify.html(request, misfitsAnswer(replies, request)) }
        val editions = listOf(Triple("1642495688", 882427662, 483996215), Triple("1530142463", 881980942, 483838869))
        val results = editions.flatMap { (id, _, _) ->
            val link = checkNotNull(MusicLinks.parse("https://music.apple.com/us/album/misfits/$id"))
            val resolved = resolver.resolve(link) as Resolution.Resolved
            listOf(MusicService.DEEZER, MusicService.TIDAL).map { matcher.lookup(it, resolved.metadata, link = resolved.link).match }
        }
        assertEquals(editions.flatMap { (_, deezer, tidal) ->
            listOf(ExactMatcher.Match.Found("https://www.deezer.com/album/$deezer"), ExactMatcher.Match.Found("https://tidal.com/browse/album/$tidal"))
        }, results)
    }

    @Test
    fun aCleanAppleAlbumOpensItsCleanDeezerEditionWhenExplicitComesFirst() = runBlocking {
        val matcher = ExactMatcher(fake.client(), "US", cache = LookupCache(folder.newFile(), Dispatchers.Unconfined))
        for ((source, album) in listOf(APPLE_CLEAN to DEEZER_CLEAN, APPLE_EXPLICIT to DEEZER_EXPLICIT)) {
            val url = "https://music.apple.com/us/album/damn/$source"
            val item = metadata(url)
            val expected = ExactMatcher.Match.Found("https://www.deezer.com/album/$album")
            val link = (MusicLinks.parse(url) as LinkInput.Link).link
            assertEquals(expected, matcher.lookup(MusicService.DEEZER, item, link = link).match)
            // The same metadata can come from a saved song without a source URL. Its edition still matters to the cache.
            assertEquals(expected, matcher.lookFor(MusicService.DEEZER, item.copy(url = null)))
        }
    }

    private fun asked(path: String) = fake.requestedUrls.filter { it.toHttpUrl().encodedPath == path }

    @Test
    fun aDeezerAlbumOpensTheEditionOfItsOwnBarcodeWithNoSearch() {
        assertEquals(CLEAN, onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
        assertTrue(asked("/search/album").isEmpty())
        assertEquals(listOf(UPC_CLEAN), fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("upc") })
        assertEquals(EXPLICIT, onTidal("https://www.deezer.com/album/$DEEZER_EXPLICIT"))
    }

    @Test
    fun anAppleAlbumOpensTheEditionAppleSaysItIs() {
        assertEquals(CLEAN, onTidal("https://music.apple.com/us/album/damn/$APPLE_CLEAN"))
        assertEquals(EXPLICIT, onTidal("https://music.apple.com/us/album/damn/$APPLE_EXPLICIT"))
    }

    @Test
    fun aSpotifyAlbumOpensTheEditionItsSongsSayItIs() {
        // Spotify calls the album itself not explicit, but 13 of its 14 songs explicit.
        assertEquals(EXPLICIT, onTidal(SPOTIFY))
        // Its clean edition calls none of its 14 explicit.
        assertEquals(CLEAN, onTidal("https://open.spotify.com/album/$SPOTIFY_CLEAN_ID"))
        // No songs to go by keeps Deezer's order, as before: its first.
        spotifyEmbed = "<html></html>"
        assertEquals(EXPLICIT, onTidal(SPOTIFY))
    }

    @Test
    fun aLinkThatSaysNoEditionKeepsDeezersOrder() {
        // Made up: Deezer's search with the explicit edition first and another DAMN. after it that says no edition.
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/search/album" -> FakeSpotify.html(request, """{"data":[{"id":$DEEZER_EXPLICIT,"title":"DAMN.","explicit_lyrics":true,"artist":{"name":"Kendrick Lamar"}},
                    {"id":$DEEZER_REISSUE,"title":"DAMN.","artist":{"name":"Kendrick Lamar"}}]}""")
                else -> answer(request)
            }
        }
        spotifyEmbed = "<html></html>"
        assertEquals(EXPLICIT, onTidal(SPOTIFY))
    }

    @Test
    fun aDeezerAlbumWhoseBarcodeTidalLacksIsFoundByItsName() {
        // Made up: TIDAL without the clean edition. The search asks it first, then opens the other edition, not TIDAL's search.
        missing = UPC_CLEAN
        assertEquals(EXPLICIT, onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
        assertEquals(1, asked("/search/album").size)
        assertEquals(setOf(UPC_CLEAN, UPC_EXPLICIT), fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("upc") }.toSet())
    }

    @Test
    fun aDeezerAlbumWhoseOwnBarcodeLookupFailsIsFoundByItsNameOnlyWhenThatFindsNoWorse() {
        // Made up: TIDAL failing for the clean edition's barcode, and a clean reissue of it under another, which opens.
        failing = UPC_CLEAN
        searched("""{"id":$DEEZER_CLEAN,"explicit_lyrics":false}""", """{"id":$DEEZER_REISSUE,"explicit_lyrics":false}""")
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
        // Only the explicit edition found, of the two TIDAL was asked for, isn't the album: the one that failed may have been it.
        fake.handler = ::answer
        fake.requestedUrls.clear()
        assertEquals(ExactMatcher.Match.Failed, onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
        assertEquals(1, asked("/search/album").size)
        // Nothing by its name either is no answer too.
        searched()
        assertEquals(ExactMatcher.Match.Failed, onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
    }

    @Test
    fun anAlbumsEditionComesOnlyAfterItsShape() {
        // Made up, as Prince's Purple Rain: Deezer lists the album, which it calls explicit, then a two-song single of its
        // name it calls clean, and TIDAL agrees. A clean link that TIDAL hasn't by its barcode opens the album, not the single.
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when (url.encodedPath) {
                "/album/100" -> """{"id":100,"title":"Purple Rain","artist":{"name":"Prince"},"explicit_lyrics":false,"upc":"100"}"""
                "/search/album" -> """{"data":[
                    {"id":101,"title":"Purple Rain","artist":{"name":"Prince"},"record_type":"album","nb_tracks":9,"explicit_lyrics":true},
                    {"id":102,"title":"Purple Rain","artist":{"name":"Prince"},"record_type":"single","nb_tracks":2,"explicit_lyrics":false}]}"""
                "/album/101", "/album/102" -> """{"upc":"${url.encodedPath.removePrefix("/album/")}"}"""
                else -> when (val upc = url.queryParameter("upc")) {
                    "101", "102" -> """{"items":[{"id":$upc,"title":"Purple Rain","explicit":${upc == "101"},"artists":[{"name":"Prince"}]}]}"""
                    else -> NOTHING_ON_TIDAL
                }
            })
        }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/101"), onTidal("https://www.deezer.com/album/100"))
    }

    @Test
    fun byItsNameAnAlbumTidalSaysIsTheLinksEditionOpensOverOneItDoesntSayOfAndThatOverTheOther() {
        // Made up: Deezer's search with two DAMN.s of one shape that don't say their edition, each under its own barcode.
        var first = tidalAlbums("""{"id":1,"explicit":true}""")
        var second = tidalAlbums("""{"id":2,"explicit":false}""")
        var search = deezerAlbums("""{"id":1}""", """{"id":2}""")
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "itunes.apple.com" -> answer(request)
                url.encodedPath == "/search/album" -> FakeSpotify.html(request, search)
                url.encodedPath.startsWith("/album/") -> FakeSpotify.html(request, """{"upc":"${url.encodedPath.removePrefix("/album/")}"}""")
                else -> when (val upc = url.queryParameter("upc")) {
                    failing -> throw IOException("offline")
                    else -> FakeSpotify.html(request, if (upc == "1") first else second)
                }
            }
        }
        fun found(id: Int) = ExactMatcher.Match.Found("https://tidal.com/browse/album/$id")
        val clean = "https://music.apple.com/us/album/damn/$APPLE_CLEAN"
        assertEquals(found(2), onTidal(clean))
        second = tidalAlbums("""{"id":2}""")
        assertEquals(found(2), onTidal(clean))
        // Of two that say nothing, the likeliest.
        first = tidalAlbums("""{"id":1}""")
        assertEquals(found(1), onTidal(clean))
        // The other edition opens only when none failed, as the one that did may have been the link's.
        first = tidalAlbums("""{"id":1,"explicit":true}""")
        second = NOTHING_ON_TIDAL
        assertEquals(found(1), onTidal(clean))
        failing = "2"
        assertEquals(ExactMatcher.Match.Failed, onTidal(clean))
        // One that fails is passed over for one that doesn't say, as before.
        failing = "1"
        second = tidalAlbums("""{"id":2}""")
        assertEquals(found(2), onTidal(clean))
        // Another shape waits for the one before it: the other edition of the likelier shape opens over the clean deluxe after it.
        failing = ""
        second = tidalAlbums("""{"id":2,"explicit":false}""")
        search = deezerAlbums("""{"id":1}""", """{"id":2,"nb_tracks":35}""")
        assertEquals(found(1), onTidal(clean))
        // Under one barcode, TIDAL's of the link's edition opens over its more played other one.
        search = deezerAlbums("""{"id":1}""")
        first = tidalAlbums("""{"id":1,"explicit":true,"popularity":90}""", """{"id":3,"explicit":false,"popularity":10}""")
        assertEquals(found(3), onTidal(clean))
    }

    @Test
    fun theLinksEditionFoundFirstIsNotHeldUpByTheRest() {
        // Deezer busy for the explicit edition's page fails the lookup only when the clean one wasn't found before it.
        var busy = DEEZER_EXPLICIT
        fake.handler = { request ->
            if (request.url.encodedPath == "/album/$busy") FakeSpotify.html(request, """{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""") else answer(request)
        }
        assertEquals(CLEAN, onTidal("https://music.apple.com/us/album/damn/$APPLE_CLEAN"))
        busy = DEEZER_CLEAN
        assertEquals(ExactMatcher.Match.Failed, onTidal("https://music.apple.com/us/album/damn/$APPLE_CLEAN"))
    }

    /** Deezer's search answering DAMN.s of one shape, each with what [albums] says, and the rest as [answer]. */
    private fun searched(vararg albums: String) {
        fake.handler = { request ->
            if (request.url.encodedPath == "/search/album") FakeSpotify.html(request, deezerAlbums(*albums)) else answer(request)
        }
    }

    private fun deezerAlbums(vararg albums: String): String = JSONObject().put("data", JSONArray(albums.map { album ->
        JSONObject("""{"title":"DAMN.","artist":{"name":"Kendrick Lamar"},"record_type":"album","nb_tracks":14}""").apply {
            JSONObject(album).let { given -> given.keys().forEach { put(it, given.get(it)) } }
        }
    })).toString()

    private fun tidalAlbums(vararg albums: String): String = JSONObject().put("items", JSONArray(albums.map { album ->
        JSONObject("""{"title":"DAMN.","artists":[{"name":"Kendrick Lamar"}]}""").apply {
            JSONObject(album).let { given -> given.keys().forEach { put(it, given.get(it)) } }
        }
    })).toString()

    @Test
    fun eachEditionIsRememberedApart() {
        val matcher = ExactMatcher(fake.client(), "US", cache = LookupCache(folder.newFile(), Dispatchers.Unconfined))
        assertEquals(CLEAN, onTidal("https://music.apple.com/us/album/damn/$APPLE_CLEAN", matcher))
        assertEquals(EXPLICIT, onTidal("https://music.apple.com/us/album/damn/$APPLE_EXPLICIT", matcher))
        assertEquals(CLEAN, onTidal("https://www.deezer.com/album/$DEEZER_CLEAN", matcher))
        assertEquals(EXPLICIT, onTidal("https://www.deezer.com/album/$DEEZER_EXPLICIT", matcher))
        // A clean edition under another barcode is another album.
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal("https://www.deezer.com/album/$DEEZER_REISSUE", matcher))
    }

    @Test
    fun oneLinksEditionsAreRememberedApartByWhatItSays() {
        // One album link, its name and its address the same, telling its edition or barcode or neither, as it can.
        val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
        val matcher = ExactMatcher(fake.client(), "US", cache = cache)
        val damn = metadata("https://www.deezer.com/album/$DEEZER_CLEAN").copy(explicit = null, upc = null)
        fun onTidal(album: MusicMetadata) = runBlocking { matcher.lookFor(MusicService.TIDAL, album) }
        // What was found before editions counted, kept under the key it had then, isn't taken.
        runBlocking { cache.put("find@29|TIDAL|ALBUM|DAMN.|Kendrick Lamar|${damn.url.orEmpty()}", "https://tidal.com/browse/album/999") }
        // Saying neither, Deezer's first opens, the explicit one.
        assertEquals(EXPLICIT, onTidal(damn))
        // Saying only its barcode, or only its edition, isn't what was found saying neither.
        assertEquals(CLEAN, onTidal(damn.copy(upc = UPC_CLEAN)))
        assertEquals(CLEAN, onTidal(damn.copy(explicit = false)))
    }

    @Test
    fun anAlbumWhoseEditionIsUnreadIsNotLookedForOnTidalYet() {
        // As when Spotify's embed page failed, or Recent has the album from before editions counted and Deezer failed.
        val unread = metadata("https://www.deezer.com/album/$DEEZER_CLEAN").copy(explicit = null, upc = null, editionUnread = true)
        fake.requestedUrls.clear()
        assertEquals(ExactMatcher.Match.Failed, runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, unread) })
        assertTrue(fake.requestedUrls.isEmpty())
        // Elsewhere the edition isn't looked at, so it's looked for as ever.
        assertTrue(runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.DEEZER, unread) } is ExactMatcher.Match.Found)
    }

    @Test
    fun theOtherEditionOpensAfterTheLinksOwnBarcodeOnlyWhenNothingFailedAndNothingBetterIsFound() {
        // TIDAL failing for the clean edition's barcode, and Deezer's search finding only the explicit one: no answer.
        failing = UPC_CLEAN
        searched("""{"id":$DEEZER_EXPLICIT,"explicit_lyrics":true}""")
        assertEquals(ExactMatcher.Match.Failed, onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
        // Made up: TIDAL with only the explicit edition under the clean one's barcode. A clean reissue by the name opens.
        failing = ""
        tidalUnderClean = tidalAlbums("""{"id":5,"explicit":true}""")
        searched("""{"id":$DEEZER_EXPLICIT,"explicit_lyrics":true}""", """{"id":$DEEZER_REISSUE,"explicit_lyrics":false}""")
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
        // With only the explicit edition by the name too, the link's own barcode's opens, as no lookup failed.
        searched("""{"id":$DEEZER_EXPLICIT,"explicit_lyrics":true}""")
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/5"), onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
        // But not when the name's lookup failed.
        failing = UPC_EXPLICIT
        assertEquals(ExactMatcher.Match.Failed, onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
    }

    @Test
    fun aStatedSongCountDoesntMoveAnotherReleaseAheadOfDeezersOrder() {
        // Services count one release apart: Apple says DAMN.'s clean edition (1440881047) has 15 songs and lists 14, where
        // Deezer's has 14. Made up: Deezer lists the 14-song album, then a 15-song deluxe of the name, both on TIDAL.
        eachOnTidal("""{"id":1}""", """{"id":2,"nb_tracks":15}""")
        val apple = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, trackCount = 15, releaseType = "album")
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, apple) })
        // Made up: a 35-song deluxe TIDAL lacks, a 14-song one TIDAL doesn't say the edition of, and a clean 35-song one. A
        // clean 35-song link opens the 14-song one, in Deezer's order, as the clean 35-song one has another shape.
        val songs = mapOf("1" to NOTHING_ON_TIDAL, "2" to tidalAlbums("""{"id":2}"""), "3" to tidalAlbums("""{"id":3,"explicit":false}"""))
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.encodedPath == "/search/album" -> deezerAlbums("""{"id":1,"nb_tracks":35}""", """{"id":2}""", """{"id":3,"nb_tracks":35,"explicit_lyrics":false}""")
                url.encodedPath.startsWith("/album/") -> """{"upc":"${url.encodedPath.removePrefix("/album/")}"}"""
                else -> songs.getValue(checkNotNull(url.queryParameter("upc")))
            })
        }
        val clean = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, explicit = false)
        fun onTidal(album: MusicMetadata) = runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, album) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/2"), onTidal(clean))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/2"), onTidal(clean.copy(trackCount = 35)))
    }

    @Test
    fun theLinksEditionOfAShapeIsWaitedForAfterAnotherShapeAndOneFoundIsNotHeldUpByAnother() {
        // Made up: DAMN.s that don't say their edition on Deezer, each id under its own barcode, as TIDAL has them.
        val tidal = mapOf("1" to NOTHING_ON_TIDAL, "2" to tidalAlbums("""{"id":2,"explicit":true}"""), "3" to tidalAlbums("""{"id":3,"explicit":false}"""),
            "4" to tidalAlbums("""{"id":4}"""))
        var search = deezerAlbums("""{"id":1,"nb_tracks":35}""", """{"id":2}""", """{"id":3}""")
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.encodedPath == "/search/album" -> search
                // Deezer busy for the fifth's page, as over its quota.
                url.encodedPath == "/album/5" -> """{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}"""
                url.encodedPath.startsWith("/album/") -> """{"upc":"${url.encodedPath.removePrefix("/album/")}"}"""
                else -> tidal.getValue(checkNotNull(url.queryParameter("upc")))
            })
        }
        val clean = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, explicit = false)
        fun onTidal() = runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, clean) }
        // After a deluxe TIDAL lacks, the 14-song explicit one waits for the clean one of its shape after it.
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/3"), onTidal())
        // One found, which TIDAL doesn't say the edition of, opens without waiting for another shape after it, Deezer busy there.
        search = deezerAlbums("""{"id":4}""", """{"id":5,"nb_tracks":35}""")
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/4"), onTidal())
    }

    @Test
    fun theLinksEditionOfTheFirstFoundShapeIsLookedForPastAnotherShape() {
        // Made up: Deezer lists an explicit 14-song DAMN., a 35-song deluxe, then a clean 14-song one, and TIDAL has each as
        // that edition. A clean link, whose own barcode TIDAL has only the explicit edition under, opens the clean one.
        val tidal = mapOf("own" to tidalAlbums("""{"id":9,"explicit":true}"""), "1" to tidalAlbums("""{"id":1,"explicit":true}"""),
            "2" to tidalAlbums("""{"id":2,"explicit":false}"""), "3" to tidalAlbums("""{"id":3,"explicit":false}"""))
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.encodedPath == "/search/album" -> deezerAlbums(
                    """{"id":1,"explicit_lyrics":true}""", """{"id":2,"nb_tracks":35,"explicit_lyrics":false}""", """{"id":3,"explicit_lyrics":false}"""
                )
                url.encodedPath.startsWith("/album/") -> """{"upc":"${url.encodedPath.removePrefix("/album/")}"}"""
                else -> tidal.getValue(checkNotNull(url.queryParameter("upc")))
            })
        }
        val clean = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, explicit = false)
        fun onTidal(album: MusicMetadata) = runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, album) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/3"), onTidal(clean.copy(upc = "own")))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/3"), onTidal(clean))
    }

    @Test
    fun anAlbumOfTheLinksKindOfReleaseComesBeforeOneOfItsSongCount() {
        // Made up: a 9-song album link; Deezer lists a 10-song album of its name, then a 9-song single or EP of it. Both on TIDAL.
        var second = "single"
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.encodedPath == "/search/album" -> deezerAlbums("""{"id":1,"nb_tracks":10}""", """{"id":2,"nb_tracks":9,"record_type":"$second"}""")
                url.encodedPath.startsWith("/album/") -> """{"upc":"${url.encodedPath.removePrefix("/album/")}"}"""
                else -> tidalAlbums("""{"id":${url.queryParameter("upc")}}""")
            })
        }
        val album = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, trackCount = 9)
        fun onTidal(album: MusicMetadata) = runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, album) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(album))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(album.copy(releaseType = "album")))
        second = "ep"
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(album))
        // A link that's an EP itself looks among EPs first.
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/2"), onTidal(album.copy(releaseType = "ep")))
    }

    /** Deezer lists [albums], each on TIDAL under its own id as its barcode. */
    private fun eachOnTidal(vararg albums: String) {
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.encodedPath == "/search/album" -> deezerAlbums(*albums)
                url.encodedPath.startsWith("/album/") -> """{"upc":"${url.encodedPath.removePrefix("/album/")}"}"""
                else -> tidalAlbums("""{"id":${url.queryParameter("upc")}}""")
            })
        }
    }

    @Test
    fun aLinkOfAKnownKindOfReleaseLooksAmongItsKindFirstWithNoSongCount() {
        // Made up: an EP link that doesn't say how many songs it has; Deezer lists an album of its name, then the EP.
        eachOnTidal("""{"id":1}""", """{"id":2,"record_type":"ep"}""")
        val ep = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, releaseType = "ep")
        fun onTidal(album: MusicMetadata) = runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, album) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/2"), onTidal(ep))
        // Saying neither its kind nor its songs, Deezer's order stands.
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(ep.copy(releaseType = null)))
    }

    @Test
    fun aCompilationIsOfAnAlbumsKindSoDeezersOrderDecides() {
        // Made up: a 14-song link Apple calls an album, as it has no compilations; Deezer lists a 14-song compilation of its
        // name, then a 35-song album. Neither the link's kind nor its count moves the album ahead.
        eachOnTidal("""{"id":1,"record_type":"compile"}""", """{"id":2,"nb_tracks":35}""")
        val album = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, trackCount = 14, releaseType = "album")
        fun onTidal(album: MusicMetadata) = runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, album) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(album))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(album.copy(releaseType = "compile")))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(album.copy(trackCount = 35)))
    }

    @Test
    fun anAlbumOnTidalIsRememberedApartByItsKindOfRelease() {
        // Made up: links alike but for their kind of release or how many songs they have, as an Apple album and its single
        // of one name are. Deezer lists a 14-song album, a 35-song album and a 1-song single of the name.
        eachOnTidal("""{"id":1}""", """{"id":3,"nb_tracks":35}""", """{"id":2,"record_type":"single","nb_tracks":1}""")
        val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
        val matcher = ExactMatcher(fake.client(), "US", cache = cache)
        val album = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, releaseType = "album")
        fun onTidal(album: MusicMetadata, through: ExactMatcher = matcher) = runBlocking { through.lookFor(MusicService.TIDAL, album) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/2"), onTidal(album.copy(trackCount = 1, releaseType = "single")))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(album.copy(trackCount = 1)))
        // How many songs it says or lists orders nothing, so it isn't remembered: each is the album found first, not asked again.
        // Asked through a fake of their own, as what the lookups above cut off can still reach [fake] late.
        val again = answeringAsFake()
        val remembered = ExactMatcher(again.client(), "US", cache = cache)
        val songs = List(35) { MusicMetadata("Song $it", "Kendrick Lamar") }
        for (same in listOf(album, album.copy(trackCount = 35), album.copy(tracks = songs))) {
            assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(same, remembered))
        }
        assertTrue(again.requestedUrls.isEmpty())
    }

    @Test
    fun aLookupCutOffAfterTheFirstFoundStillAsksLateButNothingOfItIsKept() {
        // Issue #1533: album 1 answers first, so the single's lookup is cut off, though its request to TIDAL is on its way.
        // Held here until the lookup is over, it reaches the fake late, as it can on a slow thread.
        eachOnTidal("""{"id":1}""", """{"id":3,"nb_tracks":35}""", """{"id":2,"record_type":"single","nb_tracks":1}""")
        val singleSent = CountDownLatch(1)
        val lookupOver = CountDownLatch(1)
        // Whether each hold worked, read on the test's thread: a failure on OkHttp's thread would only fail the call.
        val albumWaitedForSingle = AtomicBoolean()
        val singleHeldUntilOver = AtomicBoolean()
        val held = fake.client().newBuilder().apply {
            interceptors().add(0, Interceptor { chain ->
                when (chain.request().url.queryParameter("upc")) {
                    "1" -> albumWaitedForSingle.set(singleSent.await(5, TimeUnit.SECONDS))
                    "2" -> singleSent.countDown().also { singleHeldUntilOver.set(lookupOver.await(5, TimeUnit.SECONDS)) }
                }
                chain.proceed(chain.request())
            })
        }.build()
        val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
        val album = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, trackCount = 1, releaseType = "album")
        fun singleAsked() = fake.requestedUrls.any { it.toHttpUrl().queryParameter("upc") == "2" }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), runBlocking { ExactMatcher(held, "US", cache = cache).lookFor(MusicService.TIDAL, album) })
        assertTrue("album 1 answered only once the single was asked", albumWaitedForSingle.get())
        assertFalse(singleAsked())
        lookupOver.countDown()
        // Until the single's call has ended, its answer included, so anything it could keep is kept by now.
        waitFor("the single's call to end") { held.dispatcher.run { runningCallsCount() + queuedCallsCount() } == 0 }
        assertTrue("the single was held until the lookup was over", singleHeldUntilOver.get())
        assertTrue(singleAsked())
        // The cut-off lookup's late answer reaches nothing, so album 2 is neither opened nor remembered, and asking again asks nothing.
        val again = answeringAsFake()
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), runBlocking { ExactMatcher(again.client(), "US", cache = cache).lookFor(MusicService.TIDAL, album) })
        assertTrue(again.requestedUrls.isEmpty())
    }

    /**
     * A fake that answers as [fake] does, for lookups that should ask nothing: a lookup before them that cut off a slower one
     * can still have that one's request on its way to [fake], so [fake]'s count can grow after it's over (Issue #1533).
     */
    private fun answeringAsFake() = FakeSpotify().also { it.handler = fake.handler }

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!done()) {
            check(System.nanoTime() < until) { "Waited 5 s for $what" }
            Thread.sleep(5)
        }
    }

    @Test
    fun eachKindOfReleaseAgainstEachOther() {
        // Made up: Deezer lists a 12-song release of one kind, then a 5-song one of another, and the link has 5 songs. Only a
        // single or an EP link moves its own kind ahead; otherwise Deezer's order decides, whatever the song counts.
        val kinds = listOf("album", "compile", "single", "ep")
        val albumLike = setOf("album", "compile")
        for (first in kinds) for (second in kinds - first) for (link in kinds + listOf(null)) {
            eachOnTidal("""{"id":1,"record_type":"$first","nb_tracks":12}""", """{"id":2,"record_type":"$second","nb_tracks":5}""")
            val album = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, trackCount = 5, releaseType = link)
            val expected = when {
                link == second && link !in albumLike -> 2
                else -> 1
            }
            assertEquals("$first then $second for a link of kind $link", ExactMatcher.Match.Found("https://tidal.com/browse/album/$expected"),
                runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, album) })
        }
    }

    @Test
    fun anAlbumLinkKeepsDeezersOrderAcrossKindsAsServicesNameKindsApart() {
        // Made up: an Apple link to a 5-song EP whose name doesn't end in " - EP", so it reads as an album; Deezer lists the
        // 5-song EP, then a 12-song album of the name. Only a link that says it's a single or an EP moves one kind ahead.
        eachOnTidal("""{"id":1,"record_type":"ep","nb_tracks":5}""", """{"id":2,"nb_tracks":12}""")
        val ep = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, trackCount = 5, releaseType = "album")
        fun onTidal(album: MusicMetadata) = runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, album) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(ep))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(ep.copy(releaseType = null)))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal(ep.copy(releaseType = "compile")))
    }

    @Test
    fun aSpotifyAlbumIsRememberedAlikeWhenItsSongsDontLoad() {
        // Its page says it has 14 songs, and its embed page lists 14 that don't all say whether they're explicit, so it
        // says no edition. The next time the embed page lists none and TIDAL and Deezer are offline: the
        // answer found the first time opens, as it's the same link.
        var embed = page("spotify-embed-album-damn-clean.html").replace(Regex(""""isExplicit": *false"""), "\"isExplicit\": null")
        var offline = false
        fake.handler = { request ->
            val host = request.url.host
            when {
                offline && (host == "api.tidal.com" || host == "api.deezer.com") -> throw IOException("offline")
                request.url.encodedPath.startsWith("/embed/") -> FakeSpotify.html(request, embed)
                else -> answer(request)
            }
        }
        val matcher = ExactMatcher(fake.client(), "US", cache = LookupCache(folder.newFile(), Dispatchers.Unconfined))
        val link = "https://open.spotify.com/album/$SPOTIFY_CLEAN_ID"
        val first = onTidal(link, matcher)
        assertTrue(first is ExactMatcher.Match.Found)
        embed = "<html></html>"
        offline = true
        assertEquals(first, onTidal(link, matcher))
    }

    @Test
    fun anAlbumOfANearerSongCountDoesntPassAnEpListedBeforeIt() {
        // Made up: an Apple link to a 5-song EP whose name doesn't end in " - EP", so it reads as an album. Deezer lists a
        // 35-song album TIDAL doesn't have, the 5-song EP, then a 5-song album: the EP opens, as it's listed before.
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(request, when {
                url.encodedPath == "/search/album" ->
                    deezerAlbums("""{"id":1,"nb_tracks":35}""", """{"id":2,"record_type":"ep","nb_tracks":5}""", """{"id":3,"nb_tracks":5}""")
                url.encodedPath.startsWith("/album/") -> """{"upc":"${url.encodedPath.removePrefix("/album/")}"}"""
                url.queryParameter("upc") == "1" -> NOTHING_ON_TIDAL
                else -> tidalAlbums("""{"id":${url.queryParameter("upc")}}""")
            })
        }
        val ep = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, trackCount = 5, releaseType = "album")
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/2"), runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.TIDAL, ep) })
    }

    @Test
    fun oneKeyIsOneOrderSoASavedAnswerIsWhatALookupWouldFind() {
        // Made up: DAMN.'s clean edition on Spotify, its embed page listing 1 of its 14 songs one time and all 14 the
        // next; none say whether they're explicit. Deezer lists a 14-song album, then a 1-song one.
        var listed = 1
        fun embed(songs: Int): String {
            val list = JSONArray(List(songs) { JSONObject().put("title", "Song $it").put("subtitle", "Kendrick Lamar").put("uri", "spotify:track:$it") })
            val data = JSONObject().put("props", JSONObject().put("pageProps", JSONObject().put("state", JSONObject().put("data", JSONObject().put("entity", JSONObject().put("trackList", list))))))
            return """<script id="__NEXT_DATA__" type="application/json">$data</script>"""
        }
        fake.handler = { request ->
            val url = request.url
            when {
                url.encodedPath.startsWith("/embed/") -> FakeSpotify.html(request, embed(listed))
                url.host == "open.spotify.com" -> answer(request)
                else -> FakeSpotify.html(request, when {
                    url.encodedPath == "/search/album" -> deezerAlbums("""{"id":1,"nb_tracks":14}""", """{"id":2,"nb_tracks":1}""")
                    url.encodedPath.startsWith("/album/") -> """{"upc":"${url.encodedPath.removePrefix("/album/")}"}"""
                    else -> tidalAlbums("""{"id":${url.queryParameter("upc")}}""")
                })
            }
        }
        val link = "https://open.spotify.com/album/$SPOTIFY_CLEAN_ID"
        val matcher = ExactMatcher(fake.client(), "US", cache = LookupCache(folder.newFile(), Dispatchers.Unconfined))
        val cut = onTidal(link, matcher)
        listed = 14
        assertEquals(cut, onTidal(link, matcher))
        // What a lookup with every song listed finds, with nothing saved: the same, as the songs it lists don't order it.
        assertEquals(cut, onTidal(link))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), cut)
    }

    @Test
    fun aSpotifyAlbumWithACutListSaysNoEditionAndKeepsDeezersOrder() {
        // DAMN.'s clean edition, its page as Spotify answered it on 2026-12-06, which says it has 14 songs in its own data;
        // its embed page lists 1 clean song, as when it's cut, so it says no edition. Made up: Deezer lists a 1-song release
        // of the name, then a 14-song one: the first opens, as Deezer lists it first, whatever the count.
        val embed = page("spotify-embed-album-damn-clean.html")
        val list = Regex(""""trackList": ?\[(\{[^}]*\})[^\]]*\]""").find(embed)
        fake.handler = { request ->
            val url = request.url
            when {
                url.encodedPath == "/album/$SPOTIFY_CLEAN_ID" -> FakeSpotify.html(request, page("spotify-album-damn-clean.html"))
                url.encodedPath.startsWith("/embed/") -> FakeSpotify.html(request, checkNotNull(list).let { embed.replace(it.value, "\"trackList\":[${it.groupValues[1]}]") })
                url.host == "open.spotify.com" -> answer(request)
                else -> FakeSpotify.html(request, when {
                    url.encodedPath == "/search/album" -> deezerAlbums("""{"id":1,"nb_tracks":1}""", """{"id":2,"nb_tracks":14}""")
                    url.encodedPath.startsWith("/album/") -> """{"upc":"${url.encodedPath.removePrefix("/album/")}"}"""
                    else -> tidalAlbums("""{"id":${url.queryParameter("upc")}}""")
                })
            }
        }
        val damn = metadata("https://open.spotify.com/album/$SPOTIFY_CLEAN_ID")
        assertEquals(listOf(1, null), listOf(damn.tracks.size, damn.explicit))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1"), onTidal("https://open.spotify.com/album/$SPOTIFY_CLEAN_ID"))
    }

    @Test
    fun aSpotifyAlbumWhoseEmbedListsSomeOfItsStatedSongsSaysNoEdition() {
        // DAMN.'s explicit edition, its page and embed page as Spotify answered them on 2026-12-06: the page says it has 14
        // songs, and the embed page is cut to LOVE., its one song that isn't explicit. One clean song of 14 isn't a clean album.
        val embed = page("spotify-embed-album-damn.html")
        val love = checkNotNull(Regex("""\{[^{}]*"title": "LOVE\. FEAT\. ZACARI\."[^{}]*\}""").find(embed)).value
        val cut = embed.replace(checkNotNull(Regex(""""trackList": ?\[[^\]]*\]""").find(embed)).value, "\"trackList\": [$love]")
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/album/4eLPsYPBmXABThSJ821sqY" -> FakeSpotify.html(request, page("spotify-album-damn.html"))
                "/embed/album/4eLPsYPBmXABThSJ821sqY" -> FakeSpotify.html(request, cut)
                else -> answer(request)
            }
        }
        val damn = metadata(SPOTIFY)
        assertEquals(listOf(1, null, false), listOf(damn.tracks.size, damn.explicit, damn.editionUnread))
        // Saying no edition, Deezer's order stands: its first, the explicit one, not the clean one.
        assertEquals(EXPLICIT, onTidal(SPOTIFY))
    }

    @Test
    fun deezerAndTidalRememberAnAlbumsEditionsApart() {
        val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
        val matcher = ExactMatcher(fake.client(), "US", cache = cache)
        // What was found for an album before editions counted, as Recent keeps it, is found again once it says its edition.
        val unsaid = metadata("https://www.deezer.com/album/$DEEZER_CLEAN").copy(explicit = null, upc = null)
        val clean = unsaid.copy(explicit = false, upc = UPC_CLEAN)
        val unmarked = ExactMatcher.Match.Found("https://www.deezer.com/album/$DEEZER_EXPLICIT")
        val marked = ExactMatcher.Match.Found("https://www.deezer.com/album/$DEEZER_CLEAN")
        assertEquals(unmarked, runBlocking { matcher.lookFor(MusicService.DEEZER, unsaid) })
        assertEquals(marked, runBlocking { matcher.lookFor(MusicService.DEEZER, clean) })
        val again = answeringAsFake()
        val remembered = ExactMatcher(again.client(), "US", cache = cache)
        assertEquals(unmarked, runBlocking { remembered.lookFor(MusicService.DEEZER, unsaid) })
        assertEquals(marked, runBlocking { remembered.lookFor(MusicService.DEEZER, clean) })
        // A TIDAL result saved before editions counted can still point to the other one.
        val previous = "find@${BASE_MATCH_VERSION - 1}|TIDAL|ALBUM|DAMN.|Kendrick Lamar|${unsaid.url.orEmpty()}"
        val before = "find@$BASE_MATCH_VERSION|TIDAL|ALBUM|DAMN.|Kendrick Lamar|${unsaid.url.orEmpty()}"
        val kind = unsaid.releaseType?.let { "|kind=$it" }.orEmpty()
        runBlocking {
            cache.put(before, EXPLICIT.url)
            cache.put("$previous|edition|false|$UPC_CLEAN$kind", EXPLICIT.url)
        }
        assertEquals(CLEAN, runBlocking { matcher.lookFor(MusicService.TIDAL, clean) })
        // An empty set looked up as an album shares the verified answer, even if it had an old one of its own.
        runBlocking {
            cache.put("$before|edition|false|$UPC_CLEAN$kind", EXPLICIT.url)
            cache.put("find@29|TIDAL|TRACK|DNA.|Kendrick Lamar|", "https://tidal.com/browse/track/1")
        }
        assertEquals(CLEAN, runBlocking { remembered.lookFor(MusicService.TIDAL, clean.copy(type = ItemType.PLAYLIST, tracks = emptyList())) })
        assertTrue(again.requestedUrls.isEmpty())
        // A TIDAL song from before recording codes is looked up again.
        assertEquals(ExactMatcher.Match.Failed, runBlocking { remembered.lookFor(MusicService.TIDAL, MusicMetadata("DNA.", "Kendrick Lamar")) })
        assertTrue(again.requestedUrls.any { it.toHttpUrl().encodedPath == "/search/track" })
    }

    private companion object {
        const val DEEZER_CLEAN = "39941941"
        const val DEEZER_EXPLICIT = "39949511"
        const val APPLE_CLEAN = "1440881722"
        const val APPLE_EXPLICIT = "1440881047"
        const val UPC_CLEAN = "602557608724"
        const val UPC_EXPLICIT = "602557608717"
        const val DEEZER_REISSUE = "1"
        const val UPC_REISSUE = "000000000001"
        const val NOTHING_ON_TIDAL = """{"limit":10,"offset":0,"totalNumberOfItems":0,"items":[]}"""
        const val SPOTIFY = "https://open.spotify.com/album/4eLPsYPBmXABThSJ821sqY"
        const val SPOTIFY_CLEAN_ID = "0bLXUfNT34mna9aXq8ex68"
        val CLEAN = ExactMatcher.Match.Found("https://tidal.com/browse/album/72694621")
        val EXPLICIT = ExactMatcher.Match.Found("https://tidal.com/browse/album/72694579")
    }
}

// The three UPC lookups in the US storefront returned identical collections, in the same order.
internal fun misfitsAnswer(replies: JSONObject, request: Request): String {
    val url = request.url
    val key = when (url.host) {
        "itunes.apple.com" -> url.queryParameter("id") ?: "reverse"
        "api.deezer.com" -> if (url.encodedPath == "/search/album") "search" else url.encodedPath.removePrefix("/album/")
        "api.tidal.com" -> requireNotNull(url.queryParameter("upc"))
        else -> error("Unexpected request $url")
    }
    return replies.getJSONObject(key).toString()
}
