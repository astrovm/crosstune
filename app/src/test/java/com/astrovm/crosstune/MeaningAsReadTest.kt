package com.astrovm.crosstune

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch

/**
 * A tapped Japanese word's meaning without ChatGPT, through the app's translator and a fake Google that writes back
 * each line it's asked in brackets (Issue #1452): a word whose common readings are different words is asked by what
 * it means read as shown, and any other word as before.
 */
@RunWith(RobolectricTestRunner::class)
class MeaningAsReadTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeSpotify()

    /** Each line Google was asked, in order. */
    private val asked = mutableListOf<String>()

    /** Google: each line in brackets, unless a test says otherwise. */
    private var google: (String) -> String = { "<$it>" }

    /** Whether Google and MyMemory turn every line away, as offline; or Google alone, so MyMemory answers. */
    private var turnedAway = false
    private var googleTurnsAway = false

    /** What MyMemory was asked, its q, and what it answers. */
    private val myMemoryAsked = mutableListOf<String>()
    private var myMemory: (String) -> String = { "{$it}" }

    /** Lookups so far, so each has a cache of its own and asks afresh, unless a test names one. */
    private var lookups = 0

    @After
    fun readTheShippedTableAgain() {
        ReadingMeanings.goBy(null)
        ReadingMeanings.lines = shippedLines
    }

    private fun answer(request: Request): Response {
        if (turnedAway) return FakeSpotify.html(request, "", code = 503)
        if (request.url.host == "api.mymemory.translated.net") {
            val q = checkNotNull(request.url.queryParameter("q"))
            myMemoryAsked += q
            return FakeSpotify.html(request, JSONObject().put("responseStatus", 200).put("responseData", JSONObject().put("translatedText", myMemory(q))).toString())
        }
        if (googleTurnsAway) return FakeSpotify.html(request, "<html>Sorry...</html>", code = 429)
        val lines = FakeSpotify.bodyOf(request).split("&").map { URLDecoder.decode(it.removePrefix("q="), "UTF-8") }
        asked += lines
        return FakeSpotify.html(request, JSONArray(lines.map { JSONArray().put(google(it)).put("ja") }).toString())
    }

    /** What [word] is found to mean in [language], as tapped in a line, its translations kept in [cache]. */
    private fun lookUp(word: Word, language: String = "es", cache: String = "translations-${lookups++}.json", line: String = "", index: Int = 0): WordMeaning? {
        fake.handler = ::answer
        val translator = Translator(fake.inlineClient(), LookupCache(File(folder.root, cache), Dispatchers.Unconfined), Dispatchers.Unconfined)
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("meaning-as-read", Context.MODE_PRIVATE)
        val screen = mutableStateOf(UiState(lyrics = line))
        runBlocking {
            Tutoring(screen, this, null, translator, SavedLinesStore(preferences), { language }, { false }) { line, _ -> line }.lookUpWord(word, index)
        }
        return screen.value.word
    }

    @Test
    fun aPoliteReferenceToAPersonLeadsWithPersonAndOnlyTheMeaningsAreSent() {
        for (which in listOf("あの", "この", "その", "どの")) {
            val line = "${which}方（かた）にお礼を言う"
            val tapped = Readings.words(line, Script.JAPANESE).single { it.text == "方" }
            assertEquals("かた", tapped.reading)
            assertEquals("person; direction; method of", lookUp(tapped, "en", line = line)?.meaning)
            assertEquals("<person, direction, method of>", lookUp(tapped, line = line)?.meaning)
        }
        assertEquals(List(4) { "person, direction, method of" }, asked)
    }

    @Test
    fun aPoliteReferenceInTheMiddleOfTheLineStillNamesAPerson() {
        val lines = listOf("私はあの方（かた）にお礼を言う", "まず、この方（かた）から", "君もその方（かた）を知っている", "先生はどの方（かた）ですか")
        for (line in lines) {
            val tapped = Readings.words(line, Script.JAPANESE).single { it.text == "方" }
            assertEquals(line, "かた", tapped.reading)
            assertEquals(line, "person; direction; method of", lookUp(tapped, "en", line = line)?.meaning)
            assertEquals(line, "<person, direction, method of>", lookUp(tapped, line = line)?.meaning)
        }
        assertEquals(List(lines.size) { "person, direction, method of" }, asked)
    }

    @Test
    fun aLineThatHasGoneCannotBorrowAnotherLinesClueToTheMeaning() {
        val word = Word("方", "かた")
        val remaining = "あの方にお礼を言う"
        assertEquals("person; direction; method of", lookUp(word, "en", line = remaining)?.meaning)
        assertEquals("direction; person; method of", lookUp(word, "en", line = remaining, index = 1)?.meaning)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun theSameWrittenWordCanMeanADirectionOrHaveNoClearClue() {
        val direction = "direction; side (of an argument, etc.); type"
        assertEquals(direction, lookUp(Word("方", "ほう"), "en", line = "あの方を見る")?.meaning)
        val undecided = "direction; person; method of"
        for (line in listOf("東の方", "あの方と北の方", "方", "生まれてこの方", "十年この方", "ここの方が近い", "書き方を知る")) {
            assertEquals(line, undecided, lookUp(Word("方", "かた"), "en", line = line)?.meaning)
        }
        assertTrue(asked.isEmpty())
    }

    @Test
    fun oneStepAheadIsOneTapInBothDictionaries() {
        val line = "彼は一枚上手だった"
        val both = listOf(Readings.words(line, Script.JAPANESE), TestUniDic.reading { Readings.words(line, Script.JAPANESE) })
        for (words in both) {
            val tapped = words.single { it.text == "一枚上手" }
            assertEquals("いちまいうわて", tapped.reading)
            assertEquals("one step higher", lookUp(tapped, "en", line = line)?.meaning)
            assertEquals("<one step higher>", lookUp(tapped, line = line)?.meaning)
        }
        assertEquals(listOf("one step higher", "one step higher"), asked)
    }

    @Test
    fun skillInAComparisonKeepsTheOtherMeaningsAndTheStageHasADifferentReading() {
        val better = "skillful (in comparisons)"
        val grip = "over-arm grip on opponent's belt"
        val stage = "right side of the stage (audience's or camera's POV)"
        val word = Word("上手", "うわて")
        for (line in listOf("彼より上手", "一枚上手")) {
            assertEquals(line, "$better; upper part; $grip", lookUp(word, "en", line = line)?.meaning)
        }
        assertEquals("upper part; $better; $grip", lookUp(word, "en", line = "上手を取る")?.meaning)
        val side = Word("上手", "かみて")
        assertEquals("$stage; upper part; upper stream", lookUp(side, "en", line = "舞台の上手に立つ")?.meaning)
        assertEquals("upper stream; upper part; $stage", lookUp(side, "en", line = "川の上手から流れる")?.meaning)
        assertEquals("upper part; upper stream; $stage", lookUp(side, "en", line = "上手に立つ")?.meaning)
        assertEquals("skillful; flattery", lookUp(Word("上手", "じょうず"), "en", line = "彼より上手")?.meaning)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aKanjiReadAsAMarkIsTranslatedAsAMarkNotAsThePrintTheBareKanjiIs() {
        // 印 shown read じるし, as in 目印: before, 印 alone was asked, and came back "print".
        val meaning = lookUp(Word("印", reading = "じるし"))
        assertEquals(listOf("mark, symbol, badge"), asked)
        assertEquals("<mark, symbol, badge>", meaning?.meaning)
        assertFalse(meaning?.failed ?: true)
        // Read しるし as written, the same; read いん, a seal; in katakana, as in hiragana.
        asked.clear()
        assertEquals("<mark, symbol, badge>", lookUp(Word("印", reading = "しるし"))?.meaning)
        assertEquals("<stamp, seal impression, mudra (symbolic hand gesture)>", lookUp(Word("印", reading = "いん"))?.meaning)
        assertEquals("<mark, symbol, badge>", lookUp(Word("印", reading = "ジルシ"))?.meaning)
        assertEquals(listOf("mark, symbol, badge", "stamp, seal impression, mudra (symbolic hand gesture)", "mark, symbol, badge"), asked)
    }

    @Test
    fun aStoreAndAChillAreTranslatedAsNouns() {
        google = { query ->
            when (query) {
                "store" -> "almacenar"
                "a store" -> "una tienda"
                "chill" -> "enfriar"
                "a chill" -> "un escalofrío"
                else -> error(query)
            }
        }
        val store = Word("店", reading = "みせ")
        // Seed the old translation under the same reading. The new question has its own cache entry.
        ReadingMeanings.goBy(mapOf("店" to mapOf("みせ" to listOf("store"))))
        assertEquals("almacenar", lookUp(store, cache = "store.json")?.meaning)
        ReadingMeanings.goBy(null)
        assertEquals("una tienda", lookUp(store, cache = "store.json")?.meaning)
        assertEquals("una tienda", lookUp(store, cache = "store.json")?.meaning)
        assertEquals("una tienda", lookUp(Word("店", reading = "てん"))?.meaning)
        assertEquals("un escalofrío", lookUp(Word("寒気", reading = "さむけ"))?.meaning)
        turnedAway = true
        assertEquals("a chill", lookUp(Word("寒気", reading = "さむけ"), language = "en")?.meaning)
        assertEquals(listOf("store", "a store", "a store", "a chill"), asked)
        assertTrue(myMemoryAsked.isEmpty())
    }

    @Test
    fun twoReadingsOfOneWordKeepTheirOwnMeaningsInOneCache() {
        assertEquals("<mark, symbol, badge>", lookUp(Word("印", reading = "しるし"), cache = "shared.json")?.meaning)
        assertEquals("<stamp, seal impression, mudra (symbolic hand gesture)>", lookUp(Word("印", reading = "いん"), cache = "shared.json")?.meaning)
        // Asked again, each is kept under its own meaning, not the word: nothing more is asked.
        assertEquals("<mark, symbol, badge>", lookUp(Word("印", reading = "しるし"), cache = "shared.json")?.meaning)
        assertEquals("<stamp, seal impression, mudra (symbolic hand gesture)>", lookUp(Word("印", reading = "いん"), cache = "shared.json")?.meaning)
        assertEquals(listOf("mark, symbol, badge", "stamp, seal impression, mudra (symbolic hand gesture)"), asked)
    }

    @Test
    fun myMemoryIsAskedTheMeaningWhenGoogleTurnsItAway() {
        googleTurnsAway = true
        myMemory = { "marca, símbolo, insignia" }
        assertEquals("marca, símbolo, insignia", lookUp(Word("印", reading = "じるし"))?.meaning)
        assertEquals(listOf("mark, symbol, badge"), myMemoryAsked)
    }

    @Test
    fun aWordReadSeveralWaysShowsMoreThanItsFirstSense() {
        // 日 read にち is a day, not only a Sunday; 方 read かた a person too.
        assertEquals("Sunday; nth day (of the month); counter for days", lookUp(Word("日", reading = "にち"), language = "en")?.meaning)
        assertEquals("direction; person; method of", lookUp(Word("方", reading = "かた"), language = "en")?.meaning)
        assertEquals("<Sunday, nth day (of the month), counter for days>", lookUp(Word("日", reading = "にち"))?.meaning)
        // 重なる has one common reading, かさなる: it's asked as itself, as main asks it, and a translator gets "overlap".
        asked.clear()
        assertEquals("<重なる>", lookUp(Word("重なる", reading = "かさなる"))?.meaning)
        assertEquals(listOf("重なる"), asked)
        assertNull(ReadingMeanings.of(Word("重なる", reading = "かさなる")))
    }

    @Test
    fun eachReadingOfTheIssuesWordsHasItsOwnMeaning() {
        val cases = listOf(
            Word("一日", reading = "ついたち") to "first day of the month",
            Word("一日", reading = "いちにち") to "one day, all day (long), first day of the month",
            Word("方", reading = "ほう") to "direction, side (of an argument, etc.), type"
        )
        for ((word, glosses) in cases) assertEquals(word.reading, "<$glosses>", lookUp(word)?.meaning)
    }

    @Test
    fun separateMarksAndHalfWidthLettersFindTheSameRowAsOneKana() {
        ReadingMeanings.goBy(mapOf("方" to mapOf("ほう" to listOf("h"), "ぼう" to listOf("b"), "ぽう" to listOf("p"))))
        for ((sound, expected) in listOf("ﾎｰ" to "h", "ﾎｳ" to "h", "ﾎﾞｰ" to "b", "ほ\u3099う" to "b", "ほ゛〜" to "b", "ほ゜う" to "p", "ホ\u309aー" to "p")) {
            assertEquals(sound, listOf(expected), ReadingMeanings.of(Word("方", reading = sound)))
            assertEquals(sound, listOf(expected), ReadingMeanings.of(Word("方々", reading = "べつ", lookup = "方", lookupKana = sound)))
        }
        ReadingMeanings.goBy(mapOf("印" to mapOf("しるし" to listOf("mark"))))
        assertEquals(listOf("mark"), ReadingMeanings.of(Word("印", reading = "し\u3099るし")))
        ReadingMeanings.goBy(mapOf("車" to mapOf("かあ" to listOf("car"))))
        assertEquals(listOf("car"), ReadingMeanings.of(Word("車", reading = "ｶｰ")))
    }

    @Test
    fun aLongReadingOnlyExpandsTheShortRowsInTheTable() {
        ReadingMeanings.goBy(mapOf("方" to mapOf("ほう" to listOf("direction"))))
        assertNull(ReadingMeanings.of(Word("方", reading = "ほー".repeat(1000))))
        assertNull(ReadingMeanings.of(Word("方", reading = "ほ")))
        assertEquals("<direction>", lookUp(Word("方", reading = "ﾎ〜"))?.meaning)
    }

    @Test
    fun aRowMatchesExactlyTheSpellingsThatTheLongMarksAllow() {
        val random = kotlin.random.Random(1512)
        repeat(120) {
            val reading = List(7) { "ほーせーっんゐゑー".random(random) }.joinToString("")
            val forms = ReadingMeanings.spellings(reading)
            for (row in listOf(forms.random(random), reading.replace('ー', 'あ'))) {
                ReadingMeanings.goBy(mapOf("字" to mapOf(row to listOf("match"))))
                assertEquals("$reading / $row", row in forms, ReadingMeanings.of(Word("字", reading = reading)) != null)
            }
        }
    }

    @Test
    fun theVoicedWRowDrawsOutItsVowels() {
        for ((sound, spelled) in listOf("ヷ" to "あ", "ヸ" to "い", "ヹ" to "い", "ヺ" to "う")) {
            ReadingMeanings.goBy(mapOf("字" to mapOf(sound + spelled to listOf("voiced"))))
            assertEquals(listOf("voiced"), ReadingMeanings.of(Word("字", reading = "${sound}ー")))
        }
        ReadingMeanings.goBy(mapOf("字" to mapOf("ゐい" to listOf("unvoiced"))))
        assertEquals(listOf("unvoiced"), ReadingMeanings.of(Word("字", reading = "ヸー")))
    }

    @Test
    fun aLongMarkReadsAsTheVowelItDrawsOut() {
        // ちゅー is ちゅう, ジュー じゅう: a lyric's ruby can write either.
        assertEquals(listOf("medium (size)", "in", "during"), ReadingMeanings.of(Word("中", reading = "ちゅー")))
        assertEquals(listOf("(all) through (e.g. the night)", "within (e.g. the week)", "all over"), ReadingMeanings.of(Word("中", reading = "ジュー")))
        // After an o sound a long mark is う or お, after an e sound い or え: 方 sung ほー is ほう, 背 sung せー is せい, a height.
        assertEquals(listOf("direction", "side (of an argument, etc.)", "type"), ReadingMeanings.of(Word("方", reading = "ほー")))
        assertEquals(listOf("height"), ReadingMeanings.of(Word("背", reading = "せー")))
        // A long mark in the table reads so too: 米 sung めえとる is JMdict's めーとる, a metre.
        assertEquals(listOf("metre (unit of length)", "meter"), ReadingMeanings.of(Word("米", reading = "めえとる")))
        // Vowels written out are only themselves: おお isn't おう. A long mark after お finds either.
        ReadingMeanings.goBy(mapOf("王" to mapOf("おう" to listOf("king"), "わん" to listOf("one"))))
        assertNull(ReadingMeanings.of(Word("王", reading = "おお")))
        assertEquals(listOf("king"), ReadingMeanings.of(Word("王", reading = "おー")))
        ReadingMeanings.goBy(mapOf("王" to mapOf("おお" to listOf("big"), "わん" to listOf("one"))))
        assertEquals(listOf("big"), ReadingMeanings.of(Word("王", reading = "おー")))
        assertNull(ReadingMeanings.of(Word("王", reading = "おう")))
        // Where it finds both, う wins over お and い over え, as JMdict spells a long o or e: おう, not おお.
        ReadingMeanings.goBy(mapOf("王" to mapOf("おお" to listOf("big"), "おう" to listOf("king"))))
        assertEquals(listOf("king"), ReadingMeanings.of(Word("王", reading = "おー")))
        ReadingMeanings.goBy(mapOf("姉" to mapOf("ねえ" to listOf("sis"), "ねい" to listOf("rather"))))
        assertEquals(listOf("rather"), ReadingMeanings.of(Word("姉", reading = "ねー")))
        assertEquals(listOf("めいとる", "めえとる"), ReadingMeanings.spellings("めーとる"))
        assertEquals(listOf("じょうず", "じょおず"), ReadingMeanings.spellings("じょーず"))
        assertEquals(listOf("ねいい", "ねえい", "ねええ"), ReadingMeanings.spellings("ねーー"))
        assertEquals(listOf("ぁあ", "ちゅう"), listOf(ReadingMeanings.spellings("ぁー").single(), ReadingMeanings.spellings("ちゅー").single()))
        // A long mark with no kana before it, or after ん, stays as it is.
        assertEquals(listOf("ーあ"), ReadingMeanings.spellings("ーあ"))
        assertEquals(listOf("んー"), ReadingMeanings.spellings("んー"))
        // The old ゐ and ゑ draw out い and え, as い and え do.
        assertEquals(listOf("ゐい"), ReadingMeanings.spellings("ゐー"))
        assertEquals(listOf("ゑい", "ゑえ"), ReadingMeanings.spellings("ゑー"))
    }

    @Test
    fun aLongMarkSpelledAnotherWayIsFoundToo() {
        ReadingMeanings.goBy(mapOf("方" to mapOf("ほう" to listOf("direction")), "背" to mapOf("せい" to listOf("height"))))
        // A wave dash, a hyphen, a minus, a bar or the half-width mark right after a kana is the long mark: lyrics write ほー so.
        val marks = listOf("〜", "～", "~", "‐", "−", "－", "―", "ｰ")
        for (mark in marks + "ー") {
            assertEquals(mark, listOf("direction"), ReadingMeanings.of(Word("方", reading = "ほ$mark")))
        }
        // They chain as ー does: せーー draws a long e out twice, which no row has.
        assertEquals(listOf("height"), ReadingMeanings.of(Word("背", reading = "せ〜")))
        assertNull(ReadingMeanings.of(Word("背", reading = "せ〜〜")))
        ReadingMeanings.goBy(mapOf("背" to mapOf("せいい" to listOf("tall"))))
        assertEquals(listOf("tall"), ReadingMeanings.of(Word("背", reading = "せ〜〜")))
        // Katakana is hiragana first: ホ〜 is ほう.
        ReadingMeanings.goBy(mapOf("方" to mapOf("ほう" to listOf("direction"))))
        assertEquals(listOf("direction"), ReadingMeanings.of(Word("方", reading = "ホ〜")))
        // An em dash is a pause, not a long mark.
        assertNull(ReadingMeanings.of(Word("方", reading = "ほ—")))
        // Between two words they're a range or decoration. Each of these has a row that it would find were its dash a ー, so a
        // dash that wrongly became one is seen: after a letter, a space, a digit or a kanji, or at the start.
        for (reading in marks.map { "a$it" } + listOf("ほ 〜う", "1〜", "日〜", "〜ほう", "ほa〜", "ほ・〜", "あ゛〜")) {
            ReadingMeanings.goBy(mapOf("方" to mapOf(marks.fold(reading) { text, mark -> text.replace(mark, "ー") } to listOf("odd"))))
            assertNull(reading, ReadingMeanings.of(Word("方", reading = reading)))
        }
        // A lone dash after nothing isn't the mark; a lone ー is.
        ReadingMeanings.goBy(mapOf("方" to mapOf("ー" to listOf("long mark"))))
        assertNull(ReadingMeanings.of(Word("方", reading = "〜")))
        assertEquals(listOf("long mark"), ReadingMeanings.of(Word("方", reading = "ー")))
    }

    @Test
    fun aLongMarkAfterASmallTsuDrawsOutNothing() {
        // あっー is あっ said and held: the mark has no vowel to draw out, and the table's あっ is the row to find.
        ReadingMeanings.goBy(mapOf("嗚呼" to mapOf("あっ" to listOf("oh"), "あ" to listOf("ah"))))
        assertEquals(listOf("oh"), ReadingMeanings.of(Word("嗚呼", reading = "あっー")))
        assertEquals(listOf("oh"), ReadingMeanings.of(Word("嗚呼", reading = "あっ〜〜")))
        assertEquals(listOf("oh"), ReadingMeanings.of(Word("嗚呼", reading = "アッー")))
        assertEquals(listOf("あっ"), ReadingMeanings.spellings("あっー"))
        // Later in the word it draws out its own vowel, as before.
        assertEquals(listOf("あっえい", "あっええ"), ReadingMeanings.spellings("あっーえー"))
    }

    @Test
    fun aLongMarkAfterVuAndTheSmallLettersDrawsOutTheirVowel() {
        ReadingMeanings.goBy(mapOf("ヴァイオリン" to mapOf("ゔう" to listOf("vu"))))
        // ゔ is the う row, as ヴ is: ゔー is ゔう.
        assertEquals(listOf("vu"), ReadingMeanings.of(Word("ヴァイオリン", reading = "ゔー")))
        assertEquals(listOf("vu"), ReadingMeanings.of(Word("ヴァイオリン", reading = "ヴー")))
        assertEquals(listOf("ゔう"), ReadingMeanings.spellings("ゔー"))
        // ゎ and ゕ are the あ row, ゖ the え row.
        assertEquals(listOf("ゎあ", "ゕあ", "ゖい", "ゖえ"), listOf("ゎー", "ゕー", "ゖー").flatMap(ReadingMeanings::spellings))
    }

    @Test
    fun aRowSpelledOutBeatsOneWithALongMarkOfItsOwn() {
        // A row that only spells out to it beats one with a ー of its own, as ー sorts after every hiragana: ほーお is asked for.
        val long = "ほおー" to listOf("long")
        val spelled = "ほおお" to listOf("spelled")
        for (order in listOf(listOf(long, spelled), listOf(spelled, long))) {
            ReadingMeanings.goBy(mapOf("方" to order.toMap()))
            assertEquals(order.toString(), listOf("spelled"), ReadingMeanings.of(Word("方", reading = "ほーお")))
        }
    }

    @Test
    fun aLikelierLongVowelSpellingBeatsALowerDictionaryKey() {
        // ほーかー spells ほうかあ, where ほおかー spells only ほおかあ: う sorts before お even though ほおかー sorts before ほーかー.
        val likelier = "ほーかー" to listOf("likelier")
        val lowerKey = "ほおかー" to listOf("lower")
        for (order in listOf(listOf(likelier, lowerKey), listOf(lowerKey, likelier))) {
            ReadingMeanings.goBy(mapOf("方" to order.toMap()))
            assertEquals(order.toString(), listOf("likelier"), ReadingMeanings.of(Word("方", reading = "ほーかあ")))
        }
    }

    @Test
    fun twoRowsALongMarkCouldMatchGiveTheSameOneInAnyOrder() {
        val rows = listOf("ほーお" to listOf("first"), "ほおー" to listOf("second"), "ほーう" to listOf("third"))
        for (order in listOf(rows, rows.reversed(), listOf(rows[1], rows[2], rows[0]))) {
            ReadingMeanings.goBy(mapOf("方" to order.toMap()))
            // ほおお is what both ほーお and ほおー spell out: the one with the lower key, whichever row the table has first.
            assertEquals(order.toString(), listOf("second"), ReadingMeanings.of(Word("方", reading = "ほおお")))
        }
        // A row written as asked beats one that only spells out to it.
        for (order in listOf(rows, rows.reversed())) {
            ReadingMeanings.goBy(mapOf("方" to (order + ("ほおお" to listOf("exact"))).toMap()))
            assertEquals(listOf("exact"), ReadingMeanings.of(Word("方", reading = "ほおお")))
        }
    }

    @Test
    fun aConjugatedWordIsReadAsTheDictionaryFormItsTokenizerGives() {
        // 来た read きた and 来ない read こない are 来る read くる, not きる or こる.
        ReadingMeanings.goBy(mapOf("来る" to mapOf("くる" to listOf("to come"), "きたる" to listOf("to come (of a date)"))))
        for (line in listOf("来た", "来ない")) {
            val ipadic = Readings.words(line, Script.JAPANESE).first()
            val uniDic = TestUniDic.reading { Readings.words(line, Script.JAPANESE) }.first()
            for (word in listOf(ipadic, uniDic)) {
                assertEquals("$line $word", "くる", word.lookupKana)
                assertEquals("$line $word", listOf("to come"), ReadingMeanings.of(word))
            }
        }
    }

    @Test
    fun aVerbListedMoreWaysIsReadTheWayItsLineReadsIt() {
        // 開く is あく and ひらく; read あいた, it's あく.
        assertEquals(listOf("to open (e.g. doors)", "to open (e.g. business, etc.)", "to be empty"),
            ReadingMeanings.of(Word("開いた", reading = "あいた", lookup = "開く", lookupKana = "あく")))
        assertEquals("<to open, to bloom, to open (for business, e.g. in the morning)>",
            lookUp(Word("開いた", reading = "ひらいた", lookup = "開く", lookupKana = "ひらく"))?.meaning)
        val read = Readings.words("扉が開いた", Script.JAPANESE).last()
        assertEquals(read.reading?.take(1), read.lookupKana?.take(1))
        assertNotNull(ReadingMeanings.of(read))
        // With no dictionary form's reading, the word is asked as before.
        asked.clear()
        assertEquals("<開く>", lookUp(Word("開いた", reading = "あいた", lookup = "開く"))?.meaning)
        assertEquals(listOf("開く"), asked)
    }

    @Test
    fun aReadingPutRightAfterTheWordWasReadDropsTheDictionarysForm() {
        val word = Readings.words("扉が開いた", Script.JAPANESE).last()
        val put = if (word.reading == "あいた") "ひらいた" else "あいた"
        val parts = listOf(Ruby("扉", "とびら"), Ruby("が"), Ruby("開", put.take(put.length - 2), by = Reader.SUNG), Ruby("いた"))
        val shown = Readings.asShown(listOf(word), parts).single()
        assertEquals(put, shown.reading)
        assertNull(shown.lookupKana)
        // The same reading put back keeps it.
        val same = listOf(Ruby("扉", "とびら"), Ruby("が"), Ruby("開", checkNotNull(word.reading).dropLast(2), by = Reader.SUNG), Ruby("いた"))
        assertEquals(word.lookupKana, Readings.asShown(listOf(word), same).single().lookupKana)
    }

    @Test
    fun aWordLookedUpByAPartOfItIsFoundAsWritten() {
        // IPADIC splits 一日 and looks it up as 一: the word as written, read as shown, has the meaning.
        assertEquals(listOf("one day", "all day (long)", "first day of the month"), ReadingMeanings.of(Readings.words("一日だけ", Script.JAPANESE).first()))
        assertEquals("<first day of the month>", lookUp(Word("一日", reading = "ついたち", lookup = "一"))?.meaning)
        assertEquals(listOf("first day of the month"), ReadingMeanings.of(Word("一日", reading = "ツイタチ", lookup = "一")))
        // A word whose text reads no way the dictionary has stays as before.
        assertNull(ReadingMeanings.of(Word("一日", reading = "ひとつ", lookup = "一")))
        assertNull(ReadingMeanings.of(Word("一日", lookup = "一")))
    }

    @Test
    fun aWordThatReadsOneWayIsAskedAsBefore() {
        // 目印 is one word read one way: what's asked is the word, as before.
        assertEquals("<目印>", lookUp(Word("目印", reading = "めじるし"))?.meaning)
        // Kana has no reading of its own; a reading JMdict doesn't give 印 says nothing either.
        assertEquals("<しるし>", lookUp(Word("しるし"))?.meaning)
        assertEquals("<印>", lookUp(Word("印", reading = "ふ"))?.meaning)
        assertEquals(listOf("目印", "しるし", "印"), asked)
    }

    @Test
    fun aTapNeverReadsTheTableOnTheMainThread() {
        assertTrue(Looper.getMainLooper().isCurrentThread)
        val readOn = mutableListOf<Thread>()
        ReadingMeanings.goBy(null)
        ReadingMeanings.lines = { readOn += Thread.currentThread(); shippedLines() }
        // In Japanese, and for a word with no reading, the table isn't read at all.
        lookUp(Word("印", reading = "じるし"), language = "ja")
        lookUp(Word("しるし"))
        assertTrue(readOn.isEmpty())
        // The first word that needs it reads it once, off the main thread.
        assertEquals("<mark, symbol, badge>", lookUp(Word("印", reading = "じるし"))?.meaning)
        lookUp(Word("印", reading = "いん"))
        assertEquals(1, readOn.size)
        assertNotEquals(Looper.getMainLooper().thread, readOn.single())
    }

    @Test
    fun aSecondTapWhileTheTableLoadsShowsOnlyTheSecondWord() {
        val (shown, tutoring) = heldLoad()
        runBlocking {
            try {
                tutoring(this).run {
                    lookUpWord(Word("印", reading = "しるし"), 0)
                    assertTrue(startedLoading(shown))
                    // Tapped again while the first tap's table is still loading: the first tap's answer never shows.
                    lookUpWord(Word("印", reading = "いん"), 0)
                    yield()
                }
            } finally {
                loaded.countDown()
            }
        }
        assertEquals("stamp; seal impression; mudra (symbolic hand gesture)", shown.last().word?.meaning)
        assertTrue(shown.none { it.word?.meaning == "mark; symbol; badge" })
    }

    @Test
    fun aWordClosedWhileTheTableLoadsStaysClosed() {
        val (shown, tutoring) = heldLoad()
        runBlocking {
            try {
                tutoring(this).run {
                    lookUpWord(Word("印", reading = "しるし"), 0)
                    assertTrue(startedLoading(shown))
                    dismissWord()
                }
            } finally {
                loaded.countDown()
            }
        }
        assertNull(shown.last().word)
        assertTrue(shown.none { it.word?.meaning != null })
    }

    /**
     * Whether the tap last [shown] started reading the table, waited for on this loop until it has, or has come to an
     * answer without it, as one that skips the table does at once. A slow machine only makes the wait longer.
     */
    private suspend fun startedLoading(shown: List<UiState>): Boolean {
        while (loading.count > 0 && shown.last().word?.looking == true) delay(1)
        return loading.count == 0L
    }

    /** Started reading the table, held by [heldLoad] until [loaded] lets it go. */
    private val loading = CountDownLatch(1)
    private val loaded = CountDownLatch(1)

    /**
     * Each state a tap shows, and Tutoring in English on a scope, whose table, read afresh, waits for [loaded] once it
     * has started: as a slow phone's first tap.
     */
    private fun heldLoad(): Pair<List<UiState>, (CoroutineScope) -> Tutoring> {
        ReadingMeanings.goBy(null)
        ReadingMeanings.lines = { loading.countDown(); loaded.await(); shippedLines() }
        val shown = java.util.concurrent.CopyOnWriteArrayList<UiState>()
        val screen = object : MutableState<UiState> {
            override var value: UiState = UiState()
                set(state) { field = state; shown += state }
            override fun component1() = value
            override fun component2(): (UiState) -> Unit = { value = it }
        }
        fake.handler = ::answer
        val translator = Translator(fake.inlineClient(), LookupCache(File(folder.root, "held.json"), Dispatchers.Unconfined), Dispatchers.Unconfined)
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("meaning-as-read", Context.MODE_PRIVATE)
        return shown to { scope -> Tutoring(screen, scope, null, translator, SavedLinesStore(preferences), { "en" }, { false }) { line, _ -> line } }
    }

    @Test
    fun inEnglishTheMeaningIsShownAsTheDictionaryHasItWithNothingAsked() {
        val meaning = lookUp(Word("印", reading = "じるし"), language = "en")
        assertEquals("mark; symbol; badge", meaning?.meaning)
        assertFalse(meaning?.failed ?: true)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun inJapaneseTheWordIsAskedAsBefore() {
        lookUp(Word("印", reading = "じるし"), language = "ja")
        assertEquals(listOf("印"), asked)
    }

    @Test
    fun aMeaningGivenBackAsItWasIsTheDictionarys() {
        // Google gives back what's already in the language asked; the English is shown then.
        google = { it }
        assertEquals("mark; symbol; badge", lookUp(Word("印", reading = "じるし"))?.meaning)
    }

    @Test
    fun offlineTheMeaningFailsAsAnyLookupDoes() {
        turnedAway = true
        val meaning = lookUp(Word("印", reading = "じるし"))
        assertTrue(meaning?.failed ?: false)
        assertNull(meaning?.meaning)
    }

    @Test
    fun aGlossTranslatedTwiceIsSaidOnce() {
        assertEquals("hábil", ReadingMeanings.withoutRepeats("hábil, hábil"))
        assertEquals("marca, señal", ReadingMeanings.withoutRepeats("Marca, marca, señal").lowercase())
        assertEquals("熟练的", ReadingMeanings.withoutRepeats("熟练的，熟练的"))
        assertEquals("印章", ReadingMeanings.withoutRepeats("印章、印章"))
        assertEquals("marca; signo", ReadingMeanings.withoutRepeats("marca; signo"))
        // Through the lookup too.
        google = { "día, día" }
        assertEquals("día", lookUp(Word("日", reading = "にち"))?.meaning)
    }

    private companion object {
        /** The shipped table's lines, as the app reads them. */
        val shippedLines: () -> List<String> = ReadingMeanings.lines
    }
}
