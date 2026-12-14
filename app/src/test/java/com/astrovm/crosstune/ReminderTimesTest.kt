package com.astrovm.crosstune

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.time.zone.ZoneOffsetTransition
import java.time.zone.ZoneRules
import java.time.zone.ZoneRulesProvider
import java.util.TreeMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Daily occurrences stay ordered in real time, even when a clock gap crosses midnight. */
class ReminderTimesTest {
    @Test
    fun aMissedReminderKeepsTheSkippedDateWhenTwoDatesShareItsMinute() {
        // Apia jumped from December 29 to December 31. Both 8 a.m. reminders fell on the same instant.
        val shared = Instant.parse("2011-12-30T18:00:00Z").toEpochMilli()
        val zone = ZoneId.of("Pacific/Apia")
        val minute = 8 * 60
        val tomorrow = Instant.parse("2011-12-31T18:00:00Z").toEpochMilli()
        val late = latestReminderOccurrence(minute, tomorrow - 1, zone)
        assertEquals(shared, late.at)
        assertEquals(LocalDate.of(2011, 12, 30), late.day)
        assertEquals(late.day, latestReminderOccurrence(minute, shared, zone).day)
        assertEquals(shared, nextReminderAt(minute, shared - 1, zone))
        assertEquals(tomorrow, nextReminderAt(minute, shared, zone))
        assertEquals(LocalDate.of(2012, 1, 1), latestReminderOccurrence(minute, tomorrow, zone).day)
    }

    @Test
    fun aMissingMinuteMovesForwardAndARepeatedOneOnlyRingsOnce() {
        val zone = ZoneId.of("America/New_York")
        fun once(minute: Int, first: String, next: String) {
            val at = Instant.parse(first).toEpochMilli()
            assertEquals(at, nextReminderAt(minute, at - 1, zone))
            assertEquals(Instant.parse(next).toEpochMilli(), nextReminderAt(minute, at, zone))
        }
        // The missing 02:30 rings at 03:30. The next day goes back to 02:30.
        once(150, "2026-03-08T07:30:00Z", "2026-03-09T06:30:00Z")
        // In November the first 01:30 counts. The second is still the same day's reminder.
        once(90, "2026-11-01T05:30:00Z", "2026-11-02T06:30:00Z")
    }

    @Test
    fun evenTheLastWholeMinuteFitsWhenTheNextDateCannotBeEarlier() {
        val last = Instant.ofEpochMilli(Long.MAX_VALUE).truncatedTo(ChronoUnit.MINUTES)
        // Tomorrow at +18 is the same instant as today at -06. No later date needs a millisecond count.
        val zone = ZoneOffset.ofHours(-6)
        val minute = last.atOffset(zone).toLocalTime().toSecondOfDay() / 60
        assertEquals(last.toEpochMilli(), nextReminderAt(minute, last.toEpochMilli() - 1, zone))
    }

    @Test
    fun aDateSkippedAtTheWesternmostOffsetStillCountsAsTheIntendedDay() {
        // A 24-hour jump from -18 to +06 puts the first possible date exactly on the later one's alarm.
        val name = "Test/SkippedDateAtMinus18"
        if (name !in ZoneId.getAvailableZoneIds()) ZoneRulesProvider.registerProvider(SkippedDate(name))
        val zone = ZoneId.of(name)
        val at = Instant.parse("2000-01-02T02:00:00Z").toEpochMilli()
        val heldUntil = Instant.parse("2000-01-03T01:59:59.999Z").toEpochMilli()
        val due = latestReminderOccurrence(8 * 60, heldUntil, zone)
        assertEquals(at, due.at)
        assertEquals(LocalDate.of(2000, 1, 1), due.day)
        assertEquals(at, nextReminderAt(8 * 60, at - 1, zone))
        for (offset in listOf(ZoneOffset.MIN, ZoneOffset.MAX)) {
            check(offset, 0, at)
            check(offset, 1439, at)
        }
    }

    private class SkippedDate(private val name: String) : ZoneRulesProvider() {
        private val jump = ZoneOffsetTransition.of(LocalDate.of(2000, 1, 1).atStartOfDay(), ZoneOffset.MIN, ZoneOffset.ofHours(6))
        private val rules = ZoneRules.of(ZoneOffset.MIN, ZoneOffset.MIN, emptyList(), listOf(jump), emptyList())

        override fun provideZoneIds() = setOf(name)
        override fun provideRules(zoneId: String, forCaching: Boolean) = rules
        override fun provideVersions(zoneId: String) = TreeMap(mapOf("1" to rules))
    }

    private fun check(zone: ZoneId, minute: Int, now: Long) {
        val context = "$zone $minute ${Instant.ofEpochMilli(now)}"
        val latest = latestReminderOccurrence(minute, now, zone).at
        val next = nextReminderAt(minute, now, zone)
        assertTrue(context, latest <= now)
        assertTrue(context, next > now)
        assertEquals(context, latest, nextReminderAt(minute, latest - 1, zone))
        assertEquals(context, next, nextReminderAt(minute, latest, zone))
        assertEquals(context, latest, latestReminderOccurrence(minute, next - 1, zone).at)
        assertEquals(context, next, latestReminderOccurrence(minute, next, zone).at)
    }

    @Test
    fun everyTransitionKeepsDailyOccurrencesOrdered() {
        val first = Instant.parse("1990-01-01T00:00:00Z")
        val end = Instant.parse("2041-01-01T00:00:00Z")
        for (name in ZoneId.getAvailableZoneIds().sorted()) {
            val zone = ZoneId.of(name)
            var transition = zone.rules.nextTransition(first)
            while (transition != null && transition.instant < end) {
                val before = transition.dateTimeBefore
                val after = transition.dateTimeAfter
                val minutes = setOf(0, 30, 90, 150, 1410, before.hour * 60 + before.minute, after.hour * 60 + after.minute)
                for (delta in listOf(-3_600_000L, -1L, 0L, 1L, 3_600_000L)) {
                    val now = transition.instant.toEpochMilli() + delta
                    for (minute in minutes) check(zone, minute, now)
                }
                transition = zone.rules.nextTransition(transition.instant.plusSeconds(1))
            }
        }
    }
}
