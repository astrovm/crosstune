package com.astrovm.crosstune

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import android.icu.util.ULocale
import android.util.LruCache
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphIntrinsics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil

/**
 * How wide [LineRoom] lays a song's lines out, its width alone, so a change of height doesn't compose them again, or null outside one: read
 * through [lineRoom]. Not a default, as Compose works a default out once and keeps it, so a test after the first would never see it worked out.
 */
private val LocalLineRoom = staticCompositionLocalOf<Constraints?> { null }

/** How wide a song's lines are laid out here, in pixels, as [LineRoom] gives it: no narrower than that outside one. */
internal val lineRoom: Int
    @Composable
    @ReadOnlyComposable
    get() = LocalLineRoom.current?.maxWidth ?: Constraints.Infinity

/** Where a test fits lines away from the screen, holding them to see a line before it's fitted, or null: read through [awayFromScreen]. */
internal val LocalFitAway = staticCompositionLocalOf<CoroutineContext?> { null }

/**
 * Where lines are fitted away from the screen: off the main thread, so a page's first frame and a list's scroll aren't held up, or where
 * [LocalFitAway] says. Not a default, as for [LocalLineRoom].
 */
internal val awayFromScreen: CoroutineContext
    @Composable
    @ReadOnlyComposable
    get() = LocalFitAway.current ?: Dispatchers.Default

/** [content], placed by [contentAlignment], its lines fitted to the width it's laid out in, to the pixel, as Android draws them there. */
@Composable
@NonRestartableComposable
internal fun LineRoom(modifier: Modifier, contentAlignment: Alignment, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier, contentAlignment) { CompositionLocalProvider(LocalLineRoom provides Constraints(maxWidth = constraints.maxWidth), content = content) }
}

/**
 * A line to fit to a room, in its [style]: plain [text], or [parts] with readings [readingScale] times its size, spaced out for those readings at
 * each size tried, as [RubyLine] spaces them.
 */
internal sealed class FitLine {
    abstract val style: TextStyle
    data class Plain(val text: AnnotatedString, override val style: TextStyle) : FitLine()
    data class Spaced(val parts: List<Ruby>, val readingScale: Float, override val style: TextStyle) : FitLine()
}

/** [rememberFittingStyle] for a line of plain [text]. */
@Composable
internal fun rememberFittingStyle(text: String, style: TextStyle): TextStyle =
    rememberFittingStyle(remember(text, style) { FitLine.Plain(AnnotatedString(text), style) })

/**
 * The style a song's [line] is drawn in, in the room [LineRoom] gives it: its style where Android lays it out with each word whole. At a big font
 * in a narrow window a word can be wider than the line, and Android then breaks it anywhere, or lets it run past the edge: such a line is made
 * smaller, as little as it takes, so the word is whole again. It's worked out again only when what it reads changes, so a line keeps its size as
 * it scrolls or is lit, and once for a line, its style and room, however often the screen opens.
 */
@Composable
internal fun rememberFittingStyle(line: FitLine): TextStyle {
    val room = lineRoom
    val fitter = rememberLineFitter()
    // Read here, so a font that loads later has the line fitted again in it.
    val typeface = fitter.typefaceOf(line.style)
    return remember(fitter, line, room, typeface) { fitter.fit(line, room) }
}

/**
 * How a line open to study is drawn, in the room [LineRoom] gives it, as its [items] lay it out: side by side, each flowing onto the next row
 * whole, each piece of one with its reading over it, [scale] times its size. See [studyFit].
 */
@Composable
internal fun rememberStudyFit(items: List<List<Ruby>>, style: TextStyle, scale: Float): StudyFit {
    val room = lineRoom
    val fitter = rememberLineFitter()
    val typeface = fitter.typefaceOf(style)
    return remember(fitter, items, style, scale, room, typeface) { fitter.fit(items, style, scale, room) }
}

/** Each of [lines] fitted to a [room] away from the screen, so a list's lines are fitted by the time it shows them. */
@Composable
@NonRestartableComposable
internal fun FitAhead(lines: List<FitLine>, room: Int) {
    val fitter = rememberLineFitter()
    val away = awayFromScreen
    LaunchedEffect(fitter, lines, room) { fitAway(away, fitter, lines, room) }
}

