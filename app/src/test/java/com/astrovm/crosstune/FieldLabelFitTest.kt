package com.astrovm.crosstune

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpRect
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
 * A text field's floating label sits on its top edge, half above it. In a narrow window at the biggest
 * font it needs more than one line, and the half above grew over the row over the field. The label is
 * whole: in the field where it fits on one line, and where it doesn't, over the field.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w200dp-h891dp-xxhdpi", fontScale = 2f)
class FieldLabelFitTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private var page by mutableStateOf<String?>(null)

    private fun show(state: UiState, openSource: String) {
        page = openSource
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(), onBack = {}, openSource = page, onOpenSource = { page = it }) } }
        composeRule.waitForIdle()
    }

    private fun SemanticsNodeInteraction.bounds(): DpRect = getBoundsInRoot()

    /**
     * The label is whole, on its field's top edge or over the field, not past the field's sides, and under
     * [above], whatever is over the field. The page is scrolled to the field first and not again, so what is
     * measured is measured in one place.
     */
    private fun labelStaysInItsField(label: String, above: SemanticsNodeInteraction, field: SemanticsNodeInteraction = composeRule.onNode(hasSetTextAction() and hasText(label)), scroll: Boolean = true) {
        if (scroll) field.performScrollTo()
        val box = field.bounds()
        val over = above.bounds()
        val words = composeRule.onNodeWithText(label, useUnmergedTree = true).bounds()
        assertTrue("label $words over $over, field $box", words.top >= over.bottom)
        val middle = (words.top + words.bottom) / 2
        assertTrue("label $words neither on the top edge of its field $box nor over it", (middle >= box.top && words.bottom <= box.bottom) || words.bottom <= box.top)
        assertTrue("label $words past the sides of its field $box", words.left >= box.left && words.right <= box.right)
        composeRule.assertLabelWhole(label)
    }

    private fun siteForm() {
        val frontend = Frontend.INVIDIOUS
        show(
            UiState(
                destinations = MusicService.entries.map(Destination::Service) + Destination.Alternative(frontend, frontend.defaultInstance),
                // Where YouTube's links go is where its frontends' go too: the row over the field says "(Spotify)".
                rules = mapOf(MusicService.YOUTUBE to Destination.Service(MusicService.SPOTIFY))
            ),
            openSource = Destination.FRONTEND_PREFIX + frontend.name
        )
        composeRule.onNodeWithText(string(R.string.frontend_site_on, frontend.defaultInstance.orEmpty().removePrefix("https://"))).performClick()
        composeRule.waitForIdle()
        val opens = string(R.string.rule_opens_in, string(R.string.rule_default, string(MusicService.SPOTIFY.labelRes)))
        val rule = composeRule.onNodeWithText(opens, useUnmergedTree = true)
        labelStaysInItsField(string(R.string.frontend_address_title, frontend.label), rule)
    }

    @Test
    fun aFrontendsAddressKeepsItsLabelInItsFieldAtTheBiggestFontOnANarrowWindow() = siteForm()

    @Test
    @Config(qualifiers = "es-w200dp-h891dp-xxhdpi")
    fun aFrontendsAddressKeepsItsLabelInItsFieldInSpanish() = siteForm()

    private fun customForm() {
        show(
            UiState(destinations = listOf(Destination.Custom("mine", "Mine", "https://example.com/?q={query}"))),
            openSource = "sources"
        )
        composeRule.onNodeWithText(string(R.string.add_custom_destination_button)).performScrollTo().performClick()
        composeRule.waitForIdle()
        val fields = composeRule.onAllNodes(hasSetTextAction())
        labelStaysInItsField(string(R.string.custom_name_label), composeRule.onNodeWithText("Mine", useUnmergedTree = true), fields[0])
        // The second field's label sits over the first field's bottom edge.
        labelStaysInItsField(string(R.string.custom_template_label), fields[0], fields[1])
    }

    @Test
    fun theFieldsOfAnAppAddedByHandKeepTheirLabelsInTheirFields() = customForm()

    // The biggest font there is, where a line of the label is the tallest.
    @Test
    @Config(fontScale = 3.2f)
    fun theFieldsOfAnAppAddedByHandKeepTheirLabelsInTheirFieldsAtTheBiggestFontAndroidHas() = customForm()

    @Test
    @Config(qualifiers = "pl-w200dp-h891dp-xxhdpi")
    fun theFieldsOfAnAppAddedByHandKeepTheirLabelsInTheirFieldsInPolish() = customForm()

    /** Typed in, which keeps the cursor blinking, so the clock is moved by hand from here. */
    private fun typedIn(field: SemanticsNodeInteraction) {
        composeRule.mainClock.autoAdvance = false
        field.performClick()
        field.performTextInput("words")
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
    }

    @Test
    fun aNameWithWordsInItAndTheFocusKeepsItsLabelInItsField() {
        show(
            UiState(destinations = listOf(Destination.Custom("mine", "Mine", "https://example.com/?q={query}"))),
            openSource = "sources"
        )
        composeRule.onNodeWithText(string(R.string.add_custom_destination_button)).performScrollTo().performClick()
        composeRule.waitForIdle()
        val name = composeRule.onAllNodes(hasSetTextAction())[0]
        name.performScrollTo()
        typedIn(name)
        labelStaysInItsField(string(R.string.custom_name_label), composeRule.onNodeWithText("Mine", useUnmergedTree = true), name, scroll = false)
    }

    @Test
    fun aDialogFieldKeepsItsLabelUnderTheWordsAboveIt() {
        composeRule.setContent { CrosstuneTheme { WrongReadingDialog(Word("花", "か", "ka"), listOf("か"), null, onSend = {}, onDismiss = {}) } }
        val label = string(R.string.reading_right)
        val words = composeRule.onNodeWithTag(WRONG_READING_TAG)
        labelStaysInItsField(label, words, scroll = false)
        typedIn(composeRule.onNode(hasSetTextAction() and hasText(label)))
        labelStaysInItsField(label, words, scroll = false)
    }
}
