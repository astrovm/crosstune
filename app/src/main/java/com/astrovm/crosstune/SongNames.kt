package com.astrovm.crosstune

import android.icu.text.Transliterator
import android.os.Build
import androidx.annotation.RequiresApi
import java.text.Normalizer
import java.util.Locale

/**
 * How two services' names for one song are compared. Every service writes a name its own way,
 * so "Song 2" is "Song 2 (Remastered 2012)", "Zion & Lennox" is "Zion Y Lennox" and
 * "ふたりの夏物語" is "FUTARI NO NATSU MONOGATARI". These say when two names are the same thing
 * anyway, and when they are close enough to be worth taking.
 */
internal object SongNames {
    private const val ARTICLE = "the"
    private val leadingArticle = phoneRegex("""^$ARTICLE\s+""", RegexOption.IGNORE_CASE)
    /**
     * After "feat", "ft" or "featuring" in a credit, a dot, a space, a bracket or the end, so "featuring" is no "feat" and
     * "FTISLAND" no "ft". A guest cut reads its own ends, as [withoutFeaturing] reads main's titles.
     */
    private const val WORD_ENDS = """(?=[.\s()\[\]]|$)"""
    private val artistSeparator = phoneRegex(
        """$SPACES_START\s*+(?:,|&|\+|/|\bx\b|\b(?:featuring|feat|ft)$WORD_ENDS\.?)\s*+""",
        RegexOption.IGNORE_CASE
    )
    private val marks = phoneRegex("""\p{M}+""")
    private val lettersAndDigits = phoneRegex("""[^\p{L}\p{N}]+""")
    private val wordSplit = phoneRegex("""[^a-z0-9]+""")

    /** "Zion and Lennox" and "Zion & Lennox" are two names, whichever language says so. */
    private val conjunction = phoneRegex("""$SPACES_START\s++(?:and|y|und|et)\s++""", RegexOption.IGNORE_CASE)

    /**
     * [title] without the guests it credits, as "(feat. Emel)", which some services leave out. Or written out, as a
     * video's title has it, "Despacito ft. Daddy Yankee", though not "6 ft. Under", up to the spaces before the next tag
     * or the end. Read in code as the pattern `\s*[(\[]\s*(?:feat|ft|featuring)\b[^()\[\]]*[)\]]|(?<!\d)\s+(?:feat\.?|ft\.?|
     * featuring)\s+[^()\[\]]*?(?=\s*[(\[]|$)` read it, from the left, as that pattern read on to the next bracket from
     * each place, and took time squared on a long title. A guest marked in wide or styled letters, "ｆｅａｔ．", "（feat. Guest）"
     * or "𝐟𝐞𝐚𝐭.", is cut too (Issues #1471 and #1472). A recording after a spaced dash stays, as written.
     */
    fun withoutFeaturing(title: String): String = withoutGuestsIn(title, GuestIn.TITLE)

    /** [credit] without its guests, as [withoutFeaturing], but a credit has no feet: "112 feat. Guest" is 112's (Issue #1430). */
    fun withoutGuests(credit: String): String = withoutGuestsIn(credit, GuestIn.CREDIT)

    private enum class GuestIn { TITLE, CREDIT, VIDEO }

    /** [text] without its guests, found in its [NarrowText] reading and cut as written: a credit's or a title's. */
    private fun withoutGuestsIn(text: String, context: GuestIn): String {
        val narrow = NarrowText(text)
        // Read as written, it has no wide bracket to put back, and the cut text is the text kept.
        val asWritten = narrow.read === text
        // A guest is cut only between characters as a person sees them: never a mark from its letter.
        val read = if (asWritten) text else guestBracketsOnly(narrow, takes = context == GuestIn.TITLE)
        // A title can put the take after the guest in 【】 or 〔〕. An artist credit can put the guest's other name there.
        val cut = if (context == GuestIn.TITLE) CutTitle(read, TitleDelimiters.guestOpens, TitleDelimiters.guestCloses)
        else CutTitle(read, TitleDelimiters.tagOpens, TitleDelimiters.tagCloses)
        cut.cutGuests(narrow, context)
        return if (asWritten) cut.toString() else narrow.kept(cut)
    }

    private fun CutTitle.cutGuests(narrow: NarrowText, context: GuestIn, since: Int = CutTitle.ALL) {
        cutEach(since) { at, word -> guestEnd(this, at, word, context)?.takeIf { end -> narrow.breaksAt(at) && narrow.breaksAt(end) } }
    }

    /**
     * [narrow]'s reading with each bracket it made of a wide one written as in its text again, but one that opens a guest,
     * "（ｆｅａｔ． Guest）", and the one that closes it. A wide bracket after the marker is part of the guest's name,
     * "feat. 나비（NAVi）", which is cut with it, as before wide letters were read. Given [takes], as a title's guest is read,
     * one outside every bracket that [namesRecordingIn] says holds a take or an edition stays a bracket too, so it ends the
     * guest written out before it, as "(Remix)" does: "Song ft. X（Remix）" is "Song（Remix）". No character NFKC reads as a
     * bracket takes two letters, so each one put back takes the one place it was read in.
     */
    private fun guestBracketsOnly(narrow: NarrowText, takes: Boolean): String {
        val read = narrow.read
        val letters = read.toCharArray()
        val opened = ArrayDeque<Boolean>()
        // How many of the brackets the guest reader reads are open here: within one, a wide bracket is the guest's.
        var depth = 0
        for (at in letters.indices) {
            val bracket = letters[at]
            val written = narrow.text[narrow.start(at)]
            val wraps = when {
                bracket == written -> true
                bracket in TitleDelimiters.tagOpens ->
                    (opensGuest(read, at + 1) || takes && depth == 0 && namesRecordingIn(narrow, at)).also(opened::addLast)
                bracket in TitleDelimiters.tagCloses -> opened.removeLastOrNull() == true
                else -> true
            }
            if (!wraps) letters[at] = written
            if (letters[at] in TitleDelimiters.guestOpens) depth++
            if (letters[at] in TitleDelimiters.guestCloses && depth > 0) depth--
        }
        return String(letters)
    }

    /**
     * Whether the wide bracket [narrow] reads at [open], "（" or "［", holds a take, "（Remix）" or "（ライブ）", or an edition,
     * "（Remastered 2011）", up to the one of its kind that closes it, with no bracket between. Read up to the next bracket, so
     * each letter is read for one bracket at most.
     */
    private fun namesRecordingIn(narrow: NarrowText, open: Int): Boolean {
        val kind = WIDE_OPENS.indexOf(narrow.text[narrow.start(open)])
        if (kind < 0) return false
        val read = narrow.read
        var close = open + 1
        while (close < read.length && read[close] !in GUEST_BRACKETS) close++
        if (close == read.length || narrow.text[narrow.start(close)] != WIDE_CLOSES[kind]) return false
        val tag = "(" + read.substring(open + 1, close) + ")"
        return Takes.takesInTags(SongNames.narrow(tag), includeUnclearLive = false).isNotEmpty() ||
            editionTag.matches(asEditionReads(tag, IntArray(tag.length)).first)
    }

    /** The wide brackets a guest's name can hold, which a take or an edition is written in too, and how each closes. */
    private const val WIDE_OPENS = "（［"
    private const val WIDE_CLOSES = "）］"
    private val GUEST_BRACKETS = TitleDelimiters.guestOpens + TitleDelimiters.guestCloses

    /** Whether a guest marker starts at [from] in [read], or after the spaces there. */
    private fun opensGuest(read: String, from: Int): Boolean {
        var at = from
        while (at < read.length && isPatternSpace(read[at])) at++
        return featuringWord.matchAt(read.substring(at, minOf(read.length, at + LONGEST_WORD)), 0) != null
    }

    /** Where a guest from [at] in [title] ends, [word] being where the spaces from there end, or null. */
    private fun guestEnd(title: CutTitle, at: Int, word: Int, context: GuestIn): Int? =
        guestInBrackets(title, word) ?: if (word > at) guestWrittenOut(title, at, word, context) else null

    /** "(feat. A)", at [open]: where it ends, or null. */
    private fun guestInBrackets(title: CutTitle, open: Int): Int? {
        if (open >= title.end || title[open] !in title.opens) return null
        val start = title.spacesEnd(open + 1)
        if (!title.beginsWith(start, 'f')) return null
        val word = featuringWord.matchAt(title.letters(start, LONGEST_WORD), 0) ?: return null
        val close = title.nextBracket(title.after(start, word.value.length))
        return if (close < title.end && title[close] in title.closes) close + 1 else null
    }

    /** " ft. A", from the spaces at [at] before [word]: up to the spaces before the next tag, or to the end. Where it ends, or null. */
    private fun guestWrittenOut(title: CutTitle, at: Int, word: Int, context: GuestIn): Int? {
        if (!title.beginsWith(word, 'f') || context != GuestIn.CREDIT && title.afterDigit(at)) return null
        val said = featuringSaid.matchAt(title.letters(word, LONGEST_WORD), 0) ?: return null
        val guest = title.spacesEnd(title.after(word, said.value.length - 1))
        val bracket = title.nextBracket(guest)
        val end = when {
            // A guest starts on a letter that's no space, so past the line break that ends the title only at its end.
            bracket >= title.end -> maxOf(title.lineEnd(), guest)
            title[bracket] in title.closes -> return null
            else -> title.spacesStart(bracket, guest)
        }
        if (context != GuestIn.TITLE) return end
        val dash = title.guestDash(guest, end) ?: return end
        // A bracket can hide the edition from the end check, as in "ft. X - Remastered (Live)".
        // A second dash starts another tag. Stop there so each guest reads at most one tag ahead.
        if (bracket < title.end && title.guestDash(title.spacesEnd(dash + 1), end) == null && editionBeforeBracket(title.letters(dash + 1 until end))) return end
        return title.spacesStart(dash, guest)
    }

    private fun CutTitle.guestDash(after: Int, until: Int): Int? {
        var at = next(after + 1)
        while (at < until) {
            val following = next(at + 1)
            val dash = this[at] in GUEST_DASHES && following < until
            if (dash && isPatternSpace(this[previous(at - 1)]) && isPatternSpace(this[following])) return at
            at = following
        }
        return null
    }

    private const val GUEST_DASHES = TitleDelimiters.DASHES + "－"

    private fun editionBeforeBracket(tag: String) =
        editionTag.matches(" -$tag") && words(tag).none { it in OTHER_RECORDING }

    private val featuringWord = phoneRegex("""(?:feat|ft|featuring)\b""", RegexOption.IGNORE_CASE)
    private val featuringSaid = phoneRegex("""(?:feat\.?|ft\.?|featuring)\s""", RegexOption.IGNORE_CASE)

    /** The most letters [featuringWord] and [featuringSaid] read: "featuring" and the one after it. */
    private const val LONGEST_WORD = 10
    private val TAG_OPENS = TitleDelimiters.versionOpens
    private val TAG_CLOSES = TitleDelimiters.versionCloses
    private const val EM_DASH = TitleDelimiters.EM_DASH

    /** Skip native matcher setup and word copies when the required first letter is absent. */
    private fun CutTitle.beginsWith(at: Int, letter: Char) = at < end && readsAs(this[at], letter)

    /**
     * Where what marks [title] as a music video's from [at] ends, [mark] being where the spaces from there end, or null:
     * "M/V" or "(M/V)", as K-pop has it, which no store has it under. Read in code as the pattern `\s*[(\[]\s*M/V\s*[)\]]|
     * \s+M/V\b` read it.
     */
    private fun markEnd(title: CutTitle, at: Int, mark: Int): Int? = markInBrackets(title, mark)
        ?: if (mark > at && title.beginsWith(mark, 'm') && videoMarkAt.matchesAt(title.letters(mark, VIDEO_MARK.length + 1), 0)) title.after(mark, VIDEO_MARK.length) else null

    private fun markInBrackets(title: CutTitle, open: Int): Int? {
        if (open >= title.end || title[open] !in TAG_OPENS) return null
        val mark = title.spacesEnd(open + 1)
        if (!title.beginsWith(mark, 'm')) return null
        val letters = title.letters(mark, VIDEO_MARK.length)
        if (letters.length < VIDEO_MARK.length || !VIDEO_MARK.indices.all { readsAs(letters[it], VIDEO_MARK[it]) }) return null
        val close = title.spacesEnd(title.after(mark, VIDEO_MARK.length))
        return if (close < title.end && title[close] in TAG_CLOSES) close + 1 else null
    }

    private const val VIDEO_MARK = "m/v"
    private val videoMarkAt = phoneRegex("""M/V\b""", RegexOption.IGNORE_CASE)

    // The patterns below read ASCII brackets and dashes. [editionTag] and [guestCredit] read a title as [asEditionReads] and
    // [TitleDelimiters.asciiBrackets] write it, so they read the other version brackets and an em dash as those.
    private val tagOpenClass = TitleDelimiters.regexClass(TitleDelimiters.tagOpens)
    private val tagCloseClass = TitleDelimiters.regexClass(TitleDelimiters.tagCloses)
    private val tagBracketClass = TitleDelimiters.regexClass(TitleDelimiters.tagOpens + TitleDelimiters.tagCloses)
    private val tagDashClass = TitleDelimiters.regexClass(TitleDelimiters.tagDashes)
    private val inTag = """(?:(?!\s[$tagDashClass]\s)[^$tagBracketClass])"""

