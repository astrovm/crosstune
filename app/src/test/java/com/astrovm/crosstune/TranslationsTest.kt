package com.astrovm.crosstune

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every language has to carry the whole app, or Android silently shows English for what is missing
 * (or, with a bad placeholder, crashes while formatting). Reads the resource files directly, since
 * a test can only load one language at a time.
 */
@RunWith(RobolectricTestRunner::class)
class TranslationsTest {

    /**
     * Resource folder to store-listing folder. Spanish and Portuguese folders also serve the other
     * countries' speakers, and Indonesian has to be `in`: Android matches it under that old code
     * (`values-id` compiles but never loads).
     */
    private val languages = mapOf(
        "values-es" to "es",
        "values-pt" to "pt-BR",
        "values-de" to "de-DE",
        "values-fr" to "fr-FR",
        "values-ru" to "ru-RU",
        "values-in" to "id",
        "values-tr" to "tr-TR",
        "values-it" to "it-IT",
        "values-ja" to "ja-JP",
        "values-ko" to "ko-KR",
        "values-zh-rCN" to "zh-CN",
        "values-zh-rTW" to "zh-TW",
        "values-hi" to "hi-IN",
        "values-pl" to "pl-PL",
        "values-nl" to "nl-NL"
    )

    private val res = File("src/main/res")
    private val store = File("../fastlane/metadata/android")
    private val placeholder = Regex("""%\d\$[sd]|%[sd]|\{query\}""")

