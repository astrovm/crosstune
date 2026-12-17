package com.astrovm.crosstune

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The odd shapes a kept line can have: unread, read halfway, kept by an older version, or broken. Runs under Robolectric for SharedPreferences. */
@RunWith(RobolectricTestRunner::class)
class SavedLinesEdgesTest {

    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("saved-edges-test", Context.MODE_PRIVATE)
    private val night = SavedLine(
        "都会の夜", reading = "とかいのよる", romanized = "tokai no yoru", title = "Demo", artist = "Band",
        ruby = listOf(Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よる"))
    )

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
    }

    @Test
    fun aRepeatFromAnotherSourceNeedsDistinctNeighboursOrAUniqueCloseTime() {
        val text = "Take me home"
        val old = listOf(text, "The stars are bright", text)
        val kept = SavedRepeat.of(old, 2, 1, 2)
        val now = listOf(text, "", text, text)
        val matches = listOf(0, 2, 3)
        val timed = listOf(LyricLine(9_000, text), LyricLine(10_000, ""), LyricLine(13_000, text), LyricLine(25_000, text))
        assertEquals(2, kept.find(old, listOf(0, 2), emptyList(), null))
        assertEquals(2, kept.find(now, matches, timed, 15_000))
        assertNull(kept.find(now, matches, timed, 15_001))
        assertNull(kept.find(now, matches, timed, 11_000))
        assertNull(kept.find(now, matches, timed, null))
        assertNull(kept.find(now, matches, timed.dropLast(1), 13_000))
        assertNull(kept.find(now, emptyList(), timed, 13_000))
    }

    @Test
    fun eitherNeighbourIdentifiesTheSameRepeatWhenAnotherSourceChangesTheCount() {
        val repeat = "Bring me home"
        val left = "The road bends"
        val right = "After dark"
        val original = listOf("Before dawn", repeat, left, repeat, right)
        val kept = SavedRepeat(1, 2, wordsSheetId(original),
            "fa425d1c400b57765577405d8ba0fed4ef5da54043785e7c7807e59b23a5ce2f",
            "1c45d3dcd04022840cafcd03cc519c0484c8ff38c123c4de3ba1283250b9ea3d")
        assertEquals(kept, SavedRepeat.of(original, 3, 1, 2))
        for (remaining in listOf(listOf(left, repeat, ""), listOf("", repeat, right))) {
            val replacement = listOf(repeat, "A turn to take", repeat) + remaining
            assertEquals(4, kept.find(replacement, listOf(0, 2, 4), emptyList(), null))
        }
    }

    @Test
    fun aSoleRepeatWithoutItsNeighboursIsNotAConfidentMatch() {
        val repeat = "Bring me home"
        val original = listOf("Before dawn", repeat, "The road bends", repeat, "After dark")
        val replacement = listOf("Wake me up", repeat, "Before we go")
        val kept = SavedRepeat.of(original, 3, 1, 2)
        assertNull(kept.find(replacement, listOf(1), emptyList(), null))
    }

    @Test
    fun blankLinesBetweenIdenticalChorusesDoNotLoseTheirSavedOccurrences() {
        val chorus = listOf("After dark", "Bring me home", "Before dawn")
        val spaced = chorus + "  " + chorus
        val timed = chorus + chorus
        val first = SavedRepeat.of(spaced, 1, 0, 2)
        val second = SavedRepeat.of(timed, 4, 1, 2)
        assertEquals(1, first.find(timed, listOf(1, 4), emptyList(), null))
        assertEquals(5, second.find(spaced, listOf(1, 5), emptyList(), null))
        // A third chorus or different words still need evidence of which repeat was saved.
        assertNull(first.find(timed + chorus, listOf(1, 4, 7), emptyList(), null))
        assertNull(second.find(chorus + "Another verse" + chorus, listOf(1, 5), emptyList(), null))
    }

    @Test
    fun theSameSheetKnowsWhichRepeatWasKeptEvenWithIdenticalNeighboursAndNoTimes() {
        val verse = listOf("After dark", "Bring me home", "Before dawn")
        val lyrics = verse + verse
        val kept = SavedRepeat.of(lyrics, 4, 1, 2)
        assertEquals(4, kept.find(lyrics, listOf(1, 4), emptyList(), null))
        assertNull(kept.copy(sheet = null).find(lyrics, listOf(1, 4), emptyList(), null))
    }

