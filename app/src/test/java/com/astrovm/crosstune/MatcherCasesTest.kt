package com.astrovm.crosstune

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowCloseGuard

/**
 * Holds the YouTube Music matcher to what `origin/main` opens, so a change that takes a right row away, or opens
 * a wrong one or nothing in its place, fails here first. Every made-up input the reviews of PR #947 tried, with
 * what main opened for it ([Case.main]); and a matrix and made-up searches, each in every one of [MODES], held to
 * what main opened for each, kept in the test's resources (see [onMain]), except the named improvements below.
 *
 * A change to the matcher that changes what opens has to make those again on its own code, with [onMain], and
 * show in its PR the counts the matrix and the searches print, main against it, as the judge here only guesses
 * which row is right; and write a few of them again from its own code, with [writeSnapshot], for PIT's runs.
 */
@RunWith(RobolectricTestRunner::class)
class MatcherCasesTest {

    /** Set on main, where the matrix and the made-up searches write what main opens, to be kept as [MATRIX] and [FUZZ]. */
    private val onMain = false

    /** Set where the matcher changed what opens, to write [SNAPSHOT] again from this branch (see [aFewSearchesOpenWhatThisBranchOpened]). */
    private val writeSnapshot = false

    /**
     * Each how many cells of the matrix and made-up searches run: one in [SAMPLED], as all of them take minutes, but all
     * where asked for, with -PmatcherFull, as CI does when the matcher, this test or what main opened changes, and
     * each week (see the matcher job in .github/workflows/ci.yml and mutants-weekly.yml), and when writing what main opens.
     */
    private val every = if (onMain || System.getProperty("crosstune.matcherFull") == "true") 1 else SAMPLED

    /** Set in PIT's runs, where each change that lives runs every test that reaches it: there the matrix and the made-up searches, over a minute, don't. */
    private val mutationRun = System.getProperty("crosstune.mutationRun") == "true"

    /**
     * The keys of the matrix's songs to look for, with -PmatcherSongs=plain,japan: all of them where none are named. So
     * what main opens can be written in parts, each in a Gradle run short enough, and the parts' lines put together in
     * the matrix's order.
     */
    private val only = System.getProperty("crosstune.matcherSongs").orEmpty().split(",").filter(String::isNotBlank).toSet()

    /**
     * Fake Band's "Fake Song", 1:30, on "Fake Album", looked for on YouTube Music, where its search finds [songs]
     * and [videos], each "name | details". The link says it's [linkMs] long, or not. Apple has it, as long as
     * [lengthMs], with its other [editions] of the same name, each an album and a length, and names it [japan] in
     * Japan's store, the song and the artist, and [korea] in Korea's; with no [lengthMs], Apple has nothing and
     * Deezer has it, [deezerSeconds] long. ChatGPT answers [picked]: null when it can't say, as without it, or too
     * late when [slow]. What opens is "song0" for the first song, "video1" for the second video, or null. Where
     * [main] opens a wrong row, [knownWrong] names the issue that holds it, so a fix for it reads as one, not as a break.
     */
    data class Case(
        val what: String,
        val main: String?,
        val title: String = "Fake Song",
        val artist: String = "Fake Band",
        val album: String = "Fake Album",
        val lengthMs: Long? = 90_000,
        val linkMs: Long? = null,
        val editions: List<Pair<String, Long>> = emptyList(),
        val deezerSeconds: Long? = null,
        val japan: Pair<String, String>? = null,
        val korea: Pair<String, String>? = null,
        val lookupId: Long? = null,
        val songs: List<String> = emptyList(),
        val videos: List<String> = emptyList(),
        val picked: Int? = null,
        val slow: Boolean = false,
        val chooses: ((List<String>) -> Int?)? = null,
        val knownWrong: Int? = null
    ) {
        /** What this branch opens: what [main] did, unless [CHANGED] says what changed for this case. */
        val opens: String? get() = if (what in CHANGED) CHANGED.getValue(what) else main
    }

    private fun row(name: String, album: String = "Fake Album", artist: String = "Fake Band", length: String = "1:30") = "$name | $artist • $album • $length"

    private fun video(name: String, length: String = "1:30", channel: String = "Fake Band") = "$name | $channel • 1M views • $length"

    private fun japanese(title: String) = title to "Fake Band"

