package com.astrovm.crosstune

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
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

    private val line = SavedLine(
        "夜空を見上げて", reading = "よぞらをみあげて", title = "Night Song", artist = "The Band", startMs = 1_000, endMs = 4_000,
        ruby = listOf(Ruby("夜空", "よぞら"), Ruby("を"), Ruby("見上", "みあ"), Ruby("げて")), line = "夜空を見上げて"
    )

    private fun fixReading() {
        var state by mutableStateOf(UiState())
        state = UiState(practice = Practice(queue = listOf(line), total = 2, done = 0, turned = true), savedLines = listOf(line), cardTypes = DEFAULT_CARD_TYPES)
        composeRule.setContent { CrosstuneTheme { PracticeScreen(state, ScreenActions()) } }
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
        composeRule.onAllNodes(hasScrollAction())[0].performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -100_000f) }
        composeRule.waitForIdle()
        val together = save().getUnclippedBoundsInRoot().bottom - second().getUnclippedBoundsInRoot().top
        assertTrue("Save at ${save().getUnclippedBoundsInRoot()} in sight, at the panel ${panel()}", !save().getUnclippedBoundsInRoot().inPanel())
        assertTrue("the second field and Save, $together tall, fit in the panel at ${panel()}", together < panel().let { it.bottom - it.top })
        second().requestFocus()
        second().performTextInput("あ")
        composeRule.waitForIdle()
        // The field's box, 56 dp tall, in sight whole; the label over it may be a little over the panel's top.
        val field = second().getUnclippedBoundsInRoot()
        assertTrue("the field at $field out of the panel at ${panel()}", field.bottom - 56.dp >= panel().top - 0.5.dp && field.bottom <= panel().bottom + 0.5.dp)
        assertTrue("Save at ${save().getUnclippedBoundsInRoot()} out of the panel at ${panel()}", save().getUnclippedBoundsInRoot().inPanel())
    }
}
