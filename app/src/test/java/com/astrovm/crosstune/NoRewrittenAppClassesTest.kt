package com.astrovm.crosstune

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No test asks Robolectric to rewrite one of the app's own classes. A class loaded rewritten has another shape than
 * the same class loaded plain, and from then on Kover drops what the plain copies run: lines of MainActivity that
 * tests ran went missing from the coverage gate, others each run. A test that needs the screen to read another
 * clock hands it one, or holds the exact value in a function it can call.
 */
class NoRewrittenAppClassesTest {
    @Test
    fun noTestHasRobolectricRewriteTheAppsOwnClasses() {
        val found = AppPatterns.sources("src/test/java").filter { REWRITES_THE_APP.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(emptyList<String>(), found)
        assertFalse(REWRITES_THE_APP.containsMatchIn(File("src/test/resources/robolectric.properties").readText()))
    }

    @Test
    fun aRewriteOfTheAppIsFoundHoweverItIsWritten() {
        val app = "com.astrovm." + "crosstune"
        assertTrue(REWRITES_THE_APP.containsMatchIn("@Config(instrumentedPackages = [\"$app.MainActivity\"])"))
        assertTrue(REWRITES_THE_APP.containsMatchIn("@Config(sdk = [33], instrumentedPackages=[\"rikka.shizuku\",\n \"$app\"])"))
        assertTrue(REWRITES_THE_APP.containsMatchIn("instrumentedPackages=$app.Playback"))
        assertFalse(REWRITES_THE_APP.containsMatchIn("@Config(instrumentedPackages = [\"rikka.shizuku\"], shadows = [$app.Server::class])"))
    }

    private companion object {
        /** The setting, in an annotation or in robolectric.properties, with one of the app's packages among its names. */
        val REWRITES_THE_APP = Regex("instrumentedPackages\\s*=\\s*(?:\\[[^\\]]*|[^\\[\\n]*)com\\.astrovm\\.crosstune")
    }
}
