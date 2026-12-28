package com.astrovm.crosstune

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Checks each service is read from the right endpoint. Runs under Robolectric for org.json. */
@RunWith(RobolectricTestRunner::class)
class LinkResolverTest {

    private val fake = FakeSpotify()
    private val resolver = LinkResolver(fake.client())

    private fun resolve(text: String): Resolution = runBlocking { resolver.resolve(checkNotNull(MusicLinks.parse(text)) { "Expected MusicLinks.parse(text) to be non-null" }) }

    private fun respond(body: String, code: Int = 200) {
        fake.handler = { request: Request -> FakeSpotify.html(request, body, code = code) }
    }

    private fun assertResolved(text: String, metadataUrl: String, expected: MusicMetadata) {
        fake.requestedUrls.clear()
        val resolution = resolve(text) as Resolution.Resolved
        assertEquals(expected, resolution.metadata)
        assertEquals(listOf(metadataUrl), fake.requestedUrls)
    }

    @Test
    fun recognizedSongNeedsNoMetadataNetworkRequest() {
        val result = resolve("A Song by Example Band https://www.google.com/search?q=A+Song+by+Example+Band") as Resolution.Resolved
        assertEquals(MusicMetadata("A Song", "Example Band"), result.metadata)
        assertEquals(null, result.link.service)
        assertEquals(ItemType.TRACK, result.link.type)
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun olderShazamLinksAreLookedUpOnShazamThenAppleMusic() {
        val api = "https://cdn.shazam.com/discovery/v5/en-US/US/web/-/track/20066955"
        val lookup = "https://itunes.apple.com/lookup?id=1444027955&country=us"
        fake.handler = { request ->
            when (request.url.host) {
                "cdn.shazam.com" -> FakeSpotify.html(request, """{"key":"20066955","title":"Kiss the Rain","subtitle":"Billie Myers","trackadamid":"1444027955"}""")
                else -> FakeSpotify.html(request, """{"results":[{"trackName":"Kiss the Rain","artistName":"Billie Myers"}]}""")
            }
        }
        val result = resolve("https://www.shazam.com/track/20066955/kiss-the-rain") as Resolution.Resolved
        assertEquals(MusicLink(MusicService.APPLE_MUSIC, ItemType.TRACK, "1444027955", "https://music.apple.com/us/song/1444027955", "us"), result.link)
        assertEquals(MusicMetadata("Kiss the Rain", "Billie Myers"), result.metadata)
        assertEquals(listOf(api, lookup), fake.requestedUrls)

        // A song Apple Music doesn't have is known by its name, like one Now Playing heard.
        respond("""{"title":"Demo","subtitle":"Band","images":{"coverart":"https://example.com/cover.jpg"}}""")
        val named = resolve("https://www.shazam.com/track/1/demo") as Resolution.Resolved
        assertEquals(MusicMetadata("Demo", "Band", artworkUrl = "https://example.com/cover.jpg"), named.metadata)
        assertEquals(null, named.link.service)
        assertEquals("https://www.google.com/search?q=Demo%20by%20Band", named.link.url)
        // No cover is none, not an empty address to load.
        respond("""{"title":"Demo","subtitle":"Band","images":{}}""")
        assertEquals(MusicMetadata("Demo", "Band"), (resolve("https://www.shazam.com/track/5/demo") as Resolution.Resolved).metadata)
        // Nor is what it says is null: not the song "null" on Apple Music, by "null".
        respond("""{"title":"Demo","subtitle":null,"images":{"coverart":null},"trackadamid":null}""")
        assertEquals(MusicMetadata("Demo", ""), (resolve("https://www.shazam.com/track/6/demo") as Resolution.Resolved).metadata)
        respond("""{"title":null,"subtitle":"Band"}""")
        assertEquals(Resolution.Failed(AppError.METADATA_UNAVAILABLE), resolve("https://www.shazam.com/track/7/demo"))

        // Shazam answers an unknown key with nothing, and one with no title isn't usable.
        respond("", code = 204)
        assertEquals(Resolution.Failed(AppError.NOT_FOUND), resolve("https://www.shazam.com/track/2/x"))
        respond("""{"images":{}}""")
        assertEquals(Resolution.Failed(AppError.METADATA_UNAVAILABLE), resolve("https://www.shazam.com/track/3/x"))
        respond("", code = 503)
        assertEquals(Resolution.Failed(AppError.SERVICE_UNAVAILABLE), resolve("https://www.shazam.com/track/4/x"))
    }

    @Test
    fun googleSharedResultsAreFollowedToTheSongsTitle() {
        // It redirects to a search for the result.
        fake.handler = { request ->
            FakeSpotify.html(request, "<html>Google Search</html>", finalUrl = "https://www.google.com/search?kgmid=/g/11c2p4p6vv&hl=en&q=Iris&shem=dlvs1")
        }
        val result = resolve("Iris https://share.google/09OHXUIfQTRCqXUCJ") as Resolution.Resolved
        assertEquals(MusicMetadata("Iris", ""), result.metadata)
        assertEquals(null, result.link.service)
        assertEquals("https://www.google.com/search?q=Iris&kgmid=%2Fg%2F11c2p4p6vv", result.link.url)
    }

    @Test
    fun youtubeAndYoutubeMusicUseOEmbed() {
        respond("""{"title":"Blinding Lights","author_name":"The Weeknd - Topic"}""")
        val oEmbed = "https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fmusic.youtube.com%2Fwatch%3Fv%3D4NRXx6U8ABQ"
        assertResolved("https://music.youtube.com/watch?v=4NRXx6U8ABQ", oEmbed, MusicMetadata("Blinding Lights", "The Weeknd"))
    }

    @Test
    fun appleMusicUsesLookupForItemsAndThePageForPlaylists() {
        respond("""{"results":[{"trackName":"Song","artistName":"Artist"}]}""")
        assertResolved(
            "https://music.apple.com/ar/song/song/123",
            "https://itunes.apple.com/lookup?id=123&country=ar",
            MusicMetadata("Song", "Artist")
        )

        respond("""<meta property="og:title" content="Chill on Apple Music">""")
        assertResolved(
            "https://music.apple.com/us/playlist/chill/pl.abc",
            "https://music.apple.com/us/playlist/chill/pl.abc",
            MusicMetadata("Chill", "", ItemType.PLAYLIST)
        )

        respond("""{"resultCount":0,"results":[]}""")
        assertEquals(AppError.NOT_FOUND, (resolve("https://music.apple.com/us/album/x/999") as Resolution.Failed).error)
        respond("<html></html>")
        assertEquals(
            AppError.METADATA_UNAVAILABLE,
            (resolve("https://music.apple.com/us/playlist/x/pl.abc") as Resolution.Failed).error
        )
    }

    @Test
    fun deezerUsesItsApiAndReportsMissingItems() {
        respond("""{"title":"After Hours","artist":{"name":"The Weeknd"}}""")
        assertResolved(
            "https://www.deezer.com/en/album/137272602",
            "https://api.deezer.com/album/137272602",
            MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM)
        )

        respond("""{"error":{"type":"DataException","message":"no data","code":800}}""")
        val failed = resolve("https://www.deezer.com/track/1") as Resolution.Failed
        assertEquals(AppError.NOT_FOUND, failed.error)
        assertEquals(MusicService.DEEZER, failed.link?.service)
    }