    private val guestCredit = phoneRegex("""[$tagOpenClass]\s*(?:feat|ft|featuring)\b\.?\s*([^$tagBracketClass]*)[$tagCloseClass]""", RegexOption.IGNORE_CASE)

    /** Guests a title names by "with", as Spotify does: "STAY (with Justin Bieber)". */
    private val byWith = phoneRegex("""[$tagOpenClass]\s*with\s+([^\s$tagBracketClass][^$tagBracketClass]*)[$tagCloseClass]""", RegexOption.IGNORE_CASE)

    /** Who a song is recorded anew with: "Burning Love (with The Royal Philharmonic Orchestra)" is another than "Burning Love". */
    private val players = phoneRegex(
        """\b(?:orchest|orquest|orkest|philharmon|filarm|symphon|sinf[oó]n|choir|chorus|quartet|strings)""", RegexOption.IGNORE_CASE
    )

    /** [title] with the guests it names by "with" said by "feat.", as other services do, when they're [credited] with it. */
    fun sayingGuests(title: String, credited: (String) -> Boolean): String {
        val tag = byWith.find(title) ?: return title
        val guests = tag.groupValues[1]
        return if (players.containsMatchIn(guests) || !credited(guests)) title else title.replaceRange(tag.range, "(feat. $guests)")
    }

    /** A remaster said by words alone after an album's name. */
    private val remasteredLast = phoneRegex("""(?<=\S)\s++remaster(?:ed|iz(?:ed|ado|ada))?(?:\s++\d{4})?$""", RegexOption.IGNORE_CASE)

    /** An [album]'s name with its remaster in brackets, as other services write it: Deezer has "Canción Animal Remastered". */
    fun albumWithItsEdition(album: String): String {
        val name = album.trim()
        val last = remasteredLast.find(name)?.takeIf { withoutEditionTag(name) == name } ?: return album
        return "${name.take(last.range.first)} (${last.value.trim()})"
    }

