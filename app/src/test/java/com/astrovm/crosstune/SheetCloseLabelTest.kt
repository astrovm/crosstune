package com.astrovm.crosstune

import android.app.Application
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What TalkBack says for the tap beside a sheet that puts it away, in each language, and in the regions
 * Compose UI ships a folder of its own for: Material draws that scrim and labels it with Compose UI's
 * `close_sheet`, whose German is "Tabelle schließen" (close table) and Brazilian Portuguese "Fechar
 * planilha" (close spreadsheet). The labels here are Material 3's own for its bottom sheet, so it reads the
 * same as in any Material 3 app, with the app's own word for "close" where Material's differs (hi, in, ja):
 * each one closes the bottom sheet, and none names a table, a spreadsheet or a sheet of paper alone. Each
 * test opens a sheet in one language and reads the label off the scrim, as the screen reader does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SheetCloseLabelTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** The labels of what a tap closes: the scrim is the one thing in the sheet's window that clicks and has words but no text. */
    private fun closeLabels(): List<String> {
        compose.setContent { CrosstuneTheme { ScreenSheet({}) { Text("Sheet words") } } }
        compose.waitForIdle()
        val clickable = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)
        val described = SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)
        return compose.onAllNodes(clickable and described).fetchSemanticsNodes()
            .flatMap { it.config[SemanticsProperties.ContentDescription] }
    }

    private fun assertHears(expected: String) {
        val labels = closeLabels()
        assertEquals(labels.toString(), true, expected in labels)
    }

    @Test
    fun englishReadsAsClosingTheSheet() = assertHears("Close sheet")

    @Test
    @Config(qualifiers = "de")
    fun germanReadsAsClosingTheBottomViewNotATable() = assertHears("Ansicht am unteren Rand schließen")

    @Test
    @Config(qualifiers = "es")
    fun spanishReadsAsClosingTheBottomSheet() = assertHears("Cerrar hoja inferior")

    @Test
    @Config(qualifiers = "fr")
    fun frenchReadsAsClosingTheBottomSheet() = assertHears("Fermer la bottom sheet")

    @Test
    @Config(qualifiers = "hi")
    fun hindiReadsAsClosingTheBottomSheet() = assertHears("बॉटम शीट बंद करें")

    @Test
    @Config(qualifiers = "in")
    fun indonesianReadsAsClosingTheBottomSheet() = assertHears("Tutup sheet bawah")

    @Test
    @Config(qualifiers = "it")
    fun italianReadsAsClosingTheBottomPanel() = assertHears("Chiudi il riquadro inferiore")

    @Test
    @Config(qualifiers = "ja")
    fun japaneseReadsAsClosingTheBottomSheet() = assertHears("ボトムシートを閉じる")

    @Test
    @Config(qualifiers = "ko")
    fun koreanReadsAsClosingTheBottomSheet() = assertHears("하단 시트 닫기")

    @Test
    @Config(qualifiers = "nl")
    fun dutchReadsAsClosingTheBottomSheet() = assertHears("Blad onderaan sluiten")

    @Test
    @Config(qualifiers = "pl")
    fun polishReadsAsClosingTheBottomPanel() = assertHears("Zamknij planszę dolną")

    @Test
    @Config(qualifiers = "pt")
    fun portugueseReadsAsClosingTheBottomPage() = assertHears("Fechar página inferior")

    @Test
    @Config(qualifiers = "ru")
    fun russianReadsAsClosingTheBottomScreen() = assertHears("Закрыть нижний экран")

    @Test
    @Config(qualifiers = "tr")
    fun turkishReadsAsClosingTheBottomPage() = assertHears("Alt sayfayı kapat")

    @Test
    @Config(qualifiers = "zh-rCN")
    fun simplifiedChineseReadsAsClosingTheBottomPanel() = assertHears("关闭底部动作条")

    @Test
    @Config(qualifiers = "zh-rTW")
    fun taiwaneseChineseReadsAsClosingTheBottomMenu() = assertHears("關閉底部功能表")

    // A folder for a region wins over the language's, so Compose UI's own for these, whose words are a
    // spreadsheet's, are held by the app's folder of the same region. Android also gives Latin America's
    // Spanish, Mexico's and Argentina's, the United States' folder before plain Spanish, so that one holds them.

    @Test
    @Config(qualifiers = "pt-rBR")
    fun brazilianPortugueseReadsAsClosingTheBottomPageNotASpreadsheet() = assertHears("Fechar página inferior")

    @Test
    @Config(qualifiers = "pt-rPT")
    fun europeanPortugueseReadsAsClosingTheBottomSection() = assertHears("Fechar secção inferior")

    @Test
    @Config(qualifiers = "es-rUS")
    fun unitedStatesSpanishReadsAsClosingTheBottomSheet() = assertHears("Cerrar hoja inferior")

    @Test
    @Config(qualifiers = "es-rMX")
    fun mexicanSpanishIsServedByTheUnitedStatesFolderAndReadsAsClosingTheBottomSheet() = assertHears("Cerrar hoja inferior")

    @Test
    @Config(qualifiers = "es-rAR")
    fun argentineSpanishIsServedByTheUnitedStatesFolderAndReadsAsClosingTheBottomSheet() = assertHears("Cerrar hoja inferior")

    @Test
    @Config(qualifiers = "es-rES")
    fun spanishInSpainReadsAsClosingTheBottomSheet() = assertHears("Cerrar hoja inferior")

    @Test
    @Config(qualifiers = "fr-rCA")
    fun canadianFrenchReadsAsClosingTheContentAreaAtTheBottom() = assertHears("Fermer la zone de contenu dans le bas de l'écran")

    @Test
    @Config(qualifiers = "zh-rHK")
    fun hongKongChineseReadsAsClosingTheBottomPanelNotAForm() = assertHears("關閉頁底面板")

    /** Every `close_sheet` the app wrote itself: in values/, a language's folder or a region's. */
    private fun ownLabels(res: File): Set<String> = res.listFiles().orEmpty().filter { it.name.startsWith("values") }
        .flatMap { listOf(File(it, "strings.xml"), File(it, "close_sheet.xml")) }.filter { it.exists() }
        .mapNotNull { file ->
            val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
            (0 until strings.length).map { strings.item(it) as org.w3c.dom.Element }
                .firstOrNull { it.getAttribute("name") == "close_sheet" }?.textContent?.replace("\\'", "'")
        }.toSet()

    /**
     * The invisible marks of the words of Compose's pseudo-locale en-XC, which English with no region, as the app's own language
     * picker sets it, reads from, in front of the app's own English: the same words wrapped in marks for the direction of the text.
     */
    private val bidiMarks = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069]")

    /**
     * The built app's resources hold the folders of every library too, and Compose UI or Material 3 may ship a
     * folder of a region of a language the app has (fr-rBE, ...) with words of its own for the label, which beats
     * the app's folder of the language. So every locale they hold, in a language the app ships, has to read a label
     * the app wrote. English is one: Compose's en-GB, en-AU, en-CA and en-IN beat the app's own English. Android's
     * pseudo-locales, for looking at layouts (en-XA, en-XC, ar-XB), are no language of a phone.
     */
    @Test
    fun everyLocaleInTheBuiltResourcesOfALanguageTheAppShipsReadsALabelTheAppWrote() {
        val res = File("src/main/res")
        val own = ownLabels(res)
        val shipped = setOf("en") + res.list().orEmpty().filter { it.startsWith("values-") && File(res, "$it/strings.xml").exists() }
            .map { it.removePrefix("values-").substringBefore('-') }
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tags = app.assets.locales.filter { tag ->
            val locale = Locale.forLanguageTag(tag)
            locale.country !in setOf("XA", "XB", "XC") && locale.language.let { if (it == "id") "in" else it } in shipped
        }
        // Read from the resources, so a library that stops shipping the folders can't leave this test passing on nothing.
        assertEquals(true, listOf("en-GB", "en-AU", "en-CA", "en-IN", "pt-BR", "pt-PT", "es-US", "fr-CA", "zh-HK", "zh-TW", "de", "ja").all { it in tags })
        val wrong = tags.mapNotNull { tag ->
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
            val label = context.getString(R.string.close_sheet)
            "$tag reads \"$label\"".takeIf { label.replace(bidiMarks, "") !in own }
        }
        assertEquals("Locales that read a label the app didn't write", emptyList<String>(), wrong)
    }

    /** The locale a folder of the app's `res` is for, as the table names it: values-fr-rBE and values-b+fr+BE are "fr-BE". */
    private fun tagOfFolder(name: String): String? = Regex("values-(?:b\\+([a-z]{2,3}(?:\\+[A-Za-z0-9]{2,4})*)|([a-z]{2,3})(?:-r([A-Z]{2}|[0-9]{3}))?)").matchEntire(name)?.let { match ->
        match.groupValues[1].replace('+', '-').ifEmpty { listOf(match.groupValues[2], match.groupValues[3]).filter { it.isNotEmpty() }.joinToString("-") }
    }

    /**
     * Compose UI or Material 3 may ship `close_sheet` in the folder of a region of a language the app has (fr-rBE,
     * de-rCH, ...), and a region's folder beats the language's, so a phone there would read the library's words again,
     * which name a table or a spreadsheet in some languages. This reads the built resource table for each locale that has
     * a value of its own for the label. The ones in a language the app ships with a region have to be a folder of the app's
     * own, as the five regions it holds today are. English is left out: its regions (en-GB, en-AU, en-CA, en-IN, and the
     * pseudo-locales) read the app's own English, and the test above fails if a library's changes.
     */
    @Test
    fun everyRegionTheBuiltResourcesHoldTheLabelForInALanguageTheAppShipsIsAFolderOfTheApp() {
        val res = File("src/main/res")
        val own = res.list().orEmpty().filter { File(res, "$it/strings.xml").exists() || File(res, "$it/close_sheet.xml").exists() }.mapNotNull { tagOfFolder(it) }.toSet()
        val shipped = res.list().orEmpty().filter { File(res, "$it/strings.xml").exists() }.mapNotNull { tagOfFolder(it)?.substringBefore('-') }.toSet()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val held = ResourceTableLocales.tagsWithAValueFor(File(app.packageResourcePath), R.string.close_sheet)
        val regions = held.filter { '-' in it && it.substringBefore('-').let { language -> (if (language == "id") "in" else language) in shipped } }
        // The five regions the app holds today, read from the table: if they're not there, it isn't the table of the whole app.
        assertEquals(true, regions.containsAll(listOf("pt-BR", "pt-PT", "es-US", "fr-CA", "zh-HK")))
        assertEquals("Regions of a language the app has, with no folder of the app's own", emptyList<String>(), regions.filter { it !in own }.sorted())
    }
}
