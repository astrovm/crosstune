package com.astrovm.crosstune

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [SettingsValuesFitTest] on Android 8: it has no phrase rule, so Korean and Japanese are broken between two of their letters where the room runs out,
 * and a value is a size smaller until none of its lines ends inside a word, as Chinese, Korean and Japanese are asked at 200 and 240 dp at the largest font.
 * Robolectric's native text layout runs at this level, as it does at the one the other tests use.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26])
class SettingsValuesFitOnAndroid8Test(language: String, window: Int, fontScale: Float) : SettingsValuesFitTest(language, window, fontScale) {
    @Test
    fun itRunsOnAndroid8() = assertEquals(26, Build.VERSION.SDK_INT)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1} dp x{2}")
        fun cases(): List<Array<Any>> = THE_LANGUAGES_BROKEN_BETWEEN_LETTERS.flatMap { language -> listOf(200, 240).map { arrayOf<Any>(language, it, 2f) } }
    }
}

/** [SettingsValuesFitTest] on Android 12, the last without the phrase rule. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class SettingsValuesFitOnAndroid12Test(language: String, window: Int, fontScale: Float) : SettingsValuesFitTest(language, window, fontScale) {
    @Test
    fun itRunsOnAndroid12() = assertEquals(31, Build.VERSION.SDK_INT)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1} dp x{2}")
        fun cases(): List<Array<Any>> = THE_LANGUAGES_BROKEN_BETWEEN_LETTERS.flatMap { language -> listOf(200, 240).map { arrayOf<Any>(language, it, 2f) } }
    }
}

private val THE_LANGUAGES_BROKEN_BETWEEN_LETTERS = listOf("ko", "ja", "zh-rCN", "zh-rTW")
