package com.astrovm.crosstune

import android.icu.text.BreakIterator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import java.util.Locale

/** How wide a text is drawn in a style, in pixels, at the font in use: to see whether it fits before it is laid out. */
@Composable
internal fun rememberTextWidth(): (String, TextStyle) -> Int {
    val measurer = rememberTextMeasurer()
    return remember(measurer) { { text, style -> measurer.measure(text, style).size.width } }
}

/**
 * Where each line of a text drawn in a style in a room, in pixels, ends but the last: the index in the text of what the next line starts with.
 * Android decides it, as the text is drawn, so it is asked by drawing it, in the [style] it is handed. [valueSize] hands it the style with no hyphenation,
 * and the value is drawn with the hyphenation [valueHyphens] gives it after: where that is on, Android may break a line at a hyphen of its own that is not
 * among these ends, so they are the ends of the lines drawn only where it is off, which is wherever every word fits its room.
 */
@Composable
internal fun rememberLineEnds(): (String, TextStyle, Int) -> List<Int> {
    val measurer = rememberTextMeasurer()
    return remember(measurer) {
        { text, style, room ->
            val lines = measurer.measure(text, style, constraints = Constraints(maxWidth = room))
            (0 until lines.lineCount - 1).map { lines.getLineEnd(it, visibleEnd = true) }
        }
    }
}

/**
 * The largest size, from [style]'s own down to the size it has at the usual font, at which [fits] holds for it: the first of its
 * sizes, a step smaller each, that does; the smallest where none does. It's worked out again when [style], the density or [key] changes. [key]
 * is what [fits] depends on besides those two: the text measurer it asks, which has more than the density in it (the layout direction and
 * the font family resolver too), and what it asks the measurer about.
 */
@Composable
internal fun rememberLargestSize(style: TextStyle, key: Any?, fits: (TextStyle) -> Boolean): TextUnit {
    val density = LocalDensity.current
    return remember(style, density, key) { largestSize(style, density.fontScale, fits) }
}

/** [rememberLargestSize] for a font that is [fontScale] times the usual. */
internal fun largestSize(style: TextStyle, fontScale: Float, fits: (TextStyle) -> Boolean): TextUnit {
    val largest = style.fontSize.value
    val smallest = minOf(largest / fontScale, largest)
    val sizes = (0..((largest - smallest) / SIZE_STEP).toInt()).map { largest - it * SIZE_STEP }
    return (sizes.firstOrNull { size -> fits(style.copy(fontSize = size.sp)) } ?: smallest).sp
}

/** How much smaller each try at a size is, in sp. */
private const val SIZE_STEP = 0.25f

/**
 * The size a [value] is drawn in, so none of its words has to be broken to fit its [room] in pixels, as [widthOf] measures them: the size of [style], or
 * smaller, down to its size at the usual font. A word ends at a space, or after a hyphen, which it keeps. A text in letters Android breaks a line between,
 * as Chinese, Japanese and Korean, is asked instead where its lines end, as [endsOf] says: none may end inside a word. Those scripts have no space to
 * make a word of, so a text of one is as wide as the whole of it, and that is no reason for a smaller size where its lines end between phrases. Android
 * breaks them where the room runs out, not only where a word ends, so a size where every word fits is not enough, and the ends decide alone.
 */
internal fun valueSize(value: String, style: TextStyle, room: Int, fontScale: Float, widthOf: (String, TextStyle) -> Int, endsOf: (String, TextStyle, Int) -> List<Int>): TextUnit =
    largestSize(style, fontScale) { sized ->
        if (isBrokenBetweenLetters(value)) endsAtWords(value, endsOf(value, sized.copy(hyphens = Hyphens.None), room)) else wordsOf(value).all { widthOf(it, sized) <= room }
    }

/** Whether some of a [text] is in a script Android breaks a line inside of, as the room runs out: Han, Hangul, Hiragana and Katakana. */
internal fun isBrokenBetweenLetters(text: String): Boolean = text.codePoints().anyMatch { Character.UnicodeScript.of(it) in BROKEN_BETWEEN_LETTERS }

private val JOINED_SCRIPTS = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)
private val BROKEN_BETWEEN_LETTERS = JOINED_SCRIPTS + Character.UnicodeScript.HANGUL

internal const val WORD_JOINER = '\u2060'

/** On Android without phrase breaks, give its line breaker the word boundaries it is missing. Hangul keeps its existing layout. */
internal fun joinValueWords(value: String): String =
    // A Korean name keeps its own layout without changing how an adjacent Japanese name wraps.
    value.split(", ").joinToString(", ", transform = ::joinSingleValue)

private fun joinSingleValue(value: String): String {
    if (value.codePoints().noneMatch { Character.UnicodeScript.of(it) in JOINED_SCRIPTS }) return value
    if (value.codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HANGUL }) return value
    val words = valueWordBreaks(value)
    // A word joiner must not come between a letter and a mark that forms its glyph.
    val characters = valueCharacterBreaks(value)
    return buildString {
        var start = 0
        while (start < value.length) {
            val end = characters.following(start)
            append(value, start, end)
            if (end < value.length && joinsAcross(value, start, end) && !endsAWord(value, end, words, characters)) append(WORD_JOINER)
            start = end
        }
    }
}

