package com.astrovm.crosstune

import java.text.Normalizer

/** A bracketed stretch, in any of the brackets lyrics are written with: "（repeat and fade）", "(x2)", "[fade out]", "【2x】". */
private val bracketed = phoneRegex("""[（(\[【][^（()）\[\]【】]*[）)\]】]""")

/** What a note on how a song is played says besides its direction: "repeat and fade", "fade out", "repeat chorus 2 times". */
private val noteFiller = setOf("and", "to", "in", "out", "the", "then", "till", "until", "chorus", "verse", "bridge", "intro", "outro", "last", "final", "times")

/** What makes a note a direction to the band: repeating, fading or a count, "x2", "2x", "×4". */
private val noteDirection = phoneRegex("""repeat(?:s|ed|ing)?|fad(?:e|es|ed|ing)|x\d+|\d+x""")

/** A count alone, "x2" or "2x", which no one sings. */
private val noteCount = phoneRegex("""x\d+|\d+x""")

/** What splits a note into its words. */
private val noteWordBreak = phoneRegex("""[^\p{L}\p{N}]+""")

/**
 * Whether what's in a bracket is a note on how the song is played, not sung: only words of such a
 * note, with a direction among them, and more than one word, or a count alone. "repeat" or "fade"
 * alone, or with a sung word, "fade away", could be an echo or a backing line, so it stays.
 */
private fun isPerformanceNote(inside: String): Boolean {
    val words = Normalizer.normalize(inside, Normalizer.Form.NFKC).lowercase().replace('×', 'x')
        .split(noteWordBreak).filter { it.isNotEmpty() }.toSet()
    val counted = "times" in words && words.any { word -> word.all(Char::isDigit) }
    val onlyNote = words.all { it in noteFiller || noteDirection.matches(it) || it.all(Char::isDigit) }
    return onlyNote && (counted || words.any(noteDirection::matches)) && (words.size >= 2 || noteCount.matches(words.first()))
}

/** Which characters of [text] are performance notes, with the space before each; null when it has none. A note that starts the line leaves a space to trim. */
private fun noteMask(text: String): BooleanArray? {
    val notes = bracketed.matchesIn(text).filter { isPerformanceNote(it.value.substring(1, it.value.length - 1)) }.toList()
    if (notes.isEmpty()) return null
    val cut = BooleanArray(text.length)
    for (note in notes) {
        var start = note.range.first
        while (start > 0 && text[start - 1].isWhitespace()) start--
        cut.fill(true, start, note.range.last + 1)
    }
    return cut
}

private fun String.without(cut: BooleanArray, from: Int = 0) = filterIndexed { at, _ -> !cut[from + at] }

/** [line] without its performance notes; the same when it has none. */
internal fun withoutPerformanceNotes(line: String): String = noteMask(line)?.let { line.without(it).trim() } ?: line

/**
 * [line] without its performance notes, the words timed one by one cut the same way, each keeping
 * its own time; null when a note was all there is. A note that ends the line, timed apart from its
 * words, takes its time off the line's end: a card to practice it would play the silence too.
 */
internal fun withoutPerformanceNotes(line: LyricLine): LyricLine? {
    val joined = line.words.joinToString("") { it.text }
    val cut = noteMask(joined)
    val cutWords = cut?.let { mask -> cutFrom(line.words, mask) } ?: line.words
    val words = if (cut == null) line.words else cutWords.withoutBlankWords().trimmedAtTheEnds()
    // Both read the same where the words make up the line, as timed ones do.
    val text = if (joined == line.text) words.joinToString("") { it.text } else withoutPerformanceNotes(line.text)
    if (text.isBlank() && line.text.isNotBlank()) return null
    return line.copy(text = text, words = words, endMs = if (cut == null) line.endMs else endBeforeNote(line, cutWords))
}

/** [words], each without the characters [cut] marks, over all of them joined. A word may be left with nothing, or a space. */
private fun cutFrom(words: List<TimedWord>, cut: BooleanArray): List<TimedWord> {
    var from = 0
    return words.map { word -> word.copy(text = word.text.without(cut, from)).also { from += word.text.length } }
}

/** The words without those left with no more than a space, which goes to the word before it, as timed words keep their spaces. */
private fun List<TimedWord>.withoutBlankWords(): List<TimedWord> = buildList {
    for (word in this@withoutBlankWords) {
        if (word.text.isNotBlank()) add(word) else removeLastOrNull()?.let { add(it.copy(text = it.text + word.text)) }
    }
}

private fun List<TimedWord>.trimmedAtTheEnds(): List<TimedWord> =
    mapIndexed { at, word -> word.copy(text = word.text.let { if (at == 0) it.trimStart() else it }.let { if (at == lastIndex) it.trimEnd() else it }) }

/**
 * When [line] ends once its notes are cut, [cutWords] being its words so: where the first word of a
 * note that ends it begins. Where the note was on a word with others, there's no telling, and it ends as it did.
 */
private fun endBeforeNote(line: LyricLine, cutWords: List<TimedWord>): Long? {
    val last = cutWords.indexOfLast { it.text.isNotBlank() }
    val noteStart = line.words.getOrNull(last + 1)?.timeMs ?: return line.endMs
    val whole = last >= 0 && cutWords[last].text.trimEnd() == line.words[last].text.trimEnd()
    return line.endMs?.let { if (whole) minOf(it, noteStart) else it }
}
