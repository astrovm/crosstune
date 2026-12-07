package com.astrovm.crosstune

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.offset
import java.text.Bidi

/**
 * A piece of a line drawn on its own: its [text], from [start] in the line, with the [reading] over it, if any. Its letters are all
 * at one bidi [level], so a Text of it in [direction] draws it as a Text of the whole line would; the spaces it ends with are at
 * [spaceLevel], which can put them away from its letters. It's part of the [unit] no row ends inside, cut from the [part] of it it's in.
 */
internal data class BidiPiece(val text: String, val reading: String?, val start: Int, val level: Int, val unit: Int, val spaceLevel: Int, val part: Int) {
    val direction: TextDirection get() = if (level % 2 == 1) TextDirection.Rtl else TextDirection.Ltr

    /** How many spaces it ends with. */
    val spaces: Int get() = text.length - text.trimEnd().length
}

/** A line's [pieces], and the [base] level of the line: 0 when it reads left to right, 1 when right to left. */
internal data class BidiLine(val pieces: List<BidiPiece>, val base: Int)

/**
 * The parts of a line's [units], each what no row ends inside, cut where their letters change bidi level, as the Unicode bidi algorithm
 * reads the whole line: a word in Arabic or Hebrew is right to left, and a number in it left to right. The spaces ending a part stay
 * with its last piece, at their own level, which a row lays out apart from its letters (see [visualOrder]). A part with a reading over
 * it stays whole. The line reads the way
 * its first letter that has a way does, as a Text of it would, or the app's way when none has.
 */
internal fun bidiLine(units: List<List<Ruby>>, rightToLeftApp: Boolean): BidiLine {
    val line = units.joinToString("") { unit -> unit.joinToString("") { it.text } }
    val bidi = Bidi(line, if (rightToLeftApp) Bidi.DIRECTION_DEFAULT_RIGHT_TO_LEFT else Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
    val pieces = mutableListOf<BidiPiece>()
    var start = 0
    var index = 0
    units.forEachIndexed { unit, parts ->
        parts.forEach { part ->
            val end = start + part.text.length
            val letters = start + part.text.trimEnd().length
            val cuts = if (part.reading != null) emptyList() else (start + 1 until letters).filter { bidi.getLevelAt(it) != bidi.getLevelAt(it - 1) }
            (listOf(start) + cuts).zip(cuts + end).forEach { (from, to) ->
                pieces += BidiPiece(line.substring(from, to), part.reading, from, bidi.getLevelAt(from), unit, bidi.getLevelAt(to - 1), index)
            }
            start = end
            index++
        }
    }
    return BidiLine(pieces, bidi.baseLevel)
}

/**
 * [pieces] of a line, with a word in Arabic or Hebrew put back together where they cut it, letter by letter, so its letters join
 * up as they're written and no row ends inside it. Kept with what's before them too: a mark, like an accent or a vowel sign; a
 * zero-width joiner or non-joiner, and what comes after it, as Persian writes them inside a word; a quote or apostrophe between two
 * Hebrew letters, as gershayim and geresh are typed; and what closes a phrase, like a comma, which a Text never starts a row with.
 * Kept with what's after them: what opens a phrase, like a bracket or an opening quote, which a Text never ends a row with. A quote
 * with no space between it and a word goes with that word, whichever way round a language writes its quotes.
 */
internal fun wordsWhole(pieces: List<String>): List<String> = pieces.foldIndexed(mutableListOf()) { at, joined, piece ->
    val before = joined.lastOrNull()
    if (before != null && joins(before, piece, pieces.getOrNull(at + 1))) joined[joined.lastIndex] = before + piece else joined += piece
    joined
}

private fun joins(before: String, piece: String, after: String?): Boolean {
    val last = before.codePointBefore(before.length)
    val next = piece.codePointAt(0)
    return when {
        Character.isWhitespace(last) || Character.isWhitespace(next) -> false
        heldOn(last, next) -> true
        piece.length == 1 && next in QUOTES -> hebrew(last) && after != null && hebrew(after.codePointAt(0))
        last in QUOTES -> before.length > 1 && hebrew(before.codePointBefore(before.length - 1)) && hebrew(next)
        else -> Character.getDirectionality(next) in RIGHT_TO_LEFT && Character.getDirectionality(last) in JOINED_AFTER
    }
}

/** Whether [next] goes with [last] whatever they're written in: a mark, a joiner either side, what closes a phrase or what opens one. */
private fun heldOn(last: Int, next: Int) =
    Character.getDirectionality(next) == Character.DIRECTIONALITY_NONSPACING_MARK || next in JOINERS || last in JOINERS || closes(next) || opens(last)

private fun closes(code: Int) = code in CLOSING || Character.getType(code) in CLOSING_TYPES

private fun opens(code: Int) = code in OPENING || Character.getType(code) in OPENING_TYPES

private fun hebrew(code: Int) = Character.UnicodeScript.of(code) == Character.UnicodeScript.HEBREW

/** The zero-width non-joiner and joiner, which sit inside a word. */
private val JOINERS = setOf(0x200C, 0x200D)

/** What closes a phrase, kept with the word before it: Arabic's comma, semicolon and question mark, and the Latin ones. */
private val CLOSING = setOf('،', '؛', '؟', '.', ',', '!', '?', ':', ';').mapTo(HashSet()) { it.code }

/** Closing brackets, and quotes either way: a closing quote in one language opens in another. */
private val CLOSING_TYPES = setOf(Character.END_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION).mapTo(HashSet()) { it.toInt() }

/** What opens a question or an exclamation in Spanish. */
private val OPENING = setOf('¿'.code, '¡'.code)

/** Opening brackets, and quotes either way. */
private val OPENING_TYPES = setOf(Character.START_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION).mapTo(HashSet()) { it.toInt() }

/** A quote and an apostrophe, which Hebrew types for gershayim and geresh. */
private val QUOTES = setOf('"'.code, '\''.code)

private val RIGHT_TO_LEFT = setOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC)

