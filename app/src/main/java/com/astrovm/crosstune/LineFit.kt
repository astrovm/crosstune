package com.astrovm.crosstune

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** How wide a song's lines are laid out, in pixels: a list of them says, and none is narrower than that by default. */
internal val LocalLineRoom = staticCompositionLocalOf { Int.MAX_VALUE }

/**
 * The style a song's line, its [text], is drawn in, in the room [LocalLineRoom] gives it: [style] where Android lays it out with each word
 * whole. At a big font in a narrow window a word can be wider than the line, and Android then breaks it anywhere, or lets it run past the
 * edge: such a line is made smaller, as little as it takes, so the word is whole again. It's worked out again only when what it reads
 * changes, so a line keeps its size as it scrolls or is lit.
 */
@Composable
internal fun rememberFittingStyle(text: String, style: TextStyle): TextStyle {
    val fit = rememberLineFit(LocalLineRoom.current, sized = false)
    return remember(fit, text, style) { fit(text, style) }
}

/**
 * A song's [words], a line to a row, drawn in [style] in a [room] in pixels: a line with a word too wide for it made smaller, as
 * [rememberFittingStyle] makes it, and every other line as it is.
 */
@Composable
internal fun rememberFittingLines(words: String, style: TextStyle, room: Int): AnnotatedString {
    val fit = rememberLineFit(room, sized = true)
    return remember(fit, words, style) {
        buildAnnotatedString {
            words.split('\n').forEachIndexed { index, line ->
                if (index > 0) append('\n')
                val fitted = fit(line, style)
                if (fitted === style) append(line) else withStyle(sizeOf(fitted)) { append(line) }
            }
        }
    }
}

/**
 * How a line is fitted in a [room] in pixels at the density and fonts in use, by [fittingStyle]: measured as it's drawn, in the style it's
 * given, or [sized] by a span over the style of the words around it, which Android draws a little wider at a big font.
 */
@Composable
private fun rememberLineFit(room: Int, sized: Boolean): (String, TextStyle) -> TextStyle {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(measurer, density, room, sized) {
        { text, style ->
            // Half its size at the usual font, the smallest it gets, is still read with ease from a phone held close.
            val smallest = with(density) { (style.fontSize.value * SMALLEST_SHARE).dp.toSp() }
            fittingStyle(text, style, smallest) { tried ->
                val laid = if (sized) measurer.measure(buildAnnotatedString { withStyle(sizeOf(tried)) { append(text) } }, style, constraints = Constraints(maxWidth = room))
                else measurer.measure(text, tried, constraints = Constraints(maxWidth = room))
                laid.hasWordsWhole(text, room)
            }
        }
    }
}

private fun sizeOf(style: TextStyle) = SpanStyle(fontSize = style.fontSize)

/** The smallest a line is made, beside its size at the usual font. */
private const val SMALLEST_SHARE = 0.5f

/** Whether every row of a [text] laid out so ends between words and stays in its [room]. */
private fun TextLayoutResult.hasWordsWhole(text: String, room: Int): Boolean =
    endsBetweenWords(text, (0 until lineCount - 1).map { getLineEnd(it, visibleEnd = true) }) && rowsInRoom((0 until lineCount).map { getLineLeft(it)..getLineRight(it) }, room)

/**
 * [style], or the largest size a step smaller than it down to [smallest] at which [fits] holds for a line's [text], with its rows as far apart for
 * that size. Where it doesn't hold even then, [smallest], with Android's hyphens, so a word too long for any size is broken with one rather than
 * anywhere. Chinese, Japanese and Korean break between letters anyway, so they keep their size.
 */
internal fun fittingStyle(text: String, style: TextStyle, smallest: TextUnit, fits: (TextStyle) -> Boolean): TextStyle {
    if (text.codePoints().anyMatch { Character.UnicodeScript.of(it) in BROKEN_BETWEEN_LETTERS } || fits(style)) return style
    val largest = style.fontSize.value
    fun sized(step: Int) = (largest - step * SIZE_STEP).let { size -> style.copy(fontSize = size.sp, lineHeight = style.lineHeight * (size / largest)) }
    val steps = ((largest - smallest.value) / SIZE_STEP).toInt()
    if (!fits(sized(steps))) return sized(steps).copy(hyphens = Hyphens.Auto)
    // Found by halves, a few measures rather than one a step. Android doesn't always lay a line out better a size smaller, as a word just
    // too wide can be left running past the edge, so the size kept is always one measured to fit: the smallest at first.
    var low = 1
    var high = steps
    while (low < high) {
        val middle = (low + high) / 2
        if (fits(sized(middle))) high = middle else low = middle + 1
    }
    return sized(high)
}

/** How much smaller each size tried is, in sp. */
private const val SIZE_STEP = 0.25f

private val BROKEN_BETWEEN_LETTERS = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL)

/** Whether each row of a [text] that [ends] at those places ends between two words: at a space, or after a hyphen, a dash or a slash. */
internal fun endsBetweenWords(text: String, ends: List<Int>): Boolean =
    ends.all { end -> text.getOrNull(end)?.isWhitespace() != false || text.getOrNull(end - 1)?.let { it.isWhitespace() || it in BREAKS_AFTER } == true }

private const val BREAKS_AFTER = "-‐–—/"

/** Whether each of the [rows], from its left edge to its right in pixels, is inside a [room] that wide. */
internal fun rowsInRoom(rows: List<ClosedFloatingPointRange<Float>>, room: Int): Boolean = rows.all { it.start >= 0f && it.endInclusive <= room }
