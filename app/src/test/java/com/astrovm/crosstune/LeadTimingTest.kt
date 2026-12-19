package com.astrovm.crosstune

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LeadTimingTest {
    private val prefs = ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("video-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    private val song = MusicMetadata("Demo", "Band", recordingId = "app:video")

    @Test fun recordingsKeepTheirOwnConfirmedIntro() {
        val store = LeadStore(prefs)
        assertNull(store.load(song))
        store.save(song, 10_000)
        assertEquals(10_000L, LeadStore(prefs).load(song))
        assertNull(store.load(song.copy(recordingId = "app:other")))
        // A story told before the song may take minutes, but not more than five.
        store.save(song, -300_000)
        assertEquals(-300_000L, store.load(song))
        store.save(song, 300_000)
        assertEquals(300_000L, store.load(song))
        store.save(song, Long.MIN_VALUE)
        store.save(song, 300_001)
        store.save(song.copy(recordingId = null), 10_000)
        assertEquals(300_000L, store.load(song))
        assertNull(store.load(song.copy(recordingId = null)))
        prefs.edit().putString("video_timing", "invalid").commit()
        assertNull(store.load(song))
        store.save(song, 100)
        assertEquals(100L, store.load(song))
        prefs.edit().putString("video_timing", "{\"${RecordingKey.of(song).replace("\u0000", "\\u0000")}\":300001}").commit()
        assertNull(store.load(song))
        prefs.edit().putString("video_timing", "{\"${RecordingKey.of(song).replace("\u0000", "\\u0000")}\":\"wrong\"}").commit()
        assertNull(store.load(song))
    }

    @Test fun aLeadKeepsHowLongTheRecordingShazamPlacedTheSongInWas() {
        val store = LeadStore(prefs)
        store.save(song, 10_000, 52_000)
        assertEquals(10_000L, LeadStore(prefs).load(song))
        assertEquals(52_000L, LeadStore(prefs).placedInMs(song))
        assertNull(store.placedInMs(song.copy(recordingId = "app:other")))
        // With no length said, or kept before lengths were, a lead is a number alone, which says none.
        store.save(song, 9_000)
        assertEquals(9_000L, store.load(song))
        assertNull(store.placedInMs(song))
        store.save(song, 8_000, 0)
        assertEquals(8_000L, store.load(song))
        assertNull(store.placedInMs(song))
        // A lead past five minutes isn't trusted, nor the length kept with it; a length that's no number is none.
        val key = RecordingKey.of(song)
        prefs.edit().putString("video_timing", JSONObject().put(key, JSONObject().put("lead", 300_001L).put("length", 52_000L)).toString()).commit()
        assertNull(store.load(song))
        assertNull(store.placedInMs(song))
        prefs.edit().putString("video_timing", JSONObject().put(key, JSONObject().put("lead", 1_000L).put("length", "wrong")).toString()).commit()
        assertEquals(1_000L, store.load(song))
        assertNull(store.placedInMs(song))
    }

    @Test fun theOldestOfManyRecordingsIsForgotten() {
        val store = LeadStore(prefs)
        repeat(200) { store.save(song.copy(recordingId = "app:$it"), it.toLong()) }
        assertEquals(0L, store.load(song.copy(recordingId = "app:0")))
        store.save(song.copy(recordingId = "app:200"), 200L)
        assertNull(store.load(song.copy(recordingId = "app:0")))
        assertEquals(200L, store.load(song.copy(recordingId = "app:200")))
    }

    @Test fun shazamsGapIsKeptForEachRecordingItMatchesAndTheWordsItWasLearntFor() {
        val store = ShazamGapStore(prefs)
        val song = MusicMetadata("Plastic Love", "Mariya Takeuchi")
        assertNull(store.load(294_000, "403191606"))
        assertFalse(store.knows(song, 294_000))
        store.save(song, 294_000, "403191606", -36_800)
        // Whatever another release names the song, the recording Shazam matched is the same.
        assertEquals(-36_800L, ShazamGapStore(prefs).load(294_400, "403191606"))
        assertTrue(store.knows(song, 294_000))
        assertTrue(store.knows(MusicMetadata("PLASTIC LOVE", "Mariya Takeuchi"), 294_400))
        // Another recording Shazam matches, or words timed for another release, have gaps of their own.
        assertNull(store.load(294_000, "1"))
        assertNull(store.load(309_000, "403191606"))
        assertFalse(store.knows(song, 309_000))
        assertFalse(store.knows(MusicMetadata("Plastic Love", "Cindy Zhang"), 294_000))
        store.save(song, 294_000, "403191606", -36_000)
        assertEquals(-36_000L, store.load(294_000, "403191606"))
        prefs.edit().putString("shazam_gaps", "invalid").commit()
        assertNull(store.load(294_000, "403191606"))
        assertFalse(store.knows(song, 294_000))
        store.save(song, 294_000, "403191606", 100)
        assertEquals(100L, store.load(294_000, "403191606"))
        prefs.edit().putString("shazam_gaps", "{\"plastic love\\u0000mariya takeuchi\\u0000294\\u0000403191606\":\"wrong\"}").commit()
        assertNull(store.load(294_000, "403191606"))
        repeat(201) { store.save(song, 294_000, "$it", it.toLong()) }
        // Only the oldest goes, keeping two hundred.
        assertNull(store.load(294_000, "0"))
        assertEquals(1L, store.load(294_000, "1"))
        assertEquals(200L, store.load(294_000, "200"))
    }

    @Test fun aGapCanBeAheadOrBehindButOnlyAsFarAsItMayBe() {
        fun confirmed(gap: Long, possible: LongRange): Long? {
            val timing = LeadTiming()
            return (0..2).map { timing.heard(PlaybackClock(40_000 + it * 10_000L + gap, 0), PlaybackClock(40_000 + it * 10_000L, 0), possible) }.last()
        }
        assertEquals(-36_800L, confirmed(-36_800, -60_000L..60_000L))
        assertEquals(20_000L, confirmed(20_000, -60_000L..60_000L))
        assertNull(confirmed(-36_800, 0L..60_000L))
        // Never more than five minutes, whatever may be.
        assertEquals(-299_000L, confirmed(-299_000, -400_000L..400_000L))
        assertEquals(300_000L, confirmed(300_000, -400_000L..400_000L))
        assertNull(confirmed(-301_000, -400_000L..400_000L))
    }

    @Test fun anIntroMustAgreeWithTheRecordingsAndCannotBeAReferenceAheadOfTheVideo() {
        val rejected = LeadTiming()
        repeat(3) {
            val at = it * 10_000L
            assertNull(rejected.heard(PlaybackClock(at + 30_000, at), PlaybackClock(at, at), extraMs = 0))
        }
        val timing = LeadTiming()
        val video = PlaybackClock(20_000, 0)
        val song = PlaybackClock(10_000, 0)
        assertNull(timing.heard(PlaybackClock(0, 0), song))
        assertNull(timing.heard(video, song, extraMs = 30_000))
        assertNull(timing.heard(video, song, extraMs = 18_000))
        assertNull(timing.heard(PlaybackClock(30_000, 10_000), PlaybackClock(20_000, 10_000), extraMs = 10_000))
        assertEquals(10_000L, timing.heard(PlaybackClock(40_000, 20_000), PlaybackClock(30_000, 20_000), extraMs = 2_000))
    }

    @Test fun aLeadFitsInHowMuchLongerOrShorterTheReleaseIs() {
        fun confirmed(lead: Long, extraMs: Long?): Long? {
            val timing = LeadTiming()
            return (0..2).map { timing.heard(PlaybackClock(it * 10_000L + lead, 0), PlaybackClock(it * 10_000L, 0), extraMs) }.last()
        }
        // Twelve seconds longer: an intro, an outro, or some of each.
        assertEquals(12_000L, confirmed(12_000, 12_000))
        assertEquals(0L, confirmed(0, 12_000))
        assertEquals(5_000L, confirmed(5_000, 12_000))
        assertNull(confirmed(25_000, 12_000))
        // Twenty seconds shorter, its intro cut: it's behind the words.
        assertEquals(-15_000L, confirmed(-15_000, -20_000))
        assertNull(confirmed(-30_000, -20_000))
        // A video telling a story first, a minute and a half longer: its song starts well into it.
        assertEquals(70_000L, confirmed(70_000, 100_000))
        // Lengths not known, only a video's intro of up to a minute is believed, or one a hair behind,
        // as NewJeans' Hype Boy video is.
        assertEquals(60_000L, confirmed(60_000, null))
        assertNull(confirmed(61_000, null))
        assertEquals(-700L, confirmed(-700, null))
        assertEquals(-2_000L, confirmed(-2_000, null))
        assertNull(confirmed(-2_001, null))
        assertNull(confirmed(-5_000, null))
    }

    @Test fun separateMovingHearingsConfirmAnIntroAndSlipsDoNot() {
        val timing = LeadTiming()
        fun heard(position: Long, lead: Long = 10_000, videoPlaying: Boolean = true, songPlaying: Boolean = true) =
            timing.heard(PlaybackClock(position + lead, position, playing = videoPlaying), PlaybackClock(position, position, playing = songPlaying))
        assertNull(heard(0, videoPlaying = false))
        assertNull(heard(0, songPlaying = false))
        assertNull(heard(0, 60_001))
        assertNull(heard(0))
        assertNull(heard(2_999))
        assertNull(heard(10_000))
        assertEquals(10_000L, heard(20_000))
        assertEquals(10_000L, heard(30_000, 40_000))
        repeat(7) { heard(40_000 + it * 10_000L) }
        assertEquals(10_000L, heard(120_000))
    }

    @Test fun hearingsThreeSecondsApartCountSeparately() {
        val timing = LeadTiming()
        fun heard(at: Long) = timing.heard(PlaybackClock(at + 10_000, 0), PlaybackClock(at, 0))
        assertNull(heard(10_000))
        assertNull(heard(13_000))
        assertEquals(10_000L, heard(18_000))
    }

    @Test fun theLastSevenHearingsSetTheLead() {
        val timing = LeadTiming()
        fun heard(at: Long, lead: Long) = timing.heard(PlaybackClock(at + lead, 0), PlaybackClock(at, 0))
        repeat(4) { heard(it * 10_000L, 10_000) }
        heard(40_000, 20_000)
        heard(50_000, 20_000)
        assertEquals(10_000L, heard(60_000, 20_000))
        assertEquals(20_000L, heard(70_000, 20_000))
    }

    @Test fun aVideoLeadCanBeConfirmedAcrossTheStartOfTheLyricRecording() {
        fun confirmed(lastPosition: Long, middleLead: Long): Long? {
            val timing = LeadTiming()
            fun heard(position: Long, lead: Long): Long? {
                val at = 20_000L + position
                return timing.heard(PlaybackClock(position + lead, at), PlaybackClock(position, at))
            }

            // A fingerprint corrected for a different intro can be before the lyric clock reaches zero.
            assertNull(heard(-4_000, 5_000))
            assertNull(heard(0, middleLead))
            return heard(lastPosition, 5_000)
        }

        assertEquals(5_000L, confirmed(4_000, 6_500))
        assertNull(confirmed(3_999, 6_500))
        assertNull(confirmed(4_000, 6_501))
    }

    @Test fun aKeptIntroPastFiveMinutesEitherWayIsNotTrusted() {
        val store = LeadStore(prefs)
        prefs.edit().putString("video_timing", JSONObject().put(RecordingKey.of(song), 300_001L).toString()).commit()
        assertNull(store.load(song))
        prefs.edit().putString("video_timing", JSONObject().put(RecordingKey.of(song), -300_001L).toString()).commit()
        assertNull(store.load(song))
    }

    @Test fun loadMostRecentPrefersTheLatestValidKeyAmongCandidates() {
        val store = LeadStore(prefs)
        val withLength = song.copy(lengthMs = 62_000)
        val other = song.copy(lengthMs = 90_000)
        assertNull(store.loadMostRecent(withLength, song))
        store.save(withLength, 10_000)
        store.save(other, 5_000)
        assertEquals(10_000L, store.loadMostRecent(withLength, song))
        store.save(song, 12_000)
        assertEquals(12_000L, store.loadMostRecent(withLength, song))
        // An out-of-range newer entry is ignored in favor of the last valid one.
        val raw = JSONObject(prefs.getString("video_timing", "{}") ?: "{}")
        raw.remove(RecordingKey.of(withLength))
        raw.put(RecordingKey.of(withLength), 300_001L)
        prefs.edit().putString("video_timing", raw.toString()).commit()
        assertEquals(12_000L, store.loadMostRecent(withLength, song))
    }

    @Test fun gapArbitratorHoldsPlayerLagRangeUntilSingingDistinguishesLagFromReleaseIntro() {
        // Without singing yet: negligible (<500 ms) and large (>=2000 ms) gaps save directly; [500, 2000) ms holds.
        assertEquals(GapArbitration.Save(0L), GapArbitrator.decide(0L, null))
        assertEquals(GapArbitration.Save(-499L), GapArbitrator.decide(-499L, null))
        assertEquals(GapArbitration.Save(499L), GapArbitrator.decide(499L, null))
        assertEquals(GapArbitration.Hold, GapArbitrator.decide(-500L, null))
        assertEquals(GapArbitration.Hold, GapArbitrator.decide(500L, null))
        assertEquals(GapArbitration.Hold, GapArbitrator.decide(-1_000L, null))
        assertEquals(GapArbitration.Hold, GapArbitrator.decide(-1_999L, null))
        assertEquals(GapArbitration.Hold, GapArbitrator.decide(1_999L, null))
        assertEquals(GapArbitration.Save(-2_000L), GapArbitrator.decide(-2_000L, null))
        assertEquals(GapArbitration.Save(2_000L), GapArbitrator.decide(2_000L, null))
        assertEquals(GapArbitration.Save(-20_000L), GapArbitrator.decide(-20_000L, null))

        // With singing matching a ~1 s lag: treated as transient player lag, never saved as Shazam gap.
        val lag = GapArbitrator.decide(-1_000L, -1_000L) as GapArbitration.PlayerLag
        assertEquals(-1_000L, lag.lagMs)
        assertEquals(GapArbitration.PlayerLag(-1_000L), GapArbitrator.decide(-1_000L, -501L))
        assertEquals(GapArbitration.PlayerLag(1_000L), GapArbitrator.decide(1_000L, 900L))
        // Residual at or above 500 ms is a genuine Shazam gap (e.g. accurate clock or mixed lag + intro).
        val saved = GapArbitrator.decide(-1_000L, -500L) as GapArbitration.Save
        assertEquals(-500L, saved.gapMs)
        assertEquals(GapArbitration.Save(-1_000L), GapArbitrator.decide(-1_000L, 0L))
        assertEquals(GapArbitration.Save(-1_000L), GapArbitrator.decide(-1_000L, -149L))
        assertEquals(GapArbitration.Save(-850L), GapArbitrator.decide(-1_000L, -150L))
        assertEquals(GapArbitration.Save(-1_150L), GapArbitrator.decide(-1_000L, 150L))
        assertEquals(GapArbitration.Save(-1_000L), GapArbitrator.decide(-1_000L, 149L))
        // Outside player-lag range: large genuine gap strips player lag; tiny gap saves normally.
        assertEquals(GapArbitration.Save(-19_000L), GapArbitrator.decide(-20_000L, -1_000L))
        assertEquals(GapArbitration.Save(0L), GapArbitrator.decide(-400L, -400L))
        // Lyrics sheet far off (>=2000 ms) or adjusted gap beyond MAX_GAP_MS discards instead of saving.
        assertEquals(GapArbitration.Discard, GapArbitrator.decide(-1_000L, -2_000L))
        assertEquals(GapArbitration.Discard, GapArbitrator.decide(-1_000L, 2_000L))
        assertEquals(GapArbitration.PlayerLag(-1_999L), GapArbitrator.decide(-1_999L, -1_999L))
        assertEquals(GapArbitration.Save(60_000L), GapArbitrator.decide(60_000L, 0L))
        assertEquals(GapArbitration.Discard, GapArbitrator.decide(60_000L, -150L))
        assertEquals(GapArbitration.Discard, GapArbitrator.decide(-60_000L, 150L))
    }
}
