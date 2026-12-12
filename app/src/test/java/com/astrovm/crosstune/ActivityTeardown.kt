package com.astrovm.crosstune

import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/** Gives Crosstune notification access for a media session test and returns the cleanup to run afterwards. */
internal fun grantNotificationAccess(app: Context): () -> Unit {
    val setting = "enabled_notification_listeners"
    val previous = Settings.Secure.getString(app.contentResolver, setting)
    val listener = ComponentName(app, NowPlayingListener::class.java)
    Settings.Secure.putString(app.contentResolver, setting, listener.flattenToString())
    return {
        // AndroidX keeps the old packages when the setting is null, even after Robolectric resets it.
        Settings.Secure.putString(app.contentResolver, setting, previous.orEmpty())
        NotificationManagerCompat.getEnabledListenerPackages(app)
    }
}

/**
 * Closes the screen and waits for what its view model was still doing, e.g. the end of a sign-in the
 * test didn't wait for. A cancelled coroutine finishes later, and by posting to the main thread: left
 * for the next test, it ran while Robolectric was setting that one up, and failed it with an
 * exception that was none of its own (Issue #805).
 */
internal fun ActivityController<MainActivity>.destroyAndSettle(timeoutMs: Long = 10_000L) {
    val work: Job? = runCatching { ViewModelProvider(get())[MainViewModel::class.java].viewModelScope.coroutineContext[Job] }.getOrNull()
    try {
        pause().stop().destroy()
    } catch (refused: IllegalStateException) {
        // Already closed by the test is fine: Android's lifecycle won't move a closed screen back to started, and says so.
        // The app's own failure as it stops or closes is not.
        if (!refused.isClosedScreenMoved()) throw refused
    }
    val deadline = System.currentTimeMillis() + timeoutMs
    while (work?.isCompleted == false && System.currentTimeMillis() < deadline) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10L)
    }
    assertTrue("the screen's work was still going ${timeoutMs}ms after it closed", work?.isCompleted != false)
}

/** Whether this is Android's lifecycle refusing to move a screen that's already closed. */
private fun IllegalStateException.isClosedScreenMoved() =
    stackTrace.firstOrNull()?.let { it.className == "androidx.lifecycle.LifecycleRegistryKt" && it.methodName == "checkLifecycleStateTransition" } == true &&
        message.orEmpty().startsWith("State is 'DESTROYED'")

/**
 * Runs [body], then [teardown] however it ends. When both fail, the body's error is the one reported, with the teardown's
 * added to it: a teardown that waits out work a failed body left going would otherwise report only that.
 */
internal inline fun <T> tearingDown(teardown: () -> Unit, body: () -> T): T {
    val result = try {
        body()
    } catch (failed: Throwable) {
        try {
            teardown()
        } catch (alsoFailed: Throwable) {
            failed.addSuppressed(alsoFailed)
        }
        throw failed
    }
    teardown()
    return result
}

/** Does [act] to each, even after one fails; then throws the first failure, with the rest added to it. */
internal inline fun <T> Iterable<T>.eachThenThrow(act: (T) -> Unit) {
    var first: Throwable? = null
    for (each in this) {
        try {
            act(each)
        } catch (failed: Throwable) {
            first?.addSuppressed(failed) ?: run { first = failed }
        }
    }
    first?.let { throw it }
}

/**
 * The main thread's work run, and Compose's too while [activity] is resumed. Compose waits only for a screen that is,
 * and with none it waits 2 s for one to come: before a screen opens, and once one is stopped. On CI that was 4 minutes
 * of each run, measured with JFR in the test forks.
 */
internal fun ComposeTestRule.settle(activity: ComponentActivity?) {
    if (activity?.lifecycle?.currentState == Lifecycle.State.RESUMED) waitForIdle() else shadowOf(Looper.getMainLooper()).idle()
}

/**
 * Waits for [condition], running the main thread's work before each look. Work that ends on another thread, as a
 * lookup on the network does, hands its answer back as a task on the main thread, and Compose's own wait only sleeps
 * between looks: under Robolectric nothing runs that task, so an answer that came after the test's last idle waited
 * out the whole timeout. TvTest's card from Recent stayed matching that way, once in a few hundred runs under load.
 */
internal fun ComposeTestRule.waitUntilRunningMain(timeoutMs: Long = 5_000L, condition: () -> Boolean) =
    waitUntil(timeoutMs) { shadowOf(Looper.getMainLooper()).idle(); condition() }
