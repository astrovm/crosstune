package com.astrovm.crosstune

import android.app.Application
import androidx.test.espresso.IdlingPolicies
import java.util.concurrent.TimeUnit

/**
 * The app as each Robolectric test starts it. A screen that throws while it's drawn never settles, and Compose's tests wait
 * for it to as long as Espresso lets them, a minute by default, before they report what it threw. Settling takes a test a
 * few seconds at most, so a test that broke says so in [SETTLE_SECONDS].
 */
class TestCrosstune : Application() {
    override fun onCreate() {
        super.onCreate()
        IdlingPolicies.setMasterPolicyTimeout(SETTLE_SECONDS, TimeUnit.SECONDS)
    }
}

const val SETTLE_SECONDS = 10L
