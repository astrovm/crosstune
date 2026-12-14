package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page the small YouTube player is in: what it's told about the line, and which video it loads. */
class LinePlayerPageTest {
    @Test
    fun theCallSaysWhereTheLineIsInSecondsTheSongsLengthAndWhetherToPlay() {
        assertEquals("line(10.0, 15.5, 200000, true, 0);", LinePlayerPage.call(10_000, 15_500, 200_000, play = true))
        // A length that isn't known is 0, which the page takes as nothing to check.
        assertEquals("line(0.5, 1.0, 0, false, 0);", LinePlayerPage.call(500, 1_000, null, play = false))
    }

    @Test
    fun thePageLoadsOnlyTheVideoAsksForAndMakesTheFirstCallOnceItCan() {
        val html = LinePlayerPage.html("abc_-123XYZ", "line(1.0, 2.0, 0, true);")
        assertTrue(html.contains("var videoId = 'abc_-123XYZ'"))
        assertTrue(html.contains("https://www.youtube.com/iframe_api"))
        assertTrue(html.contains("line(1.0, 2.0, 0, true);"))
        // The player shows no controls, and YouTube asks for nothing it can't be given.
        assertTrue(html.contains("controls: 0"))
        assertTrue(html.contains("setInterval(watch, ${LinePlayerPage.POLL_MS})"))
        assertTrue(html.contains("Math.abs(player.getDuration() * 1000 - want.expected) > ${LinePlayerPage.SAME_LENGTH_MS}"))
    }

    @Test
    fun aVideoSomeSecondsLongerThanTheCardsSongIsStillTheSong() {
        // Kept from a Deezer link, the song is 208.94 s; the video found for it on YouTube is 213 s.
        val off = 213_000L - 208_940L
        assertTrue(off <= LinePlayerPage.SAME_LENGTH_MS)
        assertEquals(ExactMatcher.SAME_LENGTH_MS, LinePlayerPage.SAME_LENGTH_MS)
        assertTrue(LinePlayerPage.html("abc", "").contains("> ${ExactMatcher.SAME_LENGTH_MS}) {"))
    }

    @Test
    fun anIdWithAnythingButLettersDigitsAndDashesIsCleanedSoItCantBreakOutOfThePage() {
        val html = LinePlayerPage.html("a');alert(1);//", "")
        assertFalse(html.contains("alert(1);//"))
        assertTrue(html.contains("var videoId = 'aalert1'"))
    }

    @Test
    fun theSoundIsHeldBackUntilTheVideoIsKnownToBeTheSong() {
        val html = LinePlayerPage.html("abc", "")
        // Muted while its length isn't checked, and only let out when it matches.
        assertTrue(html.contains("if (!checked) player.mute();"))
        assertTrue(html.contains("player.unMute();"))
        assertTrue(html.contains("Line.failed(request)"))
        assertTrue(html.contains("Line.ended(request)"))
    }

    @Test
    fun aLineAskedToPlayWhileItWasStillGettingReadyIsPlayedOnceItIs() {
        // YouTube's player drops a play asked for within about 0.3 s of the cue, which left a card turned fast with a still picture.
        assertTrue(LinePlayerPage.html("abc", "").contains("onStateChange: function(e) { if (e.data == YT.PlayerState.CUED && want && want.play) go(); }"))
    }

    @Test
    fun theBaseAddressIsNotYouTubesOwnWhichRefusesToPlayInAnApp() {
        assertEquals("https://crosstune.cc", LinePlayerPage.BASE_URL)
    }
}
