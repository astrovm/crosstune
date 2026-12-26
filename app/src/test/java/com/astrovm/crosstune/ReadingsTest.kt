package com.astrovm.crosstune

import com.atilika.kuromoji.ipadic.Tokenizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class ReadingsTest {

    @Test
    fun shiftedCommandsKeepTheirVerbs() {
        val cases = listOf(
            "この下駄の鼻緒をすげえ！" to "すげる", "刀の柄をすげえ！" to "すげる",
            "切れた鼻緒を今すげえ！" to "すげる", "朝までに鼻緒をすげー！" to "すげる",
            "穴を開けて鼻緒をすげえ！" to "すげる", "君は大きな山をこええ！" to "こえる",
            "山をこええ！次は海" to "こえる", "鼻緒をすげえ。それから歩く" to "すげる",
            "鼻緒を、すげえ！" to "すげる", "鼻緒をすげえ 次へ" to "すげる",
            "君がおせえ、早く" to "おせる",
            "君がおせえ 早く" to "おせる",
            "君がやらなきゃ誰がやる、君がおせえ" to "おせる", "怖くないよ、僕がいてえ" to "いる",
            "窓を閉めるな、君があけえ！" to "あける", "きみの頭もなでなでやろ" to "なでる"
        )
        fun check() {
            for ((line, lookup) in cases) {
                assertTrue(line, Readings.words(line, Script.JAPANESE).any { it.lookup == lookup })
            }
            assertTrue(Readings.words("君をすげえ好き", Script.JAPANESE).any { it.lookup == "すごい" })
            assertTrue(Readings.words("山を越えた、すげえ！", Script.JAPANESE).any { it.lookup == "すごい" })
            assertTrue(Readings.words("山を越えた すげえ", Script.JAPANESE).any { it.lookup == "すごい" })
            assertTrue(Readings.words("鼻緒を結ぶ、すげえ", Script.JAPANESE).any { it.lookup == "すごい" })
            assertTrue(Readings.words("鼻緒を結んですげえ", Script.JAPANESE).any { it.lookup == "すごい" })
            assertEquals("すごい", Readings.words("ステージを独り占めだ、すげえ！", Script.JAPANESE).last().lookup)
            assertTrue(Readings.words("腹がいてえ", Script.JAPANESE).any { it.lookup == "いたい" })
            assertTrue(Readings.words("部屋がくれえ", Script.JAPANESE).any { it.lookup == "くらい" })
            assertEquals("なでなで", Readings.words("なでなでやん", Script.JAPANESE).single().lookup)
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun shiftedWordsKeepTheirReadingAndPracticeWordsInContext() {
        val cases = listOf(
            Triple("このなめえ好き", "kono namee suki", listOf("この=この", "なめえ=名前", "好き=好き")),
            Triple("あいつてめえ", "aitsu temee", listOf("あいつ=あいつ", "てめえ=てめえ")),
            Triple("そのあめえだね", "sono ameeda ne", listOf("その=その", "あめえだ=あめる", "ね=ね")),
            Triple("そのなめえ聞かせて", "sono namee kikasete", listOf("その=その", "なめえ=名前", "聞かせて=聞く")),
            Triple("こええが好き", "koe e ga suki", listOf("こえ=こえる", "え=え", "が=が", "好き=好き")),
            Triple("うぜえの対処", "uzee no taisho", listOf("うぜえ=うざい", "の=の", "対処=対処")),
            Triple("あめーおいしい", "amee oishii", listOf("あめー=あめ", "おいしい=おいしい")),
            Triple("あめーが欲しい", "amee ga hoshii", listOf("あめー=あめ", "が=が", "欲しい=欲しい")),
            Triple("すげええ", "suge ee", listOf("すげ=すげる", "ええ=ええ")),
            Triple("すげえええ", "sugee ee", listOf("すげえ=すごい", "ええ=ええ")),
            Triple("それやべえだろ", "sore yabeedaro", listOf("それ=それ", "やべえだろ=やばい")),
        )
        fun check() {
            for ((line, reading, words) in cases) {
                assertEquals(line, reading, Readings.of(listOf(line), Script.JAPANESE).single().romanized)
                assertEquals(line, words, Readings.words(line, Script.JAPANESE).map { "${it.text}=${it.lookup}" })
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun futariAfterANounIsNotAnOldKanaVerb() = assertJapaneseBoundaries(listOf(
        Triple("おとなふたりとこどもひとり", "otona futari to kodomo hitori", listOf("おとな", "ふたり", "と", "こども", "ひとり")),
        Triple("私たちふたり", "watashitachi futari", listOf("私たち", "ふたり")),
        Triple("ふたりで", "futari de", listOf("ふたり", "で")),
        Triple("ふたりきり", "futari kiri", listOf("ふたり", "きり")),
    ))

    @Test
    fun tariAfterTeOrDeStaysWithTheVerb() = assertJapaneseBoundaries(listOf(
        Triple("読んでたりする", "yondetari suru", listOf("読んでたり", "する")),
        Triple("食べてたりする", "tabetetari suru", listOf("食べてたり", "する")),
        Triple("車で食べたりする", "kuruma de tabetari suru", listOf("車", "で", "食べたり", "する")),
    ))

    @Test
    fun kanaVoicedTariStaysWithItsVerb() = assertJapaneseBoundaries(listOf(
        Triple("しんだりして", "shindari shite", listOf("しんだり", "して")),
        Triple("しんだりしない", "shindari shinai", listOf("しんだり", "しない")),
        Triple("しんだり", "shindari", listOf("しんだり")),
        Triple("かんだり", "kandari", listOf("かんだり")),
        Triple("のんだり", "nondari", listOf("のんだり")),
        Triple("えらんだり", "erandari", listOf("えらんだり")),
        Triple("とんだりはねたり", "tondari hanetari", listOf("とんだり", "はねたり")),
        Triple("よんだり", "yondari", listOf("よんだり")),
        Triple("あそんだり", "asondari", listOf("あそんだり")),
        Triple("すんだり", "sundari", listOf("すんだり")),
        Triple("ころんだり", "korondari", listOf("ころんだり")),
        Triple("パンだり", "pan dari", listOf("パン", "だり")),
        Triple("けんだり", "ken dari", listOf("けん", "だり")),
        Triple("ほんだり", "hon dari", listOf("ほん", "だり")),
        Triple("♪とんだり", "♪ tondari", listOf("とんだり")),
        // IPADIC reads these as つく, なる and いる with an ending.
        Triple("つかんだり", "tsukandari", listOf("つかんだり")),
        Triple("ならんだり", "narandari", listOf("ならんだり")),
        Triple("いたんだり", "itandari", listOf("いたんだり")),
    ))

    @Test
    fun kanaVoicedTariLooksUpTheVerb() {
        fun lookups() = listOf("とんだり", "すんだり", "しんだり", "かんだり", "のんだり", "えらんだり", "つかんだり", "ならんだり", "いたんだり", "♪とんだり").map {
            Readings.words(it, Script.JAPANESE).last().lookup
        }
        val expected = listOf("とぶ", "すむ", "しぬ", "かむ", "のむ", "えらぶ", "つかむ", "ならぶ", "いたむ", "とぶ")
        assertEquals(expected, lookups())
        assertEquals(expected, TestUniDic.reading(::lookups))
        fun phrase() = Readings.words("とんだりはねたり", Script.JAPANESE).map { it.lookup }
        assertEquals(listOf("とぶ", "はねる"), phrase())
        assertEquals(listOf("とぶ", "はねる"), TestUniDic.reading(::phrase))
    }

    @Test
    fun shinHasTwoDictionaryVerbsButNeitherTokenizerTagsItAsAVerb() {
        val ipadic = Tokenizer.Builder().build().tokenize("しんだり").first()
        val unidic = TestUniDic.tokenizer.tokenize("しんだり").first()
        assertEquals("しん", ipadic.surface)
        assertEquals("しん", unidic.surface)
        assertFalse(ipadic.partOfSpeechLevel1 == "動詞")
        assertFalse(unidic.partOfSpeechLevel1 == "動詞")
    }

    @Test
    fun tariFormsStayWithTheirVerbOrAdjective() = assertJapaneseBoundaries(listOf(
        Triple("投げ返したり", "nagekaeshitari", listOf("投げ返したり")),
        Triple("しんだりする", "shindari suru", listOf("しんだり", "する")),
        Triple("読んダリ", "yondari", listOf("読んダリ")),
        Triple("食べたり", "tabetari", listOf("食べたり")),
        Triple("行ったり", "ittari", listOf("行ったり")),
        Triple("読んだり", "yondari", listOf("読んだり")),
        Triple("遊んだり", "asondari", listOf("遊んだり")),
        Triple("高かったり", "takakattari", listOf("高かったり")),
        Triple("静かだったり", "shizuka dattari", listOf("静か", "だったり")),
        Triple("読んだりする", "yondari suru", listOf("読んだり", "する")),
        Triple("あたり", "atari", listOf("あたり")),
        Triple("ぴったり", "pittari", listOf("ぴったり")),
        Triple("ばったり", "battari", listOf("ばったり")),
        Triple("ふたり", "futari", listOf("ふたり")),
        Triple("新だり", "shin dari", listOf("新", "だり")),
        Triple("時たり", "toki tari", listOf("時", "たり")),
        Triple("太郎だり", "taroo dari", listOf("太郎", "だり")),
        Triple("お母さんだり", "okaasan dari", listOf("お母さん", "だり")),
        Triple("本たり", "hon tari", listOf("本", "たり")),
    ))

    @Test
    fun dariiIsOneAdjectiveButTariAfterVerbsStaysSeparate() {
        assertJapaneseBoundaries(listOf(
            Triple("だりい", "darii", listOf("だりい")),
            Triple("だりいよ", "darii yo", listOf("だりい", "よ")),
            Triple("だりいって", "darii tte", listOf("だりい", "って")),
            Triple("だりいし", "dariishi", listOf("だりいし")),
            Triple("だりいね", "darii ne", listOf("だりい", "ね")),
            Triple("だりいわ", "darii wa", listOf("だりい", "わ")),
            Triple("だりいぞ", "darii zo", listOf("だりい", "ぞ")),
            Triple("だりいぜ", "darii ze", listOf("だりい", "ぜ")),
            Triple("静かにだりい", "shizuka ni darii", listOf("静か", "に", "だりい")),
            Triple("まじでだりい", "majide darii", listOf("まじで", "だりい")),
            // After the copula's で too, and the particle after it goes on alone.
            Triple("まじでだりいに決まってる", "majide darii ni kimatteru", listOf("まじで", "だりい", "に", "決まってる")),
            Triple("クソだりいな", "kuso darii na", listOf("クソ", "だりい", "な")),
            Triple("飲んだりいろいろ", "nondari iroiro", listOf("飲んだり", "いろいろ")),
            Triple("読んだりいたずら", "yondari itazura", listOf("読んだり", "いたずら")),
            Triple("読んだりい", "yondari i", listOf("読んだり", "い")),
            Triple("遊んだりいろいろ", "asondari iroiro", listOf("遊んだり", "いろいろ")),
            Triple("だりいろいろ", "dari iroiro", listOf("だり", "いろいろ")),
        ))
        fun lookup() = Readings.words("だりい", Script.JAPANESE).single().lookup
        assertEquals("だるい", lookup())
        assertEquals("だるい", TestUniDic.reading(::lookup))
    }

    @Test
    fun colloquialWordsKeepRealWordsOutsidePhraseBoundaries() {
        fun check() {
            for ((line, word, lookup) in listOf(
                Triple("友よええ歌を歌おう", "よ", "よ"),
                Triple("君よええ夢を", "よ", "よ"),
                Triple("声をめっちゃだせえ", "だせ", "だす"),
                Triple("金はだせえ", "だせ", "だせる"),
                Triple("あいつもおせえ", "おせ", "おせる"),
                Triple("君はいてえ", "いて", "いる"),
                Triple("この部屋はくれえ", "くれ", "くれる"),
                Triple("お願い、とにかくくれえ", "くれ", "くれる"),
                Triple("これはええ", "は", "は"),
                Triple("あめーなのに出る", "あめー", "あめ"),
                Triple("なでなでやる", "なでやる", "なでる"),
                Triple("お前よええな", "よ", "よ"),
                Triple("今日は雪、明日はあめー！", "あめー", "あめ"),
                Triple("これがじいちゃんのつえーだ！", "つえー", "つえ"),
                Triple("なでなでやろうか", "なでやろう", "なでる"),
                Triple("猫の頭をなでなでやろうか", "なでやろう", "なでる")
            )) {
                assertEquals(line, lookup, Readings.words(line, Script.JAPANESE).firstOrNull { it.text == word }?.lookup)
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun colloquialAdjectiveBoundariesKeepKnownWordsAndPronouns() {
        fun check() {
            assertEquals("カレー", Readings.words("かれーを食べた", Script.JAPANESE).first().lookup)
            for ((text, base) in listOf("おめえは誰だ" to "お前", "てめえ" to "手前")) {
                assertEquals(text, base, Readings.words(text, Script.JAPANESE).first().lookup)
            }
            assertFalse(Readings.words("ボタンをおせえ", Script.JAPANESE).any { it.lookup == "おそい" })
            assertEquals("ださい", Readings.words("だせえ服", Script.JAPANESE).first().lookup)
            assertEquals("dasee fuku", Readings.of(listOf("だせえ服"), Script.JAPANESE).single().romanized)
            assertEquals("majide sugee", Readings.of(listOf("まじですげえ"), Script.JAPANESE).single().romanized)
            // まじ before うぜえ is its own word, and まじう, the dictionary's form of まじ, stays one where it is one.
            assertEquals(listOf("まじ", "うぜえ"), Readings.words("まじうぜえ", Script.JAPANESE).map { it.text })
            assertEquals("maji uzee", Readings.of(listOf("まじうぜえ"), Script.JAPANESE).single().romanized)
            assertEquals("majiu", Readings.of(listOf("まじう"), Script.JAPANESE).single().romanized)
            assertEquals("すごい", Readings.words("すごくすげえ", Script.JAPANESE).last().lookup)
            assertEquals("ose e", Readings.of(listOf("押せえ"), Script.JAPANESE).single().romanized)
            val negative = Readings.words("死にたかねえのはお互い様！", Script.JAPANESE)
            assertEquals(listOf("死にた", "か", "ねえ", "の", "は", "お互い様"), negative.map { it.text })
            for ((line, adjective, romanized) in listOf(
                Triple("今日さみいね", "さみい", "kyoo samii ne"), Triple("すげえさ", "すげえ", "sugee sa")
            )) {
                assertTrue(line, Readings.words(line, Script.JAPANESE).any { it.text == adjective })
                assertEquals(line, romanized, Readings.of(listOf(line), Script.JAPANESE).single().romanized)
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun colloquialAdjectivesKeepTheirWordsAndLookups() {
        val cases = listOf(
            Triple("すげえ", "sugee", "すごい"),
            Triple("やべえ", "yabee", "やばい"), Triple("いてえ", "itee", "いたい"),
            Triple("うめえ", "umee", "うまい"), Triple("ねみい", "nemii", "ねむい"),
            Triple("さみい", "samii", "さむい"), Triple("うぜえ", "uzee", "うざい"),
            Triple("うぜー", "uzee", "うざい"), Triple("だせえ", "dasee", "ださい"),
            Triple("こええ", "koee", "こわい"),
            Triple("つええ", "tsuee", "つよい"), Triple("かっけえ", "kakkee", "かっこいい")
        )
        fun check() {
            for ((surface, romanized, base) in cases) {
                assertEquals(surface, romanized, Readings.of(listOf(surface), Script.JAPANESE).single().romanized)
                val word = Readings.words(surface, Script.JAPANESE).single()
                assertEquals(surface, surface, word.text)
                assertEquals(surface, base, word.lookup)
                val withParticle = Readings.words(surface + "よ", Script.JAPANESE)
                assertEquals(surface + "よ", base, withParticle.first().lookup)
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun shiftedAdjectivesDoNotChangeTheVerbAmaeru() {
        fun check() {
            for ((text, base) in listOf("甘えとか" to "甘え", "しさに甘えてい" to "甘える")) {
                val word = Readings.words(text, Script.JAPANESE).first { it.text.startsWith("甘え") }
                assertEquals(text, base, word.lookup)
                assertTrue(text, word.romanized?.startsWith("amae") == true)
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun colloquialAdjectiveDoesNotJoinTheFollowingNoun() {
        fun check() {
            val words = Readings.words("かったりい油汚れ", Script.JAPANESE)
            assertEquals("かったりい", words.first().text)
            assertEquals("かったるい", words.first().lookup)
            assertTrue(words.drop(1).first().text.startsWith("油"))
            assertEquals("かったりい油汚れ", words.joinToString("") { it.text })
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun colloquialUzaDoesNotDependOnUniDicBeingDownloaded() {
        fun reading() = Readings.of(listOf("うぜえ"), Script.JAPANESE).single().romanized
        // IPADIC has no うざい: JMdict's colloquial adjectives tell it.
        assertEquals("uzee", reading())
        assertEquals("uzee", TestUniDic.reading(::reading))
    }

    @Test
    fun colloquialAdjectivesIncludeKanjiAndParticles() {
        fun check() {
            for ((text, romanized, base) in listOf(
                Triple("痛え", "itee", "痛い"), Triple("寒みい", "samii", "寒い"),
                Triple("眠みい", "nemii", "眠い"), Triple("凄え", "sugee", "凄い"),
                Triple("すげー", "sugee", "すごい"), Triple("やべー", "yabee", "やばい"),
                Triple("高え", "takee", "高い")
            )) {
                assertEquals(text, romanized, Readings.of(listOf(text), Script.JAPANESE).single().romanized)
                assertEquals(text, base, Readings.words(text, Script.JAPANESE).single().lookup)
            }
            for ((text, base) in listOf("すげえよ" to "すごい", "やべえって" to "やばい", "うめえな" to "うまい")) {
                assertEquals(text, base, Readings.words(text, Script.JAPANESE).first().lookup)
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun colloquialAdjectivesDoNotJoinOtherWords() = assertJapaneseBoundaries(listOf(
        Triple("ねえ", "nee", listOf("ねえ")), Triple("見てえ", "mite e", listOf("見て", "え")),
        Triple("行きてえ", "ikitee", listOf("行きてえ")), Triple("知らねえ", "shiranee", listOf("知らねえ")),
        Triple("いいねえ", "ii nee", listOf("いい", "ねえ")), Triple("そうですねえ", "soodesune e", listOf("そうですね", "え")),
        Triple("ええ", "ee", listOf("ええ")), Triple("手え", "te e", listOf("手", "え")),
        Triple("花へ", "hana e", listOf("花", "へ")), Triple("花え", "hana e", listOf("花", "え")), Triple("高い", "takai", listOf("高い")),
        Triple("高いよ", "takai yo", listOf("高い", "よ"))
    ))

    @Test
    fun shiftedWordsLookUpWhatWhereTheyStandSays() {
        // A line, a word in it, and what that word looks up.
        val cases = listOf(
            // A marked subject, or a word on its own, can describe an adjective.
            Triple("あめえよ", "あめえ", "あまい"), Triple("あめえって", "あめえ", "あまい"),
            Triple("返事がおせえな", "おせえ", "おそい"), Triple("あめえです", "あめえ", "あまい"),
            // The shifted noun has no competing real split in these lines.
            Triple("このなめえ", "なめえ", "名前"),
            Triple("なめえ", "なめえ", "名前"),
            // No noun is spelled だりい, so it stays the adjective before a particle too.
            Triple("だりいに決まってる", "だりい", "だるい"),
            // A pronoun before an adjective, wherever it stands.
            Triple("おめえ", "おめえ", "お前"), Triple("おめえさ、何してる", "おめえ", "お前"),
            Triple("おめえさ、お前のせいだ", "おめえ", "お前"), Triple("てめえ", "てめえ", "手前"),
            // After を, an adjective that describes a noun or is quoted.
            Triple("お前をやべえ奴だと思った", "やべえ", "やばい"), Triple("それをやべえって言った", "やべえ", "やばい"),
            // A subject or pronoun before a phrase-final adjective.
            Triple("体がいてえ", "いてえ", "いたい"),
            // A subject that ends in だけ, or a clause made one by の, is no person.
            Triple("足だけがいてえ", "いてえ", "いたい"), Triple("走るのがおせえ", "おせえ", "おそい"), Triple("歩くのがおせえな", "おせえ", "おそい"),
            Triple("人に言われてすげえ嬉しい", "すげえ", "すごい"), Triple("目に入るとすげえいてえ", "すげえ", "すごい"), Triple("まじうぜえ", "うぜえ", "うざい"),
            // の after an adjective ends its phrase.
            Triple("やべえのが来た", "やべえ", "やばい"), Triple("すげえの", "すげえ", "すごい"),
            // A noun after a noun with nothing between can't be, so the adjective.
            Triple("あいつきめえ", "きめえ", "きもい"), Triple("きめえ", "きめえ", "きもい"), Triple("きめー", "きめー", "きもい"),
            // え said for わ, や or よ, and かっこいい's いい said as え.
            Triple("こええ", "こええ", "こわい"), Triple("こえー", "こえー", "こわい"), Triple("こええ話", "こええ", "こわい"),
            Triple("早え", "早え", "早い"), Triple("つええ", "つええ", "つよい"),
            Triple("強え", "強え", "強い"), Triple("弱え", "弱え", "弱い"),
            Triple("かっけえ", "かっけえ", "かっこいい"), Triple("かっけー", "かっけー", "かっこいい"), Triple("かっけえ車", "かっけえ", "かっこいい"),
            // Adjectives IPADIC lacks, from JMdict's colloquial ones.
            Triple("うぜえ", "うぜえ", "うざい"), Triple("うぜー", "うぜー", "うざい"), Triple("これはうぜえよ", "うぜえ", "うざい"),
            Triple("ちょれえ", "ちょれえ", "ちょろい"),
            // A noun after a word that is a noun or an adjective, 甘え or 甘い, takes the adjective.
            Triple("君はあめえこと", "あめえ", "あまい"), Triple("金をあめえ奴", "あめえ", "あまい"),
            // A particle that starts the line joins the word: ね and みい.
            Triple("ねみい", "ねみい", "ねむい"),
            // A particle after a noun joins the word when what follows it is no word: お前 か っけ え.
            Triple("お前かっけえ", "かっけえ", "かっこいい"), Triple("疲れてねみい", "ねみい", "ねむい"),
            // A verb split from a word, after て, is no helper verb.
            Triple("からくてかれえ", "かれえ", "からい"),
            // The が that joins two clauses ends the first.
            Triple("あいつはすげえが、弟は普通だ", "すげえが", "すごい"),
            // An adjective on its own or after a pronoun.
            Triple("おせえ", "おせえ", "おそい"), Triple("おせえよ", "おせえ", "おそい"), Triple("おせえよな", "おせえ", "おそい"),
            Triple("あいつおせえ", "おせえ", "おそい"), Triple("だせえ", "だせえ", "ださい"),
            Triple("だせえな", "だせえ", "ださい"), Triple("かてえ", "かてえ", "かたい"), Triple("なげえ", "なげえ", "ながい"),
            // Words that only look shifted.
            Triple("ねえ", "ねえ", "ねえ"), Triple("ねええ", "ねえ", "ねえ"), Triple("見てえ", "見て", "見る"),
            Triple("このカレーかれー", "かれー", "カレー")
        )
        fun check() {
            for ((line, text, lookup) in cases) {
                val word = Readings.words(line, Script.JAPANESE).firstOrNull { it.text == text }
                assertEquals(line, lookup, word?.lookup)
            }
            for ((line, romanized) in listOf(
                "おめえさ、何してる" to "omee sa、 nani shiteru",
                "お前をやべえと思った" to "omae o yabee to omotta", "強え" to "tsuee", "かっけえな" to "kakkee na",
                "うぜーな" to "uzee na", "足だけがいてえ" to "ashi dake ga itee", "走るのがおせえ" to "hashiru no ga osee"
            )) {
                assertEquals(line, romanized, Readings.of(listOf(line), Script.JAPANESE).single().romanized)
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun eeSaidForIiLooksUpTheAdjectiveWithIi() {
        // Kansai's ええ for いい: かわええ is かわいい, not JMdict's slang かわよい. え said for わ, や or よ stays,
        // but a line can't start with a particle, so はええ and よええ are 早い and 弱い.
        val cases = listOf(
            "かわええ" to "かわええ=かわいい", "かわええな" to "かわええ=かわいい|な=な", "かわええ子" to "かわええ=かわいい|子=子",
            "かわえー" to "かわえー=かわいい", "かっこええ" to "かっこええ=かっこいい",
            "こええ" to "こええ=こわい", "はええ" to "はええ=はやい", "つええ" to "つええ=つよい", "よええ" to "よええ=よわい",
            // A verb's え is no real split, so after an adverb too it's the adjective.
            "とてもこええ" to "とても=とても|こええ=こわい",
            "かええ" to "か=か|え=え|え=え"
        )
        fun check() {
            for ((line, words) in cases) {
                assertEquals(line, words, Readings.words(line, Script.JAPANESE).joinToString("|") { "${it.text}=${it.lookup}" })
            }
            assertEquals("kawaee", Readings.of(listOf("かわええ"), Script.JAPANESE).single().romanized)
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun aNounBeforeWhatOnlyAVerbTakesIsSplitAsIpadicSplitsIt() {
        // UniDic's 頭がい, the skull, can't take て or たい, which follow a verb: 頭がいてえ is 頭 が いてえ, my head hurts.
        val cases = listOf(
            "頭がいてえ" to ("atama ga itee" to "頭=頭|が=が|いてえ=いたい"),
            "頭がいてえよ" to ("atama ga itee yo" to "頭=頭|が=が|いてえ=いたい|よ=よ"),
            "頭がいたい" to ("atama ga itai" to "頭=頭|が=が|いたい=いたい"),
            // The skull, before what a noun takes, and the word in kanji.
            "頭がい骨" to ("zugaikotsu" to "頭がい骨=頭がい骨"),
            "頭蓋骨" to ("zugaikotsu" to "頭蓋骨=頭蓋骨")
        )
        fun read(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().romanized to
            Readings.words(line, Script.JAPANESE).joinToString("|") { "${it.text}=${it.lookup}" }
        for ((line, expected) in cases) {
            assertEquals(line, listOf(expected, expected), listOf(read(line), TestUniDic.reading { read(line) }))
        }
        assertEquals("あたま", Readings.words("頭がいてえ", Script.JAPANESE).first().reading)
        assertEquals("あたま", TestUniDic.reading { Readings.words("頭がいてえ", Script.JAPANESE).first().reading })
        for (line in listOf("頭がいを割る", "頭がいの中", "頭がい。")) {
            assertEquals(line, "zugai", TestUniDic.reading { Readings.of(listOf(line), Script.JAPANESE).single().romanized }.take(5))
        }
        // A noun made of a noun and a verb's stem, with no particle in it, stays the word it is, whatever comes after.
        for ((line, start) in listOf("雨宿りたい" to "amayadori", "手探ります" to "tesaguri", "泣き笑いました" to "nakiwarai")) {
            assertEquals(line, start, TestUniDic.reading { Readings.of(listOf(line), Script.JAPANESE).single().romanized }.take(start.length))
        }
    }

    @Test
    fun revisedColloquialBoundariesMatchMain() {
        val cases = listOf(
            "俺よええ" to "俺=俺|よ=よ|え=え|え=え",
            "コーヒーがあめえ" to "コーヒー=コーヒー|が=が|あめ=あめ|え=え",
            "犬のなめえ" to "犬=犬|の=の|なめ=なめ|え=え",
            "ぐれえ" to "ぐれ=ぐれる|え=え",
            "返事おせえのか" to "返事=返事|おせえ=おせる|の=の|か=か",
            "返事おせえでした" to "返事=返事|おせえ=おせる|でした=です",
            "返事おせえから帰る" to "返事=返事|おせえ=おせる|から=から|帰る=帰る",
            "今日、おせえ" to "今日=今日|おせ=おせる|え=え",
            "このジュースあめえ" to "この=この|ジュース=ジュース|あめ=あめ|え=え",
            "おせえでした" to "おせえ=おせる|でした=です",
            "あめえのか" to "あめ=あめ|え=え|の=の|か=か",
            "あめえは" to "あめ=あめ|え=え|は=は",
            "おせえを外す" to "おせえ=おせる|を=を|外す=外す",
            "なめえを教えて" to "なめえ=なめる|を=を|教えて=教える",
            "きたねえ水" to "きた=くる|ね=ね|え=え|水=水",
            "きたねえな" to "きた=くる|ね=ね|え=え|な=な",
            "まじでいてえ" to "まじで=まじ|いて=いる|え=え",
            "動くと、いてえ" to "動くと=動く|いて=いる|え=え",
            "あめえのおいしいね" to "あめ=あめ|え=え|の=の|おいしい=おいしい|ね=ね",
            "百メートルぐれえ" to "百メートル=百|ぐれ=ぐれる|え=え",
            "靴を脱いでいたら、いてえ" to "靴=靴|を=を|脱いで=脱ぐ|いたら=いる|いて=いる|え=え",
            "とってもおせえ" to "とっても=とっても|おせ=おす|え=え",
            "まったくおせえ" to "まったく=まったく|おせ=おす|え=え",
            "本当におせえ" to "本当に=本当に|おせ=おす|え=え",
            "針で、マジいてえ" to "針=針|で=で|マジ=マジ|いて=いる|え=え",
            "一時間ぐれえ待った" to "一時間=一|ぐれえ=ぐれる|待った=待つ",
            "百ぐれえ" to "百=百|ぐれ=ぐれる|え=え",
            "それぐれえなら大丈夫" to "それ=それ|ぐれえ=ぐれる|なら=だ|大丈夫=大丈夫",
            "超くれえ" to "超=超|くれ=くれる|え=え",
            "くれえ部屋" to "くれ=くれる|え=え|部屋=部屋",
            "おせえ！早くしろ" to "おせえ=おせる|早く=早い|しろ=する",
            "ああ、なげえ" to "ああ=ああ|なげ=なげる|え=え",
            "このジュースあめー" to "この=この|ジュース=ジュース|あめー=あめ",
        )
        fun check() {
            for ((line, words) in cases) {
                assertEquals(line, words, Readings.words(line, Script.JAPANESE).joinToString("|") { "${it.text}=${it.lookup}" })
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    private fun assertReadsInBothModes(cases: List<Pair<String, Pair<String, String>>>) {
        for ((line, expected) in cases) assertReadsInModes(line, expected, expected)
    }

    private fun assertReadsInModes(line: String, ipadic: Pair<String, String>, unidic: Pair<String, String>) {
        fun read() = Readings.of(listOf(line), Script.JAPANESE).single().romanized to
            Readings.words(line, Script.JAPANESE).joinToString("|") { "${it.text}=${it.lookup}" }
        assertEquals(line, listOf(ipadic, unidic), listOf(read(), TestUniDic.reading(::read)))
    }

    @Test
    fun colloquialAdjectivesReadAfterAnAdverbBeforeANounAndBeforeNda() = assertReadsInBothModes(listOf(
        // After an adverb, the adjective is where the line ends.
        "めっちゃかわええ" to ("metcha kawaee" to "めっちゃ=めっちゃ|かわええ=かわいい"),
        "ほんまにかわええ" to ("honma ni kawaee" to "ほんま=ほんま|に=に|かわええ=かわいい"),
        "いつもかわええ" to ("itsumo kawaee" to "いつも=いつも|かわええ=かわいい"),
        "やっぱかわええ" to ("yappa kawaee" to "やっぱ=やっぱ|かわええ=かわいい"),
        "もっとかわええ" to ("motto kawaee" to "もっと=もっと|かわええ=かわいい"),
        "めっちゃかっこええ" to ("metcha kakkoee" to "めっちゃ=めっちゃ|かっこええ=かっこいい"),
        "めっちゃ気持ちええ" to ("metcha kimochiee" to "めっちゃ=めっちゃ|気持ちええ=気持ちいい"),
        // Before a noun, which a command can't take.
        "君はあめえ奴" to ("kimi wa amee yatsu" to "君=君|は=は|あめえ=あまい|奴=奴"),
        "君はあめえ人" to ("kimi wa amee hito" to "君=君|は=は|あめえ=あまい|人=人"),
        "あめえこと" to ("amee koto" to "あめえ=あまい|こと=こと"),
        "君はおせえこと" to ("kimi wa osee koto" to "君=君|は=は|おせえ=おそい|こと=こと"),
        "君はうめえこと" to ("kimi wa umee koto" to "君=君|は=は|うめえ=うまい|こと=こと"),
        "かてえもの" to ("katee mono" to "かてえ=かたい|もの=もの"),
        "せめえ部屋" to ("semee heya" to "せめえ=せまい|部屋=部屋"),
        "ひでえ人" to ("hidee hito" to "ひでえ=ひどい|人=人"),
        "ひでえ話" to ("hidee hanashi" to "ひでえ=ひどい|話=話"),
        "ひでえこと" to ("hidee koto" to "ひでえ=ひどい|こと=こと"),
        "おせえ返事" to ("osee henji" to "おせえ=おそい|返事=返事"),
        "だせえ服" to ("dasee fuku" to "だせえ=ださい|服=服"),
        "きめえのいいやつ" to ("kimee no ii yatsu" to "きめえ=きもい|の=の|いい=いい|やつ=やつ"),
        // But a verb's て before a noun, and くれ, which a quantity takes, stay as the dictionary splits them.
        "ここにいてえ奴" to ("koko ni ite e yatsu" to "ここ=ここ|に=に|いて=いる|え=え|奴=奴"),
        "これくれえ" to ("kore kure e" to "これ=これ|くれ=くれる|え=え"),
        // Before the ん that explains, and before more than a particle that ends the sentence.
        "すげえんだ" to ("sugee nda" to "すげえ=すごい|んだ=ん"),
        "頭がいてえんだ" to ("atama ga itee nda" to "頭=頭|が=が|いてえ=いたい|んだ=ん"),
        "頭がいてえんだよ" to ("atama ga itee nda yo" to "頭=頭|が=が|いてえ=いたい|んだ=ん|よ=よ"),
        "頭がいてえなあ" to ("atama ga itee naa" to "頭=頭|が=が|いてえ=いたい|なあ=なあ"),
        "頭がいてえから" to ("atama ga itee kara" to "頭=頭|が=が|いてえ=いたい|から=から"),
        "頭がいてえけど" to ("atama ga iteekedo" to "頭=頭|が=が|いてえけど=いたい"),
        "頭がいてえし" to ("atama ga iteeshi" to "頭=頭|が=が|いてえし=いたい"),
        "おせえから帰る" to ("osee kara kaeru" to "おせえ=おそい|から=から|帰る=帰る"),
        "おせえのか" to ("osee no ka" to "おせえ=おそい|の=の|か=か")
    ))

    @Test
    fun kansaiEeIsIiBeforeANounOrEndingAPhrase() = assertReadsInBothModes(listOf(
        "ええ子" to ("ee ko" to "ええ=いい|子=子"),
        "ええ人" to ("ee hito" to "ええ=いい|人=人"),
        "ええ曲" to ("ee kyoku" to "ええ=いい|曲=曲"),
        "ええ加減" to ("ee kagen" to "ええ=いい|加減=加減"),
        "どうでもええ" to ("doo demo ee" to "どう=どう|でも=でも|ええ=いい"),
        "ええやん" to ("eeyan" to "ええやん=いい"),
        "かっこええやん" to ("kakkoeeyan" to "かっこええやん=かっこいい"),
        "母はええ人だ" to ("haha wa ee hito da" to "母=母|は=は|ええ=いい|人=人|だ=だ"),
        // Alone it is yes. And おめえ with ら after it is still you, all of you.
        "ええ" to ("ee" to "ええ=ええ"),
        "おめえら" to ("omeera" to "おめえら=お前")
    ))

    @Test
    fun kansaiEeConsumesBothFillersAndKeepsTheFollowingWords() = assertReadsInBothModes(listOf(
        "ええ子と犬" to ("ee ko to inu" to "ええ=いい|子=子|と=と|犬=犬")
    ))

    @Test
    fun aSmallEDrawsOutAShiftedAdjectiveAsAFullOneDoes() = assertReadsInBothModes(listOf(
        "頭がいてぇ" to ("atama ga itee" to "頭=頭|が=が|いてぇ=いたい"),
        "すげぇ" to ("sugee" to "すげぇ=すごい"),
        "やべぇ" to ("yabee" to "やべぇ=やばい"),
        "まじやべぇ" to ("maji yabee" to "まじ=まじ|やべぇ=やばい"),
        "うっせぇわ" to ("ussee wa" to "うっせぇ=うっさい|わ=わ"),
        "うるせぇな" to ("urusee na" to "うるせぇ=うるさい|な=な"),
        "かっけぇ" to ("kakkee" to "かっけぇ=かっこいい"),
        // A verb after its place stays the verb, and ぇ said with the kana before it, ちぇ, stays a sound of its own.
        "ここにいてぇ" to ("koko ni itee" to "ここ=ここ|に=に|いてぇ=いる"),
        "ちぇっ" to ("che" to "ちぇっ=ちぇっ")
    ))

    @Test
    fun haeeAndYoeeAreAdjectivesWhereNoParticleCanStand() = assertReadsInBothModes(listOf(
        "はええ" to ("haee" to "はええ=はやい"),
        "はええよ" to ("haee yo" to "はええ=はやい|よ=よ"),
        "おい、はええよ" to ("oi、 haee yo" to "おい=おい|はええ=はやい|よ=よ"),
        "足がはええ" to ("ashi ga haee" to "足=足|が=が|はええ=はやい"),
        "よええ" to ("yoee" to "よええ=よわい"),
        // よ and や never go after another particle: weak to you.
        "君によええ" to ("kimi ni yoee" to "君=君|に=に|よええ=よわい")
    ))

    @Test
    fun haAfterAParticleItGoesAfterStaysTheTopicBeforeEe() = assertReadsInBothModes(listOf(
        "君にはええ人" to ("kimi ni wa ee hito" to "君=君|に=に|は=は|ええ=いい|人=人"),
        "ここではええ" to ("koko de wa ee" to "ここ=ここ|で=で|は=は|ええ=いい"),
        "今日からはええ子になる" to ("kyoo kara wa ee ko ni naru" to "今日=今日|から=から|は=は|ええ=いい|子=子|に=に|なる=なる"),
        "見てはええって" to ("mite wa ee tte" to "見て=見る|は=は|ええ=いい|って=って"),
        "学校へはええ" to ("gakkoo e wa ee" to "学校=学校|へ=へ|は=は|ええ=いい"),
        "家まではええ" to ("ie made wa ee" to "家=家|まで=まで|は=は|ええ=いい"),
        "友達とはええ" to ("tomodachi to wa ee" to "友達=友達|と=と|は=は|ええ=いい"),
        "今日ばかりはええ" to ("kyoo bakari wa ee" to "今日=今日|ばかり=ばかり|は=は|ええ=いい"),
        "今度こそはええ曲を" to ("kondo koso wa ee kyoku o" to "今度=今度|こそ=こそ|は=は|ええ=いい|曲=曲|を=を"),
        "この時ばかりはええ" to ("kono toki bakari wa ee" to "この=この|時=時|ばかり=ばかり|は=は|ええ=いい"),
        "次こそはええ" to ("tsugi koso wa ee" to "次=次|こそ=こそ|は=は|ええ=いい"),
        "この日ばかりはええ" to ("kono hi bakari wa ee" to "この=この|日=日|ばかり=ばかり|は=は|ええ=いい"),
        "来世こそはええ人生を" to ("raise koso wa ee jinsee o" to "来世=来世|こそ=こそ|は=は|ええ=いい|人生=人生|を=を"),
        "今だけはええ" to ("ima dake wa ee" to "今=今|だけ=だけ|は=は|ええ=いい"),
        "あいつこそはええよ" to ("aitsu koso wa ee yo" to "あいつ=あいつ|こそ=こそ|は=は|ええ=いい|よ=よ"),
        // は can't go after が, を or も, so there it's 早い.
        "足がはええ" to ("ashi ga haee" to "足=足|が=が|はええ=はやい"),
        "今日がはええ" to ("kyoo ga haee" to "今日=今日|が=が|はええ=はやい"),
        "金をはええ奴" to ("kin o haee yatsu" to "金=金|を=を|はええ=はやい|奴=奴"),
        "足もはええ" to ("ashi mo haee" to "足=足|も=も|はええ=はやい"),
        // Nor after でも, さえ, しか, ば, けど, けれど or けれども: even he is quick, if you hurry it's quick, I saw it but
        // it's quick.
        "あいつでもはええ" to ("aitsu demo haee" to "あいつ=あいつ|でも=でも|はええ=はやい"),
        // But でも after a question word means any, and は goes after it when "not" comes next: not just anything is good.
        "何でもはええわけやない" to ("nan demo wa ee wake ya nai" to "何=何|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
        "誰でもはええってもんちゃう" to
            ("dare demo wa ee tte mon chau" to "誰=誰|でも=でも|は=は|ええ=いい|って=って|もん=もん|ちゃう=ちゃう"),
        "何時でもはええわけやない" to ("nanji demo wa ee wake ya nai" to "何時=何|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
        "どんな人でもはええわけやない" to
            ("donna hito demo wa ee wake ya nai" to "どんな=どんな|人=人|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
        "どいつでもはええわけやない" to ("doitsu demo wa ee wake ya nai" to "どいつ=どいつ|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
        "なんぼでもはええわけやない" to ("nanbo demo wa ee wake ya nai" to "なんぼ=なんぼ|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
        "幾らでもはええわけやない" to ("ikura demo wa ee wake ya nai" to "幾ら=幾ら|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
        "君は何でもはええわけやない" to
            ("kimi wa nan demo wa ee wake ya nai" to "君=君|は=は|何=何|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
        "ナニでもはええわけやない" to ("nani demo wa ee wake ya nai" to "ナニ=ナニ|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
        "ダレでもはええわけやない" to ("dare demo wa ee wake ya nai" to "ダレ=ダレ|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"),
        // The question word can start a longer phrase: not every small thing is fine.
        "どんな小さな事でもはええわけやない" to (
            "donna chiisana koto demo wa ee wake ya nai" to
                "どんな=どんな|小さな=小さな|事=事|でも=でも|は=は|ええ=いい|わけ=わけ|や=や|ない=ない"
            ),
        // The "not" can be ねえ, あらへん or ん, after もん and って too.
        "何でもはええもんやない" to ("nan demo wa ee mon ya nai" to "何=何|でも=でも|は=は|ええ=いい|もん=もん|や=や|ない=ない"),
        "何でもはええわけじゃねえ" to ("nan demo wa ee wake ja nee" to "何=何|でも=でも|は=は|ええ=いい|わけ=わけ|じゃ=じゃ|ねえ=ない"),
        "何でもはええわけあらへん" to ("nan demo wa ee wake arahen" to "何=何|でも=でも|は=は|ええ=いい|わけ=わけ|あらへん=ある"),
        "何でもはええって言えん" to ("nan demo wa ee tte ien" to "何=何|でも=でも|は=は|ええ=いい|って=って|言えん=言える"),
        // With nothing that says "not", any time is quick: always quick.
        "何時でもはええ" to ("nanji demo haee" to "何時=何|でも=でも|はええ=はやい"),
        "いつでもはええな" to ("itsu demo haee na" to "いつ=いつ|でも=でも|はええ=はやい|な=な"),
        // A tail that could say "not" but doesn't: always quick, after all, no wonder, they say.
        "いつでもはええもんな" to ("itsu demo haee mon na" to "いつ=いつ|でも=でも|はええ=はやい|もん=もん|な=な"),
        "いつでもはええわけだ" to ("itsu demo haee wake da" to "いつ=いつ|でも=でも|はええ=はやい|わけ=わけ|だ=だ"),
        "あいつはいつでもはええって" to
            ("aitsu wa itsu demo haee tte" to "あいつ=あいつ|は=は|いつ=いつ|でも=でも|はええ=はやい|って=って"),
        // A question word starts its phrase: the flashy one, the shabby one is quick, even.
        "派手なんでもはええ" to ("hadena n demo haee" to "派手な=派手|ん=ん|でも=でも|はええ=はやい"),
        "派手なんでもはええわけやない" to
            ("hadena n demo haee wake ya nai" to "派手な=派手|ん=ん|でも=でも|はええ=はやい|わけ=わけ|や=や|ない=ない"),
        "ボロなんでもはええわけやない" to
            ("boro nan demo haee wake ya nai" to "ボロ=ボロい|なん=なん|でも=でも|はええ=はやい|わけ=わけ|や=や|ない=ない"),
        "足さえはええよ" to ("ashi sae haee yo" to "足=足|さえ=さえ|はええ=はやい|よ=よ"),
        "これしかはええ道はない" to ("kore shika haee michi wa nai" to "これ=これ|しか=しか|はええ=はやい|道=道|は=は|ない=ない"),
        "急げばはええ" to ("isogeba haee" to "急げば=急ぐ|はええ=はやい"),
        "見たけどはええ" to ("mitakedo haee" to "見たけど=見る|はええ=はやい"),
        "見たけれどはええ" to ("mitakeredo haee" to "見たけれど=見る|はええ=はやい"),
        "見たけれどもはええ" to ("mitakeredomo haee" to "見たけれども=見る|はええ=はやい"),
        // Nor after a topic or the end of a sentence: mom is quick.
        "母ははええ" to ("haha wa haee" to "母=母|は=は|はええ=はやい"),
        "そうだよはええ" to ("sooda yo haee" to "そうだ=そう|よ=よ|はええ=はやい")
    ))

    @Test
    fun doitsuIsWhichOneNotTheVerbToStepAside() = assertReadsInBothModes(listOf(
        // IPADIC cuts it in two, どい from どく and つ, and before も it's ど and いつも.
        "どいつ" to ("doitsu" to "どいつ=どいつ"),
        "どいつも" to ("doitsu mo" to "どいつ=どいつ|も=も"),
        "どいつもこいつも" to ("doitsu mo koitsu mo" to "どいつ=どいつ|も=も|こいつ=こいつ|も=も"),
        "ドイツも" to ("doitsu mo" to "ドイツ=ドイツ|も=も"),
        // At the end of a line, the tokenizer cuts でも after 誰 too.
        "どいつでも" to ("doitsu de mo" to "どいつ=どいつ|で=で|も=も"),
        "誰でも" to ("dare de mo" to "誰=誰|で=で|も=も"),
        // Before ら, か, で and が too: which of you lot, which one is it, decide by which one, which one did it.
        "どいつら" to ("doitsura" to "どいつら=どいつ"),
        "どいつか" to ("doitsu ka" to "どいつ=どいつ|か=か"),
        "どいつで決める" to ("doitsu de kimeru" to "どいつ=どいつ|で=で|決める=決める"),
        "どいつが" to ("doitsu ga" to "どいつ=どいつ|が=が"),
        // After a particle, it starts its phrase: this one and that one, you or which one.
        "あいつもどいつも" to ("aitsu mo doitsu mo" to "あいつ=あいつ|も=も|どいつ=どいつ|も=も"),
        "君かどいつか" to ("kimi ka doitsu ka" to "君=君|か=か|どいつ=どいつ|か=か"),
        "この人かどいつも選べ" to ("kono hito ka doitsu mo erabe" to "この=この|人=人|か=か|どいつ=どいつ|も=も|選べ=選ぶ"),
        // A verb can end a question with か or のか. Neither starts the corner.
        "あるかどいつも？" to ("aru ka doitsu mo？" to "ある=ある|か=か|どいつ=どいつ|も=も"),
        "見るのかどいつも" to ("miru no ka doitsu mo" to "見る=見る|の=の|か=か|どいつ=どいつ|も=も"),
        // Nor does の without a noun. IPADIC tags ＃ as a noun, but it's just a mark.
        "のかどいつも" to ("no ka doitsu mo" to "の=の|か=か|どいつ=どいつ|も=も"),
        "＃のかどいつも" to ("＃ no ka doitsu mo" to "の=の|か=か|どいつ=どいつ|も=も"),
        // After a verb, ど is "even though".
        "待てどいつも" to ("matedo itsumo" to "待てど=待つ|いつも=いつも"),
        // After a word's other kana, ど ends it: the window, always, and the corner, always, where か can't be a particle
        // at the start of the line.
        "まどいつも" to ("mado itsumo" to "まど=まど|いつも=いつも"),
        "かどいつも" to ("kado itsumo" to "かど=かど|いつも=いつも")
    ))

    @Test
    fun aCornerAfterADeterminerIsNotAQuestionWord() = assertReadsInBothModes(listOf(
        "このかどいつも曲がる" to ("kono kado itsumo magaru" to "この=この|かど=かど|いつも=いつも|曲がる=曲がる"),
        "そのかどいつも曲がる" to ("sono kado itsumo magaru" to "その=その|かど=かど|いつも=いつも|曲がる=曲がる"),
        "どのかどいつも曲がる" to ("dono kado itsumo magaru" to "どの=どの|かど=かど|いつも=いつも|曲がる=曲がる"),
        "こんなかどいつも曲がる" to ("konna kado itsumo magaru" to "こんな=こんな|かど=かど|いつも=いつも|曲がる=曲がる"),
        "あんなかどいつも曲がる" to ("anna kado itsumo magaru" to "あんな=あんな|かど=かど|いつも=いつも|曲がる=曲がる")
    ))

    @Test
    fun aCornerAfterAnoIsNotAQuestionWord() = assertReadsInBothModes(listOf(
        "あのかどいつも曲がる" to ("ano kado itsumo magaru" to "あの=あの|かど=かど|いつも=いつも|曲がる=曲がる")
    ))

    @Test
    fun aCornerAfterANounWithNoIsNotAQuestionWord() = assertReadsInBothModes(listOf(
        "例のかどいつも曲がる" to ("ree no kado itsumo magaru" to "例=例|の=の|かど=かど|いつも=いつも|曲がる=曲がる"),
        "君のかどいつも曲がる" to ("kimi no kado itsumo magaru" to "君=君|の=の|かど=かど|いつも=いつも|曲がる=曲がる"),
        "君のかどいつも 曲がる" to ("kimi no kado itsumo magaru" to "君=君|の=の|かど=かど|いつも=いつも|曲がる=曲がる"),
        "駅のかどいつも曲がる" to ("eki no kado itsumo magaru" to "駅=駅|の=の|かど=かど|いつも=いつも|曲がる=曲がる")
    ))

    @Test
    fun doitsuCanFollowAQuestionAfterANounsNo() = assertReadsInBothModes(listOf(
        "これは君のかどいつも聞いてくる" to ("kore wa kimi no ka doitsu mo kiite kuru" to
            "これ=これ|は=は|君=君|の=の|か=か|どいつ=どいつ|も=も|聞いて=聞く|くる=くる"),
        "それ君のかどいつも聞く" to ("sore kimi no ka doitsu mo kiku" to "それ=それ|君=君|の=の|か=か|どいつ=どいつ|も=も|聞く=聞く"),
        "誰のかどいつも知りたがる" to ("dare no ka doitsu mo shiritagaru" to "誰=誰|の=の|か=か|どいつ=どいつ|も=も|知りたがる=知る"),
        "何のかどいつもわからない" to ("nan no ka doitsu mo wakaranai" to "何=何|の=の|か=か|どいつ=どいつ|も=も|わからない=わかる"),
        // A question verb also works after a noun other than a pronoun.
        "兄のかどいつも聞く" to ("ani no ka doitsu mo kiku" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|聞く=聞く"),
        "するのかどうか" to ("suru no ka doo ka" to "する=する|の=の|か=か|どう=どう|か=か")
    ))

    @Test
    fun aCornerKeepsItsukaAsOneWord() = assertReadsInBothModes(listOf(
        "このかどいつか曲がる" to ("kono kado itsuka magaru" to "この=この|かど=かど|いつか=いつか|曲がる=曲がる"),
        "駅のかどいつか曲がる" to ("eki no kado itsuka magaru" to "駅=駅|の=の|かど=かど|いつか=いつか|曲がる=曲がる"),
        "君のかどいつか曲がる" to ("kimi no kado itsuka magaru" to "君=君|の=の|かど=かど|いつか=いつか|曲がる=曲がる"),
        "あのかどいつか" to ("ano kado itsuka" to "あの=あの|かど=かど|いつか=いつか")
    ))

    @Test
    fun cornerCluesStartAfterTheItsukuStem() = assertReadsInBothModes(listOf(
        // In いつかず (without settling), いつか is part of いつく, not "someday". The scan starts after that piece.
        "君のかどいつかずに回る猫" to ("kimi no kado itsukazu ni mawaru neko" to
            "君=君|の=の|かど=かど|いつかず=いつく|に=に|回る=回る|猫=猫")
    ))

    @Test
    fun itsukaStaysWithAnOwnerEvenWithoutACornerClue() = assertReadsInBothModes(listOf(
        "君のかどいつか" to ("kimi no ka do itsuka" to "君=君|の=の|か=か|ど=ど|いつか=いつか"),
        "君のかどいつか見た" to ("kimi no ka do itsuka mita" to "君=君|の=の|か=か|ど=ど|いつか=いつか|見た=見る"),
        "誰のかどいつか分かる" to ("dare no ka do itsuka wakaru" to "誰=誰|の=の|か=か|ど=ど|いつか=いつか|分かる=分かる"),
        "これは君のかどいつか聞く" to ("kore wa kimi no ka do itsuka kiku" to "これ=これ|は=は|君=君|の=の|か=か|ど=ど|いつか=いつか|聞く=聞く"),
        "駅のかどいつか聞く" to ("eki no ka do itsuka kiku" to "駅=駅|の=の|か=か|ど=ど|いつか=いつか|聞く=聞く")
    ))

    @Test
    fun aPlainNounKeepsTheCornerBeforeItsukaEvenWithoutATurn() = assertReadsInBothModes(listOf(
        "駅のかどいつか" to ("eki no kado itsuka" to "駅=駅|の=の|かど=かど|いつか=いつか"),
        "駅のかどいつか暗い" to ("eki no kado itsuka kurai" to "駅=駅|の=の|かど=かど|いつか=いつか|暗い=暗い"),
        "机のかどいつか痛い" to ("tsukue no kado itsuka itai" to "机=机|の=の|かど=かど|いつか=いつか|痛い=痛い")
    ))

    @Test
    fun timeWordsDoNotTakeDoFromTheWordBefore() = assertReadsInBothModes(listOf(
        "夢などいつか消える" to ("yume nado itsuka kieru" to "夢=夢|など=など|いつか=いつか|消える=消える"),
        "君などいつも笑う" to ("kimi nado itsumo warau" to "君=君|など=など|いつも=いつも|笑う=笑う"),
        "なんどいつも" to ("nando itsumo" to "なんど=なんど|いつも=いつも")
    ))

    @Test
    fun aCornerClueCanFollowAnAdverbOrParticlePhrase() = assertReadsInBothModes(listOf(
        "君のかどいつも右に曲がる" to ("kimi no kado itsumo migi ni magaru" to "君=君|の=の|かど=かど|いつも=いつも|右=右|に=に|曲がる=曲がる"),
        "君のかどいつもすぐ曲がる" to ("kimi no kado itsumo sugu magaru" to "君=君|の=の|かど=かど|いつも=いつも|すぐ=すぐ|曲がる=曲がる"),
        "兄のかどいつもすぐ聞く" to ("ani no ka doitsu mo sugu kiku" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|すぐ=すぐ|聞く=聞く")
    ))

    @Test
    fun cornerCluesCrossACommaButNotASentenceEnd() = assertReadsInBothModes(listOf(
        "君のかどいつも、曲がる" to ("kimi no kado itsumo、 magaru" to "君=君|の=の|かど=かど|いつも=いつも|曲がる=曲がる"),
        "兄のかどいつも、聞く" to ("ani no ka doitsu mo、 kiku" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|聞く=聞く"),
        "君のかどいつも。曲がる" to ("kimi no ka doitsu mo。 magaru" to "君=君|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる"),
        "君のかどいつも\n曲がる" to ("kimi no ka doitsu mo magaru" to "君=君|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる"),
        "駅のかどいつも。聞く" to ("eki no kado itsumo。 kiku" to "駅=駅|の=の|かど=かど|いつも=いつも|聞く=聞く")
    ))

    @Test
    fun aClosingQuoteOrParenthesisStopsCornerClues() = assertReadsInBothModes(listOf(
        "「これ君のかどいつも」曲がる" to ("「kore kimi no ka doitsu mo」 magaru" to
            "これ=これ|君=君|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる"),
        "『これ君のかどいつも』曲がる" to ("『kore kimi no ka doitsu mo』 magaru" to
            "これ=これ|君=君|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる"),
        "（これ君のかどいつも）曲がる" to ("（kore kimi no ka doitsu mo） magaru" to
            "これ=これ|君=君|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる"),
        "「駅のかどいつも」聞く" to ("「eki no kado itsumo」 kiku" to "駅=駅|の=の|かど=かど|いつも=いつも|聞く=聞く")
    ))

    @Test
    fun aQuoteStopsCornerCluesEvenWhenTaggedAsANoun() = assertReadsInBothModes(listOf(
        "\"これ君のかどいつも\"曲がる" to ("\" kore kimi no ka doitsu mo\" magaru" to
            "これ=これ|君=君|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる"),
        "'これ君のかどいつも'曲がる" to ("' kore kimi no ka doitsu mo' magaru" to
            "これ=これ|君=君|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる"),
        "＂これ君のかどいつも＂曲がる" to ("＂ kore kimi no ka doitsu mo＂ magaru" to
            "これ=これ|君=君|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる")
    ))

    @Test
    fun aPlainNounNeedsAnEarlyAskingVerbWithoutItsOwnObject() = assertReadsInBothModes(listOf(
        "駅のかどいつも立って道を聞く" to ("eki no kado itsumo tatte michi o kiku" to
            "駅=駅|の=の|かど=かど|いつも=いつも|立って=立つ|道=道|を=を|聞く=聞く"),
        "机のかどいつもぶつけて痛いと聞く" to ("tsukue no kado itsumo butsukete itai to kiku" to
            "机=机|の=の|かど=かど|いつも=いつも|ぶつけて=ぶつける|痛い=痛い|と=と|聞く=聞く"),
        "駅のかどいつも待って知る" to ("eki no kado itsumo matte shiru" to
            "駅=駅|の=の|かど=かど|いつも=いつも|待って=待つ|知る=知る"),
        "駅のかどいつも人に道を聞く" to ("eki no kado itsumo hito ni michi o kiku" to
            "駅=駅|の=の|かど=かど|いつも=いつも|人=人|に=に|道=道|を=を|聞く=聞く"),
        "今のかどいつも聞く" to ("ima no ka doitsu mo kiku" to "今=今|の=の|か=か|どいつ=どいつ|も=も|聞く=聞く")
    ))

    @Test
    fun shireNaiIsNotAnAskingClueAfterKamo() = assertReadsInBothModes(listOf(
        "駅のかどいつも混むかも知れない" to ("eki no kado itsumo komu kamo shirenai" to
            "駅=駅|の=の|かど=かど|いつも=いつも|混む=混む|かも=かも|知れない=知れる"),
        "机のかどいつも痛いかも知れない" to ("tsukue no kado itsumo itai kamo shirenai" to
            "机=机|の=の|かど=かど|いつも=いつも|痛い=痛い|かも=かも|知れない=知れる"),
        "駅のかどいつもか も知れない" to ("eki no kado itsumo ka mo shirenai" to
            "駅=駅|の=の|かど=かど|いつも=いつも|か=か|も=も|知れない=知れる"),
        // A human owner can use a later asking clue, but 知れる is not one.
        "君のかどいつも曲がるかも知れない" to ("kimi no kado itsumo magaru kamo shirenai" to
            "君=君|の=の|かど=かど|いつも=いつも|曲がる=曲がる|かも=かも|知れない=知れる")
    ))

    @Test
    fun shireNaiIsNotAnAskingClueInsideACompoundVerb() {
        assertReadsInModes(
            "駅のかどいつも計り知れない",
            "eki no kado itsumo hakari shirenai" to "駅=駅|の=の|かど=かど|いつも=いつも|計り=計る|知れない=知れる",
            "eki no kado itsumo hakarishirenai" to "駅=駅|の=の|かど=かど|いつも=いつも|計り知れない=計り知れる"
        )
        assertReadsInModes(
            "君のかどいつも曲がると奥が計り知れない",
            "kimi no kado itsumo magaruto oku ga hakari shirenai" to
                "君=君|の=の|かど=かど|いつも=いつも|曲がると=曲がる|奥=奥|が=が|計り=計る|知れない=知れる",
            "kimi no kado itsumo magaruto oku ga hakarishirenai" to
                "君=君|の=の|かど=かど|いつも=いつも|曲がると=曲がる|奥=奥|が=が|計り知れない=計り知れる"
        )
    }

    @Test
    fun shireNaiDoesNotMakeAnAskingClueOnItsOwn() = assertReadsInBothModes(listOf(
        "駅のかどいつも得体の知れない" to ("eki no kado itsumo etai no shirenai" to
            "駅=駅|の=の|かど=かど|いつも=いつも|得体=得体|の=の|知れない=知れる"),
        "駅のかどいつも数知れない人" to ("eki no kado itsumo suu shirenai hito" to
            "駅=駅|の=の|かど=かど|いつも=いつも|数=数|知れない=知れる|人=人"),
        "駅のかどいつも名も知れない" to ("eki no kado itsumo na mo shirenai" to
            "駅=駅|の=の|かど=かど|いつも=いつも|名=名|も=も|知れない=知れる"),
        "駅のかどいつも気が知れない" to ("eki no kado itsumo ki ga shirenai" to
            "駅=駅|の=の|かど=かど|いつも=いつも|気=気|が=が|知れない=知れる"),
        "駅のかどいつも知れない" to ("eki no kado itsumo shirenai" to
            "駅=駅|の=の|かど=かど|いつも=いつも|知れない=知れる")
    ))

    @Test
    fun potentialAskingVerbsKeepTheQuestionParticle() = assertReadsInBothModes(listOf(
        "兄のかどいつも聞けない" to ("ani no ka doitsu mo kikenai" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|聞けない=聞ける"),
        "兄のかどいつも怖くて聞けない" to ("ani no ka doitsu mo kowakute kikenai" to
            "兄=兄|の=の|か=か|どいつ=どいつ|も=も|怖くて=怖い|聞けない=聞ける"),
        // IPADIC gives 訊け the base 訊く, unlike 聞ける.
        "兄のかどいつも訊けない" to ("ani no ka doitsu mo kike nai" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|訊け=訊く|ない=ない"),
        "兄のかどいつも問えない" to ("ani no ka doitsu mo toenai" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|問えない=問える"),
        // 兄 keeps the question without 知れる supplying an asking clue.
        "兄のかどいつも知れない" to ("ani no ka doitsu mo shirenai" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|知れない=知れる")
    ))

    @Test
    fun weakOrConflictingCornerCluesFallBackToTheOwner() = assertReadsInBothModes(listOf(
        "これは兄のかどいつも、曲がる前に聞く" to ("kore wa ani no ka doitsu mo、 magaru mae ni kiku" to
            "これ=これ|は=は|兄=兄|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる|前=前|に=に|聞く=聞く"),
        "君のかどいつも狭くて曲がりにくい" to ("kimi no ka doitsu mo semakute magari nikui" to
            "君=君|の=の|か=か|どいつ=どいつ|も=も|狭くて=狭い|曲がり=曲がる|にくい=にくい"),
        "お前のかどいつも痛くて曲がる" to ("omae no ka doitsu mo itakute magaru" to
            "お前=お前|の=の|か=か|どいつ=どいつ|も=も|痛くて=痛い|曲がる=曲がる"),
        "机のかどいつも痛い" to ("tsukue no kado itsumo itai" to "机=机|の=の|かど=かど|いつも=いつも|痛い=痛い"),
        "駅のかどいつも暗い" to ("eki no kado itsumo kurai" to "駅=駅|の=の|かど=かど|いつも=いつも|暗い=暗い"),
        "駅のかどいつも" to ("eki no kado itsumo" to "駅=駅|の=の|かど=かど|いつも=いつも"),
        "これは君のかどいつも笑う" to ("kore wa kimi no ka doitsu mo warau" to
            "これ=これ|は=は|君=君|の=の|か=か|どいつ=どいつ|も=も|笑う=笑う"),
        "君のかどいつも" to ("kimi no ka doitsu mo" to "君=君|の=の|か=か|どいつ=どいつ|も=も"),
        "幾らのかどいつも" to ("ikura no ka doitsu mo" to "幾ら=幾ら|の=の|か=か|どいつ=どいつ|も=も"),
        "太郎のかどいつも" to ("taroo no ka doitsu mo" to "太郎=太郎|の=の|か=か|どいつ=どいつ|も=も"),
        "東京のかどいつも" to ("tookyoo no kado itsumo" to "東京=東京|の=の|かど=かど|いつも=いつも"),
        "お前のかどいつも痛い" to ("omae no ka doitsu mo itai" to "お前=お前|の=の|か=か|どいつ=どいつ|も=も|痛い=痛い")
    ))

    @Test
    fun commonWordsForPeopleCanOwnWhatTheQuestionAsksAbout() = assertReadsInBothModes(listOf(
        "父さん" to "toosan", "母さん" to "kaasan", "お父さん" to "otoosan", "お母さん" to "okaasan",
        "兄貴" to "aniki", "姉貴" to "aneki", "友だち" to "tomodachi", "ともだち" to "tomodachi",
        "少年" to "shoonen", "少女" to "shoojo", "男" to "otoko", "女" to "onna", "仲間" to "nakama", "家族" to "kazoku"
    ).map { (owner, romaji) ->
        "${owner}のかどいつも" to ("$romaji no ka doitsu mo" to "$owner=$owner|の=の|か=か|どいつ=どいつ|も=も")
    })

    @Test
    fun aPersonEndingCountsEvenWhenTheDictionaryJoinsItToTheWord() = assertReadsInBothModes(listOf(
        "おじさんのかどいつも" to ("ojisan no ka doitsu mo" to "おじさん=おじさん|の=の|か=か|どいつ=どいつ|も=も"),
        "赤ちゃんのかどいつも" to ("akachan no ka doitsu mo" to "赤ちゃん=赤ちゃん|の=の|か=か|どいつ=どいつ|も=も"),
        "太郎くんのかどいつも" to ("tarookun no ka doitsu mo" to "太郎くん=太郎|の=の|か=か|どいつ=どいつ|も=も"),
        "たくさんのかどいつも" to ("takusan no kado itsumo" to "たくさん=たくさん|の=の|かど=かど|いつも=いつも")
    ))

    @Test
    fun askingWhetherSomeoneTurnsStillPointsToTheCorner() = assertReadsInBothModes(listOf(
        "駅のかどいつも曲がるか聞く" to ("eki no kado itsumo magaru ka kiku" to "駅=駅|の=の|かど=かど|いつも=いつも|曲がる=曲がる|か=か|聞く=聞く"),
        "誰のかどいつも曲がるか知らない" to ("dare no kado itsumo magaru ka shiranai" to
            "誰=誰|の=の|かど=かど|いつも=いつも|曲がる=曲がる|か=か|知らない=知る"),
        "誰のかどいつも曲がったか知らない" to ("dare no kado itsumo magatta ka shiranai" to
            "誰=誰|の=の|かど=かど|いつも=いつも|曲がった=曲がる|か=か|知らない=知る"),
        // A space can split かも, but it still does not turn the verb before it into a question.
        "君のかどいつも曲がるか も知れないけど聞く" to ("kimi no ka doitsu mo magaru ka mo shirenaikedo kiku" to
            "君=君|の=の|か=か|どいつ=どいつ|も=も|曲がる=曲がる|か=か|も=も|知れないけど=知れる|聞く=聞く")
    ))

    @Test
    fun anExplanatoryEndingAfterATurnCanStillLeadIntoItsQuestion() = assertReadsInBothModes(listOf(
        "誰のかどいつも曲がるのか知らない" to ("dare no kado itsumo magaru no ka shiranai" to
            "誰=誰|の=の|かど=かど|いつも=いつも|曲がる=曲がる|の=の|か=か|知らない=知る"),
        "誰のかどいつも曲がるんだか知らない" to ("dare no kado itsumo magaru nda ka shiranai" to
            "誰=誰|の=の|かど=かど|いつも=いつも|曲がる=曲がる|んだ=ん|か=か|知らない=知る"),
        "誰のかどいつも曲がったのか知らない" to ("dare no kado itsumo magatta no ka shiranai" to
            "誰=誰|の=の|かど=かど|いつも=いつも|曲がった=曲がる|の=の|か=か|知らない=知る")
    ))

    @Test
    fun askingCheckingOrDoubtingKeepsTheQuestionParticle() = assertReadsInBothModes(listOf(
        "兄のかどいつも訊ねる" to ("ani no ka doitsu mo tazuneru" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|訊ねる=訊ねる"),
        "兄のかどいつも確かめる" to ("ani no ka doitsu mo tashikameru" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|確かめる=確かめる"),
        "本当のかどいつも疑う" to ("hontoo no ka doitsu mo utagau" to "本当=本当|の=の|か=か|どいつ=どいつ|も=も|疑う=疑う"),
        "兄のかどいつも迷う" to ("ani no ka doitsu mo mayou" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|迷う=迷う"),
        "兄のかどいつも調べる" to ("ani no ka doitsu mo shiraberu" to "兄=兄|の=の|か=か|どいつ=どいつ|も=も|調べる=調べる")
    ))

    @Test
    fun aTurningVerbPointsToTheCornerEvenAfterAQuestionWord() = assertReadsInBothModes(listOf(
        // The question is whose or which corner they turn at, not which one of them is doing it.
        "誰のかどいつも曲がる" to ("dare no kado itsumo magaru" to "誰=誰|の=の|かど=かど|いつも=いつも|曲がる=曲がる"),
        "どこのかどいつも曲がる" to ("doko no kado itsumo magaru" to "どこ=どこ|の=の|かど=かど|いつも=いつも|曲がる=曲がる"),
        "何のかどいつも曲がる" to ("nan no kado itsumo magaru" to "何=何|の=の|かど=かど|いつも=いつも|曲がる=曲がる"),
        "誰のかどいつも曲がった" to ("dare no kado itsumo magatta" to "誰=誰|の=の|かど=かど|いつも=いつも|曲がった=曲がる"),
        "君のかどいつも回る" to ("kimi no kado itsumo mawaru" to "君=君|の=の|かど=かど|いつも=いつも|回る=回る"),
        "君のかどいつもまわる" to ("kimi no kado itsumo mawaru" to "君=君|の=の|かど=かど|いつも=いつも|まわる=まわる")
    ))

    @Test
    fun haeeBetweenANounWithNoAndANounIsTheAdjective() = assertReadsInBothModes(listOf(
        "足のはええ奴" to ("ashi no haee yatsu" to "足=足|の=の|はええ=はやい|奴=奴"),
        "仕事のはええ奴" to ("shigoto no haee yatsu" to "仕事=仕事|の=の|はええ=はやい|奴=奴"),
        "手のはええ男" to ("te no haee otoko" to "手=手|の=の|はええ=はやい|男=男"),
        "足のはええのが好き" to ("ashi no haee no ga suki" to "足=足|の=の|はええ=はやい|の=の|が=が|好き=好き"),
        "足のよええ奴" to ("ashi no yoee yatsu" to "足=足|の=の|よええ=よわい|奴=奴"),
        // An explaining ん or の after it, or a verb before の, keeps は: that one's fine, is yours fine?, watching is a good
        // thing.
        "今のはええんちゃう" to ("ima no wa ee n chau" to "今=今|の=の|は=は|ええ=いい|ん=ん|ちゃう=ちゃう"),
        "君のはええのだ" to ("kimi no wa ee noda" to "君=君|の=の|は=は|ええ=いい|のだ=の"),
        "君のはええのか" to ("kimi no wa ee no ka" to "君=君|の=の|は=は|ええ=いい|の=の|か=か"),
        "君のはええのかよ" to ("kimi no wa ee no ka yo" to "君=君|の=の|は=は|ええ=いい|の=の|か=か|よ=よ"),
        "君のはええのも" to ("kimi no wa ee no mo" to "君=君|の=の|は=は|ええ=いい|の=の|も=も"),
        "君のはええのさ" to ("kimi no wa ee no sa" to "君=君|の=の|は=は|ええ=いい|の=の|さ=さ"),
        "見るのはええこと" to ("miru no wa ee koto" to "見る=見る|の=の|は=は|ええ=いい|こと=こと"),
        // With no noun after, は is the topic: going is fine, yours is fine.
        "走るのはええ" to ("hashiru no wa ee" to "走る=走る|の=の|は=は|ええ=いい"),
        "行くのはええ" to ("iku no wa ee" to "行く=行く|の=の|は=は|ええ=いい"),
        "君のはええ" to ("kimi no wa ee" to "君=君|の=の|は=は|ええ=いい")
    ))

    @Test
    fun noParticleGoesAfterKonoSoYoeeAndHaeeAreAdjectives() = assertReadsInBothModes(listOf(
        "このよええ心" to ("kono yoee kokoro" to "この=この|よええ=よわい|心=心"),
        "このはええ" to ("kono haee" to "この=この|はええ=はやい")
    ))

    @Test
    fun aOneOrTwoEndingABiggerNumberCountsAsTheRestDo() = assertReadsInBothModes(listOf(
        "十一人" to ("juu ichinin" to "十=十|一人=一"),
        "十二人" to ("juu ninin" to "十=十|二人=二"),
        "百一人" to ("hyaku ichinin" to "百=百|一人=一"),
        "一人" to ("hitori" to "一人=一人"),
        "二人" to ("futari" to "二人=二人")
    ))

    @Test
    fun aShiftedAdjectiveAfterANounKeepsTheKanaThatCouldBeAParticle() = assertReadsInBothModes(listOf(
        "今日ねみい" to ("kyoo nemii" to "今日=今日|ねみい=ねむい"),
        "あいつさみい" to ("aitsu samii" to "あいつ=あいつ|さみい=さむい"),
        "今日かてえ" to ("kyoo katee" to "今日=今日|かてえ=かたい"),
        "まじやしい" to ("maji yashii" to "まじ=まじ|やしい=やすい"),
        // ええ after は is still the word: mother is a good person.
        "母はええ人" to ("haha wa ee hito" to "母=母|は=は|ええ=いい|人=人")
    ))

    @Test
    fun majiBeforeAKanaAdjectiveIsAWordOfItsOwn() = assertReadsInBothModes(listOf(
        "まじうざい" to ("maji uzai" to "まじ=まじ|うざい=うざい"),
        "マジうざい" to ("maji uzai" to "マジ=マジ|うざい=うざい"),
        "まじうざいよ" to ("maji uzai yo" to "まじ=まじ|うざい=うざい|よ=よ"),
        "うざい" to ("uzai" to "うざい=うざい"),
        "ださい" to ("dasai" to "ださい=ださい"),
        "まじう" to ("majiu" to "まじう=まじ")
    ))

    @Test
    fun theSkullAloneIsZugaiAsInItsCompounds() = assertReadsInBothModes(listOf(
        "頭蓋" to ("zugai" to "頭蓋=頭蓋"),
        "頭蓋の中" to ("zugai no naka" to "頭蓋=頭蓋|の=の|中=中"),
        "頭蓋骨" to ("zugaikotsu" to "頭蓋骨=頭蓋骨")
    ))

    @Test
    fun shiftedWordsStayAsTheDictionarySplitsThemWhereTheirPlaceDoesNotTell() {
        // Each word of a line and what it looks up, as before shifted words were read.
        val cases = listOf(
            // A verb in the past and a particle: you came.
            "ここまでよくきたねえ" to "ここ=ここ|まで=まで|よく=よく|きた=くる|ねえ=ねえ",
            "きたねえ、やっと会えた" to "きた=くる|ねえ=ねえ|やっと=やっと|会えた=会える",
            // A verb after its place, partner or object: いたい, to want to stay.
            "ずっとここにいてえ" to "ずっと=ずっと|ここ=ここ|に=に|いて=いる|え=え",
            "ここにいてえ奴" to "ここ=ここ|に=に|いて=いる|え=え|奴=奴",
            "君といてえ" to "君=君|と=と|いて=いる|え=え", "ひとりでいてえ" to "ひとり=ひとり|で=で|いて=いる|え=え",
            "ボタンをおせえ" to "ボタン=ボタン|を=を|おせ=おせる|え=え",
            "ボタンをおせえよな" to "ボタン=ボタン|を=を|おせえよ=おせる|な=な",
            // くれ said long, where nothing in the line marks an adjective: give, give me money, more, a dream.
            "くれえ" to "くれ=くれる|え=え", "金くれえ" to "金=金|くれ=くれる|え=え", "もっとくれえ" to "もっと=もっと|くれ=くれる|え=え",
            "夢くれえよ" to "夢=夢|くれえ=くれる|よ=よ",
            // Another command said long after a noun or an adverb it acts on: press the button, hand over the money, quick.
            "ボタンおせえ" to "ボタン=ボタン|おせ=おせる|え=え", "金だせえ" to "金=金|だせ=だせる|え=え",
            "早くだせえ" to "早く=早い|だせ=だす|え=え", "さっさとだせえ" to "さっさと=さっさと|だせ=だす|え=え",
            "今日おせえ" to "今日=今日|おせ=おせる|え=え",
            "大きな声を今こそだせえ" to "大きな=大きな|声=声|を=を|今=今|こそ=こそ|だせ=だせる|え=え",
            // A command after a counter or a pronoun, which could be ぐらい: give me five minutes, give me this.
            "五分くれえ" to "五分=五|くれ=くれる|え=え", "これくれえ" to "これ=これ|くれ=くれる|え=え",
            // With an adverb or a comma between.
            "ここにもっといてえ" to "ここ=ここ|に=に|もっと=もっと|いて=いる|え=え", "ここに、いてえ" to "ここ=ここ|に=に|いて=いる|え=え",
            "そばにもう少しだけいてえ" to "そば=そば|に=に|もう少し=もう少し|だけ=だけ|いて=いる|え=え", "君にはいてえ" to "君=君|に=に|は=は|いて=いる|え=え",
            // A verb that helps the one before it: help me, want to keep watching.
            "助けてくれえ" to "助けて=助ける|くれ=くれる|え=え", "見ていてえ" to "見て=見る|いて=いる|え=え",
            // A particle after a noun, before a word: ええ, good.
            "俺よ、ええ" to "俺=俺|よ=よ|ええ=ええ",
            "犬やええ" to "犬=犬|や=や|ええ=いい",
            // An interjection drawn out: huh?
            "あれえ？" to "あれ=あれ|え=え", "あれー" to "あれー=あれー",
            // A noun the dictionary read, drawn out: candy, not 甘え.
            "部屋にあめーがある" to "部屋=部屋|に=に|あめー=あめ|が=が|ある=ある", "なめーを教えて" to "なめー=なめ|を=を|教えて=教える",
            // Words that only end in え: a noun, a verb, and a verb after its object.
            "声え" to "声=声|え=え", "こえを出して" to "こえ=こえる|を=を|出して=出す", "金をだせえ" to "金=金|を=を|だせ=だせる|え=え",
            // A word before a particle that no noun list has.
            "あけえの壺" to "あけえ=あける|の=の|壺=壺",
            "かれえを掛け軸にした" to "かれえ=かれる|を=を|掛け軸=掛け軸|に=に|した=する",
            // A noun and an adjective spelled alike, before a particle either takes: 甘えだけ, 甘いだけ.
            "あめえだけ" to "あめ=あめ|え=え|だけ=だけ"
        )
        fun check() {
            for ((line, words) in cases) {
                assertEquals(line, words, Readings.words(line, Script.JAPANESE).joinToString("|") { "${it.text}=${it.lookup}" })
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun reviewCasesKeepDictionaryLookupsInBothModes() {
        val cases = listOf(
            "ここに明日までいてえ" to ("いて" to "いる"),
            "ここに、もっといてえ" to ("いて" to "いる"),
            "弟がそこに！いてえ！" to ("いて" to "いる"),
            "ちゃんとだせえ" to ("だせ" to "だす"),
            "直ぐだせえ" to ("だせ" to "だする"),
            "ボタンを思い切っておせえ" to ("おせ" to "おす"),
            "時計の針をとにかくおせえ" to ("おせ" to "おす"),
            "お金マジくれえよ" to ("くれえ" to "くれる"),
            "あめーちょうだい" to ("あめー" to "あめ"),
            "そのあめえね" to ("あめ" to "あめ")
        )
        fun check() {
            for ((line, expected) in cases) {
                assertEquals(line, expected.second, Readings.words(line, Script.JAPANESE).firstOrNull { it.text == expected.first }?.lookup)
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun shiftedAdjectivesTakeTheirParticlesAsTheStandardAdjectiveDoes() {
        // と after an adjective is "if" before what follows, joined to it, and quoting before 思う, on its own.
        fun compare() {
            for (rest in listOf("とまずい", "と思った", "とすごい")) {
                val standard = Readings.words("やばい$rest", Script.JAPANESE)
                val shifted = Readings.words("やべえ$rest", Script.JAPANESE)
                assertEquals(rest, standard.map { it.text.replace("やばい", "やべえ") to it.lookup }, shifted.map { it.text to it.lookup })
            }
        }
        compare()
        TestUniDic.reading(::compare)
    }

    @Test
    fun dariiParticlesFollowTheSameBoundariesAsOtherAdjectives() {
        fun compare() {
            for (ending in listOf("よ", "ね", "し", "けど", "から", "って", "ってば", "っていうか", "っていうか、本当")) {
                val high = "高い$ending"
                val tired = "だりい$ending"
                val highReading = Readings.of(listOf(high), Script.JAPANESE).single().romanized
                val tiredReading = Readings.of(listOf(tired), Script.JAPANESE).single().romanized
                assertEquals(ending, highReading.replace("takai", "darii"), tiredReading)
                assertEquals(ending, Readings.words(high, Script.JAPANESE).map { it.text.replace("高い", "だりい") },
                    Readings.words(tired, Script.JAPANESE).map { it.text })
                assertEquals(ending, "だるい", Readings.words(tired, Script.JAPANESE).first().lookup)
            }
            val verb = Readings.words("飲んだりいって", Script.JAPANESE)
            assertEquals(listOf("飲んだり", "いって"), verb.map { it.text })
            assertEquals(listOf("飲む", "いう"), verb.map { it.lookup })
            assertEquals(listOf("遊んだり", "いって", "来た"), Readings.words("遊んだりいって来た", Script.JAPANESE).map { it.text })
        }
        compare()
        TestUniDic.reading(::compare)
    }

    @Test
    fun dariiParticlesKeepTheirPlaceBetweenReadings() {
        fun check() {
            for (line in listOf("今日はだりいよね本当", "今日はだりいしね本当", "今日はだりいって本当", "今日はだりいっていうか本当")) {
                val original = Readings.of(listOf(line), Script.JAPANESE)
                val corrected = Readings.corrected(original, listOf(ReadingFix(0, "本当", "ほんと", Reader.SUNG)))
                for (reading in listOf(original.single(), corrected.single())) {
                    assertEquals(line, reading.parts.joinToString("") { it.text })
                    assertEquals("きょうは" + line.substringAfter("今日は").substringBefore("本当") +
                        if (reading == corrected.single()) "ほんと" else "ほんとう", reading.reading)
                }
                assertEquals("ほんと", corrected.single().parts.first { it.text == "本当" }.reading)
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun copulasHaveTheirOwnRomajiAndPracticeWords() {
        val lines = listOf("無駄だから", "人間だから", "時代ですから")
        val romaji = listOf("muda da kara", "ningen da kara", "jidai desu kara")
        val words = listOf(listOf("無駄", "だ", "から"), listOf("人間", "だ", "から"), listOf("時代", "です", "から"))
        fun read() = Readings.of(lines, Script.JAPANESE).map { it.romanized } to lines.map { line ->
            Readings.words(line, Script.JAPANESE).map { it.text }
        }
        val expected = romaji to words
        assertEquals(listOf(expected, expected), listOf(read(), TestUniDic.reading(::read)))
    }

    @Test
    fun bothDictionariesTagTheCopulaButNotTheVoicedPastAsACopula() {
        val line = "読んだ。鳥だ。鳥です。鳥ダ。森じゃない。綺麗な鳥。鳥だった。"
        val ipadic = Tokenizer.Builder().build().tokenize(line)
        val unidic = TestUniDic.tokenizer.tokenize(line)
        val heads = listOf("だ", "です", "だっ")
        assertEquals(heads, ipadic.filter { Readings.startsCopula(it.partOfSpeechLevel1, it.conjugationType, it.surface) }.map { it.surface })
        assertEquals(listOf("だ", "です", "ダ", "だっ"),
            unidic.filter { Readings.startsCopula(it.partOfSpeechLevel1, it.conjugationType, it.surface) }.map { it.surface })
    }

    @Test
    fun theRestOfTheCopulaStaysInTheSameWord() {
        val cases = listOf(
            Triple("本だった", "hon datta", listOf("本", "だった")),
            Triple("本でした", "hon deshita", listOf("本", "でした")),
            Triple("本だろう", "hon darou", listOf("本", "だろう")),
            Triple("本でしょう", "hon deshou", listOf("本", "でしょう")),
            Triple("本ですか", "hon desu ka", listOf("本", "です", "か")),
            Triple("春だったら", "haru dattara", listOf("春", "だったら")),
            Triple("本だったり", "hon dattari", listOf("本", "だったり")),
            Triple("『夢』だった", "『yume』 datta", listOf("夢", "だった")),
            Triple("綺麗です", "kiree desu", listOf("綺麗", "です")),
            Triple("高いです", "takai desu", listOf("高い", "です")),
            Triple("高かったです", "takakatta desu", listOf("高かった", "です")),
            Triple("太郎様だ", "taroosama da", listOf("太郎様", "だ"))
        )
        assertJapaneseBoundaries(cases)
    }

    @Test
    fun ambiguousDeshiteKeepsTheExistingBoundary() = assertJapaneseBoundaries(listOf(
        Triple("ひとなでして", "hitonade shite", listOf("ひとなで", "して")),
        Triple("花でして", "hanadeshite", listOf("花でして")),
        Triple("これはわなでして", "kore wa wanadeshite", listOf("これ", "は", "わなでして")),
        Triple("きれいなでして", "kireenadeshite", listOf("きれいなでして")),
        Triple("静かなでして", "shizukanadeshite", listOf("静かなでして")),
        Triple("花でした", "hana deshita", listOf("花", "でした")),
        Triple("花でします", "hana deshimasu", listOf("花", "でします")),
        Triple("花でしたら", "hana deshitara", listOf("花", "でしたら")),
        Triple("花でしました", "hana deshimashita", listOf("花", "でしました")),
        Triple("学校でしたら", "gakkoo deshitara", listOf("学校", "でしたら")),
        Triple("仕事はあとでして", "shigoto wa atodeshite", listOf("仕事", "は", "あとでして")),
        Triple("作業は二人でして", "sagyoo wa futarideshite", listOf("作業", "は", "二人でして")),
        Triple("ここは学校でして", "koko wa gakkoodeshite", listOf("ここ", "は", "学校でして")),
        Triple("ここは学校でした", "koko wa gakkoo deshita", listOf("ここ", "は", "学校", "でした")),
    ))

    @Test
    fun hitonadeAndSuruFormsHaveTheirOwnWordsAndLookups() {
        val cases = listOf(
            Triple("ひとなでして", "hitonade shite", "して"),
            Triple("ひとなでした", "hitonade shita", "した"),
            Triple("ひとなでします", "hitonade shimasu", "します"),
            Triple("ひとなでしよう", "hitonade shiyou", "しよう"),
            Triple("ひとなでしない", "hitonade shinai", "しない"),
            Triple("ひとなでしたら", "hitonade shitara", "したら"),
            Triple("ひとなでしました", "hitonade shimashita", "しました"),
            Triple("ひとなでしましょう", "hitonade shimashou", "しましょう"),
            Triple("ひとなでしません", "hitonade shimasen", "しません"),
            Triple("ひとなでしてる", "hitonade shiteru", "してる"),
            Triple("ひとなでしちゃう", "hitonade shichau", "しちゃう")
        )
        fun read() = cases.map { (line, _, _) ->
            val words = Readings.words(line, Script.JAPANESE)
            Triple(Readings.of(listOf(line), Script.JAPANESE).single().romanized, words.map { it.text }, words.map { it.lookup })
        }
        val expected = cases.map { (_, romaji, verb) -> Triple(romaji, listOf("ひとなで", verb), listOf("ひとなで", "する")) }
        assertEquals(listOf(expected, expected), listOf(read(), TestUniDic.reading(::read)))
        fun withMo() = Readings.of(listOf("ひとなでしても"), Script.JAPANESE).single().romanized to
            Readings.words("ひとなでしても", Script.JAPANESE).map { it.text to it.lookup }
        val expectedMo = "hitonade shite mo" to listOf("ひとなで" to "ひとなで", "して" to "する", "も" to "も")
        assertEquals(listOf(expectedMo, expectedMo), listOf(withMo(), TestUniDic.reading(::withMo)))
    }

    @Test
    fun nadenadeAndSuruFormsHaveTheirOwnWordsAndLookups() {
        val cases = listOf(
            Triple("なでなでして", "nadenade shite", "して"),
            Triple("なでなでした", "nadenade shita", "した"),
            Triple("なでなでする", "nadenade suru", "する"),
            Triple("なでなでしない", "nadenade shinai", "しない"),
            Triple("なでなでしよう", "nadenade shiyou", "しよう"),
            Triple("なでなでされて", "nadenade sarete", "されて")
        )
        fun read() = cases.map { (line, _, _) ->
            val words = Readings.words(line, Script.JAPANESE)
            Triple(Readings.of(listOf(line), Script.JAPANESE).single().romanized, words.map { it.text }, words.map { it.lookup })
        }
        val expected = cases.map { (_, romaji, verb) -> Triple(romaji, listOf("なでなで", verb), listOf("なでなで", "する")) }
        assertEquals(listOf(expected, expected), listOf(read(), TestUniDic.reading(::read)))
    }

    @Test
    fun nadenadeBeforeParticlesIsOneNoun() {
        val cases = listOf(
            Triple("なでなでで", "nadenade de", listOf("なでなで" to "なでなで", "で" to "で")),
            Triple("なでなでは", "nadenade wa", listOf("なでなで" to "なでなで", "は" to "は")),
            Triple("なでなでと", "nadenade to", listOf("なでなで" to "なでなで", "と" to "と")),
            Triple("なでなでも", "nadenade mo", listOf("なでなで" to "なでなで", "も" to "も")),
            Triple("なでなでに", "nadenade ni", listOf("なでなで" to "なでなで", "に" to "に")),
            Triple("なでなでの", "nadenade no", listOf("なでなで" to "なでなで", "の" to "の")),
            Triple("なでなでへ", "nadenade e", listOf("なでなで" to "なでなで", "へ" to "へ")),
            Triple("なでなでや", "nadenadeya", listOf("なでなでや" to "なでなで")),
            Triple("なでなでって", "nadenade tte", listOf("なでなで" to "なでなで", "って" to "って")),
            Triple("なでなでを", "nadenade o", listOf("なでなで" to "なでなで", "を" to "を")),
            Triple("なでなでが", "nadenade ga", listOf("なでなで" to "なでなで", "が" to "が")),
            Triple("なでなでかって聞いた", "nadenade ka tte kiita", listOf("なでなで" to "なでなで", "か" to "か", "って" to "って", "聞いた" to "聞く")),
            Triple("なでなでとか", "nadenade toka", listOf("なでなで" to "なでなで", "とか" to "とか")),
            Triple("なでなでには", "nadenade ni wa", listOf("なでなで" to "なでなで", "に" to "に", "は" to "は")),
            Triple("なでなでねえといけない", "nade nadenee to ikenai", listOf("なで" to "なでる", "なでねえ" to "なでる", "と" to "と", "いけない" to "いける")),
            Triple("なでなでが好き", "nadenade ga suki", listOf("なでなで" to "なでなで", "が" to "が", "好き" to "好き"))
        )
        fun read() = cases.map { (line, _, _) ->
            Readings.of(listOf(line), Script.JAPANESE).single().romanized to Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
        }
        val expected = cases.map { (_, romaji, words) -> romaji to words }
        assertEquals(listOf(expected, expected), listOf(read(), TestUniDic.reading(::read)))
    }

    @Test
    fun nadenadeBeforeCopulasReadsLikeAnotherNoun() {
        fun read() = listOf("やけど", "やで", "や", "や犬", "やん", "やんか", "やろ", "だ", "だが", "だった", "です").map { ending ->
            fun reading(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().romanized to
                Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
            val (romanized, words) = reading("花" + ending)
            val expected = romanized.replaceFirst("hana", "nadenade") to words.map { (text, lookup) ->
                text.replaceFirst("花", "なでなで") to if (lookup.startsWith("花")) "なでなで" else lookup
            }
            expected to reading("なでなで" + ending)
        }
        for (cases in listOf(read(), TestUniDic.reading(::read))) {
            assertEquals(cases.map { it.first }, cases.map { it.second })
        }
    }

    @Test
    fun repeatedNadeAtEndKeepsItsText() {
        fun read() = Readings.of(listOf("なでなで"), Script.JAPANESE).single().reading to
            Readings.words("なでなで", Script.JAPANESE).joinToString("") { it.text }
        val expected = "なでなで" to "なでなで"
        assertEquals(listOf(expected, expected), listOf(read(), TestUniDic.reading(::read)))
    }

    @Test
    fun ordinaryParticlesKeepTheirReadings() = assertJapaneseBoundaries(listOf(
        Triple("彼は勝手", "kare wa katte", listOf("彼", "は", "勝手")),
        Triple("なでかって聞いた", "nade katte kiita", listOf("なで", "かって", "聞いた")),
        Triple("花では", "hana de wa", listOf("花", "で", "は")),
        Triple("静かでは", "shizukade wa", listOf("静かで", "は")),
        Triple("君と", "kimi to", listOf("君", "と")),
        Triple("撫でると", "naderuto", listOf("撫でると"))
    ))

    @Test
    fun katteAfterAnotherWordKeepsItsNounLookup() {
        fun read() = Readings.words("なでかって聞いた", Script.JAPANESE).map { it.text to it.lookup }
        val expected = listOf("なで" to "なでる", "かって" to "勝手", "聞いた" to "聞く")
        assertEquals(listOf(expected, expected), listOf(read(), TestUniDic.reading(::read)))
    }

    @Test
    fun bothDictionariesGiveTheTwoUsesOfDeshiteTheSameTags() {
        val ipadic = Tokenizer.Builder().build()
        val unidic = TestUniDic.tokenizer
        fun ending(type: String, form: String) = listOf(
            listOf("でし", "助動詞", "*", type, form),
            listOf("て", "助詞", "接続助詞", "*", "*")
        )
        for (line in listOf("仕事はあとでして", "作業は二人でして", "ここは学校でして")) {
            assertEquals(line, ending("特殊・デス", "連用形"), ipadic.tokenize(line).takeLast(2).map {
                listOf(it.surface, it.partOfSpeechLevel1, it.partOfSpeechLevel2, it.conjugationType, it.conjugationForm)
            })
            assertEquals(line, ending("助動詞-デス", "連用形-一般"), unidic.tokenize(line).takeLast(2).map {
                listOf(it.surface, it.partOfSpeechLevel1, it.partOfSpeechLevel2, it.conjugationType, it.conjugationForm)
            })
        }
    }

    @Test
    fun particleAndKatakanaQuestionBoundaries() = assertJapaneseBoundaries(listOf(
        Triple("何だよもう", "nan da yo moo", listOf("何", "だ", "よ", "もう")),
        Triple("何だよもうよ", "nan da yomou yo", listOf("何", "だ", "よもう", "よ")),
        Triple("よもうよ", "yomou yo", listOf("よもう", "よ")),
    ))

    @Test
    fun volitionalYomouKeepsItsWord() {
        fun words() = listOf("本を読もう", "友を呼ぼう").map { line -> Readings.words(line, Script.JAPANESE).map { it.text } }
        val expected = listOf(listOf("本", "を", "読もう"), listOf("友", "を", "呼ぼう"))
        assertEquals(expected, words())
        assertEquals(expected, TestUniDic.reading(::words))
    }

    @Test
    fun particleAndMouHaveTheirOwnLookups() {
        fun lookups() = Readings.words("何だよもう", Script.JAPANESE).takeLast(2).map { it.lookup }
        assertEquals(listOf("よ", "もう"), lookups())
        assertEquals(listOf("よ", "もう"), TestUniDic.reading(::lookups))
    }

    @Test
    fun katakanaNanDaAndRepeatedCalls() = assertJapaneseBoundaries(listOf(
        Triple("これはナンダ？", "kore wa nan da？", listOf("これ", "は", "ナン", "ダ")),
        Triple("これは何ダ？", "kore wa nan da？", listOf("これ", "は", "何", "ダ")),
        Triple("これはナンだ？", "kore wa nan da？", listOf("これ", "は", "ナン", "だ")),
        Triple("ナンダ、君か", "nanda、 kimi ka", listOf("ナンダ", "君", "か")),
        Triple("ナンダナンダ", "nanda nanda", listOf("ナンダ", "ナンダ")),
        Triple("これは本ナンダ", "kore wa hon nanda", listOf("これ", "は", "本", "ナンダ")),
        Triple("ナンダ", "nanda", listOf("ナンダ")),
        Triple("ナンダの曲", "nanda no kyoku", listOf("ナンダ", "の", "曲")),
        Triple("ナンダが歌う", "nanda ga utau", listOf("ナンダ", "が", "歌う")),
        Triple("ナンダカンダ", "nandakanda", listOf("ナンダカンダ")),
        Triple("なんだ～なんだ", "nanda～ nanda", listOf("なんだ", "なんだ")),
        Triple("なんだ・なんだ", "nanda nanda", listOf("なんだ", "なんだ")),
        Triple("なんだ・なんだよ", "nan da nan da yo", listOf("なん", "だ", "なん", "だ", "よ")),
    ))

    @Test
    fun repeatedKatakanaCallsKeepTheirPracticeLookups() {
        val lines = listOf("ナンダナンダよ", "ナンダナンダ", "ナンダ・ナンダね", "ナンダナンダって")
        fun lookups() = lines.map { line -> Readings.words(line, Script.JAPANESE).map { it.lookup } }
        val expected = listOf(
            listOf("ナン", "ダ", "ナン", "ダ", "よ"), listOf("ナンダ", "ナンダ"),
            listOf("ナン", "ダ", "ナン", "ダ", "ね"), listOf("ナンダナンダ", "って"),
        )
        assertEquals(expected, lookups())
        assertEquals(expected, TestUniDic.reading(::lookups))
    }

    @Test
    fun katakanaRepeatedCallsWithParticlesAndMiddleDots() = assertJapaneseBoundaries(listOf(
        Triple("なんだなんだよ", "nan da nan da yo", listOf("なん", "だ", "なん", "だ", "よ")),
        Triple("ナンダ・", "nanda", listOf("ナンダ")),
        Triple("名前 ナンダだ", "namae nanda da", listOf("名前", "ナンダ", "だ")),
        Triple("ナンダ・ナンダ・", "nanda nanda", listOf("ナンダ・ナンダ")),
        Triple("ナンダナンダよ", "nan da nan da yo", listOf("ナン", "ダ", "ナン", "ダ", "よ")),
        Triple("ナンダナンダね", "nan da nan da ne", listOf("ナン", "ダ", "ナン", "ダ", "ね")),
        Triple("ナンダナンダか", "nan da nan da ka", listOf("ナン", "ダ", "ナン", "ダ", "か")),
        Triple("ナンダ・ナンダ", "nanda nanda", listOf("ナンダ", "ナンダ")),
        Triple("ナンダ・ナンダよ", "nan da nan da yo", listOf("ナン", "ダ", "ナン", "ダ", "よ")),
        Triple("ナンダ・ナンダの歌", "nanda nanda no uta", listOf("ナンダ・ナンダ", "の", "歌")),
        Triple("ナンダナンダの歌", "nandananda no uta", listOf("ナンダナンダ", "の", "歌")),
    ))

    @Test
    fun katakanaCallReadingsPreserveEveryWrittenMark() {
        val lines = listOf("ナンダ", "ナンダ・", "ナンダ・ナンダ", "ナンダ・ナンダよ")
        fun read() = Readings.of(lines, Script.JAPANESE).map { line -> line.parts.joinToString("") { it.text } }
        assertEquals(lines, read())
        assertEquals(lines, TestUniDic.reading(::read))
    }

    @Test
    fun repeatedCallsDoNotSplitExplanationsOrNames() = assertJapaneseBoundaries(listOf(
        Triple("好き～なんだ", "suki～ nanda", listOf("好き", "なんだ")),
        Triple("夢・なんだ", "yume nanda", listOf("夢", "なんだ")),
        Triple("本当～なんだ", "hontoo～ nanda", listOf("本当", "なんだ")),
        Triple("ナンダナンダの歌", "nandananda no uta", listOf("ナンダナンダ", "の", "歌")),
        Triple("ナンダナンダが好き", "nandananda ga suki", listOf("ナンダナンダ", "が", "好き")),
        Triple("ナンダナンダ！", "nanda nanda！", listOf("ナンダ", "ナンダ")),
        Triple("ナンダナンダ、", "nanda nanda、", listOf("ナンダ", "ナンダ")),
        Triple("なんだ・なんだ", "nanda nanda", listOf("なんだ", "なんだ")),
        Triple("ナンダ～ナンダ", "nanda～ nanda", listOf("ナンダ", "ナンダ")),
    ))

    @Test
    fun interrogativeNanDaSeparatesAfterATopic() = assertJapaneseBoundaries(listOf(
        Triple("これは何だ", "kore wa nan da", listOf("これ", "は", "何", "だ")),
        Triple("それは何だ?", "sore wa nan da?", listOf("それ", "は", "何", "だ")),
        Triple("君は何だ", "kimi wa nan da", listOf("君", "は", "何", "だ")),
        Triple("仕事が何だ", "shigoto ga nan da", listOf("仕事", "が", "何", "だ")),
        Triple("これも何だ", "kore mo nan da", listOf("これ", "も", "何", "だ")),
        Triple("それ何だ", "sore nan da", listOf("それ", "何", "だ")),
        Triple("何だ？", "nan da？", listOf("何", "だ")),
    ))

    @Test
    fun nanDaInterjectionsAndOtherExpressionsKeepTheirWords() = assertJapaneseBoundaries(listOf(
        Triple("何だ、お前か", "nanda、 omae ka", listOf("何だ", "お前", "か")),
        Triple("それから何だ、お前か", "sorekara nanda、 omae ka", listOf("それから", "何だ", "お前", "か")),
        Triple("何だ君か", "nan da kimi ka", listOf("何", "だ", "君", "か")),
        Triple("なんだ君か", "nan da kimi ka", listOf("なん", "だ", "君", "か")),
        Triple("なんだ、君か", "nanda、 kimi ka", listOf("なんだ", "君", "か")),
        Triple("「なんだ、君か」", "「nanda、 kimi ka」", listOf("なんだ", "君", "か")),
        Triple("これはなんだ、君か", "kore wa nan da、 kimi ka", listOf("これ", "は", "なん", "だ", "君", "か")),
        Triple("ああ、なんだ、君か", "aa、 nanda、 kimi ka", listOf("ああ", "なんだ", "君", "か")),
        Triple("なんだ, 君か", "nanda, kimi ka", listOf("なんだ", "君", "か")),
        Triple("なんだ", "nanda", listOf("なんだ")),
        Triple("何だ", "nanda", listOf("何だ")),
        Triple("何だか眠い", "nandaka nemui", listOf("何だか", "眠い")),
        Triple("何だかんだ", "nandakanda", listOf("何だかんだ")),
        Triple("何だって？", "nan datte？", listOf("何", "だって")),
        Triple("なんだかなあ", "nandaka naa", listOf("なんだか", "なあ")),
    ))

    @Test
    fun nanDaReviewCasesRespectBoundariesAndTopics() = assertJapaneseBoundaries(listOf(
        Triple("何だ お前か", "nanda omae ka", listOf("何だ", "お前", "か")),
        Triple("何だ，君か", "nanda， kimi ka", listOf("何だ", "君", "か")),
        Triple("なんだ，君か", "nanda， kimi ka", listOf("なんだ", "君", "か")),
        Triple("「何だ」", "「nanda」", listOf("何だ")),
        Triple("何だ！", "nanda！", listOf("何だ")),
        Triple("何だ何だ!?", "nanda nanda!?", listOf("何だ", "何だ")),
        Triple("何だ何だ？", "nanda nanda？", listOf("何だ", "何だ")),
        Triple("なんだなんだ", "nanda nanda", listOf("なんだ", "なんだ")),
        Triple("なんだなんだなんだ!?", "nanda nanda nanda!?", listOf("なんだ", "なんだ", "なんだ")),
        Triple("なんだ何だ", "nanda nanda", listOf("なんだ", "何だ")),
        Triple("なんだ何だ？", "nanda nanda？", listOf("なんだ", "何だ")),
        Triple("何だなんだ", "nanda nanda", listOf("何だ", "なんだ")),
        Triple("なんだ、なんだ", "nanda、 nanda", listOf("なんだ", "なんだ")),
        Triple("これは一体何だ", "kore wa ittai nan da", listOf("これ", "は", "一体", "何", "だ")),
        Triple("これはいったい何だ", "kore wa ittai nan da", listOf("これ", "は", "いったい", "何", "だ")),
        Triple("これは本当に何だ", "kore wa hontooni nan da", listOf("これ", "は", "本当に", "何", "だ")),
        Triple("これはいったいなんだ", "kore wa ittai nan da", listOf("これ", "は", "いったい", "なん", "だ")),
        Triple("これは本当になんだ？", "kore wa hontooni nan da？", listOf("これ", "は", "本当に", "なん", "だ")),
        Triple("これもなんだ？", "kore mo nan da？", listOf("これ", "も", "なん", "だ")),
    ))

    @Test
    fun repeatedNanDaRespectsTopicsAndSpaces() = assertJapaneseBoundaries(listOf(
        Triple("これなんだなんだ", "kore nanda nanda", listOf("これ", "なんだ", "なんだ")),
        Triple("これなんだ何だ", "kore nanda nanda", listOf("これ", "なんだ", "何だ")),
        Triple("これはなんだなんだ", "kore wa nan da nanda", listOf("これ", "は", "なん", "だ", "なんだ")),
        Triple("これは何だ何だ", "kore wa nan da nanda", listOf("これ", "は", "何", "だ", "何だ")),
        Triple("これはなんだ何だ", "kore wa nan da nanda", listOf("これ", "は", "なん", "だ", "何だ")),
        Triple("これは何だなんだ", "kore wa nan da nanda", listOf("これ", "は", "何", "だ", "なんだ")),
        Triple("なんだ なんだ", "nanda nanda", listOf("なんだ", "なんだ")),
        Triple("なんだ　なんだ", "nanda nanda", listOf("なんだ", "なんだ")),
        Triple("何だ なんだ", "nanda nanda", listOf("何だ", "なんだ")),
        Triple("なんだ 何だ", "nanda nanda", listOf("なんだ", "何だ")),
        Triple("なんだ、なんだ", "nanda、 nanda", listOf("なんだ", "なんだ")),
        Triple("これは なんだ", "kore wa nan da", listOf("これ", "は", "なん", "だ")),
    ))

    @Test
    fun repeatedNanDaStopsAtSentenceBreaksAndKeepsAsciiCommas() = assertJapaneseBoundaries(listOf(
        Triple("何だ\nなんだよ", "nanda nan da yo", listOf("何だ", "なん", "だ", "よ")),
        Triple("何だ\r\nなんだよ", "nanda nan da yo", listOf("何だ", "なん", "だ", "よ")),
        Triple("なんだ,なんだ", "nanda, nanda", listOf("なんだ", "なんだ")),
        Triple("なんだ,なんだよ", "nanda, nan da yo", listOf("なんだ", "なん", "だ", "よ")),
        Triple("何だ!なんだよ", "nanda! nan da yo", listOf("何だ", "なん", "だ", "よ")),
        Triple("なんだ?なんだよ", "nan da? nan da yo", listOf("なん", "だ", "なん", "だ", "よ")),
        Triple("何だ。なんだよ", "nanda。 nan da yo", listOf("何だ", "なん", "だ", "よ")),
        Triple("何だ！なんだよ", "nanda！ nan da yo", listOf("何だ", "なん", "だ", "よ")),
        Triple("何だ？なんだよ", "nan da？ nan da yo", listOf("何", "だ", "なん", "だ", "よ")),
    ))

    @Test
    fun repeatedNanDaSeparatorMatrix() {
        val spellings = listOf("なんだ", "何だ")
        val joins = listOf("", " ", "　", "\t", ",", "，", "、", ", ", "， ", "、 ")
        val endings = listOf("\n", "\r\n", "。", "！", "？")
        val cases = buildList {
            for (count in 2..3) for (mask in 0 until (1 shl count)) for (join in joins) for (end in endings) for (topic in listOf(false, true)) {
                val words = (0 until count).map { spellings[(mask shr it) and 1] }
                val line = (if (topic) "これは" else "") + words.joinToString(join) + end + "なんだよ"
                val separator = if (join.any { it in ",，、" }) "${join.first()} " else " "
                val readings = words.mapIndexed { at, _ -> if (topic && at == 0) "nan da" else "nanda" }
                val romaji = (if (topic) "kore wa " else "") + readings.joinToString(separator) +
                    (if (end.startsWith('\r') || end.startsWith('\n')) " " else "$end ") + "nan da yo"
                val sheet = (if (topic) listOf("これ", "は", if (words.first() == "何だ") "何" else "なん", "だ") else listOf(words.first())) +
                    words.drop(1) + listOf("なん", "だ", "よ")
                add(Triple(line, romaji, sheet))
            }
        }
        fun read() = Readings.of(cases.map { it.first }, Script.JAPANESE).mapIndexed { at, reading ->
            Triple(cases[at].first, reading.romanized, Readings.words(cases[at].first, Script.JAPANESE).map { it.text })
        }
        val answers = listOf(read(), TestUniDic.reading(::read))
        answers.forEachIndexed { mode, readings -> cases.zip(readings).forEach { (expected, actual) ->
            assertEquals("dictionary $mode: ${expected.first}", expected, actual)
        } }
    }

    @Test
    fun repeatedNanDaAfterAdverbs() {
        val spellings = listOf("なんだ", "何だ")
        val adverbs = listOf("一体" to "ittai", "いったい" to "ittai", "本当に" to "hontooni")
        val cases = buildList {
            for (count in 2..3) for (mask in 0 until (1 shl count)) for ((adverb, reading) in adverbs) {
                for (topic in listOf(false, true)) {
                    val words = (0 until count).map { spellings[(mask shr it) and 1] }
                    val line = (if (topic) "これは" else "") + adverb + words.joinToString("")
                    val romaji = (if (topic) "kore wa " else "") + reading + " " +
                        words.mapIndexed { at, _ -> if (topic && at == 0) "nan da" else "nanda" }.joinToString(" ")
                    val first = if (topic) listOf(if (words.first() == "何だ") "何" else "なん", "だ") else listOf(words.first())
                    val sheet = (if (topic) listOf("これ", "は") else emptyList()) + listOf(adverb) + first + words.drop(1)
                    add(Triple(line, romaji, sheet))
                }
            }
        }
        assertJapaneseBoundaries(cases)
    }

    @Test
    fun nanDaAcrossAdverbsAndCommas() {
        val spellings = listOf("なんだ", "何だ")
        val adverbs = listOf("一体" to "ittai", "いったい" to "ittai", "一体全体" to "ittaizentai")
        val cases = buildList {
            for ((adverb, reading) in adverbs) for (comma in listOf("", "、", ",")) {
                for (count in 1..2) for (mask in 0 until (1 shl count)) for (topic in listOf(false, true)) {
                    if (!topic && count == 1) continue
                    val words = (0 until count).map { spellings[(mask shr it) and 1] }
                    val line = (if (topic) "これは" else "") + adverb + comma + words.joinToString("")
                    val first = if (topic) "nan da" else "nanda"
                    val romaji = (if (topic) "kore wa " else "") + reading + comma + " " + first +
                        if (count == 2) " nanda" else ""
                    val firstWords = if (topic) listOf(if (words.first() == "何だ") "何" else "なん", "だ") else listOf(words.first())
                    val sheet = (if (topic) listOf("これ", "は") else emptyList()) + listOf(adverb) + firstWords + words.drop(1)
                    add(Triple(line, romaji, sheet))
                }
            }
        }
        assertJapaneseBoundaries(cases)
    }

    @Test
    fun nanDaAdverbClauseBoundaries() = assertJapaneseBoundaries(listOf(
        Triple("君はもうなんだ", "kimi wa moo nan da", listOf("君", "は", "もう", "なん", "だ")),
        Triple("それはなんだ、なんだ", "sore wa nan da、 nanda", listOf("それ", "は", "なん", "だ", "なんだ")),
        Triple("彼はなんだ、なんだと騒ぐ", "kare wa nan da、 nanda to sawagu", listOf("彼", "は", "なん", "だ", "なんだ", "と", "騒ぐ")),
        Triple("これは一体。なんだなんだ", "kore wa ittai。 nanda nanda", listOf("これ", "は", "一体", "なんだ", "なんだ")),
        Triple("これは一体！なんだなんだ", "kore wa ittai！ nanda nanda", listOf("これ", "は", "一体", "なんだ", "なんだ")),
        Triple("これは一体？なんだなんだ", "kore wa ittai？ nanda nanda", listOf("これ", "は", "一体", "なんだ", "なんだ")),
        Triple("これは一体\nなんだなんだ", "kore wa ittai nanda nanda", listOf("これ", "は", "一体", "なんだ", "なんだ")),
        Triple("これは猫、なんだなんだ", "kore wa neko、 nanda nanda", listOf("これ", "は", "猫", "なんだ", "なんだ")),
    ))

    @Test
    fun predicateNounsBeforeNanDaStayWhole() = assertJapaneseBoundaries(listOf(
        Triple("僕は今日なんだ", "boku wa kyoo nanda", listOf("僕", "は", "今日", "なんだ")),
        Triple("君は全部なんだ", "kimi wa zenbu nanda", listOf("君", "は", "全部", "なんだ")),
        Triple("僕は明日なんだ", "boku wa ashita nanda", listOf("僕", "は", "明日", "なんだ")),
        Triple("それは前なんだ", "sore wa mae nanda", listOf("それ", "は", "前", "なんだ")),
        Triple("これは今なんだ", "kore wa ima nanda", listOf("これ", "は", "今", "なんだ")),
        Triple("これは結局なんだ", "kore wa kekkyoku nanda", listOf("これ", "は", "結局", "なんだ")),
        Triple("これは結局なんだなんだ", "kore wa kekkyoku nanda nanda", listOf("これ", "は", "結局", "なんだ", "なんだ")),
        Triple("これは今なんだなんだ", "kore wa ima nanda nanda", listOf("これ", "は", "今", "なんだ", "なんだ")),
        Triple("これは本当なんだ", "kore wa hontoo nanda", listOf("これ", "は", "本当", "なんだ")),
        Triple("本なんだ", "hon nanda", listOf("本", "なんだ")),
        Triple("これはもうなんだ", "kore wa moo nan da", listOf("これ", "は", "もう", "なん", "だ")),
    ))

    @Test
    fun explanatoryNandaStaysWholeAndInterrogativeNanSeparates() = assertJapaneseBoundaries(listOf(
        Triple("今日はここまでなんだ", "kyoo wa koko made nanda", listOf("今日", "は", "ここ", "まで", "なんだ")),
        Triple("つらいからなんだよ", "tsurai kara nanda yo", listOf("つらい", "から", "なんだ", "よ")),
        Triple("なんだろう、この音は", "nan darou、 kono oto wa", listOf("なん", "だろう", "この", "音", "は")),
        Triple("何だろう、この音は", "nan darou、 kono oto wa", listOf("何", "だろう", "この", "音", "は")),
        Triple("「なんだろう」", "「nan darou」", listOf("なん", "だろう")),
        Triple("これはなんだ", "kore wa nan da", listOf("これ", "は", "なん", "だ")),
        Triple("これは何だろう", "kore wa nan darou", listOf("これ", "は", "何", "だろう")),
        Triple("仕事がなんだ", "shigoto ga nan da", listOf("仕事", "が", "なん", "だ")),
        Triple("つらいがなんだよ", "tsuraiga nanda yo", listOf("つらいが", "なんだ", "よ")),
    ))

    @Test
    fun onlyTheInterrogativeNanWithACopulaGetsANewBoundary() = assertJapaneseBoundaries(listOf(
        Triple("なんだよ", "nan da yo", listOf("なん", "だ", "よ")),
        Triple("なんだよ、この音は", "nan da yo、 kono oto wa", listOf("なん", "だ", "よ", "この", "音", "は")),
        Triple("なんだか眠い", "nandaka nemui", listOf("なんだか", "眠い")),
        Triple("なんだって？", "nan datte？", listOf("なん", "だって")),
        Triple("なんで帰る", "nande kaeru", listOf("なんで", "帰る")),
        Triple("そうなんだね", "soona nda ne", listOf("そうな", "んだ", "ね")),
        Triple("猫が好きなんだ", "neko ga suki nanda", listOf("猫", "が", "好き", "なんだ")),
        Triple("この音は何なんだ", "kono oto wa nan nanda", listOf("この", "音", "は", "何", "なんだ")),
    ))

    @Test
    fun interrogativeNanBeforeExplanation() = assertJapaneseBoundaries(listOf(
        Triple("何なんだ", "nan nanda", listOf("何", "なんだ")),
        Triple("なんなんだ", "nan nanda", listOf("なん", "なんだ")),
        Triple("これは何なんだ", "kore wa nan nanda", listOf("これ", "は", "何", "なんだ")),
        Triple("これはなんなんだ", "kore wa nan nanda", listOf("これ", "は", "なん", "なんだ")),
        Triple("お前は一体何なんだ", "omae wa ittai nan nanda", listOf("お前", "は", "一体", "何", "なんだ")),
        Triple("何なんだ何なんだ", "nan nanda nan nanda", listOf("何", "なんだ", "何", "なんだ")),
        Triple("何なんだよ", "nan nanda yo", listOf("何", "なんだ", "よ")),
        Triple("なんなんだよ", "nan nanda yo", listOf("なん", "なんだ", "よ")),
        Triple("何なんだろう", "nan nandarou", listOf("何", "なんだろう")),
        Triple("なんなんだろう", "nan nandarou", listOf("なん", "なんだろう")),
        Triple("なんなんだなんなんだ", "nan nanda nan nanda", listOf("なん", "なんだ", "なん", "なんだ")),
        Triple("ナンナンダの歌", "nannanda no uta", listOf("ナンナンダ", "の", "歌")),
        Triple("ナンナンダ", "nannanda", listOf("ナンナンダ")),
        Triple("ナンナンダロウ", "nannandarou", listOf("ナンナンダロウ")),
        Triple("ナンナンダよ", "nannanda yo", listOf("ナンナンダ", "よ")),
        Triple("曲名はナンナンダです", "kyokumee wa nannanda desu", listOf("曲名", "は", "ナンナンダ", "です")),
        Triple("「ナンナンダ」を聴いた", "「nannanda」 o kiita", listOf("ナンナンダ", "を", "聴いた")),
        Triple("何なんだっけ", "nan nandakke", listOf("何", "なんだっ", "け")),
        Triple("何なんだった", "nan nandatta", listOf("何", "なんだった")),
        Triple("何なんで", "nan nan de", listOf("何", "なん", "で")),
        Triple("何なんじゃ", "nan nanja", listOf("何", "なんじゃ")),
        Triple("何なんじゃろう", "nan nanjarou", listOf("何", "なんじゃろう")),
        Triple("何なんじゃい", "nan nanja i", listOf("何", "なんじゃ", "い")),
        Triple("何なんじゃなくて", "nan nanja nakute", listOf("何", "なんじゃ", "なくて")),
        Triple("なんなんじゃ", "nan nanja", listOf("なん", "なんじゃ")),
        Triple("何なんじゃない", "nan nanja nai", listOf("何", "なんじゃ", "ない")),
        Triple("なんなんじゃない", "nan nanja nai", listOf("なん", "なんじゃ", "ない")),
        Triple("なんなんだっけ", "nan nandakke", listOf("なん", "なんだっ", "け")),
        Triple("なんなんだった", "nan nandatta", listOf("なん", "なんだった")),
        Triple("静かなんじゃ", "shizukana nja", listOf("静かな", "んじゃ")),
        Triple("好きなんじゃない", "sukina n ja nai", listOf("好きな", "ん", "じゃ", "ない")),
        Triple("なんじゃこりゃ", "nan ja korya", listOf("なん", "じゃ", "こりゃ")),
        Triple("何なの", "nanna no", listOf("何な", "の")),
        Triple("何なら", "nan nara", listOf("何", "なら")),
        Triple("静かなんだ", "shizuka nanda", listOf("静か", "なんだ")),
        Triple("好きなんだ", "suki nanda", listOf("好き", "なんだ")),
    ))

    @Test
    fun interrogativeExplanationLooksUpTheExplanatoryForm() {
        fun lookups() = listOf("何なんだ", "何なんだろう", "何なんだった", "何なんじゃ", "なんなんじゃ", "何なんじゃない", "なんなんじゃない", "何なんですか").map { line ->
            Readings.words(line, Script.JAPANESE)[1].lookup
        }
        val expected = List(8) { "なんだ" }
        assertEquals(expected, lookups())
        assertEquals(expected, TestUniDic.reading(::lookups))
        fun dakke() = Readings.words("何なんだっけ", Script.JAPANESE).map { it.lookup }
        assertEquals(listOf("何", "なんだ", "け"), dakke())
        assertEquals(listOf("何", "なんだ", "け"), TestUniDic.reading(::dakke))
        fun name() = Readings.words("ナンナンダよ", Script.JAPANESE).map { it.lookup }
        assertEquals(listOf("ナンナンダ", "よ"), name())
        assertEquals(listOf("ナンナンダ", "よ"), TestUniDic.reading(::name))
    }

    @Test
    fun nanjaDoesNotRewriteOtherPhrases() {
        fun words() = listOf("何なのじゃ", "花なんじゃない").map { line ->
            Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
        }
        val expected = listOf(
            listOf("何な" to "何", "の" to "の", "じゃ" to "じゃ"),
            listOf("花な" to "花", "ん" to "ん", "じゃ" to "じゃ", "ない" to "ない"),
        )
        assertEquals(expected, words())
        assertEquals(expected, TestUniDic.reading(::words))
    }

    @Test
    fun interrogativeNanjaEndingsKeepTheirOwnLookups() {
        fun lookups() = listOf("何なんじゃろう", "何なんじゃい", "何なんじゃなくて", "何なんじゃない").map { line ->
            Readings.words(line, Script.JAPANESE).map { it.lookup }
        }
        val expected = listOf(listOf("何", "なんだ"), listOf("何", "なんだ", "い"),
            listOf("何", "なんだ", "ない"), listOf("何", "なんだ", "ない"))
        assertEquals(expected, lookups())
        assertEquals(expected, TestUniDic.reading(::lookups))
    }

    @Test
    fun interrogativeNanjaIFollowedByFinalParticlesIsAParticle() {
        fun lookups() = listOf("何なんじゃいな", "何なんじゃいよ", "何なんじゃいね", "何なんじゃいさ", "何なんじゃいの").map { line ->
            Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
        }
        val expected = listOf(
            listOf("何" to "何", "なんじゃ" to "なんだ", "い" to "い", "な" to "な"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "い" to "い", "よ" to "よ"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "い" to "い", "ね" to "ね"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "い" to "い", "さ" to "さ"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "い" to "い", "の" to "の"),
        )
        assertEquals(expected, lookups())
        assertEquals(expected, TestUniDic.reading(::lookups))
    }

    @Test
    fun nanjaIParticleStopsAtThePhraseEnd() {
        fun read() = listOf("何なんじゃいなよ", "何なんじゃいよね！", "なんなんじゃいの？", "何なんじゃいな猫").map { line ->
            Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
        }
        val expected = listOf(
            listOf("何" to "何", "なんじゃ" to "なんだ", "い" to "い", "な" to "な", "よ" to "よ"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "い" to "い", "よ" to "よ", "ね" to "ね"),
            listOf("なん" to "なん", "なんじゃ" to "なんだ", "い" to "い", "の" to "の"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "いな" to "いる", "猫" to "猫"),
        )
        assertEquals(expected, read())
        assertEquals(expected, TestUniDic.reading(::read))
    }

    @Test
    fun interrogativeCopulaKeepsTheRestOfTheLine() {
        val tail = "よこの気持ちは君の名前を呼びながら帰る"
        fun tailWords(line: String) = Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }.let { words ->
            words.dropWhile { it.first != "よ" }
        }
        fun check() {
            val expected = tailWords("本だ" + tail)
            assertTrue(expected.isNotEmpty())
            assertEquals(expected, tailWords("何なんだ" + tail))
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun interrogativeCandidatesKeepNonCopulasAndVerbs() {
        fun read() = listOf("何なんの", "何なんだれ", "何なんでんしゃ", "何なんじゃいた", "何なんじゃい！").map { line ->
            Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
        }
        val expected = listOf(
            listOf("何な" to "何", "ん" to "ん", "の" to "の"),
            listOf("何" to "何", "なん" to "なん", "だれ" to "だれ"),
            listOf("何" to "何", "なん" to "なん", "でんしゃ" to "電車"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "いた" to "いる"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "い" to "い"),
        )
        assertEquals(expected, read())
        assertEquals(expected, TestUniDic.reading(::read))
    }

    @Test
    fun iAfterOtherWordsKeepsItsVerbLookup() {
        fun read() = listOf("猫がここにい", "花じゃい", "何なんじゃい猫", "何なんじゃいと叫ぶ").map { line ->
            Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
        }
        val expected = listOf(
            listOf("猫" to "猫", "が" to "が", "ここ" to "ここ", "に" to "に", "い" to "いる"),
            listOf("花" to "花", "じゃ" to "じゃ", "い" to "いる"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "い" to "いる", "猫" to "猫"),
            listOf("何" to "何", "なんじゃ" to "なんだ", "いと" to "いと", "叫ぶ" to "叫ぶ"),
        )
        assertEquals(expected, read())
        assertEquals(expected, TestUniDic.reading(::read))
    }

    @Test
    fun correctedInterrogativeNanjaKeepsTheWordBoundaries() {
        fun corrected(): LineReading {
            val read = Readings.of(listOf("これは何なんじゃろう本当"), Script.JAPANESE)
            return Readings.corrected(read, listOf(ReadingFix(0, "本当", "ほんと", Reader.USER))).single()
        }
        fun check() {
            val reading = corrected()
            assertEquals("kore wa nan nanjarou honto", reading.romanized)
            assertEquals("なん", reading.parts.first { it.text == "何" }.reading)
            assertEquals("ほんと", reading.parts.first { it.text == "本当" }.reading)
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun katakanaCopulasAndConnectivesGetTheSameBoundaries() = assertJapaneseBoundaries(listOf(
        Triple("無駄ダカラ", "muda da kara", listOf("無駄", "ダ", "カラ")),
        Triple("無駄だから", "muda da kara", listOf("無駄", "だ", "から")),
        Triple("無駄ナラバ", "muda naraba", listOf("無駄", "ナラバ")),
        Triple("無駄ならば", "muda naraba", listOf("無駄", "ならば")),
    ))

    @Test
    fun unattachedKatakanaKaraAndOtherKatakanaParticlesKeepTheirBoundaries() = assertJapaneseBoundaries(listOf(
        Triple("カラダが熱い", "karada ga atsui", listOf("カラダ", "が", "熱い")),
        Triple("僕ノカラダガ熱イ", "boku no karada ga atsui", listOf("僕", "ノ", "カラダ", "ガ", "熱イ")),
        Triple("車デ帰る", "kuruma de kaeru", listOf("車", "デ", "帰る")),
    ))

    @Test
    fun nonCopulaEndingsAndWordsKeepTheirBoundaries() = assertJapaneseBoundaries(listOf(
        Triple("読んで", "yonde", listOf("読んで")),
        Triple("死んで", "shinde", listOf("死んで")),
        Triple("車で帰る", "kuruma de kaeru", listOf("車", "で", "帰る")),
        Triple("だから", "dakara", listOf("だから")),
        Triple("でも", "demo", listOf("でも")),
        Triple("だって", "datte", listOf("だって")),
        Triple("だが", "daga", listOf("だが")),
        Triple("だるい", "darui", listOf("だるい")),
        Triple("ダンス", "dansu", listOf("ダンス")),
    ))

    private fun assertJapaneseBoundaries(cases: List<Triple<String, String, List<String>>>) {
        val lines = cases.map { it.first }
        fun read() = Readings.of(lines, Script.JAPANESE).mapIndexed { index, reading ->
            val line = lines[index]
            Triple(line, reading.romanized, Readings.words(line, Script.JAPANESE).map { it.text })
        }
        assertEquals(listOf(cases, cases), listOf(read(), TestUniDic.reading(::read)))
    }

    @Test
    fun theVoicedPastAndFixedAuxiliaryPhrasesKeepTheirRomaji() {
        val cases = mapOf(
            "読んだ" to "yonda", "死んだ" to "shinda", "泳いだ" to "oyoida", "読んだら" to "yondara", "読んだり" to "yondari",
            "読んだそうだ" to "yonda sooda", "読むそうだ" to "yomu sooda", "泳ぐようだ" to "oyogu yooda", "夢のようだ" to "yume no yooda",
            "そうだ" to "sooda", "そうです" to "soodesu", "読むのだ" to "yomu noda", "読むんだ" to "yomu nda", "のだ" to "noda", "んだ" to "nda",
            "本なんだ" to "hon nanda", "夢なのだ" to "yumena noda", "本じゃない" to "hon ja nai", "本ではない" to "hon de wa nai",
            "本である" to "hondearu", "綺麗な" to "kireena", "人ですら" to "hitode sura",
            "夢の様だ" to "yume no yooda", "夜景みたいだ" to "yakee mitaida", "会いたくなんだ" to "aitaku nanda", "痛くなんだ" to "itaku nanda",
            "ひとなでして" to "hitonade shite"
        )
        fun readings() = Readings.of(cases.keys.toList(), Script.JAPANESE).map { it.romanized }
        val expected = cases.values.toList()
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading(::readings)))
    }

    @Test
    fun anApostropheBeforeKaraOpensOnlyWithoutAWord() {
        val cases = listOf(
            Triple("'からだ", "' karada", listOf("からだ")),
            Triple("君'からだ", "kimi' kara da", listOf("君", "から", "だ")),
            Triple("Don'tからだ", "Don't kara da", listOf("Don't", "から", "だ")),
            Triple("1'からだ", "1' kara da", listOf("から", "だ")),
            Triple("、'からだ", "、' karada", listOf("からだ"))
        )
        for ((line, romaji, words) in cases) {
            fun read() = Readings.of(listOf(line), Script.JAPANESE).single().romanized to Readings.words(line, Script.JAPANESE).map { it.text }
            assertEquals(line, listOf(romaji to words, romaji to words), listOf(read(), TestUniDic.reading { read() }))
        }
    }

    @Test
    fun additionalOpeningMarksStartAPhrase() {
        for (mark in listOf("［", "[", "‘", "〔", "｛", "{", "〖", "〘", "〚", "｢", "«", "‹", "⟨", "〝")) {
            val line = "${mark}からだ"
            val expected = "${mark}karada" to listOf("からだ")
            fun read() = Readings.of(listOf(line), Script.JAPANESE).single().romanized to Readings.words(line, Script.JAPANESE).map { it.text }
            assertEquals(line, listOf(expected, expected), listOf(read(), TestUniDic.reading { read() }))
        }
    }

    @Test
    fun aStraightQuoteAfterAWordCanOpenAPhrase() {
        val cases = listOf(
            Triple("君\"からだ\"", "kimi\" karada\"", listOf("君", "からだ")),
            Triple("\"LOVE\"の\"からだ\"", "\" LOVE\" no\" karada\"", listOf("LOVE", "の", "からだ")),
            Triple("君\"からだ\"からだ", "kimi\" karada\" kara da", listOf("君", "からだ", "から", "だ"))
        )
        for ((line, romaji, words) in cases) {
            fun read() = Readings.of(listOf(line), Script.JAPANESE).single().romanized to Readings.words(line, Script.JAPANESE).map { it.text }
            assertEquals(line, listOf(romaji to words, romaji to words), listOf(read(), TestUniDic.reading { read() }))
        }
    }

    @Test
    fun aClosingQuoteKeepsTheWordBeforeTheParticle() {
        val line = "「君」からだ"
        val expected = "「kimi」 kara da" to listOf("君", "から", "だ")
        fun read() = Readings.of(listOf(line), Script.JAPANESE).single().romanized to Readings.words(line, Script.JAPANESE).map { it.text }
        assertEquals(listOf(expected, expected), listOf(read(), TestUniDic.reading { read() }))
    }

    @Test
    fun particlesDoNotSplitOtherWords() {
        val cases = listOf(
            Triple("さようなら", "sayoonara", listOf("さようなら")),
            Triple("並ぶ星", "narabu hoshi", listOf("並ぶ", "星")),
            Triple("ならぶ", "narabu", listOf("ならぶ")),
            Triple("習う", "narau", listOf("習う")),
            Triple("ならう", "narau", listOf("ならう")),
            Triple("体", "karada", listOf("体")),
            Triple("からだ", "karada", listOf("からだ")),
            Triple("からだが熱い", "karada ga atsui", listOf("からだ", "が", "熱い")),
            Triple("僕のからだが熱い", "boku no karada ga atsui", listOf("僕", "の", "からだ", "が", "熱い")),
            Triple("君のからだが", "kimi no karada ga", listOf("君", "の", "からだ", "が")),
            Triple("僕にからだを", "boku ni karada o", listOf("僕", "に", "からだ", "を")),
            Triple("「からだが熱い」", "「karada ga atsui」", listOf("からだ", "が", "熱い")),
            Triple("、からだが熱い", "、 karada ga atsui", listOf("からだ", "が", "熱い")),
            Triple("君 からだが熱い", "kimi karada ga atsui", listOf("君", "からだ", "が", "熱い")),
            Triple("空から降る", "sora kara furu", listOf("空", "から", "降る")),
            Triple("のなら", "no nara", listOf("の", "なら")),
            Triple("「ならば」", "「naraba」", listOf("ならば")),
            Triple("君 ならば", "kimi naraba", listOf("君", "ならば")),
            Triple("「君」から", "「kimi」 kara", listOf("君", "から")),
            Triple("『夢』なら", "『yume』 nara", listOf("夢", "なら")),
            Triple("『夢』からだ", "『yume』 kara da", listOf("夢", "から", "だ")),
            Triple("(笑)から", "(emi) kara", listOf("笑", "から")),
            Triple("(笑)からだ", "(emi) kara da", listOf("笑", "から", "だ")),
            Triple("\"LOVE\"なら", "\" LOVE\" nara", listOf("LOVE", "なら")),
            Triple("\"LOVE\"からだ", "\" LOVE\" kara da", listOf("LOVE", "から", "だ")),
            Triple("\"からだが熱い\"", "\" karada ga atsui\"", listOf("からだ", "が", "熱い")),
            Triple("からい", "karai", listOf("からい")),
            Triple("からす", "karasu", listOf("からす")),
            Triple("空っぽ", "karappo", listOf("空っぽ")),
            Triple("からっぽ", "karappo", listOf("からっぽ")),
            Triple("それなら", "sorenara", listOf("それなら")),
            Triple("だから", "dakara", listOf("だから")),
            Triple("なぜなら", "nazenara", listOf("なぜなら")),
            Triple("奈良", "nara", listOf("奈良")),
            Triple("ありきたりな喜びきっと二人なら見つけられる", "arikitari na yorokobi kitto futari nara mitsukerareru",
                listOf("ありきたり", "な", "喜び", "きっと", "二人", "なら", "見つけられる")),
            Triple("抱きしめた温もりで溶かすから", "dakishimeta nukumori de tokasu kara", listOf("抱きしめた", "温もり", "で", "溶かす", "から"))
        )
        for ((line, romaji, words) in cases) {
            fun read() = Readings.of(listOf(line), Script.JAPANESE).single().romanized to Readings.words(line, Script.JAPANESE).map { it.text }
            assertEquals(line, romaji to words, read())
            assertEquals(line, romaji to words, TestUniDic.reading { read() })
        }
    }

    @Test
    fun japaneseWordsAndParticlesHaveSeparateRomaji() {
        val lines = listOf("ありきたりな喜びきっと二人なら見つけられる", "抱きしめた温もりで溶かすから", "誰かを想いやりゃあだになり")
        val expected = listOf(
            "arikitari na yorokobi kitto futari nara mitsukerareru", "dakishimeta nukumori de tokasu kara", "dare ka o omoi yarya ada ni nari"
        )
        fun readings() = Readings.of(lines, Script.JAPANESE).map { it.romanized }
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
    }

    @Test
    @Config(sdk = [29])
    fun theScriptIsWhatTheLinesAreWrittenIn() {
        assertEquals(Script.JAPANESE, Readings.scriptOf(listOf("Hello", "夜空に星が")))
        // Kanji alone, with no kana anywhere, is Chinese.
        assertEquals(Script.CHINESE, Readings.scriptOf(listOf("我爱你")))
        assertEquals(Script.KOREAN, Readings.scriptOf(listOf("사랑해 baby")))
        assertNull(Readings.scriptOf(listOf("Only English", "♪", "")))
        assertNull(Readings.scriptOf(emptyList()))
    }

    @Test
    @Config(sdk = [29])
    fun otherScriptsAreToldApartWhenMostOfTheLettersAreInThem() {
        assertEquals(Script.CYRILLIC, Readings.displayScriptOf(listOf("Привет, мир", "baby")))
        assertEquals(Script.GREEK, Readings.displayScriptOf(listOf("Αγάπη μου")))
        assertEquals(Script.ARABIC, Readings.displayScriptOf(listOf("أحبك")))
        assertEquals(Script.HEBREW, Readings.displayScriptOf(listOf("שלום")))
        assertEquals(Script.INDIC, Readings.displayScriptOf(listOf("मेरा दिल")))
        assertEquals(Script.THAI, Readings.displayScriptOf(listOf("รักเธอ")))
        // A Russian word in an English song doesn't make the song Russian.
        assertNull(Readings.displayScriptOf(listOf("I love you my dear", "спасибо")))
        assertNull(Readings.displayScriptOf(listOf("OK", "да")))
        assertNull(Readings.displayScriptOf(listOf("нет", "ναι")))
        assertNull(Readings.displayScriptOf(listOf("да", "ναι", "bye")))
        // A laugh in Hangul's loose letters doesn't make a song in another script Korean, but Korean's words do, and it's no other script's alone.
        for (laugh in listOf("ㅋㅋ", "ㅋㅋ！", "ㅋㅋ\uD7A4")) assertEquals(laugh, Script.CYRILLIC, Readings.displayScriptOf(listOf("Привет, мир", laugh)))
        // From the first syllable to the last.
        for (word in listOf("가", "힣")) assertEquals(word, Script.KOREAN, Readings.displayScriptOf(listOf("Привет, мир", word)))
        assertEquals(Script.KOREAN, Readings.displayScriptOf(listOf("ㅋㅋㅋ")))
        for (word in listOf("가", "힣", "ㅋㅋ愛")) assertEquals(word, Script.KOREAN, Readings.displayScriptOf(listOf("Привет, мир", word)))
        // Which script appears first does not affect the majority.
        assertEquals(Script.GREEK, Readings.displayScriptOf(listOf("да", "Αγάπη", "by")))
        assertEquals(Script.GREEK, Readings.displayScriptOf(listOf("Αγάπη", "да", "by")))
        assertEquals(listOf("日", "中", "한", "Я", "Ω", "ع", "א", "अ", "ก"), Script.entries.map { it.glyph })
    }

    @Test
    fun otherScriptsReadInPlainLatinLetters() {
        val (line) = Readings.of(listOf("Привет мир"), Script.CYRILLIC)
        assertEquals(listOf(Ruby("Привет мир")), line.parts)
        assertEquals("Privet mir", line.romanized)
        assertEquals(listOf(Word("мир", null, "mir", by = listOf(Reader.LATIN))), Readings.words("мир", Script.CYRILLIC))
        assertEquals(listOf(Word("love")), Readings.words("love", null))
    }

    @Test
    fun russianAndHindiReadAsTheyreSaid() {
        fun romanized(line: String, script: Script) = Readings.of(listOf(line), script).single().romanized
        assertEquals("Chto zhe ty, paren, ya zhdu tebya", romanized("Что же ты, парень, я жду тебя", Script.CYRILLIC))
        assertEquals("Shchuka shyot, yozh khochet chayu", romanized("Щука шьёт, ёж хочет чаю", Script.CYRILLIC))
        assertEquals("Yizhak i yenot", romanized("Їжак і єнот", Script.CYRILLIC))
        // Serbian's and Macedonian's own letters, as their Latin alphabets write them, and Kazakh's, Mongolian's and Tajik's.
        assertEquals(
            "Ljubav, dak, cerka, dzep, Gorge, ke, dzvezda, Jelena, njega", romanized("Љубав, ђак, ћерка, џеп, Ѓорѓе, ќе, ѕвезда, Јелена, њега", Script.CYRILLIC)
        )
        assertEquals("Men seni suyemin, Kazakstan", romanized("Мен сені сүйемін, Қазақстан", Script.CYRILLIC))
        assertEquals("Miniy khayrtay Mongol oron, ondor uul", romanized("Миний хайртай Монгол орон, өндөр уул", Script.CYRILLIC))
        assertEquals("Tu shodii man, junbish", romanized("Ту шодӣи ман, ҷунбиш", Script.CYRILLIC))
        // A й or ё written as a letter and its mark is still one, and a stress on a vowel is no letter.
        assertEquals("moy yozh, zamok", romanized("мои\u0306 е\u0308ж, за\u0301мок", Script.CYRILLIC))
        assertEquals("mujhe tumse pyar hai, sham dhal chuki", romanized("मुझे तुमसे प्यार है, शाम ढल चुकी", Script.INDIC))
        assertEquals("main hun, sambandh", romanized("मैं हूँ, संबंध", Script.INDIC))
        // An a no one says between two consonants goes too, taken from the end of the word.
        assertEquals("tu chup hai to ye dar lagta hai, apna mujhko", romanized("तू चुप है तो ये डर लगता है, अपना मुझको", Script.INDIC))
        assertEquals("samajhna bachpan sundarta", romanized("समझना बचपन सुंदरता", Script.INDIC))
        // ड़ and ੜ are typed d, and ऋ ri.
        assertEquals("phir se ud chala, kudi, kripa krishna", romanized("फिर से उड़ चला, ਕੁੜੀ, कृपा कृष्ण", Script.INDIC))
        // Telugu says the a its words end in.
        assertEquals("prema", romanized("ప్రేమ", Script.INDIC))
        // English in the line stays as it is.
        assertEquals("sham attractive, chal", romanized("ਸ਼ਾਮ attractive, ਚੱਲ", Script.INDIC))
    }

    @Test
    fun anIndicLetterReadsAtEitherEndAndBeforeAnotherScript() {
        val said = mapOf(
            "" to "", "अ" to "a", "अ! A" to "a! A", "A अ" to "A a", "अஅ" to "aa",
            "अ\u0301" to "a", "अ🪕" to "a🪕"
        )
        assertEquals(said.values.toList(), Readings.of(said.keys.toList(), Script.INDIC).map { it.romanized })
    }

    @Test
    fun aChineseTitleIsWrittenInSimplifiedCharacters() {
        assertEquals("小幸运", Readings.simplified("小幸運"))
        assertEquals("我的少女时代 Our Times - 小幸运", Readings.simplified("我的少女時代 Our Times - 小幸運"))
        // Nothing else changes.
        assertEquals("Plastic Love", Readings.simplified("Plastic Love"))
    }

    @Test
    @Config(sdk = [28])
    fun beforeAndroid10ATitleIsLeftAsWritten() {
        assertEquals("小幸運", Readings.simplified("小幸運"))
    }

    @Test
    fun aChineseNameIsSaidInPlainLetters() {
        assertEquals("qingtian", Readings.pinyinLetters("晴天"))
        assertEquals("guangnianzhiwai", Readings.pinyinLetters("光年之外 (Light Years Away)"))
        assertNull(Readings.pinyinLetters("Plastic Love"))
    }

    @Test
    @Config(sdk = [29])
    fun fromAndroid10AChineseNameIsSaidInLetters() {
        assertEquals("qingtian", Readings.pinyinLetters("晴天"))
    }

    @Test
    @Config(sdk = [28])
    fun beforeAndroid10AChineseNameCantBeSaidInLetters() {
        assertNull(Readings.pinyinLetters("晴天"))
    }

    @Test
    @Config(sdk = [28])
    fun beforeAndroid10OtherScriptsHaveNoLatinReading() {
        assertNull(Readings.displayScriptOf(listOf("Привет, мир")))
        assertEquals(Script.KOREAN, Readings.displayScriptOf(listOf("Привет, мир ㅋㅋ")))
    }

    @Test
    @Config(sdk = [28])
    fun beforeAndroid10ChineseHasNoReadings() {
        assertNull(Readings.scriptOf(listOf("我爱你")))
        assertEquals(Script.JAPANESE, Readings.scriptOf(listOf("ありがとう")))
    }

    @Test
    fun japaneseKanjiGetTheirKanaAndTheLineItsRomaji() {
        val (line) = Readings.of(listOf("夜空に星が"), Script.JAPANESE)
        assertEquals(listOf(Ruby("夜空", "よぞら"), Ruby("に"), Ruby("星", "ほし"), Ruby("が")), line.parts)
        assertEquals("よぞらにほしが", line.reading)
        assertEquals("yozora ni hoshi ga", line.romanized)
    }

    @Test
    fun kanaAKanjiEndsOrStartsWithReadsAsWritten() {
        val (eat) = Readings.of(listOf("食べる"), Script.JAPANESE)
        assertEquals(listOf(Ruby("食", "た"), Ruby("べる")), eat.parts)
        val (polite) = Readings.of(listOf("お茶"), Script.JAPANESE)
        assertEquals("お", polite.parts.first().text)
        assertEquals(Ruby("茶", "ちゃ"), polite.parts.last())
    }

    @Test
    fun kanaInsideAWordKeepsItsReadingOffAndEachKanjiRunKeepsItsOwn() {
        val (flying) = Readings.of(listOf("窓辺からやがて飛び立つ"), Script.JAPANESE)
        assertEquals(
            listOf(Ruby("窓辺", "まどべ"), Ruby("からやがて"), Ruby("飛", "と"), Ruby("び"), Ruby("立", "た"), Ruby("つ")),
            flying.parts
        )
        assertEquals("まどべからやがてとびたつ", flying.reading)
        val (handle) = Readings.of(listOf("取り扱い"), Script.JAPANESE)
        assertEquals(listOf(Ruby("取", "と"), Ruby("り"), Ruby("扱", "あつか"), Ruby("い")), handle.parts)
        val (think) = Readings.of(listOf("思い出す"), Script.JAPANESE)
        assertEquals(listOf(Ruby("思", "おも"), Ruby("い"), Ruby("出", "だ"), Ruby("す")), think.parts)
        // At the end, at the start and both: the same as before.
        assertEquals(listOf(Ruby("食", "た"), Ruby("べる")), Readings.of(listOf("食べる"), Script.JAPANESE)[0].parts)
        assertEquals(listOf(Ruby("お"), Ruby("茶", "ちゃ")), Readings.of(listOf("お茶"), Script.JAPANESE)[0].parts)
        assertEquals(listOf(Ruby("お"), Ruby("願", "ねが"), Ruby("い")), Readings.of(listOf("お願い"), Script.JAPANESE)[0].parts)
    }

    @Test
    fun aWordWithKanaInItIsSplitAroundThemWhereverItIsRead() {
        assertEquals(listOf(Ruby("飛", "と"), Ruby("び"), Ruby("立", "た"), Ruby("つ")), Readings.furigana("飛び立つ", "とびたつ"))
        // Katakana kana count too, however the reading spells them.
        assertEquals(listOf(Ruby("手", "て"), Ruby("ー"), Ruby("袋", "ぶくろ")), Readings.furigana("手ー袋", "てーぶくろ"))
        assertEquals(listOf(Ruby("飛", "と"), Ruby("ビ"), Ruby("立", "た")), Readings.furigana("飛ビ立", "とびた"))
        // A kana that is also in the reading is looked for again where the first try leaves nothing for the rest.
        assertEquals(listOf(Ruby("切", "き"), Ruby("り"), Ruby("取", "と"), Ruby("り"), Ruby("線", "せん")), Readings.furigana("切り取り線", "きりとりせん"))
        assertEquals(listOf(Ruby("気", "き"), Ruby("に"), Ruby("入", "い"), Ruby("る")), Readings.furigana("気に入る", "きにいる"))
        // A reading that isn't this word's: the kana at its ends are left out of it, and the rest is one group.
        assertEquals(listOf(Ruby("飛び立", "ゆく"), Ruby("つ")), Readings.furigana("飛び立つ", "ゆく"))
        assertEquals(listOf(Ruby("飛び立", "とべばた"), Ruby("つ")), Readings.furigana("飛び立つ", "とべばたつ"))
        // Kanji alone, or none, have nothing to split around.
        assertEquals(listOf(Ruby("東京", "とうきょう")), Readings.furigana("東京", "とうきょう"))
        assertEquals(listOf(Ruby("2人", "ふたり")), Readings.furigana("2人", "ふたり"))
        assertEquals(listOf(Ruby("ひらがな")), Readings.furigana("ひらがな", "ひらがな"))
    }

    @Test
    fun piecesKeptWithTheirKanaUnderAReadingAreSplitToo() {
        val kept = listOf(Ruby("窓辺", "まどべ"), Ruby("からやがて"), Ruby("飛び立", "とびた"), Ruby("つ"))
        assertEquals(
            listOf(Ruby("窓辺", "まどべ"), Ruby("からやがて"), Ruby("飛", "と"), Ruby("び"), Ruby("立", "た"), Ruby("つ")),
            Readings.rubied(kept)
        )
        val right = Readings.rubied(kept)
        assertEquals(right, Readings.rubied(right))
        // Chinese and kanji alone are as they were.
        val pinyin = listOf(Ruby("我", "wǒ"), Ruby("爱", "ài"))
        assertEquals(pinyin, Readings.rubied(pinyin))
        assertEquals(listOf(Ruby("飛び立", "ゆく"), Ruby("つ")), Readings.rubied(listOf(Ruby("飛び立つ", "ゆく"))))
        // What it made is as it should be, so it is left as it is.
        assertEquals(listOf(Ruby("飛び立", "ゆく"), Ruby("つ")), Readings.rubied(listOf(Ruby("飛び立", "ゆく"), Ruby("つ"))))
    }

    @Test
    fun aReadingThatSpellsTheKanaAnotherWayGoesOverTheKanjiAndOverTheKanaNotSaidAsWritten() {
        fun over(surface: String, reading: String, vararg parts: Ruby) = assertEquals("$surface $reading", parts.toList(), Readings.furigana(surface, reading))
        // Katakana for hiragana and small kana for big ones, and the other way round.
        over("飛び立つ", "トビタツ", Ruby("飛", "ト"), Ruby("び"), Ruby("立", "タ"), Ruby("つ"))
        over("食べちゃう", "たべちやう", Ruby("食", "た"), Ruby("べちゃう"))
        over("行つて", "いって", Ruby("行", "い"), Ruby("つて"))
        over("行って", "いつて", Ruby("行", "い"), Ruby("って"))
        // The old kana aren't read as written, so what they're said as goes over them: ゐ, ゑ, ひ, ほ and ふ said い, え, い, お and う.
        over("住まゐ", "すまい", Ruby("住", "す"), Ruby("ま"), Ruby("ゐ", "い"))
        over("植ゑる", "うえる", Ruby("植", "う"), Ruby("ゑ", "え"), Ruby("る"))
        over("思ひ出", "おもいで", Ruby("思", "おも"), Ruby("ひ", "い"), Ruby("出", "で"))
        over("遠ほい", "トオイ", Ruby("遠", "ト"), Ruby("ほ", "オ"), Ruby("い"))
        over("言ふ", "ゆう", Ruby("言", "ゆ"), Ruby("ふ", "う"))
        // ヲ, づ and ぢ are said as written: お, ず and じ.
        over("愛ヲ", "あいお", Ruby("愛", "あい"), Ruby("ヲ"))
        over("近づく", "ちかずく", Ruby("近", "ちか"), Ruby("づく"))
        over("恥ぢる", "はじる", Ruby("恥", "は"), Ruby("ぢる"))
        // A kana said as it's not written: は, へ and ヶ, with what it's said as over it.
        over("今日は", "こんにちわ", Ruby("今日", "こんにち"), Ruby("は", "わ"))
        over("山へ", "やまえ", Ruby("山", "やま"), Ruby("へ", "え"))
        over("3ヶ月", "さんかげつ", Ruby("3", "さん"), Ruby("ヶ", "か"), Ruby("月", "げつ"))
        over("3ヶ所", "さんがしょ", Ruby("3", "さん"), Ruby("ヶ", "が"), Ruby("所", "しょ"))
        over("一ヶ月", "いっこげつ", Ruby("一", "いっ"), Ruby("ヶ", "こ"), Ruby("月", "げつ"))
        // Spelled the way it's written, the other way round, it's still read as written.
        over("今日わ", "こんにちは", Ruby("今日", "こんにち"), Ruby("わ"))
        // A long vowel drawn out as ー, or spelled with the vowel that follows, in the word or in the reading.
        over("凄ーい", "すごおい", Ruby("凄", "すご"), Ruby("ーい"))
        over("凄おい", "すごーい", Ruby("凄", "すご"), Ruby("おい"))
        over("思う", "おもー", Ruby("思", "おも"), Ruby("う"))
        over("通う", "かよう", Ruby("通", "かよ"), Ruby("う"))
        over("遠い", "とおい", Ruby("遠", "とお"), Ruby("い"))
        over("大きい", "おおきー", Ruby("大", "おお"), Ruby("きい"))
        over("大きー", "おおきい", Ruby("大", "おお"), Ruby("きー"))
        // A run longer than what's left of the reading isn't in it.
        over("見ていた", "みて", Ruby("見", "み"), Ruby("ていた"))
        over("先生ぇ", "せんせい", Ruby("先生", "せんせ"), Ruby("ぇ"))
        over("今日は", "きょうは", Ruby("今日", "きょう"), Ruby("は"))
    }

    @Test
    fun whenTheReadingDoesNotHaveTheKanaTheyAreLeftOutOfItAndNeverRepeated() {
        fun over(surface: String, reading: String, vararg parts: Ruby) = assertEquals("$surface $reading", parts.toList(), Readings.furigana(surface, reading))
        // At the start of a word, at its end, and both.
        over("お茶", "ちゃ", Ruby("お"), Ruby("茶", "ちゃ"))
        over("食べる", "たべ", Ruby("食", "た"), Ruby("べる"))
        over("お願い", "ねがえ", Ruby("お"), Ruby("願", "ねがえ"), Ruby("い"))
        // In the middle, between kanji, it can't be left out of the one reading, but what's found around it is.
        over("気に入る", "けいる", Ruby("気に入", "けい"), Ruby("る"))
        over("切り取り線", "きとせん", Ruby("切り取り線", "きとせん"))
        over("思って", "おもえて", Ruby("思っ", "おもえ"), Ruby("て"))
        over("思ッテ", "おもえて", Ruby("思ッ", "おもえ"), Ruby("テ"))
        over("行ってる", "いえてる", Ruby("行っ", "いえ"), Ruby("てる"))
        over("思って出", "おもえてで", Ruby("思っ", "おもえ"), Ruby("て"), Ruby("出", "で"))
        over("思って出", "おもったで", Ruby("思", "おも"), Ruby("っ"), Ruby("て出", "たで"))
        // Nothing to read it over.
        over("ひらがな", "ゆく", Ruby("ひらがな"))
        over("東京", "", Ruby("東京"))
    }

    @Test
    fun aWordKeptWithItsReadingShowsItOverItsKanjiOnly() {
        assertEquals(listOf(Ruby("飛", "と"), Ruby("び"), Ruby("立", "た"), Ruby("つ")), Readings.rubyOf("飛び立つ", "とびたつ"))
        assertEquals(listOf(Ruby("我爱", "wǒài")), Readings.rubyOf("我爱", "wǒài"))
    }

    @Test
    fun aReadingFixedByHandReachesTheKanjiNextToKana() {
        val (line) = Readings.of(listOf("飛び立つ"), Script.JAPANESE)
        val fixed = Readings.corrected(listOf(line), listOf(ReadingFix(0, "飛", "とび", Reader.SUNG)))[0]
        assertEquals(listOf(Ruby("飛", "と"), Ruby("び"), Ruby("立", "た"), Ruby("つ")), fixed.parts)
        val other = Readings.corrected(listOf(line), listOf(ReadingFix(0, "飛", "ひ", Reader.SUNG)))[0]
        assertEquals(listOf(Ruby("飛", "ひ", Reader.SUNG), Ruby("び"), Ruby("立", "た"), Ruby("つ")), other.parts)
        assertEquals("ひびたつ", other.reading)
    }

    @Test
    fun wordsTheDictionaryDoesntKnowReadAsWritten() {
        val (line) = Readings.of(listOf("I love 東京"), Script.JAPANESE)
        assertEquals(Ruby("東京", "とうきょう"), line.parts.last())
        assertEquals("I love ", line.parts.first().text)
        assertEquals("I love tookyoo", line.romanized)
        val (blank) = Readings.of(listOf(""), Script.JAPANESE)
        assertEquals("", blank.romanized)
    }

    @Test
    fun kanjiInTheirOldFormsReadAsTheirNewOnes() {
        // 燈 is how 灯 was written before, and lyrics keep it for its feel.
        val (old) = Readings.of(listOf("ガス燈が夜を"), Script.JAPANESE)
        val (new) = Readings.of(listOf("ガス灯が夜を"), Script.JAPANESE)
        assertEquals(new.romanized, old.romanized)
        assertEquals(new.reading, old.reading)
        assertEquals(new.parts.map { it.text.replace('灯', '燈') to it.reading }, old.parts.map { it.text to it.reading })
        assertEquals("gasutoo ga yoru o", old.romanized)
    }

    @Test
    fun romajiKeepsAVerbWithItsEndingsAndMarksAgainstTheirWords() {
        fun romanized(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().romanized
        assertEquals("wakatta", romanized("分かった"))
        assertEquals("tokete yuku", romanized("溶けてゆく"))
        assertEquals("「sayonara」 dake datta", romanized("「さよなら」だけだった"))
        assertEquals("kasanatte ita", romanized("重なっていた"))
        // The particles は and へ are said wa and e, as written they're ha and he.
        assertEquals("kimi wa", romanized("君は"))
        assertEquals("umi e", romanized("海へ"))
        assertEquals("hana", romanized("花"))
        assertEquals("wa", Readings.words("君は", Script.JAPANESE).last().romanized)
    }

    @Test
    fun romajiIsAsTheWordsAreSaid() {
        fun romanized(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().romanized
        // Long vowels are drawn out as they're sung, though the kana write them otherwise.
        assertEquals("sensee", romanized("先生"))
        assertEquals("geejutsu", romanized("芸術"))
        assertEquals("koinu no yoo ni", romanized("仔犬のように"))
        assertEquals("yoo", Readings.words("仔犬のように", Script.JAPANESE).first { it.text == "よう" }.romanized)
        // Only within a word: 思う's う is said on its own.
        assertEquals("omou", romanized("思う"))
    }

    @Test
    fun longMarksDrawOutKanaAcrossDictionarySplits() {
        val lines = mapOf(
            "ぱーてぃー" to "paatii",
            "めんそーれ" to "mensoore",
            "やっ ほー" to "ya hoo",
            "とぅもろー" to "tumoroo",
            "ひぇー" to "hyee"
        )
        fun readings() = Readings.of(lines.keys.toList(), Script.JAPANESE).map { it.romanized to it.typed }
        val expected = lines.values.map { it to it }
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
    }

    @Test
    fun longMarksStayWithTheVowelWithoutTakingTheNextWord() {
        val lines = mapOf("ほーー" to "hooo", "うれしーよ" to "ureshii yo", "ねーきみは" to "nee kimi wa", "ぎたーを" to "gitaa o", "ほ ー" to "ho")
        fun readings() = Readings.of(lines.keys.toList(), Script.JAPANESE).map { it.romanized }
        val expected = lines.values.toList()
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
    }

    @Test
    fun wordsWithLongMarksStayWholeOnTheWordSheet() {
        val lines = mapOf("ぱーてぃー" to "paatii", "めんそーれ" to "mensoore", "とぅもろー" to "tumoroo", "ひぇー" to "hyee")
        fun readings() = lines.keys.map { line ->
            Readings.words(line, Script.JAPANESE).map { Triple(it.text, it.romanized, it.typed) }
        }
        val expected = lines.map { (line, romaji) -> listOf(Triple(line, romaji, romaji)) }
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
    }

    @Test
    fun smallVowelsKeepTheDictionaryWordTheyDrawOut() {
        fun readings() = listOf("だぁいすき", "ばかぁ").map { line ->
            Readings.words(line, Script.JAPANESE).map { Triple(it.text, it.romanized, it.lookup) }
        }
        val expected = listOf(listOf(Triple("だぁいすき", "daaisuki", "大好き")), listOf(Triple("ばかぁ", "bakaa", "ばか")))
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
    }

    @Test
    fun longMarkKeepsTheNextWordSeparate() = assertDrawnReading(
        "食べるー好きだよ", "taberuu suki da yo",
        Triple("食べるー", "taberuu", "食べる"), Triple("好き", "suki", "好き"), Triple("だ", "da", "だ"), Triple("よ", "yo", "よ")
    )

    @Test
    fun onlyTheLeadingLongMarksOfATokenAttach() {
        assertDrawnReading(
            "食べるーーコーヒー", "taberuuu koohii",
            Triple("食べるーー", "taberuuu", "食べる"), Triple("コーヒー", "koohii", "コーヒー")
        )
        assertDrawnReading(
            "おぉーーコーヒー飲む", "oooo koohii nomu",
            Triple("おぉーー", "oooo", "おお"), Triple("コーヒー", "koohii", "コーヒー"), Triple("飲む", "nomu", "飲む")
        )
        assertDrawnReading(
            "食べるーコーヒーぃ", "taberuu koohiii",
            Triple("食べるー", "taberuu", "食べる"), Triple("コーヒーぃ", "koohiii", "コーヒー")
        )
    }

    @Test
    fun smallTsuBeforeALongMarkDoesNotDoubleTheNextWord() {
        assertDrawnReading("あっーた", "a ta", Triple("あっー", "a", "あっ"), Triple("た", "ta", "た"))
        assertEquals("ata", Readings.romaji("あっーーた"))
    }

    @Test
    fun drawnOutInterjectionKeepsItsParticleSeparate() = assertDrawnReading(
        "おぉと叫ぶ", "oo to sakebu",
        Triple("おぉ", "oo", "おお"), Triple("と", "to", "と"), Triple("叫ぶ", "sakebu", "叫ぶ")
    )

    @Test
    fun drawnOutAdverbKeepsItsDictionaryForm() {
        assertDrawnReading(
            "そーだと思う", "sooda to omou",
            Triple("そーだ", "sooda", "そう"), Triple("と", "to", "と"), Triple("思う", "omou", "思う")
        )
        assertDrawnReading(
            "そーだが信じない", "soodaga shinjinai",
            Triple("そーだが", "soodaga", "そう"), Triple("信じない", "shinjinai", "信じる")
        )
        assertDrawnReading("そーす", "soosu", Triple("そーす", "soosu", "ソース"))
        assertDrawnReading("ソーダ", "sooda", Triple("ソーダ", "sooda", "ソーダ"))
    }

    @Test
    fun repeatedLongMarksKeepTheAdverbWithItsAuxiliary() = assertDrawnReading(
        "そーーだと思う", "soooda to omou",
        Triple("そーーだ", "soooda", "そう"), Triple("と", "to", "と"), Triple("思う", "omou", "思う")
    )

    @Test
    fun theDictionaryRecognizesDrawnOutAdverbsAndInterjectionsBeforeAnAuxiliary() {
        assertDrawnReading("こーだ", "kooda", Triple("こーだ", "kooda", "こう"))
        assertDrawnReading("どーだ", "dooda", Triple("どーだ", "dooda", "どう"))
        assertDrawnReading("あーだった", "aadatta", Triple("あーだった", "aadatta", "ああ"))
        assertDrawnReading("じーだ", "jii da", Triple("じー", "jii", "じ"), Triple("だ", "da", "だ"))
    }

    @Test
    fun aCaseParticleKeepsTheLongMarkedLoanwordAsANoun() {
        assertDrawnReading(
            "そーだを飲む", "sooda o nomu",
            Triple("そーだ", "sooda", "ソーダ"), Triple("を", "o", "を"), Triple("飲む", "nomu", "飲む"),
            typed = "sooda wo nomu"
        )
        assertDrawnReading(
            "そーーだを飲む", "soooda o nomu",
            Triple("そーーだ", "soooda", "ソーダ"), Triple("を", "o", "を"), Triple("飲む", "nomu", "飲む"),
            typed = "soooda wo nomu"
        )
        assertDrawnReading(
            "そーだより紅茶", "sooda yori koocha",
            Triple("そーだ", "sooda", "ソーダ"), Triple("より", "yori", "より"), Triple("紅茶", "koocha", "紅茶"),
            typed = "sooda yori koucha"
        )
        assertDrawnReading(
            "そーだにする", "sooda ni suru",
            Triple("そーだ", "sooda", "ソーダ"), Triple("に", "ni", "に"), Triple("する", "suru", "する")
        )
    }

    @Test
    fun repeatedLongMarksKeepTheLoanwordsDictionaryForm() {
        assertDrawnReading("ぱーーてぃーー", "paaatiii", Triple("ぱーーてぃーー", "paaatiii", "パーティー"))
        val line = "ぱ${"ー".repeat(13)}てぃー"
        val romaji = "pa${"a".repeat(13)}tii"
        assertDrawnReading(line, romaji, Triple(line, romaji, "パーティー"))
    }

    @Test
    fun aRepeatedOkinawanGreetingKeepsEveryWord() {
        // The refrain of 金城賢's めんそーれ沖縄.
        val word = Triple("めんそーれ", "mensoore", "めんそーれ")
        assertDrawnReading("めんそーれめんそーれめんそーれ", "mensoore mensoore mensoore", word, word, word)
    }

    @Test
    fun aSmallHiraganaVowelCanBelongToALoanword() = assertDrawnReading(
        // The call ending in こんがらがっちゅれーしょん！ by ふぁんたす！.
        "ふぁんたじーさぁ", "fantajii saa",
        Triple("ふぁんたじー", "fantajii", "ファンタジー"), Triple("さぁ", "saa", "さあ")
    )

    @Test
    fun aCryAtTheEndOfTheLineKeepsItsOwnLookup() = assertDrawnReading(
        // The shout in Chevon's ダンス・デカダンス.
        "あーーーー", "aaaaa", Triple("あーーーー", "aaaaa", "あ")
    )

    @Test
    fun aDrawnOutAdverbAfterAnotherWordKeepsItsLookup() = assertDrawnReading(
        // From BRADIO's Feel all right, with どう drawn out as どー.
        "調子はどーだ", "chooshi wa dooda",
        Triple("調子", "chooshi", "調子"), Triple("は", "wa", "は"), Triple("どーだ", "dooda", "どう"),
        typed = "choushi wa dooda"
    )

    @Test
    fun theLastNounAndParticleStaySeparateInBothDictionaries() = assertDrawnReading(
        // From 井上陽水's Mellow touch, with ソーダ in hiragana.
        "ゆれるクリームそーだに", "yureru kuriimu sooda ni",
        Triple("ゆれる", "yureru", "ゆれる"), Triple("クリーム", "kuriimu", "クリーム"),
        Triple("そーだ", "sooda", "ソーダ"), Triple("に", "ni", "に")
    )

    @Test
    fun anEnumeratingParticleStaysWholeWhenALoanwordWouldChangeIt() = assertDrawnReading(
        // From suzunoki's あーだのこーだの.
        "こーだの言ったって", "koo dano ittatte",
        Triple("こー", "koo", "こ"), Triple("だの", "dano", "だの"), Triple("言ったって", "ittatte", "言う")
    )

    @Test
    fun aThreeKanaCallStaysOutsideTheShortAdverbRule() = assertDrawnReading(
        // Put an auxiliary after the drawn-out call in KANA-BOON's シルエット to check the length limit.
        "いっせーだ", "issee da", Triple("いっせー", "issee", "いっす"), Triple("だ", "da", "だ")
    )

    @Test
    fun drawnWordSearchKeepsItsTwelveKanaLimit() {
        // The refrain of Gacharic Spin's ジェネレーションギャップ, in hiragana.
        assertDrawnReading(
            "じぇねれーしょんぎゃっぷ", "jenereeshongyappu",
            Triple("じぇねれーしょんぎゃっぷ", "jenereeshongyappu", "ジェネレーションギャップ")
        )
        // The サーティワンアイスクリーム jingle, in hiragana.
        assertDrawnReading(
            "さーてぃわんあいすくりーむ", "saa ti wan aisukuriimu",
            Triple("さー", "saa", "さ"), Triple("てぃ", "ti", "てぃ"), Triple("わん", "wan", "わん"),
            Triple("あいすくりーむ", "aisukuriimu", "アイスクリーム")
        )
    }

    @Test
    fun drawnWordSearchStopsAtAKatakanaWord() = assertDrawnReading(
        // The start of the refrain of 二人だけのセレモニー, with パ written as ぱ.
        "ぱーティーは", "paa tii wa",
        Triple("ぱー", "paa", "ぱ"), Triple("ティー", "tii", "ティー"), Triple("は", "wa", "は")
    )

    private fun assertDrawnReading(
        line: String,
        romaji: String,
        vararg words: Triple<String, String, String>,
        typed: String = romaji
    ) {
        fun reading() = Readings.of(listOf(line), Script.JAPANESE).single().let { it.romanized to it.typed }
        fun groups() = Readings.words(line, Script.JAPANESE).map { Triple(it.text, it.romanized, it.lookup) }
        val expected = (romaji to typed) to words.toList()
        assertEquals(listOf(expected, expected), listOf(reading() to groups(), TestUniDic.reading { reading() to groups() }))
    }

    @Test
    fun romajiCanBeSpelledAsAKeyboardTypesIt() {
        fun read(line: String) = Readings.of(listOf(line), Script.JAPANESE).single()
        // Long vowels as the kana write them, and を as wo; the particles は and へ still wa and e.
        assertEquals("sensei", read("先生").typed)
        assertEquals("toukyou wo", read("東京を").typed)
        assertEquals("tookyoo o", read("東京を").romanized)
        assertEquals("kimi wa umi e", read("君は海へ").typed)
        assertEquals("koinu no you ni", read("仔犬のように").typed)
        assertEquals("toukyou wo", read("東京を").latin(typed = true))
        assertEquals("tookyoo o", read("東京を").latin(typed = false))
        val word = Readings.words("先生", Script.JAPANESE).single()
        assertEquals("sensee", word.romanized)
        assertEquals("sensei", word.typed)
        // A line already in Latin letters has neither.
        assertEquals("", read("Just summer night").typed)
        // Chinese and Korean are spelled one way.
        val korean = Readings.of(listOf("사랑해"), Script.KOREAN).single()
        assertEquals(korean.romanized, korean.typed)
        assertEquals("saranghae", Readings.words("사랑해", Script.KOREAN).single().typed)
    }

    @Test
    fun bothRomajiShowThePickedOneFirstAndTheOtherWhereItDiffers() {
        assertEquals(listOf("sensee", "sensei"), bothRomaji("sensee", "sensei", typedFirst = false))
        assertEquals(listOf("sensei", "sensee"), bothRomaji("sensee", "sensei", typedFirst = true))
        assertEquals(listOf("kimi wa"), bothRomaji("kimi wa", "kimi wa", typedFirst = true))
        // Kept before they were typed too, a line has only the one.
        assertEquals(listOf("sensee"), bothRomaji("sensee", null, typedFirst = true))
        assertEquals(emptyList<String>(), bothRomaji(null, "", typedFirst = false))
    }

    @Test
    fun numbersOfPeopleReadAsOneWord() {
        val (line) = Readings.of(listOf("二人で一人"), Script.JAPANESE)
        assertEquals(listOf(Ruby("二人", "ふたり"), Ruby("で"), Ruby("一人", "ひとり")), line.parts)
        assertEquals("futari de hitori", line.romanized)
        // Other numbers stay as the dictionary reads them.
        assertEquals("さんにん", Readings.of(listOf("三人"), Script.JAPANESE).single().reading)
    }

    @Test
    fun romajiFollowsHepburn() {
        assertEquals("shashin", Readings.romaji("しゃしん"))
        assertEquals("kitte", Readings.romaji("きって"))
        assertEquals("matcha", Readings.romaji("まっちゃ"))
        assertEquals("kon'ya", Readings.romaji("こんや"))
        assertEquals("hon'i", Readings.romaji("ほんい"))
        assertEquals("konnichiha", Readings.romaji("こんにちは"))
        // Katakana too, with ー lengthening the vowel before it.
        assertEquals("raamen", Readings.romaji("ラーメン"))
        assertEquals("fan", Readings.romaji("ファン"))
        // What isn't kana stays as it is.
        assertEquals("a!", Readings.romaji("あ!"))
        assertEquals("", Readings.romaji("ー"))
    }

    @Test
    fun chineseHanziGetTheirPinyin() {
        val (line) = Readings.of(listOf("我爱你!"), Script.CHINESE)
        assertEquals(listOf(Ruby("我", "wǒ"), Ruby("爱", "ài"), Ruby("你", "nǐ"), Ruby("!")), line.parts)
        assertEquals("wǒ ài nǐ!", line.romanized)
        assertEquals(line.romanized, line.reading)
    }

    @Test
    @Config(sdk = [29])
    fun chineseReadOtherwiseIsWrittenOutFromAndroid10On() {
        val parts = listOf(Ruby("我", "wǒ"), Ruby("爱", "āi", Reader.USER))
        assertEquals("wǒ āi", Readings.readAs(parts, Script.CHINESE).romanized)
    }

    @Test
    fun chineseReadOtherwiseInAPlaceIsWrittenOutAsALineIs() {
        val parts = listOf(Ruby("a"), Ruby("我", "wǒ"), Ruby("爱", "āi", Reader.USER), Ruby("你", "nǐ"), Ruby("baby。"))
        val line = Readings.readAs(parts, Script.CHINESE)
        assertEquals(parts, line.parts)
        // A space between syllables and next to letters, none before the stop, written as Android writes it.
        assertEquals("a wǒ āi nǐ baby.", line.romanized)
        assertEquals(line.romanized, line.reading)
        // As the dictionary reads it, it's the dictionary's line.
        val (read) = Readings.of(listOf("我爱你!"), Script.CHINESE)
        assertEquals(read, Readings.readAs(read.parts, Script.CHINESE))
        assertEquals("", Readings.readAs(emptyList(), Script.CHINESE).romanized)
        assertEquals(Readings.of(listOf("한"), Script.KOREAN).single(), Readings.readAs(listOf(Ruby("한")), Script.KOREAN))
    }

    @Test
    fun bopomofoIsAlreadyAReadingThoughItsㄧIsWrittenAs一() {
        // Jay Chou's 晴天 writes a sound "ㄒ一", with 一 for the bopomofo ㄧ; elsewhere 一 is a word.
        val (line) = Readings.of(listOf("ㄒ一 一起 一ㄠˋ"), Script.CHINESE)
        assertEquals(listOf(Ruby("ㄒ一 "), Ruby("一", "yī"), Ruby("起", "qǐ"), Ruby(" 一ㄠˋ")), line.parts)
        assertEquals("ㄒㄧ yī qǐ ㄧㄠˋ", line.romanized)
    }

    @Test
    fun everyBopomofoLetterIsAReading() {
        // The first and last of bopomofo's letters, and of its extended ones.
        for (letter in listOf('ㄅ', 'ㄯ', 'ㆠ', 'ㆿ')) {
            val (line) = Readings.of(listOf("${letter}一"), Script.CHINESE)
            assertEquals(letter.toString(), listOf(Ruby("${letter}一")), line.parts)
        }
    }

    @Test
    fun koreanIsRomanizedAsItsSung() {
        val (line) = Readings.of(listOf("사랑해 한국"), Script.KOREAN)
        assertEquals(listOf(Ruby("사랑해 한국")), line.parts)
        assertEquals("saranghae hanguk", line.romanized)
        val said = mapOf(
            "꽃밭" to "kkotbat", "강아지" to "gangaji",
            // A vowel takes the sound before it.
            "있을까요" to "isseulkkayo", "찾아" to "chaja", "다섯이" to "daseosi", "없이" to "eopsi", "밟아" to "balba",
            // ㄷ and ㅌ soften before i.
            "굳이" to "guji", "같이" to "gachi", "붙여" to "buchyeo", "닫혀" to "dachyeo",
            // ㅎ goes quiet, or makes the sound next to it harder.
            "좋아" to "joa", "많이" to "mani", "싫어" to "sireo", "이렇게" to "ireoke", "좋다" to "jota", "좋지" to "jochi", "좋습니다" to "josseumnida",
            "축하" to "chuka", "입학" to "ipak", "깨끗해" to "kkaekkeutae", "밝혀" to "balkyeo", "맞혀" to "machyeo", "전화" to "jeonhwa",
            "놓는" to "nonneun", "않는" to "anneun", "싫니" to "silli", "좋며" to "jomyeo",
            // Through the nose before n and m.
            "국물" to "gungmul", "있는" to "inneun", "합니다" to "hamnida", "끝나" to "kkeunna", "읽는" to "ingneun", "없는" to "eomneun",
            // ㄴ and ㄹ.
            "신라" to "silla", "설날" to "seollal", "몰라" to "molla", "심리" to "simni", "종로" to "jongno", "독립" to "dongnip", "협력" to "hyeomnyeok",
            // Two consonants closing a syllable sound as one.
            "닭" to "dak", "맑게" to "malge", "삶" to "sam", "읊다" to "eupda", "여덟" to "yeodeol", "값" to "gap", "앉다" to "anda", "넋" to "neok", "많다" to "manta"
        )
        assertEquals(said, said.mapValues { Readings.romaja(it.key) })
        // Only within a word.
        assertEquals("ot an, illyeon", Readings.romaja("옷 안, 1년"))
    }

    @Test
    fun koreanNumbersInDigitsAreSaidAsWhatTheyCountIs() {
        val said = mapOf(
            // Korean's own numbers count hours, years of age, people and things.
            "12시" to "yeoldusi", "1시" to "hansi", "2시" to "dusi", "24시간" to "seumullesigan", "20살" to "seumusal", "16살" to "yeollyeoseotsal", "6살" to "yeoseotsal",
            "99살" to "aheunahopsal", "2개" to "dugae",
            // Those from Chinese count all else, and anything past 99.
            "1년" to "illyeon", "6년" to "yungnyeon", "7월의" to "chirworui", "11월" to "sibirwol", "6월" to "yuwol", "10월" to "siwol", "3개월" to "samgaewol",
            "0부터" to "yeongbuteo", "0시" to "yeongsi", "100까지" to "baekkkaji", "176에" to "baekchilsimnyuge", "100살" to "baeksal", "1000번" to "cheonbeon",
            "2024년" to "icheonisipsanyeon", "10000원" to "manwon", "100000000원" to "ireogwon", "지난1년은" to "jinanillyeoneun",
            // Only digits a word in Hangul goes on from.
            "11:11 속에" to "11:11 soge", "MP3를" to "MP3reul", "3.5배" to "3.5bae", "1,000원" to "1,000won", "007가" to "007ga", "2 살" to "2 sal"
        )
        assertEquals(said, said.mapValues { Readings.romaja(it.key) })
    }

    @Test
    fun aWordInOldKanaSaysHowItIsSpelledToday() {
        fun modern(surface: String, reading: String, said: String? = null) = Furigana.modern(surface, *listOfNotNull(reading, said).toTypedArray())
        // ゐ and ゑ, and ひ, ふ and ほ said い, う and お.
        assertEquals("住まい", modern("住まゐ", "すまい"))
        assertEquals("植える", modern("植ゑる", "うえる"))
        assertEquals("思い出", modern("思ひ出", "おもいで"))
        assertEquals("言う", modern("言ふ", "ゆう"))
        assertEquals("遠おい", modern("遠ほい", "トオイ"))
        assertEquals("言い", modern("言ひ", "いい"))
        // Said the other way round, when the first reading has no old kana to find.
        assertEquals("思い出", modern("思ひ出", "おもひで", "おもいで"))
        // A modern spelling has none to name, ヶ and the particles は and へ included.
        assertNull(modern("思い出", "おもいで"))
        assertNull(modern("三ヶ月", "さんかげつ"))
        assertNull(modern("今日は", "こんにちわ"))
        assertNull(modern("都へ", "みやこえ"))
        // As written and said alike, a ひ stays: 日々 has none, and a reading that isn't the word's names nothing.
        assertNull(modern("ひとり", "ひとり"))
        assertNull(modern("思ひ出", "ゆく"))
        assertNull(modern("思ひ出", ""))
    }

    private fun modernKana(surface: String, vararg forms: String) = Furigana.modernKana(surface, forms.toList())

    @Test
    fun aWordInOldKanaAloneIsSpelledTodayByTheFormThatSaysItAlike() {
        // The dictionary form's reading, the way it's said, and the old kana joined to the one before it.
        assertEquals("いう", modernKana("いふ", "イウ"))
        assertEquals("まいる", modernKana("まゐる", "マイル"))
        assertEquals("ちょうちょう", modernKana("てふてふ", "チョウチョウ"))
        assertEquals("きょう", modernKana("けふ", "キョウ"))
        assertEquals("ぎょうぎ", modernKana("げふぎ", "ぎょうぎ"))
        assertEquals("いい", modernKana("いひ", "いい"))
        assertEquals("あうぎ", modernKana("あふぎ", "あうぎ"))
        assertEquals("まいり", modernKana("まゐり", "マイリ"))
        // The next form is tried when the first doesn't say it alike: ー for a long vowel, or the form of another word.
        assertEquals("いう", modernKana("いふ", "ユー", "イウ"))
        assertNull(modernKana("いふ", "ユー"))
        assertNull(modernKana("いひ", "イウ"))
        assertNull(modernKana("とこ", "トコロ"))
        assertNull(modernKana("ひとり", "ヒトリ"))
        // Only a word in hiragana with old kana in it has one.
        assertNull(modernKana("思ひ出", "オモイデ"))
        assertNull(modernKana("いう", "イウ"))
        assertNull(modernKana("いふ"))
        assertNull(modernKana("いふ", "イウエ"))
        assertNull(modernKana("いふう", "イウ"))
        // How IPADIC says it, with ー for an old kana said long: きのふ is said きのー.
        assertEquals("きのう", modernKana("きのふ", Furigana.saidAsSpelled("きのふ", "キノー")))
        assertEquals("いい", modernKana("いひ", Furigana.saidAsSpelled("いひ", "イー")))
        assertEquals("とおい", modernKana("とほい", Furigana.saidAsSpelled("とほい", "トーイ")))
        assertEquals("キノ", Furigana.saidAsSpelled("きのふ", "キノ"))
        assertEquals("アーフ", Furigana.saidAsSpelled("ああふ", "アーフ"))
        // Hiragana is ぁ to ゖ, both ends in.
        assertEquals(true, Furigana.inOldKana("ぁひゖ"))
        assertEquals(false, Furigana.inOldKana("ひ\u3097"))
        assertEquals(false, Furigana.inOldKana("\u3040ひ"))
        assertEquals(false, Furigana.inOldKana("あい"))
    }

    @Test
    fun aSmallKanaStaysInTheWordThatSaysIt() {
        val text = "かいしゃのけいひ"
        fun words() = Readings.words(text, Script.JAPANESE).map { it.text to it.lookup }
        val expected = listOf("かいしゃ" to "会社", "の" to "の", "けいひ" to "経費")
        assertEquals(listOf(expected, expected), listOf(words(), TestUniDic.reading { words() }))
        fun line() = Readings.of(listOf(text), Script.JAPANESE).single().typed
        assertEquals("kaisha no keihi", line())
        assertEquals("kaisha no keihi", TestUniDic.reading { line() })
    }

    @Test
    fun kanaWordsMissingFromOldKanaKeepTheirDictionaryLookups() {
        val cases = mapOf(
            "でんしゃでまち" to listOf("でんしゃ" to "電車", "で" to "で", "まち" to "まち"),
            "きょねんのゆめ" to listOf("きょねん" to "去年", "の" to "の", "ゆめ" to "ゆめ"),
            "しゅみはうた" to listOf("しゅみ" to "趣味", "は" to "は", "うた" to "うた"),
            "にっきをかく" to listOf("にっき" to "日記", "を" to "を", "かく" to "かく")
        )
        fun words() = cases.keys.map { line -> Readings.words(line, Script.JAPANESE).map { it.text to it.lookup } }
        val expected = cases.values.toList()
        assertEquals(listOf(expected, expected), listOf(words(), TestUniDic.reading { words() }))
    }

    @Test
    fun repeatedKanaWordsKeepTheirLookupsAcrossSearchWindows() {
        fun check() {
            val words = Readings.words("でんしゃででんしゃ", Script.JAPANESE)
            assertEquals(listOf("でんしゃ" to "電車", "で" to "で", "でんしゃ" to "電車"), words.map { it.text to it.lookup })
            val bridged = Readings.words("りゅうっっさくら りゅうっっさくら", Script.JAPANESE)
            assertEquals(listOf("りゅうっっ", "さくら", "りゅうっっ", "さくら"), bridged.map { it.text })
            assertEquals(listOf("りゅう", "さくら", "りゅう", "さくら"), bridged.map { it.lookup })
        }
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun searchVocabularyFindsTheLongestWordAndKeepsOldKanaPrecedence() {
        val empty = Readings.OldKana(emptyMap(), setOf("あ"))
        assertEquals(0, empty.longestSearch)
        val single = Readings.OldKana(mapOf("あ" to "亜"), setOf("あ"))
        assertEquals(1, single.longestSearch)
        val words = Readings.OldKana(mapOf("あい" to "愛"), setOf("あ"), mapOf("あいうえ" to "上", "あい" to "藍"))
        assertEquals(4, words.longestSearch)
        assertEquals("愛", words.search["あい"])
        // Each list's longest word, wherever it is in the list.
        val old = Readings.OldKana(mapOf("おもひで" to "思い出", "いふ" to "言う", "あはれ" to "哀れ"), setOf("さいふ", "ひ", "あいさつ"))
        assertEquals(4, old.longestToday)
        assertEquals(4, old.longest)
        assertEquals(0, empty.longestToday)
        assertEquals(1, empty.longest)
    }

    @Test
    fun adjectiveCandidatesMustCrossTheTokenBoundary() {
        val vocabulary = Readings.OldKana(
            emptyMap(), setOf("あ"), mapOf("あいうえ" to "亜"),
            mapOf("あほ" to listOf("阿呆"), "あり" to listOf("有り"))
        )
        val tokenizer = SmallKanaTokenizer { vocabulary }
        val plain = Tokenizer.Builder().build()
        assertEquals(0..1, tokenizer.crossingFor("あほな", plain.tokenize("あほな"), 1))
        assertNull(tokenizer.crossingFor("ありな", plain.tokenize("ありな"), 1))
    }

    @Test
    fun aKanaWordMayStartAtTheBeginningOfAnInflectedDictionaryToken() {
        fun words() = Readings.words("そのきっさき", Script.JAPANESE).map { it.text }
        assertEquals(listOf("その", "きっさき"), words())
        assertEquals(listOf("その", "きっさき"), TestUniDic.reading { words() })
    }

    @Test
    fun aSingleKnownKanjiWordKeepsItsDictionaryReading() {
        val previous = Readings.listed
        try {
            Readings.listed = mapOf("東京" to "みやこ")
            assertEquals("とうきょう", Readings.of(listOf("東京"), Script.JAPANESE).single().reading)
            assertEquals("とうきょう", TestUniDic.reading { Readings.of(listOf("東京"), Script.JAPANESE).single().reading })
        } finally {
            Readings.listed = previous
        }
    }

    @Test
    fun aListedSuffixKeepsTheWordBeforeIt() {
        val previous = Readings.listed
        try {
            // A fake listing makes the two dictionary pieces 夢 and 的 one suffix.
            Readings.listed = mapOf("夢的" to "むてき")
            val words = Readings.words("人生夢的", Script.JAPANESE)
            assertEquals(listOf("人生夢的"), words.map { it.text })
            assertEquals(listOf(Reader.IPADIC, Reader.JMDICT), words.single().by)
        } finally {
            Readings.listed = previous
        }
    }

    @Test
    fun kanaWordsStayWholeBeforeIpadicsSmallTsuWords() {
        val cases = mapOf(
            "いえはいっしょ" to listOf("いえ", "は", "いっしょ"),
            "いえはずっと" to listOf("いえ", "は", "ずっと"),
            "きみってだれ" to listOf("きみ", "って", "だれ")
        )
        fun words() = cases.keys.map { line -> Readings.words(line, Script.JAPANESE).map { it.text } }
        val expected = cases.values.toList()
        assertEquals(listOf(expected, expected), listOf(words(), TestUniDic.reading { words() }))
    }

    @Test
    fun aSmallTsuWordCannotCutACommonWordDuringSearch() {
        val tokenizer = SmallKanaTokenizer { Readings.oldKana }
        val split = tokenizer.searched("はずっと", 0)
        assertEquals(listOf("は", "ずっと"), split?.map { it.surface })
        val particle = tokenizer.searched("きみってだれ", 0)
        assertEquals(listOf("きみ", "って", "だれ"), particle?.map { it.surface })
    }

    @Test
    fun knownSmallTsuParticlesStayWholeWhenAListedWordCrossesThem() {
        val vocabulary = Readings.OldKana(emptyMap(), setOf("あ"), mapOf("あ" to "亜", "れって" to "列島", "ずっ" to "ずっ", "ずっと" to "ずっと"))
        val tokenizer = SmallKanaTokenizer { vocabulary }
        val plain = com.atilika.kuromoji.ipadic.Tokenizer.Builder().build()
        val particle = "それってこと"
        val particleTokens = plain.tokenize(particle)
        assertEquals(listOf("それ", "って", "こと"), particleTokens.map { it.surface })
        assertNull(tokenizer.crossingFor(particle, particleTokens, 1))
        val word = "いえはずっと"
        val wordTokens = plain.tokenize(word)
        assertEquals(3..5, tokenizer.crossingFor(word, wordTokens, 2))
    }

    @Test
    fun crossingWordsReachTheStartAndEndOfTheirKanaRun() {
        val vocabulary = Readings.OldKana(emptyMap(), setOf("あ"), mapOf("いゃ" to "いゃ", "あいっえお" to "あいっえお"))
        val tokenizer = SmallKanaTokenizer { vocabulary }
        val plain = com.atilika.kuromoji.ipadic.Tokenizer.Builder().build()
        fun crossing(text: String, at: Int): IntRange? {
            val tokens = plain.tokenize(text)
            val index = tokens.indexOfFirst { it.position == at }
            assertTrue("$text has no token at $at", index >= 0)
            return tokenizer.crossingFor(text, tokens, index)
        }
        assertEquals(0..1, crossing("いゃ", 1))
        assertEquals(0..4, crossing("あいっえお", 1))
        assertEquals(0..4, crossing("あいっえお", 4))
        assertEquals(1..5, crossing("漢あいっえお", 2))
        assertNull(crossing("あいっえあか", 3))
        // A listed word longer than what is left of the line crosses nothing there, and nothing reads past the line's end.
        val short = "あいっえ"
        val tokens = plain.tokenize(short)
        assertTrue(tokens.map { it.surface }.toString(), tokens.size > 1)
        for (index in 1 until tokens.size) assertNull(tokenizer.crossingFor(short, tokens, index))
    }

    @Test
    fun crossingWordsStopAtTheStartOfTheirKanaRun() {
        val vocabulary = Readings.OldKana(emptyMap(), setOf("あ"), mapOf("漢あい" to "漢あい"))
        val tokenizer = SmallKanaTokenizer { vocabulary }
        val text = "漢あいっえお"
        val tokens = Tokenizer.Builder().build().tokenize(text)
        val index = tokens.indexOfFirst { it.position == 2 }
        assertTrue("$text has no token at 2", index >= 0)
        // The kanji at 0 ends the kana run before index 2, so the scan stops at 1 and does not match 漢あい.
        assertNull(tokenizer.crossingFor(text, tokens, index))
    }

    @Test
    fun searchWindowCoversExactlyTheTokensACrossingWordNeeds() {
        val text = "いえはずっと"
        val tokens = com.atilika.kuromoji.ipadic.Tokenizer.Builder().build().tokenize(text)
        assertEquals(listOf("いえ", "はず", "っと"), tokens.map { it.surface })
        val tokenizer = SmallKanaTokenizer { Readings.oldKana }
        // A crossing ending in the next token needs it, but one ending at the boundary does not.
        assertEquals(0 to 2, tokenizer.searchWindow(text, tokens, 1, 0, 1..4))
        assertEquals(0 to 1, tokenizer.searchWindow(text, tokens, 1, 0, 1..3))
        // A word beginning inside the preceding token needs it; one beginning at its boundary does not.
        assertEquals(0 to 2, tokenizer.searchWindow(text, tokens, 2, 0, 0..4))
        assertEquals(1 to 2, tokenizer.searchWindow(text, tokens, 2, 0, 2..4))
        assertEquals(1 to 2, tokenizer.searchWindow(text, tokens, 2, 0, null))
    }

    @Test
    fun aKnownWordThatReachesTheEndOfItsSmallKanaGetsNoMadeUpWordBesideIt() {
        val tokenizer = SmallKanaTokenizer { Readings.oldKana }
        // IPADIC has きゃ, said short for ければ: no unknown word of the same letters is made up to say the ゃ with the き.
        val alone = tokenizer.searched("きゃ", 0).orEmpty()
        assertEquals(listOf("きゃ" to true), alone.map { it.surface to it.isKnown })
        // A made-up きゃ would end where IPADIC's does, and lead the search to a word that it has not.
        assertEquals(listOf("りゃ", "う", "た"), tokenizer.searched("りゃうた", 0)?.map { it.surface })
    }

    @Test
    fun smallVowelsThatOnlyDrawOutAWordKeepKuromojisSplit() {
        val tokenizer = SmallKanaTokenizer { Readings.oldKana }
        val plain = Tokenizer.Builder().build()
        // ぇぁ draws out the ね, so no word there starts wrong, and Kuromoji's own split stands.
        for (line in listOf("ねぇぁ", "ねぇぁぁー", "わたしねぇぁ")) {
            assertEquals(line, plain.tokenize(line).map { it.surface }, tokenizer.tokenize(line).map { it.surface })
        }
        assertEquals(listOf("ね", "ぇぁ"), tokenizer.tokenize("ねぇぁ").map { it.surface })
    }

    @Test
    fun aDrawingOutSmallVowelFollowedByAnotherSmallKanaIsStillBlocked() {
        val tokenizer = SmallKanaTokenizer { Readings.oldKana }
        // ェ and the ぇ before it draw out, but ャ does not: ェャ is still a wrong start.
        assertNull(tokenizer.searched("ぇぇェャ", 0))
    }

    @Test
    fun consecutiveKanaSearchWindowsKeepTheirText() {
        val line = "もっともっともっと"
        fun check() = assertEquals(List(3) { "もっと" to "もっと" }, Readings.words(line, Script.JAPANESE).map { it.text to it.lookup })
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun retryDoesNotLeakBetweenSearchesOrAcrossOneLine() {
        val tokenizer = SmallKanaTokenizer { Readings.oldKana }
        fun signature(tokens: List<com.atilika.kuromoji.ipadic.Token>?) =
            tokens?.map { listOf(it.surface, it.reading, it.baseForm, it.position.toString(), it.allFeatures) }
        val first = "りゅうっっさくら"
        val second = "きゅうッりい"
        val retry = checkNotNull(tokenizer.searched(first, 0))
        assertEquals(listOf("りゅうっっ", "さくら"), retry.map { it.surface })
        assertEquals(listOf(0, 5), retry.map { it.position })
        assertEquals(signature(SmallKanaTokenizer { Readings.oldKana }.searched(second, 0)), signature(tokenizer.searched(second, 0)))
        for (text in listOf(first, second, "にっき", "あ りょこう", "あ りゅうっっさくら")) {
            val atZero = checkNotNull(tokenizer.searched(text, 0))
            val atEleven = checkNotNull(tokenizer.searched(text, 11))
            assertEquals(text, atZero.map { it.position + 11 }, atEleven.map { it.position })
            assertEquals(text, atZero.map { it.surface to it.allFeatures }, atEleven.map { it.surface to it.allFeatures })
        }
        val offered = checkNotNull(tokenizer.searched("あ りょこう", 0)).filterIsInstance<SmallKanaTokenizer.JmdictToken>().single()
        assertEquals(2, offered.position)
        assertEquals(Tokenizer().tokenize("旅行").single().allFeatures, offered.allFeatures)
        assertTrue(checkNotNull(tokenizer.searched("あ りゅうっっさくら", 0)).any { it is SmallKanaTokenizer.BridgedToken && it.position > 0 })
        val line = "$first $second"
        assertEquals(signature(SmallKanaTokenizer { Readings.oldKana }.tokenize(line)), signature(tokenizer.tokenize(line)))
        fun checkWords() = Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
        val expected = listOf("りゅうっっ" to "りゅう", "さくら" to "さくら", "きゅうッり" to "きゅう", "い" to "い")
        assertEquals(expected, checkWords())
        assertEquals(expected, TestUniDic.reading { checkWords() })
    }

    @Test
    fun anUnreachableSearchKeepsTheOriginalTokens() {
        val tokenizer = SmallKanaTokenizer { Readings.oldKana }
        val line = "あぁゃ"
        assertNull(tokenizer.searched(line, 0))
        fun signature(tokens: List<com.atilika.kuromoji.ipadic.Token>) = tokens.map { Triple(it.surface, it.reading, it.position) }
        val plain = com.atilika.kuromoji.ipadic.Tokenizer.Builder().build().tokenize(line)
        assertEquals(signature(plain), signature(tokenizer.tokenize(line)))
        fun checkReading() {
            val reading = Readings.of(listOf(line), Script.JAPANESE).single()
            assertEquals("あぁゃ", reading.reading)
            assertEquals("a aya", reading.romanized)
        }
        checkReading()
        TestUniDic.reading { checkReading() }
    }

    @Test
    fun aKanaCandidateWithTheWrongWrittenReadingIsNotOffered() {
        val vocabulary = Readings.OldKana(emptyMap(), setOf("あ"), mapOf("りょこう" to "東京", "にっき" to "東京"))
        val tokenizer = SmallKanaTokenizer { vocabulary }
        for (text in listOf("りょこう", "にっき", "あ りょこう", "あ にっき")) {
            val actual = checkNotNull(tokenizer.searched(text, 0))
            assertTrue(text, actual.none { it is SmallKanaTokenizer.JmdictToken })
        }
    }

    @Test
    fun aRetrySelectsTheDictionaryPathFromTheStartOfTheLine() {
        val tokens = checkNotNull(SmallKanaTokenizer { Readings.oldKana }.searched("きょうっっさくら", 0))
        assertEquals(listOf("きょうっっ", "さくら"), tokens.map { it.surface })
        assertEquals(listOf(0, 5), tokens.map { it.position })
        assertEquals("副詞可能", tokens.first().partOfSpeechLevel2)
    }

    @Test
    fun aCommonKanaWordDoesNotSplitAnInflectedVerb() {
        fun check() = assertEquals("shimatchaeba", Readings.of(listOf("しまっちゃえば"), Script.JAPANESE).single().romanized)
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun dictionaryWordsKeepTheirReadingsAlone() {
        val cases = mapOf(
            "薄化粧" to "うすげしょう", "丸印" to "まるじるし", "一口" to "ひとくち", "丸印の" to "まるじるしの"
        )
        fun readings() = Readings.of(cases.keys.toList(), Script.JAPANESE).map { it.reading }
        val expected = cases.values.toList()
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
    }

    @Test
    fun aMarkAfterANounAndAMouthfulReadAsTheAuditedLyricLinesSingThem() {
        // 印 after a noun is じるし, as in 矢印, but a word JMdict lists keeps its reading whole; 一口 is ひとくち.
        fun check() {
            assertEquals("ひのまるじるしのにりんしゃころがし", Readings.of(listOf("日の丸印の二輪車転がし"), Script.JAPANESE).single().reading)
            assertEquals("ひとくち", Readings.words("一口だけで fall in love", Script.JAPANESE).first().reading)
            assertEquals(listOf("hinomaru jirushi", "marujirushi", "hitokuchi dake de"),
                Readings.of(listOf("日の丸印", "丸印", "一口だけで"), Script.JAPANESE).map { it.romanized })
            assertEquals(listOf("丸印"), Readings.words("丸印", Script.JAPANESE).map { it.text })
            // After katakana too, a small one or a long mark at its end; after kana, a number or a particle, it's a mark of its own.
            assertEquals(listOf("haato jirushi", "sofa jirushi", "koohii jirushi", "maru shirushi", "san shirushi", "haato no shirushi"),
                Readings.of(listOf("ハート印", "ソファ印", "コーヒー印", "まる印", "三印", "ハートの印"), Script.JAPANESE).map { it.romanized })
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun thinMakeupKeepsItsReadingInAShortSentence() {
        fun check() = assertEquals("うすげしょうをして", Readings.of(listOf("薄化粧をして"), Script.JAPANESE).single().reading)
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun unreadSingleKanjiVerbsUseTheirUnambiguousDictionaryReading() {
        val cases = mapOf("奔る" to "はしる", "溢るる" to "あふるる")
        fun readings() = Readings.of(cases.keys.toList(), Script.JAPANESE).map { it.reading }
        val expected = cases.values.toList()
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
        fun lookups() = cases.keys.map { line -> Readings.words(line, Script.JAPANESE).map { it.lookup } }
        val expectedLookups = cases.keys.map { listOf(it) }
        assertEquals(listOf(expectedLookups, expectedLookups), listOf(lookups(), TestUniDic.reading { lookups() }))
        assertEquals(listOf(Reader.JMDICT), Readings.words("奔る", Script.JAPANESE).single().by)
        fun afterNoun() = Readings.words("奴隷奔る", Script.JAPANESE).map { it.text to it.lookup }
        val separate = listOf("奴隷" to "奴隷", "奔る" to "奔る")
        assertEquals(separate, afterNoun())
        assertEquals(separate, TestUniDic.reading { afterNoun() })
        val inContext = mapOf("奔る奴隷" to "はしるどれい", "溢るる涙" to "あふるるなみだ")
        fun contextualReadings() = Readings.of(inContext.keys.toList(), Script.JAPANESE).map { it.reading }
        val contextualExpected = inContext.values.toList()
        assertEquals(listOf(contextualExpected, contextualExpected), listOf(contextualReadings(), TestUniDic.reading { contextualReadings() }))
    }

    @Test
    fun aKnownSingleKanjiVerbKeepsThePhoneDictionaryReading() {
        val previous = Readings.listed
        try {
            Readings.listed = mapOf("走る" to "にげる")
            assertEquals("はしる", Readings.of(listOf("走る"), Script.JAPANESE).single().reading)
            assertEquals("はしる", TestUniDic.reading { Readings.of(listOf("走る"), Script.JAPANESE).single().reading })
        } finally {
            Readings.listed = previous
        }
    }

    @Test
    fun anUnreadRuFormDoesNotJoinAFollowingVerb() {
        fun reading() = Readings.of(listOf("溺れ死にそう"), Script.JAPANESE).single().reading
        assertEquals("おぼれしにそう", reading())
        assertEquals("おぼれしにそう", TestUniDic.reading { reading() })
    }

    @Test
    fun aNounReadWithTheKanaWrittenAfterItReadsThemOnce() {
        // IPADIC reads 溺れ死 as おぼれじに and 番付 as ばんづけ, then the に and け written after them again: they end the word
        // JMdict lists, 溺れ死に おぼれじに. Before する or a particle it's still that noun.
        val cases = mapOf("溺れ死に" to "おぼれじに", "番付け" to "ばんづけ", "言伝ては" to "ことづては", "溺れ死にする" to "おぼれじにする")
        fun readings() = Readings.of(cases.keys.toList(), Script.JAPANESE).map { it.reading }
        val expected = cases.values.toList()
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
        fun words() = Readings.words("溺れ死には", Script.JAPANESE).map { Triple(it.text, it.reading, it.lookup) }
        val split = listOf(Triple("溺れ死に", "おぼれじに", "溺れ死に"), Triple("は", null, "は"))
        assertEquals(listOf(split, split), listOf(words(), TestUniDic.reading { words() }))
    }

    @Test
    fun anOldKanjiBeforeShiteIsReadAsItsNewForm() {
        // 戀して is 恋して, the verb: its stem is read in the new form the dictionary knows, not left as IPADIC's unknown 戀.
        val cases = mapOf(
            "不器用に戀して居た事。" to "ぶきようにこいしていたこと。", "戀して" to "こいして", "戀しい" to "こいしい",
            "愛して" to "あいして", "楽して" to "らくして"
        )
        fun readings() = Readings.of(cases.keys.toList(), Script.JAPANESE).map { it.reading }
        val expected = cases.values.toList()
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
        fun parts() = Readings.of(listOf("戀して"), Script.JAPANESE).single().parts
        val ruby = listOf(Ruby("戀", "こい"), Ruby("して"))
        assertEquals(listOf(ruby, ruby), listOf(parts(), TestUniDic.reading { parts() }))
        assertEquals('桜', Readings.NEW_FORMS['櫻'])
    }

    @Test
    fun aCompoundVerbBeforeTaiOrMasuIsTwoVerbs() {
        // No particle comes before たい or ます, so IPADIC's noun 溺れ死 and particle に are the verbs 溺れ and 死に, as before そう.
        val cases = mapOf("溺れ死にたい" to "おぼれしにたい", "溺れ死にます" to "おぼれしにます", "溺れ死にそう" to "おぼれしにそう")
        fun readings() = Readings.of(cases.keys.toList(), Script.JAPANESE).map { it.reading }
        val expected = cases.values.toList()
        assertEquals(listOf(expected, expected), listOf(readings(), TestUniDic.reading { readings() }))
        // たい takes a verb's stem: IPADIC's 繰上 and る don't make 繰 and 上る there, whose る is no stem.
        assertEquals("くりがみるたい", Readings.of(listOf("繰上るたい"), Script.JAPANESE).single().reading)
    }

    @Test
    fun noWordOfALineInKanaStartsOnASmallKana() {
        // IPADIC alone splits each of these before a small kana: じ and ゅぎょう, し and ゅくだい, に and っ and き.
        val lines = mapOf(
            "あのじゅぎょう" to listOf("あの" to "あの", "じゅぎょう" to "授業"),
            "しゅくだいをともだち" to listOf("しゅくだい" to "宿題", "を" to "を", "ともだち" to "ともだち"),
            "きょうしつのせんせい" to listOf("きょうしつ" to "教室", "の" to "の", "せんせい" to "せんせい"),
            "いしゃのけいひ" to listOf("いしゃ" to "いしゃ", "の" to "の", "けいひ" to "経費"),
            "にっきをかく" to listOf("にっき" to "日記", "を" to "を", "かく" to "かく"),
        )
        for ((line, expected) in lines) assertEquals(line, expected, Readings.words(line, Script.JAPANESE).map { it.text to it.lookup })
        // A word JMdict has in kanji is read so, as IPADIC reads the kanji.
        assertEquals(listOf(Reader.JMDICT), Readings.words("あのじゅぎょう", Script.JAPANESE).last().by)
        for (line in lines.keys + listOf("これじゃひとりぼっち", "うっせぇうっせぇうっせぇわ", "クソだりぃな", "きょねんのゆめ", "まばたきみたいないっしゅん")) {
            for (words in listOf(Readings.words(line, Script.JAPANESE), TestUniDic.reading { Readings.words(line, Script.JAPANESE) })) {
                assertTrue("$line: $words", words.none { it.text.first() in "ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮ" })
            }
        }
    }

    @Test
    fun aSmallVowelDrawsOutTheWordBeforeIt() {
        // Each word as IPADIC splits it, with the small vowels after it that draw it out: looked up as it is.
        val lines = mapOf(
            "ありがとぉ" to listOf("ありがとぉ" to "ありがと"),
            "おねがいぃ" to listOf("おねがいぃ" to "おねがい"),
            "だめぇ" to listOf("だめぇ" to "だめ"),
            "ほんとぉ" to listOf("ほんとぉ" to "ほんと"),
            "しらないぃ" to listOf("しらないぃ" to "しる"),
            "きみがすきぃ" to listOf("きみ" to "きみ", "が" to "が", "すきぃ" to "すく"),
            "まってよぉぉ" to listOf("まって" to "まつ", "よぉぉ" to "よ"),
            "ズットォ" to listOf("ズットォ" to "ズットォ"),
            // A small vowel that spells a long vowel draws it out too: ありがとぅ is ありがとう, not ありが and とぅ.
            "ありがとぅ" to listOf("ありがとぅ" to "ありがとう"),
        )
        for ((line, expected) in lines) assertEquals(line, expected, Readings.words(line, Script.JAPANESE).map { it.text to it.lookup })
        for (line in lines.keys + listOf("やだぁ", "すきすきすきぃ", "あいたいよぉ")) {
            for (words in listOf(Readings.words(line, Script.JAPANESE), TestUniDic.reading { Readings.words(line, Script.JAPANESE) })) {
                assertTrue("$line: $words", words.none { it.text.first() in "ぁぃぅぇぉァィゥェォ" })
                assertTrue("$line: $words", words.none { it.by == listOf(Reader.JMDICT) })
            }
        }
        assertEquals("arigatoo", Readings.of(listOf("ありがとぉ"), Script.JAPANESE).single().typed)
        assertEquals("arigatou", Readings.of(listOf("ありがとぅ"), Script.JAPANESE).single().typed)
        // No word JMdict has in kanji is offered before a small vowel it may go on in: ちょうだぃ is no 長打.
        assertTrue(Readings.words("ちょうだぃ", Script.JAPANESE).none { it.lookup == "長打" })
        // おう and えい spelled small, and a vowel after ー, which draws out the kana before it too, stay with their word.
        val longVowels = mapOf("せんせぃ" to listOf("せんせぃ"), "くださぃ" to listOf("くださぃ"), "ねーぇ" to listOf("ねーぇ"), "すごーぃ" to listOf("すごーぃ"))
        for ((line, expected) in longVowels) {
            assertEquals(line, expected, Readings.words(line, Script.JAPANESE).map { it.text })
            assertEquals(line, expected, TestUniDic.reading { Readings.words(line, Script.JAPANESE).map { it.text } })
        }
        // A small vowel that makes a sound with the kana before, ぃ in でぃ and ぇ in ふぇ, is said with it, not drawn out.
        for (line in listOf("めでぃあ", "かふぇてらす")) {
            val words = Readings.words(line, Script.JAPANESE).map { it.text }
            assertTrue("$line: $words", words.any { "でぃ" in it || "ふぇ" in it })
        }
        assertEquals("（risei adiosu）", Readings.of(listOf("（理性アディオス）"), Script.JAPANESE).single().typed)
    }

    @Test
    fun aWordThatEndsOnASmallTsuRunsIntoTheNextInRomaji() {
        fun typed(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().typed
        assertEquals("isshun no yume", typed("いっしゅんのゆめ"))
        assertEquals("zukkyun", typed("ずっきゅん"))
    }

    @Test
    fun aSmallTsuDoublesOnlyAConsonantRightAfterIt() {
        // Not across the line's own space, nor before a vowel: there it only cuts the word short. ッ as っ.
        val lines = mapOf(
            "あっ あっ" to "a a", "あっあっ" to "a a", "きゃっ きゃっ" to "kya kya", "きゃっきゃっ" to "kyakkya",
            "がっ ちゃ" to "ga cha", "ヤッ た" to "ya ta", "ヤッた" to "yatta",
            "あっ1,234円" to "a 1,234en",
        )
        for ((line, typed) in lines) {
            assertEquals(line, typed, Readings.of(listOf(line), Script.JAPANESE).single().typed)
            assertEquals(line, typed, TestUniDic.reading { Readings.of(listOf(line), Script.JAPANESE).single().typed })
        }
    }

    @Test
    fun hiraganaToAndDoWithASmallUAreASoundBeforeMoreKanaAndDrawOutAtTheEnd() {
        // (said, typed): とぅ is tu before more kana, as トゥ is, and draws と out at the end of a word, ありがとう.
        val lines = mapOf(
            "とぅないと" to ("tu naito" to "tu naito"),
            "どぅびどぅば" to ("du biduba" to "du biduba"),
            "うとぅ" to ("utoo" to "utou"),
            "ありがとぅ" to ("arigatoo" to "arigatou"),
            "ありがとぅ！" to ("arigatoo！" to "arigatou！"),
        )
        fun read(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().let { it.romanized to it.typed }
        for ((line, romaji) in lines) {
            assertEquals(line, romaji, read(line))
            assertEquals(line, romaji, TestUniDic.reading { read(line) })
        }
        val sound = "とぅるるる"
        assertEquals(sound, "tu", read(sound).second.take(2))
        assertEquals(sound, "tu", TestUniDic.reading { read(sound).second.take(2) })
    }

    @Test
    fun katakanaToAndDoWithASmallUAreSoundsWhereverTheyAre() {
        for (words in listOf(Readings.words("アリガトゥ", Script.JAPANESE), TestUniDic.reading { Readings.words("アリガトゥ", Script.JAPANESE) })) {
            assertEquals(listOf("アリガトゥ" to "アリガトゥ"), words.map { it.text to it.lookup })
        }
        assertEquals("arigatu", Readings.of(listOf("アリガトゥ"), Script.JAPANESE).single().typed)
        assertEquals("ari ga tu", Readings.of(listOf("ありがトゥ"), Script.JAPANESE).single().typed)
    }

    @Test
    fun aWordSmallVowelsDrawOutIsTheWordTheySpellFullSize() {
        val lines = mapOf(
            "せんせぃ" to listOf("せんせぃ" to "せんせい"),
            "くださぃ" to listOf("くださぃ" to "くださる"),
            "おはよぅ" to listOf("おはよぅ" to "おはよう"),
            "だよぅ" to listOf("だ" to "だ", "よぅ" to "よう"),
            "かわぃぃ" to listOf("かわぃぃ" to "かわいい"),
            // Not a word read right before, ない, split for another: しらな and いい.
            "しらないぃ" to listOf("しらないぃ" to "しる"),
            // A small ぇ after the い row is a sound: ひぇー is a cry, not ひる.
            "ひぇー" to listOf("ひぇー" to "ひぇ"),
            "きぇー" to listOf("きぇー" to "きぇ"),
        )
        fun words(line: String) = Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
        for ((line, expected) in lines) {
            assertEquals(line, expected, words(line))
            assertEquals(line, expected, TestUniDic.reading { words(line) })
        }
        assertEquals("pyen", Readings.of(listOf("ぴぇん"), Script.JAPANESE).single().typed)
        // ずっとう is no one word, so ずっと keeps its reading, drawn out, with the ぅ that would make とぅ a sound full size.
        assertEquals(listOf("ずっとぅ" to "ずっと"), words("ずっとぅ"))
        assertEquals("zuttou", Readings.of(listOf("ずっとぅ"), Script.JAPANESE).single().typed)
    }

    @Test
    fun aWordDrawnOutStaysOneBeforeMoreKanaAndAParticleDrawnOutIsNoCall() {
        val lines = mapOf(
            // A word the dictionary has ends on the と, so the ぅ draws it out, more kana after it or not.
            "ありがとぅね" to listOf("ありがとぅ" to "ありがとう", "ね" to "ね"),
            "ありがとぅございます" to listOf("ありがとぅ" to "ありがとう", "ございます" to "ござる"),
            "ずっとぅいっしょ" to listOf("ずっとぅ" to "ずっと", "いっしょ" to "いっしょ"),
            // A particle drawn out is still one, not よお the call; ねえ is a particle too.
            "そうだよぉ" to listOf("そうだ" to "そう", "よぉ" to "よ"),
            "そうだねぇ" to listOf("そうだ" to "そう", "ねぇ" to "ねえ"),
            "かわぃぃよぉ" to listOf("かわぃぃ" to "かわいい", "よぉ" to "よ"),
            // No particle starts a line: there it's the call.
            "よぉ、元気？" to listOf("よぉ" to "よお", "元気" to "元気"),
            // IPADIC takes the も for a particle, but drawn out it's もう.
            "もぅいいよ" to listOf("もぅ" to "もう", "いい" to "いい", "よ" to "よ"),
        )
        fun words(line: String) = Readings.words(line, Script.JAPANESE).map { it.text to it.lookup }
        for ((line, expected) in lines) {
            assertEquals(line, expected, words(line))
            assertEquals(line, expected, TestUniDic.reading { words(line) })
        }
        fun typed(line: String) = Readings.of(listOf(line), Script.JAPANESE).single().typed
        assertEquals("arigatou ne", typed("ありがとぅね"))
        assertEquals("zuttou issho", typed("ずっとぅいっしょ"))
        // No word ends on a と that starts the line, so there it's a sound.
        assertEquals("tu naito", typed("とぅないと"))
        // Ending the line, no kana is said after it: drawn out, a word the dictionary has before it or not.
        assertEquals("minna tou", typed("みんなとぅ"))
        // A word of two kana ends on the と too.
        assertEquals("hitou ga", typed("ひとぅが"))
        // But not the start of one alone: そと starts words the dictionary has, and isn't one of them, so とぅ is tu.
        assertEquals("so tu nai", typed("そとぅない"))
    }

    @Test
    fun aDrawnOutYoAfterATeFormIsStillTheEndingParticle() {
        for ((line, verb) in mapOf("まって" to "まつ", "待って" to "待つ", "あそんで" to "あそぶ", "見て" to "見る")) {
            for (vowels in listOf("ぉ", "ぉぉ")) {
                val text = line + "よ" + vowels
                fun words() = Readings.words(text, Script.JAPANESE).map { it.text to it.lookup }
                val expected = listOf(line to verb, "よ$vowels" to "よ")
                assertEquals(text, expected, words())
                assertEquals(text, expected, TestUniDic.reading { words() })
                for (word in listOf(Readings.words(text, Script.JAPANESE).last(), TestUniDic.reading { Readings.words(text, Script.JAPANESE).last() })) {
                    assertNull(text, word.reading)
                    assertEquals(text, "yo" + "o".repeat(vowels.length), word.romanized)
                    assertEquals(text, word.romanized, word.typed)
                    assertEquals(text, listOf(Reader.RULES), word.by)
                }
            }
        }
        // The call alone and a different ending after the connective keep their own dictionary forms.
        for ((text, lookup) in mapOf("よぉ" to "よお", "元気？よぉ" to "よお", "まってねぇ" to "ねぇ", "まっておねがいぃ" to "おねがい")) {
            assertEquals(text, lookup, Readings.words(text, Script.JAPANESE).last().lookup)
            assertEquals(text, lookup, TestUniDic.reading { Readings.words(text, Script.JAPANESE).last().lookup })
        }
    }

    @Test
    fun aSmallKanaBeforeASmallVowelStillStartsNoWord() {
        val words = Readings.words("でしょぅ", Script.JAPANESE).map { it.text }
        assertTrue("$words", words.none { it.first() in "ぁぃぅぇぉっゃゅょゎ" })
    }

    @Test
    fun aStraySmallKanaGoesWithTheKanaBeforeIt() {
        fun words(line: String) = Readings.words(line, Script.JAPANESE).map { it.text }
        assertEquals(listOf("ちいさ", "なゃ"), words("ちいさなゃ"))
    }

    @Test
    fun aSmallTsuGoesWithTheKanaItDoublesAndTheSmallKanaSaidWithThat() {
        val lines = mapOf(
            "ちゅっちゅ" to "chutchu", "きゃっきゃっ" to "kyakkya", "しゃっしゃっ" to "shassha", "にっきにっき" to "nikki nikki",
            // With no kana after it to double, っ cuts the word before short, and goes with it.
            "きゃっ" to "kya", "かいしゃっ" to "kaisha", "ちょっ！" to "cho！", "すごーっ" to "sugoo",
        )
        for ((line, typed) in lines) {
            val words = Readings.words(line, Script.JAPANESE).map { it.text }
            assertTrue("$line: $words", words.none { it.first() in "ぁぃぅぇぉっゃゅょゎ" })
            assertEquals(line, typed, Readings.of(listOf(line), Script.JAPANESE).single().typed)
        }
        assertEquals(listOf("かいしゃっ"), Readings.words("かいしゃっ！", Script.JAPANESE).map { it.text })
        // Before a word that starts wrong, a word IPADIC starts on っ is searched again with the word before it, so the
        // search knows what kana that っ follows; but never with a word already searched again, にっき in にっきっしょゃ.
        for (line in listOf("まってっゃ", "きみってゃん", "にっきっしょゃ")) {
            val words = Readings.words(line, Script.JAPANESE).map { it.text }
            assertTrue("$line: $words", words.none { it.first() in "ぁぃぅぇぉっゃゅょゎ" })
        }
    }

    @Test
    fun aWordBeforeSmallTsuLeavesAWayThrough() = checkWordBeforeSmallTsu()

    @Test
    fun aWordBeforeSmallTsuLeavesAWayThroughWithUniDic() = TestUniDic.reading { checkWordBeforeSmallTsu() }

    @Test
    fun consecutiveSmallTsuAndKatakanaSmallTsuKeepTheirWords() = checkConsecutiveSmallTsu()

    @Test
    fun consecutiveSmallTsuAndKatakanaSmallTsuKeepTheirWordsWithUniDic() = TestUniDic.reading { checkConsecutiveSmallTsu() }

    @Test
    fun smallTsuBridgeAndLongVowelsReadTogether() {
        val line = "りゅうっっさくら ぱーてぃー"
        fun check() {
            val reading = Readings.of(listOf(line), Script.JAPANESE).single()
            assertEquals(line, "ryuussakura paatii", reading.romanized)
            assertEquals(line, "りゅうっっさくら ぱーてぃー", reading.reading)
            val bridges = SmallKanaTokenizer { Readings.oldKana }.tokenize(line).filterIsInstance<SmallKanaTokenizer.BridgedToken>()
            assertEquals(line, listOf("りゅうっっ"), bridges.map { it.surface })
        }
        check()
        TestUniDic.reading { check() }
    }

    private fun checkConsecutiveSmallTsu() {
        for (line in listOf("りゅうっっさくら", "りゅうっッさくら", "りゅうッっッさくら")) {
            assertEquals(line, "ryuussakura", Readings.of(listOf(line), Script.JAPANESE).single().romanized)
            assertEquals(line, listOf("りゅう", "さくら"), Readings.words(line, Script.JAPANESE).map { it.lookup })
        }
    }

    private fun assertSmallTsuReading(line: String, expected: String) {
        fun check() = assertEquals(line, expected, Readings.of(listOf(line), Script.JAPANESE).single().reading)
        check()
        TestUniDic.reading { check() }
    }

    private fun assertSmallTsuWords(line: String, expected: List<String>) {
        fun check() = assertEquals(line, expected, Readings.words(line, Script.JAPANESE).map { it.text })
        check()
        TestUniDic.reading { check() }
    }

    @Test fun smallTsuRunReading() = assertSmallTsuReading("りゅうっっさくら", "りゅうっっさくら")
    @Test fun smallTsuRunWords() = assertSmallTsuWords("りゅうっっさくら", listOf("りゅうっっ", "さくら"))
    @Test fun mixedSmallTsuRunReading() = assertSmallTsuReading("りゅうっッさくら", "りゅうっっさくら")
    @Test fun mixedSmallTsuRunWords() = assertSmallTsuWords("りゅうっッさくら", listOf("りゅうっッ", "さくら"))
    @Test fun smallTsuRunAtStartReading() = assertSmallTsuReading("っっさくら", "っっさくら")
    @Test fun smallTsuRunAtStartWords() = assertSmallTsuWords("っっさくら", listOf("っっさ", "くら"))
    @Test fun smallTsuRunAtEndReading() = assertSmallTsuReading("りゅうっっ", "りゅうっっ")
    @Test fun smallTsuRunAtEndWords() = assertSmallTsuWords("りゅうっっ", listOf("りゅうっっ"))
    @Test fun smallTsuRunBeforeKanjiReading() = assertSmallTsuReading("りゅうっっ桜", "りゅうっっさくら")
    @Test fun smallTsuRunBeforeKanjiWords() = assertSmallTsuWords("りゅうっっ桜", listOf("りゅうっっ", "桜"))

    @Test
    fun terminalSmallTsuKeepsTheKnownWord() = checkTerminalSmallTsu()

    @Test
    fun terminalSmallTsuKeepsTheKnownWordWithUniDic() = TestUniDic.reading { checkTerminalSmallTsu() }

    private fun checkTerminalSmallTsu() {
        for ((line, expected) in mapOf(
            "りゅうっっ" to listOf("りゅうっっ" to "りゅう"),
            "りゅうっっ桜" to listOf("りゅうっっ" to "りゅう", "桜" to "桜"),
            "りゅうっ桜" to listOf("りゅうっ" to "りゅう", "桜" to "桜"),
        )) {
            val words = Readings.words(line, Script.JAPANESE)
            assertEquals(line, expected, words.map { it.text to it.lookup })
            assertTrue(line, words.none { it.text.first() in "ぁぃぅぇぉゃゅょゎァィゥェォャュョヮ" })
            assertEquals(line, line.replace("桜", "さくら"), Readings.of(listOf(line), Script.JAPANESE).single().reading)
        }
    }

    @Test
    fun smallTsuRunBeforePunctuationKeepsItsWord() {
        fun check() {
            val line = "りゅうっっ！"
            assertEquals(listOf("りゅうっっ" to "りゅう"), Readings.words(line, Script.JAPANESE).map { it.text to it.lookup })
            assertEquals(line, Readings.of(listOf(line), Script.JAPANESE).single().reading)
        }
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun smallTsuRunBeforeSpaceKeepsItsWord() {
        fun check() {
            val line = "りゅうっっ 桜"
            assertEquals(listOf("りゅうっっ" to "りゅう", "桜" to "桜"), Readings.words(line, Script.JAPANESE).map { it.text to it.lookup })
            assertEquals("りゅうっっ さくら", Readings.of(listOf(line), Script.JAPANESE).single().reading)
        }
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun anIpadicBridgeKeepsItsModernLookup() {
        fun check() {
            val tokenizer = SmallKanaTokenizer { Readings.oldKana }
            for ((line, lookup) in mapOf("思ふっっ" to "思う", "思ひっっ" to "思い")) {
                val bridge = tokenizer.tokenize(line).filterIsInstance<SmallKanaTokenizer.BridgedToken>().single()
                val word = Readings.words(line, Script.JAPANESE).single()
                assertEquals(line, line, word.text)
                assertEquals(line, lookup, word.lookup)
                assertEquals(line, false, bridge.jmdict)
                assertEquals(line, line, bridge.surface)
            }
        }
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun katakanaSmallTsuKeepsItsWord() {
        fun check() {
            val line = "きゅうッりい"
            assertEquals("kyuurri i", Readings.of(listOf(line), Script.JAPANESE).single().romanized)
            assertEquals("きゅう", Readings.words(line, Script.JAPANESE).first().lookup)
            assertEquals("きゅうッり", Readings.words(line, Script.JAPANESE).first().text)
        }
        check()
        TestUniDic.reading { check() }
    }

    private fun checkWordBeforeSmallTsu() {
        val actual = Readings.words("りゅうっなも", Script.JAPANESE).map { it.text to it.lookup }
        assertEquals(listOf("りゅうっな" to "りゅう", "も" to "も"), actual)
        val line = Readings.of(listOf("りゅうっなも"), Script.JAPANESE).single()
        assertEquals("ryuunna mo", line.romanized)
        assertEquals("ryuunna mo", line.typed)
        assertEquals(listOf("ちいさ", "なゃ"), Readings.words("ちいさなゃ", Script.JAPANESE).map { it.text })
        val after = Readings.words("りゅうっさくら", Script.JAPANESE)
        assertEquals("さくら", after.last().text)
        assertEquals("さくら", after.last().lookup)
        val travel = Readings.words("りょこうっなも", Script.JAPANESE).first()
        assertEquals("りょこうっな", travel.text)
        assertEquals("旅行", travel.lookup)
        assertTrue("$travel", Reader.JMDICT in travel.by)
    }

    @Test
    fun theSearchFindsWhatKuromojiDoesWhereNoWordStartsOnASmallKana() {
        val kuromoji = Tokenizer()
        val tokenizer = SmallKanaTokenizer { Readings.OldKana(emptyMap(), setOf("あ")) }
        val lines = listOf(
            "ジョンスミスさんは2024年にＸＹＺ社へ行った", "彁という字はない", "彁彁彁あ", "ABCアイウエオ123", "東京特許許可局で",
            "ヴォルデモートとハリー・ポッター", "αβγとабв", "今日は　いい天気", "ｶﾀｶﾅとカタカナ", "!!??…♪", "ノートパソコンを買う",
        )
        for (line in lines) {
            val searched = tokenizer.searched(line, 0)?.map { it.surface to it.allFeatures }
            assertEquals(line, kuromoji.tokenize(line).map { it.surface to it.allFeatures }, searched)
        }
    }

    @Test
    fun aDrawnOutWordIsSaidAsTheDictionarySaysIt() {
        // せんせい is said せんせー: drawn out, せんせーぃ.
        val reading = Readings.of(listOf("せんせいぃ"), Script.JAPANESE).single()
        assertEquals("senseei", reading.romanized)
        assertEquals("senseii", reading.typed)
    }

    @Test
    fun aWordIsSearchedAgainOnlyBesideTheSmallKanaItStartedOn() {
        fun words(line: String) = Readings.words(line, Script.JAPANESE).map { it.text }
        // IPADIC has いじ and ょう: only those two are searched again, so これ and もう stay as they were.
        assertEquals(listOf("きっと", "もう", "これ", "い", "じょう"), words("きっともうこれいじょう"))
    }

    @Test
    fun wordsThatStartWithASmallTsuStay() {
        fun words(line: String) = Readings.words(line, Script.JAPANESE).map { it.text }
        assertEquals(listOf("きみ", "って", "こどもっぽい"), words("きみってこどもっぽい"))
        // っ alone after て is ていく said short: 消えてった is 消えていった, and った its いった.
        assertEquals(listOf("消えて", "った"), words("消えてった"))
    }

    @Test
    fun onlyThePartOfALineSplitBeforeASmallKanaIsSearchedAgain() {
        fun words(line: String) = Readings.words(line, Script.JAPANESE).map { it.text }
        assertEquals(listOf("きょう", "は", "かいしゃ", "の", "けいひ"), words("きょうは、かいしゃのけいひ"))
    }

    @Test
    fun aWordInKanaIsOfferedOnlyWhereIpadicReadsItsKanjiSo() {
        val cached = Readings.oldKanaRead
        val vocabulary = Readings.oldKana
        fun words() = Readings.words("かいしゃのけいひ", Script.JAPANESE).map { it.text to it.lookup }
        try {
            // 携帯 is no けいひ, so the line is left with the words IPADIC knows in kana.
            Readings.oldKanaRead = Readings.OldKana(vocabulary.today + ("けいひ" to "携帯"), vocabulary.modern)
            assertTrue(words().none { it.second == "携帯" })
            assertEquals("かいしゃ" to "会社", words().first())
        } finally {
            Readings.oldKanaRead = cached
        }
    }

    @Test
    fun aWordInOldKanaIsLookedUpAsTheWordItsSpellingTodayIs() {
        fun lookups(line: String) = Readings.words(line, Script.JAPANESE).map { it.lookup }
        // A translator knows 云う and 思い出, and takes 云ふ for a name and 思ふ for another word than 思ひ出: what's asked for is the word the card names.
        fun inBoth(expected: List<String>, line: String) {
            assertEquals("$line without UniDic", expected, lookups(line))
            TestUniDic.reading { assertEquals("$line with UniDic", expected, lookups(line)) }
        }
        inBoth(listOf("思い出"), "思ひ出")
        inBoth(listOf("思い出す"), "思ひ出して")
        inBoth(listOf("住まい"), "住まゐ")
        inBoth(listOf("云う"), "云ふ")
        inBoth(listOf("言う"), "言ふ")
        inBoth(listOf("言う"), "言ひ")
        inBoth(listOf("恋う"), "恋ひ")
        inBoth(listOf("いる"), "ゐる")
        inBoth(listOf("いる"), "ゐた")
        // The lyric's own text is what's written.
        assertEquals(listOf("思ひ出"), Readings.words("思ひ出", Script.JAPANESE).map { it.text })
        // What IPADIC splits, or reads as written, is the word its spelling today is.
        inBoth(listOf("植える"), "植ゑる")
        inBoth(listOf("きょう"), "けふ")
        inBoth(listOf("ちょうちょ"), "てふてふ")
        inBoth(listOf("まいる"), "まゐる")
        inBoth(listOf("いう"), "いふ")
        // A modern word, or one with old kana in no word of its own, is asked for as it is, ひ and ふ and ほ in it or not.
        inBoth(listOf("夜空", "に", "分かる"), "夜空に分かった")
        inBoth(listOf("思い出"), "思い出")
        inBoth(listOf("ひとり"), "ひとり")
        TestUniDic.reading { assertEquals(listOf("言う", "ふたり"), lookups("言う ふたり")) }
    }

    @Test
    fun theOldSpellingOfBeingKeepsItsVerbWhenTheLineIsShort() {
        fun reading(line: String) = Readings.words(line, Script.JAPANESE).filter { it.modern != null }
            .map { listOf(it.text, it.modern, it.lookup) }
        val lines = listOf("ゐたんだ", "「ゐたんだ」", "待つてゐたんだよ")
        val being = listOf("ゐたんだ", "いたんだ", "いる")
        val wanted = listOf(listOf(being), listOf(being), listOf(listOf("待つて", "待って", "待つ"), being))
        val builtIn = lines.map(::reading)
        val uniDic = TestUniDic.reading { lines.map(::reading) }
        assertEquals(listOf(wanted, wanted), listOf(builtIn, uniDic))
        assertTrue(reading("いたんだ").isEmpty())
    }

    @Test
    fun aWordInOldKanaIsReadAsTheWordItsSpellingTodayIsWithOrWithoutUniDic() {
        // Text, reading, spelling today, and the word it is looked up as: the same from either dictionary.
        val words = listOf(
            listOf("けふ", "きょう", "きょう", "きょう"),
            listOf("まゐる", "まいる", "まいる", "まいる"),
            listOf("植ゑる", "うえる", "植える", "植える"),
            listOf("いふ", "いう", "いう", "いう"),
            listOf("てふてふ", "ちょうちょう", "ちょうちょう", "ちょうちょ"),
            listOf("ゐた", "いた", "いた", "いる"),
            listOf("嫌ひ", "きらい", "嫌い", "嫌う"),
            listOf("耐へない", "たえない", "耐えない", "耐える"),
            listOf("超へられぬ", "こえられぬ", "超えられぬ", "超える"),
            listOf("逢ひたい", "あいたい", "逢いたい", "逢う"),
            listOf("使ふ", "つかう", "使う", "使う"),
            listOf("笑ひ", "わらい", "笑い", "笑い"),
            listOf("思ひ出", "おもいで", "思い出", "思い出")
        )
        fun check() = words.forEach { (text, reading, modern, lookup) ->
            val word = Readings.words(text, Script.JAPANESE).single()
            assertEquals(text, listOf(text, reading, modern, lookup), listOf(word.text, word.reading, word.modern, word.lookup))
        }
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun aWordInOldKanaIsSaidAndShownTheWayItsSpellingTodayIsSaid() {
        fun line(text: String) = Readings.of(listOf(text), Script.JAPANESE).single()
        // 云ふ is うん and ふ to IPADIC: it's said いう, with い over the kanji.
        line("云ふ").let {
            assertEquals(listOf(Ruby("云", "い"), Ruby("ふ", "う")), it.parts)
            assertEquals("いう", it.kana)
            assertEquals("iu", it.romanized)
            assertEquals("iu", it.typed)
        }
        // 思ひ出 is the same line with or without UniDic: the kanji's readings, and い over ひ.
        val omoide = listOf(Ruby("思", "おも"), Ruby("ひ", "い"), Ruby("出", "で"))
        assertEquals(omoide, line("思ひ出").parts)
        assertEquals("omoide", line("思ひ出").romanized)
        TestUniDic.reading { assertEquals(omoide, line("思ひ出").parts) }
        // The lyric's words are the ones it has, as the dictionary splits what is around them.
        assertEquals("matte itanda yo", line("待つてゐたんだよ").romanized)
        assertEquals(listOf("kyoo", "ame"), line("けふ 雨").romanized.split(" ").map { it.replace("kyou", "kyoo") }.take(2))
    }

    @Test
    fun spacingMarksReadWithTheirKanaButNeverRewriteTheLine() {
        fun checkLines() {
            for ((text, expected) in listOf("君か゛好き" to "kimi ga suki", "は゜ん" to "pan", "ﾊﾟﾝ" to "pan", "ｶﾞｰﾙ" to "gaaru")) {
                val line = Readings.of(listOf(text), Script.JAPANESE).single()
                assertEquals(text, line.parts.joinToString("") { it.text })
                assertEquals(text, expected, line.romanized)
                assertEquals(text, expected, line.typed)
                val words = Readings.words(text, Script.JAPANESE)
                assertEquals(text, words.joinToString("") { it.text })
                assertEquals(text, expected, words.joinToString(" ") { it.romanized.orEmpty() })
            }
        }
        checkLines()
        TestUniDic.reading(::checkLines)
        assertEquals(Script.JAPANESE, Readings.scriptOf(listOf("ｶﾞｰﾙ")))
        assertEquals("がーる", "ｶﾞｰﾙ".inHiragana(true))
        assertEquals("ｶﾞｰﾙ", "ｶﾞｰﾙ".inHiragana(false))
    }

    @Test
    fun halfWidthKanaKeepTheNextWordsReadingAndBoundary() {
        val cases = listOf(
            Triple("食べるーけど", "食べるｰけど", "taberuu kedo"),
            Triple("食べるーーけど", "食べるｰｰけど", "taberuuu kedo"),
            Triple("サーバー側", "ｻｰﾊﾞｰ側", "saabaagawa"),
            Triple("ソファ側", "ｿﾌｧ側", "sofagawa"),
            Triple("ダンサー手を上げる", "ﾀﾞﾝｻｰ手を上げる", "dansaa te o ageru"),
            Triple("ファン手を振る", "ﾌｧﾝ手を振る", "fan te o furu"),
            Triple("コーヒー印", "ｺｰﾋｰ印", "koohii jirushi"),
            Triple("ハート印", "ﾊｰﾄ印", "haato jirushi"),
            Triple("サーバー君", "ｻｰﾊﾞｰ君", "saabaakun")
        )
        fun check() {
            for ((wide, narrow, romaji) in cases) {
                val expected = reading(wide)
                val line = reading(narrow)
                assertEquals(wide, romaji, expected.romanized)
                assertEquals(narrow, expected.reading, line.reading)
                assertEquals(narrow, expected.romanized, line.romanized)
                assertEquals(narrow, expected.typed, line.typed)
                assertEquals(narrow, narrow, line.parts.joinToString("") { it.text })
                val words = Readings.words(narrow, Script.JAPANESE)
                assertEquals(narrow, narrow, words.joinToString("") { it.text })
                assertEquals(narrow, Readings.words(wide, Script.JAPANESE).map { it.romanized }, words.map { it.romanized })
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun halfWidthKanaAndMarkBoundsStayExact() {
        assertTrue(Readings.isKana('ｦ'))
        assertTrue(Readings.isKana('ﾝ'))
        assertFalse(Readings.isKana('･'))
        assertFalse(Readings.isKana('ﾞ'))
        assertNull(Readings.joinedMarks("あ"))
        assertNull(Readings.joinedMarks("ゝ"))
        assertNull(Readings.joinedMarks("\uFFA0"))
        assertEquals("ヲ", Readings.joinedKana("ｦ"))
        assertEquals("ﾞ", Readings.joinedKana("ﾞ"))
        // Voiced w-row katakana are valid sung readings; a middle dot next to them is not.
        val base = Readings.of(listOf("空"), Script.JAPANESE)
        assertEquals("ヷ", Readings.corrected(base, listOf(ReadingFix(0, "空", "ヷ", Reader.SUNG))).single().reading)
        assertEquals("そら", Readings.corrected(base, listOf(ReadingFix(0, "空", "そら・", Reader.SUNG))).single().reading)
    }

    @Test
    fun aMarkWithNoVoicedKanaStaysOnTheLetterThatWasTapped() {
        fun checkLines() {
            for (kana in "あんア") {
                val pair = "$kana\u3099"
                val text = pair.repeat(3)
                val line = Readings.of(listOf(text), Script.JAPANESE).single()
                assertEquals(text, line.parts.joinToString("") { it.text })
                val words = Readings.words(text, Script.JAPANESE)
                assertEquals(text, words.joinToString("") { it.text })
                assertTrue(words.toString(), words.all { it.text == pair.repeat(it.text.length / 2) })
                val latin = if (kana == 'ん') "nnn" else "aaa"
                assertEquals(latin, line.romanized)
                assertEquals(latin, line.typed)
                assertEquals(latin, words.joinToString("") { it.romanized.orEmpty() })
            }
            for (text in listOf("ﾞ", "ﾞ君", "ﾟ君", "゛君", "A゜君", "あ゛", "あ゜", "゛", "か゛゛", "😀゛君", "\u3099君", "君か゛好き（すき）")) {
                val line = Readings.of(listOf(text), Script.JAPANESE).single()
                assertEquals(text, line.parts.joinToString("") { it.text })
                assertTrue(Readings.words(text, Script.JAPANESE).none { it.text.first() in "ﾞﾟ゛゜\u3099\u309a" })
            }
        }
        checkLines()
        TestUniDic.reading(::checkLines)
        for ((text, latin) in listOf("あ゛" to "a゛", "A゜" to "A゜", "゛" to "゛")) assertEquals(latin, Readings.romaji(text))
    }

    @Test
    fun bracketReadingsAndCorrectionsKeepTheirOriginalLettersAndTaps() {
        fun check() {
            for (sound in listOf("ほ〜", "ﾎｰ", "ほー")) {
                val text = "君か゛好き 方（$sound）"
                val line = Readings.of(listOf(text), Script.JAPANESE).single()
                assertEquals(text, line.parts.joinToString("") { it.text })
                assertEquals(text, "kimi ga suki hoo", line.romanized)
                assertEquals(text, "hoo", Readings.words(text, Script.JAPANESE).last().romanized)
                val parts = listOf(Ruby("方", sound, Reader.SUNG))
                val word = Readings.asShown(Readings.words("方", Script.JAPANESE), parts).single()
                assertEquals("hoo", word.romanized)
                assertEquals("hoo", word.typed)
                assertEquals("hoo", Readings.readAs(parts).romanized)
            }
            for ((reading, latin) in listOf("ほ゛〜" to "boo", "ほ\u3099〜" to "boo", "ﾎﾞ〜" to "boo", "ヰ゛〜" to "vii", "ヱ゛〜" to "vee")) {
                val parts = listOf(Ruby("方", reading, Reader.SUNG))
                val word = Readings.asShown(Readings.words("方", Script.JAPANESE), parts).single()
                val line = Readings.readAs(parts)
                assertEquals(reading, latin, line.romanized)
                assertEquals(reading, latin, line.typed)
                assertEquals(reading, latin, word.romanized)
                assertEquals(reading, latin, word.typed)
            }
            val text = "字（ほ\u3099う）と字（ﾊﾟﾝ）"
            val line = Readings.of(listOf(text), Script.JAPANESE).single()
            assertEquals(text, line.parts.joinToString("") { it.text })
            assertEquals(listOf("ぼう", "ぱん"), line.parts.mapNotNull { it.reading })
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun aLongMarkOnlyDrawsOutTheVowelRightBeforeIt() {
        assertEquals("ｰｰ〜", Readings.readingKana("ｰｰ〜"))
        // The first character after the half-width voicing marks belongs to Hangul.
        assertEquals("\uffa0", Readings.hiragana("\uffa0"))
        assertEquals("hon", Readings.romaji("ほんー"))
        assertEquals("ho ", Readings.romaji("ほ・ー"))
        assertEquals("kee", Readings.romaji("ヶー"))
        fun check() {
            for (text in listOf("か゛ー", "か\u3099ー", "ｶﾞｰ")) {
                val line = Readings.of(listOf(text), Script.JAPANESE).single()
                assertEquals(text, "gaa", line.romanized)
                val word = Readings.words(text, Script.JAPANESE).single()
                assertEquals(text, word.text)
                assertEquals("gaa", word.romanized)
                assertEquals("gaa", word.typed)
            }
            val line = Readings.of(listOf("字"), Script.JAPANESE)
            val fixed = Readings.corrected(line, listOf(ReadingFix(0, "字", "ゐ゛〜", Reader.SUNG))).single()
            assertEquals("ヸー", fixed.reading)
            assertEquals("vii", fixed.romanized)
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun onlyKanaAreNormalizedAndOnlyWhereTheyAreRead() {
        val lines = listOf("ｶﾞｰﾙ", "ﾊﾟﾝ", "か゛", "ほﾟ", "ハ\u309a", "ゐ゛", "ヾ", "ａ㍻", "😀゛", "ｰ", "～ｰ", "aｰ", "・ｰ", "んｰ", "カｰｰ")
        assertEquals(listOf("がーる", "ぱん", "が", "ぽ", "ぱ", "ヸ", "ヾ", "ａ㍻", "😀゛", "ｰ", "～ｰ", "aｰ", "・ｰ", "んー", "かーー"),
            lines.map { it.inHiragana(true) })
        // A lyric can have several spellings in one line. Every part belongs to the original text.
        val random = kotlin.random.Random(1572)
        val pieces = listOf("君", "ん", "あ", "ー", "ﾎ", "ﾝ", "ﾞ", "ﾟ", "は", "゛", "゜", "\u3099", "\u309a", "😀", "A", " ", "・")
        val samples = List(50) { List(8) { pieces.random(random) }.joinToString("") }
        fun checkLines() {
            for (text in samples) {
                val line = Readings.of(listOf(text), Script.JAPANESE).single()
                assertEquals(text, line.parts.joinToString("") { it.text })
                var at = 0
                for (word in Readings.words(text, Script.JAPANESE)) {
                    val start = text.indexOf(word.text, at)
                    assertTrue("$text $word", start >= at)
                    at = start + word.text.length
                }
            }
        }
        checkLines()
        TestUniDic.reading(::checkLines)
    }

    @Test
    fun theOldKanaWiAndWeAreLatinLettersInBothRomaji() {
        // Said い and え today, they're i and e, as said and as typed.
        val kana = listOf("ゐ" to "i", "ヰ" to "i", "ゑ" to "e", "ヱ" to "e", "まゐる" to "mairu", "んゐ" to "n'i", "んゑ" to "n'e") +
            // A small kana or a long mark after them reads as it does after い and え.
            listOf("ヰィ" to "ii", "ヱェ" to "ee", "ヰー" to "ii", "ゑー" to "ee", "ゐぃ" to "ii") +
            // Voiced, they're vi and ve, as ヴィ and ヴェ: written as one kana, or with the mark after it. ヷ and ヺ are va and vo.
            listOf("ヸ" to "vi", "ヹ" to "ve", "ゐ\u3099" to "vi", "ゑ\u3099" to "ve", "ヰ\u3099" to "vi", "ヷ" to "va", "ヺ" to "vo", "わ\u3099" to "va", "を\u3099" to "vo")
        val forms = listOf(false, true).flatMap { typed -> kana.map { (written, _) -> "romaji ${if (typed) "typed" else "said"} $written ${Readings.romaji(written, typed)}" } }
        val formsExpected = listOf("said", "typed").flatMap { form -> kana.map { (written, latin) -> "romaji $form $written $latin" } }
        // As other kana are.
        assertEquals(listOf("ii", "ee", "ii", "ee", "ii", "vi", "ve"), listOf("イィ", "エェ", "イー", "えー", "いぃ", "ヴィ", "ヴェ").map { Readings.romaji(it) })
        // A katakana word a dictionary knows, ニッカウヰスキー, one none does, and words in hiragana; and words whose
        // kanji were put right, which read the kana around them as written.
        val lines = listOf("ニッカウヰスキー" to "nikkauisukii", "ヰスキー" to "isukii", "ヱビス" to "ebisu", "ゑひもせす" to "ehimosesu")
        val putRight = listOf(
            Triple("住まゐ", listOf(Ruby("住", "す", Reader.CHATGPT), Ruby("まゐ")), "sumai"),
            Triple("植ゑる", listOf(Ruby("植", "う", Reader.CHATGPT), Ruby("ゑる")), "ueru")
        )
        fun romaji(dictionary: String): List<String> = lines.flatMap { (text, _) ->
            val line = Readings.of(listOf(text), Script.JAPANESE).single()
            val words = Readings.words(text, Script.JAPANESE)
            listOf(
                "$dictionary $text line said ${line.romanized}", "$dictionary $text line typed ${line.typed}",
                "$dictionary $text words said ${words.joinToString("") { it.romanized.orEmpty() }}",
                "$dictionary $text words typed ${words.joinToString("") { it.typed.orEmpty() }}"
            )
        } + putRight.flatMap { (text, parts, _) ->
            val words = Readings.asShown(Readings.words(text, Script.JAPANESE), parts)
            listOf(
                "$dictionary $text put right said ${words.joinToString("") { it.romanized.orEmpty() }}",
                "$dictionary $text put right typed ${words.joinToString("") { it.typed.orEmpty() }}"
            )
        }
        val expected = listOf("ipadic", "unidic").flatMap { dictionary ->
            lines.flatMap { (text, latin) -> listOf("line said", "line typed", "words said", "words typed").map { "$dictionary $text $it $latin" } } +
                putRight.flatMap { (text, _, latin) -> listOf("said", "typed").map { "$dictionary $text put right $it $latin" } }
        }
        assertEquals((formsExpected + expected).joinToString("\n"), (forms + romaji("ipadic") + TestUniDic.reading { romaji("unidic") }).joinToString("\n"))
    }

    @Test
    fun aVoicedMarkWrittenOnItsOwnReadsWithItsKana() {
        // ゛ and ゜ can be written as marks of their own after a kana, as some lyrics have them. か + ゛ is が, ga.
        val kana = listOf("か\u3099" to "ga", "は\u309a" to "pa", "ウ\u3099" to "vu", "ヰ\u3099" to "vi", "ゐ\u3099" to "vi", "あ\u3099" to "a", "ん\u3099" to "n")
        val forms = listOf(false, true).flatMap { typed -> kana.map { (written, _) -> "romaji ${if (typed) "typed" else "said"} $written ${Readings.romaji(written, typed)}" } }
        val formsExpected = listOf("said", "typed").flatMap { form -> kana.map { (written, latin) -> "romaji $form $written $latin" } }
        // A line read with them reads as it does written with the kana they make, and its parts are as the line writes
        // it. ゐ゛ has no kana of its own, and is vi. A mark that makes no kana, as on あ, is no letter, and starts no word.
        val composed = listOf("君か\u3099好き", "は\u309aん", "ウ\u3099ァイオリン", "そうか\u3099", "ワ\u3099ーカー")
        val lines = composed.map { it to java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFC) } +
            listOf("ゐ\u3099たい" to "ヸたい")
        fun read(dictionary: String): List<String> = lines.flatMap { (text, _) ->
            val line = Readings.of(listOf(text), Script.JAPANESE).single()
            listOf("$dictionary $text ${line.romanized} / ${line.typed} ${line.parts.joinToString("") { it.text } == text}")
        }
        fun expected(dictionary: String): List<String> = lines.map { (text, same) ->
            val line = Readings.of(listOf(same), Script.JAPANESE).single()
            "$dictionary $text ${line.romanized} / ${line.typed} true"
        }
        assertEquals(
            (formsExpected + expected("ipadic") + TestUniDic.reading { expected("unidic") }).joinToString("\n"),
            (forms + read("ipadic") + TestUniDic.reading { read("unidic") }).joinToString("\n")
        )
        assertEquals("vitai / vitai", Readings.of(listOf("ヸたい"), Script.JAPANESE).single().let { "${it.romanized} / ${it.typed}" })
        fun scream() = Readings.of(listOf("あ\u3099あ\u3099あ\u3099"), Script.JAPANESE).single().let { "${it.romanized} / ${it.typed}" }
        assertEquals("aaa / aaa", scream())
        assertEquals("aaa / aaa", TestUniDic.reading(::scream))
        // The word over the kana is written as the line has it, and reads as written.
        fun words() = listOf("君か\u3099好き", "は\u309aん", "ほ\u309a").flatMap { line -> Readings.words(line, Script.JAPANESE).map { "${it.text}=${it.reading}=${it.romanized}" } }
        val words = listOf("君=きみ=kimi", "か\u3099=null=ga", "好き=すき=suki", "は\u309aん=null=pan", "ほ\u309a=null=po")
        assertEquals(words, words())
        assertEquals(words, TestUniDic.reading(::words))
    }

    @Test
    fun aSmallKeOrKaOnItsOwnIsKa() {
        // ヶ and ヵ write the counter 箇 short: 一ヶ月 is ikkagetsu. On their own, with no word to read them, they're ka.
        assertEquals(listOf("ka", "ka", "ka", "ka"), listOf("ヶ", "ヵ", "ゖ", "ゕ").map { Readings.romaji(it) })
        fun read() = listOf("ヶ", "ヵ").map { Readings.of(listOf(it), Script.JAPANESE).single().let { line -> line.romanized + "/" + line.typed } }
        assertEquals(listOf("ka/ka", "ka/ka"), read())
        assertEquals(listOf("ka/ka", "ka/ka"), TestUniDic.reading(::read))
    }

    @Test
    fun anOldWeDrawnOutByIIsSaidAsEIs() {
        // A reading put right over 植 leaves ゑい as written, and it's said as えい is: uee, typed uei.
        fun read() = listOf("植ゑい" to "ゑい", "植えい" to "えい").map { (text, kana) ->
            Readings.asShown(Readings.words(text, Script.JAPANESE), listOf(Ruby("植", "う", Reader.CHATGPT), Ruby(kana)))
                .joinToString("") { it.romanized.orEmpty() } + "/" + Readings.asShown(Readings.words(text, Script.JAPANESE), listOf(Ruby("植", "う", Reader.CHATGPT), Ruby(kana))).joinToString("") { it.typed.orEmpty() }
        }
        assertEquals(listOf("uee/uei", "uee/uei"), read())
        assertEquals(listOf("uee/uei", "uee/uei"), TestUniDic.reading(::read))
    }

    @Test
    fun oldVerbEndingsWrittenWithABigTsuReadAsSmallTsu() {
        val historical = listOf(
            "待つて" to listOf("待つて", "待って", "待つ", "matte"),
            "「放つて」" to listOf("放つて", "放って", "放つ", "hanatte"),
            "立つてから" to listOf("立つて", "立って", "立つ", "tatte")
        )
        fun readings() = historical.map { (line, _) ->
            Readings.words(line, Script.JAPANESE).filter { it.modern != null }.map { listOf(it.text, it.modern, it.lookup, it.romanized) }
        }
        val ipadic = readings()
        val unidic = TestUniDic.reading { readings() }
        val expected = historical.map { listOf(it.second) }
        assertEquals("IPADIC", expected, ipadic)
        assertEquals("UniDic", expected, unidic)
        val controls = listOf("かつて", "つてがある", "一つていねいに置く", "つてを探す", "待っている", "行つて")
        fun remaining() {
            controls.forEach { line ->
                assertEquals(line, emptyList<String>(), Readings.words(line, Script.JAPANESE).mapNotNull { it.modern })
            }
            val line = "待つてゐたんだよ"
            assertEquals("まっていたんだよ", Readings.of(listOf(line), Script.JAPANESE).single().reading)
            val noted = Readings.words(line, Script.JAPANESE).filter { it.modern != null }
            assertEquals(listOf("待って" to "待つ", "いたんだ" to "いる"), noted.map { it.modern to it.lookup })
        }
        remaining()
        TestUniDic.reading { remaining() }
    }

    @Test
    fun aModernLineHasNoWordInOldKana() {
        // Modern kana the old spellings share: ひ, ふ and ほ, へ and は after kanji or kana, and words IPADIC splits oddly.
        val lines = listOf(
            "ふふ、ひとひら舞い落ちる", "あひるが泳ぐ", "おふろに入ろう", "きほんは大事", "にほんの夜明け", "いまはまだ", "これはなに", "それはね秘密", "海へ行こう",
            "家へ帰る道", "君へ", "空へ飛び立つ", "夢へ向かって", "あふれる想い", "ほほえむ君", "ひふがきれい", "くふうして生きる", "たいへんだ", "ふたりでひとり",
            "ひとりぼっち", "ふゆのひ", "ほしがふる夜", "はるのかぜ", "ふわふわ", "ひらひら", "へへへ", "ほほほ", "ふーん", "あしたへ", "明日へ続く", "未来へ", "どこへ行くの",
            "ここへおいで", "では、また", "には負けない", "とは言えない", "ふとした瞬間", "おもいで", "思い出の場所", "笑い声", "使う", "言う", "会う", "買う", "洗う",
            "歌う", "植える", "考える", "迎える", "ふれあい", "ひかり", "ほのお", "へんじ", "はなびら", "いふく", "ひふく", "ふふふ", "ほおずき", "ふうせん", "ゆうひ",
            "ふたたび", "ひかりへ", "ひとへ", "きみへ", "愛してる、ふたりへ", "ほほ", "一人ひとり", "二人ふたり", "手ふり", "君のひ", "来てふたり", "見てふと"
        )
        fun noWordInOldKana() = lines.forEach { line ->
            assertEquals(line, emptyList<String>(), Readings.words(line, Script.JAPANESE).mapNotNull { it.modern })
            assertEquals(line, line, Readings.of(listOf(line), Script.JAPANESE).single().parts.joinToString("") { it.text })
        }
        noWordInOldKana()
        TestUniDic.reading { noWordInOldKana() }
    }

    @Test
    fun aKanaWordAlreadySpelledAsItIsTodayDoesNotGetAnOldSpellingNote() {
        val modern = listOf("はいひん", "ばいひん", "ちひき", "ふひ").flatMap { word ->
            listOf(word, "「$word」", "${word}がある")
        }
        val historical = listOf("いふ", "おもひで")
        fun notes(words: List<String>) = words.associateWith { text ->
            Readings.words(text, Script.JAPANESE).mapNotNull { it.modern }
        }
        val builtIn = notes(modern)
        val uniDic = TestUniDic.reading { notes(modern) }
        val noNotes = modern.associateWith { emptyList<String>() }
        assertEquals(listOf(noNotes, noNotes), listOf(builtIn, uniDic))
        val expected = mapOf("いふ" to listOf("いう"), "おもひで" to listOf("おもいで"))
        fun checkReadings() {
            modern.zip(Readings.of(modern, Script.JAPANESE)).forEach { (text, line) ->
                assertEquals(text, text, line.parts.joinToString("") { it.text })
            }
            assertEquals(expected, notes(historical))
            val lines = Readings.of(listOf("はいひん", "ばいひん"), Script.JAPANESE)
            assertEquals(listOf("haihin", "baihin"), lines.map { it.romanized })
        }
        checkReadings()
        TestUniDic.reading {
            checkReadings()
            assertEquals(mapOf("こふ" to listOf("こう")), notes(listOf("こふ")))
        }
    }

    @Test
    fun aRareKanaSpellingDoesNotReachAcrossTheEndOfAnOldVerb() {
        val text = "いふひと"
        fun check() {
            assertEquals(listOf("いう"), Readings.words(text, Script.JAPANESE).mapNotNull { it.modern })
            assertEquals("iu hito", Readings.of(listOf(text), Script.JAPANESE).single().romanized)
        }
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun aFuOrHiAfterKanaAloneIsNotAnOldEnding() {
        // ふ and ひ say う and い only after a kanji: ふふ is a laugh, not ふ and an old ending.
        listOf("ふふ" to "fufu", "ひふ" to "hifu").forEach { (text, romaji) ->
            assertEquals(emptyList<String>(), Readings.words(text, Script.JAPANESE).mapNotNull { it.modern })
            assertEquals(romaji, Readings.of(listOf(text), Script.JAPANESE).single().romanized.replace(" ", ""))
        }
    }

    @Test
    fun aFuInAWordOfKanaAloneIsNotAnOldEndingWhateverFollowsIt() {
        // くふうして is くふう and して, not くふ, the verb 食ふ, and うして.
        listOf("くふうして生きる", "くふうしている", "くふうが好き").forEach { line ->
            assertEquals(line, emptyList<String>(), Readings.words(line, Script.JAPANESE).mapNotNull { it.modern })
            TestUniDic.reading { assertEquals(line, emptyList<String>(), Readings.words(line, Script.JAPANESE).mapNotNull { it.modern }) }
        }
    }

    @Test
    fun aWordInOldKanaKeepsTheReadingUniDicGivesItAndNamesTheWordTodayFromItsListing() {
        TestUniDic.reading {
            // UniDic reads 云 and 言 ゆ: the reading and how it's said stay, and the word is named by its spelling today.
            listOf("云ふ" to "云う", "言ふ" to "言う").forEach { (text, modern) ->
                val word = Readings.words(text, Script.JAPANESE).single()
                assertEquals(text, listOf("ゆう", modern), listOf(word.reading, word.modern))
                assertEquals(text, "yuu", Readings.of(listOf(text), Script.JAPANESE).single().romanized)
            }
            // In kana alone, with no rule to tell it, UniDic's listing of the word does: it has no reading of its own for きのふ.
            val yesterday = Readings.words("きのふ", Script.JAPANESE).single()
            assertEquals(listOf(null, "きのう", "きのう"), listOf(yesterday.reading, yesterday.modern, yesterday.lookup))
        }
        // IPADIC alone says it きのー, the way it's said today.
        assertEquals("きのう", Readings.words("きのふ", Script.JAPANESE).single().modern)
    }

    @Test
    fun aWordInOldKanaAloneIsTheWordItIsTodayWithOrWithoutUniDic() {
        // Text, spelling today and lookup of each word with a spelling today, in a line in kana alone IPADIC splits or misreads.
        val lines = listOf(
            "おもひで" to listOf("おもひで", "おもいで", "思い出"),
            "手をとりあふ" to listOf("とりあふ", "とりあう", "とりあう"),
            "あひたい" to listOf("あひたい", "あいたい", "あう"),
            "きのふ" to listOf("きのふ", "きのう", "きのう"),
            // Its first kana is never an old ending: ひろふ is ひろう, not いろう.
            "ひろふ" to listOf("ひろふ", "ひろう", "ひろう"),
            "ひきあふ" to listOf("ひきあふ", "ひきあう", "ひきあう"),
            // Wherever it is in the line, and whatever marks are around it.
            "ずっとふるふ" to listOf("ふるふ", "ふるう", "ふるう"),
            "あっといふま" to listOf("といふ", "という", "という"),
            "「あやふく」" to listOf("あやふく", "あやうく", "あやうい"),
            "いふ（「ずっと」）" to listOf("いふ", "いう", "いう")
        )
        fun check() = lines.forEach { (line, expected) ->
            val modern = Readings.words(line, Script.JAPANESE).filter { it.modern != null }.map { listOf(it.text, it.modern, it.lookup) }
            assertEquals(line, listOf(expected), modern)
        }
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun aWholeOldKanaWordGetsItsModernReadingWithTheBuiltInDictionary() {
        val cases = listOf(
            Triple("さそふ", "さそう", "誘う"),
            Triple("におふ", "におう", "におう"),
            Triple("たまふ", "たまう", "たまう"),
            Triple("ゆふべ", "ゆうべ", "昨夜"),
            Triple("ゆふぐれ", "ゆうぐれ", "夕暮れ"),
            Triple("ふくろふ", "ふくろう", "ふくろう"),
            Triple("めまひ", "めまい", "めまい"),
            Triple("つひに", "ついに", "ついに")
        )
        cases.forEach { (text, modern, lookup) ->
            val words = Readings.words(text, Script.JAPANESE)
            assertEquals(text, listOf(Triple(text, modern, lookup)), words.map { Triple(it.text, it.modern, it.lookup) })
            assertEquals(text, modern, Readings.of(listOf(text), Script.JAPANESE).single().reading)
        }
    }

    @Test
    fun aWholeOldKanaWordDoesNotReplaceAnExistingReadingOrAModernPhrase() {
        val cases = listOf(
            "こふ" to emptyList(),
            "あるひは" to emptyList(),
            "ちひき" to emptyList(),
            "ふひ" to emptyList(),
            "きのふれる" to emptyList(),
            "きのふ" to listOf("きのう"),
            "ふるふ" to listOf("ふるう"),
            "あっといふま" to listOf("という")
        )
        cases.forEach { (text, modern) ->
            assertEquals(text, modern, Readings.words(text, Script.JAPANESE).mapNotNull { it.modern })
            val line = Readings.of(listOf(text), Script.JAPANESE).single()
            assertEquals(text, text, line.parts.joinToString("") { it.text })
        }
        TestUniDic.reading {
            assertNull(Readings.words("さそふ", Script.JAPANESE).single().reading)
            assertEquals("さそう", Readings.words("さそふ", Script.JAPANESE).single().modern)
        }
    }

    @Test
    fun anOldKanaWordOnItsOwnKeepsTheMarksAroundIt() {
        val cases = listOf(
            Triple("さそふ。", "さそう。", "誘う"),
            Triple("「ゆふべ」", "「ゆうべ」", "昨夜"),
            Triple("　たまふ！", "　たまう！", "たまう")
        )
        cases.forEach { (text, kana, lookup) ->
            val word = Readings.words(text, Script.JAPANESE).single()
            assertEquals(text, kana.trim { !it.isLetterOrDigit() }, word.modern)
            assertEquals(text, lookup, word.lookup)
            val line = Readings.of(listOf(text), Script.JAPANESE).single()
            assertEquals(text, kana, line.reading)
            assertEquals(text, text, line.parts.joinToString("") { it.text })
        }
        listOf("こふ。", "あるひは！", "今日もめまひ。").forEach { text ->
            assertEquals(text, emptyList<String>(), Readings.words(text, Script.JAPANESE).mapNotNull { it.modern })
        }
    }

    @Test
    fun aCombiningMarkAttachedToAnOldKanaPieceKeepsItsText() {
        // IPADIC keeps the leading combining dakuten in the word's first piece.
        val text = "\u3099さそふ"
        val line = Readings.of(listOf(text), Script.JAPANESE).single()
        assertEquals(text, line.parts.joinToString("") { it.text })
        assertEquals(emptyList<String>(), Readings.words(text, Script.JAPANESE).mapNotNull { it.modern })
    }

    @Test
    fun aWordInKanaAloneIsOldOnlyWhereItCanBe() {
        // A particle starts no word, an adjective's い was never ひ, and a verb in ひ may be a verb and 日: 降る日 is ふるひ.
        val lines = listOf("あとへはひく", "あめのふるひ", "ひふ", "あいうえお", "ふふふ", "あの日へ", "おひるのひ", "あひるのこ", "やまはふじ").map { it to emptyList<String>() } +
            // A word written so today that holds the old kana and more is that word: 財布, 回避, 手札, 威風, 都会風.
            listOf("さいふ", "ぼくのさいふ", "かいひ", "てふだ", "いふう", "かいらいせいふ", "とかいふう", "せいふ", "せいひ", "いひん").map { it to emptyList() } +
            // Where it's the word itself, the old one stays: いふ is いう more than 畏怖.
            listOf("いふ" to listOf("いう"), "ちょうちょうといふ" to listOf("という"))
        fun check() = lines.forEach { (line, modern) ->
            val words = Readings.words(line, Script.JAPANESE)
            assertEquals(line, modern, words.mapNotNull { it.modern })
            // And no word goes missing: the words are the whole line.
            assertEquals(line, line, words.joinToString("") { it.text })
        }
        check()
        TestUniDic.reading { check() }
        // Nor one the dictionary can't name today, あふぎ (Issue #904).
        assertEquals("あふぎ", Readings.words("あふぎ", Script.JAPANESE).joinToString("") { it.text })
    }

    @Test
    fun aModernWordTheDictionarySplitsIsSaidAsItIsWritten() {
        // IPADIC says the verb いふ as いう and いひ as いい. Inside a longer word written so today, that sound is the word's own.
        // たいふう, こうふく and まほう are modern too, and their long vowels stay. おおはば's は is the particle wa, not old kana.
        val lines = listOf(
            "さいふ" to "saifu",
            "かいひ" to "kaihi",
            "ないふ" to "naifu",
            "いふう" to "ifuu",
            "けいひ" to "keihi",
            "がいふう" to "gaifuu",
            "ぼくのさいふ" to "bokunosaifu",
            "たいふう" to "taifuu",
            "こうふく" to "koofuku",
            "まほう" to "mahoo",
            "おおはば" to "oowaba",
            "とかいふう" to "tokaifuu"
        )
        fun check() = lines.forEach { (line, romaji) ->
            val read = Readings.of(listOf(line), Script.JAPANESE).single()
            assertEquals("$line said [${read.romanized}]", romaji, read.romanized.replace(" ", ""))
            assertEquals("$line kana", line, read.reading)
            assertEquals(line, emptyList<String>(), Readings.words(line, Script.JAPANESE).mapNotNull { it.modern })
            assertEquals(line, romaji, Readings.words(line, Script.JAPANESE).joinToString("") { it.romanized.orEmpty() })
        }
        check()
        TestUniDic.reading { check() }
    }

    @Test
    fun threadsThatAskForATableAtOnceGetTheOneTableReadOnce() {
        // Issue #911: each thread that asked before the first had read the file read it again, into a table of its own.
        fun <T> atOnce(forget: () -> Unit, ask: () -> T): List<T> {
            forget()
            val go = CountDownLatch(1)
            val got = Collections.synchronizedList(mutableListOf<T>())
            val threads = List(8) { thread { go.await(); got += ask() } }
            go.countDown()
            threads.forEach { it.join() }
            return got.toList()
        }
        val listed = atOnce({ Readings.listed = null }) { Readings.jmdict }
        assertTrue(listed.size == 8 && listed.all { it === listed.first() })
        assertSame(listed.first(), Readings.listed)
        val oldKana = atOnce({ Readings.oldKanaRead = null }) { Readings.oldKana }
        assertTrue(oldKana.size == 8 && oldKana.all { it === oldKana.first() })
    }

    @Test
    fun theWordsInKanaFromJmdictAreReadFromTheirFile() {
        // Read from the file again, and its header is no word.
        Readings.oldKanaRead = null
        val table = Readings.oldKana
        assertTrue(table.modern.isNotEmpty() && table.modern.none { it.startsWith("#") })
        assertEquals("思い出", table.today["おもいで"])
        assertTrue("くふう" in table.modern && "おもいで" !in table.modern)
        assertEquals(table.modern.maxOf { it.length }, table.longest)
        assertTrue(table.modern.first().length < table.longest)
        // Read once: the same table after, and kept.
        assertSame(table, Readings.oldKana)
        assertSame(table, Readings.oldKanaRead)
    }

    @Test
    fun aParticleAfterAWordInOldKanaIsStillSaidAsAParticle() {
        listOf("逢ひたいは" to "aitai wa", "逢ひたいへ" to "aitai e", "云ふは" to "iu wa").forEach { (text, romaji) ->
            assertEquals(text, romaji, Readings.of(listOf(text), Script.JAPANESE).single().romanized)
            TestUniDic.reading { assertEquals(text, romaji, Readings.of(listOf(text), Script.JAPANESE).single().romanized) }
        }
    }

    @Test
    fun aLineWithLettersTheDictionaryTakesForMarksStillSplitsIntoWords() {
        // Hangul in a Japanese line is a word of marks: it looks itself up.
        val words = Readings.words("사랑 愛", Script.JAPANESE)
        assertTrue(words.any { it.text.contains("愛") })
        assertTrue(words.any { it.text.contains("사랑") && it.lookup.contains("사랑") })
    }

    @Test
    fun aWordIsSpelledTodayByRuleOnlyWhereItCanOnlyBeOldKana() {
        fun today(text: String) = Furigana.byRule(text)?.text
        // ゐ and ゑ, and a contraction like けふ, are old wherever they are.
        assertEquals("いる", today("ゐる"))
        assertEquals("うえる", today("うゑる"))
        assertEquals("きょう", today("けふ"))
        assertEquals("ちょうちょう", today("てふてふ"))
        assertEquals("ぎょうぎ", today("げふぎ"))
        // ひ, ふ and へ after kanji say い, う and え.
        assertEquals("思い出", today("思ひ出"))
        assertEquals("云う", today("云ふ"))
        assertEquals("耐え", today("耐へ"))
        assertEquals("海え", today("海へ"))
        // In kana alone, only after い: modern words have them too.
        assertEquals("いう", today("いふ"))
        assertEquals("いい", today("いひ"))
        listOf("ふふ", "ひふ", "あひる", "おふろ", "ひとり", "海を", "ほほ", "かへる", "へへ", "思い出", "いま").forEach { assertNull(it, today(it)) }
        // Where each letter comes from, which ones were a ひ, ふ or へ said another way, and where the first change is.
        val omoide = requireNotNull(Furigana.byRule("思ひ出"))
        assertEquals(listOf(0, 1, 2), omoide.origins)
        assertEquals(listOf(1), omoide.plain)
        assertEquals(1, omoide.first)
        // The first change stays the first when more follow.
        assertEquals(0, requireNotNull(Furigana.byRule("けふけふ")).first)
        val kyou = requireNotNull(Furigana.byRule("今日けふ"))
        assertEquals(listOf(0, 1, 2, 2, 2), kyou.origins)
        assertEquals(emptyList<Int>(), kyou.plain)
        assertEquals(listOf(2), kyou.contracted)
        assertEquals(2, kyou.first)
    }

    @Test
    fun aHoInAnOldKanaWordGetsItsModernSpellingWithoutChangingModernWords() {
        fun checkSpelling() {
            val old = mapOf("とほい" to "とおい", "おほぜい" to "おおぜい", "こほり" to "こおり", "なほさら" to "なおさら", "うるほふ" to "うるおう")
            for ((text, modern) in old) {
                assertEquals(text, modern, Readings.words(text, Script.JAPANESE).singleOrNull()?.modern)
            }
            for (text in listOf("ほほ", "まほう", "ほほえむ", "えてにほをあげる", "しりにほをかける")) {
                assertNull(text, Readings.words(text, Script.JAPANESE).firstNotNullOfOrNull(Word::modern))
            }
            // The dictionary's long vowel is still heard in a modern word that contains ほ.
            assertEquals("goohoo", Readings.words("あんごうほう", Script.JAPANESE).last().romanized)
            // The ほ of 帆 in 得手に帆を揚げる is said ほ, though UniDic takes にほ for 鳰, said にお. And before ほう, the
            // old verb いふ is said いう: a modern word with ほ guards only a ほ said お.
            fun said(text: String) = Readings.of(listOf(text), Script.JAPANESE).single().romanized.replace(" ", "")
            assertEquals("etenihooageru", said("えてにほをあげる"))
            assertEquals("iuhoogaii", said("いふほうがいい"))
        }
        checkSpelling()
        TestUniDic.reading(::checkSpelling)
    }

    @Test
    fun aModernWordAcrossTheEndOfAnOldSpellingCandidateKeepsItsKana() {
        fun checkSpelling() {
            for (text in listOf("とほいどう", "うるほふく", "こほりのふかい")) {
                assertEquals(text, text, Readings.of(listOf(text), Script.JAPANESE).single().reading)
                assertNull(text, Readings.words(text, Script.JAPANESE).firstNotNullOfOrNull(Word::modern))
            }
            // Only a word that starts past the last changed kana counts: ほいく starts at the ほ, so とほい is still とおい.
            assertEquals("とおい", Readings.words("とほいくおう", Script.JAPANESE).first().modern)
        }
        checkSpelling()
        TestUniDic.reading(::checkSpelling)
    }

    @Test
    fun repeatedOldKanaPairsSplitTheDictionaryPieceBetweenThem() {
        fun checkReading() {
            val text = "けふけふ"
            val reading = Readings.of(listOf(text), Script.JAPANESE).single()
            assertEquals("きょうきょう", reading.reading)
            val today = Word("けふ", "きょう", "kyoo", "きょう", "kyou", by = listOf(Reader.IPADIC), modern = "きょう")
            assertEquals(listOf(today, today), Readings.words(text, Script.JAPANESE))
            // A longer modern word at the pair's boundary must stay whole.
            assertEquals(listOf("け", "ふたり"), Readings.words("けふたり", Script.JAPANESE).map { it.text })
            assertNull(Readings.words("けふたり", Script.JAPANESE).firstNotNullOfOrNull(Word::modern))
        }
        checkReading()
        TestUniDic.reading(::checkReading)
    }

    @Test
    fun aWordCarriesItsModernSpellingOnlyWhenItIsWrittenInOldKana() {
        assertNull(Readings.words("夜空に、分かった!", Script.JAPANESE).firstNotNullOfOrNull { it.modern })
        // The shipped dictionary says 思ひ出 as it's sung. It splits the old ending off 恋ひ and 住まゐ, which is said with its word.
        assertEquals("思い出", Readings.words("思ひ出", Script.JAPANESE).single().modern)
        Readings.words("恋ひ", Script.JAPANESE).single().let {
            assertEquals(listOf("恋ひ", "こい", "恋う", "恋い"), listOf(it.text, it.reading, it.lookup, it.modern))
        }
        assertEquals("住まい", Readings.words("住まゐ", Script.JAPANESE).single().modern)
        assertEquals("sumai", Readings.words("住まゐ", Script.JAPANESE).single().romanized)
        // An ending of its own with a particle between is no ending: it's a word of its own.
        assertEquals(listOf("恋", "を", "ひ"), Readings.words("恋 を ひ", Script.JAPANESE).map { it.text })
        assertEquals(listOf("まゐる"), Readings.words("まゐる", Script.JAPANESE).map { it.text })
        assertEquals(listOf("まいる"), Readings.words("まゐる", Script.JAPANESE).map { it.modern })
        assertEquals("いい", Readings.words("いひ", Script.JAPANESE).single().modern)
        assertNull(Readings.words("ふたりでほしい", Script.JAPANESE).firstNotNullOfOrNull { it.modern })
        TestUniDic.reading {
            assertEquals("思い出", Readings.words("思ひ出", Script.JAPANESE).single().modern)
            assertEquals("言う", Readings.words("言ふ", Script.JAPANESE).single().modern)
            assertEquals("言い", Readings.words("言ひ", Script.JAPANESE).single().modern)
            assertEquals("植える", Readings.words("植ゑる", Script.JAPANESE).single().modern)
            // Words in kana alone: the dictionary form's reading, and how an inflected one is said.
            assertEquals("いう", Readings.words("いふ", Script.JAPANESE).single().modern)
            assertEquals("まいる", Readings.words("まゐる", Script.JAPANESE).single().modern)
            assertEquals("ちょうちょう", Readings.words("てふてふ", Script.JAPANESE).single().modern)
            assertEquals("きょう", Readings.words("けふ", Script.JAPANESE).single().modern)
            assertEquals("まいります", Readings.words("まゐります", Script.JAPANESE).single().modern)
            assertEquals("恋い", Readings.words("恋ひ", Script.JAPANESE).single().modern)
            assertEquals("逢い", Readings.words("逢ひ", Script.JAPANESE).single().modern)
            assertNull(Readings.words("いう", Script.JAPANESE).single().modern)
            assertNull(Readings.words("ふたり", Script.JAPANESE).single().modern)
            // Its lookup and the lyric's own text keep what is written. UniDic kept the word whole, so it read the kanji.
            assertEquals(
                Word("思ひ出", "おもいで", "omoide", "思い出", "omoide", by = listOf(Reader.UNIDIC), modern = "思い出"),
                Readings.words("思ひ出", Script.JAPANESE).single()
            )
        }
    }

    @Test
    fun aLineSplitsIntoWordsToLookUp() {
        val ipadic = listOf(Reader.IPADIC)
        assertEquals(
            listOf(Word("夜空", "よぞら", "yozora", "夜空", by = ipadic, lookupKana = "よぞら"), Word("に", null, "ni", "に", by = ipadic, lookupKana = "に"), Word("分かった", "わかった", "wakatta", "分かる", by = ipadic, lookupKana = "わかる")),
            Readings.words("夜空に、分かった!", Script.JAPANESE)
        )
        // Marks alone aren't words.
        assertEquals(listOf(Word("さよなら", null, "sayonara", "さよなら", by = ipadic, lookupKana = "さよなら")), Readings.words("「さよなら」…", Script.JAPANESE))
        // Chinese has no spaces: Android's dictionary splits it.
        val chinese = Readings.words("我们喜欢音乐。", Script.CHINESE)
        assertEquals(listOf("我们", "喜欢", "音乐"), chinese.map { it.text })
        assertEquals("wǒ men", chinese.first().reading)
        assertEquals(listOf(Word("사랑해", null, "saranghae", by = listOf(Reader.ROMAJA)), Word("한국", null, "hanguk", by = listOf(Reader.ROMAJA))), Readings.words("사랑해, 한국!", Script.KOREAN))
        assertEquals(listOf(Word("Don't"), Word("stop"), Word("me")), Readings.words("Don't stop me 123 ♪", null))
        assertEquals(emptyList<Word>(), Readings.words("", null))
    }

    @Test
    fun aLineAlreadyInLatinLettersIsntWrittenOutAgain() {
        val korean = Readings.of(listOf("Funny how I feel for you", "처음 느낌 그대로"), Script.KOREAN)
        assertEquals("", korean[0].romanized)
        assertEquals("cheoeum neukkim geudaero", korean[1].romanized)
        assertEquals("", Readings.of(listOf("Just summer night"), Script.JAPANESE).single().romanized)
    }

    @Test
    fun englishInJapaneseLyricsIsRomanizedAsWritten() {
        // The dictionary splits "Don't" into Don, ' and t.
        assertEquals("Don't Say dare ka no udedokee wa", Readings.of(listOf("Don't Say 誰かの腕時計は"), Script.JAPANESE).single().romanized)
        assertEquals("I’m Here kimi no", Readings.of(listOf("I’m Here 君の"), Script.JAPANESE).single().romanized)
        // And looked up as one word.
        assertEquals(true, Readings.words("Don't Say 誰かの腕時計は", Script.JAPANESE).any { it.text == "Don't" })
    }

    @Test
    fun latinLettersAndNumbersStayTogetherButOpeningPunctuationStartsAWord() {
        val said = mapOf(
            "A0'zは" to "A0'z wa", "Z9’aの" to "Z9’a no",
            "A[君]" to "A [kimi]", "Z{君}" to "Z {kimi}", "A:Zは" to "A: Z wa"
        )
        assertEquals(said.values.toList(), Readings.of(said.keys.toList(), Script.JAPANESE).map { it.romanized })
    }

    @Test
    fun readingsTheDictionaryGotWrongArePutRight() {
        // As the dictionary really reads Asphalt Lady: 重ね着's 着 as ちゃく; 君 after "Shock!" it now reads right, きみ.
        val read = Readings.of(listOf("Shock!　君はアスファルト・レディ", "恋を一枚　重ね着したね", "ガラス越しの City Talk"), Script.JAPANESE)
        assertEquals("きみ", read[0].parts.first { it.text == "君" }.reading)
        val fixed = Readings.corrected(read, listOf(ReadingFix(0, "君", "きみ", Reader.SUNG), ReadingFix(1, "着", "ぎ", Reader.SUNG), ReadingFix(2, "越", "ごし", Reader.SUNG)))
        assertEquals("きみ", fixed[0].parts.first { it.text == "君" }.reading)
        assertEquals(true, fixed[0].reading.contains("きみ") && !fixed[0].reading.contains("くん"))
        assertEquals(true, fixed[0].romanized.contains("kimi wa"))
        assertEquals(true, fixed[0].typed.contains("kimi wa") && !fixed[0].typed.contains("kun"))
        assertEquals("ぎ", fixed[1].parts.first { it.text == "着" }.reading)
        // ごし for 越 is only 越's ご, with the し written after it: nothing to put right.
        assertEquals(read[2], fixed[2])
        // いま for 今 is all 今's, though ま comes after it too.
        val now = listOf(LineReading(listOf(Ruby("今", "こん"), Ruby("まで")), "こんまで", "konmade"))
        assertEquals(LineReading(listOf(Ruby("今", "いま", Reader.SUNG), Ruby("まで")), "いままで", "ima made"), Readings.corrected(now, listOf(ReadingFix(0, "今", "いま", Reader.SUNG)))[0])
        // In katakana it's the same; a kanji the line hasn't, or a reading that isn't kana, is left out.
        assertEquals("きみ", Readings.corrected(read, listOf(ReadingFix(0, "君", "キミ", Reader.SUNG)))[0].parts.first { it.text == "君" }.reading)
        assertEquals(read, Readings.corrected(read, listOf(ReadingFix(0, "愛", "あい", Reader.SUNG), ReadingFix(1, "着", "gi", Reader.SUNG), ReadingFix(9, "君", "きみ", Reader.SUNG), ReadingFix(0, "君", "", Reader.SUNG))))
        // Only those kanji are read otherwise: the same sounds written in kana elsewhere in the line stay.
        val kana = listOf(LineReading(listOf(Ruby("君", "くん"), Ruby("はくん")), "くんはくん", "kun wa kun"))
        assertEquals(LineReading(listOf(Ruby("君", "きみ", Reader.SUNG), Ruby("はくん")), "きみはくん", "kimi wa kun"), Readings.corrected(kana, listOf(ReadingFix(0, "君", "きみ", Reader.SUNG)))[0])
        // Romaji drawn out as it's said is put right drawn out too.
        val said = listOf(LineReading(listOf(Ruby("生", "せい"), Ruby("と")), "せいと", "seeto"))
        assertEquals("shoo to", Readings.corrected(said, listOf(ReadingFix(0, "生", "しょう", Reader.SUNG)))[0].romanized)
        // Inside a word romaji runs together, the new reading is in it too: atama n naka, not atama nchuu.
        val inside = Readings.corrected(Readings.of(listOf("頭ん中 埋め尽くす"), Script.JAPANESE), listOf(ReadingFix(0, "中", "なか", Reader.SUNG)))[0]
        assertEquals("あたまんなか うめつくす", inside.reading)
        assertTrue(inside.romanized, "naka" in inside.romanized && "chuu" !in inside.romanized)
        assertTrue(inside.typed, "naka" in inside.typed && "chuu" !in inside.typed)
        // After a reading the lyrics give in brackets, it's still where it's written.
        val after = Readings.corrected(Readings.of(listOf("歌（うた）って頭の中"), Script.JAPANESE), listOf(ReadingFix(0, "中", "うち", Reader.SUNG)))[0]
        assertEquals("うたってあたまのうち", after.reading)
        assertTrue(after.romanized, after.romanized.endsWith("uchi"))
        // Typed, it's put right as the kana spell it, only where those kanji are.
        val typed = listOf(LineReading(listOf(Ruby("生", "せい"), Ruby("と"), Ruby("せい")), "せいとせい", "seeto see", "seito sei"))
        val fixedTyped = Readings.corrected(typed, listOf(ReadingFix(0, "生", "しょう", Reader.SUNG)))[0]
        assertTrue(fixedTyped.typed, fixedTyped.typed.startsWith("shou") && fixedTyped.typed.endsWith("sei"))
        assertTrue(fixedTyped.romanized, fixedTyped.romanized.startsWith("shoo") && fixedTyped.romanized.endsWith("see"))
    }

    @Test
    fun aDigitReadAsItsKanjiKeepsItsSoundWhenAReadingIsPutRight() {
        for (withUniDic in listOf(false, true)) {
            fun check() {
                // The 4 of 4時 keeps its sound, よじ, with a fix elsewhere in the line or none.
                val read = Readings.of(listOf("夜でも 4時14分すぎ"), Script.JAPANESE)
                assertEquals("$withUniDic", "yoru demo yoji 14punsugi", read.single().romanized)
                val night = Readings.corrected(read, listOf(ReadingFix(0, "夜", "よ", Reader.SUNG))).single()
                assertEquals("$withUniDic", "よでも よじ14ぷんすぎ", night.reading)
                assertEquals("$withUniDic", "yo demo yoji 14punsugi", night.romanized)
                assertEquals("$withUniDic", "yo demo yoji 14punsugi", night.typed)
                val minutes = Readings.corrected(read, listOf(ReadingFix(0, "分", "ふん", Reader.SUNG))).single()
                assertEquals("$withUniDic", "よるでも よじ14ふんすぎ", minutes.reading)
                assertEquals("$withUniDic", "yoru demo yoji 14funsugi", minutes.romanized)
                assertEquals("$withUniDic", "yoru demo yoji 14funsugi", minutes.typed)
                // Old kana in a word with no kanji keep the sound the line gave them too: まゐる is said まいる, not maゐru.
                val old = Readings.corrected(Readings.of(listOf("夜にまゐる"), Script.JAPANESE), listOf(ReadingFix(0, "夜", "よ", Reader.SUNG))).single()
                assertEquals("$withUniDic", "よにまいる", old.reading)
                assertEquals("$withUniDic", "yo ni mairu", old.romanized)
                assertEquals("$withUniDic", "yo ni mairu", old.typed)
                // So does any digit with a counter, 1つ ひとつ, and katakana in the kana line, as hiragana.
                fun night(line: String) = Readings.corrected(Readings.of(listOf(line), Script.JAPANESE), listOf(ReadingFix(0, "夜", "よ", Reader.SUNG))).single()
                assertEquals("$withUniDic", "yo wa hitotsu", night("夜は1つ").romanized)
                assertEquals("$withUniDic", "よのめろでぃー", night("夜のメロディー").reading)
            }
            if (withUniDic) TestUniDic.reading(::check) else check()
        }
        // A kanji left with no ruby still stays as written: only a reading the parts give is read.
        val bare = listOf(LineReading(listOf(Ruby("雨"), Ruby("と"), Ruby("今", "こん")), "雨とこん", "雨 to kon"))
        assertEquals("雨といま", Readings.corrected(bare, listOf(ReadingFix(0, "今", "いま", Reader.SUNG))).single().reading)
    }

    @Test
    fun aKeptFixIsMadeAtTheOnePlaceItWasKeptFor() {
        val twice = Readings.of(listOf("本と本"), Script.JAPANESE).single()
        // Not copied to the other 本, though ours read both alike.
        val (once, none) = Readings.correctedWhereKept(twice, listOf(ReadingFix(0, "本", "ぼん", Reader.SUNG)))
        assertEquals(listOf(Ruby("本", "ぼん", Reader.SUNG), Ruby("と"), Ruby("本", "ほん")), once.parts)
        assertEquals(emptyList<Int>(), none.map { it.start })
        // The next 本 for the next fix, and never the same one twice.
        val both = Readings.correctedWhereKept(twice, listOf(ReadingFix(0, "本", "ぼん", Reader.SUNG), ReadingFix(0, "本", "ぽん", Reader.SUNG))).first
        assertEquals("ぼんとぽん", both.reading)
        assertEquals(twice, Readings.correctedWhereKept(twice, emptyList()).first)
        // Where ours join the stretch's words, it's one part; where it cuts through one of ours, it's left, and said where.
        val joined = Readings.of(listOf("三本の花"), Script.JAPANESE).single()
        assertEquals(Ruby("三本", "さんぼん"), joined.parts.first())
        val (made, cut) = Readings.correctedWhereKept(joined, listOf(ReadingFix(0, "三本", "さんぽん", Reader.SUNG)))
        assertEquals(Ruby("三本", "さんぽん", Reader.SUNG), made.parts.first())
        assertEquals(emptyList<Int>(), cut.map { it.start })
        val (same, left) = Readings.correctedWhereKept(joined, listOf(ReadingFix(0, "本", "ぽん", Reader.SUNG)))
        assertEquals(joined, same)
        assertEquals(listOf(1 to 2), left.map { it.start to it.end })
        assertEquals(listOf("ぽん"), left.map { it.fix.reading })
    }


    @Test
    fun aKeptFixThatCutsThroughAPartIsLeftAloneWhenThePartAlreadyReadsItSo() {
        fun line(vararg parts: Ruby) = LineReading(parts.toList(), parts.joinToString("") { it.reading ?: it.text }, "")
        fun cut(parts: List<Ruby>, kanji: String, reading: String) =
            Readings.correctedWhereKept(line(*parts.toTypedArray()), listOf(ReadingFix(0, kanji, reading, Reader.SUNG)))
        // The end of a run of kanji: 三本 さんぼん ends in ぼん, so there is nothing to keep and nothing to make.
        val joined = listOf(Ruby("三本", "さんぼん"), Ruby("の"), Ruby("花", "はな"))
        val (agreed, none) = cut(joined, "本", "ぼん")
        assertEquals(joined, agreed.parts)
        assertEquals(emptyList<Int>(), none.map { it.start })
        // The start of one: 三 さん begins 三本 さんぼん. Katakana says the same.
        assertEquals(emptyList<Int>(), cut(joined, "三", "サン").second.map { it.start })
        // Kana among the kanji give the place too: 食べ物 たべもの, 物 at the end of its run.
        assertEquals(emptyList<Int>(), cut(listOf(Ruby("食べ物", "たべもの")), "物", "もの").second.map { it.start })
        // The fix is the run itself, with kana around it: 食 た in 食べる.
        assertEquals(emptyList<Int>(), cut(listOf(Ruby("食べる", "たべる")), "食", "た").second.map { it.start })
        // The place counts from the start of the part, not of the line: 三本 is the second part here.
        val later = listOf(Ruby("花", "はな"), Ruby("の"), Ruby("三本", "さんぼん"))
        assertEquals(emptyList<Int>(), cut(later, "本", "ぼん").second.map { it.start })
        assertEquals(listOf(3), cut(later, "本", "ぽん").second.map { it.start })
        assertEquals(emptyList<Int>(), cut(later, "三", "さん").second.map { it.start })
        // A reading the part doesn't hold at that place is the card's to keep, as it was: ぽん is not at the end of さんぼん.
        val (same, left) = cut(joined, "本", "ぽん")
        assertEquals(line(*joined.toTypedArray()), same)
        assertEquals(listOf(1 to 2), left.map { it.start to it.end })
        // Nor at the other end: さん is not at the end, and ぼん is not at the start.
        assertEquals(listOf(0), cut(joined, "三", "ぼん").second.map { it.start })
        assertEquals(listOf(1), cut(joined, "本", "さん").second.map { it.start })
        // The fix's reading is all the part has: nothing is left for the other kanji, so it can't hold.
        assertEquals(listOf(1), cut(listOf(Ruby("三本", "ぼん")), "本", "ぼん").second.map { it.start })
    }

    @Test
    fun aKeptFixThatCutsThroughAPartIsNotTakenToAgreeWhenItsPlaceIsNotKnown() {
        fun line(vararg parts: Ruby) = LineReading(parts.toList(), parts.joinToString("") { it.reading ?: it.text }, "")
        fun left(vararg parts: Ruby, kanji: String, reading: String) =
            Readings.correctedWhereKept(line(*parts), listOf(ReadingFix(0, kanji, reading, Reader.SUNG))).second.map { it.start }
        // In the middle of a run: 二 に is inside いちにさん, but where one kanji's reading stops can't be told.
        assertEquals(listOf(1), left(Ruby("一二三", "いちにさん"), kanji = "二", reading = "に"))
        // A reading shared with the kana: 飛び立 ゆく is not laid over 立 alone, so ゆく ending in く says nothing.
        assertEquals(listOf(2), left(Ruby("飛び立つ", "ゆく"), kanji = "立", reading = "く"))
        // The fix cuts through two parts, so no one part holds it.
        assertEquals(listOf(1), left(Ruby("三本", "さんぼん"), Ruby("目", "め"), kanji = "本目", reading = "ぼんめ"))
        // The fix reaches from kanji into the kana after them, 食べ in 食べる, so no one piece of the part has it all.
        assertEquals(listOf(0), left(Ruby("食べる", "たべる"), kanji = "食べ", reading = "たべ"))
        // Or it names kana alone, べ, which no reading is laid over.
        assertEquals(listOf(1), left(Ruby("食べる", "たべる"), kanji = "べ", reading = "べ"))
    }


    @Test
    fun aReadingOverTwoWordsDoesNotDoubleAConsonantPastTheSilentWord() {
        // A cry over both names leaves the second name silent. The っ cuts the cry short.
        val parts = listOf(Ruby("東京大阪", "あっ", Reader.USER), Ruby("空", "そら"))
        fun check() {
            val line = Readings.readAs(parts)
            assertEquals("あっそら", line.reading)
            assertEquals("a sora", line.romanized)
            assertEquals("a sora", line.typed)
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun aSungReadingIsMadeWhereItsKanjiAreHoweverTheDictionarySplitThem() {
        fun line(vararg parts: Ruby) = LineReading(parts.toList(), parts.joinToString("") { it.reading ?: it.text }, "")
        // UtaTen reads as one what the dictionary split in two: 闇間 is やみま, not 闇 and 間 read やみかん.
        val joined = Readings.corrected(listOf(line(Ruby("闇", "やみ"), Ruby("間", "かん"), Ruby("に"))), listOf(ReadingFix(0, "闇間", "やみま", Reader.SUNG)))[0]
        assertEquals(listOf(Ruby("闇間", "やみま", Reader.SUNG), Ruby("に")), joined.parts)
        assertEquals("やみまに", joined.reading)
        // And splits what the dictionary read as one: 身体 からだ and 中 じゅう, not 身体中 しんたいちゅう.
        val whole = line(Ruby("身体中", "しんたいちゅう"), Ruby("が"))
        val split = Readings.corrected(listOf(whole), listOf(ReadingFix(0, "身体", "からだ", Reader.SUNG), ReadingFix(0, "中", "じゅう", Reader.SUNG)))[0]
        assertEquals(listOf(Ruby("身体", "からだ", Reader.SUNG), Ruby("中", "じゅう", Reader.SUNG), Ruby("が")), split.parts)
        assertEquals("からだじゅうが", split.reading)
        // Only when they read all of it: a kanji left without its reading would have none.
        assertEquals(whole, Readings.corrected(listOf(whole), listOf(ReadingFix(0, "身体", "からだ", Reader.SUNG)))[0])
        assertEquals(whole, Readings.corrected(listOf(whole), listOf(ReadingFix(0, "中", "じゅう", Reader.SUNG)))[0])
        assertEquals(whole, Readings.corrected(listOf(whole), listOf(ReadingFix(0, "身体", "からだ", Reader.SUNG), ReadingFix(0, "中", "ju", Reader.SUNG)))[0])
        // Kana between them stay, and so do those after.
        val between = line(Ruby("春"), Ruby("の"), Ruby("日々", "ひび"))
        assertEquals(between, Readings.corrected(listOf(between), listOf(ReadingFix(0, "日", "ひ", Reader.SUNG)))[0])
        val around = Readings.corrected(listOf(line(Ruby("夢見草", "ゆめみそう"), Ruby("よ"))), listOf(ReadingFix(0, "夢", "ゆめ", Reader.SUNG), ReadingFix(0, "見草", "みぐさ", Reader.SUNG)))[0]
        assertEquals(listOf(Ruby("夢", "ゆめ", Reader.SUNG), Ruby("見草", "みぐさ", Reader.SUNG), Ruby("よ")), around.parts)
        // A reading of kanji with kana among them that can't be laid over the kanji alone goes over all of it.
        val unlaid = line(Ruby("不本意", "ふほんい"), Ruby("な"), Ruby("現状", "げんじょう"))
        assertEquals(listOf(Ruby("不本意な現状", "いま", Reader.SUNG)), Readings.corrected(listOf(unlaid), listOf(ReadingFix(0, "不本意な現状", "いま", Reader.SUNG)))[0].parts)
        // As is one that reaches into a word without covering it, or has no kanji to read.
        assertEquals(unlaid, Readings.corrected(listOf(unlaid), listOf(ReadingFix(0, "意な現", "いなげん", Reader.SUNG), ReadingFix(0, "な", "に", Reader.SUNG)))[0])
        // A kanji the dictionary couldn't read takes the reading it's sung with.
        assertEquals(listOf(Ruby("踠", "もが", Reader.SUNG), Ruby("く")), Readings.corrected(listOf(line(Ruby("踠"), Ruby("く"))), listOf(ReadingFix(0, "踠", "もが", Reader.SUNG)))[0].parts)
        // A reading drawn out with ー, as a word from another language is sung: 狩人 as イェーガー.
        val drawn = Readings.corrected(listOf(line(Ruby("狩人", "かりゅうど"))), listOf(ReadingFix(0, "狩人", "イェーガー", Reader.SUNG)))[0]
        assertEquals(listOf(Ruby("狩人", "いぇーがー", Reader.SUNG)), drawn.parts)
        assertEquals("yeegaa", drawn.romanized)
        // And the rest of katakana's sounds for words from other languages.
        assertEquals(
            listOf("sheru", "jetto", "chekku", "wooku", "tsaa", "tsiitaa", "tsee", "tsoo", "tuu", "duu", "viinasu", "vee", "voo"),
            listOf("シェル", "ジェット", "チェック", "ウォーク", "ツァー", "ツィーター", "ツェー", "ツォー", "トゥー", "ドゥー", "ヴィーナス", "ヴェー", "ヴォー").map { Readings.romaji(it) }
        )
        // The first reading for a kanji is its own; another for the same kanji later is not.
        val twice = Readings.corrected(listOf(line(Ruby("君", "くん"))), listOf(ReadingFix(0, "君", "きみ", Reader.SUNG), ReadingFix(0, "君", "くん", Reader.SUNG)))[0]
        assertEquals(listOf(Ruby("君", "きみ", Reader.SUNG)), twice.parts)
    }

    @Test
    fun aFixMayStartOrEndInsideAPlainPartContainingUnreadKanji() {
        fun line(vararg parts: Ruby) = LineReading(parts.toList(), parts.joinToString("") { it.reading ?: it.text }, "")
        for (withUniDic in listOf(false, true)) {
            fun check() {
                // Unread 椰 is joined into the following plain text; the fix over 伽椰 still applies, and trailing plain text stays merged.
                val kayaLine = "貞ちゃん 伽椰ちゃん わんさか 黄泉の国 wonderland, hey"
                val kayaRead = Readings.of(listOf(kayaLine), Script.JAPANESE)
                val kaya = Readings.corrected(kayaRead, listOf(ReadingFix(0, "伽椰", "かや", Reader.SUNG))).single()
                assertEquals(
                    "$withUniDic",
                    listOf(
                        Ruby("貞", "さだ"), Ruby("ちゃん "), Ruby("伽椰", "かや", Reader.SUNG),
                        Ruby("ちゃん わんさか "), Ruby("黄泉", "よみ"), Ruby("の"), Ruby("国", "くに"), Ruby(" wonderland, hey"),
                    ),
                    kaya.parts,
                )
                // Copying a fix to repeated kanji still respects readOver, and 御伽 stays おとぎ.
                val repeated = Readings.corrected(
                    Readings.of(listOf("まるで御伽の話 伽椰ちゃん 伽椰ちゃん"), Script.JAPANESE),
                    listOf(ReadingFix(0, "伽椰", "かや", Reader.SUNG)),
                ).single()
                assertEquals("$withUniDic", 2, repeated.parts.count { it == Ruby("伽椰", "かや", Reader.SUNG) })
                assertTrue("$withUniDic", Ruby("御伽", "おとぎ") in repeated.parts)
                assertTrue("$withUniDic", repeated.parts.zipWithNext().none { (a, b) -> a.reading == null && b.reading == null })
                // Unread 逢 before a space is joined into the following plain text; the fix over 出逢 still applies.
                val deai = Readings.corrected(
                    Readings.of(listOf("出逢 いと同じ数 の"), Script.JAPANESE),
                    listOf(ReadingFix(0, "出逢", "であ", Reader.SUNG)),
                ).single()
                assertEquals(
                    "$withUniDic",
                    listOf(Ruby("出逢", "であ", Reader.SUNG), Ruby(" いと"), Ruby("同", "おな"), Ruby("じ"), Ruby("数", "かず"), Ruby(" の")),
                    deai.parts,
                )
                // correctedWhereKept applies a kept fix ending inside a plain unread-kanji part with no mid-reading cut.
                val (keptKaya, keptCut) = Readings.correctedWhereKept(kayaRead.single(), listOf(ReadingFix(0, "伽椰", "かや", Reader.SUNG)))
                assertEquals("$withUniDic", kaya.parts, keptKaya.parts)
                assertEquals("$withUniDic", emptyList<Int>(), keptCut.map { it.start })
            }
            if (withUniDic) TestUniDic.reading(::check) else check()
        }
        // A fix may start inside a plain part and span into a dictionary-read part.
        val leading = Readings.corrected(
            listOf(line(Ruby("あの椰"), Ruby("実", "み"))),
            listOf(ReadingFix(0, "椰実", "やしのみ", Reader.SUNG)),
        ).single()
        assertEquals(listOf(Ruby("あの"), Ruby("椰実", "やしのみ", Reader.SUNG)), leading.parts)
        // A fix wholly inside a plain part (middle, start, or end) leaves no empty pieces and re-joins untouched plain segments.
        val middle = Readings.corrected(listOf(line(Ruby("あの椰ちゃん"))), listOf(ReadingFix(0, "椰", "や", Reader.SUNG))).single()
        assertEquals(listOf(Ruby("あの"), Ruby("椰", "や", Reader.SUNG), Ruby("ちゃん")), middle.parts)
        val atStart = Readings.corrected(listOf(line(Ruby("椰ちゃん"))), listOf(ReadingFix(0, "椰", "や", Reader.SUNG))).single()
        assertEquals(listOf(Ruby("椰", "や", Reader.SUNG), Ruby("ちゃん")), atStart.parts)
        val atEnd = Readings.corrected(listOf(line(Ruby("あの椰"))), listOf(ReadingFix(0, "椰", "や", Reader.SUNG))).single()
        assertEquals(listOf(Ruby("あの"), Ruby("椰", "や", Reader.SUNG)), atEnd.parts)
        // Untouched plain pieces split by an unapplied fix are re-joined back together.
        val rejoined = Readings.corrected(
            listOf(line(Ruby("伽", "とぎ"), Ruby("椰ちゃん 逢ちゃん"))),
            listOf(ReadingFix(0, "伽椰", "かや", Reader.SUNG), ReadingFix(0, "逢", "bad", Reader.SUNG)),
        ).single()
        assertEquals(listOf(Ruby("伽椰", "かや", Reader.SUNG), Ruby("ちゃん 逢ちゃん")), rejoined.parts)
        // A plain-part fix is not copied to a dictionary-read part whose reading differs (御伽 stays おとぎ).
        val distinctRead = Readings.corrected(
            listOf(line(Ruby("伽ちゃん "), Ruby("御伽", "おとぎ"))),
            listOf(ReadingFix(0, "伽", "きゃ", Reader.SUNG)),
        ).single()
        assertEquals(listOf(Ruby("伽", "きゃ", Reader.SUNG), Ruby("ちゃん "), Ruby("御伽", "おとぎ")), distinctRead.parts)
        // correctedWhereKept applies a fix inside a plain part, re-joins untouched plain splits, and still reports true mid-reading cuts.
        val (plainKept, plainCut) = Readings.correctedWhereKept(line(Ruby("三本")), listOf(ReadingFix(0, "本", "ぼん", Reader.SUNG)))
        assertEquals(listOf(Ruby("三"), Ruby("本", "ぼん", Reader.SUNG)), plainKept.parts)
        assertEquals(emptyList<Int>(), plainCut.map { it.start })
        val (rejoinedKept, rejoinedCut) = Readings.correctedWhereKept(
            line(Ruby("伽", "とぎ"), Ruby("椰ちゃん 逢ちゃん")),
            listOf(ReadingFix(0, "伽椰", "かや", Reader.SUNG), ReadingFix(0, "逢", "bad", Reader.SUNG)),
        )
        assertEquals(listOf(Ruby("伽椰", "かや", Reader.SUNG), Ruby("ちゃん 逢ちゃん")), rejoinedKept.parts)
        assertEquals(emptyList<Int>(), rejoinedCut.map { it.start })
        val cutIntoPlain = line(Ruby("御伽", "おとぎ"), Ruby("椰ちゃん"))
        val (stillSame, stillCut) = Readings.correctedWhereKept(cutIntoPlain, listOf(ReadingFix(0, "伽椰", "かや", Reader.SUNG)))
        assertEquals(cutIntoPlain, stillSame)
        assertEquals(listOf(1 to 3), stillCut.map { it.start to it.end })
        val adjacent = line(Ruby("春"), Ruby("の"), Ruby("日々", "ひび"))
        val (sameAdjacent, cutAdjacent) = Readings.correctedWhereKept(adjacent, listOf(ReadingFix(0, "日", "か", Reader.SUNG)))
        assertEquals(adjacent, sameAdjacent)
        assertEquals(listOf(2 to 3), cutAdjacent.map { it.start to it.end })
        // Empty fix kanji is ignored, and fixes given out of order inside one plain part still split in order.
        val emptyFix = Readings.corrected(listOf(line(Ruby("あの椰と逢"))), listOf(ReadingFix(0, "", "x", Reader.SUNG))).single()
        assertEquals(listOf(Ruby("あの椰と逢")), emptyFix.parts)
        val outOfOrder = Readings.corrected(
            listOf(line(Ruby("あの椰と逢"))),
            listOf(ReadingFix(0, "逢", "あ", Reader.SUNG), ReadingFix(0, "椰", "や", Reader.SUNG)),
        ).single()
        assertEquals(listOf(Ruby("あの"), Ruby("椰", "や", Reader.SUNG), Ruby("と"), Ruby("逢", "あ", Reader.SUNG)), outOfOrder.parts)
    }

    @Test
    fun wordsTheDictionaryReadsAsPartOfAnotherAreReadAsTheyStand() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            // A suffix after a mark, not a noun: 心 after 走れ! is こころ, and 君 after ( is きみ.
            assertEquals("$withUniDic", "はしれ!こころにきめた", read("走れ!心に決めた"))
            assertEquals("$withUniDic", "あめ (きみのこえ)", read("雨 (君の声)"))
            // But a suffix after a word stays one: 運転手 is うんてんしゅ, 飛び方 とびかた, 4時 よじ; and so does a prefix before kanji, 前前前世.
            assertEquals("$withUniDic", "うんてんしゅ", read("運転手"))
            assertEquals("$withUniDic", "だんすてをあげる", read("ダンス手を上げる"))
            assertEquals("$withUniDic", "かしゅをしる", read("歌手を知る"))
            // Katakana to its edges, ァ and ヺ, and its long mark, as in ファン and ダンサー.
            assertEquals("$withUniDic", "だんさーてをあげる", read("ダンサー手を上げる"))
            assertEquals("$withUniDic", "ふぁんてをふる", read("ファン手を振る"))
            assertEquals("$withUniDic", "ヺてをあげる", read("ヺ手を上げる"))
            // Only before を: with nothing after, it's left as the dictionary reads it.
            assertEquals("$withUniDic", "だんすしゅ", read("ダンス手"))
            assertEquals("$withUniDic", "とびかたをしる", read("飛び方を知る"))
            assertTrue("$withUniDic", read("4時に").endsWith("じに"))
            assertTrue("$withUniDic", read("10年後に").endsWith("ねんごに"))
            assertTrue("$withUniDic", read("前前前世から").startsWith("ぜんぜんぜん"))
            // 君 after anything but a name is きみ; after one, くん.
            assertEquals("$withUniDic", "なんどきみとみた", read("何度君と見た"))
            assertTrue("$withUniDic", read("太郎君と").endsWith("くんと"))
            assertTrue("$withUniDic", read("ケンジ君と").endsWith("くんと"))
            // The katakana name range includes its first letter and its last, and a long mark.
            assertTrue("$withUniDic", read("ファ君と").endsWith("くんと"))
            assertTrue("$withUniDic", read("ヺ君と").endsWith("くんと"))
            assertTrue("$withUniDic", read("カー君と").endsWith("くんと"))
            // A middle dot is not katakana. 君 after that word is きみ, not くん.
            assertTrue("$withUniDic", read("フ・君と").endsWith("きみと"))
            // 愛して and 楽して are verbs, not an adjective's stem: あいして, not いとして.
            assertEquals("$withUniDic", "そのときは あいしてる", read("その時は 愛してる"))
            assertEquals("$withUniDic", "らくしていきる", read("楽して生きる"))
            assertEquals("$withUniDic", "いとしいひと", read("愛しい人"))
            // 何 before d, t or n is なん; before the rest, なに.
            assertEquals("$withUniDic", "なんでもいい", read("何でもいい"))
            assertEquals("$withUniDic", "なんのために", read("何のために"))
            assertEquals("$withUniDic", "なにもない", read("何もない"))
            assertEquals("$withUniDic", "なにがほしい", read("何が欲しい"))
            // 色 after one kanji or kana is いろ; after a word of more kanji, しょく.
            assertEquals("$withUniDic", "なみだいろのはな", read("涙色の花"))
            assertEquals("$withUniDic", "ちほうしょく", read("地方色"))
        }
    }

    @Test
    fun kanaAfterAKanjiWrittenInKatakanaAreReadAsIfInHiragana() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            assertEquals("$withUniDic", "よるにまぎれ", read("夜ニ紛レ").reading)
            assertEquals("$withUniDic", listOf(Ruby("夜", "よる"), Ruby("ニ"), Ruby("紛", "まぎ"), Ruby("レ")), read("夜ニ紛レ").parts)
            assertEquals("$withUniDic", "こえもとどかない", read("声モ届カナイ").reading)
            // Two such words in one line: each is read, and the second still starts where the first ended.
            assertEquals(
                "$withUniDic",
                if (withUniDic) "よるにまぎれてせいもとどかない" else "よるにまぎれてごえもとどかない",
                read("夜ニ紛レテ声モ届カナイ").reading,
            )
            // A word in katakana after a kanji is still that word.
            assertEquals("$withUniDic", listOf(Ruby("夏", "なつ"), Ruby("アイス")), read("夏アイス").parts)
        }
    }

    @Test
    fun numbersRunIntoTheCountersAfterThemAsTheyreSaid() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            // 十, 八 and 一 run into k, s, t and h; 六 and 百 into k and h, and h is then p.
            assertEquals("$withUniDic", "じゅっかい", read("十回"))
            assertEquals("$withUniDic", "はっさい", read("八歳"))
            assertEquals("$withUniDic", "ろっぽん", read("六本"))
            assertEquals("$withUniDic", "なんびゃっかい", read("何百回"))
            assertEquals("$withUniDic", "ろくさい", read("六歳"))
            // Nor into another number, or a counter they don't run into.
            assertEquals("$withUniDic", "じゅうさん", read("十三"))
            assertEquals("$withUniDic", "じゅうじに", read("十時に"))
            // 百 and 千 after a number sound with it: さんびゃく, ろっぴゃく, はっせん, なんぜん.
            assertEquals("$withUniDic", "さんびゃくねん", read("三百年"))
            assertEquals("$withUniDic", "ろっぴゃく", read("六百"))
            assertEquals("$withUniDic", "はっせんねん", read("八千年"))
            assertEquals("$withUniDic", "なんぜんかい", read("何千回"))
            assertEquals("$withUniDic", "にひゃく", read("二百"))
            // 万 and 億 do not. 三 stays さん, and 何 stays なん.
            assertEquals("$withUniDic", "さんまん", read("三万"))
            assertEquals("$withUniDic", "なんおく", read("何億"))
            // 色 is a colour, not a counter, so 十 does not run into it.
            assertEquals("$withUniDic", "じゅういろ", read("十色"))
            assertEquals("$withUniDic", "はちいろ", read("八色"))
            // A counter of more than one character, as the dictionary has it, runs in too; a kana that is not a kanji is no counter.
            assertEquals("$withUniDic", "じゅっかげつ", read("十ヶ月"))
            assertEquals("$withUniDic", "いっしゅうかん", read("一週間"))
            assertEquals("$withUniDic", "いっぷんかん", read("一分間"))
            assertEquals("$withUniDic", "じゅうこ", read("十こ"))
            assertEquals("$withUniDic", "にぶんのいち", read("二分の一"))
        }
    }

    @Test
    fun countersSoundOtherwiseAfterN() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            // After さん and なん, 本, 杯, 匹, 階 and 歩 are said with a voice or a p.
            assertEquals("$withUniDic", "さんぼんのはな", read("三本の花"))
            assertEquals("$withUniDic", "なんがいまで", read("何階まで"))
            assertEquals("$withUniDic", "さんばいめ", read("三杯目"))
            assertEquals("$withUniDic", "さんびきのねこ", read("三匹の猫"))
            assertEquals("$withUniDic", "さんぽすすんで", read("三歩進んで"))
            // After よん they're as written, but for 分, which is ぷん after any ん.
            assertEquals("$withUniDic", "よんほん", read("四本"))
            assertEquals("$withUniDic", "よんぷん", read("四分"))
            assertEquals("$withUniDic", "あとさんぷんで", read("あと三分で"))
            // Counters that don't change stay: 三回 さんかい.
            assertEquals("$withUniDic", "さんかいめ", read("三回目"))
            // A word after a number that doesn't count it stays as it is: 八方向 はちほうこう.
            assertEquals("$withUniDic", "はちほうこうに", read("八方向に"))
            assertEquals("$withUniDic", "ろくほうこう", read("六方向"))
        }
    }

    @Test
    fun aDayOfTimeKeepsTheReadingOverEachKanji() {
        fun check() {
            assertEquals(listOf(Ruby("一", "いち"), Ruby("日", "にち"), Ruby("を")), reading("一日を").parts)
            assertEquals(Ruby("一日", "ついたち"), reading("一日生まれ").parts.first())
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun theFirstOfTheMonthHasADateCueAndOneDayDoesNot() {
        val readings = mapOf(
            "1日付け" to "ついたちづけ", "１日生まれ" to "ついたちうまれ", "一日生まれ" to "ついたちうまれ",
            "1日未明" to "ついたちみめい", "1日早朝" to "ついたちそうちょう", "1日午前" to "ついたちごぜん",
            "1日正午" to "ついたちしょうご", "1日午後" to "ついたちごご",
            "今月の1日" to "こんげつのついたち", "6月の1日" to "6がつのついたち", "毎月の1日に" to "まいつきのついたちに",
            "1日に" to "1にちに", "1日間" to "1にちかん", "1日限り" to "1にちかぎり", "1日目" to "1にちめ",
            "2025年の1日" to "2025ねんの1にち", "水曜日の1日" to "すいようびの1にち",
            "1日生まれた" to "1にちうまれた", "1日付けて" to "1にちつけて", "1日間生まれ" to "1にちかんうまれ",
            "11日生まれ" to "11にちうまれ", "1日中" to "いちにちじゅう", "1日1回" to "1にち1かい"
        )
        val wrong = mutableListOf<String>()
        for (line in readings.keys) {
            val actual = listOf(reading(line).reading, TestUniDic.reading { reading(line).reading })
            if (actual.any { it != readings[line] }) wrong += "$line: $actual, want ${readings[line]}"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun aNumberBeforeACounterIsSaidAsJapaneseSaysItThere() {
        // Issue #1569: a digit before some counters is said otherwise than alone, 4時 よじ, not よんじ. Each line's kana, then
        // its romaji as said and as typed, which are the same but for ようか.
        val said = mapOf(
            "4時14分" to "よじ14ぷん yoji 14pun", "1日中" to "いちにちじゅう ichinichijuu",
            "十七時" to "じゅうしちじ juushichiji", "二十四時" to "にじゅうよじ nijuuyoji",
            "二十七日" to "にじゅうしちにち nijuushichinichi",
            "17日" to "じゅうしちにち juushichinichi", "19日" to "じゅうくにち juukunichi",
            "1,004年" to "せんよねん sen'yonen", "１，００４年" to "せんよねん sen'yonen",
            // Hours, and the hour as the last word of a longer number.
            "4時" to "よじ yoji", "7時" to "しちじ shichiji", "9時" to "くじ kuji", "14時" to "じゅうよじ juuyoji",
            "17時" to "じゅうしちじ juushichiji", "19時" to "じゅうくじ juukuji", "24時" to "にじゅうよじ nijuuyoji",
            "４時" to "よじ yoji", "１４時" to "じゅうよじ juuyoji", "四時" to "よじ yoji", "十四時" to "じゅうよじ juuyoji",
            "4時に" to "よじに yoji ni",
            // Months, which the dictionaries already say so.
            "4月" to "しがつ shigatsu", "7月" to "しちがつ shichigatsu", "9月" to "くがつ kugatsu",
            // People and years.
            "4人" to "よにん yonin", "14人" to "じゅうよにん juuyonin", "4年" to "よねん yonen",
            "2024年" to "にせんにじゅうよねん nisennijuuyonen", "3804年" to "さんぜんはっぴゃくよねん sanzenhappyakuyonen",
            "1604年" to "せんろっぴゃくよねん senroppyakuyonen", "9374年" to "きゅうせんさんびゃくななじゅうよねん kyuusensanbyakunanajuuyonen",
            // Days: the same words for the day of the month and for so many days.
            "2日" to "ふつか futsuka", "3日" to "みっか mikka", "4日" to "よっか yokka", "5日" to "いつか itsuka",
            "6日" to "むいか muika", "7日" to "なのか nanoka", "8日" to "ようか yooka youka", "9日" to "ここのか kokonoka",
            "10日" to "とおか tooka", "14日" to "じゅうよっか juuyokka", "20日" to "はつか hatsuka", "24日" to "にじゅうよっか nijuuyokka",
            "2日間" to "ふつかかん futsukakan", "二十四日" to "にじゅうよっか nijuuyokka",
            // The first of a month is ついたち after the month.
            "5月1日" to "5がつついたち 5gatsu tsuitachi", "4月1日に" to "しがつついたちに shigatsu tsuitachi ni",
            "毎月1日" to "まいつきついたち maitsuki tsuitachi"
        )
        // 付 marks a date even without a month. 1日間 counts a day, and 1日に alone can mean either.
        val kanaOnly = mapOf(
            "1日付" to "ついたちづけ", "1日間" to "1にちかん", "1日に" to "1にちに",
            "十七日" to "じゅうしちにち", "十九日" to "じゅうくにち", "二十九日" to "にじゅうくにち",
            "27日" to "にじゅうしちにち", "29日" to "にじゅうくにち",
            "一日中" to "いちにちじゅう", "１日中" to "いちにちじゅう", "1日中に" to "いちにちじゅうに",
            // The 1 in 十1 ends a number. It cannot start the word for all day.
            "十1日中" to "じゅう1にちちゅう", "二十１日中" to "にじゅう1にちちゅう",
            // These are words that start with 日, even when its sound is にち.
            "4日記" to "4にっき", "10日曜" to "10にちよう",
            "3時" to "3じ", "12時" to "12じ", "12日" to "12にち", "11日" to "11にち", "30日" to "30にち", "100日" to "100にち",
            "04時" to "04じ", "10004年" to "10004ねん", "5人" to "5にん", "1.4時" to "1.4じ", "1.5日" to "1.5にち",
            "1日1回" to "1にち1かい", "毎日1日" to "まいにち1にち", "今日は1日中" to "きょうはいちにちじゅう"
        )
        // Every line that reads otherwise, so one run shows them all.
        val wrong = mutableListOf<String>()
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            for ((line, expected) in said) {
                val romaji = expected.substringAfter(' ')
                // ようか is said yooka and typed youka; the rest are typed as said.
                val (spoken, typed) = if (romaji.endsWith(" youka")) romaji.substringBefore(" youka") to "youka" else romaji to romaji
                val got = read(line)
                val reads = "${got.reading} ${got.romanized} ${got.typed}"
                if (reads != "${expected.substringBefore(' ')} $spoken $typed") wrong += "$line ${if (withUniDic) "UniDic" else "IPADIC"}: $reads"
            }
            for ((line, kana) in kanaOnly) {
                val got = read(line).reading
                if (got != kana) wrong += "$line ${if (withUniDic) "UniDic" else "IPADIC"}: $got"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun aHalfAndEnoughBeforeATimeAreMinutes() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            assertEquals("$withUniDic", "にふんごにきた", read("二分後に来た"))
            assertEquals("$withUniDic", "じゅっぷんまえ", read("十分前"))
            assertEquals("$withUniDic", "ごふんまえ", read("五分前"))
            // 何 counting minutes is なん, as it is before any counter: なんぷん, not なにふん.
            assertEquals("$withUniDic", "なんぷんまえ", read("何分前"))
            assertEquals("$withUniDic", "なんぷんいない", read("何分以内"))
            // Before anything else, 十分 is enough, and 二分 a half.
            assertEquals("$withUniDic", "じゅうぶんだよ", read("十分だよ"))
            assertEquals("$withUniDic", "にぶんする", read("二分する"))
            // A word that only ends in 分 is no number of minutes: 随分前 ずいぶんまえ.
            assertEquals("$withUniDic", "ずいぶんまえに", read("随分前に"))
            // 分 after a number after 寸 or 割 is a tenth, ぶ.
            assertEquals("$withUniDic", "よんすんよんぶ", read("四寸四分"))
            assertEquals("$withUniDic", "ごわりごぶ", read("五割五分"))
        }
    }

    @Test
    fun minutesAfterANumberInDigitsSoundAsItsLastWordMakesThem() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            // Issue #1478: 30分 was 30ふん, but it's said さんじゅっぷん, as 十分前 is じゅっぷんまえ.
            val line = read("10人と30分")
            assertEquals("$withUniDic", "10にんと30ぷん", line.reading)
            assertEquals("$withUniDic", "10nin to 30pun", line.romanized)
            assertEquals("$withUniDic", listOf(Ruby("30"), Ruby("分", "ぷん")), read("30分").parts)
            // A digit alone stays as written too, Issue #1548: 1分 1ぷん, 5分 5ふん.
            val said = mapOf(
                "1分" to "1ぷん", "3分" to "3ぷん", "5分" to "5ふん", "10分" to "10ぷん", "30分" to "30ぷん",
                "１分" to "1ぷん", "３分" to "3ぷん", "５分" to "5ふん", "１０分" to "10ぷん", "３０分" to "30ぷん",
                // By the number's last word: いち, さん, よん, ろく, はち and じゅう run into it, に, ご, なな and きゅう don't.
                "11分" to "11ぷん", "12分" to "12ふん", "13分" to "13ぷん", "14分" to "14ぷん", "15分" to "15ふん",
                "16分" to "16ぷん", "17分" to "17ふん", "18分" to "18ぷん", "19分" to "19ふん", "24分" to "24ぷん",
                "90分" to "90ぷん", "９０分" to "90ぷん",
                // ひゃく, せん, まん and おく run into it too; ちょう, past what a song counts, and ぜろ don't.
                "100分" to "100ぷん", "300分" to "300ぷん", "1000分" to "1000ぷん", "20000分" to "20000ぷん",
                "100000000000分" to "100000000000ぷん", "1000000000000分" to "1000000000000ふん", "0分" to "0ふん", "00分" to "00ふん",
                // After a decimal point each digit is said alone: 1.10 is いってんいちぜろ.
                "1.10分" to "1.10ふん", "1.13分" to "1.13ぷん", "1.5分" to "1.5ふん", "1.1分" to "1.1ぷん",
                // A full-width point too, and full-width digits on either side: the number stays whole, Issue #1547.
                "1．10分" to "1．10ふん", "１．５０分" to "1．50ふん", "１.５０分" to "1.50ふん", "１．１分" to "1．1ぷん", "１．５分" to "1．5ふん",
                // Minutes before 後 and 間 too, but a fraction is ぶん, and 分かる is another word.
                "10分後" to "10ぷんご", "30分間" to "30ぷんかん", "30分の1" to "30ぶんの1", "30分かる" to "30わかる",
                // Before の and a word, the dictionaries read ぶん, but it's minutes: 10分の休み is ten minutes' rest.
                "10分の休み" to "10ぷんのやすみ", "30分の電車" to "30ぷんのでんしゃ", "12分の休み" to "12ふんのやすみ",
                "１０分の休み" to "10ぷんのやすみ", "3分の休み" to "3ぷんのやすみ", "1分の休み" to "1ぷんのやすみ",
                // Before の and a number it's a fraction, ぶん; so it is where the line ends after の, and after a kanji number.
                "3分の2" to "3ぶんの2", "10分の1秒" to "10ぶんの1びょう", "30分の三" to "30ぶんのさん",
                "分の" to "ぶんの", "百分の一" to "ひゃくぶんのいち", "10分の" to "10ぶんの", "十分の休み" to "じゅうぶんのやすみ",
            )
            said.forEach { (written, kana) -> assertEquals("$withUniDic $written", kana, read(written).reading) }
            // 分 after a number after 割 is still a tenth, ぶ; and 数分, some minutes, has no number in digits.
            assertTrue("$withUniDic", read("5割30分").reading.endsWith("30ぶ"))
            assertEquals("$withUniDic", read("数分後").reading, read("数分後").reading.replace("ぷん", "ふん"))
            assertEquals("$withUniDic", "5fun", read("5分").romanized)
            assertEquals("$withUniDic", "10pun no yasumi", read("10分の休み").romanized)
            assertEquals("$withUniDic", "15fun", read("15分").romanized)
            assertEquals("$withUniDic", "3ji 24pun", read("3時24分").romanized)
        }
        fun word() = Readings.words("３０分", Script.JAPANESE).single()
        assertEquals("30ぷん", word().reading)
        assertEquals("30pun", TestUniDic.reading(::word).romanized)
    }

    @Test
    fun minutesBeforeNoAndAWordAreToldFromAFraction() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            // Before a number that counts something, in digits or kanji, it's a fraction: 4分の3拍子 is three-four time.
            val fractions = mapOf(
                "4分の3拍子" to "4ぶんの3びょうし", "4分の4拍子" to "4ぶんのしびょうし", "5分の4拍子" to "5ぶんのしびょうし",
                "3分の2人" to "3ぶんのふたり", "3分の二人" to "3ぶんのふたり", "2分の1人前" to "2ぶんの1にんまえ",
                "3分の1回" to "3ぶんの1かい", "4分の1世紀" to "4ぶんの1せいき",
                // Past a space too, and where a mark ends the phrase after の it can't be told, as where the line ends.
                "3分の 1" to "3ぶんの 1", "3分の　1" to "3ぶんの　1", "3分の、1" to "3ぶんの、1", "3分の、" to "3ぶんの、",
                "10分の!" to "10ぶんの!", "10分の〜" to "10ぶんの〜",
                // A number in kana, or one asked for.
                "3分のいち" to "3ぶんのいち", "3分のひとつ" to "3ぶんのひとつ", "3分の何" to "3ぶんのなに",
                // A tenth after 割 or 寸 is still ぶ.
                "5割3分の休み" to "5わり3ぶのやすみ", "1寸5分の差" to "1すん5ぶのさ",
                "1.5分の1" to "1.5ぶんの1",
            )
            fractions.forEach { (written, kana) -> assertEquals("$withUniDic $written", kana, read(written).reading) }
            assertTrue("$withUniDic", read("3分の1日").reading.startsWith("3ぶんの"))
            // Before a word, past a space, or in katakana, it's minutes; a word the fraction read as its suffix is read alone.
            val minutes = mapOf(
                "駅まで10分の道" to "えきまで10ぷんのみち", "10分の数" to "10ぷんのかず", "10分の 休み" to "10ぷんの やすみ",
                "10分のバス" to "10ぷんのばす",
                "1.5分の休み" to "1.5ふんのやすみ", "1.1分の休み" to "1.1ぷんのやすみ", "１．１分の休み" to "1．1ぷんのやすみ",
            )
            minutes.forEach { (written, kana) -> assertEquals("$withUniDic $written", kana, read(written).reading) }
            assertEquals("$withUniDic", listOf(Ruby("駅", "えき"), Ruby("まで10"), Ruby("分", "ぷん"), Ruby("の"), Ruby("道", "みち")), read("駅まで10分の道").parts)
        }
    }

    @Test
    fun aSpanOfMinutesReadsAidaAndOtherUsesOfTheKanjiStayAsTheyWere() {
        for (withUniDic in listOf(false, true)) {
            val cases = mapOf(
                "10分の間" to "10ぷんのあいだ", "30分の間" to "30ぷんのあいだ", "時間" to "じかん",
                "間に合う" to "まにあう", "人間" to "にんげん", "この間" to "このかん"
            )
            for ((line, kana) in cases) {
                val read = if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)
                assertEquals("$withUniDic $line", kana, read.reading)
            }
        }
    }

    @Test
    fun aNumberInDigitsStaysAsWrittenAndItsCounterFollowsItsLastSound() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            // Issue #1548: 5分 was ごふん and 15分 15ふん. A digit alone stays a digit, as longer numbers do, half or full width.
            val said = mapOf(
                "5分" to "5ふん", "５分" to "5ふん", "1歩" to "1ぽ", "8回" to "8かい", "6月の雨" to "6がつのあめ", "3時に" to "3じに",
                "１歩" to "1ぽ", "15分" to "15ふん", "1回" to "1かい",
                // Where the counter makes the number another word it's said so: ひとつ, ふたり, しがつ.
                "1つ" to "ひとつ", "2人" to "ふたり", "4月" to "しがつ",
                // A digit with no counter after it reads as it did.
                "２" to "に",
            )
            said.forEach { (written, kana) -> assertEquals("$withUniDic $written", kana, read(written).reading) }
            assertEquals("$withUniDic", "5fun", read("５分").romanized)
            assertEquals("$withUniDic", "1po zutsu", read("1歩ずつ").romanized)
            // The ruby is over the counter only, as over 30分.
            assertEquals("$withUniDic", listOf(Ruby("6"), Ruby("月", "がつ")), read("6月").parts)
            assertEquals("$withUniDic", listOf(Ruby("１"), Ruby("歩", "ぽ")), read("１歩").parts)
        }
    }

    @Test
    fun aNumberWithAPointStaysWholeWithItsCounter() {
        for (withUniDic in listOf(false, true)) {
            fun check() {
                // Issue #1559: 1234.5円 read as 1234. and 5円, and only 5円 was a word.
                val line = reading("値段は1234.5円")
                assertEquals("$withUniDic", "ねだんは1234.5えん", line.reading)
                assertEquals("$withUniDic", listOf(Ruby("値段", "ねだん"), Ruby("は1234.5"), Ruby("円", "えん")), line.parts)
                val word = Readings.words("値段は1234.5円", Script.JAPANESE).last()
                assertEquals("$withUniDic", "1234.5円", word.text)
                assertEquals("$withUniDic", "1234.5円", word.lookup)
                val wide = Readings.words("１２３４．５円", Script.JAPANESE).single()
                assertEquals("$withUniDic", "１２３４．５円", wide.text)
                assertEquals("$withUniDic", "1234.5円", wide.lookup)
                assertEquals("$withUniDic", "1234．5えん", reading("１２３４．５円").reading)
                // A lone digit after the point counts nothing on its own: 1.2人 isn't 1. and ふたり, nor ２．２人 に． and ふたり.
                assertEquals("$withUniDic", "1.2にん", reading("1.2人").reading)
                assertEquals("$withUniDic", "2．2にん", reading("２．２人").reading)
                assertEquals("$withUniDic", "1.4じかん", reading("1.4時間").reading)
                assertEquals("$withUniDic", "2.2人", Readings.words("２．２人", Script.JAPANESE).single().lookup)
                // A point not between two digits ends a sentence or starts a number: those read as they did.
                assertEquals("$withUniDic", "それは1234.", reading("それは1234.").reading)
                assertEquals("$withUniDic", "5円", Readings.words(".5円", Script.JAPANESE).single().text)
                assertEquals("$withUniDic", "5円", Readings.words("1234. 5円", Script.JAPANESE).single().text)
                assertEquals("$withUniDic", "おわり.10ぷん", reading("終わり.10分").reading)
                assertEquals("$withUniDic", "おわり.よじ", reading("終わり.4時").reading)
            }
            if (withUniDic) TestUniDic.reading(::check) else check()
        }
    }

    @Test
    fun whatBeforeACounterIsNan() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            mapOf("何本" to "なんぼん", "何回" to "なんかい", "何匹" to "なんびき", "何杯" to "なんばい", "何階" to "なんがい", "何人" to "なんにん")
                .forEach { (line, kana) -> assertEquals("$line $withUniDic", kana, read(line)) }
        }
    }

    @Test
    fun aKanjiWithAClassicalEndingIsReadAsTheClassicalVerb() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            // 晴るる and 流る, not はれるる and ながれる.
            assertEquals("$withUniDic", "はるるそら", read("晴るる空").reading)
            assertTrue("$withUniDic", Ruby("晴", "は") in read("晴るる空").parts)
            assertEquals("$withUniDic", "ながるかわ", read("流る川").reading)
            // The modern verb, written so, stays.
            assertEquals("$withUniDic", "はれるそら", read("晴れる空").reading)
            assertEquals("$withUniDic", "ながれるかわ", read("流れる川").reading)
            // And so does one whose れ is in its kanji, as the dictionary has it: 洒落る is しゃれる, not しゃる.
            assertEquals("$withUniDic", "しゃれる", read("洒落る").reading)
            assertEquals("$withUniDic", "しゃれるふく", read("洒落る服").reading)
            // The same for each verb JMdict writes so and reads one way only: 小洒落る. (黄昏る is たそがる too.)
            assertEquals("$withUniDic", "こじゃれる", read("小洒落る").reading)
        }
    }

    @Test
    fun aNounUniDicKnowsIsNotASuffixToTheWordBefore() {
        TestUniDic.reading {
            // IPADIC takes these for suffixes after the noun before them; UniDic reads them as the nouns they are.
            assertEquals("すてきなざわめきこころに", reading("素敵なざわめき心に").reading)
            assertEquals("ぼくらてをたたいて", reading("僕ら手を叩いて").reading)
            assertEquals("いつかひがのぼる", reading("いつか日が昇る").reading)
            // A suffix said with a voice after a noun it's part of stays: ガラス玉, and 一番星.
            assertEquals("がらすだま", reading("ガラス玉").reading)
            assertEquals("いちばんぼしを", reading("一番星を").reading)
            // Also after a plain noun in hiragana, which only a pronoun or a word like いつか keeps it from.
            assertEquals("しゃぼんだま", reading("しゃぼん玉").reading)
            // After a number it counts.
            assertEquals("さんにんで", reading("三人で").reading)
        }
    }

    @Test
    fun aHandAfterAPronounIsAHandNotASuffix() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            // IPADIC takes 手 for the suffix of a person, しゅ, after 僕ら: it is the hand, before any particle.
            assertEquals("$withUniDic", "ぼくらてをたたいて", read("僕ら手を叩いて"))
            assertEquals("$withUniDic", "ぼくらてがふるえる", read("僕ら手が震える"))
            // A suffix a pronoun does take stays: あなた方, 私達 わたしたち.
            assertEquals("$withUniDic", "あなたかたは", read("あなた方は"))
            assertEquals("$withUniDic", "わたしたちは", read("私達は"))
        }
    }

    @Test
    fun aSuffixSaidWithAVoiceAfterAWordItCantJoinIsTheNounItIsAlone() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            // 日 after いつか and いつの is a day, ひ, not the び of a word's second half.
            assertEquals("$withUniDic", "いつかひがのぼる", read("いつか日が昇る"))
            assertEquals("$withUniDic", "いつのひも", read("いつの日も"))
            // 星 after how many times is a star, ほし, as it's after 一度 or いちど.
            assertEquals("$withUniDic", "いちどほしに", read("一度星に"))
            assertEquals("$withUniDic", "もいちどほしにひかれ", read("もいちど星にひかれ"))
            assertEquals("$withUniDic", "なんどほしに", read("何度星に"))
            // After a word it's the second half of, it stays: 一番星, ガラス玉, and 日 after a kanji.
            assertEquals("$withUniDic", "いちばんぼしを", read("一番星を"))
            assertEquals("$withUniDic", "がらすだま", read("ガラス玉"))
            // 一度 and 星 as words: 一度だけ stays.
            assertEquals("$withUniDic", "いちどだけ", read("一度だけ"))
        }
    }

    @Test
    fun aKanjiAfterAVerbIsNotANameForHito() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            // 等 is ひとし, a name, but after a verb it's など.
            assertEquals("$withUniDic", "かなうなど", read("叶う等"))
            assertEquals("$withUniDic", "かなうなど…", read("叶う等…"))
        }
        // Where it follows a surname it's the name.
        assertEquals("やまだひとし", reading("山田等").reading)
    }

    @Test
    fun aNounAfterANumberAndACounterIsSaidWithAVoice() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            assertEquals("$withUniDic", "せんぼんざくら よるにまぎれ", read("千本桜 夜ニ紛レ"))
            assertEquals("$withUniDic", "ひゃっぽんざくらがさく", read("百本桜が咲く"))
            assertEquals("$withUniDic", "かたるにまいば", read("騙る二枚刃"))
            // One word, as it's spelled in romaji and over the kanji.
            val word = if (withUniDic) TestUniDic.reading { reading("千本桜") } else reading("千本桜")
            assertEquals("$withUniDic", listOf(Ruby("千本桜", "せんぼんざくら")), word.parts)
            assertEquals("$withUniDic", "senbonzakura", word.romanized)
            val blade = if (withUniDic) TestUniDic.reading { reading("二枚刃") } else reading("二枚刃")
            assertEquals("$withUniDic", listOf(Ruby("二枚刃", "にまいば")), blade.parts)
            // 桜 and 刃 after anything else are as they are alone.
            assertEquals("$withUniDic", "はるのさくら", read("春の桜"))
            assertEquals("$withUniDic", "さくらがさく", read("桜が咲く"))
            // Nor after a word of more than one kanji that is no number and counter.
            assertEquals("$withUniDic", "せかいさくら", read("世界桜"))
            assertEquals("$withUniDic", "はのひかり", read("刃の光"))
        }
    }

    @Test
    fun aThousandNightsIsSenYaWhateverNameUniDicHasForIt() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            assertEquals("$withUniDic", "ひとりまうせんや", read("一人舞う千夜"))
            assertEquals("$withUniDic", "さんやのつき", read("三夜の月"))
        }
    }

    @Test
    fun wordsJmdictListsAreReadAsItReadsThem() {
        // Read from the file again, and its header is no word.
        Readings.listed = null
        val table = Readings.jmdict
        assertTrue(table.isNotEmpty() && table.keys.none { it.startsWith("#") })
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            // Pieces that make a word JMdict reads one way only: 体中 からだじゅう, 水車小屋 すいしゃごや.
            assertEquals("$withUniDic", "からだじゅうがあつい", read("体中が熱い").reading)
            assertEquals("$withUniDic", "すいしゃごや", read("水車小屋").reading)
            assertTrue("$withUniDic", Ruby("体中", "からだじゅう") in read("体中が").parts)
            // A verb is looked up as the dictionary writes it, and keeps the ending the line gives it.
            assertEquals("$withUniDic", "にくづいた", read("肉付いた").reading)
            // Not out of part of a piece, 一人舞 out of 一人舞う, nor a word ending in a particle, 今日は.
            assertEquals("$withUniDic", "ひとりまう", read("一人舞う").reading)
            assertEquals("$withUniDic", "きょうははれ", read("今日は晴れ").reading)
            // Nor one piece alone the dictionary reads as a word it knows: 上野 is うえの, not JMdict's こうずけ.
            assertEquals("$withUniDic", "うえののはな", read("上野の花").reading)
            // Nor the start of a longer word in kanji: 一重 is ひとえ, but 一重項 is いちじゅうこう.
            assertEquals("$withUniDic", "いちじゅうこう", read("一重項").reading)
            // A number that ends a line, or goes on in kana or into a verb, is the word JMdict reads.
            assertEquals("$withUniDic", "ひとこきゅう", read("一呼吸").reading)
            assertEquals("$withUniDic", "ひとこきゅうおいて", read("一呼吸おいて").reading)
            assertEquals("$withUniDic", "ひとこきゅうおいて", read("一呼吸置いて").reading)
            assertEquals("$withUniDic", "いちにんのりじてんしゃ", read("一人乗り自転車").reading)
            // A word that starts with no number goes on as JMdict reads it: 保湿 of 保湿剤.
            assertEquals("$withUniDic", "ほしつざい", read("保湿剤").reading)
            // Kana end a word, so a verb before a noun in kanji is still the word JMdict reads: 目醒める時.
            assertEquals("$withUniDic", "めざめるとき", read("目醒める時").reading)
        }
        assertEquals(listOf(Reader.JMDICT), Readings.words("水車小屋", Script.JAPANESE).single().by)
        // Without the table, as when it's made, the dictionaries read the word.
        Readings.listed = emptyMap()
        try {
            assertEquals("からだちゅうが", reading("体中が").reading)
            // A word listed as its pieces read it stays those pieces.
            Readings.listed = mapOf("花火大会" to reading("花火大会").reading)
            assertTrue(Readings.words("花火大会", Script.JAPANESE).none { Reader.JMDICT in it.by })
        } finally {
            Readings.listed = null
        }
    }

    @Test
    fun aNumberSaidBeforeItsCounterKeepsItsSoundWhereTheSongsWordsReadTheCounter() {
        // The song's words read 時 じ, inside our one word 4時 よじ: the 4 keeps the rest of it, よ, as it isn't said as written.
        for (withUniDic in listOf(false, true)) {
            fun fixed(line: String, kanji: String, kana: String): LineReading {
                fun read() = Readings.corrected(Readings.of(listOf(line), Script.JAPANESE), listOf(ReadingFix(0, kanji, kana, Reader.SUNG))).single()
                return if (withUniDic) TestUniDic.reading(::read) else read()
            }
            val hour = fixed("だが 4時44分", "時", "じ")
            assertEquals("$withUniDic", listOf("だが よじ44ぷん", "daga yoji 44pun", "daga yoji 44pun"), listOf(hour.reading, hour.romanized, hour.typed))
            assertEquals("$withUniDic", listOf(Ruby("4", "よ"), Ruby("時", "じ", Reader.SUNG)), hour.parts.filter { it.text in setOf("4", "時") })
            assertEquals("$withUniDic", "juuyoji", fixed("14時", "時", "じ").romanized)
            assertEquals("$withUniDic", "sen'yonen", fixed("１，００４年", "年", "ねん").romanized)
            assertEquals("$withUniDic", "futsuka", fixed("2日", "日", "か").romanized)
            // Where the song's words read the counter otherwise than ours, the digits can't be told apart from it: they stay as written.
            assertEquals("$withUniDic", "4toki", fixed("4時", "時", "とき").romanized)
        }
    }

    @Test
    fun aCorrectionInsideASavedPartOnlyTakesTheSoundOfAnActualNumber() {
        val hour = Ruby("時", "じ", Reader.SUNG)
        fun fix(text: String, kana: String?) = Readings.corrected(
            listOf(LineReading(listOf(Ruby(text, kana)), kana ?: text, "")),
            listOf(ReadingFix(0, "時", "じ", Reader.SUNG))
        ).single().parts
        // The kana after the counter already belong to the line, so only よ belongs to the digit.
        assertEquals(listOf(Ruby("4", "よ"), hour, Ruby("だ")), fix("4時だ", "よじだ"))
        assertEquals(listOf(Ruby("4"), hour), fix("4時", null))
        // A time range, a pause or a word in front of 時 cannot take the rest of the old reading.
        for (prefix in listOf("3〜4", "4 ", "その")) {
            assertEquals(prefix, listOf(Ruby(prefix), hour), fix("${prefix}時", "よじ"))
        }
    }

    @Test
    fun aWordJmdictListsIsNotTakenFromTheEndOfALongerNumber() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> (if (withUniDic) TestUniDic.reading { reading(line) } else reading(line)).reading }
            for (line in listOf("十七時", "二十四時", "二十七日")) {
                val words = { Readings.words(line, Script.JAPANESE) }
                assertEquals("$withUniDic $line", line, (if (withUniDic) TestUniDic.reading(words) else words()).single().lookup)
            }
            // JMdict's 三日 is みっか, but in 十三日 it's the end of thirteen: じゅうさんにち, not じゅうみっか.
            assertEquals("$withUniDic", "じゅうさんにち", read("十三日"))
            assertEquals("$withUniDic", "じゅうににちに", read("十二日に"))
            // A word it lists from the number's start stays: 二十日 はつか, 十四日 じゅうよっか.
            assertEquals("$withUniDic", "はつか", read("二十日"))
            assertEquals("$withUniDic", "じゅうよっか", read("十四日"))
        }
    }

    @Test
    fun aJapaneseLineWrittenChinasWayIsWrittenAndReadAsJapanWritesIt() {
        // 瞬间 is how China writes 瞬間, which the dictionary reads; the line ends in China's comma.
        val line = Readings.asJapanWrites("真実の瞬间はいつも，")
        assertEquals("真実の瞬間はいつも", line)
        assertEquals("しんじつのしゅんかんはいつも", Readings.of(listOf(line), Script.JAPANESE).single().reading)
        // 仆 is Japan's own, but only for an old word, and Chinese sites write it for 僕.
        assertEquals("僕や君のため", Readings.asJapanWrites("仆や君のため，  "))
        // A comma inside the line, and anything Japan writes already, stays.
        assertEquals("夢，夢 ", Readings.asJapanWrites("夢，夢 "))
        assertEquals("Plastic Love", Readings.asJapanWrites("Plastic Love"))
        // One for one, so a word's timings stay where they were.
        assertEquals("瞬間は，", Readings.inJapansKanji("瞬间は，"))
        // Japan has 梦 too, as an old form, but Chinese sites write it for 夢.
        assertEquals("鏡のような夢の中で、この頃", Readings.inJapansKanji("鏡のような梦の中で、この顷"))
    }

    @Test
    fun eachOfChinasKanjiIsOneJapanDoesntWriteAndEachOfJapansOneItDoes() {
        // Japan writes what Shift_JIS, its own way of storing text, has room for.
        val japan = java.nio.charset.Charset.forName("Shift_JIS").newEncoder()
        assertEquals('僕', Readings.JAPANS_KANJI['仆'])
        Readings.JAPANS_KANJI.forEach { (china, japans) ->
            assertTrue("$china", china in "仆梦" || !japan.canEncode(china))
            assertTrue("$japans", japan.canEncode(japans) && Readings.isHan(japans))
        }
    }

    private fun reading(line: String) = Readings.of(listOf(line), Script.JAPANESE).single()

    @Test
    fun aDigitCountingSomethingIsReadAsItsKanjiAndStaysAsWritten() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            // 2人 is 二人, ふたり, not two and にん.
            val line = read("雲がまだ2人の影を残すから")
            assertEquals("$withUniDic", "くもがまだふたりのかげをのこすから", line.reading)
            assertTrue("$withUniDic", Ruby("2人", "ふたり") in line.parts)
            assertEquals("$withUniDic", "kumo ga mada futari no kage o nokosu kara", line.romanized)
            assertEquals("$withUniDic", "ひとつになる", read("1つになる").reading)
            assertEquals("$withUniDic", "ふたりで", read("２人で").reading)
            // Part of a bigger number, it's that number, as written where the counter doesn't change how it's said.
            assertTrue("$withUniDic", read("12人で").reading.startsWith("12"))
            assertTrue("$withUniDic", read("2025年").reading.startsWith("2025"))
        }
    }

    @Test
    fun aNumberInFullWidthDigitsReadsAsInHalfWidthOnes() {
        fun word() = Readings.words("２１人", Script.JAPANESE).single()
        assertEquals("21にん", word().reading)
        assertEquals("21にん", TestUniDic.reading(::word).reading)
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            // Issue #1350: ２１人 was に and １人, ひとり.
            val line = read("２１人")
            assertEquals("$withUniDic", "21にん", line.reading)
            assertEquals("$withUniDic", "21nin", line.romanized)
            assertEquals("$withUniDic", listOf(Ruby("２１"), Ruby("人", "にん")), line.parts)
            assertEquals("$withUniDic", "10かい", read("１０回").reading)
            assertEquals("$withUniDic", "1999ねん", read("１９９９年").reading)
            assertEquals("$withUniDic", "12にん", read("1２人").reading)
            assertEquals("$withUniDic", "21", read("２１").reading)
            // ０ and ９, the first and the last full-width digit, in a number too.
            for ((wide, half) in listOf("１９人" to "19人", "９０人" to "90人")) {
                val asHalf = read(half)
                val asWide = read(wide)
                assertEquals("$withUniDic $wide", asHalf.reading, asWide.reading)
                assertEquals("$withUniDic $wide", asHalf.romanized, asWide.romanized)
            }
            // Only digits: the colon of a time, after ９ in Unicode, stays as written.
            assertEquals("$withUniDic", "12：30", read("１２：３０").reading)
            // A digit alone is still one: ２人 is ふたり, and ２ on its own is に.
            assertEquals("$withUniDic", "ふたり", read("２人").reading)
            assertEquals("$withUniDic", "に", read("２").reading)
        }
    }

    @Test
    fun joinedKanaKeepGroupedAmountsAndTheirWordTapsAtTheRightPlaces() {
        fun check() {
            for (text in listOf("ﾊﾟﾝは１，２３４．５円", "は゜んは１，２３４．５円", "１，２３４．５円のﾊﾟﾝ")) {
                val words = Readings.words(text, Script.JAPANESE)
                assertEquals(text, words.joinToString("") { it.text })
                assertEquals("1234.5円", words.single { it.text == "１，２３４．５円" }.lookup)
                assertEquals(text, reading(text).parts.joinToString("") { it.text })
                assertTrue(text, reading(text).romanized.contains("pan"))
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun aNumberGroupedByThreesIsOneNumber() {
        fun check() {
            fun words(line: String) = Readings.words(line, Script.JAPANESE)
            // Issue #1444: １，２３４円 was いち， and a word 234円.
            val plain = reading("1234円")
            for (written in listOf("1,234円", "１，２３４円", "1，234円", "１,２３４円")) {
                val line = reading(written)
                assertEquals(written, "1,234えん", line.reading)
                assertEquals(written, "1,234en", line.romanized)
                assertEquals(written, plain.reading, line.reading.replace(",", ""))
                assertEquals(written, plain.romanized, line.romanized.replace(",", ""))
                assertEquals(written, listOf(Ruby(written.dropLast(1)), Ruby("円", "えん")), line.parts)
                val word = words(written).single()
                assertEquals(written, written, word.text)
                assertEquals(written, "1,234えん", word.reading)
                assertEquals(written, "1,234en", word.romanized)
                assertEquals(written, words("1234円").single().lookup, word.lookup)
            }
            // At the start of a line and at its end, with a counter and without one, and with more groups.
            assertEquals(reading("1234人と").reading, reading("1,234人と").reading)
            assertEquals("せんにひゃくさんじゅうよにんと", reading("1,234人と").reading)
            assertEquals("1004年", words("１，００４年").single().lookup)
            assertEquals("1,230ぷん", reading("1,230分").reading)
            assertEquals("1,230pun", reading("１，２３０分").romanized)
            assertEquals("1,230ぷんかん", reading("1,230分間").reading)
            assertEquals("1,230ぷんのあいだ", reading("1,230分の間").reading)
            assertEquals("1,234.5ふんのやすみ", reading("1,234.5分の休み").reading)
            assertEquals("1,234．1ぷん", reading("１，２３４．１分").reading)
            assertEquals("1,234.5えん", reading("1,234.5円").reading)
            assertEquals("1234.5円", words("１，２３４．５円").single().lookup)
            assertEquals("1234人", words("1,234人と").first().lookup)
            assertEquals("ねだんは1,234えんです", reading("値段は1,234円です").reading)
            assertEquals("nedan wa 1,234en desu", reading("値段は1,234円です").romanized)
            assertEquals("1234円", words("値段は1,234円です").single { it.text == "1,234円" }.lookup)
            assertEquals("gookee 1,234", reading("合計１，２３４").romanized)
            assertEquals("ごうけい1,234", reading("合計１，２３４").reading)
            assertEquals("1,234", reading("１，２３４").reading)
            assertEquals("1,234,567en", reading("1,234,567円").romanized)
            assertEquals("1234567円", words("１，２３４，５６７円").single().lookup)
            assertEquals("999,999en", reading("999,999円").romanized)
            // The first and last digit, half and full width, and a comma before the number, a mark.
            for ((written, lookup) in listOf("1,000円" to "1000円", "１，０００円" to "1000円", "９，９９９円" to "9999円", ",1,234円" to "1234円")) {
                assertEquals(written, lookup, words(written).single().lookup)
            }
            assertEquals(", 1,234en", reading(",1,234円").romanized)
            assertEquals("9,999えん", reading("９，９９９円").reading)
            // A comma after the last group is a mark, at the end of a line too.
            assertEquals("1,234, en", reading("1,234,円").romanized)
            assertEquals(listOf("円"), words("1,234,円").map { it.lookup })
            assertEquals("1,234，", reading("１，２３４，").reading)
            // A decimal after the groups reads as it does without them.
            assertEquals(reading("1234.5円").romanized, reading("1,234.5円").romanized.replace(",", ""))
            assertEquals(words("1234.5円").map { it.lookup }, words("1,234.5円").map { it.lookup })
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun groupingDoesNotChangeTheSoundOrLookupOfACount() {
        fun check() {
            for (suffix in listOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "4.1", "4.50")) {
                for (counter in listOf("分", "年", "人")) {
                    val plain = "123$suffix$counter"
                    val grouped = "1,23$suffix$counter"
                    val expected = reading(plain)
                    val actual = reading(grouped)
                    assertEquals(grouped, expected.reading, actual.reading.replace(",", ""))
                    assertEquals(grouped, expected.romanized, actual.romanized.replace(",", ""))
                    assertEquals(grouped, expected.typed, actual.typed.replace(",", ""))
                    assertEquals(grouped, plain, Readings.words(grouped, Script.JAPANESE).single().lookup)
                }
            }
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun commasThatDontGroupByThreesStayAsTheyAre() {
        fun check() {
            fun words(line: String) = Readings.words(line, Script.JAPANESE)
            // Not groups of three: each number is its own, as before, and 2円 alone is 2えん.
            for ((line, romanized, lookups) in listOf(
                Triple("1,2円", "1, 2en", listOf("2円")),
                Triple("12,34円", "12, 34en", listOf("34円")),
                Triple("1,23円", "1, 23en", listOf("23円")),
                // A number grouped by threes never starts with 0.
                Triple("0,001円", "0, 001en", listOf("001円")),
                Triple("０，０００円", "zero， 000en", listOf("000円")),
                Triple("1,2345円", "1, 2345en", listOf("2345円")),
                Triple("1234,567円", "1234, 567en", listOf("567円")),
                Triple("1,234,56円", "1, 234, 56en", listOf("56円")),
                Triple("1, 234円", "1, 234en", listOf("234円")),
                Triple(",234円", ", 234en", listOf("234円"))
            )) {
                assertEquals(line, romanized, reading(line).romanized)
                assertEquals(line, lookups, words(line).map { it.lookup })
            }
            // A list, and the ideographic comma, a pause: one, then 234.
            assertEquals("いち、に、さん", reading("１、２、３").reading)
            assertEquals("234円", words("あ,234円").last().lookup)
            assertEquals("1，2，3", reading("1，2，3").reading)
            assertEquals("ichi、 234en", reading("１、２３４円").romanized)
            assertEquals(listOf("234円"), words("1、234円").map { it.lookup })
            // A lone full-width digit elsewhere on a line with a comma is still not a grouped number.
            assertEquals("いち、1,234えん", reading("１、1,234円").reading)
            // A comma alone is a mark, never the head of a word: 人 after it is a word of its own.
            assertEquals(listOf("人"), words("，人").map { it.lookup })
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun aNumberAndItsCounterAreLookedUpTogether() {
        fun check() {
            fun words(text: String) = Readings.words(text, Script.JAPANESE)
            for (written in listOf("21人", "２１人", "2１人")) {
                val word = words("約${written}、参加する").single { it.text == written }
                assertEquals(written, "21にん", word.reading)
                assertEquals(written, "21nin", word.romanized)
                assertEquals(written, "21人", word.lookup)
            }
            val counts = listOf("0人" to "0人", "０人" to "0人", "９人" to "9人", "10人" to "10人", "19人" to "19人",
                "１０人" to "10人", "１９人" to "19人", "21つ" to "21つ")
            for ((written, lookup) in counts) {
                assertEquals(written, lookup, words(written).single().lookup)
            }
            assertTrue(words("２１").isEmpty())
            assertTrue(words("２１、").isEmpty())
            // An apostrophe can join an English word to the number, but it isn't a counter.
            assertEquals("21", words("21'st").single().lookup)
        }
        check()
        TestUniDic.reading(::check)
    }

    @Test
    fun iiAfterDemoEndingAPhraseIsTheAdjective() {
        fun lookup(line: String) = Readings.words(line, Script.JAPANESE).last { it.text == "いい" }.lookup
        fun check() {
            // Issue #1409: IPADIC took いい here for 言う.
            for (line in listOf("誰でもいい", "何でもいい", "どこでもいい", "いつでもいい", "君でもいい", "誰でもいいよ", "誰でもいい、君でも", "誰でもいい 君でも")) {
                assertEquals(line, "いい", lookup(line))
                assertTrue(line, reading(line).romanized.contains("demo ii"))
            }
            // Not after でも, it's the verb: はっきりいい is "say it clearly". Nor is いう, the verb itself.
            assertEquals("いう", lookup("はっきりいい"))
            assertEquals("いう", Readings.words("誰でもいう", Script.JAPANESE).last().lookup)
        }
        check()
        TestUniDic.reading(::check)
        // With a word after it, いい合える, it's the verb, 言い合える. UniDic reads it as one word.
        assertEquals("いう", lookup("なんでもいい合える仲"))
        // Where IPADIC has the adjective already, it's left as IPADIC read it.
        assertEquals(listOf(Reader.IPADIC), Readings.words("でもいい", Script.JAPANESE).last().by)
    }

    @Test
    fun romajiSpacesWordsWithASpace() {
        // A wide space and ・ only space words; "!", which the dictionary takes for a word, goes with the one before.
        val line = reading("Shock!　君はアスファルト・レディ")
        assertEquals("Shock! kimi wa asufaruto redi", line.romanized)
        assertEquals("Shock! kimi wa asufaruto redi", line.typed)
        assertEquals("Oh! Baby nee", reading("Oh! Baby　ねえ").romanized)
        assertEquals("aishiteru zutto", reading("愛してる・・・ずっと").romanized)
    }

    @Test
    fun oneRunsIntoTheCounterAfterIt() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            assertEquals("$withUniDic", "いっぽずつ", read("一歩ずつ").reading)
            assertTrue("$withUniDic", read("一歩ずつ").romanized.startsWith("ippo"))
            assertEquals("$withUniDic", "1ぽずつ", read("1歩ずつ").reading)
            assertEquals("$withUniDic", "いっかいだけ", read("一回だけ").reading)
            assertEquals("$withUniDic", "いっぱいの", read("一杯の").reading)
            // Before other sounds it's as it was.
            assertEquals("$withUniDic", "いちどだけ", read("一度だけ").reading)
            assertEquals("$withUniDic", "いちばん", read("一番").reading)
        }
    }

    @Test
    fun lyricsReadSomeWordsTheirOwnWay() {
        for (withUniDic in listOf(false, true)) {
            val read = { line: String -> if (withUniDic) TestUniDic.reading { reading(line) } else reading(line) }
            // 側 on its own is そば, a word of its own.
            val near = read("あんなに側にいたのに")
            assertEquals("$withUniDic", "あんなにそばにいたのに", near.reading)
            assertTrue("$withUniDic", Ruby("側", "そば") in near.parts)
            assertTrue("$withUniDic ${near.romanized}", " soba ni " in near.romanized)
            assertEquals("$withUniDic", "きみのそばで", read("君の側で").reading)
            assertEquals("$withUniDic", "ずっとそばにいたい", read("ずっと側に居たい").reading)
            // A side of something is がわ.
            assertEquals("$withUniDic", "こっちがわにきて", read("こっち側に来て").reading)
            assertEquals("$withUniDic", "むこうがわ", read("向こう側").reading)
            assertTrue("$withUniDic", read("反対側").reading.endsWith("がわ"))
            assertTrue("$withUniDic", read("ソファ側").reading.endsWith("がわ"))
            // The dot right after the katakana range isn't a katakana letter.
            assertEquals("$withUniDic ・側", "・そば", read("・側").reading)
            assertTrue("$withUniDic", read("サーバー側").reading.endsWith("がわ"))
            // 羽 stays the noun. A space can make はね look like the verb 跳ね, and rewriting every one would also rewrite 鳥はねた.
            assertEquals("$withUniDic", "hane o hirogete", read("羽を広げて").romanized)
            assertTrue("$withUniDic", read("鳥はねた").romanized.startsWith("tori haneta"))
        }
    }

    @Test
    fun withUniDicKanjiTheShippedDictionaryCantReadAreRead() {
        // 溢 isn't in it: alone, it stays as written.
        assertEquals("うつむいてきみが溢した", reading("うつむいて君が溢した").reading)
        TestUniDic.reading {
            val line = reading("うつむいて君が溢した")
            assertEquals("うつむいてきみがこぼした", line.reading)
            assertTrue(Ruby("溢", "こぼ") in line.parts)
            assertEquals("utsumuite kimi ga koboshita", line.romanized)
            // As are its words, with the form each is listed under.
            assertEquals(Word("溢した", "こぼした", "koboshita", lookup = "溢す", by = listOf(Reader.UNIDIC), lookupKana = "こぼす"), Readings.words("君が溢した", Script.JAPANESE).last())
            // Said ほー, it's spelled ほお as listed, not ほう as a long o most often is.
            assertEquals("ほおをつたう", reading("頰を伝う").reading)
        }
    }

    @Test
    fun withUniDicAWordTheShippedDictionaryBreaksUpReadsAsOne() {
        assertEquals("びえみをくれたのはだれ？", reading("微笑みをくれたのは誰？").reading)
        TestUniDic.reading {
            assertEquals("ほほえみをくれたのはだれ？", reading("微笑みをくれたのは誰？").reading)
            // Its long vowels as the word's spelled, and as it's said, or typed.
            val line = reading("ザッツ！超常")
            assertEquals("ザッツ！ちょうじょう", line.reading)
            assertEquals("zattsu！ choojoo", line.romanized)
            assertEquals("zattsu！ choujou", line.typed)
        }
    }

    @Test
    fun aWordTakenForAPrefixOrASuffixToNothingIsAWord() {
        assertEquals("きみにあいたい", reading(" 君に会いたい").reading.trim())
        assertEquals("ああいまとなりで", reading("ああ今となりで").reading)
        // A prefix before a noun stays one: 今世紀 is こんせいき.
        assertEquals("こんせいき", reading("今世紀").reading)
        TestUniDic.reading {
            assertEquals("きみにあいたい", reading(" 君に会いたい").reading.trim())
            assertEquals("ああいまとなりで", reading("ああ今となりで").reading)
            // A suffix to a word is one: 通り after 予想.
            assertEquals("それはよそうどおり", reading("それは予想通り").reading)
        }
    }

    @Test
    fun withUniDicTheShippedDictionaryStillReadsLyricsWhereItKnowsThem() {
        TestUniDic.reading {
            // UniDic has 私 as わたくし, and splits 不器用.
            assertEquals("わたしはぶきようだけど", reading("私は不器用だけど").reading)
            // What neither knows stays as written.
            assertEquals("龘", reading("龘").reading)
        }
    }

    @Test
    fun withUniDicAVerbFollowingAnotherIsOneWordWithIt() {
        TestUniDic.reading {
            assertEquals("sonomama mitsuzukeyoo", reading("そのまま見続けよう").romanized)
        }
    }

    @Test
    fun readingsTheLyricsGiveInBracketsAreTheKanjisAndArentReadAgain() {
        val line = reading("新（あたら）しい歌（うた） 歌（うた）えるまで")
        assertEquals("あたらしいうた うたえるまで", line.reading)
        assertEquals("atarashii uta utaeru made", line.romanized)
        // Shown as written, with the reading over the kanji too.
        assertEquals("新（あたら）しい歌（うた） 歌（うた）えるまで", line.parts.joinToString("") { it.text })
        assertEquals(listOf(Ruby("新", "あたら"), Ruby("歌", "うた"), Ruby("歌", "うた")), line.parts.filter { it.reading != null })
        // In round brackets, for kanji the dictionary can't read, and in katakana too.
        assertEquals("もがいている", reading("足搔(もが)いている").reading)
        assertEquals("にがくて", reading("苦（ニガ）くて").reading)
        // Before more kanji, those are read as in the word: 声 of 歌声, ごえ; or on their own, when it's read otherwise.
        val voice = reading("歌（うた）声")
        assertEquals("うたごえ", voice.reading)
        assertEquals(listOf(Ruby("歌", "うた"), Ruby("（うた）"), Ruby("声", "ごえ")), voice.parts)
        assertEquals("かこえ", reading("歌（か）声").reading)
        // After kana the dictionary reads with them, the reading still goes over its kanji.
        assertEquals(listOf(Ruby("お"), Ruby("茶", "ちゃ"), Ruby("（ちゃ）")), reading("お茶（ちゃ）").parts)
        // Further into the line, and with a reading for the kanji after too.
        assertEquals(listOf(Ruby("君", "きみ"), Ruby("の"), Ruby("新", "あたら"), Ruby("（あたら）しい")), reading("君の新（あたら）しい").parts)
        reading("あの頃の歌（うた）声（こえ）").let {
            assertEquals("あのころのうたこえ", it.reading)
            assertEquals(listOf(Ruby("歌", "うた"), Ruby("（うた）"), Ruby("声", "こえ"), Ruby("（こえ）")), it.parts.takeLast(4))
        }
        // Looked up as the word it is.
        assertEquals("悲しい", Readings.words("悲（かな）しい", Script.JAPANESE).single().text)
        // Brackets of anything else are words.
        assertEquals("きみ (きみ)", reading("君 (きみ)").reading)
        // After the mark that closes the kanji, it's still their reading, and the mark stays where it is.
        reading("《運命》（さだめ）を越えて").let {
            assertEquals("《運命》（さだめ）を越えて", it.parts.joinToString("") { part -> part.text })
            assertEquals(Ruby("運命", "さだめ"), it.parts.first { part -> part.reading != null })
            assertTrue(it.reading, "さだめをこえて" in it.reading)
        }
        assertTrue("ゆめ" in reading("「夢」（ゆめ）").reading)
        // For all the marks hold, kana too, laid over all of it when it can't be laid over the kanji alone.
        reading("《今の気持ち》（こころ）が").let {
            assertEquals("《今の気持ち》（こころ）が", it.parts.joinToString("") { part -> part.text })
            assertEquals(listOf(Ruby("今の気持ち", "こころ")), it.parts.filter { part -> part.reading != null })
            assertTrue(it.reading, "こころが" in it.reading && "きもち" !in it.reading)
        }
        // Only after a mark that closes them: inside the marks, it's for the kanji before it alone.
        assertTrue(reading("「君と僕（ぼく）」").reading.contains("きみとぼく"))
    }

    @Test
    fun jamoAndRareKanjiCountAsKoreanAndChinese() {
        assertEquals(Script.KOREAN, Readings.scriptOf(listOf("가")))
        assertEquals(Script.KOREAN, Readings.scriptOf(listOf("ㅋㅋㅋ")))
        assertEquals(Script.CHINESE, Readings.scriptOf(listOf("㐀")))
        assertEquals(Script.CHINESE, Readings.scriptOf(listOf("々")))
        assertNull(Readings.scriptOf(listOf("ĀŌ")))
    }

    @Test
    fun marksAloneAreNoWordsToLookUp() {
        assertEquals(emptyList<Word>(), Readings.words("♪ … ♪", Script.JAPANESE))
        assertEquals(emptyList<Word>(), Readings.words("123 !\u0021", Script.JAPANESE))
    }

    @Test
    fun aDigitAtTheEndOfALineIsLeftAsWritten() {
        assertEquals("人 2", reading("人 2").parts.joinToString("") { it.text })
        assertEquals("2", reading("2").reading)
        assertEquals("100人", reading("100人").parts.joinToString("") { it.text })
    }

    @Test
    fun cyrillicKeepsWhatHasNoLettersInIt() {
        val read = Readings.of(listOf("Мир, 12 ветер"), Script.CYRILLIC).single().romanized
        assertEquals("Mir, 12 veter", read)
    }

    @Test
    fun koreanSoundsChangeWhereASyllableEndsInRAndTheNextStartsWithIt() {
        fun romanized(line: String) = Readings.of(listOf(line), Script.KOREAN).single().romanized
        assertEquals("dalla", romanized("달라"))
        assertEquals("rara", romanized("라라"))
        assertEquals("dal", romanized("달"))
    }

    @Test
    fun aBopomofoOneIsAReadingNextToBopomofoOnEitherSide() {
        fun read(line: String) = Readings.of(listOf(line), Script.CHINESE).single().reading
        assertEquals(read("ㄇㄧ"), read("ㄇ一"))
        assertEquals(read("ㄧㄇ"), read("一ㄇ"))
    }

    @Test
    fun aFixNeedsTheKanjiToBeReadAndOnlyChangesAReadingItDiffersFrom() {
        val read = listOf(LineReading(listOf(Ruby("君", "くん"), Ruby("は"), Ruby("君", "きみ")), "くんはきみ", "kun wa kimi"))
        // The kana の isn't a kanji with a reading: nothing to put right.
        assertEquals(read, Readings.corrected(read, listOf(ReadingFix(0, "は", "き", Reader.SUNG))))
        // The same reading it has is no fix.
        assertEquals(read, Readings.corrected(read, listOf(ReadingFix(0, "君", "くん", Reader.SUNG))))
        // Only the kanji read as the first was.
        val fixed = Readings.corrected(read, listOf(ReadingFix(0, "君", "きみ", Reader.SUNG)))[0]
        assertEquals(listOf("きみ", null, "きみ"), fixed.parts.map { it.reading })
    }

    @Test
    fun theSameKanjiLaterKeepsTheSungReadingAndAFixMayStartWhereAnotherEnds() {
        // One fix for a kanji covers the next one when the dictionary read them the same.
        val twice = LineReading(listOf(Ruby("中", "ちゅう"), Ruby("と"), Ruby("中", "ちゅう")), "ちゅうとちゅう", "")
        val both = Readings.corrected(listOf(twice), listOf(ReadingFix(0, "中", "じゅう", Reader.SUNG)))[0]
        assertEquals(listOf("じゅう", null, "じゅう"), both.parts.map { it.reading })
        // Listed second, the earlier kanji still gets its reading: the two fixes only touch.
        val whole = LineReading(listOf(Ruby("身体中", "しんたいちゅう"), Ruby("が")), "しんたいちゅうが", "")
        val reversed = Readings.corrected(listOf(whole), listOf(ReadingFix(0, "中", "じゅう", Reader.SUNG), ReadingFix(0, "身体", "からだ", Reader.SUNG)))[0]
        assertEquals(listOf(Ruby("身体", "からだ", Reader.SUNG), Ruby("中", "じゅう", Reader.SUNG), Ruby("が")), reversed.parts)
        // The kanji are not the first part. The part after が is still split.
        val tail = LineReading(listOf(Ruby("が"), Ruby("身体中", "しんたいちゅう")), "がしんたいちゅう", "")
        val later = Readings.corrected(listOf(tail), listOf(ReadingFix(0, "身体", "からだ", Reader.SUNG), ReadingFix(0, "中", "じゅう", Reader.SUNG)))[0]
        assertEquals(listOf(Ruby("が"), Ruby("身体", "からだ", Reader.SUNG), Ruby("中", "じゅう", Reader.SUNG)), later.parts)
        // A sung reading may be the first hiragana, the last, or the mark that draws one out.
        fun sung(reading: String) = Readings.corrected(
            listOf(LineReading(listOf(Ruby("中", "ちゅう")), "ちゅう", "")),
            listOf(ReadingFix(0, "中", reading, Reader.SUNG)),
        )[0]
        assertEquals(listOf(Ruby("中", "ぁ", Reader.SUNG)), sung("ぁ").parts)
        assertEquals(listOf(Ruby("中", "ゟ", Reader.SUNG)), sung("ゟ").parts)
        assertEquals(listOf(Ruby("中", "ー", Reader.SUNG)), sung("ー").parts)
        // The mark after the last hiragana is not a reading, so that fix is left unused.
        assertEquals(listOf(Ruby("中", "ちゅう")), sung("゠").parts)
    }

    @Test
    fun aCounterFixWithTheWholeNumberReadingLeavesTheDigitsUnannotated() {
        val four = Readings.corrected(
            Readings.of(listOf("4時"), Script.JAPANESE),
            listOf(ReadingFix(0, "時", "よじ", Reader.SUNG)),
        ).single()
        assertEquals(listOf(Ruby("4", null), Ruby("時", "よじ", Reader.SUNG)), four.parts)
        val fourteen = Readings.corrected(
            Readings.of(listOf("14時"), Script.JAPANESE),
            listOf(ReadingFix(0, "時", "じゅうよじ", Reader.SUNG)),
        ).single()
        assertEquals(listOf(Ruby("14", null), Ruby("時", "じゅうよじ", Reader.SUNG)), fourteen.parts)
        val twoDays = Readings.corrected(
            Readings.of(listOf("2日"), Script.JAPANESE),
            listOf(ReadingFix(0, "日", "ふつか", Reader.SUNG)),
        ).single()
        assertEquals(listOf(Ruby("2", null), Ruby("日", "ふつか", Reader.SUNG)), twoDays.parts)
        // A shorter fix that does not end the original reading also leaves the digits unannotated.
        val mismatch = Readings.corrected(
            Readings.of(listOf("4時"), Script.JAPANESE),
            listOf(ReadingFix(0, "時", "と", Reader.SUNG)),
        ).single()
        assertEquals(listOf(Ruby("4", null), Ruby("時", "と", Reader.SUNG)), mismatch.parts)
    }

    @Test
    fun readAsKeepsHalfWidthAndSeparateVoicingMarksNormalizedInReadingsAndRomaji() {
        for (line in listOf("夜の飛ﾋﾞ立つ", "夜の飛ひ゛立つ", "夜の飛ひ\u3099立つ")) {
            val fixed = Readings.corrected(
                Readings.of(listOf(line), Script.JAPANESE),
                listOf(ReadingFix(0, "夜", "よ", Reader.SUNG)),
            ).single()
            assertEquals(line, "よのとびたつ", fixed.reading)
            assertEquals(line, "yo no tobitatsu", fixed.romanized)
        }
        val reread = Readings.readAs(Readings.of(listOf("飛ﾋﾞ立つ"), Script.JAPANESE).single().parts)
        assertEquals("とびたつ", reread.reading)
        assertEquals("tobitatsu", reread.romanized)
        // Changing a kanji reading next to half-width kana keeps both reading and spoken romaji normalized.
        val changed = Readings.corrected(
            Readings.of(listOf("飛ﾋﾞ立つ"), Script.JAPANESE),
            listOf(ReadingFix(0, "飛", "か", Reader.SUNG)),
        ).single()
        assertEquals("かびたつ", changed.reading)
        assertEquals("kabitatsu", changed.romanized)
    }
}
