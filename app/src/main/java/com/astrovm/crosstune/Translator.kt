package com.astrovm.crosstune

import androidx.core.text.HtmlCompat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.utf8Size
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

/**
 * Lyrics, line by line, in another language, from Google Translate, or from MyMemory where it
 * can't. Neither asks for an account; MyMemory only translates so much a day. Each line is kept
 * once translated, so a chorus, or a song read again, costs nothing more.
 */

internal class Translator(
    private val client: OkHttpClient,
    private val cache: LookupCache,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    /**
     * [lines] in [target], each one's translation where it reads differently, or null where there's
     * nothing to translate; null for all of them when it couldn't be done, maybe offline or out of
     * the day's translations.
     */
    suspend fun translate(lines: List<String>, target: String): List<String?>? {
        val words = lines.filter(::hasWords).distinct()
        val found = mutableMapOf<String, String>()
        // Google's, kept or asked now; for the lines it can't do, e.g. offline or turned away, MyMemory's.
        val done = translated(words, found, { "$GOOGLE|$target|$it" }) { missing, onFound -> google(missing, target, onFound) } ||
            translated(words, found, { "|$target|$it" }) { missing, onFound -> myMemory(missing, target, onFound) }
        cache.save()
        // A line sung over and over is told each time: more than a song's is none.
        if (!done || lines.sumOf { found[it]?.utf8Size() ?: 0L } > MOST_BYTES) return null
        // A line already in [target] comes back as it was, and is no use under itself.
        return lines.map { line -> found[line]?.takeUnless { it.equals(line.trim(), ignoreCase = true) } }
    }

    /**
     * Into [found], each of [words] not there yet, as kept under [key] or else from [service].
     * Each batch translated is kept as it comes, so one failing later doesn't lose those, and
     * asking again only asks for the rest. More than a song's translation is none, and isn't kept.
     * Whether they all were.
     */
    private suspend fun translated(
        words: List<String>,
        found: MutableMap<String, String>,
        key: (String) -> String,
        service: suspend (List<String>, suspend (String, String) -> Unit) -> Boolean
    ): Boolean {
        // One kept blank, as Google's answer to it once was, is asked again.
        words.filter { it !in found }.forEach { line -> cache.get(key(line))?.takeIf(String::isNotBlank)?.let { found[line] = it } }
        val missing = words.filter { it !in found }
        var bytes = found.values.sumOf(String::utf8Size)
        return answeredOr(false) {
            missing.isEmpty() || service(missing) { line, translation ->
                bytes += translation.utf8Size()
                if (bytes > MOST_BYTES) throw IOException("more than a song's translation")
                found[line] = translation
                cache.put(key(line), translation)
            }
        }
    }

    /**
     * [line] with the spoken Korean the services read as other words written out, as a lyric
     * sings it: "암만 봐도" ("no matter how I look") came back about cancer, 암.
     */
    private fun written(line: String): String =
        SPOKEN_KOREAN.fold(line) { text, (spoken, written) -> text.replace(phoneRegex("(?<![가-힣])$spoken(?![가-힣])"), written) }

    /**
     * Google Translate, as Chrome's dictionary asks it, with no account: up to [GOOGLE_LINES] lines
     * at once, each its own row back. Rows other than the lines asked, e.g. turned away with a
     * page instead, leave the rest to MyMemory. [onFound] hears each line translated.
     */
    private suspend fun google(lines: List<String>, target: String, onFound: suspend (String, String) -> Unit): Boolean {
        for (batch in lines.chunked(GOOGLE_LINES)) {
            if (!translateBatch(batch, target, onFound)) return false
        }
        return true
    }

    private suspend fun translateBatch(batch: List<String>, target: String, onFound: suspend (String, String) -> Unit): Boolean {
        val rows = googleRows(batch, AUTO, target) ?: return false
        val found = rows.map { it.first }.toMutableList()
        for ((asked, from) in misreadAsEnglish(batch, rows, target)) {
            if (asked.isEmpty()) continue
            val lines = asked.map { batch[it] }
            // Of those that came back blank, the rest lose nothing.
            val again = if (asked.any { found[it].isNotBlank() }) googleRows(lines, from, target) ?: return false
            else answeredOr(null) { googleRows(lines, from, target) }.orEmpty()
            asked.zip(again).forEach { (i, row) -> found[i] = row.first }
        }
        // Google at times answers a line with nothing, and asked again, translates it. Still
        // nothing, it's left for the next time it's asked.
        val blank = found.indices.filter { found[it].isBlank() }
        if (blank.isNotEmpty()) answeredOr(null) { googleRows(blank.map { batch[it] }, AUTO, target) }?.let { again -> blank.forEachIndexed { at, i -> found[i] = again[at].first } }
        batch.forEachIndexed { i, line -> if (found[i].isNotBlank()) onFound(line, found[i]) }
        return true
    }

    private fun misreadAsEnglish(batch: List<String>, rows: List<Pair<String, String>>, target: String): List<Pair<List<Int>, String>> {
        val letters = batch.map { Normalizer.normalize(it, Normalizer.Form.NFC) }
        // English around a few words in the song's own language is taken for English, and those
        // words come back as they were: "Nơi ấy em chờ (I'm in love)", "맞잖아, crime signs". Asked
        // from the song's language, they're translated too. Only lines with letters English doesn't
        // write, so "Buy you Dom Pérignon" stays English.
        // A batch always has a line, so a row to read.
        val language = rows.groupingBy { it.second }.eachCount().maxBy { it.value }.key
        val mixed = if (language == ENGLISH || language == target) emptyList()
        else batch.indices.filter { i -> rows[i].second == ENGLISH && letters[i].codePoints().anyMatch { it > LATIN_1 && Character.isLetter(it) } }
        // Pidgin and English around a Yoruba word in a song mostly in English are taken for English
        // too: "Keep it moving, rọra baddie" stays so.
        val yoruba = batch.indices.filter { it !in mixed && rows[it].second == ENGLISH && target != YORUBA && yorubaLetters.containsMatchIn(letters[it]) }
        return listOf(mixed to language, yoruba to YORUBA)
    }

    /**
     * Google's rows for [lines], from [source]: each line in [target], with the language it was
     * read as. Asked from a language of its own, a row is the line alone. Null for other rows than
     * the lines asked.
     */
    private suspend fun googleRows(lines: List<String>, source: String, target: String): List<Pair<String, String>>? {
        val url = GOOGLE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("client", "dict-chrome-ex")
            .addQueryParameter("sl", source)
            .addQueryParameter("tl", target)
            .build()
        val form = FormBody.Builder().apply { lines.forEach { add("q", written(it)) } }.build()
        val rows = JSONArray(call(Request.Builder().url(url).post(form).build()))
        if (rows.length() != lines.size) return null
        return List(lines.size) { i ->
            val row = rows.optJSONArray(i)
            if (row != null) row.said(0) to row.said(1) else rows.said(i) to source
        }
    }

    /** What's said at [index], or nothing for a null, which isn't the word "null". */
    private fun JSONArray.said(index: Int): String = (opt(index) as? String).orEmpty().trim()

    /**
     * MyMemory takes up to [MYMEMORY_BYTES] at a time and keeps lines apart, so lines go in batches,
     * one per row. A batch that comes back with other rows than it went with is asked line by line.
     * [onFound] hears each line translated; whether they all were.
     */
    private suspend fun myMemory(lines: List<String>, target: String, onFound: suspend (String, String) -> Unit): Boolean {
        val batches = mutableListOf(mutableListOf<String>())
        lines.forEach { line ->
            val batch = batches.last()
            if (batch.isNotEmpty() && (batch + line).joinToString("\n").toByteArray().size > MYMEMORY_BYTES) batches += mutableListOf(line) else batch += line
        }
        for (batch in batches) {
            val rows = myMemoryRows(batch.joinToString("\n", transform = ::written), target) ?: return false
            if (rows.size == batch.size) {
                batch.zip(rows).forEach { (line, row) -> onFound(line, row) }
            } else {
                batch.forEach { line ->
                    val one = myMemoryRows(written(line), target) ?: return false
                    onFound(line, one.joinToString(" "))
                }
            }
        }
        return true
    }

    private suspend fun myMemoryRows(text: String, target: String): List<String>? {
        val url = MYMEMORY_URL.toHttpUrl().newBuilder()
            .addQueryParameter("q", text)
            .addQueryParameter("langpair", "Autodetect|$target")
            .build()
        val request = Request.Builder().url(url).get().build()
        val (answered, body) = client.newCall(request).answer(ioDispatcher) { it.isSuccessful to it.body.stringAtMost() }
        val json = JSONObject(body)
        // Words already in [target] are refused rather than given back, so they're given back here.
        if (json.optString("responseDetails").contains(SAME_LANGUAGE, ignoreCase = true)) return text.split("\n")
        // Out of the day's translations, it says so with a status other than 200, and "translates" into that notice.
        if (!answered || json.optInt("responseStatus") != 200 || json.opt("quotaFinished") == true) return null
        val translated = json.getJSONObject("responseData").opt("translatedText") as? String ?: return null
        return translated.split("\n").map { row ->
            // A line of a song stays one, whatever tags break it.
            val html = withLooseBrackets(row).replace(NAMED_GAP, " ")
            HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY).split('\n', '\t', ' ').filter(String::isNotEmpty).joinToString(" ").trim()
        }
    }

    /**
     * [row] of a page with each "<" that starts no tag written out: whatever follows one would go
     * with it, as if in a tag that never ends, so "Te <3" would be read as "Te".
     */
    private fun withLooseBrackets(row: String): String {
        val parts = row.split('<')
        return parts.first() + parts.drop(1).joinToString("") { part ->
            val startsTag = part.removePrefix("/").take(1).hasLatin() && '>' in part
            (if (startsTag) "<" else "&lt;") + part
        }
    }

    /**
     * What [word] means, from Wiktionary's dictionary, for when translating it gives it back as it
     * was: a word already in [language]. Only English has one to ask; null without an entry.
     */
    suspend fun define(word: String, language: String): Definition? {
        if (Locale.forLanguageTag(language).language != "en") return null
        val url = WIKTIONARY_URL.toHttpUrl().newBuilder().addPathSegment(word.lowercase(Locale.ROOT)).build()
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build()
        return answeredOr(null) {
            val entries = JSONObject(call(request))
            // The word's own language comes first; its first sense is the one most meant.
            val senses = entries.optJSONArray(entries.keys().asSequence().firstOrNull() ?: return null) ?: return null
            (0 until senses.length()).asSequence()
                .map(senses::getJSONObject)
                .flatMap { sense ->
                    val type = sense.optString("partOfSpeech").lowercase(Locale.ROOT).ifBlank { null }
                    sense.optJSONArray("definitions")?.let { list -> (0 until list.length()).map { Definition(type, list.getJSONObject(it).optString("definition")) } }.orEmpty()
                }
                // Wiktionary sends its page styling along with some definitions, which isn't text to show.
                .map { it.copy(meaning = HtmlCompat.fromHtml(styleSheets.cutFrom(it.meaning), HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()) }
                .firstOrNull { it.meaning.isNotEmpty() }
        }
    }

    private suspend fun call(request: Request): String = client.newCall(request).answer(ioDispatcher) { response ->
        if (!response.isSuccessful) throw IOException("Translation service returned ${response.code}")
        response.body.stringAtMost()
    }

    companion object {
        const val GOOGLE_URL = "https://clients5.google.com/translate_a/t"
        const val MYMEMORY_URL = "https://api.mymemory.translated.net/get"
        const val WIKTIONARY_URL = "https://en.wiktionary.org/api/rest_v1/page/definition"
        /** The most a song's translation takes, each time a line is sung. */
        private const val MOST_BYTES = 4L * 1024 * 1024
        /** What MyMemory says, as a 403, for words already in the language asked for. */
        private const val SAME_LANGUAGE = "DISTINCT LANGUAGES"
        /** Wikimedia asks to be told who's calling. */
        private const val USER_AGENT = "Crosstune (https://github.com/astrovm/crosstune)"
        /** Spoken forms, each a word of its own, and how they're written; the longer first, as one holds another. */
        private val SPOKEN_KOREAN = listOf("암만해도" to "아무래도", "암만" to "아무리", "글구" to "그리고", "멀" to "뭘")

        /** Google working out what language each line is in. */
        private const val AUTO = "auto"
        private const val YORUBA = "yo"
        private const val ENGLISH = "en"
        /** Letters Yoruba writes and English doesn't, e.g. "ọmọ", "ṣé". */
        private val yorubaLetters = phoneRegex("[ẹọṣẸỌṢ]")

        /** A line break or a tab as a page can write it, which [HtmlCompat] leaves out, making one word of the two around it. */
        private val NAMED_GAP = phoneRegex("&(?:#0*(?:9|10|13)|#[xX]0*[9aAdD]|Tab|NewLine)(?![0-9a-zA-Z]);?")

        /** The last of the letters English borrows, as in café and Pérignon. */
        private const val LATIN_1 = 0xFF

        /** Lines asked of Google at once: a whole song, most of the time. */
        const val GOOGLE_LINES = 100
        /** Where Google's translations are kept, apart from MyMemory's. */
        private const val GOOGLE = "google"
        /** MyMemory's limit on what's sent at once is 500 bytes; a little under, to be safe. */
        const val MYMEMORY_BYTES = 450

        /**
         * The language lyrics are translated into for [locale], the app's own: where it's spoken
         * there when that's one of [AppLanguage.translationTags], e.g. "es-ES", else the language's first.
         */
        fun languageOf(locale: Locale): String {
            val language = AppLanguage.codeOf(locale.language)
            // Traditional Chinese is written in Taiwan, Hong Kong and Macao, unless its script says otherwise.
            val region = if (language != "zh") locale.country else when (locale.script) {
                "Hant" -> "TW"
                "Hans" -> "CN"
                else -> if (locale.country in setOf("HK", "MO")) "TW" else locale.country
            }
            val regional = "$language-$region"
            return if (regional in AppLanguage.translationTags) regional else AppLanguage.translationTag(language) ?: language
        }
    }

}

/** What a word means, and what [type] of word it is, e.g. "noun", when the dictionary says. */
internal data class Definition(val type: String?, val meaning: String)

/** A page's styling, as Wiktionary leaves in some definitions. */
internal val styleSheets = PageParts(phoneRegex("<style", RegexOption.IGNORE_CASE), phoneRegex("</style>", RegexOption.IGNORE_CASE))
