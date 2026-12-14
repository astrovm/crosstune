package com.astrovm.crosstune

import android.os.Build
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.addCallback
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/** The cover's window's Back is the cover's own, from Android 13 on, where Android tells of a gesture as it goes. */
@RunWith(RobolectricTestRunner::class)
class TieBackTest {
    private val realSdk = Build.VERSION.SDK_INT

    @After
    fun backToTheTestsOwn() = ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", realSdk)

    /** Ties a cover with a callback, in a window if [attached], at [sdk], and says how many callbacks the window was given. */
    private fun tied(sdk: Int, attached: Boolean): Int {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        // As the app is, from Android 16 on, where a window takes Back callbacks only once its app has turned them on.
        val info = activity.applicationInfo
        ReflectionHelpers.setField(info, "privateFlagsExt", ReflectionHelpers.getField<Int>(info, "privateFlagsExt") or ENABLE_ON_BACK_INVOKED_CALLBACK)
        val view = FrameLayout(activity)
        if (attached) activity.setContentView(view)
        val window = requireNotNull(activity.window.decorView.findOnBackInvokedDispatcher())
        val given = { ReflectionHelpers.getField<Map<*, *>>(window, "mAllCallbacks").size }
        val before = given()
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
        FloatingLyricsService.tieBack(view, OnBackPressedDispatcher().apply { addCallback { } })
        return given() - before
    }

    @Test
    fun fromAndroid13OnAWindowGivesAndroidTheCoversBack() {
        assertEquals(1, tied(Build.VERSION_CODES.TIRAMISU, attached = true))
        assertEquals(1, tied(Build.VERSION_CODES.BAKLAVA, attached = true))
    }

    @Test
    fun beforeAndroid13AndroidIsGivenNone() {
        assertEquals(0, tied(Build.VERSION_CODES.S_V2, attached = true))
    }

    @Test
    fun aViewWithNoWindowYetTiesNothing() {
        assertEquals(0, tied(Build.VERSION_CODES.TIRAMISU, attached = false))
    }

    private companion object {
        /** ApplicationInfo.PRIVATE_FLAG_EXT_ENABLE_ON_BACK_INVOKED_CALLBACK, which the SDK keeps out of sight. */
        const val ENABLE_ON_BACK_INVOKED_CALLBACK = 8
    }
}