    /**
     * A trailing tag that names no other recording: "Remastered 2012" and "Mono" anywhere in
     * it, a whole "Album Version" or "Original", or what film or show it's the song of,
     * "(電影《我的少女時代》主題曲)". "Live", "Acoustic" or "Remix" are other recordings, so they stay.
     */
    private val editionTag = phoneRegex(
        """(?<!\s)(?:\s++[$tagDashClass]\s++|\s*+[$tagOpenClass]\s*+)(?=$inTag*+\s*+[$tagCloseClass]?$)""" +
            """(?:$EDITION_WORDS|$inTag*\b(?:remaster(?:ed|iz(?:ed|ado|ada))?|mono|stereo)\b$inTag*+|$inTag*(?:$TIE_IN)$inTag*+)\s*+[$tagCloseClass]?$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * The [editionTag] that ends [title], as main's pattern found it, and where it was looked for from. A tag starts at
     * the last bracket that opens, or after it at one of the last two dashes, and holds no bracket that closes but one
     * it ends on, so it's looked for from there, and each pass of a long title's loop reads its end only. A dash is one
     * between spaces, or an em dash however it's spaced.
     */
    private fun editionTagIn(title: CutTitle): TagLook {
        val first = title.next(0)
        val lastCloser = title.previous(title.lineEnd() - 1)
        var dashes = 0
        var at = title.previous(title.end - 1)
        while (at > first) {
            val char = title[at]
            val next = title.next(at + 1)
            val spacedDash = char in TitleDelimiters.tagDashes && next < title.end && isPatternSpace(title[title.previous(at - 1)]) && isPatternSpace(title[next])
            val dash = spacedDash || char == EM_DASH
            // A tag holds no bracket but the one that opens it and the one that closes it at the end.
            val bracket = char in TAG_OPENS || char in TAG_CLOSES && at != lastCloser
            if (bracket || dash && ++dashes == 2) break
            at = title.previous(at - 1)
        }
        val start = title.spacesStart(maxOf(at, first))
        val (end, places) = title.lettersFrom(start)
        if (!mayNameEdition(end)) return TagLook(start, null)
        val (read, readPlaces) = asEditionReads(end, places)
        val tag = editionTag.find(read)?.range?.let { readPlaces[it.first]..readPlaces[it.last] }
        return TagLook(start, tag)
    }

    /**
     * [letters], which are at [places] in a title, as [editionTag] reads them, with where each is: each version bracket as
     * an ASCII one, and an em dash as a dash between spaces, with the spaces it lacks, which are at its place. So
     * "Song—Remastered" reads as "Song - Remastered", and the tag cut is from the em dash on.
     */
    private fun asEditionReads(letters: String, places: IntArray): Pair<String, IntArray> {
        val read = StringBuilder(letters.length)
        val readPlaces = IntArray(letters.length * LETTERS_PER_DASH)
        fun add(letter: Char, place: Int) {
            readPlaces[read.length] = place
            read.append(letter)
        }
        // Before the first letter is read as a space, so a dash there gets none: it starts the title, "—Remastered", a
        // name as "- Remastered" is, or it's where [editionTagIn] stopped looking, the second dash from the end.
        var before = ' '
        for ((index, letter) in letters.withIndex()) {
            if (letter == EM_DASH) {
                if (!isPatternSpace(before)) add(' ', places[index])
                add('-', places[index])
                if (index + 1 < letters.length && !isPatternSpace(letters[index + 1])) add(' ', places[index])
            } else {
                add(TitleDelimiters.asciiBracket(letter), places[index])
            }
            before = letter
        }
        return read.toString() to readPlaces.copyOf(read.length)
    }

    /** An em dash reads as a dash and the two spaces it may lack. */
    private const val LETTERS_PER_DASH = 3

    /** The ASCII words in [editionTag] start with these letters. Other writing still goes to the full pattern. */
    private fun mayNameEdition(text: String): Boolean {
        var wordStart = true
        for (letter in text) {
            if (letter.code > 127) return true
            if (wordStart && letter.lowercaseChar() in "amorst") return true
            wordStart = letter !in 'a'..'z' && letter !in 'A'..'Z' && letter !in '0'..'9' && letter != '_'
        }
        return false
    }

    /**
     * What [editionTagIn] found, looking from [start]: none, if it's still looked at, as a tag found is cut or says it's
     * another recording. That holds until a cut takes a letter from [start] on, as all it read but where the spaces before
     * [start] begin is from there on, and those say only where a tag would start, not if there's one.
     */
    private class TagLook(val start: Int, val tag: IntRange?)

    private const val EDITION_WORDS = """original|(?:album|single|short|original|radio)\s+(?:version|edit|mix)"""

    /** The song a film or show opens, ends or plays it in, in Chinese, Japanese or English, or its soundtrack, as K-pop says. */
    private const val TIE_IN = """主[題题][曲歌]|挿入歌|插曲|片[頭头尾]曲|\bOST\b|\btheme\s+song\b"""

    /**
     * The small words a title may say either way, "de" or "del", "el" or "la": articles and
     * prepositions, not short words with a meaning of their own, so "Blue Sky" is never "Blue Sun".
     */
    private val smallWords = setOf(
        "a", "al", "an", "and", "au", "d", "da", "das", "de", "del", "der", "des", "di", "do", "dos", "du", "e", "el", "en", "et",
        "il", "in", "l", "la", "las", "le", "les", "lo", "los", "of", "the", "un", "una", "une", "uno", "y"
    )

    /** A shorter name has to be at least this long to count when it's inside another's. */
    private const val MIN_PARTIAL_ARTIST = 5

    /**
     * The names a song may go by: its title, then, for one that's two names joined by a dash, as
     * YouTube Music gives "ミステリー・ガール - Mystery Girl", each of them. A video's whole title, said
     * again in Japanese, as Recent kept it before it was read better, goes by the song before that.
     * And a name written both ways apart by a wide space, as "悲しみがとまらない　I CAN'T STOP THE
     * LONELINESS", goes by each way.
     */
    fun titleNames(title: String): List<String> {
        val halves = title.split(" - ").map(String::trim).filter(String::isNotEmpty).takeIf { it.size == 2 && !TitleDelimiters.insideVersionBrackets(it[0], it[1]) }.orEmpty()
        return listOf(title) + listOfNotNull(MetadataParsers.beforeItInJapanese(title)) + halves + (listOf(title) + halves).flatMap(::bothWays)
    }

    /** Its two ways, when it's written in Chinese, Japanese or Korean and then in Latin letters, apart by a wide space. */
    private fun bothWays(name: String): List<String> {
        val ways = name.split(WIDE_SPACE).map(String::trim).filter(String::isNotEmpty)
        return ways.takeIf { it.size == 2 && isEastAsian(it.first()) && !isEastAsian(it.last()) && it.last().codePoints().anyMatch(Character::isLetter) }.orEmpty()
    }

    private fun isEastAsian(name: String) = scripts(name).any(EAST_ASIAN::contains)

    private const val WIDE_SPACE = '\u3000'
    internal val EAST_ASIAN = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL)

    /** Letters and digits only, no marks and no case: "Édition" and "Edition" are one word. */
    fun normalize(text: String): String = unaccented(text).replace(lettersAndDigits, "")

    /** [text] with its compatibility forms read as their plain ones: a wide "１１２" as "112", "＆" as "&", "℃" as "°C", "™" as "TM". */
    fun narrow(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)

    /**
     * A name read [narrow], with each sign a space first: a sign is a character [normalize] drops that [narrow] reads as letters or
     * digits, as "™" as "TM" or "℃" as "°C". So "Song™" reads as "Song" and "℃-ute" as "ute" whether the other side writes the
     * sign or not, where [narrow] alone reads "SongTM" and "°C-ute". A sign [narrow] keeps, as "❤", is left for [normalize] to drop.
     * A letter in a circle or a box, as "ⓘ" or "🄸", is a letter written another way, so it reads as the plain one.
     */
    fun narrowName(text: String): String = narrowName(text, " ")

    /** [text] read [narrow], with each sign [sign] first. */
    private fun narrowName(text: String, sign: String): String =
        narrow(text.codePoints().toArray().joinToString("") { code -> if (isSign(code)) sign else String(Character.toChars(code)) })

    private fun isSign(code: Int): Boolean {
        // Most of a name is ASCII (letters, digits, spaces and punctuation), letters or digits of any script, or spaces, and
        // none of these is a sign: these skip the two readings below.
        if (code < ASCII_END || Character.isWhitespace(code) || isLetterOrDigit(code)) return false
        val character = String(Character.toChars(code))
        return normalize(character).isEmpty() && normalize(narrow(character)).isNotEmpty()
    }

    // isAlphabetic, not isLetter: a letter in a circle, as "ⓘ", counts as alphabetic, so it stays a letter.
    private fun isLetterOrDigit(code: Int) = Character.isAlphabetic(code) || Character.isDigit(code)

    private const val ASCII_END = 0x80

    /** [text] with no case and without the [marks] its letters take apart into: "Édition" as "edition". */
    fun unaccented(text: String, marks: Regex = this.marks): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").lowercase(Locale.ROOT)

    /** "The" only counts as an article when it is a word of its own, so not in "Thelonious". */
    fun withoutArticle(name: String): String = name.replace(leadingArticle, "")

    /** The words written in letters and digits: another script's are what the other title spells out. */
    fun words(title: String): Set<String> = wordList(title).toSet()

    /** The words written in letters and digits, in order, as [words] reads them. */
    fun wordList(title: String): List<String> = unaccented(title).split(wordSplit).filter { it.isNotEmpty() }

    /** Keep words in other scripts too when checking which words are next to each other. */
    fun writtenWords(title: String): List<String> = unaccented(title).split(lettersAndDigits).filter { it.isNotEmpty() }

    /**
     * "Song - Remastered 2012", "Song (2003 Remaster)" and "Song (feat. A)" are the song itself; "Song
     * (Live; 2013 Remaster)" and "Song - Stereo MC's Remix" are other recordings, so they keep their tags.
     */
    fun withoutEditionTag(title: String): String = withoutEditionTag(title, GuestIn.TITLE)

    /** When looking for an artist separator, a dash in "Song feat. A - Remix" belongs to the title. */
    fun withoutVideoTags(title: String): String = withoutEditionTag(title, GuestIn.VIDEO)

    private fun withoutEditionTag(title: String, context: GuestIn): String {
        val narrow = NarrowText(title)
        // A styled letter elsewhere in the title must not change the order in which guests and editions are cut.
        val wideGuest = narrow.read !== title && featuringWord.matchesIn(narrow.read).any { !title.startsWith(it.value, narrow.start(it.range.first)) || narrow.read.startsWith(".", it.range.last + 1) && title[narrow.start(it.range.last + 1)] != '.' }
        if (!wideGuest) return withoutEditionTag(CutTitle(title), context)
        val cut = CutTitle(narrow.read)
        var since = CutTitle.ALL
        do {
            val pass = cut.cuts
            cut.cutGuests(narrow, context, since)
            since = pass
        } while (cut.cuts != since)
        val kept = if (cut.isBlank()) title else narrow.kept(cut)
        return withoutEditionTag(CutTitle(kept), context)
    }

    /** [withoutEditionTag] on [cut], which counts the steps it takes. */
    internal fun withoutEditionTag(cut: CutTitle): String = withoutEditionTag(cut, GuestIn.TITLE)

    private fun withoutEditionTag(cut: CutTitle, context: GuestIn): String {
        var guestsSince = CutTitle.ALL
        var marksSince = CutTitle.ALL
        var look: TagLook? = null
        // How many cuts there were when [look] was last found to hold.
        var lookedAt = 0
        // "Song - 2012 Remaster (Mono)" has two, and a title that's only a tag is left as it is.
        while (true) {
            val pass = cut.cuts
            cut.cutEach(guestsSince) { at, word -> guestEnd(cut, at, word, context) }
            guestsSince = pass
            val marks = cut.cuts
            cut.cutEach(marksSince) { at, mark -> markEnd(cut, at, mark) }
            marksSince = marks
            val tag = look?.takeUnless { cut.cutSince(lookedAt, it.start) } ?: editionTagIn(cut)
            lookedAt = cut.cuts
            look = tag
            val range = tag.tag
            if (range != null && words(cut.letters(range)).any { it in OTHER_RECORDING }) return cut.toString()
            // An em dash after another reads as one with the spaces it lacks, so a tag can start at the dash past the spaces
            // before it, "Song —— Remastered 2011": those spaces go with the tag, as they do before one dash.
            if (range != null) cut.cut(cut.spacesStart(range.first), range.last + 1)
            if (cut.cuts == pass || cut.isBlank()) return cut.before(pass)
        }
    }

    /**
     * [name] says it's another version of [title] by [artist]: a cover, karaoke, live, a remix… unless
     * the song's own name says so, "Bzrp Music Sessions" or "Little Mix".
     */
    fun saysAnotherVersion(name: String, title: String, artist: String, includeLive: Boolean = true): Boolean {
        val own = words(title) + words(artist)
        val versionWords = if (includeLive) VERSION_WORDS else NON_LIVE_VERSION_WORDS
        if ((words(name) - own).any { it in versionWords }) return true
        val letters = normalize(name)
        val versionMarks = if (includeLive) VERSION_MARKS else NON_LIVE_VERSION_MARKS
        return versionMarks.any { it in letters && it !in normalize(title) && it !in normalize(artist) }
    }

    /**
     * [name] says nothing but which version a song is, "Live", "En Vivo", "Acoustic Version" or "ライブ": the half after a
     * title's dash that is no name of the song.
     */
    fun isOnlyAVersion(name: String): Boolean {
        val words = wordList(name)
        return words.any(VERSION_WORDS::contains) && words.all { it in VERSION_WORDS || it in BESIDE_A_VERSION } || normalize(name) in VERSION_MARKS
    }

    /** What goes with a version's own word. */
    private val BESIDE_A_VERSION = setOf("version", "en", "ao")

    /** Live notes have the same vocabulary when they identify a take or are ignored by a broader version check. */
    val liveWords = setOf("live", "vivo", "directo")
    // Some live marks count only in an explicit note. A matching video can name a concert when that is all it says.
    private val LIVE_MARKS = mapOf("ライブ" to true, "ライヴ" to false, "现场" to false, "現場" to false,
        "演唱会" to false, "演唱會" to false, "라이브" to true)
    val liveMarks = LIVE_MARKS.keys.map(::normalize)

    /** Words a video's title has when it's another version of the song, or not the song at all. */
    private val NON_LIVE_VERSION_WORDS = setOf(
        "cover", "covers", "covered", "karaoke", "unplugged", "mtv", "session", "sessions",
        "concert", "tour", "remix", "mix", "instrumental", "inst", "acoustic", "acustico", "piano", "pianos", "guitar", "guitars",
        "bass", "drum", "drums", "chords", "tab", "tabs", "tutorial", "lesson", "practice", "reaction", "slowed",
        "reverb", "sped", "nightcore", "8d", "demo", "medley", "mashup", "amv", "mmd", "ver", "tribute", "ktv",
        "acapella", "acappella", "cappella", "capella", "8bit", "orgel", "musicbox"
    )
    private val VERSION_WORDS = NON_LIVE_VERSION_WORDS + liveWords

    /**
     * The same, as other scripts write them, found anywhere in a title; written as [normalize]
     * leaves them, which takes the marks off ブ and splits 커버 into its letters.
     */
    private val NON_LIVE_VERSION_MARKS = listOf(
        "カラオケ", "弾き語り", "歌ってみた", "演奏してみた", "弾いてみた", "叩いてみた", "ピアノ", "ギター",
        "カバー", "メドレー", "練習", "オルゴール", "アカペラ", "翻唱", "伴奏", "伴唱", "卡拉ok", "커버", "노래방"
    ).map(::normalize)
    private val VERSION_MARKS = NON_LIVE_VERSION_MARKS + LIVE_MARKS.filterValues { it }.keys.map(::normalize)

    /**
     * Whether [song] is many songs in one, which has no one song's words to find: a medley, a mashup,
     * a whole concert or album played as one, a playlist or compilation, "50 Viral Audios", or three or
     * more songs named apart by slashes.
     */
    fun manySongs(song: MusicMetadata): Boolean {
        val names = "${song.title} ${song.artist}"
        val words = wordList(names)
        if (words.any { it in MANY_SONGS_WORDS } || MANY_SONGS_MARKS.any { it in normalize(names) } || countsSongs(words)) return true
        return wholeShow.containsMatchIn(names) || song.title.split(" / ").count { it.isNotBlank() } >= MIN_SONGS_IN_A_TITLE
    }

    /** Whether [words] count songs, as "Top 20 Hits" or "50 Viral TikTok Audios" do: many of them, a few words on. */
    private fun countsSongs(words: List<String>): Boolean = words.indices.any { at ->
        (words[at].toIntOrNull() ?: 0) >= MIN_SONGS_COUNTED && words.subList(at + 1, minOf(words.size, at + 1 + COUNTED_WITHIN)).any { it in SONGS_COUNTED }
    }

    private val MANY_SONGS_WORDS = setOf(
        "medley", "medleys", "mashup", "megamix", "potpourri", "popurri", "popurris", "enganchados",
        "playlist", "playlists", "compilation", "compilacion", "compilado", "compilacao", "recopilacion"
    )

    /** What a count of many songs counts. */
    private val SONGS_COUNTED = setOf("songs", "hits", "audios", "tracks", "canciones", "temas", "exitos", "musicas", "cancoes", "chansons", "titres", "lieder")
    private const val MIN_SONGS_COUNTED = 10
    private const val COUNTED_WITHIN = 3
    private val MANY_SONGS_MARKS = listOf("メドレー", "串烧", "串燒", "메들리").map(::normalize)

    /** A whole show or album as one, in the languages its uploads are named in: "Full Concert", "(Recital Completo)". */
    private val wholeShow = phoneRegex(
        """(?<![\p{L}\p{N}])(?:(?:full|complete|whole|entire)\s+(?:concert|show|album|live\s+show|set)|""" +
            """(?:concierto|recital|show|[áa]lbum|disco|concerto|konzert|concert)\s+(?:completo|completa|entero|inteiro|integral|komplett|complet|intero))(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE
    )

    private const val MIN_SONGS_IN_A_TITLE = 3

    /** Words in a tag that make it another recording, though it also says it's remastered or in mono. */
    private val OTHER_RECORDING = setOf(
        "live", "vivo", "directo", "concert", "concierto", "remix", "remixes", "acoustic", "acustico", "acustica", "acoustique", "demo",
        "demos", "instrumental", "instrumentals", "unplugged", "karaoke", "cover", "covers", "session", "sessions", "acapella", "acapellas",
        "acappella", "acappellas", "cappella", "cappellas"
    )

    /**
     * "A & B feat. C" is credited as just "A" on some services, so each name counts on its own,
     * and "The" doesn't count. The whole credit counts too, for a name that holds a separator:
     * "125, Rue Montmartre" is one artist, not a "125" and a "Rue Montmartre". The credit is read [narrowName], so a wide "１１２"
     * is "112", "Ａ ＆ Ｂ" is two and "Name™" is "Name". Compare these with text read the same way.
     */
    fun artists(credit: String): Set<String> {
        val narrow = narrowName(credit)
        val list = if (knownBand.containsMatchIn(narrow)) asList(narrow) else narrow
        return (namesIn(list) + artistName(narrow)).filter { it.isNotEmpty() }.toSet()
    }

    /** Each name in a credit read [narrowName], as [artists] reads them, but not the whole of it. */
    private fun namesIn(narrow: String) = artistNames(narrow).flatMap { it.split(conjunction) }.map(::artistName)

    /**
     * As [artists], but [whole], where [credit] holds it, is one name, separators and all: "AC / DC & Guest" is an
     * "AC/DC" and a "Guest", not an "AC" and a "DC", once a service is known to credit "AC/DC" whole (Issue #1474). It's
     * found as [wholeArtist] compares names, as the matcher found it whole, and only from one name's start to another's
     * end: "MAC/DC" holds no "AC/DC". Where it holds none of it, or there's none, it's as [artists]. The credit is read
     * [narrowName] first, as [artists] reads it, so "ＡＣ／ＤＣ ＆ Guest" holds an "AC/DC" too.
     */
    fun artists(credit: String, whole: String?): Set<String> {
        val name = wholeArtist(whole.orEmpty())
        if (name.isEmpty()) return artists(credit)
        val written = narrowName(credit)
        val narrow = if (knownBand.containsMatchIn(written)) asList(written) else written
        val cuts = separatorsIn(narrow)
        // Where each name between the separators starts, and where it ends.
        val starts = listOf(0) + cuts.map { it.last + 1 }
        val ends = cuts.map { it.first } + narrow.length
        val said = SaidTogether(narrow, starts, ends)
        val names = mutableListOf<String>()
        var at = 0
        while (at < starts.size) {
            // The fewest names from here that together are all of it.
            val last = said.lastOf(name, at)
            names += if (last == null) narrow.substring(starts[at], ends[at]).trim().split(conjunction) else listOf(narrow.substring(starts[at], ends[last]))
            at = (last ?: at) + 1
        }
        return (names + written).map(::artistName).filter { it.isNotEmpty() }.toSet()
    }

    /**
     * The letters of a credit's names, from [starts] to [ends] in [narrow], in one text. A credit can list thousands of guests, so
     * what several of them say together is looked up here instead of read again for each.
     */
    private class SaidTogether(private val narrow: String, private val starts: List<Int>, private val ends: List<Int>) {
        private val said = StringBuilder()
        // Where in it each name's letters start, and where they end.
        private val from = mutableListOf<Int>()
        private val to = mutableListOf<Int>()

        init {
            for ((at, next) in (starts.drop(1) + narrow.length).withIndex()) {
                from += said.length
                said.append(normalize(narrow.substring(starts[at], ends[at])))
                to += said.length
                said.append(normalize(narrow.substring(ends[at], next)))
            }
        }

        /** The first name that ends all of [name], from the name [at] on, with or without an article before; null if none does. */
        fun lastOf(name: String, at: Int): Int? = listOf(0, ARTICLE.length).firstNotNullOfOrNull { article ->
            val end = from[at] + article + name.length
            // Names of no letters end where the one before them does. A search that never says it found one gives the first.
            val last = -to.binarySearch(at) { if (it < end) -1 else 1 } - 1
            last.takeIf {
                to.getOrNull(last) == end && said.startsWith(name, from[at] + article) &&
                    leadingArticle.containsMatchIn(narrow.substring(starts[at], ends[last])) == article > 0
            }
        }
    }

    /** All of [credit] as one name, as [artists] reads the whole credit, whatever width, accents, case or spaces write it. */
    fun wholeArtist(credit: String): String = artistName(narrowName(credit))

    /**
     * A service may have no result to tell us that a separator belongs to a band. Keep these groups together even then,
     * without a network request per lookup (MusicBrainz groups 66c662b6-6e2f-4930-8610-912e24c63ed1 and
     * 5d02f264-e225-41ff-83f7-d9b1f0b1874a). Keep the sign in the comparison: "AC/DC" says nothing about "A/CDC".
     */
    private val knownBand = phoneRegex("""\b(?:AC\s*+/\s*+DC|Simon\s*+&\s*+Garfunkel)\b""", RegexOption.IGNORE_CASE)

    fun bandName(credit: String): String? {
        if (credit.none { it in "/&／＆" }) return null
        val lead = withoutGuests(credit).trim()
        return lead.takeIf { knownBand.matches(withoutArticle(narrowName(it))) }
    }

    // Hide the separator only while finding cuts. Their places still point into the credit as written.
    private fun keepBands(read: String) = knownBand.replaceEach(read) { it.value.replace('/', '-').replace('&', '-') }

    /** A lookup by name needs the band itself, never a piece of its name. */
    fun lookupArtists(credit: String): List<String> {
        val band = bandName(credit) ?: leadArtist(credit)?.let(::bandName)
        return if (band == null) artistNames(credit) else listOf(band)
    }

    /** What to ask for where a service indexes the first artist only. */
    fun firstArtist(credit: String): String? = lookupArtists(credit).firstOrNull()

    /** Each name in a credit, split on the separators services use between them, wide ones too, as "＆" or "ｆｅａｔ．". */
    fun artistNames(credit: String): List<String> {
        val names = ArrayList<String>()
        var start = 0
        fun name(end: Int) {
            val name = credit.substring(start, end).trim()
            if (name.isNotEmpty()) names += name
        }
        for (separator in separatorsIn(credit)) {
            name(separator.first)
            start = separator.last + 1
        }
        name(credit.length)
        return names
    }

    /**
     * Where in [credit] as written each separator between its names is, found in its [NarrowText] reading, so a wide "＆" is
     * one, and only between characters as a person sees them: "&\u0301" is no "&". An "x" or a sign with no name before it
     * is part of the first name: "X JAPAN" and "&TEAM" are one name each, in any width. But a guest's "feat", "ft" or
     * "featuring" there says a guest, so "feat Corvo" is Corvo, and a credit of only separators, "&", names no one, as on
     * main. [artistNames] and [ArtistBefore] split on them.
     */
    private fun separatorsIn(credit: String): List<IntRange> {
        val narrow = NarrowText(credit)
        // Where the first name starts, as trimming reads it: a separator from there on has none before it. The pattern's
        // own leading spaces aren't enough, as it reads a control character, U+001C to U+001F, as no space.
        val named = credit.indexOfFirst { !it.isWhitespace() }
        // Where the last name ends: a separator past it has no name after it.
        val ended = credit.indexOfLast { !it.isWhitespace() }
        val separators = ArrayList<IntRange>()
        for (found in artistSeparator.matchesIn(keepBands(narrow.read))) {
            val range = found.range
            val start = narrow.start(range.first)
            val end = narrow.start(range.last + 1)
            // A guest's marker is the one separator of more than a letter: "x" is one, and the signs none.
            val splits = named < start || found.value.count(Char::isLetter) > 1 || ended < end
            if (splits && narrow.breaksAt(range.first) && narrow.breaksAt(range.last + 1)) separators += start until end
        }
        return separators
    }

    /** The same name, whatever punctuation, spacing, accents or case write it. */
    fun same(one: String, other: String): Boolean = sameName(withoutEditionTag(one), withoutEditionTag(other))

    /**
     * [one] and [other] read as one name. A name of marks only, as "♪♪♪", has no letters for [normalize] to keep, so it's
     * the same only as those marks: "♪" and "★" are other songs, and so are "÷ (Deluxe)" and "+ (Deluxe)", with a note after.
     */
    fun sameName(one: String, other: String): Boolean {
        if (normalize(one) != normalize(other)) return false
        val names = listOf(bareTitle(one), bareTitle(other))
        return names.any { normalize(it).isNotEmpty() } || marks(names[0]) == marks(names[1])
    }

    private fun marks(name: String) = narrow(name).filterNot(Char::isWhitespace)

    /**
     * [name] with its kanji written as China writes them, so a name NetEase writes so reads as the
     * same; as it is before Android 10, which can't.
     */
    fun asChinaWrites(name: String): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && name.any(Readings::isHan)) ChinasKanji.write(name) else name

