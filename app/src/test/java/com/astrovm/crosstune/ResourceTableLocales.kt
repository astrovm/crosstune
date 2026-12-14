package com.astrovm.crosstune

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * Which locales have a value of their own for one resource in a built app's resource table (`resources.arsc`
 * in the resource APK the unit tests run against): the app's, Compose UI's and every other library's, merged, as
 * the phone reads them. A folder such as `values-fr-rBE` becomes the tag "fr-BE". Android reads this
 * file itself with a few chunk types, so this reads just those: the table, its packages and their type chunks.
 */
object ResourceTableLocales {
    private const val TABLE = 0x0002
    private const val PACKAGE = 0x0200
    private const val TYPE = 0x0201
    private const val NO_ENTRY = -1
    private const val SPARSE = 0x01
    private const val OFFSET16 = 0x02

    /** The tag of each locale that has a value for [id] in [apk]'s table, as "language[-Script][-REGION]"; a value with no locale isn't one. */
    fun tagsWithAValueFor(apk: File, id: Int): Set<String> {
        val table = ZipFile(apk).use { zip -> zip.getInputStream(checkNotNull(zip.getEntry("resources.arsc")) { "$apk holds no resources.arsc" }).readBytes() }
        val bytes = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        check(bytes.getShort(0).toInt() == TABLE) { "$apk's resources.arsc isn't a resource table" }
        val tags = mutableSetOf<String>()
        var at = bytes.getShort(2).toInt()
        while (at < bytes.limit()) {
            val size = bytes.getInt(at + 4)
            if (bytes.getShort(at).toInt() == PACKAGE && bytes.getInt(at + 8) == id ushr 24) tags += tagsInPackage(bytes, at, size, id)
            at += size
        }
        return tags
    }

    private fun tagsInPackage(bytes: ByteBuffer, start: Int, size: Int, id: Int): Set<String> {
        val tags = mutableSetOf<String>()
        var at = start + bytes.getShort(start + 2).toInt()
        while (at < start + size) {
            val chunk = bytes.getInt(at + 4)
            if (bytes.getShort(at).toInt() == TYPE && bytes.get(at + 8).toInt() and 0xff == (id ushr 16 and 0xff) && hasEntry(bytes, at, id and 0xffff)) {
                val tag = tagOf(bytes, at + 20)
                if (tag.isNotEmpty()) tags += tag
            }
            at += chunk
        }
        return tags
    }

    /** Whether this type chunk, one configuration's values, holds the entry with this index. */
    private fun hasEntry(bytes: ByteBuffer, chunk: Int, entry: Int): Boolean {
        val flags = bytes.get(chunk + 9).toInt()
        val count = bytes.getInt(chunk + 12)
        val offsets = chunk + bytes.getShort(chunk + 2).toInt()
        return when {
            flags and SPARSE != 0 -> (0 until count).any { bytes.getShort(offsets + it * 4).toInt() and 0xffff == entry }
            flags and OFFSET16 != 0 -> entry < count && bytes.getShort(offsets + entry * 2).toInt() and 0xffff != 0xffff
            else -> entry < count && bytes.getInt(offsets + entry * 4) != NO_ENTRY
        }
    }

    /** The locale of a configuration, from its language, region, script (and, at the end, no variant: none of the folders have one). */
    private fun tagOf(bytes: ByteBuffer, config: Int): String {
        val language = unpack(bytes, config + 8, 'a')
        val region = unpack(bytes, config + 10, '0')
        val script = if (bytes.getInt(config) >= 40) String(ByteArray(4) { bytes.get(config + 36 + it) }).trimEnd('\u0000') else ""
        return listOf(language, script, region).filter { it.isNotEmpty() }.joinToString("-")
    }

    /** A language or region is two characters, or three packed in five bits each when the first byte's top bit is set. */
    private fun unpack(bytes: ByteBuffer, at: Int, base: Char): String {
        val first = bytes.get(at).toInt() and 0xff
        val second = bytes.get(at + 1).toInt() and 0xff
        return when {
            first and 0x80 != 0 -> String(charArrayOf(base + (second and 0x1f), base + ((second and 0xe0 shr 5) or (first and 0x03 shl 3)), base + (first and 0x7c shr 2)))
            first == 0 -> ""
            else -> String(charArrayOf(first.toChar(), second.toChar()))
        }
    }
}
