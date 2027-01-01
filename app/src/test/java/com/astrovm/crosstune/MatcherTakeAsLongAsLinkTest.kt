package com.astrovm.crosstune

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

import java.net.URLEncoder

/**
 * Rows known only by their artist and length, takes of one song that share its name in another script (Issue #983). Made-up
 * names in the shape of a captured search: the singer's re-recordings "A fake prayer (가짜 기도)", 3:45, and "A fake pray
 * (가짜 기도)", 3:44, came before the original "가짜 기도", 3:47, credited in Korean, for a link 3:46.855 long.
 */
@RunWith(RobolectricTestRunner::class)
class MatcherTakeAsLongAsLinkTest {
    private val fake = FakeSpotify()

    private fun song(name: String, id: String, length: String, artist: String = LATIN_SINGER, album: String = "Album"): String {
        fun column(text: String) = """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$text"}]}}}"""
        return """{"musicResponsiveListItemRenderer":{"flexColumns":[${column(name)},${column("$artist • $album • $length")}],""" +
            """"playlistItemData":{"videoId":"$id"}}}"""
    }

    private fun page(rows: List<String>) =
        """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
            {"musicShelfRenderer":{"contents":[${rows.joinToString(",")}]}}]}}}}]}}}"""

    /**
     * Apple's US store has [TITLE] by [LATIN_SINGER], [lengthMs] long, under a name none of the rows has; the link says it's
     * [linkMs] long, 0 when it doesn't say. With [appleDown], no Apple store answers.
     */
    private fun lookup(
        songs: List<String>,
        lengthMs: Long = LINK_MS,
        linkMs: Long = lengthMs,
        appleDown: Boolean = false,
        artistId: Long? = ARTIST_ID,
        artistLookupFails: Boolean = false,
        krSearch: String = "",
        album: String? = null
    ): ExactMatcher.Lookup {
        val idField = artistId?.let { ""","artistId":$it""" }.orEmpty()
        val us = """{"trackId":7$idField,"trackName":"$TITLE","artistName":"$LATIN_SINGER","collectionName":"Album","trackTimeMillis":$lengthMs}"""
        val krArtist = """{"wrapperType":"artist","artistId":$ARTIST_ID,"artistName":"$LATIN_SINGER",""" +
            """"artistLinkUrl":"https://music.apple.com/kr/artist/${URLEncoder.encode(SINGER, "UTF-8")}/$ARTIST_ID?uo=4"}"""
        fake.handler = { request ->
            val url = request.url
            val store = url.queryParameter("country").orEmpty()
            val id = url.queryParameter("id")
            when {
                url.host == "itunes.apple.com" && appleDown -> throw IOException("Apple is down")
                url.host == "itunes.apple.com" && url.encodedPath == "/search" -> {
                    val body = when (store) {
                        "US" -> us
                        "KR" -> krSearch
                        else -> ""
                    }
                    FakeSpotify.html(request, """{"results":[$body]}""")
                }
                url.host == "itunes.apple.com" && url.encodedPath == "/lookup" && id == ARTIST_ID.toString() -> {
                    if (artistLookupFails) throw IOException("KR artist lookup failed")
                    FakeSpotify.html(request, """{"results":[${if (store == "KR") krArtist else ""}]}""")
                }
                url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                url.host == "api.deezer.com" -> FakeSpotify.html(request, """{"data":[]}""")
                else -> FakeSpotify.html(request, page(if (FakeSpotify.bodyOf(request).contains(VIDEOS)) emptyList() else songs))
            }
        }
        val matcher = ExactMatcher(fake.client(), "US")
        return runBlocking { matcher.lookup(MusicService.YOUTUBE_MUSIC, MusicMetadata(TITLE, LATIN_SINGER, lengthMs = linkMs, album = album)) }
    }

    private fun find(
        songs: List<String>,
        lengthMs: Long = LINK_MS,
        linkMs: Long = lengthMs,
        appleDown: Boolean = false,
        artistId: Long? = ARTIST_ID,
        artistLookupFails: Boolean = false,
        krSearch: String = "",
        album: String? = null
    ): String? = (lookup(songs, lengthMs, linkMs, appleDown, artistId, artistLookupFails, krSearch, album).match as? ExactMatcher.Match.Found)?.url

