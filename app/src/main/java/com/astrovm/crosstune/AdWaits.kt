package com.astrovm.crosstune

import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What an app opened on a song is [seen] to do with it, given [MainViewModel.LOAD_SONG_MS] to start it, and, not seen to,
 * whether it was [busy] meanwhile with something it plays first, as the ads YouTube without Premium and Spotify's free
 * plan play before a song: the song may still come once they're over, up to [MainViewModel.ADS_MS] more, so 312 s from
 * the open at most. Neither, the app isn't getting anywhere. With nothing to tell it by, [busy] is null.
 *
 * Only this timing is shared by the waits for a song. Each caller says what's busy, what's seen, and what's done when
 * the song never comes: for the first song, an ad, another song playing or a session that names nothing is busy, and
 * the player closes; for a later song of a list, only an ad is, and the list plays on. Both see the song once it's played
 * on for [SONG_HELD_MS], not once it's named.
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

/**
 * How long a song has to play on before it's taken to: Spotify says the playing state of an ad before it marks it as one,
 * under the name of the song it plays after, 0.27 s apart on the phone.
 */
internal const val SONG_HELD_MS = 1_000L

/** The latest of these once [test] has held for each, without a break, for [ms]. */
internal suspend fun <T : Any> Flow<T>.firstHeld(ms: Long, test: (T) -> Boolean): T = channelFlow {
    var latest: T? = null
    var holding: Job? = null
    collect { value ->
        latest = value
        if (!test(value)) {
            holding?.cancel()
            holding = null
        } else if (holding == null) {
            launchKept({ holding = it }) { delay(ms); send(latest) }
        }
    }
}.first()
