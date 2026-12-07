package com.astrovm.crosstune

/**
 * [pieces] of a line, with a word in Arabic or Hebrew put back together where they cut it, letter by letter, so its letters join
 * up as they're written; and a mark, like an accent or a vowel sign, kept with the letter before it.
 */
internal fun wordsWhole(pieces: List<String>): List<String> = pieces.fold(mutableListOf()) { joined, piece ->
    val before = joined.lastOrNull()
    if (before != null && joins(before.codePointBefore(before.length), piece.codePointAt(0))) joined[joined.lastIndex] = before + piece else joined += piece
    joined
}

private fun joins(last: Int, next: Int): Boolean {
    val after = Character.getDirectionality(next)
    return after == Character.DIRECTIONALITY_NONSPACING_MARK && !Character.isWhitespace(last) ||
        after in RIGHT_TO_LEFT && Character.getDirectionality(last) in JOINED_AFTER
}

private val RIGHT_TO_LEFT = setOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC)

/** What a right-to-left letter joins onto: one too, or the vowel sign over one. */
private val JOINED_AFTER = RIGHT_TO_LEFT + Character.DIRECTIONALITY_NONSPACING_MARK