/** What a right-to-left letter joins onto: one too, or the vowel sign over one. */
private val JOINED_AFTER = RIGHT_TO_LEFT + Character.DIRECTIONALITY_NONSPACING_MARK

/**
 * The pieces each row holds, by their index: [units] of pieces side by side, in the line's order, each onto the next row whole
 * when it doesn't fit [room] beside the ones before. One of a single part, of [parts], goes a piece at a time when it's wider than a
 * row, as a Text breaks a word too long for its line; one of several stays whole, as the study sheet's fit makes it fit or cuts it
 * where a line breaker may. A piece is as wide as its
 * letters, [inks], and the spaces it ends with, [hangs]. The spaces ending a unit take no room at a row's end: they hang past it,
 * as a Text's do, and a unit of spaces alone never starts a row.
 */
internal fun bidiRows(units: List<Int>, parts: List<Int>, inks: List<Int>, hangs: List<Int>, room: Int): List<List<Int>> {
    val rows = mutableListOf<MutableList<Int>>()
    var used = 0
    fun inked(unit: List<Int>) = unit.sumOf { inks[it] + hangs[it] } - hangs[unit.last()]
    // A part's pieces are side by side, so a unit's first and last are of one part only when all are.
    val whole = units.indices.groupBy { units[it] }.values.flatMap { unit ->
        if (inked(unit) > room && parts[unit.first()] == parts[unit.last()]) unit.map(::listOf) else listOf(unit)
    }
    whole.forEach { unit ->
        val ink = inked(unit)
        if (rows.isEmpty() || ink > 0 && used + ink > room) {
            rows += mutableListOf<Int>()
            used = 0
        }
        rows.last() += unit
        used += ink + hangs[unit.last()]
    }
    return rows
}

/** The letters of a [piece], or the [spaces] it ends with, as a row lays them out. */
internal data class Slot(val piece: Int, val spaces: Boolean)

/**
 * The letters and spaces of the pieces of a [row] from left to right, as the bidi algorithm orders a row of a line: each run at a
 * higher level turned around. Spaces at the row's end are at the line's own level, so the row's last word stays beside the one before it.
 */
