package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** How the phone's own sound is waited on before it's known to share it: with no Robolectric, so a loop fails in seconds. */
class PlayedSoundWaitsTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(10)

    @Test
    fun quietBeforeAnySoundIsReadOncePerWaitTillItsGivenUpOn() {
        var clock = 0L
        val readsAt = mutableListOf<Long>()
        val quiet = object : SoundTap {
            override val rateHz = 48_000

            override fun read(into: ByteArray): Int {
                // Reading again at once spins on the tap: give up then, as a loop that never waits goes on for good.
                check(readsAt.lastOrNull() != clock) { "read again at $clock ms with no wait between" }
                readsAt += clock
                into.fill(128.toByte())
                return into.size
            }

            override fun close() = Unit
        }
        val played = PlayedSound({ quiet }, now = { clock }, sleep = { clock += it })
        val got = checkNotNull(played.open()) { "Expected a recording of the tap" }.use { it.read(ShortArray(1), 0, 1) }
        assertEquals(0, got)
        assertEquals(PlayedSound.SILENT_MS, clock)
        assertEquals((0 until PlayedSound.SILENT_MS step PlayedSound.POLL_MS).toList(), readsAt)
    }
}