    @Test
    fun cardStorageIgnoresAnInvalidDictionaryVersionOrRepeatPosition() {
        val raw = JSONArray()
        for ((index, count, version) in listOf(Triple(0, 2, 1), Triple(0, 1, 0), Triple(0, 0, -1), Triple(2, 2, 32))) {
            raw.put(JSONObject().put("text", "An example line $count $index").put("readWith", version)
                .put("repeat", JSONArray(listOf(index, count, "sheet", "left", "right"))))
        }
        prefs.edit().putString("saved_lines", raw.toString()).commit()
        val cards = SavedLinesStore(prefs).load()
        assertEquals(listOf(1, null, null, 32), cards.map(SavedLine::readWith))
        assertEquals(listOf(SavedRepeat(0, 2, "sheet", "left", "right"), null, null, null), cards.map(SavedLine::repeat))
    }

    @Test
    fun aLineKeptWithItsReadingOverKanaAmongKanjiLoadsWithItOverTheKanjiOnly() {
        val old = SavedLine(
            "窓辺からやがて飛び立つ", reading = "まどべからやがてとびたつ", romanized = "madobe", title = "Demo", artist = "Band",
            ruby = listOf(Ruby("窓辺", "まどべ"), Ruby("からやがて"), Ruby("飛び立", "とびた"), Ruby("つ"))
        )
        val byHand = SavedLine("取り扱い", reading = "とりあつかい", title = "Demo", artist = "Band", readByHand = true, ruby = listOf(Ruby("取り扱", "とりあつか"), Ruby("い")))
        SavedLinesStore(prefs).addAll(listOf(old, byHand))
        val loaded = SavedLinesStore(prefs).load().associateBy { it.text }
        assertEquals(listOf(Ruby("窓辺", "まどべ"), Ruby("からやがて"), Ruby("飛", "と"), Ruby("び"), Ruby("立", "た"), Ruby("つ")), loaded.getValue(old.text).ruby)
        assertEquals(listOf(Ruby("取", "と"), Ruby("り"), Ruby("扱", "あつか"), Ruby("い")), loaded.getValue("取り扱い").ruby)
        // Each kanji run is read on its own now, to put right by hand.
        assertEquals(listOf(Ruby("窓辺", "まどべ"), Ruby("飛", "と"), Ruby("立", "た")), loaded.getValue(old.text).readable)
    }

    @Test
    fun aLineKeptWithItsReadingOverKanaItSpellsAnotherWayLoadsWithItOverTheKanjiOnly() {
        val old = SavedLine(
            "今日はお茶", reading = "こんにちわおちゃ", title = "Demo", artist = "Band",
            ruby = listOf(Ruby("今日は", "こんにちわ"), Ruby("お茶", "ちゃ"))
        )
        SavedLinesStore(prefs).addAll(listOf(old))
        val loaded = SavedLinesStore(prefs).load().single()
        assertEquals(listOf(Ruby("今日", "こんにち"), Ruby("は", "わ"), Ruby("お"), Ruby("茶", "ちゃ")), loaded.ruby)
    }

    @Test
    fun aLineInLatinLettersIsTheOneTypedWhenAskedSoAndTheOneSaidOtherwise() {
        val line = SavedLine("先生", romanized = "sensee", typed = "sensei", title = "Demo", artist = "Band")
        assertEquals("sensei", line.latin(typed = true))
        assertEquals("sensee", line.latin(typed = false))
        // Spelled one way only, typed is the same.
        assertEquals("sensee", line.copy(typed = null).latin(typed = true))
        assertNull(line.copy(romanized = " ", typed = null).latin(typed = true))
        assertNull(SavedLine("先生", title = "Demo", artist = "Band").latin(typed = false))
    }

    @Test
    fun keepingAReadingOnlyStoresWhatHelpsReadTheLine() {
        val line = SavedLine("先生を", title = "Demo", artist = "Band", translation = "the teacher")
        val fresh = line.copy(readWith = Readings.VERSION)
        assertEquals(line, line.readBy(null))
        assertEquals(fresh, line.readBy(LineReading(emptyList(), "先生を", "  ", "  ")))

        val same = LineReading(listOf(Ruby("先生を")), "せんせいを", "せんせいを")
        assertEquals(fresh.copy(reading = "せんせいを"), line.readBy(same))

        val read = LineReading(listOf(Ruby("先生", "せんせい")), "せんせいを", "sensee o", "sensei wo")
        assertEquals(fresh.copy(reading = "せんせいを", romanized = "sensee o", typed = "sensei wo", ruby = read.parts), line.readBy(read))
        assertEquals(fresh.copy(reading = "せんせいを", romanized = "sensee o", ruby = read.parts), line.readBy(read.copy(typed = "sensee o")))
    }

