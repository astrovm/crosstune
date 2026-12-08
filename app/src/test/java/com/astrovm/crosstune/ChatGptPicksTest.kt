package com.astrovm.crosstune

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/** Signed in with ChatGPT, the screen's own matcher asks it which result is a song named otherwise. */
@RunWith(RobolectricTestRunner::class)
class ChatGptPicksTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private val openAi = FakeOpenAi(System::currentTimeMillis)
    private var controller: ActivityController<MainActivity>? = null

    @Before
    fun setUp() {
        // ChatGPT's answers are asked and closed away from the main thread, as Android requires, so the
        // network keeps its own threads here and the test waits for what they find.
        MainActivity.httpClientFactory = { fake.client() }
        MainActivity.systemDispatcher = Dispatchers.Unconfined
        MainActivity.lookupDispatcher = Dispatchers.Unconfined
        MainActivity.checksForUpdates = { false }
        MainActivity.shellFactory = { emptyList() }
        MainActivity.musicBrainzGapMs = 0
        MainActivity.lookAheadLyrics = false
        prefs().edit().clear().putBoolean("setup_complete", true).putString("default_target", "YOUTUBE_MUSIC").commit()
        // What an earlier test found for a song would be found again without asking.
        listOf("lookups.json", "musicbrainz.json").forEach { File(app.cacheDir, it).delete() }
    }

    @After
    fun tearDown() {
        controller?.destroyAndSettle()
        MainActivity.httpClientFactory = ::httpClient
        MainActivity.systemDispatcher = Dispatchers.Default
        MainActivity.lookupDispatcher = Dispatchers.IO
        MainActivity.checksForUpdates = ::looksForUpdates
        MainActivity.shellFactory = { listOf(ShizukuShell(), RootShell()) }
        MainActivity.musicBrainzGapMs = MusicBrainz.ASK_GAP_MS
        MainActivity.lookAheadLyrics = true
        File(app.noBackupFilesDir, "chatgpt.json").delete()
    }

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun model() = ViewModelProvider(checkNotNull(controller).get())[MainViewModel::class.java]

    /** Signed in before Crosstune opens, as ChatGPT's own sign-in leaves it. */
    private fun signIn() {
        val file = File(app.noBackupFilesDir, "chatgpt.json").apply { delete() }
        fake.handler = { request -> openAi.answer(request) ?: FakeSpotify.html(request, "") }
        val result = runBlocking {
            ChatGpt(fake.client(), file, app.packageName).signIn(open = { url ->
                openAi.authorize = url.toHttpUrl()
                thread { openAi.comeBack() }
            })
        }
        assertEquals(ChatGptSignInResult.SIGNED_IN, result)
    }

    @Test
    fun aSongNamedInAnotherScriptOpensWhereChatGptPicked() {
        signIn()
        // Apple, which would name it in both scripts, is down, so nothing on YouTube Music matches it by name.
        val song = MusicMetadata("Because of Love", "陳奕迅 & フェイ・ウォン", lengthMs = 216_893)
        val row = """{"musicResponsiveListItemRenderer":{"flexColumns":[""" +
            """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"因為愛情 - Because Of Love"}]}}},""" +
            """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Eason Chan & 王菲 • Stranger Under My Skin • 3:37"}]}}}],""" +
            """"playlistItemData":{"videoId":"duet0000000"}}}"""
        fake.handler = { request ->
            openAi.answer(request) ?: when {
                request.url.host == "itunes.apple.com" -> throw IOException("offline")
                request.url.host == "music.youtube.com" && !FakeSpotify.bodyOf(request).contains(VIDEOS_TAB) -> FakeSpotify.html(
                    request,
                    """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[""" +
                        """{"musicShelfRenderer":{"contents":[$row]}}]}}}}]}}}"""
                )
                else -> FakeSpotify.html(request, """{"data":[]}""")
            }
        }
        openAi.reply = { body ->
            200 to FakeOpenAi.stream(if ("You match songs across music services" in body.getString("instructions")) "1" else "0")
        }
        val entry = HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "love", "https://open.spotify.com/track/love"), song)
        HistoryStore(prefs()).add(entry)
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.waitForIdle()
        composeRule.runOnIdle { model().showHistoryEntry(entry) }
        // Reading the screen's tree runs the main looper, where the matcher's answer comes back.
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(isRoot()).fetchSemanticsNodes(); !model().uiState.isMatching }
        assertTrue(openAi.asked.toString(), openAi.asked.any { "You match songs across music services" in it.getString("instructions") })
        val opens = model().uiState.destinationUrls.values.map { it.url }
        assertTrue(opens.toString(), opens.any { "watch?v=duet0000000" in it })
    }

    private companion object {
        /** What YouTube Music's search sends to search its videos rather than its songs. */
        const val VIDEOS_TAB = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="
        const val TIMEOUT_MS = 10_000L
    }
}
