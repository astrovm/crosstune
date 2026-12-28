package com.astrovm.crosstune

import java.text.Normalizer

/**
 * The take of a song a name says it is: live, karaoke, a TV size. YouTube Music lists these beside the studio song, in any
 * script, and a row that says so isn't the song the link names.
 */
internal object Takes {
    /**
     * What a song's tag can say its recording is, when it isn't the studio one. Each kind is its own, however it's written:
     * an album of the karaoke says nothing of a remix (Issue #1552).
     */
    enum class Take { LIVE, KARAOKE, INSTRUMENTAL, ACOUSTIC, COVER, REMIX, DEMO, PIANO, GUITAR, MUSIC_BOX, A_CAPPELLA, SHORT, MEDLEY, PRACTICE }

    /**
     * The takes the tags of [name] say it is: "(ライブ)", "(Live from Budokan)", "- Live", "(オフ・ヴォーカル)", "(TV Size)". Only
     * how a tag starts, or ends in a remix or a cover, counts, so a show's name inside one, "(TVアニメ「ライブ」オープニング
     * テーマ)", and a credit, "(with Live Crew)", say nothing, nor a tag that is an [artists] own name, "(Live Crew)".
     * The picker can investigate an unclear credit when [includeUnclearLive] is false.
     */
    fun takesInTags(name: String, artists: Collection<String> = emptyList(), includeUnclearLive: Boolean = true): Set<Take> {
        val named = artists.flatMap(SongNames::artistNames).map { SongNames.normalize(SongNames.narrow(it)) }
        val tags = tagsOf(SongNames.narrow(name)).filterNot { SongNames.normalize(it) in named }
        return buildSet {
            for (tag in tags) {
                val said = otherTakesOf(tag)
                addAll(said)
                if (wordlessToo(tag, said)) add(Take.INSTRUMENTAL)
            }
            if (tags.any { isLiveTag(it, includeUnclearLive) }) add(Take.LIVE)
        }
    }

    /** When a caller needs one label, a non-live take takes precedence over live. */
    fun saysAnotherTake(name: String, artists: Collection<String> = emptyList(), includeUnclearLive: Boolean = true): Take? =
        takesInTags(name, artists, includeUnclearLive).firstOrNull()

    /**
     * Live notes, not an ordinary title such as "Live Forever" or a release called "Live Best". A live word alone is a note
     * only after a colon, in a tag or in guillemets: a song or an album named just "Vivo" or "Directo" is a name.
     */
    fun saysLive(name: String): Boolean {
        val title = name.trim()
        // A place can come first in a tag, "(BBC Radio 1 Live Version)".
        return liveAtEnd(title) || liveAtEnd(SongNames.bareTitle(title)) || tagsOf(title).any { isLiveTag(it) || liveAtEnd(it) }
    }

    /** A bare note rather than an arbitrary name that starts with a live word. */
    fun bareLiveLabel(note: String): Boolean = SongNames.normalize(note) in bareLiveLabels

    /**
     * [name] is a live label and nothing else, as "Live", "En Vivo" or "ライブ" is: almost always a live album's name. Only
     * these labels, as main reads them: "Vivo", "Directo" or "现场" alone is a name.
     */
    fun namesOnlyLive(name: String): Boolean = SongNames.normalize(name) in LIVE_ALBUM_LABELS

    /** [album] says "en vivo", "ao vivo" or "en directo" anywhere in its name, which only a concert's does: "Hits- Ao Vivo Em Salvador". */
    fun saysInConcert(album: String): Boolean = SongNames.wordList(album).zipWithNext { one, next -> one + next }.any { it in LIVE_PAIRS }

    /**
     * [album]'s tags say a live take, as "(Live)" does, or start with how one was played, as "(Unplugged)", "(アンプラグド)" and
     * a wide "(Ｕｎｐｌｕｇｇｅｄ)" do: an album of either is the live take's. Not when the tag ends in another take, as
     * "(Unplugged Remix)", "(アンプラグド Remix)" and "(Unplugged Remix Version)" do, but a word of a place's or a session's name
     * elsewhere is no take: "(Unplugged at the Mix Lounge)" and "(アンプラグド・ピアノ・セッション)" are the live take's.
     * "(MTV Unplugged)" starts with no such word; [namesUnpluggedShow] reads it as a live album directly.
     */
    fun saysLiveOnAlbum(album: String): Boolean =
        // A live remix belongs to the remix, whether the notes share brackets or have their own.
        (hasUnpluggedTag(album) || tagsOf(SongNames.narrow(withoutAddedSongs(album))).any { isLiveTag(it, includeUnclearLive = true) }) &&
            albumVersions(album).isEmpty()

