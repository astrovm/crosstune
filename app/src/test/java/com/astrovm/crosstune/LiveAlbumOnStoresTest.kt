package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Links whose album alone says their song is a live take, "Song" on "Hits (Live)". A store may have the studio song too, by
 * the same name: only a song that says it's live, by its name or its album, is the link's.
 */
@RunWith(RobolectricTestRunner::class)
class LiveAlbumOnStoresTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeSpotify()
    private val live = MusicMetadata("Song", "Band", album = "Hits (Live)")
    private val studio = MusicMetadata("Song", "Band", album = "Hits")

    /** The number of a song in a store, its name, its album, blank or null when the store doesn't say, and its length where stores say it. */
    private data class Kept(val id: Int, val name: String = "Song", val album: String? = "", val seconds: Int = 0, val artist: String = "Band", val plays: Int = 0, val version: String? = null) {
        val albumJson = album?.let { "\"$it\"" }
        val deezerVersion = version?.let { """"title_short":"${name.removeSuffix(" $it")}","title_version":"$it",""" }.orEmpty()
    }

    private val stores = listOf(
        MusicService.APPLE_MUSIC, MusicService.DEEZER, MusicService.TIDAL, MusicService.SPOTIFY, MusicService.SOUNDCLOUD,
        MusicService.AUDIOMACK, MusicService.QOBUZ, MusicService.BANDCAMP
    )

    private fun answer(request: Request, songs: List<Kept>): String {
        fun each(said: (Kept) -> String) = songs.joinToString(",", transform = said)
        return when (request.url.host) {
            "itunes.apple.com" -> """{"results":[${each {
                """{"trackName":"${it.name}","artistName":"Band","collectionName":${it.albumJson},"trackTimeMillis":${it.seconds * 1000},"trackViewUrl":"https://music.apple.com/us/song/${it.id}"}"""
            }}]}"""
            "api.deezer.com" -> """{"data":[${each {
                """{${it.deezerVersion}"title":"${it.name}","artist":{"name":"${it.artist}"},"album":{"title":${it.albumJson}},"duration":${it.seconds},"isrc":"X${it.id}","link":"https://www.deezer.com/track/${it.id}"}"""
            }}]}"""
            "api.tidal.com" -> songs.filter { "X${it.id}" == request.url.queryParameter("isrc") }.joinToString(",", """{"items":[""", "]}") {
                """{"id":${it.id},"title":"${it.name}","artists":[{"name":"Band"}],"album":{"title":"Best"},"isrc":"x${it.id}","duration":${it.seconds},"popularity":${it.plays}}"""
            }
            "labs.api.listenbrainz.org" -> """[{"spotify_track_ids":[${each { "\"${it.id}\"" }}]}]"""
            "open.spotify.com" -> songs.single { it.id.toString() == request.url.pathSegments.last() }.let {
                val album = if (it.album.isNullOrEmpty()) "" else "${it.album} · "
                """<meta property="og:title" content="${it.name}"/><meta property="og:description" content="Band · ${album}Song · 2020"/><meta name="music:duration" content="${it.seconds}"/>"""
            }
            "soundcloud.com" -> """<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script>"""
            "a-v2.sndcdn.com" -> """client_id:"${"k".repeat(32)}${'"'}"""
            "api-v2.soundcloud.com" -> """{"collection":[${each {
                """{"title":"${it.name}","user":{"username":"Band"},"publisher_metadata":{"album_title":${it.albumJson}},"duration":${it.seconds * 1000},"permalink_url":"https://soundcloud.com/band/${it.id}"}"""
            }}]}"""
            "api.audiomack.com" -> """{"results":[${each {
                """{"title":"${it.name}","artist":"Band","album":${it.albumJson},"url_slug":"${it.id}","uploader":{"name":"Band","url_slug":"band"}}"""
            }}]}"""
            "www.qobuz.com" -> songs.joinToString("", "<ul>", "</ul>") {
                """<li><div class="ListItem"><a class="ListItem__title" title="${it.name}">${it.name}</a>
                    <p class="ListItem__artists">Band • ${it.album.orEmpty()}</p><button data-url="track&#x2F;${it.id}"></button></div></li>"""
            }
            "bandcamp.com" -> """{"auto":{"results":[${each {
                """{"name":"${it.name}","band_name":"Band","album_name":${it.albumJson},"item_url_root":"https://band.bandcamp.com","item_url_path":"https://band.bandcamp.com/track/${it.id}"}"""
            }}]}}"""
            "music.youtube.com" -> if ("EgWKAQIQ" in FakeSpotify.bodyOf(request)) "{}" else """{"contents":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[${each {
                val columns = listOf(it.name, "Band • ${it.album} • ${it.seconds / 60}:${"%02d".format(it.seconds % 60)}").joinToString(",") { text ->
                    """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$text"}]}}}"""
                }
                """{"musicResponsiveListItemRenderer":{"flexColumns":[$columns],"playlistItemData":{"videoId":"${it.id}"}}}"""
            }}]}}]}}}"""
            else -> error("Not asked: ${request.url}")
        }
    }

    private fun matcher(vararg songs: Kept, cache: LookupCache? = null): ExactMatcher {
        fake.handler = { request -> FakeSpotify.html(request, answer(request, songs.toList())) }
        return ExactMatcher(fake.client(), "US", Dispatchers.Unconfined, cache)
    }

    private data class On(val title: String, val album: String?)

    /** A song [name]d so on an [album], which [isIt] a link titled [title]'s, or isn't. */
    private data class Named(val title: String, val name: String, val album: String, val isIt: Boolean)

    private data class Titled(val title: String, val own: String?, val name: String, val album: String, val opens: Int?)

    /** The number of the song each store opens. */
    private fun opened(song: MusicMetadata, vararg songs: Kept): Map<MusicService, Int?> = runBlocking {
        val matcher = matcher(*songs)
        stores.associateWith { matcher.find(it, song)?.substringAfterLast('/')?.toInt() }
    }

    private fun everywhere(id: Int?) = stores.associateWith { id }

    @Test
    fun theSongOnALiveAlbumOpensOverTheStudioOneOfTheSameName() {
        assertEquals(everywhere(2), opened(live, Kept(1, album = "Hits"), Kept(2, album = "Hits (Live)")))
        assertEquals(everywhere(2), opened(live, Kept(1, album = "Hits"), Kept(2, album = "Live at the Hall")))
        assertEquals(everywhere(1), opened(studio, Kept(1, album = "Hits"), Kept(2, album = "Hits (Live)")))
    }

    /** Deezer names the album of a concert as the studio one's: only the link's own length tells they're the same. */
    @Test
    fun aSongOnItsLiveAlbumIsKnownByItsLengthWhereOnlyOneSaysTheAlbumIsLive() {
        fun opened(link: MusicMetadata, vararg songs: Kept) = runBlocking { matcher(*songs).find(MusicService.DEEZER, link)?.substringAfterLast('/')?.toInt() }
        val concert = live.copy(lengthMs = 240_000)
        assertEquals(1, opened(concert, Kept(1, album = "Hits", seconds = 240)))
        assertNull(opened(concert, Kept(1, album = "Hits", seconds = 243)))
        assertNull(opened(concert, Kept(1, album = "Best", seconds = 240)))
        assertNull(opened(concert, Kept(1, album = "Hits (Instrumental)", seconds = 240)))
        assertNull(opened(concert, Kept(1, album = "Hits (Studio)", seconds = 240)))
        // The store may be the one to say so, and any album may do for a link that says none.
        val plain = studio.copy(lengthMs = 240_000)
        assertEquals(1, opened(plain, Kept(1, album = "Hits (Live)", seconds = 240)))
        assertNull(opened(plain, Kept(1, album = "Hits (Live)", seconds = 260)))
        // With no album said there's no telling: the only one of that name opens.
        assertEquals(1, opened(plain, Kept(1, album = null, seconds = 260)))
        assertEquals(1, opened(plain, Kept(1, album = null, seconds = 245)))
        assertEquals(1, opened(concert, Kept(1, album = null, seconds = 240)))
        assertEquals(1, opened(plain.copy(album = null), Kept(1, album = "Best", seconds = 245)))
    }

    /** Opus' hit was recorded at a concert, and Apple doesn't say so. Its name has the word itself. */
    @Test
    fun aNameWithTheWordLiveCanLeaveOutThatItIsLive() {
        val hit = "Live Is Life (Digitally Remastered) [Single Version]"
        val marked = "Live Is Life (Digitally Remastered) [Live] (Single Version)"
        fun opened(title: String, seconds: Long, vararg songs: Kept) = runBlocking {
            val link = MusicMetadata(title, "Band", lengthMs = (seconds * 1000).takeIf { it > 0 })
            listOf(MusicService.APPLE_MUSIC, MusicService.DEEZER).map { matcher(*songs).find(it, link)?.substringAfterLast('/')?.toInt() }.distinct().single()
        }
        val concert = Kept(1, "Live Is Life (Live)", "The Last Note (Live)", 465)
        for ((title, seconds) in listOf("Live Is Life (Live)" to 247L, "Live Is Life (Live)" to 255L, marked to 249L)) {
            assertEquals("$title $seconds", 2, opened(title, seconds, Kept(2, hit, "Live Is Life", 249)))
        }
        // One that says it's live comes before it, and it before another concert's.
        val link = "Live Is Life (Live)"
        assertEquals(2, opened(link, 247, concert, Kept(2, hit, "Live Is Life", 249)))
        for (length in listOf(249, 255)) {
            assertEquals("$length", 3, opened(link, 247, Kept(2, hit, "Live Is Life", 247), concert, Kept(3, link, "Best", length)))
        }
        // Another length is the studio's, and no length says nothing.
        assertEquals(2, opened(link, 247, Kept(2, "Live Is Life", "Best", 255)))
        assertNull(opened(link, 247, Kept(2, "Live Is Life", "Best", 256)))
        assertNull(opened(link, 0, Kept(2, hit, "Live Is Life", 249)))
        // It has to be the link that is live, by a name with the word, and the same song in all else.
        assertNull(opened("Song (Live)", 249, Kept(2, "Song", "Best", 249)))
        assertNull(opened("Song (Live)", 249, Kept(2, "Live Song", "Best", 249)))
        assertNull(opened(link, 249, Kept(2, "Live Is Life (Rock Version)", "Best", 249)))
        assertNull(opened(link, 249, Kept(2, "Life Is Life", "Best", 249)))
        // Its album can say it's another, or not be known.
        assertNull(opened(link, 249, Kept(2, hit, "Karaoke Hits", 249)))
        assertEquals(2, opened(link, 249, Kept(2, hit, null, 249)))
    }

    /** Another concert's song goes by the same name, and can be found first, last about as long and be played more. */
    @Test
    fun theSongOfTheLinksConcertOpensOverAnotherConcerts() {
        fun on(album: String, title: String = "Song") = MusicMetadata(title, "Band", album = album, lengthMs = 240_000)
        val untold = setOf(MusicService.AUDIOMACK, MusicService.QOBUZ, MusicService.BANDCAMP)
        val paris = Kept(1, "Song (Live)", "Live at Paris", 247, plays = 90)
        val wembley = Kept(2, album = "Live at Wembley", seconds = 240, plays = 10)
        val named = wembley.copy(name = "Song (Live)", album = "Live At Wembley (Remastered)")
        assertEquals(everywhere(2), opened(on("Live at Wembley"), paris, wembley))
        assertEquals(everywhere(2), opened(on("Live at Wembley"), paris, named))
        assertEquals(everywhere(2), opened(on("Live at Wembley", "Song (Live)"), paris, named))
        assertEquals(everywhere(2), opened(on("Live at Wembley").copy(lengthMs = null), paris, wembley))
        assertEquals(everywhere(2), opened(on("Hits (Acoustic)"), Kept(1, "Song (Acoustic)", "Best", 247, plays = 90), Kept(2, album = "Hits (Acoustic)", seconds = 240)))
        // With none on the link's album, the one as long as the link, where a store says how long it is, and else the first.
        assertEquals(stores.associateWith { if (it in untold) 1 else 2 }, opened(on("Live at Rome"), paris, named))
        assertEquals(everywhere(1), opened(on("Live at Rome"), paris, named.copy(seconds = 247)))
        // Concerts can go by one album's name, each by its own note, which an edition doesn't change.
        val hits = "Hits (Live at Wembley)"
        val deluxe = "$hits [Deluxe Edition]"
        val other = Kept(1, album = "Hits (Live at Paris)", seconds = 240, plays = 90)
        for ((link, its) in listOf(hits to hits, hits to deluxe, deluxe to hits, "Hits (Live)" to "Hits (Live)")) {
            assertEquals("$link: $its", everywhere(2), opened(on(link), other, Kept(2, album = its, seconds = 240, plays = 10)))
        }
        assertEquals(everywhere(1), opened(on("Hits (Live)"), other, Kept(2, album = "Hits (Live at Rome)", seconds = 240, plays = 10)))
        assertEquals(everywhere(2), opened(on("Hits (Live)"), paris, Kept(2, album = "Hits (Live at Rome)", seconds = 240, plays = 10)))
        // A studio song is on many albums, and any of them has it.
        assertEquals(everywhere(1), opened(on("Hits"), Kept(1, album = "Best", seconds = 240, plays = 90), Kept(2, album = "Hits", seconds = 240)))
        // One of another length on that album is another take of the concert's, where a store says how long it is.
        assertEquals(stores.associateWith { if (it in untold) 2 else 1 }, opened(on("Live at Wembley"), paris, wembley.copy(seconds = 400)))
    }

    @Test
    fun aSongThatSaysItsLiveByItsNameIsTheLinksWhateverItsAlbum() {
        assertEquals(everywhere(2), opened(live, Kept(1, album = "Hits"), Kept(2, "Song (Live)", "Best")))
        assertEquals(everywhere(2), opened(live, Kept(1, album = "Hits"), Kept(2, "Song (Live)")))
        // It's no studio link's.
        assertEquals(everywhere(null), opened(studio, Kept(2, "Song (Live)", "Best")))
    }

    /** With the studio song gone from a store, its live album's of the same name isn't the link's. */
    @Test
    fun theLiveAlbumsSongAloneIsNotFoundForAStudioLink() {
        for (album in listOf("Hits (Live)", "Hits (アンプラグド)", "Hits (Unplugged)", "Live at the Hall")) {
            assertEquals(album, everywhere(null), opened(studio, Kept(1, album = album)))
            // Not knowing the link's album, it may be the very one.
            assertEquals(album, everywhere(1), opened(studio.copy(album = null), Kept(1, album = album)))
            assertEquals(album, everywhere(1), opened(studio.copy(album = " "), Kept(1, album = album)))
        }
        // But no album with no singer on it: its songs last as long as the ones they're of, so nothing else would tell.
        for (album in listOf("Hits (Instrumental)", "Karaoke Hits", "Hits (Acapellas)")) {
            for (own in listOf("Hits", null, " ")) {
                assertEquals("$own: $album", everywhere(null), opened(studio.copy(album = own), Kept(1, album = album)))
                assertEquals("$own: $album", everywhere(2), opened(studio.copy(album = own), Kept(1, album = album), Kept(2, album = "Best")))
            }
        }
        // Remixes come with their original, and covers are the artist's own.
        for (album in listOf("Song (Remixes)", "Hits (Covers)", "Hits - Covers")) assertEquals(album, everywhere(1), opened(studio, Kept(1, album = album)))
        // "Live" in the song's own name says no take, and "piano" there may be all the album's tag is about.
        assertEquals(everywhere(null), opened(studio.copy(title = "Live Forever"), Kept(1, "Live Forever", "Hits (Live)")))
        assertEquals(everywhere(1), opened(studio.copy(title = "Piano Man"), Kept(1, "Piano Man", "Hits (Piano)")))
    }

    /** A link that says it's live finds the song of an album that says it another way. */
    @Test
    fun aLiveLinkOpensTheSongOfAnUnpluggedAlbum() {
        val link = MusicMetadata("Song (Live)", "Band", album = "Best")
        for (album in listOf("Hits (Live)", "Hits (Unplugged)", "Hits (アンプラグド)")) {
            // TIDAL is asked by the recording's code, and its album isn't read.
            assertEquals(album, everywhere(1) + (MusicService.TIDAL to null), opened(link, Kept(1, album = album)))
            assertEquals(album, everywhere(null), opened(link, Kept(1, "Other", album)))
        }
        assertEquals(everywhere(null), opened(link, Kept(1, album = "Hits (Unplugged Remix)")))
    }

    /** A take in the song's own name excuses an album of remixes or covers it's on, and no album of a third take. */
    @Test
    fun aTakesSongIsNotFoundOnAnAlbumOfAnother() {
        val acoustic = studio.copy(album = "Hits (Acoustic)")
        fun onDeezer(link: MusicMetadata, name: String, album: String) = opened(link, Kept(1, name, album))[MusicService.DEEZER]
        for (album in listOf("Hits (Instrumental)", "Hits (Karaoke)", "Karaoke Hits")) assertNull(album, onDeezer(acoustic, "Song (Acoustic)", album))
        for (album in listOf("Song (Remix)", "Hits (Covers)", "Hits")) assertEquals(album, 1, onDeezer(acoustic, "Song (Acoustic)", album))
    }

    /** An album says its songs have no singer, as the link or the song's own name has to: a link that says it's live doesn't. */
    @Test
    fun anAlbumWithNoSingerIsOnlyForALinkThatSaysSo() {
        fun onDeezer(title: String, own: String?, name: String, album: String) =
            opened(studio.copy(title = title, album = own), Kept(1, name, album))[MusicService.DEEZER]
        for ((title, own, name, album, opens) in listOf(
            Titled("Song (Instrumental)", null, "Song", "Hits (Instrumental)", 1),
            Titled("Song (Instrumental)", null, "Song (Instrumental)", "Hits (Instrumental)", 1),
            Titled("Song (Off Vocal)", null, "Song (Off Vocal)", "Hits (Instrumental)", 1),
            Titled("Song (Live)", null, "Song (Live)", "Hits (Instrumental)", null),
            Titled("Song (Live)", "Best", "Song (Live)", "Karaoke Hits", null),
            Titled("Song (Live)", "Hits (Instrumental)", "Song (Live)", "Hits (Instrumental)", 1),
            Titled("Karaoke Queen", null, "Karaoke Queen", "Karaoke Hits", 1)
        )) assertEquals("$title on $own: $name on $album", opens, onDeezer(title, own, name, album))
    }

    /** Live songs an edition adds say so themselves, so the album's own are the studio's. */
    @Test
    fun aStudioSongOfAnEditionWithLiveOnesOpens() {
        val edition = "Hits (Live EP Bonus Edition)"
        assertEquals(everywhere(1), opened(studio.copy(album = edition), Kept(1, album = "Hits"), Kept(2, "Song (Live)", "Best")))
        assertEquals(everywhere(1), opened(studio, Kept(1, album = edition)))
        assertEquals(everywhere(null), opened(studio.copy(album = edition), Kept(1, album = "Hits (Live)")))
        val others = listOf("Hits (Live Sessions Bonus Disc)", "Hits (Live at Wembley Bonus Tracks)", "Hits (ライブ・ボーナストラック)", "Hits (Bonus Disc: MTV Unplugged)")
        for (other in others) {
            assertEquals(other, everywhere(1), opened(studio.copy(album = other), Kept(1, album = "Hits"), Kept(2, album = "Hits (Live)")))
            assertEquals(other, everywhere(1), opened(studio, Kept(1, album = other)))
        }
        // What's added to a concert's album is no arrangement of its songs.
        assertNull(opened(studio.copy(album = "Hits (Live) (Acoustic Bonus Tracks)"), Kept(1, "Song (Acoustic)", "Best"))[MusicService.DEEZER])
    }

    /** "Karaoke Hits" says so in its name, unless the artist named the link's album so. */
    @Test
    fun anAlbumOfKaraokeIsNotTheStudios() {
        fun onDeezer(link: String, album: String) = opened(studio.copy(album = link), Kept(1, album = album))[MusicService.DEEZER]
        assertNull(onDeezer("Hits", "Karaoke Hits"))
        assertEquals(1, onDeezer("Karaoke Queen", "Karaoke Queen (Deluxe)"))
    }

    /** An album is live by its name too, whatever take a tag after it says. */
    @Test
    fun aConcertsInstrumentalsAreNotTheStudios() {
        val sung = "Hits (Instrumental)"
        for (concert in listOf("Live at Wembley (Instrumental)", "Hits (Live) (Instrumental)")) {
            fun onDeezer(link: String, album: String) = opened(studio.copy(album = link), Kept(1, album = album))[MusicService.DEEZER]
            assertNull(concert, onDeezer(sung, concert))
            assertNull(concert, onDeezer(concert, sung))
            assertEquals(concert, 1, onDeezer(concert, concert))
        }
    }

    /** A live album says what its song's name leaves out, and not that another recording is the live one. */
    @Test
    fun aLiveAlbumsInstrumentalIsNotTheLiveSong() {
        val link = MusicMetadata("Song (Live)", "Band")
        for (note in listOf("(Instrumental)", "(Karaoke Version)", "(Remix)", "(Demo)", "(Cover)", "(Acoustic)")) {
            val other = Kept(1, "Song $note", "Live at Wembley")
            assertEquals(note, everywhere(null), opened(link, other))
            assertEquals(note, everywhere(2), opened(link, other, Kept(2, "Song (Live)", "Best")))
        }
        assertEquals(everywhere(1), opened(link, Kept(1, "Song (Live at Wembley)", "Live at Wembley")))
        for (name in listOf("Song", "Song (feat. Guest)", "Song (En Vivo)", "Song (Unplugged)")) {
            // TIDAL is asked by the recording's code, and its album isn't read.
            val onTidal = 1.takeIf { name in listOf("Song (En Vivo)", "Song (Unplugged)") }
            assertEquals(name, everywhere(1) + (MusicService.TIDAL to onTidal), opened(link, Kept(1, name, "Live at Wembley")))
        }
        for ((title, name, album, isIt) in listOf(
            Named("Song (Demo)", "Song", "Hits (Demo)", true),
            Named("Song (Demo)", "Song (Instrumental)", "Hits (Demo)", false),
            Named("Song (Demo)", "Song (Live)", "Hits (Demo)", false),
            Named("Song (Unplugged)", "Song", "MTV Unplugged", true),
            Named("Song (Unplugged)", "Song (Live)", "MTV Unplugged", true),
            Named("Song (Unplugged)", "Song (Karaoke)", "MTV Unplugged", false),
        )) {
            val found = opened(MusicMetadata(title, "Band"), Kept(1, name, album))[MusicService.DEEZER]
            assertEquals("$title: $name", if (isIt) 1 else null, found)
        }
    }

    /** A name that says one take more than the link's is another recording's: the instrumental of a remix isn't the remix. */
    @Test
    fun aVersionsInstrumentalIsNotTheVersion() {
        val version = MusicMetadata("Song (Da Capo Version)", "Band")
        val instrumental = Kept(1, "Song (Da Capo Version Instrumental)")
        assertEquals(everywhere(2), opened(version, instrumental, Kept(2, "Song (Da Capo Version)")))
        assertEquals(everywhere(null), opened(version, instrumental))
        for ((title, name, isIt) in listOf(
            Triple("Song (Diplo Remix)", "Song [Diplo Remix]", true),
            Triple("Song (Diplo Remix)", "Song (Diplo Remix) [Instrumental]", false),
            Triple("Song (Da Capo Version)", "Song (Da Capo Version) [Live]", false),
            Triple("Song - Twin Ver.", "Song (Twin Version)", true),
            Triple("Song - Twin Ver.", "Song (Twin Version) [Karaoke]", false),
            Triple("Song (Unplugged)", "Song (Unplugged) [Live]", true),
            Triple("Song (Unplugged)", "Song (Unplugged) [Instrumental]", false),
            Triple("Song (Live)", "Song (Live) [Acoustic]", false),
            // A song's short edit is the song.
            Triple("Song", "Song (Short Version)", true),
            // Signs before an edition tell albums apart, and no songs.
            Triple("Deluxe", "÷ (Deluxe)", true),
        )) assertEquals("$title: $name", if (isIt) 1 else null, opened(MusicMetadata(title, "Band"), Kept(1, name))[MusicService.DEEZER])
    }

    /** Acoustic at a concert is live, and a studio session isn't. Unplugged, it's either. */
    @Test
    fun aStudiosAcousticSessionIsNoConcert() {
        fun onDeezer(link: String, album: String) = opened(studio.copy(album = link), Kept(1, album = album))[MusicService.DEEZER]
        assertNull(onDeezer("Hits (Live at Wembley) (Acoustic)", "Sessions (Acoustic)"))
        for ((link, album) in listOf(
            "Hits (Live at Wembley) (Acoustic)" to "Hits (Live)",
            "Hits (Live Acoustic)" to "Hits (Live Acoustic)",
            "Hits (Live Acoustic)" to "Hits (Unplugged)",
            "Hits (Unplugged)" to "Hits (Acoustic)",
            "MTV Unplugged" to "Hits (Acoustic)",
            "Hits (Acoustic)" to "Hits (Live) (Acoustic)",
        )) assertEquals("$link: $album", 1, onDeezer(link, album))
        // A concert's note counts only when the link has one too.
        val tokyo = MusicMetadata("Song (Tokyo Version)", "Band", album = "Hits")
        fun theirs(album: String) = opened(tokyo, Kept(1, "Song (Tokyo Version Acústica)", album))[MusicService.DEEZER]
        assertEquals(1, theirs("Hits"))
        assertNull(theirs("Hits (Live)"))
    }

    /** "Studio" in the name of a concert's hall says nothing of a studio album. */
    @Test
    fun anAlbumsTagsAreComparedOneByOne() {
        val link = studio.copy(album = "Hits (Live at Studio 54)")
        fun onDeezer(vararg songs: Kept) = opened(link, *songs)[MusicService.DEEZER]
        assertNull(onDeezer(Kept(1, album = "Hits (Studio)", seconds = 200)))
        assertEquals(1, onDeezer(Kept(1, album = "Hits (Live at Studio 54)", seconds = 200)))
    }

    @Test
    fun theStudioSongAloneIsNotFoundForALiveAlbumsLink() {
        assertEquals(everywhere(null), opened(live, Kept(1, album = "Hits")))
        assertEquals(everywhere(null), opened(live, Kept(1, "Song (Remix)", "Hits (Live)")))
        // In Portuguese and Spanish the album's name says it anywhere.
        for (album in listOf("Hits- Ao Vivo Em Salvador", "En Vivo Desde Madrid", "Hits En Directo 2019")) {
            assertEquals(album, everywhere(2), opened(live.copy(album = album), Kept(1, album = "Hits"), Kept(2, album = album)))
            assertEquals(album, everywhere(null), opened(live.copy(album = album), Kept(1, album = "Hits")))
            assertEquals(album, everywhere(null), opened(studio, Kept(2, album = album)))
        }
        // An album the store doesn't say is no evidence against the song.
        assertEquals(everywhere(1), opened(live, Kept(1)))
        assertEquals(everywhere(1), opened(live, Kept(1, album = null)))
    }

    /** Apple Music adds a live note to an album's name that Deezer, which finds TIDAL's song too, may leave out. */
    @Test
    fun theSongOfTheLinksLiveAlbumOpensWhereDeezerDoesNotSayItsLive() {
        val long = live.copy(lengthMs = 243_500)
        fun onDeezer(link: MusicMetadata, vararg songs: Kept) = opened(link, *songs).filterKeys { it == MusicService.DEEZER || it == MusicService.TIDAL }
        fun both(id: Int?) = mapOf(MusicService.DEEZER to id, MusicService.TIDAL to id)
        val own = Kept(1, album = "Hits", seconds = 243)
        assertEquals(both(1), onDeezer(long, own))
        // A store shows whole seconds: one off is as long.
        assertEquals(both(1), onDeezer(live.copy(lengthMs = 244_000), own))
        assertEquals(both(null), onDeezer(live.copy(lengthMs = 244_001), own))
        assertEquals(both(1), onDeezer(long.copy(album = "Hits (Remastered) [Live]"), own.copy(album = "Hits (Remastered 2018)")))
        // Another length, another album or another take says it's the studio's, and one not as long as the link is no better.
        assertEquals(both(1), onDeezer(long, Kept(2, "Song (Live)", "Best", seconds = 300), own))
        for (other in listOf(own.copy(seconds = 245), own.copy(seconds = 242), own.copy(seconds = 0), own.copy(album = "Best"),
            own.copy(album = "Hits (Acoustic)"), own.copy(album = "Hits (Studio Version)"), own.copy(album = "Hits (Deluxe)"), own.copy(name = "Other"), own.copy(artist = "Other"))) {
            assertEquals("$other", both(null), onDeezer(long, other))
        }
        // An album's note is its own when the link's has it too, wherever it's put.
        val deluxe = long.copy(album = "Hits (Live) [Deluxe]")
        assertEquals(both(1), onDeezer(deluxe, own.copy(album = "Hits (Deluxe) [2018 Remaster]")))
        assertEquals(both(null), onDeezer(deluxe, own.copy(album = "Hits (Studio)")))
        // The name before the note is no note.
        val sessions = long.copy(album = "Studio Sessions (Live)")
        assertEquals(both(null), onDeezer(sessions, own.copy(album = "Studio Sessions (Studio)")))
        assertEquals(both(1), onDeezer(sessions, own.copy(album = "Studio Sessions")))
        // One that says it's live is the link's, when it's as long.
        assertEquals(both(2), onDeezer(long, own, Kept(2, "Song (Live)", "Best", seconds = 245)))
        assertEquals(both(2), onDeezer(long, own, Kept(2, album = "Hits (Live)", seconds = 245)))
        // An instrumental or an acoustic album's song may be as long as the sung one.
        for (album in listOf("Hits (Instrumental)", "Hits (Acoustic)", "Hits (Unplugged)")) {
            assertEquals(album, both(null), onDeezer(long.copy(album = album), own))
        }
    }

    /** A concert's album may be no live one by its name on the link's service, and be one on another. */
    @Test
    fun theSongOfAConcertAlbumOpensWhereAStoreSaysItsLive() = runBlocking {
        val saysLengths = listOf(MusicService.APPLE_MUSIC, MusicService.DEEZER, MusicService.TIDAL, MusicService.SPOTIFY, MusicService.SOUNDCLOUD, MusicService.YOUTUBE_MUSIC)
        val link = studio.copy(album = "Último Concierto", lengthMs = 425_000)
        suspend fun found(store: MusicService, link: MusicMetadata, vararg songs: Kept): Int? =
            matcher(*songs).find(store, link)?.substringAfter('=')?.substringAfterLast('/')?.toInt()
        val own = Kept(2, album = "Ultimo Concierto (En Vivo)", seconds = 425)
        val atTheStudio = Kept(1, album = "Signos", seconds = 366)
        for (store in saysLengths) {
            // Not the studio's, of another length, though its album says nothing that rules it out.
            assertEquals("$store", 2, found(store, link, atTheStudio, own))
            assertEquals("$store", 2, found(store, link, own, atTheStudio))
            assertEquals("$store", 2, found(store, link, own.copy(name = "Song (En Vivo)")))
            // With one as long that says nothing, on whichever album, that's it.
            for (seconds in listOf(422, 425)) assertEquals("$store $seconds", 1, found(store, link, own, atTheStudio.copy(seconds = seconds)))
            // One that's only near as long is, on an album of that name.
            assertEquals("$store", 2, found(store, link, atTheStudio.copy(seconds = 421), own))
            assertEquals("$store", 2, found(store, link, atTheStudio.copy(seconds = 418), own))
            assertEquals("$store", 1, found(store, link, own, atTheStudio.copy(album = "Ultimo Concierto (Remastered)", seconds = 418)))
            // Another concert's isn't it, however long.
            for (seconds in listOf(425, 432)) {
                assertEquals("$store $seconds", 2, found(store, link, Kept(1, album = "Paris (Live)", seconds = seconds), own))
            }
            // As the link's service names an edition, and as this one does.
            val remastered = link.copy(album = "Hell Freezes Over (Remaster 2018)", lengthMs = 203_000)
            assertEquals("$store", 2, found(store, remastered, own.copy(album = "Hell Freezes Over (Remastered) [Live]", seconds = 203)))
            // A second off, it may be another.
            assertEquals("$store", 2, found(store, link.copy(lengthMs = 426_000), own))
            for (length in listOf(426_001L, 423_999L, null)) assertNull("$store $length", found(store, link.copy(lengthMs = length), own))
            for (album in listOf("Otro Concierto (En Vivo)", "Ultimo Concierto (En Vivo) [Instrumental]", "Ultimo Concierto (Acoustic)", "Ultimo Concierto (Karaoke)")) {
                assertNull("$store $album", found(store, link, own.copy(album = album)))
            }
            // The link's album says what no other does.
            assertNull("$store", found(store, link.copy(album = "Último Concierto (Studio Sessions)"), own))
        }
    }

    /** Deezer writes a version after the song's name with nothing between them: "El Rito Remasterizado 2007". */
    @Test
    fun aVersionDeezerJoinsToASongsNameIsRead() = runBlocking {
        val another = Kept(1, "Song (En Vivo)", album = "En Vivo", seconds = 407, version = "(En Vivo)")
        for ((version, album, link, opens) in listOf(
            listOf("Remasterizado 2007", "Ultimo Concierto A", "Último Concierto A (En Vivo)", "2"),
            listOf("Remasterizado 2008", "Hits", "Hits", "2"),
            listOf("Remix", "Hits", "Hits", null),
        )) {
            val own = Kept(2, "Song $version", album = album, seconds = 425, version = version)
            for (songs in listOf(arrayOf(another, own), arrayOf(own, another))) {
                val found = matcher(*songs).find(MusicService.DEEZER, studio.copy(album = link, lengthMs = 425_000))
                assertEquals("$version", opens, found?.substringAfterLast('/'))
            }
        }
    }

    @Test
    fun appleMusicsSongAsLongAsTheLinkOpensFirst() = runBlocking {
        // Credited to all of the link's artist, and to one of two.
        for ((artist, credit) in listOf("Band" to "Band", "Ann/Bea" to "Bea")) {
            val matcher = matcher()
            fake.handler = { request ->
                FakeSpotify.html(request, """{"results":[${listOf(1 to 240_000, 2 to 200_000).joinToString(",") { (id, ms) ->
                    """{"trackName":"Song","artistName":"$credit","collectionName":"Hits","trackTimeMillis":$ms,"trackViewUrl":"https://music.apple.com/us/song/$id"}"""
                }}]}""")
            }
            for ((lengthMs, opened) in listOf(200_000L to "2", 240_000L to "1", null to "1")) {
                val song = studio.copy(artist = artist, lengthMs = lengthMs)
                assertEquals("$song", opened, matcher.find(MusicService.APPLE_MUSIC, song)?.substringAfterLast('/'))
            }
        }
    }

    /** With a song that says it's live, one of the same length that doesn't may be the studio's, even where the live one doesn't open. */
    @Test
    fun aLiveSongThatDoesNotOpenGivesNoWayToOneThatDoesNotSayItsLive() = runBlocking {
        val (own, unmarked) = Kept(1, album = "Hits (Live)", seconds = 243) to Kept(2, album = "Hits", seconds = 243)
        for ((songs, opened) in listOf(listOf(own, unmarked) to null, listOf(unmarked) to 2)) {
            val matcher = matcher()
            fake.handler = { request ->
                val body = answer(request, songs)
                FakeSpotify.html(request, if (request.url.host == "api.tidal.com") answer(request, songs - own) else body.replace("https://www.deezer.com/track/1", ""))
            }
            for (store in listOf(MusicService.DEEZER, MusicService.TIDAL)) {
                assertEquals("$store $songs", opened, matcher.find(store, live.copy(lengthMs = 243_500))?.substringAfterLast('/')?.toInt())
            }
        }
    }

    /** Deezer may say neither that an album is live, nor who's the guest that a link names. */
    @Test
    fun aGuestsSongOpensOnALiveAlbumDeezerDoesNotSayIsLive() {
        val found = Kept(1, album = "Hits", seconds = 240, artist = "Ann")
        for ((title, album, seconds) in listOf(
            Triple("Song (with Bea)", "Hits (Live)", 240), Triple("Song (with Dan)", "Hits (Live)", 240),
            // The studio's may be as long as this.
            Triple("Song (with Bea)", "Hits (Live)", 242), Triple("Song (with Bea)", "Best (Live)", 240)
        )) {
            val link = MusicMetadata(title, "Ann, Bea", album = album, lengthMs = seconds * 1000L)
            val isIt = title == "Song (with Bea)" && album == "Hits (Live)" && seconds == 240
            assertEquals("$link", if (isIt) 1 else null, opened(link, found)[MusicService.DEEZER])
        }
    }

    /** A store can list a song or an album it doesn't open, before one it does. */
    @Test
    fun aRowWithNoLinkHidesNoOther() = runBlocking {
        for (item in listOf(studio.copy(lengthMs = 200_000), MusicMetadata("Hits", "Band", type = ItemType.ALBUM))) {
            for (rows in listOf(listOf("", "2", "3"), listOf("2", ""), listOf("", ""))) {
                fun each(row: (String) -> String) = rows.joinToString(",", transform = row)
                val matcher = matcher()
                fake.handler = { request ->
                    FakeSpotify.html(request, if (request.url.host == "itunes.apple.com") """{"results":[${each { id ->
                        val link = if (id.isEmpty()) "" else "https://music.apple.com/us/song/$id"
                        """{"trackName":"Song","artistName":"Band","collectionName":"Hits","trackTimeMillis":220000,"trackViewUrl":"$link","collectionViewUrl":"$link"}"""
                    }}]}""" else if ("search" in request.url.encodedPath) """{"data":[${each { id ->
                        val link = if (id.isEmpty()) "" else "https://www.deezer.com/track/$id"
                        """{"title":"${item.title}","artist":{"name":"Band"},"album":{"title":"Hits"},"duration":220,"link":"$link"}"""
                    }}]}""" else "{}")
                }
                val opened = rows.firstOrNull { it.isNotEmpty() }
                for (store in listOf(MusicService.APPLE_MUSIC, MusicService.DEEZER)) {
                    assertEquals("$store ${item.type} $rows", opened, matcher.find(store, item)?.substringAfterLast('/'))
                }
            }
        }
    }

    @Test
    fun theSongOfAnAlbumOfTwoTakesIsBoth() {
        val acoustic = Kept(1, album = "Hits (Acoustic)")
        val both = Kept(2, album = "Hits (Acoustic) (Instrumental)")
        val sung = studio.copy(album = acoustic.album)
        val unsung = studio.copy(album = both.album)
        assertEquals(everywhere(2), opened(unsung, acoustic, both))
        assertEquals(everywhere(1), opened(sung, both, acoustic))
        assertEquals(everywhere(null), opened(unsung, acoustic))
        assertEquals(everywhere(null), opened(unsung, Kept(1, album = "Hits (Instrumental)")))
        assertEquals(everywhere(null), opened(sung, both))
        val played = Kept(1, album = "Hits (Instrumental)")
        assertEquals(everywhere(1), opened(studio.copy(album = played.album), both, played))
        assertEquals(everywhere(null), opened(studio.copy(album = played.album), both))
        val concert = Kept(1, album = "Hits (Live) (Instrumental)")
        assertEquals(everywhere(1), opened(studio.copy(album = concert.album), played.copy(id = 2), concert))
        assertEquals(everywhere(null), opened(studio.copy(album = concert.album), played))
        assertEquals(everywhere(null), opened(studio.copy(album = played.album), concert))
        // A concert's is live and acoustic alike.
        assertEquals(everywhere(1), opened(sung, Kept(1, album = "Hits (Live) (Acoustic)")))
        // Its name can say one of them.
        assertEquals(everywhere(1), opened(unsung, Kept(1, "Song (Instrumental)", "Hits (Acoustic)")))
        // A song is what its own name says, on an album of others too, and an album's word can be the song's.
        assertEquals(everywhere(1), opened(live, Kept(1, "Song (Live)", "Song (Remix)")))
        val piano = MusicMetadata("Piano Man", "Band", album = "Hits (Acoustic) (Piano)")
        assertEquals(everywhere(1), opened(piano, Kept(1, piano.title, piano.album)))
    }

    /** Deezer has "Live in Harmony" only on an album of other songs. */
    @Test
    fun aSingleNamedAfterItsSongIsNoLiveAlbum() {
        for (title in listOf("Live in Harmony", "Live at Last", "Live from Within", "Ao Vivo em Mim")) {
            for (album in listOf(title, "$title - Single", "$title - EP", "$title (feat. Other) - Single")) {
                val link = MusicMetadata(title, "Band", album = album)
                assertEquals(album, everywhere(1), opened(link, Kept(1, title, "Best")))
                // Nor is it a live album's in a store.
                assertEquals(album, everywhere(1), opened(link.copy(album = "Best"), Kept(1, title, album)))
            }
        }
        // Another song on it may be from a concert, and so is one on a live album named otherwise.
        for (album in listOf("Live in Harmony - Single", "Live in Harmony")) {
            assertEquals(album, everywhere(null), opened(live.copy(album = album), Kept(1, album = "Best")))
        }
        assertEquals(everywhere(null), opened(MusicMetadata("Live in Harmony", "Band", album = "Live in Paris"), Kept(1, "Live in Harmony", "Best")))
        // Its guest is in either name, in brackets or not.
        for ((title, album) in listOf("feat. Other" to "", "(feat. Other)" to "", "" to "feat. Other", "feat. Other" to "feat. Other")) {
            val link = MusicMetadata("Live from Within $title".trim(), "Band", album = "Live from Within $album".trim() + " - EP")
            assertEquals("$title, $album", everywhere(1), opened(link, Kept(1, link.title, "Best")))
        }
    }

    /** Labels sell a song's sped-up and slowed copies next to it, a remix's and an acoustic take's too. */
    @Test
    fun aChangedCopyOfAVersionIsAnother() {
        for (title in listOf("Song", "Song (Acoustic)", "Song (Dance Remix)", "Song (Live)")) {
            val link = MusicMetadata(title, "Band")
            for (copy in listOf("[Sped Up]", "- Slowed + Reverb", "(Speed Up Ver.)", "(Nightcore)", "(8D Audio)")) {
                val changed = Kept(1, "$title $copy")
                assertEquals("$title $copy", everywhere(null), opened(link, changed))
                assertEquals("$title $copy", everywhere(2), opened(link, changed, Kept(2, title)))
                // The copy's own link opens the copy, and never the other.
                val asked = link.copy(title = changed.name)
                assertEquals("$title $copy", everywhere(1), opened(asked, Kept(2, title), changed))
                assertEquals("$title $copy", everywhere(null), opened(asked, Kept(2, title)))
            }
            // A guest's name says nothing of the sound.
            assertEquals(title, everywhere(1), opened(link, Kept(1, "$title [feat. Speed]")))
        }
        val concert = MusicMetadata("Song (MTV Unplugged) - Sped Up", "Band", album = "Hits (MTV Unplugged)")
        assertEquals(everywhere(null), opened(concert, Kept(1, "Song (MTV Unplugged)", concert.album)))
        assertEquals(everywhere(1), opened(concert, Kept(1, "Song (MTV Unplugged) [Sped Up]", concert.album)))
    }

    /** A concert's acoustic take can have its own copy with no singer, and each says so in a tag of its own. */
    @Test
    fun aVersionOfALiveVersionIsAnother() {
        for ((title, name) in listOf(
            "Song (Live) (Acoustic)" to "Song (Live) (Acoustic) [Instrumental]", "Song (Live) (Acoustic)" to "Song (Acoustic) (Instrumental)",
            "Song (Live) (Remix)" to "Song (Live) (Remix) (Karaoke)", "Song (Live)" to "Song (Live) (Off Vocal)", "Song (ライブ)" to "Song (Live) (인스트)"
        )) for (album in listOf("Hits", "Hits (Live)")) {
            val link = MusicMetadata(title, "Band")
            assertEquals("$title: $name", everywhere(null), opened(link, Kept(1, name, album)))
            assertEquals("$title: $name", everywhere(2), opened(link, Kept(1, name, album), Kept(2, title, album)))
        }
        // What it says of itself, in one tag or in two, is no other.
        for ((title, name) in listOf(
            "Song (Live Acoustic)" to "Song (Live) (Acoustic)", "Song (Live) (Acoustic)" to "Song (Live) (Acoustic) [Unplugged]",
            "Song (Live) (Off Vocal)" to "Song (Live) (Off Vocal) [Instrumental]"
        )) assertEquals("$title: $name", everywhere(1), opened(MusicMetadata(title, "Band"), Kept(1, name)))
    }

    /** One store calls an unplugged concert's songs "(Live)", and another "(Live Acoustic)". */
    @Test
    fun aConcertsSongOpensWhereAStoreSaysItsAcousticToo() = runBlocking {
        val saysLengths = listOf(MusicService.APPLE_MUSIC, MusicService.DEEZER, MusicService.TIDAL, MusicService.SPOTIFY, MusicService.SOUNDCLOUD)
        val unplugged = "Unplugged In New York"
        fun link(title: String) = MusicMetadata(title, "Band", album = unplugged, lengthMs = 254_000)
        suspend fun found(store: MusicService, link: MusicMetadata, vararg songs: Kept): Int? =
            matcher(*songs).find(store, link)?.substringAfterLast('/')?.toInt()
        val another = Kept(1, "Song (Live)", "Live and Loud", seconds = 221)
        for (store in saysLengths) for ((title, name) in listOf(
            "Song (Live)" to "Song (Live Acoustic)", "Song - Live" to "Song (Live) [Acoustic]", "Song (Live Acoustic)" to "Song (Live)"
        )) {
            val case = "$store $title: $name"
            val own = Kept(2, name, "$unplugged (Live Acoustic)", seconds = 254)
            for (seconds in listOf(251, 254, 257)) assertEquals(case, 2, found(store, link(title), another, own.copy(seconds = seconds)))
            // Of another length, or with none to go by, it may be another take.
            for (seconds in listOf(250, 258)) assertNull(case, found(store, link(title), own.copy(seconds = seconds)))
            assertNull(case, found(store, link(title).copy(lengthMs = null), own))
            assertNull(case, found(store, link(title), own.copy(seconds = 0)))
            // Many a link names no album, or one of hits: its length tells it from another concert's, even one about as long.
            for (album in listOf(null, "Best")) {
                for ((seconds, opens) in listOf(247 to 2, 255 to 2, 254 to 1)) {
                    val near = Kept(1, title, "Live and Loud", seconds, plays = 90)
                    assertEquals("$case $album $seconds", opens, found(store, link(title).copy(album = album), near, own))
                }
                // Of two as long, the one of the link's own name is it, wherever it's listed.
                assertEquals("$case $album", 1, found(store, link(title).copy(album = album), own, Kept(1, title, "Live and Loud", seconds = 254)))
            }
        }
        for (store in saysLengths) for ((title, name) in listOf(
            "Song (Live)" to "Song (Live Remix)", "Song (Live)" to "Song (Live Acoustic) [Instrumental]",
            "Song (Live Acoustic) [Sped Up]" to "Song (Live)", "Song (Live Acoustic) - Slowed + Reverb" to "Song (Live)",
            "Song (Live Acoustic) [Nightcore]" to "Song (Live)", "Song (Live Acoustic) (Part 2)" to "Song (Live)",
            "Song (Live) [Sped Up]" to "Song (Live Acoustic)", "Song (Live) (Part 2)" to "Song (Live Acoustic)",
            "Song (Live)" to "Other (Live Acoustic)", "Song (Live Remix)" to "Song (Live)", "Song (Acoustic)" to "Song (Live)", "Song" to "Song (Live Acoustic)"
        )) assertNull("$store $title: $name", found(store, link(title), Kept(1, name, unplugged, seconds = 254)))
        // All else a title says still counts, whichever of the two says it was acoustic.
        for (store in saysLengths) for (note in listOf("[Sped Up]", "(Part 2)")) for ((title, name) in listOf(
            "Song (Live Acoustic) $note" to "Song (Live) $note", "Song (Live) $note" to "Song (Live Acoustic) $note"
        )) assertEquals("$store $title: $name", 2, found(store, link(title), Kept(2, name, unplugged, seconds = 254)))
        // TIDAL's own name for what the link's code is, or Deezer's, may be the other of the two.
        val titles = listOf("Song (Live)", "Song (Live Acoustic)")
        for (title in titles) for (onDeezer in titles) for (onTidal in titles) for (isrc in listOf(null, "X2")) {
            fun kept(name: String) = listOf(another, Kept(2, name, "$unplugged (Live Acoustic)", seconds = 254))
            fake.handler = { request -> FakeSpotify.html(request, answer(request, kept(if (request.url.host == "api.tidal.com") onTidal else onDeezer))) }
            val matcher = ExactMatcher(fake.client(), "US", Dispatchers.Unconfined, null)
            assertEquals("$title $isrc: $onDeezer, $onTidal", "https://tidal.com/browse/track/2", matcher.find(MusicService.TIDAL, link(title).copy(isrc = isrc)))
        }
        // An album that says it's a concert says so for its songs. TIDAL is asked by the recording's code, not by its album.
        for (store in saysLengths - MusicService.TIDAL) for ((album, id) in listOf(unplugged to 1, "Hits (Live)" to 1, "Hits" to null)) {
            val link = link("Song (Live)").copy(album = album)
            assertEquals("$store $album", id, found(store, link, Kept(1, "Song (Acoustic)", album, seconds = 254)))
        }
    }

    /** One store writes the concert after each song's name, in the language it was sung in or by its place, and another only on the album. */
    @Test
    fun aConcertsSongOpensHoweverAStoreSaysItsLive() = runBlocking {
        val saysLengths = listOf(MusicService.APPLE_MUSIC, MusicService.DEEZER, MusicService.SPOTIFY, MusicService.SOUNDCLOUD, MusicService.YOUTUBE_MUSIC)
        val music = "MTV Unplugged: Música de Fondo"
        val show = "MTV Unplugged"
        suspend fun opens(store: MusicService, ours: On, theirs: On, seconds: Int? = 257): Boolean {
            val link = MusicMetadata(ours.title, "Band", album = ours.album, lengthMs = 254_000)
            return matcher(Kept(1, theirs.title, theirs.album.orEmpty(), seconds ?: 0)).find(store, link) != null
        }
        for ((ours, theirs, isIt) in listOf(
            Triple(On("Luna", music), On("Luna (En Vivo)", "MTV Unplugged Música De Fondo"), true),
            Triple(On("Song", show), On("Song (Live from MTV Unplugged, Brooklyn, NY - May 1997)", show), true),
            Triple(On("Song", show), On("Song - Live from MTV Unplugged, Brooklyn, NY - May 1997", show), true),
            Triple(On("Song (You and Me)", show), On("Song (You and Me) (En Vivo)", show), true),
            Triple(On("Song (Live at Wembley)", "Wembley 1986"), On("Song (Live)", "Wembley 1986 (Live)"), true),
            // However it's written, live is live, on any album or none.
            Triple(On("Song (Live)", "Hits"), On("Song (En Vivo)", "Best"), true),
            Triple(On("Song (ライブ)", null), On("Song (Ao Vivo)", "Best"), true),
            Triple(On("Song", show), On("Song (En Vivo)", "Best"), true),
            Triple(On("Song", show), On("Song - En Vivo - Remastered", "Best"), true),
            Triple(On("Song, Pt. 2", show), On("Song, Pt. 2 (En Vivo)", "Best"), true),
            // A place says which concert it is.
            Triple(On("Song", show), On("Song (Live from MTV Unplugged, Brooklyn)", "Best"), false),
            Triple(On("Song (Live at Wembley)", "Live at Wembley"), On("Song (Live in Rio)", "Live in Rio"), false),
            Triple(On("Song (Live at Wembley)", "Live"), On("Song (Live in Rio)", "Live in Rio"), false),
            // All else they say has to match.
            Triple(On("Song", show), On("Song (You and Me) (En Vivo)", show), false),
            Triple(On("Song", show), On("Song (En Vivo) (Remix)", show), false),
            Triple(On("Song", show), On("Song (En Vivo) (Part 2)", show), false),
            Triple(On("Song", show), On("Song (En Vivo) (Part 2) [Remastered]", show), false),
            Triple(On("Song", show), On("Song - En Vivo - Pt. 2", show), false),
            Triple(On("Song", show), On("Song (En Vivo) [Sped Up]", show), false),
            Triple(On("Song", show), On("Other (En Vivo)", show), false),
            Triple(On("Song", show), On("(En Vivo)", show), false),
            Triple(On("Song", "Hits"), On("Song (En Vivo)", "Hits"), false),
            Triple(On("Song", null), On("Song (En Vivo)", null), false),
        )) for (store in saysLengths) {
            assertEquals("$store $ours: $theirs", isIt, opens(store, ours, theirs))
            assertEquals("$store $theirs: $ours", isIt, opens(store, theirs, ours))
            // YouTube Music's own rule for a tag the link has too lets a release be longer.
            val isHeldToLength = store != MusicService.YOUTUBE_MUSIC || ours.title == "Song"
            for (seconds in listOf(258, null)) if (isHeldToLength) assertEquals("$store $ours: $theirs, $seconds", false, opens(store, ours, theirs, seconds))
        }
        for (store in saysLengths - MusicService.YOUTUBE_MUSIC) {
            val (ours, theirs) = On("Song", music) to On("Song MTV Unplugged", "Música De Fondo")
            assertEquals("$store", true to true, opens(store, ours, theirs) to opens(store, theirs, ours))
        }
        // TIDAL is asked by the recording's code, so a place is that concert's on any album, and a link that says live is no plain copy's.
        for ((link, name, isIt) in listOf(
            Triple("Song", "Song (En Vivo)", true),
            Triple("Song", "Song MTV Unplugged", true),
            Triple("Song", "Song (Live from MTV Unplugged, Brooklyn)", true),
            Triple("Song", "Song (En Vivo) (Remix)", false),
            Triple("Song (En Vivo)", "Song (Live)", true),
            Triple("Song (En Vivo)", "Song", false),
        )) assertEquals("$link: $name", isIt, opens(MusicService.TIDAL, On(link, show), On(name, show)))
    }

    /** They're for the piano in the first place, whichever album they're on. */
    @Test
    fun aPieceOnAnAlbumOfPianoWorksOpens() {
        for (album in listOf("Band - Piano Works", "Band - Piano Sonatas, Vol. 1", "Band - Guitar Concerto")) {
            assertEquals(album, everywhere(1), opened(studio.copy(album = album), Kept(1, album = "Best")))
            assertEquals(album, everywhere(1), opened(studio, Kept(1, album = album)))
        }
        for (album in listOf("Hits - Piano Covers", "Hits (Piano)", "Hits - Guitar Version")) {
            assertEquals(album, everywhere(null), opened(studio.copy(album = album), Kept(1, album = "Hits")))
        }
    }

    /** "2019 Remix & Remaster" is the album's edition: its songs are no remixes. */
    @Test
    fun theSongOfARemixedAndRemasteredAlbumOpens() {
        for (edition in listOf("2019 Remix & Remaster", "Remix / Remastered", "Remix and Remaster Edition")) {
            assertEquals(edition, everywhere(1), opened(studio.copy(album = "Hits (Deluxe) [$edition]"), Kept(1, album = "Hits (Deluxe)")))
            assertEquals(edition, everywhere(1), opened(studio, Kept(1, album = "Hits [$edition]")))
        }
        for (remix in listOf("Remix", "Remastered Remix", "Remix Remaster by Artist", "Club Remix")) {
            assertEquals(remix, everywhere(null), opened(studio.copy(album = "Hits ($remix)"), Kept(1, album = "Hits")))
        }
    }

    @Test
    fun theCodeOfTheLinksRecordingFindsItOnTidalOnAnyAlbum() = runBlocking {
        val matcher = matcher(Kept(3, "Song (Live)"))
        assertEquals("https://tidal.com/browse/track/3", matcher.find(MusicService.TIDAL, live.copy(isrc = "X3")))
        assertNull(matcher.find(MusicService.TIDAL, studio.copy(isrc = "X3")))
    }

    @Test
    fun aSongOnTwoAlbumsIsRememberedByTheOneThatSaysItsLive() = runBlocking {
        val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
        val matcher = matcher(Kept(1, album = "Hits"), Kept(2, album = "Hits (Live)"), cache = cache)
        assertEquals("https://www.deezer.com/track/1", matcher.find(MusicService.DEEZER, studio))
        assertEquals("https://www.deezer.com/track/2", matcher.find(MusicService.DEEZER, live))
        val asked = fake.requestedUrls.size
        assertEquals("https://www.deezer.com/track/1", matcher.find(MusicService.DEEZER, studio))
        assertEquals("https://www.deezer.com/track/2", matcher.find(MusicService.DEEZER, live))
        assertEquals(asked, fake.requestedUrls.size)
        // On another album it's looked for again.
        assertEquals("https://www.deezer.com/track/1", matcher.find(MusicService.DEEZER, studio.copy(album = "Best")))
        assertTrue(fake.requestedUrls.size > asked)
    }

    /** Only the store says the concert's album is live, so its song is found by the album's name, and kept by it. */
    @Test
    fun aConcertsSongIsNotKeptForTheStudios() = runBlocking {
        val lookups = listOf("Último Concierto" to "https://www.deezer.com/track/2", "Signos" to null)
        for (order in listOf(lookups, lookups.reversed())) {
            val matcher = matcher(Kept(2, album = "Ultimo Concierto (En Vivo)", seconds = 425), cache = LookupCache(folder.newFile(), Dispatchers.Unconfined))
            for ((album, opened) in order) {
                assertEquals("$order: $album", opened, matcher.find(MusicService.DEEZER, studio.copy(album = album, lengthMs = 425_000)))
            }
        }
    }

    /** Without the link's album, a live album's song may be the one. It's never a studio album's, whichever is asked for first. */
    @Test
    fun whatsFoundBeforeAnAlbumIsKnownIsntItsSongs() = runBlocking {
        for (albums in listOf(null, " ").flatMap { listOf(listOf(it, "Hits"), listOf("Hits", it)) }) {
            val matcher = matcher(Kept(1, album = "Hits (Live)"), cache = LookupCache(folder.newFile(), Dispatchers.Unconfined))
            for (album in albums) {
                val wanted = "https://www.deezer.com/track/1".takeIf { album != "Hits" }
                assertEquals("$album of $albums", wanted, matcher.find(MusicService.DEEZER, studio.copy(album = album)))
            }
        }
    }

    /** "A (Live)" and "Alive" are one name without their signs, and only one of them says its songs are live. */
    @Test
    fun anAlbumOfTheSameLettersIsRememberedApart() = runBlocking {
        val songs = arrayOf(Kept(1, album = "Alive"), Kept(2, album = "A (Live)"))
        val links = listOf(studio.copy(album = "Alive") to 1, live.copy(album = "A (Live)") to 2)
        for (order in listOf(links, links.reversed())) {
            val matcher = matcher(*songs, cache = LookupCache(folder.newFile(), Dispatchers.Unconfined))
            for ((link, id) in order) assertEquals("https://www.deezer.com/track/$id", matcher.find(MusicService.DEEZER, link))
        }
    }

    /** An acoustic album isn't a concert, though a concert unplugged is both. */
    @Test
    fun anAcousticAlbumsSongIsNoConcerts() {
        val acoustic = MusicMetadata("Song", "Band", album = "Hits (Acoustic)", lengthMs = 240_000)
        val byAlbum = stores - MusicService.TIDAL
        for (album in listOf("Live at Wembley", "Hits (Live)")) {
            val opened = opened(acoustic, Kept(1, "Song (Acoustic)", album, 240), Kept(2, album = album, seconds = 240))
            assertEquals(album, byAlbum.associateWith { null }, opened - MusicService.TIDAL)
        }
        for (album in listOf("MTV Unplugged", "Hits (Acoustic)", "Best")) {
            assertEquals(album, everywhere(1), opened(acoustic, Kept(1, "Song (Acoustic)", album, 240)))
        }
    }

    /** "Live Forever" isn't live, whatever else its album is, nor are the songs of "Karaoke Hits" anything but karaoke. */
    @Test
    fun aWordOfTheAlbumsNameIsNoWordOnItsTake() {
        val link = MusicMetadata("Song", "Band", album = "Live Forever (Instrumental)", lengthMs = 240_000)
        val concerts = Kept(1, "Song (Live) (Instrumental)", "Best", 240)
        assertEquals(everywhere(null), opened(link, concerts))
        assertEquals(everywhere(null), opened(link, concerts.copy(name = "Song (Instrumental) - Live")))
        assertEquals(everywhere(2), opened(link, concerts, Kept(2, "Song (Instrumental)", "Best", 240)))
        // One whose tag says it's live is.
        assertEquals(everywhere(1), opened(link.copy(album = "Hits (Live) (Instrumental)"), concerts))
        assertEquals(everywhere(1), opened(link.copy(title = "Piano Man", album = "Piano Hits (Live)"), Kept(1, "Piano Man (Piano) (Live)", "Best", 240)))
        val karaoke = "Karaoke Hits (Instrumental)"
        assertEquals(everywhere(1), opened(link.copy(album = karaoke), Kept(1, "Song (Karaoke) (Instrumental)", karaoke, 240)))
    }

    /** The song of a karaoke album is found as karaoke alone, by its name or its album. */
    @Test
    fun aKaraokeAlbumsSongIsNotTheSungOne() {
        val link = MusicMetadata("Song", "Band", album = "Karaoke Hits", lengthMs = 240_000)
        val sung = Kept(1, album = "Hits", seconds = 240)
        assertEquals(everywhere(null), opened(link, sung))
        for (karaoke in listOf(Kept(2, album = "Karaoke Hits", seconds = 240), Kept(2, album = "Hits (Karaoke)", seconds = 240), Kept(2, "Song (Karaoke)", "Hits", 240))) {
            assertEquals("${karaoke.name} on ${karaoke.album}", everywhere(2), opened(link, sung, karaoke))
        }
        // Nor is a name with the word any take: the song's, or the artist's.
        assertEquals(everywhere(1), opened(link.copy(title = "Karaoke Queen", album = "Karaoke Queen"), sung.copy(name = "Karaoke Queen")))
        val stars = link.copy(artist = "Karaoke Stars")
        for ((own, name, album) in listOf(
            Triple("Karaoke Hits", "Song", "Hits"), Triple("Hits", "Song", "Karaoke Hits"), Triple("Karaoke Hits (Live)", "Song (Live) (Karaoke)", "Best")
        )) assertEquals("$name on $album", 1, opened(stars.copy(album = own), Kept(1, name, album, 240, "Karaoke Stars"))[MusicService.DEEZER])
    }

    /** A single is often named for all it has: the song, and the song without its words. */
    @Test
    fun aSongOpensFromAnAlbumThatHasItsInstrumentalToo() {
        for ((note, wordless) in listOf("Main + Instrumental" to "Instrumental", "2 Tracks mit Instrumental Version" to "Instrumental",
            "Original Vocals & Karaoke" to "Karaoke", "Incl. Karaoke Version" to "Karaoke")) {
            val link = MusicMetadata("Song", "Band", album = "Song ($note)", lengthMs = 240_000)
            val without = Kept(1, "Song ($wordless)", "Hits", 240)
            assertEquals(note, everywhere(2), opened(link, without, Kept(2, "Song", "Hits", 240)))
            assertEquals(note, everywhere(null), opened(link, without))
            // The album's own songs too, when the store names it so.
            val own = arrayOf(without.copy(album = "Song ($note)"), Kept(2, "Song", "Song ($note)", 240))
            assertEquals(note, everywhere(2), opened(link.copy(album = "Hits"), *own))
        }
    }

    /** Spotify writes the place after a dash, and YouTube Music in brackets: "Song (BBC Radio 1 Live Version)". */
    @Test
    fun aLiveVersionNamedForItsPlaceOpens() {
        for (note in listOf("BBC Radio 1 Live Version", "Acoustic Live Version", "MTV Unplugged Live Version")) {
            val tagged = Kept(1, "Song ($note)", "Hits", 240)
            for (title in listOf("Song - $note", tagged.name)) for (album in listOf(null, "Hits", tagged.name)) {
                val link = MusicMetadata(title, "Band", album = album, lengthMs = 240_000)
                assertEquals("$title on $album", everywhere(1), opened(link, Kept(2, "Song", "Hits", 240), tagged))
                assertEquals("$title on $album", everywhere(null), opened(link, Kept(2, "Song", "Hits", 240)))
            }
            assertEquals(note, everywhere(null), opened(MusicMetadata("Song", "Band", album = "Hits", lengthMs = 240_000), tagged))
        }
    }

    /** "!!!" has no letters to tell it by, and isn't "???" or a credit that says nothing. */
    @Test
    fun anArtistNamedInSignsIsToldByThem() {
        for ((artist, credit, id) in listOf(Triple("!!!", "!!!", 1), Triple("!!!", "！！！", 1), Triple("!!!", "???", null), Triple("!!!", "Band", null), Triple("Band", "!!!", null))) {
            val link = MusicMetadata("Song", artist, album = "Hits", lengthMs = 240_000)
            assertEquals("$artist $credit", id, opened(link, Kept(1, "Song", "Hits", 240, credit))[MusicService.DEEZER])
        }
    }

    /** One tag can say that every song on an album is live and has no voice, or that it's a remaster of recordings without one. */
    @Test
    fun anAlbumsOneTagCanSayMoreThanOneThing() {
        val link = MusicMetadata("Song", "Band", album = "Hits (Live Instrumental)", lengthMs = 240_000)
        val instrumental = Kept(1, "Song", "Hits (Instrumentals)", 240)
        assertEquals(everywhere(null), opened(link, instrumental))
        assertEquals(everywhere(2), opened(link, instrumental, Kept(2, "Song", "Hits (Live) [Instrumentals]", 240)))
        for (album in listOf("Hits (Instrumentals 2024 Remaster)", "Hits (Instrumentals, Remastered)")) {
            assertEquals(album, everywhere(null), opened(link.copy(album = album), Kept(2, "Song", "Hits", 240)))
            assertEquals(album, everywhere(1), opened(link.copy(album = album), Kept(2, "Song", "Hits", 240), instrumental))
        }
        assertEquals(everywhere(null), opened(link.copy(album = "Hits (Demos Remastered)"), Kept(2, "Song", "Hits", 240)))
    }

    /** A note both songs have says which take they are, whichever of their albums says it too: "(MTV Unplugged)". */
    @Test
    fun aConcertThatBothNamesSayNeedsNoAlbumToSayIt() {
        for (note in listOf("(MTV Unplugged)", "- MTV Unplugged", "(Acústico)", "(In Concert)", "(BBC Session)", "(武道館ライブ)")) {
            val link = MusicMetadata("Song $note", "Band", album = "Hits (MTV Unplugged)", lengthMs = 240_000)
            for ((ours, theirs) in listOf("Hits (MTV Unplugged)" to "Hits", "Hits" to "Hits (MTV Unplugged)", "Hits (Live)" to "Best")) {
                assertEquals("$note on $ours, $theirs", everywhere(1), opened(link.copy(album = ours), Kept(1, "Song $note", theirs, 240)))
            }
            assertEquals(note, everywhere(null), opened(link, Kept(1, "Song $note", "Hits (Instrumental)", 240)))
            assertEquals(note, everywhere(null), opened(link, Kept(1, "Song", "Hits", 240)))
        }
    }

    /** "Piano" and "Man" are the song's own name, so its album still says which take it is. */
    @Test
    fun aWordOfTheSongsNameIsNoWordOnItsTake() {
        val link = live.copy(title = "Piano Man")
        assertEquals(everywhere(2), opened(link, Kept(1, "Piano Man", "Hits"), Kept(2, "Piano Man", "Hits (Live)")))
        assertEquals(everywhere(null), opened(link, Kept(1, "Piano Man", "Hits")))
        val bare = link.copy(album = "Hits (Instrumental)")
        assertEquals(everywhere(2), opened(bare, Kept(1, "Piano Man", "Hits"), Kept(2, "Piano Man", "Hits (Instrumental)")))
    }

    @Test
    fun aSearchAnsweredWithoutAListSaysNothing() = runBlocking {
        val matcher = matcher()
        for (service in listOf(MusicService.SOUNDCLOUD, MusicService.AUDIOMACK)) {
            assertEquals("$service", ExactMatcher.Match.Missing, matcher.lookFor(service, live))
        }
        val whole = fake.handler
        fake.handler = { request ->
            if (request.url.host.startsWith("api")) FakeSpotify.html(request, """{"errors":[{"error_message":"Busy"}],"collection":null}""") else whole(request)
        }
        for (service in listOf(MusicService.SOUNDCLOUD, MusicService.AUDIOMACK)) {
            assertEquals("$service", ExactMatcher.Match.Failed, matcher.lookFor(service, studio.copy(title = "Other")))
        }
    }
}
