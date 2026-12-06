package com.astrovm.crosstune

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The bar's ends fade out its tools where more are past them: red drawn on white comes out white at a faded edge and stays red at
 * an end that doesn't fade, on the side the language starts or ends on.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BarEndFadeTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** How red the left and the right edges of a red strip come out with [ends] faded, laid out as [direction] reads. */
    private fun edges(ends: BarEnds, direction: LayoutDirection): Pair<Int, Int> {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.background(Color.White).testTag("strip")) {
                    Box(Modifier.size(200.dp, 40.dp).fadedEnds(ends).background(Color.Red))
                }
            }
        }
        val image = composeRule.onNodeWithTag("strip").captureToImage().asAndroidBitmap()
        val y = image.height / 2
        // Red is how far from white it is in green: none at white, all of it at red.
        fun red(x: Int) = 255 - AndroidColor.green(image.getPixel(x, y))
        return red(0) to red(image.width - 1)
    }

    private fun assertEdges(ends: BarEnds, direction: LayoutDirection, leftFaded: Boolean, rightFaded: Boolean) {
        val (left, right) = edges(ends, direction)
        assertEquals("the left edge of $ends in $direction is faded: red $left", leftFaded, left < FADED)
        assertEquals("the right edge of $ends in $direction is faded: red $right", rightFaded, right < FADED)
    }

    @Test
    fun withNothingPastEitherEndNeitherFades() = assertEdges(BarEnds(start = false, end = false), LayoutDirection.Ltr, leftFaded = false, rightFaded = false)

    @Test
    fun leftToRightTheEndFadesOnTheRight() = assertEdges(BarEnds(start = false, end = true), LayoutDirection.Ltr, leftFaded = false, rightFaded = true)

    @Test
    fun leftToRightTheStartFadesOnTheLeft() = assertEdges(BarEnds(start = true, end = false), LayoutDirection.Ltr, leftFaded = true, rightFaded = false)

    @Test
    fun rightToLeftTheEndFadesOnTheLeft() = assertEdges(BarEnds(start = false, end = true), LayoutDirection.Rtl, leftFaded = true, rightFaded = false)

    @Test
    fun rightToLeftTheStartFadesOnTheRight() = assertEdges(BarEnds(start = true, end = false), LayoutDirection.Rtl, leftFaded = false, rightFaded = true)

    @Test
    fun bothEndsFadeBetween() = assertEdges(BarEnds(start = true, end = true), LayoutDirection.Ltr, leftFaded = true, rightFaded = true)

    private companion object {
        /** Under a tenth of red is faded out. */
        const val FADED = 26
    }
}
