package com.astrovm.crosstune

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootShellTest {
    @Test
    fun itChecksTheRootLocationsInOrderAndStopsAtTheFirstOneThere() {
        val paths = mutableListOf<String>()
        var installed: String? = null
        val shell = RootShell(fileExists = { file ->
            paths += file.path
            file.path == installed
        })
        assertTrue(shell.root)
        assertFalse(shell.ready())
        assertEquals(listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/su/bin/su"), paths)
        paths.clear()
        installed = "/system/xbin/su"
        assertTrue(shell.ready())
        assertEquals(listOf("/system/bin/su", "/system/xbin/su"), paths)
    }

    @Test
    fun itQuotesEachArgumentAndDrainsTheMergedOutputBeforeCheckingStatus() = runBlocking {
        withTimeout(5_000) {
            val starts = mutableListOf<Pair<List<String>, Boolean>>()
            var status = 0
            var fails = false
            val shell = RootShell(launch = { builder ->
                starts += builder.command().toList() to builder.redirectErrorStream()
                if (fails) throw IOException("no su available")
                Reply(status)
            })
            assertTrue(shell.allowed())
            assertTrue(shell.run(listOf("check", "two words", "user's value", "")))
            status = 7
            assertFalse(shell.run(listOf("decline")))
            fails = true
            assertFalse(shell.run(listOf("unavailable")))
            assertEquals(listOf(
                listOf("su", "-c", "'id'") to true,
                listOf("su", "-c", "'check' 'two words' 'user'\\''s value' ''") to true,
                listOf("su", "-c", "'decline'") to true,
                listOf("su", "-c", "'unavailable'") to true
            ), starts)
        }
    }

    private class Reply(private val status: Int) : Process() {
        private var closed = false
        private val out = object : ByteArrayInputStream("process output".encodeToByteArray()) {
            override fun close() {
                closed = true
            }
        }

        override fun getInputStream() = out
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun waitFor(): Int {
            assertEquals(0, out.available())
            assertTrue(closed)
            return status
        }

        override fun exitValue() = status
        override fun destroy() = Unit
    }
}
