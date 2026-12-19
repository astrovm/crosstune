package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Audio fingerprints at separate places must agree before how far what an app plays is ahead of
 * the words, e.g. a video's intro, is remembered.
 */
internal class LeadTiming {
    private val points = mutableListOf<SyncPoint>()

    /**
     * [app] is where the app says it is, [song] where the song was heard. [extraMs] is how much longer
     * what the app plays is than what the words are timed for, when both are known: more before the
     * song, after it or some of each, so it's ahead by no more than that, or behind, when it's
     * shorter: a story told before the song may take minutes. Not known, only a video's intro of up
     * to a minute is believed, or one a hair behind, as hearings wobble and a video may cut the
     * song's first moment.
     */
    fun heard(app: PlaybackClock, song: PlaybackClock, extraMs: Long? = null): Long? =
        heard(app, song, possible(extraMs))

    /** The same, for a lead that can only be [possible]. */
    fun heard(app: PlaybackClock, song: PlaybackClock, possible: LongRange): Long? {
        if (!app.playing || !song.playing || points.any { abs(it.lineMs - song.positionMs) < 3_000 }) return null
        val lead = app.positionAt(song.atMs) - song.positionMs
        if (lead !in possible || abs(lead) > LONGEST_LEAD_MS) return null
        points += SyncPoint(song.positionMs, song.positionMs + lead)
        if (points.size > 7) points.removeAt(0)
        return AudioTiming.confirmedShift(points)
    }

    companion object {
        /** The leads a video [extraMs] longer than the words' take could have, as above. */
        fun possible(extraMs: Long?): LongRange = extraMs?.let { min(0L, it) - SLACK_MS..max(0L, it) + SLACK_MS } ?: -WOBBLE_MS..MAX_LEAD_MS

        /** How far off lengths, and hearings, may be. */
        private const val SLACK_MS = 8_000L
        private const val WOBBLE_MS = 2_000L
        private const val MAX_LEAD_MS = 60_000L
        const val LONGEST_LEAD_MS = 300_000L
    }
}

/** Result of telling a player clock lag apart from a Shazam release-intro gap. */
internal sealed interface GapArbitration {
    /** Confirmed Shazam release-intro gap to persist in [ShazamGapStore]. */
    data class Save(val gapMs: Long) : GapArbitration

    /** Ambiguous player-lag range with no singing alignment yet: hold instead of saving. */
    data object Hold : GapArbitration

    /** Singing alignment matches the Shazam offset: apply as transient player lag, do not save as Shazam gap. */
    data class PlayerLag(val lagMs: Long) : GapArbitration

    /** Singing shows the lyrics sheet itself is far off or the adjusted gap is out of bounds: discard. */
    data object Discard : GapArbitration
}

/**
 * Distinguishes a transient player-clock lag (e.g. ~0.8-1.1 s on warm/throttled YouTube Music)
 * from a genuine Shazam release-intro gap using singing alignment on the same raw player clock.
 */
internal object GapArbitrator {
    /** Smallest offset that can pull lines past the 0.5 s target and needs singing to tell apart from player lag. */
    const val PLAYER_LAG_MIN_MS = 500L

    /**
     * Arbitrates a Shazam-measured [gapMs] (`app.clock - shazam.clock`) using an optional
     * [singingShiftMs] (`app.clock(when sung) - timedLineMs`) measured against the same raw player clock.
     */
    fun decide(
        gapMs: Long,
        singingShiftMs: Long?,
        wordsOffMs: Long = MainViewModel.WORDS_OFF_MS,
        nudgeMs: Long = MainViewModel.SINGING_NUDGE_MS,
        maxGapMs: Long = MainViewModel.MAX_GAP_MS,
    ): GapArbitration {
        val inLagRange = abs(gapMs) in PLAYER_LAG_MIN_MS until wordsOffMs
        if (singingShiftMs == null) return if (inLagRange) GapArbitration.Hold else GapArbitration.Save(gapMs)
        if (abs(singingShiftMs) >= wordsOffMs) return GapArbitration.Discard
        val trueGap = if (abs(singingShiftMs) < nudgeMs) gapMs else gapMs - singingShiftMs
        if (inLagRange && abs(trueGap) < PLAYER_LAG_MIN_MS) return GapArbitration.PlayerLag(gapMs)
        return if (abs(trueGap) <= maxGapMs) GapArbitration.Save(trueGap) else GapArbitration.Discard
    }
}