    @Test
    fun onlyAReadingFromAnEarlierDictionaryVersionNeedsAnUpdate() {
        val store = SavedLinesStore(prefs)
        val song = "Demo"
        val version = Readings.VERSION
        prefs.edit().putString("saved_lines", """[{"text":"朝","title":"$song","readWith":0},{"text":"昼","title":"$song","readWith":${version - 1}},{"text":"夜","title":"$song","readWith":$version}]""").commit()
        val read = store.load().associateBy { it.text }
        assertNull(read.getValue("朝").readWith)
        assertTrue(read.getValue("昼").readByOlder)
        assertFalse(read.getValue("夜").readByOlder)
    }

    @Test(timeout = 5_000)
    fun aStoredReadingWithNoTextIsNotCarriedToTheNextVersionOfTheLine() {
        prefs.edit().putString("saved_lines", """[{"text":"夜朝","title":"Demo","ruby":[["","よ","user"],["夜",null,null],["朝","あさ","user"]]}]""").commit()
        val parts = SavedLinesStore(prefs).load().single().ruby.orEmpty()
        val morning = Ruby("朝", "あさ", Reader.USER)
        assertEquals(listOf(Ruby("", "よ", Reader.USER), Ruby("夜"), morning), parts)
        assertEquals(listOf(Ruby("夜"), Ruby("の"), Ruby("歌"), morning), movedTo(parts, "夜朝", "夜の歌朝"))
    }

    @Test
    fun keepingRemovingAndExplainingALineReturnsTheWholeUpdatedList() {
        val store = SavedLinesStore(prefs)
        val first = SavedLine("Morning", title = "Demo", artist = "Band")
        val last = SavedLine("Night", title = first.title, artist = first.artist)
        assertEquals(listOf(first), store.toggle(first))
        assertEquals(listOf(last, first), store.toggle(last))
        assertEquals(listOf(first), store.toggle(last))
        store.toggle(last)
        val explained = last.copy(explanation = "It's late.")
        assertEquals(listOf(explained, first), store.explain(last.text, last.title, last.artist, "It's late."))
        assertEquals(listOf(explained), store.remove(first))
        assertEquals(listOf(explained), store.load())
    }

    @Test
    fun aLineSavedWhileOldReadingsAreUpdatedIsNotLost() = runBlocking {
        withTimeout(5_000) {
            val store = SavedLinesStore(prefs)
            val old = SavedLine("朝", title = "Demo", artist = "Band", reading = "あさ")
            val added = old.copy(text = "夜", reading = "よる")
            store.toggle(old)
            val reading = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val updating = async {
                store.change(Dispatchers.Unconfined) { lines ->
                    reading.complete(Unit)
                    answer.await()
                    lines.map { if (it.text == old.text) it.copy(readWith = Readings.VERSION) else it }
                }
            }
            reading.await()
            store.toggle(added)
            answer.complete(Unit)
            val expected = listOf(added, old.copy(readWith = Readings.VERSION))
            assertEquals(expected, updating.await())
            assertEquals(expected, store.load())
        }
    }

    @Test
    fun linesChangedWithNothingKeptMeanwhileAreWorkedOutOnce() = runBlocking {
        val store = SavedLinesStore(prefs)
        val old = SavedLine("朝", title = "Demo", artist = "Band", reading = "あさ")
        store.toggle(old)
        var times = 0
        val changed = store.change(Dispatchers.Unconfined) { lines ->
            check(++times == 1) { "Worked out again with nothing kept meanwhile" }
            lines.map { it.copy(readWith = Readings.VERSION) }
        }
        val expected = listOf(old.copy(readWith = Readings.VERSION))
        assertEquals(expected, changed)
        assertEquals(expected, store.load())
    }

