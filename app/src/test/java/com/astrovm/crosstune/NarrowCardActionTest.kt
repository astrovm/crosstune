package com.astrovm.crosstune

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** In a split screen the app picker used to leave just the letters "Pl" of "Play all". */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w200dp-h900dp", fontScale = 2f, sdk = [26, 36])
class NarrowCardActionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun bothThePickedAppAndTheOtherAppsKeepTheirNamesWhole() {
        val services = listOf(MusicService.YOUTUBE_MUSIC, MusicService.SOUNDCLOUD)
        val choices = services.map { Destination.Service(it) }
        val picked = mutableListOf<Destination>()
        compose.setContent {
            CrosstuneTheme {
                Column { DestinationChoices(choices, services.toSet(), choices.first()) { picked += it } }
            }
        }
        for (label in listOf("YouTube Music", "SoundCloud")) {
            assertWhole(label, "app picker")
            compose.onNode(hasText(label) and hasClickAction()).performClick()
        }
        assertEquals(choices, picked)
    }

    private fun assertWhole(label: String, where: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(label), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        val layout = layouts.single()
        assertFalse("$where cuts off $label in ${layout.size}", layout.hasVisualOverflow)
        val ends = (0 until layout.lineCount - 1).map { layout.getLineEnd(it, visibleEnd = true) }
        assertTrue("$where breaks $label at $ends", endsAtWords(label, ends))
    }

    @Test
    fun makingThePickedAppTheDefaultKeepsItsWholeNameInTheButton() = defaultOffer()

    @Test
    @Config(qualifiers = "ko-w200dp-h900dp")
    fun makingThePickedAppTheDefaultInKoreanKeepsItsParticleWithIt() = defaultOffer()

    private fun defaultOffer() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val state = UiState(
            link = MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1"),
            result = MusicMetadata("First", "Band"),
            selectedDestination = Destination.Service(MusicService.SOUNDCLOUD)
        )
        var picked = 0
        compose.setContent {
            CrosstuneTheme { CrosstuneScreen(state, ScreenActions(onMakeDefault = { picked++ })) }
        }
        val offer = app.getString(R.string.make_default_named, app.getString(R.string.target_soundcloud))
        val button = compose.onNode(hasText(offer) and hasClickAction()).performScrollTo().assertIsDisplayed()
        assertWhole(offer, "default app")
        button.performClick()
        assertEquals(1, picked)
    }

    @Test
    fun playlistActionsKeepAllTheirWordsBesideTheAppPicker() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val url = "https://open.spotify.com/playlist/1"
        val song = MusicMetadata("First", "Band")
        val state = UiState(
            link = MusicLink(MusicService.SPOTIFY, ItemType.PLAYLIST, "1", url),
            result = MusicMetadata("List", "", ItemType.PLAYLIST, url = url, tracks = listOf(song, song.copy(title = "Next"))),
            installed = setOf(MusicService.YOUTUBE_MUSIC)
        )
        var shown by mutableStateOf(state)
        var resources by mutableStateOf(app.resources)
        var all = 0
        val first = mutableListOf<MusicMetadata>()
        val actions = ScreenActions(onPlayAll = { all++ }, onOpenTrack = { first += it })
        compose.setContent {
            CompositionLocalProvider(LocalResources provides resources) {
                CrosstuneTheme { CrosstuneScreen(shown, actions) }
            }
        }
        for (tag in AppLanguage.tags) {
            val config = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            resources = app.createConfigurationContext(config).resources
            for (everySong in listOf(true, false)) {
                shown = if (everySong) state else state.copy(selectedDestination = Destination.Service(MusicService.APPLE_MUSIC))
                val label = resources.getString(if (everySong) R.string.play_all_button else R.string.play_first_button)
                val name = resources.getString(if (everySong) R.string.target_youtube_music else R.string.target_apple_music)
                val spoken = resources.getString(if (everySong) R.string.play_all_in else R.string.play_first_in, name)
                compose.waitForIdle()
                val picker = compose.onNodeWithTag(DEFAULT_MENU_TAG).performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue("Picker at $picker", picker.right - picker.left >= 48.dp && picker.bottom - picker.top >= 48.dp)
                assertWhole(label, tag)
                compose.onNode(hasContentDescription(spoken) and hasClickAction()).assertIsDisplayed().performClick()
            }
        }
        assertEquals(AppLanguage.tags.size, all)
        assertEquals(List(AppLanguage.tags.size) { song }, first)
    }
}