    /**
     * Android's way of writing kanji as China does, 终 for 終 and 仆 for 僕, where it has one.
     * Kanji Japan simplified its own way, 楽 for 樂, it leaves.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private object ChinasKanji {
        private val kanji: Transliterator? = runCatching { Transliterator.getInstance("Hant-Hans") }.getOrNull()

        fun write(name: String): String = kanji?.let { synchronized(it) { it.transliterate(name) } } ?: name
    }

    /**
     * [one] and [other] are one name but for some kanji, as NetEase writes Japanese titles with
     * China's characters, "终わらない歌" for "終わらない歌": each kanji where the other has one,
     * and most of the name the same.
     */
    fun sameButKanji(one: String, other: String): Boolean {
        // Some kanji take two characters, as "𠮷" does.
        val first = normalize(withoutEditionTag(one)).codePoints().toArray()
        val second = normalize(withoutEditionTag(other)).codePoints().toArray()
        if (first.size != second.size) return false
        val differ = first.indices.filter { first[it] != second[it] }
        return differ.all { isKanji(first[it]) && isKanji(second[it]) } && differ.size * 2 < first.size
    }

    private fun isKanji(code: Int) = Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN

    /**
     * [candidate] is the recording [title] names, also when it says what version that is other
     * than in its name: "Song (Remix)" is "Song (2022 Remix)", or "Song" on the album "NEVER
     * ENDING SUMMER REMIX". The original "Song", on an album that doesn't say so, is another, and
     * so is "Song (Remix) [Sped Up]".
     */
    fun sameVersion(title: String, candidate: String, album: String = ""): Boolean {
        if (same(title, candidate)) return true
        val named = withoutEditionTag(title).trim()
        val bare = bareTitle(named)
        val song = withoutEditionTag(candidate)
        val bareSong = bareTitle(song)
        if (bare == named || !sameName(bare, bareSong) || !Takes.sounds(title).containsAll(Takes.sounds(candidate))) return false
        // What the tags say, "(Remix)", has to be said there too, in the notes: "Live Forever" isn't "Live Forever (Live)".
        val version = versionWords(named.removePrefix(bare))
        val said = listOf(candidate.trim().removePrefix(bareSong), album).flatMap { spelledOut(it) + Takes.labelsInEnglish(it).filterNotNull() }
        if (version.isEmpty() || !said.containsAll(version)) return false
        // "Song" on "Song (Part 2)" can leave the part to the album. "Hits 1" cannot change a track's part.
        return parts(wordList(candidate)).containsAll(parts(version)) || sameName(bare, song) && same(named, album)
    }

    /** The words of a title's [notes], or what they say in another script when that's all they say, as "(ライブ)" does. */
    private fun versionWords(notes: String): List<String> = spelledOut(notes).ifEmpty {
        val labels = Takes.labelsInEnglish(notes)
        labels.filterNotNull().takeIf { it.size == labels.size }.orEmpty()
    }

    /** The words of a title's [notes], with "Ver." as the "Version" it stands for. */
    private fun spelledOut(notes: String): List<String> = wordList(notes).map { if (it == "ver") "version" else it }

    private fun parts(words: List<String>) = words.zipWithNext().filter { (label) -> label == "pt" || label == "part" }.toSet()

    /**
     * The song a cover covers, when its title says it's one: "Song (Cyberpunk Shamisen Cover)", "Song -
     * Acoustic Cover", "曲 (歌ってみた)". A karaoke track's may name whose it is, "Song (In the Style of
     * Artist)". Null for a title that doesn't say so, which is the artist's own song.
     */
    fun coverOf(title: String): Covered? {
        val tag = bracketTags(title, COVER_OPENS, COVER_CLOSES).firstOrNull { coverWords.containsMatchIn(title.substring(it)) }
            ?: coverAfterDash(title) ?: return null
        val song = bareTitle(title.substring(0, tag.first)).ifEmpty { return null }
        // Where tags hold tags, the name ends at one, "(In the Style of Artist (Live))"; where not, at the tag's end.
        val by = if (bracketsInOrder(title, COVER_OPENS, COVER_CLOSES)) coverByOwnName else coverBy
        // Read with ASCII brackets, letter for letter, and taken from the tag as it's written.
        val said = title.substring(tag)
        val name = by.find(TitleDelimiters.asciiBrackets(said))?.groups?.get(1)?.range?.let(said::substring)
        return Covered(song, name?.trim()?.ifEmpty { null })
    }

    /**
     * "Song - Acoustic Cover": a dash between spaces, or an em dash however it's spaced, then a cover's words on the last
     * line with no dash between, to the end. Main read it with a pattern that tried each dash and took time squared on a
     * long title, as on a phone each new look copies the title first: here each of the words on the last line is read
     * once, with the last dash before it, by one look along it.
     */
    private fun coverAfterDash(title: String): IntRange? {
        val end = lineEnd(title)
        var lineStart = end
        while (lineStart > 0 && !isLineBreak(title[lineStart - 1])) lineStart--
        // Words on the last line end before its line break, if any: what's after [end] is that line break alone.
        val marks = TrailingMarks(title)
        val words = coverWords.toPattern().matcher(title)
        var found = words.find(lineStart)
        while (found) {
            // The space after the dash comes before the words, which start with a letter.
            coverTagStart(title, marks.dashBefore(words.start()))?.let { return it until end }
            found = words.find()
        }
        return null
    }

    /**
     * Where a cover's tag starts at [dash] in [title], or null: at the space before a dash between spaces, and at an em
     * dash after the name, or the space before it, however it's spaced.
     */
    private fun coverTagStart(title: String, dash: Int): Int? = when {
        isBetweenSpaces(title, dash) -> dash - 1
        // At the start, "——Cover", the tag is all of it, which names no song.
        dash > 0 && title[dash] == EM_DASH -> emDashesStart(title, dash).let { first -> if (first > 0 && isPatternSpace(title[first - 1])) first - 1 else first }
        else -> null
    }

    /** The first of the em dashes that end at [dash], one after another, as Chinese writes a dash: "——". */
    private fun emDashesStart(text: String, dash: Int): Int {
        var first = dash
        while (first > 0 && text[first - 1] == EM_DASH) first--
        return first
    }

    /** Whether [text], after a dash, says which recording it is: a recording note, "Live at Wembley", or an edition. */
    private fun namesRecording(text: String): Boolean =
        RecordingNotes(text).isNote(0, text.length, true) || editionTag.containsMatchIn("x - " + TitleDelimiters.asciiBrackets(text))

    /**
     * Whether [title] says no one sings in the recording: "Song (Instrumental)", "Song - Inst.", "曲 (伴奏版)",
     * "曲 off vocal ver.". Not a karaoke track's or a cover's, which is sung along to, by its title or a karaoke label's name, nor one that says a voice
     * is in it too, "Song (Vocal & Instrumental)", or names a singer after the tag, "Song (Instrumental Mix) [feat. Singer]". Nor a tag that names a
     * part of it, "(with Instrumental Break)", or something else, "(Live at MIT Inst.)", "- Live at the Instrumental Hall", nor a song of that name,
     * "Band - Instrumental" by Band, or by their channel, "BandVEVO", nor one that says it isn't, "(Not Instrumental)", or names who
     * made it, "(Prod. Instrumental)", nor one with a singer after it, "Song (Instrumental) ft. Singer", "... with Singer", "... x Singer".
     * Of 2,551 song names the iTunes Store gave, all that say so are instrumentals (Issue #861).
     */
    fun saysInstrumental(title: String, artist: String): Boolean {
        // Written in full-width or half-width letters, "（Ｉｎｓｔ）" or "ｵﾌﾎﾞｰｶﾙ", it says the same. It's read as the artist's name is,
        // so "℃-ute - Instrumental" by ℃-ute starts with their name.
        val name = narrowName(title)
        if (sungAlong(name, artist) || coverOf(name) != null || voiceIn.containsMatchIn(name)) return false
        // A guest named before the tag is the song's, "Song (feat. Guest) [Instrumental]"; after it, they sing in this mix.
        val lastSinger = singerAfter.matchesIn(name).lastOrNull()?.range?.first ?: -1
        fun says(tag: MatchResult) = onlyInstrumental(tag.groupValues[1]) && tag.range.first > lastSinger
        // What follows "Artist - " is the song's name, not a tag; a video's channel is named for the artist.
        val by = artist.replace(channel, "")
        val before = if (by.isBlank()) null else ArtistBefore(name, by)
        return bracketTag.matchesIn(name).any(::says) || dashTag.matchesIn(name).any { says(it) && before?.isTheirs(it.range.first) != true } ||
            offVocalAtEnd.containsMatchIn(name)
    }

