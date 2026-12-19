package com.astrovm.crosstune

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w320dp-h180dp", fontScale = 2f)
class LicensePageTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var back: OnBackPressedDispatcher
    private var page by mutableStateOf<String?>(LICENSES_PAGE)

    private var height by mutableStateOf<Dp?>(null)

    private fun show() {
        val cache = LicenseCache()
        cache.words("en")
        Notices.all.take(3).forEach(cache::make)
        compose.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            LocalInputModeManager.current.requestInputMode(InputMode.Keyboard)
            Box(height?.let { Modifier.height(it) } ?: Modifier) {
                CrosstuneTheme {
                    SettingsScreen(UiState(phone = Phone.TV), ScreenActions(), onBack = {}, openSource = page, onOpenSource = { page = it }, licenseCache = cache)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun press(key: Key) {
        compose.onNode(isFocused()).performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    private fun row(name: String) = compose.onNode(hasText(name) and hasClickAction())
    private fun list() = compose.onNode(hasScrollToNodeAction())

    /** A work with a long note can be taller than the whole TV. Read it without skipping any of it. */
    private fun read(row: SemanticsNodeInteraction) {
        val window = list().fetchSemanticsNode().boundsInRoot
        var node = row.assertIsFocused().fetchSemanticsNode()
        assertTrue("Starts at ${node.positionInRoot} in $window", node.positionInRoot.y >= window.top)
        assertEquals("Row ${node.size} at ${node.boundsInRoot}", minOf(window.height, node.size.height.toFloat()), node.boundsInRoot.height, 0.5f)
        while (node.positionInRoot.y + node.size.height > window.bottom) {
            val before = node.positionInRoot.y
            press(Key.DirectionDown)
            node = row.assertIsFocused().fetchSemanticsNode()
            val moved = before - node.positionInRoot.y
            assertTrue("Moved $moved in $window", moved > 0f && moved < window.height)
        }
        assertEquals("Last lines at ${node.boundsInRoot}", node.positionInRoot.y + node.size.height, node.boundsInRoot.bottom, 0.5f)
    }

    @Test
    fun onAShortTvTheRemoteCanReadEveryWork() {
        show()
        val window = list().fetchSemanticsNode().boundsInRoot
        val first = row("JMdict").assertIsFocused().fetchSemanticsNode()
        assertEquals("List $window, first work ${first.size} at ${first.boundsInRoot}", 180f, window.height, 0.5f)
        Notices.all.forEachIndexed { index, notice ->
            if (index > 0) press(Key.DirectionDown)
            read(row(notice.name))
        }
    }

    @Test
    fun aKeyForARowThatHasLeftTheScreenDoesNotScrollTheList() {
        assertEquals(0, LazyListState().licenseStep("work:JMdict", Key.DirectionDown))
    }

    @Test
    fun upReadsThePreviousLinesThenBringsTheBarBack() {
        show()
        val work = row("JMdict")
        val button = compose.onNodeWithContentDescription("Back")
        val top = work.assertIsFocused().fetchSemanticsNode().positionInRoot.y
        button.assertIsNotDisplayed()
        press(Key.DirectionDown)
        assertEquals(top - 90f, work.assertIsFocused().fetchSemanticsNode().positionInRoot.y, 0.5f)
        press(Key.DirectionUp)
        assertEquals(top, work.assertIsFocused().fetchSemanticsNode().positionInRoot.y, 0.5f)
        press(Key.DirectionUp)
        button.assertIsFocused().assertIsDisplayed()
        press(Key.DirectionDown)
        work.assertIsFocused()
        button.assertIsNotDisplayed()
    }

    @Test
    fun backInsideALicenceReturnsToTheWorkAndItCanBeOpenedAgain() {
        show()
        repeat(2) {
            openJmdict().assertIsFocused()
            compose.runOnIdle { back.onBackPressed() }
            compose.waitForIdle()
            row("JMdict").assertIsFocused()
        }
        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        assertEquals("about", page)
    }

    private fun openJmdict(): SemanticsNodeInteraction {
        row("JMdict").assertIsFocused()
        press(Key.DirectionCenter)
        read(row("JMdict"))
        press(Key.DirectionDown)
        read(compose.onNodeWithText(checkNotNull(Notices.all.first().url).removePrefix("https://")))
        press(Key.DirectionDown)
        return compose.onNodeWithText("ELECTRONIC DICTIONARY RESEARCH AND DEVELOPMENT GROUP")
    }

    @Test
    @Config(qualifiers = "en-w320dp-h444dp", fontScale = 2f)
    fun resizingWithAnOpenLicenceKeepsTheRemoteOnItsTextAndBackFindsTheWork() {
        height = 180.dp
        show()
        val piece = openJmdict().assertIsFocused()
        height = null
        compose.waitForIdle()
        compose.onNodeWithText("Licenses").assertIsDisplayed()
        piece.assertIsFocused().assertIsDisplayed()
        height = 180.dp
        compose.waitForIdle()
        compose.onNodeWithText("Licenses").assertIsNotDisplayed()
        piece.assertIsFocused().assertIsDisplayed()
        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        row("JMdict").assertIsFocused().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp", fontScale = 1f)
    fun backClosesTheFocusedWorkFirstAndReturnsToEachRowInTurn() {
        show()
        fun focus(name: String) {
            list().performScrollToNode(hasText(name) and hasClickAction())
            row(name).requestFocus().assertIsFocused()
        }
        focus("Kuromoji")
        press(Key.DirectionCenter)
        focus("IPADIC")
        press(Key.DirectionCenter)
        focus("Kuromoji")
        for (name in listOf("Kuromoji", "IPADIC")) {
            compose.runOnIdle { back.onBackPressed() }
            compose.waitForIdle()
            row(name).assertIsFocused().assertIsDisplayed()
        }
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp", fontScale = 1f)
    fun atRegularSizeTheBarStaysAndSectionSixKeepsItsLastSentenceTogether() {
        show()
        val window = list().fetchSemanticsNode().boundsInRoot
        assertTrue(window.top > 0f)
        press(Key.DirectionCenter)
        val last = "Anyone distributing apps, etc. using that material should obtain approval from the holders of the copyright for the individual language translations."
        list().performScrollToNode(hasText("using that material should obtain approval", substring = true))
        compose.onNodeWithText(last).assertIsDisplayed()
        compose.onNodeWithText("Licenses").assertIsDisplayed()
    }

    @Test
    fun disposingRememberLicenseCacheReleasesTheSharedCache() {
        var mounted by mutableStateOf(true)
        var seen: LicenseCache? = null
        compose.setContent {
            if (mounted) seen = rememberLicenseCache(active = true)
        }
        compose.waitForIdle()
        val first = checkNotNull(seen)
        mounted = false
        compose.waitForIdle()
        seen = null
        mounted = true
        compose.waitForIdle()
        val second = checkNotNull(seen)
        assertNotSame(first, second)
        mounted = false
        compose.waitForIdle()
    }
}
