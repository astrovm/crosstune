package com.astrovm.crosstune

import android.annotation.SuppressLint
import android.icu.text.Transliterator
import android.os.Build
import androidx.annotation.RequiresApi
import java.text.Normalizer
import kotlin.math.abs

/**
 * The writing systems that aren't Latin, so their words can be shown in Latin letters. Each has
 * the [glyph] that stands for it in the words menu, a letter of its own.
 */
internal enum class Script(val glyph: String) {
    JAPANESE("日"), CHINESE("中"), KOREAN("한"), CYRILLIC("Я"), GREEK("Ω"), ARABIC("ع"), HEBREW("א"), INDIC("अ"), THAI("ก")
}

/**
 * What gave a word its reading, as a report on a wrong one names it by [key]: for Japanese, the
 * dictionaries on the phone, IPADIC and UniDic, JMdict's words, Crosstune's own rules (二人 as ふたり, 側 as そば),
 * the lyrics' own reading in brackets, UtaTen's sung readings, ones heard by Whisper, ChatGPT's, or the user's own on a
 * kept line; for Chinese, Android's pinyin; for Korean, Crosstune's romaja; for the rest, Android's
 * Latin letters.
 */
internal enum class Reader(val key: String) {
    IPADIC("ipadic"), UNIDIC("unidic"), JMDICT("jmdict"), RULES("crosstune_rules"), LYRICS("lyrics_ruby"), SUNG("utaten"), CHATGPT("chatgpt"), USER("user"),
    PINYIN("android_pinyin"), ROMAJA("crosstune_romaja"), LATIN("android_latin"), HEARD("whisper");

    companion object {
        /** The reader named [key], as kept on disk; null for one this version doesn't know. */
        fun of(key: String): Reader? = entries.firstOrNull { it.key == key }
    }
}

/**
 * A piece of a line, with how it's read when that isn't plain from it, e.g. kanji with their kana;
 * [by] whatever put that reading right, when something did after the line was read.
 */
internal data class Ruby(val text: String, val reading: String? = null, val by: Reader? = null)

/**
 * How a line reads: in [parts], each piece with its reading over it; [reading] the whole line as
 * read, in kana or pinyin; and [romanized], in Latin letters, as it's said. Japanese has them
 * [typed] too, as a keyboard spells them: sensei, not sensee, and を as wo.
 */
internal data class LineReading(val parts: List<Ruby>, val reading: String, val romanized: String, val typed: String = romanized) {
    /** Its kanji in kana, and the rest as written, katakana and all; not in parts, its reading. */
    val kana: String get() = if (parts.isEmpty()) reading else parts.kana

    /** Its Latin letters as it's said, or as it's [typed]. */
    fun latin(typed: Boolean) = if (typed) this.typed else romanized
}

/** It with its katakana in hiragana, when [on]: どあ for ドア. */
internal fun String.inHiragana(on: Boolean): String =
    if (on) Readings.hiragana(this) else this

/** How far katakana sits from the same hiragana in Unicode, ア to あ. */
private const val KATAKANA_TO_HIRAGANA = 0x60

/** The parts' kanji in kana, and the rest as written, katakana and all. */
internal val List<Ruby>.kana: String get() = joinToString("") { it.reading ?: it.text }

/**
 * A word of a line: as written, how it reads when that isn't plain from it, and what to look up
 * for its meaning, e.g. 分かる for 分かった; its Latin letters as it's said, and as it's [typed];
 * what read it, [by], the first what read its kanji; and [modern], how it's spelled today when it's written in old kana.
 */
internal data class Word(
    val text: String,
    val reading: String? = null,
    val romanized: String? = null,
    val lookup: String = text,
    val typed: String? = romanized,
    val by: List<Reader> = emptyList(),
    /** How it's spelled today, when it's written in old kana, 思い出 for 思ひ出; the lyric keeps what it says. */
    val modern: String? = null,
    /**
     * How [lookup] reads, in hiragana, as the dictionary that read the word gives it: 来る くる for 来た read きた. Null
     * when it doesn't say, or the word's reading was put right after it was read.
     */
    val lookupKana: String? = null
)

/**
 * Romaji as it's [said] and as it's [typed], the one picked, typed when [typedFirst], first; the
 * other only where it's spelled otherwise, sensee and sensei, but wa once.
 */
internal fun bothRomaji(said: String?, typed: String?, typedFirst: Boolean): List<String> =
    (if (typedFirst) listOf(typed, said) else listOf(said, typed)).filterNotNull().filter(String::isNotBlank).distinct()

/** How a word reads as its details show it: its reading, then its romaji as said and typed, the typed first when [typedFirst]. */
internal fun Word.shown(typedFirst: Boolean): List<String> = (listOfNotNull(reading) + bothRomaji(romanized, typed, typedFirst)).distinct()

/** A reading put right [by] something: on line [line], from 0, [kanji] reads [reading], in hiragana. */
internal data class ReadingFix(val line: Int, val kanji: String, val reading: String, val by: Reader)

/** Readings of lyrics in Japanese, Chinese and Korean, and Latin letters for other scripts, all worked out on the phone. */
internal object Readings {

    /**
     * Bumped when words are read otherwise than before, so the readings kept with a song's words are
     * worked out again: 2 for the readings a song is sung with, which were asked for in a way that found none,
     * and the dictionary's common misreadings, as 君 after a pause; 4 for counters, minutes, classical
     * verbs, the nouns IPADIC takes for suffixes, and the words JMdict reads one way only; 5 for words in old kana
     * alone that IPADIC splits, とりあふ and おもひで, modern words in kana that only looked old, さいふ said as written, 何分 as なんぷん,
     * 洒落る, and numbers that start a longer word, 一重項. 6 for a kana noun split before a small kana.
     * 7 for kana already spelled as written, はいひん and ばいひん.
     * 8 for old verb endings written with a large つ.
     * 9 for successive old kana pairs in けふけふ.
     * 10 for an old ほ said お in kana alone.
     * 11 for standalone old kana read with the built-in dictionary.
     * 12 for a suffix that follows a word it can't join, 等 after a verb, 桜 after a counter, and 千夜.
     * 13 for any word in kana IPADIC starts on a small kana, じゅぎょう and いっしょ, and the small vowels that draw a word out, ありがとぉ.
     * 14 for a drawn-out よ after a connective, まってよぉ, looked up as the ending particle.
     * 15 for a long mark or a small vowel that draws out a word IPADIC split.
     * 16 for a word before small っ that left the tokenizer with no way through.
     * 17 to space the Japanese copula apart from the word it follows.
     * 19 to distinguish interrogative 何だ from the interjection.
     * 25 to keep なでなで together before particles and copulas.
     * 26 to separate 何 or なん from explanatory なんだ.
     * 27 to read colloquial adjectives, すげえ for すごい, and nouns, おめえ for お前, as one word.
     * 28 to keep commands with an object or a person subject as verbs.
     * 29 to keep object commands before punctuation followed by another clause.
     * 30 to keep object commands across pauses and before spaces.
     * 31 to look up かわええ as かわいい, and read 頭がいてえ as 頭 が いてえ with UniDic.
     * 32 to read colloquial adjectives before a noun, after an adverb and before んだ, Kansai ええ as いい, まじうざい, 頭蓋 and 一口.
     * 33 to read full-width numbers as half-width ones and look up phrase-final いい after でも as the adjective.
     * 34 to read grouped and decimal numbers whole, say minutes and other counters with the numbers before them,
     * keep digits except where their sound changes, and keep a word's sound when another reading is corrected.
     * 35 to look up a kana verb before だり that IPADIC splits as another verb, つかんだり as つかむ, not つく, and read
     * colloquial adjectives after a subject that ends in だけ or の, 足だけがいてえ and 走るのがおせえ.
     * 36 to read an old kanji's adjective stem before して as the verb, 戀して こいして, not *して; 37 to apply sung and kept fixes across plain unread-kanji parts; 38 to read split potential verbs in える (云える) and colloquial adjectives after sentence-ending punctuation or opening quotes (骨が折れた。いてえ！).
     * Use the phrase around colloquial adjectives and verbs, tell a seal from a mark, and recognize かど and まど.
     * Use the month and words such as 付け to tell the first of a month from a day of time.
     * Read old and half-width kana, separate voicing marks and long vowels in lyrics and tapped words.
     * Keep kana adjectives whole after まじ, before ない and before んだ. Read the kana that end a noun only once.
     * 39 to write Serbian's and Macedonian's own letters, Kazakh's, Tatar's and others', and a й or ё written as two.
     * 40 to read a Chinese song with a ・ in pinyin, keep a drawn-out katakana word after a kanji in katakana, and leave a
     * kanji the dictionary has no reading for as it is.
     */
    const val VERSION = 40

    /** The script [lines] are in: any kana is Japanese, as Japanese mixes kana with kanji, which Chinese never does. */
    fun scriptOf(lines: List<String>): Script? {
        val text = lines.joinToString("")
        return when {
            text.any(::isJapanese) -> Script.JAPANESE
            text.any(::isHangul) -> Script.KOREAN
            text.any(::isHan) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> Script.CHINESE
            else -> null
        }
    }

