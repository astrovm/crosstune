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

        fun sameMetadata(other: Item): Boolean =
            title == other.title && artist == other.artist && abs(length - other.length) <= SteadyLengths.SAME_MS
    }

    private data class Report(val item: Item, val clock: PlaybackClock?, val inherited: Boolean)
    private data class Pause(val item: Item, val clock: PlaybackClock)
    private data class Reset(val at: Long, val clock: PlaybackClock, val skip: Boolean = false, val earliestTarget: Long? = null) {
        // Only progress beyond the observed position can justify backdating a resume.
        val originPosition: Long get() = if (earliestTarget == null) 0 else clock.positionMs
    }
    private data class End(
        val at: Long,
        val old: Item,
        val next: Item,
        val ad: PlaybackClock,
        val first: Reset?,
        val deadlineElapsed: Long,
    )

    private var last: Report? = null
    private var paused: Pause? = null
    private var reset: Reset? = null
    private var end: End? = null

    val waitingSince: Long? get() = end?.at

    val sawReset: Boolean get() = end?.first != null

    fun waitsFor(item: Item): Boolean {
        val pending = end ?: return false
        return pending.first != null && pending.matches(item)
    }

    // A player can round the episode duration to whole seconds while it buffers.
    private fun End.matches(item: Item): Boolean = next.queueId == item.queueId && next.sameMetadata(item)

    /**
     * Records the current getter, including on a late callback. [clock] is null for a pause or
     * stop, and non-playing for buffering. A real pause always wins. Returns the old item only
     * when the new start is confirmed, so a tentative length change cannot erase a saved length.
     */
    fun heard(item: Item, clock: PlaybackClock?, at: Long, elapsed: Long, pause: PlaybackClock? = null): Item? {
        val same = last?.takeIf { it.item.sameTrack(item) }
        // Match SteadyLengths: keep the first known length across rounded reports so a
        // confirmed ad removes exactly the length we saved. Retain a known queue ID too.
        val identified = if (same == null) item else item.copy(
            queueId = item.queueId ?: same.item.queueId,
            length = if (same.item.sameMetadata(item)) same.item.length else item.length,
        )
        val previous = record(identified, clock, same, elapsed)
        if (previous == null || clock == null) {
            paused = rememberPause(previous, identified, pause)
            reset = null
            end = null
            return null
        }

        val skipped = paused
        if (clock.playing) paused = null
        if (skipped != null && skipped.confirmed(previous, identified, clock, elapsed)) return skipped.item

        val candidate = reset?.takeIf { at - it.at < AD_END_MS } ?: nearReset(previous, clock, at, elapsed)
        if (previous.item.length != identified.length) {
            reset = null
            end = beginEnd(previous, item, clock, candidate, at, elapsed)
        } else {
            reset = candidate
        }
        return advanceEnd(item, clock, elapsed)
    }

    // The queue ID and metadata can arrive in either order. A fresh start on the new
    // item can play an ad. A continuing clock must not claim the old item's length.
    private fun record(item: Item, clock: PlaybackClock?, same: Report?, elapsed: Long): Report? {
        val prior = last
        val inherited = prior != null && prior.item.sameMetadata(item) && (same == null || same.inherited) &&
            (clock?.nearStart(elapsed) != true || (prior.clock != null && !clock.startsAfter(prior.clock)))
        last = Report(item, clock, inherited)
        return same?.takeUnless { it.inherited }
    }

    // A new queue item can arrive paused with the previous recording's duration.
    // Require playback of this item before remembering its first pause.
    private fun rememberPause(previous: Report?, item: Item, pause: PlaybackClock?): Pause? = when {
        previous == null || pause == null -> null
        previous.clock?.playing == true && previous.item == item -> Pause(item, pause)
        // A repeated pause can have a new timestamp. Keep the original deadline.
        else -> paused?.takeIf { it.clock.positionMs == pause.positionMs }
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
        clock.midrollTarget(previous.item, oldClock)?.let { return Reset(at, clock, earliestTarget = it) }
        if (!clock.nearStart(elapsed)) return null
        return when {
            oldClock.reachesEnd(item = previous.item, at = clock.start()) -> Reset(at, clock)
            oldClock.skippedAd(item = previous.item, reset = clock) -> Reset(at, clock, skip = true)
            else -> null
        }
    }

    // An ad can finish on either side of its reported end. Allow that discrepancy
    // when comparing a projected target with a possible rewind. It is not playback
    // time and must never extend the deadline or change the reported position.
    private fun PlaybackClock.midrollTarget(old: Item, before: PlaybackClock): Long? {
        if (old.length >= LONGEST_AD_MS || positionMs - old.length <= SteadyLengths.SAME_MS || !before.reachesEnd(old, atMs)) return null
        val adEnd = before.atMs + ((old.length - before.positionMs) / before.speed.toDouble()).toLong()
        return positionAt(atMs - abs(atMs - adEnd))
    }

    private fun PlaybackClock.inEpisode(item: Item): Boolean = item.length >= LONGEST_AD_MS && positionMs < item.length

    // Metadata can arrive first, while the old clock still plays.
    private fun End.withFirst(item: Item, clock: PlaybackClock, elapsed: Long): End {
        val target = clock.midrollTarget(old, ad)
        val reset = when {
            target != null && clock.inEpisode(item) -> Reset(at, clock, earliestTarget = target)
            ad.reachesEnd(old, clock.start()) && clock.nearStart(elapsed) -> Reset(at, clock)
            else -> return this
        }
        return copy(first = reset)
    }

    private fun advanceEnd(item: Item, clock: PlaybackClock, elapsed: Long): Item? {
        val pending = end ?: return null
        val first = pending.first
        val current = if (first == null) pending.withFirst(item, clock, elapsed) else pending
        // A refresh can read the clock after the deadline. Count only playback since
        // the target when reconstructing the restart time.
        val origin = clock.start(current.first?.originPosition ?: 0)
        if (!pending.matches(item) || origin >= pending.deadlineElapsed) {
            end = null
            return null
        }
        if (first == null) {
            end = current
            return null
        }
        if (clock.playing && clock.startsAfter(first.clock)) {
            end = null
            if (first.earliestTarget != null && (!clock.inEpisode(item) || clock.positionMs < first.earliestTarget - SAME_CLOCK_MS)) return null
            return pending.old
        }
        return null
    }

    fun expire(at: Long) {
        if (end?.let { at - it.at >= AD_END_MS } == true) end = null
    }

    private fun beginEnd(previous: Report, item: Item, clock: PlaybackClock, first: Reset?, at: Long, elapsed: Long): End? {
        val old = previous.item
        if (old.length <= 0 || item.length <= 0) return null
        if (first != null && first.earliestTarget != null && !first.clock.inEpisode(item)) return null
        if (first?.skip == true && item.length < old.length) return null
        val time = maxOf(elapsed, clock.atMs)
        val deadline = time + AD_END_MS
        val playing = previous.clock ?: return null
        if (first != null) return End(at, old, item, playing, first, deadline)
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

    private fun PlaybackClock.start(target: Long = 0): Long =
        if (playing) atMs - ((positionMs - target).coerceAtLeast(0) / speed.toDouble()).toLong() else atMs

    private fun PlaybackClock.startsAfter(first: PlaybackClock): Boolean =
        if (first.playing) first.positionAt(atMs) - positionMs > SAME_CLOCK_MS * first.speed else positionAt(first.atMs) <= first.positionMs
}
