package com.astrovm.crosstune

import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.LayoutDirection
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What stays open while its information or the actions behind its buttons change. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class ScreenRecompositionTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val song = MusicMetadata("Night Song", "The Band")
    private val calls = mutableListOf<String>()
    private var open by mutableStateOf(false)

    private fun string(id: Int) = compose.activity.getString(id)

    private fun openReport(content: @Composable () -> Unit) {
        compose.setContent {
            val keys = LocalInputModeManager.current
            remember { keys.requestInputMode(InputMode.Keyboard) }
            CrosstuneTheme {
                WithOverlays(inside = true, rememberOverlays { false }, touch = false, content = content)
            }
        }
        compose.onNodeWithText("Report").performClick()
    }

    /** Give the remote another button it could return to if the dialog lost its opener. */
    @Composable
    private fun ReportButtons(first: String, opener: RemoteTarget) {
        Column {
            Button(onClick = {}) { Text(first) }
            Button(onClick = { open = true }, modifier = Modifier.remoteTarget(opener)) { Text("Report") }
        }
    }

    /** Both the song and a word's reading are reported from a sheet over the lyrics. */
    private fun reportFromSheet(dialog: @Composable (RemoteTarget) -> Unit) {
        val opener = RemoteTarget()
        openReport {
            ScreenSheet(onDismiss = {}) { ReportButtons("Study", opener) }
            if (open) dialog(opener)
        }
    }

    @Test
    fun anOpenReportEmailsTheLatestDetailsAndReturnsToItsButton() {
        val opener = RemoteTarget()
        var state by mutableStateOf(UiState(lyricsFor = song))
        var dismiss by mutableStateOf<() -> Unit>({ calls += "old" })
        openReport {
            ReportButtons("Settings", opener)
            if (open) ReportDialog(Report("2.0", state.lyricsFor, timed = state.lyricLines.isNotEmpty()), dismiss, opener)
        }
        val email = compose.onNodeWithText(string(R.string.report_by_email))
        email.requestFocus()
        // The words arrive first, then a copy with times. Neither should move the remote.
        compose.runOnIdle { state = state.copy(lyrics = "Night falls") }
        email.assertIsFocused()
        compose.runOnIdle { state = state.copy(lyricLines = listOf(LyricLine(1_000, "Night falls"))) }
        compose.runOnIdle { dismiss = { calls += "dismiss"; open = false } }
        email.assertIsFocused().performClick()
        email.assertDoesNotExist()
        compose.onNodeWithText("Report").assertIsFocused()
        assertEquals(listOf("dismiss"), calls)
        val draft = shadowOf(compose.activity.application).nextStartedActivity
        assertEquals("mailto", draft.scheme)
        assertTrue(Uri.decode(draft.dataString).contains("Lyrics: timed"))
    }

    @Test
    fun retryingASongReportSendsTheEditedCommentToTheNewSender() {
        var status by mutableStateOf<ReportStatus?>(null)
        var send by mutableStateOf<(String) -> Unit>({ calls += "first $it"; status = ReportStatus.SENDING })
        reportFromSheet { opener -> SongReportDialog(status, send, onDismiss = { open = false }, opener = opener) }
        val button = compose.onNodeWithText(string(R.string.report_send))
        compose.onNode(hasSetTextAction()).performTextInput("Late")
        button.performClick()
        button.assertIsNotEnabled()
        compose.runOnIdle { status = ReportStatus.FAILED }
        compose.onNodeWithText(string(R.string.report_failed)).assertExists()
        compose.onNode(hasSetTextAction() and hasText("Late")).performTextReplacement("Late chorus")
        compose.runOnIdle { send = { calls += "retry $it"; status = ReportStatus.SENT } }
        button.assertIsEnabled().performClick()
        button.assertDoesNotExist()
        compose.onNodeWithText("Report").assertIsFocused()
        assertEquals(listOf("first Late", "retry Late chorus"), calls)
    }

    @Test
    fun aReadingCorrectionSurvivesAChangeInHowTheReadingIsShownAndGoesToTheNewSender() {
        val word = Word("今日", "きょう", "kyoo", typed = "kyou")
        var state by mutableStateOf(UiState(word = WordMeaning(word, looking = true)))
        var send by mutableStateOf<(String) -> Unit>({ calls += "old $it" })
        reportFromSheet { opener ->
            val shown = remember(state.learning.romajiTyped) { word.shown(state.learning.romajiTyped) }
            WrongReadingDialog(word, shown, state.report, onSend = send, onDismiss = { open = false }, opener = opener)
        }
        compose.onNodeWithText("今日  きょう  kyoo  kyou").assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("こんにち")
        compose.runOnIdle { state = state.copy(word = WordMeaning(word, "today")) }
        compose.onNode(hasSetTextAction() and hasText("こんにち")).assertExists()
        compose.runOnIdle { state = state.copy(learning = state.learning.copy(romajiTyped = true)) }
        compose.onNodeWithText("今日  きょう  kyou  kyoo").assertExists()
        compose.runOnIdle { send = { calls += it; state = state.copy(report = ReportStatus.SENDING) } }
        val button = compose.onNodeWithText(string(R.string.report_send))
        button.performClick()
        assertEquals(listOf("こんにち"), calls)
        button.assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(report = ReportStatus.SENT) }
        button.assertDoesNotExist()
        compose.onNodeWithText("Report").assertIsFocused()
    }

    @Test
    fun anOpenCardEditorKeepsItsSideAndSavesAlongsideOtherChanges() {
        var line by mutableStateOf(SavedLine("花", title = song.title, artist = song.artist, ruby = listOf(Ruby("花", "はな"))))
        var types by mutableStateOf(DEFAULT_CARD_TYPES)
        var turned by mutableStateOf(false)
        val actions = ScreenActions(onCardTypesChange = { list, save -> if (save) types = list })
        compose.setContent {
            CrosstuneTheme { CardTypesPanel(line, types, turned, actions, onClose = {}) }
        }
        val fix = compose.onNodeWithText(string(R.string.practice_fix_reading))
        fix.assertDoesNotExist()
        compose.runOnIdle { turned = true }
        fix.assertExists()
        val read = string(R.string.card_type_read)
        compose.onNodeWithContentDescription("$read, ${string(R.string.card_type_edit)}").performClick()
        val back = compose.onNodeWithText(string(R.string.practice_back))
        back.performClick()
        compose.runOnIdle { line = line.copy(translation = "Flower") }
        back.assertIsSelected()
        val hear = HEAR_IT.copy(on = true)
        compose.runOnIdle { types = listOf(READ_IT, hear, TRANSLATE_IT) }
        back.assertIsSelected()
        compose.onNode(hasSetTextAction()).performTextReplacement("Read aloud")
        compose.runOnIdle { assertEquals(listOf(READ_IT.copy(name = "Read aloud"), hear, TRANSLATE_IT), types) }
        compose.onNodeWithContentDescription(string(R.string.back_button)).performClick()
        compose.onNodeWithContentDescription("Read aloud").assertIsEnabled()
    }

    @Test
    fun backClosesTheWordsThenFollowsThePlayersNewDestination() {
        val state = UiState(canFollowApps = true, player = PlayerState(song, null))
        var words by mutableStateOf(false)
        val actions = ScreenActions(
            onClosePlayer = { calls += "close" },
            onPlayerLyrics = { words = true },
            onDismissLyrics = { words = false }
        )
        var back by mutableStateOf(actions.onClosePlayer)
        compose.setContent {
            CrosstuneTheme {
                PlayerScreen(state, actions, onBack = back)
                if (words) LyricsScreen(state.copy(lyricsFor = song, lyrics = "Night falls"), actions)
            }
        }
        fun pressBack() {
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
        }
        compose.onNodeWithContentDescription(string(R.string.lyrics_button)).performClick()
        val line = compose.onNodeWithText("Night falls")
        line.assertExists()
        compose.runOnIdle { back = actions.onPlayerLyrics }
        pressBack()
        line.assertDoesNotExist()
        assertTrue(calls.isEmpty())
        pressBack()
        line.assertExists()
        pressBack()
        line.assertDoesNotExist()
        compose.onNodeWithContentDescription(string(R.string.dismiss_button)).performClick()
        assertEquals(listOf("close"), calls)
    }

    @Test
    fun theOpenPlayerMenuWaitsForTheNewSongThenUsesTheCurrentCopyAction() {
        var state by mutableStateOf(UiState(canFollowApps = true, player = PlayerState(song, null), result = song))
        var actions by mutableStateOf(ScreenActions(onCopyLink = { calls += "old" }))
        compose.setContent { CrosstuneTheme { PlayerScreen(state, actions) } }
        val more = compose.onNodeWithContentDescription(string(R.string.more_button))
        more.performClick()
        val copy = compose.onNodeWithText(string(R.string.copy_link_button))
        copy.assertIsEnabled()
        val next = MusicMetadata("Day Song", "The Band")
        compose.runOnIdle { state = state.copy(player = PlayerState(next, null)) }
        copy.assertIsNotEnabled()
        compose.runOnIdle {
            state = state.copy(result = next)
            actions = ScreenActions(onPlayerMenu = { calls += "menu" }, onCopyLink = { calls += "new" })
        }
        copy.assertIsEnabled().performClick()
        copy.assertDoesNotExist()
        assertEquals(listOf("new"), calls)
        more.performClick()
        assertEquals(listOf("new", "menu"), calls)
    }

    @Test
    @Config(qualifiers = "w300dp-h840dp", fontScale = 2f)
    fun theSongSheetKeepsTheChosenTabInSightWhenTheThemeOrLayoutDirectionChanges() {
        val state = UiState(lyricsFor = song, lyrics = "Night falls")
        val actions = ScreenActions()
        var direction by mutableStateOf(LayoutDirection.Ltr)
        var night by mutableStateOf(false)
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalLayoutDirection provides direction) {
                CrosstuneTheme {
                    WithOverlays(inside = true, rememberOverlays { false }, touch = true) { LyricsScreen(state, actions) }
                }
            }
        }
        compose.onNodeWithContentDescription(string(R.string.lyrics_about_song)).performClick()
        val words = compose.onNodeWithText(string(SongTab.WORDS.label))
        val artist = compose.onNodeWithText(string(SongTab.ARTIST.label))
        artist.performScrollTo().performClick()
        artist.assertIsSelected().assertIsDisplayed()
        fun artistLeftOfWords() = artist.fetchSemanticsNode().boundsInRoot.left < words.fetchSemanticsNode().boundsInRoot.left
        assertFalse(artistLeftOfWords())
        compose.runOnIdle { night = true }
        artist.assertIsSelected().assertIsDisplayed()
        assertFalse(artistLeftOfWords())
        compose.runOnIdle { direction = LayoutDirection.Rtl }
        artist.assertIsSelected().assertIsDisplayed()
        assertTrue(artistLeftOfWords())
        words.performScrollTo().performClick()
        words.assertIsSelected().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w300dp-h840dp", fontScale = 2f)
    fun theOpenSongSheetKeepsItsTabAndUsesTheLatestSongAndActions() {
        var state by mutableStateOf(UiState(lyricsFor = song, lyrics = "Night falls", chatGpt = ChatGptState(email = "fan@example.com")))
        var actions by mutableStateOf(ScreenActions(onAboutArtist = { calls += "old artist" }, onSongsLike = { calls += "old song" }))
        val asked = mutableListOf<MusicMetadata>()
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.onNodeWithContentDescription(string(R.string.lyrics_about_song)).performClick()
        val artist = compose.onNodeWithText(string(SongTab.ARTIST.label))
        compose.runOnIdle { actions = ScreenActions(onAboutArtist = { calls += "artist" }, onSongsLike = { asked += it }) }
        artist.performScrollTo().performClick()
        assertEquals(listOf("artist"), calls)
        val withCover = song.copy(artworkUrl = "file:///cover.jpg")
        compose.runOnIdle { state = state.copy(lyricsFor = withCover) }
        artist.assertIsSelected()
        compose.onNodeWithText(string(R.string.lyrics_songs_like)).performScrollTo().performClick()
        assertEquals(listOf(withCover), asked)
        assertEquals(listOf("artist"), calls)
    }

    @Test
    fun translatedWordsThatGainTimesLeaveTheTimedLinesRoomBelowTheLast() {
        val verses = List(42) { LyricLine(it * 4_000L, "Line $it") }
        val paused = Following(PlaybackClock(1_700, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = true)
        // Translated, the words show line by line before they have times, in the list that stays as they gain them.
        var state by mutableStateOf(
            UiState(lyricsFor = song, lyrics = verses.joinToString("\n") { it.text }, learning = Learning(translation = true), following = paused, canFollowApps = true)
        )
        compose.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        compose.runOnIdle { state = state.copy(lyricLines = verses) }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(verses.lastIndex)
        val last = compose.onNode(hasTestTag(LYRIC_LINE_TAG) and hasText(verses.last().text))
        assertEquals("Room below the last timed line in dp", 160f, (list.getBoundsInRoot().bottom - last.getBoundsInRoot().bottom).value, 1f)
    }
}
