package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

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
            "open.spotify.com" -> if (url.encodedPath.startsWith("/embed/")) spotifyEmbed else page("spotify-album-damn.html")
            "api.tidal.com" -> when (url.queryParameter("upc")) {
                failing -> throw IOException("offline")
                missing -> NOTHING_ON_TIDAL
                UPC_CLEAN -> tidalFixture("tidal-albums-upc-damn-clean")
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
        // Made up from it: the same album with every song clean, as a clean edition is.
        spotifyEmbed = spotifyEmbed.replace("\"isExplicit\": true", "\"isExplicit\": false")
        assertEquals(CLEAN, onTidal(SPOTIFY))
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
    fun aDeezerAlbumWhoseOwnBarcodeLookupFailsIsNoAnswer() {
        // TIDAL failing for the link's own barcode is TIDAL failing, so nothing else is asked.
        failing = UPC_CLEAN
        assertEquals(ExactMatcher.Match.Failed, onTidal("https://www.deezer.com/album/$DEEZER_CLEAN"))
        assertTrue(asked("/search/album").isEmpty())
    }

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
        val CLEAN = ExactMatcher.Match.Found("https://tidal.com/browse/album/72694621")
        val EXPLICIT = ExactMatcher.Match.Found("https://tidal.com/browse/album/72694579")
    }
}
