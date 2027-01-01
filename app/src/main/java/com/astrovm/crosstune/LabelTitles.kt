package com.astrovm.crosstune

/**
 * How a label titles a song's upload: the song first, then its singers, film, actors or channel, each after a bar,
 * "Film: Song Full Song | Singer, Singer" or "Song Song With Telugu Lyrics | Film | Actor, Actor | Channel" (Issue #1325).
 */
internal object LabelTitles {
    /** What a label's video title puts between its song, singers, film and more (with or without a space before the bar). */
    private const val BAR = "| "

    /** A label's multi-part credit list has at least three parts: the song, then two or more credits. */
    private const val MULTI_PART_LABEL = 3

    /** A spaced dash between a song and its film in a multi-part label title, "Song - Film | Actors | Singers". */
    private val spacedDashes = TitleDelimiters.DASHES.map { " $it " }
    private const val SPACED_DASH_WIDTH = 3

    /** The most dashes looked at in one title. No song has as many. */
    private const val MOST_DASHES = 20

    /** Any one word, as the language in "Song With Telugu Lyrics". */
    private const val ANY = "*"

    /**
     * What a label's title says of the upload after the song, longest first, as each is read once and alone: "Song Full
     * Video Song" is "Song". Seen in the reports as "Song With Telugu Lyrics", "Full Song" and "8K Video".
     */
    private val uploadWords = listOf(
        "song with * lyrics", "full video song", "full audio song", "with * lyrics", "full song", "full video", "video song",
        "audio song", "lyrical video", "8k video", "4k video", "hd video", "lyrical", "video"
    ).map { it.split(' ') }

    /** Quality words that may follow an upload phrase: "Full Video Song 4k 60fps". */
    private val qualityWords = setOf("4k", "8k", "hd", "60fps")

    /** The title's parts between its bars, the first one whole when it has none. */
    fun parts(title: String): List<String> = title.split(BAR).map(String::trim).filter(String::isNotEmpty)

    /** Whether [title] has a multi-part label credit list (at least three bar-separated parts). */
    fun isMultiPart(title: String): Boolean = parts(title).size >= MULTI_PART_LABEL

    private val videoNote = phoneRegex("""\((?:video lyric|lyrics? video|lyrical video|music video|official video)\)""", RegexOption.IGNORE_CASE)

    /** A note about the upload, not a name for a different recording. */
    fun withoutVideoNote(title: String): String {
        val end = title.trimEnd()
        val at = end.lastIndexOf('(')
        if (at < 1 || !end[at - 1].isWhitespace()) return title
        return if (videoNote.matches(end.substring(at))) end.substring(0, at).trimEnd() else title
    }

    /** The separate artist and song from a file named "Artist - Song (Lyric Video)". */
    fun videoFileNames(title: String): Pair<String, String>? {
        val name = withoutVideoNote(title)
        if (name == title) return null
        val parts = name.split(" - ", limit = 3).map(String::trim)
        if (parts.size != 2 || parts.any { part -> part.codePoints().noneMatch(Character::isLetterOrDigit) }) return null
        return parts.first() to parts.last()
    }

    private val joinedNames = phoneRegex("""^(\p{L}+)\s+[x×]\s+(\p{L}+)$""", RegexOption.IGNORE_CASE)

    /**
     * An upload may spell out what the release calls by its initials, "Band - Winter X Tide (Night Drive)"
     * for "W X T". Try it only with the artist named before the dash, and never for an explicitly different take.
     */
    fun initials(title: String, artist: String): String? {
        val divider = title.indexOf(" - ")
        if (divider < 1) return null
        val credit = SongNames.normalize(title.substring(0, divider))
        if (credit.isEmpty() || credit != SongNames.normalize(artist)) return null
        val name = title.substring(divider + " - ".length).trim()
        val bare = SongNames.bareTitle(name)
        val joined = joinedNames.matchEntire(bare) ?: return null
        // The suffix alone says which take it is. A band called "Live Harbor" doesn't make "(Live)" a studio label.
        if (Takes.saysAnotherTake(name) != null || SongNames.saysAnotherVersion(name.removePrefix(bare), "", "")) return null
        val (first, last) = joined.destructured.toList().map(::initial)
        return "$first X $last"
    }

    /** The first letter of a [name], which takes two characters when it's rare, as "𠮷" is. */
    private fun initial(name: String): String = String(Character.toChars(Character.toUpperCase(name.codePointAt(0))))

    /**
     * The song [part], a label title's first part, names, without what says what the upload is: "Film: Song Full Song",
     * "Full Video: Song", "Song Full Video Song 4k 60fps" and "Song Song With Telugu Lyrics" are each "Song". Null when
     * there's nothing of the kind to leave out, or nothing else: "Full Video Song" alone names none.
     */
    fun song(part: String): String? = cutSong(part)?.first

    /**
     * The song a bar-separated label upload [parts] names first, or null when the title has no clear label shape.
     * With only two parts ("Title | Artist"), an ordinary title like "Home Video | Band" or "Re: Stacks | Band"
     * needs a multi-word upload phrase ("Full Song", "8K Video") to be cut; three or more parts are a label credit
     * list, so a colon, one upload word, or "Song - Film" before the first bar also names the song.
     */
    fun song(parts: List<String>): String? {
        if (parts.size < 2) return null
        val first = parts.first()
        val multiPart = parts.size >= MULTI_PART_LABEL
        val cut = cutSong(first)
        if (cut != null) return cut.first.takeIf { multiPart || cut.second }
        return if (multiPart) beforeFilmDash(first) else null
    }

    /** The song cut from [part] and whether a multi-word upload phrase was dropped. */
    private fun cutSong(part: String): Pair<String, Boolean>? {
        // A film, or "Full Video", before a colon: the song is after the last one.
        val afterColon = part.substringAfterLast(": ").trim()
        val words = afterColon.split(' ').filter(String::isNotEmpty)
        val beforeQuality = words.dropLastWhile { it.lowercase() in qualityWords }
        val said = uploadWords.firstOrNull { saysUpload(beforeQuality, it) }
        val song = (if (said != null) beforeQuality.dropLast(said.size) else words).joinToString(" ")
        return if (song.isNotEmpty() && (said != null || afterColon != part.trim())) song to (said != null && said.size >= 2) else null
    }

    /** The song before a spaced dash in [part] ("Song - Film"), or null when there is none outside version brackets. */
    private fun beforeFilmDash(part: String): String? {
        var from = 0
        repeat(MOST_DASHES) {
            val at = spacedDashes.map { part.indexOf(it, from) }.filter { it != -1 }.minOrNull() ?: return null
            val before = part.substring(0, at).trim()
            val after = part.substring(at + SPACED_DASH_WIDTH)
            if (!TitleDelimiters.insideVersionBrackets(before, after)) return before.takeIf(String::isNotEmpty)
            from = at + SPACED_DASH_WIDTH
        }
        return null
    }

    /** Whether [words] end on [upload], each word of it ignoring case, [ANY] being any word. */
    private fun saysUpload(words: List<String>, upload: List<String>): Boolean =
        words.size >= upload.size && upload.indices.all { at ->
            upload[at] == ANY || words[words.size - upload.size + at].equals(upload[at], ignoreCase = true)
        }
}
