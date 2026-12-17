package com.astrovm.crosstune

import android.icu.lang.UScript
import android.icu.text.BreakIterator
import android.os.Build
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * A setting's [label] with what it's set to, [value], beside it on the right, or under it once the
 * two no longer fit side by side: at a big font or in a long language, the label keeps half the row
 * or all it needs, and never less than its longest word, so it's never squeezed to a word, or part of
 * one, a line beside a long value.
 */
@Composable
internal fun LabelAndValue(label: @Composable () -> Unit, modifier: Modifier = Modifier, gap: Dp = 12.dp, value: @Composable () -> Unit) {
    Layout(contents = listOf(label, value), modifier = modifier, measurePolicy = LabelAndValuePolicy(gap))
}

private class LabelAndValuePolicy(private val gap: Dp) : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val label = measurables[0].single()
        val value = measurables[1].single()
        val space = gap.roundToPx()
        // Asked how tall it is at no width in particular, it's side by side.
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else label.maxIntrinsicWidth(Constraints.Infinity) + space + value.maxIntrinsicWidth(Constraints.Infinity)
        val valueWidth = value.maxIntrinsicWidth(Constraints.Infinity).coerceAtMost(width)
        // Half the row, or less if it needs less, but never less than its longest word.
        val labelNeeds = maxOf(minOf(label.maxIntrinsicWidth(Constraints.Infinity), width / 2), label.minIntrinsicWidth(Constraints.Infinity))
        if (valueWidth + space + labelNeeds <= width) {
            val shown = value.measure(Constraints(maxWidth = valueWidth))
            val labelWidth = width - shown.width - space
            val named = label.measure(Constraints(minWidth = labelWidth, maxWidth = labelWidth))
            val height = maxOf(named.height, shown.height).coerceAtLeast(constraints.minHeight)
            return layout(width, height) {
                named.placeRelative(0, (height - named.height) / 2)
                shown.placeRelative(width - shown.width, (height - shown.height) / 2)
            }
        }
        val named = label.measure(Constraints(maxWidth = width))
        val shown = value.measure(Constraints(maxWidth = width))
        val below = STACKED_GAP.roundToPx()
        return layout(width, (named.height + below + shown.height).coerceAtLeast(constraints.minHeight)) {
            named.placeRelative(0, 0)
            shown.placeRelative(0, named.height + below)
        }
    }

    // Narrowest stacked, widest side by side.
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        maxOf(measurables[0].single().minIntrinsicWidth(height), measurables[1].single().maxIntrinsicWidth(height))

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        measurables[0].single().maxIntrinsicWidth(height) + gap.roundToPx() + measurables[1].single().maxIntrinsicWidth(height)
}

/**
 * A [LabelAndValue]'s value: its [mark] if it has one, its [words] and its [chevron] in a row, the mark and the chevron measured first, so
 * the words get what they leave of the row: [words] is handed that room, in pixels, and as many lines as it needs keep the chevron after
 * them. [oneLine] is how wide the words are on a line, for a row that is asked how wide it would like to be. It reads only what it's
 * handed, so it's never recomposed alone.
 */
@NonRestartableComposable
@Composable
internal fun MarkedValue(oneLine: Int, mark: (@Composable () -> Unit)?, chevron: @Composable () -> Unit, words: @Composable (room: Int) -> Unit) {
    Layout(contents = listOf(mark ?: {}, chevron, { BoxWithConstraints { words(constraints.maxWidth) } }), measurePolicy = MarkedValuePolicy(oneLine))
}

