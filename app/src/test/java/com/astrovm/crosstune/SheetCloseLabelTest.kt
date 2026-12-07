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
 * What TalkBack says for the tap beside a sheet that puts it away. Material draws that scrim and labels
 * it with `close_sheet` from Compose UI's own resources, whose German is "Tabelle schließen" (close
 * table), and Portuguese "Fechar planilha" (close spreadsheet): the app overrides the string in each
 * language, so each one names a sheet, not a table. Each test opens a sheet in one language and reads
 * the label off the scrim, as the screen reader does.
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

    private fun assertCloses(expected: String) {
        val labels = closeLabels()
        assertEquals(labels.toString(), true, expected in labels)
    }

    @Test
    fun english() = assertCloses("Close sheet")

    @Test
    @Config(qualifiers = "de")
    fun german() = assertCloses("Ansicht am unteren Rand schließen")

    @Test
    @Config(qualifiers = "es")
    fun spanish() = assertCloses("Cerrar hoja inferior")

    @Test
    @Config(qualifiers = "fr")
    fun french() = assertCloses("Fermer la bottom sheet")

    @Test
    @Config(qualifiers = "hi")
    fun hindi() = assertCloses("शीट बंद करें")

    @Test
    @Config(qualifiers = "in")
    fun indonesian() = assertCloses("Tutup sheet")

    @Test
    @Config(qualifiers = "it")
    fun italian() = assertCloses("Chiudi il riquadro inferiore")

    @Test
    @Config(qualifiers = "ja")
    fun japanese() = assertCloses("シートを閉じる")

    @Test
    @Config(qualifiers = "ko")
    fun korean() = assertCloses("시트 닫기")

    @Test
    @Config(qualifiers = "nl")
    fun dutch() = assertCloses("Blad onderaan sluiten")

    @Test
    @Config(qualifiers = "pl")
    fun polish() = assertCloses("Zamknij planszę dolną")

    @Test
    @Config(qualifiers = "pt")
    fun portuguese() = assertCloses("Fechar página inferior")

    @Test
    @Config(qualifiers = "ru")
    fun russian() = assertCloses("Закрыть нижний экран")

    @Test
    @Config(qualifiers = "tr")
    fun turkish() = assertCloses("Sayfayı kapat")

    @Test
    @Config(qualifiers = "zh-rCN")
    fun simplifiedChinese() = assertCloses("关闭底部动作条")

    @Test
    @Config(qualifiers = "zh-rTW")
    fun traditionalChinese() = assertCloses("關閉功能表")
}
