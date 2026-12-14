package com.astrovm.crosstune

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** How many lines a field holds, where text is measured as drawn: one where its screen asks for one, and as many as it needs elsewhere. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabeledTextFieldLinesTest {

    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int) = context.getString(id)

    private fun field(label: String) = rule.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.IsEditable))

    /** The lines its words take, with more of them than a line holds: one, in a field of one line. */
    private fun SemanticsNodeInteraction.linesOfManyWords(): Int {
        performTextInput("words ".repeat(60))
        rule.mainClock.advanceTimeByFrame()
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        return layouts.single().lineCount
    }

    @Test
    fun aFieldHoldsOneLineWhereTheScreenAsksForOne() {
        rule.setContent {
            CrosstuneTheme {
                SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "sources", onOpenSource = {})
            }
        }
        rule.onNodeWithText(string(R.string.add_custom_destination_button)).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(1, field(string(R.string.custom_name_label)).linesOfManyWords())
    }

    @Test
    fun aFieldHoldsMoreThanOneLineWhereTheScreenSaysNothingOfIt() {
        rule.setContent { CrosstuneTheme { SongReportDialog(null, onSend = {}, onDismiss = {}) } }
        // A dialog's field blinks its cursor for as long as it is typed in, which never lets the clock settle.
        rule.mainClock.autoAdvance = false
        assertTrue(field(string(R.string.report_comment)).linesOfManyWords() > 1)
    }
}