    @Test
    fun tidalSoundCloudAndBandcampPages() {
        respond("<title>Blinding Lights by The Weeknd on TIDAL</title>")
        assertResolved(
            "https://listen.tidal.com/track/134858527",
            "https://tidal.com/track/134858527",
            MusicMetadata("Blinding Lights", "The Weeknd")
        )

        respond("""{"title":"Blinding Lights by The Weeknd","author_name":"The Weeknd"}""")
        assertResolved(
            "https://soundcloud.com/theweeknd/blinding-lights",
            "https://soundcloud.com/oembed?format=json&url=https%3A%2F%2Fsoundcloud.com%2Ftheweeknd%2Fblinding-lights",
            MusicMetadata("Blinding Lights", "The Weeknd")
        )

        respond("""<meta property="og:title" content="Record, by Band">""")
        assertResolved(
            "https://band.bandcamp.com/album/record",
            "https://band.bandcamp.com/album/record",
            MusicMetadata("Record", "Band", ItemType.ALBUM)
        )
    }

    /** Picked from its album, "Song" on "Hits (Live)" isn't the studio's, though its page says so only once. */
    @Test
    fun anAlbumsSongsAreOnIt() {
        val songs = { list: List<Pair<String, String?>> -> list.map { (title, album) -> MusicMetadata(title, "Band", album = album) } }
        respond("""<meta property="og:title" content="Hits (Live), by Band"><script type="application/ld+json">
            {"byArtist":{"name":"Band"},"track":{"itemListElement":[{"item":{"name":"Song"}},{"item":{"name":"Other"}}]}}</script>""")
        val album = (resolve("https://band.bandcamp.com/album/hits-live") as Resolution.Resolved).metadata
        assertEquals(songs(listOf("Song" to "Hits (Live)", "Other" to "Hits (Live)")), album.tracks)
        // One that says its own keeps it, and a playlist is no album.
        val results = """{"wrapperType":"collection","collectionName":"Hits","artistName":"Band"},
            {"wrapperType":"track","trackName":"Song","artistName":"Band","collectionName":"Hits - Single"}"""
        respond("""{"resultCount":2,"results":[$results]}""")
        val apple = (resolve("https://music.apple.com/us/album/hits/1") as Resolution.Resolved).metadata
        assertEquals("Hits", apple.title)
        assertEquals(listOf<String?>("Hits - Single"), apple.tracks.map { it.album })
        val embed = """{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[{"title":"Song","subtitle":"Band"}]}}}}}}"""
        respond("""<meta property="og:title" content="Hits (Live)"/><script id="__NEXT_DATA__" type="application/json">$embed</script>""")
        fun first(kind: String) = (resolve("https://open.spotify.com/$kind/2noRn2Aes5aoNVsU6iWThc") as Resolution.Resolved).metadata.tracks.single()
        assertEquals(MusicMetadata("Song", "Band", album = "Hits (Live)"), first("album"))
        assertEquals(MusicMetadata("Song", "Band"), first("playlist"))
    }

