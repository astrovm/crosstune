package com.astrovm.crosstune

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The tabs of the sheet about the song where they scroll, at a big font: the one shown is whole in sight, with the line
 * that marks it under its whole word, however it came to be shown. Tapped half in sight; kept as the window narrows
 * under it, as in split screen or on a foldable; or brought back as the screen is made again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SongTabsScrollTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private val state = UiState(
        lyricsFor = MusicMetadata("River Road", "The Walkers"),
        lyrics = "Walking down the river road",
        lyricLines = listOf(LyricLine(1_000, "Walking down the river road"))
    )

    /** The color of the line under the tab shown. */
    private var marked = Color.Unspecified

    private fun string(id: Int) = app.getString(id)

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun tab(tab: SongTab) = composeRule.onNode(hasText(string(tab.label)) and isTab)

    private fun label(tab: SongTab) = composeRule.onNode(hasText(string(tab.label)) and hasAnyAncestor(isTab), useUnmergedTree = true)

    /** The sheet, in its own window on a phone. */
    private fun showModal() {
        composeRule.setContent { Screen() }
        openSheet()
    }

    @Composable
    private fun Screen() {
        CrosstuneTheme {
            marked = MaterialTheme.colorScheme.primary
            LyricsScreen(state, ScreenActions())
        }
    }

    /** The sheet drawn in the screen, as over another app's, in a window [width] wide. */
    @Composable
    private fun InScreen(width: Dp) {
        CrosstuneTheme {
            marked = MaterialTheme.colorScheme.primary
            Box(Modifier.width(width)) { WithOverlays(inside = true, rememberOverlays { false }, touch = true) { LyricsScreen(state, ScreenActions()) } }
        }
    }

    private fun openSheet() {
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_about_song))).performClick()
        composeRule.waitForIdle()
    }

    /** [shown] is the tab shown, its word whole in sight on [screen], and the line under the whole word. */
    private fun inSight(shown: SongTab, screen: SemanticsNodeInteraction) {
        composeRule.waitForIdle()
        tab(shown).assertIsSelected()
        val text = string(shown.label)
        val node = label(shown).fetchSemanticsNode()
        val left = node.positionInRoot.x
        val right = left + node.size.width
        val seen = node.boundsInRoot
        assertTrue("\"$text\" shows $seen of $left to $right px", seen.left <= left + 0.5f && seen.right >= right - 0.5f && seen.right > seen.left)
        val drawn = screen.captureToImage().asAndroidBitmap()
        val bottom = (tab(shown).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height } - 1).toInt()
        val inset = with(composeRule.density) { 2.dp.toPx() }
        for (x in listOf(left + inset, right - inset)) {
            assertTrue("\"$text\" ends at $x px, past the ${drawn.width} px drawn", x < drawn.width)
            assertEquals("the line under \"$text\" at $x px", marked.toArgb(), drawn.getPixel(x.toInt(), bottom))
        }
    }

    /** Whichever tab is shown, part of the word of each tab beside it is in sight: the row shows it goes on. */
    private fun theTabsBesideShow() {
        showModal()
        val range = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and hasAnyAncestor(isDialog()))
            .fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
        assertTrue("the row scrolls by ${range.maxValue()} px", range.maxValue() > 0f)
        val peek = with(composeRule.density) { 16.dp.toPx() }
        for (shown in SongTab.entries) {
            tab(shown).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            for (beside in listOfNotNull(SongTab.entries.getOrNull(shown.ordinal - 1), SongTab.entries.getOrNull(shown.ordinal + 1))) {
                val node = label(beside).fetchSemanticsNode()
                val seen = node.boundsInRoot.width
                assertTrue("with \"${string(shown.label)}\" shown, $seen px of \"${string(beside.label)}\" are in sight", seen >= minOf(peek, node.size.width.toFloat()))
            }
        }
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun inEnglishTheTabsBesideShow() = theTabsBesideShow()

    @Test
    @Config(qualifiers = "de-w200dp-h800dp", fontScale = 2f)
    fun inGermanTheTabsBesideShow() = theTabsBesideShow()

    @Test
    @Config(qualifiers = "ja-w200dp-h800dp", fontScale = 2f)
    fun inJapaneseTheTabsBesideShow() = theTabsBesideShow()

    @Test
    @Config(qualifiers = "de-w200dp-h800dp-xxhdpi", fontScale = 2f)
    fun aLineUnderTheTabsThatScrollStartsAtTheMargin() {
        showModal()
        val first = tab(SongTab.MEANING).fetchSemanticsNode()
        val next = tab(SongTab.WORDS).fetchSemanticsNode()
        val sheet = composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap()
        // The line is along the bottom of the row; the tab beside the one shown has no mark of its own over it.
        val line = (next.positionInRoot.y + next.size.height - 1).toInt()
        val gap = with(composeRule.density) { 4.dp.roundToPx() }
        val under = (next.positionInRoot.x + gap).toInt()
        val margin = (first.positionInRoot.x - gap).toInt()
        assertTrue("the row starts at ${first.positionInRoot.x} px, past the margin", margin >= 0)
        assertNotEquals("a line runs under the tabs", sheet.getPixel(under, line - gap), sheet.getPixel(under, line))
        assertEquals("the line starts at the sheet's margin", sheet.getPixel(margin, line - gap), sheet.getPixel(margin, line))
    }

    @Test
    @Config(qualifiers = "ja-w200dp-h800dp", fontScale = 2f)
    fun aSwipeAlongTheTabsIsntTakenForGoingBack() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            InScreen(200.dp)
        }
        openSheet()
        val row = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and hasAnyAncestor(isDialog()))
            .fetchSemanticsNode().boundsInRoot
        val kept = view.systemGestureExclusionRects
        // Android's back swipe starts at the screen's edges, where the row reaches.
        assertTrue(
            "the row at $row, kept from the back swipe: $kept",
            kept.any { it.left <= row.left + 1 && it.top <= row.top + 1 && it.right >= row.right - 1 && it.bottom >= row.bottom - 1 }
        )
    }

    @Test
    @Config(qualifiers = "ja-w240dp-h800dp", fontScale = 2f)
    fun aTabTappedHalfInSightComesWholeIntoSight() {
        showModal()
        val half = SongTab.entries.firstOrNull { tab ->
            val node = label(tab).fetchSemanticsNode()
            node.boundsInRoot.width > 0f && node.boundsInRoot.width < node.size.width - 0.5f
        }
        checkNotNull(half) { "every tab is wholly in sight or out of it" }
        tab(half).performClick()
        inSight(half, composeRule.onNode(isDialog()))
    }

    @Test
    @Config(qualifiers = "ja-w411dp-h800dp", fontScale = 2f)
    fun theTabShownStaysInSightAsTheWindowNarrows() {
        var width by mutableStateOf(411.dp)
        composeRule.setContent { InScreen(width) }
        openSheet()
        tab(SongTab.ARTIST).performScrollTo().performClick()
        inSight(SongTab.ARTIST, composeRule.onRoot())
        width = 200.dp
        inSight(SongTab.ARTIST, composeRule.onRoot())
    }

    @Test
    @Config(qualifiers = "ja-w411dp-h800dp", fontScale = 2f)
    fun theTabShownIsInSightWhenTheScreenIsMadeAgainNarrower() {
        var width by mutableStateOf(411.dp)
        val restoring = StateRestorationTester(composeRule)
        restoring.setContent { InScreen(width) }
        openSheet()
        tab(SongTab.ARTIST).performScrollTo().performClick()
        inSight(SongTab.ARTIST, composeRule.onRoot())
        width = 200.dp
        restoring.emulateSavedInstanceStateRestore()
        inSight(SongTab.ARTIST, composeRule.onRoot())
    }
}
