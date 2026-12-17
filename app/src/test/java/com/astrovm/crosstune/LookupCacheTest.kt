package com.astrovm.crosstune

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.io.path.createTempDirectory

/** Runs under Robolectric for the real org.json implementation. */
@RunWith(RobolectricTestRunner::class)
class LookupCacheTest {

    private val dir = createTempDirectory("lookups").toFile()
    private val file = File(dir, "lookups.json")

    private fun cache(file: File = this.file) = LookupCache(file, Dispatchers.Unconfined)

    @Test
    fun flushWritesAnAnswerThatHasNotBeenSavedYet() = runBlocking {
        val cache = cache()
        cache.put("song", "provisional")
        assertNull(cache().get("song"))

        cache.flush()

        assertEquals("provisional", cache().get("song"))
    }

    @Test
    fun flushWritesTheLatestAnswerEvenWhenSavesAreStillQueued() = runBlocking {
        val io = Gate()
        val answers = LookupCache(file, io)
        answers.put("song", "first")
        io.held = true
        answers.save()
        answers.keep("song", "latest")
        assertNull(cache().get("song"))

        io.held = false // Let flush run ahead of both queued saves.
        answers.flush()
        assertEquals("latest", cache().get("song"))
        io.letGo()
        assertEquals("latest", cache().get("song"))
    }

    @Test
    fun discardingAnAnswerThatWasReplacedKeepsTheReplacement() = runBlocking {
        val cache = cache()
        cache.put("song", "old sheet")
        cache.put("song", "new sheet")
        cache.discard("song", "old sheet")
        assertEquals("new sheet", cache.get("song"))
    }

    @Test
    fun peekingAtAnAnswerDoesntCountAsUsingIt() = runBlocking {
        val cache = LookupCache(file, Dispatchers.Unconfined, maxEntries = 2)
        cache.put("a", "1")
        cache.put("b", "2")
        assertEquals("1", cache.peek("a"))
        assertNull(cache.peek("missing"))
        // Still the oldest, so it's the one that goes to make room.
        cache.put("c", "3")
        assertNull(cache.get("a"))
        assertEquals("2", cache.get("b"))
    }

    @Test
    fun whatsUsedOftenStaysLongest() = runBlocking {
        val cache = LookupCache(file, Dispatchers.Unconfined, maxEntries = 2)
        cache.put("a", "1")
        cache.put("b", "2")
        // Used again, "a" counts as newer than "b", which goes to make room.
        assertEquals("1", cache.get("a"))
        cache.put("c", "3")
        assertEquals("1", cache.get("a"))
        assertNull(cache.get("b"))
        assertEquals("3", cache.get("c"))
        assertNull(cache.get("missing"))
        // Kept in that order too.
        cache.save()
        val restarted = LookupCache(file, Dispatchers.Unconfined, maxEntries = 2)
        restarted.put("d", "4")
        assertNull(restarted.get("a"))
        assertEquals("3", restarted.get("c"))
    }

    @Test
    fun whatsUsedOnThreeDaysStaysPastTheNewest() = runBlocking {
        var day = 20_000L
        fun cache() = LookupCache(file, Dispatchers.Unconfined, maxEntries = 2, today = { day })
        val cache = cache()
        /** Found, then used again on each of [days] more days, [times] each day. */
        suspend fun used(key: String, days: Int, times: Int = 1) {
            cache.put(key, key)
            repeat(days) { day++; repeat(times) { cache.get(key) } }
        }
        used("often", days = 2)
        // Twice a day isn't twice as often.
        used("twice", days = 1, times = 2)
        cache.put("new", "new")
        cache.put("newer", "newer")
        assertEquals(listOf("often", "new", "newer"), cache.entries().map { it.first })
        // Found again, its days still count.
        cache.put("often", "found again")
        cache.put("newest", "newest")
        cache.put("newest 2", "newest 2")
        assertEquals(listOf("often", "newest", "newest 2"), cache.entries().map { it.first })

        // As many again as the newest are kept that way, the most used: and across restarts.
        used("most", days = 4)
        used("more", days = 3)
        cache.put("a", "a")
        cache.put("b", "b")
        cache.save()
        val restarted = cache()
        restarted.put("c", "c")
        // "often", used on fewer days than the other two, went to make room.
        assertEquals(listOf("most", "more", "b", "c"), restarted.entries().map { it.first })
    }