    /**
     * Whether what's before each dash of [name] is by the artist [by], including any artist it names up to it, asked of its
     * dashes in order, those after a space and the tildes that [dashTag] finds. On a phone each look copies what it reads,
     * and reading the title up to each of many dashes again took time squared: this reads each part of it once. A dash or
     * a tilde starts no letter, mark or word of what's before it, so what's before one reads as the start of what's before
     * the next: the names that end before it stay, and the last name and the whole only go on.
     */
    internal class ArtistBefore private constructor(
        private val name: String,
        private val by: String,
        withBandJoins: Boolean,
    ) {
        constructor(name: String, by: String) : this(name, by, withBandJoins = false)

        private val theirs = artists(by).toList()
        private val longest = theirs.map(String::length).maxOrNull() ?: 0
        private val bandAt = if (withBandJoins) null else bandEnd(name)
        private var withBand: ArtistBefore? = null

        /** Once a name ended by a separator or a conjunction is theirs, it's before each later dash too. */
        private var settled = theirs.isEmpty()
        private val whole = Letters(leadingArticle.find(name)?.value?.length ?: 0)
        private val separators = (if (withBandJoins) bandSeparatorsIn(name) else separatorsIn(name)).iterator()
        private var separator = separators.nextOrNull()
        private var piece = Piece(0)

        /** Whether what's before [dash], the next dash asked of, is by them. */
        fun isTheirs(dash: Int): Boolean {
            if (bandAt != null && dash >= bandAt) {
                val split = withBand ?: ArtistBefore(name, by, withBandJoins = true).also { withBand = it }
                return split.isTheirs(dash)
            }
            var ended = separator
            // A separator that ends where the dash starts ends a name before it too: "A, B x - Song".
            while (!settled && ended != null && ended.last + 1 <= dash) {
                settled = partsAreTheirs(piece.text.trim())
                separator = separators.nextOrNull()
                piece = Piece(ended.last + 1)
                ended = separator
            }
            if (settled) return true
            whole.readTo(dash)
            return whole.areTheirs(0) || piece.isTheirs(dash)
        }

        /** Whether a name between separators, or one of the names a conjunction joins in it, is theirs, as [artists] splits it. */
        private fun partsAreTheirs(piece: String) = piece.split(conjunction).any(::nameIsTheirs)

        /** Whether [part] is a name of theirs; an empty one is none of theirs, as [isOneOf] says, which [artists] leaves none of. */
        private fun nameIsTheirs(part: String) = isOneOf(normalize(part.replace(leadingArticle, "")), theirs)

        /** The name from the last separator on, as [artistNames] trims it, and the names a conjunction joins in it. */
        private inner class Piece(start: Int) {
            private val end = separator?.first ?: name.length

            /** The name up to the next separator, read whole once that's before a dash. */
            val text = name.substring(start, end)
            private val trimmed = (start until end).firstOrNull { !name[it].isWhitespace() } ?: end
            private val joins = conjunction.matchesIn(name.substring(trimmed, end)).iterator()
            private var join = joins.nextOrNull()
            private var partStart = trimmed
            private var part = Letters(trimmed)

            fun isTheirs(dash: Int): Boolean {
                var until = dash
                while (until > trimmed && name[until - 1].isWhitespace()) until--
                var next = join
                while (!settled && next != null && trimmed + next.range.last < until) {
                    settled = nameIsTheirs(name.substring(partStart, trimmed + next.range.first))
                    partStart = trimmed + next.range.last + 1
                    part = Letters(partStart)
                    next = joins.nextOrNull()
                    join = next
                }
                if (settled) return true
                // A conjunction that ends past the trimmed name joins there too if its word and a space are in it: then the last name is
                // empty. The trimmed name ends in a space of its only after the word, as nothing but spaces is before the dash after it.
                if (next != null && next.range.contains(until - 1 - trimmed) && isPatternSpace(name[until - 1])) {
                    return nameIsTheirs(name.substring(partStart, trimmed + next.range.first))
                }
                part.readTo(dash)
                val article = leadingArticle.containsMatchIn(name.substring(partStart, minOf(until, partStart + ARTICLE.length + 1)))
                return part.areTheirs(if (article) normalize(name.substring(partStart, partStart + ARTICLE.length)).length else 0)
            }
        }

        /** The letters of [name] from [from] on, as [normalize] reads them, read on to each dash, and which of theirs are in them. */
        private inner class Letters(from: Int) {
            private val letters = StringBuilder()
            private var read = from
            private var drop = 0
            private val lookFrom = IntArray(theirs.size)
            private val found = BooleanArray(theirs.size)

            /** On to [dash], which is never before the dash read to last, as dashes are asked of in order. */
            fun readTo(dash: Int) {
                letters.append(normalize(name.substring(read, dash)))
                read = dash
            }

            /**
             * Whether these letters but the first [drop], which an article took, are a name of theirs, as [isOneOf] says. An article
             * is seen once a letter is after it, so the drop changes only from none to its, and before that the letters are at most
             * its own, too few to hold a name: none is found yet to forget.
             */
            fun areTheirs(drop: Int): Boolean {
                if (drop != this.drop) {
                    this.drop = drop
                    lookFrom.fill(drop)
                }
                val length = letters.length - drop
                if (length <= longest) return isOneOf(letters.substring(drop), theirs)
                // Longer than each of theirs, they are theirs only with one of theirs in them, which stays as they go on.
                return theirs.indices.any(::holds)
            }

            private fun holds(index: Int): Boolean {
                val wanted = theirs[index]
                if (!found[index] && wanted.length >= MIN_PARTIAL_ARTIST) {
                    found[index] = letters.indexOf(wanted, lookFrom[index]) >= 0
                    // On, from where one of theirs could start and end past what's been looked at.
                    lookFrom[index] = maxOf(drop, letters.length - wanted.length)
                }
                return found[index]
            }
        }

        private fun <T> Iterator<T>.nextOrNull() = if (hasNext()) next() else null
    }

    /** Whether [title] or [artist] says it's a track to sing along to, which shows the song's words: see [singAlong]. */
    fun sungAlong(title: String, artist: String): Boolean = listOf(narrow(title), artist).any(singAlong::containsMatchIn)

    /**
     * Whether an [album]'s name says it's of instrumentals, "Album (Instrumentals)", "Album (Off Vocal Ver.)", "专辑 (伴奏版)",
     * "Album (Karaoke Version)", "Album (Backing Tracks)": its recordings are named as the sung ones. "Inst." and "MR", short
     * for other words too, say so only as a whole tag, "Album (Inst.)", "Album (MR)".
     */
    fun albumOfInstrumentals(album: String): Boolean {
        val name = narrow(album).replace(instrumentals, "")
        return instrumentalWord.matchesIn(name).any { !shortForm.matches(it.value) } || accompaniment.containsMatchIn(name) ||
            (bracketTag.matchesIn(name) + dashTag.matchesIn(name)).any { onlyInstrumental(it.groupValues[1]) }
    }

    /** Whether a [tag], what's in brackets or after a dash, says the whole recording is an instrumental. */
    private fun onlyInstrumental(tag: String): Boolean {
        val said = instrumentalWord.find(tag) ?: return false
        val rest = words(tag.removeRange(said.range))
        if (rest.any { it in PART_WORDS || it in NOT_SAID }) return false
        // "Inst." and "MR" are short for other words too, so they say it alone, or with "Ver." only.
        return !shortForm.matches(said.value) || rest.all { it in SAYS_VERSION }
    }

    /** A cover's song: its [title], and its [artist] when the cover's title names them. */
    data class Covered(val title: String, val artist: String?)

    private const val COVER_WORDS = """\bcover(?:ed)?\b|\bin the style of\b|\boriginally (?:performed )?by\b|\bmade famous by\b|カバー|歌ってみた|翻唱|커버"""
    private val coverWords = phoneRegex("""(?:$COVER_WORDS)""", RegexOption.IGNORE_CASE)

    private val COVER_OPENS = TitleDelimiters.versionOpens
    private val COVER_CLOSES = TitleDelimiters.versionCloses
    private val DASHES = TitleDelimiters.DASHES

    /** Whose song it is, up to the end of the tag, read with ASCII brackets: the version brackets are written so first. */
    private val coverCloseClass = TitleDelimiters.regexClass(TitleDelimiters.CLOSES.take(3))
    private val coverBracketClass = TitleDelimiters.regexClass(TitleDelimiters.OPENS.take(3) + TitleDelimiters.CLOSES.take(3))
    private val coverBy = phoneRegex("""(?:$COVER_BY)\s+([^$coverCloseClass]+)""", RegexOption.IGNORE_CASE)

    /** The same, up to the start of a tag inside it too, "(In the Style of Artist (Live))". */
    private val coverByOwnName = phoneRegex("""(?:$COVER_BY)\s+([^$coverBracketClass]+)""", RegexOption.IGNORE_CASE)
    private const val COVER_BY = """in the style of|originally (?:performed )?by|made famous by|cover of"""