private class MarkedValuePolicy(private val oneLine: Int) : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val limit = Constraints(maxWidth = constraints.maxWidth)
        val mark = measurables[0].firstOrNull()?.measure(limit)
        val chevron = measurables[1].single().measure(limit)
        val taken = (mark?.width ?: 0) + chevron.width
        // In a narrow split window even the mark and arrow may not fit beside a single letter.
        if (constraints.maxWidth - taken < minOf(oneLine, 24.dp.roundToPx())) {
            val words = measurables[2].single().measure(limit)
            val above = mark?.height ?: 0
            val height = (above + words.height + chevron.height).coerceIn(constraints.minHeight, constraints.maxHeight)
            return layout(constraints.maxWidth, height) {
                mark?.placeRelative(0, 0)
                words.placeRelative(0, above)
                chevron.placeRelative(constraints.maxWidth - chevron.width, above + words.height)
            }
        }
        val words = measurables[2].single().measure(Constraints(maxWidth = if (constraints.hasBoundedWidth) (constraints.maxWidth - taken).coerceAtLeast(0) else Constraints.Infinity))
        val height = maxOf(mark?.height ?: 0, chevron.height, words.height).coerceAtLeast(constraints.minHeight)
        return layout((taken + words.width).coerceIn(constraints.minWidth, constraints.maxWidth), height) {
            mark?.placeRelative(0, Alignment.CenterVertically.align(mark.height, height))
            words.placeRelative(mark?.width ?: 0, Alignment.CenterVertically.align(words.height, height))
            chevron.placeRelative((mark?.width ?: 0) + words.width, Alignment.CenterVertically.align(chevron.height, height))
        }
    }

    // The narrowest it can be is as wide as it is on a line: how the words wrap is only known once they are measured in a room, so no parent is
    // told they can, and none asks (a row beside its name measures the widest; a row under it hands the room).
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int = maxIntrinsicWidth(measurables, height)

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        (measurables[0].firstOrNull()?.maxIntrinsicWidth(height) ?: 0) + measurables[1].single().maxIntrinsicWidth(height) + oneLine
}

/** A value in the largest size that keeps its words whole. Screen readers get the original text, not its layout hints. */
@Composable
@NonRestartableComposable
internal fun FittedValueText(value: String, style: TextStyle, room: Int) {
    val valueStyle = style.copy(color = MaterialTheme.colorScheme.primary)
    val measurer = rememberTextMeasurer()
    val fontScale = LocalDensity.current.fontScale
    val (drawn, fitted) = remember(value, valueStyle, room, measurer, fontScale) {
        val measured = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || needsKoreanBreaks(value)) joinValueWords(value) else value
        fitWords(value, measured, valueStyle, room, fontScale, measurer)
    }
    Text(text = drawn, style = fitted, modifier = Modifier.testTag(MENU_VALUE_TAG))
}

// Android 13 introduced phrase breaks, but older versions with that option still split Korean words.
internal fun needsKoreanBreaks(text: String) =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA && text.codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HANGUL }

private fun fitWords(
    value: String,
    measured: String,
    style: TextStyle,
    room: Int,
    fontScale: Float,
    measurer: TextMeasurer
): Pair<AnnotatedString, TextStyle> {
    val fitted = fittedValueStyle(measured, style, room, fontScale, measurer)
    val drawn = if (measured == value) {
        AnnotatedString(value)
    } else {
        val lines = measurer.measure(measured, fitted, constraints = Constraints(maxWidth = room))
        valueAtBreaks(value, measured, lines)
    }
    return drawn to fitted
}

/**
 * Use word joiners only to find the breaks. A paragraph boundary puts the next word
 * on a new line without moving the character offsets Android uses for accessibility,
 * while keeping the original paragraph direction across synthetic breaks.
 */
internal fun valueAtBreaks(value: String, measured: String, lines: TextLayoutResult): AnnotatedString =
    valueAtBreaks(AnnotatedString(value), measured, lines)

internal fun valueAtBreaks(value: AnnotatedString, measured: String, lines: TextLayoutResult): AnnotatedString = buildAnnotatedString {
    append(value)
    var start = 0
    var paragraphStart = 0
    var end = 0
    var at = 0
    for (line in 1 until lines.lineCount) {
        while (at < lines.getLineStart(line)) {
            if (end < value.length && measured[at] == value[end]) end++
            at++
        }
        if (end > start && value[end - 1] != '\n') {
            addStyle(paragraphStyle(measured, lines, paragraphStart, at), start, end)
            start = end
            paragraphStart = at
        }
    }
    if (start < value.length) {
        addStyle(paragraphStyle(measured, lines, paragraphStart, measured.length), start, value.length)
    }
}