    @Test
    fun theDayItWasLastUsedIsToday() = runBlocking {
        val cache = cache()
        cache.put("song", "found")
        cache.save()
        val today = System.currentTimeMillis() / (24 * 60 * 60 * 1000L)
        assertEquals(today, JSONArray(file.readText()).getJSONArray(0).getLong(3))
    }

    @Test
    fun whatASongKeptOfflineNeedsIsNeverDroppedUntilItsLetGo() = runBlocking {
        val pinned = File(dir, "kept/lookups.json")
        fun cache() = LookupCache(file, Dispatchers.Unconfined, maxEntries = 1, pinnedFile = pinned)
        val cache = cache()
        cache.put("words", "already found")
        // Looked up for a song kept offline: found now, or found before.
        withContext(Pinning("song")) {
            cache.put("chords", "C G")
            cache.get("words")
        }
        cache.put("other", "1")
        cache.put("another", "2")
        assertEquals(listOf("chords", "words", "another"), cache.entries().map { it.first })
        assertEquals(("words" + "already found" + "chords" + "C G").length.toLong(), cache.pinnedSize())

        // Kept apart from the app's cache, which Android may clear, and across restarts.
        cache.save()
        assertEquals(listOf("another"), JSONArray(file.readText()).let { list -> (0 until list.length()).map { list.getJSONArray(it).getString(0) } })
        val restarted = cache()
        restarted.put("newest", "3")
        assertEquals(listOf("chords", "words", "newest"), restarted.entries().map { it.first })

        // Kept for two songs, it stays until both are let go.
        withContext(Pinning("other song")) { restarted.get("chords") }
        restarted.unpin("song")
        assertEquals(listOf("newest", "chords"), restarted.entries().map { it.first })
        assertEquals(("chords" + "C G").length.toLong(), restarted.pinnedSize())
        // Let go, it's dropped as anything else would be: the longest unused first.
        restarted.unpin("other song")
        assertEquals(listOf("chords"), restarted.entries().map { it.first })
        assertEquals(0L, restarted.pinnedSize())
    }

    @Test
    fun aFileSavedBeforeDaysWereCountedStillReads() = runBlocking {
        file.writeText("""[["song","found"]]""")
        assertEquals("found", cache().get("song"))
    }

    @Test
    fun whatsFoundIsKeptAcrossRestartsUpToTheNewest() = runBlocking {
        val cache = cache()
        // Nothing to save yet.
        cache.save()
        assertEquals(false, file.exists())
        repeat(4000) { cache.put("song $it", "found $it") }
        // One found again counts as new, so the oldest after it goes to make room.
        cache.put("song 0", "found again")
        cache.put("song 4000", "found 4000")
        cache.save()
        // Saving with nothing new writes nothing.
        file.delete()
        cache.save()
        assertEquals(false, file.exists())
        cache.put("song 4000", "found 4000")
        cache.save()

        val restarted = cache()
        assertNull(restarted.get("song 1"))
        assertEquals("found again", restarted.get("song 0"))
        assertEquals("found 2", restarted.get("song 2"))
        assertEquals("found 4000", restarted.get("song 4000"))
    }

