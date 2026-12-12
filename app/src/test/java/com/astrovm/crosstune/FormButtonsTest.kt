package com.astrovm.crosstune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.runBlocking
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A form's buttons, given another word, other actions or another place while they're on screen, show and do the new ones. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FormButtonsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val cancel = ApplicationProvider.getApplicationContext<Context>().getString(R.string.cancel_button)

    private fun button(text: String) = composeRule.onNode(hasText(text) and hasClickAction())

    @Test
    fun whatTheyreGivenChangedWhileShownIsWhatTheyShowAndDo() {
        var step by mutableIntStateOf(0)
        val done = mutableListOf<String>()
        composeRule.setContent {
            CrosstuneTheme {
                FormButtons(
                    icon = R.drawable.ic_add,
                    label = if (step < 1) "Add" else "Save",
                    onClick = if (step < 2) { { done += "added" } } else { { done += "saved" } },
                    onCancel = if (step < 3) { { done += "cancelled" } } else { { done += "left" } },
                    modifier = Modifier.testTag(if (step < 4) "buttons" else "buttons again")
                )
            }
        }
        button("Add").performClick()
        button(cancel).performClick()
        step = 1
        button("Add").assertDoesNotExist()
        button("Save").performClick()
        step = 2
        button("Save").performClick()
        step = 3
        button(cancel).performClick()
        step = 4
        composeRule.onNodeWithTag("buttons again").assertExists()
        assertEquals(listOf("added", "cancelled", "added", "saved", "left"), done)
    }

    @Test
    fun aFormGivenOtherFieldsWhileShownShowsThem() {
        var step by mutableIntStateOf(0)
        val one: @Composable FormInView.() -> Unit = { Text("one") }
        val two: @Composable FormInView.() -> Unit = { Text("two") }
        composeRule.setContent { CrosstuneTheme { Form(if (step < 1) one else two) } }
        composeRule.onNode(hasText("one")).assertExists()
        step = 1
        composeRule.onNode(hasText("one")).assertDoesNotExist()
        composeRule.onNode(hasText("two")).assertExists()
    }

    @Test
    fun withTwoErrorsTheFormShowsFromTheFirstFieldWithOne() {
        var wrong by mutableStateOf(listOf<Int>())
        val page = ScrollState(0)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Column(Modifier.height(300.dp).verticalScroll(page)) {
                    Spacer(Modifier.height(500.dp))
                    Form {
                        for (place in 0..1) {
                            Box(Modifier.testTag("field $place").height(100.dp).fillMaxWidth().field(place))
                            if (place in wrong) Box(Modifier.height(20.dp).problem(place))
                        }
                        Box(Modifier.height(50.dp))
                    }
                    Spacer(Modifier.height(500.dp))
                }
            }
        }
        // The second field's error first, then the first's: the form shows from the first field, the one over the other.
        wrong = listOf(1)
        composeRule.waitForIdle()
        composeRule.runOnIdle { runBlocking { page.scrollTo(page.maxValue) } }
        wrong = listOf(0, 1)
        composeRule.waitForIdle()
        val first = composeRule.onNodeWithTag("field 0").getUnclippedBoundsInRoot()
        assertTrue("the first field at $first, off the page's top", first.top >= 0.dp)
    }

    @Test
    @Config(qualifiers = "de", fontScale = 2f)
    fun anIconOverItsWordIsInTheMiddleOfItsButton() {
        // As wide as a form at 200 dp: "Hinzufügen" at the biggest font doesn't fit beside the icon.
        composeRule.setContent { CrosstuneTheme { Box(Modifier.width(128.dp)) { FormButtons(R.drawable.ic_add, "Hinzufügen", onClick = {}, onCancel = {}) } } }
        val button = composeRule.onNode(hasText("Hinzufügen") and hasClickAction()).getUnclippedBoundsInRoot()
        val icon = composeRule.onNodeWithTag(FORM_BUTTON_ICON_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val word = composeRule.onNode(hasText("Hinzufügen") and !hasClickAction(), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("the icon at $icon, over the word at $word", icon.bottom <= word.top)
        val px = with(composeRule.density) { ((icon.left + icon.right) / 2 - (button.left + button.right) / 2).toPx() }
        assertEquals("the icon's middle from its button's at $icon in $button, in px", 0f, px, 1f)
    }

    @Test
    @Config(qualifiers = "ja", fontScale = 2f)
    fun aWordThatFitsOnlyWithoutItsIconBesideItKeepsWholeUnderIt() {
        lateinit var measurer: TextMeasurer
        lateinit var style: TextStyle
        var width by mutableStateOf<Dp?>(null)
        composeRule.setContent {
            CrosstuneTheme {
                measurer = rememberTextMeasurer()
                style = MaterialTheme.typography.labelLarge
                width?.let { Box(Modifier.width(it)) { FormButtons(R.drawable.ic_add, "追加", onClick = {}, onCancel = {}) } }
            }
        }
        val wide = with(composeRule.density) { measurer.measure("追加", style).size.width.toDp() }
        // Room for the word, 8 to spare, and the button's edges, 20 on each side, but not for the icon and its gap, 18 and 8, beside it.
        width = wide + 20.dp + 20.dp + 8.dp
        composeRule.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        check(composeRule.onNode(hasText("追加"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
        assertEquals("追加's lines in a ${width} button", 1, layouts.single().lineCount)
    }
}
