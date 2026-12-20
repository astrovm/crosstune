package com.astrovm.crosstune

import kotlin.math.abs
import kotlin.math.ceil

/**
 * Free YouTube Music gives an ad the next item's name and queue ID. At the end it can give the
 * next length and two starts: one as the old playback ends, and another as the new playback starts.
 * A length change alone can be a correction. Check how playback moved across it, including
 * a skip during a pause or a seek across an ad in the middle of an episode.
 */
internal class YouTubeMusicAdEnd {
    data class Item(val title: String?, val artist: String?, val length: Long, val queueId: Long?) {
        // The next report can omit a known queue number. A newly supplied
        // number cannot claim a transition observed on an unidentified item.
        fun continuesWith(other: Item): Boolean =
            title == other.title && artist == other.artist &&
                (queueId == other.queueId || other.queueId == null)

        fun sameMetadata(other: Item): Boolean =
            title == other.title && artist == other.artist && abs(length - other.length) <= SteadyLengths.SAME_MS
    }

    // Keep the first duration for storage lookup. Eligibility and clock
    // comparisons use the current duration, including corrections across the ad limit.
    private data class Report(
        val item: Item,
        val saved: Item,
        val clock: PlaybackClock?,
        val inherited: Boolean,
        val metadataAt: Long?,
        val pauseClock: PlaybackClock?,
        val start: PlaybackClock?,
        val identified: Boolean,
        val stalledAt: Long? = null,
        val sample: PlaybackClock? = clock,
    )
    private data class Pause(val saved: Item, val length: Long, val clock: PlaybackClock, val bufferedPosition: Long = 0)
    private data class Unidentified(val origin: PlaybackClock, val latest: PlaybackClock = origin)

    private data class Reset(
        val at: Long,
        val clock: PlaybackClock,
        val skip: Boolean = false,
        val earliestTarget: Long? = null,
        val projection: PlaybackClock = clock,
        val restart: PlaybackClock? = null,
        val unidentified: Unidentified? = null,
        val bufferedPosition: Long? = null,
        val stall: PlaybackClock? = null,
    ) {
        // Only progress beyond the observed position can justify backdating a resume.
        val originPosition: Long get() = if (earliestTarget == null) 0 else clock.positionMs

        fun accepts(position: Long): Boolean = earliestTarget == null || position >= earliestTarget - SAME_CLOCK_MS

        // Repeated reports of the same position cannot move the start of a stall.
        fun buffering(now: PlaybackClock): Reset = copy(
            bufferedPosition = if (accepts(now.positionMs)) now.positionMs else bufferedPosition,
            unidentified = null,
            stall = if (stall?.positionMs == now.positionMs) stall else now,
        )
    }
    private data class End(
        val at: Long,
        val old: Item,
        val saved: Item,
        val next: Item,
        val ad: PlaybackClock,
        val first: Reset?,
        val deadlineElapsed: Long,
        private val bufferedPosition: Long? = first?.bufferedPosition,
        val stalledAtEnd: Boolean = false,
    ) {
        val resumePosition: Long get() = bufferedPosition ?: first?.originPosition ?: 0

        // A stale ad position must not erase the last valid episode stall.
        // Use the same rounding tolerance for a stall as for a playing restart.
        fun buffering(stall: PlaybackClock): End = copy(
            first = first?.buffering(stall),
            bufferedPosition = if (first == null || first.accepts(stall.positionMs)) stall.positionMs else resumePosition,
            // A completed ad stays complete even if the player buffers elsewhere.
            stalledAtEnd = stalledAtEnd || abs(stall.positionMs - old.length) <= SteadyLengths.SAME_MS,
        )

        // Android can omit an established queue ID during a stall. A missing
        // number on its own is not enough to associate another playing item.
        fun matches(item: Item): Boolean =
            (next.queueId == item.queueId || bufferedPosition != null && item.queueId == null) && next.sameMetadata(item)
    }

    private var last: Report? = null
    private var paused: Pause? = null
    private var reset: Reset? = null
    private var end: End? = null

    val waitingSince: Long? get() = end?.at

    val sawReset: Boolean get() = last?.let { end?.first?.fits(it.item) } == true

