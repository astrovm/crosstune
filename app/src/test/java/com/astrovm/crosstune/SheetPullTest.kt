package com.astrovm.crosstune

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a sheet pulled down by a finger goes, each step and each edge of it, with the frames of its animation held till the test lets them by. */
class SheetPullTest {
    /** Animation frames that come when [frame] says. */
    private class Frames : MonotonicFrameClock {
        private val waiting = mutableListOf<Pair<CancellableContinuation<*>, (Long) -> Unit>>()
        private var nanos = 0L

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = suspendCancellableCoroutine { waiter ->
            waiting += waiter to { at -> waiter.resumeWith(runCatching { onFrame(at) }) }
        }

        fun frame() {
            nanos += FRAME
            val now = waiting.toList()
            waiting.clear()
            // A frame is never given to what's been cancelled, as Compose's isn't.
            now.filter { it.first.isActive }.forEach { it.second(nanos) }
        }

        /** Long enough for any animation here to end. */
        fun toTheEnd(each: () -> Unit = {}) = repeat(FRAMES) {
            frame()
            each()
        }

        private companion object {
            const val FRAME = 16_000_000L
            const val FRAMES = 300
        }
    }

    private val frames = Frames()
    private var gone = 0

    /** A sheet 100 tall, [pulled] down, as far as it is let go at [velocity] (down positive), and its frames run out. */
    private fun letGo(pulled: Float, velocity: Float): SheetPull {
        val pull = pulled(pulled)
        pull.letGo(velocity, FAR, FLICK) { gone++ }
        frames.toTheEnd()
        return pull
    }

    private fun pulled(by: Float) = SheetPull(CoroutineScope(Dispatchers.Unconfined + frames)).apply {
        tallAs(TALL)
        by(by)
    }

    @Test
    fun aSheetFollowsAFingerNoFurtherThanItsHeightAndNoHigherThanOpenAndSaysHowMuchOfItItTook() {
        val pull = pulled(0f)
        assertEquals(60f, pull.by(60f), 0f)
        assertEquals(60f, pull.down, 0f)
        // 40 more, and the rest left.
        assertEquals(40f, pull.by(60f), 0f)
        assertEquals(TALL, pull.down, 0f)
        assertEquals(-30f, pull.by(-30f), 0f)
        assertEquals(70f, pull.down, 0f)
        assertEquals(-70f, pull.by(-200f), 0f)
        assertEquals(0f, pull.down, 0f)
    }

    @Test
    fun aSheetLetGoPastFarOrFlickedGoesOutAndElseGoesBackUp() {
        // Exactly far, or exactly the flick's speed, is enough; a little less is not.
        assertEquals(listOf(1, 1, 0, 0), listOf(FAR to 0f, 0f to FLICK, FAR - 1 to 0f, 0f to FLICK - 1).map { (down, velocity) ->
            gone = 0
            letGo(down, velocity)
            gone
        })
        // Flicked up as fast as the flick, it stays even past far; a little slower, it goes.
        assertEquals(listOf(0, 1), listOf(TALL to -FLICK, TALL to -FLICK + 1).map { (down, velocity) ->
            gone = 0
            letGo(down, velocity)
            gone
        })
    }

    @Test
    fun aSheetLetGoOutStaysOutOfSightAndOneLetGoShortOfItIsBackUp() {
        gone = 0
        assertEquals(TALL, letGo(FAR, 0f).down, 0f)
        assertEquals(1, gone)
        assertEquals(0f, letGo(FAR - 1, 0f).down, 0f)
    }

    @Test
    fun aFingerOnASheetStopsItGoingOnWhereItWent() {
        val pull = pulled(FAR + 4)
        pull.letGo(0f, FAR, FLICK) { gone++ }
        pull.by(-10f)
        frames.toTheEnd()
        assertEquals(0, gone)
        assertEquals(FAR - 6, pull.down, 0f)
    }

    @Test
    fun aSheetLetGoAgainGoesWhereItWasLastLetGoToAndNeverOut() {
        val pull = pulled(FAR + 4)
        pull.letGo(0f, FAR, FLICK) { gone++ }
        pull.letGo(-FLICK * 8, FAR, FLICK) { gone += 10 }
        frames.toTheEnd()
        assertEquals(0, gone)
        assertEquals(0f, pull.down, 0f)
    }

