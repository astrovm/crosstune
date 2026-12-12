package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.abs

/** A line put in time by hand: the words had it at [lineMs], and the user heard it at [songMs]. */
internal data class SyncPoint(val lineMs: Long, val songMs: Long)

/** A far hearing that still needs a separate hearing before it can change saved timing. */
internal data class PendingShift(val offsetMs: Long, val fromMs: Long, val toMs: Long) {
    fun separateFrom(other: PendingShift) = toMs <= other.fromMs || other.toMs <= fromMs
}

/**
 * Timed words put right by hand. Words timed for another take of the song, or timed badly, drift
 * from it; a line tapped as it's heard sets where it really is. Between two such lines the others
 * stretch to fit, and past the last one they move along with it.
 */
internal object LyricsSync {
    /**
     * [lines] where the user says they are, by [points]. Past the first or last of them, they go on at
     * [pace]: how much of the song plays per ms of the words, when the recording is known to play faster
     * or slower than the one they're timed for, unless the points themselves tell how fast.
     * With the recording's length, [durationMs], and that of the take the words are timed for, [takeMs]:
     * when the correction still leaves that take's end past the recording's, the take has a stretch this
     * recording doesn't, and lines timed past the end may be in it. Unheard, they stay past the end,
     * where [pace] alone puts them, rather than be brought into the recording. Points can still place them
     * directly, or between lines heard either side. A take longer only by where its words start, as a
     * longer intro, ends where the recording does once corrected, so its last lines follow the correction.
     * A correction by hand has no such limit.
     */
    fun adjust(lines: List<LyricLine>, points: List<SyncPoint>, pace: Double = 1.0, durationMs: Long? = null, takeMs: Long? = null): List<LyricLine> {
        if (points.isEmpty()) return lines
        val end = durationMs?.takeIf { takeMs != null && timeOf(takeMs, points, pace) > it + LyricsFinder.SAME_LENGTH_MS }
        return lines.map { line ->
            if (!line.heard) return@map line
            val moved = line.timed { timeOf(it, points, pace) }
            val paced = line.timed { (it * pace).toLong() }
            val outside = end != null && paced.timeMs >= end && line.timeMs > points.last().lineMs
            if (outside && moved.timeMs < paced.timeMs) paced else moved
        }
    }

    private fun LyricLine.timed(at: (Long) -> Long) = copy(timeMs = at(timeMs), words = words.map { it.copy(timeMs = at(it.timeMs)) }, endMs = endMs?.let(at))

    /** Where in the song [lineMs] of the words is, by [points] in order, going on at [pace] past them. */
    fun timeOf(lineMs: Long, points: List<SyncPoint>, pace: Double = 1.0): Long {
        val after = points.indexOfFirst { it.lineMs > lineMs }
        val before = (if (after < 0) points.lastIndex else after - 1).takeIf { it >= 0 }?.let(points::get)
        val next = points.getOrNull(after)
        return when {
            before?.lineMs == lineMs -> before.songMs
            before != null && next != null -> before.songMs + (lineMs - before.lineMs) * (next.songMs - before.songMs) / (next.lineMs - before.lineMs)
            // Past either end, along the nearest; with no points at all, where the words say.
            else -> along(lineMs, points, before ?: next ?: return lineMs, pace, pastLast = before != null)
        }
    }

    /**
     * Where [lineMs], past the first or last of [points], is: on from the [nearest] one at [pace], or
     * on the line all of them lie along when they drift far enough from it to tell. Words timed for
     * another take may be sung a little faster or slower all through, so they drift on as much,
     * and one line heard or tapped a little off shouldn't move all those past it.
     */
    private fun along(lineMs: Long, points: List<SyncPoint>, nearest: SyncPoint, pace: Double, pastLast: Boolean): Long {
        val offset = nearest.songMs + ((lineMs - nearest.lineMs) * pace).toLong()
        // One line alone sets no pace.
        if (points.size < 2) return offset
        val lineAt = points.map { it.lineMs.toDouble() }.average()
        val songAt = points.map { it.songMs.toDouble() }.average()
        val fitted = points.sumOf { (it.lineMs - lineAt) * it.songMs } / points.sumOf { (it.lineMs - lineAt) * it.lineMs }
        // Further off than a take is sung, it's lines timed out of place, not a pace to go on at; drifting
        // less across them than two lines heard or tapped can be off from each other, it's no other pace.
        if (abs(fitted - pace) > MAX_PACE || abs(fitted - pace) * (points.last().lineMs - points.first().lineMs) < PACE_DRIFT_MS) return offset
        val fit = (songAt + (lineMs - lineAt) * fitted).toLong()
        // Still after the last line put in time, or before the first, so the lines keep their order.
        return if (pastLast) maxOf(fit, nearest.songMs) else minOf(fit, nearest.songMs)
    }

