package com.astrovm.crosstune

import android.app.Application
import android.os.Build
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The steps to fix each thing, as each kind of phone and Android version shows them, and the list they're picked from. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h4000dp")
class FixStepsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()

    private val spotify = LinkApp(MusicService.SPOTIFY.packageName, "Spotify")

    /** Spotify's links on, one not allowed yet. */
    private val broken = UiState(
        intercepted = setOf(MusicService.SPOTIFY),
        unapprovedHosts = mapOf(MusicService.SPOTIFY to listOf("open.spotify.com")),
        blockingApps = emptySet()
    )

    private var state by mutableStateOf(broken)
    private val done = mutableListOf<String>()

    private val actions = ScreenActions(
        onOpenFix = { done += "open ${it.key}" },
        onTryLink = { done += "try ${it.key}" },
        onNextFix = { done += "next" },
        onFixBack = { done += "back" },
        onOpenAppInfo = { done += "app info" },
        onSetUpInOneTap = { done += "one tap" },
        onFixSteps = { needs -> done += "steps ${needs.joinToString { it.key }}" },
        onOpenShizuku = { done += "shizuku" },
        onCloseFixes = { done += "close" }
    )

    private fun string(id: Int, vararg args: Any): String = app.getString(id, *args)

    @Test
    fun anEmptyGuideCanBeMeasuredWhenThereIsNoRoomAtAll() {
        composeRule.setContent {
            Box(Modifier.size(0.dp)) {
                Spacer(Modifier.fitsHeight().testTag("empty guide"))
            }
        }
        val bounds = composeRule.onNodeWithTag("empty guide").getBoundsInRoot()
        assertEquals(0.dp, bounds.bottom - bounds.top)
        assertEquals(0.dp, bounds.right - bounds.left)
    }

    private fun steps(need: Need, phone: Phone = Phone.PIXEL, change: UiState.() -> UiState = { this }) {
        state = broken.copy(phone = phone, fixes = Fixes(steps = listOf(need))).change()
    }

    private lateinit var view: View

    /** How many things a screen reader finds with [text] in them, as Android's accessibility asks the page. */
    private fun spoken(text: String): Int {
        val manager = app.getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        composeRule.waitForIdle()
        val provider = requireNotNull(view.accessibilityNodeProvider)
        // Compose numbers its nodes for accessibility by their semantics ids.
        val ids = composeRule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().map { it.id }
        return ids.mapNotNull { provider.createAccessibilityNodeInfo(it) }
            .count { it.text?.contains(text) == true || it.contentDescription?.contains(text) == true }
    }

    private fun showSteps(need: Need, phone: Phone = Phone.PIXEL, change: UiState.() -> UiState = { this }) {
        steps(need, phone, change)
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { FixStepPage(state, actions) }
        }
        composeRule.waitForIdle()
    }

    /** The theme's colors, once a page is shown. */
    private var colors: ColorScheme? = null

    private fun showList(change: UiState.() -> UiState = { this }) {
        state = broken.copy(microphone = MicAccess.ASKABLE, fixes = Fixes(list = true)).change()
        composeRule.setContent {
            CrosstuneTheme {
                colors = MaterialTheme.colorScheme
                FixesPage(state, actions)
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun backFromTheListOfFixesClosesIt() {
        var back: OnBackPressedDispatcher? = null
        composeRule.setContent {
            back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CrosstuneTheme { FixesPage(broken.copy(fixes = Fixes(list = true)), actions) }
        }
        composeRule.runOnIdle { checkNotNull(back) { "Expected a back dispatcher" }.onBackPressed() }
        composeRule.runOnIdle { assertEquals(listOf("close"), done) }
    }

    private fun shown(text: String) = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun assertShown(vararg texts: String) = texts.forEach { assertTrue("'$it' not shown", shown(it)) }

    private fun pictures() = composeRule.onAllNodesWithTag(ANDROID_PICTURE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun tap(word: Int) = string(R.string.fix_step_tap, string(word))

    private fun turnOn(word: Int) = string(R.string.fix_step_turn_on, string(word))

    private fun click(text: String) {
        // The button, not the same words drawn in a picture of Android's page.
        composeRule.onNode((hasText(text) or hasContentDescription(text)) and hasClickAction()).performClick()
        composeRule.waitForIdle()
    }

    private fun checkedOff() = composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.setup_done))).fetchSemanticsNodes().size

    @Test
    fun allowingLinksShowsEachPhonesOwnPageAndOtherPhonesInWords() {
        showSteps(Need.Links)
        assertShown("1", "2", tap(R.string.android_add_link), string(R.string.fix_step_tick_then, string(R.string.android_add)))
        // Each number is drawn in its circle.
        composeRule.onNode(hasText("1")).assertIsDisplayed()
        composeRule.onNode(hasText("2")).assertIsDisplayed()
        assertEquals(2, pictures())
        // Android's own page, which the one button opens.
        click(string(R.string.fix_open_settings))
        assertEquals(listOf("open links"), done)

        steps(Need.Links, Phone.SAMSUNG)
        composeRule.waitForIdle()
        assertShown(tap(R.string.android_supported_web_addresses), string(R.string.fix_step_switches))
        assertEquals(2, pictures())

        steps(Need.Links, Phone.XIAOMI)
        composeRule.waitForIdle()
        assertShown(string(R.string.fix_step_tick_under, string(R.string.android_links_to_open)))
        assertEquals(1, pictures())

        // Every other phone's pages look different, so the words alone.
        steps(Need.Links, Phone.OTHER)
        composeRule.waitForIdle()
        assertShown(tap(R.string.android_add_link))
        assertEquals(0, pictures())
    }

    @Test
    fun linksSetToOpenInTheBrowserAreSwitchedBackFirst() {
        // All allowed, but set to open in the browser, so every link is there to tick once switched back.
        showSteps(Need.Links) { copy(unapprovedHosts = emptyMap(), ownLinksOff = true) }
        assertShown(string(R.string.fix_step_pick, string(R.string.android_in_the_app)), tap(R.string.android_add_link))
        assertEquals(3, pictures())

        steps(Need.Links, Phone.SAMSUNG) { copy(unapprovedHosts = emptyMap(), ownLinksOff = true) }
        composeRule.waitForIdle()
        assertShown(turnOn(R.string.android_open_supported_links), tap(R.string.android_supported_web_addresses))
        assertEquals(3, pictures())
    }

    @Test
    fun theLinksPictureListsOnlyUncheckedLinksUnlessTheBrowserTakesThemAll() {
        val partlyAllowed = broken.copy(intercepted = setOf(MusicService.SPOTIFY), unapprovedHosts = mapOf(MusicService.SPOTIFY to listOf("open.spotify.com")))
        assertEquals(listOf("open.spotify.com"), partlyAllowed.hostsToTick())
        val browserTakesAll = partlyAllowed.copy(unapprovedHosts = emptyMap(), ownLinksOff = true)
        assertEquals(LinkInterception.HOSTS.getValue(MusicService.SPOTIFY), browserTakesAll.hostsToTick())
    }

    @Test
    fun anAppInTheWayHasItsOwnPageOpened() {
        showSteps(Need.StopApp(spotify))
        assertShown(string(R.string.fix_step_pick, string(R.string.android_in_your_browser)), string(R.string.setup_check_app, "Spotify"))
        click(string(R.string.open_app_link_settings_button, "Spotify"))
        assertEquals(listOf("open app:${spotify.packageName}"), done)

        steps(Need.StopApp(spotify), Phone.SAMSUNG)
        composeRule.waitForIdle()
        assertShown(string(R.string.fix_step_turn_off, string(R.string.android_open_supported_links)))
        assertEquals(1, pictures())

        // Xiaomi ticks the choice that's set, rather than a radio button.
        steps(Need.StopApp(spotify), Phone.XIAOMI)
        composeRule.waitForIdle()
        assertShown(string(R.string.fix_step_pick, string(R.string.android_in_your_browser)))
        assertEquals(1, pictures())
    }

    @Test
    fun theMicrophoneTurnedDownForGoodIsAllowedInAppInfo() {
        // While Android still asks, it's asked where it's used, so its steps are only for once it won't.
        showSteps(Need.Microphone) { copy(microphone = MicAccess.DENIED) }
        assertShown(
            tap(R.string.android_permissions),
            tap(R.string.android_microphone),
            string(R.string.fix_step_pick, string(R.string.android_allow_while_using)),
            string(R.string.fix_open_settings)
        )
        assertEquals(3, pictures())

        // Xiaomi calls them App permissions.
        steps(Need.Microphone, Phone.XIAOMI) { copy(microphone = MicAccess.DENIED) }
        composeRule.waitForIdle()
        assertShown(tap(R.string.android_app_permissions))
    }

    @Test
    fun followingMusicAppsIsOneSwitchOrRestrictedSettingsFirst() {
        showSteps(Need.Follow)
        assertShown(turnOn(R.string.android_allow_notification_access), tap(R.string.allow_button))
        assertEquals(2, pictures())
        click(string(R.string.fix_open_settings))
        assertEquals(listOf("open follow"), done)

        // Samsung lists every app, Crosstune among them.
        steps(Need.Follow, Phone.SAMSUNG)
        composeRule.waitForIdle()
        assertShown(turnOn(R.string.app_name))

        // So does a TV, reached from its list of apps, whose switch asks nothing more, and which has no pictures.
        steps(Need.Follow, Phone.TV)
        composeRule.waitForIdle()
        assertShown(
            string(R.string.fix_step_pick, string(R.string.android_special_app_access)),
            string(R.string.fix_step_pick, string(R.string.android_notification_access)),
            turnOn(R.string.app_name)
        )
        assertFalse(shown(tap(R.string.allow_button)))
        assertEquals(0, pictures())

        // Installed from a file, Android turns the first try down, then lets it from App info.
        steps(Need.Follow) { copy(followRestricted = true) }
        composeRule.waitForIdle()
        assertShown(
            string(R.string.fix_step_try_then, string(R.string.android_allow_notification_access), string(R.string.android_close)),
            string(R.string.fix_step_menu, string(R.string.android_allow_restricted)),
            string(R.string.fix_step_turn_on_then, string(R.string.android_allow_notification_access), string(R.string.allow_button))
        )
        assertEquals(5, pictures())
        // A screen reader hears the step and its button, never the picture's words again.
        val appInfo = string(R.string.follow_help_app_info)
        assertEquals(1, spoken(appInfo))
        click(appInfo)
        assertEquals(listOf("open follow", "app info"), done)
    }

    @Test
    @Config(sdk = [28, 29])
    fun olderAndroidListsEachAppInsteadOfAnAllowNotificationAccessSwitch() {
        showSteps(Need.Follow)
        for (phone in Phone.entries.filter { it != Phone.TV }) {
            steps(Need.Follow, phone)
            composeRule.waitForIdle()
            assertShown(turnOn(if (phone == Phone.SAMSUNG) R.string.app_name else R.string.lyrics_sync_service), tap(R.string.allow_button))
            assertFalse(shown(turnOn(R.string.android_allow_notification_access)))
            assertEquals(0, pictures())
        }
    }

    @Test
    fun floatingIsSwitchedOnInTheListOfAppsOrRightThereOnSamsung() {
        showSteps(Need.Float)
        assertShown(tap(R.string.app_name), turnOn(R.string.android_display_over_apps), string(R.string.floating_permission_title))
        assertEquals(2, pictures())

        steps(Need.Float, Phone.SAMSUNG)
        composeRule.waitForIdle()
        assertShown(turnOn(R.string.app_name))
        assertFalse(shown(turnOn(R.string.android_display_over_apps)))
        assertEquals(1, pictures())

        steps(Need.Float, Phone.TV)
        composeRule.waitForIdle()
        assertShown(turnOn(R.string.app_name))
        assertFalse(shown(turnOn(R.string.android_display_over_apps)))
        assertEquals(0, pictures())
    }

    @Test
    @Config(sdk = [29])
    fun beforeAndroid11TheStepsAreAndroidsOlderOnesInWords() {
        showSteps(Need.Microphone) { copy(microphone = MicAccess.DENIED) }
        assertShown(tap(R.string.android_permissions), string(R.string.fix_step_pick, string(R.string.allow_button)))
        assertEquals(0, pictures())

        // Android opens Crosstune's own page.
        steps(Need.Float)
        composeRule.waitForIdle()
        assertShown(turnOn(R.string.android_display_over_apps))
        assertEquals(1, pictures())
    }

    @Test
    @Config(sdk = [30])
    fun android11UsesTheNewerMicrophoneNotificationAndOverlayPages() {
        showSteps(Need.Microphone) { copy(microphone = MicAccess.DENIED) }
        assertShown(string(R.string.fix_step_pick, string(R.string.android_allow_while_using)))
        assertEquals(3, pictures())

        steps(Need.Follow)
        composeRule.waitForIdle()
        assertShown(turnOn(R.string.android_allow_notification_access))
        assertEquals(2, pictures())

        steps(Need.Float)
        composeRule.waitForIdle()
        assertShown(tap(R.string.app_name), turnOn(R.string.android_display_over_apps))
        assertEquals(2, pictures())
    }

    @Test
    @Config(sdk = [31])
    fun android12ListsTheLinksToTickInsteadOfOfferingATestLink() {
        showSteps(Need.Links)
        assertShown(tap(R.string.android_add_link))
        assertFalse(shown(string(R.string.fix_try_link)))
        assertEquals(2, pictures())
    }

    @Test
    @Config(sdk = [30])
    fun beforeAndroid12LinksAreOneChoiceThatATestLinkChecks() {
        showSteps(Need.Links) { copy(unapprovedHosts = null) }
        assertShown(
            tap(R.string.android_open_by_default),
            string(R.string.fix_step_set, string(R.string.android_open_supported_links), string(R.string.android_open_in_this_app)),
            tap(R.string.fix_try_link)
        )
        assertEquals(0, pictures())
        click(string(R.string.fix_try_link))
        assertEquals(listOf("try links"), done)

        // An app in the way is set the other way.
        steps(Need.StopApp(spotify)) { copy(unapprovedHosts = null, blockingApps = null) }
        composeRule.waitForIdle()
        assertShown(string(R.string.fix_step_set, string(R.string.android_open_supported_links), string(R.string.android_dont_open_in_this_app)))
        // Its test link is tried too.
        done.clear()
        click(string(R.string.fix_try_link))
        assertEquals(listOf("try app:${spotify.packageName}"), done)

        // Nothing to test with when no links are opened.
        steps(Need.Links) { copy(intercepted = emptySet(), unapprovedHosts = null) }
        composeRule.waitForIdle()
        assertFalse(shown(string(R.string.fix_try_link)))
    }

    @Test
    fun theStepsCountWhenThereAreSeveralAndMoveOnOnceDone() {
        showSteps(Need.Links) { copy(fixes = Fixes(steps = listOf(Need.Links, Need.Follow), failed = true)) }
        assertShown(string(R.string.setup_step, 1, 2), string(R.string.fix_failed))
        click(string(R.string.setup_skip_for_now))
        click(string(R.string.back_button))
        assertEquals(listOf("next", "back"), done)

        // Done, it's checked off, and after a moment the next one shows.
        done.clear()
        state = state.copy(unapprovedHosts = emptyMap())
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodes(hasContentDescription(string(R.string.setup_done))).fetchSemanticsNodes().isNotEmpty())
        composeRule.mainClock.advanceTimeBy(FIX_DONE_PAUSE_MS)
        composeRule.waitForIdle()
        assertEquals(listOf("next"), done)

        // Alone, there's nothing to count, and with no one tap that failed, nothing failed to say.
        steps(Need.Follow)
        composeRule.waitForIdle()
        assertFalse(shown(string(R.string.setup_step, 1, 1)))
        assertFalse(shown(string(R.string.fix_failed)))
    }

    @Test
    fun withNothingToFixThereAreNoSteps() {
        state = broken.copy(fixes = Fixes(list = true))
        composeRule.setContent { CrosstuneTheme { FixStepPage(state, actions) } }
        composeRule.waitForIdle()
        assertFalse(shown(string(R.string.fix_open_settings)))
        state = broken
        composeRule.waitForIdle()
        assertFalse(shown(string(R.string.fix_open_settings)))
    }

    @Test
    fun theListMarksEachThingAndFixesThemOneByOne() {
        showList { copy(canFollowApps = true) }
        assertShown(string(R.string.setup_check_allow), string(R.string.follow_help_title))
        // The microphone is asked where it's used, not listed.
        assertFalse(shown(string(R.string.fix_mic_title)))
        assertEquals(1, checkedOff())
        // Done, a row has nothing left to open.
        click(string(R.string.follow_help_title))
        click(string(R.string.setup_check_allow))
        click(string(R.string.fix_one_by_one))
        click(string(R.string.back_button))
        assertEquals(listOf("steps links", "steps links", "close"), done)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun eachRowHasARedDotUntilItsDoneAndACheckOnceItIsAndNoMarkWhereAndroidCantTell() {
        val checks = listOf(Check(Need.Links, false), Check(Need.StopApp(spotify), null), Check(Need.Follow, true))
        composeRule.setContent {
            CrosstuneTheme {
                colors = MaterialTheme.colorScheme
                FixList(checks) {}
            }
        }
        composeRule.waitForIdle()
        val image = composeRule.onRoot().captureToImage().toPixelMap()
        // The colors at the end of the row, where its mark is.
        fun mark(title: String): Set<Color> {
            val row = composeRule.onNode(hasText(title)).fetchSemanticsNode().boundsInRoot
            val end = with(composeRule.density) { 56.dp.toPx() }
            return ((row.right - end).toInt() until row.right.toInt()).flatMap { x ->
                (row.top.toInt() until row.bottom.toInt()).map { y -> image[x, y] }
            }.toSet()
        }
        val scheme = checkNotNull(colors)
        val broken = mark(string(R.string.setup_check_allow))
        assertTrue(scheme.error in broken)
        assertFalse(scheme.primary in broken)
        val unknown = mark(string(R.string.setup_check_app, "Spotify"))
        assertFalse(scheme.error in unknown)
        assertFalse(scheme.primary in unknown)
        val fixed = mark(string(R.string.follow_help_title))
        assertTrue(scheme.primary in fixed)
        assertFalse(scheme.error in fixed)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theBarEndsInAChevronThatSaysItOpensTheList() {
        composeRule.setContent {
            CrosstuneTheme {
                colors = MaterialTheme.colorScheme
                FixBar(2, onClick = {}, modifier = Modifier)
            }
        }
        composeRule.waitForIdle()
        val image = composeRule.onRoot().captureToImage().toPixelMap()
        // Past the title and the 12dp between them, a 24dp chevron.
        val title = composeRule.onNodeWithText(string(R.string.fix_title), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val (gap, side) = with(composeRule.density) { 12.dp.toPx() to 24.dp.toPx() }
        val start = (title.right + gap).toInt()
        val chevron = (start until (start + side).toInt()).flatMap { x ->
            (title.top.toInt() until title.bottom.toInt()).map { y -> image[x, y] }
        }.toSet()
        // The bar's own color around it, and the chevron drawn over it.
        val bar = checkNotNull(colors).errorContainer
        assertTrue(bar in chevron)
        assertTrue(chevron.any { it != bar })
    }

    @Test
    fun withShizukuOrRootItsAllFixedInOneTapAndSaysWhatDidIt() {
        showList { copy(canSetUpInOneTap = true) }
        assertShown(string(R.string.fix_with_shizuku))
        assertEquals(checkNotNull(colors).onSurfaceVariant, textColor(string(R.string.fix_with_shizuku)))
        assertEquals(0, working())
        click(string(R.string.fix_all))
        assertEquals(listOf("one tap"), done)

        state = state.copy(oneTapRoot = true)
        composeRule.waitForIdle()
        assertShown(string(R.string.fix_with_root))

        // Busy, it waits, and shows that it's at work.
        state = state.copy(settingUpInOneTap = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.fix_all)).assertIsNotEnabled()
        assertEquals(1, working())

        // What it couldn't is left to do one by one, which it says.
        state = state.copy(settingUpInOneTap = false, oneTapFailed = true)
        composeRule.waitForIdle()
        assertShown(string(R.string.fix_failed), string(R.string.fix_one_by_one))
        assertFalse(shown(string(R.string.fix_all)))
        assertEquals(0, working())
        // A problem, so in the error's color.
        assertEquals(checkNotNull(colors).error, textColor(string(R.string.fix_failed)))
    }

    /** How many things show they're at work. */
    private fun working() = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo), useUnmergedTree = true).fetchSemanticsNodes().size

    /** The color [text] is drawn in. */
    private fun textColor(text: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNode(hasText(text), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        return layouts.single().layoutInput.style.color
    }

    @Test
    fun shizukuStoppedIsSaidWithAWayToStartIt() {
        showList { copy(shizukuStopped = true) }
        click(string(R.string.open_button))
        assertEquals(listOf("shizuku"), done)
        assertShown(string(R.string.fix_one_by_one))

        // Nothing left, there's nothing to do it all with.
        state = state.copy(unapprovedHosts = emptyMap(), canFollowApps = true)
        composeRule.waitForIdle()
        assertEquals(2, checkedOff())
        assertFalse(shown(string(R.string.fix_one_by_one)))
    }

    @Test
    fun theListWaitsForAndroidToSayWhatsBroken() {
        showList { copy(systemStateKnown = false) }
        assertFalse(shown(string(R.string.setup_check_allow)))
        assertShown(string(R.string.fix_title))
    }

    @Test
    fun theFloatingGuideShowsEveryStepAtOnceThenThatItsDone() {
        // Android doesn't say which step the user is on, so none is shown as the one, nor counted.
        state = broken.copy(phone = Phone.SAMSUNG)
        composeRule.setContent { CrosstuneTheme { FloatingGuide(Need.Links, state) } }
        composeRule.waitForIdle()
        assertShown("1", tap(R.string.android_supported_web_addresses), "2", string(R.string.fix_step_switches))
        assertFalse(shown("1/2"))

        state = state.copy(unapprovedHosts = emptyMap())
        composeRule.waitForIdle()
        assertShown(string(R.string.practice_back_to, string(R.string.app_name)))
        assertFalse(shown(string(R.string.fix_step_switches)))
    }

    @Test
    @Config(qualifiers = "w240dp-h135dp")
    // Real text measuring, so the steps take the room they would on a phone.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theFloatingGuideShrinksItsStepsToFitTheSmallWindow() {
        state = broken.copy(phone = Phone.SAMSUNG)
        composeRule.setContent { CrosstuneTheme { FloatingGuide(Need.Links, state) } }
        val window = composeRule.onRoot().getBoundsInRoot()
        val last = composeRule.onNodeWithText(string(R.string.fix_step_switches)).getBoundsInRoot()
        assertTrue("the last step ends at ${last.bottom}, below the window's ${window.bottom}", last.bottom <= window.bottom)
        assertTrue("the last step starts at ${last.left}, left of the window", last.left >= window.left)
        assertTrue("the last step ends at ${last.right}, right of the window's ${window.right}", last.right <= window.right)
        // Drawn smaller, not cut off or left out: each step as wide and as tall as it's laid out, times one
        // shrink for them all, the same across as down, and the steps as tall as the window.
        val texts = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
        val shrinks = texts.fetchSemanticsNodes().indices.map { index ->
            val layouts = mutableListOf<TextLayoutResult>()
            texts[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            val laid = layouts.single().size
            val drawn = texts[index].fetchSemanticsNode().boundsInRoot
            assertTrue("${layouts.single().layoutInput.text} isn't drawn: $drawn", drawn.width > 0f && drawn.height > 0f)
            drawn.width / laid.width to drawn.height / laid.height
        }
        assertTrue(shrinks.size >= 3)
        val shrink = shrinks.first().first
        assertTrue("shrunk by $shrink", shrink > 0.1f && shrink < 0.9f)
        shrinks.forEach { (across, down) ->
            assertEquals(shrink, across, 0.02f)
            assertEquals(shrink, down, 0.02f)
        }
        val steps = composeRule.onNodeWithTag(FLOATING_STEPS_TAG).getBoundsInRoot()
        assertEquals((window.bottom - window.top).value, (steps.bottom - steps.top).value, 1f)
        assertEquals(window.top.value, steps.top.value, 1f)
        // In the middle across.
        assertEquals((window.left + window.right).value / 2, (steps.left + steps.right).value / 2, 1f)
    }

    @Test
    fun theStepsWaitInCrosstuneWhereAndroidAsksInADialogTheGuideWouldCover() {
        // Android 12 and later add links in a dialog with Add at the bottom right, where the floating window goes.
        val s = Build.VERSION_CODES.S
        assertFalse(broken.copy(phone = Phone.PIXEL).guideFloats(Need.Links, s))
        assertFalse(broken.copy(phone = Phone.OTHER).guideFloats(Need.Links, s))
        // Samsung and Xiaomi tick links on a page, and before Android 12 it's one choice: nothing to cover.
        assertTrue(broken.copy(phone = Phone.SAMSUNG).guideFloats(Need.Links, s))
        assertTrue(broken.copy(phone = Phone.XIAOMI).guideFloats(Need.Links, s))
        assertTrue(broken.copy(phone = Phone.PIXEL).guideFloats(Need.Links, Build.VERSION_CODES.R))
        // Every phone asks whether to allow notification access in a dialog, on Samsung too.
        listOf(Phone.PIXEL, Phone.SAMSUNG, Phone.XIAOMI, Phone.OTHER).forEach { assertFalse("$it", broken.copy(phone = it).guideFloats(Need.Follow, s)) }
        assertFalse(broken.copy(phone = Phone.PIXEL).guideFloats(Need.Follow, Build.VERSION_CODES.R))
        // Everything else is a switch or a choice on a page.
        listOf(Need.StopApp(spotify), Need.Microphone, Need.Float, Need.Exact).forEach {
            assertTrue("$it", broken.copy(phone = Phone.PIXEL).guideFloats(it, s))
        }
    }

    @Test
    fun aGuideOfOneStepHasNothingToCount() {
        state = broken.copy(phone = Phone.SAMSUNG)
        composeRule.setContent { CrosstuneTheme { FloatingGuide(Need.Float, state) } }
        composeRule.waitForIdle()
        assertShown(turnOn(R.string.app_name))
        assertFalse(shown("1"))
        assertFalse(shown("1/1"))
    }

    @Test
    fun aPhoneIsKnownByWhoMadeItOrItsBrand() {
        assertEquals(Phone.PIXEL, Phone.of("Google", "google"))
        assertEquals(Phone.SAMSUNG, Phone.of("samsung", "samsung"))
        assertEquals(Phone.XIAOMI, Phone.of("Xiaomi", "POCO"))
        assertEquals(Phone.XIAOMI, Phone.of("Xiaomi", "Redmi"))
        assertEquals(Phone.OTHER, Phone.of("OnePlus", "OnePlus"))
        // A TV is one whoever made it.
        assertEquals(Phone.TV, Phone.of("Google", "google", tv = true))
    }

    @Test
    fun whatsBrokenIsCountedInTheOrderItsFixed() {
        val state = broken.copy(blockingApps = setOf(spotify), microphone = MicAccess.DENIED)
        // The microphone, even turned down for good, is asked where it's used rather than listed.
        assertEquals(listOf(Need.StopApp(spotify), Need.Links, Need.Follow), state.checks().map { it.need })
        assertEquals(3, state.toFix)
        // Not known yet, nothing is.
        assertEquals(0, state.copy(systemStateKnown = false).toFix)
        // With no links to open, only lyrics are left.
        assertEquals(listOf(Need.Follow), state.copy(intercepted = emptySet()).checks().map { it.need })
        assertEquals("app:${spotify.packageName}", Need.StopApp(spotify).key)
        assertEquals("float", Need.Float.key)
        assertEquals("mic", Need.Microphone.key)
        assertEquals("exact", Need.Exact.key)
        assertEquals(false, state.done(Need.Float))
        assertEquals(true, state.done(Need.Exact))
        // The late reminder is the bell. The other rows keep their own pictures.
        assertEquals(R.drawable.ic_notifications_on, Need.Exact.icon())
        assertEquals(R.drawable.ic_recognize, Need.Microphone.icon())
        assertEquals(R.drawable.ic_float, Need.Float.icon())
        assertEquals(R.drawable.ic_lyrics, Need.Follow.icon())
        assertEquals(R.drawable.ic_lyrics, Need.Links.icon())
        assertEquals(R.drawable.ic_lyrics, Need.StopApp(spotify).icon())
    }

    @Test
    fun aLateReminderIsSaidUntilTheExactMinuteIsAllowed() {
        val late = Reminder(minute = 20 * 60, on = true, exact = false)
        val state = broken.copy(reminder = late)
        assertEquals(listOf(Need.Links, Need.Follow, Need.Exact), state.checks().map { it.need })
        assertEquals(false, state.done(Need.Exact))
        assertEquals(3, state.toFix)
        // Known from the app itself, before Android has been asked about the rest.
        assertEquals(1, state.copy(systemStateKnown = false).toFix)
        // On time, or off, there is nothing to allow.
        assertFalse(Need.Exact in state.copy(reminder = late.copy(exact = true)).checks().map { it.need })
        assertEquals(true, state.copy(reminder = late.copy(exact = true)).done(Need.Exact))
        assertFalse(Need.Exact in state.copy(reminder = late.copy(on = false)).checks().map { it.need })
        assertEquals(true, state.copy(reminder = late.copy(on = false)).done(Need.Exact))
        // One thing already allowed still counts the rest, and a done row is not one of them.
        assertEquals(2, state.copy(canFollowApps = true).toFix)
    }

    @Test
    fun aLateReminderSaysSoAndOneTapCannotAllowIt() {
        showList { copy(reminder = Reminder(minute = 20 * 60, on = true, exact = false), canSetUpInOneTap = true) }
        assertShown(string(R.string.practice_reminder_exact), string(R.string.practice_reminder_late), string(R.string.fix_all))
    }

    @Test
    fun onlyALateReminderLeftIsStillOneTapWithShizuku() {
        showList {
            copy(
                reminder = Reminder(minute = 20 * 60, on = true, exact = false),
                canFollowApps = true,
                unapprovedHosts = emptyMap(),
                canSetUpInOneTap = true
            )
        }
        assertShown(string(R.string.practice_reminder_exact), string(R.string.practice_reminder_late), string(R.string.fix_all))
        click(string(R.string.fix_all))
        assertEquals(listOf("one tap"), done)
    }

    @Test
    fun onlyALateReminderIsLeftToDoByHandWithoutShizuku() {
        showList {
            copy(
                reminder = Reminder(minute = 20 * 60, on = true, exact = false),
                canFollowApps = true,
                unapprovedHosts = emptyMap()
            )
        }
        assertShown(string(R.string.practice_reminder_exact), string(R.string.practice_reminder_late), string(R.string.fix_one_by_one))
        assertFalse(shown(string(R.string.fix_all)))
        click(string(R.string.fix_one_by_one))
        assertEquals(listOf("steps exact"), done)
    }

    @Test
    fun theExactMinuteIsOneStepOnAndroidsPage() {
        showSteps(Need.Exact)
        assertShown(string(R.string.practice_reminder_exact), string(R.string.practice_reminder_late), string(R.string.fix_open_settings))
        click(string(R.string.fix_open_settings))
        assertEquals(listOf("open exact"), done)
    }

    @Test
    fun beforeAndroid12OnlyATestLinkSaysTheLinksWork() {
        val old = UiState(intercepted = setOf(MusicService.SPOTIFY), installedSourceApps = listOf(spotify))
        // Android can't say, so neither is marked.
        assertNull(old.linksAllowed)
        assertNull(old.done(Need.StopApp(spotify)))
        // Just turned on, they're known not to be.
        assertEquals(false, old.copy(showLinkSettingsHelper = true).linksAllowed)
        val tested = old.copy(linksTested = setOf(Need.Links.key, Need.StopApp(spotify).key))
        assertEquals(true, tested.linksAllowed)
        assertEquals(true, tested.done(Need.StopApp(spotify)))
        assertEquals(listOf(spotify), old.appsInTheWay)

        assertEquals("https://open.spotify.com/track/$TEST_LINK#$TEST_LINK", testLink(MusicService.SPOTIFY))
        assertEquals(MusicService.SPOTIFY, old.testService(Need.StopApp(spotify)))
        assertEquals(MusicService.SPOTIFY, old.testService(Need.Links))
        assertNull(UiState().testService(Need.Links))
        // An app in the way is tried with a link of its own, when Crosstune opens those, else the first it does.
        val deezer = LinkApp(MusicService.DEEZER.packageName, "Deezer")
        assertEquals(MusicService.DEEZER, old.copy(intercepted = setOf(MusicService.SPOTIFY, MusicService.DEEZER)).testService(Need.StopApp(deezer)))
        assertEquals(MusicService.SPOTIFY, old.testService(Need.StopApp(deezer)))
    }
}
