package com.astrovm.crosstune

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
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
import java.net.URLDecoder

/**
 * A tapped Japanese word's meaning without ChatGPT, through the app's translator and a fake Google that writes back
 * each line it's asked in brackets (Issue #1452): a word whose readings are different words is asked by what it
 * means read as shown, and any other word as before.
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

    /** Whether Google and MyMemory turn every line away, as offline. */
    private var turnedAway = false

    /** Lookups so far, so each has a cache of its own and asks Google afresh. */
    private var lookups = 0

    private fun answer(request: Request): Response {
        if (turnedAway) return FakeSpotify.html(request, "", code = 503)
        val lines = FakeSpotify.bodyOf(request).split("&").map { URLDecoder.decode(it.removePrefix("q="), "UTF-8") }
        asked += lines
        return FakeSpotify.html(request, JSONArray(lines.map { JSONArray().put(google(it)).put("ja") }).toString())
    }

    /** What [word] is found to mean in [language], as tapped in a line. */
    private fun lookUp(word: Word, language: String = "es"): WordMeaning? {
        fake.handler = ::answer
        val translator = Translator(fake.inlineClient(), LookupCache(File(folder.root, "translations-${lookups++}.json"), Dispatchers.Unconfined), Dispatchers.Unconfined)
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("meaning-as-read", Context.MODE_PRIVATE)
        val screen = mutableStateOf(UiState())
        runBlocking {
            Tutoring(screen, this, null, translator, SavedLinesStore(preferences), { language }, { false }) { line, _ -> line }.lookUpWord(word, 0)
        }
        return screen.value.word
    }

    @Test
    fun aKanjiReadAsAMarkIsTranslatedAsAMarkNotAsThePrintTheBareKanjiIs() {
        // 印 shown read じるし, as in 目印: before, 印 alone was asked, and came back "print".
        val meaning = lookUp(Word("印", reading = "じるし"))
        assertEquals(listOf("mark, sign"), asked)
        assertEquals("<mark, sign>", meaning?.meaning)
        assertFalse(meaning?.failed ?: true)
        // Read しるし as written, the same; read いん, a seal.
        asked.clear()
        assertEquals("<mark, sign>", lookUp(Word("印", reading = "しるし"))?.meaning)
        assertEquals("<stamp, seal>", lookUp(Word("印", reading = "いん"))?.meaning)
        // A reading in katakana reads the same.
        assertEquals("<mark, sign>", lookUp(Word("印", reading = "ジルシ"))?.meaning)
        assertEquals(listOf("mark, sign", "stamp, seal", "mark, sign"), asked)
    }

    @Test
    fun eachReadingOfTheIssuesWordsHasItsOwnMeaning() {
        val cases = listOf(
            Word("一日", reading = "ついたち") to "first day of the month, the first of the month",
            Word("一日", reading = "いちにち") to "one day",
            Word("上手", reading = "うわて") to "upper part",
            Word("上手", reading = "じょうず") to "skillful, skilled",
            Word("生", reading = "なま") to "raw, uncooked",
            Word("生", reading = "せい") to "life, living"
        )
        for ((word, glosses) in cases) assertEquals(word.reading, "<$glosses>", lookUp(word)?.meaning)
    }

    @Test
    fun theWordsOfALineFindTheirMeaningByTheReadingShown() {
        // As Readings splits and reads a line: 印 at the end of it read しるし, and 一日 read いちにち, looked up as 一.
        assertEquals(listOf("mark", "sign"), ReadingMeanings.of(Readings.words("それが愛の印", Script.JAPANESE).last()))
        assertEquals(listOf("one day"), ReadingMeanings.of(Readings.words("一日だけ", Script.JAPANESE).first()))
    }

    @Test
    fun aWordLookedUpByAPartOfItIsFoundAsWritten() {
        // IPADIC splits 一日 and looks it up as 一: the word as written, read as shown, has the meaning.
        assertEquals("<one day>", lookUp(Word("一日", reading = "いちにち", lookup = "一"))?.meaning)
        assertEquals("<first day of the month, the first of the month>", lookUp(Word("一日", reading = "ついたち", lookup = "一"))?.meaning)
        // A word whose text reads no way the dictionary has stays as before.
        assertEquals(listOf("one day"), ReadingMeanings.of(Word("一日", reading = "イチニチ", lookup = "一")))
        assertNull(ReadingMeanings.of(Word("一日", reading = "ひとつ", lookup = "一")))
        assertNull(ReadingMeanings.of(Word("一日", lookup = "一")))
    }

    @Test
    fun aVerbIsReadAsItsDictionaryFormFromHowItsTextReads() {
        assertEquals("<to open (e.g. doors)>", lookUp(Word("開いた", reading = "あいた", lookup = "開く"))?.meaning)
        assertEquals("<to open, to undo>", lookUp(Word("開いた", reading = "ひらいた", lookup = "開く"))?.meaning)
        assertEquals("あく", ReadingMeanings.lookupReading(Word("開いた", reading = "あいた", lookup = "開く")))
        // A lyric that writes the ending in katakana reads the same.
        assertEquals("あく", ReadingMeanings.lookupReading(Word("開イタ", reading = "あいた", lookup = "開く")))
        // A reading whose ending isn't the text's tells nothing: the word is asked as before.
        assertNull(ReadingMeanings.lookupReading(Word("開いた", reading = "あけて", lookup = "開く")))
        asked.clear()
        assertEquals("<開く>", lookUp(Word("開いた", reading = "あけて", lookup = "開く"))?.meaning)
        assertEquals(listOf("開く"), asked)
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
    fun inEnglishTheMeaningIsShownAsTheDictionaryHasItWithNothingAsked() {
        val meaning = lookUp(Word("印", reading = "じるし"), language = "en")
        assertEquals("mark; sign", meaning?.meaning)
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
        assertEquals("mark; sign", lookUp(Word("印", reading = "じるし"))?.meaning)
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
        google = { "hábil, hábil" }
        assertEquals("hábil", lookUp(Word("上手", reading = "じょうず"))?.meaning)
    }
}
