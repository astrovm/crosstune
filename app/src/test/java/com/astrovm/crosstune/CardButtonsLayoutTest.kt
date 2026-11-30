package com.astrovm.crosstune

import android.content.Context
import android.os.Looper
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onLast
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * A song card's main button: Play across the card, with the app it plays in at its end as part of the same button,
 * mirrored in a language read right to left, and the other ways in under it. The screen is tall, so nothing scrolls
 * between reads. Whether every tool stays in sight, in every language and at the biggest fonts, is [CardToolsFitTest]'s.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardButtonsLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun string(id: Int, vararg args: Any) = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private class Card(val width: Dp, val play: DpRect, val app: DpRect)

    private fun card(qualifiers: String, fontScale: Float, rtl: Boolean = false): Card {
        RuntimeEnvironment.setQualifiers("$qualifiers-h3000dp")
        RuntimeEnvironment.setFontScale(fontScale)
        val state = UiState(result = MusicMetadata("Song", "Band", url = "https://open.spotify.com/track/1"), installed = setOf(MusicService.YOUTUBE_MUSIC))
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                CrosstuneTheme { CrosstuneScreen(state, ScreenActions()) }
            }
        }
        val app = string(R.string.target_youtube_music)
        fun at(description: String) = composeRule.onNode(hasContentDescription(description)).getBoundsInRoot()
        val width = qualifiers.substringAfter("-w").substringBefore("dp").toFloat().dp
        val card = Card(width, at(string(R.string.play_in_background, app)), composeRule.onNodeWithTag(DEFAULT_MENU_TAG).getBoundsInRoot())
        // The app's end is a whole touch target, and screen readers hear which app it is and what a tap does.
        assertTrue(card.app.right - card.app.left >= 48.dp)
        assertTrue(card.app.bottom - card.app.top >= 48.dp)
        composeRule.onNodeWithTag(DEFAULT_MENU_TAG).assert(hasContentDescription(app) and hasContentDescription(string(R.string.choose_app_button)))
        // Each end is a button of its own to a screen reader.
        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        composeRule.onNodeWithTag(DEFAULT_MENU_TAG).assert(isButton)
        composeRule.onNode(hasContentDescription(string(R.string.play_in_background, app))).assert(isButton)
        composeRule.onNode(hasContentDescription(string(R.string.more_button))).assert(isButton)
        // One button: both ends as tall, with only the line that parts them between.
        assertDp("the app's top", card.play.top, card.app.top)
        assertDp("the app's bottom", card.play.bottom, card.app.bottom)
        val (start, end) = if (rtl) card.app to card.play else card.play to card.app
        assertDp("the button's start", 16.dp, start.left)
        assertDp("the line between", 1.dp, end.left - start.right)
        assertDp("the button's end", width - 16.dp, end.right)
        // The tools start just under it, the other ways in among them.
        val lyrics = composeRule.onNode(hasContentDescription(string(R.string.lyrics_button)) or (hasText(string(R.string.lyrics_button)) and hasClickAction())).getBoundsInRoot()
        assertDp("Lyrics after the button", card.play.bottom + 8.dp, lyrics.top)
        for (tool in listOf(string(R.string.search_in_destination, app), string(R.string.open_in_youtube_music))) {
            assertTrue("$tool under the button", at(tool).top >= lyrics.top)
        }
        return card
    }

    private fun assertDp(what: String, expected: Dp, actual: Dp) = assertEquals(what, expected.value, actual.value, 0.5f)

    @Test
    fun whileTheMatchIsLookedForTheWholeButtonIsGreyAndItsAppCanStillBePicked() {
        RuntimeEnvironment.setQualifiers("en-w411dp-h3000dp")
        RuntimeEnvironment.setFontScale(1f)
        var state by mutableStateOf(UiState(result = MusicMetadata("Song", "Band", url = "https://open.spotify.com/track/1"), installed = setOf(MusicService.YOUTUBE_MUSIC)))
        var primary = Color.Unspecified
        composeRule.setContent {
            CrosstuneTheme {
                primary = MaterialTheme.colorScheme.primary
                CrosstuneScreen(state, ScreenActions())
            }
        }
        val play = composeRule.onNode(hasContentDescription(string(R.string.play_in_background, string(R.string.target_youtube_music))))
        // Its start, clear of the icon and word in its middle, is the button's own color.
        fun fill() = play.captureToImage().asAndroidBitmap().let { it.getPixel(it.height / 2, it.height / 2) }
        assertEquals(primary.toArgb(), fill())
        state = state.copy(isMatching = true)
        play.assertIsNotEnabled()
        assertTrue(fill() != primary.toArgb())
        composeRule.onNodeWithTag(DEFAULT_MENU_TAG).assertIsEnabled()
    }

    @Test
    fun theFloatingPlayIsGreyWhileItCantBePressedAsTheCardsOwnIs() {
        // Dense enough that the word's strokes have pixels of their own color.
        RuntimeEnvironment.setQualifiers("en-w411dp-h800dp-xxhdpi")
        RuntimeEnvironment.setFontScale(1f)
        val url = "https://open.spotify.com/playlist/1"
        val list = MusicMetadata("List", "", ItemType.PLAYLIST, url = url, tracks = List(40) { MusicMetadata("Song ${it + 1}", "Band") })
        var state by mutableStateOf(
            UiState(link = MusicLink(MusicService.SPOTIFY, ItemType.PLAYLIST, "1", url), result = list, installed = setOf(MusicService.YOUTUBE_MUSIC))
        )
        var plays = 0
        var colors: ColorScheme? = null
        composeRule.setContent {
            CrosstuneTheme {
                colors = MaterialTheme.colorScheme
                CrosstuneScreen(state, ScreenActions(onPlayAll = { plays++ }))
            }
        }
        val playAll = string(R.string.play_all_in, string(R.string.target_youtube_music))
        // With the card scrolled away, the floating copy of its button stands in for it, and says what it does as that one does.
        composeRule.onNode(hasText("Song 40")).performScrollTo()
        // The card says it's out of sight as it's laid out again, which Robolectric runs on the main looper.
        composeRule.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodes(hasContentDescription(playAll) and hasClickAction()).fetchSemanticsNodes().size == 2
        }
        val floating = composeRule.onAllNodes(hasContentDescription(playAll) and hasClickAction()).onLast()
        // Its start, before the icon, is the button's own color.
        fun fill() = floating.captureToImage().asAndroidBitmap().let { it.getPixel(it.height / 8, it.height / 2) }
        val scheme = checkNotNull(colors)
        // Whether its word is written in the color a button that can be pressed writes it in.
        fun inked() = floating.captureToImage().asAndroidBitmap().let { image ->
            val ink = scheme.onPrimaryContainer.toArgb()
            (0 until image.width).any { x ->
                (0 until image.height).any { y ->
                    val pixel = image.getPixel(x, y)
                    listOf(16, 8, 0).all { shift -> abs((pixel shr shift and 0xFF) - (ink shr shift and 0xFF)) <= INK_SLACK }
                }
            }
        }
        floating.assertIsEnabled()
        assertEquals(scheme.primaryContainer.toArgb(), fill())
        assertTrue(inked())
        // It shows the app it plays in, as the card's button does at its end, and its word. Both are nodes of their own
        // under the button, which keeps its word from screen readers as it says what it does instead.
        val app = hasTestTag("destination-icon:" + state.resultDestination.key)
        fun floatingSays(word: String, said: String) =
            composeRule.onNode(hasContentDescription(said) and hasClickAction() and hasAnyDescendant(app) and hasAnyDescendant(hasText(word)), useUnmergedTree = true)
        floatingSays(string(R.string.play_all_button), playAll).assertExists()
        // While it finds the songs, it says how far it got, in its word and to screen readers. The card has the same
        // words over its bar, so only the floating button can show it does.
        val finding = string(R.string.play_all_progress, 3, 40)
        state = state.copy(queueProgress = 3 to 40)
        floatingSays(finding, finding).assertExists()
        state = state.copy(queueProgress = null)
        floatingSays(string(R.string.play_all_button), playAll).assertExists()
        // While the match is looked for, it's grey and solid, said to be off, and a tap does nothing.
        state = state.copy(isMatching = true)
        floating.assertIsNotEnabled()
        assertEquals(scheme.onSurface.copy(alpha = 0.12f).compositeOver(scheme.surface).toArgb(), fill())
        assertFalse(inked())
        floating.performClick()
        composeRule.runOnIdle { assertEquals(0, plays) }
        // Back to its color once it can be pressed, and a tap plays them.
        state = state.copy(isMatching = false)
        floating.assertIsEnabled()
        assertEquals(scheme.primaryContainer.toArgb(), fill())
        floating.performClick()
        composeRule.runOnIdle { assertEquals(1, plays) }
    }

    @Test
    fun playFillsTheCardWithItsAppAtItsEnd() {
        card("en-w411dp", 1f)
    }

    @Test
    fun rightToLeftTheAppIsAtTheOtherEnd() {
        card("en-w411dp", 1f, rtl = true)
    }

    @Test
    fun aTallerButtonKeepsItsAppAsTall() {
        val card = card("en-w600dp", 3.2f)
        // At this font, Play's word is taller than the least a button is.
        assertTrue(card.play.bottom - card.play.top > 56.dp)
    }

    @Test
    fun aNarrowScreenAndALongWordKeepTheAppWhole() {
        card("de-w320dp", 2f)
        card("de-w320dp", 2f, rtl = true)
    }
}

/** How far, per channel, an edge of a stroke may blend from its ink and still count as it. */
private const val INK_SLACK = 24
