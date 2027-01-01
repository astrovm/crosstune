package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS

/**
 * The cases the review of PR #1197's dfa7c517b found worse than main: an explicit and a clean edition of one song, a
 * collaboration's row after them, a radio edit's link where YouTube Music has only the album's take, and the artist's
 * other names asked of MusicBrainz right after another lookup of the app. What main opened is in each assertion.
 */
@RunWith(RobolectricTestRunner::class)
class MatcherEditionsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val fake = FakeSpotify()

    private fun row(name: String, details: String, videoId: String, explicit: Boolean = false): String {
        fun column(text: String) = JSONObject().put("musicResponsiveListItemFlexColumnRenderer",
            JSONObject().put("text", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", text)))))
        val item = JSONObject().put("flexColumns", JSONArray().put(column(name)).put(column(details)))
            .put("playlistItemData", JSONObject().put("videoId", videoId))
        if (explicit) item.put("badges", JSONArray().put(JSONObject().put("musicInlineBadgeRenderer",
            JSONObject().put("icon", JSONObject().put("iconType", "MUSIC_EXPLICIT_BADGE")))))
        return JSONObject().put("musicResponsiveListItemRenderer", item).toString()
    }

    private fun page(rows: List<String>) =
        """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
            {"musicShelfRenderer":{"contents":[${rows.joinToString(",")}]}}]}}}}]}}}"""

    private fun apple(title: String, artist: String, length: Long, id: Long, album: String, explicitness: String? = null) =
        JSONObject().put("trackId", id).put("trackName", title).put("artistName", artist).put("trackTimeMillis", length)
            .put("collectionName", album).apply { explicitness?.let { put("trackExplicitness", it) } }.toString()

    /** YouTube Music finds [songs] and [videos]; Apple's search [appleResults], or fails with null; Deezer [deezer]. */
    private fun serve(songs: List<String>, videos: List<String>, appleResults: String?, deezer: String = "[]", artist: String = "Artist") {
        fake.handler = { request: Request ->
            val host = request.url.host
            when {
                host == "itunes.apple.com" && appleResults == null -> FakeSpotify.html(request, "{}", code = 503)
                host == "itunes.apple.com" && request.url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[$appleResults]}""")
                host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                host == "api.deezer.com" && request.url.encodedPath == "/search/artist" ->
                    FakeSpotify.html(request, """{"data":[{"id":1,"name":"$artist"}]}""")
                host == "api.deezer.com" -> FakeSpotify.html(request, """{"data":$deezer}""")
                else -> FakeSpotify.html(request, page(if (FakeSpotify.bodyOf(request).contains(VIDEO_PARAMS)) videos else songs))
            }
        }
    }

    private fun opens(metadata: MusicMetadata, songs: List<String>, videos: List<String>, appleResults: String?, deezer: String = "[]"): String? {
        serve(songs, videos, appleResults, deezer)
        return runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.YOUTUBE_MUSIC, metadata) }?.removePrefix(WATCH)
    }

    private val song = MusicMetadata("Song", "Artist", album = "Album", lengthMs = 240_000)
    private val explicitFirst = listOf(row("Song", "Artist • Album • 4:00", "explicit000", explicit = true), row("Song", "Artist • Album • 4:00", "clean000000"))
    private val bothAtApple = apple("Song", "Artist", 240_000, 11, "Album", "explicit") + "," + apple("Song", "Artist", 240_100, 12, "Album", "cleaned")
    private val explicitAtApple = apple("Song", "Artist", 240_000, 11, "Album", "explicit")
    private val cleanAtApple = apple("Song", "Artist", 240_000, 12, "Album", "cleaned")
    private val deezerSong = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":"Album"},"duration":240}]"""

    @Test
    fun aDeezerNamesakeCannotExtendTheLinkPastTwiceItsLength() {
        val long = listOf(row("Song", "Artist • Album • 4:00", "long0000000"))
        fun open(length: Long?) = opens(song.copy(lengthMs = length), long, emptyList(), "", deezerSong)
        assertEquals(null, open(90_000))
        assertEquals(null, open(119_999))
        assertEquals("long0000000", open(120_000))
        assertEquals("long0000000", open(null))
        // Only Deezer knows which album has the translated title.
        val alias = listOf(row("Song - 偽の歌", "Artist • Album • 4:00", "alias000000"))
        assertEquals("alias000000", opens(song.copy(lengthMs = 120_000), alias, emptyList(), "", deezerSong))
        assertEquals(null, opens(song.copy(lengthMs = 119_999), alias, emptyList(), "", deezerSong))
        // Even a second catalogue listing the same long recording cannot change the link's length.
        assertEquals(null, opens(song.copy(lengthMs = 90_000), alias, emptyList(), explicitAtApple, deezerSong))
        assertEquals("alias000000", opens(song.copy(lengthMs = 120_000), alias, emptyList(), explicitAtApple, deezerSong))
        val part = listOf(row("偽の歌 Pt.2 - Song", "Artist • Album • 4:00", "part2000000"))
        assertEquals(null, opens(song, part, emptyList(), "", deezerSong))
        // An incompatible namesake, missing artist or zero duration first does not hide a compatible edit.
        val editAlias = listOf(row("Song - 偽の歌", "Artist • Album • 2:30", "edit0000000"))
        val mixed = """[
            {"title":"Song","duration":150},
            {"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":"Album"},"duration":0},
            {"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":"Album"},"duration":240},
            {"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":"Album"},"duration":150}
        ]"""
        assertEquals("edit0000000", opens(song.copy(lengthMs = 90_000), editAlias, emptyList(), "", mixed))
    }

    @Test
    fun aLiveArrangementAllowsItsOwnRowButNoOtherTake() {
        for (tag in listOf("Live Acoustic", "Live Remix", "Live Karaoke", "Live with Cover", "En Vivo Remix", "ライブカラオケ", "라이브 리믹스", "現場 翻唱")) {
            val title = "Song ($tag)"
            val link = MusicMetadata(title, "Artist", lengthMs = 240_000)
            val catalog = apple(title, "Artist", 240_000, 11, "Hits")
            val own = row(title, "Artist • Hits • 3:30", "own00000000")
            assertEquals(title, "own00000000", opens(link, listOf(own), emptyList(), catalog))
            val translated = row("歌", "Artist • Hits • 4:00", "studio00000")
            assertEquals(title, null, opens(link, listOf(translated), emptyList(), catalog))
            val extra = row("Song ($tag) (Instrumental)", "Artist • Hits • 4:00", "extra000000")
            assertEquals(title, null, opens(link, listOf(extra), emptyList(), catalog))
            for (other in listOf("Live", "Live Instrumental", "Live Demo")) {
                val different = row("Song ($other)", "Artist • Hits • 3:30", "other000000")
                assertEquals("$title vs $other", null, opens(link, listOf(different), emptyList(), catalog))
            }
        }
        // A plain live request still opens an unplugged concert row on a live unplugged album.
        val unplugged = row("Song (Unplugged)", "Artist • MTV Unplugged (Live) • 4:00", "unplugged00")
        assertEquals("unplugged00", opens(MusicMetadata("Song (Live)", "Artist", lengthMs = 240_000),
            listOf(unplugged), emptyList(), apple("Song (Live)", "Artist", 240_000, 11, "MTV Unplugged (Live)")))
    }

    @Test
    fun anExplicitAndACleanEditionOpenTheFirstAsMainDidWhereAppleCantTellThemApart() {
        val video = listOf(row("Artist - Song (Official Video)", "Artist • 10M views • 4:05", "video000000"))
        assertEquals("explicit000", opens(song, explicitFirst, emptyList(), bothAtApple, deezerSong))
        assertEquals("explicit000", opens(song, explicitFirst, video, bothAtApple, deezerSong))
        assertEquals("explicit000", opens(song, explicitFirst, emptyList(), null, deezerSong))
        assertEquals("explicit000", opens(song.copy(album = null), explicitFirst, emptyList(), bothAtApple, deezerSong))
        assertEquals("explicit000", opens(song.copy(lengthMs = null), explicitFirst, emptyList(), bothAtApple, deezerSong))
        assertEquals("clean000000", opens(song, explicitFirst.reversed(), emptyList(), bothAtApple, deezerSong))
        // Apple's edition without a word on it says nothing either.
        assertEquals("clean000000", opens(song, explicitFirst.reversed(), emptyList(), apple("Song", "Artist", 240_000, 11, "Album"), deezerSong))
    }

    @Test
    fun applesOneEditionPicksTheSameBadge() {
        assertEquals("explicit000", opens(song, explicitFirst, emptyList(), explicitAtApple, deezerSong))
        assertEquals("explicit000", opens(song, explicitFirst.reversed(), emptyList(), explicitAtApple, deezerSong))
        assertEquals("clean000000", opens(song, explicitFirst, emptyList(), cleanAtApple, deezerSong))
        assertEquals("clean000000", opens(song, explicitFirst, emptyList(), apple("Song", "Artist", 240_000, 12, "Album", "notExplicit"), deezerSong))
        // Only Apple's editions of the link's song and length count: a clean edit a minute longer is another.
        val longer = explicitAtApple + "," + apple("Song", "Artist", 300_000, 13, "Album", "cleaned")
        assertEquals("explicit000", opens(song, explicitFirst.reversed(), emptyList(), longer, deezerSong))
        val otherSong = explicitAtApple + "," + apple("Another Song", "Artist", 240_000, 13, "Album", "cleaned")
        assertEquals("explicit000", opens(song, explicitFirst.reversed(), emptyList(), otherSong, deezerSong))
    }

    @Test
    fun applesBadgeIsAskedOnlyWhereTheBadgeDecides() {
        serve(listOf(row("Song", "Artist • Album • 4:00", "explicit000", explicit = true)), emptyList(), explicitAtApple)
        assertEquals("$WATCH" + "explicit000", runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.YOUTUBE_MUSIC, song) })
        assertFalse(fake.requestedUrls.any { it.contains("itunes.apple.com") })
        // The link's album names one of them, so no badge is needed.
        val albums = listOf(row("Song", "Artist • Album • 4:00", "explicit000", explicit = true), row("Song", "Artist • Album (Clean) • 4:00", "clean000000"))
        serve(albums, emptyList(), cleanAtApple)
        assertEquals("$WATCH" + "explicit000", runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.YOUTUBE_MUSIC, song) })
        assertFalse(fake.requestedUrls.any { it.contains("itunes.apple.com") })
    }

    @Test
    fun aSlowAppleLeavesTheFirstEditionAsMainOpenedIt() = runBlocking {
        serve(explicitFirst.reversed(), emptyList(), explicitAtApple, deezerSong)
        val answer = fake.handler
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com") assertTrue(release.await(5, SECONDS))
            answer(request)
        }
        try {
            val matcher = ExactMatcher(fake.client(), "US", explicitWaitMs = 50)
            val found = async(Dispatchers.Default) { matcher.find(MusicService.YOUTUBE_MUSIC, song) }
            assertEquals(WATCH + "clean000000", withTimeoutOrNull(5_000) { found.await() })
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aCollaborationsRowAfterThemIsNotTheSong() {
        val withCollab = explicitFirst + row("Song", "Artist, Rapper • Song (Rapper Version) • 4:02", "collab00000")
        assertEquals("explicit000", opens(song, withCollab, emptyList(), bothAtApple, deezerSong))
        assertEquals("explicit000", opens(song, withCollab, emptyList(), null, deezerSong))
        // Nor after a live and a studio take, which the first credit can't tell apart.
        val takes = listOf(row("Song", "Artist • Album • 4:00", "studio00000"), row("Song", "Artist • Live at Budokan • 4:01", "live0000000"),
            row("Song", "Artist, Rapper • Song (Rapper Version) • 4:02", "collab00000"))
        assertTrue(opens(song.copy(album = null), takes, emptyList(), null) != "collab00000")
    }

    /** The live take as long as a plain link is its artist's own, not another's with the same guest. */
    @Test
    fun aLinkAsLongAsTheLiveTakeOpensItsArtistsOwn() {
        val link = MusicMetadata("Song", "Artist feat. Choir", lengthMs = 300_000)
        val studio = row("Song", "Artist • Album • 4:00", "studio00000")
        fun live(credit: String) = row("Song (Live)", "$credit • Live at Budokan • 5:00", "live0000000")
        for (credit in listOf("Artist", "Artist feat. Choir")) assertEquals(credit, "live0000000", opens(link, listOf(studio, live(credit)), emptyList(), null))
        assertEquals("studio00000", opens(link, listOf(studio, live("Another feat. Choir")), emptyList(), null))
    }

    @Test
    fun aRadioEditOrItsVideoWinsOverTheLongAlbumTake() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 210_000)
        val album = row("Song", "Artist • Album • 4:30", "album000000")
        val longer = apple("Song", "Artist", 270_000, 12, "Album")
        val both = apple("Song", "Artist", 210_000, 11, "Song - Single") + "," + longer
        for (catalog in listOf(both, longer, null)) {
            for (label in listOf("Radio Edit", "Single Version")) {
                val edit = row("Song ($label)", "Artist • Single • 3:30", "radio000000")
                assertEquals("$catalog $label", "radio000000", opens(link, listOf(album, edit), emptyList(), catalog))
            }
            for (label in listOf("Radio Edit", "Official Video")) {
                val video = row("Artist - Song ($label)", "Artist • 500 views • 3:30", "video000000")
                assertEquals("$catalog $label", "video000000", opens(link, listOf(album), listOf(video), catalog))
            }
        }
    }

    @Test
    fun aDifferentTakeOrAnotherChannelCannotDisplaceTheAlbumCut() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 210_000)
        val album = row("Song", "Artist • Album • 4:30", "album000000")
        val longer = apple("Song", "Artist", 270_000, 12, "Album")
        val videoAtLinkLength = row("Artist - Song (Radio Edit)", "Artist • 500 views • 3:30", "video000000")
        // A second either way at the edit boundary, with a catalog that lists only the long cut.
        val justLonger = row("Song", "Artist • Album • 3:39", "album000000")
        val eightApart = row("Artist - Song (Radio Edit)", "Artist • 500 views • 3:31", "video000000")
        assertEquals("album000000", opens(link, listOf(justLonger), listOf(eightApart), longer))
        assertEquals("video000000", opens(link, listOf(justLonger), listOf(videoAtLinkLength), longer))
        val shorter = row("Song", "Artist • Album • 2:30", "short000000")
        assertEquals("short000000", opens(link, listOf(shorter), listOf(videoAtLinkLength), apple("Song", "Artist", 150_000, 12, "Album")))
        val near = row("Artist - Song (Radio Edit)", "Artist • 500 views • 3:33", "video000000")
        assertEquals("video000000", opens(link, listOf(album), listOf(near), longer))
        for (video in listOf(
            row("Artist - Song (Radio Edit)", "Fan • 500 views • 3:30", "video000000"),
            row("Artist - Song (Radio Edit)", "Artist • 500 views • 3:34", "video000000"),
            row("Artist - Song (Live)", "Artist • 500 views • 3:30", "video000000"),
            row("Artist - Other (Official Video)", "Artist • 500 views • 3:30", "video000000")
        )) {
            assertEquals("album000000", opens(link, listOf(album), listOf(video), longer))
        }
    }

    @Test
    fun aRadioEditsLinkOpensTheAlbumsTakeWhereThatsAllThereIs() {
        val radioEdit = MusicMetadata("Song", "Artist", lengthMs = 210_000)
        val album = listOf(row("Song", "Artist • Album • 4:30", "album000000"))
        val both = apple("Song", "Artist", 210_000, 11, "Song - Single", "notExplicit") + "," + apple("Song", "Artist", 270_000, 12, "Album", "notExplicit")
        assertEquals("album000000", opens(radioEdit, album, emptyList(), both))
        assertEquals("album000000", opens(radioEdit, album, emptyList(), apple("Song", "Artist", 270_000, 12, "Album", "notExplicit")))
        assertEquals("album000000", opens(radioEdit, album, emptyList(), null))
        // Apple's one edition as long as the link is the single's, no live take.
        assertEquals("album000000", opens(radioEdit, album, emptyList(), apple("Song", "Artist", 210_000, 11, "Song - Single")))
    }

    @Test
    fun aLiveLinkDoesNotOpenTheStudioTakeOfTheSameName() {
        val live = MusicMetadata("Song", "Artist", lengthMs = 330_000)
        val studio = listOf(row("Song", "Artist • Album • 4:30", "album000000"))
        val editions = apple("Song", "Artist", 330_000, 11, "Live at Budokan") + "," + apple("Song", "Artist", 270_000, 12, "Album")
        assertEquals(null, opens(live, studio, emptyList(), editions))
        assertEquals(null, opens(live, studio, emptyList(), apple("Song", "Artist", 330_000, 11, "Live at Budokan")))
        // The live album's row is the link's, though it's longer than the link says.
        val liveRow = listOf(row("Song", "Artist • Live at Budokan • 5:45", "live0000000"))
        assertEquals("live0000000", opens(live, studio + liveRow, emptyList(), editions))
    }

    @Test
    fun theArtistsLiveTakeAsLongAsTheLinkKeepsTheStudioTakeOut() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val studio = row("Song", "Artist • Album • 3:30", "album000000")
        val single = apple("Song", "Artist", 210_000, 12, "Album")
        assertEquals(null, opens(link, listOf(studio, row("Song - Live", "Artist • Album • 4:00", "live0000000")), emptyList(), single))
        // Another artist's live take, or the artist's of another length, says nothing of the link's.
        assertEquals("album000000", opens(link, listOf(studio, row("Song - Live", "Someone Else • Album • 4:00", "live0000000")), emptyList(), single))
        assertEquals("album000000", opens(link, listOf(studio, row("Song - Live", "Artist • Album • 5:00", "live0000000")), emptyList(), single))
        assertEquals("album000000", opens(link, listOf(studio, row("Other Song - Live", "Artist • Album • 4:00", "live0000000")), emptyList(), single))
    }

    /**
     * The review of 60aa617fe: rows of one name that nothing told apart opened nothing, where main opened its first row as
     * long as the link. One opens again: the link's album's, then the one as long as the link, then the first.
     */
    @Test
    fun rowsOfOneNameThatNothingTellsApartStillOpenOne() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val album = row("Song", "Artist • Album • 4:00", "album000000")
        // A collection's row 4 to 8 seconds longer may be the same recording or not.
        for (length in listOf("4:04", "4:05", "4:08")) {
            val collection = row("Song", "Artist • Collection • $length", "collection0")
            assertEquals(length, "album000000", opens(link, listOf(album, collection), emptyList(), null))
            assertEquals(length, "album000000", opens(link, listOf(collection, album), emptyList(), ""))
        }
        // The explicit and the clean edition, and a third row.
        val third = row("Song", "Artist • Collection • 4:04", "collection0")
        assertEquals("explicit000", opens(song, explicitFirst + third, emptyList(), bothAtApple))
        assertEquals("explicit000", opens(song, listOf(third) + explicitFirst, emptyList(), null))
        // No length on the link, and two recordings: the first.
        val single = row("Song", "Artist • Song - Single • 3:30", "single00000")
        assertEquals("album000000", opens(MusicMetadata("Song", "Artist"), listOf(album, single), emptyList(), ""))
        assertEquals("single00000", opens(MusicMetadata("Song", "Artist"), listOf(single, album), emptyList(), ""))
    }

    /** Among rows of the song's name, one that says another take isn't the link's, wherever it is in the list. */
    @Test
    fun aRowOfAnotherTakeIsNotOpenedForItsPlaceInTheList() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val album = row("Song", "Artist • Album • 4:00", "album000000")
        val karaoke = row("Song", "Artist • Karaoke Hits • 4:00", "karaoke0000")
        assertEquals("album000000", opens(link, listOf(karaoke, album), emptyList(), ""))
        assertEquals("album000000", opens(link, listOf(album, karaoke), emptyList(), null))
        // A live link's rows are live, and the first of them is the link's.
        val live = row("Song (Live)", "Artist • Live at X • 4:00", "live0000000")
        val remix = row("Song (Live Remix)", "Artist • Live at X • 4:00", "remix000000")
        assertEquals("live0000000", opens(MusicMetadata("Song (Live)", "Artist", lengthMs = 240_000), listOf(live, remix), emptyList(), null))
        assertEquals("remix000000", opens(MusicMetadata("Song (Live Remix)", "Artist", lengthMs = 240_000), listOf(remix, live), emptyList(), ""))
    }

    /** Issue #1308: a live link's live take opens, not a live remix listed before it, nor one listed alone. */
    @Test
    fun aLiveLinkOpensNoLiveRemix() {
        val link = MusicMetadata("Song (Live)", "Artist", lengthMs = 240_000)
        val live = row("Song (Live)", "Artist • Live at X • 4:00", "live0000000")
        val remix = row("Song (Live Remix)", "Artist • Live at X • 4:00", "remix000000")
        for (appleResults in listOf(null, "", apple("Song (Live)", "Artist", 240_000, 11, "Live at X"))) {
            assertEquals("$appleResults", "live0000000", opens(link, listOf(remix, live), emptyList(), appleResults))
            assertEquals("$appleResults", null, opens(link, listOf(remix), emptyList(), appleResults))
        }
        // The remix's own link still opens it.
        assertEquals("remix000000", opens(link.copy(title = "Song (Live Remix)"), listOf(live, remix), emptyList(), ""))
    }

    /** "Mix" in a guest's name is no mix. */
    @Test
    fun aGuestsNameIsNoVersionOfALiveLink() {
        fun opened(link: String, name: String) =
            opens(MusicMetadata(link, "Artist", lengthMs = 240_000), listOf(row(name, "Artist • Live at X • 4:00", "take0000000")), emptyList(), "")
        assertEquals("take0000000", opened("Song (Live)", "Song (Live) (feat. Little Mix)"))
        assertNull(opened("Song (Live)", "Song (Live) (feat. Little Mix) (Club Mix)"))
        assertEquals("take0000000", opened("Song (Live)", "Song (Live)（feat. Little Mix）"))
        assertNull(opened("Song (Live)", "Song (Live) feat. Guest（Club Mix）"))
        assertNull(opened("Song (Live) (feat. Little Mix)", "Song (Live) (Club Mix)"))
    }

    /** "Live" in a song's own name says nothing of a concert. */
    @Test
    fun aLiveLinkOpensNoStudioSongWithLiveInItsName() {
        val studio = row("Live Forever", "Artist • Album • 4:00", "studio00000")
        val live = row("Live Forever (Live)", "Artist • Live at X • 4:00", "live0000000")
        val onLive = row("Live Forever", "Artist • Album (Live) • 4:00", "album000000")
        fun opened(link: String, vararg rows: String) = opens(MusicMetadata(link, "Artist", lengthMs = 240_000), rows.toList(), emptyList(), "")
        assertNull(opened("Live Forever (Live)", studio))
        assertEquals("live0000000", opened("Live Forever (Live)", studio, live))
        assertEquals("album000000", opened("Live Forever (Live)", studio, onLive))
        // Nor does a studio link open its live take.
        assertNull(opened("Live Forever", live))
        assertEquals("studio00000", opened("Live Forever", live, studio))
    }

    /** Nor does a queue, which takes a song named loosely when none is named the same. */
    @Test
    fun aLiveLinkInAQueueOpensNoStudioSongWithLiveInItsName() {
        val link = MusicMetadata("Live Forever Tonight (Live)", "Artist", lengthMs = 240_000)
        fun queued(name: String) = queue(link, listOf(row(name, "Artist • Album • 4:00", "song0000000")), "")
        assertEquals("song0000000", queued("Tonight, Live Forever (Live)"))
        assertNull(queued("Tonight, Live Forever"))
    }

    /** The same of a video, whose title can have its band's name too. */
    @Test
    fun aLiveLinkOpensNoStudioVideoWithLiveInItsName() {
        for ((link, video, expected) in listOf(
            Triple("Live Forever (Live)" to "Band", "Live Forever", false),
            Triple("Live Forever (Live)" to "Band", "Band - Live Forever (Official Video)", false),
            Triple("Live Forever (Live)" to "Band", "Band - Live Forever (Live at X)", true),
            Triple("Live Forever (Live)" to "Band", "Band - Live Forever Live", true),
            Triple("Live Forever" to "Band", "Band - Live Forever", true),
            Triple("Song (Live)" to "Band", "Band - Song Live", true),
            Triple("Song (Live)" to "Live", "Live - Song (Official Video)", false),
            Triple("Song (Live)" to "Live", "Live - Song (Live)", true),
            Triple("Song (Live)" to "Live", "Live - Song Live", true),
            Triple("Song" to "Live", "Live - Song", true),
        )) assertEquals("$link: $video", expected, opensVideo(link.first, link.second, video))
    }

    /** A guest whose name has "Mix" in it makes no mix the song's. */
    @Test
    fun aGuestsNameMakesNoMixTheSongsVideo() {
        for ((link, video, expected) in listOf(
            Triple("Song (feat. Little Mix)", "Band - Song (Club Mix)", false),
            Triple("Song (feat. Little Mix)", "Band - Song (feat. Little Mix) [Club Mix]", false),
            Triple("Song (feat. Little Mix)", "Band - Song (feat. Little Mix)", true),
            Triple("Song (feat. Little Mix)", "Band - Song (with Little Mix)", true),
            Triple("Song (feat. Little Mix)", "Band - Song", true),
            Triple("Song (Club Mix) (feat. Little Mix)", "Band - Song (Club Mix)", true),
        )) assertEquals("$link: $video", expected, opensVideo(link, "Band", video))
    }

    /** "(Part 2)" is of another recording, however the part is written and whatever tag comes after it. */
    @Test
    fun aVideoOfAPartIsNotTheWholeSong() {
        for ((link, video, expected) in listOf(
            Triple("Song", "Band - Song (Part 2)", false),
            Triple("Song", "Band - Song (Pt. 2) (Official Video)", false),
            Triple("Song", "Band - Song (Live, Part 2)", false),
            Triple("Song", "Band - Song [Part II]", false),
            Triple("Song", "Band - Song (Part Two) [HD]", false),
            Triple("Song", "Band - Song (Part 2 of 3, HD)", false),
            Triple("Song", "Band - Song (Official Video Part 2 of 3)", false),
            Triple("Song", "Band - Song (Official Video Part 9 of 10)", false),
            Triple("Song", "Band - Song (Official Video Part 10 of 10)", false),
            Triple("Song", "Band - Song (Official Video, Part 2 of 3)", false),
            Triple("Song", "Band - Song (Part 1/2) [HD]", false),
            Triple("Song", "Band - Song (Part ２)", false),
            Triple("Song", "Band - Song, Pt. II", false),
            Triple("Song", "Band - Song Part 2 of 3", false),
            Triple("Song", "Band - Song Part 1/2", false),
            Triple("Song", "BAND - SONG (VISUALIZER PART 2 OF 3)", false),
            // One with all is the whole song, and either way of naming a part is the same.
            Triple("Song", "Band - Song (Pt. 1 & 2)", true),
            Triple("Song", "Band - Song (Part 1 And 2) (Official Audio)", true),
            Triple("Song", "Band - Song (Part One + Part Two)", true),
            Triple("Song", "Band - Song (Part 1 & 2 of 2)", true),
            Triple("Song", "Band - Song (Pt. I & II / II)", true),
            Triple("Song", "Band - Song (Pt. 1 & 2, HD)", true),
            Triple("Song", "Band - Song (Pt. 1-5)", true),
            Triple("Song", "Band - Song (Part I–V)", true),
            Triple("Song", "Band - Song (Pt. 1~3)", true),
            Triple("Song", "Band - Song (Pt. 1〜3)", true),
            Triple("Song", "Band - Song (Pt. 1～3)", true),
            Triple("Song", "Band - Song (Part 1 to 5) [HD]", true),
            Triple("Song", "Band - Song (Part One Through Five)", true),
            Triple("Song", "Band - Song (Part 1, 2 & 3)", true),
            Triple("Song", "Band - Song (Part 1, 2, 3 and Pt. 4 of 4)", true),
            Triple("Song", "Band - Song (Pt. 1-99)", true),
            Triple("Song", "Band - Song (Pt. 01-03)", true),
            Triple("Song", "Band - Song (Pt. 1-9)", true),
            // Two of more are still not all of it.
            Triple("Song", "Band - Song (Part 1 & 2 of 3)", false),
            Triple("Song", "Band - Song (Pt. 2 & Pt. 3 of 4)", false),
            Triple("Song", "Band - Song (Part One + Two / Three)", false),
            Triple("Song", "Band - Song (Pt. 2 & 3)", false),
            Triple("Song", "Band - Song (Pt. 6-9)", false),
            Triple("Song", "Band - Song (Pt. 6~9)", false),
            Triple("Song", "Band - Song (Part 1-3 of 4)", false),
            Triple("Song", "Band - Song (Parts 2 & 3)", false),
            Triple("Song", "Band - Song (Pts. 2 & 3) [HD]", false),
            Triple("Song", "Band - Song (Parts 1 & 2)", true),
            Triple("Song", "Band - Song (Pts. 1-5) [HD]", true),
            // Nor is a list that skips one, though a run has all between its ends.
            Triple("Song", "Band - Song (Part 1 & 3)", false),
            Triple("Song", "Band - Song (Part 1-1 & 2)", false),
            Triple("Song", "Band - Song (Part 1 & 3 of 3)", false),
            Triple("Song", "Band - Song (Pt. I & III)", false),
            Triple("Song", "Band - Song (Part 1, 3 and 4 of 4)", false),
            Triple("Song", "Band - Song (Part 1 & 2 & 4)", false),
            Triple("Song", "Band - Song (Part 1-3, 5)", false),
            Triple("Song", "Band - Song (Part 1-3 & 3)", false),
            Triple("Song", "Band - Song (Parts 1, 2, and 3 of 4)", false),
            Triple("Song", "Band - Song (Parts 1, 2, and 4)", false),
            Triple("Song", "Band - Song (Parts 1, 2, and 3)", true),
            Triple("Song", "Band - Song (Parts 1, 2, & 3 of 3)", true),
            Triple("Song", "Band - Song (Pt. 1-3 & 4)", true),
            Triple("Song", "Band - Song (Pt. 1 & 2-5)", true),
            // What's said of one part.
            Triple("Song", "Band - Song (Part 1, 2024)", false),
            Triple("Song", "Band - Song (Part 1, 1 & 2)", false),
            Triple("Song", "Band - Song (Part 02 of 03)", false),
            Triple("Song", "Band - Song (Part 1, HD)", false),
            Triple("Song", "Band - Song (Part 1 - Two Hearts)", false),
            Triple("Song", "Band - Song (Part 1 - 100)", false),
            Triple("Song", "Band - Song (Part 2 & 1)", false),
            Triple("Song, Pt. II", "Band - Song (Pt. II) (Official Video)", true),
            Triple("Song", "Band - Song (Official Video)", true),
            Triple("Song (Part 2)", "Band - Song (Part 2)", true),
            // The word alone numbers none, and the song's own name can start with it.
            Triple("Song", "Band - Song (Part) [HD]", true),
            Triple("Song", "Band - Song (Part:) [HD]", true),
            Triple("Song", "Band - Song (Part ٢)", true),
            Triple("Part of Me", "Band - Part Of Me (Official Video)", true),
            Triple("Part-Time Lover", "Band - Part-Time Lover", true),
            Triple("Part of Me", "Band - Part Of Me (Part 2) [HD]", false),
            // The part of something else the song is from.
            Triple("Song", "Band - Song (From Film Part 2 Soundtrack)", true),
            Triple("Song", "Band - Song (From Film: The End Part 1)", true),
            Triple("Song", "Band - Song (From Film: The End Part 1) (Audio)", true),
            Triple("Song", "Band - Song (From \"Film - Part 1\" Soundtrack) (Official Video)", true),
            Triple("Song", "Band - Song (From Film Ⅱ)", true),
            Triple("Song", "Band - Song (Film Ⅱ) [HD]", true),
            Triple("Song", "Band - Song (Film: The End Part 1) [HD]", true),
            Triple("Song", "Band - Song (映画 Part 2) [HD]", true),
            Triple("Song", "[도깨비 OST Part 9] Band - Song (Official Audio)", true),
            Triple("Song", "[Show OST Part 9] Band - Song", true),
            Triple("Song", "Band - Song (Show(도깨비) OST Part.9)", true),
            Triple("Song", "Band - Song [Film Original Soundtrack Part 2]", true),
            Triple("Song (From Film Part 2)", "Band - Song (From Film Part 2) [HD]", true),
            // The song's own is still another recording beside a film's name, or a concert's.
            Triple("Song", "Band - Song (From Film) Part 2", false),
            Triple("Song", "Band - Song (Another Name, Pt. 2)", false),
            Triple("Song (Live)", "Band - Song (Live at Home, Part 2) [HD]", false),
            Triple("Song (Live)", "Band - Song (Live at Home - Part 2) [HD]", false),
            Triple("Song", "Band - Song (Official Video - Part 2) [HD]", false),
            Triple("Song", "Band - Song (Pt2) [HD]", false),
            Triple("Song", "Band - Song Pt. 2 - Official Video", false),
            Triple("Song", "Band - Song Pt. 2 [HD] - Official Video", false),
        )) assertEquals("$link: $video", expected, opensVideo(link, "Band", video))
        // An artist's name can be written as a part's.
        for (artist in listOf("Part Two Hearts", "Part Two Young Hearts", "Part One of the Band")) assertEquals(artist, true, opensVideo("Song", artist, "$artist - Song (Official Video)"))
    }

    /** A remaster of a concert is no studio song, in Spanish or Portuguese as in English: "(En Vivo; 2020 Remasterizado)". */
    @Test
    fun aRemasteredConcertOpensNoStudioSong() {
        val studio = row("Song", "Band • Hits • 4:36", "studio00000")
        for (note in listOf("En Vivo; 2020 Remasterizado", "Ao Vivo Remasterizado", "En Directo / Remastered 2003", "Live; Remastered 2003")) {
            val live = row("Song ($note)", "Band • Concert • 5:39", "live0000000")
            val link = MusicMetadata("Song ($note)", "Band", lengthMs = 339_000)
            assertEquals(note, "live0000000", opens(link, listOf(studio, live), emptyList(), ""))
            assertEquals(note, null, opens(link, listOf(studio), emptyList(), ""))
        }
    }

    /** Nor when it's all that's found, by a song's row or a video's. */
    @Test
    fun aChangedCopyOfAVersionIsNotIt() {
        for (title in listOf("Song", "Song (Acoustic)", "Song (Live)")) for (copy in listOf("[Sped Up]", "- Slowed + Reverb", "(8D Audio)", "- Nightcore")) {
            for (lengthMs in listOf(null, 240_000L)) {
                val link = MusicMetadata(title, "Band", lengthMs = lengthMs)
                val changed = row("$title $copy", "Band • Hits • 4:00", "changed0000")
                assertEquals("$title $copy, $lengthMs", null, opens(link, listOf(changed), emptyList(), ""))
                assertEquals("$title $copy, $lengthMs", null, opens(link, emptyList(), listOf(row("Band - $title $copy", "Band • 1M views • 4:00", "changed0000")), ""))
                assertEquals("$title $copy, $lengthMs", "own00000000", opens(link, listOf(changed, row(title, "Band • Hits • 4:00", "own00000000")), emptyList(), ""))
                assertEquals("$title $copy, $lengthMs", "changed0000", opens(link.copy(title = "$title $copy"), listOf(changed), emptyList(), ""))
            }
        }
    }

    /** The word can be the song's own, as in Coldplay's "Speed of Sound", which its video has after the artist's name. */
    @Test
    fun aSongNamedForItsSpeedHasItsOwnVideo() {
        for (title in listOf("Speed Of Sound", "Speed Of Sound (Remastered 2020)", "Speed Of Sound (Sped Up)")) {
            fun opened(note: String) = opensVideo(title, "Band", "Band - Speed Of Sound $note".trim())
            val own = if (title.endsWith("(Sped Up)")) listOf("(Sped Up)", "[Sped Up] (Official Audio)", "- Sped Up") else listOf("", "(Official Video)", "[HD] - Official Video")
            for (note in own) assertEquals("$title: $note", true, opened(note))
            for (note in listOf("(Speed Up)", "- Slowed + Reverb", "[8D Audio]", "Nightcore")) assertEquals("$title: $note", false, opened(note))
        }
        assertEquals(true, opensVideo("Speed Of Sound (Live)", "Band", "Band - Speed Of Sound (Live)"))
        assertEquals(false, opensVideo("Speed Of Sound (Live)", "Band", "Band - Speed Of Sound (Live) [Slowed]"))
    }

    /** A concert's album says it's one, and the song's own name can too, in words that name no take: "(MTV Unplugged)". */
    @Test
    fun aConcertsVideoOpensByTheNoteItsLinkHasToo() {
        for ((title, album) in listOf(
            "Song (MTV Unplugged)" to "MTV Unplugged - Summer Solstice",
            "Song (Acústico MTV)" to "Hits (En Vivo)",
            "Song (BBC Session)" to "Hits (Live)",
        )) {
            val link = MusicMetadata(title, "Band", album = album, lengthMs = 240_000)
            fun opened(video: String) = opens(link, emptyList(), listOf(row(video, "Band • 1M views • 4:00", "video000000")), "")
            assertEquals(title, "video000000", opened("Band - $title"))
            assertEquals(title, null, opened("Band - ${title.substringBefore(" (")} (Official Video)"))
        }
        // One whose name notes none has its album say so, and so does the video.
        val link = MusicMetadata("Song", "Band", album = "Hits (Live)", lengthMs = 240_000)
        assertEquals(null, opens(link, emptyList(), listOf(row("Band - Song (BBC Session)", "Band • 1M views • 4:00", "video000000")), ""))
    }

    /** Whether a song listed only as a [video], its artist's own, opens it. */
    private fun opensVideo(title: String, artist: String, video: String): Boolean =
        opens(MusicMetadata(title, artist, lengthMs = 240_000), emptyList(), listOf(row(video, "$artist • 1M views • 4:00", "video000000")), "") != null

    /**
     * PR #1335's review: a live link's take that says how or where it was played is the link's, alone or after a live
     * remix, as main opened it alone. Another arrangement of the live take isn't.
     */
    @Test
    fun aLiveLinkOpensItsTakeSaidAnotherWay() {
        val link = MusicMetadata("Song (Live)", "Artist", lengthMs = 240_000)
        val remix = row("Song (Live Remix)", "Artist • Live at X • 4:00", "remix000000")
        for (appleResults in listOf(null, "", apple("Song (Live)", "Artist", 240_000, 11, "Live at X"))) {
            for (name in listOf("Song (Live ver.)", "Song (En Vivo)", "Song (Ao Vivo)", "Song (En Directo)", "Song (Live) [MTV Unplugged]",
                "Song (Live Session)", "Song (Live in Concert)", "Song (Live at Wembley, World Tour 2019)")) {
                val take = row(name, "Artist • Live at X • 4:00", "take0000000")
                assertEquals("$name, $appleResults", "take0000000", opens(link, listOf(take), emptyList(), appleResults))
                assertEquals("$name, $appleResults", "take0000000", opens(link, listOf(remix, take), emptyList(), appleResults))
            }
            for (name in listOf("Song (Live Acoustic)", "Song (Live Cover)", "Song (Live Karaoke)", "Song (Live Instrumental)")) {
                assertEquals("$name, $appleResults", null, opens(link, listOf(row(name, "Artist • Live at X • 4:00", "take0000000")), emptyList(), appleResults))
            }
        }
    }

    /**
     * Issue #1250: "ver" is a live note only right after a live word, so another cut of a live track, as "(Short ver.)",
     * "(TV ver.)", "(Movie ver.)" or "(TV Size)", does not open for a plain live link even at the same length.
     */
    @Test
    fun aLiveLinkRejectsOtherCutsMarkedWithVerOrShortTag() {
        val link = MusicMetadata("Song (Live)", "Artist", lengthMs = 240_000)
        for (appleResults in listOf(null, "", apple("Song (Live)", "Artist", 240_000, 11, "Live at X"))) {
            for (name in listOf(
                "Song (Live) (Short ver.)", "Song (Live) (TV ver.)", "Song (Live) (Movie ver.)",
                "Song (Live) (Short Version)", "Song (Live) (TV Size)", "Song (Live Short ver.)",
                "Song (Live Movie ver.)", "Song (Live ver.) (Short ver.)"
            )) {
                assertEquals("$name, $appleResults", null, opens(link, listOf(row(name, "Artist • Live at X • 4:00", "cut00000000")), emptyList(), appleResults))
            }
            for (name in listOf("Song (Live ver.)", "Song (En Vivo ver.)", "Song (ライブ ver.)", "Song (ライブver.)")) {
                assertEquals("$name, $appleResults", "take0000000", opens(link, listOf(row(name, "Artist • Live at X • 4:00", "take0000000")), emptyList(), appleResults))
            }
        }
        // A link that asks for that cut itself still opens its own row.
        for (title in listOf("Song (Live) (Short ver.)", "Song (Live) (Movie ver.)")) {
            val cut = row(title, "Artist • Live at X • 4:00", "cut00000000")
            assertEquals(title, "cut00000000", opens(link.copy(title = title), listOf(cut), emptyList(), ""))
        }
    }

    /**
     * Issue #1250: Acústico MTV (MTV Unplugged) and a reissue mastering mix ("2023 Mix", "Stereo Mix") are still the live
     * take, while standalone acoustic, piano sessions, remixes and other mixes remain other arrangements.
     */
    @Test
    fun aLiveLinkOpensAcusticoMtvAndReissueMixButNotOtherMixes() {
        val aoVivo = MusicMetadata("Song (Ao Vivo)", "Artist", lengthMs = 240_000)
        for (album in listOf("Live at X", "Acústico MTV", "Album (Acústico MTV)")) {
            val mtv = row("Song (Acústico MTV) (Ao Vivo)", "Artist • $album • 4:00", "mtv00000000")
            assertEquals(album, "mtv00000000", opens(aoVivo, listOf(mtv), emptyList(), ""))
        }
        val enVivo = MusicMetadata("Song (En Vivo)", "Artist", lengthMs = 240_000)
        assertEquals("mtv00000000", opens(enVivo, listOf(row("Song (MTV Acústico) (En Vivo)", "Artist • Live at X • 4:00", "mtv00000000")), emptyList(), ""))
        assertEquals(null, opens(aoVivo, listOf(row("Song (Acústico) (Ao Vivo)", "Artist • Live at X • 4:00", "ac000000000")), emptyList(), ""))

        val live = MusicMetadata("Song (Live)", "Artist", lengthMs = 240_000)
        for (name in listOf("Song (Live) - 2023 Mix", "Song (Live) - 1999 Mix", "Song (Live) (2009 Stereo Mix)", "Song (Live) (Mono Mix)")) {
            assertEquals(name, "mix00000000", opens(live, listOf(row(name, "Artist • Live at X • 4:00", "mix00000000")), emptyList(), ""))
        }
        for (name in listOf(
            "Song (Live) (Club Mix)", "Song (Live) (Disco Mix)", "Song (Live Mix)",
            "Song (Live) - 2023 Remix", "Song (Live) - 1899 Mix", "Song (Live) - 2100 Mix",
            "Song (Live) - 2023 Mix (Club Mix)", "Song (Live Piano Session)"
        )) {
            assertEquals(name, null, opens(live, listOf(row(name, "Artist • Live at X • 4:00", "other000000")), emptyList(), ""))
        }
    }

    /** Issue #1250: a song row whose video, the same ID, says it's a disco version is no plain link's cut. */
    @Test
    fun aRowWhoseVideoSaysDiscoVersionIsNotThePlainLinks() {
        val link = MusicMetadata("Song", "Band", lengthMs = 281_200)
        val unmarked = row("Song", "Band • Album • 7:27", "mix00000000")
        val marked = row("Song (Disco Version)", "Band • 1K views • 7:27", "mix00000000")
        assertEquals(null, opens(link, listOf(unmarked), listOf(marked), ""))
        assertEquals(null, opens(link, listOf(unmarked), listOf(marked), null))
        // Without the video, nothing says it's another cut: it opens, as main did.
        assertEquals("mix00000000", opens(link, listOf(unmarked), emptyList(), ""))
        // Another ID's disco video says nothing of the row.
        assertEquals("mix00000000", opens(link, listOf(unmarked), listOf(row("Song (Disco Version)", "Band • 1K views • 7:27", "video000000")), ""))
    }

    /** Issue #1250: a guest both credits feature is no one's lead, so another band's song isn't the link's. */
    @Test
    fun aSharedGuestIsNoLeadArtist() {
        val link = MusicMetadata("Song", "Band feat. Guest", lengthMs = 447_000)
        val other = row("Song", "Other Band feat. Guest • Album (Disco Mix) • 7:27", "other000000")
        assertEquals(null, opens(link, listOf(other), emptyList(), apple("Song", "Other Band feat. Guest", 447_000, 11, "Album")))
        assertEquals(null, opens(link, listOf(other), emptyList(), ""))
        // The band's own row, and the guest's own link, still open.
        assertEquals("own00000000", opens(link, listOf(row("Song", "Band feat. Guest • Album • 7:27", "own00000000")), emptyList(), ""))
        assertEquals("own00000000", opens(link, listOf(row("Song", "Guest, Band • Album • 7:27", "own00000000")), emptyList(), ""))
        assertEquals("other000000", opens(link.copy(artist = "Guest"), listOf(other), emptyList(), ""))
    }

    /**
     * Issue #1430: a guest marked in wide letters is cut as the plain one is, so another band that features it is no lead
     * either, and a wide bracket after the marker is the guest's own name, alias and all.
     */
    @Test
    fun aSharedGuestMarkedInWideLettersIsNoLeadArtist() {
        val link = MusicMetadata("Song", "Fake Band ｆｅａｔ． Guest", lengthMs = 447_000)
        val other = row("Song", "Other Band ｆｅａｔ． Guest • Album • 7:27", "other000000")
        assertEquals(null, opens(link, listOf(other), emptyList(), ""))
        val bracketed = row("Song", "Other Band （ｆｅａｔ． Guest） • Album • 7:27", "other000000")
        assertEquals(null, opens(link.copy(artist = "Fake Band （ｆｅａｔ． Guest）"), listOf(bracketed), emptyList(), ""))
        val alias = row("Song", "Other Band feat. Corvo［Alias／Guest］ • Album • 7:27", "other000000")
        assertEquals(null, opens(link.copy(artist = "Fake Band feat. Guest"), listOf(alias), emptyList(), ""))
        // The band's own row, and a link by the guest alone, still open.
        assertEquals("own00000000", opens(link, listOf(row("Song", "Fake Band ｆｅａｔ． Guest • Album • 7:27", "own00000000")), emptyList(), ""))
        assertEquals("other000000", opens(link.copy(artist = "Guest"), listOf(other), emptyList(), ""))
    }

    /**
     * Issues #1471 and #1472: a row's guest written out in wide or styled letters before its note, "Song ｆｔ． Corvo
     * (Live)", is cut as the plain one is, so the live link opens that row. Main opened none.
     */
    @Test
    fun aLiveRowWithAGuestInWideOrStyledLettersOpensAsWithAPlainOne() {
        val link = MusicMetadata("Song (Live)", "Fake Band", lengthMs = 240_000)
        for (guest in listOf("ft. Corvo", "ｆｔ． Corvo", "ｆｅａｔ． Corvo", "\uD835\uDC1F\uD835\uDC2D. Corvo", "\uD835\uDC1F\uD835\uDC1E\uD835\uDC1A\uD835\uDC2D. Corvo")) {
            for (note in listOf("(Live)", "- Live")) {
                val rows = listOf(row("Song", "Fake Band • Album • 4:00", "studio00000"), row("Song $guest $note", "Fake Band • Album • 4:00", "live0000000"))
                assertEquals("$guest $note", "live0000000", opens(link, rows, emptyList(), ""))
            }
        }
    }

    /** PR #1473's review: a credit that starts with a separator's word is one name, so "X JAPAN" opens X JAPAN's row, not JAPAN's. */
    @Test
    fun aCreditThatStartsWithASeparatorsWordOpensItsOwnRow() {
        val rows = listOf(row("Song", "JAPAN • Album • 4:00", "other000000"), row("Song", "X JAPAN • Album • 4:00", "own00000000"))
        assertEquals("own00000000", opens(MusicMetadata("Song", "X JAPAN", lengthMs = 240_000), rows, emptyList(), ""))
    }

    /**
     * PR #1335's review: the link's lead written in another script, "米津玄師" for "Kenshi Yonezu", can't be told from another
     * artist, so the guest both credits share still matches, as on main, on YouTube Music, Apple Music and Deezer.
     */
    @Test
    fun aSharedGuestMatchesWhenTheLeadIsInAnotherScript() {
        val link = MusicMetadata("Song", "Kenshi Yonezu feat. Guest", lengthMs = 240_000)
        val credit = "米津玄師 feat. Guest"
        val row = row("Song", "$credit • Album • 4:00", "jp000000000")
        for (appleResults in listOf(null, "", apple("Song", credit, 240_000, 11, "Album"))) {
            assertEquals("$appleResults", "jp000000000", opens(link, listOf(row), emptyList(), appleResults))
        }
        val appleHit = JSONObject(apple("Song", credit, 240_000, 11, "Album")).put("trackViewUrl", "https://music.apple.com/us/song/11").toString()
        serve(emptyList(), emptyList(), appleHit)
        assertEquals("https://music.apple.com/us/song/11", runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.APPLE_MUSIC, link) })
        serve(emptyList(), emptyList(), "", deezer = """[{"id":1,"title":"Song","artist":{"name":"$credit"},"duration":240,"link":"https://www.deezer.com/track/1"}]""")
        assertEquals("https://www.deezer.com/track/1", runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.DEEZER, link) })
        // Two leads in one script are told apart: another band's song still isn't the link's.
        val other = apple("Song", "Other Band feat. Guest", 240_000, 12, "Album")
        assertEquals(null, opens(link.copy(artist = "Band feat. Guest"), listOf(row("Song", "Other Band feat. Guest • Album • 4:00", "other000000")), emptyList(), other))
    }

    /**
     * Issue #1250: a comma-joined credit ("Fake Band, Guest") still cannot match another band's featured row
     * ("Other Band feat. Guest"), or the reverse, across services and loose matching, while co-leads, solo credits and
     * cross-script leads at the same length still match.
     */
    @Test
    fun aCommaJoinedCreditDoesNotOpenAnotherBandsFeaturedRow() {
        assertEquals(listOf(null, null, null), opensOfAnother("Fake Band, Guest", "Other Band feat. Guest"))
        assertEquals(listOf(null, null, null), opensOfAnother("Fake Band feat. Guest", "Other Band, Guest"))
        val looseLink = MusicMetadata("Hello World (From Movie)", "Fake Band, Guest", lengthMs = 262_000)
        val looseOther = row("Hello World", "Other Band feat. Guest • Album • 4:22", "other000000")
        assertEquals(null, queue(looseLink, listOf(looseOther), ""))
        assertEquals(null, opens(looseLink, listOf(looseOther), emptyList(), apple("Hello World", "Other Band feat. Guest", 262_000, 11, "Album")))
        // Co-leads, solo credits, and the same lead written in another script still match.
        assertEquals(openedEverywhere, opensOfAnother("Fake Band, Guest", "Fake Band feat. Guest"))
        assertEquals(openedEverywhere, opensOfAnother("Fake Band, Guest", "Guest feat. Fake Band"))
        assertEquals(openedEverywhere, opensOfAnother("Fake Band, Guest", "Guest"))
        assertEquals(openedEverywhere, opensOfAnother("Guest", "Other Band feat. Guest"))
        assertEquals(openedEverywhere, opensOfAnother("Fake Singer, Guest", "偽の歌手 feat. Guest"))
        assertEquals(openedEverywhere, opensOfAnother("偽の歌手, Guest", "Fake Singer feat. Guest"))
    }

    /**
     * Issue #1250: two leads in different scripts sharing a guest drop the script excuse when the store or row gives a
     * duration more than 3 seconds from the link's.
     */
    @Test
    fun aDifferentScriptLeadDropsTheGuestExcusePastThreeSeconds() {
        fun opensAt(wanted: String, found: String, linkMs: Long?, foundMs: Long, ytTime: String): List<String?> {
            val link = MusicMetadata("Song", wanted, lengthMs = linkMs)
            val onYouTube = opens(link, listOf(row("Song", "$found • Album • $ytTime", "other000000")), emptyList(), "")
            serve(emptyList(), emptyList(), JSONObject(apple("Song", found, foundMs, 11, "Album")).put("trackViewUrl", "https://music.apple.com/us/song/11").toString())
            val onApple = runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.APPLE_MUSIC, link) }
            serve(emptyList(), emptyList(), "", deezer = """[{"id":1,"title":"Song","artist":{"name":"$found"},"duration":${foundMs / 1000},"link":"https://www.deezer.com/track/1"}]""")
            val onDeezer = runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.DEEZER, link) }
            return listOf(onYouTube, onApple, onDeezer)
        }
        val pairs = listOf("Fake Band" to "別のバンド", "Fake Band" to "다른밴드", "にせうた" to "偽歌手")
        for ((wanted, found) in pairs) {
            // Within 3 s: script excuse still applies.
            assertEquals("$wanted vs $found at 4:03", openedEverywhere, opensAt("$wanted feat. Guest", "$found feat. Guest", 240_000, 243_000, "4:03"))
            // Past 3 s: dropped on YouTube Music, Apple Music and Deezer.
            assertEquals("$wanted vs $found at 4:04", listOf(null, null, null), opensAt("$wanted feat. Guest", "$found feat. Guest", 240_000, 244_000, "4:04"))
            // Missing link length: cannot disprove duration, so script excuse remains.
            assertEquals("$wanted vs $found untimed", openedEverywhere, opensAt("$wanted feat. Guest", "$found feat. Guest", null, 300_000, "5:00"))
        }
        // Millisecond boundary on Apple Music: 3,000 ms passes, 3,001 ms drops the script excuse.
        val link = MusicMetadata("Song", "Fake Band feat. Guest", lengthMs = 240_000)
        serve(emptyList(), emptyList(), JSONObject(apple("Song", "別のバンド feat. Guest", 243_001, 11, "Album")).put("trackViewUrl", "https://music.apple.com/us/song/11").toString())
        assertEquals(null, runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.APPLE_MUSIC, link) })
        // Off-length Apple hit cannot poison YouTube Music's Names lookup either.
        val otherYt = row("Song", "別のバンド feat. Guest • Album • 5:00", "other000000")
        assertEquals(null, opens(link, listOf(otherYt), emptyList(), apple("Song", "別のバンド feat. Guest", 300_000, 11, "Album")))
        // Loose match also drops the script excuse past 3 seconds.
        val looseLink = MusicMetadata("Hello World (From Movie)", "Fake Band feat. Guest", lengthMs = 262_000)
        assertEquals(null, queue(looseLink, listOf(row("Hello World", "別のバンド feat. Guest • Album • 4:26", "other000000")), ""))
        assertEquals("other000000", queue(looseLink, listOf(row("Hello World", "別のバンド feat. Guest • Album • 4:25", "other000000")), ""))
        // Same lead artist still matches even when more than 3 seconds off (e.g. radio edit vs album cut).
        assertEquals(openedEverywhere, opensAt("Fake Band feat. Guest", "Fake Band feat. Guest", 240_000, 270_000, "4:30"))
        // Missing store duration (0) keeps the script excuse.
        serve(emptyList(), emptyList(), "", deezer = """[{"id":1,"title":"Song","artist":{"name":"別のバンド feat. Guest"},"duration":0,"link":"https://www.deezer.com/track/1"}]""")
        assertEquals("https://www.deezer.com/track/1", runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.DEEZER, link) })
        // A row in another script proved via Apple's translated title still passes knownArtist at matching length, and fails past 3 s.
        val jpTitle = "偽の歌"
        val jpSong = apple(jpTitle, "Fake Band feat. Guest", 240_000, 11, "Album")
        val usSong = apple("Song", "Fake Band feat. Guest", 240_000, 11, "Album")
        fun opensTranslated(ytTime: String): String? {
            val rows = listOf(row(jpTitle, "別のバンド feat. Guest • Album • $ytTime", "jp000000000"))
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "itunes.apple.com" && url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[$usSong]}""")
                    url.host == "itunes.apple.com" && url.queryParameter("country") == "JP" -> FakeSpotify.html(request, """{"results":[$jpSong]}""")
                    url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                    url.host == "api.deezer.com" -> FakeSpotify.html(request, """{"data":[]}""")
                    else -> FakeSpotify.html(request, page(if (FakeSpotify.bodyOf(request).contains(VIDEO_PARAMS)) emptyList() else rows))
                }
            }
            return runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.YOUTUBE_MUSIC, link) }?.removePrefix(WATCH)
        }
        assertEquals("jp000000000", opensTranslated("4:00"))
        assertEquals(null, opensTranslated("4:04"))
        // Unrelated artist in another script does not add a conflicting length that blocks a valid fan video.
        val appleAt404 = apple("Song", "Fake Band feat. Guest", 244_000, 12, "Album")
        val fanVideo = row("Fake Band - Song", "Fan • 1K views • 4:05", "fan00000000")
        assertEquals("fan00000000", opens(link, listOf(row(jpTitle, "Other Band • Album • 4:04", "other000000")), listOf(fanVideo), "$usSong,$appleAt404"))
        // Radio lookup uses RadioGarden's full-width title match while normal Apple lookup does not.
        val wideApple = JSONObject(apple("Song", "Fake Band", 240_000, 11, "Album")).put("trackViewUrl", "https://music.apple.com/us/song/11").toString()
        serve(emptyList(), emptyList(), wideApple)
        assertEquals("https://music.apple.com/us/song/11", runBlocking { ExactMatcher(fake.client(), "US").findRadioSong(MusicMetadata("Ｓｏｎｇ", "Fake Band")) }?.url)
        assertEquals(null, runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.APPLE_MUSIC, MusicMetadata("Ｓｏｎｇ", "Fake Band")) })
        // With a video naming another recording, the picker still checks knownArtist before matching a kana-only row.
        val editionVideo = row("Fake Band - Song (English Version)", "Fake Band • 1K views • 4:00", "vid00000000")
        val jpKana = apple("さくら", "Fake Band", 240_000, 11, "Album")
        val usPlain = apple("Song", "Fake Band", 240_000, 11, "Album")
        fun pickedWith(artist: String): String? {
            val rows = listOf(row("サクラ", "$artist • Album", "kana0000000"))
            fake.handler = { request ->
                val url = request.url
                when {
                    url.host == "itunes.apple.com" && url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[$usPlain]}""")
                    url.host == "itunes.apple.com" && url.queryParameter("country") == "JP" -> FakeSpotify.html(request, """{"results":[$jpKana]}""")
                    url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                    url.host == "api.deezer.com" -> FakeSpotify.html(request, """{"data":[]}""")
                    else -> FakeSpotify.html(request, page(if (FakeSpotify.bodyOf(request).contains(VIDEO_PARAMS)) listOf(editionVideo) else rows))
                }
            }
            val picker = ExactMatcher(fake.client(), "US", pick = { _, choices, videos -> if (videos) null else choices.indexOfFirst(String::isNotBlank) })
            return runBlocking { picker.find(MusicService.YOUTUBE_MUSIC, MusicMetadata("Song", "Fake Band", lengthMs = 240_000)) }?.removePrefix(WATCH)
        }
        assertEquals(null, pickedWith("別の歌手"))
        assertEquals("kana0000000", pickedWith("Fake Band"))
    }

    /** YouTube Music queues [metadata] with the rows [songs] and Apple's search [appleResults]: the video it opens. */
    private fun queue(metadata: MusicMetadata, songs: List<String>, appleResults: String?): String? {
        serve(songs, emptyList(), appleResults)
        return runBlocking { ExactMatcher(fake.client(), "US").youtubeQueue(MusicService.YOUTUBE_MUSIC, listOf(metadata)) {} }?.url?.removePrefix(WATCH)
    }

    /** What a link to "Song" by [wanted] opens of a "Song" by [found]: on YouTube Music, Apple Music and Deezer. */
    private fun opensOfAnother(wanted: String, found: String): List<String?> {
        val link = MusicMetadata("Song", wanted, lengthMs = 240_000)
        val onYouTube = opens(link, listOf(row("Song", "$found • Album • 4:00", "other000000")), emptyList(), "")
        serve(emptyList(), emptyList(), JSONObject(apple("Song", found, 240_000, 11, "Album")).put("trackViewUrl", "https://music.apple.com/us/song/11").toString())
        val onApple = runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.APPLE_MUSIC, link) }
        serve(emptyList(), emptyList(), "", deezer = """[{"id":1,"title":"Song","artist":{"name":"$found"},"duration":240,"link":"https://www.deezer.com/track/1"}]""")
        val onDeezer = runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.DEEZER, link) }
        return listOf(onYouTube, onApple, onDeezer)
    }

    private val openedEverywhere = listOf("other000000", "https://music.apple.com/us/song/11", "https://www.deezer.com/track/1")

    /**
     * PR #1335's second review: a title only the loose reading takes, "Hello World" for "Hello World (From Movie)", with the
     * lead in another script and the guest shared, still opens: in a queue, by the row's loose name, and on its own, by
     * the song Apple names loosely. Another band in the link's script doesn't.
     */
    @Test
    fun aLooseTitleWithTheLeadInAnotherScriptStillOpens() {
        val link = MusicMetadata("Hello World (From Movie)", "Kenshi Yonezu feat. Guest", lengthMs = 262_000)
        val jp = row("Hello World", "米津玄師 feat. Guest • Album • 4:22", "jp000000000")
        assertEquals("jp000000000", queue(link, listOf(jp), ""))
        assertEquals("jp000000000", queue(link, listOf(jp), null))
        assertEquals("jp000000000", opens(link, listOf(jp), emptyList(), apple("Hello World", "米津玄師 feat. Guest", 262_000, 11, "Album")))
        val other = row("Hello World", "Other Band feat. Guest • Album • 4:22", "other000000")
        assertEquals(null, queue(link.copy(artist = "Band feat. Guest"), listOf(other), ""))
    }

    /**
     * PR #1335's third review: a lead that ends in a number, "112" or "Sum 41", keeps the guest after it in the loose
     * reading too, so another band's song with the same guest opens nowhere, either way round.
     */
    @Test
    fun aLooseTitleIsToldApartFromALeadThatEndsInANumber() {
        val pairs = listOf("Band" to "112", "112" to "Band", "Band" to "Sum 41", "Sum 41" to "Band", "UB40" to "Band", "Band 42" to "Level 42")
        for ((wanted, found) in pairs) {
            val link = MusicMetadata("Hello World (From Movie)", "$wanted feat. Guest", lengthMs = 262_000)
            val other = row("Hello World", "$found feat. Guest • Album • 4:22", "other000000")
            assertEquals(found, null, queue(link, listOf(other), ""))
            assertEquals(found, null, queue(link, listOf(other), null))
            assertEquals(found, null, opens(link, listOf(other), emptyList(), apple("Hello World", "$found feat. Guest", 262_000, 11, "Album")))
        }
        // The band's own song still opens loosely.
        val own = row("Hello World", "Sum 41 feat. Guest • Album • 4:22", "own00000000")
        assertEquals("own00000000", queue(MusicMetadata("Hello World (From Movie)", "Sum 41 feat. Guest", lengthMs = 262_000), listOf(own), ""))
    }

    /**
     * PR #1335's second and third reviews: a lead with no letters, "112", is written as Latin credits write it, so a guest
     * both credits share is no match for another lead in Latin, either way round. A lead that's all signs, "!!!", is told
     * apart from any: another writing of it is rare.
     */
    @Test
    fun aLeadWithNoLettersIsToldApartFromAnother() {
        val pairs = listOf("Band" to "112", "112" to "Band", "112" to "702", "Band" to "!!!", "!!!" to "Band")
        for ((wanted, found) in pairs) {
            assertEquals(found, listOf(null, null, null), opensOfAnother("$wanted feat. Guest", "$found feat. Guest"))
        }
        // The band's own row still opens.
        assertEquals("own00000000", opens(MusicMetadata("Song", "112 feat. Guest", lengthMs = 240_000),
            listOf(row("Song", "112 feat. Guest • Album • 4:00", "own00000000")), emptyList(), ""))
    }

    /**
     * PR #1335's third review: a name in digits may be one written in Han elsewhere, so with a shared guest it opens, as on
     * main. Written wide, "１１２" is "112" itself. A name in hiragana may be the one in katakana, "ー" and all, but two in
     * katakana are told apart.
     */
    @Test
    fun aNameWrittenTwoWaysWithTheGuestStillOpens() {
        for ((wanted, found) in listOf("831" to "八三夭", "八三夭" to "831", "112" to "１１２", "１１２" to "112", "そーだ" to "ソーダ")) {
            assertEquals(found, openedEverywhere, opensOfAnother("$wanted feat. Guest", "$found feat. Guest"))
        }
        assertEquals(listOf(null, null, null), opensOfAnother("ソーダ feat. Guest", "コーラ feat. Guest"))
    }

    private data class Guested(val title: String, val artist: String, val name: String, val credit: String, val seconds: Int, val isIt: Boolean)

    /** Spotify names a guest by "with", which others name by "feat.", or only credit. */
    @Test
    fun aGuestSaidByWithIsOneTheCreditsName() {
        val both = "Ann, Bea & Cam"
        for (case in listOf(
            Guested("Song (with Bea)", both, "Song", "Ann", 243, true),
            Guested("Song", "Ann", "Song (With Bea & Cam)", both, 243, true),
            Guested("Song [with Bea] (Remix)", both, "Song (feat. Bea) [Remix]", both, 300, true),
            Guested("Song (with Bea)", "Ann", "Song (with Bea)", both, 300, true),
            // Sung anew with a guest, it's another recording, as "with" anyone no one credits, or with an orchestra.
            Guested("Song (with Bea)", both, "Song", "Ann", 244, false),
            Guested("Song (with Dan)", both, "Song", both, 240, false),
            Guested("Song (with Strings)", "Ann, Strings", "Song", "Ann, Strings", 240, false),
            Guested("Song (with The Royal Philharmonic Orchestra)", "Ann, Royal Philharmonic Orchestra", "Song", "Ann", 240, false),
            Guested("Song (with !)", "Ann", "Song", "Ann", 240, false),
            Guested("Song (with Bea)", both, "Song (Live)", both, 240, false),
        )) {
            val link = MusicMetadata(case.title, case.artist, lengthMs = case.seconds * 1000L)
            val onYouTube = opens(link, listOf(row(case.name, "${case.credit} • Hits • 4:00", "song0000000")), emptyList(), "")
            assertEquals("$case", if (case.isIt) "song0000000" else null, onYouTube)
            serve(emptyList(), emptyList(), "", deezer = """[{"id":1,"title":"${case.name}","artist":{"name":"${case.credit}"},"duration":240,"link":"https://www.deezer.com/track/1"}]""")
            val onDeezer = runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.DEEZER, link) }
            assertEquals("$case", if (case.isIt) "https://www.deezer.com/track/1" else null, onDeezer)
        }
        // A queue takes a song that has all the words of the other's.
        val link = MusicMetadata("Old Song (with Bea)", both, lengthMs = 240_000)
        assertEquals("song0000000", queue(link, listOf(row("The Old Song", "Ann • Hits • 4:00", "song0000000")), ""))
    }

    /** Issue #1250: for a plain link, an unmarked row as long as it beats a disco version's row listed before it. */
    @Test
    fun anUnmarkedRowAsLongAsTheLinkBeatsAnEarlierDiscoRow() {
        val link = MusicMetadata("Song", "Band", lengthMs = 449_000)
        val disco = row("Song", "Band • Album (Disco Version) • 7:27", "disco000000")
        val single = row("Song", "Band • Single • 7:29", "single00000")
        assertEquals("single00000", opens(link, listOf(disco, single), emptyList(), ""))
        assertEquals("single00000", opens(link, listOf(disco, single), emptyList(), null))
        assertEquals("single00000", opens(link, listOf(single, disco), emptyList(), ""))
        // An unmarked row 5 seconds off may be another cut: the first row opens, as main did.
        assertEquals("disco000000", opens(link, listOf(disco, row("Song", "Band • Single • 7:34", "single00000")), emptyList(), ""))
        // As near as the disco row, the unmarked one is the plain link's.
        assertEquals("single00000", opens(link.copy(lengthMs = 448_000), listOf(disco, single), emptyList(), ""))
        // A disco row nearer the link than the unmarked one is the link's.
        assertEquals("disco000000", opens(link.copy(lengthMs = 447_000), listOf(disco, single), emptyList(), ""))
        // With no length on the link, nothing says it's the disco cut: the unmarked row.
        assertEquals("single00000", opens(link.copy(lengthMs = null), listOf(disco, single), emptyList(), ""))
    }

    /**
     * Issue #1302: a row YouTube Music lists without a length fits the catalog's edition as long as the link by its take
     * alone, so a live row is no studio edition's, in either order.
     */
    @Test
    fun aRowWithNoLengthFitsTheLinkedEditionByItsTake() {
        val editions = apple("Song", "Artist", 210_000, 11, "Album") + "," + apple("Song", "Artist", 300_000, 12, "Live at Budokan")
        val live = row("Song", "Artist • Live at Budokan", "live0000000")
        val studio = row("Song", "Artist • Greatest Hits", "studio00000")
        val link = MusicMetadata("Song", "Artist", lengthMs = 210_000)
        assertEquals("studio00000", opens(link, listOf(live, studio), emptyList(), editions))
        assertEquals("studio00000", opens(link, listOf(studio, live), emptyList(), editions))
    }

    /** The live row as long as the link is the link's, unless its album says it's a take that isn't live. */
    @Test
    fun aLinksAlbumOfAnotherTakeHasNoLiveRow() {
        for ((album, opened) in listOf("Hits" to "live0000000", "Hits (Live)" to "live0000000", "Hits (Instrumental)" to null)) {
            val rows = listOf(row("Song", "Artist • $album • 4:00", "first000000"), row("Song (Live)", "Artist • Live at Hall • 3:20", "live0000000"))
            assertEquals(album, opened, opens(MusicMetadata("Song", "Artist", album = album, lengthMs = 200_000), rows, emptyList(), ""))
        }
        // Nor is a karaoke album's, live or not, the song that's sung.
        val rows = listOf(row("Song", "Artist • Hits • 4:00", "first000000"), row("Song (Live)", "Artist • Karaoke Hits Ao Vivo Em Salvador • 3:20", "live0000000"))
        assertEquals(null, opens(MusicMetadata("Song", "Artist", album = "Hits", lengthMs = 200_000), rows, emptyList(), ""))
    }

    /** A live album says what its song's name leaves out, and not that another recording is the live one. */
    @Test
    fun aLiveAlbumsInstrumentalIsNotTheLiveSong() {
        val link = MusicMetadata("Song (Live)", "Artist", lengthMs = 200_000)
        for ((name, opened) in listOf("Song" to "wembley0000", "Song (Live at Wembley)" to "wembley0000", "Song (Instrumental)" to null, "Song (Demo)" to null)) {
            assertEquals(name, opened, opens(link, listOf(row(name, "Artist • Live at Wembley • 3:20", "wembley0000")), emptyList(), ""))
        }
    }

    /** A note right after a guest's name is the recording's: a club mix isn't the song, and a disco mix is its disco version. */
    @Test
    fun aNoteAfterAGuestsNameSaysWhichRecordingItIs() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        fun opened(link: MusicMetadata, name: String, service: MusicService): String? {
            serve(listOf(row(name, "Artist • Album • 4:00", "take0000000")), emptyList(), "")
            return runBlocking { ExactMatcher(fake.client(), "US").find(service, link) }?.substringAfterLast('=')
        }
        for (service in listOf(MusicService.YOUTUBE_MUSIC, MusicService.YOUTUBE)) {
            assertEquals("$service", "take0000000", opened(link, "Song feat. Guest", service))
            assertNull("$service", opened(link, "Song feat. Guest (Club Mix)", service))
            assertEquals("$service", "take0000000", opened(link.copy(title = "Song (Disco Version)"), "Song feat. Guest (Disco Mix)", service))
        }
    }

    /** What YouTube Music has for [metadata], with the rows [songs] and Apple's search [appleResults], and whether it lasts. */
    private fun looksFor(metadata: MusicMetadata, songs: List<String>, appleResults: String?): ExactMatcher.Match {
        fake.requestedUrls.clear()
        serve(songs, emptyList(), appleResults)
        return runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.YOUTUBE_MUSIC, metadata) }
    }

    /**
     * Issue #1302: a row named both ways, "歌 - Song", is the link's by the half that's its title, so it opens with no
     * store's word on it: for now while Apple is down, and to last when Apple has no such song. Of two such rows, the
     * unmarked one as long as the link beats a disco version's listed first, as among rows of the link's exact name.
     */
    @Test
    fun aRowNamedBothWaysOpensWithNoStoresWordOnIt() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val both = listOf(row("歌 - Song", "Artist • Album • 4:00", "both0000000"))
        assertEquals(ExactMatcher.Match.Found(WATCH + "both0000000", lasting = false), looksFor(link, both, null))
        assertEquals(ExactMatcher.Match.Found(WATCH + "both0000000", lasting = false), looksFor(link.copy(lengthMs = null), both, null))
        assertEquals(ExactMatcher.Match.Found(WATCH + "both0000000"), looksFor(link, both, ""))
        val disco = row("歌 - Song", "Band • Album (Disco Version) • 7:27", "disco000000")
        val single = row("歌 - Song", "Band • Single • 7:29", "single00000")
        val band = MusicMetadata("Song", "Band", lengthMs = 449_000)
        assertEquals(ExactMatcher.Match.Found(WATCH + "single00000"), looksFor(band, listOf(disco, single), ""))
        assertEquals(ExactMatcher.Match.Found(WATCH + "single00000", lasting = false), looksFor(band, listOf(disco, single), null))
    }

    /**
     * Issue #1302: a live link's one live row among the rows of its name is the link's by the rows alone. No store is
     * asked, so it opens the same, and to last, while Apple is down. The other row is the song's by its album's word,
     * "Live Wire", or by a word no note marks, "Song Live".
     */
    @Test
    fun aLiveLinksOneLiveRowOpensWithoutAskingAStore() {
        val link = MusicMetadata("Song (Live)", "Artist", lengthMs = 240_000)
        val byAlbum = listOf(row("Song", "Artist • Live Wire • 4:00", "other000000"), row("Song", "Artist • Live at Budokan • 4:00", "live0000000"))
        val byName = listOf(row("Song Live", "Artist • Album • 4:00", "other000000"), row("Song (Live)", "Artist • Live at Budokan • 4:00", "live0000000"))
        val cases = mapOf("by album" to byAlbum, "by album, live first" to byAlbum.reversed(), "by name" to byName, "by name, live first" to byName.reversed())
        for ((case, rows) in cases) for (appleResults in listOf(null, "")) {
            assertEquals("$case, Apple $appleResults", ExactMatcher.Match.Found(WATCH + "live0000000"), looksFor(link, rows, appleResults))
            assertEquals("$case, Apple $appleResults", emptyList<String>(), fake.requestedUrls.filter { "music.youtube.com" !in it })
        }
    }

    /**
     * Issue #1302: a plain link as long as Apple's live edition, and not its studio one, is the live take's. Its live
     * rows are the link's, though neither its title nor its album says live, and the one on Apple's live album opens,
     * wherever it's listed. With none on that album, the first live row opens.
     */
    @Test
    fun aPlainLinkAsLongAsApplesLiveEditionOpensALiveRow() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 300_000)
        val editions = apple("Song", "Artist", 210_000, 11, "Album") + "," + apple("Song", "Artist", 300_000, 12, "Live at Budokan")
        val budokan = row("Song", "Artist • Live at Budokan • 5:00", "budokan0000")
        val tokyo = row("Song", "Artist • Live in Tokyo • 5:00", "tokyo000000")
        val studio = row("Song", "Artist • Album • 3:30", "studio00000")
        for (songs in listOf(listOf(tokyo, budokan, studio), listOf(budokan, tokyo, studio), listOf(studio, tokyo, budokan))) {
            assertEquals("budokan0000", opens(link, songs, emptyList(), editions))
        }
        val osaka = row("Song", "Artist • Live in Osaka • 5:00", "osaka000000")
        assertEquals("tokyo000000", opens(link, listOf(tokyo, osaka, studio), emptyList(), editions))
        // A link on an album without a voice isn't a singer's live take, however long it is.
        assertEquals(null, opens(link.copy(album = "Hits (Instrumental)"), listOf(tokyo, budokan, studio), emptyList(), editions))
        assertEquals("budokan0000", opens(link.copy(album = "Hits (Live)"), listOf(tokyo, budokan, studio), emptyList(), editions))
    }

    /**
     * Issue #1302: an album with no name picks no row. A link whose album is blank, or Apple's one edition with no
     * album, leaves the rows to the link's length: not a row that names no album either, nor one on an album named
     * with a sign, "÷", which has no letter.
     */
    @Test
    fun anAlbumWithNoNamePicksNoRow() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val album = row("Song", "Artist • Album • 4:00", "album000000")
        for (details in listOf("Artist • ÷ • 4:05", "Artist •   • 4:05", "Artist")) for (name in listOf("", " ")) {
            val other = row("Song", details, "other000000")
            for (rows in listOf(listOf(album, other), listOf(other, album))) {
                assertEquals("'$name' beside $details", "album000000", opens(link.copy(album = name), rows, emptyList(), ""))
            }
        }
        // Both rows as long as the link, 4 seconds apart: the first, as nothing tells them apart.
        val first = row("Song", "Artist • Album • 3:58", "album000000")
        val noAlbum = apple("Song", "Artist", 240_000, 11, "")
        for (details in listOf("Artist • ÷ • 4:02", "Artist •   • 4:02")) {
            val second = row("Song", details, "other000000")
            assertEquals(details, "album000000", opens(link, listOf(first, second), emptyList(), noAlbum))
            assertEquals(details, "other000000", opens(link, listOf(second, first), emptyList(), noAlbum))
        }
    }

    @Test
    fun theEditionWordIsNotTheNameOfAnAlbumOfSigns() {
        val link = song.copy(album = "÷ (Deluxe)")
        val hits = row("Song", "Artist • Hits • 4:00", "hits0000000")
        val plus = row("Song", "Artist • + (Deluxe) • 4:05", "plus0000000")
        val divide = row("Song", "Artist • ÷ (Deluxe) • 4:05", "divide00000")
        assertEquals("hits0000000", opens(link, listOf(hits, plus), emptyList(), ""))
        assertEquals("divide00000", opens(link, listOf(plus, divide), emptyList(), ""))
    }

    @Test
    fun aStoresEditionWordAloneCannotProveAnAlbumOfSigns() {
        val link = song.copy(album = null)
        val hits = row("Song", "Artist • Hits • 3:58", "hits0000000")
        val plus = row("Song", "Artist • + (Deluxe) • 4:02", "plus0000000")
        val edition = apple("Song", "Artist", 240_000, 11, "÷ (Deluxe)")
        assertEquals("hits0000000", opens(link, listOf(hits, plus), emptyList(), edition))
    }

    @Test
    fun aStoreCanIdentifyTheAlbumByOneSign() {
        val link = song.copy(album = null)
        val hits = row("Song", "Artist • Hits • 4:00", "hits0000000")
        val divide = row("Song", "Artist • ÷ • 4:00", "divide00000")
        val edition = apple("Song", "Artist", 240_000, 11, "÷")
        assertEquals("divide00000", opens(link, listOf(hits, divide), emptyList(), edition))
        val remaster = apple("Song", "Artist", 240_000, 11, "÷ (2024 Remaster)")
        assertEquals("divide00000", opens(link, listOf(hits, divide), emptyList(), remaster))
    }

    @Test
    fun typographyDoesNotChangeAnAlbumsSign() {
        val hits = row("Song", "Artist • Hits • 4:00", "hits0000000")
        for ((album, printed) in listOf("-" to "−", "–" to "-", "❤️" to "❤", "❤" to "❤︎", "＋" to "+")) {
            val signed = row("Song", "Artist • $printed • 4:05", "signed00000")
            assertEquals(printed, "signed00000", opens(song.copy(album = album), listOf(hits, signed), emptyList(), ""))
        }
    }

    @Test
    fun aLiveNameAndItsLengthPickTheFirstOfTwoAlbumsNamedWithSigns() {
        val link = song.copy(title = "Song (Live)", album = null)
        val divide = row(link.title, "Artist • ÷ • 4:00", "divide00000")
        val plus = row(link.title, "Artist • + • 4:00", "plus0000000")
        assertEquals("plus0000000", opens(link, listOf(plus, divide), emptyList(), ""))
        assertEquals(null, opens(link.copy(lengthMs = null), listOf(plus, divide), emptyList(), ""))
        assertEquals("divide00000", opens(link.copy(album = "÷"), listOf(plus, divide), emptyList(), ""))
    }

    @Test
    fun albumsNamedWithSignsKeepTheirOwnAnswerOnTheNextLookup() = runBlocking {
        val plus = row("Song", "Artist • + (Deluxe) • 4:00", "plus0000000")
        val divide = row("Song", "Artist • ÷ (Deluxe) • 4:00", "divide00000")
        serve(listOf(plus, divide), emptyList(), "")
        val cache = LookupCache(File(folder.newFolder(), "albums.json"), Dispatchers.Unconfined)
        val matcher = ExactMatcher(fake.client(), "US", cache = cache)
        suspend fun open(album: String) = matcher.find(MusicService.YOUTUBE_MUSIC, song.copy(album = album))
        assertEquals(WATCH + "plus0000000", open("+ (Deluxe)"))
        assertEquals(WATCH + "divide00000", open("÷ (Deluxe)"))
        val requests = fake.requestedUrls.size
        assertEquals(WATCH + "plus0000000", open("＋ (Deluxe)"))
        assertEquals(requests, fake.requestedUrls.size)
    }

    /**
     * An album named with signs alone, as "÷" is, is that album only: the link's "÷" picks the row on "÷", and none on
     * "+", though neither name has a letter. Main opened the row on "+", 5 seconds off, over one as long as the link.
     */
    @Test
    fun anAlbumNamedWithSignsIsNoOtherNamedWithSigns() {
        val link = MusicMetadata("Song", "Artist", album = "÷", lengthMs = 240_000)
        val plus = row("Song", "Artist • + • 4:05", "plus0000000")
        val divide = row("Song", "Artist • ÷ • 4:05", "divide00000")
        val hits = row("Song", "Artist • Hits • 4:00", "hits0000000")
        assertEquals("hits0000000", opens(link, listOf(hits, plus), emptyList(), ""))
        assertEquals("hits0000000", opens(link, listOf(plus, hits), emptyList(), ""))
        for (rows in listOf(listOf(plus, divide), listOf(divide, plus), listOf(hits, divide), listOf(divide, hits))) {
            assertEquals("divide00000", opens(link, rows, emptyList(), ""))
        }
        // Written with a space or without, or with a wide sign, it's one name.
        val untitled = listOf(row("Song", "Artist • ? • 4:05", "question000"), row("Song", "Artist • () • 4:05", "untitled000"))
        for (rows in listOf(untitled, untitled.reversed())) assertEquals("untitled000", opens(link.copy(album = "( )"), rows, emptyList(), ""))
        for (rows in listOf(listOf(plus, divide), listOf(divide, plus))) assertEquals("plus0000000", opens(link.copy(album = "＋"), rows, emptyList(), ""))
    }

    /**
     * Issue #1302: a result with nothing written on it is no one's. It opens nothing, alone or listed before the one
     * asked for: not a song, an album or an artist.
     */
    @Test
    fun aResultWithNothingWrittenOnItOpensNothing() {
        fun unnamed(opens: String) = """{"musicResponsiveListItemRenderer":{$opens}}"""
        fun browse(id: String) = """"navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}}"""
        val song = unnamed(""""playlistItemData":{"videoId":"unnamed0000"}""")
        assertEquals(ExactMatcher.Match.Missing, looksFor(MusicMetadata("Song", "Artist", lengthMs = 240_000), listOf(song), ""))
        assertEquals(ExactMatcher.Match.Missing, looksFor(MusicMetadata("Album", "Artist", ItemType.ALBUM), listOf(unnamed(browse("MPREb_none"))), ""))
        val artist = JSONObject(row("Artist", "Artist • 1M monthly audience", "")).apply {
            getJSONObject("musicResponsiveListItemRenderer").put("navigationEndpoint", JSONObject("{${browse("UC_artist")}}").getJSONObject("navigationEndpoint"))
        }.toString()
        assertEquals(ExactMatcher.Match.Found("https://music.youtube.com/channel/UC_artist"),
            looksFor(MusicMetadata("Artist", "Artist", ItemType.ARTIST), listOf(unnamed(browse("UC_none")), artist), ""))
    }

    /**
     * Issue #1302: Deezer's name proves no row on an album that says another version, as a karaoke album does. That row
     * is as long as Deezer says the song is, and still stays out: the other row opens, 4 seconds off the link.
     */
    @Test
    fun deezersNameProvesNoRowOnAnAlbumOfAnotherVersion() {
        val songs = listOf(row("Song", "Artist • Karaoke Hits • 4:00", "karaoke0000"), row("Song", "Artist • Collection • 4:04", "collection0"))
        val deezer = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":""},"duration":240}]"""
        assertEquals("collection0", opens(MusicMetadata("Song", "Artist", lengthMs = 240_000), songs, emptyList(), "", deezer))
    }

    /**
     * Issue #1302: a row in another script is the link's song when its home store sells, under the row's name, a
     * recording Apple has for the link. That's the one Apple names first, and each other edition as long as the link,
     * or, where the link has no length, as long as that first one. An edition of another length is another recording,
     * and one Apple doesn't have for the link is another song: neither proves the row.
     */
    @Test
    fun anEditionAsLongAsTheLinkProvesARowInAnotherScript() {
        val native = listOf(row("うた", "かしゅ • アルバム • 4:00", "native00000"))
        val japan = apple("うた", "かしゅ", 240_000, 12, "シングル")
        fun opensWith(link: MusicMetadata, us: String): String? {
            fake.handler = { request: Request ->
                val url = request.url
                val term = url.queryParameter("term").orEmpty()
                when {
                    url.host == "itunes.apple.com" && url.encodedPath == "/search" && url.queryParameter("country") == "JP" && term.startsWith("うた") ->
                        FakeSpotify.html(request, """{"results":[$japan]}""")
                    url.host == "itunes.apple.com" && url.encodedPath == "/search" && term.startsWith("Song") -> FakeSpotify.html(request, """{"results":[$us]}""")
                    url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                    url.host == "api.deezer.com" && url.encodedPath == "/search/artist" -> FakeSpotify.html(request, """{"data":[{"id":1,"name":"Artist"}]}""")
                    url.host == "api.deezer.com" -> FakeSpotify.html(request, """{"data":[]}""")
                    else -> FakeSpotify.html(request, page(if (FakeSpotify.bodyOf(request).contains(VIDEO_PARAMS)) emptyList() else native))
                }
            }
            return runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.YOUTUBE_MUSIC, link) }?.removePrefix(WATCH)
        }
        val link = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        val single = apple("Song", "Artist", 240_000, 12, "Single")
        // The album's take, 5:00, is the one Apple names first; the single is as long as the link.
        assertEquals("native00000", opensWith(link, apple("Song", "Artist", 300_000, 11, "Album") + "," + single))
        assertEquals(null, opensWith(link.copy(lengthMs = null), apple("Song", "Artist", 300_000, 11, "Album") + "," + single))
        // No length on the link: the single is as long as the first.
        assertEquals("native00000", opensWith(link.copy(lengthMs = null), apple("Song", "Artist", 240_000, 11, "Album") + "," + single))
        // Apple has no recording 12 for the link.
        assertEquals(null, opensWith(link, apple("Song", "Artist", 240_000, 11, "Album")))
    }

    /** The review of 415710769: what picks among rows nothing else tells apart must not pick against the link. */
    @Test
    fun anAlbumPicksNoRowAgainstTheLink() {
        val link = MusicMetadata("Song", "Artist", lengthMs = 240_000)
        // A link on a live album, named with its edition: the live rows are the link's, the studio row isn't.
        val live = row("Song", "Artist • Live at X • 4:00", "live0000000")
        val later = row("Song", "Artist • Live at X, Vol. 2 • 4:06", "later000000")
        val studio = row("Song", "Artist • Album • 4:00", "album000000")
        for (album in listOf("Live at X (Deluxe Edition)", "Live at X - Live")) {
            assertEquals(album, "live0000000", opens(link.copy(album = album), listOf(live, studio), emptyList(), ""))
            assertEquals(album, "live0000000", opens(link.copy(album = album), listOf(live, later, studio), emptyList(), null))
        }
        // The live album named with its remaster.
        val hitsLive = row("Song", "Artist • Hits (Live) • 4:00", "hitslive000")
        assertEquals("hitslive000", opens(link.copy(album = "Hits (Live) (2019 Remaster)"), listOf(hitsLive, studio), emptyList(), ""))
        assertEquals("hitslive000", opens(link.copy(album = "Hits (Live) (2019 Remaster)"), listOf(studio, hitsLive), emptyList(), ""))
        // Apple's album for the song picks no row 6 or 7 seconds off the link while another is as long as it.
        val hits = row("Song", "Artist • Hits • 4:00", "hits0000000")
        val longer = row("Song", "Artist • Album • 4:07", "longer00000")
        assertEquals("hits0000000", opens(link, listOf(hits, longer), emptyList(), apple("Song", "Artist", 241_000, 11, "Album")))
        assertEquals("hits0000000", opens(link, listOf(longer, hits), emptyList(), apple("Song", "Artist", 241_000, 11, "Album")))
        // The link's own album does, as the row is the link's release, a few seconds off as it's shown.
        assertEquals("longer00000", opens(link.copy(album = "Album"), listOf(longer, hits), emptyList(), ""))
        assertEquals("longer00000", opens(link.copy(album = "Album"), listOf(hits, longer), emptyList(), ""))
    }

    /** The link's own length picks no live row while a studio row is as long as the link, and no video comes before a song. */
    @Test
    fun aLiveRowIsNotTheLinksWhenAStudioRowIsAsLongAsTheLink() {
        val songs = listOf(row("Song (Live)", "Artist • Live at X • 4:00", "live0000000"), row("Song", "Artist • Song - Single • 3:30", "single00000"),
            row("Song", "Artist • Greatest Hits • 4:05", "hits0000000"), row("Song", "Artist • Album (Deluxe Edition) • 4:00", "deluxe00000"))
        val video = row("Artist - Song (Official Video)", "Artist • 10M views • 4:05", "video000000")
        assertEquals("deluxe00000", opens(song, songs, emptyList(), null))
        assertEquals("deluxe00000", opens(song, songs, listOf(video), ""))
        assertEquals("deluxe00000", opens(song.copy(album = null), songs.reversed(), emptyList(), ""))
    }

    /** A row that credits a guest more is the guest's version: Deezer's name for the song proves the artist's own row. */
    @Test
    fun deezersNameProvesNoRowThatCreditsSomeoneMore() {
        val songs = listOf(row("Song", "Artist • Album (Deluxe Edition) • 4:00", "deluxe00000"), row("Song", "Artist • Collection • 4:04", "collection0"),
            row("Song", "Artist, Rapper • Song (Rapper Version) • 4:02", "rapper00000"), row("Song", "Artist • Album • 4:00", "album000000"))
        val deezer = """[{"title":"Song","artist":{"id":1,"name":"Artist"},"album":{"title":""},"duration":240}]"""
        assertEquals("deluxe00000", opens(MusicMetadata("Song", "Artist", lengthMs = 240_000), songs, emptyList(), "", deezer))
    }

    /** Rows named in another script: the link's album picks, also when it says its remaster and the row doesn't. */
    @Test
    fun theLinksAlbumPicksAmongRowsInAnotherScript() {
        val native = "突然の贈りもの"
        val studio = row(native, "大貫妙子 • Mignonne • 5:04", "studio00000")
        val compilation = row(native, "大貫妙子 • Another Compilation • 5:04", "compilation")
        val us = apple("Totsuzen No Okurimono", "Taeko Onuki", 304_000, 7, "Mignonne")
        val jp = apple(native, "大貫妙子", 304_000, 7, "Mignonne")
        for (album in listOf(null, "Mignonne", "Mignonne (2019 Remaster)")) for (length in listOf(304_000L, null)) {
            for (rows in listOf(listOf(studio, compilation), listOf(compilation, studio))) {
                fake.handler = { request: Request ->
                    val url = request.url
                    when {
                        url.host == "itunes.apple.com" && url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[$us]}""")
                        url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[${jp.takeIf { url.queryParameter("country") == "JP" }.orEmpty()}]}""")
                        url.host == "api.deezer.com" -> FakeSpotify.html(request, """{"data":[]}""")
                        else -> FakeSpotify.html(request, page(if (FakeSpotify.bodyOf(request).contains(VIDEO_PARAMS)) emptyList() else rows))
                    }
                }
                val link = MusicMetadata("Totsuzen No Okurimono", "Taeko Onuki", album = album, lengthMs = length)
                val opened = runBlocking { ExactMatcher(fake.client(), "US").find(MusicService.YOUTUBE_MUSIC, link) }?.removePrefix(WATCH)
                assertEquals("album $album, length $length", "studio00000", opened)
            }
        }
    }

    /**
     * Without MusicBrainz, Apple's artist page can still name the artist. The row on the one album Apple has the song on
     * opens meanwhile, wherever it's listed. Without the artist page or with Apple down, it's retried.
     */
    @Test
    fun aNativeArtistWithNoAliasAnswerIsNotTheConcertTake() {
        val listed = listOf(row("突然の贈りもの - Totsuzen No Okurimono", "Taeko Onuki • Symphonic Concert 2016 • 5:02", "concert0000"),
            row("突然の贈りもの - Totsuzen No Okurimono", "Taeko Onuki • Mignonne • 5:05", "studio00000"))
        val apple = """{"trackId":7,"artistId":74564428,"trackName":"Totsuzen No Okurimono","artistName":"Taeko Onuki","trackTimeMillis":304293,"collectionName":"Mignonne"}"""
        val deezer = """[{"title":"Totsuzen No Okurimono","artist":{"id":1,"name":"Taeko Onuki"},"album":{"title":"Mignonne"},"duration":304}]"""
        val page = "https://music.apple.com/jp/artist/%E5%A4%A7%E8%B2%AB%E5%A6%99%E5%AD%90/74564428?uo=4"
        for ((appleUp, profile) in listOf(true to true, true to false, false to false)) for (songs in listOf(listed, listed.reversed())) {
            serve(songs, emptyList(), apple.takeIf { appleUp }, deezer, artist = "Taeko Onuki")
            val answer = fake.handler
            fake.handler = { request ->
                if (profile && request.url.queryParameter("id") == "74564428" && request.url.queryParameter("country") == "JP") {
                    FakeSpotify.html(request, """{"results":[{"artistId":74564428,"artistName":"Taeko Onuki","artistLinkUrl":"$page"}]}""")
                } else answer(request)
            }
            val match = runBlocking { ExactMatcher(fake.client(), "US").lookFor(MusicService.YOUTUBE_MUSIC,
                MusicMetadata("Totsuzen No Okurimono", "大貫妙子", lengthMs = 304_293)) }
            val studio = ExactMatcher.Match.Found(WATCH + "studio00000", lasting = false)
            assertEquals("Apple up: $appleUp, artist page: $profile", if (profile) studio else ExactMatcher.Match.Failed, match)
        }
    }

    /** The real MusicBrainz client, with its 1.1 s gap: asked just before, its answer still comes in time. */
    @Test
    fun theArtistsOtherNameWaitsOutMusicBrainzsGap() = runBlocking {
        val concert = row("突然の贈りもの - Totsuzen No Okurimono", "Taeko Onuki • Symphonic Concert 2016 • 5:02", "concert0000")
        val studio = row("突然の贈りもの - Totsuzen No Okurimono", "Taeko Onuki • Mignonne • 5:05", "studio00000")
        val apple = """{"trackId":7,"trackName":"Totsuzen No Okurimono","artistName":"Taeko Onuki","trackTimeMillis":304293,"collectionName":"Mignonne"}"""
        val track = """[{"title":"Totsuzen No Okurimono","artist":{"id":1,"name":"Taeko Onuki"},"album":{"title":"Mignonne"},"duration":304}]"""
        for (appleUp in listOf(true, false)) {
            for (askedJustBefore in listOf(false, true)) {
                serve(listOf(concert, studio), emptyList(), apple.takeIf { appleUp }, track, artist = "Taeko Onuki")
                val answer = fake.handler
                fake.handler = { request ->
                    if (request.url.host == "musicbrainz.org") {
                        FakeSpotify.html(request, """{"artists":[{"id":"a1","name":"大貫妙子","aliases":[{"name":"Taeko Onuki","type":"Artist name"}]}]}""")
                    } else answer(request)
                }
                val brainz = MusicBrainz(fake.client(), "1", LookupCache(File(folder.newFolder(), "mb.json"), Dispatchers.Unconfined),
                    MusicBrainz.Turn(), Dispatchers.Unconfined, MusicBrainz.ASK_GAP_MS)
                // Another lookup of the app, as a Spotify artist's or a song's year, just before.
                if (askedJustBefore) brainz.artistAliases("Someone Else")
                val matcher = ExactMatcher(fake.client(), "US", artistAliases = brainz.matcherArtistAliases)
                val match = matcher.lookFor(MusicService.YOUTUBE_MUSIC, MusicMetadata("Totsuzen No Okurimono", "大貫妙子", lengthMs = 304_293))
                assertEquals("Apple up: $appleUp, asked just before: $askedJustBefore", WATCH + "studio00000", (match as ExactMatcher.Match.Found).url)
            }
        }
    }

    private companion object {
        const val WATCH = "https://music.youtube.com/watch?v="
        const val VIDEO_PARAMS = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="
    }
}
