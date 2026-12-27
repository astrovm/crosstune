package com.astrovm.crosstune

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** Runs under Robolectric for the real org.json implementation. */
@RunWith(RobolectricTestRunner::class)
class SongSearcherTest {

    private val fake = FakeSpotify()

    /** Deezer answers unless a request is for Apple, so one handler covers a whole search. */
    private fun respond(deezer: String, itunes: String = """{"results":[]}""") {
        fake.handler = { request: Request ->
            if (request.url.host == "itunes.apple.com") FakeSpotify.html(request, itunes) else FakeSpotify.html(request, deezer)
        }
    }

    /** Null when neither service answered. */
    private fun answered(query: String) = runBlocking { SongSearcher(fake.client(), country = "AR").search(query) }

    private fun found(query: String) = answered(query).orEmpty()

    /** Deezer rows in this order. An earlier row ranks higher, so that order holds when each title matches the query as much. */
    private fun deezer(vararg songs: Pair<String, String>): String =
        songs.mapIndexed { index, (title, artist) ->
            """{"id":${index + 1},"title":"$title","rank":${100 - index},"artist":{"name":"$artist"}}"""
        }.joinToString(",", """{"data":[""", """]}""")

    /**
     * [ahead] are what Deezer listed first. [song] is the artist's own, listed after them.
     * The search should lead with [song] and still keep the others, in the order they came.
     */
    private fun assertLeads(query: String, song: Pair<String, String>, vararg ahead: Pair<String, String>) {
        respond(deezer(*(ahead.toList() + song).toTypedArray()))
        assertEquals(listOf(song) + ahead.toList(), found(query).map { it.title to it.artist })
    }

    private val cover = "https://cdn-images.dzcdn.net/images/cover/abc/500x500-80-0-0.jpg"

    @Test
    fun aSongIsFoundByItsNameAndKeepsItsOwnLink() {
        respond(
            """{"data":[{"id":608098722,"title":"Dakare Ni Kita Onna","link":"https://www.deezer.com/track/608098722",
                "duration":245,"artist":{"name":"Kingo Hamada"},"album":{"title":"Midnight Cruisin'","cover_big":"$cover"}}]}"""
        )
        // Which recording it is goes with it: its album and its length.
        assertEquals(
            listOf(
                MusicMetadata(
                    "Dakare Ni Kita Onna", "Kingo Hamada", url = "https://www.deezer.com/track/608098722", artworkUrl = cover,
                    lengthMs = 245_000, album = "Midnight Cruisin'"
                )
            ),
            found("Dakare Ni Kita Onna")
        )
        // Apple is asked alongside, so either can come first.
        val asked = fake.requestedUrls.first { it.startsWith("https://api.deezer.com/") }
        assertTrue(asked, asked.startsWith("https://api.deezer.com/search/track?q="))
        assertTrue(asked, asked.contains("Dakare%20Ni%20Kita%20Onna"))
    }

    @Test
    fun appleAnswersWhenDeezerHasNothing() {
        respond(
            """{"data":[]}""",
            """{"results":[{"trackName":"Love Me Do","artistName":"The Beatles","collectionName":"Please Please Me","trackTimeMillis":141693,
                "trackViewUrl":"https://music.apple.com/us/song/1","artworkUrl100":"https://is1/cover.jpg"}]}"""
        )
        assertEquals(
            listOf(
                MusicMetadata(
                    "Love Me Do", "The Beatles", url = "https://music.apple.com/us/song/1", artworkUrl = "https://is1/cover.jpg",
                    lengthMs = 141_693, album = "Please Please Me"
                )
            ),
            found("Love Me Do")
        )
        assertTrue(fake.requestedUrls.any { it.startsWith("https://itunes.apple.com/search?") })
        // Apple's own country is asked, so it answers with what that country carries.
        assertTrue(fake.requestedUrls.toString(), fake.requestedUrls.any { it.contains("country=AR") })
    }

