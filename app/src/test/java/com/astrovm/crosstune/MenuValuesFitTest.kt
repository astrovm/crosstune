package com.astrovm.crosstune

import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * The values at the end of the lyrics menu's rows in every language the app speaks, in a 200 dp and a 240 dp window at the
 * largest font, with each of the 21 languages to translate into picked in turn: none is broken inside a word.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MenuValuesFitTest(private val language: String, private val window: Int) {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun noValueIsBrokenInsideAWord() {
        RuntimeEnvironment.setQualifiers("$language-w${window}dp-h2400dp-xxhdpi")
        RuntimeEnvironment.setFontScale(2f)
        val menu = MenuValues(composeRule)
        menu.show()
        val tags = listOf<String?>(null) + AppLanguage.translationTags
        assertEquals(tags.size * 4 * 2, menu.assertValuesWhole(tags, "$language in $window dp"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1} dp")
        fun cases(): List<Array<Any>> = APP_LANGUAGES.flatMap { language -> listOf(200, 240).map { arrayOf<Any>(language, it) } }
    }
}
