package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun theSameAdjectiveCanEndTheLineOrDescribeWhatFollows() {
        fun checkAdjective(line: String, text: String, adjective: String) {
            val word = Readings.words(line, Script.JAPANESE).single { it.text == text }
            assertEquals(line, adjective, word.lookup)
            assertTrue(line, kanaOf(line).contains(text))
        }
        fun check() {
            for (line in listOf("ほんまかわええ", "超かわええ", "君かわええ", "めっちゃかわええなあ")) {
                checkAdjective(line, "かわええ", "かわいい")
            }
            for (line in listOf("君はあめえ話", "君はあめえ子")) checkAdjective(line, "あめえ", "あまい")
        }
        check()
        TestUniDic.reading(::check)
    }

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
                "誰であるかどいつも知らない" to ("daredearu ka doitsu mo shiranai" to "誰である=誰|か=か|どいつ=どいつ|も=も|知らない=知る"),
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
                "それをここでもいい続ける" to ("sore o koko demo iitsuzukeru" to "それ=それ|を=を|ここ=ここ|でも=でも|いい続ける=いう"),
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
                // After よ, ねえ asks for agreement. It doesn't negate a verb.
                "すげえよねえ" to ("sugee yo nee" to "すげえ=すごい|よ=よ|ねえ=ねえ"),
                "すげえとは言えない" to ("sugee to wa ienai" to "すげえ=すごい|と=と|は=は|言えない=言える"),
                "頭がいてえと思った" to ("atama ga itee to omotta" to "頭=頭|が=が|いてえ=いたい|と=と|思った=思う"),
                "いてえと思う" to ("itee to omou" to "いてえ=いたい|と=と|思う=思う")
            )
        )
    }

    @Test
    fun aKanaAdjectiveAfterMajiKeepsItsFirstKanaAndItsDictionaryForm() {
        assertBothRead(
            listOf(
                "まじうざくない" to ("maji uzaku nai" to "まじ=まじ|うざく=うざい|ない=ない"),
                "まじうざいんだ" to ("maji uzai nda" to "まじ=まじ|うざい=うざい|んだ=ん"),
                "まじきもいよ" to ("maji kimoi yo" to "まじ=まじ|きもい=きもい|よ=よ"),
                "まじきもい" to ("maji kimoi" to "まじ=まじ|きもい=きもい"),
                "まじきもくない" to ("maji kimoku nai" to "まじ=まじ|きもく=きもい|ない=ない"),
                "まじきもいんだ" to ("maji kimoi nda" to "まじ=まじ|きもい=きもい|んだ=ん"),
                "まじえもいよ" to ("maji emoi yo" to "まじ=まじ|えもい=えもい|よ=よ"),
                "君はまじださい" to ("kimi wa maji dasai" to "君=君|は=は|まじ=まじ|ださい=ださい"),
                "マジうざくない" to ("maji uzaku nai" to "マジ=マジ|うざく=うざい|ない=ない")
            )
        )
    }

    @Test
    fun aKanaAdjectiveCanTakeANegativeOrAnExplanationOnItsOwn() {
        assertBothRead(
            listOf(
                "えもくない" to ("emoku nai" to "えもく=えもい|ない=ない"),
                "うざいんだよ" to ("uzai nda yo" to "うざい=うざい|んだ=ん|よ=よ"),
                "うざいのだ" to ("uzai noda" to "うざい=うざい|のだ=の"),
                "うざいんです" to ("uzai ndesu" to "うざい=うざい|んです=ん")
            )
        )
    }

    @Test
    fun aParticleOrAnExplanationCannotTakeTheStartOfTheNextWord() {
        val cases = listOf("うざいよのなか" to "よのなか", "うざいのだれ" to "だれ", "うざいのだめ" to "だめ")
        for ((line, last) in cases) {
            fun intact() = Readings.words(line, Script.JAPANESE).last().text.endsWith(last)
            assertTrue(line, intact())
            assertTrue(line, TestUniDic.reading(::intact))
        }
    }

    @Test
    fun majiKeepsItsEndingWhereNoAdjectiveFollows() {
        assertBothRead(
            listOf(
                "まじう" to ("majiu" to "まじう=まじ"),
                "まじうぞ" to ("majiu zo" to "まじう=まじ|ぞ=ぞ"),
                "まじき" to ("majiki" to "まじき=まじ"),
                "まじきものだ" to ("majiki mono da" to "まじき=まじ|もの=もの|だ=だ"),
                "まじきもいで" to ("majiki moide" to "まじき=まじ|もいで=もぐ"),
                "まじきもいだ" to ("majiki moida" to "まじき=まじ|もいだ=もぐ"),
                "あるまじき行為" to ("arumajiki kooi" to "あるまじき=ある|行為=行為")
            )
        )
    }

    @Test
    fun majiAlreadyOnItsOwnKeepsItsDictionaryReader() {
        fun check() {
            for (line in listOf("まじうざい", "君はまじうざいよね", "君 まじうざい", "本当、まじださい")) {
                val maji = Readings.words(line, Script.JAPANESE).single { it.text == "まじ" }
                assertEquals(line, listOf(Reader.IPADIC), maji.by)
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun changingAKanjiReadingKeepsTheAdjectiveAndItsLookup() {
        fun check() {
            val line = "本当、まじうざくない"
            val read = Readings.of(listOf(line), Script.JAPANESE)
            val fixed = Readings.corrected(read, listOf(ReadingFix(0, "本当", "ほんと", Reader.USER))).single()
            assertEquals("ほんと、まじうざくない", fixed.reading)
            assertEquals("honto、 maji uzaku nai", fixed.romanized)
            assertEquals(fixed.romanized, fixed.typed)
            val words = Readings.asShown(Readings.words(line, Script.JAPANESE), fixed.parts)
            assertEquals(listOf(Reader.USER), words.first().by)
            assertEquals("うざい", words.single { it.text == "うざく" }.lookupKana)
        }
        check()
        TestUniDic.reading(::check)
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
                "はええとは言えない" to ("haee to wa ienai" to "はええ=はやい|と=と|は=は|言えない=言える"),
                "よええんだ" to ("yoee nda" to "よええ=よわい|んだ=ん"),
                // Only は can come out of a noun here. Keep the name やえ whole.
                "やええんだ" to ("yae enda" to "やえ=やえ|えんだ=えむ"),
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
    fun aYoTheDictionaryTakesForAnAdjectiveIsNoParticleBeforeEe() {
        // After the filler まあ, the dictionaries don't take よ for a particle, so よええ is 弱い, as it is alone.
        assertBothRead(
            listOf(
                "まあよええよ" to ("maa yoee yo" to "まあ=まあ|よええ=よわい|よ=よ"),
                "まあよええ。" to ("maa yoee。" to "まあ=まあ|よええ=よわい")
            )
        )
    }

    @Test
    fun eeEndingThePhraseAfterTheCopulaDeIsIi() {
        // The dictionaries split ええ into two fillers after this で, which they tag as だ. It's いい, as after the particle で.
        assertBothRead(
            listOf(
                "静かでええ" to ("shizukade ee" to "静かで=静か|ええ=いい"),
                "好きでええ" to ("sukide ee" to "好きで=好き|ええ=いい"),
                "楽でええ" to ("rakude ee" to "楽で=楽|ええ=いい"),
                "元気でええ" to ("genkide ee" to "元気で=元気|ええ=いい"),
                "そのままでええ" to ("sonomamade ee" to "そのままで=そのまま|ええ=いい"),
                "一人でええ" to ("hitoride ee" to "一人で=一人|ええ=いい"),
                "綺麗でええ" to ("kireede ee" to "綺麗で=綺麗|ええ=いい"),
                "君はそのままでええ" to ("kimi wa sonomamade ee" to "君=君|は=は|そのままで=そのまま|ええ=いい"),
                "好きでええ、好きでええ" to ("sukide ee、 sukide ee" to "好きで=好き|ええ=いい|好きで=好き|ええ=いい"),
                // Where the dictionaries take ええ for the adjective already, or で for the particle, nothing changes.
                "これでええ" to ("kore de ee" to "これ=これ|で=で|ええ=いい"),
                "飲んでええ" to ("nonde ee" to "飲んで=飲む|ええ=いい"),
                "静かでええよ" to ("shizukade ee yo" to "静かで=静か|ええ=いい|よ=よ"),
                "静かでええ人" to ("shizukade ee hito" to "静かで=静か|ええ=いい|人=人"),
                "静かでええ。" to ("shizukade ee。" to "静かで=静か|ええ=いい"),
                // After a mark, or first, ええ is yes; ええと is the filler, and ねえ is ない.
                "静かで、ええ" to ("shizukade、 ee" to "静かで=静か|ええ=ええ"),
                "ええ、静かで" to ("ee、 shizukade" to "ええ=ええ|静かで=静か"),
                "静かでええと" to ("shizukade e eto" to "静かで=静か|え=え|えと=えと"),
                "静かでねえ" to ("shizukadenee" to "静かでねえ=静か")
            )
        )
    }

    @Test
    fun aReadingTheUserGivesKeepsEeAfterTheCopulaDeAsIi() {
        fun check() {
            val line = "本気でええ"
            val read = Readings.of(listOf(line), Script.JAPANESE)
            val fixed = Readings.corrected(read, listOf(ReadingFix(0, "本気", "まじ", Reader.USER))).single()
            assertEquals("majide ee", fixed.romanized)
            val shown = Readings.asShown(Readings.words(line, Script.JAPANESE), fixed.parts)
            assertEquals(listOf("本気で", "ええ"), shown.map { it.text })
            assertEquals(listOf(Reader.USER), shown.first().by)
            assertEquals("いい", shown.last().lookup)
        }
        check()
        TestUniDic.reading(::check)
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
                "頭がいたいから" to ("atama ga itai kara" to "頭=頭|が=が|いたい=いたい|から=から"),
                "頭がいたいけど" to ("atama ga itaikedo" to "頭=頭|が=が|いたいけど=いたい"),
                "足だけがいたいよ" to ("ashi dake ga itai yo" to "足=足|だけ=だけ|が=が|いたい=いたい|よ=よ"),
                // The cat can want to stay. Keep いる when the rest leaves that reading open.
                "猫がいたい場所" to ("neko ga itai basho" to "猫=猫|が=が|いたい=いる|場所=場所"),
                "猫がいたいけれど" to ("neko ga itaikeredo" to "猫=猫|が=が|いたいけれど=いる"),
                "猫がいたいと" to ("neko ga itai to" to "猫=猫|が=が|いたい=いる|と=と"),
                "君がいたい" to ("kimi ga itai" to "君=君|が=が|いたい=いる"),
                "ここにいたい" to ("koko ni itai" to "ここ=ここ|に=に|いたい=いる")
            )
        )
    }

    @Test
    fun aSmallEDoesNotChangeTheDictionaryReadingOfAnotherWord() {
        fun check() {
            val opened = Readings.words("扉が開いた", Script.JAPANESE).last()
            assertEquals("開く", opened.lookup)
            assertEquals("ひらく", opened.lookupKana)
            for (line in listOf("扉が開いた", "君が溢した")) {
                val words = Readings.words(line, Script.JAPANESE)
                for (adjective in listOf("強ぇ", "痛ぇ", "すげぇ")) {
                    val before = "$adjective。$line"
                    val after = "$line。$adjective"
                    assertEquals(before, words, Readings.words(before, Script.JAPANESE).takeLast(words.size))
                    assertEquals(after, words, Readings.words(after, Script.JAPANESE).take(words.size))
                }
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun theWordToTapStopsAtTheReadingInBrackets() {
        fun check() {
            for ((text, kana, lookup) in listOf(Triple("強", "つえ", "強い"), Triple("痛", "いて", "痛い"))) {
                for (brackets in listOf("（$kana）", "($kana)")) {
                    val line = "$text${brackets}ぇ"
                    val reading = Readings.of(listOf(line), Script.JAPANESE).single()
                    assertEquals(line, line, reading.parts.joinToString("") { it.text })
                    assertEquals(line, "${kana}ぇ", reading.reading)
                    assertEquals(line, Readings.romaji("${kana}ぇ"), reading.romanized)
                    assertEquals(line, reading.romanized, Readings.readAs(reading.parts).romanized)
                    val words = Readings.words(line, Script.JAPANESE)
                    assertEquals(line, listOf(text, "ぇ"), words.map { it.text })
                    assertEquals(line, listOf(lookup, "ぇ"), words.map { it.lookup })
                    assertEquals(line, kana, words.first().reading)
                    assertEquals(line, listOf(Reader.LYRICS), words.first().by)
                    // The study sheet finds the words in order in the original line, brackets included.
                    assertEquals(line, listOf(0, line.lastIndex), words.map { line.indexOf(it.text) })
                    // After the split, find the next given reading at its own place in the line.
                    val again = Readings.words("$line。月（るな）", Script.JAPANESE).last()
                    assertEquals(line, "月", again.text)
                    assertEquals(line, "るな", again.reading)
                    assertEquals(line, listOf(Reader.LYRICS), again.by)
                }
                // When the brackets cover the vowel too, it belongs to the same tap.
                val whole = "《${text}え》（${kana}え）"
                val word = Readings.words(whole, Script.JAPANESE).single()
                assertEquals(whole, "${text}え", word.text)
                assertEquals(whole, "${kana}え", word.reading)
                assertEquals(whole, lookup, word.lookup)
                assertEquals(whole, listOf(Reader.LYRICS), word.by)
                assertEquals(whole, Readings.of(listOf(whole), Script.JAPANESE).single().parts.joinToString("") { it.text })
            }
        }
        check()
        TestUniDic.reading(::check)
        assertBothRead(
            listOf(
                "一人（ひとり）だけ" to ("hitori dake" to "一人=一人|だけ=だけ"),
                "強ぇ。強（つえ）ぇ" to ("tsuee。 tsuee" to "強ぇ=強い|強=強い|ぇ=ぇ"),
                "強（つえ）え奴" to ("tsuee yatsu" to "強=強い|え=え|奴=奴"),
                "君の強（つえ）ぇ声" to ("kimi no tsuee koe" to "君=君|の=の|強=強い|ぇ=ぇ|声=声"),
                "悲（かな）しい。強ぇ" to ("kanashii。 tsuee" to "悲しい=悲しい|強ぇ=強い")
            )
        )
    }

    @Test
    fun dakeDoesNotHideWhoWantsToBeThereOrWhatHurts() {
        assertBothRead(
            listOf(
                "ここには僕だけがいたい" to ("koko ni wa boku dake ga itai" to "ここ=ここ|に=に|は=は|僕=僕|だけ=だけ|が=が|いたい=いる"),
                "ここには僕だけがいたいよ" to ("koko ni wa boku dake ga itai yo" to "ここ=ここ|に=に|は=は|僕=僕|だけ=だけ|が=が|いたい=いる|よ=よ"),
                "となりには君がいたいよ" to ("tonari ni wa kimi ga itai yo" to "となり=となり|に=に|は=は|君=君|が=が|いたい=いる|よ=よ"),
                // Without a place, 君がいたいよ can be a judgment about the person. Keep the dictionary's adjective.
                "君がいたいよ" to ("kimi ga itai yo" to "君=君|が=が|いたい=いたい|よ=よ"),
                "母だけがいたい" to ("haha dake ga itai" to "母=母|だけ=だけ|が=が|いたい=いる"),
                "君だけがいたい" to ("kimi dake ga itai" to "君=君|だけ=だけ|が=が|いたい=いる"),
                "僕たちだけがいたい" to ("bokutachi dake ga itai" to "僕たち=僕|だけ=だけ|が=が|いたい=いる"),
                "僕一人だけがいたい" to ("boku hitori dake ga itai" to "僕=僕|一人=一人|だけ=だけ|が=が|いたい=いる"),
                "兄さんだけがいたい" to ("niisan dake ga itai" to "兄さん=兄さん|だけ=だけ|が=が|いたい=いる"),
                "田中君だけがいたい" to ("tanakakun dake ga itai" to "田中君=田中|だけ=だけ|が=が|いたい=いる"),
                "足だけがいたい" to ("ashi dake ga itai" to "足=足|だけ=だけ|が=が|いたい=いたい"),
                "ここには足だけがいたいよ" to ("koko ni wa ashi dake ga itai yo" to "ここ=ここ|に=に|は=は|足=足|だけ=だけ|が=が|いたい=いたい|よ=よ"),
                "君の頭だけがいたい" to ("kimi no atama dake ga itai" to "君=君|の=の|頭=頭|だけ=だけ|が=が|いたい=いたい"),
                "足だけがいてえ" to ("ashi dake ga itee" to "足=足|だけ=だけ|が=が|いてえ=いたい"),
                // When the subject is on the previous line, neither が nor だけ tells us what hurts.
                "がいたい" to ("ga itai" to "が=が|いたい=いる"),
                "だけがいたい" to ("dake ga itai" to "だけ=だけ|が=が|いたい=いる"),
                "頭がいたいんだ" to ("atama ga itai nda" to "頭=頭|が=が|いたい=いたい|んだ=ん")
            )
        )
    }

    @Test
    fun niNeedsAPlaceBeforeItToChangeTheDictionaryReadingOfItai() {
        assertBothRead(
            listOf(
                "ここに僕がいたいよ" to ("koko ni boku ga itai yo" to "ここ=ここ|に=に|僕=僕|が=が|いたい=いる|よ=よ"),
                "に僕がいたいよ" to ("ni boku ga itai yo" to "に=に|僕=僕|が=が|いたい=いたい|よ=よ"),
                "今すぐに君がいたいよ" to ("ima sugu ni kimi ga itai yo" to "今=今|すぐ=すぐ|に=に|君=君|が=が|いたい=いたい|よ=よ")
            )
        )
    }

    @Test
    fun aSealIsSaidWithTheActThatItCertifies() {
        assertBothRead(
            listOf(
                "確認印" to ("kakuninin" to "確認=確認|印=印"),
                "合格印" to ("gookakuin" to "合格=合格|印=印"),
                "確認印！合格印。" to ("kakuninin！ gookakuin。" to "確認=確認|印=印|合格=合格|印=印"),
                "確認 印" to ("kakunin shirushi" to "確認=確認|印=印"),
                "確認印（しるし）" to ("shirushi" to "確認印=確認"),
                "書類に確認印を押す" to ("shorui ni kakuninin o osu" to "書類=書類|に=に|確認=確認|印=印|を=を|押す=押す"),
                "合格印をもらった" to ("gookakuin o moratta" to "合格=合格|印=印|を=を|もらった=もらう"),
                "承認印" to ("shounin'in" to "承認印=承認印"),
                "消印" to ("keshiin" to "消印=消印"),
                "星印" to ("hoshijirushi" to "星印=星印"),
                "日の丸印" to ("hinomaru jirushi" to "日の丸=日の丸|印=印"),
                "お守り印" to ("omamori shirushi" to "お守り=お守り|印=印"),
                "印を押す" to ("shirushi o osu" to "印=印|を=を|押す=押す"),
                "愛の印" to ("ai no shirushi" to "愛=愛|の=の|印=印")
            )
        )
    }

    @Test
    fun aSealKeepsItsMeaningAndKeyboardSpelling() {
        fun check() {
            val line = "確認印と合格印"
            val reading = Readings.of(listOf(line), Script.JAPANESE).single()
            assertEquals("kakuninin to gookakuin", reading.romanized)
            assertEquals("kakunin'in to goukakuin", reading.typed)
            assertEquals("kakuninin to gookakuin", Readings.readAs(reading.parts).romanized)
            val seals = Readings.words(line, Script.JAPANESE).filter { it.text == "印" }
            assertEquals(listOf("いん", "いん"), seals.map { it.lookupKana })
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun aSealReadAsInByTheLyricsStaysSeparateAfterACorrection() {
        fun check() {
            val line = "君の印（いん）を押す"
            val read = Readings.of(listOf(line), Script.JAPANESE)
            assertEquals("kimi no in o osu", read.single().romanized)
            val words = Readings.words(line, Script.JAPANESE)
            assertEquals(listOf("君", "の", "印", "を", "押す"), words.map { it.text })
            val seal = words.single { it.text == "印" }
            assertEquals("いん", seal.lookupKana)
            assertEquals(listOf(Reader.LYRICS), seal.by)
            for (by in listOf(Reader.SUNG, Reader.USER)) {
                val fixed = Readings.corrected(read, listOf(ReadingFix(0, "君", "あなた", by))).single()
                assertEquals(line, fixed.parts.joinToString("") { it.text })
                assertEquals("anata no in o osu", fixed.romanized)
                assertEquals("anata no in wo osu", fixed.typed)
                val shown = Readings.asShown(words, fixed.parts)
                assertEquals(listOf(by), shown.first().by)
                assertEquals("あなた", shown.first().reading)
                assertNull(shown.first().lookupKana)
                assertEquals(words.drop(1), shown.drop(1))
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun aSungCheckMarkKeepsTheWordsTheDictionaryFound() {
        fun check() {
            val line = "チェック印。"
            val read = Readings.of(listOf(line), Script.JAPANESE)
            val fixed = Readings.corrected(read, listOf(ReadingFix(0, "印", "まーく", Reader.SUNG))).single()
            assertEquals("ちぇっくまーく。", fixed.reading)
            assertEquals(Ruby("印", "まーく", Reader.SUNG), fixed.parts.single { it.text == "印" })
            val words = Readings.words(line, Script.JAPANESE)
            val shown = Readings.asShown(words, fixed.parts)
            assertEquals(words.map { it.text }, shown.map { it.text })
            assertEquals(words.map { it.lookup }, shown.map { it.lookup })
            assertTrue(shown.last().reading.orEmpty().endsWith("まーく"))
            assertEquals(listOf(Reader.SUNG), shown.last().by)
            assertNull(shown.last().lookupKana)
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun theVoiceBelongsToSomeoneButTheAdjectiveStillDescribesANoun() {
        fun check() {
            assertEquals("きみのこええ", Readings.of(listOf("君のこええ"), Script.JAPANESE).single().reading)
            assertEquals("こえ", Readings.words("君のこええ", Script.JAPANESE).last().lookupKana)
        }
        check()
        TestUniDic.reading(::check)
        assertBothRead(
            listOf(
                "君のこええ" to ("kimi no koee" to "君=君|の=の|こええ=声"),
                "君のこええ！" to ("kimi no koee！" to "君=君|の=の|こええ=声"),
                "彼のこええ" to ("kare no koee" to "彼=彼|の=の|こええ=声"),
                "君のこえぇ" to ("kimi no koee" to "君=君|の=の|こえぇ=声"),
                "君のこえー" to ("kimi no koee" to "君=君|の=の|こえー=声"),
                "君のこええが好き" to ("kimi no koee ga suki" to "君=君|の=の|こええ=声|が=が|好き=好き"),
                "あなたのこええを聞いた" to ("anata no koee o kiita" to "あなた=あなた|の=の|こええ=声|を=を|聞いた=聞く"),
                "君のこええ話" to ("kimi no koee hanashi" to "君=君|の=の|こええ=こわい|話=話"),
                "君のこええよ" to ("kimi no koee yo" to "君=君|の=の|こええ=こわい|よ=よ"),
                "君のこええんだ" to ("kimi no koee nda" to "君=君|の=の|こええ=こわい|んだ=ん"),
                "歌うのこええ" to ("utau no koee" to "歌う=歌う|の=の|こええ=こわい"),
                "のこえぇ" to ("no koee" to "の=の|こえぇ=こわい"),
                "こええ" to ("koee" to "こええ=こわい"),
                "こええ話" to ("koee hanashi" to "こええ=こわい|話=話"),
                "はええよ" to ("haee yo" to "はええ=はやい|よ=よ"),
                "よええ" to ("yoee" to "よええ=よわい"),
                "母はええ人" to ("haha wa ee hito" to "母=母|は=は|ええ=いい|人=人"),
                "かっけえ" to ("kakkee" to "かっけえ=かっこいい"),
                "うめー" to ("umee" to "うめー=うまい"),
                "つえー" to ("tsuee" to "つえー=つよい"),
                "あめーちょうだい" to ("amee choodai" to "あめー=あめ|ちょうだい=ちょうだい"),
                "なめー" to ("namee" to "なめー=なめ")
            )
        )
    }

    @Test
    fun aNegativeAfterDemoCanEndFourPiecesAfterEe() {
        assertBothRead(
            listOf(
                "でもはええとは言えない" to ("demo wa ee to wa ienai" to "でも=でも|は=は|ええ=いい|と=と|は=は|言えない=言える"),
                "何でもはええもんやあらへん" to ("nan demo wa ee mon ya arahen" to "何=何|でも=でも|は=は|ええ=いい|もん=もん|や=や|あらへん=ある"),
                "何でもはええってもんやない" to ("nan demo wa ee tte mon ya nai" to "何=何|でも=でも|は=は|ええ=いい|って=って|もん=もん|や=や|ない=ない"),
                "誰でもはええもんやあらへん" to ("dare demo wa ee mon ya arahen" to "誰=誰|でも=でも|は=は|ええ=いい|もん=もん|や=や|あらへん=ある"),
                "いつでもはええとは言えない" to ("itsu demo wa ee to wa ienai" to "いつ=いつ|でも=でも|は=は|ええ=いい|と=と|は=は|言えない=言える"),
                "どこでもはええとは言えない" to ("doko demo wa ee to wa ienai" to "どこ=どこ|でも=でも|は=は|ええ=いい|と=と|は=は|言えない=言える"),
                "いつでもはええもんな" to ("itsu demo haee mon na" to "いつ=いつ|でも=でも|はええ=はやい|もん=もん|な=な"),
                "やええ" to ("yaee" to "やええ=やわい"),
                "足のはええんだ" to ("ashi no wa ee nda" to "足=足|の=の|は=は|ええ=いい|んだ=ん"),
                "足のはええ奴" to ("ashi no haee yatsu" to "足=足|の=の|はええ=はやい|奴=奴")
            )
        )
    }

    @Test
    fun aQuestionWordBeforeDemoAllowsATopicWhenEeIsNegated() {
        // IPADIC gives 何 and 色 where UniDic gives 何色. They agree on what follows でも.
        fun check() {
            val line = "何色でもはええもんやあらへん"
            val after = Readings.words(line, Script.JAPANESE).dropWhile { it.text != "でも" }
            assertEquals(listOf("でも", "は", "いい", "もん", "や", "ある"), after.map { it.lookup })
        }
        check()
        TestUniDic.reading(::check)
        assertBothRead(
            listOf(
                "どうでもはええわけやない" to ("doo demo wa ee wake ya nai" to "どう=どう|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
                "いずれでもはええわけやない" to ("izure demo wa ee wake ya nai" to "いずれ=いずれ|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
                "何者でもはええわけやない" to ("nanimono demo wa ee wake ya nai" to "何者=何者|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
                "いずれでもはええとは言えない" to ("izure demo wa ee to wa ienai" to "いずれ=いずれ|でも=でも|は=は|ええ=いい|と=と|は=は|言えない=言える"),
                "何者でもはええよ" to ("nanimono demo haee yo" to "何者=何者|でも=でも|はええ=はやい|よ=よ"),
                "いずれでもはええよ" to ("izure demo haee yo" to "いずれ=いずれ|でも=でも|はええ=はやい|よ=よ"),
                "どうでもはええよ" to ("doo demo haee yo" to "どう=どう|でも=でも|はええ=はやい|よ=よ"),
                "何でもはええもんや。ない" to ("nan demo haee mon'ya。 nai" to "何=何|でも=でも|はええ=はやい|もんや=もん|ない=ない")
            )
        )
    }

    @Test
    fun aQuantityCanDescribeACorner() {
        assertBothRead(
            listOf(
                "少しのかどいつも" to ("sukoshi no kado itsumo" to "少し=少し|の=の|かど=かど|いつも=いつも"),
                "ぎょうさんのかどいつも" to ("gyoosan no kado itsumo" to "ぎょうさん=ぎょうさん|の=の|かど=かど|いつも=いつも"),
                "にさんのかどいつも" to ("nisan no kado itsumo" to "にさん=二三|の=の|かど=かど|いつも=いつも"),
                "いっぱいのかどいつも" to ("ippai no kado itsumo" to "いっぱい=いっぱい|の=の|かど=かど|いつも=いつも"),
                "少しのかどいつも曲がる" to ("sukoshi no kado itsumo magaru" to "少し=少し|の=の|かど=かど|いつも=いつも|曲がる=曲がる"),
                "にさんの花" to ("nisan no hana" to "にさん=二三|の=の|花=花"),
                "ここはにさんのかどいつも" to ("koko wa nisan no kado itsumo" to "ここ=ここ|は=は|にさん=二三|の=の|かど=かど|いつも=いつも"),
                "にいさんのかどいつも" to ("niisan no ka doitsu mo" to "にいさん=にいさん|の=の|か=か|どいつ=どいつ|も=も"),
                "いっぱいの愛" to ("ippai no ai" to "いっぱい=いっぱい|の=の|愛=愛"),
                "いっぱいの愛といって" to ("ippai no ai to itte" to "いっぱい=いっぱい|の=の|愛=愛|と=と|いって=いう"),
                "いち、に、さん、いっぱいの愛" to ("ichi、 ni、 san、 ippai no ai" to "いち=いち|に=に|さん=さん|いっぱい=いっぱい|の=の|愛=愛"),
                "にさんの花を君に" to ("nisan no hana o kimi ni" to "にさん=二三|の=の|花=花|を=を|君=君|に=に"),
                "いっぱいのかどいつか" to ("ippai no kado itsuka" to "いっぱい=いっぱい|の=の|かど=かど|いつか=いつか"),
                "たくさんのかどいつも" to ("takusan no kado itsumo" to "たくさん=たくさん|の=の|かど=かど|いつも=いつも")
            )
        )
    }

    @Test
    fun theNoAfterAnAmountCanStartTheNextWord() {
        // Without the に after のどか and the ました after のり, IPADIC sees のど (throat) and the noun のり.
        assertBothRead(
            listOf(
                "雲がにさんのどかに浮かぶ" to ("kumo ga nisan nodoka ni ukabu" to "雲=雲|が=が|にさん=二三|のどか=のどか|に=に|浮かぶ=浮かぶ"),
                "客がにさんのりました" to ("kyaku ga nisan norimashita" to "客=客|が=が|にさん=二三|のりました=のる")
            )
        )
    }

    @Test
    fun turningStillPointsToTheCornerAfterAnAmountOrAThingWithSan() {
        fun check() {
            for (owner in listOf("少し", "ぎょうさん", "にさん", "いっぱい", "お日さん", "お月さん", "お疲れさん", "駅前さん")) {
                val line = "${owner}のかどいつも曲がる"
                val words = Readings.words(line, Script.JAPANESE)
                assertEquals(line, listOf("の", "かど", "いつも", "曲がる"), words.takeLast(4).map { it.lookup })
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun aQuestionMuchLaterDoesNotUndoTheTurnAtThisCorner() {
        val turn = "君のかどいつも曲がる"
        val line = turn + "、次の角を過ぎて、駅の前の小さな店で帰り道を聞く"
        fun check() {
            val corner = Readings.words(turn, Script.JAPANESE)
            assertEquals(listOf("君", "の", "かど", "いつも", "曲がる"), corner.map { it.text })
            assertEquals(corner.map { it.lookup }, Readings.words(line, Script.JAPANESE).take(corner.size).map { it.lookup })
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun sanCanFollowAThingAsWellAsAPerson() {
        assertBothRead(
            listOf(
                "お日さんのかどいつも" to ("o hisan no kado itsumo" to "お=お|日さん=日|の=の|かど=かど|いつも=いつも"),
                "お月さんのかどいつも" to ("o tsukisan no kado itsumo" to "お=お|月さん=月|の=の|かど=かど|いつも=いつも"),
                "お疲れさんのかどいつも" to ("o tsukaresan no kado itsumo" to "お=お|疲れさん=疲れ|の=の|かど=かど|いつも=いつも"),
                "駅前さんのかどいつも" to ("ekimaesan no kado itsumo" to "駅前さん=駅前|の=の|かど=かど|いつも=いつも"),
                "お星さんのかどいつも" to ("o hoshisan no kado itsumo" to "お=お|星さん=星|の=の|かど=かど|いつも=いつも"),
                "店員さんのかどいつも" to ("ten'insan no ka doitsu mo" to "店員さん=店員|の=の|か=か|どいつ=どいつ|も=も"),
                // A line break can leave the name on the previous line.
                "さんのかどいつも" to ("san no ka doitsu mo" to "さん=さん|の=の|か=か|どいつ=どいつ|も=も"),
                "山田さんのかどいつも" to ("yamadasan no ka doitsu mo" to "山田さん=山田|の=の|か=か|どいつ=どいつ|も=も"),
                "お客さんのかどいつも" to ("okyakusan no ka doitsu mo" to "お客さん=お客|の=の|か=か|どいつ=どいつ|も=も"),
                "お父さんのかどいつも" to ("otoosan no ka doitsu mo" to "お父さん=お父さん|の=の|か=か|どいつ=どいつ|も=も"),
                "太郎くんのかどいつも" to ("tarookun no ka doitsu mo" to "太郎くん=太郎|の=の|か=か|どいつ=どいつ|も=も")
            )
        )
    }

    @Test
    fun aSurnameStaysANameWhereUniDicReadsAPlainNounByItsParticle() {
        // UniDic reads 河原 and 白石 as plain nouns after の, に or を, and 笑 as わらい after a surname, people or not.
        // IPADIC's names stay: these are people.
        assertBothRead(
            listOf(
                "河原に会いたい" to ("kawahara ni aitai" to "河原=河原|に=に|会いたい=会う"),
                "白石を呼んで" to ("shiraishi o yonde" to "白石=白石|を=を|呼んで=呼ぶ"),
                "山田笑です" to ("yamada emi desu" to "山田=山田|笑=笑|です=です")
            )
        )
    }

    @Test
    fun aNounBeforeTsukuStaysItsOwnWord() {
        // No dictionary has 受付く, 手付く, 目付く or 名付く: a noun then いる or 付く stays two words, read as each is.
        assertBothRead(
            listOf(
                "受付いてくれる？" to ("uketsuke ite kureru？" to "受付=受付|いて=いる|くれる=くれる"),
                "床に手付いて" to ("yuka ni te tsuite" to "床=床|に=に|手=手|付いて=付く"),
                "どこに目付いてんだ" to ("doko ni me tsuite nda" to "どこ=どこ|に=に|目=目|付いて=付く|んだ=ん")
            )
        )
        // So the lyric's 名付いてる keeps IPADIC's noun 名付, なづけ, though it is sung なづいてる.
        val kana = listOf("誰か受付いた？" to "だれかうけつけいた？", "今君と名付いてる全て欲しい" to "いまきみとなづけいてるすべてほしい")
        fun check() {
            for ((line, read) in kana) assertEquals(line, read, kanaOf(line))
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun splitPotentialEruVerbsReadWithTheirStemInBothDictionaries() {
        // IPADIC lacks potential える forms for some 五段 う verbs (云える, 狂える, 失える, 誓える), splitting 云 うん + える.
        assertBothRead(
            listOf(
                "夢の中なら云える" to ("yume no naka nara ieru" to "夢=夢|の=の|中=中|なら=だ|云える=云える"),
                "夢の中なら云えない" to ("yume no naka nara ienai" to "夢=夢|の=の|中=中|なら=だ|云えない=云える"),
                "夢の中なら云えた" to ("yume no naka nara ieta" to "夢=夢|の=の|中=中|なら=だ|云えた=云う"),
                "夢の中なら云えて" to ("yume no naka nara iete" to "夢=夢|の=の|中=中|なら=だ|云えて=云う"),
                "夢の中なら云えば" to ("yume no naka nara ieba" to "夢=夢|の=の|中=中|なら=だ|云えば=云う"),
                "夢の中なら云えなかった" to ("yume no naka nara ienakatta" to "夢=夢|の=の|中=中|なら=だ|云えなかった=云う"),
                "云えた" to ("ieta" to "云えた=云える"),
                "云エタ" to ("ieta" to "云エタ=云える"),
                "云エナイ" to ("ienai" to "云エナイ=云える"),
                "云えれば" to ("iereba" to "云えれば=云える"),
                "僕も云えない" to ("boku mo ienai" to "僕=僕|も=も|云えない=云う"),
                "狂える" to ("kurueru" to "狂える=狂える"),
                "狂えない" to ("kuruenai" to "狂えない=狂える"),
                "失える" to ("ushinaeru" to "失える=失える"),
                "失えない" to ("ushinaenai" to "失えない=失える"),
                "誓える" to ("chikaeru" to "誓える=誓える"),
                "誓えない" to ("chikaenai" to "誓えない=誓える"),
                "嫌える" to ("kiraeru" to "嫌える=嫌える"),
                "嫌えなかった" to ("kiraenakatta" to "嫌えなかった=嫌える"),
                "取扱える" to ("toriatsukaeru" to "取扱える=取扱える"),
                // Non-potential words, kana stems, non-五段 う words, and separate adjectives stay as the dictionary splits them.
                "云々" to ("unnun" to "云々=云々"),
                "云為" to ("un'i" to "云為=云為"),
                "云爾" to ("unji" to "云爾=云爾"),
                "ちかえる" to ("chikaeru" to "ちかえる=ちかい"),
                "恋のない" to ("koi no nai" to "恋=恋|の=の|ない=ない"),
                "君の恋えよ" to ("kimi no koi e yo" to "君=君|の=の|恋=恋|え=え|よ=よ"),
                "覚え早い" to ("oboe hayai" to "覚え=覚える|早い=早い"),
                "つえない" to ("tsue nai" to "つえ=つえ|ない=ない"),
                "いるない" to ("iru nai" to "いる=いる|ない=ない")
            )
        )
        fun checkDetails() {
            assertEquals("ゆめのなかならいえる", kanaOf("夢の中なら云える"))
            assertEquals("ゆめのなかならいえない", kanaOf("夢の中なら云えない"))
            assertEquals("いえよう", kanaOf("云えよう"))
            assertEquals("云える", Readings.words("云えよう", Script.JAPANESE).single().lookup)
            assertEquals(listOf(Ruby("云", "い"), Ruby("える")), Readings.of(listOf("云える"), Script.JAPANESE).single().parts)
            assertEquals(listOf(Ruby("云", "い"), Ruby("えない")), Readings.of(listOf("云えない"), Script.JAPANESE).single().parts)
            assertEquals("いえた", Readings.of(listOf("云エタ"), Script.JAPANESE).single().reading)
            assertEquals("いえない", Readings.of(listOf("云エナイ"), Script.JAPANESE).single().reading)
            assertEquals(listOf(Ruby("云", "い"), Ruby("エタ")), Readings.of(listOf("云エタ"), Script.JAPANESE).single().parts)
            assertEquals(listOf(Ruby("云", "い"), Ruby("エナイ")), Readings.of(listOf("云エナイ"), Script.JAPANESE).single().parts)
            assertEquals("いえた", Readings.words("云エタ", Script.JAPANESE).single().reading)
            assertEquals("いえない", Readings.words("云エナイ", Script.JAPANESE).single().reading)
            assertEquals(listOf(Reader.IPADIC), Readings.words("いえない", Script.JAPANESE).single().by)
            // 全う is a noun, not a 五段 う verb, so 全 + える stays split in both dictionaries.
            assertEquals("全=全|える=える", Readings.words("全える", Script.JAPANESE).joinToString("|") { "${it.text}=${it.lookup}" })
        }
        checkDetails()
        TestUniDic.reading(::checkDetails)
        assertEquals("いえる", Readings.words("夢の中なら云える", Script.JAPANESE).last().lookupKana)
        assertEquals("いえる", Readings.words("夢の中なら云えない", Script.JAPANESE).last().lookupKana)
    }

    @Test
    fun colloquialAdjectivesJoinAfterSentencePunctuationAndOpeningQuotes() {
        assertBothRead(
            listOf(
                "骨が折れた。いてえ！" to ("hone ga oreta。 itee！" to "骨=骨|が=が|折れた=折れる|いてえ=いたい"),
                "骨が折れた。 いてえ！" to ("hone ga oreta。 itee！" to "骨=骨|が=が|折れた=折れる|いてえ=いたい"),
                "ここに来た。いてえ！" to ("koko ni kita。 itee！" to "ここ=ここ|に=に|来た=来る|いてえ=いたい"),
                "転んだ！いてえ！" to ("koronda！ itee！" to "転んだ=転ぶ|いてえ=いたい"),
                "大丈夫？いてえよ" to ("daijoobu？ itee yo" to "大丈夫=大丈夫|いてえ=いたい|よ=よ"),
                "転んだ!いてえ!" to ("koronda! itee!" to "転んだ=転ぶ|いてえ=いたい"),
                "痛い?いてえ" to ("itai? itee" to "痛い=痛い|いてえ=いたい"),
                "「いてえ！」" to ("「itee！」" to "いてえ=いたい"),
                "『おせえよ』" to ("『osee yo』" to "おせえ=おそい|よ=よ"),
                "（あめえ！）" to ("（amee！）" to "あめえ=あまい"),
                "待ってた。おせえよ" to ("matteta。 osee yo" to "待ってた=待つ|おせえ=おそい|よ=よ"),
                "食べた。あめえ！" to ("tabeta。 amee！" to "食べた=食べる|あめえ=あまい"),
                "骨が折れた。いてえんだ" to ("hone ga oreta。 itee nda" to "骨=骨|が=が|折れた=折れる|いてえ=いたい|んだ=ん"),
                "骨が折れた。いてえと思った" to ("hone ga oreta。 itee to omotta" to "骨=骨|が=が|折れた=折れる|いてえ=いたい|と=と|思った=思う"),
                // A shout interrupting a case particle, or a command continuing after a shout, still keeps the verb.
                "弟がそこに！いてえ！" to ("otooto ga soko ni！ ite e！" to "弟=弟|が=が|そこ=そこ|に=に|いて=いる|え=え"),
                "「おせえ！早くしろ」" to ("「osee！ hayaku shiro」" to "おせえ=おせる|早く=早い|しろ=する")
            )
        )
    }
}
