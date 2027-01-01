package com.astrovm.crosstune

import okio.utf8Size
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Base64
import java.util.BitSet

/** What Crosstune knows about an item; [artist] is blank for artists and playlists. */
internal data class MusicMetadata(
    val title: String,
    val artist: String,
    val type: ItemType = ItemType.TRACK,
    /** Cover art, thumbnail or artist picture, when the service gives one. */
    val artworkUrl: String? = null,
    /** A playlist's songs, as far as its service shows them without signing in; empty otherwise. */
    val tracks: List<MusicMetadata> = emptyList(),
    /** A playlist's song on its own service, which some covers are looked up by; or a Deezer link's own item, as TIDAL finds an artist by it. */
    val url: String? = null,
    /** How many songs a playlist has, when its service says and lists fewer of them. */
    val trackCount: Int? = null,
    /** How long a song lasts, when its service or the app playing it says, to tell its versions apart. */
    val lengthMs: Long? = null,
    /** The playing app's recording, when it identifies it; a duration-based identity when it doesn't. */
    val recordingId: String? = null,
    /**
     * How long it lasts where it was heard or opened, when the app playing it says nothing: enough to
     * tell apart timed copies of its takes, but not to say this recording is that one.
     */
    val heardLengthMs: Long? = null,
    /**
     * What an app plays with no song named, as [Unnamed.played] asks for it: had only by its app, by what it's
     * called there, never as a song by its name, whatever it's called. Never kept or sent anywhere.
     */
    val unnamed: Boolean = false,
    /** The recording's album name, when the service or playing app gives one. */
    val album: String? = null,
    /**
     * Whether a song or album link is the explicit edition, when its service says: Deezer and Apple say it of the
     * album, Spotify of each song. An explicit and a clean edition go by one name, so only this tells them apart.
     */
    val explicit: Boolean? = null,
    /** The recording code on a Deezer link or a song in a list. */
    val isrc: String? = null,
    /** An album link's barcode, when its service gives it, as Deezer does: the edition itself, which TIDAL looks up. */
    val upc: String? = null,
    /**
     * Whether the link says its edition but it couldn't be read, as when Spotify's embed page failed, or Recent
     * has it from before editions counted: no answer yet, unlike a service that doesn't say. See [explicit].
     */
    val editionUnread: Boolean = false,
    /** An album link's kind of release, as Deezer names them: album, single, ep or compile, when its service says. */
    val releaseType: String? = null,
    /**
     * The app that plays it, by package, when it was named by what that app says, so Recent knows which app's words its
     * artist may carry. Kept with the song in Recent, never sent anywhere; Shazam's names have none.
     */
    val playedBy: String? = null
) {
    val instrumentalAlbum: String? = album?.takeIf(SongNames::albumOfInstrumentals)

    /**
     * Which song this is on a screen, to keep what was done for it until another comes: all of it but its cover, which can come
     * later for the same song. Two recordings of one song, told apart by their player's ids, are two songs.
     */
    val identity: MusicMetadata get() = copy(artworkUrl = null)
}

/** The most bytes of text to keep of a list: a service's whole answer is far shorter. */
private const val MOST_LIST_BYTES = 32L * 1024 * 1024

/**
 * An album with its name on each song its service says none of: picked from it, "Song" on "Hits (Live)" isn't the studio's.
 * Recent writes that name out for each, so of an album whose name was made to be long, only the first songs that fit are left.
 */
internal fun MusicMetadata.withItsNameOnSongs(): MusicMetadata {
    var room = MOST_LIST_BYTES
    val named = tracks.asSequence().map { if (it.album.isNullOrBlank()) it.copy(album = title) else it }
    return copy(tracks = named.takeWhile { song ->
        room -= listOfNotNull(song.title, song.artist, song.artworkUrl, song.url, song.album).sumOf(String::utf8Size)
        room >= 0
    }.toList())
}