    /**
     * [album]'s name without the tags that name what it has besides its songs, "Live EP Bonus Edition", "Acoustic Bonus Tracks" or
     * "Main + Instrumental": they say nothing of the songs themselves.
     */
    fun withoutAddedSongs(album: String): String {
        val own = StringBuilder()
        val opened = ArrayDeque<Int>()
        for (char in album) {
            val start = if (char in TAG_BRACKET_CLOSES) opened.removeLastOrNull() else null
            if (char in TAG_BRACKET_OPENS) opened.addLast(own.length)
            if (start != null && opened.size < DEEPEST && addsSongs(own.substring(start))) own.setLength(start) else own.append(char)
        }
        return partsAtDashes(own.toString()).filterIndexed { at, part -> at == 0 || !addsSongs(part) }.joinToString("")
    }

    /** [album]'s [tag] names what it has besides its songs. */
    private fun addsSongs(tag: String): Boolean {
        val text = SongNames.narrow(tag)
        val words = SongNames.wordList(text)
        val letters = SongNames.normalize(text)
        return words.withIndex().any { (at, word) -> word == "bonus" && (words.getOrNull(at + 1) ?: "track") in ADDED } ||
            ADDED_MARKS.any(letters::contains) || startsWithWhatItHasToo(text, words) || hasTheSongAndMore(text, words)
    }

    /**
     * Whether [tag] says there's more before it says any take: "(+ Karaoke)", "(Incl. Acoustic Version)", "(2 Tracks mit
     * Instrumental)". "(Live with Acoustic Guitar)" is live.
     */
    private fun startsWithWhatItHasToo(tag: String, words: List<String>): Boolean {
        val own = tag.trimStart { it in TAG_BRACKET_OPENS || it in TitleDelimiters.DASHES || it.isWhitespace() }
        if (own.startsWith('+') || own.startsWith('&')) return true
        val before = words.takeWhile { it !in SongNames.liveWords && it !in ALBUM_WORDS }
        val beside = before.lastOrNull { it !in PLAIN } in BESIDES
        return before.any(INCLUDING::contains) || beside && ALBUM_WORDS[words.getOrNull(before.size)] in WORDLESS
    }

    /**
     * Whether [tag] names the song as it is and another take of it: "(Main + Instrumental)", "(Original Vocals & Karaoke)". One that
     * names two others, "(Karaoke & Instrumental)", has no other song.
     */
    private fun hasTheSongAndMore(tag: String, words: List<String>): Boolean {
        val ofTheSong = if (words.any { ALBUM_WORDS[it] in WORDLESS }) PLAIN + SUNG else PLAIN
        val apart = SongNames.wordList(tag.split('&', '+', '/', ',', ';').joinToString(" and ")).joinToString(" ") { if (it in BOTH) "," else it }
        val namesTheSong = apart.split(',').map { it.trim().split(' ') }
            .any { part -> part.any(ofTheSong::contains) && part.all { it in ofTheSong || it in KINDS_OF_SONGS } }
        return namesTheSong && (tag.any { it in "&+" } || words.any(BOTH::contains))
    }

    /** A tag of [album] says how a live take was played, as "(Unplugged)" and "(アンプラグド)" do. */
    fun hasUnpluggedTag(album: String): Boolean = tagsOf(SongNames.narrow(withoutAddedSongs(album))).any(::unpluggedTag)

    /** What each tag of a name's [notes] says, or all of them when they're no tags, as "—Studio". */
    fun notesApart(notes: String): Set<String> =
        tagsOf(notes).map(SongNames::normalize).ifEmpty { listOf(SongNames.normalize(notes)).filter(String::isNotEmpty) }.toSet()

    /**
     * What each tag of [notes] in another script says in English, "live" for "(ライブ)" and "unplugged" for "(アンプラグド)", when
     * it says no more than that. Null for any other tag, as "(映画版)".
     */
    fun labelsInEnglish(notes: String): List<String?> = tagsOf(SongNames.narrow(notes)).map { tag ->
        when {
            SongNames.wordList(tag).isNotEmpty() -> null
            SongNames.normalize(tag) in UNPLUGGED_MARKS -> UNPLUGGED
            bareLiveLabel(tag) -> "live"
            else -> null
        }
    }

    /** Non-live notes on the release. An unplugged concert is a live recording, not a competing arrangement. */
    fun albumVersions(album: String): Set<Take> {
        val untagged = SongNames.withoutEditionTag(SongNames.narrow(withoutAddedSongs(album)))
        val own = tagsOf(untagged).filterNot { unpluggedTag(it) || tagNamesUnpluggedShow(it) && !saysAnotherVersionThanLive(it) || newMixAndMaster(it) || namesWorks(it) }
        val said = own.flatMap { tag -> otherTakesOf(tag, ALBUM_WORDS).let { it + alsoSaid(tag, it) } }
        return said.toSet() + setOfNotNull(saidLast(SongNames.bareTitle(untagged).trim()))
    }

