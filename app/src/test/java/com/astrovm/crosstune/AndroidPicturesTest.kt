package com.astrovm.crosstune

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color.blue
import android.graphics.Color.green
import android.graphics.Color.red
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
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
        val pixel = words(hosts.first()).fetchSemanticsNode().boundsInRoot.left

        compose.runOnIdle { phone.value = Phone.XIAOMI }
        hosts.take(3).forEach { words(it).assertExists() }
        words(hosts.last()).assertDoesNotExist()
        words(app.getString(R.string.android_add)).assertDoesNotExist()
        words(app.getString(R.string.android_links_to_open)).assertExists()
        val xiaomi = words(hosts.first()).fetchSemanticsNode().boundsInRoot.left

        compose.runOnIdle { phone.value = Phone.SAMSUNG }
        hosts.take(3).forEach { words(it).assertExists() }
        words(app.getString(R.string.android_add)).assertDoesNotExist()
        words(app.getString(R.string.android_links_to_open)).assertDoesNotExist()
        val samsung = words(hosts.first()).fetchSemanticsNode().boundsInRoot.left
        assertTrue("Pixel's checkbox and Xiaomi's circle precede the link. Samsung's switch follows it", pixel > samsung && xiaomi > samsung)
        assertTrue("Pixel's checkbox takes more room than Xiaomi's circle", pixel > xiaomi)
    }

    @Test
    fun samsungRingsTheSwitchFirstAndTheAddressesOnceTheSwitchIsOn() {
        val switchOn = mutableStateOf(false)
        var activeSwitchColor = 0
        show {
            activeSwitchColor = MaterialTheme.colorScheme.primary.toArgb()
            AndroidPictures.SamsungLinks(switchOn.value, ringSwitch = !switchOn.value)
        }
        val switches = app.getString(R.string.android_open_supported_links)
        val addresses = app.getString(R.string.android_supported_web_addresses)

        assertTrue(ringBeside(switches))
        assertFalse(ringBeside(addresses))
        assertFalse(colorAfter(switches, activeSwitchColor))

        compose.runOnIdle { switchOn.value = true }
        assertFalse(ringBeside(switches))
        assertTrue(ringBeside(addresses))
        assertTrue(colorAfter(switches, activeSwitchColor))
    }

    @Test
    fun theOverlayGuideShowsASwitchOnSamsungAndAWayOnOnPixel() {
        val phone = mutableStateOf(Phone.SAMSUNG)
        var switchOutline = 0
        show {
            switchOutline = MaterialTheme.colorScheme.outline.toArgb()
            AndroidPictures.OverlayRow(phone.value)
        }
        val name = app.getString(R.string.app_name)
        assertTrue(colorAfter(name, switchOutline))

        compose.runOnIdle { phone.value = Phone.PIXEL }
        assertFalse(colorAfter(name, switchOutline))
        assertTrue(ringBeside(name))
    }

    @Test
    fun theChoiceToChangeIsRingedWhileTheOldChoiceStillHasItsMark() {
        val phone = mutableStateOf(Phone.XIAOMI)
        val chooseApp = mutableStateOf(true)
        show { AndroidPictures.InTheAppOrBrowser(phone.value, chooseApp.value) }
        val inApp = app.getString(R.string.android_in_the_app)
        val browser = app.getString(R.string.android_in_your_browser)
        fun indentation(label: String) = words(label).fetchSemanticsNode().boundsInRoot.left

        // The browser was selected, which Xiaomi shows with a tick to the left of its words.
        assertTrue(indentation(browser) > indentation(inApp))
        assertTrue(ringBeside(inApp))
        assertFalse(ringBeside(browser))

        compose.runOnIdle { chooseApp.value = false }
        assertTrue(indentation(inApp) > indentation(browser))
        assertFalse(ringBeside(inApp))
        assertTrue(ringBeside(browser))

        // Pixel puts radio controls beside both options, so the words line up.
        compose.runOnIdle { phone.value = Phone.PIXEL }
        assertTrue(kotlin.math.abs(indentation(inApp) - indentation(browser)) < 1f)
    }

    @Test
    fun notificationAccessAndPermissionsUseTheNamesOnThatPhone() {
        val phone = mutableStateOf(Phone.SAMSUNG)
        val permissions = mutableStateOf(false)
        show {
            if (permissions.value) AndroidPictures.PermissionsRow(phone.value) else AndroidPictures.AccessSwitch(phone.value)
        }
        val access = app.getString(R.string.android_allow_notification_access)
        val name = app.getString(R.string.app_name)
        words(name).assertExists()
        words(access).assertDoesNotExist()

        compose.runOnIdle { phone.value = Phone.PIXEL }
        words(access).assertExists()
        words(name).assertDoesNotExist()

        compose.runOnIdle { permissions.value = true }
        words(app.getString(R.string.android_permissions)).assertExists()
        words(app.getString(R.string.android_app_permissions)).assertDoesNotExist()

        compose.runOnIdle { phone.value = Phone.XIAOMI }
        words(app.getString(R.string.android_app_permissions)).assertExists()
        words(app.getString(R.string.android_permissions)).assertDoesNotExist()
    }

    @Test
    fun eachPictureShowsTheChoiceOrSettingTheUserNeedsToFind() {
        val pages: List<@Composable () -> Unit> = listOf(
            { AndroidPictures.AddLink() }, { AndroidPictures.AllowDialog() }, { AndroidPictures.DeniedDialog() },
            { AndroidPictures.RestrictedMenu() }, { AndroidPictures.MicrophoneRow() }, { AndroidPictures.MicrophoneChoices() },
            { AndroidPictures.OverlayRow(Phone.SAMSUNG) }, { AndroidPictures.OverlaySwitch() }
        )
        val expected = listOf(
            listOf(R.string.android_links_to_open, R.string.android_add_link),
            listOf(R.string.android_deny, R.string.allow_button),
            listOf(R.string.android_restricted_setting, R.string.android_close),
            listOf(R.string.follow_help_app_info, R.string.android_allow_restricted),
            listOf(R.string.android_microphone),
            listOf(R.string.android_allow_while_using, R.string.android_ask_every_time, R.string.android_dont_allow),
            listOf(R.string.app_name),
            listOf(R.string.android_display_over_apps)
        )
        val page = mutableIntStateOf(0)
        show { pages[page.intValue]() }
        expected.forEachIndexed { index, rows ->
            compose.runOnIdle { page.intValue = index }
            rows.forEach { words(app.getString(it)).assertExists() }
        }
    }

    /** The sides of the red ring cross the middle of the words; no comparison to a stored image is needed. */
    private fun ringBeside(label: String): Boolean {
        val bounds = words(label).fetchSemanticsNode().boundsInRoot
        val picture = compose.onRoot().captureToImage().asAndroidBitmap()
        return picture.hasRedOnRow(bounds.center.y.toInt())
    }

    /** Check the mark beside the choice, independently of which words and ring are drawn. */
    private fun colorAfter(label: String, color: Int): Boolean {
        val bounds = words(label).fetchSemanticsNode().boundsInRoot
        val picture = compose.onRoot().captureToImage().asAndroidBitmap()
        return (bounds.right.toInt() until picture.width).any { x ->
            (bounds.top.toInt() until bounds.bottom.toInt()).any { y -> picture.getPixel(x, y) == color }
        }
    }

    private fun Bitmap.hasRedOnRow(y: Int) = (0 until width).any { x ->
        val color = getPixel(x, y)
        red(color) > 200 && green(color) < 110 && blue(color) < 120
    }
}
