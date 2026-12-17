package com.astrovm.crosstune

import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What follows a playing song's place moves on as the song does: the bar's thin line, the player's
 * clock and its peek, the line sung, its words and its chords. Between two changes the app leaves
 * the song alone: it asks where the song is only when something shown is due to change, never every
 * frame, which kept a phone busy the whole song.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", shadows = [HeldSystemClock::class])
class FollowsTheSongTest {

    /**
     * Outside the Compose rule, and before its 15 s idle limit, so a wait that stalls says on what: the
     * screen's frames, or a machine short of CPU or memory (Issue #1454).
     */
    @get:Rule(order = 0)
    val hangDump = HangDump(afterMs = 10_000)

    @get:Rule(order = 1)
    val compose = createComposeRule()

    /** Where the song is, as the music app says. */
    private var following by mutableStateOf<Following?>(null)

    private fun pausedAt(ms: Long) = Following(PlaybackClock(ms, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = true, durationMs = 200_000)

    /** The song, 200 s long, playing from [ms] since now. */
    private fun playingFrom(ms: Long) = pausedAt(ms).copy(clock = PlaybackClock(ms, SystemClock.elapsedRealtime(), playing = true))

    /** Android's clock, held, so the song is only ever where the test moved it. */
    @Before
    fun holdTheClock() {
        HeldSystemClock.hold()
    }

    /**
     * Shows [screen] and lets it settle, then holds the screen's clock too, so from here both move
     * only as [passes] moves them, together.
     */
    private fun show(screen: @Composable () -> Unit) {
        compose.setContent { CrosstuneTheme { screen() } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    /** The song plays on from [ms], said as long ago as the screen takes to show it. */
    private fun playsFrom(ms: Long) {
        following = playingFrom(ms - SETTLE_MS)
        settles()
    }

    /** Long enough for a change to show: it's composed, looked at again and drawn, a frame each, and a lazy list's lines take more. */
    private fun settles() = passes(SETTLE_MS)

    /** [ms] of the song go by, a frame at a time, as on a phone: Android's clock and the screen's both move on. */
    private fun passes(ms: Long) {
        // What the test changed shows in the next frame, as it would have if the app had changed it.
        Snapshot.sendApplyNotifications()
        var left = ms
        while (left > 0) {
            val step = minOf(left, FRAME_MS)
            HeldSystemClock.moveOn(step)
            compose.mainClock.advanceTimeBy(step)
            left -= step
        }
        compose.waitForIdle()
    }

    /**
     * [ms] go by, and the app asked where the song is less than once each 10 ms: what's shown changes
     * every 100 ms at most, and a screen drawn again each frame, at 120 Hz, would ask more often.
     */
    private fun passesAskingRarely(ms: Long) {
        val before = HeldSystemClock.asked
        passes(ms)
        val asked = HeldSystemClock.asked - before
        assertTrue("Asked where the song is $asked times in $ms ms", asked < ms / 10)
    }

    /**
     * The next frame only, after what the test changed: what's composed as soon as the change shows,
     * before anything the change started has run.
     */
    private fun nextFrame() {
        Snapshot.sendApplyNotifications()
        HeldSystemClock.moveOn(FRAME_MS)
        compose.mainClock.advanceTimeByFrame()
    }

    /** [count] lines of [song], one each 3 s from the start. */
    private fun linesOf(song: String, count: Int) = (0 until count).map { LyricLine(it * 3_000L, "$song line $it") }

    @Test
    fun whatFollowsTheSongIsMadeForTheSongItsComposedWithFromTheFirstFrame() {
        var song by mutableStateOf("Old")
        val composed = mutableListOf<String>()
        following = pausedAt(158_000)
        show {
            val made = rememberWhilePlaying(following, song, { null }) { position -> "$song at ${position / 1_000}" }
            composed += "$song: $made"
        }
        // The app goes on to the next song: its clock and what's made of it change together.
        song = "New"
        following = pausedAt(1_000)
        settles()
        assertEquals(listOf("Old: Old at 158", "New: New at 1"), composed.distinct())
    }

    private fun exists(text: String) = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    // The bar at the bottom of the main screen.

    @Test
    fun theBarsLineStartsTheNextSongWhereThatSongIsFromTheFirstFrame() {
        following = pausedAt(158_000)
        bar()
        assertPlayed(158_000, of = 200_000)
        following = pausedAt(1_200)
        nextFrame()
        assertPlayed(1_200, of = 200_000)
    }

    private fun bar(lengthMs: Long? = null) = show {
        CrosstuneScreen(UiState(playingNow = following?.let { NowPlaying(MusicMetadata("Song", "Band", lengthMs = lengthMs), it) }), ScreenActions())
    }

    @Test
    @Config(qualifiers = "de-w320dp-h891dp-xxhdpi", fontScale = 2f)
    fun theGermanNearbySourceIsVisibleAtTheLargestFontOnANarrowPhone() =
        assertNearbySourceIsVisible("In der Nähe gehört")

    @Test
    @Config(qualifiers = "it-w320dp-h891dp-xxhdpi", fontScale = 2f)
    fun theLongestNearbySourceIsVisibleAtTheLargestFontOnANarrowPhone() =
        assertNearbySourceIsVisible("Sentito nelle vicinanze")

    private fun assertNearbySourceIsVisible(label: String) {
        val station = Unnamed("com.example.radio", "Fixture Radio", "Fixture FM")
        val song = MusicMetadata("Fixture Song", "Fixture Artist")
        show {
            CrosstuneScreen(UiState(playingUnnamed = PlayingUnnamed(station, Heard.Song(song, null, inRoom = true))), ScreenActions())
        }
        val layouts = mutableListOf<TextLayoutResult>()
        val bar = hasAnyAncestor(hasTestTag(NOW_PLAYING_TAG))
        compose.onNode(bar and hasText("$label · Fixture Artist"), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        val layout = layouts.single()
        val visibleEnd = layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)
        assertTrue("Only $visibleEnd of ${label.length} source characters are visible", visibleEnd >= label.length)
    }

    @Test
    fun aSongHeardByTheMicrophoneSaysItWasHeardNearby() {
        val station = Unnamed("com.example.radio", "Fixture Radio", "Fixture FM")
        val song = MusicMetadata("Fixture Song", "Fixture Artist")
        show {
            CrosstuneScreen(UiState(playingUnnamed = PlayingUnnamed(station, Heard.Song(song, null, inRoom = true))), ScreenActions())
        }
        val bar = hasAnyAncestor(hasTestTag(NOW_PLAYING_TAG))
        compose.onNode(bar and hasText("Fixture Song"), useUnmergedTree = true).assertExists()
        compose.onNode(bar and hasText("Heard nearby · Fixture Artist"), useUnmergedTree = true).assertExists()
        compose.onNode(bar and hasText("Fixture Radio", substring = true), useUnmergedTree = true).assertDoesNotExist()
    }

    private val playedSoFar = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and hasAnyAncestor(hasTestTag(NOW_PLAYING_TAG))

    /** How far along the bar's line is, or null when it has none. */
    private fun played(): Float? = compose.onAllNodes(playedSoFar, useUnmergedTree = true).fetchSemanticsNodes()
        .singleOrNull()?.config?.get(SemanticsProperties.ProgressBarRangeInfo)?.current

    private fun assertPlayed(ms: Long, of: Long) = assertEquals(ms.toFloat() / of, requireNotNull(played()) { "The bar has no line" }, 0.0001f)

    @Test
    fun theBarsLineShowsHowFarTheSongIsAndMovesOnAsItPlays() {
        following = pausedAt(0)
        bar()
        // 200 s long, so the line takes steps of 400 ms. Partway into one, from when the song played on,
        // it shows where that step started.
        playsFrom(100_350)
        assertPlayed(100_000, of = 200_000)
        // Into the next step, it moves on with it.
        passes(400)
        assertPlayed(100_400, of = 200_000)
        passesAskingRarely(2_000)
        assertPlayed(102_400, of = 200_000)
    }

    @Test
    fun theBarHasALineOnlyForASongOfKnownLength() {
        following = pausedAt(30_000).copy(durationMs = null)
        bar()
        assertNull(played())
    }

    @Test
    fun theBarGoesByTheSongsOwnLengthWhenTheAppDoesntSay() {
        following = pausedAt(30_000).copy(durationMs = null)
        bar(lengthMs = 120_000)
        assertPlayed(30_000, of = 120_000)
    }

    // The player.

    /** The player, with [lines] timed by ear as [byEar] says, and the colors of a line sung and of one not. */
    private fun player(lines: List<LyricLine> = emptyList(), phone: Phone = Phone.OTHER, onSeek: (Long) -> Unit = {}) {
        playerLines = lines
        show {
            sungInk = MaterialTheme.colorScheme.onSurface
            waitingInk = MaterialTheme.colorScheme.onSurfaceVariant
            PlayerScreen(UiState(canFollowApps = true, phone = phone, linesEarlyMs = 0, player = PlayerState(MusicMetadata("Song", "Band"), null, following = following, lines = playerLines, linesByEar = byEar)), ScreenActions(onPlayerSeek = onSeek))
        }
    }

    /** The player's song's words, which change as the app goes on to another song. */
    private var playerLines by mutableStateOf(emptyList<LyricLine>())

    private var sungInk = Color.Unspecified
    private var waitingInk = Color.Unspecified

    /** The color [text] is drawn in, as it's shown alone, once a line's faded in. */
    private fun inkOf(text: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(text), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        return layouts.single().layoutInput.style.color
    }

    @Test
    fun thePlayersClockShowsTheSecondTheSongIsInAndTicksOnTheNext() {
        following = pausedAt(0)
        player()
        // Late in the second second, it's still that one.
        playsFrom(1_950)
        assertTrue(exists("0:01"))
        // The next shows as soon as the song gets there.
        passes(150)
        assertTrue(exists("0:02"))
        passesAskingRarely(2_000)
        assertTrue(exists("0:04"))
    }

    @Test
    fun thePlayersClockPausedLateInASecondShowsThatSecond() {
        following = pausedAt(1_960)
        player()
        assertTrue(exists("0:01"))
    }

    /** Where the player's slider is, in ms of the song. */
    private fun slider(): Float = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo), useUnmergedTree = true)
        .fetchSemanticsNodes().single().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun seekTo(ms: Long) {
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(ms.toFloat())) }
        settles()
    }

    @Test
    fun thePausedPlayerKeepsFractionalSeeksOnShortAndLongSongs() {
        val sent = mutableListOf<Long>()
        following = pausedAt(0).copy(durationMs = 10_000)
        player(onSeek = { sent += it })
        for ((duration, target, label) in listOf(Triple(10_000L, 8_700L, "0:08"), Triple(200_000L, 83_700L, "1:23"))) {
            following = pausedAt(0).copy(durationMs = duration)
            settles()
            seekTo(target)
            assertEquals(target.toFloat(), slider())
            following = pausedAt(target).copy(durationMs = duration)
            settles()
            assertEquals(target.toFloat(), slider())
            assertTrue(exists(label))
            passes(2_000)
            assertEquals(target.toFloat(), slider())
        }
        assertEquals(listOf(8_700L, 83_700L), sent)
    }

    @Test
    fun draggingTheShortSongKeepsThePositionReportedByTheMusicApp() {
        val sent = mutableListOf<Long>()
        following = pausedAt(1_000).copy(durationMs = 10_000)
        player(onSeek = { sent += it })
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).performTouchInput {
            swipe(Offset(width * 0.1f, center.y), Offset(width * 0.87f, center.y))
        }
        settles()
        val target = sent.single()
        assertTrue(target in 7_000L..9_500L)
        assertTrue(target % 1_000 != 0L)
        following = pausedAt(target).copy(durationMs = 10_000)
        passes(2_000)
        assertEquals(target.toFloat(), slider())
    }

    @Test
    fun anEarlierSeekTimeoutDoesNotDiscardTheNextDrag() {
        val sent = mutableListOf<Long>()
        following = pausedAt(1_000).copy(durationMs = 10_000)
        player(onSeek = { sent += it })
        seekTo(3_000)
        passes(1_000)

        val node = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        node.performTouchInput {
            down(Offset(width * 0.3f, center.y))
            moveTo(Offset(width * 0.8f, center.y))
        }
        settles()
        val target = slider()
        assertTrue(target > 7_000)
        passes(500)
        assertEquals(target, slider())
        node.performTouchInput { up() }
        settles()
        assertEquals(listOf(3_000L, target.toLong()), sent)
    }

    @Test
    fun shuffleDoesNotMoveTheSliderOrClearAnUnacknowledgedSeek() {
        following = playingFrom(1_000)
        player()
        val first = slider()
        following = requireNotNull(following).copy(shuffle = true)
        settles()
        assertEquals(first, slider())

        seekTo(83_700)
        following = requireNotNull(following).copy(shuffle = false)
        settles()
        assertEquals(83_700f, slider())
        following = pausedAt(83_700)
        settles()
        assertEquals(83_700f, slider())
    }

    @Test
    fun theTvPlayersNextSeekStartsAtTheFractionTheMusicAppReports() {
        val sent = mutableListOf<Long>()
        following = pausedAt(0)
        player(phone = Phone.TV, onSeek = { sent += it })
        val sliderNode = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        sliderNode.requestFocus()
        sliderNode.performKeyInput { pressKey(Key.DirectionRight) }
        settles()
        val step = sent.single()
        assertTrue(step > 0)

        seekTo(83_700)
        following = pausedAt(83_700)
        settles()
        sliderNode.performKeyInput { pressKey(Key.DirectionRight) }
        settles()
        assertEquals(listOf(step, 83_700L, 83_700L + step), sent)
    }

    @Test
    fun thePlayingSliderKeepsTheReportedFractionAfterALateSeekAcknowledgment() {
        val sent = mutableListOf<Long>()
        following = pausedAt(0)
        player(onSeek = { sent += it })
        seekTo(83_300)
        passes(400)
        assertEquals(83_300f, slider())

        val clock = PlaybackClock(83_300, SystemClock.elapsedRealtime() - 150, speed = 2f)
        following = pausedAt(0).copy(clock = clock)
        settles()
        assertTrue("The acknowledged position was ${slider()}", slider() in 83_600f..83_920f)
        assertTrue(exists("1:23"))
        passes(160)
        assertTrue("The slider did not reach the next second: ${slider()}", slider() in 84_000f..84_080f)
        assertTrue(exists("1:24"))
        assertEquals(listOf(83_300L), sent)
    }

    @Test
    fun thePlayersSliderMovesOnOncePerSecondLikeItsClock() {
        following = pausedAt(0)
        player()
        playsFrom(1_050)
        // Each frame of 3 s looked at: it moves on once a second, as the clock under it does, not
        // each 100 ms, which composed the player's clock and slider again 10 times a second.
        val seen = mutableListOf(slider())
        repeat((3_000 / FRAME_MS).toInt()) {
            passes(FRAME_MS)
            slider().takeIf { it != seen.last() }?.let(seen::add)
        }
        assertEquals(listOf(1L, 2L, 3L, 4L), seen.map { it.toLong() / 1_000 })
    }

    @Test
    fun thePlayersClockAndSliderStartTheNextSongWhereThatSongIsFromTheFirstFrame() {
        following = pausedAt(158_000)
        player()
        assertTrue(exists("2:38"))
        following = pausedAt(1_000)
        nextFrame()
        assertFalse(exists("2:38"))
        assertTrue(exists("0:01"))
        assertEquals(1_000f, slider())
    }

    @Test
    fun thePlayersPeekGoesOnToANextSongWithFewerLinesThanTheOneBeforeHadSung() {
        // Far into a long song, past where the next song's words end, as when Spotify went on in issue 1358.
        following = pausedAt(158_000)
        player(linesOf("Old", 60))
        assertTrue(exists("Old line 52"))
        // The app goes on to the next song, with its words there at once: the peek shows its first line from the first frame.
        playerLines = linesOf("New", 42)
        following = pausedAt(0)
        nextFrame()
        assertTrue(exists("New line 0"))
        // Once the line before has faded out, the next song's first line is all there is.
        passes(FADE_MS)
        assertTrue(exists("New line 0"))
        assertFalse(exists("Old line 52"))
    }

    private val peekLines = listOf(LyricLine(1_000, "One"), LyricLine(20_000, "Two"), LyricLine(40_000, "Three"))

    @Test
    fun thePlayersPeekDoesNotTakeTheStreamsPlaceForTheSongs() {
        following = pausedAt(64_000).copy(appPackage = "com.ilv.vradio", app = "VRadio", canSeek = false)
        player(peekLines)
        assertFalse(exists("Three"))
        assertTrue(exists("One"))
        // The same label and controls on another player say nothing about its clock.
        following = pausedAt(64_000).copy(appPackage = "org.example.player", app = "VRadio", canSeek = false)
        passes(FADE_MS)
        assertTrue(exists("Three"))
        following = null
        passes(FADE_MS)
        assertTrue(exists("One"))
    }

    @Test
    fun thePlayersPeekMovesToTheNextLineAsItsSung() {
        following = pausedAt(0)
        player(peekLines)
        playsFrom(19_800)
        assertTrue(exists("One"))
        assertFalse(exists("Two"))
        passes(300)
        assertTrue(exists("Two"))
        passesAskingRarely(2_000)
        assertTrue(exists("Two"))
        assertFalse(exists("One"))
    }

    @Test
    fun thePlayersPeekShowsTheFirstLineDimmedTillItsSung() {
        following = pausedAt(0)
        // Timed by a service, word by word, so each line says where its words end.
        player(peekLines.map { it.copy(endMs = it.timeMs + 2_000) })
        assertEquals(waitingInk, inkOf("One"))
        playsFrom(1_000)
        passes(FADE_MS)
        assertEquals(sungInk, inkOf("One"))
        // The last line is up through the outro, past where its words end, as it's lit in the words.
        playsFrom(150_000)
        passes(FADE_MS)
        assertEquals(sungInk, inkOf("Three"))
    }

    @Test
    fun thePlayersPeekGoesByTheLinesHeard() {
        following = pausedAt(0)
        byEar = true
        // With a blank line after the first, which the peek leaves out.
        player(heardLines.take(1) + LyricLine(LyricLine.NOT_HEARD, "") + heardLines.drop(1))
        playsFrom(12_000)
        passes(FADE_MS)
        assertEquals(sungInk, inkOf(heardLines[0].text))
        // Sung through, it's not up as if still sung: the line coming next in the words is, dimmed.
        passes(1_000)
        assertFalse(exists(heardLines[0].text))
        assertEquals(waitingInk, inkOf(heardLines[1].text))
        // Nothing changes till the next line heard, so the song's left alone meanwhile.
        passesAskingRarely(16_000)
        assertTrue(exists(heardLines[1].text))
        passes(1_000)
        assertEquals(sungInk, inkOf(heardLines[3].text))
        assertFalse(exists(heardLines[1].text))
        // Past the last line, sung through, nothing comes: it stays, dimmed.
        passes(3_000)
        assertEquals(waitingInk, inkOf(heardLines[3].text))
    }

    @Test
    fun thePlayersPeekGoesByTheLinesHeardOnceTheyreSaidToBe() {
        following = pausedAt(0)
        player(heardLines)
        playsFrom(13_200)
        passes(FADE_MS)
        // Taken for a service's, the line heard is up till the next.
        assertEquals(sungInk, inkOf(heardLines[0].text))
        // The same lines, said to be timed by ear, go by what's heard from then on.
        byEar = true
        passes(FADE_MS)
        assertEquals(waitingInk, inkOf(heardLines[1].text))
        playsFrom(32_000)
        passes(FADE_MS)
        assertEquals(sungInk, inkOf(heardLines[3].text))
        passes(1_500)
        assertEquals(waitingInk, inkOf(heardLines[3].text))
    }

    @Test
    fun thePlayersPeekShowsALineFromTheMomentItStarts() {
        following = pausedAt(20_000)
        player(peekLines)
        assertTrue(exists("Two"))
        assertFalse(exists("One"))
    }

    // The words.

    private val lines = listOf(
        LyricLine(1_000, "Walking down the river road", listOf(TimedWord(1_000, "Walking "), TimedWord(1_600, "down "), TimedWord(2_000, "the "), TimedWord(2_300, "river "), TimedWord(2_900, "road"))),
        LyricLine(5_000, ""),
        LyricLine(9_000, "Singing to the morning light")
    )

    private val sheet = ChordSheet(
        listOf(SheetLine(lines[0].text, listOf(Chord(0, "G"), Chord(8, "C"), Chord(16, "Em"), Chord(27, "D")))),
        site = ChordSite.ULTIMATE_GUITAR,
        url = "https://tabs.ultimate-guitar.com/tab/river-1"
    )

    private var lyricsSong by mutableStateOf(MusicMetadata("River Road", "The Walkers"))

    private var lyricLines by mutableStateOf(lines)

    /** Whether [lyricLines] are timed by the singing heard, the words found having no timing. */
    private var byEar by mutableStateOf(false)

    /** The chords [words] shows, which change as the app goes on to another song. */
    private var wordsChords by mutableStateOf(ChordsState())

    private fun words(chords: ChordsState = ChordsState()) {
        wordsChords = chords
        show { WordsScreen() }
    }

    @Composable
    private fun WordsScreen() {
        LyricsScreen(
            UiState(
                lyricsFor = lyricsSong,
                lyrics = lyricLines.joinToString("\n") { it.text },
                lyricLines = lyricLines,
                lyricsTimedByEar = byEar,
                following = following,
                canFollowApps = true,
                chords = wordsChords,
                // Lit on the voice, and none ahead, so the times here are when each line and word lights.
                linesEarlyMs = 0,
                nextLineAheadMs = 0
            ),
            ScreenActions()
        )
    }

    /** The line showing [text], the one with its chords over it when it has them. */
    private fun lineOf(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes()
        .let { nodes -> nodes.firstOrNull { it.config.contains(ChordsShown) } ?: nodes.first() }

    /** Which of the first line's chords is lit, once they're placed over it, which happens off the main thread. */
    private fun chordLit(text: String = lines[0].text): Int {
        fun placed() = lineOf(text).config.contains(ChordsShown)
        compose.waitUntilRunningMain { placed() || run { settles(); placed() } }
        return lineOf(text).config[ChordLit]
    }

    /** How many of [text]'s letters are lit as sung, before the dimmed ones; all of them when none are dimmed. */
    private fun litLetters(text: String): Int {
        val shown = lineOf(text).config[SemanticsProperties.Text].first()
        return shown.spanStyles.filter { it.item.color.alpha < 1f }.minOfOrNull { it.start } ?: shown.length
    }

    @Test
    fun theLineSungLightsAsItStartsAndItsWordsAsTheyreSung() {
        following = pausedAt(0)
        words()
        playsFrom(700)
        // Before it, it's only words.
        assertEquals(lines[0].text.length, litLetters(lines[0].text))
        passes(500)
        assertEquals("Walking ".length, litLetters(lines[0].text))
        passes(600)
        assertEquals("Walking down ".length, litLetters(lines[0].text))
        passesAskingRarely(1_000)
        assertEquals("Walking down the river ".length, litLetters(lines[0].text))
    }

    /** How far down the words' list [text]'s line starts, in dp. */
    private fun lineTop(text: String): Float {
        val list = compose.onNode(hasScrollToIndexAction()).getBoundsInRoot().top
        return (compose.onNode(hasTestTag(LYRIC_LINE_TAG) and hasText(text)).getBoundsInRoot().top - list).value
    }

    @Test
    fun pausingWhileReadingAheadKeepsTheSameVerseInView() {
        lyricLines = (0 until 50).map { LyricLine(it * 4_000L, "Line $it") }
        following = playingFrom(8_500)
        words()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(32)
        settles()
        val top = lineTop("Line 33")
        following = pausedAt(9_000)
        passes(1_000)
        assertEquals(top, lineTop("Line 33"), 1f)
    }

    @Test
    fun closingAPausedVideoDoesNotMoveTheReaderToTheSongClock() {
        lyricLines = (0 until 50).map { LyricLine(it * 4_000L, "Line $it") }
        following = pausedAt(23_000).copy(video = true, reportedPositionMs = 33_000)
        words()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(32)
        settles()
        val top = lineTop("Line 33")
        following = Following(PlaybackClock(23_000, SystemClock.elapsedRealtime(), playing = false), app = null, canSeek = false)
        passes(1_000)
        assertEquals(top, lineTop("Line 33"), 1f)
    }

    @Test
    fun closingAPausedPlayerAfterTheLitLineWasMovedLaterLeavesTheReaderInPlace() {
        lyricLines = (0 until 50).map { LyricLine(it * 4_000L, "Line $it") }
        following = pausedAt(12_050)
        words()
        lyricLines = lyricLines.map { if (it.text == "Line 3") it.copy(timeMs = 12_500) else it }
        settles()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(32)
        settles()
        val top = lineTop("Line 33")
        following = Following(PlaybackClock(12_050, SystemClock.elapsedRealtime(), playing = false), app = null, canSeek = false)
        passes(1_000)
        assertEquals(top, lineTop("Line 33"), 1f)
    }

    @Test
    fun adjustingAPausedVideoKeepsTheReadersPlaceUntilASeek() {
        lyricLines = (0 until 50).map { LyricLine(it * 4_000L, "Line $it") }
        val paused = pausedAt(11_950).copy(video = true, reportedPositionMs = 21_950)
        following = paused
        words()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(32)
        settles()
        val top = lineTop("Line 33")
        // The app has not moved. Taking 100 ms off the video's lead now lights the next line.
        following = paused.copy(clock = paused.clock.copy(positionMs = 12_050))
        passes(1_000)
        assertEquals(top, lineTop("Line 33"), 1f)
        following = pausedAt(80_000).copy(video = true)
        passes(1_000)
        assertEquals(184f, lineTop("Line 20"), 1f)
    }

    @Test
    fun theLineSungIsScrolledToAThirdOfTheWayDownAndBackUpForTheFirstLine() {
        lyricLines = (0 until 20).map { LyricLine(it * 4_000L, "Line $it") }
        following = pausedAt(0)
        words()
        following = pausedAt(40_500)
        passes(1_000)
        // Under the list's own room at the top, lines above it to read back, and the rest for those to come.
        assertEquals(24f + 160f, lineTop("Line 10"), 1f)
        // Back on the first line, the list goes back to its top, as far as it goes.
        following = pausedAt(500)
        passes(1_000)
        assertEquals(24f, lineTop("Line 0"), 1f)
    }

    @Test
    fun theWordsOfTheNextSongLightAsItsSungFromTheFirstFrame() {
        following = pausedAt(2_400)
        words()
        assertEquals("Walking down the river ".length, litLetters(lines[0].text))
        // The next song starts with a line timed word by word too, a word into it.
        val next = LyricLine(1_000, "Rolling on the water", listOf(TimedWord(1_000, "Rolling "), TimedWord(2_000, "on "), TimedWord(3_000, "the "), TimedWord(4_000, "water")))
        lyricLines = listOf(next)
        following = pausedAt(1_500)
        nextFrame()
        assertEquals("Rolling ".length, litLetters(next.text))
    }

    @Test
    fun theChordPlayedIsTheNewOneFromTheFirstFrameOnceTheWordsAreTimedAgain() {
        following = pausedAt(1_700)
        words(ChordsState(on = true, sheet = sheet))
        assertEquals(1, chordLit())
        // Its words lined up to the singing again, the line still starting when it did: "down" is sung later.
        lyricLines = listOf(lines[0].copy(words = lines[0].words.map { if (it.timeMs == 1_000L) it else it.copy(timeMs = it.timeMs + 500) })) + lines.drop(1)
        nextFrame()
        assertEquals(0, lineOf(lines[0].text).config[ChordLit])
        assertEquals("Walking ".length, litLetters(lines[0].text))
    }

    @Test
    fun theChordPlayedMovesOnAsTheLineIsSung() {
        following = pausedAt(1_700)
        words(ChordsState(on = true, sheet = sheet))
        assertEquals(1, chordLit())
        playsFrom(1_700)
        assertEquals(1, chordLit())
        assertEquals("Walking down ".length, litLetters(lines[0].text))
        passesAskingRarely(800)
        assertEquals(2, chordLit())
        assertEquals("Walking down the river ".length, litLetters(lines[0].text))
    }

    @Test
    fun aChordInTheLastJapaneseWordLightsAfterThatWordStarts() {
        val line = LyricLine(10_000, "君の名前を呼んだ夜のこと", listOf(TimedWord(10_000, "君の名前を"), TimedWord(12_000, "呼んだ夜のこと")))
        lyricLines = listOf(line)
        val chords = sheet.copy(lines = listOf(SheetLine(line.text, listOf(Chord(0, "G"), Chord(6, "C")))))
        following = pausedAt(12_279)
        words(ChordsState(on = true, sheet = chords))
        assertEquals(0, chordLit(line.text))
        following = pausedAt(12_280)
        settles()
        assertEquals(1, chordLit(line.text))
    }

    @Test
    fun aChordInTheLastWordUsesTheNextLineOnlyWhenItsTimeIsKnown() {
        val line = LyricLine(10_000, "君の名前を呼んだ夜のこと", listOf(TimedWord(10_000, "君の名前を"), TimedWord(12_000, "呼んだ夜のこと")))
        val next = LyricLine(16_200, "次の行")
        lyricLines = listOf(line, next)
        val chords = sheet.copy(lines = listOf(SheetLine(line.text, listOf(Chord(0, "G"), Chord(6, "C")))))
        following = pausedAt(12_599)
        words(ChordsState(on = true, sheet = chords))
        assertEquals(0, chordLit(line.text))
        following = pausedAt(12_600)
        settles()
        assertEquals(1, chordLit(line.text))

        // Without a time for the next line, fall back to the estimate of 280 ms per character.
        lyricLines = listOf(line, next.copy(timeMs = LyricLine.NOT_HEARD))
        following = pausedAt(12_279)
        settles()
        assertEquals(0, chordLit(line.text))
        following = pausedAt(12_280)
        settles()
        assertEquals(1, chordLit(line.text))
    }

    @Test
    fun aChordInTheLastTimedWordUsesTheNetEaseLineEnd() {
        val line = SyncedLyrics.parseWordByWord("[10000,6200](10000,2000,0)君の名前を(12000,4200,0)呼んだ夜のこと").single()
        lyricLines = listOf(line)
        val chords = sheet.copy(lines = listOf(SheetLine(line.text, listOf(Chord(0, "G"), Chord(6, "C")))))
        following = pausedAt(12_599)
        words(ChordsState(on = true, sheet = chords))
        assertEquals(0, chordLit(line.text))
        following = pausedAt(12_600)
        settles()
        assertEquals(1, chordLit(line.text))
    }

    @Test
    fun wordsTimedAgainLightWithTheirNewTimesUnderChords() {
        following = pausedAt(1_700)
        words(ChordsState(on = true, sheet = sheet))
        assertEquals(1, chordLit())
        assertEquals("Walking down ".length, litLetters(lines[0].text))
        // Its words lined up to the singing again, the line still starting when it did: "down" is sung later.
        lyricLines = listOf(lines[0].copy(words = lines[0].words.map { if (it.timeMs == 1_000L) it else it.copy(timeMs = it.timeMs + 500) })) + lines.drop(1)
        settles()
        assertEquals(0, chordLit())
        assertEquals("Walking ".length, litLetters(lines[0].text))
    }

    /** How far down the words' list [text]'s line starts, in dp. */
    private fun lineTopDp(text: String): Float {
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).fetchSemanticsNode()
        val line = compose.onNode(hasTestTag(LYRIC_LINE_TAG) and hasText(text)).fetchSemanticsNode()
        return with(compose.density) { (line.boundsInRoot.top - list.boundsInRoot.top).toDp().value }
    }

    @Test
    fun theWordsOpenOnTheLineBeingSungRatherThanGlideThereFromTheTop() {
        // Far from the last line, which would hold the list short of where the line sung goes.
        lyricLines = linesOf("Song", 100)
        following = pausedAt(158_000)
        // The screen's clock held from the start: a glide from the top would still be on its first lines.
        compose.mainClock.autoAdvance = false
        words()
        assertEquals(SUNG_LINE_TOP_DP, lineTopDp("Song line 52"), 1f)
        assertFalse(exists("Song line 0"))
    }

    @Test
    fun theLineSungNextGlidesToWhereTheOneBeforeWas() {
        lyricLines = linesOf("Song", 100)
        following = pausedAt(30_000)
        words()
        assertEquals(SUNG_LINE_TOP_DP, lineTopDp("Song line 10"), 1f)
        playsFrom(32_900)
        // On screen just below it, so it glides up rather than jumps.
        assertTrue(lineTopDp("Song line 11") > SUNG_LINE_TOP_DP + 1f)
        passes(1_000)
        assertEquals(listOf("Song line 11"), litLines())
        assertEquals(SUNG_LINE_TOP_DP, lineTopDp("Song line 11"), 1f)
    }

    @Test
    fun theFirstLineComesBackIntoViewWhenTheSongGoesBackToItsStart() {
        lyricLines = linesOf("Song", 100)
        following = pausedAt(90_500)
        words()
        assertFalse(exists("Song line 0"))
        // Moved back to its start in the music app.
        following = pausedAt(500)
        settles()
        assertEquals(listOf("Song line 0"), litLines())
        // As high as the list goes: the first line can't sit lower than its top.
        assertEquals(LIST_TOP_DP, lineTopDp("Song line 0"), 1f)
    }

    @Test
    fun theLineLitIsTheNextSongsFromTheFirstFrame() {
        lyricLines = linesOf("Old", 60)
        following = pausedAt(158_000)
        words()
        assertEquals(listOf("Old line 52"), litLines())
        // The next song has fewer lines than the one before had sung.
        lyricLines = linesOf("New", 42)
        following = pausedAt(120_500)
        nextFrame()
        assertEquals(listOf("New line 40"), litLines())
    }

    @Test
    fun theLineLitCatchesUpWithASongThatPassedALineBeforeTheScreenStartedFollowingIt() {
        val lines = linesOf("Song", 10)
        val lit = mutableListOf<Int>()
        var slowFor = 0L
        following = pausedAt(0)
        show {
            lit += rememberSungLine(lines, following, byEar = false)
            // The rest of a screen, slow to compose this once: the song plays on before what's composed starts following it.
            if (slowFor > 0) {
                HeldSystemClock.moveOn(slowFor)
                slowFor = 0
            }
        }
        // The song starts playing 100 ms before its second line, and the screen takes 200 ms to compose.
        following = playingFrom(2_900 - FRAME_MS)
        slowFor = 200
        nextFrame()
        // Composed with the line the song was on as composing started.
        assertEquals(listOf(0, 0), lit)
        // Once it follows the song, the line the song is on now is lit, before any wait for a line ends: a frame is far
        // less than the 2.8 s till the third line, or the 100 ms the second was away as composing started.
        compose.mainClock.advanceTimeByFrame()
        assertEquals(listOf(0, 0, 1), lit)
    }

    @Test
    fun theFloatingWordsShowTheNextSongsLineFromTheFirstFrame() {
        lyricLines = linesOf("Old", 60)
        following = pausedAt(158_000)
        show {
            FloatingLyrics(UiState(lyricsFor = MusicMetadata("River Road", "The Walkers"), lyricLines = lyricLines, following = following, linesEarlyMs = 0, nextLineAheadMs = 0), Modifier)
        }
        assertTrue(exists("Old line 52"))
        lyricLines = linesOf("New", 42)
        following = pausedAt(120_500)
        nextFrame()
        assertTrue(exists("New line 40"))
    }

    @Test
    fun theNextSongsLineNeverShowsTheChordsOfTheSongBefore() {
        following = pausedAt(0)
        words(ChordsState(on = true, sheet = sheet))
        chordLit()
        assertEquals(listOf("G", "C", "Em", "D"), lineOf(lines[0].text).config[ChordsShown])
        // The next song, with its own chords.
        val next = LyricLine(1_000, "Rolling on the water tonight")
        lyricLines = listOf(next) + lines.drop(1)
        wordsChords = ChordsState(on = true, sheet = sheet.copy(lines = listOf(SheetLine(next.text, listOf(Chord(0, "A"), Chord(8, "E"))))))
        nextFrame()
        assertFalse(lineOf(next.text).config.contains(ChordsShown))
        // Once they're placed over it, its own show.
        assertEquals(-1, chordLit(next.text))
        assertEquals(listOf("A", "E"), lineOf(next.text).config[ChordsShown])
    }

    // Words timed by the singing heard.

    /** Timed by ear: the first and last lines heard, each lit till it's sung through, and the two between not heard. */
    private val heardLines = listOf(
        LyricLine(10_000, "Walking down the river road", endMs = 13_000),
        LyricLine(LyricLine.NOT_HEARD, "Under the yellow moon"),
        LyricLine(LyricLine.NOT_HEARD, "Every river finds the sea"),
        LyricLine(30_000, "Singing to the morning light", endMs = 33_000)
    )

    /** The lines lit, by their words. */
    private fun litLines(): List<String> = compose.onAllNodes(hasTestTag(LYRIC_LINE_TAG) and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        .fetchSemanticsNodes().map { node -> node.config[SemanticsProperties.Text].joinToString("") }

    @Test
    fun aLineHeardGoesDarkOnceSungThroughThoughTheNextLineHeardIsFarOn() {
        lyricLines = heardLines
        byEar = true
        following = pausedAt(0)
        words()
        playsFrom(12_000)
        assertEquals(listOf(heardLines[0].text), litLines())
        // Sung through, it goes dark on time: what's sung till the next line heard isn't known.
        passes(1_200)
        assertEquals(emptyList<String>(), litLines())
        // Nothing changes till then, so the song's left alone meanwhile.
        passesAskingRarely(16_000)
        assertEquals(emptyList<String>(), litLines())
        passes(1_000)
        assertEquals(listOf(heardLines[3].text), litLines())
    }

    @Test
    fun theLastLineHeardGoesDarkOnceSungThrough() {
        lyricLines = heardLines
        byEar = true
        following = pausedAt(0)
        words()
        playsFrom(32_000)
        assertEquals(listOf(heardLines[3].text), litLines())
        // What's sung after it, as an outro, isn't known.
        passes(1_200)
        assertEquals(emptyList<String>(), litLines())
    }

    @Test
    fun aSongHeardWholeGoesDarkAfterItsLastLineToo() {
        // Every line heard, the words are still timed by ear, and nothing says what's sung past the last.
        lyricLines = listOf(heardLines[0].copy(endMs = null), heardLines[3])
        byEar = true
        following = pausedAt(0)
        words()
        playsFrom(32_000)
        assertEquals(listOf(heardLines[3].text), litLines())
        passes(1_200)
        assertEquals(emptyList<String>(), litLines())
    }

    @Test
    fun aLastLineTimedByItsWordsStaysLitThroughTheOutro() {
        // Timed by a service word by word, so where it ends is known, the last line stays lit as it always did.
        lyricLines = listOf(heardLines[0].copy(endMs = null), heardLines[3])
        following = pausedAt(0)
        words()
        playsFrom(32_000)
        passes(5_000)
        assertEquals(listOf(heardLines[3].text), litLines())
    }

    @Test
    fun theFloatingWordsShowTheSongOnceALineHeardIsSungThrough() {
        following = pausedAt(0)
        show {
            FloatingLyrics(UiState(lyricsFor = MusicMetadata("River Road", "The Walkers"), lyricLines = heardLines, lyricsTimedByEar = true, following = following, linesEarlyMs = 0, nextLineAheadMs = 0), Modifier)
        }
        playsFrom(12_000)
        assertTrue(exists(heardLines[0].text))
        passes(1_200 + ROSE_MS)
        assertFalse(exists(heardLines[0].text))
        assertTrue(exists("River Road"))
    }

    @Test
    fun switchingToACachedSongAtTheSameLineScrollsTheNewSongToThatLine() {
        fun verses(prefix: String) = (0 until 60).map { LyricLine(it * 1_000L, "$prefix $it") }
        lyricsSong = MusicMetadata("Song A", "Band")
        lyricLines = verses("Song A")
        following = pausedAt(35_000)
        words()
        compose.onNodeWithText("Song A 35").assertIsDisplayed()
        // Single-frame switch to a cached song paused at the exact same position.
        lyricsSong = MusicMetadata("Song B", "Band")
        lyricLines = verses("Song B")
        settles()
        compose.onNodeWithText("Song B 35").assertIsDisplayed()
        // Asynchronous switch where follow() clears first and emits at the same line.
        lyricsSong = MusicMetadata("Song C", "Band")
        lyricLines = verses("Song C")
        following = null
        settles()
        following = pausedAt(35_000)
        settles()
        compose.onNodeWithText("Song C 35").assertIsDisplayed()
    }

    @Test
    fun returningToKnownTimingWhilePlayingScrollsBackToTheCurrentLine() {
        lyricLines = (0 until 60).map { LyricLine(it * 1_000L, "Verse $it") }
        following = pausedAt(0)
        words()
        playsFrom(35_500)
        compose.onNodeWithText("Verse 35").assertIsDisplayed()
        // Timing drops while the reader scrolls back to the top, then returns on the same verse.
        following = following?.copy(timingKnown = false)
        settles()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        settles()
        compose.onNodeWithText("Verse 0").assertIsDisplayed()
        playsFrom(35_500)
        compose.onNodeWithText("Verse 35").assertIsDisplayed()
    }

    private companion object {
        /** About a frame on a 60 Hz screen. */
        const val FRAME_MS = 16L

        /** Where the timed words' first line starts, under the list's top padding. */
        const val LIST_TOP_DP = 24f

        /** Where the line sung starts: 160 dp down, about a third of the way, so the lines coming show below it. */
        const val SUNG_LINE_TOP_DP = LIST_TOP_DP + 160f

        /** Ten frames, which a change takes at most to show here. */
        const val SETTLE_MS = 10 * FRAME_MS

        /** Longer than a floating line takes to rise in, and the one before to go. */
        const val ROSE_MS = 1_000L

        /** Longer than the peek's line takes to fade in, and the one before to fade out. */
        const val FADE_MS = 400L
    }
}