private fun joinsAcross(value: String, before: Int, after: Int) =
    Character.UnicodeScript.of(value.codePointAt(before)) in JOINED_SCRIPTS || Character.UnicodeScript.of(value.codePointAt(after)) in JOINED_SCRIPTS

private fun valueWordBreaks(text: String) = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(text) }

private fun valueCharacterBreaks(text: String) = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }

private fun endsAWord(text: String, end: Int, words: BreakIterator, characters: BreakIterator) = words.isBoundary(end) && !splitsAWord(text, end, characters)

/**
 * Whether every line of a [text] ends where a word does, as Unicode has them, which Chinese and Japanese have without spaces: a hyphen ends one too.
 * [ends] are where the lines end. A line is not to end where Unicode has a boundary but the reader has none: inside a run of Hangul, between Latin
 * or a number and the Hangul that follows it ("YouTube Music|에서", "150|개"), before a counter ("150|個"), or when a Japanese particle or small
 * kana follows a letter or a number.
 */
internal fun endsAtWords(text: String, ends: List<Int>): Boolean {
    if (ends.isEmpty()) return true
    val plain = text.replace(WORD_JOINER.toString(), "")
    val words = valueWordBreaks(plain)
    val characters = valueCharacterBreaks(plain)
    return ends.all { end ->
        val plainEnd = if (plain.length == text.length) end else (0 until end).count { text[it] != WORD_JOINER }
        endsAWord(plain, plainEnd, words, characters)
    }
}

/** Whether a Unicode word boundary at [end] in [text] still splits a word of a reader's. */
private fun splitsAWord(text: String, end: Int, characters: BreakIterator): Boolean {
    if (end <= 0 || end >= text.length) return false
    val before = text.codePointBefore(end)
    val after = text.codePointAt(end)
    val script = Character.UnicodeScript.of(after)
    val afterWord = Character.isLetterOrDigit(before)
    val hangul = script == Character.UnicodeScript.HANGUL && afterWord
    val counter = after in HAN_COUNTERS && Character.isDigit(before)
    val kana = script == Character.UnicodeScript.HIRAGANA || after == PROLONGED_SOUND || after in SMALL_KANA
    // A mark or variation selector can be the last code point, but the letter at the start is what holds the kana.
    val particle = kana && Character.isLetterOrDigit(text.codePointAt(characters.preceding(end)))
    return hangul || counter || particle
}

/** The app's Japanese and Chinese counters and common suffixes for dates, time, people and quantities in custom names. */
private val HAN_COUNTERS = "個个曲首件回本枚年月日人秒分歩步条條項项次张張".codePoints().toArray().toSet()

private const val PROLONGED_SOUND = 'ー'.code
private val SMALL_KANA = "ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ".codePoints().toArray().toSet()

/**
 * How a [value] breaks its lines, drawn in [style]: Korean and Japanese by phrase, as Android 13 and later have it, so a line ends between the phrases
 * of the words and not between two letters of one, as "시스템 기" / "본값" has it. Android before 13 ignores it. Any other has its own rule, so Latin breaks as it did.
 */
internal fun valueLineBreak(value: String, style: TextStyle): LineBreak =
    if (value.codePoints().anyMatch { Character.UnicodeScript.of(it) in SAID_IN_PHRASES }) LineBreak.Simple.copy(wordBreak = LineBreak.WordBreak.Phrase) else style.lineBreak

private val SAID_IN_PHRASES = setOf(Character.UnicodeScript.HANGUL, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)

/** The words of a [value]: each ends at a space, or after a hyphen, which it keeps; a text with neither, as Japanese, is one word. */
private fun wordsOf(value: String): List<String> = value.replace("-", "- ").split(' ')

/**
 * Whether a [value] drawn in [style] in a [room] may be hyphenated by Android. Its own hyphen is a place to break only where hyphenation is
 * on, as Android keeps "App-Sprache" on one line otherwise, so a value with one has it on. Any other has it on only where a word of it does not
 * fit the room whole, even in the smallest size: there it is hyphenated rather than cut off. Where every word fits, none is to be left at a
 * line's end with a hyphen of Android's own, which it may draw, hyphenation on, to fill a line a word that would fit whole on the next.
 */
internal fun valueHyphens(value: String, style: TextStyle, room: Int, widthOf: (String, TextStyle) -> Int): Hyphens =
    if ('-' in value || wordsOf(value).any { widthOf(it, style) > room }) Hyphens.Auto else Hyphens.None

/**
 * The style a value is drawn in: its line break by [valueLineBreak], its size by [valueSize], its line height with it, and its hyphenation by [valueHyphens].
 * It's worked out again only when what that reads changes: the value, its room, the style, the font scale, or the text measurer, which holds the density, the
 * layout direction and the font family resolver, so a change of any of them gives a new one.
 */
@Composable
internal fun rememberValueStyle(value: String, style: TextStyle, room: Int): TextStyle {
    val widthOf = rememberTextWidth()
    val endsOf = rememberLineEnds()
    val fontScale = LocalDensity.current.fontScale
    return remember(widthOf, endsOf, value, style, room, fontScale) {
        val phrased = style.copy(lineBreak = valueLineBreak(value, style))
        val size = valueSize(value, phrased, room, fontScale, widthOf, endsOf)
        val sized = phrased.copy(fontSize = size, lineHeight = style.lineHeight * (size.value / style.fontSize.value))
        sized.copy(hyphens = valueHyphens(value, sized, room, widthOf))
    }
}
