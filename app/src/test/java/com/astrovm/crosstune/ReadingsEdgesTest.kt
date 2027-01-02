package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The first and last letter of each script's block, and other lines at the edge of what Readings reads. */
@RunWith(RobolectricTestRunner::class)
class ReadingsEdgesTest {

    @Test
    fun eachKanaBlockIsJapaneseFromItsFirstLetterToItsLast() {
        for (kana in listOf('ぁ', 'ゟ', 'ァ', 'ヿ', 'ｦ', 'ﾝ')) assertEquals("$kana", Script.JAPANESE, Readings.scriptOf(listOf("$kana")))
        for (other in listOf('぀', '㄀', '･', 'ﾞ')) assertNull("$other", Readings.scriptOf(listOf("$other")))
    }

    @Test
    fun theMarksKeptWithTheKanaMakeNoSongJapanese() {
        // Nor does a place there no letter has yet, \u3097.
        for (mark in listOf('・', '゠', 'ー', 'ｰ', '゛', '゜', '\u3099', '\u309a', '\u3097')) {
            assertEquals("$mark", Script.CHINESE, Readings.scriptOf(listOf("我爱你${mark}我想你")))
            assertNull("$mark", Readings.scriptOf(listOf("Hello${mark}World")))
            assertEquals("$mark", Script.JAPANESE, Readings.scriptOf(listOf("Hello${mark}World", "ゝ")))
        }
    }