    fun waitsFor(item: Item): Boolean {
        val pending = end ?: return false
        return pending.matches(item) && (pending.first?.fits(item) ?: pending.stalledAtEnd)
    }

    /**
     * Records the current getter, including on a late callback. [reported] is null for a pause or
     * stop, and non-playing for buffering. A real pause always wins. Returns the old item only
     * when the new start is confirmed, so a tentative length change cannot erase a saved length.
     */
    fun heard(item: Item, reported: PlaybackClock?, at: Long, elapsed: Long, pause: PlaybackClock? = null): Item? {
        val same = last?.takeIf { it.item.continuesWith(item) }
        val current = record(item, reported, same, elapsed)
        val clock = current.sample
        val previous = same?.takeUnless { it.inherited }
        if (previous == null || clock == null) {
            paused = rememberPause(previous, current, pause)
            reset = null
            end = null
            return null
        }

        // A missing queue number can bridge callbacks, but it cannot prove that
        // a restart still belongs to the last numbered item. Wait for its ID.
        val identified = current.identified
        val skipped = paused?.onItem(current)
        // Check the duration transition on the first playing report. Only
        // the identity of an otherwise valid skip may be confirmed later.
        val confirmed = skipped?.takeIf { it.confirmed(previous, current) }
        paused = when {
            !clock.playing -> skipped?.buffering(clock)
            identified -> null
            else -> confirmed
        }
        if (identified && confirmed != null) return confirmed.saved

        val prior = previous.sample ?: clock
        val pending = reset
        val candidate = if (pending != null && at - pending.at < AD_END_MS) {
            pending.withEpisodeTarget(previous.item, clock, prior.atMs)
        } else nearReset(previous, clock, at, elapsed)
        if (previous.saved.length != current.saved.length) {
            reset = null
            end = beginEnd(previous, current.item, clock, candidate, at, elapsed)
        } else {
            // A continuous rate change can precede the duration report. Keep a
            // genuine second start distinguishable even if its speed also changes.
            reset = candidate?.observe(clock, identified, prior)
        }
        return advanceEnd(current.item, clock, elapsed, identified, prior)
    }

    // A faster restart can catch up with the provisional clock before metadata
    // arrives. Retain the observation that separated the two playback origins.
    private fun Reset.observe(now: PlaybackClock, identified: Boolean, prior: PlaybackClock): Reset? = when {
        // Before the episode duration arrives, retain its last valid stall
        // just as we do when the duration arrives first.
        !now.playing -> buffering(now)
        restart != null -> this
        // Until a playing episode target arrives, a provisional zero
        // cannot provide the origin for a restart.
        earliestTarget != null && !clock.playing -> this
        // A faster restart can catch up while its queue number is missing.
        // Only a continuation of that clock can supply the missing number.
        // Check continuity at the latest speed, but judge the rewind at its
        // original position even if several reads precede the queue number.
        unidentified != null && unidentified.latest.continuesTo(now) ->
            if (identified) copy(restart = unidentified.origin) else copy(unidentified = unidentified.copy(latest = now))
        else -> playing(now, identified, prior)
    }

    private fun Reset.playing(now: PlaybackClock, identified: Boolean, prior: PlaybackClock): Reset? {
        val stopped = stall ?: prior
        val before = if (prior.playing) projection else projection.beforeStall(stopped, now.speed)
        // Two reports of a reachable, stationary position measure the stop
        // directly. A speed change after resuming cannot shorten that stop.
        if (prior.atMs - stopped.atMs > SAME_CLOCK_MS && before.positionAt(stopped.atMs) == stopped.positionMs) {
            // A seek ends this check. Later reads following that seek cannot
            // confirm a restart on the previous clock.
            if (now.positionMs !in stopped.positionMs..before.latestPosition(now, prior, stopped)) return null
        } else {
            if (before.playsThrough(now, prior, stopped)) return copy(projection = now, unidentified = null, stall = null)
            if (!now.startsAfter(before)) return copy(unidentified = null, stall = null)
        }
        return if (identified) copy(restart = now) else copy(unidentified = Unidentified(now), stall = null)
    }