    @Test
    fun aMissingResultsListDoesNotHideTheOtherStoresSongs() {
        respond("{}", """{"results":[{"trackName":"Apple song","artistName":"Band"}]}""")
        assertEquals(listOf("Apple song"), found("Song").map { it.title })
        respond(deezer("Deezer song" to "Band"), "{}")
        assertEquals(listOf("Deezer song"), found("Song").map { it.title })
        // Without either list, no one knows whether there are any.
        respond("{}", "{}")
        assertNull(answered("Song"))
        // An empty list says there are none.
        respond("""{"data":[]}""", "{}")
        assertEquals(emptyList<MusicMetadata>(), answered("Song"))
        respond("{}", """{"results":[]}""")
        assertEquals(emptyList<MusicMetadata>(), answered("Song"))
    }

    /** Hong Kong's store answers its own query, the country's store another. */
    private fun respondByStore(hongKong: String) {
        fake.handler = { request: Request ->
            val body = if (request.url.queryParameter("country") == "HK") hongKong else """{"results":[],"data":[]}"""
            FakeSpotify.html(request, body)
        }
    }

    private val jayChou = """{"results":[
        {"trackName":"晴天","artistName":"周杰倫","trackViewUrl":"https://music.apple.com/hk/song/1721464906"},
        {"trackName":"七里香","artistName":"周杰倫","trackViewUrl":"https://music.apple.com/hk/song/1721450037"}]}"""

    @Test
    fun aChineseSongTypedInPinyinIsFoundByItsName() {
        respondByStore(jayChou)
        // Hong Kong's store finds both by "jay chou", but only 晴天 is what was typed.
        val expected = listOf(MusicMetadata("晴天", "周杰倫", url = "https://music.apple.com/hk/song/1721464906"))
        assertEquals(expected, found("qing tian jay chou"))
        // An ASCII delete character can come along in copied text, but it isn't a Chinese letter.
        assertEquals(expected, found("qing tian jay chou\u007f"))
    }

    @Test
    fun aSearchInChineseLettersDoesntAskForPinyin() {
        respondByStore(jayChou)
        assertEquals(emptyList<MusicMetadata>(), answered("晴天"))
        assertTrue(fake.requestedUrls.toString(), fake.requestedUrls.none { it.contains("country=HK") })
    }

    @Test
    fun aSongFoundByPinyinIsShownWhenNoOtherSearchAnswers() {
        fake.handler = { request: Request ->
            if (request.url.queryParameter("country") == "HK") FakeSpotify.html(request, jayChou) else throw IOException("offline")
        }
        assertEquals(listOf("晴天"), found("qing tian jay chou").map { it.title })
        assertNull(answered("qing"))
    }

    @Test
    fun aSongWithoutChineseInItsNameIsntTakenForPinyin() {
        respondByStore("""{"results":[{"trackName":"Qing Tian","artistName":"Someone","trackViewUrl":"https://music.apple.com/hk/song/2"}]}""")
        assertEquals(emptyList<MusicMetadata>(), found("qing tian"))
    }

    @Test
    fun deezersAnswersLeadAndARepeatedSongIsOne() {
        respond(
            """{"data":[{"id":1,"title":"Love Me Do","link":"https://www.deezer.com/track/1","artist":{"name":"The Beatles"}}]}""",
            """{"results":[{"trackName":"Love Me Do","artistName":"The Beatles","trackViewUrl":"https://music.apple.com/us/song/1"},
                       {"trackName":"Yesterday","artistName":"The Beatles","trackViewUrl":"https://music.apple.com/us/song/2"}]}"""
        )
        // The same song from both services is one song, and Deezer's comes first.
        assertEquals(
            listOf(
                MusicMetadata("Love Me Do", "The Beatles", url = "https://www.deezer.com/track/1"),
                MusicMetadata("Yesterday", "The Beatles", url = "https://music.apple.com/us/song/2")
            ),
            found("Love Me Do")
        )
        // Names of signs alone have no letters to tell them apart.
        val signs = listOf("♪" to "Band", "★" to "Band", "♪" to "!!!", "♪" to "???")
        respond(deezer(*(signs + signs.first()).toTypedArray()))
        assertEquals(signs, found("Band").map { it.title to it.artist })
    }

