package com.astrovm.crosstune

import android.content.res.Configuration
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import com.astrovm.crosstune.ui.theme.Day
import com.astrovm.crosstune.ui.theme.DayContainer
import com.astrovm.crosstune.ui.theme.DayHigh
import com.astrovm.crosstune.ui.theme.DayHighest
import com.astrovm.crosstune.ui.theme.DayLow
import com.astrovm.crosstune.ui.theme.NightContainer
import com.astrovm.crosstune.ui.theme.NightHigh
import com.astrovm.crosstune.ui.theme.NightHighest
import com.astrovm.crosstune.ui.theme.NightLow
import com.astrovm.crosstune.ui.theme.NightLowest
import com.astrovm.crosstune.ui.theme.OnDay
import com.astrovm.crosstune.ui.theme.OnDayVariant
import com.astrovm.crosstune.ui.theme.OnNight
import com.astrovm.crosstune.ui.theme.OnNightVariant
import com.astrovm.crosstune.ui.theme.Palette
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.material3.Text
import androidx.compose.ui.test.onNodeWithText
import com.astrovm.crosstune.ui.theme.AppTypography
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import com.astrovm.crosstune.ui.theme.Lime
import com.astrovm.crosstune.ui.theme.LimeDark
import com.astrovm.crosstune.ui.theme.Night
import com.astrovm.crosstune.ui.theme.Violet
import com.astrovm.crosstune.ui.theme.VioletLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h2000dp")
class PreviewAndThemeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun previewRendersResolvedTrack() {
        composeRule.setContent { CrosstuneScreenPreview() }