    @Test
    fun aWordIsReadOnlyWhenItKnowsWhereItsSungAndHasAReading() {
        assertEquals(listOf(Ruby("都会", "とかい")), SavedLine("都会", reading = "とかい", title = "Demo", artist = "Band", line = "都会の夜").readable)
        // Without the line it's from, a reading is the line's whole, not a word's.
        assertEquals(emptyList<Ruby>(), SavedLine("都会", reading = "とかい", title = "Demo", artist = "Band").readable)
        assertEquals(emptyList<Ruby>(), SavedLine("都会", title = "Demo", artist = "Band", line = "都会の夜").readable)
        // A line read piece by piece is read by those pieces with a reading.
        assertEquals(listOf(Ruby("都会", "とかい"), Ruby("夜", "よる")), night.readable)
    }

    @Test
    fun aWordReadByHandNeedsAKanaReadingAndTheLineItIsFrom() {
        val word = SavedLine("先生", reading = "せんせい", romanized = "sensee", title = "Demo", artist = "Band", line = "先生の歌")
        // Typed differently from said: を is o, as it's said, and wo, as it's typed.
        val read = word.readAs(listOf(" かぜを "))
        assertEquals("かぜを", read.reading)
        assertEquals("kazeo", read.romanized)
        assertEquals("kazewo", read.typed)
        assertTrue(read.readByHand)
        // Said and typed the same, only one is kept.
        assertNull(word.readAs(listOf("かぜ")).typed)
        // Katakana is read as hiragana.
        assertEquals("かぜ", word.readAs(listOf("カゼ")).reading)
        // Nothing to read it by, or not kana, or no line it's from: it stays as it was.
        assertEquals(word, word.readAs(emptyList()))
        assertEquals(word, word.readAs(listOf("  ")))
        assertEquals(word, word.readAs(listOf("kaze")))
        val noLine = word.copy(line = null)
        assertEquals(noLine, noLine.readAs(listOf("かぜ")))
    }

    @Test
    fun aLineReadByHandFromFewerReadingsThanItHasKeepsTheRest() {
        val read = night.readAs(listOf("まち"))
        assertEquals(listOf(Ruby("都会", "まち", Reader.USER), Ruby("の"), Ruby("夜", "よる")), read.ruby)
        assertEquals("まちのよる", read.reading)
        assertTrue(read.readByHand)
    }

    @Test
    fun aLineReadByHandAsItAlreadyIsStaysAsItWas() {
        assertEquals(night, night.readAs(listOf("とかい", "よる")))
    }

    @Test
    fun aLineWithoutAWholeReadingIsReadByHandFromItsPieces() {
        val bare = night.copy(reading = null, romanized = null, typed = null)
        val read = bare.readAs(listOf("まち", "よる"))
        assertEquals(listOf(Ruby("都会", "まち", Reader.USER), Ruby("の"), Ruby("夜", "よる")), read.ruby)
        assertEquals("まちのよる", read.reading)
        assertEquals("machi no yoru", read.romanized)
        assertTrue(read.readByHand)
    }

    @Test
    fun aLineOfAJapaneseSongKeptAsChinaWritesItLoadsAsJapanWritesItWhereverItWasSung() {
        val sung = SavedLine("终わり", reading = "おわり", title = "Song", artist = "Band", line = "仆の终わり")
        val japanese = SavedLine("歌", title = "Song", artist = "Band", line = "うた", readByHand = true, reading = "うた")
        val sungHere = SavedLine("終わり", reading = "おわり", title = "Song", artist = "Band", line = "僕の终わり", readByHand = true)
        // Its words are as Japan writes them already, but the line it's from isn't.
        SavedLinesStore(prefs).addAll(listOf(sung, japanese, sungHere))
        val loaded = SavedLinesStore(prefs).load()
        assertEquals("終わり", loaded[0].text)
        assertEquals("僕の終わり", loaded[0].line)
        assertNull(loaded[0].reading)
        // Put right by hand, a word with no pieces keeps its reading, and what it's sung in is as Japan writes it.
        assertEquals("うた", loaded[1].reading)
        assertNull(loaded[1].ruby)
        assertEquals("僕の終わり", loaded[2].line)
        assertTrue(loaded[2].readByHand)
        assertNull(loaded[2].ruby)
    }