    @Test
    fun anAlbumsNameOnItsSongsCantFillTheMemory() {
        val tracks = List(64) { """{"title":"a"}""" }.joinToString(",")
        val embed = """{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[$tracks]}}}}}}"""
        respond("""<meta property="og:title" content="${"x".repeat(1024 * 1024)}"/><script id="__NEXT_DATA__" type="application/json">$embed</script>""")
        val album = (resolve("https://open.spotify.com/album/2noRn2Aes5aoNVsU6iWThc") as Resolution.Resolved).metadata
        assertEquals(31, album.tracks.size)
    }

    @Test
    fun unreadableJsonAndPrivateVideosFailWithTheLinkAttached() {
        respond("<html>not json</html>")
        val broken = resolve("https://youtu.be/4NRXx6U8ABQ") as Resolution.Failed
        assertEquals(AppError.METADATA_UNAVAILABLE, broken.error)
        assertEquals("https://www.youtube.com/watch?v=4NRXx6U8ABQ", broken.link?.url)

        respond("Unauthorized", code = 401)
        assertEquals(AppError.NOT_FOUND, (resolve("https://youtu.be/4NRXx6U8ABQ") as Resolution.Failed).error)
        // A page turned away, as a bot would be, says nothing about the song: the service is what failed.
        respond("Forbidden", code = 403)
        assertEquals(AppError.SERVICE_UNAVAILABLE, (resolve("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT") as Resolution.Failed).error)
        assertEquals(AppError.SERVICE_UNAVAILABLE, (resolve("https://band.bandcamp.com/track/song") as Resolution.Failed).error)
        assertEquals(AppError.NOT_FOUND, (resolve("https://soundcloud.com/band/song") as Resolution.Failed).error)
    }

