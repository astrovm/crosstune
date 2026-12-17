package com.astrovm.crosstune

/** The hex digits, lower case, by their value. */
private val HEX_DIGITS = "0123456789abcdef".toCharArray()

/** These bytes in lower-case hex, two digits each, as a digest is named by: 0x0a is "0a", 0xff "ff". */
internal fun ByteArray.hex(): String {
    val digits = CharArray(size * 2)
    forEachIndexed { index, byte ->
        val value = byte.toInt()
        digits[index * 2] = HEX_DIGITS[value shr 4 and 0xf]
        digits[index * 2 + 1] = HEX_DIGITS[value and 0xf]
    }
    return String(digits)
}
