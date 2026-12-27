package com.astrovm.crosstune

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random

/** Listening for a song: the microphone, Shazam's answers, and when to ask it. Robolectric for org.json and AudioRecord. */
@RunWith(RobolectricTestRunner::class)
class SongListenerTest {

    private val fake = FakeSpotify()
    private val ids = ArrayDeque(listOf(UUID.fromString("0a1b2c3d-0000-4000-8000-00000000000a"), UUID.fromString("0a1b2c3d-0000-4000-8000-00000000000b")))
    private val shazam = Shazam(fake.client(), computeDispatcher = Dispatchers.Unconfined, newId = { ids.removeFirst().also(ids::addLast) }, now = { 0x1_0000_0005L })
    private val microphone = FakeMicrophone()
    private val listener = SongListener(microphone, shazam)

    private fun answer(body: String, code: Int = 200) {
        fake.handler = { FakeSpotify.html(it, body, code = code) }
    }

    /** Answers each of Shazam's requests in turn, after doing what it says, e.g. playing more sound meanwhile. */
    private fun answers(vararg steps: () -> String) {
        var next = 0
        fake.handler = { request ->
            if (request.url.host == "amp.shazam.com") FakeSpotify.html(request, steps[next++]()) else FakeSpotify.html(request, "", code = 404)
        }
    }

    /** How many times Shazam was asked, besides the iTunes Store asked how long what it named is. */
    private fun askedShazam() = fake.requestedUrls.count { it.startsWith("https://amp.shazam.com/") }

    /** A fake recording or answer cannot keep a test waiting after its input has ended. */
    private fun <T> waitForAnswer(block: suspend CoroutineScope.() -> T): T = runBlocking {
        withTimeout(5_000L, block)
    }

    private fun heard(samples: ShortArray = ShortArray(16_000) { (it % 50).toShort() }) = waitForAnswer { shazam.recognize(samples, samples.size) }

    @After
    fun tearDown() = ShadowAudioRecord.clearSource()

    @Test
    fun itSendsOnlyTheFingerprintToShazam() {
        answer(NO_MATCH)
        val samples = ShortArray(32_000) { (it % 70).toShort() }
        waitForAnswer { shazam.recognize(samples, 16_000) }
        assertEquals(
            "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/0A1B2C3D-0000-4000-8000-00000000000A/0a1b2c3d-0000-4000-8000-00000000000b" +
                "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3",
            fake.requestedUrls.single()
        )
        val body = JSONObject(fake.requestBodies.single())
        assertEquals("""{"altitude":300,"latitude":45,"longitude":2}""", body.getJSONObject("geolocation").toString())
        val signature = body.getJSONObject("signature")
        // Twelve seconds, what's sent once it's padded.
        assertEquals(12_000, signature.getInt("samplems"))
        // The time in milliseconds, as an unsigned 32-bit number.
        assertEquals(5L, signature.getLong("timestamp"))
        assertEquals(5L, body.getLong("timestamp"))
        assertEquals(ShazamSignature.uri(samples, 16_000), signature.getString("uri"))
        assertEquals("Europe/Paris", body.getString("timezone"))
        assertEquals(setOf("geolocation", "signature", "timestamp", "timezone"), body.keys().asSequence().toSet())
    }

    @Test
    fun aFingerprintUsesTheCurrentTimeWhenItIsSent() {
        answer(NO_MATCH)
        val before = System.currentTimeMillis()
        val samples = ShortArray(1_000) { it.toShort() }
        val current = Shazam(fake.client(), computeDispatcher = Dispatchers.Unconfined)
        assertEquals(Heard.Nothing, waitForAnswer { current.recognize(samples, samples.size) })
        val after = System.currentTimeMillis()
        val sent = JSONObject(fake.requestBodies.single()).getLong("timestamp")
        // Compare in time order even if the 32-bit stamp wraps while the request is made.
        val sentAt = before + ((sent - before) and 0xFFFFFFFFL)
        assertTrue(sentAt in before..after)
    }

    @Test
    fun itSaysWhoItIsLikeShazamsAndroidApp() {
        var request: Request? = null
        fake.handler = { request = it; FakeSpotify.html(it, NO_MATCH) }
        heard()
        assertEquals("application/json; charset=utf-8", checkNotNull(checkNotNull(request) { "Expected request to be non-null" }.body) { "Expected request.body to be non-null" }.contentType().toString())
        assertEquals("en_US", request.header("Content-Language"))
        assertTrue(checkNotNull(request.header("User-Agent")) { "Expected request.header(\"User-Agent\") to be non-null" }.startsWith("Dalvik/2.1.0 (Linux; U; Android"))
        assertEquals("POST", request.method)
    }