/**
 * How far where the words are timed is from Shazam's place in the song, for each recording Shazam
 * matches it to: one may open with more than the release the words fit, and Shazam may match a
 * release that isn't playing to it. Learnt while what plays is timed by the words, it puts them
 * right on any other release Shazam matches the same way.
 */
internal class ShazamGapStore(private val preferences: SharedPreferences) {
    /** By whatever name the song was learnt, as releases name it in their own ways, while a recording Shazam matches is of one song. */
    fun load(wordsMs: Long, matchId: String): Long? {
        val all = all()
        return all.keys().asSequence().firstOrNull { it.endsWith(suffix(wordsMs, matchId)) }?.let { all.opt(it) as? Number }?.toLong()
    }

    /** Whether a gap was learnt for [song]'s words at all, by any recording. */
    fun knows(song: MusicMetadata, wordsMs: Long): Boolean = all().keys().asSequence().any { it.startsWith(key(song, wordsMs)) }

    fun save(song: MusicMetadata, wordsMs: Long, matchId: String, gapMs: Long) {
        // Learnt again by another name, it's the one gap, since it's found by any.
        val all = without(wordsMs, matchId)
        all.put(key(song, wordsMs) + matchId, gapMs)
        while (all.length() > 200) all.remove(all.keys().next())
        preferences.edit { putString("shazam_gaps", all.toString()) }
    }

    fun forget(wordsMs: Long, matchId: String) {
        preferences.edit { putString("shazam_gaps", without(wordsMs, matchId).toString()) }
    }

    private fun without(wordsMs: Long, matchId: String): JSONObject =
        all().also { all -> all.keys().asSequence().filter { it.endsWith(suffix(wordsMs, matchId)) }.toList().forEach(all::remove) }

    private fun suffix(wordsMs: Long, matchId: String) = "\u0000${wordsMs / 1000}\u0000$matchId"

    /** By the words' length too, as words for another release are timed another way. */
    private fun key(song: MusicMetadata, wordsMs: Long) =
        "${SongNames.normalize(song.title)}\u0000${SongNames.normalize(song.artist)}\u0000${wordsMs / 1000}\u0000"

    private fun all(): JSONObject = try {
        JSONObject(preferences.getString("shazam_gaps", null) ?: "{}")
    } catch (_: JSONException) {
        JSONObject()
    }
}

/**
 * How far ahead an app was heard and confirmed to be, kept for that recording only, with how long the recording Shazam
 * placed the song in to learn it was, when it said. Kept before that was, a lead is a number alone.
 */
internal class LeadStore(private val preferences: SharedPreferences) {
    fun load(song: MusicMetadata): Long? = lead(kept(song))

    /** The most recently kept valid lead among [songs], e.g. with or without the video's length. */
    fun loadMostRecent(vararg songs: MusicMetadata): Long? {
        val wanted = songs.mapTo(mutableSetOf(), RecordingKey::of)
        val all = all()
        return all.keys().asSequence().filter { it in wanted }.mapNotNull { lead(all.opt(it)) }.lastOrNull()
    }

    /** How long the recording Shazam placed [song] in was, as its lead was learnt; null when it didn't say, or it's not kept. */
    fun placedInMs(song: MusicMetadata): Long? = (kept(song) as? JSONObject)?.takeIf { lead(it) != null }?.positiveLong(LENGTH)

    private fun kept(song: MusicMetadata): Any? = all().opt(RecordingKey.of(song))

    private fun lead(kept: Any?): Long? =
        ((kept as? JSONObject)?.opt(LEAD) ?: kept)?.let { it as? Number }?.toLong()?.takeIf { it in -LeadTiming.LONGEST_LEAD_MS..LeadTiming.LONGEST_LEAD_MS }

    fun save(song: MusicMetadata, leadMs: Long, placedInMs: Long? = null) {
        if (song.recordingId == null || leadMs !in -LeadTiming.LONGEST_LEAD_MS..LeadTiming.LONGEST_LEAD_MS) return
        val all = all()
        val key = RecordingKey.of(song)
        all.remove(key)
        all.put(key, placedInMs?.let { JSONObject().put(LEAD, leadMs).put(LENGTH, it) } ?: leadMs)
        while (all.length() > 200) all.remove(all.keys().next())
        preferences.edit { putString("video_timing", all.toString()) }
    }

    private companion object {
        const val LEAD = "lead"
        const val LENGTH = "length"
    }

    private fun all(): JSONObject = try {
        JSONObject(preferences.getString("video_timing", null) ?: "{}")
    } catch (_: JSONException) {
        JSONObject()
    }
}
