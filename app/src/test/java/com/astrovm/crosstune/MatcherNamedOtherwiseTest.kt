package com.astrovm.crosstune

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * A row known only by its artist and length, in another script, beside results that carry the song by a name the row
 * doesn't share (Issue #983). Made-up names in the shape of the captured searches: 共同渡過 opened for a song Taiwan's
 * store names 今生今世, beside a video of that name; ジェラス opened for "Yozora no Earring", beside 夜空のイヤリング.
 */
@RunWith(RobolectricTestRunner::class)
class MatcherNamedOtherwiseTest {
    private val fake = FakeSpotify()

    private fun song(name: String, id: String, length: String, artist: String = LATIN_SINGER, album: String = "Album") =
        row(name, "$artist • $album • $length", id)

    private fun video(name: String, id: String, length: String, channel: String = LATIN_SINGER) = row(name, "$channel • 1M views • $length", id)

    private fun row(name: String, details: String, id: String): String {
        fun column(text: String) = """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$text"}]}}}"""
        return """{"musicResponsiveListItemRenderer":{"flexColumns":[${column(name)},${column(details)}],"playlistItemData":{"videoId":"$id"}}}"""
    }

    private fun page(rows: List<String>) =
        """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
            {"musicShelfRenderer":{"contents":[${rows.joinToString(",")}]}}]}}}}]}}}"""