    /**
     * How an instrumental album is played, besides that it's one: "(Acoustic Instrumental)" is both. Karaoke, a cover or a remix is
     * told by that alone, and "(Acoustic & Instrumental)" has songs of each.
     */
    private fun alsoSaid(tag: String, takes: Set<Take>): Set<Take> {
        val words = SongNames.wordList(tag)
        val said = words.takeWhile { it != "by" }.filter { it != UNPLUGGED }.mapNotNull(ALBUM_WORDS::get).filter { it in WAYS_PLAYED }.toSet()
        val ofAll = Take.INSTRUMENTAL in said && !ofEach(tag, words) && takes.none { it in TOLD_ALONE }
        return if (ofAll) said else emptySet()
    }

    /**
     * Whether a [tag] that says a remix or a cover, one of [takes], says it's an instrumental too: "(Instrumental Remix)", and not
     * "(Instrumental & Remix)", one of the two.
     */
    private fun wordlessToo(tag: String, takes: Set<Take>): Boolean {
        val words = SongNames.wordList(tag)
        return (Take.REMIX in takes || Take.COVER in takes) && !ofEach(tag, words) &&
            words.takeWhile { it != "by" }.any { VERSION_WORDS[it] == Take.INSTRUMENTAL }
    }

    /** Whether a [tag], in its [words], joins takes that songs are, one or the other, "Acoustic & Instrumental", and none is all of them. */
    private fun ofEach(tag: String, words: List<String>): Boolean = tag.any { it in "&+/," } || words.any { it in JOINS }

    /**
     * The take the last word of an album's [title] says every song on it is: "Hits Instrumentals", as "Hits (Instrumentals)". An
     * album can be named by that word alone, and "Songs & Instrumentals" has other songs too.
     */
    private fun saidLast(title: String): Take? {
        val last = title.takeLastWhile { !it.isWhitespace() }
        val before = SongNames.normalize(title.dropLast(last.length).trimEnd().takeLastWhile { !it.isWhitespace() })
        return OF_EVERY_SONG[SongNames.normalize(last)].takeUnless { before.isEmpty() || before in JOINS }
    }

    /** Whether [tag] names an edition of the whole album, "2019 Remix & Remaster", and not remixes of its songs. */
    private fun newMixAndMaster(tag: String): Boolean {
        val words = SongNames.wordList(tag).filterNot { it.all(Char::isDigit) || it in NEW_MIX_JOINS }
        return words.size == 2 && words[0] == "remix" && words[1] in setOf("remaster", "remastered")
    }

    /** Whether [tag] names what's written for an instrument in the first place, as "Satie - Piano Works" does, and no arrangement of a song. */
    private fun namesWorks(tag: String): Boolean {
        val words = SongNames.wordList(tag).dropWhile { it.all(Char::isDigit) }
        return words.firstOrNull() in setOf("piano", "guitar") && words.getOrNull(1) in WORKS
    }

    /** Whether a note of [title] says it's from a concert or unplugged, wherever in the note, as in "(MTV Unplugged)" or "(武道館ライブ)". */
    fun notesAConcert(title: String): Boolean = tagsOf(SongNames.narrow(SongNames.withoutFeaturing(title))).any { tag ->
        val words = SongNames.wordList(tag)
        val letters = SongNames.normalize(tag)
        words.any(CONCERT_NOTES::contains) || words.zipWithNext(String::plus).any(CONCERT_NOTES::contains) ||
            (SongNames.liveMarks + UNPLUGGED_MARKS).any(letters::contains)
    }

    /** Where a title leaves a take outside its brackets, read the same words and marks as in a tag. */
    fun looseTakes(title: String): Set<Take> {
        val text = SongNames.narrow(SongNames.withoutFeaturing(title))
        val words = SongNames.wordList(text)
        val letters = SongNames.normalize(text)
        return buildSet {
            words.mapNotNullTo(this, VERSION_WORDS::get)
            words.zipWithNext().mapNotNullTo(this) { (first, second) -> OTHER_PAIRS[first + second] }
            OTHER_MARKS.forEach { (mark, take) -> if (mark in letters) add(take) }
        }
    }

    private fun unpluggedTag(tag: String): Boolean {
        // Words in any script, and apart where the script changes, so "アンプラグドRemix" is two words, as "Unplugged Remix" is.
        val words = SongNames.writtenWords(tag).map(SongNames::normalize).flatMap(::scriptRuns)
            .dropWhile(::isNumber)
        val first = words.firstOrNull().orEmpty()
        val mark = UNPLUGGED_MARKS.firstOrNull(first::startsWith) ?: return false
        if (mark == UNPLUGGED && first != UNPLUGGED) return false
        // The mark itself ends in no take, so the tag's end is read with it: "アンプラグドリミックス" ends in a remix.
        return !endsInTake(words.dropLastWhile { it in VERSION_ENDINGS || isNumber(it) })
    }

    /** A styled digit, as in "𝟚𝟘𝟚𝟜", takes two characters. */
    private fun isNumber(word: String): Boolean = word.codePoints().allMatch(Character::isDigit)

    private fun withoutNumberBefore(letters: String): String {
        var start = 0
        while (start < letters.length && Character.isDigit(letters.codePointAt(start))) start += Character.charCount(letters.codePointAt(start))
        return letters.substring(start)
    }

