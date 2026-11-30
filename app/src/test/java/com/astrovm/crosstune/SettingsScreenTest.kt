package com.astrovm.crosstune

import android.content.Context
import android.text.format.Formatter
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasClickAction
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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.unit.DpRect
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
        hint.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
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
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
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
        pick(string(R.string.link_shows_and_plays))
        assertEquals(listOf(true) to listOf(false, true), shows to plays)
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
    fun theVisualsPageHasHowLongEachShowsOverTheList() {
        show(UiState(), openSource = "visuals")
        composeRule.onNodeWithText(string(R.string.settings_visuals_title)).assertExists()
        composeRule.onNodeWithText(string(R.string.setting_skip_heavy_visuals)).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.setting_visuals_change)).assertExists()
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
}
