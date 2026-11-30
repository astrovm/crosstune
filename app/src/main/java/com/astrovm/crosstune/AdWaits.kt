package com.astrovm.crosstune

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What an app opened on a song is [seen] to do with it, given [MainViewModel.LOAD_SONG_MS] to start it, and, not seen to,
 * whether it was [busy] meanwhile with something it plays first, as the ads YouTube without Premium and Spotify's free
 * plan play before a song: the song may still come once they're over, up to [MainViewModel.ADS_MS] later. Neither, the
 * app isn't getting anywhere. With nothing to tell it by, [busy] is null.
 */
internal suspend fun <T : Any> seenOrBusy(busy: Flow<Boolean>?, seen: suspend () -> T?): Pair<T?, Boolean> = coroutineScope {
    val anything = async { busy != null && withTimeoutOrNull(MainViewModel.LOAD_SONG_MS) { busy.first { it } } != null }
    val found = seen()
    (found to (found == null && anything.await())).also { anything.cancel() }
}

/** What [seen] gives within [MainViewModel.LOAD_SONG_MS], or, should the app be [busy] meanwhile, see [seenOrBusy], within [MainViewModel.ADS_MS] more. */
internal suspend fun <T : Any> seenAfterAnyAds(busy: Flow<Boolean>, seen: suspend (withinMs: Long) -> T?): T? {
    val (found, wasBusy) = seenOrBusy(busy) { seen(MainViewModel.LOAD_SONG_MS) }
    return found ?: if (wasBusy) seen(MainViewModel.ADS_MS) else null
}