    /** A sheet going out, one frame on, whose [touch] says whether it goes on: the connection is given each of its calls. */
    private fun goingOut(touch: (androidx.compose.ui.input.nestedscroll.NestedScrollConnection) -> Unit): Int {
        gone = 0
        val pull = pulled(FAR + 4)
        pull.touchStarted()
        val connection = pull.pastTop { velocity -> pull.letGo(velocity, FAR, FLICK) { gone++ } }
        pull.letGo(0f, FAR, FLICK) { gone++ }
        frames.frame()
        touch(connection)
        frames.toTheEnd()
        return gone
    }

    private val scroll = NestedScrollSource.UserInput

    @Test
    fun scrollingUpOnASheetPulledDownLetsItBackUpFirst() {
        val connection = pulled(10f).let { it.touchStarted(); it.pastTop { } to it }
        assertEquals(Offset(0f, -5f), connection.first.onPreScroll(Offset(0f, -5f), scroll))
        assertEquals(5f, connection.second.down, 0f)
        // Down, it is the content that scrolls first.
        assertEquals(Offset.Zero, connection.first.onPreScroll(Offset(0f, 5f), scroll))
        assertEquals(5f, connection.second.down, 0f)
        // And a sheet not pulled down has nothing to let back.
        val open = pulled(0f)
        open.touchStarted()
        assertEquals(Offset.Zero, open.pastTop { }.onPreScroll(Offset(0f, -5f), scroll))
    }

    @Test
    fun aScrollOfNothingLeavesASheetGoingOutGoingOut() {
        assertEquals(1, goingOut { it.onPreScroll(Offset(0f, 0f), scroll) })
        assertEquals(1, goingOut { it.onPostScroll(Offset.Zero, Offset(0f, 0f), scroll) })
        assertEquals(1, goingOut { it.onPostScroll(Offset.Zero, Offset(0f, -5f), scroll) })
    }

    @Test
    fun aSheetLetGoAtItsTopIsLeftGoingOutByAScrollUpThatHasNowhereToLetItBack() {
        gone = 0
        val pull = pulled(0f)
        pull.touchStarted()
        val connection = pull.pastTop { }
        pull.letGo(FLICK, FAR, FLICK) { gone++ }
        // Not yet a frame on, it's not pulled down, so a scroll up leaves it.
        assertEquals(Offset.Zero, connection.onPreScroll(Offset(0f, -5f), scroll))
        frames.toTheEnd()
        assertEquals(1, gone)
    }

    @Test
    fun scrollingDownPastTheTopOfTheContentPullsTheSheetDownOnlyWhereAFingerIsOnIt() {
        val pull = pulled(0f)
        val connection = pull.pastTop { }
        // A scroll that is no finger's, like Page Up or a screen reader's, leaves it.
        assertEquals(Offset.Zero, connection.onPostScroll(Offset.Zero, Offset(0f, 5f), scroll))
        assertEquals(0f, pull.down, 0f)
        pull.touchStarted()
        assertEquals(Offset(0f, 5f), connection.onPostScroll(Offset.Zero, Offset(0f, 5f), scroll))
        assertEquals(5f, pull.down, 0f)
        // Not by a fling's own scroll, nor up.
        assertEquals(Offset.Zero, connection.onPostScroll(Offset.Zero, Offset(0f, 5f), NestedScrollSource.SideEffect))
        assertEquals(Offset.Zero, connection.onPostScroll(Offset.Zero, Offset(0f, -5f), scroll))
        assertEquals(5f, pull.down, 0f)
        // Once the finger is up, a scroll is no pull again.
        pull.touchEnded()
        assertEquals(Offset.Zero, connection.onPostScroll(Offset.Zero, Offset(0f, 5f), scroll))
        assertEquals(5f, pull.down, 0f)
    }

    @Test
    fun aFlingOnASheetPulledDownByThisTouchIsLetGoAndOneOnASheetNotPulledIsLeftToTheContent() = runBlocking {
        val letGoAt = mutableListOf<Float>()
        val open = pulled(0f).pastTop { letGoAt += it }
        assertEquals(Velocity.Zero, open.onPreFling(Velocity(0f, 300f)))
        assertEquals(emptyList<Float>(), letGoAt)
        val pull = pulled(0f)
        pull.touchStarted()
        pull.by(1f)
        assertEquals(Velocity(0f, 300f), pull.pastTop { letGoAt += it }.onPreFling(Velocity(0f, 300f)))
        assertEquals(listOf(300f), letGoAt)
    }