    // If the old speed cannot explain the position at the first stall, the
    // change may have happened before buffering. Use that position as the
    // origin only if the two rates can actually account for it.
    private fun PlaybackClock.beforeStall(stopped: PlaybackClock, rate: Float): PlaybackClock {
        if (!playing) return this
        // A fractional position can be truncated at an intermediate getter.
        // Use the measured position but retain the old rate if it still fits.
        if (abs(positionAt(stopped.atMs) - stopped.positionMs) <= 1) return PlaybackClock(stopped.positionMs, stopped.atMs, speed)
        val changed = PlaybackClock(stopped.positionMs, stopped.atMs, rate)
        return if (continuesTo(changed)) changed else this
    }

    private fun PlaybackClock.latestPosition(now: PlaybackClock, prior: PlaybackClock, stopped: PlaybackClock): Long {
        val fastest = PlaybackClock(positionAt(stopped.atMs), prior.atMs, maxOf(speed, now.speed))
        return fastest.positionAt(now.atMs) + 1
    }

    // Only the first playing sample after buffering has to account for the
    // stall. Keep the buffered position separately for the restart deadline.
    private fun PlaybackClock.playsThrough(now: PlaybackClock, prior: PlaybackClock, stopped: PlaybackClock): Boolean {
        if (!playing) return false
        if (prior.playing) return continuesTo(now)
        // The first stall starts the tolerance window. Playback could only
        // have advanced since the last report of that same stopped position.
        val earliest = now.atMs - SAME_CLOCK_MS
        val from = minOf(earliest, stopped.atMs)
        val slowest = PlaybackClock(positionAt(from), from, minOf(speed, now.speed))
        // If both rates are fractional, the player can truncate twice,
        // once when changing speed and once when projecting the new clock.
        val fractionalChange = speed != now.speed && speed % 1f != 0f && now.speed % 1f != 0f
        val rounding = if (fractionalChange && now.positionMs > prior.positionMs) 1 else 0
        return now.positionMs in (slowest.positionAt(earliest) - rounding)..latestPosition(now, prior, stopped)
    }

    // Fresh metadata can accompany a stale playback state. Its queue
    // number belongs to that state and cannot identify a newer restart.
    private fun Report?.latest(reported: PlaybackClock?, identified: Boolean): Pair<PlaybackClock?, Boolean> =
        if (this?.sample != null && reported != null && sample.atMs > reported.atMs) sample to this.identified
        else reported to identified

    // A queue change can precede both the new metadata and its start, come
    // between them, or follow both. A pause alone cannot establish a new origin.
    private fun record(item: Item, reported: PlaybackClock?, same: Report?, elapsed: Long): Report {
        val prior = last
        val known = item.copy(queueId = item.queueId ?: same?.let { it.item.queueId })
        val (clock, identified) = same.latest(reported, item.queueId == known.queueId)
        // SteadyLengths keys the recording by its credits and duration, independently of the queue.
        val matching = prior?.takeIf { it.saved.sameMetadata(known) }
        val saved = if (matching == null) known else known.copy(length = matching.saved.length)
        val playing = clock?.takeIf { it.playing }
        val start = playing?.let { matching.startOf(it) }
        // Early metadata can prove one new queue item's start. Once claimed,
        // another queue needs a distinct clock or new metadata of its own.
        val (inherited, metadataAt) = when {
            matching == null -> false to prior.firstSeen(known.queueId, clock, elapsed)
            same != null && !same.inherited -> false to matching.metadataAt
            matching.freshStart(playing, elapsed) -> false to null
            else -> true to matching.metadataAt
        }
        // Buffering can interrupt playback just before a pause. A stall alone
        // is no evidence that this recording or queue item has played.
        val current = Report(known, saved, clock, inherited, metadataAt, playing, start, identified)
        val report = if (clock != null && !clock.playing && matching != null) {
            current.buffering(matching, clock, same?.pauseClock)
        } else current
        last = report
        return report
    }

    private fun Report.buffering(previous: Report, stall: PlaybackClock, played: PlaybackClock?): Report {
        // Earlier stalls can still prove a rewind. Only the latest one
        // can corroborate a pause read together with a new duration.
        val latest = if (played == null) null else stall
        val before = previous.beforeStall(stall)
        // Only a verified end retains a playing clock through a stall.
        val through = if (before.playing) stall.atMs else null
        return copy(clock = before, pauseClock = latest, stalledAt = through)
    }

