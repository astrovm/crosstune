package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Coldplay's two Clocks singles on 2026-12-13. Apple's lookup by ID and by barcode gave the same collection for each. */
@RunWith(RobolectricTestRunner::class)
class AppleAlbumTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clocks = JSONObject(tidalFixture("clocks"))
    private val fake = FakeSpotify().apply { handler = { request -> FakeSpotify.html(request, answer(request)) } }
    private val targets = listOf(MusicService.DEEZER, MusicService.TIDAL)

    private fun answer(request: Request): String {
        val url = request.url
        val key = when (url.host) {
            "itunes.apple.com" -> {
                assertEquals("us", url.queryParameter("country"))
                url.queryParameter("id") ?: when (url.queryParameter("upc")) {
                    FIRST -> THREE
                    SECOND -> TWO
                    else -> error("Unexpected lookup $url")
                }
            }
            "api.deezer.com" -> if (url.encodedPath == "/search/album") "search" else url.encodedPath.removePrefix("/album/")
            "api.tidal.com" -> requireNotNull(url.queryParameter("upc"))
            else -> error("Unexpected request $url")
        }
        return clocks.getJSONObject(key).toString()
    }

    private fun open(target: MusicService, id: String = TWO, matcher: ExactMatcher = ExactMatcher(fake.client(), "AR")) = runBlocking {
        val input = checkNotNull(MusicLinks.parse("https://music.apple.com/us/album/clocks-single/$id"))
        val album = LinkResolver(fake.client()).resolve(input) as Resolution.Resolved
        matcher.lookup(target, album.metadata, link = album.link).match
    }

    private fun found(target: MusicService, id: String) = ExactMatcher.Match.Found(
        if (target == MusicService.DEEZER) "https://www.deezer.com/album/${if (id == THREE) 303447 else 303446}"
        else "https://tidal.com/browse/album/${if (id == THREE) 1442815 else 1442812}"
    )

    @Test
    fun bothAppleSinglesOpenTheirOwnEditionOnBothServices() {
        val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
        val matcher = ExactMatcher(fake.client(), "AR", cache = cache)
        for (target in targets) {
            for (id in listOf(THREE, TWO, THREE, TWO)) {
                assertEquals(found(target, id), open(target, id, matcher))
            }
        }
        assertEquals(4, fake.requestedUrls.count { it.toHttpUrl().encodedPath == "/search/album" })
    }

    private companion object {
        const val THREE = "726126509"
        const val TWO = "700050905"
        const val FIRST = "724355209153"
        const val SECOND = "724355207852"
    }
}
