package com.astrovm.crosstune

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

private val lyricWord = phoneRegex("""[\p{L}\p{M}]+(?:['’][\p{L}\p{M}]+)*""")

/** More of a copy's words than this with a capital is title case. German's nouns stay well under it. */
private const val TITLE_CASE_SHARE = 0.4

/** How long a word is for each letter another copy may spell otherwise and it still be the same name. */
private const val LETTERS_PER_MISSPELLING = 4

/** More letters than any word has. Longer ones aren't compared, which would take a while. */
internal const val MOST_LETTERS = 100

/** Capitals from other copies of the same words, only where a capital there can mean a name. */
internal class LyricCase(copies: List<String>) {
    /** Each copy's words, and which of them can say something about being a name. */
    private val inside = copies.flatMap { copy ->
        val words = lyricWord.matchesIn(copy).toList()
        val inside = words.indices.filter { index -> index > 0 && insideASentence(copy.substring(words[index - 1].range.last + 1, words[index].range.first)) }
        // A capital on most words, as a copy in capitals or in title case has, says nothing about any of them.
        if (inside.count { words[it].value.first().isUpperCase() } > inside.size * TITLE_CASE_SHARE) emptyList()
        else inside.map { words to it }
    }

    private val cases = spellings(::context)
    private val between = spellings(::neighbors)

    private fun spellings(key: (List<MatchResult>, Int) -> String) =
        inside.groupBy({ (words, index) -> key(words, index) }, { (words, index) -> words[index].value })
            .mapValues { (_, spellings) -> spellings.distinct().singleOrNull() }

    /** Letter for letter, so even timings which split a word keep their places. */
    fun apply(text: String): String {
        val words = lyricWord.matchesIn(text).toList()
        var index = 0
        return lyricWord.replaceEach(text) { token ->
            val here = index++
            val key = context(words, here)
            val spelling = if (key in cases) cases[key] else respelled(token.value, between[neighbors(words, here)])
            token.value.mapIndexed { at, letter ->
                spelling?.getOrNull(at)?.takeIf(Char::isUpperCase) ?: letter
            }.joinToString("")
        }
    }

    /** A name another copy, between the same words, spells a little otherwise: only its first letter says anything here. */
    private fun respelled(word: String, other: String?) = other?.takeIf { sameName(word, it) }?.take(1)

    private fun sameName(one: String, other: String): Boolean {
        if (maxOf(one.length, other.length) > MOST_LETTERS) return false
        val a = plain(one)
        val b = plain(other)
        return a.first() == b.first() && lettersApart(a, b) <= maxOf(a.length, b.length) / LETTERS_PER_MISSPELLING
    }

    /** [lines] together, so a word's neighbors can be on the next line, each one as long as it was. */
    fun apply(lines: List<String>): List<String> {
        val cased = apply(lines.joinToString("\n"))
        var at = 0
        return lines.map { line -> cased.substring(at, at + line.length).also { at += line.length + 1 } }
    }

    private fun context(words: List<MatchResult>, index: Int) = neighbors(words, index) + "\u0000" + plain(words[index].value)

    private fun neighbors(words: List<MatchResult>, index: Int) =
        plain(words.getOrNull(index - 1)?.value.orEmpty()) + "\u0000" + plain(words.getOrNull(index + 1)?.value.orEmpty())

    private fun plain(word: String) = word.map(Char::lowercaseChar).joinToString("").replace('’', '\'')

    /**
     * Whether what's between two words leaves the second inside a sentence: anything else, a line
     * break, a full stop, an opening bracket or quote, can start one, and then its capital says nothing.
     */
    private fun insideASentence(gap: String) = gap == "-" || gap.all { it == ',' || (it.isWhitespace() && it !in "\r\n") }
}

/** How many letters to change, add or take away to make [a] into [b]. */
internal fun lettersApart(a: String, b: String): Int {
    var row = IntArray(b.length + 1) { it }
    for (i in a.indices) {
        val next = IntArray(b.length + 1)
        next[0] = i + 1
        for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
        row = next
    }
    return row[b.length]
}

