package com.astrovm.crosstune

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalFocusManager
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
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
    private val formRequester = BringIntoViewRequester()
    private val outside = BringIntoViewRequester()
    private var padding by mutableStateOf(0.dp)
    private var bottomPadding by mutableStateOf(0.dp)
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
    private var withFormRequester by mutableStateOf(false)
    private var answersAlways by mutableStateOf(false)
    private var answering: AnswersAlwaysNode? = null
    private var below by mutableStateOf(100.dp)
    private var above by mutableStateOf(260.dp)
    private var header by mutableStateOf(0.dp)
    private var belowForm by mutableStateOf(600.dp)
    private var animated by mutableStateOf(false)
    private var keepChildSlot by mutableStateOf(false)
    private var onChildDispose: (() -> Unit)? = null
    private var withAltPage by mutableStateOf(false)
    private var useAltPage by mutableStateOf(false)
    private var scaleY by mutableStateOf(1f)
    private var shiftY by mutableStateOf(0f)
    private var topBar by mutableStateOf(0.dp)
    private lateinit var focusManager: FocusManager
    private lateinit var scrollState: ScrollState
    private lateinit var altScrollState: ScrollState

    private fun setContent() {
        composeRule.setContent {
            scope = rememberCoroutineScope()
            focusManager = LocalFocusManager.current
            val page = rememberScrollState()
            val altPage = rememberScrollState()
            scrollState = page
            altScrollState = altPage
            val formPage = if (!known) null else if (useAltPage) altPage else page
            if (withAltPage) Box(Modifier.height(pageHeight).verticalScroll(altPage)) { Spacer(Modifier.height(1000.dp)) }
            CompositionLocalProvider(LocalFormPage provides formPage) {
                Column {
                    if (topBar > 0.dp) Spacer(Modifier.height(topBar))
                    Column(Modifier.height(pageHeight).fillMaxWidth().verticalScroll(page)) {
                        Spacer(Modifier.height(300.dp))
                        Box(Modifier.bringIntoViewRequester(outside).size(40.dp).testTag("outside"))
                        Spacer(Modifier.height(above))
                        if (formThere) {
                            val form = @Composable {
                                FormColumn(
                                    modifier = Modifier
                                        .padding(top = padding, bottom = bottomPadding)
                                        .then(if (formAsks) Modifier.bringIntoViewRequester(requester) else Modifier)
                                        .then(if (withFormRequester) Modifier.bringIntoViewRequester(formRequester) else Modifier),
                                    verticalArrangement = Arrangement.spacedBy(gap)
                                ) {
                                    if (askAtOnce) LaunchedEffect(Unit) { requester.bringIntoView() }
                                    if (header > 0.dp) Spacer(Modifier.height(header))
                                    val asker = @Composable {
                                        if (labelled) {
                                            var text by remember { mutableStateOf("") }
                                            OutlinedTextField(text, { text = it }, label = { Text("Name") }, modifier = Modifier.testTag("child"))
                                        } else if (keepChildSlot) {
                                            // Separate recompose scope so removing the child detaches it without re-laying out FormColumn or clearing focus.
                                            ChildSlot({ childThere }, requester) { onChildDispose?.invoke() }
                                        } else if (childThere) {
                                            Box(
                                                Modifier
                                                    .focusable()
                                                    .bringIntoViewRequester(requester)
                                                    .then(if (answersAlways) AnswersAlways { answering = it } else Modifier)
                                                    .size(40.dp)
                                                    .testTag("child")
                                            )
                                        }
                                    }
                                    if (nested) Box(Modifier.padding(top = 20.dp)) { asker() } else asker()
                                    Spacer(Modifier.height(below))
                                    Box(Modifier.size(40.dp).testTag("foot"))
                                }
                            }
                            val wrapped = @Composable {
                                if (scaleY != 1f || shiftY != 0f) {
                                    Box(Modifier.graphicsLayer {
                                        this.scaleY = this@FormColumnTest.scaleY
                                        this.translationY = this@FormColumnTest.shiftY
                                    }) { form() }
                                } else {
                                    form()
                                }
                            }
                            if (animated) Column(Modifier.animateContentSize()) { wrapped() } else wrapped()
                        }
                        if (belowForm > 0.dp) Spacer(Modifier.height(belowForm))
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun ask() {
        composeRule.runOnIdle { scope.launch { requester.bringIntoView() } }
        composeRule.waitForIdle()
    }

    private fun focusAndAsk() {
        composeRule.onNodeWithTag("child").requestFocus()
        ask()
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
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, 100_000f)) }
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
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, 100_000f)) }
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
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, 100_000f)) }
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

    @Test
    fun growingTheFormAfterShrinkingKeepsTheFootInSight() {
        known = true
        header = 60.dp
        below = 60.dp
        setContent()
        focusAndAsk()
        assertEquals("the foot at the page's foot", 200f, bottom("foot").value, 0.5f)
        // Shrink the form, then grow it back while the child is still active.
        below = 20.dp
        composeRule.waitForIdle()
        below = 100.dp
        composeRule.waitForIdle()
        assertEquals("the foot back at the page's foot after growing", 200f, bottom("foot").value, 0.5f)
        assertEquals("the child still shown", true, shown("child"))
    }

    @Test
    fun growingContentBelowAFocusedTextFieldWithoutTypingKeepsTheFootInSight() {
        known = true
        labelled = true
        header = 60.dp
        below = 20.dp
        setContent()
        composeRule.onNodeWithTag("child").requestFocus()
        composeRule.waitForIdle()
        assertEquals("the foot at the page's foot before growth", 200f, bottom("foot").value, 0.5f)
        // Grow a sibling under the focused field without typing so BasicTextField emits no cursor bringIntoView.
        below = 60.dp
        composeRule.waitForIdle()
        assertEquals("the foot still at the page's foot after sibling growth", 200f, bottom("foot").value, 0.5f)
        assertEquals("the child still shown", true, shown("child"))
    }

    @Test
    fun growingAMultilineFieldWhileFocusedKeepsTheFootInSight() {
        known = true
        labelled = true
        header = 60.dp
        below = 40.dp
        setContent()
        composeRule.onNodeWithTag("child").requestFocus()
        composeRule.waitForIdle()
        assertEquals("the foot at the page's foot before newline", 200f, bottom("foot").value, 0.5f)
        composeRule.onNodeWithTag("child").performTextInput("a\nb")
        composeRule.waitForIdle()
        assertEquals("the foot still at the page's foot after newline", 200f, bottom("foot").value, 0.5f)
        // Push the foot below the page while keeping the form's top visible; awaitingFoot must already be cleared.
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after multiline growth settled", false, shown("foot"))
    }

    @Test
    fun growingTheFormAfterFocusLeavesDoesNotScrollThePageBack() {
        known = true
        labelled = true
        below = 40.dp
        setContent()
        composeRule.onNodeWithTag("child").requestFocus()
        composeRule.waitForIdle()
        composeRule.runOnIdle { focusManager.clearFocus() }
        composeRule.waitForIdle()
        // Scroll back to the top of the page, then grow the form while unfocused.
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        below = 80.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when unfocused", false, shown("foot"))
    }

    @Test
    fun anUnfocusedBringIntoViewDoesNotMakeLaterGrowthScrollThePageBack() {
        known = true
        below = 20.dp
        setContent()
        ask()
        // Grow while the form stays visible so footClipped() is true; without focus, active must stay null and not scroll.
        below = 80.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after an unfocused ask", false, shown("foot"))
    }

    @Test
    fun placingTheFormAtTheSameHeightDoesNotScrollThePageBack() {
        known = true
        below = 60.dp
        setContent()
        focusAndAsk()
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        // Move the form down without changing its height so onPlaced runs with equal height.
        above = 280.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when height did not grow", false, shown("foot"))
    }

    @Test
    fun growingTheFormBeyondThePageDoesNotScrollTheChildOutOfSight() {
        known = true
        header = 60.dp
        below = 60.dp
        setContent()
        focusAndAsk()
        val before = top("child")
        // Now the form is taller than the 200 dp page, so its foot does not fit with the child.
        below = 200.dp
        composeRule.waitForIdle()
        assertEquals("the child stayed where it was", before.value, top("child").value, 0.5f)
        assertEquals("the foot not scrolled in at the child's expense", false, shown("foot"))
    }

    @Test
    fun growingTheFormAfterTheActiveChildIsGoneDoesNotScroll() {
        known = true
        below = 60.dp
        setContent()
        focusAndAsk()
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        childThere = false
        below = 100.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after active child left", false, shown("foot"))
    }

    @Test
    fun aChildThatGoesWhileGrowthScrollsFinishesWithoutCrashingOrJumpingToFormTop() {
        known = true
        header = 60.dp
        keepChildSlot = true
        below = 20.dp
        setContent()
        composeRule.onNodeWithTag("focusSlot").requestFocus()
        ask()
        composeRule.mainClock.autoAdvance = false
        // Grow by 80 dp so child..foot (180 dp) fits the 200 dp page, while the whole form (240 dp) does not.
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 200f)
        childThere = false
        Snapshot.sendApplyNotifications()
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        // The scroll finishes to the child's initial foot rect, not null (whole form, which would leave the foot off screen).
        assertEquals("the foot at the page's foot", 200f, bottom("foot").value, 0.5f)
    }

    @Test
    fun shrinkingThePageWhileGrowthScrollsStopsWithoutScrollingTheChildOutOfSight() {
        known = true
        header = 40.dp
        pageHeight = 240.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        composeRule.mainClock.autoAdvance = false
        // Grow so child..foot (200 dp) fits the 240 dp page and starts scrolling; form top sits at +100 dp, child at 140..180 dp.
        below = 120.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 240f)
        // Shrink the page mid-scroll while footJob is active so foot(child) becomes null in footJob's boundsProvider.
        pageHeight = 160.dp
        Snapshot.sendApplyNotifications()
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        // boundsOf(child) scrolls child just into 120..160; null (whole form) would jump to 40..80, stale initial to 0..40.
        assertEquals("the child bottom aligned with the shrunken page", 160f, bottom("child").value, 0.5f)
        assertEquals("the child top stayed near 120 dp, not jumped to form or page top", 120f, top("child").value, 0.5f)
        assertEquals("the foot not scrolled in at the child's expense", false, shown("foot"))
        // Pending growth must also be cleared when the foot stopped fitting mid-scroll: restoring room and re-placing must not scroll the foot back in.
        composeRule.runOnIdle {
            pageHeight = 240.dp
            above = 280.dp
        }
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when the page grew back", false, shown("foot"))
    }

    @Test
    fun growthAlreadyReflectedInPageScrollLeavesNoPendingScrollWhenSpaceAboveGrowsLater() {
        known = true
        below = 20.dp
        setContent()
        focusAndAsk()
        // Form grows directly (no animated wrapper), so page.maxValue absorbs the full growth at once.
        below = 60.dp
        composeRule.waitForIdle()
        assertEquals("the foot at the page's foot", 200f, bottom("foot").value, 0.5f)
        // Push the foot below the page while keeping the form's top visible; awaitingFoot must already be cleared once unclipped.
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when space above grew later", false, shown("foot"))
    }

    @Test
    fun growingAFormInsideAnimatedContentSizeKeepsTheFootInSight() {
        known = true
        animated = true
        belowForm = 0.dp
        header = 60.dp
        below = 80.dp
        setContent()
        focusAndAsk()
        assertEquals("the foot at the page's foot before shrink", 200f, bottom("foot").value, 0.5f)
        // Shrink then grow inside animateContentSize at the bottom of the page so page.maxValue grows over later frames.
        below = 20.dp
        composeRule.waitForIdle()
        below = 80.dp
        composeRule.waitForIdle()
        assertEquals("the foot back at the page's foot after animated growth", 200f, bottom("foot").value, 0.5f)
        assertEquals("the child still shown", true, shown("child"))
        // Once the animation and scroll finish, scrolling away and growing space above must not hijack scroll back.
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after animated growth settled", false, shown("foot"))
    }

    @Test
    fun growingAFormOnAShortPageLeavesNoStuckGrowthWhenThePageLaterGrows() {
        known = true
        above = 0.dp
        belowForm = 0.dp
        pageHeight = 600.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        // Page has maxValue == 0 before and after growing, so maxDelta (0) < heightDelta (80 dp).
        below = 100.dp
        composeRule.waitForIdle()
        // Push the form below the 600 dp page so maxDelta > 0; no stuck growth may hijack scroll down to the foot.
        above = 500.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after short-page growth", false, shown("foot"))
    }

    @Test
    fun interruptingAShrinkAnimationWithGrowthLeavesNoStuckState() {
        known = true
        animated = true
        belowForm = 0.dp
        header = 60.dp
        below = 80.dp
        setContent()
        focusAndAsk()
        assertEquals("the foot at the page's foot", 200f, bottom("foot").value, 0.5f)
        composeRule.mainClock.autoAdvance = false
        // Start shrinking, stop halfway, then grow back to the full height so maxValue only grows by the partial shrink.
        below = 20.dp
        Snapshot.sendApplyNotifications()
        repeat(5) { composeRule.mainClock.advanceTimeByFrame() }
        below = 80.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot back at the page's foot", 200f, bottom("foot").value, 0.5f)
        // Scroll away and grow space above; no stuck pixel debt may pull the page back.
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after interrupted shrink", false, shown("foot"))
    }

    @Test
    fun growingAFormWhilePageShrinksConcurrentlyStillKeepsTheFootInSight() {
        known = true
        animated = true
        belowForm = 0.dp
        header = 40.dp
        pageHeight = 260.dp
        below = 80.dp
        setContent()
        focusAndAsk()
        below = 20.dp
        composeRule.waitForIdle()
        // Shrink the viewport (as an IME opening does, immediately growing page.maxValue) on the same frame the form grows.
        composeRule.runOnIdle {
            pageHeight = 200.dp
            below = 80.dp
        }
        composeRule.waitForIdle()
        assertEquals("the foot at the shrunken page's foot", 200f, bottom("foot").value, 0.5f)
        assertEquals("the child still shown", true, shown("child"))
    }

    @Test
    fun focusLeavingMidGrowthScrollCancelsAllGrowthScrolls() {
        known = true
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        composeRule.mainClock.autoAdvance = false
        // Launch two consecutive growth scrolls before clearing focus so an uncancelled first job would keep scrolling.
        below = 60.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { focusManager.clearFocus() }
        composeRule.mainClock.advanceTimeByFrame()
        val then = top("outside")
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        val now = top("outside")
        composeRule.mainClock.autoAdvance = true
        assertEquals("the page stayed where it was when focus left", then.value, now.value, 0.5f)
    }

    @Test
    fun changingThePageMidGrowthScrollCancelsTheScrollAndClearsPendingGrowth() {
        known = true
        withAltPage = true
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        // Pre-scroll altPage to at least page.value so switching pages does not look like scrolling up; only at(page) cancels footJob.
        composeRule.runOnIdle { scope.launch { altScrollState.scrollTo(altScrollState.maxValue) } }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 200f)
        // Swap to a different non-null ScrollState (not null) so foot(child) stays non-null unless at(page) cancels footJob.
        useAltPage = true
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        val then = top("outside")
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        val now = top("outside")
        composeRule.mainClock.autoAdvance = true
        assertEquals("the page stayed where it was when the page changed", then.value, now.value, 0.5f)
    }

    @Test
    fun shrinkingTheFormMidGrowthScrollCancelsTheScroll() {
        known = true
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 200f)
        // Shrink slightly (still below viewport) so heightDelta < 0 must cancel footJob rather than letting it keep scrolling.
        below = 80.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        val then = top("outside")
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        val now = top("outside")
        composeRule.mainClock.autoAdvance = true
        assertEquals("the page stayed where it was when the form shrank", then.value, now.value, 0.5f)
    }

    @Test
    fun scrollingUpDuringAnimatedGrowthStopsFollowingGrowth() {
        known = true
        animated = true
        belowForm = 0.dp
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        composeRule.mainClock.autoAdvance = false
        below = 80.dp
        Snapshot.sendApplyNotifications()
        repeat(2) { composeRule.mainClock.advanceTimeByFrame() }
        // Scroll slightly up so the form stays partially visible while its foot sits below the viewport.
        val upShift = with(composeRule.density) { 60.dp.toPx() }
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -upShift)) }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after the user scrolled up", false, shown("foot"))
    }

    @Test
    fun jumpingToTheTopDuringAnimatedGrowthStopsFollowingGrowth() {
        known = true
        animated = true
        belowForm = 0.dp
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        composeRule.mainClock.autoAdvance = false
        below = 80.dp
        Snapshot.sendApplyNotifications()
        repeat(2) { composeRule.mainClock.advanceTimeByFrame() }
        // Instant scrollTo while footJob is active completes before the next frame; keep the form partially visible so only away's resetGrowth stops it.
        val target = (scrollState.value - with(composeRule.density) { 60.dp.roundToPx() }).coerceAtLeast(0)
        composeRule.runOnIdle { scope.launch { scrollState.scrollTo(target) } }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after an instant jump up", false, shown("foot"))
    }

    @Test
    fun jumpingToTheTopBetweenAnimatedGrowthFramesStopsFollowingGrowth() {
        known = true
        animated = true
        header = 60.dp
        pageHeight = 280.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        // Scroll so growing by 40 dp stays inside the 280 dp page: footJob finishes immediately while animateContentSize still clips.
        composeRule.runOnIdle { scope.launch { scrollState.scrollBy(60f) } }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        below = 60.dp
        Snapshot.sendApplyNotifications()
        repeat(2) { composeRule.mainClock.advanceTimeByFrame() }
        // footJob is already done while awaitingFoot is true; jumping up (keeping the form partially visible) is caught by onPlaced's upward-jump check.
        val target = (scrollState.value - with(composeRule.density) { 160.dp.roundToPx() }).coerceAtLeast(0)
        composeRule.runOnIdle { scope.launch { scrollState.scrollTo(target) } }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after jumping up between animated frames", false, shown("foot"))
    }

    @Test
    fun shrinkingSpaceAboveDuringAnimatedGrowthStillKeepsTheFootInSight() {
        known = true
        animated = true
        belowForm = 0.dp
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        composeRule.mainClock.autoAdvance = false
        below = 80.dp
        Snapshot.sendApplyNotifications()
        repeat(2) { composeRule.mainClock.advanceTimeByFrame() }
        // Shrinking space above at the bottom of the page clamps page.value to the new maxValue, not a user scroll-up.
        above = 200.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot still reached the page's foot", 200f, bottom("foot").value, 0.5f)
    }

    @Test
    fun aNewChildAskMidGrowthScrollCancelsTheRunningGrowthScroll() {
        known = true
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 200f)
        // Start a child ask (which cancels the growth scroll) and cancel that child ask immediately; the old growth scroll must not resume.
        val childAsk = scope.launch { requester.bringIntoView() }
        composeRule.mainClock.advanceTimeByFrame()
        childAsk.cancel()
        composeRule.mainClock.advanceTimeByFrame()
        val then = top("outside")
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        val now = top("outside")
        composeRule.mainClock.autoAdvance = true
        assertEquals("the page stayed where it was after the child ask cancelled", then.value, now.value, 0.5f)
    }

    @Test
    fun animatedGrowthWithRoomBelowClearsPendingGrowthOnceTheWrapperUnclips() {
        known = true
        animated = true
        header = 60.dp
        pageHeight = 280.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        // Scroll so the form sits near the top of the 280 dp page; growing by 40 dp stays inside the page,
        // so footJob finishes immediately while animateContentSize still clips, and onPlaced clears awaitingFoot once unclipped.
        composeRule.runOnIdle { scope.launch { scrollState.scrollBy(60f) } }
        composeRule.waitForIdle()
        below = 60.dp
        composeRule.waitForIdle()
        assertEquals("the foot shown inside the page", true, shown("foot"))
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen once the wrapper unclipped", false, shown("foot"))
    }

    @Test
    fun cancellingAScrollingChildAskMidGrowthNeitherLaunchesACompetingFootScrollNorResurrectsIt() {
        known = true
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 200f)
        // Start a child ask (cancelling footJob while awaitingFoot is still true) and let it scroll enough frames to trigger onPlaced mid-scroll.
        val childAsk = scope.launch { requester.bringIntoView() }
        val beforeScroll = top("outside")
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        val midScroll = top("outside")
        assertEquals("the child ask scrolled the page", true, midScroll.value < beforeScroll.value - 1f)
        assertEquals("the foot is still below the page mid-scroll", true, bottom("foot").value > 200f)
        // Cancelling the child ask mid-scroll must not leave a competing footJob running.
        childAsk.cancel()
        composeRule.mainClock.advanceTimeByFrame()
        val afterCancel = top("outside")
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        val settled = top("outside")
        assertEquals("the page stayed where it was after the scrolling child ask cancelled", afterCancel.value, settled.value, 0.5f)
        // A later layout placement while the foot is still below the page must not resurrect the cancelled ask.
        above = 280.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot stayed below the page on a later placement", true, bottom("foot").value > 200f)
    }

    @Test
    fun shrinkingThePageWhileChildIsAlreadyInViewClearsPendingGrowthWithoutHijackingLater() {
        known = true
        header = 40.dp
        pageHeight = 240.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        // Scroll so the child sits at 60..100 dp (already well inside a 160 dp shrunken viewport).
        val shift = with(composeRule.density) { 80.dp.toPx() }
        composeRule.runOnIdle { scope.launch { scrollState.scrollBy(shift) } }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        // Grow so child..foot (220 dp) fits the 240 dp page and drops foot to 240..280 dp, launching footJob.
        below = 140.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 240f)
        assertEquals("the child is already inside the shrunken viewport", true, top("child").value >= 0f && bottom("child").value <= 160f)
        // Shrink the page so foot(child) becomes null inside footJob's boundsProvider while child needs 0 px scroll.
        val beforeShrinkScroll = scrollState.value
        pageHeight = 160.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the child stayed in view with 0 px scroll", beforeShrinkScroll, scrollState.value)
        // Grow the page back on the next frame; awaitingFoot must already be cleared by boundsProvider so showFoot does not hijack scroll.
        pageHeight = 240.dp
        above = 280.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when the page grew back", false, shown("foot"))
    }

    @Test
    fun growingAFormInsideAScaledAncestorClearsPendingGrowthOnceInSight() {
        known = true
        scaleY = 0.9f
        below = 20.dp
        setContent()
        focusAndAsk()
        // Grow inside a scaled ancestor (as in CardTypesPanel's Modifier.goingAway): once the scaled foot fits in sight,
        // footClipped() must compare against the transformed bottom, not unscaled positionInRoot().y + height.
        below = 60.dp
        composeRule.waitForIdle()
        assertEquals("the foot shown inside the page", true, shown("foot"))
        // Push the foot below the page while keeping the scaled form partially visible so footClipped() is true on re-placement.
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when space above grew later", false, shown("foot"))
    }

    @Test
    fun growingAFormScrolledCompletelyAboveATopBarDoesNotHijackScroll() {
        known = true
        topBar = 100.dp
        pageHeight = 200.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        // Scroll down past the form (content 600..700 dp) so it sits at root -20..+80 dp: completely above the 100 dp top bar
        // (boundsInRoot is empty with bottom == 0), while its unclipped bottom (+80 dp) is still positive.
        val scrollTarget = with(composeRule.density) { 720.dp.roundToPx() }
        composeRule.runOnIdle { scope.launch { scrollState.scrollTo(scrollTarget) } }
        composeRule.waitForIdle()
        assertEquals("the foot is clipped above the top bar", false, shown("foot"))
        assertEquals("the unclipped foot bottom is positive above the top bar", true, bottom("foot").value in 1f..99f)
        // Growing the form slightly (unclipped bottom +90 dp, still above the 100 dp top bar) must not hijack scroll back.
        below = 30.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed clipped above the top bar", false, shown("foot"))
        assertEquals("the page scroll stayed where it was", scrollTarget, scrollState.value)
    }

    @Test
    fun growingAFormAtTheSubPixelFootClipToleranceClearsPendingGrowth() {
        known = true
        shiftY = 0.5f
        below = 20.dp
        setContent()
        focusAndAsk()
        // At 0.5 px sub-pixel shift, boundsInRoot().bottom + 0.5f equals unclipped bottom (strict '<' treats it as unclipped).
        below = 60.dp
        composeRule.waitForIdle()
        assertEquals("the foot shown inside the page", true, shown("foot"))
        // Push the foot below the page while keeping the form partially visible so a stuck awaitingFoot would scroll it back.
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when space above grew later", false, shown("foot"))
    }

    @Test
    fun anAskFromTheFormItselfWhileFocusedKeepsTrackingTheActiveChildAcrossGrowth() {
        known = true
        withFormRequester = true
        header = 60.dp
        below = 60.dp
        setContent()
        focusAndAsk()
        assertEquals("the foot at the page's foot", 200f, bottom("foot").value, 0.5f)
        // Shrink, then have the form itself ask (as FormInView does when tall changes) before growing back.
        below = 20.dp
        composeRule.waitForIdle()
        composeRule.runOnIdle { scope.launch { formRequester.bringIntoView() } }
        composeRule.waitForIdle()
        below = 100.dp
        composeRule.waitForIdle()
        assertEquals("the foot back at the page's foot after form self-ask and growth", 200f, bottom("foot").value, 0.5f)
        assertEquals("the child still shown", true, shown("child"))
    }

    @Test
    fun cancellingAFormSelfAskMidAnimatedGrowthStillFollowsTheFoot() {
        known = true
        animated = true
        withFormRequester = true
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        assertEquals("the foot at the page's foot before growth", 200f, bottom("foot").value, 0.5f)
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 200f)
        // Start a form self-ask (cancelling footJob) and cancel it before the next frame so it hits bringIntoView's
        // CancellationException handler with inForm == false; awaitingFoot must stay true so animated growth still follows.
        val selfAsk = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val topPx = with(composeRule.density) { 60.dp.toPx() }
            val footPx = with(composeRule.density) { 240.dp.toPx() }
            formRequester.bringIntoView(Rect(0f, topPx, 10f, footPx))
        }
        assertEquals("the form self-ask suspended while scrolling", true, selfAsk.isActive)
        selfAsk.cancel()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot back at the page's foot after cancelling form self-ask", 200f, bottom("foot").value, 0.5f)
        assertEquals("the child still shown", true, shown("child"))
    }

    @Test
    fun cancellingAFormSelfAskMidNonAnimatedGrowthStillFollowsTheFootAndClearsPendingGrowth() {
        known = true
        animated = false
        withFormRequester = true
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        assertEquals("the foot at the page's foot before growth", 200f, bottom("foot").value, 0.5f)
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 200f)
        // Start a form self-ask (cancelling footJob) and cancel it mid-scroll during non-animated growth:
        // no further animateContentSize placements follow, so bringIntoView must resume followFoot itself.
        val selfAsk = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val topPx = with(composeRule.density) { 60.dp.toPx() }
            val footPx = with(composeRule.density) { 240.dp.toPx() }
            formRequester.bringIntoView(Rect(0f, topPx, 10f, footPx))
        }
        repeat(2) { composeRule.mainClock.advanceTimeByFrame() }
        assertEquals("the form self-ask is still active mid-scroll", true, selfAsk.isActive)
        assertEquals("the foot is still below the page mid-scroll", true, bottom("foot").value > 200f)
        selfAsk.cancel()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot back at the page's foot after cancelling form self-ask", 200f, bottom("foot").value, 0.5f)
        assertEquals("the child still shown", true, shown("child"))
        // Pending growth must be cleared once the foot reaches sight: later space above must not hijack scroll.
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when space above grew later", false, shown("foot"))
    }

    @Test
    fun aFormSelfAskInsideBottomPaddingDuringGrowthFinishesTheFootAndClearsPendingGrowth() {
        known = true
        withFormRequester = true
        bottomPadding = 8.dp
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        assertEquals("the foot above the 8 dp bottom padding before growth", 192f, bottom("foot").value, 0.5f)
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below its rested spot while growth scrolls", true, bottom("foot").value > 192f)
        // FormInView sits inside padding(bottom = 8.dp), so its self-ask stops 8 dp short of FormColumn's foot.
        // Hold its resume once scrolling starts (matching Android Choreographer running onPlaced before Handler
        // delivers the resumed continuation) so scrolling stays > 0 during the final onPlaced and drops to 0 afterward.
        val deferred = QueuedDispatcher()
        val selfAsk = scope.launch(deferred, start = CoroutineStart.UNDISPATCHED) {
            val topPx = with(composeRule.density) { 60.dp.toPx() }
            val innerFootPx = with(composeRule.density) { 240.dp.toPx() }
            formRequester.bringIntoView(Rect(0f, topPx, 10f, innerFootPx))
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the form self-ask suspended while scrolling", true, selfAsk.isActive)
        deferred.hold = true
        repeat(200) { if (!deferred.hasPending()) composeRule.mainClock.advanceTimeByFrame() }
        assertEquals("the form self-ask queued its completion", true, deferred.hasPending())
        // Advance one extra frame so the final layout/onPlaced runs while scrolling is still > 0, then release.
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { deferred.release() }
        assertEquals("the form self-ask completed after release", false, selfAsk.isActive)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot finished including the 8 dp bottom padding", 192f, bottom("foot").value, 0.5f)
        assertEquals("the child still shown", true, shown("child"))
        // Pending growth must not leak after the form self-ask finishes.
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when space above grew later", false, shown("foot"))
    }

    @Test
    fun completingAnAskWhenTheFormNoLongerFitsThePageClearsPendingGrowth() {
        known = true
        header = 40.dp
        pageHeight = 240.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        // Scroll so the child sits at 60..100 dp (already inside the 160 dp shrunken viewport).
        val shift = with(composeRule.density) { 80.dp.toPx() }
        composeRule.runOnIdle { scope.launch { scrollState.scrollBy(shift) } }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        // Grow so child..foot (220 dp) fits the 240 dp page and starts growth tracking.
        below = 140.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 240f)
        // Start a child ask (cancelling footJob while awaitingFoot is true), then shrink the page while scrolling > 0
        // so foot(child) becomes null and the ask completes after the final onPlaced pass.
        val deferred = QueuedDispatcher()
        val childAsk = scope.launch(deferred, start = CoroutineStart.UNDISPATCHED) { requester.bringIntoView() }
        assertEquals("the child ask suspended while scrolling", true, childAsk.isActive)
        deferred.hold = true
        pageHeight = 160.dp
        Snapshot.sendApplyNotifications()
        repeat(200) { if (!deferred.hasPending()) composeRule.mainClock.advanceTimeByFrame() }
        assertEquals("the child ask queued its completion", true, deferred.hasPending())
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { deferred.release() }
        assertEquals("the child ask completed after release", false, childAsk.isActive)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen while the form is too tall", false, shown("foot"))
        // Restoring room and re-placing must not hijack scroll from a leaked awaitingFoot.
        composeRule.runOnIdle {
            pageHeight = 240.dp
            above = 280.dp
        }
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when the page grew back", false, shown("foot"))
    }

    @Test
    fun cancellingAFormSelfAskImmediatelyDuringNonAnimatedGrowthStillFollowsTheFoot() {
        known = true
        animated = false
        withFormRequester = true
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        assertEquals("the foot at the page's foot before growth", 200f, bottom("foot").value, 0.5f)
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 200f)
        // Cancel the form self-ask immediately after it cancels footJob (before footJob unwinds on the dispatcher):
        // footJob is already null/inactive, so resumeFoot must relaunch followFoot at once.
        val selfAsk = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val topPx = with(composeRule.density) { 60.dp.toPx() }
            val footPx = with(composeRule.density) { 240.dp.toPx() }
            formRequester.bringIntoView(Rect(0f, topPx, 10f, footPx))
        }
        assertEquals("the form self-ask suspended while scrolling", true, selfAsk.isActive)
        selfAsk.cancel()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot back at the page's foot after immediate cancel", 200f, bottom("foot").value, 0.5f)
        assertEquals("the child still shown", true, shown("child"))
    }

    @Test
    fun scrollingUpDuringAFormSelfAskStopsFollowingGrowth() {
        known = true
        withFormRequester = true
        header = 60.dp
        below = 20.dp
        setContent()
        focusAndAsk()
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        val deferred = QueuedDispatcher()
        val selfAsk = scope.launch(deferred, start = CoroutineStart.UNDISPATCHED) {
            val topPx = with(composeRule.density) { 60.dp.toPx() }
            val footPx = with(composeRule.density) { 240.dp.toPx() }
            formRequester.bringIntoView(Rect(0f, topPx, 10f, footPx))
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the form self-ask is active mid-scroll", true, selfAsk.isActive)
        deferred.hold = true
        // A user scroll interrupts the page and holds scrollInProgress with 0 px moved (so no onPlaced runs):
        // BringIntoViewResponderNode returns normally, and resumeFoot must see scrolledAway and resetGrowth.
        val userHold = CompletableDeferred<Unit>()
        scope.launch { scrollState.scroll(MutatePriority.UserInput) { userHold.await() } }
        repeat(10) { if (!deferred.hasPending()) composeRule.mainClock.advanceTimeByFrame() }
        assertEquals("the user scroll is in progress", true, scrollState.isScrollInProgress)
        assertEquals("the form self-ask queued its completion", true, deferred.hasPending())
        composeRule.runOnIdle { deferred.release() }
        assertEquals("the form self-ask completed after release", false, selfAsk.isActive)
        userHold.complete(Unit)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after user scroll interrupted form self-ask", false, shown("foot"))
        above = 320.dp
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen when space above grew later", false, shown("foot"))
    }

    @Test
    fun aChildDetachingDuringAFormSelfAskClearsPendingGrowth() {
        known = true
        keepChildSlot = true
        withFormRequester = true
        header = 60.dp
        below = 20.dp
        setContent()
        composeRule.onNodeWithTag("focusSlot").requestFocus()
        ask()
        composeRule.mainClock.autoAdvance = false
        below = 100.dp
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the foot dropped below the page while growth scrolls", true, bottom("foot").value > 200f)
        val selfAsk = scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            val topPx = with(composeRule.density) { 60.dp.toPx() }
            val footPx = with(composeRule.density) { 240.dp.toPx() }
            formRequester.bringIntoView(Rect(0f, topPx, 10f, footPx))
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the form self-ask is active mid-scroll", true, selfAsk.isActive)
        // Cancel selfAsk in the child's onDispose (during composition apply, after the child detaches and before
        // measure/onPlaced runs) so resumeFoot sees awaitingFoot == true with activeChild == null.
        onChildDispose = { selfAsk.cancel() }
        childThere = false
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot stayed off screen after active child detached", false, shown("foot"))
    }

    @Test
    fun cancellingAFormSelfAskWithoutGrowthDoesNotScrollTheFoot() {
        known = true
        withFormRequester = true
        header = 60.dp
        below = 100.dp
        setContent()
        composeRule.mainClock.autoAdvance = false
        // Form is off screen with no pending growth (awaitingFoot == false): cancelling a form self-ask leaves the page put.
        val selfAsk = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val topPx = with(composeRule.density) { 60.dp.toPx() }
            val footPx = with(composeRule.density) { 240.dp.toPx() }
            formRequester.bringIntoView(Rect(0f, topPx, 10f, footPx))
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals("the form self-ask is active mid-scroll", true, selfAsk.isActive)
        selfAsk.cancel()
        composeRule.mainClock.advanceTimeByFrame()
        val then = top("outside")
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        val now = top("outside")
        composeRule.mainClock.autoAdvance = true
        assertEquals("the page stayed put when cancelling a form self-ask without growth", then.value, now.value, 0.5f)
    }
}

@Composable
private fun ChildSlot(present: () -> Boolean, requester: BringIntoViewRequester, onDispose: () -> Unit) {
    // Fixed constraints on the inner Box make it a relayout boundary so detaching the child does not re-place FormColumn.
    Box(Modifier.size(40.dp).focusable().testTag("focusSlot"), propagateMinConstraints = true) {
        Box(Modifier.fillMaxSize()) {
            if (present()) {
                DisposableEffect(Unit) { onDispose(onDispose) }
                Box(Modifier.bringIntoViewRequester(requester).size(40.dp).testTag("child"))
            }
        }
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

/** Queues coroutine resumes while [hold] is true, matching Choreographer running layout/onPlaced before Handler delivers them. */
private class QueuedDispatcher : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()
    var hold = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (hold) queue.addLast(block) else block.run()
    }

    fun hasPending() = queue.isNotEmpty()

    fun release() {
        hold = false
        while (queue.isNotEmpty()) queue.removeFirst().run()
    }
}
