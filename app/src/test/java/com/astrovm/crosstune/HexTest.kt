package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest

/** Bytes in hex, as digests are named: two lower-case digits each, as String.format's "%02x" wrote them. */
class HexTest {

    @Test
    fun eachByteIsTwoLowerCaseDigits() {
        assertEquals("", byteArrayOf().hex())
        assertEquals("00", byteArrayOf(0x00).hex())
        assertEquals("0a", byteArrayOf(0x0a).hex())
        assertEquals("ff", byteArrayOf(0xff.toByte()).hex())
        assertEquals("000a7f80ff", byteArrayOf(0x00, 0x0a, 0x7f, 0x80.toByte(), 0xff.toByte()).hex())
    }

    @Test
    fun everyByteIsWrittenAsFormatWroteIt() {
        val all = ByteArray(256) { it.toByte() }
        assertEquals(all.joinToString("") { "%02x".format(it) }, all.hex())
        val digest = MessageDigest.getInstance("SHA-256").digest("crosstune".toByteArray())
        assertEquals(digest.joinToString("") { "%02x".format(it) }, digest.hex())
        assertEquals(64, digest.hex().length)
    }
}