    @Test
    fun aSongComesBeforeACoverNamedJustLikeIt() {
        // As Deezer answers: a violin cover named word for word as typed, then the song.
        respond(
            """{"data":[
                {"id":1,"title":"Quevedo BZRP Music Sessions, Vol. 52","rank":39919,"link":"https://www.deezer.com/track/1","artist":{"name":"Carlos Ro Violin"}},
                {"id":2,"title":"Shakira: Bzrp Music Sessions, Vol. 53","rank":900000,"link":"https://www.deezer.com/track/2","artist":{"name":"Bizarrap"}},
                {"id":3,"title":"Quevedo: Bzrp Music Sessions, Vol. 52/66","rank":764325,"link":"https://www.deezer.com/track/3","artist":{"name":"Bizarrap"}}
            ]}"""
        )
        // Of those with all that was typed, the one more people play leads; one with less of it,
        // however played, follows.
        assertEquals(
            listOf("Quevedo: Bzrp Music Sessions, Vol. 52/66", "Quevedo BZRP Music Sessions, Vol. 52", "Shakira: Bzrp Music Sessions, Vol. 53"),
            found("Quevedo Bzrp Music Sessions Vol 52").map { it.title }
        )
    }

    @Test
    fun nothingToSearchAndNothingFoundBothFindNothing() {
        respond("""{"data":[]}""")
        assertEquals(emptyList<MusicMetadata>(), answered("   "))
        assertEquals(emptyList<MusicMetadata>(), answered("qqqqzzzznotasong"))

        // Rows that name no song, or no artist to go with the name, are left out.
        respond("""{"data":[{"id":1,"title":"","link":"https://www.deezer.com/track/1","artist":{"name":"Band"}}]}""")
        assertEquals(emptyList<MusicMetadata>(), found("Song"))
        respond("""{"data":[{"id":1,"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":""}}]}""")
        assertEquals(emptyList<MusicMetadata>(), found("Song"))

        // Its version in brackets, as other services write it.
        respond("""{"data":[{"id":1,"title":"Matador Remasterizado 2008","title_short":"Matador","title_version":"Remasterizado 2008","link":"https://www.deezer.com/track/1","artist":{"name":"Los Fabulosos Cadillacs"}}]}""")
        assertEquals(listOf("Matador (Remasterizado 2008)"), found("Matador").map { it.title })
        respond("""{"data":[null,7,"nope"]}""")
        assertEquals(emptyList<MusicMetadata>(), found("Song"))

        // A row with no link or cover is still a song; the words are what matter.
        respond("""{"data":[{"id":1,"title":"Song","artist":{"name":"Band"}}]}""")
        val bare = found("Song").single()
        assertEquals("Song", bare.title)
        assertNull(bare.url)
        assertNull(bare.artworkUrl)
    }

    @Test
    fun oneServiceBeingOfflineCostsOnlyItsOwnAnswers() {
        fake.handler = { request: Request ->
            if (request.url.host == "api.deezer.com") throw IOException("offline")
            FakeSpotify.html(
                request,
                """{"results":[{"trackName":"Yesterday","artistName":"The Beatles",
                    "trackViewUrl":"https://music.apple.com/us/song/2","artworkUrl100":"https://is1/cover.jpg"}]}"""
            )
        }
        // Deezer refusing must not cost the search Apple's answer to the same words.
        assertEquals(
            listOf(MusicMetadata("Yesterday", "The Beatles", url = "https://music.apple.com/us/song/2", artworkUrl = "https://is1/cover.jpg")),
            found("Yesterday")
        )
        assertTrue(fake.requestedUrls.any { it.startsWith("https://itunes.apple.com/search?") })
    }

