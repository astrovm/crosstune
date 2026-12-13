package com.astrovm.crosstune

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.SemanticsMatcher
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

/**
 * The reminder bell, and the time it offers, follow what they were given last: the reminder, the actions and whether it
 * has words, each changed alone. Each comes from a state of its own, so Compose works out itself whether it changed.
 */
@RunWith(RobolectricTestRunner::class)
class ReminderBellTakesWhatItIsGivenTest {
    @get:Rule
    val compose = createComposeRule(ComposeUiTestConfig(testTimeout = 12.seconds))

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val minute = 20 * 60 + 5
    private val told = mutableListOf<String>()
    private var state by mutableStateOf(UiState(reminder = Reminder(minute = minute)))
    private var actions by mutableStateOf(actions("first"))
    private var labelled by mutableStateOf(false)

    private fun actions(name: String) = ScreenActions(
        onReminderChange = { told += "$name turned ${if (it) "on" else "off"}" },
        onReminderTimeChange = { told += "$name set $it" }
    )

    private val remindMe get() = app.getString(R.string.practice_remind_me)
    private val blocked get() = app.getString(R.string.practice_reminder_blocked)
    private val at get() = app.getString(R.string.practice_reminder_at, reminderTime(app, minute))

    private fun bell() = compose.setContent { CrosstuneTheme { ReminderBell(state, actions, labelled) } }

    private fun icon() = compose.onNode(SemanticsMatcher.keyIsDefined(ReminderIcon)).fetchSemanticsNode().config[ReminderIcon]

    private fun on(allowed: Boolean = true) = UiState(reminder = Reminder(minute = minute, on = true, allowed = allowed))

    @Test
    fun theBellShowsEachReminderItIsGivenAnew() {
        bell()
        assertEquals(R.drawable.ic_notifications, icon())
        compose.onNodeWithContentDescription(remindMe).assertExists()
        compose.runOnIdle { state = on() }
        assertEquals(R.drawable.ic_notifications_on, icon())
        compose.onNodeWithContentDescription(at).assertExists()
        compose.runOnIdle { state = on(allowed = false) }
        assertEquals(R.drawable.ic_notifications_off, icon())
        compose.onNodeWithContentDescription(blocked).assertExists()
    }

    @Test
    fun theBellTakesItsWordsAndDropsThemAsItIsTold() {
        bell()
        compose.onNodeWithText(remindMe).assertDoesNotExist()
        compose.runOnIdle { labelled = true }
        compose.onNodeWithText(remindMe).assertExists()
        compose.runOnIdle { labelled = false }
        compose.onNodeWithText(remindMe).assertDoesNotExist()
        compose.onNodeWithContentDescription(remindMe).assertExists()
    }

    @Test
    fun aTapOnTheBellGoesToTheLatestActionsItWasGiven() {
        bell()
        compose.runOnIdle { actions = actions("second") }
        compose.onNodeWithContentDescription(remindMe).performClick()
        compose.runOnIdle { actions = actions("third") }
        compose.onNodeWithContentDescription(remindMe).performClick()
        assertEquals(listOf("second turned on", "third turned on"), told)
    }

    @Test
    fun theTimeItOffersIsSavedOrTurnedOffThroughTheLatestActionsItWasGiven() {
        state = on()
        bell()
        compose.onNodeWithContentDescription(at).performClick()
        compose.runOnIdle { actions = actions("second") }
        compose.onNodeWithText(app.getString(R.string.save_button)).performClick()
        compose.onNodeWithContentDescription(at).performClick()
        compose.runOnIdle { actions = actions("third") }
        compose.onNodeWithText(app.getString(R.string.player_sleep_off)).performClick()
        assertEquals(listOf("second set $minute", "third turned off"), told)
        compose.onNodeWithText(app.getString(R.string.player_sleep_off)).assertDoesNotExist()
    }
}
