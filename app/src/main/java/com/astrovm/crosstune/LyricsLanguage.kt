package com.astrovm.crosstune

import android.content.Context
import android.icu.util.ULocale
import android.os.Build
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import android.view.textclassifier.TextLanguage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The language a song's words are in, as [AppLanguage.untranslatedTags] has it, e.g. "en"; null when it can't be told. */
internal fun interface LyricsLanguage {
    suspend fun of(lines: List<String>): String?
}

/**
 * Told by Android itself, on the phone, from 10 on; before that it can't be. Only a sure answer
 * counts, so a song mixing languages, or with too few words to tell, isn't taken for one of them.
 */
internal class AndroidLyricsLanguage(
    private val context: Context,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** What tells, Android's own unless a test stands in for it. */
    private val classifier: () -> TextClassifier? = { context.getSystemService(TextClassificationManager::class.java)?.textClassifier }
) : LyricsLanguage {
    override suspend fun of(lines: List<String>): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val text = lines.filter(::hasWords).joinToString("\n").take(MAX_CHARS)
        if (text.isEmpty()) return null
        // Android doesn't allow asking from the main thread.
        return withContext(dispatcher) {
            try {
                val told = (classifier() ?: return@withContext null).detectLanguage(TextLanguage.Request.Builder(text).build())
                if (told.localeHypothesisCount == 0) return@withContext null
                val locale = told.getLocale(0)
                // Chinese is told by how the whole song is written.
                tagOf(locale, lines.joinToString("")).takeIf { it.isNotEmpty() && told.getConfidenceScore(locale) >= SURE }
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    private companion object {
        /** Enough of the words to tell, and no more for Android to read through. */
        const val MAX_CHARS = 1_000
        const val SURE = 0.8f
    }
}

/**
 * The language of [locale] as [AppLanguage.untranslatedTags] has it: by the code [AppLanguage.codeOf] gives it, and
 * Chinese by how it's told to be written, or where it's spoken, or else by how [text] is written.
 */
internal fun tagOf(locale: ULocale, text: String): String = when {
    locale.language != "zh" -> AppLanguage.codeOf(locale.language)
    locale.script == "Hant" -> "zh-TW"
    locale.script == "Hans" -> "zh-CN"
    locale.country in TRADITIONAL_IN -> "zh-TW"
    locale.country in SIMPLIFIED_IN -> "zh-CN"
    else -> if (traditional(text)) "zh-TW" else "zh-CN"
}

/** Where Chinese is written in traditional characters, and in simplified ones. */
private val TRADITIONAL_IN = setOf("TW", "HK", "MO")
private val SIMPLIFIED_IN = setOf("CN", "SG")

/** Whether [line] has words to translate, or to tell its language by. */
internal fun hasWords(line: String): Boolean = line.codePoints().anyMatch(Character::isLetter)

/**
 * Whether Chinese [text] is written in traditional characters, as in Taiwan and Hong Kong, rather
 * than simplified ones: by the common characters each writes its own way, e.g. 這 rather than 这.
 */
private fun traditional(text: String): Boolean =
    text.count { it in TRADITIONAL } > text.count { it in SIMPLIFIED }

/** Common characters written one way in simplified Chinese and another in traditional, each beside its other. */
private const val SIMPLIFIED = "们这说时国来对会过还发么问为门开关见长东车书学买卖听话语网电写飞爱经现让应头员边气马鸟龙梦泪恋"
private const val TRADITIONAL = "們這說時國來對會過還發麼問為門開關見長東車書學買賣聽話語網電寫飛愛經現讓應頭員邊氣馬鳥龍夢淚戀"
