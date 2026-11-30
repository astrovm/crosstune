package com.astrovm.crosstune

/**
 * How a label titles a song's upload: the song first, then its singers, film, actors or channel, each after a bar,
 * "Film: Song Full Song | Singer, Singer" or "Song Song With Telugu Lyrics | Film | Actor, Actor | Channel" (Issue #1325).
 */
internal object LabelTitles {
    /** What a label's video title puts between its song, singers, film and more. */
    private const val BAR = " | "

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

    /** The title's parts between its bars, the first one whole when it has none. */
    fun parts(title: String): List<String> = title.split(BAR).map(String::trim).filter(String::isNotEmpty)

    /**
     * The song [part], a label title's first part, names, without what says what the upload is: "Film: Song Full Song",
     * "Full Video: Song" and "Song Song With Telugu Lyrics" are each "Song". Null when there's nothing of the kind to
     * leave out, or nothing else: "Full Video Song" alone names none.
     */
    fun song(part: String): String? {
        // A film, or "Full Video", before a colon: the song is after the last one.
        val afterColon = part.substringAfterLast(": ").trim()
        val words = afterColon.split(' ').filter(String::isNotEmpty)
        val said = uploadWords.firstOrNull { saysUpload(words, it) }
        val song = words.dropLast(said?.size ?: 0).joinToString(" ")
        return song.takeIf { it.isNotEmpty() && (said != null || afterColon != part.trim()) }
    }

    /** Whether [words] end on [upload], each word of it ignoring case, [ANY] being any word. */
    private fun saysUpload(words: List<String>, upload: List<String>): Boolean =
        words.size >= upload.size && upload.indices.all { at ->
            upload[at] == ANY || words[words.size - upload.size + at].equals(upload[at], ignoreCase = true)
        }
}
