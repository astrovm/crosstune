package com.astrovm.crosstune

import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * The Show as picker, in every language the app speaks at the largest fonts, in the width the lyrics menu and the floating
 * settings give it: each label whole, never broken inside a word, a button big enough to tap; and, where they share a row, each
 * label and glyph on one line. One case runs every set of choices, so the menu is made once.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WordsAsPickerFitTest(private val language: String, private val fontScale: Float) {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun everyChoiceHasItsLabelWholeAndRoomToTap() {
        RuntimeEnvironment.setQualifiers("$language-w360dp-h800dp")
        RuntimeEnvironment.setFontScale(fontScale)
        val host = OptionsHost(composeRule)
        host.show(OPTIONS_WIDTH)
        for (learning in OPTION_VARIANTS) {
            val script = learning.script ?: continue
            host.set(learning)
            composeRule.assertChoicesFit(script, OPTIONS_WIDTH, "${if (learning.fromRomaji) "from romaji " else ""}in $language at $fontScale")
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} x{1}")
        fun cases(): List<Array<Any>> = APP_LANGUAGES.flatMap { language -> listOf(2f, 3.2f).map { arrayOf<Any>(language, it) } }
    }
}