    /** name to text, for the strings that are meant to be translated. */
    private fun strings(folder: String): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res, "$folder/strings.xml"))
        val nodes = document.documentElement.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }
            .filter { it.getAttribute("translatable") != "false" }
            .associate { it.getAttribute("name") to it.textContent }
    }

    private val english = strings("values")

    @Test
    fun everyLanguageHasEveryTranslatableString() {
        for (folder in languages.keys) {
            val translated = strings(folder)
            assertEquals("$folder is missing strings", emptySet<String>(), english.keys - translated.keys)
            assertEquals("$folder has strings that don't exist", emptySet<String>(), translated.keys - english.keys)
        }
    }

    @Test
    fun placeholdersSurviveTranslation() {
        for (folder in languages.keys) {
            for ((name, text) in strings(folder)) {
                assertEquals(
                    "$folder/$name",
                    placeholder.findAll(english.getValue(name)).map { it.value }.sorted().toList(),
                    placeholder.findAll(text).map { it.value }.sorted().toList()
                )
                assertTrue("$folder/$name is blank", text.isNotBlank())
            }
        }
    }

    @Test
    fun nothingIsLeftUntranslated() {
        // A few short words are the same in some languages (Playlist, Album), but a whole sentence never is.
        for (folder in languages.keys) {
            val same = strings(folder).filter { (name, text) -> text == english.getValue(name) && text.split(' ').size > 2 }
            assertEquals("$folder has English sentences", emptyMap<String, String>(), same)
        }
    }

    @Test
    fun everyLanguageHasAStoreListingWithinTheStoreLimits() {
        for (folder in languages.values + "en-US") {
            val title = File(store, "$folder/title.txt").readText().trim()
            val short = File(store, "$folder/short_description.txt").readText().trim()
            val full = File(store, "$folder/full_description.txt").readText().trim()
            assertTrue("$folder title '$title'", title.isNotEmpty() && title.length <= 30)
            assertTrue("$folder short description is ${short.length} characters", short.isNotEmpty() && short.length <= 80)
            assertTrue("$folder full description is ${full.length} characters", full.isNotEmpty() && full.length <= 4000)
            // The same structure as the English listing, so no section goes missing.
            assertEquals("$folder <b> sections", "<b>".toRegex().findAll(File(store, "en-US/full_description.txt").readText()).count(), "<b>".toRegex().findAll(full).count())
            assertEquals("$folder list items", "<li>".toRegex().findAll(File(store, "en-US/full_description.txt").readText()).count(), "<li>".toRegex().findAll(full).count())
        }
    }

    /** The listing's privacy paragraph stays short: it says how long reports are kept and links the whole policy, in its language. */
    @Test
    fun everyStoreListingLinksThePrivacyPolicyInItsLanguage() {
        for (folder in languages.values + "en-US") {
            val privacy = File(store, "$folder/full_description.txt").readText().trim().substringAfterLast("<b>")
            val site = if (folder == "en-US") "" else listOf(folder.lowercase(), folder.substringBefore('-')).first { File("../docs/$it/privacy/index.html").exists() } + "/"
            assertTrue(privacy, privacy.endsWith("https://crosstune.cc/${site}privacy/"))
            assertTrue(privacy, "180" in privacy)
        }
    }

    /** The locales a locale config offers, by their names in it. */
    private fun offered(file: File): Set<String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("locale")
        return (0 until nodes.length).map { (nodes.item(it) as org.w3c.dom.Element).getAttribute("android:name") }.toSet()
    }

    @Test
    fun languagesAreOfferedInAndroidsPerAppLanguageSetting() {
        // Listed here, not generated from the res folders: Compose UI's folders for a region (values-pt-rBR) each
        // need a folder of the app's own to hold what it says, and each would be a language of its own in the setting.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:localeConfig=\"@xml/locales_config\""))
        assertFalse(File("build.gradle.kts").readText().contains("generateLocaleConfig = true"))
        val folders = res.list().orEmpty().filter { it.startsWith("values-") && File(res, "$it/strings.xml").exists() }.toSet()
        assertEquals(languages.keys, folders)
        val tags = setOf("en-US") + languages.keys.map { it.removePrefix("values-").replace("-r", "-") }
        for (file in listOf("xml/locales_config.xml", "xml-v35/locales_config.xml")) assertEquals(file, tags, offered(File(res, file)))
        // Android 15 reads the default from resources.properties; older versions from the config itself.
        assertTrue(File(res, "xml/locales_config.xml").readText().contains("android:defaultLocale=\"en-US\""))
        assertFalse(File(res, "xml-v35/locales_config.xml").readText().contains("defaultLocale"))
        assertTrue(File(res, "resources.properties").readText().contains("unqualifiedResLocale=en-US"))
    }

    /**
     * The folders of a region, in [res]: any of its values folders that isn't a language of the app or only a theme's. In whatever form
     * its name takes, `values-pt-rBR`, `values-fil-rPH` or `values-b+es+419`, and any other qualifier, as it too is not the app's words.
     */
    private fun regionFolders(res: File): Set<String> = res.list().orEmpty().filter { folder ->
        folder.startsWith("values-") && folder !in languages.keys && File(res, folder).list().orEmpty().any { it != "themes.xml" }
    }.toSet()

    /**
     * What is wrong with the folders of a region in [res], if anything: each holds one file, close_sheet.xml, and in it one
     * thing, the string close_sheet, not another string, a plurals, a string-array or anything else a resources file can hold.
     */
    private fun regionFolderProblems(res: File): List<String> = regionFolders(res).sorted().flatMap { folder ->
        val files = File(res, folder).list().orEmpty().toList()
        val held = File(res, "$folder/close_sheet.xml").takeIf { it.exists() }?.let { file ->
            val children = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.childNodes
            (0 until children.length).map { children.item(it) }.filterIsInstance<org.w3c.dom.Element>()
                .map { "${it.tagName} ${it.getAttribute("name")}" }
        }.orEmpty()
        listOfNotNull(
            "$folder holds $files, not close_sheet.xml alone".takeIf { files != listOf("close_sheet.xml") },
            "$folder holds $held in close_sheet.xml, not string close_sheet alone".takeIf { held != listOf("string close_sheet") }
        )
    }

    /** Compose UI and Material 3 ship these regions with their own words for the sheet's close label, which beat the language's. */
    @Test
    fun aFolderOfARegionHoldsOnlyTheSheetCloseLabelAndIsNotALanguage() {
        assertEquals(setOf("values-pt-rBR", "values-pt-rPT", "values-es-rUS", "values-fr-rCA", "values-zh-rHK"), regionFolders(res))
        assertEquals(emptyList<String>(), regionFolderProblems(res))
    }

    /** A folder of a region is also `values-b+es+419` or `values-fil-rPH`, and one that holds another string or file is a language by another name. */
    @Test
    fun aFolderOfARegionInAnyFormIsHeldToTheSheetCloseLabelToo() {
        val folder = java.nio.file.Files.createTempDirectory("res").toFile()
        fun write(name: String, file: String, vararg strings: String) {
            File(folder, "$name/$file").also { checkNotNull(it.parentFile).mkdirs() }
                .writeText("<resources>" + strings.joinToString("") { "<string name=\"$it\">x</string>" } + "</resources>")
        }
        write("values", "strings.xml", "app_name")
        write("values-night", "themes.xml")
        write("values-de", "strings.xml", "app_name")
        write("values-fil-rPH", "close_sheet.xml", "close_sheet")
        write("values-b+es+419", "close_sheet.xml", "close_sheet", "app_name")
        write("values-pt-rBR", "strings.xml", "close_sheet")
        write("values-sr-rRS", "close_sheet.xml", "close_sheet")
        File(folder, "values-fr-rBE/close_sheet.xml").also { checkNotNull(it.parentFile).mkdirs() }
            .writeText("<resources><string name=\"close_sheet\">x</string><plurals name=\"sheets\"><item quantity=\"one\">x</item></plurals></resources>")
        File(folder, "values-fr-rCH/close_sheet.xml").also { checkNotNull(it.parentFile).mkdirs() }
            .writeText("<resources><string-array name=\"close_sheet\"><item>x</item></string-array></resources>")
        try {
            assertEquals(setOf("values-fil-rPH", "values-b+es+419", "values-pt-rBR", "values-sr-rRS", "values-fr-rBE", "values-fr-rCH"), regionFolders(folder))
            assertEquals(
                listOf(
                    "values-b+es+419 holds [string close_sheet, string app_name] in close_sheet.xml, not string close_sheet alone",
                    "values-fr-rBE holds [string close_sheet, plurals sheets] in close_sheet.xml, not string close_sheet alone",
                    "values-fr-rCH holds [string-array close_sheet] in close_sheet.xml, not string close_sheet alone",
                    "values-pt-rBR holds [strings.xml], not close_sheet.xml alone",
                    "values-pt-rBR holds [] in close_sheet.xml, not string close_sheet alone"
                ),
                regionFolderProblems(folder)
            )
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "es")
    fun spanishShowsSpanish() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(strings("values-es").getValue("settings_title"), app.getString(R.string.settings_title))
        assertNotEquals(english.getValue("settings_title"), app.getString(R.string.settings_title))
    }

    @Test
    @Config(qualifiers = "es-rMX")
    fun otherSpanishSpeakersGetSpanishToo() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertNotEquals(english.getValue("settings_title"), app.getString(R.string.settings_title))
    }

    @Test
    @Config(qualifiers = "pt-rPT")
    fun portugalGetsPortugueseToo() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertNotEquals(english.getValue("settings_title"), app.getString(R.string.settings_title))
    }

    @Test
    @Config(qualifiers = "in")
    fun indonesianIsFoundUnderItsOldCodeToo() {
        // Some Android versions still report Indonesian as "in", others as "id".
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(strings("values-in").getValue("settings_title"), app.getString(R.string.settings_title))
        assertNotEquals(english.getValue("settings_title"), app.getString(R.string.settings_title))
    }

    @Test
    @Config(qualifiers = "id")
    fun indonesianIsFoundUnderItsCurrentCode() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(strings("values-in").getValue("settings_title"), app.getString(R.string.settings_title))
    }

    @Test
    @Config(qualifiers = "zh-rTW")
    fun taiwanGetsTraditionalChinese() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(strings("values-zh-rTW").getValue("settings_title"), app.getString(R.string.settings_title))
        assertNotEquals(strings("values-zh-rCN").getValue("settings_title"), app.getString(R.string.settings_title))
    }

    @Test
    @Config(qualifiers = "zh-rHK")
    fun hongKongGetsTraditionalChineseToo() {
        // Hong Kong writes Traditional, so Android picks Taiwan's over China's Simplified.
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(strings("values-zh-rTW").getValue("settings_title"), app.getString(R.string.settings_title))
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun chinaKeepsSimplifiedChinese() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(strings("values-zh-rCN").getValue("settings_title"), app.getString(R.string.settings_title))
    }

    @Test
    @Config(qualifiers = "ja")
    fun formatArgumentsWorkInTranslatedText() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(app.getString(R.string.setup_step, 2, 4).let { "2" in it && "4" in it })
        assertTrue(app.getString(R.string.open_app_link_settings_button, "Spotify").contains("Spotify"))
    }
}
