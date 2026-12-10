package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
            val byReading = meaningAsRead(translator, word, language)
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
    private suspend fun meaningAsRead(translator: Translator, word: Word, language: String): WordMeaning? {
        val tongue = Locale.forLanguageTag(language).language
        // In Japanese the word is its own meaning, and a word with no reading has none to go by: neither reads the table.
        if (tongue == JAPANESE || word.reading == null) return null
        val glosses = withContext(Dispatchers.Default) { ReadingMeanings.of(word) } ?: return null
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

    /** Has ChatGPT explain line [index]: what it means in the song, its grammar and references. */
    fun explainLine(index: Int) {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        val lines = uiState.wordLines
        val line = lines.getOrNull(index) ?: return
        explanationJob?.cancel()
        setExplanation(LineExplanation(index))
        scope.launchKept({ explanationJob = it }) {
            val reply = tutor.explain(song, lines, index, into()) { text ->
                // Written as it comes, unless it's done by the time this is shown.
                asWritten { if (uiState.learning.explanation?.let { it.index == index && it.writing } == true) setExplanation(LineExplanation(index, text)) }
            }
            val explanation = explained(index, reply)
            setExplanation(explanation)
            // A line kept already keeps its explanation too.
            if (explanation.done) uiState = uiState.copy(savedLines = savedLines.explain(line, song.title, song.artist, explanation.text))
        }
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
        setQuestions(index, before + LineQuestion(asked))
        scope.launchKept({ questionJob = it }) {
            val reply = tutor.askAboutLine(song, uiState.wordLines, index, explanation, before.map { it.question to it.answer }, asked, into()) { text ->
                asWritten {
                    if (uiState.learning.questions.lastOrNull()?.writing == true) setQuestions(index, before + LineQuestion(asked, text))
                }
            }
            setQuestions(index, before + answered(asked, reply))
        }
    }

    private fun setQuestions(index: Int, questions: List<LineQuestion>) {
        uiState = uiState.copy(learning = uiState.learning.copy(questionsAbout = index, questions = questions))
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
        setSongExplanation(LineExplanation(MainViewModel.SONG))
        scope.launchKept({ songExplanationJob = it }) {
            val reply = tutor.explainSong(song, lines, into()) { text ->
                asWritten { if (uiState.learning.songExplanation?.writing == true) setSongExplanation(LineExplanation(MainViewModel.SONG, text)) }
            }
            setSongExplanation(explained(MainViewModel.SONG, reply))
        }
    }

    private var songFactsJob: Job? = null

    /** Finds what the song covers or samples, unless it's known. */
    private fun findSongFacts(song: MusicMetadata) {
        val tutor = tutor ?: return
        if (uiState.learning.songFacts != null || songFactsJob?.isActive == true) return
        scope.launchKept({ songFactsJob = it }) {
            val facts = tutor.songFacts(song) ?: return@launchKept
            if (shown(song)) uiState = uiState.copy(learning = uiState.learning.copy(songFacts = facts))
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
        setSongQuestions(before + LineQuestion(asked))
        scope.launchKept({ songQuestionJob = it }) {
            val reply = tutor.askAboutSong(song, uiState.wordLines, explanation, before.map { it.question to it.answer }, asked, into()) { text ->
                asWritten { if (uiState.learning.songQuestions.lastOrNull()?.writing == true) setSongQuestions(before + LineQuestion(asked, text)) }
            }
            setSongQuestions(before + answered(asked, reply))
        }
    }

    private fun setSongQuestions(questions: List<LineQuestion>) {
        uiState = uiState.copy(learning = uiState.learning.copy(songQuestions = questions))
    }

    private var wordsToKnowJob: Job? = null

    /** Has ChatGPT pick the song's words most worth learning, unless it has or is. */
    fun findWordsToKnow() {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        val lines = uiState.wordLines.takeIf { it.isNotEmpty() } ?: return
        if (uiState.learning.wordsToKnow?.failed == false) return
        setWordsToKnow(Asking())
        scope.launchKept({ wordsToKnowJob = it }) {
            val words = tutor.wordsToKnow(song, lines, into())
            setWordsToKnow(Asking(words, failed = words == null))
        }
    }

    private fun setWordsToKnow(asking: Asking<List<KeyWord>>) {
        uiState = uiState.copy(learning = uiState.learning.copy(wordsToKnow = asking))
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
        setArtist(LineExplanation(MainViewModel.SONG))
        scope.launchKept({ artistJob = it }) {
            val reply = tutor.aboutArtist(song, into()) { text ->
                asWritten { if (uiState.learning.artist?.writing == true) setArtist(LineExplanation(MainViewModel.SONG, text)) }
            }
            setArtist(explained(MainViewModel.SONG, reply))
        }
    }

    private fun setArtist(explanation: LineExplanation) {
        uiState = uiState.copy(learning = uiState.learning.copy(artist = explanation))
    }

    private var examplesJob: Job? = null

    /** Has ChatGPT write sentences using the word tapped in line [index], the way the line does. */
    fun findExamples(index: Int) {
        val tutor = tutor ?: return
        val song = uiState.lyricsFor ?: return
        val word = uiState.word?.word ?: return
        val line = uiState.wordLines.getOrNull(index) ?: return
        examplesJob?.cancel()
        setExamples(WordExamples(word, index))
        scope.launchKept({ examplesJob = it }) {
            val examples = tutor.examples(word.lookup, line, song, into())
            setExamples(WordExamples(word, index, Asking(examples, failed = examples == null)))
        }
    }

    private fun setExamples(examples: WordExamples?) {
        uiState = uiState.copy(learning = uiState.learning.copy(examples = examples))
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

    private fun setSongExplanation(explanation: LineExplanation) {
        uiState = uiState.copy(learning = uiState.learning.copy(songExplanation = explanation))
    }

    private fun setExplanation(explanation: LineExplanation) {
        uiState = uiState.copy(learning = uiState.learning.copy(explanation = explanation))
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

    /**
     * The words shown are in other lines now, line [Int] before at [moved]'s, or gone: what was asked about a line moves
     * with it. What's still being asked goes on while its line is where it was; it's asked of that line there, so
     * once the line's elsewhere, or gone, it stops, to be asked again.
     */
    fun linesMoved(moved: (Int) -> Int?) {
        val learning = uiState.learning
        val explanation = learning.explanation?.let { explained -> movedOrStopped(explained.index, explained.writing, explanationJob, moved)?.let { explained.copy(index = it) } }
        val examples = learning.examples?.let { found -> movedOrStopped(found.index, found.asking.value == null && !found.asking.failed, examplesJob, moved)?.let { found.copy(index = it) } }
        val about = learning.questionsAbout?.let(moved)
        val answering = learning.questions.any { it.writing } && about != learning.questionsAbout
        if (answering) questionJob?.cancel()
        uiState = uiState.copy(
            learning = learning.copy(
                explanation = explanation,
                questionsAbout = about,
                // The questions answered before still are, wherever their line is now.
                questions = if (about == null) emptyList() else learning.questions.filterNot { answering && it.writing },
                examples = examples
            )
        )
    }

    /** Where line [index] is now, by [moved]; null when it's gone, or when what's still [asking] about it, its [job], had to stop as it moved. */
    private fun movedOrStopped(index: Int, asking: Boolean, job: Job?, moved: (Int) -> Int?): Int? {
        val now = moved(index)
        if (!asking || now == index) return now
        job?.cancel()
        return null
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
