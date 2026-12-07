package com.astrovm.crosstune

import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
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

    /** The keyboard, [tall] pixels over the foot of the window, or gone at 0, under a 24 dp status bar. */
    private fun keyboardPx(tall: Int) {
        val bar = with(composeRule.density) { STATUS_BAR.roundToPx() }
        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                view,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, bar, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, tall))
                    .setVisible(WindowInsetsCompat.Type.ime(), tall > 0)
                    .build()
            )
        }
        composeRule.waitForIdle()
    }

    private fun keyboard(tall: Dp) = keyboardPx(with(composeRule.density) { tall.roundToPx() })

    private fun windowFoot() = composeRule.onRoot().getUnclippedBoundsInRoot().bottom

    /** Where the page starts, under its top bar, or under the status bar where it has none. */
    private fun pageTop() = composeRule.onNode(hasScrollAction()).getUnclippedBoundsInRoot().top

    /** Whether this shows whole between the page's top and the keyboard, [tall]. */
    private fun SemanticsNodeInteraction.inSight(tall: Dp): Boolean {
        val bounds = getUnclippedBoundsInRoot()
        return bounds.top >= pageTop() - 0.5.dp && bounds.bottom <= windowFoot() - tall + 0.5.dp
    }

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

    private fun field(label: Int, vararg args: Any) = composeRule.onNode(hasSetTextAction() and hasText(string(label, *args)))

    @Test
    fun aFieldTypedInInASettingsFormShowsOverTheKeyboard() {
        addAppOrSite()
        // The whole form in sight, as it opens, and its first field tapped.
        composeRule.onNode(hasText(string(R.string.add_button)) and hasClickAction()).performScrollTo()
        field(R.string.custom_name_label).requestFocus()
        keyboard(SHORT_KEYBOARD)
        assertTrue("Name under the top bar or the keyboard", field(R.string.custom_name_label).inSight(SHORT_KEYBOARD))
        // Down again, the title is back over the page.
        keyboard(0.dp)
        assertEquals(TOP_BAR.value, pageTop().value, 0.5f)
    }

    @Test
    fun aWebFrontendsAddressShowsOverTheKeyboard() {
        val site = Destination.Alternative(Frontend.INVIDIOUS, "https://yewtu.be")
        settings(UiState(destinations = listOf(site)), Destination.FRONTEND_PREFIX + Frontend.INVIDIOUS.name)
        composeRule.onNode(hasText(string(R.string.frontend_site_on, "yewtu.be")) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        val address = composeRule.onNode(hasSetTextAction())
        address.performScrollTo().requestFocus()
        keyboard(SHORT_KEYBOARD)
        assertTrue("the address under the top bar or the keyboard", address.inSight(SHORT_KEYBOARD))
    }

    @Test
    fun theTopBarStaysWhileThePageUnderItHasAsMuchRoomAsItTakes() {
        addAppOrSite()
        field(R.string.custom_name_label).requestFocus()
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
        val link = composeRule.onNode(hasSetTextAction())
        link.requestFocus()
        keyboard(SHORT_KEYBOARD)
        assertTrue("the link field under the keyboard", link.inSight(SHORT_KEYBOARD))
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
        val reading = composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size - 1
        val last = composeRule.onAllNodes(hasSetTextAction())[reading]
        last.requestFocus()
        keyboard(PRACTICE_KEYBOARD)
        val bounds = last.getUnclippedBoundsInRoot()
        assertTrue("the reading at $bounds, under the keyboard", bounds.bottom <= windowFoot() - PRACTICE_KEYBOARD + 0.5.dp)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp")
    fun onATvADialogsFieldShowsOverTheKeyboard() {
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme {
                WithOverlays(inside = true, rememberOverlays { false }) {
                    Box(Modifier.fillMaxSize())
                    SongReportDialog(null, onSend = {}, onDismiss = {})
                }
            }
        }
        val comment = composeRule.onNode(hasSetTextAction())
        comment.requestFocus()
        keyboard(TV_KEYBOARD)
        val bounds = comment.getUnclippedBoundsInRoot()
        assertTrue("the comment at $bounds, under the keyboard", bounds.bottom <= windowFoot() - TV_KEYBOARD + 0.5.dp)
    }

    @Test
    fun androidLeavesTheKeyboardToTheScreensRatherThanSlidingTheWindowUp() {
        // Left unset, Android picks sliding the window up, over the room the screens already make for the keyboard.
        val adjust = mainScreensKeyboard(context)
        assertTrue("adjust mode $adjust", adjust != WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED && adjust != WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
    }

    private companion object {
        val STATUS_BAR = 24.dp

        /** The status bar and the bar's own 64 dp. */
        val TOP_BAR = 88.dp

        /** Leaves 120 dp of the 411 over it. */
        val SHORT_KEYBOARD = 291.dp

        /** Over the foot of the card's options, so they would be under it. */
        val PRACTICE_KEYBOARD = 600.dp

        /** Over the middle of the screen, where a dialog stands. */
        val TV_KEYBOARD = 300.dp
    }
}

/** How MainActivity's window, by its manifest, has Android make room for the keyboard: its adjust mode. */
internal fun mainScreensKeyboard(context: Context): Int {
    val activities = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES.toLong())).activities.orEmpty()
    return activities.single { it.name == MainActivity::class.java.name }.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
}
