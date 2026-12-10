package com.astrovm.crosstune

import android.graphics.Color.BLACK
import android.graphics.Color.WHITE
import android.graphics.Color.red
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MotionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun evenTheEndOfALongListBecomesVisibleAfterItsShortEntrance() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(120.dp).background(Color.Black)) {
                Box(Modifier.size(120.dp).enterIn(99).background(Color.White))
            }
        }

        fun center() = compose.onRoot().captureToImage().asAndroidBitmap().let { it.getPixel(40, 40) }

        compose.mainClock.advanceTimeBy(100)
        assertEquals(BLACK, center())
        compose.mainClock.advanceTimeBy(3_000)
        assertEquals(WHITE, center())
    }

    @Test
    fun theFirstItemRisesAndFadesAtTheSamePace() {
        compose.mainClock.autoAdvance = false
        var fullRise = 0f
        compose.setContent {
            fullRise = with(LocalDensity.current) { 24.dp.toPx() }
            Box(Modifier.size(120.dp).background(Color.Black)) {
                Box(Modifier.size(120.dp).enterIn(0).background(Color.White))
            }
        }

        compose.mainClock.advanceTimeBy(128)

        val picture = compose.onRoot().captureToImage().asAndroidBitmap()
        val x = 40
        val shade = red(picture.getPixel(x, 40))
        assertTrue("The first item is arriving, with pixel value $shade", shade in 1..254)
        val firstPainted = (0..40).first { red(picture.getPixel(x, it)) > 0 }
        assertEquals((1f - shade / 255f) * fullRise, firstPainted.toFloat(), 2f)
    }
}
