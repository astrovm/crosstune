package com.astrovm.crosstune

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A kept line read again as its song's words read now, keeping what UtaTen, ChatGPT or the user put right in it
 * where it was put right: by where it is in the line, not by its text, which may be there twice.
 */
@RunWith(RobolectricTestRunner::class)
class SavedLinesRereadTest {

    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("reread-test", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
    }

    /** [text] kept as [parts] read it, by an older dictionary than this version's. */
    private fun kept(text: String, vararg parts: Ruby) =
        SavedLine(text, reading = parts.joinToString("") { it.reading ?: it.text }, title = "Demo", artist = "Band", ruby = parts.toList(), readWith = 3)

    /** [line] as the dictionary reads it now. */
    private fun now(line: SavedLine) = line.readBy(Readings.of(listOf(line.text), Script.JAPANESE).single())

    /** Its kanji, each with what it reads and what put that right. */
    private fun SavedLine.read() = ruby.orEmpty().filter { it.reading != null }

    @Test
    fun aWordPutRightWhereItsSungTheSecondTimeStaysThereAndTheFirstIsTheDictionarys() {
        val line = kept(
            "都会の夜と都会の朝",
            Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よる"), Ruby("と"), Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("朝", "あさ")
        )
        val again = line.rereadAs(now(line), Script.JAPANESE)
        assertEquals(listOf(Ruby("都会", "とかい"), Ruby("夜", "よる"), Ruby("都会", "まち", Reader.SUNG), Ruby("朝", "あさ")), again.read())
        assertEquals("とかいのよるとまちのあさ", again.reading)
        assertEquals("tokai no yoru to machi no asa", again.romanized)
    }

