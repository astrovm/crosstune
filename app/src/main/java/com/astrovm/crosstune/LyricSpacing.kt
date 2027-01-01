package com.astrovm.crosstune

/** Missing spaces agreed on by matching lines, without changing a letter; a tie keeps this copy. */
internal class LyricSpacing(copies: List<String>) {
    /** Where most copies of a line have its spaces, by its letters. Counted once, as a sheet can have a line thousands of times. */
    private val agreed = copies.distinct().flatMap { it.lines() }.groupBy(::compact, ::breaks)
        .mapValues { (_, votes) -> votes.groupingBy { it }.eachCount().filterValues { it * 2 > votes.size }.keys.singleOrNull().orEmpty() }

    /** Each part keeps its letters and its timing, including a part ending halfway through a word. */
    fun apply(parts: List<String>, line: String = parts.joinToString("")): List<String> {
        val text = parts.joinToString("")
        val existing = breaks(line)
        val agreed = agreed[compact(line)].orEmpty()
        val additions = if (compact(text) == compact(line) && agreed.containsAll(existing)) agreed - existing else emptySet()
        var at = 0
        var index = 0
        return parts.map { part ->
            buildString {
                for (letter in part) {
                    // Whole letters, as a rare kanji takes two characters.
                    if (at in additions && Character.isLetter(text.codePointAt(index)) && Character.isLetter(text.codePointBefore(index))) append(' ')
                    append(letter)
                    if (!letter.isWhitespace()) at++
                    index++
                }
            }
        }
    }

    fun apply(text: String) = text.lines().joinToString("\n") { apply(listOf(it)).single() }

    private fun compact(text: String) = text.filterNot(Char::isWhitespace).map(Char::lowercaseChar).joinToString("")

    /** A space's position among the letters, so existing tabs and nonbreaking spaces count too. */
    private fun breaks(text: String): Set<Int> {
        var at = 0
        return text.trim().mapNotNull { letter -> if (letter.isWhitespace()) at else { at++; null } }.toSet()
    }
}
