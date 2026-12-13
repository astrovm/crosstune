package com.astrovm.crosstune

import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w200dp-h235dp", fontScale = 2f, sdk = [26, 36])
class UndoHostTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun eachLanguageFitsTheMessageAndUndoInTheRoomOverPlayAll() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val cases = AppLanguage.tags.flatMap { tag ->
            val configuration = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            val resources = app.createConfigurationContext(configuration).resources
            listOf(R.string.history_removed, R.string.history_cleared).map { resources to it }
        }
        var offer by mutableStateOf(cases.first())
        val accepted = mutableListOf<String>()
        compose.setContent {
            val (resources, messageId) = offer
            CompositionLocalProvider(LocalResources provides resources) {
                val state = remember(offer) { SnackbarHostState() }
                val message = stringResource(messageId)
                val undo = stringResource(R.string.undo_button)
                CrosstuneTheme { UndoHost(state) }
                LaunchedEffect(state) {
                    if (state.showSnackbar(message, undo, duration = SnackbarDuration.Indefinite) == SnackbarResult.ActionPerformed) accepted += message
                }
            }
        }
        for ((index, next) in cases.withIndex()) {
            offer = next
            compose.waitForIdle()
            val (resources, messageId) = next
            val message = resources.getString(messageId)
            val undo = resources.getString(R.string.undo_button)
            val button = compose.onNode(hasText(undo) and hasClickAction())
            val bounds = button.getUnclippedBoundsInRoot()
            assertTrue("$undo needs a touch target at $bounds", bounds.bottom - bounds.top >= 48.dp && bounds.right - bounds.left >= 48.dp)
            for (label in listOf(message, undo)) {
                val node = compose.onNode(hasText(label), useUnmergedTree = true)
                val layouts = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                val layout = layouts.single()
                assertFalse("$label is cut off", layout.hasVisualOverflow)
                val breaks = (0 until layout.lineCount - 1).map { layout.getLineEnd(it, visibleEnd = true) }
                assertTrue("$label breaks inside a word at $breaks", endsAtWords(label, breaks))
                val box = node.getUnclippedBoundsInRoot()
                assertTrue("$label is outside the offer at $box", box.top >= 0.dp && box.bottom <= 72.dp)
            }
            button.performClick()
            compose.waitForIdle()
            assertEquals(index + 1, accepted.size)
            assertEquals(message, accepted.last())
        }
    }
}
