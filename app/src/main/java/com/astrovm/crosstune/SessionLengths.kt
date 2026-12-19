package com.astrovm.crosstune

import android.media.MediaMetadata
import android.media.session.MediaSession

/**
 * The recording length of each session without a media ID. A radio can say how long its stream has
 * played instead. The player, queue and sleep timer must all recognize the same recording, including
 * when one starts listening after the others have already heard the stream grow.
 */
internal class SessionLengths {
    private data class Item(private val title: String?, private val artist: String?, private val uri: String?, private val queueId: Long?)

    /** Each watch starts with a distinct marker until Android sends a real callback, even one with no clock. */
    private class Report(val clock: PlaybackClock?, val initial: Boolean = false)
    private class Watch {
        var readers = 0
        var report = Report(null, initial = true)
    }

    /** [advanced] also covers a clock callback that arrived before the longer duration. */
    private data class Length(
        val item: Item,
        val said: Long,
        val kept: Long?,
        val at: PlaybackClock?,
        val report: Report?,
        val advanced: Boolean = false
    ) {
        fun fresh(next: Report?, clock: PlaybackClock?): Boolean =
            if (next == null) report != null || clock != at else !next.initial && next !== report

        fun longer(continued: Boolean): Long? = if (continued) kept ?: said else null
    }

    private val lengths = mutableMapOf<MediaSession.Token, Length>()
    private val watching = mutableMapOf<MediaSession.Token, Watch>()

    @Synchronized
    fun retain(active: Set<MediaSession.Token>) {
        lengths.keys.retainAll(active)
    }

    @Synchronized
    fun watch(token: MediaSession.Token) {
        watching.getOrPut(token, ::Watch).readers++
    }

    @Synchronized
    fun leave(token: MediaSession.Token) {
        val watch = watching.getValue(token)
        if (--watch.readers == 0) watching.remove(token)
    }

    @Synchronized
    fun heard(token: MediaSession.Token, clock: PlaybackClock?) {
        val watch = watching.getValue(token)
        val previous = watch.report
        if (previous.initial || previous.clock != clock) watch.report = Report(clock)
    }

    @Synchronized
    fun of(token: MediaSession.Token, metadata: MediaMetadata, queueId: Long?, clock: PlaybackClock?, said: Long, now: Long): Long {
        val item = Item(metadata.getString(MediaMetadata.METADATA_KEY_TITLE), metadata.getString(MediaMetadata.METADATA_KEY_ARTIST),
            metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_URI), queueId)
        val before = lengths[token]?.takeIf { it.item == item }
        val report = watching[token]?.report
        val at = if (report == null || report.initial) clock else report.clock
        if (before == null || before.said - said > ExactMatcher.SAME_LENGTH_MS) {
            lengths[token] = Length(item, said, null, at, report)
            return said
        }
        // On a new watch the getter gives a starting point, never evidence of progress across a gap.
        val fresh = before.fresh(report, at)
        if (said - before.said > ExactMatcher.SAME_LENGTH_MS) {
            val continued = if (fresh) playsOn(before.at, at, now) else report === before.report && before.advanced
            val kept = before.longer(continued)
            lengths[token] = Length(item, said, kept, at, report)
            return kept ?: said
        }
        val updated = before.updated(fresh, at, report, now)
        lengths[token] = updated
        return updated.kept ?: said
    }

    /** Pauses, resumes and restarts can all change the clock without changing the duration. */
    private fun Length.updated(fresh: Boolean, clock: PlaybackClock?, next: Report?, now: Long): Length {
        if (next?.initial == true && next !== report) return copy(at = clock, report = next, advanced = false)
        if (!fresh) return this
        return copy(kept = if (clock?.positionMs == 0L) null else kept, at = clock, report = next, advanced = playsOn(at, clock, now))
    }

    /** Further on, and no further behind where it was going than an app may be late to say so. */
    private fun playsOn(was: PlaybackClock?, later: PlaybackClock?, now: Long): Boolean {
        if (was?.playing != true || later?.playing != true || later.positionMs <= was.positionMs) return false
        return later.positionAt(now) >= was.positionAt(now) - STALE_CLOCK_MS
    }
}
