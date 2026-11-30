package com.astrovm.crosstune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws the lyrics menu's layers for the pull request: not part of the fix, run by hand with SHOT_DIR and SHOT_NAME set. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayerChipsShotsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun shoot(name: String) {
        val line = LyricLine(1_000, "夜空に星が")
        val state = UiState(
            lyricsFor = MusicMetadata("Night Song", "Band"), lyrics = line.text, lyricLines = listOf(line),
            learning = Learning(script = Script.JAPANESE, readings = true, translation = true)
        )
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        composeRule.waitForIdle()
        val learn = ApplicationProvider.getApplicationContext<Application>().getString(R.string.lyrics_learn)
        composeRule.onAllNodes(hasContentDescription(learn))[0].performClick()
        composeRule.waitForIdle()
        val dir = File(System.getenv("SHOT_DIR") ?: "build/layer-chip-shots").apply { mkdirs() }
        val prefix = System.getenv("SHOT_NAME") ?: "shot"
        File(dir, "$prefix-$name-menu.png").outputStream().use { composeRule.onNodeWithTag("lyrics-display-options").captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        File(dir, "$prefix-$name-screen.png").outputStream().use { composeRule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-xxhdpi", fontScale = 2f)
    fun germanAtTwo() = shoot("de-2.0")

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-xxhdpi", fontScale = 1f)
    fun englishAtOne() = shoot("en-1.0")
}
