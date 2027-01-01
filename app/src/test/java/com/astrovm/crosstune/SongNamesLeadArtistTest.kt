package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The lead artist read from a credit. Each test is short and timed: a guest cut that sent the reading back to where it
 * was would loop for good, and this ends it in seconds.
 */
class SongNamesLeadArtistTest {
    @Test(timeout = 2_000)
    fun aGuestCutFromTheCreditLeavesItsLead() {
        assertEquals("A", SongNames.leadArtist("A (feat. B)"))
        assertEquals("A", SongNames.leadArtist("A feat. B"))
        assertEquals("A", SongNames.leadArtist("A  feat. B"))
        // A marker with no dot, and spaces inside the bracket before it.
        assertEquals("A", SongNames.leadArtist("A feat B"))
        assertEquals("A", SongNames.leadArtist("A ( feat. B)"))
    }

    @Test(timeout = 2_000)
    fun aGuestMarkerThatNamesNoGuestCutsNothing() {
        // A marker with no name after it, at the credit's end, or in a bracket that never closes, leaves the credit
        // whole, which names no lead but itself.
        assertNull(SongNames.leadArtist("A feat."))
        assertNull(SongNames.leadArtist("A feat"))
        assertNull(SongNames.leadArtist("A ("))
        assertNull(SongNames.leadArtist("A (feat. B"))
        assertNull(SongNames.leadArtist("A (feat. )"))
    }

    @Test(timeout = 2_000)
    fun aGuestsBracketWithAMarkOnItClosesNoGuest() {
        assertNull(SongNames.leadArtist("A (feat. B)\u0301"))
        // Nor do many that all end there.
        assertNull(SongNames.leadArtist("A" + "(feat. A".repeat(100) + ")\u0301"))
    }

    @Test(timeout = 2_000)
    fun aGuestBeforeAnyLeadIsNoOnesGuest() {
        assertNull(SongNames.leadArtist("(feat. B) A"))
    }

    @Test(timeout = 2_000)
    fun aCreditIsReadOnPastEachNameItHolds() {
        // The reading goes on after each name, the whole artist's too: from before a name, or from it again, it would
        // fail or never end.
        assertEquals(setOf("simon"), SongNames.artists("Simon", "Other"))
        assertEquals(setOf("earthwindfire", "guest", "earthwindfireguest"), SongNames.artists("Earth, Wind & Fire & Guest", "Earth, Wind & Fire"))
    }

    @Test(timeout = 2_000)
    fun anAmpersandWithAnAccentOnItSplitsNoArtists() {
        assertEquals("Artist", SongNames.leadArtist("Artist & Other"))
        assertNull(SongNames.leadArtist("Artist &́ Other"))
    }
}
