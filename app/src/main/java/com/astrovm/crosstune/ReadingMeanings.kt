package com.astrovm.crosstune

import java.text.Normalizer

/**
 * What a Japanese word means read the way its line shows it, where its common readings are different words: 印 read
 * しるし is a mark, read いん a seal. A translator given 印 alone picks one, whatever the line reads. Kept in
 * [MEANINGS], JMdict's English for each reading: made by `scripts/readingsaudit`, see CONTRIBUTING.md.
 */
internal object ReadingMeanings {
    private const val MEANINGS = "/com/astrovm/crosstune/jmdict-meanings.txt"

    /** The table's lines; a test gives its own, or watches what reads them. readLines closes the stream once it's read. */
    @Volatile
    internal var lines: () -> List<String> = {
        checkNotNull(ReadingMeanings::class.java.getResourceAsStream(MEANINGS)).bufferedReader().readLines()
    }

    /** Each written form's readings, in hiragana, and their glosses, once read. */
    @Volatile
    private var table: Map<String, Map<String, List<String>>>? = null

    /** Has words go by [given] instead of [lines], or by [lines] read again when null: a test's own table. */
    internal fun goBy(given: Map<String, Map<String, List<String>>>?) {
        table = given
    }

    /** [table], read when a word first asks, which is never on the main thread: it's most of 100 ms the first time. */
    private fun loaded(): Map<String, Map<String, List<String>>> = table ?: synchronized(this) {
        table ?: lines().filterNot { it.startsWith('#') }.map { it.split('\t') }
            .groupBy({ it[0] }, { it[1] to it.drop(2) })
            .mapValues { (_, readings) -> readings.toMap() }
            .also { table = it }
    }

    /**
     * The English glosses of [word] read as shown, or null when the table doesn't have it so: the word as written read as
     * shown, 一日 いちにち even where IPADIC looks it up as 一 read いち, or else its [Word.lookup] read as the dictionary
     * gives that form, 来る くる for 来た. A sound voiced at the start, as in a compound, is the word unvoiced: 印 shown じるし, from
     * 目印, is しるし. A long mark is the vowel it draws out, on either side: ほー is ほう, めえとる めーとる. Besides ー, the
     * marks 〜 ～ ~ ‐ − － ― and ｰ are long marks right after a kana, and nothing else is.
     */
    fun of(word: Word): List<String>? {
        val shown = word.reading?.inHiragana(true) ?: return null
        val looked = if (word.text == word.lookup) shown else word.lookupKana
        val table = loaded()
        return listOf(word.text to shown, word.lookup to looked).firstNotNullOfOrNull { (form, reading) ->
            val readings = table[form]
            if (readings == null || reading == null) null else matching(readings, reading)
        }
    }

    /**
     * The glosses of the one of [readings] that's [shown], or reads as it does with its first sound unvoiced, a long
     * mark on either side read as the vowel it draws out: ちゅー is ちゅう, めえとる めーとる, ほー ほう or ほお. A row
     * written exactly as asked is found first. Otherwise the one with the lowest key of the rows that spell out to it
     * goes, so the table's order never picks.
     */
    private fun matching(readings: Map<String, List<String>>, shown: String): List<String>? {
        val reading = longMarks(shown)
        return listOf(reading, unvoiced(reading)).firstNotNullOfOrNull { said ->
            readings[said] ?: spellings(said).firstNotNullOfOrNull { spelled ->
                readings.entries.filter { spelled in spellings(it.key) }.minByOrNull { it.key }?.value
            }
        }
    }

    /**
     * [reading] with each other way lyrics write a long mark, as ー: the wave dashes 〜 ～ and ~, the hyphens ‐ − － and ―, and
     * the half-width ｰ. One is a long mark only right after a kana that is a letter (not ・ or ゛), or after a long mark: between two words a 〜 is a
     * range or decoration, and at the start it draws out nothing. An em dash is a pause, not a long mark.
     */
    private fun longMarks(reading: String): String = buildString {
        for (c in reading) append(if (c in LONG_MARK_LOOKALIKES && lastOrNull()?.let { Readings.isKana(it) && it.isLetter() } == true) LONG_MARK else c)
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

    /**
     * Each way [reading] is written with its long marks spelled out, the likelier first: じょーず as じょうず, then
     * じょおず. JMdict spells a long o おう far more than おお, and a long e えい far more than ええ.
     */
    internal fun spellings(reading: String): List<String> = reading.fold(listOf("")) { written, kana ->
        written.flatMap { before ->
            when {
                kana != LONG_MARK -> listOf(before + kana)
                // っ holds the sound, with no vowel to draw out: あっー is あっ.
                before.lastOrNull() == SMALL_TSU -> listOf(before)
                else -> drawnOut(before.lastOrNull()).map { before + it }
            }
        }
    }

    /** What a long mark after [kana] is written as, the likelier first: after こ, う or お; after か, あ; after ん, itself. */
    private fun drawnOut(kana: Char?): List<Char> = when (val vowel = kana?.let(::vowelOf)) {
        null -> listOf(LONG_MARK)
        'お' -> listOf('う', 'お')
        'え' -> listOf('い', 'え')
        else -> listOf(vowel)
    }

    /** The vowel [kana] ends in, or null for one that ends in none, as ん. */
    private fun vowelOf(kana: Char): Char? = VOWEL_ROWS.entries.firstOrNull { kana in it.value }?.key

    /** The long mark, ー, which hiragana writes as katakana does. */
    private const val LONG_MARK = 'ー'

    /** The small っ, which holds a sound. */
    private const val SMALL_TSU = 'っ'

    /** What lyrics write for a long mark besides ー: wave dashes, hyphens and dashes that join, and the half-width mark. */
    private const val LONG_MARK_LOOKALIKES = "〜～~‐−－―ｰ"

    /** The kana of each vowel's row, small ones too. */
    private val VOWEL_ROWS = mapOf(
        'あ' to "あかがさざただなはばぱまやゃらわゎゕぁ", 'い' to "いきぎしじちぢにひびぴみりぃ", 'う' to "うくぐすずつづぬふぶぷむゆゅるぅゔ",
        'え' to "えけげせぜてでねへべぺめれゖぇ", 'お' to "おこごそぞとどのほぼぽもよょろをぉ"
    )
}