    @Test
    fun oddOrRefusedAnswersCostOnlyWhatsOddInThem() {
        // Deezer refusing, Apple answering in bits: what's whole of Apple's is kept, nothing else.
        fake.handler = { request: Request ->
            if (request.url.host == "api.deezer.com") FakeSpotify.html(request, "Service unavailable", code = 503)
            else FakeSpotify.html(
                request,
                """{"results":[1,"two",{"trackName":"","artistName":"Band"},{"trackName":"Song","artistName":""},
                    {"trackName":"Whole","artistName":"Band"}]}"""
            )
        }
        assertEquals(listOf(MusicMetadata("Whole", "Band")), found("Whole"))

        // Deezer's bits too: an artist that isn't one, a song with no artist or album, and one whole.
        respond(
            """{"data":[null,"x",{"title":"No artist"},{"title":"Odd artist","artist":"Band"},
                {"title":"Whole","artist":{"name":"Band"},"album":"none"}]}""",
            itunes = """["not","an","object"]"""
        )
        assertEquals(listOf(MusicMetadata("Whole", "Band")), found("Whole"))

        // Neither answering with what it should: no answer, nothing thrown.
        respond("""{"data":"none"}""", itunes = "<html>Error</html>")
        assertNull(answered("Whole"))
    }

    @Test
    fun aCoverThatIsBlankIsNoCoverAndWordsMadeOfMarksAreNoMoreThanTheRest() {
        respond("""{"data":[{"id":1,"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"Band"},"album":{"cover_big":""}}]}""")
        assertEquals(listOf(MusicMetadata("Song", "Band", url = "https://www.deezer.com/track/1")), found(" Song !\u0021 "))
    }

    @Test
    fun appleIsAskedForNoStoreWhenTheCountryIsUnknown() {
        respond("""{"data":[]}""")
        runBlocking { SongSearcher(fake.client(), country = "").search("Song") }
        val apple = fake.requestedUrls.filter { it.startsWith("https://itunes.apple.com/") }
        // The Chinese search asks Hong Kong's store; the other asks no store at all.
        assertTrue(apple.toString(), apple.any { "country=" !in it } && apple.none { "country=" in it && !it.endsWith("country=HK") })
    }

    @Test
    fun noServiceAndNoTimeAreBothNoAnswer() {
        fake.handler = { throw IOException("offline") }
        assertNull(answered("Song"))

        respond("""{"data":[{"id":1,"title":"Song","link":"https://www.deezer.com/track/1","artist":{"name":"Band"}}]}""")
        fake.delayMillis = 300
        // A search that runs past the time the list waits gives up rather than hang there empty.
        assertNull(runBlocking { SongSearcher(fake.client()).search("Song", timeoutMs = 20L) })
        fake.delayMillis = 0
    }

    @Test
    fun theArtistsSongLeadsWhenKaraokeAndCoversWereListedFirst() {
        // As the services answer for "Lemon" and the artist in Japanese: Deezer's karaoke,
        // music box and piano, then Apple's own recording of the song.
        respond(
            deezer(
                "Lemon Key+2(原曲歌手:米津玄師)[ガイド無しカラオケ]" to "歌っちゃ王",
                "Lemon (Piano Version)" to "Piano Echoes",
                "Lemon (オルゴール)" to "angel music box",
                "Lemon (米津玄師)" to "コロムビアオルゴール"
            ),
            """{"results":[
                {"trackName":"Lemon","artistName":"Kenshi Yonezu","trackViewUrl":"https://music.apple.com/us/song/1"},
                {"trackName":"Paper Flower","artistName":"Kenshi Yonezu","trackViewUrl":"https://music.apple.com/us/song/2"}
            ]}"""
        )
        assertEquals(
            listOf(
                "Lemon" to "Kenshi Yonezu",
                "Paper Flower" to "Kenshi Yonezu",
                "Lemon Key+2(原曲歌手:米津玄師)[ガイド無しカラオケ]" to "歌っちゃ王",
                "Lemon (米津玄師)" to "コロムビアオルゴール",
                "Lemon (Piano Version)" to "Piano Echoes",
                "Lemon (オルゴール)" to "angel music box"
            ),
            found("Lemon 米津玄師").map { it.title to it.artist }
        )
    }