    @Test
    fun aFlingOnTheContentWhileASheetSettlesFromAnEarlierPullIsLeftToTheContent() = runBlocking {
        val letGoAt = mutableListOf<Float>()
        // A touch that pulled it, let go slowly: it settles back up.
        val pull = pulled(0f)
        pull.touchStarted()
        pull.by(30f)
        pull.touchEnded()
        pull.letGo(0f, FAR, FLICK) { gone++ }
        frames.frame()
        assertTrue(pull.down > 0f)
        // A new touch on the lines, which scrolls them and doesn't pull the sheet, then flicks them toward their top.
        pull.touchStarted()
        assertEquals(Velocity.Zero, pull.pastTop { letGoAt += it }.onPreFling(Velocity(0f, 500f)))
        assertEquals(emptyList<Float>(), letGoAt)
        frames.toTheEnd()
        // The sheet is left settling, back up, and not closed by the content's fling.
        assertEquals(0, gone)
        assertEquals(0f, pull.down, 0f)
    }

    @Test
    fun aSheetLetGoWithAFlickUpNeverGoesAboveWhereItOpened() {
        val pull = pulled(30f)
        pull.letGo(-3000f, FAR, FLICK) { gone++ }
        var lowest = pull.down
        frames.toTheEnd { lowest = minOf(lowest, pull.down) }
        assertEquals(0, gone)
        assertTrue("went up to $lowest", lowest >= 0f)
        assertEquals(0f, pull.down, 0f)
    }

    @Test
    fun aSheetLetBackByAFlingOfTheContentUpNeverGoesAboveWhereItOpened() = runBlocking {
        val pull = pulled(40f)
        pull.touchStarted()
        val connection = pull.pastTop { velocity -> pull.letGo(velocity, FAR, FLICK) { gone++ } }
        assertEquals(Offset(0f, -30f), connection.onPreScroll(Offset(0f, -30f), scroll))
        assertEquals(10f, pull.down, 0f)
        connection.onPreFling(Velocity(0f, -3000f))
        var lowest = pull.down
        frames.toTheEnd { lowest = minOf(lowest, pull.down) }
        assertTrue("went up to $lowest", lowest >= 0f)
        assertEquals(0, gone)
    }

    @Test
    fun aSheetPutAwayStaysOutOfSightForGoodNotOpenAgainWhileWhatShowsItIsDroppingIt() {
        val pull = pulled(FAR + 4)
        pull.letGo(FLICK, FAR, FLICK) { gone++ }
        var lowest = Float.MAX_VALUE
        frames.toTheEnd { if (gone > 0) lowest = minOf(lowest, pull.down) }
        assertEquals(1, gone)
        assertTrue("came back to $lowest", lowest >= TALL)
    }

    @Test
    fun aSheetIsPutAwayAsSoonAsItIsDownToWhereItIsOutOfSightNotWhenItsSpringHasSettledThere() {
        val pull = pulled(FAR + 4)
        pull.letGo(FLICK * 8, FAR, FLICK) { gone++ }
        var reached = -1
        var putAway = -1
        repeat(60) { frame ->
            frames.frame()
            if (reached < 0 && pull.down >= TALL) reached = frame
            if (putAway < 0 && gone > 0) putAway = frame
        }
        assertTrue("never reached", reached >= 0)
        assertEquals(reached, putAway)
        assertEquals(1, gone)
    }

    @Test
    fun aSheetGoesOutOfSightOnlyFromAGoOutAndItsScrimIsLeftAsSoonAsAFingerIsOnItAgain() {
        // Let go short of far, it goes back up, and its scrim stays.
        val back = pulled(FAR - 4)
        back.letGo(0f, FAR, FLICK) { gone++ }
        assertFalse(back.goingOut)
        // Let go out, it is going out, and so it is while it still is.
        val out = pulled(FAR + 4)
        out.letGo(0f, FAR, FLICK) { gone++ }
        assertTrue(out.goingOut)
        frames.frame()
        assertTrue(out.goingOut)
        // A finger on it again brings the scrim back.
        out.by(-10f)
        assertFalse(out.goingOut)
        // And so does a touch Android takes back, as it sends the sheet up.
        val taken = pulled(FAR + 4)
        taken.letGo(0f, FAR, FLICK) { gone++ }
        taken.touchStarted()
        taken.touchTaken()
        assertFalse(taken.goingOut)
    }