    @Test
    fun aBrokenOrUnwritableFileJustStartsOver() = runBlocking {
        file.writeText("not json")
        assertNull(cache().get("song"))
        // A file can disappear after isFile. Unlike permission bits, this fails even in a root container.
        val vanished = object : File(dir, "gone.json") {
            override fun isFile() = true
        }
        assertNull(cache(vanished).get("song"))

        // Somewhere it can't write, it still remembers for now.
        val notADirectory = File(dir, "file").apply { writeText("x") }
        val unwritable = cache(File(notADirectory, "lookups.json"))
        unwritable.put("song", "found")
        unwritable.save()
        assertEquals("found", unwritable.get("song"))
    }

    @Test
    fun anAnswerAskedForIsKeptOnDiskAtOnceAndNotAskedAgain() = runBlocking {
        val cache = cache()
        var asked = 0
        assertEquals("found", cache.getOrAsk("song") { asked++; "found" })
        assertEquals("found", cache.getOrAsk("song") { asked++; "other" })
        assertEquals(1, asked)
        // Written already, with no save of its own.
        assertEquals("found", cache().get("song"))
    }

    @Test
    fun anAnswerOfNothingIsAskedAgain() = runBlocking {
        val cache = cache()
        assertNull(cache.getOrAsk("song") { null })
        assertEquals("", cache.getOrAsk("song") { "" })
        assertNull(cache.peek("song"))
        cache.keep("song", "")
        // Kept on purpose, nothing to say is kept too.
        assertEquals("", cache().get("song"))
    }

    @Test
    fun aCancelledLookupLeavesTheKeyAvailableForTheNextAnswer() = runBlocking {
        val cache = cache()
        val cancelled = CancellationException("lookup stopped")
        val answer = runCatching {
            cache.getOrAsk("song") {
                yield()
                throw cancelled
            }
        }
        assertSame(cancelled, answer.exceptionOrNull())
        assertNull(cache.peek("song"))

        assertEquals("found later", cache.getOrAsk("song") { "found later" })
        assertEquals("found later", cache().peek("song"))
    }

    @Test
    fun aSaveWritesWhatWasKeptWhenItWasSavedInOrderOnceTheDiskIsFree() = runBlocking {
        val io = Gate()
        val pinned = File(dir, "kept/lookups.json")
        val answers = LookupCache(file, io, pinnedFile = pinned)
        answers.put("a", "1")
        withContext(Pinning("song")) { answers.put("pinned", "p") }
        answers.put("b", "2")
        io.held = true
        // The caller only copies what's kept: nothing is written while the disk is busy.
        answers.save()
        assertEquals(false, file.exists())
        // Found after that save, it waits for the next one.
        answers.put("c", "3")
        io.letGo()
        assertEquals(listOf("a", "b"), keys(file))
        assertEquals(listOf("pinned"), keys(pinned))

        answers.flush()
        assertEquals(listOf("a", "b", "c"), keys(file))
        val entry = JSONArray(pinned.readText()).getJSONArray(0)
        assertEquals("p", entry.getString(1))
        assertEquals(1, entry.getInt(2))
        assertEquals(listOf("song"), entry.getJSONArray(4).let { pins -> (0 until pins.length()).map(pins::getString) })
    }

    @Test
    fun asManyAsMayBeKeptAreAllKeptAndOneMoreDropsTheOldestLoose() = runBlocking {
        val cache = LookupCache(file, Dispatchers.Unconfined, maxEntries = 3)
        withContext(Pinning("song")) { cache.put("pinned", "p") }
        cache.put("a", "1")
        cache.put("b", "2")
        // Three kept, as many as may be: none goes.
        assertEquals(listOf("pinned", "a", "b"), cache.entries().map { it.first })
        cache.put("c", "3")
        // Four: the pinned one doesn't count, so three loose are still as many as may be.
        assertEquals(listOf("pinned", "a", "b", "c"), cache.entries().map { it.first })
        cache.put("d", "4")
        assertEquals(listOf("pinned", "b", "c", "d"), cache.entries().map { it.first })
    }

    /** The keys written to [file], in order. */
    private fun keys(file: File) = JSONArray(file.readText()).let { list -> (0 until list.length()).map { list.getJSONArray(it).getString(0) } }
}