    @Test
    fun anotherRecordingFollowsTheArtistsOwnSong() {
        assertLeads("Song", "Song" to "Artist", "Song (Piano Version)" to "Piano Echoes")
        assertLeads("Song", "Song" to "Artist", "Song (In the Style of Artist)" to "Cover Band")
        assertLeads("Song", "Song" to "Artist", "Song Originally Performed By Artist" to "Cover Band")
        assertLeads("Song", "Song" to "Artist", "Song originally by Artist" to "Cover Band")
        assertLeads("Song", "Song" to "Artist", "Song (原曲歌手:誰か)" to "Artist")
        assertLeads("花束を君に", "花束を君に" to "宇多田ヒカル", "花束を君に (宇多田ヒカル)" to "コロムビアオルゴール")
        assertLeads("粉雪", "粉雪" to "レミオロメン", "粉雪（オルゴール）" to "Band")
        assertLeads("Lemon", "Lemon" to "Kenshi Yonezu", "Lemon" to "Columbia Music Box")
        assertLeads("Song", "Song" to "Artist", "Song KARAOKE guide" to "Band")
        assertLeads("粉雪", "粉雪" to "レミオロメン", "粉雪" to "Orgel Sound")
        assertLeads("Группа крови", "Группа крови" to "Кино", "Группа крови караоке" to "Кино")
        assertLeads("노래", "노래" to "아이유", "노래（노래방）" to "아이유")
        assertLeads("노래", "노래" to "아이유", "노래（커버）" to "아이유")
        assertLeads("Song", "Song" to "Artist", "Song +3Key" to "Band")
        assertLeads("Song", "Song" to "Artist", "Song Key-1" to "Band")
        assertLeads("チェリー", "チェリー" to "スピッツ", "チェリー REMAKE" to "Yuzu")
        assertLeads("Song", "Song" to "Artist", "Song [2 pianos version]" to "Pianist")
        assertLeads("Song", "Song" to "Artist", "Song (Two Guitars)" to "Duo")
    }