    /** [word], as [SongNames.normalize] leaves it, split where Latin letters and digits meet another script. */
    private fun scriptRuns(word: String): List<String> = buildList {
        var start = 0
        while (start < word.length) {
            val latin = word[start] in ASCII_WORD
            var end = start + 1
            while (end < word.length && (word[end] in ASCII_WORD) == latin) end++
            add(word.substring(start, end))
            start = end
        }
    }

    /** The last of [words] is another take: "Remix", "Covers", "Off Vocal", or a word that ends in "リミックス" or "카라오케". */
    private fun endsInTake(words: List<String>): Boolean {
        val last = words.last()
        return last in TAKE_ENDINGS || words.takeLast(2).joinToString("") in TAKE_PAIRS || TAKE_MARKS.any(last::endsWith)
    }

    /** Live after a colon, in guillemets, or before "ver" or "version" in a link's own title. */
    fun liveAtEnd(title: String): Boolean {
        if (bareLiveLabel(title.substringAfterLast(':', ""))) return true
        if (bareLiveLabel(title.substringAfterLast('«', "").substringBefore('»', ""))) return true
        val word = title.takeLastWhile { !it.isWhitespace() }
        return word.lowercase(java.util.Locale.ROOT) in LIVE_VERSION_ENDINGS &&
            title.dropLast(word.length).trimEnd().takeLastWhile { !it.isWhitespace() }.lowercase(java.util.Locale.ROOT) in SongNames.liveWords
    }

    /** A video's recording notes are separate from subtitles, upload language and remaster notes. */
    fun videoRecordingNotes(name: String): Set<String> =
        tagsOf(name).map { tag ->
            SongNames.normalize(tag.takeWhile { it !in TAG_BRACKET_OPENS }).let { if (it == "fromthefirsttake") "thefirsttake" else it }
        }.filter { it in VIDEO_RECORDINGS }.toSet()

    /** What a note says was done to a recording's sound: "(Sped Up)", "Slowed + Reverb", "(8D Audio)". */
    private val SOUNDS = setOf("sped", "speed", "slowed", "reverb", "nightcore", "daycore", "8d")

    /**
     * What [title]'s notes say was done to its sound. Whatever was changed so is another recording, and neither its takes nor
     * its other notes say so: "Song (Acoustic) [Sped Up]" is acoustic too. A guest's name says nothing of it.
     */
    fun sounds(title: String): Set<String> = sounds(title, "")

    /** The same, but for the name of the [song] itself where a video has it after its artist's: "Coldplay - Speed Of Sound". */
    fun sounds(title: String, song: String): Set<String> =
        tagsOf(SongNames.withoutFeaturing(SongNames.narrow(title))).filterNot { SongNames.same(SongNames.bareTitle(it.trimStart(*TitleDelimiters.DASHES.toCharArray())), song) }
            .flatMap(SongNames::wordList).filter { it in SOUNDS }.toSet()

    /**
     * [title] says it's another version, a cover, karaoke, a remix, by a word or a mark anywhere in it, but not for the word
     * "live", which a song's own name may hold, as "Live Forever" does. When it names a live take, how or where it was
     * played is not another take either: "Song (Live Session)" says nothing about karaoke.
     */
    fun saysAnotherVersionBesidesLive(title: String): Boolean =
        if (saysLive(title)) saysAnotherVersionThanLive(title)
        else SongNames.saysAnotherVersion(title, "", "", includeLive = false)

    /**
     * As [saysAnotherVersionBesidesLive], with live written in Japanese or Korean as live too: "偽の歌 (ライブ)" is no other
     * version. Nor are the words that say how or where a live take was played: "(Live ver.)", "(En Vivo)", "[MTV Unplugged]",
     * "(Acústico MTV)", "(Live) - 2023 Mix", "(Live Session)", "(Live at Wembley, World Tour 2019)". Another cut like
     * "(Short ver.)", "(TV ver.)", "(Movie ver.)" or "(TV Size)", one with no singer like "(Off Vocal)", or another arrangement
     * like remix, cover, karaoke, piano or standalone acoustic, still is.
     */
    fun saysAnotherVersionThanLive(title: String): Boolean {
        if (takesInTags(title).any { it == Take.SHORT || it == Take.INSTRUMENTAL }) return true
        val words = SongNames.writtenWords(SongNames.narrow(title)).flatMap(::scriptRuns)
        val excused = buildString {
            append(LIVE_PRESENTATION_WORDS)
            if (allExcused(words, "ver") { before, _ -> before != null && (before in LIVE_VER_PREDECESSORS || SongNames.liveMarks.any(before::endsWith)) }) append(" ver")
            if (allExcused(words, "acustico") { before, after -> before == "mtv" || after == "mtv" }) append(" acustico")
            if (allExcused(words, "mix") { before, _ -> before != null && (before in MIX_QUALIFIERS || isMixYear(before)) }) append(" mix")
        }
        return SongNames.saysAnotherVersion(title, excused, "", includeLive = false)
    }

