package com.astrovm.crosstune

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
    private lateinit var scope: CoroutineScope
    private var known by mutableStateOf(false)
    private var formThere by mutableStateOf(true)
    private var childThere by mutableStateOf(true)
    private var askAtOnce = false
    private var pageHeight by mutableStateOf(200.dp)

    private fun setContent() {
        composeRule.setContent {
            scope = rememberCoroutineScope()
            val page = rememberScrollState()
            CompositionLocalProvider(LocalFormPage provides page.takeIf { known }) {
                Column(Modifier.height(pageHeight).fillMaxWidth().verticalScroll(page)) {
                    Spacer(Modifier.height(600.dp))
                    if (formThere) {
                        FormColumn(modifier = Modifier, verticalArrangement = Arrangement.Top) {
                            if (askAtOnce) LaunchedEffect(Unit) { requester.bringIntoView() }
                            if (childThere) Box(Modifier.bringIntoViewRequester(requester).size(40.dp).testTag("child"))
                            Spacer(Modifier.height(100.dp))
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

    private fun shown(tag: String) = runCatching { composeRule.onNodeWithTag(tag).assertIsDisplayed() }.isSuccess

    @Test
    fun withNoPageKnownOnlyWhatAsksIsShown() {
        setContent()
        ask()
        assertEquals("the child shown", true, shown("child"))
        assertEquals("the foot shown", false, shown("foot"))
    }

    @Test
    fun withThePageKnownTheFormsFootIsShownWithWhatAsksWhereTheyFit() {
        known = true
        setContent()
        ask()
        assertEquals("the child shown", true, shown("child"))
        assertEquals("the foot shown", true, shown("foot"))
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

    @Test
    fun aFormThatGoesWhileThePageScrollsToItEndsTheAsk() {
        known = true
        setContent()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            scope.launch { requester.bringIntoView() }
            formThere = false
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the child gone", false, shown("child"))
    }

    @Test
    fun aChildThatGoesWhileThePageScrollsToItLeavesTheWholeFormToShow() {
        known = true
        setContent()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            scope.launch { requester.bringIntoView() }
            childThere = false
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the foot shown", true, shown("foot"))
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
