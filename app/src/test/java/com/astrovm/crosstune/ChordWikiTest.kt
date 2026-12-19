package com.astrovm.crosstune

import android.app.Activity
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Resetter
import org.robolectric.shadows.ShadowWebView
import android.webkit.RoboCookieManager
import java.io.IOException
import java.time.Duration

/** ChordWiki's pages, and the browser that reads them. Runs under Robolectric for the web view. */
@RunWith(RobolectricTestRunner::class)
class ChordWikiTest {
    @Test
    fun guestCreditCannotOutrankTheSingersPage() {
        val hits = listOf(ChordWikiHit("Song", "Lantern Band", "other"), ChordWikiHit("Song", "Corvo", "lead"))
        assertEquals("lead", chordWikiBest(hits, "Song", "Corvo feat. Lantern", "Song")?.href)
    }

    @Test
    fun theActivityUsesItsBrowserToReadAChordPage() {
        val screen = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = screen.get()
            val browser = MainActivity.chordWikiFactory(activity)
            var result: Result<String>? = null
            val reading = CoroutineScope(Dispatchers.Main).launch { result = runCatching { browser.page("https://ja.chordwiki.org/") } }
            try {
                shadowOf(Looper.getMainLooper()).idle()
                val web = findWeb(activity.window.decorView)
                answer(web, page(source = "[G]海", hasEditor = true))
                shadowOf(Looper.getMainLooper()).idle()

                assertEquals("[G]海", result?.getOrNull())
                assertNull(web.parent)
            } finally {
                reading.cancel()
            }
        } finally {
            screen.destroy()
        }
    }

    @Test
    fun replacingTheHostMovesItsPageToTheNewHostAndAnOldDetachCannotClearIt() {
        val first = Robolectric.buildActivity(Activity::class.java).setup().get()
        val second = Robolectric.buildActivity(Activity::class.java).setup().get()
        val host = ChordWikiHost()
        host.attach(first) { ChordWikiBrowser(it, gapMs = 60_000, waitMs = 60_000) }
        var firstResult: Result<String>? = null
        CoroutineScope(Dispatchers.Main).launch { firstResult = runCatching { host.page("https://ja.chordwiki.org/") } }
        shadowOf(Looper.getMainLooper()).idle()
        val firstPage = findWeb(first.window.decorView)
        host.attach(second) { ChordWikiBrowser(it, gapMs = 60_000, waitMs = 60_000) }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(firstPage.parent)
        assertNull(firstResult)
        // The same lookup goes on in the new screen, and an old screen's late detach leaves it be.
        val moved = findWeb(second.window.decorView)
        host.detach(first)
        assertEquals(second.window.decorView, moved.rootView)
        answer(moved, page(source = "[C]川", hasEditor = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("[C]川", firstResult?.getOrNull())
        assertNull(moved.parent)
    }

    @Test
    fun aLookupWhoseScreenIsGoneWaitsForTheNextScreenAndEndsWithItsCaller() {
        val first = Robolectric.buildActivity(Activity::class.java).setup().get()
        val second = Robolectric.buildActivity(Activity::class.java).setup().get()
        val host = ChordWikiHost()
        var result: Result<String>? = null
        // No screen yet: it waits instead of failing, so a lookup started during a turn of the phone survives it.
        val waiting = CoroutineScope(Dispatchers.Main).launch { result = runCatching { host.page("https://ja.chordwiki.org/") } }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(result)
        host.attach(first) { ChordWikiBrowser(it, gapMs = 60_000, waitMs = 60_000) }
        shadowOf(Looper.getMainLooper()).idle()
        val page = findWeb(first.window.decorView)
        // The screen goes for good: the page goes with it, and the lookup waits again.
        host.detach(first)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(page.parent)
        assertNull(result)
        host.attach(second) { ChordWikiBrowser(it, gapMs = 60_000, waitMs = 60_000) }
        shadowOf(Looper.getMainLooper()).idle()
        val again = findWeb(second.window.decorView)
        answer(again, page(source = "[G]海", hasEditor = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("[G]海", result?.getOrNull())
        waiting.cancel()

        // Its caller giving up ends it, with no screen to keep it.
        host.detach(second)
        var cancelled: Result<String>? = null
        val giving = CoroutineScope(Dispatchers.Main).launch { cancelled = runCatching { host.page("https://ja.chordwiki.org/") } }
        shadowOf(Looper.getMainLooper()).idle()
        giving.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(cancelled?.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }

    @Test
    fun aCallerGivingUpWhileItsPageIsOpenDoesNotAskAgain() {
        val screen = Robolectric.buildActivity(Activity::class.java).setup().get()
        val host = ChordWikiHost()
        val release = kotlinx.coroutines.CompletableDeferred<String>()
        var asked = 0
        host.attach(screen) { ChordWikiPages { asked++; release.await() } }
        var result: Result<String>? = null
        val caller = CoroutineScope(Dispatchers.Main).launch { result = runCatching { host.page("https://ja.chordwiki.org/") } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, asked)
        caller.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(result?.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        // Its own cancellation isn't a lost screen: nothing opens the page a second time.
        assertEquals(1, asked)
    }

    @Test
    fun addressesUseTheSheetTheEditorAndTheSearch() {
        assertEquals("https://ja.chordwiki.org/wiki.cgi?c=edit&t=Human+System", chordWikiEditUrl("Human System"))
        assertEquals("https://ja.chordwiki.org/search.html?q=Human+System+TM", chordWikiSearchUrl("Human System TM"))
        assertEquals("https://ja.chordwiki.org/wiki/Human+System", chordWikiViewUrl("Human System"))
        assertTrue(chordWikiEditUrl("川の道").contains("%E5%B7%9D"))
    }

    @Test
    fun aScriptResultIsTheStringItReturned() {
        assertNull(jsResult(null))
        assertNull(jsResult("null"))
        assertEquals("{}", jsResult("\"{}\""))
        assertNull(jsResult("not json"))
        assertEquals("", jsResult("\"\""))
        val parsed = chordWikiSeen("""{"href":"https://ja.chordwiki.org/","title":"川","text":"あ","source":"[C]","hasEditor":true,"links":"x"}""")
        assertEquals("[C]", parsed.source)
        assertEquals("x", parsed.links)
        assertTrue(parsed.hasEditor)
    }

    @Test
    fun aLookTellsASheetFromACheckAndFromAPageThatHasntLoaded() {
        val sheet = seen(source = "[C]川", hasEditor = true)
        assertEquals("[C]川", (chordWikiLook(sheet, timedOut = false) as ChordWikiLook.Ready).body)
        // An empty editor is the page, with nothing on it, not a check that failed.
        assertEquals("", (chordWikiLook(seen(source = "", hasEditor = true, text = "Just a moment"), timedOut = true) as ChordWikiLook.Ready).body)
        assertEquals(ChordWikiLook.Waiting, chordWikiLook(seen(href = "about:blank"), timedOut = false))
        assertEquals(ChordWikiLook.Waiting, chordWikiLook(seen(href = ""), timedOut = false))
        assertThrows { chordWikiLook(seen(href = "about:blank"), timedOut = true) }
        assertEquals(ChordWikiLook.Waiting, chordWikiLook(seen(title = "Just a moment...", text = "Checking your browser"), timedOut = false))
        assertEquals(ChordWikiCheck.INTERACTIVE, stopped { chordWikiLook(seen(title = "Click the checkbox to verify you are human", text = "I'm not a robot"), timedOut = false) })
        assertThrows("click") { chordWikiLook(seen(title = "Click the checkbox to verify you are human"), timedOut = true) }
        assertThrows("didn't finish") { chordWikiLook(seen(text = "しばらくお待ちください"), timedOut = true) }
        // Which check it was goes with the error, so the screen can say it.
        assertEquals(ChordWikiCheck.INTERACTIVE, stopped { chordWikiLook(seen(title = "Click the checkbox to verify you are human"), timedOut = true) })
        assertEquals(ChordWikiCheck.AUTOMATIC, stopped { chordWikiLook(seen(text = "しばらくお待ちください"), timedOut = true) })
        val links = "川の道 - 歩く人\thttps://ja.chordwiki.org/wiki/kawa"
        assertEquals(links, (chordWikiLook(seen(links = links), timedOut = false) as ChordWikiLook.Ready).body)
        // The search says so when nothing matches, and that is the page, however much else is on it.
        val nothing = "コード譜検索\n検索条件に一致するものは見つかりませんでした。\n人気の検索ワード: ${"あ".repeat(100)}"
        assertEquals("", (chordWikiLook(seen(text = nothing), timedOut = false) as ChordWikiLook.Ready).body)
        // The menu's own links are on the page before the search has answered. They are not an answer.
        val menu = "[トップ]\thttps://ja.chordwiki.org/\n[閲覧履歴]\thttps://ja.chordwiki.org/wiki.cgi?c=history"
        assertEquals(ChordWikiLook.Waiting, chordWikiLook(seen(links = menu, text = "[トップ]\n[閲覧履歴]"), timedOut = false))
        assertThrows("empty") { chordWikiLook(seen(links = menu, text = "[トップ]\n[閲覧履歴]"), timedOut = true) }
        // A page with words and no answer yet is waited on too, not taken for the answer.
        assertEquals(ChordWikiLook.Waiting, chordWikiLook(seen(title = "", text = "あ".repeat(300)), timedOut = false))
        assertEquals(ChordWikiLook.Waiting, chordWikiLook(seen(text = "short"), timedOut = false))
        assertThrows("empty") { chordWikiLook(seen(text = "short"), timedOut = true) }
        assertEquals(ChordWikiCheck.NONE, chordWikiCheck("川の道", "川の道を歩いていく"))
        assertEquals(ChordWikiCheck.AUTOMATIC, chordWikiCheck("", "人間であることを確認"))
        assertEquals(ChordWikiCheck.AUTOMATIC, chordWikiCheck("", "Enable JavaScript"))
    }

    @Test
    fun searchHitsAreTheSongsListedAndTheArtistsOwnComesFirst() {
        val lines = """
            not a hit
            example - someone	https://example.com/wiki-no
            	https://ja.chordwiki.org/wiki/blank
            川の道	https://ja.chordwiki.org/wiki/bare
            海の歌 - 歩く人	https://ja.chordwiki.org/wiki/umi
            川の道 - 他の人	https://ja.chordwiki.org/wiki/other
            川の道 - 歩く人	https://ja.chordwiki.org/wiki/kawa
        """.trimIndent()
        val hits = chordWikiHits("[閲覧履歴]\thttps://ja.chordwiki.org/wiki.cgi?c=history\n$lines")
        assertEquals(listOf("川の道", "海の歌", "川の道", "川の道"), hits.map { it.title })
        assertEquals("歩く人", hits.last().artist)
        assertEquals("https://ja.chordwiki.org/wiki/kawa", chordWikiBest(hits, "川の道", "歩く人", "Kawa")?.href)
        // No credit sits ahead of a different singer, and a different song is never the one.
        assertEquals("https://ja.chordwiki.org/wiki/bare", chordWikiBest(hits, "川の道", "誰も", "川の道")?.href)
        assertNull(chordWikiBest(hits, "ない", "歩く人", "ない"))

        val html = """
            <a href="/elsewhere">elsewhere</a>
            <a class="hit" href="https://ja.chordwiki.org/wiki.cgi?c=view&amp;t=Lemon">Lemon - 誰か</a>
            <a href="https://ja.chordwiki.org/wiki/kawa">川の道 - 歩く人</a>
        """.trimIndent()
        assertEquals(listOf("Lemon", "川の道"), chordWikiHits(html).map { it.title })
        assertTrue(chordWikiHits(html).first().href.contains("&"))
        assertEquals("誰か", chordWikiHits(html).first().artist)
        // The title we were given doesn't match. The song's other name does, and that sheet is the one.
        val hitsByOtherName = listOf(
            ChordWikiHit("別の歌", "歩く人", "https://ja.chordwiki.org/wiki/other"),
            ChordWikiHit("川の道", "歩く人", "https://ja.chordwiki.org/wiki/kawa")
        )
        assertEquals("https://ja.chordwiki.org/wiki/kawa", chordWikiBest(hitsByOtherName, "Kawa", "歩く人", "川の道")?.href)
        // No credit still beats another singer when that other sheet is listed first.
        val blankAfterSomeoneElse = listOf(
            ChordWikiHit("川の道", "他の人", "https://ja.chordwiki.org/wiki/other"),
            ChordWikiHit("川の道", "", "https://ja.chordwiki.org/wiki/bare")
        )
        assertEquals("https://ja.chordwiki.org/wiki/bare", chordWikiBest(blankAfterSomeoneElse, "川の道", "歩く人", "川の道")?.href)
    }

    @Test
    fun aHitIsNamedByItsAddressWhenItsTextIsCutShortOrLeadsWithCredits() {
        // ChordWiki cuts a long link's text with "...", and a credit can come before the title.
        // The address always spells the page's own name, with a plus for a space.
        val lines = """
            キラッ！満開スマイル (アニメ「アイドルマスター シンデレラ ...	https://ja.chordwiki.org/wiki/%E3%82%AD%E3%83%A9%E3%83%83%EF%BC%81%E6%BA%80%E9%96%8B%E3%82%B9%E3%83%9E%E3%82%A4%E3%83%AB
            三浦徳子 作曲：八神純子 - 夜空のイヤリング （歌 - ChordWiki	https://ja.chordwiki.org/wiki/%E5%A4%9C%E7%A9%BA%E3%81%AE%E3%82%A4%E3%83%A4%E3%83%AA%E3%83%B3%E3%82%B0
            Human System	https://ja.chordwiki.org/wiki.cgi?c=view&t=Human+System
            Odd	https://ja.chordwiki.org/wiki/%zz
        """.trimIndent()
        val hits = chordWikiHits(lines)
        assertEquals(listOf("キラッ！満開スマイル", "夜空のイヤリング", "Human System", "Odd"), hits.map { it.page })
        assertEquals("キラッ！満開スマイル", chordWikiBest(hits, "キラッ! 満開スマイル", "島村卯月", "キラッ! 満開スマイル (GAME VERSION)", listOf("キラッ！満開スマイル"))?.page)
        assertEquals("夜空のイヤリング", chordWikiBest(hits, "夜空のイヤリング", "八神純子", "夜空のイヤリング")?.page)
    }

    @Test
    fun aCreditAfterTheTitleDoesNotHideTheSong() {
        // Seen on a phone: "夜に駆ける" is listed as "夜に駆ける （歌：YOASOBI 作詞・作曲・編曲：Ayase）", and that is also its address.
        val lines = """
            夜に駆けるよ （歌：誰か 作詞・作曲：誰か） - ChordWiki	https://ja.chordwiki.org/wiki/yorunikakeruyo
            夜に駆ける （歌：YOASOBI 作詞・作曲・編曲：Ayase） - ChordWiki	https://ja.chordwiki.org/wiki/%E5%A4%9C%E3%81%AB%E9%A7%86%E3%81%91%E3%82%8B%20%EF%BC%88%E6%AD%8C%EF%BC%9AYOASOBI%20%E4%BD%9C%E8%A9%9E%E3%83%BB%E4%BD%9C%E6%9B%B2%E3%83%BB%E7%B7%A8%E6%9B%B2%EF%BC%9AAyase%EF%BC%89
            夜に駆ける (Live) - ChordWiki	https://ja.chordwiki.org/wiki/live
        """.trimIndent()
        val hits = chordWikiHits(lines)
        assertEquals("夜に駆ける （歌：YOASOBI 作詞・作曲・編曲：Ayase）", chordWikiBest(hits, "夜に駆ける", "YOASOBI", "夜に駆ける")?.title)
        // Another song with the same start, and a live take, are still not it.
        assertNull(chordWikiBest(hits.take(1) + hits.drop(2), "夜に駆ける", "YOASOBI", "夜に駆ける"))
        // A credit after the name works when the name was the one that came with a credit too.
        assertEquals("夜に駆けるよ （歌：誰か 作詞・作曲：誰か）", chordWikiBest(hits, "夜に駆けるよ", "誰か", "夜に駆けるよ")?.title)
    }

    @Test
    fun aCreditMayNameSomeoneInBracketsOfTheirOwn() {
        val hits = chordWikiHits("夜に駆ける （歌：YOASOBI（ヨアソビ） 作詞・作曲・編曲：Ayase） - ChordWiki\thttps://ja.chordwiki.org/wiki/yoasobi")
        assertEquals("夜に駆ける （歌：YOASOBI（ヨアソビ） 作詞・作曲・編曲：Ayase）", chordWikiBest(hits, "夜に駆ける", "YOASOBI", "夜に駆ける")?.title)
        // One that never closes the name's bracket.
        val unclosed = chordWikiHits("夜に駆ける （歌：YOASOBI（ヨアソビ 作詞・作曲・編曲：Ayase） - ChordWiki\thttps://ja.chordwiki.org/wiki/unclosed")
        assertEquals("夜に駆ける （歌：YOASOBI（ヨアソビ 作詞・作曲・編曲：Ayase）", chordWikiBest(unclosed, "夜に駆ける", "YOASOBI", "夜に駆ける")?.title)
    }

    @Test
    fun theBrowserReadsTheEditorFromBehindTheScreen() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        // Looked at through a deferred, so a lookup that never settles fails the test rather than hanging the run.
        val nowhere = CompletableDeferred<Result<String>>()
        CoroutineScope(Dispatchers.Main).launch {
            nowhere.complete(runCatching { ChordWikiBrowser(activity, screen = { null }).page("https://ja.chordwiki.org/") })
        }
        shadowOf(Looper.getMainLooper()).idle()
        val error = nowhere.within().exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(checkNotNull(checkNotNull(error) { "Expected error to be non-null" }.message) { "Expected error.message to be non-null" }.contains("nowhere"))
        val root = activity.window.decorView as ViewGroup
        CookieManager.getInstance().setAcceptCookie(false)
        val done = open(activity, gapMs = 20, waitMs = 10_000)
        val web = findWeb(root)
        assertEquals(0f, web.alpha)
        assertEquals(0, root.indexOfChild(web))
        assertFalse(web.isClickable)
        assertFalse(web.isFocusable)
        assertFalse(web.isFocusableInTouchMode)
        assertTrue(CookieManager.getInstance().acceptCookie())
        assertTrue(web.settings.javaScriptEnabled)
        assertTrue(web.settings.domStorageEnabled)
        assertTrue(web.settings.loadsImagesAutomatically)
        assertFalse(web.settings.blockNetworkImage)
        assertNull(shadowOf(web).webViewClient.shouldInterceptRequest(web, resource("https://ja.chordwiki.org/icon.png", "image/png")))
        assertFalse(web.settings.userAgentString.orEmpty().contains("Macintosh"))
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, web.importantForAccessibility)
        assertEquals("https://ja.chordwiki.org/wiki.cgi?c=edit", shadowOf(web).lastLoadedUrl)
        answer(web, page(source = "[C]川の道", hasEditor = true))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        assertEquals("[C]川の道", done.within().getOrThrow())
        assertNull(web.parent)
    }

    @Test
    @Config(shadows = [ClickableInitiallyWebView::class])
    fun hiddenBrowserClearsClickableBeforeLoading() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        val done = open(activity, gapMs = 20, waitMs = 10_000)
        val web = findWeb(root)
        assertFalse(web.isClickable)
        answer(web, page(source = "[C]川の道", hasEditor = true))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        assertEquals("[C]川の道", done.within().getOrThrow())
    }

    @Test
    fun wordsSeparateAutomaticChecksFromCheckboxes() {
        val automatic = chordWikiSeen("""{"href":"https://ja.chordwiki.org/","title":"Just a moment..."}""")
        val interactive = chordWikiSeen("""{"href":"https://ja.chordwiki.org/","title":"Just a moment...","text":"Click the checkbox"}""")
        assertEquals(ChordWikiLook.Waiting, chordWikiLook(automatic, false))
        assertEquals(ChordWikiCheck.AUTOMATIC, stopped { chordWikiLook(automatic, true) })
        assertEquals(ChordWikiCheck.INTERACTIVE, stopped { chordWikiLook(interactive, false) })
        assertEquals(ChordWikiCheck.NONE, chordWikiCheck("", "cf-turnstile"))
    }

    @Test
    fun genericVerificationTextDoesNotProveThatAClickIsNeeded() {
        for (words in listOf("The site needs to verify you are human before proceeding. Please enable JavaScript and cookies", "人間であることを確認しています")) {
            val seen = chordWikiSeen(org.json.JSONObject().put("href", "https://ja.chordwiki.org/").put("text", words).toString())
            assertEquals(ChordWikiLook.Waiting, chordWikiLook(seen, false))
            assertEquals(ChordWikiCheck.AUTOMATIC, stopped { chordWikiLook(seen, true) })
        }
    }

    @Test
    fun theSitesChallengeProviderCanLoadItsScriptAndFrame() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val job = CoroutineScope(Dispatchers.Main).launch {
            ChordWikiBrowser(activity, gapMs = 60_000).page("https://ja.chordwiki.org/")
        }
        shadowOf(Looper.getMainLooper()).idle()
        val web = findWeb(activity.window.decorView)
        val client = shadowOf(web).webViewClient
        assertNull(client.shouldInterceptRequest(web, resource("https://challenges.cloudflare.com/turnstile/v0/api.js", "*/*")))
        assertFalse(client.shouldOverrideUrlLoading(web, resource("https://challenges.cloudflare.com/turnstile/", "text/html")))
        assertTrue(client.shouldInterceptRequest(web, resource("https://challenges.cloudflare.com.evil.example/api.js", "*/*")) != null)
        job.cancel()
    }

    @Test
    fun theBrowserUpdatesTheLookupCheckAndClearsItForAReadyEditor() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val observation = WikiObservation().apply { check = ChordWikiCheck.AUTOMATIC }
        val done = CompletableDeferred<Result<String>>()
        val job = CoroutineScope(Dispatchers.Main + observation).launch {
            done.complete(runCatching { ChordWikiBrowser(activity, gapMs = 60_000).page("https://ja.chordwiki.org/") })
        }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(ChordWikiCheck.NONE, observation.check)
            val web = findWeb(activity.window.decorView)
            answer(web, page(title = "Just a moment..."))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(ChordWikiCheck.AUTOMATIC, observation.check)
            // Cloudflare may also inject its script into an ordinary editor page.
            val editor = JSONObject().put("href", "https://ja.chordwiki.org/wiki.cgi?c=edit")
                .put("hasEditor", true).put("source", "[C]架空の歌")
            answer(web, JSONObject.quote(editor.toString()))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("[C]架空の歌", done.within().getOrThrow())
            assertEquals(ChordWikiCheck.NONE, observation.check)
        } finally {
            job.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun pagesWaitForThePreviousPageToClose() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        val browser = ChordWikiBrowser(activity, gapMs = 60_000)
        val first = CoroutineScope(Dispatchers.Main).launch { browser.page("https://ja.chordwiki.org/first") }
        shadowOf(Looper.getMainLooper()).idle()
        val web = findWeb(root)
        val second = CoroutineScope(Dispatchers.Main).launch { browser.page("https://ja.chordwiki.org/second") }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("https://ja.chordwiki.org/first", shadowOf(findWeb(root)).lastLoadedUrl)
        first.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(web.parent)
        assertEquals("https://ja.chordwiki.org/second", shadowOf(findWeb(root)).lastLoadedUrl)
        second.cancel()
    }

    @Test
    fun interactiveCheckStopsBeforeThePageDeadline() {
        assertEquals(ChordWikiCheck.INTERACTIVE, stopped {
            chordWikiLook(seen(title = "Click the checkbox to verify you are human"), timedOut = false)
        })
    }

    @Test
    @Config(shadows = [AssetsBlockedInitiallyWebView::class])
    fun pageAssetsAreEnabledBeforeTheFirstLoad() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val job = CoroutineScope(Dispatchers.Main).launch { ChordWikiBrowser(activity, gapMs = 60_000).page("https://ja.chordwiki.org/") }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val web = findWeb(activity.window.decorView)
            val recorded = shadowOf(web) as AssetsBlockedInitiallyWebView
            assertEquals(true to false, recorded.imagesAtLoad)
        } finally {
            job.cancel()
        }
    }

    @Test
    @Config(shadows = [AssetsBlockedInitiallyWebView::class])
    fun pageObserverIsInstalledBeforeTheFirstLoad() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val probe = WikiObservation()
        val browser = ChordWikiBrowser(activity, gapMs = 60_000, onPageCreated = { web, observation ->
            (shadowOf(web) as AssetsBlockedInitiallyWebView).observerInstalled = observation === probe
        })
        val other = CoroutineScope(Dispatchers.Main + WikiObservation()).launch {
            browser.page("https://ja.chordwiki.org/other")
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false, (shadowOf(findWeb(activity.window.decorView)) as AssetsBlockedInitiallyWebView).observerAtLoad)
        other.cancel()
        val job = CoroutineScope(Dispatchers.Main + probe).launch { browser.page("https://ja.chordwiki.org/") }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val recorded = shadowOf(findWeb(activity.window.decorView)) as AssetsBlockedInitiallyWebView
            assertEquals(true, recorded.observerAtLoad)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun verificationResourcesReachTheAllowedHostsWhateverTheirType() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val job = CoroutineScope(Dispatchers.Main).launch { ChordWikiBrowser(activity, gapMs = 60_000).page("https://ja.chordwiki.org/") }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val web = findWeb(activity.window.decorView)
            val client = shadowOf(web).webViewClient
            for ((url, accept) in listOf(
                "https://challenges.cloudflare.com/cdn-cgi/challenge-platform/h/b/ci/fixture" to "image/*",
                "https://challenges.cloudflare.com/fixture.woff2" to "font/woff2",
                "https://ja.chordwiki.org/fixture.PNG?v=1" to "image/png",
                "https://ja.chordwiki.org/fixture?id=1" to "image/avif,image/webp,*/*",
            )) assertNull(url, client.shouldInterceptRequest(web, resource(url, accept)))
            assertTrue(client.shouldInterceptRequest(web, resource("https://tracker.example/fixture.png", "image/png")) != null)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun theCheckMayBuildItsFramesFromAddresslessPagesButTheHiddenPageGoesNowhereElse() {
        fun may(url: String) = chordWikiMayNavigate(Uri.parse(url))
        for (url in listOf("about:blank", "about:srcdoc", "blob:https://challenges.cloudflare.com/1-2", "data:text/html,x", "javascript:void(0)",
            "https://ja.chordwiki.org/wiki/x", "https://brunhild.challenges.cloudflare.com/x", "ABOUT:blank")) assertTrue(url, may(url))
        for (url in listOf("https://tracker.example/", "http://ja.chordwiki.org/", "intent://scan/#Intent;scheme=zxing;end", "market://details?id=x",
            "file:///sdcard/x", "tel:123", "content://x/y")) assertFalse(url, may(url))
    }

    @Test
    fun theCheckMayReachItsOwnSubdomainsAndNoLookAlike() {
        fun allowed(url: String) = chordWikiAllowed(Uri.parse(url))
        // Measured on a phone: every blocked request of a check that never ended went here.
        assertTrue(allowed("https://brunhild.challenges.cloudflare.com/cdn-cgi/challenge-platform/h/b/orchestrate"))
        assertTrue(allowed("https://Brunhild.Challenges.Cloudflare.com/x"))
        for (url in listOf(
            "https://cloudflare.com/x",
            "https://challenges.cloudflare.com.evil.example/x",
            "https://evilchallenges.cloudflare.com/x",
            "https://brunhild.challenges.cloudflare.com:8443/x",
            "http://brunhild.challenges.cloudflare.com/x",
            "https://static.cloudflareinsights.com/beacon.min.js",
        )) assertFalse(url, allowed(url))
    }

    @Test
    fun aSearchPageMayReachGoogleCustomSearchWhichListsItsHitsAndNothingElseOfGoogle() {
        fun allowed(url: String) = chordWikiAllowed(Uri.parse(url))
        // Measured in a browser: the hits of search.html are drawn by these two hosts' scripts.
        assertTrue(allowed("https://cse.google.com/cse.js?cx=partner"))
        assertTrue(allowed("https://www.google.com/cse/element/v1?rsz=filtered_cse"))
        assertTrue(allowed("https://WWW.Google.com/cse/static/element/x.css"))
        // Its ads, analytics, pictures and every look-alike stay blocked.
        for (url in listOf(
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://www.googletagmanager.com/gtag/js",
            "https://encrypted-tbn0.gstatic.com/images?q=1",
            "https://clients1.google.com/complete/search",
            "https://www.google.com.evil.example/cse",
            "http://www.google.com/cse",
            "https://www.google.com:8443/cse",
            "https://google.com/",
            "data:text/plain,hello",
        )) assertFalse(url, allowed(url))
    }

    @Test
    fun hiddenPageFiltersUnrelatedInterceptedHosts() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val job = CoroutineScope(Dispatchers.Main).launch {
            ChordWikiBrowser(activity, gapMs = 60_000).page("https://ja.chordwiki.org/")
        }
        shadowOf(Looper.getMainLooper()).idle()
        val web = findWeb(activity.window.decorView)
        val client = shadowOf(web).webViewClient
        assertTrue(client.shouldInterceptRequest(web, resource("https://tracker.example/script.js", "*/*")) != null)
        assertNull(client.shouldInterceptRequest(web, resource("https://ja.chordwiki.org/icon.png", "image/png")))
        assertTrue(client.shouldOverrideUrlLoading(web, resource("https://tracker.example/", "text/html")))
        assertFalse(client.shouldOverrideUrlLoading(web, resource("https://ja.chordwiki.org/wiki/test", "text/html")))
        assertTrue(client.shouldInterceptRequest(web, resource("https://ja.chordwiki.org.evil.example/app.js", "*/*")) != null)
        assertTrue(client.shouldInterceptRequest(web, resource("http://ja.chordwiki.org/app.js", "*/*")) != null)
        assertNull(client.shouldInterceptRequest(web, resource("https://ja.chordwiki.org:443/app.js", "*/*")))
        assertTrue(client.shouldInterceptRequest(web, resource("https://ja.chordwiki.org:8443/app.js", "*/*")) != null)
        job.cancel()
    }

    @Test
    @Config(shadows = [AssetsBlockedInitiallyWebView::class])
    fun aMeasurementKeepsTheAllowedPagesResourcesAvailable() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val asked = mutableListOf<String>()
        val done = CompletableDeferred<Result<String>>()
        CoroutineScope(Dispatchers.Main).launch {
            done.complete(runCatching {
                ChordWikiBrowser(activity, gapMs = 20, waitMs = 10_000, onRequest = { asked += it })
                    .page("https://ja.chordwiki.org/wiki.cgi?c=edit")
            })
        }
        shadowOf(Looper.getMainLooper()).idle()
        val web = findWeb(activity.window.decorView)
        assertTrue(web.settings.loadsImagesAutomatically)
        assertFalse(web.settings.blockNetworkImage)
        val client = shadowOf(web).webViewClient
        asked.clear()
        val picture = resource("https://ja.chordwiki.org/icon.png", "image/png")
        val font = resource("https://ja.chordwiki.org/face.woff2", "font/woff2")
        val document = resource("https://ja.chordwiki.org/wiki.cgi?c=edit", "text/html")
        assertNull(client.shouldInterceptRequest(web, picture))
        assertNull(client.shouldInterceptRequest(web, font))
        assertTrue(client.shouldInterceptRequest(web, document) == null)
        assertEquals(
            listOf("https://ja.chordwiki.org/icon.png", "https://ja.chordwiki.org/face.woff2", "https://ja.chordwiki.org/wiki.cgi?c=edit"),
            asked
        )
        answer(web, page(source = "[C]川の道", hasEditor = true))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        assertEquals("[C]川の道", done.within().getOrThrow())
    }

    @Test
    fun aPageThatNeverArrivesAndACheckAPersonMustClickAreGivenUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        var clock = 0L
        val stalled = open(activity, now = { clock }, gapMs = 60_000, waitMs = 10)
        clock = 20
        answer(findWeb(root), null)
        shadowOf(Looper.getMainLooper()).idle()
        val stalledError = stalled.within().exceptionOrNull()
        assertTrue(stalledError is IOException && checkNotNull(stalledError.message) { "Expected stalledError.message to be non-null" }.contains("didn't finish loading"))

        clock = 0
        val garbage = open(activity, now = { clock }, gapMs = 60_000, waitMs = 10)
        clock = 20
        answer(findWeb(root), JSONObject.quote("not an object"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(garbage.within().exceptionOrNull() is IOException)

        clock = 0
        val checking = open(activity, now = { clock }, gapMs = 60_000, waitMs = 10)
        clock = 20
        answer(findWeb(root), page(title = "Just a moment...", text = "Checking your browser"))
        shadowOf(Looper.getMainLooper()).idle()
        val check = checking.within().exceptionOrNull()
        assertTrue(check is IOException && checkNotNull(check.message) { "Expected check.message to be non-null" }.contains("didn't finish"))

        clock = 0
        val clicked = open(activity, now = { clock }, gapMs = 60_000, waitMs = 10)
        clock = 20
        answer(findWeb(root), page(title = "Click the checkbox to verify you are human", text = "cf-turnstile"))
        shadowOf(Looper.getMainLooper()).idle()
        val click = clicked.within().exceptionOrNull()
        assertTrue(click is IOException && checkNotNull(click.message) { "Expected click.message to be non-null" }.contains("click"))
    }

    @Test
    fun aPageThatIsStillLoadingIsReadWhenItArrives() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        var clock = 0L
        val done = open(activity, now = { clock }, gapMs = 20, waitMs = 10_000)
        val web = findWeb(root)
        answer(web, page(href = "about:blank"))
        // Not timed out, so it waits and asks again, then the editor is there.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        shadowOf(web).lastEvaluatedJavascriptCallback.onReceiveValue(page(source = "[C]川", hasEditor = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("[C]川", done.within().getOrThrow())
        assertNull(web.parent)
    }

    /** onPageFinished never runs. The delayed look still reads the editor. */
    @Test
    fun aPageThatNeverFinishesLoadingIsStillRead() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        val done = open(activity, gapMs = 20, waitMs = 10_000)
        val web = findWeb(root)
        assertNull(shadowOf(web).lastEvaluatedJavascriptCallback)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        val script = shadowOf(web).lastEvaluatedJavascript
        assertTrue(script, script.orEmpty().contains("textarea"))
        shadowOf(web).lastEvaluatedJavascriptCallback.onReceiveValue(page(source = "[C]川", hasEditor = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("[C]川", done.within().getOrThrow())
    }

    /**
     * A check that hasn't used up the wait is asked again, from a clock that didn't start at zero.
     * Exactly the wait, and it gives up.
     */
    @Test
    fun aCheckThatHasNotTimedOutIsAskedAgain() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        var clock = 100L
        val done = open(activity, now = { clock }, gapMs = 20, waitMs = 10)
        val web = findWeb(root)
        answer(web, page(title = "Just a moment...", text = "Checking your browser"))
        val first = shadowOf(web).lastEvaluatedJavascriptCallback
        assertFalse(done.isCompleted)
        // Five milliseconds in. Adding the clock to the start would already call this too late.
        clock = 105
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        val second = shadowOf(web).lastEvaluatedJavascriptCallback
        assertTrue(first !== second)
        second.onReceiveValue(page(title = "Just a moment...", text = "Checking your browser"))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(done.isCompleted)
        clock = 110
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        val third = shadowOf(web).lastEvaluatedJavascriptCallback
        assertTrue(second !== third)
        third.onReceiveValue(page(title = "Just a moment...", text = "Checking your browser"))
        shadowOf(Looper.getMainLooper()).idle()
        val error = done.within().exceptionOrNull()
        assertTrue(error is IOException && checkNotNull(error.message) { "Expected error.message to be non-null" }.contains("didn't finish"))
    }

    @Test
    fun aResultAfterThePageIsGoneIsIgnored() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        val job = CoroutineScope(Dispatchers.Main).launch { ChordWikiBrowser(activity, gapMs = 60_000, waitMs = 60_000).page("https://ja.chordwiki.org/") }
        shadowOf(Looper.getMainLooper()).idle()
        val web = findWeb(root)
        shadowOf(web).webViewClient.onPageFinished(web, shadowOf(web).lastLoadedUrl)
        val callback = shadowOf(web).lastEvaluatedJavascriptCallback
        job.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        callback.onReceiveValue(page(source = "[C]川", hasEditor = true))
        assertNull(web.parent)
        assertTrue(job.isCancelled)
    }

    @Test
    @Config(shadows = [StopCountingWebView::class])
    fun closingTheLookupRemovesThePage() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        val job = CoroutineScope(Dispatchers.Main).launch { ChordWikiBrowser(activity, gapMs = 60_000, waitMs = 60_000).page("https://ja.chordwiki.org/") }
        shadowOf(Looper.getMainLooper()).idle()
        val web = findWeb(root)
        job.cancel()
        // On the main thread already, so it goes at once: put off to a later turn, it would put itself off again, for good.
        assertNull(web.parent)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(web).wasDestroyCalled())
        assertTrue((shadowOf(web) as StopCountingWebView).stopped)
    }

    @Test
    @Config(shadows = [FlushCountingCookies::class])
    fun aFinishedLookupSavesTheCookiesItWasGiven() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val done = open(activity, gapMs = 20, waitMs = 10_000)
        val web = findWeb(activity.window.decorView)
        assertEquals(0, FlushCountingCookies.flushes)
        answer(web, page(source = "[C]川の道", hasEditor = true))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        assertEquals("[C]川の道", done.within().getOrThrow())
        // A check the page passed for us is kept for the next lookup, not lost with the process.
        assertEquals(1, FlushCountingCookies.flushes)
    }

    @Test
    fun allowedPageResourcesAreNotBlockedByTheirHeadersOrNames() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val job = CoroutineScope(Dispatchers.Main).launch {
            ChordWikiBrowser(activity, gapMs = 20, waitMs = 10_000).page("https://ja.chordwiki.org/wiki.cgi?c=edit")
        }
        shadowOf(Looper.getMainLooper()).idle()
        val web = findWeb(activity.window.decorView)
        val client = shadowOf(web).webViewClient
        fun skipped(url: String, accept: String?) = client.shouldInterceptRequest(web, resource(url, accept)) != null
        // Extensionless images and fonts can be part of a verification page.
        assertFalse(skipped("https://ja.chordwiki.org/cover?id=3", "image/avif,image/webp,*/*"))
        assertFalse(skipped("https://ja.chordwiki.org/face?id=3", "font/woff2"))
        // A file extension alone does not make a resource optional.
        assertFalse(skipped("https://ja.chordwiki.org/LOGO.PNG?v=2", "*/*"))
        assertFalse(skipped("https://ja.chordwiki.org/face.woff", null))
        // Documents, styles and scripts follow the same origin policy.
        assertFalse(skipped("https://ja.chordwiki.org/wiki.cgi?c=edit", "text/html,application/xhtml+xml,image/avif,image/webp,*/*;q=0.8"))
        assertFalse(skipped("https://ja.chordwiki.org/site.css", null))
        assertFalse(skipped("https://ja.chordwiki.org/app.js", "*/*"))
        job.cancel()
    }

    /**
     * The first look already ran. A page that is still waiting has to ask again on its own,
     * or the editor that arrives later is never read.
     */
    @Test
    fun aPageThatIsStillWaitingIsAskedAgainOnItsOwn() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        var clock = 100L
        val done = open(activity, now = { clock }, gapMs = 20, waitMs = 10_000)
        val web = findWeb(root)
        web.webViewClient = WebViewClient()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        val first = shadowOf(web).lastEvaluatedJavascriptCallback
        first.onReceiveValue(page(href = "about:blank"))
        assertFalse(done.isCompleted)
        clock = 105
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
        val second = shadowOf(web).lastEvaluatedJavascriptCallback
        assertTrue(first !== second)
        second.onReceiveValue(page(source = "[C]川", hasEditor = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("[C]川", done.within().getOrThrow())
    }

    /** No injected clock. The phone's own clock is what decides the page took too long. */
    @Test
    fun thePhonesOwnClockGivesUpWhenThePageNeverAnswers() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = activity.window.decorView as ViewGroup
        val done = CompletableDeferred<Result<String>>()
        val browser = ChordWikiBrowser(activity, gapMs = 10, waitMs = 40)
        CoroutineScope(Dispatchers.Main).launch { done.complete(runCatching { browser.page("https://ja.chordwiki.org/wiki.cgi?c=edit") }) }
        shadowOf(Looper.getMainLooper()).idle()
        val web = findWeb(root)
        web.webViewClient = WebViewClient()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        val callback = shadowOf(web).lastEvaluatedJavascriptCallback
        callback.onReceiveValue(page(title = "Just a moment...", text = "Checking your browser"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(done.isCompleted)
        val error = done.within().exceptionOrNull()
        assertTrue(error is IOException && checkNotNull(error.message) { "Expected error.message to be non-null" }.contains("didn't finish"))
    }

    /** ChordFinder cancels ChordWiki from a worker when another site already has the sheet. */
    @Test
    fun cancellingFromAnotherThreadRemovesThePage() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val decor = activity.window.decorView as ViewGroup
        val root = object : FrameLayout(activity) {
            override fun removeView(child: View) {
                check(Looper.myLooper() == Looper.getMainLooper()) { "wrong thread" }
                super.removeView(child)
            }
        }
        decor.addView(root)
        val job = CoroutineScope(Dispatchers.Main).launch {
            ChordWikiBrowser(activity, screen = { root }, gapMs = 60_000, waitMs = 60_000).page("https://ja.chordwiki.org/")
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(findWebOrNull(root) != null)
        var failed: Throwable? = null
        val finished = CountDownLatch(1)
        Thread {
            try {
                runBlocking {
                    job.cancel()
                    job.join()
                }
            } catch (e: Throwable) {
                failed = e
            } finally {
                finished.countDown()
            }
        }.start()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!finished.await(20, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
        }
        shadowOf(Looper.getMainLooper()).idle()
        if (!finished.await(0, TimeUnit.MILLISECONDS)) fail("cancel did not finish")
        if (failed != null) fail(failed.toString())
        assertNull(findWebOrNull(root))
    }

    private fun resource(url: String, accept: String?): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl() = Uri.parse(url)
        override fun isForMainFrame() = false
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = if (accept == null) emptyMap() else mapOf("Accept" to accept)
    }

    private fun open(activity: Activity, gapMs: Long, waitMs: Long, now: () -> Long = { 0L }): CompletableDeferred<Result<String>> {
        val done = CompletableDeferred<Result<String>>()
        val browser = ChordWikiBrowser(activity, now = now, gapMs = gapMs, waitMs = waitMs)
        CoroutineScope(Dispatchers.Main).launch { done.complete(runCatching { browser.page("https://ja.chordwiki.org/wiki.cgi?c=edit") }) }
        shadowOf(Looper.getMainLooper()).idle()
        return done
    }

    /** The result, or a failure within seconds. A lookup that never settles must not hang the run. */
    private fun <T> CompletableDeferred<T>.within(): T = runBlocking { withTimeout(2_000) { await() } }

    private fun answer(web: WebView, value: String?) {
        // Robolectric only runs the page callbacks on the next load after this is set, and posts them.
        // Calling the client here is the same moment, without a second load.
        shadowOf(web).webViewClient.onPageFinished(web, shadowOf(web).lastLoadedUrl)
        shadowOf(web).lastEvaluatedJavascriptCallback.onReceiveValue(value)
    }

    private fun page(title: String = "川の道", text: String = "川の道", source: String = "", hasEditor: Boolean = false, href: String = "https://ja.chordwiki.org/wiki.cgi?c=edit"): String =
        JSONObject.quote(JSONObject().put("href", href).put("title", title).put("text", text).put("source", source).put("hasEditor", hasEditor).put("links", "").toString())

    private fun findWeb(view: View): WebView = findWebOrNull(view) ?: error("no web view")

    private fun findWebOrNull(view: View): WebView? = when (view) {
        is WebView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findWebOrNull(view.getChildAt(it)) }
        else -> null
    }

    private fun seen(href: String = "https://ja.chordwiki.org/", title: String = "川", text: String = "", source: String = "", hasEditor: Boolean = false, links: String = "") =
        ChordWikiSeen(href, title, text, source, hasEditor, links)

    /** The check that stopped [block]. */
    private fun stopped(block: () -> Unit): ChordWikiCheck? = try {
        block()
        null
    } catch (e: ChordWikiStopped) {
        e.check
    }

    private fun assertThrows(part: String = "ChordWiki", block: () -> Unit) {
        try {
            block()
            fail()
        } catch (e: IOException) {
            assertTrue(e.message, part in checkNotNull(e.message) { "Expected e.message to be non-null" })
        }
    }
}