/** Each of [lines] fitted to a [room] by a fitter like [fitter], on [away], until the lines or their room change, as for another song. */
internal suspend fun fitAway(away: CoroutineContext, fitter: LineFitter, lines: List<FitLine>, room: Int) = withContext(away) {
    // Its own, as a measurer keeps what it measures.
    val own = fitter.another()
    lines.forEach { line ->
        ensureActive()
        own.fit(line, room)
    }
}

/** A line fitter for the density, direction, fonts and languages the screen is in. */
@Composable
private fun rememberLineFitter(): LineFitter {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val fonts = LocalFontFamilyResolver.current
    val locales = LocalLocaleList.current
    return remember(density, direction, fonts, locales) { LineFitter(fonts, locales, density, direction) }
}

/** Fits lines, measured as Android lays them out at a [density] and [direction], in the [fonts] and [locales] given. */
internal class LineFitter(private val fonts: FontFamily.Resolver, private val locales: LocaleList, private val density: Density, private val direction: LayoutDirection) {
    private val measurer = TextMeasurer(fonts, locales, density, direction, cacheSize = 0)

    /** One like this, for another thread. */
    fun another() = LineFitter(fonts, locales, density, direction)

    /**
     * How Android lays [AnnotatedString] out in a [TextStyle] in a room in pixels. A test stands in for what Robolectric never draws: hyphens that
     * break a word that fits, to even rows out, as Android's do.
     */
    @VisibleForTesting
    internal var layOut: (AnnotatedString, TextStyle, Int) -> TextLayoutResult = { text, style, room -> measurer.measure(text, style, constraints = Constraints(maxWidth = room)) }

    /** How many texts this has measured, each laid out or sized up once, so a test sees what a fit costs. */
    @VisibleForTesting
    internal var measures = 0
        private set

    /** How [text] in [style] was fitted to a [room], or null where it hasn't been yet. */
    fun fitted(text: AnnotatedString, style: TextStyle, room: Int): TextStyle? = if (room == Constraints.Infinity) style else kept[keyOf(text, style, room)]

    /**
     * What a line's fit is told apart by: what it measures, down to the typeface it's drawn in now. The typeface, not the fonts that pick it, so a
     * window made again, as when the phone turns, finds its lines fitted.
     */
    private fun keyOf(text: Any, style: TextStyle, room: Int): List<Any> =
        listOf(text, style, room, density.density, density.fontScale, direction, locales, typefaceOf(style))

    /** The typeface [style] is drawn in now: until a font that loads later does, the one drawn instead. */
    fun typefaceOf(style: TextStyle): Any =
        fonts.resolve(style.fontFamily, style.fontWeight ?: FontWeight.Normal, style.fontStyle ?: FontStyle.Normal, style.fontSynthesis ?: FontSynthesis.All).value

    /** [text] in [style], or smaller, so every word is whole in a [room] in pixels. */
    fun fit(text: AnnotatedString, style: TextStyle, room: Int): TextStyle = fit(FitLine.Plain(text, style), room)

    /** [line] in its style, or smaller, so every word is whole in a [room] in pixels. */
    fun fit(line: FitLine, room: Int): TextStyle {
        if (room == Constraints.Infinity) return line.style
        val key = when (line) {
            is FitLine.Plain -> keyOf(line.text, line.style, room)
            is FitLine.Spaced -> keyOf(line.parts, line.style, room) + line.readingScale
        }
        return kept[key] ?: when (line) {
            is FitLine.Plain -> fitting(line.text.text, line.style, room) { line.text }
            is FitLine.Spaced -> fitting(line.parts.joinToString("") { it.text }, line.style, room) { tried ->
                rubyText(line.parts, measurer.spacing(tried, readingStyle(tried, line.readingScale), density))
            }
        }.also { kept.put(key, it) }
    }

    /** [items] of a line open to study, each piece with its reading over it, [scale] times its size, laid out in a [room] in pixels: see [studyFit]. */
    fun fit(items: List<List<Ruby>>, style: TextStyle, scale: Float, room: Int): StudyFit {
        val key = keyOf(items, style, room) + scale
        return studied[key] ?: studyFit(items, style, smallestOf(style), room, ::drawn, scale, ::wideAsDrawn).also { studied.put(key, it) }
    }

    /** How wide [text] on its own is drawn in [style], to the pixel, as a text with room to spare lays it out, without laying it out. */
    private fun wideAsDrawn(text: String, style: TextStyle): Int {
        measures++
        return ceil(ParagraphIntrinsics(text, resolveDefaults(style, direction), listOf(), density, fonts, listOf(), true, locales).maxIntrinsicWidth).toInt()
    }

