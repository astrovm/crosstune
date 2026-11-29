package com.astrovm.crosstune

import android.graphics.Color.BLACK
import android.graphics.Color.WHITE
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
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
}
