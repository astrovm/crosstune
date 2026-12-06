package com.astrovm.crosstune

import kotlin.math.abs

/**
 * Free YouTube Music gives an ad the next item's name and queue ID. At the end it can give the
 * next length and two starts: one as the old playback ends, and another as the new playback starts.
 * A length change alone can be a correction. Look for playback getting to the old length, then
 * returning to the start, before using the change to interpret a load or reset a follower's clock.
 */
internal class YouTubeMusicAdEnd {
    data class Item(val title: String?, val artist: String?, val length: Long, val queueId: Long?) {
        fun sameTrack(other: Item): Boolean =
            title == other.title && artist == other.artist &&
                (queueId == other.queueId || queueId == null || other.queueId == null)
    }

    /** What was heard, with the queue ID [said] as told: [item] may take the last known one where none was. */
    private data class Report(val item: Item, val clock: PlaybackClock?, val said: Long?)
    private data class Reset(val at: Long, val clock: PlaybackClock)

    /** [started] once the song may have started in no item of its queue, where its own item can't say so. */
    private data class End(
        val at: Long, val old: Item, val next: Item, val before: PlaybackClock?, val first: PlaybackClock?, val deadlineElapsed: Long,
        val started: Boolean = false,
    )

    private var last: Report? = null
    private var reset: Reset? = null
    private var end: End? = null

    val waitingSince: Long? get() = end?.at

    val sawReset: Boolean get() = end?.first != null

    /**
     * Whether a load at [positionMs] is the song waiting at its start after its ad. In no item of its queue, it is
     * only until the song may have started there: once it's played on from its start, the load is the song's own.
     */
    fun waitsFor(item: Item, positionMs: Long): Boolean {
        val pending = end?.takeIf { it.first != null } ?: return false
        val identified = identified(item)
        return pending.next == identified && (identified == item || !pending.started || positionMs <= SAME_CLOCK_MS)
    }

    /**
     * An unknown queue ID does not erase the last known one. Another song's is never kept: heard, it ends the wait, and
     * the ID with it; asked of a wait, it isn't the song waited for.
     */
    private fun identified(item: Item): Item = if (item.queueId == null) item.copy(queueId = last?.item?.queueId) else item

    /**
     * Ends the wait. An ID taken in place of none told is the wait's alone: it would name an item the queue may
     * no longer have by the next.
     */
    private fun close() {
        end = null
        last = last?.let { it.copy(item = it.item.copy(queueId = it.said)) }
    }

    /** It stopped, or its queue was replaced: no ID told before names what it plays next. */
    fun queueGone() {
        last = last?.let { it.copy(item = it.item.copy(queueId = null), said = null) }
    }

    /**
     * Records the current getter, including on a late callback. [clock] is null for a pause or
     * stop, and non-playing for buffering. A real pause always wins. Returns the old item only
     * when the new start is confirmed, so a tentative length change cannot erase a saved length.
     */
    fun heard(item: Item, clock: PlaybackClock?, at: Long, elapsed: Long): Item? {
        val previous = last?.takeIf { it.item.sameTrack(item) }
        val identified = identified(item)
        last = Report(identified, clock, item.queueId)
        if (previous == null || clock == null) {
            reset = null
            close()
            return null
        }

        val priorReset = reset?.takeIf { at - it.at < AD_END_MS }
        val nearEndReset = previous.clock?.takeIf { it.reachesEnd(item = previous.item, at = clock.start()) }
            ?.let { clock.takeIf { it.nearStart(elapsed) } }
        if (previous.item.length != item.length) {
            reset = null
            val opened = beginEnd(previous, identified, clock, priorReset?.clock ?: nearEndReset, at, elapsed)
            if (opened == null) close() else end = opened
        } else {
            reset = priorReset ?: nearEndReset?.let { Reset(at, it) }
        }
        // Said in no item of a queue that has one, it's still the same song's wait (Issue #1400).
        return advanceEnd(identified, clock, elapsed, between = identified != item)
    }

    private fun advanceEnd(item: Item, clock: PlaybackClock, elapsed: Long, between: Boolean): Item? {
        val pending = end ?: return null
        if (pending.next != item || clock.start() >= pending.deadlineElapsed) {
            close()
            return null
        }
        val first = pending.first
        if (first == null) {
            // Metadata can arrive first, while the old clock still plays. Its next reset is tentative.
            if (pending.before?.reachesEnd(pending.old, clock.start()) == true && clock.nearStart(elapsed)) {
                end = pending.copy(before = null, first = clock)
            }
            return null
        }
        if (clock.playing && clock.startsAfter(first)) {
            // In no item of its queue, this may be a step between the ad's item and the song's. The song's own item says
            // where it starts; if it never comes back by the window's end, this start is the song's.
            if (between) {
                end = pending.copy(started = true)
                return null
            }
            close()
            return pending.old
        }
        return null
    }

    /** Ends a wait over by [at]. If the song started in no item of its queue meanwhile, that was its start: returns the old item. */
    fun expire(at: Long): Item? {
        val pending = end?.takeIf { at - it.at >= AD_END_MS } ?: return null
        close()
        return pending.old.takeIf { pending.started }
    }

    private fun beginEnd(previous: Report, item: Item, clock: PlaybackClock, first: PlaybackClock?, at: Long, elapsed: Long): End? {
        val old = previous.item
        if (old.length <= 0 || item.length <= 0 || abs(item.length - old.length) <= SteadyLengths.SAME_MS) return null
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

    private fun PlaybackClock.nearStart(elapsed: Long): Boolean = positionAt(maxOf(atMs, elapsed)) in 0 until AD_END_MS

    private fun PlaybackClock.start(): Long = if (playing) atMs - (positionMs / speed.toDouble()).toLong() else atMs

    private fun PlaybackClock.startsAfter(first: PlaybackClock): Boolean =
        if (first.playing) first.positionAt(atMs) - positionMs > SAME_CLOCK_MS * first.speed else positionAt(first.atMs) <= first.positionMs
}
