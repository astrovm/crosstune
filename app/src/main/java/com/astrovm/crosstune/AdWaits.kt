package com.astrovm.crosstune

import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
 * on for [SONG_HELD_MS], not once it's named. A song the user paused too early to tell from an ad, see [HeldPlay.pausedEarly],
 * leaves nothing busy: the user stopped what was getting somewhere, and the wait ends with its first window. Unless one
 * of the app's [ads] comes next: Spotify can mark one before it says anything plays under the song's name.
 */
internal suspend fun <T : Any> seenOrBusy(
    busy: Flow<Boolean>?, ads: Flow<Boolean>?, play: HeldPlay<*>, seen: suspend () -> T?
): Pair<T?, Boolean> = coroutineScope {
    val anything = async { busy != null && withTimeoutOrNull(MainViewModel.LOAD_SONG_MS) { busy.first { it } } != null }
    val adAfterPause = launch { ads?.collect { if (it) play.pausedEarly = false } }
    val found = seen()
    adAfterPause.cancel()
    (found to (found == null && anything.await() && !play.pausedEarly)).also { anything.cancel() }
}

/** What [seen] gives within [START_SONG_MS], or, should the app play any [ads] meanwhile, see [seenOrBusy], within [MainViewModel.ADS_MS] more. */
internal suspend fun <T : Any> seenAfterAnyAds(ads: Flow<Boolean>, play: HeldPlay<*>, seen: suspend (withinMs: Long) -> T?): T? {
    val (found, wasBusy) = seenOrBusy(ads, ads, play) { seen(START_SONG_MS) }
    return found ?: if (wasBusy) seen(MainViewModel.ADS_MS) else null
}

/**
 * What the holds of one wait for a song share, from the wait before any ads to the wait after: when the song a hold began
 * with started to play, by [now], so the second wait counts the time already played; and whether it
 * was [pausedEarly]. Set by [firstHeld].
 */
internal class HeldPlay<T>(private val now: () -> Long) {
    /** The song was paused before [playBeforePauseMs], and hasn't played since. */
    @Volatile
    var pausedEarly = false

    private var started: Pair<T, Long>? = null

    /** How long [value] has played: since the hold a wait's end cut off began, if that was [same] song; else none. */
    fun playedMs(value: T, same: (T, T) -> Boolean): Long {
        val at = started?.takeIf { same(it.first, value) }?.second ?: now().also { started = value to it }
        return now() - at
    }

    /** The song isn't playing any more: a hold after this starts its count again. */
    fun broke() {
        started = null
    }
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
 * that last one is told in [play] until a value plays again. [starts] tells whether a value is playing. Calls
 * [onStarted] and keeps the value that began each hold. A hold of the song an earlier wait's hold was cut off on counts
 * both [ms] and [playBeforePauseMs] from when that one began, see [HeldPlay].
 */
internal suspend fun <T> Flow<T>.firstHeld(
    ms: Long, keeps: (T) -> Boolean, starts: (T) -> Boolean, same: (T, T) -> Boolean = { _, _ -> true },
    playBeforePauseMs: Long = 0, onStarted: (T) -> Unit = {}, play: HeldPlay<T>
): T = channelFlow {
    var holding: SongHold<T>? = null
    collect { value ->
        val keepsNow = keeps(value)
        val playing = keepsNow && starts(value)
        if (playing) play.pausedEarly = false else play.broke()
        if (keepsNow && holding?.pausedTooSoon(value, playing, same) == true) play.pausedEarly = true
        if (!keepsNow || holding?.breaksOn(value, playing, same) == true) {
            holding?.job?.cancel()
            holding = null
        }
        if (holding == null && playing) {
            val played = play.playedMs(value, same).coerceIn(0L, ms)
            val beforePause = (playBeforePauseMs - played).coerceAtLeast(0)
            val next = SongHold(value, canPause = beforePause == 0L)
            onStarted(value)
            launchKept({ job ->
                next.job = job
                holding = next
            }) {
                // No wait at all where a pause may end the hold from the start: delay(0) returns at once.
                delay(beforePause)
                next.mayPause()
                delay(ms - played - beforePause)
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
