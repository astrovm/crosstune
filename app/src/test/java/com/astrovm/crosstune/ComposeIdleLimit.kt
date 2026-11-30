package com.astrovm.crosstune

import androidx.test.espresso.IdlingPolicies
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin
import java.util.concurrent.TimeUnit

/**
 * How long Compose's tests wait for the screen to settle before they fail, in every Robolectric test: Robolectric
 * runs this before each test, as META-INF/services names it.
 *
 * A screen that throws while it's composed again as it's laid out, as a Scaffold's slots are once the state handed
 * to them changes, doesn't fail the wait at once. Compose keeps the exception for after the wait, and the broken
 * composition still asks to be composed, so the wait spins until Espresso's master idling policy gives up, 60 s by
 * default. Under PIT that's longer than a test is given, and a change that breaks the screen was counted as timed
 * out, not caught (PR #1326, `PlayButton`). 10 s still fails a broken screen well inside PIT's time for a test.
 *
 * On a 4-core machine the suite's longest wait, the first screen [CardButtonsLayoutTest] draws, took 2.4 to 3.3 s and
 * was the only one over 2 s, so 10 s leaves it 3 times that.
 */
class ComposeIdleLimit : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        IdlingPolicies.setMasterPolicyTimeout(IDLE_LIMIT_S, TimeUnit.SECONDS)
    }

    companion object {
        const val IDLE_LIMIT_S = 10L
    }
}
