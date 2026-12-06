package com.astrovm.crosstune

import java.text.Normalizer

/**
 * What a Japanese word means read the way its line shows it, where its readings are different words: 印 read
 * しるし is a mark, read いん a seal. A translator given 印 alone picks one, whatever the line reads. Kept in
 * [MEANINGS], JMdict's first glosses in English for each reading: made by `scripts/readingsaudit`, see CONTRIBUTING.md.
 */
internal object ReadingMeanings {
    private const val MEANINGS = "/com/astrovm/crosstune/jmdict-meanings.txt"

    /** Each written form's readings, in hiragana, and their glosses. Read once, when a word first asks. */
    private val table: Map<String, Map<String, List<String>>> by lazy {
        checkNotNull(ReadingMeanings::class.java.getResourceAsStream(MEANINGS)).bufferedReader().useLines { lines ->
            lines.filterNot { it.startsWith('#') }.map { it.split('\t') }
                .groupBy({ it[0] }, { it[1] to it.drop(2) })
                .mapValues { (_, readings) -> readings.toMap() }
        }
    }

    /**
     * The English glosses of [word]'s [Word.lookup] as its reading says, or null when JMdict reads it one way, or
     * the reading is none it knows. A sound voiced at the start, as in a compound, is the word unvoiced: 印 shown
     * じるし, from 目印, is しるし. A word looked up by a part of it, 一 for 一日 as IPADIC splits it, is found as written.
     */
    fun of(word: Word): List<String>? =
        listOf(word.lookup to lookupReading(word), word.text to word.reading?.inHiragana(true)).firstNotNullOfOrNull { (form, reading) ->
            val readings = table[form]
            if (readings == null || reading == null) null else readings[reading] ?: readings[unvoiced(reading)]
        }

    /**
     * How [word]'s [Word.lookup] reads, from how its text reads: 開いた read あいた is 開く read あく. Null for a
     * word with no reading of its own, or one whose ending isn't the lookup's.
     */
    internal fun lookupReading(word: Word): String? {
        val reading = word.reading?.inHiragana(true) ?: return null
        val same = word.text.commonPrefixWith(word.lookup).length
        val ending = word.text.substring(same).inHiragana(true)
        if (!reading.endsWith(ending)) return null
        return reading.dropLast(ending.length) + word.lookup.substring(same).inHiragana(true)
    }

    /**
     * A translation of glosses asked together, "skillful, skilled", with a gloss said twice once: Google gives
     * "熟练的，熟练的" and "hábil, hábil".
     */
    fun withoutRepeats(translated: String): String {
        val comma = COMMAS.firstOrNull { it in translated } ?: return translated
        return translated.split(comma).map(String::trim).distinctBy { it.lowercase() }.joinToString(comma)
    }

    /** The commas a translation of glosses comes back with, by language. */
    private val COMMAS = listOf(", ", "，", "、")

    /** [reading] with its first kana unvoiced, じるし as しるし, ぱ as は. */
    private fun unvoiced(reading: String): String = Normalizer.normalize(reading.take(1), Normalizer.Form.NFD).take(1) + reading.drop(1)
}
