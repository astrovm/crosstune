package com.astrovm.crosstune

import android.app.Activity
import android.content.Context
import android.icu.text.BreakIterator
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/** [WholeWords] gives the biggest size, between its two, at which no line of a text ends inside a word. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WholeWordsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val russian = Locale.forLanguageTag("ru")
    private val label = "Продолжить с ChatGPT"
    private var room by mutableStateOf(400)
    private var fixed by mutableStateOf<TextUnit?>(null)

    /** The label at the size [WholeWords] gives, and, beside it, at a [fixed] size to tell it by. */
    private var drawn: TextLayoutResult? = null
    private var reference: TextLayoutResult? = null

    /**
     * Robolectric draws a size in whole sp, so X.5 sp is as wide as X.0 sp, and a width can't tell the right size from half a
     * step smaller: the size the layout reports ([sizeOf]) does. The label is drawn between these two sizes.
     */
    private val largest = 30.sp
    private val smallest = 16.dp

    private fun show(largest: TextUnit = this.largest, smallest: Dp = this.smallest, fontScale: Float = 1f) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                Box(Modifier.width(room.dp)) {
                    Column {
                        Text(label, fontSize = largest, autoSize = WholeWords(largest, russian, smallest), onTextLayout = { drawn = it })
                        fixed?.let { Text(label, fontSize = it, onTextLayout = { layout -> reference = layout }) }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** How big the letters are drawn, by how wide the lines are, to a whole sp (see [largest]). */
    private fun letters(layout: TextLayoutResult?): Float = checkNotNull(layout).let { drawn -> (0 until drawn.lineCount).sumOf { (drawn.getLineRight(it) - drawn.getLineLeft(it)).toDouble() }.toFloat() }

    /** The size a text was laid out at: for [WholeWords], the one it chose. */
    private fun sizeOf(layout: TextLayoutResult?): Float = checkNotNull(layout).layoutInput.style.fontSize.value

    private fun breaksInsideAWord(layout: TextLayoutResult?): Boolean {
        val words = BreakIterator.getWordInstance(russian)
        words.setText(label)
        return (0 until checkNotNull(layout).lineCount - 1).any { !words.isBoundary(layout.getLineEnd(it, visibleEnd = true)) }
    }

    /** The label drawn at [size], as a text of its own, not given by [WholeWords]. */
    private fun at(size: TextUnit): TextLayoutResult {
        fixed = null
        composeRule.waitForIdle()
        reference = null
        fixed = size
        composeRule.waitForIdle()
        return checkNotNull(reference)
    }

    @Test
    fun whereTheWordsFitItIsTheLargestSize() {
        show()
        assertFalse(breaksInsideAWord(drawn))
        assertEquals(letters(at(largest)), letters(drawn), 0.01f)
        assertEquals(largest.value, sizeOf(drawn), 0f)
    }

    @Test
    fun whereNoSizeFitsItIsTheSmallest() {
        room = 12
        show()
        assertEquals(letters(at(smallest.value.sp)), letters(drawn), 0.01f)
        assertEquals(smallest.value, sizeOf(drawn), 0f)
    }

    @Test
    fun theSmallestFloorDoesNotGrowWithFontScale() {
        room = 12
        show(largest = 14.sp, smallest = 8.dp, fontScale = 2f)
        assertEquals(4f, sizeOf(drawn), 0f)
    }

    @Test
    fun aLargestSmallerThanTheFloorStaysAtLargest() {
        room = 12
        show(largest = 10.sp, smallest = 16.dp)
        assertEquals(10f, sizeOf(drawn), 0f)
    }

    @Test
    fun betweenTheTwoItIsTheBiggestSizeThatBreaksNoWord() {
        show()
        for (width in listOf(110, 130, 150, 170, 200, 250, 300)) {
            room = width
            composeRule.waitForIdle()
            val shown = letters(drawn)
            assertFalse("at $width dp", breaksInsideAWord(drawn))
            // The biggest, a half step at a time, that doesn't, as seen by drawing each at its own size.
            val sizes = generateSequence(largest.value) { it - 0.5f }.takeWhile { it >= smallest.value }
            val fits = sizes.firstOrNull { !breaksInsideAWord(at(it.sp)) } ?: smallest.value
            assertEquals("at $width dp", letters(at(fits.sp)), shown, 0.01f)
            // Not half a step less, which draws as wide.
            assertEquals("at $width dp", fits, sizeOf(drawn), 0f)
        }
    }

    @Test
    fun aSizeBetweenTheStepsEndsAtTheSmallest() {
        // 29.7 never lands on 16 exactly, but the size is never below it.
        room = 12
        show(largest = 29.7.sp)
        assertEquals(letters(at(smallest.value.sp)), letters(drawn), 0.01f)
        assertEquals(smallest.value, sizeOf(drawn), 0f)
    }

    /** Asks for a size where sizes bigger than [breaksAbove] break (the label fits at it and below), and says which sizes it was asked about and what it took. */
    private fun sizesAsked(largest: Float, smallest: Float, breaksAbove: Float): Pair<List<Float>, Float> {
        val asked = mutableListOf<Float>()
        val size = wholeWordsSize(largest, smallest) {
            asked += it
            // A size that never fits, and one that goes up, end here and not in a hang.
            check(asked.size < 100) { "asked about $asked" }
            it > breaksAbove
        }
        return asked to size
    }

    @Test
    fun aLabelThatFitsIsAskedForOnlyAtTheLargestSize() {
        assertEquals(listOf(14f) to 14f, sizesAsked(14f, 8f, breaksAbove = 14f))
    }

    @Test
    fun eachSizeIsAHalfStepSmallerUntilTheFirstThatFits() {
        assertEquals(listOf(13f, 12.5f, 12f, 11.5f, 11f) to 11f, sizesAsked(13f, 8f, breaksAbove = 11f))
    }

    @Test
    fun theSmallestIsNotAskedForWhereNoSizeFits() {
        // It is the answer wherever the ones above it break, so the layout at it would say nothing.
        assertEquals(listOf(9f, 8.5f) to 8f, sizesAsked(9f, 8f, breaksAbove = 0f))
    }

    @Test
    fun theSmallestIsTheAnswerWhereAHalfStepFromLargestPassesIt() {
        assertEquals(listOf(8.7f, 8.2f) to 8f, sizesAsked(8.7f, 8f, breaksAbove = 0f))
    }

    private fun ends(text: String, end: Int, language: Locale = Locale.JAPANESE): Boolean {
        val words = BreakIterator.getWordInstance(language)
        words.setText(text)
        return endsAWord(text, end, words)
    }

    @Test
    fun aLineEndsAtASpace() {
        // At the space, as a line's visible end is, and after it.
        assertTrue(ends("ChatGPT で続行", 7))
        assertTrue(ends("ChatGPT で続行", 8))
        assertTrue(ends("Продолжить с ChatGPT", 10, russian))
    }

    /** Whether the dictionary ends a word there, so a refusal below is [endsAWord]'s and not the dictionary's. */
    private fun endsByTheDictionary(text: String, end: Int, language: Locale = Locale.JAPANESE): Boolean {
        val words = BreakIterator.getWordInstance(language)
        words.setText(text)
        return words.isBoundary(end)
    }

    /** "ー", "。" and "，" are in no script of their own, or, "，", in none: they still end a word of Chinese or Japanese beside them. */
    @Test
    fun aMarkBetweenWordsOfChineseOrJapaneseDoesNotHideTheirEnd() {
        // "ー" is in Hiragana and Katakana, "。" and "「" in Han, kana and more; "，" is in none, but in the block of fullwidth forms.
        assertTrue(ends("サーバー接続", 4))
        assertTrue(ends("继续，使用", 2, Locale.CHINESE))
        assertTrue(ends("继续，使用", 3, Locale.CHINESE))
        assertTrue(ends("接続。次", 3))
        assertTrue(ends("接続。次", 2))
        assertTrue(ends("接続「次」", 2))
    }

    @Test
    fun aMarkIsNotChineseOrJapaneseBesideWhatIsWrittenInAnotherScript() {
        for ((text, end) in listOf("ABC，继续" to 3, "ABCサーバー" to 3, "3サーバー" to 1, "サーバー3" to 4, "３サーバー" to 1, "サーバー３" to 4, "继续,使用" to 2, "继续,使用" to 3)) {
            assertTrue("the dictionary ends a word of $text at $end", endsByTheDictionary(text, end, Locale.CHINESE))
            assertFalse("$text at $end", ends(text, end, Locale.CHINESE))
        }
        assertTrue(endsByTheDictionary("계속，하기", 2, Locale.KOREAN))
        assertFalse(ends("계속，하기", 2, Locale.KOREAN))
    }

    @Test
    fun aWordWithNoSpaceInItIsNotBroken() {
        assertFalse(ends("Continue", 7, Locale.ENGLISH))
        // Korean's "ChatGPT로" is one word, though Unicode ends a word at its change of script.
        assertFalse(ends("ChatGPT로 계속하기", 7, Locale.KOREAN))
        assertFalse(ends("ABC继续", 3, Locale.CHINESE))
        assertFalse(ends("继续ABC", 2, Locale.CHINESE))
    }

    @Test
    fun chineseAndJapaneseBreakWhereTheirDictionaryEndsAWord() {
        assertTrue(ends("继续使用", 2, Locale.CHINESE))
        assertFalse(ends("继续使用", 1, Locale.CHINESE))
        assertTrue(ends("で続行", 1))
        assertFalse(ends("続行", 1))
        // Katakana, a third script written with none: "ク" is in no other, and "接" is Han.
        assertTrue(ends("ネットワーク接続", 6))
        assertFalse(ends("ネットワーク", 2))
        // Hiragana to Han.
        assertTrue(ends("で続行 ネットワーク", 1))
    }

    /** Where the app's language isn't the phone's: Android 12 and older wrap the screen in it, and Android 13 sets it itself. */
    @Test
    fun theLanguageIsTheAppsOnOlderAndroid() {
        val older = Build.VERSION_CODES.S_V2
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        AppLanguage.set(activity, "ko", older)
        assertEquals("ko", languageOf(AppLanguage.wrap(app, older)))
    }

    @Test
    fun theLanguageIsTheAppsOnNewerAndroid() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        AppLanguage.set(activity, "ko")
        assertEquals("ko", languageOf(AppLanguage.words(app)))
    }

    @Test
    fun withNoAppLanguageItIsThePhones() {
        assertEquals("en", languageOf(app))
    }

    private val app: Context = ApplicationProvider.getApplicationContext()

    /** The language a label read from [context]'s resources is judged in, with the phone's own set to English. */
    private fun languageOf(context: Context): String {
        assertEquals("en", Locale.getDefault().language)
        var language: Locale? = null
        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalResources provides context.resources) { language = wholeWords(14.sp).language }
        }
        composeRule.waitForIdle()
        return checkNotNull(language).language
    }

    @After
    fun forgetTheLanguage() {
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        Robolectric.buildActivity(Activity::class.java).setup().get().let { AppLanguage.set(it, null) }
    }

    @Test
    fun twoAreEqualWhenTheyGiveTheSameSizes() {
        val one = WholeWords(14.sp, russian, 8.dp)
        assertEquals(one, WholeWords(14.sp, russian, 8.dp))
        assertEquals(one.hashCode(), WholeWords(14.sp, russian, 8.dp).hashCode())
        assertNotEquals(one, WholeWords(15.sp, russian, 8.dp))
        assertNotEquals(one, WholeWords(14.sp, Locale.ENGLISH, 8.dp))
        assertNotEquals(one, WholeWords(14.sp, russian, 9.dp))
        assertNotEquals(one, WholeWords(14.sp))
        assertEquals(WholeWords(14.sp), WholeWords(14.sp))
        assertNotEquals(one, Any())
    }
}