    /**
     * [points] with [point] added. One for the same line goes, and so do those it contradicts, i.e. a
     * line before it heard later or one after it heard sooner, or either line heard at the same time.
     * This keeps time moving forward. A slip
     * of the finger changes nothing, rather than taking the lines it contradicts with it.
     */
    fun with(points: List<SyncPoint>, point: SyncPoint): List<SyncPoint> {
        val compatible = points.filter {
            when (it.lineMs.compareTo(point.lineMs)) {
                -1 -> it.songMs < point.songMs
                1 -> it.songMs > point.songMs
                else -> false
            }
        }
        val kept = withoutSlips((compatible + point).sortedBy { it.lineMs })
        return if (point in kept) kept else points
    }

    /**
     * [points] less those that are off alone: a line heard far from where the lines either side of
     * it agree it should be is a slip of the finger, and would bend every line between them. The ends
     * need the next two to agree.
     */
    fun withoutSlips(points: List<SyncPoint>): List<SyncPoint> {
        if (points.size < 3) return points
        val shifts = points.map { it.songMs - it.lineMs }
        return points.filterIndexed { index, _ ->
            val around = if (index == 0) shifts.slice(1..2) else if (index == points.lastIndex) shifts.slice(index - 2 until index) else listOf(shifts[index - 1], shifts[index + 1])
            abs(around[0] - around[1]) > AGREE_MS || abs(shifts[index] - around.average()) <= SLIP_MS
        }
    }

    /** How far apart the lines around one may be heard, and still agree. */
    private const val AGREE_MS = 1_500L

    /** How far from where they agree a line may be heard before it's a slip. */
    private const val SLIP_MS = 2_500L

    /** How far the lines put in time must drift apart to tell the song's pace, and how far off the words' it can be. */
    private const val PACE_DRIFT_MS = 1_000L
    private const val MAX_PACE = 0.05
}

/** Which words these are, timings and all, in a few characters: how the stores of [LyricsSyncStore] and [SungStore] tell them. */
internal fun wordsFingerprint(lines: List<LyricLine>) = lines.joinToString("\n") { "${it.timeMs} ${it.text}" }.hashCode().toString(16)

/**
 * The lines put in time by hand, per song, on the phone only, and the pace the words go on at past
 * them, and whether a person put them in time. They hold for the words they were set on: other words
 * for the song, e.g. from another place, are timed their own way, so they start over. Lines put in time
 * by hand also hold for other words at the very same times, as when a fix gives back the accents a place
 * lost: the points tie a line's time to the song's, so they still fit, and a person shouldn't set them
 * twice. Only for times the words' place has itself, though: times borrowed for words from
 * elsewhere can be the same for words that aren't, so those hold for their own words only.
 */
internal class LyricsSyncStore(private val preferences: SharedPreferences) {

    fun pending(song: MusicMetadata, lines: List<LyricLine>): PendingShift? {
        if (!RecordingKey.identifiesRecording(song)) return null
        val saved = pendingAll().optJSONObject(pendingKey(song)) ?: return null
        if (saved.optString("words") != fingerprint(lines)) {
            clearPending(song)
            return null
        }
        val offset = saved.opt("offset") as? Number ?: return null
        val from = saved.opt("from") as? Number ?: return null
        val to = saved.opt("to") as? Number ?: return null
        if (to.toLong() <= from.toLong()) return null
        return PendingShift(offset.toLong(), from.toLong(), to.toLong())
    }

    fun rememberPending(song: MusicMetadata, lines: List<LyricLine>, pending: PendingShift) {
        if (!RecordingKey.identifiesRecording(song)) return
        val all = pendingAll()
        val key = pendingKey(song)
        all.remove(key)
        all.put(key, JSONObject().put("words", fingerprint(lines)).put("offset", pending.offsetMs).put("from", pending.fromMs).put("to", pending.toMs))
        while (all.length() > MAX_SONGS) all.remove(all.keys().next())
        preferences.edit { putString(KEY_PENDING, all.toString()) }
    }

    fun clearPending(song: MusicMetadata) {
        val all = pendingAll()
        if (all.remove(pendingKey(song)) != null) preferences.edit { putString(KEY_PENDING, all.toString()) }
    }

    private fun pendingAll(): JSONObject = preferences.getString(KEY_PENDING, null)?.let {
        try { JSONObject(it) } catch (_: JSONException) { null }
    } ?: JSONObject()

    /** A hand correction from before line times were kept separately, checked before new timing can replace it. */
    suspend fun recoverHandTiming(song: MusicMetadata, found: LyricsFinder.Lyrics.Found, finder: LyricsFinder) {
        if (found.source != LyricsFinder.NETEASE || !found.timesItsOwn) return
        val entry = all()?.optJSONObject(keyOf(song)) ?: return
        if (!entry.optBoolean("hand") || entry.has("times")) return
        val before = finder.beforeAccents(song, found.lines) ?: return
        // Read the entry again after checking the cache, in case it changed in the meantime.
        saved(song, found.lines, ownTimes = true, beforeAccents = before)
    }