    private fun allExcused(words: List<String>, target: String, ok: (String?, String?) -> Boolean): Boolean =
        words.indices.all { i -> words[i] != target || ok(words.getOrNull(i - 1), words.getOrNull(i + 1)) }

    private fun isMixYear(word: String): Boolean =
        word.length == 4 && (word.startsWith("19") || word.startsWith("20")) && word.all(Char::isDigit)

    /**
     * [album] is named for an unplugged concert, so it's the live take's. By a tag, whatever show's name comes before the word,
     * and a place after it: "(MTV Unplugged)", "(Unplugged in New York)", "(Live & Unplugged)", "- Unplugged (Deluxe)". Or by
     * its whole name, with [artist]'s taken off either end, as one store names the album another tags: "Unplugged", one led by
     * the show's own name, "MTV Unplugged" or "Band: MTV Unplugged in New York", or "Unplugged in Tokyo". With more of a name
     * after it, the word is a name:
     * "Unplugged Hearts", "(Unplugged Hearts Edition)", and "(Unplugged Version)", as often a studio take. A tag of another
     * take, "(Karaoke Unplugged)" or the "[Remix]" of "(MTV Unplugged) [Remix]", makes the album that take's. Read on a
     * compatibility copy, as a store may write it wide: "（ＭＴＶ　Ｕｎｐｌｕｇｇｅｄ）".
     */
    fun namesUnpluggedShow(album: String, artist: String): Boolean {
        val written = Normalizer.normalize(withoutAddedSongs(album), Normalizer.Form.NFKC)
        val tags = tagsOf(written)
        if (tags.any(::saysAnotherVersionThanLive)) return false
        return tags.any(::tagNamesUnpluggedShow) || namedForUnpluggedShow(SongNames.wordList(SongNames.bareTitle(written)), artist)
    }

    /** A tag's own words end in "Unplugged", or go on with where the show was, or name "Acústico MTV". A tag inside it, "(Deluxe)", is read on its own. */
    private fun tagNamesUnpluggedShow(tag: String): Boolean {
        val words = SongNames.wordList(tag.takeWhile { it !in TAG_BRACKET_OPENS })
        if (words.zipWithNext().any { (a, b) -> setOf(a, b) == ACUSTICO_MTV }) return true
        val at = words.indexOf("unplugged")
        return at >= 0 && words.getOrNull(at + 1).let { it == null || it in SHOW_PLACES }
    }

    /** [words], the album's name before its tags, are the show's once [artist]'s own words are off either end. */
    private fun namedForUnpluggedShow(words: List<String>, artist: String): Boolean {
        val credits = (listOf(artist) + SongNames.artistNames(artist)).map(SongNames::wordList)
        val name = credits.fold(words) { left, credit -> left.withoutEnd(credit) }
        return name == listOf("unplugged") || name.take(2) == MTV_UNPLUGGED || name.take(2) == UNPLUGGED_IN && name.size > 2
    }

    private fun List<String>.withoutEnd(credit: List<String>): List<String> = when {
        take(credit.size) == credit -> drop(credit.size)
        takeLast(credit.size) == credit -> dropLast(credit.size)
        else -> this
    }

    private val SHOW_PLACES = setOf("in", "at", "from", "live")
    private val MTV_UNPLUGGED = listOf("mtv", "unplugged")
    private val ACUSTICO_MTV = setOf("acustico", "mtv")
    private val UNPLUGGED_IN = listOf("unplugged", "in")

    /** Read only a disco note on a normalized copy. The matcher still needs the original title or album. */
    fun namesDisco(name: String): Boolean =
        tagsOf(Normalizer.normalize(name, Normalizer.Form.NFKC)).any { tag ->
            // A dash note or an outer bracket can hold a second tag, such as a remaster note.
            SongNames.normalize(tag.takeWhile { it !in TAG_BRACKET_OPENS }) in DISCO_LABELS
        }

    /** [name]'s letters, [SongNames.normalize]d, without the disco note they end in: "Album (ディスコ版)" and "Album - Ｄｉｓｃｏ　Ｖｅｒ．" are both "album". */
    fun withoutDiscoNote(name: String): String {
        val letters = SongNames.normalize(SongNames.narrow(name))
        return letters.removeSuffix(DISCO_LABELS.filter(letters::endsWith).maxByOrNull(String::length).orEmpty())
    }

    /** A link can name a disco recording without using the same note delimiters as a search result. */
    fun requestsDisco(name: String): Boolean {
        val written = Normalizer.normalize(name, Normalizer.Form.NFKC)
        val words = SongNames.writtenWords(written)
        val joined = words.any { it == "discoversion" || it == "discomix" }
        if (joined || words.zipWithNext().any { (first, second) -> first == "disco" && second in DISCO_LATIN_ENDINGS }) return true
        val letters = SongNames.normalize(written)
        return DISCO_JAPANESE_LABELS.any { it in letters }
    }