    @Test
    fun aMatchNamesTheSongAndItsAppleMusicId() {
        answer(MATCH)
        assertEquals(Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls", artworkUrl = "https://example.com/iris.jpg"), "1109658204", matchId = "238534"), heard())
        // Without Apple Music, or a cover, it's still the song.
        answer("""{"matches":[{"id":"1"}],"track":{"title":"Demo","subtitle":"Band","hub":{"actions":[{"type":"uri","uri":"https://example.com"},"x"]}}}""")
        assertEquals(Heard.Song(MusicMetadata("Demo", "Band"), null, matchId = "1"), heard())
        answer("""{"matches":[{"id":"1"}],"track":{"title":"Demo","images":{},"hub":{"actions":[{"type":"applemusicplay","id":""}]}}}""")
        assertEquals(Heard.Song(MusicMetadata("Demo", ""), null, matchId = "1"), heard())
        for (track in listOf("""{"title":"Demo"}""", """{"title":"Demo","subtitle":" "}""", """{"title":"Demo","subtitle":null,"images":{"coverart":null},"hub":{"actions":[{"type":"applemusicplay","id":null}]}}""")) {
            answer("""{"matches":[{"id":"1"}],"track":$track}""")
            assertEquals(track, Heard.Song(MusicMetadata("Demo", ""), null, matchId = "1"), heard())
        }
    }

    @Test
    fun theSongNamedIsAsLongAsTheRecordingShazamMatched() {
        var store: () -> String = { """{"resultCount":1,"results":[{"trackId":1109658204,"trackTimeMillis":289453}]}""" }
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "itunes.apple.com") store() else MATCH) }
        val iris = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls", artworkUrl = "https://example.com/iris.jpg", lengthMs = 289_453), "1109658204", matchId = "238534")
        assertEquals(iris, heard())
        assertEquals("https://itunes.apple.com/lookup?id=1109658204", fake.requestedUrls.last())
        // Asked once for each recording, as listening along names it again and again.
        fake.requestedUrls.clear()
        assertEquals(iris, heard())
        assertEquals(1, fake.requestedUrls.size)
        // Not known, it's still the song, and asked about again next time.
        val unknown = iris.copy(metadata = iris.metadata.copy(lengthMs = null))
        val other = Shazam(fake.client(), computeDispatcher = Dispatchers.Unconfined)
        listOf({ """{"resultCount":0,"results":[]}""" }, { """{"results":[{"trackTimeMillis":0}]}""" }, { "{}" }, { "not json" }, { throw IOException("offline") }).forEach {
            store = it
            assertEquals(unknown, waitForAnswer { other.recognize(ShortArray(16_000) { 1 }, 16_000) })
        }
        fake.handler = { request -> if (request.url.host == "itunes.apple.com") FakeSpotify.html(request, "busy", code = 503) else FakeSpotify.html(request, MATCH) }
        assertEquals(unknown, waitForAnswer { other.recognize(ShortArray(16_000) { 1 }, 16_000) })
        assertEquals(6, fake.requestedUrls.count { it.startsWith("https://itunes.apple.com/") })
        // Without Apple Music, there's nothing to ask.
        fake.requestedUrls.clear()
        answer("""{"matches":[{"id":"1"}],"track":{"title":"Demo"}}""")
        heard()
        assertEquals(1, fake.requestedUrls.size)
    }

    @Test
    fun aShorterAppleMusicEditIsNotTakenAsTheLengthOfALongerShazamMatch() {
        var shazamBody = MATCH
        var storeCode = 200
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com") {
                FakeSpotify.html(request, """{"resultCount":1,"results":[{"trackId":1109658204,"trackTimeMillis":200000}]}""", code = storeCode)
            } else {
                FakeSpotify.html(request, shazamBody)
            }
        }
        fun matched(matchId: String?, offset: Double?): Heard.Song {
            val fields = buildList {
                matchId?.let { add("\"id\":\"$it\"") }
                offset?.let { add("\"offset\":$it") }
            }.joinToString(",")
            shazamBody = """{"matches":[{$fields}],"track":{"title":"Iris","subtitle":"The Goo Goo Dolls",""" +
                """"hub":{"actions":[{"name":"apple","type":"applemusicplay","id":"1109658204"}]}}}"""
            return heard() as Heard.Song
        }
        // A normal match right near the end of the track keeps the Apple Music length.
        assertEquals(200_000L, matched("single", 197.0).metadata.lengthMs)
        assertEquals(200_000L, matched("single", 199.999).metadata.lengthMs)
        // Matched at or past Apple Music's length, that edit is shorter than Shazam's recording (Issue #722).
        assertNull(matched("exact", 200.0).metadata.lengthMs)
        assertNull(matched("extended", 250.0).metadata.lengthMs)
        // Once that matched recording is known to go past Apple Music's edit, earlier or offset-less hearings drop it too.
        assertNull(matched("extended", 40.0).metadata.lengthMs)
        assertNull(matched("extended", null).metadata.lengthMs)
        // Heard early first, then past Apple Music's length, and again early: the later hearing proves the edit too short.
        assertEquals(200_000L, matched("album", 40.0).metadata.lengthMs)
        assertNull(matched("album", 240.0).metadata.lengthMs)
        assertNull(matched("album", 40.0).metadata.lengthMs)
        // Another Shazam recording linked to the same Apple Music ID still gets that length, with no extra iTunes lookup.
        assertEquals(200_000L, matched("single", 40.0).metadata.lengthMs)
        assertEquals(1, fake.requestedUrls.count { it.startsWith("https://itunes.apple.com/") })
        // Without a match ID, an immediate offset past Apple Music's length is still dropped, and one inside is kept.
        assertNull(matched(null, 250.0).metadata.lengthMs)
        assertEquals(200_000L, matched(null, 197.0).metadata.lengthMs)
        // Even if iTunes couldn't be reached on the late hearing, that recording's furthest offset is remembered once iTunes answers.
        val other = Shazam(fake.client(), computeDispatcher = Dispatchers.Unconfined)
        storeCode = 503
        shazamBody = """{"matches":[{"id":"offline-ext","offset":250.0}],"track":{"title":"Iris","subtitle":"The Goo Goo Dolls",""" +
            """"hub":{"actions":[{"name":"apple","type":"applemusicplay","id":"1109658204"}]}}}"""
        assertNull((waitForAnswer { other.recognize(ShortArray(16_000) { 1 }, 16_000) } as Heard.Song).metadata.lengthMs)
        storeCode = 200
        shazamBody = """{"matches":[{"id":"offline-ext","offset":40.0}],"track":{"title":"Iris","subtitle":"The Goo Goo Dolls",""" +
            """"hub":{"actions":[{"name":"apple","type":"applemusicplay","id":"1109658204"}]}}}"""
        assertNull((waitForAnswer { other.recognize(ShortArray(16_000) { 1 }, 16_000) } as Heard.Song).metadata.lengthMs)
    }

    @Test
    fun theRecordingShazamMatchedIsKept() {
        fun matched(matches: String): String? {
            answer("""{"matches":$matches,"track":{"title":"Demo"}}""")
            return (heard() as Heard.Song).matchId
        }
        assertEquals("403191606", matched("""[{"id":"403191606","offset":66.8},{"id":"1","offset":30.0}]"""))
        assertEquals(null, matched("""[{"id":"","offset":12.5}]"""))
        assertEquals(null, matched("""[{"offset":12.5}]"""))
        assertEquals(null, matched("""[]"""))
    }

    @Test
    fun anUploadSpedUpIsFollowedAtItsOwnSpeed() {
        // Shazam's answers for every 10 s of a YouTube upload of "Bizarre Love Triangle" (#611): it plays
        // 3.5% faster than every release Shazam knows, so its place in the one matched gains 347 ms each time.
        val answers = checkNotNull(javaClass.getResource("/shazam/faster.jsonl")) { "Expected javaClass.getResource(\"/shazam/faster.jsonl\") to be non-null" }.readText().lines().filter { it.isNotBlank() }
        val clocks = answers.mapIndexed { index, matches ->
            answer("""{"matches":$matches,"track":{"title":"Demo"}}""")
            checkNotNull((heard() as Heard.Song).copy(startedAtMs = index * 10_000L).clock) { "Expected (heard() as Heard.Song).copy(startedAtMs = index * 10_000L).clock to be non-null" }
        }
        // Where the words are guessed to be by one hearing is where the next hears them.
        clocks.zipWithNext().forEach { (one, next) -> assertEquals(next.positionMs.toDouble(), one.positionAt(next.atMs).toDouble(), 100.0) }
        // Saying nothing of it, or not as a number, it plays as fast as the recording matched.
        for (badSpeed in listOf("fast", "Infinity", "-Infinity", "-1", "-2")) {
            answer("""{"matches":[{"id":"1","offset":12.5,"timeskew":"$badSpeed"}],"track":{"title":"Demo"}}""")
            assertEquals(1f, (heard() as Heard.Song).speed)
        }
        answer("""{"matches":[{"id":"1","offset":12.5}],"track":{"title":"Demo"}}""")
        assertEquals(1f, (heard() as Heard.Song).speed)
    }

    @Test
    fun whereInTheSongItWasHeardIsKeptOnlyWhenItMakesSense() {
        fun heardAt(matches: String): Long? {
            answer("""{"matches":$matches,"track":{"title":"Demo"}}""")
            return (heard() as Heard.Song).offsetMs
        }
        assertEquals(12_500L, heardAt("""[{"id":"1","offset":12.5}]"""))
        assertEquals(0L, heardAt("""[{"id":"1","offset":0}]"""))
        // Before the start, not a number, or not there at all: where it is isn't known.
        assertEquals(null, heardAt("""[{"id":"1","offset":-3.2}]"""))
        assertEquals(null, heardAt("""[{"id":"1","offset":"soon"}]"""))
        assertEquals(null, heardAt("""[{"id":"1","offset":"Infinity"}]"""))
        assertEquals(null, heardAt("""[{"id":"1"}]"""))
        assertEquals(null, heardAt("""["1"]"""))
        assertEquals(null, heardAt("""{}"""))
    }

    @Test
    fun aMatchWithUnusableTimingStillNamesTheSongWithoutABrokenClock() {
        val song = Heard.Song(MusicMetadata("Demo", "Band"), null, matchId = "1")
        fun match(offset: Double, skew: Double): Heard {
            answer("""{"matches":[{"id":"1","offset":$offset,"timeskew":$skew}],"track":{"title":"Demo","subtitle":"Band"}}""")
            return heard()
        }
        assertEquals(song, match(Double.MAX_VALUE, Double.MAX_VALUE))
        val offsetLimit = Long.MAX_VALUE.toDouble() / 1_000
        assertEquals(song, match(offsetLimit, Double.MAX_VALUE))
        val justBelow = Math.nextDown(offsetLimit)
        assertEquals(song.copy(offsetMs = (justBelow * 1_000).toLong(), speed = Float.MAX_VALUE), match(justBelow, Float.MAX_VALUE.toDouble()))

        for ((skew, speed) in listOf(-1.0 to 1f, -1.02 to 1f, -0.98 to 0.02f, -0.035 to 0.965f)) {
            assertEquals(song.copy(offsetMs = 12_500L, speed = speed), match(12.5, skew))
        }
    }

    @Test
    fun noMatchOrNoTitleIsNothing() {
        answer(NO_MATCH)
        assertEquals(Heard.Nothing, heard())
        for (title in listOf("\" \"", "null")) {
            answer("""{"matches":[{"id":"1"}],"track":{"title":$title,"subtitle":"Band"}}""")
            assertEquals(title, Heard.Nothing, heard())
        }
    }

    @Test
    fun whenShazamCantAnswerAnotherAppMayStill() {
        listOf(429, 500, 503, 400).forEach { code ->
            answer("", code)
            assertEquals(Heard.Failed(AppError.RECOGNITION_UNAVAILABLE), heard())
        }
        answer("<html>Oops</html>")
        assertEquals(Heard.Failed(AppError.RECOGNITION_UNAVAILABLE), heard())
    }

    @Test
    fun shazamsRealAnswerToSilenceIsNoMatchAndNotAFailure() {
        // What Shazam answered the fingerprint of a silent recording on a Samsung SM-S908E with the media volume at 0 (#1095):
        // HTTP 200 and no matches. Shazam's own app is for when it can't be reached, and it was.
        answer(checkNotNull(javaClass.getResource("/shazam/silence.json")) { "Expected javaClass.getResource(\"/shazam/silence.json\") to be non-null" }.readText())
        assertEquals(Heard.Nothing, heard())
    }

    @Test
    fun aSilentRecordingIsNoMatchWithoutAskingShazam() {
        answer("", code = 503)
        assertEquals(Heard.Nothing, heard(ShortArray(48_000)))
        // Only the part heard counts: sound further on, not yet recorded, doesn't make it a recording to send.
        assertEquals(Heard.Nothing, waitForAnswer { shazam.recognize(ShortArray(48_000).also { it[40_000] = 5 }, 30_000, keepIfOffline = true) })
        assertEquals(0, fake.requestedUrls.size)
        // One sample of sound is enough to ask.
        assertEquals(Heard.Failed(AppError.RECOGNITION_UNAVAILABLE), heard(ShortArray(48_000).also { it[47_999] = 1 }))
        assertEquals(1, askedShazam())
    }

    @Test
    fun aListenThatHearsOnlySilenceIsNothingAndAsksShazamNothing() {
        // The phone's own sound at volume 0, or a muted microphone, is zeros for the whole listen.
        answer("", code = 429)
        repeat(4) { microphone.playSecond(0) ; microphone.playSecond(0); microphone.playSecond(0) }
        assertEquals(Heard.Nothing, waitForAnswer { listener.listen() })
        assertEquals(0, fake.requestedUrls.size)
        assertTrue(microphone.closed)
        // Sound that comes in after the silence is asked about, with all of it.
        val later = FakeMicrophone().apply { repeat(3) { playSecond(0) }; play(3.0) }
        answer(MATCH)
        assertTrue(waitForAnswer { SongListener(later, shazam).listen() } is Heard.Song)
        assertEquals(1, askedShazam())
    }

    @Test
    fun aShazamThatCantBeReachedIsNotedWithItsStatus() {
        TimingLog.clear()
        answer("", code = 429)
        assertEquals(Heard.Failed(AppError.RECOGNITION_UNAVAILABLE), heard())
        assertTrue(TimingLog.lastMinute(), "shazam answered 429" in TimingLog.lastMinute())
    }

    @Test
    fun offlineItsTheNetwork() {
        fake.handler = { throw IOException("offline") }
        assertEquals(Heard.Failed(AppError.NETWORK), heard())
        fake.handler = FakeSpotify::brokenBody
        assertEquals(Heard.Failed(AppError.NETWORK), heard())
    }

    @Test
    fun itAsksEveryThreeSecondsAndStopsAtTheFirstMatch() {
        microphone.play(3.0)
        // Shazam's first answer comes after three more seconds of sound.
        answers({ microphone.play(3.0); NO_MATCH }, { microphone.play(3.0); MATCH })
        val heard = waitForAnswer { listener.listen() }
        assertEquals("Iris", (heard as Heard.Song).metadata.title)
        assertEquals(2, askedShazam())
        // It stopped listening, even though there's more to hear.
        assertTrue(microphone.closed)
    }

    @Test
    fun aMicrophoneStillOpeningIsNotMistakenForOneThatEnded() = waitForAnswer {
        microphone.play(3.0)
        answer(MATCH)
        val canOpen = CountDownLatch(1)
        val delayed = Microphone {
            check(canOpen.await(5, TimeUnit.SECONDS)) { "The test did not release the microphone" }
            microphone.open()
        }
        val hearing = async(start = CoroutineStart.UNDISPATCHED) { SongListener(delayed, shazam).listen() }
        canOpen.countDown()

        assertEquals("Iris", (hearing.await() as Heard.Song).metadata.title)
        assertEquals(1, askedShazam())
        assertTrue(microphone.closed)
    }


    @Test
    fun afterTwelveSecondsWithoutAMatchItsNothing() {
        microphone.play(3.0)
        fake.handler = { microphone.play(3.0); FakeSpotify.html(it, NO_MATCH) }
        assertEquals(Heard.Nothing, waitForAnswer { listener.listen() })
        // At 3, 6, 9 and 12 seconds.
        assertEquals(4, fake.requestedUrls.size)
        assertTrue(microphone.closed)
    }

    @Test(timeout = 12_000)
    fun theLastMicrophoneReadFitsTheRemainingRecordingSpace() {
        val reads = mutableListOf<Pair<Int, Int>>()
        var closed = false
        val source = Microphone {
            object : Recording {
                override fun read(buffer: ShortArray, offset: Int, count: Int): Int {
                    val remaining = buffer.size - offset
                    assertTrue("Read $count samples into $remaining remaining slots", count in 1..remaining)
                    reads += offset to count
                    val given = if (offset == 0) count - 1 else count
                    for (i in offset until offset + given) buffer[i] = (i % 200).toShort()
                    return given
                }

                override fun close() { closed = true }
            }
        }
        answer(NO_MATCH)

        assertEquals(Heard.Nothing, waitForAnswer { SongListener(source, shazam, Dispatchers.Unconfined).listen() })

        assertEquals(ShazamSignature.SAMPLES - 1 to 1, reads.last())
        assertTrue(closed)
    }

    @Test(timeout = 12_000)
    fun whenTheMicrophoneStopsWhatsLeftIsTriedOnce() {
        microphone.play(3.0)
        answers({ microphone.play(1.0); microphone.end(); NO_MATCH }, { NO_MATCH })
        assertEquals(Heard.Nothing, waitForAnswer { listener.listen() })
        assertEquals(2, fake.requestedUrls.size)

        // Or matches with it.
        val short = FakeMicrophone().apply { play(1.0); end() }
        answer(MATCH)
        assertTrue(waitForAnswer { SongListener(short, shazam).listen() } is Heard.Song)
    }

    @Test
    fun theSoundHeardStartsOnceTheMicrophoneOpensWhichCanTakeAMoment() {
        val before = SystemClock.elapsedRealtime()
        microphone.play(3.0)
        answer(MATCH)
        // As when the sound music apps play is asked of Android.
        val slow = Microphone {
            ShadowSystemClock.advanceBy(Duration.ofMillis(1_500))
            microphone.open()
        }
        val heard = waitForAnswer { SongListener(slow, shazam).listen() }
        assertEquals(before + 1_500, (heard as Heard.Song).startedAtMs)
    }

    @Test
    fun itCanListenAgainAfterASong() {
        answer(MATCH)
        microphone.play(3.0)
        assertTrue(waitForAnswer { listener.listen() } is Heard.Song)
        microphone.play(3.0)
        assertTrue(waitForAnswer { listener.listen() } is Heard.Song)
        assertEquals(2, askedShazam())
    }

    @Test
    fun aFailureStopsListeningRightAway() {
        microphone.play(3.0)
        answer("", code = 429)
        assertEquals(Heard.Failed(AppError.RECOGNITION_UNAVAILABLE), waitForAnswer { listener.listen() })
        assertEquals(1, fake.requestedUrls.size)
        assertTrue(microphone.closed)
    }

    @Test
    fun theNetworkFailingForAMomentIsAskedAgainWithMore() {
        microphone.play(3.0)
        answers({ microphone.play(3.0); throw java.io.IOException("timed out") }, { MATCH }, { NO_MATCH })
        assertTrue(waitForAnswer { listener.listen() } is Heard.Song)
        assertEquals(2, askedShazam())
        // Failing twice in a row, it stops listening, and keeps what it heard to ask about later.
        microphone.play(3.0)
        fake.handler = { microphone.play(3.0); throw java.io.IOException("offline") }
        fake.requestedUrls.clear()
        var clock = 400_000L
        val unsent = waitForAnswer { SongListener(microphone, shazam, clock = { clock }).listen() } as Heard.Unsent
        assertEquals(2, fake.requestedUrls.size)
        // Asked a minute later, it's the sound heard then, from when it was.
        clock += 60_000
        answer(MATCH)
        val later = waitForAnswer { unsent.send() } as Heard.Song
        assertEquals(400_000L, later.startedAtMs)
        assertEquals(3, askedShazam())
        // Or once, with no more sound to ask again with.
        microphone.play(3.0)
        fake.handler = { microphone.end(); throw java.io.IOException("offline") }
        assertTrue(waitForAnswer { listener.listen() } is Heard.Unsent)
    }

    @Test
    fun goingBackOnlineSendsTheHeldFingerprintWithoutMakingItAgain() = waitForAnswer {
        val computes = AtomicInteger()
        val counting = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                computes.incrementAndGet()
                Dispatchers.Default.dispatch(context, block)
            }
        }
        var time = 1_000L
        var id = 0L
        val naming = Shazam(fake.client(), computeDispatcher = counting, now = { time }, newId = { UUID(0, ++id) })
        microphone.play(3.0)
        fake.handler = { microphone.end(); throw IOException("offline") }
        val held = SongListener(microphone, naming).listen() as Heard.Unsent
        assertEquals(1, computes.get())
        val first = JSONObject(fake.requestBodies.single()).getJSONObject("signature")
        val firstUrl = fake.requestedUrls.single()

        time += 60_000
        answer(MATCH)
        assertTrue(held.send() is Heard.Song)
        assertEquals(1, computes.get())
        val resent = JSONObject(fake.requestBodies[1]).getJSONObject("signature")
        assertEquals(first.getString("uri"), resent.getString("uri"))
        assertEquals(time, resent.getLong("timestamp"))
        assertFalse(firstUrl == fake.requestedUrls[1])
    }

    @Test
    fun aMicrophoneThatDoesntWorkSendsNothing() {
        assertEquals(Heard.Failed(AppError.MICROPHONE), waitForAnswer { SongListener(FakeMicrophone(works = false), shazam).listen() })
        // One that gives no sound at all.
        microphone.end()
        assertEquals(Heard.Failed(AppError.MICROPHONE), waitForAnswer { listener.listen() })
        assertTrue(microphone.closed)
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun stoppingStopsTheMicrophone() = waitForAnswer {
        val opened = CompletableDeferred<Unit>()
        val source = Microphone { microphone.open().also { opened.complete(Unit) } }
        val listening = launch(Dispatchers.Default) { SongListener(source, shazam).listen() }
        try {
            opened.await()
        } finally {
            listening.cancelAndJoin()
        }
        assertTrue(microphone.closed)
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun stoppingWhileTheMicrophoneOpensStillClosesIt() = waitForAnswer {
        val opening = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val slow = Microphone {
            opening.countDown()
            check(stopped.await(5, TimeUnit.SECONDS)) { "The test did not release the microphone" }
            microphone.open()
        }
        val listening = launch(Dispatchers.Default) { SongListener(slow, shazam).listen() }
        try {
            assertTrue("The microphone started opening", opening.await(5, TimeUnit.SECONDS))
            listening.cancel()
        } finally {
            stopped.countDown()
        }
        listening.join()
        assertTrue(microphone.closed)
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun thePhonesMicrophoneRecordsSixteenKilohertzMono() {
        var made: AudioRecord? = null
        var empty = false
        ShadowAudioRecord.setSourceProvider { record ->
            made = record
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int {
                    if (empty) return 0
                    audioData.fill(7, offsetInShorts, offsetInShorts + sizeInShorts)
                    return sizeInShorts
                }
            }
        }
        val recording = AudioRecordMicrophone().open()
        assertNotNull(recording)
        val buffer = ShortArray(10)
        assertEquals(4, checkNotNull(recording) { "Expected recording to be non-null" }.read(buffer, 2, 4))
        assertArrayEquals(shortArrayOf(0, 0, 7, 7, 7, 7, 0, 0, 0, 0), buffer)
        assertEquals(16_000, checkNotNull(made) { "Expected made to be non-null" }.sampleRate)
        assertEquals(AudioFormat.CHANNEL_IN_MONO, made.channelConfiguration)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, made.audioFormat)
        assertEquals(MediaRecorder.AudioSource.MIC, made.audioSource)
        assertEquals(AudioRecord.RECORDSTATE_RECORDING, made.recordingState)
        // One second of 16-bit mono sound, even if Android asks for a smaller buffer.
        assertTrue(ReflectionHelpers.getField<Int>(made, "mNativeBufferSizeInBytes") >= 32_000)
        empty = true
        assertEquals(0, recording.read(buffer, 2, 4))
        recording.close()
        assertEquals(AudioRecord.STATE_UNINITIALIZED, made.state)
    }

    @Test
    fun withoutAMicrophoneThereIsNoRecording() {
        assertNull(AudioRecordMicrophone { throw IllegalArgumentException("no microphone") }.open())
        assertNull(AudioRecordMicrophone { throw UnsupportedOperationException("no permission") }.open())
    }

    @Test
    fun closingTheMicrophoneStopsRecordingBeforeItReleasesAndroidsHandle() {
        val events = mutableListOf<String>()
        for (stopFails in listOf(false, true)) {
            events.clear()
            var releasing = false
            val recorder = object : AudioRecord(MediaRecorder.AudioSource.MIC, 16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32_000) {
                override fun stop() {
                    if (!releasing) {
                        events += "stop"
                        if (stopFails) throw IllegalStateException("The microphone has stopped")
                    }
                    super.stop()
                }

                override fun release() {
                    events += "release"
                    releasing = true
                    super.release()
                }
            }
            val recording = checkNotNull(AudioRecordMicrophone { recorder }.open())
            if (stopFails) assertThrows(IllegalStateException::class.java) { recording.close() } else recording.close()
            assertEquals(listOf("stop", "release"), events)
            assertEquals(AudioRecord.STATE_UNINITIALIZED, recorder.state)
        }
    }

    @Test
    fun aMicrophoneMadeButNotReadyIsReleasedAndNoRecording() {
        var released = false
        val unready = AudioRecordMicrophone {
            object : AudioRecord(MediaRecorder.AudioSource.MIC, 16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32_000) {
                override fun getState() = AudioRecord.STATE_UNINITIALIZED
                override fun release() {
                    super.release()
                    released = true
                }
            }
        }
        assertNull(unready.open())
        assertTrue(released)
    }

    @Test
    fun whereTheSongIsIsKnownOnlyWhenBothWhereAndWhenHeardAre() {
        val metadata = MusicMetadata("Iris", "The Goo Goo Dolls")
        assertEquals(PlaybackClock(42_000, 400_000), Heard.Song(metadata, null, 42_000, 400_000).clock)
        assertEquals(PlaybackClock(42_000, 400_000, 1.2f), Heard.Song(metadata, null, 42_000, 400_000, speed = 1.2f).clock)
        assertNull(Heard.Song(metadata, null, offsetMs = 42_000).clock)
        assertNull(Heard.Song(metadata, null, startedAtMs = 400_000).clock)
        assertNull(Heard.Song(metadata, null).clock)
    }

    @Test
    fun aMicrophoneThatFailsWhileRecordingIsAMicrophoneError() {
        // A driver can fail before it has heard anything, or after giving the start of a sound.
        answer(MATCH)
        for (successfulReads in 0..1) {
            var remaining = successfulReads
            ShadowAudioRecord.setSourceProvider {
                object : ShadowAudioRecord.AudioRecordSource {
                    override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int {
                        if (remaining-- <= 0) return AudioRecord.ERROR_INVALID_OPERATION
                        audioData.fill(7, offsetInShorts, offsetInShorts + sizeInShorts)
                        return sizeInShorts
                    }
                }
            }
            assertEquals(Heard.Failed(AppError.MICROPHONE), waitForAnswer { SongListener(AudioRecordMicrophone(), shazam).listen() })
            assertTrue(fake.requestedUrls.isEmpty())
        }
    }

    @Test
    fun aMicrophoneThatWontStartIsReleasedAndNoRecording() {
        var made: AudioRecord? = null
        val busy = AudioRecordMicrophone {
            object : AudioRecord(MediaRecorder.AudioSource.MIC, 16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32_000) {
                // Another app holding the microphone.
                override fun startRecording() = throw IllegalStateException("busy")
            }.also { made = it }
        }
        assertNull(busy.open())
        assertEquals(AudioRecord.STATE_UNINITIALIZED, checkNotNull(made) { "Expected made to be non-null" }.state)
    }

    @Test
    fun aSongPlayingOnThePhoneIsNamedWithoutListening() {
        val playing = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null, 42_000, 400_000)
        val phone = FakePlayback().apply { onThePhone = playing }
        val ears = SongHearing { Heard.Failed(AppError.MICROPHONE) }
        assertEquals(playing, waitForAnswer { PlayingFirst(phone, ears).listen() })
        // Nothing playing on the phone, it listens.
        phone.onThePhone = null
        assertEquals(Heard.Failed(AppError.MICROPHONE), waitForAnswer { PlayingFirst(phone, ears).listen() })
        // Hearing that only has one way to listen hears what's playing that way too.
        assertEquals(Heard.Failed(AppError.MICROPHONE), waitForAnswer { ears.listenToPlaying() })
    }

    @Test
    fun aVideoPlayingOnThePhoneIsTimedByEarAndNamedByItsAppWhenNothingsHeard() {
        // Its app names it, but can't say where in the song it is.
        val video = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null)
        val phone = FakePlayback().apply { onThePhone = video }
        val heard = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null, 12_000, 400_000)
        assertEquals(heard, waitForAnswer { PlayingFirst(phone, SongHearing { heard }).listen() })
        // Nothing heard, as through headphones, the app's name still does.
        assertEquals(video, waitForAnswer { PlayingFirst(phone, SongHearing { Heard.Nothing }).listen() })
        assertEquals(video, waitForAnswer { PlayingFirst(phone, SongHearing { Heard.Failed(AppError.NETWORK) }).listen() })
    }

    /**
     * Plays [sound], 8-bit at [rateHz], from when the clock is at 0: each read is the last
     * [OutputMixTap.SAMPLES] played, as Android's tap gives them, or [size] of them.
     */
    private class PlayingTap(private val sound: ByteArray, override val rateHz: Int = 48_000, private val clock: () -> Long) : SoundTap {
        var size = OutputMixTap.SAMPLES
        var closed = false

        /** Reads so far. A listen reads about once each wait. Far past that, it's stuck reading without waiting. */
        private var reads = 0

        override fun read(into: ByteArray): Int {
            check(++reads <= 20_000) { "the listen did not finish" }
            val end = (clock() * rateHz / 1000).toInt()
            for (index in 0 until size) into[index] = sound.getOrElse(end - size + index) { 128.toByte() }
            return size
        }

        override fun close() {
            closed = true
        }
    }

    private var clock = 0L

    /** Waits in the current listen. A real probe gives up after 400. Far past that, the listen is stuck. */
    private var waits = 0

    private fun waitFor(every: Long) {
        clock += every
        waits += 1
        check(waits <= 4_000) { "the listen did not finish" }
    }

    private fun played(tap: SoundTap?, every: Long = PlayedSound.POLL_MS): PlayedSound {
        waits = 0
        return PlayedSound({ tap }, now = { clock }, sleep = { waitFor(every) })
    }

    /** All [recording] gives, [count] samples asked for at a time, until it gives no more or [max]. */
    private fun all(recording: Recording, count: Int = 1_600, max: Int = 32_000): ShortArray {
        val out = ShortArray(max)
        var got = 0
        while (got < max) {
            val read = recording.read(out, got, minOf(count, max - got))
            if (read <= 0) break
            got += read
        }
        return out.copyOf(got)
    }

    private fun music(seconds: Int, rateHz: Int = 48_000) = Random(7).let { random -> ByteArray(seconds * rateHz) { (random.nextInt(40, 216)).toByte() } }

    @Test
    fun shortSoundsDoNotMakeThePhoneShareItsSound() {
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("short-sounds", Context.MODE_PRIVATE)
        for (durationMs in listOf(10, 100, 300)) {
            preferences.edit().clear().commit()
            clock = 0
            val sound = ByteArray(48_000 * 3) { 128.toByte() }
            music(1).copyInto(sound, 48_000 / 2, 0, durationMs * 48)
            val tap = PlayingTap(sound) { clock }
            waits = 0
            val played = PlayedSound({ tap }, preferences, now = { clock }, sleep = { waitFor(PlayedSound.POLL_MS) })
            assertEquals("$durationMs ms blip", 0, checkNotNull(played.open()) { "Expected played.open() to be non-null" }.use { it.read(ShortArray(1), 0, 1) })
            assertFalse("$durationMs ms blip was saved as shared sound", preferences.getBoolean(PlayedSound.KEY_SHARES, false))
        }
    }

    /** What [PlayedSound] gives for a phone that plays [sound] from the start, and whether it then keeps that the phone shares its sound. */
    private fun heardAndShared(name: String, sound: ByteArray, max: Int): Pair<ShortArray, Boolean> {
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences(name, Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        clock = 0
        val tap = PlayingTap(sound) { clock }
        waits = 0
        val played = PlayedSound({ tap }, preferences, now = { clock }, sleep = { waitFor(PlayedSound.POLL_MS) })
        val heard = checkNotNull(played.open()) { "Expected played.open() to be non-null" }.use { all(it, max = max) }
        return heard to preferences.getBoolean(PlayedSound.KEY_SHARES, false)
    }

    @Test
    fun clicksTypedAtAKeyboardsPaceDoNotAddUpToSound() {
        // 50 ms clicks, 200 ms apart, for the whole probe.
        val sound = ByteArray(48_000 * 3) { 128.toByte() }
        for (click in 0 until 15) music(1).copyInto(sound, 4_800 + click * 9_600, 0, 2_400)
        val (heard, shared) = heardAndShared("clicks", sound, 16_000)
        assertEquals(0, heard.size)
        assertFalse(shared)
    }

    @Test
    fun soundThatBreaksOffForMoreThanARestIsNotOneSound() {
        // 600 ms of sound, 100 ms of quiet, again and again: never a second of it in one go.
        val sound = ByteArray(48_000 * 3) { 128.toByte() }
        for (burst in 0 until 4) music(1).copyInto(sound, burst * 33_600, 0, 28_800)
        val (heard, shared) = heardAndShared("bursts", sound, 16_000)
        assertEquals(0, heard.size)
        assertFalse(shared)
    }

    @Test
    fun musicWithRestsInItIsOneSoundAndMarksThePhoneAsSharingItsSound() {
        // 30 ms of quiet every 400 ms.
        val sound = music(3)
        for (rest in 0 until 7) sound.fill(128.toByte(), rest * 19_200 + 9_600, rest * 19_200 + 11_040)
        val (heard, shared) = heardAndShared("rests", sound, 16_000)
        assertEquals(16_000, heard.size)
        assertTrue(shared)
    }

    @Test
    fun musicThatStartsJustBeforeTheProbeGivesUpStillCounts() {
        // 1.9 s of silence, 100 ms before it would have given up.
        val sound = ByteArray(91_200) { 128.toByte() } + music(3)
        val (heard, shared) = heardAndShared("late", sound, 40_000)
        assertEquals(40_000, heard.size)
        assertTrue(heard.copyOfRange(0, 30_000).all { it == 0.toShort() })
        assertTrue(heard.copyOfRange(31_000, 40_000).any { it != 0.toShort() })
        assertTrue(shared)
    }

    /**
     * Hands [samples] out in reads of [size], then silence. At 1 kHz a read of [size] is [size] ms
     * on the clock, so each read is all new and a sample is a millisecond.
     */
    private class SampleTap(private val samples: ByteArray, private val size: Int) : SoundTap {
        override val rateHz = 1_000
        private var at = 0

        override fun read(into: ByteArray): Int {
            for (index in 0 until size) into[index] = samples.getOrElse(at + index) { 128.toByte() }
            at += size
            return size
        }

        override fun close() = Unit
    }

    /** How much the first read gives, and whether that listen marked the phone as sharing its sound. */
    private fun probed(name: String, samples: ByteArray, size: Int = 100): Pair<Int, Boolean> {
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences(name, Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        clock = 0
        waits = 0
        val played = PlayedSound({ SampleTap(samples, size) }, preferences, now = { clock }, sleep = { waitFor(size.toLong()) })
        val got = checkNotNull(played.open()) { "Expected played.open() to be non-null" }.use { it.read(ShortArray(8), 0, 8) }
        return got to preferences.getBoolean(PlayedSound.KEY_SHARES, false)
    }

    private fun tone(count: Int) = ByteArray(count) { 200.toByte() }

    private fun hush(count: Int) = ByteArray(count) { 128.toByte() }

    @Test
    fun soundThatHoldsForASecondMarksThePhoneAsSharingItsSound() {
        // The first read played before listening started, so it does not count.
        val (got, shared) = probed("holds", hush(100) + tone(1_000))
        assertEquals(8, got)
        assertTrue(shared)
    }

    @Test
    fun soundOneSampleShortOfASecondDoesNotMarkThePhoneAsSharingItsSound() {
        val (got, shared) = probed("short-by-one", hush(100) + tone(999))
        assertEquals(0, got)
        assertFalse(shared)
    }

    @Test
    fun quietBeforeTheSoundDoesNotCountTowardsItHoldingOn() {
        // One quiet sample, then one sample short of a second. That quiet is not part of the sound.
        val (got, shared) = probed("quiet-before", hush(100) + hush(1) + tone(999))
        assertEquals(0, got)
        assertFalse(shared)
    }

    @Test
    fun aRestOfSixtyMillisecondsKeepsTheSoundAsOne() {
        val (got, shared) = probed("rest-60", hush(100) + tone(500) + hush(60) + tone(500))
        assertEquals(8, got)
        assertTrue(shared)
    }

    @Test
    fun aRestOneSampleLongerThanSixtyMillisecondsBreaksTheSound() {
        val (got, shared) = probed("rest-61", hush(100) + tone(500) + hush(61) + tone(500))
        assertEquals(0, got)
        assertFalse(shared)
    }

    @Test
    fun theProbeGivesUpAsTheTwoSecondsEnd() {
        // One read every 5 ms fills the 2 s. Sound in the next read is too late.
        val reads = (PlayedSound.SILENT_MS / PlayedSound.POLL_MS).toInt()
        val (got, shared) = probed("give-up", hush(reads * 100) + tone(1_000))
        assertEquals(0, got)
        assertFalse(shared)
    }

    @Test
    fun anOldSharingDecisionDoesNotSkipTheNewProbe() {
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("old-sharing", Context.MODE_PRIVATE)
        preferences.edit().clear().putBoolean("sound_shared", true).commit()
        clock = 0
        val tap = PlayingTap(ByteArray(48_000 * 3) { 128.toByte() }) { clock }
        waits = 0
        val played = PlayedSound({ tap }, preferences, now = { clock }, sleep = { waitFor(PlayedSound.POLL_MS) })
        assertEquals(0, checkNotNull(played.open()) { "Expected played.open() to be non-null" }.use { it.read(ShortArray(1), 0, 1) })
    }

    @Test
    fun thePhonesOwnSoundIsHeardWhole() {
        val sound = music(3)
        clock = 100
        val tap = PlayingTap(sound) { clock }
        val heard = checkNotNull(played(tap).open()) { "Expected played(tap).open() to be non-null" }.use { all(it, max = 16_000) }
        // From where listening started on, every sample, at 16 kHz: each the three it's made of.
        val start = 100 * 48
        assertEquals(16_000, heard.size)
        heard.forEachIndexed { index, sample ->
            val three = (0 until 3).map { (sound[start + index * 3 + it].toInt() and 0xFF) - 128 }
            assertEquals((three.average() * 256).toInt().toShort(), sample)
        }
        assertTrue(tap.closed)
    }

    /** The 16 kHz sound [sound] makes from when the clock was at [startMs], [count] samples of it. */
    private fun sixteenKilohertz(sound: ByteArray, startMs: Long, count: Int) = (0 until count).map { index ->
        val three = (0 until 3).map { (sound[(startMs * 48).toInt() + index * 3 + it].toInt() and 0xFF) - 128 }
        (three.average() * 256).toInt().toShort()
    }

    @Test
    fun aTapThatGivesNothingForAMomentIsReadAgainUntilItDoes() {
        val sound = music(3)
        clock = 100
        val inner = PlayingTap(sound) { clock }
        var empty = 3
        var polls = 0
        val flaky = object : SoundTap by inner {
            override fun read(into: ByteArray): Int {
                check(++polls <= 500) { "The listener kept polling without making progress" }
                return if (empty-- > 0) 0 else inner.read(into)
            }
        }
        val heard = checkNotNull(played(flaky).open()) { "Expected played(flaky).open() to be non-null" }.use { all(it, max = 1_600) }
        assertEquals(1_600, heard.size)
        assertTrue(heard.any { it != 0.toShort() })
    }

    @Test(timeout = 10_000)
    fun theDefaultSoundTapWaitsBetweenPollsAndReadsHowFarAndroidsClockMoved() {
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("default-sound-tap", Context.MODE_PRIVATE)
        preferences.edit().putBoolean(PlayedSound.KEY_SHARES, true).commit()
        var polls = 0
        val tap = object : SoundTap {
            override val rateHz = 16_000
            override fun read(into: ByteArray): Int {
                ShadowSystemClock.advanceBy(Duration.ofMillis(5))
                return when (++polls) {
                    in 1..80 -> 0
                    81 -> 99.also { into.fill(128.toByte(), toIndex = it) }
                    82 -> 100.also { into.fill(140.toByte(), toIndex = it) }
                    else -> error("The sound tap did not return the newly arrived samples")
                }
            }
            override fun close() = Unit
        }
        val before = Instant.now()
        val heard = ShortArray(100)
        checkNotNull(PlayedSound({ tap }, preferences).open()).use {
            assertEquals(80, it.read(heard, 0, heard.size))
        }
        assertArrayEquals(ShortArray(100) { if (it < 80) (12 * 256).toShort() else 0 }, heard)
        // There must have been real waits, not just repeated reads in a tight loop.
        assertTrue(Duration.between(before, Instant.now()).toMillis() >= 350)
    }

    @Test
    fun soundIsHeardWholeEvenWhenTheClockSaysLessTimePassedThanDid() {
        val sound = music(3)
        clock = 100
        val tap = PlayingTap(sound) { clock }
        // A clock that's behind: the reads overlap by more than it says, so where they match is looked for.
        waits = 0
        val heard = checkNotNull(PlayedSound({ tap }, now = { 0L }, sleep = { waitFor(1) }).open()) { "Expected PlayedSound({ tap }, now = { 0L }, sleep = { waitFor(1) }).open() to be non-null" }.use { all(it, max = 3_200) }
        assertEquals(3_200, heard.size)
        assertEquals(sixteenKilohertz(sound, 100, 3_200), heard.toList())
    }

    @Test
    fun soundIsAlsoHeardWholeWhenTheClockRunsAheadOfTheTap() {
        val sound = music(3)
        val start = 100L
        clock = start
        val tap = PlayingTap(sound) { clock }
        waits = 0
        val played = PlayedSound({ tap }, now = { start + (clock - start) * 2 }, sleep = { waitFor(5) })
        val heard = checkNotNull(played.open()).use { all(it, max = 3_200) }
        assertEquals(sixteenKilohertz(sound, start, 3_200), heard.toList())
    }

    @Test
    fun quietOrDifferentSizeWindowsUseTheClockInsteadOfGuessingAtAnOverlap() {
        val random = Random(4)
        fun quiet() = ByteArray(64) { if (random.nextBoolean()) 127 else 129.toByte() }
        val middle = quiet()
        val loud = ByteArray(64) { (140 + it).toByte() }
        val pairs = listOf(
            (quiet() + middle) to (middle + loud),
            (loud + middle) to (middle + quiet()),
            (loud + middle) to (middle + loud + loud)
        )
        for ((before, next) in pairs) {
            // At 16 kHz, 5 ms is 80 new samples. The two quiet overlaps would suggest only 64.
            assertEquals(next.takeLast(80).map(::pcm16), heardWindows(before, next))
        }
    }

    @Test
    fun aMomentThatGivesNoSamplesDoesNotInsertSilenceBeforeTheNextWindow() {
        val before = ByteArray(160) { (175 + it % 21).toByte() }
        val next = ByteArray(160) { (141 + it % 33).toByte() }
        // Two polls, 10 ms, have passed. The last window covers all 160 samples made in that time.
        assertEquals(next.map(::pcm16), heardWindows(before, ByteArray(0), next))
    }

    @Test
    fun anUnchangedSoundWindowIsNotHeardTwice() {
        val before = ByteArray(160) { (28 + it).toByte() }
        val next = ByteArray(160) { (240 - it % 49).toByte() }
        // At five milliseconds the clock is halfway between no new samples and a whole new window.
        assertEquals(next.map(::pcm16), heardWindows(before, before, next))
    }

    private fun heardWindows(vararg blocks: ByteArray): List<Short> {
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("window-shifts", Context.MODE_PRIVATE)
        preferences.edit().clear().putBoolean(PlayedSound.KEY_SHARES, true).commit()
        val windows = ArrayDeque(blocks.toList())
        val tap = object : SoundTap {
            override val rateHz = 16_000
            override fun read(into: ByteArray): Int {
                val window = windows.removeFirst()
                window.copyInto(into)
                return window.size
            }
            override fun close() = Unit
        }
        val played = PlayedSound({ tap }, preferences, sleep = { ShadowSystemClock.advanceBy(Duration.ofMillis(it)) })
        val buffer = ShortArray(256)
        val read = checkNotNull(played.open()).use { it.read(buffer, 0, buffer.size) }
        return buffer.take(read)
    }

    private fun pcm16(sample: Byte) = (((sample.toInt() and 0xFF) - 128) * 256).toShort()

    @Test
    fun stoppingAlsoInterruptsTheWaitForThePhonesOwnSound() {
        val silent = object : SoundTap {
            override val rateHz = 48_000
            override fun read(into: ByteArray) = 0
            override fun close() = Unit
        }
        checkNotNull(PlayedSound({ silent }).open()).use { recording ->
            Thread.currentThread().interrupt()
            try {
                assertThrows(InterruptedException::class.java) { recording.read(ShortArray(8), 0, 8) }
            } finally {
                Thread.interrupted()
            }
        }
    }

    @Test
    fun soundMissedBetweenReadsFarApartIsSilenceSoWhatsHeardStaysInTime() {
        val sound = music(3)
        clock = 100
        // Reads 40 ms apart don't overlap; what played between them is lost.
        val heard = checkNotNull(played(PlayingTap(sound) { clock }, every = 40).open()) { "Expected played(PlayingTap(sound) { clock }, every = 40).open() to be non-null" }.use { all(it, max = 16_000) }
        assertEquals(16_000, heard.size)
        // Each 40 ms is 640 samples: the last 21 ms heard, the rest silence before it.
        assertTrue(heard.copyOfRange(0, 297).all { it == 0.toShort() })
        assertTrue(heard.copyOfRange(300, 640).all { it != 0.toShort() } || heard.copyOfRange(300, 640).count { it == 0.toShort() } < 10)
    }

    @Test
    fun aPhonesSoundAt44KhzIsHeardAt16() {
        clock = 0
        val heard = checkNotNull(played(PlayingTap(music(2, 44_100), rateHz = 44_100) { clock }).open()) { "Expected played(PlayingTap(music(2, 44_100), rateHz = 44_100) { clock }).open() to be non-null" }.use { all(it, max = 16_000) }
        assertEquals(16_000, heard.size)
        assertTrue(heard.count { it == 0.toShort() } < 300)
    }

    @Test
    fun aQuietStartIsHeardWhileTheMusicComesInButOnlySilenceIsAPhoneThatWontShareItsSound() {
        // A second of silence, then music: the silence is heard as such, in time.
        val sound = ByteArray(48_000) { 128.toByte() } + music(2)
        clock = 0
        val tap = PlayingTap(sound) { clock }
        val heard = checkNotNull(played(tap).open()) { "Expected played(tap).open() to be non-null" }.use { all(it, max = 24_000) }
        assertEquals(24_000, heard.size)
        assertTrue(heard.copyOfRange(0, 15_900).all { it == 0.toShort() })
        assertTrue(heard.copyOfRange(16_100, 24_000).any { it != 0.toShort() })
        // Only silence for a while, there's nothing to hear it with, and the microphone listens instead.
        clock = 0
        val silent = PlayingTap(ByteArray(48_000 * 5) { 128.toByte() }) { clock }
        assertEquals(Heard.Failed(AppError.MICROPHONE), waitForAnswer { SongListener(played(silent), shazam).listen() })
        assertTrue(silent.closed)
        // Off by one from silence, as some phones' silence is, is silence too.
        clock = 0
        val hiss = PlayingTap(ByteArray(48_000 * 5) { if (it % 2 == 0) 127.toByte() else 129.toByte() }) { clock }
        assertEquals(Heard.Failed(AppError.MICROPHONE), waitForAnswer { SongListener(played(hiss), shazam).listen() })
        // Without the tap there's nothing to open.
        assertNull(played(null).open())
    }

    @Test
    fun aPhoneThatHasSharedItsSoundIsntCountedOutByAQuietStart() {
        // A phone that shared its sound once does again, so a video's silent start isn't heard by the microphone.
        clock = 0
        val taps = ArrayDeque(listOf(PlayingTap(music(2)) { clock }, PlayingTap(ByteArray(48_000 * 5) { 128.toByte() }) { clock }))
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("played", Context.MODE_PRIVATE)
        fun sound(): PlayedSound {
            waits = 0
            return PlayedSound({ taps.removeFirst() }, preferences, now = { clock }, sleep = { waitFor(PlayedSound.POLL_MS) })
        }
        assertTrue(checkNotNull(sound().open()) { "Expected sound().open() to be non-null" }.use { all(it, max = 8_000) }.any { it != 0.toShort() })
        // Even after Crosstune starts again.
        clock = 0
        val quiet = checkNotNull(sound().open()) { "Expected sound().open() to be non-null" }.use { all(it, max = 48_000) }
        assertTrue(quiet.isNotEmpty() && quiet.all { it == 0.toShort() })
    }

    @Test
    fun readsThatShrinkAreTakenByTheClock() {
        val sound = music(2)
        clock = 100
        val tap = PlayingTap(sound) { clock }
        val heard = checkNotNull(played(tap).open()) { "Expected played(tap).open() to be non-null" }.use { recording ->
            all(recording, max = 1_600).also { tap.size = 512 } + all(recording, max = 1_600)
        }
        assertEquals(3_200, heard.size)
    }

    @Test
    fun aVideoIsListenedToThroughThePhonesOwnSoundAndTheMicrophoneOnlyWhenThePhoneWontShareIt() {
        val video = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null)
        val phone = FakePlayback().apply { onThePhone = video }
        val byMicrophone = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null, 12_000, 400_000)
        val bySound = byMicrophone.copy(offsetMs = 13_000)
        assertEquals(bySound, waitForAnswer { PlayingFirst(phone, SongHearing { byMicrophone }, SongHearing { bySound }).listen() })
        assertEquals(byMicrophone, waitForAnswer { PlayingFirst(phone, SongHearing { byMicrophone }, SongHearing { Heard.Failed(AppError.MICROPHONE) }).listen() })
        // Nothing playing on the phone, the microphone listens for what's nearby.
        phone.onThePhone = null
        assertEquals(byMicrophone, waitForAnswer { PlayingFirst(phone, SongHearing { byMicrophone }, SongHearing { bySound }).listen() })
        // Asked not to, it never takes the microphone, even when the phone won't share its sound.
        val unshared = PlayingFirst(phone, SongHearing { byMicrophone }, SongHearing { Heard.Failed(AppError.MICROPHONE) })
        assertEquals(Heard.Failed(AppError.MICROPHONE), waitForAnswer { unshared.listenToPlaying(byMicrophone = false) })
        assertEquals(bySound, waitForAnswer { PlayingFirst(phone, SongHearing { byMicrophone }, SongHearing { bySound }).listenToPlaying(byMicrophone = false) })
    }

    @Test
    fun theMicrophoneNamesASongNearbyEvenWhileAnAppPlaysWithNoSongNamed() {
        // A radio station that sends only its name, as VRadio does (#998), or a video with no song in it.
        val phone = FakePlayback().apply { unnamed.value = Unnamed("com.ilv.vradio", "VRadio", "RTP Antena 2") }
        val nearby = Heard.Song(MusicMetadata("Fake Song", "Fake Artist"), null, 12_000, 400_000)
        // The phone's own sound, as through headphones, would hear the station, not the song asked about.
        val station = Heard.Song(MusicMetadata("Other Fake Song", "Other Fake Artist"), null, 13_000, 400_000)
        assertEquals(nearby, waitForAnswer { PlayingFirst(phone, SongHearing { nearby }, SongHearing { station }).listen() })
        assertEquals(nearby, waitForAnswer { PlayingFirst(phone, SongHearing { nearby }, SongHearing { Heard.Nothing }).listen() })
    }

    @Test
    fun aSongOnlyTheMicrophoneHeardWithNoSongNamedIsKeptAsHeardInTheRoom() {
        val phone = FakePlayback().apply { unnamed.value = Unnamed("com.ilv.vradio", "VRadio", "RTP Antena 2") }
        val song = Heard.Song(MusicMetadata("Fake Song", "Fake Artist"), null, 12_000, 400_000)
        val unshared = SongHearing { Heard.Failed(AppError.MICROPHONE) }
        // The phone won't share its sound: the microphone may hear another song in the room than the station's (#1002).
        assertEquals(song.copy(inRoom = true), waitForAnswer { PlayingFirst(phone, SongHearing { song }, unshared).listenToPlaying() })
        // Heard in the phone's own sound, it's the station's, and the microphone isn't asked.
        assertEquals(song, waitForAnswer { PlayingFirst(phone, SongHearing { error("not asked") }, SongHearing { song }).listenToPlaying() })
        assertEquals(Heard.Nothing, waitForAnswer { PlayingFirst(phone, SongHearing { Heard.Nothing }, unshared).listenToPlaying() })
    }

    @Test
    fun anotherSongTheMicrophoneHearsInTheRoomIsntTakenForTheOneThePhonePlays() {
        // A video, so its app can't say where in the song it is, and the phone won't share its sound.
        val video = Heard.Song(MusicMetadata("Every Little Thing She Does Is Magic", "The Police"), null)
        val phone = FakePlayback().apply { onThePhone = video }
        val unshared = SongHearing { Heard.Failed(AppError.MICROPHONE) }
        val room = Heard.Song(MusicMetadata("No Llora", "El Cuarteto de Nos"), null, 56_000, 400_000)
        assertEquals(video, waitForAnswer { PlayingFirst(phone, SongHearing { room }, unshared).listen() })
        assertEquals(Heard.Nothing, waitForAnswer { PlayingFirst(phone, SongHearing { room }, unshared).listenToPlaying() })
        // Nor one of the same name by someone else.
        val namesake = Heard.Song(MusicMetadata("Every Little Thing She Does Is Magic", "Someone Else"), null, 56_000, 400_000)
        assertEquals(video, waitForAnswer { PlayingFirst(phone, SongHearing { namesake }, unshared).listen() })
        // The song played, heard by the microphone, still says where it is, though Shazam names it otherwise.
        val heard = Heard.Song(MusicMetadata("Every Little Thing She Does Is Magic (Remastered 2003)", "The Police"), null, 54_000, 400_000)
        assertEquals(heard, waitForAnswer { PlayingFirst(phone, SongHearing { heard }, unshared).listen() })
        // So does a video whose title names more and whose channel isn't the artist, as YouTube Music's upload
        // "Police, The   Every Little Thing She Does Is Magic Audio Flac" by "keyloginhot".
        phone.onThePhone = Heard.Song(checkNotNull(MetadataParsers.youtubeVideo("Police, The   Every Little Thing She Does Is Magic Audio Flac", "keyloginhot")), null)
        val shazam = heard.copy(metadata = MusicMetadata("Every Little Thing She Does Is Magic", "The Police"))
        assertEquals(shazam, waitForAnswer { PlayingFirst(phone, SongHearing { shazam }, unshared).listen() })
        assertEquals(phone.onThePhone, waitForAnswer { PlayingFirst(phone, SongHearing { room }, unshared).listen() })
        // Nothing playing on the phone, the room's song is the one asked for.
        phone.onThePhone = null
        assertEquals(room, waitForAnswer { PlayingFirst(phone, SongHearing { room }, unshared).listen() })
        // Heard to tell what the phone plays, it's kept as the room's, as nothing tells it's the phone's.
        assertEquals(room.copy(inRoom = true), waitForAnswer { PlayingFirst(phone, SongHearing { room }, unshared).listenToPlaying() })
    }

    @Test
    fun aSongTheCatalogMissesIsHeardOnThePhoneFirstThenInTheRoomAndKeepsTheAppsNameWhenNothingIsHeard() {
        val named = Heard.Song(MusicMetadata("Misleading Stream Title", "Radio Host"), null, 42_000, 400_000)
        val phone = FakePlayback().apply { onThePhone = named }
        val miss: suspend (Heard.Song) -> Boolean = { false }
        val bySound = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null, 13_000, 400_000)
        val byRoom = bySound.copy(offsetMs = 12_000)
        val unshared = SongHearing { Heard.Failed(AppError.MICROPHONE) }
        val notAsked = SongHearing { error("not asked") }
        fun heard(room: SongHearing, played: SongHearing) = waitForAnswer { PlayingFirst(phone, room, played).listen(miss) }
        // The phone's own sound is cleaner than the room's, so it's heard first even for an app that has a clock.
        assertEquals(bySound, heard(notAsked, SongHearing { bySound }))
        assertEquals(byRoom, heard(SongHearing { byRoom }, unshared))
        // Shazam names no song, as with headphones or silence: the app's name was right as far as anyone can tell.
        assertEquals(named, heard(SongHearing { Heard.Nothing }, unshared))
        assertEquals(named, heard(SongHearing { Heard.Failed(AppError.NETWORK) }, unshared))
        // Phone sound that was heard and named nothing isn't heard again through the room.
        assertEquals(named, heard(notAsked, SongHearing { Heard.Nothing }))
        // An app with no clock is heard the same way, once.
        val video = Heard.Song(MusicMetadata("Misleading Stream Title", "Radio Host"), null)
        phone.onThePhone = video
        assertEquals(bySound, heard(notAsked, SongHearing { bySound }))
        assertEquals(video, heard(notAsked, SongHearing { Heard.Nothing }))
        assertEquals(video, heard(SongHearing { Heard.Nothing }, unshared))
        // The room names another song than the one the catalog missed: the catalog missed the app's name, not the song.
        assertEquals(byRoom, heard(SongHearing { byRoom }, unshared))
    }

    private companion object {
        const val NO_MATCH = """{"matches":[],"timestamp":5,"tagid":"x"}"""
        const val MATCH = """{"matches":[{"id":"238534"}],"track":{"key":"238534","title":"Iris","subtitle":"The Goo Goo Dolls",""" +
            """"images":{"coverart":"https://example.com/iris.jpg"},""" +
            """"hub":{"actions":[{"name":"apple","type":"applemusicplay","id":"1109658204"},{"name":"apple","type":"uri","uri":"https://example.com/preview.m4a"}]}}}"""
    }
}
