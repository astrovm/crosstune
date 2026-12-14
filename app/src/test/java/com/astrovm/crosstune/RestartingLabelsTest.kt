package com.astrovm.crosstune

import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RestartingLabelsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theChatGptMarkUpdatesItsDescriptionWhenTheLanguageChanges() {
        languageChange(R.string.lyrics_from_romaji) { ChatGptMark(R.string.lyrics_from_romaji) }
    }

    @Test
    fun aLayerChipUpdatesItsDescriptionWhenTheLanguageChanges() {
        val layer = ChipLayer("Readings", R.string.lyrics_reading_options, false, {}, 0) {}
        languageChange(R.string.lyrics_reading_options) { LayerChip(layer, null, Modifier) }
    }

    @Test
    fun theSourcesRowUpdatesItsTroubleDescriptionWhenTheLanguageChanges() {
        val youtube = Destination.Service(MusicService.YOUTUBE)
        val source = SourceSettings(
            key = "youtube", icon = youtube, label = "YouTube", on = true, locked = false, listeningNote = null,
            notAllowed = true, keptBy = emptyList(), rule = null, fallback = youtube, onToggle = {}, onRule = {}
        )
        val sources = listOf(source)
        languageChange(R.string.setup_not_allowed) { SourcesRow(sources, Modifier, onOpen = {}) }
    }

    private fun languageChange(description: Int, row: @Composable () -> Unit) {
        val english = resourcesIn(Locale.ENGLISH)
        val spanish = resourcesIn(Locale.forLanguageTag("es"))
        val before = english.getString(description)
        val after = spanish.getString(description)
        assertNotEquals(before, after)
        val resources = mutableStateOf(english)
        var calls = 0
        val content: @Composable () -> Unit = {
            SideEffect { calls++ }
            row()
        }
        compose.setContent {
            CrosstuneTheme { CompositionLocalProvider(LocalResources provides resources.value, content = content) }
        }
        compose.onNodeWithContentDescription(before).assertExists()
        val initialCalls = compose.runOnIdle { calls }
        compose.runOnIdle { resources.value = spanish }
        compose.onNodeWithContentDescription(after).assertExists()
        compose.onNodeWithContentDescription(before).assertDoesNotExist()
        compose.runOnIdle { assertEquals(initialCalls, calls) }
    }

    private fun resourcesIn(locale: Locale): Resources {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val configuration = Configuration(app.resources.configuration).apply { setLocale(locale) }
        return app.createConfigurationContext(configuration).resources
    }
}