/** A character NetEase lost, as it writes it: "Don't锟斤拷锟斤拷look". */
private val lostCharacters = phoneRegex("""$SPACES_START\s*+(?:锟斤拷)++\s*+""")

/** UTF-8 read once as Windows-1252 or Latin-1: "Ã¢" for "â", "â€™" for "’". */
private val misread = phoneRegex("""[ÃÂâ][\u0080-\u00BF\u0152\u0153\u0160\u0161\u0178\u017D\u017E\u0192\u02C6\u02DC\u2013\u2014\u2018-\u201E\u2020-\u2022\u2026\u2030\u2039\u203A\u20AC\u2122]""")

/**
 * [line] as it was meant to read, where a site broke it in a way that can be undone: an apostrophe
 * stored escaped, a space that never breaks, a lost character, or UTF-8 read once as Windows-1252 or Latin-1.
 */
internal fun mended(line: String): String {
    // A space that never breaks would keep a long line from wrapping between its words.
    var mended = line.replace("\\'", "'").replace('\u00a0', ' ')
    if (lostCharacters.containsMatchIn(mended)) mended = mended.replace(lostCharacters, " ").trim()
    if (misread.containsMatchIn(mended)) {
        val bytes = strictly(mended, charset("windows-1252")) ?: strictly(mended, Charsets.ISO_8859_1)
        mended = bytes?.let { readStrictly(it) } ?: mended
    }
    return mended
}

/**
 * Whether [words] are in capitals, nearly every letter that has them, as some sites keep a whole song. Read letter by
 * letter, a letter past U+FFFF whole.
 */
internal fun inCapitals(words: String): Boolean {
    val cased = words.codePoints().filter { Character.isLetter(it) && Character.toLowerCase(it) != Character.toUpperCase(it) }.toArray()
    return cased.size >= MIN_CASED_LETTERS && cased.count(Character::isUpperCase) >= cased.size * CAPITALS_SHARE
}

/**
 * [line], written in capitals, as a sentence is written: a capital to start it and each sentence in
 * it, and I. Letter for letter, a letter past U+FFFF whole, so words timed one by one can be cut from it again.
 */
internal fun inSentenceCase(line: String, dotlessI: Boolean): String {
    val smallI = if (dotlessI) 'ı'.code else 'i'.code
    val letters = line.codePoints().map { if (it == 'I'.code) smallI else Character.toLowerCase(it) }.toArray()
    var starts = true
    for (i in letters.indices) {
        val letter = letters[i]
        val first = letters.getOrNull(i - 1)?.let(Character::isLetter) != true
        val last = letters.getOrNull(i + 1)?.let(Character::isLetter) != true
        when {
            letter in SENTENCE_ENDS -> starts = true
            !Character.isLetter(letter) -> Unit
            starts -> letters[i] = capital(letter, dotlessI).also { starts = false }
            first && last && letter == smallI -> letters[i] = 'I'.code
            !first && last && letter == 'σ'.code -> letters[i] = 'ς'.code
        }
    }
    return String(letters, 0, letters.size)
}

private fun capital(letter: Int, dotlessI: Boolean) = if (dotlessI && letter == 'i'.code) 'İ'.code else Character.toUpperCase(letter)

/**
 * Whether "I" is the capital of "ı" in [words], and not of "i", as in Turkish: they have at least half as many of its own letters
 * as "I"s, more than the one "İstanbul" of a song in English.
 */
internal fun hasDotlessI(words: String): Boolean {
    val own = words.count { it in "İıĞğŞş" }
    return own > 0 && own * 2 >= words.count { it == 'I' }
}

/** What ends a sentence in a line: ".", "!" or "?". */
private val SENTENCE_ENDS = ".!?".map(Char::code)

/** Read letter by letter, a letter past U+FFFF whole, "𐐀" (Deseret) too. */
private fun capitalWord(word: String) = word.codePoints().anyMatch(Character::isUpperCase) && word.codePoints().noneMatch(Character::isLowerCase)

