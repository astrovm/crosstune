package com.astrovm.crosstune

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A form far down a page 200 dp tall, 100 dp of it asked for from its top, with its foot, 100 dp under that, only
 * to show along with it where the page is known to the form.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h700dp")
class FormColumnTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val requester = BringIntoViewRequester()
    private val outside = BringIntoViewRequester()
    private var padding by mutableStateOf(0.dp)
    private var gap by mutableStateOf(0.dp)
    private lateinit var scope: CoroutineScope
    private var known by mutableStateOf(false)
    private var formThere by mutableStateOf(true)
    private var childThere by mutableStateOf(true)
    private var askAtOnce = false
    private var pageHeight by mutableStateOf(200.dp)
    private var labelled by mutableStateOf(false)
    private var nested by mutableStateOf(false)
    private var formAsks by mutableStateOf(false)
    private var answersAlways by mutableStateOf(false)
    private var answering: AnswersAlwaysNode? = null
    private var below by mutableStateOf(100.dp)

    private fun setContent() {
        composeRule.setContent {
            scope = rememberCoroutineScope()
            val page = rememberScrollState()
            CompositionLocalProvider(LocalFormPage provides page.takeIf { known }) {
                Column(Modifier.height(pageHeight).fillMaxWidth().verticalScroll(page)) {
                    Spacer(Modifier.height(300.dp))
                    Box(Modifier.bringIntoViewRequester(outside).size(40.dp).testTag("outside"))
                    Spacer(Modifier.height(260.dp))
                    if (formThere) {
                        FormColumn(modifier = Modifier.padding(top = padding).then(if (formAsks) Modifier.bringIntoViewRequester(requester) else Modifier), verticalArrangement = Arrangement.spacedBy(gap)) {
                            if (askAtOnce) LaunchedEffect(Unit) { requester.bringIntoView() }
                            val asker = @Composable {
                                if (labelled) {
                                    var text by remember { mutableStateOf("") }
                                    OutlinedTextField(text, { text = it }, label = { Text("Name") }, modifier = Modifier.testTag("child"))
                                } else if (childThere) Box(Modifier.bringIntoViewRequester(requester).then(if (answersAlways) AnswersAlways { answering = it } else Modifier).size(40.dp).testTag("child"))
                            }
                            if (nested) Box(Modifier.padding(top = 20.dp)) { asker() } else asker()
                            Spacer(Modifier.height(below))
                            Box(Modifier.size(40.dp).testTag("foot"))
                        }
                    }
                    Spacer(Modifier.height(600.dp))
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun ask() {
        composeRule.runOnIdle { scope.launch { requester.bringIntoView() } }
        composeRule.waitForIdle()
    }

    private fun top(tag: String) = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot().top

    private fun bottom(tag: String) = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot().bottom

    private fun shown(tag: String) = runCatching { composeRule.onNodeWithTag(tag).assertIsDisplayed() }.isSuccess

    @Test
    fun withNoPageKnownOnlyWhatAsksIsShown() {
        setContent()
        ask()
        assertEquals("the child shown", true, shown("child"))
        assertEquals("the foot shown", false, shown("foot"))
        assertEquals("the child's foot at the page's", 200f, bottom("child").value, 0.5f)
    }

    @Test
    fun withThePageKnownTheFormsFootIsShownWithWhatAsksWhereTheyFit() {
        known = true
        setContent()
        ask()
        assertEquals("the child shown", true, shown("child"))
        assertEquals("the foot shown", true, shown("foot"))
        assertEquals("the form's foot at the page's", 200f, bottom("foot").value, 0.5f)
    }

    @Test
    fun whereTheFootDoesNotFitThePageOnlyWhatAskedIsShownAtItsEdge() {
        known = true
        pageHeight = 100.dp
        setContent()
        ask()
        assertEquals("the child's foot at the page's", 100f, bottom("child").value, 0.5f)
        assertEquals("the foot shown", false, shown("foot"))
    }

    @Test
    fun anAskFromOutsideTheFormIsPassedUpAsItIs() {
        known = true
        setContent()
        composeRule.runOnIdle { scope.launch { outside.bringIntoView() } }
        composeRule.waitForIdle()
        assertEquals("the outside box's foot at the page's", 200f, bottom("outside").value, 0.5f)
        assertEquals("the child shown", false, shown("child"))
    }

    @Test
    fun theFormFollowsItsModifierAndItsArrangementEachChangedAlone() {
        setContent()
        val start = top("foot")
        padding = 10.dp
        composeRule.waitForIdle()
        assertEquals("the foot down by the padding", start.value + 10f, top("foot").value, 0.5f)
        gap = 7.dp
        composeRule.waitForIdle()
        // The arrangement spaces the child, the 100 dp and the foot: 2 gaps.
        assertEquals("the foot down by the gaps too", start.value + 10f + 14f, top("foot").value, 0.5f)
    }

    @Test
    fun theFormTakesTheNewPageWhenItChanges() {
        setContent()
        ask()
        assertEquals("the foot shown with no page known", false, shown("foot"))
        known = true
        composeRule.waitForIdle()
        ask()
        assertEquals("the foot shown with the page known", true, shown("foot"))
    }

    /** The page one frame into the scroll to the form, then [frames] more after the form [goes], as where the box beside the form is. */
    private fun scrollingToTheForm(goes: Boolean, frames: Int): Pair<Dp, Dp> {
        known = true
        setContent()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { scope.launch { requester.bringIntoView() } }
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot not shown yet, the page on its way", false, shown("foot"))
        composeRule.runOnIdle { formThere = !goes }
        composeRule.mainClock.advanceTimeByFrame()
        val then = top("outside")
        repeat(frames) { composeRule.mainClock.advanceTimeByFrame() }
        val now = top("outside")
        composeRule.mainClock.autoAdvance = true
        return then to now
    }

    @Test
    fun aFormThatGoesWhileThePageScrollsToItEndsTheAskAndThePageStaysWhereItIs() {
        val (then, now) = scrollingToTheForm(goes = true, frames = 10)
        assertEquals("the page where it was when the form went", then.value, now.value, 0.5f)
    }

    @Test
    fun aFormThatStaysWhileThePageScrollsToItKeepsScrollingAfterTheSameFrames() {
        val (then, now) = scrollingToTheForm(goes = false, frames = 10)
        assertEquals("the page still on its way", true, then.value - now.value > 5f)
    }

    @Test
    fun aChildThatGoesWhileThePageScrollsToItLeavesThePageToFinishWhatItAskedNotTheWholeForm() {
        known = true
        // Too short for the form's foot, so the child is what's asked for: its foot at the page's, not the form's top there.
        pageHeight = 100.dp
        setContent()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { scope.launch { requester.bringIntoView() } }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { childThere = false }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        // The form's top 60 dp down the page, with the child's foot at its foot, so its 100 dp spacer and foot under it, the foot from 160 dp.
        assertEquals("the foot where the child's foot at the page's puts it", 160f, top("foot").value, 0.5f)
    }

    @Test
    fun anAskBeforeWhatAsksIsLaidOutEndsQuietlyAndTheNextOneIsAnswered() {
        known = true
        askAtOnce = true
        setContent()
        ask()
        assertEquals("the foot shown", true, shown("foot"))
    }

    @Test
    fun theFormsFootIsAskedForFromTheTopOfWhatAskedNotFromItsLine() {
        known = true
        setContent()
        // The form far over the page, and only a line of the child asked for, 20 dp down it.
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { scope.launch { requester.bringIntoView(Rect(0f, 20f, 10f, 30f)) } }
        composeRule.waitForIdle()
        assertEquals("the child's top at the page's", 0f, composeRule.onNodeWithTag("child").getUnclippedBoundsInRoot().top.value, 0.5f)
    }

    @Test
    fun aFieldsLabelAboveItsBoxIsShownWithTheFieldNotLeftOverThePageTop() {
        known = true
        labelled = true
        // The field, 60 dp and a foot of 40 dp under it, fit in the page together.
        below = 60.dp
        setContent()
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        composeRule.waitForIdle()
        assertEquals("the field over the page", true, top("child").value < 0f)
        composeRule.onNodeWithTag("child").requestFocus()
        composeRule.onNodeWithTag("child").performTextInput("x")
        composeRule.waitForIdle()
        assertEquals("the field top ${top("child")} of the page, label and all, at the page top", true, top("child").value >= -0.5f)
        assertEquals("the foot shown", true, shown("foot"))
    }

    @Test
    fun aChildInsideAPartOfTheFormAsksFromTheTopOfThatPartWithItsPadding() {
        known = true
        nested = true
        // The padding, the child, 100 dp and the foot: 200 dp, the page's height.
        setContent()
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        composeRule.waitForIdle()
        ask()
        assertEquals("the form's top, with its padding over the child, at the page's", 20f, top("child").value, 0.5f)
        assertEquals("the foot shown", true, shown("foot"))
    }

    @Test
    fun aFormThatAsksForItselfIsShownAsItIsNotLookedForInAPartOfItself() {
        known = true
        formAsks = true
        setContent()
        ask()
        assertEquals("the foot shown", true, shown("foot"))
    }

    @Test
    fun aChildThatGoesLeavesNoRectangleOfItsOwnSpaceToReadThoughItsAskerStillAnswers() {
        known = true
        answersAlways = true
        pageHeight = 100.dp
        setContent()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { scope.launch { checkNotNull(answering).ask() } }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { childThere = false }
        repeat(5) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
    }

    @Test
    fun theFormsFootIsShownWithWhatAskedWhereItFitsThePageToTheDp() {
        known = true
        // The child at the form's top, to its foot: 40, 100 and 40 dp.
        pageHeight = 180.dp
        setContent()
        ask()
        assertEquals("the foot shown", true, shown("foot"))
        assertEquals("the child shown", true, shown("child"))
    }
}

/** Something in a form that asks for the same rectangle for as long as it is asked, though it has gone itself. */
private class AnswersAlways(private val onNode: (AnswersAlwaysNode) -> Unit) : ModifierNodeElement<AnswersAlwaysNode>() {
    override fun create() = AnswersAlwaysNode().also(onNode)

    override fun update(node: AnswersAlwaysNode) {
        onNode(node)
    }

    override fun hashCode() = System.identityHashCode(this)

    override fun equals(other: Any?) = this === other
}

private class AnswersAlwaysNode : Modifier.Node() {
    suspend fun ask() = bringIntoView { Rect(0f, 0f, 10f, 10f) }
}