    private val DISCO_LATIN_ENDINGS = setOf("version", "mix", "ver")
    private val DISCO_JAPANESE_LABELS = listOf(
        "DISCOバージョン", "プロモーション用DISCOバージョン",
        "ディスコバージョン", "ディスコヴァージョン", "ディスコ版",
        "プロモーション用ディスコバージョン", "プロモーション用ディスコヴァージョン", "プロモーション用ディスコ版"
    ).map(SongNames::normalize).toSet()
    private val DISCO_LABELS = DISCO_LATIN_ENDINGS.map { "disco$it" }.toSet() + DISCO_JAPANESE_LABELS

    /** The text of each tag in [name]: what's inside brackets, and what follows a dash set apart by spaces. */
    fun tagsOf(name: String): List<String> = inBrackets(name) + afterDashes(name)

    /** What's inside each of [name]'s brackets, but those within others. */
    fun inBrackets(name: String): List<String> {
        val tags = mutableListOf<String>()
        var depth = 0
        var start = 0
        name.forEachIndexed { at, char ->
            when {
                char in TAG_BRACKET_OPENS -> if (depth++ == 0) start = at + 1
                char in TAG_BRACKET_CLOSES && depth > 0 -> if (--depth == 0) tags += name.substring(start, at)
            }
        }
        return tags
    }

    /** What follows each of [name]'s dashes set apart by spaces, up to the next. */
    fun afterDashes(name: String): List<String> = partsAtDashes(name).drop(1)

    /** The brackets that hold a tag; 「」 hold a show's name, or a quote. */
    private const val TAG_BRACKET_OPENS = "([【〔（［"
    private const val TAG_BRACKET_CLOSES = ")]】〕）］"

    /** [name] cut at each dash set apart by spaces, which starts the part after it. */
    private fun partsAtDashes(name: String): List<String> {
        val cuts = (1 until name.lastIndex).filter { name[it] in TitleDelimiters.DASHES && name[it - 1].isWhitespace() && name[it + 1].isWhitespace() }
        return (listOf(0) + cuts).zip(cuts + name.length) { from, to -> name.substring(from, to) }
    }

    fun isLiveTag(tag: String, includeUnclearLive: Boolean = false): Boolean {
        val words = SongNames.wordList(tag).dropWhile { it.all(Char::isDigit) }
        val first = words.firstOrNull()
        return liveTag(first, words, includeUnclearLive) || words.take(2).joinToString("") in LIVE_PAIRS ||
            SongNames.liveMarks.any(withoutNumberBefore(SongNames.normalize(tag))::startsWith)
    }

    /** How deep a tag inside others is still read. No name has more, and each deeper one would take more of the stack. */
    private const val DEEPEST = 16

    /** The takes [tag] says, and those in it, [depth] tags inside the name's own. */
    private fun otherTakesOf(tag: String, firstWords: Map<String, Take> = OTHER_FIRST_WORDS, depth: Int = 0): Set<Take> {
        val words = SongNames.wordList(tag).dropWhile { it.all(Char::isDigit) }
        val first = words.firstOrNull()
        val pair = words.take(2).joinToString("")
        // A live note can also name a take, as "Live Karaoke" or "ライブカラオケ" does.
        val other = when {
            first in SongNames.liveWords -> words.drop(1)
            pair in LIVE_PAIRS -> words.drop(2)
            else -> words
        }
        val letters = withoutNumberBefore(SongNames.normalize(tag))
        val afterLive = SongNames.liveMarks.firstOrNull(letters::startsWith)?.let(letters::removePrefix) ?: letters
        val start = OTHER_MARKS.entries.firstOrNull { afterLive.startsWith(it.key) }?.value
            ?: other.firstOrNull()?.let(firstWords::get)
            ?: OTHER_PAIRS[other.take(2).joinToString("")]
        // The last take word names the take the words before it describe: "(Piano Karaoke Version)" is karaoke,
        // "(Acoustic Cover by Artist)" a cover.
        val direct = lastTakeOf(other, start != null) ?: start
        val inside = if (depth < DEEPEST) tagsOf(tag).flatMap { otherTakesOf(it, firstWords, depth + 1) } else emptyList()
        return setOfNotNull(direct) + inside
    }

    private fun lastTakeOf(words: List<String>, alreadyTake: Boolean): Take? {
        val beforeBy = words.takeWhile { it != "by" }
        return when {
            alreadyTake -> beforeBy.asReversed().firstNotNullOfOrNull(OTHER_LAST_WORDS::get)
            else -> trailingTake(words) ?: trailingTake(beforeBy)
        }
    }

    private fun trailingTake(words: List<String>): Take? =
        words.dropLastWhile { it in TAKE_QUALIFIERS || it.all(Char::isDigit) }.lastOrNull()?.let(OTHER_LAST_WORDS::get)

    private fun liveTag(first: String?, words: List<String>, includeUnclearLive: Boolean): Boolean {
        if (first !in SongNames.liveWords) return false
        if (first != "live" || includeUnclearLive || words.size == 1) return true
        val following = words[1]
        return following in LIVE_NOTE_WORDS || following.all(Char::isDigit)
    }