// Compose puts each ParagraphStyle on a new line, so spans with '\n' stay together.
// Only if a soft-wrapped line is followed by an opposite-direction paragraph after '\n'
// must we fall back to TextDirection.Content.
private fun paragraphStyle(measured: String, lines: TextLayoutResult, measuredStart: Int, measuredEnd: Int): ParagraphStyle {
    val direction = lines.getParagraphDirection(measuredStart)
    val sameDirection = (measuredStart until measuredEnd - 1).all { at ->
        measured[at] != '\n' || measured[at + 1] == '\n' || lines.getParagraphDirection(at + 1) == direction
    }
    return if (sameDirection) {
        ParagraphStyle(textDirection = if (direction == ResolvedTextDirection.Rtl) TextDirection.Rtl else TextDirection.Ltr)
    } else {
        ParagraphStyle()
    }
}

/** Between a label and the value under it. */
private val STACKED_GAP = 2.dp

/**
 * A [LabelAndValue] label's words. Android keeps "Song-Probleme" on one line unless words may be
 * hyphenated, so a label broke inside it at a big font; and a word wider than the whole row, as
 * "automáticamente" at the biggest, is hyphenated rather than cut at its last letter that fits.
 */
@Composable
internal fun LabelText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    Text(text = text, style = style.copy(hyphens = Hyphens.Auto), modifier = modifier)
}

/**
 * A label fitted in its row, as in Settings, and as Things to fix and Recent on the main screen: at a big font, smaller, down
 * to its usual size, rather than broken inside a word. Other text keeps its own size.
 */
@Composable
@NonRestartableComposable
internal fun SettingLabel(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    if (needsKoreanBreaks(text)) {
        KoreanLabel(text, style, modifier)
    } else {
        Text(
            text = text,
            style = style.copy(hyphens = Hyphens.Auto, lineBreak = valueLineBreak(text, style)),
            autoSize = LabelSize(style),
            modifier = modifier
        )
    }
}

@Composable
private fun KoreanLabel(text: String, style: TextStyle, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val fontScale = LocalDensity.current.fontScale
    // Ask for space and draw the label with the same word breaks and text measurer.
    val measured = remember(text) { joinValueWords(text) }
    val widths = remember(text, style, measurer, fontScale) {
        LabelWidths(
            word = text.split(' ').fold(0) { widest, word -> maxOf(widest, measurer.measure(word, style).size.width) },
            whole = measurer.measure(text, style).size.width,
            heightAt = { width ->
                val room = width.coerceAtLeast(0)
                val (drawn, fitted) = fitWords(text, measured, style, room, fontScale, measurer)
                measurer.measure(drawn, fitted, constraints = Constraints(maxWidth = room)).size.height
            }
        )
    }
    Layout(modifier = modifier, measurePolicy = widths, content = {
        BoxWithConstraints(propagateMinConstraints = true) {
            val room = constraints.maxWidth
            val (drawn, fitted) = remember(text, style, room, measurer, fontScale) {
                fitWords(text, measured, style, room, fontScale, measurer)
            }
            Text(text = drawn, style = fitted)
        }
    })
}

/** A row asks how much space to leave before the label knows its width. BoxWithConstraints cannot answer that itself. */
private class LabelWidths(private val word: Int, private val whole: Int, private val heightAt: (Int) -> Int) : MeasurePolicy {
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) = word
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) = whole
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) = heightAt(width)
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) = heightAt(width)

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val label = measurables.single().measure(constraints)
        return layout(label.width, label.height) { label.placeRelative(0, 0) }
    }
}

/** Fit the actual lines between words without shrinking the label below its size at the usual font. */
private data class LabelSize(val style: TextStyle) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit =
        wholeWordsSize(style, fontScale) { performLayout(constraints, text, it) }
}

/** The largest size, from [style]'s down to its usual one, at which the lines [linesAt] lays out end between words. */
private fun wholeWordsSize(style: TextStyle, fontScale: Float, linesAt: (TextUnit) -> TextLayoutResult): TextUnit =
    largestSize(style, fontScale) { sized ->
        val lines = linesAt(sized.fontSize)
        endsAtWords(lines.layoutInput.text.text, (0 until lines.lineCount - 1).map { lines.getLineEnd(it, visibleEnd = true) })
    }

