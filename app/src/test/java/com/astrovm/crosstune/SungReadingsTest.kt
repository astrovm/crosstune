package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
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
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class SungReadingsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeSpotify()
    private val song = MusicMetadata("夜の都会 ～Night Town～", "Band")
    private val lines = listOf("都会の夜が", "Oh yeah", "存在を知って", "星が光る")

    private fun read(lines: List<String> = this.lines) = Readings.of(lines, Script.JAPANESE)

    private fun ask(cache: LookupCache? = null, song: MusicMetadata = this.song, lines: List<String> = this.lines) =
        runBlocking { SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read(lines)) }

    /** UtaTen's search, with [rows] of page to singer, and its pages, by their address. */
    private fun site(rows: List<Pair<String, String>>, pages: Map<String, String>, failing: Boolean = false): (Request) -> Response = { request ->
        if (failing) throw IOException("offline")
        when (request.url.encodedPath) {
            // As UtaTen does, it answers a search with nothing unless it says it came from its own pages.
            "/search" -> FakeSpotify.html(request, if (request.header("Referer") == "https://utaten.com/") search(rows) else "")
            in pages.keys -> FakeSpotify.html(request, pages.getValue(request.url.encodedPath))
            else -> FakeSpotify.html(request, "", code = 404)
        }
    }

    /** Its search's answer: a row for each of [rows], or, with none, that it found no words, as it says so. */
    private fun search(rows: List<Pair<String, String>>) = if (rows.isEmpty()) {
        """<section class="contentBox"><div class="contentBox__body"><p class="noItem">ごめんなさい。歌詞が見つかりませんでした。<br /></p></div></section>"""
    } else {
        """<table class="searchResult artistLyricList">""" + rows.joinToString("") { (page, by) ->
            """<tr><td><p class="searchResult__title"><a href="$page">Song</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">$by</a></p></td></tr>"""
        } + "</table>"
    }

    /** A kanji with its kana, as UtaTen writes it: the reading's tag has an attribute of its own. */
    private fun ruby(kanji: String, kana: String) = """<span class="ruby"><span class="rb">$kanji</span><span class="rt" data-nosnippet>$kana</span></span>"""

    /** A song's page as UtaTen writes it: kana over the kanji, typed by someone, so not quite as ours are. */
    private val page = """<html><div class="lyricBody"><div class="medium"><div class="hiragana" >
        ${ruby("都会", "まち")}のよるが<br />
        <br />
        OH YEAH<br />
        ${ruby("存在", "こと")}を${ruby("知", "し")}って &amp; <br />
        ${ruby("星", "ほし")}が${ruby("光", "ひか")}る${ruby("夜", "よる")}<br />
        </div><div class="romaji">machi</div></div></div></html>"""

    @Test
    fun guestCreditCannotOutrankTheSingersReadings() {
        val other = "/lyric/zz0002/"
        val lead = "/lyric/ab0001/"
        fake.handler = site(listOf(other to "Lantern Band", lead to "Corvo"), mapOf(other to page, lead to page))
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in checkNotNull(ask(song = song.copy(artist = "Corvo feat. Lantern"))))
        assertTrue(fake.requestedUrls.none { other in it })
    }

    @Test
    fun aCreditWithNoLettersCanStillSupplyTheSingersReadings() {
        val unknown = "/lyric/ab0001/"
        val other = "/lyric/zz0002/"
        fake.handler = site(listOf(other to "Other", unknown to "!!!"), mapOf(other to page, unknown to page))
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in checkNotNull(ask()))
        assertTrue(fake.requestedUrls.none { other in it })
    }

    @Test
    fun aSongsPageIsReadLineByLineEachKanjiWithItsKana() {
        val theirs = SungReadings.linesOf(page)
        assertEquals(4, theirs.size)
        assertEquals(listOf(Ruby("都会", "まち"), Ruby("のよるが")), theirs[0])
        assertEquals(listOf(Ruby("OH YEAH")), theirs[1])
        // As it shows, its marks written out.
        assertEquals(listOf(Ruby("存在", "こと"), Ruby("を"), Ruby("知", "し"), Ruby("って &")), theirs[2])
        // A page without the words has none.
        assertEquals(emptyList<List<Ruby>>(), SungReadings.linesOf("<html>Not found</html>"))
    }

    @Test
    fun aReadingsTagIsReadWithAttributesOrNoneAndOneThatNeverEndsGivesNothingMore() {
        val bare = """<span class="ruby"><span class="rb">夜</span><span class="rt">よる</span></span>"""
        val two = """<span class="ruby"><span class="rb">星</span><span class="rt" data-nosnippet lang="ja">ほし</span></span>"""
        val there = """<div class="hiragana" >$bare${ruby("光", "ひか")}る$two<br />${ruby("月", "つき")}<span class="ruby"><span class="rb">空</span><span class="rt"</div>"""
        val theirs = SungReadings.linesOf(there)
        assertEquals(listOf(Ruby("夜", "よる"), Ruby("光", "ひか"), Ruby("る"), Ruby("星", "ほし")), theirs[0])
        // A tag cut off before its end gives no reading, and the reading before it stays.
        assertEquals(Ruby("月", "つき"), theirs[1].first())
        assertEquals(listOf("つき"), theirs[1].mapNotNull { it.reading })
    }

    @Test
    fun eachLineTakesTheReadingsOfTheLineMostLikeItThere() {
        val fixes = SungReadings.matched(lines, read(), SungReadings.linesOf(page))
        // 都会の夜が is written otherwise there, のよるが, but reads alike; the kanji it has are taken.
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in fixes)
        assertTrue(ReadingFix(2, "存在", "こと", Reader.SUNG) in fixes)
        assertTrue(ReadingFix(3, "光", "ひか", Reader.SUNG) in fixes)
        // Only kanji in the line, each in its own line.
        assertTrue(fixes.none { it.line == 1 })
        assertTrue(fixes.none { it.line == 3 && it.kanji == "夜" })
        // A line like none there takes nothing.
        assertEquals(emptyList<ReadingFix>(), SungReadings.matched(listOf("全然違う言葉"), read(listOf("全然違う言葉")), SungReadings.linesOf(page)))
        // Written in kana there, 星が光る is alike only as it's read, and still takes the kanji it has.
        val asRead = SungReadings.linesOf("""<div class="hiragana" >${ruby("星", "ほし")}がひかる<br /></div>""")
        assertEquals(listOf(ReadingFix(0, "星", "ほし", Reader.SUNG)), SungReadings.matched(listOf("星が光る"), read(listOf("星が光る")), asRead))
    }

    @Test
    fun linesJustAsAlikeAsNeededTakeTheirReadings() {
        // Two pairs of letters of ten shared: exactly as alike as needed. One more letter there, and a little less.
        val ours = listOf("星abxyz")
        val alike = SungReadings.linesOf("""<div class="hiragana" >${ruby("星", "ほし")}abcde<br /></div>""")
        assertEquals(SungReadings.ALIKE, SungReadings.alike("星abxyz", "星abcde"), 0.0)
        assertEquals(listOf(ReadingFix(0, "星", "ほし", Reader.SUNG)), SungReadings.matched(ours, emptyList(), alike))
        val less = SungReadings.linesOf("""<div class="hiragana" >${ruby("星", "ほし")}abcdef<br /></div>""")
        assertEquals(emptyList<ReadingFix>(), SungReadings.matched(ours, emptyList(), less))
    }

    @Test
    fun linesAreAsAlikeAsThePairsOfLettersTheyShare() {
        assertEquals(1.0, SungReadings.alike("まちのよる", "まちのよる"), 0.0)
        assertEquals(0.0, SungReadings.alike("まちのよる", "ほしがひかる"), 0.0)
        assertEquals(0.5, SungReadings.alike("abcd", "abxy"), 0.2)
        // One letter has no pairs: alike only when it's the same.
        assertEquals(1.0, SungReadings.alike("a", "a"), 0.0)
        assertEquals(0.0, SungReadings.alike("a", "b"), 0.0)
        assertEquals(0.0, SungReadings.alike("", ""), 0.0)
    }

    @Test
    fun theSongIsLookedUpByItsSingerAndItsPageReadOnceThenKept() {
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        val cache = LookupCache(File(folder.root, "sung.json"), Dispatchers.Unconfined)
        val fixes = checkNotNull(ask(cache)) { "Expected ask(cache) to be non-null" }
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in fixes)
        val search = fake.requestedUrls.first().toHttpUrl()
        assertEquals("utaten.com", search.host)
        assertEquals("Band", search.queryParameter("artist_name"))
        assertEquals("夜の都会 ～Night Town～", search.queryParameter("title"))
        assertTrue(fake.requestHeaders.any { (name, value) -> name == "User-Agent" && value == SungReadings.BROWSER })
        // As a computer: a phone is sent pages laid out otherwise.
        assertFalse("Mobile" in SungReadings.BROWSER || "Android" in SungReadings.BROWSER)
        // Asked again, it's kept.
        val asked = fake.requestedUrls.size
        assertEquals(fixes, ask(LookupCache(File(folder.root, "sung.json"), Dispatchers.Unconfined)))
        assertEquals(asked, fake.requestedUrls.size)
    }

    @Test
    fun aSongNamedTwiceIsLookedUpByEachNameAndTheSingersPageFirst() {
        val other = """<div class="hiragana" >${ruby("雨", "あめ")}が<br /></div>"""
        fake.handler = { request ->
            val title = request.url.queryParameter("title")
            when {
                request.url.encodedPath == "/search" && title == "Night Town" ->
                    FakeSpotify.html(request, search(listOf("/lyric/zz0002/" to "Someone Else", "/lyric/ab0001/" to "Band")))
                request.url.encodedPath == "/search" -> FakeSpotify.html(request, search(emptyList()))
                request.url.encodedPath == "/lyric/ab0001/" -> FakeSpotify.html(request, page)
                else -> FakeSpotify.html(request, other)
            }
        }
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in checkNotNull(ask()) { "Expected ask() to be non-null" })
        assertTrue(fake.requestedUrls.any { "title=Night%20Town" in it })
        // The singer's own, though listed second.
        assertTrue(fake.requestedUrls.none { "/lyric/zz0002/" in it })
    }

    @Test
    fun aSongIsLookedUpWithoutItsExclamationMarkAsTheSiteMayWriteItOtherwise() {
        // UtaTen writes ！ where the song's name has !, and finds nothing by the one it doesn't write.
        fake.handler = { request ->
            when {
                request.url.encodedPath == "/search" && request.url.queryParameter("title") == "夜の都会" ->
                    FakeSpotify.html(request, search(listOf("/lyric/ab0001/" to "Band")))
                request.url.encodedPath == "/search" -> FakeSpotify.html(request, search(emptyList()))
                else -> FakeSpotify.html(request, page)
            }
        }
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in ask(song = MusicMetadata("夜の都会!", "Band")).orEmpty())
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in ask(song = MusicMetadata("夜の都会？", "Band")).orEmpty())
        // A title that is only the mark is not looked up as a blank name.
        fake.requestedUrls.clear()
        assertEquals(emptyList<ReadingFix>(), ask(song = MusicMetadata("!", "Band")))
        assertTrue(fake.requestedUrls.none { it.toHttpUrl().queryParameter("title").isNullOrEmpty() })
    }

    @Test
    fun anotherSongsPageGivesNoReadings() {
        val other = """<div class="hiragana" >${ruby("雨", "あめ")}が${ruby("降", "ふ")}る<br />${ruby("風", "かぜ")}<br /></div>"""
        fake.handler = site(listOf("/lyric/a1/" to "Band", "/lyric/a2/" to "Band", "/lyric/a3/" to "Band", "/lyric/a4/" to "Band"), mapOf("/lyric/a1/" to other, "/lyric/a2/" to other, "/lyric/a3/" to other, "/lyric/a4/" to other))
        assertEquals(emptyList<ReadingFix>(), ask())
        // At most a few pages are read.
        assertEquals(SungReadings.MAX_PAGES, fake.requestedUrls.count { "/lyric/" in it })
    }

    @Test
    fun aPageWithTooFewLinesLikeOursIsntThisSong() {
        // One line of four alike: another song that shares it.
        val other = """<div class="hiragana" >${ruby("星", "ほし")}が${ruby("光", "ひか")}る<br /></div>"""
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to other))
        assertEquals(emptyList<ReadingFix>(), ask(lines = listOf("都会の夜が", "存在を知って", "星が光る", "雨が降る")))
    }

    @Test
    fun aPageLikeOursInPartIsPassedOverForOneLikeItEnough() {
        val ours = listOf("都会の夜が", "存在を知って", "星が光る", "雨が降る")
        val part = """<div class="hiragana" >${ruby("星", "ほし")}が${ruby("光", "ひか")}る<br /></div>"""
        val enough = """<div class="hiragana" >${ruby("都会", "まち")}のよるが<br />${ruby("存在", "こと")}を${ruby("知", "し")}って<br /></div>"""
        val rows = listOf("/lyric/a1/" to "Band", "/lyric/a2/" to "Band", "/lyric/a3/" to "Band", "/lyric/a4/" to "Band")
        fake.handler = site(rows, mapOf("/lyric/a1/" to part, "/lyric/a2/" to enough, "/lyric/a3/" to enough))
        // Two lines of four alike: it's this song, its readings alone, and no page after it is read.
        val expected = listOf(ReadingFix(0, "都会", "まち", Reader.SUNG), ReadingFix(1, "存在", "こと", Reader.SUNG), ReadingFix(1, "知", "し", Reader.SUNG))
        assertEquals(expected, ask(lines = ours))
        assertEquals(listOf("/lyric/a1/", "/lyric/a2/"), fake.requestedUrls.filter { "/lyric/" in it }.map { it.toHttpUrl().encodedPath })
        // As many pages as are read, each alike in part: it isn't there.
        fake.requestedUrls.clear()
        fake.handler = site(rows, rows.associate { (page, _) -> page to part })
        assertEquals(emptyList<ReadingFix>(), ask(lines = ours))
        assertEquals(SungReadings.MAX_PAGES, fake.requestedUrls.count { "/lyric/" in it })
    }

    @Test
    fun aSongNotThereHasNoneAndOneWithoutKanjiIsntLookedUp() {
        fake.handler = site(emptyList(), emptyMap())
        assertEquals(emptyList<ReadingFix>(), ask())
        fake.requestedUrls.clear()
        assertEquals(emptyList<ReadingFix>(), ask(lines = listOf("ラララ", "Oh yeah")))
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun withoutAnAnswerItSaysNothingAndKeepsNothing() {
        val cache = LookupCache(File(folder.root, "sung.json"), Dispatchers.Unconfined)
        fake.handler = site(emptyList(), emptyMap(), failing = true)
        assertNull(ask(cache))
        // A page that won't open is no answer either.
        fake.handler = site(listOf("/lyric/gone/" to "Band"), emptyMap())
        assertNull(ask(cache))
        // Kept from before, but kept wrong, it's asked again.
        runBlocking { cache.put("utaten|${SungReadings.CACHE_VERSION}|${SongNames.normalize(song.title)}|${SongNames.normalize(song.artist)}|${lines.hashCode()}", "not json") }
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in checkNotNull(ask(cache)) { "Expected ask(cache) to be non-null" })
    }

    @Test
    fun aPageUtaTenDoesntWriteIsNoAnswerNotASongItHasNoneFor() {
        val cache = LookupCache(File(folder.root, "sung.json"), Dispatchers.Unconfined)
        // A search answered with a page that's neither its results nor its "none found", one asking whether it's a person, say.
        val elsewhere = "<html><body>Just a moment...</body></html>"
        fake.handler = { request -> FakeSpotify.html(request, elsewhere) }
        assertNull(ask(cache))
        // The song found, but its page without the words.
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to elsewhere))
        assertNull(ask(cache))
        // Neither was kept as none: once it answers, it's asked again.
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in checkNotNull(ask(cache)) { "Expected ask(cache) to be non-null" })
    }

    @Test
    fun failuresAreAskedAgainWithAFreshCacheAndCanRecover() {
        val elsewhere = "<html><body>Just a moment...</body></html>"
        val cases = listOf(
            site(emptyList(), emptyMap(), failing = true) to 1,
            { request: Request -> FakeSpotify.html(request, elsewhere) } to 1,
            site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to elsewhere)) to 2
        )
        cases.forEachIndexed { index, (failure, requests) ->
            val disk = File(folder.root, "failure-$index.json")
            fun fresh() = LookupCache(disk, Dispatchers.Unconfined)
            fake.handler = failure
            fake.requestedUrls.clear()
            assertNull(ask(fresh()))
            assertEquals(requests, fake.requestedUrls.size)
            assertNull(ask(fresh()))
            assertEquals(requests * 2, fake.requestedUrls.size)
            fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
            assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in checkNotNull(ask(fresh())) { "Expected ask(fresh()) to be non-null" })
            assertEquals(requests * 2 + 2, fake.requestedUrls.size)
        }
    }

    @Test
    fun linesWithNoReadingFromTheDictionaryAreMatchedAsWrittenAndAPageWithNoLinesGivesNothing() {
        val theirs = SungReadings.linesOf(page)
        // The dictionary read fewer lines than there are: the rest are compared as written.
        val fixes = SungReadings.matched(lines, read(lines.take(1)), theirs)
        assertTrue(ReadingFix(2, "存在", "こと", Reader.SUNG) in fixes)
        assertEquals(emptyList<ReadingFix>(), SungReadings.matched(lines, read(), emptyList()))
    }

    /** The key a phone on cache version [version] kept this song's readings under. */
    private fun key(version: Int) = "utaten|$version|${SongNames.normalize(song.title)}|${SongNames.normalize(song.artist)}|${lines.hashCode()}"

    @Test
    fun readingsKeptByVersionThreeAreStillUsedAndNothingIsAsked() = runBlocking {
        val cache = LookupCache(File(folder.root, "sung.json"), Dispatchers.Unconfined)
        // Version 3, pinned for a song kept offline: the readings are real, and the key names that version.
        cache.put(key(3), """[[0,"都会","まち"]]""")
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        val fixes = SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read())
        assertEquals(fake.requestedUrls.toString(), emptyList<String>(), fake.requestedUrls)
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in fixes.orEmpty())
    }

    @Test
    fun aNoneKeptByVersionThreeOrFourIsAskedAgainAndKeptAsThisVersion() = runBlocking {
        // Version 3 took a page UtaTen doesn't write as none, and version 4 a page whose reading's tag had an attribute.
        // Each is asked again.
        for (version in 3..4) {
            val cache = LookupCache(File(folder.root, "sung-none-$version.json"), Dispatchers.Unconfined)
            cache.put(key(version), "[]")
            fake.requestedUrls.clear()
            fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
            val fixes = SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read())
            assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in fixes.orEmpty())
            assertTrue(fake.requestedUrls.any { "utaten.com" in it })
            fake.requestedUrls.clear()
            assertEquals(fixes, SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read()))
            assertEquals(emptyList<String>(), fake.requestedUrls)
        }
    }

    @Test
    fun readingsKeptByVersionFourAreStillUsedBeforeVersionThreesAndNothingIsAsked() = runBlocking {
        val cache = LookupCache(File(folder.root, "sung-four.json"), Dispatchers.Unconfined)
        cache.put(key(3), """[[0,"都会","とかい"]]""")
        cache.put(key(4), """[[0,"都会","まち"]]""")
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        val fixes = SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read())
        assertEquals(fake.requestedUrls.toString(), emptyList<String>(), fake.requestedUrls)
        assertEquals(listOf(ReadingFix(0, "都会", "まち", Reader.SUNG)), fixes)
    }

    @Test
    fun thisVersionsAnswerIsUsedBeforeAnEarlierOnesReadingsEvenWhenItIsNone() = runBlocking {
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        val answers = listOf("[]" to emptyList<ReadingFix>(), """[[0,"都会","まち"]]""" to listOf(ReadingFix(0, "都会", "まち", Reader.SUNG)))
        answers.forEachIndexed { index, (answer, readings) ->
            val cache = LookupCache(File(folder.root, "sung-this-$index.json"), Dispatchers.Unconfined)
            cache.put(key(SungReadings.CACHE_VERSION - 1), """[[0,"都会","とかい"]]""")
            cache.put(key(SungReadings.CACHE_VERSION), answer)
            assertEquals(readings, SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read()))
        }
        assertEquals(fake.requestedUrls.toString(), emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun readingsKeptBeforeVersionThreeAreAskedAgain() = runBlocking {
        val cache = LookupCache(File(folder.root, "sung-two.json"), Dispatchers.Unconfined)
        // When a song is read, what versions 1 and 2 kept is asked again. Only saved lines still use it.
        cache.put(key(2), """[[0,"都会","とかい"]]""")
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        val fixes = SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read()).orEmpty()
        assertTrue(fake.requestedUrls.any { "utaten.com" in it })
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in fixes)
        assertFalse(ReadingFix(0, "都会", "とかい", Reader.SUNG) in fixes)
    }

    @Test
    fun anEarlierNoneIsOnlyLookedAtAndTheAnswerUsedCountsAsUsed() = runBlocking {
        val earlier = key(SungReadings.CACHE_VERSION - 1)
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        // The none passed over was only looked at: it stays the longest unused, as it would not once read as used.
        val passed = LookupCache(File(folder.root, "sung-passed.json"), Dispatchers.Unconfined)
        passed.put(earlier, "[]")
        passed.put("other", "[]")
        SungReadings(fake.client(), passed, Dispatchers.Unconfined).of(song, lines, read())
        assertEquals(listOf(earlier, "other", key(SungReadings.CACHE_VERSION)), passed.entries().map { it.first })
        // The readings used are read as used: they're the newest now.
        val used = LookupCache(File(folder.root, "sung-used.json"), Dispatchers.Unconfined)
        used.put(earlier, """[[0,"都会","まち"]]""")
        used.put("other", "[]")
        SungReadings(fake.client(), used, Dispatchers.Unconfined).of(song, lines, read())
        assertEquals(listOf("other", earlier), used.entries().map { it.first })
    }

    @Test
    fun aReadingOfOnlySpacesOrNothingIsNone() {
        val theirs = SungReadings.linesOf("""<div class="hiragana" >${ruby("星", " ")}が${ruby("光", "")}る<br /></div>""")
        assertEquals(listOf(listOf(Ruby("星"), Ruby("が"), Ruby("光"), Ruby("る"))), theirs)
    }

    @Test
    fun oneMatchedLineInThreeIsEnoughToKeep() = runBlocking {
        // Exactly a third of the kanji lines. One fewer, and the page is not this song.
        val few = listOf("都会の夜", "別の言葉", "違う文です")
        val one = """<div class="hiragana" >${ruby("都会", "まち")}のよる<br /></div>"""
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to one))
        val fixes = SungReadings(fake.client(), null, Dispatchers.Unconfined).of(song, few, read(few))
        assertEquals(listOf(ReadingFix(0, "都会", "まち", Reader.SUNG)), fixes)
    }

    @Test
    fun nothingIsAskedWhenReadingsAreAlreadyUnwanted() = runBlocking {
        val cache = LookupCache(File(folder.root, "sung-off.json"), Dispatchers.Unconfined)
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        assertNull(SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read()) { false })
        assertEquals(emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun theSongsPageIsNotOpenedOnceReadingsAreNoLongerWanted() = runBlocking {
        val cache = LookupCache(File(folder.root, "sung-stop.json"), Dispatchers.Unconfined)
        var wanted = true
        fake.handler = { request ->
            // The search has left. Readings are turned off before the song's page is opened.
            if (request.url.encodedPath == "/search") wanted = false
            site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))(request)
        }
        assertNull(SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read()) { wanted })
        assertEquals(fake.requestedUrls.toString(), 1, fake.requestedUrls.size)
        assertTrue(fake.requestedUrls.single().contains("/search"))
        assertFalse(File(folder.root, "sung-stop.json").let { it.isFile && "utaten|${SungReadings.CACHE_VERSION}|" in it.readText() })
    }

    @Test
    fun noneForASongIsNotKeptOnceReadingsAreNoLongerWanted() = runBlocking {
        val cache = LookupCache(File(folder.root, "sung-none-off.json"), Dispatchers.Unconfined)
        var calls = 0
        // No kanji, so nothing is asked. Turned off after the lookup started, its "none" is not kept.
        val plain = listOf("oh yeah")
        assertNull(SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, plain, read(plain)) { ++calls == 1 })
        assertEquals(emptyList<String>(), fake.requestedUrls)
        assertFalse(File(folder.root, "sung-none-off.json").let { it.isFile && "utaten|" in it.readText() })
    }

    @Test
    fun anAnswerThatArrivesAfterReadingsAreTurnedOffIsNotKept() = runBlocking {
        val cache = LookupCache(File(folder.root, "sung-late.json"), Dispatchers.Unconfined)
        var wanted = true
        fake.handler = { request ->
            // The page has been asked. Turned off before its readings can be kept.
            if (request.url.encodedPath != "/search") wanted = false
            site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))(request)
        }
        assertNull(SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read()) { wanted })
        assertFalse(File(folder.root, "sung-late.json").let { it.isFile && "utaten|${SungReadings.CACHE_VERSION}|" in it.readText() })
        wanted = true
        fake.requestedUrls.clear()
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in checkNotNull(SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read())) { "Expected SungReadings(fake.client(), cache, Dispatchers.Unconfined).of(song, lines, read()) to be non-null" })
        assertTrue(fake.requestedUrls.any { "utaten.com" in it })
    }

    @Test
    fun onlyKanjiOfTheLineWithAReadingThereAreTaken() {
        val there = """<div class="hiragana" >${ruby("", "ひ")}${ruby("星", "ほし")}が${ruby("ラ", "ら")}${ruby("月", "つき")}<br /></div>"""
        // A ruby with nothing under it, one over kana, and kanji the line doesn't have, give nothing; the plain "が" has no reading.
        val parts = SungReadings.linesOf(there).single()
        assertEquals(listOf(Ruby("", "ひ"), Ruby("星", "ほし"), Ruby("が"), Ruby("ラ", "ら"), Ruby("月", "つき")), parts)
        val fixes = SungReadings.matched(listOf("星がラ"), read(listOf("星がラ")), listOf(parts))
        assertEquals(listOf(ReadingFix(0, "星", "ほし", Reader.SUNG)), fixes)
    }

    @Test
    fun eachTitleIsSearchedWithTheSingerBeforeDroppingTheSingerAndBlankArtistIsSearchedOnce() {
        val wink = MusicMetadata("愛が止まらない ～TURN IT INTO LOVE～", "Wink")
        val winkLines = listOf("彼女の存在なら 初めから百も承知よ", "都会のりんかくが 葡萄色に変わるまでに", "あなたに本気を 感染したい")
        val winkPage = """<div class="hiragana" >
            ${ruby("彼女", "かのじょ")}の${ruby("存在", "こと")}なら ${ruby("初", "はじ")}めから${ruby("百", "ひゃく")}も${ruby("承知", "しょうち")}よ<br />
            ${ruby("都会", "まち")}のりんかくが ${ruby("葡萄色", "ぶどういろ")}に${ruby("変", "か")}わるまでに<br />
            あなたに${ruby("本気", "ほんき")}を${ruby("感染", "うつ")}したい<br />
            </div>"""
        fake.handler = { request ->
            when {
                request.url.encodedPath == "/search" && request.url.queryParameter("title") == "愛が止まらない" &&
                    request.url.queryParameter("artist_name") == "Wink" ->
                    FakeSpotify.html(request, search(listOf("/lyric/ya15052139/" to "Wink")))
                request.url.encodedPath == "/search" -> FakeSpotify.html(request, search(emptyList()))
                request.url.encodedPath == "/lyric/ya15052139/" -> FakeSpotify.html(request, winkPage)
                else -> FakeSpotify.html(request, "", code = 404)
            }
        }
        val read = read(winkLines)
        val fixes = checkNotNull(ask(song = wink, lines = winkLines)) { "Expected UtaTen readings for Wink" }
        assertTrue(ReadingFix(0, "存在", "こと", Reader.SUNG) in fixes)
        assertTrue(ReadingFix(1, "都会", "まち", Reader.SUNG) in fixes)
        assertTrue(ReadingFix(2, "感染", "うつ", Reader.SUNG) in fixes)
        val shown = Readings.corrected(read, fixes)
        assertTrue(shown[1].reading.startsWith("まちの"))
        assertTrue(shown[1].romanized.startsWith("machi no"))
        // Shorter title with the singer is tried before dropping the singer on the full title.
        val searches = fake.requestedUrls.filter { "/search" in it }.map { it.toHttpUrl() }
        assertEquals(
            listOf("愛が止まらない ～TURN IT INTO LOVE～" to "Wink", "愛が止まらない" to "Wink"),
            searches.map { it.queryParameter("title") to it.queryParameter("artist_name") }
        )
        // A song with no artist does not ask UtaTen twice for the same title.
        fake.requestedUrls.clear()
        fake.handler = site(emptyList(), emptyMap())
        assertEquals(emptyList<ReadingFix>(), ask(song = MusicMetadata("夜の都会", ""), lines = listOf("都会の夜が")))
        assertEquals(1, fake.requestedUrls.size)
        // When every search with the singer misses, it falls back to searching without the singer.
        fake.requestedUrls.clear()
        fake.handler = { request ->
            val artist = request.url.queryParameter("artist_name")
            when {
                request.url.encodedPath == "/search" && artist == "" && request.url.queryParameter("title") == "愛が止まらない" ->
                    FakeSpotify.html(request, search(listOf("/lyric/ya15052139/" to "Someone Else")))
                request.url.encodedPath == "/search" -> FakeSpotify.html(request, search(emptyList()))
                request.url.encodedPath == "/lyric/ya15052139/" -> FakeSpotify.html(request, winkPage)
                else -> FakeSpotify.html(request, "", code = 404)
            }
        }
        assertTrue(ReadingFix(1, "都会", "まち", Reader.SUNG) in checkNotNull(ask(song = wink, lines = winkLines)) { "Expected fallback UtaTen readings" })
        val fallbackSearches = fake.requestedUrls.filter { "/search" in it }.map { it.toHttpUrl() }
        assertEquals(
            listOf(
                "愛が止まらない ～TURN IT INTO LOVE～" to "Wink",
                "愛が止まらない" to "Wink",
                "TURN IT INTO LOVE" to "Wink",
                "愛が止まらない ～TURN IT INTO LOVE～" to "",
                "愛が止まらない" to "",
            ),
            fallbackSearches.map { it.queryParameter("title") to it.queryParameter("artist_name") }
        )
    }

    @Test
    fun aPageWithKanjiAndNoParsedRubiesIsTreatedAsAFailureNotCachedAsNone() {
        val cache = LookupCache(File(folder.root, "sung-markup-changed.json"), Dispatchers.Unconfined)
        // Simulates UtaTen changing its ruby markup so <div class="hiragana"> has kanji but rubies() reads none.
        val changedMarkup = """<div class="hiragana" ><span class="ruby"><span class="rb">都会</span><span class="rt-v2">まち</span></span>のよるが<br /></div>"""
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to changedMarkup))
        assertNull(ask(cache))
        assertFalse(File(folder.root, "sung-markup-changed.json").let { it.isFile && "utaten|${SungReadings.CACHE_VERSION}|" in it.readText() })
        // An empty <div class="hiragana"></div> (for example, lyrics moved to client-side JS) is also a failure, not cached as none.
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to """<div class="hiragana" >   </div>"""))
        assertNull(ask(cache))
        assertFalse(File(folder.root, "sung-markup-changed.json").let { it.isFile && "utaten|${SungReadings.CACHE_VERSION}|" in it.readText() })
        // Once markup is parsed again, the song recovers without needing a cache version bump.
        fake.handler = site(listOf("/lyric/ab0001/" to "Band"), mapOf("/lyric/ab0001/" to page))
        assertTrue(ReadingFix(0, "都会", "まち", Reader.SUNG) in checkNotNull(ask(cache)) { "Expected recovery after markup failure" })
        // A kanji-free page (all Latin or kana) is another song, not a broken ruby page.
        val noKanji = """<div class="hiragana" >OH YEAH<br />ラララ<br /></div>"""
        fake.handler = site(listOf("/lyric/en0001/" to "Band"), mapOf("/lyric/en0001/" to noKanji))
        assertEquals(emptyList<ReadingFix>(), ask())
    }

    @Test
    fun utaTenClientAllowsSlowResponsesBeyondOkHttpsDefaultTenSeconds() {
        val tuned = SungReadings.clientFor(httpClient())
        assertTrue("Expected connectTimeout >= ${SungReadings.REQUEST_TIMEOUT_MS}", tuned.connectTimeoutMillis >= SungReadings.REQUEST_TIMEOUT_MS)
        assertTrue("Expected readTimeout >= ${SungReadings.REQUEST_TIMEOUT_MS}", tuned.readTimeoutMillis >= SungReadings.REQUEST_TIMEOUT_MS)
        assertTrue("Expected callTimeout >= ${SungReadings.REQUEST_TIMEOUT_MS}", tuned.callTimeoutMillis >= SungReadings.REQUEST_TIMEOUT_MS)
        assertTrue("Expected total TIMEOUT_MS >= ${SungReadings.REQUEST_TIMEOUT_MS * 2}", SungReadings.TIMEOUT_MS >= SungReadings.REQUEST_TIMEOUT_MS * 2)
    }
}
