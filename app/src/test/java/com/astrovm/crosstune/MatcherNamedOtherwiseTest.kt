package com.astrovm.crosstune

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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
     * The link says it's [linkMs] long.
     */
    private fun find(
        title: String, lengthMs: Long, songs: List<String>, videos: List<String> = emptyList(), native: String? = null,
        linkMs: Long = lengthMs, aliases: Set<String> = setOf(SINGER, LATIN_SINGER)
    ): String? {
        val us = """{"trackId":7,"trackName":"$title","artistName":"$LATIN_SINGER","collectionName":"Album","trackTimeMillis":$lengthMs}"""
        val there = native?.let { """{"trackId":7,"trackName":"$it","artistName":"$SINGER","collectionName":"Album","trackTimeMillis":$lengthMs}""" }
        fake.handler = { request ->
            val url = request.url
            val store = url.queryParameter("country").orEmpty()
            when {
                url.host == "itunes.apple.com" && url.encodedPath == "/search" -> FakeSpotify.html(request, """{"results":[${if (store == "US") us else ""}]}""")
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
    fun aRowInOtherKanjiThanTheStoresNameIsNotTheSongBesideThatName() {
        val other = song("共同渡過", "other000000", "4:23")
        val named = video("今生今世", "named000000", "4:06")
        assertEquals(WATCH + "named000000", find(LIFETIME, 263_760, listOf(other), listOf(named), native = "今生今世"))
        // A song row of that name, of any length, says it too.
        assertEquals(null, find(LIFETIME, 263_760, listOf(other, song("今生今世", "named000000", "4:40")), native = "今生今世"))
        // Without that name in the results, or without the store's, the row opens as before.
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(other), native = "今生今世"))
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(other), listOf(named)))
        // Nor does another artist's.
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(other, song("今生今世", "named000000", "4:40", artist = "Other Singer")), native = "今生今世"))
        assertEquals(WATCH + "other000000", find(LIFETIME, 263_760, listOf(other), listOf(video("今生今世", "named000000", "4:06", channel = "Other Singer")), native = "今生今世"))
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

    private companion object {
        const val SINGER = "假歌手"
        const val LATIN_SINGER = "Fake Singer"
        const val EARRING = "Hoshizora no Earring"
        const val LIFETIME = "Fake Lifetime"
        const val WATCH = "https://music.youtube.com/watch?v="
        const val VIDEOS = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="
    }
}
