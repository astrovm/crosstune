package com.astrovm.crosstune

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A field's whole label is there to read, whatever the font, the window and the language, with the field
 * focused and with words in it, and where it fits in the field it's in the field as it always was.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h891dp-xxhdpi", fontScale = 2f)
class LabeledTextFieldWholeTest {

    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int) = context.getString(id)

    private fun field(label: String) = rule.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.IsEditable))

    /** Typed in, which keeps the cursor blinking, so the clock is moved by hand from here. */
    private fun typedIn(field: SemanticsNodeInteraction) {
        rule.mainClock.autoAdvance = false
        field.performClick()
        field.performTextInput("words")
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
    }

    private fun readingField() {
        rule.setContent { CrosstuneTheme { WrongReadingDialog(Word("花", "か", "ka"), listOf("か"), null, onSend = {}, onDismiss = {}) } }
        val label = string(R.string.reading_right)
        rule.assertLabelWhole(label)
        typedIn(field(label))
        rule.assertLabelWhole(label)
    }

    @Test
    fun aDialogFieldKeepsItsWholeLabelAtALargeFontOnAPhone() = readingField()

    @Test
    @Config(qualifiers = "de-w360dp-h891dp-xxhdpi")
    fun aDialogFieldKeepsItsWholeLabelInGerman() = readingField()

    @Test
    @Config(qualifiers = "ru-w360dp-h891dp-xxhdpi")
    fun aDialogFieldKeepsItsWholeLabelInRussian() = readingField()

    private fun addAppField(label: String) {
        rule.setContent {
            CrosstuneTheme {
                SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "sources", onOpenSource = {})
            }
        }
        rule.onNodeWithText(string(R.string.add_custom_destination_button)).performScrollTo().performClick()
        rule.waitForIdle()
        field(label).performScrollTo()
        rule.assertLabelWhole(label)
        typedIn(field(label))
        rule.assertLabelWhole(label)
    }

    @Test
    @Config(qualifiers = "de-w200dp-h891dp-xxhdpi", fontScale = 3.2f)
    fun aNameKeepsItsWholeLabelInGermanAtTheBiggestFontOnANarrowWindow() = addAppField(string(R.string.custom_name_label))

    @Test
    @Config(qualifiers = "de-w200dp-h891dp-xxhdpi", fontScale = 3.2f)
    fun aSearchLinkKeepsItsWholeLabelInGermanAtTheBiggestFontOnANarrowWindow() = addAppField(string(R.string.custom_template_label))

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi", fontScale = 1f)
    fun whereTheLabelFitsItIsInTheFieldAsItWas() {
        rule.setContent { CrosstuneTheme { WrongReadingDialog(Word("花", "か", "ka"), listOf("か"), null, onSend = {}, onDismiss = {}) } }
        val label = string(R.string.reading_right)
        val box = field(label).getBoundsInRoot()
        val words = rule.onNodeWithText(label, useUnmergedTree = true).getBoundsInRoot()
        assertTrue("label $words not inside its field $box", words.top >= box.top && words.bottom <= box.bottom && words.left >= box.left && words.right <= box.right)
        rule.assertLabelWhole(label)
    }
}
