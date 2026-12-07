package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Draws the widgets again for covers that changed on disk, but only for one they [shows], and once for changes that come
 * close together: each drawing reads Recent's covers from disk, and a playlist's covers found changed one after the
 * other would otherwise draw all three widgets for each.
 */
internal class WidgetRedraws(
    scope: CoroutineScope,
    private val shows: suspend (String) -> Boolean,
    /** How long after the last change it draws, so changes in a row make one drawing. */
    waitMs: Long,
    redraw: suspend () -> Unit
) {
    private val changes = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch { changes.receiveAsFlow().collectLatest { delay(waitMs); redraw() } }
    }

    /** The cover at [url] changed on disk. */
    suspend fun changed(url: String) {
        if (shows(url)) changes.trySend(Unit)
    }
}