    /**
     * A word saying no one sings, not inside another word, nor the end of one joined by a hyphen, "Show-Off Vocal".
     * A word in Chinese or Japanese may say "version" after it, "伴奏版".
     */
    private val instrumentalWord = phoneRegex(
        """(?<![\p{L}\p{N}])(?<![\p{L}\p{N}]-)(?:instrumentale?|inst\.?|off[ -]?vocal|(?-i:MR)|인스트루멘탈|""" +
            """(?:伴奏|オフボーカル|纯音乐|純音樂|純音楽)(?:版本?|バージョン)?)(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE
    )
    private val shortForm = phoneRegex("""inst\.?|MR""", RegexOption.IGNORE_CASE)
    private val instrumentals = phoneRegex("""(?<=instrumental)s\b""", RegexOption.IGNORE_CASE)

    /** A voice in the recording, other than in "off vocal": "(Vocal Mix)", "(A Cappella & Instrumental)". */
    private val voiceIn = phoneRegex("""(?<!off )(?<!off-)\bvocals?\b|\ba[ -]?capp?ella\b""", RegexOption.IGNORE_CASE)

    /**
     * What a tag naming a part of a song, or what it's from, or where it was played, says: "(with Instrumental Break)", "(From the film
     * Instrumental)", "- Live at the Instrumental Hall".
     */
    private val PART_WORDS = setOf("with", "intro", "outro", "break", "interlude", "bridge", "from", "film", "movie", "live", "hall")

    /** What says a tag isn't the recording's: "(Not Instrumental)", or names who made it, "(Prod. Instrumental)". */
    private val NOT_SAID = setOf("not", "non", "prod", "produced")

    /**
     * Where a singer may be named, in brackets or not: "[feat. Singer]", "ft. Singer", "with Singer", "x Singer". Each
     * place, as it reads no letter: one after a tag names a singer after it. A tag starts with a bracket, a dash or a
     * tilde, which no singer's word is, so one isn't named at the start of what follows it.
     */
    private val singerAfter = phoneRegex("""(?=[\s$tagOpenClass](?:feat\.?|ft\.?|featuring|with|x|×)\s+\S)""", RegexOption.IGNORE_CASE)

    /** An album of tracks to sing over, "(Karaoke Version)", "(Backing Tracks)", "(Minus One)". */
    private val accompaniment = phoneRegex("""karaoke|カラオケ|\bbacking tracks?\b|\bminus ones?\b""", RegexOption.IGNORE_CASE)

    /** What YouTube adds to an artist's name for their channel: "BandVEVO", "Band - Topic". */
    private val channel = phoneRegex("""VEVO$|$SPACES_START\s*+-\s*+Topic$""")
    private val SAYS_VERSION = setOf("ver", "version", "versao")

    /** What's in brackets, of any kind Chinese and Japanese titles use, once full-width ones are written as others. */
    private val normalizedOpenClass = TitleDelimiters.regexClass(TitleDelimiters.normalizedOpens)
    private val normalizedCloseClass = TitleDelimiters.regexClass(TitleDelimiters.normalizedCloses)
    private val bracketTag = phoneRegex("""[$normalizedOpenClass]([^$normalizedOpenClass$normalizedCloseClass]*)[$normalizedCloseClass]""")

    /** What follows a dash, or a tilde, which a Japanese title may put right after its name: "曲〜伴奏〜". */
    private val dashTag = phoneRegex("""(?:(?<=\s)[$tagDashClass]\s?|[~〜])([^$tagDashClass~〜]*)""")

    /**
     * "Off vocal" ending the title with nothing around it, after a name in Chinese, Japanese or Korean, "曲 Off Vocal",
     * or with "ver." after it, "Song off vocal ver.": "Kiss Off Vocal" may be the song "Kiss Off" sung.
     */
    private val offVocalAtEnd = phoneRegex(
        """(?:(?<=[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff\uac00-\ud7af])\s*off[ -]?vocal(?:\s+ver(?:sion|\.)?)?|\soff[ -]?vocal\s+ver(?:sion|\.)?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    /**
     * A track made to sing along to, as karaoke labels name theirs, "Song (Made Popular By Singer) [Instrumental Version]"
     * by "Party Tyme Karaoke", or one shown with the words, "(Instrumental + Lyrics)", or to sing over, "(Minus One)",
     * "(Backing Track)". These show the words of the song they play, as before; whether they should is still to be decided (Issue #922).
     */
    private val singAlong = phoneRegex("""karaoke|カラオケ|\bmade popular by\b|\blyrics?\b|\bsing[- ]?along\b|\bminus one\b|\bbacking track\b""", RegexOption.IGNORE_CASE)

    /** The name without what it adds in brackets or after a dash: "Song (2018 Remix) (2024 Remaster)" is "Song". */
    fun bareTitle(title: String): String {
        val text = title.trim()
        // It's text up to [end], and the line break that ended it if a tag ended before that, as "$" may. Kept in
        // place as each tag goes, with where each bracket and dash before a place is, so a long title is read once.
        val marks = TrailingMarks(text)
        var end = beforeLineBreak(text, text.length)
        var lineBreak = text.substring(end)
        while (true) {
            val (start, afterDash) = marks.tagStart(end, lineBreak) ?: break
            // A tag that runs to the very end takes the spaces before it, and leaves the line break before those, if any.
            val toTheEnd = afterDash || lineBreak.isEmpty()
            if (!toTheEnd) {
                end = start
                continue
            }
            val kept = trimmedEnd(text, start)
            if (kept == 0) break
            end = beforeLineBreak(text, kept)
            lineBreak = text.substring(end, kept)
        }
        return text.substring(0, end) + lineBreak
    }

    /** [end], or right before the line break that [text] has there. */
    private fun beforeLineBreak(text: String, end: Int) = if (end > 0 && isLineBreak(text[end - 1])) end - 1 else end

    private fun trimmedEnd(text: String, end: Int): Int {
        var at = end
        while (at > 0 && text[at - 1].isWhitespace()) at--
        return at
    }

    /**
     * Where a [bareTitle]'s last tag starts, as the pattern `(?:\s*[(\[][^()\[\]]*[)\]]|\s+[-–]\s+[^-–]*)$` found it in
     * the text up to a place: a tag in brackets ends right before it, or before the line break that ends it, and a part
     * after a dash runs from the last dash to the very end, line break and all. With whether it's after a dash. The
     * brackets are any [TitleDelimiters.versionBrackets], and the dash may be an em dash. Between spaces it sets a tag
     * apart, as a dash does; unspaced on a side, only where a recording note or an edition follows it, "Song—Live", as it
     * joins two words otherwise, "Love—Hate", and is a letter of the name, as main read it. A tag after a run of em
     * dashes, as Chinese writes a dash, "后来——Live", starts at the first.
     */
    private class TrailingMarks(private val text: String) {
        private val lastBracket = IntArray(text.length + 1)
        private val lastDash = IntArray(text.length + 1)

        /** The last dash before each place, an em dash that joins words aside. */
        private val lastTagDash = IntArray(text.length + 1)

        init {
            // Where what follows each place stops, at the next dash or the next bracket that opens: what an em dash
            // sets apart is read to there, so each letter is read for one em dash at most.
            val stop = IntArray(text.length + 1) { text.length }
            for (at in text.indices.reversed()) stop[at] = if (text[at] in DASHES || text[at] in TAG_OPENS) at else stop[at + 1]
            var bracket = -1
            var dash = -1
            var tagDash = -1
            for (at in text.indices) {
                lastBracket[at] = bracket
                lastDash[at] = dash
                lastTagDash[at] = tagDash
                if (text[at] in TitleDelimiters.versionBrackets) bracket = at
                if (text[at] in DASHES) dash = at
                if (text[at] in DASHES && !joinsWords(at, stop)) tagDash = at
            }
            lastBracket[text.length] = bracket
            lastDash[text.length] = dash
            lastTagDash[text.length] = tagDash
        }

        /** Whether the dash at [at] is an em dash that joins two words: unspaced on a side, with no note or edition after it. */
        private fun joinsWords(at: Int, stop: IntArray): Boolean {
            if (text[at] != EM_DASH) return false
            val spaced = at > 0 && isPatternSpace(text[at - 1]) && at + 1 < text.length && isPatternSpace(text[at + 1])
            return !spaced && !namesRecording(text.substring(at + 1, stop[at + 1]))
        }

        /** The last dash before [place], or -1. */
        fun dashBefore(place: Int) = lastDash[place]

        /** In the text up to [end], then [lineBreak]: what's left once tags that ended before that line break went. */
        fun tagStart(end: Int, lineBreak: String): Pair<Int, Boolean>? {
            val open = if (end > 0 && text[end - 1] in TAG_CLOSES) lastBracket[end - 1] else -1
            val inBrackets = if (open >= 0 && text[open] in TAG_OPENS) spacesStart(text, open) else Int.MAX_VALUE
            val dash = lastTagDash[end]
            // The space after the dash is in the text up to [end], not one a tag in brackets after it had, or it's the
            // line break: on a phone `\s` reads U+0085 as a space, which trimming leaves. An em dash left here needs no
            // spaces, only something after it.
            val after = if (dash < end - 1) text.getOrNull(dash + 1) else lineBreak.firstOrNull()
            val setsApart = dash > 0 && (isPatternSpace(text[dash - 1]) && after?.let(::isPatternSpace) == true || text[dash] == EM_DASH && after != null)
            val afterDash = if (setsApart) spacesStart(text, emDashesStart(text, dash)) else Int.MAX_VALUE
            return when {
                afterDash < inBrackets -> afterDash to true
                inBrackets < Int.MAX_VALUE -> inBrackets to false
                else -> null
            }
        }
    }

    /**
     * Whether [one] and [other] are releases of one song, as Shazam calls the song an app plays "Song (Live
     * at Home)": by one artist, and one name but for what each adds after it. Another song isn't, however
     * near where the song is it's heard.
     */
    fun releasesOfOneSong(one: MusicMetadata, other: MusicMetadata): Boolean =
        same(bareTitle(one.title), bareTitle(other.title)) && compatibleArtists(one.artist, other.artist)

    /**
     * Whether what a player names by [title] and [artist] is [song]. A video's title names more, e.g.
     * "Artist - Song (Official Video)", and its channel may be named "Artist - Topic", or not be the
     * artist at all, when the title names them: "Police, The   Every Little Thing She Does Is Magic
     * Audio Flac" by "keyloginhot".
     */
    fun names(title: String, artist: String, song: MusicMetadata): Boolean {
        if (title.isBlank()) return false
        // Read as the song it names the way the song playing is named, e.g. "YOASOBI「アイドル」 Official Music Video".
        val named = MetadataParsers.youtubeVideo(title, artist)
        val inferred = named?.let { same(it.title, song.title) && (titleWordsMatch(title, song.title) || namesWithArtist(title, song, artist)) } == true
        if (!(same(title, song.title) || wordsMatch(title, song.title) || inferred)) return false
        if (compatibleArtists(artist, song.artist)) return true
        // A guest must be credited by name. The word "Lantern" in "Lantern Band" isn't a credit for Lantern.
        val namedArtist = named?.let { sameArtist(it.artist, song.artist) || same(it.artist, song.title) && sameArtist(it.title, song.artist) }
        if (namedArtist == true) return true
        val lead = words(firstArtist(song.artist).orEmpty())
        return lead.isNotEmpty() && words(title).containsAll(lead)
    }

    /** A guessed artist/title split needs the artist too: "Live Forever - Live" may be a song with a live tag. */
    private fun namesWithArtist(title: String, song: MusicMetadata, artist: String): Boolean {
        val named = MetadataParsers.videoName(MetadataParsers.comparisonTitle(title), artist)
        val by = song.artist.ifBlank { artist.takeUnless(MetadataParsers::noArtist).orEmpty() }
        return named.artist.isNotBlank() && by.isNotBlank() && compatibleArtists(named.artist, by) &&
            titleWordsMatch(named.title, song.title)
    }

    /**
     * Whether [loanword], a name in katakana, says [latin], as "プラスティック・ラブ" does "Plastic
     * Love". Japanese puts vowels between consonants, reads l as r, v as b, and leaves out an r
     * that ends a sound, so the two are compared by the consonants they're said with, one off.
     * Said with fewer than [fewest] consonants, a name is too short to tell.
     */
    fun soundsAlike(latin: String, loanword: String, fewest: Int = MIN_SOUNDS): Boolean {
        val katakana = bareTitle(loanword)
        if (!katakana.all { it in '゠'..'ヿ' || it.isWhitespace() }) return false
        val said = consonants(Readings.romaji(katakana))
        val written = consonants(bareTitle(latin))
        if (said.length < fewest) return false
        return if (said.length < FUZZY_SOUNDS) said == written else oneEditApart(said, written)
    }

    /** The consonants [text] is said with, those that sound alike as one: "Plastic Love" is "prstkrb". */
    private fun consonants(text: String): String {
        var said = text.lowercase().filter { it in 'a'..'z' }
        for ((from, to) in sounds) said = said.replace(from, to)
        val kept = StringBuilder()
        for (c in said) if (c !in "aeiouhwy" && kept.lastOrNull() != c) kept.append(c)
        return kept.toString()
    }

    /** Whether [one] becomes [other] with one letter changed, added or taken away at most: [distance] at most 1, in time in step with them. */
    internal fun oneEditApart(one: String, other: String): Boolean {
        if (kotlin.math.abs(one.length - other.length) > 1) return false
        val (shorter, longer) = listOf(one, other).sortedBy { it.length }
        val same = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: return true
        return if (shorter.length == longer.length) shorter.regionMatches(same + 1, longer, same + 1, shorter.length - same - 1)
        else shorter.regionMatches(same, longer, same + 1, shorter.length - same)
    }

    /** How many letters to change to make [one] into [other]. */
    internal fun distance(one: String, other: String): Int {
        var previous = IntArray(other.length + 1) { it }
        for (i in one.indices) {
            val row = IntArray(other.length + 1).also { it[0] = i + 1 }
            for (j in other.indices) {
                row[j + 1] = minOf(previous[j + 1] + 1, row[j] + 1, previous[j] + if (one[i] == other[j]) 0 else 1)
            }
            previous = row
        }
        return previous[other.length]
    }

    /** Spellings of one sound, in order: "ch" before "c", and an r that ends a sound before l is read as r. */
    private val sounds = listOf(
        phoneRegex("th") to "s", phoneRegex("ph") to "f", phoneRegex("ck|qu?") to "k",
        phoneRegex("x") to "ks", phoneRegex("c(?=[eiy])") to "s", phoneRegex("c") to "k", phoneRegex("r(?![aeiouy])") to "",
        phoneRegex("l") to "r", phoneRegex("v") to "b", phoneRegex("z") to "s", phoneRegex("m(?=[bp])") to "n"
    )

    /** Fewer consonants than this say too little to tell names apart; under [FUZZY_SOUNDS], all must agree. */
    private const val MIN_SOUNDS = 3
    private const val FUZZY_SOUNDS = 5

    /** Two credits can share an exact name anywhere, but only leads can stand for longer names.
     * With no artist to check against, even a credit of signs alone counts. */
    fun sameArtist(one: String, other: String): Boolean =
        one == other || artists(other).isEmpty() || leadInside(one, other)

    /** Whether the old artist check could accept only part of a name in this credit. */
    fun couldMatchPart(credit: String): Boolean = artists(credit).any { it.length >= MIN_PARTIAL_ARTIST }

    /** Playback and readings can be missing the artist on either side. */
    fun compatibleArtists(one: String, other: String) = sameArtist(one, other) || artists(one).isEmpty()

    /** Whether [candidate] is one of [theirs], or one of them is in it, or it's in one of them, when both are long enough to say so. */
    internal fun isOneOf(candidate: String, theirs: Collection<String>) = theirs.any { wanted ->
        wanted == candidate || (minOf(candidate.length, wanted.length) >= MIN_PARTIAL_ARTIST && (candidate in wanted || wanted in candidate))
    }

    /**
     * One of them contains every word of the other, so "Love Me Do" is never "Love Me Tender".
     * A single word only matches the whole of the other title: one word on its own says too
     * little, but two titles reduced to the same word are the same title with a tag left off.
     */
    fun wordsMatch(one: String, other: String): Boolean {
        val onePlain = withoutEditionTag(one)
        val otherPlain = withoutEditionTag(other)
        // Entirely non-Latin titles have no words below. Two empty sets say nothing about
        // whether they name the same song; compare their actual letters first.
        if (normalize(one).isNotEmpty() && sameName(onePlain, otherPlain)) return true
        // Nor do they have words for a note in brackets: "小幸运 (电影《我的少女时代》主题曲)" is "小幸运".
        if (words(one).isEmpty() && words(other).isEmpty()) {
            val bare = normalize(bareTitle(one))
            if (bare.isNotEmpty() && bare == normalize(bareTitle(other))) return true
        }
        val ours = words(onePlain)
        val theirs = words(otherPlain)
        val (shorter, longer) = if (ours.size <= theirs.size) ours to theirs else theirs to ours
        return shorter.isNotEmpty() && (shorter.size >= 2 || shorter == longer) && longer.containsAll(shorter) && titleWordsMatch(one, other, onePlain, otherPlain)
    }

    /** Require every title word. [keepNotes] also compares recording labels, as for a literal file title. */
    fun wholeTitle(one: String, other: String, keepNotes: Boolean = false): Boolean {
        val title = wholeTitleWords(one, keepNotes)
        return title.isNotEmpty() && title == wholeTitleWords(other, keepNotes)
    }

    /** Keep word boundaries and non-Latin marks, such as the voicing in ガラス and カラス. */
    private fun wholeTitleWords(title: String, keepNotes: Boolean): List<String> =
        Normalizer.normalize(if (keepNotes) title else titleEvidence(title, bareNotes = false), Normalizer.Form.NFC).lowercase(Locale.ROOT)
            .split(titleWordSplit).filter { word -> word.codePoints().anyMatch(Character::isLetterOrDigit) }.map { word ->
                if (word.codePoints().filter(Character::isLetter).allMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.LATIN }) normalize(word) else word
            }

    private val titleWordSplit = phoneRegex("""[^\p{L}\p{N}\p{M}]+""")

    /** A recording note cannot provide the second word that makes a partial title specific enough. */
    private fun titleWordsMatch(one: String, other: String, onePlain: String? = null, otherPlain: String? = null): Boolean {
        val first = titleEvidence(one, plain = onePlain)
        val second = titleEvidence(other, plain = otherPlain)
        if (normalize(first).isNotEmpty() && normalize(first) == normalize(second)) return true
        val ours = words(first)
        val theirs = words(second)
        val (shorter, longer) = if (ours.size <= theirs.size) ours to theirs else theirs to ours
        return shorter.isNotEmpty() && (shorter.size >= 2 || shorter == longer) && longer.containsAll(shorter)
    }

    private fun titleEvidence(title: String, bareNotes: Boolean = true, plain: String? = null): String {
        val compared = MetadataParsers.comparisonTitle(title)
        // A caption can change the text, but an unchanged title has already had its edition read.
        val untagged = if (plain != null && compared == title) plain else withoutEditionTag(compared)
        return MetadataParsers.withoutFileNumber(titleWithoutNotes(untagged, bareNotes))
    }

    /** The same note grammar reads brackets, dashes, bare suffixes and unfinished notes. */
    private fun titleWithoutNotes(title: String, bareNotes: Boolean): String {
        val original = RecordingNotes(title)
        val named = withoutBracketNotes(title, original).trim()
        // Without a cut or a trim, both passes read the same words at the same positions.
        val notes = if (named == title) original else RecordingNotes(named)
        val start = notes.tokens.firstOrNull { token ->
            // A note follows a space, or an em dash, which sets it apart however it's spaced: "Song —Live".
            token.start > 0 && (isPatternSpace(named[token.start - 1]) || named[token.start - 1] == EM_DASH) && (bareNotes || notes.afterDash(token.start)) &&
                notes.isNote(token.start, named.length, notes.afterDash(token.start))
        }?.start ?: named.length
        return if (start < named.length) named.substring(0, start).trim().trimEnd { it in NAME_TAG_DASHES }.trim() else named
    }

    /** Keep ordinary title words. Intervals merge once, so nested notes never copy their parents repeatedly. */
    private fun withoutBracketNotes(title: String, grammar: RecordingNotes): String {
        val opens = ArrayDeque<Int>()
        val notes = ArrayDeque<IntRange>()
        for (at in title.indices) {
            when {
                title[at] in NAME_TAG_OPENS -> opens.addLast(at)
                opens.isNotEmpty() && NAME_TAG_CLOSES[NAME_TAG_OPENS.indexOf(title[opens.last()])] == title[at] -> {
                    val open = opens.removeLast()
                    if (grammar.isNote(open + 1, at, true)) addNote(notes, open, at + 1)
                }
            }
        }
        opens.firstOrNull { grammar.isNote(it + 1, title.length, true) }?.let { addNote(notes, it, title.length) }
        if (notes.isEmpty()) return title
        val text = StringBuilder()
        var from = 0
        for (note in notes) {
            text.append(title, from, note.first).append(' ')
            from = note.last + 1
        }
        return text.append(title, from, title.length).toString()
    }

    private fun addNote(notes: ArrayDeque<IntRange>, from: Int, until: Int) {
        while (notes.isNotEmpty() && notes.last().first >= from) notes.removeLast()
        notes.addLast(from until until)
    }

    private data class NoteToken(val start: Int, val letters: String)

    /** A recording label with only known words, such as "Live 2024" or "Radio Edit". */
    internal fun isRecordingLabel(text: String): Boolean = RecordingNotes(text).isLabel()

    /** Unicode words retain the title's script; a later Latin word cannot stand in for the word inspected. */
    private fun noteTokens(text: String): List<NoteToken> {
        val words = mutableListOf<NoteToken>()
        var at = 0
        while (at < text.length) {
            val code = text.codePointAt(at)
            if (!nameLetter(code)) {
                at += Character.charCount(code)
                continue
            }
            val start = at
            do {
                at += Character.charCount(text.codePointAt(at))
            } while (at < text.length && (nameLetter(text.codePointAt(at)) || nameMark(text.codePointAt(at))))
            val token = text.substring(start, at)
            // ASCII letters and digits need no decomposition or mark removal.
            val letters = if (token.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }) token.lowercase(Locale.ROOT) else normalize(token)
            words += NoteToken(start, letters)
        }
        return words
    }