/** A web view that remembers it was told to stop loading, which Robolectric's doesn't. */
@Implements(WebView::class)
class StopCountingWebView : ShadowWebView() {
    var stopped = false

    @Implementation
    fun stopLoading() {
        stopped = true
    }
}

/** A cookie jar that counts how often it was saved to disk, which Robolectric's doesn't. */
@Implements(CookieManager::class)
class FlushCountingCookies {
    companion object {
        var flushes = 0
        private val jar = object : RoboCookieManager() {
            override fun flush() {
                flushes++
            }
        }

        @Implementation
        @JvmStatic
        fun getInstance(): CookieManager = jar

        @Resetter
        @JvmStatic
        fun reset() {
            flushes = 0
        }
    }
}

/** Start with both switches blocking assets, then record the settings when loadUrl is called. */
@Implements(WebView::class)
class AssetsBlockedInitiallyWebView : ShadowWebView() {
    var imagesAtLoad: Pair<Boolean, Boolean>? = null
        private set
    var observerInstalled = false
    var observerAtLoad = false
        private set
    private var initialized = false

    @Implementation
    override fun getSettings(): android.webkit.WebSettings {
        val settings = super.getSettings()
        if (!initialized) {
            initialized = true
            settings.loadsImagesAutomatically = false
            settings.blockNetworkImage = true
        }
        return settings
    }

    @Implementation
    override fun loadUrl(url: String) {
        val settings = getSettings()
        imagesAtLoad = settings.loadsImagesAutomatically to settings.blockNetworkImage
        observerAtLoad = observerInstalled
        super.loadUrl(url)
    }
}

/** A web view that starts clickable, as Chromium WebView does on Android. */
@Implements(WebView::class)
class ClickableInitiallyWebView : ShadowWebView() {
    private var markedClickable = false

    @Implementation
    override fun getSettings(): android.webkit.WebSettings {
        if (!markedClickable) {
            markedClickable = true
            realView.isClickable = true
        }
        return super.getSettings()
    }
}