    /** The script [lines] show in, which also has any other script most of the letters are in, as Android 10 on can write those in Latin letters. */
    fun displayScriptOf(lines: List<String>): Script? {
        val text = lines.joinToString("")
        val script = scriptOf(lines)
        // Loose Hangul letters, as a laugh's ㅋㅋ, don't make a song in another script Korean.
        val hasOnlyLoose = script == Script.KOREAN && text.none { it in '가'..'힣' || isHan(it) }
        if (script != null && !hasOnlyLoose) return script
        return mostlyIn(text).takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q } ?: script
    }

    /** The other script most of [text]'s letters are in, so a Russian word in an English song doesn't make it Russian. */
    private fun mostlyIn(text: String): Script? {
        val letters = text.filter(Char::isLetter)
        val (script, count) = letters.groupingBy(::scriptOfLetter).eachCount().filterKeys { it != null }.maxByOrNull { it.value } ?: return null
        return script.takeIf { count * 2 > letters.length }
    }

    private fun scriptOfLetter(c: Char): Script? = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.CYRILLIC -> Script.CYRILLIC
        Character.UnicodeScript.GREEK -> Script.GREEK
        Character.UnicodeScript.ARABIC -> Script.ARABIC
        Character.UnicodeScript.HEBREW -> Script.HEBREW
        Character.UnicodeScript.THAI -> Script.THAI
        Character.UnicodeScript.DEVANAGARI, Character.UnicodeScript.BENGALI, Character.UnicodeScript.GURMUKHI, Character.UnicodeScript.GUJARATI,
        Character.UnicodeScript.TAMIL, Character.UnicodeScript.TELUGU, Character.UnicodeScript.KANNADA, Character.UnicodeScript.MALAYALAM -> Script.INDIC
        else -> null
    }

    /** How each of [lines] reads, in [script]. Japanese takes a moment the first time, to load its dictionary. */
    // Words are only ever Chinese from Android 10 on, see scriptOf.
    @SuppressLint("NewApi")
    fun of(lines: List<String>, script: Script): List<LineReading> = when (script) {
        Script.JAPANESE -> lines.map(::japanese)
        Script.CHINESE -> lines.map(::chinese)
        Script.KOREAN -> lines.map(::korean)
        else -> lines.map(::latinized)
    }.zip(lines) { reading, line ->
        // A line already in Latin letters, as an English one in a Korean song, isn't written out again.
        if (letters(reading.romanized) == letters(line)) reading.copy(romanized = "", typed = "") else reading
    }

    private fun letters(text: String) = text.filter(Char::isLetterOrDigit).lowercase()

    private val tokenizer by lazy { SmallKanaTokenizer { oldKana } }

    private fun japanese(line: String): LineReading {
        val given = givenReadings(line)
        val pieces = japanesePieces(line, given)
        val parts = pieces.flatMap { piece ->
            if (piece.surface.none(::isHan) || piece.kana == piece.surface) return@flatMap listOf(Ruby(piece.surface))
            // A reading the lyrics give for kanji with kana among them, 不本意な現状 as いま, goes over all of it.
            if (piece.reader == Reader.LYRICS) laidOver(piece.surface, piece.kana) else furigana(piece.surface, piece.kana)
        }
        return LineReading(
            joined(withGiven(parts, given)),
            pieces.joinToString("") { it.kana },
            romanizedLine(pieces, typed = false),
            romanizedLine(pieces, typed = true)
        )
    }

    /** UniDic, once it's on the phone: Japanese is read with it too, where it knows better than IPADIC. */
    @Volatile
    var uniDic: com.atilika.kuromoji.unidic.Tokenizer? = null

    private fun japanesePieces(line: String, given: List<Given>): List<Piece> {
        val words = pieces(withoutGiven(line, given))
        return readAsGiven(together(shiftedAdjectives(words)), given)
    }

    /**
     * Read the same kana in both dictionaries. Put the original letters back after the dictionaries agree on the cuts: those
     * of half-width kana, and the katakana of a word after a kanji, ウメェ in 空ウメェ, which [okurigana] reads in hiragana.
     */
    private fun pieces(line: String): List<Piece> {
        val joined = joinedMarks(line, attach = true)
        var at = 0
        return piecesOf(if (joined == null) line else joined.text).map { piece ->
            val start = at
            at += piece.surface.length
            piece.writtenAs(if (joined == null) line.substring(start, at) else joined.slice(start, at))
        }
    }

    /** Each boundary in the dictionary's text points back to the same boundary in the lyric. */
    class JoinedMarks(private val line: String, val text: String, private val inLine: IntArray) {
        fun offset(at: Int) = inLine[at]
        fun slice(start: Int, end: Int) = line.substring(offset(start), offset(end))
    }

    /**
     * Join only kana, never normalize a whole lyric: NFKC would also change numbers, punctuation and other scripts.
     * [attach] keeps a combining mark on a kana even when it can't voice it, as in a strained あ. The dictionary sees
     * just あ and the slice keeps both letters. A spacing mark that makes no kana stays a character of its own.
     */
    fun joinedMarks(line: String, attach: Boolean = false): JoinedMarks? {
        if (line.none { it in 'ｦ'..'ﾟ' || it in '\u3099'..'゜' }) return null
        val text = StringBuilder(line.length)
        val inLine = IntArray(line.length + 1)
        for ((at, c) in line.withIndex()) {
            val last = text.lastOrNull()
            val mark = MARKS[c]
            if (mark != null && last != null && kanaLetter(last)) {
                val joined = if (line[at - 1] in MARKS) null else voicedKana(last, mark)
                if (joined != null) {
                    text[text.lastIndex] = joined
                    continue
                }
                if (attach && c == mark) continue
            }
            inLine[text.length] = at
            text.append(wideKana(c, last))
        }
        inLine[text.length] = line.length
        return JoinedMarks(line, text.toString(), inLine)
    }

    /** The kana as read, where we don't need the offsets back into the line. */
    fun joinedKana(line: String, attach: Boolean = false): String {
        val joined = joinedMarks(line, attach) ?: return line
        return joined.text
    }

    private fun String.endsInKana() = kanaLetter(joinedKana(this, attach = true).last())

    private fun kanaLetter(c: Char) = isKana(c) && c.isLetter() && c != 'ｰ'

    private fun wideKana(c: Char, last: Char?): Char = when {
        c !in 'ｦ'..'ﾝ' -> c
        c == 'ｰ' && (last == null || !kanaLetter(last)) -> c
        else -> Normalizer.normalize(c.toString(), Normalizer.Form.NFKC).single()
    }

    /** The voiced w row exists only in katakana. */
    private fun voicedKana(kana: Char, mark: Char): Char? {
        val letter = if (kana in "わゐゑを") kana + KATAKANA_TO_HIRAGANA else kana
        return Normalizer.normalize("$letter$mark", Normalizer.Form.NFC).singleOrNull()
    }

    private val MARKS = mapOf(
        '\u3099' to '\u3099', '゛' to '\u3099', 'ﾞ' to '\u3099',
        '\u309a' to '\u309a', '゜' to '\u309a', 'ﾟ' to '\u309a'
    )

    /** A mark at the end of a tapped kana belongs to it. A mark at the start never starts a word. */
    private fun String.wordText() = trimStart { !it.isLetterOrDigit() || it in MARKS }.trimEnd { !it.isLetterOrDigit() && it !in MARKS }

    // Kanji in their old forms, as 燈 for 灯, read as the new ones the dictionary knows, and a digit
    // counting something, as 2 in 2人, as its kanji, 二人 ふたり, not a number on its own: they stay as written.
    private fun piecesOf(line: String): List<Piece> {
        // Each place in a number grouped by threes, and each but its first, where a piece joins the one before.
        val grouped = if (line.any { it in COMMAS }) groupedNumbers(line) else emptyList()
        val inNumber = grouped.flatten().toSet()
        val joining = grouped.flatMap { it.drop(1) }.toSet()
        val text = line.mapIndexed { at, c ->
            NEW_FORMS[c] ?: KANJI_DIGITS[c]?.takeIf { counts(line, at) } ?: halfWidthInNumber(line, at, at in inNumber) ?: c
        }.joinToString("")
        val amounts = quantitiesBeforeNo(line, text, ipadicPieces(line, text))
        val known = okurigana(line, text, whichOne(cornerOrWindow(amounts)))
        val other = uniDic
        val wordsInLine = if (other == null) known else mixed(known, uniDicPieces(other, line, text))
        val joined = groupedNumbersJoined(wordsInLine, text, joining)
        val read = saidAsWritten(modernPieces(splitLeadingLongMarks(line, text, joined)))
        val old = if (other == null) wholeOldKanaWord(line, read) ?: read else read
        val words = painInKana(goodAfterDemo(nanDa(clauseNan(repeatedKatakanaNanDa(particleBeforeMou(old))))))
        val numbers = if (line.any { it in POINTS }) decimalNumbers(words) else words
        return if ("分の" in line) minutesBeforeNo(numbers) else numbers
    }

    /**
     * いたい after a subject's が, ending its phrase, is 痛い, it hurts: 頭がいたい. IPADIC reads it as いる and たい, want to
     * be, which takes no が of a thing. After a person, 君がいたい, it can be. Before よ IPADIC can give the adjective
     * even when the line says who wants to stay and where, ここには僕だけがいたいよ.
     */
    private fun painInKana(pieces: List<Piece>): List<Piece> = buildList {
        val words = pieces.listIterator()
        while (words.hasNext()) {
            val piece = words.next()
            val next = pieces.getOrNull(words.nextIndex())
            val subject = markedSubject()
            val split = piece.surface == "い" && piece.base == "いる" && next?.surface == "たい" && next.kind == "助動詞"
            when {
                split && subject != null && !personAt(subject) && completesPredicate(pieces.nextPieces(words.nextIndex() + 1, 3)) -> {
                    add(Piece("いたい", "いたい", "形容詞", "自立", end = words.next().end, reader = Reader.RULES))
                }
                piece.surface == "いたい" && subject != null && personAt(subject) && placeBeforeSubject(subject) -> {
                    add(Piece("いたい", "いたい", "動詞", "自立", "いる", end = piece.end, reader = Reader.RULES, baseKana = "いる"))
                }
                else -> add(piece)
            }
        }
    }

    /** A place marked by に or には just before the person. */
    private fun List<Piece>.placeBeforeSubject(subject: Int): Boolean {
        val ni = subject - if (getOrNull(subject - 1)?.surface == "は") 2 else 1
        return getOrNull(ni)?.surface == "に" && getOrNull(ni - 1)?.isNoun == true
    }

    private fun completesPredicate(after: List<Piece>) = phraseEnds(after) || goesOn(after)

    // Looking just past a word mustn't copy the rest of a long line for each word.
    private fun List<Piece>.nextPieces(start: Int, count: Int) = subList(start, minOf(size, start + count))

    /**
     * いい after でも, ending a phrase, is the adjective: 誰でもいい is "anyone is fine". IPADIC takes it there for the verb
     * 言う, so it would look up いう; with a word after it, 誰でもいいよ, IPADIC already has the adjective. An object before
     * it is said, as the adjective takes none: それをここでもいい、 is the verb going on.
     */
    private fun goodAfterDemo(pieces: List<Piece>): List<Piece> = pieces.mapIndexed { at, piece ->
        val saidIi = piece.surface == "いい" && piece.base == "いう"
        if (!saidIi || pieces.getOrNull(at - 1)?.surface != "でも") return@mapIndexed piece
        if (pieces.getOrNull(at + 1).isPause() && !objectInClause(pieces.subList(0, at))) {
            Piece(piece.surface, piece.kana, "形容詞", "自立", "いい", piece.spoken, piece.end, reader = Reader.RULES)
        } else piece
    }

    /**
     * Before の, IPADIC can take いっぱい for the verb いう and one long unknown word starting at ぱい. Read just the
     * rest of that word again. At a phrase start, に can't be a particle: にさんの is 二三の, two or three of something.
     */
    private fun quantitiesBeforeNo(line: String, text: String, pieces: List<Piece>): List<Piece> {
        if ("いっぱいの" !in text && "にさんの" !in text) return pieces
        return buildList {
            val words = pieces.listIterator()
            while (words.hasNext()) {
                val first = words.next()
                val amount = when {
                    first.surface == "いっ" && text.startsWith("ぱいの", first.end) ->
                        Piece("いっぱい", "いっぱい", "副詞", "一般", end = first.end + 2, reader = Reader.RULES)
                    first.surface == "に" && pieces.startsPhrase(words.previousIndex()) && text.startsWith("さんの", first.end) ->
                        Piece("にさん", "にさん", "名詞", "副詞可能", "二三", end = first.end + 2, reader = Reader.RULES, baseKana = "にさん")
                    else -> {
                        add(first)
                        continue
                    }
                }
                add(amount)
                var end = words.next().end
                while (end < amount.end) end = words.next().end
                if (end == amount.end) continue
                val rest = text.substring(amount.end, end)
                tokenizer.tokenize(rest).mapTo(this) { ipadicPiece(line, it, amount.end) }
            }
        }
    }

    /**
     * IPADIC cuts かど (corner) and まど (window) as か or ま and ど, "even though". Where nothing or a mark comes before,
     * か can't be a particle and ま no filler, as ど follows only a verb: かどいつも曲がる and まどを開けて are the corner
     * and the window, as UniDic reads them.
     */
    private fun cornerOrWindow(pieces: List<Piece>): List<Piece> = buildList {
        for (piece in pieces) {
            val stem = lastOrNull()?.takeIf { it.surface == "か" || it.surface == "ま" }
            val starts = getOrNull(lastIndex - 1).isPause()
            val afterVerb = piece.surface == "ど" && piece.subkind == "接続助詞"
            if (stem != null && starts && afterVerb) {
                val noun = stem.surface + piece.surface
                set(lastIndex, Piece(noun, noun, "名詞", "一般", end = piece.end, reader = Reader.RULES))
            } else add(piece)
        }
    }

    /**
     * IPADIC cuts どいつ, which one, wrong: どい, from どく (step aside), and つ or つら, or ど and いつ, いつも (always) or
     * いつか (someday). It's one word, as UniDic has it, when it starts its phrase. The ど of 待てどいつも goes with the
     * verb, and the ど of まどいつも goes with the window. In このかどいつも, the か goes with the corner, not どいつ.
     * The で and が that follow どい and つ, as in どいつでも and どいつが, are tagged as a verb's endings, where
     * after 誰 they're particles.
     */
    private fun whichOne(pieces: List<Piece>): List<Piece> = buildList {
        for ((at, piece) in pieces.withIndex()) {
            val last = lastOrNull()
            val rest = last?.takeIf { startsPhrase(lastIndex) }?.let { afterWhichOne(it.surface, piece.surface) }
            if (rest == null) {
                if (piece.surface in setOf("で", "が") && last?.surface == "どいつ") {
                    add(Piece(piece.surface, piece.surface, "助詞", "格助詞", end = piece.end, reader = Reader.RULES))
                } else add(piece)
                continue
            }
            val afterKaDo = last.surface == "ど" && getOrNull(lastIndex - 1)?.surface == "か"
            val reading = if (afterKaDo && rest in setOf("も", "か")) {
                cornerChoice(lastIndex - 2, rest, pieces.nextPieces(at + 1, CORNER_CONTEXT))
            } else CornerChoice.QUESTION
            when (reading) {
                CornerChoice.CORNER -> {
                    set(lastIndex - 1, Piece("かど", "かど", "名詞", "一般", end = last.end, reader = Reader.RULES))
                    removeAt(lastIndex)
                    add(piece)
                }
                CornerChoice.QUESTION -> {
                    set(lastIndex, Piece("どいつ", "どいつ", "名詞", "代名詞", end = piece.end - rest.length, reader = Reader.RULES))
                    WHICH_ONE_ENDS[rest]?.let { (kind, subkind) -> add(Piece(rest, rest, kind, subkind, end = piece.end, reader = Reader.RULES)) }
                }
                CornerChoice.DICTIONARY -> add(piece)
            }
        }
    }

    private enum class CornerChoice { CORNER, QUESTION, DICTIONARY }

    // Leave room for the turn, its endings and a question about it. A distant 聞く can't decide every corner in a line.
    private const val CORNER_CONTEXT = 12

    /**
     * The word [at] before か and the words [after] いつも or いつか decide what to keep. A person or question word
     * can stand on its own before か, so どいつ is more plausible there. With an ordinary noun, it looks more like
     * the corner unless the first predicate asks something. A turn followed by a question か belongs to the corner.
     * Keep the corner before いつか with an ordinary owner and no asking clue. Otherwise leave the dictionary's
     * split rather than taking いつ from いつか to make どいつ.
     */
    private fun List<Piece>.cornerChoice(at: Int, rest: String, after: List<Piece>): CornerChoice {
        val before = get(at)
        if (before.kind == "連体詞" || before.surface == "あの") return CornerChoice.CORNER
        // A comma or space is a pause. Other marks end the scan, even quotes IPADIC calls nouns.
        val clause = after.asSequence().filterNot { piece -> piece.surface.all { it in " 　\t、,，" } }
            .takeWhile { it.surface.any(Char::isLetterOrDigit) }.toList()
        val first = clause.indexOfFirst { it.kind in INFLECTED }
        val turns = clause.getOrNull(first)?.base in CORNER_TURNS
        // ある before か is the verb ending a question, あるか, or "a certain", ある角: only a turn after it is the corner.
        if (before.surface == "ある" && before.kind == "動詞") return if (turns) CornerChoice.CORNER else CornerChoice.QUESTION
        val owner = getOrNull(at - 1) ?: return CornerChoice.QUESTION
        // A quantity like 少し or ぎょうさん can describe the corner with の even when tagged as an adverb.
        if (before.surface != "の" || (!owner.isNoun && owner.kind != "副詞")) return CornerChoice.QUESTION
        val personOrQuestion = owner.surface in QUESTION_WORDS || personAt(at - 1)
        return clause.cornerAfterNo(first, turns, personOrQuestion, rest)
    }

    private fun List<Piece>.cornerAfterNo(first: Int, turns: Boolean, personOrQuestion: Boolean, rest: String): CornerChoice {
        val asks = hasCornerAskingClue(first, personOrQuestion)
        if (turns && (!asks || hasQuestionAfterTurn(first))) return CornerChoice.CORNER
        if (!asks && !personOrQuestion) return CornerChoice.CORNER
        return if (rest == "か") CornerChoice.DICTIONARY else CornerChoice.QUESTION
    }

    private fun List<Piece>.personAt(at: Int) = get(at).namesPerson(getOrNull(at - 1))

    private fun Piece.namesPerson(before: Piece?): Boolean {
        if (isPronoun(this) || surface in PERSON_WORDS) return true
        // さん can also show affection for a thing or end a greeting, as in お月さん and お疲れさん.
        if (surface == "さん" && before?.surface in THINGS_WITH_SAN) return false
        // The dictionary sometimes keeps the suffix with the person, as in 母さん, or tags it alone, 君 in 田中君. A quantity
        // like たくさん is not a person.
        if (isNoun && subkind != "副詞可能" && PERSON_ENDINGS.any(surface::endsWith)) return true
        return subkind == "固有名詞" && tokenizer.knownWord(surface)?.partOfSpeechLevel3 == "人名"
    }

    private val PERSON_WORDS = setOf(
        "人", "子", "親", "父", "母", "兄", "姉", "弟", "妹", "祖父", "祖母", "息子", "娘", "友", "友達", "友人",
        "先生", "先輩", "後輩", "彼氏", "彼女", "恋人", "様", "兄貴", "姉貴", "友だち", "ともだち", "少年", "少女",
        // UniDic can keep the count and 人 in one word, 一人 in 僕一人だけが.
        "男", "女", "仲間", "家族", "一人", "二人", "ひとり", "ふたり"
    )
    private val PERSON_ENDINGS = listOf("さん", "ちゃん", "くん", "君")
    private val THINGS_WITH_SAN = setOf("日", "月", "星", "天道", "疲れ", "苦労", "駅前")

    /** A later asking verb can take up a question about someone's things. For an ordinary noun, it must come
     * first and must not already have its own object, as 聞く does in 人に道を聞く. */
    private fun List<Piece>.hasCornerAskingClue(first: Int, personOrQuestion: Boolean): Boolean =
        if (personOrQuestion) any { it.isCornerAskingPredicate }
        else getOrNull(first)?.isCornerAskingPredicate == true && take(first).none { it.surface == "を" }

    private val Piece.isCornerAskingPredicate get() = kind in INFLECTED && base in QUESTION_PREDICATES

    /** The asking verb belongs to the question about the turn, not to the か before どいつ. */
    private fun List<Piece>.hasQuestionAfterTurn(turn: Int): Boolean {
        val after = asSequence().drop(turn + 1).dropWhile { it.kind == "助動詞" || it.surface in setOf("の", "ん") }.take(2).toList()
        return after.firstOrNull()?.surface == "か" && after.getOrNull(1)?.surface != "も"
    }

    private val CORNER_TURNS = setOf("曲がる", "まがる", "曲る", "回る", "まわる")
    private val QUESTION_PREDICATES = setOf(
        "聞く", "訊く", "きく", "尋ねる", "訊ねる", "たずねる", "問う", "知る", "しる", "分かる", "わかる", "解る", "判る",
        "確かめる", "疑う", "迷う", "調べる", "聞ける", "問える"
    )

    /** What [surface] adds to どいつ after [last], どい or ど, when its start finishes the word: つら gives ら. Null when it doesn't. */
    private fun afterWhichOne(last: String, surface: String): String? {
        val start = mapOf("どい" to "つ", "ど" to "いつ")[last] ?: return null
        return surface.removePrefix(start).takeIf { surface.startsWith(start) && it in WHICH_ONE_ENDS }
    }

    /** What can follow どいつ in the piece that finishes it, with its tags: nothing, も, か or ら (of you lot). */
    private val WHICH_ONE_ENDS = mapOf("" to null, "も" to ("助詞" to "係助詞"), "か" to ("助詞" to "副助詞／並立助詞／終助詞"), "ら" to ("名詞" to "接尾"))

    /**
     * Whether the piece [at] starts its phrase: nothing, a mark or a particle comes before it. A particle can't start the
     * line, so it's the kana of a word there: か in かど (corner).
     */
    private fun List<Piece>.startsPhrase(at: Int): Boolean {
        val before = getOrNull(at - 1)
        val word = getOrNull(at - 2)?.surface?.any(Char::isLetterOrDigit) == true
        return before == null || before.surface.none(Char::isLetterOrDigit) || (before.kind == "助詞" && word)
    }

    /** A mark, a space or either end of the line. */
    private fun Piece?.isPause() = this == null || surface.none(Char::isLetterOrDigit)

    /** The tokenizer can make a single name out of repeated katakana calls. */
    private fun repeatedKatakanaNanDa(pieces: List<Piece>): List<Piece> = buildList {
        for (at in pieces.indices) {
            val piece = pieces[at]
            val after = pieces.getOrNull(at + 1)
            val calls = katakanaCalls(piece.surface)
            if (calls == null || nameParticle(after)) add(piece) else addAll(katakanaCallPieces(calls))
        }
    }

    private fun katakanaCalls(surface: String): List<String>? {
        if (!surface.startsWith("ナンダ")) return null
        val parts = surface.split('・')
        val calls = parts.all { it.isNotEmpty() && it.length % 3 == 0 && it.chunked(3).all { word -> word == "ナンダ" } }
        return parts.takeIf { calls && parts.sumOf { it.length / 3 } >= 2 }
    }

    private fun katakanaCallPieces(parts: List<String>): List<Piece> = buildList {
        for (part in parts) {
            if (isNotEmpty()) add(Piece("・", "・", "記号", "一般", reader = Reader.RULES))
            // Each part is ナンダ said again and again, as katakanaCalls found.
            part.chunked(3).forEach { add(Piece(it, "なんだ", "感動詞", "*", reader = Reader.RULES)) }
        }
    }

    /** After the call 何だ, IPADIC can take the particle よ and adverb もう for the verb よむ. */
    private fun particleBeforeMou(pieces: List<Piece>): List<Piece> = buildList {
        var skipUntil = 0
        for (at in pieces.indices) {
            if (at < skipUntil) continue
            val piece = pieces[at]
            if (pieces.particleBeforeMouAt(at)) {
                add(Piece("よ", "よ", "助詞", "終助詞", reader = Reader.RULES))
                add(Piece("もう", "もう", "副詞", "一般", spoken = "もー", reader = Reader.RULES))
                skipUntil = at + 2
            } else add(piece)
        }
    }

    private fun List<Piece>.particleBeforeMouAt(at: Int): Boolean {
        val verb = get(at)
        val afterCall = getOrNull(at - 1)?.surface == "何だ" && verb.surface == "よも" && verb.base == "よむ"
        return afterCall && getOrNull(at + 1)?.surface == "う" && getOrNull(at + 2)?.surface != "よ"
    }

    /** Clause marks can make the dictionaries read なんだ as な / ん / だ. */
    private fun clauseNan(pieces: List<Piece>): List<Piece> = buildList {
        var skipUntil = 0
        for (at in pieces.indices) {
            if (at < skipUntil) continue
            val piece = pieces[at]
            if (clauseNanAt(pieces, at)) {
                add(Piece("なん", "なん", "名詞", "代名詞", reader = Reader.RULES))
                skipUntil = at + 2
            } else {
                add(piece)
            }
        }
    }

    private fun clauseNanAt(pieces: List<Piece>, at: Int): Boolean {
        val before = pieces.getOrNull(at - 1)?.surface ?: return false
        val copula = pieces.getOrNull(at + 2)
        val clauseMark = before.firstOrNull()?.let { it in ",!?" } == true && before.all { it in ",!?" }
        return clauseMark && pieces[at].surface == "な" &&
            pieces.getOrNull(at + 1)?.surface == "ん" && copula?.surface == "だ" && copula.startsCopula
    }

    /** IPADIC can call 何だ an interjection after a topic; both dictionaries split an opening なんだ. */
    private fun nanDa(pieces: List<Piece>): List<Piece> = finalNanjaParticle(buildList {
        var skipUntil = 0
        for (at in pieces.indices) {
            if (at < skipUntil) continue
            val piece = pieces[at]
            val explanation = pieces.interrogativePiece(at)
            if (explanation != null) {
                addAll(explanation.first)
                skipUntil = at + explanation.second
                continue
            }
            val length = pieces.nanDaRewriteLength(at)
            if (length > 0) {
                addAll(pieces.repeatedNanDaPieces(at, length))
                skipUntil = at + length
                continue
            }
            val before = pieces.getOrNull(at - 1)
            val after = pieces.getOrNull(at + 1)
            val subject = pieces.nanDaHasSubject(at)
            val question = nanDaQuestion(piece, before, after, subject)
            val call = !subject && nanDaCall(pieces, at)
            when {
                piece.canSplitNanDa() && question -> {
                    add(Piece(piece.surface.dropLast(1), "なん", "名詞", "代名詞", reader = Reader.RULES))
                    add(Piece(piece.surface.takeLast(1), "だ", "助動詞", "*", reader = Reader.RULES, startsCopula = true))
                }
                call -> {
                    add(Piece(piece.surface + pieces[at + 1].surface, "なんだ", "感動詞", "*", reader = Reader.RULES))
                    skipUntil = at + 2
                }
                else -> add(piece)
            }
        }
    })

    private val NANJA_FINAL_PARTICLES = setOf('な', 'よ', 'ね', 'さ', 'の')

    private fun finalNanjaParticle(pieces: List<Piece>): List<Piece> = pieces.flatMapIndexed { at, piece ->
        val head = pieces.getOrNull(at - 2)
        val before = pieces.getOrNull(at - 1)
        val explanation = head?.surface == "なん" && head.base == "なんだ" && before?.surface == "じゃ"
        val attached = piece.surface.drop(1)
        val particle = piece.surface.startsWith("い") && attached.all { it in NANJA_FINAL_PARTICLES }
        if (explanation && particle && pieces.finalNanjaSuffix(at + 1)) {
            ("い" + attached).map { Piece(it.toString(), it.toString(), "助詞", "終助詞", reader = Reader.RULES) }
        } else listOf(piece)
    }

    private fun List<Piece>.finalNanjaSuffix(at: Int) = drop(at).takeWhile { it.kind != "記号" }
        .all { it.kind == "助詞" && it.surface.all { c -> c in NANJA_FINAL_PARTICLES } }

    /** Read the copula after 何なん as it would be read after a noun, even if the dictionary joined its pieces. */
    private fun List<Piece>.interrogativePiece(at: Int): Pair<List<Piece>, Int>? {
        if (getOrNull(at - 1)?.surface !in setOf("何", "なん")) return null
        val suffix = drop(at).joinToString("") { it.surface }
        if (!suffix.startsWith("なん")) return null
        val copula = suffix.drop(2)
        if (!copula.startsWith("だ") && !copula.startsWith("で") && !copula.startsWith("じゃ")) return null
        val afterNoun = pieces("花" + copula)
        if (afterNoun.firstOrNull()?.surface != "花") return null
        val tail = afterNoun.drop(1)
        val first = tail.firstOrNull() ?: return null
        val de = first.surface == "で" && first.kind == "助詞"
        if (!first.startsCopula && !first.surface.startsWith("じゃ") && !de) return null
        if (tail.joinToString("") { it.surface } != copula) return null
        val boundaries = drop(at).runningFold(0) { length, piece -> length + piece.surface.length }.drop(1)
        var end = 2
        val last = tail.indexOfFirst { piece ->
            end += piece.surface.length
            end in boundaries
        }
        if (last < 0) return null
        val consumed = boundaries.indexOf(end) + 1
        return (listOf(Piece("なん", "なん", "名詞", "代名詞", "なんだ", reader = Reader.RULES)) + tail.take(last + 1)) to consumed
    }

    private fun nanDaQuestion(piece: Piece, before: Piece?, after: Piece?, subject: Boolean): Boolean {
        val nameBeforeParticle = piece.surface == "ナンダ" && nameParticle(after)
        return !nameBeforeParticle && (subject || after?.surface in NAN_DA_PARTICLES || after?.surface in setOf("?", "？") ||
            openingNanDaContinues(before, after))
    }

    private fun Piece.canSplitNanDa() = surface == "ナンダ" || surface in setOf("何だ", "何ダ") && kind == "感動詞"

    private fun nameParticle(piece: Piece?) = piece?.kind == "助詞" && piece.surface !in NAN_DA_PARTICLES

    private fun List<Piece>.repeatedNanDaPieces(at: Int, length: Int): List<Piece> {
        val surface = subList(at, at + length).joinToString("") { it.surface }
        if (!nanDaHasSubject(at)) return listOf(Piece(surface, "なんだ", "感動詞", "*", reader = Reader.RULES))
        val head = surface.dropLast(1)
        return listOf(
            Piece(head, "なん", "名詞", "代名詞", reader = Reader.RULES),
            Piece(surface.takeLast(1), "だ", "助動詞", "*", reader = Reader.RULES, startsCopula = true),
        )
    }

    private fun List<Piece>.nanDaHasSubject(at: Int) = if (get(at).surface.startsWith("何")) {
        beforeAdverbs(at)?.nanDaSubject() == true
    } else {
        beforeAdverbs(at)?.isNanDaTopic() == true
    }

    private fun Piece.nanDaSubject() = kind == "名詞" && surface.any(Char::isLetterOrDigit) || isNanDaTopic()

    private fun Piece.isNanDaTopic() = kind == "助詞" && when (kana) {
        "は", "も" -> subkind == "係助詞"
        "が" -> subkind == "格助詞"
        else -> false
    }

    private fun List<Piece>.beforeAdverbs(at: Int): Piece? {
        val skipped = (at - 1 downTo 0).takeWhile { adverbOrComma(it) }
        val before = getOrNull(at - skipped.size - 1)
        if (before?.isNanDaTopic() == true) return before
        return skipped.firstOrNull { get(it).nanDaComma() }?.let(::get) ?: before
    }

    private fun Piece.nanDaComma() = surface in setOf(",", "，", "、")

    private val NAN_DA_PARTICLES = setOf("か", "よ", "ね", "カ", "ヨ", "ネ")

    // Both dictionaries can tag 一体 as an ordinary noun.
    private val NAN_DA_ADVERB_FALLBACKS = setOf("一体")

    private fun List<Piece>.adverbOrComma(at: Int): Boolean {
        val piece = get(at)
        return piece.kind == "副詞" || piece.surface in NAN_DA_ADVERB_FALLBACKS || piece.nanDaComma()
    }

    private fun Piece?.endsNanDaCall() = this == null || surface.isBlank() ||
        surface.firstOrNull()?.let { it in "、，,。．.!！；;：:」』）)】〉》］]｝}”’｣»›⟩〟" } == true

    private fun openingNanDaContinues(before: Piece?, after: Piece?) =
        nanDaOpening(before) && !after.endsNanDaCall()

    private fun nanDaOpening(before: Piece?) =
        before == null || before.surface in OPENING || before.surface in "、。，．,.！？!?；;：:…"

    private fun List<Piece>.nanDaLength(at: Int): Int {
        val head = getOrNull(at) ?: return 0
        val next = getOrNull(at + 1)
        val copula = getOrNull(at + 2)
        val length = when {
            head.surface in setOf("何だ", "何ダ", "なんだ", "なんダ", "ナンだ", "ナンダ") -> 1
            head.surface in setOf("何", "なん", "ナン") && next?.surface in setOf("だ", "ダ") && next?.startsCopula == true -> 2
            head.surface == "な" && next?.surface == "ん" && copula?.surface == "だ" && copula.startsCopula -> 3
            else -> 0
        }
        return length.takeUnless { getOrNull(at + it)?.surface in NAN_DA_PARTICLES } ?: 0
    }

    private fun Piece.nanDaJoiner() = surface.firstOrNull()?.let { it in " \t　,，、～・" } == true && surface.all { it in " \t　,，、～・" }

    private fun List<Piece>.nanDaRewriteLength(at: Int): Int {
        val repeated = repeatedNanDaLength(at)
        if (repeated > 0) return repeated
        val before = beforeAdverbs(at)
        return nanDaLength(at).takeIf { it == 3 && (nanDaHasSubject(at) || before?.kind == "名詞" && before.surface != "何") } ?: 0
    }

    private fun List<Piece>.repeatedNanDaLength(at: Int): Int {
        val length = nanDaLength(at)
        if (length == 0) return 0
        val next = (at + length until size).firstOrNull { !get(it).nanDaJoiner() } ?: size
        if (nanDaLength(next) > 0) return length
        val before = (at - 1 downTo 0).firstOrNull { !get(it).nanDaJoiner() } ?: -1
        return length.takeIf { (1..3).any { width -> nanDaLength(before - width + 1) == width } } ?: 0
    }

    private fun nanDaCall(pieces: List<Piece>, at: Int): Boolean {
        val before = pieces.getOrNull(at - 1)
        val after = pieces.getOrNull(at + 1)
        val next = pieces.getOrNull(at + 2)
        return pieces[at].surface in setOf("なん", "ナン") && after?.surface in setOf("だ", "ダ") && after?.startsCopula == true &&
            nanDaOpening(before) && next.endsNanDaCall()
    }

    /**
     * [line] as IPADIC splits [text], the line with its kanji made the dictionary's. Where small vowels draw out a
     * word, せんせぃ or かわぃぃ, it's first read with them full size, せんせい and かわいい: where the dictionary knows
     * that for one word, it's that word, as written. Elsewhere, ありがとぉ, the small vowels go with the word before,
     * which keeps its reading.
     */
    private fun ipadicPieces(line: String, text: String): List<Piece> {
        val draws = text.indices.filter { tokenizer.drawsOut(text, it) }.toSet()
        val split = ipadicPieces(line, tokenizer.tokenize(text))
        val drawn = drawnOut(text, rejoinDrawnWords(text, split, draws))
        if (draws.isEmpty()) return drawn
        val whole = tokenizer.tokenize(text.mapIndexed { at, c -> if (at in draws) c + 1 else c }.joinToString(""))
        val pieces = ipadicPieces(line, whole)
        val out = mutableListOf<Piece>()
        var i = 0
        var j = 0
        // Both end where the text does, so they run out together.
        while (i < drawn.size) {
            val first = j
            val a = mutableListOf(drawn[i++])
            val b = mutableListOf(pieces[j++])
            while (a.last().end != b.last().end) if (a.last().end < b.last().end) a += drawn[i++] else b += pieces[j++]
            // One word, so a word read right before, ない in しらないぃ, isn't split for another, しらな and いい. And a
            // particle drawn out, よぉ in そうだよぉ, isn't the call よお: still a particle, ねえ in そうだねぇ, or another
            // word, もう in もぅいいよ, where IPADIC took も for one, it is. Only a particle alone: IPADIC takes か and わ
            // in かわぃぃ for particles, where かわいい is the word. And never first: no particle starts a line, so よぉ in
            // よぉ、元気？ is the call.
            val particle = i > 1 && drawnOutParticle(a, draws)
            val word = whole[first].takeIf { j == first + 1 && it.isKnown && it.position !in draws && !(particle && it.partOfSpeechLevel1 == "感動詞") }
            out += if (word != null && word.surface.indices.any { word.position + it in draws }) b else a
        }
        return out
    }

    /** Recognize a word IPADIC split at a long mark or at a small vowel that repeats a sound, as in だぁいすき. */
    private fun rejoinDrawnWords(text: String, pieces: List<Piece>, draws: Set<Int>): List<Piece> {
        if ('ー' !in text && draws.isEmpty()) return pieces
        val out = ArrayList<Piece>(pieces.size)
        var first = 0
        while (first < pieces.size) {
            val replacement = drawnWord(text, pieces, first, draws)
            if (replacement == null) out += pieces[first] else out += replacement
            val end = out.last().end
            do { first++ } while (pieces[first - 1].end < end)
        }
        return out
    }

    /** The longest known kana word at this split, with the lyric's own vowels kept for romaji. */
    private fun drawnWord(text: String, pieces: List<Piece>, first: Int, draws: Set<Int>): List<Piece>? {
        val head = pieces[first]
        val start = head.end - head.surface.length
        drawnAuxiliaryHead(text, pieces, first, start)?.let { return listOf(it) }
        // Keep the particle that follows a cry, as in おぉと叫ぶ, where おと would name a sound.
        val cryWithParticle = head.kind == "感動詞" && pieces.getOrNull(first + 1)?.kind == "助詞"
        val limit = drawnWordEnd(text, start)
        val candidates = (first..pieces.lastIndex).asSequence().map(pieces::get)
            .takeWhile { it.end <= limit }.drop(1)
        return candidates.mapNotNull { last ->
            val kana = text.substring(start, last.end)
            val lookup = when {
                'ー' in kana -> longMarkLookup(kana)
                cryWithParticle -> null
                else -> smallVowelLookup(kana, start, last, draws)
            }
            if (lookup != null) listOf(drawnNoun(kana, lookup, last.end)) else drawnNounWithCase(kana, last)
        }.lastOrNull()
    }

    private fun drawnNoun(kana: String, lookup: String, end: Int) =
        Piece(kana, kana, "名詞", "一般", lookup, end = end, reader = Reader.RULES)

    /** IPADIC can read だに as one particle. Keep に separate when the preceding sounds name a noun, as in そーだにする. */
    private fun drawnNounWithCase(kana: String, last: Piece): List<Piece>? {
        if ('ー' !in kana || last.kind != "助詞" || last.surface.length < 2) return null
        val noun = kana.dropLast(1)
        val lookup = longMarkLookup(noun) ?: return null
        val suffix = kana.takeLast(1)
        val particle = tokenizer.tokenize(lookup + suffix).last()
        if (particle.surface != suffix || !caseNeedsNoun(particle.partOfSpeechLevel2, suffix)) return null
        return listOf(drawnNoun(noun, lookup, last.end - 1), Piece(suffix, suffix, "助詞", "格助詞", end = last.end, reader = Reader.RULES))
    }

    /** Keep そーだ as そうだ when だ ends a clause. A case particle such as を asks for a noun, but と can quote the clause. */
    private fun drawnAuxiliaryHead(text: String, pieces: List<Piece>, first: Int, start: Int): Piece? {
        val kana = text.substring(start, pieces[first].end).substringBefore('ー')
        if (kana.length !in 1..2) return null
        val firstMark = start + kana.length
        val end = afterLongMarks(text, firstMark)
        if (end == firstMark || !drawnAuxiliaryFollows(pieces, first + 1, end)) return null
        if (kana.any { it !in 'ぁ'..'ゖ' }) return null
        val vowels = LONG[romaji(kana).lastOrNull()] ?: return null
        val word = vowels.firstNotNullOfOrNull { vowel ->
            tokenizer.knownWord(kana + vowel)?.takeIf { it.partOfSpeechLevel1 in DRAWN_AUXILIARY_HEADS }
        } ?: return null
        val surface = text.substring(start, end)
        return Piece(surface, surface, word.partOfSpeechLevel1, word.partOfSpeechLevel2, word.surface, end = end, reader = Reader.RULES)
    }

    private fun drawnAuxiliaryFollows(pieces: List<Piece>, from: Int, end: Int): Boolean {
        val next = (from..pieces.lastIndex).firstOrNull { pieces[it].end > end } ?: return false
        val auxiliary = pieces[next]
        if (auxiliary.kind != "助動詞" || auxiliary.end - auxiliary.surface.length != end) return false
        val particle = pieces.getOrNull(next + 1)
        return !caseNeedsNoun(particle?.subkind, particle?.surface)
    }

    private fun caseNeedsNoun(subkind: String?, surface: String?) = subkind == "格助詞" && surface != "と"

    /** Count a run of long marks as one letter when looking for a word in the dictionary. */
    private fun drawnWordEnd(text: String, start: Int): Int {
        var end = start
        repeat(MAX_DRAWN_WORD) {
            if (end == text.length || !isSaid(text[end])) return end
            end = if (text[end] == 'ー') afterLongMarks(text, end) else end + 1
        }
        return end
    }

    private fun smallVowelLookup(kana: String, start: Int, last: Piece, draws: Set<Int>): String? {
        // If the last piece is only a small vowel, the normal draw-out rule already keeps the word before it.
        val plain = kana.filterIndexed { i, c ->
            i == 0 || start + i !in draws || KANA[kana[i - 1]]?.lastOrNull() != KANA[c]?.lastOrNull()
        }
        if (plain == kana || last.surface.all { it in "ぁぃぅぇぉ" }) return null
        return oldKana.today[plain] ?: plain.takeIf(tokenizer::isNoun)
    }

    private fun longMarkLookup(kana: String): String? {
        if (kana.count { it != 'ー' } < 2 || kana.startsWith('ー')) return null
        val spelling = buildString {
            for (c in kana) if (c != 'ー' || lastOrNull() != 'ー') append(c)
        }
        if (spelling in DRAWN_WORDS) return spelling
        val katakana = spelling.map { if (it in 'ぁ'..'ゖ') it + KATAKANA_TO_HIRAGANA else it }.joinToString("")
        return katakana.takeIf(tokenizer::isNoun)
    }

    private val DRAWN_AUXILIARY_HEADS = setOf("副詞", "感動詞")
    // IPADIC has no entry for these words, even in katakana.
    private val DRAWN_WORDS = setOf("めんそーれ", "とぅもろー")
    private const val MAX_DRAWN_WORD = 12

    /** [a] is one particle, and a small vowel draws it out. */
    private fun drawnOutParticle(a: List<Piece>, draws: Set<Int>) =
        a.singleOrNull()?.let { piece -> piece.kind == "助詞" && piece.surface.indices.any { piece.end - piece.surface.length + it in draws } } == true

    /** IPADIC can give a leading long mark to the next word, ーコーヒー, which needs its own lookup. */
    private fun splitLeadingLongMarks(line: String, text: String, pieces: List<Piece>): List<Piece> {
        if ('ー' !in text) return pieces
        return buildList {
            for (piece in pieces) {
                val marks = piece.surface.indexOfFirst { it != 'ー' }
                if (marks > 0) {
                    val surface = piece.surface.take(marks)
                    val end = piece.end - piece.surface.length + marks
                    add(Piece(surface, surface, "名詞", "一般", end = end))
                    val words = tokenizer.tokenize(text.substring(end, piece.end)).map { ipadicPiece(line, it, end) }
                    addAll(drawnOut(text, words))
                } else {
                    add(piece)
                }
            }
        }
    }

    private fun afterLongMarks(text: String, start: Int): Int {
        var end = start
        while (text.getOrNull(end) == 'ー') end++
        return end
    }

    private fun ipadicPieces(line: String, tokens: List<com.atilika.kuromoji.ipadic.Token>) = tokens.map { ipadicPiece(line, it, 0) }

    private fun ipadicPiece(line: String, token: com.atilika.kuromoji.ipadic.Token, offset: Int): Piece {
        // Words the dictionary doesn't know, e.g. English ones, have no reading: they read as written.
        val reading = token.reading?.takeIf { it != "*" }
        val bridge = token as? SmallKanaTokenizer.BridgedToken
        val ending = bridge?.ending?.let(::hiragana).orEmpty()
        val start = offset + token.position
        val end = start + token.surface.length
        return Piece(
            line.substring(start, end),
            reading?.let { hiragana(it) + ending } ?: token.surface,
            token.partOfSpeechLevel1,
            token.partOfSpeechLevel2,
            token.baseForm?.takeIf { it != "*" } ?: token.surface,
            token.pronunciation?.takeIf { it != "*" }?.let { drawnOutE(hiragana(it)) + ending },
            end,
            unread = reading == null,
            reader = if (token is SmallKanaTokenizer.JmdictToken || bridge?.jmdict == true) Reader.JMDICT else Reader.IPADIC,
            startsCopula = startsCopula(token.partOfSpeechLevel1, token.conjugationType, token.surface),
            conjugation = token.conjugationType.orEmpty()
        )
    }

    /**
     * Small vowels that draw out the word in kana before them, ありがと and ぉ, go with it, as one word read as that one, and so does
     * a small っ alone that cuts it short, かいしゃ and っ at the end of [text].
     */
    private fun drawnOut(text: String, pieces: List<Piece>) = pieces.fold(ArrayList<Piece>()) { out, piece ->
        val before = out.lastOrNull()
        val drawing = before != null && (
            (piece.end - piece.surface.length until piece.end).all { tokenizer.drawsOut(text, it) } ||
                SmallKanaTokenizer.cutsShort(text, piece.end - 1, piece.surface)
            )
        // IPADIC can make ー a word of its own, すご and ー and ぃ: the ー draws out the word before as the vowel does.
        val word = out.getOrNull(out.lastIndex - 1)?.takeIf { isKana(it.surface.last()) && before?.surface?.all { c -> c == 'ー' } == true }
        when {
            before == null || !drawing -> out += piece
            word != null -> {
                out.removeAt(out.lastIndex)
                out[out.lastIndex] = word.drawnOutBy(before).drawnOutBy(piece)
            }
            else -> {
                // The connective ends the verb: よ in まってよぉ is a particle, though IPADIC calls it よい's stem.
                val ending = before.surface == "よ" && out.getOrNull(out.lastIndex - 1)?.subkind == "接続助詞"
                val kept = if (ending) Piece("よ", "よ", "助詞", "終助詞", end = before.end, reader = Reader.RULES) else before
                out[out.lastIndex] = kept.drawnOutBy(piece)
            }
        }
        out
    }

    /**
     * [pieces] of the line, where it writes the kana after a kanji in katakana, 夜ニ紛レ or 届カナイ,
     * and the dictionary can't read them so: read as if they were in hiragana, 夜に紛れ and 届かない.
     * Only there: a word in katakana after a kanji, 夏アイス, is one the dictionary knows, and stays.
     */
    private fun okurigana(line: String, text: String, pieces: List<Piece>): List<Piece> {
        if (!katakanaAfterKanji.containsMatchIn(text)) return pieces
        val hiraganaText = katakanaAfterKanji.replaceEach(text) { it.value.take(1) + hiragana(it.value.drop(1)) }
        val theirs = ipadicPieces(line, hiraganaText)
        val out = mutableListOf<Piece>()
        var i = 0
        var j = 0
        while (i < pieces.size && j < theirs.size) {
            val a = mutableListOf(pieces[i++])
            val b = mutableListOf(theirs[j++])
            while (a.last().end != b.last().end) if (a.last().end < b.last().end) a += pieces[i++] else b += theirs[j++]
            // Theirs, once it can read the kana, replaces ours, which still can't.
            out += if (a.any(Piece::missedKana) && b.none(Piece::missedKana) && a.last().surface != "ナンダ") b else a
        }
        return out
    }

    /** A kanji and the katakana written right after it. */
    private val katakanaAfterKanji = phoneRegex("""[\p{sc=Han}々][\p{sc=Katakana}&&[^ー・]]+""")

    /**
     * Words in old kana the dictionary splits (云 and ふ, け and ふ) or reads as written (いふ, 云ふ read うん), read as the
     * words their modern spelling is: the pieces of a word, [Furigana.byRule] spelled today, are tokenized as the words
     * they are today, and those words, each as it's written in the line, replace them. A spelling counts only when
     * the dictionary knows all its words and no ひ, ふ or へ it changed starts one, so a modern line, with は and ひ and ふ
     * in it, comes out as it was.
     */
    private fun modernPieces(pieces: List<Piece>): List<Piece> {
        val line = pieces.joinToString("") { it.surface }
        val out = mutableListOf<Piece>()
        var at = 0
        var from = 0
        while (at < pieces.size) {
            val counts = minOf(OLD_WORD_PIECES, pieces.size - at) downTo 1
            val found = counts.firstNotNullOfOrNull { count -> modernPiece(pieces.subList(at, at + count), line, from)?.let { count to it } }
                ?: counts.firstNotNullOfOrNull { count -> kanaToday(pieces.subList(at, at + count), line, from)?.let { count to it } }
            val taken = found?.first ?: 1
            from += pieces.subList(at, at + taken).sumOf { it.surface.length }
            if (found == null) out += smallTsu(pieces[at], pieces.getOrNull(at + 1)) ?: pieces[at] else out += found.second
            at += taken
        }
        return out
    }

    /** The verb 待つ takes connective て as 待って today. */
    private fun smallTsu(verb: Piece, next: Piece?): Piece? {
        if (next?.surface != "て" || next.kind != "助詞" || next.subkind != "接続助詞") return null
        if (verb.kind != "動詞" || verb.base != verb.surface) return null
        if (!verb.surface.endsWith('つ') || verb.surface.none(::isHan)) return null
        if (!verb.kana.endsWith('つ') || !verb.said.endsWith('つ')) return null
        return Piece(
            verb.surface, verb.kana.dropLast(1) + 'っ', verb.kind, verb.subkind, verb.base, verb.said.dropLast(1) + 'っ',
            verb.end, reader = verb.reader, today = verb.surface.dropLast(1) + 'っ'
        )
    }

    /**
     * A [word] in old kana written in kana alone, at [at] in [line], that IPADIC splits into words, とり and あふ, あ and ひたい,
     * おも and ひで, read as the word it is today. Inside the word, ひ, ふ and ほ can be said い, う and お, as in
     * とりあう, おもいで and おおぜい. It counts when IPADIC reads the result as one word or JMdict lists it as common.
     * A longer modern word with those kana, as in おひる or くふう, protects them.
     */
    private fun kanaToday(word: List<Piece>, line: String, at: Int): List<Piece>? {
        val text = word.joinToString("") { it.surface }
        if (text in rareKanaWords) return null
        val changed = (1..text.lastIndex).filter { text[it] in KANA_SAID }
        if (word.size < 2 || changed.isEmpty() || !Furigana.inOldKana(text)) return null
        // A word starts with no particle: は and ひく in あとへはひく are no はいく.
        if (word[0].kind in GRAMMAR || grouped(word).size < 2) return null
        val changesHo = changed.any { text[it] == 'ほ' }
        // A shorter word inside an old ほ spelling can cross a split, as 徒歩 in とほい.
        val place = (at until at + text.length).takeIf { changesHo }
        if ((changesHo && text in oldKana.modern) || changed.any { writtenToday(line, at + it, place) }) return null
        val today = text.mapIndexed { i, c -> if (i in changed) KANA_SAID.getValue(c) else c }.joinToString("")
        val known = knownToday(text, today, changed, singleToken = changesHo)
            ?: listedKanaToday(text, today)
        return known?.takeUnless { changesHo && cutsOffModernWord(line, at + changed.last() + 1, at + text.length) }
    }

    /**
     * On a line by itself, even with marks around it, an old spelling can look like several modern words to IPADIC, such as まひ in めまひ.
     * Use the whole word only when a dictionary knows its modern spelling. Keep words already read another way,
     * and a known modern word with or without a particle, such as あるひは (ある日 and は).
     */
    private fun wholeOldKanaWord(line: String, read: List<Piece>): List<Piece>? {
        val text = line.trim { !it.isLetterOrDigit() }
        if (text in rareKanaWords || !Furigana.inOldKana(text)) return null
        val changed = (1..text.lastIndex).filter { text[it] in "ひふ" }
        if (changed.isEmpty() || text in oldKana.modern) return null
        if (text.last() in "はをがものにへとで" && text.dropLast(1) in oldKana.modern) return null
        if (read.any { piece ->
                piece.today != null || Furigana.modernKana(piece.surface, listOf(Furigana.saidAsSpelled(piece.surface, piece.said))) != null
            }) return null
        val today = text.mapIndexed { i, kana -> if (i in changed) KANA_SAID.getValue(kana) else kana }.joinToString("")
        val word = listedKanaToday(text, today) ?: knownToday(text, today, changed, singleToken = true) ?: return null
        if (text.length == line.length) return word
        // Keep the same punctuation and space pieces. A piece that includes letters must fit inside the word.
        val before = read.takeWhile { it.surface.none(Char::isLetterOrDigit) }
        val after = read.takeLastWhile { it.surface.none(Char::isLetterOrDigit) }
        if (before.sumOf { it.surface.length } + text.length + after.sumOf { it.surface.length } != line.length) return null
        return before + word + after
    }

    private fun listedKanaToday(text: String, today: String): List<Piece>? =
        oldKana.today[today]?.let { lookup -> listOf(Piece(text, today, "名詞", "一般", lookup, today, reader = Reader.JMDICT, today = today)) }

    /** An unchanged ending may start a word outside the old spelling, like いどう in とほいどう. */
    private fun cutsOffModernWord(line: String, from: Int, end: Int): Boolean {
        val known = oldKana
        return (from until end).any { start ->
            (end + 1..minOf(line.length, start + known.longestToday)).any { stop ->
                line.substring(start, stop) in known.today
            }
        }
    }

    /** How ひ, ふ and ほ are said inside a word in old kana. */
    private val KANA_SAID = mapOf('ひ' to 'い', 'ふ' to 'う', 'ほ' to 'お')

    /**
     * Whether the kana at [at] in [line] is in a word JMdict has as written, like かいひ around いひ.
     * With no [word], look for any such spelling. With [sameSpan], also check the word as a whole, like はいひん.
     * An old verb like いふ still reads as that verb when it stands alone.
     */
    private fun writtenToday(line: String, at: Int, word: IntRange? = null, sameSpan: Boolean = false, includeHo: Boolean = true): Boolean {
        val known = oldKana
        val longest = known.longest
        val modern = if (includeHo) known.modern else known.modernWithHiOrFu
        return (maxOf(0, at - longest + 1)..at).any { from ->
            (at + 1..minOf(line.length, from + longest)).any { to ->
                val spelling = line.substring(from, to)
                val outside = word == null || from < word.first || to > word.last + 1
                val whole = sameSpan && word != null && from == word.first && to == word.last + 1 && spelling !in oldVerbs
                (outside || whole) && spelling in modern
            }
        }
    }

    // Keep the old verbs 言ふ and 請ふ when they stand alone, despite their modern homophones.
    private val oldVerbs = setOf("いふ", "こふ")
    // JMdict's rare 千引き and archaic 浮費 count as whole words. ふひ across いふひと says nothing about いふ.
    private val rareKanaWords = setOf("ちひき", "ふひ")

    /**
     * The word IPADIC reads [today], the spelling today of [text] with its [changed] kana, as [text] writes it: each change
     * inside a word, or ending a verb in う, as the old verbs in ふ do, or a noun, as 割合ひ does. Never ending an adjective,
     * whose い was never ひ: ふるひ is 降る日, not 古い. And no name, which IPADIC makes of kana it can't read otherwise.
     */
    private fun knownToday(text: String, today: String, changed: List<Int>, singleToken: Boolean): List<Piece>? {
        val tokens = tokenizer.tokenize(today)
        // A word with ほ can cover a shorter modern fragment only when the full spelling is known.
        if (singleToken && tokens.size != 1) return null
        if (tokens.any { !it.isKnown || it.reading == "*" }) return null
        if (tokens.any { it.position in changed || it.partOfSpeechLevel2 == "固有名詞" }) return null
        val endings = changed.all { at ->
            val token = tokens.first { at < it.position + it.surface.length }
            val ends = at + 1 == token.position + token.surface.length
            !ends || token.partOfSpeechLevel1 in NOUNS || (token.partOfSpeechLevel1 == "動詞" && "ワ行" in token.conjugationType)
        }
        val spelling = Furigana.Today(today, text.indices.toList(), changed, emptyList(), changed.first())
        // A たり boundary must not make a rewritten candidate into a word, as in おとなふたり.
        val tariBoundary = tokens.drop(1).any { it.surface in setOf("たり", "だり") && it.partOfSpeechLevel1 == "助詞" && it.partOfSpeechLevel2 != "接続助詞" }
        return tokens.map { todayPiece(listOf(it), spelling, text) }.takeIf { endings && !tariBoundary && grouped(it).size == 1 }
    }

    /** What a noun made of an old verb is, as IPADIC names it: うたがひ is a noun, わりあひ an adverb. */
    private val NOUNS = setOf("名詞", "副詞")

    /** Held while [jmdict] or [oldKana] is read from its file, so two threads that ask at once read it once. */
    private val tables = Any()

    /** JMdict words for old-kana readings and tokenizer searches, and modern spellings that protect old-kana readings. */
    internal class OldKana(
        val today: Map<String, String>, val modern: Set<String>, small: Map<String, String> = emptyMap(),
        val adjectives: Map<String, List<String>> = emptyMap()
    ) {
        val modernWithHiOrFu = modern.filter { word -> (1..word.lastIndex).any { word[it] in "ひふ" } }.toSet()
        val longest = modern.map(String::length).max()
        val longestToday = today.keys.map(String::length).maxOrNull() ?: 0
        val search = small + today
        val longestSearch = (search.keys + adjectives.keys).map(String::length).maxOrNull() ?: 0
        val smallByPrefix = small.keys.filter { it.length >= 2 }.groupBy { (it[0].code shl 16) or it[1].code }
            .mapValues { (_, words) -> words.sortedByDescending { it.length } }
        val adjectivesByPrefix = adjectives.keys.filter { it.length >= 2 }.groupBy { (it[0].code shl 16) or it[1].code }
            .mapValues { (_, words) -> words.sortedByDescending { it.length } }
    }

    /**
     * [OldKana], from [OLD_KANA_WORDS]: made by `scripts/readingsaudit`, see CONTRIBUTING.md. Read once, as [oldKana],
     * when a line first needs it, whatever threads ask at once; null to read it again.
     */
    @Volatile
    internal var oldKanaRead: OldKana? = null

    internal val oldKana: OldKana
        get() = oldKanaRead ?: synchronized(tables) { oldKanaRead ?: readOldKana().also { oldKanaRead = it } }

    private fun readOldKana(): OldKana = checkNotNull(Readings::class.java.getResourceAsStream(OLD_KANA_WORDS)).bufferedReader().useLines { lines ->
        val (adjectives, other) = lines.filterNot { it.startsWith('#') }.partition { it.startsWith('~') }
        val (small, rest) = other.partition { it.startsWith('+') }
        val (today, modern) = rest.partition { '\t' in it }
        OldKana(today.associate { it.substringBefore('\t') to it.substringAfter('\t') }, modern.toSet(),
            small.associate { it.substringAfter('+').substringBefore('\t') to it.substringAfter('\t') },
            adjectives.associate { it.substringAfter('~').substringBefore('\t') to it.split('\t').drop(1) })
    }

    private const val OLD_KANA_WORDS = "/com/astrovm/crosstune/old-kana.txt"

    /** The pieces of a [word] in old kana, at [at] in [line], as the words it is today, when the dictionary knows them. */
    private fun modernPiece(word: List<Piece>, line: String, at: Int): List<Piece>? {
        val today = ruledToday(word) ?: return null
        val tokens = tokenizer.tokenize(today.text)
        // A word starting with a ひ, ふ or へ that was changed is a modern word: 一人ひとり is not 一人いとり.
        if (tokens.any { !it.isKnown || it.reading == "*" || it.position in today.plain }) return null
        if (crossesAWord(word, today.contracted)) return null
        // And so is a word JMdict writes so today that holds the change and more: かいひ, いふう and てふだ are no かいい, いうう or ちょうだ.
        val text = word.joinToString("") { it.surface }
        val ends = tokens.map { it.position + it.surface.length }.map { if (it == today.text.length) text.length else today.origins[it] }
        val changed = today.plain.map(today.origins::get) + today.contracted.map { it + 1 }
        if (changed.any { change -> tokens.indices.any { i ->
            val start = today.origins[tokens[i].position]
            start <= change && change < ends[i] && writtenToday(line, at + change, at + start until at + ends[i], sameSpan = true)
        } }) return null
        // A contracted pair stays whole: けふ is not き and ょう, and てふてふ is not ちょうちょ and う, but ちょうちょう.
        val words = tokens.fold(mutableListOf<MutableList<com.atilika.kuromoji.ipadic.Token>>()) { words, token ->
            if (token.position > 0 && today.origins[token.position] == today.origins[token.position - 1]) words.last() += token else words += mutableListOf(token)
            words
        }
        return words.map { group -> todayPiece(group, today, text) }
    }

    /** A pair cannot cut into a longer word as in 来てふたり, unless the piece is the middle of two pairs, ふけ in けふけふ. */
    private fun crossesAWord(word: List<Piece>, contracted: List<Int>): Boolean {
        val starts = word.runningFold(0) { at, piece -> at + piece.surface.length }
        return contracted.any { pair ->
            val width = word.getOrNull(starts.indexOf(pair + 1))?.surface?.length ?: 0
            width > 1 && (width != 2 || pair + 2 !in contracted)
        }
    }

    /** The spelling by rule of a [word] in old kana, when the dictionary doesn't already read it so and the change starts in its first piece. */
    private fun ruledToday(word: List<Piece>): Furigana.Today? {
        val text = word.joinToString("") { it.surface }
        val first = word[0]
        val kana = word.all { piece -> piece.surface.all { isHan(it) || isKana(it) } && piece.kind != "記号" }
        // One piece the dictionary already reads as old kana, 思ふ as おもう, is left as it is.
        val read = word.size == 1 && first.kana != text && spelledToday(text, first.kana, first.said) != null
        if (!kana || read) return null
        val today = Furigana.byRule(text) ?: return null
        // The change is in the first piece, or just after it, as ゐ is after ま in まゐる: but not after a particle, in 待つてゐた.
        val late = today.first > first.surface.length || (today.first == first.surface.length && first.kind in GRAMMAR)
        return today.takeUnless { late }
    }

    private val GRAMMAR = setOf("助詞", "助動詞")

    /** The piece for a [group] of tokens of the spelling [today] of [text], as it's written in the line. */
    private fun todayPiece(group: List<com.atilika.kuromoji.ipadic.Token>, today: Furigana.Today, text: String): Piece {
        val head = group.first()
        val from = today.origins[head.position]
        val to = group.last().let { it.position + it.surface.length }.let { if (it == today.text.length) text.length else today.origins[it] }
        return Piece(
            text.substring(from, to), group.joinToString("") { hiragana(it.reading) }, head.partOfSpeechLevel1, head.partOfSpeechLevel2,
            head.surface, longVowels(hiragana(group.joinToString("") { it.pronunciation })),
            today = group.joinToString("") { it.surface }
        )
    }

    /** The most pieces a word in old kana is split into: 思 ひ 出, 植 ゑ る, て ふ て ふ. */
    private const val OLD_WORD_PIECES = 5

    /** [line] as UniDic splits it. */
    private fun uniDicPieces(uniDic: com.atilika.kuromoji.unidic.Tokenizer, line: String, text: String) = uniDic.tokenize(text).map { token ->
        val surface = line.substring(token.position, token.position + token.surface.length)
        // UniDic reads Latin letters too, "eh" as え and エイチ, which stay as written.
        val said = token.pronunciation.takeIf { it != "*" && surface.any { isHan(it) || isKana(it) } }
        Piece(
            surface,
            if (said != null && surface.any(::isHan)) spelled(said, token.lemmaReadingForm) else hiragana(surface),
            token.partOfSpeechLevel1,
            // A verb that can follow another, 続ける in 見続ける, as IPADIC names it, so it's one word with it.
            if (token.partOfSpeechLevel2 == "非自立可能" && token.partOfSpeechLevel1 == "動詞") "非自立" else token.partOfSpeechLevel2,
            token.writtenBaseForm.takeIf { it != "*" } ?: surface,
            said?.let(::hiragana),
            token.position + token.surface.length,
            unread = said == null,
            reader = Reader.UNIDIC,
            startsCopula = startsCopula(token.partOfSpeechLevel1, token.conjugationType, token.surface),
            baseKana = token.lemmaReadingForm.takeIf { it != "*" && said != null }?.let(::hiragana)
        )
    }

    /** The head of だ, だった or だろう, or a form of です. Not voiced past だ, or the copula's な, で or じゃ. */
    fun startsCopula(kind: String, conjugation: String, surface: String) = kind == "助動詞" && when (conjugation) {
        "特殊・ダ", "助動詞-ダ" -> surface.first() in "だダ"
        "特殊・デス", "助動詞-デス" -> true
        else -> false
    }

    /**
     * The kana a word UniDic gives as it's [said], ちょーじょー, is spelled with, ちょうじょう: each
     * long vowel as the word's dictionary form, [listed], spells it there, or else as it most often
     * is, こう more than こお; and づ and ぢ, said as ず and じ, where it spells them so.
     */
    private fun spelled(said: String, listed: String): String {
        val spelling = hiragana(listed)
        val out = StringBuilder()
        hiragana(said).forEachIndexed { at, kana ->
            val there = spelling.getOrElse(at) { ' ' }
            out.append(
                when {
                    kana == 'ー' && out.isNotEmpty() -> LONG[romaji(out.last().toString()).lastOrNull()]?.let { if (there in it) there else it[0] } ?: kana
                    (kana == 'ず' && there == 'づ') || (kana == 'じ' && there == 'ぢ') -> there
                    else -> kana
                }
            )
        }
        return out.toString()
    }

    /** The kana a long vowel is spelled with after each vowel, the likelier first. */
    private val LONG = mapOf('a' to "あ", 'i' to "い", 'u' to "う", 'e' to "いえ", 'o' to "うお")

    /**
     * The line as IPADIC splits it, with UniDic's words where it knows better: kanji IPADIC has no
     * reading for, 溢 or 踠; a word IPADIC breaks up, 微笑み into 微 and 笑み; and a word IPADIC
     * takes for a prefix or a suffix to nothing, 君 read くん after a space. Elsewhere IPADIC reads
     * lyrics better: 私 わたし, where UniDic has わたくし, and 不器用 as a word of its own.
     */
    private fun mixed(ours: List<Piece>, theirs: List<Piece>): List<Piece> {
        val out = mutableListOf<Piece>()
        var i = 0
        var j = 0
        while (i < ours.size && j < theirs.size) {
            val before = ours.getOrNull(i - 1)
            // The pieces of each up to the next place both split the line.
            val a = mutableListOf(ours[i++])
            val b = mutableListOf(theirs[j++])
            while (a.last().end != b.last().end) if (a.last().end < b.last().end) a += ours[i++] else b += theirs[j++]
            val whole = keptWhole(a, b) && !verbInNoun(a, b, ours.getOrNull(i))
            val better = a.any { it.unknown } || whole || (a.size == 1 && b.size == 1 && (a[0].strayAffix(before) || nounNotAffix(a[0], b[0], before)))
            out += if (better && b.none { it.unknown }) b else a
        }
        return out
    }

    /**
     * Whether a kanji IPADIC takes for a suffix to the noun before it, [ours], is the plain noun UniDic
     * reads, [theirs]: 心 after ざわめき is こころ, not しん. Not after a number, where it counts, 三人; and
     * not when it's said with a voice, as the second half of a word, ガラス玉 がらすだま or 一番星 いちばんぼし,
     * unless the word before is one it can't be part of, as いつか in いつか日.
     */
    private fun nounNotAffix(ours: Piece, theirs: Piece, before: Piece?): Boolean {
        val plainNoun = theirs.kind == "名詞" && theirs.subkind == "普通名詞"
        val oneKanjiSuffix = ours.subkind == "接尾" && ours.surface.singleOrNull()?.let(::isHan) == true
        if (!plainNoun || !oneKanjiSuffix) return false
        if (before == null || before.subkind in NUMBERS) return false
        return ours.kana.first() !in VOICED || (before.subkind in NOT_PLAIN_NOUNS && before.surface.all(::isSaid))
    }

    /** Kana said with a voice, as the second half of a word starts: だま, ぼし, び. */
    private const val VOICED = "がぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽ"

    /** Words in kana a noun after can't be the second half of: いつか, a pronoun, and the names IPADIC makes up, いつの. */
    private val NOT_PLAIN_NOUNS = setOf("副詞可能", "代名詞", "固有名詞")

    /**
     * Whether UniDic's noun [b] takes in a particle and a verb IPADIC reads in [a], with the verb's ending after, [next]:
     * 頭がいてえ is 頭 が いてえ, my head hurts, not 頭がい, the skull, as IPADIC's い goes on with て, and 頭がいたい goes
     * on with たい. A noun made of words alone stays whole, 雨宿り あまやどり, whatever follows. [b] is one word here,
     * as [keptWhole] has said so first.
     */
    private fun verbInNoun(a: List<Piece>, b: List<Piece>, next: Piece?): Boolean {
        val afterVerb = next != null && when (next.kind) {
            "助詞" -> next.subkind == "接続助詞" && next.surface in setOf("て", "で")
            "助動詞" -> next.base in setOf("たい", "ます", "た")
            else -> false
        }
        return afterVerb && a.last().kind == "動詞" && a.any { it.kind == "助詞" } && b.single().kind == "名詞"
    }

    /** Whether UniDic keeps whole, as the word [b], what IPADIC breaks up, [a]: kanji, 逢ひ in 逢 and ひ, or old kana, けふ in け and ふ. */
    private fun keptWhole(a: List<Piece>, b: List<Piece>): Boolean {
        val whole = b.singleOrNull() ?: return false
        // UniDic can call 1日 the first of a month after any の, even in 休みの1日. Let days see the counter.
        if (whole.surface in ONE_DAY) return false
        // 千夜 is a thousand nights, せんや, whatever name UniDic has for it.
        if (a.size == 2 && a[0].subkind in NUMBERS && a[1].surface == "夜") return false
        return a.size > 1 && (whole.surface.any(::isHan) || Furigana.modernKana(whole.surface, listOfNotNull(whole.spoken)) != null)
    }

    /**
     * A reading the lyrics give in brackets after the kanji it's for, as in 歌（うた） or
     * 悲（かな）しい: it's how they're sung, so it's theirs, and the line is read without it. It may
     * come after the mark that closes them, 《殺意》（しょうどう）, and be for all a pair of marks hold,
     * kana too, 《不本意な現状》（いま）: the closing mark goes with the brackets, so it's kept where it is.
     */
    private val givenReading = phoneRegex(
        """(?<![\p{sc=Han}々])([\p{sc=Han}々]++)([》」』〉】]?[（(]([\p{sc=Hiragana}\p{sc=Katakana}ー]+)[）)])""" +
            """|(?<=[《「『〈【])([^《》「」『』〈〉【】（）()\s]*\p{sc=Han}[^《》「」『』〈〉【】（）()\s]*)([》」』〉】][（(]([\p{sc=Hiragana}\p{sc=Katakana}ー]+)[）)])"""
    )

    /** What a reading is given for, its brackets and its kana, from either way it's written. */
    private fun MatchResult.given(group: Int) = (groups[group] ?: groups[group + 3])?.value.orEmpty()

    /** A reading the lyrics give: from [start] to [end] in the line without them, the kanji read [kana]; [brackets] as written. */
    private class Given(val start: Int, val end: Int, val kana: String, val brackets: String)

    private fun givenReadings(line: String): List<Given> {
        if ('（' !in line && '(' !in line) return emptyList()
        // Match the kana a dictionary knows, but cut the original brackets and put those same brackets back.
        val joined = joinedMarks(line)
        fun offset(at: Int) = joined?.offset(at) ?: at
        var cut = 0
        return givenReading.matchesIn(longMarks(if (joined == null) line else joined.text)).map { match ->
            val start = offset(match.range.first)
            val end = offset(match.range.first + match.given(1).length)
            val brackets = line.substring(end, offset(match.range.last + 1))
            Given(start - cut, end - cut, hiragana(match.given(3)), brackets).also { cut += brackets.length }
        }.toList()
    }

    private fun withoutGiven(line: String, given: List<Given>) = if (given.isEmpty()) line else buildString {
        var start = 0
        for (reading in given) {
            val end = start + reading.end - length
            append(line, start, end)
            start = end + reading.brackets.length
        }
        append(line, start, line.length)
    }

    /**
     * [pieces] of the line without its given readings, with those kanji read as [given]: with the
     * kana written after them, 悲しい as かな and しい, or apart from more kanji after them.
     */
    private fun readAsGiven(pieces: List<Piece>, given: List<Given>): List<Piece> {
        if (given.isEmpty()) return pieces
        val left = ArrayDeque(pieces)
        val out = mutableListOf<Piece>()
        var at = 0
        while (left.isNotEmpty()) {
            val reading = given.firstOrNull { it.start == at }
            if (reading == null) {
                out += left.removeFirst().also { at += it.surface.length }
                continue
            }
            val first = left.first()
            var surface = ""
            var kana = ""
            // The pieces the reading is given for: one at least, as it's for a kanji at least.
            do left.removeFirst().let { surface += it.surface; kana += it.kana } while (at + surface.length < reading.end)
            val after = surface.drop(reading.end - at)
            if (after.any(::isHan)) {
                out += Piece(surface.take(reading.end - at), reading.kana, first.kind, first.subkind, reader = Reader.LYRICS)
                // The rest as the dictionary read the word, ごえ of 歌声, when it read the kanji so too; and
                // as the lyrics read it, when they give a reading for it too, 声（こえ）.
                val rest = if (kana.startsWith(reading.kana)) listOf(first) else together(pieces(after))
                left.addFirst(Piece(after, if (kana.startsWith(reading.kana)) kana.drop(reading.kana.length) else rest.joinToString("") { it.kana }, first.kind, first.subkind, reader = rest.first().reader))
                at = reading.end
            } else if (first.reader == Reader.RULES && first.kind == "形容詞" && after in DRAWN_E) {
                // A shifted adjective can span a reading the lyrics give. In 強（つえ）ぇ only 強 is there to tap before
                // the brackets. Keep the vowel after them separate, with the sound of the adjective in romaji.
                out += Piece(surface.take(reading.end - at), reading.kana, first.kind, first.subkind, first.base, reader = Reader.LYRICS)
                out += Piece(after, after, "フィラー", "*", reader = Reader.LYRICS)
                at += surface.length
            } else {
                out += Piece(surface, reading.kana + hiragana(after), first.kind, first.subkind, first.base, reader = Reader.LYRICS)
                at += surface.length
            }
        }
        return out
    }

    /** [parts] of the line without its given readings, with their brackets back where they're written. */
    private fun withGiven(parts: List<Ruby>, given: List<Given>): List<Ruby> {
        if (given.isEmpty()) return parts
        val out = mutableListOf<Ruby>()
        var at = 0
        for (part in parts) {
            var rest = part
            for (reading in given.filter { it.end > at && it.end <= at + part.text.length }) {
                val cut = reading.end - at - (part.text.length - rest.text.length)
                out += Ruby(rest.text.take(cut), rest.reading)
                out += Ruby(reading.brackets)
                rest = Ruby(rest.text.drop(cut))
            }
            if (rest.text.isNotEmpty()) out += rest
            at += part.text.length
        }
        return out
    }

    /**
     * Whether the digit at [at] is one alone before a counter, a kanji or the つ of 1つ, rather than part of a number, 100人,
     * or the last digit of one with a point, 1.5分.
     */
    private fun counts(line: String, at: Int) =
        line.getOrNull(at - 1)?.isDigit() != true && !afterPoint(line, at) && (line.getOrNull(at + 1) == 'つ' || isKanjiAt(line, at + 1))

    /** Whether the digit at [at] comes after a point between digits, the 5 of 1.5 or 1．5. */
    private fun afterPoint(line: String, at: Int) = line.getOrNull(at - 1)?.let { it in POINTS } == true && line.getOrNull(at - 2)?.isDigit() == true

    /** A decimal point, half or full width. */
    private const val POINTS = ".．"
    private const val COMMAS = ",，"

    /**
     * The digit at [at] as written half width, when it's a full-width one in a number of more than one digit, or after a
     * point between digits: ２１人 reads as 21人 does, and ２．２人 as ２．2人. Each full-width digit is a word of its own to
     * the dictionaries, so ２１人 would be に and １人, ひとり, and ２．２人 に． and ふたり.
     */
    private fun halfWidthInNumber(line: String, at: Int, grouped: Boolean): Char? = when {
        grouped && line[at] == '，' -> ','
        line[at] !in FULL_WIDTH_DIGITS -> null
        grouped || line.getOrNull(at - 1)?.isDigit() == true || line.getOrNull(at + 1)?.isDigit() == true || afterPoint(line, at) -> '0' + (line[at] - '０')
        else -> null
    }

    /**
     * Where [line] has a number with its digits grouped by threes, 1,234 or １，２３４, as prices and counts are written:
     * its commas are part of it, not marks between two numbers. Not 1,2 or 12,34, and not a list, 1，2，3.
     * The ideographic comma, 、, is a pause, never a group's mark, so １、２３４ is a count, one, then 234.
     */
    private fun groupedNumbers(line: String): List<IntRange> = line.indices
        .filter { line[it] in PLAIN_DIGITS && !inDigits(line, it - 1) }
        .map { start -> start until ((start until line.length).firstOrNull { !inDigits(line, it) } ?: line.length) }
        .filter { number ->
            val groups = line.substring(number).split(',', '，')
            // Never with a 0 first: 0,001 is no number grouped by threes.
            groups.size > 1 && groups.first().length <= 3 && groups.first().first() !in "0０" && groups.drop(1).all { it.length == 3 }
        }

    /** Whether the letter at [at] is a digit, or a comma between two, one that may group them. */
    private fun inDigits(line: String, at: Int): Boolean {
        val c = line.getOrNull(at) ?: return false
        return c in PLAIN_DIGITS || c in COMMAS && betweenDigits(line, at)
    }

    private fun betweenDigits(line: String, at: Int) = line.getOrNull(at - 1)?.let { it in PLAIN_DIGITS } == true &&
        line.getOrNull(at + 1)?.let { it in PLAIN_DIGITS } == true

    /** Digits as numbers are written, half and full width: not another script's, as Arabic or Devanagari ones. */
    private const val DIGITS = "0123456789"
    private const val FULL_WIDTH_DIGITS = "０１２３４５６７８９"
    private const val PLAIN_DIGITS = DIGITS + FULL_WIDTH_DIGITS

    /**
     * The pieces of each number grouped by threes as one, read as [text] writes it: the dictionaries take 1,234 for
     * 1, a comma and 234, so 1,234円 was a word 234円. A piece that starts at a place [joining], in a number after its
     * first letter, goes with the piece before.
     */
    private fun groupedNumbersJoined(pieces: List<Piece>, text: String, joining: Set<Int>): List<Piece> {
        if (joining.isEmpty()) return pieces
        val out = mutableListOf<Piece>()
        for (piece in pieces) {
            val start = piece.end - piece.surface.length
            if (start in joining) {
                val number = out.removeAt(out.lastIndex)
                val from = number.end - number.surface.length
                out += Piece(number.surface + piece.surface, text.substring(from, piece.end), number.kind, number.subkind, end = piece.end, reader = number.reader)
            } else out += piece
        }
        return out
    }

    /** Digits, also as written full width, and the kanji counting with them. */
    private val KANJI_DIGITS = ("1一2二3三4四5五6六7七8八9九" + "１一２二３三４四５五６六７七８八９九").chunked(2).associate { it[0] to it[1] }

    /** Old forms of kanji, each before its new one, as lyrics keep them for their feel. */
    internal val NEW_FORMS = ("燈灯戀恋櫻桜聲声體体國国學学氣気會会來来晝昼黑黒發発傳伝實実廣広獨独歸帰圓円驛駅舊旧" +
        "樂楽萬万與与爭争戰戦繪絵戲戯聽聴譯訳變変邊辺鐵鉄靜静顏顔惠恵濱浜擧挙寫写對対數数斷断曉暁歡歓歲歳殘残滿満" +
        "燒焼爲為畫画當当盡尽眞真禮礼經経綠緑總総續続處処號号螢蛍觀観讀読豐豊賣売輕軽辭辞醉酔黃黄齒歯淚涙")
        .chunked(2).associate { it[0] to it[1] }

    /** [text] with the old forms of its kanji as the new ones, 恋 for 戀, as the dictionaries read a line. */
    private fun inNewForms(text: String) = text.map { NEW_FORMS[it] ?: it }.joinToString("")

    /**
     * [line] of a Japanese song as Japan writes it, when a Chinese site wrote it China's way: kanji
     * Japan doesn't use, as 间 or 仆, as Japan's own, 間 and 僕, which have readings, and the comma
     * Chinese ends a line with, "，", left off.
     */
    fun asJapanWrites(line: String): String = inJapansKanji(line).let { if (it.trimEnd().endsWith('，')) it.trimEnd().dropLast(1).trimEnd() else it }

    /** [text] with China's kanji as Japan's, one for one, so its timings stay where they were. */
    fun inJapansKanji(text: String): String = if (text.none { it in JAPANS_KANJI }) text else text.map { JAPANS_KANJI[it] ?: it }.joinToString("")

    /**
     * Kanji as China writes them, each before Japan's own. Each of China's is one Japan doesn't
     * write, but for 仆 and 梦, which Japan only has for an old word and an old form, and Chinese
     * sites write for 僕 and 夢.
     */
    internal val JAPANS_KANJI = ("仆僕终終间間爱愛话話时時门門见見记記忆憶让譲这這远遠还還过過进進连連达達运運边辺对対发発东東车車" +
        "长長开開关関问問闻聞闪閃风風飞飛马馬鸟鳥鱼魚龙竜头頭颜顔题題认認讲講识識语語读読谁誰谢謝词詞试試诗詩请請调調" +
        "谈談论論设設许許证証评評访訪计計议議译訳诉訴课課实実汉漢满満线線红紅纸紙经経结結给給继継续続练練组組细細约約" +
        "级級纯純织織统統绘絵罗羅编編刚剛别別则則剑剣创創动動劳労势勢华華单単卖売压圧县県变変响響团団围囲园園图図场場" +
        "块塊坚堅处処备備复復夺奪奋奮孙孫宁寧宫宮寻尋导導岛島带帯庆慶应応废廃张張弹弾归帰彻徹怀懐态態恶悪恼悩惊驚惯慣" +
        "戏戯战戦扑撲执執扩拡扫掃扬揚护護报報拥擁择択挥揮损損换換摇揺摄摂敌敵显顕晓暁暂暫术術杀殺杂雑权権杨楊极極构構" +
        "树樹样様桥橋检検欢歓毕畢泽沢洁潔测測济済浓濃润潤渐漸渔漁灭滅灵霊灾災炼錬烦煩烧焼热熱爷爺牵牽猎猟环環现現电電" +
        "畅暢疗療盘盤码碼础礎确確离離种種积積稳穏穷窮竞競笔筆笼籠简簡紧緊纪紀纷紛绍紹络絡绩績绪緒维維绵綿缓緩缠纏缩縮" +
        "罚罰职職聪聡肠腸肤膚胜勝脑脳腾騰舰艦艺芸节節荣栄药薬获獲营営萤蛍蓝藍虑慮虽雖补補观観规規视視览覧觉覚讨討训訓" +
        "诚誠诞誕该該详詳误誤诸諸谊誼谜謎谦謙谱譜贝貝负負贡貢财財责責败敗货貨质質贫貧购購贯貫贵貴贸貿费費贺賀资資赏賞" +
        "赞賛赠贈跃躍轨軌轮輪软軟转転轻軽载載较較辈輩辉輝输輸迁遷违違迟遅适適选選遗遺邮郵邻隣释釈针針钟鐘钢鋼钱銭铁鉄" +
        "铃鈴银銀锁鎖错錯锦錦键鍵镜鏡闭閉队隊阳陽阴陰阵陣阶階际際陆陸险険隐隠难難雾霧韩韓项項顺順须須顽頑预預领領频頻" +
        "梦夢顷頃额額饥飢饭飯饮飲饱飽馆館驱駆验験骑騎骚騒鲜鮮鸣鳴齐斉齿歯龄齢龟亀为為乐楽买買亚亜产産亲親亿億仓倉仪儀优優传伝" +
        "伤傷伦倫伪偽侦偵侧側俭倹债債倾傾偿償兰蘭兴興养養兽獣军軍农農冻凍净浄减減凤鳳剂剤剧劇劝勧务務协協厅庁厌厭叹嘆" +
        "员員圆円圣聖坟墳坠墜垒塁壳殻奖奨妇婦婴嬰宠寵审審宪憲尔爾尘塵层層岭嶺币幣师師帐帳库庫庙廟异異强強总総恳懇惩懲" +
        "愤憤扰擾抚撫拟擬挚摯斋斎标標栋棟栏欄毁毀沟溝滥濫滨浜灿燦烛燭牺犠狮獅狱獄盐塩监監矫矯矿鉱类類绳縄缔締缚縛聋聾" +
        "肃粛肾腎艰艱艳艶苍蒼苏蘇茧繭莲蓮虏虜蚁蟻袭襲谓謂说説绿緑绝絶缘縁历歴宽寛岁歳录録赖頼闲閑阅閲鸡鶏众衆击撃" +
        "伞傘乡郷书書习習丽麗举挙义義仅僅侣侶储儲冈岡卫衛叠畳吓嚇吴呉哑唖唤喚喷噴宾賓帅帥忧憂悬懸户戸斩斬昙曇晕暈" +
        "枪槍栈桟汤湯浊濁涡渦涩渋溃潰滤濾滩灘烂爛疯瘋皱皺瞒瞞硕碩祸禍秃禿窝窩竖竪纠糾纤繊纬緯纱紗纲綱纳納纵縦纹紋" +
        "纺紡纽紐绅紳绊絆绞絞绢絹绣繍绮綺综綜绽綻缀綴缝縫罢罷耸聳肿腫胀脹胁脅胧朧脓膿荡蕩莺鶯萧蕭萨薩蔷薔蕴蘊蚀蝕蜗蝸" +
        "蝇蝿衔銜衬襯觅覓订訂讯訊讳諱讶訝讽諷诀訣诈詐诊診询詢诫誡诱誘诵誦诺諾谅諒谋謀谐諧谣謡谨謹贞貞贤賢贩販贪貪贱賤" +
        "贴貼贼賊赋賦赌賭赐賜赔賠赵趙趋趨轩軒轰轟辅輔辆輌辖轄辽遼迈邁逊遜递逓酱醤酿醸鉴鑑钓釣钝鈍钦欽铅鉛铜銅铭銘铺舗" +
        "锅鍋锋鋒锐鋭锻鍛镇鎮闷悶阀閥阁閣阔闊陈陳雏雛页頁顶頂顾顧顿頓颁頒颇頗颠顛颤顫飘飄饰飾饲飼饶饒饼餅驰馳驳駁" +
        "驻駐驾駕骂罵骏駿骗騙骤驟鲁魯鲸鯨鳞鱗鸥鴎鸭鴨鹅鵝鹤鶴鹰鷹")
        .chunked(2).associate { it[0] to it[1] }

    /**
     * The dictionary draws out おう as おー, but not えい, as in せんせい, said せんせー. The old ゑい too, which a reading put
     * right keeps as written.
     */
    private fun drawnOutE(kana: String) = kana.replace("ゑい", "ゑー").replace(DRAWN_OUT_E, "$1ー")

    /**
     * A word as the dictionary splits a line, with how it reads and what part of speech it is, and
     * how it's [spoken], when that's known: 先生, read せんせい, is said せんせー.
     */
    private class Piece(
        val surface: String,
        val kana: String,
        val kind: String,
        val subkind: String,
        val base: String = surface,
        val spoken: String? = null,
        /** Where it ends in the line: the dictionaries' pieces are mixed by it, and a word in old kana read as its spelling today has none, as nothing reads it after. */
        val end: Int = 0,
        /** Whether the dictionary has no reading for it. */
        private val unread: Boolean = false,
        /** What read it. */
        val reader: Reader = Reader.IPADIC,
        /** How it is spelled today, when it is in old kana and [Furigana.byRule] says it. */
        val today: String? = null,
        val startsCopula: Boolean = false,
        /** How the dictionary conjugates it, 五段・カ行イ音便, to find how its [base] reads. */
        val conjugation: String = "",
        /** How its [base] reads, in hiragana, where the dictionary says, as UniDic does. */
        val baseKana: String? = null
    ) {
        /** Kanji the dictionary can't read. */
        val unknown get() = unread && surface.any(::isHan)

        /** Katakana the dictionary can't read, as it can't the kana after a kanji written so, ニ or カナイ. */
        val unreadKatakana get() = unread && surface.any { it in 'ァ'..'ヺ' }

        /** Kanji, or the katakana after them, that this dictionary could not read. */
        fun missedKana() = unknown || unreadKatakana

        /** A prefix or suffix of kanji with no word to be one of: a suffix fixes to a noun before it, [before]. */
        fun strayAffix(before: Piece?) = surface.any(::isHan) && (kind == "接頭詞" || (subkind == "接尾" && !(before?.isNoun ?: false)))

        /** A noun, a number in digits too, not a mark IPADIC calls one, ! or (. */
        val isNoun get() = kind == "名詞" && surface.any(Char::isLetterOrDigit)

        /** It read [kana] by Crosstune's own rules, as a word of [kind] and [subkind] when that changes too. */
        fun read(kana: String, kind: String = this.kind, subkind: String = this.subkind) =
            Piece(surface, kana, kind, subkind, base, null, end, reader = Reader.RULES, today = today, startsCopula = startsCopula)

        /**
         * It, drawn out by the small vowels of [small], said as long as they make it. Where its last kana and a small
         * vowel would read as a sound of their own, とぅ as tu, the vowel is read full size: ありがとぅ is arigatou.
         */
        fun drawnOutBy(small: Piece): Piece {
            val drawn = if ("${kana.last()}${small.kana.first()}" in YOUON) small.kana.map { it + 1 }.joinToString("") else small.kana
            return Piece(surface + small.surface, kana + drawn, kind, subkind, base, spoken?.plus(drawn), small.end, unread, reader, today, startsCopula)
        }

        /** Keep the dictionary's pronunciation and lookup, but the original letters for word taps. */
        fun writtenAs(written: String) = Piece(
            written, kana, kind, subkind, base, spoken, end, unread, reader, today, startsCopula, conjugation, baseKana
        )

        /** It read [kana], and said [said]. */
        fun reading(kana: String, said: String) =
            Piece(surface, kana, kind, subkind, base, said, end, reader = reader, today = today, startsCopula = startsCopula)

        /** How it's said, for romaji, so it's sung right: sensee, not sensei; the particles は and へ are wa and e. */
        val said get() = if (kind == "助詞") particle ?: kana else spoken ?: kana

        /** How it's typed, for romaji as a keyboard spells it: sensei; the particles still wa and e, as romaji writes them. */
        val typed get() = if (kind == "助詞") particle ?: kana else kana

        private val particle get() = when (surface) { "は" -> "わ"; "へ" -> "え"; else -> null }
    }

    /** Each kana of the え row, what the shifted adjective said before it: すげえ from すごい, こええ from こわい, はええ from はやい, つええ from つよい. */
    private val shiftedE = mapOf(
        'え' to "わやよ", 'け' to "かこ", 'げ' to "がご", 'せ' to "さそ", 'ぜ' to "ざぞ", 'て' to "たと", 'で' to "だど",
        'ね' to "なの", 'へ' to "はほ", 'べ' to "ばぼ", 'ぺ' to "ぱぽ", 'め' to "まも", 'れ' to "らろ"
    )
    /** Particles a noun takes: before them a shifted word is the noun, あめえは. */
    private val CASE_PARTICLES = setOf("を", "が", "は", "に", "も", "へ", "で")

    /** What ends a phrase after an adjective, as a sentence-final particle does: やべえって, それやべえだろ. */
    private val PREDICATE_ENDINGS = setOf("と", "って", "っす", "だろ", "だろう", "でしょ", "でしょう", "じゃん")

    private val shiftedI = mapOf('き' to 'く', 'ぎ' to 'ぐ', 'し' to 'す', 'じ' to 'ず', 'ち' to 'つ', 'に' to 'ぬ',
        'ひ' to 'ふ', 'び' to 'ぶ', 'ぴ' to 'ぷ', 'み' to 'む', 'り' to 'る')

    private fun shiftedRoots(surface: String): List<String> {
        val stem = surface.dropLast(1)
        val before = stem.lastOrNull() ?: return emptyList()
        return when (surface.last()) {
            // かわええ says かわいい's いい as ええ, as Kansai does, before the え said for わ, や or よ: not かわよい.
            // かっけえ shifts かっこいい's こ and says its いい as え.
            'え', 'ー' -> listOfNotNull(saidEe(surface)) + shiftedE[before]?.let { row -> row.map { stem.dropLast(1) + it + "い" } + (stem.dropLast(1) + row.last() + "いい") }.orEmpty() +
                if (isHan(before)) listOf(stem + "い") else emptyList()
            'い' -> listOfNotNull(shiftedI[before]?.let { stem.dropLast(1) + it + "い" }) +
                if (before in shiftedI && stem.getOrNull(stem.lastIndex - 1)?.let(::isHan) == true) listOf(stem.dropLast(1) + "い") else emptyList()
            else -> emptyList()
        }
    }

    /** The adjective in いい [surface] says with ええ: かわいい for かわええ and かわえー. One kana before, かええ, is too short to tell. */
    private fun saidEe(surface: String): String? =
        surface.dropLast(2).takeIf { it.length > 1 && surface[surface.length - 2] == 'え' }?.let { it + "いい" }

    /** JMdict's nouns in -ae with their written form, おまえ and お前, and its kana adjectives IPADIC can lack, ~うざい. */
    private val shiftedWords: Pair<List<String>, List<String>> by lazy {
        checkNotNull(Readings::class.java.getResourceAsStream("/com/astrovm/crosstune/shifted-words.txt"))
            .bufferedReader().useLines { lines -> lines.filterNot { it.startsWith('#') }.partition { it.startsWith('~') } }
    }
    private val shiftedNouns: Map<String, String> by lazy {
        shiftedWords.second.associate { it.substringBefore('\t') to it.substringAfter('\t') }
    }
    private val shiftedKanaAdjectives: Set<String> by lazy { shiftedWords.first.map { it.drop(1) }.toSet() }
    private val commonSplitWords: Set<String> by lazy {
        checkNotNull(Readings::class.java.getResourceAsStream("/com/astrovm/crosstune/common-split-words.txt"))
            .bufferedReader().useLines { lines -> lines.filterNot { it.startsWith('#') }.toSet() }
    }

    /** A real word in the original split, including an imperative IPADIC reads as a different verb. */
    private fun realSplit(text: String, first: Piece): Boolean {
        val ending = text.removePrefix(first.surface)
        if (ending !in setOf("え", "ー", "い", "ええ", "えー", "てえ", "てー")) return false
        if (first.kind == "名詞") return true
        if (first.kind != "動詞") return false
        // え can stand for わ: こええ can read as こわい.
        if (first.surface.endsWith("え")) return false
        if (first.base in commonSplitWords) return true
        val command = tokenizer.tokenize(first.surface + "よ").first()
        return command.surface == first.surface && command.conjugationForm.startsWith("命令") && command.baseForm in commonSplitWords
    }

    /**
     * Where the subject marked by が is. Look past だけ and a plural ending to see who or what it is, 僕 in 僕たちだけが,
     * 足 in 足だけが. Keep の where it makes a noun of a verb, 走るのが.
     */
    private fun List<Piece>.markedSubject(): Int? {
        val ga = lastOrNull() ?: return null
        if (ga.kind != "助詞" || ga.surface != "が") return null
        var at = lastIndex - 1
        if (getOrNull(at)?.surface == "だけ") at--
        val last = getOrNull(at) ?: return null
        if (last.subkind == "接尾" && last.surface in setOf("たち", "ら")) at--
        return at.takeIf { it >= 0 }
    }

    private fun isPronoun(noun: Piece) = noun.subkind == "代名詞" || noun.surface in setOf("君", "僕", "俺", "お前", "あなた")

    private val OBJECT_CLAUSE_ENDINGS = setOf("た", "だ", "です", "ない", "ぬ")

    private fun endsObjectClause(piece: Piece): Boolean =
        piece.surface.any { it in "。！？!?" } || piece.kind == "動詞" || piece.kind == "形容詞" ||
            (piece.kind == "助動詞" && piece.base in OBJECT_CLAUSE_ENDINGS)

    /** Look back for a noun marked by を without copying the whole clause for each candidate. */
    private fun objectInClause(ahead: List<Piece>): Boolean {
        var marked = false
        var at = ahead.lastIndex
        while (at >= 0) {
            val piece = ahead[at--]
            if (endsObjectClause(piece)) return false
            if (marked && piece.kind == "名詞") return true
            marked = piece.surface == "を" && piece.kind == "助詞"
        }
        return false
    }

    private fun phraseEnds(after: List<Piece>): Boolean {
        val next = after.firstOrNull()
        val endings = setOf("よ", "な", "なあ", "ね", "ぞ", "ぜ", "わ", "さ", "って", "だろ", "じゃん", "っす")
        return next == null || (next.surface.none(Char::isLetterOrDigit) && after.drop(1).none { it.surface.any(Char::isLetterOrDigit) }) ||
            (next.surface in endings && after.takeWhile { it.surface.any(Char::isLetterOrDigit) }.all { it.surface in endings })
    }

    private fun objectPredicate(ahead: List<Piece>, after: List<Piece>) = objectInClause(ahead) &&
        (phraseEnds(after) || after.firstOrNull()?.surface?.firstOrNull()?.let { !it.isLetterOrDigit() } == true)

    /**
     * Whether a real split reads as [adjective] where it stands. Kansai's ええ said for いい, かわ ええ or かっこ ええ, is the
     * adjective wherever it is, as its pieces mean nothing else. A command can't take a noun after it, so before one,
     * せめえ部屋, the word is the adjective, bar a verb's て, いてえ奴, and くれ, which a quantity can take, これくれえ.
     * Elsewhere it is when it starts the phrase, or follows its subject, and ends it.
     */
    private fun realSplitCanJoin(text: String, first: Piece, ahead: List<Piece>, after: List<Piece>, adjective: Piece): Boolean {
        if (adjective.base == saidEe(text)) return true
        val before = ahead.lastOrNull()
        val subject = ahead.markedSubject()?.let(ahead::get)
        if (text.startsWith("くれ") && subject == null) return false
        if (modifiesNoun(text, first, after.firstOrNull())) return true
        val starts = startsSentence(ahead) || before?.subkind == "代名詞" || (first.kind != "名詞" && subject != null && !isPronoun(subject))
        return starts && (phraseEnds(after) || (first.kind == "動詞" && goesOn(after)))
    }

    /** A noun right after [text], bar the ん and の that explain, and a noun said long, あめーちょうだい, candy. */
    private fun modifiesNoun(text: String, first: Piece, next: Piece?): Boolean {
        val ending = text.removePrefix(first.surface)
        return next != null && next.kind == "名詞" && next.surface.any(Char::isLetter) && !explains(next) &&
            !ending.startsWith("て") && !(first.kind == "名詞" && ending.endsWith("ー"))
    }

    /** The ん or の of あめえんだ and おせえのか, a noun to the dictionary. */
    private fun explains(piece: Piece) = piece.surface in setOf("ん", "の") && piece.subkind == "非自立"

    /**
     * What an adjective goes on with but a command can't: an explaining ん or の, a clause's から, けど or し, かも, まま,
     * and と before 思う, what's thought: おせえかも, いてえまま, いてえと思った.
     */
    private fun goesOn(after: List<Piece>): Boolean {
        val next = after.first()
        return explains(next) || (next.kind == "助詞" && next.subkind == "接続助詞" && next.surface in setOf("から", "けど", "し")) ||
            (next.kind == "助詞" && next.surface == "かも") || (next.kind == "名詞" && next.surface == "まま") ||
            (next.kind == "助詞" && next.surface == "と" && after.getOrNull(1)?.base == "思う")
    }

    private fun shiftedNoun(surface: String): Piece? {
        if (surface.length < 3 || surface.last() !in "えー" || surface.any(::isHan)) return null
        val stem = surface.dropLast(1)
        val a = shiftedE[stem.last()]?.firstOrNull() ?: return null
        val root = stem.dropLast(1) + a + "え"
        val written = shiftedNouns[root] ?: root
        val token = tokenizer.knownWord(written)?.takeIf { it.partOfSpeechLevel1 == "名詞" } ?: return null
        return Piece(surface, hiragana(surface), "名詞", token.partOfSpeechLevel2, token.baseForm, reader = Reader.RULES)
    }

    /** A colloquial adjective JMdict writes in kana and IPADIC lacks, said as written: まじうざい is まじ うざい, not まじう ざい. */
    private fun kanaAdjective(surface: String, next: Piece?): Piece? {
        // Before ない, うざく is the adjective うざい. On its own it can be a noun.
        val base = if (surface.endsWith('く') && next?.base == "ない") surface.dropLast(1) + "い" else surface
        if (base !in shiftedKanaAdjectives || tokenizer.knownWord(base)?.partOfSpeechLevel1 == "形容詞") return null
        return Piece(surface, surface, "形容詞", "自立", base, reader = Reader.RULES, baseKana = base)
    }

    /** The adjective a shifted [surface] says, from the roots its ending can come from. */
    private fun rootAdjective(surface: String): Piece? {
        for (root in shiftedRoots(surface)) {
            // The adjective itself, not a form of a longer one: かわい is part of かわいい.
            val ipadic = tokenizer.knownWord(root)?.takeIf { it.partOfSpeechLevel1 == "形容詞" && it.baseForm == root }
            val reading = ipadic?.reading ?: root.takeIf { it in shiftedKanaAdjectives } ?: continue
            val kana = hiragana(reading)
            if (root == saidEe(surface)) return Piece(surface, kana.dropLast(2) + "ええ", "形容詞", "自立", root, reader = Reader.RULES)
            // The kana that shifts, and the ending said after it: こ and いい in かっこいい, ご and い in すごい.
            val ending = if (root.endsWith("いい")) 2 else 1
            val vowel = kana.getOrNull(kana.length - ending - 1) ?: continue
            val shifted = if (surface.last() == 'い') shiftedI.entries.firstOrNull { it.value == vowel }?.key else
                shiftedE.entries.firstOrNull { vowel in it.value }?.key
            if (shifted == null) continue
            val kept = kana.dropLast(ending + 1)
            return Piece(surface, kept + shifted + if (surface.last() == 'い') "い" else "え", "形容詞", "自立", root, reader = Reader.RULES)
        }
        return null
    }

    /** Kana too short to be a word shifted, ねえ, and a kanji verb before え, 押せえ, are no adjective. */
    private fun canShiftAdjective(text: String, first: Piece): Boolean =
        (text.length > 2 || isHan(text.first())) && (text.none(::isHan) || first.kind != "動詞")

    /** What follows a shifted word, which tells an adjective, すげえよ, from a noun, おめえは. */
    private enum class Place { PREDICATE, MODIFIES, ARGUMENT, OTHER }

    /** A particle that ends or joins a phrase, or です in any form, as in あめえです and おせえでした. */
    private fun endsPhrase(after: Piece): Boolean =
        after.surface in PREDICATE_ENDINGS || after.base == "です" ||
            (after.kind == "助詞" && after.subkind in setOf("終助詞", "接続助詞"))

    private fun placeBefore(after: Piece?): Place = when {
        after == null || after.surface.none(Char::isLetter) -> Place.PREDICATE
        // Before the particles that mark a noun: the が that joins two clauses ends one, すげえが、弟は.
        endsPhrase(after) -> Place.PREDICATE
        after.kind == "助詞" && after.surface in CASE_PARTICLES -> Place.ARGUMENT
        // Any noun after it, こと as much as 奴: あめえこと is 甘いこと.
        after.kind == "名詞" -> Place.MODIFIES
        else -> Place.OTHER
    }

    /** A past verb followed only by its particles and a filler, as in きたねえ. */
    private fun pastVerb(span: List<Piece>): Boolean {
        if (span.first().kind != "動詞") return false
        val past = span.getOrNull(1)
        return past?.kind == "助動詞" && past.base == "た" && span.drop(2).all { it.kind in setOf("助詞", "フィラー") }
    }

    /** IPADIC can tag や in 君やええ and で in 静かでええ as forms of だ. Both can precede the adjective ええ. */
    private fun Piece.allowsEe() = kind == "助詞" || (surface in setOf("や", "で") && kind == "助動詞")

    /**
     * よ, は or や before ええ, as in 友よええ歌 and 母はええ人, where the word before makes it a particle, unless
     * [cantBeParticle] says it can't be one there.
     */
    private fun particleBeforeEe(text: String, first: Piece, ahead: List<Piece>, after: List<Piece>): Boolean =
        first.allowsEe() && first.surface in setOf("よ", "は", "や") &&
            text.removePrefix(first.surface).startsWith("え") && !cantBeParticle(first, ahead, after)

    /**
     * Whether [first], a よ, は or や before ええ, can't be a particle after the pieces [ahead] of it, so its kana start a
     * shifted adjective. It can't start the line, or come after a mark or a word that only goes before a noun (この, そんな,
     * 大きな): はええ and このよええ are 早い and 弱い. After another particle, only は can, and not after one
     * [noTopicAfter] names: 足がはええ, 母ははええ and そうだよはええ are 早い, where 君にはええ, 今だけはええ and
     * この日ばかりはええ are は and ええ. Between a noun and its noun, after の, it's the adjective too: 足のはええ奴 is a
     * quick guy, where 走るのはええ is は and ええ, and 見るのはええこと is a good thing.
     */
    private fun cantBeParticle(first: Piece, ahead: List<Piece>, after: List<Piece>): Boolean {
        val before = ahead.lastOrNull() ?: return true
        val betweenNouns = before.surface == "の" && ahead.getOrNull(ahead.lastIndex - 1)?.kind == "名詞" && nounFollows(after)
        return before.kind == "連体詞" || before.surface.none(Char::isLetterOrDigit) || betweenNouns ||
            (before.kind == "助詞" && (first.surface != "は" || noTopicAfter(before, ahead, after)))
    }

    /**
     * Whether は can't follow [before], the particle last in [ahead]: one in [NO_TOPIC_AFTER], or one tagged only as ending
     * a sentence (よ, but not か, which is tagged as more, so 何かはええ keeps は). でも after a question word means "any",
     * and は can follow it, but only when what comes [after] ええ says "not": 何でもはええわけやない and
     * 誰でもはええってもんちゃう are は and ええ, where いつでもはええな (always quick) and あいつでもはええ are 早い.
     */
    private fun noTopicAfter(before: Piece, ahead: List<Piece>, after: List<Piece>): Boolean {
        val any = before.surface == "でも" && askedBefore(ahead) && saysNot(after)
        return before.subkind == "終助詞" || (before.surface in NO_TOPIC_AFTER && !any)
    }

    /**
     * Whether a question word comes right before the でも last in [ahead] after a pronoun, 俺何でも, or starts its phrase: 何でも, どいつでも,
     * どんな人でも, どんな小さな事でも, 何時でも (何 and 時). The tags can't tell 何 from あいつ, so the words are looked up. The phrase starts
     * after nothing, a mark or a particle (君は何でも, どこの誰でも): 派手なんでも is な and ん, the flashy one, and
     * ボロなんでも only ends in なん.
     */
    private fun askedBefore(ahead: List<Piece>): Boolean {
        val at = ahead.lastIndex - 1
        // Only with two words before でも can a pronoun change what the start of the phrase says.
        // 俺何でも asks, while なにあんたでも is "even you".
        if (at > 0) {
            val last = ahead[at]
            val asks = last.surface in QUESTION_WORDS
            if (asks && ahead[at - 1].subkind == "代名詞") return true
            if (!asks && last.subkind == "代名詞") return false
        }
        val start = (at downTo 1).firstOrNull { ahead.startsPhrase(it) } ?: 0
        return ahead[start].surface in QUESTION_WORDS
    }

    /**
     * Whether the pieces [after] ええ say "not", as わけやない, ってもんちゃう and わけあらへん do: a tail that can carry it
     * starts them, and a "not" is among the first four. いつでもはええもんな (always quick, after all), いつでもはええわけだ and
     * いつでもはええって say no "not". The へん of もんやあらへん is the fourth piece.
     */
    private fun saysNot(after: List<Piece>): Boolean {
        val next = after.take(2).joinToString("") { it.surface }
        return NOT_AFTER.any(next::startsWith) && after.asSequence().take(EE_CONTEXT)
            .takeWhile { it.surface.any(Char::isLetter) || it.surface.isBlank() }.any(::isNot)
    }

    private const val EE_CONTEXT = 4

    /** How what comes after ええ starts when it says "not" about it: わけやない, もんちゃう, ってもんやない, とは言えない. */
    private val NOT_AFTER = listOf("わけ", "もん", "って", "と")

    /** Whether [piece] says "not": ない (ねえ too), ちゃう, あらへん, or ん after a verb, as in 言えん. */
    private fun isNot(piece: Piece) =
        piece.base in setOf("ない", "ちゃう") || piece.surface.endsWith("へん") || (piece.surface == "ん" && piece.kind == "助動詞")

    /**
     * A noun comes first in [after], as 奴 in 足のはええ奴. Not the ん that explains, 今のはええんちゃう. An の is the ones
     * only with a case particle after it, 足のはええのが好き. Before のだ, のか and のさ it explains, and ええ says what it is,
     * so it's いい. Before のは and のも it can be the ones too, but 君のはええのは can be either, so they keep は and ええ.
     */
    private fun nounFollows(after: List<Piece>): Boolean {
        val noun = after.firstOrNull()?.takeIf { it.kind == "名詞" && it.surface != "ん" } ?: return false
        return noun.surface != "の" || after.getOrNull(1)?.subkind == "格助詞"
    }

    /**
     * Particles that は never follows, so はええ after them is 早い: 足がはええ, 金をはええ奴, 足もはええ, 母ははええ,
     * あいつでもはええ, 足さえはええ, これしかはええ道, 急げばはええ, 見たけどはええ. でも after a question word, "any", is
     * the one exception: see [noTopicAfter].
     */
    private val NO_TOPIC_AFTER = setOf("が", "を", "も", "は", "でも", "さえ", "しか", "ば", "けど", "けれど", "けれども")

    /** Words that ask, which turn a でも after them into "any": 何でも, 誰でも, いつでも, 何時でも, どんな人でも, なんぼでも. */
    private val QUESTION_WORDS = setOf(
        "何", "なに", "なん", "ナニ", "誰", "だれ", "ダレ", "いつ", "どこ", "何処", "どれ", "どっち", "どちら", "どなた", "どいつ",
        "いくら", "幾ら", "なんぼ", "どんな", "どの", "どういう", "どう", "いずれ", "何者", "何色"
    )

    private fun originalShiftedWordStays(text: String, span: List<Piece>, ahead: List<Piece>, after: List<Piece>) =
        objectPredicate(ahead, after) || particleBeforeEe(text, span.first(), ahead, after) ||
            interjectionStays(span.first(), text) || pastVerb(span)

    /** A noun after a possessor's の, at a pause or before a particle that marks it as a noun. */
    private fun followsPossessor(ahead: List<Piece>, next: Piece?): Boolean {
        if (ahead.lastOrNull()?.surface != "の" || ahead.getOrNull(ahead.lastIndex - 1)?.isNoun != true) return false
        return next.isPause() || placeBefore(next) == Place.ARGUMENT
    }

    /**
     * The word [text] over [span] of the dictionary's pieces. A real split stays unless its place marks a
     * phrase-final adjective. Null keeps the dictionary's pieces.
     */
    private fun shiftedWord(text: String, span: List<Piece>, ahead: List<Piece>, after: List<Piece>): Piece? {
        if (originalShiftedWordStays(text, span, ahead, after)) return null
        val adjective = kanaAdjective(text, after.firstOrNull()) ?: rootAdjective(text)
        // 君のこええ is a voice drawn out. Keep こわい in こええ, 君のこええ話 and 君のこええよ.
        if (adjective?.base == "こわい" && followsPossessor(ahead, after.firstOrNull())) {
            return Piece(text, text, "名詞", "一般", "声", end = span.last().end, reader = Reader.RULES, baseKana = "こえ")
        }
        if (realSplit(text, span.first())) {
            return adjective?.takeIf { canShiftAdjective(text, span.first()) && realSplitCanJoin(text, span.first(), ahead, after, it) }
        }
        // ぐれえ can be a form of ぐれる or ぐらい, so keep the dictionary's split.
        if (adjective?.base == "ぐろい") return null
        val noun = shiftedNoun(text)
        if (noun?.subkind == "代名詞") return noun
        val place = placeBefore(after.firstOrNull())
        val allowedAdjective = adjective?.takeIf {
            canShiftAdjective(text, span.first()) && tokenizer.knownWord(text)?.partOfSpeechLevel1 != "名詞"
        }
        // Without a particle, a noun stands where the dictionary saw no verb and no noun before it:
        // なめえ alone is 名前.
        val alone = span.first().kind != "動詞" && ahead.lastOrNull()?.kind != "名詞"
        return byPlace(noun, allowedAdjective, place, alone)
    }

    /** Which of [noun] and [adjective] a shifted word is in [place], or null for the dictionary's pieces. */
    private fun byPlace(noun: Piece?, adjective: Piece?, place: Place, alone: Boolean): Piece? = when {
        noun != null && adjective != null -> adjective.takeIf { place == Place.PREDICATE || place == Place.MODIFIES }
        noun != null -> noun.takeIf { place == Place.ARGUMENT || alone }
        else -> adjective?.takeIf { place != Place.ARGUMENT }
    }

    /**
     * An interjection drawn out stays: あれえ？ and あれー, huh, not あらい. A particle after a noun doesn't: みい in 今日ねみい
     * and しい in まじやしい are no words there. The one particle that does stay, は or や before ええ, [particleBeforeEe] keeps.
     */
    private fun interjectionStays(first: Piece, text: String) = first.kind == "感動詞" && text.drop(first.surface.length).all { it in "えー" }

    private data class ShiftedMatch(val end: Int, val word: Piece, val particles: List<Piece> = emptyList())

    /**
     * IPADIC can take the first kana of an adjective for part of まじき, or split まじ itself into ま and じき.
     * Read まじ separately only with a whole kana adjective after it. Keep the verb in もいだ and もいで.
     */
    private fun shiftedSpan(
        text: String, span: List<Piece>, ahead: List<Piece>, after: List<Piece>, end: Int, particles: List<Piece> = emptyList()
    ): ShiftedMatch? {
        if (text.startsWith("まじ")) {
            val next = after.firstOrNull()
            val adjective = kanaAdjective(text.drop(2), next) ?: return null
            if (next?.surface in setOf("だ", "で")) return null
            val maji = Piece("まじ", "まじ", "副詞", "一般", reader = Reader.RULES)
            return ShiftedMatch(end, maji, listOf(adjective) + particles)
        }
        val word = shiftedWord(text, span, ahead, after) ?: return null
        return ShiftedMatch(end, word, particles)
    }

    /**
     * [text] and the first kana of the piece at [end], or its first two, with the particles the rest of it starts: the え of
     * えんだ in すげえんだ, and the ざい of ざいよ in まじうざいよ.
     */
    private fun shiftedWithParticles(pieces: List<Piece>, at: Int, end: Int, text: String): ShiftedMatch? {
        val piece = pieces[end]
        return (1..minOf(2, piece.surface.length - 1)).firstNotNullOfOrNull { cut -> shiftedWithParticles(pieces, at, end, text, cut) }
    }

    private fun shiftedWithParticles(pieces: List<Piece>, at: Int, end: Int, text: String, cut: Int): ShiftedMatch? {
        val prefix = text + pieces[end].surface.take(cut)
        // The particles split after the adjective first: after 抑え, the よ of おせえよな reads as the verb 抑えよ. One IPADIC
        // lacks, うざい, takes them as 高い does.
        val adjective = kanaAdjective(prefix.removePrefix("まじ"), next = null)?.let { "高い" } ?: rootAdjective(prefix)?.base
        // A root the dictionary reads as a verb too, いたい as い and たい, takes them as 高い does: いてえと思う.
        val suffix = listOfNotNull(adjective, adjective?.let { "高い" }, shiftedNoun(prefix)?.base).distinct()
            .firstNotNullOfOrNull { adjectiveParticles(pieces, end, it, inLine = true, cut = cut) } ?: return null
        val particles = suffix.second.map { token ->
            Piece(token.surface, hiragana(token.reading), token.partOfSpeechLevel1, token.partOfSpeechLevel2, token.baseForm, reader = Reader.RULES)
        }
        val after = particles + pieces.nextPieces(end + suffix.first, EE_CONTEXT)
        particleAndEe(prefix, pieces[at], pieces.subList(0, at), after)?.let { (particle, ee) ->
            return ShiftedMatch(end + suffix.first, particle, listOf(ee) + particles)
        }
        return shiftedSpan(prefix, pieces.subList(at, end + 1), pieces.subList(0, at), after, end + suffix.first, particles)
    }

    /**
     * The particle and ええ, いい, that [text] is, where [particleBeforeEe] keeps the particle and the dictionary's pieces
     * run past ええ: え and the filler えと in 何でもはええとは言えない, or the noun はえ, a fly, that takes the particle は in
     * 君のはええんだよ.
     */
    private fun particleAndEe(text: String, first: Piece, ahead: List<Piece>, after: List<Piece>): Pair<Piece, Piece>? {
        val said = text.dropLast(2).takeIf { text.endsWith("ええ") } ?: return null
        val particle = when {
            first.surface == said -> first
            // The first piece supplies the first letter of text, so a は here starts that noun.
            first.kind == "名詞" && said == "は" -> Piece(said, said, "助詞", "係助詞", reader = Reader.RULES)
            else -> return null
        }
        if (!particleBeforeEe(text, particle, ahead, after)) return null
        return particle to Piece("ええ", "ええ", "形容詞", "自立", "いい", reader = Reader.RULES)
    }

    private fun shiftedWhole(pieces: List<Piece>, at: Int, end: Int, text: String): ShiftedMatch? {
        val first = pieces[at]
        val drawn = end == at && first.kind == "名詞" && first.base != first.surface
        // A noun drawn out stays, あめー, but one drawn out by a small ぇ, うめぇ, is read as the noun and え, as うめえ is.
        val span = if (drawn) drawnBySmallE(first) ?: return null else pieces.subList(at, end + 1)
        return shiftedSpan(text, span, pieces.subList(0, at), pieces.nextPieces(end + 1, EE_CONTEXT), end + 1)
    }

    /** The noun and the え of [noun], a noun drawn out by a small ぇ, read here as え: うめ and え for うめぇ. */
    private fun drawnBySmallE(noun: Piece): List<Piece>? {
        if (noun.surface != noun.base + "え") return null
        val base = Piece(noun.base, noun.kana.dropLast(1), noun.kind, noun.subkind)
        val vowel = Piece("え", "え", "フィラー", "*", end = noun.end, reader = Reader.RULES)
        return listOf(base, vowel)
    }

    private fun shiftedMayStart(previous: Piece?): Boolean {
        val predicate = previous?.kind in setOf("動詞", "形容詞", "助動詞") &&
            !(previous?.kind == "助動詞" && previous.surface == "で" && previous.base == "だ")
        val adjectivalAdverb = previous?.kind == "形容詞" && previous.surface.endsWith("く")
        return !predicate || previous?.surface == "まじ" || adjectivalAdverb
    }

    /** Leave まじ to the dictionary unless it would join the word before it as an auxiliary. */
    private fun separateMaji(first: Piece, previous: Piece?): Boolean {
        if (first.surface != "まじ") return false
        return first.kind != "助動詞" || previous == null || previous.kind == "助詞" || previous.surface.isBlank()
    }

    private fun shiftedMatch(pieces: List<Piece>, at: Int): ShiftedMatch? {
        val previous = pieces.getOrNull(at - 1)
        if (!shiftedMayStart(previous) || separateMaji(pieces[at], previous)) return null
        var text = ""
        var found: ShiftedMatch? = null
        for (end in at until minOf(at + 4, pieces.size)) {
            val piece = pieces[end]
            if (piece.surface.isEmpty()) break
            shiftedWithParticles(pieces, at, end, text)?.let { found = it }
            text += piece.surface
            if (text.any { !it.isLetter() }) break
            shiftedWhole(pieces, at, end, text)?.let { found = it }
        }
        return found
    }

    private val DRAWN_E = setOf("え", "ぇ", "ー")

    /**
     * [pieces] with their shifted adjectives read, as written with a small ぇ that draws one out too, すげぇ, やべぇ and
     * 強ぇ, read as すげえ, やべえ and 強え: the line keeps its ぇ. A ぇ said with the kana before it, ちぇ, stays.
     */
    private fun shiftedAdjectives(pieces: List<Piece>): List<Piece> {
        val written = pieces.joinToString("") { it.surface }
        // After a kanji, the stem of an adjective, 強ぇ and 痛ぇ, it draws out too.
        val small = written.indices.filterTo(mutableSetOf()) {
            written[it] == 'ぇ' && (tokenizer.drawsOut(written, it) || isHan(written.getOrNull(it - 1) ?: ' '))
        }
        if (small.isEmpty()) return shiftedRead(pieces)
        val full = written.mapIndexed { at, c -> if (at in small) 'え' else c }.joinToString("")
        var at = 0
        val read = shiftedRead(pieces.map { piece -> piece.writtenAs(full.substring(at, (at + piece.surface.length).also { at = it })) })
        at = 0
        // The rules keep the line's text, so each piece read takes back the line's own spelling where it stands.
        return read.map { piece -> piece.writtenAs(written.substring(at, (at + piece.surface.length).also { at = it })) }
    }

    private fun shiftedRead(pieces: List<Piece>): List<Piece> = kansaiIi(buildList {
        var at = 0
        while (at < pieces.size) {
            val match = shiftedMatch(pieces, at)
            if (match == null) add(pieces[at++]) else {
                add(match.word)
                addAll(match.particles)
                at = maxOf(match.end, at + 1)
                val next = pieces.getOrNull(at)?.takeIf { it.subkind == "接尾" }
                val reading = next?.let { alone(it.surface) }
                if (next != null && reading != null) {
                    add(next.read(reading, "名詞", "一般"))
                    at++
                }
            }
        }
    })

    /**
     * Kansai's ええ for いい, read and looked up as いい: before a noun, ええ子 and ええ加減; after a particle, ending the
     * phrase, どうでもええ and これでええ; and where the dictionary takes it for an adjective, ええやん. Alone, or before a
     * mark, it is yes.
     */
    private fun kansaiIi(pieces: List<Piece>): List<Piece> = buildList {
        var end = 0
        for (at in pieces.indices) {
            if (at < end) continue
            val length = iiAt(pieces, at)
            if (length == 0) add(pieces[at]) else {
                // Before ええ ending the phrase, や is a particle, not Kansai's だ: 君やええ is 君 や ええ.
                val ya = lastOrNull()?.takeIf { it.surface == "や" && it.kind == "助動詞" && pieces[at].kind != "形容詞" }
                if (ya != null) set(lastIndex, ya.read("や", "助詞", "副助詞"))
                add(Piece("ええ", "ええ", "形容詞", "自立", "いい", reader = Reader.RULES))
                end = at + length
            }
        }
    }

    /** How many pieces at [at] are ええ said for いい: the dictionary's one, or two of its fillers, え and え. */
    private fun iiAt(pieces: List<Piece>, at: Int): Int {
        val length = eeAt(pieces, at)
        return if (length == 0 || pieces[at].kind == "形容詞" || iiWhereItStands(pieces, at, length)) length else 0
    }

    /** How many pieces at [at] spell ええ: the dictionary's adjective or yes, or two of its fillers. */
    private fun eeAt(pieces: List<Piece>, at: Int): Int {
        val piece = pieces[at]
        return when {
            piece.surface == "ええ" && piece.kind in setOf("形容詞", "感動詞") -> 1
            piece.surface == "え" && piece.kind == "フィラー" && pieces.getOrNull(at + 1)?.let { it.surface == "え" && it.kind == "フィラー" } == true -> 2
            else -> 0
        }
    }

    /** Whether the ええ of [length] pieces at [at] is いい where it stands: before a noun, or after a particle ending the phrase. */
    private fun iiWhereItStands(pieces: List<Piece>, at: Int, length: Int): Boolean {
        val next = pieces.getOrNull(at + length)
        val before = pieces.getOrNull(at - 1)
        val nounAfter = next?.kind == "名詞" && next.surface.any(Char::isLetter)
        val afterParticle = before != null && before.allowsEe() &&
            before.surface in setOf("は", "が", "も", "で", "でも", "や") &&
            phraseEnds(pieces.nextPieces(at + length, 3))
        return nounAfter || afterParticle
    }

    /**
     * Read whole pieces after だり as after 高い, or after [word]; a particle may span several original pieces.
     * [inLine] reads them with the rest of the line after them, as the line tells と quoting, やべえと思った.
     */
    private fun adjectiveParticles(
        pieces: List<Piece>, start: Int, word: String = "高い", inLine: Boolean = false, cut: Int = 1
    ): Pair<Int, List<com.atilika.kuromoji.ipadic.Token>>? {
        val suffix = StringBuilder()
        var found: Pair<Int, List<com.atilika.kuromoji.ipadic.Token>>? = null
        val candidates = pieces.nextPieces(start, 8).takeWhile { it.surface.all(Char::isLetter) }
        for ((index, piece) in candidates.withIndex()) {
            suffix.append(if (index == 0) piece.surface.drop(cut) else piece.surface)
            val rest = if (inLine) pieces.nextPieces(start + index + 1, 4).joinToString("") { it.surface } else ""
            val all = tokenizer.tokenize(word + suffix + rest)
            // The tokens that end where the suffix does, if one does.
            val count = all.runningFold(0) { at, token -> at + token.surface.length }.indexOf(word.length + suffix.length)
            val tokens = all.take(count.coerceAtLeast(0))
            if (tokens.firstOrNull()?.surface != word) continue
            val tail = tokens.drop(1)
            if (tail.all(::followsShiftedWord) || (index == 0 && explanatoryEnding(tail))) {
                found = index + 1 to tail
            }
        }
        return found
    }

    /** The same piece can hold both the explaining ん or の and its copula, as ざいんだ in うざいんだ. */
    private fun explanatoryEnding(tail: List<com.atilika.kuromoji.ipadic.Token>) =
        tail.size >= 2 && tail[0].surface in setOf("ん", "の") && tail[1].surface in setOf("だ", "です") &&
            tail.drop(2).all(::followsShiftedWord)

    /**
     * What can follow a word the rest of its piece starts: a particle; the ん or の that explains, すげえんだ, as the
     * dictionary reads them after 高い; and a suffix after a noun, ら in おめえら.
     */
    private fun followsShiftedWord(token: com.atilika.kuromoji.ipadic.Token) = token.partOfSpeechLevel1 == "助詞" ||
        (token.partOfSpeechLevel1 == "名詞" && token.partOfSpeechLevel2 in setOf("非自立", "接尾") && token.surface in setOf("ん", "の", "ら", "たち"))

    /**
     * Pieces the dictionary splits but that read as one, like 二人, ふたり rather than に and にん, also
     * written 2人. Kept to numbers of people, the ones lyrics are full of, and 一 before a counter,
     * which it runs into: 一歩 いっぽ, 一回 いっかい. And words read as lyrics sing them: 側 on its own
     * is そば, 君の側で, but after the side it is, こっち側, がわ.
     */
    private fun together(pieces: List<Piece>): List<Piece> {
        val out = mutableListOf<Piece>()
        var skipUntil = 0
        for ((index, piece) in pieces.withIndex()) {
            if (index < skipUntil) continue
            val last = out.lastOrNull()
            val beforeNumber = out.getOrNull(out.lastIndex - 1)
            val next = pieces.getOrNull(index + 1)
            // A 一 or 二 after a number ends it, so it joins nothing: 十一人 is じゅういちにん, as 十三人 is じゅうさんにん.
            val word = last?.takeUnless { beforeNumber?.subkind in NUMBERS }
                ?.let { TOGETHER[(it.surface + piece.surface).map { c -> KANJI_DIGITS[c] ?: c }.joinToString("")] }
            // 分 after a number after 寸 or 割 is a tenth of it, ぶ: 四寸四分, 五割五分. Elsewhere, minutes.
            val tenth = piece.surface == "分" && last?.subkind in NUMBERS && beforeNumber != null && beforeNumber.surface.last() in TENTHS
            val count = last?.takeUnless { tenth }?.let { counted(it, piece) }
            val saidCount = last?.let { out.saidBefore(it, piece, next) }
            val digitMinutes = last?.let { minutesAfterDigits(it, piece) }
            val hundred = last?.takeIf { it.subkind in NUMBERS && piece.subkind in NUMBERS }?.let { hundreds(it.kana, piece.kana) }
            // A suffix after a mark or a space, or starting the line, is a suffix to nothing.
            val stray = piece.takeIf { it.subkind == "接尾" && it.surface.all(::isHan) && (last == null || last.surface.none(Char::isLetterOrDigit)) }?.let { alone(it.surface) }
            // A prefix of kanji goes before a word with kanji, 今世紀 or 前前前世; before one in kana, 今となり, it's a word.
            val strayBefore = last?.takeIf { it.kind == "接頭詞" && it.surface.all(::isHan) && piece.surface.none(::isHan) }?.let { alone(it.surface) }
            val splitTari = last?.takeIf { it.kind == "連体詞" && it.surface.endsWith("んだ") }
                ?.takeIf { piece.surface == "り" && piece.kind == "助動詞" }
                ?.surface?.dropLast(1)?.let { surface ->
                    voicedTariStem(listOf(Piece(surface, surface, "名詞", "一般")))?.let { surface to it.second }
                }
            // IPADIC takes 返し in 投げ返したり for a noun suffix, including its voiced noun reading.
            val verbSuffix = if (last?.kind == "動詞" && piece.subkind == "接尾" && next?.kana in setOf("たり", "だり")) {
                tokenizer.knownWord(piece.surface)?.takeIf { it.partOfSpeechLevel1 == "動詞" && it.reading != null && it.reading != "*" }
            } else null
            val inflected = last?.let { inflectedCompound(it, piece, next) }
            // A suffix said with a voice after a word it can't be part of is the noun it is alone: いつか日, 一度星.
            val apart = last?.takeIf { standsApart(it, piece) }?.let { alone(piece.surface) }
            // A noun said with a voice after a number and a counter: 千本桜 せんぼんざくら, 二枚刃 にまいば.
            val afterCount = last?.takeIf { piece.surface in COUNTED_VOICED && endsInCount(it, out.getOrNull(out.lastIndex - 1)) }
            val classical = classical(piece, next)
            val minutes = minutes(piece, next)
            // The dictionaries can attach a particle to either half of なでなで.
            val repeatedTail = if (last?.surface == "な" && out.getOrNull(out.lastIndex - 1)?.surface == "なで" &&
                piece.surface.startsWith("で")) piece.surface.drop(1) else ""
            val tailParticles = repeatedTail.takeIf { it.isNotEmpty() }?.let(::pieces)?.takeIf { it.all { p -> p.kind == "助詞" } }
            // The dictionaries can take と for a form of とる, but verb endings belong to the verb.
            val mistakenParticle = piece.surface == "と" && piece.base == "とる"
            val canBeParticle = piece.kind !in setOf("動詞", "助動詞") || mistakenParticle
            val repeatedParticles = if (last?.surface == "なで" && out.getOrNull(out.lastIndex - 1)?.surface == "なで" && canBeParticle) {
                listOf(pieces(piece.surface), pieces("花" + piece.surface).drop(1)).firstOrNull { parts ->
                    parts.isNotEmpty() && parts.all { it.kind == "助詞" } && parts.joinToString("") { it.surface } == piece.surface
                }
            } else null
            // A copula after なでなで, standard or Kansai: なでなでだ, なでなでやん, and なでなでやろ, which IPADIC takes for a form of やる.
            val volitional = next?.surface == "やろ" && pieces.getOrNull(index + 2)?.surface == "う"
            val beforeNade = out.dropLastWhile { it.surface in setOf("な", "なで") }
            val objectBeforeNade = beforeNade.lastOrNull()?.surface in setOf("を", "も") &&
                beforeNade.getOrNull(beforeNade.lastIndex - 1)?.kind == "名詞"
            val copulaNext = !volitional && ((next?.kind == "助動詞" && next.base in setOf("だ", "です", "や", "やん")) ||
                (next?.base == "やる" && next.surface == "やろ" && !objectBeforeNade))
            // A sentence-final が can be labelled as a conjunction, though it follows the noun.
            val nounBefore = last?.surface == "なでなで" && last.reader == Reader.RULES
            val nounCopula = if (nounBefore && piece.kind == "助動詞" && piece.base in setOf("だ", "です")) {
                val afterNoun = pieces("花" + pieces.drop(index).joinToString("") { it.surface }).drop(1)
                afterNoun.firstOrNull()?.takeIf { it.surface == piece.surface && it.kind == "助動詞" }
            } else null
            val nounParticle = if (nounBefore && piece.kind == "助詞" && piece.subkind == "接続助詞") {
                pieces("花" + piece.surface).drop(1).singleOrNull()?.takeIf { it.surface == piece.surface && it.kind == "助詞" }
            } else null
            val adjectiveEnd = if (last?.surface == "だり" && piece.surface.startsWith("い")) {
                adjectiveParticles(pieces, index)
            } else null
            when {
                tailParticles != null -> {
                    out.removeAt(out.lastIndex)
                    out[out.lastIndex] = Piece("なでなで", "なでなで", "名詞", "一般", reader = Reader.RULES)
                    out += tailParticles
                }
                repeatedParticles != null -> {
                    out.removeAt(out.lastIndex)
                    out[out.lastIndex] = Piece("なでなで", "なでなで", "名詞", "一般", reader = Reader.RULES)
                    out += repeatedParticles
                }
                nounParticle != null -> out += nounParticle
                nounCopula != null -> out += nounCopula
                // だりい is a colloquial だるい, but だり after a predicate is a separate verb ending.
                last?.surface == "だり" && piece.surface.startsWith("い") &&
                    out.getOrNull(out.lastIndex - 1)?.let { it.kind !in setOf("動詞", "形容詞", "助動詞") ||
                        (it.kind == "助動詞" && it.surface == "で" && it.base == "だ") } != false &&
                    adjectiveEnd != null -> {
                    val base = tokenizer.knownWord("だるい")?.takeIf { it.partOfSpeechLevel1 == "形容詞" }?.surface ?: "だりい"
                    out[out.lastIndex] = Piece("だりい", "だりい", "形容詞", "自立", base, reader = Reader.RULES)
                    out += adjectiveEnd.second.map { token ->
                        Piece(token.surface, hiragana(token.reading), "助詞", token.partOfSpeechLevel2, reader = Reader.RULES)
                    }
                    skipUntil = index + adjectiveEnd.first
                }
                verbSuffix != null -> out += piece.read(hiragana(verbSuffix.reading), "動詞", "非自立")
                splitTari != null -> {
                    val (surface, base) = splitTari
                    out[out.lastIndex] = Piece(surface, surface, "動詞", "自立", base, reader = Reader.RULES)
                    out += Piece("だり", "だり", "助詞", "並立助詞", reader = Reader.RULES)
                }
                piece.kana == "だり" && piece.kind in setOf("助詞", "助動詞") -> {
                    val candidate = if (last?.mistakenTariVerb() == true) {
                        out.dropLast(1) + last.read(last.kana, "名詞", "一般")
                    } else out
                    val stem = voicedTariStem(candidate)
                    if (stem != null) {
                        val (count, base) = stem
                        val surface = out.takeLast(count).joinToString("") { it.surface }
                        repeat(count) { out.removeAt(out.lastIndex) }
                        out += Piece(surface, surface, "動詞", "自立", base, reader = Reader.RULES)
                    } else if (last?.mistakenTariVerb() == true) {
                        out[out.lastIndex] = last.read(last.kana, "名詞", "一般")
                    }
                    out += piece
                }
                // The dictionaries can take 一撫で or 撫で撫で + する for な + です.
                piece.surface == "でし" && last?.surface == "な" && out.getOrNull(out.lastIndex - 1)?.surface in setOf("ひと", "なで") &&
                    (next?.kind == "助動詞" || (next?.kind == "助詞" && next.subkind == "接続助詞")) -> {
                    out.removeAt(out.lastIndex)
                    val noun = out.last().surface + "なで"
                    out[out.lastIndex] = Piece(noun, noun, "名詞", "一般", reader = Reader.RULES)
                    out += Piece("し", "し", "動詞", "自立", "する", reader = Reader.RULES)
                }
                // The passive される can instead leave な and で as particles.
                piece.surface == "で" && last?.surface == "な" && out.getOrNull(out.lastIndex - 1)?.surface == "なで" && (next?.base == "する" || next?.kind == "助詞" || copulaNext) -> {
                    out.removeAt(out.lastIndex)
                    out[out.lastIndex] = Piece("なでなで", "なでなで", "名詞", "一般", reader = Reader.RULES)
                }
                // Before する or a particle, IPADIC can split these nouns into なでる pieces.
                piece.surface == "なで" && last != null &&
                    ((last.surface in setOf("ひと", "なで") && next?.base == "する") || (last.surface == "なで" && (next?.kind == "助詞" || copulaNext))) -> {
                    val noun = last.surface + piece.surface
                    out[out.lastIndex] = Piece(noun, noun, "名詞", "一般", reader = Reader.RULES)
                }
                // 1日中 is the whole word 一日中, all day. The 中 here is じゅう.
                last?.surface in ONE && piece.surface == "日" && next?.surface == "中" && beforeNumber?.subkind !in NUMBERS -> {
                    out[out.lastIndex] = Piece(out.last().surface + "日中", "いちにちじゅう", "名詞", "一般", "1日中", reader = Reader.RULES)
                    skipUntil = index + 2
                }
                inflected != null -> out[out.lastIndex] = inflected
                word != null -> out[out.lastIndex] = Piece(last.surface + piece.surface, word, "名詞", "一般", reader = Reader.RULES)
                last != null && count != null -> out[out.lastIndex] = Piece(last.surface + piece.surface, count, "名詞", "一般", reader = Reader.RULES)
                saidCount != null -> out.joinCount(piece, saidCount)
                tenth -> out += piece.read("ぶ")
                digitMinutes != null -> out += piece.read(digitMinutes)
                last != null && hundred != null -> {
                    out[out.lastIndex] = last.read(hundred.first)
                    out += piece.read(hundred.second)
                }
                piece.surface == "側" && (last == null || !sideOf(last)) -> out += piece.read("そば", "名詞", "一般")
                // A suffix of kanji with no noun before it, 心 after 走れ!, is the word it is on its own: こころ, not しん.
                stray != null -> out += piece.read(stray, "名詞", "一般")
                // And a prefix with no word in kanji after it, 今 before となり: いま, not こん.
                last != null && strayBefore != null -> {
                    out[out.lastIndex] = last.read(strayBefore, "名詞", "一般")
                    out += piece
                }
                // 色 after one kanji or a word in kana is a colour, 涙色 なみだいろ; after a word of more, a character, 地方色 ちほうしょく.
                last != null && piece.surface == "色" && piece.kana == "しょく" && (last.surface.length == 1 || last.surface.none(::isHan)) ->
                    out += piece.read("いろ")
                // 君 is くん after a name, 太郎君; after anything else it's you, 何度君と, きみ.
                piece.surface == "君" && piece.kana == "くん" && (last == null || !namedBy(last)) -> out += piece.read("きみ")
                // 手 after a katakana word and before を, or after a pronoun and before any particle, is a hand, not a suffix naming a person.
                piece.surface == "手" && piece.kana == "しゅ" && last != null &&
                    ((inKatakana(last) && next?.surface == "を") || (last.subkind == "代名詞" && next?.kind == "助詞")) ->
                    out += piece.read("て", "名詞", "一般")
                apart != null -> out += piece.read(apart, "名詞", "一般")
                afterCount != null -> {
                    // The number, its counter and the noun are one word: 二枚刃, 千本桜.
                    val head = listOfNotNull(out.getOrNull(out.lastIndex - 1)?.takeIf { afterCount.surface.length == 1 }, afterCount)
                    repeat(head.size) { out.removeAt(out.lastIndex) }
                    out += Piece(head.joinToString("") { it.surface } + piece.surface, head.joinToString("") { it.kana } + voiced(piece.kana), "名詞", "一般", reader = Reader.RULES)
                }
                // 等 after a verb, an adjective or a particle can't be a name, ひとし: it's など.
                piece.surface == "等" && piece.kana == "ひとし" && last != null && (last.kind in INFLECTED || last.kind in GRAMMAR) ->
                    out += piece.read("など", "名詞", "一般")
                // 印 right after a noun is the second half of a word, said with a voice: 日の丸印 ひのまるじるし, as 矢印 やじるし.
                // A word JMdict lists, 丸印 まるじるし, it reads whole later. After an act in kanji it's the seal stamped
                // for it, いん: 確認印 and 合格印, as JMdict's 訂正印, 受領印 and 届出印. In katakana, チェック印, it's a mark.
                piece.surface == "印" && last != null && last.kind == "名詞" && last.subkind !in NUMBERS &&
                    endsInKanjiOrKatakana(last) && jmdict[last.surface + "印"] == null -> out += when {
                    // Before a stop IPADIC tags 印 as a suffix. Keep the seal itself available to tap in both dictionaries.
                    last.subkind == "サ変接続" && isHan(last.surface.last()) -> piece.read("いん", "名詞", "一般")
                    piece.kana == "しるし" -> piece.read("じるし")
                    else -> piece
                }
                SAID_ELSEWHERE[piece.surface]?.first == piece.kana -> out += piece.read(SAID_ELSEWHERE.getValue(piece.surface).second)
                // An adjective's stem can't go on with て or た: 愛して and 楽して are the verbs, あいして and らくして.
                // The dictionary reads the stem in its new form, 恋 for 戀 in 戀して, as it read the adjective.
                last != null && stemOfVerb(last, piece) -> {
                    val stem = tokenizer.tokenize(inNewForms(last.surface.dropLast(1))).joinToString("") { hiragana(it.reading.takeIf { reading -> reading != "*" } ?: it.surface) }
                    out[out.lastIndex] = last.read(stem + "し", "動詞", "自立")
                    out += piece
                }
                // 何 before d, t or n is なん: 何でも, 何だ, 何と, 何て, 何の, 何なの.
                last?.surface == "何" && last.kana == "なに" && piece.surface.first() in "でだどとてのなデダドトテノナ" -> {
                    out[out.lastIndex] = last.read("なん")
                    out += piece
                }
                classical != null -> out += piece.read(classical)
                minutes != null -> out += piece.read(minutes)
                else -> out += piece
            }
        }
        return digitsAsWritten(listedWords(potentialEru(out)))
    }

    private fun Piece.mistakenTariVerb() = kind == "動詞" && surface.endsWith('ん') && base.last() !in "むぶぬ"

    /**
     * A kana stem split as nouns, or as another verb and its ending, つか + ん in つかんだり, can still be the voiced form
     * of a known verb, つかむ.
     */
    private fun voicedTariStem(pieces: List<Piece>): Pair<Int, String>? {
        if (pieces.lastOrNull()?.surface?.endsWith('ん') != true || pieces.last().kind == "動詞") return null
        val suffix = pieces.takeLastWhile { piece -> piece.surface.all { it in 'ぁ'..'ん' } }.ifEmpty { return null }
        for (from in suffix.indices) {
            val stem = suffix.drop(from).joinToString("") { it.surface }
            if (stem.length < 2) continue
            val candidates = "むぶぬ".mapNotNull { ending ->
                val base = stem.dropLast(1) + ending
                // IPADIC writes 死ぬ in kanji and splits its spelling in kana as し + ぬ.
                val written = if (base == "しぬ") "死ぬ" else base
                val verb = tokenizer.knownWord(written)
                val cost = verb?.takeIf { it.partOfSpeechLevel1 == "動詞" && it.reading?.let(::hiragana) == base }
                    ?.let { tokenizer.knownWordCost(written, it) }
                cost?.let { base to it }
            }
            // IPADIC lists no two of these verbs at one cost: of the stems of its kana verbs in む, ぶ or ぬ, nine take
            // two of them, あむ or あぶ, いたむ or いたぶ, and each at a cost of its own. So the cheaper is the verb.
            val verb = candidates.minByOrNull { it.second } ?: continue
            return suffix.size - from to verb.first
        }
        return null
    }

    /**
     * Before そう, たい or ます, a noun and a particle can stand for two verbs. In 溺れ死にたい, read 溺れ死 and に
     * as 溺れ and 死に. Only a verb stem can take たい or ます.
     */
    private fun inflectedCompound(before: Piece, ending: Piece, after: Piece?): Piece? {
        if (before.kind != "名詞" || !isHan(before.surface.last()) || ending.kind !in GRAMMAR) return null
        val stemOnly = after.takesCompoundStem()
        if (after?.surface != "そう" && !stemOnly) return null
        val left = tokenizer.knownWord(before.surface.dropLast(1)) ?: return null
        val right = tokenizer.knownWord(before.surface.takeLast(1) + ending.surface) ?: return null
        if (left.partOfSpeechLevel1 != "動詞" || right.partOfSpeechLevel1 != "動詞") return null
        if (stemOnly && right.conjugationForm != "連用形") return null
        val kana = listOf(left.reading, right.reading).takeIf { parts -> parts.all { it != null && it != "*" } } ?: return null
        return Piece(before.surface + ending.surface, kana.joinToString("") { hiragana(it) }, "動詞", "自立", reader = Reader.RULES)
    }

    private fun Piece?.takesCompoundStem() = this?.kind == "助動詞" && (base == "たい" || base == "ます")

    /**
     * How a [number] and the counter [piece] after it read, when the number runs into it: いち, はち and
     * じゅう before k, s, t or h, いっかい, はっさい, じゅっぽん; ろく and ひゃく before k or h, ろっかい, ひゃっぽん.
     * Null when it doesn't, or the piece is no counter but one kanji of another number, 十三.
     */
    private fun counted(number: Piece, piece: Piece): String? {
        if (number.subkind !in NUMBERS || !piece.counts()) return null
        return ranInto(number.kana, piece.surface, piece.kana)
    }

    /**
     * Whether [piece], a suffix of one kanji said with a voice, 日 as び or 星 as ぼし, stands after [last] with no word
     * to be the second half of: one the dictionary takes for a name or an adverb in kana, いつか日 and いつの日, or how
     * many times, 一度星 and いちど星 (a number and 度, or its kana). Then the suffix is the noun it is alone, ひ and ほし.
     */
    private fun standsApart(last: Piece, piece: Piece): Boolean {
        if (piece.subkind != "接尾" || piece.surface.singleOrNull()?.let(::isHan) != true || piece.kana.first() !in VOICED) return false
        val timesWord = (last.subkind == "接尾" && last.surface == "度") || (last.surface.all(::isSaid) && last.kana in TIMES)
        return timesWord || (last.subkind in setOf("副詞可能", "固有名詞") && last.surface.all(::isSaid))
    }

    /** How many times, said in kana: いちど, なんど. */
    private val TIMES = listOf("いち", "に", "さん", "よん", "ご", "ろく", "なな", "はち", "きゅう", "じゅう", "なん", "いく").map { it + "ど" }.toSet()

    /** Nouns said with a voice after a number and its counter, as the second half of a word: 千本桜, 二枚刃. */
    private val COUNTED_VOICED = setOf("桜", "刃")

    /** Whether [last] is a counter after a number, one kanji after [before], 本 after 百, or a number's kanji and a counter in one word, 千本. */
    private fun endsInCount(last: Piece, before: Piece?): Boolean {
        val numerals = "一二三四五六七八九十百千何"
        if (last.surface.length == 1) return last.counts() && before?.subkind in NUMBERS
        return last.surface.dropLast(1).all { it in numerals } && isHan(last.surface.last()) && last.surface.last() !in numerals
    }

    /** [kana] with its first kana said with a voice: さくら as ざくら, は as ば. */
    private fun voiced(kana: String): String = VOICING[kana.first()]?.let { it + kana.drop(1) } ?: kana

    private val VOICING = "かがきぎくぐけげこごさざしじすずせぜそぞただちぢつづてでとどはばひびふぶへべほぼ".chunked(2).associate { it[0] to it[1] }

    /**
     * How a number read [number] sounds with the counter [counter], read [kana], when they run together:
     * いっかい and ろっぽん, as [counted] says; and after ん, 三本 さんぼん, 何階 なんがい, 四分 よんぷん.
     */
    private fun ranInto(number: String, counter: String, kana: String): String? {
        val first = kana.firstOrNull()?.takeIf { it in RUN_INTO } ?: return null
        val stem = when {
            number == "いち" || number == "はち" || number.endsWith("じゅう") -> number.dropLast(1)
            number.endsWith("く") && first in "かきくけこはひふへほ" -> number.dropLast(1)
            else -> return afterN(number, counter, kana)
        }
        return stem + "っ" + plosive(kana)
    }

    /**
     * Minutes, 分 or 分間 read ふん, after a [number] in digits, as the word the number ends on runs into them, by the
     * rule for kanji: 30分 さんじゅっぷん, 100分 ひゃっぷん, 12分 じゅうにふん. The digits stay as written, so only the
     * minutes' own kana change, ぷん. Past a decimal point, 1.10, a number is said a digit at a time, いってんいちぜろ.
     * Null when [piece] is no such minutes or they don't change.
     */
    private fun minutesAfterDigits(number: Piece, piece: Piece): String? {
        if (piece.surface !in MINUTE_WORDS || !piece.kana.startsWith("ふん")) return null
        val digits = numberOf(number.surface) ?: return null
        val said = lastSaid(digits.substringAfter('.'), '.' in digits) ?: return null
        return ranInto(said, "分", piece.kana)?.takeLast(piece.kana.length)
    }

    /** A number piece in half width, without grouping commas. Only [groupedNumbersJoined] puts commas in a number. */
    private fun numberOf(written: String): String? {
        if (!written.first().isDigit() || !written.last().isDigit()) return null
        return buildString {
            for (c in written) when {
                c.isDigit() -> append('0' + c.digitToInt())
                c in POINTS -> append('.')
                c !in COMMAS -> return null
            }
        }
    }

    /**
     * [pieces] with 分の after a number in digits, which the dictionaries take for a fraction, ぶんの, cut into minutes, 分
     * ふん, and の, where a word follows that is no number: 10分の休み is ten minutes' rest. A suffix after it, as the
     * fraction had it, is read as the word it is alone, 10分の道 みち, not どう. Before a number, in digits, kanji or
     * kana, 3分の2, 4分の3拍子, 3分のいち, 3分の何, it's a fraction; where the line or the phrase ends after の, at a
     * mark, it can't be told, and stays as the dictionaries read it.
     */
    private fun minutesBeforeNo(pieces: List<Piece>): List<Piece> {
        val minutes = pieces.indices.filter { minutesAt(pieces, it) }.toSet()
        return pieces.indices.flatMap { at ->
            val piece = pieces[at]
            val after = at - 1 in minutes
            val noun = when {
                after && piece.surface == "間" -> "あいだ"
                after && piece.subkind == "接尾" -> alone(piece.surface)
                else -> null
            }
            when {
                at in minutes -> listOf(
                    Piece("分", "ふん", "名詞", "接尾", reader = Reader.RULES),
                    Piece("の", "の", "助詞", "連体化", end = piece.end, reader = Reader.RULES)
                )
                noun != null -> listOf(Piece(piece.surface, noun, "名詞", "一般", end = piece.end, reader = Reader.RULES))
                else -> listOf(piece)
            }
        }
    }

    /** Before a numeral or a pause, 分の can still be a fraction. */
    private fun minutesAt(pieces: List<Piece>, at: Int): Boolean {
        val piece = pieces[at]
        // Only IPADIC keeps 分の in one piece, and always as ぶんの.
        if (at == 0 || piece.surface != "分の" || numberOf(pieces[at - 1].surface) == null) return false
        val next = pieces.subList(at + 1, pieces.size).firstOrNull { it.surface.isNotBlank() } ?: return false
        val first = next.surface.first()
        return isHan(first) && first !in KANJI_NUMERALS || inKatakana(next)
    }

    /** Kanji that say a number, or ask for one: what comes after 分の in a fraction, 3分の二, 3分の何. */
    private const val KANJI_NUMERALS = "〇一二三四五六七八九十百千万億兆零何幾"

    /**
     * [pieces] with a number in digits with a point between them, 1234.5 or 1．5, as one number, as written half width: the
     * dictionaries cut it at the point, 1234, . and 5, and read the 5 with the counter after it, 5円 ごえん. A point that
     * isn't between digits, a line's end, 1234. alone, or .5, stays as they cut it.
     */
    private fun decimalNumbers(pieces: List<Piece>): List<Piece> = buildList {
        var at = 0
        while (at < pieces.size) {
            val whole = pieces[at]
            val point = pieces.getOrNull(at + 1)?.let { it.surface.singleOrNull() }
            val part = pieces.getOrNull(at + 2)?.surface
            val decimal = point != null && point in POINTS && part != null && part.all { it in PLAIN_DIGITS }
            if (decimal && numberOf(whole.surface) != null) {
                val surface = whole.surface + point + part
                val kana = surface.map { if (it.isDigit()) '0' + it.digitToInt() else if (it in COMMAS) ',' else it }.joinToString("")
                add(Piece(surface, kana, "名詞", "数", reader = Reader.RULES))
                at += 3
            } else add(pieces[at++])
        }
    }

    /**
     * [pieces] with a lone digit before a counter written as a digit again, as a longer number is, 30分 30ぷん: it's read as
     * its kanji so the counter after it sounds right, 1分 いっぷん, but where the number is said as the digit alone is, いち,
     * or run into the counter, いっ, the digit says it, and the counter keeps its own kana, 1分 1ぷん, 5分 5ふん, 6月 6がつ.
     * Where the counter makes the number another word, 1つ ひとつ, 2人 ふたり, 4日 よっか, the word stays.
     */
    private fun digitsAsWritten(pieces: List<Piece>): List<Piece> = pieces.indices.flatMap { at ->
        val piece = pieces[at]
        if (piece.surface.first() !in PLAIN_DIGITS || piece.base == "1日中") return@flatMap listOf(piece)
        val counter = piece.surface.drop(1).ifEmpty { pieces.getOrNull(at + 1)?.surface.orEmpty() }
        if (!isKanjiAt(counter, 0)) return@flatMap listOf(piece)
        val digit = piece.surface.first().digitToInt()
        val name = DIGIT_NAMES[digit]
        // Only いち, はち and ろく run into a counter, いっぷん, as ranInto has it: よっか, 4日, is a word of its own.
        val runInto = if (name.last() in "ちく") name.dropLast(1) + "っ" else null
        val said = listOfNotNull(name, runInto).firstOrNull { piece.kana.startsWith(it) }
        if (said == null) listOf(piece) else listOfNotNull(
            Piece(piece.surface.take(1), digit.toString(), "名詞", "数", reader = Reader.RULES),
            piece.surface.drop(1).ifEmpty { null }?.let { Piece(it, piece.kana.drop(said.length), "名詞", "接尾", reader = Reader.RULES) }
        )
    }

    /**
     * The word [digits] end on when said: 30 さんじゅう on じゅう, 1000 on せん, 20000 on まん, 0 on ぜろ; as [decimal]
     * digits, said one at a time, on the last one, 10 いちぜろ on ぜろ. Null from 兆 up, which no rule changes.
     */
    private fun lastSaid(digits: String, decimal: Boolean): String? {
        val place = digits.reversed().indexOfFirst { it != '0' }
        return if (decimal || place <= 0) DIGIT_NAMES[digits.last() - '0'] else PLACES.getOrNull(place)
    }

    private val DIGIT_NAMES = listOf("ぜろ", "いち", "に", "さん", "よん", "ご", "ろく", "なな", "はち", "きゅう")

    /** What each place of a number is said as, from the tens: じゅう, ひゃく, せん, then まん and おく for four places each. */
    private val PLACES = listOf("", "じゅう", "ひゃく", "せん") + List(4) { "まん" } + List(4) { "おく" }

    /** Minutes, as the dictionaries cut them after a number: 30分, 30分間. */
    private val MINUTE_WORDS = setOf("分", "分間")

    /** Keep a number and its counter one word even when the dictionary split the number, 二 十 四 時. */
    private fun MutableList<Piece>.joinCount(counter: Piece, reading: String) {
        val last = removeAt(lastIndex)
        val prefix = takeLastWhile { it.subkind in NUMBERS }
        subList(size - prefix.size, size).clear()
        val number = prefix.joinToString("") { it.surface } + last.surface
        val kana = prefix.joinToString("") { it.kana } + reading
        val base = (numberOf(number) ?: number) + counter.surface
        // ようか is said yooka and typed youka.
        add(Piece(number + counter.surface, kana, "名詞", "一般", base, spoken = longVowels(kana), reader = Reader.RULES))
    }

    /**
     * How a [number] and the counter [piece] after it sound, where the counter changes the word the number ends on, as
     * [SAID_BEFORE] has it: よん before 時, 人 and 年 is よ, 四時 よじ, 14人 じゅうよにん. Days, 日 read にち, have words of
     * their own, [DAYS], 二日 ふつか and 20日 はつか, and any number ending in four is よっか, 24日 にじゅうよっか; one day is
     * ついたち only where the line gives a date. See [firstDay].
     */
    private fun List<Piece>.saidBefore(number: Piece, piece: Piece, next: Piece?): String? {
        if (number.subkind !in NUMBERS) return null
        // Spell out the number only for a counter that can change its sound.
        val first = piece.surface.first()
        val changes = SAID_BEFORE[first]
        if (changes == null && (first != '日' || !piece.kana.startsWith("にち"))) return null
        if (!piece.counts()) return null
        val said = saidNumber(number.kana.replace(",", "")) ?: number.kana
        if (changes == null) return days(said, piece, next)?.plus(piece.kana.drop(2))
        val change = changes.entries.firstOrNull { said.endsWith(it.key) } ?: return null
        return said.dropLast(change.key.length) + change.value + piece.kana
    }

    /** 十三日 ends in three, but never takes the reading of 三日 alone. JMdict can still read 十四日 and 二十日 whole. */
    private fun List<Piece>.days(said: String, piece: Piece, next: Piece?): String? {
        val before = getOrNull(lastIndex - 1)
        val compound = before?.subkind in NUMBERS
        val afterTen = before != null && before.surface.endsWith("十")
        if (said.endsWith("じゅうなな") || afterTen && said == "なな") return said.dropLast(2) + "しちにち"
        if (said.endsWith("じゅうきゅう") || afterTen && said == "きゅう") return said.dropLast(3) + "くにち"
        if (compound) return null
        if (said == "いち" && piece.surface == "日") return firstDay(before, next)
        return DAYS[said] ?: said.takeIf { it.endsWith("よん") }?.let { it.dropLast(2) + "よっか" }
    }

    /**
     * A month may name the date through の, as in 今月の1日. 2025年の1日 and 水曜日の1日 could just as well
     * be a day in that year or on a Wednesday. Even 1日に at the start of a line can mean "per day".
     * Keep いちにち unless this line names the month or dates an event. Only the noun 付け dates it,
     * as in 1日付け, while 1日付けて can ask someone to wear something for a day.
     */
    private fun List<Piece>.firstDay(before: Piece?, next: Piece?): String? {
        val month = if (before?.surface == "の") getOrNull(lastIndex - 2) else before
        val dated = next?.kind == "名詞" && next.surface in DATE_CUES
        return "ついたち".takeIf { monthBefore(month) || dated }
    }

    private val ONE_DAY = setOf("1日", "１日", "一日")
    private val DATE_CUES = setOf("付", "付け", "生まれ", "未明", "早朝", "午前", "正午", "午後")

    private val ONE = setOf("1", "１")

    /** Whether [piece], before a day, names its month: one counted, 五月 or 何月, or one that's this or every month, 今月 or 毎月. */
    private fun monthBefore(piece: Piece?) = piece != null && (piece.kana.endsWith("がつ") || piece.surface in MONTHS)

    private val MONTHS = setOf("毎月", "今月", "来月", "先月")

    /**
     * [digits], a number of two to four, as it's said: 14 じゅうよん, 2024 にせんにじゅうよん, 3800 さんぜんはっぴゃく. Null for
     * anything else, a number starting with 0 or one of five places or more, which stays as written.
     */
    private fun saidNumber(digits: String): String? {
        if (digits.length !in 2..4 || digits.any { it !in DIGITS } || digits.first() == '0') return null
        return digits.mapIndexed { at, digit -> placeSaid(digit - '0', digits.length - 1 - at) }.joinToString("")
    }

    /** A [digit] at its [place], counted from the ones: 0 says nothing, 1 is the place alone, じゅう, and 3 before ひゃく is さんびゃく. */
    private fun placeSaid(digit: Int, place: Int): String = when {
        digit == 0 -> ""
        place == 0 -> DIGIT_NAMES[digit]
        digit == 1 -> PLACES[place]
        else -> {
            val name = DIGIT_NAMES[digit]
            val unit = PLACES[place]
            val changed = hundreds(name, unit)
            if (changed == null) name + unit else changed.first + changed.second
        }
    }

    /** How the word a number ends on is said before a counter, where it isn't as alone: 四時 よじ, 七時 しちじ, 九時 くじ, 四人 よにん, 四年 よねん. */
    private val SAID_BEFORE = mapOf(
        '時' to mapOf("よん" to "よ", "なな" to "しち", "きゅう" to "く"),
        '人' to mapOf("よん" to "よ"),
        '年' to mapOf("よん" to "よ")
    )

    /** Days, said with a word of their own after these numbers, as the day of a month and as so many days alike. */
    private val DAYS = mapOf(
        "に" to "ふつか", "さん" to "みっか", "ご" to "いつか", "ろく" to "むいか", "なな" to "なのか", "はち" to "ようか",
        "きゅう" to "ここのか", "じゅう" to "とおか", "にじゅう" to "はつか"
    )

    /** [ranInto] after ん: 分 is ぷん after any, the other counters in [AFTER_N] change only after さん and なん. */
    private fun afterN(number: String, counter: String, kana: String): String? {
        val start = AFTER_N[counter.first()] ?: return null
        val changes = if (counter.first() == '分') number.endsWith("ん") else number.endsWith("さん") || number.endsWith("なん")
        return if (changes) number + start + kana.drop(1) else null
    }

    /**
     * 二分 and 十分, as the dictionary reads them, are a half and enough, にぶん and じゅうぶん. Before 後, 前,
     * 間 or 半 they're minutes: 二分後 にふんご, 十分前 じゅっぷんまえ. 何分, なにぶん, is how many: 何 counts as なん, 何分前
     * なんぷんまえ, as before any counter. Null when [piece] is no such word.
     */
    private fun minutes(piece: Piece, next: Piece?): String? {
        if (next?.surface !in AFTER_MINUTES || !piece.surface.endsWith('分') || !piece.kana.endsWith("ぶん")) return null
        if (piece.surface.length < 2 || !piece.surface.dropLast(1).all { it in "一二三四五六七八九十百何" }) return null
        val number = piece.kana.dropLast(2).let { if (it == "なに") "なん" else it }
        return ranInto(number, "分", "ふん") ?: (number + "ふん")
    }

    /**
     * [piece] read as the classical verb the kana written after its kanji make it, 晴る and 流る: the
     * dictionary reads the kanji as the modern word, はれ and ながれ, but the line ends it with る, as
     * 晴るる空, so the kanji are は and なが. Null when the kana after it don't make one, or JMdict has the modern verb
     * written so, 洒落る しゃれる, whose れ is in its kanji: IPADIC reads 流る and 洒落る alike.
     */
    private fun classical(piece: Piece, next: Piece?): String? {
        val kanji = piece.surface.takeWhile(::isHan)
        val ending = piece.surface.drop(kanji.length)
        if (kanji.isEmpty() || ending.any { !isKana(it) } || !piece.kana.endsWith(hiragana(ending))) return null
        if (jmdict[piece.base]?.endsWith("れる") == true) return null
        val over = piece.kana.dropLast(ending.length)
        val after = ending.ifEmpty { next?.surface.orEmpty() }.firstOrNull()
        return if (over.length > 1 && over.last() == 'れ' && after == 'る') over.dropLast(1) + hiragana(ending) else null
    }

    /**
     * Words of two kanji or more, and single-kanji る forms, that JMdict reads one way only and the phone reads
     * another, 体中 からだじゅう for からだちゅう, kept in [LISTED]: made by `scripts/readingsaudit`, see
     * CONTRIBUTING.md. Read once, as [jmdict], when a line first needs them, whatever threads ask at once; null to read them
     * again, empty to read without them.
     */
    @Volatile
    internal var listed: Map<String, String>? = null

    internal val jmdict: Map<String, String>
        get() = listed ?: synchronized(tables) { listed ?: readListed().also { listed = it } }

    private const val LISTED = "/com/astrovm/crosstune/jmdict-readings.txt"

    private fun readListed(): Map<String, String> = checkNotNull(Readings::class.java.getResourceAsStream(LISTED)).bufferedReader().useLines { lines ->
        lines.filterNot { it.startsWith('#') }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
    }

    /**
     * [pieces] with the readings from [jmdict] where the pieces next to each other
     * make one: 体 and 中 are 体中, からだじゅう, and 一番 and 星 are 一番星, いちばんぼし. A verb is
     * looked up as the dictionary writes it, 肉付く for 肉付いた. Only whole pieces, so 一人舞 is not taken
     * out of 一人舞う; never starting or ending in a particle, so 今日は stays きょうは; and never one piece
     * alone when the dictionary knows it, as 上野 うえの, which JMdict has only as こうずけ. An unread kanji followed by
     * る or るる can use its one JMdict reading. Never take a number that starts a longer word, 一重 of 一重項;
     * see [numberGoesOn]; nor one that ends a longer number, 三日 of 十三日; see [numberGoesBefore].
     */
    private fun listedWords(pieces: List<Piece>): List<Piece> {
        val table = jmdict
        if (table.isEmpty()) return pieces
        val out = mutableListOf<Piece>()
        var at = 0
        while (at < pieces.size) {
            val found = (minOf(LISTED_PIECES, pieces.size - at) downTo 1).firstNotNullOfOrNull { count ->
                listedAs(pieces.subList(at, at + count), table)?.takeUnless { numberGoesOn(pieces, at, count) || numberGoesBefore(pieces, at) }?.let { count to it }
            }
            if (found == null) out += pieces[at++] else {
                out += found.second
                at += found.first
            }
        }
        return out
    }

    /**
     * A number keeps the following digit or day counter. JMdict's 三日 in 十三日 would give じゅうみっか
     * instead of じゅうさんにち. Its 日限り in 1日限り would read ひぎり instead of にちかぎり.
     */
    private fun numberGoesBefore(pieces: List<Piece>, at: Int) =
        (pieces[at].subkind in NUMBERS || pieces[at].surface == "日") && pieces.getOrNull(at - 1)?.subkind in NUMBERS

    /**
     * Whether the [count] pieces at [at] start with a number and go on into a noun in kanji: then they're the start of a longer
     * word, 一重 of 一重項 いちじゅうこう or 二五 of 二五進法, which JMdict's 一重 ひとえ and the dictionary's 二十五 don't read.
     * Kana end a word, 一重の, and so does a verb, 三尺下がって. A word that starts with no number goes on as JMdict reads it, 保湿剤.
     */
    private fun numberGoesOn(pieces: List<Piece>, at: Int, count: Int): Boolean {
        val next = pieces.getOrNull(at + count) ?: return false
        return pieces[at].subkind in NUMBERS && isHan(pieces[at + count - 1].surface.last()) && isHan(next.surface.first()) && next.kind !in INFLECTED
    }

    /**
     * The one piece [word] makes as a word in [table], when it's there and read otherwise than its pieces.
     * Only the last piece may be a verb or an adjective: one before goes on into the next word, 溺れ in
     * 溺れ死にそう, not into a noun JMdict lists, 溺れ死に おぼれじに.
     */
    private fun listedAs(word: List<Piece>, table: Map<String, String>): Piece? {
        val last = word.last()
        val runsOn = word.dropLast(1).none { it.kind in GRAMMAR || it.kind in INFLECTED }
        if (!isHan(word[0].surface[0]) || !runsOn) return null
        val surface = word.joinToString("") { it.surface }
        // IPADIC already reads 溺れ死 as おぼれじに before に. When JMdict gives the whole word 溺れ死に that
        // same reading, keep it together so the last kana is read only once.
        val readTwice = table[surface]?.takeIf { word.size > 1 && it == word[0].kana }
        if (readTwice != null) return Piece(surface, readTwice, word[0].kind, word[0].subkind, reader = Reader.JMDICT)
        val unreadRu = word.any { it.unknown } && surface.drop(1) in setOf("る", "るる")
        if (!listedShape(word, surface, unreadRu)) return null
        val kana = table[surface] ?: conjugated(word, table) ?: return null
        if (kana == word.joinToString("") { it.kana }) return null
        val kind = if (unreadRu) "動詞" else last.kind
        val subkind = if (unreadRu) "自立" else last.subkind
        return Piece(surface, kana, kind, subkind, reader = Reader.JMDICT)
    }

    private fun listedShape(word: List<Piece>, surface: String, unreadRu: Boolean): Boolean =
        unreadRu || (word.last().kind !in GRAMMAR && word.size > 1 && surface.count(::isHan) >= 2)

    /**
     * How [word] reads when its last piece is a verb or an adjective JMdict has in its dictionary form:
     * 肉付い as 肉付く, にくづく, so にくづい. It's looked up as written, with the dictionary form's ending.
     */
    private fun conjugated(word: List<Piece>, table: Map<String, String>): String? {
        val last = word.last()
        if (last.kind !in INFLECTED) return null
        val ending = last.surface.takeLastWhile(::isKana)
        val listedEnding = last.base.takeLastWhile(::isKana)
        val written = word.dropLast(1).joinToString("") { it.surface } + last.surface.dropLast(ending.length)
        val kana = table[written + listedEnding] ?: return null
        return if (kana.endsWith(hiragana(listedEnding))) kana.dropLast(listedEnding.length) + hiragana(ending) else null
    }

    private val INFLECTED = setOf("動詞", "形容詞")

    /** The most pieces a word JMdict lists is looked for in: 水車 小屋, 一言 一句. */
    private const val LISTED_PIECES = 5

    /** How a number read [number] and 百 or 千 after it, read [hundred], sound together: さんびゃく, ろっぴゃく, はっせん, なんぜん. */
    private fun hundreds(number: String, hundred: String): Pair<String, String>? = when {
        number.endsWith("さん") || number.endsWith("なん") -> when (hundred) {
            "ひゃく" -> number to "びゃく"
            "せん" -> number to "ぜん"
            else -> null
        }
        (number == "ろく" || number == "はち") && hundred == "ひゃく" -> number.dropLast(1) + "っ" to "ぴゃく"
        number == "はち" && hundred == "せん" -> "はっ" to "せん"
        else -> null
    }

    /** How [kanji] read as a word on their own, when the dictionary has them as one. */
    private fun alone(kanji: String): String? = tokenizer.tokenize(kanji).singleOrNull()?.takeIf { it.partOfSpeechLevel2 != "接尾" }?.reading?.takeIf { it != "*" }?.let(::hiragana)

    /** Whether 君 after [piece] follows a name: one the dictionary knows, or one in katakana. */
    private fun namedBy(piece: Piece) = piece.subkind == "固有名詞" || inKatakana(piece)

    /** Whether [piece] is all katakana, long marks and all, as ダンサー. */
    private fun inKatakana(piece: Piece) = joinedKana(piece.surface, attach = true).all { it in 'ァ'..'ヺ' || it == 'ー' }

    /** Whether [stem], an adjective's stem of kanji and し, goes on with て or た in [next], as only a verb can. */
    private fun stemOfVerb(stem: Piece, next: Piece) = stem.kind == "形容詞" && stem.surface.length > 1 && stem.surface.last() == 'し' &&
        stem.surface.dropLast(1).all(::isHan) && next.surface.first() in "てた"

    /**
     * Whether this counts the number before it: one kanji, 回 or 本, or a suffix the dictionary has
     * as one word, 週間 or ヶ月. 色 does not: 十色 is ten colours, and the number must not run into しょく.
     */
    private fun Piece.counts(): Boolean {
        if (surface == "色") return false
        if (subkind in NUMBERS) return false
        if (surface.length == 1) return isHan(surface[0])
        return subkind == "接尾" && (isHan(surface[0]) || surface[0] in "ヶヵケ") && surface.drop(1).all(::isHan)
    }

    /** [kana] with an h as p, ほ as ぽ, as it is after a sound run into. */
    private fun plosive(kana: String) = if (kana.first() in "はひふへほ") (kana.first() + 2) + kana.drop(1) else kana

    /** Whether 側 after [piece] is a side of it: after kanji or katakana, 反対側 and サーバー側, or a way, こっち側. */
    private fun sideOf(piece: Piece) = piece.surface in SIDES || endsInKanjiOrKatakana(piece)

    /** Whether [piece] ends in kanji or katakana, as the first half of a compound does: 反対, サーバー, 日の丸. */
    private fun endsInKanjiOrKatakana(piece: Piece) = joinedKana(piece.surface, attach = true).last().let { isHan(it) || it in 'ァ'..'ヺ' || it == 'ー' }

    private val NUMBERS = setOf("数", "数詞")
    private const val RUN_INTO = "かきくけこさしすせそたちつてとはひふへほ"

    /** Counters said with a voice, or a p, after ん, by the kana they start with then: 三本 さんぼん, 三匹 さんびき, 三分 さんぷん. */
    private val AFTER_N = mapOf(
        '本' to "ぼ", '杯' to "ば", '匹' to "び", '階' to "が", '軒' to "げ", '足' to "ぞ", '歩' to "ぽ", '泊' to "ぱ", '発' to "ぱ", '分' to "ぷ"
    )

    /** What 分 is a tenth of, after a number after it: 寸 in 四寸四分, 割 in 五割五分. */
    private const val TENTHS = "寸割"

    /** What minutes come before: 二分後, 十分前, 三分間, 五分半. */
    private val AFTER_MINUTES = setOf("後", "前", "間", "半", "以内")
    private val SIDES = setOf("こっち", "そっち", "あっち", "どっち", "こちら", "そちら", "あちら", "どちら", "向こう")

    private val TOGETHER = mapOf("一人" to "ひとり", "二人" to "ふたり", "一口" to "ひとくち")

    /**
     * Words both dictionaries read as one field says them, where people say them another way: 頭蓋 is とうがい in
     * medicine, but ずがい alone, as in 頭蓋骨, 頭蓋内 and 頭蓋外, and JMdict gives ずがい first.
     */
    private val SAID_ELSEWHERE = mapOf("頭蓋" to ("とうがい" to "ずがい"))

    /**
     * [read] with [fixes] made: each kanji takes its new reading, on the line and in its kana and
     * romaji. One that changes nothing, or names a kanji the line hasn't, is left out.
     */
    fun corrected(read: List<LineReading>, fixes: List<ReadingFix>): List<LineReading> = read.mapIndexed { index, line ->
        val parts = sungParts(line.parts, fixes.filter { it.line == index })
        if (parts == line.parts) line else readAs(parts)
    }

    /** A fix's kanji where they are in the line, from [start] to [end], and the parts of ours it covers, [first] to [last]. */
    private class Sung(val start: Int, val end: Int, val fix: ReadingFix, val first: Int, val last: Int)

    /**
     * [parts] with [fixes] made where their kanji are in the line, whether ours split them alike or
     * not: a fix may join two of ours, 闇 and 間 as 闇間 やみま, or a few may split one, 身体中 as
     * 身体 からだ and 中 じゅう, which is only done when they read all of it.
     */
    private fun sungParts(parts: List<Ruby>, fixes: List<ReadingFix>): List<Ruby> {
        val line = parts.joinToString("") { it.text }
        val split = splitPlain(parts, line, fixes)
        val starts = split.runningFold(0) { at, part -> at + part.text.length }
        return readSung(line, split, starts, whereSung(line, split, starts, fixes)).let { if (it == split) parts else joined(it) }
    }

    /** Each fix where its kanji are next in [line], then the same kanji again when ours read them alike. */
    private fun whereSung(line: String, parts: List<Ruby>, starts: List<Int>, fixes: List<ReadingFix>): List<Sung> {
        val sung = whereKept(line, starts, fixes).toMutableList()
        // A copy: fixes added here are the same kanji, not a new word to copy again.
        for (first in sung.toList().distinctBy { it.fix.kanji }) {
            sung += findKanji(line, first.fix.kanji)
                .filter { free(sung, it, first.fix.kanji.length) }
                .map { sungAt(starts, it, first.fix) }
                .filter { readOver(parts, it) == readOver(parts, first) }
        }
        return sung
    }

    /** Each fix where its kanji are next in [line] that no other fix took. */
    private fun whereKept(line: String, starts: List<Int>, fixes: List<ReadingFix>): List<Sung> {
        val sung = mutableListOf<Sung>()
        for (fix in fixes) {
            if (fix.kanji.isEmpty()) continue
            val at = findKanji(line, fix.kanji).firstOrNull { free(sung, it, fix.kanji.length) } ?: continue
            sung += sungAt(starts, at, fix)
        }
        return sung
    }

    /** A fix [kept] for one stretch of a line, [start] to [end]. */
    class Kept(val start: Int, val end: Int, val fix: ReadingFix)

    /**
     * [line] with [fixes], answers kept for it and not asked again, made each at the one place it was kept for: one that
     * names a word again takes the next place that word stands, never one an earlier fix took, and is never copied to
     * another that ours read alike. Made where our parts split the line at both ends of the stretch, joined into one part
     * when they cover more than one. Where it cuts through the middle of one of ours, that part is left as ours read it
     * when it already holds the fix's reading at the fix's place, see [holds]; otherwise it is not made, and given back.
     */
    fun correctedWhereKept(line: LineReading, fixes: List<ReadingFix>): Pair<LineReading, List<Kept>> {
        val text = line.parts.joinToString("") { it.text }
        val parts = splitPlain(line.parts, text, fixes)
        val starts = parts.runningFold(0) { at, part -> at + part.text.length }
        val (whole, cut) = whereKept(text, starts, fixes).partition { starts[it.first] == it.start && starts[it.last + 1] == it.end }
        val out = parts.map { listOf(it) }.toMutableList()
        coverWhole(text, parts, out, whole)
        val made = out.flatten().let { if (it == parts) line.parts else joined(it) }
        return (if (made == line.parts) line else readAs(made)) to cut.filterNot { holds(parts, starts, it) }.map { Kept(it.start, it.end, it.fix) }
    }

    /**
     * Whether the one part of ours that a fix cuts through already reads the fix's kanji as the fix says, at the place
     * they stand in it: 三本 さんぼん holds 本 ぼん. The place is found by laying the part's reading along its kanji and the
     * kana written among them, as [furigana] does, so it is known only at the start or the end of a run of kanji, where
     * the reading before or after the rest of the run is all that is left. In the middle of a run it can't be told where
     * one kanji's reading stops, and when the reading can't be laid at all, so it doesn't hold.
     */
    private fun holds(parts: List<Ruby>, starts: List<Int>, fix: Sung): Boolean {
        if (fix.first != fix.last) return false
        val part = parts[fix.first]
        val said = readingKana(fix.fix.reading)
        val from = fix.start - starts[fix.first]
        val to = fix.end - starts[fix.first]
        var at = 0
        for (piece in furigana(part.text, part.reading ?: return false)) {
            val end = at + piece.text.length
            if (from >= at && to <= end) {
                val reading = hiragana(piece.reading ?: return false)
                return when {
                    from == at && to == end -> reading == said
                    reading.length == said.length || !piece.text.all(::isHan) -> false
                    from == at -> reading.startsWith(said)
                    to == end -> reading.endsWith(said)
                    else -> false
                }
            }
            at = end
        }
        return false
    }

    /** Each place [kanji] stands in [line], found as it's asked for, so a fix placed meanwhile counts for the next. */
    private fun findKanji(line: String, kanji: String) =
        (0..line.length).asSequence().filter { line.startsWith(kanji, it) }

    /** Whether [at] for [length] letters is still free of a fix. */
    private fun free(sung: List<Sung>, at: Int, length: Int) = sung.none { it.start < at + length && at < it.end }

    /** A fix placed at [at] in the line, and which of our parts that stretch covers. */
    private fun sungAt(starts: List<Int>, at: Int, fix: ReadingFix) = Sung(
        at,
        at + fix.kanji.length,
        fix,
        starts.indexOfLast { it <= at },
        starts.indexOfFirst { it >= at + fix.kanji.length } - 1,
    )

    /** Our reading over the parts a fix covers. */
    private fun readOver(parts: List<Ruby>, fix: Sung) = parts.subList(fix.first, fix.last + 1).joinToString("") { it.reading ?: it.text }

    /** [parts] with the fixes [sung] laid on, whole parts first and then a part that fixes split. */
    private fun readSung(line: String, parts: List<Ruby>, starts: List<Int>, sung: List<Sung>): List<Ruby> {
        val out = parts.map { listOf(it) }.toMutableList()
        val whole = sung.filter { starts[it.first] == it.start && starts[it.last + 1] == it.end }
        coverWhole(line, parts, out, whole)
        for ((index, part) in parts.withIndex()) {
            if (part.text.none(::isHan) || whole.any { index in it.first..it.last }) continue
            val inside = sung.filter { it.first == index && it.last == index }.sortedBy { it.start }
            if (inside.isEmpty()) continue
            split(line, starts[index], starts[index + 1], inside)?.let { out[index] = digitsRead(it, part.reading) }
        }
        return out.flatten()
    }

    /** Ours a fix covers whole, or more than one: read as it says. */
    private fun coverWhole(line: String, parts: List<Ruby>, out: MutableList<List<Ruby>>, whole: List<Sung>) {
        for (fix in whole) {
            if (parts.subList(fix.first, fix.last + 1).none { part -> part.text.any(::isHan) }) continue
            val reading = sungReading(readOver(parts, fix), fix.fix.reading, line.substring(fix.end)) ?: continue
            out[fix.first] = laidOver(fix.fix.kanji, reading).map { if (it.reading == null) it else it.copy(by = fix.fix.by) }
            clearAfter(out, fix)
        }
    }

    /** The parts after the first that a fix covers are now part of that first one. */
    private fun clearAfter(out: MutableList<List<Ruby>>, fix: Sung) {
        for (i in fix.first + 1..fix.last) out[i] = emptyList()
    }

    /** [kana] over the kanji of [surface], or over all of it when it has kana among them its reading hasn't, 不本意な現状 read いま. */
    private fun laidOver(surface: String, kana: String): List<Ruby> =
        furigana(surface, kana).takeIf { laid -> laid.joinToString("") { hiragana(it.reading ?: it.text) } == hiragana(kana) } ?: listOf(Ruby(surface, kana))

    /**
     * [pieces] a fix split one of our parts into, read [reading], where it cut off the digits that start it, the 4 of 4時 よじ
     * when the song's words read 時 じ: [saidBefore] makes such parts, a number and its counter. The digits read what's left
     * of ours once the rest's readings are taken off its end, よ, as they aren't said as written. As they are, where the
     * rest's readings don't end ours, 時 read とき.
     */
    private fun digitsRead(pieces: List<Ruby>, reading: String?): List<Ruby> {
        val digits = pieces.first().takeIf { it.reading == null && numberOf(it.text) != null } ?: return pieces
        val rest = pieces.drop(1).joinToString("") { hiragana(it.reading ?: it.text) }
        if (reading == null || reading.length <= rest.length || !reading.endsWith(rest)) return pieces
        return listOf(Ruby(digits.text, reading.dropLast(rest.length))) + pieces.drop(1)
    }

    /** The line from [from] to [to], one of our parts, read as the fixes [inside] it say; null when they leave one of its kanji unread. */
    private fun split(line: String, from: Int, to: Int, inside: List<Sung>): List<Ruby>? {
        val pieces = mutableListOf<Ruby>()
        var at = from
        for (fix in inside) {
            val between = line.substring(at, fix.start)
            if (between.any(::isHan)) return null
            if (between.isNotEmpty()) pieces += Ruby(between)
            pieces += Ruby(fix.fix.kanji, readingKana(fix.fix.reading).takeIf { it.all(::isSaid) } ?: return null, fix.fix.by)
            at = fix.end
        }
        val rest = line.substring(at, to)
        return if (rest.any(::isHan)) null else pieces + listOfNotNull(rest.ifEmpty { null }?.let(::Ruby))
    }

    /**
     * The reading a fix gives kanji the dictionary read [old], when it's another: it may give the
     * kana written [after] the kanji too, ごし for 越 in 越し, or end in kana that only happen to come
     * next, いま for 今 in 今まで, so it's whichever is nearer the length the dictionary read.
     */
    private fun sungReading(old: String, reading: String, after: String): String? {
        val given = readingKana(reading)
        val kana = hiragana(after)
        val wanted = (listOf(given) + (given.length - 1 downTo 1).filter { kana.startsWith(given.substring(it)) }.map { given.substring(0, it) })
            .minBy { abs(it.length - old.length) }
        return wanted.takeUnless { it.isEmpty() || it == old || !it.all(::isSaid) }
    }

    /** A letter a reading may be: kana, or the mark that draws one out, as in イェーガー. */
    private fun isSaid(c: Char) = c in 'ぁ'..'ゟ' || c in 'ヷ'..'ヺ' || c == 'ー'

    /**
     * The line [parts] write, read as they say, in [script]: Japanese as [readAs] reads it; Chinese in pinyin, each part
     * as its reading says, or as Android reads it where it has none; the rest, with no readings on their parts, as Android
     * reads the line.
     */
    fun readAs(parts: List<Ruby>, script: Script): LineReading {
        if (script == Script.JAPANESE) return readAs(parts)
        val read = of(listOf(parts.joinToString("") { it.text }), script).single()
        // Words are only ever Chinese from Android 10 on, see scriptOf.
        if (read.parts == parts || script != Script.CHINESE || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return read.copy(parts = parts)
        // Each reading in its place, in Latin letters already, so Android writes out the rest around it as it does a line,
        // "。" as ".". It puts a space between a syllable and a letter next to it, "wǒ ài nǐ a", but none before "!".
        val given = buildString {
            parts.zipWithNext().forEach { (before, part) ->
                append(before.reading ?: before.text)
                if (spacedApart(before, part)) append(' ')
            }
            parts.lastOrNull()?.let { append(it.reading ?: it.text) }
        }
        // Not through of(), which leaves out a line in Latin letters already, as this one is.
        val said = chinese(given).romanized
        return LineReading(parts, said, said)
    }

    /** Whether Android writes a space between [before] and [part], read in Latin letters: a syllable and a letter next to it. */
    private fun spacedApart(before: Ruby, part: Ruby): Boolean {
        val syllableThenLetter = before.reading != null && part.text.firstOrNull()?.isLetter() == true
        return syllableThenLetter || part.reading != null && before.text.lastOrNull()?.isLetter() == true
    }

    /**
     * The line [parts] write, in kana and romaji, with each kanji read as they say: split into words
     * as any line is, so the romaji is too, 頭ん中 as atama n naka, not the dictionary's reading
     * with the new one pasted over it, where it can't be found in a word, atama nchuu.
     */
    fun readAs(parts: List<Ruby>): LineReading {
        val line = parts.joinToString("") { it.text }
        val reads = letterReadings(parts)
        val given = givenReadings(line)
        var from = 0
        val pieces = japanesePieces(line, given).map { piece ->
            val start = from.also { from += piece.surface.length }
            // Where each letter is in the line, past the readings it gives in brackets.
            val letters = piece.surface.indices.map { inLine(start + it, given) }
            // A word with no kanji, like 1つ, has no ruby to tell us how it sounds. Keep the line's reading, ひとつ.
            if (piece.surface.none(::isHan) && letters.all { reads[it] == null }) return@map piece
            val kana = hiragana(letters.indices.joinToString("") { reads[letters[it]] ?: piece.surface[it].toString() })
            val said = hiragana(letters.indices.joinToString("") { reads[letters[it]].let { r -> if (r != null) longVowels(r) else piece.surface[it].toString() } })
            if (kana == piece.kana) piece else piece.reading(kana, said)
        }
        return LineReading(
            parts,
            pieces.joinToString("") { it.kana },
            romanizedLine(pieces, typed = false),
            romanizedLine(pieces, typed = true)
        )
    }

    /** What each letter of the line [parts] write reads as: a kanji's reading on its first letter, nothing on the rest of it. */
    private fun letterReadings(parts: List<Ruby>): Array<String?> {
        val reads = arrayOfNulls<String>(parts.sumOf { it.text.length })
        var at = 0
        for (part in parts) {
            if (part.reading != null) part.text.indices.forEach { reads[at + it] = "" }
            if (part.reading != null && part.text.isNotEmpty()) reads[at] = readingKana(part.reading)
            at += part.text.length
        }
        return reads
    }

    /** Where the letter [at] of a line is in it as written, past the readings it gives in brackets, [given], before it. */
    private fun inLine(at: Int, given: List<Given>) = at + given.filter { it.end <= at }.sumOf { it.brackets.length }

    /** A kanji's [kana] as it's said, せんせい as せんせー and しょう as しょー: drawn out, as romaji shows it. */
    private fun longVowels(kana: String) = drawnOutE(kana).replace(LONG_OU, "$1ー")

    /**
     * The line in romaji, as it's said or [typed]. A verb with its endings is one word, e.g.
     * 分かった is wakatta rather than waka ta, while particles stand alone. Brackets and marks sit
     * against what they're beside.
     */
    private fun romanizedLine(pieces: List<Piece>, typed: Boolean): String {
        val index = pieces.withIndex().associate { (at, piece) -> piece to at }
        val line = StringBuilder()
        var pending = ""
        var before: Piece? = null
        for (word in grouped(pieces)) {
            val first = word.first()
            val text = word.joinToString("") { if (typed) it.typed else it.said }
            // A word that ends on っ doubles the consonant that starts the next, so they're one: いっ and しゅん are isshun.
            // Not across a space the line has, あっ あっ, nor before a vowel, あっあっ: there it only cuts the word short.
            val touching = before != null && index.getValue(before) == index.getValue(first) - 1
            // Join the seal to the act. On a keyboard ん before い still needs its apostrophe, kakunin'in.
            val seal = first.surface == "印" && first.kana == "いん" && first.reader == Reader.RULES
            val continues = touching && (first.drawsOut(before) || (typed && seal) || doublesConsonant(pending, text))
            if (before != null && !continues) {
                line.append(romaji(pending, typed))
                if (!seal) line.append(' ')
            }
            pending = if (continues) pending + text else text
            before = word.last()
        }
        return line.append(romaji(pending, typed)).toString().replace(WHITESPACE_RUN, " ").trim()
    }

    private val COMBINING = setOf('\u3099', '\u309a')

    // A vowel after a reading in brackets, or a repeated cry where each あ has its own combining mark.
    private fun Piece.drawsOut(before: Piece) =
        (reader == Reader.LYRICS && surface in DRAWN_E) || (before.strained() && strained())

    private fun Piece.strained() = surface.lastOrNull() in COMBINING && surface.dropLast(1).lastOrNull() == kana.lastOrNull()

    // A reading over several words can leave the following ones silent.
    private fun doublesConsonant(before: String, next: String) =
        before.lastOrNull()?.let { it in "っッ" } == true && next.firstOrNull()?.let(::isConsonant) == true

    /** Kana that start with a consonant, which a small っ before them doubles: not a vowel, ん, ー, a mark that repeats a kana, or a small kana. */
    private fun isConsonant(kana: Char) = isKana(kana) && kana !in "あいうえおアイウエオゐゑヰヱんンー・ゝゞヽヾぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮ"

    /** Both dictionaries can take でし + て for the copula in あとでして, where it is really で + して. */
    private fun Piece.ambiguousDeshite(after: Piece?) = kana == "でし" && after?.kana == "て" && after.subkind == "接続助詞"

    /** At the start of a phrase or after a subject or topic, なん can ask 何. After まで or から it can explain. */
    private fun Piece.beforeExplanatoryNan(): Boolean {
        if (surface.none(Char::isLetterOrDigit)) return false
        return !isNanDaTopic()
    }

    /** Keep fixed phrases and dependent forms such as そうだ, ようだ, のだ and んだ as they were grouped. */
    private fun Piece.keepsCopula(before: Piece?): Boolean {
        if (kind in COPULA_PHRASE_KINDS || base in COPULA_PHRASE_STEMS) return true
        // 様 read よう is like ようだ, but the honorific 様 read さま belongs to the preceding name.
        if (base == "様") return subkind == "非自立" || subkind == "助動詞語幹"
        return surface in setOf("なん", "ナン") && before?.beforeExplanatoryNan() == true
    }

    private val COPULA_PHRASE_KINDS = setOf("副詞", "感動詞", "フィラー")
    private val COPULA_PHRASE_STEMS = setOf("そう", "よう", "みたい", "の", "ん")

    /** A connective て or で belongs to the predicate before it. */
    private fun followsPredicateTe(previous: Piece?, before: Piece?) =
        previous?.kind == "助詞" && previous.subkind == "接続助詞" && previous.kana in setOf("て", "で") &&
            before?.kind in setOf("動詞", "形容詞", "助動詞")

    private fun Piece.isEnding(tari: Boolean, afterTe: Boolean, previous: Piece?) =
        if (tari) afterTe || previous?.kind in setOf("動詞", "形容詞", "助動詞") else
            (kind == "助動詞" && kana != "なら") || (kind == "助詞" && subkind == "接続助詞" && kana != "から") ||
                (kind == "動詞" && subkind == "非自立") || subkind == "接尾"

    /** [pieces] in words, as [romanizedLine] spaces them. */
    private fun grouped(pieces: List<Piece>): List<List<Piece>> {
        val words = mutableListOf<MutableList<Piece>>()
        var previous: Piece? = null
        var opened = false
        var orphan = false
        var straightQuotes = 0
        for ((at, piece) in pieces.withIndex()) {
            if (piece.surface.isBlank()) {
                previous = null
                orphan = false
                continue
            }
            val opening = piece.surface in OPENING
            // Both dictionaries can tag たり as a particle, but it is part of the preceding predicate.
            val tari = piece.kana in setOf("たり", "だり") &&
                (piece.kind in setOf("助詞", "助動詞") || (piece.surface in setOf("タリ", "ダリ") && previous?.kind == "動詞"))
            val afterTe = tari && followsPredicateTe(previous, pieces.getOrNull(at - 2))
            val ending = piece.isEnding(tari, afterTe, previous)
            // An ending after a particle starts a word of its own: だけだった is dake datta. English
            // the dictionary splits, "Don't" into Don, ' and t, stays as written. A mark goes with the word
            // before it, also one the dictionary takes for a word, as "!" in "Shock!".
            val english = previous != null && isEnglish(previous.surface) && isEnglish(piece.surface)
            val longMark = piece.kana.all { it == 'ー' } && previous != null && previous.surface.endsInKana()
            val mark = (piece.kind == "記号" || piece.surface.none(Char::isLetterOrDigit)) && !opening
            val withPrevious = opened || english || longMark || mark
            // A split long mark ends the word it draws out. 好き after 食べるー is a new word.
            // A から without a preceding word can start a noun: keep its ending, then split the next particle.
            val orphanEnding = orphan && previous?.kana == "から" && piece.kind == "助動詞"
            val afterOrphan = orphan && previous?.kind == "助動詞" && piece.kind == "助詞"
            val copula = piece.startsCopula && !piece.ambiguousDeshite(pieces.getOrNull(at + 1))
            val beforeCopula = if (previous?.surface in setOf("なん", "ナン")) pieces.beforeNanCopula(at - 1) else null
            val separateCopula = copula && !orphanEnding && previous?.keepsCopula(beforeCopula) != true
            val continuesEnding = ending && !afterOrphan && !separateCopula
            val continuesWord = previous != null && continuesEnding && (previous.kind != "助詞" || orphanEnding || afterTe) && previous.kana.any { it != 'ー' }
            // An opening mark or clause break starts a phrase; a closing quote keeps the word before it.
            val phraseMark = previous != null && (previous.surface in OPENING || previous.surface in "、。，．,.！？!?；;：:…" ||
                (previous.surface == "\"" && straightQuotes % 2 == 1) ||
                (previous.surface == "'" && words.lastOrNull()?.none { it.surface.any(Char::isLetterOrDigit) } == true))
            val explanatoryJa = previous?.surface == "なん" && previous.base == "なんだ" && piece.surface == "じゃ"
            val join = previous != null && (withPrevious || continuesWord || explanatoryJa)
            if (join) words.last() += piece else words += mutableListOf(piece)
            orphan = if (orphanEnding && join) true else piece.kana == "から" && piece.kind == "助詞" &&
                (previous == null || previous.kind == "助詞" || phraseMark ||
                    (previous.surface == "の" && previous.kind == "名詞" && previous.subkind == "非自立"))
            opened = opening
            straightQuotes += piece.surface.count { it == '"' }
            previous = piece
        }
        return words
    }

    private fun List<Piece>.beforeNanCopula(at: Int): Piece? {
        val before = beforeAdverbs(at)
        if (before?.startsCopula == true && getOrNull(at - 2)?.surface in setOf("なん", "ナン")) return null
        if (before?.surface !in setOf("～", "・")) return before
        return beforeAdverbs(at - 1)?.takeIf { it.kind == "名詞" } ?: before
    }

    /** Latin letters, digits and apostrophes, as English is written in Japanese lyrics. */
    private fun isEnglish(text: String) = text.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '\'' || it == '’' }

    /**
     * The words of [line], to look up one by one: Japanese as its dictionary splits it, with each
     * word's kana and the form it's listed under; Chinese, which has no spaces, as Android's own
     * dictionary splits it, with its pinyin; anything else between its spaces.
     */
    // Words are only ever Chinese from Android 10 on, see scriptOf.
    @SuppressLint("NewApi")
    fun words(line: String, script: Script?): List<Word> = when (script) {
        Script.JAPANESE -> japaneseWords(line, askToday = true)
        else -> segments(line).map { text ->
            when (script) {
                Script.CHINESE -> chinese(text).let { Word(text, it.reading, null, by = listOf(Reader.PINYIN)) }
                Script.KOREAN -> Word(text, null, romaja(text), by = listOf(Reader.ROMAJA))
                null -> Word(text)
                else -> Word(text, null, latin(text), by = listOf(Reader.LATIN))
            }
        }
    }

    /**
     * The words of a Japanese [line]. A word in old kana is looked up as the word its modern spelling is, the one the card
     * names: the dictionary takes 思い出 for one word, and 思ひ出 for a stem and another word. It's read in the line spelled
     * today, so it's the word it is there: ゐた in 待つてゐたんだよ is いた, いる, not いたむ, as いたんだ alone reads. Done once,
     * [askToday], as the line spelled today is itself a line to read.
     */
    private fun japaneseWords(line: String, askToday: Boolean): List<Word> {
        val given = givenReadings(line)
        val groups = grouped(japanesePieces(line, given))
        val written = groups.joinToString("") { word -> word.joinToString("") { it.surface } }
        var at = 0
        val words = groups.map { word ->
            val start = at
            at += word.sumOf { it.surface.length }
            japaneseWord(word, written, start until at)
        }
        if (!askToday || words.none { it.modern != null }) return words.filter { word -> word.text.any(Char::isLetter) }
        // A translator knows 云う, and takes 云ふ for a name: each word in old kana is looked up as the word at its place in the line spelled today.
        val today = StringBuilder()
        val starts = groups.indices.map { i ->
            val written = groups[i].joinToString("") { it.surface }
            val start = today.length + written.indexOfFirst(Char::isLetterOrDigit).coerceAtLeast(0)
            today.append(words[i].modern?.let { written.replaceFirst(words[i].text, it) } ?: written)
            start
        }
        val read = wordsAt(today.toString())
        return words.mapIndexedNotNull { i, word ->
            // A word JMdict names in kana keeps the form JMdict lists it by, おもいで as 思い出, which IPADIC reads otherwise.
            val inLine = word.modern != null && groups[i].none { it.reader == Reader.JMDICT }
            val lookup = if (inLine) read.lastOrNull { it.first <= starts[i] }?.second ?: word.lookup else word.lookup
            // ゐたんだ is from 居る. On its own, the modern いたんだ is read as the past of 痛む.
            val base = if (word.text == "ゐたんだ" && lookup == "いたむ") "いる" else lookup
            word.copy(lookup = base, lookupKana = word.lookupKana.takeIf { base == word.lookup }).takeIf { word.text.any(Char::isLetter) }
        }
    }

    /** The [Word] a [word] of pieces is, at [place] in the [line] it's in. */
    private fun japaneseWord(word: List<Piece>, line: String, place: IntRange): Word {
        val text = word.joinToString("") { it.surface }.wordText()
        val kana = word.joinToString("") { it.kana }.wordText()
        // Kana reads as written; the reading's only worth showing for kanji.
        val said = word.joinToString("") { it.said }.wordText()
        val typed = word.joinToString("") { it.typed }.wordText()
        // What read its kanji, or, for kana, what split it, which says how its particles read.
        val by = (word.filter { piece -> piece.surface.any(::isHan) }.ifEmpty { word }).map { it.reader }.distinct()
        // Letters the dictionary takes for marks, as Hangul in a Japanese line, are a word of marks: it looks itself up.
        val head = word.firstOrNull { it.kind != "記号" } ?: word.first()
        // Keep what the number counts in the lookup: ２１人 and 21人 both ask for 21人, not 21, and 1234.5円 for 1234.5円.
        val after = text.getOrNull(head.surface.length)
        val count = numberOf(head.surface)?.takeIf { after != null && (isHan(after) || isKana(after)) }
        val base = if (count == null) head.base else count + text.drop(head.surface.length)
        // IPADIC says a few words in old kana alone as they're said today, きのふ as きのー: it names them so. Not an old
        // verb that ends in ひ, as that's a verb and 日 as well: ふるひ is 降る日 more than 振るひ.
        val ipadicSaid = word.singleOrNull()?.takeIf { it.reader == Reader.IPADIC && !(it.kind == "動詞" && it.surface.endsWith('ひ')) }?.said
        val ruled = word.joinToString("") { it.today ?: it.surface }.wordText().takeIf { it != text }
        val modern = (if (inWordWrittenToday(text, line, place, sameSpan = true)) null else spelledToday(text, kana, said, ipadicSaid)) ?: ruled
        return Word(text, kana.takeIf { it != joinedKana(text, attach = true) }, romaji(said), lookup = base, typed = romaji(typed, typed = true), by = by, modern = modern,
            lookupKana = baseKana(head))
    }

    /**
     * How [piece]'s dictionary form reads: UniDic's own lemma reading; for IPADIC, the piece as read when it's written so,
     * or else the reading IPADIC lists for its dictionary form conjugated the same way, 来る くる for 来 read き.
     */
    private fun baseKana(piece: Piece): String? = piece.baseKana ?: when {
        piece.reader == Reader.UNIDIC -> null
        piece.surface == piece.base -> piece.kana
        else -> tokenizer.dictionaryReading(piece.base, piece.kind, piece.conjugation, piece.kana)
    }

    /**
     * IPADIC says the verb いふ as いう, and いひ as いい. Where [inWordWrittenToday] says that is not old kana,
     * いふ in さいふ, the piece is said as it is written too: the note and the sound are one decision.
     */
    private fun saidAsWritten(pieces: List<Piece>): List<Piece> {
        val line = pieces.joinToString("") { it.surface }
        var at = 0
        return pieces.map { piece ->
            val place = at until (at + piece.surface.length).also { at = it }
            if (piece.said != piece.kana && inWordWrittenToday(piece.surface, line, place, includeHo = saysHoAsO(piece))) {
                piece.reading(piece.kana, piece.kana)
            } else {
                piece
            }
        }
    }

    /** Only a ほ said お needs the new guard for its sound. A long vowel in ほう is still long. */
    private fun saysHoAsO(piece: Piece): Boolean {
        if ('ほ' !in piece.surface) return false
        val said = Furigana.saidAsSpelled(piece.surface, piece.said)
        return said.length == piece.surface.length && (1..said.lastIndex).any { piece.surface[it] == 'ほ' && said[it] == 'お' }
    }

    /** Whether [text] belongs to a longer modern word, like いふ in さいふ, or is one itself when [sameSpan]. */
    private fun inWordWrittenToday(text: String, line: String, place: IntRange, sameSpan: Boolean = false, includeHo: Boolean = true): Boolean =
        Furigana.inOldKana(text) && place.any {
            it > place.first && line[it] in "ひふほ" && writtenToday(line, it, place, sameSpan = sameSpan, includeHo = includeHo)
        }

    /** The lookup of each word of [line] spelled today, by where it starts in the line. */
    private fun wordsAt(line: String): List<Pair<Int, String>> {
        var at = 0
        return grouped(japanesePieces(line, emptyList())).map { word ->
            val written = word.joinToString("") { it.surface }
            val start = at + written.indexOfFirst(Char::isLetterOrDigit).coerceAtLeast(0)
            at += written.length
            start to (word.firstOrNull { it.kind != "記号" } ?: word.first()).base
        }
    }

    /**
     * [text] spelled the modern way, if it has old kana in it, from its reading [kana] and how it's [said]. In kana alone, the
     * reading of IPADIC is not enough: it takes the くふ of くふうして for the verb 食ふ. Only UniDic's listing of the word is,
     * and how IPADIC says a word it reads whole, [ipadicSaid], as it says only old kana another way: きのふ as きのー.
     * (Where a rule says it, the word's pieces carry it, see [modernPieces].)
     */
    private fun spelledToday(text: String, kana: String, said: String, ipadicSaid: String? = null): String? =
        if (Furigana.inOldKana(text)) {
            Furigana.modernKana(text, listedForm(text) + listOfNotNull(ipadicSaid?.let { Furigana.saidAsSpelled(text, it) }))
        } else {
            Furigana.modern(text, kana, said)
        }

    /** The reading of the dictionary form UniDic has for [text], when it takes it for one word: いふ has イウ. */
    private fun listedForm(text: String): List<String> =
        listOfNotNull(uniDic?.tokenize(text)?.singleOrNull()?.lemmaReadingForm?.takeIf { it != "*" })

    /**
     * [words] of a line as they show over its [parts]: a Japanese word whose kanji were put right
     * after the line was read, by UtaTen or ChatGPT, reads as the line does, so a word reads as it
     * shows over the line, and says what put it right.
     */
    fun asShown(words: List<Word>, parts: List<Ruby>): List<Word> {
        if (parts.none { it.by != null }) return words
        val text = parts.joinToString("") { it.text }
        var from = 0
        return words.map { word ->
            val at = text.indexOf(word.text, from).takeIf { it >= 0 } ?: return@map word
            from = at + word.text.length
            readOver(word, at, parts) ?: word
        }
    }

    /** [word], at [at] in the line, read as the [parts] over it are, when one of them was put right and none runs past it. */
    private fun readOver(word: Word, at: Int, parts: List<Ruby>): Word? {
        val end = at + word.text.length
        val kana = StringBuilder()
        val by = mutableListOf<Reader>()
        var start = 0
        for (part in parts) {
            val stop = start + part.text.length
            if (stop > at && start < end) {
                if (part.reading != null && (start < at || stop > end)) return null
                kana.append(part.reading ?: part.text.substring(maxOf(at, start) - start, minOf(end, stop) - start))
                part.by?.let(by::add)
            }
            start = stop
        }
        if (by.isEmpty()) return null
        val read = readingKana(kana.toString())
        return word.copy(
            reading = read, romanized = romaji(longVowels(read)), typed = romaji(read, typed = true), by = by.distinct(),
            lookupKana = word.lookupKana.takeIf { read == word.reading }
        )
    }

    /** The words between [line]'s spaces and marks, or, in Chinese, between its words. */
    private fun segments(line: String): List<String> {
        val breaks = android.icu.text.BreakIterator.getWordInstance()
        breaks.setText(line)
        val words = mutableListOf<String>()
        var start = breaks.first()
        var end = breaks.next()
        while (end != android.icu.text.BreakIterator.DONE) {
            line.substring(start, end).takeIf { it.any(Char::isLetter) }?.let(words::add)
            start = end
            end = breaks.next()
        }
        return words
    }

    private const val OPENING = "「『（(【〈《“［[‘〔｛{〖〘〚｢«‹⟨〝"

    /** What only spaces words in Japanese, a wide space and the ・ of アスファルト・レディ: a space in romaji. */
    private val LATIN_MARKS = mapOf('　' to ' ', '・' to ' ')

    /**
     * [surface] with its [kana] over only the kanji, not over the kana written among them: と over 飛
     * and た over 立 in 飛び立つ, nothing over び or つ, and over only 食 in 食べる or 茶 in お茶. Where
     * the reading spells those kana another way, or doesn't have them, see [Furigana].
     */
    fun furigana(surface: String, kana: String): List<Ruby> = Furigana.over(surface, kana)

    /**
     * [parts] with each reading moved off the kana written among its kanji, for those kept when it
     * was laid over the whole of 飛び立: they show right without being read again.
     */
    fun rubied(parts: List<Ruby>): List<Ruby> = joined(
        parts.flatMap { part -> if (part.reading != null && part.text.any(::isKana)) furigana(part.text, part.reading).map { it.copy(by = part.by.takeIf { _ -> it.reading != null }) } else listOf(part) }
    )

    /** The word [text] with its [reading] over its kanji only, as one line's parts. */
    fun rubyOf(text: String, reading: String): List<Ruby> = rubied(listOf(Ruby(text, reading)))

    /** Android's own transliterators, which it has from Android 10 on. Each is made once, the first time it's needed. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private object Transliterators {
        val pinyin: Transliterator by lazy { Transliterator.getInstance("Han-Latin") }
        val simplifier: Transliterator by lazy { Transliterator.getInstance("Hant-Hans") }
        /** Letters to Latin, as Cyrillic, Greek, Arabic, Hebrew, Indic and Thai are said. */
        val latin: Transliterator by lazy { Transliterator.getInstance("Any-Latin; Latin-ASCII") }
        /** Letters to Latin alone, which writes an Indic word letter by letter, marks and all. */
        val indic: Transliterator by lazy { Transliterator.getInstance("Any-Latin") }
    }

    /** [text] in simplified characters, "小幸運" as "小幸运", as sites write the same Chinese title either way. Unchanged before Android 10. */
    @SuppressLint("NewApi")
    fun simplified(text: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || text.none(::isHan)) return text
        return synchronized(this) { Transliterators.simplifier.transliterate(text) }
    }

    /**
     * How [text]'s Chinese is said, in plain letters, "晴天" as "qingtian", as someone who can't type
     * it would; null with none, or before Android 10, which has no pinyin.
     */
    @SuppressLint("NewApi")
    fun pinyinLetters(text: String): String? {
        val han = text.filter(::isHan).ifEmpty { return null }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return synchronized(this) { SongNames.normalize(Transliterators.pinyin.transliterate(han)) }
    }

    /** One line at a time, as Android's transliterator can't be used from two threads at once. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun chinese(line: String): LineReading = synchronized(this) {
        val parts = line.mapIndexed { index, char ->
            if (isHan(char) && !spelledInBopomofo(line, index)) Ruby(char.toString(), Transliterators.pinyin.transliterate(char.toString())) else Ruby(char.toString())
        }
        // Bopomofo is a reading already, so it's left as it's said.
        val said = line.mapIndexed { index, char -> if (spelledInBopomofo(line, index)) 'ㄧ' else char }.joinToString("")
        val romanized = Transliterators.pinyin.transliterate(said).trim()
        LineReading(joined(parts), romanized, romanized)
    }

    /** Whether [line]'s letter at [index] is 一 written for the bopomofo ㄧ it looks like, next to bopomofo: "ㄒ一" is "ㄒㄧ". */
    private fun spelledInBopomofo(line: String, index: Int): Boolean =
        line[index] == '一' && (line.getOrNull(index - 1)?.let(::isBopomofo) == true || line.getOrNull(index + 1)?.let(::isBopomofo) == true)

    /** A bopomofo letter, or a tone mark written with them. */
    private fun isBopomofo(c: Char) = c in 'ㄅ'..'ㄯ' || c in 'ㆠ'..'ㆿ' || c in "ˊˇˋ˙"

    /** [text] in plain Latin letters, as Cyrillic, Greek, Arabic, Hebrew, Indic and Thai are said. Words are only ever in these from Android 10 on, see displayScriptOf. */
    @SuppressLint("NewApi")
    private fun latin(text: String): String = synchronized(this) {
        Transliterators.latin.transliterate(lettersAsSaid(text)).trim()
    }

    /**
     * [text] with what Android writes in letters with marks that, once those are taken off, no one
     * reads as said: Russian's я, ж and ч are "ya", "zh" and "ch", not "a", "z" and "c"; Hindi's श
     * is "sh", and its words lose the a they aren't said with.
     */
    @SuppressLint("NewApi")
    private fun lettersAsSaid(text: String): String {
        // A letter and a mark that make another are that one: "и" with a breve is "й".
        val cyrillic = Normalizer.normalize(text, Normalizer.Form.NFC).map { c -> cyrillic(c.lowercaseChar())?.let { if (c.isUpperCase()) it.replaceFirstChar(Char::uppercaseChar) else it } ?: c.toString() }.joinToString("")
        val out = StringBuilder()
        var at = 0
        while (at < cyrillic.length) {
            val script = Character.UnicodeScript.of(cyrillic.codePointAt(at))
            if (script !in INDIC_SCRIPTS) {
                out.append(cyrillic[at++])
                continue
            }
            // The word, with its vowel signs and joiners. Its first letter is in the script, as just read.
            var end = at + 1
            while (end < cyrillic.length && Character.UnicodeScript.of(cyrillic.codePointAt(end)).let { it == script || it == Character.UnicodeScript.INHERITED }) end++
            val word = cyrillic.substring(at, end)
            val letters = Transliterators.indic.transliterate(word)
            out.append(indic(letters, hindiLike = script in HINDI_LIKE))
            at = end
        }
        return out.toString()
    }

    /** [letter] in Latin ones. One with a mark that has none of its own is read without it, as Tajik's ӣ. */
    private fun cyrillic(letter: Char): String? = CYRILLIC[letter] ?: CYRILLIC[Normalizer.normalize(letter.toString(), Normalizer.Form.NFD).first()]

    /** An Indic word's [letters], as Android writes them, the way they're said and typed. */
    private fun indic(letters: String, hindiLike: Boolean): String {
        var word = letters
        if (hindiLike) {
            // A word ending in a consonant's own a, after another vowel, isn't said with it: pyāra is pyār.
            word = FINAL_A.replace(word, "")
            // Nor is one between a vowel's consonant and the next's, taken from the end, as each one
            // taken changes the next: samajhanā is samajhnā, not samjhnā.
            while (true) word = MEDIAL_A.matchesIn(word).lastOrNull()?.let { word.removeRange(it.range) } ?: break
            // ड़ is typed d, as in "Ud Chala"; ऋ is ri, as in "kripa".
            word = word.replace("ṛ", "d").replace("r\u0325", "ri")
        }
        return INDIC_CH.replaceEach(word) { if (it.value == "ch") "chh" else "ch" }
            .replace("ś", "sh").replace("ṣ", "sh")
            .replace(INDIC_ANUSVARA, "m").replace("ṁ", "n").replace("m\u0310", "n")
    }

    private fun latinized(line: String): LineReading = latin(line).let { LineReading(listOf(Ruby(line)), it, it) }

    private fun korean(line: String): LineReading {
        val romanized = romaja(line)
        return LineReading(listOf(Ruby(line)), romanized, romanized)
    }

    /** Neighboring pieces read as written join into one. */
    private fun joined(parts: List<Ruby>): List<Ruby> = parts.fold(mutableListOf()) { joined, part ->
        val last = joined.lastOrNull()
        if (last != null && last.reading == null && part.reading == null) {
            joined[joined.lastIndex] = Ruby(last.text + part.text)
        } else {
            joined += part
        }
        joined
    }

    fun isKana(c: Char) = c in 'ぁ'..'ゟ' || c in '゠'..'ヿ' || c in 'ｦ'..'ﾝ'
    private fun isHangul(c: Char) = c in '가'..'힣' || c in 'ᄀ'..'ᇿ' || c in '㄰'..'㆏'
    fun isHan(c: Char) = c in '一'..'鿿' || c in '㐀'..'䶿' || c == '々'

    /** Whether [c] tells that words are in Japanese: any kana, but none of the marks Unicode keeps with them, as 我爱你・我想你 has one too. */
    fun isJapanese(c: Char) = kanaLetter(c) && c != 'ー'

    /** Whether [text] has a kanji at [at], also a rarer one: the 﨑 of names, or 𠮟, which takes two [Char]s. */
    private fun isKanjiAt(text: String, at: Int) =
        at < text.length && (isHan(text[at]) || text.codePointAt(at).let { it in 0xF900..0xFAFF || it in 0x20000..0x3FFFD })

    /** Join voicing marks before looking for a vowel, so ほ゛〜 draws out ぼ. */
    fun readingKana(reading: String) = longMarks(hiragana(reading))

    /** A dash following kana can draw out a reading. In ordinary lyrics it may just separate two words. */
    fun longMarks(reading: String): String = buildString {
        for (c in reading) append(if (c in "〜～~‐−－―ｰ" && lastOrNull()?.let(::kanaLetter) == true) 'ー' else c)
    }

    /** The vowel a long mark draws out, shared by furigana and meaning lookup. */
    fun vowelOf(kana: Char): Char? = VOWEL_ROWS.entries.firstOrNull { kana in it.value }?.key

    private val VOWEL_ROWS = mapOf(
        'あ' to "あかがさざただなはばぱまやゃらわゎゕぁヷ", 'い' to "いきぎしじちぢにひびぴみりぃゐヸ", 'う' to "うくぐすずつづぬふぶぷむゆゅるぅゔ",
        'え' to "えけげせぜてでねへべぺめれゖぇゑヹ", 'お' to "おこごそぞとどのほぼぽもよょろをぉヺ"
    )

    /** Katakana as hiragana, which is how furigana are written. */
    fun hiragana(katakana: String): String = joinedKana(katakana)
        .map { if (it in 'ァ'..'ヶ') it - KATAKANA_TO_HIRAGANA else it }.joinToString("")

    /**
     * Kana in Latin letters, the Hepburn way: しゃ is sha, っ doubles what follows, ー lengthens the
     * vowel before; を is o, as it's said, or wo, as it's [typed]; the old ゐ and ゑ are i and e either way.
     */
    fun romaji(kana: String, typed: Boolean = false): String {
        // A kana and the ゛ or ゜ written after it as a mark of its own are the kana they make: か゛ is が.
        // A standalone ヶ usually counts something. With a long mark it spells the sound ケー.
        val hira = hiragana(kana).replace("ゖー", "けー")
        val out = StringBuilder()
        var double = false
        var afterN = false
        var i = 0
        while (i < hira.length) {
            val two = if (i + 1 < hira.length) hira.substring(i, i + 2) else null
            val syllable = two?.let(YOUON::get)?.also { i += 2 } ?: (if (typed && hira[i] == 'を') "wo" else KANA[hira[i]])?.also { i++ }
            if (syllable == null) {
                when (val c = hira[i]) {
                    'っ' -> {
                        // A small っ cuts the sound off before these marks and has no consonant to double.
                        val end = maxOf(afterLongMarks(hira, i + 1), i + 1)
                        double = end == i + 1
                        i = end - 1
                    }
                    'ー' -> out.lastOrNull()?.takeIf { it in "aeiou" }?.let(out::append)
                    // A mark that makes no kana, as on あ in a scream, has no letter.
                    '\u3099', '\u309a' -> Unit
                    else -> out.append(LATIN_MARKS[c] ?: c)
                }
                afterN = false
                i++
                continue
            }
            if (double) {
                out.append(if (syllable.startsWith("ch")) 't' else syllable[0])
                double = false
            }
            // ん before a vowel or y is n', so it isn't read with them.
            if (afterN && syllable[0] in "aeiouy") out.append('\'')
            afterN = hira[i - 1] == 'ん'
            out.append(syllable)
        }
        return out.toString()
    }

    private val KANA: Map<Char, String> = buildMap {
        val rows = listOf(
            "あいうえお" to listOf("a", "i", "u", "e", "o"),
            "かきくけこ" to listOf("ka", "ki", "ku", "ke", "ko"),
            "がぎぐげご" to listOf("ga", "gi", "gu", "ge", "go"),
            "さしすせそ" to listOf("sa", "shi", "su", "se", "so"),
            "ざじずぜぞ" to listOf("za", "ji", "zu", "ze", "zo"),
            "たちつてと" to listOf("ta", "chi", "tsu", "te", "to"),
            "だぢづでど" to listOf("da", "ji", "zu", "de", "do"),
            "なにぬねの" to listOf("na", "ni", "nu", "ne", "no"),
            "はひふへほ" to listOf("ha", "hi", "fu", "he", "ho"),
            "ばびぶべぼ" to listOf("ba", "bi", "bu", "be", "bo"),
            "ぱぴぷぺぽ" to listOf("pa", "pi", "pu", "pe", "po"),
            "まみむめも" to listOf("ma", "mi", "mu", "me", "mo"),
            "やゆよ" to listOf("ya", "yu", "yo"),
            "らりるれろ" to listOf("ra", "ri", "ru", "re", "ro"),
            "わをん" to listOf("wa", "o", "n"),
            // The old ゐ and ゑ are said い and え today, so they're i and e, typed too: wi and we type うぃ and うぇ on a
            // phone's keyboard, not ゐ and ゑ, and i and e type the い and え they're said as.
            "ゐゑ" to listOf("i", "e"),
            "ぁぃぅぇぉ" to listOf("a", "i", "u", "e", "o"),
            "ゃゅょゎ" to listOf("ya", "yu", "yo", "wa"),
            // ヵ and ヶ write the counter 箇 short, 一ヶ月 ikkagetsu: on their own, with no word to read them, ka.
            "ゕゖ" to listOf("ka", "ka"),
            "ゔ" to listOf("vu"),
            // The w row voiced, which hiragana has no kana for: ヸ is ゐ with ゛, said vi as ヴィ is.
            "ヷヸヹヺ" to listOf("va", "vi", "ve", "vo")
        )
        rows.forEach { (kana, latin) -> kana.forEachIndexed { index, c -> put(c, latin[index]) } }
    }

    private val YOUON: Map<String, String> = buildMap {
        val small = listOf('ゃ' to "a", 'ゅ' to "u", 'ょ' to "o")
        listOf("き" to "ky", "ぎ" to "gy", "し" to "sh", "じ" to "j", "ち" to "ch", "ぢ" to "j", "に" to "ny", "ひ" to "hy", "び" to "by", "ぴ" to "py", "み" to "my", "り" to "ry")
            .forEach { (kana, start) -> small.forEach { (s, vowel) -> put(kana + s, start + vowel) } }
        // A small ぇ after the い row in cries and slang: ひぇー hyee, ぴぇん pyen.
        listOf("き" to "ky", "ぎ" to "gy", "に" to "ny", "ひ" to "hy", "び" to "by", "ぴ" to "py", "み" to "my", "り" to "ry")
            .forEach { (kana, start) -> put(kana + "ぇ", start + "e") }
        put("ふぁ", "fa"); put("ふぃ", "fi"); put("ふぇ", "fe"); put("ふぉ", "fo")
        put("てぃ", "ti"); put("でぃ", "di"); put("うぃ", "wi"); put("うぇ", "we"); put("ゔぁ", "va")
        // The rest katakana writes words from other languages with: イェーガー, シェル, ジェット, チェック, ウォーク, ヴィーナス.
        put("いぇ", "ye"); put("うぉ", "wo"); put("しぇ", "she"); put("じぇ", "je"); put("ちぇ", "che"); put("とぅ", "tu"); put("どぅ", "du")
        put("つぁ", "tsa"); put("つぃ", "tsi"); put("つぇ", "tse"); put("つぉ", "tso"); put("ゔぃ", "vi"); put("ゔぇ", "ve"); put("ゔぉ", "vo")
    }

    /**
     * Hangul in Latin letters, the Revised Romanization way: as it's sung, where the end of a syllable
     * changes with the start of the next in the same word. 있어 is "isseo", 좋아 "joa", 같이 "gachi", 몰라 "molla".
     * A number in digits is said too, as the word it's part of: 1년 "illyeon".
     */
    fun romaja(hangul: String): String {
        val spelled = NUMBER_IN_A_WORD.replaceEach(hangul) { number -> inHangul(number.value, hangul.substring(number.range.last + 1)) }
        return HANGUL_WORD.replaceEach(spelled) { said(it.value) }
    }

    /**
     * [digits] as they're said before [counted]: in Korean's own numbers before what's counted with
     * them, as 12시 is 열두 시 and 2살 두 살, and otherwise in the ones from Chinese, as 7월 is 칠월.
     */
    private fun inHangul(digits: String, counted: String): String =
        // After another syllable, six's y sound takes an n: 십육 "simnyuk", 열여섯 "yeollyeoseot".
        SIX_AFTER.replaceEach(number(digits.toLong(), counted)) { if (it.value == "육") "뉵" else "녀" }

    private fun number(number: Long, counted: String): String {
        if (number in 1..99 && COUNTED_IN_KOREAN.any(counted::startsWith) && !counted.startsWith("개월")) {
            return if (number == 20L) "스무" else KOREAN_TENS[number.toInt() / 10] + KOREAN_ONES[number.toInt() % 10]
        }
        // June and October drop a sound: 유월, 시월.
        if (counted.startsWith("월") && number == 6L) return "유"
        if (counted.startsWith("월") && number == 10L) return "시"
        if (number == 0L) return "영"
        // In fours, as Korean counts: 만 is ten thousand, 억 a hundred million, 조 a trillion.
        var left = number
        var said = ""
        for (big in listOf("", "만", "억", "조")) {
            val four = (left % 10_000).toInt()
            left /= 10_000
            if (four > 0) said = (if (four == 1 && big == "만") "" else upTo9999(four)) + big + said
        }
        return said
    }

    /** A number up to 9999 in Korean's numbers from Chinese: 백칠십육 for 176, with no 일 before a ten, a hundred or a thousand. */
    private fun upTo9999(number: Int): String = listOf(1000 to "천", 100 to "백", 10 to "십", 1 to "").joinToString("") { (place, unit) ->
        when (val digit = number / place % 10) {
            0 -> ""
            1 -> if (unit.isEmpty()) "일" else unit
            else -> SINO_DIGITS[digit] + unit
        }
    }

    private fun said(word: String): String {
        val starts = word.map { CONSONANTS[(it - '가') / (21 * 28)] }.toMutableList()
        val vowels = word.map { VOWELS[(it - '가') % (21 * 28) / 28] }
        val ends = word.map { ENDS[(it - '가') % 28] }.toMutableList()
        for (i in 1 until word.length) {
            val (end, start) = joined(ends[i - 1], starts[i], vowels[i])
            ends[i - 1] = end
            starts[i] = start
        }
        return word.indices.joinToString("") { i ->
            // ㄹ after ㄹ is an l too.
            val start = if (starts[i] == 'ㄹ' && heard(ends.getOrElse(i - 1) { "" }) == 'ㄹ') "l" else STARTS.getValue(starts[i])
            start + vowels[i] + (heard(ends[i])?.let(LAST_SOUNDS::getValue) ?: "")
        }
    }

    /** The end of one syllable and the start of the next, as they're said together. */
    private fun joined(end: String, start: Char, vowel: String): Pair<String, Char> {
        // ㄷ and ㅌ before an i sound become ㅈ and ㅊ: 굳이 "guji", 같이 "gachi", 닫혀 "dachyeo".
        fun softened(c: Char) = if (vowel == "i" || vowel == "yeo") SOFTER[c] ?: c else c
        if (start == 'ㅇ') {
            // A vowel takes the sound before it, and ㅎ goes quiet: 있어 "isseo", 없이 "eopsi", 좋아 "joa".
            val left = end.removeSuffix("ㅎ")
            if (left.isEmpty() || left == "ㅇ") return left to start
            return left.dropLast(1) to softened(left.last())
        }
        // ㅎ and the sound next to it make one harder sound: 이렇게 "ireoke", 축하 "chuka".
        if (end.endsWith('ㅎ')) HARDER_AFTER_H[start]?.let { return end.dropLast(1) to it }
        if (start == 'ㅎ') end.lastOrNull()?.let(HARDER_BEFORE_H::get)?.let { return end.dropLast(1) to softened(it) }
        // Otherwise ㅎ goes quiet, or is said ㄴ before ㄴ: 놓는 "nonneun", 않는 "anneun".
        var heard = heard(if (end == "ㅎ" && start == 'ㄴ') "ㄴ" else end.removeSuffix("ㅎ"), start) ?: return "" to start
        var next = start
        when {
            // ㄴ and ㄹ together are both l: 신라 "silla", 설날 "seollal".
            next == 'ㄹ' && heard == 'ㄴ' -> heard = 'ㄹ'
            next == 'ㄴ' && heard == 'ㄹ' -> next = 'ㄹ'
            // ㄹ after any other sound is said n: 심리 "simni", 독립 "dongnip".
            next == 'ㄹ' && heard != 'ㄹ' -> next = 'ㄴ'
        }
        // And k, t and p go through the nose before n and m: 국물 "gungmul", 있는 "inneun", 합니다 "hamnida".
        if (next == 'ㄴ' || next == 'ㅁ') heard = NASAL[heard] ?: heard
        return heard.toString() to next
    }

    /** The one sound [end] makes closing a syllable before [next]: ㄺ is a k, but an l before ㄱ, as in 맑게 "malge". */
    private fun heard(end: String, next: Char? = null): Char? {
        val sound = when {
            end.isEmpty() -> return null
            end.length == 2 && end[0] == 'ㄹ' && end[1] in "ㄱㅁㅍ" && !(end[1] == 'ㄱ' && next == 'ㄱ') -> end[1]
            else -> end[0]
        }
        return CLOSED[sound] ?: sound
    }

    private val HANGUL_WORD = phoneRegex("[가-힣]+")

    /**
     * Russian's letters, with Ukrainian's and Belarusian's own, as they're written in English; then Serbian's and Macedonian's,
     * as their own Latin alphabets write them; and those of Kazakh, Tatar, Bashkir, Ossetian, Tajik and others.
     */
    private val CYRILLIC = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo", 'ж' to "zh", 'з' to "z", 'и' to "i",
        'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
        'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "",
        'э' to "e", 'ю' to "yu", 'я' to "ya", 'є' to "ye", 'і' to "i", 'ї' to "yi", 'ґ' to "g", 'ў' to "u",
        'ђ' to "d", 'ј' to "j", 'љ' to "lj", 'њ' to "nj", 'ћ' to "c", 'џ' to "dz", 'ѓ' to "g", 'ќ' to "k", 'ѕ' to "dz",
        'қ' to "k", 'ҡ' to "k", 'ғ' to "g", 'ҕ' to "g", 'ҙ' to "z", 'ҫ' to "s", 'ң' to "n", 'ү' to "u", 'ұ' to "u",
        'һ' to "h", 'ҳ' to "h", 'ҷ' to "j", 'җ' to "j", 'ө' to "o", 'ә' to "a", 'ӕ' to "ae"
    )

    private val INDIC_SCRIPTS = setOf(
        Character.UnicodeScript.DEVANAGARI, Character.UnicodeScript.BENGALI, Character.UnicodeScript.GURMUKHI, Character.UnicodeScript.GUJARATI,
        Character.UnicodeScript.TAMIL, Character.UnicodeScript.TELUGU, Character.UnicodeScript.KANNADA, Character.UnicodeScript.MALAYALAM
    )

    /** Hindi's, Punjabi's and Gujarati's, whose words don't say all the a's their consonants are written with; Telugu's and Tamil's do. */
    private val HINDI_LIKE = setOf(Character.UnicodeScript.DEVANAGARI, Character.UnicodeScript.GURMUKHI, Character.UnicodeScript.GUJARATI)

    /** A vowel and a consonant, with its h if it's said with a breath, as Android writes them. */
    private const val VOWEL = "[aāiīuūeēoō]"
    private const val CONSONANT = "(?:[kgcjṭḍtdpbṛ]h|[kgġṅcjñṭḍṇtdnpbmyrlvśṣshṛqzf])"

    /** A last consonant's own a, after another vowel. */
    private val FINAL_A = phoneRegex("(?<=$VOWEL[^aāiīuūeēoō]{1,6})a$")

    /** A consonant's own a between a vowel's consonant and a consonant with a vowel of its own. */
    private val MEDIAL_A = phoneRegex("(?<=${VOWEL}ṁ?$CONSONANT)a(?=$CONSONANT$VOWEL)")

    /** Digits a word in Hangul goes on from, 1년, but not ones in English, MP3를, or the end of a time or a decimal, 11:11, 3.5배. */
    private val NUMBER_IN_A_WORD = phoneRegex("""(?<![A-Za-z0-9:.,])(?:0|[1-9][0-9]{0,15})(?=[가-힣])""")

    /** What's counted in Korean's own numbers rather than those from Chinese: hours, years of age, people, things. */
    private val COUNTED_IN_KOREAN = listOf("시", "살", "명", "개", "마리", "잔", "병", "사람", "가지", "곡", "송이", "걸음")
    private val KOREAN_TENS = listOf("", "열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔")
    private val KOREAN_ONES = listOf("", "한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉")
    private const val SINO_DIGITS = "영일이삼사오육칠팔구"
    private val SIX_AFTER = phoneRegex("(?<=.)(?:육|여(?=[섯덟]))")
    private const val CONSONANTS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
    private val STARTS = CONSONANTS.toList().zip(listOf("g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h")).toMap()
    private val VOWELS = listOf("a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i")
    private val ENDS = listOf(
        "", "ㄱ", "ㄲ", "ㄱㅅ", "ㄴ", "ㄴㅈ", "ㄴㅎ", "ㄷ", "ㄹ", "ㄹㄱ", "ㄹㅁ", "ㄹㅂ", "ㄹㅅ", "ㄹㅌ",
        "ㄹㅍ", "ㄹㅎ", "ㅁ", "ㅂ", "ㅂㅅ", "ㅅ", "ㅆ", "ㅇ", "ㅈ", "ㅊ", "ㅋ", "ㅌ", "ㅍ", "ㅎ"
    )

    /** What a consonant sounds like closing a syllable, where only seven are told apart. */
    private val CLOSED = mapOf('ㄲ' to 'ㄱ', 'ㅋ' to 'ㄱ', 'ㅅ' to 'ㄷ', 'ㅆ' to 'ㄷ', 'ㅈ' to 'ㄷ', 'ㅊ' to 'ㄷ', 'ㅌ' to 'ㄷ', 'ㅎ' to 'ㄷ', 'ㅍ' to 'ㅂ')
    private val LAST_SOUNDS = mapOf('ㄱ' to "k", 'ㄴ' to "n", 'ㄷ' to "t", 'ㄹ' to "l", 'ㅁ' to "m", 'ㅂ' to "p", 'ㅇ' to "ng")
    private val SOFTER = mapOf('ㄷ' to 'ㅈ', 'ㅌ' to 'ㅊ')
    private val HARDER_AFTER_H = mapOf('ㄱ' to 'ㅋ', 'ㄷ' to 'ㅌ', 'ㅈ' to 'ㅊ', 'ㅅ' to 'ㅆ')
    private val HARDER_BEFORE_H = mapOf(
        'ㄱ' to 'ㅋ', 'ㄲ' to 'ㅋ', 'ㅋ' to 'ㅋ', 'ㄷ' to 'ㅌ', 'ㅅ' to 'ㅌ', 'ㅆ' to 'ㅌ', 'ㅌ' to 'ㅌ',
        'ㅈ' to 'ㅊ', 'ㅊ' to 'ㅊ', 'ㅂ' to 'ㅍ', 'ㅍ' to 'ㅍ'
    )
    private val NASAL = mapOf('ㄱ' to 'ㅇ', 'ㄷ' to 'ㄴ', 'ㅂ' to 'ㅁ')
    private val DRAWN_OUT_E = phoneRegex("([えけげせぜてでねへべぺめれ])い")
    private val LONG_OU = phoneRegex("([おこごそぞとどのほぼぽもよろょ])う")
    private val WHITESPACE_RUN = phoneRegex("""\s+""")
    private val INDIC_CH = phoneRegex("ch?")
    private val INDIC_ANUSVARA = phoneRegex("ṁ(?=[pbm])")

    /** [parts] with each plain part split at every start or end of a fix's kanji in [line]. */
    private fun splitPlain(parts: List<Ruby>, line: String, fixes: List<ReadingFix>): List<Ruby> {
        val cuts = fixes.asSequence().map(ReadingFix::kanji).filter(String::isNotEmpty).distinct()
            .flatMap { kanji -> findKanji(line, kanji).flatMap { sequenceOf(it, it + kanji.length) } }.distinct().sorted().toList()
        if (cuts.isEmpty()) return parts
        var at = 0
        var next = 0
        return buildList(parts.size) {
            for (part in parts) {
                val from = at
                at += part.text.length
                while (next < cuts.size && cuts[next] <= from) next++
                val start = next
                while (next < cuts.size && cuts[next] < at) next++
                if (part.reading != null || start == next) {
                    add(part)
                    continue
                }
                var edge = from
                for (cut in start until next) {
                    add(Ruby(line.substring(edge, cuts[cut])))
                    edge = cuts[cut]
                }
                add(Ruby(line.substring(edge, at)))
            }
        }
    }

    /** Whether [ahead] ends at a sentence or quote start, excluding a shout right after a case particle (弟がそこに！いてえ！). */
    private fun startsSentence(ahead: List<Piece>): Boolean {
        val at = ahead.indexOfLast { it.surface.isNotBlank() }
        if (at < 0) return true
        val mark = ahead[at].surface
        if (mark == "。" || mark in OPENING) return true
        return mark.any { it in "！？!?" } && ahead.getOrNull(at - 1)?.subkind != "格助詞"
    }

    /**
     * Rejoin a kanji 五段 verb in う whose potential in える IPADIC lacks and splits before える or え
     * (云える as 云 うん + える, 云えない as 云 + え + ない, 狂える as 狂 きょう + える), and keep a negative
     * ない right after a verb's え stem as an auxiliary so both dictionaries group 云えない as one word.
     */
    private fun potentialEru(pieces: List<Piece>): List<Piece> {
        val out = ArrayList<Piece>(pieces.size)
        var at = 0
        while (at < pieces.size) {
            val head = pieces[at]
            val joined = pieces.getOrNull(at + 1)?.let { potentialEru(head, it, pieces.getOrNull(at + 2)) }
            if (joined != null) {
                out += joined
                at += 2
            } else {
                out += potentialNegative(out.lastOrNull(), head) ?: head
                at++
            }
        }
        return out
    }

    private fun potentialEru(head: Piece, tail: Piece, after: Piece?): Piece? {
        if (head.surface.none(::isHan)) return null
        val verbEnd = tail.base == "える" || (tail.surface in setOf("え", "エ") && after?.base == "ない")
        if (!verbEnd) return null
        val godan = tokenizer.knownWord(head.surface + "う")?.takeIf { it.conjugationType.startsWith("五段") } ?: return null
        val stem = hiragana(godan.reading).dropLast(1)
        return Piece(head.surface + tail.surface, stem + tail.kana, "動詞", "自立", head.surface + "える", reader = Reader.RULES, baseKana = stem + "える")
    }

    /** IPADIC tags ない after a split or UniDic-only potential stem (云え, 狂え) as an adjective; keep it as the auxiliary. */
    private fun potentialNegative(before: Piece?, piece: Piece): Piece? {
        if (piece.kind != "形容詞" || piece.base != "ない") return null
        if (before?.kind != "動詞" || before.surface.last() !in "えエ") return null
        return Piece(piece.surface, piece.kana, "助動詞", "*", "ない", piece.spoken, piece.end, reader = Reader.RULES)
    }
}