    @Test
    fun theArtistTypedLeadsACoverThatSpellsOutASongNamedInAnotherScript() {
        // As Deezer answered on the phone: the song's own name is in Japanese, so the covers
        // spelling it out in Latin letters had more of what was typed.
        assertEquals(
            listOf(
                "夜に駆ける" to "YOASOBI",
                "Racing into the Night [Yoru Ni Kaeru]" to "Vangakuz",
                "Idol" to "YOASOBI",
                "YOASOBI - Racing Into The Night - 夜に駆ける - Yoru Ni Kakeru [2 pianos version]" to "KayThePianist"
            ),
            foundTitles(
                "Yoru ni Kakeru YOASOBI",
                "YOASOBI - Racing Into The Night - 夜に駆ける - Yoru Ni Kakeru [2 pianos version]" to "KayThePianist",
                "Racing into the Night [Yoru Ni Kaeru]" to "Vangakuz",
                "夜に駆ける" to "YOASOBI",
                "Idol" to "YOASOBI"
            )
        )
        // A cover named "Song - Artist" isn't a song named what was typed: its name is the song's.
        assertEquals(
            listOf("夜に駆ける" to "YOASOBI", "Yoru Ni Kakeru - YOASOBI" to "Cover Artist"),
            foundTitles("Yoru ni Kakeru YOASOBI", "Yoru Ni Kakeru - YOASOBI" to "Cover Artist", "夜に駆ける" to "YOASOBI")
        )
        // "The" needn't be typed.
        assertEquals(
            listOf("上を向いて歩こう" to "The Peanuts", "Ue o Muite Arukou" to "Cover Band"),
            foundTitles("Ue o Muite Arukou Peanuts", "Ue o Muite Arukou" to "Cover Band", "上を向いて歩こう" to "The Peanuts")
        )
        // Half an artist's name isn't the artist.
        assertEquals(
            listOf("Lemon" to "Cover Band", "レモン" to "Kenshi Yonezu"),
            foundTitles("Lemon Kenshi", "Lemon" to "Cover Band", "レモン" to "Kenshi Yonezu")
        )
        // An artist written with no letters isn't named by any search.
        assertEquals(
            listOf("Song" to "Someone", "歌" to "…"),
            foundTitles("Song Thing", "Song" to "Someone", "歌" to "…")
        )
        // A karaoke named just as typed is no reason to think the song was named in Latin letters.
        assertEquals(
            listOf("夜に駆ける" to "YOASOBI", "Yoru Ni Kakeru" to "Cover Band", "Yoru ni Kakeru YOASOBI (Karaoke)" to "Sing King"),
            foundTitles(
                "Yoru ni Kakeru YOASOBI",
                "Yoru ni Kakeru YOASOBI (Karaoke)" to "Sing King",
                "Yoru Ni Kakeru" to "Cover Band",
                "夜に駆ける" to "YOASOBI"
            )
        )
        // The artist's own music box is still another recording.
        assertEquals(
            listOf("Yoru ni Kakeru" to "Someone", "夜に駆ける（オルゴール）" to "YOASOBI"),
            foundTitles("Yoru ni Kakeru YOASOBI", "Yoru ni Kakeru" to "Someone", "夜に駆ける（オルゴール）" to "YOASOBI")
        )
    }

    @Test
    fun aWordOfTheSongThatsAlsoAnArtistDoesntLeadWithThem() {
        // "Heart" is a band, but "Heart of Glass" is Blondie's.
        assertEquals(
            listOf("Heart of Glass" to "Blondie", "ハート・オブ・グラス" to "Heart"),
            foundTitles("Heart of Glass", "Heart of Glass" to "Blondie", "ハート・オブ・グラス" to "Heart")
        )
        // Its tag aside, the name is still word for word what was typed.
        assertEquals(
            listOf("Heart Of Glass (Single Version / Remastered)" to "Blondie", "ハート・オブ・グラス" to "Heart"),
            foundTitles("Heart of Glass", "Heart Of Glass (Single Version / Remastered)" to "Blondie", "ハート・オブ・グラス" to "Heart")
        )
        // Not in another order: "Glass of Heart" is a song by Heart, called that in Japanese.
        assertEquals(
            listOf("ガラスの心" to "Heart", "Of Heart Glass" to "Band"),
            foundTitles("Glass of Heart", "Of Heart Glass" to "Band", "ガラスの心" to "Heart")
        )
        // Nor does a song of theirs whose name has none of the rest of what was typed.
        assertEquals(
            listOf("Glass" to "Cover Band", "Alone" to "Heart"),
            foundTitles("Heart Glass", "Glass" to "Cover Band", "Alone" to "Heart")
        )
        // Or only some of it: "Can't Buy Me Love" isn't "Love Me Do".
        assertEquals(
            listOf("Love Me Do" to "The Beatles", "Love Me Do" to "BPC", "Can't Buy Me Love" to "The Beatles"),
            foundTitles("Love Me Do Beatles", "Love Me Do" to "The Beatles", "Love Me Do" to "BPC", "Can't Buy Me Love" to "The Beatles")
        )
    }