    /** [text] laid out in [style] in a [room] in pixels, counted. */
    private fun measured(text: AnnotatedString, style: TextStyle, room: Int = Constraints.Infinity): TextLayoutResult {
        measures++
        return layOut(text, style, room)
    }

    // Half its size at the usual font, the smallest it gets, is still read with ease from a phone held close.
    private fun smallestOf(style: TextStyle) = with(density) { (style.fontSize.value * SMALLEST_SHARE).dp.toSp() }

    private fun drawn(size: Float) = with(density) { size.sp.toPx() }

    private fun fitting(plain: String, style: TextStyle, room: Int, textAt: (TextStyle) -> AnnotatedString): TextStyle {
        val first = measured(textAt(style), style, room)
        // Most lines fit as they are, their rows ending where any line breaker may end one: those need nothing more worked out.
        if (first.rowEnds().all { surelyBreaks(plain, it) } && first.rowsInRoom(room)) return style
        val breaks = lineBreaks(plain)
        fun laid(tried: TextStyle) = if (tried === style) first else measured(textAt(tried), tried, room)
        // On one row, as wide as each run between two breaks is drawn.
        fun widths(tried: TextStyle) = measured(textAt(tried), tried).let { row -> breaks.zipWithNext { start, end -> row.widthOf(start, end) } }
        return fittingStyle(
            style, smallestOf(style), room, ::drawn,
            widest = { tried -> widths(tried).maxOrNull() ?: 0f },
            fits = { tried -> laid(tried).let { brokenRuns(it.rowEnds(), breaks).isEmpty() && it.rowsInRoom(room) } },
            hopeless = { least -> hopelessStyle(least, widths(least), room) { brokenRuns(laid(it).rowEnds(), breaks) } }
        )
    }

    private fun TextLayoutResult.rowEnds() = (0 until lineCount - 1).map { getLineEnd(it) }

    private fun TextLayoutResult.rowsInRoom(room: Int) = rowsInRoom((0 until lineCount).map { getLineLeft(it)..getLineRight(it) }, room)

    /** How wide the letters from [start] to [end] on a row are drawn, without the spaces after them: from its first letter to its last, either way. */
    private fun TextLayoutResult.widthOf(start: Int, end: Int): Float {
        val last = start + layoutInput.text.text.substring(start, end).trimEnd().length - 1
        val ends = listOf(getBoundingBox(start), getBoundingBox(last.coerceAtLeast(start)))
        return ends.maxOf { it.right } - ends.minOf { it.left }
    }
}

/** Each line fitted, kept past the list items and screens showing it, so a line scrolled to again, or a song opened again, isn't measured again. */
private val kept = LruCache<List<Any>, TextStyle>(FITS_KEPT)

/** Each line open to study, laid out, kept while it's open and for the lines opened before it. */
private val studied = LruCache<List<Any>, StudyFit>(STUDIED_KEPT)

/** Every fit forgotten, so a test sees lines fitted as they would be the first time. */
@VisibleForTesting
internal fun forgetFits() {
    kept.evictAll()
    studied.evictAll()
}

/** A few songs' lines, with their translations and Latin letters, in a style or two. */
private const val FITS_KEPT = 2048

/** A song's lines open to study, one at a time. */
private const val STUDIED_KEPT = 64

/** The smallest a line is made, beside its size at the usual font. */
private const val SMALLEST_SHARE = 0.5f

/**
 * [style], or the largest size a step smaller than it, down to [smallest], at which [fits] holds, with its rows as far apart for that size.
 * [widest] is how wide the widest run of letters the line can't be broken inside is drawn at a size: as that only gets narrower with the size,
 * and none fits a [room] narrower than it, every size it's too wide at is passed over and each smaller one is tried in turn, as Android doesn't
 * always lay a line out better a size smaller. Where none fits, [hopeless] picks how the smallest is drawn. [drawn] is how big a size in sp is
 * drawn: at a big font, Android grows big sizes less than small ones.
 */