    private val LIVE_VERSION_ENDINGS = setOf("ver", "ver.", "version")
    private val LIVE_PAIRS = setOf("envivo", "aovivo", "endirecto")
    private val bareLiveLabels = SongNames.liveWords + LIVE_PAIRS + setOf("livever", "liveversion") +
        SongNames.liveMarks.flatMap { mark -> listOf("", "版", "バージョン", "버전").map { suffix -> mark + SongNames.normalize(suffix) } }
    private val LIVE_ALBUM_LABELS = listOf(
        "live", "live ver", "live version", "en vivo", "ao vivo", "ライブ", "ライヴ", "ライブバージョン", "ライヴバージョン", "现场版", "現場版", "라이브", "라이브버전"
    ).map(SongNames::normalize).toSet()
    private val LIVE_NOTE_WORDS = setOf(
        "at", "from", "in", "on", "version", "ver", "performance", "recording", "session", "sessions", "concert", "tour", "acoustic", "unplugged",
        "remix", "cover", "karaoke", "demo", "demos", "instrumental", "instrumentals", "inst", "piano", "guitar", "acapella", "acappella",
        "cappella"
    )
    private val VIDEO_RECORDINGS = listOf(
        "English Version", "Japanese Version", "Korean Version", "Spanish Version", "Versión Español", "Reprise",
        "THE FIRST TAKE", "Christmas Version", "クリスマスバージョン", "Ballad Version", "バラードバージョン"
    ).map(SongNames::normalize).toSet()
    /** How or where the live take was played is not another arrangement. */
    private const val LIVE_PRESENTATION_WORDS = "unplugged mtv session sessions concert tour"
    private val LIVE_VER_PREDECESSORS = SongNames.liveWords + LIVE_PRESENTATION_WORDS.split(' ')
    private val MIX_QUALIFIERS = setOf("stereo", "mono")
    private const val ASCII_WORD = "abcdefghijklmnopqrstuvwxyz0123456789"
    private const val UNPLUGGED = "unplugged"

    /** What says in a note, wherever in it, where or how a concert was played: "(BBC Session)", "(In Concert)", "(Acústico MTV)". */
    private val CONCERT_NOTES = setOf("live", "vivo", "directo", UNPLUGGED, "acustico", "acustica", "acoustique", "session", "sessions",
        "concert", "concierto", "inconcerto")

    private val UNPLUGGED_MARKS = listOf(UNPLUGGED, "アンプラグド", "언플러그드").map(SongNames::normalize)

    /** What a take's name may end in that says nothing of the take: "(Unplugged Remix Version)" is a remix. */
    private val VERSION_ENDINGS = listOf("version", "versions", "ver", "edit", "バージョン", "버전").map(SongNames::normalize).toSet()

    /** The same takes in two words, and in other scripts, as a word ends: "アンプラグド・リミックス" is a remix. */
    private val TAKE_PAIRS = setOf("offvocal", "offvoice")
    private val TAKE_MARKS = listOf(
        "リミックス", "리믹스", "混音", "カバー", "カヴァー", "翻唱", "커버", "歌ってみた", "演奏してみた", "弾いてみた", "叩いてみた",
        "カラオケ", "伴唱", "卡拉ok", "노래방", "伴奏", "伴奏版", "オフボーカル", "オフヴォーカル", "オフボ", "インスト", "纯音乐", "純音樂", "인스트"
    ).map(SongNames::normalize)
    private val OTHER_FIRST_WORDS = kinds(
        Take.KARAOKE to "karaoke ktv", Take.INSTRUMENTAL to "instrumental inst", Take.ACOUSTIC to "acoustic unplugged", Take.DEMO to "demo",
        Take.COVER to "cover", Take.PIANO to "piano", Take.GUITAR to "guitar", Take.REMIX to "remix", Take.MUSIC_BOX to "orgel musicbox",
        Take.A_CAPPELLA to "acapella acappella cappella", Take.SHORT to "short"
    )

    // The album or the song's known name can tell which arrangement it is. A translated label alone
    // must not let the picker take an unrelated title by an unknown artist for the song.
    private val VERSION_WORDS = OTHER_FIRST_WORDS + kinds(Take.ACOUSTIC to "acustico acustica")

    // What only an album says, of every song on it: "(Instrumentals)". "(Remixes)" and "(Covers)" say nothing of each one, as
    // such a release often starts with the song itself.
    private val OF_EVERY_SONG = kinds(
        Take.INSTRUMENTAL to "instrumentals", Take.DEMO to "demos", Take.A_CAPPELLA to "acapellas acappellas cappellas"
    )
    private val ALBUM_WORDS = VERSION_WORDS + OF_EVERY_SONG