    fun load(song: MusicMetadata, lines: List<LyricLine>, ownTimes: Boolean = false): List<SyncPoint> {
        val array = saved(song, lines, ownTimes)?.optJSONArray("points") ?: JSONArray()
        return LyricsSync.withoutSlips((0 until array.length()).mapNotNull { index ->
            array.optJSONArray(index)?.let { SyncPoint(it.optLong(0), it.optLong(1)) }
        }.sortedBy { it.lineMs })
    }

    /** How much of [song] plays per ms of its [lines], as learnt: the same unless it's sped up or slowed. */
    fun pace(song: MusicMetadata, lines: List<LyricLine>, ownTimes: Boolean = false): Double = saved(song, lines, ownTimes)?.optDouble("pace", 1.0) ?: 1.0

    /** Whether [song]'s [lines] were put in time by hand, the points or Shazam's gap for them; kept from before this was, they weren't. */
    fun byHand(song: MusicMetadata, lines: List<LyricLine>, ownTimes: Boolean = false): Boolean = saved(song, lines, ownTimes)?.optBoolean("hand") == true

    /** Keeps [points] for [song]'s [lines]; [ownTimes] when those lines are timed as their place has them, see [LyricsSyncStore]. */
    fun save(song: MusicMetadata, lines: List<LyricLine>, points: List<SyncPoint>, pace: Double = 1.0, byHand: Boolean = false, ownTimes: Boolean = false) {
        val all = all() ?: JSONObject()
        val key = keyOf(song)
        all.remove(key)
        if (points.isNotEmpty() || pace != 1.0 || byHand) all.put(key, entry(lines, points, pace, byHand, ownTimes))
        // The oldest go first once there are many; JSONObject keeps the order they were put in.
        while (all.length() > MAX_SONGS) all.remove(all.keys().next())
        preferences.edit { putString(KEY, all.toString()) }
    }

    /** What's kept of [points] for [lines]; the line times on their own only when set by hand on their place's own times. */
    private fun entry(lines: List<LyricLine>, points: List<SyncPoint>, pace: Double, byHand: Boolean, ownTimes: Boolean): JSONObject {
        val array = JSONArray().apply { points.forEach { put(JSONArray().put(it.lineMs).put(it.songMs)) } }
        return JSONObject().put("words", fingerprint(lines)).put("points", array).apply { if (pace != 1.0) put("pace", pace) }
            // An empty fingerprint marks borrowed times. Only older entries leave it out altogether.
            .apply { if (byHand) put("hand", true).put("times", if (ownTimes) timesFingerprint(lines) else "") }
    }

    private fun saved(song: MusicMetadata, lines: List<LyricLine>, ownTimes: Boolean, beforeAccents: String? = null): JSONObject? {
        val all = all() ?: return null
        val key = keyOf(song)
        val saved = all.optJSONObject(key) ?: return null
        val words = fingerprint(lines)
        val was = saved.optString("words")
        if (was == words) return saved
        // Set by hand on other words at these same times, e.g. spelled another way: it moves to these words, so the next look finds it at once.
        if (!ownTimes || !saved.optBoolean("hand")) return null
        val times = timesFingerprint(lines)
        // v2.29.2 kept only the hash of the words with their times. Require its exact sheet, checked by LyricsFinder.
        if (!saved.has("times") && was == beforeAccents) saved.put("times", times)
        if (saved.optString("times") != times) return null
        // Heard sung as they were, they're heard as they are now: the singing is the same.
        SungStore(preferences).carry(song, was, lines)
        all.put(key, saved.put("words", words))
        preferences.edit { putString(KEY, all.toString()) }
        return saved
    }

    private fun all(): JSONObject? = preferences.getString(KEY, null)?.let {
        try {
            JSONObject(it)
        } catch (_: JSONException) {
            null
        }
    }

    private fun keyOf(song: MusicMetadata) = RecordingKey.of(song)

    /** Pending evidence can use a link when a player supplies only a blank ID. */
    private fun pendingKey(song: MusicMetadata) = RecordingKey.withLinkWhenIdBlank(song)

    private fun fingerprint(lines: List<LyricLine>) = wordsFingerprint(lines)

    /**
     * When each line is sung: what a fix to the words' spelling leaves alone, however it spells them ("aqu" or
     * "aqui" for "aquí", "ß" for "ss"), and all the points depend on. A SHA-256, as two lists of times can
     * share a 32-bit hash, and a sheet at other times mustn't take what was set by hand.
     */
    private fun timesFingerprint(lines: List<LyricLine>) = MessageDigest.getInstance("SHA-256")
        .digest(lines.joinToString("\n") { "${it.timeMs}" }.toByteArray()).joinToString("") { it.toUByte().toString(16).padStart(2, '0') }

    private companion object {
        const val KEY = "lyrics_sync"
        const val KEY_PENDING = "lyrics_sync_pending"
        const val MAX_SONGS = 200
    }
}