internal fun fittingStyle(
    style: TextStyle,
    smallest: TextUnit,
    room: Int,
    drawn: (Float) -> Float,
    widest: (TextStyle) -> Float,
    fits: (TextStyle) -> Boolean,
    hopeless: (TextStyle) -> TextStyle
): TextStyle {
    if (fits(style)) return style
    val largest = style.fontSize.value
    fun sized(step: Int) = stepped(style, step)
    val last = lastStep(style, smallest)
    // Where the widest run would fit if it shrank in step with how big its letters are drawn, which it nearly does.
    val narrow = drawn(largest) * room / widest(style)
    val guess = (0..last).firstOrNull { drawn(largest - it * SIZE_STEP) <= narrow } ?: last
    val first = firstHolding(last, guess) { widest(sized(it)) <= room } ?: return hopeless(sized(last))
    return (first..last).firstOrNull { fits(sized(it)) }?.let(::sized) ?: hopeless(sized(last))
}

/**
 * How a line with a word too wide even at its [least] size is drawn: the word breaks where it runs out of room, with a hyphen where Android finds
 * one. Hyphens let Android break words that fit too, to even its rows out, so they're left off where the runs it would break, by their place, as
 * [broken] says, aren't all among those [wide]r than the [room].
 */
internal fun hopelessStyle(least: TextStyle, wide: List<Float>, room: Int, broken: (TextStyle) -> List<Int>): TextStyle =
    least.copy(hyphens = Hyphens.Auto).takeIf { hyphened -> broken(hyphened).all { wide[it] > room } } ?: least.copy(hyphens = Hyphens.None)

/** [style] a [step] of sizes smaller, with its rows as far apart for that size. */
private fun stepped(style: TextStyle, step: Int): TextStyle {
    val largest = style.fontSize.value
    val size = largest - step * SIZE_STEP
    return style.copy(fontSize = size.sp, lineHeight = style.lineHeight * (size / largest))
}

/** How many steps smaller than [style] its [smallest] size is. */
private fun lastStep(style: TextStyle, smallest: TextUnit) = ((style.fontSize.value - smallest.value) / SIZE_STEP).toInt()

/** How a line open to study is drawn: its words' [style], and the [items] it's laid out as, each flowing onto the next row whole. */
internal data class StudyFit(val style: TextStyle, val items: List<List<Ruby>>)

/**
 * [items] of a line laid out side by side, each flowing onto the next row whole, each piece of one with its reading over it, [scale] times its
 * size: in [style], or smaller, down to [smallest], so the widest fits a [room]. Each is as wide as its pieces, as [wide] measures them, or, where
 * wider, their readings in their own size: at a big font Android grows a reading's small size more than the line's. An item too wide even at the
 * smallest size is [cut] into parts that wrap, readings and all, so the line needn't be as small, and none of its pieces is squeezed; a piece too
 * wide even then breaks where it runs out of room, with a hyphen where Android finds one, the only one that breaks. [drawn] is how big a size in
 * sp is drawn.
 */
internal fun studyFit(
    items: List<List<Ruby>>,
    style: TextStyle,
    smallest: TextUnit,
    room: Int,
    drawn: (Float) -> Float,
    scale: Float,
    wide: (String, TextStyle) -> Int
): StudyFit {
    // Each text measured once a size: a line repeats its kana and marks, and each size is asked about more than once.
    val widths = HashMap<Pair<String, TextStyle>, Int>()
    fun width(text: String, tried: TextStyle) = widths.getOrPut(text to tried) { wide(text, tried) }
    fun widthOf(item: List<Ruby>, tried: TextStyle) =
        item.sumOf { piece -> maxOf(width(piece.text, tried), piece.reading?.let { width(it, readingStyle(tried, scale)) } ?: 0) }
    fun widest(laid: List<List<Ruby>>, tried: TextStyle) = laid.fold(0) { most, item -> maxOf(most, widthOf(item, tried)) }
    val least = stepped(style, lastStep(style, smallest))
    // What fits at a size fits at every size smaller, so only what doesn't is measured again.
    val laid = items.flatMap { item -> if (widthOf(item, style) > room && widthOf(item, least) > room) cut(item) { widthOf(it, least) > room } else listOf(item) }
    val tight = laid.filter { widthOf(it, style) > room }
    val fitted = fittingStyle(style, smallest, room, drawn, { widest(tight, it).toFloat() }, { widest(tight, it) <= room }) { it.copy(hyphens = Hyphens.Auto) }
    return StudyFit(fitted, laid)
}

/**
 * An [item] of a line open to study, [tooWide] for a row at any size, cut into parts that wrap: where a line breaker may break between its pieces, as
 * between the syllables of a Korean word read in parts, and either side of a piece too wide on its own, which breaks inside. A mark stays with what
 * it follows, as the sheet keeps it ([startsNoRow]), or with what it opens: a full stop ends the row of the word before it, and 」。 stay together
 * after a word too wide for any row. A part still too wide is laid out a piece at a time.
 */