    /** See [alsoSaid]. */
    private val WAYS_PLAYED = setOf(Take.INSTRUMENTAL, Take.ACOUSTIC, Take.PIANO, Take.GUITAR, Take.MUSIC_BOX)
    private val TOLD_ALONE = setOf(Take.KARAOKE, Take.COVER, Take.REMIX)

    /** What joins an album's songs and what else is on it: "Songs and Instrumentals". */
    private val JOINS = setOf("and", "with", "plus", "y", "e", "et", "und")

    /** What's written for a piano or a guitar: "Piano Works", "Guitar Concertos". */
    private val WORKS = setOf(
        "works", "music", "pieces", "sonata", "sonatas", "concerto", "concertos", "trio", "trios", "quartet", "quartets", "quintet", "quintets"
    )

    /** What follows "bonus" where songs are added to an album, and not in a hall's name, as in "Live at Bonus Arena". */
    private val ADDED = setOf("track", "tracks", "song", "songs", "edition", "version", "disc", "disk", "cd", "dvd", "ep", "album")

    /** A bonus track, as in "ライブ・ボーナストラック", or the karaoke that comes with a song, "オリジナル・カラオケ付". */
    private val ADDED_MARKS = listOf("ボーナストラック", "ボーナスディスク", "보너스트랙", "カラオケ付", "カラオケ入", "カラオケ収録").map(SongNames::normalize)

    /** What says that an album has something else too: "(Incl. Instrumental)". */
    private val INCLUDING = setOf("incl", "including", "includes", "include", "inkl", "inklusive")

    /** The same, only right before what it has: "(2 Tracks mit Instrumental)", and not "(With You) [Karaoke]". */
    private val BESIDES = setOf("with", "plus", "mit", "avec", "con", "w")

    /** What joins two kinds of songs: "(Vocal and Instrumental)". What's "with" another is one, "(Karaoke with Backing Vocals)". */
    private val BOTH = setOf("and", "plus", "y", "e", "et", "und")

    /** The song as it is, beside any other take of it: "(Original & Remix)". */
    private val PLAIN = setOf("main", "original", "originals")

    /** What only a take that's sung is, beside one without words: "(Radio Edit & Instrumental)". */
    private val SUNG = setOf("vocal", "vocals", "single", "album", "radio", "club", "extended", "full", "clean", "dirty", "explicit")
    private val KINDS_OF_SONGS = setOf("version", "versions", "ver", "edit", "edits", "edition", "mix", "mixes", "track", "tracks")
    private val WORDLESS = setOf(Take.KARAOKE, Take.INSTRUMENTAL, Take.A_CAPPELLA)

    /** What can join a new mix and its remaster, or end them, in an album's name: "Remix and Remaster Edition". */
    private val NEW_MIX_JOINS = setOf("and", "edition", "version")

    /** "Off Vocal", "TV Size": no word of its own says it, but both together do. */
    private val OTHER_PAIRS = kinds(Take.INSTRUMENTAL to "offvocal offvoice", Take.SHORT to "tvsize tvedit tvver opsize edsize")
    private val OTHER_LAST_WORDS = kinds(Take.REMIX to "remix", Take.COVER to "cover", Take.KARAOKE to "karaoke", Take.INSTRUMENTAL to "instrumental")
    private val TAKE_QUALIFIERS = setOf("version", "ver", "edit", "edition")

    /** The takes a tag after "Unplugged" may end in, in its words: a remix, a cover, karaoke or an instrumental. */
    private val TAKE_ENDINGS = OTHER_LAST_WORDS.keys + setOf("remixes", "covers", "instrumentals", "inst")

    /**
     * How a tag of another take starts, written as [SongNames.normalize] leaves it, which takes the marks off ブ and splits 커버 into its
     * letters. Singing, or playing, a song "てみた" is a fan's cover of it.
     */
    private val OTHER_MARKS = kinds(
        Take.KARAOKE to "カラオケ 伴唱 卡拉ok 노래방",
        Take.INSTRUMENTAL to "伴奏 オフボーカル オフヴォーカル オフボ インスト 纯音乐 純音樂 伴奏版 인스트",
        Take.ACOUSTIC to "弾き語り アコースティック アンプラグド 어쿠스틱",
        Take.COVER to "歌ってみた 演奏してみた 弾いてみた 叩いてみた カバー カヴァー 翻唱 커버",
        Take.REMIX to "リミックス 리믹스 混音",
        Take.PIANO to "ピアノ", Take.GUITAR to "ギター", Take.MUSIC_BOX to "オルゴール", Take.A_CAPPELLA to "アカペラ", Take.MEDLEY to "メドレー", Take.PRACTICE to "練習",
        Take.SHORT to "ショートバージョン ショートver ショートサイズ tvサイズ tvバージョン tvヴァージョン"
    ).mapKeys { SongNames.normalize(it.key) }

    /** Each word of each take's words, split at spaces, to its take. */
    private fun kinds(vararg takes: Pair<Take, String>): Map<String, Take> =
        takes.flatMap { (take, words) -> words.split(' ').map { it to take } }.toMap()
}
