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

    private data class Report(val item: Item, val clock: PlaybackClock?, val inherited: Item?)
    private data class Pause(val item: Item, val clock: PlaybackClock)
    private enum class Kind { START, SKIP, MIDROLL }
    private data class Reset(val at: Long, val clock: PlaybackClock, val kind: Kind = Kind.START)
    private data class End(val at: Long, val old: Item, val next: Item, val reference: PlaybackClock, val kind: Kind?, val deadlineElapsed: Long)

    private var last: Report? = null
    private var paused: Pause? = null
    private var reset: Reset? = null
    private var end: End? = null

    val waitingSince: Long? get() = end?.at

    val sawReset: Boolean get() = end?.kind != null

    fun waitsFor(item: Item): Boolean {
        val pending = end ?: return false
        return pending.kind != null && pending.matches(item)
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
        // An unknown queue ID does not erase the last known ID for the same title and artist.
        val identified = if (item.queueId == null && same != null) item.copy(queueId = same.item.queueId) else item
        val previous = record(identified, clock, same)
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
        if (previous.item.length != item.length && end?.matches(item) != true) {
            reset = null
            end = beginEnd(previous, item, clock, candidate, at, elapsed)
        } else {
            reset = candidate
        }
        return advanceEnd(item, clock, elapsed)
    }

    // A new queue ID can arrive before its metadata, even while playing. Until that metadata
    // changes, the old length still belongs to the previous queue item and cannot be discarded.
    private fun record(item: Item, clock: PlaybackClock?, same: Report?): Report? {
        val inherited = if (same == null) last?.item else same.inherited
        last = Report(item, clock, inherited?.takeIf { it.sameMetadata(item) })
        return same?.takeIf { it.inherited == null }
    }

    // A new queue item can arrive paused with the previous recording's duration.
    // Require playback of this item before remembering its first pause.
    private fun rememberPause(previous: Report?, item: Item, pause: PlaybackClock?): Pause? = when {
        previous == null || pause == null -> null
        previous.clock?.playing == true && previous.item == item -> Pause(item, pause)
        else -> paused?.takeIf { it.clock == pause }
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
        if (clock.afterMidroll(previous.item, oldClock)) return Reset(at, clock, Kind.MIDROLL)
        if (!clock.nearStart(elapsed)) return null
        return when {
            oldClock.reachesEnd(item = previous.item, at = clock.start()) -> Reset(at, clock)
            oldClock.skippedAd(item = previous.item, reset = clock) -> Reset(at, clock, Kind.SKIP)
            else -> null
        }
    }

    private fun PlaybackClock.afterMidroll(old: Item, before: PlaybackClock): Boolean =
        old.length < LONGEST_AD_MS && positionMs - old.length > SteadyLengths.SAME_MS && before.reachesEnd(old, atMs)

    private fun PlaybackClock.inEpisode(item: Item): Boolean = item.length >= LONGEST_AD_MS && positionMs < item.length

    // Metadata can arrive first, while the old clock still plays. In that case reference
    // holds the ad clock until the first report of the new start or episode position.
    private fun End.withFirst(clock: PlaybackClock, elapsed: Long): End {
        val resetKind = when {
            clock.afterMidroll(old, reference) && clock.inEpisode(next) -> Kind.MIDROLL
            reference.reachesEnd(old, clock.start()) && clock.nearStart(elapsed) -> Kind.START
            else -> return this
        }
        return copy(reference = clock, kind = resetKind)
    }

    private fun advanceEnd(item: Item, clock: PlaybackClock, elapsed: Long): Item? {
        val pending = end ?: return null
        val current = if (pending.kind == null) pending.withFirst(clock, elapsed) else pending
        // Only starts near zero can be backdated. An episode resumes at the seek target.
        val midroll = current.kind == Kind.MIDROLL
        val origin = if (midroll) clock.atMs else clock.start()
        if (!pending.matches(item) || origin >= pending.deadlineElapsed) {
            end = null
            return null
        }
        if (pending.kind == null) {
            end = current
            return null
        }
        // A getter can project the provisional start forward while the player is loading.
        // Compare the target only once a second start has actually arrived.
        if (clock.playing && clock.startsAfter(pending.reference)) {
            end = null
            if (midroll && !clock.resumesIn(item, pending.reference)) return null
            return pending.old
        }
        return null
    }

    // The second getter can already have advanced past the target. startsAfter rules out
    // the first clock's normal progress. A rewind past the target is a different seek.
    private fun PlaybackClock.resumesIn(item: Item, first: PlaybackClock): Boolean =
        inEpisode(item) && positionMs >= first.positionMs - SAME_CLOCK_MS

    fun expire(at: Long) {
        if (end?.let { at - it.at >= AD_END_MS } == true) end = null
    }

    private fun beginEnd(previous: Report, item: Item, clock: PlaybackClock, first: Reset?, at: Long, elapsed: Long): End? {
        val old = previous.item
        if (first?.kind == Kind.MIDROLL && !first.clock.inEpisode(item)) return null
        val delta = if (first == null || first.kind == Kind.START) abs(item.length - old.length) else item.length - old.length
        if (old.length <= 0 || item.length <= 0 || delta <= SteadyLengths.SAME_MS) return null
        val time = maxOf(elapsed, clock.atMs)
        val deadline = time + AD_END_MS
        if (first != null) return End(at, old, item, first.clock, first.kind, deadline)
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
