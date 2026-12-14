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
import org.junit.Assert.assertTrue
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

    /** How red a red strip comes out, pixel by pixel across its middle, with [ends] faded, laid out as [direction] reads. */
    private fun across(ends: BarEnds, direction: LayoutDirection): List<Int> {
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
        return (0 until image.width).map { 255 - AndroidColor.green(image.getPixel(it, y)) }
    }

    private fun assertEdges(ends: BarEnds, direction: LayoutDirection, leftFaded: Boolean, rightFaded: Boolean) {
        val red = across(ends, direction)
        val fade = (20 * composeRule.density.density).toInt()
        // From the left edge in, and from the right edge in: at the edge, halfway across the fade, and just past it.
        val sides = mapOf("left" to (leftFaded to { inward: Int -> red[inward] }), "right" to (rightFaded to { inward: Int -> red[red.size - 1 - inward] }))
        for ((side, faded) in sides) {
            val (fades, at) = faded
            assertEquals("the $side edge of $ends in $direction is faded: red ${at(0)}", fades, at(0) < FADED)
            if (fades) {
                assertTrue("halfway across the $side fade of $ends in $direction, red is ${at(fade / 2)}", at(fade / 2) in HALF)
                assertTrue("just past the $side fade of $ends in $direction, red is ${at(fade + 1)}", at(fade + 1) > WHOLE)
            }
        }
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

        /** About half of red, halfway across a fade. */
        val HALF = 64..192

        /** Nearly all of red, past one. */
        const val WHOLE = 229
    }
}