    // A playback rate applies only from the point where it changes. Preserve
    // the observed start through continuous reads, allowing integer rounding.
    private fun PlaybackClock.continuesTo(now: PlaybackClock): Boolean {
        // A speed change can happen anywhere between the two observations.
        // The slowest and fastest possible positions bound continuous play.
        val before = positionAt(now.atMs)
        val after = copy(speed = now.speed).positionAt(now.atMs)
        return now.positionMs in (minOf(before, after) - 1)..(maxOf(before, after) + 1)
    }

    private fun Report?.startOf(now: PlaybackClock): PlaybackClock {
        val before = this?.pauseClock ?: return now
        return start?.takeIf { before.continuesTo(now) } ?: now
    }

    // A stall is still passed to the transition detector. Keep the evidence
    // needed for the next comparison without treating the stall as playback.
    private fun Report.beforeStall(stall: PlaybackClock): PlaybackClock {
        val before = clock ?: return stall
        // Several stalls can describe the same rewind before a new queue item plays.
        // The queue ID can arrive at any of those stalls or at the start itself.
        if (!before.playing) return maxOf(before, stall, compareBy { it.positionMs })
        // A completed ad must have reached its end on the playing clock as well.
        if (stalledAt != null || abs(stall.positionMs - item.length) <= SteadyLengths.SAME_MS && before.reachesEnd(item, stall.atMs)) return before
        return stall
    }

    // The first read of new metadata can already include playback projected
    // from a distinct start. A continuing old clock cannot date the new item.
    private fun Report?.firstSeen(queueId: Long?, now: PlaybackClock?, elapsed: Long): Long? {
        // At session start, only unclaimed metadata without a clock can
        // date a future queue item. An existing clock may belong to another.
        if (this == null) return if (queueId == null && now == null) elapsed else null
        // A new queue number arriving with metadata has already claimed it.
        if (queueId != null && queueId != item.queueId) return null
        if (now?.playing != true || !rewoundTo(now)) return elapsed
        return minOf(elapsed, now.atMs - now.longestPlay(now.positionMs))
    }

    // Projected positions drop the fraction of a millisecond. Use the
    // longest elapsed time that could have yielded this integer progress.
    private fun PlaybackClock.longestPlay(progressMs: Long): Long =
        ceil((progressMs + 1.0) / speed).toLong() - 1

    private fun Report.rewoundTo(now: PlaybackClock): Boolean {
        val before = clock ?: return false
        if (!before.playing) return before.positionMs - now.positionMs >= AD_END_MS
        // A delayed slowdown can look like a rewind at the old rate. A new
        // queue must fall behind even the slowest continuous projection.
        return now.startsAfter(before.copy(speed = minOf(before.speed, now.speed)))
    }

    private fun Report.freshStart(now: PlaybackClock?, elapsed: Long): Boolean {
        if (now == null || !now.nearStart(elapsed)) return false
        if (rewoundTo(now)) return true
        // A newly named item may already have started on the preceding queue ID.
        val origin = startOf(now)
        return metadataAt != null && elapsed - metadataAt in 0 until AD_END_MS && origin.start() >= metadataAt
    }

    // A new queue item can arrive paused with the previous recording's duration.
    // Require playback of this item before remembering its first pause.
    private fun rememberPause(previous: Report?, current: Report, pause: PlaybackClock?): Pause? = when {
        previous == null || pause == null -> null
        previous.pauseClock != null -> {
            // Both callbacks can read one snapshot with the new duration.
            // Only attribute that pause to the old item if its clock agrees.
            when {
                previous.saved == current.saved -> Pause(previous.saved, current.item.length, pause)
                abs(previous.pauseClock.positionAt(pause.atMs) - pause.positionMs) <= SteadyLengths.SAME_MS ->
                    Pause(previous.saved, previous.item.length, pause)
                else -> null
            }
        }
        // A repeated pause can have a new timestamp. Keep the original deadline.
        else -> paused?.takeIf { it.clock.positionMs == pause.positionMs }?.onItem(current)
    }

