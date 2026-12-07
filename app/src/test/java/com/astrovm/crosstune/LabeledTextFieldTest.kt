package com.astrovm.crosstune

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What each screen asks of its text fields, through the screens that have them: a field a screen says nothing
 * about is enabled, with no error and no hint, and one it does say something about is as it says.
 */
@RunWith(RobolectricTestRunner::class)
class LabeledTextFieldTest {

    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int) = context.getString(id)

    private val hasError = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

    private fun addAppForm(onAdd: (String, String) -> Boolean) {
        rule.setContent {
            CrosstuneTheme {
                SettingsScreen(UiState(), ScreenActions(onAddCustom = onAdd), onBack = {}, openSource = "sources", onOpenSource = {})
            }
        }
        rule.onNodeWithText(string(R.string.add_custom_destination_button)).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** By its words, as a field that's locked has no way to be written in. */
    private fun field(label: String) = rule.onNode(hasText(label) and isEditable)

    private val isEditable = SemanticsMatcher.keyIsDefined(SemanticsProperties.IsEditable)

    @Test
    fun aFieldTheScreenSaysNothingAboutTakesTextAndShowsNoError() {
        addAppForm { _, _ -> false }
        val name = field(string(R.string.custom_name_label))
        name.assertIsEnabled().performTextInput("Mine")
        name.assertTextContains("Mine")
        rule.onNodeWithText(string(R.string.add_button)).performScrollTo().performClick()
        rule.waitForIdle()
        // The name was never wrong, so it shows no error; the search link was, and says so.
        field(string(R.string.custom_name_label)).assert(!hasError)
        field(string(R.string.custom_template_label)).assert(hasError)
    }

    @Test
    fun aFieldTheScreenSaysSomethingAboutShowsItsHintAndItsError() {
        addAppForm { _, _ -> false }
        val link = field(string(R.string.custom_template_label))
        link.assert(!hasError)
        rule.onNodeWithText(string(R.string.custom_template_hint)).assertExists()
        rule.onNodeWithText(string(R.string.add_button)).performScrollTo().performClick()
        rule.waitForIdle()
        link.assert(hasError)
        rule.onNodeWithText(string(R.string.custom_template_invalid)).assertExists()
        rule.onNodeWithText(string(R.string.custom_template_hint)).assertDoesNotExist()
    }

    @Test
    fun aReportFieldIsLockedOnlyWhileTheReportGoes() {
        var status by mutableStateOf<ReportStatus?>(null)
        rule.setContent { CrosstuneTheme { SongReportDialog(status, onSend = {}, onDismiss = {}) } }
        field(string(R.string.report_comment)).assertIsEnabled()
        status = ReportStatus.SENDING
        rule.waitForIdle()
        field(string(R.string.report_comment)).assertIsNotEnabled()
    }

    @Test
    fun aReadingFieldIsLockedOnlyWhileTheReportGoes() {
        var status by mutableStateOf<ReportStatus?>(null)
        rule.setContent { CrosstuneTheme { WrongReadingDialog(Word("花", "か", "ka"), listOf("か"), status, onSend = {}, onDismiss = {}) } }
        field(string(R.string.reading_right)).assertIsEnabled()
        status = ReportStatus.SENDING
        rule.waitForIdle()
        field(string(R.string.reading_right)).assertIsNotEnabled()
    }
}