    @Test
    fun aSheetThatGrowsWhileItGoesOutGoesOnToItsHeightNowBeforeItIsGone() {
        val pull = pulled(FAR)
        var downWhenGone = -1f
        pull.letGo(0f, FAR, FLICK) { downWhenGone = pull.down }
        frames.frame()
        frames.frame()
        // A long answer arrives and the sheet is 500 taller than the animation was set to take it.
        pull.tallAs(TALL + 500f)
        frames.toTheEnd()
        assertEquals(TALL + 500f, downWhenGone, 0.5f)
        assertEquals(TALL + 500f, pull.down, 0f)
    }

    @Test
    fun aTouchAndroidTookBackSendsASheetPulledDownBackUpAndNeverOut() {
        val pull = pulled(0f)
        pull.touchStarted()
        pull.by(FAR + 40)
        pull.touchTaken()
        frames.toTheEnd()
        assertEquals(0f, pull.down, 0f)
        // The end of what a scroll under it was doing is no let go either, whichever of the two comes first.
        val connection = pull.pastTop { gone++ }
        pull.by(FAR + 40)
        runBlocking { assertEquals(Velocity(0f, 5f), connection.onPreFling(Velocity(0f, 5f))) }
        assertEquals(0, gone)
        // And the next touch is its own.
        pull.touchStarted()
        pull.by(1f)
        runBlocking { connection.onPreFling(Velocity(0f, 5f)) }
        assertEquals(1, gone)
    }

    @Test
    fun aSheetNotPulledDownHasNothingToSendBackUp() {
        val pull = pulled(0f)
        pull.touchTaken()
        frames.toTheEnd()
        assertEquals(0f, pull.down, 0f)
    }

    @Test
    fun aTouchTakenBackWhileASheetIsGoingOutFromTheTopLeavesItGoingOut() {
        val pull = pulled(0f)
        pull.letGo(FLICK, FAR, FLICK) { gone++ }
        // Nothing's pulled down yet, so there's nothing for the touch to send back up.
        pull.touchTaken()
        frames.toTheEnd()
        assertEquals(1, gone)
    }

    @Test
    fun aTouchTakenBackAfterASheetStartedGoingOutSendsItBackUpInsteadOfOut() {
        val pull = pulled(FAR)
        pull.letGo(0f, FAR, FLICK) { gone++ }
        frames.frame()
        frames.frame()
        pull.touchTaken()
        frames.toTheEnd()
        assertEquals(0, gone)
        assertEquals(0f, pull.down, 0f)
    }

    @Test
    fun aScrollThatIsNoFingersWhileASheetSettlesLeavesItSettling() {
        val out = pulled(FAR + 4)
        out.letGo(0f, FAR, FLICK) { gone++ }
        frames.frame()
        frames.frame()
        assertEquals(Offset.Zero, out.pastTop { }.onPreScroll(Offset(0f, -5f), scroll))
        frames.toTheEnd()
        // Still out, all the way, and not stopped part way with nothing to settle it.
        assertEquals(1, gone)
        assertEquals(TALL, out.down, 0f)
        val back = pulled(FAR - 4)
        back.letGo(0f, FAR, FLICK) { gone += 10 }
        frames.frame()
        frames.frame()
        assertEquals(Offset.Zero, back.pastTop { }.onPreScroll(Offset(0f, -5f), scroll))
        frames.toTheEnd()
        assertEquals(1, gone)
        assertEquals(0f, back.down, 0f)
    }

    @Test
    fun aFlingThatGoesOnAfterAFingerLeftLeavesASettlingSheetSettlingWhileAFingerRestsOnIt() {
        val pull = pulled(FAR + 4)
        pull.letGo(0f, FAR, FLICK) { gone++ }
        frames.frame()
        frames.frame()
        pull.touchStarted()
        val connection = pull.pastTop { }
        assertEquals(Offset.Zero, connection.onPreScroll(Offset(0f, -5f), NestedScrollSource.SideEffect))
        frames.toTheEnd()
        assertEquals(1, gone)
        assertEquals(TALL, pull.down, 0f)
    }

    private companion object {
        const val TALL = 100f
        const val FAR = 56f
        const val FLICK = 125f
    }
}
