package com.astrovm.crosstune

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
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
}
