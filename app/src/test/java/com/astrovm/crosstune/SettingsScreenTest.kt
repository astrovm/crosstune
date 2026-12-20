package com.astrovm.crosstune

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import android.text.format.Formatter
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.unit.DpRect
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import com.astrovm.crosstune.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings, drawn on its own with the state it's in: what it offers signed in, what's wrong with a source, and each page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    /** Back pressed while a dropdown menu is open: it goes to the menu's own window. */
    private fun backOnTheMenu() {
        val window = (composeRule.onNode(isPopup()).fetchSemanticsNode().root as ViewRootForTest).view.rootView
        composeRule.runOnUiThread {
            window.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
            window.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        }
    }

    /** The page of Settings that's open, none for its list; set, another opens. */
    private var page by mutableStateOf<String?>(null)

    private fun show(state: UiState, openSource: String? = null, actions: ScreenActions = ScreenActions()) {
        page = openSource
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, actions, onBack = {}, openSource = page, onOpenSource = { page = it }) } }
        composeRule.waitForIdle()
    }

    private fun open(other: String?) {
        page = other
        composeRule.waitForIdle()
    }

    private val models = listOf(ChatGptModel("gpt-a", "Model A"), ChatGptModel("gpt-b", "Model B"))

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-xxhdpi")
    fun theSignedOutChatGptHintStaysWholeWithLargeGermanText() {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, 2f)
            ) {
                CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "chatgpt") }
            }
        }
        val hint = composeRule.onNodeWithText(string(R.string.chatgpt_use_plan)).performScrollTo()
        val layouts = mutableListOf<TextLayoutResult>()
        hint.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        assertTrue(layouts.single().lineCount > 1)
        assertFalse(layouts.single().hasVisualOverflow)
    }

    @Test
    @Config(qualifiers = "es-w411dp-h891dp-xxhdpi", fontScale = 2f)
    fun aSettingsNameKeepsItsWordsWholeBesideWhatItIsSetToInSpanishAtTheLargestFont() = namesWholeAtTheLargestFont()

    @Test
    @Config(qualifiers = "es-w411dp-h891dp-xxhdpi", fontScale = 3.2f)
    fun aSettingsNameKeepsItsWordsWholeBesideWhatItIsSetToInSpanishAtTheBiggestFontAndroidHas() = namesWholeAtTheLargestFont()

    @Test
    @Config(qualifiers = "de-w320dp-h891dp-xxhdpi", fontScale = 2f)
    fun aSettingsNameKeepsItsWordsWholeBesideWhatItIsSetToInGermanOnANarrowPhone() = namesWholeAtTheLargestFont()

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-xxhdpi", fontScale = 3.2f)
    fun aSettingsNameKeepsItsWordsWholeBesideWhatItIsSetToInGermanAtTheBiggestFontAndroidHas() = namesWholeAtTheLargestFont()

    @Test
    fun theMusicAppRowSaysWhatItIsForWithTheAppItIsSetTo() {
        show(UiState())
        // One button, so a screen reader says both, as the other rows do.
        composeRule.onNodeWithTag(DEFAULT_MENU_TAG).assert(hasText(string(R.string.settings_default_label))).assert(hasText(string(R.string.target_youtube_music)))
    }

    @Test
    fun theMusicAppsMenuTicksTheAppItIsSetToAsTheOtherSettingsDo() {
        val spotify = Destination.Service(MusicService.SPOTIFY)
        val deezer = Destination.Service(MusicService.DEEZER)
        show(UiState(destinations = listOf(spotify, deezer), defaultDestination = deezer))
        composeRule.onNodeWithTag(DEFAULT_MENU_TAG).performClick()
        composeRule.waitForIdle()
        // One tick, by the app it's set to, not its color alone, which says nothing to someone who can't tell it apart.
        composeRule.onAllNodes(hasTestTag(PICKED_TAG), useUnmergedTree = true).assertCountEquals(1)
        composeRule.onNode(hasClickAction() and hasAnyDescendant(hasText(string(R.string.service_spotify))), useUnmergedTree = true).assertIsNotSelected()
        composeRule.onNode(isSelected() and hasAnyDescendant(hasText(string(R.string.target_deezer))) and hasAnyDescendant(hasTestTag(PICKED_TAG)), useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun theMusicAppsMenuListsTheAppsOnThePhoneThenMoreAndClosesOnAPick() {
        val spotify = Destination.Service(MusicService.SPOTIFY)
        val deezer = Destination.Service(MusicService.DEEZER)
        val tidal = Destination.Service(MusicService.TIDAL)
        val picked = mutableListOf<Destination>()
        show(
            UiState(destinations = listOf(spotify, deezer, tidal), defaultDestination = deezer, installed = setOf(MusicService.SPOTIFY)),
            actions = ScreenActions(onTargetChange = { picked += it })
        )
        val more = string(R.string.more_button)
        val tidalName = string(R.string.target_tidal)
        // The app it's set to shows by its icon beside its name.
        composeRule.onNodeWithTag("destination-icon:DEEZER", useUnmergedTree = true).assertExists()
        fun open() {
            composeRule.onNodeWithTag(DEFAULT_MENU_TAG).performClick()
            composeRule.waitForIdle()
        }
        // The apps on the phone and the one it's set to; the rest wait behind More.
        open()
        composeRule.onNodeWithText(string(R.string.service_spotify)).assertExists()
        composeRule.onNodeWithText(tidalName).assertDoesNotExist()
        composeRule.onNodeWithText(more).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(more).assertDoesNotExist()
        composeRule.onNodeWithText(tidalName).performClick()
        composeRule.waitForIdle()
        // Picked, the menu closes; opened again, it's short again.
        assertEquals(listOf<Destination>(tidal), picked)
        composeRule.onNodeWithText(tidalName).assertDoesNotExist()
        open()
        composeRule.onNodeWithText(more).assertExists()
        composeRule.onNodeWithText(tidalName).assertDoesNotExist()
    }

    @Test
    fun aShortValueStaysBesideItsSettingAtTheUsualFont() {
        show(UiState())
        val name = composeRule.onNodeWithText(string(R.string.setting_language), useUnmergedTree = true).performScrollTo().getBoundsInRoot()
        val density = composeRule.density
        val values = composeRule.onAllNodesWithText(string(R.string.language_system_default), useUnmergedTree = true).fetchSemanticsNodes()
            .map { node -> with(density) { node.boundsInRoot.let { DpRect(it.left.toDp(), it.top.toDp(), it.right.toDp(), it.bottom.toDp()) } } }
        // On the same line, at the right.
        assertTrue("$name, $values", values.any { value -> value.top < name.bottom && value.bottom > name.top && value.left >= name.right })
    }

    @Test
    fun theLanguageMenuMarksEachLanguageWithItsFlag() {
        show(UiState())
        composeRule.onNodeWithText(string(R.string.setting_language)).performScrollTo().performClick()
        composeRule.waitForIdle()
        val flags = AppLanguage.tags.mapNotNull(AppLanguage::flag)
        assertTrue(flags.isNotEmpty())
        for (flag in flags) assertTrue(flag, composeRule.onAllNodesWithText(flag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        backOnTheMenu()
        composeRule.waitForIdle()
        composeRule.onAllNodes(isPopup()).assertCountEquals(0)
    }

    @Test
    fun theLanguagesLeftUntranslatedAreMarkedWithTheirFlagsToo() {
        // Over the words, where it's set.
        composeRule.setContent { CrosstuneTheme { UntranslatedRow(emptySet(), {}) } }
        composeRule.onNodeWithText(string(R.string.setting_untranslated)).performClick()
        composeRule.waitForIdle()
        val flags = AppLanguage.untranslatedTags.mapNotNull(AppLanguage::flag)
        assertTrue(flags.isNotEmpty())
        for (flag in flags) assertTrue(flag, composeRule.onAllNodesWithText(flag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun theLanguagesLeftUntranslatedShowByNameAndATapAddsOrTakesOneAwayWhileTheListStaysOpenTillBack() {
        var untranslated by mutableStateOf(emptySet<String>())
        val kept = mutableListOf<Set<String>>()
        composeRule.setContent { CrosstuneTheme { UntranslatedRow(untranslated) { kept += it; untranslated = it } } }
        val row = composeRule.onNode(hasText(string(R.string.setting_untranslated)) and hasClickAction())
        row.assert(hasText(string(R.string.untranslated_none)))
        row.performClick()
        composeRule.waitForIdle()
        fun pick(tag: String) {
            composeRule.onNode(hasText(AppLanguage.displayName(tag)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performClick()
            composeRule.waitForIdle()
        }
        pick("de")
        pick("en")
        // In the order they're offered, whichever was picked first.
        row.assert(hasText("${AppLanguage.displayName("en")}, ${AppLanguage.displayName("de")}"))
        pick("de")
        assertEquals(listOf(setOf("de"), setOf("de", "en"), setOf("en")), kept)
        row.assert(hasText(AppLanguage.displayName("en")))
        backOnTheMenu()
        composeRule.waitForIdle()
        composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).assertCountEquals(0)
    }

    @Test
    fun theLanguageMenuOffersThePhonesAndEachLanguageByItsOwnName() {
        show(UiState())
        val row = composeRule.onNode(hasText(string(R.string.setting_language)) and hasClickAction())
        row.performScrollTo().performClick()
        composeRule.waitForIdle()
        val choice = SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
        composeRule.onNode(choice and isSelected() and hasText(string(R.string.language_system_default))).assertExists()
        for (tag in AppLanguage.tags) composeRule.onNode(choice and hasText(AppLanguage.displayName(tag))).assertExists()
    }

    @Test
    fun theLanguageRowShowsTheAppsOwnLanguageOnceOneIsSet() {
        context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags("de")
        show(UiState())
        composeRule.onNode(hasText(string(R.string.setting_language)) and hasClickAction()).performScrollTo().assert(hasText(AppLanguage.displayName("de")))
        // Beside it, the chevron that says the row opens a menu.
        assertTrue(composeRule.onRoot().captureToImage().toPixelMap().drawsIn(chevronAfter(AppLanguage.displayName("de"))))
    }

    @Test
    fun theLanguagesLeftUntranslatedEndInAChevronThatSaysTheRowOpensAMenu() {
        composeRule.setContent { CrosstuneTheme { UntranslatedRow(emptySet(), {}) } }
        composeRule.waitForIdle()
        assertTrue(composeRule.onRoot().captureToImage().toPixelMap().drawsIn(chevronAfter(string(R.string.untranslated_none))))
    }

    /** Every setting with what it's set to beside it: its name a line a word at most, never broken inside one. */
    private fun namesWholeAtTheLargestFont() {
        // At the font the test is set to, grown as Android grows it.
        show(UiState())
        // Each where it is: the app songs open in, what a link does, and the switches, each beside its row's words or over them.
        val names = listOf(
            null to listOf(
                R.string.settings_default_label, R.string.setting_link_opens, R.string.settings_links_title,
                R.string.setting_theme, R.string.setting_color, R.string.setting_language, R.string.settings_visuals_title, R.string.setting_playing_bar,
                R.string.setting_auto_report
            ),
            "visuals" to listOf(R.string.setting_visuals_change)
        )
        for ((on, id) in names.flatMap { (on, ids) -> ids.map { on to it } }) {
            open(on)
            val name = string(id)
            val node = composeRule.onAllNodesWithText(name, useUnmergedTree = true).onFirst().performScrollTo()
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            val layout = layouts.single()
            // A line ends only where a word does, or after a hyphen, as in "Song-Probleme"; or inside a word
            // wider than the whole row, as "automáticamente" is at the biggest font, which nothing could fit.
            val input = layout.layoutInput
            val row = with(input.density) { (composeRule.onRoot().getBoundsInRoot().right - 40.dp).toPx() }
            fun widerThanTheRow(word: String) = Paragraph(word, input.style, Constraints(), input.density, input.fontFamilyResolver, input.defaultLocaleList).maxIntrinsicWidth > row
            val pieces = name.split(' ', '-').size
            val ends = (0 until layout.lineCount - 1).map { line -> name.substring(0, layout.getLineEnd(line, visibleEnd = true)).trimEnd() }
            val inWords = ends.filterNot { end -> end.isEmpty() || end.endsWith('-') || name.getOrNull(end.length) == ' ' }
            val word = { end: String -> end.substringAfterLast(' ') + name.substring(end.length).substringBefore(' ') }
            assertTrue("\"$name\" breaks as ${ends.map { it.takeLast(6) }}", inWords.all { widerThanTheRow(word(it)) } && layout.lineCount <= pieces + inWords.size)
            assertFalse("\"$name\" is cut short", layout.isLineEllipsized(layout.lineCount - 1))
            // And every line is inside the name's room, none cut off at its edge.
            val widest = (0 until layout.lineCount).maxOf { layout.getLineRight(it) }
            assertTrue("\"$name\" is $widest px wide in ${layout.size.width} px", widest <= layout.size.width + 0.5f && !layout.didOverflowHeight)
        }
    }

    @Test
    fun signedInWithChatGptTheAccountsModelsAndWhereToTranslateAreOffered() {
        val picked = mutableListOf<String>()
        val translated = mutableListOf<Boolean>()
        show(
            UiState(chatGpt = ChatGptState(email = "me@example.com", models = models, model = "gpt-b"), learning = Learning(into = "fr", untranslated = setOf("es"))),
            actions = ScreenActions(onChatGptModelChange = { picked += it }, onChatGptTranslationChange = { translated += it })
        )
        open("chatgpt")
        composeRule.onNodeWithText(string(R.string.chatgpt_model)).performScrollTo()
        composeRule.onNodeWithText("Model B").assertExists()
        composeRule.onNodeWithText("Model B").performClick()
        composeRule.onNodeWithText("Model A").performClick()
        assertEquals(listOf("gpt-a"), picked)
    }

    @Test
    fun aModelTheAccountDoesNotOfferOrOneWithNoAccountIsNotShown() {
        show(UiState(chatGpt = ChatGptState(email = "me@example.com", models = models, model = "gone")), openSource = "chatgpt")
        composeRule.onNodeWithText("me@example.com").assertExists()
        composeRule.onNodeWithText(string(R.string.chatgpt_model)).assertDoesNotExist()
    }

    @Test
    fun withoutAnAccountThereIsNoModelAndNoChoiceOfTranslator() {
        show(UiState(chatGpt = ChatGptState(models = models, model = "gpt-a")), openSource = "chatgpt")
        composeRule.onNodeWithText(string(R.string.chatgpt_use_plan)).assertExists()
        composeRule.onNodeWithText(string(R.string.chatgpt_model)).assertDoesNotExist()
    }

    @Test
    fun theFirstSignInSaysTheAiFeaturesNowUseThePlan() {
        var dismissed = 0
        show(UiState(chatGpt = ChatGptState(email = "me@example.com", welcome = true)), actions = ScreenActions(onDismissChatGptWelcome = { dismissed++ }))
        composeRule.onNodeWithText(string(R.string.chatgpt_welcome_title)).assertExists()
        composeRule.onNodeWithText(string(R.string.chatgpt_welcome_message)).assertExists()
        composeRule.onNodeWithText(string(R.string.got_it_button)).performClick()
        assertEquals(1, dismissed)
    }

    @Test
    fun signedOutTheChatGptPageSaysWhyTheLastSignInFailedAndWaitsForTheBrowserWithCancel() {
        var state by mutableStateOf(UiState(chatGpt = ChatGptState(problem = ChatGptSignInResult.DECLINED)))
        var signIns = 0
        var cancels = 0
        composeRule.setContent {
            CrosstuneTheme { SettingsScreen(state, ScreenActions(onSignInWithChatGpt = { signIns++ }, onCancelChatGptSignIn = { cancels++ }), onBack = {}, openSource = "chatgpt") }
        }
        composeRule.onNodeWithText(string(R.string.chatgpt_declined)).assertExists()
        composeRule.onNodeWithText(string(R.string.chatgpt_failed)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.chatgpt_manage_usage)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.chatgpt_sign_out)).assertDoesNotExist()
        composeRule.onNode(hasText(string(R.string.chatgpt_continue)) and hasClickAction()).performClick()
        assertEquals(1, signIns)
        state = UiState(chatGpt = ChatGptState(problem = ChatGptSignInResult.FAILED))
        composeRule.onNodeWithText(string(R.string.chatgpt_failed)).assertExists()
        composeRule.onNodeWithText(string(R.string.chatgpt_declined)).assertDoesNotExist()
        // While the browser's open: a spinner and Cancel, not the button.
        val spinning = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        composeRule.onAllNodes(spinning).assertCountEquals(0)
        state = UiState(chatGpt = ChatGptState(signingIn = true))
        composeRule.onAllNodes(spinning).assertCountEquals(1)
        composeRule.onNodeWithText(string(R.string.chatgpt_continue)).assertDoesNotExist()
        composeRule.onNode(hasText(string(R.string.cancel_button)) and hasClickAction()).performClick()
        assertEquals(1, cancels)
    }

    @Test
    fun signedInTheChatGptPageSignsOutAndOpensTheUsageInsteadOfSigningIn() {
        var signOuts = 0
        var state by mutableStateOf(UiState(chatGpt = ChatGptState(email = "me@example.com")))
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(onSignOutOfChatGpt = { signOuts++ }), onBack = {}, openSource = "chatgpt") } }
        composeRule.onNodeWithText(string(R.string.chatgpt_continue)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.chatgpt_use_plan)).assertDoesNotExist()
        composeRule.onNode(hasText(string(R.string.chatgpt_manage_usage)) and hasClickAction()).assertExists()
        composeRule.onNode(hasText(string(R.string.chatgpt_sign_out)) and hasClickAction()).performClick()
        assertEquals(1, signOuts)
        // ChatGPT's logo stands before the address, and the space after it; signed out, the words start where it would.
        val address = composeRule.onNodeWithText("me@example.com").fetchSemanticsNode().boundsInRoot.left
        state = UiState()
        val words = composeRule.onNodeWithText(string(R.string.chatgpt_use_plan)).fetchSemanticsNode().boundsInRoot.left
        assertEquals(with(composeRule.density) { 40.dp.toPx() }, address - words, 1f)
    }

    @Test
    fun anUnknownPageIsTheList() {
        show(UiState(), openSource = "nowhere")
        composeRule.onNodeWithText(string(R.string.settings_title)).assertExists()
    }

    @Test
    fun eachRowOfTheListOpensItsPageAndBackReturnsToTheList() {
        show(UiState())
        // Each page by something only it has.
        val pages = listOf(
            R.string.settings_links_title to R.string.settings_custom_title,
            R.string.settings_visuals_title to R.string.setting_visuals_change,
            R.string.offline to R.string.setting_offline_likes,
            R.string.settings_chatgpt_title to R.string.chatgpt_use_plan,
            R.string.settings_about_title to R.string.settings_version
        )
        for ((row, inside) in pages) {
            composeRule.onNodeWithText(string(inside)).assertDoesNotExist()
            composeRule.onNode(hasText(string(row)) and hasClickAction()).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(string(inside)).assertExists()
            composeRule.onNodeWithTag(DEFAULT_MENU_TAG).assertDoesNotExist()
            composeRule.onNodeWithContentDescription(string(R.string.back_button)).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(DEFAULT_MENU_TAG).assertExists()
        }
    }

    @Test
    fun aPageOpenedFromAPageGoesBackToItNotToTheList() {
        show(UiState())
        composeRule.onNode(hasText(string(R.string.settings_links_title)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("sources", page)
        composeRule.onNodeWithText(string(MusicService.SPOTIFY.labelRes)).performClick()
        composeRule.waitForIdle()
        assertEquals(MusicService.SPOTIFY.name, page)
        for (above in listOf("sources", null)) {
            composeRule.onNodeWithContentDescription(string(R.string.back_button)).performClick()
            composeRule.waitForIdle()
            assertEquals(above, page)
        }
        // The licences from About.
        open("about")
        composeRule.onNode(hasText(string(R.string.settings_licenses)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("licenses", page)
        composeRule.onNodeWithContentDescription(string(R.string.back_button)).performClick()
        composeRule.waitForIdle()
        assertEquals("about", page)
    }

    @Test
    fun theLicencesAreOneRoundedBoxWithAHairlineBetweenWorksThatEndsUnderTheLastLicenceOpened() {
        var group = Color.Unspecified
        val cache = LicenseCache()
        page = LICENSES_PAGE
        composeRule.setContent {
            CrosstuneTheme {
                group = MaterialTheme.colorScheme.surfaceContainerLow
                SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = page, onOpenSource = { page = it }, licenseCache = cache)
            }
        }
        val works = Notices.all.map { it.name }
        fun row(name: String) = composeRule.onNode(hasText(name) and hasClickAction()).fetchSemanticsNode().boundsInRoot
        fun pixels() = composeRule.onRoot().captureToImage().toPixelMap()
        composeRule.waitUntilRunningMain(10_000) { composeRule.onAllNodes(hasText(works.first()) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        var image = pixels()
        val top = row(works.first())
        // A pixel in from each side: outside a round corner, inside a square one.
        val (left, right) = top.left.toInt() + 1 to top.right.toInt() - 2
        // The first work's top corners are round, its bottom ones square, and no hairline is over it.
        assertNotEquals(group, image[left, top.top.toInt() + 1])
        assertNotEquals(group, image[right, top.top.toInt() + 1])
        assertEquals(group, image[left, top.bottom.toInt() - 2])
        assertEquals(group, image[right, top.bottom.toInt() - 2])
        val second = row(works[1])
        val hairline = image[second.center.x.toInt(), second.top.toInt() - 1]
        assertNotEquals(group, hairline)
        assertNotEquals(hairline, image[top.center.x.toInt(), top.top.toInt() - 1])
        // The last work closes the box.
        val list = composeRule.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText(works.last()) and hasClickAction())
        image = pixels()
        var end = row(works.last())
        assertEquals(group, image[left, end.top.toInt() - 2])
        assertNotEquals(group, image[left, end.bottom.toInt() - 1])
        assertNotEquals(group, image[right, end.bottom.toInt() - 1])
        // Opened, its licence goes on in the box, which ends under the licence instead.
        composeRule.onNode(hasText(works.last()) and hasClickAction()).performClick()
        val pieces = LicenseCache.split(Notices.all.last())
        // It's split off the main thread.
        composeRule.waitUntilRunningMain(10_000) { cache.pieces(works.last()) != null }
        composeRule.waitForIdle()
        image = pixels()
        end = row(works.last())
        assertEquals(group, image[left, end.bottom.toInt() - 2])
        assertEquals(group, image[right, end.bottom.toInt() - 2])
        // Each piece is spaced from the paragraph before and after it, and the last one from the box's end.
        assertTrue(pieces.any { it.starts } && pieces.any { !it.starts } && pieces.any { it.ends } && pieces.any { !it.ends })
        val dp = composeRule.density.density
        pieces.forEachIndexed { at, unit ->
            list.performScrollToNode(hasText(unit.text))
            val node = composeRule.onNodeWithText(unit.text).fetchSemanticsNode()
            val layout = mutableListOf<TextLayoutResult>()
            check(checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(layout))
            val spacing = (if (unit.starts) 4 else 0) + (if (at == pieces.lastIndex) 16 else if (unit.ends) 4 else 0)
            assertEquals(unit.text, spacing * dp, node.boundsInRoot.height - layout.single().size.height, 1f)
        }
        image = pixels()
        val text = composeRule.onNodeWithText(pieces.last().text).fetchSemanticsNode().boundsInRoot
        assertEquals(group, image[left, text.top.toInt() + 1])
        assertNotEquals(group, image[left, text.bottom.toInt() - 1])
        assertNotEquals(group, image[right, text.bottom.toInt() - 1])
    }

    @Test
    fun eachLicenceRowEndsInAChevronThatPointsDownToOpenItAndUpOnceItIs() {
        val cache = LicenseCache()
        page = LICENSES_PAGE
        composeRule.setContent {
            CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = page, onOpenSource = { page = it }, licenseCache = cache) }
        }
        val work = Notices.all.first().name
        val row = composeRule.onNode(hasText(work) and hasClickAction())
        composeRule.waitUntilRunningMain(10_000) { composeRule.onAllNodes(hasText(work) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        // At the row's end, inside its 20dp of padding.
        fun chevron(): IntRect {
            val bounds = row.fetchSemanticsNode().boundsInRoot
            return chevronAt(bounds.right - with(composeRule.density) { 40.dp.toPx() }, bounds.center.y, 20.dp)
        }
        var image = composeRule.onRoot().captureToImage().toPixelMap()
        assertTrue(image.drawsIn(chevron()))
        assertEquals(false to true, image.overAndUnder(chevron()))
        row.performClick()
        composeRule.waitUntilRunningMain(10_000) { cache.pieces(work) != null }
        composeRule.waitForIdle()
        image = composeRule.onRoot().captureToImage().toPixelMap()
        assertEquals(true to false, image.overAndUnder(chevron()))
    }

    /** The square a chevron [size] wide is drawn in, from [left] and centered on [middle]. */
    private fun chevronAt(left: Float, middle: Float, size: Dp): IntRect {
        val side = with(composeRule.density) { size.roundToPx() }
        val top = (middle - side / 2f).roundToInt()
        return IntRect(left.roundToInt(), top, left.roundToInt() + side, top + side)
    }

    /** Where a menu's chevron is, just after the [words] that say what it's set to: 2dp past them and 16dp wide. */
    private fun chevronAfter(words: String): IntRect {
        val text = composeRule.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        return chevronAt(text.right + with(composeRule.density) { 2.dp.toPx() }, text.center.y, 16.dp)
    }

    /**
     * Whether something is drawn in [square]: a pixel that isn't the color of its corner, which a chevron never reaches.
     * The square has to be on screen: past an edge, a pixel map reads on into its next row.
     */
    private fun PixelMap.drawsIn(square: IntRect): Boolean {
        assertTrue("$square is off the screen", square.left >= 0 && square.top >= 0 && square.right <= width && square.bottom <= height)
        val ground = this[square.left, square.top]
        return (square.left until square.right).any { x -> (square.top until square.bottom).any { y -> this[x, y] != ground } }
    }

    /** Down the middle of the chevron in [square], whether it's drawn over the center and under it. Pointing down, it's only under. */
    private fun PixelMap.overAndUnder(square: IntRect): Pair<Boolean, Boolean> {
        val ground = this[square.left, square.top]
        fun drawn(from: Float, to: Float) =
            ((square.top + square.height * from).roundToInt()..(square.top + square.height * to).roundToInt()).any { this[square.center.x, it] != ground }
        return drawn(0.4f, 0.46f) to drawn(0.54f, 0.6f)
    }

    @Test
    fun whatALinkDoesIsOneAnswerThatNamesTheMusicApp() {
        val shows = mutableListOf<Boolean>()
        val plays = mutableListOf<Boolean>()
        var state by mutableStateOf(UiState())
        val actions = ScreenActions(
            onShowInCrosstuneFirstChange = { shows += it; state = state.copy(linksInCrosstune = it) },
            onPlayRightAwayChange = { plays += it; state = state.copy(playRightAway = it) }
        )
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, actions, onBack = {}) } }
        val row = composeRule.onNode(hasText(string(R.string.setting_link_opens)) and hasClickAction())
        fun pick(answer: String) {
            row.performClick()
            composeRule.waitForIdle()
            composeRule.onAllNodesWithText(answer).onLast().performClick()
            composeRule.waitForIdle()
        }
        val app = string(R.string.target_youtube_music)
        // Straight to the app at first, named, as it's the user's pick, not Crosstune's.
        row.assert(hasText(string(R.string.link_plays_in, app)))
        // Each answer changes only what differs.
        pick(string(R.string.link_shows))
        assertEquals(listOf(true) to listOf(false), shows to plays)
        // The row says the answer picked, not the one that also plays.
        row.assert(hasText(string(R.string.link_shows)))
        pick(string(R.string.link_shows_and_plays))
        assertEquals(listOf(true) to listOf(false, true), shows to plays)
        row.assert(hasText(string(R.string.link_shows_and_plays)))
        pick(string(R.string.link_plays_in, app))
        assertEquals(listOf(true, false) to listOf(false, true), shows to plays)
        // A search in the app isn't offered, though one set before shows, and stays an answer till another is picked.
        composeRule.onNodeWithText(string(R.string.search_in_destination, app)).assertDoesNotExist()
        state = state.copy(playRightAway = false)
        composeRule.waitForIdle()
        row.assert(hasText(string(R.string.search_in_destination, app)))
        pick(string(R.string.search_in_destination, app))
        assertEquals(listOf(true, false) to listOf(false, true), shows to plays)
    }

    /** Shows the theme row over [state], and gives what picking an answer from it asks for: the looks and the blacks. */
    private fun pickTheme(state: UiState, answer: Int): Pair<List<ThemeMode>, List<Boolean>> {
        val looks = mutableListOf<ThemeMode>()
        val blacks = mutableListOf<Boolean>()
        show(state, actions = ScreenActions(onThemeChange = { looks += it }, onPureBlackChange = { blacks += it }))
        composeRule.onNode(hasText(string(R.string.setting_theme)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(string(answer)).onLast().performClick()
        composeRule.waitForIdle()
        return looks to blacks
    }

    @Test
    fun pureBlackIsOneOfTheLooksAndADarkOne() {
        assertEquals(listOf(ThemeMode.DARK) to listOf(true), pickTheme(UiState(), R.string.setting_pure_black))
    }

    @Test
    fun pureBlackShowsAsThePickedLook() {
        show(UiState(theme = ThemeMode.DARK, pureBlack = true))
        composeRule.onNode(hasText(string(R.string.setting_theme)) and hasClickAction()).assert(hasText(string(R.string.setting_pure_black)))
    }

    @Test
    fun fromPureBlackPlainDarkOnlyTakesTheBlackAway() {
        assertEquals(emptyList<ThemeMode>() to listOf(false), pickTheme(UiState(theme = ThemeMode.DARK, pureBlack = true), R.string.theme_dark))
    }

    @Test
    fun fromPureBlackLightChangesTheLookAndTakesTheBlackAway() {
        assertEquals(listOf(ThemeMode.LIGHT) to listOf(false), pickTheme(UiState(theme = ThemeMode.DARK, pureBlack = true), R.string.theme_light))
    }

    @Test
    fun blackSetBeforeWithThePhonesLookShowsAsThePhonesLookAndStaysWhenItsPickedAgain() {
        val before = UiState(theme = ThemeMode.SYSTEM, pureBlack = true)
        assertEquals(emptyList<ThemeMode>() to emptyList<Boolean>(), pickTheme(before, R.string.language_system_default))
        composeRule.onNodeWithText(string(R.string.setting_pure_black)).assertDoesNotExist()
        composeRule.onNode(hasText(string(R.string.setting_theme)) and hasClickAction()).assert(hasText(string(R.string.language_system_default)))
    }

    @Test
    fun blackSetBeforeWithThePhonesLookTurnsDarkWhenPureBlackIsPicked() {
        assertEquals(listOf(ThemeMode.DARK) to emptyList<Boolean>(), pickTheme(UiState(theme = ThemeMode.SYSTEM, pureBlack = true), R.string.setting_pure_black))
    }

    private val paletteNames = mapOf(
        Palette.WALLPAPER to R.string.palette_wallpaper, Palette.VIOLET to R.string.palette_violet, Palette.OCEAN to R.string.palette_ocean,
        Palette.FOREST to R.string.palette_forest, Palette.SUNSET to R.string.palette_sunset, Palette.ROSE to R.string.palette_rose
    )

    @Test
    fun eachColorsSwatchIsItInTheLookTheAppHasNowRingedAndTickedWhenPicked() = swatchesShowTheirColors()

    @Test
    @Config(sdk = [31])
    fun fromAndroid12TheWallpapersSwatchIsAndroidsColorForIt() = swatchesShowTheirColors()

    @Test
    @Config(sdk = [30])
    fun beforeAndroid12AndroidSharesNoWallpaperColorsSoThereIsNoSwatchForThem() {
        show(UiState(palette = Palette.OCEAN))
        composeRule.onNodeWithContentDescription(string(R.string.palette_wallpaper)).assertDoesNotExist()
        for (palette in Palette.entries - Palette.WALLPAPER) composeRule.onNodeWithContentDescription(string(paletteNames.getValue(palette))).assertExists()
    }

    /** Each swatch, in the dark and in the light, against the color it stands for; Ocean picked, by its ring and tick. */
    private fun swatchesShowTheirColors() {
        var dark by mutableStateOf(true)
        val picked = mutableListOf<Palette>()
        var colors: ColorScheme? = null
        composeRule.setContent {
            CrosstuneTheme(darkTheme = dark) {
                colors = MaterialTheme.colorScheme
                SettingsScreen(UiState(palette = Palette.OCEAN), ScreenActions(onPaletteChange = { picked += it }), onBack = {})
            }
        }
        val px = { dp: Int -> with(composeRule.density) { dp.dp.toPx() } }
        for (look in listOf(true, false)) {
            dark = look
            composeRule.onNodeWithContentDescription(string(R.string.palette_ocean)).performScrollTo()
            val image = composeRule.onRoot().captureToImage().toPixelMap()
            val onSurface = checkNotNull(colors).onSurface
            for (palette in Palette.entries) {
                val swatch = composeRule.onNodeWithContentDescription(string(paletteNames.getValue(palette)))
                val box = swatch.fetchSemanticsNode().boundsInRoot
                val accent = if (look) palette.dark else palette.light
                val color = if (palette != Palette.WALLPAPER) accent.primary
                else (if (look) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).primary
                // Under the tick, inside the round.
                assertEquals("$palette, dark $look", color, image[box.center.x.toInt(), (box.center.y + px(13)).toInt()])
                val tick = (-px(9).toInt()..px(9).toInt()).any { dx ->
                    (-px(9).toInt()..px(9).toInt()).any { dy -> image[box.center.x.toInt() + dx, box.center.y.toInt() + dy] == accent.onPrimary }
                }
                // The ring, at the round's edge: the row's own ground where it's not picked.
                val ring = image[box.center.x.toInt(), (box.top + px(1)).toInt()]
                val ground = image[box.center.x.toInt(), (box.top - px(2)).toInt()]
                if (palette == Palette.OCEAN) {
                    swatch.assertIsSelected()
                    assertTrue("$palette, dark $look", tick && ring == onSurface)
                } else {
                    swatch.assertIsNotSelected()
                    assertFalse("$palette, dark $look", tick)
                    assertEquals("$palette, dark $look", ground, ring)
                }
            }
        }
        composeRule.onNodeWithContentDescription(string(R.string.palette_forest)).performClick()
        assertEquals(listOf(Palette.FOREST), picked)
    }

    @Test
    fun onATvOnlyTheAppsAndSitesAddedByHandHaveAPage() {
        show(UiState(phone = Phone.TV))
        composeRule.onNodeWithText(string(R.string.settings_links_title)).assertDoesNotExist()
        composeRule.onNode(hasText(string(R.string.settings_custom_title)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("sources", page)
        composeRule.onNodeWithText(string(R.string.settings_custom_title)).assertExists()
        composeRule.onNodeWithText(string(R.string.settings_links_title)).assertDoesNotExist()
        composeRule.onNodeWithText(string(MusicService.SPOTIFY.labelRes)).assertDoesNotExist()
    }

    @Test
    fun linksThatCantReachCrosstuneMarkTheirPagesRowOnAPhoneOnly() {
        val blocked = UiState(intercepted = setOf(MusicService.TIDAL), unapprovedHosts = mapOf(MusicService.TIDAL to listOf("tidal.com")))
        var state by mutableStateOf(blocked)
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(), onBack = {}) } }
        composeRule.onNodeWithContentDescription(string(R.string.setup_not_allowed)).assertExists()
        // A TV has nowhere to allow them in, so nothing to fix.
        state = blocked.copy(phone = Phone.TV)
        composeRule.onNodeWithContentDescription(string(R.string.setup_not_allowed)).assertDoesNotExist()
        state = UiState()
        composeRule.onNodeWithContentDescription(string(R.string.setup_not_allowed)).assertDoesNotExist()
    }

    @Test
    fun settingsSayHowMuchRoomWhatsKeptOfflineTakesAsItGrows() {
        var state by mutableStateOf(UiState(offlineUsedBytes = 0))
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(), onBack = {}, openSource = page, onOpenSource = { page = it }) } }
        val used = { bytes: Long -> string(R.string.setting_offline_space_used, Formatter.formatShortFileSize(context, bytes)) }
        // Nothing kept, the row is its name alone.
        val row = composeRule.onNode(hasText(string(R.string.offline)) and hasClickAction())
        row.performScrollTo().assertTextEquals(string(R.string.offline))
        // Kept songs fetched while it's open show at once.
        state = state.copy(offlineUsedBytes = 3_500_000)
        row.assertTextEquals(string(R.string.offline), used(3_500_000))
        // Its page says it too, under the room it may take.
        composeRule.onNode(hasText(string(R.string.offline)) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(string(R.string.setting_offline_space)).assertExists()
        composeRule.onNodeWithText(used(3_500_000)).assertExists()
        // Nothing kept, the page says nothing of it either.
        state = state.copy(offlineUsedBytes = 0)
        composeRule.onNodeWithContentDescription(string(R.string.setting_offline_space)).assertExists()
        composeRule.onNodeWithText(used(0)).assertDoesNotExist()
    }

    @Test
    fun wakingForSpotifysNextSongIsOfferedOnlyWithoutAScreenLock() {
        var state by mutableStateOf(UiState(lockless = false))
        val wakes = mutableListOf<Boolean>()
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(onWakesForNextSongChange = { wakes += it }), onBack = {}) } }
        val wake = hasText(string(R.string.setting_wakes_for_next_song))
        composeRule.onNode(wake).assertDoesNotExist()
        state = UiState(lockless = true)
        composeRule.onNode(wake and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf(true), wakes)
    }

    @Test
    fun theListHasNothingAboutTranslationsWhichAreSetOverTheWords() {
        show(UiState(learning = Learning(translation = true)))
        composeRule.onNodeWithText(string(R.string.setting_translate_into)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.setting_untranslated)).assertDoesNotExist()
    }

    @Test
    fun signedInWithChatGptItsRowNamesTheAccount() {
        var state by mutableStateOf(UiState())
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(), onBack = {}) } }
        val row = composeRule.onNode(hasText(string(R.string.settings_chatgpt_title)) and hasClickAction())
        // Signed out, the row is its name alone.
        row.performScrollTo().assertTextEquals(string(R.string.settings_chatgpt_title))
        state = UiState(chatGpt = ChatGptState(email = "fan@example.com"))
        row.assertTextEquals(string(R.string.settings_chatgpt_title), "fan@example.com")
    }

    @Test
    fun whatASongNotFoundDoesIsAlwaysOnTheListAskingUntilAnAnswerIsKept() {
        var state by mutableStateOf(UiState())
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(onNotFoundActionChange = { state = state.copy(notFoundAction = it) }), onBack = {}) } }
        // Asking at first, and it says so.
        val row = composeRule.onNode(hasText(string(R.string.setting_not_found)) and hasClickAction())
        row.performScrollTo().assertTextEquals(string(R.string.setting_not_found), string(R.string.not_found_ask))
        // An answer is kept here, and changed back to asking here too.
        row.performClick()
        composeRule.onAllNodesWithText(string(R.string.not_found_search)).onLast().performClick()
        composeRule.waitForIdle()
        assertEquals(NotFoundAction.SEARCH, state.notFoundAction)
        row.assertTextEquals(string(R.string.setting_not_found), string(R.string.not_found_search))
        row.performClick()
        composeRule.onAllNodesWithText(string(R.string.not_found_ask)).onLast().performClick()
        composeRule.waitForIdle()
        assertEquals(NotFoundAction.ASK, state.notFoundAction)
        row.assertTextEquals(string(R.string.setting_not_found), string(R.string.not_found_ask))
    }

    @Test
    fun everyTwoRowsOfAboutHaveAHairlineBetweenThem() {
        show(UiState(autoReports = true), openSource = "about")
        composeRule.onNodeWithText(string(R.string.privacy_policy)).performScrollTo()
        val rows = listOf(
            string(R.string.privacy_policy),
            string(R.string.settings_licenses)
        ).map { composeRule.onNode(hasText(it) and hasClickAction()).getBoundsInRoot() }
        // Each row ends where the hairline under it starts, and the next starts where it ends.
        assertEquals(listOf(DividerDefaults.Thickness), rows.zipWithNext { above, below -> below.top - above.bottom })
        // What's reported without asking is set on the list, beside the report made by hand, not here.
        composeRule.onNodeWithText(string(R.string.setting_auto_report)).assertDoesNotExist()
        open(null)
        // Both read once the list has stopped where the lower one shows.
        val auto = composeRule.onNodeWithText(string(R.string.setting_auto_report)).performScrollTo().getBoundsInRoot()
        val report = composeRule.onNode(hasText(string(R.string.report_problem)) and hasClickAction()).getBoundsInRoot()
        assertEquals(DividerDefaults.Thickness, auto.top - report.bottom)
    }

    @Test
    fun aPageIsDeeperThanTheOneThatOpensItSoItSlidesInOverIt() {
        assertEquals(listOf(0, 1, 2), listOf(null, "sources", "spotify").map(::depth))
        assertEquals(listOf(1, 2), listOf("visuals", "licenses").map(::depth))
    }

    @Test
    fun aDeeperPageSlidesInFromTheEndAndOneNoDeeperFromTheStart() {
        show(UiState())
        // How far [text], on the page coming in, is from where it settles, part of the way in.
        fun slidesFrom(text: String, to: String?): Float {
            composeRule.mainClock.autoAdvance = false
            try {
                page = to
                Snapshot.sendApplyNotifications()
                composeRule.mainClock.advanceTimeBy(64)
                val moving = composeRule.onNodeWithText(text).getBoundsInRoot().left
                composeRule.mainClock.advanceTimeBy(2_000)
                return (moving - composeRule.onNodeWithText(text).getBoundsInRoot().left).value
            } finally {
                composeRule.mainClock.autoAdvance = true
            }
        }
        assertTrue(slidesFrom(string(MusicService.SPOTIFY.labelRes), "sources") > 0)
        assertTrue(slidesFrom(string(R.string.settings_title), null) < 0)
        // A page as deep as the one it replaces comes as back does.
        open("sources")
        assertTrue(slidesFrom(string(R.string.chatgpt_use_plan), "chatgpt") < 0)
    }

    @Test
    fun theVisualsPageHasHowLongEachShowsOverTheList() {
        show(UiState(), openSource = "visuals")
        composeRule.onNodeWithText(string(R.string.settings_visuals_title)).assertExists()
        composeRule.onNodeWithText(string(R.string.setting_skip_heavy_visuals)).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.setting_visuals_change)).assertExists()
    }

    @Test
    fun theLastVisualOnCantBeTurnedOffAndOneTappedSlidesInOverTheListAndBackOut() {
        val names = milkdropKinds(context.assets).flatMap { it.second }
        val (only, next) = names[0] to names[1]
        var back: OnBackPressedDispatcher? = null
        composeRule.setContent {
            back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CrosstuneTheme {
                CompositionLocalProvider(LocalVisuals provides { _, _ -> }) {
                    SettingsScreen(UiState(visualsSettings = VisualsSettings(off = names.toSet() - only)), ScreenActions(), onBack = {}, openSource = "visuals")
                }
            }
        }
        composeRule.onNodeWithContentDescription(only).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(next).performScrollTo().assertIsEnabled()
        // How far [text], on what comes in, is from where it settles, part of the way in.
        fun slidesFrom(text: String, go: () -> Unit): Float {
            composeRule.mainClock.autoAdvance = false
            try {
                go()
                composeRule.mainClock.advanceTimeBy(64)
                val moving = composeRule.onNodeWithText(text).getBoundsInRoot().left
                composeRule.mainClock.advanceTimeBy(2_000)
                return (moving - composeRule.onNodeWithText(text).getBoundsInRoot().left).value
            } finally {
                composeRule.mainClock.autoAdvance = true
            }
        }
        val position = string(R.string.visuals_position, 2, names.size)
        assertTrue(slidesFrom(string(R.string.visual_show)) { composeRule.onNode(hasText(next) and hasClickAction()).performClick() } > 0)
        composeRule.onNodeWithText(position).assertExists()
        assertTrue(slidesFrom(string(R.string.setting_skip_heavy_visuals)) { composeRule.onNodeWithContentDescription(string(R.string.back_button)).performClick() } < 0)
        composeRule.onNodeWithText(position).assertDoesNotExist()
        // Android's Back goes back to the list too.
        composeRule.onNode(hasText(next) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(position).assertExists()
        composeRule.runOnUiThread { checkNotNull(back).onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(position).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.setting_skip_heavy_visuals)).assertExists()
    }

    @Test
    fun eachKindOfVisualSaysHowManyOfItAreOnAndOneTooHeavySaysSo() {
        val kinds = milkdropKinds(context.assets)
        val (kind, inKind) = kinds.first()
        show(UiState(visualsSettings = VisualsSettings(off = setOf(inKind[0]), heavy = setOf(inKind[1]), skipHeavy = false)), openSource = "visuals")
        composeRule.onNodeWithText(string(R.string.visual_kind_dancers)).performScrollTo()
        assertEquals("dancers", kind)
        composeRule.onNodeWithText(string(R.string.visuals_list_summary, inKind.size - 1, inKind.size)).assertExists()
        // Only the heavy one says it is.
        composeRule.onAllNodesWithText(string(R.string.visual_heavy), useUnmergedTree = true).assertCountEquals(1)
        composeRule.onNode(hasText(inKind[1]) and hasText(string(R.string.visual_heavy))).assertExists()
    }

    @Test
    fun howLongEachVisualShowsIsSaidShortInSecondsMinutesOrNever() {
        var ms by mutableStateOf(15_000L)
        composeRule.setContent { CrosstuneTheme { VisualsChangeRow(ms, {}) } }
        // A minute is said in minutes, and more than one too.
        for ((at, said) in listOf(15_000L to "15 sec", 60_000L to "1 min", 120_000L to "2 min", VisualsSettings.NEVER to string(R.string.visuals_change_never))) {
            ms = at
            composeRule.onNodeWithText(said, useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun theVisualPreviewWarnsBelowFortyFramesButNotAtForty() {
        var report: ((Int) -> Unit)? = null
        var slow = Color.Unspecified to Color.Unspecified
        var normal = Color.Unspecified to Color.Unspecified
        composeRule.setContent {
            CrosstuneTheme {
                val colors = MaterialTheme.colorScheme
                SideEffect {
                    slow = colors.errorContainer to colors.onErrorContainer
                    normal = colors.surfaceContainerHigh to colors.onSurface
                }
                CompositionLocalProvider(LocalVisuals provides { play, _ -> SideEffect { report = play.onFps } }) {
                    VisualsPager(listOf("drawing" to listOf("Test visual")), 0, VisualsSettings(), { true }, ScreenActions(), onBack = {})
                }
            }
        }
        composeRule.waitForIdle()
        fun checkBadge(fps: Int, colors: Pair<Color, Color>) {
            composeRule.runOnIdle { checkNotNull(report)(fps) }
            val text = composeRule.onNodeWithText(string(R.string.visual_fps, fps)).fetchSemanticsNode().boundsInRoot
            val margin = with(composeRule.density) { 5.dp.toPx() }
            // The edge between the text and the pill's border contains only the pill's background.
            val image = composeRule.onRoot().captureToImage().toPixelMap()
            assertEquals(colors.first, image[(text.left - margin).toInt(), text.center.y.toInt()])
            assertTrue((text.left.toInt() until text.right.toInt()).any { x ->
                (text.top.toInt() until text.bottom.toInt()).any { y -> image[x, y] == colors.second }
            })
        }
        checkBadge(39, slow)
        checkBadge(40, normal)
        checkBadge(41, normal)
    }

    @Test
    fun theSourcesPageSaysWhatKeepsALinkFromReachingCrosstune() {
        val spotify = LinkApp("com.spotify.music", "Spotify app")
        val other = LinkApp("com.other", "Other app")
        show(
            UiState(
                intercepted = setOf(MusicService.SPOTIFY, MusicService.DEEZER, MusicService.TIDAL),
                unapprovedHosts = mapOf(MusicService.TIDAL to listOf("tidal.com")),
                claimingAppsBySource = mapOf(
                    MusicService.SPOTIFY.name to mapOf(spotify to true, other to false),
                    MusicService.DEEZER.name to mapOf(spotify to true, other to true)
                )
            ),
            openSource = "sources"
        )
        composeRule.onNodeWithText(string(R.string.settings_links_title)).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.notice_app_still_opens, "Spotify app")).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.notice_apps_still_open, "Other app, Spotify app")).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.setup_not_allowed)).assertExists()
    }

    @Test
    fun aSourcesOwnPageOpensToItsRuleAndAWebFrontendsToItsSite() {
        show(UiState(intercepted = setOf(MusicService.SPOTIFY)), openSource = MusicService.SPOTIFY.name)
        composeRule.onNodeWithText(string(MusicService.SPOTIFY.labelRes)).assertExists()
        composeRule.onNodeWithText(string(R.string.setting_only_music_videos)).assertDoesNotExist()
    }

    @Test
    fun androidBackReturnsFromOneSourceToAllSourcesThenToSettings() {
        var page: String? by mutableStateOf(MusicService.SPOTIFY.name)
        lateinit var back: OnBackPressedDispatcher
        composeRule.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            CrosstuneTheme {
                SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = page, onOpenSource = { page = it })
            }
        }

        composeRule.onNodeWithText(string(R.string.source_open_links)).assertExists()
        composeRule.runOnIdle { back.onBackPressed() }
        composeRule.onNodeWithText(string(R.string.settings_links_title)).assertExists()
        assertEquals("sources", page)
        composeRule.runOnIdle { back.onBackPressed() }
        composeRule.onNodeWithText(string(R.string.setting_theme)).assertExists()
        assertEquals(null, page)
    }

    @Test
    fun servicesThatOnlyOpenLinksAreNotListedAsSources() {
        show(UiState(), openSource = "sources")
        composeRule.onNodeWithText(string(MusicService.SPOTIFY.labelRes)).assertExists()
        composeRule.onNodeWithText(string(MusicService.AMAZON_MUSIC.labelRes)).assertDoesNotExist()
        composeRule.onNodeWithText(string(MusicService.QOBUZ.labelRes)).assertDoesNotExist()
    }

    @Test
    fun theAppYouListenInCantBeTurnedOnAndASourceWithARuleSaysWhereItOpens() {
        show(
            UiState(
                hasDefault = true, linksInCrosstune = false, defaultDestination = Destination.Service(MusicService.SPOTIFY),
                intercepted = setOf(MusicService.TIDAL), rules = mapOf(MusicService.TIDAL to Destination.Service(MusicService.DEEZER))
            ),
            openSource = "sources"
        )
        composeRule.onNodeWithContentDescription(string(R.string.settings_where_you_listen)).assertExists()
        composeRule.onNodeWithText(string(R.string.rule_opens_in, string(MusicService.DEEZER.labelRes))).assertExists()
    }

    @Test
    fun listeningInASourceAlreadyOnSaysItsLinksAlreadyOpenThere() {
        show(
            UiState(hasDefault = true, linksInCrosstune = false, defaultDestination = Destination.Service(MusicService.SPOTIFY), intercepted = setOf(MusicService.SPOTIFY)),
            openSource = MusicService.SPOTIFY.name
        )
        composeRule.onNodeWithText(string(R.string.setup_sources_listening_note, string(MusicService.SPOTIFY.labelRes))).assertExists()
    }

    @Test
    fun aSourceAndroidDoesntAllowYetHasAllowUnderItsSwitchWhichWaitsWhileTheOneTapFixesLinks() {
        var allowed = 0
        val blocked = UiState(intercepted = setOf(MusicService.TIDAL), unapprovedHosts = mapOf(MusicService.TIDAL to listOf("tidal.com")))
        var state by mutableStateOf(blocked)
        composeRule.setContent {
            CrosstuneTheme { SettingsScreen(state, ScreenActions(onAllowLinks = { allowed++ }), onBack = {}, openSource = MusicService.TIDAL.name) }
        }
        val allow = composeRule.onNode(hasText(string(R.string.allow_button)) and hasClickAction())
        val spinning = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        composeRule.onAllNodes(spinning).assertCountEquals(0)
        allow.performClick()
        assertEquals(1, allowed)
        // Another fix waits on its own, not this one.
        state = blocked.copy(fixingInOneTap = OneTapFix.FOLLOW)
        allow.assertIsEnabled()
        state = blocked.copy(fixingInOneTap = OneTapFix.LINKS)
        allow.assertIsNotEnabled()
        composeRule.onAllNodes(spinning).assertCountEquals(1)
    }

    @Test
    fun aSourcesPageListsTheAppsWithItsLinksAndOpensWhereEachIsSetExceptForTheAppYouListenIn() {
        val spotify = LinkApp("com.spotify.music", "Spotify app")
        val other = LinkApp("com.other", "Other app")
        val opened = mutableListOf<LinkApp>()
        val owners = mapOf(MusicService.SPOTIFY.name to mapOf(spotify to true, other to false))
        var state by mutableStateOf(UiState(intercepted = setOf(MusicService.SPOTIFY), claimingAppsBySource = owners))
        composeRule.setContent {
            CrosstuneTheme { SettingsScreen(state, ScreenActions(onOpenAppLinkSettings = { opened += it }), onBack = {}, openSource = MusicService.SPOTIFY.name) }
        }
        composeRule.onNodeWithText(string(R.string.settings_link_owners_title)).performScrollTo()
        // Each by name, with whether it keeps its links or lets Crosstune open them.
        composeRule.onNode(hasText("Spotify app") and hasText(string(R.string.link_owner_opens_them))).performScrollTo().performClick()
        composeRule.onNode(hasText("Other app") and hasText(string(R.string.link_owner_lets_crosstune))).performScrollTo().performClick()
        assertEquals(listOf(spotify, other), opened)
        // Where the user listens, its own app keeping its links is just what should happen.
        state = UiState(hasDefault = true, linksInCrosstune = false, defaultDestination = Destination.Service(MusicService.SPOTIFY), claimingAppsBySource = owners)
        composeRule.onNodeWithText(string(R.string.settings_link_owners_title)).assertDoesNotExist()
        composeRule.onNodeWithText("Spotify app").assertDoesNotExist()
    }

    @Test
    fun whereASourcesLinksOpenIsTheDefaultUntilAnotherIsPickedAndCanBeTheDefaultAgain() {
        val deezer = Destination.Service(MusicService.DEEZER)
        val tidal = Destination.Service(MusicService.TIDAL)
        val rules = mutableListOf<Pair<MusicService, Destination?>>()
        var state by mutableStateOf(UiState(destinations = listOf(deezer, tidal), defaultDestination = deezer, intercepted = setOf(MusicService.SPOTIFY)))
        val actions = ScreenActions(onRuleChange = { source, to -> rules += source to to; state = state.copy(rules = if (to == null) state.rules - source else state.rules + (source to to)) })
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, actions, onBack = {}, openSource = MusicService.SPOTIFY.name) } }
        val default = string(R.string.rule_default, string(MusicService.DEEZER.labelRes))
        val menu = composeRule.onNode(hasText(string(R.string.rule_opens_in, default)) and hasClickAction())
        // Its chevron says it opens a menu.
        assertTrue(composeRule.onRoot().captureToImage().toPixelMap().drawsIn(chevronAfter(string(R.string.rule_opens_in, default))))
        menu.performClick()
        composeRule.waitForIdle()
        // The default first, picked, then each app by its icon.
        composeRule.onNode(isSelected() and hasText(default)).assertExists()
        composeRule.onNodeWithTag("destination-icon:TIDAL", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText(string(MusicService.TIDAL.labelRes)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf<Pair<MusicService, Destination?>>(MusicService.SPOTIFY to tidal), rules)
        composeRule.onNodeWithText(default).assertDoesNotExist()
        composeRule.onNode(hasText(string(R.string.rule_opens_in, string(MusicService.TIDAL.labelRes))) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isSelected() and hasText(string(MusicService.TIDAL.labelRes))).assertExists()
        composeRule.onNodeWithText(default).performClick()
        composeRule.waitForIdle()
        assertEquals(MusicService.SPOTIFY to null, rules.last())
        composeRule.onNodeWithText(string(MusicService.TIDAL.labelRes)).assertDoesNotExist()
        // Back closes it with nothing picked.
        menu.performClick()
        composeRule.waitForIdle()
        backOnTheMenu()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(MusicService.TIDAL.labelRes)).assertDoesNotExist()
        assertEquals(2, rules.size)
    }

    @Test
    fun inTheListASourceSaysWhereItOpensOnlyWhenItsLinksCanReachCrosstuneAndMarksAProblemOrALock() {
        val deezer = Destination.Service(MusicService.DEEZER)
        val opensIn = string(R.string.rule_opens_in, string(MusicService.DEEZER.labelRes))
        var state by mutableStateOf(UiState(rules = mapOf(MusicService.SPOTIFY to deezer)))
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(), onBack = {}, openSource = "sources") } }
        // Off, its links don't reach Crosstune, so where they'd open says nothing.
        composeRule.onNodeWithText(opensIn).assertDoesNotExist()
        // A web frontend has no switch: its rule shows.
        val frontend = Frontend.SOURCES.first()
        state = UiState(frontendRules = mapOf(frontend to deezer))
        composeRule.onNodeWithText(opensIn).assertExists()
        // On, with Android not allowing them yet, the problem shows instead.
        state = UiState(rules = mapOf(MusicService.SPOTIFY to deezer), intercepted = setOf(MusicService.SPOTIFY), unapprovedHosts = mapOf(MusicService.SPOTIFY to listOf("open.spotify.com")))
        composeRule.onNodeWithText(opensIn).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.setup_not_allowed)).assertExists()
        state = state.copy(unapprovedHosts = emptyMap())
        composeRule.onNodeWithText(opensIn).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.setup_not_allowed)).assertDoesNotExist()
        val spotifyRow = composeRule.onNode(hasText(string(MusicService.SPOTIFY.labelRes)) and hasClickAction())
        spotifyRow.assert(!hasContentDescription(string(R.string.settings_where_you_listen)))
        // Where the user listens, off, it's locked, by a lock and not a problem.
        state = UiState(hasDefault = true, linksInCrosstune = false, defaultDestination = Destination.Service(MusicService.SPOTIFY))
        spotifyRow.assert(hasContentDescription(string(R.string.settings_where_you_listen)))
        composeRule.onNodeWithContentDescription(string(MusicService.SPOTIFY.labelRes)).assertIsNotEnabled()
    }

    @Test
    fun theLinksRowCountsTheSourcesOnOfThoseWithASwitch() {
        show(UiState(intercepted = setOf(MusicService.SPOTIFY, MusicService.DEEZER)))
        val switches = MusicService.entries.count { it.canBeSource && it.opensTappedLinks }
        composeRule.onNode(hasText(string(R.string.settings_links_title)) and hasClickAction()).assert(hasText(string(R.string.visuals_list_summary, 2, switches)))
    }

    @Test
    fun aWebFrontendHasItsSiteToEditAndSaveOnlyWhenItIsAnAddress() {
        val changed = mutableListOf<Pair<Frontend, String>>()
        val frontend = Frontend.SOURCES.first()
        show(
            UiState(destinations = MusicService.entries.map(Destination::Service) + Destination.Alternative(frontend, frontend.defaultInstance)),
            openSource = Destination.FRONTEND_PREFIX + frontend.name,
            actions = ScreenActions(onFrontendInstanceChange = { f, address -> changed += f to address; address.startsWith("https://") })
        )
        composeRule.onNodeWithText(string(R.string.frontend_site_on, frontend.defaultInstance.orEmpty().removePrefix("https://"))).performClick()
        composeRule.onNodeWithText(string(R.string.save_button)).performClick()
        assertEquals(listOf(frontend to frontend.defaultInstance.orEmpty()), changed)
    }

    @Test
    fun aWebFrontendsSiteThatIsntAnAddressSaysSoUntilItsChangedAndCancelKeepsTheOneItHadWhileAnAddressIsSaved() {
        val changed = mutableListOf<String>()
        val frontend = Frontend.SOURCES.first()
        val site = string(R.string.frontend_site_on, frontend.defaultInstance.orEmpty().removePrefix("https://"))
        show(
            UiState(destinations = listOf(Destination.Alternative(frontend, frontend.defaultInstance))),
            openSource = Destination.FRONTEND_PREFIX + frontend.name,
            actions = ScreenActions(onFrontendInstanceChange = { _, address -> changed += address; address.startsWith("https://") })
        )
        val invalid = string(R.string.frontend_address_invalid)
        composeRule.onNodeWithText(site).performClick()
        composeRule.onNodeWithText(string(R.string.frontend_address_title, frontend.label)).assertExists()
        composeRule.onNodeWithText(invalid).assertDoesNotExist()
        val field = composeRule.onNode(hasSetTextAction())
        field.performTextReplacement("not a site")
        composeRule.onNodeWithText(string(R.string.save_button)).performClick()
        composeRule.onNodeWithText(invalid).assertExists()
        // Typing again takes the warning away; Cancel leaves the site as it was.
        field.performTextReplacement("https://")
        composeRule.onNodeWithText(invalid).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.cancel_button)).performClick()
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        composeRule.onNodeWithText(site).assertExists()
        assertEquals(listOf("not a site"), changed)
        // An address is kept, and the form closes.
        composeRule.onNodeWithText(site).performClick()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("https://music.example")
        composeRule.onNodeWithText(string(R.string.save_button)).performClick()
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(listOf("not a site", "https://music.example"), changed)
    }

    @Test
    fun appsAndSitesAddedByHandAreListedToRemoveAndAnotherIsAddedFromAFormThatChecksItsLink() {
        val custom = Destination.Custom("radio", "Radio", "https://radio.example/search?q={query}")
        val removed = mutableListOf<Destination.Custom>()
        val added = mutableListOf<Pair<String, String>>()
        show(
            UiState(destinations = listOf(Destination.Service(MusicService.SPOTIFY), custom)),
            openSource = "sources",
            actions = ScreenActions(onRemoveCustom = { removed += it }, onAddCustom = { name, template -> added += name to template; "{query}" in template })
        )
        // Each with its icon, its name and its link.
        composeRule.onNodeWithTag("destination-icon:" + custom.key, useUnmergedTree = true).performScrollTo()
        composeRule.onNodeWithText("Radio").assertExists()
        composeRule.onNodeWithText(custom.template).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.remove_button)).performClick()
        assertEquals(listOf(custom), removed)
        // The form: a name and a link, which says how to write it, then what's wrong with it.
        val add = string(R.string.add_custom_destination_button)
        composeRule.onNode(hasText(add) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText(add) and hasClickAction()).assertDoesNotExist()
        composeRule.onNode(hasSetTextAction() and hasText(string(R.string.custom_name_label))).performTextReplacement("Shop")
        val link = composeRule.onNode(hasSetTextAction() and hasText(string(R.string.custom_template_label)))
        link.assert(hasText(string(R.string.custom_template_hint)))
        link.performTextReplacement("https://shop.example")
        composeRule.onNode(hasText(string(R.string.add_button)) and hasClickAction()).performScrollTo().performClick()
        link.assert(hasText(string(R.string.custom_template_invalid)))
        composeRule.onNode(hasSetTextAction() and hasText(string(R.string.custom_name_label))).performTextReplacement("Shops")
        link.assert(hasText(string(R.string.custom_template_hint)))
        composeRule.onNode(hasText(string(R.string.add_button)) and hasClickAction()).performScrollTo().performClick()
        link.assert(hasText(string(R.string.custom_template_invalid)))
        link.performTextReplacement("https://shop.example/?q={query}")
        link.assert(hasText(string(R.string.custom_template_hint)))
        // While it goes, it says nothing's wrong.
        composeRule.mainClock.autoAdvance = false
        composeRule.onNode(hasText(string(R.string.add_button)) and hasClickAction()).performScrollTo().performClick()
        composeRule.mainClock.advanceTimeBy(32)
        composeRule.onAllNodesWithText(string(R.string.custom_template_hint)).assertCountEquals(1)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(listOf("Shop" to "https://shop.example", "Shops" to "https://shop.example", "Shops" to "https://shop.example/?q={query}"), added)
        // Added, the form closes; opened again, Cancel closes it too.
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        composeRule.onNode(hasText(add) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText(string(R.string.cancel_button)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        composeRule.onNode(hasText(add) and hasClickAction()).assertExists()
        assertEquals(3, added.size)
    }

    @Test
    fun translationSourceRowDrawsEachServicesIconAtRowAndMenuSizes() {
        var useChatGpt by mutableStateOf(true)
        composeRule.setContent {
            CrosstuneTheme {
                Column {
                    TranslationSourceRow(chatGpt = useChatGpt, onSelect = { useChatGpt = it })
                    Box(Modifier.testTag("ref-chatgpt")) {
                        AppIcon(R.drawable.ic_translator_chatgpt, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Box(Modifier.testTag("ref-google")) {
                        AppIcon(R.drawable.ic_translator_google, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        composeRule.waitForIdle()
        fun iconBox(bitmap: android.graphics.Bitmap, left: Int, top: Int, right: Int, bottom: Int): IntRect {
            val bg = bitmap.getPixel(left, top)
            var minX = Int.MAX_VALUE
            var minY = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE
            var maxY = Int.MIN_VALUE
            for (y in top until bottom) {
                for (x in left until right) {
                    if (bitmap.getPixel(x, y) != bg) {
                        if (x < minX) minX = x
                        if (y < minY) minY = y
                        if (x > maxX) maxX = x
                        if (y > maxY) maxY = y
                    }
                }
            }
            return IntRect(minX, minY, maxX, maxY)
        }
        fun inkedMask(bitmap: android.graphics.Bitmap, box: IntRect, bg: Int): List<Boolean> = buildList {
            for (y in box.top..box.bottom) for (x in box.left..box.right) add(bitmap.getPixel(x, y) != bg)
        }
        fun refMask(tag: String): List<Boolean> {
            val bmp = composeRule.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
            val bg = bmp.getPixel(0, 0)
            val box = iconBox(bmp, 0, 0, bmp.width, bmp.height)
            return inkedMask(bmp, box, bg)
        }
        fun rowIcon(label: String): Pair<IntRect, List<Boolean>> {
            val bmp = composeRule.onRoot().captureToImage().asAndroidBitmap()
            val valueBounds = composeRule.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val right = valueBounds.left.roundToInt().coerceAtLeast(1)
            val left = (right - 90).coerceAtLeast(0)
            val top = (valueBounds.top - 10).roundToInt().coerceAtLeast(0)
            val bottom = (valueBounds.bottom + 10).roundToInt().coerceAtMost(bmp.height)
            val bg = bmp.getPixel(left, top)
            val box = iconBox(bmp, left, top, right, bottom)
            assertTrue("Expected drawn row icon for $label, got $box", box.width > 10 && box.height > 10)
            return box to inkedMask(bmp, box, bg)
        }
        val refChatGpt = refMask("ref-chatgpt")
        val refGoogle = refMask("ref-google")
        assertNotEquals("Reference icons should differ", refChatGpt, refGoogle)

        val (chatGptBox, chatGptMask) = rowIcon("ChatGPT")
        assertEquals("ChatGPT row should draw ChatGPT icon", refChatGpt, chatGptMask)
        useChatGpt = false
        composeRule.waitForIdle()
        val (_, googleMask) = rowIcon("Google Translate")
        assertEquals("Google Translate row should draw Google icon", refGoogle, googleMask)

        // Open the dropdown menu: menu icons are drawn larger (20 dp) than the row's shown icon (18 dp).
        composeRule.onNodeWithText("Google Translate").performClick()
        composeRule.waitForIdle()
        val popupNode = composeRule.onNode(isPopup()).fetchSemanticsNode()
        val popup = composeRule.onNode(isPopup()).captureToImage().asAndroidBitmap()
        val chatGptItem = composeRule.onNodeWithText("ChatGPT", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val itemTop = (chatGptItem.top - popupNode.boundsInRoot.top - 10).roundToInt().coerceAtLeast(0)
        val itemBottom = (chatGptItem.bottom - popupNode.boundsInRoot.top + 10).roundToInt().coerceAtMost(popup.height)
        val itemRight = (chatGptItem.left - popupNode.boundsInRoot.left).roundToInt().coerceIn(1, popup.width)
        val menuChatGptBox = iconBox(popup, 0, itemTop, itemRight, itemBottom)
        assertTrue(
            "Expected menu ChatGPT icon (${menuChatGptBox.height}px) larger than row icon (${chatGptBox.height}px)",
            menuChatGptBox.height > chatGptBox.height
        )
    }
}
