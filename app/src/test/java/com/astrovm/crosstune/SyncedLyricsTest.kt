package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncedLyricsTest {

    @Test
    fun eachTimedLineIsReadWithWhenItsSung() {
        val lrc = """
            [ar: Band]
            [ti: Song]
            [00:01.50] First line
            [00:03.05]Second line
            [01:02] Third line
            Not timed, so not a line
        """.trimIndent()
        assertEquals(
            listOf(LyricLine(1_500, "First line"), LyricLine(3_050, "Second line"), LyricLine(62_000, "Third line")),
            SyncedLyrics.parse(lrc)
        )
    }

    @Test
    fun aStampNetEaseEndsWithMinusOneIsReadAndNeverPartOfTheWords() {
        // Its lines with no time of their own, such as a credit, come with one.
        assertEquals(listOf(LyricLine(0, "作曲 : Someone")), SyncedLyrics.parse("[00:00.00-1] 作曲 : Someone"))
    }

    /** As LRCLIB has some copies of "Tum Hi Ho", which had only their first line. */
    @Test
    fun aStampWithoutItsDotIsRead() {
        assertEquals(
            listOf(LyricLine(1_500, "First"), LyricLine(15_550, "Second"), LyricLine(62_345, "Third")),
            SyncedLyrics.parse("[00:01.50] First\n[00:1555] Second\n[01:02345] Third")
        )
    }

    @Test
    fun aLineNotMatchedToATimeIsNotRushedNorRushesTheOneBefore() {
        val unmatched = LyricLine(LyricLine.UNMATCHED_CUE, "Another line of words")
        val first = LyricLine(1_000, "One line of words")
        assertFalse(SyncedLyrics.rushed(listOf(unmatched, unmatched, unmatched, first)))
        assertFalse(SyncedLyrics.rushed(listOf(unmatched, first, unmatched, first.copy(timeMs = 9_000))))
        assertTrue(SyncedLyrics.rushed(listOf(first, first, first, unmatched)))
    }

    @Test
    fun aTimeNoSongHasIsNone() {
        assertEquals(listOf(LyricLine(1_000, "Kept", listOf(TimedWord(1_000, "Kept")))), SyncedLyrics.parseWordByWord("[99999999999999999999,0](0,1,0)Start\n[0,99999999999999999999](0,1,0)Length\n[0,0](99999999999999999999,1,0)Word\n[1000,0](1000,1,0)Kept"))
        // The longest one taken, over 31 years, and one more.
        assertEquals(listOf(1_000_000_000_000), SyncedLyrics.parseWordByWord("[1000000000000,0](0,1,0)Last\n[1000000000001,0](0,1,0)Past").map { it.timeMs })
        for ((offset, start) in listOf("-1000000000000" to 1_000_000_001_000, "-1000000000001" to 1_000L, "${Long.MIN_VALUE}" to 1_000L, "99999999999999999999" to 1_000L)) {
            assertEquals(offset, listOf(start), SyncedLyrics.parse("[offset:$offset]\n[00:01.00]Line").map { it.timeMs })
        }
    }

    @Test
    fun aLineThatOnlyMarksMusicIsBlank() {
        fun sung(line: String) = SyncedLyrics.parse("[00:01.00]$line").single().text
        for (mark in listOf("♪", " ♫ ♬\u3000♩", "♪♪𝓜𝓾𝓼𝓲𝓬♪♪", "♪ MUSIC ♪")) assertEquals(mark, "", sung(mark))
        for (words in listOf("Music", "♪ Music takes me", "♪ La la ♪", "♨", "♭")) assertEquals(words, sung(words))
        // A sheet that times each word times the mark too, which is no word to light up.
        for (mark in listOf("<00:01.00>♪", "<00:01.00>♪ <00:01.50>Music<00:02.00> ♪")) {
            assertEquals(mark, listOf(LyricLine(1_000, "")), SyncedLyrics.parse("[00:01.00]$mark"))
        }
    }

    @Test
    fun aSheetSingsNoMoreThanASongCan() {
        // Each of its letters is two to a phone.
        fun sheet(times: Int, length: Int) = "[00:02.00]".repeat(times) + "𠮷".repeat(length)
        assertEquals(500, SyncedLyrics.parse(sheet(500, 1_000)).size)
        assertEquals(emptyList<LyricLine>(), SyncedLyrics.parse(sheet(500, 1_000) + "\n[00:03.00]a"))
        assertEquals(emptyList<LyricLine>(), SyncedLyrics.parse(sheet(10_000, 100_000)))
        // Nor in more lines, whatever is in them.
        assertEquals(10_000, SyncedLyrics.parse("[00:01.00]a\n".repeat(9_999) + "[00:02.00]b").size)
        assertEquals(emptyList<LyricLine>(), SyncedLyrics.parse("[00:01.00]a\n".repeat(9_999) + "[00:02.00][00:03.00]b"))
        assertTrue(SyncedLyrics.couldBeSung("a".repeat(1_000_000)))
        assertFalse(SyncedLyrics.couldBeSung("a".repeat(1_000_001)))
        assertTrue(SyncedLyrics.couldBeSung("a" + "\n".repeat(9_999)))
        assertFalse(SyncedLyrics.couldBeSung("a" + "\n".repeat(10_000)))
    }

    @Test
    fun noOneSingsAnAd() {
        for (ad in listOf("More lyrics at www.lyrics.example", "HTTPS://lyrics.example", "{more at lyrics.site/u/files}", "", "\u00a0\n ")) {
            assertFalse(ad, SyncedLyrics.couldBeSung(ad))
            assertFalse(ad, TimingEvidence.usable(listOf(LyricLine(0, ad))))
            assertTrue(ad, SyncedLyrics.couldBeSung("$ad\nOne line"))
            assertTrue(ad, TimingEvidence.usable(listOf(LyricLine(0, ad), LyricLine(1, "One line"))))
        }
        assertTrue(SyncedLyrics.couldBeSung("Mr. Big. www"))
        assertFalse(SyncedLyrics.isSitesAd("lyrics.example"))
        // Nor notes alone.
        for (marks in listOf("♪", "♪ (x2)", "♪♪\n♫ Music ♫", "♪\nhttps://lyrics.example\n ", "(x2)", "(Repeat chorus)\n[Fade out]")) {
            assertFalse(marks, SyncedLyrics.couldBeSung(marks))
            assertFalse(marks, TimingEvidence.usable(marks.lines().mapIndexed { at, line -> LyricLine(at.toLong(), line) }))
        }
        assertTrue(SyncedLyrics.couldBeSung("♪ La la"))
        assertTrue(SyncedLyrics.couldBeSung("(x2)\nLa la (x2)"))
        assertTrue(TimingEvidence.usable(listOf(LyricLine(0, "♪"), LyricLine(1, "♪ La la"))))
    }

    @Test(timeout = 20_000)
    fun aLineOfNothingButTimesIsReadOnce() {
        // As many as an answer has room for.
        val stamps = "[0:0]".repeat(1_000_000)
        assertEquals(emptyList<LyricLine>(), SyncedLyrics.parse("${stamps}a"))
        assertEquals(emptyList<LyricLine>(), SyncedLyrics.parse("[00:01.00]b\n${stamps}a"))
        // Only those it opens with are times.
        assertEquals(listOf(LyricLine(1_000, "a [00:02.00]"), LyricLine(3_000, "a [00:02.00]")), SyncedLyrics.parse("[00:01.00][00:03.00]a [00:02.00]"))
        assertEquals(emptyList<LyricLine>(), SyncedLyrics.parse("a[00:01.00]"))
    }

    @Test
    fun aLineSungTwiceIsInPlaceBothTimes() {
        // A chorus written once with both its times, the later one first.
        val lines = SyncedLyrics.parse("[00:20.00][00:05.00] Chorus\n[00:10.00] Verse")
        assertEquals(listOf(LyricLine(5_000, "Chorus"), LyricLine(10_000, "Verse"), LyricLine(20_000, "Chorus")), lines)
        // Three-digit fractions, and a colon before them as some players write it.
        assertEquals(listOf(LyricLine(1_234, "Exact")), SyncedLyrics.parse("[00:01:234] Exact"))
    }

    @Test
    fun anOffsetTagMovesEveryLine() {
        // Sooner by half a second, never before the start.
        assertEquals(
            listOf(LyricLine(0, "First"), LyricLine(9_500, "Second")),
            SyncedLyrics.parse("[ar: Band]\n[offset:+500]\n[00:00.20] First\n[00:10.00] Second")
        )
        // Later, written however.
        assertEquals(listOf(LyricLine(10_250, "Line")), SyncedLyrics.parse("[OFFSET: -250]\n[00:10.00] Line"))
        // A broken one changes nothing.
        assertEquals(listOf(LyricLine(10_000, "Line")), SyncedLyrics.parse("[offset:soon]\n[00:10.00] Line"))
        // So does one that goes on in the next line, and only the first counts.
        assertEquals(listOf(LyricLine(10_000, "Line")), SyncedLyrics.parse("[offset:\n+500]\n[00:10.00] Line"))
        assertEquals(listOf(LyricLine(9_500, "Line")), SyncedLyrics.parse("[ti: Song]\n[offset:+500]\n[offset:+900]\n[00:10.00] Line"))
        // So does one too big to count.
        assertEquals(listOf(LyricLine(10_000, "Line")), SyncedLyrics.parse("[offset:99999999999999999999]\n[00:10.00] Line"))
    }

    @Test
    fun aBlankLineStaysOnlyWhereNothingIsSungForAWhile() {
        val lines = listOf(
            LyricLine(0, ""),
            LyricLine(5_000, "After an intro"),
            LyricLine(8_000, ""),
            LyricLine(9_000, "Right after"),
            LyricLine(10_000, ""),
            LyricLine(11_000, ""),
            LyricLine(30_000, "After a solo"),
            LyricLine(32_000, "")
        )
        assertEquals(
            listOf(LyricLine(0, ""), LyricLine(5_000, "After an intro"), LyricLine(9_000, "Right after"), LyricLine(11_000, ""), LyricLine(30_000, "After a solo")),
            SyncedLyrics.withPauses(lines)
        )
    }

    @Test
    fun theLineSungIsTheLastOneStarted() {
        val lines = listOf(LyricLine(1_000, "One"), LyricLine(2_000, "Two"))
        assertEquals(-1, SyncedLyrics.indexAt(lines, 999, byEar = false))
        assertEquals(0, SyncedLyrics.indexAt(lines, 1_000, byEar = false))
        assertEquals(1, SyncedLyrics.indexAt(lines, 60_000, byEar = false))
        // Timed by a service, a line's end says nothing: it goes on till the next.
        assertEquals(0, SyncedLyrics.indexAt(listOf(LyricLine(1_000, "One", endMs = 1_500), LyricLine(2_000, "Two")), 1_800, byEar = false))
    }

    @Test
    fun aLineHeardWithTheNextNotIsLitTillItEnds() {
        val lines = listOf(LyricLine(1_000, "One", endMs = 3_000), LyricLine(LyricLine.NOT_HEARD, "Two"), LyricLine(9_000, "Three"))
        assertEquals(0, SyncedLyrics.indexAt(lines, 3_000, byEar = true))
        // Past its end, nothing's known to be sung till the next line heard.
        assertEquals(-1, SyncedLyrics.indexAt(lines, 3_001, byEar = true))
        assertEquals(2, SyncedLyrics.indexAt(lines, 9_000, byEar = true))
        assertEquals(listOf(true, false, true), lines.map { it.heard })
        // With the line between left out, as a blank one is under the player, it still goes dark there.
        assertEquals(-1, SyncedLyrics.indexAt(lines.filter { it.heard }, 3_001, byEar = true))
    }

    @Test
    fun theLastLineIsLitTillItEndsOnlyWhenTimedByEar() {
        val lines = listOf(LyricLine(1_000, "One"), LyricLine(4_000, "Two", endMs = 6_000))
        assertEquals(1, SyncedLyrics.indexAt(lines, 6_000, byEar = true))
        // What's sung after it isn't known.
        assertEquals(-1, SyncedLyrics.indexAt(lines, 6_001, byEar = true))
        // Timed by a service, its outro is still it.
        assertEquals(1, SyncedLyrics.indexAt(lines, 6_001, byEar = false))
        // With no end said, it stays lit either way.
        assertEquals(0, SyncedLyrics.indexAt(listOf(LyricLine(1_000, "One")), 60_000, byEar = true))
    }

    @Test
    fun theLineLitChangesAsLinesHeardStartAndJustPastWhereOnesGoingDarkEnd() {
        val lines = listOf(
            LyricLine(1_000, "One", endMs = 3_000),
            LyricLine(LyricLine.NOT_HEARD, "Two"),
            LyricLine(9_000, "Three"),
            LyricLine(12_000, "Four", endMs = 14_000)
        )
        // A line not heard is never lit, so it changes nothing, and nothing waits for it.
        assertEquals(listOf(1_000L, 3_001L, 9_000L, 12_000L, 14_001L), SyncedLyrics.changes(lines, byEar = true))
        // Timed by a service, the last line goes on, and the lines with ends say nothing more.
        assertEquals(listOf(1_000L, 9_000L, 12_000L), SyncedLyrics.changes(lines.filter { it.heard }, byEar = false))
        // Each change is where indexAt gives another line.
        SyncedLyrics.changes(lines, byEar = true).forEach { at -> assertNotEquals(SyncedLyrics.indexAt(lines, at - 1, byEar = true), SyncedLyrics.indexAt(lines, at, byEar = true)) }
        // Past the last line's end, nothing changes again, however near the end of time.
        assertEquals(null, SyncedLyrics.nextAfter(SyncedLyrics.changes(lines, byEar = true), 14_001))
    }

    @Test
    fun aClockMovesOnOnlyWhilePlaying() {
        val playing = PlaybackClock(positionMs = 10_000, atMs = 1_000, speed = 1.5f)
        assertEquals(13_000, playing.positionAt(3_000))
        assertEquals(10_000, playing.copy(playing = false).positionAt(3_000))
    }

    @Test
    fun wordsTimedFasterThanAnyoneSingsAreRushed() {
        // Timed by guesswork: two lines of eight syllables each gone in about half a second.
        val guessed = listOf(
            LyricLine(43_480, "金色のブレス"),
            LyricLine(44_640, "きらめいたピアス"),
            LyricLine(45_200, "Ah　ブローした髪を"),
            LyricLine(134_350, "たそがれのワイン"),
            LyricLine(134_990, "Ah　振りまわす恋を"),
            LyricLine(142_200, "楽しんで　罪さ")
        )
        assertEquals(true, SyncedLyrics.rushed(guessed))
        // One such line can be a slip.
        assertEquals(false, SyncedLyrics.rushed(guessed.take(3)))
        // Fast rap, eleven words a second, is still sung.
        val rap = listOf(
            LyricLine(179_400, "I don't wanna hurt 'em, but I did, I'm in a fit of rage"),
            LyricLine(180_620, "I got a trailer full of money and I'm paid in full"),
            LyricLine(181_670, "Murder, murder, murder")
        )
        assertEquals(false, SyncedLyrics.rushed(rap))
        // The same lines sung faster than twelve words a second, twice, are rushed.
        val tooFast = listOf(LyricLine(0, rap[0].text), LyricLine(1_000, rap[1].text), LyricLine(1_900, "End"))
        assertEquals(true, SyncedLyrics.rushed(tooFast))
        // Short calls, "Oh, yeah", can go by in a moment.
        val calls = listOf(LyricLine(0, "Oh, yeah"), LyricLine(100, "Hey hey"), LyricLine(200, "Oh, yeah"), LyricLine(300, "Ho"))
        assertEquals(false, SyncedLyrics.rushed(calls))
        // Korean and Chinese count by syllable too.
        assertEquals(true, SyncedLyrics.rushed(listOf(LyricLine(0, "사랑해요 정말로"), LyricLine(300, "我爱你中国人"), LyricLine(600, "끝"))))
        assertEquals(false, SyncedLyrics.rushed(emptyList()))
        // Exactly twelve sounds a second can still be sung; a millisecond less is too fast.
        val atTheLimit = listOf(LyricLine(0, "one two three"), LyricLine(250, "four five six"), LyricLine(500, "seven eight nine"))
        assertEquals(false, SyncedLyrics.rushed(atTheLimit))
        assertEquals(true, SyncedLyrics.rushed(listOf(LyricLine(0, "one two three"), LyricLine(249, "four five six"), LyricLine(498, "seven"))))
    }

    @Test
    fun enhancedLrcTimesEachWordToo() {
        val lines = SyncedLyrics.parse("[offset:+100]\n[00:01.00] <00:01.00>Hello <00:01.50>big<00:01.80> <00:02.00>world<00:02.60>\n[00:03.00] Plain line")
        assertEquals(
            listOf(
                LyricLine(900, "Hello big world", listOf(TimedWord(900, "Hello "), TimedWord(1_400, "big "), TimedWord(1_900, "world"))),
                LyricLine(2_900, "Plain line")
            ),
            lines
        )
        // Words only partly timed, or a line sung twice, aren't timed word by word.
        assertEquals(listOf(LyricLine(1_000, "Hello world")), SyncedLyrics.parse("[00:01.00] Hello <00:01.50>world"))
        assertEquals(listOf(LyricLine(1_000, "Hi there"), LyricLine(5_000, "Hi there")), SyncedLyrics.parse("[00:01.00][00:05.00]<00:01.00>Hi <00:01.30>there"))
    }

    /** Words out of order, or before their line, are timed wrong, which says nothing of when the line is sung. */
    @Test
    fun wordsTimedWrongLeaveTheLineItsTime() {
        val right = listOf(20_000L, 21_000L)
        for ((line, words) in listOf(
            "<00:10.00>Alpha <00:11.00>bravo" to listOf(10_000L, 11_000L),
            "<00:10.00>Alpha <00:10.00>bravo" to listOf(10_000L, 10_000L),
            "<00:09.99>Alpha <00:11.00>bravo" to emptyList(),
            "<00:12.00>Alpha <00:11.00>bravo" to emptyList(),
            "Alpha bravo" to emptyList()
        )) {
            val lines = SyncedLyrics.parse("[00:10.00]$line\n[00:20.00]<00:20.00>Charlie <00:21.00>delta")
            assertEquals(line, listOf(words, right), lines.map { it.words.map(TimedWord::timeMs) })
            assertEquals(line, 10_000L to "Alpha bravo", lines[0].timeMs to lines[0].text)
            assertTrue(line, TimingEvidence.usable(lines, 200_000))
        }
        // With all moved to the start, neither is before the other.
        assertEquals(listOf(0L, 0L), SyncedLyrics.parse("[offset:+5000]\n[00:01.00]<00:00.50>Alpha <00:02.00>bravo").single().words.map(TimedWord::timeMs))
    }

    @Test
    fun netEaseWordByWordLinesAreReadWithoutItsCredits() {
        val yrc = """
            {"t":0,"c":[{"tx":"作词: "},{"tx":"Someone"}]}
            [23550,120](23550,120,0)Yeah
            [27360,1290](27360,240,0)I've (27600,90,0)been (27690,360,0)tryna (28050,600,0)call
            [30000,500](30000,500,0)
            [30500,200](30500,200,0)♪
            [30700,300](30700,100,0)♪ (30800,200,0)Music
            [31000,0](31000,0,0)Hm
            not a line
        """.trimIndent()
        assertEquals(
            listOf(
                // Each ends when NetEase says, unless it gives it no length.
                LyricLine(23_550, "Yeah", listOf(TimedWord(23_550, "Yeah")), endMs = 23_670),
                LyricLine(27_360, "I've been tryna call", listOf(TimedWord(27_360, "I've "), TimedWord(27_600, "been "), TimedWord(27_690, "tryna "), TimedWord(28_050, "call")), endMs = 28_650),
                LyricLine(31_000, "Hm", listOf(TimedWord(31_000, "Hm")))
            ),
            SyncedLyrics.parseWordByWord(yrc)
        )
        assertEquals(emptyList<LyricLine>(), SyncedLyrics.parseWordByWord(""))
    }

    @Test
    fun aWordIsSungOnceItsTimeComes() {
        val words = listOf(TimedWord(1_000, "Hello "), TimedWord(1_500, "world"))
        assertEquals(0, SyncedLyrics.wordsSungBy(words, 999))
        assertEquals(1, SyncedLyrics.wordsSungBy(words, 1_000))
        assertEquals(1, SyncedLyrics.wordsSungBy(words, 1_499))
        assertEquals(2, SyncedLyrics.wordsSungBy(words, 9_000))
    }

    @Test
    fun theNextChangeIsTheNearestTimeAfterNow() {
        // Not in order, as lines from some services come.
        val times = listOf(20_000L, 0L, 10_000L)
        assertEquals(0L, SyncedLyrics.nextAfter(times, -1))
        assertEquals(10_000L, SyncedLyrics.nextAfter(times, 0))
        assertEquals(20_000L, SyncedLyrics.nextAfter(times, 10_000))
        assertEquals(null, SyncedLyrics.nextAfter(times, 20_000))
        assertEquals(null, SyncedLyrics.nextAfter(emptyList(), 0))
    }

    @Test
    fun aSongIsLastSungAtItsLastLineOrWord() {
        fun last(sheet: String) = SyncedLyrics.lastSungMs(SyncedLyrics.parse("[00:01.00]First\n$sheet"))
        for ((sheet, ms) in listOf(
            "" to 1_000L,
            "[03:10.00]Last" to 190_000L,
            // A note, a pause, a mark or an ad that ends a sheet isn't sung.
            "[03:10.00]Last\n[03:35.00](x2)" to 190_000L,
            "[03:10.00]Last\n[03:35.00] " to 190_000L,
            "[03:10.00]Last\n[03:35.00]♪\n[03:36.00]More at www.lyrics.example" to 190_000L,
            "[03:35.00]Last (x2)" to 215_000L,
            // Its words say more than when it starts, but for a note timed as one, however many words it's timed as.
            "[03:10.00]<03:10.00>Very <03:35.00>last" to 215_000L,
            "[03:10.00]<03:10.00>Last <03:35.00>(x2)" to 190_000L,
            "[03:10.00]<03:10.00>Last <03:35.00>(repeat <03:36.00>2 times)" to 190_000L,
            "[03:10.00]<03:10.00>Last <03:35.00>♪" to 190_000L,
            "[03:10.00]<03:09.00>Last" to 190_000L,
            // The next line can start while the last word of the one before is still to come.
            "[03:00.00]<03:00.00>Held <03:25.00>long\n[03:10.00]<03:10.00>Over <03:11.00>it" to 205_000L,
            "[03:00.00]<03:00.00>Held <03:25.00>(x2)\n[03:10.00]Over it" to 190_000L
        )) assertEquals(sheet, ms, last(sheet))
        assertEquals(5L, SyncedLyrics.lastSungMs(listOf(LyricLine(5, "Sung"), LyricLine(LyricLine.UNMATCHED_CUE, "Not placed"))))
        assertEquals(null, SyncedLyrics.lastSungMs(listOf(LyricLine(5, "(x2)"))))
        assertEquals(null, SyncedLyrics.lastSungMs(emptyList()))
    }

    @Test
    fun wordsSungAfterARecordingEndsAreAnothers() {
        val sung = listOf(LyricLine(1_000, "Sung"), LyricLine(203_000, "Last"))
        for ((playingMs, theyEnd) in listOf(200_000L to true, 199_999L to false, null to true)) assertEquals("$playingMs", theyEnd, endIn(sung, playingMs))
        assertTrue(endIn(emptyList(), 0))
    }

    @Test
    fun aSongWaitsUntilItsNextChange() {
        val clock = PlaybackClock(positionMs = 1_000, atMs = 50_000)
        // 2 s into the song, a change at 5 s is 3 s away.
        assertEquals(3_000L, clock.untilMs(51_000) { 5_000 })
        // The place asked about is where the song is now, not where the clock was read.
        assertEquals(500L, clock.untilMs(51_000) { it + 500 })
        // At double speed it comes in half the time, and at half speed in twice.
        assertEquals(1_500L, clock.copy(speed = 2f).untilMs(50_500) { 5_000 })
        assertEquals(6_000L, clock.copy(speed = 0.5f).untilMs(52_000) { 5_000 })
        // At 1.5×, 666 ms is still short of the next second.
        assertEquals(667L, clock.copy(speed = 1.5f).untilMs(50_000) { 2_000 })
        // A change that's due, or just passed, is looked at on the next moment, never in a tight loop.
        assertEquals(1L, clock.untilMs(51_000) { 2_000 })
        assertEquals(1L, clock.untilMs(51_000) { 1_500 })
        // Nothing changes again: no wait at all.
        assertEquals(null, clock.untilMs(51_000) { null })
        // A song that's paused, or isn't moving, never gets there.
        assertEquals(null, clock.copy(playing = false).untilMs(51_000) { 5_000 })
        assertEquals(null, clock.copy(speed = 0f).untilMs(51_000) { 5_000 })
    }

    @Test
    fun aLineWhoseOnlyTimedWordsAreANoteKeepsItsOwnWordsAndItsEnd() {
        val line = LyricLine(1_000, "Hello there (Repeat 2 times)", listOf(TimedWord(1_000, "(Repeat "), TimedWord(1_200, "2 times)")), endMs = 3_000)
        assertEquals(LyricLine(1_000, "Hello there", emptyList(), endMs = 3_000), withoutPerformanceNotes(line))
    }
}
