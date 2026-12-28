package com.astrovm.crosstune

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicLinksTest {

    private fun link(text: String): MusicLink? = (MusicLinks.parse(text) as? LinkInput.Link)?.link

    private fun assertLink(text: String, service: MusicService, type: ItemType, id: String, url: String, region: String? = null) {
        assertEquals(text, MusicLink(service, type, id, url, region), link(text))
    }

    /** What Now Playing shares: the song in words, then a search whose spaces became "+" and nothing else. */
    private fun nowPlaying(song: String, search: String = song) = "$song\nhttps://www.google.com/search?q=${search.replace(' ', '+')}"

    private fun recognized(text: String) = (MusicLinks.parse(text) as? LinkInput.RecognizedSong)?.metadata

    @Test
    fun shazamSongsOpenAsTheirAppleMusicSong() {
        val song = LinkInput.Link(MusicLink(MusicService.APPLE_MUSIC, ItemType.TRACK, "1109658204", "https://music.apple.com/us/song/1109658204", "us"))
        assertEquals(song, MusicLinks.parse("https://www.shazam.com/song/1109658204/iris"))
        // As Shazam shares it, and copied without the scheme.
        assertEquals(song, MusicLinks.parse("I used Shazam to discover Iris by The Goo Goo Dolls. https://www.shazam.com/song/1109658204/iris?referrer=share"))
        assertEquals(song, MusicLinks.parse("shazam.com/song/1109658204"))
        // Older links use Shazam's own key, looked up later.
        assertEquals(LinkInput.ShazamTrack("20066955"), MusicLinks.parse("https://www.shazam.com/track/20066955/kiss-the-rain"))
        assertEquals(LinkInput.ShazamTrack("20066955"), MusicLinks.parse("https://www.shazam.com/track//20066955/kiss-the-rain"))
        // Shazam's other pages aren't songs.
        assertEquals(null, MusicLinks.parse("https://www.shazam.com/artist/hugel/978839124"))
        assertEquals(null, MusicLinks.parse("https://www.shazam.com/song/iris"))
        assertEquals(null, MusicLinks.parse("https://www.shazam.com/track/kiss-the-rain"))
        assertEquals(null, MusicLinks.parse("https://www.shazam.com/charts/top-200/world"))
    }

    @Test
    fun googleSongResultsAreSearchedByTitle() {
        val iris = LinkInput.RecognizedSong("https://www.google.com/search?q=Iris&kgmid=%2Fg%2F11c2p4p6vv", MusicMetadata("Iris", ""))
        // Where Google's shared result leads, on any of its sites.
        assertEquals(iris, MusicLinks.parse("https://www.google.com/search?kgmid=/g/11c2p4p6vv&hl=en-AR&q=Iris&shem=dlvs1&source=sh/x/kp/osrp/m1/4"))
        assertEquals(iris, MusicLinks.parse("https://google.com.ar/search?q=Iris&kgmid=/g/11c2p4p6vv"))
        // With no artist, the field shows the link itself.
        assertEquals(iris.url, iris.text)
        // A plain search isn't a song, nor is a look-alike site.
        assertEquals(null, MusicLinks.parse("https://www.google.com/search?q=Iris"))
        assertEquals(null, MusicLinks.parse("https://www.google.com/search?kgmid=/g/11c2p4p6vv"))
        assertEquals(null, MusicLinks.parse("https://notgoogle.com/search?q=Iris&kgmid=/g/1"))
        assertEquals(null, MusicLinks.parse("https://www.google.com/maps?q=Iris&kgmid=/g/1"))
        // Its short links are followed later.
        assertEquals(LinkInput.ShortLink("https://share.google/09OHXUIfQTRCqXUCJ"), MusicLinks.parse("Iris https://share.google/09OHXUIfQTRCqXUCJ"))
        assertEquals(LinkInput.ShortLink("https://g.co/kgs/AbC123"), MusicLinks.parse("https://g.co/kgs/AbC123"))
        assertEquals(null, MusicLinks.parse("https://g.co/meet/abc"))
    }

    @Test
    fun nowPlayingSharesDecodeSongAndArtist() {
        val expected = LinkInput.RecognizedSong(
            "https://www.google.com/search?q=A%20Song%20by%20Example%20Band",
            MusicMetadata("A Song", "Example Band")
        )
        assertEquals(expected, MusicLinks.parse(nowPlaying("A Song by Example Band")))
        // The link box shows just its name, no search link after it.
        assertEquals("A Song by Example Band", expected.text)
        assertEquals(MusicMetadata("Walk by Night", "Band"), recognized(nowPlaying("Walk by Night by Band")))
        // The search isn't encoded, so "&" and "+" stay as they are.
        assertEquals(MusicMetadata("Mrs. Robinson", "Simon & Garfunkel"), recognized(nowPlaying("Mrs. Robinson by Simon & Garfunkel")))
        assertEquals(MusicMetadata("Gonna Make You Sweat", "C+C Music Factory"), recognized(nowPlaying("Gonna Make You Sweat by C+C Music Factory")))
        // A name can be written like a place in the wording.
        assertEquals(MusicMetadata("%2\$s", "Band"), recognized(nowPlaying("%2\$s by Band")))
        assertEquals(MusicMetadata("{artist}", "Band"), recognized(nowPlaying("{artist} by Band")))
        assertEquals(MusicMetadata("Song", "{title} %1\$s"), recognized(nowPlaying("Song by {title} %1\$s")))
    }

    @Test
    fun aNowPlayingSongIsReadBesideWhatElseIsShared() {
        val song = MusicMetadata("A Song", "Band")
        // An app can share its search alone too, or as an address, which is encoded.
        for (before in listOf("https://www.google.com/search?q=A+Song+by+Band", "https://www.google.com/search?q=Canci%C3%B3n", "Heard today:", "a\u2028b", "\r\n")) {
            assertEquals(before, song, recognized("$before\n ${nowPlaying("A Song by Band")}"))
        }
        assertNull(recognized("${nowPlaying("A Song by Band")}\nhttps://www.google.com/search?q=A+Song+by+Band"))
    }

    @Test
    fun nowPlayingSharesInEveryLanguage() {
        assertEquals(MusicMetadata("Canción", "Artista"), recognized(nowPlaying("Canción de Artista")))
        assertEquals(MusicMetadata("Lied", "Band"), recognized(nowPlaying("„Lied“ von Band")))
        assertEquals(MusicMetadata("노래", "가수"), recognized(nowPlaying("가수의 노래")))
        assertEquals(MusicMetadata("歌", "歌手"), recognized(nowPlaying("歌手的《歌》")))
        // Some languages share one wording and search another.
        assertEquals(MusicMetadata("Chanson", "Groupe"), recognized(nowPlaying("Chanson par Groupe", "Chanson (Groupe)")))
        assertEquals(MusicMetadata("Şarkı", "Grup"), recognized(nowPlaying("Grup, Şarkı", "Şarkı, Grup")))
        assertEquals(
            MusicMetadata("Песня", "Группа"),
            recognized(nowPlaying("\"Песня\", Группа", "Песня \"Песня\" исполнителя \"Группа\""))
        )
    }

    @Test
    fun otherGoogleSearchesAreNotSongs() {
        listOf(
            "https://www.google.com/search?q=A+Song+by+Example+Band",
            "https://www.google.com/search?q=A%20Song%20by%20Example%20Band",
            "https://www.google.com/search?q=what+to+do+by+tomorrow",
            "Look at this https://www.google.com/search?q=A+Song+by+Example+Band",
            nowPlaying("A Song by Other Band", "A Song by Example Band"),
            nowPlaying("weather"),
            nowPlaying(" by Band"),
            nowPlaying("A Song by Example Band") + "&utm_source=test",
            "A Song by Example Band\nhttps://google.com/search?q=A+Song+by+Example+Band",
            "A Song by Example Band\nhttps://www.google.com.evil.example/search?q=A+Song+by+Example+Band"
        ).forEach { assertNull(it, MusicLinks.parse(it)) }
    }

    @Test
    fun youtubeVideosFromEveryUrlShape() {
        val id = "4NRXx6U8ABQ"
        val youtube = "https://www.youtube.com/watch?v=$id"
        assertLink("https://www.youtube.com/watch?v=$id&t=10", MusicService.YOUTUBE, ItemType.TRACK, id, youtube)
        assertLink("https://m.youtube.com/watch?v=$id", MusicService.YOUTUBE, ItemType.TRACK, id, youtube)
        assertLink("https://youtube.com/shorts/$id", MusicService.YOUTUBE, ItemType.TRACK, id, youtube)
        assertLink("https://www.youtube.com/live/$id", MusicService.YOUTUBE, ItemType.TRACK, id, youtube)
        assertLink("https://youtu.be/$id?si=abc", MusicService.YOUTUBE, ItemType.TRACK, id, youtube)
        assertLink(
            "Listen: https://music.youtube.com/watch?v=$id&list=RDAMVM",
            MusicService.YOUTUBE_MUSIC, ItemType.TRACK, id, "https://music.youtube.com/watch?v=$id"
        )

        // Playlists and channels have no usable metadata; malformed IDs aren't videos.
        listOf(
            "https://music.youtube.com/playlist?list=OLAK5uy_x",
            "https://www.youtube.com/@TheWeeknd",
            "https://www.youtube.com/watch",
            "https://www.youtube.com/watch?v=short",
            "https://youtu.be/",
            "https://www.youtube.com/shorts/$id/extra"
        ).forEach { assertNull(it, link(it)) }
    }

    @Test
    fun invidiousAndPipedLinksOnAnySiteAreYouTubeVideos() {
        val id = "4NRXx6U8ABQ"
        listOf("https://yewtu.be/watch?v=$id&t=5", "https://piped.example.org/watch?v=$id").forEach { url ->
            val parsed = checkNotNull(link(url)) { "Expected link(url) to be non-null" }
            assertEquals(url, MusicService.YOUTUBE, parsed.service)
            assertEquals("https://www.youtube.com/watch?v=$id", parsed.url)
            assertEquals(true, parsed.viaFrontend)
        }
        // The popular sites' other video paths count too, but not on any site.
        assertEquals("https://www.youtube.com/watch?v=$id", checkNotNull(link("https://inv.nadeko.net/shorts/$id")) { "Expected link(\"https://inv.nadeko.net/shorts/\$id\") to be non-null" }.url)
        assertEquals("https://www.youtube.com/watch?v=$id", checkNotNull(link("https://piped.video/embed/$id")) { "Expected link(\"https://piped.video/embed/\$id\") to be non-null" }.url)
        assertNull(link("https://example.org/embed/$id"))
        assertNull(link("https://piped.video/playlist?list=PL1"))
        // Only a video's watch page counts, and only with a real video ID.
        assertNull(link("https://yewtu.be/watch?v=short"))
        assertNull(link("https://yewtu.be/channel/$id"))
        assertEquals(false, checkNotNull(link("https://www.youtube.com/watch?v=$id")) { "Expected link(\"https://www.youtube.com/watch?v=\$id\") to be non-null" }.viaFrontend)
    }

    @Test
    fun appleMusicSongsAlbumsArtistsAndPlaylists() {
        assertLink(
            "https://music.apple.com/AR/song/cut-to-the-feeling/1445304939",
            MusicService.APPLE_MUSIC, ItemType.TRACK, "1445304939", "https://music.apple.com/AR/song/cut-to-the-feeling/1445304939", "ar"
        )
        assertLink(
            "https://music.apple.com/us/album/cut-to-the-feeling/1445304934?i=1445304939&ls=1",
            MusicService.APPLE_MUSIC, ItemType.TRACK, "1445304939",
            "https://music.apple.com/us/album/cut-to-the-feeling/1445304934?i=1445304939", "us"
        )
        assertLink(
            "https://music.apple.com/gb/album/after-hours/1499385848",
            MusicService.APPLE_MUSIC, ItemType.ALBUM, "1499385848", "https://music.apple.com/gb/album/after-hours/1499385848", "gb"
        )
        assertLink(
            "http://itunes.apple.com/album/id1499385848",
            MusicService.APPLE_MUSIC, ItemType.ALBUM, "1499385848", "https://itunes.apple.com/album/id1499385848", "us"
        )
        assertLink(
            "https://geo.music.apple.com/artist/the-weeknd/479756766",
            MusicService.APPLE_MUSIC, ItemType.ARTIST, "479756766", "https://geo.music.apple.com/artist/the-weeknd/479756766", "us"
        )
        assertLink(
            "https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd",
            MusicService.APPLE_MUSIC, ItemType.PLAYLIST, "pl.f4d106fed2bd",
            "https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd", "us"
        )
        listOf(
            "https://music.apple.com/us/browse",
            "https://music.apple.com/us/album",
            "https://music.apple.com/us/album/name/not-a-number",
            "https://music.apple.com/us/playlist/name/not-a-playlist-id"
        ).forEach { assertNull(it, link(it)) }
    }

    @Test
    fun deezerAndTidalItemsWithOrWithoutLocalePrefixes() {
        assertLink("https://www.deezer.com/en/track/908604612", MusicService.DEEZER, ItemType.TRACK, "908604612", "https://www.deezer.com/track/908604612")
        assertLink("https://deezer.com/album/137272602", MusicService.DEEZER, ItemType.ALBUM, "137272602", "https://www.deezer.com/album/137272602")
        assertLink("https://www.deezer.com/fr/artist/4050205", MusicService.DEEZER, ItemType.ARTIST, "4050205", "https://www.deezer.com/artist/4050205")
        assertLink("https://www.deezer.com/playlist/3155776842", MusicService.DEEZER, ItemType.PLAYLIST, "3155776842", "https://www.deezer.com/playlist/3155776842")
        assertNull(link("https://www.deezer.com/track/abc"))

        assertLink("https://tidal.com/browse/track/134858527", MusicService.TIDAL, ItemType.TRACK, "134858527", "https://tidal.com/track/134858527")
        assertLink("https://listen.tidal.com/album/134858522", MusicService.TIDAL, ItemType.ALBUM, "134858522", "https://tidal.com/album/134858522")
        // A song's link under its album's is the song.
        assertLink("https://tidal.com/browse/album/134858522/track/134858527", MusicService.TIDAL, ItemType.TRACK, "134858527", "https://tidal.com/track/134858527")
        assertLink(
            "https://www.tidal.com/playlist/0a1b-2c3d",
            MusicService.TIDAL, ItemType.PLAYLIST, "0a1b-2c3d", "https://tidal.com/playlist/0a1b-2c3d"
        )
        assertNull(link("https://tidal.com/track/bad_id!"))
        assertNull(link("https://tidal.com/browse"))
    }

    @Test
    fun soundCloudArtistsTracksAndSets() {
        assertLink("https://soundcloud.com/theweeknd", MusicService.SOUNDCLOUD, ItemType.ARTIST, "theweeknd", "https://soundcloud.com/theweeknd")
        assertLink("https://m.soundcloud.com/theweeknd/tracks", MusicService.SOUNDCLOUD, ItemType.ARTIST, "theweeknd", "https://soundcloud.com/theweeknd")
        assertLink(
            "https://soundcloud.com/theweeknd/blinding-lights?si=1",
            MusicService.SOUNDCLOUD, ItemType.TRACK, "theweeknd/blinding-lights", "https://soundcloud.com/theweeknd/blinding-lights"
        )
        assertLink(
            "https://www.soundcloud.com/theweeknd/sets/after-hours",
            MusicService.SOUNDCLOUD, ItemType.PLAYLIST, "theweeknd/sets/after-hours", "https://soundcloud.com/theweeknd/sets/after-hours"
        )
        listOf(
            "https://soundcloud.com/",
            "https://soundcloud.com/discover",
            "https://soundcloud.com/theweeknd/blinding-lights/comments/1",
            "https://soundcloud.com/theweeknd/likes/extra"
        ).forEach { assertNull(it, link(it)) }
    }

    @Test
    fun bandcampTracksAndAlbums() {
        assertLink(
            "https://artist.bandcamp.com/track/song?from=x",
            MusicService.BANDCAMP, ItemType.TRACK, "artist.bandcamp.com/track/song", "https://artist.bandcamp.com/track/song"
        )
        assertLink(
            "https://artist.bandcamp.com/album/record",
            MusicService.BANDCAMP, ItemType.ALBUM, "artist.bandcamp.com/album/record", "https://artist.bandcamp.com/album/record"
        )
        listOf(
            "https://artist.bandcamp.com/",
            "https://artist.bandcamp.com/merch/shirt",
            "https://daily.bandcamp.com/track/feature",
            "https://bandcamp.com/track/x"
        ).forEach { assertNull(it, link(it)) }
    }

    @Test
    fun shortLinksFromEveryServiceAreFollowedLater() {
        listOf(
            "https://spotify.link/abc", "http://www.spotify.link/abc", "https://link.deezer.com/s/abc",
            "https://deezer.page.link/abc", "https://dzr.page.link/abc", "https://on.soundcloud.com/abc"
        ).forEach { text ->
            val input = MusicLinks.parse(text) as LinkInput.ShortLink
            assertEquals(text.replace("http://", "https://"), input.url)
        }
        assertNull(MusicLinks.parse("https://example.com/abc"))
        assertNull(MusicLinks.parse("not a link"))
    }

    @Test
    fun spotifyLinksFoundInLandingPagesAndRedirects() {
        assertEquals(
            MusicLink(MusicService.SPOTIFY, ItemType.PLAYLIST, "37i9dQZF1DXcBWIGoYBM5M", "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"),
            MusicLinks.fromPage("<a href='https://open.spotify.com/intl-fr/playlist/37i9dQZF1DXcBWIGoYBM5M'>")
        )
        assertNull(MusicLinks.fromPage("<html></html>"))
        assertEquals(MusicService.DEEZER, MusicLinks.fromUrl("https://www.deezer.com/track/1".toHttpUrl())?.service)
        assertNull(MusicLinks.fromUrl("https://www.deezer.com/deezer-links-404".toHttpUrl()))
        assertNull(link("spotify:podcast:37i9dQZF1DXcBWIGoYBM5M"))
    }

    @Test
    fun anyPageOfAKnownServiceIsAttributedToIt() {
        val pages = mapOf(
            "https://open.spotify.com/show/abc" to MusicService.SPOTIFY,
            "https://www.spotify.com/premium" to MusicService.SPOTIFY,
            "https://spotify.link/x" to MusicService.SPOTIFY,
            "https://music.youtube.com/library" to MusicService.YOUTUBE_MUSIC,
            "https://www.youtube.com/@TheWeeknd" to MusicService.YOUTUBE,
            "https://youtu.be/" to MusicService.YOUTUBE,
            "https://youtube.com/feed" to MusicService.YOUTUBE,
            "https://music.apple.com/us/browse" to MusicService.APPLE_MUSIC,
            "https://www.deezer.com/en/channels" to MusicService.DEEZER,
            "https://deezer.page.link/x" to MusicService.DEEZER,
            "https://dzr.page.link/x" to MusicService.DEEZER,
            "https://listen.tidal.com/feed" to MusicService.TIDAL,
            "https://soundcloud.com/discover" to MusicService.SOUNDCLOUD,
            "https://artist.bandcamp.com/merch" to MusicService.BANDCAMP
        )
        pages.forEach { (url, service) -> assertEquals(url, service, MusicLinks.serviceFor(url)) }
        assertNull(MusicLinks.serviceFor("https://example.com/music"))
        assertNull(MusicLinks.serviceFor("not a url"))
    }

    @Test
    fun anApostropheInsideAWordIsPartOfTheLink() {
        val link = "https://music.apple.com/us/album/don't-stop-me-now/1440806041?i=1440806768"
        for (text in listOf(link, "Listen: '$link' now", "'$link'", "\"$link\"")) {
            assertEquals(text, link, MusicLinks.extractFirstUrl(text))
        }
        for (slug in listOf("rock-'n'-roll", "don't-stop-believin'", "l'été-d'Œuvre")) {
            val album = "https://music.apple.com/us/album/$slug/1440806041?i=1440806768"
            assertEquals(album, MusicLinks.extractFirstUrl("'$album' https://www.deezer.com/track/1"))
        }
        // One that ends a word closes a quote.
        val short = "https://www.deezer.com/track/3135556"
        for (text in listOf("'$short'", "'$short', 'https://other.example/a'", "$short' and", "$short'", "'$short'를 들어봐", "先に'$short'を再生して https://youtu.be/dQw4w9WgXcQ")) assertEquals(text, short, MusicLinks.extractFirstUrl(text))
        // However many there are, reading them takes no more of the phone's memory.
        val long = "https://a.example/" + "a'".repeat(50_000) + "b"
        assertEquals(long, MusicLinks.extractFirstUrl(long))
    }

    @Test
    fun linksWrappedInQuotesOrBracketsAreFound() {
        val spotify = "https://open.spotify.com/track/11dFghVXANMlKmJXsNCbNl"
        listOf("\"$spotify\"", "'$spotify'", "<$spotify>", "「$spotify」", "Listen: $spotify。", "“$spotify”", "‘$spotify’", "„$spotify“", "«$spotify»")
            .forEach {
                assertEquals(it, spotify, link(it)?.url)
                assertEquals(it, spotify, link("$it https://www.deezer.com/track/3135556")?.url)
                assertEquals(it, spotify, link(it.replace("https://", ""))?.url)
            }
        // An artist's own address could start with anything.
        val album = "https://artist.bandcamp.com/album/record"
        for (text in listOf("“%s”", "‘%s’", "„%s“", "«%s»", "\"%s\"", "'%s'", "<%s>", "「%s」", "(%s)", "[%s]", "{%s}", "(“%s”)", " “%s”. ")) {
            assertEquals(text, album, link(text.format("artist.bandcamp.com/album/record"))?.url)
            assertEquals(text, album, link(text.format(album))?.url)
        }
        assertEquals(album, link("Record:“artist.bandcamp.com/album/record”")?.url)
        // A note right after one is no part of it, but one that's all of the text has quotes of its own.
        for (note in listOf("「private」", "“new”", "（新曲）", "\"")) assertEquals(note, "https://soundcloud.com/theweeknd/blinding-lights", link("soundcloud.com/theweeknd/blinding-lights$note")?.url)
        assertEquals("1039796877", link(" music.apple.com/us/album/“heroes”/1039796877. ")?.id)
        assertNull(link("music.apple.com/us/album/“heroes”/1039796877 now"))
        // What closes one address opens the next one's words.
        assertEquals(spotify, link("https://example.com/a'(spotify:track:11dFghVXANMlKmJXsNCbNl)")?.url)
    }

    @Test
    fun linksWithoutAScheme() {
        assertEquals("https://open.spotify.com/track/11dFghVXANMlKmJXsNCbNl", link("open.spotify.com/track/11dFghVXANMlKmJXsNCbNl")?.url)
        assertEquals("https://www.youtube.com/watch?v=4NRXx6U8ABQ", link("www.youtube.com/watch?v=4NRXx6U8ABQ")?.url)
        assertEquals(LinkInput.ShortLink("https://spotify.link/AbCdEf"), MusicLinks.parse("spotify.link/AbCdEf"))
        // A sentence's end is no part of one alone either.
        assertEquals("https://soundcloud.com/theweeknd/blinding-lights", link("soundcloud.com/theweeknd/blinding-lights.")?.url)
        assertNull(MusicLinks.parse("example.com/track/11dFghVXANMlKmJXsNCbNl"))
        assertNull(MusicLinks.parse("g.co/kgs/AbC123"))
        assertNull(MusicLinks.parse("just some words"))
    }

    @Test
    fun aNameWithADotInItIsNotALinkButAnAddressIs() {
        // The dot proves nothing on its own: these are names, and nobody linked anywhere with them.
        listOf("Mr.Big", "S.O.S", "R.E.M", "A.B.C", "3.14", "Re:make", "Re:Zero", "Supercalifragilisticexpialidocious")
            .forEach { assertFalse(it, MusicLinks.looksLikeALink(it)) }

        // An address is one with something past its host, or a host Crosstune already knows.
        listOf(
            "open.spotify.com/track/11dFghVXANMlKmJXsNCbNl",
            "www.youtube.com/watch?v=4NRXx6U8ABQ",
            "example.com/watch?v=x#t=10",
            "example.tv/song",
            "open.spotify.com",
            "deezer.com",
            "music.youtube.com"
        ).forEach { assertTrue(it, MusicLinks.looksLikeALink(it)) }

        // A host can end in a dot, which a sentence or a name can too.
        for (text in listOf("example.com./private", "example.com.:443/a", "deezer.com.")) assertTrue(text, MusicLinks.looksLikeALink(text))
        for (text in listOf("Mr.Big.", "S.O.S.", "S.O.S./a", "feat./a", "example.com.")) assertFalse(text, MusicLinks.looksLikeALink(text))

        // What made a link before still does: a scheme, a bare path, a bare id.
        listOf("spotify:track:11dFghVXANMlKmJXsNCbNl", "/track/11dFghVXANMlKmJXsNCbNl", "11dFghVXANMlKmJXsNCbNl")
            .forEach { assertTrue(it, MusicLinks.looksLikeALink(it)) }

        assertFalse("   ", MusicLinks.looksLikeALink("   "))
        assertFalse("just some words", MusicLinks.looksLikeALink("just some words"))
        assertTrue(MusicLinks.looksLikeALink(" https://example.com/news\nhttps://example.org "))
        val messages = listOf("https://example.com/news song", "Meet me at 8,\ndetails (HTTPS://example.com)", "See WWW.example.com/invite?code=demo",
            "Hear (www.example.com/private)", "Hear <www.example.com/private>", "Hear “www.example.com/private”", "Hear ((www.example.com/a?b))", "Hear ①www.example.com/private")
        for (text in messages) assertTrue(text, MusicLinks.looksLikeALink(text))
        for (text in listOf("example.com/news song", "song https://", "http song", "www.memory Band", "www. Band", "(www.memory) Band")) assertFalse(text, MusicLinks.looksLikeALink(text))
        assertFalse(MusicLinks.looksLikeALink("example.t/song"))
    }

    @Test
    fun appleAlbumWithAnEmptyOrBrokenSongIdStaysAnAlbum() {
        listOf("", "abc").forEach { song ->
            assertLink(
                "https://music.apple.com/us/album/x/1499385848?i=$song",
                MusicService.APPLE_MUSIC, ItemType.ALBUM, "1499385848", "https://music.apple.com/us/album/x/1499385848", "us"
            )
        }
    }

    @Test
    fun lookalikeDomainsBelongToNoService() {
        listOf("https://notdeezer.com/x", "https://evilspotify.link/x", "https://faketidal.com/x", "https://mysoundcloud.com/x")
            .forEach { assertNull(it, MusicLinks.serviceFor(it)) }
    }

    @Test
    fun aSongRecognizedWithoutAnArtistIsLookedUpByItsNameAlone() {
        assertEquals("https://www.google.com/search?q=Hallelujah", MusicLinks.recognizedSong(MusicMetadata("Hallelujah", "")).url)
        assertEquals("https://www.google.com/search?q=Hallelujah%20by%20Jeff%20Buckley", MusicLinks.recognizedSong(MusicMetadata("Hallelujah", "Jeff Buckley")).url)
        // Its length, known from the app playing it, says which version it is, and the search stays the same.
        assertEquals(
            "https://www.google.com/search?q=Hallelujah%20by%20Jeff%20Buckley#length=413000",
            MusicLinks.recognizedSong(MusicMetadata("Hallelujah", "Jeff Buckley", lengthMs = 413_000)).url
        )
    }

    @Test
    fun textWithSeveralLinksIsAboutTheFirstThatsMusic() {
        assertLink(
            "Look at this https://example.com/post/1 and this song: https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT, then https://www.deezer.com/track/1",
            MusicService.SPOTIFY, ItemType.TRACK, "4cOdK2wGLETKBW3PvgPWqT", "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"
        )
        // None of them music is no link.
        assertNull(link("https://example.com/a https://example.org/b"))
    }

    @Test
    fun aLinkWithoutItsSchemeIsFoundOnALineOfItsOwn() {
        val id = "4cOdK2wGLETKBW3PvgPWqT"
        val url = "https://open.spotify.com/track/$id"
        for (own in listOf("open.spotify.com/track/$id", "spotify:track:$id", " Spotify:track:$id ")) {
            for (text in listOf(own, "https://example.com/a\n$own", "Hear this:\r\n$own\r\nhttps://www.deezer.com/track/1", "a\r$own\rb")) {
                assertLink(text, MusicService.SPOTIFY, ItemType.TRACK, id, url)
            }
        }
        assertLink("https://www.deezer.com/track/1\nspotify:track:$id", MusicService.DEEZER, ItemType.TRACK, "1", "https://www.deezer.com/track/1")
        // A bare ID is one alone, as a word can be as long.
        assertLink("\n $id\n", MusicService.SPOTIFY, ItemType.TRACK, id, url)
        assertNull(link("a\n$id"))
        assertLink("$id\nhttps://www.deezer.com/track/1", MusicService.DEEZER, ItemType.TRACK, "1", "https://www.deezer.com/track/1")
        assertLink("https://open.spotify.com/?uri=$id", MusicService.SPOTIFY, ItemType.TRACK, id, url)
    }

    @Test
    fun theFirstLinkOfALineIsTheOneHoweverItsWritten() {
        val id = "4cOdK2wGLETKBW3PvgPWqT"
        val url = "https://open.spotify.com/track/$id"
        val deezer = "https://www.deezer.com/track/1"
        for (own in listOf("spotify:track:$id", "open.spotify.com/track/$id", "(Spotify:track:$id),", "'spotify:track:$id'", "「spotify:track:$id」", "\"[open.spotify.com/track/$id]\".")) {
            for (text in listOf("$own $deezer", "Hear $own or $deezer", "https://example.com/a $own $deezer", "https://example.com/a or $own", "Hear $own now", "$own, $own")) {
                assertLink(text, MusicService.SPOTIFY, ItemType.TRACK, id, url)
            }
            assertLink("$deezer $own", MusicService.DEEZER, ItemType.TRACK, "1", deezer)
        }
        // A word as long as an ID is still a word.
        assertNull(link("Hear $id now"))
        // What's written after an address without its scheme is no part of it.
        val song = "https://soundcloud.com/band/song"
        for (text in listOf("soundcloud.com/band/song", " soundcloud.com/band/song ", "soundcloud.com/band/song meet at gate seven", "soundcloud.com/band/song\u00a0or spotify:track:$id")) {
            assertLink(text, MusicService.SOUNDCLOUD, ItemType.TRACK, "band/song", song)
        }
        // Any host a link of music's can be on.
        for (own in listOf("itunes.apple.com/album/id1499385848", "itunes.apple.com/us/album/hits/id1499385848", "yewtu.be/watch?v=dQw4w9WgXcQ")) {
            assertNotNull(own, link("https://$own"))
            for (text in listOf(own, "$own $deezer")) assertEquals(text, link("https://$own"), link(text))
        }
        assertLink("itunes.apple.com/search?term=a $deezer", MusicService.DEEZER, ItemType.TRACK, "1", deezer)
        assertLink("deezer.com/track/3135556 deezer.com/track/1", MusicService.DEEZER, ItemType.TRACK, "3135556", "https://www.deezer.com/track/3135556")
    }

    @Test
    fun aLinkBeforeWhatNowPlayingSharesIsTheFirst() {
        val id = "4cOdK2wGLETKBW3PvgPWqT"
        for (before in listOf("https://open.spotify.com/track/$id", "Hear spotify:track:$id", "https://example.com/a\nopen.spotify.com/track/$id")) {
            assertLink("$before\n${nowPlaying("Moon by Luna")}", MusicService.SPOTIFY, ItemType.TRACK, id, "https://open.spotify.com/track/$id")
        }
        assertEquals(MusicMetadata("Moon", "Luna"), recognized("https://example.com/a\n${nowPlaying("Moon by Luna")}"))
    }

    @Test
    fun aLinkIsShownAsTheOneThatsLookedUp() {
        for ((text, shown) in listOf(
            "https://example.com/a https://www.deezer.com/en/track/1?utm=x" to "https://www.deezer.com/track/1",
            "https://example.com/a http://spotify.link/abc" to "https://spotify.link/abc",
            "https://example.com/a https://www.shazam.com/track/20066955/kiss-the-rain" to "https://www.shazam.com/track/20066955",
            "https://example.com/a\n${nowPlaying("Moon by Luna")}" to "Moon by Luna"
        )) {
            assertEquals(text, shown, MusicLinks.parse(text)?.text)
        }
    }

    @Test
    fun youtubeAndYouTubeMusicPlaylistsAndWhereEachOpensAsItself() {
        val list = "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"
        assertLink("https://www.youtube.com/playlist?list=$list", MusicService.YOUTUBE, ItemType.PLAYLIST, list, "https://www.youtube.com/playlist?list=$list")
        assertLink("https://music.youtube.com/playlist?list=$list&si=x", MusicService.YOUTUBE_MUSIC, ItemType.PLAYLIST, list, "https://music.youtube.com/playlist?list=$list")
        assertNull(link("https://www.youtube.com/playlist?list=short"))
        assertNull(link("https://www.youtube.com/playlist"))
        // YouTube Music's album and artist pages, but not YouTube's channels or other pages.
        assertLink("https://music.youtube.com/browse/MPREb_yB069tmn6yf?si=x", MusicService.YOUTUBE_MUSIC, ItemType.ALBUM, "MPREb_yB069tmn6yf", "https://music.youtube.com/browse/MPREb_yB069tmn6yf")
        assertLink("https://music.youtube.com/channel/UCT77P4HLpV7B2sbmuxa_djQ", MusicService.YOUTUBE_MUSIC, ItemType.ARTIST, "UCT77P4HLpV7B2sbmuxa_djQ", "https://music.youtube.com/channel/UCT77P4HLpV7B2sbmuxa_djQ")
        assertNull(link("https://music.youtube.com/browse/FEmusic_home"))
        assertNull(link("https://www.youtube.com/channel/UCT77P4HLpV7B2sbmuxa_djQ"))

        val playlist = checkNotNull(link("https://www.youtube.com/playlist?list=$list")) { "Expected link(\"https://www.youtube.com/playlist?list=\$list\") to be non-null" }
        assertEquals("https://music.youtube.com/playlist?list=$list", playlist.youtubePlaylistOn(MusicService.YOUTUBE_MUSIC))
        assertEquals("https://www.youtube.com/playlist?list=$list", playlist.youtubePlaylistOn(MusicService.YOUTUBE))
        assertNull(playlist.youtubePlaylistOn(MusicService.SPOTIFY))
        assertNull(playlist.youtubePlaylistOn(null))
        assertNull(checkNotNull(link("https://www.youtube.com/watch?v=4NRXx6U8ABQ")) { "Expected link(\"https://www.youtube.com/watch?v=4NRXx6U8ABQ\") to be non-null" }.youtubePlaylistOn(MusicService.YOUTUBE_MUSIC))
        assertNull(checkNotNull(link("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")) { "Expected link(\"https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M\") to be non-null" }.youtubePlaylistOn(MusicService.YOUTUBE_MUSIC))
    }

    @Test
    fun youtubeAndYouTubeMusicVideosAndWhereEachOpensAsItself() {
        val video = "4NRXx6U8ABQ"
        assertLink("https://www.youtube.com/watch?v=$video", MusicService.YOUTUBE, ItemType.TRACK, video, "https://www.youtube.com/watch?v=$video")
        assertLink("https://music.youtube.com/watch?v=$video&si=x", MusicService.YOUTUBE_MUSIC, ItemType.TRACK, video, "https://music.youtube.com/watch?v=$video")

        // The same video plays in both apps, so one opens as itself in the other.
        val fromMusic = checkNotNull(link("https://music.youtube.com/watch?v=$video")) { "Expected link(\"https://music.youtube.com/watch?v=\$video\") to be non-null" }
        assertEquals("https://www.youtube.com/watch?v=$video", fromMusic.youtubeVideoOn(MusicService.YOUTUBE))
        assertEquals("https://music.youtube.com/watch?v=$video", fromMusic.youtubeVideoOn(MusicService.YOUTUBE_MUSIC))
        assertNull(fromMusic.youtubeVideoOn(MusicService.SPOTIFY))
        assertNull(fromMusic.youtubeVideoOn(null))
        // Anything but a video stays where it is, including a playlist both apps share.
        val list = checkNotNull(link("https://music.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI")) { "Expected link(\"https://music.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI\") to be non-null" }
        assertNull(list.youtubeVideoOn(MusicService.YOUTUBE))
        assertNull(checkNotNull(link("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC")) { "Expected link(\"https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC\") to be non-null" }.youtubeVideoOn(MusicService.YOUTUBE))
    }

    @Test
    fun prestoAlbumsAsItsAppSharesThemAndItsShopLinksThem() {
        val album = "https://streaming.prestomusic.com/album/8269533"
        assertLink(album, MusicService.PRESTO_MUSIC, ItemType.ALBUM, "8269533", album)
        assertLink("Presto Music Streaming $album", MusicService.PRESTO_MUSIC, ItemType.ALBUM, "8269533", album)
        assertLink("https://www.prestomusic.com/jazz/products/8269533--kind-of-blue", MusicService.PRESTO_MUSIC, ItemType.ALBUM, "8269533", album)
        assertLink("https://prestomusic.com/classical/products/8269533", MusicService.PRESTO_MUSIC, ItemType.ALBUM, "8269533", album)
        assertLink("streaming.prestomusic.com/album/8269533", MusicService.PRESTO_MUSIC, ItemType.ALBUM, "8269533", album)
        // The shop's old name, and whatever the shop puts before a product.
        assertLink("https://www.prestoclassical.co.uk/classical/products/8269533", MusicService.PRESTO_MUSIC, ItemType.ALBUM, "8269533", album)
        assertLink("https://secure.prestoclassical.co.uk/classical/products/8269533", MusicService.PRESTO_MUSIC, ItemType.ALBUM, "8269533", album)
        assertLink("https://www.prestomusic.com/aff/123/jazz/products/8269533--kind-of-blue", MusicService.PRESTO_MUSIC, ItemType.ALBUM, "8269533", album)
        assertNull(link("https://www.prestomusic.com/products/8269533"))
        assertNull(link("https://www.prestomusic.com/jazz/products/8269533/reviews"))
        // A work, an artist, a search, a code that's no number, or another host of theirs.
        assertNull(link("https://streaming.prestomusic.com/work/176093"))
        assertNull(link("https://streaming.prestomusic.com/artist/5276/albums"))
        assertNull(link("https://streaming.prestomusic.com/explore/results/albums?search=So%20What"))
        assertNull(link("https://streaming.prestomusic.com/album/kind-of-blue"))
        assertNull(link("https://www.prestomusic.com/jazz/products/"))
        assertNull(link("https://embed.prestomusic.com/album/8269533/track/1"))
        assertEquals(MusicService.PRESTO_MUSIC, MusicLinks.serviceFor("https://streaming.prestomusic.com/work/176093"))
    }

    @Test
    fun audiomackSongsAlbumsAndPlaylists() {
        assertLink("https://audiomack.com/burna-boy/song/last-last", MusicService.AUDIOMACK, ItemType.TRACK, "burna-boy/last-last", "https://audiomack.com/burna-boy/song/last-last")
        assertLink("https://www.audiomack.com/burna-boy/album/love-damini", MusicService.AUDIOMACK, ItemType.ALBUM, "burna-boy/love-damini", "https://audiomack.com/burna-boy/album/love-damini")
        assertLink("https://audiomack.com/someone/playlist/mix", MusicService.AUDIOMACK, ItemType.PLAYLIST, "someone/mix", "https://audiomack.com/someone/playlist/mix")
        assertNull(link("https://audiomack.com/burna-boy"))
        assertNull(link("https://audiomack.com/burna-boy/podcast/episode"))
        assertEquals(MusicService.AUDIOMACK, MusicLinks.serviceFor("https://audiomack.com/burna-boy"))
    }

    @Test
    fun aSharedSongWithOnlyBlankInPlaceOfItsTitleIsNoSong() {
        assertNull(MusicLinks.parse(nowPlaying("„ “ von Band")))
    }

    @Test
    fun googleSearchesAreSongsOnlyWithBothAnIdAndATitle() {
        listOf(
            "https://www.google.com/search?q=Iris&kgmid=",
            "https://www.google.com/search?q=Iris&kgmid=%20",
            "https://www.google.com/search?q=&kgmid=/g/1",
            "https://www.google.com/search?q=%20%20&kgmid=/g/1",
            "https://www.google.com/search?kgmid=/g/1"
        ).forEach { assertNull(it, MusicLinks.parse(it)) }
    }

    @Test
    fun textThatIsNoAddressIsNoLinkAndNoService() {
        assertNull(MusicLinks.serviceFor("just words"))
        assertNull(MusicLinks.linkFor("just words"))
        assertNull(MusicLinks.extractFirstUrl("just words"))
        assertEquals(MusicService.SPOTIFY, MusicLinks.serviceFor("  https://open.spotify.com/anything  "))
        assertEquals("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT", MusicLinks.extractFirstUrl("hear (https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT)."))
    }

    @Test
    fun pagesOfYouTubeMusicAndAppleMusicWithPartsMissingAreNoLink() {
        listOf(
            "https://music.youtube.com/channel/abc",
            "https://music.youtube.com/browse/abc",
            "https://music.youtube.com/channel",
            "https://music.apple.com/",
            "https://music.apple.com/us/album",
            "https://www.shazam.com/track",
            "https://www.shazam.com/track/abc/some-name",
            "https://www.shazam.com/charts/top"
        ).forEach { assertNull(it, link(it)) }
        // No region in it: the United States'.
        assertEquals("us", link("https://music.apple.com/album/slug/1499385848")?.region)
    }
}
