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
     * The take a tag of [name] says it is: "(ライブ)", "(Live from Budokan)", "- Live", "(オフ・ヴォーカル)", "(TV Size)". Only
     * how a tag starts, or ends in a remix or a cover, counts, so a show's name inside one, "(TVアニメ「ライブ」オープニング
     * テーマ)", and a credit, "(with Live Crew)", say nothing, nor a tag that is an [artists] own name, "(Live Crew)". Null when no
     * tag does. The picker can investigate an unclear credit when [includeUnclearLive] is false.
     */
    fun saysAnotherTake(name: String, artists: Collection<String> = emptyList(), includeUnclearLive: Boolean = true): Take? {
        val named = artists.flatMap(SongNames::artistNames).map(SongNames::normalize)
        val takes = tagsOf(name).filter { tag -> SongNames.normalize(tag).let { letters -> named.none { letters == it } } }
            .mapNotNull { takeOfTag(it, includeUnclearLive) }
        return takes.firstOrNull { it == Take.LIVE } ?: takes.firstOrNull()
    }

    /** A video's recording notes are separate from subtitles, upload language and remaster notes. */
    fun videoRecordingNotes(name: String): Set<String> =
        tagsOf(name).map { tag ->
            SongNames.normalize(tag.takeWhile { it !in TAG_BRACKET_OPENS }).let { if (it == "fromthefirsttake") "thefirsttake" else it }
        }.filter { it in VIDEO_RECORDINGS }.toSet()

    /**
     * [title] says it's another version, a cover, karaoke, a remix, by a word or a mark anywhere in it, but not for the word
     * "live", which a song's own name may hold, as "Live Forever" does: a live take says so in a tag, which [saysAnotherTake] reads.
     */
    fun saysAnotherVersionBesidesLive(title: String): Boolean = SongNames.saysAnotherVersion(title, "live", "")

    /**
     * As [saysAnotherVersionBesidesLive], with live written in Japanese or Korean as live too: "偽の歌 (ライブ)" is no other
     * version. Nor are the words that say how or where a live take was played: "(Live ver.)", "(En Vivo)", "[MTV Unplugged]",
     * "(Live Session)", "(Live at Wembley, World Tour 2019)". A remix, cover, karaoke, instrumental or acoustic take still is.
     */
    fun saysAnotherVersionThanLive(title: String): Boolean = SongNames.saysAnotherVersion(title, LIVE_TAKE_WORDS, "")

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
        val written = Normalizer.normalize(album, Normalizer.Form.NFKC)
        val tags = tagsOf(written)
        if (tags.any(::saysAnotherVersionThanLive)) return false
        return tags.any(::tagNamesUnpluggedShow) || namedForUnpluggedShow(SongNames.wordList(SongNames.bareTitle(written)), artist)
    }

    /** A tag's own words end in "Unplugged", or go on with where the show was. A tag inside it, "(Deluxe)", is read on its own. */
    private fun tagNamesUnpluggedShow(tag: String): Boolean {
        val words = SongNames.wordList(tag.takeWhile { it !in TAG_BRACKET_OPENS })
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
    private fun tagsOf(name: String): List<String> {
        val tags = mutableListOf<String>()
        var depth = 0
        var start = 0
        name.forEachIndexed { at, char ->
            when {
                char in TAG_BRACKET_OPENS -> if (depth++ == 0) start = at + 1
                char in TAG_BRACKET_CLOSES && depth > 0 -> if (--depth == 0) tags += name.substring(start, at)
            }
        }
        return tags + afterSpacedDashes(name)
    }

    /** The brackets that hold a tag; 「」 hold a show's name, or a quote. */
    private const val TAG_BRACKET_OPENS = "([【〔（［"
    private const val TAG_BRACKET_CLOSES = ")]】〕）］"

    /** What starts at each dash set apart by spaces in [name], up to the next one. */
    private fun afterSpacedDashes(name: String): List<String> {
        val cuts = (1 until name.lastIndex).filter { name[it] in TitleDelimiters.DASHES && name[it - 1].isWhitespace() && name[it + 1].isWhitespace() }
        return cuts.zip(cuts.drop(1) + name.length) { from, to -> name.substring(from, to) }
    }

    private fun takeOfTag(tag: String, includeUnclearLive: Boolean): Take? {
        val letters = SongNames.normalize(tag).trimStart { it.isDigit() }
        val words = SongNames.wordList(tag).dropWhile { it.all(Char::isDigit) }
        val first = words.firstOrNull()
        val spoken = words.take(2).joinToString("")
        return when {
            letters.isEmpty() -> null
            liveTag(first, words, includeUnclearLive) || spoken in LIVE_PAIRS || LIVE_MARKS.any(letters::startsWith) -> Take.LIVE
            else -> {
                val start = OTHER_MARKS.entries.firstOrNull { letters.startsWith(it.key) }?.value
                    ?: first?.let(OTHER_FIRST_WORDS::get)
                    ?: OTHER_PAIRS[spoken]
                // The last take word names the take the words before it describe: "(Piano Karaoke Version)" is karaoke,
                // "(Acoustic Cover by Artist)" a cover.
                lastTakeOf(words, start != null) ?: start
            }
        }
    }

    private fun lastTakeOf(words: List<String>, alreadyTake: Boolean): Take? {
        val by = words.indexOf("by")
        val beforeBy = if (by > 0) words.subList(0, by) else words
        return when {
            alreadyTake -> beforeBy.asReversed().firstNotNullOfOrNull(OTHER_LAST_WORDS::get)
            else -> trailingTake(words) ?: if (by > 0) trailingTake(beforeBy) else null
        }
    }

    private fun trailingTake(words: List<String>): Take? =
        words.dropLastWhile { it in TAKE_QUALIFIERS || it.all(Char::isDigit) }.lastOrNull()?.let(OTHER_LAST_WORDS::get)

    private fun liveTag(first: String?, words: List<String>, includeUnclearLive: Boolean): Boolean {
        if (first !in LIVE_FIRST_WORDS) return false
        if (first != "live" || includeUnclearLive || words.size == 1) return true
        val following = words[1]
        return following in LIVE_NOTE_WORDS || following.all(Char::isDigit)
    }

    private val LIVE_FIRST_WORDS = setOf("live", "vivo", "directo")
    private val LIVE_NOTE_WORDS = setOf("at", "from", "in", "on", "version", "ver", "performance", "acoustic", "recording", "remix")
    private val VIDEO_RECORDINGS = listOf(
        "English Version", "Japanese Version", "Korean Version", "Spanish Version", "Versión Español", "Reprise",
        "THE FIRST TAKE", "Christmas Version", "クリスマスバージョン", "Ballad Version", "バラードバージョン"
    ).map(SongNames::normalize).toSet()
    private val LIVE_PAIRS = setOf("envivo", "aovivo")
    /** Live, and how or where it was played, as [saysAnotherVersionThanLive] reads them: none is another version of a live take. */
    private const val LIVE_TAKE_WORDS = "live ライブ 라이브 ver vivo directo unplugged mtv session sessions concert tour"
    private val LIVE_MARKS = listOf("ライブ", "ライヴ", "现场", "現場", "演唱会", "演唱會", "라이브").map(SongNames::normalize)
    private val OTHER_FIRST_WORDS = kinds(
        Take.KARAOKE to "karaoke ktv", Take.INSTRUMENTAL to "instrumental inst", Take.ACOUSTIC to "acoustic unplugged", Take.DEMO to "demo",
        Take.COVER to "cover", Take.PIANO to "piano", Take.GUITAR to "guitar", Take.REMIX to "remix", Take.MUSIC_BOX to "orgel musicbox",
        Take.A_CAPPELLA to "acapella acappella cappella", Take.SHORT to "short"
    )

    /** "Off Vocal", "TV Size": no word of its own says it, but both together do. */
    private val OTHER_PAIRS = kinds(Take.INSTRUMENTAL to "offvocal offvoice", Take.SHORT to "tvsize tvedit tvver opsize edsize")
    private val OTHER_LAST_WORDS = kinds(Take.REMIX to "remix", Take.COVER to "cover", Take.KARAOKE to "karaoke", Take.INSTRUMENTAL to "instrumental")
    private val TAKE_QUALIFIERS = setOf("version", "ver", "edit", "edition")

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
        Take.SHORT to "ショートバージョン ショートver ショートサイズ tvサイズ"
    ).mapKeys { SongNames.normalize(it.key) }

    /** Each word of each take's words, split at spaces, to its take. */
    private fun kinds(vararg takes: Pair<Take, String>): Map<String, Take> =
        takes.flatMap { (take, words) -> words.split(' ').map { it to take } }.toMap()
}
