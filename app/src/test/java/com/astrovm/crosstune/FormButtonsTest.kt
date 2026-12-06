package com.astrovm.crosstune

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A form's buttons, given another word, other actions or another place while they're on screen, show and do the new ones. */
@RunWith(RobolectricTestRunner::class)
class FormButtonsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val cancel = ApplicationProvider.getApplicationContext<Context>().getString(R.string.cancel_button)

    private fun button(text: String) = composeRule.onNode(hasText(text) and hasClickAction())

    @Test
    fun whatTheyreGivenChangedWhileShownIsWhatTheyShowAndDo() {
        var step by mutableIntStateOf(0)
        val done = mutableListOf<String>()
        composeRule.setContent {
            CrosstuneTheme {
                FormButtons(
                    icon = R.drawable.ic_add,
                    label = if (step < 1) "Add" else "Save",
                    onClick = if (step < 2) { { done += "added" } } else { { done += "saved" } },
                    onCancel = if (step < 3) { { done += "cancelled" } } else { { done += "left" } },
                    modifier = Modifier.testTag(if (step < 4) "buttons" else "buttons again")
                )
            }
        }
        button("Add").performClick()
        button(cancel).performClick()
        step = 1
        button("Add").assertDoesNotExist()
        button("Save").performClick()
        step = 2
        button("Save").performClick()
        step = 3
        button(cancel).performClick()
        step = 4
        composeRule.onNodeWithTag("buttons again").assertExists()
        assertEquals(listOf("added", "cancelled", "added", "saved", "left"), done)
    }
}