    @Test
    fun status500SaysTheServiceIsUnavailable() {
        respond("Server error", code = 500)
        val result = resolve("https://www.deezer.com/track/1") as Resolution.Failed
        assertEquals(AppError.SERVICE_UNAVAILABLE, result.error)
        assertEquals("https://www.deezer.com/track/1", result.link?.url)
    }

    /** YouTube Music's answer about video [id], as its next song list has it. */
    private fun nextFor(id: String, title: String, byline: String, length: String, type: String) =
        """{"contents":{"panel":{"contents":[{"playlistPanelVideoRenderer":{"videoId":"other","title":{"runs":[{"text":"Another"}]}}},
            {"playlistPanelVideoRenderer":{"videoId":"$id","title":{"runs":[{"text":"$title"}]},"longBylineText":{"runs":[{"text":"$byline"}]},
            "lengthText":{"runs":[{"text":"$length"}]},"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/small.jpg"},{"url":"https://i.ytimg.com/big.jpg"}]},
            "navigationEndpoint":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_$type"}}}}}}]}}}"""

    @Test
    fun aVideoKeptFromBeingEmbeddedIsNamedByYouTubeMusic() {
        var next = nextFor("4NRXx6U8ABQ", "プラスティック・ラブ - Plastic Love (Official Video)", "Mariya Takeuchi • 79M views", "5:09", "OMV")
        fake.handler = { request ->
            if (request.url.host == "music.youtube.com") FakeSpotify.html(request, next) else FakeSpotify.html(request, "Unauthorized", code = 401)
        }
        // A label's official video is named as its channel names it, without what the title adds.
        val official = resolve("https://youtu.be/4NRXx6U8ABQ") as Resolution.Resolved
        assertEquals(MusicMetadata("プラスティック・ラブ - Plastic Love", "Mariya Takeuchi", artworkUrl = "https://i.ytimg.com/big.jpg"), official.metadata)
        assertTrue(fake.requestBodies.last().contains("\"videoId\":\"4NRXx6U8ABQ\""))
        // A song says how long it is.
        next = nextFor("4NRXx6U8ABQ", "夜に駆ける", "YOASOBI • 夜に駆ける • 2019", "4:22", "ATV")
        assertEquals(MusicMetadata("夜に駆ける", "YOASOBI", artworkUrl = "https://i.ytimg.com/big.jpg", lengthMs = 262_000), (resolve("https://music.youtube.com/watch?v=4NRXx6U8ABQ") as Resolution.Resolved).metadata)
        // Anyone else's upload is read from its title.
        next = nextFor("4NRXx6U8ABQ", "The Blue Hearts - Owaranai Uta (with lyrics)", "Fan • 195K views", "3:04", "UGC")
        assertEquals(MusicMetadata("Owaranai Uta", "The Blue Hearts", artworkUrl = "https://i.ytimg.com/big.jpg"), (resolve("https://youtu.be/4NRXx6U8ABQ") as Resolution.Resolved).metadata)
        // Not in its answer, or no answer, it's not found, as before.
        next = """{"contents":{}}"""
        assertEquals(AppError.NOT_FOUND, (resolve("https://youtu.be/4NRXx6U8ABQ") as Resolution.Failed).error)
        fake.handler = { request -> if (request.url.host == "music.youtube.com") throw java.io.IOException("offline") else FakeSpotify.html(request, "Forbidden", code = 403) }
        assertEquals(AppError.NOT_FOUND, (resolve("https://youtu.be/4NRXx6U8ABQ") as Resolution.Failed).error)
    }

