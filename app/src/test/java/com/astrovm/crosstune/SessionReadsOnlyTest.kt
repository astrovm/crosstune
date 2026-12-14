package com.astrovm.crosstune

import android.media.session.MediaController
import java.io.DataInputStream
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app reads a media session's metadata and playback state through [SessionReads] alone, so one update is asked of
 * Android once for all its followers of what plays (Issue #1370). The compiled app is read, not its source: only the
 * compiler knows which `metadata` is a [MediaController]'s, and detekt here runs without it.
 */
class SessionReadsOnlyTest {
    @Test
    fun theAppReadsASessionOnlyThroughSessionReads() {
        val classes = appClasses()
        assertTrue("No app classes in ${classes.keys.take(3)}", "com/astrovm/crosstune/SessionReads.class" in classes)
        val found = classes.filterKeys { !it.startsWith("com/astrovm/crosstune/SessionReads") }
            .flatMap { (name, bytes) -> (calledMethods(bytes) intersect READS).map { "$name calls $it" } }
        assertEquals(emptyList<String>(), found)
    }

    /** The app's compiled classes by path, from the jar or folder the tests load them from. */
    private fun appClasses(): Map<String, ByteArray> {
        val from = File(checkNotNull(SessionReads::class.java.protectionDomain?.codeSource?.location).toURI())
        if (from.isDirectory) return from.walk().filter { it.extension == "class" }.associate { it.relativeTo(from).invariantSeparatorsPath to it.readBytes() }
        return ZipFile(from).use { jar ->
            jar.entries().asSequence().filter { it.name.endsWith(".class") }.associate { it.name to jar.getInputStream(it).use { input -> input.readBytes() } }
        }
    }

    @Test
    fun aClassThatReadsASessionDirectlyIsFound() {
        val own = checkNotNull(javaClass.getResourceAsStream("${javaClass.simpleName}.class")).use { it.readBytes() }
        assertEquals(READS, calledMethods(own) intersect READS)
    }

    /** Reads a session directly, for [aClassThatReadsASessionDirectlyIsFound] to find. */
    fun readsDirectly(controller: MediaController) = controller.metadata to controller.playbackState

    private companion object {
        val READS = setOf("android/media/session/MediaController.getMetadata", "android/media/session/MediaController.getPlaybackState")

        /** Bytes each constant takes after its tag, for the kinds read past. */
        val SKIPPED = mapOf(3 to 4, 4 to 4, 5 to 8, 6 to 8, 8 to 2, 9 to 4, 15 to 3, 16 to 2, 17 to 4, 18 to 4, 19 to 2, 20 to 2)

        /** The methods a class file calls, as `owner.name`, from its constant pool, where every one it calls is named. */
        fun calledMethods(bytes: ByteArray): Set<String> {
            val input = DataInputStream(bytes.inputStream())
            input.skipNBytes(8)
            val count = input.readUnsignedShort()
            val text = arrayOfNulls<String>(count)
            val classes = IntArray(count)
            val names = IntArray(count)
            val methods = mutableListOf<Pair<Int, Int>>()
            var index = 1
            while (index < count) {
                when (val tag = input.readUnsignedByte()) {
                    1 -> text[index] = input.readUTF()
                    7 -> classes[index] = input.readUnsignedShort()
                    10, 11 -> methods += input.readUnsignedShort() to input.readUnsignedShort()
                    12 -> names[index] = input.readUnsignedShort().also { input.readUnsignedShort() }
                    // A long or a double takes two places.
                    5, 6 -> input.skipNBytes(SKIPPED.getValue(tag).toLong()).also { index++ }
                    else -> input.skipNBytes(SKIPPED.getValue(tag).toLong())
                }
                index++
            }
            return methods.map { (owner, name) -> "${text[classes[owner]]}.${text[names[name]]}" }.toSet()
        }
    }
}