internal fun visualOrder(row: List<Int>, line: BidiLine): List<Slot> {
    val slots = row.flatMap { listOf(Slot(it, spaces = false), Slot(it, spaces = true)) }
    val levels = ByteArray(slots.size) { at ->
        val (index, spaces) = slots[at]
        val piece = line.pieces[index]
        when {
            !spaces -> piece.level
            index == row.last() -> line.base
            else -> piece.spaceLevel
        }.toByte()
    }
    val order = slots.toTypedArray()
    Bidi.reorderVisually(levels, 0, order, 0, order.size)
    return order.toList()
}

/**
 * A [line]'s pieces, drawn by [piece], in rows as one Text of the line would lay them out: each row filled in the line's order, then
 * its pieces put in the order they read, so a run of Arabic or Hebrew words goes right to left in a line of Japanese. A piece's spaces
 * go where the line puts them, [space] wide each, and a piece is drawn with its spaces after its letters, the way it reads. A line
 * that reads right to left has its rows on the right, and one that wraps is as wide as it may be, as a Text is. Each piece sits on
 * the row's bottom. Screen readers, and the keyboard's next, go through them in the line's order; spaces have nothing to read.
 */
@Composable
internal fun BidiRows(line: BidiLine, space: Int, modifier: Modifier, piece: @Composable (BidiPiece) -> Unit) {
    Layout(
        content = {
            line.pieces.forEachIndexed { index, one ->
                // A traversal index counts only on a group, which also keeps a word's reading with it.
                val read = Modifier.semantics {
                    isTraversalGroup = true
                    traversalIndex = index.toFloat()
                }
                Box(if (one.text.isBlank()) Modifier.semantics { hideFromAccessibility() } else read) { piece(one) }
            }
        },
        modifier = modifier.semantics { isTraversalGroup = true }
    ) { measurables, constraints ->
        val spaced = line.pieces.mapIndexed { at, one ->
            // A reading is centered over its piece, so its spaces are as much its letters as anything.
            val spaces = if (one.reading == null) one.spaces * space else 0
            // A word too long for the row wraps inside its own Text, which keeps its letters in the row, as one Text of the line does.
            if (measurables[at].maxIntrinsicWidth(constraints.maxHeight) - spaces > constraints.maxWidth) 0 else spaces
        }
        // Each with room for its own spaces past the row, as a Text lets its spaces hang past its width.
        val placeables = measurables.mapIndexed { at, it -> it.measure(constraints.offset(horizontal = spaced[at]).copy(minWidth = 0, minHeight = 0)) }
        val hangs = line.pieces.mapIndexed { at, one -> if (one.text.isBlank()) placeables[at].width else spaced[at] }
        val inks = placeables.mapIndexed { at, placeable -> placeable.width - hangs[at] }
        val rows = bidiRows(line.pieces.map { it.unit }, line.pieces.map { it.part }, inks, hangs, constraints.maxWidth)
        val widths = rows.map { row -> row.sumOf { placeables[it].width } }
        val heights = rows.map { row -> row.map { placeables[it].height }.max() }
        val width = if (rows.size > 1 && constraints.hasBoundedWidth) constraints.maxWidth else constraints.constrainWidth(widths.maxOrNull() ?: 0)
        // Where each piece goes, worked out row by row in the order they read, then placed in the line's order, which the keyboard follows.
        val xs = IntArray(placeables.size)
        val ys = IntArray(placeables.size)
        var top = 0
        rows.forEachIndexed { at, row ->
            var x = if (line.base == 1) width - widths[at] else 0
            visualOrder(row, line).forEach { (index, spaces) ->
                if (spaces) {
                    x += hangs[index]
                } else {
                    // Drawn right to left, its spaces are on the left of its letters.
                    xs[index] = x - if (line.pieces[index].direction == TextDirection.Rtl) hangs[index] else 0
                    ys[index] = top + heights[at] - placeables[index].height
                    x += inks[index]
                }
            }
            top += heights[at]
        }
        layout(width, constraints.constrainHeight(heights.sum())) {
            placeables.forEachIndexed { index, placeable -> placeable.place(xs[index], ys[index]) }
        }
    }
}