    private fun Pause.onItem(current: Report): Pause =
        if (saved == current.saved) copy(length = current.item.length) else this

    // The old ad may buffer in place through the duration change. Only a
    // rewind can establish a buffering position belonging to the next song.
    private fun Pause.buffering(stall: PlaybackClock): Pause =
        if (clock.positionMs - stall.positionMs >= AD_END_MS) copy(bufferedPosition = stall.positionMs) else this

    // Skip ad can pause a short item, replace its duration while still paused, then start
    // the song only once. A pause or a length correction on its own never removes a length.
    private fun Pause.confirmed(previous: Report, next: Report): Boolean {
        // A missing queue number can return after playback has accelerated.
        // Check the first position on this continuous clock, not the last.
        val start = next.start ?: return false
        return previous.saved == next.saved && saved.length != next.saved.length &&
            length < LONGEST_AD_MS && clock.positionMs <= length &&
            next.item.length >= LONGEST_AD_MS && next.item.length - length > SteadyLengths.SAME_MS &&
            start.start(bufferedPosition) - clock.atMs in 0 until AD_END_MS && start.positionMs in 0 until AD_END_MS &&
            clock.positionMs - start.positionMs >= AD_END_MS
    }

    private fun nearReset(previous: Report, clock: PlaybackClock, at: Long, elapsed: Long): Reset? {
        val oldClock = previous.clock ?: return null
        // After a seek across a mid-roll, the episode position arrives while the session
        // still carries the ad's duration. The first position can be minutes past that end.
        clock.midrollTarget(previous.item, oldClock, previous.stalledAt ?: oldClock.atMs, previous.stalledAt != null)
            ?.let { return Reset(at, clock, earliestTarget = it) }
        if (!clock.nearStart(elapsed)) return null
        return when {
            previous.stalledAt != null || oldClock.reachesEnd(item = previous.item, at = clock.start()) -> Reset(at, clock)
            oldClock.skippedAd(item = previous.item, reset = clock) -> Reset(at, clock, skip = true)
            else -> null
        }
    }

    // An ad can finish on either side of its reported end. Allow that discrepancy
    // when comparing a projected target with a possible rewind. It is not playback
    // time and must never extend the deadline or change the reported position.
    private fun PlaybackClock.midrollTarget(
        old: Item,
        before: PlaybackClock,
        projectFrom: Long,
        stalled: Boolean,
        metadataAt: Long = atMs,
    ): Long? {
        if (old.length >= LONGEST_AD_MS || positionMs - old.length <= SteadyLengths.SAME_MS) return null
        // An end confirmed by both the playing clock and a stall remains
        // complete while the episode loads. Do not project the ad through it.
        // A later playing sample limits projection just as a later stall does.
        // Limit the uncertainty to one transition, even after a long wait.
        if (stalled) return positionAt(maxOf(projectFrom, atMs - AD_END_MS))
        if (!before.reachesEnd(old, atMs)) return null
        val adEnd = before.atMs + ((old.length - before.positionMs) / before.speed.toDouble()).toLong()
        // Even early metadata cannot put the episode before the last
        // observation of the ad still playing.
        val earliest = minOf(metadataAt, atMs - abs(atMs - adEnd))
        return positionAt(maxOf(projectFrom, earliest))
    }

    private fun PlaybackClock.inEpisode(item: Item): Boolean = item.length >= LONGEST_AD_MS && positionMs < item.length

    // A provisional zero can precede the seek even when marked playing.
    // The seek alone cannot confirm a restart or replace one already seen.
    private fun Reset.withEpisodeTarget(old: Item, now: PlaybackClock, projectFrom: Long): Reset {
        if (skip || restart != null) return this
        if (earliestTarget != null && clock.playing) return this
        // The target can only have played since the latest observation,
        // even if the player was still playing from a provisional zero.
        val target = now.midrollTarget(old, clock, projectFrom, stalled = true) ?: return this
        return Reset(at, now, earliestTarget = target)
    }

    // An initially rounded episode length may be corrected while buffering. Keep
    // the provisional target, but never expose or confirm it outside the episode.
    private fun Reset.fits(item: Item): Boolean = earliestTarget == null || clock.inEpisode(item)

