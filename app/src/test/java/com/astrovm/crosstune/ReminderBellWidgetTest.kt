package com.astrovm.crosstune

import android.content.Context
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReminderBellWidgetTest {
    @get:Rule
    val compose = createComposeRule(ComposeUiTestConfig(testTimeout = 12.seconds))

    @Test
    fun aWorkingReminderOnlyOffersOffAfterItsBellIsTapped() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val minute = 20 * 60 + 5
        val changed = mutableListOf<Boolean>()
        compose.setContent {
            CrosstuneTheme {
                ReminderBell(
                    UiState(reminder = Reminder(minute = minute, on = true, allowed = true)),
                    ScreenActions(onReminderChange = { changed += it })
                )
            }
        }
        val off = compose.onNodeWithText(app.getString(R.string.player_sleep_off))
        off.assertDoesNotExist()
        val title = app.getString(R.string.practice_reminder_at, reminderTime(app, minute))
        compose.onNodeWithContentDescription(title).performClick()
        off.performClick()
        assertEquals(listOf(false), changed)
        off.assertDoesNotExist()
    }
}
