package com.astrovm.crosstune

import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A field typed in shows in the room over the keyboard, in a window as wide and short as a phone on its
 * side (Issue #1530): there, a keyboard leaves about 120 dp, the status bar's 24 dp included.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w914dp-h411dp")
class KeyboardRoomTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private lateinit var view: View

    private val room = KeyboardRoom(composeRule) { view }

    private fun keyboardPx(tall: Int) = room.keyboardPx(tall)

    private fun keyboard(tall: Dp) = room.keyboard(tall)

    private fun windowFoot() = room.windowFoot()

    /** Where the page starts, under its top bar, or under the status bar where it has none. */
    private fun pageTop() = composeRule.onNode(hasScrollAction() and !hasSetTextAction()).getUnclippedBoundsInRoot().top

    private fun heightOf(field: SemanticsMatcher) = room.heightOf(field)

    private fun assertShows(what: String, field: SemanticsMatcher, tall: Dp, height: Dp) = room.assertShows(what, field, tall, height)

    private fun settings(state: UiState, open: String) {
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { SettingsScreen(state, ScreenActions(), onBack = {}, openSource = open) }
        }
        // The status bar, there from the start.
        keyboard(0.dp)
    }

    private fun addAppOrSite() {
        settings(UiState(), "sources")
        composeRule.onNode(hasText(string(R.string.add_custom_destination_button)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun field(label: Int) = hasSetTextAction() and hasText(string(label))

    @Test
    fun aFieldTypedInInASettingsFormShowsOverTheKeyboard() {
        addAppOrSite()
        // The whole form in sight, as it opens, and its first field tapped.
        composeRule.onNode(hasText(string(R.string.add_button)) and hasClickAction()).performScrollTo()
        val name = field(R.string.custom_name_label)
        composeRule.onNode(name).requestFocus()
        val height = heightOf(name)
        keyboard(SHORT_KEYBOARD)
        assertShows("Name", name, SHORT_KEYBOARD, height)
        // Down again, the title is back over the page.
        keyboard(0.dp)
        assertEquals(TOP_BAR.value, pageTop().value, 0.5f)
    }

    private val searchUrl = field(R.string.custom_template_label)

    /** Whether the Search URL field's hint, where {query} goes, shows under it. */
    private fun searchUrlHint() = composeRule.onAllNodes(hasText(string(R.string.custom_template_hint)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The field with its two-line hint is taller than the room under the status bar, so the hint steps aside while it's typed in (Issue #1554). */
    @Test
    fun theSearchUrlFieldShowsWholeOverTheKeyboardWithItsHintSteppingAside() {
        addAppOrSite()
        val name = field(R.string.custom_name_label)
        composeRule.onNode(name).requestFocus()
        // A field as tall, typed in, with nothing under it.
        val plain = heightOf(name)
        composeRule.onNode(searchUrl).requestFocus()
        assertTrue("the hint, with the keyboard down", searchUrlHint())
        keyboard(SHORT_KEYBOARD)
        assertShows("Search URL", searchUrl, SHORT_KEYBOARD, plain)
        assertFalse("the hint, with no room for it", searchUrlHint())
        keyboard(0.dp)
        assertTrue("the hint, the keyboard gone", searchUrlHint())
    }

    @Test
    fun theSearchUrlFieldsHintStaysWhileTheRoomHoldsTheFieldWithIt() {
        addAppOrSite()
        composeRule.onNode(searchUrl).requestFocus()
        val tall = heightOf(searchUrl)
        val px = with(composeRule.density) { (windowFoot() - STATUS_BAR - tall).roundToPx() }
        keyboardPx(px)
        assertTrue("the hint, with room for the field and it", searchUrlHint())
        assertShows("Search URL", searchUrl, with(composeRule.density) { px.toDp() }, tall)
        keyboardPx(px + 1)
        assertFalse("the hint, with a pixel less", searchUrlHint())
    }

    /** Only the field typed in gives its hint's room up: typing a name, the Search URL field under it keeps its own. */
    @Test
    fun theSearchUrlFieldKeepsItsHintWhileAnotherFieldIsTypedIn() {
        addAppOrSite()
        composeRule.onNode(searchUrl).requestFocus()
        composeRule.onNode(field(R.string.custom_name_label)).requestFocus()
        keyboard(SHORT_KEYBOARD)
        assertTrue("the hint", searchUrlHint())
    }

    /** A problem shows plainly, room or not: adding with no name says what's missing, under the field typed in. */
    @Test
    fun theSearchUrlFieldsProblemShowsWithNoRoomForItsHint() {
        addAppOrSite()
        composeRule.onNode(searchUrl).requestFocus()
        keyboard(SHORT_KEYBOARD)
        // Under the keyboard, it's clicked as the screen reader would.
        composeRule.onNode(hasText(string(R.string.add_button)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNode(searchUrl).assertIsFocused()
        assertTrue("the problem", composeRule.onAllNodes(hasText(string(R.string.custom_template_invalid)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    /** At a phone's usual size the field keeps its hint as it's typed in, as on main. */
    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun atAPhonesSizeTheSearchUrlFieldKeepsItsHintOverTheKeyboard() {
        addAppOrSite()
        composeRule.onNode(searchUrl).performScrollTo()
        composeRule.onNode(searchUrl).requestFocus()
        val tall = heightOf(searchUrl)
        keyboard(PHONE_KEYBOARD)
        assertTrue("the hint", searchUrlHint())
        assertShows("Search URL", searchUrl, PHONE_KEYBOARD, tall)
    }

    @Test
    fun aWebFrontendsAddressShowsOverTheKeyboard() {
        val site = Destination.Alternative(Frontend.INVIDIOUS, "https://yewtu.be")
        settings(UiState(destinations = listOf(site)), Destination.FRONTEND_PREFIX + Frontend.INVIDIOUS.name)
        composeRule.onNode(hasText(string(R.string.frontend_site_on, "yewtu.be")) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        val address = hasSetTextAction()
        composeRule.onNode(address).performScrollTo()
        composeRule.onNode(address).requestFocus()
        val height = heightOf(address)
        keyboard(SHORT_KEYBOARD)
        assertShows("the address", address, SHORT_KEYBOARD, height)
    }

    @Test
    fun theTopBarStaysWhileThePageUnderItHasAsMuchRoomAsItTakes() {
        addAppOrSite()
        composeRule.onNode(field(R.string.custom_name_label)).requestFocus()
        val px = with(composeRule.density) { (windowFoot() - TOP_BAR * 2).roundToPx() }
        keyboardPx(px)
        assertEquals("the bar kept, the page as tall as it", TOP_BAR.value, pageTop().value, 0.5f)
        keyboardPx(px + 1)
        assertEquals("the bar gone, the page under the status bar", STATUS_BAR.value, pageTop().value, 0.5f)
    }

    @Test
    @Config(qualifiers = "w914dp-h160dp")
    fun inAWindowShorterThanTwoBarsTheBarStaysWithTheKeyboardDown() {
        settings(UiState(), "sources")
        assertEquals(TOP_BAR.value, pageTop().value, 0.5f)
    }

    @Test
    fun theMainScreensLinkFieldShowsOverTheKeyboard() {
        composeRule.setContent { view = LocalView.current; CrosstuneTheme { CrosstuneScreen(UiState(systemStateKnown = true), ScreenActions()) } }
        keyboard(0.dp)
        val link = hasSetTextAction()
        composeRule.onNode(link).requestFocus()
        val height = heightOf(link)
        keyboard(SHORT_KEYBOARD)
        assertShows("the link field", link, SHORT_KEYBOARD, height)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aPracticeCardsReadingFieldShowsOverTheKeyboard() {
        val line = SavedLine(
            "夜空を見上げて", reading = "よぞらをみあげて", title = "Night Song", artist = "The Band",
            ruby = listOf(Ruby("夜空", "よぞら"), Ruby("を"), Ruby("見上", "みあ"), Ruby("げて")), line = "夜空を見上げて"
        )
        val state = UiState(practice = Practice(queue = listOf(line), total = 2, turned = true), savedLines = listOf(line), cardTypes = DEFAULT_CARD_TYPES)
        composeRule.setContent { view = LocalView.current; CrosstuneTheme { PracticeScreen(state, ScreenActions()) } }
        composeRule.onNode(hasContentDescription(string(R.string.practice_card_options))).performClick()
        composeRule.onNode(hasText(string(R.string.practice_fix_reading))).performClick()
        composeRule.waitForIdle()
        // The last of the line's readings, of 見上.
        val last = hasSetTextAction() and hasText("みあ")
        composeRule.onNode(last).requestFocus()
        val height = heightOf(last)
        keyboard(PRACTICE_KEYBOARD)
        assertShows("the reading", last, PRACTICE_KEYBOARD, height)
    }

    @Test
    fun androidLeavesTheKeyboardToTheScreensRatherThanSlidingTheWindowUp() {
        // Left unset, Android picks sliding the window up, over the room the screens already make for the keyboard.
        val adjust = mainScreensKeyboard(context)
        assertTrue("adjust mode $adjust", adjust != WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED && adjust != WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
    }

    private companion object {
        /** The status bar and the bar's own 64 dp. */
        val TOP_BAR = 88.dp

        /** Leaves 120 dp of the 411 over it. */
        val SHORT_KEYBOARD = 291.dp

        /** A phone's keyboard, upright. */
        val PHONE_KEYBOARD = 300.dp

        /** Over the foot of the card's options, so they would be under it. */
        val PRACTICE_KEYBOARD = 600.dp
    }
}

/** How MainActivity's window, by its manifest, has Android make room for the keyboard: its adjust mode. */
private fun mainScreensKeyboard(context: Context): Int {
    val activities = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES.toLong())).activities.orEmpty()
    return activities.single { it.name == MainActivity::class.java.name }.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
}