    private val prayer = song("A fake prayer (가짜 기도)", "prayer00000", "3:45", album = "Destiny")
    private val pray = song("A fake pray (가짜 기도)", "pray0000000", "3:44", album = "Love")
    private val original = song("가짜 기도", "original000", "3:47", artist = SINGER, album = "Golden")
    private val sameArtistOriginal = song("가짜 기도", "sameart0000", "3:47", artist = LATIN_SINGER, album = "Golden")

    @Test
    fun aTakeWithinASecondOfTheLinkOpensOverAnotherOfItsNameListedFirst() {
        assertEquals(WATCH + "sameart0000", find(listOf(prayer, pray, sameArtistOriginal), artistId = null))
        assertEquals(WATCH + "original000", find(listOf(prayer, pray, original)))
        assertEquals(WATCH + "original000", find(listOf(pray, prayer, original)))
        // Listed first, it opens too.
        assertEquals(WATCH + "original000", find(listOf(original, prayer, pray)))
        // Named the other way round, it shares the name all the same.
        assertEquals(WATCH + "original000", find(listOf(prayer, song("가짜 기도 (A fake prayer)", "original000", "3:47", artist = SINGER))))
        // An unplayable duplicate of the closer take listed ahead of it does not take its place.
        assertEquals(WATCH + "original000", find(listOf(prayer, song("가짜 기도", "", "3:47", artist = SINGER, album = "Golden"), original)))
    }

    @Test
    fun theFirstStillOpensWithinASecondOfTheLink() {
        // A second off may be a length shown rounded the other way: it says nothing against the first.
        assertEquals(WATCH + "prayer00000", find(listOf(song("A fake prayer (가짜 기도)", "prayer00000", "3:46"), original)))
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, original), lengthMs = 226_000))
        assertEquals(WATCH + "original000", find(listOf(prayer, original), lengthMs = 226_001))
        // Nor does a later take more than a second off too.
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, song("가짜 기도", "original000", "3:48", artist = SINGER))))
    }

    @Test
    fun aRowOfAnotherNameOrUnconfirmedArtistIsNoTakeOfTheFirst() {
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, song("다른 노래", "other000000", "3:47", artist = SINGER))))
        // Sharing a name in Latin letters alone, as a translation, is no proof either.
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, song("A fake prayer (다른 노래)", "other000000", "3:47"))))
        // Another artist with the same title and length is rejected unless Apple confirms the artist ID.
        val stranger = lookup(listOf(prayer, song("가짜 기도", "stranger000", "3:47", artist = "다른가수")))
        assertEquals(WATCH + "prayer00000", (stranger.match as? ExactMatcher.Match.Found)?.url)
        assertNull(stranger.retry)
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, original), artistId = null))
        val failed = lookup(listOf(prayer, original), artistLookupFails = true)
        assertEquals(WATCH + "prayer00000", (failed.match as? ExactMatcher.Match.Found)?.url)
        assertNotNull(failed.retry)
        // Unplayable rows, rejected conflicting takes, or different takes with the right length are skipped too.
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, song("가짜 기도", "", "3:47", artist = SINGER))))
        val conflictingKr = """{"trackId":999,"trackName":"가짜 기도","artistName":"$SINGER","collectionName":"Album (Live)","trackTimeMillis":227000}"""
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, original), krSearch = conflictingKr))
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, song("가짜 기도 (Live)", "live0000000", "3:47", artist = SINGER))))
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, song("가짜 기도 (From The First Take)", "rerec000000", "3:47", artist = SINGER))))
    }

    @Test
    fun aLiveAlbumsLinkOpensNoStudioSongInAnotherScript() {
        val studio = song("가짜 기도", "studio00000", "3:47")
        val onStage = song("가짜 노래", "onstage0000", "3:47", album = "Album (Live)")
        assertEquals(WATCH + "studio00000", find(listOf(studio)))
        assertNull(find(listOf(studio), album = "Album (Live)"))
        assertEquals(WATCH + "onstage0000", find(listOf(studio, onStage), album = "Album (Live)"))
    }

    @Test
    fun withoutTheLinksLengthOrAppleTheFirstStaysAsBefore() {
        assertEquals(WATCH + "prayer00000", find(listOf(prayer, pray, original), linkMs = 0))
        assertEquals(null, find(listOf(prayer, pray, original), appleDown = true))
    }

    private companion object {
        const val ARTIST_ID = 42L
        const val SINGER = "가짜가수"
        const val LATIN_SINGER = "Fake Singer"
        const val TITLE = "Fake Attempt"
        const val LINK_MS = 226_855L
        const val WATCH = "https://music.youtube.com/watch?v="
        const val VIDEOS = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="
    }
}