    @Test
    fun aKatakanaWordDrawnOutRightAfterAKanjiStaysInKatakana() {
        fun parts(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().parts
        assertEquals(listOf(Ruby("心", "こころ"), Ruby("ダァイスキ")), parts("心ダァイスキ").map { Ruby(it.text, it.reading) })
        assertEquals(listOf(Ruby("空", "そら"), Ruby("ウメェ")), parts("空ウメェ").map { Ruby(it.text, it.reading) })
    }

    @Test
    fun aKanjiTheDictionaryHasNoReadingForStaysAsItIs() {
        // 哀 is only in it as 哀しい. Its reading there is "*", which isn't one.
        val read = Readings.of(listOf("哀してゐる"), Script.JAPANESE).single()
        assertEquals(listOf(null), read.parts.map { it.reading })
        assertEquals("哀shite iru", read.romanized)
    }

    @Test
    fun aNumberBeforeAKanjiOfTwoCharsStaysInDigits() {
        fun romaji(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().romanized
        // The first and last of those Unicode added later, and those kept apart for names.
        for (kanji in listOf("𠮟", "\uD840\uDC00", "\uD8BF\uDFFD", "\uF900", "\uFAFF")) assertEquals("kimi 1", romaji("君１$kanji").take(6))
        for (other in listOf("\uD83D\uDE00", "\uD83F\uDFFF", "\uD8BF\uDFFE", "\uF8FF", "\uFB00", "\uD840")) assertEquals("kimi ichi", romaji("君１$other").take(9))
    }

    @Test
    fun eachHangulBlockIsKoreanFromItsFirstLetterToItsLast() {
        for (letter in listOf('가', '힣', 'ᄀ', 'ᇿ', '㄰', '㆏')) assertEquals("$letter", Script.KOREAN, Readings.scriptOf(listOf("$letter")))
        for (other in listOf('꯿', '힤', 'ჿ', 'ሀ', 'ㄯ', '㆐')) assertNull("$other", Readings.scriptOf(listOf("$other")))
    }

    @Test
    fun eachHanBlockIsChineseFromItsFirstLetterToItsLast() {
        for (han in listOf('一', '鿿', '㐀', '䶿')) assertEquals("$han", Script.CHINESE, Readings.scriptOf(listOf("$han")))
        for (other in listOf('䷿', 'ꀀ', '㏿', '䷀')) assertNull("$other", Readings.scriptOf(listOf("$other")))
    }

    @Test
    fun aOneNextToTheFirstOrLastBopomofoOfEitherBlockIsReadAsBopomofo() {
        val lines = listOf("ㄅ一", "一ㄯ", "ㆠ一", "一ㆿ")
        for (line in Readings.of(lines, Script.CHINESE)) assertEquals(line.toString(), listOf(null), line.parts.map { it.reading }.distinct())
        // Past either end, 一 is the kanji, read yi.
        val past = Readings.of(listOf("一㄰", "㄄一", "一\u31C0"), Script.CHINESE)
        for (line in past) assertNotNull(line.toString(), line.parts.single { it.text == "一" }.reading)
    }

    @Test
    fun theFirstAndLastKatakanaWithAHiraganaTwinBecomeIt() {
        assertEquals("ぁゖ", Readings.hiragana("ァヶ"))
        assertEquals("ヷヸ", Readings.hiragana("ヷヸ"))
    }

    @Test
    fun aKatakanaWordEndingInTheBlocksLastLetterIsWhatTheSideIsOf() {
        // After a word in katakana, 側 is the side of it, がわ, not そば, near.
        assertEquals("ワヺがわに", Readings.of(listOf("ワヺ側に"), Script.JAPANESE).single().reading)
        // The dot after it is no katakana: 側 there is near, そば.
        assertEquals("わ・そばに", Readings.of(listOf("ワ・側に"), Script.JAPANESE).single().reading)
    }

    @Test
    fun kanaAfterAKanjiEndingInTheBlocksLastKatakanaIsLeftAsTheDictionaryHasIt() {
        // ヺ has no hiragana, so with it the line can't be read in hiragana either, and stays as written.
        assertEquals("よるニヺ", Readings.of(listOf("夜ニヺ"), Script.JAPANESE).single().reading)
    }

    @Test
    fun aWordUniDicSaysWithじKeepsTheぢItIsListedWith() {
        // UniDic says おし縮める おしちじめる, and lists it おしちぢめる: the reading is spelled as listed.
        assertEquals("おしちぢめる", TestUniDic.reading { Readings.of(listOf("おし縮める"), Script.JAPANESE).single().reading })
    }

    @Test
    fun kanaTheDictionaryCantReadInEitherFormStayAsWritten() {
        // Read again in hiragana, ぁゝた is no word either, and its piece still has a small katakana: it stays as written.
        assertEquals("ひかりァヽタ", Readings.of(listOf("光ァヽタ"), Script.JAPANESE).single().reading)
        // A dot and a long mark are no katakana: what the dictionary can't read there takes the reading in hiragana.
        assertEquals("よるに・ー", Readings.of(listOf("夜ニ・ー"), Script.JAPANESE).single().reading)
    }

    @Test
    fun anOldKanaWordReadsAsTodaysSpelling() {
        assertEquals("きょうははれ", Readings.of(listOf("けふは晴れ"), Script.JAPANESE).single().reading)
    }

    @Test
    fun aGivenReadingAfterTheFirstWordGoesWhereItsWritten() {
        val line = Readings.of(listOf("今日は歌（うた）を夢（ゆめ）に"), Script.JAPANESE).single()
        assertEquals(
            listOf(Ruby("今日", "きょう"), Ruby("は"), Ruby("歌", "うた"), Ruby("（うた）を"), Ruby("夢", "ゆめ"), Ruby("（ゆめ）に")),
            line.parts
        )
    }

    @Test
    fun aReadingGivenInBracketsIsSkippedForTheWordAfterIt() {
        val parts = listOf(Ruby("僕", "ぼく"), Ruby("の"), Ruby("歌", "うた"), Ruby("（うた）"), Ruby("声", "こえ"))
        assertEquals("ぼくのうたこえ", Readings.readAs(parts).reading)
    }

    @Test
    fun aReadingOverNoLettersReadsNothing() {
        assertEquals("きょうは", Readings.readAs(listOf(Ruby("今日", "きょう"), Ruby("", "x"), Ruby("は"))).reading)
    }

    @Test
    fun aKoreanLAfterAnLIsSaidL() {
        assertEquals("byeollo", Readings.of(listOf("별로"), Script.KOREAN).single().romanized)
    }

    // On an Android version of its own, so this is the first line written in Latin letters there, and its
    // transliterator is made for it.
    @Test
    @Config(sdk = [32])
    fun anUppercaseLetterSaidAsNothingIsLeftOut() {
        val (upper, lower) = Readings.of(listOf("ОБЪЁМ", "объём"), Script.CYRILLIC)
        assertEquals(lower.romanized, upper.romanized.lowercase())
    }

    // The first title simplified on Android 10 here, so its transliterator is made for it.
    @Test
    @Config(sdk = [29])
    fun fromAndroid10ATitleIsWrittenInSimplifiedCharacters() {
        assertEquals("小幸运", Readings.simplified("小幸運"))
    }
}
