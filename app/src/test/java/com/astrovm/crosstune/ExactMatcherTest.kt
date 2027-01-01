package com.astrovm.crosstune

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource

/** Runs under Robolectric for the real org.json implementation. */
@RunWith(RobolectricTestRunner::class)
class ExactMatcherTest {

    private val fake = FakeSpotify()
    private val song = MusicMetadata("Beyoncé Song", "Carly Rae Jepsen")

    private suspend fun artistAliases(name: String): Set<String> = if (name == "アーティスト") setOf(name, "Artist") else emptySet()
    private fun matcher(country: String = "AR") = ExactMatcher(fake.client(), country, artistAliases = ::artistAliases)

    private fun respond(json: String) {
        fake.handler = { request: Request -> FakeSpotify.html(request, json) }
    }

    @Test
    fun recordingLengthsUseTheExtremesRegardlessOfOrder() {
        assertFalse(hasSeveralRecordings(emptyList()))
        assertFalse(hasSeveralRecordings(listOf(245_000L)))
        val lengths = listOf(246_000L, 248_000L, 245_000L)
        assertFalse(hasSeveralRecordings(lengths))
        assertTrue(hasSeveralRecordings(lengths + 248_001L))
        assertTrue(hasSeveralRecordings(listOf(248_001L) + lengths))
    }

    @Test
    fun theDefaultAppleStoreNamesTheUsTrackWhenThePhoneHasNoCountry() = runBlocking {
        val link = MusicMetadata("Fake Song", "Band", lengthMs = 90_000)
        val native = youTubeMusicRow("偽の歌", "Band • Album • 1:30", videoId = "plain000000")
        namesAndTabs(songs = listOf(native), apple = mapOf("" to appleSong(link.title, link.artist, 90_000)))
        assertEquals("https://music.youtube.com/watch?v=plain000000", matcher("").find(MusicService.YOUTUBE_MUSIC, link))
        val searches = fake.requestedUrls.map { it.toHttpUrl() }.filter { it.host == "itunes.apple.com" && it.encodedPath == "/search" }
        assertNull(searches.first().queryParameter("country"))
    }

    @Test
    fun anUnnumberedTranslationCannotHideTheRequestedPart() = runBlocking {
        val link = MusicMetadata("Fake Song Pt.2", "Band", lengthMs = 90_000)
        val plain = youTubeMusicRow("偽の歌", "Band • Album • 1:30", videoId = "plain000000")
        val part = youTubeMusicRow("偽の歌 Ⅱ", "Band • Album • 1:30", videoId = "part2000000")
        val names = mapOf("JP" to appleSong("偽の歌", "Band", 90_000), "TW" to appleSong("偽の歌 Pt.2", "Band", 90_000))
        namesAndTabs(songs = listOf(plain, part), apple = mapOf("US" to appleSong(link.title, link.artist, 90_000)), elsewhere = names)
        assertEquals("https://music.youtube.com/watch?v=part2000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
    }

    @Test
    fun aLiveRowNamedOnlyByDeezerRulesOutGuessingByLength() = runBlocking {
        val link = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val live = youTubeMusicRow("Song", "Artist • Live at Budokan • 4:00", videoId = "live0000000")
        val other = youTubeMusicRow("別の歌", "アーティスト • Album • 4:00", videoId = "other000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        val artists = """[{"id":1,"name":"Artist"}]"""
        namesAndTabs(songs = listOf(other), deezer = track, deezerArtists = artists)
        assertEquals("https://music.youtube.com/watch?v=other000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
        namesAndTabs(songs = listOf(live, other), deezer = track, deezerArtists = artists)
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
    }

    @Test
    fun aTitleAndLengthAloneCannotNameAnArtistInAnotherScript() = runBlocking {
        val songs = listOf(youTubeMusicRow("Fake Song", "Other Band • Record • 1:30", videoId = "other000000"))
        val us = appleSong("Fake Song", "Other Band", 91_000)
        val artists = listOf("偽バンド", "가짜밴드", "假樂團")
        namesAndTabs(songs = songs, apple = mapOf("US" to us))
        assertEquals(List(artists.size) { null }, artists.map {
            matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Fake Song", it, lengthMs = 90_000))
        })
    }

    @Test
    fun aBlankOrSymbolArtistCannotOpenAnArbitraryArtistsSong() = runBlocking {
        val songs = listOf(youTubeMusicRow("Fake Song", "Other Band • Record • 1:30", videoId = "other000000"))
        val us = appleSong("Fake Song", "Other Band", 90_000)
        val jp = appleSong("Fake Song", "Other Band", 90_000)
        for (artist in listOf("", "   ", "!!!")) {
            namesAndTabs(songs = songs, apple = mapOf("US" to us), elsewhere = mapOf("JP" to jp))
            val match = matcher("US").lookFor(MusicService.YOUTUBE_MUSIC, MusicMetadata("Fake Song", artist, lengthMs = 90_000))
            assertEquals("artist='$artist'", ExactMatcher.Match.Missing, match)
            assertFalse("artist='$artist'", fake.requestedUrls.any { it.contains("/lookup?") })
        }
    }

    @Test
    fun aFailedRegionalLookupIsNotProofThatTheArtistIsMissing() = runBlocking {
        val song = MusicMetadata("Fake Song", "가짜밴드", lengthMs = 90_000)
        val row = youTubeMusicRow(song.title, "Fake Band • Record • 1:30", videoId = "right000000")
        namesAndTabs(songs = listOf(row), apple = mapOf("US" to appleSong(song.title, "Fake Band", 90_000)))
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.queryParameter("country") == "KR" && request.url.encodedPath == "/lookup") throw IOException("offline")
            answer(request)
        }
        assertEquals(ExactMatcher.Match.Failed, matcher("US").lookFor(MusicService.YOUTUBE_MUSIC, song))
        assertEquals(1, fake.requestedUrls.count { it.contains("/lookup?") && it.contains("country=KR") })
    }

    @Test
    fun aNativeSearchHitDoesNotReplaceAFailedRomanizedCredit() = runBlocking {
        val link = MusicMetadata("Fake Song", "가짜밴드", lengthMs = 90_000)
        val row = youTubeMusicRow(link.title, "Fake Band • Record • 1:30", videoId = "right000000")
        val us = JSONObject(appleSong(link.title, "Fake Band", 90_000)).put("artistId", 19)
        val home = appleSong(link.title, link.artist, 90_000, id = 8)
        suspend fun lookUp(translation: String, failedId: String): ExactMatcher.Match {
            val translated = if (translation.isEmpty()) "" else appleSong(link.title, translation, 90_000, id = 8)
            namesAndTabs(songs = listOf(row), apple = mapOf("US" to us.toString(), "KR" to home), elsewhere = mapOf("US" to translated))
            val answer = fake.handler
            fake.handler = { request ->
                if (request.url.queryParameter("id") == failedId && request.url.queryParameter("country") == "KR") throw IOException("offline")
                answer(request)
            }
            return matcher("US").lookFor(MusicService.YOUTUBE_MUSIC, link)
        }
        assertEquals(ExactMatcher.Match.Failed, lookUp("", "19"))
        assertEquals(ExactMatcher.Match.Failed, lookUp("Another Band", "19"))
        assertEquals(ExactMatcher.Match.Failed, lookUp("", "7"))
        assertEquals(ExactMatcher.Match.Missing, lookUp("", "none"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=right000000"), lookUp("Fake Band", "19"))
    }

    @Test
    fun aPartInEitherTitleRulesOutTheWholeRow() = runBlocking {
        val link = MusicMetadata("Fake Song", "Band", lengthMs = 90_000)
        val plain = youTubeMusicRow("偽の歌", "Band • Album • 1:30", videoId = "plain000000")
        val studio = appleSong(link.title, link.artist, 90_000, album = "Album")
        for (title in listOf("Fake Song - 偽の歌 Pt.2", "偽の歌 Pt.2 - Fake Song", "偽の歌 Part 2　Fake Song")) {
            val part = youTubeMusicRow(title, "Band • Album • 1:30", videoId = "part2000000")
            namesAndTabs(songs = listOf(part, plain), apple = mapOf("US" to studio))
            assertEquals(title, "https://music.youtube.com/watch?v=plain000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
            namesAndTabs(songs = listOf(part))
            assertNull(title, ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 }).find(MusicService.YOUTUBE_MUSIC, link))
        }
    }

    @Test
    fun aPlainSongInAnotherScriptDoesNotAddAPart() = runBlocking {
        val plain = youTubeMusicRow("偽の歌", "Band • Album • 1:30", videoId = "plain000000")
        val studio = appleSong("Fake Song", "Band", 90_000, album = "Album")
        val live = appleSong("Fake Song", "Band", 120_000, id = 8, album = "Live at Budokan")
        val links = listOf(null to studio, 90_000L to studio, 90_000L to "$studio,$live")
        val answers = listOf("Pt.2", "Part 2").flatMap { part ->
            val second = youTubeMusicRow("偽の歌 $part", "Band • Album • 1:30", videoId = "part2000000")
            links.map { (length, apple) ->
                namesAndTabs(songs = listOf(second, plain), apple = mapOf("US" to apple))
                matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Fake Song", "Band", lengthMs = length))
            }
        }
        assertEquals(List(6) { "https://music.youtube.com/watch?v=plain000000" }, answers)
    }

    @Test
    fun anotherWritingOfTheArtistCannotConfirmASongMoreThanTwiceAsLong() = runBlocking {
        val link = MusicMetadata("Fake Song", "Band", lengthMs = 90_000)
        val row = youTubeMusicRow(link.title, "Band • Album • 4:00", videoId = "long0000000")
        val longer = appleSong(link.title, link.artist, 240_000)
        val japan = appleSong(link.title, "バンド", 240_000)
        namesAndTabs(songs = listOf(row), apple = mapOf("US" to longer), elsewhere = mapOf("JP" to japan))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, link.copy(lengthMs = 119_999)))
        assertEquals("https://music.youtube.com/watch?v=long0000000",
            matcher("US").find(MusicService.YOUTUBE_MUSIC, link.copy(lengthMs = 120_000)))
    }

    @Test
    fun aPartAfterAFeaturedGuestStillNamesTheSongOnDeezer() = runBlocking {
        fun result(part: Int) = """{"title":"Song feat. Rae - Part $part","artist":{"name":"Alpha"},"link":"https://www.deezer.com/track/$part"}"""
        val link = MusicMetadata("Song feat. Rae - Part 1", "Alpha")
        respond("""{"data":[${result(2)},${result(1)}]}""")
        assertEquals("https://www.deezer.com/track/1", matcher().find(MusicService.DEEZER, link))
        respond("""{"data":[${result(2)}]}""")
        assertNull(matcher().find(MusicService.DEEZER, link))
    }

    @Test
    fun twoDifferentLeadsDoNotMatchOnDeezerOnTheStrengthOfTheirGuestAlone() = runBlocking {
        val link = MusicMetadata("Song", "Alpha featuring Bea")
        val other = """{"title":"Song","artist":{"name":"Beta feat. Bea"},"link":"https://www.deezer.com/track/2"}"""
        val same = """{"title":"Song","artist":{"name":"Alpha, Bea"},"link":"https://www.deezer.com/track/1"}"""
        respond("""{"data":[$other,$same]}""")
        assertEquals("https://www.deezer.com/track/1", matcher().find(MusicService.DEEZER, link))
        respond("""{"data":[$other]}""")
        assertNull(matcher().find(MusicService.DEEZER, link))
    }

    @Test
    fun aShortSongDoesNotOpenAMuchLongerNamesake() = runBlocking {
        val link = MusicMetadata("Fake Song", "Band", lengthMs = 90_000)
        val apple = appleSong(link.title, link.artist, 90_000)
        val long = youTubeMusicRow(link.title, "Band • Album • 4:00", videoId = "song0000000")
        val other = youTubeMusicRow("別の歌", "Band • Album • 4:01", videoId = "other000000")
        assertEquals(listOf(null, null), listOf(listOf(long), listOf(long, other)).map { rows ->
            namesAndTabs(songs = rows, apple = mapOf("US" to apple))
            matcher("US").find(MusicService.YOUTUBE_MUSIC, link)
        })
    }

    @Test
    fun onlyTheLinkedArtistCanConfirmARomanizedCredit() = runBlocking {
        val link = MusicMetadata("Fake Song", "偽バンド", lengthMs = 90_000)
        val row = youTubeMusicRow("Fake Song", "Fake Band • Record • 1:30", videoId = "right000000")
        val track = JSONObject(appleSong("Fake Song", "Fake Band", 90_000)).put("artistId", 19)
        val page = "https://music.apple.com/jp/artist/%E5%81%BD%E3%83%90%E3%83%B3%E3%83%89/19?uo=4"
        val found = "https://music.youtube.com/watch?v=right000000"
        suspend fun find(name: String, url: String = "", id: Int = 19): String? {
            namesAndTabs(songs = listOf(row), apple = mapOf("US" to track.toString()))
            val answer = fake.handler
            fake.handler = { request ->
                if (request.url.queryParameter("id") == "19" && request.url.queryParameter("country") == "JP") {
                    FakeSpotify.html(request, """{"results":[{"artistId":$id,"artistName":"$name","artistLinkUrl":"$url"}]}""")
                } else answer(request)
            }
            return matcher("US").find(MusicService.YOUTUBE_MUSIC, link)
        }
        assertEquals(found, find("偽バンド"))
        assertEquals(found, find("Fake Band", page))
        assertNull(find("Other", page, id = 20))
        assertNull(find("Other", page.replace("/19", "/20")))
        assertNull(find("Other", page.replace("music.apple.com", "example.org")))
        assertNull(find("Other", page.replace("/artist/", "/song/")))
        assertNull(find("Other", page.replace("%E5%81%BD", "other")))
        assertNull(find("Other", page.replace("/jp/", "/")))
        assertNull(find("Other"))
    }

    @Test
    fun aDifferentArtistCannotHideTheRightArtistLaterInTheStore() = runBlocking {
        val link = MusicMetadata("Fake Song", "偽バンド", lengthMs = 90_000)
        val other = appleSong("Fake Song", "Another Band", 90_000, id = 5)
        val right = appleSong("Fake Song", "Fake Band", 90_000)
        val rows = listOf(
            youTubeMusicRow("Fake Song", "Another Band • Record • 1:30", videoId = "other000000"),
            youTubeMusicRow("Fake Song", "Fake Band • Record • 1:30", videoId = "right000000")
        )
        val home = appleSong("偽の歌", "偽バンド", 90_000)
        namesAndTabs(songs = rows, apple = mapOf("US" to "$other,$right"), elsewhere = mapOf("JP" to home))
        assertEquals("https://music.youtube.com/watch?v=right000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
        val sameTitle = appleSong("Fake Song", "偽バンド", 90_000)
        namesAndTabs(songs = rows, apple = mapOf("US" to right), elsewhere = mapOf("JP" to sameTitle))
        assertEquals("https://music.youtube.com/watch?v=right000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, link.copy(lengthMs = null)))
        namesAndTabs(songs = rows, apple = mapOf("US" to other), elsewhere = mapOf("JP" to sameTitle))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, link.copy(lengthMs = null)))
        val noId = appleSong("Fake Song", "Fake Band", 90_000, id = 0)
        namesAndTabs(songs = rows, apple = mapOf("US" to noId), elsewhere = mapOf("JP" to sameTitle))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
        namesAndTabs(songs = rows, apple = mapOf("US" to right), elsewhere = mapOf("JP" to appleSong("Fake Song", "別の人", 90_000)))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
    }

    @Test
    fun aPlainLinkNeverNeedsThePickerToRuleOutAnotherPart() = runBlocking {
        val link = MusicMetadata("Fake Song", "Band", lengthMs = 90_000)
        for (title in listOf("偽の歌 Ⅱ", "偽の歌 (Pt.2)", "偽の歌 Part 3 (Remastered)", "Fake Song Pt.2")) {
            val row = youTubeMusicRow(title, "Band • Album • 1:30", videoId = "other000000")
            namesAndTabs(songs = listOf(row), apple = mapOf("US" to appleSong("Fake Song", "Band", 90_000)))
            assertNull(title, ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 }).find(MusicService.YOUTUBE_MUSIC, link))
        }
    }

    @Test
    fun aRadioEditStillFindsTheAlbumTakeUpToTwiceItsLength() = runBlocking {
        val link = MusicMetadata("Fake Song", "Band", lengthMs = 90_000)
        val first = youTubeMusicRow(link.title, "Band • Hits • 3:01", videoId = "other000000")
        val second = youTubeMusicRow(link.title, "Band • Album • 3:00", videoId = "right000000")
        namesAndTabs(songs = listOf(first, second))
        assertEquals("https://music.youtube.com/watch?v=right000000", matcher().find(MusicService.YOUTUBE_MUSIC, link))
        assertEquals("https://music.youtube.com/watch?v=other000000", matcher().find(MusicService.YOUTUBE_MUSIC, link.copy(lengthMs = null)))
        namesAndTabs(songs = listOf(first))
        assertNull(matcher().find(MusicService.YOUTUBE, link))
        val unknown = youTubeMusicRow(link.title, "Band • Album (Disco Version)", videoId = "other000000")
        namesAndTabs(songs = listOf(unknown, second))
        assertNull(matcher().find(MusicService.YOUTUBE_MUSIC, link))
    }

    @Test
    fun deezerCanResolveAnAlbumWhenAppleHasOnlyAnUnprovedArtistAlias() = runBlocking {
        val song = MusicMetadata("Totsuzen No Okurimono", "大貫妙子", lengthMs = 304_293)
        val concert = youTubeMusicRow("突然の贈りもの - Totsuzen No Okurimono", "Taeko Onuki • Symphonic Concert 2016 • 5:02", videoId = "concert0000")
        val studio = youTubeMusicRow("突然の贈りもの - Totsuzen No Okurimono", "Taeko Onuki • Mignonne • 5:05", videoId = "studio00000")
        val apple = appleSong("Totsuzen No Okurimono", "Taeko Onuki", 304_293, album = "Mignonne")
        val track = """[{"title":"Totsuzen No Okurimono","artist":{"id":1,"name":"Taeko Onuki"},"album":{"title":"Mignonne"},"duration":304}]"""
        namesAndTabs(songs = listOf(concert, studio), apple = mapOf("US" to apple), deezer = track,
            deezerArtists = """[{"id":1,"name":"Taeko Onuki"}]""")
        val matcher = ExactMatcher(fake.client(), "US", artistAliases = { setOf("大貫妙子", "Taeko Onuki") })
        assertEquals("https://music.youtube.com/watch?v=studio00000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
        assertTrue(fake.requestedUrls.any { it.toHttpUrl().host == "api.deezer.com" && it.toHttpUrl().encodedPath == "/search/artist" })
    }

    @Test
    fun directlyNamedRowsWithDifferentExplicitBadgesOpenTheEditionAppleNames() = runBlocking {
        val first = youTubeMusicRow("Song", "Artist • Studio • 4:00", videoId = "first000000")
        val explicit = JSONObject(youTubeMusicRow("Song", "Artist • Best • 4:00", videoId = "second00000"))
        explicit.getJSONObject("musicResponsiveListItemRenderer").put("badges", JSONArray().put(JSONObject().put("musicInlineBadgeRenderer",
            JSONObject().put("icon", JSONObject().put("iconType", "MUSIC_EXPLICIT_BADGE")))))
        val song = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        // Apple has no word on it, as main did: the first.
        namesAndTabs(songs = listOf(first, explicit.toString()))
        assertEquals("https://music.youtube.com/watch?v=first000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        val explicitAtApple = appleSong("Song", "Artist", 240_000).removeSuffix("}") + ""","trackExplicitness":"explicit"}"""
        namesAndTabs(songs = listOf(first, explicit.toString()), apple = mapOf("US" to explicitAtApple))
        assertEquals("https://music.youtube.com/watch?v=second00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun thePickerCanStillIdentifyAVideoNamedInAnotherScript() = runBlocking {
        val song = MusicMetadata("In My Lifetime", "レスリー・チャン", lengthMs = 263_760)
        val other = youTubeMusicRow("In My Lifetime", "JAŸ-Z • 890K views • 4:29", videoId = "other000000")
        val own = youTubeMusicRow("今生今世", "Leslie Cheung • 13M views • 4:18", videoId = "own00000000")
        namesAndTabs(videos = listOf(other, own))
        val answer = fake.handler
        fake.handler = { request -> if (request.url.host == "itunes.apple.com") throw IOException("offline") else answer(request) }
        val matcher = ExactMatcher(fake.client(), "US", pick = { _, rows, videos -> if (videos) rows.indexOfFirst { it.startsWith("今生今世") } else null })
        assertEquals("https://music.youtube.com/watch?v=own00000000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun thePickerCanIdentifyACreditWrittenInTwoScriptsWhenAppleIsDown() = runBlocking {
        val song = MusicMetadata("Because of Love", "陳奕迅 & フェイ・ウォン", lengthMs = 216_893)
        val row = youTubeMusicRow("因為愛情 - Because Of Love", "Eason Chan & 王菲 • Stranger Under My Skin • 3:37", videoId = "duet0000000")
        namesAndTabs(songs = listOf(row))
        val answer = fake.handler
        fake.handler = { request -> if (request.url.host == "itunes.apple.com") throw IOException("offline") else answer(request) }
        val matcher = ExactMatcher(fake.client(), "US", pick = { _, rows, videos -> if (videos) null else rows.indexOfFirst { it.startsWith("因為愛情") } })
        assertEquals("https://music.youtube.com/watch?v=duet0000000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
    }

    /** Issue #1302: the picker's song is held to the nearest of the catalog's lengths, not to each of them. */
    @Test
    fun thePickedSongIsHeldToTheNearestCatalogLength() = runBlocking {
        val song = MusicMetadata("Because of Love", "陳奕迅 & フェイ・ウォン", lengthMs = 216_893)
        val row = youTubeMusicRow("因為愛情 - Because Of Love", "Eason Chan & 王菲 • Stranger Under My Skin • 3:37", videoId = "duet0000000")
        val editions = appleSong(song.title, song.artist, 216_893, id = 1, album = "Stranger Under My Skin") + "," +
            appleSong(song.title, song.artist, 300_000, id = 2, album = "Live in Hong Kong")
        val matcher = ExactMatcher(fake.client(), "US", pick = { _, rows, videos -> if (videos) null else rows.indexOfFirst { it.startsWith("因為愛情") } })
        namesAndTabs(songs = listOf(row), apple = mapOf("US" to editions))
        assertEquals("https://music.youtube.com/watch?v=duet0000000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
        // Far from both, it isn't taken.
        namesAndTabs(songs = listOf(row.replace("3:37", "4:20")), apple = mapOf("US" to editions))
        assertNull(matcher.find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = null)))
    }

    @Test
    fun thePickerCanNameDirectlyTitledEditionsWhenAppleIsDown() = runBlocking {
        val song = MusicMetadata("Lisa", "デヴィッド・サンボーン", lengthMs = 273_094)
        val first = youTubeMusicRow("Lisa", "David Sanborn • Hideaway • 4:34", videoId = "first000000")
        val second = youTubeMusicRow("Lisa", "David Sanborn • Inside • 4:33", videoId = "second00000")
        namesAndTabs(songs = listOf(first, second))
        val answer = fake.handler
        fake.handler = { request -> if (request.url.host == "itunes.apple.com") throw IOException("offline") else answer(request) }
        val matcher = ExactMatcher(fake.client(), "US", pick = { _, rows, videos ->
            if (videos) null else rows.indexOfFirst { it.startsWith("Lisa | David Sanborn") }
        })
        assertEquals("https://music.youtube.com/watch?v=first000000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun directlyNamedRowsUseTheFirstWhenAppleNamesTheArtistOtherwise() = runBlocking {
        val song = MusicMetadata("Lisa", "デヴィッド・サンボーン", lengthMs = 273_094)
        val first = youTubeMusicRow("Lisa", "David Sanborn • Hideaway • 4:34", videoId = "first000000")
        val second = youTubeMusicRow("Lisa", "David Sanborn • Inside • 4:33", videoId = "second00000")
        val apple = appleSong("Lisa", "David Sanborn", 272_827, id = 358057405, album = "Hideaway") + "," +
            appleSong("Lisa", "David Sanborn", 273_094, id = 358057405, album = "Hideaway")
        namesAndTabs(songs = listOf(first, second), apple = mapOf("US" to apple),
            elsewhere = mapOf("JP" to appleSong("Lisa", song.artist, 273_094, id = 358057405)))
        assertEquals("https://music.youtube.com/watch?v=first000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun directlyNamedStudioRowsWithDifferentAlbumsUseTheFirst() = runBlocking {
        val first = youTubeMusicRow("Song", "Artist • Best • 4:00", videoId = "best0000000")
        val second = youTubeMusicRow("Song", "Artist • Studio • 4:00", videoId = "studio00000")
        namesAndTabs(songs = listOf(first, second))
        assertEquals("https://music.youtube.com/watch?v=best0000000", matcher("US").find(MusicService.YOUTUBE_MUSIC,
            MusicMetadata("Song", "Artist", lengthMs = 240_000)))
    }

    @Test
    fun aSourceAlbumDistinguishesDirectlyNamedRecordings() = runBlocking {
        val best = youTubeMusicRow("Song", "Artist • Best • 4:00", videoId = "best0000000")
        val studio = youTubeMusicRow("Song", "Artist • Studio • 4:00", videoId = "studio00000")
        namesAndTabs(songs = listOf(best, studio))
        val song = MusicMetadata("Song", "Artist", lengthMs = 240_000, album = "Studio")
        assertEquals("https://music.youtube.com/watch?v=studio00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    /** A row can come with its artist alone, no album or length after it. It is on no album the link names. */
    @Test
    fun aRowWhoseAlbumIsUnsaidIsOnNoNamedAlbum() = runBlocking {
        fun watch(id: String) = "https://music.youtube.com/watch?v=$id"
        val best = youTubeMusicRow("Song", "Artist • Best • 4:00", videoId = "best0000000")
        val studio = youTubeMusicRow("Song", "Artist • Studio • 4:00", videoId = "studio00000")
        val bare = youTubeMusicRow("Song", "Artist", videoId = "bare0000000")
        namesAndTabs(songs = listOf(bare, best, studio))
        assertEquals(watch("studio00000"), matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Artist", lengthMs = 240_000, album = "Studio")))
        // Nor does a live name pick between a live album's row and one that doesn't say its album.
        val live = MusicMetadata("Song (Live)", "Artist")
        val budokan = youTubeMusicRow(live.title, "Artist • Live at Budokan • 4:00", videoId = "budokan0000")
        namesAndTabs(songs = listOf(budokan))
        assertEquals(watch("budokan0000"), matcher("US").find(MusicService.YOUTUBE_MUSIC, live))
        namesAndTabs(songs = listOf(budokan, youTubeMusicRow(live.title, "Artist", videoId = "bare0000000")))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, live))
    }

    @Test
    fun aLiveSourceCanChooseTheLiveAlbumBesideAStudioRow() = runBlocking {
        val song = MusicMetadata("Song (Live)", "アーティスト", lengthMs = 90_000)
        val studio = youTubeMusicRow("別名", "アーティスト • Studio • 1:30", videoId = "studio00000")
        val live = youTubeMusicRow("別名", "アーティスト • Live at Budokan • 1:30", videoId = "live0000000")
        for (rows in listOf(listOf(studio, live), listOf(live, studio))) {
            namesAndTabs(songs = rows, apple = mapOf("US" to appleSong("Song (Live)", "アーティスト", 90_000, album = "Live at Budokan")))
            assertEquals("https://music.youtube.com/watch?v=live0000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aLiveAlbumOnAppleExcusesOnlyALiveRowNotAKaraokeOne() = runBlocking {
        // Issue #1447: Apple has the song on a live album, which says the song may be a live take, never a karaoke one.
        val plain = MusicMetadata("Song", "Artist", lengthMs = 90_000)
        val onLiveAlbum = mapOf("US" to appleSong("Song", "Artist", 90_000, album = "Live at Budokan"))
        fun find(row: String, song: MusicMetadata = plain, apple: Map<String, String> = onLiveAlbum): String? {
            namesAndTabs(songs = listOf(row), apple = apple)
            return runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) }
        }
        assertNull(find(youTubeMusicRow("Song (カラオケ)", "Artist • Song • 1:30", videoId = "karaoke0000")))
        // A karaoke album Apple has it on does say the karaoke take.
        val onKaraokeAlbum = mapOf("US" to appleSong("Song", "Artist", 90_000, album = "Song (カラオケ)"))
        assertEquals(
            "https://music.youtube.com/watch?v=karaoke0000",
            find(youTubeMusicRow("Song (カラオケ)", "Artist • Song • 1:30", videoId = "karaoke0000"), apple = onKaraokeAlbum)
        )
        // So is a karaoke row in another script, but the live album still excuses a live one there, a live link still opens its live
        // row, and a plain row is still the song.
        assertNull(find(youTubeMusicRow("ソング (カラオケ)", "Artist • ソング • 1:30", videoId = "karaoke0000")))
        assertEquals("https://music.youtube.com/watch?v=live0000000", find(youTubeMusicRow("ソング (ライブ)", "Artist • ソング • 1:30", videoId = "live0000000")))
        // An unplugged concert album's own "(Unplugged)" tag is the live take, not a conflicting take, while a remix tag still conflicts.
        assertEquals("https://music.youtube.com/watch?v=live0000000", find(youTubeMusicRow("ソング", "Artist • Quiet Rooms (Unplugged) • 1:30", videoId = "live0000000")))
        assertNull(find(youTubeMusicRow("ソング (ライブ)", "Artist • Quiet Rooms (Unplugged) [Remix] • 1:30", videoId = "live0000000")))
        assertEquals(
            "https://music.youtube.com/watch?v=live0000000",
            find(youTubeMusicRow("Song (Live)", "Artist • Live at Budokan • 1:30", videoId = "live0000000"), song = MusicMetadata("Song (Live)", "Artist", lengthMs = 90_000),
                apple = mapOf("US" to appleSong("Song (Live)", "Artist", 90_000, album = "Live at Budokan")))
        )
        assertEquals("https://music.youtube.com/watch?v=plain000000", find(youTubeMusicRow("Song", "Artist • Song • 1:30", videoId = "plain000000")))
    }

    @Test
    fun anAppleNameExcusesOnlyTheTakeItSays() {
        // Like the live album above: Apple naming the song "Song (Live)" says it may be a live take, never a karaoke one.
        fun find(row: String, apple: String, song: MusicMetadata = MusicMetadata("Song (Live)", "Artist", lengthMs = 90_000)): String? {
            namesAndTabs(songs = listOf(row), apple = mapOf("US" to appleSong(apple, "Artist", 90_000, album = "Album")))
            return runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) }
        }
        fun url(id: String) = "https://music.youtube.com/watch?v=$id"
        val karaoke = youTubeMusicRow("ソング (カラオケ)", "Artist • ソング • 1:30", videoId = "karaoke0000")
        val live = youTubeMusicRow("ソング (ライブ)", "Artist • ソング • 1:30", videoId = "live0000000")
        assertNull(find(karaoke, "Song (Live)"))
        // A name that says karaoke excuses the karaoke row, and one that says live, in a tag or after a colon, the live row.
        assertEquals(url("karaoke0000"), find(karaoke, "Song (カラオケ)", song = MusicMetadata("Song (カラオケ)", "Artist", lengthMs = 90_000)))
        assertEquals(url("live0000000"), find(live, "Song (Live)"))
        assertEquals(url("live0000000"), find(live, "Song: Live", song = MusicMetadata("Song: Live", "Artist", lengthMs = 90_000)))
        // A version Takes has no tag for, "Acústico", still says another take.
        val acoustic = youTubeMusicRow("ソング (Acoustic)", "Artist • ソング • 1:30", videoId = "acoustic000")
        assertEquals(url("acoustic000"), find(acoustic, "Song (Acústico)", song = MusicMetadata("Song (Acústico)", "Artist", lengthMs = 90_000)))
    }

    @Test
    fun aLiveSongAsLongOnTwoAlbumsIsOneRecording() = runBlocking {
        // Both titles say the row is live. A concert's song is on its own album and on collections, and either row is it.
        val title = "Song (Live from Budokan)"
        val song = MusicMetadata(title, "Artist", lengthMs = 90_000)
        val studio = youTubeMusicRow(title, "Artist • Hits • 1:30", videoId = "studio00000")
        val live = youTubeMusicRow(title, "Artist • Live at Budokan • 1:30", videoId = "budokan0000")
        for (rows in listOf(listOf(live, studio), listOf(studio, live))) {
            namesAndTabs(songs = rows, apple = mapOf("US" to appleSong(title, "Artist", 90_000, album = "Album")))
            val first = if (rows.first() == live) "budokan0000" else "studio00000"
            assertEquals("https://music.youtube.com/watch?v=$first", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
            assertEquals("https://music.youtube.com/watch?v=budokan0000",
                matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(album = "Live at Budokan")))
            // With no length in the link, neither row has better evidence.
            assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = null)))
        }
        val sameRecording = youTubeMusicRow(title, "Artist • Hits • 1:30", videoId = "budokan0000")
        namesAndTabs(songs = listOf(sameRecording, live), apple = mapOf("US" to appleSong(title, "Artist", 90_000, album = "Album")))
        assertEquals("https://music.youtube.com/watch?v=budokan0000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))

        // Different uploads on one album are not competing live releases. Both fit the song's length.
        val sameAlbum = youTubeMusicRow(title, "Artist • Hits • 1:31", videoId = "samealbum00")
        namesAndTabs(songs = listOf(studio, sameAlbum), apple = mapOf("US" to appleSong(title, "Artist", 90_000, album = "Album")))
        assertEquals("https://music.youtube.com/watch?v=studio00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aSongNamedOnlyALiveWordIsNoLiveTake() = runBlocking {
        // "Vivo" and "Directo" are the songs' names, so neither row is live, and the first opens, as on main.
        for (title in listOf("Vivo", "Directo")) {
            val song = MusicMetadata(title, "Artist", album = "Estudio", lengthMs = 90_000)
            val hits = youTubeMusicRow(title, "Artist • Grandes Exitos • 1:30", videoId = "hits0000000")
            val deluxe = youTubeMusicRow(title, "Artist • $title Deluxe • 1:30", videoId = "deluxe00000")
            namesAndTabs(songs = listOf(hits, deluxe), apple = mapOf("US" to appleSong(title, "Artist", 90_000, album = "Estudio")))
            assertEquals(title, "https://music.youtube.com/watch?v=hits0000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aLiveAlbumDoesNotExcuseARowThatAlsoSaysAnotherTake() = runBlocking {
        val song = MusicMetadata("Song", "Artist", lengthMs = 90_000)
        val apple = mapOf("US" to appleSong("Song", "Artist", 90_000, album = "Live at Budokan"))
        for (title in listOf("ソング (Live) [Karaoke]", "ソング (Live Karaoke)", "ソング (Live Remix)")) {
            namesAndTabs(songs = listOf(youTubeMusicRow(title, "Artist • ソング • 1:30", videoId = "other000000")), apple = apple)
            assertNull(title, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aLiveNameDoesNotExcuseAKaraokeAlbum() = runBlocking {
        val title = "Song «Live»"
        val song = MusicMetadata(title, "Artist", lengthMs = 90_000)
        val apple = mapOf("US" to appleSong(title, "Artist", 90_000, album = "Live at Budokan"))
        for ((album, expected) in listOf("Karaoke Picks" to null, "Live at Budokan (Remix)" to null,
            "Live at Budokan" to "https://music.youtube.com/watch?v=take0000000")) {
            namesAndTabs(songs = listOf(youTubeMusicRow("曲 (Live from Budokan)", "Artist • $album • 1:30", videoId = "take0000000")), apple = apple)
            assertEquals(album, expected, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
        namesAndTabs(songs = listOf(youTubeMusicRow("Song (Live)", "Artist • Karaoke Picks • 1:30", videoId = "take0000000")),
            apple = mapOf("US" to appleSong("Song", "Artist", 90_000, album = "Live at Budokan")))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Artist", lengthMs = 90_000)))
    }

    @Test
    fun aLocalizedAppleLiveNameDoesNotExcuseKaraoke() = runBlocking {
        val song = MusicMetadata("Song", "Artist", lengthMs = 90_000)
        val apple = mapOf("US" to appleSong("Song", "Artist", 90_000, album = "Album"))
        val karaoke = youTubeMusicRow("ソング (カラオケ)", "Artist • ソング • 1:30", videoId = "karaoke0000")
        val live = youTubeMusicRow("ソング (ライブ)", "Artist • ソング • 1:30", videoId = "live0000000")
        for (note in listOf("ライブ", "Live Session", "En Directo", "Live Concert")) {
            val local = mapOf("JP" to appleSong("歌 ($note)", "Artist", 90_000, album = "Other"))
            namesAndTabs(songs = listOf(karaoke), apple = apple, elsewhere = local)
            assertNull(note, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
            namesAndTabs(songs = listOf(live), apple = apple, elsewhere = local)
            assertEquals(note, "https://music.youtube.com/watch?v=live0000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun anUpgradeLooksUpOldCacheEntriesAgain() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            val stale = "https://music.youtube.com/watch?v=karaoke0000"
            val fresh = "https://music.youtube.com/watch?v=studio00000"
            val previous = SONG_MATCH_VERSION - 1
            // Entries kept at the previous matcher version are looked up again; current ones stay cached.
            cache.put("find@$previous|YOUTUBE_MUSIC|TRACK|Song|Artist|", stale)
            cache.put("find@$ALBUM_MATCH_VERSION|YOUTUBE_MUSIC|ALBUM|Album|Artist|", "https://music.youtube.com/browse/album")
            cache.put("find@$previous|YOUTUBE|TRACK|Song|Artist|", "https://www.youtube.com/watch?v=karaoke0000")
            cache.put("find@$SONG_MATCH_VERSION|DEEZER|TRACK|Song|Artist|", "https://www.deezer.com/track/1")
            val matcher = ExactMatcher(fake.client(), "US", Dispatchers.Unconfined, cache)
            namesAndTabs(songs = listOf(youTubeMusicRow("Song", "Artist • Studio • 1:30", videoId = "studio00000")))
            val song = MusicMetadata("Song", "Artist")
            assertEquals(fresh, matcher.find(MusicService.YOUTUBE_MUSIC, song))
            assertEquals("https://www.youtube.com/watch?v=studio00000", matcher.find(MusicService.YOUTUBE, song))
            fake.handler = { error("The new and current answers should be cached") }
            assertEquals(fresh, matcher.find(MusicService.YOUTUBE_MUSIC, song))
            assertEquals("https://www.youtube.com/watch?v=studio00000", matcher.find(MusicService.YOUTUBE, song))
            assertEquals("https://music.youtube.com/browse/album", matcher.find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Album", "Artist", ItemType.ALBUM)))
            assertEquals("https://www.deezer.com/track/1", matcher.find(MusicService.DEEZER, song))
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun studioBesideLive() = listOf(
        youTubeMusicRow("歌", "Artist • Live at Budokan • 1:30", videoId = "budokan0000"), youTubeMusicRow("歌", "Artist • Hits • 1:30", videoId = "studio00000")
    )

    @Test
    fun noAlbumOfApplesPicksTheStudioRowBesideALiveOne() = runBlocking {
        // Apple has several lengths but no single album or primary length, so neither listed row has better evidence.
        // Taiwan's store, which could name the song, didn't answer.
        val title = "Song"
        val editions = listOf(
            appleSong(title, "Artist", 0, album = "Album"),
            appleSong(title, "Artist", 90_000, id = 8, album = "Album 2"),
            appleSong(title, "Artist", 95_000, id = 9, album = "Album 3")
        ).joinToString(",")
        namesAndTabs(songs = studioBesideLive(), apple = mapOf("US" to editions), elsewhere = mapOf("JP" to appleSong("歌", "Artist", 0, album = "Album")),
            failing = setOf("TW"))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, "Artist")))
    }

    @Test
    fun aLiveAlbumOfApplesKeepsTheLiveRowOverTheStudioOne() = runBlocking {
        // Apple's album for the song is a live one no row is on: the live row as long as it opens, not the studio row beside it.
        val rows = listOf(
            youTubeMusicRow("Song", "Artist • Live at Budokan • 1:30", videoId = "budokan0000"), youTubeMusicRow("Song", "Artist • Hits • 1:30", videoId = "studio00000")
        )
        namesAndTabs(songs = rows, apple = mapOf("US" to appleSong("Song", "Artist", 90_000, album = "Live in Tokyo")))
        assertEquals("https://music.youtube.com/watch?v=budokan0000", matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Artist", lengthMs = 90_000)))
    }

    @Test
    fun aStoreNamingTheLiveTakeKeepsTheStudioRowUnproved() = runBlocking {
        // Taiwan's store names the song "歌 (ライブ)", a live take, and Hong Kong's didn't answer: the studio row isn't proved.
        val stores = mapOf("JP" to appleSong("歌", "Artist", 0, album = "Album"), "TW" to appleSong("歌 (ライブ)", "Artist", 0, album = "Album"))
        namesAndTabs(songs = studioBesideLive(), apple = mapOf("US" to appleSong("Song", "Artist", 0, album = "Album")), elsewhere = stores, failing = setOf("HK"))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Artist")))
    }

    @Test
    fun severalAppleRecordingsKeepSameNamedStudioAndLiveRowsAmbiguous() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 90_000)
        val studio = youTubeMusicRow("別名", "アーティスト • Studio • 1:30", videoId = "studio00000")
        val live = youTubeMusicRow("別名", "アーティスト • Live at Budokan • 1:30", videoId = "live0000000")
        val editions = appleSong("Song", "アーティスト", 90_000, album = "Studio") + "," +
            appleSong("Song", "アーティスト", 240_000, id = 8, album = "Live at Budokan")
        // A best-of album is no surer: with the live row out, it's the only row of its name left, which proves no release alike.
        val best = youTubeMusicRow("別名", "アーティスト • Best Hits • 1:30", videoId = "studio00000")
        for (rows in listOf(listOf(studio, live), listOf(live, studio), listOf(best, live), listOf(live, best))) {
            namesAndTabs(songs = rows, apple = mapOf("US" to editions))
            assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun anIneligibleLiveAlbumDoesNotHideTheStudioRecording() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 90_000)
        val studio = youTubeMusicRow("別名", "アーティスト • Studio • 1:30", videoId = "studio00000")
        val live = youTubeMusicRow("別名", "アーティスト • Live at Budokan • 1:30", videoId = "live0000000")
        for (rows in listOf(listOf(studio, live), listOf(live, studio))) {
            namesAndTabs(songs = rows, apple = mapOf("US" to appleSong("Song", "アーティスト", 90_000, album = "Studio")))
            assertEquals("https://music.youtube.com/watch?v=studio00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun anOffLengthKnownSongDoesNotFallBackToAnUnprovedFanUpload() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 243_000)
        val row = youTubeMusicRow("別名", "アーティスト • Album • 3:59", videoId = "original000")
        val fan = youTubeMusicRow("アーティスト - 別名", "Fan • 1M views • 3:59", videoId = "fan00000000")
        val editions = appleSong("Song", "アーティスト", 243_000) + "," + appleSong("Song", "アーティスト", 239_000, album = "Single Edit", id = 8)
        namesAndTabs(songs = listOf(row), videos = listOf(fan), apple = mapOf("US" to editions),
            elsewhere = mapOf("JP" to appleSong("別名", "アーティスト", 243_000)))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun theOnlyListedEditionOfTheSongsNameOpensAsMainDidButNoOtherName() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val editions = appleSong("Song", "アーティスト", 240_000) + "," + appleSong("Song", "アーティスト", 90_000, id = 8)
        for ((title, expected) in listOf("Song" to "https://music.youtube.com/watch?v=short000000", "別名" to null)) {
            val short = youTubeMusicRow(title, "アーティスト • Studio • 1:30", videoId = "short000000")
            namesAndTabs(songs = listOf(short), apple = mapOf("US" to editions))
            val matcher = ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 })
            assertEquals(title, expected, matcher.find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun anAppleAlbumNamedForAnUnpluggedConcertExcusesItsLiveRow() = runBlocking {
        // A plain link's song is only on Apple's live album: the picker may open the live row of it, as for "(Live)". Whatever
        // show's name comes before "Unplugged" in the album's tag, it's that concert (Issue #1582); a studio album only named
        // with the word is not, nor is an unplugged karaoke album.
        val song = MusicMetadata("Quiet Rooms", "Band", lengthMs = 90_000)
        val live = "https://music.youtube.com/watch?v=live0000000"
        val albums = listOf(
            "Quiet Rooms (MTV Unplugged)" to live, "Quiet Rooms (Unplugged in New York)" to live, "Quiet Rooms (Live & Unplugged)" to live,
            "Quiet Rooms - Unplugged (Deluxe)" to live, "Quiet Rooms (Unplugged) [Deluxe]" to live, "Quiet Rooms (Unplugged)" to live,
            "Quiet Rooms (Live)" to live, "Unplugged Hearts" to null, "Unplugged Hearts (Deluxe)" to null, "Quiet Rooms (Karaoke Unplugged)" to null
        )
        for ((album, expected) in albums) {
            namesAndTabs(songs = listOf(youTubeMusicRow("Quiet Rooms (Live)", "Band • $album • 1:30", videoId = "live0000000")),
                apple = mapOf("US" to appleSong("Quiet Rooms", "Band", 90_000, album = album)))
            assertEquals(album, expected, ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 }).find(MusicService.YOUTUBE_MUSIC, song))
            // Without the picker, the live tag still isn't the plain link's song.
            assertNull(album, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun anAlbumNamedForAnUnpluggedConcertIsLiveWhereverItsNameIsRead() = runBlocking {
        val studio = "https://music.youtube.com/watch?v=studio00000"
        val live = "https://music.youtube.com/watch?v=live0000000"
        for ((album, expected) in listOf("Quiet Rooms (MTV Unplugged)" to studio, "Unplugged Hearts" to live)) {
            // A row on the concert's album is its live take, though its own name says nothing: a studio link opens the studio row.
            val rows = listOf(
                youTubeMusicRow("Quiet Rooms", "Band • $album • 1:30", videoId = "live0000000"),
                youTubeMusicRow("Quiet Rooms", "Band • Quiet Rooms • 1:30", videoId = "studio00000")
            )
            namesAndTabs(songs = rows)
            assertEquals(album, expected, matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Quiet Rooms", "Band")))
        }
        for ((album, expected) in listOf("Quiet Rooms (Live)" to live, "Quiet Rooms (MTV Unplugged)" to live, "Unplugged Hearts" to studio)) {
            // A link that names the concert's album, as Spotify's and Deezer's do, is its live take, as one on "(Live)" is.
            val rows = listOf(
                youTubeMusicRow("Quiet Rooms", "Band • Quiet Rooms • 1:30", videoId = "studio00000"),
                youTubeMusicRow("Quiet Rooms", "Band • Rooms (Live) • 1:30", videoId = "live0000000")
            )
            namesAndTabs(songs = rows)
            assertEquals(album, expected, matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Quiet Rooms", "Band", album = album)))
        }
    }

    @Test
    fun aConcertAlbumOneStoreTagsAndAnotherNamesUntaggedIsLiveOnBoth() = runBlocking {
        // One store tags the concert's album, the other names it "MTV Unplugged": both are the concert (Issue #1609), so the
        // concert's row opens whichever comes first, where reading only the tag opened the studio row or nothing.
        val studio = youTubeMusicRow("Quiet Rooms", "Band • Quiet Rooms • 1:30", videoId = "studio00000")
        val live = "https://music.youtube.com/watch?v=live0000000"
        for (untagged in listOf("MTV Unplugged", "Unplugged", "MTV Unplugged in New York", "Unplugged in Tokyo")) {
            // The link and Apple name it untagged; YouTube Music tags its row's album.
            val tagged = youTubeMusicRow("Quiet Rooms", "Band • Quiet Rooms (MTV Unplugged) • 1:30", videoId = "live0000000")
            val link = MusicMetadata("Quiet Rooms", "Band", album = untagged)
            for (rows in listOf(listOf(tagged, studio), listOf(studio, tagged))) {
                namesAndTabs(songs = rows, apple = mapOf("US" to appleSong("Quiet Rooms", "Band", 90_000, album = untagged)))
                assertEquals("$untagged ${rows.first() === studio}", live, matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
            }
            // The link and Apple tag it; YouTube Music names its row's album untagged.
            val concert = youTubeMusicRow("Quiet Rooms", "Band • $untagged • 1:30", videoId = "live0000000")
            val tagging = MusicMetadata("Quiet Rooms", "Band", album = "Quiet Rooms (MTV Unplugged)")
            for (rows in listOf(listOf(concert, studio), listOf(studio, concert))) {
                namesAndTabs(songs = rows, apple = mapOf("US" to appleSong("Quiet Rooms", "Band", 90_000, album = "Quiet Rooms (MTV Unplugged)")))
                assertEquals("tagged, $untagged ${rows.first() === studio}", live, matcher("US").find(MusicService.YOUTUBE_MUSIC, tagging))
            }
        }
    }

    @Test
    fun aLiveLinkOpensTheConcertsRowNotItsKaraokeOrRemix() = runBlocking {
        // An album of the concert's karaoke or remix is that take's, not the concert's (PR #1590's review), whichever row is first.
        // The link's own album names neither row's, so it can't pick one by its album.
        val link = MusicMetadata("Quiet Rooms", "Band", album = "Live at the Roundhouse")
        val concert = youTubeMusicRow("Quiet Rooms", "Band • Quiet Rooms (MTV Unplugged) • 1:30", videoId = "live0000000")
        for (other in listOf("Quiet Rooms (MTV Unplugged) [Remix]", "Quiet Rooms [MTV Unplugged] (Karaoke Version)", "Quiet Rooms (MTV Unplugged) (Instrumental)")) {
            val take = youTubeMusicRow("Quiet Rooms", "Band • $other • 1:30", videoId = "other000000")
            for (rows in listOf(listOf(take, concert), listOf(concert, take))) {
                namesAndTabs(songs = rows)
                assertEquals("$other ${rows.first() === take}", "https://music.youtube.com/watch?v=live0000000",
                    matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
            }
        }
    }

    @Test
    fun anotherScriptRowsMustFitTheSourceLengthInEitherOrder() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val short = youTubeMusicRow("別名", "アーティスト • Studio • 1:30", videoId = "short000000")
        val right = youTubeMusicRow("別名", "アーティスト • Studio • 4:00", videoId = "right000000")
        val untimed = youTubeMusicRow("別名", "アーティスト • Studio", videoId = "untimed0000")
        val editions = listOf(240_000L, 90_000L).mapIndexed { i, length -> appleSong("Song", "アーティスト", length, id = 7L + i) }.joinToString(",")
        for (rows in listOf(listOf(short, right), listOf(right, short))) {
            namesAndTabs(songs = rows, apple = mapOf("US" to editions))
            assertEquals("https://music.youtube.com/watch?v=right000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
        for (rows in listOf(listOf(untimed, right), listOf(right, untimed))) {
            namesAndTabs(songs = rows, apple = mapOf("US" to editions))
            assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun anUnexpectedCandidateFailureDoesNotLoseTheDeezerSong() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val candidate = youTubeMusicRow("別曲", "アーティスト • Album • 4:00", videoId = "other000000")
        val deezerRow = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(candidate, deezerRow), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)),
            deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val answer = fake.handler
        fake.handler = { request ->
            val response = answer(request)
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別曲 アーティスト") {
                val broken = object : ForwardingSource(response.body.source()) {
                    override fun read(sink: Buffer, byteCount: Long): Long = throw IllegalStateException("broken candidate")
                }
                response.newBuilder().body(broken.buffer().asResponseBody(response.body.contentType())).build()
            } else response
        }
        val finder = ExactMatcher(fake.client(), "US", timeoutMs = 30_000, artistAliases = ::artistAliases)
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=original000", lasting = false),
            withTimeoutOrNull(5_000) { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun prestoFindsAnAlbumByItsTitleAndArtist() = runBlocking {
        respond(prestoSearchFixture("jazz-shorter"))
        val album = MusicMetadata("Speak No Evil", "Wayne Shorter", ItemType.ALBUM)
        assertEquals("https://streaming.prestomusic.com/album/8038751", matcher().find(MusicService.PRESTO_MUSIC, album))
        val request = fake.requestedUrls.single().toHttpUrl()
        assertEquals("ajax-www.prestomusic.com", request.host)
        assertEquals("/api/app/6/explore/search", request.encodedPath)
        assertEquals("Speak No Evil Wayne Shorter", request.queryParameter("search"))
        assertEquals("50", request.queryParameter("limit"))
        assertEquals("0", request.queryParameter("offset"))
        assertEquals("recommended", request.queryParameter("sort"))
        assertEquals("album", request.queryParameter("type"))

        respond(prestoSearchFixture("classical"))
        val classical = MusicMetadata("Glenn Gould, Piano: Goldberg Variations", "Glenn Gould", ItemType.ALBUM)
        assertEquals("https://streaming.prestomusic.com/album/9590596", matcher().find(MusicService.PRESTO_MUSIC, classical))
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, classical.copy(artist = "Gould")))

        val row = """{"title":"Speak No Evil","artists":"Wayne Shorter (tenor saxophone)","prestoCode":8038751}"""
        val other = """{"title":"Speak No Evil","artists":"Flora Purim"}"""
        respond(prestoPage(row, row, other))
        assertEquals("https://streaming.prestomusic.com/album/8038751", matcher().find(MusicService.PRESTO_MUSIC, album))
    }

    private fun prestoPage(vararg rows: String): String =
        """{"status":"ok","payload":{"totalCount":${rows.size},"results":[${rows.joinToString(",")}]}}"""

    @Test
    fun prestoDoesNotTakeTheOnlyMatchOnAnIncompletePage() = runBlocking {
        respond(prestoShorterFirstPage())
        val album = MusicMetadata("Speak No Evil", "Wayne Shorter", ItemType.ALBUM)
        assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.PRESTO_MUSIC, album))
    }

    @Test
    fun prestoChecksEditionsAfterTheOldFirstTenResults() = runBlocking {
        fake.handler = { request ->
            val answer = JSONObject(prestoShorterFirstPage())
            val payload = answer.getJSONObject("payload").put("totalCount", 11)
            if (checkNotNull(request.url.queryParameter("limit")).toInt() > 10) {
                payload.getJSONArray("results").put(JSONObject("""{"title":"Speak No Evil","artists":"Wayne Shorter","prestoCode":42}"""))
            }
            FakeSpotify.html(request, answer.toString())
        }
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, MusicMetadata("Speak No Evil", "Wayne Shorter", ItemType.ALBUM)))
    }

    @Test
    fun prestoDoesNotTrustAMissingInvalidOrInconsistentTotal() = runBlocking {
        val row = """{"title":"Speak No Evil","artists":"Wayne Shorter","prestoCode":8038751}"""
        val album = MusicMetadata("Speak No Evil", "Wayne Shorter", ItemType.ALBUM)
        for (total in listOf(null, "invalid", -1, 0, 2)) {
            val payload = JSONObject().putOpt("totalCount", total).put("results", JSONArray("[$row]"))
            respond(JSONObject().put("status", "ok").put("payload", payload).toString())
            assertNull("Total $total", matcher().find(MusicService.PRESTO_MUSIC, album))
        }
        // A non-object row may be a release we can't read.
        respond(prestoPage(row, "null"))
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album))
    }

    @Test
    fun prestoKeepsMonoAndStereoEditionsDistinct() = runBlocking {
        respond(prestoPage("""{"title":"Kind of Blue (Mono)","artists":"Miles Davis (trumpet), Bill Evans (piano)","prestoCode":8471365}"""))
        val album = MusicMetadata("Kind of Blue (Stereo)", "Miles Davis", ItemType.ALBUM)
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album))
        val mono = album.copy(title = "KÍND OF BLUE – MONO", artist = "Miles Davis, Bill Evans")
        assertEquals("https://streaming.prestomusic.com/album/8471365", matcher().find(MusicService.PRESTO_MUSIC, mono))
    }

    @Test
    fun prestoKeepsRemasteredEditionsDistinct() = runBlocking {
        respond(prestoPage("""{"title":"Speak No Evil (1998 Remaster)","artists":"Wayne Shorter","prestoCode":8038751}"""))
        val album = MusicMetadata("Speak No Evil (2024 Remaster)", "Wayne Shorter", ItemType.ALBUM)
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album))
    }

    @Test
    fun prestoRequiresTheLeadArtistEvenWhenConductorsShareAnEnsemble() = runBlocking {
        val album = MusicMetadata("Goldberg Variations", "Conductor A, Ensemble", ItemType.ALBUM)
        respond(prestoPage("""{"title":"Goldberg Variations","artists":"Ensemble, Conductor B (conductor)","prestoCode":1}"""))
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album))
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album.copy(artist = "Ensemble, Conductor A")))
        respond(prestoPage("""{"title":"Goldberg Variations","artists":"Ensemble, Conductor A (conductor)","prestoCode":1}"""))
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album))
        respond(prestoPage("""{"title":"Goldberg Variations","artists":"Conductor A (conductor), Ensemble","prestoCode":2}"""))
        assertEquals("https://streaming.prestomusic.com/album/2", matcher().find(MusicService.PRESTO_MUSIC, album))
    }

    @Test
    fun prestoDoesNotTreatPartOfABandsNameAsItsLeadArtist() = runBlocking {
        respond(prestoPage("""{"title":"Live","artists":"Simon","prestoCode":1}"""))
        val album = MusicMetadata("Live", "Simon & Garfunkel", ItemType.ALBUM)
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album))
    }

    @Test
    fun prestoDoesNotOpenAlbumsWithGenericArtistCredits() = runBlocking {
        for (credit in listOf("Various Artists", "VARIOUS–ARTISTS", "V/A", "Artistes variés", "ヴァリアス・アーティスト", "<unknown>", "", "♪", "\u0301")) {
            respond(prestoPage("""{"title":"Best of Jazz","artists":"$credit","prestoCode":1}"""))
            val album = MusicMetadata("Best of Jazz", credit, ItemType.ALBUM)
            assertNull(credit, matcher().find(MusicService.PRESTO_MUSIC, album))
        }
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun prestoDoesNotOpenAlbumsWithAGenericPrestoLead() = runBlocking {
        respond(prestoPage("""{"title":"Best of Jazz","artists":"Artistes variés","prestoCode":1}"""))
        val album = MusicMetadata("Best of Jazz", "Artistes varies", ItemType.ALBUM)
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album))
    }

    @Test
    fun prestoDoesNotMatchATitleWithNoLettersOrDigits() = runBlocking {
        respond(prestoPage("""{"title":".","artists":"Wayne Shorter","prestoCode":1}"""))
        val album = MusicMetadata("!", "Wayne Shorter", ItemType.ALBUM)
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album))
    }

    @Test
    fun prestoDoesNotDiscardMatchingRowsWithUnusableCodes() = runBlocking {
        val valid = """{"title":"Speak No Evil","artists":"Wayne Shorter","prestoCode":8038751}"""
        val album = MusicMetadata("Speak No Evil", "Wayne Shorter", ItemType.ALBUM)
        for (code in listOf(null, JSONObject.NULL, "", "not-an-id", 0)) {
            val matching = JSONObject("""{"title":"Speak No Evil","artists":"Wayne Shorter"}""").putOpt("prestoCode", code)
            respond(prestoPage(valid, matching.toString()))
            assertNull("Code $code", matcher().find(MusicService.PRESTO_MUSIC, album))
        }
    }

    @Test
    fun prestoLeavesAmbiguousOrMissingAlbumsToSearch() = runBlocking {
        respond(prestoSearchFixture("jazz"))
        val album = MusicMetadata("Kind of Blue", "Miles Davis", ItemType.ALBUM)
        assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.PRESTO_MUSIC, album))
        assertEquals(1, fake.requestedUrls.size)
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, album.copy(artist = "John Coltrane")))

        respond(prestoSearchFixture("pop"))
        val pop = MusicMetadata("1989", "Taylor Swift", ItemType.ALBUM)
        assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.PRESTO_MUSIC, pop))
        assertFalse(canBeMissing(MusicService.PRESTO_MUSIC, album))

        respond(prestoPage(
            """{"title":"1989","artists":"Taylor Swift","prestoCode":"not-an-id"}""",
            """{"title":"1989","artists":"Taylor Swift","prestoCode":0}""",
            """{"title":null,"artists":"Taylor Swift","prestoCode":1}""",
            """{"title":"1989","artists":null,"prestoCode":2}"""
        ))
        assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.PRESTO_MUSIC, pop))

        // Beside a row that can't be read, one that matches may not be the only release.
        respond(prestoPage(
            """{"title":"1989","artists":"Taylor Swift","prestoCode":7}""",
            """{"title":null,"artists":"Taylor Swift","prestoCode":8}"""
        ))
        assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.PRESTO_MUSIC, pop))
        respond(prestoPage(
            """{"title":"1989","artists":"Taylor Swift","prestoCode":7}""",
            """{"title":"1989","artists":null,"prestoCode":8}"""
        ))
        assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.PRESTO_MUSIC, pop))
        respond(prestoPage("""{"title":"1989","artists":"Taylor Swift","prestoCode":7}"""))
        assertNotEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.PRESTO_MUSIC, pop))

        // A code of 0 is no album, and credits that are only what someone plays name no lead.
        respond(prestoPage("""{"title":"1989","artists":"Taylor Swift","prestoCode":0}"""))
        assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.PRESTO_MUSIC, pop))
        respond(prestoPage("""{"title":"1989","artists":"(vocals)","prestoCode":7}"""))
        assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.PRESTO_MUSIC, pop))
    }

    @Test
    fun prestoDistinguishesAnOutageFromNoAlbum() = runBlocking {
        val album = MusicMetadata("1989", "Taylor Swift", ItemType.ALBUM)
        respond("""{"status":"error","code":54}""")
        assertEquals(ExactMatcher.Match.Failed, matcher().lookFor(MusicService.PRESTO_MUSIC, album))
        respond("""{"status":"ok","payload":{}}""")
        assertEquals(ExactMatcher.Match.Failed, matcher().lookFor(MusicService.PRESTO_MUSIC, album))
        respond("not JSON")
        assertEquals(ExactMatcher.Match.Failed, matcher().lookFor(MusicService.PRESTO_MUSIC, album))
    }

    @Test
    fun prestoDoesNotLookUpSongsEvenWhenTheirAlbumIsKnown() = runBlocking {
        val track = MusicMetadata("Witch Hunt", "Wayne Shorter", album = "Speak No Evil")
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, track))
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, track.copy(type = ItemType.ARTIST)))
        assertNull(matcher().find(MusicService.PRESTO_MUSIC, track.copy(type = ItemType.PLAYLIST)))
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun radioCatalogReportsOnlyPositiveLengthsWithinIntRange() = runBlocking {
        val track = MusicMetadata("Radio Song", "Band")
        val matcher = matcher()
        val longest = Int.MAX_VALUE.toLong()
        for ((length, expected) in listOf(0L to null, 1L to 1L, longest to longest, (longest + 1) to null)) {
            respond("""{"results":[{"trackName":"Radio Song","artistName":"Band",
                "trackViewUrl":"https://music.apple.com/us/album/fixture/123?i=456","trackTimeMillis":$length}]}""")
            assertEquals("Catalog length $length", ExactMatcher.AppleMusicMatch("https://music.apple.com/us/album/fixture/123?i=456", expected),
                matcher.findRadioSong(track))
        }
    }

    @Test
    fun youTubeMusicTellsSongsAndMusicVideosFromOtherVideos() {
        fun type(type: String) = """{"contents":{"x":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_$type"}}}}"""
        respond(type("OMV"))
        assertEquals(true, runBlocking { matcher().isMusicVideo("4NRXx6U8ABQ") })
        assertTrue(fake.requestedUrls.single().startsWith("https://music.youtube.com/youtubei/v1/next"))
        assertTrue(fake.requestBodies.single().contains("\"videoId\":\"4NRXx6U8ABQ\""))
        respond(type("ATV"))
        assertEquals(true, runBlocking { matcher().isMusicVideo("4NRXx6U8ABQ") })
        // Someone's own upload is music when they put it under Music, like a concert they filmed.
        var category: String? = "Music"
        fake.handler = { request ->
            if (request.url.host == "www.youtube.com") {
                FakeSpotify.html(request, category?.let { """{"microformat":{"playerMicroformatRenderer":{"category":"$it"}}}""" } ?: throw IOException("offline"))
            } else {
                FakeSpotify.html(request, type("UGC"))
            }
        }
        assertEquals(true, runBlocking { matcher().isMusicVideo("b0T7GPQjJ7w") })
        assertTrue(fake.requestedUrls.last().startsWith("https://www.youtube.com/youtubei/v1/player"))
        assertTrue(fake.requestBodies.last().contains("\"videoId\":\"b0T7GPQjJ7w\""))
        // A tutorial, or a vlog, isn't.
        category = "Howto & Style"
        assertEquals(false, runBlocking { matcher().isMusicVideo("HXJx8j7JpKY") })
        category = null
        assertNull(runBlocking { matcher().isMusicVideo("HXJx8j7JpKY") })
        respond(type("UGC"))
        assertEquals(false, runBlocking { matcher().isMusicVideo("jNQXAC9IVRw") })

        // Nothing to tell from, or no answer: unknown.
        respond("{}")
        assertNull(runBlocking { matcher().isMusicVideo("jNQXAC9IVRw") })
        respond("not json")
        assertNull(runBlocking { matcher().isMusicVideo("jNQXAC9IVRw") })
        fake.handler = { throw IOException("offline") }
        assertNull(runBlocking { matcher().isMusicVideo("jNQXAC9IVRw") })
    }

    @Test
    fun aCoverIsNeverAnotherArtistsWhoseNameStartsTheSame() {
        // Deezer's answer for Hello by Adele has this before any of hers.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.host == "itunes.apple.com") {
                    """{"results":[{"trackName":"Hello (Dub up Mix)","artistName":"Adele Harley","artworkUrl100":"https://harley/100x100bb.jpg"},{"trackName":"Hello","artistName":"Adele","artworkUrl100":"https://adele/100x100bb.jpg"}]}"""
                } else {
                    """{"data":[{"title":"Hello (Dub up Mix)","artist":{"name":"Adele Harley"},"album":{"cover_big":"https://harley.jpg"}}]}"""
                }
            )
        }
        assertEquals("https://adele/600x600bb.jpg", runBlocking { matcher().cover(MusicMetadata("Hello", "Adele")) })
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                """{"data":[{"title":"Hello (Dub up Mix)","artist":{"name":"Adele Harley"},"album":{"cover_big":"https://harley.jpg"}},{"title":"Hello","artist":{"name":"Adele"},"album":{"cover_big":"https://adele.jpg"}}]}"""
            )
        }
        assertEquals("https://adele.jpg", runBlocking { matcher().cover(MusicMetadata("Hello", "Adele")) })
    }

    @Test
    fun aTitleOfNoLettersOrDigitsGetsNoCover() {
        // Such a title starts any name, so any song of the artist's would do, with the wrong cover.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.host == "itunes.apple.com") {
                    """{"results":[{"trackName":"Hello","artistName":"Adele","artworkUrl100":"https://adele/100x100bb.jpg"}]}"""
                } else {
                    """{"data":[{"title":"Hello","artist":{"name":"Adele"},"album":{"cover_big":"https://adele.jpg"}}]}"""
                }
            )
        }
        assertNull(runBlocking { matcher().cover(MusicMetadata("!\u0021!", "Adele")) })
    }

    @Test
    fun aSongDeezerDoesntHaveGetsApplesCover() {
        val cover = "https://is1-ssl.mzstatic.com/image/thumb/Music/100x100bb.jpg"
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.host == "itunes.apple.com") {
                    """{"results":[{"trackName":"Owaranai Uta","artistName":"Kukki","artworkUrl100":"https://other.jpg"},{"trackName":"Owaranai Uta","artistName":"THE BLUE HEARTS","artworkUrl100":"$cover"}]}"""
                } else {
                    """{"data":[{"title":"終わらない歌","artist":{"name":"Kukki"},"album":{"cover_big":"https://kukki.jpg"}}]}"""
                }
            )
        }
        // As large as Apple makes them.
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Music/600x600bb.jpg", runBlocking { matcher().cover(MusicMetadata("Owaranai Uta", "The Blue Hearts")) })
        assertTrue(fake.requestedUrls.last(), fake.requestedUrls.last().contains("country=AR"))
        // Neither having it, or a cover with no picture, is none.
        assertNull(runBlocking { matcher().cover(MusicMetadata("Linda Linda", "The Blue Hearts")) })
        for (none in listOf("\"\"", "null")) {
            val apple = """{"results":[{"trackName":"Linda Linda","artistName":"THE BLUE HEARTS","artworkUrl100":$none}]}"""
            val deezer = """{"data":[{"title":"Linda Linda","artist":{"name":"THE BLUE HEARTS"},"album":{"cover_big":$none}}]}"""
            fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "itunes.apple.com") apple else deezer) }
            assertNull(none, runBlocking { matcher().cover(MusicMetadata("Linda Linda", "The Blue Hearts")) })
        }
        assertNull(runBlocking { matcher("").cover(MusicMetadata("Linda Linda", "The Blue Hearts")) })
    }

    @Test
    fun aNowPlayingSongGetsTheCoverOfTheClosestDeezerSong() {
        val cover = "https://cdn-images.dzcdn.net/images/cover/abc/500x500-000000-80-0-0.jpg"
        respond(
            """{"data":[
                {"title":"Other Song","artist":{"name":"The Hollies"},"album":{"cover_big":"https://cdn/other.jpg"}},
                {"title":"Long Cool Woman in a Black Dress","artist":{"name":"A Cover Band"},"album":{"cover_big":"https://cdn/cover-band.jpg"}},
                {"title":"Long Cool Woman (In a Black Dress) (2003 Remaster)","artist":{"name":"The Hollies"},"album":{"cover_big":"$cover"}}
            ]}"""
        )
        val song = MusicMetadata("Long Cool Woman in a Black Dress", "Hollies")
        assertEquals(cover, runBlocking { matcher().cover(song) })
        assertTrue(fake.requestedUrls.single().startsWith("https://api.deezer.com/search/track?q=Long%20Cool%20Woman"))

        // No close song, no answer, or offline: no cover.
        respond("""{"data":[{"title":"Long Cool Woman","artist":{"name":"The Hollies"},"album":{"cover_big":"$cover"}}]}""")
        assertNull(runBlocking { matcher().cover(song) })
        respond("""{"data":[{"title":"Long Cool Woman in a Black Dress","artist":{"name":"The Hollies"},"album":{"cover_big":""}}]}""")
        assertNull(runBlocking { matcher().cover(song) })
        respond("not json")
        assertNull(runBlocking { matcher().cover(song) })
        fake.handler = { throw IOException("offline") }
        assertNull(runBlocking { matcher().cover(song) })
        assertNull(runBlocking { matcher().cover(MusicMetadata("!\u0021!", "Hollies")) })
    }

    @Test
    fun aRemasterGetsTheCoverOfTheSongDeezerKnowsWithoutTheTag() {
        val cover = "https://cdn-images.dzcdn.net/images/cover/9e87/500x500.jpg"
        // Deezer finds nothing when the tag is asked for, as YouTube Music names the song.
        fake.handler = { request ->
            val query = request.url.queryParameter("q").orEmpty()
            FakeSpotify.html(
                request,
                if ("Remaster" in query) """{"data":[]}"""
                else """{"data":[{"title":"Asphalt Lady (2018 Remix)","artist":{"name":"S.Kiyotaka & Omega Tribe"},"album":{"cover_big":"$cover"}}]}"""
            )
        }
        assertEquals(cover, runBlocking { matcher().cover(MusicMetadata("ASPHALT LADY (2018 Remix) (2024 Remaster)", "S.Kiyotaka & Omega Tribe")) })
        assertEquals("ASPHALT LADY (2018 Remix) S.Kiyotaka & Omega Tribe", fake.requestedUrls.single().toHttpUrl().queryParameter("q"))
    }

    @Test
    fun aTitleThatsTwoNamesGetsTheCoverOfEither() {
        val cover = "https://cdn-images.dzcdn.net/images/cover/mystery/500x500.jpg"
        // Deezer only knows it by its English name.
        fake.handler = { request ->
            val query = request.url.queryParameter("q").orEmpty()
            FakeSpotify.html(
                request,
                if (query.startsWith("Mystery Girl")) """{"data":[{"title":"Mystery Girl","artist":{"name":"I REIN FOR REIN"},"album":{"cover_big":"$cover"}}]}""" else """{"data":[]}"""
            )
        }
        assertEquals(cover, runBlocking { matcher().cover(MusicMetadata("ミステリー・ガール - Mystery Girl", "I Re'in For Re'in")) })
        // The whole title first, then each name in turn.
        assertEquals(3, fake.requestedUrls.size)
    }

    @Test
    fun appleMusicSkipsRemixesAndIgnoresAccentsAndPunctuation() {
        respond(
            """{"results":[
                {"trackName":"Beyoncé Song (Remix)","artistName":"Carly Rae Jepsen","trackViewUrl":"https://music.apple.com/remix"},
                {"trackName":"Beyonce song","artistName":"Carly Rae Jepsen & Friends","trackViewUrl":"https://music.apple.com/exact"}
            ]}"""
        )

        assertEquals("https://music.apple.com/exact", runBlocking { matcher().find(MusicService.APPLE_MUSIC, song) })
        val url = fake.requestedUrls.single()
        assertTrue(url, url.startsWith("https://itunes.apple.com/search?term=Beyonc%C3%A9%20Song%20Carly%20Rae%20Jepsen"))
        assertTrue(url, url.endsWith("&entity=song&limit=10&country=AR"))
    }

    @Test
    fun appleMusicLooksUpAlbumsAndArtistsWithTheirOwnEntities() {
        respond("""{"results":[{"collectionName":"After Hours","artistName":"The Weeknd","collectionViewUrl":"https://music.apple.com/album"}]}""")
        val album = MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM)
        assertEquals("https://music.apple.com/album", runBlocking { matcher("").find(MusicService.APPLE_MUSIC, album) })
        assertTrue(fake.requestedUrls.last().endsWith("&entity=album&limit=10"))

        respond("""{"results":[{"artistName":"The Weeknd","artistLinkUrl":"https://music.apple.com/artist"}]}""")
        val artist = MusicMetadata("The Weeknd", "", ItemType.ARTIST)
        assertEquals("https://music.apple.com/artist", runBlocking { matcher().find(MusicService.APPLE_MUSIC, artist) })
        assertTrue(fake.requestedUrls.last().contains("&entity=musicArtist&"))
    }

    @Test
    fun deezerMatchesTracksAlbumsAndArtists() {
        respond("""{"data":[{"title":"Beyoncé Song","artist":{"name":"Carly Rae Jepsen"},"link":"https://www.deezer.com/track/1"}]}""")
        assertEquals("https://www.deezer.com/track/1", runBlocking { matcher().find(MusicService.DEEZER, song) })
        assertTrue(fake.requestedUrls.last().startsWith("https://api.deezer.com/search/track?q="))

        respond("""{"data":[{"title":"After Hours","artist":{"name":"The Weeknd"},"link":"https://www.deezer.com/album/2"}]}""")
        val album = MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM)
        assertEquals("https://www.deezer.com/album/2", runBlocking { matcher().find(MusicService.DEEZER, album) })
        assertTrue(fake.requestedUrls.last().startsWith("https://api.deezer.com/search/album?q="))

        respond("""{"data":[{"name":"The Weeknd","link":"https://www.deezer.com/artist/3"}]}""")
        val artist = MusicMetadata("The Weeknd", "", ItemType.ARTIST)
        assertEquals("https://www.deezer.com/artist/3", runBlocking { matcher().find(MusicService.DEEZER, artist) })
        assertTrue(fake.requestedUrls.last().startsWith("https://api.deezer.com/search/artist?q="))
    }

    @Test
    fun anEditNamedJustLikeTheSongOpensOnlyWhenNoneIsAsLong() {
        // An edit of 2:54 first, then the song itself, 4:22, as each app has them, by name alone.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                when (request.url.host) {
                    "itunes.apple.com" -> """{"results":[
                        {"trackName":"Love Triangle","artistName":"Band","trackViewUrl":"https://music.apple.com/edit","trackTimeMillis":174000},
                        {"trackName":"Love Triangle","artistName":"Band","trackViewUrl":"https://music.apple.com/album"},
                        {"trackName":"Love Triangle","artistName":"Band","trackViewUrl":"https://music.apple.com/song","trackTimeMillis":261987}]}"""
                    "api.deezer.com" -> """{"data":[
                        {"title":"Love Triangle","artist":{"name":"Band"},"link":"https://www.deezer.com/track/1","duration":174,"isrc":"EDIT"},
                        {"title":"Love Triangle","artist":{"name":"Band"},"link":"https://www.deezer.com/track/2","duration":263,"isrc":"SONG"}]}"""
                    // TIDAL by the ISRC Deezer gives.
                    "api.tidal.com" -> if (request.url.queryParameter("isrc") == "EDIT") {
                        """{"items":[{"id":1,"title":"Love Triangle","artists":[{"name":"Band"}],"duration":174}]}"""
                    } else {
                        """{"items":[{"id":2,"title":"Love Triangle","artists":[{"name":"Band"}],"duration":270}]}"""
                    }
                    else -> youTubeMusicPage(
                        youTubeMusicRow("Love Triangle", "Band • Singles • 2:54", videoId = "edit0000000"),
                        youTubeMusicRow("Love Triangle", "Band • Album • 4:22", videoId = "song0000000")
                    )
                }
            )
        }
        val song = MusicMetadata("Love Triangle", "Band", lengthMs = 262_000)
        assertEquals("https://music.apple.com/song", find(MusicService.APPLE_MUSIC, song))
        assertEquals("https://www.deezer.com/track/2", find(MusicService.DEEZER, song))
        // Up to 8 seconds apart is the same, e.g. remastered.
        assertEquals("https://tidal.com/browse/track/2", find(MusicService.TIDAL, song))
        assertEquals("https://music.youtube.com/watch?v=song0000000", find(MusicService.YOUTUBE_MUSIC, song))
        // In a queue too, which takes a song by a looser name.
        assertEquals("https://music.youtube.com/watch?v=song0000000", runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(song.copy(title = "Love Triangle (Remastered)"))) {} }?.url)
        // Its length not known, or none as long, the first is as good as any.
        listOf(song.copy(lengthMs = null), song.copy(lengthMs = 360_000), song.copy(lengthMs = 250_000)).forEach { other ->
            assertEquals("https://music.apple.com/edit", find(MusicService.APPLE_MUSIC, other))
            assertEquals("https://www.deezer.com/track/1", find(MusicService.DEEZER, other))
            assertEquals("https://tidal.com/browse/track/1", find(MusicService.TIDAL, other))
            assertEquals("https://music.youtube.com/watch?v=edit0000000", find(MusicService.YOUTUBE_MUSIC, other))
        }
        assertEquals("https://music.youtube.com/watch?v=edit0000000", find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = 174_000)))
    }

    @Test
    fun whatWasFoundForOneEditIsntRememberedForAnother() = runBlocking {
        val file = kotlin.io.path.createTempDirectory("lookups").toFile().resolve("lookups.json")
        val matcher = ExactMatcher(fake.client(), "AR", kotlinx.coroutines.Dispatchers.Unconfined, LookupCache(file, kotlinx.coroutines.Dispatchers.Unconfined))
        respond("""{"data":[{"title":"Song","artist":{"name":"Band"},"link":"https://www.deezer.com/track/1","duration":174},{"title":"Song","artist":{"name":"Band"},"link":"https://www.deezer.com/track/2","duration":263}]}""")
        assertEquals("https://www.deezer.com/track/1", matcher.find(MusicService.DEEZER, MusicMetadata("Song", "Band", lengthMs = 174_000)))
        assertEquals("https://www.deezer.com/track/2", matcher.find(MusicService.DEEZER, MusicMetadata("Song", "Band", lengthMs = 263_000)))
        // Each is remembered as it was found.
        fake.handler = { throw IOException("offline") }
        assertEquals("https://www.deezer.com/track/1", matcher.find(MusicService.DEEZER, MusicMetadata("Song", "Band", lengthMs = 174_000)))
        assertEquals("https://www.deezer.com/track/2", matcher.find(MusicService.DEEZER, MusicMetadata("Song", "Band", lengthMs = 263_000)))
    }

    @Test
    fun aBarInANameIsNotTakenForOneBetweenTheTitleAndTheArtist() = runBlocking {
        respond("""{"data":[{"title":"Love|Hate","artist":{"name":"Band"},"link":"https://www.deezer.com/track/1"},{"title":"Love","artist":{"name":"Hate|Band"},"link":"https://www.deezer.com/track/2"}]}""")
        val matcher = matcher()
        assertEquals("https://www.deezer.com/track/1", matcher.find(MusicService.DEEZER, MusicMetadata("Love|Hate", "Band")))
        assertEquals("https://www.deezer.com/track/2", matcher.find(MusicService.DEEZER, MusicMetadata("Love", "Hate|Band")))
    }

    @Test
    fun whatWasFoundBeforeTheMatchingChangedIsLookedForAgain() = runBlocking {
        val file = kotlin.io.path.createTempDirectory("lookups").toFile().resolve("lookups.json")
        val cache = LookupCache(file, kotlinx.coroutines.Dispatchers.Unconfined)
        // Found the way songs were matched before, and kept under the key it had then.
        cache.put("find|DEEZER|TRACK|Song|Band|", "https://www.deezer.com/track/old")
        respond("""{"data":[{"title":"Song","artist":{"name":"Band"},"link":"https://www.deezer.com/track/1"}]}""")
        val matcher = ExactMatcher(fake.client(), "AR", kotlinx.coroutines.Dispatchers.Unconfined, cache)
        assertEquals("https://www.deezer.com/track/1", matcher.find(MusicService.DEEZER, MusicMetadata("Song", "Band")))
    }

    @Test
    fun aWrongAccentedLatinMatchKeptByVersionFiveIsLookedForAgain() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            val track = MusicMetadata("Fake Song", "Fake Singer", lengthMs = 245_000)
            val wrong = "wrong000000"
            cache.put("find@5|YOUTUBE_MUSIC|TRACK|Fake Song|Fake Singer||245000", "https://music.youtube.com/watch?v=$wrong")
            cache.put("find@7|YOUTUBE_MUSIC|TRACK|Fake Song|Fake Singer||245000", "https://music.youtube.com/watch?v=$wrong")
            cache.save()
            namesAndTabs(
                songs = listOf(youTubeMusicRow("Canción Falsa", "Fake Singer • Otro Álbum • 4:06", videoId = wrong)),
                apple = mapOf("AR" to appleSong(track.title, track.artist, lengthMs = 245_000))
            )
            val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined))
            assertNull(matcher.find(MusicService.YOUTUBE_MUSIC, track))
            assertTrue(fake.requestedUrls.any { it.contains("music.youtube.com/youtubei/v1/search") })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun aRerecordingKeptByVersionNineIsLookedForAgain() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            cache.put("find@9|YOUTUBE_MUSIC|TRACK|Song|Band|", "https://music.youtube.com/watch?v=rerecorded0")
            cache.save()
            namesAndTabs(
                songs = listOf(youTubeMusicRow("Song", "Band • Album • 4:00", videoId = "original000")),
                apple = mapOf("AR" to appleSong("Song", "Band", 240_000))
            )
            val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined))
            assertEquals("https://music.youtube.com/watch?v=original000", matcher.find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band")))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun aFanUploadKeptByVersionElevenIsLookedForAgain() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            cache.put("find@11|YOUTUBE_MUSIC|TRACK|Song|Band|", "https://music.youtube.com/watch?v=fan00000000")
            cache.save()
            namesAndTabs(songs = listOf(youTubeMusicRow("Song", "Band • Album • 4:00", videoId = "original000")))
            val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined))
            assertEquals("https://music.youtube.com/watch?v=original000", matcher.find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band")))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun uncertainOrMissingMatchesFallBackToSearch() {
        respond("""{"results":[{"trackName":"Beyoncé Song","artistName":"Someone Else","trackViewUrl":"https://x"}]}""")
        assertNull(runBlocking { matcher().find(MusicService.APPLE_MUSIC, song) })

        respond("""{"results":[{"trackName":"Beyoncé Song","artistName":"Carly Rae Jepsen","trackViewUrl":""}]}""")
        assertNull(runBlocking { matcher().find(MusicService.APPLE_MUSIC, song) })

        respond("""{"unexpected":true}""")
        assertNull(runBlocking { matcher().find(MusicService.APPLE_MUSIC, song) })
        assertNull(runBlocking { matcher().find(MusicService.DEEZER, song) })

        // A title alone, e.g. from a Google link that names only the song, could be anyone's song of
        // that name, so it's searched for instead.
        respond("""{"data":[{"title":"Beyoncé Song","artist":{"name":"Anyone"},"link":"https://www.deezer.com/track/9"}]}""")
        assertNull(runBlocking { matcher().find(MusicService.DEEZER, song.copy(artist = "")) })
        // An artist is still found by name alone.
        respond("""{"data":[{"name":"Beyoncé Song","link":"https://www.deezer.com/artist/9"}]}""")
        assertEquals("https://www.deezer.com/artist/9", runBlocking { matcher().find(MusicService.DEEZER, MusicMetadata("Beyoncé Song", "", ItemType.ARTIST)) })
    }

    @Test
    fun failuresAndUnsupportedCasesReturnNullWithoutCrashing() {
        respond("not json")
        assertNull(runBlocking { matcher().find(MusicService.DEEZER, song) })

        fake.handler = { throw IOException("offline") }
        assertNull(runBlocking { matcher().find(MusicService.APPLE_MUSIC, song) })

        fake.requestedUrls.clear()
        // Spotify's songs are found, but not its albums, which nothing lists without an account.
        assertNull(runBlocking { matcher().find(MusicService.SPOTIFY, song.copy(type = ItemType.ALBUM)) })
        // A playlist with its songs known is matched song by song, never as itself.
        assertNull(runBlocking { matcher().find(MusicService.APPLE_MUSIC, song.copy(type = ItemType.PLAYLIST, tracks = listOf(song))) })
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun artistsAreComparedByWholeName() {
        // Credited to just the main artist on Deezer.
        respond("""{"data":[{"title":"Duet","artist":{"name":"Main Artist"},"link":"https://www.deezer.com/track/5"}]}""")
        assertEquals(
            "https://www.deezer.com/track/5",
            runBlocking { matcher().find(MusicService.DEEZER, MusicMetadata("Duet", "Main Artist & Guest feat. Other")) }
        )

        respond("""{"data":[{"title":"Chandelier","artist":{"name":"Karaoke Asia"},"link":"https://www.deezer.com/track/6"}]}""")
        assertNull(runBlocking { matcher().find(MusicService.DEEZER, MusicMetadata("Chandelier", "Sia")) })
    }

    @Test
    fun appleSinglesAndEpsMatchTheirPlainAlbumName() {
        respond("""{"results":[{"collectionName":"Hit - Single","artistName":"Artist","collectionViewUrl":"https://music.apple.com/single"}]}""")
        assertEquals(
            "https://music.apple.com/single",
            runBlocking { matcher().find(MusicService.APPLE_MUSIC, MusicMetadata("Hit", "Artist", ItemType.ALBUM)) }
        )
    }

    @Test
    fun bandcampMatchesTracksAndAlbums() {
        respond(
            """{"auto":{"results":[
                {"type":"t","name":"Beyoncé Song (Cover)","band_name":"Other","item_url_root":"https://other.bandcamp.com","item_url_path":"https://other.bandcamp.com/track/cover"},
                {"type":"t","name":"Beyonce Song","band_name":"Carly Rae Jepsen","item_url_root":"https://carlyraejepsen.bandcamp.com","item_url_path":"https://carlyraejepsen.bandcamp.com/track/beyonce-song"}
            ]}}"""
        )
        assertEquals("https://carlyraejepsen.bandcamp.com/track/beyonce-song", runBlocking { matcher().find(MusicService.BANDCAMP, song) })
        assertEquals("https://bandcamp.com/api/bcsearch_public_api/1/autocomplete_elastic", fake.requestedUrls.last())
        assertTrue(fake.requestBodies.last(), fake.requestBodies.last().contains("\"search_filter\":\"t\""))

        respond("""{"auto":{"results":[{"type":"a","name":"After Hours","band_name":"The Weeknd","item_url_root":"https://theweeknd.bandcamp.com","item_url_path":"https://theweeknd.bandcamp.com/album/after-hours"}]}}""")
        val album = MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM)
        assertEquals("https://theweeknd.bandcamp.com/album/after-hours", runBlocking { matcher().find(MusicService.BANDCAMP, album) })
        assertTrue(fake.requestBodies.last().contains("\"search_filter\":\"a\""))

        // Artists would only be matched by name, which anyone can register a page for: always a search.
        fake.requestedUrls.clear()
        val artist = MusicMetadata("The Weeknd", "", ItemType.ARTIST)
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, artist) })
        assertTrue(fake.requestedUrls.isEmpty())

        respond("""{"auto":{"results":[{"type":"t","name":"Beyoncé Song","band_name":"Someone Else","item_url_root":"https://someoneelse.bandcamp.com","item_url_path":"https://x"}]}}""")
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, song) })
    }

    @Test
    fun bandcampFallsBackToSearchWhenTheSourceHasNoArtist() {
        respond(
            """{"auto":{"results":[{"type":"t","name":"Beyoncé Song","band_name":"Fan","item_url_root":"https://fan.bandcamp.com","item_url_path":"https://fan.bandcamp.com/track/beyonce-song"}]}}"""
        )
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, song.copy(artist = "")) })
    }

    @Test
    fun bandcampPageNamesMustBeTheWholeArtistName() {
        val chandelier = MusicMetadata("Chandelier", "Sia")
        fun page(host: String) =
            """{"auto":{"results":[{"type":"t","name":"Chandelier","band_name":"Sia","item_url_root":"https://$host.bandcamp.com","item_url_path":"https://$host.bandcamp.com/track/chandelier"}]}}"""

        respond(page("asia"))
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, chandelier) })
        respond(page("siamusic"))
        assertEquals("https://siamusic.bandcamp.com/track/chandelier", runBlocking { matcher().find(MusicService.BANDCAMP, chandelier) })
        respond(page("sia"))
        assertEquals("https://sia.bandcamp.com/track/chandelier", runBlocking { matcher().find(MusicService.BANDCAMP, chandelier) })

        // A leading "The" is often left out of the page name.
        fun weeknd(host: String) =
            """{"auto":{"results":[{"type":"t","name":"Starboy","band_name":"The Weeknd","item_url_root":"https://$host.bandcamp.com","item_url_path":"https://$host.bandcamp.com/track/starboy"}]}}"""
        respond(weeknd("weeknd"))
        assertEquals("https://weeknd.bandcamp.com/track/starboy", runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Starboy", "The Weeknd")) })

        // ...but only as a word of its own: "Thelonious" doesn't start with an article.
        respond(
            """{"auto":{"results":[{"type":"t","name":"Round Midnight","band_name":"Thelonious Monk","item_url_root":"https://loniousmonk.bandcamp.com","item_url_path":"https://loniousmonk.bandcamp.com/track/round-midnight"}]}}"""
        )
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Round Midnight", "Thelonious Monk")) })

        // A partner credited with a mark alone leaves no page name: "music" is anyone's.
        respond(
            """{"auto":{"results":[{"type":"t","name":"Song","band_name":"Band & ♪","item_url_root":"https://music.bandcamp.com","item_url_path":"https://music.bandcamp.com/track/song"}]}}"""
        )
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Song", "Band & ♪")) })
        // Stripping "The" before an alphabetic symbol leaves an empty normalized candidate that must not match a bare suffix host.
        respond(
            """{"auto":{"results":[{"type":"t","name":"Song","band_name":"The ⓘ","item_url_root":"https://music.bandcamp.com","item_url_path":"https://music.bandcamp.com/track/song"}]}}"""
        )
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Song", "The ⓘ")) })
    }

    @Test
    fun bandcampPageNamedForTheWholeCreditIsTheArtistsOwn() {
        // Issue #1474: a name written with "&" or "/" is on a page named for all of it, as each of its names may be.
        fun page(host: String, band: String) =
            """{"auto":{"results":[{"type":"t","name":"Song","band_name":"$band","item_url_root":"https://$host.bandcamp.com","item_url_path":"https://$host.bandcamp.com/track/song"}]}}"""
        respond(page("lenalinus", "Lena&Linus"))
        assertEquals("https://lenalinus.bandcamp.com/track/song", runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Song", "Lena&Linus")) })
        respond(page("acdc", "AC/DC"))
        assertEquals("https://acdc.bandcamp.com/track/song", runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Song", "AC/DC")) })
        assertEquals("https://acdc.bandcamp.com/track/song", runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Song", "AC/DC [with Guest]")) })
        respond(page("linus", "Linus"))
        assertEquals("https://linus.bandcamp.com/track/song", runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Song", "Lena&Linus")) })
        // A page named for more than the credit is still someone else's.
        respond(page("lenalinusfans", "Lena&Linus"))
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Song", "Lena&Linus")) })
        // The page must be named for the song's own credit: a "DC"'s song on a page named for all of "AC/DC" is no
        // "AC/DC" song, as each matches a different name of the link's.
        respond(page("acdc", "DC"))
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, MusicMetadata("Song", "AC/DC")) })
    }

    @Test
    fun bandcampIgnoresUploadsCreditedToTheArtistFromSomeoneElsesPage() {
        respond(
            """{"auto":{"results":[
                {"type":"t","name":"Beyoncé Song","band_name":"Carly Rae Jepsen","item_url_root":"https://fanuploader.bandcamp.com","item_url_path":"https://fanuploader.bandcamp.com/track/beyonce-song"}
            ]}}"""
        )
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, song) })

        // An item's link is not proof of whose page it was posted on.
        respond(
            """{"auto":{"results":[
                {"type":"t","name":"Beyoncé Song","band_name":"Carly Rae Jepsen","item_url_root":"","item_url_path":"https://fanuploader.bandcamp.com/track/beyonce-song"}
            ]}}"""
        )
        assertNull(runBlocking { matcher().find(MusicService.BANDCAMP, song) })
    }

    private fun youTubeMusicRow(name: String, details: String, videoId: String? = null, browseId: String? = null): String {
        fun column(text: String) =
            """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$text"}]}}}"""
        val identity = when {
            videoId != null -> """"playlistItemData":{"videoId":"$videoId"}"""
            else -> """"navigationEndpoint":{"browseEndpoint":{"browseId":"$browseId"}}"""
        }
        return """{"musicResponsiveListItemRenderer":{"flexColumns":[${column(name)},${column(details)}],$identity}}"""
    }

    /** The rows are nested a few levels deep, in sections. */
    private fun youTubeMusicPage(vararg rows: String) =
        """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
            {"musicShelfRenderer":{"contents":[${rows.joinToString(",")}]}}]}}}}]}}}"""

    @Test
    fun aLinkedLocalizedCreditCanProveTheRequestedDiscoAlbumAfterBothStoresMiss() {
        val song = MusicMetadata("Lemon", "米津玄師", album = "Lemon (Disco Mix)")
        val original = localizedRow("Kenshi Yonezu", "original000", time = "7:27")
        val right = localizedRow(song.artist, "original000", song.album, "7:27")
        var searches = 0
        fun find(local: String, requested: MusicMetadata = song, english: String = original) =
            localizedMatch(requested, listOf(english), mapOf("ja" to listOf(local)), emptyStores = true) { searches++ }

        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=original000"), find(right))
        assertEquals(1, searches)
        assertEquals(ExactMatcher.Match.Missing, find(localizedRow(song.artist, "original000", time = "7:27")))
        assertEquals(ExactMatcher.Match.Missing, find(localizedRow(song.artist, "original000", "Other (Disco Mix)", "7:27")))
        assertEquals(ExactMatcher.Match.Missing, find(localizedRow(song.artist, "original000", song.album, "4:17")))
        assertEquals(ExactMatcher.Match.Missing, find(localizedRow(song.artist, "another0000", song.album, "7:27")))
        assertEquals(ExactMatcher.Match.Missing, find(localizedRow(song.artist, "original000", song.album, "7:27", artistId = "UCother")))
        assertEquals(ExactMatcher.Match.Missing, find(right, english = localizedRow("Kenshi Yonezu", "original000", album = null)))
        assertEquals(ExactMatcher.Match.Missing, find(localizedRow(song.artist, "original000", album = null)))
        assertEquals(ExactMatcher.Match.Missing, find(right, requested = song.copy(lengthMs = 257_000)))
        assertEquals(ExactMatcher.Match.Missing, find(right, english = localizedRow("Kenshi Yonezu", "original000", "Lemon (Live)", "7:27")))
        assertEquals(ExactMatcher.Match.Missing, find(right, english = localizedRow("Kenshi Yonezu", "original000", "Other (Disco Version)", "7:27")))
        // These labels share a cache key. The native credit can use either for the same release.
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=original000"),
            find(right, english = localizedRow("Kenshi Yonezu", "original000", "Lemon (Disco Version)", "7:27")))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=original000"),
            find(localizedRow(song.artist, "original000", "Lemon (ディスコ版)", "7:27")))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=original000"),
            find(right, requested = song.copy(album = "Lemon - Ｄｉｓｃｏ　Ｖｅｒ．")))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=original000"),
            find(localizedRow(song.artist, "original000", song.album, "7:24")))
        assertEquals(ExactMatcher.Match.Missing, find(localizedRow(song.artist, "original000", song.album, "7:23")))
        val cut = localizedRow("Kenshi Yonezu", "original000")
        val translated = localizedRow(song.artist, "original000", song.album)
        fun withoutApple(local: String) = localizedMatch(song, listOf(cut), mapOf("ja" to listOf(local)))
        assertEquals(localizedFound("original000"), withoutApple(translated))
        assertEquals(ExactMatcher.Match.Failed, withoutApple(localizedRow(song.artist, "original000")))
        searches = 0
        assertEquals(ExactMatcher.Match.Missing, find(right, requested = song.copy(album = "Lemon")))
        assertEquals(ExactMatcher.Match.Missing, find(right, english = localizedRow("Kenshi Yonezu", "original000", artistId = "")))
        assertEquals(0, searches)
    }

    /** Issue #1250. Only the single and a disco version are listed for this album link. */
    @Test
    fun thePickerCannotUseTheSingleAsProofOfTheMissingAlbumRecording() = runBlocking {
        val single = youTubeMusicRow("黄昏のBAY CITY", "八神純子 • 黄昏のBAY CITY • 4:11", videoId = "QLHMhVonF-s")
        val mix = youTubeMusicRow("黄昏のBay City (DISCOバージョン) (ボーナストラック)", "八神純子 • FULL MOON • 7:27", videoId = "Wey2yM_dNfc")
        val album = youTubeMusicRow("黄昏のBAY CITY", "八神純子 • FULL MOON • 4:41", videoId = "7GzoTLEUVO4")
        val singleUrl = "https://music.youtube.com/watch?v=QLHMhVonF-s"
        val albumUrl = "https://music.youtube.com/watch?v=7GzoTLEUVO4"
        suspend fun find(song: MusicMetadata, vararg rows: String): String? {
            namesAndTabs(songs = rows.toList())
            val answer = fake.handler
            fake.handler = { request -> if (request.url.host == "itunes.apple.com") throw IOException("offline") else answer(request) }
            val picker = ExactMatcher(fake.client(), "US", pick = { _, choices, videos ->
                if (videos) null else choices.indexOfFirst { it.isNotBlank() }
            })
            return picker.find(MusicService.YOUTUBE_MUSIC, song)
        }
        for (artist in listOf("JUNKO YAGAMI", "八神純子")) {
            val link = MusicMetadata("tasogare no bay city", artist, album = "Full Moon")
            val timed = link.copy(lengthMs = 281_200)
            assertNull(find(timed, single, mix))
            assertEquals(albumUrl, find(timed, album, single, mix))
            assertNull(find(link, single, mix))
            assertNull(find(link, single))
            assertEquals(albumUrl, find(link, album))
            assertEquals(singleUrl, find(link.copy(album = "黄昏のBAY CITY"), single, mix))
            assertEquals(singleUrl, find(link.copy(album = "黄昏のBAY CITY (Deluxe Edition)"), single, mix))
            assertEquals(singleUrl, find(link.copy(album = "黄昏のBAY CITY (Deluxe)"), single, mix))
            assertEquals(singleUrl, find(link.copy(album = "黄昏のBAY CITY (Remastered 2024)"), single, mix))
            assertEquals(singleUrl, find(link.copy(album = "tasogare no bay city (Deluxe)"), single, mix))
            assertNull(find(link.copy(album = "Full Moon (Deluxe Edition)"), single, mix))
            assertNull(find(link.copy(album = "黄昏のBAY CITY (Live)"), single, mix))
            assertNull(find(link.copy(album = "黄昏のBAY CITY (Deluxe Live)"), single, mix))
            assertEquals(singleUrl, find(link.copy(album = link.title), single, mix))
            assertEquals(singleUrl, find(link.copy(album = null), single, mix))
            assertEquals(singleUrl, find(link.copy(album = "   "), single, mix))
            assertEquals(singleUrl, find(link.copy(lengthMs = 250_373), single, mix))
        }
    }

    /** The same recording label in another spelling is evidence. The picker cannot supply a missing label. */
    @Test
    fun aDiscoTitleKeepsItsRecordingEvenWhenThePickerWouldTakeTheFirstAnswer() = runBlocking {
        fun row(label: String, id: String, artist: String = "Band", time: String = "7:27") =
            youTubeMusicRow(label, "$artist • Album • $time", videoId = id)
        val mix = row("Song (Disco Mix)", "mix00000000")
        val version = row("Song (Disco Version)", "version0000")
        val live = row("Song (Live)", "live0000000")
        val plain = row("Song", "plain000000")
        val japanese = row("Song (ディスコ版)", "japan000000")
        for (length in listOf(447_000L, null)) {
            val song = MusicMetadata("Song (Disco Version)", "Band", lengthMs = length)
            suspend fun find(vararg songs: String, asked: Boolean = false, videos: List<String> = emptyList()): String? {
                namesAndTabs(songs = songs.toList(), videos = videos)
                val picker = ExactMatcher(fake.client(), "US", pick = { _, choices, _ ->
                    if (asked) choices.indexOfFirst { it.isNotBlank() } else null
                })
                return picker.find(MusicService.YOUTUBE_MUSIC, song)
            }
            assertNull(find(live, asked = true))
            assertNull(find(plain))
            assertNull(find(plain, asked = true))
            assertNull(find(videos = listOf(youTubeMusicRow("Band - Song (Live)", "Band • 1K views • 7:27", videoId = "live0000000")), asked = true))
            assertEquals("https://music.youtube.com/watch?v=mix00000000", find(mix))
            assertEquals("https://music.youtube.com/watch?v=japan000000", find(japanese))
            assertEquals("https://music.youtube.com/watch?v=mix00000000", find(plain, mix))
            assertEquals("https://music.youtube.com/watch?v=version0000", find(mix, version))
            assertNull(find(row("Other (Disco Mix)", "other000000")))
            assertNull(find(row("Song (Disco Mix)", "other000000", artist = "Other Band")))
            assertNull(find(row("Song (Live) (Disco Mix)", "other000000")))
            assertNull(find(row("Song (Club Mix)", "other000000")))
        }
    }

    @Test
    fun aDiscoMixWithTheOriginalSingleInBothLanguagesKeepsTheRequestedRelease() {
        val song = MusicMetadata("Lemon", "米津玄師", album = "Lemon (Disco Mix)")
        val single = localizedRow("Kenshi Yonezu", "single00000")
        val mix = localizedRow("Kenshi Yonezu", "original000", time = "7:27")
        val native = localizedRow(song.artist, "original000", song.album, "7:27")
        val plain = localizedRow(song.artist, "single00000")
        val found = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=original000")
        fun find(english: List<String>, japanese: List<String>) =
            localizedMatch(song, english, mapOf("ja" to japanese), emptyStores = true)
        assertEquals(found, find(listOf(single, mix), listOf(plain, native)))
        assertEquals(found, find(listOf(mix, single), listOf(native, plain)))
        assertEquals(ExactMatcher.Match.Missing, find(listOf(single, mix), listOf(plain)))
        val second = localizedRow("Kenshi Yonezu", "second00000", time = "7:27")
        val other = localizedRow(song.artist, "second00000", song.album, "7:27")
        assertEquals(ExactMatcher.Match.Missing, find(listOf(second, mix), listOf(native, other)))
    }

    @Test
    fun aDiscoTitleNamedOnTheSongDoesNotNeedRepeatingOnItsVideo() = runBlocking {
        val title = "Song (Disco Version)"
        val song = MusicMetadata(title, "Band", lengthMs = 300_000)
        val row = youTubeMusicRow(title, "Band • Album • 7:27", videoId = "disco000000")
        val video = youTubeMusicRow("Band - Song", "Band • 1K views • 7:27", videoId = "disco000000")
        val found = "https://music.youtube.com/watch?v=disco000000"
        namesAndTabs(songs = listOf(row))
        assertEquals(found, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        namesAndTabs(songs = listOf(row), videos = listOf(video))
        assertEquals(found, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aDiscoTitleInAnotherSpellingAtTheRightLengthBeatsAnEditAtTheWrongLength() = runBlocking {
        val song = MusicMetadata("Song (Disco Version)", "Band", lengthMs = 447_000)
        val short = youTubeMusicRow(song.title, "Band • Album • 3:30", videoId = "short000000")
        val mix = youTubeMusicRow("Song (Disco Mix)", "Band • Album • 7:27", videoId = "mix00000000")
        for (rows in listOf(listOf(short, mix), listOf(mix, short))) {
            namesAndTabs(songs = rows)
            assertEquals("https://music.youtube.com/watch?v=mix00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aDiscoTitleKeepsItsOwnLabelWhenNeitherEditHasTheRequestedLength() = runBlocking {
        val song = MusicMetadata("Song (Disco Version)", "Band", lengthMs = 447_000)
        val wanted = youTubeMusicRow(song.title, "Band • Album • 3:30", videoId = "exact000000")
        val other = youTubeMusicRow("Song (Disco Mix)", "Band • Album • 3:40", videoId = "other000000")
        for (rows in listOf(listOf(wanted, other), listOf(other, wanted))) {
            namesAndTabs(songs = rows)
            assertEquals("https://music.youtube.com/watch?v=exact000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
        namesAndTabs(songs = listOf(other))
        assertEquals("https://music.youtube.com/watch?v=other000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aDifferentDiscoLabelCannotReplaceARejectedEditUnlessItFitsTheLink() = runBlocking {
        val song = MusicMetadata("Song (Disco Version)", "Band", lengthMs = 447_000)
        val other = youTubeMusicRow("Song (Disco Mix)", "Band • Album • 3:40", videoId = "other000000")
        val live = youTubeMusicRow(song.title, "Band • Live at the Park • 3:30", videoId = "stage000000")
        val long = youTubeMusicRow(song.title, "Band • Album • 15:00", videoId = "long0000000")
        for (edit in listOf(live, long)) {
            namesAndTabs(songs = listOf(edit, other))
            assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aDiscoTitleWithoutBracketsNeedsTheMixToo() = runBlocking {
        val plain = youTubeMusicRow("Song", "Band • Album • 7:27", videoId = "plain000000")
        val mix = youTubeMusicRow("Song (Disco Mix)", "Band • Album • 7:27", videoId = "mix00000000")
        for (title in listOf("Song: Disco Version", "Song Disco Version")) {
            val song = MusicMetadata(title, "Band", lengthMs = 447_000)
            val picker = ExactMatcher(fake.client(), "US", pick = { _, choices, _ -> choices.indexOfFirst { it.isNotBlank() } })
            namesAndTabs(songs = listOf(plain))
            assertNull(picker.find(MusicService.YOUTUBE_MUSIC, song))
            namesAndTabs(songs = listOf(mix))
            assertEquals("https://music.youtube.com/watch?v=mix00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
            namesAndTabs(songs = listOf(youTubeMusicRow(title, "Band • Album • 7:27", videoId = "named000000")))
            assertEquals("https://music.youtube.com/watch?v=named000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aLocalizedCreditOnlyProvesTheSameSongId() {
        val song = MusicMetadata("Lemon", "米津玄師", lengthMs = 256_000)
        val original = localizedRow("Kenshi Yonezu", "original000")
        val right = localizedRow(song.artist, "original000")
        val wrongId = localizedRow(song.artist, "other000000")
        val unplayable = localizedRow(song.artist, null)
        val wrongCredit = localizedRow("Other Artist", "original000")
        val wrongArtistId = localizedRow(song.artist, "original000", artistId = "UCother")
        val wrongTitle = localizedRow(song.artist, "original000", title = "Another Song")
        val karaoke = localizedRow(song.artist, "original000", album = "Lemon (Karaoke)")
        val rerecorded = localizedRow(song.artist, "original000", album = "From THE FIRST TAKE")
        val wrongLength = localizedRow(song.artist, "original000", time = "4:20")
        val unproved = listOf(wrongId, wrongCredit, wrongArtistId, wrongTitle, karaoke, rerecorded, wrongLength, unplayable)
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, listOf(original), mapOf("ja" to unproved)))
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, listOf(unplayable), mapOf("ja" to listOf(right))))
        // Japanese can miss the credit when an artist's name is Han. Try Traditional Chinese too.
        assertEquals(localizedFound("original000"), localizedMatch(song, listOf(original), mapOf("ja" to listOf(wrongId), "zh-TW" to listOf(right))))
        // When both IDs are credited, the search order cannot decide between two recordings.
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, listOf(original, localizedRow("Kenshi Yonezu", "other000000")), mapOf("ja" to listOf(right, wrongId))))
    }

    /** The names of signs alone have no letters to tell them apart. */
    @Test
    fun aLocalizedCreditMakesNoOtherSongOfSignsTheirs() {
        val song = MusicMetadata("♪", "米津玄師", lengthMs = 256_000)
        for ((listed, expected) in listOf("♪" to localizedFound("original000"), "★" to ExactMatcher.Match.Failed)) {
            fun row(credit: String) = localizedRow(credit, "original000", title = listed)
            assertEquals(listed, expected, localizedMatch(song, listOf(row("Kenshi Yonezu")), mapOf("ja" to listOf(row(song.artist)))))
        }
    }

    @Test
    fun localizedCreditsCanKeepBothNames() {
        val original = listOf(localizedRow("Band", "original000"))
        for ((language, artist, credit) in listOf(
            Triple("ja", "バンド", "バンド (Band)"),
            Triple("ko", "밴드", "Band (밴드)")
        )) {
            val localized = mapOf(language to listOf(localizedRow(credit, "original000")))
            assertEquals(language, localizedFound("original000"), localizedMatch(MusicMetadata("Lemon", artist), original, localized))
        }
    }

    @Test
    fun aLocalizedCreditDoesNotMakeOneHalfOfARemixTitleTheSong() {
        val song = MusicMetadata("First Love", "宇多田ヒカル", lengthMs = 260_000)
        fun mix(credit: String) = localizedRow(credit, "t21dyImwINM", "SCIENCE FICTION", "4:23", title = "First Love - 2022 Mix")
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, listOf(mix("Hikaru Utada")), mapOf("ja" to listOf(mix(song.artist)))))
    }

    @Test
    fun aSecondLocalizedArtistIsNotAnAliasForTheFirst() {
        val song = MusicMetadata("Lemon", "米津玄師", lengthMs = 257_000)
        val original = localizedRow("洛天依", "xTri2AikFEw", time = "4:20")
        val separate = localizedRow("洛天依", "xTri2AikFEw", time = "4:20", alsoBy = song.artist)
        val flattened = localizedRow("洛天依、米津玄師", "xTri2AikFEw", time = "4:20")
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, listOf(original), mapOf("ja" to listOf(separate, flattened))))
        val native = localizedRow(song.artist, "xTri2AikFEw", time = "4:20")
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, listOf(separate), mapOf("ja" to listOf(native))))
    }

    @Test
    fun aMissingArtistLinkCannotProveALocalizedCredit() {
        val song = MusicMetadata("Lemon", "米津玄師")
        val original = localizedRow("Kenshi Yonezu", "original000")
        val linked = localizedRow(song.artist, "original000")
        val withoutCreditColumn = JSONObject(linked).also {
            it.getJSONObject("musicResponsiveListItemRenderer").getJSONArray("flexColumns").remove(1)
        }.toString()
        // Names in incomplete service replies are not evidence of one linked artist.
        val incomplete = listOf(
            withoutCreditColumn,
            linked.replace("\"flexColumns\"", "\"missingColumns\""),
            linked.replace("\"musicResponsiveListItemFlexColumnRenderer\"", "\"missingColumn\""),
            linked.replace("\"text\":{", "\"missingText\":{"),
            linked.replace("\"navigationEndpoint\"", "\"missingNavigation\""),
            linked.replace("\"browseEndpoint\"", "\"missingBrowse\""),
            localizedRow(song.artist, "original000", artistId = "")
        )
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, listOf(original), mapOf("ja" to incomplete)))
    }

    @Test
    fun aLocalizedCreditDoesNotOverrideALengthAppleStillKnows() {
        val song = MusicMetadata("Lemon", "米津玄師")
        val original = listOf(localizedRow("Kenshi Yonezu", "original000"))
        val local = mapOf("ja" to listOf(localizedRow(song.artist, "original000")))
        val different = appleSong(song.title, song.artist, 280_000)
        val matching = appleSong(song.title, song.artist, 257_000)
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, original, local, apple = different))
        assertEquals(localizedFound("original000"), localizedMatch(song, original, local, apple = matching))
    }

    @Test
    fun aStalledLocalizedSearchDoesNotLoseThePicker() {
        val release = CountDownLatch(1)
        val started = AtomicBoolean(false)
        val original = listOf(localizedRow("Kenshi Yonezu", "original000"))
        val withPicker = ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> 0 }, timeoutMs = 2_000)
        try {
            assertEquals(localizedFound("original000"), localizedMatch(MusicMetadata("Lemon", "米津玄師"), original, emptyMap(), withPicker) {
                started.set(true)
                release.await(10, SECONDS)
            })
            assertTrue(started.get())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun localizationOnlyUsesTheTimeLeftAfterTheFirstSearches() {
        val clock = TestTimeSource()
        val matcher = ExactMatcher(fake.client(), "AR", lookupTime = clock)
        val song = MusicMetadata("Lemon", "米津玄師")
        val original = listOf(localizedRow("Kenshi Yonezu", "original000"))
        val local = mapOf("ja" to listOf(localizedRow(song.artist, "original000")))
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, original, local, matcher, onVideos = {
            clock += ExactMatcher.TIMEOUT_MS.milliseconds
        }))
    }

    @Test
    fun localizedSongsNeedNoAlbumAndStillRejectAnUnrequestedLiveTake() {
        val song = MusicMetadata("Love Live", "米津玄師")
        val original = localizedRow("Kenshi Yonezu", "original000", album = null, title = song.title)
        val right = localizedRow(song.artist, "original000", album = null, title = song.title)
        val live = localizedRow(song.artist, "original000", album = null, title = "Love (Live)")
        assertEquals(localizedFound("original000"), localizedMatch(song, listOf(original), mapOf("ja" to listOf(right))))
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, listOf(original), mapOf("ja" to listOf(live))))
    }

    private fun localizedRow(
        artist: String, id: String?, album: String? = "Lemon", time: String = "4:17",
        title: String = "Lemon", artistId: String = "UCartist", alsoBy: String? = null
    ): String {
        fun artistRun(name: String, id: String) = JSONObject().put("text", name)
            .put("navigationEndpoint", JSONObject().put("browseEndpoint", JSONObject().put("browseId", id)))
        fun textRun(text: String) = JSONObject().put("text", text)
        val runs = JSONArray().put(artistRun(artist, artistId))
        if (alsoBy != null) runs.put(textRun("、")).put(artistRun(alsoBy, "UCcollaborator"))
        if (album != null) runs.put(textRun(" • ")).put(textRun(album)).put(textRun(" • ")).put(textRun(time))
        val item = JSONObject(youTubeMusicRow(title, "", videoId = id))
        item.getJSONObject("musicResponsiveListItemRenderer").getJSONArray("flexColumns").getJSONObject(1)
            .getJSONObject("musicResponsiveListItemFlexColumnRenderer").getJSONObject("text").put("runs", runs)
        return item.toString()
    }

    private fun localizedFound(id: String) = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=$id", lasting = false)

    private fun localizedMatch(
        song: MusicMetadata, original: List<String>, localized: Map<String, List<String>>,
        matcher: ExactMatcher = matcher(), apple: String? = null, emptyStores: Boolean = false,
        onVideos: () -> Unit = {}, onLocalized: () -> Unit = {}
    ): ExactMatcher.Match {
        fake.handler = handler@ { request ->
            if (emptyStores && request.url.host in setOf("itunes.apple.com", "api.deezer.com")) {
                return@handler FakeSpotify.html(request, """{"results":[],"data":[]}""")
            }
            when (request.url.host) {
                "itunes.apple.com" -> {
                    if (apple == null || request.url.queryParameter("country") != "JP" || request.url.encodedPath != "/search") {
                        throw IOException("Apple is down")
                    }
                    FakeSpotify.html(request, """{"results":[$apple]}""")
                }
                "api.deezer.com" -> FakeSpotify.html(request, """{"data":[{"title":"Lemon","artist":{"name":"Kenshi Yonezu"},"duration":256}]}""")
                else -> {
                    val body = JSONObject(FakeSpotify.bodyOf(request))
                    val language = body.getJSONObject("context").getJSONObject("client").getString("hl")
                    val rows = when {
                        body.optString("params") == VIDEOS_TAB -> emptyList<String>().also { onVideos() }
                        language == "en" -> original
                        else -> localized[language].orEmpty().also { onLocalized() }
                    }
                    FakeSpotify.html(request, youTubeMusicPage(*rows.toTypedArray()))
                }
            }
        }
        return runBlocking { matcher.lookFor(MusicService.YOUTUBE_MUSIC, song) }
    }

    @Test
    fun aSongNamedOtherwiseOnYouTubeMusicIsPickedFromItsResultsLast() {
        val asked = mutableListOf<Pair<List<String>, Boolean>>()
        var songAnswer: Int? = 1
        var videoAnswer: Int? = null
        val matcher = ExactMatcher(fake.client(), "AR", pick = { metadata, rows, videos ->
            assertEquals("Miki Matsubara", metadata.artist)
            asked += rows to videos
            if (videos) videoAnswer else songAnswer
        })
        val rows = (0..7).map { youTubeMusicRow("真夜中のドア$it", "松原みき • Pocket Park • 5:26", videoId = "door00000$it") }
        val video = youTubeMusicRow("松原みき - 真夜中のドア (歌詞付き)", "Fan • 1M views • 5:26", videoId = "video000000")
        youTubeMusicTabs(songs = listOf(youTubeMusicRow("Album", "Album • 松原みき", browseId = "MPREb_x")) + rows, videos = listOf(video))
        val stayWithMe = MusicMetadata("Stay With Me", "Miki Matsubara")
        assertEquals("https://music.youtube.com/watch?v=door000001", runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        // Picked among the first six songs, as "title | details", and the videos aren't asked about.
        assertEquals(listOf((0..5).map { "真夜中のドア$it | 松原みき • Pocket Park • 5:26" } to false), asked)
        // None of the songs, a video put up by someone else is picked, asked apart, for a song only there that way.
        asked.clear()
        songAnswer = null
        videoAnswer = 0
        assertEquals("https://music.youtube.com/watch?v=video000000", runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, stayWithMe.copy(title = "Mayonaka no Door")) })
        assertEquals(listOf(false, true), asked.map { it.second })
        assertEquals(listOf("松原みき - 真夜中のドア (歌詞付き) | Fan • 1M views • 5:26"), asked.last().first)
        // No answer, or one past the songs or videos, is no match.
        listOf(-1 to -1, null to null, 8 to 1).forEach { (song, video) ->
            songAnswer = song
            videoAnswer = video
            assertNull("$song $video", runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        }
        // Not asked when there's no song or video to pick from, or a song matches by name.
        asked.clear()
        youTubeMusicTabs(songs = listOf(youTubeMusicRow("Album", "Album • 松原みき", browseId = "MPREb_x")), videos = emptyList())
        assertNull(runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        respond(youTubeMusicPage(youTubeMusicRow("Stay With Me", "Miki Matsubara • Album • 5:26", videoId = "named000000")))
        assertEquals("https://music.youtube.com/watch?v=named000000", runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        assertEquals(emptyList<Pair<List<String>, Boolean>>(), asked)
        // With videos but no songs, only the videos are asked about.
        youTubeMusicTabs(songs = emptyList(), videos = listOf(video))
        videoAnswer = 0
        assertEquals("https://music.youtube.com/watch?v=video000000", runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        assertEquals(listOf(true), asked.map { it.second })
        // Nor for an album.
        asked.clear()
        respond(youTubeMusicPage(*rows.toTypedArray()))
        runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Pocket Park", "Miki Matsubara", type = ItemType.ALBUM)) }
        assertEquals(emptyList<Pair<List<String>, Boolean>>(), asked)
        // By default nothing is picked.
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
    }

    @Test
    fun aSongNamedInAnotherScriptIsFoundOnYouTubeMusicByItsArtistAndLength() {
        val angel = MusicMetadata("A Cruel Angel's Thesis", "Yoko Takahashi")
        val apple = mapOf("AR" to appleSong("A Cruel Angel's Thesis (Director's Edit Version)", "Yoko Takahashi", 245_093))
        val named = "残酷な天使のテーゼ - Zankoku na Tenshi no Thesis"
        fun find(songs: List<String>) = runBlocking {
            namesAndTabs(songs = songs, apple = apple)
            matcher().find(MusicService.YOUTUBE_MUSIC, angel)
        }
        // Its artist and its length, to the second, are the song's, whatever it's called.
        assertEquals(
            "https://music.youtube.com/watch?v=xyVatKhd4s4",
            find(listOf(youTubeMusicRow(named, "Yoko Takahashi • Zankoku na Tenshi no Thesis • 4:06", videoId = "xyVatKhd4s4")))
        )
        // Not another artist's, another length, or a title in the same script, which is compared by its words.
        assertNull(find(listOf(youTubeMusicRow(named, "Someone Else • Zankoku na Tenshi no Thesis • 4:06", videoId = "other000000"))))
        assertNull(find(listOf(youTubeMusicRow(named, "Yoko Takahashi • Zankoku na Tenshi no Thesis • 4:20", videoId = "longer00000"))))
        assertNull(find(listOf(youTubeMusicRow("Another Song", "Yoko Takahashi • Another Album • 4:06", videoId = "latin000000"))))
    }

    /** Issue #1250: the link's artist as a row's guest still names the song; only a guest both credits feature doesn't. */
    @Test
    fun theLinksArtistAsARowsGuestIsStillTheArtist() {
        val angel = MusicMetadata("A Cruel Angel's Thesis", "Yoko Takahashi")
        fun find(artist: String) = runBlocking {
            namesAndTabs(songs = listOf(youTubeMusicRow("残酷な天使のテーゼ", "$artist • 残酷な天使のテーゼ • 4:06", videoId = "guest000000")),
                apple = mapOf("AR" to appleSong("A Cruel Angel's Thesis", "Yoko Takahashi", 245_000)))
            matcher().find(MusicService.YOUTUBE_MUSIC, angel)
        }
        assertEquals("https://music.youtube.com/watch?v=guest000000", find("Other Band feat. Yoko Takahashi"))
        assertNull(find("Other Band feat. Someone Else"))
    }

    @Test
    fun aRowInAnotherScriptThatSaysItIsAnotherTakeIsNotTheSong() {
        val angel = MusicMetadata("A Cruel Angel's Thesis", "Yoko Takahashi")
        val studio = appleSong("A Cruel Angel's Thesis", "Yoko Takahashi", 245_000, album = "残酷な天使のテーゼ")
        fun row(name: String, id: String, album: String = "残酷な天使のテーゼ", artist: String = "Yoko Takahashi", length: String = "4:06") =
            youTubeMusicRow(name, "$artist • $album • $length", videoId = id)
        fun find(vararg songs: String, apple: String = studio, song: MusicMetadata = angel, other: Map<String, String> = emptyMap()) = runBlocking {
            namesAndTabs(songs = songs.toList(), apple = mapOf("AR" to apple), elsewhere = other)
            matcher().find(MusicService.YOUTUBE_MUSIC, song)
        }
        fun url(id: String) = "https://music.youtube.com/watch?v=$id"
        // Issue #945: the karaoke, as long as the song, and the other takes Issues #983 and #992 name, by their tags, open nothing.
        for ((at, name) in listOf(
            "残酷な天使のテーゼ (オフ・ヴォーカル)", "残酷な天使のテーゼ (TV Size)", "残酷な天使のテーゼ (TV Edit)", "残酷な天使のテーゼ (OP Size)",
            "残酷な天使のテーゼ (TVバージョン)", "残酷な天使のテーゼ (ショートバージョン)", "残酷な天使のテーゼ (Short)", "残酷な天使のテーゼ (ライブ)", "残酷な天使のテーゼ (ライヴ)",
            "残酷な天使のテーゼ (Live from Budokan)", "残酷な天使のテーゼ (カヴァー)", "残酷な天使のテーゼ (カラオケ)"
        ).withIndex()) {
            assertNull(name, find(row(name, "take%07d".format(at))))
        }
        // Nor does the album that's live, though the row's name is plain (Issues #983, #992).
        assertNull(find(row("残酷な天使のテーゼ", "album000000", album = "Live at Budokan")))
        // The plain row beside a take is the song, wherever the take is. A compilation named Live Best is no live album.
        assertEquals(url("plain000000"), find(row("残酷な天使のテーゼ (オフ・ヴォーカル)", "karaoke0000"), row("残酷な天使のテーゼ", "plain000000")))
        assertEquals(url("best0000000"), find(row("残酷な天使のテーゼ", "best0000000", album = "Live Best")))
        // Beside a take, a row only known by its artist and length opens as it does alone, as the song may be written otherwise;
        // but not beside a take the song's name in Japan's store names, as that is the song, and the row is not its studio recording.
        assertEquals(url("other000000"), find(row("残酷な天使のテーゼ (ライブ)", "live0000000"), row("魂のルフラン", "other000000")))
        val named = mapOf("JP" to appleSong("残酷な天使のテーゼ", "高橋洋子", 245_000))
        assertNull(find(row("残酷な天使のテーゼ - Live", "live0000000"), row("魂のルフラン", "other000000"), other = named))
        assertNull(find(row("残酷な天使のテーゼ (ライブ)", "live0000000"), row("魂のルフラン", "other000000"), other = named))
        namesAndTabs(songs = listOf(row("残酷な天使のテーゼ (ライブ)", "live0000000"), row("魂のルフラン", "other000000")), apple = mapOf("AR" to studio), elsewhere = named)
        assertNull(runBlocking { ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> 1 }).find(MusicService.YOUTUBE_MUSIC, angel) })
        // A link naming a live album does not yield a competing live row to a plain studio video, even when Apple only lists a studio album.
        namesAndTabs(
            songs = listOf(row("残酷な天使のテーゼ (ライブ)", "live0000000", album = "Live at Budokan"), row("魂のルフラン", "other000000")),
            videos = listOf(youTubeMusicRow("A Cruel Angel's Thesis", "Yoko Takahashi • 1M views • 4:06", videoId = "plain000000")),
            apple = mapOf("AR" to studio)
        )
        assertEquals(url("live0000000"), runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, angel.copy(album = "Live at Budokan", lengthMs = 245_000)) })
        // A show's name or a credit in a tag is no take.
        assertEquals(url("show0000000"), find(row("残酷な天使のテーゼ (TVアニメ「ライブ」オープニングテーマ)", "show0000000")))
        assertEquals(url("credit00000"), find(row("残酷な天使のテーゼ (Live Crew)", "credit00000", artist = "Yoko Takahashi & Live Crew")))
        // The song's own name, or Apple's, may say the take: a live title, or a live album Apple has it on, or editions of different
        // lengths, one of which a live row may be.
        assertEquals(url("live0000000"), find(row("残酷な天使のテーゼ (ライブ)", "live0000000"), song = MusicMetadata("A Cruel Angel's Thesis (Live)", "Yoko Takahashi"),
            apple = appleSong("A Cruel Angel's Thesis (Live)", "Yoko Takahashi", 245_000)))
        val onLiveAlbum = appleSong("A Cruel Angel's Thesis", "Yoko Takahashi", 245_000, album = "Live at Budokan")
        assertEquals(url("live0000000"), find(row("残酷な天使のテーゼ (ライブ)", "live0000000"), apple = onLiveAlbum))
        assertEquals(url("album000000"), find(row("残酷な天使のテーゼ", "album000000", album = "Live at Budokan"), apple = onLiveAlbum))
        val twoLengths = studio + "," + appleSong("A Cruel Angel's Thesis", "Yoko Takahashi", 251_000, id = 8, album = "Another Album")
        assertEquals(url("live0000000"), find(row("残酷な天使のテーゼ (ライブ)", "live0000000", length = "4:11"), apple = twoLengths))
        // But a karaoke row stays out where Apple knows two lengths, as it's as long as the studio song, whichever.
        assertNull(find(row("残酷な天使のテーゼ (オフ・ヴォーカル)", "karaoke0000", length = "4:11"), apple = twoLengths))
        // Recordings of one length, or within three seconds of each other, are one recording: a live row isn't the song then.
        fun editions(vararg lengthsMs: Long) = lengthsMs.withIndex().joinToString(",") { (at, ms) -> appleSong("A Cruel Angel's Thesis", "Yoko Takahashi", ms, id = 7L + at, album = "Album $at") }
        assertNull(find(row("残酷な天使のテーゼ (ライブ)", "live0000000"), apple = editions(245_000, 245_000)))
        assertNull(find(row("残酷な天使のテーゼ (ライブ)", "live0000000"), apple = editions(245_000, 248_000)))
        assertEquals(url("live0000000"), find(row("残酷な天使のテーゼ (ライブ)", "live0000000"), apple = editions(245_000, 248_001)))
        // A title's other letters, or marks, don't make a Latin spelling another script's.
        assertNull(find(row("Café 〇", "mark0000000")))
        // Another song by the artist, as long, with nothing to say it isn't, opens: no evidence takes it away (Issues #945, #983).
        assertEquals(url("other000000"), find(row("魂のルフラン", "other000000", length = "4:04")))
        // Once Japan's store names the song in kanji, a row with completely disjoint kanji is rejected even alone (Issue #983).
        assertNull(find(row("魂のルフラン", "other000000", length = "4:04"), other = named))
    }

    @Test
    fun theAlbumTagKeepsAnotherRecordingOutOfAStudioSearch() = runBlocking {
        val studio = youTubeMusicRow("Live Forever", "AC/DC • Hits (2019 Remaster) • 1:30", videoId = "studio00000")
        val link = MusicMetadata("Live Forever", "AC/DC", lengthMs = 90_000)
        for (tag in listOf("(MTV Unplugged) (Instrumental)", "[Remix]", "(Acoustic)", "(Karaoke Version)", "（伴奏）", "【リミックス】", "- 커버")) {
            val other = youTubeMusicRow("Live Forever", "AC/DC • Hits $tag • 1:30", videoId = "another0000")
            for (rows in listOf(listOf(other, studio), listOf(studio, other), listOf(other))) {
                namesAndTabs(songs = rows)
                val expected = "https://music.youtube.com/watch?v=studio00000".takeIf { studio in rows }
                assertEquals(tag, expected, ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 }).find(MusicService.YOUTUBE_MUSIC, link))
            }
        }
    }

    @Test
    fun theAlbumCanBeMissingOrKaraokeCanBeTheRequestedTake() = runBlocking {
        val link = MusicMetadata("Song", "Artist", lengthMs = 90_000)
        val url = "https://music.youtube.com/watch?v=studio00000"
        namesAndTabs(songs = listOf(youTubeMusicRow("Song", "Artist", videoId = "studio00000")))
        assertEquals(url, matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
        val row = youTubeMusicRow("曲", "Artist • Hits (Karaoke) • 1:30", videoId = "studio00000")
        for (requested in listOf(link.copy(title = "Song (Karaoke)"), link.copy(album = "Hits (Karaoke)"))) {
            namesAndTabs(songs = listOf(row))
            assertEquals(url, ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 }).find(MusicService.YOUTUBE_MUSIC, requested))
        }
    }

    @Test
    fun onlyTheLinksOrTheCatalogsAlbumCanIdentifyATaggedRecording() = runBlocking {
        val link = MusicMetadata("Song", "Artist", lengthMs = 90_000)
        val album = "Hits (Remix)"
        val remix = youTubeMusicRow("Song", "Artist • $album • 1:30", videoId = "remix000000")
        val plain = youTubeMusicRow("Song", "Artist • Hits • 1:30", videoId = "studio00000")
        val catalog = appleSong("Song", "Artist", 90_000, album = album)
        for (rows in listOf(listOf(plain, remix), listOf(remix, plain))) {
            namesAndTabs(songs = rows, apple = mapOf("US" to catalog))
            assertEquals("https://music.youtube.com/watch?v=remix000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
            assertEquals("https://music.youtube.com/watch?v=studio00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, link.copy(album = "Hits")))
            namesAndTabs(songs = rows)
            assertEquals("https://music.youtube.com/watch?v=remix000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, link.copy(album = album)))
            assertEquals("https://music.youtube.com/watch?v=remix000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, link.copy(title = "Song (Remix)")))
        }
        // A near match from a different artist or a recording of another length is no proof.
        for (other in listOf(appleSong("Song", "Artist", 150_000, album = album), appleSong("Song", "Another", 90_000, album = album))) {
            namesAndTabs(songs = listOf(remix), apple = mapOf("US" to other))
            assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, link))
        }
    }

    @Test
    fun anAcousticLabelAloneDoesNotIdentifyAPickersSong() = runBlocking {
        val link = MusicMetadata("Fake Song (Acústico)", "Fake Band", lengthMs = 90_000)
        namesAndTabs(songs = listOf(youTubeMusicRow("Tsuzuku (Acoustic)", "偽バンド • Live Best • 1:30", videoId = "another0000")))
        assertNull(ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 }).find(MusicService.YOUTUBE_MUSIC, link))
    }

    @Test
    fun aLiveRemixAlbumDoesNotExcuseALiveRow() = runBlocking {
        val link = MusicMetadata("Song", "Artist", lengthMs = 90_000)
        for (tag in listOf("(Live Remix)", "(Live Cover)", "(Live Acoustic)", "(En Vivo Remix)", "- Live Remix", "(ライブ リミックス)",
            "(ライブ カバー)", "(Unplugged) (Remix)", "(Live) (Karaoke)", "(라이브 리믹스)", "(現場 混音)")) {
            val album = "Hits $tag"
            val live = youTubeMusicRow("Song (Live)", "Artist • $album • 1:30", videoId = "live0000000")
            namesAndTabs(songs = listOf(live), apple = mapOf("US" to appleSong("Song", "Artist", 90_000, album = album)))
            assertNull(tag, ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 }).find(MusicService.YOUTUBE_MUSIC, link))
        }
    }

    @Test
    fun anAlbumOrANameThatSaysOneTakeLetsOnlyThatTakeIn() {
        val angel = MusicMetadata("A Cruel Angel's Thesis", "Yoko Takahashi")
        fun find(row: String, album: String, linkAlbum: String? = null) = runBlocking {
            val rows = listOf(youTubeMusicRow(row, "Yoko Takahashi • 残酷な天使のテーゼ • 4:06", videoId = "take0000000"))
            namesAndTabs(songs = rows, apple = mapOf("AR" to appleSong("A Cruel Angel's Thesis", "Yoko Takahashi", 245_000, album = album)))
            matcher().find(MusicService.YOUTUBE_MUSIC, angel.copy(album = linkAlbum))
        }
        // Issue #1552: Apple's album says which take the song is, and a row of another take is another recording.
        for ((album, row) in listOf(
            "残酷な天使のテーゼ (Live) (Karaoke)" to "残酷な天使のテーゼ (Remix)",
            "残酷な天使のテーゼ (Karaoke Version)" to "残酷な天使のテーゼ (Remix)",
            "残酷な天使のテーゼ (Karaoke Version)" to "残酷な天使のテーゼ (Instrumental)",
            "残酷な天使のテーゼ (Karaoke Version)" to "残酷な天使のテーゼ (オフ・ヴォーカル)",
            "残酷な天使のテーゼ (Instrumental)" to "残酷な天使のテーゼ (カラオケ)",
            "残酷な天使のテーゼ (Cover)" to "残酷な天使のテーゼ (Remix)",
            "残酷な天使のテーゼ (Remix)" to "残酷な天使のテーゼ (Cover)",
            "Live at Budokan" to "残酷な天使のテーゼ (カラオケ)",
            "残酷な天使のテーゼ (Karaoke Version)" to "残酷な天使のテーゼ (ライブ)",
            "MTV Unplugged" to "残酷な天使のテーゼ (カラオケ)",
            "MTV Unplugged" to "残酷な天使のテーゼ (Remix)"
        )) {
            assertNull("$row on $album", find(row, album))
        }
        // A row of the album's take is the song, however it writes that take.
        for ((album, row) in listOf(
            "残酷な天使のテーゼ (Live) (Karaoke)" to "残酷な天使のテーゼ (カラオケ)",
            "残酷な天使のテーゼ (Karaoke Version)" to "残酷な天使のテーゼ (Karaoke)",
            "残酷な天使のテーゼ (Karaoke Version)" to "残酷な天使のテーゼ (カラオケ)",
            "残酷な天使のテーゼ (Instrumental)" to "残酷な天使のテーゼ (オフ・ヴォーカル)",
            "残酷な天使のテーゼ (Remix)" to "残酷な天使のテーゼ (リミックス)",
            "残酷な天使のテーゼ (Cover)" to "残酷な天使のテーゼ (カバー)",
            "Live at Budokan" to "残酷な天使のテーゼ (ライブ)",
            "MTV Unplugged" to "残酷な天使のテーゼ (Unplugged)",
            "MTV Unplugged in New York" to "残酷な天使のテーゼ (Unplugged in New York)",
            "Quiet Rooms (Unplugged Version)" to "残酷な天使のテーゼ (Acoustic)",
            "Quiet Rooms (MTV Unplugged)" to "残酷な天使のテーゼ (アンプラグド)",
            "MTV Unplugged" to "残酷な天使のテーゼ (ライブ)"
        )) {
            assertEquals("$row on $album", "https://music.youtube.com/watch?v=take0000000", find(row, album))
        }
        // A loose word names the same recording as it does in a tag. A generic version word still leaves the kind open.
        fun named(title: String, row: String) = runBlocking {
            val rows = listOf(youTubeMusicRow(row, "Yoko Takahashi • 残酷な天使のテーゼ • 4:06", videoId = "take0000000"))
            namesAndTabs(songs = rows, apple = mapOf("AR" to appleSong(title, "Yoko Takahashi", 245_000, album = "Album")))
            matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, "Yoko Takahashi"))
        }
        for ((title, row) in listOf(
            "A Cruel Angel's Thesis Remix" to "残酷な天使のテーゼ (カラオケ)",
            "A Cruel Angel's Thesis Acoustic Mix" to "残酷な天使のテーゼ (Cover)",
            "A Cruel Angel's Thesis (Karaoke Version)" to "残酷な天使のテーゼ (Remix)",
            "A Cruel Angel's Thesis (Karaoke Version)" to "残酷な天使のテーゼ (Cover)",
            "A Cruel Angel's Thesis (Remix)" to "残酷な天使のテーゼ (カラオケ)",
            "A Cruel Angel's Thesis (Live)" to "残酷な天使のテーゼ (カラオケ)",
            "A Cruel Angel's Thesis Live ver." to "残酷な天使のテーゼ (カラオケ)",
            "A Cruel Angel's Thesis Live ver." to "残酷な天使のテーゼ (Remix)"
        )) {
            assertNull("$row for $title", named(title, row))
        }
        for ((title, row) in listOf(
            "A Cruel Angel's Thesis (Karaoke Version)" to "残酷な天使のテーゼ (カラオケ)",
            "A Cruel Angel's Thesis (Remix)" to "残酷な天使のテーゼ (Remix)",
            "A Cruel Angel's Thesis Remix" to "残酷な天使のテーゼ (Remix)",
            "A Cruel Angel's Thesis Mix" to "残酷な天使のテーゼ (Remix)",
            "A Cruel Angel's Thesis Session" to "残酷な天使のテーゼ (Remix)",
            "A Cruel Angel's Thesis Ver" to "残酷な天使のテーゼ (Remix)",
            "A Cruel Angel's Thesis (Live)" to "残酷な天使のテーゼ (ライブ)",
            "A Cruel Angel's Thesis Live ver." to "残酷な天使のテーゼ (ライブ)"
        )) {
            assertEquals("$row for $title", "https://music.youtube.com/watch?v=take0000000", named(title, row))
        }
        // The link's own album, as Spotify's, says its take the same way, where Apple's says none.
        assertNull(find("残酷な天使のテーゼ (Remix)", "残酷な天使のテーゼ", linkAlbum = "残酷な天使のテーゼ (Karaoke Version)"))
        assertEquals("https://music.youtube.com/watch?v=take0000000",
            find("残酷な天使のテーゼ (カラオケ)", "残酷な天使のテーゼ", linkAlbum = "残酷な天使のテーゼ (Karaoke Version)"))
        assertEquals("https://music.youtube.com/watch?v=take0000000",
            find("残酷な天使のテーゼ (Unplugged)", "残酷な天使のテーゼ", linkAlbum = "MTV Unplugged"))
        assertNull(find("残酷な天使のテーゼ (Remix)", "残酷な天使のテーゼ", linkAlbum = "MTV Unplugged"))
        // A link's live album is read past its trailing credit or edition, where liveAlbum alone rejects it.
        assertEquals("https://music.youtube.com/watch?v=take0000000",
            find("残酷な天使のテーゼ (ライブ)", "残酷な天使のテーゼ", linkAlbum = "残酷な天使のテーゼ Live Ver. feat. Guest"))
        assertNull(find("残酷な天使のテーゼ (ライブ)", "残酷な天使のテーゼ", linkAlbum = "残酷な天使のテーゼ Live Wire feat. Guest"))
        // The picker also holds a live row to an album that says live, not another take on the same album.
        val stayWithMe = MusicMetadata("Stay With Me", "Miki Matsubara")
        val picker = ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> 0 })
        fun pickLiveOn(album: String) = runBlocking {
            val rows = listOf(youTubeMusicRow("真夜中のドア (ライブ)", "松原みき • $album • 5:18", videoId = "live0000000"))
            namesAndTabs(songs = rows, apple = mapOf("AR" to appleSong("Stay With Me", "Miki Matsubara", 312_000, album = album)))
            picker.find(MusicService.YOUTUBE_MUSIC, stayWithMe)
        }
        assertNull(pickLiveOn("Pocket Park (Remix)"))
        assertEquals("https://music.youtube.com/watch?v=live0000000", pickLiveOn("Pocket Park (Live)"))
    }

    @Test
    fun anOffLengthOtherTakeRowStillGuardsVideoFallback() = runBlocking {
        // An off-length other-script row of another take still flags a conflicting length so mismatched videos do not open.
        val editions = appleSong("Ballade", "Fake Band", 90_000, album = "Fake Album") + "," +
            appleSong("Ballade", "Fake Band", 180_000, id = 8, album = "Live at Budokan")
        val offVocal = youTubeMusicRow("こころ (オフ・ヴォーカル)", "Fake Band • Live Best • 1:32", videoId = "song0000000")
        val fan = youTubeMusicRow("Fake Band - Ballade (Full Version)", "Fan • 1M views • 3:00", videoId = "fan00000000")
        namesAndTabs(songs = listOf(offVocal), videos = listOf(fan), apple = mapOf("AR" to editions))
        assertNull(matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Ballade", "Fake Band", lengthMs = 30_000)))

        val longOffVocal = youTubeMusicRow("君と僕 (オフ・ヴォーカル)", "Fake Band • Live Best • 3:00", videoId = "song0000001")
        val otherVideo = youTubeMusicRow("さようなら", "Fake Band - Topic • 1M views • 1:34", videoId = "vid00000000")
        namesAndTabs(songs = listOf(longOffVocal), videos = listOf(otherVideo), apple = mapOf("AR" to editions))
        val picker = ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> 0 })
        assertNull(picker.find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Ballade", "Fake Band", lengthMs = 90_000)))

        val acoustic = youTubeMusicRow("さくら (Acoustic)", "Fake Band • Fake Album • 1:32", videoId = "song0000002")
        val shortVideo = youTubeMusicRow("Fake Song (Instrumental) (Full Version)", "Fake Band • 1M views • 0:30", videoId = "vid00000001")
        namesAndTabs(songs = listOf(acoustic), videos = listOf(shortVideo),
            apple = mapOf("AR" to appleSong("Fake Song (Instrumental)", "Fake Band", 90_000, album = "Fake Album")))
        assertNull(matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Fake Song (Instrumental)", "Fake Band", lengthMs = 180_000)))
    }

    @Test
    fun aSongInAnotherScriptMayBeAsFarFromTheKnownLengthAsTheSameSongIsAndNoFarther() {
        val angel = MusicMetadata("A Cruel Angel's Thesis", "Yoko Takahashi")
        val named = "残酷な天使のテーゼ - Zankoku na Tenshi no Thesis"
        fun find(length: String) = runBlocking {
            namesAndTabs(songs = listOf(youTubeMusicRow(named, "Yoko Takahashi • Zankoku na Tenshi no Thesis • $length", videoId = "xyVatKhd4s4")), apple = mapOf("AR" to appleSong("A Cruel Angel's Thesis", "Yoko Takahashi", 245_000)))
            matcher().find(MusicService.YOUTUBE_MUSIC, angel)
        }
        // 3 s past the known 4:05 is the same song; a second more is not, and nor is 3 s short of it, or a second less.
        assertEquals("https://music.youtube.com/watch?v=xyVatKhd4s4", find("4:08"))
        assertNull(find("4:09"))
        assertEquals("https://music.youtube.com/watch?v=xyVatKhd4s4", find("4:02"))
        assertNull(find("4:01"))
    }

    @Test
    fun aRerecordingCannotReplaceASongEvenWhenItsLengthMatches() {
        val song = MusicMetadata("Song", "Band")
        val watch = "https://music.youtube.com/watch?v="
        for (label in listOf("From THE FIRST TAKE", "G.E.M.重生版")) {
            val title = "Song ($label)"
            val rerecorded = youTubeMusicRow(title, "Band • New Album • 3:59", videoId = "rerecorded0")
            val original = youTubeMusicRow("Song", "Band • Original Album • 4:00", videoId = "original000")
            namesAndTabs(songs = listOf(rerecorded, original))
            for (length in listOf(null, 239_000L, 241_000L)) {
                assertEquals(label, watch + "original000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = length)) })
            }
            // The requested title can name the re-recording, including a plain row whose album alone says so.
            assertEquals(watch + "rerecorded0", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song.copy(title = title)) })
            namesAndTabs(songs = listOf(youTubeMusicRow("Song", "Band • $title • 3:59", videoId = "rerecorded0"), original))
            assertEquals(watch + "original000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
            assertEquals(watch + "rerecorded0", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song.copy(title = title)) })
            // The linked length must not bring the excluded row back through the live-album fallback.
            namesAndTabs(songs = listOf(original, youTubeMusicRow("Song (Live)", "Band • Live at Venue ($label) • 4:30", videoId = "rerecorded0")))
            assertEquals(watch + "original000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = 270_000)) })
        }
    }

    @Test
    fun aRerecordingInAnotherScriptCannotBeInferredFromItsLength() {
        // Said in its name, or only on its album.
        for ((name, details) in listOf("別の歌 (G.E.M.重生版)" to "Band • New Album • 4:00", "別の歌" to "Band • 別の歌 (G.E.M.重生版) • 4:00")) {
            namesAndTabs(
                songs = listOf(youTubeMusicRow(name, details, videoId = "rerecorded0")),
                apple = mapOf("AR" to appleSong("Song", "Band", 240_000))
            )
            assertNull(details, runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band")) })
        }
        // The same row with no label is the song.
        namesAndTabs(
            songs = listOf(youTubeMusicRow("別の歌", "Band • New Album • 4:00", videoId = "original0")),
            apple = mapOf("AR" to appleSong("Song", "Band", 240_000))
        )
        assertEquals("https://music.youtube.com/watch?v=original0", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band")) })
    }

    @Test
    fun anAlbumNamedOnlyALiveWordIsALiveAlbum() = runBlocking {
        // Apple has the song on "Live", or "En Vivo": the live album, so its row is the live take, as on main, whichever
        // comes first and whether the link names the album or not.
        for (album in listOf("Live", "En Vivo")) for (linkAlbum in listOf(null, album)) for (liveFirst in listOf(true, false)) {
            val live = youTubeMusicRow("Song", "Artist • $album • 1:30", videoId = "live0000000")
            val studio = youTubeMusicRow("Song", "Artist • Hits • 1:30", videoId = "studio00000")
            namesAndTabs(songs = if (liveFirst) listOf(live, studio) else listOf(studio, live),
                apple = mapOf("US" to appleSong("Song", "Artist", 90_000, album = album)))
            val song = MusicMetadata("Song", "Artist", album = linkAlbum, lengthMs = 90_000)
            assertEquals("$album $linkAlbum $liveFirst", "https://music.youtube.com/watch?v=live0000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aSongOpensAsTheTakeItsAlbumSaysItIs() {
        // Apple Music and Deezer name a concert's songs plainly, and only their album "(Live)". The studio song has the same name,
        // and an instrumental lasts as long as the sung one, so neither its name nor its length tells them apart.
        val studio = youTubeMusicRow("Song", "Artist • Hits • 1:30", videoId = "studio00000")
        fun opens(album: String, vararg rows: String, service: MusicService = MusicService.YOUTUBE_MUSIC): String? {
            namesAndTabs(songs = rows.toList(), apple = mapOf("US" to appleSong("Song", "Artist", 90_000, album = album)))
            return runBlocking { matcher("US").find(service, MusicMetadata("Song", "Artist", album = album, lengthMs = 90_000)) }
        }
        val own = "https://music.youtube.com/watch?v=take0000000"
        for ((album, title, itsAlbum) in listOf(
            Triple("Hits (Live)", "Song", "Hits (Live)"), Triple("Hits (Live)", "Song (Live)", "Hits"), Triple("Hits (Live)", "Song (Live)", "Best"),
            Triple("Miles de Voces en Vivo (Live)", "Song (En Vivo)", "Miles de Voces"), Triple("Live at Budokan", "Song (Live at Budokan)", "Budokan"),
            Triple("Hits (MTV Unplugged)", "Song (Live)", "Best"), Triple("Hits (MTV Unplugged)", "Song (Unplugged)", "Best"),
            Triple("Hits (Instrumental)", "Song", "Hits (Instrumental)"), Triple("Hits (Instrumental)", "Song (Instrumental)", "Hits"),
            Triple("Hits (Instrumentals)", "Song", "Hits (Instrumentals)"), Triple("Hits (Instrumentals)", "Song (Instrumental)", "Hits"),
            Triple("Hits (Demos)", "Song (Demo)", "Best"), Triple("Hits (Acapellas)", "Song (Acapella)", "Best"),
            Triple("Hits (Karaoke Version)", "Song (Karaoke Version)", "Best"), Triple("Hits (Acoustic)", "Song (Acoustic)", "Best"),
            Triple("Hits (Acoustic)", "Song", "Best (Acoustic)"), Triple("Hits (Remixes)", "Song", "Hits (Remixes)")
        )) {
            val take = youTubeMusicRow(title, "Artist • $itsAlbum • 1:30", videoId = "take0000000")
            assertEquals("$album, $title", listOf(own, own, own), listOf(opens(album, take), opens(album, take, studio), opens(album, studio, take)))
            assertEquals("https://www.youtube.com/watch?v=take0000000", opens(album, studio, take, service = MusicService.YOUTUBE))
        }
        // With only the studio song there, or another take, it's searched for.
        val remix = youTubeMusicRow("Song (Remix)", "Artist • Best • 1:30", videoId = "remix000000")
        for (album in listOf("Hits (Live)", "Live at Budokan", "Hits (MTV Unplugged)", "Hits (Instrumental)", "Hits (Instrumentals)", "Hits (Acoustic)", "Hits (Karaoke Version)")) {
            assertEquals(album, listOf(null, null, null), listOf(opens(album, studio), opens(album, remix), opens(album, studio, remix)))
        }
        // An album that says no take, or a title that says one itself, changes nothing.
        val hits = "https://music.youtube.com/watch?v=studio00000"
        assertEquals(hits, opens("Hits (Deluxe)", studio, youTubeMusicRow("Song (Live)", "Artist • Best • 1:30", videoId = "take0000000")))
    }

    @Test
    fun aSingleNamedAfterItsLiveWordSongIsNoLiveAlbum() = runBlocking {
        // "Live" on "Live" is a single named after its song, not a live album: it opens as the single "Song" on "Song" does,
        // by the album the link or Apple names, else by its place. A title in wide letters, "ＬＩＶＥ", or with a sign, "Live™", is the same name.
        fun opens(title: String, album: String, ownFirst: Boolean, linkAlbum: String?, appleAlbum: String): String? {
            val own = youTubeMusicRow(title, "Artist • $album • 1:30", videoId = "single00000")
            val other = youTubeMusicRow(title, "Artist • Grandes Exitos • 1:30", videoId = "hits0000000")
            namesAndTabs(songs = if (ownFirst) listOf(own, other) else listOf(other, own), apple = mapOf("US" to appleSong(title, "Artist", 90_000, album = appleAlbum)))
            return runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, "Artist", album = linkAlbum, lengthMs = 90_000)) }
        }
        for ((title, album) in listOf("Live" to "Live", "En Vivo" to "En Vivo", "ＬＩＶＥ" to "Live", "Live" to "ＬＩＶＥ", "Live™" to "Live")) {
            for (ownFirst in listOf(true, false)) for (linkAlbum in listOf(true, false)) for (appleAlbum in listOf(true, false)) {
                fun named(name: String, on: String) = opens(name, on, ownFirst, on.takeIf { linkAlbum }, if (appleAlbum) on else "Grandes Exitos")
                assertEquals("$title $ownFirst $linkAlbum $appleAlbum", named("Song", "Song"), named(title, album))
            }
            assertEquals(title, "https://music.youtube.com/watch?v=hits0000000", opens(title, album, true, null, "Grandes Exitos"))
            assertEquals(title, "https://music.youtube.com/watch?v=single00000", opens(title, album, false, null, album))
            // The link's single opens its own row.
            assertEquals(title, "https://music.youtube.com/watch?v=single00000", opens(title, album, true, album, album))
            assertEquals(title, "https://music.youtube.com/watch?v=single00000", opens(title, album, false, album, album))
        }
    }

    @Test
    fun anAlbumOfApplesThatSaysOnlyARemixDoesNotExcuseALiveRow() {
        // Apple has the song on the row's own album, but that album says remix, not live: the row's live tag is still another take.
        val song = MusicMetadata("Song", "Artist", lengthMs = 90_000)
        val picker = ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 })
        for (title in listOf("Song (Live)", "ソング (Live)")) {
            namesAndTabs(songs = listOf(youTubeMusicRow(title, "Artist • Album (Remix) • 1:30", videoId = "live0000000")),
                apple = mapOf("US" to appleSong("Song", "Artist", 90_000, album = "Album (Remix)")))
            assertNull(title, runBlocking { picker.find(MusicService.YOUTUBE_MUSIC, song) })
        }
    }

    @Test
    fun anAlbumOfApplesThatSaysUnpluggedExcusesItsLiveRow() {
        // "Unplugged" says how a live take was played, so the picker may pick a live row on Apple's "Quiet Rooms (Unplugged)",
        // and "(MTV Unplugged)" names an unplugged concert, so it excuses its live row too (Issue #1582). A tag that says
        // another take besides, as "(Session Remix)" does, excuses nothing, as "(Remix)" doesn't. Without the picker, main
        // opens none of them: the row's live tag is not the plain link's song.
        val song = MusicMetadata("Song", "Artist", lengthMs = 90_000)
        val picker = ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 })
        // A place's or a session's name after "Unplugged" may hold a word that names a take elsewhere, as "Bass" or "Mix" does,
        // and "Unplugged" reads in any script or width, as main read "(アンプラグド)".
        val albums = listOf("Quiet Rooms (Unplugged)", "Quiet Rooms (2019 Unplugged)", "Quiet Rooms [Unplugged]", "Quiet Rooms - Unplugged",
            "Quiet Rooms (Live)", "Quiet Rooms (MTV Unplugged)", "Quiet Rooms (Unplugged at the Bass Concert Hall)", "Quiet Rooms (Unplugged at the Mix Lounge)",
            "Quiet Rooms (Unplugged Piano Session)", "Quiet Rooms (アンプラグド)", "Quiet Rooms (언플러그드)", "Quiet Rooms (Ｕｎｐｌｕｇｇｅｄ)",
            "Quiet Rooms (アンプラグド・ピアノ・セッション)", "Quiet Rooms (Unplugged at ギター Hall)").map { it to true } + listOf("Quiet Rooms (Session Remix)", "Quiet Rooms (Tour Remix)",
            "Quiet Rooms (Concert Cover)", "Quiet Rooms (MTV Remix)", "Quiet Rooms (Ver. Remix)", "Quiet Rooms (Unplugged Remix)",
            "Quiet Rooms (アンプラグド Remix)", "Quiet Rooms (언플러그드 Remix)", "Quiet Rooms (Unplugged Remix Version)", "Quiet Rooms (Unplugged Remix 2019)",
            "Quiet Rooms (Unplugged Remixes)").map { it to false }
        for ((album, picked) in albums) {
            for ((which, finder) in listOf("plain" to matcher("US"), "picker" to picker)) {
                namesAndTabs(songs = listOf(youTubeMusicRow("Song (Live)", "Artist • $album • 1:30", videoId = "live0000000")),
                    apple = mapOf("US" to appleSong("Song", "Artist", 90_000, album = album)))
                val found = runBlocking { finder.find(MusicService.YOUTUBE_MUSIC, song) }
                assertEquals("$album $which", "https://music.youtube.com/watch?v=live0000000".takeIf { picked && finder === picker }, found)
            }
        }
    }

    @Test
    fun aRerecordingCannotBePickedAsASongOrVideo() {
        val song = MusicMetadata("Song", "Band")
        val picker = ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> 0 })
        for (title in listOf("別の歌 - From THE FIRST TAKE", "別の歌 (G.E.M.重生版) - Another Name")) {
            val row = youTubeMusicRow(title, "Band • New Album • 4:00", videoId = "rerecorded0")
            namesAndTabs(songs = listOf(row))
            assertNull(title, runBlocking { picker.find(MusicService.YOUTUBE_MUSIC, song) })
            namesAndTabs(videos = listOf(row))
            assertNull(title, runBlocking { picker.find(MusicService.YOUTUBE_MUSIC, song) })
            // A request for this recording can still pick it when its name is not known locally.
            assertEquals("https://music.youtube.com/watch?v=rerecorded0", runBlocking {
                picker.find(MusicService.YOUTUBE_MUSIC, song.copy(title = "Song ($title)"))
            })
        }
    }

    @Test
    fun aRerecordingLabelDoesNotFilterAlbumOrArtistNames() {
        for (label in listOf("From THE FIRST TAKE", "G.E.M.重生版")) {
            val title = "Collection ($label)"
            respond(youTubeMusicPage(youTubeMusicRow(title, "Album • Band • 2025", browseId = "collection0")))
            for (type in listOf(ItemType.ALBUM, ItemType.ARTIST)) {
                val path = if (type == ItemType.ALBUM) "browse" else "channel"
                assertEquals("https://music.youtube.com/$path/collection0", runBlocking {
                    matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, "Band", type))
                })
            }
        }
    }

    @Test
    fun anArtistCanBeCreditedByTwoKnownNamesTogether() {
        val song = MusicMetadata("Song", "Fake Band")
        val known = listOf("Fake Band", "偽バンド", "Fake Band 偽バンド", "偽バンド Fake Band")
        for (title in listOf("Song", "偽の歌", "別の歌")) {
            for (credit in known + listOf("Fake Band 偽のバンド", "Unknown 偽バンド", "Fake Band 偽バンド Extra", "Fake Band偽バンド", "Fake Bandx偽バンド")) {
                namesAndTabs(
                    songs = listOf(youTubeMusicRow(title, "$credit • Album • 4:00", videoId = "original000")),
                    apple = mapOf("AR" to appleSong("Song", "Fake Band", 240_000)),
                    elsewhere = mapOf("JP" to appleSong("偽の歌", "偽バンド", 240_000))
                )
                val expected = "https://music.youtube.com/watch?v=original000".takeIf { credit in known }
                assertEquals("$title | $credit", expected, runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
            }
        }
    }

    @Test
    fun aRemixIsFoundOnYouTubeMusicByItsAlbumWhenItsNameLeavesItOut() {
        respond(
            youTubeMusicPage(
                // The original first, and the remix named the same, on its remix album.
                youTubeMusicRow("Twilight Bay City", "S.Kiyotaka & Omega Tribe • NEVER ENDING SUMMER • 4:11", videoId = "original000"),
                youTubeMusicRow("Twilight Bay City", "S.Kiyotaka & Omega Tribe • NEVER ENDING SUMMER REMIX • 4:19", videoId = "remix000000")
            )
        )
        val remix = MusicMetadata("Twilight Bay City (Remix)", "S.Kiyotaka & Omega Tribe")
        assertEquals("https://music.youtube.com/watch?v=remix000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, remix) })
        // Without the remix there, the original doesn't stand in for it.
        respond(youTubeMusicPage(youTubeMusicRow("Twilight Bay City", "S.Kiyotaka & Omega Tribe • NEVER ENDING SUMMER • 4:11", videoId = "original000")))
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, remix) })
    }

    @Test
    fun aSongNamedWithTheFilmItsOfIsFoundOnYouTubeMusicHoweverItSaysSo() {
        respond(youTubeMusicPage(youTubeMusicRow("小幸運(我的少女時代電影主題曲)", "田馥甄 • 小幸運 • 4:26", videoId = "xiaoxingyun")))
        assertEquals("https://music.youtube.com/watch?v=xiaoxingyun", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("小幸運 (電影《我的少女時代》主題曲)", "田馥甄")) })
        // It's searched for without the film, which YouTube Music finds nothing for when it names it otherwise.
        assertTrue(fake.requestBodies.first(), fake.requestBodies.first().contains("\"query\":\"小幸運 田馥甄\""))
    }

    @Test
    fun youTubeMusicMatchesSongsAlbumsAndArtists() {
        respond(
            youTubeMusicPage(
                youTubeMusicRow("Beyoncé Song (Remix)", "Carly Rae Jepsen • Album • 4:14", videoId = "remix000000"),
                youTubeMusicRow("Beyonce Song", "Carly Rae Jepsen & Guest • Album • 3:20", videoId = "exact000000")
            )
        )
        assertEquals("https://music.youtube.com/watch?v=exact000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        assertEquals("https://music.youtube.com/youtubei/v1/search?prettyPrint=false", fake.requestedUrls.last())
        assertTrue(fake.requestBodies.last(), fake.requestBodies.last().contains("EgWKAQIIAWoKEAoQAxAEEAkQBQ=="))

        respond(youTubeMusicPage(youTubeMusicRow("After Hours", "Album • The Weeknd • 2020", browseId = "MPREb_abc")))
        val album = MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM)
        assertEquals("https://music.youtube.com/browse/MPREb_abc", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, album) })
        // A row that leads nowhere is passed over.
        fun leadingTo(id: String) = youTubeMusicRow("After Hours", "Album • The Weeknd • 2020", browseId = id)
        respond(youTubeMusicPage(
            leadingTo("MPREb_abc").replace("navigationEndpoint", "overlay"),
            leadingTo("MPREb_abc").replace("browseEndpoint", "watchEndpoint"),
            leadingTo("MPREb_next")
        ))
        assertEquals("https://music.youtube.com/browse/MPREb_next", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, album) })

        respond(youTubeMusicPage(youTubeMusicRow("The Weeknd", "Artist • 1M monthly audience", browseId = "UC123")))
        val artist = MusicMetadata("The Weeknd", "", ItemType.ARTIST)
        assertEquals("https://music.youtube.com/channel/UC123", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, artist) })

        respond(youTubeMusicPage(youTubeMusicRow("Beyoncé Song", "Someone Else • Album • 3:20", videoId = "other000000")))
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        // Rows without their columns, like a header or an ad, are skipped rather than crashing the search.
        respond(
            youTubeMusicPage(
                """{"musicResponsiveListItemRenderer":{}}""",
                youTubeMusicRow("Beyonce Song", "Carly Rae Jepsen • Album • 3:20", videoId = "after0000000")
            )
        )
        assertEquals("https://music.youtube.com/watch?v=after0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        respond("""{"contents":{}}""")
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
    }

    /** Issue #1302: an album's link with a length opens the row as long as it, as a song's does. */
    @Test
    fun anAlbumLinksLengthPicksItsRow() {
        respond(youTubeMusicPage(
            youTubeMusicRow("After Hours", "Album • The Weeknd • 2020", browseId = "MPREb_year"),
            youTubeMusicRow("After Hours", "Album • The Weeknd • 56:19", browseId = "MPREb_long")
        ))
        val album = MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM, lengthMs = 3_379_000)
        assertEquals("https://music.youtube.com/browse/MPREb_long", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, album) })
        assertEquals("https://music.youtube.com/browse/MPREb_year", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, album.copy(lengthMs = null)) })
    }

    // Over an hour, YouTube Music writes the length with hours too.
    @Test
    fun anHourLongAlbumLinksLengthPicksItsRow() {
        respond(youTubeMusicPage(
            youTubeMusicRow("Fake Album", "Album • Fake Artist • 2020", browseId = "MPREb_year"),
            youTubeMusicRow("Fake Album", "Album • Fake Artist • 1:02:03", browseId = "MPREb_long")
        ))
        val album = MusicMetadata("Fake Album", "Fake Artist", ItemType.ALBUM, lengthMs = 3_723_000)
        assertEquals("https://music.youtube.com/browse/MPREb_long", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, album) })
    }

    /** YouTube Music answers its songs tab with [songs] and its videos tab with [videos]. */
    private fun youTubeMusicTabs(songs: List<String>, videos: List<String>) {
        fake.handler = { request ->
            val asked = FakeSpotify.bodyOf(request)
            FakeSpotify.html(request, youTubeMusicPage(*(if (asked.contains(VIDEOS_TAB)) videos else songs).toTypedArray()))
        }
    }

    /**
     * YouTube Music answers with [songs] and [videos]; Apple's search, by store, with [apple]; its
     * lookup of song 7, by store, with [elsewhere]; and Deezer with [deezer].
     */
    private fun namesAndTabs(
        songs: List<String> = emptyList(),
        videos: List<String> = emptyList(),
        apple: Map<String, String> = emptyMap(),
        elsewhere: Map<String, String> = emptyMap(),
        deezer: String = "[]",
        deezerArtists: String = "[]",
        /** The stores whose searches and lookups fail, as offline; the rest that don't have the song answer with none. */
        failing: Set<String> = emptySet(),
        /** The stores Apple says don't exist, with a 400, as Iran's. */
        noStore: Set<String> = emptySet(),
        /** The stores Apple says are busy, with a 503. */
        busy: Set<String> = emptySet(),
        deezerDown: Boolean = false
    ) {
        fake.handler = { request ->
            val store = request.url.queryParameter("country").orEmpty()
            when {
                request.url.host == "itunes.apple.com" && store in failing -> throw IOException("offline")
                request.url.host == "itunes.apple.com" && store in noStore ->
                    FakeSpotify.html(request, """{"errorMessage":"Invalid value(s) for key(s): [country]"}""", code = 400)
                request.url.host == "itunes.apple.com" && store in busy -> FakeSpotify.html(request, "{}", code = 503)
                request.url.host == "itunes.apple.com" && request.url.encodedPath == "/search" ->
                    FakeSpotify.html(request, """{"results":[${apple[store].orEmpty()}]}""")
                request.url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[${elsewhere[store].orEmpty()}]}""")
                request.url.host == "api.deezer.com" && deezerDown -> throw IOException("Deezer is down")
                request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist" -> FakeSpotify.html(request, """{"data":$deezerArtists}""")
                request.url.host == "api.deezer.com" -> FakeSpotify.html(request, """{"data":$deezer}""")
                else -> FakeSpotify.html(request, youTubeMusicPage(*(if (FakeSpotify.bodyOf(request).contains(VIDEOS_TAB)) videos else songs).toTypedArray()))
            }
        }
    }

    private fun appleSong(title: String, artist: String, lengthMs: Long = 312_000, id: Long = 7, album: String? = null) =
        """{"trackId":$id,"trackName":"$title","artistName":"$artist","trackTimeMillis":$lengthMs${album?.let { ""","collectionName":"$it${'"'}""" }.orEmpty()}}"""

    @Test
    fun aBusyOrFailingServiceIsNoAnswerRatherThanNotThere() {
        val song = MusicMetadata("Song", "Band")
        fake.handler = { request -> FakeSpotify.html(request, """{"data":[]}""", code = 429) }
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookFor(MusicService.DEEZER, song) })
        fake.handler = { request -> FakeSpotify.html(request, """{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""") }
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookFor(MusicService.DEEZER, song) })
        // However the error's put.
        fake.handler = { request -> FakeSpotify.html(request, """{"error":"Quota limit exceeded"}""") }
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookFor(MusicService.DEEZER, song) })
        fake.handler = { throw IOException("offline") }
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookFor(MusicService.APPLE_MUSIC, song) })
        respond("""{"data":[]}""")
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher().lookFor(MusicService.DEEZER, song) })
        respond("""{"data":[{"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"Band"}}]}""")
        assertEquals(ExactMatcher.Match.Found("https://www.deezer.com/track/1"), runBlocking { matcher().lookFor(MusicService.DEEZER, song) })
        // An app that can't be searched without an account has nothing to say either way.
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher().lookFor(MusicService.AMAZON_MUSIC, song) })
        // Nor one that's only searched, as a song is on many of its albums.
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher().lookFor(MusicService.PRESTO_MUSIC, song) })
    }

    /** A Spotify song's own page, as much of it as says what the song is. */
    private fun spotifyPage(title: String, description: String, seconds: Int) =
        """<meta property="og:title" content="$title"/><meta property="og:description" content="$description"/><meta name="music:duration" content="$seconds"/>"""

    /** ListenBrainz knowing [ids] by a name, and Spotify's pages for some of them; any other is gone. */
    private fun spotifyKnows(ids: List<String>, pages: Map<String, String>) {
        fake.handler = { request ->
            if (request.url.host == "labs.api.listenbrainz.org") {
                FakeSpotify.html(request, """[{"spotify_track_ids":[${ids.joinToString(",") { "\"$it\"" }}]}]""")
            } else {
                pages[request.url.pathSegments.last()]?.let { FakeSpotify.html(request, it) } ?: FakeSpotify.html(request, "", code = 404)
            }
        }
    }

    @Test
    fun aSpotifySongIsTheOneListenBrainzKnowsByItsNameThatsTheArtistsAndAsLong() {
        val cover = "1coverAAAAAAAAAAAAAAAA"
        val edit = "2editBBBBBBBBBBBBBBBBB"
        val album = "3albumCCCCCCCCCCCCCCCC"
        spotifyKnows(
            listOf(cover, "4goneDDDDDDDDDDDDDDDDD", "", edit, album),
            mapOf(
                cover to spotifyPage("Bizarre Love Triangle", "Frente! · Marvin the Album · Song · 1994", 120),
                edit to spotifyPage("Bizarre Love Triangle", "New Order · Substance · Song · 1987", 222),
                album to spotifyPage("Bizarre Love Triangle", "New Order · Brotherhood · Song · 1986", 261)
            )
        )
        val song = MusicMetadata("Bizarre Love Triangle", "New Order", lengthMs = 261_500)
        assertEquals("https://open.spotify.com/track/$album", runBlocking { matcher().find(MusicService.SPOTIFY, song) })
        // Asked by the song's name and artist.
        val asked = fake.requestBodies.single { "track_name" in it }
        assertTrue("\"track_name\":\"Bizarre Love Triangle\"" in asked && "\"artist_name\":\"New Order\"" in asked)
        // A blank id isn't a song to look up.
        assertTrue(fake.requestedUrls.none { it.endsWith("/track/") })
        // How long it is unknown, the artist's first.
        assertEquals("https://open.spotify.com/track/$edit", runBlocking { matcher().find(MusicService.SPOTIFY, song.copy(lengthMs = null)) })
    }

    @Test
    fun spotifyOpensTheAudioSingleEvenWhenTheVideoIsListedFirst() = runBlocking {
        val video = "1kltf0u3dVgbFzxYtBE0cp"
        val audio = "05CjWFAcAlY6O9po6Qwakk"
        val track = MusicMetadata("Be Her", "Ella Langley", lengthMs = 217_000)
        fun page(kind: String, seconds: Int) = spotifyPage(track.title, "Ella Langley · Be Her · $kind · 2026", seconds)
        suspend fun checkOrder(pages: Map<String, String>, wanted: String) {
            spotifyKnows(pages.keys.toList(), pages)
            assertEquals("https://open.spotify.com/track/$wanted", matcher().find(MusicService.SPOTIFY, track))
        }
        val clip = page("Music video", 218)
        val song = page("Song", 217)
        checkOrder(mapOf(video to clip, audio to song), audio)
        checkOrder(mapOf(audio to song, video to clip), audio)
        checkOrder(mapOf(video to clip), video)
        checkOrder(mapOf(video to clip, audio to page("Song", 310)), video)
        // If neither length fits, compare the two fallback results on the same terms.
        checkOrder(mapOf(video to page("Music video", 309), audio to page("Song", 310)), audio)
        // A record called Music Video is still a song. Leave same-kind results in service order.
        val album = spotifyPage(track.title, "Ella Langley · Music Video · Song · 2026", 218)
        checkOrder(mapOf(video to album, audio to song), video)
        // A page in another language names its type in the track entity.
        val localized = page("Videoclip", 218)
        val unknown = "7z7d9sC2HStXlCU8q2HfFF"
        checkOrder(mapOf(video to clip, unknown to localized, audio to song), audio)
        checkOrder(mapOf(video to clip, unknown to localized), video)
        checkOrder(mapOf(unknown to localized, video to clip, audio to song), unknown)
        checkOrder(mapOf(unknown to localized, video to clip), unknown)
        fun state(id: String, kind: String): String {
            val json = """{"entities":{"items":{"spotify:track:$id":{"mediaType":"$kind"}}}}"""
            val encoded = java.util.Base64.getEncoder().encodeToString(json.toByteArray())
            return """<script id="initialState" type="text/plain">$encoded</script>"""
        }
        checkOrder(mapOf(video to localized + state(video, "VIDEO"), audio to song), audio)
        checkOrder(mapOf(video to localized + state(audio, "VIDEO"), audio to song), video)
        checkOrder(mapOf(video to localized + state(video, "AUDIO"), audio to song), video)
        checkOrder(mapOf(video to localized, audio to song), video)
        checkOrder(mapOf(audio to song, video to localized), audio)
        checkOrder(mapOf(video to localized), video)
    }

    @Test
    fun anUnavailableSpotifyTrackCanBeRetriedAndDoesNotHideAnotherResult() = runBlocking {
        val track = MusicMetadata("Boston", "Stella Lefty", lengthMs = 170_000)
        val id = "2QihEF7BIfPCJjkB0c4Rrv"
        val url = "https://open.spotify.com/track/$id"
        val page = spotifyPage(track.title, "Stella Lefty · Boston · Song · 2026", 170)
        val matcher = ExactMatcher(fake.client(), "AR", missingForMs = 1_800_000L)
        fun server(status: Int, other: Boolean = false) {
            spotifyKnows(if (other) listOf("7sWq1qcnvlz7AbT02cayiG", id) else listOf(id), mapOf(id to page))
            val answer = fake.handler
            fake.handler = { request ->
                if (request.url.host == "open.spotify.com" && (!other || request.url.toString() != url)) {
                    FakeSpotify.html(request, "Unavailable", code = status)
                } else answer(request)
            }
        }
        for (code in listOf(503, 429, 200)) {
            server(code)
            assertEquals(ExactMatcher.Match.Failed, matcher.lookFor(MusicService.SPOTIFY, track))
        }
        server(503, other = true)
        assertEquals(ExactMatcher.Match.Found(url, lasting = false), matcher.lookFor(MusicService.SPOTIFY, track))
        for (code in listOf(404, 410)) {
            server(code)
            assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.SPOTIFY, track))
        }
        server(404, other = true)
        assertEquals(ExactMatcher.Match.Found(url), matcher().lookFor(MusicService.SPOTIFY, track))
    }

    @Test
    fun aSpotifyArtistsUnavailablePageIsNotAnEmptyList() = runBlocking {
        val song = MusicMetadata("Boston", "Stella Lefty")
        val matcher = ExactMatcher(fake.client(), "AR", missingForMs = 1_800_000L, spotifyArtist = { "6hp2uD84OrQ3u3ukmTjLz2" })
        var code = 503
        var text = "Please retry"
        fake.handler = { request ->
            if (request.url.host == "open.spotify.com") FakeSpotify.html(request, text, code = code)
            else FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
        }
        assertEquals(ExactMatcher.Match.Failed, matcher.lookFor(MusicService.SPOTIFY, song))
        code = 200
        assertEquals(ExactMatcher.Match.Failed, matcher.lookFor(MusicService.SPOTIFY, song))
        text = FakeSpotify.artistPage(song.artist, Triple(song.title, "2QihEF7BIfPCJjkB0c4Rrv", 170))
        assertEquals("https://open.spotify.com/track/2QihEF7BIfPCJjkB0c4Rrv", matcher.find(MusicService.SPOTIFY, song))
        code = 404
        assertEquals(ExactMatcher.Match.Missing, matcher.lookFor(MusicService.SPOTIFY, song.copy(title = "Other")))
    }

    @Test
    fun aStalledSpotifyPageDoesNotLoseTheSongAnotherPageFound() = runBlocking {
        val song = MusicMetadata("Boston", "Stella Lefty", lengthMs = 170_000)
        val id = "2QihEF7BIfPCJjkB0c4Rrv"
        val slow = "7sWq1qcnvlz7AbT02cayiG"
        spotifyKnows(listOf(slow, id), mapOf(id to spotifyPage(song.title, "Stella Lefty · Boston · Song · 2026", 170)))
        val answer = fake.handler
        val release = CountDownLatch(1)
        val held = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.pathSegments.last() == slow) {
                held.countDown()
                release.await(10, SECONDS)
            }
            answer(request)
        }
        try {
            val matcher = ExactMatcher(fake.client(), "AR", timeoutMs = 3_000)
            val result = matcher.lookFor(MusicService.SPOTIFY, song)
            assertEquals(0L, held.count)
            assertEquals(ExactMatcher.Match.Found("https://open.spotify.com/track/$id", lasting = false), result)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun spotifyCancelsAStalledTrackBodyAfterAnotherPageMatches() = runBlocking {
        stalledSpotifyBody(artist = false)
    }

    @Test
    fun spotifyCancelsAStalledArtistBodyAfterADirectMatch() = runBlocking {
        stalledSpotifyBody(artist = true)
    }

    private suspend fun stalledSpotifyBody(artist: Boolean) {
        val song = MusicMetadata("Boston", "Stella Lefty", lengthMs = 170_000)
        val id = "2QihEF7BIfPCJjkB0c4Rrv"
        val slow = "7sWq1qcnvlz7AbT02cayiG"
        spotifyKnows(if (artist) listOf(id) else listOf(slow, id), mapOf(id to spotifyPage(song.title, "Stella Lefty · Boston · Song · 2026", 170)))
        val answer = fake.handler
        val reading = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val otherCancellations = AtomicInteger()
        val closed = AtomicBoolean()
        fun stalled(request: Request) = if (artist) request.url.host == "musicbrainz.org" else request.url.pathSegments.last() == slow
        val client = fake.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                if (stalled(call.request())) cancelled.countDown() else otherCancellations.incrementAndGet()
            }
        }).build()
        fake.handler = { request ->
            if (stalled(request)) {
                // Headers have arrived. Only cancelling the call can release the socket read before the deadline.
                val body = object : ForwardingSource(Buffer()) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        reading.countDown()
                        cancelled.await(7, SECONDS)
                        throw IOException("Socket closed")
                    }
                    override fun close() = super.close().also { closed.set(true) }
                }
                FakeSpotify.html(request, "").newBuilder().body(body.buffer().asResponseBody()).build()
            } else {
                if (request.url.pathSegments.last() == id) reading.await(5, SECONDS)
                answer(request)
            }
        }
        val directory = kotlin.io.path.createTempDirectory("stalled").toFile()
        try {
            val brainz = MusicBrainz(client, "1", LookupCache(directory.resolve("artist")), MusicBrainz.Turn())
            val matcher = ExactMatcher(client, "AR", timeoutMs = 5_000, spotifyArtist = brainz::spotifyArtist)
            val result = if (artist) matcher.lookForList(MusicService.SPOTIFY, song) else matcher.lookFor(MusicService.SPOTIFY, song)
            assertEquals(0L, reading.count)
            assertEquals(ExactMatcher.Match.Found("https://open.spotify.com/track/$id", lasting = artist), result)
            assertEquals(0L, cancelled.count)
            assertEquals(0, otherCancellations.get())
            assertTrue(closed.get())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun spotifyReplacesAProvisionalVideoWithRecoveredAudioAndKeepsItOnAnotherFailure() = runBlocking {
        val video = "1kltf0u3dVgbFzxYtBE0cp"
        val audio = "05CjWFAcAlY6O9po6Qwakk"
        val track = MusicMetadata("Be Her", "Ella Langley", lengthMs = 217_000)
        val directory = kotlin.io.path.createTempDirectory("spotify").toFile()
        var now = 0L
        fun matcher() = ExactMatcher(
            fake.inlineClient(), "AR", Dispatchers.Unconfined, LookupCache(directory.resolve("answers"), Dispatchers.Unconfined),
            missingForMs = 1_800_000, now = { now }
        )
        val pages = mutableMapOf(
            video to spotifyPage(track.title, "Ella Langley · Be Her · Music video · 2026", 218),
            audio to spotifyPage(track.title, "Ella Langley · Be Her · Song · 2026", 217)
        )
        spotifyKnows(listOf(video, audio), pages)
        val answer = fake.handler
        var unavailable = audio
        fake.handler = { request ->
            if (request.url.pathSegments.last() == unavailable) FakeSpotify.html(request, "", code = 503)
            else answer(request)
        }
        fun expected(id: String) = ExactMatcher.Match.Found("https://open.spotify.com/track/$id", lasting = false)
        try {
            val first = matcher()
            assertEquals(expected(video), first.lookForList(MusicService.SPOTIFY, track))
            unavailable = video
            now = 29_999
            assertEquals(expected(video), first.lookForList(MusicService.SPOTIFY, track))
            now++
            assertEquals(expected(audio), first.lookForList(MusicService.SPOTIFY, track))
            now += 30_000
            unavailable = audio
            assertEquals(expected(audio), matcher().lookForList(MusicService.SPOTIFY, track))
            // When the audio page fails, an unfamiliar kind with no track data cannot displace the saved audio.
            pages[video] = spotifyPage(track.title, "Ella Langley · Be Her · Videoclip · 2026", 218)
            now += 30_000
            assertEquals(expected(audio), matcher().lookForList(MusicService.SPOTIFY, track))
            // Nor can a song of another length.
            pages[video] = spotifyPage(track.title, "Ella Langley · Be Her · Song · 2026", 310)
            now += 30_000
            assertEquals(expected(audio), matcher().lookForList(MusicService.SPOTIFY, track))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun spotifyKeepsAnEarlyArtistRateLimitWhenListenBrainzFailsLater() = runTest {
        val starts = mutableListOf<Long>()
        fake.handler = { request -> FakeSpotify.html(request, "", code = 503) }
        val matcher = ExactMatcher(fake.inlineClient(), "AR", slowRequest(2_000), spotifyArtist = {
            delay(100)
            starts += testScheduler.currentTime
            throw ServiceApis.ServiceException(429)
        })
        assertEquals(ExactMatcher.Match.Failed, matcher.lookForList(MusicService.SPOTIFY, song))
        assertEquals(listOf(1_600L), starts)
        assertEquals(1, fake.requestedUrls.size)
    }

    @Test
    fun spotifyRetriesAListOutageAfterAnEarlyArtistAnswerUnlessEitherServiceLimitedIt() = runTest {
        for ((list, artist, attempts) in listOf(Triple(503, 503, 2), Triple(503, 200, 2), Triple(429, 503, 1))) {
            val before = fake.requestedUrls.size
            fake.handler = { request -> FakeSpotify.html(request, "", code = list) }
            val matcher = ExactMatcher(fake.inlineClient(), "AR", slowRequest(2_000), spotifyArtist = {
                if (artist != 200) throw ServiceApis.ServiceException(artist)
                null
            })
            assertEquals(ExactMatcher.Match.Failed, matcher.lookForList(MusicService.SPOTIFY, song))
            assertEquals("$list after $artist", attempts, fake.requestedUrls.size - before)
        }
        val id = "2QihEF7BIfPCJjkB0c4Rrv"
        spotifyKnows(listOf(id), mapOf(id to spotifyPage("Boston", "Stella Lefty · Boston · Song · 2026", 170)))
        val matcher = ExactMatcher(fake.inlineClient(), "AR", slowRequest(2_000), spotifyArtist = { throw ServiceApis.ServiceException(429) })
        assertEquals("https://open.spotify.com/track/$id", matcher.findForList(MusicService.SPOTIFY, MusicMetadata("Boston", "Stella Lefty")))
    }

    @Test
    fun spotifyDoesNotRetryADeezerQuotaErrorInASuccessfulResponse() = runBlocking {
        for ((code, attempts) in listOf(4 to 1, 700 to 2)) {
            fake.requestedUrls.clear()
            fake.handler = { request ->
                val body = if (request.url.host == "api.deezer.com") """{"error":{"code":$code}}""" else """[{"spotify_track_ids":[]}]"""
                FakeSpotify.html(request, body)
            }
            assertEquals(ExactMatcher.Match.Failed, matcher().lookForList(MusicService.SPOTIFY, christmasSong))
            assertEquals(attempts, fake.requestedUrls.count { it.startsWith("https://api.deezer.com/") })
        }
    }

    @Test
    fun aSpotifyRateLimitOnEitherPageStopsTheRetryEvenAfterAnOutage() = runBlocking {
        val first = "7sWq1qcnvlz7AbT02cayiG"
        val second = "2QihEF7BIfPCJjkB0c4Rrv"
        val song = MusicMetadata("Boston", "Stella Lefty")
        spotifyKnows(listOf(first, second), emptyMap())
        val answer = fake.handler
        for (limited in listOf(first, second)) {
            val calls = AtomicInteger()
            fake.handler = { request ->
                if (request.url.host == "open.spotify.com") {
                    calls.incrementAndGet()
                    FakeSpotify.html(request, "", code = if (request.url.pathSegments.last() == limited) 429 else 503)
                } else answer(request)
            }
            assertNull(matcher().findForList(MusicService.SPOTIFY, song))
            assertEquals(2, calls.get())
        }
    }

    @Test
    fun aSpotifyListRetriesOneLookupFailureButNotARateLimitOrAnEmptyResult() = runBlocking {
        val song = MusicMetadata("Boston", "Stella Lefty")
        val id = "2QihEF7BIfPCJjkB0c4Rrv"
        val page = spotifyPage(song.title, "Stella Lefty · Boston · Song · 2026", 170)
        spotifyKnows(listOf(id), mapOf(id to page))
        val succeeds = fake.handler
        suspend fun check(code: Int, body: String, attempts: Int, recovers: Boolean = false) {
            val requests = AtomicInteger()
            fake.handler = { request ->
                if (request.url.host == "labs.api.listenbrainz.org" && (requests.incrementAndGet() == 1 || !recovers)) {
                    FakeSpotify.html(request, body, code = code)
                } else succeeds(request)
            }
            val matcher = ExactMatcher(fake.client(), "AR", missingForMs = 1_800_000L)
            val link = matcher.findForList(MusicService.SPOTIFY, song)
            assertEquals("$code $body", attempts, requests.get())
            assertEquals(if (recovers) "https://open.spotify.com/track/$id" else null, link)
        }
        check(503, "busy", 2, recovers = true)
        check(503, "busy", 2)
        check(429, "wait", 1)
        check(200, """[{"spotify_track_ids":[]}]""", 1)
        check(200, """[{}]""", 2, recovers = true)
        check(200, """[]""", 2, recovers = true)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aSpotifyListRetriesTheArtistWithinTheSameTimeLimit() = runTest {
        val song = MusicMetadata("Boston", "Stella Lefty")
        val id = "2QihEF7BIfPCJjkB0c4Rrv"
        val artist = "6hp2uD84OrQ3u3ukmTjLz2"
        fake.handler = { request ->
            if (request.url.host == "open.spotify.com") {
                FakeSpotify.html(request, FakeSpotify.artistPage(song.artist, Triple(song.title, id, 170)))
            } else FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
        }
        var artists = 0
        var wait = 300L
        val matcher = ExactMatcher(
            fake.inlineClient(), "AR", StandardTestDispatcher(testScheduler), timeoutMs = 1_000, spotifyArtist = {
                delay(wait)
                if (++artists % 2 == 1) throw java.io.IOException("MusicBrainz is busy")
                artist
            }
        )
        assertEquals("https://open.spotify.com/track/$id", matcher.findForList(MusicService.SPOTIFY, song))
        assertEquals(2, artists)
        wait = 550L
        val start = testScheduler.currentTime
        assertNull(matcher.findForList(MusicService.SPOTIFY, song.copy(title = "Other")))
        assertEquals(1_000L, testScheduler.currentTime - start)
        assertEquals(3, artists)
    }

    /** Let request [number] take [ms] on the same clock as the list without delaying the next one. */
    private fun TestScope.slowRequest(ms: Long, number: Int = 1) = object : CoroutineDispatcher() {
        private var requests = 0

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val wait = ++requests == number
            launch {
                if (wait) delay(ms)
                block.run()
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aSpotifyListUsesTheTimeWaitingForListenBrainzToFindTheArtist() = runTest {
        val song = MusicMetadata("Boston", "Stella Lefty")
        val id = "2QihEF7BIfPCJjkB0c4Rrv"
        val names = mutableListOf<String>()
        fake.handler = { request ->
            if (request.url.host == "open.spotify.com") {
                FakeSpotify.html(request, FakeSpotify.artistPage(song.artist, Triple(song.title, id, 170)))
            } else FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
        }
        val matcher = ExactMatcher(
            fake.inlineClient(), "AR", slowRequest(2_600), timeoutMs = 15_000, spotifyArtist = { name ->
                names += name
                delay(13_000)
                "6hp2uD84OrQ3u3ukmTjLz2"
            }
        )
        assertEquals("https://open.spotify.com/track/$id", matcher.findForList(MusicService.SPOTIFY, song))
        assertEquals(listOf(song.artist), names)
        assertEquals(14_500L, testScheduler.currentTime)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun onlyASlowListStartsTheArtistEarlyAndADirectSongStillWins() = runTest {
        val song = MusicMetadata("Boston", "Stella Lefty")
        val id = "2QihEF7BIfPCJjkB0c4Rrv"
        spotifyKnows(listOf(id), mapOf(id to spotifyPage(song.title, "Stella Lefty · Boston · Song · 2026", 170)))
        suspend fun check(ms: Long, queued: Boolean, fail: Boolean, started: Boolean) {
            val names = mutableListOf<String>()
            var stopped = false
            val matcher = ExactMatcher(
                fake.inlineClient(), "AR", slowRequest(ms), timeoutMs = 15_000, spotifyArtist = { name ->
                    names += name
                    try {
                        if (fail) throw java.io.IOException("Busy artist lookup")
                        awaitCancellation()
                    } finally {
                        stopped = true
                    }
                }
            )
            val before = testScheduler.currentTime
            val result = if (queued) matcher.findForList(MusicService.SPOTIFY, song) else matcher.find(MusicService.SPOTIFY, song)
            assertEquals("https://open.spotify.com/track/$id", result)
            assertEquals(ms, testScheduler.currentTime - before)
            assertEquals(if (started) listOf(song.artist) else emptyList<String>(), names)
            assertEquals(started, stopped)
        }
        check(1_499, queued = true, fail = false, started = false)
        check(1_501, queued = true, fail = false, started = true)
        check(2_600, queued = true, fail = true, started = true)
        check(2_600, queued = false, fail = false, started = false)
    }

    @Test
    fun aListDoesNotRetryOtherServicesAfterAnOutage() = runBlocking {
        val calls = AtomicInteger()
        fake.handler = { request ->
            calls.incrementAndGet()
            FakeSpotify.html(request, "Busy", code = 503)
        }
        assertNull(matcher().findForList(MusicService.DEEZER, MusicMetadata("Boston", "Stella Lefty")))
        assertEquals(1, calls.get())
    }

    private val christmasSong = MusicMetadata(
        "Christmas In The City", "Mary J. Blige", url = "https://www.deezer.com/track/7333173",
        lengthMs = 276_000, isrc = "USUG10400563", explicit = false
    )

    private fun collaboration(song: MusicMetadata, name: String, role: String): JSONObject = JSONObject()
        .put("id", song.url?.substringAfterLast('/')).put("isrc", song.isrc).put("duration", song.lengthMs?.div(1_000))
        .put("title", song.title).put("artist", JSONObject().put("name", song.artist)).put("explicit_lyrics", song.explicit)
        .put("contributors", JSONArray()
            .put(JSONObject().put("name", song.artist).put("role", "Main"))
            .put(JSONObject().put("name", name).put("role", role)))

    private fun spotifyCollaboration(
        song: MusicMetadata, source: JSONObject, names: String, id: String?, track: String,
        embed: String = FakeSpotify.artistPage(""), credits: MutableList<String> = mutableListOf()
    ) {
        fake.handler = { request ->
            val url = request.url
            val body = when (url.host) {
                "labs.api.listenbrainz.org" -> {
                    val credit = JSONArray(request.requestBodyText()).getJSONObject(0).getString("artist_name")
                    credits.add(credit)
                    val ids = JSONArray()
                    if (credit == names && id != null) ids.put(id)
                    JSONArray().put(JSONObject().put("spotify_track_ids", ids)).toString()
                }
                "api.deezer.com" -> {
                    assertEquals("https://api.deezer.com/track/${song.url?.substringAfterLast('/')}", url.toString())
                    source.toString()
                }
                "open.spotify.com" -> if (url.encodedPath == "/track/$id") track else embed
                else -> error("Unexpected request $url")
            }
            FakeSpotify.html(request, body)
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun spotifyWaitsForTheFullCreditWhenTheSoloPageArrivesFirst() = runTest {
        val song = christmasSong
        val full = "Mary J. Blige, Angie Martinez"
        val duet = "5exwTxfCoV8RwqGinCaXJs"
        val solo = "1soloAAAAAAAAAAAAAAAAA"
        spotifyCollaboration(song, collaboration(song, "Angie Martinez", "Featured"), full, duet,
            spotifyPage(song.title, "$full · A Very Special Christmas 3 · Song · 1997", 277))
        val answer = fake.handler
        val times = mutableListOf<Pair<String, Long>>()
        fake.handler = { request ->
            times += request.url.encodedPath to testScheduler.currentTime
            when {
                request.url.host == "labs.api.listenbrainz.org" && full in request.requestBodyText() ->
                    FakeSpotify.html(request, """[{"spotify_track_ids":["$solo","$duet"]}]""")
                request.url.pathSegments.last() == solo -> FakeSpotify.html(request, spotifyPage(song.title, "Mary J. Blige · A · Song · 1997", 277))
                else -> answer(request)
            }
        }
        // After the two searches, the Deezer credit and the solo page, only the duet takes time.
        val matcher = ExactMatcher(fake.inlineClient(), "AR", slowRequest(14_000, 5), timeoutMs = 15_000, lookupTime = testScheduler.timeSource)
        val url = matcher.find(MusicService.SPOTIFY, song)
        assertEquals(times.toString(), "https://open.spotify.com/track/$duet", url)
        assertEquals(listOf("/track/$solo" to 0L, "/track/$duet" to 14_000L), times.takeLast(2))
        assertEquals(14_000L, testScheduler.currentTime)
    }

    @Test
    fun spotifyTriesTheDeezerTracksFullCreditAfterTheSingleNameFindsNothing() = runBlocking {
        val song = christmasSong
        val full = "Mary J. Blige, Angie Martinez"
        val id = "5exwTxfCoV8RwqGinCaXJs"
        val credits = mutableListOf<String>()
        val source = collaboration(song, "Angie Martinez", "Featured")
        fun serve(page: String) = spotifyCollaboration(song, source, full, id, page, credits = credits)
        serve(spotifyPage(song.title, "$full · A Very Special Christmas 3 · Song · 1997", 277))
        assertEquals("https://open.spotify.com/track/$id", matcher().findForList(MusicService.SPOTIFY, song))
        assertEquals(listOf(song.artist, full), credits)
        for (page in listOf(
            spotifyPage("Christmas In The City (Live)", "$full · A · Song · 1997", 277),
            spotifyPage(song.title, "$full · A · Song · 1997", 308),
            spotifyPage(song.title, "Mary J. Blige · A · Song · 1997", 277),
            spotifyPage(song.title, "Angie Martinez · A · Song · 1997", 277),
            spotifyPage(song.title, "Mary J. Blige, Angie Martinez Band · A · Song · 1997", 277)
        )) {
            serve(page)
            assertNull(matcher().findForList(MusicService.SPOTIFY, song))
        }
    }

    @Test
    fun theSecondMainArtistCanNameARecentSpotifyCollaborationButAFeaturedArtistCannot() = runBlocking {
        val song = MusicMetadata(
            "Another Drink", "Marshmello", url = "https://www.deezer.com/track/4098248331",
            lengthMs = 153_000, isrc = "USUG12602962", explicit = true
        )
        val second = "Kelsea Ballerini"
        val id = "3OeZBIb1CsV2rrNNVeiglf"
        val full = "Marshmello, $second"
        val embed = FakeSpotify.artistPage("Marshmello,\u00a0$second", Triple(song.title, id, 153))
        val who = mutableListOf<String>()
        suspend fun find(role: String, page: String = embed): String? {
            who.clear()
            spotifyCollaboration(song, collaboration(song, second, role), full, null, "", page)
            val matcher = ExactMatcher(fake.client(), "AR", spotifyArtist = { name ->
                who.add(name)
                "3RqBeV12Tt7A8xH3zBDDUF".takeIf { name == second }
            })
            return matcher.findForList(MusicService.SPOTIFY, song)
        }
        assertEquals("https://open.spotify.com/track/$id", find("Main"))
        assertEquals(listOf(song.artist, second), who)
        assertNull(find("Main", embed.replace(id, "")))
        for (role in listOf("Featured", "Producer")) {
            assertNull(find(role))
            assertEquals(listOf(song.artist), who)
        }
    }

    @Test
    fun aDifferentDeezerRecordingCannotSupplyAnotherCreditForSpotify() = runBlocking {
        val song = christmasSong
        fun source() = collaboration(song, "Angie Martinez", "Featured")
        val credits = mutableListOf<String>()
        for (source in listOf(
            source().put("id", 1234),
            source().put("isrc", "USUG10400562"),
            source().put("duration", 220),
            source().put("title", "Christmas In The City (Live)"),
            source().put("artist", JSONObject().put("name", "A cover band")),
            source().put("explicit_lyrics", true),
            source().put("contributors", JSONArray()),
            source().put("contributors", JSONArray().put(JSONObject().put("name", "Guest").put("role", "Main"))),
            source().put("contributors", JSONArray().put(JSONObject().put("name", song.artist).put("role", "Main"))),
            // A nameless second credit is no one to search for, and a recording credited to another first is another's.
            source().put("contributors", JSONArray().put(JSONObject().put("name", song.artist).put("role", "Main"))
                .put(JSONObject().put("name", " ").put("role", "Featured"))),
            source().put("contributors", JSONArray().put(JSONObject().put("name", "Angie Martinez").put("role", "Main"))
                .put(JSONObject().put("name", song.artist).put("role", "Main"))),
            source().apply { remove("duration") },
            source().put("title", ""),
            JSONObject().put("error", JSONObject().put("code", 800))
        )) {
            credits.clear()
            spotifyCollaboration(song, source, "Mary J. Blige, Angie Martinez", null, "", credits = credits)
            assertNull(matcher().findForList(MusicService.SPOTIFY, song))
            assertEquals(listOf(song.artist), credits)
        }
    }

    @Test
    fun spotifyLooksUpExtraCreditsOnlyForAnIdentifiedDeezerRecording() = runBlocking {
        val song = christmasSong
        fake.handler = { request ->
            assertEquals("labs.api.listenbrainz.org", request.url.host)
            FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
        }
        for (other in listOf(
            song.copy(url = null), song.copy(url = "https://www.deezer.com/album/7333173"),
            song.copy(url = "https://open.spotify.com/track/5exwTxfCoV8RwqGinCaXJs"), song.copy(url = "https://www.example.com/track/7333173"),
            song.copy(isrc = null), song.copy(lengthMs = null)
        )) assertNull(matcher().findForList(MusicService.SPOTIFY, other))
    }

    @Test
    fun aListLookupSavesAConfirmedSpotifyMatchAndReturnsOtherServicesMatch() = runBlocking {
        val id = "2QihEF7BIfPCJjkB0c4Rrv"
        val track = MusicMetadata("Boston", "Stella Lefty", lengthMs = 170_000)
        val directory = kotlin.io.path.createTempDirectory("spotify-list-save").toFile()
        fun diskMatcher() = ExactMatcher(
            fake.inlineClient(), "AR", Dispatchers.Unconfined, LookupCache(directory.resolve("answers"), Dispatchers.Unconfined)
        )
        spotifyKnows(listOf(id), mapOf(id to spotifyPage(track.title, "Stella Lefty · Boston · Song · 2026", 170)))
        try {
            assertEquals(ExactMatcher.Match.Found("https://open.spotify.com/track/$id"), diskMatcher().lookForList(MusicService.SPOTIFY, track))
            fake.handler = { request -> FakeSpotify.html(request, "Busy", code = 503) }
            assertEquals(ExactMatcher.Match.Found("https://open.spotify.com/track/$id"), diskMatcher().lookForList(MusicService.SPOTIFY, track))
            assertEquals(ExactMatcher.Match.Failed, diskMatcher().lookForList(MusicService.DEEZER, track))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun spotifyCachesRecordingsApartByIsrcAndAlbum() = runBlocking {
        val first = "1firstAAAAAAAAAAAAAAAA"
        val second = "2secondAAAAAAAAAAAAAAA"
        val third = "3thirdAAAAAAAAAAAAAAAA"
        val base = MusicMetadata("Boston", "Stella Lefty", lengthMs = 170_000, isrc = "USAA11111111", album = "First")
        val directory = kotlin.io.path.createTempDirectory("spotify-edition-key").toFile()
        try {
            val shared = ExactMatcher(
                fake.inlineClient(), "AR", Dispatchers.Unconfined,
                LookupCache(directory.resolve("answers"), Dispatchers.Unconfined), missingForMs = 1_800_000
            )
            spotifyKnows(listOf(first), mapOf(first to spotifyPage(base.title, "Stella Lefty · First · Song · 2026", 170)))
            assertEquals("https://open.spotify.com/track/$first", shared.find(MusicService.SPOTIFY, base))
            spotifyKnows(listOf(second), mapOf(second to spotifyPage(base.title, "Stella Lefty · First · Song · 2026", 170)))
            assertEquals("https://open.spotify.com/track/$second", shared.find(MusicService.SPOTIFY, base.copy(isrc = "USBB22222222")))
            spotifyKnows(listOf(third), mapOf(third to spotifyPage(base.title, "Stella Lefty · Second · Song · 2026", 170)))
            assertEquals("https://open.spotify.com/track/$third", shared.find(MusicService.SPOTIFY, base.copy(album = "Second")))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun spotifyWithoutACacheDoesNotKeepAnEarlierProvisionalVideoAfterAnOutage() = runBlocking {
        val video = "1kltf0u3dVgbFzxYtBE0cp"
        val audio = "05CjWFAcAlY6O9po6Qwakk"
        val track = MusicMetadata("Be Her", "Ella Langley", lengthMs = 217_000)
        var now = 0L
        val shared = ExactMatcher(fake.inlineClient(), "AR", Dispatchers.Unconfined, missingForMs = 1_800_000, now = { now })
        spotifyKnows(listOf(video, audio), mapOf(
            video to spotifyPage(track.title, "Ella Langley · Be Her · Music video · 2026", 218),
            audio to spotifyPage(track.title, "Ella Langley · Be Her · Song · 2026", 217)
        ))
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.pathSegments.last() == audio) FakeSpotify.html(request, "", code = 503)
            else answer(request)
        }
        val videoUrl = "https://open.spotify.com/track/$video"
        assertEquals(ExactMatcher.Match.Found(videoUrl, lasting = false), shared.lookFor(MusicService.SPOTIFY, track))
        now = 30_000
        fake.handler = { request ->
            if (request.url.host == "open.spotify.com") FakeSpotify.html(request, "", code = 503)
            else answer(request)
        }
        assertEquals(ExactMatcher.Match.Failed, shared.lookFor(MusicService.SPOTIFY, track))
        assertEquals(
            ExactMatcher.Match.Found(videoUrl, lasting = false),
            matcher().lookup(MusicService.SPOTIFY, track, retry = ExactMatcher.Retry(), provisionalUrl = videoUrl).match
        )
    }

    @Test
    fun spotifySkipsTheArtistPageAfterAPageRateLimitButUsesItAfterAnOutage() = runBlocking {
        val pageId = "7sWq1qcnvlz7AbT02cayiG"
        val artistTrackId = "2QihEF7BIfPCJjkB0c4Rrv"
        val artistId = "6hp2uD84OrQ3u3ukmTjLz2"
        val track = MusicMetadata("Boston", "Stella Lefty", lengthMs = 170_000)
        val embed = FakeSpotify.artistPage(track.artist, Triple(track.title, artistTrackId, 170))
        suspend fun runWithPageCode(code: Int): Pair<ExactMatcher.Match, Boolean> {
            var fetchedArtistPage = false
            fake.handler = { request ->
                when {
                    request.url.host == "labs.api.listenbrainz.org" -> FakeSpotify.html(request, """[{"spotify_track_ids":["$pageId"]}]""")
                    request.url.encodedPath == "/track/$pageId" -> FakeSpotify.html(request, "", code = code)
                    request.url.encodedPath == "/embed/artist/$artistId" -> {
                        fetchedArtistPage = true
                        FakeSpotify.html(request, embed)
                    }
                    else -> error("Unexpected request ${request.url}")
                }
            }
            val matcher = ExactMatcher(fake.inlineClient(), "AR", Dispatchers.Unconfined, spotifyArtist = { artistId })
            return matcher.lookFor(MusicService.SPOTIFY, track) to fetchedArtistPage
        }
        assertEquals(ExactMatcher.Match.Found("https://open.spotify.com/track/$artistTrackId", lasting = false) to true, runWithPageCode(503))
        assertEquals(ExactMatcher.Match.Failed to false, runWithPageCode(429))
    }

    @Test
    fun spotifyPicksTheTrackWhoseLengthMatchesTheSource() = runBlocking {
        val longer = "1longerAAAAAAAAAAAAAAA"
        val matching = "2matchAAAAAAAAAAAAAAAA"
        val track = MusicMetadata("Be Her", "Ella Langley, Guest", lengthMs = 200_000)
        spotifyKnows(listOf(longer, matching), mapOf(
            longer to spotifyPage(track.title, "Ella Langley · Be Her · Song · 2026", 300),
            matching to spotifyPage(track.title, "Ella Langley · Be Her · Song · 2026", 200)
        ))
        assertEquals("https://open.spotify.com/track/$matching", matcher().find(MusicService.SPOTIFY, track))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun spotifyWaitsForAMatchingPageWhenAnUnrelatedPageArrivesFirst() = runTest {
        val other = "1otherAAAAAAAAAAAAAAAA"
        val right = "2rightAAAAAAAAAAAAAAAA"
        val track = MusicMetadata("Boston", "Stella Lefty", lengthMs = 170_000)
        spotifyKnows(listOf(other, right), mapOf(
            other to spotifyPage("Unrelated Song", "Someone Else · Album · Song · 2020", 170),
            right to spotifyPage(track.title, "Stella Lefty · Boston · Song · 2026", 170)
        ))
        val matcher = ExactMatcher(fake.inlineClient(), "AR", slowRequest(14_000, 3), timeoutMs = 15_000, lookupTime = testScheduler.timeSource)
        assertEquals("https://open.spotify.com/track/$right", matcher.find(MusicService.SPOTIFY, track))
        assertEquals(14_000L, testScheduler.currentTime)
    }

    @Test
    fun spotifyCollaborationKeepsAFoundTrackAcrossPageOutagesAndStopsOnRateLimits() = runBlocking {
        val duet = MusicMetadata(
            "Another Drink", "Marshmello", url = "https://www.deezer.com/track/4098248331",
            lengthMs = 153_000, isrc = "USUG12602962", explicit = true
        )
        val second = "Kelsea Ballerini"
        val secondArtistId = "3RqBeV12Tt7A8xH3zBDDUF"
        val failedPage = "1failedAAAAAAAAAAAAAAA"
        val artistTrack = "3OeZBIb1CsV2rrNNVeiglf"
        val full = "Marshmello, $second"
        val embed = FakeSpotify.artistPage("Marshmello,\u00a0$second", Triple(duet.title, artistTrack, 153))
        suspend fun runMainWithPageCode(code: Int): Pair<ExactMatcher.Match, Boolean> {
            var fetchedSecondArtist = false
            spotifyCollaboration(duet, collaboration(duet, second, "Main"), full, failedPage, "", embed)
            val answer = fake.handler
            fake.handler = { request ->
                when (request.url.encodedPath) {
                    "/track/$failedPage" -> FakeSpotify.html(request, "", code = code)
                    "/embed/artist/$secondArtistId" -> {
                        fetchedSecondArtist = true
                        answer(request)
                    }
                    else -> answer(request)
                }
            }
            val matcher = ExactMatcher(fake.inlineClient(), "AR", Dispatchers.Unconfined, spotifyArtist = { name ->
                secondArtistId.takeIf { name == second }
            })
            return matcher.lookFor(MusicService.SPOTIFY, duet) to fetchedSecondArtist
        }
        assertEquals(ExactMatcher.Match.Failed to false, runMainWithPageCode(429))
        assertEquals(ExactMatcher.Match.Found("https://open.spotify.com/track/$artistTrack", lasting = false) to true, runMainWithPageCode(503))

        val featuredFull = "Mary J. Blige, Angie Martinez"
        spotifyCollaboration(christmasSong, collaboration(christmasSong, "Angie Martinez", "Featured"), featuredFull, failedPage, "")
        val featuredAnswer = fake.handler
        fake.handler = { request ->
            if (request.url.encodedPath == "/track/$failedPage") FakeSpotify.html(request, "", code = 503)
            else featuredAnswer(request)
        }
        assertEquals(ExactMatcher.Match.Failed, matcher().lookFor(MusicService.SPOTIFY, christmasSong))
    }

    @Test
    fun spotifyFindsNothingWhenListenBrainzKnowsNoneOrNoneIsTheArtists() {
        val song = MusicMetadata("Song", "Band")
        spotifyKnows(emptyList(), emptyMap())
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher().lookFor(MusicService.SPOTIFY, song) })
        val other = "1otherAAAAAAAAAAAAAAAA"
        spotifyKnows(listOf(other), mapOf(other to spotifyPage("Song", "Someone Else · Album · Song · 2001", 200)))
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher().lookFor(MusicService.SPOTIFY, song.copy(title = "Other Song")) })
        // ListenBrainz down says nothing about whether Spotify has it.
        fake.handler = { request -> FakeSpotify.html(request, "", code = 503) }
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookFor(MusicService.SPOTIFY, song.copy(title = "Third Song")) })
    }

    /** An artist's most played songs, as Spotify's embed page for them lists them: name, artists, id and length. */
    @Test
    fun aNewSpotifySongListenBrainzDoesntKnowYetIsFoundAmongItsArtistsMostPlayed() {
        val single = "1singleAAAAAAAAAAAAAAA"
        val acoustic = "2acousticBBBBBBBBBBBBB"
        fake.handler = { request ->
            when (request.url.host) {
                "labs.api.listenbrainz.org" -> FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
                else -> FakeSpotify.html(request, FakeSpotify.artistPage("Stella Lefty, Someone", Triple("Other", "3otherCCCCCCCCCCCCCCCC", 200), Triple("Boston", acoustic, 150), Triple("Boston", single, 171)))
            }
        }
        val asked = mutableListOf<String>()
        val matcher = ExactMatcher(fake.client(), "AR", spotifyArtist = { name -> asked += name; "6hp2uD84OrQ3u3ukmTjLz2".takeIf { name == "Stella Lefty" } })
        // The first of the credited artists, and the one of their songs as long as it.
        val song = MusicMetadata("Boston", "Stella Lefty, Someone", lengthMs = 170_000)
        assertEquals("https://open.spotify.com/track/$single", runBlocking { matcher.find(MusicService.SPOTIFY, song) })
        assertEquals(listOf("Stella Lefty"), asked)
        assertTrue("https://open.spotify.com/embed/artist/6hp2uD84OrQ3u3ukmTjLz2" in fake.requestedUrls)
        // Not among them, or an artist Spotify's unknown for, it isn't found.
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher.lookFor(MusicService.SPOTIFY, song.copy(title = "Jaded")) })
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher.lookFor(MusicService.SPOTIFY, song.copy(artist = "Nobody")) })
        // With no artist named, there's no one's songs to look among.
        val before = asked.size
        assertNull(runBlocking { matcher.find(MusicService.SPOTIFY, song.copy(artist = "")) })
        assertEquals(before, asked.size)
    }

    @Test
    fun theFirstOfTwoArtistsWrittenWithASlashIsLookedAmong() {
        // Issue #1474: "川村ミナ/Blue Sky Band" credits two artists, and the songs of the first are asked for.
        val song = "3songDDDDDDDDDDDDDDDDD"
        fake.handler = { request ->
            when (request.url.host) {
                "labs.api.listenbrainz.org" -> FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
                else -> FakeSpotify.html(request, FakeSpotify.artistPage("川村ミナ, Blue Sky Band", Triple("Song", song, 200)))
            }
        }
        val asked = mutableListOf<String>()
        val matcher = ExactMatcher(fake.client(), "AR", spotifyArtist = { name -> asked += name; "1minaAAAAAAAAAAAAAAAAA".takeIf { name == "川村ミナ" } })
        assertEquals("https://open.spotify.com/track/$song", runBlocking { matcher.find(MusicService.SPOTIFY, MusicMetadata("Song", "川村ミナ/Blue Sky Band", lengthMs = 200_000)) })
        assertEquals(listOf("川村ミナ"), asked)
    }

    @Test
    fun aSongNotFoundStaysNotFoundForAWhileButNoAnswerIsAskedAgain() {
        var clock = 4_000L
        var asked = 0
        val matcher = ExactMatcher(fake.client(), "AR", missingForMs = 1_000, now = { clock })
        val song = MusicMetadata("Song", "Band")
        fake.handler = { request -> asked++; FakeSpotify.html(request, """{"data":[]}""") }
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher.lookFor(MusicService.DEEZER, song) })
        clock += 999
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher.lookFor(MusicService.DEEZER, song) })
        assertEquals(1, asked)
        // A while later, it's looked for again, and found.
        clock++
        respond("""{"data":[{"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"Band"}}]}""")
        assertEquals(ExactMatcher.Match.Found("https://www.deezer.com/track/1"), runBlocking { matcher.lookFor(MusicService.DEEZER, song) })
        // No answer isn't kept: the next time asks again.
        asked = 0
        val other = MusicMetadata("Other", "Band")
        fake.handler = { request -> asked++; FakeSpotify.html(request, "", code = 503) }
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher.lookFor(MusicService.DEEZER, other) })
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher.lookFor(MusicService.DEEZER, other) })
        assertEquals(2, asked)
        // By default nothing not found is kept.
        asked = 0
        fake.handler = { request -> asked++; FakeSpotify.html(request, """{"data":[]}""") }
        runBlocking { matcher().lookFor(MusicService.DEEZER, song) }
        val again = matcher()
        runBlocking { again.lookFor(MusicService.DEEZER, song); again.lookFor(MusicService.DEEZER, song) }
        assertEquals(3, asked)
    }

    @Test
    fun aPickFarFromTheSongsLengthIsntTaken() {
        val song = MusicMetadata("Stay With Me", "Miki Matsubara")
        var answer = 0
        val matcher = ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> answer })
        fun picks(songs: List<String> = emptyList(), videos: List<String> = emptyList()): String? {
            namesAndTabs(songs = songs, videos = videos, apple = mapOf("AR" to appleSong("Stay With Me", "Miki Matsubara", 312_000)))
            return runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, song) }
        }
        // A song a few seconds off is it; one far off, whatever its title says, isn't.
        assertEquals("https://music.youtube.com/watch?v=door0000000", picks(songs = listOf(youTubeMusicRow("真夜中のドア", "松原みき • Pocket Park • 5:18", videoId = "door0000000"))))
        assertNull(picks(songs = listOf(youTubeMusicRow("真夜中のドア", "松原みき • Pocket Park • 3:00", videoId = "door0000000"))))
        // A video may run longer, but not much.
        assertEquals("https://music.youtube.com/watch?v=video000000", picks(videos = listOf(youTubeMusicRow("真夜中のドア MV", "Fan • 1K views • 5:50", videoId = "video000000"))))
        assertNull(picks(videos = listOf(youTubeMusicRow("真夜中のドア 1 hour loop", "Fan • 1K views • 1:00:00", videoId = "video000000"))))
        // Without a length to go by, it's taken.
        namesAndTabs(songs = listOf(youTubeMusicRow("真夜中のドア", "松原みき • Pocket Park • 3:00", videoId = "door0000000")))
        assertEquals("https://music.youtube.com/watch?v=door0000000", runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, song) })
        answer = 3
        assertNull(runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aPickNearAnyOfTheSongsEditionsIsTakenButNotNearAnotherSongApplesLists() {
        val song = MusicMetadata("Stay With Me", "Miki Matsubara")
        val matcher = ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> 0 })
        fun picks(length: String, store: String): String? {
            namesAndTabs(songs = listOf(youTubeMusicRow("真夜中のドア", "松原みき • Pocket Park • $length", videoId = "door0000000")), apple = mapOf("AR" to store))
            return runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, song) }
        }
        val editions = appleSong("Stay With Me", "Miki Matsubara", 312_000) + "," + appleSong("Stay With Me", "Miki Matsubara", 250_000, id = 8)
        // The single's length, not the album's that Apple lists first, is still the song.
        assertEquals("https://music.youtube.com/watch?v=door0000000", picks("4:12", editions))
        assertNull(picks("3:30", editions))
        // Up to eight seconds off, give or take.
        assertEquals("https://music.youtube.com/watch?v=door0000000", picks("4:18", editions))
        assertNull(picks("4:19", editions))
        // Another song by the same artist in the same search lends it no length.
        assertNull(picks("3:30", appleSong("Stay With Me", "Miki Matsubara", 312_000) + "," + appleSong("Mayonaka no Door", "Miki Matsubara", 210_000, id = 8)))
    }

    @Test
    fun aSongNamedInJapaneseAndEnglishApartByAWideSpaceIsFoundOverAFansUpload() {
        // Recorded from YouTube Music's searches for I Can't Stop The Loneliness, which neither Apple nor Deezer names so.
        namesAndTabs(
            songs = listOf(
                youTubeMusicRow("悲しみがとまらない　I CAN'T STOP THE LONELINESS - Kanashimi ga Tomaranai I CAN'T STOP THE LONELINESS", "Anri • The Anri • 4:27", videoId = "6q6GtPdVHL4"),
                youTubeMusicRow("I CAN'T STOP THE LONELINESS (Spanish Version)", "Dianilis • I CAN'T STOP THE LONELINESS (Spanish Version) • 4:27", videoId = "Xv8YtduJodo")
            ),
            videos = listOf(youTubeMusicRow("ANRI - I Can't Stop The Loneliness || Sub español", "Sweet Honey Pie • 1.7M views • 4:25", videoId = "gLfnq0TSmdg")),
            apple = mapOf("AR" to appleSong("I Can't Stop the Loneliness", "Jupiter", 253_837)),
            deezer = """[{"title":"Kanashimi ga Tomaranai I CAN'T STOP THE LONELINESS","artist":{"name":"Anri"},"duration":263}]"""
        )
        assertEquals("https://music.youtube.com/watch?v=6q6GtPdVHL4", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("I Can't Stop The Loneliness", "ANRI")) })
    }

    // Apple's US store finds the song by an artist it writes in Latin letters, and Japan's store names the link's artist:
    // the album of Apple's take then tells two rows of the song apart.
    @Test
    fun anArtistAnotherStoreNamesLetsApplesAlbumPickTheRow() {
        val song = MusicMetadata("Fake Song", "偽バンド", lengthMs = 240_000)
        val ours = youTubeMusicRow("Fake Song", "Nise Band • Real Album • 4:00", videoId = "real0000000")
        val other = youTubeMusicRow("Fake Song", "Nise Band • Other Album • 4:00", videoId = "other000000")
        for (rows in listOf(listOf(ours, other), listOf(other, ours))) {
            namesAndTabs(songs = rows, apple = mapOf("US" to appleSong("Fake Song", "Nise Band", 240_000, album = "Real Album")),
                elsewhere = mapOf("JP" to appleSong("Fake Song", "偽バンド", 240_000)))
            assertEquals("https://music.youtube.com/watch?v=real0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        }
    }

    @Test
    fun aSongNamedOtherwiseAtHomeIsItUpToTheSameLengthGiveOrTakeEightSeconds() {
        val song = MusicMetadata("Stay With Me", "Miki Matsubara")
        fun finds(length: String, id: Long = 7): String? {
            namesAndTabs(
                songs = listOf(youTubeMusicRow("真夜中のドア", "松原みき • Pocket Park • $length", videoId = "stay0000000")),
                apple = mapOf("AR" to appleSong("Stay With Me", "Miki Matsubara", 250_000, id = id)), elsewhere = mapOf("JP" to appleSong("真夜中のドア", "松原みき", 250_000))
            )
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) }
        }
        assertEquals("https://music.youtube.com/watch?v=stay0000000", finds("4:18"))
        assertNull(finds("4:19"))
        // An answer without its track's ID can't be looked up in Japan's store, so the name there stays unknown.
        assertNull(finds("4:18", id = 0))
        // Nor can Japan's search of the row's own name prove it the same recording, with no ID on either side to compare.
        namesAndTabs(
            songs = listOf(youTubeMusicRow("真夜中のドア", "松原みき • Pocket Park • 4:10", videoId = "stay0000000")),
            apple = mapOf("AR" to appleSong("Stay With Me", "Miki Matsubara", 250_000, id = 0), "JP" to appleSong("真夜中のドア", "松原みき", 250_000, id = 0))
        )
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        // Its length known nowhere, Deezer's 0 for a song it hasn't timed isn't one, so it's found at any length.
        namesAndTabs(
            songs = listOf(youTubeMusicRow("真夜中のドア", "松原みき • Pocket Park • 4:19", videoId = "stay0000000")),
            apple = mapOf("AR" to appleSong("Stay With Me", "Miki Matsubara", 0)), elsewhere = mapOf("JP" to appleSong("真夜中のドア", "松原みき", 0)),
            deezer = """[{"title":"Stay With Me","artist":{"name":"Miki Matsubara"},"duration":0}]"""
        )
        assertEquals("https://music.youtube.com/watch?v=stay0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun chatGptHasItsOwnWhileToPickAfterTheSearches() {
        val stayWithMe = MusicMetadata("Stay With Me", "Miki Matsubara")
        youTubeMusicTabs(songs = listOf(youTubeMusicRow("真夜中のドア", "松原みき • Pocket Park • 5:26", videoId = "door0000000")), videos = emptyList())
        // Slower than a search may take, but in its own time, it's still heard.
        var pickMs = 700L
        val matcher = ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> kotlinx.coroutines.delay(pickMs); 0 }, timeoutMs = 500, pickTimeoutMs = 1_500)
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=door0000000"), runBlocking { matcher.lookFor(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        // Past it, there's no answer, which isn't taken as not being there.
        pickMs = 2_000
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher.lookFor(MusicService.YOUTUBE_MUSIC, stayWithMe.copy(title = "Mayonaka no Door")) })
    }

    @Test
    fun aSongIsFoundOnYouTubeMusicByTheNamesAppleGivesItInOtherStores() {
        val stayWithMe = MusicMetadata("Stay With Me", "Miki Matsubara")
        val apple = mapOf("AR" to appleSong("Stay With Me", "Miki Matsubara"))
        val japanese = mapOf("JP" to appleSong("真夜中のドア〜stay with me", "松原みき"))
        // Under its Japanese name and artist, as long as the song, give or take a remaster's seconds.
        namesAndTabs(
            songs = listOf(
                youTubeMusicRow("真夜中のドア〜stay with me", "Someone Else • Covers • 5:12", videoId = "cover000000"),
                youTubeMusicRow("真夜中のドア〜stay with me", "松原みき • Pocket Park • 5:17", videoId = "door0000000")
            ),
            apple = apple, elsewhere = japanese
        )
        assertEquals("https://music.youtube.com/watch?v=door0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        // Its name both ways, "真夜中のドア〜stay with me - Mayonaka no Door", is each of them.
        namesAndTabs(songs = listOf(youTubeMusicRow("真夜中のドア〜stay with me - Mayonaka no Door", "松原みき • Pocket Park • 5:12", videoId = "door0000000")), apple = apple, elsewhere = japanese)
        assertEquals("https://music.youtube.com/watch?v=door0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        // Much longer, it's another recording.
        namesAndTabs(songs = listOf(youTubeMusicRow("真夜中のドア〜stay with me", "松原みき • Club Mixes • 5:43", videoId = "club0000000")), apple = apple, elsewhere = japanese)
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        // Without Apple's other names, the Japanese one isn't known.
        fake.requestedUrls.clear()
        namesAndTabs(songs = listOf(youTubeMusicRow("真夜中のドア〜stay with me", "松原みき • Pocket Park • 5:12", videoId = "door0000000")), apple = apple)
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, stayWithMe) })
        // Asked of every store that names it otherwise, by the song Apple has; not of the US store, as Argentina's found it
        // and names it in Latin letters too.
        val lookups = fake.requestedUrls.filter { "itunes.apple.com/lookup" in it }.map { it.toHttpUrl() }
        assertEquals(listOf("CN", "HK", "JP", "KR", "TW"), lookups.mapNotNull { it.queryParameter("country") }.sorted())
        assertTrue(lookups.all { it.queryParameter("id") == "7" })
        // But of the US store too where Argentina's has it only under its Japanese name, as the US store names it in Latin
        // letters, as YouTube Music may.
        fake.requestedUrls.clear()
        namesAndTabs(apple = mapOf("AR" to appleSong("真夜中のドア〜stay with me", "松原みき")))
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("真夜中のドア〜stay with me", "松原みき")) })
        assertEquals(
            listOf("CN", "HK", "JP", "KR", "TW", "US"),
            fake.requestedUrls.filter { "itunes.apple.com/lookup" in it }.mapNotNull { it.toHttpUrl().queryParameter("country") }.sorted()
        )
    }

    @Test
    fun theOfficialSongBeatsAnUploadWhenAppleKnowsALongerEditionOfIt() = runTest {
        // Recorded: Apple's US store names Full Moon's take (4:41) first, but YouTube Music has the single's (4:11),
        // while a fan's upload with the lyrics runs 4:42.
        val song = MusicMetadata("tasogare no bay city", "JUNKO YAGAMI")
        val us = appleSong("tasogare no bay city", "JUNKO YAGAMI", 281_200, id = 74904069) + "," +
            appleSong("Tasogare No Bay City", "JUNKO YAGAMI", 250_373, id = 260770646) + "," +
            appleSong("Lady-Ready", "JUNKO YAGAMI", 254_760, id = 260770751)
        val songs = listOf(
            youTubeMusicRow("黄昏のBAY CITY", "八神純子 • 黄昏のBAY CITY • 4:11", videoId = "QLHMhVonF-s"),
            youTubeMusicRow("黄昏のBay City (DISCOバージョン) (ボーナストラック)", "八神純子 • FULL MOON • 7:27", videoId = "Wey2yM_dNfc"),
            youTubeMusicRow("Lady-Ready", "八神純子 • 黄昏のBAY CITY • 4:15", videoId = "5_YotH_2o-M")
        )
        val videos = listOf(youTubeMusicRow("Junko Yagami (八神純子) - 黄昏のBay City [Lyrics Eng/Rom/Kan]", "Reidhaha • 1.5M views • 4:42", videoId = "TwSWeSQAm-g"))
        val finder = ExactMatcher(fake.inlineClient(), "US", ioDispatcher = StandardTestDispatcher(testScheduler))
        namesAndTabs(songs = songs, videos = videos, apple = mapOf("US" to us), elsewhere = mapOf("JP" to appleSong("黄昏のBay City", "八神純子", 281_200, id = 74904069)))
        assertEquals("https://music.youtube.com/watch?v=QLHMhVonF-s", finder.find(MusicService.YOUTUBE_MUSIC, song))
        // Not an edition Apple has, it's still another recording, and the upload that matches is what plays.
        namesAndTabs(songs = songs.drop(1), videos = videos, apple = mapOf("US" to us), elsewhere = mapOf("JP" to appleSong("黄昏のBay City", "八神純子", 281_200, id = 74904069)))
        assertEquals("https://music.youtube.com/watch?v=TwSWeSQAm-g", finder.find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aSongCreditedOtherwiseEverywhereButItsOwnCountryIsFoundByThatCountrysStore() {
        val song = MusicMetadata("光年之外 (電影《Passengers》中國區主題曲)", "鄧紫棋")
        val songs = listOf(youTubeMusicRow("光年之外 (電影 《Passengers》 中文主題曲)", "G.E.M. • 光年之外 • 3:56", videoId = "lightyears0"))
        // Only karaoke of it is credited to the name the link gives.
        val videos = listOf(youTubeMusicRow("鄧紫棋 - 光年之外(KTV伴唱)", "米米KTV • 1M views • 3:56", videoId = "karaoke0000"))
        // Argentina's and the US store credit it to G.E.M., Taiwan's to 鄧紫棋, and Japan's, looked up by the song, to G.E.M.
        val japan = mapOf("JP" to appleSong("光年之外 (電影《Passengers》中國區主題曲)", "G.E.M.", 235_505))
        namesAndTabs(songs = songs, videos = videos, apple = mapOf("TW" to appleSong("光年之外 (電影《Passengers》中國區主題曲)", "鄧紫棋", 235_505)), elsewhere = japan)
        assertEquals("https://music.youtube.com/watch?v=lightyears0", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        // Not known by G.E.M. anywhere, it isn't found, and the karaoke doesn't stand in for it.
        namesAndTabs(songs = songs, videos = videos, elsewhere = japan)
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun deezerMustIdentifyTheArtistBeforeNamingARecording() {
        val song = MusicMetadata("Hometown Blues", "THE BLUE HEARTS", lengthMs = 134_000)
        val row = youTubeMusicRow("Hometown Blues", "Tom Petty and the Heartbreakers • Album • 2:14", videoId = "wrong000000")
        val stream = requireNotNull(javaClass.getResourceAsStream("/matcher/deezer-blue-hearts.json.gz"))
        val kept = org.json.JSONObject(GZIPInputStream(stream).bufferedReader().use { it.readText() })
        namesAndTabs(songs = listOf(row), deezer = kept.getJSONObject("tracks").getJSONArray("data").toString())
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist") {
                FakeSpotify.html(request, kept.getJSONObject("artists").toString())
            } else answer(request)
        }
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = null)) })
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist") {
                FakeSpotify.html(request, """{"data":[{"id":7,"name":"Other"},{"id":2110,"name":"Tom Petty and the Heartbreakers"}]}""")
            } else answer(request)
        }
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun anInvalidDeezerArtistCannotLinkAZeroIdTrack() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "wrong000000")
        val track = """[{"title":"Song","artist":{"id":0,"name":"Artist"},"duration":240}]"""
        for (artist in listOf("""{"id":0,"name":"Artist"}""", """{"id":1,"name":"Various Artists"}""", """{"id":1,"name":"Artist + Other"}""")) {
            namesAndTabs(songs = listOf(row), deezer = track, deezerArtists = "[$artist]")
            assertNull(artist, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aBlankTitleCannotLinkADeezerArtistToAnUntitledRow() = runBlocking {
        val song = MusicMetadata("", "アーティスト", lengthMs = 240_000)
        val row = youTubeMusicRow("", "Artist • Album • 4:00", videoId = "wrong000000")
        val track = """[{"title":"","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(row), deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anAppleLengthGuessDoesNotProveAnotherArtistsRecordingId() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val other = youTubeMusicRow("別の歌", "別の人 • Album • 4:00", videoId = "other000000")
        namesAndTabs(songs = listOf(other), apple = mapOf("US" to appleSong("Song", "Other Artist", 240_000)))
        matcher("US").find(MusicService.YOUTUBE_MUSIC, song)
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().queryParameter("term") == "別の歌 別の人" })
    }

    @Test
    fun aCandidateWithoutAnAppleHomeStoreDoesNotInventOne() = runBlocking {
        val song = MusicMetadata("Song", "Band", lengthMs = 240_000)
        val row = youTubeMusicRow("Песня", "Band • Album • 4:00", videoId = "song0000000")
        namesAndTabs(songs = listOf(row), apple = mapOf("US" to appleSong("Song", "Band", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=song0000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().queryParameter("term") == "Песня Band" })
    }

    @Test
    fun aFailedDeezerArtistSearchIsRetriedWhenAppleKnowsTheLength() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト")
        val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
        val fan = youTubeMusicRow("Song - アーティスト", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(row), videos = listOf(fan), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)), deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val answer = fake.handler
        var offline = true
        fake.handler = { request ->
            if (offline && request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist") throw IOException("offline")
            answer(request)
        }
        var clock = 0L
        val matcher = ExactMatcher(fake.client(), "US", now = { clock }, artistAliases = ::artistAliases)
        assertEquals(ExactMatcher.Match.WaitingForNames, matcher.lookFor(MusicService.YOUTUBE_MUSIC, song))
        offline = false
        clock += ExactMatcher.UNSURE_FOR_MS
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=original000"), matcher.lookFor(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aVideoFoundWhileDeezerIsDownDoesNotEnterTheLookupCache() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
        val video = youTubeMusicRow("Song - アーティスト", "アーティスト • 1M views • 4:00", videoId = "video000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(row), videos = listOf(video), deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val answer = fake.handler
        var offline = true
        fake.handler = { request ->
            if (offline && request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist") throw IOException("offline")
            answer(request)
        }
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            var clock = 0L
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            val matcher = ExactMatcher(fake.client(), "US", Dispatchers.Unconfined, cache, now = { clock }, artistAliases = ::artistAliases)
            assertEquals("https://music.youtube.com/watch?v=video000000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
            offline = false
            clock += ExactMatcher.UNSURE_FOR_MS
            assertEquals("https://music.youtube.com/watch?v=original000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun aVideoFoundWhileDeezersTrackSearchIsDownIsAskedAgain() = runBlocking {
        val song = MusicMetadata("Song", "Artist")
        val video = youTubeMusicRow("Artist - Song", "Artist • 1M views • 4:00", videoId = "video000000")
        namesAndTabs(videos = listOf(video))
        val answer = fake.handler
        fake.handler = { request -> if (request.url.host == "api.deezer.com") throw IOException("offline") else answer(request) }
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            var clock = 0L
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            val matcher = ExactMatcher(fake.client(), "US", Dispatchers.Unconfined, cache, now = { clock })
            assertEquals("https://music.youtube.com/watch?v=video000000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
            val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
            namesAndTabs(songs = listOf(row), videos = listOf(video))
            clock += ExactMatcher.UNSURE_FOR_MS
            assertEquals("https://music.youtube.com/watch?v=original000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun aDeezerLengthDoesNotWidenAnAppleRecording() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト")
        val other = youTubeMusicRow("Other", "Artist • Album • 4:03", videoId = "other000000")
        val video = youTubeMusicRow("Song - アーティスト", "Fan • 1M views • 4:11", videoId = "wrong000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":243}]"""
        namesAndTabs(songs = listOf(other), videos = listOf(video), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)), deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aLiveRowCanUseTheTwoLengthsDeezerSuppliesAfterAppleFindsNone() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト")
        val live = youTubeMusicRow("別の歌 (ライブ)", "アーティスト • Album • 4:00", videoId = "live0000000")
        fun track(seconds: Int) = """{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":$seconds}"""
        suspend fun find(vararg durations: Int): String? {
            val tracks = durations.joinToString(",", "[", "]") { track(it) }
            namesAndTabs(songs = listOf(live), deezer = tracks, deezerArtists = """[{"id":1,"name":"Artist"}]""")
            return matcher().find(MusicService.YOUTUBE_MUSIC, song)
        }
        assertNull(find(240))
        assertNull(find(240, 243))
        assertEquals("https://music.youtube.com/watch?v=live0000000", find(240, 244))
    }

    @Test
    fun deezerCanFindTheArtistWhenItsTrackSuppliesTheOnlyLength() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト")
        val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(row), deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        assertEquals("https://music.youtube.com/watch?v=original000", matcher().find(MusicService.YOUTUBE_MUSIC, song))
        namesAndTabs(songs = listOf(row), deezer = track.replace("\"id\":1", "\"id\":2"), deezerArtists = """[{"id":1,"name":"Artist"}]""")
        assertNull(matcher().find(MusicService.YOUTUBE_MUSIC, song))
        namesAndTabs(songs = listOf(row), deezer = track.replace("\"duration\":240", "\"duration\":0"), deezerArtists = """[{"id":1,"name":"Artist"}]""")
        assertNull(matcher().find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun deezerCannotProveAnUnrelatedArtistByItsOwnSearchesAlone() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト")
        val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "wrong000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(row), deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        assertNull(ExactMatcher(fake.client(), "US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anEmptySongSearchDoesNotAskDeezerForAnArtistName() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        namesAndTabs()
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        val deezer = fake.requestedUrls.map { it.toHttpUrl() }.filter { it.host == "api.deezer.com" }
        assertEquals(listOf("/search/track"), deezer.map { it.encodedPath })
    }

    @Test
    fun anUnplayableOrUntimedSongCannotUseADeezerArtistName() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val withoutId = youTubeMusicRow("Song", "Artist • Album • 4:00")
        val withoutTime = youTubeMusicRow("Song", "Artist • Album", videoId = "original000")
        for (row in listOf(withoutId, withoutTime)) {
            namesAndTabs(songs = listOf(row))
            fake.requestedUrls.clear()
            assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
            val deezer = fake.requestedUrls.map { it.toHttpUrl() }.filter { it.host == "api.deezer.com" }
            assertEquals(listOf("/search/track"), deezer.map { it.encodedPath })
        }
    }

    @Test
    fun anUntimedSongDoesNotLetAnUnneededDeezerFailureBlockAVideo() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val untimed = youTubeMusicRow("Song", "Artist • Album", videoId = "other000000")
        val video = youTubeMusicRow("Song - アーティスト", "Fan • 1M views • 4:00", videoId = "fan00000000")
        namesAndTabs(songs = listOf(untimed), videos = listOf(video), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist") throw IOException("offline")
            answer(request)
        }
        assertEquals("https://music.youtube.com/watch?v=fan00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().host == "api.deezer.com" })
    }

    @Test
    fun anAppleProvedSongDoesNotWaitForDeezer() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
        namesAndTabs(songs = listOf(row), apple = mapOf("US" to appleSong("Song", "Artist", 240_000)),
            elsewhere = mapOf("JP" to appleSong("Song", song.artist, 240_000)))
        val answer = fake.handler
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com") release.await(30, SECONDS)
            answer(request)
        }
        try {
            val found = withTimeoutOrNull(5_000) { ExactMatcher(fake.client(), "US", timeoutMs = 30_000).find(MusicService.YOUTUBE_MUSIC, song) }
            assertEquals("https://music.youtube.com/watch?v=original000", found)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aHeldAppleCandidateDoesNotBlockAnIndependentlyProvedDeezerSong() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val candidate = youTubeMusicRow("別曲", "アーティスト • Album • 4:00", videoId = "other000000")
        val deezerRow = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(candidate, deezerRow), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)),
            deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val answer = fake.handler
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別曲 アーティスト") {
                entered.countDown()
                release.await(20, SECONDS)
            }
            if (request.url.host == "api.deezer.com") assertTrue(entered.await(5, SECONDS))
            answer(request)
        }
        try {
            val finder = ExactMatcher(fake.client(), "US", timeoutMs = 30_000, artistAliases = { setOf("アーティスト", "Artist") })
            val found = async(Dispatchers.Default) { finder.find(MusicService.YOUTUBE_MUSIC, song) }
            assertTrue(entered.await(5, SECONDS))
            assertEquals("https://music.youtube.com/watch?v=original000", withTimeoutOrNull(5_000) { found.await() })
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aHeldAppleCandidateDoesNotBlockTheKnownFanVideo() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val candidate = youTubeMusicRow("別曲", "アーティスト • Album • 4:00", videoId = "other000000")
        val fan = youTubeMusicRow("アーティスト - Song", "Fan • 1M views • 4:00", videoId = "fan00000000")
        namesAndTabs(songs = listOf(candidate), videos = listOf(fan), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        val answer = fake.handler
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別曲 アーティスト") {
                entered.countDown()
                release.await(20, SECONDS)
            }
            if (request.url.host == "api.deezer.com") assertTrue(entered.await(5, SECONDS))
            answer(request)
        }
        try {
            val finder = ExactMatcher(fake.client(), "US", timeoutMs = 30_000)
            val found = async(Dispatchers.Default) { finder.find(MusicService.YOUTUBE_MUSIC, song) }
            assertTrue(entered.await(5, SECONDS))
            assertEquals("https://music.youtube.com/watch?v=fan00000000", withTimeoutOrNull(5_000) { found.await() })
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aHeldArtistAliasLookupDoesNotConsumeTheMatcherDeadline() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
        val fan = youTubeMusicRow("アーティスト - Song", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(row), videos = listOf(fan), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)),
            deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val finder = ExactMatcher(fake.client(), "US", timeoutMs = 30_000, artistAliases = { awaitCancellation() })
        assertEquals(ExactMatcher.Match.WaitingForNames, withTimeoutOrNull(3_000) { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun anArtistsVideoAfterAFanDoesNotWaitForDeezer() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val fan = youTubeMusicRow("Song - アーティスト", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val own = youTubeMusicRow("Song - アーティスト", "アーティスト • 1M views • 4:00", videoId = "original000")
        namesAndTabs(videos = listOf(fan, own), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=original000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().host == "api.deezer.com" })
    }

    @Test
    fun anArtistPrefixDoesNotHideTheSameVideo() = runBlocking {
        val song = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val own = youTubeMusicRow("Song", "Artist • 1M views • 4:00", videoId = "original000")
        for (title in listOf("Artist - Song", "Artist – Song", "Artist–Song", "Artist「Song」MV", "Artist MV Song")) {
            val fan = youTubeMusicRow(title, "Fan • 1M views • 4:00", videoId = "fan00000000")
            namesAndTabs(videos = listOf(fan, own), apple = mapOf("US" to appleSong("Song", "Artist", 240_000)))
            assertEquals(title, "https://music.youtube.com/watch?v=original000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
            assertTrue(title, fake.requestedUrls.none { it.toHttpUrl().host == "api.deezer.com" })
        }
        val fan = youTubeMusicRow("Artist - Song", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val clip = youTubeMusicRow("Song", "Artist • 1M views • 0:30", videoId = "clip0000000")
        namesAndTabs(videos = listOf(fan, clip), apple = mapOf("US" to appleSong("Song", "Artist", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=fan00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    /** Issue #1302: only a tag that presents the video, as MV, is left off what's after the artist's 「Song」; other words stay. */
    @Test
    fun wordsAfterTheBracketedTitleKeepAFansVideoApart() = runBlocking {
        val song = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val own = youTubeMusicRow("Song", "Artist • 1M views • 4:00", videoId = "original000")
        val fan = youTubeMusicRow("Artist「Song」Lyric Video", "Fan • 1M views • 4:00", videoId = "fan00000000")
        namesAndTabs(videos = listOf(fan, own), apple = mapOf("US" to appleSong("Song", "Artist", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=fan00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    /** Issue #1302: a store that credits the artist with only a mark, as "♪", names no prefix: "「Song」MV" isn't plainly "Song". */
    // Japan credits the song to a mark alone, which says nothing about where a video's title starts: the artist's
    // 「Song」MV isn't the fan's Artist - Song, so it doesn't replace the fan's once the outage is over.
    @Test
    fun anArtistCreditedOnlyWithAMarkIsNoVideoPrefix() {
        val song = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val fan = youTubeMusicRow("Artist - Song", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val own = youTubeMusicRow("「Song」MV", "Artist • 1M views • 4:00", videoId = "original000")
        val apple = mapOf("US" to appleSong("Song", "Artist", 240_000))
        val elsewhere = mapOf("JP" to appleSong("Song", "♪", 240_000))
        val file = kotlin.io.path.createTempDirectory("lookups").toFile().resolve("lookups.json")
        var clock = 0L
        val matcher = ExactMatcher(
            fake.client(), "US", Dispatchers.Unconfined, LookupCache(file, Dispatchers.Unconfined), missingForMs = 60 * 60_000L, now = { clock }
        )
        namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = elsewhere, failing = setOf("JP"))
        val fanUrl = "https://music.youtube.com/watch?v=fan00000000"
        assertEquals(ExactMatcher.Match.Found(fanUrl, lasting = false), runBlocking { matcher.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = elsewhere)
        clock += ExactMatcher.UNSURE_FOR_MS
        assertEquals(ExactMatcher.Match.Found(fanUrl), runBlocking { matcher.lookFor(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun anArtistsVideoWithNoDurationCannotReplaceTheTimedFan() = runBlocking {
        val song = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val fan = youTubeMusicRow("Artist - Song", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val own = youTubeMusicRow("Artist - Song", "Artist • 1M views", videoId = "original000")
        namesAndTabs(videos = listOf(fan, own), apple = mapOf("US" to appleSong("Song", "Artist", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=fan00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().host == "api.deezer.com" })
    }

    @Test
    fun anArtistVideoMustMatchBothTheFirstVideoAndThePlayedLength() = runBlocking {
        suspend fun find(firstTime: String, ownTime: String, played: Long?, appleLength: Long = 240_000): String? {
            val song = MusicMetadata("Song", "Artist", lengthMs = played)
            val fan = youTubeMusicRow("Artist - Song", "Fan • 1M views • $firstTime", videoId = "fan00000000")
            val own = youTubeMusicRow("Song", "Artist • 1M views • $ownTime", videoId = "original000")
            namesAndTabs(videos = listOf(fan, own), apple = mapOf("US" to appleSong("Song", "Artist", appleLength)))
            return matcher("US").find(MusicService.YOUTUBE_MUSIC, song)
        }
        val own = "https://music.youtube.com/watch?v=original000"
        val fan = "https://music.youtube.com/watch?v=fan00000000"
        assertEquals(own, find("4:00", "4:03", 240_000))
        assertEquals(fan, find("4:00", "4:04", 240_000))
        assertEquals(fan, find("4:08", "4:00", 240_000))
        assertEquals(fan, find("4:00", "4:00", 245_000))
        assertEquals(own, find("4:00", "4:00", null))
        assertEquals(own, find("4:00", "4:00", 0))
        assertEquals(own, find("4:00", "4:00", -1_000))
    }

    @Test
    fun anUnrelatedPrefixIsNotRemovedFromAnArtistVideo() = runBlocking {
        val song = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val fan = youTubeMusicRow("Artist - Song", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val own = youTubeMusicRow("Official - Song", "Artist • 1M views • 4:00", videoId = "original000")
        namesAndTabs(videos = listOf(fan, own), apple = mapOf("US" to appleSong("Song", "Artist", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=fan00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anUnclosedArtistVideoTitleDoesNotReplaceTheFan() = runBlocking {
        val song = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val fan = youTubeMusicRow("Artist - Song", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val own = youTubeMusicRow("Artist「Song", "Artist • 1M views • 4:00", videoId = "original000")
        namesAndTabs(videos = listOf(fan, own), apple = mapOf("US" to appleSong("Song", "Artist", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=fan00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aClosingBracketInTheArtistsNameDoesNotEndTheSong() = runBlocking {
        val song = MusicMetadata("Song", "Artist」", lengthMs = 240_000)
        val fan = youTubeMusicRow("Artist」「Song」MV", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val own = youTubeMusicRow("Song", "Artist」 • 1M views • 4:00", videoId = "original000")
        namesAndTabs(videos = listOf(fan, own), apple = mapOf("US" to appleSong("Song", "Artist」", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=original000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anArtistsOtherVersionOrPartDoesNotReplaceTheFansVideo() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val fan = youTubeMusicRow("Song - アーティスト", "Fan • 1M views • 4:00", videoId = "fan00000000")
        for ((title, length) in listOf("Song - アーティスト (Japanese Version)" to "4:00", "Song - アーティスト (Part 2)" to "4:00", "Song - アーティスト" to "0:30")) {
            val own = youTubeMusicRow(title, "アーティスト • 1M views • $length", videoId = "other000000")
            namesAndTabs(videos = listOf(fan, own), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
            assertEquals(title, "https://music.youtube.com/watch?v=fan00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun appleProvedRowsBeatDeezerOnlyRows() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val deezerRow = youTubeMusicRow("Song", "Deezer Artist • Album • 4:00", videoId = "deezer00000")
        val appleRow = youTubeMusicRow("別名", "アーティスト • Album • 4:00", videoId = "apple000000")
        val deezer = """[{"title":"Song","artist":{"id":1,"name":"Deezer Artist"},"duration":240}]"""
        val aliases: suspend (String) -> Set<String> = { setOf("アーティスト", "Deezer Artist") }
        val artists = """[{"id":1,"name":"Deezer Artist"}]"""
        namesAndTabs(songs = listOf(deezerRow, appleRow), deezer = deezer, deezerArtists = artists)
        assertEquals("https://music.youtube.com/watch?v=deezer00000", ExactMatcher(fake.client(), "US", artistAliases = aliases).find(MusicService.YOUTUBE_MUSIC, song))

        namesAndTabs(songs = listOf(deezerRow, appleRow), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)), deezer = deezer, deezerArtists = artists)
        val answer = fake.handler
        val deezerAnswered = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別名 アーティスト") {
                assertTrue(deezerAnswered.await(5, SECONDS))
                FakeSpotify.html(request, """{"results":[${appleSong("別名", "アーティスト", 240_000)}]}""")
            } else {
                val response = answer(request)
                if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist") deezerAnswered.countDown()
                response
            }
        }
        val finder = ExactMatcher(fake.client(), "US", timeoutMs = 30_000, artistAliases = aliases)
        assertEquals("https://music.youtube.com/watch?v=apple000000", withTimeoutOrNull(5_000) { finder.find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun anAppleProvedCandidateCancelsAnInFlightArtistLookup() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val candidate = youTubeMusicRow("別名", "アーティスト • Album • 4:00", videoId = "apple000000")
        val deezerRow = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "deezer00000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(candidate, deezerRow), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)),
            deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val answer = fake.handler
        val aliasStarted = CountDownLatch(1)
        val aliasCancelled = AtomicBoolean(false)
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別名 アーティスト") {
                assertTrue(aliasStarted.await(5, SECONDS))
                FakeSpotify.html(request, """{"results":[${appleSong("別名", "アーティスト", 240_000)}]}""")
            } else answer(request)
        }
        val finder = ExactMatcher(fake.client(), "US", timeoutMs = 30_000, artistAliases = {
            aliasStarted.countDown()
            try { awaitCancellation() } finally { aliasCancelled.set(true) }
        }, artistAliasTimeoutMs = 30_000)
        assertEquals("https://music.youtube.com/watch?v=apple000000", withTimeoutOrNull(5_000) { finder.find(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(aliasCancelled.get())
    }

    @Test
    fun aFailedCandidateSearchIsNotRememberedAsFinalInEitherResponseOrder() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val candidate = youTubeMusicRow("別曲", "アーティスト • Album • 4:00", videoId = "other000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        for (appleFirst in listOf(true, false)) {
            namesAndTabs(songs = listOf(candidate), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)),
                deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
            val answer = fake.handler
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            fake.handler = { request ->
                val candidateSearch = request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別曲 アーティスト"
                val deezerSearch = request.url.host == "api.deezer.com"
                if (candidateSearch && !appleFirst || deezerSearch && appleFirst) assertTrue(release.await(5, SECONDS))
                if (candidateSearch && appleFirst || deezerSearch && !appleFirst) started.countDown()
                if (candidateSearch) throw IOException("candidate search failed")
                answer(request)
            }
            try {
                val finder = ExactMatcher(fake.client(), "US", timeoutMs = 30_000, artistAliases = ::artistAliases)
                val found = async(Dispatchers.Default) { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) }
                assertTrue(started.await(5, SECONDS))
                delay(250)
                release.countDown()
                assertEquals("appleFirst=$appleFirst", ExactMatcher.Match.Found("https://music.youtube.com/watch?v=other000000", lasting = false),
                    withTimeoutOrNull(5_000) { found.await() })
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun aFailedCandidateStillNeedsRetryWhenDeezerFindsAFanVideoFirst() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val candidate = youTubeMusicRow("別曲", "アーティスト • Album • 4:00", videoId = "other000000")
        val fan = youTubeMusicRow("アーティスト - Song", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(candidate), videos = listOf(fan), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)),
            deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val answer = fake.handler
        val deezerAnswered = CountDownLatch(1)
        val releaseApple = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別曲 アーティスト") {
                assertTrue(releaseApple.await(5, SECONDS))
                throw IOException("candidate search failed")
            }
            if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist") deezerAnswered.countDown()
            answer(request)
        }
        try {
            val finder = ExactMatcher(fake.client(), "US", timeoutMs = 30_000, artistAliases = ::artistAliases, appleProofWaitMs = 5_000)
            val found = async(Dispatchers.Default) { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) }
            assertTrue(deezerAnswered.await(5, SECONDS))
            delay(250)
            releaseApple.countDown()
            assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=other000000", lasting = false),
                withTimeoutOrNull(5_000) { found.await() })
        } finally {
            releaseApple.countDown()
        }
    }

    @Test
    fun anAppleCandidateSearchIsReusedForDuplicateRows() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val candidate = youTubeMusicRow("別名", "アーティスト • Album • 4:00", videoId = "apple000000")
        namesAndTabs(songs = listOf(candidate, candidate), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別名 アーティスト") {
                FakeSpotify.html(request, """{"results":[${appleSong("別名", "アーティスト", 240_000)}]}""")
            } else answer(request)
        }
        fake.requestedUrls.clear()
        assertEquals("https://music.youtube.com/watch?v=apple000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        assertEquals(1, fake.requestedUrls.count { it.toHttpUrl().queryParameter("term") == "別名 アーティスト" })
    }

    @Test
    fun aLiveAlbumCandidateCannotUseTheStudioRecordingsAppleId() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val live = youTubeMusicRow("別名", "アーティスト • Live at Budokan • 4:01", videoId = "live0000000")
        val studio = youTubeMusicRow("別名", "アーティスト • Studio • 4:00", videoId = "studio00000")
        val apple = appleSong("Song", "アーティスト", 240_000, id = 7, album = "Studio") + "," +
            appleSong("Song", "アーティスト", 241_000, id = 8, album = "Live at Budokan")
        namesAndTabs(songs = listOf(live, studio), apple = mapOf("US" to apple))
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別名 アーティスト") {
                FakeSpotify.html(request, """{"results":[${appleSong("別名", "アーティスト", 240_000, id = 7, album = "Studio")}]}""")
            } else answer(request)
        }
        assertEquals("https://music.youtube.com/watch?v=studio00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anAppleSearchWithIndistinguishableStudioAndLiveResultsCannotProveTheRow() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val candidate = youTubeMusicRow("別名", "アーティスト • Unknown • 4:00", videoId = "wrong000000")
        namesAndTabs(songs = listOf(candidate), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000, id = 7, album = "Studio")))
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別名 アーティスト") {
                val studio = appleSong("別名", "アーティスト", 240_000, id = 7, album = "Studio")
                val live = appleSong("別名", "アーティスト", 241_000, id = 8, album = "Live at Budokan")
                FakeSpotify.html(request, """{"results":[$studio,$live]}""")
            } else answer(request)
        }
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun oneAppleAnswerCannotChooseBetweenDifferentRowsWithTheSameName() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val first = youTubeMusicRow("別名", "アーティスト • First • 4:00", videoId = "first000000")
        val second = youTubeMusicRow("別名", "アーティスト • Second • 4:00", videoId = "second00000")
        namesAndTabs(songs = listOf(first, second), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別名 アーティスト") {
                FakeSpotify.html(request, """{"results":[${appleSong("別名", "アーティスト", 240_000)}]}""")
            } else answer(request)
        }
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun zeroOrNegativeSourceLengthDoesNotDisambiguateSongRows() = runBlocking {
        val first = youTubeMusicRow("別名", "アーティスト • First • 4:00", videoId = "first000000")
        val second = youTubeMusicRow("別名", "アーティスト • Second • 4:00", videoId = "second00000")
        for (length in listOf(null, 0L, -1L)) {
            namesAndTabs(songs = listOf(first, second), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
            assertNull("length=$length", matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "アーティスト", lengthMs = length)))
        }
    }

    @Test
    fun theSourceAlbumDistinguishesSameNamedSongRows() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val first = youTubeMusicRow("別名", "アーティスト • Another Album • 4:00", videoId = "first000000")
        val second = youTubeMusicRow("別名", "アーティスト • Studio • 4:00", videoId = "second00000")
        namesAndTabs(songs = listOf(first, second), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000, album = "Studio")),
            elsewhere = mapOf("JP" to appleSong("別名", "アーティスト", 240_000, album = "Studio")))
        assertEquals("https://music.youtube.com/watch?v=second00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun theSourceAlbumDoesNotProveAnUnrelatedSong() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val first = youTubeMusicRow("別曲", "アーティスト • Studio • 4:00", videoId = "first000000")
        val second = youTubeMusicRow("別曲", "アーティスト • Other • 4:00", videoId = "second00000")
        namesAndTabs(songs = listOf(first, second), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000, album = "Studio")))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aLiveAlbumCannotMakeTheOnlyStudioCandidateAmbiguous() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val studio = youTubeMusicRow("別名", "アーティスト • Best • 4:00", videoId = "first000000")
        val live = youTubeMusicRow("別名", "アーティスト • Live at Budokan • 4:00", videoId = "second00000")
        namesAndTabs(songs = listOf(studio, live), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000, album = "Studio")),
            elsewhere = mapOf("JP" to appleSong("別名", "アーティスト", 240_000, album = "Studio")))
        assertEquals("https://music.youtube.com/watch?v=first000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anExplicitlyRequestedLiveRecordingChoosesTheLiveAlbum() = runBlocking {
        val song = MusicMetadata("Song (Live)", "アーティスト", lengthMs = 240_000)
        val studio = youTubeMusicRow("別名", "アーティスト • Best • 4:00", videoId = "first000000")
        val live = youTubeMusicRow("別名", "アーティスト • Live at Budokan • 4:00", videoId = "second00000")
        namesAndTabs(songs = listOf(studio, live), apple = mapOf("US" to appleSong("Song (Live)", "アーティスト", 240_000, album = "Studio")),
            elsewhere = mapOf("JP" to appleSong("別名", "アーティスト", 240_000, album = "Studio")))
        assertEquals("https://music.youtube.com/watch?v=second00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun identicalDisplayedSongRowsOpenTheFirst() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val first = youTubeMusicRow("別名", "アーティスト • Studio • 4:00", videoId = "first000000")
        val second = youTubeMusicRow("別名", "アーティスト • Studio • 4:00", videoId = "second00000")
        namesAndTabs(songs = listOf(first, second), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=first000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anExplicitBadgeAloneIsTheSameRecording() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val first = youTubeMusicRow("別名", "アーティスト • Studio • 4:00", videoId = "first000000")
        val second = JSONObject(youTubeMusicRow("別名", "アーティスト • Studio • 4:00", videoId = "second00000"))
        second.getJSONObject("musicResponsiveListItemRenderer").put("badges", JSONArray().put(JSONObject().put("musicInlineBadgeRenderer",
            JSONObject().put("icon", JSONObject().put("iconType", "MUSIC_EXPLICIT_BADGE")))))
        namesAndTabs(songs = listOf(first, second.toString()), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000, album = "Studio")))
        assertEquals("https://music.youtube.com/watch?v=first000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        // Apple's one edition is explicit: the explicit row.
        val explicitAtApple = appleSong("Song", "アーティスト", 240_000, album = "Studio").removeSuffix("}") + ""","trackExplicitness":"explicit"}"""
        namesAndTabs(songs = listOf(first, second.toString()), apple = mapOf("US" to explicitAtApple))
        assertEquals("https://music.youtube.com/watch?v=second00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun unrelatedAmbiguousSongsDoNotHideTheArtistsVideo() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val first = youTubeMusicRow("別曲", "アーティスト • Studio • 4:00", videoId = "first000000")
        val second = youTubeMusicRow("別曲", "アーティスト • Live at Budokan • 4:00", videoId = "second00000")
        val video = youTubeMusicRow("アーティスト - Song", "アーティスト • 1M views • 4:00", videoId = "video000000")
        namesAndTabs(songs = listOf(first, second), videos = listOf(video), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=video000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    /**
     * Issue #1302: two rows nothing tells apart may be the song under another name, so beside them only a video as long
     * as the song opens. Rows by someone else, or as long as no recording of the song, can't be it.
     */
    @Test
    fun onlyRowsThatCouldBeTheSongHideALongerVideo() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト")
        fun video(details: String) = youTubeMusicRow("アーティスト - Song", "アーティスト • 1M views$details", videoId = "video000000")
        fun rows(artist: String, length: String) = listOf("Studio", "Live at Budokan").mapIndexed { i, album ->
            youTubeMusicRow("別曲", listOf(artist, album, length).filter(String::isNotEmpty).joinToString(" • "), videoId = "other00000$i")
        }
        val opens = "https://music.youtube.com/watch?v=video000000"
        class Search(val what: String, val songs: List<String>, val videoDetails: String, val opens: String?)
        for (search in listOf(
            Search("as long as the song", rows("アーティスト", "4:00"), " • 4:05", null),
            Search("untimed", rows("アーティスト", ""), " • 4:05", null),
            Search("by someone else", rows("他人", "4:00"), " • 4:05", opens),
            Search("longer than the song", rows("アーティスト", "5:00"), " • 4:05", opens),
            // With no length on the link, the catalog's says which video is as long as the song.
            Search("the video as long as the song", rows("アーティスト", "4:00"), " • 4:00", opens),
            Search("an untimed video", rows("アーティスト", "4:00"), "", null)
        )) {
            namesAndTabs(songs = search.songs, videos = listOf(video(search.videoDetails)), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
            assertEquals(search.what, search.opens, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    /** Issue #1302: the artist's video may run longer than the link, unless the first video, of another take, says to hold it to the link. */
    @Test
    fun aLongerArtistVideoOpensUnlessTheFirstVideoIsAnotherTake() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val long = youTubeMusicRow("アーティスト - Song", "アーティスト • 1M views • 4:30", videoId = "long0000000")
        val apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000))
        namesAndTabs(videos = listOf(long), apple = apple)
        assertEquals("https://music.youtube.com/watch?v=long0000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        val teaser = youTubeMusicRow("アーティスト - Song", "アーティスト • 1M views • 1:30", videoId = "teaser00000")
        namesAndTabs(videos = listOf(teaser, long), apple = apple)
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        // A link without a length holds it to the catalog's: the song's, or, untimed there, another edition's.
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = null)))
        val untimed = mapOf("US" to appleSong("Song", "アーティスト", 0, id = 7) + "," + appleSong("Song", "アーティスト", 240_000, id = 8))
        namesAndTabs(videos = listOf(long), apple = untimed)
        assertEquals("https://music.youtube.com/watch?v=long0000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = null)))
        namesAndTabs(videos = listOf(teaser, long), apple = untimed)
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = null)))
    }

    @Test
    fun unrelatedAmbiguousSongsDoNotHideTheDeezerSong() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val first = youTubeMusicRow("別曲", "アーティスト • Studio • 4:00", videoId = "first000000")
        val second = youTubeMusicRow("別曲", "アーティスト • Live at Budokan • 4:00", videoId = "second00000")
        val right = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
        val deezer = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"duration":240}]"""
        namesAndTabs(songs = listOf(first, second, right), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)),
            deezer = deezer, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val finder = ExactMatcher(fake.client(), "US", artistAliases = { setOf("アーティスト", "Artist") })
        assertEquals("https://music.youtube.com/watch?v=original000", finder.find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aUniqueDeezerAlbumDistinguishesSameNamedRows() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val first = youTubeMusicRow("別名 - Song", "Artist • Studio • 4:00", videoId = "original000")
        val second = youTubeMusicRow("別名 - Song", "Artist • Another Album • 4:00", videoId = "other000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":"Studio"},"duration":240}]"""
        namesAndTabs(songs = listOf(first, second), deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val finder = ExactMatcher(fake.client(), "US", artistAliases = { setOf("アーティスト", "Artist") })
        assertEquals("https://music.youtube.com/watch?v=original000", finder.find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun deezerCannotUseTheLatinHalfOfAnAlbumMixToNameTheStudioSong() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val mix = youTubeMusicRow("別名 (Album Mix) - Song", "Artist • Diamond • 4:00", videoId = "mix00000000")
        val studio = youTubeMusicRow("別名 - Song", "Artist • Dear • 4:00", videoId = "original000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":"Diamond"},"duration":240},{"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":"Dear"},"duration":240}]"""
        namesAndTabs(songs = listOf(mix, studio), deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val finder = ExactMatcher(fake.client(), "US", artistAliases = { setOf("アーティスト", "Artist") })
        assertEquals("https://music.youtube.com/watch?v=original000", finder.find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aBilingualTitleDoesNotProveARowFromAnotherAlbum() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val other = youTubeMusicRow("別名 - Song", "Artist • Another Album • 4:00", videoId = "other000000")
        val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":"Studio"},"duration":240}]"""
        namesAndTabs(songs = listOf(other), deezer = track, deezerArtists = """[{"id":1,"name":"Artist"}]""")
        val finder = ExactMatcher(fake.client(), "US", artistAliases = { setOf("アーティスト", "Artist") })
        assertNull(finder.find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anotherAppleEditionDoesNotRejectTheUnprovenSong() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val row = youTubeMusicRow("別名", "アーティスト • Single • 4:00", videoId = "original000")
        namesAndTabs(songs = listOf(row), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000, id = 7, album = "Studio")))
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別名 アーティスト") {
                FakeSpotify.html(request, """{"results":[${appleSong("別名", "アーティスト", 240_000, id = 8, album = "Single")}]}""")
            } else answer(request)
        }
        assertEquals("https://music.youtube.com/watch?v=original000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aSourceSearchEditionCanProveTheCandidateByItsOwnId() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val other = youTubeMusicRow("別曲", "アーティスト • Other • 4:00", videoId = "other000000")
        val row = youTubeMusicRow("別名", "アーティスト • Single • 4:00", videoId = "original000")
        val fan = youTubeMusicRow("アーティスト - Song", "Fan • 1M views • 4:00", videoId = "fan00000000")
        val source = appleSong("Song", "アーティスト", 240_000, id = 7, album = "Studio") + "," +
            appleSong("Song", "アーティスト", 240_000, id = 8, album = "Single")
        namesAndTabs(songs = listOf(other, row), videos = listOf(fan), apple = mapOf("US" to source))
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("term") == "別名 アーティスト") {
                FakeSpotify.html(request, """{"results":[${appleSong("別名", "アーティスト", 240_000, id = 8, album = "Single")}]}""")
            } else answer(request)
        }
        assertEquals("https://music.youtube.com/watch?v=original000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun appleCandidateProofSearchesAtMostTwoRows() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val rows = listOf("別曲一", "別曲二", "別曲三", "別曲四").mapIndexed { i, title ->
            youTubeMusicRow(title, "アーティスト • Album • 4:00", videoId = "candidate0$i")
        }
        namesAndTabs(songs = rows, apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        fake.requestedUrls.clear()
        matcher("US").find(MusicService.YOUTUBE_MUSIC, song)
        val candidates = fake.requestedUrls.map { it.toHttpUrl() }.filter { it.host == "itunes.apple.com" && it.queryParameter("term")?.startsWith("別曲") == true }
        assertEquals("Candidate searches", 2, candidates.size)
    }

    @Test
    fun aKnownSongDoesNotSearchAppleForAnotherCandidate() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val known = youTubeMusicRow("別名", "アーティスト • Album • 4:00", videoId = "known000000")
        val candidate = youTubeMusicRow("別曲", "アーティスト • Album • 4:00", videoId = "other000000")
        namesAndTabs(songs = listOf(known, candidate), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)),
            elsewhere = mapOf("JP" to appleSong("別名", "アーティスト", 240_000)))
        fake.requestedUrls.clear()
        assertEquals("https://music.youtube.com/watch?v=known000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().queryParameter("term") == "別曲 アーティスト" })
    }

    @Test
    fun aDifferentLengthDoesNotMakeTheMatchingAwakeningAmbiguous() = runBlocking {
        val song = MusicMetadata("Awakening", "佐藤 博", lengthMs = 152_907)
        val short = youTubeMusicRow("AWAKENING（覚醒） - Awakening (Kakusei)", "Hiroshi Sato • Awakening • 2:29", videoId = "ZgKbojgTD6g")
        val right = youTubeMusicRow("AWAKENING（覚醒） - Awakening (Kakusei)", "Hiroshi Sato • Awakening (Special Edition) • 2:33", videoId = "xooyZmoKSas")
        val fan = youTubeMusicRow("佐藤博　Awakening", "domon@guitar • 915 views • 2:30", videoId = "buP2EkPGA3g")
        val editions = listOf(148_453L, 152_907L, 217_840L, 221_773L).joinToString(",") {
            appleSong("Awakening", "Hiroshi Sato", it, id = 1507070073, album = "Awakening (Special Edition)")
        }
        val native = appleSong("AWAKENING(覚醒)", "佐藤 博", 152_907, id = 1507070073, album = "アウェイクニング スペシャル・エディション")
        namesAndTabs(songs = listOf(short, right), videos = listOf(fan), apple = mapOf("US" to editions), elsewhere = mapOf("JP" to native))
        assertEquals("https://music.youtube.com/watch?v=xooyZmoKSas", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anUntimedSongCannotBeRuledOutByTheSourceLength() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val timed = youTubeMusicRow("Song", "アーティスト • First • 4:00", videoId = "first000000")
        val untimed = youTubeMusicRow("Song", "アーティスト • Second", videoId = "second00000")
        // Nothing tells the two apart, so the first as long as the link opens, as on main, wherever it's listed.
        for (rows in listOf(listOf(timed, untimed), listOf(untimed, timed))) {
            namesAndTabs(songs = rows, apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
            assertEquals("https://music.youtube.com/watch?v=first000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun directlyNamedRowsKeepEquivalentStudioReleasesInSearchOrder() = runBlocking {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val first = youTubeMusicRow("Song", "アーティスト • First • 4:00", videoId = "first000000")
        val identical = youTubeMusicRow("Song", "アーティスト • First • 4:00", videoId = "second00000")
        val otherAlbum = youTubeMusicRow("Song", "アーティスト • Second • 4:00", videoId = "second00000")
        namesAndTabs(songs = listOf(first, identical), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=first000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        namesAndTabs(songs = listOf(first, otherAlbum), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=first000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aKnownBilingualTitleAndAlbumDistinguishTheStudioRecording() = runBlocking {
        val song = MusicMetadata("Totsuzen No Okurimono", "大貫妙子", lengthMs = 304_293)
        val live = youTubeMusicRow("突然の贈りもの - Totsuzen no Okurimono", "Taeko Onuki • Taeko Onuki Meets Akira Senju Symphonic Concert 2016 • 5:02", videoId = "PF1R6oerEeY")
        val studio = youTubeMusicRow("突然の贈りもの - Totsuzen No Okurimono", "Taeko Onuki • Mignonne (Mastered by Bernie Grundman) • 5:05", videoId = "VK84ufw2zI8")
        val american = appleSong("Totsuzen No Okurimono", "Taeko Onuki", 304_293, id = 1597423773, album = "Mignonne (Mastered by Bernie Grundman)")
        val japanese = appleSong("突然の贈りもの", "大貫妙子", 304_293, id = 1597423773, album = "MIGNONNE (Mastered by Bernie Grundman)")
        namesAndTabs(songs = listOf(live, studio), apple = mapOf("US" to american), elsewhere = mapOf("JP" to japanese))
        assertEquals("https://music.youtube.com/watch?v=VK84ufw2zI8", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun deezerDoesNotNameCoversOrCollaborationArtists() {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "wrong000000")
        fun find(firstArtist: String, album: String): String? {
            val track = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":"$album"},"duration":240}]"""
            namesAndTabs(songs = listOf(row), deezer = track)
            val answer = fake.handler
            fake.handler = { request ->
                if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist") {
                    FakeSpotify.html(request, """{"data":[{"id":1,"name":"$firstArtist"}]}""")
                } else answer(request)
            }
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) }
        }
        for (artist in listOf("Various Artists", "Artist + Other", "Artist, Other", "Artist & Other", "Artist feat. Other")) {
            assertNull(artist, find(artist, "Album"))
        }
        for (album in listOf("Karaoke", "Cover", "Instrumental", "Live")) {
            assertNull(album, find("Artist", album))
        }
        for (credit in listOf("Various Artists", "Various Artists & Artist")) {
            val various = """[{"title":"Song","artist":{"id":1,"name":"$credit"},"duration":240}]"""
            namesAndTabs(songs = listOf(youTubeMusicRow("Song", "$credit • Album • 4:00", videoId = "wrong000000")), deezer = various)
            val answer = fake.handler
            fake.handler = { request ->
                if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/search/artist") {
                    FakeSpotify.html(request, """{"data":[{"id":1,"name":"Artist"}]}""")
                } else answer(request)
            }
            assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        }
    }

    @Test
    fun deezerTakesNoArtistWhoseNameOnlyHoldsAGuests() {
        // Deezer's first artist for the link's credit names the song, by the lead rule the rows go by (Issue #1388).
        val row = youTubeMusicRow("Paper Lanterns", "Corvo Lantern • Album • 4:00", videoId = "lantern0000")
        val track = """[{"title":"Paper Lanterns","artist":{"id":1,"name":"Corvo Lantern"},"duration":240}]"""
        fun find(credit: String): String? {
            namesAndTabs(songs = listOf(row), deezer = track, deezerArtists = """[{"id":1,"name":"Corvo Lantern"}]""")
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Paper Lanterns", credit, lengthMs = 240_000)) }
        }
        // A guest, or a later name of a list, is no Corvo Lantern.
        for (credit in listOf("Fake Band feat. Corvo", "Fake Band, Corvo", "Fake Band with Corvo", "Fake Band vs. Corvo", "Fake Band con Corvo")) {
            assertNull(credit, find(credit))
        }
        // Nor is another artist; while the lead's own name, or a lead inside the lead, is.
        assertNull(find("Other Band"))
        for (credit in listOf("Corvo Lantern", "Corvo", "Corvo feat. Guest", "Corvo with Guest")) {
            assertEquals(credit, "https://music.youtube.com/watch?v=lantern0000", find(credit))
        }
    }

    @Test
    fun aHomeStoreTakesNoArtistWhoseNameOnlyHoldsAGuests() {
        // Japan's store names Apple's song as the link does, but by a longer name than its guest's (Issue #1388).
        val row = youTubeMusicRow("Paper Lanterns", "Corvo Lantern • Album • 4:00", videoId = "lantern0000")
        fun find(credit: String, home: String = "コルボランタン"): String? {
            namesAndTabs(
                songs = listOf(row), apple = mapOf("AR" to appleSong("Paper Lanterns", "Corvo Lantern", 240_000)),
                elsewhere = mapOf("JP" to appleSong("紙の灯籠", home, 240_000))
            )
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("紙の灯籠", credit, lengthMs = 240_000)) }
        }
        for (credit in listOf("偽バンド feat. コルボラン", "偽バンド、コルボラン", "偽バンド, コルボラン", "偽バンド with コルボラン")) {
            assertNull(credit, find(credit))
        }
        assertNull(find("別のバンド"))
        // The lead's own name, or a lead inside the lead, is the artist's.
        for (credit in listOf("コルボランタン", "コルボラン", "コルボラン feat. ゲスト")) {
            assertEquals(credit, "https://music.youtube.com/watch?v=lantern0000", find(credit))
        }
    }

    @Test
    fun deezerTakesNoArtistByAnAliasWhoseGuestIsInTheirName() = runBlocking {
        // Nor does an alias of the link's artist prove Deezer's artist by its guest's name (Issue #1388).
        assertEquals(false, deezerArtistMatches("偽バンド feat. コルボ", "Corvo Lantern") { setOf("Fake Band feat. Corvo") })
        assertEquals(true, deezerArtistMatches("偽バンド feat. コルボ", "Fake Band") { setOf("Fake Band feat. Corvo") })
        assertEquals(null, deezerArtistMatches("偽バンド", "Corvo Lantern") { null })
        // A credit of signs alone says no one, so anyone is its artist, as before: "!!!" is "!!!", and "Band" is "!!!".
        assertEquals(true, deezerArtistMatches("!!!", "!!!") { null })
        assertEquals(true, deezerArtistMatches("★★★", "!!!") { emptySet() })
        assertEquals(true, deezerArtistMatches("Fake Band", "!!!") { null })
        // While signs alone are no one's name: "!!!" is no "Fake Band".
        assertEquals(false, deezerArtistMatches("!!!", "Fake Band") { emptySet() })
    }

    @Test
    fun aHomeStoreNamesASongBySignsAloneAsBefore() {
        // Japan's store names the song as the link does. A link credited to signs alone says no one, so any artist there is
        // its, as on main.
        val row = youTubeMusicRow("Paper Lanterns", "Fake Band • Album • 4:00", videoId = "lantern0000")
        fun find(credit: String, home: String): String? {
            namesAndTabs(
                songs = listOf(row), apple = mapOf("AR" to appleSong("Paper Lanterns", "Fake Band", 240_000)),
                elsewhere = mapOf("JP" to appleSong("紙の灯籠", home, 240_000))
            )
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("紙の灯籠", credit, lengthMs = 240_000)) }
        }
        assertEquals("https://music.youtube.com/watch?v=lantern0000", find("!!!", "★"))
        assertEquals("https://music.youtube.com/watch?v=lantern0000", find("!!!", "偽バンド"))
        // While signs alone are no one's name: "★" is no 偽バンド.
        assertNull(find("偽バンド", "★"))
    }

    @Test
    fun aStoreNamesTheSongByTheLinksArtistOnlyByTheLeadRule() {
        // Whether Apple's other stores credit the song to the link's artist, which makes Apple's album the song's.
        fun named(artist: String, vararg stores: String) = namedByLinksArtist(stores.map { JSONObject().put("artistName", it) }, artist)
        assertTrue(named("偽バンド", "Fake Band", "偽バンド"))
        assertTrue(named("偽バンド＆コルボラン", "偽バンド"))
        // A longer name that holds a later name of the link's list, or a guest's, is no artist of theirs (Issue #1388).
        assertFalse(named("偽バンド＆コルボラン", "コルボランタン"))
        assertFalse(named("偽バンド feat. コルボラン", "Fake Band", "コルボランタン"))
        assertFalse(named("偽バンド", "別のバンド"))
        assertFalse(named("偽バンド"))
        // A credit of signs alone says no one, so any store's artist is its, as before; while signs alone are no one's name.
        assertTrue(named("!!!", "★"))
        assertTrue(named("!!!", "偽バンド"))
        assertFalse(named("偽バンド", "★"))
    }

    @Test
    fun deezerNamesOnlyTheSameTimedSongInItsSearch() {
        val song = MusicMetadata("Song", "アーティスト", lengthMs = 240_000)
        val row = youTubeMusicRow("Song", "Artist • Album • 4:00", videoId = "original000")
        fun find(deezer: String, rows: List<String> = listOf(row), wanted: MusicMetadata = song, apple: Map<String, String> = emptyMap()): String? {
            namesAndTabs(songs = rows, deezer = deezer, deezerArtists = """[{"id":1,"name":"Artist"}]""", apple = apple)
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, wanted) }
        }
        fun track(title: String = "Song", artist: String = "Artist", duration: Int = 240) =
            """[{"title":"$title","artist":{"id":1,"name":"$artist"},"duration":$duration}]"""
        val found = "https://music.youtube.com/watch?v=original000"
        assertEquals(found, find(track(duration = 243)))
        assertTrue(fake.requestedUrls.any { it.toHttpUrl().host == "api.deezer.com" && it.toHttpUrl().queryParameter("q") == "Song アーティスト" })
        assertNull(find(track(duration = 244)))
        assertNull(find(track(duration = 0)))
        assertNull(find(track(title = "Other")))
        assertNull(find(track(title = "Other"), rows = listOf(youTubeMusicRow("Other", "Artist • Album • 4:00", videoId = "original000"))))
        assertNull(find(track(duration = 244), rows = listOf(youTubeMusicRow("Song", "Artist • Album • 4:04", videoId = "original000"))))
        assertNull(find(track(artist = "")))
        assertNull(find(track(), wanted = song.copy(artist = "")))
        assertNull(find(track(title = ""), rows = listOf(youTubeMusicRow("", "Artist • Album • 4:00", videoId = "original000")), wanted = song.copy(title = "")))
        assertEquals(found, find(track(), wanted = song.copy(lengthMs = null)))
        assertEquals(found, find(track(), wanted = song.copy(lengthMs = 0)))
        assertEquals(found, find(track(), wanted = song.copy(lengthMs = -1)))
        assertEquals(found, find(track(duration = 2), rows = listOf(youTubeMusicRow("Song", "Artist • Album • 0:02", videoId = "original000")), wanted = song.copy(lengthMs = 0)))
        assertNull(find(track(duration = 0), rows = listOf(youTubeMusicRow("Song", "Artist • Album • 0:00", videoId = "original000")), wanted = song.copy(lengthMs = 1_000)))
        assertEquals(found, find(track(duration = 2), rows = listOf(youTubeMusicRow("Song", "Artist • Album • 0:02", videoId = "original000")), wanted = song.copy(lengthMs = null), apple = mapOf("US" to appleSong("Song", "アーティスト", 0))))
        assertEquals(found, find(track(), rows = listOf(youTubeMusicRow("Song", "Artist • Album • 4:03", videoId = "original000"))))
        assertNull(find(track(), rows = listOf(youTubeMusicRow("Song", "Artist • Album • 4:04", videoId = "original000"))))
        assertNull(find(track(), rows = listOf(youTubeMusicRow("Song", "Artist • Album", videoId = "original000"))))
        assertNull(find(track(), rows = listOf(youTubeMusicRow("Song", "Artist • Album • 4:00"))))
        assertNull(find(track(), rows = listOf(youTubeMusicRow("Song", "Other • Album • 4:00", videoId = "original000"))))
        assertNull(find(track(), rows = listOf(youTubeMusicRow("Other", "Artist • Album • 4:00", videoId = "original000"))))
        assertEquals(found, find(track(), wanted = song.copy(lengthMs = null), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000))))

        // With no song rows and Apple's length known, no Deezer search can add a song row.
        val video = youTubeMusicRow("Song - アーティスト", "Fan • 1M views • 4:00", videoId = "fan00000000")
        namesAndTabs(videos = listOf(video), apple = mapOf("US" to appleSong("Song", "アーティスト", 240_000)))
        val answer = fake.handler
        fake.handler = { request -> if (request.url.host == "api.deezer.com") throw IOException("offline") else answer(request) }
        fake.requestedUrls.clear()
        assertEquals("https://music.youtube.com/watch?v=fan00000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().host == "api.deezer.com" })
    }

    @Test
    fun anArtistGivenInItsOwnScriptIsFoundByItsNameInLatinLetters() {
        // Korea's store credits Magnetic to 아일릿, the US store and YouTube Music to ILLIT.
        val song = MusicMetadata("Magnetic", "아일릿", lengthMs = 160_688)
        val songs = listOf(youTubeMusicRow("Magnetic", "ILLIT • SUPER REAL ME • 2:41", videoId = "magnetic000"))
        val us = appleSong("Magnetic", "Someone Else", 200_000, id = 1) + "," + appleSong("Magnetic", "ILLIT", 163_688)
        namesAndTabs(songs = songs, apple = mapOf("US" to us), elsewhere = mapOf("KR" to appleSong("Magnetic", song.artist, 163_688)))
        assertEquals("https://music.youtube.com/watch?v=magnetic000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
        // Only a song as long, give or take 3 seconds, is theirs; and an artist given in Latin letters is that one.
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = 160_687)) })
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = null)) })
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(artist = "Some Band")) })
    }

    @Test
    fun aSongTheUsStoreTranslatesIsFoundWhenItsHomeStoreNamesItAsGiven() {
        // Korea's store has 체포하겠어 by 아일릿; the US store and YouTube Music, You're Under Arrest by ILLIT.
        // As long, give or take 3 seconds.
        val song = MusicMetadata("체포하겠어", "아일릿", lengthMs = 181_912 - SAME_RECORDING_LENGTH_MS)
        val songs = listOf(youTubeMusicRow("You're Under Arrest", "ILLIT • You're Under Arrest • 3:02", videoId = "arrest00000"))
        val us = appleSong("Rush", "ILLIT", 150_000, id = 1) + "," + appleSong("You're Under Arrest", "ILLIT", 181_912, id = 42)
        namesAndTabs(songs = songs, apple = mapOf("US" to us), elsewhere = mapOf("KR" to appleSong("체포하겠어", "아일릿", 181_912, id = 42)))
        assertEquals("https://music.youtube.com/watch?v=arrest00000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.any { "/lookup" in it && "id=42" in it })
        // Under other names at home, it's another song.
        namesAndTabs(songs = songs, apple = mapOf("US" to us), elsewhere = mapOf("KR" to appleSong("Magnetic", "아일릿", 181_912, id = 42)))
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
        // Nor is one that isn't as long.
        namesAndTabs(songs = songs, apple = mapOf("US" to us), elsewhere = mapOf("KR" to appleSong("체포하겠어", "아일릿", 181_912, id = 42)))
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = 181_912 - SAME_RECORDING_LENGTH_MS - 1)) })
        // A song given in Latin letters has no home store to ask.
        fake.requestedUrls.clear()
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Arrest", "Some Band", lengthMs = 181_912)) })
        assertTrue(fake.requestedUrls.none { "/lookup" in it })
    }

    @Test
    fun theHomeStoreItsOwnSearchAnsweredIsNotAskedAgain() {
        // Korea's store is the one searched, and it names the song You're Under Arrest by ILLIT: that is its name at home,
        // not the link's, so it's another song, and Korea isn't asked for it again.
        val song = MusicMetadata("체포하겠어", "아일릿", lengthMs = 181_912)
        val songs = listOf(youTubeMusicRow("You're Under Arrest", "ILLIT • You're Under Arrest • 3:02", videoId = "arrest00000"))
        namesAndTabs(songs = songs, apple = mapOf("KR" to appleSong("You're Under Arrest", "ILLIT", 181_912, id = 42)))
        assertNull(runBlocking { matcher("KR").find(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.none { "/lookup" in it && "country=KR" in it })
    }

    @Test
    fun appleIsAskedInTheUsStoreWhenTheLocalOneOnlyNamesItInAnotherScript() {
        val song = MusicMetadata("Yoru ni Kakeru", "YOASOBI")
        namesAndTabs(
            songs = listOf(youTubeMusicRow("夜に駆ける", "YOASOBI • THE BOOK • 4:21", videoId = "yoru0000000")),
            apple = mapOf("AR" to appleSong("夜に駆ける", "YOASOBI", id = 1), "US" to appleSong("Yoru ni kakeru", "YOASOBI", 261_000)),
            elsewhere = mapOf("JP" to appleSong("夜に駆ける", "YOASOBI", 261_000))
        )
        assertEquals("https://music.youtube.com/watch?v=yoru0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        // Only the song it found is looked up elsewhere, not the other one.
        assertTrue(fake.requestedUrls.filter { "/lookup" in it }.all { it.toHttpUrl().queryParameter("id") == "7" })
        // From the US, it's asked once.
        fake.requestedUrls.clear()
        assertEquals("https://music.youtube.com/watch?v=yoru0000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
        assertEquals(1, fake.requestedUrls.count { "/search" in it && "itunes" in it })
        // Apple's one with a tag counts, but not another version of it.
        namesAndTabs(
            songs = listOf(youTubeMusicRow("夜に駆ける", "YOASOBI • THE BOOK • 4:21", videoId = "yoru0000000")),
            apple = mapOf("US" to appleSong("Yoru ni Kakeru (Live)", "YOASOBI", 261_000) + "," + appleSong("Yoru ni Kakeru (2020 Edition)", "YOASOBI", 261_000)),
            elsewhere = mapOf("JP" to appleSong("夜に駆ける", "YOASOBI", 261_000))
        )
        assertEquals("https://music.youtube.com/watch?v=yoru0000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
        namesAndTabs(
            songs = listOf(youTubeMusicRow("夜に駆ける", "YOASOBI • THE BOOK • 4:21", videoId = "yoru0000000")),
            apple = mapOf("US" to appleSong("Yoru ni Kakeru (Live)", "YOASOBI", 261_000)),
            elsewhere = mapOf("JP" to appleSong("夜に駆ける", "YOASOBI", 261_000))
        )
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun applesUsSearchRunsAfterAMissingOrFailedRegionalSearch() {
        val song = MusicMetadata("Paper Lantern Sky", "The Fixture Owls")
        for (regional in listOf("missing", "timeout", "bad JSON", "server error", "match")) {
            namesAndTabs(
                songs = listOf(youTubeMusicRow("灯りの空", "The Fixture Owls • Lanterns • 3:04", videoId = "fixture0000")),
                apple = mapOf("US" to appleSong(song.title, song.artist, 184_000)),
                elsewhere = mapOf("JP" to appleSong("灯りの空", song.artist, 184_000))
            )
            val otherwise = fake.handler
            fake.handler = { request ->
                if (request.url.host == "itunes.apple.com" && request.url.encodedPath == "/search" && request.url.queryParameter("country") == "AR") {
                    when (regional) {
                        "timeout" -> throw java.net.SocketTimeoutException("Invented regional timeout")
                        "bad JSON" -> FakeSpotify.html(request, "not JSON")
                        "server error" -> FakeSpotify.html(request, """{"results":[${appleSong(song.title, song.artist, 184_000)}]}""", code = 503)
                        "match" -> FakeSpotify.html(request, """{"results":[${appleSong(song.title, song.artist, 184_000)}]}""")
                        else -> otherwise(request)
                    }
                } else otherwise(request)
            }
            fake.requestedUrls.clear()
            assertEquals(regional, "https://music.youtube.com/watch?v=fixture0000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
            val stores = fake.requestedUrls.map { it.toHttpUrl() }.filter { it.host == "itunes.apple.com" && it.encodedPath == "/search" }
                .map { it.queryParameter("country") }
            assertEquals(regional, if (regional == "match") listOf("AR") else listOf("AR", "US"), stores)
        }
    }

    @Test
    fun aThirdPartyVideoNeedsKnownMatchingLengths() {
        val song = MusicMetadata("A Cruel Angel's Thesis", "高橋洋子")
        // Recorded search row for the piano upload, with a fake channel and video ID.
        val title = "高橋洋子「残酷な天使のテーゼ」/ A  Cruel Angel’s Thesis"
        fun find(details: String, apple: Map<String, String>): String? {
            namesAndTabs(videos = listOf(youTubeMusicRow(title, details, videoId = "piano000000")), apple = apple)
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) }
        }
        val known = mapOf("AR" to appleSong("A Cruel Angel's Thesis", "高橋洋子", 239_000))
        assertNull(find("Fan • 1.4K views • 3:59", emptyMap()))
        assertNull(find("Fan • 1.4K views", known))
        assertNull(find("Fan • 1.4K views • 4:30", known))
        assertEquals("https://music.youtube.com/watch?v=piano000000", find("Fan • 1.4K views • 3:59", known))
    }

    @Test
    fun aPianoUploadWithAnUnconfirmedTitleWaitsForJapansLookup() {
        val song = MusicMetadata("A Cruel Angel's Thesis", "高橋洋子")
        val piano = youTubeMusicRow(
            "高橋洋子「残酷な天使のテーゼ」/ A  Cruel Angel’s Thesis", "Fan • 1.4K views • 3:59", videoId = "piano000000"
        )
        namesAndTabs(videos = listOf(piano), apple = mapOf("AR" to appleSong(song.title, song.artist, 239_000)), failing = setOf("JP"))
        var clock = 0L
        val finder = ExactMatcher(fake.client(), "AR", missingForMs = 60 * 60_000L, now = { clock })
        assertEquals(ExactMatcher.Match.Failed, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        clock += ExactMatcher.UNSURE_FOR_MS
        assertEquals(ExactMatcher.Match.Failed, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        val withPicker = ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> error("The unconfirmed upload should not reach the picker") })
        assertEquals(ExactMatcher.Match.Failed, runBlocking { withPicker.lookFor(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun anUnconfirmedLatinTitleWaitsForTheUsLookup() {
        val song = MusicMetadata("終わらない歌", "ザ・ブルーハーツ")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fan = youTubeMusicRow(
            "ザ・ブルーハーツ - 終わらない歌 (Owaranai Uta)", "Fan • 1K views • 3:04", videoId = "fan00000000"
        )
        namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("US"))
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("JP"))
        assertEquals("https://music.youtube.com/watch?v=fan00000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
    }

    // As Apple names Lemon (Music Box), track 1501298975 in MatcherRealAnswersTest's Lemon: every store in Latin letters but
    // Japan's, and YouTube Music only as Japan's does. With Japan's lookup failing, a fan's video is all there is to open. It
    // needs another lookup. Once Japan answers, its name finds the song.
    @Test
    fun aSavedOutageUploadIsTriedAgainWhenAStoreThatNamesItRecovers() {
        val song = MusicMetadata("Lemon (Music Box)", "Orgel Sound J-Pop", lengthMs = 223_760)
        val latin = appleSong("Lemon (Music Box)", "Orgel Sound J-Pop", 223_760, id = 1501298975)
        val japanese = appleSong("Lemon ~ドラマ「アンナチュラル」主題歌~ (オルゴール)", "オルゴールサウンド J-POP", 223_760, id = 1501298975)
        val elsewhere = listOf("JP", "KR", "TW", "HK", "CN").associateWith { if (it == "JP") japanese else latin }
        val songs = listOf(youTubeMusicRow("Lemon ~ドラマ「アンナチュラル」主題歌~ (オルゴール)", "オルゴールサウンド J-POP • オルゴール作品集 米津玄師 • 3:44", videoId = "musicbox000"))
        val videos = listOf(youTubeMusicRow("Orgel Sound J-Pop - Lemon (Music Box)", "Fan • 1K views • 3:44", videoId = "fan00000000"))
        val file = kotlin.io.path.createTempDirectory("lookups").toFile().resolve("lookups.json")
        var clock = 0L
        val matcher = ExactMatcher(
            fake.client(), "US", Dispatchers.Unconfined, LookupCache(file, Dispatchers.Unconfined), missingForMs = 60 * 60_000L, now = { clock }
        )
        namesAndTabs(songs = songs, videos = videos, apple = mapOf("US" to latin), elsewhere = elsewhere, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), runBlocking { matcher.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        // Asked again at once, as a card does, it's held, and nothing's asked.
        fake.requestedUrls.clear()
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), runBlocking { matcher.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        assertEquals(emptyList<String>(), fake.requestedUrls)
        namesAndTabs(songs = songs, videos = videos, apple = mapOf("US" to latin), elsewhere = elsewhere)
        clock += ExactMatcher.UNSURE_FOR_MS
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=musicbox000"), runBlocking { matcher.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        // That one's kept.
        clock += ExactMatcher.UNSURE_FOR_MS
        namesAndTabs(songs = songs, videos = videos, apple = mapOf("US" to latin), elsewhere = elsewhere, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=musicbox000"), runBlocking { matcher.lookFor(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aSongOnlyPutUpByOthersIsFoundAsTheUploadThatPlaysIt() {
        val song = MusicMetadata("Owaranai Uta", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong("Owaranai Uta", "THE BLUE HEARTS", 184_000))
        val japanese = mapOf("JP" to appleSong("終わらない歌", "THE BLUE HEARTS", 184_000))
        fun finds(vararg videos: String, deezer: String = "[]", names: Map<String, String> = apple): String? {
            namesAndTabs(videos = videos.toList(), apple = names, elsewhere = japanese, deezer = deezer)
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) }
        }
        val lyrics = youTubeMusicRow("The Blue Hearts - Owaranai Uta - (終わらない歌 An Endless Song) with lyrics", "Fan • 195K views • 3:04", videoId = "lyrics00000")
        // Covers, karaoke and live takes are passed over, in any script, for the upload that plays the song.
        assertEquals(
            "https://music.youtube.com/watch?v=lyrics00000",
            finds(
                youTubeMusicRow("【カラオケ】終わらない歌/THE BLUE HEARTS", "Karaoke Ch • 39K views • 3:04", videoId = "karaoke0000"),
                youTubeMusicRow("THE BLUE HEARTS - Owaranai Uta (Cover)", "Someone • 1K views • 3:04", videoId = "cover000000"),
                youTubeMusicRow("THE BLUE HEARTS Owaranai Uta Live 1987", "Fan • 30K views • 3:04", videoId = "live0000000"),
                youTubeMusicRow("Owaranai Uta - Kukki", "Kukki • 1K views • 3:04", videoId = "kukki000000"),
                lyrics
            )
        )
        // In Japanese only, with the artist, "Sub Español" and the year.
        assertEquals(
            "https://music.youtube.com/watch?v=japan000000",
            finds(youTubeMusicRow("THE BLUE HEARTS - 終わらない歌 1987 // Sub Español", "Fan • 1K views • 3:02", videoId = "japan000000"))
        )
        // Someone else's of another length is another recording; the artist's own may be a longer video.
        assertNull(finds(youTubeMusicRow("The Blue Hearts - Owaranai Uta", "Fan • 1K views • 4:30", videoId = "long0000000")))
        assertEquals("https://music.youtube.com/watch?v=own00000000", finds(youTubeMusicRow("終わらない歌 (Official Video)", "THE BLUE HEARTS Official • 1M views • 4:30", videoId = "own00000000")))
        // What's in brackets may be in brackets of its own.
        assertEquals("https://music.youtube.com/watch?v=nested00000", finds(youTubeMusicRow("The Blue Hearts - Owaranai Uta (An Endless Song (1987))", "Fan • 1K views • 3:04", videoId = "nested00000")))
        assertEquals("https://music.youtube.com/watch?v=unclosed000", finds(youTubeMusicRow("The Blue Hearts - Owaranai Uta (An Endless Song (1987)", "Fan • 1K views • 3:04", videoId = "unclosed000")))
        // Not naming the artist, or saying more than the song outside brackets, is no match.
        assertNull(finds(youTubeMusicRow("Owaranai Uta with lyrics", "Fan • 1K views • 3:04", videoId = "noartist000")))
        assertNull(finds(youTubeMusicRow("THE BLUE HEARTS - Owaranai Uta Guitar Lesson Part 2", "Fan • 1K views • 3:04", videoId = "lesson00000")))
        // Not known to Apple, Deezer says how long it is; unknown anywhere, another channel's video isn't taken.
        assertNull(finds(youTubeMusicRow("The Blue Hearts - Owaranai Uta", "Fan • 1K views • 4:30", videoId = "long0000000"), deezer = """[{"title":"Owaranai Uta","artist":{"name":"THE BLUE HEARTS"},"duration":184}]""", names = emptyMap()))
        assertNull(finds(youTubeMusicRow("The Blue Hearts - Owaranai Uta", "Fan • 1K views • 4:30", videoId = "long0000000"), names = emptyMap()))
        // Apple without its length leaves it to Deezer; an hour-long video is far from it too.
        assertEquals("https://music.youtube.com/watch?v=lyrics00000", finds(lyrics, deezer = """[{"title":"Owaranai Uta","artist":{"name":"THE BLUE HEARTS"},"duration":184}]""", names = mapOf("AR" to """{"trackId":7,"trackName":"Owaranai Uta","artistName":"THE BLUE HEARTS"}""")))
        assertNull(finds(youTubeMusicRow("The Blue Hearts - Owaranai Uta", "Fan • 1K views • 1:03:04", videoId = "hour0000000")))
        // A failed lookup in one store doesn't lose the others' names.
        namesAndTabs(songs = listOf(youTubeMusicRow("終わらない歌", "THE BLUE HEARTS • THE BLUE HEARTS • 3:04", videoId = "song0000000")), apple = apple, elsewhere = japanese, failing = setOf("KR"))
        assertEquals("https://music.youtube.com/watch?v=song0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        // Nor does it keep someone else's video from being taken, as Korea's store names no Japanese song as YouTube Music would.
        val fans = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "japan000000")
        namesAndTabs(videos = listOf(fans), apple = apple, elsewhere = japanese, failing = setOf("KR"))
        assertEquals("https://music.youtube.com/watch?v=japan000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        // Nor does a failed search where another store found the song, or the user's country having no store, as Iran.
        namesAndTabs(videos = listOf(fans), apple = mapOf("US" to appleSong("Owaranai Uta", "THE BLUE HEARTS", 184_000)), elsewhere = japanese, failing = setOf("AR"))
        assertEquals("https://music.youtube.com/watch?v=japan000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        namesAndTabs(videos = listOf(fans), apple = mapOf("US" to appleSong("Owaranai Uta", "THE BLUE HEARTS", 184_000)), elsewhere = japanese, noStore = setOf("IR"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=japan000000"), runBlocking { matcher("IR").lookFor(MusicService.YOUTUBE_MUSIC, song) })
        // Even where no other store has the song, as Iran's having none is an answer: Deezer's length proves the upload.
        val deezer = """[{"title":"Owaranai Uta","artist":{"name":"THE BLUE HEARTS"},"duration":184}]"""
        namesAndTabs(videos = listOf(lyrics), deezer = deezer, noStore = setOf("IR"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=lyrics00000"), runBlocking { matcher("IR").lookFor(MusicService.YOUTUBE_MUSIC, song) })
        // But a store that's busy is no answer: it may have named the artist's own row.
        namesAndTabs(videos = listOf(lyrics), deezer = deezer, busy = setOf("AR", "US"))
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        // Nor does the US store failing, as Argentina's found the song in Latin letters, so it isn't asked. Where a store
        // found it in another script, the US store's failing does matter: MatcherRealAnswersTest, for Lemon.
        namesAndTabs(videos = listOf(fans), apple = apple, elsewhere = japanese, failing = setOf("US"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=japan000000"), runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        // Nor while every store's search failed, any of which could have found it.
        namesAndTabs(videos = listOf(fans), failing = setOf("AR", "US"))
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        // The artist's own still is.
        namesAndTabs(
            videos = listOf(youTubeMusicRow("終わらない歌", "THE BLUE HEARTS • 1M views • 3:04", videoId = "own00000000")),
            apple = apple, elsewhere = mapOf("TW" to japanese.getValue("JP")), failing = setOf("JP")
        )
        assertEquals("https://music.youtube.com/watch?v=own00000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aFansUploadOpensWhileANameLookupFailsWhenNoSongRowCanMatch() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fans = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val anotherFan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌 Lyrics", "Another Fan • 1K views • 3:04", videoId = "lyrics00000")
        val expected = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false)
        for (store in listOf("JP", "US")) {
            namesAndTabs(videos = listOf(fans, anotherFan), apple = apple, failing = setOf(store))
            assertEquals(store, expected, runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        }
        val tooLong = youTubeMusicRow("Owaranai Uta", "THE BLUE HEARTS • Album • 3:13", videoId = "long0000000")
        val noId = youTubeMusicRow("Owaranai Uta", "THE BLUE HEARTS • Album • 3:04")
        namesAndTabs(songs = listOf(tooLong, noId), videos = listOf(fans), apple = apple, failing = setOf("US"))
        assertEquals(expected, runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun anUnrelatedPlainVideoHoldsAFanUploadOnlyOnce() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val unrelated = youTubeMusicRow("Another Song", "Random Person • 1K views • 3:04", videoId = "other000000")
        val expected = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false)
        var clock = 0L
        val finder = ExactMatcher(fake.client(), "AR", now = { clock })
        namesAndTabs(videos = listOf(unrelated, fan), apple = apple, failing = setOf("US"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })

        fake.requestedUrls.clear()
        clock += ExactMatcher.UNSURE_FOR_MS
        assertEquals(expected, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.any { "itunes.apple.com/lookup?id=7&country=US" in it })
    }

    @Test
    fun aCompetingVideoCanBeCloseOrHaveAKnownName() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val upload = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false)
        fun look(title: String, channel: String, length: String? = null, store: String = "US"): ExactMatcher.Match {
            val details = "$channel • 1K views" + length?.let { " • $it" }.orEmpty()
            val video = youTubeMusicRow(title, details, videoId = "other000000")
            namesAndTabs(videos = listOf(video, fan), apple = apple, failing = setOf(store))
            return runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) }
        }

        for ((title, channel) in listOf(song.title to "Blue Hearts Japan", "Owaranai Uta" to song.artist)) {
            assertEquals("$title by $channel at 4:30", ExactMatcher.Match.WaitingForNames, look(title, channel, "4:30"))
            assertEquals("$title by $channel without a length", ExactMatcher.Match.WaitingForNames, look(title, channel))
        }
        assertEquals(ExactMatcher.Match.WaitingForNames, look("An Endless Song", "Buru Hatsu - Topic", "3:12"))
        assertEquals(upload, look("An Endless Song", "Buru Hatsu - Topic", "3:13"))
        assertEquals(upload, look("An Endless Song", "Buru Hatsu - Topic"))
        assertEquals(ExactMatcher.Match.WaitingForNames, look(song.title, "Buru Hatsu - Topic", "4:30"))
        assertEquals(ExactMatcher.Match.WaitingForNames, look("別の歌", "別の人", "3:04", store = "JP"))
    }

    @Test
    fun aFansUploadWaitsWhenAnotherNameCouldProveASongRow() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fans = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        // A row with a matching or unknown length can take the upload's place when its store answers.
        for (details in listOf("THE BLUE HEARTS • Album • 3:12", "THE BLUE HEARTS • Album")) {
            val row = youTubeMusicRow("Owaranai Uta", details, videoId = "song0000000")
            namesAndTabs(songs = listOf(row), videos = listOf(fans), apple = apple, failing = setOf("US"))
            assertEquals(details, ExactMatcher.Match.WaitingForNames, runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) })
            namesAndTabs(
                songs = listOf(row), videos = listOf(fans), apple = apple,
                elsewhere = mapOf("US" to appleSong("Owaranai Uta", song.artist, 184_000))
            )
            assertEquals("https://music.youtube.com/watch?v=song0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        }
    }

    @Test
    fun aFansUploadWaitsWhenAnotherNameCouldProveTheArtistsVideo() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val japanese = mapOf("JP" to appleSong(song.title, "ザ・ブルーハーツ", 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1M views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        var clock = 0L
        val finder = ExactMatcher(fake.client(), "AR", missingForMs = 60 * 60_000L, now = { clock })
        namesAndTabs(videos = listOf(own, fan), apple = apple, elsewhere = japanese, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })

        fake.requestedUrls.clear()
        namesAndTabs(videos = listOf(own, fan), apple = apple, elsewhere = japanese)
        clock = ExactMatcher.UNSURE_FOR_MS - 1
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.isEmpty())
        clock++
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=own00000000"), runBlocking {
            finder.lookFor(MusicService.YOUTUBE_MUSIC, song)
        })

        val unplayable = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1M views • 3:04")
        val cover = youTubeMusicRow("${song.title} (Cover)", "ザ・ブルーハーツ - Topic • 1M views • 3:04", videoId = "cover000000")
        val other = youTubeMusicRow(song.title, "더 블루 하츠 - Topic • 1M views • 3:04", videoId = "other000000")
        namesAndTabs(videos = listOf(unplayable, cover, other, fan), apple = apple, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), runBlocking {
            matcher().lookFor(MusicService.YOUTUBE_MUSIC, song)
        })
    }

    @Test
    fun aCloseVideoCanNeedBothUsNames() {
        val song = MusicMetadata("馬と鹿", "米津玄師")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val us = mapOf("US" to appleSong("Uma to Shika", "Kenshi Yonezu", 184_000))
        val own = youTubeMusicRow("Uma to Shika", "Kenshi Yonezu • 1M views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("米津玄師 - 馬と鹿", "Fan • 1K views • 3:04", videoId = "fan00000000")
        var clock = 0L
        val finder = ExactMatcher(fake.client(), "AR", missingForMs = 60 * 60_000L, now = { clock })
        namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = us, failing = setOf("US"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })

        // Different titles need a duration even when Apple knows both names.
        val untimed = youTubeMusicRow("Uma to Shika", "Kenshi Yonezu • 1M views", videoId = "own00000000")
        clock = 0L
        val retry = ExactMatcher(fake.client(), "AR", now = { clock })
        namesAndTabs(videos = listOf(fan, untimed), apple = apple, elsewhere = us, failing = setOf("US"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), runBlocking {
            retry.lookFor(MusicService.YOUTUBE_MUSIC, song)
        })
        namesAndTabs(videos = listOf(fan, untimed), apple = apple, elsewhere = us)
        clock += ExactMatcher.UNSURE_FOR_MS
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000"), runBlocking {
            retry.lookFor(MusicService.YOUTUBE_MUSIC, song)
        })
        namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = us)
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000"), runBlocking {
            matcher().lookFor(MusicService.YOUTUBE_MUSIC, song)
        })
        clock += ExactMatcher.UNSURE_FOR_MS
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=own00000000"), runBlocking {
            finder.lookFor(MusicService.YOUTUBE_MUSIC, song)
        })
        namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = us, failing = setOf("US"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aLongArtistVideoCanNeedJapansName() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ • 1M views • 4:30", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        namesAndTabs(videos = listOf(fan, own), apple = apple, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) })

        val unrelated = youTubeMusicRow("別のうた", "ザ・ブルーハーツ • 1M views • 4:30", videoId = "other000000")
        namesAndTabs(videos = listOf(fan, unrelated), apple = apple, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), runBlocking {
            matcher().lookFor(MusicService.YOUTUBE_MUSIC, song)
        })
    }

    @Test
    fun anUnrelatedTopicVideoHoldsAFanUploadOnlyOnce() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val other = youTubeMusicRow("Another Song", "Random Person - Topic • 1K views • 3:04", videoId = "other000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val upload = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false)
        val finder = ExactMatcher(fake.client(), "AR", missingForMs = 60 * 60_000L)
        namesAndTabs(videos = listOf(other, fan), apple = apple, failing = setOf("US"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        fake.requestedUrls.clear()
        ShadowSystemClock.advanceBy(Duration.ofMillis(ExactMatcher.UNSURE_FOR_MS - 1))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.isEmpty())
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        assertEquals(upload, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        ShadowSystemClock.advanceBy(Duration.ofMillis(ExactMatcher.UNSURE_FOR_MS))
        assertEquals(upload, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun restartingDuringAnOutageDoesNotStartAnotherHold() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1K views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("restart-hold").toFile().resolve("lookups.json")
        var clock = 0L
        fun restart() = ExactMatcher(
            fake.client(), "AR", Dispatchers.Unconfined, LookupCache(file, Dispatchers.Unconfined),
            now = { clock }, wallNow = { clock }
        )
        namesAndTabs(videos = listOf(fan, own), apple = apple, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { restart().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        clock += ExactMatcher.UNSURE_FOR_MS - 1
        fake.requestedUrls.clear()
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { restart().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.isEmpty())

        clock++
        val upload = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false)
        assertEquals(upload, runBlocking { restart().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        val otherFan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Another Fan • 1K views • 3:04", videoId = "other000000")
        namesAndTabs(videos = listOf(otherFan, own), apple = apple, failing = setOf("JP"))
        clock = 60 * 60_000L + 1
        fake.requestedUrls.clear()
        assertEquals(upload, runBlocking { restart().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.any { "country=JP" in it })
    }

    @Test
    fun aFailedYouTubeLookupKeepsTheSavedProvisionalAnswer() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("failed-provisional").toFile().resolve("lookups.json")
        fun cache() = LookupCache(file, Dispatchers.Unconfined)
        fun restart() = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, cache(), now = { 4_000 }, wallNow = { 4_000 })
        val video = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false)
        val provisional = ExactMatcher.Lookup(video, ExactMatcher.Retry())
        namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("JP"))
        assertEquals(provisional, runBlocking { restart().lookup(MusicService.YOUTUBE_MUSIC, song) })
        val saved = runBlocking { cache().entries() }

        fake.handler = { request -> FakeSpotify.html(request, "{}", code = 503) }
        // Recent still has a hold. The cache has the upload, so there is no wait.
        val retried = runBlocking { restart().lookup(MusicService.YOUTUBE_MUSIC, song, ExactMatcher.Retry(4_000)) }
        assertEquals(provisional, retried)
        assertEquals(false, (retried.match as ExactMatcher.Match.Found).lasting)
        assertEquals(saved, runBlocking { cache().entries() })
    }

    @Test
    fun aHoldFromRecentDoesNotNeedADiskWriteWhenItsClockIsRight() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val file = kotlin.io.path.createTempDirectory("recent-hold").toFile().resolve("lookups.json")
        val cache = LookupCache(file, Dispatchers.Unconfined)
        val finder = ExactMatcher(fake.client(), "AR", cache = cache, now = { 5_000 }, wallNow = { 105_000 })
        val retry = ExactMatcher.Retry(100_000)

        assertEquals(ExactMatcher.Lookup(ExactMatcher.Match.WaitingForNames, retry), finder.lookup(MusicService.YOUTUBE_MUSIC, song, retry))
        assertTrue(fake.requestedUrls.isEmpty())
        assertTrue(cache.entries().isEmpty())
    }

    @Test
    fun restartingAfterTheClockMovesBackKeepsTheSavedHold() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1K views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("restart-clock").toFile().resolve("lookups.json")
        var elapsed = 4_000L
        var wall = 100_000L
        fun restart() = ExactMatcher(
            fake.client(), "AR", Dispatchers.Unconfined, LookupCache(file, Dispatchers.Unconfined),
            now = { elapsed }, wallNow = { wall }
        )
        namesAndTabs(videos = listOf(fan, own), apple = apple, failing = setOf("JP"))
        val pending = ExactMatcher.Lookup(ExactMatcher.Match.WaitingForNames, ExactMatcher.Retry(wall))
        assertEquals(pending, runBlocking { restart().lookup(MusicService.YOUTUBE_MUSIC, song) })

        elapsed += 10_000
        wall -= 60_000
        fake.requestedUrls.clear()
        val corrected = pending.copy(retry = ExactMatcher.Retry(wall))
        assertEquals(corrected, runBlocking { restart().lookup(MusicService.YOUTUBE_MUSIC, song, pending.retry) })
        repeat(2) {
            elapsed += 10_000
            wall += 10_000
            assertEquals(corrected, runBlocking { restart().lookup(MusicService.YOUTUBE_MUSIC, song, pending.retry) })
        }
        assertTrue(fake.requestedUrls.isEmpty())

        elapsed += 10_000
        wall += 10_000
        val upload = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false)
        assertEquals(ExactMatcher.Lookup(upload, corrected.retry), runBlocking {
            restart().lookup(MusicService.YOUTUBE_MUSIC, song, pending.retry)
        })
    }

    @Test
    fun restartingAfterAFanUploadStillLetsTheArtistVideoReplaceIt() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val japan = mapOf("JP" to appleSong(song.title, "ザ・ブルーハーツ", 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1K views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("restart-fan").toFile().resolve("lookups.json")
        var clock = 4_000L
        fun restart() = ExactMatcher(
            fake.client(), "AR", Dispatchers.Unconfined, LookupCache(file, Dispatchers.Unconfined),
            now = { clock }, wallNow = { clock }
        )
        val first = restart()
        namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = japan, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { first.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        clock += ExactMatcher.UNSURE_FOR_MS
        val fanUrl = "https://music.youtube.com/watch?v=fan00000000"
        val stale = runBlocking { first.lookup(MusicService.YOUTUBE_MUSIC, song) }
        assertEquals(ExactMatcher.Match.Found(fanUrl, lasting = false), stale.match)
        namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = japan)
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=own00000000"), runBlocking {
            restart().lookFor(MusicService.YOUTUBE_MUSIC, song)
        })
        namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = japan, failing = setOf("JP"))
        fake.requestedUrls.clear()
        val ownUrl = "https://music.youtube.com/watch?v=own00000000"
        assertEquals(ExactMatcher.Lookup(ExactMatcher.Match.Found(ownUrl)), runBlocking {
            restart().lookup(MusicService.YOUTUBE_MUSIC, song, stale.retry, fanUrl)
        })
        assertEquals(ownUrl, runBlocking { restart().find(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun aLateOutageAnswerKeepsTheConfirmedVideo() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val japan = mapOf("JP" to appleSong(song.title, "ザ・ブルーハーツ", 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1K views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("late-outage").toFile().resolve("lookups.json")
        val cache = LookupCache(file, Dispatchers.Unconfined)
        val finder = ExactMatcher(fake.client(), "AR", cache = cache, timeoutMs = 30_000)
        val fanUrl = "https://music.youtube.com/watch?v=fan00000000"
        namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("JP"))
        val provisional = ExactMatcher.Lookup(ExactMatcher.Match.Found(fanUrl, lasting = false), ExactMatcher.Retry())
        assertEquals(provisional, finder.lookup(MusicService.YOUTUBE_MUSIC, song))

        val started = CompletableDeferred<Unit>()
        val mayAnswer = CountDownLatch(1)
        val outage = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("country") == "JP") {
                started.complete(Unit)
                check(mayAnswer.await(30, SECONDS)) { "The late lookup never got its answer" }
            }
            outage(request)
        }
        // Recent still has an earlier hold, so saving the late answer would change the provisional entry.
        val late = async { finder.lookup(MusicService.YOUTUBE_MUSIC, song, ExactMatcher.Retry(4_000), fanUrl) }
        val ownUrl = "https://music.youtube.com/watch?v=own00000000"
        val confirmed = ExactMatcher.Lookup(ExactMatcher.Match.Found(ownUrl))
        try {
            withTimeout(10_000) { started.await() }
            namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = japan)
            assertEquals(confirmed, finder.lookup(MusicService.YOUTUBE_MUSIC, song))
            assertEquals(ownUrl, cache.entries().single().second)
        } finally {
            mayAnswer.countDown()
        }

        val result = late.await()
        assertEquals(ownUrl, cache.entries().single().second)
        assertEquals(confirmed, result)
        assertEquals(true, (result.match as ExactMatcher.Match.Found).lasting)
    }

    @Test
    fun lateHoldAndFailureKeepTheProvisionalVideoSavedMeanwhile() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1K views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("late-hold").toFile().resolve("lookups.json")
        val cache = LookupCache(file, Dispatchers.Unconfined)
        val finder = ExactMatcher(fake.client(), "AR", cache = cache, timeoutMs = 30_000)
        val storeStarted = CompletableDeferred<Unit>()
        val videosStarted = CompletableDeferred<Unit>()
        val failureStarted = CompletableDeferred<Unit>()
        val mayAnswer = CountDownLatch(1)
        namesAndTabs(videos = listOf(fan, own), apple = apple, failing = setOf("JP"))
        val outage = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("country") == "JP") {
                storeStarted.complete(Unit)
                check(mayAnswer.await(30, SECONDS))
            }
            if (FakeSpotify.bodyOf(request).contains(VIDEOS_TAB)) videosStarted.complete(Unit)
            outage(request)
        }
        val hold = async { finder.lookup(MusicService.YOUTUBE_MUSIC, song) }
        val provisional = ExactMatcher.Lookup(
            ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), ExactMatcher.Retry()
        )
        val (failure, saved) = try {
            withTimeout(10_000) {
                storeStarted.await()
                videosStarted.await()
            }
            fake.handler = { request ->
                if (request.url.host == "music.youtube.com") {
                    failureStarted.complete(Unit)
                    check(mayAnswer.await(30, SECONDS))
                    FakeSpotify.html(request, "{}", code = 503)
                } else {
                    outage(request)
                }
            }
            val failed = async { finder.lookup(MusicService.YOUTUBE_MUSIC, song) }
            withTimeout(10_000) { failureStarted.await() }

            namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("JP"))
            assertEquals(provisional, finder.lookup(MusicService.YOUTUBE_MUSIC, song))
            failed to cache.entries()
        } finally {
            mayAnswer.countDown()
        }

        assertEquals(provisional, hold.await())
        assertEquals(provisional, failure.await())
        assertEquals(saved, cache.entries())
    }

    @Test
    fun overlappingLookupsShareTheHoldSavedMeanwhile() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1K views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("shared-hold").toFile().resolve("lookups.json")
        val cache = LookupCache(file, Dispatchers.Unconfined)
        val finder = ExactMatcher(fake.client(), "AR", cache = cache, timeoutMs = 30_000, now = { 4_000 }, wallNow = { 100_000 })
        val firstStoreRequest = AtomicBoolean(true)
        val started = CompletableDeferred<Unit>()
        val mayAnswer = CountDownLatch(1)
        namesAndTabs(videos = listOf(fan, own), apple = apple, failing = setOf("JP"))
        val outage = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.queryParameter("country") == "JP" && firstStoreRequest.getAndSet(false)) {
                started.complete(Unit)
                check(mayAnswer.await(30, SECONDS))
            }
            outage(request)
        }
        val late = async { finder.lookup(MusicService.YOUTUBE_MUSIC, song) }
        val pending = ExactMatcher.Lookup(ExactMatcher.Match.WaitingForNames, ExactMatcher.Retry(100_000))
        val saved = try {
            withTimeout(10_000) { started.await() }
            assertEquals(pending, finder.lookup(MusicService.YOUTUBE_MUSIC, song))
            cache.entries()
        } finally {
            mayAnswer.countDown()
        }
        assertEquals(pending, late.await())
        assertEquals(saved, cache.entries())
    }

    @Test
    fun aLateFailureReturnsTheHoldSavedMeanwhile() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1K views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("late-failed-hold").toFile().resolve("lookups.json")
        val cache = LookupCache(file, Dispatchers.Unconfined)
        val finder = ExactMatcher(fake.client(), "AR", cache = cache, timeoutMs = 30_000, now = { 4_000 }, wallNow = { 100_000 })
        val started = CompletableDeferred<Unit>()
        val mayAnswer = CountDownLatch(1)
        fake.handler = { request ->
            started.complete(Unit)
            check(mayAnswer.await(30, SECONDS))
            FakeSpotify.html(request, "{}", code = 503)
        }
        val late = async { finder.lookup(MusicService.YOUTUBE_MUSIC, song) }
        val pending = ExactMatcher.Lookup(ExactMatcher.Match.WaitingForNames, ExactMatcher.Retry(100_000))
        val saved = try {
            withTimeout(10_000) { started.await() }
            namesAndTabs(videos = listOf(fan, own), apple = apple, failing = setOf("JP"))
            assertEquals(pending, finder.lookup(MusicService.YOUTUBE_MUSIC, song))
            cache.entries()
        } finally {
            mayAnswer.countDown()
        }
        assertEquals(pending, late.await())
        assertEquals(saved, cache.entries())
    }

    @Test
    fun aSecondLookupWaitsForTheSavedRetryToReachDisk() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("retry-flush").toFile().resolve("lookups.json")
        val disk = PausedCacheDisk()
        val cache = LookupCache(file, disk)
        cache.entries()
        val finder = ExactMatcher(fake.client(), "AR", cache = cache, missingForMs = 60_000, now = { 4_000 })
        namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("JP"))
        val expected = ExactMatcher.Lookup(
            ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), ExactMatcher.Retry()
        )
        disk.pause()
        val first = async(Dispatchers.Default) { finder.lookup(MusicService.YOUTUBE_MUSIC, song) }
        val second = try {
            disk.awaitWrite()
            fake.requestedUrls.clear()
            val retry = async(start = CoroutineStart.UNDISPATCHED) {
                finder.lookup(MusicService.YOUTUBE_MUSIC, song).also {
                    assertEquals(cache.entries(), LookupCache(file, Dispatchers.Unconfined).entries())
                }
            }
            assertTrue("The second lookup waits for the pending write", !retry.isCompleted)
            assertTrue("The provisional upload is still only in memory", !file.exists())
            retry
        } finally {
            disk.resume()
        }
        assertEquals(expected, second.await())
        assertEquals(expected, first.await())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anUpgradeWritesOverTheProvisionalAnswerBeforeReturning() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val japan = mapOf("JP" to appleSong(song.title, "ザ・ブルーハーツ", 184_000))
        val own = youTubeMusicRow(song.title, "ザ・ブルーハーツ - Topic • 1K views • 3:04", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("upgrade-flush").toFile().resolve("lookups.json")
        val disk = PausedCacheDisk()
        val finder = ExactMatcher(fake.client(), "AR", cache = LookupCache(file, disk))
        namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), finder.lookFor(MusicService.YOUTUBE_MUSIC, song))
        val provisional = LookupCache(file, Dispatchers.Unconfined).entries()

        namesAndTabs(videos = listOf(fan, own), apple = apple, elsewhere = japan)
        val ownUrl = "https://music.youtube.com/watch?v=own00000000"
        disk.pause()
        val confirmed = async(Dispatchers.Default) {
            finder.lookFor(MusicService.YOUTUBE_MUSIC, song).also {
                assertEquals(ownUrl, LookupCache(file, Dispatchers.Unconfined).entries().single().second)
            }
        }
        try {
            disk.awaitWrite()
            assertTrue("The upgrade waits for the confirmed link to be written", !confirmed.isCompleted)
            assertEquals(provisional, LookupCache(file, Dispatchers.Unconfined).entries())
        } finally {
            disk.resume()
        }
        assertEquals(ExactMatcher.Match.Found(ownUrl), confirmed.await())
    }

    @Test
    fun aFreshConfirmedAnswerCanReturnWhileItsCacheWriteWaits() = runBlocking {
        val song = MusicMetadata("Different Song", "Different Artist")
        val url = "https://www.deezer.com/track/1"
        val file = kotlin.io.path.createTempDirectory("fresh-answer").toFile().resolve("lookups.json")
        val disk = PausedCacheDisk()
        val cache = LookupCache(file, disk)
        cache.entries()
        val finder = ExactMatcher(fake.client(), "AR", cache = cache)
        namesAndTabs(deezer = """[{"title":"${song.title}","link":"$url","artist":{"name":"${song.artist}"}}]""")

        disk.pause()
        try {
            val found = lookUpWhileDiskWaits { finder.lookFor(MusicService.DEEZER, song) }
            assertEquals(ExactMatcher.Match.Found(url), found)
            assertEquals(url, cache.entries().single().second)
            assertTrue(!file.exists())
        } finally {
            disk.resume()
        }
    }

    @Test
    fun anotherSongCanMatchWhileAnOutageAnswerFlushes() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val other = MusicMetadata("Different Song", "Different Artist")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("slow-flush").toFile().resolve("lookups.json")
        val disk = PausedCacheDisk()
        val cache = LookupCache(file, disk)
        cache.entries()
        val finder = ExactMatcher(fake.client(), "AR", cache = cache)
        namesAndTabs(
            videos = listOf(fan), apple = apple, failing = setOf("JP"),
            deezer = """[{"title":"Different Song","link":"https://www.deezer.com/track/1","artist":{"name":"Different Artist"}}]"""
        )
        disk.pause()
        val upload = async(Dispatchers.Default) { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) }
        try {
            disk.awaitWrite()
            val known = lookUpWhileDiskWaits { finder.lookFor(MusicService.DEEZER, other) }
            assertEquals(ExactMatcher.Match.Found("https://www.deezer.com/track/1"), known)
        } finally {
            disk.resume()
        }
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), upload.await())
    }

    private suspend fun CoroutineScope.lookUpWhileDiskWaits(lookUp: suspend () -> ExactMatcher.Match): ExactMatcher.Match {
        val finished = CountDownLatch(1)
        val answer = async(Dispatchers.Default) { lookUp() }
        answer.invokeOnCompletion { finished.countDown() }
        assertTrue("The lookup should return before disk writes resume", finished.await(5, SECONDS))
        return answer.await()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private class PausedCacheDisk : CoroutineDispatcher() {
        private val disk = StandardTestDispatcher()
        private val pauseLock = Any()
        private val writing = CountDownLatch(1)
        private var paused = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(pauseLock) {
                if (paused) {
                    disk.dispatch(context, block)
                    writing.countDown()
                    return
                }
            }
            Dispatchers.Default.dispatch(context, block)
        }

        fun pause() = synchronized(pauseLock) { paused = true }

        fun awaitWrite() {
            assertTrue("The lookup should reach the paused disk", writing.await(5, SECONDS))
        }

        fun resume() {
            synchronized(pauseLock) { paused = false }
            disk.scheduler.runCurrent()
        }
    }

    @Test
    fun aHealthyMissClearsTheSavedOutageRetry() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val file = kotlin.io.path.createTempDirectory("restart-miss").toFile().resolve("lookups.json")
        fun cache() = LookupCache(file, Dispatchers.Unconfined)
        fun restart() = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, cache())
        namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("JP"))
        assertEquals("https://music.youtube.com/watch?v=fan00000000", runBlocking { restart().find(MusicService.YOUTUBE_MUSIC, song) })
        namesAndTabs(videos = emptyList(), apple = apple)
        assertEquals(ExactMatcher.Match.Missing, runBlocking { restart().lookFor(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(runBlocking { cache().entries().isEmpty() })
    }

    @Test
    fun anArtistVideoCanNeedBothNamesFromTheFailedLookup() {
        val song = MusicMetadata("Owaranai Uta", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val japanese = mapOf("JP" to appleSong("終わらない歌", "ザ・ブルーハーツ", 184_000))
        val own = youTubeMusicRow("終わらない歌", "ザ・ブルーハーツ • 1M views • 4:30", videoId = "own00000000")
        val fan = youTubeMusicRow("THE BLUE HEARTS - Owaranai Uta", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val other = youTubeMusicRow("別の歌", "ザ・ブルーハーツ • 1M views • 4:30", videoId = "other000000")
        namesAndTabs(videos = listOf(other, fan), apple = apple, elsewhere = japanese, failing = setOf("JP"))
        assertEquals("https://music.youtube.com/watch?v=fan00000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })

        val finder = ExactMatcher(fake.client(), "AR", pick = { _, _, _ -> error("Wait for the store before picking") })
        namesAndTabs(videos = listOf(own, fan), apple = apple, elsewhere = japanese, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        namesAndTabs(videos = listOf(own, fan), apple = apple, elsewhere = japanese)
        assertEquals("https://music.youtube.com/watch?v=own00000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aJapaneseSongWaitsForJapansNameEvenWhenKoreaWritesItsArtistInHangul() {
        val song = MusicMetadata("Owaranai Uta", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fans = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val own = youTubeMusicRow("終わらない歌", "ザ・ブルーハーツ • Album • 3:04", videoId = "song0000000")
        val names = mapOf(
            "TW" to appleSong("終わらない歌", song.artist, 184_000),
            "KR" to appleSong(song.title, "더 블루 하츠", 184_000),
            "JP" to appleSong("終わらない歌", "ザ・ブルーハーツ", 184_000)
        )
        var clock = 0L
        val finder = ExactMatcher(fake.client(), "AR", missingForMs = 60 * 60_000L, now = { clock })
        namesAndTabs(songs = listOf(own), videos = listOf(fans), apple = apple, elsewhere = names, failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })

        fake.requestedUrls.clear()
        namesAndTabs(songs = listOf(own), videos = listOf(fans), apple = apple, elsewhere = names)
        clock = ExactMatcher.UNSURE_FOR_MS - 1
        assertEquals(ExactMatcher.Match.WaitingForNames, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.isEmpty())
        clock++
        assertEquals("https://music.youtube.com/watch?v=song0000000", runBlocking { finder.find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aFansUploadFoundWhileANameLookupFailedIsAskedAgain() {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val fans = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val own = youTubeMusicRow("終わらない歌", "THE BLUE HEARTS • 1M views • 3:04", videoId = "own00000000")
        var clock = 0L
        val finder = ExactMatcher(fake.client(), "AR", missingForMs = 60 * 60_000L, now = { clock })
        val upload = ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false)
        namesAndTabs(videos = listOf(fans), apple = apple, failing = setOf("JP"))
        assertEquals(upload, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })

        fake.requestedUrls.clear()
        namesAndTabs(videos = listOf(fans, own), apple = apple, failing = setOf("JP"))
        clock = ExactMatcher.UNSURE_FOR_MS - 1
        assertEquals(upload, runBlocking { finder.lookFor(MusicService.YOUTUBE_MUSIC, song) })
        assertTrue(fake.requestedUrls.isEmpty())
        clock++
        assertEquals("https://music.youtube.com/watch?v=own00000000", runBlocking { finder.find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aFansUploadStillNeedsAnAnswerForItsLength() {
        val song = MusicMetadata("Owaranai Uta", "THE BLUE HEARTS")
        val fans = youTubeMusicRow("THE BLUE HEARTS - Owaranai Uta", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, lengthMs = 0))
        namesAndTabs(videos = listOf(fans), apple = apple, deezerDown = true)
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookFor(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aFailedDeezerLengthLookupDoesNotConfirmAFanUpload() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS", lengthMs = 184_000)
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 3:04", videoId = "fan00000000")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, lengthMs = 0))
        var clock = 0L
        val finder = ExactMatcher(fake.client(), "AR", now = { clock })
        namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("JP"), deezerDown = true)
        assertEquals(ExactMatcher.Match.Failed, finder.lookFor(MusicService.YOUTUBE_MUSIC, song))
        namesAndTabs(videos = listOf(fan), apple = apple, failing = setOf("JP"), deezer = """[{"title":"終わらない歌","artist":{"name":"THE BLUE HEARTS"},"duration":184}]""")
        clock += ExactMatcher.UNSURE_FOR_MS
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=fan00000000", lasting = false), finder.lookFor(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun aFailedDeezerTrackLookupDoesNotLoseAnAppleLength() = runBlocking {
        val song = MusicMetadata("Song", "Artist")
        val fan = youTubeMusicRow("Artist - Song", "Fan • 1K views • 4:00", videoId = "fan00000000")
        val row = youTubeMusicRow("Other", "Other • Album • 4:00", videoId = "other000000")
        namesAndTabs(songs = listOf(row), videos = listOf(fan), apple = mapOf("US" to appleSong("Song", "Artist", 240_000)), deezerDown = true)
        assertEquals(ExactMatcher.Match.WaitingForNames, matcher("US").lookFor(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun anAppleProvedOwnVideoDoesNotWaitForDeezerAfterAnUnrelatedFanVideo() = runBlocking {
        val song = MusicMetadata("終わらない歌", "THE BLUE HEARTS")
        val fan = youTubeMusicRow("THE BLUE HEARTS - 終わらない歌", "Fan • 1K views • 4:00", videoId = "fan00000000")
        val own = youTubeMusicRow("終わらない歌", "THE BLUE HEARTS • 1M views • 4:30", videoId = "own00000000")
        namesAndTabs(videos = listOf(fan, own), apple = mapOf("AR" to appleSong(song.title, song.artist, 240_000)), failing = setOf("JP"))
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/watch?v=own00000000", lasting = false), matcher().lookFor(MusicService.YOUTUBE_MUSIC, song))
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().host == "api.deezer.com" })
    }

    @Test
    fun aWordForAnotherVersionInTheSongsOwnNameDoesntCountAgainstIt() {
        val song = MusicMetadata("ギターと孤独と蒼い惑星", "Kessoku Band")
        // Its name elsewhere doesn't have the word, but this one does, so it counts.
        namesAndTabs(
            videos = listOf(
                youTubeMusicRow("Kessoku Band - ギターと孤独と蒼い惑星 弾いてみた", "Fan • 1K views • 3:48", videoId = "played00000"),
                youTubeMusicRow("Kessoku Band - ギターと孤独と蒼い惑星 (ライブ)", "Fan • 1K views • 3:48", videoId = "live0000000"),
                youTubeMusicRow("Kessoku Band - ギターと孤独と蒼い惑星", "Fan • 1K views • 3:48", videoId = "song0000000")
            ),
            apple = mapOf("AR" to appleSong("ギターと孤独と蒼い惑星", "Kessoku Band", 228_000)),
            elsewhere = mapOf("KR" to appleSong("Guitar, Loneliness and Blue Planet", "Kessoku Band", 228_000))
        )
        assertEquals("https://music.youtube.com/watch?v=song0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aWordForAnotherVersionInTheArtistsNameDoesntCountAgainstIt() {
        // "Mix" says a remix, but not in Little Mix's own video.
        val song = MusicMetadata("Shout Out to My Ex", "Little Mix")
        namesAndTabs(
            videos = listOf(youTubeMusicRow("Little Mix - Shout Out To My Ex (Official Video)", "Little Mix • 300M views • 4:06", videoId = "littlemix00")),
            apple = mapOf("AR" to appleSong("Shout Out to My Ex", "Little Mix", 246_000))
        )
        assertEquals("https://music.youtube.com/watch?v=littlemix00", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun peaceSignOpensItsOfficialVideoWithBothTitlesAndCredits() {
        val song = MusicMetadata("Peace Sign", "米津玄師", lengthMs = 238_525)
        val fan = youTubeMusicRow("米津玄師 (Kenshi Yonezu)「ピースサイン」(Peace Sign)", "IRyS Singing Archive • 4 views • 3:58", videoId = "LlqIAiDzgpM")
        val fanUrl = "https://music.youtube.com/watch?v=LlqIAiDzgpM"
        fun finds(vararg artistVideos: String): String? {
            namesAndTabs(
                videos = artistVideos.toList() + fan,
                apple = mapOf("US" to appleSong("Peace Sign", "Kenshi Yonezu", 238_525)),
                elsewhere = mapOf("JP" to appleSong("ピースサイン - Peace Sign", "米津玄師", 238_525))
            )
            return runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) }
        }
        fun official(name: String, length: String = "3:58") =
            youTubeMusicRow(name, "Kenshi Yonezu • 346M views • $length", videoId = "9aJVr5tTTWk")

        assertEquals(fanUrl, finds())
        assertEquals(fanUrl, finds(official("米津玄師 - ピースサイン別曲 , Kenshi Yonezu - Peace Sign")))
        assertEquals(fanUrl, finds(official("米津玄師 - ピースサイン , Kenshi Yonezu - Peace Sign (Live)")))
        assertEquals("https://music.youtube.com/watch?v=9aJVr5tTTWk", finds(official("米津玄師 - ピースサイン , Kenshi Yonezu - Peace Sign", length = "4:25")))
        assertEquals("https://music.youtube.com/watch?v=9aJVr5tTTWk", finds(official("米津玄師 - ピースサイン , Kenshi Yonezu - Peace Sign")))
    }

    @Test
    fun aShortBilingualAliasDoesNotEraseARepeatedTitle() {
        assertNull(findsLoveVideo("愛 - Love", "Band - 愛愛 (Love)", "Band"))
    }

    @Test
    fun aShortBilingualAliasDoesNotEraseARepeatedTitleOnAFanUpload() {
        assertNull(findsLoveVideo("愛 - Love", "Band - 愛愛 (Love)", "Fan"))
    }

    @Test
    fun aRemasterSuffixDoesNotNameAnotherSong() {
        assertNull(findsLoveVideo("Love - Remastered 2024", "Remastered 2024 - 別曲 (Love)", "Band"))
    }

    @Test
    fun aPlainDashSuffixDoesNotNameAnotherSong() {
        assertNull(findsLoveVideo("Love - Sunset", "Sunset - 別曲 (Love)", "Band"))
    }

    @Test
    fun repeatingBothCreditsCanNameAWholeBilingualTitleEitherWay() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertEquals(url, findsLoveVideo("愛 - Love", "Band - 愛 , Band - Love", "Band"))
        assertEquals(url, findsLoveVideo("愛 - Love", "Band - Love，Band - 愛", "Band"))
        assertEquals(url, findsLoveVideo("愛 - Love", "Band - 愛 , Band - Love", "Fan"))
    }

    @Test
    fun repeatingCreditsCanProveAnAsciiParenthesizedCatalogAlias() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertEquals(url, findsLoveVideo("愛 (Love)", "Band - 愛 , Band - Love", "Band"))
    }

    @Test
    fun repeatingCreditsCanProveAFullWidthParenthesizedCatalogAlias() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertEquals(url, findsLoveVideo("愛（Love）", "Band - 愛 , Band - Love", "Band"))
    }

    @Test
    fun repeatingCreditsCanProveAParenthesizedAliasWithANeutralTag() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertEquals(url, findsLoveVideo("愛 (Love (Original))", "Band - 愛 , Band - Love", "Band"))
    }

    @Test
    fun repeatingAPlainKnownNameStillOpensTheVideo() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertEquals(url, findsLoveVideo("愛 (Love)", "Band - Love , Band - Love", "Band"))
    }

    @Test
    fun aNameStartingWithAParenthesisHasNoBaseBeforeIt() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertEquals(url, findsLoveVideo("(Love)", "Band -  , Band - Love", "Band"))
    }

    @Test
    fun parenthesizedNotesAndPartialNamesAreNotProvenAliases() {
        assertNull(findsLoveVideo("愛 (Love)", "Band - 愛 , Other - Love", "Band"))
        listOf("Love (Live)", "Love (Remix)", "Love (Disco Version)", "Love (Instrumental)", "Love feat. Guest", "Love (feat. Guest)")
            .forEach { assertNull(it, findsLoveVideo("愛 ($it)", "Band - 愛 , Band - Love", "Band")) }
        assertNull(findsLoveVideo("愛 (Love (Sunset))", "Band - 愛 , Band - Love", "Band"))
    }

    @Test
    fun creditedDiscoVersionDoesNotBecomeAParenthesizedAlias() {
        assertNull(findsLoveVideo("愛 (Love Disco Version)", "Band - Love Disco Version , Band - 愛", "Band", "Love Disco Version", "7:00"))
    }

    @Test
    fun officialVideoNoteDoesNotHideAnExistingWholeTitleMatch() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertEquals(url, findsLoveVideo("愛 (Love)", "Band - 愛 , Band - Love (Official Video)", "Band", "愛"))
    }

    @Test
    fun recordingLabelsInsideNestedRemastersAreNotNeutral() {
        listOf("TV Size Remastered", "Disco Version Remastered").forEach {
            assertNull(it, findsLoveVideo("愛 (Love ($it))", "Band - 愛 , Band - Love", "Band"))
        }
    }

    @Test
    fun parenthesizedAliasesNeedBalancedMatchingBrackets() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertNull(findsLoveVideo("愛 (Love (Original] )", "Band - 愛 , Band - Love", "Band"))
        assertNull(findsLoveVideo("愛 (Love）", "Band - 愛 , Band - Love", "Band"))
        assertEquals(url, findsLoveVideo("愛（Love（Original））", "Band - 愛 , Band - Love", "Band"))
    }

    @Test
    fun catalogTakeWordsCanBePartOfTheNativeName() {
        val url = "https://music.youtube.com/watch?v=video000000"
        listOf("愛 TVサイズ", "愛 TV Size", "愛 ディスコ", "愛 Live", "愛 Remix", "愛 Instrumental", "愛 カラオケ").forEach { name ->
            assertEquals(name, url, findsLoveVideo("$name (Love)", "Band - $name , Band - Love", "Band"))
            assertEquals(name, url, findsLoveVideo("$name (Love)", "Band - Love , Band - $name", "Band"))
        }
    }

    @Test
    fun aBareDiscoWordCanBePartOfTheNativeName() {
        assertEquals("https://music.youtube.com/watch?v=video000000", findsLoveVideo("愛 Disco (Love)", "Band - 愛 Disco , Band - Love", "Band"))
    }

    @Test
    fun aFeaturingCreditFollowsThePlainVideoCheck() {
        assertNull(findsLoveVideo("愛 feat. Guest (Love)", "Band - 愛 feat. Guest , Band - Love", "Band"))
    }

    @Test
    fun anotherStoreNamingTheGuestDoesNotProveTheNativeName() {
        listOf("feat.", "ft.", "featuring").forEach { credit ->
            val name = "愛 $credit Guest"
            assertNull(credit, findsLoveVideo("$name (Love)", "Band - $name , Band - Love", "Band", "Guest"))
        }
    }

    @Test
    fun anEarlierNewAliasMatchDoesNotReplaceTheExistingOfficialVideo() {
        val fan = youTubeMusicRow("Band - 愛 , Band - Love", "Fan • 1K views • 4:00", videoId = "fan00000000")
        val official = youTubeMusicRow("Band - Love (Official Video)", "Band • 1K views • 4:00", videoId = "official000")
        namesAndTabs(
            videos = listOf(fan, official),
            apple = mapOf("US" to appleSong("Love", "Band", 240_000)),
            elsewhere = mapOf("JP" to appleSong("愛 (Love)", "Band", 240_000))
        )
        assertEquals("https://music.youtube.com/watch?v=official000", runBlocking {
            matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Love", "Band", lengthMs = 240_000))
        })
    }

    @Test
    fun compatibilityAndCjkClosingBracketsCannotHideInANativeName() {
        listOf("愛﹚", "愛」").forEach { name ->
            assertNull(name, findsLoveVideo("$name (Love)", "Band - $name , Band - Love", "Band"))
        }
    }

    @Test
    fun creditWordsFollowThePlainVideoCheck() {
        val accepted = setOf("with", "prod", "x", "×", "&", "and", "vs", "と", "와", "和")
        val rejected = setOf("feat.", "ft.", "featuring")
        (accepted + rejected).forEach { credit ->
            val expected = "https://music.youtube.com/watch?v=video000000".takeIf { credit in accepted }
            assertEquals(credit, expected, findsLoveVideo("Love $credit Guest", "Band - Love $credit Guest", "Band"))
            assertEquals(credit, expected, findsLoveVideo("愛 $credit Guest (Love)", "Band - 愛 $credit Guest , Band - Love", "Band"))
        }
    }

    @Test
    fun conjunctionsCanBePartOfTheNativeTitle() {
        val url = "https://music.youtube.com/watch?v=video000000"
        listOf("&", "and").forEach { word ->
            assertEquals(word, url, findsLoveVideo("Love $word Peace", "Band - Love $word Peace", "Band"))
            assertEquals(word, url, findsLoveVideo("愛 $word 平和 (Love)", "Band - 愛 $word 平和 , Band - Love", "Band"))
        }
    }

    @Test
    fun compatibilityEquivalentNamesDoNotProveTwoTitles() {
        assertNull(findsLoveVideo("Ｌｏｖｅ (Love)", "Band - Ｌｏｖｅ , Band - Love", "Band"))
    }

    @Test
    fun anEmptyNativeNameIsNotAnAliasEvenWithCompatibilityWidthCredits() {
        assertNull(findsLoveVideo("(Love)", "Ｂａｎｄ -  , Band - Love", "Band"))
    }

    @Test
    fun anEmptyNativeNameIsNotProvedByAWordInTheArtist() {
        namesAndTabs(
            videos = listOf(youTubeMusicRow("Ｌｏｖｅ Band -  , Love Band - Love", "Love Band • 1K views • 4:00", videoId = "video000000")),
            apple = mapOf("US" to appleSong("Love", "Love Band", 240_000)),
            elsewhere = mapOf("JP" to appleSong("(Love)", "Love Band", 240_000))
        )
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Love", "Love Band", lengthMs = 240_000)) })
    }

    @Test
    fun plainRecordingWordsKeepTheirExistingVideoMatches() {
        val words = listOf("ライヴ", "アコースティック", "Off Vocal", "TV edit", "DiscoVersion", "Remastered 2020")
        words.forEach { word ->
            assertEquals(word, "https://music.youtube.com/watch?v=video000000", findsLoveVideo("Love $word", "Band - Love $word", "Band"))
        }
    }

    @Test
    fun anExplicitlyRequestedTakeCanAppearInBothNames() {
        val title = "Love TVサイズ"
        namesAndTabs(
            videos = listOf(youTubeMusicRow("Band - 愛 TVサイズ , Band - $title", "Band • 1K views • 4:00", videoId = "video000000")),
            apple = mapOf("US" to appleSong(title, "Band", 240_000)),
            elsewhere = mapOf("JP" to appleSong("愛 TVサイズ ($title)", "Band", 240_000))
        )
        assertEquals("https://music.youtube.com/watch?v=video000000", runBlocking {
            matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, "Band", lengthMs = 240_000))
        })
    }

    @Test
    fun mismatchedNestedAndStrayBracketsDoNotProveAliases() {
        listOf("愛 (Love (Original）)", "愛（Love（Original)）", "愛] (Love)").forEach {
            assertNull(it, findsLoveVideo(it, "Band - 愛 , Band - Love", "Band"))
        }
    }

    @Test
    fun anotherCatalogNameIsNotTheRequestedAlias() {
        assertNull(findsLoveVideo("愛 (Sunset)", "Band - 愛 , Band - Sunset", "Band", "Sunset"))
    }

    @Test
    fun catalogWhitespaceDoesNotHideAParenthesizedAlias() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertEquals(url, findsLoveVideo("愛 (Love) ", "Band - 愛 , Band - Love", "Band"))
    }

    @Test
    fun compatibilityWidthDoesNotHideTheRequestedAlias() {
        val url = "https://music.youtube.com/watch?v=video000000"
        assertEquals(url, findsLoveVideo("愛 (Ｌｏｖｅ)", "Band - 愛 , Band - Love", "Band"))
    }

    @Test
    fun knownNativeTitleKeepsAnOfficialVideoNoteOpen() {
        assertEquals("https://music.youtube.com/watch?v=video000000", findsLoveVideo("愛 (Love)", "Band - 愛 , Band - Love (Official Video)", "Band", "愛 (Original)"))
    }

    @Test
    fun existingDashPairsKeepRecordingWordsInTheRequestedTitle() {
        listOf("Tour de France", "Mix It Up").forEach { title ->
            namesAndTabs(
                videos = listOf(youTubeMusicRow("Band - 愛 , Band - $title", "Band • 1K views • 4:00", videoId = "video000000")),
                apple = mapOf("US" to appleSong(title, "Band", 240_000)),
                elsewhere = mapOf("JP" to appleSong("愛 - $title", "Band", 240_000))
            )
            assertEquals(title, "https://music.youtube.com/watch?v=video000000", runBlocking {
                matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, "Band", lengthMs = 240_000))
            })
        }
    }

    @Test
    fun commaInTitleAndDiscoInArtistKeepTheExistingVideoMatch() {
        namesAndTabs(
            videos = listOf(youTubeMusicRow("Disco Mix - Love, Again", "Disco Mix • 1K views • 4:00", videoId = "video000000")),
            apple = mapOf("US" to appleSong("Love, Again", "Disco Mix", 240_000))
        )
        assertEquals("https://music.youtube.com/watch?v=video000000", runBlocking {
            matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Love, Again", "Disco Mix"))
        })
    }

    @Test
    fun repeatingACreditNeedsExactlyTwoWholeKnownNamesAndCredits() {
        val wrong = listOf(
            "別人 - 愛 , Band - Love",
            "Band - 愛 , 別人 - Love",
            "Band - 愛 , Band Love",
            "Band - 愛 , Band - Love , Band - Love",
            "Band - 愛愛 , Band - Love"
        )
        wrong.forEach { assertNull(it, findsLoveVideo("愛 - Love", it, "Band")) }
    }

    @Test
    fun repeatingACreditDoesNotMakeTwoNamesInTheSameScriptOrANumberBilingual() {
        assertNull(findsLoveVideo("愛 (Love) - 別曲", "Band - 愛 (Love) , Band - 別曲", "Band"))
        assertNull(findsLoveVideo("愛 (Love) - 1984", "Band - 愛 (Love) , Band - 1984", "Band"))
    }

    @Test
    fun repeatingACreditDoesNotMakeAnEditionOrATakeAName() {
        assertNull(findsLoveVideo("愛 (Love) - Remastered 2024", "Band - 愛 (Love) , Band - Remastered 2024", "Band"))
        assertNull(findsLoveVideo("Live - 愛 (Love)", "Band - 愛 (Love) , Band - Live", "Band"))
    }

    private fun findsLoveVideo(
        storeTitle: String, videoTitle: String, channel: String, extraTitle: String? = null, length: String = "4:00", thirdTitle: String? = null
    ): String? {
        namesAndTabs(
            videos = listOf(youTubeMusicRow(videoTitle, "$channel • 1K views • $length", videoId = "video000000")),
            apple = mapOf("US" to appleSong("Love", "Band", 240_000)),
            elsewhere = mapOf("JP" to appleSong(storeTitle, "Band", 240_000)) + listOfNotNull(
                extraTitle?.let { "KR" to appleSong(it, "Band", 240_000) }, thirdTitle?.let { "TW" to appleSong(it, "Band", 240_000) }
            )
        )
        return runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Love", "Band", lengthMs = 240_000)) }
    }

    @Test
    fun bayCityDoesNotReplaceTheAlbumEditionWithTheShorterSingle() {
        val title = "tasogare no bay city"
        val metadata = MusicMetadata(title, "八神純子", lengthMs = 281_200)
        val single = youTubeMusicRow("黄昏のBAY CITY", "八神純子 • 黄昏のBAY CITY • 4:11", videoId = "QLHMhVonF-s")
        val fan = youTubeMusicRow("Junko Yagami - 黄昏のBay City", "Vladimir Putin (Jummkopf) • 16K views • 4:35", videoId = "HNfnjWbO4ds")
        namesAndTabs(
            songs = listOf(single),
            videos = listOf(fan),
            apple = mapOf("US" to appleSong(title, "JUNKO YAGAMI", 281_200, album = "full moon")),
            elsewhere = mapOf("JP" to appleSong("黄昏のBay City", "八神純子", 281_200, album = "Full Moon"))
        )
        assertEquals("https://music.youtube.com/watch?v=HNfnjWbO4ds", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, metadata) })
    }

    @Test
    fun aRemasterTagDoesNotHideTheEarlierDiscoNote() = runBlocking {
        val song = MusicMetadata("Song", "Band")
        for (title in listOf("Song - Disco Version (2024 Remaster)", "Song (Disco Version [2024 Remaster])")) {
            namesAndTabs(songs = listOf(youTubeMusicRow(title, "Band • Album • 7:27", videoId = "mix00000000")))
            assertNull(title, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aDiscoPhraseInTheSourceTitleOrAlbumCountsWithoutTagPunctuation() = runBlocking {
        val row = youTubeMusicRow("Song - Disco Version", "Band • Album • 4:41", videoId = "mix00000000")
        val song = MusicMetadata("Song: Disco Version", "Band")
        val url = "https://music.youtube.com/watch?v=mix00000000"
        namesAndTabs(songs = listOf(row))
        assertEquals(url, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))

        namesAndTabs(songs = listOf(youTubeMusicRow("Song", "Band • Album (Disco Version) • 4:41", videoId = "mix00000000")))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(title = "Song")))
        assertEquals(url, matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(title = "Song", album = "Ａｌｂｕｍ：Ｄｉｓｃｏ・Ｍｉｘ Deluxe")))
    }

    /** Beside the plain row, a disco row as long as the link opens only for a link that asks for the disco version. */
    @Test
    fun theDiscoRowBesideThePlainOneOpensOnlyWhenAskedFor() = runBlocking {
        val plain = youTubeMusicRow("Song", "Band • Album • 4:41", videoId = "plain000000")
        val disco = youTubeMusicRow("Song", "Band • Album (Disco Version) • 4:41", videoId = "mix00000000")
        namesAndTabs(songs = listOf(plain, disco))
        assertEquals("https://music.youtube.com/watch?v=plain000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band", lengthMs = 281_000)))
        namesAndTabs(songs = listOf(plain, disco))
        assertEquals("https://music.youtube.com/watch?v=mix00000000",
            matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band", album = "Album (Disco Version)")))
    }

    @Test
    fun aDiscoRowThatCannotOpenStillRulesOutAnUnrelatedTitle() = runBlocking {
        val live = youTubeMusicRow("Song - Live", "Band • Album (Disco Mix) • 4:41", videoId = "live0000000")
        val unrelated = youTubeMusicRow("違う曲", "Band • Album • 4:41", videoId = "other000000")
        val apple = mapOf("US" to appleSong("Song", "Band", 281_000))
        val source = MusicMetadata("Song", "Band")
        namesAndTabs(songs = listOf(unrelated), apple = apple)
        assertEquals("https://music.youtube.com/watch?v=other000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, source))
        namesAndTabs(songs = listOf(live, unrelated), apple = apple)
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, source))
        val markedTitle = youTubeMusicRow("違う曲", "Band • Album (Disco Ver.) • 4:41", videoId = "mix00000000")
        namesAndTabs(songs = listOf(markedTitle), apple = apple)
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, source))
    }

    @Test
    fun aDiscoAlbumRequestDoesNotShareThePlainAlbumsCachedAnswer() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            val matcher = ExactMatcher(fake.client(), "US", Dispatchers.Unconfined, cache)
            val source = MusicMetadata("Song", "Band")
            val disco = source.copy(album = "Album (ディスコ版)")
            val mix = youTubeMusicRow("Song", "Band • Album (Disco Mix) • 7:27", videoId = "mix00000000")
            val original = youTubeMusicRow("Song", "Band • Album • 4:41", videoId = "original000")
            namesAndTabs(songs = listOf(mix, original))
            val mixUrl = "https://music.youtube.com/watch?v=mix00000000"
            val originalUrl = "https://music.youtube.com/watch?v=original000"
            assertEquals(originalUrl, matcher("US").find(MusicService.YOUTUBE_MUSIC, source))
            assertEquals(mixUrl, matcher.find(MusicService.YOUTUBE_MUSIC, disco))
            assertEquals(originalUrl, matcher.find(MusicService.YOUTUBE_MUSIC, source))
            // A plain song keeps the key the playlist widget reads before looking up a song again.
            assertEquals(originalUrl, cache.get("find@${matchVersion(MusicService.YOUTUBE_MUSIC, ItemType.TRACK)}|YOUTUBE_MUSIC|TRACK|Song|Band|"))
            val linked = source.copy(url = "https://open.spotify.com/track/1234567890123456789012")
            val linkedUrl = "https://music.youtube.com/watch?v=linked00000"
            namesAndTabs(songs = listOf(youTubeMusicRow("Song", "Band • Album • 4:41", videoId = "linked00000")))
            assertEquals(linkedUrl, matcher.find(MusicService.YOUTUBE_MUSIC, linked))
            val otherLink = source.copy(url = "https://open.spotify.com/track/1234567890123456789013")
            namesAndTabs(songs = listOf(original))
            assertEquals(originalUrl, matcher.find(MusicService.YOUTUBE_MUSIC, otherLink))
            fake.handler = { error("The answers should be in the cache") }
            assertEquals(mixUrl, matcher.find(MusicService.YOUTUBE_MUSIC, disco.copy(album = "Album - Ｄｉｓｃｏ　Ｖｅｒ．")))
            assertEquals(originalUrl, matcher.find(MusicService.YOUTUBE_MUSIC, source))
            assertEquals(linkedUrl, matcher.find(MusicService.YOUTUBE_MUSIC, linked))
            assertEquals(originalUrl, matcher.find(MusicService.YOUTUBE_MUSIC, otherLink))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun aNewlyKnownAlbumSeparatesCachedRecordingsOnYouTubeToo() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            val matcher = ExactMatcher(fake.client(), "US", Dispatchers.Unconfined, cache)
            val song = MusicMetadata("Song", "Band")
            val studio = youTubeMusicRow("Song", "Band • Studio • 4:41", videoId = "studio00000")
            val live = youTubeMusicRow("Song", "Band • Live Album • 4:41", videoId = "live0000000")
            namesAndTabs(songs = listOf(studio))
            assertEquals("https://www.youtube.com/watch?v=studio00000", matcher.find(MusicService.YOUTUBE, song))
            namesAndTabs(songs = listOf(studio, live))
            assertEquals("https://www.youtube.com/watch?v=live0000000", matcher.find(MusicService.YOUTUBE, song.copy(album = "Live Album")))
            // A name ending in the letters of a disco note need not ask for that version.
            val named = youTubeMusicRow("Song", "Band • Studiodiscomix • 4:41", videoId = "letter00000")
            namesAndTabs(songs = listOf(studio))
            assertEquals("https://www.youtube.com/watch?v=studio00000", matcher.find(MusicService.YOUTUBE, song.copy(album = "Studio")))
            namesAndTabs(songs = listOf(named))
            assertEquals("https://www.youtube.com/watch?v=letter00000", matcher.find(MusicService.YOUTUBE, song.copy(album = "Studiodiscomix")))
            // Elsewhere, as on Deezer, too: only the store may say that one of them is a concert's.
            for ((id, album) in listOf("studio", "livealbum").withIndex())
                cache.put("find@${matchVersion(MusicService.DEEZER, ItemType.TRACK)}|DEEZER|TRACK|Song|Band||album=$album", "https://www.deezer.com/track/$id")
            fake.handler = { error("Deezer should reuse the cached answer") }
            for ((id, album) in listOf("Studio", "Live Album").withIndex())
                assertEquals(album, "https://www.deezer.com/track/$id", matcher.find(MusicService.DEEZER, song.copy(album = album)))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun ordinaryMixLabelsInTitlesAndAlbumsKeepTheirExistingMatches() = runBlocking {
        val song = MusicMetadata("Song", "Band")
        val url = "https://music.youtube.com/watch?v=original000"
        val labels = listOf("2009 Stereo Mix", "Stereo Mix", "Mono Mix", "Single Mix", "Original Mix", "Radio Mix")
        for (label in labels) {
            namesAndTabs(songs = listOf(youTubeMusicRow("Song ($label)", "Band • Album • 4:41", videoId = "original000")))
            val picker = ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 })
            assertEquals(label, url, picker.find(MusicService.YOUTUBE_MUSIC, song))
        }
        val albums = (labels + listOf("Extended Mix", "2023 Mix", "Dolby Atmos Mix")).map { "Album ($it)" } +
            listOf("Oldies (Summer Mix)", "Disco Mix")
        for (album in albums) {
            namesAndTabs(songs = listOf(youTubeMusicRow("Song", "Band • $album • 4:41", videoId = "original000")))
            assertEquals(album, url, matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun anOrdinaryMixThatWasRequestedKeepsItsMatch() = runBlocking {
        val url = "https://music.youtube.com/watch?v=original000"
        namesAndTabs(songs = listOf(youTubeMusicRow("Song", "Band • Album (Album Mix) • 4:41", videoId = "original000")))
        assertEquals(url, matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band", album = "Album Mix")))
        val remix = MusicMetadata("Song (DJ Remix)", "Band")
        namesAndTabs(songs = listOf(youTubeMusicRow(remix.title, "Band • Album (2023 Mix) • 4:41", videoId = "original000")))
        assertEquals(url, matcher("US").find(MusicService.YOUTUBE_MUSIC, remix))
    }

    @Test
    fun aMarkedBayCityVideoNeedsEvidenceFromTheLinkItself() = runBlocking {
        val title = "tasogare no bay city"
        val disco = "黄昏のBAY CITY (プロモーション用DISCOバージョン)"
        val song = MusicMetadata(title, "八神純子", lengthMs = 281_200)
        val id = "Wey2yM_dNfc"
        namesAndTabs(
            videos = listOf(youTubeMusicRow(disco, "Junko Yagami • 12K views • 7:27", videoId = id)),
            apple = mapOf("US" to appleSong(title, "JUNKO YAGAMI", 281_200, album = "Full Moon") + "," +
                appleSong(title, "JUNKO YAGAMI", 446_973, id = 8, album = "Full Moon")),
            elsewhere = mapOf("JP" to appleSong("黄昏のBAY CITY", "八神純子", 281_200, album = "Full Moon"))
        )
        val matcher = ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 })
        assertNull(matcher.find(MusicService.YOUTUBE_MUSIC, song))
        assertNull(matcher.find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = null)))
        namesAndTabs(songs = listOf(youTubeMusicRow(disco, "八神純子 • Full Moon • 7:27", videoId = id)))
        assertEquals("https://music.youtube.com/watch?v=$id", matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(title = disco, lengthMs = null)))
        // A title consisting only of a disco tag or an album-type lookup still leaves DiscoRequest.title null.
        namesAndTabs(songs = listOf(youTubeMusicRow("(Disco Mix)", "Band • Album • 4:00", videoId = "empty000000")))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("(Disco Version)", "Band", lengthMs = null)))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Album (Disco Version)", "Band", type = ItemType.ALBUM)))
    }

    @Test
    fun aMarkedVideoCannotOpenWhenAppleIsMissingAnAlias() = runBlocking {
        val song = MusicMetadata("終わらない歌", "ザ・ブルーハーツ")
        val apple = mapOf("AR" to appleSong(song.title, song.artist, 184_000))
        val title = "ザ・ブルーハーツ - 終わらない歌"
        val fan = youTubeMusicRow(title, "Fan • 1K views • 3:04", videoId = "fan00000000")
        for (channel in listOf("Another Fan", song.artist)) {
            val mix = youTubeMusicRow("$title (Disco Version)", "$channel • 1K views • 3:04", videoId = "mix00000000")
            namesAndTabs(videos = listOf(mix, fan), apple = apple, failing = setOf("JP"))
            assertEquals(channel, "https://music.youtube.com/watch?v=fan00000000", matcher().find(MusicService.YOUTUBE_MUSIC, song))
        }
    }

    @Test
    fun aMarkedAlbumNeedsTheSourceNoteOrALinkLengthWithinThreeSeconds() = runBlocking {
        val song = MusicMetadata("Song", "Band")
        val mix = youTubeMusicRow("Song", "Band • Album (Disco Mix) • 7:27", videoId = "mix00000000")
        val other = youTubeMusicRow("Song", "Band • Album • 7:25", videoId = "original000")
        namesAndTabs(songs = listOf(mix, other))
        suspend fun find(source: MusicMetadata) = matcher("US").find(MusicService.YOUTUBE_MUSIC, source)
        assertEquals("https://music.youtube.com/watch?v=original000", find(song.copy(lengthMs = 443_999)))
        // Within 3 seconds, the unmarked row a second off is nearer than the marked one (Issue #1250).
        assertEquals("https://music.youtube.com/watch?v=original000", find(song.copy(lengthMs = 444_000)))
        assertEquals("https://music.youtube.com/watch?v=mix00000000", find(song.copy(album = "Album (ディスコ版)")))
        // With no unmarked row near the link, the marked one 3 seconds off is the link's.
        namesAndTabs(songs = listOf(mix, youTubeMusicRow("Song", "Band • Album • 7:31", videoId = "original000")))
        assertEquals("https://music.youtube.com/watch?v=mix00000000", find(song.copy(lengthMs = 444_000)))
        assertEquals("https://music.youtube.com/watch?v=mix00000000", find(song.copy(lengthMs = 447_000)))
        namesAndTabs(songs = listOf(mix))
        assertNull(find(song))
        assertNull(find(song.copy(lengthMs = 281_200)))
    }

    @Test
    fun aLocalizedRowNeedsItsOwnMixCheck() {
        val song = MusicMetadata("Lemon", "米津玄師")
        val original = listOf(localizedRow("Kenshi Yonezu", "original000", time = "7:27"))
        val localized = mapOf("ja" to listOf(localizedRow(song.artist, "original000", "Lemon (DISCOバージョン)", "7:27")))
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, original, localized))
        assertEquals(localizedFound("original000"), localizedMatch(song.copy(lengthMs = 447_000), original, localized))
        val markedOriginal = listOf(localizedRow("Kenshi Yonezu", "original000", "Lemon (DISCOバージョン)"))
        val plainReply = mapOf("ja" to listOf(localizedRow(song.artist, "original000")))
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, markedOriginal, plainReply))
        // The barred row still counts when the credit could identify two recordings.
        val plain = localizedRow(song.artist, "other000000")
        val marked = localizedRow(song.artist, "original000", "Lemon (DISCOバージョン)")
        val originals = listOf(localizedRow("Kenshi Yonezu", "original000"), localizedRow("Kenshi Yonezu", "other000000"))
        assertEquals(ExactMatcher.Match.Failed, localizedMatch(song, originals, mapOf("ja" to listOf(marked, plain))))
    }

    @Test
    fun aMixThePickerCannotProveDoesNotMoveTheOtherChoices() = runBlocking {
        val song = MusicMetadata("Song", "Band", lengthMs = 281_000)
        val mix = youTubeMusicRow("別名", "Band • Album (Disco Version) • 7:27", videoId = "mix00000000")
        val other = youTubeMusicRow("もう一つの名前", "Band • Album • 4:41", videoId = "other000000")
        namesAndTabs(songs = listOf(mix, other))
        val matcher = ExactMatcher(fake.client(), "US", pick = { _, choices, video ->
            assertFalse(video)
            assertEquals(listOf("", "もう一つの名前 | Band • Album • 4:41"), choices)
            1
        })
        assertEquals("https://music.youtube.com/watch?v=other000000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun thePickerStillReadsLiveAlbumNotesOnSongRows() = runBlocking {
        val plain = youTubeMusicRow("別の曲", "Unknown Artist • Album • 4:41", videoId = "other000000")
        val live = youTubeMusicRow("別名", "Unknown Artist • Live at Budokan • 4:41", videoId = "original000")
        namesAndTabs(songs = listOf(plain, live))
        val matcher = ExactMatcher(fake.client(), "US", pick = { _, choices, videos ->
            assertFalse(videos)
            assertEquals(listOf("", "別名 | Unknown Artist • Live at Budokan • 4:41"), choices)
            1
        })
        val song = MusicMetadata("Song: Live", "Band")
        assertEquals("https://music.youtube.com/watch?v=original000", matcher.find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun mixNoteReadingDoesNotNormalizeTheTitleUsedToMatch() = runBlocking {
        val titles = listOf("Suite Ⅱ" to "Suite II", "Ｓｕｉｔｅ" to "Suite", "Suﬃx" to "Suffix", "㈱ Records" to "(株) Records")
        for ((original, normalized) in titles) {
            val source = MusicMetadata("$original (Disco Mix)", "Band", lengthMs = 447_000)
            val wanted = youTubeMusicRow(original, "Band • Album (Disco Mix) • 7:27", videoId = "original000")
            val other = youTubeMusicRow("$normalized (Disco Version)", "Band • Album • 7:27", videoId = "variant0000")
            namesAndTabs(songs = listOf(wanted, other))
            assertEquals(original, "https://music.youtube.com/watch?v=original000", matcher("US").find(MusicService.YOUTUBE_MUSIC, source))
        }
    }

    @Test
    fun allowingAMixByLengthDoesNotEraseARadioEditNote() = runBlocking {
        val row = youTubeMusicRow("Song (Radio Edit) (Disco Version)", "Band • Album • 7:27", videoId = "edit0000000")
        namesAndTabs(songs = listOf(row))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band", lengthMs = 447_000)))
    }

    @Test
    fun anUnrelatedMixDoesNotMakeAnExactSongWaitForVideos() = runBlocking {
        val song = youTubeMusicRow("Lemon", "Band • Album • 4:41", videoId = "original000")
        val mix = youTubeMusicRow("Sunset (Disco Version)", "Other Band • Album • 7:27", videoId = "mix00000000")
        namesAndTabs(songs = listOf(song, mix))
        val serve = fake.handler
        fake.handler = { request ->
            if (FakeSpotify.bodyOf(request).contains(VIDEOS_TAB)) throw IOException("Videos are down")
            serve(request)
        }
        assertEquals("https://music.youtube.com/watch?v=original000",
            matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Lemon", "Band", lengthMs = 281_200)))
    }

    @Test
    fun zeroIsNotMixTimingAndAnotherRowsZeroCannotVetoASong() = runBlocking {
        val song = MusicMetadata("Song", "Band")
        val zero = youTubeMusicRow("Song", "Band • Album (Disco Version) • 0:00", videoId = "mix00000000")
        namesAndTabs(songs = listOf(zero))
        for (length in listOf(0L, 1_000L)) {
            assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = length)))
        }
        val short = youTubeMusicRow("Song", "Band • Album (Disco Version) • 0:02", videoId = "mix00000000")
        namesAndTabs(songs = listOf(short))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = 0L)))
        val plain = youTubeMusicRow("Song", "Band • Album • 4:41", videoId = "original000")
        val live = youTubeMusicRow("Song - Live", "Band • Live at Budokan (Disco Version) • 0:02", videoId = "mix00000000")
        namesAndTabs(songs = listOf(plain, live))
        assertEquals("https://music.youtube.com/watch?v=original000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = 0L)))
        val timed = youTubeMusicRow("Song", "Band • Album (Disco Version) • 7:27", videoId = "mix00000000")
        val video = youTubeMusicRow("Song (Disco Version)", "Band • 1K views • 0:00", videoId = "mix00000000")
        namesAndTabs(songs = listOf(timed), videos = listOf(video))
        assertEquals("https://music.youtube.com/watch?v=mix00000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song.copy(lengthMs = 447_000)))
    }

    @Test
    fun aVideoSayingMoreInAnotherScriptIsAnotherSong() {
        val song = MusicMetadata("桜", "Band")
        fun finds(name: String, channel: String = "Band - Topic"): String? {
            namesAndTabs(videos = listOf(youTubeMusicRow(name, "$channel • 1K views • 4:00", videoId = "video000000")), apple = mapOf("AR" to appleSong("桜", "Band", 240_000)))
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) }
        }
        assertNull(finds("桜の雨"))
        assertNull(finds("Band - 桜の雨", "Fan"))
        // The song's name with the artist's, and tags in either script, is still it.
        assertEquals("https://music.youtube.com/watch?v=video000000", finds("桜"))
        assertEquals("https://music.youtube.com/watch?v=video000000", finds("Band「桜」歌詞付き", "Fan"))
        assertEquals("https://music.youtube.com/watch?v=video000000", finds("Band - 桜【公式】 Official Video", "Fan"))
        // Named both ways, the other way is its name too, but only beside a name it has.
        val plastic = MusicMetadata("Plastic Love", "Mariya Takeuchi")
        namesAndTabs(videos = listOf(youTubeMusicRow("プラスティック・ラブ - Plastic Love", "Mariya Takeuchi • 79M views • 5:09", videoId = "plastic0000")))
        assertEquals("https://music.youtube.com/watch?v=plastic0000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, plastic) })
        namesAndTabs(videos = listOf(youTubeMusicRow("プラスティック・ラブ Plastic Love", "Mariya Takeuchi • 79M views • 5:09", videoId = "plastic0000")))
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, plastic) })
    }

    @Test
    fun wordsForAnotherVersionAreFoundInEveryScript() {
        val song = MusicMetadata("Spring Day", "BTS")
        fun finds(name: String): String? {
            namesAndTabs(
                videos = listOf(youTubeMusicRow(name, "Fan • 1K views • 4:34", videoId = "video000000")),
                apple = mapOf("AR" to appleSong("Spring Day", "BTS", 274_000)),
                elsewhere = mapOf("KR" to appleSong("봄날", "BTS", 274_000))
            )
            return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) }
        }
        assertEquals("https://music.youtube.com/watch?v=video000000", finds("BTS - 봄날"))
        listOf("BTS - 봄날 커버", "BTS - 봄날 라이브", "BTS - 봄날 노래방", "BTS - 봄날 ピアノ", "BTS - 봄날 ライブ").forEach { assertNull(it, finds(it)) }
    }

    @Test
    fun oddResultsAreSkippedAndASongNotOnAppleIsAskedOnceFromTheUs() {
        val song = MusicMetadata("Owaranai Uta", "THE BLUE HEARTS")
        // A song result without its video plays nothing of it, nor does a video of a longer name with the same letter.
        namesAndTabs(songs = listOf(youTubeMusicRow("Owaranai Uta", "THE BLUE HEARTS • Album • 3:04", browseId = "MPREb_x")))
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, song) })
        namesAndTabs(videos = listOf(youTubeMusicRow("YOASOBI - 夜に駆ける", "Fan • 1K views • 4:21", videoId = "yoru0000000")))
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("夜", "YOASOBI")) })
        // A video from another channel must say how long it is.
        namesAndTabs(
            videos = listOf(youTubeMusicRow("The Blue Hearts - Owaranai Uta", "Fan • 1K views", videoId = "nolength000")),
            apple = mapOf("US" to appleSong("Owaranai Uta", "THE BLUE HEARTS", 184_000))
        )
        fake.requestedUrls.clear()
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
        // From the US, a song Apple doesn't have is asked about once there.
        namesAndTabs()
        fake.requestedUrls.clear()
        assertNull(runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
        assertEquals(1, fake.requestedUrls.count { "itunes.apple.com/search" in it })
    }

    @Test
    fun aSongNeverReleasedIsFoundAsItsVideo() {
        val demo = MusicMetadata("Bedroom Demo", "Tiny Band")
        // Not among the songs, it's looked for among the videos, its artist's own upload taken.
        youTubeMusicTabs(
            songs = listOf(youTubeMusicRow("Bedroom Demo", "Someone Else • Album • 3:00", videoId = "other000000")),
            videos = listOf(
                youTubeMusicRow("Tiny Band - Bedroom Demo (Remix)", "Tiny Band • 1K views • 4:00", videoId = "remix000000"),
                youTubeMusicRow("Bedroom Demo", "Someone Else • 9K views • 3:00", videoId = "other000000"),
                youTubeMusicRow("Tiny Band - Bedroom Demo (Official Video)", "Tiny Band • 300 views • 3:00", videoId = "demo0000000")
            )
        )
        assertEquals("https://music.youtube.com/watch?v=demo0000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, demo) })
        assertTrue(fake.requestBodies.any { it.contains(VIDEOS_TAB) })
        // On YouTube it opens there.
        assertEquals("https://www.youtube.com/watch?v=demo0000000", runBlocking { matcher().find(MusicService.YOUTUBE, demo) })

        // Without a known length, someone else's upload isn't enough to identify the recording.
        youTubeMusicTabs(
            songs = emptyList(),
            videos = listOf(
                youTubeMusicRow("Tiny Band - Bedroom Demo (Live)", "Tiny Band • 1K views • 4:00", videoId = "live0000000"),
                youTubeMusicRow("Tiny Band - Bedroom Demo [Lyrics]", "Fan Channel • 50 views • 3:00", videoId = "upload00000")
            )
        )
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, demo) })
        // The artist's own channel by what YouTube calls it, though the title names only the song.
        youTubeMusicTabs(songs = emptyList(), videos = listOf(youTubeMusicRow("Bedroom Demo", "Tiny Band - Topic • 20 views • 3:00", videoId = "topic000000")))
        assertEquals("https://music.youtube.com/watch?v=topic000000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, demo) })

        // Nothing but other recordings: not found.
        youTubeMusicTabs(songs = emptyList(), videos = listOf(youTubeMusicRow("Tiny Band - Bedroom Demo (Live)", "Tiny Band • 1K views • 4:00", videoId = "live0000000")))
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, demo) })
        // A video with no id, or a title with no words to compare, is no match either.
        youTubeMusicTabs(songs = emptyList(), videos = listOf("""{"musicResponsiveListItemRenderer":{}}""", youTubeMusicRow("Bedroom Demo", "Tiny Band • 1 view • 3:00")))
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, demo) })
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("夜", "Tiny Band")) })

        // An album is only ever an album; no video is looked for.
        youTubeMusicTabs(songs = emptyList(), videos = emptyList())
        val before = fake.requestBodies.size
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Demos", "Tiny Band", ItemType.ALBUM)) })
        assertEquals(before + 1, fake.requestBodies.size)
    }

    @Test
    fun aRemasterTagDoesNotStopASongFromMatching() {
        respond(
            youTubeMusicPage(
                youTubeMusicRow("Bullet With Butterfly Wings", "Band • Album • 4:18", videoId = "bullet00000"),
                youTubeMusicRow("Other", "Band • Album • 4:18", videoId = "other000000")
            )
        )
        for (title in listOf("Bullet With Butterfly Wings - Remastered 2012", "Bullet With Butterfly Wings (2012 Remaster)", "Bullet With Butterfly Wings - Mono")) {
            assertEquals(title, "https://music.youtube.com/watch?v=bullet00000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, "Band")) })
        }
        // The same song credited to "Smashing Pumpkins", and a guest in the title, still match.
        assertEquals("https://music.youtube.com/watch?v=bullet00000", runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Bullet With Butterfly Wings (feat. Guest)", "The Band")) })
        // Only the tag is ignored: a different song, or a remix, still doesn't match.
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Bullet - Remastered", "Band")) })
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Bullet With Butterfly Wings - Skrillex Remix", "Band")) })
    }

    private fun findsVideo(title: String, artist: String, rowTitle: String, rowArtist: String): String? {
        respond(youTubeMusicPage(youTubeMusicRow(rowTitle, "$rowArtist • Album • 3:00", videoId = "video000000")))
        return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, artist)) }
    }

    private val video = "https://music.youtube.com/watch?v=video000000"

    @Test
    fun aSignWithoutSpacesStillSplitsACreditIntoItsArtists() {
        // Issue #1474: real credits write two artists as "X/Y", so a row by either one is theirs.
        assertEquals(video, findsVideo("Song", "川村ミナ/Blue Sky Band", "Song", "川村ミナ"))
        assertEquals(video, findsVideo("Song", "川村ミナ/Blue Sky Band", "Song", "Blue Sky Band"))
        // An act named with "&" matches itself whole, and a row by half of it, as main has it.
        assertEquals(video, findsVideo("Song", "Lena&Linus", "Song", "Lena&Linus"))
        assertEquals(video, findsVideo("Song", "Lena&Linus", "Song", "Linus"))
        assertEquals(video, findsVideo("Back In Black", "AC/DC", "Back In Black", "AC/DC"))
        // A duo credited with spaces around the sign matches a row by either one.
        assertEquals(video, findsVideo("Song", "Fake Duo & Corvo", "Song", "Corvo"))
        assertEquals(video, findsVideo("Song", "Fake Duo / Corvo", "Song", "Fake Duo"))
    }

    /** The row YouTube Music's song search picks for "Song" by [artist], among rows of that name by each of [credits], in order. */
    private fun youTubeMusicPicks(artist: String, vararg credits: String, title: String = "Song"): String? {
        val rows = credits.mapIndexed { index, credit -> youTubeMusicRow(title, "$credit • Album • 3:00", videoId = "row$index".padEnd(11, '0')) }
        respond(youTubeMusicPage(*rows.toTypedArray()))
        return runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, artist)) }?.substringAfter("v=")
    }

    /** Each space of a credit could part two names, and each part is read whole. */
    @Test(timeout = 60_000)
    fun aCreditLongerThanTwoNamesIsNotTwo() {
        val name = "B".repeat(99)
        // Parted at its first space, both parts are the name.
        assertEquals("row00000000", youTubeMusicPicks(name, "$name  $name"))
        assertNull(youTubeMusicPicks(name, "$name   $name"))
        assertNull(youTubeMusicPicks("B", "Z ".repeat(50_000)))
    }

    @Test
    fun aRowByAcDcIsTakenOverAnEarlierRowByDcOnYouTubeMusic() {
        // Issue #1474: a row by "AC/DC" says it's one band, so a "DC"'s song of the same name, though first, is another's.
        assertEquals("row10000000", youTubeMusicPicks("AC/DC", "DC", "AC/DC", title = "Back In Black"))
        // All of it with a guest is still theirs.
        assertEquals("row10000000", youTubeMusicPicks("AC/DC", "DC", "AC/DC & Guest", "AC/DC", title = "Back In Black"))
    }

    @Test
    fun aRowBySimonAndGarfunkelIsTakenOverAnEarlierRowBySimonOnYouTubeMusic() {
        assertEquals("row10000000", youTubeMusicPicks("Simon & Garfunkel", "Simon", "Simon & Garfunkel"))
    }

    @Test
    fun aRowByBothOfTwoArtistsIsTakenOverAnEarlierRowByOneOnYouTubeMusic() {
        assertEquals("row10000000", youTubeMusicPicks("川村ミナ/青空バンド", "川村ミナ", "川村ミナ/青空バンド"))
    }

    @Test
    fun aRowByEitherOfTwoArtistsIsTheirsWhereNoneIsByBothOnYouTubeMusic() {
        // "X/Y" credits two artists: with no row by all of it, a row by either is theirs.
        assertEquals("row00000000", youTubeMusicPicks("川村ミナ/青空バンド", "川村ミナ"))
        assertEquals("row00000000", youTubeMusicPicks("川村ミナ/青空バンド", "青空バンド"))
        // An act named with "&" matches a row by half of it, as on main, where no row is by all of it.
        assertEquals("row00000000", youTubeMusicPicks("Lena&Linus", "Linus"))
    }

    @Test
    fun bandCreditWithoutAWholeRowRejectsAnotherArtistsSong() {
        assertNull(youTubeMusicPicks("AC/DC", "DC", title = "Back In Black"))
        assertNull(youTubeMusicPicks("Simon & Garfunkel", "Simon"))
        for (credit in listOf("AC/DC [with Guest]", "Fake Duo feat. AC/DC", "ＡＣ／ＤＣ ｆｅａｔ． Guest", "ＡＣ／ＤＣ（feat. Guest）")) {
            assertEquals(credit, "row10000000", youTubeMusicPicks(credit, "DC", "AC/DC"))
        }
    }

    @Test
    fun aWholeBandCreditStillMatchesItsRowUnderAnAlternateTitle() = runBlocking {
        // Two ambiguous rows set wholeCredit = "Simon & Garfunkel" before falling through to namesOf / knownArtist.
        val song = MusicMetadata("Fake Song", "Simon & Garfunkel", lengthMs = 200_000)
        namesAndTabs(
            songs = listOf(
                youTubeMusicRow("Fake Song", "Simon & Garfunkel • Album A • 3:20", videoId = "first000000"),
                youTubeMusicRow("Fake Song", "Simon & Garfunkel • Album B • 3:20", videoId = "second00000")
            ),
            apple = mapOf("US" to appleSong("Fake Song", "Simon & Garfunkel", 200_000, album = "Album B"))
        )
        assertEquals("https://music.youtube.com/watch?v=second00000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun bandCreditOnSpotifyIsLookedUpWhole() {
        respond("""[{"spotify_track_ids":[]}]""")
        val asked = mutableListOf<String>()
        val matcher = ExactMatcher(fake.client(), "AR", spotifyArtist = { name -> asked += name; null })
        for (credit in listOf("AC/DC", "Simon & Garfunkel", "X/Y", "&")) {
            runBlocking { matcher.find(MusicService.SPOTIFY, MusicMetadata("Song", credit)) }
        }
        assertEquals(listOf("AC/DC", "Simon & Garfunkel", "X"), asked)
    }

    @Test
    fun bandCreditOnSoundCloudBelongsToTheBand() {
        soundCloud { """[
            {"title":"Back In Black","user":{"username":"DC"},"permalink_url":"https://soundcloud.com/dc/song"},
            {"title":"Back In Black","user":{"username":"AC/DC"},"permalink_url":"https://soundcloud.com/acdc/song"}
        ]""" }
        assertEquals("https://soundcloud.com/acdc/song", find(MusicService.SOUNDCLOUD, backInBlack))
    }

    @Test
    fun aDifferentLengthOnSoundCloudCannotProveAGroupNameOrOpen() {
        val group = """{"title":"Song","duration":360000,"user":{"username":"Ann/Bea"},"permalink_url":"https://soundcloud.com/duo/song"}"""
        val solo = """{"title":"Song","duration":180000,"user":{"username":"Ann"},"permalink_url":"https://soundcloud.com/ann/song"}"""
        soundCloud { "[$solo,$group]" }
        assertEquals("https://soundcloud.com/ann/song", find(MusicService.SOUNDCLOUD, annAndBea))
        for (duration in listOf(0, 172_000, 188_000)) {
            soundCloud { "[$solo,${group.replace("360000", duration.toString())}]" }
            assertEquals("https://soundcloud.com/duo/song", find(MusicService.SOUNDCLOUD, annAndBea))
        }
        soundCloud { "[$group]" }
        assertNull(find(MusicService.SOUNDCLOUD, annAndBea))
        assertEquals("https://soundcloud.com/duo/song", find(MusicService.SOUNDCLOUD, annAndBea.copy(lengthMs = null)))
        assertEquals("https://soundcloud.com/duo/song", find(MusicService.SOUNDCLOUD, annAndBea.copy(type = ItemType.ALBUM)))
    }

    @Test
    fun aDirectTidalBarcodeKeepsTheWholeArtist() {
        fake.handler = { request ->
            val body = if (request.url.encodedPath == "/search/album") """{"data":[]}"""
            else """{"items":[{"id":1,"title":"Record","artists":[{"name":"Ann"}]}]}"""
            FakeSpotify.html(request, body)
        }
        val album = MusicMetadata("Record", "Ann/Bea", ItemType.ALBUM, upc = "100")
        assertNull(find(MusicService.TIDAL, album))
        fake.handler = { request ->
            FakeSpotify.html(request, when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Record","artist":{"name":"Ann"}}]}"""
                "/album/1" -> """{"id":1,"upc":"200"}"""
                else -> """{"items":[{"id":1,"title":"Record","artists":[{"name":"Ann"}]}]}"""
            })
        }
        assertNull(find(MusicService.TIDAL, album))
        respond("""{"items":[{"id":1,"title":"Record","artists":[{"name":"Ann"}]},{"id":7,"title":"Record","artists":[{"name":"Ann"},{"name":"Bea"}]}]}""")
        assertEquals("https://tidal.com/browse/album/7", find(MusicService.TIDAL, album))
    }

    @Test
    fun deezerCanSupplyTheBandsBarcodeUnderAnotherCredit() {
        fake.handler = { request ->
            FakeSpotify.html(request, when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Record","artist":{"name":"Ann"}},{"id":2,"title":"Record","artist":{"name":"Ann/Bea"}}]}"""
                "/album/2" -> """{"id":2}"""
                "/album/1" -> """{"id":1,"upc":"200"}"""
                else -> """{"items":[{"id":1,"title":"Record","artists":[{"name":"Ann"}]},{"id":7,"title":"Record","artists":[{"name":"Ann/Bea"}]}]}"""
            })
        }
        assertEquals("https://tidal.com/browse/album/7", find(MusicService.TIDAL, MusicMetadata("Record", "Ann/Bea", ItemType.ALBUM)))
    }

    @Test
    fun aBandCanHaveItsSongListedUnderOnePartOfItsName() {
        fun opened(listed: String): String? {
            fake.handler = { request ->
                FakeSpotify.html(request, if (request.url.queryParameter("isrc") == null) {
                    """{"data":[{"title":"Song","artist":{"name":"$listed"},"album":{"title":"Hits"},"isrc":"AU0000000001","duration":240}]}"""
                } else {
                    """{"items":[{"id":7,"title":"Song","artists":[{"name":"AC/DC"}],"duration":240}]}"""
                })
            }
            return find(MusicService.TIDAL, MusicMetadata("Song", "AC/DC", lengthMs = 240_000))
        }
        assertEquals("https://tidal.com/browse/track/7", opened("DC"))
        assertNull(opened("Nobody"))
    }

    @Test
    fun aBandCanHaveItsBarcodeListedUnderOnePartOfItsName() {
        val requests = mutableListOf<String>()
        fake.handler = { request ->
            FakeSpotify.html(request, when (val path = request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Other","artist":{"name":"DC"}},{"id":2,"title":"Record","artist":{"name":"Nobody"}},
                    {"id":3,"title":"Record","artist":{"name":"DC"}}]}"""
                "/album/1", "/album/2", "/album/3" -> {
                    requests.add(path)
                    """{"id":3,"upc":"300"}"""
                }
                else -> """{"items":[{"id":7,"title":"Record","artists":[{"name":"AC/DC"}]}]}"""
            })
        }
        assertEquals("https://tidal.com/browse/album/7", find(MusicService.TIDAL, MusicMetadata("Record", "AC/DC", ItemType.ALBUM)))
        assertEquals(listOf("/album/3"), requests)
    }

    @Test
    fun aTidalIdAloneCannotIdentifyARecording() {
        val invalid = listOf(
            JSONObject(cleanCopy).put("isrc", "WRONG"),
            JSONObject(cleanCopy).put("explicit", true),
            JSONObject(cleanCopy).put("title", "")
        ).mapIndexed { index, copy -> copy.put("id", index + 5) }.joinToString(",")
        tidalCopies(explicitSong, mapOf("US0000000001" to invalid, "US0000000002" to cleanCopy))
        assertNull(find(MusicService.TIDAL, deezerSong(cleanSong)))
    }

    @Test
    fun aMissingTidalIdCannotProveAGroupName() {
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Song","artist":{"name":"Ann"}}]}"""
                "/album/1" -> """{"id":1,"upc":"100"}"""
                "/search/track" -> """{"data":[{"title":"Song","artist":{"name":"Ann"},"isrc":"A","duration":180}]}"""
                else -> """{"items":[{"title":"Song","artists":[{"name":"Ann/Bea"}],"duration":180},
                    {"id":0,"title":"Song","artists":[{"name":"Ann/Bea"}],"duration":180},
                    {"id":-1,"title":"Song","artists":[{"name":"Ann/Bea"}],"duration":180},
                    {"id":1.5,"title":"Song","artists":[{"name":"Ann/Bea"}],"duration":180},
                    {"id":7,"title":"Song","artists":[{"name":"Ann"}],"duration":180}]}"""
            }
            FakeSpotify.html(request, body)
        }
        assertEquals("https://tidal.com/browse/album/7", find(MusicService.TIDAL, annAndBea.copy(type = ItemType.ALBUM)))
        assertEquals("https://tidal.com/browse/track/7", find(MusicService.TIDAL, annAndBea))
    }

    @Test
    fun onlyPlayableSoundCloudUploadsCanProveAGroupName() {
        soundCloud { """[
            {"title":"Song","user":{"username":"Ann"},"permalink_url":"https://soundcloud.com/ann/song"},
            {"title":"Song","user":{"username":"Ann/Bea"},"permalink_url":""},
            {"title":"Song","permalink_url":"https://soundcloud.com/nobody/song"},
            {"title":"","user":{"username":"Ann/Bea"},"permalink_url":"https://soundcloud.com/duo/song"}
        ]""" }
        assertEquals("https://soundcloud.com/ann/song", find(MusicService.SOUNDCLOUD, annAndBea))
        assertEquals("https://soundcloud.com/ann/song", find(MusicService.SOUNDCLOUD, annAndBea.copy(type = ItemType.ALBUM)))
        assertNull(find(MusicService.SOUNDCLOUD, MusicMetadata("Other", "", ItemType.ARTIST)))
    }

    @Test
    fun soundCloudCreditsThePublishedArtistEvenWhenALabelUploadsIt() {
        soundCloud { """[
            {"title":"Song","user":{"username":"Ann"},"permalink_url":"https://soundcloud.com/ann/song"},
            {"title":"Song","user":{"username":"Label","verified":true},"publisher_metadata":{"artist":"Ann/Bea"},"permalink_url":"https://soundcloud.com/label/song"}
        ]""" }
        assertEquals("https://soundcloud.com/label/song", find(MusicService.SOUNDCLOUD, annAndBea))
    }

    @Test
    fun bandCreditOnAudiomackBelongsToTheBand() {
        respond("""{"results":[
            {"title":"Back In Black","artist":"DC","url_slug":"song","uploader":{"name":"DC","url_slug":"dc"}},
            {"title":"Back In Black","artist":"AC/DC","url_slug":"song","uploader":{"name":"AC/DC","url_slug":"acdc"}}
        ]}""")
        assertEquals("https://audiomack.com/acdc/song/song", find(MusicService.AUDIOMACK, backInBlack))
    }

    @Test
    fun audiomackNeedsBothSlugsForAnUploadToProveAGroupName() {
        fun opens(artist: String, track: String): String? {
            respond("""{"results":[
                {"title":"Song","artist":"Ann","url_slug":"song","uploader":{"name":"Ann","url_slug":"ann"}},
                {"title":"Song","artist":"Ann/Bea","url_slug":"$track","uploader":{"name":"Ann/Bea","url_slug":"$artist"}}
            ]}""")
            return find(MusicService.AUDIOMACK, annAndBea)
        }
        assertEquals("https://audiomack.com/ann/song/song", opens("", "song"))
        assertEquals("https://audiomack.com/ann/song/song", opens("duo", ""))
        assertEquals("https://audiomack.com/duo/song/song", opens("duo", "song"))
    }

    @Test
    fun bandCreditOnBandcampBelongsToTheBand() {
        fun page(name: String, host: String) =
            """{"name":"Back In Black","band_name":"$name","item_url_root":"https://$host.bandcamp.com","item_url_path":"https://$host.bandcamp.com/track/song"}"""
        respond("""{"auto":{"results":[${page("DC", "dc")},${page("AC/DC", "acdc")}]}}""")
        assertEquals("https://acdc.bandcamp.com/track/song", find(MusicService.BANDCAMP, backInBlack))
    }

    @Test
    fun aNullInAnAnswerIsNothing() {
        fun youTube(row: String, id: String) = respond(youTubeMusicPage(row.replace("\"$id\"", "null"), row.replace(id, "another0000")))
        youTube(youTubeMusicRow("Song", "Band • Hits • 3:00", videoId = "song0000000"), "song0000000")
        assertEquals("https://music.youtube.com/watch?v=another0000", find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band")))
        youTube(youTubeMusicRow("Hits", "Album • Band • 2020", browseId = "MPREb_abc"), "MPREb_abc")
        assertEquals("https://music.youtube.com/browse/another0000", find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Hits", "Band", ItemType.ALBUM)))
        for (slugs in listOf(""""url_slug":null,"uploader":{"name":"Band","url_slug":"band"}""", """"url_slug":"song","uploader":{"name":"Band","url_slug":null}""")) {
            respond("""{"results":[{"title":"Song","artist":"Band",$slugs}]}""")
            assertNull(slugs, find(MusicService.AUDIOMACK, MusicMetadata("Song", "Band")))
        }
        respond("""{"auto":{"results":[{"name":"Ann","band_name":null,"item_url_root":"https://ann.bandcamp.com","item_url_path":"https://ann.bandcamp.com/track/song"}]}}""")
        assertEquals("https://ann.bandcamp.com/track/song", find(MusicService.BANDCAMP, MusicMetadata("Ann", "Ann")))
        respond("""{"data":[{"title":null,"name":"Band","link":"https://www.deezer.com/artist/1"}]}""")
        assertEquals("https://www.deezer.com/artist/1", find(MusicService.DEEZER, MusicMetadata("Band", "", ItemType.ARTIST)))
    }

    @Test
    fun aBandcampSongCanBeNamedForItsArtistWhenTheBandNameIsMissing() {
        respond("""{"auto":{"results":[{"name":"Ann","item_url_root":"https://ann.bandcamp.com","item_url_path":"https://ann.bandcamp.com/track/song"}]}}""")
        assertEquals("https://ann.bandcamp.com/track/song", find(MusicService.BANDCAMP, MusicMetadata("Ann", "Ann")))
    }

    @Test
    fun onlyAnOpeningBandcampPageCanProveAGroupName() {
        fun opens(url: String): String? {
            respond("""{"auto":{"results":[
                {"name":"Song","band_name":"Ann","item_url_root":"https://ann.bandcamp.com","item_url_path":"https://ann.bandcamp.com/track/song"},
                {"name":"Song","band_name":"Ann/Bea","item_url_root":"https://annbea.bandcamp.com","item_url_path":"$url"}
            ]}}""")
            return find(MusicService.BANDCAMP, annAndBea)
        }
        val duo = "https://annbea.bandcamp.com/track/song"
        assertEquals(duo, opens(duo))
        assertEquals("https://ann.bandcamp.com/track/song", opens(""))
    }

    @Test
    fun bandCreditOnQobuzBelongsToTheBand() {
        respond(qobuzItem("Back In Black", "DC • Back In Black", "1", "a1") + qobuzItem("Back In Black", "AC/DC • Back In Black", "2", "a2"))
        assertEquals("https://play.qobuz.com/track/2", find(MusicService.QOBUZ, backInBlack))
        assertEquals("https://play.qobuz.com/album/a2", find(MusicService.QOBUZ, backInBlack.copy(type = ItemType.ALBUM)))
    }

    @Test
    fun bandCreditOnPrestoAlreadyRequiresTheWholeLead() {
        respond(prestoPage("""{"title":"Back In Black","artists":"DC","prestoCode":1}""", """{"title":"Back In Black","artists":"AC/DC","prestoCode":2}"""))
        assertEquals("https://streaming.prestomusic.com/album/2", find(MusicService.PRESTO_MUSIC, backInBlack.copy(type = ItemType.ALBUM)))
    }

    @Test
    fun bandCreditAlsoDecidesBetweenRowsInAnotherScript() {
        val other = youTubeMusicRow("ソング", "DC • Album • 3:00", videoId = "other000000")
        val band = youTubeMusicRow("ソング", "AC/DC • Album • 3:00", videoId = "group000000")
        namesAndTabs(
            songs = listOf(other, band),
            apple = mapOf("US" to appleSong("Song", "DC", 192_000) + "," + appleSong("Song", "AC/DC", 180_000, id = 8)),
            elsewhere = mapOf("JP" to appleSong("ソング", "AC/DC", 180_000, id = 8))
        )
        val wanted = MusicMetadata("Song", "AC/DC")
        assertEquals("https://music.youtube.com/watch?v=group000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, wanted) })
    }

    @Test
    fun bandCreditTakesTheGroupsLengthFromDeezer() {
        val band = youTubeMusicRow("ソング", "AC/DC • Album • 3:00", videoId = "group000000")
        val other = youTubeMusicRow("タイトル", "DC • Album • 3:30", videoId = "other000000")
        namesAndTabs(
            songs = listOf(other, band),
            deezer = """[{"title":"Song","artist":{"name":"DC"},"duration":210},{"title":"Song","artist":{"name":"AC/DC"},"duration":180}]"""
        )
        assertEquals("https://music.youtube.com/watch?v=group000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "AC/DC")) })
    }

    @Test
    fun deezerCanOnlyProveAGroupNameWithATimedRecording() {
        fun opens(duration: Int): String? {
            val fan = youTubeMusicRow("Song - Ann", "Fan • 1M views • 3:00", videoId = "fan00000000")
            namesAndTabs(videos = listOf(fan), deezer = """[
                {"title":"Song","artist":{"name":"Ann"},"duration":180},
                {"title":"Song","artist":{"name":"Ann/Bea"},"duration":$duration}
            ]""")
            return runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, annAndBea.copy(lengthMs = null)) }
        }
        assertEquals("https://music.youtube.com/watch?v=fan00000000", opens(0))
        assertNull(opens(210))
    }

    @Test
    fun aFanUploadMustNameTheWholeGroupAndHaveAKnownDuration() {
        fun opens(by: String, seconds: Int?): String? {
            val duration = seconds?.let { ""","duration":$it""" }.orEmpty()
            val fan = youTubeMusicRow("Song - $by", "Fan • 1M views • 3:00", videoId = "fan00000000")
            namesAndTabs(videos = listOf(fan), deezer = """[{"title":"Song"},{"title":"Song","artist":{"name":"AC/DC"}$duration}]""")
            return runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "AC/DC")) }
        }
        assertNull(opens("DC", 180))
        assertNull(opens("AC/DC", null))
        assertEquals("https://music.youtube.com/watch?v=fan00000000", opens("AC/DC", 180))
    }

    @Test
    fun bandCreditOnOtherServicesCanAlsoBeProvedByTheirResults() {
        val solo = "Ann • Album"
        val duo = "Ann/Bea • Album"
        respond(qobuzItem("Song", solo, "1") + qobuzItem("Song", duo, "2"))
        assertEquals("https://play.qobuz.com/track/2", find(MusicService.QOBUZ, annAndBea))
        respond(qobuzItem("Song", solo, "1"))
        assertEquals("https://play.qobuz.com/track/1", find(MusicService.QOBUZ, annAndBea))
    }

    private val backInBlack = MusicMetadata("Back In Black", "AC/DC")

    @Test
    fun aSongByAcDcIsTakenOverAnEarlierSongByDcOnApple() {
        respond(
            """{"results":[
                {"trackName":"Back In Black","artistName":"DC","trackViewUrl":"https://music.apple.com/dc"},
                {"trackName":"Back In Black","artistName":"AC/DC","trackViewUrl":"https://music.apple.com/acdc"}
            ]}"""
        )
        assertEquals("https://music.apple.com/acdc", find(MusicService.APPLE_MUSIC, backInBlack))
    }

    @Test
    fun aSongByAcDcIsTakenOverAnEarlierSongByDcOnDeezer() {
        respond(
            """{"data":[{"title":"Back In Black","link":"https://www.deezer.com/track/1","artist":{"name":"DC"}},
                {"title":"Back In Black","link":"https://www.deezer.com/track/2","artist":{"name":"AC/DC"}}]}"""
        )
        assertEquals("https://www.deezer.com/track/2", find(MusicService.DEEZER, backInBlack))
        // Another song by DC is neither's.
        respond("""{"data":[{"title":"Another Song","link":"https://www.deezer.com/track/1","artist":{"name":"DC"}}]}""")
        assertNull(find(MusicService.DEEZER, backInBlack))
    }

    @Test
    fun aSongByAcDcIsTakenOverAnEarlierSongByDcOnSpotify() {
        val dc = "1dcAAAAAAAAAAAAAAAAAAA"
        val band = "2acdcBBBBBBBBBBBBBBBBB"
        spotifyKnows(listOf(dc, band), mapOf(dc to spotifyPage("Back In Black", "DC · Album · Song · 1990", 255), band to spotifyPage("Back In Black", "AC/DC · Back In Black · Song · 1980", 255)))
        assertEquals("https://open.spotify.com/track/$band", find(MusicService.SPOTIFY, backInBlack))
    }

    @Test
    fun aCopyByAcDcIsTakenOverAMorePlayedCopyByDcOnTidal() {
        // TIDAL's copies under the code Deezer gives, the "DC"'s most played.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.queryParameter("isrc") == null) {
                    """{"data":[{"title":"Back In Black","artist":{"name":"AC/DC"},"isrc":"AU0000000001","duration":255}]}"""
                } else {
                    """{"items":[{"id":1,"title":"Back In Black","artists":[{"name":"DC"}],"duration":255,"popularity":90},
                        {"id":2,"title":"Back In Black","artists":[{"name":"AC/DC"}],"duration":255,"popularity":10}]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/2", find(MusicService.TIDAL, backInBlack))
    }

    @Test
    fun aBandNamedInSignsIsToldByThemOnTidal() {
        for ((artist, credit, isIt) in listOf(
            Triple("!!!", "!!!", true), Triple("!!!", "！！！", true), Triple("!!!", "???", false), Triple("!!!", "Band", false),
            Triple("Band", "!!!", false),
        )) {
            fake.handler = { request ->
                FakeSpotify.html(
                    request,
                    if (request.url.host == "api.deezer.com") {
                        """{"data":[{"title":"Song","artist":{"name":"$artist"},"isrc":"GB0000000001","duration":255}]}"""
                    } else {
                        """{"items":[{"id":2,"title":"Song","artists":[{"name":"$credit"}],"duration":255}]}"""
                    }
                )
            }
            // By the code the link names, and by the one its name has on Deezer.
            for (isrc in listOf("GB0000000001", null)) {
                val link = MusicMetadata("Song", artist, lengthMs = 255_000, isrc = isrc)
                assertEquals("$artist $credit", if (isIt) "https://tidal.com/browse/track/2" else null, find(MusicService.TIDAL, link))
            }
        }
    }

    /** With all of a duet's artists, Deezer lists covers of it alone, as for "Die With A Smile" by Lady Gaga and Bruno Mars. */
    @Test
    fun aDuetDeezerListsOnlyCoversOfIsAskedForByItsFirstArtist() {
        fun song(id: Int, artist: String) = """{"id":$id,"title":"Song","artist":{"name":"$artist"},"artists":[{"name":"$artist"}],
            "duration":240,"isrc":"X$id","link":"https://www.deezer.com/track/$id"}"""
        fun check(
            credit: String, byAll: String, byLead: String?, searches: Int?,
            link: MusicMetadata = MusicMetadata("Song", credit, lengthMs = 240_000), expected: (String) -> ExactMatcher.Match
        ) {
            for ((service, page) in listOf(MusicService.DEEZER to "https://www.deezer.com/track", MusicService.TIDAL to "https://tidal.com/browse/track")) {
                val asked = mutableListOf<String>()
                fake.handler = { request ->
                    val query = request.url.queryParameter("q")
                    query?.let(asked::add)
                    FakeSpotify.html(request, when {
                        request.url.host == "api.tidal.com" -> """{"items":[${if (request.url.queryParameter("isrc") == "X1") song(1, byAll) else song(2, byLead.orEmpty())}]}"""
                        query != "Song Ann" || credit == "Ann" -> """{"data":[${song(1, byAll)}]}"""
                        byLead == null -> """{"error":{"code":700}}"""
                        else -> """{"data":[${song(2, byLead)}]}"""
                    })
                }
                val found = runBlocking { ExactMatcher(fake.client(), "US").lookFor(service, link) }
                assertEquals("$service $credit $byAll $byLead", expected(page), found)
                searches?.let { assertEquals("$service $credit $byAll $byLead", it, asked.size) }
            }
        }
        check("Ann, Bea", "Karaoke Hits", "Ann", searches = 2) { ExactMatcher.Match.Found("$it/2") }
        // Found at once, by one artist, or not even by the first, there's no more to ask, or to open.
        check("Ann, Bea", "Bea", "Ann", searches = 1) { ExactMatcher.Match.Found("$it/1") }
        check("Ann", "Karaoke Hits", "Ann", searches = 1) { ExactMatcher.Match.Missing }
        check("Ann, Bea", "Karaoke Hits", "Dan", searches = 2) { ExactMatcher.Match.Missing }
        // An orchestra plays it with other conductors too.
        check("Ann, Bea", "Karaoke Hits", "Ann, Dan", searches = 2) { ExactMatcher.Match.Missing }
        check("Ann, Bea", "Karaoke Hits", "Ann, Bea", searches = 2) { ExactMatcher.Match.Found("$it/2") }
        for ((lengthMs, searches, isIt) in listOf(Triple(243_000L, 2, true), Triple(243_001L, 2, false), Triple(null, 1, false))) {
            check("Ann, Bea", "Karaoke Hits", "Ann", searches, MusicMetadata("Song", "Ann, Bea", lengthMs = lengthMs)) {
                if (isIt) ExactMatcher.Match.Found("$it/2") else ExactMatcher.Match.Missing
            }
        }
        // Deezer failing isn't its having nothing.
        check("Ann, Bea", "Karaoke Hits", null, searches = null) { ExactMatcher.Match.Failed }
    }

    /** Deezer writes a remaster after an album's name with nothing between them. */
    @Test
    fun anAlbumRemasteredIsTheAlbum() {
        for ((title, name, isIt) in listOf(
            Triple("Hits", "Hits Remastered", true), Triple("Hits Remasterizado 2007", "Hits", true),
            Triple("Hits Remastered", "Hits Remastered", true), Triple("Hits Remastered", "Hits (2007 Remaster)", true),
            Triple("Hits (Live)", "Hits Remastered", false), Triple("Hits", "Hits Remixed", false), Triple("÷ Remastered", "+", false),
        )) {
            val page = "https://music.apple.com/us/album/1"
            respond("""{"results":[{"collectionName":"$name","artistName":"Band","collectionViewUrl":"$page"}]}""")
            assertEquals("$title $name", page.takeIf { isIt }, find(MusicService.APPLE_MUSIC, MusicMetadata(title, "Band", type = ItemType.ALBUM)))
        }
        respond("""{"results":[{"trackName":"Hits Remastered","artistName":"Band","trackViewUrl":"https://music.apple.com/us/song/1"}]}""")
        assertNull(find(MusicService.APPLE_MUSIC, MusicMetadata("Hits", "Band")))
    }

    /**
     * Apple says after an album's edition how it was mixed, or that it's live. Only one without its singer, or its band, is another, or
     * one recorded anew.
     */
    @Test
    fun anAlbumIsTheSameWithAllAStoreSaysOfIt() {
        val abbey = "Abbey Road (Super Deluxe Edition)"
        for ((title, name, isIt) in listOf(
            Triple(abbey, "$abbey [2019 Remix & Remaster]", true),
            Triple("The Beatles (White Album / Super Deluxe)", "The Beatles (White Album) [Super Deluxe] [2018 Mix]", true),
            Triple("MTV Unplugged In New York (25th Anniversary)", "MTV Unplugged In New York (25th Anniversary) [Live Acoustic]", true),
            Triple("At San Quentin (Legacy Edition)", "At San Quentin (Legacy Edition) [Live]", true),
            Triple("Hits (Live)", "Hits (Live) [Acoustic]", true),
            Triple(abbey, "$abbey [Instrumental]", false), Triple("Hits (Live)", "Hits (Live) [Karaoke]", false),
            Triple("Hits (Instrumental)", "Hits (Instrumental) [Deluxe]", true),
            Triple("1989 (Deluxe)", "1989 (Taylor's Version) [Deluxe]", false), Triple("1989 (Deluxe)", "1989 (Taylor’s version) [Deluxe]", false),
            Triple("1989 (Taylor's Version)", "1989 (Taylor’s Version) [Deluxe]", true),
        )) {
            val page = "https://music.apple.com/us/album/1"
            respond("""{"results":[{"collectionName":"$name","artistName":"Band","collectionViewUrl":"$page"}]}""")
            assertEquals("$title $name", page.takeIf { isIt }, find(MusicService.APPLE_MUSIC, MusicMetadata(title, "Band", type = ItemType.ALBUM)))
        }
        respond("""{"results":[{"trackName":"$abbey [2019 Remix & Remaster]","artistName":"Band","trackViewUrl":"https://music.apple.com/us/song/1"}]}""")
        assertNull(find(MusicService.APPLE_MUSIC, MusicMetadata(abbey, "Band")))
    }

    /** Apple lists Nirvana's larger edition first in some countries, and both say all that Deezer's name does. */
    @Test
    fun anAlbumOpensTheEditionThatSaysTheLeastMoreThanTheLink() {
        val (larger, own) = "In Utero (20th Anniversary Super Deluxe Edition)" to "In Utero (20th Anniversary Deluxe Edition)"
        val album = MusicMetadata("In Utero (Deluxe Edition)", "Nirvana", type = ItemType.ALBUM)
        fun page(at: Int) = "https://music.apple.com/us/album/$at"
        fun onApple(link: MusicMetadata, vararg names: String): String? {
            respond(names.withIndex().joinToString(",", """{"results":[""", "]}") { (at, name) ->
                """{"collectionName":"$name","artistName":"Nirvana","collectionViewUrl":"${page(at)}"}"""
            })
            return find(MusicService.APPLE_MUSIC, link)
        }
        assertEquals(page(1), onApple(album, larger, own))
        assertEquals(page(2), onApple(album, larger, own, album.title))
        // A remaster says no more of an album than its name does, and of two of one name the store's first opens.
        assertEquals(page(0), onApple(album.copy(title = "In Utero"), "In Utero (Remastered)", "In Utero"))
        respond(youTubeMusicPage(
            youTubeMusicRow(larger, "Album • Nirvana • 2013", browseId = "MPREb_larger"), youTubeMusicRow(own, "Album • Nirvana • 2013", browseId = "MPREb_own")
        ))
        assertEquals("https://music.youtube.com/browse/MPREb_own", find(MusicService.YOUTUBE_MUSIC, album))
    }

    /** As [anAlbumOpensTheEditionThatSaysTheLeastMoreThanTheLink], where anyone uploads, and where a store lists an album's songs. */
    @Test
    fun anAlbumsClosestEditionOpensOnBandcampAudiomackAndQobuz() {
        val names = listOf("In Utero (20th Anniversary Super Deluxe Edition)", "In Utero (20th Anniversary Deluxe Edition)")
        val album = MusicMetadata("In Utero (Deluxe Edition)", "Nirvana", type = ItemType.ALBUM)
        fun rows(row: (Int, String) -> String) = names.mapIndexed(row).joinToString(",")
        respond("""{"auto":{"results":[${rows { at, name ->
            """{"type":"a","name":"$name","band_name":"Nirvana","item_url_root":"https://nirvana.bandcamp.com","item_url_path":"https://nirvana.bandcamp.com/album/$at"}"""
        }}]}}""")
        assertEquals("https://nirvana.bandcamp.com/album/1", find(MusicService.BANDCAMP, album))
        respond("""{"results":[${rows { at, name ->
            """{"title":"$name","artist":"Nirvana","url_slug":"$at","uploader":{"name":"Nirvana","url_slug":"nirvana"}}"""
        }}]}""")
        assertEquals("https://audiomack.com/nirvana/album/1", find(MusicService.AUDIOMACK, album))
        respond("<ul>${rows { at, name -> qobuzItem("Dumb", "Nirvana • $name", "$at", "album$at") }}</ul>")
        assertEquals("https://play.qobuz.com/album/album1", find(MusicService.QOBUZ, album))
    }

    @Test
    fun aSongByEitherOfTwoArtistsIsTakenOnAppleDeezerSpotifyAndTidalWhereNoneIsByBoth() {
        // Issue #1474: "川村ミナ/青空バンド" credits two artists, and no song by all of it says otherwise.
        val two = MusicMetadata("Song", "川村ミナ/青空バンド")
        respond("""{"results":[{"trackName":"Song","artistName":"青空バンド","trackViewUrl":"https://music.apple.com/sora"}]}""")
        assertEquals("https://music.apple.com/sora", find(MusicService.APPLE_MUSIC, two))
        respond("""{"data":[{"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"川村ミナ"}}]}""")
        assertEquals("https://www.deezer.com/track/1", find(MusicService.DEEZER, two))
        val mina = "1minaAAAAAAAAAAAAAAAAA"
        spotifyKnows(listOf(mina), mapOf(mina to spotifyPage("Song", "川村ミナ · Album · Song · 1990", 200)))
        assertEquals("https://open.spotify.com/track/$mina", find(MusicService.SPOTIFY, two))
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.queryParameter("isrc") == null) {
                    """{"data":[{"title":"Song","artist":{"name":"川村ミナ"},"isrc":"JP0000000001","duration":200}]}"""
                } else {
                    """{"items":[{"id":3,"title":"Song","artists":[{"name":"青空バンド"}],"duration":200,"popularity":10}]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/3", find(MusicService.TIDAL, two))
    }

    /** A 3:00 link to "Song" by "Ann/Bea", where each service has it by "Ann" at 3:00, and by "Ann/Bea" too, but at 4:00. */
    private val annAndBea = MusicMetadata("Song", "Ann/Bea", lengthMs = 180_000)

    @Test
    fun aSongByAllOfTheCreditAtAnotherLengthSaysNothingOfItOnApple() {
        // A 4:00 song isn't the 3:00 link's, so its credit can't rule out the song that is.
        respond(
            """{"results":[
                {"trackName":"Song","artistName":"Ann","trackTimeMillis":180000,"trackViewUrl":"https://music.apple.com/ann"},
                {"trackName":"Song","artistName":"Ann/Bea","trackTimeMillis":240000,"trackViewUrl":"https://music.apple.com/both"}
            ]}"""
        )
        assertEquals("https://music.apple.com/ann", find(MusicService.APPLE_MUSIC, annAndBea))
    }

    @Test
    fun aSongByAllOfTheCreditAtAnotherLengthSaysNothingOfItOnDeezer() {
        respond(
            """{"data":[{"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"Ann"},"duration":180},
                {"title":"Song","link":"https://www.deezer.com/track/2","artist":{"name":"Ann/Bea"},"duration":240}]}"""
        )
        assertEquals("https://www.deezer.com/track/1", find(MusicService.DEEZER, annAndBea))
    }

    @Test
    fun aSongByAllOfTheCreditAtAnotherLengthSaysNothingOfItOnSpotify() {
        val ann = "1annAAAAAAAAAAAAAAAAAA"
        val both = "2bothBBBBBBBBBBBBBBBBB"
        spotifyKnows(listOf(ann, both), mapOf(ann to spotifyPage("Song", "Ann · Album · Song · 1990", 180), both to spotifyPage("Song", "Ann/Bea · Album · Song · 1990", 240)))
        assertEquals("https://open.spotify.com/track/$ann", find(MusicService.SPOTIFY, annAndBea))
    }

    @Test
    fun aSongByAllOfTheCreditAtAnotherLengthSaysNothingOfItOnTidal() {
        // Deezer's songs give the codes TIDAL is asked for: the 4:00 one can't rule out the 3:00 one's.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                when (request.url.queryParameter("isrc")) {
                    null -> """{"data":[{"title":"Song","artist":{"name":"Ann"},"isrc":"XX0000000001","duration":180},
                        {"title":"Song","artist":{"name":"Ann/Bea"},"isrc":"XX0000000002","duration":240}]}"""
                    "XX0000000001" -> """{"items":[{"id":1,"title":"Song","artists":[{"name":"Ann"}],"duration":180,"popularity":10}]}"""
                    else -> """{"items":[{"id":2,"title":"Song","artists":[{"name":"Ann/Bea"}],"duration":240,"popularity":90}]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/1", find(MusicService.TIDAL, annAndBea))
    }

    @Test
    fun aCopyByAllOfTheCreditAtAnotherLengthSaysNothingOfItOnTidal() {
        // Deezer credits the song to "Ann" only; TIDAL has a 4:00 copy by "Ann/Bea" under the same code.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.queryParameter("isrc") == null) {
                    """{"data":[{"title":"Song","artist":{"name":"Ann"},"isrc":"XX0000000001","duration":180}]}"""
                } else {
                    """{"items":[{"id":1,"title":"Song","artists":[{"name":"Ann"}],"duration":180,"popularity":10},
                        {"id":2,"title":"Song","artists":[{"name":"Ann/Bea"}],"duration":240,"popularity":90}]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/1", find(MusicService.TIDAL, annAndBea))
    }

    @Test
    fun aRowByAllOfTheCreditAtAnotherLengthSaysNothingOfItOnYouTubeMusic() {
        val ann = youTubeMusicRow("Song", "Ann • Album • 3:00", videoId = "ann00000000")
        val both = youTubeMusicRow("Song", "Ann/Bea • Album • 4:00", videoId = "both0000000")
        namesAndTabs(songs = listOf(ann, both))
        assertEquals("https://music.youtube.com/watch?v=ann00000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, annAndBea) })
    }

    @Test
    fun aRowByAllOfTheCreditThatIsAnotherVersionOrCantPlaySaysNothingOfItOnYouTubeMusic() {
        // Its live take, its disco mix, or a row with nothing to play is no row that opens.
        val ann = youTubeMusicRow("Song", "Ann • Album • 3:00", videoId = "ann00000000")
        for (both in listOf(
            youTubeMusicRow("Song (Live)", "Ann/Bea • Album • 3:00", videoId = "both0000000"),
            youTubeMusicRow("Song (Disco Version)", "Ann/Bea • Album • 3:30", videoId = "both0000000"),
            youTubeMusicRow("Song", "Ann/Bea • Album • 3:00", browseId = "MPREb_both")
        )) {
            namesAndTabs(songs = listOf(ann, both))
            assertEquals(both, "https://music.youtube.com/watch?v=ann00000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, annAndBea) })
        }
    }

    @Test
    fun anAppleSongByAllOfTheCreditAtAnotherLengthSaysNothingOfTheNamesFound() {
        // YouTube Music has the song only by its Japanese name, which Japan's store gives; Apple's US store has it by "Ann",
        // and by "Ann/Bea" at 4:00, which isn't the link's take.
        val row = youTubeMusicRow("ソング", "Ann • Album • 3:00", videoId = "ann00000000")
        namesAndTabs(
            songs = listOf(row),
            apple = mapOf("US" to appleSong("Song", "Ann", 180_000) + "," + appleSong("Song", "Ann/Bea", 240_000, id = 8)),
            elsewhere = mapOf("JP" to appleSong("ソング", "Ann", 180_000))
        )
        assertEquals("https://music.youtube.com/watch?v=ann00000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, annAndBea) })
    }

    @Test
    fun aSongByAllOfTheCreditWithNoLinkSaysNothingOfItOnApple() {
        // A song there's no link to can't open, so it can't rule out the one that can.
        respond(
            """{"results":[
                {"trackName":"Song","artistName":"Ann","trackTimeMillis":180000,"trackViewUrl":"https://music.apple.com/ann"},
                {"trackName":"Song","artistName":"Ann/Bea","trackTimeMillis":180000}
            ]}"""
        )
        assertEquals("https://music.apple.com/ann", find(MusicService.APPLE_MUSIC, annAndBea))
    }

    @Test
    fun aSongByAllOfTheCreditWithNoLinkSaysNothingOfItOnDeezer() {
        respond(
            """{"data":[{"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"Ann"},"duration":180},
                {"title":"Song","artist":{"name":"Ann/Bea"},"duration":180}]}"""
        )
        assertEquals("https://www.deezer.com/track/1", find(MusicService.DEEZER, annAndBea))
    }

    @Test
    fun aSongByAllOfTheCreditWithNoLinkSaysNothingOfItOnSpotify() {
        // Among the most played songs of the credit's first artist, which ListenBrainz doesn't know yet.
        val ann = "1annAAAAAAAAAAAAAAAAAA"
        fake.handler = { request ->
            when (request.url.host) {
                "labs.api.listenbrainz.org" -> FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
                else -> FakeSpotify.html(
                    request,
                    """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[""" +
                        """{"title":"Song","subtitle":"Ann","uri":"spotify:track:$ann","duration":180000},""" +
                        """{"title":"Song","subtitle":"Ann/Bea","uri":"","duration":180000}]}}}}}}</script>"""
                )
            }
        }
        val matcher = ExactMatcher(fake.client(), "AR", spotifyArtist = { name -> "6hp2uD84OrQ3u3ukmTjLz2".takeIf { name == "Ann" } })
        assertEquals("https://open.spotify.com/track/$ann", runBlocking { matcher.find(MusicService.SPOTIFY, annAndBea) })
    }

    @Test
    fun aSongByAllOfTheCreditWithNoCodeSaysNothingOfItOnTidal() {
        // TIDAL is asked by the code of Deezer's song: one with none finds nothing there, so it can't rule out one that does.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.queryParameter("isrc") == null) {
                    """{"data":[{"title":"Song","artist":{"name":"Ann"},"isrc":"XX0000000001","duration":180},
                        {"title":"Song","artist":{"name":"Ann/Bea"},"duration":180}]}"""
                } else {
                    """{"items":[{"id":1,"title":"Song","artists":[{"name":"Ann"}],"duration":180,"popularity":10}]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/1", find(MusicService.TIDAL, annAndBea))
    }

    @Test
    fun aRowByAllOfTheCreditOnADiscoAlbumSaysNothingOfItOnYouTubeMusic() {
        // With no length to tell, a row on a disco mix's album isn't opened for a link that doesn't ask for one.
        val song = MusicMetadata("Song", "Ann/Bea")
        val ann = youTubeMusicRow("Song", "Ann • Album • 3:00", videoId = "ann00000000")
        val disco = youTubeMusicRow("Song", "Ann/Bea • Album (Disco Version) • 3:00", videoId = "both0000000")
        namesAndTabs(songs = listOf(ann, disco))
        assertEquals("https://music.youtube.com/watch?v=ann00000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aRowByAllOfTheCreditOnALiveAlbumOpensWhereItsTheOnlyOne() {
        // A plain title on a live album is a row the pick opens, so it's a row that can say the credit is one name.
        val song = MusicMetadata("Song", "Ann/Bea")
        namesAndTabs(songs = listOf(youTubeMusicRow("Song", "Ann/Bea • Live at the Hall • 3:00", videoId = "both0000000")))
        assertEquals("https://music.youtube.com/watch?v=both0000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, song) })
    }

    @Test
    fun aHalfNameRuledOutByAllOfTheCreditIsntTakenBackFromApple() {
        // YouTube Music's rows by "AC/DC" rule out the "DC"'s, but disagree on the recording. Apple has only the "DC"'s song:
        // its loose search mustn't make "DC" a name of the link's, and open the row the rule ruled out. Then the first row by
        // "AC/DC" as long as the link opens.
        val link = MusicMetadata("Song", "AC/DC", lengthMs = 180_000)
        val dc = youTubeMusicRow("Song", "DC • Hits • 3:00", videoId = "dc000000000")
        val short = youTubeMusicRow("Song", "AC/DC • Album One • 2:53", videoId = "acdc1000000")
        val long = youTubeMusicRow("Song", "AC/DC • Album Two • 3:07", videoId = "acdc2000000")
        namesAndTabs(songs = listOf(dc, short, long), apple = mapOf("US" to appleSong("Song", "DC", 180_000)))
        assertEquals("https://music.youtube.com/watch?v=acdc1000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, link) })
    }

    @Test
    fun aSongByPartOfTheCreditIsntTakenFromAppleOnceAllOfItIsKnown() {
        // YouTube Music's rows by "Ann/Bea" say it's one name, but disagree on the recording. Apple has only a "Bea" song
        // whose name holds the song's: its loose search mustn't make "Bea" and that name the link's, and open the "Bea" row.
        val link = MusicMetadata("Blue Moon Tonight", "Ann/Bea", lengthMs = 180_000)
        val short = youTubeMusicRow("Blue Moon Tonight", "Ann/Bea • Album One • 2:53", videoId = "both1000000")
        val long = youTubeMusicRow("Blue Moon Tonight", "Ann/Bea • Album Two • 3:07", videoId = "both2000000")
        val bea = youTubeMusicRow("Blue Moon Tonight Extra", "Bea • Hits • 3:00", videoId = "bea00000000")
        namesAndTabs(songs = listOf(bea, short, long), apple = mapOf("US" to appleSong("Blue Moon Tonight Extra", "Bea", 180_000)))
        assertEquals("https://music.youtube.com/watch?v=both1000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, link) })
    }

    @Test
    fun aCopyByAcDcUnderOneCodeRulesOutACopyByDcUnderAnother() {
        // Deezer gives two codes for the song; TIDAL has the "AC/DC"'s copy under the first, and a more played "DC"'s under the second.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                when (request.url.queryParameter("isrc")) {
                    null -> """{"data":[{"title":"Back In Black","artist":{"name":"AC/DC"},"isrc":"AU0000000001","duration":255},
                        {"title":"Back In Black","artist":{"name":"AC/DC"},"isrc":"AU0000000002","duration":255}]}"""
                    "AU0000000001" -> """{"items":[{"id":2,"title":"Back In Black","artists":[{"name":"AC/DC"}],"duration":255,"popularity":10}]}"""
                    else -> """{"items":[{"id":1,"title":"Back In Black","artists":[{"name":"DC"}],"duration":255,"popularity":90}]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/2", find(MusicService.TIDAL, backInBlack))
    }

    /** "Back In Black" by "AC/DC", with the link's length: each service's songs are as long as it. */
    private val backInBlackTimed = backInBlack.copy(lengthMs = 255_000)

    @Test
    fun aSongByAcDcAsLongAsTheLinkRulesOutOneByDcOnApple() {
        // With the link's length known, a song as long says the credit is one name, as one of any length does without it.
        respond(
            """{"results":[
                {"trackName":"Back In Black","artistName":"DC","trackTimeMillis":255000,"trackViewUrl":"https://music.apple.com/dc"},
                {"trackName":"Back In Black","artistName":"AC/DC","trackTimeMillis":255000,"trackViewUrl":"https://music.apple.com/acdc"}
            ]}"""
        )
        assertEquals("https://music.apple.com/acdc", find(MusicService.APPLE_MUSIC, backInBlackTimed))
    }

    @Test
    fun aSongByAcDcAsLongAsTheLinkRulesOutOneByDcOnDeezer() {
        respond(
            """{"data":[{"title":"Back In Black","link":"https://www.deezer.com/track/1","artist":{"name":"DC"},"duration":255},
                {"title":"Back In Black","link":"https://www.deezer.com/track/2","artist":{"name":"AC/DC"},"duration":255}]}"""
        )
        assertEquals("https://www.deezer.com/track/2", find(MusicService.DEEZER, backInBlackTimed))
    }

    @Test
    fun aSongByAcDcAsLongAsTheLinkRulesOutOneByDcOnSpotify() {
        val dc = "1dcAAAAAAAAAAAAAAAAAAA"
        val band = "2acdcBBBBBBBBBBBBBBBBB"
        spotifyKnows(listOf(dc, band), mapOf(dc to spotifyPage("Back In Black", "DC · Album · Song · 1990", 255), band to spotifyPage("Back In Black", "AC/DC · Back In Black · Song · 1980", 255)))
        assertEquals("https://open.spotify.com/track/$band", find(MusicService.SPOTIFY, backInBlackTimed))
    }

    @Test
    fun aSongByAcDcAsLongAsTheLinkRulesOutOneByDcOnDeezerForTidal() {
        // Deezer's "AC/DC" song as long as the link says the "DC"'s code isn't the song's, though TIDAL's copy under the
        // "AC/DC" code is another length, and the "DC"'s copy is as long.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                when (request.url.queryParameter("isrc")) {
                    null -> """{"data":[{"title":"Back In Black","artist":{"name":"DC"},"isrc":"AU0000000001","duration":255},
                        {"title":"Back In Black","artist":{"name":"AC/DC"},"isrc":"AU0000000002","duration":255}]}"""
                    "AU0000000001" -> """{"items":[{"id":1,"title":"Back In Black","artists":[{"name":"DC"}],"duration":255,"popularity":90}]}"""
                    else -> """{"items":[{"id":2,"title":"Back In Black","artists":[{"name":"AC/DC"}],"duration":300,"popularity":10}]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/2", find(MusicService.TIDAL, backInBlackTimed))
    }

    @Test
    fun aCopyByAcDcAsLongAsTheLinkRulesOutOneByDcOnTidal() {
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.queryParameter("isrc") == null) {
                    """{"data":[{"title":"Back In Black","artist":{"name":"AC/DC"},"isrc":"AU0000000001","duration":255}]}"""
                } else {
                    """{"items":[{"id":1,"title":"Back In Black","artists":[{"name":"DC"}],"duration":255,"popularity":90},
                        {"id":2,"title":"Back In Black","artists":[{"name":"AC/DC"}],"duration":255,"popularity":10}]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/2", find(MusicService.TIDAL, backInBlackTimed))
    }

    @Test
    fun anAlbumByAcDcRulesOutOneByDcOnTidal() {
        // Deezer's albums give the barcodes TIDAL is asked for: the "DC"'s finds only its own, and the "AC/DC"'s finds a more
        // played "DC" album of the same name too.
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Hits","artist":{"name":"DC"}},{"id":2,"title":"Hits","artist":{"name":"AC/DC"}}]}"""
                "/album/1" -> """{"id":1,"upc":"100"}"""
                "/album/2" -> """{"id":2,"upc":"200"}"""
                else -> if (request.url.queryParameter("upc") == "100") """{"items":[{"id":7,"title":"Hits","artists":[{"name":"DC"}]}]}"""
                else """{"items":[{"id":9,"title":"Hits","artists":[{"name":"DC"}],"popularity":90},{"id":8,"title":"Hits","artists":[{"name":"AC/DC"}],"popularity":10}]}"""
            }
            FakeSpotify.html(request, body)
        }
        assertEquals("https://tidal.com/browse/album/8", find(MusicService.TIDAL, MusicMetadata("Hits", "AC/DC", ItemType.ALBUM)))
    }

    @Test
    fun theFirstSongByAllOfTheCreditThatOpensIsTakenOnApple() {
        // The last says the credit is one name, which rules out "Ann"'s; the first by all of it has no link to open.
        respond(
            """{"results":[
                {"trackName":"Song","artistName":"Ann","trackTimeMillis":180000,"trackViewUrl":"https://music.apple.com/ann"},
                {"trackName":"Song","artistName":"Ann/Bea","trackTimeMillis":180000},
                {"trackName":"Song","artistName":"Ann/Bea","trackTimeMillis":180000,"trackViewUrl":"https://music.apple.com/annbea"}
            ]}"""
        )
        assertEquals("https://music.apple.com/annbea", find(MusicService.APPLE_MUSIC, annAndBea))
    }

    @Test
    fun theFirstSongByAllOfTheCreditThatOpensIsTakenOnDeezer() {
        respond(
            """{"data":[{"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"Ann"},"duration":180},
                {"title":"Song","artist":{"name":"Ann/Bea"},"duration":180},
                {"title":"Song","link":"https://www.deezer.com/track/3","artist":{"name":"Ann/Bea"},"duration":180}]}"""
        )
        assertEquals("https://www.deezer.com/track/3", find(MusicService.DEEZER, annAndBea))
    }

    @Test
    fun theFirstSongByAllOfTheCreditThatOpensIsTakenOnSpotify() {
        // Among the most played songs of the credit's first artist, which ListenBrainz doesn't know yet.
        val ann = "1annAAAAAAAAAAAAAAAAAA"
        val both = "3bothCCCCCCCCCCCCCCCCC"
        fake.handler = { request ->
            when (request.url.host) {
                "labs.api.listenbrainz.org" -> FakeSpotify.html(request, """[{"spotify_track_ids":[]}]""")
                else -> FakeSpotify.html(
                    request,
                    """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[""" +
                        """{"title":"Song","subtitle":"Ann","uri":"spotify:track:$ann","duration":180000},""" +
                        """{"title":"Song","subtitle":"Ann/Bea","uri":"","duration":180000},""" +
                        """{"title":"Song","subtitle":"Ann/Bea","uri":"spotify:track:$both","duration":180000}]}}}}}}</script>"""
                )
            }
        }
        val matcher = ExactMatcher(fake.client(), "AR", spotifyArtist = { name -> "6hp2uD84OrQ3u3ukmTjLz2".takeIf { name == "Ann" } })
        assertEquals("https://open.spotify.com/track/$both", runBlocking { matcher.find(MusicService.SPOTIFY, annAndBea) })
    }

    @Test
    fun aSongTidalHasNoneOfUnderTheWholeCreditsCodeIsAskedUnderTheOther() {
        // Deezer credits one copy to "Ann" alone; TIDAL has nothing under the "Ann/Bea" copy's code, and the song under the other.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                when (request.url.queryParameter("isrc")) {
                    null -> """{"data":[{"title":"Song","artist":{"name":"Ann"},"isrc":"AU0000000001","duration":180},
                        {"title":"Song","artist":{"name":"Ann/Bea"},"isrc":"AU0000000002","duration":180}]}"""
                    "AU0000000001" -> """{"items":[{"id":1,"title":"Song","artists":[{"name":"Ann"},{"name":"Bea"}],"duration":180}]}"""
                    else -> """{"items":[]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/1", find(MusicService.TIDAL, annAndBea))
        assertEquals(listOf("AU0000000002", "AU0000000001"), fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("isrc") })
    }

    @Test
    fun aSongTidalHasNoneOfUnderTheWholeCreditsCodeIsntAskedForAgain() {
        // Both of Deezer's copies have one code: TIDAL is asked for it once.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                when (request.url.queryParameter("isrc")) {
                    null -> """{"data":[{"title":"Song","artist":{"name":"Ann"},"isrc":"AU0000000001","duration":180},
                        {"title":"Song","artist":{"name":"Ann/Bea"},"isrc":"AU0000000001","duration":180}]}"""
                    else -> """{"items":[]}"""
                }
            )
        }
        assertEquals(null, find(MusicService.TIDAL, annAndBea))
        assertEquals(listOf("AU0000000001"), fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("isrc") })
    }

    @Test
    fun aCopyByPartOfTheCreditIsntTakenFromTidalUnderAnotherCode() {
        // Deezer's "Ann/Bea" says the credit is one name: TIDAL's copy credited to "Bea" alone, under the code of Deezer's
        // "Bea", is hers, not the link's, though TIDAL has nothing under the "Ann/Bea" code.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                when (request.url.queryParameter("isrc")) {
                    null -> """{"data":[{"title":"Song","artist":{"name":"Ann/Bea"},"isrc":"AU0000000001","duration":180},
                        {"title":"Song","artist":{"name":"Bea"},"isrc":"AU0000000002","duration":180}]}"""
                    "AU0000000002" -> """{"items":[{"id":9,"title":"Song","artists":[{"name":"Bea"}],"duration":180}]}"""
                    else -> """{"items":[]}"""
                }
            )
        }
        assertEquals(null, find(MusicService.TIDAL, annAndBea))
    }

    @Test
    fun anAlbumByPartOfTheCreditIsntTakenFromTidalUnderAnotherBarcode() {
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Record","artist":{"name":"Ann/Bea"}},{"id":2,"title":"Record","artist":{"name":"Bea"}}]}"""
                "/album/1" -> """{"id":1,"upc":"100"}"""
                "/album/2" -> """{"id":2,"upc":"200"}"""
                else -> if (request.url.queryParameter("upc") == "200") """{"items":[{"id":7,"title":"Record","artists":[{"name":"Bea"}]}]}"""
                else """{"items":[]}"""
            }
            FakeSpotify.html(request, body)
        }
        assertEquals(null, find(MusicService.TIDAL, MusicMetadata("Record", "Ann/Bea", ItemType.ALBUM)))
    }

    @Test
    fun aCopyAsLongAsTheLinkUnderAnotherCodeIsTakenOverOneOfAnotherLength() {
        // TIDAL has nothing under the first "Ann/Bea" code, and only the extended mix under the second: the code Deezer
        // credits to "Ann" is asked too, as main asked all three, and its copy is as long as the link.
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                when (request.url.queryParameter("isrc")) {
                    null -> """{"data":[{"title":"Song","artist":{"name":"Ann/Bea"},"isrc":"AU0000000001","duration":180},
                        {"title":"Song","artist":{"name":"Ann/Bea"},"isrc":"AU0000000002","duration":270},
                        {"title":"Song","artist":{"name":"Ann"},"isrc":"AU0000000003","duration":180}]}"""
                    "AU0000000002" -> """{"items":[{"id":5,"title":"Song","artists":[{"name":"Ann"},{"name":"Bea"}],"duration":270,"popularity":90}]}"""
                    "AU0000000003" -> """{"items":[{"id":6,"title":"Song","artists":[{"name":"Ann"},{"name":"Bea"}],"duration":180,"popularity":10}]}"""
                    else -> """{"items":[]}"""
                }
            )
        }
        assertEquals("https://tidal.com/browse/track/6", find(MusicService.TIDAL, annAndBea))
    }

    @Test
    fun aRepeatedTidalBarcodeKeepsItsFirstRankEvenWhenTheLastAlbumAnswersFirst() {
        val lastAsked = CountDownLatch(1)
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Record","artist":{"name":"Band"}},
                    {"id":2,"title":"Record","artist":{"name":"Band"}},{"id":3,"title":"Record","artist":{"name":"Band"}}]}"""
                "/album/1" -> {
                    check(lastAsked.await(5, SECONDS))
                    """{"upc":"100"}"""
                }
                "/album/2" -> """{"upc":"200"}"""
                "/album/3" -> """{"upc":"100"}"""
                else -> {
                    val upc = request.url.queryParameter("upc")
                    if (upc == "100") lastAsked.countDown()
                    """{"items":[{"id":$upc,"title":"Record","artists":[{"name":"Band"}]}]}"""
                }
            }
            FakeSpotify.html(request, body)
        }
        assertEquals("https://tidal.com/browse/album/100", find(MusicService.TIDAL, MusicMetadata("Record", "Band", ItemType.ALBUM)))
        assertEquals(1, fake.requestedUrls.count { it.toHttpUrl().queryParameter("upc") == "100" })
    }

    @Test
    fun anAlbumsBarcodeIsAskedOfTidalOnce() {
        // Deezer's "Ann/Bea" album and its "Ann" one have one barcode, which TIDAL has nothing under: it's asked once.
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Record","artist":{"name":"Ann/Bea"}},{"id":2,"title":"Record","artist":{"name":"Ann"}}]}"""
                "/album/1", "/album/2" -> """{"upc":"100"}"""
                else -> """{"items":[]}"""
            }
            FakeSpotify.html(request, body)
        }
        assertEquals(null, find(MusicService.TIDAL, MusicMetadata("Record", "Ann/Bea", ItemType.ALBUM)))
        assertEquals(listOf("100"), fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("upc") })
    }

    @Test
    fun aDeezerSongAsLongAsTheLinkIsTakenOverAnEarlierOneOfAnotherLength() {
        // By "Ann", for an "Ann/Bea" link: neither is by all of the credit, so neither comes first for that.
        respond(
            """{"data":[{"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"Ann"},"duration":270},
                {"title":"Song","link":"https://www.deezer.com/track/2","artist":{"name":"Ann"},"duration":180}]}"""
        )
        assertEquals("https://www.deezer.com/track/2", find(MusicService.DEEZER, annAndBea))
    }

    /** TIDAL with [copies] under the codes they're keyed by, and nothing under others; Deezer with [songs]. */
    private fun tidalCopies(songs: String, copies: Map<String, String>) {
        fake.handler = { request ->
            FakeSpotify.html(request, request.url.queryParameter("isrc")?.let { """{"items":[${copies[it].orEmpty()}]}""" } ?: """{"data":[$songs]}""")
        }
    }

    private val cleanSong = """{"title":"Song","artist":{"name":"Band"},"duration":186,"explicit_lyrics":false,"isrc":"US0000000001"}"""
    private val explicitSong = """{"title":"Song","artist":{"name":"Band"},"duration":186,"explicit_lyrics":true,"isrc":"US0000000002"}"""
    private val cleanCopy = """{"id":1,"title":"Song","artists":[{"name":"Band"}],"duration":186,"explicit":false,"popularity":10}"""
    private val explicitCopy = """{"id":2,"title":"Song","artists":[{"name":"Band"}],"duration":186,"explicit":true,"popularity":90}"""

    private fun deezerSong(json: String) = requireNotNull(MetadataParsers.deezer(JSONObject(json), ItemType.TRACK))

    @Test
    fun aDeezerSongOpensItsOwnRecordingOnTidalWithoutSearchingByName() {
        tidalCopies("$explicitSong,$cleanSong", mapOf("US0000000001" to cleanCopy, "US0000000002" to explicitCopy))
        assertEquals("https://tidal.com/browse/track/1", find(MusicService.TIDAL, deezerSong(cleanSong)))
        assertEquals(listOf("US0000000001"), fake.requestedUrls.map { it.toHttpUrl().queryParameter("isrc") })
    }

    @Test
    fun aDeezerSongNeverOpensTheOtherEditionOnTidal() {
        tidalCopies("$explicitSong,$cleanSong", mapOf("US0000000001" to explicitCopy, "US0000000002" to explicitCopy))
        assertNull(find(MusicService.TIDAL, deezerSong(cleanSong)))
        assertEquals(1, fake.requestedUrls.count { it.toHttpUrl().queryParameter("isrc") == "US0000000001" })
    }

    @Test
    fun aMissingTidalRecordingCannotBeReplacedByAMuchLongerTake() {
        val longer = JSONObject(cleanCopy).put("duration", 300)
        val reissue = cleanSong.replace("US0000000001", "US0000000003")
        tidalCopies(reissue, mapOf("US0000000001" to "", "US0000000003" to longer.toString()))
        assertNull(find(MusicService.TIDAL, deezerSong(cleanSong)))
    }

    @Test
    fun aDeezerSongMissingOnTidalCanOpenAnotherReleaseOfItsEdition() {
        val reissue = cleanSong.replace("US0000000001", "US0000000003")
        val another = JSONObject(explicitCopy).put("isrc", "US0000000002").put("explicit", JSONObject.NULL)
        val longer = JSONObject(cleanCopy).put("id", 4).put("duration", 300)
        val copies = mapOf("US0000000001" to "$another,$longer", "US0000000002" to explicitCopy, "US0000000003" to "$explicitCopy,$cleanCopy")
        tidalCopies("$explicitSong,$cleanSong,$reissue", copies)
        assertEquals("https://tidal.com/browse/track/1", find(MusicService.TIDAL, deezerSong(cleanSong)))
        assertEquals(listOf("US0000000001", "US0000000003"), fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("isrc") })
        assertEquals("https://tidal.com/browse/track/1", find(MusicService.TIDAL, deezerSong(cleanSong).copy(isrc = null)))
    }

    /** By both of a duet's artists, Deezer can find only the clean song, and the explicit one by the first of them. */
    @Test
    fun aDuetsOtherEditionDoesNotEndTheLookForTheLinksOnTidal() {
        fun byAnn(song: String) = song.replace("Band", "Ann")
        fun byBoth(copy: String) = copy.replace("""{"name":"Band"}""", """{"name":"Ann"},{"name":"Bea"}""")
        fake.handler = { request ->
            FakeSpotify.html(request, when (request.url.queryParameter("isrc")) {
                "US0000000001" -> """{"items":[${byBoth(cleanCopy)}]}"""
                "US0000000002" -> """{"items":[${byBoth(explicitCopy)}]}"""
                else -> """{"data":[${byAnn(if ("Bea" in request.url.queryParameter("q").orEmpty()) cleanSong else explicitSong)}]}"""
            })
        }
        val duet = MusicMetadata("Song", "Ann, Bea", lengthMs = 186_000)
        for ((explicit, id) in listOf(true to 2, false to 1, null to 1)) {
            assertEquals("$explicit", "https://tidal.com/browse/track/$id", find(MusicService.TIDAL, duet.copy(explicit = explicit)))
        }
    }

    @Test
    fun tidalKeepsEachRecordingAndBadgeApartEvenWithoutALink() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            val matcher = ExactMatcher(fake.client(), "US", cache = cache)
            val clean = deezerSong(cleanSong)
            val other = clean.copy(isrc = "US0000000003")
            val explicit = clean.copy(explicit = true)
            val popular = JSONObject(cleanCopy).put("id", 3).put("popularity", 50)
            tidalCopies("", mapOf("US0000000001" to "$explicitCopy,$cleanCopy", "US0000000003" to "$cleanCopy,$popular"))
            repeat(2) {
                assertEquals("https://tidal.com/browse/track/1", matcher.find(MusicService.TIDAL, clean))
                assertEquals("https://tidal.com/browse/track/3", matcher.find(MusicService.TIDAL, other))
                assertEquals("https://tidal.com/browse/track/2", matcher.find(MusicService.TIDAL, explicit))
            }
            assertEquals(3, fake.requestedUrls.size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun aFailedTidalRecordingLookupIsNotRememberedAsMissing() = runBlocking {
        val song = deezerSong(cleanSong)
        fake.handler = { request ->
            if (request.url.queryParameter("isrc") != null) throw IOException("offline")
            FakeSpotify.html(request, """{"data":[$cleanSong]}""")
        }
        val matcher = matcher()
        assertEquals(ExactMatcher.Match.Failed, matcher.lookFor(MusicService.TIDAL, song))
        tidalCopies("", mapOf("US0000000001" to cleanCopy))
        assertEquals("https://tidal.com/browse/track/1", matcher.find(MusicService.TIDAL, song))
    }

    @Test
    fun tidalIsAskedForTheCodesAsLongAsTheLinkFirst() {
        // Three of Deezer's songs are another length, and TIDAL is asked for three codes at most: the one as long is first.
        // By "Ann", for an "Ann/Bea" link, none is by all of the credit, so none comes first for that.
        tidalCopies(
            (1..3).joinToString(",") { """{"title":"Song","artist":{"name":"Ann"},"isrc":"AU000000000$it","duration":270}""" } +
                """,{"title":"Song","artist":{"name":"Ann"},"isrc":"AU0000000004","duration":180}""",
            mapOf("AU0000000004" to """{"id":4,"title":"Song","artists":[{"name":"Ann"}],"duration":180}""")
        )
        assertEquals("https://tidal.com/browse/track/4", find(MusicService.TIDAL, annAndBea))
    }

    @Test
    fun aCopyByAllOfTheCreditRulesOutOneByAPartOnTidalWhereDeezerSaysNothing() {
        // Deezer's "Ann/Bea" song is another length, so it says nothing of the credit; TIDAL's copies as long say it's one name.
        tidalCopies(
            """{"title":"Song","artist":{"name":"Ann"},"isrc":"AU0000000001","duration":180},
                {"title":"Song","artist":{"name":"Ann/Bea"},"isrc":"AU0000000002","duration":270}""",
            mapOf(
                "AU0000000001" to """{"id":1,"title":"Song","artists":[{"name":"Ann"}],"duration":180,"popularity":90}""",
                "AU0000000002" to """{"id":2,"title":"Song","artists":[{"name":"Ann"},{"name":"Bea"}],"duration":180,"popularity":10}"""
            )
        )
        assertEquals("https://tidal.com/browse/track/2", find(MusicService.TIDAL, annAndBea))
    }

    @Test
    fun aCopyByPartOfTheCreditUnderTheWholeCreditsCodeDoesntStopTheFallback() {
        // TIDAL credits the "Ann/Bea" code's copy to "Bea" alone, which Deezer's evidence rules out: the "Ann" code is asked.
        tidalCopies(
            """{"title":"Song","artist":{"name":"Ann/Bea"},"isrc":"AU0000000001","duration":180},
                {"title":"Song","artist":{"name":"Ann"},"isrc":"AU0000000002","duration":180}""",
            mapOf(
                "AU0000000001" to """{"id":1,"title":"Song","artists":[{"name":"Bea"}],"duration":180}""",
                "AU0000000002" to """{"id":6,"title":"Song","artists":[{"name":"Ann"},{"name":"Bea"}],"duration":180}"""
            )
        )
        assertEquals("https://tidal.com/browse/track/6", find(MusicService.TIDAL, annAndBea))
    }

    @Test
    fun anAlbumByAllOfTheCreditRulesOutOneByAPartOnTidalWhereDeezerSaysNothing() {
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Record","artist":{"name":"Ann"}}]}"""
                "/album/1" -> """{"id":1,"upc":"100"}"""
                else -> """{"items":[{"id":7,"title":"Record","artists":[{"name":"Ann"}],"popularity":90},""" +
                    """{"id":8,"title":"Record","artists":[{"name":"Ann"},{"name":"Bea"}],"popularity":10}]}"""
            }
            FakeSpotify.html(request, body)
        }
        assertEquals("https://tidal.com/browse/album/8", find(MusicService.TIDAL, MusicMetadata("Record", "Ann/Bea", ItemType.ALBUM)))
    }

    @Test
    fun aDuetCreditedToTheLeadInAnotherScriptStaysBesideOneByTheLeadAlone() {
        // "リード" may be "Lead" written another way, so it can't be told to be a part of the credit: the duet stays first,
        // as on main, though "Lead" alone says the lead is one name.
        respond(
            """{"data":[{"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"リード feat. Guest"},"duration":180},
                {"title":"Song","link":"https://www.deezer.com/track/2","artist":{"name":"Lead"},"duration":180}]}"""
        )
        assertEquals("https://www.deezer.com/track/1", find(MusicService.DEEZER, MusicMetadata("Song", "Lead Feat. Guest", lengthMs = 180_000)))
    }

    @Test
    fun aSongByAcDcWithAGuestRulesOutOneByDcOnDeezer() {
        // The credit before its guest is the one name: "AC/DC" with a guest says it's one band, as "AC/DC" alone does.
        respond(
            """{"data":[{"title":"Back In Black","link":"https://www.deezer.com/track/1","artist":{"name":"DC"},"duration":255},
                {"title":"Back In Black","link":"https://www.deezer.com/track/2","artist":{"name":"AC/DC feat. Guest"},"duration":255}]}"""
        )
        assertEquals("https://www.deezer.com/track/2", find(MusicService.DEEZER, backInBlackTimed.copy(artist = "AC/DC Feat. Guest")))
    }

    @Test
    fun anAlbumTidalHasNoneOfUnderTheWholeCreditsBarcodeIsAskedUnderTheOther() {
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Record","artist":{"name":"Ann"}},{"id":2,"title":"Record","artist":{"name":"Ann/Bea"}}]}"""
                "/album/1" -> """{"id":1,"upc":"100"}"""
                "/album/2" -> """{"id":2,"upc":"200"}"""
                else -> if (request.url.queryParameter("upc") == "100") """{"items":[{"id":7,"title":"Record","artists":[{"name":"Ann"},{"name":"Bea"}]}]}"""
                else """{"items":[]}"""
            }
            FakeSpotify.html(request, body)
        }
        assertEquals("https://tidal.com/browse/album/7", find(MusicService.TIDAL, MusicMetadata("Record", "Ann/Bea", ItemType.ALBUM)))
    }

    @Test
    fun anAlbumByAcDcIsTakenOverAnEarlierOneByDcOnYouTubeMusic() {
        respond(
            youTubeMusicPage(
                youTubeMusicRow("Hits", "Album • DC • 1990", browseId = "MPREb_dc"),
                youTubeMusicRow("Hits", "Album • AC/DC • 1980", browseId = "MPREb_acdc")
            )
        )
        assertEquals("https://music.youtube.com/browse/MPREb_acdc", find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Hits", "AC/DC", ItemType.ALBUM)))
    }

    @Test
    fun aLooselyNamedRowByAcDcRulesOutOneByDcInAQueue() {
        // In a queue, a row whose name holds all of the link's words is taken where none has its name: one by all of the
        // credit says the credit is one name there too.
        respond(
            youTubeMusicPage(
                youTubeMusicRow("Blue Moon Tonight", "DC • Album • 3:00", videoId = "dc000000000"),
                youTubeMusicRow("Blue Moon Tonight", "AC/DC • Album • 3:00", videoId = "acdc0000000")
            )
        )
        val queue = runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata("Blue Moon", "AC/DC"))) {} }
        assertEquals("https://music.youtube.com/watch?v=acdc0000000", queue?.url)
    }

    @Test
    fun aRowByDcIsntTakenAsAppleNamesTheAcDcSong() {
        // YouTube Music's rows by "AC/DC" disagree on the recording, so Apple's song is asked for, which it credits to
        // "AC/DC": a "DC" row as long as it isn't one of its names.
        val link = MusicMetadata("Song", "AC/DC", lengthMs = 180_000)
        val dc = youTubeMusicRow("Song", "DC • Hits • 3:00", videoId = "dc000000000")
        val short = youTubeMusicRow("Song", "AC/DC • Album One • 2:53", videoId = "acdc1000000")
        val long = youTubeMusicRow("Song", "AC/DC • Album Two • 3:07", videoId = "acdc2000000")
        namesAndTabs(songs = listOf(dc, short, long), apple = mapOf("US" to appleSong("Song", "AC/DC", 180_000)))
        assertNotEquals("https://music.youtube.com/watch?v=dc000000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, link) })
    }

    @Test
    fun aRowByAllOfTheCreditWithAGuestIsTheSongAppleNames() {
        // YouTube Music's rows by "AC/DC" disagree on the recording, and neither is as long as Apple's song, which a row by
        // "AC/DC & Someone" is: that row's credit holds all of "AC/DC", read whole, so it's the song's.
        val short = youTubeMusicRow("Song", "AC/DC • Album One • 2:54", videoId = "acdc1000000")
        val long = youTubeMusicRow("Song", "AC/DC • Album Two • 3:06", videoId = "acdc2000000")
        val guest = youTubeMusicRow("Song", "AC/DC & Someone • Hits • 3:15", videoId = "guest000000")
        namesAndTabs(songs = listOf(short, long, guest), apple = mapOf("US" to appleSong("Song", "AC/DC", 195_000)))
        assertEquals("https://music.youtube.com/watch?v=guest000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "AC/DC")) })
    }

    @Test
    fun aRowCreditedAsTheLinkWithAGuestIsTheSongAppleNames() {
        // As above, with the link's credit, guest and all, word for word on each row: read whole, it's still the artist's,
        // though its guest marker isn't a lead's name. Shazam writes "Feat.", and "ft." and "featuring" are the same.
        for (credit in listOf("Band feat. Guest", "Band ft. Guest", "Band featuring Guest")) {
            val short = youTubeMusicRow("Song", "$credit • Album One • 2:54", videoId = "short000000")
            val long = youTubeMusicRow("Song", "$credit • Album Two • 3:06", videoId = "long0000000")
            val apples = youTubeMusicRow("Song", "$credit • Hits • 3:15", videoId = "apples00000")
            namesAndTabs(songs = listOf(short, long, apples), apple = mapOf("US" to appleSong("Song", credit, 195_000)))
            val link = MusicMetadata("Song", credit.replace("feat.", "Feat."))
            assertEquals(credit, "https://music.youtube.com/watch?v=apples00000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, link) })
        }
    }

    @Test
    fun aRowByTheLeadAloneIsTheSongAppleNamesBesideOneByTheLinksWholeCredit() {
        // Services credit a guest's song to its lead alone, "Band": a row credited "Band feat. Guest" word for word, a
        // remix of another length, doesn't make the lead's rows a part's, as a "DC" is of "AC/DC".
        val short = youTubeMusicRow("Song", "Band • Album One • 2:54", videoId = "short000000")
        val long = youTubeMusicRow("Song", "Band • Album Two • 3:06", videoId = "long0000000")
        val apples = youTubeMusicRow("Song", "Band • Hits • 3:15", videoId = "apples00000")
        val remix = youTubeMusicRow("Song", "Band feat. Guest • Remixes • 4:30", videoId = "remix000000")
        namesAndTabs(songs = listOf(short, long, apples, remix), apple = mapOf("US" to appleSong("Song", "Band feat. Guest", 195_000)))
        val found = runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Band Feat. Guest")) }
        assertEquals("https://music.youtube.com/watch?v=apples00000", found)
    }

    @Test
    fun aRowByAnotherLeadWithTheLinksGuestIsntTheSongAppleNames() {
        // PR #1335's rule, with the credit read whole: a guest both credits feature leads neither.
        val short = youTubeMusicRow("Song", "AC/DC feat. Guest • Album One • 2:54", videoId = "short000000")
        val long = youTubeMusicRow("Song", "AC/DC feat. Guest • Album Two • 3:06", videoId = "long0000000")
        val other = youTubeMusicRow("Song", "Other feat. Guest • Hits • 3:15", videoId = "other000000")
        namesAndTabs(songs = listOf(short, long, other), apple = mapOf("US" to appleSong("Song", "AC/DC feat. Guest", 195_000)))
        val found = runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "AC/DC feat. Guest")) }
        assertNotEquals("https://music.youtube.com/watch?v=other000000", found)
    }

    @Test
    fun appleSaysWhichEditionByAllOfTheCreditIsExplicit() {
        // Two "AC/DC" rows told apart only by the explicit badge: Apple's editions as long as the link are asked, and its
        // "DC" song, explicit, is no edition of the "AC/DC" one, which is clean.
        val explicit = JSONObject(youTubeMusicRow("Back In Black", "AC/DC • Best • 4:15", videoId = "explicit000"))
        explicit.getJSONObject("musicResponsiveListItemRenderer").put("badges", JSONArray().put(JSONObject().put("musicInlineBadgeRenderer",
            JSONObject().put("icon", JSONObject().put("iconType", "MUSIC_EXPLICIT_BADGE")))))
        val clean = youTubeMusicRow("Back In Black", "AC/DC • Studio • 4:15", videoId = "clean000000")
        val apple = appleSong("Back In Black", "DC", 255_000).removeSuffix("}") + ""","trackExplicitness":"explicit"}""" + "," +
            appleSong("Back In Black", "AC/DC", 255_000, id = 8).removeSuffix("}") + ""","trackExplicitness":"notExplicit"}"""
        namesAndTabs(songs = listOf(explicit.toString(), clean), apple = mapOf("US" to apple))
        assertEquals("https://music.youtube.com/watch?v=clean000000", runBlocking { matcher("US").find(MusicService.YOUTUBE_MUSIC, backInBlackTimed) })
    }

    @Test
    fun anArtistNamedWithNoLettersIsFound() {
        // An artist's link names no credit, and "???" has no letters: neither says anything of a credit, as on main.
        respond("""{"data":[{"name":"???","link":"https://www.deezer.com/artist/9"}]}""")
        assertEquals("https://www.deezer.com/artist/9", find(MusicService.DEEZER, MusicMetadata("???", "", ItemType.ARTIST)))
    }

    @Test
    fun aDeezerSongWithNoArtistIsCreditedToItsName() {
        // As on main: a song Deezer gives no artist for counts as its name's, as a song named for its artist is.
        respond("""{"data":[{"title":"Corvo","link":"https://www.deezer.com/track/5"}]}""")
        assertEquals("https://www.deezer.com/track/5", find(MusicService.DEEZER, MusicMetadata("Corvo", "Corvo")))
    }

    @Test
    fun aCreditHoldingTheWholeNameIsReadAsTheRuleIsSwitchedOn() {
        // A row by "AC/DC" switches the rule on for a link credited "ÁC/DC", as the matcher folds accents, case and spaces:
        // so a row by "AC/DC & Guest", or by "AC / DC & Guest" for "AC/DC", holds all of it, and the first opens, as on main.
        fun apple(guest: String) =
            respond(
                """{"results":[
                    {"trackName":"Song","artistName":"$guest","trackTimeMillis":180000,"trackViewUrl":"https://music.apple.com/guest"},
                    {"trackName":"Song","artistName":"AC/DC","trackTimeMillis":180000,"trackViewUrl":"https://music.apple.com/band"}
                ]}"""
            )
        apple("AC/DC & Guest")
        assertEquals("https://music.apple.com/guest", find(MusicService.APPLE_MUSIC, MusicMetadata("Song", "ÁC/DC", lengthMs = 180_000)))
        apple("AC / DC & Guest")
        assertEquals("https://music.apple.com/guest", find(MusicService.APPLE_MUSIC, MusicMetadata("Song", "AC/DC", lengthMs = 180_000)))
    }

    @Test
    fun titleTagsAreIgnoredInEveryFormAndCase() {
        assertEquals(video, findsVideo("Song - REMASTERED 2012", "Band", "Song", "Band"))
        assertEquals(video, findsVideo("Song (Remastered)", "Band", "Song", "Band"))
        assertEquals(video, findsVideo("Song [2012 Remaster]", "Band", "Song", "Band"))
        assertEquals(video, findsVideo("Song", "Band", "Song - 2012 Remaster", "Band"))
        // Two tags, in either order.
        assertEquals(video, findsVideo("Song - 2012 Remaster (Mono)", "Band", "Song", "Band"))
        assertEquals(video, findsVideo("Song (feat. Guest) - Remastered 2012", "Band", "Song", "Band"))
        assertEquals(video, findsVideo("Song - Remastered 2012 (feat. Guest)", "Band", "Song", "Band"))
        assertEquals(video, findsVideo("Song (ft. Guest)", "Band", "Song [Featuring Guest]", "Band"))
        // Versions of the same recording.
        assertEquals(video, findsVideo("Teen Age Riot (Album Version)", "Band", "Teen Age Riot", "Band"))
        assertEquals(video, findsVideo("Never Say Never", "Band, Guest", "Never Say Never (Single Version) (feat. Guest)", "Band"))
        assertEquals(video, findsVideo("Stereo Love - Original", "Band", "Stereo Love", "Band"))
        assertEquals(video, findsVideo("Song - Radio Edit", "Band", "Song", "Band"))
        // Non-Latin titles keep their letters.
        assertEquals(video, findsVideo("ガラスのPALM TREE - Remastered", "Band", "ガラスのPALM TREE", "Band"))
    }

    @Test
    fun titleTagsNeverTurnADifferentSongIntoAMatch() {
        // A title that is only a tag keeps it, so two tag-only titles don't both become "".
        assertNull(findsVideo("(Remastered)", "Band", "(feat. Guest)", "Band"))
        assertEquals(video, findsVideo("(Remastered)", "Band", "(Remastered)", "Band"))
        // Remixes, live versions and other songs are still different songs.
        assertNull(findsVideo("Song", "Band", "Song (Live)", "Band"))
        assertNull(findsVideo("Song - Remastered", "Band", "Song (Acoustic)", "Band"))
        assertNull(findsVideo("Song (Remix)", "Band", "Song", "Band"))
        assertNull(findsVideo("Song - Live Version", "Band", "Song", "Band"))
        assertNull(findsVideo("Song (Acoustic Version)", "Band", "Song", "Band"))
        assertNull(findsVideo("Song - Original Sin", "Band", "Song", "Band"))
        // Words that merely contain a tag word are not tags.
        assertNull(findsVideo("Monologue", "Band", "Mono", "Band"))
        assertNull(findsVideo("Song - Stereotype", "Band", "Song", "Band"))
        // Unbalanced or nested brackets are left alone rather than mangled.
        assertEquals(video, findsVideo("Song (feat. A", "Band", "Song (feat. A", "Band"))
        assertNull(findsVideo("Song (feat. A (B))", "Band", "Song", "Band"))
    }

    @Test
    fun appleMusicTakesTheExactTaggedNameAndNeverAnotherBaseNameWithTheSameTag() {
        val wrong = mutableListOf<String>()
        fun apple(name: String, link: String) = """{"trackName":"$name","artistName":"${RecordingTagPairs.ARTIST}","trackViewUrl":"https://music.apple.com/$link"}"""
        for ((asked, other) in RecordingTagPairs.wrongPicks) {
            val song = MusicMetadata(asked, RecordingTagPairs.ARTIST)
            // Only the other song: none is taken for it.
            respond("""{"results":[${apple(other, "wrong")}]}""")
            runBlocking { matcher().find(MusicService.APPLE_MUSIC, song) }?.let { wrong += "only: $asked took $other: $it" }
            // The other song first, then its own: the own one.
            respond("""{"results":[${apple(other, "wrong")},${apple(asked, "exact")}]}""")
            val found = runBlocking { matcher().find(MusicService.APPLE_MUSIC, song) }
            if (found != "https://music.apple.com/exact") wrong += "first: $asked found $found, wanted its own"
        }
        for (name in RecordingTagPairs.exactNames) {
            respond("""{"results":[${apple(name, "exact")}]}""")
            val found = runBlocking { matcher().find(MusicService.APPLE_MUSIC, MusicMetadata(name, RecordingTagPairs.ARTIST)) }
            if (found != "https://music.apple.com/exact") wrong += "exact: $name found $found"
        }
        assertEquals("${wrong.size} wrong Apple Music picks", emptyList<String>(), wrong)
    }

    @Test
    fun youTubeMusicOpensTheExactTaggedNameAndNeverAnotherBaseNameWithTheSameTag() {
        val wrong = mutableListOf<String>()
        for ((asked, other) in RecordingTagPairs.wrongPicks) {
            findsVideo(asked, RecordingTagPairs.ARTIST, other, RecordingTagPairs.ARTIST)?.let { wrong += "$asked took $other: $it" }
            // The other song first, then its own: the own one, whatever its place.
            respond(
                youTubeMusicPage(
                    youTubeMusicRow(other, "${RecordingTagPairs.ARTIST} • Album • 3:00", videoId = "wrong000000"),
                    youTubeMusicRow(asked, "${RecordingTagPairs.ARTIST} • Album • 3:00", videoId = "video000000")
                )
            )
            val found = runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata(asked, RecordingTagPairs.ARTIST)) }
            if (found != video) wrong += "first: $asked found $found, wanted its own"
        }
        for (name in RecordingTagPairs.exactNames) {
            val found = findsVideo(name, RecordingTagPairs.ARTIST, name, RecordingTagPairs.ARTIST)
            if (found != video) wrong += "exact: $name found $found"
        }
        assertEquals("${wrong.size} wrong YouTube Music picks", emptyList<String>(), wrong)
    }

    @Test
    fun anotherSongsNameFromAppleCannotOpenItsVideoOnYouTubeMusic() {
        val wrong = mutableListOf<String>()
        val artist = RecordingTagPairs.ARTIST
        for ((asked, other) in RecordingTagPairs.wrongPicks) {
            // Apple, and YouTube Music, only know the other song: Apple's name for it is no name for this one.
            namesAndTabs(songs = listOf(youTubeMusicRow(other, "$artist • Album • 5:12", videoId = "wrong000000")), apple = mapOf("AR" to appleSong(other, artist)))
            runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata(asked, artist)) }?.let { wrong += "only: $asked opened $other: $it" }
            // Apple knows both, in either order: the video of the one asked for opens.
            for (apple in listOf(appleSong(other, artist) + "," + appleSong(asked, artist, id = 8), appleSong(asked, artist, id = 8) + "," + appleSong(other, artist))) {
                namesAndTabs(
                    songs = listOf(
                        youTubeMusicRow(other, "$artist • Album • 5:12", videoId = "wrong000000"),
                        youTubeMusicRow(asked, "$artist • Album • 5:12", videoId = "video000000")
                    ),
                    apple = mapOf("AR" to apple)
                )
                val found = runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata(asked, artist)) }
                if (found != video) wrong += "both: $asked opened $found, wanted its own"
            }
        }
        assertEquals("${wrong.size} wrong YouTube Music opens", emptyList<String>(), wrong)
    }

    @Test
    fun aQueueTakesTheExactTaggedNameAndNeverAnotherBaseNameWithTheSameTag() {
        val wrong = mutableListOf<String>()
        for ((asked, other) in RecordingTagPairs.wrongPicks) {
            queueFinds(asked, RecordingTagPairs.ARTIST, other, RecordingTagPairs.ARTIST)?.let { wrong += "$asked queued $other: $it" }
        }
        for (name in RecordingTagPairs.exactNames) {
            val found = queueFinds(name, RecordingTagPairs.ARTIST, name, RecordingTagPairs.ARTIST)
            if (found != video) wrong += "exact: $name queued $found"
        }
        for ((asked, found) in RecordingTagPairs.same) {
            val url = queueFinds(asked, RecordingTagPairs.ARTIST, found, RecordingTagPairs.ARTIST)
            if (url != video) wrong += "same: $asked queued $url, wanted $found"
        }
        assertEquals("${wrong.size} wrong queue picks", emptyList<String>(), wrong)
    }

    @Test
    fun aLeadingTheIsIgnoredInArtistsButOnlyAsAWord() {
        assertEquals(video, findsVideo("Song", "The Smashing Pumpkins", "Song", "Smashing Pumpkins"))
        assertEquals(video, findsVideo("Song", "Smashing Pumpkins", "Song", "THE SMASHING PUMPKINS"))
        // The band called "The The" and an artist named just "The" still have a name.
        assertEquals(video, findsVideo("Song", "The The", "Song", "The The"))
        assertEquals(video, findsVideo("Song", "The", "Song", "The"))
        assertNull(findsVideo("Song", "The", "Song", "Someone"))
        assertNull(findsVideo("Song", "Thelonious Monk", "Song", "Lonious Monk"))
        assertNull(findsVideo("Song", "The Band", "Song", "Another Band"))
    }

    @Test
    fun aQueueTakesEachVideoOnceAndStaysWithinWhatYouTubeTakes() {
        var asked = ""
        fake.handler = { request ->
            if (request.url.encodedPath == "/watch_videos") {
                asked = java.net.URLDecoder.decode(checkNotNull(request.url.queryParameter("video_ids")) { "Expected request.url.queryParameter(\"video_ids\") to be non-null" }, "UTF-8")
                FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "https://www.youtube.com/watch?v=a&list=TLGGq").build()
            } else {
                // Every search answers with the same video, e.g. two titles for one recording.
                FakeSpotify.html(request, youTubeMusicPage(
                    youTubeMusicRow("One", "Band • Album • 3:00", videoId = "same0000000"),
                    youTubeMusicRow("Two", "Band • Album • 3:00", videoId = "same0000000")
                ))
            }
        }
        val tracks = listOf(MusicMetadata("One", "Band"), MusicMetadata("Two", "Band"), MusicMetadata("One", "Band"))
        val queue = runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, tracks) {} }
        assertEquals("same0000000", asked)
        assertEquals("https://music.youtube.com/watch?v=same0000000&list=TLGGq", queue?.url)
        // The songs it plays, as asked for: the one video, once.
        assertEquals(listOf(MusicMetadata("One", "Band")), queue?.songs)
        assertNull(runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, emptyList()) {} })
    }

    @Test
    fun aQueuePlaysTheFirstSongWhenYouTubeAnswersWithoutAPlaylist() {
        for (answer in listOf<(Request) -> okhttp3.Response>(
            { request -> FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "https://www.youtube.com/watch?v=first000000").build() },
            { request -> FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "not a url").build() },
            { request -> FakeSpotify.html(request, "").newBuilder().code(200).build() },
            { request -> FakeSpotify.html(request, "").newBuilder().code(429).build() }
        )) {
            fake.handler = { request ->
                if (request.url.encodedPath == "/watch_videos") answer(request)
                else FakeSpotify.html(request, youTubeMusicPage(youTubeMusicRow("First", "Band • Album • 3:00", videoId = "first000000")))
            }
            val queue = runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata("First", "Band"), MusicMetadata("Second", "Band"))) {} }
            assertEquals("https://music.youtube.com/watch?v=first000000", queue?.url)
            // Only the first plays, on its own.
            assertEquals(listOf(MusicMetadata("First", "Band")), queue?.songs)
        }
    }

    @Test
    fun aQueueSkipsSongsWhoseSearchFailsAndPlaylistsInsideIt() {
        val brokenAsked = AtomicInteger()
        val garbledAsked = AtomicInteger()
        fake.handler = { request ->
            when {
                request.url.encodedPath == "/watch_videos" -> FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "https://www.youtube.com/watch?v=ok&list=TLGGq").build()
                // Each is asked twice. A third ask would find it, so asking on and on shows at once.
                request.requestBodyText().contains("Broken") && brokenAsked.incrementAndGet() <= 2 -> throw IOException("offline")
                request.requestBodyText().contains("Garbled") && garbledAsked.incrementAndGet() <= 2 -> FakeSpotify.html(request, "not json")
                request.requestBodyText().contains("Broken") ->
                    FakeSpotify.html(request, youTubeMusicPage(youTubeMusicRow("Broken", "Band • Album • 3:00", videoId = "broken00000")))
                request.requestBodyText().contains("Garbled") ->
                    FakeSpotify.html(request, youTubeMusicPage(youTubeMusicRow("Garbled", "Band • Album • 3:00", videoId = "garbled0000")))
                else -> FakeSpotify.html(request, youTubeMusicPage(youTubeMusicRow("Fine", "Band • Album • 3:00", videoId = "fine0000000")))
            }
        }
        val tracks = listOf(
            MusicMetadata("Broken", "Band"), MusicMetadata("Garbled", "Band"), MusicMetadata("Fine", "Band"),
            MusicMetadata("Nested", "", ItemType.PLAYLIST)
        )
        val looked = mutableListOf<Int>()
        val queue = runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, tracks) { looked += it } }
        assertEquals("https://music.youtube.com/watch?v=fine0000000&list=TLGGq", queue?.url)
        assertEquals(listOf(MusicMetadata("Fine", "Band")), queue?.songs)
        assertEquals(listOf(1, 2, 3, 4), looked.sorted())
        assertEquals(listOf(2, 2), listOf(brokenAsked.get(), garbledAsked.get()))
    }

    @Test
    fun aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved() = runBlocking {
        var asked = ""
        fake.handler = { request ->
            if (request.url.encodedPath == "/watch_videos") {
                asked = checkNotNull(request.url.queryParameter("video_ids")) { "Expected the queue's videos" }
                FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "https://www.youtube.com/watch?v=a&list=TLGGq").build()
            } else {
                FakeSpotify.html(request, youTubeMusicPage(youTubeMusicRow("Fine", "Band • Album • 3:00", videoId = "fine0000000")))
            }
        }
        val file = kotlin.io.path.createTempDirectory("lookups").toFile().resolve("lookups.json")
        val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, LookupCache(file, Dispatchers.Unconfined))
        // Shared from YouTube, a song is already its video, even when a search would find another.
        val tracks = listOf(MusicMetadata("Fine", "Band", url = "https://www.youtube.com/watch?v=own00000000"), MusicMetadata("Fine", "Band", album = "Album"))
        matcher.youtubeQueue(MusicService.YOUTUBE_MUSIC, tracks) {}
        assertEquals("own00000000,fine0000000", asked)
        // What the searches found is kept for the next queue.
        assertTrue(file.readText().contains("fine0000000"))
    }

    private fun Request.requestBodyText(): String =
        okio.Buffer().also { body?.writeTo(it) }.readUtf8()

    @Test
    fun aCoverIsFoundByNameWhenSpotifyAnswersWithNothingUsable() {
        val deezer = """{"data":[{"title":"Song","artist":{"name":"The Band"},"album":{"cover_big":"https://cdn/song.jpg"}}]}"""
        for (spotify in listOf("""{"thumbnail_url":""}""", """{"thumbnail_url":null}""", """{"title":"no thumbnail"}""", "not json", "")) {
            fake.handler = { request ->
                if (request.url.host == "open.spotify.com") FakeSpotify.html(request, spotify) else FakeSpotify.html(request, deezer)
            }
            val track = MusicMetadata("Song - Remastered 2012", "Band", url = "https://open.spotify.com/track/abc")
            assertEquals(spotify, "https://cdn/song.jpg", runBlocking { matcher().cover(track) })
        }
        // Both fail, no cover and no crash.
        fake.handler = { throw IOException("offline") }
        assertNull(runBlocking { matcher().cover(MusicMetadata("Song", "Band", url = "https://open.spotify.com/track/abc")) })
        // A song with no artist at all has nothing to check Deezer's credit against.
        respond(deezer)
        assertNull(runBlocking { matcher().cover(MusicMetadata("Song", "")) })
    }

    private fun queueFinds(title: String, artist: String, rowTitle: String, rowArtist: String): String? {
        fake.handler = { request ->
            if (request.url.encodedPath == "/watch_videos") FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "https://www.youtube.com/watch?v=x").build()
            else FakeSpotify.html(request, youTubeMusicPage(youTubeMusicRow(rowTitle, "$rowArtist • Album • 3:00", videoId = "video000000")))
        }
        return runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata(title, artist)), {}) }?.url
    }

    @Test
    fun aQueueTakesTheClosestSongOfTheArtistWhenNoTitleIsTheSame() {
        val played = "https://music.youtube.com/watch?v=video000000"
        // A title in another script, written out in letters by YouTube Music.
        assertEquals(played, queueFinds("ふたりの夏物語 NEVER ENDING SUMMER", "S. Kiyotaka & Omega Tribe", "FUTARI NO NATSU MONOGATARI NEVER ENDING SUMMER", "S.Kiyotaka & Omega Tribe"))
        assertEquals(played, queueFinds("ガラスのPALM TREE", "S. Kiyotaka & Omega Tribe", "GLASS NO PALM TREE", "S.Kiyotaka & Omega Tribe"))
        // A classical work's long name, which every service writes its own way.
        assertEquals(played, queueFinds(
            "Ellens Gesang III, Op. 52 No. 6, D. 839 \"Ave Maria\" (Hymne an die Jungfrau)", "Franz Schubert, Daniel Perret",
            "Ellens Gesang III, D. 839, Op. 52 No. 6, Ave Maria", "Daniel Perret & Franz Schubert"
        ))
        // The artist credited with a guest, a tag or a "y", on one service and not the other.
        assertEquals(played, queueFinds("La Locura Automática", "La Secta AllStar, Eddie Dee", "La Locura Automática (Reggaeton) (feat. Eddie Dee)", "La Secta"))
        assertEquals(played, queueFinds("Holdin' On - Skrillex & Nero Remix", "I See MONSTAS, NERO, Skrillex", "Holdin' On (Skrillex & Nero Remix)", "Monsta"))
        assertEquals(played, queueFinds("Yo Voy (feat. Daddy Yankee)", "Zion & Lennox", "Yo Voy (feat. Daddy Yankee)", "Zion Y Lennox"))
        // An artist name that holds a comma is one name, and not two to match on.
        assertEquals(played, queueFinds("Safari", "125 Rue Montmartre", "Safari", "125, Rue Montmartre"))
        assertEquals(played, queueFinds("Safari", "125, Rue Montmartre", "Safari", "125 Rue Montmartre"))
        // A short name inside another's is no match: "Sia" is not "Asia", nor "Ed" in "Eddie".
        assertEquals(null, queueFinds("Heat of the Moment", "Sia", "Heat of the Moment", "Asia"))
        assertEquals(null, queueFinds("Love Me Do", "Ed", "Love Me Do", "Eddie"))
        // A guest's name inside a longer one is another artist's song, unless the leads hold each other (Issue #1355).
        assertEquals(null, queueFinds("Paper Lanterns (From Fake Movie)", "Fake Band feat. Corvo", "Paper Lanterns", "Corvo Lantern"))
        assertEquals(null, queueFinds("Paper Lanterns", "Corvo", "Paper Lanterns", "Other Band feat. Corvo Lantern"))
        assertEquals(null, queueFinds("Paper Lanterns", "Fake Band 9 feat. Corvo", "Paper Lanterns", "Corvo Lantern"))
        assertEquals(null, queueFinds("Paper Lanterns", "Fake Band 9 feat. Corvo Lantern", "Paper Lanterns", "Corvo"))
        assertEquals(played, queueFinds("Paper Lanterns", "Fake Band feat. Corvo", "Paper Lanterns", "Corvo"))
        // Nor a later name of a list, which may be a guest: TIDAL joins every credit with commas.
        assertEquals(null, queueFinds("Paper Lanterns", "Fake Duo, Corvo", "Paper Lanterns", "Corvo Lantern"))
        assertEquals(null, queueFinds("Paper Lanterns", "Corvo Lantern", "Paper Lanterns", "Fake Duo, Corvo"))
        // The same when the longer name is the later one: the row by "Corvo" is not the link's guest "Corvo Lantern".
        assertEquals(null, queueFinds("Paper Lanterns", "Fake Duo, Corvo Lantern", "Paper Lanterns", "Corvo"))
        assertEquals(null, queueFinds("Paper Lanterns", "Corvo", "Paper Lanterns", "Fake Duo, Corvo Lantern"))
        assertEquals(played, queueFinds("Paper Lanterns", "Corvo Lantern, Fake Duo", "Paper Lanterns", "Corvo"))
        // A guest both credits share makes no later name of a list a lead either, while a lead inside a lead still opens.
        assertEquals(null, queueFinds("Paper Lanterns (From Fake Movie)", "Fake Duo, Corvo feat. Guest", "Paper Lanterns", "Corvo Lantern feat. Guest"))
        assertEquals(played, queueFinds("Paper Lanterns (From Fake Movie)", "Corvo feat. Guest", "Paper Lanterns", "Corvo Lantern feat. Guest"))
        // A lead inside a lead written in wide letters, on one side or both, still opens, as it does in plain ones.
        assertEquals(played, queueFinds("Paper Lanterns", "Ｃｏｒｖｏ", "Paper Lanterns", "Ｃｏｒｖｏ ＬａｎＴｅｒｎ"))
        assertEquals(played, queueFinds("Paper Lanterns", "Corvo", "Paper Lanterns", "Ｃｏｒｖｏ Ｌａｎｔｅｒｎ"))
        // So a row that names a later lead by a shorter name loses its song: "Randy Nota Loca" comes second here. Main
        // opened it, but the list doesn't say that the later name is no guest.
        assertEquals(null, queueFinds("Soy una Gargola", "Alex Gargolas, Randy Nota Loca", "Soy Una Gargola", "Randy"))
        assertEquals(played, queueFinds("Paper Lanterns", "Fake Bandits feat. Corvo", "Paper Lanterns", "Fake Band feat. Corvo Lantern"))
        // A guest joined by "with", "vs." or "con" is a later name too, on either side (Issue #1390).
        for (join in listOf(" with ", " With ", " vs. ", " VS ", " vs ", " versus ", " con ", " × ")) {
            assertEquals(join, null, queueFinds("Paper Lanterns", "Fake Duo${join}Corvo Lantern", "Paper Lanterns", "Corvo"))
            assertEquals(join, null, queueFinds("Paper Lanterns", "Corvo", "Paper Lanterns", "Fake Duo${join}Corvo Lantern"))
            assertEquals(join, null, queueFinds("Paper Lanterns", "Fake Duo${join}Corvo", "Paper Lanterns", "Corvo Lantern"))
            // While the lead, the guest by its whole name, and a band named with the word still are.
            assertEquals(join, played, queueFinds("Paper Lanterns", "Fake Duo${join}Corvo Lantern", "Paper Lanterns", "Fake Duo"))
            assertEquals(join, played, queueFinds("Paper Lanterns", "Fake Duo${join}Corvo Lantern", "Paper Lanterns", "Corvo Lantern"))
            assertEquals(join, played, queueFinds("Paper Lanterns", "Corvo${join}Lantern", "Paper Lanterns", "Corvo${join}Lantern"))
            assertEquals(join, played, queueFinds("Paper Lanterns", "Corvo${join}Lantern", "Paper Lanterns", "Corvo"))
        }
        assertEquals(played, queueFinds("Paper Lanterns", "Fake Duo with Strings", "Paper Lanterns", "Fake Duo With Strings"))
        assertEquals(null, queueFinds("Paper Lanterns", "Fake Duo with Strings", "Paper Lanterns", "Other Band"))
        // The song of another artist, or one that shares too little, is not taken.
        assertEquals(null, queueFinds("Perfect", "The Smashing Pumpkins", "Perfect", "Simple Plan"))
        assertEquals(null, queueFinds("Perfect Day", "Band", "Another Song Entirely", "Band"))
        assertEquals(null, queueFinds("Love Me Do", "Band", "Love Me Tender", "Band"))
        assertEquals(null, queueFinds("Song 7", "Band", "Song 5", "Band"))
        assertEquals(null, queueFinds("Perfect", "Band", "Perfect Day", "Band"))
        assertEquals(null, queueFinds("", "Band", "Anything", "Band"))
    }

    @Test
    fun aSingleSongIsStillOnlyOpenedWhenItsTitleIsTheSame() {
        respond(youTubeMusicPage(youTubeMusicRow("GLASS NO PALM TREE", "S.Kiyotaka & Omega Tribe • Album • 3:00", videoId = "video000000")))
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("ガラスのPALM TREE", "S. Kiyotaka & Omega Tribe")) })
    }

    @Test
    fun aQueueDoesNotTakeAnAlbumOrArtistLoosely() {
        respond(youTubeMusicPage(youTubeMusicRow("Road Trip", "Album • Band • 2020", browseId = "MPREb_x")))
        assertNull(runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata("Road Trip", "Band", ItemType.ALBUM))) {} })
    }

    @Test
    fun aQueueTakesAnExactMatchLowerInTheResultsOverACloseOneAtTheTop() {
        fake.handler = { request ->
            if (request.url.encodedPath == "/watch_videos") FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "https://www.youtube.com/watch?v=x").build()
            else FakeSpotify.html(request, youTubeMusicPage(
                youTubeMusicRow("Glass No Palm Tree Live", "Band • Album • 3:00", videoId = "close000000"),
                youTubeMusicRow("Glass No Palm Tree", "Band • Album • 3:00", videoId = "exact000000")
            ))
        }
        val tracks = listOf(MusicMetadata("Glass No Palm Tree", "Band"))
        assertEquals("https://music.youtube.com/watch?v=exact000000", runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, tracks) {} }?.url)
        // A song's close match is kept apart from its exact one, so opening it alone still wants the same title.
        respond(youTubeMusicPage(youTubeMusicRow("GLASS NO PALM TREE", "Band • Album • 3:00", videoId = "other000000")))
        val romaji = MusicMetadata("ガラスのPALM TREE", "Band")
        assertEquals("https://music.youtube.com/watch?v=other000000", runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(romaji)) {} }?.url)
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, romaji) })
        // The same on YouTube, which opens the song YouTube Music's search finds.
        assertEquals("https://www.youtube.com/watch?v=other000000", runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE, listOf(romaji)) {} }?.url)
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE, romaji) })
    }

    @Test
    fun aQueueAsksAgainOnceWhenASongsSearchFailsButNotWhenItFindsNothing() {
        // Searches go out at once, on OkHttp's threads, so they're counted atomically.
        val asked = AtomicInteger()
        fake.handler = { request ->
            if (request.url.encodedPath == "/watch_videos") FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "https://www.youtube.com/watch?v=x").build()
            else if (asked.incrementAndGet() == 1) throw IOException("slow moment")
            else FakeSpotify.html(request, youTubeMusicPage(youTubeMusicRow("Song", "Band • Album • 3:00", videoId = "video000000")))
        }
        assertEquals("https://music.youtube.com/watch?v=video000000", runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata("Song", "Band"))) {} }?.url)
        assertEquals(2, asked.get())
        // The second ask matches as loosely as the first: here a title in another script, written out in letters.
        asked.set(0)
        fake.handler = { request ->
            if (request.url.encodedPath == "/watch_videos") FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "https://www.youtube.com/watch?v=x").build()
            else if (asked.incrementAndGet() == 1) throw IOException("slow moment")
            else FakeSpotify.html(request, youTubeMusicPage(youTubeMusicRow("GLASS NO PALM TREE", "Band • Album • 3:00", videoId = "video000000")))
        }
        assertEquals("https://music.youtube.com/watch?v=video000000", runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata("ガラスのPALM TREE", "Band"))) {} }?.url)
        assertEquals(2, asked.get())

        // Nothing found is an answer, so it is not asked twice: once among the songs, once among the
        // videos, Apple in two stores, and Deezer for its tracks. Failing twice gives up.
        asked.set(0)
        fake.handler = { request -> asked.incrementAndGet(); FakeSpotify.html(request, """{"contents":{}}""") }
        assertNull(runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata("Missing", "Nobody"))) {} })
        assertEquals(5, asked.get())
        // A third ask would find it, so asking on and on shows at once.
        asked.set(0)
        fake.handler = { request ->
            if (asked.incrementAndGet() <= 2) throw IOException("offline")
            FakeSpotify.html(request, youTubeMusicPage(youTubeMusicRow("Missing", "Nobody • Album • 3:00", videoId = "late0000000")))
        }
        assertNull(runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata("Missing", "Nobody"))) {} })
        assertEquals(2, asked.get())

        // A single song is asked once, so opening it doesn't wait longer on a slow network.
        asked.set(0)
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Missing", "Nobody")) })
        assertEquals(1, asked.get())
    }

    @Test
    fun youTubeOnlyOpensSongsFromTheSameSearch() {
        respond(youTubeMusicPage(youTubeMusicRow("Beyonce Song", "Carly Rae Jepsen • Album • 3:20", videoId = "exact000000")))
        assertEquals("https://www.youtube.com/watch?v=exact000000", runBlocking { matcher().find(MusicService.YOUTUBE, song) })

        fake.requestedUrls.clear()
        val album = MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM)
        assertNull(runBlocking { matcher().find(MusicService.YOUTUBE, album) })
        assertTrue(fake.requestedUrls.isEmpty())
        // It isn't there, which says so, rather than a search that failed and is asked again.
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher().lookFor(MusicService.YOUTUBE, album) })
        // Nobody asked YouTube, so nobody is told it isn't there: its search opens.
        assertTrue(canMatchExactly(MusicService.YOUTUBE, ItemType.TRACK) && canBeMissing(MusicService.YOUTUBE, song))
        for (type in listOf(ItemType.ALBUM, ItemType.ARTIST)) {
            assertFalse("$type", canMatchExactly(MusicService.YOUTUBE, type) || canBeMissing(MusicService.YOUTUBE, album.copy(type = type)))
            assertTrue("$type", canMatchExactly(MusicService.YOUTUBE_MUSIC, type) && canBeMissing(MusicService.YOUTUBE_MUSIC, album.copy(type = type)))
        }
    }

    /** Another concert's song goes by the same name, can be listed first and last about as long. One recording can be on two albums. */
    @Test
    fun aConcertsSongOpensByItsLengthWhenTheLinkNamesNoAlbum() {
        fun opened(title: String, seconds: Long?, vararg songs: Pair<String, String>) = runBlocking {
            namesAndTabs(songs = songs.mapIndexed { at, (name, details) -> youTubeMusicRow(name, "Band • $details", videoId = "song$at") })
            matcher().find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, "Band", lengthMs = seconds?.times(1000)))?.substringAfter("v=")
        }
        val concerts = arrayOf(
            "Song (Live From Red Rocks / 1983)" to "The Virtual Road • 5:40", "Song (Live at Live Aid, 13th July 1985)" to "Live Aid (Live) • 5:25",
            "Song (Live)" to "Under A Blood Red Sky • 5:19"
        )
        assertEquals("song2", opened("Song - Live", 318, *concerts))
        assertEquals("song1", opened("Song - Live", 326, *concerts))
        val (best, own, again) = listOf("Hits • 3:07", "Prenda Minha • 3:02", "Prenda Minha Ao Vivo • 3:02").map { "Song (Ao Vivo)" to it }
        assertEquals("song1", opened("Song - Ao Vivo", 181, best, own, again))
        assertEquals("song0", opened("Song - Ao Vivo", 186, best, own, again))
        // As long as none of them, or with no length to go by, it's not clear which.
        assertEquals("song0", opened("Song - Ao Vivo", 191, best, own))
        assertNull(opened("Song - Ao Vivo", 178, own, again))
        assertNull(opened("Song - Ao Vivo", null, best, own, again))
        // Two on one album are that concert's either way.
        assertEquals("song0", opened("Song - Ao Vivo", null, own, "Song (Ao Vivo)" to "Prenda Minha • 3:40"))
    }

    /** A song has as many lengths as concerts, and only its title says which one a video is of. */
    @Test
    fun aShorterVideoOfAConcertIsNotTheLinks() {
        fun opened(title: String, video: String, lengthMs: Long?, length: String? = "4:00", album: String? = null) = runBlocking {
            val details = listOfNotNull("Band", "1M views", length).joinToString(" • ")
            namesAndTabs(videos = listOf(youTubeMusicRow(video, details, videoId = "video000000")))
            // Nor is it offered to whoever picks.
            val (alone, picked) = listOf(matcher(), ExactMatcher(fake.client(), "US", pick = { _, _, _ -> 0 })).map { matcher ->
                matcher.find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, "Band", album = album, lengthMs = lengthMs)) != null
            }
            assertEquals("$title: $video, $lengthMs", alone, picked)
            alone
        }
        val another = "Song (Live And Loud, Seattle / 1993)"
        // A longer one than the link can hold the applause.
        for ((seconds, isIt) in listOf(200L to true, 240L to true, 248L to true, 249L to false, 281L to false)) {
            assertEquals("$seconds", isIt, opened("Song (Live)", another, seconds * 1000))
            assertTrue("$seconds", opened("Song", "Song (Official Video)", seconds * 1000))
        }
        assertTrue(opened("Song (Live)", another, null))
        assertTrue(opened("Song (Live)", another, 281_000, length = null))
        // Its album may be all that says so.
        for ((seconds, isIt) in listOf(248L to true, 249L to false)) assertEquals("$seconds", isIt, opened("Live Forever", "Live Forever (Live)", seconds * 1000, album = "Hits (Live)"))
    }

    @Test
    fun aQueuesAnswersAreClosedAwayFromWhereItWasAskedFor() {
        // Asked for from the main thread, where Android stops the app for any use of the network: closing
        // YouTube's redirect, which isn't read, tells it so.
        val closedOn = CopyOnWriteArrayList<Thread>()
        fake.handler = { request ->
            val answer = if (request.url.encodedPath == "/watch_videos") {
                FakeSpotify.html(request, "").newBuilder().code(303).header("Location", "https://www.youtube.com/watch?v=first000000&list=TLGGqueue").build()
            } else {
                FakeSpotify.html(request, youTubeMusicPage(
                    youTubeMusicRow("First", "Band • Album • 3:00", videoId = "first000000"),
                    youTubeMusicRow("Second", "Band • Album • 3:00", videoId = "second00000")
                ))
            }
            val closing = object : ForwardingSource(answer.body.source()) {
                override fun close() {
                    closedOn += Thread.currentThread()
                    super.close()
                }
            }
            answer.newBuilder().body(closing.buffer().asResponseBody(answer.body.contentType())).build()
        }
        var ioThread: Thread? = null
        val io = Executors.newSingleThreadExecutor { Thread(it).also { thread -> ioThread = thread } }
        val queue = try {
            runBlocking { ExactMatcher(fake.client(), "AR", io.asCoroutineDispatcher()).youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata("First", "Band"), MusicMetadata("Second", "Band"))) {} }
        } finally {
            io.shutdown()
        }
        assertEquals("https://music.youtube.com/watch?v=first000000&list=TLGGqueue", queue?.url)
        assertTrue(closedOn.isNotEmpty())
        assertEquals(setOf(ioThread), closedOn.toSet())
    }

    @Test
    fun aQueueMatchesEachSongThenAsksYouTubeForATemporaryPlaylistOfThem() {
        var playlistAnswer: (Request) -> okhttp3.Response = { request ->
            FakeSpotify.html(request, "").newBuilder().code(303)
                .header("Location", "https://www.youtube.com/watch?v=first000000&list=TLGGqueue").build()
        }
        fake.handler = { request ->
            when {
                request.url.encodedPath == "/watch_videos" -> playlistAnswer(request)
                else -> FakeSpotify.html(request, youTubeMusicPage(
                    youTubeMusicRow("First", "Band • Album • 3:00", videoId = "first000000"),
                    youTubeMusicRow("Second", "Band • Album • 3:00", videoId = "second00000")
                ))
            }
        }
        val tracks = listOf(MusicMetadata("First", "Band"), MusicMetadata("Missing", "Nobody"), MusicMetadata("Second", "Band"))
        val looked = mutableListOf<Int>()
        val queue = runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, tracks) { looked += it } }
        assertEquals("https://music.youtube.com/watch?v=first000000&list=TLGGqueue", queue?.url)
        // The songs it plays are those found, as asked for.
        assertEquals(listOf(tracks[0], tracks[2]), queue?.songs)
        assertEquals(listOf(1, 2, 3), looked.sorted())
        assertTrue(fake.requestedUrls.any { java.net.URLDecoder.decode(it, "UTF-8").endsWith("watch_videos?video_ids=first000000,second00000") })

        // Without the temporary playlist, the first song still plays, in YouTube here.
        playlistAnswer = { throw IOException("offline") }
        assertEquals("https://www.youtube.com/watch?v=first000000", runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE, tracks) {} }?.url)

        // Nothing matched, nothing to play.
        assertNull(runBlocking { matcher().youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(MusicMetadata("Missing", "Nobody"))) {} })
    }

    @Test
    fun aPlaylistsSongsGetTheirOwnCoversAndWhatsFoundIsRemembered() = runBlocking {
        val file = kotlin.io.path.createTempDirectory("lookups").toFile().resolve("lookups.json")
        fake.handler = { request ->
            when (request.url.host) {
                // A Spotify song's cover comes from its own link.
                "open.spotify.com" -> FakeSpotify.html(request, """{"thumbnail_url":"https://i.scdn.co/image/own"}""")
                else -> FakeSpotify.html(request, """{"data":[{"title":"Named","artist":{"name":"Band"},"album":{"cover_big":"https://cdn/named.jpg"}}]}""")
            }
        }
        val tracks = listOf(
            MusicMetadata("Own", "Band", url = "https://open.spotify.com/track/own"),
            MusicMetadata("Named", "Band"),
            MusicMetadata("Unknown", "Nobody")
        )
        val found = mutableMapOf<Int, String>()
        val matcher = ExactMatcher(fake.client(), "AR", kotlinx.coroutines.Dispatchers.Unconfined, LookupCache(file, kotlinx.coroutines.Dispatchers.Unconfined))
        matcher.covers(tracks) { index, cover -> found[index] = cover }
        assertEquals(mapOf(0 to "https://i.scdn.co/image/own", 1 to "https://cdn/named.jpg"), found)
        assertTrue(fake.requestedUrls.first { "spotify" in it }.startsWith("https://open.spotify.com/oembed?url=https"))

        // Found again without asking, even after a restart; what wasn't found is asked again.
        fake.requestedUrls.clear()
        val restarted = ExactMatcher(fake.client(), "AR", kotlinx.coroutines.Dispatchers.Unconfined, LookupCache(file, kotlinx.coroutines.Dispatchers.Unconfined))
        found.clear()
        restarted.covers(tracks) { index, cover -> found[index] = cover }
        assertEquals(2, found.size)
        // Asked of Deezer, then of Apple.
        assertEquals(2, fake.requestedUrls.size)
        assertEquals("https://cdn/named.jpg", restarted.cover(tracks[1]))

        // A song matched once is found again the same way.
        respond("""{"data":[{"title":"Named","artist":{"name":"Band"},"link":"https://www.deezer.com/track/1"}]}""")
        assertEquals("https://www.deezer.com/track/1", restarted.find(MusicService.DEEZER, tracks[1]))
        fake.handler = { throw IOException("offline") }
        assertEquals("https://www.deezer.com/track/1", restarted.find(MusicService.DEEZER, tracks[1]))
        // Apps that need an account to search aren't asked.
        assertNull(restarted.find(MusicService.TIDAL, tracks[1]))
        assertNull(restarted.cover(tracks[2]))
    }

    @Test
    fun aSongWithSeveralArtistsStillGetsACoverWhenSpotifyDoesNotAnswer() = runBlocking {
        fake.handler = { request ->
            when (request.url.host) {
                "open.spotify.com" -> throw IOException("busy")
                // Deezer credits the song to the first artist only.
                else -> FakeSpotify.html(request, """{"data":[{"title":"Baby","artist":{"name":"Justin Bieber"},"album":{"cover_big":"https://cdn/baby.jpg"}}]}""")
            }
        }
        val baby = MusicMetadata("Baby", "Justin Bieber, Ludacris", url = "https://open.spotify.com/track/baby")
        assertEquals("https://cdn/baby.jpg", matcher().cover(baby))
        // An artist who isn't credited still doesn't get the cover.
        assertNull(matcher().cover(baby.copy(artist = "Someone, Else", url = null)))
    }

    private companion object {
        /** YouTube Music's videos tab, as its search encodes it. */
        const val VIDEOS_TAB = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="
    }
    private fun find(target: MusicService, item: MusicMetadata) = runBlocking { matcher().find(target, item) }

    @Test
    fun tidalFindsSongsAlbumsAndArtistsByTheCodesDeezerGives() {
        // What Deezer and TIDAL answered on 2026-11-30, trimmed. TIDAL's search wants a signed-in user now.
        var missingIsrc = ""
        fake.handler = { request ->
            val url = request.url
            when {
                url.host == "api.deezer.com" && url.encodedPath == "/search/track" -> FakeSpotify.html(request, tidalFixture("deezer-search-track-isrc"))
                url.host == "api.deezer.com" && url.encodedPath == "/search/artist" -> FakeSpotify.html(request, tidalFixture("deezer-search-artist-rick-astley"))
                url.host == "api.deezer.com" && url.encodedPath == "/search/album" -> FakeSpotify.html(request, tidalFixture("deezer-search-album"))
                url.host == "api.deezer.com" && url.encodedPath == "/album/302127" -> FakeSpotify.html(request, tidalFixture("deezer-album"))
                url.encodedPath.startsWith("/v1/search") ->
                    FakeSpotify.html(request, """{"status":401,"subStatus":6007,"userMessage":"A user is required for this endpoint"}""", code = 401)
                url.encodedPath == "/v1/tracks" && url.queryParameter("isrc") != missingIsrc && url.queryParameter("isrc") in setOf("GBARL9300135", "GB5KW2103369") ->
                    FakeSpotify.html(request, tidalFixture("tidal-tracks-isrc"))
                url.encodedPath == "/v1/albums" && url.queryParameter("upc") == "724384960650" -> FakeSpotify.html(request, tidalFixture("tidal-albums-upc"))
                else -> FakeSpotify.html(request, """{"items":[],"totalNumberOfItems":0}""")
            }
        }
        // The ISRCs looked up on TIDAL, in any order, as they're asked at once.
        fun isrcsAsked() = fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("isrc") }.toSet()
        val song = MusicMetadata("Never Gonna Give You Up", "Rick Astley", lengthMs = 213_573)
        // The song on its own album, the one played most, of the 8 releases TIDAL has it on.
        assertEquals("https://tidal.com/browse/track/491206012", find(MusicService.TIDAL, song))
        assertTrue(fake.requestedUrls.none { "/v1/search" in it })
        assertTrue("GBARL9300135" in isrcsAsked())
        fake.requestedUrls.clear()
        // A recording TIDAL doesn't have under one ISRC is looked up under the next one as long: its 2022 remaster.
        missingIsrc = "GBARL9300135"
        assertEquals("https://tidal.com/browse/track/491206012", find(MusicService.TIDAL, song))
        assertTrue("GB5KW2103369" in isrcsAsked())
        fake.requestedUrls.clear()
        missingIsrc = ""
        // A remix is another recording, under its own ISRC, which TIDAL doesn't know here.
        assertNull(find(MusicService.TIDAL, MusicMetadata("Never Gonna Give You Up (Cake Mix)", "Rick Astley", lengthMs = 347_000)))
        assertTrue("GBARL8700068" in isrcsAsked())
        fake.requestedUrls.clear()
        assertEquals("https://tidal.com/browse/album/1550545", find(MusicService.TIDAL, MusicMetadata("Discovery", "Daft Punk", ItemType.ALBUM)))
        assertNull(find(MusicService.TIDAL, MusicMetadata("Discovery", "Someone Else", ItemType.ALBUM)))
        assertEquals("https://tidal.com/browse/artist/1798", find(MusicService.TIDAL, MusicMetadata("Rick Astley", "", ItemType.ARTIST)))
        // An artist Deezer has no song of, or whose song TIDAL doesn't have, isn't found.
        assertNull(find(MusicService.TIDAL, MusicMetadata("Daft Punk", "", ItemType.ARTIST)))
        // Deezer busy, offline, or an error page: nothing's found, and a search stands in.
        respond("""{"error":{"type":"Exception","code":4}}""")
        assertNull(find(MusicService.TIDAL, song))
        fake.handler = { throw IOException("offline") }
        assertNull(find(MusicService.TIDAL, song))
        respond("<html>Busy</html>")
        assertNull(find(MusicService.TIDAL, song))
    }

    @Test
    fun aTidalCodeWithNothingBehindItIsSkipped() {
        // Deezer rows with no artist, no ISRC or no barcode, codes with spaces around them, and TIDAL copies credited to someone else.
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/track" -> """{"data":[{"title":"Song","isrc":"X0"},{"title":"Song","artist":{"id":1,"name":"Band"},"isrc":""},
                    {"title":"Song","artist":{"id":1,"name":"Band"},"isrc":" X1 "},{"title":"Tune","artist":{"id":2,"name":"Solo"},"isrc":"X2"}]}"""
                "/search/album" -> """{"data":[{"id":0,"title":"Record"},{"id":1,"title":"Record","artist":{"name":"Band"}},{"id":2,"title":"Record","artist":{"name":"Band"}}]}"""
                "/album/1" -> """{"id":1,"upc":""}"""
                "/album/2" -> """{"id":2,"upc":" 123\n"}"""
                "/v1/albums" -> """{"items":[{"id":7,"title":"Other Record","artists":[{"name":"Band"}]},{"id":8,"title":"Record","artists":[{"name":"Band"}]}]}"""
                else -> if (request.url.queryParameter("isrc") == "X2") """{"items":[{"id":11,"title":"Tune","artists":[{"id":5,"name":"Somebody"}]}]}"""
                else """{"items":[{"id":10,"title":"Song","artists":[{"id":4,"name":"Other"}],"popularity":50},{"id":9,"title":"Song","artists":[{"id":3,"name":"Band"}],"popularity":1}]}"""
            }
            FakeSpotify.html(request, body)
        }
        assertEquals("https://tidal.com/browse/track/9", find(MusicService.TIDAL, MusicMetadata("Song", "Band")))
        assertEquals("X1", fake.requestedUrls.last().toHttpUrl().queryParameter("isrc"))
        assertEquals("https://tidal.com/browse/album/8", find(MusicService.TIDAL, MusicMetadata("Record", "Band", ItemType.ALBUM)))
        assertTrue(fake.requestedUrls.none { it.endsWith("/album/0") })
        assertEquals(listOf("123"), fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("upc") })
        // The most played copy is credited to someone else, so the artist is taken from the next.
        assertEquals("https://tidal.com/browse/artist/3", find(MusicService.TIDAL, MusicMetadata("Band", "", ItemType.ARTIST)))
        // One whose song TIDAL credits to nobody of that name isn't found.
        assertNull(find(MusicService.TIDAL, MusicMetadata("Solo", "", ItemType.ARTIST)))
        assertEquals("X2", fake.requestedUrls.last().toHttpUrl().queryParameter("isrc"))
    }

    @Test
    fun oneTidalCodeThatFailsIsPassedOverForTheNext() = runBlocking {
        // Codes TIDAL fails for, how it fails, and what Deezer answers for the album pages.
        var failing = emptySet<String>()
        var failure = "busy" to 503
        var firstAlbum = tidalFixture("deezer-album-gone")
        fake.handler = { request ->
            val url = request.url
            val code = url.queryParameter("isrc") ?: url.queryParameter("upc")
            when {
                url.encodedPath == "/search/track" -> FakeSpotify.html(request, tidalFixture("deezer-search-track-isrc"))
                // Deezer's search still lists an album taken down, whose page answers "no data" (2026-11-30).
                url.encodedPath == "/search/album" -> FakeSpotify.html(request, """{"data":[
                    {"id":9,"title":"Discovery","artist":{"name":"Daft Punk"}},{"id":302127,"title":"Discovery","artist":{"name":"Daft Punk"}}]}""")
                url.encodedPath == "/album/9" -> FakeSpotify.html(request, firstAlbum)
                url.encodedPath == "/album/302127" -> FakeSpotify.html(request, tidalFixture("deezer-album"))
                code in failing -> FakeSpotify.html(request, failure.first, code = failure.second)
                code == "GB5KW2103369" -> FakeSpotify.html(request, tidalFixture("tidal-tracks-isrc"))
                code == "724384960650" -> FakeSpotify.html(request, tidalFixture("tidal-albums-upc"))
                else -> FakeSpotify.html(request, """{"items":[],"totalNumberOfItems":0}""")
            }
        }
        val song = MusicMetadata("Never Gonna Give You Up", "Rick Astley", lengthMs = 213_573)
        val album = MusicMetadata("Discovery", "Daft Punk", ItemType.ALBUM)
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1550545"), matcher().lookFor(MusicService.TIDAL, album))
        // TIDAL failing for the likeliest ISRC, or answering a page that isn't JSON, the next is asked, and found.
        failing = setOf("GBARL9300135")
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/491206012"), matcher().lookFor(MusicService.TIDAL, song))
        failure = "<html>Busy</html>" to 200
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/491206012"), matcher().lookFor(MusicService.TIDAL, song))
        // None found after one failed is no answer, not "not there", as the one that failed may have been it.
        failing = setOf("GBARL9300135", "GB5KW2103369")
        assertEquals(ExactMatcher.Match.Failed, matcher().lookFor(MusicService.TIDAL, song))
        // Deezer failing for one album page in another way, as it answers a bad request (2026-11-30), passes it over too.
        firstAlbum = tidalFixture("deezer-bad-request")
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/1550545"), matcher().lookFor(MusicService.TIDAL, album))
        // Deezer over its quota, or busy, would fail the rest too: the lookup fails, though the next album was found.
        for (busy in listOf(4, 700)) {
            firstAlbum = """{"error":{"type":"Exception","message":"Quota limit exceeded","code":$busy}}"""
            assertEquals(ExactMatcher.Match.Failed, matcher().lookFor(MusicService.TIDAL, album))
        }
    }

    @Test
    fun theDeezerSongAsLongAsTheLinkIsLookedUpOnTidalFirst() = runBlocking {
        // Two songs by the name, the first a longer edit: only their length says which is the link's.
        fake.handler = { request ->
            val body = when (request.url.queryParameter("isrc")) {
                null -> """{"data":[{"title":"Paper Lanterns","artist":{"name":"The Quiet Harbor"},"isrc":"QZ0000000001","duration":260},
                    {"title":"Paper Lanterns","artist":{"name":"The Quiet Harbor"},"isrc":"QZ0000000002","duration":208}]}"""
                "QZ0000000001" -> """{"items":[{"id":1,"title":"Paper Lanterns","artists":[{"name":"The Quiet Harbor"}],"duration":260}]}"""
                else -> """{"items":[{"id":2,"title":"Paper Lanterns","artists":[{"name":"The Quiet Harbor"}],"duration":208}]}"""
            }
            FakeSpotify.html(request, body)
        }
        suspend fun found(lengthMs: Long) = matcher().lookFor(MusicService.TIDAL, MusicMetadata("Paper Lanterns", "The Quiet Harbor", lengthMs = lengthMs))
        val edit = ExactMatcher.Match.Found("https://tidal.com/browse/track/1")
        val song = ExactMatcher.Match.Found("https://tidal.com/browse/track/2")
        assertEquals(song, found(208_000))
        // As long is up to SAME_LENGTH_MS apart, and no further.
        assertEquals(song, found(208_000 - ExactMatcher.SAME_LENGTH_MS))
        assertEquals(edit, found(208_000 - ExactMatcher.SAME_LENGTH_MS - 1))
    }

    @Test
    fun theTidalCopyAsLongAsTheLinkWinsOverAMorePlayedEdit() = runBlocking {
        // One recording's code, on TIDAL both as the song and as a more played radio edit under the same name.
        fake.handler = { request ->
            val body = if (request.url.queryParameter("isrc") == null) {
                """{"data":[{"title":"Paper Lanterns","artist":{"name":"The Quiet Harbor"},"isrc":"QZ0000000001","duration":208}]}"""
            } else {
                """{"items":[{"id":3,"title":"Paper Lanterns","artists":[{"name":"The Quiet Harbor"}],"duration":180,"popularity":90},
                    {"id":4,"title":"Paper Lanterns","artists":[{"name":"The Quiet Harbor"}],"duration":208,"popularity":10}]}"""
            }
            FakeSpotify.html(request, body)
        }
        val song = MusicMetadata("Paper Lanterns", "The Quiet Harbor", lengthMs = 208_000)
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/4"), matcher().lookFor(MusicService.TIDAL, song))
        // With no length to go by, the most played.
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/3"), matcher().lookFor(MusicService.TIDAL, song.copy(lengthMs = null)))
    }

    @Test
    fun anAlbumDeezerNoLongerHasIsPassedOverAndNoneLeftIsMissing() = runBlocking {
        // Deezer's search still lists albums taken down, whose pages answer "no data" (code 800).
        var secondAlbum = """{"id":2,"upc":"1234567890123"}"""
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Harbor Lights","artist":{"name":"The Quiet Harbor"}},
                    {"id":2,"title":"Harbor Lights","artist":{"name":"The Quiet Harbor"}}]}"""
                "/album/1" -> tidalFixture("deezer-album-gone")
                "/album/2" -> secondAlbum
                else -> """{"items":[{"id":8,"title":"Harbor Lights","artists":[{"name":"The Quiet Harbor"}]}]}"""
            }
            FakeSpotify.html(request, body)
        }
        val album = MusicMetadata("Harbor Lights", "The Quiet Harbor", ItemType.ALBUM)
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/8"), matcher().lookFor(MusicService.TIDAL, album))
        // None left on Deezer is an answer, that it isn't there, so TIDAL's search opens, not no answer.
        secondAlbum = tidalFixture("deezer-album-gone")
        assertEquals(ExactMatcher.Match.Missing, matcher().lookFor(MusicService.TIDAL, album))
    }

    @Test
    fun anAlbumWhoseTidalBarcodeLookupFailsWithNoneFoundForTheNextIsNoAnswer() = runBlocking {
        // TIDAL failing for the likeliest album's barcode, as offline: it may have been the album, so it's not "not on TIDAL".
        fake.handler = { request ->
            when (request.url.queryParameter("upc")) {
                null -> FakeSpotify.html(request, when (request.url.encodedPath) {
                    "/search/album" -> """{"data":[{"id":1,"title":"Harbor Lights","artist":{"name":"The Quiet Harbor"}},
                        {"id":2,"title":"Harbor Lights","artist":{"name":"The Quiet Harbor"}}]}"""
                    else -> """{"id":${request.url.pathSegments.last()},"upc":"000000000000${request.url.pathSegments.last()}"}"""
                })
                "0000000000001" -> throw IOException("offline")
                else -> FakeSpotify.html(request, NO_TIDAL_COPY)
            }
        }
        val album = MusicMetadata("Harbor Lights", "The Quiet Harbor", ItemType.ALBUM)
        assertEquals(ExactMatcher.Match.Failed, matcher().lookFor(MusicService.TIDAL, album))
    }

    @Test
    fun theLikeliestAlbumFoundAnswersWithoutWaitingForTheNext() = runBlocking {
        // The next album's barcode lookup hangs, as on a slow network, past the lookup's time limit.
        val secondAsked = CountDownLatch(1)
        val hangUp = CountDownLatch(1)
        fake.handler = { request ->
            when (request.url.queryParameter("upc")) {
                null -> FakeSpotify.html(request, when (request.url.encodedPath) {
                    "/search/album" -> """{"data":[{"id":1,"title":"Harbor Lights","artist":{"name":"The Quiet Harbor"}},
                        {"id":2,"title":"Harbor Lights","artist":{"name":"The Quiet Harbor"}}]}"""
                    else -> """{"id":${request.url.pathSegments.last()},"upc":"000000000000${request.url.pathSegments.last()}"}"""
                })
                "0000000000001" -> {
                    secondAsked.await(5, SECONDS)
                    FakeSpotify.html(request, """{"items":[{"id":8,"title":"Harbor Lights","artists":[{"name":"The Quiet Harbor"}]}]}""")
                }
                else -> {
                    secondAsked.countDown()
                    hangUp.await(ExactMatcher.TIMEOUT_MS * 2, MILLISECONDS)
                    FakeSpotify.html(request, """{"items":[]}""")
                }
            }
        }
        try {
            val album = MusicMetadata("Harbor Lights", "The Quiet Harbor", ItemType.ALBUM)
            assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/8"), matcher().lookFor(MusicService.TIDAL, album))
            assertEquals(0, secondAsked.count)
        } finally {
            hangUp.countDown()
        }
    }

    @Test
    fun aSongWhoseOnlyTidalCodeAnswersLateIsFoundWithinTheLookupsOwnTime() = runBlocking {
        // A slow network, as for a queue, whose lookups have longer: the one code answers after 2.7 s of a 4 s lookup.
        fake.handler = tidalCodes("QZ0000000001" to { Thread.sleep(2_700); tidalCopy(1, 50) })
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/1"), quickMatcher(4_000).lookFor(MusicService.TIDAL, paperLanterns))
    }

    @Test
    fun theLikeliestTidalCodeAnsweringAfterHalfTheLookupsTimeIsWaitedForWhileTheOthersFindNothing() = runBlocking {
        fake.handler = tidalCodes(
            "QZ0000000001" to { Thread.sleep(1_200); tidalCopy(1, 50) },
            "QZ0000000002" to { NO_TIDAL_COPY },
            "QZ0000000003" to { NO_TIDAL_COPY },
        )
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/1"), quickMatcher().lookFor(MusicService.TIDAL, paperLanterns))
    }

    @Test
    fun theSongsOwnCopyFoundSoonAfterACompilationsOpensOverIt() = runBlocking {
        // The next code finds a compilation's copy at once; the likeliest, the song's own album, a little later.
        fake.handler = tidalCodes(
            "QZ0000000001" to { Thread.sleep(300); tidalCopy(1, 70) },
            "QZ0000000002" to { tidalCopy(2, 20) },
        )
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/1"), quickMatcher().lookFor(MusicService.TIDAL, paperLanterns))
    }

    @Test
    fun tidalCodesAreLookedUpAtOnceAndAMorePlayedCopyFoundLaterWinsOverTheLikeliestCodesOwn() = runBlocking {
        val secondAsked = CountDownLatch(1)
        var askedAtOnce = false
        fake.handler = tidalCodes(
            // The likeliest code answers first, though only once the next was asked, so they're asked at once.
            "QZ0000000001" to { askedAtOnce = secondAsked.await(5, SECONDS); tidalCopy(1, 20) },
            "QZ0000000002" to { secondAsked.countDown(); Thread.sleep(200); tidalCopy(2, 80) },
        )
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/2"), quickMatcher().lookFor(MusicService.TIDAL, paperLanterns))
        assertTrue(askedAtOnce)
    }

    @Test
    fun aTidalCodeThatHangsIsPassedOverForTheCopyTheOthersFound() = runBlocking {
        // The next code's lookup hangs, as on a slow network, past the whole lookup's time limit.
        val hangUp = CountDownLatch(1)
        fake.handler = tidalCodes("QZ0000000001" to { tidalCopy(1, 50) }, "QZ0000000002" to { hangUp.await(10, SECONDS); NO_TIDAL_COPY })
        try {
            val start = TimeSource.Monotonic.markNow()
            assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/1"), quickMatcher(3_000).lookFor(MusicService.TIDAL, paperLanterns))
            // It waited half the lookup's time, 1.5 s, for a more played copy, and not on to the lookup's last call at 2.7 s.
            val ms = start.elapsedNow().inWholeMilliseconds
            assertTrue("opened at $ms ms", ms in 1_500 until 2_200)
        } finally {
            hangUp.countDown()
        }
    }

    @Test
    fun aCopyFoundAfterHalfTheLookupsTimeOpensBeforeItsLimitThoughAnotherTidalCodeHangs() {
        // Found at 1.8 s of a 3 s lookup: half the lookup's time more would be past its limit, so the last call, at 2.7 s, cuts.
        val (match, ms) = foundBesideAHangingCode(timeoutMs = 3_000) { Thread.sleep(1_800) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/1"), match)
        assertTrue("opened at $ms ms", ms < 2_950)
    }

    @Test
    fun aCopyFirstFoundAfterTheLookupsLastCallOpensAtOnceThoughAnotherTidalCodeHangs() {
        // Found at 18.2 s of a 20 s lookup on the lookup's clock, past its last call at 18 s: it opens at once, where a last call
        // at the limit would wait 1.8 s more and none would wait 10 s. Its real time is far within the limit, so a slow
        // machine can't make it late.
        val clock = TestTimeSource()
        val (match, ms) = foundBesideAHangingCode(timeoutMs = 20_000, lookupTime = clock) { clock += 18_200.milliseconds }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/1"), match)
        assertTrue("opened at $ms ms", ms < 900)
    }

    /**
     * What a lookup of [timeoutMs] on [lookupTime] opens, and after how long in real time, when the likeliest code finds a
     * copy once [beforeFound] has run and the next hangs.
     */
    private fun foundBesideAHangingCode(
        timeoutMs: Long,
        lookupTime: TimeSource = TimeSource.Monotonic,
        beforeFound: () -> Unit,
    ): Pair<ExactMatcher.Match, Long> = runBlocking {
        val hangUp = CountDownLatch(1)
        fake.handler = tidalCodes(
            "QZ0000000001" to { beforeFound(); tidalCopy(1, 50) },
            "QZ0000000002" to { hangUp.await(30, SECONDS); NO_TIDAL_COPY },
        )
        try {
            val start = TimeSource.Monotonic.markNow()
            quickMatcher(timeoutMs, lookupTime).lookFor(MusicService.TIDAL, paperLanterns) to start.elapsedNow().inWholeMilliseconds
        } finally {
            hangUp.countDown()
        }
    }

    @Test
    fun aSongNoTidalCodeHasIsMissingAsSoonAsEachHasAnswered() = runBlocking {
        // With none found, nothing is cut off, and the wait for a cut-off must end with the codes' answers, not with the lookup's limit.
        fake.handler = tidalCodes("QZ0000000001" to { NO_TIDAL_COPY }, "QZ0000000002" to { NO_TIDAL_COPY })
        assertEquals(ExactMatcher.Match.Missing, withTimeout(2_000) { quickMatcher(20_000).lookFor(MusicService.TIDAL, paperLanterns) })
    }

    @Test
    fun aTidalCodeThatHangsWithNoneFoundUnderTheOthersIsNoAnswer() = runBlocking {
        // The one that hung may have been the song, so it's not "not on TIDAL".
        val hangUp = CountDownLatch(1)
        fake.handler = tidalCodes("QZ0000000001" to { NO_TIDAL_COPY }, "QZ0000000002" to { hangUp.await(10, SECONDS); NO_TIDAL_COPY })
        try {
            assertEquals(ExactMatcher.Match.Failed, quickMatcher(1_000).lookFor(MusicService.TIDAL, paperLanterns))
        } finally {
            hangUp.countDown()
        }
    }

    /** A matcher whose lookup has [timeoutMs] on [lookupTime], so a test of how long TIDAL's codes are waited for takes a second or two. */
    private fun quickMatcher(timeoutMs: Long = 2_000, lookupTime: TimeSource = TimeSource.Monotonic) =
        ExactMatcher(fake.client(), "AR", timeoutMs = timeoutMs, artistAliases = ::artistAliases, lookupTime = lookupTime)

    @Test
    fun theTidalCodeOfDeezersSongAsLongAsTheLinkIsAskedThoughDeezerListsItAfterMoreThanAreAsked() = runBlocking {
        // Deezer lists three songs of the name of another length first, as live takes, each on TIDAL in a more played copy.
        val others = (1..3).map { id -> "QZ000000000$id" to { tidalCopy(id, 90, seconds = 260) } }
        fake.handler = tidalCodes(*others.toTypedArray(), "QZ0000000004" to { tidalCopy(4, 10) }, seconds = { if (it == "QZ0000000004") 208 else 260 })
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/4"), matcher().lookFor(MusicService.TIDAL, paperLanterns))
    }

    /**
     * Deezer's songs of [paperLanterns] under [codes], the likeliest first, each [seconds] long, and what TIDAL answers
     * under each.
     */
    private fun tidalCodes(vararg codes: Pair<String, () -> String>, seconds: (String) -> Int = { 208 }): (Request) -> Response = { request ->
        val isrc = request.url.queryParameter("isrc")
        val songs = codes.joinToString(",") { (code, _) ->
            """{"title":"Paper Lanterns","artist":{"name":"The Quiet Harbor"},"isrc":"$code","duration":${seconds(code)}}"""
        }
        FakeSpotify.html(request, if (isrc == null) """{"data":[$songs]}""" else codes.toMap().getValue(isrc)())
    }

    @Test
    fun anArtistNoneOfWhoseSongsDeezerFindsByTheNameIsFoundByTheirOwnMostPlayed() {
        // What Deezer and TIDAL answered for "Can" on 2026-11-30, trimmed: Deezer's 10 songs by the name are others',
        // and its artist search has two of the name, "CAN" with 32,304 fans and "Can" with 61. One alone opens, its fans untold.
        var artists = """{"data":[{"id":196,"name":"The Cranberries"},{"id":2344,"name":"CAN"}],"total":2}"""
        var top = tidalFixture("deezer-artist-top-can")
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/track" -> tidalFixture("deezer-search-track-can")
                "/search/artist" -> artists
                "/artist/2344/top" -> top
                "/track/75457546" -> tidalFixture("deezer-track-can")
                else -> tidalFixture("tidal-tracks-isrc-can")
            }
            FakeSpotify.html(request, body)
        }
        val can = MusicMetadata("Can", "", ItemType.ARTIST)
        assertEquals("https://tidal.com/browse/artist/3544811", find(MusicService.TIDAL, can))
        assertEquals("DEX170420804", fake.requestedUrls.last().toHttpUrl().queryParameter("isrc"))
        assertTrue(fake.requestedUrls.any { it.endsWith("/artist/2344/top?limit=1") })
        // Two artists of the name: CAN, with over 100 times the other Can's fans, is the one.
        artists = tidalFixture("deezer-search-artist-can")
        fake.requestedUrls.clear()
        assertEquals("https://tidal.com/browse/artist/3544811", find(MusicService.TIDAL, can))
        assertTrue(fake.requestedUrls.any { it.endsWith("/artist/2344/top?limit=1") })
        assertTrue(fake.requestedUrls.none { "/artist/10671621" in it })
        // The link names which: Deezer's own link to CAN finds them, with no search by the name.
        val link = requireNotNull(MusicLinks.linkFor("https://www.deezer.com/artist/2344"))
        fake.requestedUrls.clear()
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/3544811"), runBlocking { matcher().lookup(MusicService.TIDAL, can, link = link) }.match)
        assertTrue(fake.requestedUrls.none { "/search/" in it })
        // No artist of that name on Deezer, or none of their songs: TIDAL's search, with nothing more asked.
        top = """{"data":[],"total":0}"""
        assertEquals(ExactMatcher.Match.Missing, runBlocking { matcher().lookup(MusicService.TIDAL, can, link = link) }.match)
        artists = """{"data":[{"id":196,"name":"The Cranberries"}],"total":1}"""
        fake.requestedUrls.clear()
        assertNull(find(MusicService.TIDAL, can))
        assertTrue(fake.requestedUrls.none { "/top" in it || "api.tidal.com" in it })
    }

    private fun lowOnDeezer(artists: () -> String = { tidalFixture("deezer-search-artist-low") }) {
        fake.handler = { request -> FakeSpotify.html(request, lowOnDeezer(request, artists())) }
    }

    @Test
    fun anArtistNamedLikeOthersOnDeezerIsTheOneWithFarTheMostFans() {
        // The band Low, with 22,813 fans, against another Low listed first with 66, and two more with 2 and 1.
        lowOnDeezer()
        val found = ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151")
        assertEquals(found, runBlocking { matcher().lookFor(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST)) })
        assertTrue(fake.requestedUrls.any { it.endsWith("/artist/4377/top?limit=1") })
        assertTrue(fake.requestedUrls.none { "/artist/15067435" in it })
        // Spotify's link to Low names no Deezer artist, so it's the name alone there too.
        val spotify = requireNotNull(MusicLinks.linkFor("https://open.spotify.com/artist/0wz0jO9anccPzH04N7FLBH"))
        fake.requestedUrls.clear()
        assertEquals(found, runBlocking { matcher().lookup(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST), link = spotify) }.match)
        assertTrue(fake.requestedUrls.any { it.endsWith("/artist/4377/top?limit=1") })
    }

    @Test
    fun yelloIsFoundAmongThreeArtistsOfTheName() {
        // What Deezer and TIDAL answered for "Yello" on 2026-11-30, trimmed: none of Deezer's songs by the name is
        // Yello's; its artist search has Yello with 46,509 fans and two others named so with 20 and 26. TIDAL credits
        // the song to three artists named Yello; its most played copy is the band's.
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/track" -> tidalFixture("deezer-search-track-yello")
                "/search/artist" -> tidalFixture("deezer-search-artist-yello")
                "/artist/3353/top" -> tidalFixture("deezer-artist-top-yello")
                "/track/131741644" -> tidalFixture("deezer-track-yello")
                else -> tidalFixture("tidal-tracks-isrc-yello")
            }
            FakeSpotify.html(request, body)
        }
        assertEquals("https://tidal.com/browse/artist/71663554", find(MusicService.TIDAL, MusicMetadata("Yello", "", ItemType.ARTIST)))
        assertEquals("DEUM70500258", fake.requestedUrls.last().toHttpUrl().queryParameter("isrc"))
    }

    @Test
    fun anArtistWithFewerThanAHundredTimesTheFansOfAnotherOfTheNameIsSearchedFor() {
        var artists = ""
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/track" -> """{"data":[]}"""
                "/search/artist" -> artists
                "/artist/1/top" -> """{"data":[{"id":10}]}"""
                "/track/10" -> """{"id":10,"isrc":"QZ0000000010"}"""
                else -> """{"items":[{"id":5,"popularity":1,"artists":[{"id":100,"name":"The Quiet Harbor"}]}]}"""
            }
            FakeSpotify.html(request, body)
        }
        val harbor = MusicMetadata("The Quiet Harbor", "", ItemType.ARTIST)
        fun fans(first: String, second: String) {
            artists = """{"data":[{"id":2,"name":"The Quiet Harbor","nb_fan":$second},{"id":1,"name":"The Quiet Harbor","nb_fan":$first}]}"""
            fake.requestedUrls.clear()
        }
        fans("10000", "100")
        assertEquals("https://tidal.com/browse/artist/100", find(MusicService.TIDAL, harbor))
        // Under 100 times, either may be the one: TIDAL's search, with nothing more asked. 149 is under 100 times 1.5,
        // as the extension reads it too, though 1.5 cut to a whole 1 would make it over.
        for ((first, second) in listOf("9999" to "100", "9900" to "100", "0" to "0", "10000" to "null", "\"many\"" to "1", "149" to "1.5")) {
            fans(first, second)
            assertNull("$first against $second", find(MusicService.TIDAL, harbor))
            assertTrue(fake.requestedUrls.none { "/top" in it || "api.tidal.com" in it })
        }
        // Deezer telling no fans for one: TIDAL's search.
        artists = """{"data":[{"id":1,"name":"The Quiet Harbor","nb_fan":10000},{"id":2,"name":"The Quiet Harbor"}]}"""
        assertNull(find(MusicService.TIDAL, harbor))
    }

    @Test
    fun aDeezerArtistLinkFindsItsOwnArtistOnTidalThoughAnotherOfTheNameIsListedFirst() {
        lowOnDeezer()
        val link = requireNotNull(MusicLinks.linkFor("https://www.deezer.com/en/artist/4377"))
        val lookup = runBlocking { matcher().lookup(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST), link = link) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151"), lookup.match)
        assertEquals(
            listOf("/artist/4377/top", "/track/1928552717", "/v1/tracks"),
            fake.requestedUrls.map { it.toHttpUrl().encodedPath }
        )
    }

    @Test
    fun aDeezerArtistWithNoMostPlayedSongsIsFoundByTheirFirstAlbumsSong() {
        // What Deezer and TIDAL answered for Low from Argentina on 2026-11-30, trimmed: no most played songs, though the
        // albums were all there. TIDAL credits the first album's first song to the band.
        var top = """{"data":[],"total":0}"""
        var albums = tidalFixture("deezer-artist-albums-low")
        var tracks = tidalFixture("deezer-album-tracks-low")
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/artist/4377/top" -> top
                "/artist/4377/albums" -> albums
                "/album/231399652/tracks" -> tracks
                else -> if (request.url.queryParameter("isrc") == "USSUB2143501") tidalFixture("tidal-tracks-isrc-low-newest") else """{"items":[]}"""
            }
            FakeSpotify.html(request, body)
        }
        val link = requireNotNull(MusicLinks.linkFor("https://www.deezer.com/artist/4377"))
        suspend fun found() = matcher().lookup(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST), link = link).match
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151"), runBlocking { found() })
        assertEquals(
            listOf("/artist/4377/top", "/artist/4377/albums", "/album/231399652/tracks", "/v1/tracks"),
            fake.requestedUrls.map { it.toHttpUrl().encodedPath }
        )
        // An answer with no list at all is no songs too.
        top = "{}"
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151"), runBlocking { found() })
        // No album, or an album with no songs: TIDAL's search, with TIDAL not asked.
        for ((noAlbums, noTracks) in listOf(
            """{"data":[],"total":0}""" to tracks, "{}" to tracks, albums to """{"data":[],"total":0}""", albums to "{}"
        )) {
            albums = noAlbums
            tracks = noTracks
            fake.requestedUrls.clear()
            assertEquals("$noAlbums $noTracks".take(80), ExactMatcher.Match.Missing, runBlocking { found() })
            assertTrue(fake.requestedUrls.none { "api.tidal.com" in it })
        }
    }

    @Test
    fun aSongOnACompilationUnderDeezersFirstCodeOpensTheMostPlayedCopyOnTidal() = runBlocking {
        // What Deezer and TIDAL answered from Argentina on 2026-11-30, trimmed. Deezer's first song is on a compilation, whose
        // code TIDAL has only that compilation under; the next code has the song on its own album, played twice as much.
        // Deezer's two other songs by the name are another artist's and a remix, so no third code is asked.
        fake.handler = { request ->
            val body = when (request.url.queryParameter("isrc")) {
                null -> tidalFixture("deezer-search-track-isrc-argentina")
                "GBARL0600786" -> tidalFixture("tidal-tracks-isrc-compilation")
                "GBARL9300135" -> tidalFixture("tidal-tracks-isrc")
                else -> """{"items":[],"totalNumberOfItems":0}"""
            }
            FakeSpotify.html(request, body)
        }
        val song = MusicMetadata("Never Gonna Give You Up", "Rick Astley", lengthMs = 214_000)
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/track/491206012"), matcher().lookFor(MusicService.TIDAL, song))
        assertEquals(
            setOf("GBARL0600786", "GBARL9300135"),
            fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("isrc") }.toSet()
        )
    }

    @Test
    fun aDeezerLinksOwnArtistIsKeptForTheLinkAloneAcrossLaunches() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            lowOnDeezer()
            val link = requireNotNull(MusicLinks.linkFor("https://www.deezer.com/artist/4377"))
            val low = MusicMetadata("Low", "", ItemType.ARTIST)
            val found = ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151")
            fun launched() = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined))
            assertEquals(found, launched().lookup(MusicService.TIDAL, low, link = link).match)
            // Launched again, offline: the link's answer is kept, so nothing is asked again.
            fake.handler = { throw IOException("offline") }
            fake.requestedUrls.clear()
            val again = launched()
            assertEquals(found, again.lookup(MusicService.TIDAL, low, link = link).match)
            assertEquals(emptyList<String>(), fake.requestedUrls)
            // The name without the link isn't given the link's answer: it's looked for, and offline, not found.
            assertEquals(ExactMatcher.Match.Failed, again.lookup(MusicService.TIDAL, low).match)
            assertTrue(fake.requestedUrls.isNotEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun aLinkKeptWithAnArtistThatIsNoDeezerArtistsLeavesItToTheName() {
        // A Spotify artist's link, or a Deezer song's, names no Deezer artist, so Low is found by the name: no ID in
        // either is read as a Deezer artist's.
        lowOnDeezer()
        val found = ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151")
        for (url in listOf("https://open.spotify.com/artist/0wz0jO9anccPzH04N7FLBH", "https://www.deezer.com/track/15067435")) {
            fake.requestedUrls.clear()
            assertEquals(url, found, runBlocking { matcher().lookFor(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST, url = url)) })
            assertTrue(url, fake.requestedUrls.any { it.endsWith("/artist/4377/top?limit=1") })
            assertTrue(url, fake.requestedUrls.none { "/artist/15067435/" in it || "/artist/0wz0jO9anccPzH04N7FLBH/" in it })
        }
    }

    @Test
    fun aLinksAnswerIsTheLinksAlone() = runBlocking {
        // A Deezer song's link opened in TIDAL, and a Deezer artist's opened in SoundCloud, are found by the name, but what
        // a link names isn't always told apart by its name, so each answer is the link's, not the name's.
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            fun launched() = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined))
            fake.handler = { request ->
                val body = when (request.url.encodedPath) {
                    "/search/track" -> """{"data":[{"title":"Song","artist":{"name":"Band"},"isrc":"X1"}]}"""
                    else -> """{"items":[{"id":9,"title":"Song","artists":[{"id":3,"name":"Band"}],"popularity":1}]}"""
                }
                FakeSpotify.html(request, body)
            }
            val song = MusicMetadata("Song", "Band")
            val songFound = ExactMatcher.Match.Found("https://tidal.com/browse/track/9")
            val songLink = requireNotNull(MusicLinks.linkFor("https://www.deezer.com/track/3135556"))
            assertEquals(songFound, launched().lookup(MusicService.TIDAL, song, link = songLink).match)
            soundCloud { """[{"username":"Band","verified":true,"permalink_url":"https://soundcloud.com/band"}]""" }
            val band = MusicMetadata("Band", "", ItemType.ARTIST)
            val bandFound = ExactMatcher.Match.Found("https://soundcloud.com/band")
            val artistLink = requireNotNull(MusicLinks.linkFor("https://www.deezer.com/artist/4377"))
            assertEquals(bandFound, launched().lookup(MusicService.SOUNDCLOUD, band, link = artistLink).match)
            // Launched again, offline: each link gets its answer, with nothing asked.
            fake.handler = { throw IOException("offline") }
            fake.requestedUrls.clear()
            val again = launched()
            assertEquals(songFound, again.lookup(MusicService.TIDAL, song, link = songLink).match)
            assertEquals(bandFound, again.lookup(MusicService.SOUNDCLOUD, band, link = artistLink).match)
            assertEquals(emptyList<String>(), fake.requestedUrls)
            // The name alone isn't given either: it's looked for, and offline, not found.
            assertEquals(ExactMatcher.Match.Failed, again.lookup(MusicService.TIDAL, song).match)
            assertEquals(ExactMatcher.Match.Failed, again.lookup(MusicService.SOUNDCLOUD, band).match)
            assertTrue(fake.requestedUrls.isNotEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    /** Made up: Deezer and TIDAL with one album, Record by Band, which TIDAL has as album 8. */
    private fun recordOnTidal() {
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/album" -> """{"data":[{"id":1,"title":"Record","artist":{"name":"Band"}}]}"""
                "/album/1" -> """{"id":1,"upc":"123"}"""
                else -> """{"items":[{"id":8,"title":"Record","artists":[{"name":"Band"}]}]}"""
            }
            FakeSpotify.html(request, body)
        }
    }

    private fun albumSearches() = fake.requestedUrls.count { it.toHttpUrl().encodedPath == "/search/album" }

    /** [test] with matchers that keep their answers in one place, as each launch of the app does. */
    private fun withKeptLookups(test: suspend (launched: () -> ExactMatcher) -> Unit) = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            test { ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)) }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun twoAppleAlbumLinksOfOneNameAreEachLookedUpOnce() = withKeptLookups { launched ->
        // Apple's lookup gives no address for an album, so a standard and a deluxe one it names alike read the same: only
        // the link tells them apart.
        recordOnTidal()
        val record = MusicMetadata("Record", "Band", ItemType.ALBUM)
        val found = ExactMatcher.Match.Found("https://tidal.com/browse/album/8")
        val matcher = launched()
        val standard = requireNotNull(MusicLinks.linkFor("https://music.apple.com/us/album/record/1500000001"))
        val deluxe = requireNotNull(MusicLinks.linkFor("https://music.apple.com/us/album/record/1500000002"))
        assertEquals(found, matcher.lookup(MusicService.TIDAL, record, link = standard).match)
        assertEquals(1, albumSearches())
        assertEquals(found, matcher.lookup(MusicService.TIDAL, record, link = deluxe).match)
        assertEquals(2, albumSearches())
        // Each again is its own answer, with nothing asked.
        assertEquals(found, matcher.lookup(MusicService.TIDAL, record, link = standard).match)
        assertEquals(found, matcher.lookup(MusicService.TIDAL, record, link = deluxe).match)
        assertEquals(2, albumSearches())
    }

    @Test
    fun aSongKnownByNameIsRememberedByTheName() = withKeptLookups { launched ->
        // A song Pixel Now Playing names comes as a Google search, of no service, so the name is all there is to keep it by.
        recordOnTidal()
        val record = MusicMetadata("Record", "Band", ItemType.ALBUM)
        val named = MusicLink(null, ItemType.ALBUM, "Record Band", "https://www.google.com/search?q=Record+Band")
        val matcher = launched()
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/8"), matcher.lookup(MusicService.TIDAL, record, link = named).match)
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/8"), matcher.lookup(MusicService.TIDAL, record).match)
        assertEquals(1, albumSearches())
    }

    @Test
    fun anAnswerKeptByTheNameBeforeLinksCountedIsNoLinksAnswer() = withKeptLookups { launched ->
        // What a phone kept before is under the name alone, which may be another album of the name: a link is looked up again.
        recordOnTidal()
        val record = MusicMetadata("Record", "Band", ItemType.ALBUM)
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/8"), launched().lookup(MusicService.TIDAL, record).match)
        fake.handler = { throw IOException("offline") }
        fake.requestedUrls.clear()
        val deluxe = requireNotNull(MusicLinks.linkFor("https://music.apple.com/us/album/record/1500000002"))
        assertEquals(ExactMatcher.Match.Failed, launched().lookup(MusicService.TIDAL, record, link = deluxe).match)
        assertEquals(1, albumSearches())
    }

    @Test
    fun aLessKnownArtistsSongFirstInDeezersSongSearchDoesNotDecideTheArtist() {
        // What Deezer and TIDAL answered for Low on 2026-12-06, trimmed: the song search had the band's "Just Like Christmas"
        // and, after it, a song by another Low with 2 fans, here moved ahead of it. TIDAL credits that song to another Low.
        val namesakeFirst = tidalFixture("deezer-search-track-low-namesake-first")
        var songs = namesakeFirst
        var artists = tidalFixture("deezer-search-artist-low")
        fake.handler = { request ->
            val body = when (request.url.queryParameter("isrc")) {
                "USANG2638828" -> tidalFixture("tidal-tracks-isrc-low-namesake-song")
                "USI4R0401462" -> tidalFixture("tidal-tracks-isrc-low-christmas")
                else -> if (request.url.encodedPath == "/search/track") songs else lowOnDeezer(request, artists)
            }
            FakeSpotify.html(request, body)
        }
        fun isrcsAsked() = fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("isrc") }
        fun withoutSongsOf(id: Long) = JSONObject(namesakeFirst).getJSONArray("data").objects()
            .filter { it.getJSONObject("artist").getLong("id") != id }.let { """{"data":${JSONArray(it)}}""" }
        val low = MusicMetadata("Low", "", ItemType.ARTIST)
        val band = "https://tidal.com/browse/artist/19151"
        // The band has far the most fans, so their own song in the search gives the code, with nothing more asked of Deezer.
        assertEquals(band, find(MusicService.TIDAL, low))
        assertEquals(listOf("USI4R0401462"), isrcsAsked())
        assertTrue(fake.requestedUrls.none { "/top" in it })
        // Without the band's song there, their most played, not the other Low's song.
        songs = withoutSongsOf(4377)
        fake.requestedUrls.clear()
        assertEquals(band, find(MusicService.TIDAL, low))
        assertEquals(listOf("QM24S2204917"), isrcsAsked())
        // Fans too close to tell: TIDAL's search, though Deezer found a song of the name.
        artists = """{"data":[{"id":4377,"name":"Low","nb_fan":22813},{"id":413552201,"name":"Low","nb_fan":2000}]}"""
        songs = namesakeFirst
        fake.requestedUrls.clear()
        assertNull(find(MusicService.TIDAL, low))
        assertTrue(fake.requestedUrls.none { "api.tidal.com" in it })
        // The artist search with none of the name: the song search's artists of it, whose fans it doesn't tell, so one
        // only when there's no other. Two Lows there is TIDAL's search.
        artists = """{"data":[{"id":189,"name":"Lenny Kravitz","nb_fan":1887371}]}"""
        assertNull(find(MusicService.TIDAL, low))
        assertTrue(fake.requestedUrls.none { "api.tidal.com" in it })
        songs = withoutSongsOf(413552201)
        fake.requestedUrls.clear()
        assertEquals(band, find(MusicService.TIDAL, low))
        assertEquals(listOf("USI4R0401462"), isrcsAsked())
    }

    @Test
    fun theArtistWithTheMostFansIsTakenWhenDeezersFirstSongOfTheNameIsTheirsToo() {
        // What Deezer and TIDAL answered for Live on 2026-12-06, trimmed: the artist search has the band with 87,740 fans,
        // Liv.E, whose name reads the same, with 1,684, and another Live with 534, so the band has 52 times the next one's
        // fans, under the fans rule's 100. The first song of the name in the song search is the band's "Lightning Crashes".
        val own = tidalFixture("deezer-search-track-live")
        var songs = own
        var artists = tidalFixture("deezer-search-artist-live")
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/track" -> songs
                "/search/artist" -> artists
                else -> tidalFixture("tidal-tracks-isrc-live")
            }
            FakeSpotify.html(request, body)
        }
        val live = MusicMetadata("Live", "", ItemType.ARTIST)
        assertEquals("https://tidal.com/browse/artist/3425", find(MusicService.TIDAL, live))
        assertEquals(listOf("USRR29442180"), fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("isrc") })
        // Another Live's song first is no sign: TIDAL's search, with TIDAL not asked.
        val data = JSONObject(own).getJSONArray("data")
        songs = """{"data":${JSONArray(listOf(JSONObject().put("title", "Night").put("isrc", "QZ0000000001")
            .put("artist", JSONObject().put("id", 13556541).put("name", "Live"))) + data.objects())}}"""
        fake.requestedUrls.clear()
        assertNull(find(MusicService.TIDAL, live))
        assertTrue(fake.requestedUrls.none { "api.tidal.com" in it })
        // Nor is the band's song first when another of the name has as many fans.
        songs = own
        artists = """{"data":[{"id":168,"name":"Live","nb_fan":87740},{"id":12948063,"name":"Liv.E","nb_fan":87740}]}"""
        assertNull(find(MusicService.TIDAL, live))
        assertTrue(fake.requestedUrls.none { "api.tidal.com" in it })
    }

    @Test
    fun anArtistDeezerDoesntListIsFoundOnTidalByTheCodesMusicBrainzGivesForTheLink() = runBlocking {
        // What Deezer and TIDAL answered for Love, Arthur Lee's band, on 2026-12-06, trimmed: Deezer's searches for the
        // name list no Love, and TIDAL credits the band's "Signed D.C." to them. MusicBrainz's codes for the band's
        // Spotify page are the first five it gave, see MusicBrainzTest.
        val codes = listOf("USEE10180954", "USEE10180966", "USEE10180962", "USEE10609238", "USRH10802825")
        var linked: List<String>? = codes
        val asked = mutableListOf<MusicLink>()
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/track" -> tidalFixture("deezer-search-track-love")
                "/search/artist" -> tidalFixture("deezer-search-artist-love")
                else -> if (request.url.queryParameter("isrc") == "USEE10180966") tidalFixture("tidal-tracks-isrc-love-USEE10180966") else NO_TIDAL_COPY
            }
            FakeSpotify.html(request, body)
        }
        val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, linkedArtistIsrcs = { link, named ->
            // MusicBrainz's artist for the page has to go by the name looked for.
            assertTrue(named("Love"))
            // As Deezer's and TIDAL's names are taken: case and accents aside, but every word.
            assertTrue(named("LOVE"))
            assertTrue(named("Lóve"))
            assertFalse(named("Lovely"))
            assertFalse(named("The Love"))
            asked += link
            linked
        })
        val love = MusicMetadata("Love", "", ItemType.ARTIST)
        val link = requireNotNull(MusicLinks.linkFor("https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"))
        // TIDAL is asked by the first three codes at once, and the first with the band opens, though the first code has none.
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/13735"), matcher.lookup(MusicService.TIDAL, love, link = link).match)
        assertEquals(listOf(link), asked)
        assertEquals(codes.take(3).toSet(), fake.requestedUrls.mapNotNull { it.toHttpUrl().queryParameter("isrc") }.toSet())
        // No link, only the name: MusicBrainz isn't asked, and TIDAL's search opens.
        assertEquals(ExactMatcher.Match.Missing, matcher.lookup(MusicService.TIDAL, love).match)
        assertEquals(1, asked.size)
        // MusicBrainz knowing no one for the link is none; MusicBrainz not answering is no answer, asked again next time.
        linked = emptyList()
        val other = requireNotNull(MusicLinks.linkFor("https://music.youtube.com/channel/UCs1lMnTZ5QWnvlSGSaeod2g"))
        assertEquals(ExactMatcher.Match.Missing, matcher.lookup(MusicService.TIDAL, love, link = other).match)
        linked = null
        val apple = requireNotNull(MusicLinks.linkFor("https://music.apple.com/us/artist/love/4049"))
        assertEquals(ExactMatcher.Match.Failed, matcher.lookup(MusicService.TIDAL, love, link = apple).match)
        linked = codes
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/13735"), matcher.lookup(MusicService.TIDAL, love, link = apple).match)
        assertEquals(listOf(link, other, apple, apple), asked)
        // A matcher given no MusicBrainz knows no codes for the link, so TIDAL's search opens.
        val alone = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined)
        assertEquals(ExactMatcher.Match.Missing, alone.lookup(MusicService.TIDAL, love, link = link).match)
    }

    @Test
    fun anArtistDeezerSettlesIsntAskedOfMusicBrainz() {
        // The band Low has far the most fans of the Lows on Deezer, so their Spotify page isn't looked up.
        lowOnDeezer()
        val asked = mutableListOf<MusicLink>()
        val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, linkedArtistIsrcs = { link, _ -> asked += link; null })
        val link = requireNotNull(MusicLinks.linkFor("https://open.spotify.com/artist/0wz0jO9anccPzH04N7FLBH"))
        val lookup = runBlocking { matcher.lookup(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST), link = link) }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151"), lookup.match)
        assertEquals(emptyList<MusicLink>(), asked)
    }

    @Test
    fun theOnlyArtistOfTheNameOnDeezerIsFoundOnTidal() {
        lowOnDeezer {
            val artists = JSONObject(tidalFixture("deezer-search-artist-low")).getJSONArray("data").objects()
            """{"data":${JSONArray(artists.filter { it.optString("name") != "Low" || it.optLong("id") == 4377L })}}"""
        }
        assertEquals("https://tidal.com/browse/artist/19151", find(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST)))
        assertTrue(fake.requestedUrls.any { it.endsWith("/artist/4377/top?limit=1") })
    }

    /** Real rows of Deezer's song search for Low on 2026-12-06, those by the Deezer [artists], in that order. */
    private fun lowSongs(vararg artists: Long): String = JSONObject(tidalFixture("deezer-search-track-low-namesake-first")).getJSONArray("data").objects()
        .filter { it.getJSONObject("artist").getLong("id") in artists }.sortedBy { artists.indexOf(it.getJSONObject("artist").getLong("id")) }
        .let { """{"data":${JSONArray(it)}}""" }

    private val lowLink = requireNotNull(MusicLinks.linkFor("https://open.spotify.com/artist/0wz0jO9anccPzH04N7FLBH"))

    @Test
    fun deezersTwoSearchesDisagreeingOnWhoTheArtistIsLeaveItToTheLink() = runBlocking {
        // The band's "Just Like Christmas" first in the song search and another Low's song after it, but an artist search
        // listing only that other Low, as one cut short could: neither search knows all the Lows, so neither decides.
        val onlyNamesake = JSONObject(tidalFixture("deezer-search-artist-low")).getJSONArray("data").objects()
            .filter { it.getLong("id") == 413552201L }.let { """{"data":${JSONArray(it)}}""" }
        fake.handler = { request ->
            val body = when {
                request.url.encodedPath == "/search/track" -> lowSongs(4377, 413552201)
                request.url.encodedPath == "/search/artist" -> onlyNamesake
                request.url.queryParameter("isrc") == "USI4R0401462" -> tidalFixture("tidal-tracks-isrc-low-christmas")
                else -> tidalFixture("tidal-tracks-isrc-low-namesake-song")
            }
            FakeSpotify.html(request, body)
        }
        val low = MusicMetadata("Low", "", ItemType.ARTIST)
        var linked: List<String>? = emptyList()
        val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, linkedArtistIsrcs = { _, _ -> linked })
        // MusicBrainz knowing no one for the link: TIDAL's search, with TIDAL not asked.
        assertEquals(ExactMatcher.Match.Missing, matcher.lookup(MusicService.TIDAL, low, link = lowLink).match)
        assertTrue(fake.requestedUrls.none { "api.tidal.com" in it })
        // MusicBrainz giving the band's code for the link: the band.
        linked = listOf("USI4R0401462")
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151"), matcher.lookup(MusicService.TIDAL, low, link = lowLink).match)
    }

    @Test
    fun anArtistSearchThatCantBackTheSongSearchLetsTheLinkSayFirst() = runBlocking {
        // Only the other Low's song in the song search, and an artist search that finds no one or fails: the song alone
        // would open that Low for a link to the band.
        for ((what, artists) in listOf<Pair<String, (Request) -> Response>>(
            "no one" to { request -> FakeSpotify.html(request, """{"data":[]}""") },
            "failing" to { request -> FakeSpotify.html(request, "", code = 503) },
        )) {
            fake.handler = { request ->
                when {
                    request.url.encodedPath == "/search/artist" -> artists(request)
                    request.url.encodedPath == "/search/track" -> FakeSpotify.html(request, lowSongs(413552201))
                    request.url.queryParameter("isrc") == "USI4R0401462" -> FakeSpotify.html(request, tidalFixture("tidal-tracks-isrc-low-christmas"))
                    else -> FakeSpotify.html(request, tidalFixture("tidal-tracks-isrc-low-namesake-song"))
                }
            }
            val low = MusicMetadata("Low", "", ItemType.ARTIST)
            var linked: List<String>? = listOf("USI4R0401462")
            val asked = mutableListOf<MusicLink>()
            val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, linkedArtistIsrcs = { link, _ -> asked += link; linked })
            // MusicBrainz giving the band's code for the link: the band.
            assertEquals(what, ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151"), matcher.lookup(MusicService.TIDAL, low, link = lowLink).match)
            assertEquals(what, listOf(lowLink), asked)
            // MusicBrainz naming no one, or not answering: the song search says alone, as with no link, and MusicBrainz is asked once.
            for (none in listOf(emptyList<String>(), null)) {
                linked = none
                asked.clear()
                assertEquals(what, ExactMatcher.Match.Found("https://tidal.com/browse/artist/40977172"), matcher.lookup(MusicService.TIDAL, low, link = lowLink).match)
                assertEquals(what, listOf(lowLink), asked)
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun theSongSearchIsGivenUpOnceMusicBrainzHasSaid() = runTest {
        // Only the other Low's song in the song search, an artist search that finds no one, and TIDAL holding that song's
        // answer until the lookup is over; MusicBrainz gives the band's code for the link once the song search has asked.
        val tidalMayAnswer = CountDownLatch(1)
        val askedForTheSong = CompletableDeferred<Unit>()
        val tidalAsked = CountDownLatch(1)
        val bandRead = AtomicBoolean()
        fake.handler = { request ->
            when {
                request.url.encodedPath == "/search/artist" -> FakeSpotify.html(request, """{"data":[]}""")
                request.url.encodedPath == "/search/track" -> FakeSpotify.html(request, lowSongs(413552201))
                request.url.queryParameter("isrc") == "USI4R0401462" -> {
                    val response = FakeSpotify.html(request, tidalFixture("tidal-tracks-isrc-low-christmas"))
                    // Read and closed by the lookup, on the test's clock: the link's TIDAL answer is in.
                    val read = object : ForwardingSource(response.body.source()) {
                        override fun close() = super.close().also { bandRead.set(true) }
                    }
                    response.newBuilder().body(read.buffer().asResponseBody(response.body.contentType())).build()
                }
                else -> {
                    askedForTheSong.complete(Unit)
                    tidalAsked.countDown()
                    tidalMayAnswer.await(30, SECONDS)
                    FakeSpotify.html(request, tidalFixture("tidal-tracks-isrc-low-namesake-song"))
                }
            }
        }
        // Whether the song's TIDAL request was called off, looked at once TIDAL lets it go, ahead of the fake.
        val songCalledOff = CompletableDeferred<Boolean>()
        val client = fake.client().newBuilder().apply {
            interceptors().add(0, Interceptor { chain ->
                try {
                    chain.proceed(chain.request())
                } finally {
                    if (chain.request().url.queryParameter("isrc") == "USANG2638828") songCalledOff.complete(chain.call().isCanceled())
                }
            })
        }.build()
        // The lookup's clock is the test's, so a lookup that waits on TIDAL's held answer runs out of its 5 s at once
        // when the test moves the clock on, and fails, instead of hanging until TIDAL lets go.
        val matcher = ExactMatcher(
            client, "AR", StandardTestDispatcher(testScheduler), timeoutMs = 5_000,
            linkedArtistIsrcs = { _, _ -> askedForTheSong.await(); listOf("USI4R0401462") }, lookupTime = testScheduler.timeSource
        )
        val lookup = async { matcher.lookup(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST), link = lowLink).match }
        try {
            testScheduler.runCurrent()
            val deadline = System.nanoTime() + 30_000_000_000L
            while (tidalAsked.count > 0L || !bandRead.get()) {
                assertTrue("TIDAL was asked for both songs", System.nanoTime() < deadline)
                testScheduler.runCurrent()
                Thread.sleep(1)
            }
            // Nothing else is on its way now but TIDAL's held answer for the song: what the link found is taken at once,
            // or the lookup's own time runs out as the clock moves on.
            testScheduler.runCurrent()
            testScheduler.advanceTimeBy(5_000)
            testScheduler.runCurrent()
            // The band opens as MusicBrainz says, without waiting on TIDAL's answer for the song.
            assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151"), lookup.await())
        } finally {
            tidalMayAnswer.countDown()
        }
        // And the song's request is called off, not left to read TIDAL's answer for nothing.
        assertTrue(songCalledOff.await())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aSlowMusicBrainzLeavesTheSongSearchsArtistTimeToOpenHoweverLongDeezerTook() = runTest {
        // A 5 s lookup: Deezer answers at 2.5 s, with only the band's song in the song search and an artist search that
        // finds no one; TIDAL answers for the song 0.3 s later, and MusicBrainz never does.
        val deezerAsked = CountDownLatch(1)
        val deezerMayAnswer = CountDownLatch(1)
        val tidalAsked = CountDownLatch(1)
        val tidalMayAnswer = CountDownLatch(1)
        val tidalRead = AtomicBoolean()
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/search/artist", "/search/track" -> {
                    deezerAsked.countDown()
                    deezerMayAnswer.await(30, SECONDS)
                    FakeSpotify.html(request, if (request.url.encodedPath == "/search/track") lowSongs(4377) else """{"data":[]}""")
                }
                else -> {
                    tidalAsked.countDown()
                    tidalMayAnswer.await(30, SECONDS)
                    val response = FakeSpotify.html(request, tidalFixture("tidal-tracks-isrc-low-christmas"))
                    // Read and closed by the lookup, on the test's clock: TIDAL's answer is in.
                    val read = object : ForwardingSource(response.body.source()) {
                        override fun close() = super.close().also { tidalRead.set(true) }
                    }
                    response.newBuilder().body(read.buffer().asResponseBody(response.body.contentType())).build()
                }
            }
        }
        // The lookup's clock is the test's, so only the held answers move it.
        val matcher = ExactMatcher(
            fake.client(), "AR", StandardTestDispatcher(testScheduler), timeoutMs = 5_000,
            linkedArtistIsrcs = { _, _ -> awaitCancellation() }, lookupTime = testScheduler.timeSource
        )
        fun runUntil(what: String, done: () -> Boolean) {
            val deadline = System.nanoTime() + 30_000_000_000L
            while (!done()) {
                assertTrue(what, System.nanoTime() < deadline)
                testScheduler.runCurrent()
                Thread.sleep(1)
            }
        }
        val lookup = async { matcher.lookup(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST), link = lowLink).match }
        try {
            testScheduler.runCurrent()
            assertTrue("Deezer was asked", deezerAsked.await(30, SECONDS))
            testScheduler.advanceTimeBy(2_500)
            testScheduler.runCurrent()
            deezerMayAnswer.countDown()
            runUntil("TIDAL was asked for the song") { tidalAsked.count == 0L }
            testScheduler.advanceTimeBy(300)
            testScheduler.runCurrent()
            tidalMayAnswer.countDown()
            runUntil("TIDAL's answer was read") { tidalRead.get() }
            // MusicBrainz had three fifths of the lookup's time from its start, to 3 s; then the song's artist opens,
            // with the 2 s left, not a window counted from Deezer's answer that outlasts the lookup.
            assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151"), lookup.await())
            assertEquals(3_000L, testScheduler.currentTime)
        } finally {
            deezerMayAnswer.countDown()
            tidalMayAnswer.countDown()
        }
    }

    /** The requests a client has out, and how many of those a test holds on purpose, counted as OkHttp starts and ends each. */
    private open class Requests : EventListener() {
        val out = AtomicInteger()
        val held = AtomicInteger()
        override fun callStart(call: Call) {
            out.incrementAndGet()
        }
        override fun callEnd(call: Call) {
            out.decrementAndGet()
        }
        override fun callFailed(call: Call, ioe: IOException) {
            out.decrementAndGet()
        }
    }

    /**
     * What [lookup] comes to on the test's clock, which moves on 10 ms at a time, and only while no request of [requests]
     * is out but those held on purpose. OkHttp counts a call over on its own thread before it hands the answer on, so the
     * clock could run on past an answer it's handing on: a request answered in the lookup's time has to be answered on the
     * test's thread, by [FakeSpotify.inlineClient]. Only a request held until the lookup is over may be answered on
     * OkHttp's thread.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> TestScope.onTheTestsClock(requests: Requests, lookup: Deferred<T>): T {
        val deadline = System.nanoTime() + 60_000_000_000L
        while (!lookup.isCompleted) {
            assertTrue("the lookup ended", System.nanoTime() < deadline)
            testScheduler.runCurrent()
            if (requests.out.get() > requests.held.get()) Thread.sleep(1)
            else {
                testScheduler.advanceTimeBy(10)
                testScheduler.runCurrent()
            }
        }
        return lookup.await()
    }

    /** Love's Deezer, MusicBrainz and TIDAL, as on 2026-12-06, with MusicBrainz busy for the page's first [busy] asks, each asking for a second. */
    private fun loveOnBusyMusicBrainz(busy: Int, urlAsks: AtomicInteger) {
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/ws/2/url" -> if (urlAsks.incrementAndGet() <= busy) {
                    FakeSpotify.html(request, tidalFixture("musicbrainz-busy"), code = 503).newBuilder().header("Retry-After", "1").build()
                } else FakeSpotify.html(request, tidalFixture("musicbrainz-url-spotify-love"))
                "/ws/2/recording" -> FakeSpotify.html(request, tidalFixture("musicbrainz-recordings-isrc-love"))
                "/search/track" -> FakeSpotify.html(request, tidalFixture("deezer-search-track-love"))
                "/search/artist" -> FakeSpotify.html(request, tidalFixture("deezer-search-artist-love"))
                else -> FakeSpotify.html(request, if (request.url.queryParameter("isrc") == "USEE10180966") tidalFixture("tidal-tracks-isrc-love-USEE10180966") else NO_TIDAL_COPY)
            }
        }
    }

    private val loveLink = requireNotNull(MusicLinks.linkFor("https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"))

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aMusicBrainzBusyUntilItsFourthAskStillOpensTheTidalArtistWithinTheTimeALinkHas() = runTest {
        val urlAsks = AtomicInteger()
        loveOnBusyMusicBrainz(busy = 3, urlAsks)
        // Each call's thread held up a while once the call is over, before the answer is handed on, as a busy or
        // just-started machine holds it: the clock waits all the same.
        val requests = object : Requests() {
            override fun callEnd(call: Call) {
                super.callEnd(call)
                Thread.sleep(20)
            }
        }
        // Answered on the test's thread, so each answer is handed on before the clock can move.
        val client = fake.inlineClient().newBuilder().eventListener(requests).build()
        // The app's own MusicBrainz at its own pace, on the test's clock, as on the Samsung try, where it was busy for one link in three.
        val cache = LookupCache(File.createTempFile("musicbrainz", ".json").apply { delete(); deleteOnExit() }, Dispatchers.Unconfined)
        val brainz = MusicBrainz(client, "1", cache, MusicBrainz.Turn(testScheduler.timeSource), Dispatchers.Unconfined)
        val matcher = ExactMatcher(
            client, "AR", StandardTestDispatcher(testScheduler), linkedArtistIsrcs = brainz::linkedArtistIsrcs, lookupTime = testScheduler.timeSource
        )
        val lookup = async { matcher.lookup(MusicService.TIDAL, MusicMetadata("Love", "", ItemType.ARTIST), link = loveLink).match }
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/13735"), onTheTestsClock(requests, lookup))
        assertEquals(4, urlAsks.get())
        // Asked at 0, 1.1, 3.3 and 7.7 s, the recordings at 8.8 s: past a plain lookup's 5 s, inside the 12 s an artist's link has.
        assertTrue("${testScheduler.currentTime} ms", testScheduler.currentTime in 8_800L until 12_000L)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun onlyATidalArtistWithALinkHasLongerThanTheLookupsTime() = runTest {
        // A link kept with each, even where the app keeps none, so only what's looked for and where says how long it has.
        val artist = MusicMetadata("Love", "", ItemType.ARTIST, url = loveLink.url)
        val song = MusicMetadata("Alone Again Or", "Love", url = "https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8")
        for ((what, lookup, ms) in listOf(
            Triple("a TIDAL artist's link", Triple(MusicService.TIDAL, artist, loveLink), 12_000L),
            Triple("a TIDAL artist's name", Triple(MusicService.TIDAL, artist.copy(url = null), null), 5_000L),
            // Deezer's own artist page, which TIDAL's lookup reads on Deezer, not on MusicBrainz.
            Triple("a TIDAL artist's Deezer link", Triple(MusicService.TIDAL, artist.copy(url = null), requireNotNull(MusicLinks.linkFor("https://www.deezer.com/artist/27"))), 5_000L),
            Triple("a Deezer artist's link", Triple(MusicService.DEEZER, artist, loveLink), 5_000L),
            Triple("a TIDAL song", Triple(MusicService.TIDAL, song, null), 5_000L),
        )) {
            // Deezer never answers, so each lookup runs out of its own time.
            val deezerMayAnswer = CountDownLatch(1)
            val requests = Requests()
            fake.handler = { request ->
                requests.held.incrementAndGet()
                deezerMayAnswer.await(60, SECONDS)
                FakeSpotify.html(request, "", code = 503)
            }
            val client = fake.client().newBuilder().eventListener(requests).build()
            val matcher = ExactMatcher(
                client, "AR", StandardTestDispatcher(testScheduler), linkedArtistIsrcs = { _, _ -> awaitCancellation() },
                lookupTime = testScheduler.timeSource
            )
            val start = testScheduler.currentTime
            val (target, metadata, link) = lookup
            try {
                assertEquals(what, ExactMatcher.Match.Failed, onTheTestsClock(requests, async { matcher.lookup(target, metadata, link = link).match }))
                assertEquals(what, ms, testScheduler.currentTime - start)
            } finally {
                deezerMayAnswer.countDown()
            }
        }
    }

    @Test
    fun aDeezerArtistSearchThatFailsLeavesTheSongSearchToSay() {
        var songs = lowSongs(4377)
        fake.handler = { request ->
            when {
                request.url.encodedPath == "/search/artist" -> FakeSpotify.html(request, "", code = 503)
                request.url.encodedPath == "/search/track" -> FakeSpotify.html(request, songs)
                request.url.queryParameter("isrc") == "USI4R0401462" -> FakeSpotify.html(request, tidalFixture("tidal-tracks-isrc-low-christmas"))
                else -> FakeSpotify.html(request, tidalFixture("tidal-tracks-isrc-low-namesake-song"))
            }
        }
        val low = MusicMetadata("Low", "", ItemType.ARTIST)
        // Only the band's song of the name: the band, as before the artist search was asked.
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/19151"), runBlocking { matcher().lookup(MusicService.TIDAL, low) }.match)
        // Two Lows' songs and no fans to tell them apart: no answer, so it's looked up again, not TIDAL's search for good.
        songs = lowSongs(4377, 413552201)
        fake.requestedUrls.clear()
        assertEquals(ExactMatcher.Match.Failed, runBlocking { matcher().lookup(MusicService.TIDAL, low) }.match)
        assertTrue(fake.requestedUrls.none { "api.tidal.com" in it })
    }

    @Test
    fun deezersArtistOfTheNameWithNothingOnTidalStillLetsTheLinkSay() = runBlocking {
        // Love's real searches, with a made-up Love in the artist search: Deezer has no song of theirs, then one TIDAL credits to no Love.
        val withLove = JSONObject(tidalFixture("deezer-search-artist-love")).apply {
            getJSONArray("data").put(JSONObject().put("id", 999).put("name", "Love").put("nb_fan", 3))
        }.toString()
        var top = """{"data":[]}"""
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/track" -> tidalFixture("deezer-search-track-love")
                "/search/artist" -> withLove
                "/artist/999/top" -> top
                "/artist/999/albums" -> """{"data":[]}"""
                "/track/5" -> """{"id":5,"isrc":"QZ0000000005"}"""
                else -> if (request.url.queryParameter("isrc") == "USEE10180966") tidalFixture("tidal-tracks-isrc-love-USEE10180966") else NO_TIDAL_COPY
            }
            FakeSpotify.html(request, body)
        }
        val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, linkedArtistIsrcs = { _, _ -> listOf("USEE10180966") })
        val love = MusicMetadata("Love", "", ItemType.ARTIST)
        val link = requireNotNull(MusicLinks.linkFor("https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"))
        val band = ExactMatcher.Match.Found("https://tidal.com/browse/artist/13735")
        assertEquals(band, matcher.lookup(MusicService.TIDAL, love, link = link).match)
        top = """{"data":[{"id":5}]}"""
        fake.requestedUrls.clear()
        assertEquals(band, matcher.lookup(MusicService.TIDAL, love, link = link).match)
        assertTrue(fake.requestedUrls.any { it.toHttpUrl().queryParameter("isrc") == "QZ0000000005" })
    }

    @Test
    fun codesFromTheLinkOpenTheArtistOnlyWhenTidalAgreesOnWhoTheyAre() = runBlocking {
        // TIDAL's real answer for the band's "Signed D.C.", with a made-up second Love credited first on it.
        val band = tidalFixture("tidal-tracks-isrc-love-USEE10180966")
        val twoLoves = JSONObject(band).apply {
            getJSONArray("items").objects().forEach { item ->
                item.put("artists", JSONArray(listOf(JSONObject().put("id", 9999).put("name", "Love")) + item.getJSONArray("artists").objects()))
            }
        }.toString()
        var second = NO_TIDAL_COPY
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/search/track" -> tidalFixture("deezer-search-track-love")
                "/search/artist" -> tidalFixture("deezer-search-artist-love")
                else -> when (request.url.queryParameter("isrc")) {
                    "USEE10180966" -> twoLoves
                    "USEE10180954" -> second
                    else -> NO_TIDAL_COPY
                }
            }
            FakeSpotify.html(request, body)
        }
        val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, linkedArtistIsrcs = { _, _ -> listOf("USEE10180966", "USEE10180954", "USEE10180962") })
        val love = MusicMetadata("Love", "", ItemType.ARTIST)
        val link = requireNotNull(MusicLinks.linkFor("https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"))
        // Two Loves on the only copy found: TIDAL's search.
        assertEquals(ExactMatcher.Match.Missing, matcher.lookup(MusicService.TIDAL, love, link = link).match)
        // Another of the artist's recordings credited to the band alone says which of the two it is.
        second = band
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/13735"), matcher.lookup(MusicService.TIDAL, love, link = link).match)
    }

    @Test
    fun tidalFailingOnSomeOfTheLinksCodesLetsTheRestSayAndOnAllOfThemIsNoAnswer() = runBlocking {
        val codes = listOf("USEE10180966", "USEE10180954", "USEE10180962")
        var tidal = mapOf<String, String?>()
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/search/track" -> FakeSpotify.html(request, tidalFixture("deezer-search-track-love"))
                "/search/artist" -> FakeSpotify.html(request, tidalFixture("deezer-search-artist-love"))
                // null is TIDAL busy for that code.
                else -> tidal.getValue(request.url.queryParameter("isrc").orEmpty())
                    ?.let { FakeSpotify.html(request, it) } ?: FakeSpotify.html(request, "{}", code = 503)
            }
        }
        val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, linkedArtistIsrcs = { _, _ -> codes })
        val love = MusicMetadata("Love", "", ItemType.ARTIST)
        val link = requireNotNull(MusicLinks.linkFor("https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"))
        val band = tidalFixture("tidal-tracks-isrc-love-USEE10180966")
        // A code TIDAL doesn't answer for says nothing against the band the others name.
        tidal = mapOf(codes[0] to band, codes[1] to null, codes[2] to NO_TIDAL_COPY)
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/artist/13735"), matcher.lookup(MusicService.TIDAL, love, link = link).match)
        // With TIDAL naming no one, its not answering is no answer, so the artist is looked for again next time.
        tidal = mapOf(codes[0] to null, codes[1] to NO_TIDAL_COPY, codes[2] to NO_TIDAL_COPY)
        assertEquals(ExactMatcher.Match.Failed, matcher.lookup(MusicService.TIDAL, love, link = link).match)
        // TIDAL answering for each code and having none of them is TIDAL's search.
        tidal = codes.associateWith { NO_TIDAL_COPY }
        assertEquals(ExactMatcher.Match.Missing, matcher.lookup(MusicService.TIDAL, love, link = link).match)
    }

    @Test
    fun aTidalArtistFoundBeforeTheFansRuleRanOnTheSongSearchIsLookedUpAgain() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("lookups").toFile()
        try {
            lowOnDeezer()
            val cache = LookupCache(directory.resolve("lookups.json"), Dispatchers.Unconfined)
            // Another Low, as an earlier matcher could open for the band (Issue #1381).
            cache.keep("find@18|TIDAL|ARTIST|Low||", "https://tidal.com/browse/artist/40977172")
            val matcher = ExactMatcher(fake.client(), "AR", Dispatchers.Unconfined, cache)
            val band = "https://tidal.com/browse/artist/19151"
            assertEquals(band, matcher.find(MusicService.TIDAL, MusicMetadata("Low", "", ItemType.ARTIST)))
            assertEquals(band, cache.get("find@${matchVersion(MusicService.TIDAL, ItemType.ARTIST)}|TIDAL|ARTIST|Low||"))
        } finally {
            directory.deleteRecursively()
        }
    }

    /** SoundCloud with its key already read, answering searches with [results]. */
    private fun soundCloud(results: (String) -> String) {
        fake.handler = { request ->
            when {
                request.url.toString() == ServiceApis.SOUNDCLOUD_URL ->
                    FakeSpotify.html(request, """<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script>""")
                request.url.host == "a-v2.sndcdn.com" -> FakeSpotify.html(request, """client_id:"${"k".repeat(32)}${'"'}""")
                else -> FakeSpotify.html(request, """{"collection":${results(request.url.encodedPath.substringAfterLast('/'))}}""")
            }
        }
    }

    @Test
    fun soundCloudOnlyCountsTheArtistsOwnOrAVerifiedUpload() {
        soundCloud { kind ->
            when (kind) {
                "tracks" -> """[
                    {"title":"Song","user":{"username":"A Fan"},"publisher_metadata":{"artist":"Band"},"permalink_url":"https://soundcloud.com/fan/song"},
                    {"title":"Song","user":{"username":"Band"},"permalink_url":"https://soundcloud.com/band/song"}
                ]"""
                "albums" -> """[{"title":"Record","user":{"username":"Label","verified":true},"permalink_url":"https://soundcloud.com/label/sets/record"}]"""
                else -> """[
                    {"username":"Band","verified":false,"permalink_url":"https://soundcloud.com/band-impostor"},
                    {"username":"Band","verified":true,"permalink_url":"https://soundcloud.com/band"}
                ]"""
            }
        }
        // A fan's upload credited to the band isn't the band's.
        assertEquals("https://soundcloud.com/band/song", find(MusicService.SOUNDCLOUD, MusicMetadata("Song", "Band")))
        // A verified label's album, credited to it, needs the album's artist to be the label's name.
        assertNull(find(MusicService.SOUNDCLOUD, MusicMetadata("Record", "Band", ItemType.ALBUM)))
        assertEquals("https://soundcloud.com/label/sets/record", find(MusicService.SOUNDCLOUD, MusicMetadata("Record", "Label", ItemType.ALBUM)))
        assertEquals("https://soundcloud.com/band", find(MusicService.SOUNDCLOUD, MusicMetadata("Band", "", ItemType.ARTIST)))
        soundCloud { "[]" }
        assertNull(find(MusicService.SOUNDCLOUD, MusicMetadata("Missing", "Band")))
        // Not the answer a search gives.
        fake.handler = { request ->
            when {
                request.url.toString() == ServiceApis.SOUNDCLOUD_URL -> FakeSpotify.html(request, """<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script>""")
                request.url.host == "a-v2.sndcdn.com" -> FakeSpotify.html(request, """client_id:"${"k".repeat(32)}${'"'}""")
                else -> FakeSpotify.html(request, "[1]")
            }
        }
        assertNull(find(MusicService.SOUNDCLOUD, MusicMetadata("Other", "Band")))
    }

    @Test
    fun audiomackOnlyCountsTheArtistsOwnOrAVerifiedUpload() {
        fake.handler = { request ->
            val body = when (request.url.queryParameter("show")) {
                "songs" -> """[
                    {"title":"Song","artist":"Band","url_slug":"song-hd","uploader":{"name":"Reuploads","url_slug":"reuploads","verified":"no"}},
                    {"title":"Song","artist":"Band","url_slug":"blocked","geo_restricted":true,"uploader":{"name":"Band","url_slug":"band"}},
                    {"title":"Song","artist":"Band","url_slug":"song","uploader":{"name":"Label","url_slug":"label","verified":"yes"}}
                ]"""
                "albums" -> """[
                    {"title":"Record","artist":"Band","url_slug":"record","uploader":{"name":"Band","url_slug":"band"}},
                    {"title":"Record","artist":"Band","url_slug":"nobody"}
                ]"""
                else -> """[{"name":"Band","url_slug":"band-fake","verified":"authenticated"},{"name":"Band","url_slug":"band","verified":"yes"}]"""
            }
            FakeSpotify.html(request, """{"results":$body}""")
        }
        // The band's own upload can't be played in this country, so the label's is the one.
        assertEquals("https://audiomack.com/label/song/song", find(MusicService.AUDIOMACK, MusicMetadata("Song", "Band")))
        assertEquals("https://audiomack.com/band/album/record", find(MusicService.AUDIOMACK, MusicMetadata("Record", "Band", ItemType.ALBUM)))
        assertEquals("https://audiomack.com/band", find(MusicService.AUDIOMACK, MusicMetadata("Band", "", ItemType.ARTIST)))
        // Found with nothing to link to, or not at all.
        fake.handler = { request -> FakeSpotify.html(request, """{"results":[{"title":"Song","artist":"Band","url_slug":"","uploader":{"name":"Band"}},{"title":"Two","artist":"Band","url_slug":"two","uploader":{"name":"Band"}}]}""") }
        assertNull(find(MusicService.AUDIOMACK, MusicMetadata("Song", "Band")))
        assertNull(find(MusicService.AUDIOMACK, MusicMetadata("Two", "Band")))
        assertNull(find(MusicService.AUDIOMACK, MusicMetadata("Not There", "Band")))
        fake.handler = { request -> FakeSpotify.html(request, """{"results":[{"name":"Band","verified":"yes","url_slug":""}]}""") }
        assertNull(find(MusicService.AUDIOMACK, MusicMetadata("Band", "", ItemType.ARTIST)))
    }

    @Test
    fun qobuzIsAskedInTheStoreWhoseNumbersOpenOnThisPhone() {
        // A song's number differs between Qobuz's stores, and the app shows only a loading page for one
        // that isn't its country's: Expresso Love is 45242130 in the US store and 625089 in the others (#673).
        fake.handler = { request -> FakeSpotify.html(request, "") }
        fun asks(country: String): String {
            runBlocking { matcher(country).find(MusicService.QOBUZ, MusicMetadata("Song", "Band")) }
            return fake.requestedUrls.last().substringAfter("qobuz.com/").substringBefore("/")
        }
        assertEquals("us-en", asks("US"))
        // The rest share the UK's numbers, but Japan's store names songs in Japanese, so they'd never match,
        // and Latin America's stores and Portugal's list no numbers.
        listOf("GB", "IE", "DE", "AU", "JP", "AR", "BR", "PT", "").forEach { assertEquals(it, "gb-en", asks(it)) }
    }

    @Test
    fun qobuzsOtherStoreGivesTheNumberThisPhonesStoreDoesnt() {
        fun item(track: String) = """
            <li><div class="ListItem">
                <a href="/x/album/slug/a1" class="ListItem__title" title="Song">Song</a>
                <p class="ListItem__artists">Band • Album</p>
                <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;$track"></button>
            </div></li>"""
        val song = MusicMetadata("Song", "Band")
        fake.handler = { request ->
            when {
                "/us-en/" in request.url.toString() -> FakeSpotify.html(request, item("45242130"))
                else -> FakeSpotify.html(request, item("625089"))
            }
        }
        fun other(country: String, link: String) = runBlocking { matcher(country).otherQobuzLink(song, link) }
        assertEquals("https://play.qobuz.com/track/625089", other("US", "https://play.qobuz.com/track/45242130"))
        assertTrue(fake.requestedUrls.last().startsWith("https://www.qobuz.com/gb-en/search/tracks/"))
        assertEquals("https://play.qobuz.com/track/45242130", other("IE", "https://play.qobuz.com/track/625089"))
        assertTrue(fake.requestedUrls.last().startsWith("https://www.qobuz.com/us-en/search/tracks/"))
        // The same number there, there's nothing else to try.
        assertNull(other("IE", "https://play.qobuz.com/track/45242130"))
        // No answer from the store is no other number, not a failure to show.
        var failures = 0
        fake.handler = { request -> failures++; FakeSpotify.html(request, "busy", code = 503) }
        assertNull(other("US", "https://play.qobuz.com/track/45242130"))
        assertEquals(2, failures)
        var attempts = 0
        fake.handler = { request ->
            attempts++
            if (attempts == 1) throw java.net.SocketTimeoutException("slow store")
            FakeSpotify.html(request, item("625089"))
        }
        assertEquals("https://play.qobuz.com/track/625089", other("US", "https://play.qobuz.com/track/45242130"))
        assertEquals(2, attempts)
    }

    private fun qobuzItem(title: String, credit: String, track: String, album: String = "a1") = """
        <li><div class="ListItem">
            <a href="/us-en/album/slug/$album" class="ListItem__title" title="$title">$title</a>
            <p class="ListItem__artists">$credit</p>
            <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;$track"></button>
        </div></li>"""

    @Test
    fun qobuzFindsASongWhoseNameHasASlash() {
        // Qobuz's store answers 404 for a "/" in the search, even written %2F, so these songs had no number (#774, measured
        // 2026-11-07: AC/DC "Back In Black", Tove Styrke "Me/You (always and forever)"). Spaced, it finds them.
        val sent = CopyOnWriteArrayList<String>()
        fake.handler = { request ->
            sent += request.url.encodedPath
            if (request.url.pathSegments.size != 4 || "%2F" in request.url.encodedPath.uppercase()) {
                FakeSpotify.html(request, "Not found", code = 404)
            } else {
                FakeSpotify.html(
                    request,
                    qobuzItem("Me/You (always and forever)", "Tove Styrke • Me/You (always and forever)", "423808056", "album1") +
                        qobuzItem("Quevedo: Bzrp Music Sessions, Vol. 52/66", "Bizarrap • Quevedo: Bzrp Music Sessions, Vol. 52/66", "164512766", "album2") +
                        qobuzItem("Back In Black", "AC/DC • Back In Black", "19906024", "album3")
                )
            }
        }
        val me = MusicMetadata("Me/You (always and forever)", "Tove Styrke")
        assertEquals("https://play.qobuz.com/track/423808056", find(MusicService.QOBUZ, me))
        assertEquals("/gb-en/search/tracks/Me%20You%20(always%20and%20forever)%20Tove%20Styrke", sent.last())
        assertEquals("https://play.qobuz.com/track/164512766", find(MusicService.QOBUZ, MusicMetadata("Quevedo: Bzrp Music Sessions, Vol. 52/66", "Bizarrap")))
        assertEquals("https://play.qobuz.com/track/19906024", find(MusicService.QOBUZ, MusicMetadata("Back In Black", "AC/DC")))
        assertEquals("/gb-en/search/tracks/Back%20In%20Black%20AC%20DC", sent.last())
        // An album too, and the other store's number, which the retry asks for.
        assertEquals("https://play.qobuz.com/album/album3", find(MusicService.QOBUZ, MusicMetadata("Back In Black", "AC/DC", ItemType.ALBUM)))
        assertEquals("https://play.qobuz.com/track/19906024", runBlocking { matcher("IE").otherQobuzLink(MusicMetadata("Back In Black", "AC/DC"), "https://play.qobuz.com/track/1") })
        assertEquals("/us-en/search/tracks/Back%20In%20Black%20AC%20DC", sent.last())
        // " / " and a slash at an end leave one space, not a gap.
        find(MusicService.QOBUZ, MusicMetadata("A / B", "/Band/"))
        assertEquals("/gb-en/search/tracks/A%20B%20Band", sent.last())
    }

    private fun slowQobuz(timeoutMs: Long, vararg attempts: (Request) -> okhttp3.Response): Pair<ExactMatcher, AtomicInteger> {
        val asked = AtomicInteger()
        fake.handler = { request -> attempts[minOf(asked.getAndIncrement(), attempts.size - 1)](request) }
        return ExactMatcher(fake.client(), "US", timeoutMs = timeoutMs) to asked
    }

    private fun qobuzAfter(ms: Long): (Request) -> okhttp3.Response = { request ->
        Thread.sleep(ms)
        FakeSpotify.html(request, qobuzItem("Song", "Band • Album", "625089"))
    }

    private fun qobuzFailsAfter(ms: Long): (Request) -> okhttp3.Response = { _ ->
        Thread.sleep(ms)
        throw IOException("reset")
    }

    private val usNumber = "https://play.qobuz.com/track/45242130"

    @Test
    fun qobuzsOtherStoreStillGetsItsTimeToAnswerAfterTheFirstTryIsSlow() {
        // Android lets Crosstune open an app again only 9.5 s after the first launch (#745), and the store had two tries of 5 s
        // one after the other: the first, cut off at 5 s, wasted what it had waited for, and the second had what was left. A
        // store that takes 7 s to answer got nothing from either. Here 300 ms stand for 5 s: the first try answers at 700 ms,
        // the second, which went out at 300 ms, would at 1000.
        val (matcher, asked) = slowQobuz(300, qobuzAfter(700), qobuzAfter(700))
        assertEquals("https://play.qobuz.com/track/625089", runBlocking { matcher.otherQobuzLink(MusicMetadata("Song", "Band"), usNumber) })
        assertEquals(2, asked.get())
    }

    @Test
    fun qobuzsOtherStoreIsAskedAgainAtOnceWhenTheFirstTryFailsAndAfterAWhileWhenItIsSilent() {
        val song = MusicMetadata("Song", "Band")
        // Failed outright: the second try goes out at once, not after the wait.
        slowQobuz(5_000, qobuzFailsAfter(0), qobuzAfter(0)).let { (matcher, asked) ->
            assertEquals("https://play.qobuz.com/track/625089", runBlocking { matcher.otherQobuzLink(song, usNumber) })
            assertEquals(2, asked.get())
        }
        // Silent: the second try answers while the first is still stuck.
        slowQobuz(200, qobuzAfter(4_000), qobuzAfter(0)).let { (matcher, asked) ->
            val started = System.nanoTime()
            assertEquals("https://play.qobuz.com/track/625089", runBlocking { matcher.otherQobuzLink(song, usNumber) })
            assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
            assertEquals(2, asked.get())
        }
        // The second fails while the first is still on its way, and the first fails after the second went out.
        slowQobuz(200, qobuzAfter(900), qobuzFailsAfter(0)).let { (matcher, _) ->
            assertEquals("https://play.qobuz.com/track/625089", runBlocking { matcher.otherQobuzLink(song, usNumber) })
        }
        slowQobuz(200, qobuzFailsAfter(500), qobuzAfter(600)).let { (matcher, _) ->
            assertEquals("https://play.qobuz.com/track/625089", runBlocking { matcher.otherQobuzLink(song, usNumber) })
        }
        // Both failed: no other number.
        slowQobuz(200, qobuzFailsAfter(0), qobuzFailsAfter(0)).let { (matcher, asked) ->
            assertNull(runBlocking { matcher.otherQobuzLink(song, usNumber) })
            assertEquals(2, asked.get())
        }
    }

    @Test
    fun qobuzsOtherStoreIsAskedOnceWhenTheFirstTryAnswersInTime() {
        // Answered a little after it was asked, not at once, so a second that went out the moment the first was waited on shows.
        val (matcher, asked) = slowQobuz(1_000, qobuzAfter(150), qobuzAfter(0))
        val started = System.nanoTime()
        assertEquals("https://play.qobuz.com/track/625089", runBlocking { matcher.otherQobuzLink(MusicMetadata("Song", "Band"), usNumber) })
        // Handed over when the first answers, not once the wait is over, which a lookup that only looks at the wait does too, with its second try called off before it asks.
        assertTrue((System.nanoTime() - started) / 1_000_000 < 900)
        // Past the wait for the first, a second would have gone out.
        Thread.sleep(1_300)
        assertEquals(1, asked.get())
    }

    @Test
    fun qobuzsOtherStoreSendsNoSecondTryTheMomentTheFirstAnswers() {
        // A second try that goes out is called off the moment the lookup is done, and whether it got to ask first depends on
        // which thread got there first, so one lookup may not show it. Many on threads of their own do.
        val lookups = 100
        // Together, so that lookups which each wait out the timer, as they would if the first's answer weren't taken, end at once.
        val (matcher, asked) = slowQobuz(5_000, qobuzAfter(0))
        val links = runBlocking(Dispatchers.Default) {
            (1..lookups).map { async { matcher.otherQobuzLink(MusicMetadata("Song", "Band"), usNumber) } }.awaitAll()
        }
        assertEquals(List(lookups) { "https://play.qobuz.com/track/625089" }, links)
        assertEquals(lookups, asked.get())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun qobuzsOtherStoreTakesTheFirstTrysAnswerWhenItComesBeforeTheSecondsAndDoesntWaitForTheSecond() = runTest {
        val firstStarted = CountDownLatch(1)
        val retryStarted = CountDownLatch(1)
        val firstMayAnswer = CountDownLatch(1)
        val retryMayAnswer = CountDownLatch(1)
        val asked = AtomicInteger()
        fake.handler = { request ->
            val first = asked.getAndIncrement() == 0
            (if (first) firstStarted else retryStarted).countDown()
            (if (first) firstMayAnswer else retryMayAnswer).await()
            FakeSpotify.html(request, qobuzItem("Song", "Band • Album", if (first) "625089" else "625090"))
        }
        val retryAfter = 200L
        val matcher = ExactMatcher(fake.client(), "US", timeoutMs = retryAfter, ioDispatcher = StandardTestDispatcher(testScheduler))
        val lookup = async { matcher.otherQobuzLink(MusicMetadata("Song", "Band"), usNumber) }
        try {
            testScheduler.runCurrent()
            assertTrue("The first request reached the store", firstStarted.await(30, SECONDS))
            // The first is only slow, so the retry waits for the timer. Seen here, before the wait on the first answer, which
            // would never end if the first were taken for a failure and the retry went out at once.
            assertFalse("The retry waited for the timer", retryStarted.await(200, MILLISECONDS))
            testScheduler.advanceTimeBy(retryAfter)
            testScheduler.runCurrent()
            assertTrue("The retry reached the store", retryStarted.await(30, SECONDS))
            firstMayAnswer.countDown()
            // The retry cannot answer until cleanup. The first answer must finish the lookup.
            val found = withContext(Dispatchers.Default) { withTimeoutOrNull(3_000) { lookup.await() } }
            assertEquals("https://play.qobuz.com/track/625089", found)
        } finally {
            firstMayAnswer.countDown()
            retryMayAnswer.countDown()
        }
    }

    @Test
    fun qobuzsOtherStoreCallsOffTheTriesStillOnTheirWayWhenItIsDone() {
        // A try waiting on the store goes on reading unless it's called off, and cost the phone its data for nothing.
        val calledOff = CopyOnWriteArrayList<Boolean>()
        fake.handler = { request -> Thread.sleep(1_200); FakeSpotify.html(request, qobuzItem("Song", "Band • Album", "625089")) }
        // Ahead of the fake, which answers without passing the request on.
        val client = fake.client().newBuilder().apply {
            interceptors().add(0, Interceptor { chain ->
                // A call called off fails instead of answering, so this looks at it either way.
                try {
                    chain.proceed(chain.request())
                } finally {
                    calledOff += chain.call().isCanceled()
                }
            })
        }.build()
        val matcher = ExactMatcher(client, "US", timeoutMs = 100)
        assertNull(runBlocking { kotlinx.coroutines.withTimeoutOrNull(400) { matcher.otherQobuzLink(MusicMetadata("Song", "Band"), usNumber) } })
        val deadline = System.nanoTime() + 5_000_000_000L
        while (calledOff.size < 2 && System.nanoTime() < deadline) Thread.sleep(50)
        assertEquals(listOf(true, true), calledOff.toList())
    }

    @Test
    fun qobuzsOtherStoreStopsWhenItsCallerGivesUpWithoutWaitingForTheTriesInFlight() {
        // At 9.5 s the retry is cancelled, see QobuzNumbers: tries still waiting on the store mustn't hold that up.
        val (matcher, asked) = slowQobuz(100, qobuzAfter(3_000), qobuzAfter(3_000))
        val started = System.nanoTime()
        val answer = runBlocking { kotlinx.coroutines.withTimeoutOrNull(400) { matcher.otherQobuzLink(MusicMetadata("Song", "Band"), usNumber) } }
        assertNull(answer)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_500)
        assertEquals(2, asked.get())
    }

    @Test
    fun qobuzFindsSongsAndAlbumsOnItsStoresSearchPage() {
        fun item(title: String, credit: String, track: String, album: String) = """
            <li><div class="ListItem">
                <a href="/us-en/album/some-slug/$album" title="More details"><img/></a>
                <div class="ListItem__titleWithArtists">
                    <a href="/us-en/album/some-slug/$album" class="ListItem__title" title="$title">
                        $title
                    </a>
                    <p class="ListItem__artists">
                        $credit
                    </p>
                </div>
                <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;$track"></button>
            </div></li>"""
        val page = "<ul class=\"ListContainer\">" + item("Song (Live)", "Band • Live Record", "11", "live1") +
            item("Song", "Band\n •\n Studio &amp; Co", "12", "studio2") + item("Another Song", "Band", "13", "") +
            item("Broken", "", "", "") + "</ul>"
        // Qobuz's store answers only a phone's browser, as measured: a desktop browser's name, or OkHttp's, gets a 403 (#673).
        fake.handler = { request ->
            if (request.header("User-Agent").orEmpty().contains("Mobile")) FakeSpotify.html(request, page) else FakeSpotify.html(request, "Access Denied", code = 403)
        }
        assertEquals("https://play.qobuz.com/track/12", find(MusicService.QOBUZ, MusicMetadata("Song", "Band")))
        assertTrue(fake.requestedUrls.last().startsWith("https://www.qobuz.com/gb-en/search/tracks/Song%20Band"))
        assertEquals("https://play.qobuz.com/album/studio2", find(MusicService.QOBUZ, MusicMetadata("Studio & Co", "Band", ItemType.ALBUM)))
        assertEquals("https://play.qobuz.com/track/13", find(MusicService.QOBUZ, MusicMetadata("Another Song", "Band")))
        // Qobuz's artists aren't told apart, so there's nothing to look up, and the search stands in.
        val asked = fake.requestedUrls.size
        assertNull(find(MusicService.QOBUZ, MusicMetadata("Band", "", ItemType.ARTIST)))
        assertEquals(asked, fake.requestedUrls.size)
        assertEquals(false, canMatchExactly(MusicService.QOBUZ, ItemType.ARTIST))
        assertEquals(true, canMatchExactly(MusicService.QOBUZ, ItemType.ALBUM))
        // Where only the artist's own page counts, a release on a label's isn't found, so it isn't said
        // not to be there, nor is a Spotify song ListenBrainz doesn't know, nor a TIDAL one Deezer
        // doesn't know; a playlist with no songs known is someone's own, so it is, anywhere.
        val song = MusicMetadata("Song", "Band")
        assertEquals(true, canBeMissing(MusicService.DEEZER, song))
        listOf(MusicService.BANDCAMP, MusicService.SOUNDCLOUD, MusicService.AUDIOMACK, MusicService.SPOTIFY, MusicService.TIDAL)
            .forEach { assertEquals(it.name, false, canBeMissing(it, song)) }
        assertEquals(true, canBeMissing(MusicService.BANDCAMP, MusicMetadata("Mix", "", ItemType.PLAYLIST)))
        fake.handler = { request -> FakeSpotify.html(request, "busy", code = 503) }
        assertNull(find(MusicService.QOBUZ, MusicMetadata("Other", "Band")))
    }

    /** [value] with some of what's in it swapped for something of another kind, or left out. */
    private fun mangled(value: Any?, random: kotlin.random.Random): Any? {
        if (random.nextInt(6) == 0) {
            return listOf(org.json.JSONObject.NULL, 0, -1, Long.MAX_VALUE, 1.5, true, "", "x".repeat(300), "https://elsewhere.example/1", org.json.JSONArray(), org.json.JSONObject(), org.json.JSONArray("[1,\"a\",null]")).random(random)
        }
        return when (value) {
            is org.json.JSONObject -> org.json.JSONObject().also { copy ->
                value.keys().forEach { key -> if (random.nextInt(8) != 0) copy.put(key, mangled(value.get(key), random)) }
            }
            is org.json.JSONArray -> org.json.JSONArray().also { copy ->
                (0 until value.length()).forEach { if (random.nextInt(8) != 0) copy.put(mangled(value.get(it), random)) }
                if (random.nextInt(4) == 0 && value.length() > 0) copy.put(mangled(value.get(0), random))
            }
            is String -> if (random.nextInt(4) == 0) value.take(random.nextInt(value.length + 1)) else value
            else -> value
        }
    }

    /** [text], as JSON with parts of another kind or left out, or else, as a page, cut short or with letters lost. */
    private fun mangledAnswer(text: String, random: kotlin.random.Random): String {
        val json = runCatching { org.json.JSONTokener(text).nextValue() }.getOrNull()
        if (json is org.json.JSONObject || json is org.json.JSONArray) return mangled(json, random).toString()
        val chars = StringBuilder(text)
        repeat(random.nextInt(1, 20)) { if (chars.isNotEmpty()) chars.deleteCharAt(random.nextInt(chars.length)) }
        return if (random.nextBoolean()) chars.toString() else chars.take(random.nextInt(chars.length + 1)).toString()
    }

    @Test
    fun anyServiceAnsweringWithBrokenResultsFindsNothingOrItsOwnLinkAndNeverCrashes() {
        val song = MusicMetadata("Song", "Band")
        val qobuz = """<li><div class="ListItem"><a href="/us-en/album/slug/rec1" class="ListItem__title" title="Song">Song</a>
            <p class="ListItem__artists">Band • Record</p><button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;12"></button></div></li>"""
        // Each service's answer when it has the song, and where what it finds is.
        val answers: List<Triple<MusicService, String, (Request) -> String>> = listOf(
            Triple(MusicService.APPLE_MUSIC, "music.apple.com", { _ -> """{"results":[{"trackName":"Song","artistName":"Band","trackViewUrl":"https://music.apple.com/us/song/1"}]}""" }),
            Triple(MusicService.DEEZER, "www.deezer.com", { _ -> """{"data":[{"title":"Song","artist":{"name":"Band"},"link":"https://www.deezer.com/track/1"}]}""" }),
            Triple(MusicService.BANDCAMP, "band.bandcamp.com", { _ -> """{"auto":{"results":[{"type":"t","name":"Song","band_name":"Band","item_url_root":"https://band.bandcamp.com","item_url_path":"https://band.bandcamp.com/track/song"}]}}""" }),
            // TIDAL by the ISRC Deezer gives.
            Triple(MusicService.TIDAL, "tidal.com", { request ->
                if (request.url.host == "api.deezer.com") """{"data":[{"title":"Song","artist":{"name":"Band"},"isrc":"X1"}]}"""
                else """{"items":[{"id":2,"title":"Song","artists":[{"name":"Band"}]}]}"""
            }),
            Triple(MusicService.SOUNDCLOUD, "soundcloud.com", { request ->
                when {
                    request.url.toString() == ServiceApis.SOUNDCLOUD_URL -> """<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script>"""
                    request.url.host == "a-v2.sndcdn.com" -> """client_id:"${"k".repeat(32)}${'"'}"""
                    else -> """{"collection":[{"title":"Song","user":{"username":"Band"},"permalink_url":"https://soundcloud.com/band/song"}]}"""
                }
            }),
            Triple(MusicService.AUDIOMACK, "audiomack.com", { _ -> """{"results":[{"title":"Song","artist":"Band","url_slug":"song","uploader":{"name":"Band","url_slug":"band"}}]}""" }),
            Triple(MusicService.QOBUZ, "play.qobuz.com", { _ -> "<ul class=\"ListContainer\">$qobuz</ul>" }),
            Triple(MusicService.YOUTUBE_MUSIC, "music.youtube.com", { _ -> youTubeMusicPage(youTubeMusicRow("Song", "Band • Record • 3:00", videoId = "abcdefghijk")) })
        )
        val random = kotlin.random.Random(230)
        val odd = mutableListOf<String>()
        for ((service, host, answer) in answers) {
            fake.handler = { request -> FakeSpotify.html(request, answer(request)) }
            // Whole, it's found where it is.
            val found = runBlocking { matcher().lookFor(service, song) }
            assertTrue("$service: $found", (found as? ExactMatcher.Match.Found)?.url?.toHttpUrl()?.host == host)
            repeat(150) {
                fake.handler = { request -> FakeSpotify.html(request, mangledAnswer(answer(request), random)) }
                when (val match = runBlocking { matcher().lookFor(service, song) }) {
                    is ExactMatcher.Match.Found -> if (match.url.toHttpUrlOrNull()?.host?.endsWith(host.substringAfter("www.")) != true) odd += "$service: ${match.url}"
                    else -> Unit
                }
            }
        }
        assertEquals(emptyList<String>(), odd)
    }

    @Test
    fun repeatsSourceTitleRejectsPartialOrMismatchedParenthesizedRows() = runBlocking {
        val song = MusicMetadata("Blue Sky", "Band", lengthMs = 240_000)
        val apple = appleSong("Blue Sky", "Band", 180_000, id = 1) + "," + appleSong("Blue Sky", "Band", 240_000, id = 2)
        val earlier = youTubeMusicRow("別曲", "Band • Album • 3:00", videoId = "earlier0000")
        val partial = youTubeMusicRow("Other (青空) - Plain", "Band • Album • 4:00", videoId = "partial0000")
        val mismatched = youTubeMusicRow("Other (青空) - Other (Aozora)", "Band • Album • 4:00", videoId = "mismatched0")
        namesAndTabs(songs = listOf(earlier, partial), apple = mapOf("US" to apple))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
        namesAndTabs(songs = listOf(earlier, mismatched), apple = mapOf("US" to apple))
        assertNull(matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun duplicateRowsForTheSameVideoIdAreNotAmbiguous() = runBlocking {
        val song = MusicMetadata("Blue Sky", "Band", lengthMs = 240_000)
        val first = youTubeMusicRow("青空", "Band • Album A • 4:00", videoId = "same0000000")
        val second = youTubeMusicRow("青空", "Band • Album B • 4:00", videoId = "same0000000")
        namesAndTabs(songs = listOf(first, second), apple = mapOf("US" to appleSong("Blue Sky", "Band", 240_000)))
        assertEquals("https://music.youtube.com/watch?v=same0000000", matcher("US").find(MusicService.YOUTUBE_MUSIC, song))
    }

    @Test
    fun emptyVideoBaseDoesNotMatchBlankRomanizedJapaneseTitle() = runBlocking {
        val song = MusicMetadata("Fake Song", "Fake Band", lengthMs = 240_000)
        val latin = appleSong("Fake Song", "Fake Band", 240_000)
        val video = youTubeMusicRow("～Other Song", "Fake Band • 1M views • 4:00", videoId = "wrong000000")
        namesAndTabs(videos = listOf(video), apple = mapOf("US" to latin), elsewhere = mapOf("JP" to latin))
        val picker = ExactMatcher(fake.client(), "US", pick = { _, _, videos -> if (videos) 0 else null })
        assertNull(picker.find(MusicService.YOUTUBE_MUSIC, song))
    }
}

/** What Deezer or TIDAL really answered, trimmed, in test/resources/tidal/. */
internal fun tidalFixture(name: String) = requireNotNull(ExactMatcherTest::class.java.getResource("/tidal/$name.json")) { name }.readText()

/**
 * What Deezer and TIDAL answered for the band Low (Deezer's 4377, TIDAL's 19151) on 2026-11-30, trimmed: Low's own two
 * songs taken out of the song search and another Low (15067435, with 66 fans) listed first in the [artists] search,
 * as Deezer answered when a reviewer asked.
 */
internal fun lowOnDeezer(request: Request, artists: String = tidalFixture("deezer-search-artist-low")): String =
    when (request.url.encodedPath) {
        "/artist/4377" -> """{"id":4377,"name":"Low","nb_fan":22813,"type":"artist"}"""
        "/search/track" -> tidalFixture("deezer-search-track-low")
        "/search/artist" -> artists
        "/artist/4377/top" -> tidalFixture("deezer-artist-top-low")
        "/track/1928552717" -> tidalFixture("deezer-track-low")
        "/artist/15067435/top" -> tidalFixture("deezer-artist-top-low-namesake")
        "/track/4008642241" -> tidalFixture("deezer-track-low-namesake")
        else -> tidalFixture(if (request.url.queryParameter("isrc") == "QM24S2204917") "tidal-tracks-isrc-low" else "tidal-tracks-isrc-low-namesake")
    }

/** Made up: a song TIDAL's codes are looked up for, as long as Deezer's songs of it. */
private val paperLanterns = MusicMetadata("Paper Lanterns", "The Quiet Harbor", lengthMs = 208_000)

private const val NO_TIDAL_COPY = """{"items":[]}"""

/** TIDAL's answer of one copy of [paperLanterns], played [popularity], [seconds] long. */
private fun tidalCopy(id: Int, popularity: Int, seconds: Int = 208) =
    """{"items":[{"id":$id,"title":"Paper Lanterns","artists":[{"name":"The Quiet Harbor"}],"duration":$seconds,"popularity":$popularity}]}"""