    @Test
    fun replacingLinesLeavesTheOthersAndEmptyChangesLeaveAll() {
        val store = SavedLinesStore(prefs)
        val other = SavedLine("星", title = "Demo", artist = "Band")
        store.addAll(listOf(night, other))
        assertEquals(listOf(night, other), store.replaceAll(emptyList()))
        val changed = other.copy(translation = "Star")
        // The first of the changes that is the line is the one used.
        val replaced = store.replaceAll(listOf(night.copy(text = "x") to night, other to changed, other to other.copy(translation = "Never")))
        assertEquals(listOf(night, changed), replaced)
        assertEquals(replaced, SavedLinesStore(prefs).load())
    }

    @Test
    fun readingLinesAgainWithNothingNewLeavesThemAsTheyWere() {
        val store = SavedLinesStore(prefs)
        val other = SavedLine("星", reading = "ほし", title = "Demo", artist = "Band")
        store.addAll(listOf(night, other))
        assertEquals(listOf(night, other), store.reread(emptyList()))
        // Only the line asked is read again.
        val again = store.reread(listOf(other.copy(reading = "せい")))
        assertEquals(listOf(night, other.copy(reading = "せい")), again)
        // A line put right by hand isn't read over.
        val byHand = SavedLine("月", reading = "つき", readByHand = true, title = "Demo", artist = "Band")
        store.addAll(listOf(byHand))
        assertEquals("つき", store.reread(listOf(byHand.copy(reading = "げつ"))).first { it.text == "月" }.reading)
    }

    @Test
    fun aLineKeptWithBrokenPiecesAndReviewsStillLoadsWhatIsRight() {
        val broken = JSONObject().put("text", "夜").put("title", "Demo").put("artist", "Band")
            .put("ruby", JSONArray().put("not a pair").put(JSONArray().put("夜").put("よる")).put(JSONArray().put("の").put(JSONObject.NULL)))
            .put("reviews", JSONObject().put("cloze", JSONObject().put("interval", 4).put("step", 1).put("due", 99)).put("bad", "not a review"))
        val onlyBroken = JSONObject().put("text", "星").put("title", "Demo").put("artist", "Band").put("ruby", JSONArray().put("nope"))
        prefs.edit().putString("saved_lines", JSONArray().put(broken).put(onlyBroken).toString()).commit()
        val loaded = SavedLinesStore(prefs).load()
        assertEquals(listOf(Ruby("夜", "よる"), Ruby("の")), loaded[0].ruby)
        assertEquals(mapOf("cloze" to Review(4, 250, 1, 99)), loaded[0].reviews)
        // Nothing of the pieces is right, so it has none.
        assertNull(loaded[1].ruby)
        assertFalse(loaded[1].readByHand)
    }

    @Test
    fun aLineIsFoundInNoWordsAndInOneLetterWords() {
        assertEquals(-1, lineNow("hello", null, emptyList(), null))
        assertEquals(1, lineNow("a", null, listOf("b", "a!"), null))
        assertEquals(-1, lineNow("a", null, listOf("b", "ab"), null))
        assertEquals(-1, lineNow("ab", null, listOf("b", "c"), null))
    }

    @Test
    fun linesAreReadOnceUntilWhatsKeptChangesHereOrElsewhere() {
        val store = SavedLinesStore(prefs)
        assertTrue(store.load().isEmpty())
        // Written as a Chinese site writes it, the line is read as Japan writes it, once.
        prefs.edit().putString("saved_lines", """[{"text":"这夜の","title":"Demo","artist":"Band"}]""").commit()
        val first = store.load()
        assertEquals("這夜の", first.single().text)
        assertSame(first, store.load())

        // Graded here, what's kept now is read.
        val graded = store.practised(first.single(), Grade.GOOD, 1_000L)
        val again = store.load()
        assertNotSame(first, again)
        assertEquals(graded, again)
        assertTrue(again.single().due > 0)
        assertSame(again, store.load())

        // Changed by another store, or straight in the preferences, it's read again too.
        SavedLinesStore(prefs).toggle(night)
        assertEquals(listOf(night.text, "這夜の"), store.load().map { it.text })
        prefs.edit().putString("saved_lines", """[{"text":"朝","title":"Demo","artist":"Band"}]""").commit()
        assertEquals(listOf("朝"), store.load().map { it.text })
        prefs.edit().remove("saved_lines").commit()
        assertTrue(store.load().isEmpty())
    }
}