    @Test
    fun aSavedReadingAfterJoinedKanaAndAPriceStaysOnTheSecondWord() {
        fun check() {
            val line = kept(
                "夜のﾊﾟﾝは１，２３４．５円の夜",
                Ruby("夜", "よる"), Ruby("のﾊﾟﾝは１，２３４．５"), Ruby("円", "えん"), Ruby("の"), Ruby("夜", "よ", Reader.USER)
            )
            val again = line.rereadAs(now(line), Script.JAPANESE)
            val parts = again.ruby.orEmpty()
            assertEquals(line.text, parts.joinToString("") { it.text })
            assertEquals(listOf(Ruby("夜", "よる"), Ruby("円", "えん"), Ruby("夜", "よ", Reader.USER)), again.read())
            val words = Readings.asShown(Readings.words(line.text, Script.JAPANESE), parts)
            assertEquals(listOf("yoru", "yo"), words.filter { it.text == "夜" }.map { it.romanized })
            assertEquals("1234.5円", words.single { it.text == "１，２３４．５円" }.lookup)
            assertTrue(again.romanized.orEmpty().contains("pan wa 1,234．5en"))
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun kanjiPutRightOneByOneThatTheDictionaryNowReadsAsOneWordKeepTheirReadings() {
        val line = kept("三本の花", Ruby("三", "さん", Reader.SUNG), Ruby("本", "もと", Reader.SUNG), Ruby("の"), Ruby("花", "はな"))
        // The dictionary reads 三本 as one word, さんぼん, now: it can't take one of the two, so both stay as they were put right.
        assertEquals(Ruby("三本", "さんぼん"), now(line).read().first())
        val again = line.rereadAs(now(line), Script.JAPANESE)
        assertEquals(listOf(Ruby("三", "さん", Reader.SUNG), Ruby("本", "もと", Reader.SUNG), Ruby("花", "はな")), again.read())
        assertEquals("さんもとのはな", again.reading)
    }

    @Test
    fun aKanjiPutRightAloneThatTheDictionaryNowReadsInOneWordWithAnotherKeepsItsReading() {
        // Only 本 was put right; 三本 is one word now, which can't take a reading for 本 alone, so the two stay as they were.
        val line = kept("三本の花", Ruby("三", "さん"), Ruby("本", "もと", Reader.SUNG), Ruby("の"), Ruby("花", "はな"))
        val again = line.rereadAs(now(line), Script.JAPANESE)
        assertEquals(listOf(Ruby("三", "さん"), Ruby("本", "もと", Reader.SUNG), Ruby("花", "はな")), again.read())
        assertEquals("さんもとのはな", again.reading)
    }

    @Test
    fun whatsPutRightAtTheLinesStartAndEndStaysAndTheRestIsReadAgain() {
        val line = kept("都会の三本の夜", Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("三本", "さんほん"), Ruby("の"), Ruby("夜", "ばん", Reader.CHATGPT))
        val again = line.rereadAs(now(line), Script.JAPANESE)
        assertEquals(listOf(Ruby("都会", "まち", Reader.SUNG), Ruby("三本", "さんぼん"), Ruby("夜", "ばん", Reader.CHATGPT)), again.read())
        assertEquals("まちのさんぼんのばん", again.reading)
    }

    @Test
    fun theSameWordPutRightTwoWaysKeepsEachWhereItIs() {
        val line = kept("都会の都会", Ruby("都会", "みやこ", Reader.CHATGPT), Ruby("の"), Ruby("都会", "まち", Reader.SUNG))
        val again = line.rereadAs(now(line), Script.JAPANESE)
        assertEquals(listOf(Ruby("都会", "みやこ", Reader.CHATGPT), Ruby("都会", "まち", Reader.SUNG)), again.read())
        assertEquals("みやこのまち", again.reading)
    }

    @Test
    fun whatsPutRightInTheSongsWordsNowWinsOverWhatWasKept() {
        val line = kept("都会の夜", Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("夜", "よる"))
        val now = line.copy(reading = "みやこのよる", ruby = listOf(Ruby("都会", "みやこ", Reader.CHATGPT), Ruby("の"), Ruby("夜", "よる")), readWith = Readings.VERSION)
        val again = line.rereadAs(now, Script.JAPANESE)
        assertEquals(listOf(Ruby("都会", "みやこ", Reader.CHATGPT), Ruby("夜", "よる")), again.read())
        assertEquals("みやこのよる", again.reading)
    }

    @Test
    fun aReadingTheUserPutRightStaysWhereItIs() {
        val line = kept("夜の都会の夜", Ruby("夜", "よる"), Ruby("の"), Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よ", Reader.USER))
        val again = line.rereadAs(now(line), Script.JAPANESE)
        assertEquals(listOf(Ruby("夜", "よる"), Ruby("都会", "とかい"), Ruby("夜", "よ", Reader.USER)), again.read())
    }

    @Test
    fun aCardFollowsTheSheetWhenItWithdrawsAHeardReading() {
        val line = kept("明日の空", Ruby("明日", "あす", Reader.HEARD), Ruby("の"), Ruby("空", "そら"))
        val dictionary = now(line)
        assertEquals(Ruby("明日", "あした"), dictionary.read().first())
        assertEquals(dictionary, line.rereadAs(dictionary, Script.JAPANESE))
        assertEquals(line.read(), dictionary.rereadAs(line, Script.JAPANESE).read())
    }

    @Test
    fun aHeardReadingDoesNotReplaceACorrectionKeptOnTheCard() {
        val line = kept("明日の空", Ruby("明日", "あす", Reader.CHATGPT), Ruby("の"), Ruby("空", "そら"))
        val sheet = kept("明日の空", Ruby("明日", "みょうにち", Reader.HEARD), Ruby("の"), Ruby("空", "そら"))
        assertEquals(line.read(), line.rereadAs(sheet, Script.JAPANESE).read())
    }

    @Test
    fun aReadingTheUserPutRightWinsOverOneSungNow() {
        val line = kept("都会の夜", Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よ", Reader.USER)).copy(readByHand = true)
        val now = line.copy(reading = "まちのよる", ruby = listOf(Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("夜", "よる", Reader.SUNG)), readWith = Readings.VERSION)
        val again = line.rereadAs(now, Script.JAPANESE)
        assertEquals(listOf(Ruby("都会", "まち", Reader.SUNG), Ruby("夜", "よ", Reader.USER)), again.read())
        assertEquals("まちのよ", again.reading)
    }

    @Test
    fun aLineTheWordsMovedToCarriesWhatWasPutRightInTheLineItWas() {
        val was = kept("都会の夜", Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("夜", "よ", Reader.USER)).copy(readByHand = true)
        // Not read yet as it moved: the dictionary reads it first.
        val moved = SavedLine("都会の夜に", reading = null, title = "Demo", artist = "Band")
        val carried = moved.carrying(was, Script.JAPANESE)
        assertEquals(listOf(Ruby("都会", "まち", Reader.SUNG), Ruby("夜", "よ", Reader.USER)), carried.read())
        assertEquals("まちのよに", carried.reading)
        assertEquals(Readings.VERSION, carried.readWith)
        assertTrue(carried.readByHand)
    }

    @Test
    fun aLineReadByHandBeforeTheUsersReadingsWereMarkedCarriesAsTheUsersOnlyWhatTheDictionaryReadsOtherwise() {
        val was = SavedLine("都会の夜", reading = "まちのよる", title = "Demo", artist = "Band", ruby = listOf(Ruby("都会", "まち"), Ruby("の"), Ruby("夜", "よる")), readByHand = true)
        val carried = SavedLine("都会の夜に", reading = null, title = "Demo", artist = "Band").carrying(was, Script.JAPANESE)
        // 夜 reads as the dictionary reads it today, so the user didn't put it right: it's read again as the rest is.
        assertEquals(listOf(Ruby("都会", "まち", Reader.USER), Ruby("夜", "よる")), carried.read())
        assertEquals("まちのよるに", carried.reading)
        assertTrue(carried.readByHand)
    }

    @Test
    fun anUnmarkedOldReadingThatMayBeAUsersCorrectionIsKept() {
        val line = SavedLine(
            "都会の夜", reading = "まちのよ", title = "Demo", artist = "Band",
            ruby = listOf(Ruby("都会", "まち"), Ruby("の"), Ruby("夜", "よ")), readByHand = true
        )
        assertEquals(
            listOf(Ruby("都会", "まち", Reader.USER), Ruby("の"), Ruby("夜", "よ", Reader.USER)),
            line.marked(Script.JAPANESE)
        )
    }

    @Test
    fun ofTheSameWordTwiceOnlyTheOneTheUserPutRightCarriesTheirReading() {
        val was = kept("夜と夜", Ruby("夜", "よる"), Ruby("と"), Ruby("夜", "よ", Reader.USER)).copy(readByHand = true)
        val carried = SavedLine("青い夜と夜", reading = null, title = "Demo", artist = "Band").carrying(was, Script.JAPANESE)
        val nights = carried.read().filter { it.text == "夜" }
        // The first is the dictionary's, as it was; the second, the user's, where they put it right.
        assertEquals(listOf(null, Reader.USER), nights.map { it.by })
        assertEquals("よ", nights.last().reading)
        assertNotEquals("よ", nights.first().reading)
    }

    @Test
    fun whatWasPutRightMovesWithItsLettersOrWhereItsWrittenOnce() {
        val night = Ruby("夜", "よ", Reader.USER)
        val nights = Ruby("夜夜", "よよ", Reader.USER)
        // Where its letter went, the first of the two now; where it's not anymore, nowhere.
        assertEquals(listOf(night, Ruby("夜")), movedTo(listOf(night), "夜", "夜夜"))
        assertEquals(listOf(night), movedTo(listOf(night), "夜", "夜"))
        assertEquals(listOf(Ruby("雨")), movedTo(listOf(night), "夜", "雨"))
        // Its letters go together, or it isn't laid at all.
        assertEquals(listOf(nights), movedTo(listOf(nights), "夜夜", "夜夜"))
        assertEquals(listOf(Ruby("夜")), movedTo(listOf(nights), "夜夜", "夜"))
        // Of letters that can go either way, the earlier of the new line's takes it.
        assertEquals(listOf(Ruby("雨", "あ", Reader.USER), Ruby("雨")), movedTo(listOf(Ruby("夜"), Ruby("雨", "あ", Reader.USER)), "夜雨", "雨雨"))
        // The 夜 kept a first one, so the one put right goes where 夜 is written, once.
        assertEquals(listOf(night), movedTo(listOf(Ruby("夜"), night), "夜夜", "夜"))
        // 夜雨 took that 夜 already.
        val both = Ruby("夜雨", "よあ", Reader.USER)
        assertEquals(listOf(both), movedTo(listOf(both, night), "夜雨夜", "夜雨"))
        assertEquals(listOf(night), movedTo(listOf(night, Ruby("夜", "よる", Reader.USER)), "夜夜", "夜"))
        // Parts that don't write the line, as an older version may have kept, carry nothing.
        assertEquals(listOf(Ruby("夜と")), movedTo(listOf(night), "夜と", "夜と"))
        // A word found again where one moved has taken its second letter isn't laid over it, though its first is free.
        val sky = Ruby("雨風雲", "あめかぜくも", Reader.USER)
        assertEquals(
            listOf(Ruby("空"), Ruby("夜"), sky),
            movedTo(listOf(sky, Ruby("と"), Ruby("夜雨", "よさめ", Reader.USER)), "雨風雲と夜雨", "空夜雨風雲")
        )
    }

    @Test
    fun aWordPutRightWhoseLettersMovedApartCarriesWhereItsWrittenOnceInTheNewLine() {
        // Swapped, 都会と都 lines up as 都と都 with the new line, so 都会's letters don't move together.
        val was = kept("都会と都", Ruby("都会", "まち", Reader.USER), Ruby("と"), Ruby("都", "みやこ")).copy(readByHand = true)
        val carried = SavedLine("都と都会", reading = null, title = "Demo", artist = "Band").carrying(was, Script.JAPANESE)
        assertEquals(Ruby("都会", "まち", Reader.USER), carried.read().last())
        // Written twice in the new line, it can't tell which one the user put right, so neither is.
        val twice = SavedLine("都と都会と都会", reading = null, title = "Demo", artist = "Band").carrying(was, Script.JAPANESE)
        assertTrue(twice.read().none { it.by == Reader.USER })
    }

    @Test
    fun aChineseLineReadByHandCarriesTheUsersPinyinInPinyin() {
        val was = SavedLine(
            "我爱你!", reading = "wǒ āi nǐ!", title = "Demo", artist = "Band",
            ruby = listOf(Ruby("我", "wǒ"), Ruby("爱", "āi"), Ruby("你", "nǐ"), Ruby("!")), readByHand = true
        )
        val carried = SavedLine("我爱你呀!", reading = null, title = "Demo", artist = "Band").carrying(was, Script.CHINESE)
        assertEquals(listOf(Ruby("我", "wǒ"), Ruby("爱", "āi", Reader.USER), Ruby("你", "nǐ"), Ruby("呀", "ya")), carried.read())
        assertEquals("wǒ āi nǐ ya!", carried.reading)
        assertTrue(carried.readByHand)
    }

    @Test
    fun aLinePutRightByHandBeforeTheUsersReadingsWereMarkedIsReadAgainButWhereTheUserPutItRight() {
        val store = SavedLinesStore(prefs)
        // As kept by 2.25.0: no mark on what the user put right, and nothing saying what read it.
        val line = SavedLine("都会の夜", reading = "まちのよる", title = "Demo", artist = "Band", ruby = listOf(Ruby("都会", "まち"), Ruby("の"), Ruby("夜", "よる")), readByHand = true)
        store.addAll(listOf(line))
        val sung = line.readBy(LineReading(listOf(Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よ", Reader.SUNG)), "とかいのよ", "tokai no yo"))
        val again = store.reread(listOf(sung)).single()
        assertEquals(listOf(Ruby("都会", "まち", Reader.USER), Ruby("夜", "よ", Reader.SUNG)), again.read())
        assertEquals("まちのよ", again.reading)
        assertEquals(Readings.VERSION, again.readWith)
    }

    @Test
    fun whatTheWordsNowPutRightWinsOverWhatALineCarriesButTheUsers() {
        val was = kept("都会の夜", Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("夜", "よ", Reader.USER))
        val moved = SavedLine(
            "都会の夜に", reading = "みやこのよるに", title = "Demo", artist = "Band",
            ruby = listOf(Ruby("都会", "みやこ", Reader.CHATGPT), Ruby("の"), Ruby("夜", "よる", Reader.CHATGPT), Ruby("に")), readWith = Readings.VERSION
        )
        val carried = moved.carrying(was, Script.JAPANESE)
        assertEquals(listOf(Ruby("都会", "みやこ", Reader.CHATGPT), Ruby("夜", "よ", Reader.USER)), carried.read())
        assertEquals("みやこのよに", carried.reading)
        // The line it was wasn't read by hand, so it isn't either.
        assertFalse(carried.readByHand)
    }

    @Test
    fun aLineWithNothingPutRightCarriesNothingAndOneReadByHandWithoutTheUsersMarkIsntSaidToBeAnyMore() {
        val moved = SavedLine("都会の夜に", reading = "とかいのよるに", title = "Demo", artist = "Band", ruby = listOf(Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よる"), Ruby("に")), readWith = Readings.VERSION)
        assertEquals(moved, moved.carrying(kept("都会の夜", Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よる")).copy(readByHand = true), Script.JAPANESE))
        // Only UtaTen's reading goes with it: the line isn't read by hand any more.
        val sung = moved.carrying(kept("都会の夜", Ruby("都会", "とかい", Reader.SUNG), Ruby("の"), Ruby("夜", "よる")).copy(readByHand = true), Script.JAPANESE)
        assertFalse(sung.readByHand)
    }

    @Test
    fun keptLinesCarryWhatWasPutRightOnlyWhereALineMovedAndNoneWhenNothingChanges() {
        val was = kept("都会の夜", Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("夜", "よる"))
        val moved = SavedLine("都会の夜に", reading = null, title = "Demo", artist = "Band")
        val other = SavedLine("花", reading = "はな", title = "Demo", artist = "Band", ruby = listOf(Ruby("花", "はな")), readWith = Readings.VERSION)
        val kept = carried(listOf(moved, other), listOf(was to moved), Script.JAPANESE)
        assertEquals("まちのよるに", kept?.first()?.reading)
        assertEquals(other, kept?.last())
        assertNull(carried(listOf(other), listOf(was to moved), Script.JAPANESE))
    }

    @Test
    fun aKeptLineReadAgainInTheStoreKeepsWhatWasPutRightWhereItWas() {
        val store = SavedLinesStore(prefs)
        val line = kept(
            "都会の夜と都会の朝",
            Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よる"), Ruby("と"), Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("朝", "あさ")
        )
        store.addAll(listOf(line))
        val again = store.reread(listOf(now(line))).single()
        assertEquals("とかいのよるとまちのあさ", again.reading)
        assertEquals(again, store.load().single())
    }

    @Test
    fun aLineEditedByHandWhereTheSameWordIsTwiceTakesTheEditWhereItWasMade() {
        val line = kept(
            "都会の夜と都会の朝",
            Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よる"), Ruby("と"), Ruby("都会", "とかい"), Ruby("の"), Ruby("朝", "あさ")
        )
        val read = line.readAs(listOf("とかい", "よる", "まち", "あさ"))
        assertEquals(listOf(Ruby("都会", "とかい"), Ruby("夜", "よる"), Ruby("都会", "まち", Reader.USER), Ruby("朝", "あさ")), read.read())
        assertEquals("とかいのよるとまちのあさ", read.reading)
    }

    @Test
    fun anEditDoesNotTakeItsKanaFromTheNextReadingOrTheNextHanPart() {
        for (following in listOf(Ruby("る", "ろ", Reader.USER), Ruby("る山"))) {
            val line = kept("夜${following.text}", Ruby("夜", "よ"), following)
            val read = line.readAs(listOf("よる"))
            assertEquals(listOf(Ruby("夜", "よる", Reader.USER), following), read.ruby)
        }
    }

    @Test
    fun whatReadALineKeptAsSomethingElseIsntKnown() {
        prefs.edit().putString(
            "saved_lines",
            """[{"text":"三本の花","reading":"さんほんのはな","title":"Demo","artist":"Band","ruby":[["三本","さんほん"],["の",null],["花","はな"]],"readWith":"three"},""" +
                """{"text":"三本の木","reading":"さんほんのき","title":"Demo","artist":"Band","ruby":[["三本","さんほん"],["の",null],["木","き"]],"readWith":null}]"""
        ).commit()
        val store = SavedLinesStore(prefs)
        store.load().forEach { line ->
            assertNull(line.readWith)
            // Not known to be the dictionary's alone, it isn't read again as an older one's.
            assertFalse(line.readByOlder)
        }
        // Kept again, it's still not said.
        store.reread(emptyList())
        assertFalse("readWith" in prefs.getString("saved_lines", null).orEmpty())
    }

    @Test
    fun aLineReadAgainIsPractisedAsFarAsItWas() {
        val store = SavedLinesStore(prefs)
        val line = kept("三本の花", Ruby("三本", "さんほん"), Ruby("の"), Ruby("花", "はな"))
            .copy(interval = 12, ease = 230, step = 0, due = 1_234_567L, reviews = mapOf("listen" to Review(3, 250, 1, 7_654_321L)), translation = "Three flowers")
        store.addAll(listOf(line))
        val again = store.reread(listOf(now(line))).single()
        assertEquals("さんぼんのはな", again.reading)
        assertEquals(line.copy(reading = again.reading, romanized = again.romanized, ruby = again.ruby, typed = again.typed, readWith = Readings.VERSION), again)
        assertEquals(again, store.load().single())
    }

    @Test
    fun aSavedLineReadWithVersion16GetsTheCopulaSpace() {
        val line = SavedLine("無駄だから", reading = "むだだから", romanized = "mudada kara", title = "Demo", artist = "Band", readWith = 16)
        val again = checkNotNull(readAgain(listOf(line))).single()
        assertEquals("むだだから", again.reading)
        assertEquals("muda da kara", again.romanized)
        assertEquals(Readings.VERSION, again.readWith)
    }

    @Test
    fun aSavedLineReadWithVersion18SeparatesNanDa() {
        val line = SavedLine("これは何だ", reading = "これはなんだ", romanized = "kore wa nanda", title = "Demo", artist = "Band", readWith = 18)
        val again = checkNotNull(readAgain(listOf(line))).single()
        assertEquals("これはなんだ", again.reading)
        assertEquals("kore wa nan da", again.romanized)
        assertEquals(Readings.VERSION, again.readWith)
    }

    @Test
    fun aSavedLineReadWithVersion17JoinsTari() {
        val line = SavedLine("読んだり", reading = "よんだり", romanized = "yon dari", title = "Demo", artist = "Band", readWith = 17)
        val again = checkNotNull(readAgain(listOf(line))).single()
        assertEquals("よんだり", again.reading)
        assertEquals("yondari", again.romanized)
        assertEquals(Readings.VERSION, again.readWith)
    }

    @Test
    fun aLineWasReadAsJapaneseForItsKanaButNotForTheDotAmongThem() {
        fun line(text: String) = SavedLine(text, title = "Song", artist = "Singer")
        assertEquals(listOf(true, false), listOf("星・の", "我爱你・我想你").map { line(it).needsCachedReading })
    }

    /** [text] kept as version 39 read it, as [reading] and in [parts]. */
    private fun keptBefore40(text: String, reading: String?, vararg parts: Ruby, title: String = "Song") =
        SavedLine(text, reading = reading, title = title, artist = "Singer", ruby = parts.toList().takeIf { it.isNotEmpty() }, readWith = 39)

    @Test
    fun aKanjiLineWithADotStaysAsItWasReadUntilItsSongSaysOtherwise() {
        // The dictionary leaves 々 unread here, so what it can't read doesn't tell a Chinese line from a Japanese one.
        val people = keptBefore40("人・人々", "ひと・ひと々", Ruby("人", "ひと"), Ruby("・"), Ruby("人", "ひと"), Ruby("々"))
        val sky = keptBefore40("天空・世界", "てんくう・せかい", Ruby("天空", "てんくう"), Ruby("・"), Ruby("世界", "せかい"))
        val korean = keptBefore40("너・나", null)
        val pinyin = keptBefore40("我爱你・", "wǒ ài nǐ ‧", Ruby("我", "wǒ"), Ruby("爱", "ài"), Ruby("你", "nǐ"), Ruby("・"))
        val again = checkNotNull(readAgain(listOf(people, sky, korean, pinyin)))
        assertEquals(listOf(listOf("ひと", "ひと"), listOf("てんくう", "せかい")), again.take(2).map { line -> line.read().map { it.reading } })
        assertEquals(List(2) { Readings.VERSION }, again.take(2).map { it.readWith })
        // Neither was read as Japanese, so neither is read again as if it were.
        assertEquals(listOf(korean, pinyin), again.drop(2))
        assertNull(readAgain(listOf(korean, pinyin)))
    }

    @Test
    fun onlyASongsOwnLineReadAsJapaneseIsTakenForJapaneseWhenItsWordsArent() {
        val song = MusicMetadata("Song", "Singer")
        val words = listOf("我爱你", "天空・世界")
        val sky = keptBefore40("天空・世界", "てんくう・せかい", Ruby("天空", "てんくう"), Ruby("・"), Ruby("世界", "せかい"))
        fun with(reader: Reader) = sky.copy(ruby = listOf(Ruby("天空", "てんくう", reader), Ruby("・"), Ruby("世界", "せかい")))
        assertTrue(sky.takenForJapanese(song, words))
        // Nor does the song need a mark in that line, and what the app heard or asked ChatGPT was asked as for a Japanese song.
        assertTrue(keptBefore40("我爱你", "わが爱你", Ruby("我", "わが"), Ruby("爱你")).takenForJapanese(song, words))
        assertTrue(with(Reader.HEARD).takenForJapanese(song, words))
        assertTrue(with(Reader.CHATGPT).takenForJapanese(song, words))
        // Kept with a reading and no parts.
        assertTrue(sky.copy(ruby = null).takenForJapanese(song, words))
        // Another song's, a line these words don't have, a word of a line, and one read in its own script.
        assertFalse(sky.takenForJapanese(MusicMetadata("Other", "Singer"), words))
        assertFalse(sky.takenForJapanese(song, listOf("天空", "世界")))
        assertFalse(sky.copy(line = "天空・世界").takenForJapanese(song, words))
        assertFalse(keptBefore40("天空・世界", "tiānkōng ‧ shìjiè", Ruby("天空", "tiānkōng"), Ruby("・"), Ruby("世界", "shìjiè")).takenForJapanese(song, words))
        assertFalse(sky.copy(reading = null, ruby = null).takenForJapanese(song, words))
        // What the user put right stays, and UtaTen's songs are Japanese.
        assertFalse(with(Reader.USER).takenForJapanese(song, words))
        assertFalse(with(Reader.SUNG).takenForJapanese(song, words))
        assertFalse(sky.copy(readByHand = true).takenForJapanese(song, words))
    }

    @Test
    fun aKatakanaWordKeptInHiraganaAfterAKanjiIsInKatakanaAgain() {
        fun loaded(line: SavedLine) = SavedLinesStore(prefs).run { addAll(listOf(line)); SavedLinesStore(prefs).load().first() }
        val line = keptBefore40("空ウメェ", "そらうめぇ", Ruby("空", "そら"), Ruby("うめぇ"))
        val again = checkNotNull(readAgain(listOf(loaded(line)))).single()
        assertEquals(listOf(Ruby("空", "そら"), Ruby("ウメェ")), again.ruby)
        assertEquals(Readings.VERSION, again.readWith)
        // What the user put right stays.
        prefs.edit().clear().commit()
        val byHand = loaded(line.copy(ruby = listOf(Ruby("空", "から", Reader.USER), Ruby("うめぇ")), readByHand = true))
        assertEquals(listOf(Ruby("空", "から", Reader.USER), Ruby("ウメェ")), checkNotNull(readAgain(listOf(byHand))).single().ruby)
        // Parts of another line, or as long as another, are left as they are.
        for (parts in listOf(listOf(Ruby("空", "そら"), Ruby("うまい")), listOf(Ruby("空", "そら"), Ruby("が")))) {
            prefs.edit().clear().commit()
            assertEquals(parts, loaded(line.copy(text = if (parts.last().text == "が") "空ｶﾞ" else line.text, ruby = parts)).ruby)
        }
    }

    @Test
    fun aKanjiOnlyLineIsReadAgainFromWhatItKeepsAndAChineseLineWithNoReadingIsLeft() {
        // No kana in the line, and no other line of the song has any: it was still read as Japanese.
        val kanji = SavedLine("三本", reading = "さんほん", title = "Demo", artist = "Band", ruby = listOf(Ruby("三本", "さんほん")), readWith = 3)
        val unread = SavedLine("你好", title = "Song", artist = "Singer", translation = "hola")
        // Pinyin, not kana: a Chinese line that was read stays a Chinese line. readWith alone does not make it Japanese.
        val pinyin = SavedLine("爱", reading = "ai", title = "Song", artist = "Singer", ruby = listOf(Ruby("爱", "ai")), readWith = 3)
        val marked = SavedLine("谢谢", title = "Song", artist = "Singer", translation = "gracias", readWith = 3)
        val again = readAgain(listOf(kanji, unread, pinyin, marked))
        assertNotNull("a kanji-only line was left, because no line of its song has kana", again)
        val read = checkNotNull(again) { "Expected again to be non-null" }.first { it.text == "三本" }
        assertEquals("さんぼん", read.reading)
        assertEquals(Readings.VERSION, read.readWith)
        assertEquals(unread, again.first { it.text == "你好" })
        assertEquals(pinyin, again.first { it.text == "爱" })
        assertEquals(marked, again.first { it.text == "谢谢" })
        // Nothing Japanese in the list: leave it, rather than replace the kept lines with none.
        assertNull(readAgain(listOf(unread, pinyin, marked)))
        // The only kana is the reading over the kanji. The line's own reading field is empty.
        val rubyOnly = SavedLine("三本", title = "Demo", artist = "Band", ruby = listOf(Ruby("三本", "さんほん")), readWith = 3)
        val fromRuby = readAgain(listOf(rubyOnly))
        assertNotNull(fromRuby)
        assertEquals("さんぼん", checkNotNull(fromRuby) { "Expected fromRuby to be non-null" }.single().reading)
    }

    @Test
    fun aSessionsCardTakesTheReadingKeptNowAndOneTheRefreshDoesntHoldStays() {
        val card = SavedLine(
            "三本の花", reading = "さんほんのはな", title = "Demo", artist = "Band", interval = 4, due = 9, readWith = 3,
            ruby = listOf(Ruby("三本", "さんほん"), Ruby("の"), Ruby("花", "はな")),
        )
        val other = SavedLine("別", reading = "べつ", title = "Other", artist = "X", interval = 2, due = 1)
        val stored = card.copy(
            reading = "さんぼんのはな", romanized = "sanbon no hana", typed = "sanbonnohana", readWith = Readings.VERSION,
            ruby = listOf(Ruby("三本", "さんぼん"), Ruby("の"), Ruby("花", "はな")),
        )
        val practice = Practice(queue = listOf(card, other), total = 2, lastSong = card)
        val shown = practice.withReadings(listOf(stored))
        val first = shown.queue.first()
        assertEquals("さんぼんのはな", first.reading)
        assertEquals("sanbon no hana", first.romanized)
        assertEquals("sanbonnohana", first.typed)
        assertEquals(stored.ruby, first.ruby)
        assertEquals(Readings.VERSION, first.readWith)
        assertEquals(4, first.interval)
        assertEquals(9L, first.due)
        assertEquals(listOf("三本の花", "別"), shown.queue.map { it.text })
        assertEquals(other, shown.queue[1])
        assertEquals("さんぼんのはな", shown.lastSong?.reading)
        assertEquals(4, shown.lastSong?.interval)
        assertNull(practice.copy(lastSong = null).withReadings(listOf(stored)).lastSong)
    }

    @Test
    fun aLineWhosePartsDontWriteItIsLeftAsItWas() {
        // Kept broken: its parts write another line than it is.
        val broken = kept("都会の夜", Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("朝", "あさ"))
        assertEquals(broken, broken.rereadAs(now(broken), Script.JAPANESE))
    }

    @Test
    fun anEditOfACardIsLaidOverTheLineAsItsKeptNowAndOnlyWhatItChanged() {
        val seen = kept("夜の空", Ruby("夜", "よる"), Ruby("の"), Ruby("空", "そら"))
        val edited = seen.readAs(listOf("よ", "そら"))
        // Kept now with 空 put right by UtaTen meanwhile: the edit didn't change 空, so that stays.
        val now = seen.copy(reading = "よるのから", ruby = listOf(Ruby("夜", "よる"), Ruby("の"), Ruby("空", "から", Reader.SUNG)))
        val read = checkNotNull(now.editedAs(seen, edited))
        assertEquals(listOf(Ruby("夜", "よ", Reader.USER), Ruby("空", "から", Reader.SUNG)), read.read())
        assertEquals("よのから", read.reading)
        assertTrue(read.readByHand)
        // Kept as the edit makes it already, it changes nothing.
        assertNull(read.editedAs(seen, edited))
        // Nor on a line kept another way now, nor one kept with no parts now.
        assertNull(now.copy(text = "夜の海", ruby = listOf(Ruby("夜", "よる"), Ruby("の"), Ruby("海", "うみ"))).editedAs(seen, edited))
        assertNull(now.copy(ruby = null).editedAs(seen, edited))
    }

    @Test
    fun anEditOfAWordsCardTakesItsReading() {
        val word = SavedLine("都会", reading = "とかい", romanized = "tokai", title = "Demo", artist = "Band", line = "都会の夜")
        val edited = word.readAs(listOf("まち"))
        assertEquals(word.copy(reading = "まち", romanized = "machi", readByHand = true), word.editedAs(word, edited))
        assertNull(edited.editedAs(word, edited))
        // A word kept as a line with parts now isn't put right as a word.
        assertNull(word.copy(ruby = listOf(Ruby("都会", "とかい"))).editedAs(word, edited))
    }
}

/** Puts how [lines] read on the same lines kept, as the app does once a song's words are read again; see [rereadAs]. */
internal fun SavedLinesStore.reread(lines: List<SavedLine>): List<SavedLine> = checkNotNull(runBlocking { change(Dispatchers.Unconfined) { rereadAs(it, lines, Script.JAPANESE) } })
