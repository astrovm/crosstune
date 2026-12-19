package com.astrovm.crosstune

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.seconds
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The card in front of someone practising, drawn on its own with the state it's in. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class PracticeScreenTest {

    // Bounded well under the 60 s Compose waits by default: a screen that throws as it's drawn leaves it waiting to the
    // end, and these take a few seconds each.
    @get:Rule
    val composeRule = createComposeRule(ComposeUiTestConfig(testTimeout = 20.seconds))

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var rootView: android.view.View

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private val line = SavedLine("夜空を見上げて", reading = "よぞらをみあげて", romanized = "yozora o miagete", translation = "Looking up at the night sky", title = "Night Song", artist = "The Band", startMs = 1_000, endMs = 4_000)

    private fun show(state: UiState, actions: ScreenActions = ScreenActions(), dark: Boolean = false, haptics: HapticFeedback? = null) {
        composeRule.setContent {
            rootView = androidx.compose.ui.platform.LocalView.current
            CrosstuneTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalHapticFeedback provides (haptics ?: LocalHapticFeedback.current)) { PracticeScreen(state, actions) }
            }
        }
        composeRule.waitForIdle()
    }

    private val density get() = context.resources.displayMetrics.density

    private fun px(dp: Dp) = (dp.value * density).toInt()

    private fun screen(): Bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()

    private fun practice(turned: Boolean = false, sound: LineSound = LineSound.NONE) =
        Practice(queue = listOf(line), total = 3, done = 1, turned = turned, sound = sound)

    private fun turnedByItsButton(dark: Boolean) {
        val turned = mutableListOf<Unit>()
        show(UiState(practice = practice(), cardTypes = DEFAULT_CARD_TYPES), ScreenActions(onTurnPractice = { turned += Unit }), dark)
        composeRule.onNodeWithText("Night Song").assertExists()
        composeRule.onNodeWithText(string(R.string.practice_show)).performClick()
        assertEquals(1, turned.size)
    }

    @Test
    fun aCardIsTurnedByItsButton() = turnedByItsButton(dark = false)

    @Test
    fun aCardIsTurnedByItsButtonInTheDarkToo() = turnedByItsButton(dark = true)

    private fun gradedByEachButton(dark: Boolean) {
        val graded = mutableListOf<Grade>()
        val felt = mutableListOf<HapticFeedbackType>()
        val haptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                felt += hapticFeedbackType
            }
        }
        show(UiState(practice = practice(turned = true), cardTypes = DEFAULT_CARD_TYPES), ScreenActions(onGradePractice = { graded += it }), dark, haptics)
        val image = screen()
        val locale = context.resources.configuration.locales[0]
        // AnkiDroid's fill for each grade, in light and in dark.
        val fills = if (dark) listOf(0xFF462828, 0xFF4E3122, 0xFF2C3B2C, 0xFF223946) else listOf(0xFFFFCDD2, 0xFFFFE0B2, 0xFFC8E6C9, 0xFFB3E5FC)
        listOf(R.string.practice_again to Grade.AGAIN, R.string.practice_hard to Grade.HARD, R.string.practice_good to Grade.GOOD, R.string.practice_easy to Grade.EASY).forEachIndexed { index, (label, grade) ->
            val button = composeRule.onNodeWithText(string(label))
            val bounds = button.getBoundsInRoot()
            val fill = image.getPixel(px(bounds.left + 8.dp), px((bounds.top + bounds.bottom) / 2))
            assertEquals(string(label), fills[index].toInt(), fill)
            // Each says when the line's back after it.
            button.assert(hasText(waitText(SavedLinesStore.waitFor(line, grade), locale)))
            button.performClick()
            assertEquals(grade, graded.last())
            // Missed is felt apart from the rest.
            assertEquals(if (grade == Grade.AGAIN) HapticFeedbackType.Reject else HapticFeedbackType.Confirm, felt.last())
        }
        assertEquals(4, graded.size)
        assertEquals(4, felt.size)
    }

    @Test
    fun aTurnedCardOffersEachGrade() = gradedByEachButton(dark = false)

    @Test
    fun aTurnedCardOffersEachGradeInTheDarkToo() = gradedByEachButton(dark = true)

    @Test
    fun aLineWithItsSoundPlaysAgainOnceItHasPlayed() {
        val hear = HEAR_IT.copy(on = true)
        val heard = line.copy(cardType = HEAR_TYPE, app = "com.example.music")
        fun state(sound: LineSound) = UiState(practice = Practice(queue = listOf(heard), total = 2, done = 0, sound = sound), cardTypes = listOf(READ_IT, hear))

        val replays = mutableListOf<Unit>()
        show(state(LineSound.PLAYED), ScreenActions(onReplayLine = { replays += Unit }))
        composeRule.onNodeWithContentDescription(string(R.string.practice_play)).assertIsEnabled().performClick()
        assertEquals(1, replays.size)
    }

    @Test
    fun whileTheLineIsPlayingItsButtonStopsIt() {
        val heard = line.copy(cardType = HEAR_TYPE)
        val taps = mutableListOf<Unit>()
        show(UiState(practice = Practice(queue = listOf(heard), total = 2, sound = LineSound.PLAYING), cardTypes = listOf(READ_IT, HEAR_IT.copy(on = true))), ScreenActions(onReplayLine = { taps += Unit }))
        composeRule.onNodeWithContentDescription(string(R.string.practice_play)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.practice_stop)).assertIsEnabled().performClick()
        assertEquals(1, taps.size)
    }

    private val heard get() = line.copy(cardType = HEAR_TYPE)

    private val hearing = listOf(READ_IT, HEAR_IT.copy(on = true))

    private fun withPlayer(practice: Practice = Practice(queue = listOf(heard), total = 2, sound = LineSound.PLAYED, video = "abc"), view: android.view.View? = android.view.View(context)) {
        show(UiState(practice = practice, cardTypes = hearing), ScreenActions(linePlayerView = { view }))
    }

    @Test
    fun aLineInThePlayerShowsItAtTheCardsFootInLineWithTheWordsAndAtLeast200PxTall() {
        val view = android.view.View(context)
        withPlayer(view = view)
        val player = composeRule.onNodeWithTag(LINE_PLAYER_TAG)
        player.assertExists()
        val bounds = player.getBoundsInRoot()
        val density = context.resources.displayMetrics.density
        // The viewport meets the 200 px minimum and keeps 16:9 where that width fits.
        val height = bounds.bottom.value - bounds.top.value
        assertTrue(height * density >= 200f - 0.5f)
        assertEquals(height * 16 / 9, bounds.right.value - bounds.left.value, 0.5f)
        // Bottom left, under the words and in line with them, and not over the grades or the words.
        val card = composeRule.onNodeWithTag(PRACTICE_CARD_TAG).getBoundsInRoot()
        assertEquals(card.left.value + 24f, bounds.left.value, 0.5f)
        assertTrue(bounds.bottom.value <= card.bottom.value)
        val song = composeRule.onNodeWithText("Night Song", useUnmergedTree = true).getBoundsInRoot()
        assertTrue("player $bounds, song $song, card $card", bounds.top.value >= song.bottom.value)
        assertTrue(view.parent != null)
        // Its play button stays the card's one control of the sound.
        composeRule.onNodeWithContentDescription(string(R.string.practice_play)).assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun aNarrowPlayerKeepsYouTubesMinimumViewportInsideTheCard() {
        withPlayer()
        val player = composeRule.onNodeWithTag(LINE_PLAYER_TAG).getBoundsInRoot()
        val card = composeRule.onNodeWithTag(PRACTICE_CARD_TAG).getBoundsInRoot()
        val density = context.resources.displayMetrics.density
        assertTrue("player $player is too narrow", (player.right.value - player.left.value) * density >= 199.5f)
        assertTrue("player $player is too short", (player.bottom.value - player.top.value) * density >= 199.5f)
        assertTrue("player $player leaves card $card", player.left >= card.left && player.right <= card.right)
    }

    private fun gradesFollowRtl(wrapped: Boolean) {
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) {
                CrosstuneTheme { PracticeScreen(UiState(practice = practice(turned = true), cardTypes = DEFAULT_CARD_TYPES), ScreenActions()) }
            }
        }
        composeRule.waitForIdle()
        val grades = listOf(R.string.practice_again, R.string.practice_hard, R.string.practice_good, R.string.practice_easy).map {
            composeRule.onNodeWithText(string(it)).fetchSemanticsNode().positionInRoot
        }
        assertEquals("unexpected rows: $grades", if (wrapped) 2 else 1, grades.map { it.y }.distinct().size)
        assertTrue("first grade is not on the right: $grades", grades[0].x > grades[1].x)
        assertTrue("last grade is not on the left: $grades", grades[2].x > grades[3].x)
    }

    @Test
    fun oneRowOfGradesFollowsRtl() = gradesFollowRtl(wrapped = false)

    @Test
    @Config(qualifiers = "de-w320dp-h640dp-xhdpi", fontScale = 2f)
    fun wrappedGradesFollowRtl() = gradesFollowRtl(wrapped = true)

    @Test
    fun theWaitingPlayControlHasAnAccessibleProgressState() {
        withPlayer(Practice(queue = listOf(heard), total = 2, sound = LineSound.LOADING, video = "abc"))
        val play = composeRule.onNodeWithContentDescription(string(R.string.practice_play))
        play.assertIsNotEnabled()
        assertEquals(ProgressBarRangeInfo.Indeterminate, play.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo])
        val manager = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        org.robolectric.Shadows.shadowOf(manager).setEnabled(true)
        org.robolectric.Shadows.shadowOf(manager).setTouchExplorationEnabled(true)
        composeRule.waitForIdle()
        val spoken = requireNotNull(requireNotNull(rootView.accessibilityNodeProvider).createAccessibilityNodeInfo(play.fetchSemanticsNode().id))
        assertTrue("the waiting control has no spoken state", !androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(spoken).stateDescription.isNullOrBlank())
    }

    @Test
    fun aTurnedCardKeepsThePlayerToo() {
        withPlayer(Practice(queue = listOf(heard), total = 2, turned = true, sound = LineSound.PLAYING, video = "abc"))
        composeRule.onNodeWithTag(LINE_PLAYER_TAG).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.practice_stop)).assertIsEnabled()
    }

    @Test
    fun aCardWithNoVideoHasNoPlayer() {
        withPlayer(Practice(queue = listOf(heard), total = 2, sound = LineSound.PLAYED, video = null))
        composeRule.onNodeWithTag(LINE_PLAYER_TAG).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.practice_play)).assertExists()
    }

    @Test
    fun aCardWithNoSoundHasNoPlayerAndNoPlayButton() {
        withPlayer(Practice(queue = listOf(heard), total = 2, sound = LineSound.NONE, video = "abc"))
        composeRule.onNodeWithTag(LINE_PLAYER_TAG).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.practice_play)).assertDoesNotExist()
    }

    @Test
    fun aPlayerThatIsStillOnAnOldCardIsMovedToTheNewOne() {
        val view = android.view.View(context)
        val old = android.widget.FrameLayout(context).also { it.addView(view) }
        withPlayer(view = view)
        assertTrue(view.parent !== old)
        assertEquals(0, old.childCount)
    }

    /** While the line's sound is found, its play button waits in a turning ring, and no app is named: none may be the one that plays it. */
    private fun waitsWithoutNamingAnApp(practice: Practice, player: Boolean) {
        installMusicApp()
        if (player) withPlayer(practice) else show(UiState(practice = practice, cardTypes = hearing))
        composeRule.onNodeWithText("Example Music", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("com.example.music", substring = true).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.practice_play)).assertIsNotEnabled()
        composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).assertExists()
    }

    @Test
    fun whileTheLineIsFoundNoMusicAppIsNamed() =
        waitsWithoutNamingAnApp(Practice(queue = listOf(line.copy(cardType = HEAR_TYPE, app = "com.example.music")), total = 2, sound = LineSound.LOADING), player = false)

    @Test
    fun whileTheSmallPlayerGetsThereNoMusicAppIsNamed() =
        waitsWithoutNamingAnApp(Practice(queue = listOf(line.copy(cardType = HEAR_TYPE, app = "com.example.music")), total = 2, sound = LineSound.LOADING, video = "abc"), player = true)

    /** A music app on the phone, so a card can name it. */
    private fun installMusicApp() {
        val info = android.content.pm.ApplicationInfo().apply { packageName = "com.example.music"; nonLocalizedLabel = "Example Music" }
        org.robolectric.Shadows.shadowOf(context.packageManager).installPackage(android.content.pm.PackageInfo().apply { packageName = "com.example.music"; applicationInfo = info })
    }

    @Test
    fun theRemoteAndTalkBackNeverLandInThePlayer() {
        val view = android.view.View(context)
        withPlayer(view = view)
        val box = view.parent as android.view.ViewGroup
        assertEquals(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS, box.descendantFocusability)
        assertEquals(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, box.importantForAccessibility)
    }

    @Test
    fun whenDoneItOffersTheMusicThatPlayedBeforeUnlessPracticeLeftOffThere() {
        val before = Before(MusicMetadata("Old Song", "Old Band", artworkUrl = "https://img.example/old.jpg"), 5_000, "com.example.music")
        val backs = mutableListOf<Unit>()
        val asked = mutableListOf<String>()
        show(UiState(practice = Practice(total = 3, done = 3, before = before)), ScreenActions(onBackToBefore = { backs += Unit }, loadArtwork = { asked += it; null }))
        assertEquals(listOf("https://img.example/old.jpg"), asked)
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.practice_done, 3, 3)).assertExists()
        composeRule.onNodeWithText(string(R.string.practice_back_to, "Old Song")).performClick()
        assertEquals(1, backs.size)
    }

    @Test
    fun whenDoneInTheSongItPlayedBeforeThereIsNothingToGoBackTo() {
        val lastSong = line.copy(title = "Old Song", artist = "Old Band")
        val before = Before(MusicMetadata("Old Song", "Old Band"), 5_000, null)
        show(UiState(practice = Practice(total = 3, done = 3, before = before, lastSong = lastSong)))
        composeRule.onNodeWithText(string(R.string.practice_back_to, "Old Song")).assertDoesNotExist()
    }

    @Test
    fun aDifferentSongThanTheOneBeforeStillOffersGoingBack() {
        val lastSong = line.copy(title = "Old Song", artist = "Another Band")
        val before = Before(MusicMetadata("Old Song", "Old Band"), 5_000, null)
        show(UiState(practice = Practice(total = 3, done = 3, before = before, lastSong = lastSong)))
        composeRule.onNodeWithText(string(R.string.practice_back_to, "Old Song")).assertExists()
    }

    @Test
    fun caughtUpShowsItAndOffersTheCardOptionsOnALineKept() {
        show(UiState(practice = Practice(), savedLines = listOf(line), cardTypes = DEFAULT_CARD_TYPES))
        composeRule.onNodeWithText(string(R.string.practice_caught_up)).assertExists()
        // At the bar's end, where it is over a card: the button's 40dp in its 48dp touch target, in the bar's 4dp.
        val options = composeRule.onNodeWithContentDescription(string(R.string.practice_card_options)).getBoundsInRoot()
        assertEquals((composeRule.onRoot().getBoundsInRoot().right - 8.dp).value, options.right.value, 1f)
    }

    @Test
    fun theProgressHasABarForEachCardWithTheOnesDoneLitAndThisOneBrighterThanTheRest() {
        var primary = Color.Unspecified
        composeRule.setContent {
            CrosstuneTheme {
                primary = MaterialTheme.colorScheme.primary
                PracticeScreen(UiState(practice = Practice(queue = listOf(line, line.copy(text = "次の行")), total = 4, done = 2), cardTypes = DEFAULT_CARD_TYPES), ScreenActions())
            }
        }
        composeRule.waitForIdle()
        val bounds = composeRule.onNodeWithContentDescription(string(R.string.practice_progress, 2, 4)).getBoundsInRoot()
        val image = screen()
        val y = px((bounds.top + bounds.bottom) / 2)
        val ground = image.getPixel(px((bounds.left + bounds.right) / 2), px(bounds.top) - px(4.dp))
        fun away(pixel: Int) = listOf(16, 8, 0).maxOf { shift -> kotlin.math.abs((pixel shr shift and 0xFF) - (ground shr shift and 0xFF)) }
        // The bars, read along the row: where it's off the ground, and the middle of each.
        val bars = mutableListOf<IntRange>()
        var start = -1
        for (x in px(bounds.left)..px(bounds.right)) {
            val on = away(image.getPixel(x, y)) > 8
            if (on && start < 0) start = x
            if (!on && start >= 0) { bars += start until x; start = -1 }
        }
        if (start >= 0) bars += start..px(bounds.right)
        assertEquals("bars $bars", 4, bars.size)
        val middles = bars.map { image.getPixel((it.first + it.last) / 2, y) }
        assertEquals(primary.toArgb(), middles[0])
        assertEquals(primary.toArgb(), middles[1])
        assertTrue("this card's bar isn't brighter than the rest: $middles", away(middles[2]) > away(middles[3]))
        assertTrue(middles[2] != primary.toArgb())
    }

    @Test
    fun theProgressShowsOnlyWhileThereIsACard() {
        var state by mutableStateOf(UiState(practice = practice(), cardTypes = DEFAULT_CARD_TYPES, savedLines = listOf(line)))
        composeRule.setContent { CrosstuneTheme { PracticeScreen(state, ScreenActions()) } }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(string(R.string.practice_progress, 1, 3)).assertExists()
        // Done, and caught up, there's no card to count.
        state = state.copy(practice = Practice(total = 3, done = 3))
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(string(R.string.practice_progress, 3, 3)).assertDoesNotExist()
        state = state.copy(practice = Practice())
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(string(R.string.practice_progress, 0, 0)).assertDoesNotExist()
    }

    @Test
    fun aNewCardAndACardMissedSlideInButATurnDoesNot() {
        var state by mutableStateOf(UiState(practice = practice(), cardTypes = DEFAULT_CARD_TYPES))
        composeRule.setContent { CrosstuneTheme { PracticeScreen(state, ScreenActions()) } }
        composeRule.waitForIdle()
        // Halfway through a slide, the card going and the one coming are both there.
        fun slides(next: Practice): Boolean {
            composeRule.mainClock.autoAdvance = false
            state = state.copy(practice = next)
            // A frame at a time, through the start of the slide.
            val cards = (1..6).maxOf {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.onAllNodesWithTag(PRACTICE_CARD_TAG).fetchSemanticsNodes().size
            }
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            return cards == 2
        }
        val now = practice()
        assertFalse(slides(now.copy(turned = true)))
        assertTrue(slides(now.copy(queue = listOf(line.copy(text = "次の行")), done = 2)))
        // The same card missed comes back as a new one.
        assertTrue(slides(checkNotNull(state.practice).copy(missed = 1)))
    }

    @Test
    fun theScreenAndTheSongTakeTheCardsCoverNotTheLastSongs() {
        val asked = mutableListOf<String>()
        val red = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }.asImageBitmap()
        val card = line.copy(artworkUrl = "https://img.example/card.jpg")
        val last = line.copy(title = "Old Song", artworkUrl = "https://img.example/old.jpg")
        show(UiState(practice = Practice(queue = listOf(card), total = 2, lastSong = last), cardTypes = DEFAULT_CARD_TYPES), ScreenActions(loadArtwork = { url -> asked += url; red.takeIf { url == card.artworkUrl } }))
        fun reddish(pixel: Int) = (pixel shr 16 and 0xFF) > (pixel shr 8 and 0xFF) + 60
        // The top of the screen in the cover's color.
        composeRule.waitUntilRunningMain(5_000) { reddish(screen().getPixel(screen().width / 2, 1)) }
        assertFalse(last.artworkUrl in asked)
        // And the cover itself beside the song's name.
        val title = composeRule.onNodeWithText("Night Song", useUnmergedTree = true).getBoundsInRoot()
        val cover = screen().getPixel(px(title.left - 8.dp - 12.dp), px((title.top + title.bottom) / 2))
        assertTrue("no cover beside the song: ${Integer.toHexString(cover)}", reddish(cover))
    }

    @Test
    fun aLinesFrontIsBiggerThanItsBackAndAWordKeptIsBiggestOfAll() {
        val both = READ_IT.copy(options = CardOptions(front = CardSide(), back = CardSide()))
        var state by mutableStateOf(UiState(practice = practice(turned = true), cardTypes = listOf(both)))
        var type = androidx.compose.material3.Typography()
        composeRule.setContent { CrosstuneTheme { type = MaterialTheme.typography; PracticeScreen(state, ScreenActions()) } }
        composeRule.waitForIdle()
        fun sizes(text: String) = composeRule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().map { node ->
            mutableListOf<TextLayoutResult>().also { check(checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(it)) }.single().layoutInput.style.fontSize
        }
        assertEquals(listOf(type.headlineMedium, type.headlineSmall).map(TextStyle::fontSize), sizes(line.text))
        // A word kept, with the whole line under it.
        val word = line.copy(text = "夜空", line = "夜空を見上げて")
        state = state.copy(practice = Practice(queue = listOf(word), total = 3, done = 1, turned = true))
        composeRule.waitForIdle()
        assertEquals(listOf(type.displaySmall, type.displaySmall).map(TextStyle::fontSize), sizes(word.text))
    }

    @Test
    fun whileTheLinePlaysItsRingFillsOverTheLinesLength() {
        composeRule.mainClock.autoAdvance = false
        show(UiState(practice = Practice(queue = listOf(heard), total = 2, sound = LineSound.PLAYING), cardTypes = hearing))
        val ring = SemanticsMatcher("a ring that fills") { node ->
            node.config.getOrElseNullable(SemanticsProperties.ProgressBarRangeInfo) { null }.let { it != null && it != ProgressBarRangeInfo.Indeterminate }
        }
        fun filled() = composeRule.onNode(ring).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        composeRule.mainClock.advanceTimeBy(1_500)
        assertEquals(0.5f, filled(), 0.05f)
        composeRule.mainClock.advanceTimeBy(2_000)
        assertEquals(1f, filled(), 0.001f)
    }

    @Test
    fun whileTheLinePlaysBarsAreDrawnInItsButtonAndOnceItStopsThereAreNone() {
        composeRule.mainClock.autoAdvance = false
        var sound by mutableStateOf(LineSound.PLAYING)
        var bar = Color.Unspecified
        composeRule.setContent {
            CrosstuneTheme {
                bar = MaterialTheme.colorScheme.onPrimaryContainer
                PracticeScreen(UiState(practice = Practice(queue = listOf(heard), total = 2, sound = sound), cardTypes = hearing), ScreenActions())
            }
        }
        composeRule.mainClock.advanceTimeBy(200)
        val stop = composeRule.onNodeWithContentDescription(string(R.string.practice_stop))
        val bounds = stop.getBoundsInRoot()
        val image = screen()
        val color = bar.toArgb()
        // The bars, in the button's own ink, where the play glyph would be.
        val drawn = (px(bounds.left) until px(bounds.right)).sumOf { x ->
            (px(bounds.top) until px(bounds.bottom)).count { y -> image.getPixel(x, y) == color }
        }
        assertTrue("no bars", drawn > px(3.dp) * px(3.dp))
        sound = LineSound.PLAYED
        composeRule.mainClock.advanceTimeBy(200)
        stop.assertDoesNotExist()
    }

    /** How many of the points round the line's button, where its ring would be, show something over the card. */
    private fun ringAround(sound: LineSound): Int {
        show(UiState(practice = Practice(queue = listOf(heard), total = 2, sound = sound), cardTypes = hearing))
        val button = composeRule.onNodeWithContentDescription(string(R.string.practice_play)).getBoundsInRoot()
        val x = px((button.left + button.right) / 2)
        val y = px((button.top + button.bottom) / 2)
        val image = screen()
        // In the ring's box, past its corner, is the card under it.
        val ground = image.getPixel(x + px(26.dp), y + px(26.dp))
        // The ring's 3dp stroke turns 25 to 28dp out.
        val band = px(26.5.dp)
        return (0 until 360).count { degree ->
            val angle = Math.toRadians(degree.toDouble())
            image.getPixel(x + (band * kotlin.math.cos(angle)).toInt(), y + (band * kotlin.math.sin(angle)).toInt()) != ground
        }
    }

    @Test
    fun whileTheLineIsFoundARingTurnsAroundItsButton() = assertTrue(ringAround(LineSound.LOADING) > 0)

    @Test
    fun aLinePlayedHasNoRingAroundItsButton() = assertEquals(0, ringAround(LineSound.PLAYED))

    @Test
    fun caughtUpWithNothingKeptHasNoOptionsToSet() {
        show(UiState(practice = Practice(), savedLines = listOf(SavedLine("x", title = "T", artist = "A"))))
        composeRule.onNodeWithContentDescription(string(R.string.practice_card_options)).assertDoesNotExist()
    }

    /** The readings drawn over the words of the card, front first, on a card showing them. */
    private fun readingsOver(saved: SavedLine): List<String> {
        val type = READ_IT.copy(options = CardOptions(front = CardSide(readings = true)))
        show(UiState(practice = Practice(queue = listOf(saved), total = 1), cardTypes = listOf(type)))
        return composeRule.onAllNodesWithText(saved.text, useUnmergedTree = true).fetchSemanticsNodes()
            .firstNotNullOf { it.config.getOrElseNullable(ReadingsShown) { null } }
    }

    @Test
    @Config(qualifiers = "+ldrtl")
    fun aHebrewCardsReadingIsOverEachRowOfItsWordsInAnAppLaidOutRightToLeft() {
        // A Hebrew line kept with its reading in Latin letters is one piece, laid out right to left, here on more than one row.
        val reading = "ani ohev otach meod meod kol halayla"
        val saved = SavedLine("אני אוהב אותך מאוד מאוד כל הלילה", reading = reading, title = "T", artist = "A")
        assertEquals(listOf(reading), readingsOver(saved))
        val node = composeRule.onAllNodesWithText(saved.text, useUnmergedTree = true).fetchSemanticsNodes().single { ReadingsDrawn in it.config }
        val words = mutableListOf<TextLayoutResult>().also { check(requireNotNull(node.config[SemanticsActions.GetTextLayoutResult].action)(it)) }.single()
        val drawn = node.config[ReadingsDrawn]
        assertTrue("${words.lineCount} rows", words.lineCount > 1)
        // Broken only between its words, a part over each row.
        assertEquals(reading, drawn.joinToString(" ") { it.label.layoutInput.text.text })
        assertEquals((0 until words.lineCount).toList(), drawn.map { it.row })
        // Each part centred over its row's letters, from the leftmost to the rightmost.
        drawn.forEach {
            val letters = (words.getLineStart(it.row) until words.getLineEnd(it.row)).filterNot { at -> saved.text[at].isWhitespace() }.map(words::getBoundingBox)
            val middle = (letters.minOf { box -> box.left } + letters.maxOf { box -> box.right }) / 2
            assertEquals("row ${it.row}: ${it.left} to ${it.right}", middle, (it.left + it.right) / 2, 1f)
        }
    }

    @Test
    fun aWordKeptWithItsReadingShowsItOverItsKanjiOnly() {
        assertEquals(listOf("と", "た"), readingsOver(SavedLine("飛び立つ", reading = "とびたつ", title = "T", artist = "A")))
    }

    @Test
    fun aWordKeptWithAReadingThatSpellsItsKanaAnotherWayShowsItOverItsKanjiOnly() {
        assertEquals(listOf("こんにち", "わ"), readingsOver(SavedLine("今日は", reading = "こんにちわ", title = "T", artist = "A")))
    }

    private fun readingFields(onSave: (List<String>) -> Unit = {}, onCancel: () -> Unit = {}) {
        val ruby = SavedLine("夜空", title = "T", artist = "A", ruby = listOf(Ruby("夜", "よる"), Ruby("の"), Ruby("空", "そら")), line = "夜の空")
        composeRule.setContent { CrosstuneTheme { ReadingFields(ruby, onSave, onCancel) } }
        composeRule.waitForIdle()
    }

    @Test
    fun aReadingIsSavedOnlyWhenEveryKanjiHasOneInKana() {
        var saved: List<String>? = null
        readingFields(onSave = { saved = it })
        composeRule.onNodeWithText(string(R.string.save_button)).assertIsEnabled()
        // Not kana: flagged, and nothing to save.
        composeRule.onNodeWithText("夜").performTextClearance()
        composeRule.onNodeWithText("夜").performTextInput("yoru")
        composeRule.onNodeWithText("夜").assert(flagged)
        composeRule.onNodeWithText(string(R.string.save_button)).assertIsNotEnabled()
        // Blank: nothing to save either, but nothing wrong yet.
        composeRule.onNodeWithText("夜").performTextClearance()
        composeRule.onNodeWithText("夜").assert(!flagged)
        composeRule.onNodeWithText(string(R.string.save_button)).assertIsNotEnabled()
        composeRule.onNodeWithText("夜").performTextInput("よ")
        composeRule.onNodeWithText("夜").assert(!flagged)
        composeRule.onNodeWithText(string(R.string.save_button)).assertIsEnabled().performClick()
        assertTrue(saved.toString(), saved == listOf("よ", "そら"))
    }

    private val flagged = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

    @Test
    fun readingsTypedSoFarAreKeptOnATurn() {
        val ruby = SavedLine("夜空", title = "T", artist = "A", ruby = listOf(Ruby("夜", "よる"), Ruby("の"), Ruby("空", "そら")), line = "夜の空")
        var show by mutableStateOf(true)
        var registry by mutableStateOf(SaveableStateRegistry(restoredValues = null) { true })
        composeRule.setContent {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                CrosstuneTheme { if (show) ReadingFields(ruby, {}, {}) }
            }
        }
        composeRule.onNodeWithText("夜").performTextClearance()
        composeRule.onNodeWithText("夜").performTextInput("yoru")
        composeRule.onNodeWithText(string(R.string.save_button)).assertIsNotEnabled()
        val saved = composeRule.runOnIdle { registry.performSave() }
        show = false
        composeRule.waitForIdle()
        registry = SaveableStateRegistry(restoredValues = saved) { true }
        composeRule.mainClock.autoAdvance = false
        show = true
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        // Before LabeledTextField's LaunchedEffect runs, ReadingFields' own saved list must already keep the invalid input.
        composeRule.onNodeWithText(string(R.string.save_button)).assertIsNotEnabled()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("夜").assert(hasText("yoru"))
        composeRule.onNodeWithText("空").assert(hasText("そら"))
    }

    @Test
    fun cancellingReadingsLeavesThemAsTheyWere() {
        var cancelled = false
        readingFields(onCancel = { cancelled = true })
        composeRule.onNodeWithText(string(R.string.cancel_button)).performClick()
        assertTrue(cancelled)
    }
}
