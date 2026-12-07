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
 * What an app opened on a song is [seen] to do with it, given [START_SONG_MS] to start it, and, not seen to, whether it
 * was [busy] within [MainViewModel.LOAD_SONG_MS] with something it plays first, as the ads YouTube without Premium and
 * Spotify's free plan play before a song: the song may still come once they're over, up to [MainViewModel.ADS_MS] more,
 * so 313 s from the open at most. Neither, the app isn't getting anywhere. With nothing to tell it by, [busy] is null.
 *
 * Only this timing is shared by the waits for a song. Each caller says what's busy, what's seen, and what's done when
 * the song never comes: for the first song, an ad, another song playing or a session that names nothing is busy, and
 * the player closes; for a later song of a list, only an ad is, and the list plays on. Both see the song once it's played
 * on for [SONG_HELD_MS], not once it's named. A song the user [paused] too early to tell from an ad, and hasn't played
 * since, leaves nothing busy: the user stopped what was getting somewhere, and the wait ends with its first window.
 */
internal suspend fun <T : Any> seenOrBusy(busy: Flow<Boolean>?, paused: EarlyPause, seen: suspend () -> T?): Pair<T?, Boolean> = coroutineScope {
    val anything = async { busy != null && withTimeoutOrNull(MainViewModel.LOAD_SONG_MS) { busy.first { it } } != null }
    val found = seen()
    (found to (found == null && anything.await() && !paused.now)).also { anything.cancel() }
}

/** What [seen] gives within [START_SONG_MS], or, should the app be [busy] meanwhile, see [seenOrBusy], within [MainViewModel.ADS_MS] more. */
internal suspend fun <T : Any> seenAfterAnyAds(busy: Flow<Boolean>, paused: EarlyPause, seen: suspend (withinMs: Long) -> T?): T? {
    val (found, wasBusy) = seenOrBusy(busy, paused) { seen(START_SONG_MS) }
    return found ?: if (wasBusy) seen(MainViewModel.ADS_MS) else null
}

/** Whether the song a wait last saw start was paused before [playBeforePauseMs], and not played since. Set by [firstHeld]. */
internal class EarlyPause {
    @Volatile
    var now = false
}

/**
 * How long a song has to play on before it's taken to: Spotify says the playing state of an ad before it marks it as one,
 * under the name of the song it plays after, 0.27 s apart on the phone.
 */
internal const val SONG_HELD_MS = 1_000L

/** Spotify can say a song is playing before it marks the ad. Give the mark half a second before trusting a pause. */
internal fun MusicService?.playBeforePauseMs(): Long = if (this == MusicService.SPOTIFY) 500L else 0L

/**
 * How long an app opened on a song is given to start it and play it on: [MainViewModel.LOAD_SONG_MS], and the
 * [SONG_HELD_MS] more a song started at its very end needs to be taken.
 */
internal const val START_SONG_MS = MainViewModel.LOAD_SONG_MS + SONG_HELD_MS

/**
 * The first of these to pass [starts], once it and each after it have passed [keeps] for [ms] without a break. One that
 * fails [keeps], differs from the first according to [same], or pauses before [playBeforePauseMs] breaks the hold;
 * that last one is told in [paused] until a value plays again. [starts] tells whether a value is playing. Calls
 * [onStarted] and keeps the value that began each hold.
 */
internal suspend fun <T> Flow<T>.firstHeld(
    ms: Long, keeps: (T) -> Boolean, starts: (T) -> Boolean, same: (T, T) -> Boolean = { _, _ -> true },
    playBeforePauseMs: Long = 0, onStarted: (T) -> Unit = {}, paused: EarlyPause
): T = channelFlow {
    var holding: SongHold<T>? = null
    collect { value ->
        val keepsNow = keeps(value)
        val playing = keepsNow && starts(value)
        if (playing) paused.now = false
        if (keepsNow && holding?.pausedTooSoon(value, playing, same) == true) paused.now = true
        if (!keepsNow || holding?.breaksOn(value, playing, same) == true) {
            holding?.job?.cancel()
            holding = null
        }
        if (holding == null && playing) {
            val next = SongHold(value, canPause = playBeforePauseMs == 0L)
            onStarted(value)
            launchKept({ job ->
                next.job = job
                holding = next
            }) {
                // No wait at all where a pause may end the hold from the start: delay(0) returns at once.
                delay(playBeforePauseMs)
                next.mayPause()
                delay(ms - playBeforePauseMs)
                send(value)
            }
        }
    }
}.first()

private class SongHold<T>(private val first: T, @Volatile private var canPause: Boolean) {
    lateinit var job: Job

    /** The song has played long enough that a pause now is the user's, not an ad's before its mark. */
    fun mayPause() {
        canPause = true
    }

    /** Another song, or one not [playing] before a pause may count, ends this hold. */
    fun breaksOn(value: T, playing: Boolean, same: (T, T) -> Boolean): Boolean = !same(first, value) || !canPause && !playing

    /** The same song, not [playing] before a pause may count: the user may have stopped it, or an ad its mark hasn't come for. */
    fun pausedTooSoon(value: T, playing: Boolean, same: (T, T) -> Boolean): Boolean = !playing && !canPause && same(first, value)
}
