package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * What's asked about the words on [screen]: what a word means, and, signed in with ChatGPT, a line or the whole
 * song explained, questions about them answered, the words worth learning picked, and who the artist is.
 */
internal class Tutoring(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    /** What ChatGPT is asked; nullable so tests need none. */
    private val tutor: ChatGptTutor?,
    /** What a word means without ChatGPT; nullable so tests need none. */
    private val translator: Translator?,
    private val savedLines: SavedLinesStore,
    /** The language answers come in. */
    private val into: () -> String,
    /** Whether a song's words are the ones showing. */
    private val shown: (MusicMetadata) -> Boolean,
    /** A kept line with when it's sung, as line [Int] of the words is timed. */
    private val timed: (SavedLine, Int) -> SavedLine
) {
    private var uiState by screen

    private var wordJob: Job? = null

    /**
     * Finds what [word], in line [index], means in the app's language: as used in that line, from
     * ChatGPT when signed in, or else the way the words are translated.
     */
    fun lookUpWord(word: Word, index: Int) {
        val translator = translator ?: return
        val line = uiState.wordLines.getOrNull(index)
        wordJob?.cancel()
        examplesJob?.cancel()
        uiState = uiState.copy(word = WordMeaning(word, looking = true), learning = uiState.learning.copy(examples = null))
        scope.launchKept({ wordJob = it }) {
            val language = into()
            val inLine = if (uiState.chatGpt.email != null && line != null) tutor?.meaning(word.lookup, line, language) else null
            if (inLine != null) {
                uiState = uiState.copy(word = WordMeaning(word, inLine.meaning, type = inLine.type))
                return@launchKept
            }
            val byReading = meaningAsRead(translator, word, language, line.orEmpty())
            if (byReading != null) {
                uiState = uiState.copy(word = byReading)
                return@launchKept
            }
            val translated = translator.translate(listOf(word.lookup), language)
            // Already in the app's language, a word means what the dictionary says.
            val definition = if (translated != null && translated.firstOrNull() == null) translator.define(word.lookup, language) else null
            val meaning = translated?.firstOrNull() ?: definition?.meaning
            uiState = uiState.copy(word = WordMeaning(word, meaning, failed = translated == null, type = definition?.type))
        }
    }

    /**
     * What [word] means read as its line shows it, in [language], when its readings are different words: 印 read
     * しるし is a mark, which a translator given 印 alone takes for a print. JMdict's meaning in English is what's
     * translated then. Null for a word that reads one way, and in Japanese, where the word is its own meaning.
     */
    private suspend fun meaningAsRead(translator: Translator, word: Word, language: String, line: String): WordMeaning? {
        val tongue = Locale.forLanguageTag(language).language
        // In Japanese the word is its own meaning, and a word with no reading has none to go by: neither reads the table.
        if (tongue == JAPANESE || word.reading == null) return null
        val glosses = withContext(Dispatchers.Default) { ReadingMeanings.of(word, line) } ?: return null
        val english = glosses.joinToString("; ")
        val translated = if (tongue == ENGLISH) listOf(null) else translator.translate(listOf(glosses.joinToString(", ")), language)
        val meaning = translated?.let { it.firstOrNull()?.let(ReadingMeanings::withoutRepeats) ?: english }
        return WordMeaning(word, meaning, failed = translated == null)
    }

    fun dismissWord() {
        wordJob?.cancel()
        examplesJob?.cancel()
        uiState = uiState.copy(word = null, learning = uiState.learning.copy(examples = null))
    }

    private var explanationJob: Job? = null

    private fun updateLearning(change: Learning.() -> Learning) {
        uiState = uiState.copy(learning = uiState.learning.change())
    }

    private fun streamExplanation(
        index: Int,
        keepJob: (Job) -> Unit,
        current: () -> LineExplanation?,
        apply: (LineExplanation) -> Unit,
        ask: suspend ((String) -> Unit) -> ChatGptReply,
        onDone: ((LineExplanation) -> Unit)? = null
    ) {
        apply(LineExplanation(index))
        scope.launchKept(keepJob) {
            val reply = ask { text ->
                // Written as it comes, unless it's done by the time this is shown.
                asWritten { current()?.let { if (it.writing) apply(it.copy(text = text)) } }
            }
            ensureActive()
            val explanation = explained(current()?.index ?: return@launchKept, reply)
            apply(explanation)
            if (explanation.done) onDone?.invoke(explanation)
        }
    }

    private fun streamQuestion(
        asked: String,
        before: List<LineQuestion>,
        keepJob: (Job) -> Unit,
        isWriting: () -> Boolean,
        apply: (List<LineQuestion>) -> Unit,
        ask: suspend (List<Pair<String, String>>, (String) -> Unit) -> ChatGptReply
    ) {
        apply(before + LineQuestion(asked))
        scope.launchKept(keepJob) {
            val reply = ask(before.map { it.question to it.answer }) { text ->
                asWritten { if (isWriting()) apply(before + LineQuestion(asked, text)) }
            }
            ensureActive()
            apply(before + answered(asked, reply))
        }
    }

    /** Has ChatGPT explain line [index]: what it means in the song, its grammar and references. */
    fun explainLine(index: Int) {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        val lines = uiState.wordLines
        val line = lines.getOrNull(index) ?: return
        explanationJob?.cancel()
        streamExplanation(
            index = index,
            keepJob = { explanationJob = it },
            current = { uiState.learning.explanation },
            apply = { updateLearning { copy(explanation = it) } },
            ask = { onText -> tutor.explain(song, lines, index, into(), onText) },
            // A line kept already keeps its explanation too.
            onDone = { uiState = uiState.copy(savedLines = savedLines.explain(line, song.title, song.artist, it.text)) }
        )
    }

    private var questionJob: Job? = null

    /** Asks ChatGPT [question] about line [index], after its explanation and what was asked before. */
    fun askAboutLine(index: Int, question: String) {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        val asked = question.trim().takeIf { it.isNotEmpty() } ?: return
        val learning = uiState.learning
        // Questions about another line start over.
        val before = if (learning.questionsAbout == index) learning.questions.filter { it.done } else emptyList()
        val explanation = learning.explanation?.takeIf { it.index == index && it.done }?.text
        questionJob?.cancel()
        val lines = uiState.wordLines
        updateLearning { copy(questionsAbout = index) }
        streamQuestion(
            asked = asked,
            before = before,
            keepJob = { questionJob = it },
            isWriting = { uiState.learning.questions.lastOrNull()?.writing == true },
            apply = { questions -> updateLearning { copy(questions = questions) } },
            ask = { earlier, onText -> tutor.askAboutLine(song, lines, index, explanation, earlier, asked, into(), onText) }
        )
    }

    private var songExplanationJob: Job? = null

    /** Has ChatGPT explain what the whole song is about. */
    fun explainSong() {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        val lines = uiState.wordLines.takeIf { it.isNotEmpty() } ?: return
        findSongFacts(song)
        // Already explained, or on its way, it's just shown.
        if (uiState.learning.songExplanation?.let { it.done || it.writing } == true) return
        songExplanationJob?.cancel()
        streamExplanation(
            index = MainViewModel.SONG,
            keepJob = { songExplanationJob = it },
            current = { uiState.learning.songExplanation },
            apply = { updateLearning { copy(songExplanation = it) } },
            ask = { onText -> tutor.explainSong(song, lines, into(), onText) }
        )
    }

    private var songFactsJob: Job? = null

    /** Finds what the song covers or samples, unless it's known. */
    private fun findSongFacts(song: MusicMetadata) {
        val tutor = tutor ?: return
        if (uiState.learning.songFacts != null || songFactsJob?.isActive == true) return
        scope.launchKept({ songFactsJob = it }) {
            val facts = tutor.songFacts(song) ?: return@launchKept
            if (shown(song)) updateLearning { copy(songFacts = facts) }
        }
    }

    private var songQuestionJob: Job? = null

    /** Asks ChatGPT [question] about the whole song, after what it said about it and what was asked before. */
    fun askAboutSong(question: String) {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        val asked = question.trim().takeIf { it.isNotEmpty() } ?: return
        val before = uiState.learning.songQuestions.filter { it.done }
        val explanation = uiState.learning.songExplanation?.takeIf { it.done }?.text
        songQuestionJob?.cancel()
        streamQuestion(
            asked = asked,
            before = before,
            keepJob = { songQuestionJob = it },
            isWriting = { uiState.learning.songQuestions.lastOrNull()?.writing == true },
            apply = { questions -> updateLearning { copy(songQuestions = questions) } },
            ask = { earlier, onText -> tutor.askAboutSong(song, uiState.wordLines, explanation, earlier, asked, into(), onText) }
        )
    }

    private var wordsToKnowJob: Job? = null

    /** Has ChatGPT pick the song's words most worth learning, unless it has or is. */
    fun findWordsToKnow() {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        val lines = uiState.wordLines.takeIf { it.isNotEmpty() } ?: return
        if (uiState.learning.wordsToKnow?.failed == false) return
        updateLearning { copy(wordsToKnow = Asking()) }
        scope.launchKept({ wordsToKnowJob = it }) {
            val words = tutor.wordsToKnow(song, lines, into())
            updateLearning { copy(wordsToKnow = Asking(words, failed = words == null)) }
        }
    }

    /** Keeps [word], one of the song's words to know, to practise with the saved lines, or lets it go. */
    fun toggleSavedWord(word: KeyWord) {
        val song = uiState.lyricsFor ?: return
        // With the line it's first sung in, to practise it there, played.
        val index = uiState.wordLines.indexOfFirst { it.contains(word.word, ignoreCase = true) }
        val kept = SavedLine(word.word, word.reading, translation = word.meaning, title = song.title, artist = song.artist, line = uiState.wordLines.getOrNull(index))
        uiState = uiState.copy(savedLines = savedLines.toggle(if (index >= 0) timed(kept, index) else kept))
    }

    private var artistJob: Job? = null

    /** Has ChatGPT say who the song's artist is, unless it has or is. */
    fun aboutArtist() {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        if (uiState.learning.artist?.let { it.done || it.writing } == true) return
        streamExplanation(
            index = MainViewModel.SONG,
            keepJob = { artistJob = it },
            current = { uiState.learning.artist },
            apply = { updateLearning { copy(artist = it) } },
            ask = { onText -> tutor.aboutArtist(song, into(), onText) }
        )
    }

    private var examplesJob: Job? = null

    /** Has ChatGPT write sentences using the word tapped in line [index], the way the line does. */
    fun findExamples(index: Int) {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        val word = uiState.word?.word ?: return
        val line = uiState.wordLines.getOrNull(index) ?: return
        examplesJob?.cancel()
        updateLearning { copy(examples = WordExamples(word, index)) }
        scope.launchKept({ examplesJob = it }) {
            val answer = tutor.examples(word.lookup, line, song, into())
            ensureActive()
            updateLearning { copy(examples = examples?.copy(asking = Asking(answer, failed = answer == null))) }
        }
    }

    /** A question [asked], answered as [reply] says. */
    private fun answered(asked: String, reply: ChatGptReply) = when (reply) {
        is ChatGptReply.Answer -> LineQuestion(asked, reply.text.trim(), done = true)
        ChatGptReply.LimitReached -> LineQuestion(asked, limitReached = true)
        ChatGptReply.Failed -> LineQuestion(asked, failed = true)
    }

    /** Line [index], or the song, explained as [reply] says. */
    private fun explained(index: Int, reply: ChatGptReply) = when (reply) {
        is ChatGptReply.Answer -> LineExplanation(index, reply.text.trim(), done = true)
        ChatGptReply.LimitReached -> LineExplanation(index, limitReached = true)
        ChatGptReply.Failed -> LineExplanation(index, failed = true)
    }

    /**
     * [show]s what's written of an answer so far, which is read on the network's thread. The answer's own job shows
     * it, so what's still on its way when the answer is dropped, as when another question is asked, never lands on
     * what's asked next.
     */
    private fun CoroutineScope.asWritten(show: () -> Unit) {
        launch { show() }
    }

    /** Stops everything being asked, as the words are left. */
    fun stop() {
        listOf(wordJob, explanationJob, songExplanationJob, songFactsJob, questionJob, songQuestionJob, wordsToKnowJob, artistJob, examplesJob).forEach { it?.cancel() }
    }

    /** Answers are written to the current line as they arrive. Only a line that disappeared loses its request. */
    fun linesMoved(moved: (Int) -> Int?) {
        fun destination(index: Int, job: Job?): Int? = moved(index).also { if (it == null) job?.cancel() }
        updateLearning {
            val about = questionsAbout?.let { destination(it, questionJob) }
            copy(
                explanation = explanation?.let { old -> destination(old.index, explanationJob)?.let { old.copy(index = it) } },
                questionsAbout = about,
                questions = if (about == null) emptyList() else questions,
                examples = examples?.let { old -> destination(old.index, examplesJob)?.let { old.copy(index = it) } }
            )
        }
    }

    /** Stops the explanations and the artist's answer being written, as another model is picked to write them. */
    fun stopExplaining() {
        explanationJob?.cancel()
        songExplanationJob?.cancel()
        artistJob?.cancel()
    }

    private companion object {
        const val JAPANESE = "ja"
        const val ENGLISH = "en"
    }
}
