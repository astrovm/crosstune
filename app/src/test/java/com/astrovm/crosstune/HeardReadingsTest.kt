package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HeardReadingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val table = AmbiguousReadings.read(sequenceOf(
        "# Fixture", "", "明日\tあした,あす", "身体\tからだ,しんたい",
        "開く\tあく,ひらく", "開ける\tあける", "生きる\tいきる", "生まれる\tうまれる",
    ))
    private val tomorrow = LineReading(listOf(Ruby("明日", "あした"), Ruby("を")), "あしたを", "ashita o")
    private val lines = listOf("明日を", "明日を")
    private val timed = listOf(LyricLine(2_000, lines[0], endMs = 4_000), LyricLine(24_000, lines[1], endMs = 26_000))

    @Test
    fun queuedWindowsKeepTheNewestSoundForEachWordAndOnlyThreeRecordings() = runBlocking {
        val backlog = ReadingBacklog()
        val scored = mutableListOf<Pair<String, List<Int>>>()
        val word = table.candidates(tomorrow, emptyList()).single()
        fun offer(name: String, vararg positions: Int) {
            val queries = positions.map { ReadingQuery(it, word, listOf("$name:$it")) }
            backlog.add(ReadingWork(ReadingWindow(queries, queries.flatMap(ReadingQuery::text))) {
                assertEquals(it.texts, it.silence)
                scored += name to it.queries.map(ReadingQuery::line)
            })
        }
        offer("oldest", 0)
        offer("first", 1, 2)
        offer("replaced", 2, 3)
        offer("latest", 2, 3, 4)
        offer("last", 5)
        repeat(3) {
            val next = checkNotNull(backlog.next())
            next.score(next.window)
        }
        assertNull(backlog.next())
        assertEquals(listOf("first" to listOf(1), "latest" to listOf(2, 3, 4), "last" to listOf(5)), scored)
    }

    @Test
    fun aTextPreferenceWithEqualAudioGainDoesNotChangeTheDictionary() = runBlocking {
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
        val window = checkNotNull(plan.inWindow(timed, 0, 20_000))
        val heard = checkNotNull(window.decode { _, silence ->
            if (silence) floatArrayOf(-30f, -18f) else floatArrayOf(-24f, -12f)
        })
        assertEquals(listOf(tomorrow, tomorrow), withHeardReadings(listOf(tomorrow, tomorrow), plan.heard(heard), emptyList()))
    }

    @Test
    fun aPromptNeedsExactlyNinePointsOfAcousticLeadEvenWhenSilencePrefersTheDictionary() = runBlocking {
        for (lead in listOf(8f, 9f)) {
            val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
            val window = checkNotNull(plan.inWindow(timed, 0, 20_000))
            val scores = checkNotNull(window.decode { _, silence ->
                if (silence) floatArrayOf(-10f, -30f) else floatArrayOf(-13f, -33f + lead)
            })
            val expected = if (lead == 9f) listOf(HeardReading(0, 0, "明日", "あした", "あす")) else emptyList()
            assertEquals(expected, plan.heard(scores))
        }
    }

    @Test
    fun aReadingPlanStopsAskingWhenThereAreNoCandidatesLeft() = runBlocking {
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
        val protected = listOf(ReadingFix(0, "明日", "あした", Reader.SUNG), ReadingFix(1, "明日", "あした", Reader.SUNG))
        assertFalse(HeardReadingPlan(lines, listOf(tomorrow, tomorrow), protected, emptyList(), table).hasUnheard())
        for (i in lines.indices) {
            assertTrue(plan.hasUnheard())
            val from = i * 20_000L
            val window = checkNotNull(plan.inWindow(timed, from, from + 20_000))
            plan.heard(checkNotNull(window.decode { _, _ -> floatArrayOf(-30f, -30f) }))
        }
        assertFalse(plan.hasUnheard())
    }

    @Test
    fun aWaitingWindowDoesNotCompareAReadingThePreviousWindowAlreadyHeard() = runBlocking {
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
        val first = checkNotNull(plan.inWindow(timed, 0, 20_000))
        val waiting = checkNotNull(plan.inWindow(timed, 0, 40_000))
        assertEquals(listOf(0, 1), waiting.queries.map(ReadingQuery::line))
        plan.heard(checkNotNull(first.decode { _, _ -> floatArrayOf(-30f, -30f) }))
        assertEquals(listOf(1), plan.stillNeeded(waiting)?.queries?.map(ReadingQuery::line))
        assertNull(plan.stillNeeded(first))
    }

    @Test
    fun transferredAudioClosesOnceEvenWhenItsScoreNeverStarts() = runTest {
        var closed = 0
        val lease = ReadingLease { closed++ }
        val scoring = launch(start = CoroutineStart.LAZY) { error("The score must not start") }
        lease.releaseWhenDone(scoring)
        assertEquals(0, closed)
        scoring.cancel()
        scoring.join()
        assertEquals(1, closed)
        lease.close()
        assertEquals(1, closed)
    }

    @Test
    fun twoIdenticalLinesCanBeSungWithDifferentReadings() = runBlocking {
        val original = listOf(tomorrow, tomorrow)
        val plan = HeardReadingPlan(lines, original, emptyList(), emptyList(), table)
        val first = checkNotNull(plan.inWindow(timed, 0, 20_000))
        val asu = checkNotNull(first.decode { _, silence -> if (silence) floatArrayOf(-35f, -35f) else floatArrayOf(-35f, -11f) })
        val expected = listOf(HeardReading(0, 0, "明日", "あした", "あす"))
        assertEquals(expected, plan.heard(asu))
        val second = checkNotNull(plan.inWindow(timed, 20_000, 40_000))
        val ashita = checkNotNull(second.decode { _, silence -> if (silence) floatArrayOf(-35f, -35f) else floatArrayOf(-25f, -35f) })
        assertEquals(listOf("あすを", "あしたを"), withHeardReadings(original, plan.heard(ashita), emptyList()).map(LineReading::kana))
    }

    @Test
    fun readingsOfTheWrittenFormFitParticlesAndConjugation() {
        assertEquals(listOf("あした", "あす"), table.candidates(tomorrow, emptyList()).single().options)
        assertEquals(listOf("あした", "あす", "みょうにち"), AmbiguousReadings.bundled.candidates(tomorrow, emptyList()).single().options)
        assertTrue(table.candidates(tomorrow.copy(parts = listOf(Ruby("明日", "あした"), Ruby("すぐ"))), emptyList()).isEmpty())
        assertEquals(listOf("あ", "ひら"), table.candidates(
            tomorrow.copy(parts = listOf(Ruby("開", "あ"), Ruby("いた"))), emptyList()
        ).single().options)
        assertEquals(listOf("あ", "ひら"), table.candidates(
            tomorrow.copy(parts = listOf(Ruby("開", "ひら"), Ruby("けた"))), emptyList()
        ).single().options)
        assertTrue(table.candidates(tomorrow.copy(parts = listOf(Ruby("生", "う"), Ruby("まれた"))), emptyList()).isEmpty())
        assertEquals(listOf("い", "せい"), table.candidates(
            tomorrow.copy(parts = listOf(Ruby("生", "せい"), Ruby("きた"))), emptyList()
        ).single().options)
    }

    @Test
    fun bundledTableCoversCuratedLyricSubstitutionsAndCompoundsWithoutChangingDictionaryDefaults() = runBlocking {
        fun check() {
            val cases = listOf(
                Triple("都会のりんかくが", "都会", listOf("とかい", "まち")),
                Triple("生命に", "生命", listOf("いのち", "せいめい")),
                Triple("時間を", "時間", listOf("じかん", "とき")),
                Triple("瞬間を", "瞬間", listOf("しゅんかん", "とき")),
                Triple("この宇宙を抱いて輝く", "宇宙", listOf("うちゅう", "そら")),
                Triple("宙を", "宙", listOf("そら", "ちゅう")),
                Triple("永遠に", "永遠", listOf("えいえん", "とわ")),
                Triple("永久に", "永久", listOf("えいきゅう", "とわ")),
                Triple("運命と", "運命", listOf("うんめい", "さだめ")),
                Triple("一瞬の", "一瞬", listOf("いっしゅん", "ひととき")),
                Triple("現在は", "現在", listOf("いま", "げんざい")),
                Triple("理由を", "理由", listOf("りゆう", "わけ")),
                Triple("春風が", "春風", listOf("しゅんぷう", "はるかぜ")),
                Triple("前世から", "前世", listOf("ぜんせ", "ぜんせい")),
                Triple("本気で", "本気", listOf("ほんき", "まじ")),
                Triple("幸福な", "幸福", listOf("こうふく", "しあわせ")),
                Triple("能力が", "能力", listOf("ちから", "のうりょく")),
                Triple("破片", "破片", listOf("かけら", "はへん")),
                Triple("何歳に", "何歳", listOf("いくつ", "なんさい")),
                Triple("身体中を", "身体中", listOf("からだじゅう", "しんたいじゅう", "しんたいちゅう")),
                Triple("十色のバタフライ", "十色", listOf("じゅういろ", "といろ")),
            )
            for ((text, word, expectedOptions) in cases) {
                val read = Readings.of(listOf(text), Script.JAPANESE).single()
                val found = AmbiguousReadings.bundled.candidates(read, emptyList()).first { it.text == word }
                assertEquals(text, expectedOptions, found.options)
            }
            // Dictionary defaults stay unchanged for both table-policy compounds.
            val bodyRead = Readings.of(listOf("身体中を"), Script.JAPANESE)
            assertEquals("しんたいちゅうを", bodyRead.single().kana)
            val bodyWord = AmbiguousReadings.bundled.candidates(bodyRead.single(), emptyList()).single()
            assertEquals("身体中", bodyWord.text)
            val bodyApplied = withHeardReadings(
                bodyRead,
                listOf(HeardReading(0, bodyWord.start, bodyWord.text, bodyWord.before, "からだじゅう")),
                emptyList(),
            ).single()
            assertEquals("からだじゅうを", bodyApplied.kana)
            assertEquals(Reader.HEARD, bodyApplied.parts.first().by)

            val colorsRead = Readings.of(listOf("十色のバタフライ"), Script.JAPANESE)
            assertEquals("じゅういろのバタフライ", colorsRead.single().kana)
            val colorsWord = AmbiguousReadings.bundled.candidates(colorsRead.single(), emptyList()).single()
            assertEquals("十色", colorsWord.text)
            val colorsApplied = withHeardReadings(
                colorsRead,
                listOf(HeardReading(0, colorsWord.start, colorsWord.text, colorsWord.before, "といろ")),
                emptyList(),
            ).single()
            assertEquals("といろのバタフライ", colorsApplied.kana)

            // Longer dictionary compounds stay intact and are not falsely matched as sub-spans.
            assertTrue(AmbiguousReadings.bundled.candidates(Readings.of(listOf("十人十色"), Script.JAPANESE).single(), emptyList()).isEmpty())
            assertTrue(
                AmbiguousReadings.bundled.candidates(
                    LineReading(listOf(Ruby("大都会", "だいとかい")), "だいとかい", "daitokai"),
                    emptyList(),
                ).isEmpty(),
            )

            // Human ruby still protects curated lyric substitutions.
            val cityRead = Readings.of(listOf("都会のりんかくが"), Script.JAPANESE).single()
            assertTrue(AmbiguousReadings.bundled.candidates(cityRead, listOf("都会")).isEmpty())
        }
        check()
        TestUniDic.reading(::check)

        // End-to-end HeardReadingPlan disambiguation for a curated lyric substitution (都会 -> まち).
        val cityLines = listOf("都会のりんかくが")
        val cityRead = Readings.of(cityLines, Script.JAPANESE)
        val plan = HeardReadingPlan(cityLines, cityRead, emptyList(), emptyList(), AmbiguousReadings.bundled)
        val window = checkNotNull(plan.inWindow(listOf(LyricLine(2_000, cityLines[0], endMs = 4_000)), 0, 20_000))
        val scores = checkNotNull(window.decode { _, silence ->
            if (silence) floatArrayOf(-20f, -20f) else floatArrayOf(-20f, -5f)
        })
        val fixes = plan.heard(scores)
        assertEquals(listOf(HeardReading(0, 0, "都会", "とかい", "まち")), fixes)
        assertEquals("まちのりんかくが", withHeardReadings(cityRead, fixes, emptyList()).single().kana)
    }

    @Test
    fun theEdgeKanaOfTheSyllabaryAreNotParticlesAndAConjugationMustFit() {
        for (suffix in listOf("ぁ", "ゖ")) {
            assertTrue(table.candidates(tomorrow.copy(parts = listOf(Ruby("明日", "あした"), Ruby(suffix))), emptyList()).isEmpty())
        }
        // A character immediately outside the kana range is not a kana continuation.
        for (suffix in listOf("\u3040", "\u3097")) {
            val line = tomorrow.copy(parts = listOf(Ruby("明日", "あした"), Ruby(suffix)))
            assertEquals(listOf("あした", "あす"), table.candidates(line, emptyList()).single().options)
        }
        val impossible = tomorrow.copy(parts = listOf(Ruby("開", "ひら"), Ruby("う")))
        assertTrue(table.candidates(impossible, emptyList()).isEmpty())
        val emptyPart = tomorrow.copy(parts = listOf(Ruby("", "と")) + tomorrow.parts)
        assertEquals("あした", table.candidates(emptyPart, emptyList()).single().before)
    }

    @Test
    fun onlyANonemptySpanThatStillMatchesTheRenderedPartsCanChange() {
        val line = Readings.readAs(listOf(Ruby("空", "そら"), Ruby("明日", "あした")))
        val alternative = table.candidates(line, emptyList()).single()
        assertEquals(1, alternative.start)
        assertEquals(listOf("空あした", "空あす"), alternative.prompts("空明日"))
        val empty = HeardReading(0, 0, "", "", "あす")
        assertEquals(listOf(line), withHeardReadings(listOf(line), listOf(empty), emptyList()))
        val inconsistent = HeardReadingPlan(listOf("空明日", "空"), listOf(tomorrow), emptyList(), emptyList(), table)
        assertNull(inconsistent.inWindow(listOf(LyricLine(0, "空明日", endMs = 1), LyricLine(1, "空", endMs = 2)), 0, 2))
    }

    @Test
    fun aLaterOccurrenceReusesIdenticalSilenceButNotTheEvidenceFromAnotherLine() = runBlocking {
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
        val first = checkNotNull(plan.inWindow(timed, 0, 20_000))
        assertEquals(listOf("あしたを", "あすを"), first.silence)
        assertEquals(first.silence, first.texts)
        val one = checkNotNull(first.decode { _, silence -> if (silence) floatArrayOf(-20f, -20f) else floatArrayOf(-20f, -5f) })
        val expected = listOf(HeardReading(0, 0, "明日", "あした", "あす"))
        assertEquals(expected, plan.heard(one))
        assertNull(plan.inWindow(timed, 0, 20_000))
        assertEquals(expected, plan.heard(one))
        val second = checkNotNull(plan.inWindow(timed, 20_000, 40_000))
        assertEquals(emptyList<String>(), second.silence)
        val two = checkNotNull(second.decode { text, silence ->
            assertEquals(second.texts, text)
            assertEquals(false, silence)
            floatArrayOf(-20f, -18f)
        })
        assertEquals(expected, plan.heard(two))
        val shown = withHeardReadings(listOf(tomorrow, tomorrow), expected, emptyList())
        assertEquals(listOf("あすを", "あしたを"), shown.map(LineReading::kana))
        assertEquals(Reader.HEARD, shown.first().parts.first().by)
        assertTrue(shown.first().romanized.startsWith("asu"))
    }

    @Test
    fun aWindowThatDoesNotLineUpStillKeepsItsSilenceReference() = runBlocking {
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
        val first = checkNotNull(plan.inWindow(timed, 0, 20_000))
        val rejected = checkNotNull(first.decode { _, silence -> if (silence) floatArrayOf(-20f, -20f) else floatArrayOf(-20f, -4f) })
        assertTrue(plan.heard(rejected, aligned = false).isEmpty())
        assertEquals(emptyList<String>(), checkNotNull(plan.inWindow(timed, 0, 20_000)).silence)
        val next = checkNotNull(plan.inWindow(timed, 20_000, 40_000))
        val accepted = checkNotNull(next.decode { _, silence ->
            assertEquals(false, silence)
            floatArrayOf(-20f, -10f)
        })
        assertEquals(listOf(HeardReading(1, 0, "明日", "あした", "あす")), plan.heard(accepted))
    }

    @Test
    fun modelsWithoutACompleteFiniteScoreLeaveTheDictionaryAlone() = runBlocking {
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
        val first = checkNotNull(plan.inWindow(timed, 0, 20_000))
        assertNull(first.decode { _, _ -> null })
        assertNull(first.decode { _, silence -> if (silence) null else floatArrayOf(-21f, -18f) })
        val incomplete = checkNotNull(first.decode { _, silence -> if (silence) floatArrayOf(-20f, Float.NaN) else floatArrayOf(-20f, -4f) })
        assertEquals(emptyList<HeardReading>(), plan.heard(incomplete))
        assertNull(plan.inWindow(timed, 2_001, 20_000))
        assertNull(plan.inWindow(timed, 0, 3_999))
        assertNull(plan.inWindow(timed.dropLast(1), 0, 20_000))
        // An inconsistent end time from a lyrics provider cannot move the start inside the recording.
        val late = timed.map { it.copy(timeMs = 20_000, endMs = 19_000) }
        assertNull(plan.inWindow(late, 0, 20_000))
    }

    @Test
    fun aVeryLowFiniteScoreIsStillEvidenceAgainstThatReading() = runBlocking {
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
        val window = checkNotNull(plan.inWindow(timed, 0, 20_000))
        val scores = checkNotNull(window.decode { _, silence -> floatArrayOf(-Float.MAX_VALUE, if (silence) -20f else -4f) })
        assertTrue(window.reference.missing(window.silence).isEmpty())
        assertEquals(listOf(HeardReading(0, 0, "明日", "あした", "あす")), plan.heard(scores))
    }

    @Test
    fun weakEvidenceWithdrawsOnlyTheOccurrenceItHeard() = runBlocking {
        val kept = lines.indices.map { HeardReading(it, 0, "明日", "あした", "あす") }
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), kept, table)
        val first = checkNotNull(plan.inWindow(timed, 0, 20_000))
        val leading = checkNotNull(first.decode { _, silence -> if (silence) floatArrayOf(-20f, -20f) else floatArrayOf(-20f, -13f) })
        assertEquals(kept.drop(1), plan.heard(leading))
        val second = checkNotNull(plan.inWindow(timed, 20_000, 40_000))
        val opposing = checkNotNull(second.decode { _, _ -> floatArrayOf(-17f, -20f) })
        assertEquals(kept.drop(1), plan.heard(opposing, aligned = false))
        assertEquals(emptyList<HeardReading>(), plan.heard(opposing))
    }

    @Test
    fun completeWindowsLeaveTimingSlackAtBothEnds() {
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
        val backToBack = listOf(LyricLine(2_000, lines[0]), LyricLine(4_000, "", endMs = 4_000))
        assertNull(plan.inWindow(backToBack, 1_300, 4_699))
        assertEquals(0, plan.inWindow(backToBack, 1_300, 4_700)?.queries?.single()?.line)
        assertNull(plan.inWindow(backToBack, 1_301, 4_700))
        val last = listOf(LyricLine(0, lines[0], endMs = 1), LyricLine(4_000, lines[1]))
        assertNull(plan.inWindow(last, 3_300, 14_699))
        assertEquals(1, plan.inWindow(last, 3_300, 14_700)?.queries?.single()?.line)
    }

    @Test
    fun theSilencePriorDiscountsTheReadingTheModelAlreadyPrefersWithoutSound() = runBlocking {
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), emptyList(), emptyList(), table)
        val first = checkNotNull(plan.inWindow(timed, 0, 20_000))
        val invalidAudio = checkNotNull(first.decode { _, silence ->
            if (silence) floatArrayOf(-20f, -20f) else floatArrayOf(-20f, Float.POSITIVE_INFINITY)
        })
        assertTrue(plan.heard(invalidAudio).isEmpty())
        val invalidSilence = checkNotNull(first.copy(reference = ReadingSilence()).decode { _, silence ->
            if (silence) floatArrayOf(-20f, Float.NEGATIVE_INFINITY) else floatArrayOf(-20f, -20f)
        })
        assertTrue(plan.heard(invalidSilence).isEmpty())
        val referenceOnly = checkNotNull(first.copy(reference = ReadingSilence()).decode { _, silence -> if (silence) floatArrayOf(-20f, -40f) else floatArrayOf(-20f, -20f) })
        assertEquals(listOf(HeardReading(0, 0, "明日", "あした", "あす")), plan.heard(referenceOnly))
    }

    @Test
    fun humanRubyWinsEvenWhenItAgreesAndKeepsOtherWordsOnTheSameLine() {
        val line = Readings.readAs(tomorrow.parts + listOf(Ruby(" "), Ruby("身体", "しんたい")))
        val reading = HeardReading(0, 0, "明日", "あした", "あす")
        val body = HeardReading(0, 4, "身体", "しんたい", "からだ")
        val human = listOf(ReadingFix(0, "明日", "あした", Reader.SUNG))
        assertEquals(listOf("身体"), table.candidates(line, listOf("明日")).map(AmbiguousReadings.Word::text))
        val shown = withHeardReadings(listOf(line), listOf(reading, body, body.copy(start = 3)), human).single()
        assertEquals(listOf(Ruby("明日", "あした"), Ruby("を"), Ruby(" "), Ruby("身体", "からだ", Reader.HEARD)), shown.parts)
        val fromLyrics = tomorrow.copy(parts = listOf(Ruby("明日", "あした", Reader.LYRICS), Ruby("を")))
        assertEquals(listOf(fromLyrics), withHeardReadings(listOf(fromLyrics), listOf(reading), emptyList()))
        assertEquals(listOf(tomorrow), withHeardReadings(listOf(tomorrow), listOf(reading.copy(before = "みょうにち")), emptyList()))
    }

    @Test
    fun humanRubyProtectsRepeatsAndDoesNotCoverTheKanjiNextToThem() {
        val line = Readings.readAs(listOf(Ruby("明日", "あした"), Ruby("身体", "しんたい"), Ruby("明日", "あした")))
        val human = listOf(ReadingFix(0, "明日", "あした", Reader.SUNG))
        val word = table.candidates(line, listOf("明日")).single()
        assertEquals(2, word.start)
        assertEquals("身体", word.text)
        val attempts = listOf(HeardReading(0, 2, "身体", "しんたい", "からだ"), HeardReading(0, 4, "明日", "あした", "あす"))
        assertEquals(listOf(Ruby("明日", "あした"), Ruby("身体", "からだ", Reader.HEARD), Ruby("明日", "あした")),
            withHeardReadings(listOf(line), attempts, human).single().parts)
    }

    @Test
    fun onlyRubyOnThisLineCanKeepAWordOutOfTheWindow() {
        val human = listOf(ReadingFix(0, "明日", "あした", Reader.SUNG), ReadingFix(1, "", "", Reader.SUNG))
        val plan = HeardReadingPlan(lines, listOf(tomorrow, tomorrow), human, emptyList(), table)
        assertNull(plan.inWindow(timed, 0, 20_000))
        assertEquals(1, plan.inWindow(timed, 20_000, 40_000)?.queries?.single()?.line)
    }

    @Test
    fun onlyReadingsOfTheSameRecordingAndSheetAreKept() = runBlocking {
        val cache = LookupCache(folder.newFile("readings.json"), Dispatchers.Unconfined)
        val store = HeardReadingStore(cache)
        val song = MusicMetadata("Test", "Singer")
        val fix = HeardReading(1, 0, "明日", "あした", "あす")
        assertEquals(emptyList<HeardReading>(), store.load(song, lines))
        store.save(song, lines, listOf(fix))
        assertEquals(listOf(fix), store.load(song, lines))
        assertEquals(emptyList<HeardReading>(), store.load(song.copy(recordingId = "other"), lines))
        assertEquals(emptyList<HeardReading>(), store.load(song.copy(artist = "Other singer"), lines))
        assertEquals(emptyList<HeardReading>(), store.load(song, lines.take(1)))
        val key = cache.entries().single().first
        cache.put(key, "[[1]]")
        assertEquals(emptyList<HeardReading>(), store.load(song, lines))
        val collidingSheets = listOf(lines + "Aa", lines + "BB")
        assertEquals(collidingSheets[0].hashCode(), collidingSheets[1].hashCode())
        store.save(song, collidingSheets[0], listOf(fix))
        assertEquals(emptyList<HeardReading>(), store.load(song, collidingSheets[1]))
    }

    @Test
    fun offlinePinsKeepExistingAndLaterReadingsWhenTheCacheFills() = runBlocking {
        val cache = LookupCache(folder.newFile("readings.json"), Dispatchers.Unconfined, maxEntries = 1)
        val store = HeardReadingStore(cache)
        val song = MusicMetadata("Demo", "Band")
        val later = song.copy(title = "Another")
        val fix = listOf(HeardReading(0, 0, "明日", "あした", "あす"))
        store.save(song, lines, fix)
        store.pin(song, "playlist")
        store.save(later, lines, fix, listOf("playlist"))
        store.save(song.copy(title = "Third"), lines, fix)
        assertEquals(fix, store.load(song, lines))
        assertEquals(fix, store.load(later, lines))
        cache.unpin("playlist")
        assertEquals(emptyList<HeardReading>(), store.load(song, lines))
        assertEquals(fix, store.load(later, lines))
    }

    @Test
    fun aReadingAndItsLaterOfflinePinBothSurviveRestartWithoutAnotherSave() = runBlocking {
        val file = folder.newFile("readings.json")
        val pinned = folder.newFile("offline-readings.json")
        fun store() = HeardReadingStore(LookupCache(file, Dispatchers.Unconfined, maxEntries = 1, pinnedFile = pinned))
        val song = MusicMetadata("Demo", "Band")
        val fix = listOf(HeardReading(0, 0, "明日", "あした", "あす"))
        store().save(song, lines, fix)
        val next = store()
        assertEquals(fix, next.load(song, lines))
        next.pin(song, "playlist")
        val reopened = store()
        val other = song.copy(title = "Another")
        reopened.save(other, lines, fix)
        assertEquals(fix, reopened.load(song, lines))
        assertEquals(fix, reopened.load(other, lines))
    }

    @Test
    fun keepingAReadingOfflineWaitsForTheColdCacheToLoad() = runTest {
        val file = folder.newFile("cold-readings.json")
        val song = MusicMetadata("Demo", "Band")
        val other = song.copy(title = "Another")
        val fix = listOf(HeardReading(0, 0, "明日", "あした", "あす"))
        HeardReadingStore(LookupCache(file, Dispatchers.Unconfined, maxEntries = 1)).save(song, lines, fix)
        val store = HeardReadingStore(LookupCache(file, StandardTestDispatcher(testScheduler), maxEntries = 1))
        val keeping = async(start = CoroutineStart.UNDISPATCHED) { store.pin(song, "playlist") }
        assertFalse(keeping.isCompleted)
        keeping.await()
        store.save(other, lines, fix)
        assertEquals(fix, store.load(song, lines))
    }

    @Test
    fun keepingALinkDoesNotBorrowReadingsOrPinAnUnrelatedRecording() = runBlocking {
        val cache = LookupCache(folder.newFile("linked-readings.json"), Dispatchers.Unconfined, maxEntries = 2)
        val store = HeardReadingStore(cache)
        val link = MusicMetadata("Demo", "Band", url = "https://open.spotify.com/track/0a0R1emNlJX0w6bMz49y5j")
        val playing = link.copy(recordingId = "com.spotify.music:album-3")
        val other = playing.copy(url = "https://open.spotify.com/track/1a0R1emNlJX0w6bMz49y5j", recordingId = "com.spotify.music:album-4")
        val fix = listOf(HeardReading(0, 0, "明日", "あした", "あす"))
        store.save(playing, lines, fix)
        store.save(other, lines, fix)
        store.pin(link, "saved")
        assertEquals(emptyList<HeardReading>(), store.load(link, lines))
        store.save(link.copy(title = "Third", url = null), lines, fix)
        cache.put("v3|corrupt", "not JSON")
        assertEquals(fix, store.load(playing, lines))
        assertEquals(emptyList<HeardReading>(), store.load(other, lines))
        store.pin(link, "saved")
        assertEquals(fix, store.load(playing, lines))
    }
}


internal fun readingScorer(batch: (List<String>, Boolean) -> FloatArray?) = ReadingScorer { lines, silence, received ->
    val scores = batch(lines, silence) ?: return@ReadingScorer false
    for ((line, score) in lines.zip(scores.toList())) received(line, score)
    true
}

private suspend fun ReadingWindow.decode(batch: (List<String>, Boolean) -> FloatArray?) = decode(readingScorer(batch))