    /**
     * Apple's US store has [title] by [LATIN_SINGER] alone; Taiwan's, when given, [native] by [SINGER] too, as Apple names it there.
     * The link says it's [linkMs] long. The lookup in the store [failing] names fails.
     */
    private fun find(
        title: String, lengthMs: Long, songs: List<String>, videos: List<String> = emptyList(), native: String? = null,
        linkMs: Long = lengthMs, aliases: Set<String> = setOf(SINGER, LATIN_SINGER), failing: String? = null
    ): String? {
        val us = """{"trackId":7,"trackName":"$title","artistName":"$LATIN_SINGER","collectionName":"Album","trackTimeMillis":$lengthMs}"""
        val there = native?.let { """{"trackId":7,"trackName":"$it","artistName":"$SINGER","collectionName":"Album","trackTimeMillis":$lengthMs}""" }
        fake.handler = { request ->
            val url = request.url
            val store = url.queryParameter("country").orEmpty()
            when {
                url.host == "itunes.apple.com" && url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[${if (store == "US") us else ""}]}""")
                url.host == "itunes.apple.com" && store == failing -> throw IOException("$store's lookup is down")
                url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[${if (store == "TW") there.orEmpty() else ""}]}""")
                url.host == "api.deezer.com" -> FakeSpotify.html(request, """{"data":[]}""")
                else -> FakeSpotify.html(request, page(if (FakeSpotify.bodyOf(request).contains(VIDEOS)) videos else songs))
            }
        }
        val matcher = ExactMatcher(fake.client(), "US", artistAliases = { aliases })
        return runBlocking { matcher.find(MusicService.YOUTUBE_MUSIC, MusicMetadata(title, LATIN_SINGER, lengthMs = linkMs)) }
    }

    @Test
    fun aKanaRowThatReadsNothingLikeTheTitleIsNotTheSongBesideOneThatDoes() {
        val jealous = song("ジェラス", "jealous0000", "4:00")
        val reads = song("星空のイヤリング", "earring0000", "3:59")
        // Seconds further from the link than the other song, the row that reads as the title doesn't let that one in.
        assertEquals(null, find(EARRING, 242_760, listOf(reads, jealous)))
        // Alone, or beside a row that isn't as long, it opens as before: nothing tells it apart.
        assertEquals(WATCH + "jealous0000", find(EARRING, 242_760, listOf(jealous)))
        assertEquals(WATCH + "jealous0000", find(EARRING, 242_760, listOf(song("星空のイヤリング", "earring0000", "4:30"), jealous)))
        // A row by another artist, or one in Latin letters, is no reading of the song's.
        assertEquals(WATCH + "jealous0000", find(EARRING, 242_760, listOf(song("星空のイヤリング", "earring0000", "3:59", artist = "Other Singer"), jealous)))
        // Nor is a row in kanji alone, which may be Chinese, nor one that doesn't say how long it is.
        assertEquals(WATCH + "jealous0000", find(EARRING, 242_760, listOf(song("星空", "earring0000", "3:59"), jealous)))
        assertEquals(WATCH + "jealous0000", find(EARRING, 242_760, listOf(row("星空のイヤリング", "$LATIN_SINGER • Album", "earring0000"), jealous)))
        // Its own Latin letters are no reading of the other row: here they're a guest's. The row's own still say it's the song.
        assertEquals(WATCH + "jealous0000", find(EARRING, 242_760, listOf(song("夜のうた (with Hoshizora Crew)", "crew0000000", "3:59"), jealous)))
        assertEquals(WATCH + "jealousear0", find(EARRING, 242_760, listOf(reads, song("ジェラス Earring", "jealousear0", "4:00"))))
        // The reading is as it's typed, long vowels and all: "Kyo" isn't read in it, so the row opens as before.
        assertEquals(null, find("Kyou no Earring", 242_760, listOf(song("今日のイヤリング", "earring0000", "3:59"), jealous)))
        assertEquals(WATCH + "jealous0000", find("Kyo no Earring", 242_760, listOf(song("今日のイヤリング", "earring0000", "3:59"), jealous)))
        // A short word, as "no", is no reading of the title's.
        assertEquals(WATCH + "jealous0000", find("Ai no Kaze", 242_760, listOf(song("夜のうた", "night000000", "3:59"), jealous)))
        // The row that reads as the title itself still opens.
        assertEquals(WATCH + "earring0000", find(EARRING, 242_760, listOf(jealous, song("星空のイヤリング", "earring0000", "4:01"))))
    }

    @Test
    fun onceARowIsNamedOtherwiseTheNextOpensOnlyByAName() {
        val jealous = song("ジェラス", "jealous0000", "4:00")
        val reads = song("星空のイヤリング", "earring0000", "3:59")
        val fireworks = song("花火", "fireworks00", "4:01")
        // A row in kanji alone after it, or before it, isn't the song for being as long: it doesn't read as the title either.
        assertEquals(null, find(EARRING, 242_760, listOf(reads, jealous, fireworks)))
        assertEquals(null, find(EARRING, 242_760, listOf(reads, fireworks, jealous)))
        // Without the row that reads as the title, nothing is named otherwise, and the first opens as before.
        assertEquals(WATCH + "jealous0000", find(EARRING, 242_760, listOf(jealous, fireworks)))
        assertEquals(WATCH + "fireworks00", find(EARRING, 242_760, listOf(fireworks, jealous)))
        // One that reads as the title still opens behind it, in kanji alone too.
        assertEquals(WATCH + "earring0000", find(EARRING, 242_760, listOf(jealous, fireworks, song("星空のイヤリング", "earring0000", "4:01"))))
        assertEquals(WATCH + "starry00000", find(EARRING, 242_760, listOf(reads, jealous, song("星空", "starry00000", "4:01"))))

        val other = song("共同渡過", "other000000", "4:23")
        val named = video("今生今世", "named000000", "4:06")
        // Behind a row in other kanji than the store's name, a row in kana isn't the song, so the video of that name opens.
        assertEquals(WATCH + "named000000", find(LIFETIME, 263_760, listOf(other, song("こんじょう", "kana0000000", "4:22")), listOf(named), native = "今生今世"))
        // One that shares a kanji with it still opens.
        assertEquals(WATCH + "shared00000", find(LIFETIME, 263_760, listOf(other, song("今世情", "shared00000", "4:22")), listOf(named), native = "今生今世"))
    }

    @Test
    fun aRowThatReadsAsTheTitleOnceItsWordsRunTogetherOrItsVowelsAreLongIsKept() {
        // ナツマツリ reads "natsumatsuri", one word, beside 夏の日, "natsu no hi": it's still the song.
        val day = song("夏の日", "day00000000", "4:07")
        assertEquals(WATCH + "festival000", find("Natsu Matsuri", 242_760, listOf(song("ナツマツリ", "festival000", "4:02"), day)))
        assertEquals(WATCH + "festival000", find("Natsu Matsuri", 242_760, listOf(song("夏祭り", "festival000", "4:02"), day)))
        // 東京タワー reads "toukyou tawaa", beside 夜の街, "yoru no machi": "Tokyo" is 東京 with its long vowels.
        assertEquals(WATCH + "tower000000", find("Tokyo Yoru", 242_760, listOf(song("東京タワー", "tower000000", "4:02"), song("夜の街", "town0000000", "4:07"))))
        // A row that reads as neither word is still ruled out by the "yoru" of 夜の街.
        assertEquals(null, find("Tokyo Yoru", 242_760, listOf(song("ジェラス", "jealous0000", "4:02"), song("夜の街", "town0000000", "4:07"))))
        // A vowel held twice, ストーリー as "sutoorii", or one the title holds, "Tookyoo", reads the same.
        assertEquals(WATCH + "story000000", find("Sutori Yoru", 242_760, listOf(song("ストーリー", "story000000", "4:02"), song("夜の街", "town0000000", "4:07"))))
        assertEquals(WATCH + "tower000000", find("Tookyoo Yoru", 242_760, listOf(song("東京タワー", "tower000000", "4:02"), song("夜の街", "town0000000", "4:07"))))
        // A word read as it's typed counts though shortening would join it to the one before: 愛のうた, "ai no uta", is "Ai no Uta".
        assertEquals(WATCH + "song0000000", find("Ai no Uta", 242_760, listOf(song("愛のうた", "song0000000", "4:02"))))
    }

    @Test
    fun aWordOfThreeLettersReadInAnotherRowIsEnoughAndOneOfTwoIsNot() {
        val jealous = song("ジェラス", "jealous0000", "4:00")
        assertEquals(null, find("Ame Story", 242_760, listOf(song("雨の夜", "rain0000000", "3:59"), jealous)))
        assertEquals(WATCH + "jealous0000", find("Ai Story", 242_760, listOf(song("愛の夜", "love0000000", "3:59"), jealous)))
    }

    @Test
    fun aWordReadInsideAnotherOrAcrossTwoIsNotReadAsTheTitle() {
        val rain = song("雨の夜", "rain0000000", "3:59")
        val wind = song("風になる", "wind0000000", "4:07")
        // カメラ reads "kamera", one word, with "ame" inside it: it's not read as "Ame", so it's ruled out beside 雨の夜.
        assertEquals(null, find("Ame Story", 242_760, listOf(rain, song("カメラ", "camera00000", "4:00"))))
        assertEquals(null, find("Ame Story", 242_760, listOf(song("カメラ", "camera00000", "4:00"), rain)))
        // 名前を呼ぶよ reads "namae wo yobu yo". Neither the full reading nor either half of 名前 gives "ame".
        assertEquals(null, find("Ame Story", 242_760, listOf(rain, song("名前を呼ぶよ", "name0000000", "4:00"))))
        // 夜のみち reads "yoru no michi": "nomi" runs from one word into the middle of the next, beside 風になる, "kaze ni naru".
        assertEquals(null, find("Nomi Kaze", 242_760, listOf(song("夜のみち", "road0000000", "4:02"), wind)))
        // 話のつづき reads "hanashi no tsuzuki": "hana" begins 話's word but isn't 話, and ためいき's "tame" ends in "ame" in kana.
        assertEquals(null, find("Hana Kaze", 242_760, listOf(song("話のつづき", "story000000", "4:02"), wind)))
        assertEquals(null, find("Ame Kaze", 242_760, listOf(song("ためいき", "sigh0000000", "4:02"), wind)))
        // 今日のうた reads "kyou no uta": cutting 今 off 今日 would read "ima", so cuts are only tried when the word appears in the reading.
        assertEquals(null, find("Ima Kaze", 242_760, listOf(song("今日のうた", "today000000", "4:02"), wind)))
        // Whole words are still read, alone or one after another: 花のみち for "Hana", 雨のうた for "Ame", 夜空のイヤリング,
        // "yozora no iyaringu", for "Yozorano".
        assertEquals(WATCH + "flower00000", find("Hana Kaze", 242_760, listOf(song("花のみち", "flower00000", "4:02"), wind)))
        assertEquals(WATCH + "rain0000000", find("Ame Kaze", 242_760, listOf(song("雨のうた", "rain0000000", "4:02"), wind)))
        assertEquals(WATCH + "earring0000", find("Yozorano Kaze", 242_760, listOf(song("夜空のイヤリング", "earring0000", "4:02"), wind)))
        // So is a word run into the next where kanji meet kanji or katakana katakana: ナツマツリ for "Matsuri", in ナツマツリの夜
        // too, 夏祭りの夜 for "Matsurino", and トーキョーマツリ, "tookyoomatsuri", for "Tokyo" with its long vowels.
        assertEquals(WATCH + "festival000", find("Matsuri Story", 242_760, listOf(song("ナツマツリ", "festival000", "4:02"), song("祭りの夜", "night000000", "4:07"))))
        assertEquals(WATCH + "festival000", find("Matsuri Story", 242_760, listOf(song("ナツマツリの夜", "festival000", "4:02"), song("祭りの夜", "night000000", "4:07"))))
        assertEquals(WATCH + "festival000", find("Matsurino Kaze", 242_760, listOf(song("夏祭りの夜", "festival000", "4:02"), wind)))
        assertEquals(WATCH + "festival000", find("Tokyo Kaze", 242_760, listOf(song("トーキョーマツリ", "festival000", "4:02"), wind)))
        // 恋心 reads "koigokoro", one word, but 恋 alone is "koi"; 千本桜, "senbonzakura", has 千本, "senbon".
        assertEquals(WATCH + "heart000000", find("Koi Kaze", 242_760, listOf(song("恋心のうた", "heart000000", "4:02"), wind)))
        assertEquals(WATCH + "cherry00000", find("Senbon Kaze", 242_760, listOf(song("千本桜のうた", "cherry00000", "4:02"), wind)))
    }

    @Test
    fun aHiraganaWordThatIsTheTitlesWordsRunTogetherReadsAsTheTitle() {
        // なつのひ reads "natsuno hi", and hiragana isn't cut: "natsuno" is "Natsu no" run together, so 夏のうた, "natsu no uta",
        // beside it doesn't rule it out, either way round.
        val summer = song("夏のうた", "summer00000", "4:07")
        assertEquals(WATCH + "day00000000", find("Natsu no Hi", 242_760, listOf(song("なつのひ", "day00000000", "4:02"), summer)))
        assertEquals(WATCH + "day00000000", find("Natsu no Hi", 242_760, listOf(summer, song("なつのひ", "day00000000", "4:02"))))
        // ほしぞら and はなび are read word by word, "hoshi zo ra" and "hana bi", so they're the title's words already.
        assertEquals(WATCH + "starry00000", find("Hoshi Zora", 242_760, listOf(song("ほしぞら", "starry00000", "4:02"), song("星のうた", "star0000000", "4:07"))))
        assertEquals(WATCH + "fireworks00", find("Hana Bi", 242_760, listOf(song("花のうた", "flower00000", "4:07"), song("はなび", "fireworks00", "4:02"))))
        // はなし, "hanashi", is no words of "Hana Kaze" run together: it's still ruled out.
        assertEquals(null, find("Hana Kaze", 242_760, listOf(song("はなしのつづき", "story000000", "4:02"), song("風になる", "wind0000000", "4:07"))))
    }

    @Test
    fun aNameIsReadCutByCutOnlyAsFarAsItsLettersPayFor() {
        // Each cut of カメラ 16 times over reads its 48 letters again: 2,000 letters pay for its first 41 cuts of 47, and
        // none of them reads "ame". The cuts it can't pay for are no reason to think it's the song, so it's ruled out, as
        // 15 times over, read cut by cut, is.
        val rain = song("雨の夜", "rain0000000", "3:59")
        assertEquals(null, find("Ame Story", 242_760, listOf(rain, song("カメラ".repeat(16), "camera00000", "4:00"))))
        assertEquals(null, find("Ame Story", 242_760, listOf(rain, song("カメラ".repeat(15), "camera00000", "4:00"))))
        // アメ before カメラ 16 times over, 50 letters, reads "ame" at its second cut, one paid for: it may be the song. After
        // it, アメ is at the 48th cut, past the 40 paid for, so nothing says so and it's ruled out too.
        assertEquals(WATCH + "camera00000", find("Ame Story", 242_760, listOf(rain, song("アメ" + "カメラ".repeat(16), "camera00000", "4:00"))))
        assertEquals(null, find("Ame Story", 242_760, listOf(rain, song("カメラ".repeat(16) + "アメ", "camera00000", "4:00"))))
        // Cuts stop where the kanji or katakana do: 亀, "kame", and カメラ before の are read whole, and ruled out.
        assertEquals(null, find("Ame Story", 242_760, listOf(rain, song("亀のうた", "turtle00000", "4:00"))))
        assertEquals(null, find("Ame Story", 242_760, listOf(rain, song("カメラのうた", "camera00000", "4:00"))))
    }

    @Test
    fun aReadingWordThatIsOnlyTheTitlesShortWordsRunTogetherIsNotTheTitle() {
        // 縄 reads "nawa", "Na wa" of "Kimi no Na wa" run together, but with no word of the title a reading can say
        // something by: beside 君のうた, "kimi no uta", it's another song, either way round. きみのなは is the title's words.
        val you = song("君のうた", "you00000000", "4:07")
        assertEquals(null, find("Kimi no Na wa", 242_760, listOf(song("縄のうた", "rope0000000", "4:02"), you)))
        assertEquals(null, find("Kimi no Na wa", 242_760, listOf(you, song("縄のうた", "rope0000000", "4:02"))))
        assertEquals(WATCH + "name0000000", find("Kimi no Na wa", 242_760, listOf(song("きみのなは", "name0000000", "4:02"), you)))
        // 物 reads "mono", "Mo no" of "Mo no Kaze", beside 風のうた, "kaze no uta": another song. For "Mono Kaze" it's the title's.
        val wind = song("風のうた", "windsong000", "4:07")
        assertEquals(null, find("Mo no Kaze", 242_760, listOf(song("物のうた", "tale0000000", "4:02"), wind)))
        assertEquals(null, find("Mo no Kaze", 242_760, listOf(wind, song("物のうた", "tale0000000", "4:02"))))
        assertEquals(WATCH + "tale0000000", find("Mono Kaze", 242_760, listOf(song("物のうた", "tale0000000", "4:02"), wind)))
        // こいのうた reads "koinouta", "Koi no Uta" run together: "koi" and "uta", three letters, are words a reading says
        // something by, beside 恋のうた, "koi no uta".
        assertEquals(WATCH + "lovesong000", find("Koi no Uta", 242_760, listOf(song("こいのうた", "lovesong000", "4:02"), song("恋のうた", "love0000000", "4:07"))))
        // ようこそ reads "youkoso", "Yoko So" run together with its long vowel written short, beside 横のうた, "yoko no uta".
        val side = song("横のうた", "side0000000", "4:07")
        assertEquals(WATCH + "welcome0000", find("Yoko So", 242_760, listOf(song("ようこそ", "welcome0000", "4:02"), side)))
        assertEquals(WATCH + "welcome0000", find("Yoko So", 242_760, listOf(side, song("ようこそ", "welcome0000", "4:02"))))
    }

    @Test
    fun aKanjiWrittenTheOldWayOrAsChinaSimplifiesItIsTheSameKanji() {
        // 櫻 is 桜 and 氣 is 気 as Japan wrote them before 1946. Simplifying makes 櫻 樱 and 氣 气, not 桜 or 気, but Japan's
        // table of old forms says each is the other: the row may be the song.
        assertEquals(WATCH + "sakura00000", find(LIFETIME, 263_760, listOf(song("桜", "sakura00000", "4:23")), listOf(video("櫻", "named000000", "4:06")), native = "櫻"))
        assertEquals(WATCH + "spirit00000", find(LIFETIME, 263_760, listOf(song("氣", "spirit00000", "4:23")), listOf(video("気", "named000000", "4:06")), native = "気"))
        // 樱 is 櫻 as China simplifies it, so it's 桜 too, either way round; and 竜 is how Japan writes 龍, which China writes 龙.
        assertEquals(WATCH + "sakura00000", find(LIFETIME, 263_760, listOf(song("樱", "sakura00000", "4:23")), listOf(video("桜", "named000000", "4:06")), native = "桜"))
        assertEquals(WATCH + "sakura00000", find(LIFETIME, 263_760, listOf(song("桜", "sakura00000", "4:23")), listOf(video("樱", "named000000", "4:06")), native = "樱"))
        assertEquals(WATCH + "dragon00000", find(LIFETIME, 263_760, listOf(song("竜", "dragon00000", "4:23")), listOf(video("龍", "named000000", "4:06")), native = "龍"))
        // Traditional and simplified are still one: 愛 and 爱, 戰 and 战, and Japan's 戦 beside either.
        assertEquals(WATCH + "love0000000", find(LIFETIME, 263_760, listOf(song("爱", "love0000000", "4:23")), listOf(video("愛", "named000000", "4:06")), native = "愛"))
        assertEquals(WATCH + "war00000000", find(LIFETIME, 263_760, listOf(song("战", "war00000000", "4:23")), listOf(video("戰", "named000000", "4:06")), native = "戰"))
        assertEquals(WATCH + "war00000000", find(LIFETIME, 263_760, listOf(song("戦", "war00000000", "4:23")), listOf(video("战", "named000000", "4:06")), native = "战"))
        // Once another row is ruled out, it's still one that shares a kanji with the song's name.
        assertEquals(WATCH + "sakura00000", find(LIFETIME, 263_760, listOf(song("共同渡過", "other000000", "4:23"), song("桜", "sakura00000", "4:22")),
            listOf(video("櫻", "named000000", "4:06")), native = "櫻"))
        // Said alike is no form of the other: 飴 and 雨 are both "ame" in Japanese, 滝 and 龍 "long" in Mandarin, and 季 and 記,
        // or 注 and 駐, "ki" and "ji", or "chuu" and "zhu", in both.
        assertEquals(WATCH + "named000000", find(LIFETIME, 263_760, listOf(song("飴", "candy000000", "4:23")), listOf(video("雨", "named000000", "4:06")), native = "雨"))
        assertEquals(WATCH + "named000000", find(LIFETIME, 263_760, listOf(song("滝", "falls000000", "4:23")), listOf(video("龍", "named000000", "4:06")), native = "龍"))
        assertEquals(WATCH + "named000000", find(LIFETIME, 263_760, listOf(song("季", "season00000", "4:23")), listOf(video("記", "named000000", "4:06")), native = "記"))
        assertEquals(WATCH + "named000000", find(LIFETIME, 263_760, listOf(song("駐", "stay0000000", "4:23")), listOf(video("注", "named000000", "4:06")), native = "注"))
        // 鹰 is 鷹 simplified, another kanji than 樱, though Mandarin says both "ying".
        assertEquals(WATCH + "named000000", find(LIFETIME, 263_760, listOf(song("鹰", "hawk0000000", "4:23")), listOf(video("樱", "named000000", "4:06")), native = "樱"))
    }

    @Test
    fun aRowAStoreThatFailedCouldNameIsNotRuledOut() {
        // Japan's store could have named the song as the row does, in kanji or in kana: it isn't ruled out.
        val other = song("共同渡過", "other000000", "4:23")
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(other), listOf(video("今生今世", "named000000", "4:06")), native = "今生今世",
            failing = "JP"))
        assertEquals(WATCH + "jealous0000", find(EARRING, 242_760, listOf(song("星空のイヤリング", "earring0000", "3:59"), song("ジェラス", "jealous0000", "4:00")),
            failing = "JP"))
        // Nor left out once another row is: Taiwan's store could have named the song 花火, while Japan's answered, without ジェラス.
        assertEquals(WATCH + "fireworks00", find(EARRING, 242_760, listOf(song("星空のイヤリング", "earring0000", "3:59"), song("ジェラス", "jealous0000", "4:00"),
            song("花火", "fireworks00", "4:01")), failing = "TW"))
        // Nor ruled out beside a named take when Japan's lookup failed and could still name the candidate's kanji.
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(song("偽の歌 (ライブ)", "live0000000", "4:23"), song("別の歌", "other000000", "4:23")),
            native = "偽の歌", failing = "JP"))
        // Nor ruled out alone by disjoint kanji or romaji-kana checks when Japan's lookup failed.
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(other), native = "今生今世", failing = "JP"))
        assertEquals(WATCH + "sayonara000", find("Kimini Mune Kyun", 263_760, listOf(song("さよなら", "sayonara000", "4:23")), failing = "JP"))
    }

    // Before Android 10, there's no telling 戀愛 is 恋爱 simplified: no row is ruled out by its kanji.
    @Test
    @Config(sdk = [28])
    fun beforeAndroidTenNoRowIsRuledOutByItsKanji() {
        assertEquals(WATCH + "simple00000", find(LIFETIME, 263_760, listOf(song("恋爱", "simple00000", "4:23")), listOf(video("戀愛", "named000000", "4:06")), native = "戀愛"))
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(song("共同渡過", "other000000", "4:23")), listOf(video("今生今世", "named000000", "4:06")),
            native = "今生今世"))
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(song("共同渡過", "other000000", "4:23")), native = "今生今世"))
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(song("偽の歌 (ライブ)", "live0000000", "4:23"), song("別の歌", "other000000", "4:23")),
            native = "偽の歌"))
        // Its reading still rules a row out.
        assertEquals(null, find(EARRING, 242_760, listOf(song("星空のイヤリング", "earring0000", "3:59"), song("ジェラス", "jealous0000", "4:00"))))
    }

    @Test
    @Config(sdk = [29])
    fun androidTenAlreadyRulesOutARowInOtherKanji() {
        assertEquals(WATCH + "named000000", find(LIFETIME, 263_760, listOf(song("共同渡過", "other000000", "4:23")), listOf(video("今生今世", "named000000", "4:06")),
            native = "今生今世"))
        assertEquals(null, find(LIFETIME, 263_760, listOf(song("共同渡過", "other000000", "4:23")), native = "今生今世"))
        assertEquals(null, find(LIFETIME, 263_760, listOf(song("偽の歌 (ライブ)", "live0000000", "4:23"), song("別の歌", "other000000", "4:23")),
            native = "偽の歌"))
    }

    @Test
    fun aNamedRowWithoutALengthStillOpensWhenTheLinkHasOne() {
        val noLength = row("偽の歌", "$SINGER • Album", "nolength000")
        val wrongLength = song("偽の歌", "wrong000000", "4:40", artist = SINGER, album = "Other Album")
        assertEquals(WATCH + "nolength000", find("Fake Song", 220_000, listOf(wrongLength, noLength), native = "偽の歌", linkMs = 200_000))
    }

    @Test
    fun aThreeLetterRunTogetherReadingStillMatchesItsTitle() {
        // "こい" reads as three-letter "koi", matching "Kou i" once "ou" shortens to "o" at READ_WORD == 3.
        val beside = song("よぞら", "beside00000", "4:02")
        val koi = song("こい", "koi00000000", "4:00")
        assertEquals(WATCH + "koi00000000", find("Kou i Yozora", 242_760, listOf(koi, beside)))
    }

    @Test
    fun aRowInOtherKanjiThanTheStoresNameIsNotTheSongBesideThatName() {
        val other = song("共同渡過", "other000000", "4:23")
        val kana = song("こんじょう", "kana0000000", "4:22")
        val named = video("今生今世", "named000000", "4:06")
        assertEquals(WATCH + "named000000", find(LIFETIME, 263_760, listOf(other), listOf(named), native = "今生今世"))
        // A song row of that name, of any length, says it too.
        assertEquals(null, find(LIFETIME, 263_760, listOf(other, song("今生今世", "named000000", "4:40")), native = "今生今世"))
        // Disjoint kanji are rejected even without the named result, while without the store's kanji name the row still opens.
        assertEquals(null, find(LIFETIME, 263_760, listOf(other), native = "今生今世"))
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(other), listOf(named)))
        // Without a result by the artist carrying the store's name, a kana row behind the disjoint-kanji row still opens,
        // and another artist's named row or video does not rule that kana row out.
        assertEquals(WATCH + "kana0000000", find(LIFETIME, 263_760, listOf(other, kana), native = "今生今世"))
        assertEquals(null, find(LIFETIME, 263_760, listOf(other, kana, song("今生今世", "named000000", "4:40")), native = "今生今世"))
        assertEquals(WATCH + "kana0000000", find(LIFETIME, 263_760, listOf(other, kana, song("今生今世", "named000000", "4:40", artist = "Other Singer")), native = "今生今世"))
        assertEquals(WATCH + "kana0000000", find(LIFETIME, 263_760, listOf(other, kana), listOf(video("今生今世", "named000000", "4:06", channel = "Other Singer")), native = "今生今世"))
        // A shared kanji, one written the other way, or a part in kana, may be the song written otherwise.
        assertEquals(WATCH + "shared00000", find(LIFETIME, 263_760, listOf(song("今世情", "shared00000", "4:23")), listOf(named), native = "今生今世"))
        assertEquals(WATCH + "simple00000", find(LIFETIME, 263_760, listOf(song("恋爱", "simple00000", "4:23")), listOf(video("戀愛", "named000000", "4:06")), native = "戀愛"))
        assertEquals(WATCH + "kana0000000", find(LIFETIME, 263_760, listOf(song("こんじょう", "kana0000000", "4:23")), listOf(named), native = "今生今世"))
    }

    // A row credited only as Taiwan's store credits the artist, under the link's own title, opens as Apple's recording though the
    // link, a shorter edit, is 20 seconds off: the name Apple gives the artist there and the same title are enough.
    @Test
    fun aRegionalCreditAndTheSameTitleOpenAnAppleLengthRowAShorterLinkIsOff() {
        val row = song("Fake Song", "regional000", "3:40", artist = SINGER)
        assertEquals(WATCH + "regional000", find("Fake Song", 220_000, listOf(row), native = "偽の歌", linkMs = 200_000, aliases = emptySet()))
        // Under another title, nothing says it's the song.
        assertEquals(null, find("Fake Song", 220_000, listOf(song("Fake Song Two", "regional000", "3:40", artist = SINGER)), native = "偽の歌",
            linkMs = 200_000, aliases = emptySet()))
    }

    @Test
    fun strictHepburnRomajiWithGeminateAndNasalCodasRejectsUnrelatedKana() {
        val unrelated = listOf(song("さよなら", "sayonara000", "4:23"))
        // Syllabic n before consonant and at word end, m before b/p/m, geminate consonant, and t before ch.
        assertEquals(null, find("Shinkai Shimbun Kitte Matcha Kyun", 263_760, unrelated))
        assertEquals(null, find("Kondo Kyun", 263_760, unrelated))
        // Standalone single-letter vowel morae ("Kou i", "Kyou no Uta") still count as strict Hepburn.
        assertEquals(null, find("Kou i Kyun", 263_760, unrelated))
        assertEquals(null, find("Kyou no Uta", 263_760, unrelated))
        // Non-Hepburn coda ("m" before "k", trailing "m", "n" before "y", or bare trailing "t") is not treated as unambiguous romaji.
        assertEquals(WATCH + "sayonara000", find("Kimko Kyun", 263_760, unrelated))
        assertEquals(WATCH + "sayonara000", find("Kim Kyun", 263_760, unrelated))
        assertEquals(WATCH + "sayonara000", find("Kiny Kyun", 263_760, unrelated))
        assertEquals(WATCH + "sayonara000", find("Kimi Mat Kyun", 263_760, unrelated))
    }

    private companion object {
        const val SINGER = "假歌手"
        const val LATIN_SINGER = "Fake Singer"
        const val EARRING = "Hoshizora no Earring"
        const val LIFETIME = "Fake Lifetime"
        const val WATCH = "https://music.youtube.com/watch?v="
        const val VIDEOS = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="
    }
}
