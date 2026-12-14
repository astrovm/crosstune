package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Review of #1338: Japanese and Chinese put no space between a number and its counter ("6個中"). With one, a line may end between them, and
 * the number is left alone on a line without its "個" (a line end beside a space is none that [splitsAWord] refuses).
 */
class CountersTest {
    private fun isLetter(c: Char) = Character.UnicodeScript.of(c.code).let { it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA }

    /** Each text of [tag]'s strings.xml (a string, or the item of a plural) with a number, a space and then a Han or kana letter (its counter). */
    private fun spaced(tag: String): List<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/${valuesFolder(tag)}/strings.xml"))
        val texts = doc.getElementsByTagName("string").let { all -> (0 until all.length).map { all.item(it) } } +
            doc.getElementsByTagName("item").let { all -> (0 until all.length).map { all.item(it) } }
        val number = "%\\d+\\$\\d?d|\\d".toRegex()
        return texts.map { it.textContent }.filter { text ->
            number.findAll(text).any { found ->
                val after = text.getOrNull(found.range.last + 2)
                text.getOrNull(found.range.last + 1) == ' ' && after != null && isLetter(after)
            }
        }
    }

    @Test
    fun japaneseAndChineseHaveNoSpaceBetweenANumberAndItsCounter() {
        for (tag in listOf("ja", "zh-CN", "zh-TW")) assertEquals("$tag strings with a number spaced from a letter", emptyList<String>(), spaced(tag))
    }
}