    @Test
    fun theArtistAloneOrASongOfTheirsInLatinLettersLeadInDeezersOrder() {
        // "Idol" is named in Latin letters, so it's that one, then their other songs.
        assertEquals(
            listOf("Idol" to "YOASOBI", "夜に駆ける" to "YOASOBI", "Idol" to "Cover Band"),
            foundTitles("Idol YOASOBI", "Idol" to "Cover Band", "Idol" to "YOASOBI", "夜に駆ける" to "YOASOBI")
        )
        // The artist alone is any of theirs, before a song that only has their name in it.
        assertEquals(
            listOf("Idol" to "YOASOBI", "夜に駆ける" to "YOASOBI", "Yoasobi Night" to "Band"),
            foundTitles("YOASOBI", "Yoasobi Night" to "Band", "Idol" to "YOASOBI", "夜に駆ける" to "YOASOBI")
        )
        // As Deezer answered on the phone: covers naming the artist in their names first.
        assertEquals(
            listOf("アイドル" to "YOASOBI", "Idol Yoasobi Instrumental アイドル - Oshi no Ko" to "Bluee", "Idol (Yoasobi)" to "Noctave"),
            foundTitles("Idol YOASOBI", "Idol Yoasobi Instrumental アイドル - Oshi no Ko" to "Bluee", "Idol (Yoasobi)" to "Noctave", "アイドル" to "YOASOBI")
        )
        // An artist of two words, typed in full.
        assertEquals(
            listOf("感電" to "Kenshi Yonezu", "Kanden Kenshi" to "Band"),
            foundTitles("Kanden Kenshi Yonezu", "Kanden Kenshi" to "Band", "感電" to "Kenshi Yonezu")
        )
    }

    @Test
    fun aSongSaidInPinyinStillLeadsTheArtistTyped() {
        fake.handler = { request: Request ->
            val body = when {
                request.url.queryParameter("country") == "HK" -> jayChou
                request.url.host == "api.deezer.com" -> deezer("晴天 (Live)" to "Jay Chou", "晴天" to "Jay Chou")
                else -> """{"results":[]}"""
            }
            FakeSpotify.html(request, body)
        }
        assertEquals(
            listOf("晴天" to "周杰倫", "晴天" to "Jay Chou", "晴天 (Live)" to "Jay Chou"),
            found("qing tian jay chou").map { it.title to it.artist }
        )
    }

    @Test
    fun aSongWhoseOwnNameUsesThoseWordsStaysFirst() {
        // The word is the song's name, so the row is that song.
        assertEquals("Piano Man" to "Billy Joel", foundTitles("Piano Man", "Piano Man" to "Billy Joel", "Other" to "Band").first())
        assertEquals("Live and Let Die" to "Paul McCartney", foundTitles("Live and Let Die", "Live and Let Die" to "Paul McCartney", "Other" to "Band").first())
        assertEquals("Karaoke" to "Band", foundTitles("Karaoke", "Karaoke" to "Band", "Other" to "Person").first())
        assertEquals("Remake" to "Band", foundTitles("Remake", "Remake" to "Band", "Other" to "Person").first())
    }

    @Test
    fun aLatinSearchStillLeadsWithTheSameSong() {
        respond(
            deezer(
                "Lemon Kenshi Yonezu (Karaoke)" to "Someone",
                "Lemon" to "Kenshi Yonezu"
            ),
            """{"results":[{"trackName":"Yesterday","artistName":"The Beatles"}]}"""
        )
        assertEquals(
            listOf(
                "Lemon" to "Kenshi Yonezu",
                "Yesterday" to "The Beatles",
                "Lemon Kenshi Yonezu (Karaoke)" to "Someone"
            ),
            found("Lemon Kenshi Yonezu").map { it.title to it.artist }
        )
    }

    private fun foundTitles(query: String, vararg rows: Pair<String, String>) =
        run {
            respond(deezer(*rows))
            found(query).map { it.title to it.artist }
        }
}
