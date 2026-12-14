package com.astrovm.crosstune

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.concurrent.thread

/**
 * ChatGPT's answers as [Tutoring] shows them, asked where each answer is read on the thread that asked: what was
 * read of it is handed over to be shown, and the whole answer comes back before that is shown.
 */
@RunWith(RobolectricTestRunner::class)
class TutoringAnswersTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeSpotify()
    private val openAi = FakeOpenAi(System::currentTimeMillis)
    private val screen = mutableStateOf(UiState(lyricsFor = MusicMetadata("River Road", "The Walkers"), lyrics = "Walking down"))

    private val tutor: ChatGptTutor by lazy {
        fake.handler = { request -> openAi.answer(request) ?: FakeSpotify.html(request, "") }
        val file = File(folder.root, "chatgpt.json")
        val signingIn = ChatGpt(fake.client(), file, "com.example.crosstune", Dispatchers.IO, callbackPort = 0)
        val signedIn = runBlocking {
            signingIn.signIn(open = { url ->
                openAi.authorize = url.toHttpUrl()
                thread { openAi.comeBack() }
            })
        }
        assertEquals(ChatGptSignInResult.SIGNED_IN, signedIn)
        // The same account, now read and asked on the asking thread.
        val account = ChatGpt(fake.inlineClient(), file, "com.example.crosstune", Dispatchers.Unconfined)
        ChatGptTutor(account, LookupCache(File(folder.root, "answers.json"), Dispatchers.Unconfined))
    }

    private fun tutoring(scope: CoroutineScope, teacher: ChatGptTutor = tutor, into: () -> String = { "en" }): Tutoring {
        val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("tutoring-answers", Context.MODE_PRIVATE)
        return Tutoring(screen, scope, teacher, null, SavedLinesStore(preferences), into, { true }) { line, _ -> line }
    }

    /**
     * Leave the words just as the request reads the language to answer in. A sign-out the account
     * already knows about answers at once, with no suspension to catch the cancellation.
     */
    private fun leaveDuring(ask: Tutoring.() -> Unit) {
        val next = Learning(
            explanation = LineExplanation(1, "A new line", done = true),
            questions = listOf(LineQuestion("Where?", "Here", done = true)),
            examples = WordExamples(Word("River"), 1)
        )
        runBlocking {
            val account = ChatGpt(fake.inlineClient(), File(folder.root, "out.json"), "com.example.crosstune", Dispatchers.Unconfined)
            assertNull(account.accessToken())
            val signedOut = ChatGptTutor(account, LookupCache(File(folder.root, "out-answers.json"), Dispatchers.Unconfined))
            lateinit var words: Tutoring
            words = tutoring(this, signedOut) {
                words.stop()
                screen.value = UiState(lyricsFor = MusicMetadata("Next", "The Walkers"), lyrics = "Down\nRiver", learning = next)
                "en"
            }
            words.ask()
        }
        assertEquals(next, screen.value.learning)
    }

    @Test
    fun leavingTheWordsKeepsALateFailureOffTheNextExplanation() = leaveDuring { explainLine(0) }

    @Test
    fun leavingTheWordsKeepsALateFailureOffTheNextQuestion() = leaveDuring { askAboutLine(0, "Why?") }

    @Test
    fun leavingTheWordsKeepsALateFailureOffTheNextExample() {
        screen.value = screen.value.copy(word = WordMeaning(Word("Walking")))
        leaveDuring { findExamples(0) }
    }

    /** Asked on a thread of its own, as the network may not be read on the main one, and over once all it started is. */
    private fun asked(ask: Tutoring.() -> Unit) {
        var failed: Throwable? = null
        thread {
            try {
                runBlocking { tutoring(this).ask() }
            } catch (failure: Throwable) {
                failed = failure
            }
        }.join()
        failed?.let { throw it }
    }

    @Test(timeout = 30_000)
    fun aQuestionAnsweredBeforeWhatWasWrittenOfItIsShownStaysAnswered() {
        asked { askAboutLine(0, "Why?") }
        assertEquals(listOf(LineQuestion("Why?", "Hello", done = true)), screen.value.learning.questions)
    }

    @Test(timeout = 30_000)
    fun theCompleteLineExplanationOutlastsItsQueuedText() {
        asked { explainLine(0) }
        assertEquals(LineExplanation(0, "Hello", done = true), screen.value.learning.explanation)
    }

    @Test(timeout = 30_000)
    fun aSongExplainedBeforeWhatWasWrittenOfItIsShownStaysExplained() {
        asked { explainSong() }
        assertEquals(LineExplanation(MainViewModel.SONG, "Hello", done = true), screen.value.learning.songExplanation)
    }

    @Test(timeout = 30_000)
    fun aQuestionAboutTheSongAnsweredBeforeWhatWasWrittenOfItIsShownStaysAnswered() {
        asked { askAboutSong("Why?") }
        assertEquals(listOf(LineQuestion("Why?", "Hello", done = true)), screen.value.learning.songQuestions)
    }

    @Test(timeout = 30_000)
    fun anArtistDescribedBeforeWhatWasWrittenOfItIsShownStaysDescribed() {
        asked { aboutArtist() }
        assertEquals(LineExplanation(MainViewModel.SONG, "Hello", done = true), screen.value.learning.artist)
    }
}