    // The tenth review, of 02d8288f: PR comment 6859673587. The shapes the harness couldn't see: the link's own length,
    // two editions of one name at Apple, the artist named in another script, and a version said without brackets.
    private val tenth = listOf(
        // 1. The link says how long it is, and no store has the song.
        Case("1 link alone", "video0", lengthMs = null, linkMs = 240_000, videos = listOf(video("Fake Song (演唱会)", "4:00"), video("Fake Song", "3:30"))),
        Case("1 link alone kanji", null, lengthMs = null, linkMs = 240_000, songs = listOf(row("偽の歌 (ライブ)", length = "4:00"), row("偽の歌", length = "3:30"))),
        Case("1 link alone latin", "song1", lengthMs = null, linkMs = 240_000, songs = listOf(row("Fake Song", length = "3:30"), row("Fake Song", length = "4:00"))),
        Case("1 link and apple", "video0", lengthMs = 240_000, linkMs = 240_000, videos = listOf(video("Fake Song (演唱会)", "4:00"), video("Fake Song", "3:30"))),
        // 2. The link gives the length of one of the two editions Apple names alike.
        Case(
            "2 two editions", "song0", lengthMs = 240_000, linkMs = 240_000, album = "Live at Budokan", editions = listOf("Fake Album" to 210_000),
            songs = listOf(row("Fake Song - Live", "Live at Budokan", length = "4:00"), row("Fake Song", length = "3:30"))
        ),
        Case(
            "2 two editions kanji", "song0", lengthMs = 240_000, linkMs = 240_000, album = "Live at Budokan", editions = listOf("Fake Album" to 210_000),
            songs = listOf(row("偽の歌 (ライブ)", "Live at Budokan", length = "4:00"), row("偽の歌", length = "3:30"))
        ),
        Case(
            "2 two editions, the studio's linked", "song1", linkMs = 210_000, lengthMs = 240_000, editions = listOf("Fake Album" to 210_000),
            songs = listOf(row("偽の歌 (ライブ)", length = "4:00"), row("偽の歌", length = "3:30"))
        ),
        Case(
            "2 two editions, no link length", "song0", lengthMs = 240_000, editions = listOf("Fake Album" to 210_000),
            songs = listOf(row("偽の歌 (ライブ)", length = "4:00"), row("偽の歌", length = "3:30"))
        ),
        Case(
            "2 unrelated live title", "song0", lengthMs = 240_000, linkMs = 240_000, album = "Live at Budokan",
            editions = listOf("Fake Album" to 210_000),
            songs = listOf(row("Fake Song", length = "3:30"), row("Different Song - Live", "Live at Budokan", length = "4:00"))
        ),
        Case(
            "2 live title without live album", "song0", lengthMs = 240_000, linkMs = 240_000,
            editions = listOf("Fake Album" to 210_000),
            songs = listOf(row("Fake Song", length = "3:30"), row("Fake Song - Live", length = "4:00"))
        ),
        Case(
            "2 two possible live takes", "song0", lengthMs = 240_000, linkMs = 240_000,
            editions = listOf("Fake Album" to 210_000),
            songs = listOf(
                row("Fake Song", length = "3:30"), row("Fake Song - Live", "Live at Budokan", length = "4:00"),
                row("Fake Song (Live)", "Live in London", length = "3:59")
            )
        ),
        Case(
            "2 ambiguous Apple editions", "song0", lengthMs = 240_000, linkMs = 210_000,
            editions = listOf("Another Album" to 211_000, "Fake Album" to 210_000),
            songs = listOf(row("偽の歌 (ライブ)", length = "4:00"), row("偽の歌", length = "3:30"))
        ),
        Case(
            "2 an explicitly named live track", "song0", title = "Fake Song (Live)", lengthMs = 240_000, linkMs = 210_000,
            songs = listOf(row("Fake Song (Live)", length = "4:00"), row("Fake Song", length = "3:30"))
        ),
        // 4. The artist named in Japan's store, and on the rows, in another script.
        Case("4 artist in kanji", "song0", japan = "偽の歌" to "偽バンド", songs = listOf(row("偽の歌", artist = "偽バンド"))),
        Case("4 artist in kanji, live first", "song1", japan = "偽の歌" to "偽バンド", songs = listOf(row("偽の歌 (ライブ)", artist = "偽バンド"), row("偽の歌", artist = "偽バンド"))),
        Case("4 artist in kanji, store latin", null, songs = listOf(row("偽の歌", artist = "偽バンド"))),
        Case("4 artist in kanji, video", "video0", japan = "偽の歌" to "偽バンド", videos = listOf(video("偽の歌", channel = "偽バンド"))),
        Case("4 artist in kanji, another's row", "song1", japan = "偽の歌" to "偽バンド", songs = listOf(row("偽の歌", artist = "Other Band"), row("偽の歌", artist = "偽バンド")))
    ) + listOf(
        // 3. A link can name a live recording or a part without brackets.
        Triple("Fake Song Live ver.", "偽の歌 (ライブ)", listOf("song0", "song1", "song2", "song1", null)),
        Triple("Fake Song: Live", "偽の歌 (ライブ)", listOf("song0", "song1", "song0", "song1", null)),
        Triple("Fake Song «Live»", "偽の歌 (ライブ)", listOf("song0", "song1", "song0", "song1", null)),
        Triple("Fake Song, Pt. 2", "偽の歌 Pt.2", listOf(null, null, "song2", "song1", null))
    ).flatMap { (title, inJapan, main) ->
        listOf(
            Case("3 $title", main[0], title = title, songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌"))),
            Case("3 $title plain first", main[1], title = title, songs = listOf(row("偽の歌"), row("偽の歌 (ライブ)"))),
            Case("3 $title latin", main[2], title = title, songs = listOf(row("Fake Song (Live)"), row("Fake Song"), row(title))),
            Case("3 $title in japan", main[3], title = title, japan = japanese(inJapan), songs = listOf(row("偽の歌"), row(inJapan))),
            Case("3 $title video", main[4], title = title, videos = listOf(video("Fake Song (演唱会)"), video("Fake Song")))
        )
    }

    // The ninth review, of ab27254b: PR comment 6855452759. Each opened main's right row on main, and nothing, or a wrong
    // pick, on ab27254b. Each opens main's row, with a plain row of the same name beside it too, and ChatGPT unasked.
    private val ninth = listOf(
        // 1. A pick's tag: ChatGPT is never asked where main opens a row.
        Case("1 reprise", "song0", songs = listOf(row("偽の歌"), row("Fake Song (Reprise)")), picked = 1),
        Case("1 part 2", "song0", songs = listOf(row("偽の歌"), row("Fake Song (Part 2)")), picked = 1),
        Case("1 re-recorded", "song0", songs = listOf(row("偽の歌"), row("Fake Song (Re-Recorded)")), picked = 1),
        Case("1 year", "song0", songs = listOf(row("偽の歌"), row("Fake Song (2020)")), picked = 1),
        // 2. The song's tag missing from the row's name in another script, or the song's subtitle.
        Case("2 live in chinese", "song0", title = "Fake Song (Live)", songs = listOf(row("假歌 (现场版)"), row("假歌"))),
        Case("2 subtitle", "song0", title = "Fake Song (Piano Man)", japan = japanese("偽の歌"), songs = listOf(row("偽の歌"), row("偽の歌 (Piano Man)"))),
        // 3. One version said two ways.
        Case("3 en vivo", "song0", title = "Fake Song (En Vivo)", songs = listOf(row("偽の歌 (Live)"), row("偽の歌"))),
        Case("3 acustico", "song0", title = "Fake Song (Acústico)", songs = listOf(row("偽の歌 (Acoustic)"), row("偽の歌"))),
        Case("3 off vocal", "song0", title = "Fake Song (Instrumental)", songs = listOf(row("偽の歌 (Off Vocal)"), row("偽の歌")))
    ) + listOf("(prod. Live Crew)", "(Fake Band x Live Crew)", "[English Subtitles]", "(Lyrics in English)", "(アニメMV)").map { tag ->
        // 4. A version word in a tag that names no version.
        Case("4 $tag", "song0", songs = listOf(row("偽の歌 $tag"), row("偽の歌")))
    } + listOf(
        // 5. A credit of the song's in the row's tag.
        Case("5 credit", "song0", artist = "Fake Band & Live Crew", songs = listOf(row("偽の歌 (Live Crew)"), row("偽の歌"))),
        // 8. A language is no version: as on main, whichever it is.
        Case("8 english", "song0", songs = listOf(row("偽の歌 (English Version)"), row("偽の歌"))),
        Case("8 japanese", "song0", songs = listOf(row("偽の歌 (Japanese Version)"), row("偽の歌"))),
        Case("8 korean", "song0", songs = listOf(row("偽の歌 (Korean Version)"), row("偽の歌"))),
        // 9. More than a version in the tag: as on main, Issue #992.
        Case("9 budokan", "song0", songs = listOf(row("偽の歌 (Live from Budokan)"), row("偽の歌")), knownWrong = 992),
        Case("9 op size", "song0", songs = listOf(row("偽の歌 (OP Size)"), row("偽の歌")), knownWrong = 992)
    ).flatMap { case -> listOf(case, case.copy(what = "${case.what} picked", picked = case.songs.size - 1)) }

    // A row whose tag says a version, beside the same name with no tag: main's opens, whichever it is. PR #947 tried to
    // open the plain one in its place, and the tenth review found it opened a wrong row where main opened the right one.
    private val plain = listOf(
        Case("live", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌")), knownWrong = 992),
        Case("live asked", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌")), picked = 0, knownWrong = 992),
        Case("first plain", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌"), row("偽の歌", "Other Album")), knownWrong = 992),
        Case("plain first", "song0", songs = listOf(row("偽の歌"), row("偽の歌 (Live)"))),
        Case("video", "video0", videos = listOf(video("Fake Song (演唱会)"), video("Fake Song")), knownWrong = 992),
        Case("video with no lengths", "video0", lengthMs = null, videos = listOf(video("Fake Song (演唱会)"), video("Fake Song")), knownWrong = 992),
        Case("video's length unknown", "video0", videos = listOf(video("Fake Song (演唱会)"), video("Fake Song", length = "")), knownWrong = 992),
        // The song with a tag, a tag that says more, a row that isn't plain or as close.
        Case("song's subtitle", "song0", japan = japanese("偽の歌 ～偽りの夜～"), songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌")), knownWrong = 992),
        Case("song's credit", "song0", title = "Fake Song feat. Live Crew", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌")), knownWrong = 992),
        Case("tagged", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌 (Single Version)")), knownWrong = 992),
        Case("other script", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("にせのうた")), knownWrong = 983),
        Case("live album", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌", "Live at Budokan")), knownWrong = 992),
        Case("live in name", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌ライブ")), knownWrong = 983),
        Case("not as close", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌", length = "1:31")), knownWrong = 992),
        Case("not as close though shorter", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌", length = "1:28")), knownWrong = 992),
        Case("closer though longer", "song0", songs = listOf(row("偽の歌 (ライブ)", length = "1:27"), row("偽の歌", length = "1:32")), knownWrong = 992),
        Case("no length", null, lengthMs = null, deezerSeconds = 90, songs = listOf(row("偽の歌 (ライブ)", length = ""), row("偽の歌", length = ""))),
        // In Latin letters, main opens the plain one itself.
        Case("no lengths", "song1", lengthMs = null, songs = listOf(row("Fake Song (Live)"), row("Fake Song"))),
        Case("latin", "song1", songs = listOf(row("Fake Song (Live)"), row("Fake Song"))),
        Case("plain's length unknown", "song1", songs = listOf(row("Fake Song (Live)"), row("Fake Song", length = ""))),
        Case("plain's length unknown in kanji", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌", length = "")), knownWrong = 992)
    ).map { it.copy(what = "plain ${it.what}") }

    // The eighth review, of 3fdcf9b6: PR comment 6849140218. Each opened main's right row, and nothing there: "can't tell"
    // doubted it. Each opens main's row, signed out, and with ChatGPT, which isn't asked, set to pick another row.
    private val eighth = listOf(
        // 2. Romaji, a stroke, a translation.
        Case("2 ryuusei", "song0", title = "Ryuusei", songs = listOf(row("Ryūsei"))),
        Case("2 toukyou", "song0", title = "Toukyou", songs = listOf(row("Tōkyō"))),
        Case("2 soeren", "song0", title = "Soeren", songs = listOf(row("Søren"))),
        Case("2 shooting star", "song0", title = "Shooting Star", japan = japanese("流星"), songs = listOf(row("Ryūsei"))),
        // 3. Kana for kanji, a numeral, と for &, Pt for Part.
        Case("3 asu", "song0", title = "Asu no Uta", japan = japanese("明日の歌"), songs = listOf(row("あすの歌"))),
        Case("3 numeral", "song0", title = "Sankagetsu", japan = japanese("三ヶ月"), songs = listOf(row("3ヶ月"))),
        Case("3 and", "song0", title = "Kimi to Boku", japan = japanese("君と僕"), songs = listOf(row("君&僕"))),
        Case("3 part", "song0", title = "Fake Song Pt.2", japan = japanese("偽の歌 Pt.2"), songs = listOf(row("偽の歌 Part 2"))),
        // 4. ぢ for じ, a repeat mark.
        Case("4 chijimu", "song0", title = "Chijimu", japan = japanese("ちぢむ"), songs = listOf(row("ちじむ"))),
        Case("4 kokoro", "song0", title = "Kokoro", japan = japanese("こころ"), songs = listOf(row("こゝろ"))),
        // 5. What a show has it as: no version, whatever words it holds.
        Case("5 opening", "song0", songs = listOf(row("偽の歌 (TVアニメ「ライブ」オープニングテーマ)"))),
        Case("5 as reviewed", "song0", songs = listOf(row("偽の歌 (TVアニメ「偽物」オープニングテーマ)"))),
        Case("5 ending", "song0", songs = listOf(row("偽の歌 - TVアニメ「ライブ」エンディングテーマ"))),
        Case("5 op", "song0", songs = listOf(row("偽の歌 (アニメ「ライブ」OP)"))),
        Case("5 opening in english", "song0", songs = listOf(row("偽の歌 (TV Anime \"Live Forever\" Opening Theme)"))),
        Case("5 drama", "song0", songs = listOf(row("偽の歌 (ドラマ「ライブ」主題歌)"))),
        // 6. A mark in Hangul inside a longer word.
        Case("6 alive", "song0", title = "Alive", songs = listOf(row("얼라이브"))),
        Case("6 love drive", "song0", title = "Love Drive", songs = listOf(row("러브드라이브"))),
        Case("6 in a tag", "song0", title = "Alive", japan = japanese("偽の歌"), songs = listOf(row("偽の歌 (얼라이브)"))),
        // 7. A loanword in katakana.
        Case("7 ballade", "song0", title = "Ballade", songs = listOf(row("バラード"))),
        Case("7 television", "song0", title = "Television", songs = listOf(row("テレビ"))),
        // 8. A credit: who it's with.
        Case("8 with", "song0", songs = listOf(row("偽の歌 (with Live Crew)", artist = "Fake Band & Live Crew"))),
        Case("8 w/", "song0", songs = listOf(row("偽の歌 (w/ Live Crew)", artist = "Fake Band & Live Crew"))),
        Case("8 credited", "song0", songs = listOf(row("偽の歌 (Live Crew)", artist = "Fake Band & Live Crew")))
    ).flatMap { case ->
        // 1. ChatGPT is never asked, as main opens a row.
        listOf(case, case.copy(what = "${case.what} picked", songs = case.songs + row("別の歌") + row("Другая песня"), picked = 1))
    } + listOf(
        // 1. Main's row, of another version: never another song in its place, picked or not.
        Case("1 rightly doubted", "song0", songs = listOf(row("偽の歌 (Live)"), row("別の歌"), row("Другая песня")), picked = 1, knownWrong = 983),
        Case("1 rightly doubted cyrillic", "song0", songs = listOf(row("偽の歌 (Live)"), row("別の歌"), row("Другая песня")), picked = 2, knownWrong = 983),
        // 1. Nor a row named otherwise, picked or not: only the same name with the tag cut.
        Case("1 pick in its script", "song0", japan = japanese("にせのうた"), songs = listOf(row("偽の歌 (ライブ)"), row("ニセノウタ")), picked = 1, knownWrong = 983)
    )

    // The seventh review, of dc6e8a5f: PR comment 6843592618. Each took away main's right row, signed out or for a wrong pick.
    private val seventh = listOf(
        // 1. Main's row wrongly doubted, ChatGPT's wrong pick opened. Now ChatGPT isn't asked where main opens a row.
        Case("1 tokyo", "song1", title = "Tokyo", japan = japanese("トーキョー"), songs = listOf(row("別の歌", length = "1:35"), row("とうきょう")), picked = 0),
        Case("1 muede", "song1", title = "Muede", songs = listOf(row("Other Song"), row("Müde")), picked = 0),
        Case("1 album version", "song0", songs = listOf(row("偽の歌 (Album Version)"), row("別の歌")), picked = 1),
        // 1. Main's row of another version, beside the same name without its tag: main's opens, whatever ChatGPT would pick.
        Case("1 pick passes", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌")), picked = 1, knownWrong = 992),
        Case("1 pick fails", "song0", songs = listOf(row("偽の歌 (ライブ)"), row("別の歌 (Live)")), picked = 1, knownWrong = 983),
        Case("1 pick another song", "song0", japan = japanese("偽の歌"), songs = listOf(row("偽の歌 (ライブ)"), row("別の歌")), picked = 1, knownWrong = 983)
    ) + listOf(
        // 2. One name written two ways: a long vowel, ヴ, an old kanji, kana against kanji, German's "ue".
        Triple("Tokyo", "トーキョー", "とうきょう"), Triple("Sayonara", "さよなら", "さようなら"), Triple("Sakura", "桜", "櫻"),
        Triple("Asu", "明日", "あす"), Triple("Violin", "ヴァイオリン", "バイオリン"), Triple("Sakura", "さくら", "桜")
    ).map { (title, store, name) ->
        Case("2 $store $name", "song0", title = title, japan = japanese(store), songs = listOf(row(name)))
    } + listOf(
        Case("2 muede", "song0", title = "Muede", songs = listOf(row("Müde"))),
        // 5. A word no list has says no version: "Christmas" is "クリスマス".
        Case("5 christmas", "song0", title = "Fake Song (Christmas Version)", songs = listOf(row("偽の歌 (クリスマス・バージョン)"))),
        // 6. A subtitle a store leaves out, either way.
        Case("6 subtitle", "song0", japan = japanese("偽の歌"), songs = listOf(row("偽の歌 ～偽りの夜～"))),
        Case("6 subtitle in the store", "song0", japan = japanese("偽の歌 ～偽りの夜～"), songs = listOf(row("偽の歌")))
    ) + listOf("Album Version", "Single Version", "Original Version", "映画「ライブ・フォーエバー」主題歌", "Full Version").map { tag ->
        // 3 and 4. An edition, or what film it's the song of, says no version.
        Case("3 $tag", "song0", songs = listOf(row("偽の歌 ($tag)")))
    }

    // The sixth review, of 36adbf4f: PR comment 6839603318. Each opened another row or a video than main's, without ChatGPT.
    private val sixth = listOf("Live" to "ライブ", "Acoustic" to "アコースティック", "Remix" to "リミックス", "Live at Budokan" to "ライブ・アット・武道館").map { (tag, written) ->
        // 1. The store names the song with its tag in Latin letters, the row in katakana: main's row, not the studio take.
        Case("1 $tag", "song0", title = "Fake Song ($tag)", japan = japanese("偽の歌 ($tag)"), songs = listOf(row("偽の歌 ($written)"), row("偽の歌")))
    } + listOf(
        // 2. A video names a part of another song's name.
        Case("2 part of a name", "song0", songs = listOf(row("偽の歌"), row("歌")), videos = listOf(video("Fake Song (歌詞付き)")))
    ) + listOf("Fake Song - English Version", "Fake Song - Full Version", "Fake Song - Version Español", "Fake Song (日本語)").map { name ->
        // 3. The artist's video says what no bracket does.
        Case("3 $name", "song0", songs = listOf(row("偽の歌")), videos = listOf(video(name)))
    } + listOf(
        // 4. The artist's live video, for a song whose tag says "live" of a film.
        Case("4 theme", "song0", title = "Sakura (Theme from Live Forever)", japan = japanese("さくら"), songs = listOf(row("サクラ")), videos = listOf(video("さくら (Live)"))),
        // 5. The right take, named with what it's from, and the artist's teaser.
        Case("5 teaser", "song0", songs = listOf(row("Fake Song - From \"Live Forever\"")), videos = listOf(video("Fake Song (Teaser)", length = "0:30"))),
        // 6. The store's name in hiragana, the row in katakana, and a homophone in kanji.
        Case("6 ame", "song0", title = "Ame", japan = japanese("あめ"), songs = listOf(row("アメ"), row("飴"))),
        // 7. ChatGPT picks another, but main opened its row without asking.
        Case("7 asked", "song0", songs = listOf(row("偽の歌"), row("別の歌")), picked = 1),
        // 9. A live take named by a half, and another song: nothing without ChatGPT, as neither is it.
        Case("9 live half", "song1", title = "Live Forever", japan = japanese("曲"), songs = listOf(row("別の歌"), row("曲 - Live")), knownWrong = 983),
        // The replay of 151 songs: one version named twice, in two scripts, or with an apostrophe left out, is the song.
        Case("r1 live twice", "song0", title = "Fake Song (Live)", songs = listOf(row("偽の歌 (ライブ) - Fake Song (Live)"))),
        Case("r2 acoustic twice", "song0", title = "Fake Song Acoustic Guitar Version", songs = listOf(row("偽の歌_Acoustic Guitar Ver. - Fake Song Acoustic Guitar Version"))),
        Case(
            "r3 apostrophe", "song0", title = "Fake Song (Director's Edit Version)", japan = japanese("偽の歌<Director's Edit. Version>"),
            songs = listOf(row("偽の歌 (Directors Edit Version) - The Fake Song(Directors Edit Version)"))
        )
    )

    // The fifth review, of 875d3aa1.
    private val fifth = listOf(
        // 1. The artist's own video says another version, or is cut short: main's row opens before it, as on main.
        Case("1 teaser", "song0", songs = listOf(row("偽の歌", "Live Best")), videos = listOf(video("Fake Song (Teaser)", length = "0:30"))),
        Case("1 english", "song0", songs = listOf(row("偽の歌", "Live Best")), videos = listOf(video("Fake Song (English Version)"))),
        Case("1 short", "song0", songs = listOf(row("偽の歌", "Live Best")), videos = listOf(video("Fake Song (Short Version)"))),
        Case("1 orchestra", "song0", songs = listOf(row("偽の歌", "Live Best")), videos = listOf(video("Fake Song (Orchestra Version)"))),
        Case("1 first take", "song0", songs = listOf(row("偽の歌", "Live Best")), videos = listOf(video("Fake Song (THE FIRST TAKE)"))),
        Case("1 teaser none", "song0", songs = listOf(row("偽の歌", "Live Best")), videos = listOf(video("Fake Song (Teaser)", length = "0:30")), picked = SAYS_NONE),
        // 2. Main's row, spelled in other kana than the store's name or in other Latin letters, is still the song: it opens.
        Case("2 tv edit", "song0", title = "Sakura", japan = japanese("さくら"), songs = listOf(row("サクラ"), row("さくら (TV Edit)"))),
        Case("2 short", "song0", japan = japanese("偽の歌"), songs = listOf(row("Fake Søng"), row("偽の歌 (Short)"))),
        Case("2 theme", "song0", title = "Sakura (Theme from Live Forever)", japan = japanese("さくら"), songs = listOf(row("サクラ"), row("さくら (ライブ)"))),
        // A Latin half that's only a word of the song's name, and no reading of the rest, proves nothing; and saying
        // another version, it isn't the song, which main opened by the other half.
        Case("2 live half", "song1", title = "Live Forever", japan = japanese("曲"), songs = listOf(row("別の歌"), row("曲 - Live")), knownWrong = 983),
        // 3. A katakana word no list has, and ヴ in a word that only holds a mark: main's row is shown first.
        Case("3 ballad", "song0", title = "Fake Song (Ballad Version)", songs = listOf(row("偽の歌 (バラードバージョン)"), row("偽の歌")), picked = 0),
        Case("3 alive", "song0", title = "Alive", songs = listOf(row("アライヴ"), row("別の歌")), picked = 0)
    )

    // The fourth review, of 637db13e.
    private val fourth = listOf(
        // 1. All the rows one name, the first kept out by its album only: it opens, as main had it, not the live one.
        Case("1 live best", "song0", songs = listOf(row("偽の歌", "Live Best"), row("偽の歌 (ライヴ)", "Another Album"))),
        Case("1 live best slow", "song0", songs = listOf(row("偽の歌", "Live Best"), row("偽の歌 (ライヴ)", "Another Album")), picked = 1, slow = true),
        Case("1 karaoke hits", "song0", songs = listOf(row("偽の歌", "Karaoke Hits"), row("偽の歌 (ライヴ)", "Another Album"))),
        // 3. The row main opened is in Latin letters past ASCII, and its letters are the song's: it opens.
        Case("3 fake søng", "song0", songs = listOf(row("Fake Søng"), row("別の歌"), row("偽の歌 (Live)"))),
        // 4. ライヴ, カヴァー: another version, where main opened it.
        Case("4 ライヴ", "song0", songs = listOf(row("偽の歌 (ライヴ)")), knownWrong = 983),
        Case("4 1999 ライヴ", "song0", title = "1999", songs = listOf(row("1999 (ライヴ)")), knownWrong = 983),
        Case("4 カヴァー", "song0", songs = listOf(row("偽の歌 (カヴァー)")), knownWrong = 983),
        // 5. The first kept out by its album only, with ChatGPT: it opens, as main, whatever ChatGPT would say.
        Case("5 none", "song0", songs = listOf(row("偽の歌", "Live Best"), row("別の歌", "Another Album")), picked = SAYS_NONE),
        Case("5 first shown", "song0", songs = listOf(row("偽の歌", "Live Best"), row("別の歌", "Another Album")), picked = 0),
        // 7. Main's row opens, before the artist's own video, as on main.
        Case("7 own video", "song0", songs = listOf(row("別の歌"), row("偽の歌 (Live)")), videos = listOf(video("Fake Song")), knownWrong = 983)
    ) +
        // 2. A katakana version word near a word of the title, by chance: the first, as main had it, never the second.
        listOf(
            "Love Song" to "ライヴ", "Stay" to "ショート", "Sorry" to "スロー", "Wrong Way" to "ロング", "Remix Me" to "リミックス",
            "Adam" to "デモ", "Free" to "フル", "Speed Up" to "スピードアップ"
        ).map { (title, word) ->
            Case("2 $word", "song0", title = "$title (Single Version)", songs = listOf(row("偽の歌", "Live Best"), row("偽の歌 (${word}バージョン)", "Another Album")))
        } +
        // 6. Read alike only with a long vowel folded: main's row opens without asking, as on main.
        listOf("脳" to "ノー", "賞" to "ショー", "王" to "オー", "夕" to "ユー", "英" to "エー", "頬" to "ほう", "氷" to "こうり", "通り" to "とうり", "大きい" to "おうきい").flatMap { (kanji, kana) ->
            listOf(
                Case("6 $kanji $kana none", "song0", title = "Fake Song", japan = japanese(kanji), songs = listOf(row(kana)), picked = SAYS_NONE),
                Case("6 $kanji $kana alone", "song0", title = "Fake Song", japan = japanese(kanji), songs = listOf(row(kana)))
            )
        }

    // The third review, of d84db22d: PR comment 6833825483.
    private val third = listOf(
        // 1. A Japanese name that's Latin once its tag is cut, so a Latin row was "written alike".
        Case("1 orchestra", null, japan = japanese("Fake Song (ドラマ「偽物」主題歌)"), songs = listOf(row("Fake Song (Orchestra Version)"))),
        Case("1 english", null, japan = japanese("Fake Song (「偽物」オープニングテーマ)"), songs = listOf(row("Fake Song (English Version)"))),
        Case("1 japanese version", null, title = "Fake Song (Japanese Version)", japan = japanese("Fake Song (日本語版)"), songs = listOf(row("Fake Song"))),
        Case("1 re-recording", null, japan = japanese("Fake Song (ドラマ「偽物」主題歌)"), songs = listOf(row("Fake Song (2023 Re-recording)"))),
        // 3. The first is another version, so two names are left, and nothing tells which.
        Case("3 tv size first", "song0", songs = listOf(row("偽の歌 (TV Size)"), row("別の歌", "Another Album")), knownWrong = 983),
        // 4. What the song's names say together: "Single" in English, "バージョン" in Japanese.
        Case("4 single ver", "song0", title = "Fake Song (Single Version)", japan = japanese("偽の歌 (シングル・バージョン)"), songs = listOf(row("偽の歌 (Single ver.)"))),
        Case("4 speed-up in katakana", "song0", title = "Fake Song (Speed-Up Version)", songs = listOf(row("偽の歌（スピードアップバージョン）"))),
        // 6. Read alike, with widths folded and a long vowel as its vowel.
        Case("6 yuki", "song0", title = "Yuki", japan = japanese("ユーキ"), songs = listOf(row("勇気"))),
        Case("6 hanamizuki", "song0", title = "Hanamizuki", japan = japanese("ﾊﾅﾐｽﾞｷ"), songs = listOf(row("花水木"))),
        Case("6 tokyo", "song0", title = "Tokyo", japan = japanese("トーキョー"), songs = listOf(row("東京"))),
        // 7. "Xバージョン" is "X ver.".
        Case("7 tv", "song0", title = "Fake Song (Single Version)", songs = listOf(row("偽の歌 (TVバージョン)")), knownWrong = 983),
        // But not in a word no list has, which can't tell: the seventh review.
        Case("7 english", "song0", title = "Fake Song (Single Version)", songs = listOf(row("偽の歌 (英語バージョン)"))),
        Case("7 own", "song0", title = "Fake Song (Single Version)", japan = japanese("偽の歌 (シングル・バージョン)"), songs = listOf(row("偽の歌 (シングル・バージョン)"))),
        // 2. The first in the song's own script, named otherwise: it can't tell, so it opens as on main (the eighth review).
        Case("2 first in its own script", "song0", japan = japanese("偽物"), songs = listOf(row("別の歌"), row("Фальшивая песня"), row("Другая песня (Live)")), knownWrong = 992),
        // 2. A version kept out, the first opens as main had it, whichever song it is: Issue #983.
        Case("2 own first", "song0", songs = listOf(row("偽の歌"), row("別の歌 (Live)"))),
        Case("2 own after", "song0", songs = listOf(row("別の歌"), row("偽の歌 (Live)")), knownWrong = 983)
    ) +
        // 2. The first is the song on a compilation its album's name makes look like another version; main opened it.
        listOf("Live Best", "ライブ・ベスト", "Karaoke Hits", "Acoustic Covers Collection").map { album ->
            Case("2 $album", "song0", songs = listOf(row("偽の歌", album), row("別の歌", "Another Album")))
        } +
        // 5. Alone on one, as main opened it; and on a live album, the same as main, as no album's name tells the two apart.
        listOf("Live Best", "Studio Sessions", "Tribute", "Piano Ballads", "Instrumental Works", "Remix Best", "Live at Budokan").map { album ->
            Case("5 $album", "song0", songs = listOf(row("偽の歌", album)), knownWrong = 983.takeIf { album == "Live at Budokan" })
        }

    // The second review, of 965dcc85.
    private val second = listOf(
        // 1. A video saying "ver." for "(Single Version)".
        Case("1 video", "video0", title = "Fake Song (Single Version)", videos = listOf(video("Fake Song")))
    ) + listOf("TV", "English", "Short", "Dance", "Live").map { tag ->
        Case("1 $tag ver", null, title = "Fake Song (Single Version)", videos = listOf(video("Fake Song ($tag ver.)")))
    } + listOf("バンドライブ", "サウンドライブ", "ワールドライブ", "밴드라이브").map { live ->
        // 2. A band live.
        Case("2 $live", null, videos = listOf(video("Fake Song ($live)")))
    } + listOf("ばら" to "原", "きんか" to "銀河", "かっこう" to "学校", "雨" to "飴").map { (kana, kanji) ->
        // 4. Kana against kanji can't be told apart: main's row opens, as only what says it's another takes it away (the
        // seventh review). 雨 and 飴 are two words, rain and candy, that only read alike: disjoint kanji are rejected (Issue #983).
        Case("4 $kana $kanji", "song0", title = "Fake Song", japan = japanese(kana), songs = listOf(row(kanji)), picked = SAYS_NONE)
    } + listOf(
        // 4. Homophones, kana against kanji, as main: Issue #983.
        Case("4 あめ 飴", "song0", japan = japanese("あめ"), songs = listOf(row("飴")), picked = SAYS_NONE),
        // 5. "Live Forever" is "曲" in Japan, so "曲 (ライブ)" is a live one.
        Case("5 live forever", "video0", title = "Live Forever", japan = japanese("曲"), videos = listOf(video("曲"))),
        Case("5 live forever live", null, title = "Live Forever", japan = japanese("曲"), videos = listOf(video("曲 (ライブ)"))),
        // 5. The song's own album says "& Instrumental", and the row is that album's instrumental track: main opens it, Issue #983.
        Case("5 own album instrumental", "song0", album = "Naughty Boys & Instrumental", songs = listOf(row("偽の歌 (Instrumental)", "Naughty Boys & Instrumental")), knownWrong = 983),
        Case("5 own album", "song0", album = "Naughty Boys & Instrumental", songs = listOf(row("偽の歌", "Naughty Boys & Instrumental"))),
        // An unambiguous multi-word Japanese romaji title rejects an unrelated pure-kana row (Issue #983).
        Case("issue kimini mune kyun", "song0", title = "Kimini Mune Kyun", songs = listOf(row("さよなら")))
    )

    private val angel = Case("", null, title = "A Cruel Angel's Thesis", artist = "Yoko Takahashi", lengthMs = 245_093)
    private val angelInJapan = angel.copy(japan = "残酷な天使のテーゼ" to "高橋洋子")
    private val springDay = Case("", null, title = "Spring Day", artist = "BTS", lengthMs = 274_000, korea = "봄날" to "방탄소년단")
    private val named = "残酷な天使のテーゼ - Zankoku na Tenshi no Thesis"

    // The first review, of d776d0f8.
    private val first = listOf("カラオケバージョン", "ピアノカバー", "ライブバージョン", "ギターソロ", "アコースティックカバー", "オルゴールアレンジ", "歌ってみたよ").map { tag ->
        // 1. A fan's video saying it's another version, with a word run on.
        angelInJapan.copy(what = "1 $tag", main = null, videos = listOf(video("残酷な天使のテーゼ / 高橋洋子 ($tag)", "4:06", "Fan")))
    } + listOf("피아노커버", "커버곡", "라이브영상", "노래방버전", "라이브클립").map { tag ->
        springDay.copy(what = "1 $tag", main = null, videos = listOf(video("봄날 - BTS ($tag)", "4:34", "Fan")))
    } + listOf(
        angelInJapan.copy(what = "1 fan video", main = "video0", videos = listOf(video("残酷な天使のテーゼ / 高橋洋子", "4:06", "Fan"))),
        springDay.copy(what = "1 spring day", main = "video0", videos = listOf(video("봄날 - BTS", "4:34", "Fan"))),
        // 2a. PR #797's song, with nothing to name it, and no ChatGPT.
        angel.copy(what = "2a pr 797", main = "song1", songs = listOf(row("Fake Song", "Fake Album", "Yoko Takahashi", "3:00"), row(named, "Zankoku na Tenshi no Thesis", "Yoko Takahashi", "4:06"))),
        // 2b. One name written two ways, with Deezer's length only.
        Case("2b xiaoxingyun", "song1", title = "小幸運", artist = "田馥甄", lengthMs = null, deezerSeconds = 266, songs = listOf(row("Fake Song", "Fake Album", "田馥甄", "3:00"), row("小幸运", "小幸运", "田馥甄", "4:26"))),
        Case("2b sakura", "song1", title = "さくら", lengthMs = null, deezerSeconds = 266, songs = listOf(row("Fake Song", length = "3:00"), row("桜", "桜", length = "4:26"))),
        Case("2b sakura kanji", "song1", title = "桜", lengthMs = null, deezerSeconds = 266, songs = listOf(row("Fake Song", length = "3:00"), row("さくら", "さくら", length = "4:26"))),
        // 3. A sign is no letters.
        Case("3 trademark", "song0", title = "Fake Song™", songs = listOf(row("Fake Song")))
    )

    // The review of 61c74c9c, PR comment 6812563715, and the defect the PR was opened for, Issue #945.
    private val before = listOf(
        // A Latin accent alone does not show that a different title names the song.
        Case("945 accent", null, artist = "Fake Singer", lengthMs = 245_000, songs = listOf(row("Canción Falsa", "Otro Álbum", "Fake Singer", "4:06"))),
        angel.copy(what = "945 karaoke", main = "song0", lengthMs = 245_000, songs = listOf(row("残酷な天使のテーゼ (オフ・ヴォーカル)", "残酷な天使のテーゼ", "Yoko Takahashi", "4:06")), knownWrong = 983),
        // Another song by the artist as long, with nothing to say it isn't, opens as on main, asked or not (Issue #983).
        angel.copy(what = "945 other song", main = "song0", lengthMs = 245_000, songs = listOf(row("魂のルフラン", "魂のルフラン", "Yoko Takahashi", "4:04")), knownWrong = 983),
        angel.copy(what = "945 other song asked", main = "song0", lengthMs = 245_000, songs = listOf(row("魂のルフラン", "魂のルフラン", "Yoko Takahashi", "4:04")), picked = SAYS_NONE, knownWrong = 983),
        // 1. Two songs as long, with no store name in Japanese to tell them apart: main's opens (Issue #983).
        angel.copy(what = "f1 two songs", main = "song0", songs = listOf(row("魂のルフラン", "B", "Yoko Takahashi", "4:05"), row("残酷な天使のテーゼ", "A", "Yoko Takahashi", "4:05")), knownWrong = 983),
        // 12. Written in full-width letters: nothing opens, as on main.
        Case("f12 full width", null, title = "Ｆａｋｅ Ｓｏｎｇ", songs = listOf(row("Fake Song")))
    )

    @Test
    fun filteringAnOffLengthSongKeepsAnArtistVideoThePickerCanIdentify() {
        val cases = fuzzed()
        for (index in listOf(81, 116)) {
            assertEquals("case $index", "video0", find(cases[index].modes[1]))
        }
    }

    @Test
    fun filteringAnOffLengthTitleDoesNotSubstituteAnotherWrongAnswer() {
        val cases = fuzzed()
        val main = stored(FUZZ)
        val wrong = mutableListOf<String>()
        for (index in listOf(2, 38, 50, 51, 54, 56, 96, 99, 265, 674, 847, 914, 1118, 1146, 1401,
            1450, 1545, 1619, 1735, 2043, 2161, 2643, 2691, 3074, 3308, 3773, 3885)) {
            val search = cases[index]
            val before = requireNotNull(main[index.toString()])
            search.modes.forEachIndexed { mode, case ->
                val old = before[mode].takeUnless { it == "-" }
                val now = find(case)
                if (now != old && search.verdict(now) == WRONG) wrong += "case $index, ${MODES[mode]}: $old -> $now, $case"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun withholdingANamedRerecordingDoesNotOfferASongWithNeitherName() {
        val case = fuzzed()[380].modes[2]
        assertEquals(null, find(case))
        assertEquals("song0", find(case.copy(songs = listOf(row("Daemon", length = "1:34")))))
    }

    @Test
    fun withholdingAVideoOfAnotherPartDoesNotOfferASongWithNeitherName() {
        val case = fuzzed()[2709].modes[2]
        assertEquals("video0", find(case))
        assertEquals("song0", find(case.copy(songs = listOf(row("Brain", length = "1:34")))))
    }

    @Test
    fun thePickerDoesNotSubstituteAnotherUnprovedTakeForARejectedVideo() {
        val search = Case("other takes", null, songs = listOf(row("偽の歌", "Live at Budokan"), row("別の歌 (Karaoke)")),
            videos = listOf(video("Fake Song (English Version)"), video("別の歌")))
        assertEquals(listOf(null, null), (0..1).map { find(search.copy(picked = it)) })
        assertEquals("song1", find(search.copy(japan = japanese("偽の歌"), picked = 1, songs = listOf(search.songs.first(), row("偽の歌")))))
    }

    @Test
    fun aStudioAlbumNameDoesNotClearAnExplicitLiveTrackLabel() {
        val row = row("偽の歌 (ライヴ)")
        val search = Case("live track on studio album", null, japan = japanese("偽の歌"), songs = listOf(row),
            videos = listOf(video("Fake Song (English Version)")), picked = 0)
        assertEquals(null, find(search))
        assertEquals("song0", find(search.copy(title = "Fake Song (Live)", japan = japanese("偽の歌 (ライヴ)"))))
    }

    @Test
    fun aShortVideoCannotReplaceTheWholeCatalogRecording() {
        val search = Case("a short video", null, videos = listOf(video("Fake Song", length = "0:30")), picked = 0)
        assertEquals(null, find(search))
        assertEquals("video0", find(search.copy(title = "Fake Song (TV Size)", lengthMs = 30_000,
            videos = listOf(video("Fake Song (TV Size)", length = "0:30")))))
    }

    @Test
    fun aTvVersionRowIsRejectedForASingleVersionButAcceptedForAShortOrTvCut() {
        val search = Case("tv version", null, title = "Fake Song (Single Version)", songs = listOf(row("偽の歌 (TVバージョン)")))
        assertEquals(null, find(search))
        assertEquals("song0", find(search.copy(title = "Fake Song (TV Size)")))
        assertEquals("song0", find(search.copy(title = "Fake Song (TV Ver.)")))
        assertEquals("song0", find(search.copy(title = "Fake Song (TVバージョン)")))
    }

    @Test
    fun aForeignKanjiRowBesideANamedTakeIsRejectedSignedOutAndInThePicker() {
        val search = Case("foreign kanji beside live take", null, japan = japanese("偽の歌"), songs = listOf(row("偽の歌 (ライブ)"), row("別の歌")))
        assertEquals(null, find(search))
        val picked = found(search.copy(picked = 1))
        assertEquals(null, picked.id)
        assertEquals(false, picked.asked)
        // A named row on a live album also keeps foreign-kanji rows out of the picker, while leaving kana spellings pickable.
        val liveAlbum = search.copy(songs = listOf(row("偽の歌", "Live at Budokan"), row("別の歌")), picked = 1)
        assertEquals(null, find(liveAlbum))
        assertEquals("song1", find(liveAlbum.copy(songs = listOf(row("偽の歌", "Live at Budokan"), row("にせのうた")))))
        // Variants that keep the known name, subtitle, kana, or subset kanji still open beside the named take.
        assertEquals("song1", find(search.copy(songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌 (TVアニメ「別の夜」オープニングテーマ)")))))
        assertEquals("song1", find(search.copy(songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌 ～偽りの夜～")))))
        assertEquals("song1", find(search.copy(songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌 〜偽りの夜〜")))))
        assertEquals("song1", find(search.copy(songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌 ~偽りの夜~")))))
        assertEquals("song1", find(search.copy(songs = listOf(row("偽の歌 (ライブ)"), row("にせのうた")))))
        assertEquals("song1", find(search.copy(title = "Asu no Uta", japan = japanese("明日の歌"), songs = listOf(row("明日の歌 (ライブ)"), row("あすの歌")))))
        assertEquals("song1", find(search.copy(title = "Sakura", japan = japanese("さくら"), songs = listOf(row("さくら (ライブ)"), row("桜")))))
        // Without a known-artist row naming the song, the candidate is not ruled out.
        assertEquals("song1", find(search.copy(songs = listOf(row("偽の歌 (ライブ)", artist = "Other Band"), row("別の歌")))))
        assertEquals("song1", find(search.copy(songs = listOf(row("違う歌 (ライブ)"), row("別の歌")))))
        assertEquals("song0", find(search.copy(songs = listOf(row("別の歌")))))
    }

    @Test
    fun competingAnotherScriptTitlesYieldToTheArtistsOwnExactVideo() {
        val competing = listOf(row("別の歌"), row("偽の歌 (Live)"))
        val own = Case("competing beside own video", "video0", songs = competing, videos = listOf(video("Fake Song")))
        assertEquals("video0", find(own))
        assertEquals("video1", find(own.copy(videos = listOf(video("Other Video"), video("Fake Song")))))
        assertEquals("video1", find(own.copy(videos = listOf(video("Fake Song (重生版)"), video("Fake Song")))))
        assertEquals("video1", find(own.copy(videos = listOf(video("Fake Song (Disco Version)"), video("Fake Song")))))
        // A fan upload or an unverified video title does not displace the song row.
        assertEquals("song0", find(own.copy(videos = listOf(video("Fake Band - Fake Song", channel = "Fan")))))
        assertEquals("song0", find(own.copy(videos = listOf(video("Fake Song (Official Video)")))))
        // A plain studio video does not displace a live edition (two editions or single live album), while a live video still can.
        val liveEdition = Case(
            "live edition beside own video", "song0", lengthMs = 210_000, linkMs = 240_000, album = "Fake Album",
            editions = listOf("Live at Budokan" to 240_000),
            songs = listOf(row("偽の歌 (ライブ)", "Live at Budokan", length = "4:00"), row("別の歌", length = "4:00")),
            videos = listOf(video("Fake Song", "4:00"))
        )
        assertEquals("song0", find(liveEdition))
        assertEquals("song0", find(liveEdition.copy(lengthMs = 240_000, album = "Live at Budokan", editions = emptyList())))
        assertEquals("video0", find(own.copy(title = "Fake Song (En Vivo)", songs = listOf(row("Другая песня (Live)"), row("別の歌 (Live)")),
            videos = listOf(video("Fake Song (En Vivo)")))))
        // Without two distinct in-length titles by the artist, or when a row is corroborated, the song row still wins.
        assertEquals("song0", find(own.copy(songs = listOf(row("偽の歌")))))
        assertEquals("song0", find(own.copy(songs = listOf(row("偽の歌"), row("偽の歌 (Live)")))))
        assertEquals("song0", find(own.copy(songs = listOf(row("別の歌"), row("偽の歌", artist = "Other Band")))))
        assertEquals("song0", find(own.copy(lengthMs = 93_000, linkMs = 90_000,
            songs = listOf(row("別の歌", length = "1:30"), row("偽の歌 (Live)", length = "1:34")))))
        // A version-tagged named row beside another spelling yields to the artist's own exact-title video rather than picking the wrong version.
        for (other in listOf("偽の歌 (シングル・バージョン)", "偽の歌 (スピードアップバージョン)", "偽の歌 (バラードバージョン)", "偽の歌 (Reprise)")) {
            assertEquals("video0", find(own.copy(japan = japanese("偽の歌"), songs = listOf(row("にせのうた"), row(other)))))
        }
        assertEquals("song0", find(own.copy(songs = listOf(row("Fake Søng"), row("別の歌")))))
    }

    @Test
    fun disjointKanjiAgainstAKnownStoreKanjiTitleAreRejectedSignedOutAndInThePicker() {
        val rain = Case("rain vs candy", null, japan = japanese("雨"), songs = listOf(row("飴")))
        assertEquals(null, find(rain))
        val picked = found(rain.copy(picked = 0))
        assertEquals(null, picked.id)
        assertEquals(false, picked.asked)
        // Kanji only inside a store tag or a row tag do not trigger a false disjoint-kanji rejection.
        assertEquals("song0", find(rain.copy(japan = japanese("Fake Song (ドラマ「偽物」主題歌)"), songs = listOf(row("別の歌")))))
        assertEquals("song0", find(rain.copy(songs = listOf(row("あめ (映画「別の夜」主題歌)")))))
        // Pure kana, bilingual rows with a non-kanji part, shared kanji, and simplified/old forms stay allowed.
        assertEquals("song0", find(rain.copy(songs = listOf(row("あめ")))))
        assertEquals("song0", find(rain.copy(songs = listOf(row("Other Latin - 飴")))))
        assertEquals("song0", find(rain.copy(japan = japanese("明日の歌"), songs = listOf(row("あすの歌")))))
        assertEquals("song0", find(rain.copy(japan = japanese("櫻"), songs = listOf(row("桜")))))
        assertEquals("song0", find(rain.copy(japan = japanese("あめ"), songs = listOf(row("飴")))))
    }

    @Test
    fun anUnambiguousRomajiTitleRejectsUnrelatedPureKanaRows() {
        val kyun = Case("kimini mune kyun", null, title = "Kimini Mune Kyun", songs = listOf(row("さよなら")))
        assertEquals(null, find(kyun))
        val picked = found(kyun.copy(picked = 0))
        assertEquals(null, picked.id)
        assertEquals(false, picked.asked)
        // Works with edition tags on the source title, tie-in tags on the kana row, and punctuation inside the kana row.
        assertEquals(null, find(kyun.copy(title = "Kimini Mune Kyun (Single Version)")))
        assertEquals(null, find(kyun.copy(songs = listOf(row("さよなら (TVアニメ「偽物」オープニングテーマ)")))))
        assertEquals(null, find(kyun.copy(songs = listOf(row("さよなら、また。")))))
        // Matching kana readings (hiragana, katakana, run-together, and katakana cuts) still open.
        assertEquals("song0", find(kyun.copy(songs = listOf(row("きみに、むねきゅん。")))))
        assertEquals("song0", find(kyun.copy(songs = listOf(row("キミニムネキュン")))))
        assertEquals("song0", find(kyun.copy(title = "Natsu Matsuri", songs = listOf(row("ナツマツリ")))))
        assertEquals(null, find(kyun.copy(title = "Natsu Matsuri", songs = listOf(row("さよなら")))))
        // Two Japanese particles (with at least one 3-letter word) also qualify, and require a >= 3-letter match.
        assertEquals(null, find(kyun.copy(title = "Kimi no Na wa", songs = listOf(row("さよなら")))))
        assertEquals(null, find(kyun.copy(title = "Kimi no Na wa", songs = listOf(row("のわ")))))
        assertEquals("song0", find(kyun.copy(title = "Kimi no Na wa", songs = listOf(row("きみのなは")))))
        assertEquals(null, find(kyun.copy(title = "Wa ga Uta", songs = listOf(row("さよなら")))))
        assertEquals("song0", find(kyun.copy(title = "Wa ga Uta", songs = listOf(row("うた")))))
        assertEquals("song0", find(kyun.copy(title = "Wa ga Ame", songs = listOf(row("アメフト")))))
        assertEquals("song0", find(kyun.copy(title = "Kou i Kyun", songs = listOf(row("こい")))))
        // Non-kana rows, rows with kanji, known other-script store names, single-word/short/non-Hepburn/English titles stay allowed.
        assertEquals("song0", find(kyun.copy(songs = listOf(row("別の歌")))))
        assertEquals("song0", find(kyun.copy(songs = listOf(row("Другая песня")))))
        assertEquals("song0", find(kyun.copy(japan = japanese("偽の歌"))))
        assertEquals("song0", find(kyun.copy(title = "Kyun")))
        assertEquals("song0", find(kyun.copy(title = "Wa ga Yo")))
        assertEquals("song0", find(kyun.copy(title = "Kyun Song")))
        assertEquals("song0", find(kyun.copy(title = "Kimi wa Love")))
        assertEquals("song0", find(kyun.copy(title = "Take Me Home")))
        assertEquals("song0", find(kyun.copy(title = "Kimi Take")))
    }

    @Test
    fun filteringAnOffLengthTitleDoesNotSelectAnotherSong() {
        val search = fuzzed()[1199]
        assertEquals(emptyList<String>(), search.modes.take(6).mapIndexedNotNull { mode, case ->
            val answer = find(case)
            "${MODES[mode]}: $answer".takeIf { answer == "song1" }
        })
        for (index in listOf(429, 573)) {
            val case = fuzzed()[index]
            assertTrue("picker case $index", case.verdict(find(case.modes[2])) != WRONG)
        }
    }

    @Test
    fun aSourceTitleInAnUnknownTagDoesNotProveAnotherSong() {
        val case = Case("unproved tag", null, title = "I Want To Know", lengthMs = 211_888, linkMs = 211_888,
            songs = listOf(row("다른 노래(I want to know)", "Another Album", length = "3:30")))
        assertEquals(null, find(case))
    }

    @Test
    fun aTitleInParenthesesCanNameTheSourceRecording() {
        val case = Case("parenthesized title", "song0", title = "I Want To Know", lengthMs = 211_888, linkMs = 211_888,
            editions = listOf("Live" to 270_000), korea = "알고 싶어요" to "Fake Band", songs = listOf(
                row("알고 싶어요(I want to know)", "I Want to Know", length = "3:30"),
                row("I want to know (알고 싶어요)", "Live", length = "4:30")
            ))
        assertEquals("song0", find(case))
        assertEquals("song0", find(case.copy(editions = emptyList(), korea = null)))
        assertEquals(null, find(case.copy(songs = listOf(row("알고 싶어요(I want to know) (Live)", "Live", length = "3:30")))))
    }

    @Test
    fun anAlbumThatRepeatsAnUnverifiedAliasDoesNotConfirmTheRecording() {
        val title = "I Want To Know"
        val only = row("다른 노래 ($title)", title, length = "3:30")
        val song = Case("alias on an album", null, title = title, lengthMs = null, linkMs = 211_888, songs = listOf(only))
        assertEquals(null, find(song))
        assertEquals(null, find(song.copy(deezerSeconds = 210)))
        assertEquals("song0", find(song.copy(lengthMs = 211_888)))
    }

    @Test
    fun twoDifferentReleasesWithTheSameRemixTitleAskAnotherStoreUnlessTheAlbumPicksOne() {
        val title = "Fake Song (Remix)"
        val song = Case("same remix name", "song0", title = title, album = "Third",
            songs = listOf(row(title, "First"), row(title, "Second")))
        // No store tells these copies apart, so the first remains the fallback.
        val checked = found(song) { urls -> assertTrue(urls.any { it.contains("api.deezer.com") }) }
        assertEquals("song0", checked.id)
        val named = found(song.copy(album = "Second")) { urls -> assertTrue(urls.none { it.contains("api.deezer.com") }) }
        assertEquals("song1", named.id)
    }

    @Test
    fun theTimedBilingualReleaseWinsWhenOnlyItFitsTheLinkedLength() {
        val title = "Madonna Tachi no Lullaby"
        val bilingual = "聖母たちのララバイ - $title"
        val case = Case("bilingual releases", "song1", title = title, lengthMs = 259_002,
            linkMs = 259_002, songs = listOf(row(bilingual, "GOLDEN BEST", length = "4:23"),
                row(bilingual, "Yugure kara...Hitori", length = "4:20")))
        assertEquals("song1", find(case))
        // Both as long as the link, nothing tells them apart: the first opens, as on main.
        assertEquals("song0", find(case.copy(linkMs = 261_000)))
    }

    /** 8 s from the link is still its length; a row further off, listed first, is not it. */
    @Test
    fun aRowEightSecondsFromTheLinkIsTheLinksLength() {
        val case = Case("8 s off", "song1", lengthMs = null, linkMs = 248_000, songs = listOf(row("Fake Song", length = "5:00"), row("Fake Song", length = "4:00")))
        assertEquals("song1", find(case))
    }

    /** Where the songs listed are of another length, the artist's video 8 s from the link is still the song. */
    @Test
    fun anArtistsVideoEightSecondsFromTheLinkFitsItBesideASongOfAnotherLength() {
        val case = Case("video 8 s off", "video0", lengthMs = null, linkMs = 248_000, songs = listOf(row("Fake Song", length = "3:00")),
            videos = listOf(video("Fake Song", "4:00")))
        assertEquals("video0", find(case))
    }

    /** Only a video less than half as long as the recording is too short to be the song: half is not less. */
    @Test
    fun aVideoHalfAsLongAsTheRecordingCanStillBeTheSong() {
        val case = Case("half as long", "video0", lengthMs = 240_000, videos = listOf(video("Fake Song", "2:00")))
        assertEquals("video0", find(case))
        assertEquals(null, find(case.copy(videos = listOf(video("Fake Song", "1:59")))))
    }

    /** A disco version opens only for a link that asks for one: otherwise the first row, as on main. */
    @Test
    fun aDiscoVersionOpensOnlyForALinkThatAsksForIt() {
        val songs = listOf(row("Fake Song"), row("Fake Song (Disco Version)"))
        assertEquals("song1", find(Case("disco asked", "song1", title = "Fake Song (Disco Version)", lengthMs = null, songs = songs)))
        val plain = Case("disco not asked", "song0", lengthMs = null, songs = listOf(row("Fake Song"), row("Fake Song", album = "Fake Album (Disco Version)")))
        assertEquals("song0", find(plain))
        // Nor does one of the Japanese name with the link's in brackets, with no link length to allow it.
        val catalogName = Case("disco by its catalog name", null, japan = japanese("偽の歌"),
            songs = listOf(row("偽の歌 (Fake Song)", album = "Fake Album (Disco Version)")))
        assertEquals(null, find(catalogName))
    }

    /** A live link opens the one live row of the song's name, not the studio row before it. */
    @Test
    fun aLiveLinkOpensTheOneLiveRowOfTheSongsName() {
        val case = Case("live asked", "song1", title = "Fake Song (Live)", lengthMs = null, songs = listOf(row("Fake Song"), row("Fake Song", album = "Live at Budokan")))
        assertEquals("song1", find(case))
        // So do rows named only in Japanese: the live one as long as the link, not the one of another length.
        val abroad = Case("live asked abroad", null, title = "Fake Song (Live)", linkMs = 90_000, songs = listOf(
            row("偽の歌", "Live at Budokan"), row("偽の歌", "Live in London", length = "4:00"), row("偽の歌")))
        assertEquals("song0", find(abroad))
    }

    /** A dash before the song's own name is the title, not a take: "Short Hair" is no short version, "Cover Me" no cover. */
    @Test
    fun aVideoOfASongNamedLikeATakeIsStillTheSong() {
        val case = Case("short hair", "video0", title = "Short Hair", picked = 0, videos = listOf(video("Fake Band - Short Hair", channel = "Fan")))
        assertEquals("video0", find(case))
        assertEquals("video0", find(case.copy(title = "Cover Me", lengthMs = null, videos = listOf(video("Fake Band - Cover Me", channel = "Fan")))))
        assertEquals(null, find(case.copy(title = "Fake Song", videos = listOf(video("Fake Song - Short Version", channel = "Fan")))))
    }

    /** A video named in kana, as the song's Japanese name reads, is the song, lyrics caption or not; kanji are no reading. */
    @Test
    fun aVideoNamedAsTheJapaneseNameReadsIsTheSong() {
        val case = Case("kana video", "video0", title = "Kakusei", japan = japanese("覚醒"), picked = 0)
        for (title in listOf("かくせい", "カクセイ", "かくせい Lyrics", "かくせい lyrics video")) {
            assertEquals(title, "video0", find(case.copy(videos = listOf(video(title, channel = "Fan")))))
        }
        assertEquals("video0", find(case.copy(title = "Coffee", japan = japanese("珈琲"), videos = listOf(video("コーヒー", channel = "Fan")))))
        assertEquals(null, find(case.copy(videos = listOf(video("覚醒する", channel = "Fan")))))
        assertEquals(null, find(case.copy(videos = listOf(video("かくせい Lyrics Video Lyrics", channel = "Fan")))))
    }

    /** The picker offers no row it can't know is the song, such as another artist's or another part, and offers the one row that may be. */
    @Test
    fun thePickerOffersOnlyRowsThatMayBeTheSong() {
        val pick = Case("picker", null, picked = 0, lengthMs = null)
        assertEquals("another artist", null, find(pick.copy(songs = listOf(row("Fake Song", artist = "Other Band")))))
        assertEquals("another part", null, find(pick.copy(songs = listOf(row("Fake Song Part 2", artist = "偽バンド")))))
        val live = pick.copy(album = "Live at Budokan", lengthMs = 240_000, linkMs = 240_000)
        assertEquals("the live edition's take", "song0",
            find(live.copy(songs = listOf(row("Fake Song", "Live at Budokan", "偽バンド", "4:00")))))
        val twice = listOf(row("別の名", artist = "偽バンド"), row("別の名", "Other Album", "偽バンド"))
        assertEquals("one of two alike", null, find(pick.copy(lengthMs = 90_000, songs = twice)))
        assertEquals("the one by itself", "song0", find(pick.copy(lengthMs = 90_000, songs = twice.take(1))))
    }

    /**
     * Nor does it offer a row the link's edition rules out: a part the link doesn't name, a studio row for a live edition,
     * or a live row where nothing says the song is live. A live edition's live row it offers.
     */
    @Test
    fun thePickerOffersNoRowTheLinksEditionRulesOut() {
        assertEquals("a part the link doesn't name", emptyList<String>(),
            offered(Case("part", null, japan = japanese("偽の歌 Pt.2"), songs = listOf(row("偽の歌 Pt.2", length = "4:00")))))
        val live = Case("live edition", null, lengthMs = 240_000, linkMs = 240_000, album = "Live at Budokan", editions = listOf("Fake Album" to 210_000))
        assertEquals("a studio row for a live edition", emptyList<String>(), offered(live.copy(songs = listOf(row("偽の歌", length = "")))))
        assertEquals("the live edition's live row", listOf("偽の歌 (ライブ)"), offered(live.copy(songs = listOf(row("偽の歌 (ライブ)", length = "")))))
        val plain = Case("plain link", null, lengthMs = null, linkMs = 90_000)
        assertEquals("a live row for a plain link", listOf("偽の歌"), offered(plain.copy(songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌")))))
    }


    /**
     * Of two rows of the song's Japanese name, the usual release beside a best-of carries the same studio take, so the first
     * opens; and where Apple has two editions, the row at its edition's length, not the live one, is the song.
     */
    @Test
    fun theUsualReleaseBesideABestOfIsTheSong() {
        val case = Case("best of", "song0", album = "Original Album", japan = japanese("偽の歌"),
            songs = listOf(row("偽の歌", "Fake Album"), row("偽の歌", "The Best")))
        assertEquals("song0", find(case))
        val editions = case.copy(editions = listOf("Other Album" to 200_000), songs = listOf(row("偽の歌", "Live at Budokan"), row("偽の歌", "Fake Album")))
        assertEquals("song1", find(editions))
    }

    /** Two rows of the song's Japanese name nothing tells apart: the artist's own video of the song opens, not the first row. */
    @Test
    fun theArtistsVideoOpensBesideTwoRowsNothingTellsApart() {
        val case = Case("best of beside the album", "video0", songs = listOf(row("偽の歌", "Best of Fake Band"), row("偽の歌")), videos = listOf(video("Fake Song")))
        assertEquals("video0", find(case))
    }

    /** Apple's one edition tells a live album's row of the Japanese name from the studio one: by its album, or by its length. */
    @Test
    fun applesEditionTellsALiveAlbumsRowFromTheStudioOne() {
        val live = Case("live album edition", "song0", album = "Live at Budokan", songs = listOf(row("偽の歌", "Live at Budokan"), row("偽の歌")))
        assertEquals("song0", find(live))
        val studio = Case("studio edition", "song1", lengthMs = 210_000, editions = listOf("Live at Budokan" to 240_000),
            songs = listOf(row("偽の歌", "Live at Budokan", length = "3:30"), row("偽の歌", length = "3:30")))
        assertEquals("song1", find(studio))
    }


    /** Apple's album tells two rows of the song's Japanese name apart. */
    @Test
    fun applesAlbumTellsTwoRowsOfTheJapaneseNameApart() {
        val case = Case("album", "song1", japan = japanese("偽の歌"), songs = listOf(row("偽の歌", "Other Album"), row("偽の歌", "Fake Album")))
        assertEquals("song1", find(case))
    }

    /** Two Apple editions as long as the link: a row of the Japanese name that names neither is only offered, never opened. */
    @Test
    fun twoEditionsAsLongAsTheLinkLeaveARowOfTheJapaneseNameToThePicker() {
        val case = Case("two editions", null, lengthMs = 210_000, linkMs = 210_000, editions = listOf("Another Album" to 210_000),
            songs = listOf(row("偽の歌", length = "3:30")))
        assertEquals(null, find(case))
        assertEquals(listOf("偽の歌"), offered(case))
    }

    /** A row from a karaoke album is someone else's take: the picker doesn't offer it, unless the song's name says karaoke. */
    @Test
    fun thePickerLeavesOutAKaraokeAlbumsRow() {
        val case = Case("karaoke album", null, picked = 0, songs = listOf(row("Fake Song", album = "Karaoke Hits", artist = "偽バンド")))
        assertEquals(null, find(case))
        assertEquals("song0", find(case.copy(songs = listOf(row("Fake Song", artist = "偽バンド")))))
        assertEquals("song0", find(case.copy(title = "Fake Song (Karaoke)", songs = listOf(row("Fake Song (Karaoke)", album = "Karaoke Hits", artist = "偽バンド")))))
    }

    @Test
    fun thePickerDoesNotTreatAnInstrumentalLiveVideoAsTheStudioInstrumental() {
        val search = Case("live instrumental", null, title = "Fake Song (Instrumental)", picked = 0,
            videos = listOf(video("Fake Song (Instrumental) - Live", "1:34", "Fan")))
        assertEquals(null, find(search))
    }

    @Test
    fun thePickerCanRecognizeATranslatedTitleBeforeItsLyricsCaption() {
        val case = Case("lyrics captions", "video0", title = "Let's go travel", japan = japanese("旅に出よう"), picked = 0)
        for (caption in listOf(" Lyrics", " Lyrics　Video", " ".repeat(20_000) + "LYRICS")) {
            val title = "Fake Band (偽バンド) - Let's go travel (여행을 떠나요)$caption [Color Coded Han/Rom/Eng]"
            assertEquals("video0", find(case.copy(videos = listOf(video(title, channel = "Fan")))))
        }
        assertEquals(null, find(case.copy(videos = listOf(video("Fake Band - Other Song (여행을 떠나요) Lyrics [Color Coded]", channel = "Fan")))))
    }

    /** A guest's name in another script doesn't make it the link's song in that script. */
    @Test
    fun anotherSongWithAGuestInAnotherScriptIsNoTranslation() {
        val case = Case("guest in another script", null, title = "Hello", lengthMs = 150_000, linkMs = 150_000, songs = listOf(row("Goodbye (feat. 강승원)", length = "2:30")))
        assertEquals(null, find(case))
        assertEquals("video0", find(case.copy(videos = listOf(video("Fake Band - Hello (Official Video)", "2:30")))))
    }

    @Test
    fun aBilingualTitleKeepsTheSourceLengthWhenOtherEditionsAreLonger() {
        assertEquals("kakusei", Readings.of(listOf("覚醒"), Script.JAPANESE).single().typed)
        assertEquals(false, SongNames.saysAnotherVersion("AWAKENING（覚醒） - Awakening (Kakusei)", "Awakening", "Fake Band"))
        val case = Case("bilingual edition", "song2", title = "Awakening", lengthMs = 152_907, linkMs = 152_907,
            editions = listOf("Awakening" to 222_000), songs = listOf(
                row("Awakening", "Awakening", length = "3:42"),
                row("AWAKENING（覚醒） - Awakening (Kakusei)", "Awakening", length = "2:29"),
                row("AWAKENING（覚醒） - Awakening (Kakusei)", "Awakening (Special Edition)", length = "2:33")
            ))
        assertEquals("song2", find(case))
    }

    @Test
    fun filteringRowsDoesNotReplaceAnUnprovedOrRightResultWithAWrongOne() {
        val cases = fuzzed()
        val main = stored(FUZZ)
        val indices = listOf(77, 104, 172, 354, 706, 805, 824, 1234, 1631, 1827, 2247, 2347, 2417, 2466, 2663, 2883, 3239, 3518)
        val wrong = mutableListOf<String>()
        for (index in indices) {
            val case = cases[index]
            val before = requireNotNull(main[index.toString()])
            case.modes.forEachIndexed { mode, search ->
                val was = before[mode].takeUnless { it == "-" }
                val actual = found(search).id
                if (case.verdict(was) != WRONG && case.verdict(actual) == WRONG) {
                    wrong += "case $index, ${MODES[mode]}: $was -> $actual, source ${search.linkMs}"
                }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun filteringAnOffLengthRowDoesNotOpenAnUnrelatedResult() {
        val cases = fuzzed()
        val checks = mapOf(573 to listOf(2), 958 to listOf(2), 1199 to (0..5).toList(), 2626 to listOf(2),
            3598 to listOf(2), 3620 to listOf(2), 3961 to listOf(2))
        val wrong = mutableListOf<String>()
        for ((index, modes) in checks) {
            val case = cases[index]
            for (mode in modes) {
                val result = found(case.modes[mode])
                if (case.verdict(result.id) == WRONG) wrong += "case $index, ${MODES[mode]} opened ${result.id}: ${case.modes[mode]}"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun latinAccentsDoNotMakeAnUnrelatedTitleAnotherScript() {
        val accented = before.single { it.what == "945 accent" }
        val equivalentAccent = accented.copy(title = "Cancion Falsa", main = "song0")
        val equivalentStroke = Case("same Latin name with a stroke", "song0", songs = listOf(row("Fake Søng")))
        val otherScript = first.single { it.what == "2a pr 797" }
        val spellings = listOf(
            "Soeren" to "Søren",
            "Toukyou" to "Tōkyō",
            "Ryuusei" to "Ryūsei (with Live Crew)",
            "Muede" to "Müde",
            "Ryuusei" to "Ryūsei (TV Anime \"Live Forever\" Opening Theme)"
        ).map { (title, found) ->
            Case("same Latin title spelled another way", "song0", title = title, songs = listOf(row(found)))
        }
        val japanese = eighth.single { it.what == "2 shooting star" }
        val unrelated = japanese.copy(main = null, songs = listOf(row("Tōkyō")))
        val cases = listOf(accented, equivalentAccent, equivalentStroke, otherScript, japanese, unrelated) + spellings
        assertEquals(cases.map(Case::main), cases.map(::find))
    }

    // A spelling with ø or ü that matches no known title isn't the song. Nor is a row's name with its credit left off, or
    // with nothing left, when the song's title is only marks: those leave no letters to match. A row named by its credit
    // alone, after a space YouTube Music leaves in, or after marks only, was the song of such a title, as its name cut down to
    // nothing.
    @Test
    fun aLatinSpellingMustMatchAKnownTitle() {
        val theme = " (tv anime \"Bjørk\" opening theme)"
        val credits = listOf(" (with Bjørk)", theme, "♪ (with Bjørk)", "★ (with Bjørk)", "- (with Bjørk)", "♪$theme") +
            // An edition tag after the marks is no name either.
            listOf("♪ - Remastered (with Bjørk)", "♪ - 2011 Remaster (with Bjørk)")
        val rows = listOf(row("Søng"), row("Søng(Mix)"), row("Søng (x) y)")) + credits.map { row(it) }
        val cases = rows.map { Case("only marks", null, title = "♪♪♪", songs = listOf(it)) } +
            Case("another title", null, songs = listOf(row("Other Søng"))) +
            // Nor is any row the song of a link with no title: a spelling left blank is no title either.
            (rows + row("Other Søng")).map { Case("no title", null, title = " ", songs = listOf(it)) }
        assertEquals(cases.map { null }, cases.map(::find))
    }

    // A Latin spelling is held to how the Japanese name reads only when it writes a long vowel with a macron, as ō or ū.
    @Test
    fun aLatinSpellingIsHeldToTheJapaneseReadingOnlyWithAMacron() {
        val opens = listOf("Tōkyou", "Tøukyou").map { find(Case(it, null, title = "Tokyo", japan = japanese("東京"), songs = listOf(row(it)))) }
        assertEquals(listOf("song0", null), opens)
    }

    @Test
    fun anArtistsVideoCanNameTheSongInAnotherScript() {
        val search = Case(
            "video names both titles", "song1", title = "The Rest of Time", artist = "Jacky Cheung",
            album = "Wake Up Dreaming", lengthMs = 254_239,
            songs = listOf(row("人在雨中", "擁友", "Jacky Cheung", "4:13"), row("用餘生去愛", "Wake Up Dreaming", "Jacky Cheung", "4:15")),
            videos = listOf(video("用餘生去愛 - The Rest Of Time", "4:21", "Jacky Cheung"))
        )
        assertEquals("song1", find(search))
        assertEquals("song1", find(search.copy(picked = SAYS_NONE)))
        // The video may write the Latin title first.
        val latinFirst = search.copy(what = "video writes the Latin title first", videos = listOf(video("The Rest Of Time - 用餘生去愛", "4:21", "Jacky Cheung")))
        assertEquals("song1", find(latinFirst))
        val ambiguous = listOf(
            search.copy(what = "another album", songs = listOf(search.songs[0], row("用餘生去愛", "Another Album", "Jacky Cheung", "4:15"))),
            search.copy(what = "store has no album", album = ""),
            search.copy(what = "no album anywhere", album = "", songs = listOf(search.songs[0], row("用餘生去愛", "", "Jacky Cheung", "4:15"))),
            search.copy(what = "only Deezer knows a length", lengthMs = null, deezerSeconds = 254),
            search.copy(what = "another edition", editions = listOf("Live at Budokan" to 254_239)),
            search.copy(what = "fan video", videos = listOf(video("用餘生去愛 - The Rest Of Time", "4:21", "Fan"))),
            search.copy(what = "video has no time", videos = listOf(video("用餘生去愛 - The Rest Of Time", "", "Jacky Cheung"))),
            search.copy(what = "video too long", videos = listOf(video("用餘生去愛 - The Rest Of Time", "5:21", "Jacky Cheung"))),
            search.copy(what = "live video", videos = listOf(video("用餘生去愛 - The Rest Of Time (Live)", "4:21", "Jacky Cheung"))),
            search.copy(what = "video names a different Latin song", videos = listOf(video("用餘生去愛 - Another Song", "4:21", "Jacky Cheung"))),
            search.copy(what = "title has a version", title = "The Rest of Time (Instrumental)"),
            search.copy(what = "another video name", videos = listOf(video("別的歌 - The Rest Of Time", "4:21", "Jacky Cheung"))),
            search.copy(what = "another row version", songs = listOf(search.songs[0], row("用餘生去愛 (Live)", "Wake Up Dreaming", "Jacky Cheung", "4:15"))),
            search.copy(what = "two identical candidates", songs = listOf(search.songs[0], search.songs[1], search.songs[1]))
        )
        assertEquals(emptyList<String>(), ambiguous.mapNotNull { case ->
            val actual = find(case)
            "${case.what}: $actual".takeIf { actual != "song0" }
        })
        assertEquals(null, find(search.copy(what = "link has another length", linkMs = 300_000)))
    }

    /** A link that says it's 0:00 long says no length: what opens is what opens for one that gives none. */
    @Test
    fun aLinkOfNoLengthOpensWhatALinkWithoutOneDoes() {
        val cases = (tenth + ninth + plain + eighth + seventh + sixth + fifth + fourth + third + second + first + before).filter { it.linkMs == null }
        assertTrue(cases.size > 100)
        val withoutLength = cases.map(::find)
        assertEquals(withoutLength, cases.map { find(it.copy(linkMs = 0)) })
    }

    @Test
    fun everyInputTheReviewsTriedOpensWhatMainDid() {
        val cases = tenth + ninth + plain + eighth + seventh + sixth + fifth + fourth + third + second + first + before
        val wrong = cases.map { it to find(it) }.filter { (case, found) -> found != case.opens }
            .map { (case, found) -> "${case.what}: ${case.opens}, not $found" + (case.knownWrong?.let { ", where main is wrong: Issue #$it" } ?: "") }
        assertEquals(emptyList<String>(), wrong)
    }

    // Live ver, Live ver. and Live Version at a title's end each say live, in any case. Another word before Version doesn't.
    @Test
    fun liveVerOrVersionAtTheEndSaysLive() {
        val opens = listOf("Fake Song Live ver.", "Fake Song Live ver", "Fake Song Live Version", "Fake Song LIVE VER.", "Fake Song Studio Version").map { title ->
            listOf(
                find(Case(title, null, title = title, songs = listOf(row("偽の歌 (ライブ)"), row("偽の歌")))),
                find(Case("$title plain first", null, title = title, songs = listOf(row("偽の歌"), row("偽の歌 (ライブ)")))),
                find(Case("$title latin", null, title = title, songs = listOf(row("Fake Song (Live)"), row("Fake Song"), row(title))))
            )
        }
        val live = listOf("song0", "song1", "song2")
        assertEquals(listOf(live, live, live, live, listOf("song1", "song0", "song2")), opens)
    }

    @Test
    fun thePickerCannotChooseALiveRecordingWhenSameNamedRowsAreAmbiguous() {
        val case = Case("ambiguous studio and live", null, album = "",
            songs = listOf(row("偽の歌"), row("偽の歌", "Live at Budokan")), picked = 1)
        assertEquals(null, find(case))
    }

    @Test
    fun anArtistTeaserOrOtherLanguageDoesNotDisplaceIdenticalSongRows() {
        val rows = listOf(row("偽の歌"), row("偽の歌"))
        for (label in listOf("Teaser", "English Version", "THE FIRST TAKE")) {
            val clip = video("Fake Song ($label)", if (label == "Teaser") "0:30" else "1:30")
            assertEquals(label, "song0", find(Case("same displayed songs", "song0", songs = rows, videos = listOf(clip))))
        }
    }

    /** Apple has the song but gives no length: a first video of another edition still leaves the song's own video to open. */
    @Test
    fun aFirstVideoOfAnotherEditionLeavesTheSongsVideoWhereAppleGivesNoLength() {
        val case = Case("no length at Apple", "video1", lengthMs = 0, videos = listOf(video("Fake Song (English Version)"), video("Fake Song")))
        assertEquals("video1", find(case))
    }

    /** THE FIRST TAKE's video is the song only where the link names that take, in brackets or not. */
    @Test
    fun theFirstTakesVideoIsTheSongOnlyWhereTheLinkNamesIt() {
        assertEquals("video0", find(Case("first take named", "video0", title = "Fake Song From THE FIRST TAKE", videos = listOf(video("Fake Song (From THE FIRST TAKE)")))))
        assertEquals(null, find(Case("first take not named", null, videos = listOf(video("Fake Song (THE FIRST TAKE)")))))
    }

    @Test
    fun anAmbiguousSongCannotFallThroughToAShortTeaser() {
        val case = Case("ambiguous songs and teaser", null, album = "",
            songs = listOf(row("偽の歌"), row("偽の歌", "Another Album")), videos = listOf(video("Fake Song (Teaser)", "0:30")))
        assertEquals(null, find(case))
    }

    @Test
    fun duplicateSongsOutsideTheKnownLengthDoNotHideTheMatchingVideo() {
        val case = Case("off-length duplicates", null, title = "Kokoro",
            songs = listOf(row("Tokyo", "Karaoke Picks", length = "3:00"), row("Tokyo", length = "0:30")),
            videos = listOf(video("Chijimu (Official Video)", "1:34", "偽バンド"), video("Kokoro", "1:32", "偽バンド")),
            chooses = { rows -> rows.indexOfFirst { it.startsWith("Kokoro |") }.takeIf { it >= 0 } })
        assertEquals("video1", find(case))
    }

    /**
     * Where a row of the song's name runs another length, a video opens only as long as the link and named as the song,
     * and the artist's own video named otherwise isn't offered. Another band's row says nothing about the song's length.
     */
    @Test
    fun aRowOfAnotherLengthLeavesOnlyANamedVideoAsLongAsTheLink() {
        val link = Case("row of another length", null, linkMs = 90_000)
        assertEquals("no length", null, find(link.copy(songs = listOf(row("Fake Song", length = "4:00"), row("Fake Song (Live)")), videos = listOf(video("Fake Song", "")))))
        assertEquals("named with the artist", "video0",
            find(link.copy(songs = listOf(row("Fake Song", length = "4:00")), videos = listOf(video("Fake Band - Fake Song", channel = "Someone")))))
        val live = Case("live edition", null, lengthMs = 240_000, linkMs = 240_000, album = "Live at Budokan", editions = listOf("Fake Album" to 210_000))
        assertEquals("named otherwise", emptyList<String>(),
            offered(live.copy(songs = listOf(row("偽の歌 Pt.2", length = "3:30")), videos = listOf(video("Something Else", "4:00")))))
        assertEquals("another band's row", listOf("偽の歌"), offered(live.copy(
            songs = listOf(row("偽の歌", artist = "Other Band", length = "3:30"), row("偽の歌", length = "4:00")), videos = listOf(video("偽の歌", "4:00")))))
        // The Japanese name's row is as long as another edition: the artist's own video named before a tilde is offered, another's isn't.
        val edition = Case("another edition's length", null, linkMs = 90_000, editions = listOf("Other Album" to 240_000), japan = japanese("偽の歌"),
            songs = listOf(row("偽の歌", length = "4:00")))
        assertEquals("own video", listOf("Fake Song～Something"), offered(edition.copy(videos = listOf(video("Fake Song～Something")))))
        assertEquals("someone's video", emptyList<String>(), offered(edition.copy(videos = listOf(video("Fake Song～Something", channel = "Someone")))))
    }

    @Test
    fun aNamedVideoIsOfferedBeforeAnUnrelatedVideo() {
        val case = Case("known video before picker", null, title = "Kokoro",
            songs = listOf(row("Tokyo", "Karaoke Picks", length = "3:00"), row("Tokyo", length = "0:30")),
            videos = listOf(video("Chijimu (Official Video)", "1:34", "偽バンド"), video("Kokoro", "1:32", "偽バンド")), picked = 0)
        assertEquals("video1", find(case))
    }

    @Test
    fun aKnownPartAndSourceAlbumDistinguishRows() {
        val case = Case("part and album", null, title = "Fake Song Pt.2", japan = japanese("偽の歌 Pt.2"),
            songs = listOf(row("偽の歌 Part 2"), row("偽の歌 Part 2", "Live Best")))
        assertEquals("song0", find(case))
    }

    @Test
    fun aLinkedLengthCanChooseTheLiveAlbumWithinTheSearchResults() {
        val liveLink = tenth.single { it.what == "2 two editions" }
        val result = found(liveLink) { urls ->
            assertEquals(1, urls.size)
            assertTrue(urls.single().contains("music.youtube.com"))
        }
        assertEquals("song0", result.id)
    }

    @Test
    fun aLiveTagByItselfDoesNotMakeAnotherTitleTheLiveRecording() {
        assertEquals(null, find(Case(
            "unrelated live title", null, title = "Fake Song: Live",
            songs = listOf(row("偽の歌"), row("別の歌 (ライブ)"))
        )))
    }

    @Test
    fun thePickerCannotUseAnotherSongOrPartAsPartTwo() {
        val songs = listOf(row("Fake Song Pt. 1"), row("偽の歌"), row("別の歌 Pt. 2"))
        for (selected in songs.indices) {
            val result = found(Case("not part two", null, title = "Fake Song, Pt. 2", songs = songs, picked = selected))
            assertEquals(null, result.id)
            assertEquals(false, result.asked)
        }
    }

    // A picked video can name the part in one half of its title, and a picked song on its album.
    @Test
    fun aPickedPartCanBeNamedInAVideosHalfOrASongsAlbum() {
        val title = "Fake Song, Pt. 2"
        assertEquals(listOf("video0", "song0", "song0"), listOf(
            find(Case("video half", null, title = title, videos = listOf(video("Other Band - Fake Song Pt. 2")), picked = 0)),
            find(Case("album", null, title = title, songs = listOf(row("Fake Song", "Fake Song (Part 2)")), picked = 0)),
            find(Case("album without brackets", null, title = title, songs = listOf(row("Fake Song", "Fake Song Pt. 2")), picked = 0))
        ))
    }

    @Test
    fun aVideoWithTheSamePartNumberInAnotherScriptStillNeedsTheSongName() {
        val result = found(Case(
            "part two of another video", null, title = "Fake Song, Pt. 2",
            videos = listOf(video("別の歌 Pt. 2", channel = "Other Band")), picked = 0
        ))
        assertEquals(null, result.id)
        assertEquals(false, result.asked)
    }

    @Test
    fun aTranslatedTitleCannotReplaceThePartsNumber() {
        assertEquals(null, find(Case(
            "translated as part one", null, title = "Fake Song, Pt. 2", japan = japanese("偽の歌 Pt. 1"),
            songs = listOf(row("偽の歌 Pt. 1"), row("偽の歌")), picked = SAYS_NONE
        )))
    }

    @Test
    fun aTranslatedPartCanUseARomanNumeral() {
        assertEquals("song1", find(Case(
            "part two in Roman numerals", "song1", title = "Fake Song, Pt. 2", japan = japanese("偽の歌 Part 2"),
            songs = listOf(row("偽の歌 Ⅲ"), row("偽の歌 Ⅱ"))
        )))
        assertEquals("song0", find(Case(
            "Roman numeral written with Pt.", "song0", title = "Fake Song Pt.2", songs = listOf(row("Fake Song Pt.Ⅱ")), picked = 0
        )))
    }

    /** Issue #1302: the first and the last Roman numeral, in either case, are a part's number; one run into the name isn't. */
    @Test
    fun everyRomanNumeralNamesItsPart() {
        for ((number, numerals) in listOf("1" to listOf("Ⅰ", "ⅰ"), "12" to listOf("Ⅻ", "ⅻ"))) for (numeral in numerals) {
            assertEquals(numeral, "song1", find(Case(
                "part $number in Roman numerals", "song1", title = "Fake Song, Pt. $number", japan = japanese("偽の歌 Part $number"),
                songs = listOf(row("偽の歌 Ⅲ"), row("偽の歌 $numeral"))
            )))
            assertEquals(numeral, "song0", find(Case(
                "picked part $number", "song0", title = "Fake Song Pt.$number", songs = listOf(row("Fake Song Pt.$numeral")), picked = 0
            )))
        }
        // Ⅼ is fifty, not a clock's numeral: no part's number.
        for (numeral in listOf("Ⅼ", "ⅼ")) {
            assertEquals(numeral, null, find(Case("part fifty", null, title = "Fake Song Pt.50", songs = listOf(row("Fake Song Pt.$numeral")), picked = 0)))
        }
        // In brackets it's the part too, but not a numeral that ends the name itself.
        val part = Case("part two in brackets", "song1", title = "Fake Song, Pt. 2", japan = japanese("偽の歌 Part 2"))
        assertEquals("bracket", "song1", find(part.copy(songs = listOf(row("偽の歌 Ⅲ"), row("偽の歌(Ⅱ)")))))
        assertEquals("space and bracket", "song0", find(part.copy(songs = listOf(row("偽の歌 (Ⅱ)")))))
        assertEquals("run in", null, find(part.copy(songs = listOf(row("偽の歌Ⅱ")))))
    }

    /** Issue #1302: a part's number may end in 0 or 9, and its label may follow the name after a mark instead of a space. */
    @Test
    fun aPartsNumberCanEndInAnyDigit() {
        for ((number, numeral) in listOf("9" to "Ⅸ", "10" to "Ⅹ")) {
            assertEquals(number, "song0", find(Case(
                "picked part $number", "song0", title = "Fake Song Pt.$number", songs = listOf(row("Fake Song Pt.$numeral")), picked = 0
            )))
        }
        assertEquals("label after a middle dot", "song1", find(Case(
            "label after a middle dot", "song1", title = "Fake Song, Pt. 2", japan = japanese("偽の歌・Part 2"), songs = listOf(row("偽の歌 Ⅲ"), row("偽の歌 Ⅱ"))
        )))
        // A title cut off after the number, as a share's text can be: the colon isn't part of it.
        assertEquals("colon after the number", "song0", find(Case(
            "colon after the number", "song0", title = "Fake Song Pt.2:", songs = listOf(row("Fake Song Pt.2")), picked = 0
        )))
    }

    // A length column that can't be read says nothing, so it is no reason to pass a row over for one that is far off.
    @Test
    fun aRowWhoseLengthCannotBeReadBeatsOneFarOff() {
        assertEquals("song1", find(Case("unread length", null, songs = listOf(row("Fake Song", length = "4:00"), row("Fake Song", length = "x:30")))))
        // Four parts are no length either, though each is a number.
        assertEquals("song1", find(Case("four parts", null, songs = listOf(row("Fake Song", length = "4:00"), row("Fake Song", length = "1:00:00:00")))))
    }

    // A title that names its part is explicit, so the link's length is no reason to open a live take of it, as it is
    // for a plain title. With Apple's take 30 s off the link, neither row is sure.
    @Test
    fun theLinksLengthPicksNoLiveTakeOfANamedPart() {
        val opens = listOf("Fake Song", "Fake Song Pt. 2").map { title ->
            find(Case(title, null, title = title, lengthMs = 210_000, linkMs = 240_000,
                songs = listOf(row(title, length = "3:30"), row("$title (Live)", "Live at Budokan", length = "4:00"))))
        }
        assertEquals(listOf("song1", null), opens)
    }

    // The link's length names one of Apple's editions when it has two. One Apple lists without a length, here a live
    // album's, is still the other: the studio edition, as long as the link, names the studio row, timed or not. With the
    // studio edition alone, the live row isn't the song.
    @Test
    fun anEditionWithoutALengthIsStillAnotherEdition() {
        val rows = listOf(row("偽の歌 (ライブ)", length = "3:30"), row("偽の歌", length = "3:30"))
        val opens = listOf(listOf("Live at Budokan" to 0L), listOf("Live at Budokan" to 240_000L), emptyList()).map { editions ->
            find(Case("live edition $editions", null, lengthMs = 210_000, linkMs = 210_000, editions = editions, songs = rows))
        }
        assertEquals(listOf("song1", "song1", "song1"), opens)
    }

    /** A row with no length opens for the linked edition only where its take fits it: live for a live one, studio for a studio one. */
    @Test
    fun aRowWithNoLengthOpensOnlyForTheEditionItsTakeFits() {
        val rows = listOf(row("Fake Song", "Live at Budokan", length = ""), row("Fake Song", length = ""))
        val live = Case("live edition", "song0", lengthMs = 240_000, linkMs = 240_000, album = "Live at Budokan", editions = listOf("Fake Album" to 210_000), songs = rows)
        assertEquals("song0", find(live))
        val studio = Case("studio edition", "song1", lengthMs = 210_000, linkMs = 210_000, editions = listOf("Live at Budokan" to 240_000), songs = rows)
        assertEquals("song1", find(studio))
        val kanji = studio.copy(japan = japanese("偽の歌"), songs = listOf(row("偽の歌", "Live at Budokan", length = ""), row("偽の歌", length = "4:00")))
        assertEquals(null, find(kanji))
    }

    // A title that is only its part, as Part 2, has no name to hold the row's part to.
    @Test
    fun aPartWithNoNameIsNoPartToPick() {
        assertEquals(null, find(Case("part alone", null, title = "Part 2", songs = listOf(row("Pt. 2")), picked = 0)))
    }

    // Apple's take is 1:30. A row named only in another script is the song up to 3 s off it.
    @Test
    fun aRowOnlyInAnotherScriptIsTheSongUpToThreeSecondsOff() {
        val lengths = listOf("1:33" to "song0", "1:34" to null, "1:27" to "song0", "1:26" to null)
        assertEquals(lengths.map { it.second }, lengths.map { (length) ->
            find(Case("another script $length", null, songs = listOf(row("偽の歌", length = length))))
        })
    }

    @Test
    fun aTranslatedPartKeepsItsNumberAtEachEndOfTheNumeralRanges() {
        for ((part, localized) in listOf(1 to "Ⅰ", 12 to "Ⅻ", 1 to "ⅰ", 12 to "ⅻ", 10 to "Ⅹ")) {
            val case = Case(
                "part $part written $localized", "song1", title = "Fake Song, Pt. $part", japan = japanese("偽の歌 Part $part"),
                songs = listOf(row("偽の歌 Ⅲ"), row("偽の歌 $localized"))
            )
            assertEquals(case.what, case.main, find(case))
        }
        for (outside in listOf("Ⅼ", "ⅼ")) {
            val case = Case(
                "the translated title ends with $outside", null, title = "Fake Song, Pt. 50", japan = japanese("偽の歌 Part 50"),
                songs = listOf(row("偽の歌 Ⅲ"), row("偽の歌 $outside"))
            )
            assertEquals(case.what, null, find(case))
        }
        val punctuation = Case(
            "a colon after Part is not a number", "song0", title = "Fake Song Part:", japan = japanese("偽の歌 Part"),
            songs = listOf(row("偽の歌 Part"))
        )
        assertEquals(punctuation.what, punctuation.main, find(punctuation))
    }

    @Test
    fun discoNotesOnSongsAlbumsAndVideosNeedLinkEvidenceInEveryPickerMode() {
        val title = "Fake Song (DISCOバージョン)"
        val fixtures = listOf(
            Case("track note", "song0", lengthMs = 447_000, japan = japanese(title), songs = listOf(row(title, length = "7:27"))),
            Case("album note", "song0", songs = listOf(row("Fake Song", "Album (Disco Ver.)", length = "7:27"))),
            Case("video note", "video0", videos = listOf(video("Fake Song (ディスコ版)", "7:27")))
        )
        for (case in fixtures) {
            for (picked in listOf(null, 0, SAYS_NONE)) {
                assertEquals(case.what, null, find(case.copy(picked = picked)))
                assertEquals(case.what, null, find(case.copy(linkMs = 281_200, picked = picked)))
                assertEquals(case.what, case.main, find(case.copy(linkMs = 447_000, picked = picked)))
            }
        }
    }

    // A song's album is read for a disco note even when the row runs as long as Apple's take. Only a video's second
    // column, its views, isn't an album.
    @Test
    fun thePickerReadsADiscoNoteOnASongsAlbumAtAnyLength() {
        val rows = listOf(listOf(row("Fake Song", "Album (Disco Ver.)")), listOf(row("偽の歌", "Album (Disco Ver.)")))
        assertEquals(listOf(null, null), rows.map { find(Case("album note", null, songs = it, picked = 0)) })
    }

    @Test
    fun theRecordingChecksKeepKnownTitlesAndRequireAnActualLiveLabel() {
        val cases = listOf(
            Case("part named on album", "song0", title = "Fake Song (Part 2)", songs = listOf(row("Fake Song", "Fake Song (Part 2)"))),
            Case("part in video with artist and video label", "video0", title = "Fake Song, Pt. 2",
                videos = listOf(video("Fake Band - Fake Song, Pt. 2 (Official Video)"))),
            Case("the previous Apple track has the alias", "song0", lengthMs = 210_000, linkMs = 270_000,
                editions = listOf("Live at Budokan" to 270_000), japan = japanese("偽の歌"), lookupId = 7,
                songs = listOf(row("偽の歌", length = ""))),
            Case("alias has two takes", "song1", lengthMs = 210_000, linkMs = 240_000,
                editions = listOf("Live at Budokan" to 240_000), japan = japanese("偽の歌"), songs = listOf(
                    row("偽の歌", length = "3:30"), row("偽の歌 (ライブ)", "Live at Budokan", length = "4:00")
                )),
            Case("alias has live title on non-live album", "song1", lengthMs = 210_000, linkMs = 240_000,
                editions = listOf("Live at Budokan" to 240_000), japan = japanese("偽の歌"), songs = listOf(
                    row("偽の歌", length = "3:30"), row("偽の歌 (ライブ)", "Greatest Hits", length = "4:00")
                )),
            Case("unrelated pair", "song0", lengthMs = 240_000, linkMs = 300_000,
                editions = listOf("Fake Album" to 300_000), songs = listOf(
                    row("偽の歌", length = "5:00"), row("別の歌", length = "4:00"), row("別の歌 (ライブ)", length = "5:00")
                )),
            Case("live is in the album name", "song1", title = "Fake Song: Live", songs = listOf(
                row("偽の歌", "Long Live Fake Band"), row("偽の歌 (ライブ)", "Concert")
            ))
        )
        assertEquals(emptyList<String>(), cases.mapNotNull { case ->
            val actual = find(case)
            "${case.what}: $actual, expected ${case.main}".takeIf { actual != case.main }
        })
    }

    @Test
    fun theTimeAndTheAlbumPartAloneCannotNameARecording() {
        val remix = Case("same-length remix", "song0", lengthMs = 210_000, linkMs = 240_000,
            editions = listOf("Another Album" to 240_000), japan = japanese("偽の歌"), songs = listOf(
                row("偽の歌", length = "3:30"), row("偽の歌 (Remix)", length = "4:00")
            ))
        val unrelatedAlbum = Case("album number", null, title = "Fake Song (Part 2)",
            songs = listOf(row("Fake Song", "Unrelated Album (Part 2)")), picked = 0)
        // The album-length match is a remix and the named studio row is the 3:30 edition, not the linked 4:00 one.
        assertEquals(listOf(null, null), listOf(find(remix), find(unrelatedAlbum)))
        assertEquals(false, found(unrelatedAlbum).asked)
    }

    @Test
    fun aLiveAlbumDoesNotMakeARemixTheLinkedLiveTake() {
        val live = Case("live-album takes", "song0", lengthMs = 210_000, linkMs = 240_000,
            editions = listOf("Live at Budokan" to 240_000), japan = japanese("偽の歌"))
        fun withAlternate(title: String) = find(live.copy(songs = listOf(
            row("偽の歌", length = "3:30"), row(title, "Live at Budokan", length = "4:00")
        )))
        assertEquals(listOf(null, null, "song1"), listOf(
            withAlternate("偽の歌 (Remix)"), withAlternate("偽の歌 (リミックス)"), withAlternate("偽の歌 (feat. Piano Man)")
        ))
    }

    @Test
    fun aLinkedCatalogLengthDoesNotClearTheDiscoNote() {
        val source = Case("live length from Apple", "song0", lengthMs = 210_000, linkMs = 237_000,
            editions = listOf("Live at Budokan" to 240_000), japan = japanese("偽の歌"))
        val named = row("偽の歌", length = "3:30")
        fun alternate(album: String) = row("偽の歌 (feat. Piano Man)", album, length = "4:03")
        assertEquals("song1", find(source.copy(songs = listOf(named, alternate("Live at Budokan")))))
        assertEquals(null, find(source.copy(songs = listOf(named, alternate("Live at Budokan (Disco Version)")))))
    }

    @Test
    fun aRerecordedLiveAlbumCannotReplaceTheNamedSong() {
        val live = Case("rerecorded live album", "song0", lengthMs = 210_000, linkMs = 240_000,
            editions = listOf("Live at Budokan" to 240_000), japan = japanese("偽の歌"), songs = listOf(
                row("偽の歌", length = "3:30"), row("偽の歌 (ライブ)", "Live at Budokan From THE FIRST TAKE", length = "4:00")
            ))
        assertEquals(null, find(live))
    }

    @Test
    fun aNamedRemixCannotTakeThePlaceOfTheLinkedLiveRecording() {
        assertEquals("song0", find(Case("named live remix", "song0", linkMs = 240_000, songs = listOf(
            row("Fake Song", length = "3:30"), row("Fake Song (Remix) - Live Version", "Live at Budokan", length = "4:00")
        ))))
    }

    // A plain title's studio row up to 8 s off the 4:00 link is still the song; past that, the live take as long as the
    // link is.
    @Test
    fun aPlainTitlesStudioRowStaysTheSongUpToEightSecondsOffTheLink() {
        val studio = listOf("4:08" to "song0", "4:09" to "song1", "3:52" to "song0", "3:51" to "song1")
        assertEquals(studio.map { it.second }, studio.map { (length) ->
            find(Case("studio $length", null, lengthMs = null, linkMs = 240_000, songs = listOf(
                row("Fake Song", length = length), row("Fake Song (Live)", "Live at Budokan", length = "4:00")
            )))
        })
    }

    // Rows of the same name in Japan's script, one on a live album and one on a compilation named "Live Best": a plain
    // title is the compilation's studio row, in either order, and a live title or a link from the live album the live row.
    @Test
    fun aStudioRowBesideALiveRowOfTheSameNameIsAPlainTitlesSong() {
        val live = "Live at Budokan"
        val orders = listOf(listOf(row("偽の歌", live), row("偽の歌", "Live Best")), listOf(row("偽の歌", "Live Best"), row("偽の歌", live)))
        val opens = orders.map { songs -> listOf(
            find(Case("plain", null, songs = songs, japan = japanese("偽の歌"))),
            find(Case("subtitled", null, title = "Fake Song (Piano Man)", songs = songs, japan = japanese("偽の歌"))),
            find(Case("live title", null, title = "Fake Song (Live)", songs = songs, japan = japanese("偽の歌"))),
            find(Case("live album", null, album = live, songs = songs, japan = japanese("偽の歌")))
        ) }
        assertEquals(listOf(listOf("song1", "song1", "song0", "song0"), listOf("song0", "song0", "song1", "song1")), opens)
    }

    // Apple's song is the studio take, as long as the link, and has a live edition on "Live at Budokan". The row it names
    // is that live album's, so the other row of its name, as long as the link, opens instead: when its notes can be read.
    @Test
    fun anotherRowOfTheSongsNameOpensAtTheLinksLengthOnlyWhenItsNotesCanBeRead() {
        val opens = listOf("偽の歌 (Mono)", "偽の歌 (Live]", "偽の歌 (Mono)\u0085\u001F (Live)").map { other ->
            find(Case(other, null, lengthMs = 210_000, linkMs = 210_000, editions = listOf("Live at Budokan" to 240_000), japan = japanese("偽の歌"),
                songs = listOf(row("偽の歌", "Live at Budokan", length = "4:00"), row(other, length = "3:30"))))
        }
        assertEquals(listOf("song1", null, null), opens)
    }

    // Apple's song is the live take on "Live at Budokan", as long as the link, with a studio edition. The other row of the
    // song's name, at the live length, doesn't open when its notes say studio or can't be read, for a plain or a live title.
    @Test
    fun aRowAtTheLiveEditionsLengthOpensOnlyWhenItsNotesSayLive() {
        val live = Case("", null, lengthMs = 240_000, linkMs = 240_000, album = "Live at Budokan", editions = listOf("Fake Album" to 210_000),
            japan = japanese("偽の歌"))
        fun opens(other: String, title: String = "Fake Song") =
            find(live.copy(what = other, title = title, songs = listOf(row("偽の歌", length = "3:30"), row(other, length = "4:00"))))
        assertEquals(listOf(null, null, null),
            listOf(opens("偽の歌 (Mono)"), opens("偽の歌 (Mono)\u0085\u001F (2012 Remaster)"), opens("偽の歌 (Mono)", title = "Fake Song (Live)")))
    }

    @Test
    fun takeNotesKeepTheRemasterAndRejectARemixAfterAGuestCredit() {
        val remaster = Case("studio remaster", "song1", lengthMs = 240_000, linkMs = 210_000, album = "Live at Budokan",
            editions = listOf("Fake Album" to 210_000), songs = listOf(
                row("偽の歌 (ライブ)", "Live at Budokan", length = "4:00"), row("偽の歌 (2012 Remaster)", length = "3:30")
            ))
        val guest = Case("remix after guest credit", "song0", linkMs = 240_000, songs = listOf(
            row("Fake Song", length = "3:30"), row("Fake Song ft. Guest - Remix - Live Version", "Live at Budokan", length = "4:00")
        ))
        assertEquals(listOf("song1", "song0"), listOf(find(remaster), find(guest)))
    }

    // The link is as long as the second row, a take of the same title: it opens when its notes say live, on a live
    // album, or say nothing on a studio one. A dash only parts notes with a space on each side, and a word after the
    // notes, as after a line break, is no note.
    @Test
    fun eachNoteOfALinkedTakeIsReadOnItsOwn() {
        fun opens(take: String, album: String) = find(Case("take $take", null, linkMs = 240_000, songs = listOf(
            row("Fake Song", length = "3:30"), row(take, album, length = "4:00")
        )))
        val live = "Live at Budokan"
        val studio = "Fake Album"
        val takes = listOf(
            Triple("Fake Song (2012 Remaster)(Live)", live, "song1"),
            Triple("Fake Song (2012 Remaster)(Live)", studio, "song0"),
            Triple("Fake Song (Live)", studio, null),
            Triple("Fake Song - Live- 2012 Remaster - Mono", live, "song0"),
            Triple("Fake Song - Live -2012 Remaster - Mono", live, "song0"),
            Triple("Fake Song - Live - 2012 Remaster - Mono", live, "song1"),
            Triple("Fake Song (Mono) - Live", live, "song1"),
            Triple("Fake Song (Mono)", studio, "song1"),
            Triple("Fake Song (2012 Remaster)", studio, "song1"),
            Triple("Fake Song (Remastered 2012) - Live", live, "song1"),
            Triple("Fake Song (Remaster Live) - Live", live, null),
            Triple("Fake Song\n- Live (Mono)", live, "song1"),
            Triple("Fake Song\n- Live (Mono) Tour", live, "song0"),
            // A guest's name may have a dash in it, glued on one side; one with a space on each side parts notes.
            Triple("Fake Song - Live (feat. Guest- Two)", live, "song1"),
            Triple("Fake Song - Live (feat. Guest -Two)", live, "song1"),
            Triple("Fake Song - Live (feat. Guest - Two)", live, null),
            // A line break at the very end, that trimming leaves, is no note.
            Triple("Fake Song (Live)\u0085", live, "song1")
        )
        assertEquals(takes.map { it.third }, takes.map { (take, album) -> opens(take, album) })
    }

    @Test
    fun theNamesTheReviewsTriedReadAsMainReadThemOrBetter() {
        // The first review, 3: a sign is no letter, and 4: many songs in one, with a word run on.
        assertEquals(true, SongNames.same("Fake Song™", "Fake Song"))
        assertEquals(false, SongNames.same("№1", "No 1"))
        assertEquals(false, SongNames.same("36℃", "36C"))
        for (title in listOf("ディズニーメドレー", "ヒットメドレー2020", "메들리곡")) {
            assertEquals(title, true, SongNames.manySongs(MusicMetadata(title, "Fake Band")))
        }
    }

    /**
     * A song looked for in the matrix: its [title], its name in Japan's store, the [version] it is, its name in
     * another script [base], and the same name spelled otherwise, [alt]. One only [spelled] otherwise is looked for
     * with fewer videos, as the rows are what's new. Its [artist] is named so in Japan's store and on the rows and
     * videos; Apple has its other [editions] of the same name too, and its live rows are [liveLength] long; and the
     * rows of [others] are looked for with it alone.
     */
    private class Song(
        val key: String,
        val title: String,
        val japan: String?,
        val version: String,
        val base: String,
        val alt: String,
        val spelled: Boolean = false,
        val artist: String = "Fake Band",
        val editions: List<Pair<String, Long>> = emptyList(),
        val liveLength: String = "1:30",
        val others: List<Kind> = emptyList()
    )

    /** A row or video of the matrix: its name, the version it is ([OTHER] for another song), its album, length and channel. */
    private class Kind(val key: String, val name: String, val version: String, val album: String = "Fake Album", val length: String = LENGTH, val channel: String = "Fake Band") {
        companion object {
            /** How long a row or video is, unless it says otherwise, as the song's own recording is. */
            const val LENGTH = "1:30"
        }
    }

    private val songsOfTheMatrix = listOf(
        Song("plain", "Fake Song", null, "", "偽の歌", "にせのうた"),
        Song("japan", "Fake Song", "偽の歌", "", "偽の歌", "にせのうた"),
        Song("single", "Love Song (Single Version)", null, "single", "偽の歌", "にせのうた"),
        Song("speedup", "Fake Song (Speed-Up Version)", null, "speed up", "偽の歌", "にせのうた"),
        Song("ballad", "Fake Song (Ballad Version)", null, "ballad", "偽の歌", "にせのうた"),
        Song("brain", "Brain", "脳", "", "脳", "のう"),
        Song("sakura", "Sakura", "さくら", "", "さくら", "サクラ"),
        // Its tag says "live", but it's no version: a song from a film.
        Song("theme", "Sakura (Theme from Live Forever)", "さくら", "", "さくら", "サクラ"),
        Song("alive", "Alive", null, "", "アライヴ", "アライブ"),
        // The ninth review's: a version in the song's tag, said otherwise by the rows, and a subtitle.
        Song("live", "Fake Song (Live)", null, "live", "偽の歌", "にせのうた"),
        Song("envivo", "Fake Song (En Vivo)", null, "live", "偽の歌", "にせのうた"),
        Song("pianoman", "Fake Song (Piano Man)", "偽の歌", "", "偽の歌", "にせのうた"),
        // The tenth review's: a version or a part said without brackets, the artist in another script, and two
        // editions at Apple, a live album's as long as the live rows, and the studio's.
        Song("livever", "Fake Song Live ver.", null, "live", "偽の歌", "にせのうた"),
        Song("colon", "Fake Song: Live", null, "live", "偽の歌", "にせのうた"),
        Song("guillemets", "Fake Song «Live»", null, "live", "偽の歌", "にせのうた"),
        Song("part2", "Fake Song, Pt. 2", "偽の歌 Pt.2", "", "偽の歌 Pt.2", "偽の歌 Part 2", others = listOf(Kind("part1", "偽の歌", OTHER))),
        Song("jpartist", "Fake Song", "偽の歌", "", "偽の歌", "にせのうた", artist = "偽バンド"),
        Song("editions", "Fake Song", "偽の歌", "", "偽の歌", "にせのうた", editions = listOf("Live at Budokan" to 240_000), liveLength = "4:00")
    ) + listOf(
        // The eighth review's: one song written otherwise, by romaji, a stroke, a translation, kana for kanji, a numeral,
        // & for と, Part for Pt, じ for ぢ, a repeat mark, a loanword, Hangul.
        Song("ryusei", "Ryuusei", null, "", "Ryūsei", "Shooting Star", spelled = true),
        Song("toukyou", "Toukyou", "東京", "", "Tōkyō", "とうきょう", spelled = true),
        Song("soren", "Soeren", null, "", "Søren", "Soren", spelled = true),
        Song("asu", "Asu no Uta", "明日の歌", "", "あすの歌", "Tomorrow Song", spelled = true),
        Song("months", "Sankagetsu", "三ヶ月", "", "3ヶ月", "Three Months", spelled = true),
        Song("kimiboku", "Kimi to Boku", "君と僕", "", "君&僕", "You and Me", spelled = true),
        Song("part", "Fake Song Pt.2", "偽の歌 Pt.2", "", "偽の歌 Part 2", "偽の歌 Ⅱ", spelled = true),
        Song("chijimu", "Chijimu", "ちぢむ", "", "ちじむ", "チヂム", spelled = true),
        Song("kokoro", "Kokoro", "こころ", "", "こゝろ", "ココロ", spelled = true),
        Song("ballade", "Ballade", null, "", "バラード", "Ballade", spelled = true),
        Song("lovedrive", "Love Drive", null, "", "러브드라이브", "ラブドライブ", spelled = true),
        Song("alivekr", "Alive", null, "", "얼라이브", "アライヴ", spelled = true)
    )

    private fun rowsOf(song: Song): List<Kind> = listOf(
        Kind("fit", song.base, ""),
        Kind("alt", song.alt, ""),
        Kind("single", "${song.base} (シングル・バージョン)", "single"),
        Kind("best", song.base, "", album = "Live Best"),
        Kind("budokan", song.base, "live", album = "Live at Budokan"),
        Kind("live", "${song.base} (ライヴ)", "live"),
        Kind("livejp", "${song.base} (ライブ)", "live"),
        Kind("short", "${song.base} (ショートバージョン)", "short"),
        Kind("speedup", "${song.base} (スピードアップバージョン)", "speed up"),
        Kind("ballad", "${song.base} (バラードバージョン)", "ballad"),
        // Tags in Latin letters that are no version word.
        Kind("tvedit", "${song.base} (TV Edit)", "tv edit"),
        Kind("shortlatin", "${song.base} (Short)", "short"),
        Kind("other", "別の歌", OTHER),
        // The eighth review's: what a show has it as, who it's with, a run of marks in Hangul, another song in Cyrillic.
        Kind("tiein", "${song.base} (TVアニメ「ライブ」オープニングテーマ)", ""),
        Kind("tiedash", "${song.base} - TVアニメ「ライブ」エンディングテーマ", ""),
        Kind("with", "${song.base} (with Live Crew)", ""),
        Kind("hangul", "${song.base} (라이브버전)", "live"),
        Kind("cyrillic", "Другая песня", OTHER),
        // In Latin letters past ASCII, which main took for another script.
        Kind("latin", "Fake Søng", if (song.title == "Fake Song") "" else OTHER)
    ) + listOfNotNull(Kind("homophone", "ノー", OTHER).takeIf { song.japan == "脳" }) + song.others + listOf(
        // The ninth review's: a version in Chinese and in Spanish, synonyms, a version word in a tag that names none, a pick's tag.
        Kind("chinese", "${song.base} (现场版)", "live"),
        Kind("envivo", "${song.base} (En Vivo)", "live"),
        Kind("latinlive", "${song.base} (Live)", "live"),
        Kind("acoustic", "${song.base} (Acoustic)", "acoustic"),
        Kind("offvocal", "${song.base} (Off Vocal)", "instrumental"),
        Kind("prod", "${song.base} (prod. Live Crew)", ""),
        Kind("subs", "${song.base} [English Subtitles]", ""),
        Kind("mv", "${song.base} (アニメMV)", ""),
        Kind("reprise", "${song.base} (Reprise)", "reprise")
    ).takeIf { !song.spelled }.orEmpty()

    private fun videosOf(song: Song): List<Kind?> = listOf(
        null,
        Kind("own", song.title, song.version),
        Kind("teaser", "${song.title} (Teaser)", "teaser", length = "0:30"),
        Kind("english", "${song.title} (English Version)", "english"),
        Kind("firsttake", "${song.title} (THE FIRST TAKE)", "first take")
    ).take(if (song.spelled) 2 else 5)

    /** Whether a row or video of [kind] is [song]: the same version, or the plain one of its single. */
    private fun isIt(kind: Kind, song: Song) = kind.version != OTHER && (kind.version == song.version || kind.version == "" && song.version == "single")

    /**
     * Every song of the matrix, with no rows, one or two, each of every kind, with one video of each kind or none, in each
     * of [MODES]: no [regressions] against what main opened, [MATRIX], written by this test on main
     * (see [onMain]). So main's right row never gives way to a wrong one or to nothing; how each cell is judged (see
     * [isIt]), main against now, is only counted, for the PR that changes what opens.
     */
    @Test
    fun everyCellOfTheMatrixOpensWhatMainDid() {
        assumeFalse("Not in a mutation run", mutationRun)
        val opened = mutableListOf<String>()
        val main = if (onMain) emptyMap() else stored(MATRIX)
        val worse = mutableListOf<String>()
        val counts = sortedMapOf<String, Int>()
        val rightLosses = mutableListOf<String>()
        val drawn = matrixCells().filterIndexed { index, (song) -> index % every == 0 && (only.isEmpty() || song.key in only) }
        assertEquals("Songs -PmatcherSongs names that the matrix doesn't have", emptySet<String>(), only - songsOfTheMatrix.map { it.key }.toSet())
        assertTrue("No cell of the matrix drawn", drawn.isNotEmpty())
        val searched = drawn.inParallel { (song, cell) -> matrixModes(song, cell).map(::found) }
        for ((at, results) in drawn.zip(searched)) {
            val (song, cell) = at
            val (first, second, video) = cell
            val rows = listOfNotNull(first, second)
            val key = cellKey(song, cell)
            opened += "$key\t${results.joinToString(" ") { it.id ?: "-" }}"
            if (onMain) continue
            val was = requireNotNull(main[key]) { key }.map { it.takeIf { id -> id != "-" } }
            fun verdict(id: String?) = when {
                id == null -> NOTHING
                isIt(if (id.startsWith("video")) requireNotNull(video) else rows[id.removePrefix("song").toInt()], song) -> RIGHT
                else -> WRONG
            }
            // The matrix has no independent proof for a newly chosen row where main found nothing.
            worse += regressions(key, results, was, ::verdict, requireExistingAnswer = true)
            results.zip(was).forEachIndexed { mode, (now, then) ->
                val (before, after) = verdict(then) to verdict(now.id)
                if (before == RIGHT && after == NOTHING) rightLosses += "$key\t${MODES[mode]}\t$then"
                if (before == RIGHT && after != RIGHT) println("Right result changed: $key, ${MODES[mode]}, $then -> ${now.id}")
                if (before == WRONG && after == WRONG && then != now.id) counts.merge("${MODES[mode]}: different wrong row", 1, Int::plus)
                counts.merge("${MODES[mode]}: $before -> $after", 1, Int::plus)
            }
        }
        written(MATRIX, opened)
        written("matcher-right-losses", rightLosses)
        println("Main -> now, cells:\n" + counts.entries.joinToString("\n"))
        assertEquals("${worse.size} worse: " + worse.take(WORSE_SHOWN).joinToString("\n"), 0, worse.size)
    }

    /** Every cell of the matrix: a song, with no rows, one or two, each of every kind, and one video of each kind or none. */
    private fun matrixCells(): List<Pair<Song, Triple<Kind?, Kind?, Kind?>>> = songsOfTheMatrix.flatMap { song ->
        val kinds = rowsOf(song)
        (kinds + null).flatMap { first -> (kinds + null).flatMap { second -> videosOf(song).map { video -> Triple(first, second, video) } } }
            .filter { (first, second) -> first != null || second == null }
            .map { song to it }
    }

    private fun cellKey(song: Song, cell: Triple<Kind?, Kind?, Kind?>) =
        listOf(song.key, cell.first?.key ?: "-", cell.second?.key ?: "-", cell.third?.key ?: "-").joinToString(" ")

    /** A cell's search in each of [MODES]. */
    private fun matrixModes(song: Song, cell: Triple<Kind?, Kind?, Kind?>): List<Case> {
        val (first, second, video) = cell
        val rows = listOfNotNull(first, second)
        fun length(kind: Kind) = if (kind.version == "live") song.liveLength else kind.length
        fun shownRow(kind: Kind) = row(kind.name, kind.album, song.artist, length(kind))
        fun shownVideo(kind: Kind) = video(kind.name, length(kind), song.artist)
        val right = rows.filter { isIt(it, song) }.map(::shownRow) + listOfNotNull(video).filter { isIt(it, song) }.map(::shownVideo)
        // The link says how long the song's own recording is, as one from Spotify or Apple Music does, so what the
        // matcher does with a length, and with rows of other lengths, is held to main too.
        val case = Case(
            "", null, title = song.title, japan = song.japan?.let { it to song.artist }, editions = song.editions, songs = rows.map(::shownRow),
            videos = listOfNotNull(video).map(::shownVideo), linkMs = lengthMs(if (song.version == "live") song.liveLength else Kind.LENGTH)
        )
        return listOf(
            case, case.copy(chooses = { shown -> shown.indexOfFirst { it in right } }), case.copy(picked = 0),
            case.copy(chooses = { shown -> shown.indexOfFirst { it !in right } }), case.copy(picked = SAYS_NONE), case.copy(picked = 0, slow = true),
            alone(case)
        )
    }

    /**
     * A few of the matrix's cells and of the made-up searches, in every one of [MODES], open what this branch opened,
     * [SNAPSHOT]: the matrix and the searches above judge a change against main, but skip PIT's runs, so here a change
     * PIT makes to what opens is caught. A change to the matcher that changes what opens writes it again, with
     * [writeSnapshot], into app/build/, to be kept in the test's resources; what changed shows in its diff.
     */
    @Test
    fun aFewSearchesOpenWhatThisBranchOpened() {
        val cells = matrixCells().filterIndexed { index, _ -> index % SNAPSHOT_EVERY == 0 }
        val searches = fuzzed().withIndex().filter { it.index % SNAPSHOT_EVERY == 0 }
        val opened = cells.inParallel { (song, cell) -> matrixModes(song, cell).map(::found) }
            .zip(cells) { found, (song, cell) -> "${cellKey(song, cell)}\t${found.joinToString(" ") { it.id ?: "-" }}" } +
            searches.inParallel { it.value.modes.map(::found) }
                .zip(searches) { found, (index) -> "search $index\t${found.joinToString(" ") { it.id ?: "-" }}" }
        val text = opened.joinToString("\n", postfix = "\n")
        if (writeSnapshot) {
            java.util.zip.GZIPOutputStream(java.io.File("build/$SNAPSHOT.tsv.gz").outputStream()).use { it.write(text.toByteArray()) }
            return
        }
        val kept = requireNotNull(javaClass.getResourceAsStream("/$SNAPSHOT.tsv.gz")) { SNAPSHOT }.use { stream ->
            java.util.zip.GZIPInputStream(stream).bufferedReader().readText()
        }
        assertEquals(kept, text)
    }

    /**
     * Made-up searches, the same each run (see [fuzzed]), each in every one of [MODES], have no [regressions] against
     * what main opened, [FUZZ], written by this test on main (see [onMain]); and as the search knows which it made right
     * (see [Fuzzed.verdict]), how each is judged, main against now, is counted, for the PR that changes what opens.
     */
    @Test
    fun madeUpSearchesOpenWhatMainDid() {
        assumeFalse("Not in a mutation run", mutationRun)
        val main = if (onMain) emptyMap() else stored(FUZZ)
        val opened = mutableListOf<String>()
        val broken = mutableListOf<String>()
        val counts = sortedMapOf<String, Int>()
        val drawn = fuzzed().withIndex().filter { it.index % every == 0 }
        val searched = drawn.inParallel { it.value.modes.map(::found) }
        drawn.zip(searched).forEach { (indexed, found) ->
            val (index, fuzzed) = indexed
            opened += "$index\t${found.joinToString(" ") { it.id ?: "-" }}"
            if (onMain) return@forEach
            val was = requireNotNull(main["$index"]) { "$index" }.map { it.takeIf { id -> id != "-" } }
            val key = "$index ${fuzzed.song.title}: ${fuzzed.modes.first().songs} ${fuzzed.modes.first().videos}"
            broken += regressions(key, found, was, fuzzed::verdict) { mode, id -> sourceRulesOut(fuzzed.modes[mode], id) }
            found.zip(was).forEachIndexed { mode, (now, then) ->
                val (before, after) = fuzzed.verdict(then) to fuzzed.verdict(now.id)
                if (before == RIGHT && after != RIGHT) {
                    println("Right result changed: $key, ${MODES[mode]}, source ${fuzzed.modes[mode].linkMs}, $then -> ${now.id}")
                }
                if (before == WRONG && after == WRONG && then != now.id) counts.merge("${MODES[mode]}: different wrong row", 1, Int::plus)
                if (before == UNKNOWN && after == UNKNOWN && then != now.id) counts.merge("${MODES[mode]}: different unproved row", 1, Int::plus)
                counts.merge("${MODES[mode]}: $before -> $after", 1, Int::plus)
            }
        }
        written(FUZZ, opened)
        println("Main -> now, made-up searches:\n" + counts.entries.joinToString("\n"))
        assertEquals("${broken.size} broken: " + broken.take(WORSE_SHOWN).joinToString("\n"), 0, broken.size)
    }

    @Test
    fun theNamedArtistVideoStillWinsTheTwoEarlierReviewCases() {
        val cases = fuzzed()
        val isuzu = cases[1870].modes.map(::found)
        assertEquals(emptyList<String>(), broken("Isuzu", isuzu, List(MODES.size) { "video1" }))
        assertEquals("video1", find(cases[3242].modes[2]))
    }

    /**
     * A right row is an improvement. A move from no answer, a right answer or an unproved answer to a wrong one is worse.
     * Swapping two already wrong rows doesn't improve accuracy. Also fail an automatic substitution when the source's time
     * disproves the first row. The caller separately counts changes within the same verdict and apparent losses that time explains.
     */
    private fun regressions(
        key: String, found: List<Found>, was: List<String?>, verdict: (String?) -> String,
        requireExistingAnswer: Boolean = false,
        ruledOut: (Int, String?) -> Boolean = { _, _ -> false }
    ): List<String> = found.indices.mapNotNull { mode ->
        val now = found[mode]
        val then = was[mode]
        val signedOut = SIGNED_OUT[mode]
        val previous = verdict(then)
        val current = verdict(now.id)
        val lostAnswer = current == NOTHING && previous == RIGHT && !ruledOut(mode, then)
        val substitutedWrong = !now.asked && then != now.id && ruledOut(mode, then)
        val newWrong = current == WRONG && (previous != WRONG || substitutedWrong)
        val changedUnproved = current == UNKNOWN && (previous == RIGHT || previous == NOTHING)
        val unprovedNewAnswer = requireExistingAnswer && then == null && now.id != null
        when {
            lostAnswer || newWrong || changedUnproved || unprovedNewAnswer ->
                "$key, ${MODES[mode]}: ${now.id ?: NOTHING} ($current), main ${then ?: NOTHING} ($previous)"
            now.asked && verdict(was[signedOut]) == RIGHT && !ruledOut(signedOut, was[signedOut]) ->
                "$key, ${MODES[mode]}: picker asked, but main opened ${was[signedOut]} without it"
            else -> null
        }
    }

    /**
     * What breaks the rules for one search, [found] in each of [MODES], where main opened [was] in each, with no judge of
     * which row is right: what opens in each mode is main's, and where main opened a row signed out, ChatGPT isn't asked.
     */
    private fun broken(key: String, found: List<Found>, was: List<String?>): List<String> = found.indices.mapNotNull { mode ->
        val (now, then, signedOut) = Triple(found[mode], was[mode], was[SIGNED_OUT[mode]])
        when {
            now.id != then -> "$key, ${MODES[mode]}: ${now.id ?: "nothing"}, main ${then ?: "nothing"}"
            signedOut != null && now.asked -> "$key, ${MODES[mode]}: ChatGPT asked, but main opened $signedOut without"
            else -> null
        }
    }

    /** A song written many ways: its [title], its name in [japan]'s store, which song it is, [key], and [others] it goes by. */
    private class Spelled(val title: String, val japan: String?, val key: String, vararg val others: String) {
        /** Every way it's named: each name, and each written otherwise (see [spellings]). */
        fun names(): List<String> = (listOfNotNull(title, japan) + others).flatMap { listOf(it) + spellings(it) }.distinct()
    }

    /**
     * A song the made-up searches look for: its [title], its name in Japan's store, which song it is, [name], its
     * [version], and its artist's name in Japan's store, [japanArtist].
     */
    private class FuzzSong(val title: String, val japan: String?, val name: String, val version: String = "", val japanArtist: String = "Fake Band")

    /** A name a row or a video is given, [text], and the song it names, [name], in its [version]. */
    private class FuzzName(val text: String, val name: String, val version: String = "")

    /**
     * A row or a video made up, as it's [shown], naming the song [name], the versions its name, tag and album [said], and
     * whether a tag said what can't be told, [unknown], and whether it's [off]: by another artist, or not as long. One a
     * fan put up may be anything.
     */
    private class Drawn(val shown: String, val name: String, val said: Set<String>, val unknown: Boolean, val off: Boolean, val fan: Boolean = false)

    /** A made-up search for [song], in each of [modes], with the [rows] and [videos] it finds. */
    private class Fuzzed(val song: FuzzSong, val modes: List<Case>, val rows: List<Drawn>, val videos: List<Drawn>) {
        /** Whether what opened, "song0", "video1" or null, is the song: [RIGHT], [WRONG], [UNKNOWN] or [NOTHING]. */
        fun verdict(id: String?): String {
            if (id == null) return NOTHING
            val drawn = if (id.startsWith("video")) videos[id.removePrefix("video").toInt()] else rows[id.removePrefix("song").toInt()]
            return when {
                drawn.off || drawn.name != song.name -> WRONG
                // A version said, and none of them the song's: two versions, neither the song's, is wrong too.
                drawn.said.isNotEmpty() && song.version !in drawn.said -> WRONG
                drawn.unknown || drawn.said.size > 1 || drawn.fan -> UNKNOWN
                // Nothing said, of a song that's a version: the plain one.
                drawn.said.isEmpty() && song.version.isNotEmpty() -> WRONG
                else -> RIGHT
            }
        }
    }

    /**
     * [FUZZ_CASES] made-up searches, the same each run, as the seed is: one of [FUZZ_SONGS], maybe with another edition
     * at Apple, [FUZZ_EDITION_LENGTH] long, and a link that says how long it is or not; 1 to 4 rows and up to 2 videos,
     * named from [FUZZ_NAMES], maybe with one of [FUZZ_TAGS], by the artist, by the artist named in Japanese, or by
     * another, on any album, as long as the song or not; each in every one of [MODES].
     */
    private fun fuzzed(): List<Fuzzed> {
        val random = kotlin.random.Random(FUZZ_SEED)
        fun <T> List<T>.drawn(): T = this[random.nextInt(size)]
        fun tag(): Pair<String, String?>? = if (random.nextBoolean()) FUZZ_TAGS.drawn() else null
        return List(FUZZ_CASES) { index ->
            val song = FUZZ_SONGS.drawn()
            val edition = if (random.nextInt(3) == 0) FUZZ_EDITION_ALBUMS.drawn() to lengthMs(FUZZ_EDITION_LENGTH) else null
            val link = if (random.nextBoolean()) lengthMs(FUZZ_LENGTHS.drawn()) else null
            // A length no recording has, but where Apple has an edition as long.
            fun off(length: String) = length in FUZZ_OFF && (edition == null || length != FUZZ_EDITION_LENGTH)
            val rows = List(1 + random.nextInt(FUZZ_ROWS)) {
                val name = FUZZ_NAMES.drawn()
                val tag = tag()
                val (album, artist, length) = Triple(FUZZ_ALBUMS.drawn(), FUZZ_ARTISTS.drawn(), FUZZ_LENGTHS.drawn())
                val said = versionsOf(name.version, tag?.second, FUZZ_ALBUMS_SAY[album])
                // The artist in Japanese, where no store says so, may be the artist or not.
                val unknown = tag != null && tag.second == null || artist == JAPANESE_ARTIST && song.japanArtist != JAPANESE_ARTIST
                Drawn(row(name.text + tag?.first.orEmpty(), album, artist, length), name.name, said, unknown, artist == "Other Band" || off(length))
            }
            val videos = List(random.nextInt(FUZZ_VIDEOS + 1)) {
                val name = if (random.nextBoolean()) FuzzName(song.title, song.name, song.version) else FUZZ_NAMES.drawn()
                val tag = tag()
                val (byArtist, length, channel) = Triple(random.nextInt(4) == 0, FUZZ_LENGTHS.drawn(), FUZZ_CHANNELS.drawn())
                val said = versionsOf(name.version, tag?.second)
                val shown = video((if (byArtist) "Fake Band - " else "") + name.text + tag?.first.orEmpty(), length, channel)
                Drawn(shown, name.name, said, tag != null && tag.second == null, off(length), fan = channel == "Fan")
            }
            val case = Case(
                "fuzz $index", null, title = song.title, japan = song.japan?.let { it to song.japanArtist }, linkMs = link, editions = listOfNotNull(edition),
                songs = rows.map(Drawn::shown), videos = videos.map(Drawn::shown)
            )
            val judged = Fuzzed(song, emptyList(), rows, videos)
            val right = rows.indices.filter { judged.verdict("song$it") == RIGHT }.map { rows[it].shown } +
                videos.indices.filter { judged.verdict("video$it") == RIGHT }.map { videos[it].shown }
            val modes = listOf(
                case, case.copy(chooses = { shown -> shown.indexOfFirst { it in right } }), case.copy(picked = 0),
                case.copy(picked = 1 + random.nextInt(FUZZ_ROWS - 1)), case.copy(picked = SAYS_NONE), case.copy(picked = 0, slow = true),
                alone(case)
            )
            Fuzzed(song, modes, rows, videos)
        }
    }

    /** How long "1:30" is. */
    private fun lengthMs(length: String): Long = length.split(":").let { (minutes, seconds) -> (minutes.toLong() * 60 + seconds.toLong()) * MS }

    /**
     * Whether the link's length rules out what main opened: a row or a video more than [ExactMatcher.SAME_LENGTH_MS] off it,
     * as the matcher keeps every row within that of the link, so a loss of one closer is no loss the length explains.
     */
    private fun sourceRulesOut(case: Case, id: String?): Boolean {
        val source = case.linkMs ?: return false
        val video = id?.startsWith("video") ?: return false
        val index = id.removePrefix(if (video) "video" else "song").toInt()
        val shown = (if (video) case.videos else case.songs)[index]
        return kotlin.math.abs(lengthMs(shown.substringAfterLast(" • ")) - source) > ExactMatcher.SAME_LENGTH_MS
    }

    /** The versions [said] by a name, a tag and an album, each null or "" where it says none. */
    private fun versionsOf(vararg said: String?): Set<String> = said.filterNotNull().filter(String::isNotEmpty).toSet()

    /** What main opened, kept as [written] wrote it on main: each line a key, then what opened in each mode. */
    private fun stored(name: String): Map<String, List<String>> = requireNotNull(javaClass.getResourceAsStream("/$name-main.tsv.gz")) { name }.use { stream ->
        java.util.zip.GZIPInputStream(stream).bufferedReader().readLines()
    }.filter { it.isNotBlank() }.associate { line -> line.substringBefore("\t") to line.substringAfter("\t").split(" ") }

    /** What opened, to keep in the test's resources when on main, or to look at otherwise. */
    private fun written(name: String, lines: List<String>) {
        val text = lines.joinToString("\n", postfix = "\n")
        if (onMain) {
            java.util.zip.GZIPOutputStream(java.io.File("build/$name-main.tsv.gz").outputStream()).use { it.write(text.toByteArray()) }
        } else {
            java.io.File("build/$name-now.tsv").writeText(text)
        }
    }

    private fun find(case: Case): String? = found(case).id

    /** The rows ChatGPT is offered for [case], by name, when it picks none; none when it isn't asked. */
    private fun offered(case: Case): List<String> {
        val shown = mutableListOf<String>()
        find(case.copy(chooses = { rows -> rows.filter(String::isNotEmpty).mapTo(shown) { it.substringBefore(" |") }; null }))
        return shown
    }

    /**
     * [case] as the link alone tells it, signed out: its length, the song's or Deezer's where it says none, and no
     * store has the song, so the matcher has only the link's name, artist and length to go by.
     */
    private fun alone(case: Case) =
        case.copy(lengthMs = null, deezerSeconds = null, editions = emptyList(), linkMs = case.linkMs ?: case.lengthMs ?: case.deezerSeconds?.times(MS) ?: LINK_MS)

    /**
     * [work] on each, on every core at once, as each search is its own; in order. A few thousand at a time: OkHttp
     * opens a CloseGuard for each call and leaves it to the garbage collector, but Robolectric keeps every open one
     * until the test ends, and the full matrix's 600,000 searches filled the heap with them.
     */
    private fun <T, R> List<T>.inParallel(work: (T) -> R): List<R> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors())
        try {
            return chunked(AT_A_TIME).flatMap { chunk -> chunk.map { pool.submit<R> { work(it) } }.map { it.get() }.also { ShadowCloseGuard.reset() } }
        } finally {
            pool.shutdownNow()
        }
    }

    /** What opened for a case, "song0" or null, and whether ChatGPT was [asked]. */
    private class Found(val id: String?, val asked: Boolean)

    private fun found(case: Case, requests: ((List<String>) -> Unit)? = null): Found {
        // A fake of its own, as each keeps every request, and the matrix makes tens of thousands.
        val fake = FakeSpotify()
        fake.handler = { request ->
            val url = request.url
            fun results(vararg song: JSONObject) = FakeSpotify.html(request, JSONObject().put("results", JSONArray(song.toList())).toString())
            when {
                url.host == "itunes.apple.com" && url.encodedPath == "/search" ->
                    case.lengthMs?.let { length ->
                        val home = appleSong(case.title, case.artist, case.album, length)
                        val editions = case.editions.mapIndexed { index, (album, ms) -> appleSong(case.title, case.artist, album, ms, 8L + index) }
                        results(home, *editions.toTypedArray())
                    } ?: results()
                url.host == "itunes.apple.com" -> mapOf("JP" to case.japan, "KR" to case.korea)[url.queryParameter("country")]
                    ?.takeIf { case.lookupId == null || url.queryParameter("id") == case.lookupId.toString() }
                    ?.let { (title, artist) -> results(appleSong(title, artist, case.album, case.lengthMs ?: 0)) } ?: results()
                url.host == "api.deezer.com" -> FakeSpotify.html(request, JSONObject().put("data", JSONArray().apply {
                    case.deezerSeconds?.let { put(JSONObject().put("title", case.title).put("artist", JSONObject().put("name", case.artist)).put("duration", it)) }
                }).toString())
                else -> {
                    val videos = FakeSpotify.bodyOf(request).contains(VIDEOS)
                    val rows = (if (videos) case.videos else case.songs).mapIndexed { index, row -> page(row, id(if (videos) "video" else "song", index)) }
                    FakeSpotify.html(request, youTubeMusicPage(rows))
                }
            }
        }
        val asked = java.util.concurrent.atomic.AtomicBoolean()
        val pick: suspend (MusicMetadata, List<String>, Boolean) -> Int? = { _, rows, _ ->
            asked.set(true)
            if (case.slow) delay(LATE_MS)
            case.chooses?.invoke(rows) ?: case.picked
        }
        val matcher = ExactMatcher(fake.client(), "AR", pick = pick, pickTimeoutMs = if (case.slow) SLOW_PICK_MS else PICK_MS)
        val url = runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, MusicMetadata(case.title, case.artist, lengthMs = case.linkMs)) }
        requests?.invoke(fake.requestedUrls)
        return Found(url?.substringAfter("v=")?.trimEnd('x'), asked.get())
    }

    private fun id(kind: String, index: Int) = "$kind$index".padEnd(11, 'x')

    private fun appleSong(title: String, artist: String, album: String, lengthMs: Long, trackId: Long = 7) = JSONObject()
        .put("trackId", trackId).put("trackName", title).put("artistName", artist).put("collectionName", album).put("trackTimeMillis", lengthMs)

    /** A row, "name | details", as YouTube Music writes it. */
    private fun page(row: String, videoId: String): JSONObject {
        val (name, details) = row.split(" | ")
        fun column(text: String) = JSONObject().put("musicResponsiveListItemFlexColumnRenderer", JSONObject().put("text", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", text)))))
        return JSONObject().put("musicResponsiveListItemRenderer", JSONObject()
            .put("flexColumns", JSONArray().put(column(name)).put(column(details)))
            .put("playlistItemData", JSONObject().put("videoId", videoId)))
    }

    private fun youTubeMusicPage(rows: List<JSONObject>) = JSONObject().put("contents", JSONObject().put("tabbedSearchResultsRenderer", JSONObject().put("tabs", JSONArray().put(
        JSONObject().put("tabRenderer", JSONObject().put("content", JSONObject().put("sectionListRenderer", JSONObject().put("contents", JSONArray().put(
            JSONObject().put("musicShelfRenderer", JSONObject().put("contents", JSONArray(rows)))
        ))))))))).toString()

    private companion object {
        /**
         * What the cases above open now, where it isn't what main opened: the row that says it's a live, karaoke or other take
         * of the song is no longer taken for it (Issues #945, #983 and #992).
         */
        val CHANGED: Map<String, String?> = mapOf(
            // The only named studio row is the 3:30 recording. The linked edition is 4:00.
            "2 unrelated live title" to null,
            "2 live title without live album" to null,
            "2 two possible live takes" to null,
            // Two Apple editions share a length and neither names the other-script result.
            "2 ambiguous Apple editions" to null,
            "9 budokan" to "song1",
            "9 budokan picked" to "song1",
            "9 op size" to "song1",
            "9 op size picked" to "song1",
            "plain live" to "song1",
            "plain live asked" to "song1",
            "plain first plain" to null,
            "plain song's subtitle" to "song1",
            "plain song's credit" to "song1",
            "plain tagged" to "song1",
            "plain other script" to "song1",
            "plain live album" to null,
            "plain live in name" to null,
            "plain not as close" to "song1",
            "plain not as close though shorter" to "song1",
            "plain closer though longer" to "song1",
            "plain plain's length unknown in kanji" to null,
            "1 rightly doubted" to "song1",
            "1 rightly doubted cyrillic" to "song1",
            "1 pick in its script" to "song1",
            "1 pick passes" to "song1",
            // Both rows are live, and the second has a different title.
            "1 pick fails" to null,
            "1 pick another song" to null,
            "9 live half" to null,
            "2 live half" to null,
            "4 ライヴ" to null,
            "4 1999 ライヴ" to null,
            "4 カヴァー" to null,
            "7 own video" to "video0",
            "3 tv size first" to "song1",
            "7 tv" to null,
            "2 first in its own script" to "song1",
            "5 Live at Budokan" to null,
            "4 雨 飴" to null,
            "5 own album instrumental" to null,
            "issue kimini mune kyun" to null,
            "945 karaoke" to null
        )

        /**
         * [name] written otherwise, one way at a time, as stores and uploaders write the same song: romaji with a macron
         * or without the long vowel, a stroke or a joined letter, katakana for hiragana and back, a numeral, & for と and
         * "and", Part for Pt, じ for ぢ and ず for づ, and a repeat mark.
         */
        fun spellings(name: String): List<String> = listOf(
            name.replace("ou", "ō"), name.replace("ou", "o"), name.replace("uu", "ū"), name.replace("uu", "u"),
            name.replace("oe", "ø"), name.replace("ae", "æ"), name.replace("Ae", "Æ"),
            name.map { if (it in 'ぁ'..'ゖ') it + 0x60 else it }.joinToString(""), name.map { if (it in 'ァ'..'ヶ') it - 0x60 else it }.joinToString(""),
            name.replace("三", "3"), name.replace("3", "三"), name.replace("2", "Ⅱ"), name.replace("2", "二"), name.replace("ヶ", "か"),
            name.replace("と", "&"), name.replace(" and ", " & "), name.replace("Pt.", "Part "), name.replace('ぢ', 'じ'), name.replace('づ', 'ず'),
            repeatMarked(name)
        ).filter { it != name }

        /** [name] with a kana written again, or again with its sound mark, as a repeat mark: "こころ" as "こゝろ", "いすず" as "いすゞ". */
        fun repeatMarked(name: String): String = name.indices.drop(1).firstOrNull { at ->
            name[at] in 'ぁ'..'ゖ' && (name[at] == name[at - 1] || java.text.Normalizer.normalize("${name[at - 1]}\u3099", java.text.Normalizer.Form.NFC) == "${name[at]}")
        }?.let { at -> name.substring(0, at) + (if (name[at] == name[at - 1]) 'ゝ' else 'ゞ') + name.substring(at + 1) } ?: name

        const val VIDEOS = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="
        const val OTHER = "another song"
        /** Each way the matrix and the made-up searches are asked: signed out, then as ChatGPT answers. */
        val MODES = listOf("signed out", "picks the right one", "picks the first", "picks another", "says none", "too slow", "link alone")

        /** The mode each is signed out in: the first, but for the link alone, which is its own. */
        val SIGNED_OUT = listOf(0, 0, 0, 0, 0, 0, 6)

        /** How long the link says the song is, where nothing else says. */
        const val LINK_MS = 90_000L

        const val PICK_MS = 1_000L
        const val SLOW_PICK_MS = 1L
        const val MATRIX = "matcher-matrix"
        const val FUZZ = "matcher-fuzz"
        const val SNAPSHOT = "matcher-snapshot"
        /** One in this many of the matrix's cells and of the made-up searches is in [SNAPSHOT]: some seconds, for each change PIT makes. */
        const val SNAPSHOT_EVERY = 211
        const val SAYS_NONE = -1
        const val MS = 1_000L
        const val FUZZ_SEED = 947
        const val FUZZ_CASES = 4_000
        const val SAMPLED = 20
        const val AT_A_TIME = 2_000
        const val FUZZ_ROWS = 4
        const val FUZZ_VIDEOS = 2
        /**
         * Songs whose names are written many ways, each the same song (the eighth review): its title, its name in Japan's
         * store, which song it is, and its other names, a translation or a reading, that no rule spells out.
         */
        val SPELLED = listOf(
            Spelled("Ryuusei", "流星", "ryusei", "Shooting Star", "りゅうせい"), Spelled("Toukyou", "東京", "tokyo", "とうきょう"),
            Spelled("Soeren", null, "soren"), Spelled("Daemon", null, "daemon"), Spelled("Cancion Falsa", null, "cancion", "Canción Falsa"),
            Spelled("Asu no Uta", "明日の歌", "asunouta", "あすの歌", "Tomorrow Song"), Spelled("Sankagetsu", "三ヶ月", "months", "Three Months"),
            Spelled("Kimi to Boku", "君と僕", "kimiboku", "You and Me"), Spelled("Fake Song Pt.2", "偽の歌 Pt.2", "fake2"),
            Spelled("Chijimu", "ちぢむ", "chijimu"), Spelled("Tsuzuku", "つづく", "tsuzuku"), Spelled("Kokoro", "こころ", "kokoro", "心"),
            Spelled("Isuzu", "いすず", "isuzu"), Spelled("Ballade", null, "ballade", "バラード"), Spelled("Television", null, "television", "テレビ"),
            Spelled("Alive", null, "alive", "얼라이브", "アライヴ"), Spelled("Love Drive", null, "lovedrive", "러브드라이브", "ラブドライブ"),
            Spelled("Live Wire", null, "livewire", "Livewire")
        )

        val FUZZ_SONGS = listOf(
            FuzzSong("Fake Song", null, "fake"), FuzzSong("Fake Song", "偽の歌", "fake"), FuzzSong("Ame", "あめ", "ame"), FuzzSong("Sakura", "さくら", "sakura"),
            FuzzSong("Sakura (Theme from Live Forever)", "さくら", "sakura"), FuzzSong("Live Forever", "曲", "forever"),
            FuzzSong("Fake Song (Live)", "偽の歌 (Live)", "fake", "live"), FuzzSong("Brain", "脳", "brain"), FuzzSong("Alive", null, "alive"),
            FuzzSong("Fake Song (Ballad Version)", null, "fake", "ballad"), FuzzSong("Love Song (Single Version)", null, "love"),
            // The seventh review's: one name written two ways, a subtitle, and a version no list has.
            FuzzSong("Tokyo", "トーキョー", "tokyo"), FuzzSong("Muede", null, "muede"), FuzzSong("Sayonara", "さよなら", "sayonara"),
            FuzzSong("Asu", "明日", "asu"), FuzzSong("Violin", "ヴァイオリン", "violin"), FuzzSong("Fake Song", "偽の歌 ～偽りの夜～", "fake"),
            FuzzSong("Fake Song (Christmas Version)", null, "fake", "christmas"),
            // The ninth review's: a version said otherwise than the rows say it, and a subtitle.
            FuzzSong("Fake Song (En Vivo)", null, "fake", "live"), FuzzSong("Fake Song (Acústico)", null, "fake", "acoustic"),
            FuzzSong("Fake Song (Instrumental)", null, "fake", "instrumental"), FuzzSong("Fake Song (Piano Man)", "偽の歌", "fake"),
            // The tenth review's: a version or a part said without brackets, and the artist named in Japanese in Japan's store.
            FuzzSong("Fake Song Live ver.", null, "fake", "live"), FuzzSong("Fake Song: Live", null, "fake", "live"),
            FuzzSong("Fake Song «Live»", null, "fake", "live"), FuzzSong("Fake Song, Pt. 2", "偽の歌 Pt.2", "fake2"),
            FuzzSong("Fake Song", "偽の歌", "fake", japanArtist = JAPANESE_ARTIST)
        ) + SPELLED.map { FuzzSong(it.title, it.japan, it.key) }
        val FUZZ_NAMES = listOf(
            FuzzName("偽の歌", "fake"), FuzzName("にせのうた", "fake"), FuzzName("ニセノウタ", "fake"), FuzzName("別の歌", "other"), FuzzName("歌", "other"),
            FuzzName("サクラ", "sakura"), FuzzName("さくら", "sakura"), FuzzName("桜", "sakura"), FuzzName("アメ", "ame"), FuzzName("あめ", "ame"),
            FuzzName("飴", "candy"), FuzzName("Fake Song", "fake"), FuzzName("Fake Søng", "fake"), FuzzName("Canción Falsa", "other"),
            FuzzName("ノー", "no"), FuzzName("脳", "brain"), FuzzName("のう", "brain"), FuzzName("ライヴ・フォーエヴァー", "forever"),
            FuzzName("アライヴ", "alive"), FuzzName("曲", "forever"), FuzzName("曲 - Live", "forever", "live"), FuzzName("Live Forever - 曲", "forever"),
            FuzzName("偽の歌 - Fake Song", "fake"), FuzzName("Sakura", "sakura"), FuzzName("Ame", "ame"),
            FuzzName("とうきょう", "tokyo"), FuzzName("東京", "tokyo"), FuzzName("Tokyo", "tokyo"), FuzzName("Müde", "muede"), FuzzName("Muede", "muede"),
            FuzzName("さようなら", "sayonara"), FuzzName("櫻", "sakura"), FuzzName("あす", "asu"), FuzzName("明日", "asu"), FuzzName("バイオリン", "violin"),
            FuzzName("偽の歌 ～偽りの夜～", "fake"), FuzzName("Other Song", "other"),
            // The eighth review's: another song by the artist, in yet another script.
            FuzzName("Другая песня", "other"), FuzzName("다른 노래", "other")
        ) + SPELLED.flatMap { song -> song.names().map { FuzzName(it, song.key) } }
        /** Each tag, and the version it says; null where it can't be told. */
        val FUZZ_TAGS = listOf(
            " (ライブ)" to "live", " (Live)" to "live", " (ライヴ)" to "live", " (TV Edit)" to "tv edit", " (Short)" to "short",
            " (バラードバージョン)" to "ballad", " (シングル・バージョン)" to "", " (Remix)" to "remix", " (Acoustic)" to "acoustic",
            " (オフ・ヴォーカル)" to "karaoke", " (インストラクター)" to null, " - Live" to "live", " - From \"Live Forever\"" to "", " (Teaser)" to "teaser",
            " (English Version)" to "english", " - English Version" to "english", " (日本語)" to null, " (歌詞付き)" to "", " (THE FIRST TAKE)" to "first take",
            " (Official Video)" to "", " [2019]" to null,
            // The seventh review's: editions, a film, a subtitle, a version no list has, the whole song, and in Spanish.
            " (Album Version)" to "", " (Single Version)" to "", " (Original Version)" to "", " (映画「ライブ・フォーエバー」主題歌)" to "",
            " (Christmas Version)" to "christmas", " (クリスマス・バージョン)" to "christmas", " ～偽りの夜～" to "", " (Full Version)" to "",
            " - Version Español" to "spanish",
            // The eighth review's: what a show has it as, who it's with, and marks in Hangul, in a longer word or not.
            " (TVアニメ「ライブ」オープニングテーマ)" to "", " - TVアニメ「ライブ」エンディングテーマ" to "", " (アニメ「ライブ」OP)" to "",
            " (TV Anime \"Live Forever\" Opening Theme)" to "", " (ドラマ「ライブ」主題歌)" to "", " (with Live Crew)" to "", " (w/ Live Crew)" to "",
            " (feat. Live Crew)" to "", " (라이브버전)" to "live", " (피아노커버)" to "cover", " (밴드라이브)" to "live", " (얼라이브)" to "",
            // The ninth review's: a version in Chinese and in Spanish, synonyms, a version word in a tag that names none,
            // a credit, the tags of picks, more than a version, and a language.
            " (现场版)" to "live", " (En Vivo)" to "live", " (Acústico)" to "acoustic", " (Off Vocal)" to "karaoke", " (Instrumental)" to "instrumental",
            " (prod. Live Crew)" to "", " (Fake Band x Live Crew)" to "", " [English Subtitles]" to "", " (Lyrics in English)" to "", " (アニメMV)" to "",
            " (Live Crew)" to "", " (Reprise)" to "reprise", " (Part 2)" to null, " (Re-Recorded)" to "re-recorded", " (2020)" to null,
            " (Live from Budokan)" to "live", " (OP Size)" to "tv size", " (Japanese Version)" to "japanese", " (Korean Version)" to "korean"
        )
        val FUZZ_ALBUMS = listOf("Fake Album", "Live Best", "Live at Budokan", "Karaoke Picks")

        /** What version an album says its songs are: a compilation, "Live Best", says none. */
        val FUZZ_ALBUMS_SAY = mapOf("Live at Budokan" to "live", "Karaoke Picks" to "karaoke")
        val FUZZ_LENGTHS = listOf("1:30", "1:32", "1:34", "0:30", "3:00")

        /** Lengths no recording of the song has: a teaser, or another song. */
        val FUZZ_OFF = setOf("0:30", "3:00")
        val FUZZ_CHANNELS = listOf("Fake Band", "Fan", "Fake Band - Topic", JAPANESE_ARTIST)

        /** Who a row is by: the artist most often, sometimes as Japan's store names it, sometimes another. */
        val FUZZ_ARTISTS = listOf("Fake Band", "Fake Band", "Fake Band", "Fake Band", "Other Band", JAPANESE_ARTIST)
        const val JAPANESE_ARTIST = "偽バンド"

        /** Another edition Apple may have of the song, as a live album's or a long one's, and how long it is. */
        val FUZZ_EDITION_ALBUMS = listOf("Live at Budokan", "Fake Album")
        const val FUZZ_EDITION_LENGTH = "3:00"
        const val WORSE_SHOWN = 60
        const val RIGHT = "right"
        const val WRONG = "wrong"
        const val UNKNOWN = "can't tell"
        const val NOTHING = "nothing"
        const val LATE_MS = 60_000L
    }
}