    // Both reported positions must fit the episode, and the second must
    // still be consistent with the original seek target.
    private fun Reset.acceptsRestart(item: Item, restart: PlaybackClock): Boolean {
        if (!fits(item)) return false
        if (earliestTarget != null && !restart.inEpisode(item)) return false
        return accepts(restart.positionMs)
    }

    // Metadata can arrive first, while the old clock still plays.
    private fun End.withFirst(clock: PlaybackClock, elapsed: Long, projectFrom: Long): End {
        // A delayed read dates the metadata, not the end of buffering.
        val target = clock.midrollTarget(old, ad, projectFrom, stalledAtEnd, deadlineElapsed - AD_END_MS)
        val reset = when {
            target != null -> Reset(at, clock, earliestTarget = target)
            (stalledAtEnd || ad.reachesEnd(old, clock.start())) && clock.nearStart(elapsed) -> Reset(at, clock)
            else -> return this
        }
        return copy(first = reset, bufferedPosition = null)
    }

    // A queue ID at the deadline can identify a restart that was already
    // observed. Its clock must have continued from that same start.
    private fun End.restartTime(clock: PlaybackClock): Long {
        val gap = first?.unidentified
        val start = if (gap != null && clock.playing && gap.latest.continuesTo(clock)) gap.origin else clock
        return start.start(resumePosition)
    }

    private fun advanceEnd(item: Item, clock: PlaybackClock, elapsed: Long, identified: Boolean, prior: PlaybackClock): Item? {
        val pending = end ?: return null
        val projectFrom = prior.atMs
        val first = pending.first
        val current = if (first == null) pending.withFirst(clock, elapsed, projectFrom) else {
            val target = first.withEpisodeTarget(pending.old, clock, projectFrom)
            if (target === first) pending else pending.copy(first = target, bufferedPosition = null)
        }
        // A refresh can read the clock after the deadline. Count only playback since
        // the target when reconstructing the restart time.
        val origin = current.restartTime(clock)
        // heard already discarded the wait on a queue change, and replaced
        // it on a change of recording. Only the time limit remains here.
        if (origin >= pending.deadlineElapsed) {
            end = null
            return null
        }
        if (!clock.playing) {
            // A resume can project only the progress made since the last stall.
            end = current.buffering(clock)
            return null
        }
        if (first == null || current.first !== first) {
            end = current
            return null
        }
        val observed = first.observe(clock, identified, prior)
        val restart = observed?.restart
        if (restart != null && identified) {
            end = null
            return if (first.acceptsRestart(item, restart)) pending.saved else null
        }
        // The target is fixed, but a continuous rate change sets the slope for later reads.
        end = observed?.let { pending.copy(first = it) }
        return null
    }

    fun expire(at: Long) {
        if (end?.let { at - it.at >= AD_END_MS } == true) end = null
    }

    private fun beginEnd(previous: Report, item: Item, clock: PlaybackClock, first: Reset?, at: Long, elapsed: Long): End? {
        val old = previous.item
        if (old.length <= 0 || item.length <= 0) return null
        // A correction can arrive after the reset but before the song's length.
        if (old.length >= LONGEST_AD_MS && (first?.skip == true || first?.earliestTarget != null)) return null
        if (first?.skip == true && item.length < old.length) return null
        val time = maxOf(elapsed, clock.atMs)
        val deadline = time + AD_END_MS
        val playing = previous.clock ?: return null
        if (first != null) return End(at, old, previous.saved, item, playing, first, deadline)
        return if (previous.atAdEnd(playing, clock, time)) {
            End(at, old, previous.saved, item, playing, null, deadline, stalledAtEnd = previous.stalledAt != null)
        } else null
    }

    // A batched getter can read the first stall much later than it happened.
    // Only a playing state can advance between its timestamp and the read.
    private fun Report.atAdEnd(playing: PlaybackClock, now: PlaybackClock, time: Long): Boolean {
        val continuing = if (now.playing) abs(now.positionAt(time) - playing.positionAt(time)) <= SAME_CLOCK_MS
        else stalledAt != null || abs(now.positionMs - item.length) <= SteadyLengths.SAME_MS
        return continuing && (stalledAt != null || playing.reachesEnd(item, if (now.playing) time else now.atMs))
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
