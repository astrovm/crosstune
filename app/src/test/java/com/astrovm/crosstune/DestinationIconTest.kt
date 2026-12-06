package com.astrovm.crosstune

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The letter tile a destination with no icon of its own gets: its first letter, on a color that tells what it is. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DestinationIconTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val primary = Color(0xFF00AA00)
    private val tertiary = Color(0xFF0000AA)

    /** [destination]'s tile alone, checked for [shown] as its letter, and the color drawn near its top middle. */
    private fun tile(destination: Destination, shown: String): Int {
        composeRule.setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = primary, tertiary = tertiary)) {
                DestinationIcon(destination, emptySet(), size = 48.dp)
            }
        }
        val tile = composeRule.onNode(hasTestTag("destination-icon:" + destination.key), useUnmergedTree = true)
        tile.assert(hasAnyDescendant(hasText(shown)))
        // Inside the rounded corners and clear of the letter.
        return tile.captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height / 10) }
    }

    @Test
    fun aSiteWithItsOwnColorIsOnIt() {
        assertEquals(Color(checkNotNull(Frontend.INVIDIOUS.color)).toArgb(), tile(Destination.Alternative(Frontend.INVIDIOUS), "I"))
    }

    @Test
    fun aFrontendWithNoColorOrIconIsOnThePrimary() {
        // NewPipe has no color, and it isn't on the phone, so it has no icon either.
        assertEquals(primary.toArgb(), tile(Destination.Alternative(Frontend.NEWPIPE), "N"))
    }

    @Test
    fun aWebPlayerOfTheUsersOwnIsOnTheTertiary() {
        val own = Destination.Custom("own", "\u30AB\u3099\u304B\u306A", "own://search/{query}")
        assertEquals(tertiary.toArgb(), tile(own, "\u30AB\u3099"))
    }
}