        composeRule.onNodeWithText("Cut To The Feeling").assertExists()
        composeRule.onNodeWithText("Carly Rae Jepsen").assertExists()
    }

    @Test
    fun settingsPreviewRendersTheSourcesAndWhereTheirLinksGo() {
        composeRule.setContent { SettingsScreenPreview() }

        composeRule.onNodeWithText("Open links from").assertExists()
        composeRule.onNodeWithText("Opens in YouTube Music").assertExists()
    }

    @Test
    fun lightThemeUsesLightPalette() {
        val colors = mutableListOf<Color>()
        composeRule.setContent {
            CrosstuneTheme(darkTheme = false) {
                colors += MaterialTheme.colorScheme.primary
                colors += MaterialTheme.colorScheme.secondary
                colors += MaterialTheme.colorScheme.tertiary
                assertEquals(AppTypography, MaterialTheme.typography)
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf(Violet, LimeDark, LimeDark), colors.take(3))
    }

    @Test
    fun darkThemeUsesDarkPalette() {
        val colors = mutableListOf<Color>()
        composeRule.setContent {
            CrosstuneTheme(darkTheme = true) {
                colors += MaterialTheme.colorScheme.primary
                colors += MaterialTheme.colorScheme.secondary
                colors += MaterialTheme.colorScheme.tertiary
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf(VioletLight, Lime, Lime), colors.take(3))
    }

    @Test
    @Config(qualifiers = "night")
    fun themeFollowsSystemDarkMode() {
        val colors = mutableListOf<Color>()
        composeRule.setContent {
            CrosstuneTheme {
                colors += MaterialTheme.colorScheme.primary
            }
        }
        composeRule.waitForIdle()
        assertEquals(VioletLight, colors.first())
    }

    @Test
    fun explicitThemeSwitchesPaletteWhenToggled() {
        var dark by mutableStateOf(false)
        val primaries = mutableListOf<Color>()
        composeRule.setContent {
            CrosstuneTheme(darkTheme = dark) {
                primaries += MaterialTheme.colorScheme.primary
            }
        }
        composeRule.waitForIdle()

        dark = true
        composeRule.waitForIdle()
        dark = false
        composeRule.waitForIdle()

        assertEquals(listOf(Violet, VioletLight, Violet), primaries)
    }

    @Test
    fun defaultThemeFollowsSystemDarkModeChangesAtRuntime() {
        var night by mutableStateOf(false)
        val primaries = mutableListOf<Color>()
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                CrosstuneTheme {
                    primaries += MaterialTheme.colorScheme.primary
                }
            }
        }
        composeRule.waitForIdle()

        night = true
        composeRule.waitForIdle()

        assertEquals(listOf(Violet, VioletLight), primaries)
    }

    @Test
    fun theAppKeepsItsOwnColorsWhateverTheWallpaper() {
        // The covers bring their colors in; the app's own stay the logo's, on Android 12 and later too.
        val colors = mutableListOf<Color>()
        composeRule.setContent {
            CrosstuneTheme(darkTheme = true) {
                colors += MaterialTheme.colorScheme.primary
                colors += MaterialTheme.colorScheme.surface
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf(VioletLight, Night), colors.take(2))
    }

    @Test
    fun eachColorHasItsOwnTonesInDarkAndLight() {
        val seen = mutableListOf<Pair<Color, Color>>()
        composeRule.setContent {
            Palette.entries.filter { it != Palette.WALLPAPER }.forEach { palette ->
                listOf(true, false).forEach { dark ->
                    CrosstuneTheme(darkTheme = dark, palette = palette) {
                        seen += MaterialTheme.colorScheme.primary to (if (dark) palette.dark else palette.light).primary
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(10, seen.size)
        seen.forEach { (shown, expected) -> assertEquals(expected, shown) }
        // Every color is its own.
        assertEquals(10, seen.map { it.first }.distinct().size)
    }

    private fun assertReadable(foreground: Color, background: Color) {
        assertEquals(1f, foreground.alpha, 0f)
        assertEquals(1f, background.alpha, 0f)
        val ink = foreground.luminance()
        val ground = background.luminance()
        val contrast = (maxOf(ink, ground) + 0.05f) / (minOf(ink, ground) + 0.05f)
        assertTrue("Text $foreground over $background has contrast $contrast", contrast >= 4.5f)
    }

    @Test
    fun buttonAndContainerTextStaysReadableOnEveryAccent() {
        val schemes = mutableListOf<ColorScheme>()
        composeRule.setContent {
            Palette.entries.filter { it != Palette.WALLPAPER }.forEach { palette ->
                listOf(true, false).forEach { dark ->
                    CrosstuneTheme(darkTheme = dark, palette = palette) { schemes += MaterialTheme.colorScheme }
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(10, schemes.size)
        schemes.forEach { scheme ->
            assertReadable(scheme.onPrimary, scheme.primary)
            assertReadable(scheme.onPrimaryContainer, scheme.primaryContainer)
        }
    }

    @Test
    fun raisedSurfacesStayDistinctAndTheirLabelsStayReadableInBothThemes() {
        val schemes = mutableMapOf<Boolean, ColorScheme>()
        composeRule.setContent {
            listOf(true, false).forEach { dark ->
                CrosstuneTheme(darkTheme = dark) { schemes[dark] = MaterialTheme.colorScheme }
            }
        }
        composeRule.waitForIdle()
        assertEquals(setOf(true, false), schemes.keys)
        schemes.forEach { (dark, scheme) ->
            val surfaces = with(scheme) {
                listOf(surfaceContainerLowest, surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest)
            }
            val levels = surfaces.map { color ->
                assertEquals(1f, color.alpha, 0f)
                color.luminance()
            }
            assertTrue("Surface levels in dark mode $dark: $levels", levels.zipWithNext().all { (lower, higher) ->
                if (dark) lower < higher else lower > higher
            })
            assertReadable(scheme.onSurface, scheme.surface)
            assertReadable(scheme.onSurfaceVariant, scheme.surfaceVariant)
        }
    }

    @Test
    fun pureBlackIsBlackInTheDarkOnly() {
        val surfaces = mutableListOf<Color>()
        composeRule.setContent {
            CrosstuneTheme(darkTheme = true, pureBlack = true) { surfaces += MaterialTheme.colorScheme.surface }
            CrosstuneTheme(darkTheme = false, pureBlack = true) { surfaces += MaterialTheme.colorScheme.surface }
        }
        composeRule.waitForIdle()
        assertEquals(listOf(Color.Black, Day), surfaces.take(2))
    }

    @Test
    fun theWallpapersColorsAreAndroidsOwn() {
        val colors = mutableListOf<Color>()
        lateinit var expected: List<Color>
        composeRule.setContent {
            val context = LocalContext.current
            expected = listOf(dynamicDarkColorScheme(context).primary, dynamicLightColorScheme(context).primary)
            CrosstuneTheme(darkTheme = true, palette = Palette.WALLPAPER) { colors += MaterialTheme.colorScheme.primary }
            CrosstuneTheme(darkTheme = false, palette = Palette.WALLPAPER) { colors += MaterialTheme.colorScheme.primary }
        }
        composeRule.waitForIdle()
        assertEquals(expected, colors.take(2))
    }

    @Test
    @Config(sdk = [30])
    fun beforeAndroid12TheWallpaperIsCrosstunesOwnColors() {
        val colors = mutableListOf<Color>()
        composeRule.setContent {
            CrosstuneTheme(darkTheme = true, palette = Palette.WALLPAPER) { colors += MaterialTheme.colorScheme.primary }
        }
        composeRule.waitForIdle()
        assertEquals(VioletLight, colors.first())
    }

    @Test
    fun themeIsSkippedWhenParentRecomposesWithSameInputs() {
        var tick by mutableStateOf(0)
        var parentCompositions = 0
        var themeContentCompositions = 0
        // Hoisted so the same content instance is passed on every recomposition.
        val content: @Composable () -> Unit = { themeContentCompositions++ }
        composeRule.setContent {
            parentCompositions += tick.let { 1 }
            CrosstuneTheme(darkTheme = false, content = content)
        }
        composeRule.waitForIdle()

        tick++
        composeRule.waitForIdle()

        assertEquals(2, parentCompositions)
        assertEquals(1, themeContentCompositions)
    }

    @Test
    fun aPaletteChangedAloneRecolorsTheTheme() {
        var palette by mutableStateOf(Palette.VIOLET)
        val primaries = mutableListOf<Color>()
        composeRule.setContent {
            CrosstuneTheme(darkTheme = true, palette = palette) { primaries += MaterialTheme.colorScheme.primary }
        }
        composeRule.waitForIdle()

        palette = Palette.OCEAN
        composeRule.waitForIdle()

        assertEquals(listOf(Palette.VIOLET.dark.primary, Palette.OCEAN.dark.primary), primaries)
    }

    @Test
    fun pureBlackChangedAloneTurnsTheDarkGroundsBlackAndBack() {
        var black by mutableStateOf(false)
        val surfaces = mutableListOf<Color>()
        composeRule.setContent {
            CrosstuneTheme(darkTheme = true, pureBlack = black) { surfaces += MaterialTheme.colorScheme.surface }
        }
        composeRule.waitForIdle()

        black = true
        composeRule.waitForIdle()
        black = false
        composeRule.waitForIdle()

        assertEquals(listOf(Night, Color.Black, Night), surfaces)
    }

    /** Made at one place in the code: to Compose, the same composable lambda each time, with other words in it. */
    private fun shows(text: String): @Composable () -> Unit = { Text(text) }

    @Test
    fun whatTheThemeIsGivenToShowAloneIsShown() {
        var content by mutableStateOf(shows("First"))
        composeRule.setContent { CrosstuneTheme(darkTheme = false, content = content) }
        composeRule.onNodeWithText("First").assertExists()

        content = shows("Second")

        composeRule.onNodeWithText("Second").assertExists()
        composeRule.onNodeWithText("First").assertDoesNotExist()
    }

    @Test
    fun aThemeLeftToFollowTheSystemFollowsItsNightModeWhenNothingAboveItIsDrawnAgain() {
        var night by mutableStateOf(false)
        val primaries = mutableListOf<Color>()
        // Made once, so a change of night mode reaches the theme, which reads it, and not the code that calls it.
        val themed: @Composable () -> Unit = { CrosstuneTheme { primaries += MaterialTheme.colorScheme.primary } }
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            CompositionLocalProvider(LocalConfiguration provides configuration, content = themed)
        }
        composeRule.waitForIdle()

        night = true
        composeRule.waitForIdle()
        night = false
        composeRule.waitForIdle()

        assertEquals(listOf(Violet, VioletLight, Violet), primaries)
    }

    @Test
    @Config(sdk = [31])
    fun fromAndroid12OnTheWallpapersColorsAreAndroidsOwn() {
        val colors = mutableListOf<Color>()
        lateinit var expected: List<Color>
        composeRule.setContent {
            val context = LocalContext.current
            expected = listOf(dynamicDarkColorScheme(context).primary, dynamicLightColorScheme(context).primary)
            CrosstuneTheme(darkTheme = true, palette = Palette.WALLPAPER) { colors += MaterialTheme.colorScheme.primary }
            CrosstuneTheme(darkTheme = false, palette = Palette.WALLPAPER) { colors += MaterialTheme.colorScheme.primary }
        }
        composeRule.waitForIdle()
        assertEquals(expected, colors.take(2))
        assertTrue("Android's own colors, not the logo's: $colors", VioletLight !in colors && Violet !in colors)
    }

    @Test
    fun theNightAndDayTonesStepAwayFromTheirGroundAndKeepTheirTextReadable() {
        // From the lowest container to the highest, around the ground itself: a step lighter each at night, darker by day.
        val night = listOf(NightLowest, Night, NightLow, NightContainer, NightHigh, NightHighest)
        val day = listOf(Color.White, Day, DayLow, DayContainer, DayHigh, DayHighest)
        night.forEach { tone ->
            assertReadable(OnNight, tone)
            assertReadable(OnNightVariant, tone)
        }
        day.forEach { tone ->
            assertReadable(OnDay, tone)
            assertReadable(OnDayVariant, tone)
        }
        assertTrue("Night tones $night", night.zipWithNext().all { (lower, higher) -> lower.luminance() < higher.luminance() })
        assertTrue("Day tones $day", day.zipWithNext().all { (lower, higher) -> lower.luminance() > higher.luminance() })
    }
}