/** Whether a capital [word] is more than letters said one by one, as "I", "B-I-G" and "U.S.A." are. */
private fun saidWhole(word: String) = word.split('-', '.').any { part -> part.codePoints().filter(Character::isLetter).count() > 1 }

/**
 * Where each letter of [line]'s capital phrases is: consecutive capital words, two of them more than letters. One alone can be a
 * name, as in "in LA I", and so can those of a list in a line, as in "the FBI, CIA and others". Its words are those `\S+` reads,
 * between spaces a pattern reads.
 */
internal fun capitalLetters(line: String): Set<Int> {
    val words = mutableListOf<IntRange>()
    var start = -1
    // To the end too, which ends the last word.
    var at = 0
    while (at <= line.length) {
        val space = at == line.length || isPatternSpace(line[at])
        if (space && start != -1) words += start until at
        if (space) start = -1 else if (start == -1) start = at
        at++
    }
    val runs = mutableListOf(mutableListOf<IntRange>())
    words.forEach { if (capitalWord(line.substring(it))) runs.last().add(it) else runs.add(mutableListOf()) }
    fun whole(word: IntRange) = saidWhole(line.substring(word))
    fun phrase(run: List<IntRange>): Boolean {
        val whole = run.filter(::whole)
        return whole.size > 1 && (run.size == words.size || whole.dropLast(1).any { line[it.last] != ',' })
    }
    return runs.filter(::phrase).flatMap { run -> run.windowed(2).filter { it.any(::whole) }.flatten() }.flatMap { it }.toSet()
}

internal fun capitalLine(line: String) = capitalLetters(line).isNotEmpty()

internal fun needsSentenceCase(words: String) = inCapitals(words) || words.lines().any(::capitalLine)

/** Nearly all-capital sheets cannot supply names, even when a contributor missed a letter. */
internal fun caseEvidence(copy: String) = if (inCapitals(copy)) "" else copy.lines().joinToString("\n") { line ->
    val capitals = capitalLetters(line)
    if (line.codePoints().noneMatch(Character::isLowerCase)) "" else buildString {
        var at = 0
        while (at < line.length) {
            val letter = line.codePointAt(at)
            appendCodePoint(if (at in capitals) Character.toLowerCase(letter) else letter)
            at += Character.charCount(letter)
        }
    }
}

/** Replaces each timed word's text with the matching slice of [line], which has the same character length. */
internal fun List<TimedWord>.withTextsFrom(line: String): List<TimedWord> {
    var at = 0
    return map { word -> word.copy(text = line.substring(at, at + word.text.length)).also { at += word.text.length } }
}

/** Letters with a case a song needs, and the share of them in capitals, to count as written in capitals. */
private const val MIN_CASED_LETTERS = 20
private const val CAPITALS_SHARE = 0.9

private fun strictly(text: String, charset: Charset): ByteArray? = try {
    charset.newEncoder().onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text)).let { buffer -> ByteArray(buffer.remaining()).also(buffer::get) }
} catch (_: CharacterCodingException) {
    null
}

private fun readStrictly(bytes: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) {
    null
}

/**
 * Whether [words] are UTF-8 read as GBK and kept so, as NetEase has some Korean songs: "누군가" as
 * "雸勱蛋臧". Read back, over half of them is Korean; real Chinese or Japanese, a tenth at most, and
 * a few characters alone can be either.
 */
internal fun readAsGbk(words: String): Boolean {
    val han = words.count { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
    if (han < GARBLED_MIN_HAN) return false
    val korean = String(words.toByteArray(charset("GBK")), Charsets.UTF_8).count { it in '\uAC00'..'\uD7A3' }
    return korean * 5 >= han * 2
}

/** How many Chinese characters it takes to tell garbled Korean from real Chinese or Japanese. */
private const val GARBLED_MIN_HAN = 10

/** Whether any of it is written in Latin letters. */
internal fun String.hasLatin() = any { it in 'a'..'z' || it in 'A'..'Z' }
