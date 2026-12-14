package com.astrovm.crosstune

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The words' options in the floating lyrics' own settings, the panel the phone's width less its margins, at the largest font in German. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
class FloatingWordsOptionsFitTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theFloatingSettingsHaveTheChoicesAndTheChipsWholeToo() {
        val actions = FloatingActions({}, {}, {}, {}, {}, { _, _ -> }, {})
        composeRule.setContent {
            CrosstuneTheme { FloatingOverApps(UiState(lyricsFor = MusicMetadata("Demo", "Band"), learning = Learning(script = Script.JAPANESE)), actions, true, {}) }
        }
        composeRule.named(testApp.getString(R.string.floating_customize)).performClick()
        composeRule.onNodeWithText(testApp.getString(R.string.lyrics_learn)).performClick()
        composeRule.waitForIdle()
        // What the panel has for its options is as wide as the choices of a stack are, the whole of the row.
        val panel = composeRule.named(choicesOf(Script.JAPANESE).first().description).getUnclippedBoundsInRoot()
        composeRule.assertChoicesFit(Script.JAPANESE, panel.right, "in the floating settings")
        composeRule.assertChipsFit(Script.JAPANESE, panel.right, "in the floating settings")
    }
}