    @Test
    fun aSoundCloudUploadKeptFromBeingEmbeddedIsNamedBySoundCloudsApi() {
        var answer: Pair<Int, String> = 200 to """{"kind":"track","title":"King of My Castle (Edit)","user":{"username":"Luca"},"permalink_url":"https://soundcloud.com/luca/castle"}"""
        fake.handler = { request ->
            when {
                request.url.toString() == ServiceApis.SOUNDCLOUD_URL -> FakeSpotify.html(request, """<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script>""")
                request.url.host == "a-v2.sndcdn.com" -> FakeSpotify.html(request, """client_id:"${"k".repeat(32)}${'"'}""")
                request.url.host == "api-v2.soundcloud.com" -> FakeSpotify.html(request, answer.second, code = answer.first)
                // Its owner lets it play only on SoundCloud, so oEmbed turns it away.
                else -> FakeSpotify.html(request, "Forbidden", code = 403)
            }
        }
        assertEquals(
            MusicMetadata("King of My Castle (Edit)", "Luca", url = "https://soundcloud.com/luca/castle"),
            (resolve("https://soundcloud.com/luca/castle") as Resolution.Resolved).metadata
        )
        assertTrue(fake.requestedUrls.last().contains("resolve?url=https%3A%2F%2Fsoundcloud.com%2Fluca%2Fcastle"))
        // Gone, or something other than a song, it's not found, as before.
        answer = 404 to "{}"
        assertEquals(AppError.NOT_FOUND, (resolve("https://soundcloud.com/luca/castle") as Resolution.Failed).error)
        answer = 200 to """{"kind":"playlist","title":"Party"}"""
        assertEquals(AppError.NOT_FOUND, (resolve("https://soundcloud.com/luca/castle") as Resolution.Failed).error)
        // A set turned away isn't asked about.
        fake.requestedUrls.clear()
        assertEquals(AppError.NOT_FOUND, (resolve("https://soundcloud.com/luca/sets/party") as Resolution.Failed).error)
        assertEquals(1, fake.requestedUrls.size)
    }

    @Test
    fun youTubeMusicsAlbumAndArtistPagesAreNamedByTheirHeaders() {
        val column = { text: String -> """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$text"}]}}}""" }
        val song = { title: String -> """{"musicResponsiveListItemRenderer":{"flexColumns":[${column(title)},${column(if (title == "Duet") "Duo" else " ")}]}}""" }
        respond(
            // Text comes in pieces, put back together as they come.
            """{"header":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Pocket "},{"text":"Park"}]},"straplineTextOne":{"runs":[{"text":"Miki Matsubara"}]},
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://yt3/small"},{"url":"https://yt3/big"}]}}}}},
            "contents":{"shelf":{"contents":[${song("真夜中のドア")},${song("Cross My Heart")},${song("Duet")}]}}}"""
        )
        assertEquals(
            MusicMetadata("Pocket Park", "Miki Matsubara", ItemType.ALBUM, "https://yt3/big", listOf(MusicMetadata("真夜中のドア", "Miki Matsubara", album = "Pocket Park"), MusicMetadata("Cross My Heart", "Miki Matsubara", album = "Pocket Park"),
                MusicMetadata("Duet", "Duo", album = "Pocket Park"))),
            (resolve("https://music.youtube.com/browse/MPREb_yB069tmn6yf") as Resolution.Resolved).metadata
        )
        assertTrue(fake.requestBodies.last().contains("\"browseId\":\"MPREb_yB069tmn6yf\""))
        respond("""{"header":{"musicImmersiveHeaderRenderer":{"title":{"runs":[{"text":"Miki Matsubara"}]}}}}""")
        assertEquals(MusicMetadata("Miki Matsubara", "", ItemType.ARTIST), (resolve("https://music.youtube.com/channel/UCT77P4HLpV7B2sbmuxa_djQ") as Resolution.Resolved).metadata)
        // No header, or no answer, can't be named.
        respond("""{"contents":{}}""")
        assertEquals(AppError.METADATA_UNAVAILABLE, (resolve("https://music.youtube.com/channel/UCT77P4HLpV7B2sbmuxa_djQ") as Resolution.Failed).error)
        respond("", code = 500)
        assertEquals(AppError.METADATA_UNAVAILABLE, (resolve("https://music.youtube.com/browse/MPREb_yB069tmn6yf") as Resolution.Failed).error)
    }

