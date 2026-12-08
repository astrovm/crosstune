package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TeardownTest {
    @Test
    fun aFailingBodysOwnErrorIsReportedWithTheTeardownsAddedToIt() {
        val body = AssertionError("the licence didn't show")
        val teardown = AssertionError("the screen's work was still going 10000ms after it closed")
        val thrown = assertThrows(AssertionError::class.java) { tearingDown({ throw teardown }) { throw body } }
        assertSame(body, thrown)
        assertEquals(listOf(teardown), thrown.suppressed.toList())
    }

    @Test
    fun aPassingBodyIsTornDownOnceAndAFailingTeardownFailsIt() {
        var torn = 0
        assertEquals("shown", tearingDown({ torn++ }) { "shown" })
        assertEquals(1, torn)
        val teardown = AssertionError("the screen's work was still going 10000ms after it closed")
        // The body's answer never comes back, as its teardown failed.
        assertSame(teardown, assertThrows(AssertionError::class.java) { assertEquals("", tearingDown({ throw teardown }) { "shown" }) })
        // A failing body is torn down once too.
        assertThrows(IllegalStateException::class.java) { tearingDown({ torn++ }) { error("failed") } }
        assertEquals(2, torn)
    }

    @Test
    fun eachIsDoneThoughOneFailsAndTheFirstFailureIsThrown() {
        val done = mutableListOf<Int>()
        val thrown = assertThrows(IllegalStateException::class.java) {
            listOf(1, 2, 3).eachThenThrow {
                done += it
                if (it != 2) error("failed on $it")
            }
        }
        assertEquals(listOf(1, 2, 3), done)
        assertEquals("failed on 1", thrown.message)
        assertEquals(listOf("failed on 3"), thrown.suppressed.map { it.message })
        // None failing, nothing's thrown.
        listOf(1, 2).eachThenThrow { done += it }
        assertTrue(done.takeLast(2) == listOf(1, 2))
    }
}
