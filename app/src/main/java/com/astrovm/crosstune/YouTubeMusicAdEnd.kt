package com.astrovm.crosstune

import kotlin.math.abs

/**
 * Free YouTube Music gives an ad the next item's name and queue ID. At the end it can give the
 * next length and two starts: one as the old playback ends, and another as the new playback starts.
 * A length change alone can be a correction. Check how playback moved across it, including
 * a skip during a pause or a seek across an ad in the middle of an episode.
 */
internal class YouTubeMusicAdEnd {
    data class Item(val title: String?, val artist: String?, val length: Long, val queueId: Long?) {
        fun sameTrack(other: Item): Boolean =
            title == other.title && artist == other.artist &&
                (queueId == other.queueId || queueId == null || other.queueId == null)
    }

    private data class Report(val item: Item, val clock: PlaybackClock?)
    private data class Pause(val item: Item, val clock: PlaybackClock)
    private enum class Kind { START, SKIP, MIDROLL }
    private data class Reset(val at: Long, val clock: PlaybackClock, val kind: Kind = Kind.START)
    private data class End(val at: Long, val old: Item, val next: Item, val before: PlaybackClock?, val first: Reset?, val deadlineElapsed: Long)

    private var last: Report? = null
    private var paused: Pause? = null
    private var reset: Reset? = null
    private var end: End? = null

    val waitingSince: Long? get() = end?.at

    val sawReset: Boolean get() = end?.first != null

    fun waitsFor(item: Item): Boolean = sawReset && end?.next == item

    /**
     * Records the current getter, including on a late callback. [clock] is null for a pause or
     * stop, and non-playing for buffering. A real pause always wins. Returns the old item only
     * when the new start is confirmed, so a tentative length change cannot erase a saved length.
     */
    fun heard(item: Item, clock: PlaybackClock?, at: Long, elapsed: Long, pause: PlaybackClock? = null): Item? {
        val previous = last?.takeIf { it.item.sameTrack(item) }
        // An unknown queue ID does not erase the last known ID for the same title and artist.
        val identified = if (item.queueId == null) item.copy(queueId = previous?.item?.queueId) else item
        last = Report(identified, clock)
        if (previous == null) paused = null
        if (previous == null || clock == null) {
            if (paused?.clock != pause) paused = pause?.let { Pause(identified, it) }
            reset = null
            end = null
            return null
        }

        val skipped = paused
        if (clock.playing) paused = null
        if (skipped != null && skipped.confirmed(previous, identified, clock, elapsed)) return skipped.item

        val priorReset = reset?.takeIf { at - it.at < AD_END_MS }
        val nearReset = nearReset(previous, clock, at, elapsed)
        if (previous.item.length != item.length) {
            reset = null
            end = beginEnd(previous, item, clock, priorReset ?: nearReset, at, elapsed)
        } else {
            reset = priorReset ?: nearReset
        }
        return advanceEnd(item, clock, elapsed)
    }

    // Skip ad can pause a short item, replace its duration while still paused, then start
    // the song only once. A pause or a length correction on its own never removes a length.
    private fun Pause.confirmed(previous: Report, next: Item, start: PlaybackClock, elapsed: Long): Boolean =
        start.playing && previous.item == next && item.length < LONGEST_AD_MS && clock.positionMs <= item.length &&
            next.length >= LONGEST_AD_MS && next.length - item.length > SteadyLengths.SAME_MS &&
            start.atMs - clock.atMs in 0 until AD_END_MS && start.nearStart(elapsed) &&
            clock.positionMs - start.positionMs >= AD_END_MS

    private fun nearReset(previous: Report, clock: PlaybackClock, at: Long, elapsed: Long): Reset? {
        val oldClock = previous.clock ?: return null
        // After a seek across a mid-roll, the episode position arrives while the session
        // still carries the ad's duration. The first position can be minutes past that end.
        if (previous.item.length < LONGEST_AD_MS && clock.positionMs - previous.item.length > SteadyLengths.SAME_MS &&
            oldClock.reachesEnd(previous.item, clock.atMs)) return Reset(at, clock, Kind.MIDROLL)
        if (!clock.nearStart(elapsed)) return null
        return when {
            oldClock.reachesEnd(item = previous.item, at = clock.start()) -> Reset(at, clock)
            oldClock.skippedAd(item = previous.item, reset = clock) -> Reset(at, clock, Kind.SKIP)
            else -> null
        }
    }

    private fun advanceEnd(item: Item, clock: PlaybackClock, elapsed: Long): Item? {
        val pending = end ?: return null
        // An episode resumes at the seek target. Backdating it to position zero would
        // extend the deadline by the entire part of the episode that was skipped.
        val first = pending.first
        val midroll = first?.kind == Kind.MIDROLL
        val origin = if (midroll) clock.atMs else clock.start()
        if (pending.next != item || origin >= pending.deadlineElapsed) {
            end = null
            return null
        }
        if (first == null) {
            // Metadata can arrive first, while the old clock still plays. Its next reset is tentative.
            if (pending.before?.reachesEnd(pending.old, clock.start()) == true && clock.nearStart(elapsed)) {
                end = pending.copy(before = null, first = Reset(pending.at, clock))
            }
            return null
        }
        if (midroll && abs(clock.positionMs - first.clock.positionMs) > SAME_CLOCK_MS) {
            end = null
            return null
        }
        if (clock.playing && clock.startsAfter(first.clock)) {
            end = null
            return pending.old
        }
        return null
    }

    fun expire(at: Long) {
        if (end?.let { at - it.at >= AD_END_MS } == true) end = null
    }

    private fun beginEnd(previous: Report, item: Item, clock: PlaybackClock, first: Reset?, at: Long, elapsed: Long): End? {
        val old = previous.item
        if (first?.kind == Kind.MIDROLL && (item.length < LONGEST_AD_MS || first.clock.positionMs >= item.length)) return null
        val delta = if (first == null || first.kind == Kind.START) abs(item.length - old.length) else item.length - old.length
        if (old.length <= 0 || item.length <= 0 || delta <= SteadyLengths.SAME_MS) return null
        val time = maxOf(elapsed, clock.atMs)
        val deadline = time + AD_END_MS
        if (first != null) return End(at, old, item, null, first, deadline)
        val playing = previous.clock ?: return null
        val continuing = clock.playing && abs(clock.positionAt(time) - playing.positionAt(time)) <= SAME_CLOCK_MS
        return if (continuing && playing.reachesEnd(old, time)) End(at, old, item, playing, null, deadline) else null
    }

    // Project the last playing clock, not the time since we first heard this item. Time paused does not count.
    private fun PlaybackClock.reachesEnd(item: Item, at: Long): Boolean =
        playing && positionAt(at).let { it >= AD_END_MS && abs(item.length - it) <= SteadyLengths.SAME_MS }

    // Tapping Skip ad resets a short ad back near 0 partway through, before the song's longer length arrives.
    private fun PlaybackClock.skippedAd(item: Item, reset: PlaybackClock): Boolean =
        playing && item.length < LONGEST_AD_MS && positionAt(reset.atMs) - reset.positionMs >= AD_END_MS

    private fun PlaybackClock.nearStart(elapsed: Long): Boolean = positionAt(maxOf(atMs, elapsed)) in 0 until AD_END_MS

    private fun PlaybackClock.start(): Long = if (playing) atMs - (positionMs / speed.toDouble()).toLong() else atMs

    private fun PlaybackClock.startsAfter(first: PlaybackClock): Boolean =
        if (first.playing) first.positionAt(atMs) - positionMs > SAME_CLOCK_MS * first.speed else positionAt(first.atMs) <= first.positionMs
}
