package com.astrovm.crosstune

import android.content.Context
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Swiping back in a card's options shrinks the one layer that goes: the whole panel from its list, what's inside it from a view of its own. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class CardTypesPanelSwipeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var back: OnBackPressedDispatcher

    private val fix = ApplicationProvider.getApplicationContext<Context>().getString(R.string.practice_fix_reading)

    private fun width() = composeRule.onNodeWithText(fix).getBoundsInRoot().let { it.right - it.left }

    private fun swipe(progress: Float) = composeRule.runOnIdle {
        back.dispatchOnBackStarted(BackEventCompat(10f, 500f, 0f, BackEventCompat.EDGE_LEFT))
        back.dispatchOnBackProgressed(BackEventCompat(10f, 500f, progress, BackEventCompat.EDGE_LEFT))
    }

    @Test
    fun aSwipeBackShrinksThePanelOnceFromItsListAndWhatIsInsideOnceFromAViewOfItsOwn() {
        composeRule.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current) { "Expected LocalOnBackPressedDispatcherOwner.current to be non-null" }.onBackPressedDispatcher
            CrosstuneTheme {
                CardTypesPanel(SavedLine("夜空を見上げて", reading = "よぞらをみあげて", ruby = listOf(Ruby("夜空", "よぞら")), title = "Night Song", artist = "The Band"), DEFAULT_CARD_TYPES, true, ScreenActions(), onClose = {})
            }
        }
        val listed = width()
        swipe(0.5f)
        composeRule.waitForIdle()
        // Half way, a tenth smaller at most: 5%.
        assertEquals("the list's row, shrunk with the panel only", listed.value * 0.95f, width().value, 0.5f)
        composeRule.runOnIdle { back.dispatchOnBackCancelled() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(fix).performScrollTo().performClick()
        composeRule.waitForIdle()
        val title = width()
        swipe(0.5f)
        composeRule.waitForIdle()
        assertEquals("the view's title, shrunk with the view only", title.value * 0.95f, width().value, 0.5f)
    }
}
