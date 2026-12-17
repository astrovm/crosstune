package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class UniDicTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val dir get() = File(folder.root, "unidic")

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun serving(bytes: ByteArray = jar, code: Int = 200) = FakeSpotify().apply { handler = { FakeSpotify.image(it, bytes, code) } }

    private fun uniDic(fake: FakeSpotify, mayFetch: Boolean = true, sha256: String = UniDic.SHA256, room: Long = 0) =
        UniDic(fake.client(), dir, { mayFetch }, Dispatchers.Unconfined, "https://maven.test/unidic.jar", sha256, room)

    @Test
    fun itsMavenCentralsJarOfTheVersionTheAppIsBuiltWith() {
        assertEquals("https://repo1.maven.org/maven2/com/atilika/kuromoji/kuromoji-unidic/0.9.0/kuromoji-unidic-0.9.0.jar", UniDic.URL)
        assertEquals(sha256(jar), UniDic.SHA256)
        assertEquals(jar.size.toLong(), UniDic.SIZE)
    }

    @Test
    fun itsFetchedOnceAndOnlyItsFilesAreKept() = runBlocking {
        val fake = serving()
        val tokenizer = checkNotNull(uniDic(fake).tokenizer(fetch = true)) { "Expected uniDic(fake).tokenizer(fetch = true) to be non-null" }
        assertEquals("コボシ", tokenizer.tokenize("溢した").first().pronunciation)
        assertEquals(listOf("https://maven.test/unidic.jar"), fake.requestedUrls)
        // The jar's gone once unpacked, and its classes, which the app has, were left in it.
        assertEquals(listOf("files"), checkNotNull(dir.list()) { "Expected dir.list() to be non-null" }.toList())
        assertEquals(NAMES, checkNotNull(File(dir, "files").list()) { "Expected File(dir, \"files\").list() to be non-null" }.sorted())
        if (Files.isDirectory(descriptors)) assertNoOpenFiles(dir)
        // Kept, it's read from there, without fetching it again, even where it couldn't be.
        assertNotNull(uniDic(fake, mayFetch = false).tokenizer(fetch = false))
        assertEquals(1, fake.requestedUrls.size)
        // Read once, it's the same one after.
        val kept = uniDic(fake, mayFetch = false)
        assertSame(kept.tokenizer(fetch = false), kept.tokenizer(fetch = true))
    }

    @Test
    fun twoUniDicInstancesFetchingAtOnceBothSucceedAndLeaveNoTempFiles() = runBlocking {
        val firstFetching = CountDownLatch(1)
        val bothFetching = CountDownLatch(2)
        val fake = FakeSpotify().apply {
            handler = { request ->
                firstFetching.countDown()
                bothFetching.countDown()
                bothFetching.await(5, TimeUnit.SECONDS)
                FakeSpotify.image(request, jar)
            }
        }
        val first = async(Dispatchers.IO) { uniDic(fake).tokenizer(fetch = true) }
        firstFetching.await(5, TimeUnit.SECONDS)
        val staleJar = File(dir, "unidic.crashed.jar").apply { writeText("stale") }
        val staleUnpack = File(dir, "files.crashed").apply { mkdirs(); File(this, "x").writeText("stale") }
        val second = async(Dispatchers.IO) { uniDic(fake).tokenizer(fetch = true) }
        assertEquals("コボシ", checkNotNull(first.await()).tokenize("溢した").first().pronunciation)
        assertEquals("コボシ", checkNotNull(second.await()).tokenize("溢した").first().pronunciation)
        assertFalse(staleJar.exists())
        assertFalse(staleUnpack.exists())
        assertEquals(listOf("files"), checkNotNull(dir.list()).toList())
        if (Files.isDirectory(descriptors)) assertNoOpenFiles(dir)
    }

    @Test
    fun aFailedDownloadWhileTheDictionaryIsUnpackedLeavesNoExtraFile() = runBlocking {
        val archive = dictionaryArchive(NAMES)
        val digest = sha256(archive)
        val first = uniDic(serving(archive), sha256 = digest)
        assertTrue(first.fetched { folder ->
            // The first jar is complete. Another request gets part of the same jar before the files appear.
            val parts = DownloadParts(folder, "https://maven.test/unidic.jar", digest, UniDic.SIZE)
            val second = parts.claim()
            second.writeBytes(archive.copyOf(100))
            runBlocking { parts.release(second, resumeOnCancel = true) { false } }
            assertTrue(second.exists())
            createTempDirTracked("files.", folder)
        })
        assertEquals(listOf("files"), dir.list()?.toList())
    }

    @Test
    fun aFailedDownloadAfterAnotherInstanceInstallsLeavesNoExtraFile() = runBlocking {
        val archive = dictionaryArchive(NAMES)
        val digest = sha256(archive)
        val parts = DownloadParts(dir, "https://maven.test/unidic.jar", digest, UniDic.SIZE)
        val saved = parts.claim()
        saved.writeBytes(archive.copyOf(100))
        parts.release(saved, resumeOnCancel = true) { false }
        val fake = FakeSpotify().apply {
            handler = { request ->
                // Another instance finishes installing the dictionary while this attempt is waiting for the server.
                assertTrue(File(dir, "files").mkdirs())
                FakeSpotify.image(request, byteArrayOf(), 503)
            }
        }
        assertFalse(uniDic(fake, sha256 = digest).fetched { createTempDirTracked("files.", it) })
        assertEquals(listOf("files"), dir.list()?.toList())
    }

    @Test
    fun closingTheAppDuringExtractionKeepsTheArchiveUntilTheDictionaryIsInstalled() = runBlocking {
        val archive = dictionaryArchive(NAMES)
        val digest = sha256(archive)
        val fake = serving(archive)
        val attempt = launch {
            val first = UniDic(
                fake.client(), dir, { true }, Dispatchers.Unconfined, "https://maven.test/unidic.jar",
                sha256 = digest, room = 0, openArchive = { file ->
                    cancel()
                    ZipFile(file)
                }
            )
            first.fetched { createTempDirTracked("files.", it) }
        }
        attempt.join()
        assertTrue(attempt.isCancelled)
        assertFalse(File(dir, "files").exists())
        UniDic.sweepStale(dir, "https://maven.test/unidic.jar", digest)
        assertEquals(archive.size.toLong(), checkNotNull(dir.listFiles()).single().length())
        assertTrue(uniDic(fake, sha256 = digest).fetched { createTempDirTracked("files.", it) })
        assertEquals(1, fake.requestedUrls.size)
        assertEquals(listOf("files"), dir.list()?.toList())
    }

    @Test
    fun staleTempFilesAndUnpackDirsAreRemovedOnFirstUse() = runBlocking {
        dir.mkdirs()
        val staleJar = File(dir, "unidic.leftover.jar").apply { writeText("old jar") }
        val legacyJar = File(dir, "unidic.jar").apply { writeText("legacy jar") }
        val legacyPart = File(dir, "unidic.jar.part").apply { writeText("legacy part") }
        val stalePart = File(dir, "part-unidic.leftover.jar.123.part").apply { writeText("old part") }
        val legacyUnpack = File(dir, "files.part").apply { mkdirs(); File(this, "a.bin").writeText("old") }
        val staleUnpack = File(dir, "files.leftover").apply { mkdirs(); File(this, "doubleArrayTrie.bin").writeText("old") }
        val keepNonTemp = File(dir, "unidic.keep.tmp").apply { writeText("keep") }
        assertNull(uniDic(FakeSpotify(), mayFetch = false).tokenizer(fetch = false))
        assertFalse("Expected stale jar to be deleted", staleJar.exists())
        assertFalse("Expected legacy jar to be deleted", legacyJar.exists())
        assertFalse("Expected legacy unidic.jar.part to be deleted", legacyPart.exists())
        assertFalse("Expected stale part to be deleted", stalePart.exists())
        assertFalse("Expected legacy files.part dir to be deleted", legacyUnpack.exists())
        assertFalse("Expected stale unpack dir to be deleted", staleUnpack.exists())
        assertEquals(listOf("unidic.keep.tmp"), checkNotNull(dir.list()).toList())
        keepNonTemp.delete()

        // When the published dictionary already exists, stale temps are still swept and files/ stays intact.
        check(TestUniDic.files.copyRecursively(File(dir, "files")))
        val staleJar2 = File(dir, "unidic.after-crash.jar").apply { writeText("old jar") }
        val staleUnpack2 = File(dir, "files.after-crash").apply { mkdirs(); File(this, "x").writeText("old") }
        val tokenizer = checkNotNull(uniDic(FakeSpotify(), mayFetch = false).tokenizer(fetch = false))
        assertEquals("コボシ", tokenizer.tokenize("溢した").first().pronunciation)
        assertFalse(staleJar2.exists())
        assertFalse(staleUnpack2.exists())
        assertEquals(listOf("files"), checkNotNull(dir.list()).toList())
    }

    @Test
    fun storageErrorCreatingTempFilesReturnsNullInsteadOfThrowing() = runBlocking {
        // Storage error creating the temp jar file before download returns null and makes no request.
        val blocker = File(folder.root, "not-a-dir").apply { writeText("x") }
        val fake = serving()
        val blocked = UniDic(fake.client(), blocker, { true }, Dispatchers.Unconfined, "https://maven.test/unidic.jar", UniDic.SHA256, room = 0)
        assertNull(blocked.tokenizer(fetch = true))
        assertEquals(emptyList<String>(), fake.requestedUrls)

        // Storage error creating the temp unpack dir after fetching the jar returns false and cleans up the jar.
        assertFalse(uniDic(serving()).fetched { throw IOException("No space left on device") })
        assertEquals(emptyList<String>(), checkNotNull(dir.list()).toList())
    }

    @Test
    fun filesThatCantTakeTheirPlaceAreNoUse() = runBlocking {
        // Something that isn't the dictionary's folder is where its files go: they can't move there, so none are kept.
        dir.mkdirs()
        val inTheWay = File(dir, "files").apply { writeText("not a folder") }
        assertFalse(uniDic(serving()).fetched { createTempDirTracked("files.", it) })
        assertTrue(inTheWay.isFile)
        assertEquals(listOf("files"), checkNotNull(dir.list()).toList())
    }

    @Test
    fun itClosesTheDictionaryFilesAfterMappingThem() = runBlocking {
        val files = dictionaryFilesForDescriptorCheck()
        val dictionary = checkNotNull(uniDic(FakeSpotify()).tokenizer(fetch = false))
        assertNoOpenFiles(files)
        assertEquals("コボシ", dictionary.tokenize("溢した").first().pronunciation)
    }

    @Test
    fun itClosesAStreamWhenTheDictionaryFileEndsEarly() {
        val files = dictionaryFilesForDescriptorCheck()
        for (name in listOf("characterDefinitions.bin", "tokenInfoPartOfSpeechMap.bin", "unknownDictionary.bin")) {
            val file = File(files, name)
            file.writeBytes(byteArrayOf())
            assertThrows(name, EOFException::class.java) { MappedUniDic(files).build() }
            assertNoOpenFiles(files)
            File(TestUniDic.files, name).copyTo(file, overwrite = true)
        }
    }

    private fun dictionaryFilesForDescriptorCheck(): File {
        assumeTrue("This check reads the test process's Linux file descriptors", Files.isDirectory(descriptors))
        return File(dir, "files").also { check(TestUniDic.files.copyRecursively(it)) }
    }

    private fun assertNoOpenFiles(dictionaryFiles: File) {
        val files = dictionaryFiles.toPath().toRealPath()
        val openFiles = Files.newDirectoryStream(descriptors).use { entries ->
            entries.mapNotNull { entry ->
                try {
                    Files.readSymbolicLink(entry).takeIf { it.startsWith(files) }
                } catch (_: NoSuchFileException) {
                    // An unrelated descriptor can close while this directory is read.
                    null
                }
            }.sorted()
        }
        assertEquals("Open UniDic files", emptyList<Path>(), openFiles)
    }

    @Test
    fun itsOnlyFetchedWhenAskedForWhereItMayBeAndThereIsRoom() = runBlocking {
        val fake = serving()
        assertNull(uniDic(fake).tokenizer(fetch = false))
        assertNull(uniDic(fake, mayFetch = false).tokenizer(fetch = true))
        assertNull(uniDic(fake, room = Long.MAX_VALUE).tokenizer(fetch = true))
        assertEquals(emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun exactlyEnoughSpaceStillAllowsTheDownload() = runBlocking {
        for ((space, attempts) in listOf(249L to 0, 250L to 1, 251L to 1)) {
            val fake = serving(code = 503)
            val dictionary = UniDic(
                fake.client(), dir, { true }, Dispatchers.Unconfined, "https://maven.test/unidic.jar",
                room = 250, availableSpace = { folder ->
                    assertEquals(dir, folder)
                    assertTrue(folder.isDirectory)
                    space
                }
            )
            assertNull(dictionary.tokenizer(fetch = true))
            assertEquals(List(attempts) { "https://maven.test/unidic.jar" }, fake.requestedUrls)
        }
    }

    @Test
    fun aDictionaryThatCannotBeMovedIntoPlaceIsNotOpened() = runBlocking {
        dir.mkdirs()
        val destination = File(dir, "files").apply { writeText("kept in place") }
        val zip = dictionaryArchive(NAMES)
        assertNull(uniDic(serving(zip), sha256 = sha256(zip)).tokenizer(fetch = true))
        assertEquals("kept in place", destination.readText())
        assertEquals(listOf("files"), dir.list()?.toList())
    }

    @Test
    fun eachUnpackedFileIsWrittenToTheDiskWholeBeforeTheDictionaryIsKept() = runBlocking {
        val zip = dictionaryArchive(NAMES)
        val synced = mutableListOf<Long>()
        val dictionary = UniDic(
            serving(zip).client(), dir, { true }, Dispatchers.Unconfined, "https://maven.test/unidic.jar", sha256(zip), room = 0,
            sync = { out ->
                assertFalse("The files were kept before each was synced", File(dir, "files").exists())
                synced += out.channel.size()
                out.fd.sync()
            }
        )
        assertTrue(dictionary.fetched { createTempDirTracked("files.", it) })
        assertEquals(List(NAMES.size) { 1L }, synced)
        assertEquals(NAMES, File(dir, "files").list()?.sorted())
    }

    @Test
    fun theArchiveAndUnpackedFilesAreClosedAfterExtraction() = runBlocking {
        assumeTrue("This check reads the test process's Linux file descriptors", Files.isDirectory(descriptors))
        val incomplete = dictionaryArchive(NAMES.dropLast(1))
        assertNull(uniDic(serving(incomplete), sha256 = sha256(incomplete)).tokenizer(fetch = true))
        assertNoOpenFiles(dir)

        assertNotNull(uniDic(serving()).tokenizer(fetch = true))
        assertNoOpenFiles(dir)
    }

    @Test
    fun eachArchiveEntryClosesAfterCopyingAndAfterAReadError() = runBlocking {
        val names = NAMES.dropLast(1)
        val bytes = dictionaryArchive(names)
        for (fails in listOf(false, true)) {
            val closed = mutableListOf<String>()
            val dictionary = UniDic(
                serving(bytes).client(), dir, { true }, Dispatchers.Unconfined, "https://maven.test/unidic.jar",
                sha256 = sha256(bytes), room = 0,
                openArchive = { file ->
                    object : ZipFile(file) {
                        override fun getInputStream(entry: ZipEntry): InputStream = object : FilterInputStream(super.getInputStream(entry)) {
                            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                                if (fails) throw IOException("the dictionary entry was interrupted")
                                return super.read(bytes, offset, length)
                            }

                            override fun close() {
                                super.close()
                                closed += entry.name.substringAfterLast('/')
                            }
                        }
                    }
                }
            )
            assertNull(dictionary.tokenizer(fetch = true))
            assertEquals(if (fails) names.take(1) else names, closed)
            assertEquals(emptyList<String>(), dir.list()?.toList())
            if (Files.isDirectory(descriptors)) assertNoOpenFiles(dir)
        }
    }

    private fun dictionaryArchive(entries: List<String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            entries.forEach { name ->
                zip.putNextEntry(ZipEntry("com/atilika/kuromoji/unidic/$name"))
                zip.write(1)
            }
        }
    }.toByteArray()

    @Test
    fun oneNotAsTriedOrNotThereIsntKept() = runBlocking {
        assertNull(uniDic(serving(), sha256 = "0".repeat(64)).tokenizer(fetch = true))
        assertNull(uniDic(serving(code = 404)).tokenizer(fetch = true))
        assertNull(uniDic(FakeSpotify().apply { handler = { FakeSpotify.brokenBody(it) } }).tokenizer(fetch = true))
        // As tried, but no jar at all.
        val notAJar = "not a jar".toByteArray()
        assertNull(uniDic(serving(notAJar), sha256 = sha256(notAJar)).tokenizer(fetch = true))
        assertEquals(emptyList<String>(), checkNotNull(dir.list()) { "Expected dir.list() to be non-null" }.toList())
    }

    @Test
    fun aJarWithoutTheDictionarysFilesWhereTheyBelongIsNoUse() = runBlocking {
        // Each name it has, but none where UniDic keeps them; one that would land outside, and one deeper.
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                (NAMES + "com/atilika/kuromoji/unidic/../../outside.bin" + "com/atilika/kuromoji/unidic/deeper/connectionCosts.bin").forEach {
                    zip.putNextEntry(ZipEntry(it))
                    zip.write(1)
                }
            }
        }.toByteArray()
        assertNull(uniDic(serving(bytes), sha256 = sha256(bytes)).tokenizer(fetch = true))
        assertFalse(File(folder.root, "outside.bin").exists())
        assertEquals(emptyList<String>(), checkNotNull(dir.list()) { "Expected dir.list() to be non-null" }.toList())
    }

    @Test
    fun readFromItsFilesWhereTheyAreItReadsAsKuromojiReadingThemWhole() {
        val own = com.atilika.kuromoji.unidic.Tokenizer()
        // Rare kanji, words, kana, Latin letters, digits, marks, an emoji, and a kanji neither knows.
        val lines = listOf("うつむいて君が溢した 儚くなまぬるい涙", "微笑みをくれたのは誰？", "Yeah-yeah, 2人で 400円 🎵 龘", "ザッツ！超常", "")
        // And made-up lines, kana and common kanji in no order, which find words all through the dictionary.
        val random = Random(352)
        val letters = ('ぁ'..'ゖ') + ('ァ'..'ヺ') + "日本人生心愛夢空海山川花雨風雪月星光道時間今何私君僕彼女子供手目口耳声歌音色白黒赤青春夏秋冬朝夜明暗".toList()
        // Kanji from all over the block too, most of them in no word at all, so the dictionary is left at once.
        val kanji = ('一'..'鿿').toList()
        val wide = List(300) { String(CharArray(40) { if (it % 4 == 0) letters.random(random) else kanji.random(random) }) }
        for (line in lines + List(300) { String(CharArray(40) { letters.random(random) }) } + wide) {
            assertEquals(own.tokenize(line).map { "${it.position} ${it.surface} ${it.allFeatures}" }, TestUniDic.tokenizer.tokenize(line).map { "${it.position} ${it.surface} ${it.allFeatures}" })
        }
    }

    private companion object {
        val descriptors: Path = Path.of("/proc/self/fd")
        val jar: ByteArray by lazy { TestUniDic.jar.readBytes() }
        val NAMES = listOf(
            "characterDefinitions.bin", "connectionCosts.bin", "doubleArrayTrie.bin", "tokenInfoDictionary.bin",
            "tokenInfoFeaturesMap.bin", "tokenInfoPartOfSpeechMap.bin", "tokenInfoTargetMap.bin", "unknownDictionary.bin"
        )
    }
}