/** Turns each service's page, oEmbed or API response into [MusicMetadata]. Returns null when unusable. */
internal object MetadataParsers {
    private val metaTagRegex = phoneRegex("""<meta\s[^>]*>""", RegexOption.IGNORE_CASE)
    internal val titleTag = PageParts(phoneRegex("<title", RegexOption.IGNORE_CASE), phoneRegex("</title>", RegexOption.IGNORE_CASE), without = '<')
    private val attributeRegex = phoneRegex("""(?<![A-Za-z:_-])([A-Za-z:_-]++)\s*+=\s*+(?:"([^"]*+)"|'([^']*+)')""")
    private val tidalSuffixRegex = phoneRegex("""(^|\s)on TIDAL$""")
    private val entityRegex = phoneRegex("""&(#[0-9]+|#[xX][0-9A-Fa-f]+|[A-Za-z]+);""")
    // https://developers.deezer.com/api/errors
    private const val DEEZER_QUOTA_EXCEEDED = 4
    private const val DEEZER_SERVICE_BUSY = 700
    private const val DEEZER_DATA_NOT_FOUND = 800
    private val namedEntities = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " "
    )

    /**
     * The artist on the first line, and the song in the first 「」 or 『』 after them with something in it:
     * "YOASOBI「アイドル」". One with only spaces in it is taken out first, see [withoutBlankSong]. What follows is anything, a line break too. "Vlog" on a line of its own is no artist, so
     * "Vlog\nYOASOBI「アイドル」" is no song.
     */
    private val bracketedSongRegex = phoneRegex("""^(?>(.*?)$SPACES_START\s*+[「『](?![」』]))([^」』]++)[」』](?s:.*)""")

    /**
     * The artist and the song of a title that names the song in 「」 or 『』, as [bracketedSongRegex] reads it, as main
     * read it on a phone: "Artist「？」" names "？", and "Artist「♡」" names "♡". A "|" alone names none, see [namesASong].
     * Where the first names none, it's the song main read, a later one on a later line or none, as "A「|」\n「B」" names
     * "B" and "「|」\nQ" none. With no line after, main read that first one.
     */
    fun bracketedSong(title: String): Pair<String, String>? {
        val text = withoutBlankSong(title)
        val (artist, song) = bracketedSongRegex.matchEntire(text)?.destructured ?: return null
        val read = if (namesASong(song)) artist to song else songAsMainRead(text)
        return read?.takeIf { (_, named) -> namesASong(named) }
    }

    /**
     * The artist and the song of a title as Korean labels write a video's: "BTS (방탄소년단) 'Dynamite' Official MV",
     * "BLACKPINK - 'How You Like That' M/V". Only the word for its video right after them tells that the quotes hold the
     * whole song.
     */
    private fun quotedSong(video: String): Pair<String, String>? {
        val title = withoutHandle(video)
        val end = wordsEnd(title)
        val named = withoutLastWord(title, end, VIDEO_WORDS) ?: return null
        val said = withoutLastWord(named, named.length, OFFICIAL) ?: named
        val open = QUOTES[said.lastOrNull()]
        val at = (0 until said.lastIndex).firstOrNull { said[it] == open && (it == 0 || said[it - 1].isWhitespace() || said[it - 1] in TAG_CLOSES) }
        val song = at?.let { said.substring(it + 1, said.lastIndex).trim() }?.takeIf(::namesASong) ?: return null
        // What says which recording it's of is the song's, beside the artist or after its video's word: "[Karaoke] Band", "MV (Live)".
        val notes = title.substring(end).trim().takeIf { Takes.takesInTags(it).isNotEmpty() || Takes.sounds(it).isNotEmpty() || saysLanguageSung(it) }
        val before = said.substring(0, at).trimEnd { it.isWhitespace() || it in TitleDelimiters.DASHES }.trimStart()
        val sounds = soundsBeside(before)
        val artist = withoutSeries(between(before, sounds).joinToString(" ").trim())
        return withoutHangulNames(outOfBrackets(artist)) to (listOf(song) + sounds.map(before::substring) + listOfNotNull(notes)).joinToString(" ")
    }

    /** Whether a video's [notes] say it's sung in another language, "(Chinese ver.)". Languages alone, "(ENG/CHN)", are its subtitles'. */
    private fun saysLanguageSung(notes: String): Boolean =
        Takes.inBrackets(notes).map(SongNames::words).any { words -> words.any { it in SAYS_VERSION } && words.any { it in SUNG_IN } }

    /**
     * The tags in what's [before] a video's song that say which recording it is. One that says the name beside it is a name,
     * "스피드 (SPEED)", and so is one with nothing beside it, "[Karaoke] 'Star' MV".
     */
    private fun soundsBeside(before: String): List<IntRange> {
        val tags = bracketTags(before, TAG_OPENS, TAG_CLOSES).filter { before.substring(it).let { tag -> saysAnotherSound(tag) || saysLanguageSung(tag) } }
        val beside = between(before, tags).map { withoutSeries(it.trim()) }
        fun isAName(tag: String, at: Int): Boolean {
            // In a list each name is the one at the same place in the other, "Band & DAY6 (밴드 & 데이식스)", or else the one next to it.
            val said = everyNameIn(tag.substring(1, tag.lastIndex))
            val pairs = beside.subList(at, at + 2).map(::everyNameIn).flatMap { said.zip(it) + said.reversed().zip(it.reversed()) }
            return pairs.any { (one, other) -> isSurelySaidAs(one, other) || isSurelySaidAs(other, one) || one.isNotEmpty() && one.lowercase() == other.lowercase() }
        }
        // "[Guitar ver.]" is never one, though it can sound like it.
        val sounds = tags.filterIndexed { at, place -> before.substring(place).let { SongNames.words(it).any(SAYS_VERSION::contains) || !isAName(it, at) } }
        return sounds.takeIf { between(before, it).any(String::isNotBlank) }.orEmpty()
    }

    /** The names in a [text], parted at signs with no spaces too, "Band&DAY6". */
    private fun everyNameIn(text: String): List<String> =
        namesIn(wordsOf(SIGNS.fold(text) { apart, sign -> apart.replace("$sign", " $sign ") }))

    /** What [text] has before, between and after some [places] in it. */
    private fun between(text: String, places: List<IntRange>): List<String> =
        (listOf(-1) + places.map { it.last }).zip(places.map { it.first } + text.length) { before, after -> text.substring(before + 1, after) }

    /**
     * A video's [artist] without the series that some labels say first, "[STATION] aespa". One with no name after it is the name,
     * "[Band]", and so is one joined to the next, "[Band] & aespa".
     */
    private fun withoutSeries(artist: String): String {
        val tag = bracketTags(artist, TAG_OPENS, TAG_CLOSES).firstOrNull()?.takeIf { it.first == 0 && artist[0] == '[' } ?: return artist
        val after = artist.substring(tag.last + 1)
        val name = after.trimStart()
        return if (name == after || name.substringBefore(' ') in ONLY_JOINS) artist else name
    }

    /** A [name] that is all in brackets without them, "[Band]". */
    private fun outOfBrackets(name: String): String =
        if (bracketTags(name, TAG_OPENS, TAG_CLOSES).firstOrNull() == name.indices) name.substring(1, name.lastIndex) else name

    /**
     * An [artist] with each name in Hangul left out where one in Latin letters is beside it, as other services write it: "BTS
     * (방탄소년단)", "지코 (ZICO)", "Crush 크러쉬 X 태연".
     */
    private fun withoutHangulNames(artist: String): String {
        val words = wordsOf(artist)
        val joins = signsBetweenNames(words)
        val inTags = namesInTags(artist)
        // "태연 & 비 (RAIN) & BoA".
        val ofLists = if (1 in inTags) emptySet() else signsOfLists(words, joins, inTags.any { it != 0 })
        val parting = joins.filterNot(ofLists::contains)
        val names = placesBetween(parting, words.size)
        fun said(name: Iterable<Int>) = name.joinToString(" ") { words[it] }
        val latin = names.map { name -> name.filter { !hasHangul(words[it]) && it !in ofLists } }
        fun isAName(latin: List<Int>) = latin.any { hasLatin(words[it]) && (!isAJoin(words[it]) || it == 0 || it == words.lastIndex) }
        if (latin.none(::isAName)) return artist
        val kept = names.zip(latin) { all, latin -> if (isAName(latin) && latin.size < all.count()) outOfBrackets(said(latin)) else said(all) }
        return outOfBrackets(kept.zip(parting.map { " ${words[it]} " } + "", String::plus).joinToString("").replace(" ,", ",").replace(IN_A_TAG, ' '))
    }

    /** The places of each name's words, of [count] with [signs] between two names. */
    private fun placesBetween(signs: List<Int>, count: Int): List<IntRange> =
        (listOf(-1) + signs).zip(signs + count) { before, after -> before + 1 until after }

    /** Which of an artist's [words] join two names. */
    private fun signsBetweenNames(words: List<String>): List<Int> {
        val ofNames = signsOfNames(words)
        // One before another, or before a tag in Hangul, is of the name too: "MONSTA X & Crush", "MONSTA X (몬엑)".
        fun joinsTwo(at: Int) = at + 1 in ofNames || !isAJoin(words[at + 1]) && !isATagInHangul(words[at + 1])
        return (1 until words.lastIndex).filter { isAJoin(words[it]) && it !in ofNames && joinsTwo(it) }
    }

    private fun isAJoin(word: String) = word.lowercase() in JOINS

    private fun isATagInHangul(word: String) = hasHangul(word) && outOfBrackets(word) != word

    /** The names among [words], each without its spaces, parted at every word that can join two. */
    private fun namesIn(words: List<String>): List<String> =
        words.joinToString("") { if (isAJoin(it)) "\n" else it }.split('\n')

    /** Which of an artist's [words] are the "X" of a name, as one in Hangul says: "MONSTA X 몬스타엑스". */
    private fun signsOfNames(words: List<String>): Set<Int> {
        val names = namesIn(words)
        val inHangul = names.map { it.filter(::isSyllable) }
        val before = soundsOf(inHangul.firstOrNull { it.endsWith(X_IN_HANGUL) }.orEmpty().removeSuffix(X_IN_HANGUL))
        val after = soundsOf(inHangul.firstOrNull { it.startsWith(X_IN_HANGUL) }.orEmpty().removePrefix(X_IN_HANGUL))
        return words.indices.filter { isAJoin(words[it]) }.filterIndexed { at, sign ->
            words[sign].equals("x", ignoreCase = true) && (isSaidAs(names[at], before) || isSaidAs(names[at + 1], after))
        }.toSet()
    }

    /**
     * How many names an [artist]'s tags in Latin letters have, each right after a name in Hangul: one is of that name, "비 (RAIN)",
     * and more are a list's, "로꼬, 화사 (Loco, Hwasa)".
     */
    private fun namesInTags(artist: String): List<Int> {
        fun isOfNames(tag: IntRange): Boolean {
            val before = (tag.first - 1 downTo 0).firstOrNull { !artist[it].isWhitespace() }
            val next = artist.getOrNull(tag.last + 1) ?: ' '
            // More of its name can follow it, "(G)I-DLE".
            return before != null && isSyllable(artist[before]) && (next.isWhitespace() || next in ENDS)
        }
        return bracketTags(artist, TAG_OPENS, TAG_CLOSES).filter(::isOfNames).map { everyNameIn(artist.substring(it)).count(::hasLatin) }
    }

    /**
     * Which of the [joins] among an artist's [words] are inside a list in Hangul of the names in Latin letters beside it, "로꼬, 화사
     * (Loco, Hwasa)". Those can have more signs, of their own: "로꼬 X 투모로우바이투게더 (Loco X TOMORROW X TOGETHER)".
     */
    private fun signsOfLists(words: List<String>, joins: List<Int>, isAListInBrackets: Boolean): Set<Int> {
        val names = placesBetween(joins, words.size).map { it.map(words::get) }
        val inHangul = joins.zip(names.drop(1)).filter { (_, name) -> hasHangul(name.first()) }.map { it.first }.toSet()
        val scripts = names.flatten().map(::hasHangul)
        val areTwoLists = inHangul.size * 2 <= joins.size && scripts.zipWithNext().count { (one, next) -> one != next } == 1
        return if (areTwoLists && !isOneInBoth(names, isAListInBrackets)) inHangul else emptySet()
    }

    /** Whether the name where [names] go from one script to the other is one written in both, "Crush X Dean 딘 X 태연". */
    private fun isOneInBoth(names: List<List<String>>, isAListInBrackets: Boolean): Boolean {
        // "Loco & Hwasa & 태연" has none.
        val both = names.firstOrNull { it.any(::hasHangul) && !it.all(::hasHangul) } ?: return true
        // Whether one name can be the other, and how many letters it starts with as that is said.
        fun alike(latin: List<String>, hangul: List<String>): Pair<Boolean, Int> {
            val name = latin.filterNot(::hasHangul).joinToString("").lowercase()
            val said = hangul.filter(::hasHangul).joinToString("")
            return isSaidAs(name, soundsOf(said)) to name.filter(::isLatin).commonPrefixWith(Readings.romaja(said)).length
        }
        val own = alike(both, both)
        fun isCloser(end: Pair<Boolean, Int>) =
            if (isAListInBrackets) end.first || !own.first else end.first > own.first || end.first == own.first && end.second > own.second
        // In two lists it's the first or the last of one that is the same of the other, "BoA, B.I 보아, 비아이".
        val isAtAnEnd = listOf(names.first(), names.last()).any { isCloser(alike(it, both)) || isCloser(alike(both, it)) }
        // A tag that ends before the next name is only of the one before it, "Crush X BTS (방탄소년단) X 태연".
        return !isAtAnEnd || both.any(::isATagInHangul)
    }

    /** The consonants of a name in [hangul], each as the letters that Latin names write it with. */
    private fun soundsOf(hangul: String): List<String> = buildList {
        for (letter in Readings.romaja(hangul)) WRITTEN_AS.firstOrNull { letter in it.first }?.second?.let { if (it != lastOrNull()) add(it) }
    }

    /** Whether a [name] in Latin letters has the [sounds] of one in Hangul, in order: "MONSTA" those of "몬스타". */
    private fun isSaidAs(name: String, sounds: List<String>): Boolean {
        var said = 0
        fun says(letter: Char): Boolean {
            val isNext = letter in sounds.getOrNull(said).orEmpty()
            if (isNext) said++
            // One written twice is said once, "Class", and an "r" can go unsaid, "Monster".
            return isNext || letter !in ALWAYS_SAID || letter in sounds.getOrNull(said - 1).orEmpty()
        }
        // One of vowels alone tells nothing.
        return sounds.isNotEmpty() && name.lowercase().replace("x", "ks").all(::says) && said == sounds.size
    }

    /**
     * Whether a [name] in Latin letters is the one in [hangul] beyond doubt, "SPEED" and "스피드", as a word for a recording can sound like
     * a short one, "[Live] 라비", or like one that starts otherwise, "스테이씨 (Acoustic)".
     */
    private fun isSurelySaidAs(name: String, hangul: String): Boolean {
        val said = hangul.filter(::isSyllable)
        val sounds = soundsOf(said)
        return sounds.size > 2 && isSaidAs(name, sounds) && start(name) == start(Readings.romaja(said))
    }

    /** How a [name] starts: with an "i", another vowel or neither. */
    private fun start(name: String): Int = STARTS.indexOfFirst { name.take(1).lowercase() in it }

    /** Whether a [word] is only digits, of any script, "𝟙" too, which is two chars. */
    private fun isNumber(word: String) = word.codePoints().allMatch(Character::isDigit)

    /**
     * The words of an [artist]'s names, with each comma apart. A number after a word in Hangul is left out when the other name says it
     * too, "NCT 127 엔시티 127".
     */
    private fun wordsOf(artist: String): List<String> {
        val words = withTagsApart(withSignsApart(artist.map { if (it.isWhitespace()) ' ' else it }.joinToString(""))).replace(", ", " , ").split(' ').filter { it.isNotEmpty() }
        fun isAfterHangul(at: Int) = at > 0 && hasHangul(words[at - 1])
        val others = words.filterIndexed { at, _ -> !isAfterHangul(at) }.map { it.trim('(', ')', '[', ']') }.toSet()
        return words.filterIndexed { at, word -> !(isNumber(word) && isAfterHangul(at) && word in others) }
    }

    /**
     * An [artist] with its tags in Hangul as one word each, with what's in Hangul right after it, as in "(여자)아이들", and those in Latin
     * letters after Hangul without their brackets.
     */
    private fun withTagsApart(artist: String): String {
        val kept = artist.map(Char::toString).toMutableList()
        var from = 0
        var isBesideHangul = false
        val isListedTwice = SIGNS.fold(listOf(artist)) { names, sign -> names.flatMap { it.split(sign) } }.drop(1).any(::startsWithALatinTag)
        for (tag in bracketTags(artist, TAG_OPENS, TAG_CLOSES)) {
            artist.substring(from, tag.first).lastOrNull { isSyllable(it) || isLatin(it) }?.let { isBesideHangul = isSyllable(it) }
            from = tag.first
            val next = artist.getOrNull(tag.last + 1) ?: ' '
            if (hasHangul(artist.substring(tag))) {
                tag.forEach { kept[it] = kept[it].replace(' ', IN_A_TAG) }
                val sign = artist.getOrNull(tag.first - 1)?.takeIf { it in SIGNS && isSyllable(next) }
                if (!isSyllable(next)) kept[tag.last] += " "
                // "Loco&(여자)아이들". One list written twice has one in Latin letters there too, "뉴진스&(여자)아이들 (NewJeans&(G)I-DLE)".
                if (sign == null) kept[tag.first] = " ${kept[tag.first]}" else if (!isListedTwice) kept[tag.first - 1] = " $sign "
            } else if (isBesideHangul && next in ENDS) {
                kept[tag.first] = " "
                kept[tag.last] = " "
            }
            // "로꼬(Loco)&화사(Hwasa)".
            if (next in SIGNS) kept[tag.last + 1] = " $next "
        }
        return kept.joinToString("")
    }

    /** Whether a [name] goes on after a tag that starts it, in Latin letters both, "(G)I-DLE". */
    private fun startsWithALatinTag(name: String): Boolean {
        val tag = name.drop(1).takeWhile(::isLatin)
        val after = name.drop(1 + tag.length)
        return name.take(1) in setOf("(", "[") && after.take(1) in setOf(")", "]") && hasLatin(after.drop(1).take(1))
    }

    /** An [artist] with each sign between two scripts as a word, "십센치&MONSTA X". */
    private fun withSignsApart(artist: String): String {
        // One list written twice has a sign between two in Latin letters too, "로꼬&GRAY (Loco&GRAY)".
        if (artist.indices.any { isSignBetween(artist, it, ::isLatinOrDigit, ::isLatinOrDigit) }) return artist
        fun isBetweenScripts(at: Int) =
            isSignBetween(artist, at, ::isSyllable, ::isLatinOrDigit) || isSignBetween(artist, at, ::isLatinOrDigit, ::isSyllable)
        return artist.indices.joinToString("") { if (isBetweenScripts(it)) " ${artist[it]} " else "${artist[it]}" }
    }

    /** Whether what's [at] a place in an [artist] is a sign between a letter that [isBefore] and one that [isAfter]. */
    private fun isSignBetween(artist: String, at: Int, isBefore: (Char) -> Boolean, isAfter: (Char) -> Boolean): Boolean =
        artist[at] in SIGNS && isBefore(artist.getOrNull(at - 1) ?: ' ') && isAfter(artist.getOrNull(at + 1) ?: ' ')

    private fun hasHangul(text: String) = text.any(::isSyllable)

    private fun isSyllable(letter: Char) = letter in '가'..'힣'

    private fun hasLatin(text: String) = text.any(::isLatin)

    private fun isLatinOrDigit(letter: Char) = isLatin(letter) || letter in "0123456789"

    private fun isLatin(letter: Char) = letter in 'a'..'z' || letter in 'A'..'Z'

    /** Where [title] ends before what says which of a song's videos it is, "Official MV (side A)". */
    private fun wordsEnd(title: String): Int {
        fun end(before: Int) = (before downTo 1).firstOrNull { !title[it - 1].isWhitespace() } ?: 0
        return bracketTags(title, TAG_OPENS, TAG_CLOSES).foldRight(end(title.length)) { tag, end -> if (tag.last + 1 == end) end(tag.first) else end }
    }

    /** [title] without the channel's handle that some labels end it with: "ITZY "WANNABE" M/V @ITZY". */
    private fun withoutHandle(title: String): String {
        val said = title.trimEnd()
        val word = said.indexOfLast(Char::isWhitespace) + 1
        return if (said.startsWith("@", word)) said.substring(0, word) else title
    }

    /** [text] to [end] without its last word and the spaces before it, when it's one of [words]. */
    private fun withoutLastWord(text: String, end: Int, words: Set<String>): String? {
        val start = (end downTo 1).firstOrNull { text[it - 1].isWhitespace() } ?: 0
        return if (text.substring(start, end).lowercase() in words) text.substring(0, start).trimEnd() else null
    }

    private val VIDEO_WORDS = setOf("mv", "m/v")
    private val OFFICIAL = setOf("official")
    private val SAYS_VERSION = setOf("ver", "version")

    /** What only joins two artists' names, as "X" doesn't always. */
    private val ONLY_JOINS = setOf("×", "&")
    private val JOINS = ONLY_JOINS + setOf("x", "+", "/", ",", "and", "with", "feat", "feat.", "ft", "ft.", "featuring")

    /** What joins two names with no spaces too, right after a tag or between two scripts. */
    private val SIGNS = setOf('×', '&', '+', '/', ',')

    /** What comes after a name that ends with a tag, as "(G)I-DLE" doesn't. */
    private val ENDS = SIGNS + setOf(' ', '(', '[')

    /** The letters that Latin names write a sound of Korean with, by those it's romanized with. */
    private val WRITTEN_AS =
        listOf("gk" to "gkcq", "n" to "n", "d" to "dt", "t" to "t", "rl" to "rl", "m" to "m", "b" to "bpvf", "p" to "pfb", "s" to "sctz", "jc" to "jzgsct")
    private val STARTS = listOf("i", "aeouwy")
    private const val ALWAYS_SAID = "bcdfgjklmnpqstvz"
    private const val X_IN_HANGUL = "엑스"

    /** A space inside a tag that's read as one word. */
    private const val IN_A_TAG = '\u00A0'

    /** The languages a song is sung in, as Korean labels write them after a video's name: "MV (Chinese ver.)", "MV (JPN Ver.)". */
    private val SUNG_IN = setOf(
        "chinese", "china", "chn", "cn", "mandarin", "english", "eng", "en", "japanese", "japan", "jpn", "jp", "korean", "kor", "kr", "spanish", "thai"
    )
    /** What a song in quotes closes with, and opens with. */
    private val QUOTES = mapOf('\'' to '\'', '"' to '"', '’' to '‘', '”' to '“')

    /**
     * Whether [song], in 「」 or 『』, names one: anything but spaces and the bar that parts a title, "「|」\nQ", whose
     * "|" main named only once a line cut it off from what followed. A letter past U+FFFF is two chars, and neither is a
     * space or a bar, so it names one too: "「𠮷」".
     */
    internal fun namesASong(song: String) = song.any { it != '|' && !it.isWhitespace() }

    /**
     * The artist and the song as main's pattern `(.*?)\s*[「『]([^」』]+)[」』].*` read them on a phone, in time in step
     * with [text]: the first 「 or 『 on the first line, or after only spaces past it, whose song isn't empty and closes
     * with no line after it. The artist is what's before the spaces before it.
     */
    internal fun songAsMainRead(text: String): Pair<String, String>? {
        // Where the last line starts: the song closes on it, as nothing that follows it is on another line.
        val lastLine = text.indexOfLast(::isLineBreak) + 1
        val closes = NextFound(text) { text.indexOfAny(SONG_CLOSES, it) }
        var pastLine = false
        for (at in text.indices) {
            val char = text[at]
            if (char in SONG_OPENS) {
                // From the open, which isn't a close.
                val close = closes.from(at)
                if (close == text.length) return null
                if (close > at + 1 && close >= lastLine) return text.substring(0, spacesStart(text, at)) to text.substring(at + 1, close)
            }
            pastLine = pastLine || isLineBreak(char)
            if (pastLine && !isPatternSpace(char)) return null
        }
        return null
    }

    /**
     * [title], with no blank song, to the end of the line its song in 「」 or 『』 closes on: the lines after it say
     * nothing of the song, so a Spotify page's title on that line is read as one, as main read it with no line after.
     */
    private fun songLine(title: String): String {
        val song = bracketedSongRegex.matchEntire(title)?.groups?.get(2) ?: return title
        // A song that names none isn't read across lines, see [bracketedSong], so the title is read whole.
        if (!namesASong(song.value)) return title
        val end = (song.range.last + 2 until title.length).firstOrNull { isLineBreak(title[it]) } ?: return title
        return title.substring(0, end)
    }

    /**
     * [title] without the 「」 or 『』 that [bracketedSongRegex] reads its song in while that has only spaces, "A「 」『Song』"
     * being "A『Song』": main named a song with no name. That's the first that opens on the first line, or after only
     * spaces, with something in it before it closes. A title is read as if it had none.
     */
    private fun withoutBlankSong(title: String): String {
        var kept: StringBuilder? = null
        var from = 0
        var at = 0
        // Past the first line, a song's bracket opens only after spaces.
        var pastLine = false
        while (at < title.length) {
            val char = title[at]
            // From the open, which isn't a close.
            val close = if (char in SONG_OPENS) title.indexOfAny(SONG_CLOSES, at) else at
            if (close > at + 1) {
                if (!title.substring(at + 1, close).isBlank()) break
                kept = (kept ?: StringBuilder()).append(title, from, at)
                from = close + 1
                at = from
                continue
            }
            pastLine = pastLine || isLineBreak(char)
            if (close == -1 || pastLine && !isPatternSpace(char)) break
            at = close + 1
        }
        return kept?.append(title, from, title.length)?.toString() ?: title
    }

    private const val SONG_OPENS = "「『"
    private val SONG_CLOSES = charArrayOf('」', '』')

    /** Video titles often carry release noise such as "(Official Video)" or "[Lyrics]". */
    private const val MUSIC_TAG_WORDS = """\b(?:official|oficial|officiel|offiziell\w*|ufficiale|oficjalny|resmi|videoclip|videoclipe|clipe|audio|lyrics?|letra|visuali[sz]er|mv|m/v)\b|клип|официальн|رسمي|كليب|公式|官方|歌詞|歌词|가사|뮤직비디오"""
    private val musicTagWords = phoneRegex("""(?:$MUSIC_TAG_WORDS)""", RegexOption.IGNORE_CASE)
    private val videoNoiseWords = phoneRegex("""$MUSIC_TAG_WORDS|\b(?:video|subtitulado|sub\.?\s*esp\w*|sub\.?\s+español|hd|hq|4k)\b""", RegexOption.IGNORE_CASE)

    /** Reuse the supported caption words without treating arbitrary words beside them as captions. */
    internal fun videoCaptionWord(word: String): Boolean =
        musicTagWords.containsMatchIn(word) || trailingVideoNoiseRegex.containsMatchIn("x $word")

    /** A dash between spaces, of each kind, as the artist's dash in a video's title. */
    private val SPACED_DASHES = TitleDelimiters.DASHES.map { " $it " }

    /** The words of an edition: "2009 Stereo Mix", "Original Mono Single Version", "En Vivo Remasterizado". */
    private val EDITION_NOTES = setOf(
        "mono", "stereo", "mix", "mixes", "mixdown", "version", "ver", "original", "album", "single", "edit", "master", "mastered",
        "recording", "take", "promo", "lp", "ep", "digital", "audio", "sound", "true", "full", "in", "high", "quality", "hq", "hd",
        "uk", "us", "short", "extended", "early", "alternate", "enhanced", "inch", "rpm", "live", "en", "ao", "vivo",
        "directo", "concert", "concierto", "acoustic", "acustico", "acustica", "acoustique", "unplugged", "instrumental", "demo"
    )

    /** The brackets of a tag, "(Official Video [4K])", which [bracketTags] reads. Its words are looked for in it after. */
    private val TAG_OPENS = TitleDelimiters.tagOpens
    private val TAG_CLOSES = TitleDelimiters.tagCloses

    /** The same said without brackets at the end, "Song Official Music Video", maybe after a "|" or a dash. */
    private val trailingVideoNoiseRegex = phoneRegex(
        """(?<!\s)\s*(?:[|\-–]\s*)?\b(?:official\s+(?:music\s+|lyric\s+)?(?:video|audio|visuali[sz]er)|lyric\s+video|music\s+video|animated\s+video|video\s*oficial|video\s*clip(?:\s+oficial)?|audio\s+oficial)\s*$""",
        RegexOption.IGNORE_CASE
    )

    /** What a title may end on after its song: "- Lyrics |HD|", a bare "Lyrics", "HD" or "4K". */
    private val trailingQualityRegex = phoneRegex(
        """(?<!\s)(?:(?:\s*[|\-–]\s*|\s+)lyrics?\s*(?:\|?\s*(?:hd|4k)\s*\|?)?|\s+(?:full\s+)?(?:hd|hq|4k))\s*$""",
        RegexOption.IGNORE_CASE
    )

    /** A subtitles tag and what follows it, "Song // Sub Español + Lyrics // Video Oficial". */
    private val subtitlesTagRegex = phoneRegex("""(?<!\s)\s*+(?://|\|\|?)\s*+sub\.?\s*+(?:esp|español).*$""", RegexOption.IGNORE_CASE)

    /** A track number before "Artist - Song" on an album upload, "07 - Song - Artist" but not "2814 - Song". */
    private val trackNumberRegex = phoneRegex("""^\d{1,2}\s*-\s+(?=.*\s-\s)""")

    /** A zero-padded track number glued to the song, "06 Una señal". */
    private val paddedTrackRegex = phoneRegex("""^0\d\s+""")

    /**
     * What a title may end on after its song, as [trailingQualityRegex] finds it: see [withoutTrailingNoise]. It and
     * [trailingVideoNoise] are looked for from as many letters before the end as they read, not counting spaces:
     * "|Lyrics|HD|" and "|OfficialMusicVisualizer", and a line break after.
     */
    private fun trailingQuality(text: CharSequence) =
        if (endsOnOneOf(text, "scdqk|")) findNear(trailingQualityRegex, text, beforeLetters(text, lineEnd(text), QUALITY_LETTERS)) else null

    /** A video's noise a title may end on, "Official Video", as [trailingVideoNoiseRegex] finds it. */
    private fun trailingVideoNoise(text: CharSequence) =
        if (endsOnOneOf(text, "orpl")) findNear(trailingVideoNoiseRegex, text, beforeLetters(text, lineEnd(text), VIDEO_NOISE_LETTERS)) else null

    /** Only a possible final letter enters the full suffix pattern, before spaces and a final line break. */
    internal fun endsOnOneOf(text: CharSequence, letters: String): Boolean =
        text.getOrNull(spacesStart(text, lineEnd(text)) - 1)?.let { last -> letters.any { readsAs(last, it) } } == true
    private const val QUALITY_LETTERS = 12
    private const val VIDEO_NOISE_LETTERS = 25

    /** How many letters, not counting spaces, [subtitlesTagRegex] reads before the rest of the line: "|| sub. español". */
    private const val SUBTITLES_LETTERS = 16

    /**
     * Spotify tracks describe themselves as "Artist · Album · Song · Year" and albums as
     * "Artist · album · Year · N songs", with a title like "Name - Album by Artist | Spotify".
     * Artist and playlist descriptions are free text, so only their title is used.
     */
    fun spotify(html: String, type: ItemType): MusicMetadata? = spotify(html, type, openGraphTags(html))

    /** [video] is false for confirmed audio and null when the page doesn't say. */
    internal class SpotifyTrack(val song: MusicMetadata, val video: Boolean?)

    /** ListenBrainz can list the music video before the song. Both use Spotify track links. */
    fun spotifyTrack(html: String, id: String, url: String): SpotifyTrack? {
        val tags = openGraphTags(html)
        val song = spotify(html, ItemType.TRACK, tags) ?: return null
        // The kind precedes the year. A record or artist called Music Video says nothing about the kind.
        val description = tags["og:description"].orEmpty().split(" · ")
        val kind = description.getOrNull(description.lastIndex - 1)
        val video = when (kind) {
            "Music video" -> true
            "Song" -> false
            else -> when (spotifyEntities(html)?.optJSONObject("spotify:track:$id")?.optString("mediaType")) {
                "VIDEO" -> true
                "AUDIO" -> false
                else -> null
            }
        }
        return SpotifyTrack(song.copy(url = url), video)
    }

    private fun spotify(html: String, type: ItemType, tags: Map<String, String>): MusicMetadata? {
        val rawTitle = tags["og:title"]?.removeSuffix(" | Spotify")?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val description = tags["og:description"].orEmpty().split(" · ")
        val artist = when (type) {
            ItemType.TRACK, ItemType.ALBUM -> description.first().trim()
            ItemType.ARTIST, ItemType.PLAYLIST -> ""
        }
        val byArtist = " by $artist"
        val title = if (type == ItemType.ALBUM && rawTitle.endsWith(byArtist) && " - " in rawTitle) {
            // "Listen to Discovery - Album by Daft Punk", as Spotify's album pages put it now.
            rawTitle.removeSuffix(byArtist).substringBeforeLast(" - ").removePrefix(SPOTIFY_LISTEN_TO)
        } else {
            rawTitle
        }
        val count = songCountRegex.find(html)?.groupValues?.get(1)?.toIntOrNull()
        // A song's page says how long it is, in seconds, which tells its versions apart.
        val length = songLengthRegex.find(html)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { type == ItemType.TRACK }?.times(1000)
        // An album's page says its kind of release second: "Kendrick Lamar · Album · 2017 · 14 songs".
        val release = releaseType(description.getOrNull(1)).takeIf { type == ItemType.ALBUM }
        // A song with no album says "Artist · Song · Year". A music video can put its own name in the album's place.
        val album = if (type == ItemType.TRACK && description.getOrNull(2) == "Song") description[1].trim().ifEmpty { null } else null
        return MusicMetadata(title, artist, type, tags.image(), trackCount = count, lengthMs = length, album = album, releaseType = release)
    }

    /** A kind of release as Deezer names them, from how a service says it, or none for what isn't one. */
    private fun releaseType(said: String?): String? = releaseTypes[said?.trim()?.lowercase()]

    private val releaseTypes = mapOf("album" to "album", "single" to "single", "ep" to "ep", "compile" to "compile", "compilation" to "compile")

    private const val SPOTIFY_LISTEN_TO = "Listen to "

    private val songCountRegex = phoneRegex("""<meta name="music:song_count" content="(\d+)${'"'}""")
    private val songLengthRegex = phoneRegex("""<meta name="music:duration" content="(\d+)${'"'}""")

    private val spotifyStateRegex = phoneRegex("""<script id="initialState" type="text/plain">([^<]*)</script>""")

    /** What a Spotify page is about, by its "spotify:kind:ID", in the page's own data, which is base64-encoded JSON. */
    private fun spotifyEntities(html: String): JSONObject? {
        val encoded = spotifyStateRegex.find(html)?.groupValues?.get(1) ?: return null
        val state = runCatching { JSONObject(String(Base64.getDecoder().decode(encoded.trim()))) }.getOrNull() ?: return null
        return state.optJSONObject("entities")?.optJSONObject("items")
    }

    /**
     * How many songs a Spotify album's page says it has: its music:song_count, or else the album's total in its own
     * data, which stays when the page lists only some of them, unlike the embed page's list, which can be cut. Only to
     * check that list while the link is read, so it isn't kept.
     */
    fun spotifyAlbumSongs(html: String): Int? {
        songCountRegex.find(html)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        val items = spotifyEntities(html) ?: return null
        return items.keys().asSequence().filter { it.startsWith("spotify:album:") }
            .firstNotNullOfOrNull { key -> items.optJSONObject(key)?.optJSONObject("tracksV2")?.optInt("totalCount")?.takeIf { it > 0 } }
    }

    /**
     * Spotify's playlist page lists its first songs with their album covers, by song link, in its
     * own data, which is base64-encoded JSON.
     */
    fun spotifyCovers(html: String): Map<String, String> {
        // A page without its data lists no covers, the same way as one whose data lists none.
        val items = spotifyEntities(html) ?: JSONObject()
        return items.keys().asSequence().mapNotNull { items.optJSONObject(it)?.optJSONObject("content")?.optJSONArray("items") }
            .flatMap { list -> list.objects().mapNotNull { it.optJSONObject("itemV2")?.optJSONObject("data") } }
            .mapNotNull { song ->
                val url = spotifyTrackUrl(song.optString("uri")) ?: return@mapNotNull null
                val sources = song.optJSONObject("albumOfTrack")?.optJSONObject("coverArt")?.optJSONArray("sources") ?: return@mapNotNull null
                // The 300px one: sharp in a list without downloading the 640px one.
                val cover = sources.objects()
                    .minByOrNull { kotlin.math.abs(it.optInt("width") - 300) }?.let { it.textAt("url").ifBlank { null } }
                cover?.let { url to it }
            }.toMap()
    }

    /** "spotify:track:ID" as the song's link. */
    private fun spotifyTrackUrl(uri: String): String? =
        uri.removePrefix("spotify:track:").takeIf { it != uri && it.isNotBlank() }?.let { "https://open.spotify.com/track/$it" }

    /** YouTube oEmbed: "Artist - Song (Official Video)" by "ArtistVEVO", or "Song" by "Artist - Topic". */
    fun youtube(json: JSONObject): MusicMetadata? {
        // hqdefault is letterboxed to 4:3; mqdefault is the bare 16:9 frame, whose center is the cover on art tracks.
        val artwork = json.textAt("thumbnail_url").replace("/hqdefault.", "/mqdefault.").ifBlank { null }
        return linkedVideo(json.textAt("title"), json.textAt("author_name"))?.copy(artworkUrl = artwork)
    }

    /**
     * Video [id] in YouTube Music's answer for it: a song, or a label's official video, is named as
     * its artist's channel names it, "プラスティック・ラブ - Plastic Love" by Mariya Takeuchi, with a
     * song's length; anyone else's upload is read from its title, as a YouTube link's is.
     */
    fun youtubeMusicVideo(json: JSONObject, id: String): MusicMetadata? {
        val video = findObject(json) { it.optJSONObject("playlistPanelVideoRenderer")?.takeIf { video -> video.optString("videoId") == id } } ?: return null
        fun text(key: String) = video.optJSONObject(key).runsText()
        val title = text("title").ifBlank { return null }
        val channel = text("longBylineText").substringBefore(" • ").trim()
        val type = musicVideoTypeIn(video)
        val thumbnails = video.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val artwork = thumbnails?.optJSONObject(thumbnails.length() - 1)?.let { it.textAt("url").ifBlank { null } }
        val song = type == "ATV"
        val named = (if (song || type == "OMV") linkedVideo(title, "$channel - Topic") else linkedVideo(title, channel)) ?: return null
        val lengthMs = text("lengthText").takeIf { song }?.let(::clockMs)
        return named.copy(artworkUrl = artwork, lengthMs = lengthMs)
    }

    /** How long "3:45" or "1:02:03" is, as a clock shows a song's length; null for anything else. */
    fun clockMs(text: String): Long? = text.split(":").takeIf { it.size in 2..3 }?.map { it.toLongOrNull() ?: return null }
        ?.fold(0L) { total, part -> total * 60 + part }?.times(1000)

    /**
     * An album's or an artist's page on YouTube Music, by its header: an album's title, its artist
     * and cover, and its songs below; an artist's name.
     */
    fun youtubeMusicPage(json: JSONObject, type: ItemType): MusicMetadata? {
        val header = findObject(json) { it.optJSONObject("musicResponsiveHeaderRenderer") ?: it.optJSONObject("musicDetailHeaderRenderer") }
            ?: findObject(json) { it.optJSONObject("musicImmersiveHeaderRenderer") ?: it.optJSONObject("musicVisualHeaderRenderer") }
            ?: return null
        val title = header.optJSONObject("title").runsText().trim().ifEmpty { return null }
        if (type == ItemType.ARTIST) return MusicMetadata(title, "", ItemType.ARTIST)
        val artist = header.optJSONObject("straplineTextOne").runsText().trim()
        val thumbnails = findObject(header) { it.optJSONArray("thumbnails")?.let { list -> list.optJSONObject(list.length() - 1) } }
        val songs = mutableListOf<MusicMetadata>()
        fun collect(value: Any?) {
            when (value) {
                is JSONObject -> value.optJSONObject("musicResponsiveListItemRenderer")?.let { row ->
                    fun column(at: Int) = row.optJSONArray("flexColumns")?.optJSONObject(at)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text").runsText().trim()
                    // A song of a collection has its own artist beside its name, where one of the album's artist can say nothing.
                    val name = column(0)
                    if (name.isNotEmpty()) songs += MusicMetadata(name, column(1).ifEmpty { artist })
                } ?: value.keys().forEach { collect(value.opt(it)) }
                is JSONArray -> (0 until value.length()).forEach { collect(value.opt(it)) }
            }
        }
        collect(json)
        return MusicMetadata(title, artist, ItemType.ALBUM, thumbnails?.let { it.textAt("url").ifBlank { null } }, songs)
    }

    /** The first object anywhere in [value] that [pick] picks. */
    private fun findObject(value: Any?, pick: (JSONObject) -> JSONObject?): JSONObject? = when (value) {
        is JSONObject -> pick(value) ?: value.keys().asSequence().firstNotNullOfOrNull { findObject(value.opt(it), pick) }
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { findObject(value.opt(it), pick) }
        else -> null
    }

    /**
     * A video that says it's music, read as its song: "Artist - Song", "Artist「Song」", a tag like
     * "(Official Video)", or a "- Topic" or VEVO channel. Any other video, e.g. "A New Approach To
     * An Ancient Linux Terminal Problem" by "Brodie Robertson", is no song. Not [byDash], "Artist - Song"
     * alone doesn't say it.
     */
    fun musicVideo(said: String, channel: String, byDash: Boolean = true): MusicMetadata? {
        val title = withoutBlankSong(said)
        val line = songLine(title)
        spotifyPageSplitAtItsDash(line, channel)?.let { return it }
        spotifyPage(line)?.let { return it }
        val song = youtubeVideo(title, channel) ?: return null
        val says = channel.endsWith(TOPIC) || channel.endsWith("VEVO") || musicVideoSign.containsMatchIn(title) ||
            bracketedSong(title) != null || (byDash && artistSeparator(title) > 0) ||
            bracketTags(title, TAG_OPENS, TAG_CLOSES).any { musicTagWords.containsMatchIn(title.substring(it)) } || trailingVideoNoiseRegex.containsMatchIn(title)
        return song.takeIf { says }
    }

    /**
     * How Spotify titles a song's page in each language it has, with a music video and without, "%s"
     * being the artist: "Song - Song, Lyrics, and Music Video by Artist | Spotify". A browser playing
     * the page names what it plays by that title.
     */
    internal val spotifyPageWordings = listOf(
        "Song, Lyrics, and Music Video by %s", "song and lyrics by %s",
        "Song, Lyrics und Musikvideo von %s", "Musik und Lyrics von %s",
        "canción, letra y vídeo musical de %s", "letra y música de %s",
        "Canción, letra y video musical de %s", "música y letra de %s",
        "Titre, paroles et vidéo de %s", "titre et paroles par %s",
        "Lagu, Lirik, dan Video Musik oleh %s", "lagu dan lirik oleh %s",
        "brano, testo e video musicale di %s", "musica e testo di %s",
        "%sの曲、歌詞、ミュージックビデオ", "曲・歌詞：%s",
        "%s의 곡, 가사 및 뮤직비디오", "%s의 곡 및 가사",
        "música, letra e videoclipe de %s", "música e letra de %s",
        "Şarkı, Şarkı Sözleri ve Müzik Videosu: %s", "müzik ve şarkı sözleri: %s",
        "Bài hát, lời bài hát và video nhạc của %s", "nhạc và lời của %s",
        "เพลง เนื้อเพลง และมิวสิกวิดีโอจาก %s", "เพลงและเนื้อเพลงจาก %s",
        "أغنية وكلمات وفيديو موسيقي من إبداعات %s", "موسيقى وكلمات %s"
    ).map(::SpotifyWording)

    /**
     * One of [spotifyPageWordings], read in code as the pattern `^(.+)(?: [-–‑] |: )Before(.+)After \| Spotify$` read
     * it, ignoring case: a line, the song, a dash or a colon, then the wording with the artist in it. The pattern tried
     * each place for the song's end, and took time squared on a long title.
     */
    internal class SpotifyWording(val wording: String) {
        /** Where the wording starts: a look ahead, so one look along a line finds each place, also where two overlap. */
        private val before = phoneRegex("(?=${Regex.escape(wording.substringBefore("%s"))})", RegexOption.IGNORE_CASE)
        private val beforeLength = wording.substringBefore("%s").length
        private val after = phoneRegex(Regex.escape(wording.substringAfter("%s") + " | Spotify") + """\z""", RegexOption.IGNORE_CASE)
        private val afterLength = wording.substringAfter("%s").length + " | Spotify".length

        /** The song and the artist of a whole page's title. The song is all before the last dash or colon the wording follows, as a song's name may have one too. */
        fun songAndArtist(title: String): Pair<String, String>? {
            val line = line(title) ?: return null
            val artistEnd = line.length - afterLength
            if (beforeLength >= artistEnd) return null
            // One look finds the wording starts. Only those places can have the separator before them.
            val starts = BitSet()
            val look = before.toPattern().matcher(line)
            while (look.find()) starts.set(look.start())
            var start = starts.previousSetBit(artistEnd - beforeLength - 1)
            while (start >= 3) {
                val songEnd = when {
                    line[start - 2] == ':' && line[start - 1] == ' ' -> start - 2
                    start >= 4 && line[start - 3] == ' ' && line[start - 2] in "-–‑" && line[start - 1] == ' ' -> start - 3
                    else -> 0
                }
                if (songEnd > 0) return line.substring(0, songEnd) to line.substring(start + beforeLength, artistEnd)
                // Descending starts retain the last separator's priority, including when the wording starts empty.
                start = starts.previousSetBit(start - 1)
            }
            return null
        }

        /** The artist of a title that is only the wording, as a page's title is once a player has cut it at its dash. */
        fun artist(title: String): String? {
            val line = line(title) ?: return null
            val artistEnd = line.length - afterLength
            return if (beforeLength < artistEnd && before.matchesAt(line, 0)) line.substring(beforeLength, artistEnd) else null
        }

        /** [title] when it's one line, matched whole, that ends with what the wording says after the artist. */
        private fun line(title: String): String? =
            title.takeIf { it.none(::isLineBreak) && after.find(it, maxOf(0, it.length - afterLength)) != null }
    }

    private val spotifyPageSeparators = listOf(" - ", " – ", " ‑ ")
    private val anySpace = phoneRegex("""\p{Zs}""")

    /** The song a Spotify page's title names, by no artist when it's worded in a way not known, rather than a wrong one. */
    private fun spotifyPage(said: String): MusicMetadata? {
        // Some languages' titles keep the dash and the bar off the line's end with a no-break space.
        val title = said.replace(anySpace, " ").trim()
        val page = title.removeSuffix(" | Spotify").takeIf { it != title } ?: return null
        val (song, artist) = spotifyPageWordings.firstNotNullOfOrNull { it.songAndArtist(title) } ?: (beforeDescription(page) to "")
        // Arabic quotes the song.
        return MusicMetadata(song.trim().removeSurrounding("\"").trim(), artist.trim())
    }

    /**
     * A page's title a player cut at its dash, so that the song is the artist and the title is only how
     * Spotify describes the page, "música, letra e videoclipe de Artist | Spotify" by "Song". The song is
     * what the player calls the artist, and the real artist is in the description.
     */
    private fun spotifyPageSplitAtItsDash(said: String, song: String): MusicMetadata? {
        val title = said.replace(anySpace, " ").trim()
        // A whole title, song and all, is read as itself: "Song - Artistの曲、歌詞、ミュージックビデオ" is no description alone.
        if (spotifyPageWordings.any { it.songAndArtist(title) != null }) return null
        val artist = spotifyPageWordings.firstNotNullOfOrNull { it.artist(title) } ?: return null
        return MusicMetadata(song.trim(), artist.trim()).takeIf { it.title.isNotBlank() && it.artist.isNotBlank() }
    }

    /** A page's song, before what it says it is: after the last dash, or else a colon. */
    private fun beforeDescription(page: String): String {
        val at = spotifyPageSeparators.maxOf { page.lastIndexOf(it) }.takeIf { it > 0 } ?: page.indexOf(": ")
        return if (at > 0) page.substring(0, at) else page
    }

    private val musicVideoSign = phoneRegex("""\b(official|lyrics?|visuali[sz]er|mv|m/v|audio|music\s+video|remaster(ed)?|remix|feat\.|ft\.)(\b|\s|$)""", RegexOption.IGNORE_CASE)

    /**
     * The song a player names. One that names no artist, as Android's "<unknown>" for a file with none,
     * or many, as a compilation's "Various Artists", may name it in the title, "Artist - Song", as a video does.
     * A title alone still identifies what is playing, even if it cannot say who made it.
     */
    fun playerSong(said: String, artist: String): MusicMetadata? = playerSong(said, artist, session = false)

    /** A media session also uses the title for station captions and recording notes. */
    fun sessionSong(said: String, artist: String): MusicMetadata? = playerSong(said, artist, session = true)

    private fun playerSong(said: String, artist: String, session: Boolean): MusicMetadata? {
        val title = withoutBlankSong(said)
        val known = spotifyPageSplitAtItsDash(songLine(title), artist) ?: songInArtist(title, artist)
        val named = known ?: if (noArtist(artist)) {
            val fileName = withoutAudioExtension(title)
            youtubeVideo(fileName, "", sessionCaption = session && fileName == title)
        } else MusicMetadata(title, artist)
        return named
            ?.let { it.copy(title = withoutPlayerSeparators(it.title), artist = if (noArtist(it.artist)) "" else it.artist) }
            ?.takeIf { it.title.isNotBlank() && !namesAFile(it) }
    }

    fun noArtist(artist: String) = artist.isBlank() || noOneArtist.matches(artist.trim())

    /**
     * A player that names a song with a note alone, "♪", and puts it all in the artist, "Song (From "Film") - Singer & Singer"
     * (Reports 128 and 135): a title of marks alone, with no letter or digit, names no song, so the song is before the
     * artist's dash. A blank title is no song at all, nor is a dash in a channel's name, "Singer - Topic", or a station's
     * caption, "Fake FM - Hits 24/7": they name who plays it. Nor is one before what [Songless.isCaption] reads as a
     * recording's note, "Song - Live 2024", which names no singer: that song's name is lost. An artist named Topic,
     * "Song - Topic", reads as the channel too: nothing in the two names tells them apart.
     */
    private fun songInArtist(title: String, artist: String): MusicMetadata? {
        if (title.isBlank() || title.codePoints().anyMatch(Character::isLetterOrDigit)) return null
        return creditedSong(artist)
    }

    internal fun creditedSong(artist: String): MusicMetadata? {
        // Trimmed, a spaced dash has a name on each side of it.
        val named = artist.trim()
        val dash = artistSeparator(named).takeIf { it != -1 } ?: return null
        val song = named.substring(0, dash).trim()
        val singers = named.substring(dash + SEPARATOR_WIDTH).trim()
        return MusicMetadata(song, singers).takeUnless { named.endsWith(TOPIC) || Songless.isCaption(song, singers) }
    }

    /** A radio app can leave the separator of its next empty field on the title, "Song - ". */
    private fun withoutPlayerSeparators(title: String): String {
        var kept = Kept(title, title.length, "")
        while (true) {
            val dash = danglingDash(kept, TitleDelimiters.DASHES) ?: return kept.toString()
            kept = kept.without(dash)
        }
    }

    private val audioExtension = phoneRegex("""\.(?:mp3|m4a|aac|flac|ogg|opus|wav|wma|aiff|ape)$""", RegexOption.IGNORE_CASE)

    internal fun withoutAudioExtension(title: String): String = title.replace(audioExtension, "")

    /** Keep title words when reading a file's name. Recording captions are classified separately. */
    internal fun comparisonTitle(title: String): String = withoutAudioExtension(withoutSubtitlesTag(title))

    /** Read the track prefix after captions, so a song named "01 (Audio)" keeps its numeric title. */
    internal fun withoutFileNumber(title: String): String {
        var at = 0
        var digits = 0
        while (at < title.length && Character.isDigit(title.codePointAt(at))) {
            digits++
            at += Character.charCount(title.codePointAt(at))
        }
        if (digits !in 1..MAX_FILE_TRACK_DIGITS) return title
        val punctuation = title.getOrNull(at) in listOf('.', ')', '-')
        val padded = digits > 1 && Character.digit(title.codePointAt(0), 10) == 0
        val after = if (punctuation) at + 1 else at
        if ((!punctuation && !padded) || title.getOrNull(after)?.let(::isPatternSpace) != true) return title
        var start = spacesEnd(title, after)
        if (padded && title.getOrNull(start) == '-' && title.getOrNull(start + 1)?.let(::isPatternSpace) == true) start = spacesEnd(title, start + 1)
        return title.substring(start)
    }

    private const val MAX_FILE_TRACK_DIGITS = 3

    /** A browser playing a bare file names it by its address, under its site, e.g. "example.com/song.mp3" by "example.com". */
    private fun namesAFile(song: MusicMetadata) = '.' in song.artist && song.title.startsWith("${song.artist}/")

    /** No artist, or a compilation's many, as music stores and taggers name them in the app's languages. */
    private val noOneArtist = phoneRegex(
        """<unknown>|unknown(?: artist)?|various(?: artists?)?|v\.?\s?a\.?|v/a|varios(?: artistas)?|vários artistas|verschiedene(?: interpreten| künstler)?|""" +
            """artistes (?:divers|variés)|artisti vari|diverse artiesten|różni wykonawcy|çeşitli sanatçılar|разные исполнители|""" +
            """विभिन्न कलाकार|berbagai artis|ヴァリアス・アーティスト|여러 아티스트|群星|羣星""",
        RegexOption.IGNORE_CASE
    )

    /**
     * [text] without the tags that say what the video is, and the spaces before each: "Song (Official Video)" is "Song".
     * A tag that holds tags is read whole, as main read the title with no tag in another: "Song (Live at Wembley [HD])"
     * says it's a video, so it goes. Where a bracket doesn't close in order, tags are read as [bracketTags] reads them,
     * as main did. Tags are read in [opens] and [closes], the ASCII brackets unless given.
     */
    private fun withoutVideoNoise(text: String, opens: String = TAG_OPENS, closes: String = TAG_CLOSES): String {
        val kept = StringBuilder()
        var from = 0
        for (tag in bracketTags(text, opens, closes)) {
            kept.append(text, from, tag.first)
            if (videoNoiseWords.containsMatchIn(text.substring(tag))) dropEndSpaces(kept) else kept.append(text, tag.first, tag.last + 1)
            from = tag.last + 1
        }
        return kept.append(text, from, text.length).toString()
    }

    /** [text] without the spaces it ends with, as a pattern's `\s` reads them. */
    private fun dropEndSpaces(text: StringBuilder) {
        text.setLength(spacesStart(text, text.length))
    }

    /**
     * [title] without a subtitles tag and what follows it, as [subtitlesTagRegex] finds it. Only the last line may follow
     * it, so it's looked for from a few letters before that line.
     */
    internal fun withoutSubtitlesTag(title: String): String {
        var from = lineEnd(title)
        while (from > 0 && !isLineBreak(title[from - 1])) from--
        val found = subtitlesTagRegex.find(title, beforeLetters(title, from, SUBTITLES_LETTERS)) ?: return title
        return title.removeRange(found.range)
    }

    /**
     * Where [text] is [letters] letters before [end], not counting spaces: a pattern that reads no more of them from where
     * it starts starts after there. Never inside a letter past U+FFFF, whose second half a pattern would read alone.
     */
    internal fun beforeLetters(text: CharSequence, end: Int, letters: Int): Int {
        var at = end
        var counted = 0
        while (at > 0 && counted < letters) {
            if (!isPatternSpace(text[at - 1])) counted++
            at--
        }
        // Before [end], with a letter at least, so a letter is there.
        return if (at > 0 && Character.isSurrogatePair(text[at - 1], text[at])) at - 1 else at
    }

    /**
     * [text] without what it ends on after the song, [trailingQuality], [trailingVideoNoise] and [danglingDash] in this
     * order, again until it ends on none: "Song Official Video HD" is "Song". Each pass reads near the end only, so a long title is read in time in step with it.
     */
    internal fun withoutTrailingNoise(text: String): String {
        var kept = Kept(text, text.length, "")
        while (true) {
            val before = kept
            kept = trailingQuality(kept)?.let(kept::without) ?: kept
            kept = trailingVideoNoise(kept)?.let(kept::without) ?: kept
            kept = danglingDash(kept)?.let(kept::without) ?: kept
            kept = kept.trimmed()
            // Each cut starts before the end and runs to the line break that may follow it, which it keeps, as trimming
            // does once all else after the end is gone: a pass that keeps the end has cut nothing.
            if (kept.end == before.end) return kept.toString()
        }
    }

    /**
     * Where a dash [text] ends on starts, with the spaces before it, "Song -", as `(?<!\s)\s++[-–]\s*+$` finds it: a
     * space, the dash, and only spaces after it to the end, or to a line break that ends the text.
     */
    private fun danglingDash(text: CharSequence, dashes: String = DASHES): IntRange? {
        val dash = spacesStart(text, lineEnd(text)) - 1
        if (text.getOrNull(dash)?.let { it in dashes } != true) return null
        val start = spacesStart(text, dash)
        return if (start < dash) start until spacesEnd(text, dash + 1) else null
    }

    private val DASHES = TitleDelimiters.tagDashes

    /** The song of a video a link is to, whose recording is the video's: "Song (8D AUDIO)" is no "Song". */
    private fun linkedVideo(title: String, channel: String): MusicMetadata? {
        val kept = StringBuilder()
        var from = 0
        for (tag in bracketTags(title, TAG_OPENS, TAG_CLOSES)) {
            val take = takeBesideNoise(title.substring(tag)) ?: continue
            kept.append(title, from, tag.first).append(take)
            from = tag.last + 1
        }
        return youtubeVideo(kept.append(title, from, title.length).toString(), channel)
    }

    /**
     * What a [tag] that says what the video is says of the recording too, "(8D)" for "(8D AUDIO)" and "(Live)" for "(Official Live
     * Video)".
     */
    private fun takeBesideNoise(tag: String): String? {
        if (!videoNoiseWords.containsMatchIn(tag)) return null
        val words = tag.replace(videoNoiseWords, " ").split(' ', ',', ';', ':', '|', '/', '(', ')', '[', ']').filter(String::isNotEmpty)
            .dropWhile { SongNames.normalize(it).isEmpty() }.dropLastWhile { SongNames.normalize(it) in BESIDE_NOISE }
        val take = words.joinToString(" ", "(", ")")
        return take.takeIf(::saysAnotherSound)
    }

    /** Whether a [tag] says the recording isn't the song's own: a dance's practice and a short cut have its sound. */
    private fun saysAnotherSound(tag: String): Boolean =
        Takes.sounds(tag).isNotEmpty() || Takes.takesInTags(tag).any { it != Takes.Take.SHORT && it != Takes.Take.PRACTICE }

    /** What only goes with the noise, a sign of no letters too: "(Karaoke with Lyrics)", "(Live Music Video)", "(Live - HD)". */
    private val BESIDE_NOISE = setOf("", "with", "con", "music")

    /** A song from a video's title and channel, which often put "Artist - Song" in the title. */
    fun youtubeVideo(title: String, channel: String): MusicMetadata? = youtubeVideo(title, channel, sessionCaption = false)

    private fun youtubeVideo(title: String, channel: String, sessionCaption: Boolean): MusicMetadata? {
        // Removing one suffix can expose another: "Song Official Video HD" or "Song HD (Lyrics)".
        // A blank song goes wherever the title is cut down to one: as it's read, then once trimmed and cut of its
        // noise, which can leave a song's brackets blank, "Band - Song 『[HD] 』".
        var rawTitle = withoutBlankSong(withoutTrailingNoise(withoutVideoNoise(withoutSubtitlesTag(withoutBlankSong(title))).trim())).trim()
        rawTitle = rawTitle.replace(trackNumberRegex, "").ifEmpty { return null }
        return videoName(rawTitle, channel, sessionCaption)
    }

    /** Split an artist credit without first discarding the title's bracketed words. */
    internal fun videoName(rawTitle: String, channel: String, sessionCaption: Boolean = false): MusicMetadata {
        val author = channel.removeSuffix(TOPIC).removeSuffix("VEVO").trim()
        // Japanese videos name the song in brackets after the artist, whatever follows them:
        // "YOASOBI「アイドル」 Official Music Video".
        bracketedSong(rawTitle)?.let { (artist, song) -> return MusicMetadata(song.trim(), artist.trim().ifEmpty { author }) }
        quotedSong(rawTitle)?.let { (artist, song) -> return MusicMetadata(song, artist.ifEmpty { author }) }
        // Topic channels title songs by name alone, so a dash there is part of it, e.g. "Song - Remastered 2011";
        // anywhere, a dash before only such a tag is. Any dash between spaces may set the tag apart, so "Artist – Song –
        // Remastered 2011" and "Artist — Song — Remastered 2011" still have their artist's dash. The tag is read past what
        // a full-width bracket says of the video, as past "[4K]", which is cut before: "Song - Remastered 2011 【4K】".
        val read = withoutVideoNoise(rawTitle, TitleDelimiters.versionOpens, TitleDelimiters.versionCloses)
        val untagged = SongNames.withoutVideoTags(read)
        val dash = artistSeparatorRange(rawTitle)
        val tagOnly = dash?.let { isAnEdition(rawTitle, it, author) } ?: (untagged != read && SPACED_DASHES.none { it in untagged })
        val separator = dash.takeUnless { channel.endsWith(TOPIC) || tagOnly && !sessionCaption }
        if (separator == null) return MusicMetadata(rawTitle, author)
        val left = rawTitle.substring(0, separator.first).trim()
        val right = rawTitle.substring(separator.last + 1).trim()
        if (sessionCaption && Songless.isCaption(left, right)) return MusicMetadata(rawTitle, "", unnamed = true)
        if (tagOnly) return MusicMetadata(rawTitle, author)
        return creditedVideoName(rawTitle, author, left, right)
    }

    /** The same for what follows [dash]. On the artist's own channel it's their song named so, "Pavement - Stereo". */
    private fun isAnEdition(title: String, dash: IntRange, author: String): Boolean? {
        val after = title.substring(dash.last + 1)
        val itsSong = after.trim().lowercase() in SOUND_NAMES && SongNames.same(title.substring(0, dash.first), author)
        return if (itsSong) false else isAnEdition(after)
    }

    private val SOUND_NAMES = setOf("mono", "stereo")

    /**
     * Whether what follows a dash is an edition, "2009 Stereo Mix" or "En Vivo Remasterizado", or else a song named with a word of
     * one, "Stereo Love". Null when its words, up to a bracket or another dash, don't say.
     */
    private fun isAnEdition(text: String): Boolean? {
        val note = SongNames.withoutFeaturing(text).takeWhile { it !in TitleDelimiters.tagOpens }
        val first = SPACED_DASHES.fold(note) { cut, dash -> cut.substringBefore(dash) }
        // In every script, as "アイドル Stereo" is no edition either.
        val words = SongNames.writtenWords(first)
        val remastered = words.any { it.startsWith("remaster") }
        val saysItsSound = "mono" in words || "stereo" in words
        return if (words.all { it in EDITION_NOTES || it.startsWith("remaster") || it.all(Char::isDigit) }) {
            true.takeIf { first == note && (remastered || saysItsSound) }
        } else {
            false.takeIf { saysItsSound && !remastered }
        }
    }

    private fun creditedVideoName(rawTitle: String, author: String, left: String, right: String): MusicMetadata {
        // One song by two names, as YouTube Music titles Japanese ones, "プラスティック・ラブ - Plastic Love": by the channel.
        // Two sounds are enough here, as "アイドル - Idol", since a dash pairing them is already a sign.
        if (SongNames.soundsAlike(right, left, TWO_NAMES_SOUNDS) || SongNames.soundsAlike(left, right, TWO_NAMES_SOUNDS)) return MusicMetadata(rawTitle, author)
        // A label's multi-part upload ("Song - Film | Actors | Singers") names the song before the dash, not an artist.
        if (LabelTitles.isMultiPart(rawTitle) && !SongNames.same(left, author)) return MusicMetadata(rawTitle, author)
        // "Song - Artist" when the artist is the channel and the left isn't: "Luz - Ciro y los Persas".
        if (author.isNotEmpty() && SongNames.same(right.substringBefore(" - ").trim(), author) && !SongNames.same(left, author)) {
            return MusicMetadata(left, author)
        }
        val song = beforeItInJapanese(right) ?: right
        return MusicMetadata(song.replace(paddedTrackRegex, "").removeSurrounding("\"").trim(), left)
    }

    /**
     * The song, when the title says it all again in Japanese after it, artist and all: "Plastic Love
     * 竹内まりや - プラスティック・ラブ 1984" is "Plastic Love".
     */
    fun beforeItInJapanese(title: String): String? {
        val dash = artistSeparator(title).takeIf { it > 0 } ?: return null
        val first = title.substring(0, dash)
        val artist = first.indices.firstOrNull { japanese(first.codePointAt(it)) }?.takeIf { it > 0 } ?: return null
        val besideIt = first.substring(artist).filterNot { it.isWhitespace() || it == '・' }
        if (!besideIt.codePoints().allMatch(::japanese) || title.substring(dash).codePoints().noneMatch(::japanese)) return null
        return first.substring(0, artist).trim().takeIf { song -> song.codePoints().anyMatch(Character::isLetter) }
    }

    /** By whole characters: a rare kanji, 𠮷, is two of Kotlin's. */
    private fun japanese(letter: Int) = Character.UnicodeScript.of(letter) in JAPANESE

    private const val TWO_NAMES_SOUNDS = 2

    private val JAPANESE = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)

    /**
     * Where "Artist - Song" splits, as [artistSeparator] finds, or else at a dash typed right after the
     * artist, "Artist- Song", as uploads often have it; not at one inside a name, as "Jay-Z".
     */
    private fun artistSeparatorRange(title: String): IntRange? {
        val spaced = artistSeparator(title)
        if (spaced > 0) return spaced until spaced + SEPARATOR_WIDTH
        return gluedDash.matchesIn(creditDashes(title, openAscii = false)).singleOrNull()?.range
    }

    /** A dash after a name's last letter and before a space, "Artist- Song"; one in a name has none after it. */
    private val gluedDash = phoneRegex("""(?<=[\p{L}\p{N}.])[-–—]\s+(?=\S)""")

    private const val SEPARATOR_WIDTH = 3

    /** What YouTube adds to an artist's name for the channel of their songs, "Singer - Topic". */
    private const val TOPIC = " - Topic"

    /** Where "Artist - Song" splits, but not at a dash inside brackets: "NOFX [Reggae & Ska - 2014 Mixtape]" is one name. */
    private fun artistSeparator(title: String): Int = creditDashes(title, openAscii = true).indexOfAny(SPACED_DASHES)

    /**
     * Hide dashes inside matched brackets from both ways of finding the artist, and when [openAscii] is set, inside
     * unclosed ASCII brackets too. Keep offsets into the original title.
     */
    private fun creditDashes(title: String, openAscii: Boolean): String {
        val opens = Array(TitleDelimiters.versionOpens.length) { ArrayDeque<Int>() }
        val covered = IntArray(title.length + 1)
        for (at in title.indices) {
            val open = TitleDelimiters.versionOpens.indexOf(title[at])
            if (open >= 0) {
                opens[open].addLast(at)
            } else {
                val close = TitleDelimiters.versionCloses.indexOf(title[at])
                val start = if (close >= 0) opens[close].removeLastOrNull() else null
                if (start != null) {
                    covered[start + 1]++
                    covered[at]--
                }
            }
        }
        val credit = StringBuilder(title)
        var depth = 0
        var asciiDepth = 0
        for (at in title.indices) {
            depth += covered[at]
            if (openAscii) asciiDepth = nextAsciiDepth(asciiDepth, title[at])
            if (depth > 0 || asciiDepth > 0) credit[at] = '_'
        }
        return credit.toString()
    }

    private fun nextAsciiDepth(depth: Int, letter: Char): Int = when (letter) {
        '[', '(' -> depth + 1
        ']', ')' -> (depth - 1).coerceAtLeast(0)
        else -> depth
    }

    /** YouTube's page data: from its `{` to the first `};</script>` after it, what's between read as main read it. */
    internal val youtubeData = PageParts(phoneRegex("""var ytInitialData = \{"""), phoneRegex("""\};</script>"""), tagEnd = null)

    /**
     * A YouTube playlist page: its name, picture and, in the page's own data, its first videos, each
     * with its title and channel, read as songs like single videos are.
     */
    fun youtubePlaylist(html: String): MusicMetadata? {
        val tags = openGraphTags(html)
        val title = tags["og:title"]?.takeIf { it.isNotBlank() } ?: return null
        val data = youtubeData.firstIn(html)?.let { html.substring(it.between.first - 1, it.between.last + 2) }
        val videos = data?.let { runCatching { youtubeVideos(JSONTokener(it).nextValue()) }.getOrNull() }.orEmpty()
        return MusicMetadata(title, "", ItemType.PLAYLIST, tags.image(), videos)
    }

    private fun <T> collectObjects(value: Any?, extract: (JSONObject) -> List<T>?): List<T> = when (value) {
        is JSONObject -> extract(value) ?: value.keys().asSequence().flatMap { collectObjects(value.opt(it), extract) }.toList()
        is JSONArray -> (0 until value.length()).flatMap { collectObjects(value.opt(it), extract) }
        else -> emptyList()
    }

    private fun youtubeVideos(value: Any?): List<MusicMetadata> = collectObjects(value) { obj ->
        obj.optJSONObject("lockupViewModel")?.takeIf { it.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO" }?.let { lockup ->
            val metadata = lockup.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
            val channel = metadata?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")
                ?.optJSONArray("metadataRows")?.optJSONObject(0)?.optJSONArray("metadataParts")?.optJSONObject(0)
                ?.optJSONObject("text")?.textAt("content").orEmpty()
            val id = lockup.textAt("contentId").ifBlank { null }
            listOfNotNull(
                linkedVideo(metadata?.optJSONObject("title")?.textAt("content").orEmpty(), channel)?.copy(
                    artworkUrl = id?.let { "https://i.ytimg.com/vi/$it/mqdefault.jpg" },
                    url = id?.let { "https://www.youtube.com/watch?v=$it" }
                )
            )
        }
    }

    /** iTunes Lookup API result for a song, album or artist. */
    fun appleMusic(json: JSONObject, type: ItemType): MusicMetadata? {
        val results = json.optJSONArray("results") ?: return null
        val result = results.optJSONObject(0) ?: return null
        // The lookup only offers small sizes, but the image server renders any size in the path.
        val artwork = result.textAt("artworkUrl100").replace("/100x100bb.", "/600x600bb.").ifBlank { null }
        if (type == ItemType.TRACK) return appleTrack(result, artwork = artwork)
        val artist = result.textAt("artistName")
        if (type != ItemType.ALBUM) return MusicMetadata(artist, "", type).takeIf { artist.isNotBlank() }

        // An album's songs follow it in the lookup results.
        val name = result.textAt("collectionName")
        val title = name.removeSuffix(" - Single").removeSuffix(" - EP").ifBlank { return null }
        val album = result.nonBlankString("collectionName")
        val tracks = (1 until results.length()).mapNotNull { index ->
            val song = results.optJSONObject(index)?.takeIf { it.optString("wrapperType") == "track" } ?: return@mapNotNull null
            appleTrack(song, url = song.nonBlankString("trackViewUrl"), album = album)
        }
        return MusicMetadata(
            title, artist, type, artwork, tracks,
            explicit = appleExplicitness[result.optString("collectionExplicitness")],
            // Apple names a single or an EP so, and calls each an album.
            releaseType = appleReleaseTypes.entries.firstOrNull { name.endsWith(it.key) }?.value ?: "album"
        )
    }

    private fun appleTrack(song: JSONObject, artwork: String? = null, url: String? = null, album: String? = null): MusicMetadata? {
        return MusicMetadata(
            song.textAt("trackName").ifBlank { return null }, song.textAt("artistName"),
            artworkUrl = artwork, url = url, lengthMs = song.positiveLong("trackTimeMillis"),
            album = song.nonBlankString("collectionName") ?: album
        )
    }

    private val appleReleaseTypes = mapOf(" - Single" to "single", " - EP" to "ep")

    /** Apple's collectionExplicitness: the explicit edition, or a clean one, edited or never explicit. */
    internal val appleExplicitness = mapOf("explicit" to true, "cleaned" to false, "notExplicit" to false)

    /**
     * Apple Music playlist pages title themselves "Name on Apple Music", and list their songs in
     * the page's own data, each with a title, its artists and "song" as its kind.
     */
    fun applePlaylist(html: String): MusicMetadata? {
        val tags = openGraphTags(html)
        val title = tags["og:title"]?.removeSuffix(" on Apple Music")?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val data = appleData.firstBetween(html)
        val songs = data?.let { runCatching { appleSongs(JSONTokener(it).nextValue()) }.getOrNull() }.orEmpty()
        return MusicMetadata(title, "", ItemType.PLAYLIST, tags.image(), songs)
    }

    internal val appleData = PageParts(phoneRegex("""<script type="application/json" id="serialized-server-data">"""), phoneRegex("</script>"), tagEnd = null)

    /** Every song found anywhere in Apple Music's page data, in page order. */
    private fun appleSongs(value: Any?): List<MusicMetadata> = collectObjects(value) { obj ->
        val descriptor = obj.optJSONObject("contentDescriptor")
        val title = obj.textAt("title")
        if (descriptor != null && descriptor.optString("kind") == "song" && title.isNotBlank()) {
            // The cover's address has its size left for the app to fill in.
            val artwork = obj.optJSONObject("artwork")?.optJSONObject("dictionary")
                ?.let { it.textAt("url").replace("{w}x{h}bb.{f}", "300x300bb.jpg").ifBlank { null } }
            listOf(MusicMetadata(
                title, obj.textAt("artistName"), artworkUrl = artwork, url = descriptor.nonBlankString("url"),
                lengthMs = obj.positiveLong("duration"), album = applePlaylistAlbum(obj)
            ))
        } else null
    }

    /** The link after a playlist song's artist can name and link to its album. */
    private fun applePlaylistAlbum(song: JSONObject): String? =
        song.optJSONArray("tertiaryLinks").objects().firstNotNullOfOrNull { link ->
            val target = link.optJSONObject("segue")?.optJSONObject("destination")?.optJSONObject("contentDescriptor")
            link.nonBlankString("title")?.takeIf { target?.optString("kind") == "album" }
        }

    /** Spotify's embed page lists an album's, playlist's or artist's first songs, each with its title, artists and length. */
    fun spotifyEmbedTracks(html: String): List<MusicMetadata> = spotifyTrackList(html).orEmpty()

    /** A missing list is different from an empty list when deciding whether to retry the lookup. */
    fun spotifyTrackList(html: String): List<MusicMetadata>? {
        val tracks = spotifyEmbedList(html) ?: return null
        return tracks.objects().mapNotNull { track ->
            MusicMetadata(
                track.textAt("title").ifBlank { return@mapNotNull null }, track.textAt("subtitle"),
                url = spotifyTrackUrl(track.optString("uri")), lengthMs = track.positiveLong("duration"), explicit = track.opt("isExplicit") as? Boolean
            )
        }
    }

    /**
     * Whether the album on Spotify's embed page is its explicit edition, by its songs: Spotify calls the album itself
     * not explicit even when it is, as DAMN.'s explicit edition, 13 of whose 14 songs it calls explicit. One explicit
     * song says it is, of however many it lists. That none is says it isn't only when the page lists as many as the album
     * page says it has, [count], at least one, and says of each: it lists 100 at most (The Complete Stevie Wonder's 579,
     * 2026-12-06), and a list can be cut. With no [count] to go by, it says neither.
     */
    fun spotifyEmbedExplicit(html: String, count: Int?): Boolean? {
        val list = spotifyEmbedList(html) ?: return null
        val said = (0 until list.length()).map { (list.opt(it) as? JSONObject)?.opt("isExplicit") as? Boolean }
        return if (true in said) true else false.takeIf { said.isNotEmpty() && said.size == count && null !in said }
    }

    private fun spotifyEmbedList(html: String): JSONArray? =
        spotifyData.firstBetween(html)?.let { JSONObject(it) }?.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")
            ?.optJSONObject("data")?.optJSONObject("entity")?.optJSONArray("trackList")

    internal val spotifyData = PageParts(phoneRegex("""<script id="__NEXT_DATA__" type="application/json${'"'}"""), phoneRegex("</script>"))

    /** Deezer API object; errors come back as {"error": {...}} with HTTP 200, see [deezerError]. */
    fun deezer(json: JSONObject, type: ItemType): MusicMetadata? {
        if (json.has("error")) return null
        val title = deezerTitle(json).ifEmpty { json.textAt("name") }.ifBlank { return null }
        val release = json.takeIf { type == ItemType.ALBUM }
        val song = json.takeIf { type == ItemType.TRACK }
        val edition = release ?: song
        // Albums have a cover and artists and playlists a picture; tracks use their album's cover.
        // The 500px size is sharp at the biggest cover Crosstune shows; 1000px only costs more data.
        val album = json.optJSONObject("album")
        val artwork = json.textAt("cover_big").ifEmpty { json.textAt("picture_big") }
            .ifEmpty { album?.textAt("cover_big").orEmpty() }
            .ifBlank { null }
        val albumName = title.takeIf { release != null }
        val tracks = json.optJSONObject("tracks")?.optJSONArray("data").objects().mapNotNull { deezerTrack(it, albumName) }
        return MusicMetadata(
            title, edition?.deezerArtist().orEmpty(), type, artwork, tracks,
            trackCount = json.optInt("nb_tracks").takeIf { it > tracks.size },
            lengthMs = song?.deezerLengthMs(), album = album?.takeIf { song != null }?.nonBlankString("title"),
            explicit = edition?.deezerExplicit(), isrc = song?.deezerCode("isrc"),
            upc = release?.deezerCode("upc"), releaseType = releaseType(release?.optString("record_type"))
        )
    }

    private fun deezerTrack(track: JSONObject, albumName: String?): MusicMetadata? {
        val album = track.optJSONObject("album")
        return MusicMetadata(
            deezerTitle(track).ifBlank { return null }, track.deezerArtist(),
            // The 250px size: sharp in a list.
            artworkUrl = album?.nonBlankString("cover_medium"),
            url = track.nonBlankString("link") ?: track.positiveLong("id")?.let { "https://www.deezer.com/track/$it" },
            lengthMs = track.deezerLengthMs(), album = album?.nonBlankString("title") ?: albumName,
            explicit = track.deezerExplicit(), isrc = track.deezerCode("isrc")
        )
    }

    private fun JSONObject.deezerArtist() = optJSONObject("artist")?.textAt("name").orEmpty()
    // Deezer gives durations in seconds. Apple and Spotify already give milliseconds in their JSON.
    private fun JSONObject.deezerLengthMs() = positiveLong("duration")?.times(1000)
    private fun JSONObject.deezerExplicit() = opt("explicit_lyrics") as? Boolean
    private fun JSONObject.deezerCode(key: String) = nonBlankString(key)?.trim()

    /** Audiomack oEmbed: the song, album or playlist's name, its artist and its cover. */
    fun audiomack(json: JSONObject, type: ItemType): MusicMetadata? {
        val title = json.textAt("title").ifBlank { return null }
        val artist = if (type == ItemType.PLAYLIST) "" else json.textAt("author_name")
        return MusicMetadata(title, artist, type, json.textAt("thumbnail_url").ifBlank { null })
    }

    /**
     * A Deezer song's name, with its version in brackets, as other services write it: Deezer joins
     * them with a space, "Matador Remasterizado 2008", which reads as one name.
     */
    fun deezerTitle(song: JSONObject): String {
        val title = song.textAt("title")
        val name = song.textAt("title_short")
        val version = song.textAt("title_version").trim()
        return if (version.isNotEmpty() && version.first() !in "([" && title == "$name $version") "$name ($version)" else title
    }

    /** The error inside a Deezer API response, or null when there is none. */
    fun deezerError(json: JSONObject): AppError? {
        val error = json.optJSONObject("error") ?: return null
        return when (error.optInt("code")) {
            DEEZER_QUOTA_EXCEEDED -> AppError.RATE_LIMITED
            DEEZER_SERVICE_BUSY -> AppError.SERVICE_UNAVAILABLE
            DEEZER_DATA_NOT_FOUND -> AppError.NOT_FOUND
            else -> AppError.METADATA_UNAVAILABLE
        }
    }

    /** TIDAL pages title themselves "Name by Artist on TIDAL" or "Name on TIDAL". */
    fun tidal(html: String, type: ItemType): MusicMetadata? {
        val title = titleTag(html)?.replace(tidalSuffixRegex, "")?.trim()?.takeIf { it.isNotBlank() } ?: return null
        // Only songs and albums name an artist; "Death by Stereo" is an artist, not "Death" by "Stereo".
        val metadata = if (type == ItemType.TRACK || type == ItemType.ALBUM) {
            splitBy(title, " by ", type)
        } else {
            MusicMetadata(title, "", type)
        }
        return metadata.copy(artworkUrl = openGraphTags(html).image())
    }

    /** SoundCloud oEmbed: tracks and sets are "Name by Artist", artists are just the name. */
    fun soundCloud(json: JSONObject, type: ItemType): MusicMetadata? {
        val title = json.textAt("title").trim().ifEmpty { return null }
        val author = json.textAt("author_name").trim()
        val artwork = json.textAt("thumbnail_url").ifBlank { null }
        if (type == ItemType.ARTIST) return MusicMetadata(author.ifEmpty { title }, "", type, artwork)
        // By no one, " by " can't end a title, as it's trimmed.
        return MusicMetadata(title.removeSuffix(" by $author"), author, type, artwork)
    }

    /** Bandcamp pages use og:title "Name, by Artist". */
    fun bandcamp(html: String, type: ItemType): MusicMetadata? {
        val tags = openGraphTags(html)
        val title = tags["og:title"]?.takeIf { it.isNotBlank() } ?: return null
        val tracks = if (type == ItemType.ALBUM) bandcampAlbumSongs(html) else emptyList()
        return splitBy(title, ", by ", type).copy(artworkUrl = tags.image(), tracks = tracks)
    }

    internal val bandcampData = PageParts(phoneRegex("""<script type="application/ld\+json${'"'}"""), phoneRegex("</script>"))

    /** A Bandcamp album page's structured data lists its songs, all by the album's artist. */
    private fun bandcampAlbumSongs(html: String): List<MusicMetadata> {
        val album = bandcampData.firstBetween(html)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val artist = album?.optJSONObject("byArtist")?.textAt("name").orEmpty()
        val list = album?.optJSONObject("track")?.optJSONArray("itemListElement")
        // One return: an empty list where none are found is the same as any empty list.
        return list.objects().mapNotNull { song ->
            val name = song.optJSONObject("item")?.let { it.textAt("name").ifBlank { null } }
            name?.let { MusicMetadata(it, artist) }
        }
    }

    private fun splitBy(text: String, separator: String, type: ItemType): MusicMetadata {
        val index = text.lastIndexOf(separator)
        return if (index > 0) {
            MusicMetadata(text.substring(0, index).trim(), text.substring(index + separator.length).trim(), type)
        } else {
            MusicMetadata(text, "", type)
        }
    }

    private fun Map<String, String>.image(): String? = this["og:image"]?.takeIf { it.isNotBlank() }

    private fun titleTag(html: String): String? =
        titleTag.firstBetween(html)?.let(::decodeEntities)?.trim()

    /** Collects og:* meta tags regardless of attribute order or quote style. */
    private fun openGraphTags(html: String): Map<String, String> = buildMap {
        for (tag in metaTagRegex.matchesIn(html)) {
            val attributes = attributeRegex.matchesIn(tag.value).associate { match ->
                match.groupValues[1].lowercase() to match.groupValues[2].ifEmpty { match.groupValues[3] }
            }
            val property = attributes["property"] ?: continue
            val content = attributes["content"] ?: continue
            putIfAbsent(property, decodeEntities(content).trim())
        }
    }

    fun decodeEntities(text: String): String = ChordFinder.withoutHalves(entityRegex.replaceEach(text) { match ->
        val entity = match.groupValues[1]
        val codePoint = when {
            entity.startsWith("#x", ignoreCase = true) -> entity.drop(2).toIntOrNull(16)
            entity.startsWith("#") -> entity.drop(1).toIntOrNull()
            else -> return@replaceEach namedEntities[entity.lowercase()] ?: match.value
        }
        codePoint?.takeIf { Character.isValidCodePoint(it) }
            ?.let { String(Character.toChars(it)) }
            ?: match.value
    })
}
