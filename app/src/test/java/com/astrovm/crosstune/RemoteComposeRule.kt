package com.astrovm.crosstune

import androidx.compose.ui.input.InputMode
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry

/**
 * A compose rule for a TV or a keyboard: each test starts out of touch mode, as a remote leaves it. Compose's own rule
 * starts each test in touch mode, and a key sent through it doesn't leave it, so nothing a remote could reach takes focus.
 */
internal fun createRemoteComposeRule() = createEmptyComposeRule(ComposeUiTestConfig(inputMode = InputMode.Keyboard))

/**
 * [block] out of touch mode, as a keyboard or a remote leaves it, in a test whose rule starts in it. Only windows made
 * after this leave it, as Robolectric tells only new windows: so it's called before the screen or sheet opens.
 */
internal fun <T> outOfTouchMode(block: () -> T): T {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.setInTouchMode(false)
    try {
        return block()
    } finally {
        instrumentation.resetInTouchMode()
    }
}