    private fun nameLetter(code: Int): Boolean = Character.isLetterOrDigit(code) || when (Character.getType(code)) {
        Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> true
        else -> false
    }

    private fun nameMark(code: Int): Boolean = when (Character.getType(code)) {
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> true
        else -> false
    }

    /** Prefix counts make each nested bracket and suffix a constant-time grammar query. */
    private class RecordingNotes(private val text: String) {
        val tokens = noteTokens(text)
        private val before = IntArray(text.length + 1)
        private val nonspace = IntArray(text.length + 1)
        private val quotes = IntArray(text.length + 1)
        private val numeric = BooleanArray(tokens.size) { tokens[it].letters.codePoints().allMatch(Character::isDigit) }
        private val years = BooleanArray(tokens.size) { numeric[it] && tokens[it].letters.codePointCount(0, tokens[it].letters.length) == YEAR_DIGITS }
        private val marks = BooleanArray(tokens.size) { !numeric[it] && noteWord(tokens[it].letters) }
        private val qualifiers = BooleanArray(tokens.size) { tokens[it].letters in NOTE_QUALIFIERS }
        private val places = BooleanArray(tokens.size) { tokens[it].letters in NOTE_PLACES }
        private val versionLabels = BooleanArray(tokens.size) { withoutNoteYear(tokens[it].letters) in VERSION_LABELS }
        private val recordingEnds = BooleanArray(tokens.size) { withoutNoteYear(tokens[it].letters) in NOTE_RECORDINGS }
        private val lastWord = IntArray(tokens.size + 1) { -1 }
        private val possessive = IntArray(tokens.size + 1) { -1 }
        private val languages by lazy { BooleanArray(tokens.size) { tokens[it].letters in noteLanguages } }
        private val unknown = IntArray(tokens.size + 1)
        private val languageUnknown by lazy {
            IntArray(tokens.size + 1).also { counts ->
                for (i in tokens.indices) counts[i + 1] = counts[i] + if (known(i) || languages[i]) 0 else 1
            }
        }

        init {
            var word = 0
            var last = -1
            var quoted = 0
            for (at in 0..text.length) {
                while (word < tokens.size && tokens[word].start < at) word++
                before[at] = word
                nonspace[at] = last
                quotes[at] = quoted
                if (at < text.length) {
                    if (!isPatternSpace(text[at])) last = at
                    if (text[at] == '\'' || text[at] == '"') quoted++
                }
            }
            for (i in tokens.indices) {
                unknown[i + 1] = unknown[i] + if (known(i)) 0 else 1
                lastWord[i + 1] = if (numeric[i]) lastWord[i] else i
                val start = tokens[i].start
                possessive[i + 1] = if (tokens[i].letters == "s" && start > 0 && text[start - 1] in "'’") i else possessive[i]
            }
        }

        private fun known(at: Int) = marks[at] || numeric[at] || qualifiers[at]

        fun afterDash(at: Int): Boolean = nonspace[at].let { it >= 0 && text[it] in NAME_TAG_DASHES }

        fun isLabel(): Boolean = tokens.isNotEmpty() && unknown.last() == 0 && lead(0, tokens.size) != null

        fun isNote(from: Int, until: Int, explicit: Boolean): Boolean {
            val first = before[from]
            val end = before[until]
            if (first == end) return false
            val lead = lead(first, end)
            if (lead != null && (unknown[end] == unknown[first] || location(lead, end))) return true
            if (bracketRecording(from, first, end)) return true
            if (descriptor(first, end, from, until, explicit)) return true
            return language(first, end)
        }

        private fun bracketRecording(from: Int, first: Int, end: Int): Boolean {
            if (from == 0 || text[from - 1] !in NAME_TAG_OPENS) return false
            val ending = lastWord[end]
            return ending >= first && recordingEnds[ending]
        }

        private fun lead(first: Int, end: Int): Int? {
            if (marks[first]) return first
            if (first + 1 == end) return null
            val next = tokens[first + 1].letters
            val year = years[first]
            val paired = when (tokens[first].letters) {
                "en", "ao" -> next == "vivo"
                "a" -> next in setOf("cappella", "capella")
                "re" -> next == "recorded"
                "music" -> next == "video"
                else -> false
            }
            return (first + 1).takeIf { (year || paired) && marks[it] }
        }

        private fun location(lead: Int, end: Int) = lead + 2 < end && places[lead + 1]

        private fun descriptor(first: Int, end: Int, from: Int, until: Int, explicit: Boolean): Boolean {
            if (explicit && credit(first, end, from, until)) return true
            val ending = lastWord[end]
            if (ending <= first || tokens[ending].letters !in NOTE_ENDS) return false
            if (tokens[first].letters in NOTE_DESCRIPTORS && unknown[end] == unknown[first]) return true
            // "Taylor's Version": a version its first word owns. A note in brackets that ends so is bracketRecording's.
            val owner = possessive[ending]
            return owner == first + 1 && unknown[end] == unknown[owner + 1]
        }

        private fun credit(first: Int, end: Int, from: Int, until: Int): Boolean =
            (tokens[first].letters == "from" && quotes[until] > quotes[from]) || NOTE_CREDITS.any { prefix ->
                prefix.size < end - first && prefix.indices.all { tokens[first + it].letters == prefix[it] }
            }

        private fun language(first: Int, end: Int): Boolean {
            val version = lastWord[end]
            return version > first && versionLabels[version] && languages[first] && languageUnknown[end] == languageUnknown[first]
        }
    }

    /** A mark can join scripts, as カバーLive, without lending its Latin part to the song title. */
    private fun noteWord(word: String): Boolean {
        if (word in noteMarks || MetadataParsers.videoCaptionWord(word)) return true
        // A token's letters are never empty: each of its letters or numbers stays when it's normalized.
        if (word[0] !in noteMarkStarts) return languageVersion(word)
        val reached = BooleanArray(word.length + 1)
        reached[0] = true
        for (at in word.indices) if (reached[at]) {
            val code = word.codePointAt(at)
            if (Character.isDigit(code)) reached[at + Character.charCount(code)] = true
            for (mark in noteMarkStarts[word[at]].orEmpty()) if (word.startsWith(mark, at)) reached[at + mark.length] = true
        }
        return reached.last() || languageVersion(word)
    }

    private fun languageVersion(word: String): Boolean {
        val label = withoutNoteYear(word)
        val language = label.removeSuffix("version")
        return language != label && language in noteLanguages
    }

    private fun withoutNoteYear(word: String): String {
        var end = word.length
        while (end > 0 && Character.isDigit(word.codePointBefore(end))) end -= Character.charCount(word.codePointBefore(end))
        return word.substring(0, end)
    }

    private val noteLeads = VERSION_WORDS + setOf(
        "part", "pt", "reprise", "interlude", "extended", "explicit", "clean", "original", "album", "single", "radio", "mono", "stereo",
        "remaster", "remastered", "recorded", "stripped", "vip", "mv", "version", "ver", "audio", "video", "visualizer", "visualiser", "official", "lyric", "lyrics", "animated", "hd", "hq", "4k"
    )
    private val noteMarks = noteLeads.map(::normalize).toSet() + VERSION_MARKS
    private val noteMarkStarts = noteMarks.groupBy { it.first() }
    private val noteLanguages by lazy {
        Locale.getISOLanguages().flatMap { code ->
            val language = Locale.forLanguageTag(code)
            listOf(language.getDisplayLanguage(Locale.ENGLISH), language.getDisplayLanguage(language)).flatMap { noteTokens(it).map(NoteToken::letters) }
        }.toSet()
    }
    private val NOTE_QUALIFIERS = setOf("a", "en", "ao", "re", "at", "in", "of", "by", "from", "the", "and", "to", "with", "version", "ver", "edit", "record", "original", "album", "single", "short", "radio", "recorded", "stripped", "alternate", "extended", "take", "s", "up", "off", "vocal", "full", "music", "clip", "club", "studio", "acustica", "akustik")
    private val NOTE_PLACES = setOf("at", "in", "from", "by", "of")
    private val VERSION_LABELS = setOf("version", "ver")
    private val NOTE_ENDS = setOf("version", "ver", "mix", "take", "edit", "recorded")
    private val NOTE_RECORDINGS = setOf("cover", "covers", "covered", "remix", "mix", "version", "ver", "take", "edit", "recorded")
    private val NOTE_DESCRIPTORS = setOf("alternate", "akustik", "acustica", "club", "studio")
    private val NOTE_CREDITS = listOf(listOf("in", "the", "style", "of"), listOf("made", "famous", "by"), listOf("originally", "performed", "by"), listOf("originally", "by"), listOf("made", "popular", "by"), listOf("cover", "of"))

    private const val NAME_TAG_OPENS = TitleDelimiters.OPENS
    private const val NAME_TAG_CLOSES = TitleDelimiters.CLOSES
    private const val NAME_TAG_DASHES = TitleDelimiters.DASHES
    private const val YEAR_DIGITS = 4

    /**
     * The same title but for its small words, as sites write them down either way: "Vahos de ayer"
     * for "Vahos del Ayer". Word for word, in order, with at least two other words alike.
     */
    fun sameButSmallWords(one: String, other: String): Boolean {
        if (wordsMatch(one, other)) return true
        val ours = wordList(withoutEditionTag(one))
        val theirs = wordList(withoutEditionTag(other))
        return ours.size == theirs.size && ours.count { it !in smallWords } >= 2 &&
            ours.zip(theirs).all { (our, their) -> our == their || (our in smallWords && their in smallWords) }
    }

    /**
     * [artist] with the guests [title] credits, "Matheus & Kauan feat. Gusttavo Lima" for
     * "Paraquedas (feat. Gusttavo Lima)": some sites have a song under a guest's name only.
     */
    fun withGuests(artist: String, title: String): String =
        // A guest's name holds no bracket, so it's the same in the title as written with ASCII brackets.
        (listOf(artist) + guestCredit.matchesIn(TitleDelimiters.asciiBrackets(title)).map { it.groupValues[1].trim() }).joinToString(" feat. ")

    /**
     * The iTunes Store of the country that writes names as [names] are, which names its songs as
     * given there when another store translates them: Korea's for Hangul, Japan's for kana, Taiwan's
     * for Chinese characters alone. Null for names in none of those.
     */
    fun homeStore(names: String): String? {
        val scripts = scripts(names)
        return homeStores.entries.firstOrNull { it.key in scripts }?.value
    }

