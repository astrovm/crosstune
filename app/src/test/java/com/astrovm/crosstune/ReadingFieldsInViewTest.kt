package com.astrovm.crosstune

import android.content.Context
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The readings of a card put right in its options: typing in one keeps the buttons under the fields in sight, where they fit with it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h470dp-xxhdpi")
class ReadingFieldsInViewTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int) = context.getString(id)

    private lateinit var view: View

    private fun keyboard(tall: Dp, statusBar: Dp = 0.dp) {
        val px = with(composeRule.density) { tall.roundToPx() }
        val bar = with(composeRule.density) { statusBar.roundToPx() }
        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                view,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px)).setVisible(WindowInsetsCompat.Type.ime(), px > 0)
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, bar, 0, 0)).setVisible(WindowInsetsCompat.Type.statusBars(), bar > 0)
                    .build()
            )
        }
        composeRule.waitForIdle()
    }

    private val line = SavedLine(
        "夜空を見上げて", reading = "よぞらをみあげて", title = "Night Song", artist = "The Band", startMs = 1_000, endMs = 4_000,
        ruby = listOf(Ruby("夜空", "よぞら"), Ruby("を"), Ruby("見上", "みあ"), Ruby("げて")), line = "夜空を見上げて"
    )

    private fun fixReading() {
        var state by mutableStateOf(UiState())
        state = UiState(practice = Practice(queue = listOf(line), total = 2, done = 0, turned = true), savedLines = listOf(line), cardTypes = DEFAULT_CARD_TYPES)
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { PracticeScreen(state, ScreenActions()) }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(string(R.string.practice_card_options)).performClick()
        composeRule.onNodeWithText(string(R.string.practice_fix_reading)).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun second() = composeRule.onAllNodes(hasSetTextAction())[1]

    private fun save() = composeRule.onNode(hasText(string(R.string.save_button)) and hasClickAction())

    private fun panel() = composeRule.onNodeWithTag("practice-card-options").getUnclippedBoundsInRoot()

    private fun DpRect.inPanel() = bottom <= panel().bottom + 0.5.dp && top >= panel().top - 0.5.dp

    @Test
    fun typingInAReadingShowsSaveUnderTheFieldsWhereTheyFitTogether() {
        fixReading()
        // The panel's top, with Save under its foot.
        composeRule.onAllNodes(hasScrollAction())[0].performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        val together = save().getUnclippedBoundsInRoot().bottom - second().getUnclippedBoundsInRoot().top
        assertTrue("Save at ${save().getUnclippedBoundsInRoot()} in sight, at the panel ${panel()}", !save().getUnclippedBoundsInRoot().inPanel())
        assertTrue("the second field and Save, $together tall, fit in the panel at ${panel()}", together < panel().let { it.bottom - it.top })
        second().requestFocus()
        second().performTextInput("あ")
        composeRule.waitForIdle()
        // The field whole, its label over the box too, in the panel.
        val field = second().getUnclippedBoundsInRoot()
        assertTrue("the field at $field out of the panel at ${panel()}", field.top >= panel().top - 0.5.dp && field.bottom <= panel().bottom + 0.5.dp)
        assertTrue("Save at ${save().getUnclippedBoundsInRoot()} out of the panel at ${panel()}", save().getUnclippedBoundsInRoot().inPanel())
    }

    @Test
    fun typingInAReadingScrolledPartlyAwayShowsItsLabelOverTheBoxInThePanel() {
        fixReading()
        // The panel's foot, so the first field's top, with its label, is over the panel's.
        composeRule.onAllNodes(hasScrollAction())[0].performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, 100_000f)) }
        composeRule.waitForIdle()
        val first = composeRule.onAllNodes(hasSetTextAction())[0]
        assertTrue("the field at ${first.getUnclippedBoundsInRoot()} has its top in the panel at ${panel()} already", first.getUnclippedBoundsInRoot().top < panel().top)
        first.requestFocus()
        first.performTextInput("あ")
        composeRule.waitForIdle()
        val field = first.getUnclippedBoundsInRoot()
        assertTrue("the field at $field has its label over the panel's top, at ${panel()}", field.top >= panel().top - 0.5.dp)
        assertTrue("Save at ${save().getUnclippedBoundsInRoot()} out of the panel at ${panel()}", save().getUnclippedBoundsInRoot().inPanel())
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun typingInAReadingKeepsSaveOverAKeyboardThatCoversTheFoot() {
        fixReading()
        val keyboard = 300.dp
        keyboard(keyboard, statusBar = 24.dp)
        composeRule.onAllNodes(hasScrollAction())[0].performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        second().requestFocus()
        second().performTextInput("あ")
        composeRule.waitForIdle()
        val over = composeRule.onRoot().getUnclippedBoundsInRoot().bottom - keyboard + 0.5.dp
        assertTrue("the field at ${second().getUnclippedBoundsInRoot()} under the keyboard from $over", second().getUnclippedBoundsInRoot().bottom <= over)
        assertTrue("Save at ${save().getUnclippedBoundsInRoot()} under the keyboard from $over", save().getUnclippedBoundsInRoot().bottom <= over)
    }
}
