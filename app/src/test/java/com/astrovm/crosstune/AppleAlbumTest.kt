package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS

/** Coldplay's two Clocks singles on 2026-12-13. Apple's lookup by ID and by barcode gave the same collection for each. */
@RunWith(RobolectricTestRunner::class)
class AppleAlbumTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clocks = JSONObject(tidalFixture("clocks"))
    private val fake = FakeSpotify().apply { handler = { request -> FakeSpotify.html(request, answer(request)) } }
    private val targets = listOf(MusicService.DEEZER, MusicService.TIDAL)

    private val overrides = mutableMapOf<String, String>()
    private val client = fake.inlineClient()
    private val matcher = ExactMatcher(client, "AR", Dispatchers.Unconfined)

    private fun answer(request: Request): String {
        val url = request.url
        val key = when (url.host) {
            "itunes.apple.com" -> {
                url.queryParameter("id") ?: when (url.queryParameter("upc")) {
                    FIRST -> "apple-$FIRST"
                    SECOND -> "apple-$SECOND"
                    else -> error("Unexpected lookup $url")
                }
            }
            "api.deezer.com" -> if (url.encodedPath == "/search/album") "search" else url.encodedPath.removePrefix("/album/")
            "api.tidal.com" -> requireNotNull(url.queryParameter("upc"))
            else -> error("Unexpected request $url")
        }
        overrides[key]?.let { if (it == "offline") throw IOException("offline") else return it }
        val fixture = when (key) {
            "apple-$FIRST" -> THREE
            "apple-$SECOND" -> TWO
            else -> key
        }
        if (fixture == "bad&country=jp") return """{"items":[]}"""
        return clocks.getJSONObject(fixture).toString()
    }

    private fun open(target: MusicService, id: String = TWO, matcher: ExactMatcher = this.matcher) = runBlocking {
        val input = checkNotNull(MusicLinks.parse("https://music.apple.com/us/album/clocks-single/$id"))
        val album = LinkResolver(client, Dispatchers.Unconfined).resolve(input) as Resolution.Resolved
        matcher.lookup(target, album.metadata, link = album.link).match
    }

    private fun found(target: MusicService, id: String) = ExactMatcher.Match.Found(
        if (target == MusicService.DEEZER) "https://www.deezer.com/album/${if (id == THREE) 303447 else 303446}"
        else "https://tidal.com/browse/album/${if (id == THREE) 1442815 else 1442812}"
    )

    @Test
    fun bothAppleSinglesOpenTheirOwnEditionOnBothServices() {
        val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
        val matcher = ExactMatcher(client, "AR", Dispatchers.Unconfined, cache = cache)
        for (target in targets) {
            for (id in listOf(THREE, TWO, THREE, TWO)) {
                assertEquals(found(target, id), open(target, id, matcher))
            }
        }
        assertEquals(4, fake.requestedUrls.count { it.toHttpUrl().encodedPath == "/search/album" })
    }

    private fun lookups() = fake.requestedUrls.map { it.toHttpUrl() }.filter { it.host == "itunes.apple.com" && it.queryParameter("upc") != null }

    private fun row(index: Int) = JSONObject(clocks.getJSONObject("search").getJSONArray("data").getJSONObject(index).toString())

    private fun search(vararg rows: JSONObject) {
        overrides["search"] = JSONObject().put("data", JSONArray(rows.toList())).toString()
    }

    @Test
    fun songCountsAndSearchOrderDoNotChooseTheReleaseAndEachCodeIsAskedOnce() {
        search(row(1), row(0).put("nb_tracks", 2))
        for (target in targets) {
            fake.requestedUrls.clear()
            assertEquals(found(target, THREE), open(target, THREE))
            assertEquals(listOf(SECOND, FIRST), lookups().map { it.queryParameter("upc").orEmpty() }.sorted())
            assertEquals(listOf("us", "us"), lookups().map { it.queryParameter("country") })
            assertEquals(listOf("/album/303446", "/album/303447"), fake.requestedUrls.map { it.toHttpUrl().encodedPath }.filter { it.startsWith("/album/") }.sorted())
            val tidal = fake.requestedUrls.map { it.toHttpUrl() }.filter { it.host == "api.tidal.com" }
            assertEquals(if (target == MusicService.TIDAL) listOf(FIRST) else emptyList(), tidal.map { it.queryParameter("upc") })
        }
    }

    @Test
    fun neitherAnAmbiguousBarcodeNorTwoBarcodesForTheSameCollectionMoveAReleaseAhead() {
        val both = """{"results":[{"wrapperType":"collection","collectionId":$TWO},{"wrapperType":"collection","collectionId":$THREE}]}"""
        for (target in targets) {
            for (response in listOf(both, "{}", """{"results":[]}""", """{"results":[null]}""", """{"results":[{"wrapperType":"track","collectionId":$TWO}]}""",
                """{"results":[{"wrapperType":"collection"}]}""", clocks.getJSONObject(THREE).toString())) {
                overrides["apple-$SECOND"] = response
                assertEquals(found(target, THREE), open(target))
            }
            overrides.clear()
            for (response in listOf(both, clocks.getJSONObject(TWO).toString(), """{"results":[{"wrapperType":"collection","collectionId":null}]}""")) {
                overrides["apple-$FIRST"] = response
                assertEquals(found(target, THREE), open(target))
            }
            overrides.clear()
        }
    }

    @Test
    fun malformedAppleAnswersDoNotChooseAReleaseOrCallTidal() {
        for (target in targets) {
            for (response in listOf("null", "[]", "false", "3", "\"malformed\"")) {
                for (upc in listOf(FIRST, SECOND)) {
                    overrides["apple-$upc"] = response
                    assertEquals(ExactMatcher.Match.Failed, open(target))
                    overrides.clear()
                }
            }
        }
        assertEquals(0, fake.requestedUrls.count { it.toHttpUrl().host == "api.tidal.com" })
    }

    @Test
    fun neitherServiceOpensAReleaseDeezerHasTakenDown() {
        val gone = """{"error":{"code":800}}"""
        for (target in targets) {
            overrides["303447"] = gone
            assertEquals(found(target, TWO), open(target))
            overrides["303446"] = gone
            assertEquals(ExactMatcher.Match.Missing, open(target))
            overrides.clear()
            // No barcode is different from no album.
            overrides["303447"] = "{}"
            assertEquals(found(target, if (target == MusicService.DEEZER) THREE else TWO), open(target))
            overrides.clear()
        }
        assertEquals(0, lookups().size)
        assertEquals(12, fake.requestedUrls.count { it.toHttpUrl().encodedPath.startsWith("/album/") })
    }

    @Test
    fun tidalCannotSubstituteAnotherBarcodeEvenWhenThatAlbumIsMorePopular() {
        fun copy(code: String) = JSONObject(clocks.getJSONObject(code).getJSONArray("items").getJSONObject(0).toString())
        val wrong = copy(FIRST).put("popularity", 100)
        val codes = listOf("0$SECOND", SECOND, "00$SECOND", null, "", SECOND.toLong())
        for (code in codes) {
            if (code is Long) wrong.put("upc", FIRST.toLong())
            val right = copy(SECOND).put("upc", code).put("popularity", 1)
            overrides[SECOND] = JSONObject().put("items", JSONArray().put(wrong).put(right)).toString()
            assertEquals(found(MusicService.TIDAL, TWO), open(MusicService.TIDAL))
        }
        assertEquals(codes.size, fake.requestedUrls.count { it.toHttpUrl().host == "api.tidal.com" })
    }

    @Test
    fun appleIsNotAskedAboutOneBarcodeOrAnInvalidOne() {
        for (target in targets) {
            for (response in listOf("""{"upc":"$FIRST"}""", """{"upc":"bad&country=jp"}""", """{"upc":$SECOND}""", "{}", """{"error":{"code":800}}""")) {
                overrides["303446"] = response
                fake.requestedUrls.clear()
                assertEquals(found(target, THREE), open(target))
                assertEquals(0, lookups().size)
                assertEquals(2, fake.requestedUrls.count { it.toHttpUrl().encodedPath.startsWith("/album/") })
            }
        }
    }

    @Test
    fun aCleanSingleComesBeforeTheExplicitSingleAndTheCleanAlbum() {
        overrides["303448"] = "{}" // TIDAL can check all three barcodes in parallel.
        for (target in targets) {
            val album = row(0).put("id", 303448).put("link", "https://www.deezer.com/album/303448").put("record_type", "album")
            val explicit = row(0).put("explicit_lyrics", true)
            search(explicit, row(1))
            assertEquals(target.name, found(target, TWO), open(target))
            search(album, explicit, row(1))
            assertEquals(target.name, found(target, TWO), open(target))
        }
        assertEquals(0, lookups().size)
    }

    @Test
    fun anAlbumWhoseNameIsASignKeepsItsNameWhenTheKindIsKnown() = runBlocking {
        val source = MusicLink(MusicService.APPLE_MUSIC, ItemType.ALBUM, TWO, "https://music.apple.com/album/$TWO")
        val link = MusicMetadata("÷ (Deluxe)", "Coldplay", ItemType.ALBUM, explicit = false, releaseType = "single")
        val album = row(0).put("title", link.title).put("record_type", "album")
        val other = row(1).put("title", "+ (Deluxe)")
        search(album, other)
        assertEquals(found(MusicService.DEEZER, THREE), matcher.lookup(MusicService.DEEZER, link, link = source).match)
        search(other)
        assertEquals(ExactMatcher.Match.Missing, matcher.lookup(MusicService.DEEZER, link, link = source).match)
    }

    @Test
    fun onlyTiesAtTheTopWithinOneKindAndEditionNeedProof() {
        val other = row(1).put("artist", JSONObject().put("name", "Someone Else"))
        for (target in targets) {
            for (rows in listOf(listOf(row(0)), listOf(row(0).put("explicit_lyrics", true)),
                listOf(row(0), row(1).put("record_type", "album")),
                listOf(row(0), row(1).put("explicit_lyrics", true)),
                listOf(row(0), other), listOf(row(0), row(0)), listOf(row(0).put("record_type", ""), row(1).put("record_type", "")))) {
                fake.requestedUrls.clear()
                search(*rows.toTypedArray())
                assertEquals(found(target, THREE), open(target))
                assertEquals(0, lookups().size)
                if (target == MusicService.DEEZER) assertEquals(2, fake.requestedUrls.size)
            }
            overrides.clear()
            overrides[TWO] = clocks.getJSONObject(TWO).toString().replace("notExplicit", "unknown")
            assertEquals(found(target, THREE), open(target))
            assertEquals(0, lookups().size)
            overrides.clear()
            search()
            assertEquals(ExactMatcher.Match.Missing, open(target))
        }
    }

    @Test
    fun theReleaseKindAppleNamesOutranksAnotherOrAnUnknownKindBeforeAnyBarcodeCheck() {
        for (target in targets) {
            for ((suffix, kind) in listOf("Single" to "single", "EP" to "ep")) {
                overrides[TWO] = clocks.getJSONObject(TWO).toString().replace("Clocks - Single", "Clocks - $suffix")
                for (other in listOf("", "album")) {
                    search(row(0).put("record_type", other), row(1).put("record_type", kind))
                    assertEquals("$target $kind after '$other'", found(target, TWO), open(target))
                    assertEquals(0, lookups().size)
                }
            }
        }
    }

    @Test
    fun aSavedDeezerSingleAndAnEpWithTheSameNameKeepSeparateLinks() = runBlocking {
        val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
        val through = ExactMatcher(client, "AR", Dispatchers.Unconfined, cache = cache)
        val source = MusicLink(MusicService.APPLE_MUSIC, ItemType.ALBUM, TWO, "https://music.apple.com/album/$TWO")
        val single = MusicMetadata("Clocks", "Coldplay", ItemType.ALBUM, explicit = false, releaseType = "single")
        search(row(0).put("record_type", "ep"), row(1).put("record_type", "single"))
        suspend fun match(album: MusicMetadata) = through.lookup(MusicService.DEEZER, album, link = source).match
        assertEquals(found(MusicService.DEEZER, TWO), match(single))
        assertEquals(found(MusicService.DEEZER, THREE), match(single.copy(releaseType = "ep")))
        assertEquals(found(MusicService.DEEZER, TWO), match(single))
        assertEquals(2, fake.requestedUrls.count { it.toHttpUrl().encodedPath == "/search/album" })
    }

    @Test
    fun aStorefrontAndAnEditionCannotBorrowAnotherOnesAnswer() = runBlocking {
        val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
        val through = ExactMatcher(client, "AR", Dispatchers.Unconfined, cache = cache)
        val source = MusicLink(MusicService.APPLE_MUSIC, ItemType.ALBUM, TWO, "https://music.apple.com/album/$TWO")
        val single = MusicMetadata("Clocks", "Coldplay", ItemType.ALBUM, explicit = false)
        suspend fun match(album: MusicMetadata, link: MusicLink) = through.lookup(MusicService.DEEZER, album, link = link).match
        assertEquals(found(MusicService.DEEZER, TWO), match(single, source))
        assertEquals(listOf("us", "us"), lookups().map { it.queryParameter("country") })
        assertEquals(found(MusicService.DEEZER, THREE), match(single.copy(explicit = null), source))
        fake.requestedUrls.clear()
        overrides["apple-$SECOND"] = """{"results":[]}"""
        // A link without a storefront looks in the US, just like an explicit US link.
        assertEquals(found(MusicService.DEEZER, TWO), match(single, source.copy(region = "us")))
        assertEquals(emptyList<String>(), lookups().map { it.queryParameter("country") })
        assertEquals(found(MusicService.DEEZER, THREE), match(single, source.copy(region = "ar")))
        assertEquals(listOf("ar", "ar"), lookups().map { it.queryParameter("country") })
        assertEquals(found(MusicService.DEEZER, TWO), match(single, source))
    }

    @Test
    fun anInvalidDestinationOrIdOrAFourthResultDoesNotAddDeezerRequests() {
        for (rows in listOf(listOf(row(0), row(1).put("link", "https://example.org/")), listOf(row(0), row(1).put("id", 0)),
            listOf(row(0), row(1).put("explicit_lyrics", true), row(1).put("record_type", "album"), row(1)))) {
            search(*rows.toTypedArray())
            fake.requestedUrls.clear()
            assertEquals(found(MusicService.DEEZER, THREE), open(MusicService.DEEZER))
            assertEquals(2, fake.requestedUrls.size)
        }
    }

    @Test
    fun repeatedRowsCostOneLookupAndTheThirdResultCanProveTheRelease() {
        search(row(0), row(0), row(1))
        for (target in targets) {
            fake.requestedUrls.clear()
            assertEquals(found(target, TWO), open(target))
            assertEquals(2, lookups().size)
            assertEquals(2, fake.requestedUrls.count { it.toHttpUrl().encodedPath.startsWith("/album/") })
        }
    }

    @Test
    fun theLinksOwnBarcodeNeedsNoSearchOrChecks() = runBlocking {
        val single = MusicMetadata("Clocks", "Coldplay", ItemType.ALBUM, explicit = false, upc = FIRST)
        val source = MusicLink(MusicService.DEEZER, ItemType.ALBUM, "303447", "https://www.deezer.com/album/303447")
        assertEquals(found(MusicService.TIDAL, THREE), matcher.lookup(MusicService.TIDAL, single, link = source).match)
        assertEquals(listOf(FIRST), fake.requestedUrls.map { it.toHttpUrl().queryParameter("upc") })
    }

    @Test
    fun anotherServicesLinkDoesNotNeedAppleToBreakATie() = runBlocking {
        val single = MusicMetadata("Clocks", "Coldplay", ItemType.ALBUM, explicit = false)
        val source = MusicLink(MusicService.SPOTIFY, ItemType.ALBUM, TWO, "https://open.spotify.com/album/$TWO")
        for (target in targets) {
            assertEquals(found(target, THREE), matcher.lookup(target, single, link = source).match)
            assertEquals(0, lookups().size)
        }
    }

    @Test
    fun aFailedCheckDoesNotSaveTheOtherEdition() {
        for (target in targets) {
            val cache = LookupCache(folder.newFile(), Dispatchers.Unconfined)
            val through = ExactMatcher(client, "AR", Dispatchers.Unconfined, cache = cache)
            for (key in listOf("303446", "apple-$FIRST", "apple-$SECOND")) {
                overrides[key] = "offline"
                assertEquals(ExactMatcher.Match.Failed, open(target, matcher = through))
                overrides.clear()
            }
            if (target == MusicService.TIDAL) {
                overrides[SECOND] = "offline"
                assertEquals(ExactMatcher.Match.Failed, open(target, matcher = through))
                overrides.clear()
            }
            assertEquals(found(target, TWO), open(target, matcher = through))
        }
    }

    @Test
    fun theLookupDeadlineStopsReadingAppleBeforeAskingTidal() {
        val reading = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val slow = fake.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                if (call.request().url.queryParameter("upc") == SECOND) cancelled.countDown()
            }
        }).build()
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.queryParameter("upc") != SECOND) answer(request) else {
                val body = object : ForwardingSource(Buffer()) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        reading.countDown()
                        cancelled.await(7, SECONDS)
                        throw IOException("Socket closed")
                    }
                }
                FakeSpotify.html(request, "").newBuilder().body(body.buffer().asResponseBody()).build()
            }
        }
        assertEquals(ExactMatcher.Match.Failed, open(MusicService.TIDAL, matcher = ExactMatcher(slow, "AR", timeoutMs = 2_000)))
        assertEquals(0L, reading.count)
        assertEquals(0L, cancelled.count)
        assertEquals(0, fake.requestedUrls.count { it.toHttpUrl().host == "api.tidal.com" })
    }

    @Test
    fun tidalStillChecksTheEditionAndArtistAndDoesNotAskTwiceWhenFallingBack() {
        val response = clocks.getJSONObject(SECOND).toString()
        for (reply in listOf("""{"items":[]}""", response.replace("false", "true"), response.replace("false", "null"), response.replace("Coldplay", "Someone Else"))) {
            overrides[SECOND] = reply
            fake.requestedUrls.clear()
            assertEquals(found(MusicService.TIDAL, THREE), open(MusicService.TIDAL))
            assertEquals(fake.requestedUrls.distinct().size, fake.requestedUrls.size)
            assertEquals(2, fake.requestedUrls.count { it.toHttpUrl().host == "api.tidal.com" })
        }
    }

    private fun misfits(target: MusicService, id: String, replies: JSONObject): ExactMatcher.Match = runBlocking {
        fake.handler = { request -> FakeSpotify.html(request, misfitsAnswer(replies, request)) }
        val input = checkNotNull(MusicLinks.parse("https://music.apple.com/us/album/misfits/$id"))
        val album = LinkResolver(client, Dispatchers.Unconfined).resolve(input) as Resolution.Resolved
        matcher.lookup(target, album.metadata, link = album.link).match
    }

    @Test
    fun aSharedBarcodeNeedsOneCompleteListOfTracksInOrder() {
        val original = tidalFixture("misfits")
        fun checkFallback(change: (JSONObject) -> Unit) {
            val replies = JSONObject(original).apply(change)
            assertEquals(ExactMatcher.Match.Found("https://www.deezer.com/album/902078362"), misfits(MusicService.DEEZER, DELUXE, replies))
            assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/491551256"), misfits(MusicService.TIDAL, DELUXE, replies))
        }
        fun JSONObject.deluxe() = getJSONObject("881980942")
        fun JSONObject.tracks() = deluxe().getJSONObject("tracks").getJSONArray("data")
        fun JSONObject.collections() = getJSONObject("reverse").getJSONArray("results")
        fun JSONObject.row() = getJSONObject("search").getJSONArray("data").getJSONObject(2)

        // The shorter list is a prefix of the longer one. A truncated reply cannot identify the standard edition.
        checkFallback { it.getJSONObject(DELUXE).getJSONArray("results").remove(11) }
        checkFallback { it.collections().getJSONObject(1).put("wrapperType", "track") }
        checkFallback { it.collections().getJSONObject(1).put("trackCount", 10) }
        checkFallback { it.collections().remove(1) }
        checkFallback { it.getJSONObject("reverse").put("results", JSONArray().put(it.collections().getJSONObject(1))) }
        checkFallback { it.tracks().put(it.tracks().remove(0)) }
        checkFallback { it.tracks().remove(10) }
        checkFallback { it.deluxe().remove("tracks") }
        checkFallback { it.deluxe().put("nb_tracks", 12) }
        checkFallback { it.deluxe().put("upc", "bad") }
        checkFallback { it.put("881980942", JSONObject("""{"error":{"code":800}}""")) }
        checkFallback { it.getJSONObject("882427662").put("nb_tracks", 11).put("tracks", it.deluxe().getJSONObject("tracks")) }
        checkFallback { it.row().put("artist", JSONObject().put("name", "Another Band")) }
        checkFallback { it.row().remove("artist") }
        checkFallback { it.row().put("link", "https://example.org") }
        checkFallback { it.row().put("title", "Misfits (Live)") }
    }

    @Test
    fun aDeluxeEditionLabelIsCheckedWithoutRepeatingTheAlbumLookups() {
        val replies = JSONObject(tidalFixture("misfits").replace("(Deluxe)", "(Deluxe Edition)"))
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/483838869"), misfits(MusicService.TIDAL, DELUXE, replies))
        assertEquals(3, lookups().size)
        assertEquals(1, fake.requestedUrls.count { it.toHttpUrl().host == "api.tidal.com" })
        assertEquals(fake.requestedUrls.distinct().size, fake.requestedUrls.size)
    }

    @Test
    fun aPartialCreditStillSuppliesTheBarcodeWhenTidalHasNoMatchForTheBand() {
        // Give the recorded albums a split credit. Only TIDAL credits the standard release to the whole band.
        val replies = JSONObject(tidalFixture("misfits").replace("The Kinks", "Ann/Bea"))
        val rows = replies.getJSONObject("search").getJSONArray("data")
        rows.remove(2)
        rows.getJSONObject(1).getJSONObject("artist").put("name", "Ann")
        replies.getJSONObject("4099964062380").put("items", JSONArray())
        assertEquals(ExactMatcher.Match.Found("https://tidal.com/browse/album/483996215"), misfits(MusicService.TIDAL, "1642495688", replies))
    }

    @Test
    fun aNonCollectionOrMalformedAppleReplyDoesNotGuessTheOtherBarcode() {
        for (bad in listOf("""{"results":[1]}""", """{"results":[{"wrapperType":"track","collectionId":"999"}]}""")) {
            overrides["apple-$FIRST"] = bad
            assertEquals(found(MusicService.DEEZER, THREE), open(MusicService.DEEZER))
            assertEquals(found(MusicService.TIDAL, THREE), open(MusicService.TIDAL))
        }
    }

    @Test
    fun onlyAppleAlbumAnswersOnDeezerAndTidalNeedTheTrackListCheck() {
        val link = checkNotNull(MusicLinks.linkFor("https://music.apple.com/us/album/misfits/$DELUXE"))
        for (target in targets) assertEquals(36, matchVersion(target, ItemType.ALBUM, link))
        assertEquals(32, matchVersion(MusicService.YOUTUBE_MUSIC, ItemType.ALBUM, link))
        assertEquals(35, matchVersion(MusicService.TIDAL, ItemType.ALBUM))
        assertEquals(32, matchVersion(MusicService.DEEZER, ItemType.ALBUM))
    }

    private companion object {
        const val DELUXE = "1530142463"
        const val THREE = "726126509"
        const val TWO = "700050905"
        const val FIRST = "724355209153"
        const val SECOND = "724355207852"
    }
}
