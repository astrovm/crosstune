package com.astrovm.crosstune

import android.os.Build
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.addCallback
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/** The cover's window's Back is the cover's own, from Android 13 on, where Android tells of a gesture as it goes. */
@RunWith(RobolectricTestRunner::class)
class TieBackTest {
    private val realSdk = Build.VERSION.SDK_INT

    @After
    fun backToTheTestsOwn() = ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", realSdk)

    private class Window : OnBackInvokedDispatcher {
        var registered = 0

        override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) {
            registered++
        }

        override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) = Unit
    }

    /** Ties a cover with a callback to [window] at [sdk], and says how many callbacks Android was given. */
    private fun tied(sdk: Int, window: Window?): Int {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
        val view = object : FrameLayout(ApplicationProvider.getApplicationContext()) {
            override fun findOnBackInvokedDispatcher() = window
        }
        val back = OnBackPressedDispatcher().apply { addCallback { } }
        FloatingLyricsService.tieBack(view, back)
        return window?.registered ?: 0
    }

    @Test
    fun fromAndroid13OnAWindowGivesAndroidTheCoversBack() {
        assertEquals(1, tied(Build.VERSION_CODES.TIRAMISU, Window()))
        assertEquals(1, tied(Build.VERSION_CODES.BAKLAVA, Window()))
    }

    @Test
    fun beforeAndroid13AndroidIsGivenNone() {
        val window = Window()
        assertEquals(0, tied(Build.VERSION_CODES.S_V2, window))
    }

    @Test
    fun aViewWithNoWindowYetTiesNothing() {
        assertEquals(0, tied(Build.VERSION_CODES.TIRAMISU, null))
    }
}
