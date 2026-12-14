package com.astrovm.crosstune

import android.content.Context
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where a source's links open, set to an app or site with a long name, at the biggest font in a narrow window. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w200dp-h900dp", fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RuleMenuFitTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aLongNameGivesWayAndTheMenusArrowStaysWhole() {
        val site = Destination.Custom("long", "A site with a rather long name for its search", "https://words.example/search?q={query}")
        val state = UiState(destinations = MusicService.entries.map(Destination::Service) + site, rules = mapOf(MusicService.SPOTIFY to site))
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(), onBack = {}, openSource = MusicService.SPOTIFY.name) } }
        composeRule.waitForIdle()
        val opensIn = ApplicationProvider.getApplicationContext<Context>().getString(R.string.rule_opens_in, site.name)
        val menu = composeRule.onNode(hasText(opensIn) and hasClickAction()).getUnclippedBoundsInRoot()
        val arrow = composeRule.onNodeWithTag(RULE_MENU_ARROW_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals("the arrow's width, at $arrow", 16f, (arrow.right - arrow.left).value, 0.5f)
        assertTrue("the arrow at $arrow, out of its menu at $menu", arrow.left >= menu.left && arrow.right <= menu.right)
        // And the menu in the card, the page's margins, 16 on each side, in.
        val root = composeRule.onRoot().getUnclippedBoundsInRoot()
        assertTrue("the menu at $menu, out of the card", menu.left >= root.left + 16.dp && menu.right <= root.right - 16.dp)
    }
}