    @Test
    fun shortLinksFromOtherServicesFollowRedirects() {
        fake.handler = { request ->
            when (request.url.host) {
                "link.deezer.com" -> FakeSpotify.html(request, "", finalUrl = "https://www.deezer.com/track/908604612?utm=x")
                else -> FakeSpotify.html(request, """{"title":"Blinding Lights","artist":{"name":"The Weeknd"}}""")
            }
        }
        val resolution = resolve("https://link.deezer.com/s/abc") as Resolution.Resolved
        assertEquals("https://www.deezer.com/track/908604612", resolution.link.url)
        assertEquals(
            listOf("https://link.deezer.com/s/abc", "https://api.deezer.com/track/908604612"),
            fake.requestedUrls
        )
    }

    @Test
    fun deezerRateLimitsCanBeRetried() {
        respond("""{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""")
        assertEquals(AppError.RATE_LIMITED, (resolve("https://www.deezer.com/track/1") as Resolution.Failed).error)

        respond("""{"title":"","artist":{"name":"Someone"}}""")
        assertEquals(AppError.METADATA_UNAVAILABLE, (resolve("https://www.deezer.com/track/1") as Resolution.Failed).error)
    }

    @Test
    fun aSpotifyAlbumsEditionIsReadFromItsSongs() {
        // DAMN. as Spotify answered on 2026-12-06, trimmed: the album page names it, its embed page lists its songs.
        val page = requireNotNull(javaClass.getResource("/tidal/spotify-album-damn.html")).readText()
        val embed = requireNotNull(javaClass.getResource("/tidal/spotify-embed-album-damn.html")).readText()
        var embedCode = 200
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.encodedPath.startsWith("/embed/")) embed else page, code = if (request.url.encodedPath.startsWith("/embed/")) embedCode else 200) }
        val album = (resolve("https://open.spotify.com/album/4eLPsYPBmXABThSJ821sqY") as Resolution.Resolved).metadata
        assertEquals(MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM, releaseType = "album"), album.copy(artworkUrl = null, tracks = emptyList(), explicit = null))
        assertEquals(Triple(true, 14, false), Triple(album.explicit, album.tracks.size, album.editionUnread))
        // A playlist's songs say nothing of an edition.
        val playlist = (resolve("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M") as Resolution.Resolved).metadata
        assertEquals(null to false, playlist.explicit to playlist.editionUnread)
        // Without its songs, the album still opens, with its edition unread: not one that says none, so it's asked again.
        fun edition() = (resolve("https://open.spotify.com/album/4eLPsYPBmXABThSJ821sqY") as Resolution.Resolved).metadata.let { it.explicit to it.editionUnread }
        embedCode = 404
        assertEquals(null to true, edition())
        fake.handler = { request -> if (request.url.encodedPath.startsWith("/embed/")) throw java.io.IOException("offline") else FakeSpotify.html(request, page) }
        assertEquals(null to true, edition())
    }

    @Test
    fun aSpotifyAlbumIsCleanOnlyWhenItsEmbedPageListsAllItsSongs() {
        // DAMN.'s clean edition as Spotify answered on 2026-12-06, trimmed: none of its 14 songs is explicit.
        val embed = requireNotNull(javaClass.getResource("/tidal/spotify-embed-album-damn-clean.html")).readText()
        var count = 14
        fake.handler = { request ->
            val page = requireNotNull(javaClass.getResource("/tidal/spotify-album-damn-clean.html")).readText()
                .replace("</head>", """<meta name="music:song_count" content="$count"></head>""")
            FakeSpotify.html(request, if (request.url.encodedPath.startsWith("/embed/")) embed else page)
        }
        fun album() = (resolve("https://open.spotify.com/album/0bLXUfNT34mna9aXq8ex68") as Resolution.Resolved).metadata
        // All 14 listed: it's clean, and there are no more songs to say.
        assertEquals(Triple(false, 14, null), album().let { Triple(it.explicit, it.tracks.size, it.trackCount) })
        // One more than listed may be the explicit one, and the album page's count is kept.
        count = 15
        assertEquals(Triple(null, 14, 15), album().let { Triple(it.explicit, it.tracks.size, it.trackCount) })
    }

    @Test
    fun spotifyPlaylistsReadTheirSongsFromTheEmbedPageWhenItCanBeRead() {
        val page = """<meta property="og:title" content="Mix | Spotify"><meta name="music:song_count" content="1">"""
        val embed = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[{"title":"One","subtitle":"Band"}]}}}}}}</script>"""
        fun serve(embedResponse: (Request) -> okhttp3.Response) {
            fake.handler = { request -> if (request.url.encodedPath.startsWith("/embed/")) embedResponse(request) else FakeSpotify.html(request, page) }
        }
        val link = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"

        serve { FakeSpotify.html(it, embed) }
        val complete = (resolve(link) as Resolution.Resolved).metadata
        assertEquals(listOf(MusicMetadata("One", "Band")), complete.tracks)
        assertEquals(null, complete.trackCount)
        assertTrue(fake.requestedUrls.contains("https://open.spotify.com/embed/playlist/37i9dQZF1DXcBWIGoYBM5M"))

        // Without the songs, the playlist still resolves.
        serve { FakeSpotify.html(it, "", code = 404) }
        assertEquals(MusicMetadata("Mix", "", ItemType.PLAYLIST, trackCount = 1), (resolve(link) as Resolution.Resolved).metadata)
        serve { FakeSpotify.brokenBody(it) }
        assertEquals(emptyList<MusicMetadata>(), (resolve(link) as Resolution.Resolved).metadata.tracks)
        serve { FakeSpotify.html(it, """<script id="__NEXT_DATA__" type="application/json">{nope</script>""") }
        assertEquals(emptyList<MusicMetadata>(), (resolve(link) as Resolution.Resolved).metadata.tracks)
    }

    @Test
    fun newSourcesAndAlbumSongsAreReadFromTheRightPlaces() {
        respond("""{"resultCount":1,"results":[{"wrapperType":"collection","collectionName":"After Hours","artistName":"The Weeknd"}]}""")
        assertResolved(
            "https://music.apple.com/us/album/after-hours/1499378108",
            "https://itunes.apple.com/lookup?id=1499378108&country=us&entity=song",
            MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM, releaseType = "album")
        )
        respond("""<meta property="og:title" content="Road Trip">""")
        assertResolved(
            "https://music.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI",
            "https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI",
            MusicMetadata("Road Trip", "", ItemType.PLAYLIST)
        )
        respond("""{"title":"Last Last","author_name":"Burna Boy"}""")
        assertResolved(
            "https://audiomack.com/burna-boy/song/last-last",
            "https://audiomack.com/oembed?format=json&url=https%3A%2F%2Faudiomack.com%2Fburna-boy%2Fsong%2Flast-last",
            MusicMetadata("Last Last", "Burna Boy")
        )
    }
    @Test
    fun tidalSoundCloudAndAudiomackListsComeWithTheirSongs() {
        fake.handler = { request ->
            val body = when {
                request.url.host == "tidal.com" -> "<title>Mix by DJ on TIDAL</title>"
                request.url.host == "api.tidal.com" -> """{"items":[{"id":1,"title":"Song","artists":[{"name":"Band"}]}],"totalNumberOfItems":1}"""
                request.url.encodedPath == "/oembed" -> """{"title":"Party by Friend","author_name":"Friend"}"""
                request.url.toString() == ServiceApis.SOUNDCLOUD_URL -> """<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script>"""
                request.url.host == "a-v2.sndcdn.com" -> """client_id:"${"k".repeat(32)}${'"'}"""
                request.url.host == "api-v2.soundcloud.com" -> """{"tracks":[{"id":5,"title":"Tune","user":{"username":"Friend"}}]}"""
                else -> """{"results":{"tracks":[{"title":"Track","artist":"Rapper","url_slug":"track"}],"uploader":{"url_slug":"rapper"}}}"""
            }
            FakeSpotify.html(request, body)
        }
        val tidal = resolve("https://tidal.com/browse/playlist/36ea71a8-445e-41a4-82ab-6628c581535d") as Resolution.Resolved
        assertEquals(listOf(MusicMetadata("Song", "Band", url = "https://tidal.com/browse/track/1")), tidal.metadata.tracks)
        val set = resolve("https://soundcloud.com/friend/sets/party") as Resolution.Resolved
        assertEquals(listOf("Tune"), set.metadata.tracks.map { it.title })
        val album = resolve("https://audiomack.com/rapper/album/record") as Resolution.Resolved
        assertEquals(listOf(MusicMetadata("Track", "Rapper", url = "https://audiomack.com/rapper/song/track", album = "Party by Friend")), album.metadata.tracks)

        // A list whose songs can't be read still shows, without them: offline, or another answer than expected.
        fake.handler = { request ->
            when (request.url.host) {
                "tidal.com" -> FakeSpotify.html(request, "<title>Record by Band on TIDAL</title>")
                "api.tidal.com" -> FakeSpotify.html(request, "[]")
                else -> throw java.io.IOException("offline")
            }
        }
        val record = resolve("https://tidal.com/browse/album/42") as Resolution.Resolved
        assertEquals(MusicMetadata("Record", "Band", ItemType.ALBUM), record.metadata)
        fake.handler = { request ->
            if (request.url.encodedPath == "/oembed") FakeSpotify.html(request, """{"title":"Party by Friend","author_name":"Friend"}""") else throw java.io.IOException("offline")
        }
        assertEquals(emptyList<MusicMetadata>(), (resolve("https://soundcloud.com/friend/sets/party") as Resolution.Resolved).metadata.tracks)
    }

    @Test
    fun aPrestoAlbumIsReadFromTheApiBehindItsAppWithItsSongs() {
        fake.handler = { request ->
            when (request.url.encodedPath) {
                "/api/app/6/album/8269533" -> FakeSpotify.html(
                    request, """{"payload":{"title":"Kind Of Blue","artistSummary":"Miles Davis (trumpet), Bill Evans (piano)","images_sizes":[{"medium":"https://img/m.jpg"}]}}"""
                )
                "/api/app/6/tracks/8269533" -> FakeSpotify.html(
                    request, """{"payload":{"works":[{"artistData":[{"artistName":"Bill Evans"},{"artistName":"Miles Davis"}],"tracks":[{"singleFieldTrackTitle":"Davis, M: So What","duration":"9:07"}]}]}}"""
                )
                else -> FakeSpotify.html(request, """{"status":"error","code":54}""", code = 404)
            }
        }
        val album = resolve("https://www.prestomusic.com/jazz/products/8269533--kind-of-blue") as Resolution.Resolved
        assertEquals("https://streaming.prestomusic.com/album/8269533", album.link.url)
        assertEquals(
            MusicMetadata(
                "Kind Of Blue", "Miles Davis", ItemType.ALBUM, "https://img/m.jpg",
                tracks = listOf(MusicMetadata("So What", "Miles Davis", artworkUrl = "https://img/m.jpg", lengthMs = 547_000, album = "Kind Of Blue"))
            ),
            album.metadata
        )
        // One it doesn't have.
        assertEquals(AppError.NOT_FOUND, (resolve("https://streaming.prestomusic.com/album/1") as Resolution.Failed).error)
    }
}