    /**
     * Every store that writes [names] in its own script: Japan's for kana, Korea's for Hangul, and Japan's, Taiwan's, Hong
     * Kong's and China's for Chinese characters, as 米津玄師 and 鄧紫棋 are both written only in them. Unlike [homeStore], a
     * Japanese song's name in Hangul, as Korea's store writes Japanese artists, doesn't make Korea's the only one.
     */
    fun storesWriting(names: String): Set<String> {
        val scripts = scripts(names)
        return scriptStores.filterKeys { it in scripts }.values.flatten().toSet()
    }

    /** The scripts [names] are in, by whole characters: a rare kanji, 𠮷, is two of Kotlin's. */
    private fun scripts(names: String) = names.codePoints().toArray().map(Character.UnicodeScript::of).toSet()

    private val scriptStores = mapOf(
        Character.UnicodeScript.HANGUL to listOf("KR"), Character.UnicodeScript.HIRAGANA to listOf("JP"),
        Character.UnicodeScript.KATAKANA to listOf("JP"), Character.UnicodeScript.HAN to listOf("JP", "TW", "HK", "CN")
    )

    private val homeStores = linkedMapOf(
        Character.UnicodeScript.HANGUL to "KR", Character.UnicodeScript.HIRAGANA to "JP", Character.UnicodeScript.KATAKANA to "JP", Character.UnicodeScript.HAN to "TW"
    )

    /**
     * A name written inside another counts only when each of the two leads its credit: the
     * shorter is the first name of its credit or the whole of it, and the longer is the first name of its own, as the
     * rest of a whole credit is its later names. "Randy" is in "Randy Nota Loca", while the guest of "Band feat. Nicki"
     * is no "Nicki Minaj" (Issue #1355), nor is the "Nicki" of "Band, Nicki", nor the "Nicki Minaj" of
     * "Band, Nicki Minaj" a "Nicki", as a list joined by commas, "&", "and" or the like doesn't say whether a later name
     * is a guest or a second lead. A guest after a number is cut too, as a credit has no feet (see [withoutGuests]). A
     * name still counts by its whole name wherever it is, as a store may credit the song to the guest alone, and so does
     * a lead that is another's once their guests are cut: "Al & Bo feat. Q" is "Al-Bo".
     *
     * A credit joined by "with", "vs." or "con" is read as such a list too, so "Fake Duo with Corvo Lantern" is no
     * "Corvo" (Issue #1390). A band named with the word, as "Fake Duo with Strings", is still itself and its first name
     * written alike, as "Tom Petty and the Heartbreakers" is: a credit can't tell the two apart, and both lead with it.
     */
    fun leadInside(name: String, credit: String): Boolean {
        val theirs = listedArtists(name)
        if (theirs.isEmpty()) return false
        val ours = listedArtists(credit)
        if (ours.isEmpty() || ours.any(theirs::contains)) return true
        val leads = listedArtists(withoutGuests(name))
        val leadNames = firstNames(name)
        val ourNames = firstNames(credit)
        return listedArtists(withoutGuests(credit)).any { our ->
            leads.any { lead -> lead == our || leadsInLead(lead, our, leadNames, ourNames) || leadsInLead(our, lead, ourNames, leadNames) }
        }
    }

    /**
     * [credit]'s artists as [artists] reads them, and each name of it read as a list ([asList]). Not the whole of that list,
     * as it drops the word that joined it: "DJ vs. Ozo" read as one name is no "DJ Ozo".
     */
    private fun listedArtists(credit: String): Set<String> {
        bandName(credit)?.let { return artists(credit, it) }
        val listed = asList(credit)
        val names = artists(credit)
        return if (listed == credit) names else names + namesIn(narrowName(listed)).filter(String::isNotEmpty)
    }

    /**
     * [text] with a join after the lead, even one inside brackets or written in wide letters, written as a list's
     * comma: "Fake Duo with Corvo", "DJ vs. Band" and "Corvo con Lantern" are a lead and a later name to [leadInside].
     * [artists] keeps such a credit whole, as a band may be named with the word, so only that check reads it as a list.
     * Read letter by letter, as a pattern would read it with `\s`, but with no pattern of its own to measure on a phone.
     */
    private fun asList(text: String): String {
        val credit = NarrowText(text).read
        val listed = StringBuilder(credit.length)
        var named = false
        var resume = 0
        for (at in credit.indices) {
            if (at < resume) continue
            val end = if (named) laterNameJoinEnd(credit, at) else null
            if (end != null) {
                listed.append(',')
                resume = end
            } else {
                // The word that starts a credit is its name's own, as "With Corvo", however many spaces come first.
                named = named || !isPatternSpace(credit[at])
                listed.append(credit[at])
            }
        }
        return listed.toString()
    }

    /** End offset in [name] of its first [knownBand] match, or null when none appears. */
    private fun bandEnd(name: String): Int? {
        val narrow = NarrowText(name)
        val found = knownBand.find(narrow.read) ?: return null
        return narrow.start(found.range.last + 1)
    }

    /** Separators in [name], plus the joins [asList] replaces with commas when a known band appears. */
    private fun bandSeparatorsIn(name: String): List<IntRange> {
        val narrow = NarrowText(name)
        val credit = narrow.read
        val joins = ArrayList<IntRange>()
        var named = false
        var resume = 0
        for (at in credit.indices) {
            if (at < resume) continue
            val end = if (named) laterNameJoinEnd(credit, at) else null
            if (end != null) {
                joins += narrow.start(at) until narrow.start(end)
                resume = end
            } else {
                named = named || !isPatternSpace(credit[at])
            }
        }
        return (separatorsIn(name) + joins).sortedBy { it.first }
    }

    /** A sign joins without spaces. A word can follow an opening bracket, as in "(with Guest)". */
    private fun laterNameJoinEnd(credit: String, at: Int, words: List<String> = LATER_NAME_JOINS): Int? {
        if (credit[at] == '×') return at + 1
        val before = credit[at - 1]
        if (!isPatternSpace(before) && before !in TitleDelimiters.versionOpens) return null
        // A capital V. is a middle initial, as in "Corvo V. Lantern".
        val join = if (credit.startsWith("v.", at)) "v."
        else words.firstOrNull { credit.regionMatches(at, it, 0, it.length, ignoreCase = true) } ?: return null
        return (at + join.length).takeIf { it < credit.length && isPatternSpace(credit[it]) }
    }

    private val LATER_NAME_JOINS = listOf("with", "versus", "vs.", "vs", "con")

    /**
     * Whether [short], the first name of its credit or the whole of it ([shortNames]), is written inside [long], the
     * first name of its own ([longNames]), and is long enough to say so.
     */
    private fun leadsInLead(short: String, long: String, shortNames: List<String>, longNames: List<String>) =
        short in shortNames && long == longNames.firstOrNull() && short.length >= MIN_PARTIAL_ARTIST && short in long

    /**
     * The first name of [credit] without its guests, then the whole of it, as [artists] reads them, wide letters and all.
     * None when the first name is nothing [artists] reads, as "!!!", an emoji or "™": the whole credit then reads as its
     * later names.
     */
    private fun firstNames(credit: String): List<String> {
        if (bandName(leadArtist(credit) ?: credit) != null) return emptyList()
        val guestless = withoutGuests(credit)
        // The first name of the credit read as a list ([asList]), and the whole of it as it's written.
        val listed = asList(guestless)
        val first = firstOf(narrowName(listed)).map(::artistName)
        // [artists] reads a sign as a space, so a first name of signs alone, as "™", is a blank its split drops, and the
        // next name would be the first. With each sign kept as a mark of its own, that name is still there to find.
        val signsAlone = firstOf(narrowName(listed, SIGN.toString())).any { name -> name.all { it == SIGN || it.isWhitespace() } }
        return if (signsAlone || first.any(String::isEmpty)) emptyList() else first + artistName(narrowName(guestless))
    }

    /** The first name in [credit], before any "and", as it's written there: none when [credit] has no name. */
    private fun firstOf(credit: String) = artistNames(credit).take(1).flatMap { it.split(conjunction).take(1) }

    /**
     * What stands for a sign while [firstNames] looks for a name of signs alone: a private character. A name that holds one
     * anyway loses nothing by it, as a private character reads as nothing in [artists] too.
     */
    private const val SIGN = '\uE000'

    /**
     * The first artist credited in [credit], when it names more than one; null when [credit] names
     * one artist or none.
     */
    fun leadArtist(credit: String): String? {
        val trimmed = credit.trim(::isPatternSpace)
        if (trimmed.isEmpty() || startsWithGuestMarker(trimmed)) return null
        val lead = firstBeforeJoiner(firstListArtist(withoutLeadGuests(trimmed)))
        if (lead == trimmed) return null
        val key = normalize(lead)
        return lead.takeIf { key.isNotEmpty() && key != normalize(credit) }
    }

    /** Whether [credit] starts with a guest marker ("feat.", "ft.", "featuring") and no lead before it. */
    private fun startsWithGuestMarker(credit: String): Boolean = guestMarkerEnd(NarrowText(credit).read, 0) != null

    /**
     * Where a guest marker ("feat.", "ft.", "featuring") at [at] in [read] ends, or null.
     * Requires a dot or space after the word so "FTISLAND" and "Feature" never match.
     */
    private fun guestMarkerEnd(read: String, at: Int): Int? {
        val word = GUEST_MARKERS.firstOrNull { read.regionMatches(at, it, 0, it.length, ignoreCase = true) } ?: return null
        val after = at + word.length
        return when {
            after < read.length && read[after] == '.' -> after + 1
            after < read.length && isPatternSpace(read[after]) -> after
            else -> null
        }
    }

    /**
     * [credit] (already trimmed) without bracketed or trailing guest credits that have both a lead
     * before them and an actual guest after the marker.
     */
    private fun withoutLeadGuests(credit: String): String {
        val narrow = NarrowText(credit)
        val read = narrow.read
        val kept = StringBuilder(credit.length)
        var at = 0
        while (at < read.length) {
            if (kept.isNotEmpty() && narrow.breaksAt(at)) {
                val bracketEnd = bracketedGuestEnd(narrow, at)
                if (bracketEnd != null) {
                    at = bracketEnd
                    continue
                }
                if (isPatternSpace(read[at]) && hasWrittenGuest(read, at)) break
            }
            kept.append(credit, narrow.start(at), narrow.start(at + 1))
            at++
        }
        return kept.toString().trim(::isPatternSpace)
    }

    /** Where a bracketed guest starting at [at] in [narrow] ends when it holds a real guest and the credit can be cut there, or null. */
    private fun bracketedGuestEnd(narrow: NarrowText, at: Int): Int? {
        val read = narrow.read
        val open = TitleDelimiters.tagOpens.indexOf(read[at])
        if (open < 0) return null
        var start = at + 1
        while (start < read.length && isPatternSpace(read[start])) start++
        val guestStart = guestMarkerEnd(read, start) ?: return null
        val close = read.indexOf(TitleDelimiters.tagCloses[open], guestStart)
        if (close < 0) return null
        return (close + 1).takeIf { narrow.breaksAt(it) && normalize(read.substring(guestStart, close)).isNotEmpty() }
    }

    /**
     * Whether a written-out guest marker right after the space at [at] in [read] names a real guest. Of more spaces, the
     * last is the one before the marker: withoutLeadGuests tries each, and trims the ones it keeps.
     */
    private fun hasWrittenGuest(read: String, at: Int): Boolean {
        val guestStart = guestMarkerEnd(read, at + 1) ?: return false
        return normalize(read.substring(guestStart)).isNotEmpty()
    }

    /** The first artist before a list separator (",", "&", "+", "/", ";", "、", and wide forms) with an artist on both sides. */
    private fun firstListArtist(credit: String): String {
        val narrow = NarrowText(credit)
        val read = keepBands(narrow.read)
        val firstContent = read.indexOfFirst { !isPatternSpace(it) && it !in LEAD_SEPARATORS }
        val lastContent = read.indexOfLast { !isPatternSpace(it) && it !in LEAD_SEPARATORS }
        // With no content both are -1, and there's nothing between them.
        for (at in (firstContent + 1) until lastContent) {
            if (read[at] in LEAD_SEPARATORS && narrow.breaksAt(at) && narrow.breaksAt(at + 1)) {
                return credit.substring(0, narrow.start(at)).trim(::isPatternSpace)
            }
        }
        return credit
    }

    /** The first artist before a join, as written, without a bracket that introduces the next name. */
    private fun firstBeforeJoiner(credit: String): String {
        val narrow = NarrowText(credit)
        val read = narrow.read
        for (at in 1 until read.length) {
            val after = laterNameJoinEnd(read, at, LEAD_WORD_JOINS) ?: continue
            if (narrow.breaksAt(at) && narrow.breaksAt(after)) {
                return credit.substring(0, narrow.start(at)).trimEnd { isPatternSpace(it) || it in TitleDelimiters.versionOpens }
            }
        }
        return credit
    }

    private val GUEST_MARKERS = listOf("featuring", "feat", "ft")
    private const val LEAD_SEPARATORS = ",&+/;、"
    private val LEAD_WORD_JOINS = LATER_NAME_JOINS + listOf("x", "and", "y", "und", "et")

    /** One name as [artists] reads it. */
    private fun artistName(name: String) = normalize(name.replace(leadingArticle, ""))
}
