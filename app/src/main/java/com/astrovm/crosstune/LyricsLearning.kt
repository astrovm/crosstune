package com.astrovm.crosstune

import android.content.SharedPreferences
import android.util.LruCache
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Manages lyrics readings, ChatGPT/sung reading corrections, translations, and UniDic loading. */
internal class LyricsLearning(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val preferences: SharedPreferences,
    private val systemDispatcher: CoroutineDispatcher,
    private val translator: Translator?,
    private val translationLanguage: () -> String,
    private val tutor: ChatGptTutor?,
    private val lyricsLanguage: LyricsLanguage?,
    private val sungReadings: SungReadings?,
    private val uniDic: UniDic?,
    private val heardReadings: HeardReadingStore?,
    private val offline: OfflineSongs?,
    private val savedLineSync: SavedLineSync,
    private val usesChatGpt: () -> Boolean,
    private val sameSong: (MusicMetadata, MusicMetadata) -> Boolean,
    private val shown: (MusicMetadata) -> Boolean,
    private val hearSinging: () -> Unit,
    private val cancelReadingScore: () -> Unit,
    private val cancelReadingOnly: () -> Unit
) {
    private var uiState by screen

    private var readingsJob: Job? = null
    // Signing out closes only a sheet still being read with this account.
    private var chatGptReadingsJob: Job? = null
    private var heardReadingSheet: HeardReadingSheet? = null
    private val readingSilence = LruCache<ReadingSilenceKey, ReadingSilence>(MainViewModel.KEPT_SONGS)
    private var translationJob: Job? = null
    private var uniDicJob: Job? = null

    val activeReadingsJob: Job? get() = readingsJob?.takeIf { it.isActive }
    val activeTranslationJob: Job? get() = translationJob?.takeIf { it.isActive }
    val readingWithChatGpt: Boolean get() = chatGptReadingsJob?.isActive == true
    val currentSheet: HeardReadingSheet? get() = heardReadingSheet

    fun sheetFor(song: MusicMetadata): HeardReadingSheet? =
        heardReadingSheet?.takeIf { sameSong(it.song, song) && it.lines == uiState.wordLines }

    fun stop() {
        replaceReadingSheet(null)
        readingsJob?.cancel()
        translationJob?.cancel()
    }

    /** Resumes unfinished readings or restores heard readings for kept words shown again. */
    fun resumeKept(song: MusicMetadata, keptLearning: Learning, humanReadings: List<ReadingFix>) {
        if (keptLearning.readingsUnfinished) readWords(uiState.wordLines, human = humanReadings)
        else if (heardReadings != null && keptLearning.script == Script.JAPANESE && keptLearning.lines.isNotEmpty()) {
            val lines = uiState.wordLines
            scope.launchKept({ readingsJob = it }) {
                showReadingSource(song, lines, keptLearning.lines, humanReadings)
            }
        }
    }

    /** Moves worked-out readings, translations, and the heard-reading sheet onto [moved] lines. */
    fun linesMoved(moved: MovedLines) {
        val learning = uiState.learning
        uiState = uiState.copy(learning = learning.copy(
            lines = moved.carried(learning.lines).orEmpty(),
            translations = moved.carried(learning.translations).orEmpty(),
            originalLineKeys = moved.carried(learning.originalLineKeys).orEmpty()
        ))
        heardReadingSheet?.let { sheet ->
            val now = uiState.wordLines
            val carried = moved.carried(sheet.base)
            replaceReadingSheet(carried?.let { HeardReadingSheet(sheet.song, now, sheet.human.movedBy(moved), it, sheet.fixes.movedBy(moved)) })
        }
    }

    private fun <T> forShown(lines: List<String>, done: List<T>): List<T>? = MovedLines(lines, uiState.wordLines).carried(done)

    private fun updateLearning(change: Learning.() -> Learning) {
        uiState = uiState.copy(learning = uiState.learning.change())
    }

    private fun putLearningBool(key: String, value: Boolean, change: Learning.() -> Learning) {
        preferences.edit { putBoolean(key, value) }
        updateLearning(change)
    }

    private fun putLearningFloat(key: String, value: Float, save: Boolean, change: Learning.() -> Learning) {
        if (save) preferences.edit { putFloat(key, value) }
        updateLearning(change)
    }

    /**
     * The readings shown, to be read again when the words show again, as something they need couldn't be had. Only
     * while they're read: whatever replaces them stops that first.
     */
    private fun unfinished() {
        uiState = uiState.copy(learning = uiState.learning.copy(readingsUnfinished = true))
    }

    /**
     * Japanese is read with UniDic too, once it's on the phone. Until then it's fetched, whatever
     * song shows, and the words shown are read again with it once it's here.
     */
    private suspend fun readWithUniDic() {
        val dictionary = uniDic ?: return
        if (Readings.uniDic != null || uniDicJob?.isActive == true) return
        Readings.uniDic = dictionary.tokenizer(fetch = false)
        if (Readings.uniDic != null) return
        scope.launchKept({ uniDicJob = it }) {
            Readings.uniDic = dictionary.tokenizer(fetch = true) ?: return@launchKept
            val learning = uiState.learning
            if (learning.script == Script.JAPANESE && learning.lines.isNotEmpty()) {
                readingsJob?.cancel()
                uiState = uiState.copy(learning = learning.copy(lines = emptyList()))
                readWords(uiState.wordLines, kept = learning.lines)
            }
        }
    }

    /** Works out what's switched on for the words shown, and isn't worked out yet. */
    fun learn() {
        val learning = uiState.learning
        val lines = uiState.wordLines
        if (!learning.reads && readingsJob?.isActive == true) {
            // Turned off while they're worked out: nothing more is asked for them, and they're worked out again once on.
            readingsJob?.cancel()
            updateLearning { copy(lines = emptyList()) }
        }
        if (learning.lines.isEmpty()) readWords(lines)
        val translator = translator ?: return
        if (needsTranslation(learning)) translateLines(translator, lines)
    }

    private fun needsTranslation(learning: Learning): Boolean {
        if (!learning.translation || uiState.lyrics.isEmpty()) return false
        return learning.translations.isEmpty() && !learning.translating
    }

    /**
     * The language [lines] are translated into, or null when they need no translation: a song in a language the user reads
     * needs none, line by line, and nor does one already in the language it'd be translated into, in whatever variety: a
     * Spanish song into Argentina's.
     */
    suspend fun translationFor(lines: List<String>): String? {
        val language = translateInto()
        val sung = lyricsLanguage?.of(lines) ?: return language
        return language.takeUnless { sung in uiState.learning.untranslated || sung == AppLanguage.untranslatedTag(language) }
    }

    private fun translateLines(translator: Translator, lines: List<String>) {
        scope.launchKept({ translationJob = it }) {
            updateLearning { copy(translating = true, translationFailed = false) }
            val language = translationFor(lines)
            if (language == null) {
                updateLearning { copy(translations = uiState.wordLines.map { null }, titleMeaning = null, translating = false) }
                return@launchKept
            }
            val translated = translateWithFallback(translator, lines, language, uiState.lyricsFor) { so ->
                // Shown line by line as they come, while it's still translating these words.
                scope.launch {
                    if (uiState.learning.translating) forShown(lines, so)?.let { updateLearning { copy(translations = it) } }
                }
            }
            updateLearning {
                copy(translations = forShown(lines, translated.orEmpty()).orEmpty(), translating = false, translationFailed = translated == null)
            }
            uiState.lyricsFor?.let(savedLineSync::retranslate)
            // The song's name too, to know what it means, the same way.
            val song = uiState.lyricsFor ?: return@launchKept
            val meaning = translateWithFallback(translator, listOf(song.title), language, song)
                ?.firstOrNull()?.takeUnless { it.equals(song.title.trim(), ignoreCase = true) }
            if (uiState.lyricsFor == song) updateLearning { copy(titleMeaning = meaning) }
        }
    }

    /** ChatGPT, signed in, translates the song as a whole; the usual way when it can't. */
    private suspend fun translateWithFallback(
        translator: Translator,
        lines: List<String>,
        language: String,
        song: MusicMetadata?,
        onLines: ((List<String?>) -> Unit)? = null
    ): List<String?>? {
        val byChatGpt = if (usesChatGpt() && uiState.learning.chatGptTranslation) {
            if (onLines != null) tutor?.translate(lines, language, song, onLines) else tutor?.translate(lines, language, song)
        } else {
            null
        }
        return byChatGpt ?: translator.translate(lines, language)
    }

    /**
     * Works out how [lines], the words shown, read, while readings are on and they aren't being worked out already. Read
     * again, what UtaTen or ChatGPT put right in the readings shown stays until it answers again.
     */
    private fun readWords(lines: List<String>, kept: List<LineReading> = uiState.learning.lines, human: List<ReadingFix> = emptyList()) {
        val script = uiState.learning.script
        if (!uiState.learning.reads || script == null || readingsJob?.isActive == true) return
        val song = uiState.lyricsFor
        val priorHuman = human.ifEmpty { hearingReadings(song, lines)?.human.orEmpty() }
        scope.launchKept({ readingsJob = it }) {
            if (script == Script.JAPANESE) readWithUniDic()
            // Japanese loads its dictionary the first time, a moment better spent away from the screen.
            val read = withContext(systemDispatcher) { Readings.of(lines, script) }
            // The song's name and its artist's read the same way, to show how to say them.
            val names = song?.let { withContext(systemDispatcher) { Readings.of(listOf(it.title, it.artist), script) } }.orEmpty()
            // Read without UniDic while it may still come: read again with it, once it's here, when the words show again.
            val withoutUniDic = script == Script.JAPANESE && uniDic != null && Readings.uniDic == null
            // The saved account can finish loading while the dictionary is working.
            val coming = puttingRight(script, song)
            if (Reader.CHATGPT in coming) chatGptReadingsJob = coroutineContext[Job]
            val base = keeping(kept, Readings.corrected(read, priorHuman), coming + Reader.CHATGPT)
            val shown = forShown(lines, base) ?: return@launchKept
            updateLearning { copy(lines = shown, names = names, readingsUnfinished = withoutUniDic) }
            // Lines kept with no reading, as ones once written otherwise, are read as they are now; all of them, but
            // for what was put right in them, once the dictionary's readings are all there are, as for Japanese once
            // UtaTen's are known, since Japanese ones kept before UtaTen's were marked can't be told from the dictionary's.
            song?.let { savedLineSync.reread(it, unread = script == Script.JAPANESE) }
            if (song != null && coming.isNotEmpty()) putRight(song, lines, read, kept, coming, base, priorHuman)
        }
    }

    /** What may put right how [song]'s words in [script] read: UtaTen, for Japanese, and ChatGPT, signed in. */
    private fun puttingRight(script: Script, song: MusicMetadata?): Set<Reader> =
        if (script == Script.JAPANESE && song != null) setOfNotNull(Reader.SUNG, Reader.CHATGPT.takeIf { usesChatGpt() }) else emptySet()

    private data class ReadingSilenceKey(
        private val song: String,
        private val lines: List<String>,
        private val candidates: List<List<AmbiguousReadings.Word>>,
    )

    internal inner class HeardReadingSheet(
        val song: MusicMetadata,
        val lines: List<String>,
        val human: List<ReadingFix>,
        val base: List<LineReading>,
        var fixes: List<HeardReading>,
    ) {
        val plan by lazy {
            HeardReadingPlan(lines, base, human, fixes, AmbiguousReadings.bundled) { candidates ->
                val key = ReadingSilenceKey(RecordingKey.of(song), lines, candidates)
                readingSilence[key] ?: ReadingSilence().also { readingSilence.put(key, it) }
            }
        }
        fun shown() = withHeardReadings(base, fixes, human)
    }

    @JvmName("hearingReadingLines")
    private fun hearingReadings(song: MusicMetadata?, lines: List<String>): HeardReadingSheet? =
        heardReadingSheet?.takeIf { song != null && uiState.learning.reads && sameSong(it.song, song) && it.lines == lines }

    fun hearingReadings(song: MusicMetadata?, lines: List<LyricLine>): HeardReadingSheet? =
        hearingReadings(song, lines.map(LyricLine::text))

    /** The caller checks that this sheet still shows. The file holds readings, not model scores or sound. */
    suspend fun keepHeardReadings(sheet: HeardReadingSheet, scores: ReadingScores) {
        val answers = sheet.plan.heard(scores)
        if (answers != sheet.fixes) {
            sheet.fixes = answers
            updateLearning { copy(lines = sheet.shown()) }
            val pins = offline?.all().orEmpty().filter { kept -> kept.songs.any { sameSong(it, sheet.song) } }.map(KeptOffline::id)
            heardReadings?.save(sheet.song, sheet.lines, answers, pins)
            savedLineSync.reread(sheet.song)
        }
    }

    private fun replaceReadingSheet(sheet: HeardReadingSheet?) {
        if (heardReadingSheet === sheet) return
        heardReadingSheet = sheet
        cancelReadingScore()
    }

    @JvmName("moveReadingFixes")
    private fun List<ReadingFix>.movedBy(moved: MovedLines): List<ReadingFix> =
        mapNotNull { fix -> moved.of(fix.line)?.let { fix.copy(line = it) } }

    @JvmName("moveHeardReadings")
    private fun List<HeardReading>.movedBy(moved: MovedLines): List<HeardReading> =
        mapNotNull { fix -> moved.of(fix.line)?.let { fix.copy(line = it) } }

    private fun showingReadingWords(song: MusicMetadata, lines: List<String>) = shown(song) && MovedLines(lines, uiState.wordLines).from.none { it == null }

    /** Only the displayed copy takes the heard readings. UtaTen and ChatGPT still get the dictionary's. */
    private suspend fun showReadingSource(song: MusicMetadata, lines: List<String>, base: List<LineReading>, human: List<ReadingFix>) {
        val target = uiState.wordLines
        if (!shown(song) || MovedLines(lines, target).carried(base) == null) return
        val existing = heardReadingSheet?.takeIf { sameSong(it.song, song) && it.lines == target }
        val fixes = if (existing != null) existing.fixes else heardReadings?.load(song, target)
        val now = uiState.wordLines
        val moved = MovedLines(lines, now)
        val shownBase = moved.carried(base)?.takeIf { shown(song) } ?: return
        val shownHuman = human.movedBy(moved)
        val displayed = fixes?.let { loaded ->
            val shownFixes = loaded.movedBy(MovedLines(target, now))
            val current = heardReadingSheet?.takeIf { sameSong(it.song, song) && it.lines == now }
            val sheet = current?.takeIf { it.base == shownBase && it.human == shownHuman } ?: HeardReadingSheet(song, now, shownHuman, shownBase, shownFixes)
            replaceReadingSheet(sheet)
            sheet.shown()
        } ?: shownBase
        updateLearning { copy(lines = displayed) }
        hearSinging()
    }

    /**
     * [dictionary], how [song]'s [lines] read by the dictionary, put right where they're sung otherwise, from a site that
     * writes the kana over the words, and by ChatGPT, signed in. What either put right in [kept], the readings shown
     * before, stays shown until it answers, as it's [coming]. One that can't be had is asked for again when the words
     * show again; a song UtaTen has no page for is kept as having none, and isn't.
     */
    private suspend fun putRight(song: MusicMetadata, lines: List<String>, dictionary: List<LineReading>, kept: List<LineReading>, coming: Set<Reader>, base: List<LineReading>, priorHuman: List<ReadingFix>) {
        if (heardReadings != null) showReadingSource(song, lines, base, priorHuman)
        if (!showingReadingWords(song, lines)) return
        var read = dictionary
        val waiting = coming.toMutableSet()
        val notAskedAgain = setOf(Reader.CHATGPT) - coming
        // Sung readings, 都会 as まち.
        val sung = sungReadingsOf(song, lines, read)
        // No page this time doesn't undo ruby already seen on this sheet.
        val human = sung.orEmpty().ifEmpty { priorHuman }
        if (sung == null && sungReadings != null) unfinished()
        if (sung != null) {
            waiting -= Reader.SUNG
            read = Readings.corrected(read, human)
            showReadingSource(song, lines, keeping(kept, read, waiting + notAskedAgain), human)
            if (!showingReadingWords(song, lines)) return
            // With none from UtaTen, and no ChatGPT to put them right, the dictionary's are all there are.
            if (sung.isNotEmpty() || Reader.CHATGPT !in waiting) savedLineSync.reread(song)
        }
        // Signed in, ChatGPT puts right the readings the dictionary gets wrong in this song.
        if (Reader.CHATGPT !in waiting) return
        val checked = tutor?.checkReadings(song, lines, read) ?: return unfinished()
        showReadingSource(song, lines, keeping(kept, Readings.corrected(checked, human), waiting - Reader.CHATGPT), human)
        if (showingReadingWords(song, lines)) savedLineSync.reread(song)
    }

    /**
     * How [song]'s kanji are sung in its [lines], [read] as the dictionary reads them, from UtaTen: asked only while the
     * words are read, in readings, Latin letters or kana. Checked again before each request, so one already sent
     * doesn't lead to another once that's been turned off, on screen or while a song is kept offline.
     */
    suspend fun sungReadingsOf(song: MusicMetadata, lines: List<String>, read: List<LineReading>): List<ReadingFix>? =
        sungReadings?.takeIf { uiState.learning.reads }?.of(song, lines, read) { uiState.learning.reads }

    fun setReadings(on: Boolean) {
        putLearningBool(KEY_READINGS, on) { copy(readings = on) }
        readingLayersChanged()
    }

    private fun readingLayersChanged() {
        if (uiState.learning.reads) {
            hearSinging()
        } else {
            cancelReadingOnly()
            cancelReadingScore()
        }
        learn()
    }

    /** Kept only once let go, [save], rather than at every step of the slider. */
    fun setReadingScale(scale: Float, save: Boolean) = putLearningFloat(KEY_READING_SCALE, scale, save) { copy(readingScale = scale) }

    /** Kept only once let go, [save], rather than at every step of the slider. */
    fun setWordsScale(scale: Float, save: Boolean) = putLearningFloat(KEY_WORDS_SCALE, scale, save) { copy(wordsScale = scale) }

    fun setWordsCentered(centered: Boolean) = putLearningBool(KEY_WORDS_CENTERED, centered) { copy(centered = centered) }

    /** Kept only once let go, [save], rather than at every step of the slider. */
    fun setTranslationScale(scale: Float, save: Boolean) = putLearningFloat(KEY_TRANSLATION_SCALE, scale, save) { copy(translationScale = scale) }

    fun setRomanized(on: Boolean) {
        putLearningBool(KEY_ROMANIZED, on) { copy(romanized = on) }
        readingLayersChanged()
    }

    fun setTranslation(on: Boolean) {
        putLearningBool(KEY_TRANSLATION, on) { copy(translation = on) }
        learn()
    }

    /** Spells romaji as typed, sensei, or as said, sensee, from now on. */
    fun setRomajiTyped(on: Boolean) = putLearningBool(KEY_ROMAJI_TYPED, on) { copy(romajiTyped = on) }

    /** Writes katakana in hiragana too where the words show in kana, どあ for ドア, from now on. */
    fun setKatakanaAsHiragana(on: Boolean) = putLearningBool(KEY_KATAKANA_AS_HIRAGANA, on) { copy(katakanaAsHiragana = on) }

    /** Shows the words as written, or only in kana or Latin letters, from now on. */
    fun setWordsAs(wordsAs: WordsAs) {
        preferences.edit { putString(KEY_WORDS_AS, wordsAs.name) }
        updateLearning { copy(wordsAs = wordsAs) }
        readingLayersChanged()
    }

    /** Asks for the translation again, after it couldn't be done. */
    fun retryTranslation() {
        // The translation starts at once, and says it's no longer failed as it does.
        learn()
    }

    /** Translates with ChatGPT, signed in, or with MyMemory, from now on. */
    fun setChatGptTranslation(on: Boolean) {
        preferences.edit { putBoolean(KEY_TRANSLATION_CHATGPT, on) }
        // What the other said is no answer from this one.
        translateAgain(uiState.learning.copy(chatGptTranslation = on))
    }

    /** The words shown translated again, as [learning] says to now, rather than as they were. */
    fun translateAgain(learning: Learning) {
        translationJob?.cancel()
        uiState = uiState.copy(learning = learning.copy(translations = emptyList(), titleMeaning = null, translating = false, translationFailed = false))
        learn()
    }

    /** The language lyrics and words are translated into: the one picked, or else the app's. */
    fun translateInto(): String =
        uiState.learning.into?.let { Translator.languageOf(Locale.forLanguageTag(it)) } ?: translationLanguage()

    /** Leaves songs in [languages], of [AppLanguage.untranslatedTags], untranslated from now on. */
    fun setUntranslated(languages: Set<String>) {
        val untranslated = knownLanguages(languages)
        preferences.edit { putStringSet(KEY_UNTRANSLATED, untranslated) }
        // The song shown may be in one of them now, or not any more.
        translateAgain(uiState.learning.copy(untranslated = untranslated))
    }

    /** Translates into [tag], one of [AppLanguage.translationTags], from now on, or into the app's own with null. */
    fun setTranslateInto(tag: String?) {
        val into = tag?.takeIf { it in AppLanguage.translationTags }
        preferences.edit { if (into == null) remove(KEY_TRANSLATE_INTO) else putString(KEY_TRANSLATE_INTO, into) }
        // Lines translated into the last language are no use in this one.
        uiState = uiState.copy(word = null)
        translateAgain(uiState.learning.copy(into = into))
    }

    companion object {
        private const val KEY_READINGS = "lyrics_readings"
        private const val KEY_ROMANIZED = "lyrics_romanized"
        private const val KEY_ROMAJI_TYPED = "lyrics_romaji_typed"
        private const val KEY_KATAKANA_AS_HIRAGANA = "lyrics_katakana_as_hiragana"
        private const val KEY_TRANSLATION = "lyrics_translation"
        private const val KEY_TRANSLATION_CHATGPT = "translation_chatgpt"
        private const val KEY_WORDS_AS = "lyrics_words_as"
        private const val KEY_TRANSLATE_INTO = "translate_into"
        private const val KEY_UNTRANSLATED = "untranslated_languages"
        private const val KEY_READING_SCALE = "reading_scale"
        private const val KEY_WORDS_SCALE = "words_scale"
        private const val KEY_WORDS_CENTERED = "words_centered"
        private const val KEY_TRANSLATION_SCALE = "translation_scale"

        internal fun load(preferences: SharedPreferences): Learning {
            val wordsScale = preferences.getFloat(KEY_WORDS_SCALE, 1f).coerceIn(MIN_WORDS_SCALE, MAX_WORDS_SCALE)
            return Learning(
                readings = preferences.getBoolean(KEY_READINGS, true),
                romanized = preferences.getBoolean(KEY_ROMANIZED, false),
                translation = preferences.getBoolean(KEY_TRANSLATION, false),
                chatGptTranslation = preferences.getBoolean(KEY_TRANSLATION_CHATGPT, true),
                into = preferences.getString(KEY_TRANSLATE_INTO, null)?.let(AppLanguage::translationTag),
                untranslated = knownLanguages(preferences.getStringSet(KEY_UNTRANSLATED, null).orEmpty()),
                readingScale = preferences.getFloat(KEY_READING_SCALE, READING_SCALE).coerceIn(MIN_READING_SCALE, MAX_READING_SCALE),
                wordsScale = wordsScale,
                // Until it's set, it's as big as the words, as it was when they went together.
                translationScale = preferences.getFloat(KEY_TRANSLATION_SCALE, wordsScale).coerceIn(MIN_WORDS_SCALE, MAX_WORDS_SCALE),
                centered = if (preferences.contains(KEY_WORDS_CENTERED)) preferences.getBoolean(KEY_WORDS_CENTERED, false) else null,
                wordsAs = preferences.choice(KEY_WORDS_AS, WordsAs.entries, WordsAs.WRITTEN),
                romajiTyped = preferences.getBoolean(KEY_ROMAJI_TYPED, false),
                katakanaAsHiragana = preferences.getBoolean(KEY_KATAKANA_AS_HIRAGANA, false)
            )
        }

        private fun knownLanguages(languages: Set<String>) = languages.filterTo(mutableSetOf()) { it in AppLanguage.untranslatedTags }
    }
}
