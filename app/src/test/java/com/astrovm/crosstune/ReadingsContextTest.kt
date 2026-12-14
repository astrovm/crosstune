package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Kana and kanji whose word the words around them decide, read the same with IPADIC alone and with UniDic: each line
 * with its romaji and each word it shows with what a tap looks up.
 */
@RunWith(RobolectricTestRunner::class)
class ReadingsContextTest {

    private fun read(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().romanized to
        Readings.words(line, Script.JAPANESE).joinToString("|") { "${it.text}=${it.lookup}" }

    private fun assertBothRead(cases: List<Pair<String, Pair<String, String>>>) {
        for ((line, expected) in cases) {
            assertEquals(line, listOf(expected, expected), listOf(read(line), TestUniDic.reading { read(line) }))
        }
    }

    private fun kanaOf(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().kana

    @Test
    fun aSealAfterAnActInKanjiIsIn() {
        // A seal stamped for an act: 確認印 and 合格印, as JMdict's 訂正印 and 受領印 read.
        val cases = listOf(
            "確認印" to "かくにんいん", "合格印" to "ごうかくいん", "書類に確認印を押す" to "しょるいにかくにんいんをおす",
            "検査印" to "けんさいん", "訂正印" to "ていせいいん", "受領印" to "じゅりょういん", "承認印" to "しょうにんいん",
            // A mark after a thing, in katakana, or alone after の, as before.
            "星印" to "ほしじるし", "日の丸印" to "ひのまるじるし", "チェック印" to "チェックじるし", "愛の印" to "あいのしるし",
            "目印" to "めじるし", "矢印" to "やじるし", "消印" to "けしいん", "丸印" to "まるじるし"
        )
        fun check() {
            for ((line, kana) in cases) assertEquals(line, kana, kanaOf(line))
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun kaOrMaAndDoAtTheStartOfALineAreTheCornerOrTheWindow() {
        assertBothRead(
            listOf(
                "かどいつもまがる" to ("kado itsumo magaru" to "かど=かど|いつも=いつも|まがる=まがる"),
                "かどいつも" to ("kado itsumo" to "かど=かど|いつも=いつも"),
                "まどいつも" to ("mado itsumo" to "まど=まど|いつも=いつも"),
                "かどを曲がる" to ("kado o magaru" to "かど=かど|を=を|曲がる=曲がる"),
                "まどを開けて" to ("mado o akete" to "まど=まど|を=を|開けて=開ける"),
                "、かどいつも" to ("、 kado itsumo" to "かど=かど|いつも=いつも"),
                // After a verb, ど is "even though"; after a word, か ends a question.
                "待てどいつも" to ("matedo itsumo" to "待てど=待つ|いつも=いつも"),
                "あるかどいつも？" to ("aru ka doitsu mo？" to "ある=ある|か=か|どいつ=どいつ|も=も")
            )
        )
    }

    @Test
    fun aCertainCornerIsTurnedAndANameWithKunIsAPerson() {
        assertBothRead(
            listOf(
                "あるかどいつも曲がる" to ("aru kado itsumo magaru" to "ある=ある|かど=かど|いつも=いつも|曲がる=曲がる"),
                "田中君のかどいつも" to ("tanakakun no ka doitsu mo" to "田中君=田中|の=の|か=か|どいつ=どいつ|も=も"),
                "健太君のかどいつも" to ("kentakun no ka doitsu mo" to "健太君=健太|の=の|か=か|どいつ=どいつ|も=も"),
                "健太くんのかどいつも" to ("kentakun no ka doitsu mo" to "健太くん=健太|の=の|か=か|どいつ=どいつ|も=も")
            )
        )
    }

    @Test
    fun iiAfterDemoIsTheVerbAfterAnObject() {
        // The adjective takes no object: before a comma, それをここでもいい is 言い, said here and there.
        assertBothRead(
            listOf(
                "それをここでもいい、あそこでもいった。" to ("sore o koko demo ii、 asoko demo itta。" to
                    "それ=それ|を=を|ここ=ここ|でも=でも|いい=いう|あそこ=あそこ|でも=でも|いった=いう"),
                "誰でもいい、君でも" to ("dare demo ii、 kimi de mo" to "誰=誰|でも=でも|いい=いい|君=君|で=で|も=も"),
                "歌を歌う、誰でもいい" to ("uta o utau、 dare demo ii" to "歌=歌|を=を|歌う=歌う|誰=誰|でも=でも|いい=いい")
            )
        )
    }

    @Test
    fun aShiftedAdjectiveStartingALineGoesOnAsOnlyAnAdjectiveCan() {
        assertBothRead(
            listOf(
                "おせえかも" to ("osee kamo" to "おせえ=おそい|かも=かも"),
                "いてえまま" to ("itee mama" to "いてえ=いたい|まま=まま"),
                "頭がいてえと思った" to ("atama ga itee to omotta" to "頭=頭|が=が|いてえ=いたい|と=と|思った=思う"),
                "いてえと思う" to ("itee to omou" to "いてえ=いたい|と=と|思う=思う")
            )
        )
    }

    @Test
    fun yaOrHaBeforeEeAfterAWordStaysAParticle() {
        assertBothRead(
            listOf(
                "君やええ" to ("kimi ya ee" to "君=君|や=や|ええ=いい"),
                "僕やええ" to ("boku ya ee" to "僕=僕|や=や|ええ=いい"),
                "あなたやええ" to ("anata ya ee" to "あなた=あなた|や=や|ええ=いい"),
                "彼やええ" to ("kare ya ee" to "彼=彼|や=や|ええ=いい"),
                "それやええ" to ("sore ya ee" to "それ=それ|や=や|ええ=いい"),
                "犬やええ" to ("inu ya ee" to "犬=犬|や=や|ええ=いい"),
                "君のはええんだよ" to ("kimi no wa ee nda yo" to "君=君|の=の|は=は|ええ=いい|んだ=ん|よ=よ"),
                "何でもはええとは言えない" to ("nan demo wa ee to wa ienai" to "何=何|でも=でも|は=は|ええ=いい|と=と|は=は|言えない=言える"),
                "誰でもはええとは言えない" to ("dare demo wa ee to wa ienai" to "誰=誰|でも=でも|は=は|ええ=いい|と=と|は=は|言えない=言える"),
                "君はええとは言えない" to ("kimi wa ee to wa ienai" to "君=君|は=は|ええ=いい|と=と|は=は|言えない=言える"),
                // でも after a question word right before it is "any"; after another pronoun, "even": even you aren't quick.
                "俺何でもはええわけやない" to ("ore nan demo wa ee wake ya nai" to "俺=俺|何=何|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
                "なにあんたでもはええわけやない" to ("nani anta demo haee wake ya nai" to "なに=なに|あんた=あんた|でも=でも|はええ=はやい|わけ=わけ|や=や|ない=ない"),
                // Alone, at the start of a line, they're the words they spell; ええと is the filler.
                "ええと、それは" to ("e eto、 sore wa" to "え=え|えと=えと|それ=それ|は=は")
            )
        )
    }

    @Test
    fun aShiftedAdjectiveDrawnOutWithASmallEIsTheAdjective() {
        assertBothRead(
            listOf(
                "うめぇ" to ("umee" to "うめぇ=うまい"),
                "つえぇ" to ("tsuee" to "つえぇ=つよい"),
                "強ぇ" to ("tsuee" to "強ぇ=強い"),
                "痛ぇ" to ("itee" to "痛ぇ=痛い"),
                // A noun before a particle or another word stays the noun drawn out, as with a long mark.
                "あめぇが欲しい" to ("amee ga hoshii" to "あめぇ=あめ|が=が|欲しい=欲しい"),
                "あめーが欲しい" to ("amee ga hoshii" to "あめー=あめ|が=が|欲しい=欲しい")
            )
        )
    }

    @Test
    fun itaiAfterAThingsGaHurts() {
        assertBothRead(
            listOf(
                "頭がいたい" to ("atama ga itai" to "頭=頭|が=が|いたい=いたい"),
                "足だけがいたいよ" to ("ashi dake ga itai yo" to "足=足|だけ=だけ|が=が|いたい=いたい|よ=よ"),
                // A person can want to be somewhere.
                "君がいたい" to ("kimi ga itai" to "君=君|が=が|いたい=いる"),
                "ここにいたい" to ("koko ni itai" to "ここ=ここ|に=に|いたい=いる")
            )
        )
    }
}
