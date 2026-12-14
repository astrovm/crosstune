package com.astrovm.crosstune

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Swiping through the visuals in Settings, each playing in turn with its frames a second. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class VisualsPagerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val kinds = listOf("fractals" to listOf("Alpha", "Beta"), "classics" to listOf("Gamma"))
    private val played = mutableListOf<String>()
    private val turned = mutableListOf<Pair<String, Boolean>>()

    private fun string(id: Int, vararg args: Any) = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id, *args)

    /** Each preview says it draws [fps] frames a second. By default, open Beta. */
    private fun swipeThrough(
        fps: Int,
        settings: VisualsSettings = VisualsSettings(),
        pages: List<Pair<String, List<String>>> = kinds,
        start: Int = 1,
        onBack: () -> Unit = {}
    ) {
        composeRule.setContent {
            CrosstuneTheme {
                CompositionLocalProvider(LocalVisuals provides { play, _ ->
                    LaunchedEffect(play.only) {
                        played += play.only.orEmpty()
                        play.onFps(fps)
                    }
                }) {
                    VisualsPager(pages, start, settings, canTurnOff = { true }, ScreenActions(onVisualOnChange = { name, on -> turned += name to on }), onBack)
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun itOpensAtTheOneTappedAndSwipesOnToTheNextWithTheSwitchForTheOneInView() {
        swipeThrough(fps = 62)
        assertTrue(composeRule.onAllNodes(hasText("Beta")).fetchSemanticsNodes().isNotEmpty())
        composeRule.onNodeWithText(string(R.string.visuals_position, 2, 3)).assertExists()
        composeRule.onNodeWithText(string(R.string.visual_fps, 62)).assertExists()
        composeRule.onNodeWithText(string(R.string.visual_kind_fractals)).assertExists()
        composeRule.onRoot().performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.visuals_position, 3, 3)).assertExists()
        composeRule.onNodeWithText(string(R.string.visual_kind_classics)).assertExists()
        assertEquals(listOf("Beta", "Gamma"), played)
        composeRule.onNode(isToggleable()).performClick()
        assertEquals(listOf("Gamma" to false), turned)
    }

    @Test
    fun theFramesASecondAreOnlyEverTheOneInViews() {
        composeRule.setContent {
            CrosstuneTheme {
                CompositionLocalProvider(LocalVisuals provides { play, _ -> LaunchedEffect(play.only) { if (play.only == "Beta") play.onFps(62) } }) {
                    VisualsPager(kinds, 1, VisualsSettings(), canTurnOff = { true }, ScreenActions(), onBack = {})
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.visual_fps, 62)).assertExists()
        // Gamma hasn't said yet, so nothing shows rather than Beta's.
        composeRule.onRoot().performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.visuals_position, 3, 3)).assertExists()
        composeRule.onNodeWithText(string(R.string.visual_fps, 62)).assertDoesNotExist()
    }

    @Test
    fun eachShowsItsStillUnderWhereItPlays() {
        // A visual that comes with the app, which has a still.
        val name = "Eo.S. - glowsticks v2 04 music minimal"
        swipeThrough(fps = 62, pages = listOf("dancers" to listOf(name)), start = 0)
        // It's read off the main thread.
        composeRule.waitUntilRunningMain { composeRule.onAllNodesWithTag(ARTWORK_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun oneTooHeavySaysSoAndHowFewFramesItDraws() {
        swipeThrough(fps = 31, settings = VisualsSettings(heavy = setOf("Beta")))
        composeRule.onNodeWithText(string(R.string.visual_fps, 31)).assertExists()
        composeRule.onNodeWithText(string(R.string.visual_heavy)).assertExists()
        // Off as too heavy, it's switched on from here.
        composeRule.onNode(isToggleable()).performClick()
        assertEquals(listOf("Beta" to true), turned)
    }

    @Test
    fun movingBetweenPreviewsShowsTheCategoryAndKeepsTheSwitchWithEachOne() {
        val pages = listOf(
            Triple("dancers", "Steps", R.string.visual_kind_dancers),
            Triple("drawing", "Chalk", R.string.visual_kind_drawing),
            Triple("fractals", "Branches", R.string.visual_kind_fractals),
            Triple("geometric", "Tiles", R.string.visual_kind_geometric),
            Triple("hypnotic", "Spiral", R.string.visual_kind_hypnotic),
            Triple("particles", "Drift", R.string.visual_kind_particles),
            Triple("liquid", "Stream", R.string.visual_kind_liquid),
            Triple("sparkle", "Glints", R.string.visual_kind_sparkle),
            Triple("supernova", "Burst", R.string.visual_kind_supernova),
            Triple("waveforms", "Pulse", R.string.visual_kind_waveforms),
            Triple("classics", "Ribbon", R.string.visual_kind_classics)
        )
        var returned = false
        swipeThrough(62, pages = pages.map { (key, name) -> key to listOf(name) }, start = 0, onBack = { returned = true })
        val pager = composeRule.onNode(hasScrollToIndexAction())
        pages.forEachIndexed { index, (_, name, category) ->
            if (index != 0) pager.performScrollToIndex(index)
            composeRule.onNodeWithText(name).assertExists()
            composeRule.onNodeWithText(string(category)).assertExists()
            composeRule.onNodeWithText(string(R.string.visuals_position, index + 1, pages.size)).assertExists()
            composeRule.onNode(isToggleable()).performClick()
        }
        assertEquals(pages.map { (_, name) -> name }, played)
        assertEquals(pages.map { (_, name) -> name to false }, turned)
        composeRule.onNodeWithContentDescription(string(R.string.back_button)).performClick()
        assertTrue(returned)
    }
}
