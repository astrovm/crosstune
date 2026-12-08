package com.astrovm.crosstune

import android.content.Context
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** What Settings says is wrong with a field stays until the words are changed: a tap in the field is not that. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsFieldErrorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int) = context.getString(id)

    @Test
    fun aCursorPutInASearchLinkThatWasRefusedLeavesWhatIsWrongShown() {
        // These actions take no site, so Add says what's wrong under the field.
        composeRule.setContent { CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "sources") } }
        composeRule.onNodeWithText(string(R.string.add_custom_destination_button)).performScrollTo().performClick()
        composeRule.waitForIdle()
        val fields = composeRule.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("Mine")
        fields[1].performTextInput("https://example.com/?q=")
        composeRule.onNodeWithText(string(R.string.add_button)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.custom_template_invalid)).assertExists()
        fields[1].performTextInputSelection(TextRange(0))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.custom_template_invalid)).assertExists()
        // Typing is the change that clears it.
        fields[1].performTextInput("{query}")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.custom_template_invalid)).assertDoesNotExist()
    }
}
