package com.astrovm.crosstune

import android.app.Application
import android.graphics.Color.red
import android.graphics.Rect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The words floating over other apps: which lines show, what helps read them, and the buttons that come out when they're tapped. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingLyricsTest {
    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val song = MusicMetadata("Demo", "Band")
    private val lines = listOf(LyricLine(0, "First"), LyricLine(1_000, "Second"), LyricLine(2_000, "Third"))

    /** Paused [positionMs] into the song, so the line sung doesn't move under the test. */
    private fun at(positionMs: Long, app: String? = null) = Following(PlaybackClock(positionMs, 0, playing = false), app, false)

    private fun show(state: UiState) = compose.setContent { CrosstuneTheme { FloatingLyrics(state, Modifier) } }

    private fun actions(
        onPlayPause: () -> Unit = {}, onToggleListening: () -> Unit = {}, onEditorAt: (Rect?) -> Unit = {},
        onLock: () -> Unit = {}, onChange: (FloatingOptions, Boolean) -> Unit = { _, _ -> }, onSave: () -> Unit = {}
    ) = FloatingActions({}, onToggleListening, onPlayPause, onLock, {}, onChange, onSave, onEditorAt)

    @Test
    fun withNothingToFollowTheSongItselfFloats() {
        show(UiState(lyricsFor = song))
        compose.onNodeWithText("Demo").assertExists()
        compose.onNodeWithText("Band").assertExists()
    }

    @Test
    fun withoutTheNextLineSetTheSongsArtistIsLeftOutToo() {
        show(UiState(lyricsFor = song, floating = FloatingOptions(nextLine = false)))
        compose.onNodeWithText("Demo").assertExists()
        compose.onAllNodesWithText("Band").assertCountEquals(0)
    }

    @Test
    fun withNoSongAndNoLinesNothingIsWritten() {
        show(UiState())
        compose.onNodeWithTag(FLOATING_LYRICS_TAG).assertExists()
    }

    @Test
    fun theLineBeingSungShowsWithTheOnesEitherSideAsSet() {
        show(UiState(lyricsFor = song, lyricLines = lines, following = at(1_500), floating = FloatingOptions(previousLine = true)))
        compose.onNodeWithText("Second").assertExists()
        compose.onNodeWithText("First").assertExists()
        compose.onNodeWithText("Third").assertExists()
    }

    @Test
    fun theLinesEitherSideAreLeftOutWhenTheyreSwitchedOff() {
        show(UiState(lyricsFor = song, lyricLines = lines, following = at(1_500), floating = FloatingOptions(previousLine = false, nextLine = false)))
        compose.onNodeWithText("Second").assertExists()
        compose.onAllNodesWithText("First").assertCountEquals(0)
        compose.onAllNodesWithText("Third").assertCountEquals(0)
    }

    @Test
    fun aBlankLineIsANoteAndTheFirstLineHasNothingBeforeIt() {
        show(UiState(lyricsFor = song, lyricLines = listOf(LyricLine(0, ""), LyricLine(1_000, "Second")), following = at(500), floating = FloatingOptions(previousLine = true)))
        compose.onNodeWithText("♪").assertExists()
        compose.onNodeWithText("Second").assertExists()
    }

    @Test
    fun beforeTheFirstLineTheSongItselfFloatsStill() {
        show(UiState(lyricsFor = song, lyricLines = listOf(LyricLine(5_000, "Late")), following = at(1_000)))
        compose.onNodeWithText("Demo").assertExists()
    }

    @Test
    fun aBandDarkEnoughNeedsNoOutlineOnTheWords() {
        var background by mutableStateOf(0.399f)
        compose.setContent {
            CrosstuneTheme { FloatingLyrics(UiState(lyricsFor = song, lyricLines = lines, following = at(1_500), floating = FloatingOptions(background = background)), Modifier) }
        }
        assertTrue(styleOf("Second").shadow != null)
        background = 0.4f
        assertNull(styleOf("Second").shadow)
    }

    @Test
    fun visualsBehindFloatingWordsKeepTheirBrightestDownToo() {
        var visuals by mutableStateOf(false)
        var drawn: VisualsPlay? = null
        compose.setContent {
            CompositionLocalProvider(LocalVisuals provides { play, _ -> drawn = play }) {
                CrosstuneTheme { FloatingLyrics(UiState(lyricsFor = song, lyricLines = lines, following = at(1_500), floating = FloatingOptions(visuals = visuals)), Modifier) }
            }
        }
        compose.waitForIdle()
        assertNull(drawn)
        visuals = true
        compose.waitForIdle()
        assertEquals(VISUALS_CEILING, checkNotNull(drawn).ceiling, 0f)
    }

    @Test
    fun theBandShadesEitherTheAppBehindItOrTheVisualsExactlyOnce() {
        var options by mutableStateOf(FloatingOptions(background = 0f))
        compose.setContent {
            Box(Modifier.width(280.dp).background(Color(0xFF646464))) {
                CompositionLocalProvider(LocalVisuals provides { _, modifier -> Box(modifier.background(Color(0xFFC8C8C8))) }) {
                    CrosstuneTheme { FloatingLyrics(UiState(lyricsFor = song, floating = options), Modifier.fillMaxWidth()) }
                }
            }
        }

        fun shade(visuals: Boolean, background: Float, expected: Int) {
            compose.runOnIdle { options = options.copy(visuals = visuals, background = background) }
            val picture = compose.onNodeWithTag(FLOATING_LYRICS_TAG).captureToImage().asAndroidBitmap()
            // Away from the rounded corners and from the words in the middle.
            val underTheWords = red(picture.getPixel(picture.width / 8, picture.height / 2))
            assertEquals(expected.toFloat(), underTheWords.toFloat(), 1f)
        }

        shade(visuals = false, 0f, 100)
        shade(visuals = false, 0.5f, 50)
        shade(visuals = true, 0.5f, 100)
        shade(visuals = true, FloatingOptions.MAX_BACKGROUND, 20)
        shade(visuals = false, FloatingOptions.MAX_BACKGROUND, 10)
    }

    private val night = LineReading(listOf(Ruby("夜", "よる")), "よる", "yoru")

    @Test
    fun aLineJapaneseIsHelpedByItsReadingItsLatinLettersAndItsTranslation() {
        val learning = Learning(readings = true, romanized = true, translation = true, script = Script.JAPANESE, lines = listOf(night), translations = listOf("Night"))
        show(UiState(lyricsFor = song, lyricLines = listOf(LyricLine(0, "夜")), following = at(500), learning = learning))
        compose.onNodeWithText("夜").assertExists()
        compose.onNodeWithText("yoru").assertExists()
        compose.onNodeWithText("Night").assertExists()
    }

    @Test
    fun aReadingWithNothingOverTheKanjiIsWrittenUnderTheLine() {
        val plain = LineReading(listOf(Ruby("夜")), "よる", "yoru")
        val learning = Learning(readings = true, script = Script.JAPANESE, lines = listOf(plain))
        show(UiState(lyricsFor = song, lyricLines = listOf(LyricLine(0, "夜")), following = at(500), learning = learning))
        compose.onNodeWithText("よる").assertExists()
        // Not asked for, no Latin letters.
        compose.onAllNodesWithText("yoru").assertCountEquals(0)
    }

    @Test
    fun whatReadsTheSameAsTheLineIsntRepeatedAndALineWithNoHelpHasNone() {
        val same = LineReading(listOf(Ruby("Hi")), "Hi", "Hi")
        val learning = Learning(readings = true, romanized = true, script = Script.JAPANESE, lines = listOf(same, LineReading(listOf(Ruby("Yo")), "Yo", " ")))
        show(UiState(lyricsFor = song, lyricLines = listOf(LyricLine(0, "Hi"), LyricLine(1_000, "Yo")), following = at(500), learning = learning))
        compose.onAllNodesWithText("Hi").assertCountEquals(1)
    }

    @Test
    fun wordsShownInLatinLettersAreTheOnesShownInsteadOfTheLine() {
        val learning = Learning(script = Script.JAPANESE, wordsAs = WordsAs.LATIN, lines = listOf(night))
        show(UiState(lyricsFor = song, lyricLines = listOf(LyricLine(0, "夜")), following = at(500), learning = learning))
        compose.onNodeWithText("yoru").assertExists()
        compose.onAllNodesWithText("夜").assertCountEquals(0)
    }

    /** How [text] is drawn: its size and color. */
    private fun styleOf(text: String): TextStyle {
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(checkNotNull(compose.onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action) { "Expected compose.onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].ac... to be non-null" }(results))
        return results.single().layoutInput.style
    }

    @Test
    fun aTranslationAndAReadingEachHaveTheirOwnSize() {
        val learning = Learning(readings = true, translation = true, script = Script.JAPANESE, lines = listOf(LineReading(listOf(Ruby("夜")), "よる", "yoru")),
            translations = listOf("Night"), readingScale = READING_SCALE * 2, translationScale = 1.5f)
        show(UiState(lyricsFor = song, lyricLines = listOf(LyricLine(0, "夜")), following = at(500), learning = learning, floating = FloatingOptions(scale = 1.2f)))
        // The reading's size is how many times the usual one it's set to, the translation's as set; both on the dim lines' 14 sp.
        assertEquals(14f * 1.2f * 2f, styleOf("よる").fontSize.value, 0.01f)
        assertEquals(14f * 1.2f * 1.5f, styleOf("Night").fontSize.value, 0.01f)
    }

    @Test
    fun theLineAfterTheOneSungIsSizedByTheWordsScaleAndTheFloatingScale() {
        val learning = Learning(wordsScale = 1.5f)
        show(UiState(lyricsFor = song, lyricLines = lines, following = at(500), learning = learning, floating = FloatingOptions(scale = 1.2f)))
        assertEquals(14f * 1.2f * 1.5f, styleOf("Second").fontSize.value, 0.01f)
        assertTrue(styleOf("First").lineHeight.value > styleOf("Second").lineHeight.value)
        val currentWeight = checkNotNull(styleOf("First").fontWeight).weight
        val nextWeight = checkNotNull(styleOf("Second").fontWeight).weight
        assertTrue(currentWeight > nextWeight)
    }

    @Test
    fun theLineBeforeTheOneSungIsSizedByTheWordsScaleAndTheFloatingScaleToo() {
        val learning = Learning(wordsScale = 1.5f)
        show(UiState(lyricsFor = song, lyricLines = lines, following = at(1_500), learning = learning, floating = FloatingOptions(scale = 1.2f, previousLine = true)))
        assertEquals(14f * 1.2f * 1.5f, styleOf("First").fontSize.value, 0.01f)
    }

    /** How bright [text] is drawn: 1 for the line sung, 0.9 for the one coming, 0.7 for the dim ones. */
    private fun brightness(text: String) = styleOf(text).color.alpha

    private val apart = listOf(LyricLine(0, "First"), LyricLine(5_000, "Second"))

    @Test
    fun theLatinLettersOfALineAreSizedByTheWordsScaleToo() {
        val learning = Learning(romanized = true, script = Script.JAPANESE, lines = listOf(night), wordsScale = 1.5f)
        show(UiState(lyricsFor = song, lyricLines = listOf(LyricLine(0, "夜")), following = at(500), learning = learning, floating = FloatingOptions(scale = 1.2f)))
        assertEquals(14f * 1.2f * 1.5f, styleOf("yoru").fontSize.value, 0.01f)
    }

    @Test
    fun setToTheLineAfterBrightensAMomentBeforeItIsSung() {
        show(UiState(lyricsFor = song, lyricLines = lines, following = at(900), linesEarlyMs = 0, nextLineAheadMs = 1_000))
        assertEquals(1f, brightness("First"), 0.01f)
        assertEquals(0.9f, brightness("Second"), 0.01f)
    }

    @Test
    fun theLineAfterStaysDimWhenNotSetToBrighten() {
        show(UiState(lyricsFor = song, lyricLines = lines, following = at(900), linesEarlyMs = 0, nextLineAheadMs = 0))
        assertEquals(0.7f, brightness("Second"), 0.01f)
    }

    @Test
    fun theLineAfterStaysDimTillItIsNear() {
        show(UiState(lyricsFor = song, lyricLines = apart, following = at(3_000), linesEarlyMs = 0, nextLineAheadMs = 1_000))
        assertEquals(0.7f, brightness("Second"), 0.01f)
    }

    @Test
    fun setFurtherAheadTheLineAfterBrightensSooner() {
        show(UiState(lyricsFor = song, lyricLines = apart, following = at(3_000), linesEarlyMs = 0, nextLineAheadMs = 3_000))
        assertEquals(0.9f, brightness("Second"), 0.01f)
    }

    @Test
    fun theLineAfterStaysDimWhileNoLineIsSungYet() {
        // The artist floats before the first line, and it isn't a line coming.
        show(UiState(lyricsFor = song, lyricLines = listOf(LyricLine(1_500, "Late"), LyricLine(5_000, "Later")), following = at(1_000), linesEarlyMs = 0, nextLineAheadMs = 1_000))
        assertEquals(0.7f, brightness("Band"), 0.01f)
    }

    private var controls by mutableStateOf(true)

    private fun over(state: UiState, actions: FloatingActions) = compose.setContent {
        CrosstuneTheme { FloatingOverApps(state, actions, controls, { controls = it }) }
    }

    private fun string(id: Int) = app.getString(id)

    @Test
    fun tappingTheWordsBringsOutTheButtonsAndTappingThemAgainPutsThemAway() {
        controls = false
        over(UiState(lyricsFor = song), actions())
        compose.onAllNodesWithContentDescription(string(R.string.floating_close)).assertCountEquals(0)
        compose.onNodeWithTag(FLOATING_LYRICS_TAG).performClick()
        assertTrue(controls)
        compose.onNodeWithContentDescription(string(R.string.floating_close)).assertExists()
        compose.onNodeWithTag(FLOATING_LYRICS_TAG).performClick()
        assertTrue(!controls)
    }

    @Test
    fun withNoAppFollowedTheMicrophoneListensAlongAndSaysSoWhileItDoes() {
        var toggled = 0
        over(UiState(lyricsFor = song), actions(onToggleListening = { toggled++ }))
        compose.onNodeWithText(string(R.string.lyrics_listen_along)).assertExists()
        compose.onNodeWithContentDescription(string(R.string.lyrics_listen_along)).performClick()
        assertEquals(1, toggled)
    }

    @Test
    fun whileListeningAlongTheButtonStopsIt() {
        over(UiState(lyricsFor = song, listeningAlong = true, microphone = MicAccess.ALLOWED), actions())
        compose.onNodeWithText(string(R.string.listening_text)).assertExists()
        compose.onNodeWithContentDescription(string(R.string.lyrics_stop_listening)).assertExists()
    }

    @Test
    @Config(qualifiers = "xxhdpi")
    fun withoutTheMicrophoneTheListenAlongButtonIsCrossedOut() {
        var microphone by mutableStateOf(MicAccess.DENIED)
        compose.setContent { CrosstuneTheme { FloatingOverApps(UiState(lyricsFor = song, microphone = microphone), actions(), true, {}) } }
        val density = app.resources.displayMetrics.density
        // Whether the 24 dp icon in the middle of the button is drawn where the line across it goes, between its bars.
        fun crossedOut(): Boolean {
            val button = compose.onNodeWithContentDescription(string(R.string.lyrics_listen_along))
            val picture = button.captureToImage().asAndroidBitmap()
            val corner = picture.width / 2f - 12 * density
            // In the icon's own 960 units: on the line from 140,140 to 820,820, and a place well clear of the bars and the line.
            fun at(units: Float) = (corner + units / 960f * 24 * density).toInt()
            return picture.getPixel(at(230f), at(230f)) != picture.getPixel(at(60f), at(480f))
        }
        assertTrue(crossedOut())
        microphone = MicAccess.ALLOWED
        compose.waitForIdle()
        assertTrue(!crossedOut())
    }

    @Test
    fun anAppFollowedIsPlayedAndPausedFromTheButtons() {
        var toggled = 0
        val playing = Following(PlaybackClock(0, 0, playing = true), "Spotify", false)
        over(UiState(lyricsFor = song, following = playing), actions(onPlayPause = { toggled++ }))
        compose.onNodeWithContentDescription(string(R.string.lyrics_pause)).performClick()
        assertEquals(1, toggled)
        compose.onAllNodesWithText(string(R.string.lyrics_listen_along)).assertCountEquals(0)
    }

    @Test
    fun aPausedAppIsPlayedFromTheButtons() {
        over(UiState(lyricsFor = song, following = at(0, app = "Spotify")), actions())
        compose.onNodeWithContentDescription(string(R.string.lyrics_play)).assertExists()
    }

    @Test
    fun aSongFollowedWithoutAnAppStillOffersListeningAlongButNoCaption() {
        over(UiState(lyricsFor = song, following = at(0)), actions())
        compose.onAllNodesWithText(string(R.string.lyrics_listen_along)).assertCountEquals(0)
        compose.onNodeWithContentDescription(string(R.string.lyrics_listen_along)).assertExists()
    }

    @Test
    fun theSettingsSayWhereTheirSlidersAreAndStopSayingSoWhenDone() {
        val editors = mutableListOf<Rect?>()
        var locked = 0
        over(UiState(lyricsFor = song), actions(onEditorAt = { editors += it }, onLock = { locked++ }))
        assertTrue(editors.isEmpty())
        compose.onNodeWithContentDescription(string(R.string.floating_customize)).performClick()
        compose.waitForIdle()
        assertTrue(editors.last() != null)
        compose.onNodeWithText(string(R.string.floating_lock)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, locked)
        assertTrue(!controls)
        // Gone with the settings, so touches there move the words again.
        assertNull(editors.last())
    }

    @Test
    fun aSlidSizeFollowsTheFingerAndIsKeptOnceLetGo() {
        val done = mutableListOf<String>()
        over(UiState(lyricsFor = song), actions(onChange = { chosen, save -> done += "size ${chosen.scale}, kept $save" }, onSave = { done += "kept" }))
        compose.onNodeWithContentDescription(string(R.string.floating_customize)).performClick()
        compose.onNodeWithContentDescription(string(R.string.floating_overlay_size)).performSemanticsAction(SemanticsActions.SetProgress) { check(it(1.4f)) }
        compose.waitForIdle()
        // As it's slid, they're sized on the screen only; let go, how they are is kept.
        assertEquals(listOf("size 1.4, kept false", "kept"), done)
    }

    @Test
    fun whenTheControlsGoAwayTheSettingsDoToo() {
        val editors = mutableListOf<Rect?>()
        over(UiState(lyricsFor = song), actions(onEditorAt = { editors += it }))
        compose.onNodeWithContentDescription(string(R.string.floating_customize)).performClick()
        compose.waitForIdle()
        controls = false
        compose.waitForIdle()
        assertNull(editors.last())
        controls = true
        compose.waitForIdle()
        compose.onNodeWithContentDescription(string(R.string.floating_customize)).assertExists()
    }

    @Test
    fun floatingVisualsCanBeSwitchedOnAndOffFromTheirSettings() {
        var options by mutableStateOf(FloatingOptions())
        val saved = mutableListOf<Boolean>()
        val actions = actions(onChange = { chosen, save ->
            options = chosen
            if (save) saved += chosen.visuals
        })
        compose.setContent { CrosstuneTheme { FloatingOverApps(UiState(lyricsFor = song, floating = options), actions, controls, { controls = it }) } }
        compose.onNodeWithContentDescription(string(R.string.floating_customize)).performClick()
        val toggle = compose.onNodeWithText(string(R.string.floating_visuals))
        toggle.performScrollTo().performClick()
        assertTrue(options.visuals)
        toggle.performClick()
        assertTrue(!options.visuals)
        assertEquals(listOf(true, false), saved)
    }
}
