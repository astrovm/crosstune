package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Each wait on a Compose rule runs the main thread's work while it waits. What background work finds, as a lookup on
 * the network, reaches the screen as a task on the main thread, and Robolectric runs those only when a test idles the
 * looper: Compose's own waitUntil only sleeps between looks. So a wait that never idles it waits out its whole timeout
 * whenever the answer comes after the test's last idle. TvTest's card from Recent stayed matching that way in PIT's
 * coverage pass, up to 59 runs in 1000 under load. [waitUntilRunningMain] is the wait that runs it.
 */
class ComposeWaitsTest {
    @Test
    fun everyComposeWaitRunsTheMainThread() {
        val found = AppPatterns.sources("src/test/java").flatMap { file ->
            val source = file.readText()
            COMPOSE_WAIT.findAll(source).filterNot { runsMain(waitedOn(source, it.range.last + 1)) }
                .map { "${file.name}:${source.take(it.range.first).count { char -> char == '\n' } + 1}" }
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun aWaitIsReadToTheEndOfItsCondition() {
        val wait = "compose." + "waitUntil("
        val idles = "$wait 5_000) {\n    shadowOf(Looper.getMainLooper()).idle()\n    shown()\n}\nmore()"
        assertEquals(listOf(true), COMPOSE_WAIT.findAll(idles).map { runsMain(waitedOn(idles, it.range.last + 1)) }.toList())
        // Its condition ends at its brace, so what runs after it doesn't count.
        val after = "$wait 5_000) { a { shown() } }\nshadowOf(Looper.getMainLooper()).idle()"
        assertEquals(listOf(false), COMPOSE_WAIT.findAll(after).map { runsMain(waitedOn(after, it.range.last + 1)) }.toList())
        // A condition handed over by name runs nothing of its own.
        val named = "${wait}timeoutMs, condition)"
        assertEquals("timeoutMs, condition", waitedOn(named, named.indexOf('(') + 1))
    }

    /** What a wait gets from where its arguments start: the arguments, and the condition in braces after them, if any. */
    private fun waitedOn(source: String, from: Int): String {
        val arguments = closing(source, from - 1, '(', ')')
        val braces = (arguments + 1 until source.length).firstOrNull { !source[it].isWhitespace() }?.takeIf { source[it] == '{' }
        return source.substring(from, braces?.let { closing(source, it, '{', '}') + 1 } ?: arguments)
    }

    /** Where the [close] that ends the [open] at [at] is. */
    private fun closing(source: String, at: Int, open: Char, close: Char): Int {
        var depth = 0
        for (index in at until source.length) {
            if (source[index] == open) depth++
            if (source[index] == close && --depth == 0) return index
        }
        return source.length
    }

    private fun runsMain(waited: String) = MAIN_RUNS.any { it in waited }

    private companion object {
        /** A wait called on a rule, as `composeRule.` or `compose.`, rather than on a test's own helper. */
        val COMPOSE_WAIT = Regex("""\w\.waitUntil\(""")

        /** What runs the main thread's work: idling its looper, now or a while ahead, or Compose's own wait for idle. */
        val MAIN_RUNS = listOf(".idle()", ".idleFor(", "waitForIdle()")
    }
}