/**
 * A page's title in a short window, as a split screen or a phone on its side, where at a big font it took two lines and pushed
 * the arrow, the logo and the actions onto rows of their own, half the window (Issue #1528). It's the largest size, from its own
 * down to its usual one, that keeps it on one line, or where even that takes more, whose lines end between words. Its line
 * height goes with it. It asks the bar for no more than its longest word at its usual size, so what leads it stays beside it.
 */
@Composable
internal fun ShortWindowTitle(text: String, style: TextStyle) {
    // Its line height in its own size, so a smaller title is a shorter bar.
    val sized = remember(style) { style.copy(lineHeight = (style.lineHeight.value / style.fontSize.value).em) }
    val measurer = rememberTextMeasurer()
    val fontScale = LocalDensity.current.fontScale
    val word = remember(text, sized, measurer, fontScale) {
        val usual = sized.copy(fontSize = minOf(sized.fontSize.value / fontScale, sized.fontSize.value).sp)
        text.split(' ').fold(0) { widest, each -> maxOf(widest, measurer.measure(each, usual).size.width) }
    }
    Layout(measurePolicy = remember(word) { TitleWidth(word) }, content = {
        Text(text = text, style = sized.copy(hyphens = Hyphens.Auto), autoSize = TitleSize(sized))
    })
}

/** One line, at the largest size that keeps it to one, else [wholeWordsSize]'s. */
internal data class TitleSize(val style: TextStyle) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        val oneLine = largestSize(style, fontScale) { performLayout(constraints, text, it.fontSize).lineCount == 1 }
        if (performLayout(constraints, text, oneLine).lineCount == 1) return oneLine
        return wholeWordsSize(style, fontScale) { performLayout(constraints, text, it) }
    }
}

/** [ShortWindowTitle]'s narrowest: its longest word at its usual size, [word] pixels. */
private class TitleWidth(private val word: Int) : MeasurePolicy {
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) = word

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val title = measurables.single().measure(constraints)
        return layout(title.width, title.height) { title.placeRelative(0, 0) }
    }
}

/**
 * An icon, or a step's number, [lead], with its [words] beside it; or the icon over the words where a
 * word of theirs wouldn't fit beside it, as at the biggest font, so no word is broken to make room.
 * Kept [whole], the words go under the icon unless all of them fit beside it on one line, as a button's
 * one word, which a line break would split, can't be broken into lines like a sentence can; and under it,
 * they're both in the middle, as a button's are.
 */
@Composable
internal fun LeadAndWords(lead: @Composable () -> Unit, modifier: Modifier = Modifier, gap: Dp = 12.dp, top: Boolean = false, whole: Boolean = false, words: @Composable () -> Unit) {
    Layout(contents = listOf(lead, words), modifier = modifier, measurePolicy = LeadAndWordsPolicy(gap, top, whole))
}

/** Beside the words, the icon is in the middle of them, or at their [top] where more goes under them. */
private class LeadAndWordsPolicy(private val gap: Dp, private val top: Boolean, private val whole: Boolean) : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val icon = measurables[0].single()
        val text = measurables[1].single()
        val space = gap.roundToPx()
        // Asked how tall it is at no width in particular, it's side by side.
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else icon.maxIntrinsicWidth(Constraints.Infinity) + space + text.maxIntrinsicWidth(Constraints.Infinity)
        val shown = icon.measure(Constraints(maxWidth = width))
        val needs = if (whole) text.maxIntrinsicWidth(Constraints.Infinity) else text.minIntrinsicWidth(Constraints.Infinity)
        if (shown.width + space + needs <= width) {
            val said = text.measure(Constraints(maxWidth = width - shown.width - space))
            val height = maxOf(shown.height, said.height).coerceAtLeast(constraints.minHeight)
            return layout((shown.width + space + said.width).coerceIn(constraints.minWidth, width), height) {
                shown.placeRelative(0, if (top) 0 else (height - shown.height) / 2)
                said.placeRelative(shown.width + space, if (top) 0 else (height - said.height) / 2)
            }
        }
        val said = text.measure(Constraints(maxWidth = width))
        val below = STACKED_GAP.roundToPx()
        val wide = maxOf(shown.width, said.width).coerceIn(constraints.minWidth, width)
        // A button's one word, kept whole, is in the middle under its icon, as the button centres the word's lines;
        // a row's words start under their icon, at the row's start.
        return layout(wide, (shown.height + below + said.height).coerceAtLeast(constraints.minHeight)) {
            shown.placeRelative(if (whole) (wide - shown.width) / 2 else 0, 0)
            said.placeRelative(if (whole) (wide - said.width) / 2 else 0, shown.height + below)
        }
    }

    // Narrowest with the icon over the words, widest beside them.
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        maxOf(measurables[0].single().maxIntrinsicWidth(height), measurables[1].single().minIntrinsicWidth(height))

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        measurables[0].single().maxIntrinsicWidth(height) + gap.roundToPx() + measurables[1].single().maxIntrinsicWidth(height)
}