internal fun cut(item: List<Ruby>, tooWide: (List<Ruby>) -> Boolean): List<List<Ruby>> {
    val text = item.joinToString("") { it.text }
    // The start is a break, even before a mark, so the first piece starts the first part.
    val breaks = lineBreaks(text).filterTo(HashSet()) { at -> at == 0 || at < text.length && !startsNoRow(text, at) }
    val alone = item.map { piece -> tooWide(listOf(piece)) }
    val afterAlone = listOf(false) + alone.dropLast(1)
    val parts = mutableListOf<MutableList<Ruby>>()
    var at = 0
    item.forEachIndexed { index, piece ->
        if (at in breaks || alone[index] || afterAlone[index]) parts += mutableListOf<Ruby>()
        parts.last() += piece
        at += piece.text.length
    }
    return parts.flatMap { part -> if (tooWide(part)) part.map(::listOf) else listOf(part) }
}

/** How much smaller each size tried is, in sp. */
private const val SIZE_STEP = 0.25f

/**
 * The first of the steps 0 to [last] that [holds] at, walked to from a [guess], where it holds at every step after one it holds at; null where it
 * holds at none.
 */
internal fun firstHolding(last: Int, guess: Int, holds: (Int) -> Boolean): Int? {
    var step = guess
    if (holds(step)) {
        while (step > 0 && holds(step - 1)) step--
        return step
    }
    while (step < last) if (holds(++step)) return step
    return null
}

/**
 * Where a row may end in [text], as ICU finds it, as Android breaks lines: between words, after a space, a hyphen or a dash, between the letters of
 * Chinese or Japanese, between words of Thai, between emoji; never at a no-break space or inside a word. Loosely, as the lyrics' rows are broken,
 * which allows the most. Its first is the start and its last the end.
 */
internal fun lineBreaks(text: String): List<Int> {
    val breaks = BreakIterator.getLineInstance(LOOSELY)
    breaks.setText(text)
    return buildList {
        var at = breaks.first()
        while (at != BreakIterator.DONE) {
            add(at)
            at = breaks.next()
        }
    }
}

/** Any language, its rows broken as loosely as Android breaks the lyrics'. */
private val LOOSELY = ULocale.ROOT.setKeywordValue("lb", "loose")

/**
 * Whether a row ending at [at] in [text] ends where every line breaker may end one, as Android's does and ICU loosely: after spaces between a
 * letter or digit and anything but an opening mark or a quote, or between two Chinese or Japanese characters. Anywhere else ICU is asked, as
 * after a space before what glues to the word before or after it, like a word joiner, a "?" or a "。", or after "( ", "¿ " or "« ".
 */
internal fun surelyBreaks(text: String, at: Int): Boolean =
    at in 1 until text.length && (text[at - 1] == ' ' && Character.isLetterOrDigit(text.codePointAt(at)) && !opensAcrossSpaces(text, at) || ideographic(text[at - 1]) && ideographic(text[at]))

/** Whether the spaces before [at] in [text] follow what no row ends after, even past spaces: an opening bracket or mark, or a quote. */
private fun opensAcrossSpaces(text: String, at: Int): Boolean {
    val end = text.substring(0, at).trimEnd(' ').length
    return end > 0 && UCharacter.getIntPropertyValue(Character.codePointBefore(text, end), UProperty.LINE_BREAK) in OPENING
}

/** The line breaker's classes of an opening bracket or mark, as ( 「 ¿ ⸘, and of a quote, which it reads either way. */
private val OPENING = setOf(UCharacter.LineBreak.OPEN_PUNCTUATION, UCharacter.LineBreak.QUOTATION)

private fun ideographic(letter: Char) = Character.UnicodeScript.of(letter.code) in IDEOGRAPHIC

private val IDEOGRAPHIC = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)

/** Which of the runs between [breaks] rows that end at [ends] end inside of, by their place in [breaks]. */
internal fun brokenRuns(ends: List<Int>, breaks: List<Int>): List<Int> = ends.map { breaks.binarySearch(it) }.filter { it < 0 }.map { -it - 2 }

/** Whether each of the [rows], from its left edge to its right in pixels, is inside a [room] that wide. */
internal fun rowsInRoom(rows: List<ClosedFloatingPointRange<Float>>, room: Int): Boolean = rows.all { it.start >= 0f && it.endInclusive <= room }
