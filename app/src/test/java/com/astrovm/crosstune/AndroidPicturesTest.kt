package com.astrovm.crosstune

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color.blue
import android.graphics.Color.green
import android.graphics.Color.red
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidPicturesTest {
    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Context>()

    private fun show(content: @Composable () -> Unit) = compose.setContent { CrosstuneTheme { content() } }

    private fun words(text: String) = compose.onNodeWithText(text, useUnmergedTree = true)

    @Test
    fun pixelAddsTheThreeShownLinksButXiaomiTicksThemInTheList() {
        val phone = mutableStateOf(Phone.PIXEL)
        val hosts = listOf("one.example", "two.example", "three.example", "four.example")
        show { AndroidPictures.TickLinks(phone.value, hosts) }

        hosts.take(3).forEach { words(it).assertExists() }
        words(hosts.last()).assertDoesNotExist()
        words(app.getString(R.string.android_add)).assertExists()
        words(app.getString(R.string.android_links_to_open)).assertDoesNotExist()

        compose.runOnIdle { phone.value = Phone.XIAOMI }
        hosts.take(3).forEach { words(it).assertExists() }
        words(hosts.last()).assertDoesNotExist()
        words(app.getString(R.string.android_add)).assertDoesNotExist()
        words(app.getString(R.string.android_links_to_open)).assertExists()

        compose.runOnIdle { phone.value = Phone.SAMSUNG }
        hosts.take(3).forEach { words(it).assertExists() }
        words(app.getString(R.string.android_add)).assertDoesNotExist()
        words(app.getString(R.string.android_links_to_open)).assertDoesNotExist()
    }

    @Test
    fun samsungRingsTheSwitchFirstAndTheAddressesOnceTheSwitchIsOn() {
        val switchOn = mutableStateOf(false)
        show { AndroidPictures.SamsungLinks(switchOn.value, ringSwitch = !switchOn.value) }
        val switches = app.getString(R.string.android_open_supported_links)
        val addresses = app.getString(R.string.android_supported_web_addresses)

        assertTrue(ringBeside(switches))
        assertFalse(ringBeside(addresses))

        compose.runOnIdle { switchOn.value = true }
        assertFalse(ringBeside(switches))
        assertTrue(ringBeside(addresses))
    }

    /** The sides of the red ring cross the middle of the words; no comparison to a stored image is needed. */
    private fun ringBeside(label: String): Boolean {
        val bounds = words(label).fetchSemanticsNode().boundsInRoot
        val picture = compose.onRoot().captureToImage().asAndroidBitmap()
        return picture.hasRedOnRow(bounds.center.y.toInt())
    }

    private fun Bitmap.hasRedOnRow(y: Int) = (0 until width).any { x ->
        val color = getPixel(x, y)
        red(color) > 200 && green(color) < 110 && blue(color) < 120
    }
}
