package com.astrovm.crosstune

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The reminder bell, and the time it offers, follow what they were given last: the reminder, the actions, whether it
 * has words and the theme it is drawn in, each changed alone. Each comes from a state of its own, so Compose works out itself whether it changed.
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
    private var dark by mutableStateOf(false)
    // The color the theme drawn last gives quiet icons.
    private var quiet = Color.Unspecified

    private fun actions(name: String) = ScreenActions(
        onReminderChange = { told += "$name turned ${if (it) "on" else "off"}" },
        onReminderTimeChange = { told += "$name set $it" }
    )

    private val remindMe get() = app.getString(R.string.practice_remind_me)
    private val blocked get() = app.getString(R.string.practice_reminder_blocked)
    private val at get() = app.getString(R.string.practice_reminder_at, reminderTime(app, minute))

    private fun bell() = compose.setContent {
        CrosstuneTheme(darkTheme = dark) {
            quiet = MaterialTheme.colorScheme.onSurfaceVariant
            ReminderBell(state, actions, labelled)
        }
    }

    private fun icon() = compose.onNode(SemanticsMatcher.keyIsDefined(ReminderIcon)).fetchSemanticsNode().config[ReminderIcon]

    /** Given [actions] passed on from above, as a screen passes on its own: the caller tells Compose whether they changed. */
    @Composable
    private fun PassedOn(actions: ScreenActions) = ReminderBell(state, actions)

    private fun tint() = compose.onNode(SemanticsMatcher.keyIsDefined(ReminderTint)).fetchSemanticsNode().config[ReminderTint]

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

    /** How many of the bell's pixels are drawn in [color] itself: the inside of its icon, away from its smoothed edges. */
    private fun pixelsIn(color: Color): Int {
        val image = compose.onNode(SemanticsMatcher.keyIsDefined(ReminderIcon)).captureToImage().asAndroidBitmap()
        val argb = color.toArgb()
        return (0 until image.width).sumOf { x -> (0 until image.height).count { y -> image.getPixel(x, y) == argb } }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theBellOffTakesTheQuietColorOfEachThemeItIsDrawnIn() {
        bell()
        val day = compose.runOnIdle { quiet }
        assertTrue(pixelsIn(day) > 0)
        // And it says the color it's drawn in, which is how other tests see its look.
        assertEquals(day, tint())
        compose.runOnIdle { dark = true }
        val night = compose.runOnIdle { quiet }
        assertNotEquals(day, night)
        assertTrue(pixelsIn(night) > 0)
        assertEquals(0, pixelsIn(day))
        assertEquals(night, tint())
        // Only its color changed: it is still the bell that is off.
        assertEquals(R.drawable.ic_notifications, icon())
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
    fun aTapOnABellTurnedOnSinceItWasDrawnOffersItsTime() {
        bell()
        compose.runOnIdle { state = on() }
        compose.onNodeWithContentDescription(at).performClick()
        compose.onNodeWithText(app.getString(R.string.save_button)).assertExists()
        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun aTapOnABellGivenActionsPassedOnGoesToTheLatestOnes() {
        compose.setContent { CrosstuneTheme { PassedOn(actions) } }
        compose.runOnIdle { actions = actions("second") }
        compose.onNodeWithContentDescription(remindMe).performClick()
        assertEquals(listOf("second turned on"), told)
    }

    @Test
    fun theTimeItOffersIsTurnedOffThroughTheLatestTurnOffWhenOnlyThatChanged() {
        state = on()
        bell()
        compose.onNodeWithContentDescription(at).performClick()
        // The time it saves through stays the same: only what turns it off is new.
        compose.runOnIdle { actions = actions.copy(onReminderChange = { told += "new turned ${if (it) "on" else "off"}" }) }
        compose.onNodeWithText(app.getString(R.string.player_sleep_off)).performClick()
        assertEquals(listOf("new turned off"), told)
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
