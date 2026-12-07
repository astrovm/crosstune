package com.astrovm.crosstune

import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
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
import androidx.compose.ui.unit.height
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

    /** How tall the field [field] matches is, before the keyboard: shown, it's as tall, not squashed. */
    private fun heightOf(field: SemanticsMatcher) = composeRule.onNode(field).getUnclippedBoundsInRoot().height

    /**
     * Whether the field [field] matches shows whole, as tall as [height]: its top under the top of what scrolls
     * it, the innermost, as the page under its top bar, and its foot over the keyboard, [tall].
     */
    private fun shows(field: SemanticsMatcher, tall: Dp, height: Dp): Boolean {
        val bounds = composeRule.onNode(field).getUnclippedBoundsInRoot()
        val scrollers = composeRule.onAllNodes(hasScrollAction() and hasAnyDescendant(field))
        val top = List(scrollers.fetchSemanticsNodes().size) { scrollers[it].getUnclippedBoundsInRoot().top }.max()
        return bounds.top >= top - 0.5.dp && bounds.bottom <= windowFoot() - tall + 0.5.dp && (bounds.height - height).value in -0.5f..0.5f
    }

    /** [shows], with what's wrong said. */
    private fun assertShows(what: String, field: SemanticsMatcher, tall: Dp, height: Dp) =
        assertTrue("$what at ${composeRule.onNode(field).getUnclippedBoundsInRoot()}, $height tall before, not whole over the keyboard", shows(field, tall, height))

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

    /**
     * Where the room over the keyboard holds the whole dialog. With less, Material's layout gives the room to the
     * dialog's buttons first, and the field's part, the dialog's text, can shrink to nothing.
     */
    @Test
    @Config(qualifiers = "w960dp-h800dp")
    fun onATvADialogsFieldShowsOverTheKeyboardWhereTheDialogFits() {
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme {
                WithOverlays(inside = true, rememberOverlays { false }) {
                    Box(Modifier.fillMaxSize())
                    SongReportDialog(null, onSend = {}, onDismiss = {})
                }
            }
        }
        keyboard(0.dp)
        val comment = hasSetTextAction()
        composeRule.onNode(comment).requestFocus()
        val height = heightOf(comment)
        keyboard(TV_KEYBOARD)
        assertShows("the comment", comment, TV_KEYBOARD, height)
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

        /** Over the middle of the screen, where a dialog stands, and leaving it room enough. */
        val TV_KEYBOARD = 400.dp
    }
}

/** How MainActivity's window, by its manifest, has Android make room for the keyboard: its adjust mode. */
internal fun mainScreensKeyboard(context: Context): Int {
    val activities = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES.toLong())).activities.orEmpty()
    return activities.single { it.name == MainActivity::class.java.name }.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
}