/**
 * For a [Text]'s `autoSize`: its [largest] size, or the biggest one below it at which the text breaks
 * only between words.
 *
 * With a [language] (a label whose language is known), it steps down to [smallest] in dp so a large
 * font scale does not raise the floor above what fits a narrow button, as "Продолжить" in Settings at
 * 200 dp and the largest font. Words are what spaces separate, as in Korean's "ChatGPT로", and in
 * Chinese and Japanese, written with none, what the [language]'s dictionary says they are.
 *
 * With no [language] (text in any language, such as a song's title), it uses Android's line breaks
 * down to 8 sp, so a title without spaces breaks between its characters at full size.
 */
internal data class WholeWords(
    private val largest: TextUnit,
    val language: Locale? = null,
    private val smallest: Dp = 8.dp
) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit =
        if (language == null) {
            wholeWordsSize(text.text, largest, kept = emptySet(), fits = { true }) { performLayout(constraints, text, it) }
        } else {
            val words = BreakIterator.getWordInstance(language)
            words.setText(text.text)
            val floor = minOf(largest.value, smallest.toSp().value)
            wholeWordsSize(largest.value, floor) { performLayout(constraints, text, it.sp).breaksInsideAWord(words) }.sp
        }
}

/**
 * [WholeWords] for a label in the language of the screen's own resources, the one its words are read in:
 * the app's language, which on Android 12 and older is not the phone's `Locale.getDefault()`.
 */
@Composable
internal fun wholeWords(largest: TextUnit): WholeWords = WholeWords(largest, LocalResources.current.configuration.locales[0])

/**
 * The size [WholeWords] takes: [largest], or half a step less at a time, until [breaks] is false at it. [smallest]
 * is the answer where it never is, with no need to try it.
 */
internal fun wholeWordsSize(largest: Float, smallest: Float, breaks: (Float) -> Boolean): Float {
    var size = largest
    while (size > smallest && breaks(size)) size -= FITTING_STEP
    return size.coerceAtLeast(smallest)
}

/** How much smaller, in sp, each size [WholeWords] tries is than the last. */
internal const val FITTING_STEP = 0.5f

/** Whether a line ends where no word does. */
private fun TextLayoutResult.breaksInsideAWord(words: BreakIterator): Boolean {
    val text = layoutInput.text.text
    return (0 until lineCount - 1).any { !endsAWord(text, getLineEnd(it, visibleEnd = true), words) }
}

/** At a space, or between words of a language written with none, as its dictionary finds them. */
internal fun endsAWord(text: String, end: Int, words: BreakIterator): Boolean =
    text[end].isWhitespace() || text[end - 1].isWhitespace() ||
        (words.isBoundary(end) && unspaced(text.codePointBefore(end)) && unspaced(text.codePointAt(end)))

/**
 * Han, kana, and the marks written between them: written with no spaces between words. Kana and Han by script
 * extensions, as "ー", "。" and "「" are in no script of their own but in these, and so end or start a word beside them.
 * "，" is in none at all, so a mark in the block of fullwidth forms is taken as theirs; a Latin letter, a digit, one in
 * fullwidth, or ASCII punctuation is not.
 */
private fun unspaced(codePoint: Int): Boolean = UNSPACED.any { UScript.hasScript(codePoint, it) } || (Character.UnicodeBlock.of(codePoint) == FULLWIDTH && !Character.isLetterOrDigit(codePoint))

private val UNSPACED = intArrayOf(UScript.HAN, UScript.HIRAGANA, UScript.KATAKANA)

private val FULLWIDTH = Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
