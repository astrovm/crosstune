package com.astrovm.crosstune

import android.app.Application
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The main screen drawn straight from a state: a result's songs, how far Play all got, Recent and the practice badge. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h2000dp")
class MainScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private var state by mutableStateOf(UiState())
    private val covers = mutableListOf<String>()
    private val opened = mutableListOf<MusicMetadata>()

    private fun show(first: UiState) {
        state = first
        val actions = ScreenActions(loadArtwork = { covers += it; null }, onOpenTrack = { opened += it })
        compose.setContent { CrosstuneTheme { CrosstuneScreen(state, actions) } }
        compose.waitForIdle()
    }

    private fun string(id: Int, vararg args: Any) = app.getString(id, *args)

    private fun dp(value: Int) = with(compose.density) { value.dp.toPx() }

    /** Where [text] is drawn inside [row]. */
    private fun text(text: String, row: Rect) =
        compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }.single { row.contains(it.center) }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun songs(n: Int, artist: (Int) -> String = { "Band" }) = (1..n).map { MusicMetadata("Song $it", artist(it), artworkUrl = "cover-$it") }

    private fun songList(n: Int) = UiState(
        result = MusicMetadata("Mix", "", ItemType.PLAYLIST, tracks = songs(n)),
        link = MusicLink(MusicService.SPOTIFY, ItemType.PLAYLIST, "9", "https://open.spotify.com/playlist/9")
    )

    private fun album(tracks: List<MusicMetadata>) = UiState(
        result = MusicMetadata("Record", "Band", ItemType.ALBUM, tracks = tracks),
        link = MusicLink(MusicService.SPOTIFY, ItemType.ALBUM, "7", "https://open.spotify.com/album/7")
    )

    @Test
    fun aSongListsFloatingButtonWaitsForItsOwnToScrollAwayAndItsLastSongScrollsClearOfIt() {
        show(songList(40))
        val playAll = hasContentDescription(string(R.string.play_all_in, string(MusicService.YOUTUBE_MUSIC.labelRes)))
        // At the top, the card's own button is there, and nothing floats over the list.
        assertEquals(1, compose.onAllNodes(playAll).fetchSemanticsNodes().size)

        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, 100_000f)) }
        compose.waitForIdle()
        val floating = compose.onAllNodes(playAll).fetchSemanticsNodes().map { it.boundsInRoot }.maxBy { it.top }
        val last = compose.onNodeWithText("Song 40").fetchSemanticsNode().boundsInRoot
        assertTrue("$last under $floating", last.bottom <= floating.top)
    }

    @Test
    fun anAlbumsSongsAreNumberedFromOneAndAPlaylistsShowTheirCovers() {
        show(album(songs(3) { if (it == 2) "" else "Band $it" }))
        // Each in its row: the bar of things to fix has a number of its own.
        val rows = listOf("1", "2", "3").map { compose.onNode(hasText(it) and hasText("Song $it")).fetchSemanticsNode().boundsInRoot }
        // Each ends in a play glyph, as it plays when tapped.
        val glyph = with(compose.density) { 40.dp.toPx() }
        rows.forEach { assertTrue("$it", ink(it.copy(left = it.right - glyph)) > 0.5f) }
        val numbered = rows[0]
        assertEquals(dp(20), text("1", numbered).left - numbered.left, 0.5f)
        assertEquals(dp(10), text("Song 1", numbered).top - numbered.top, 0.5f)
        assertEquals(dp(10), numbered.bottom - text("Band 1", numbered).bottom, 0.5f)
        // An album's songs share its cover, so none is asked for them.
        assertTrue(covers.toString(), covers.none { it.startsWith("cover-") })
        compose.onNodeWithText("Band 1").fetchSemanticsNode()
        compose.onNodeWithText("Band 3").fetchSemanticsNode()

        state = state.copy(result = state.result?.copy(type = ItemType.PLAYLIST))
        compose.waitForIdle()
        assertEquals(listOf("cover-1", "cover-2", "cover-3"), covers.filter { it.startsWith("cover-") }.distinct())
        // A cover sits closer to its row's edges than a number does, so a row grows only by what the cover adds.
        val withCover = compose.onNode(hasText("Song 1") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        assertEquals(dp(44 + 8 + 8), withCover.height, 0.5f)
        assertEquals(dp(12 + 44 + 12), text("Song 1", withCover).left - withCover.left, 0.5f)
        assertEquals(0, compose.onAllNodes(hasText("1") and hasText("Song 1")).fetchSemanticsNodes().size)
    }

    @Test
    fun playAllSaysHowFarItGotAndKeepsItsLastCountWhileItFades() {
        show(album(songs(5)))
        state = state.copy(queueProgress = 2 to 5)
        compose.waitForIdle()
        val progress = string(R.string.play_all_progress, 2, 5)
        val shown = compose.onNodeWithText(progress).fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, shown.config[SemanticsProperties.LiveRegion])
        val bar = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNode()
        assertEquals(0.4f, bar.config[SemanticsProperties.ProgressBarRangeInfo].current, 0.001f)

        compose.mainClock.autoAdvance = false
        state = state.copy(queueProgress = null)
        compose.waitForIdle()
        // A few frames in, well into the fade.
        repeat(4) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, count(progress))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(0, count(progress))
    }

    private fun entry(title: String, artist: String, type: ItemType = ItemType.TRACK) =
        HistoryEntry(MusicLink(MusicService.SPOTIFY, type, title, "https://open.spotify.com/${type.name.lowercase()}/$title"), MusicMetadata(title, artist, type, artworkUrl = "cover-$title"))

    @Test
    fun aRecentRowShowsItsCoverSaysWhenItsNotASongAndCanBeRemovedWithoutASwipe() {
        val removed = mutableListOf<HistoryEntry>()
        val song = entry("Night", "Band")
        val record = entry("Record", "Band", ItemType.ALBUM)
        state = UiState(history = listOf(song, record))
        val actions = ScreenActions(loadArtwork = { covers += it; null }, onRemoveHistory = { removed += it })
        compose.setContent { CrosstuneTheme { CrosstuneScreen(state, actions) } }
        compose.waitForIdle()
        assertTrue(covers.toString(), covers.containsAll(listOf("cover-Night", "cover-Record")))
        // Most are songs, so only an album says what it is.
        compose.onNodeWithText("${string(R.string.type_album)}, Band").fetchSemanticsNode()
        assertEquals(1, count("Band"))

        val row = compose.onNode(hasText("Night") and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNode()
        val remove = row.config[SemanticsActions.CustomActions].single { it.label == string(R.string.remove_button) }
        assertTrue(remove.action())
        assertEquals(listOf(song), removed)
    }

    @Test
    fun recentIsSearchedWordByWordWhateverTheSpacesBetweenThem() {
        show(UiState(history = listOf(entry("Night Sky", "Band"), entry("Morning", "Other"))))
        compose.onNodeWithContentDescription(string(R.string.search_recent)).performClick()
        compose.waitForIdle()
        // The search takes the keyboard as it opens.
        compose.onNode(hasSetTextAction() and isFocused()).performTextInput("  sky   band ")
        compose.waitForIdle()
        assertEquals(0, count("Morning"))
        compose.onNodeWithText("Night Sky").fetchSemanticsNode()
        // Open, its button closes it, and says so.
        compose.onNodeWithContentDescription(string(R.string.close_recent_search)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Morning").fetchSemanticsNode()
        compose.onNodeWithContentDescription(string(R.string.search_recent)).fetchSemanticsNode()
    }

    @Test
    fun aRecentRowsButtonShowsItsPlayGlyph() {
        show(UiState(history = listOf(entry("Night", "Band"))))
        // Its button has no words on screen, so the glyph is all there is to see of it.
        val button = compose.onNodeWithContentDescription(string(R.string.history_open, "Night")).fetchSemanticsNode().boundsInRoot
        assertTrue("$button", ink(button) > 0.5f)
    }

    @Test
    // Dense enough that the magnifier's lens is wider than its edge's blur.
    @Config(qualifiers = "+xxhdpi")
    fun recentsSearchButtonShowsASearchGlyphWhileClosedAndACrossWhileOpen() {
        show(UiState(history = listOf(entry("Night Sky", "Band"))))
        // At an icon's middle, a cross is drawn and a magnifier's lens is empty: the middle against the button's corner.
        fun middleDrawn(description: Int): Float {
            val image = compose.onNodeWithContentDescription(string(description)).captureToImage().asAndroidBitmap()
            val middle = Color(image.getPixel(image.width / 2, image.height / 2))
            val corner = Color(image.getPixel(2, 2))
            return abs(middle.red - corner.red) + abs(middle.green - corner.green) + abs(middle.blue - corner.blue)
        }
        middleDrawn(R.string.search_recent).let { assertTrue("closed: $it", it < 0.3f) }
        compose.onNodeWithContentDescription(string(R.string.search_recent)).performClick()
        compose.waitForIdle()
        middleDrawn(R.string.close_recent_search).let { assertTrue("open: $it", it > 0.3f) }
    }

    @Test
    fun aRecentRowHeldPartWaySwipedShowsTheErrorColorAndABinOnTheSideItLeaves() {
        showTyped(UiState(history = listOf(entry("Night", "Band"))))
        val row = compose.onNode(hasText("Night") and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
        val bounds = row.fetchSemanticsNode().boundsInRoot
        assertSwipeShows(bounds, colors.errorContainer) { row.performTouchInput { it() } }
    }

    @Test
    fun aPracticeListRowHeldPartWaySwipedShowsTheErrorColorAndABinOnTheSideItLeaves() {
        val line = SavedLine("Night sky", translation = "Cielo", title = "Demo", artist = "Band")
        compose.setContent {
            CrosstuneTheme {
                colors = MaterialTheme.colorScheme
                PracticeList(UiState(savedLines = listOf(line), cardTypes = DEFAULT_CARD_TYPES), ScreenActions(), onBack = {})
            }
        }
        compose.waitForIdle()
        val row = compose.onNode(hasText("Demo") and hasClickAction())
        assertSwipeShows(row.fetchSemanticsNode().boundsInRoot, colors.errorContainer) { row.performTouchInput { it() } }
    }

    @Test
    fun practiceShowsHowManyAreDueInABadgeAndNoneWhenNoneAre() {
        val later = SavedLine("Night sky", translation = "Cielo", title = "Demo", artist = "Band", due = Long.MAX_VALUE / 2)
        show(UiState(savedLines = listOf(later)))
        compose.onNodeWithContentDescription(string(R.string.saved_practice)).fetchSemanticsNode()
        assertEquals(0, compose.onAllNodesWithTag(PRACTICE_BADGE_TAG).fetchSemanticsNodes().size)

        state = state.copy(savedLines = listOf(later.copy(due = 0)))
        compose.waitForIdle()
        // The count is in it, so it's as tall as a badge with a number.
        val badge = compose.onNodeWithTag(PRACTICE_BADGE_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("$badge", badge.height >= dp(16) - 0.5f)
        // The count is drawn in it, across its middle.
        val middle = Rect(badge.left + 2, badge.center.y - dp(3), badge.right - 2, badge.center.y + dp(3))
        assertTrue("$badge", ink(middle) > 0.5f)
    }

    private var hides = 0
    private var keyboardShows = 0
    private val keyboard = object : SoftwareKeyboardController {
        override fun show() { keyboardShows++ }
        override fun hide() { hides++ }
    }
    private lateinit var colors: ColorScheme
    private lateinit var inputModes: InputModeManager

    /** The screen with a keyboard that counts what it's asked, and the theme's colors kept to look for. */
    private fun showTyped(first: UiState, actions: ScreenActions = ScreenActions()) {
        state = first
        compose.setContent {
            inputModes = LocalInputModeManager.current
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                CrosstuneTheme {
                    colors = MaterialTheme.colorScheme
                    CrosstuneScreen(state, actions)
                }
            }
        }
        compose.waitForIdle()
    }

    // By its text, as it takes no typing on a TV until it's pressed.
    private fun field() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))

    @Test
    fun aLinkLookedUpPutsTheKeyboardAwayAndTakesTheCursorOutOfTheField() {
        var resolved = 0
        var typed = ""
        showTyped(UiState(linkText = "https://open.spotify.com/track/1"), ScreenActions(onResolve = { resolved++ }, onUrlChange = { typed = it }))
        field().performClick()
        compose.waitForIdle()
        field().assertIsFocused()
        field().performImeAction()
        compose.waitForIdle()
        assertEquals(1, resolved)
        assertTrue(hides > 0)
        field().assertIsNotFocused()
        // Back in it, it takes typing again.
        field().performClick()
        field().performTextInput("2")
        assertTrue(typed, "2" in typed)
    }

    /** Whether the ring a remote's on it by is drawn: the field's top edge in the theme's primary color. */
    private fun ringed(): Boolean {
        compose.waitForIdle()
        val bounds = field().fetchSemanticsNode().boundsInRoot
        val pixel = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(bounds.center.x.roundToInt(), (bounds.top + 1).roundToInt())
        return abs(Color(pixel).red - colors.primary.red) < 0.05f && abs(Color(pixel).blue - colors.primary.blue) < 0.05f
    }

    private fun key(down: Boolean, key: Key) {
        compose.onRoot().performKeyInput { if (down) keyDown(key) else keyUp(key) }
        compose.waitForIdle()
    }

    @Test
    fun closingTheRecentSearchPutsTheKeyboardAwayAndTakesTheCursorWithIt() {
        showTyped(UiState(history = listOf(entry("Night Sky", "Band"))))
        compose.onNodeWithContentDescription(string(R.string.search_recent)).performClick()
        compose.waitForIdle()
        val typing = hasSetTextAction() and isFocused()
        compose.onNode(typing).fetchSemanticsNode()
        hides = 0
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(string(R.string.close_recent_search)).performClick()
        compose.mainClock.advanceTimeByFrame()
        // Still fading out, it has no cursor left in it.
        assertTrue(compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty())
        assertEquals(0, compose.onAllNodes(typing).fetchSemanticsNodes().size)
        assertTrue(hides > 0)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun onATvTheLinkFieldIsRingedWhileTheRemoteIsOnItAndTypedInOnceItsLetGo() {
        showTyped(UiState(phone = Phone.TV, linkText = "abc"))
        // The remote's, as a TV is: Robolectric starts as a touch screen, where buttons take no focus.
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard) }
        field().requestFocus()
        assertTrue(ringed())
        // OK held down isn't typing yet; let go, it is, the keyboard's up and the ring's gone.
        key(down = true, Key.DirectionCenter)
        assertTrue(ringed())
        assertEquals(0, keyboardShows)
        key(down = false, Key.DirectionCenter)
        assertFalse(ringed())
        assertTrue(keyboardShows > 0)

        // Down leaves it as soon as it's pressed, and there's no ring with the remote elsewhere.
        val search = compose.onNode(hasText(string(R.string.search_button)) and hasClickAction())
        key(down = true, Key.DirectionDown)
        search.assertIsFocused()
        key(down = false, Key.DirectionDown)
        assertFalse(ringed())
        // Left, it stops taking typing.
        assertFalse(SemanticsActions.SetText in field().fetchSemanticsNode().config)
        // Back on it, it's not typed in until it's pressed again.
        field().requestFocus()
        assertTrue(ringed())
    }

    @Test
    fun aNameSearchedListsEachSongWithItsCoverAndSingerAndMarksChatGptsPicks() {
        show(
            UiState(
                songSearchQuery = "mood",
                songSearch = listOf(MusicMetadata("Song A", "Singer A", artworkUrl = "cover-a"), MusicMetadata("Song B", "Singer B")),
                songsFromChatGpt = 1,
                isAskingForSongs = true
            )
        )
        // ChatGPT is still asked, so more are on their way.
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNode()
        assertTrue(covers.toString(), "cover-a" in covers)
        compose.onNodeWithText("Singer A", useUnmergedTree = true).fetchSemanticsNode()
        val chatGpt = string(R.string.song_search_chatgpt)
        compose.onNode(hasText("Song A") and hasContentDescription(chatGpt)).fetchSemanticsNode()
        assertEquals(0, compose.onAllNodes(hasText("Song B") and hasContentDescription(chatGpt)).fetchSemanticsNodes().size)
    }

    @Test
    fun aSearchThatFindsNothingSaysWhetherAnyoneAnswered() {
        val (failed, none) = string(R.string.error_service_unavailable) to string(R.string.song_search_none, "mood")
        show(UiState(songSearchQuery = "mood", songSearchFailed = true))
        compose.onNodeWithText(failed, useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(0, compose.onAllNodes(hasText(none), useUnmergedTree = true).fetchSemanticsNodes().size)
        state = state.copy(songSearchFailed = false)
        compose.waitForIdle()
        compose.onNodeWithText(none, useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(0, compose.onAllNodes(hasText(failed), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    private val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    @Test
    fun aLinkThatFailsIsReadOutAsItFails() {
        show(UiState())
        assertEquals(0, compose.onAllNodes(polite, useUnmergedTree = true).fetchSemanticsNodes().size)
        state = state.copy(error = AppError.NOT_FOUND)
        compose.waitForIdle()
        compose.onNode(polite and hasAnyDescendant(hasText(string(AppError.NOT_FOUND.messageRes))), useUnmergedTree = true).fetchSemanticsNode()
    }

    @Test
    fun aLinkHandedOnShowsItsSongWhereItGoesAndIsReadOutOnItsWay() {
        show(UiState(handingOff = true, afterLookup = AfterLookup.OPEN))
        compose.onNode(polite and hasText(string(R.string.loading_text)), useUnmergedTree = true).fetchSemanticsNode()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNode()

        state = state.copy(result = MusicMetadata("Song", "Band", artworkUrl = "cover-song"))
        compose.waitForIdle()
        assertTrue(covers.toString(), "cover-song" in covers)
        assertEquals(1, count("Band"))
        state = state.copy(result = MusicMetadata("Other", "", artworkUrl = "cover-other"))
        compose.waitForIdle()
        assertEquals(0, count("Band"))
        compose.onNodeWithText("Other").fetchSemanticsNode()
    }

    private fun song(title: String = "Song", artist: String = "Band") = UiState(
        result = MusicMetadata(title, artist, artworkUrl = "cover-$title"),
        link = MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1")
    )

    @Test
    fun aSongNotWhereItGoesShowsThatAppsIconBesideSayingSo() {
        val missing = song().let { it.copy(destinationUrls = mapOf(it.resultDestination to PreparedLink("https://music.youtube.com/search?q=Song", exact = false, matchingEnabled = true))) }
        show(missing)
        val said = compose.onNodeWithText(string(R.string.not_found_on, string(MusicService.YOUTUBE_MUSIC.labelRes)), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val icons = compose.onAllNodesWithTag("destination-icon:YOUTUBE_MUSIC", useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        assertTrue("$icons beside $said", icons.any { abs(it.center.y - said.center.y) < said.height && it.right <= said.left })
    }

    @Test
    fun theFloatingButtonPlaysWithItsAppsIconOnlyWhileItCan() {
        var played = 0
        state = songList(40)
        val actions = ScreenActions(onPlayAll = { played++ })
        compose.setContent { CrosstuneTheme { CrosstuneScreen(state, actions) } }
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, 100_000f)) }
        compose.waitForIdle()
        val playAll = hasContentDescription(string(R.string.play_all_in, string(MusicService.YOUTUBE_MUSIC.labelRes)))
        val floating = compose.onAllNodes(playAll).fetchSemanticsNodes().maxBy { it.boundsInRoot.top }
        val icons = compose.onAllNodesWithTag("destination-icon:YOUTUBE_MUSIC", useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(icons.any { floating.boundsInRoot.contains(it.boundsInRoot.center) })
        // Its words are on it too, beside the icon.
        assertTrue("${floating.boundsInRoot}", floating.boundsInRoot.width > floating.boundsInRoot.height * 1.8f)
        compose.onNode(playAll and SemanticsMatcher("the floating one") { it.id == floating.id }).performClick()
        compose.waitForIdle()
        assertEquals(1, played)

        // Finding the songs, it says how far it got, and a tap does nothing.
        state = state.copy(queueProgress = 1 to 40)
        compose.waitForIdle()
        compose.onNode(hasContentDescription(string(R.string.play_all_progress, 1, 40)) and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(1, played)
    }

    /** How far what's drawn in [area] stands out from the pixel at its top left corner, at its strongest. */
    /**
     * At rest, nothing of [error] shows in the row at [bounds]. Held a third of the way swiped toward its start (a touch
     * down and moves, no lift), the end it leaves is [error], with a bin 24 to 48dp in from that end.
     */
    private fun assertSwipeShows(bounds: Rect, error: Color, touch: (androidx.compose.ui.test.TouchInjectionScope.() -> Unit) -> Unit) {
        fun near(pixel: Int) = Color(pixel).let { abs(it.red - error.red) + abs(it.green - error.green) + abs(it.blue - error.blue) < 0.08f }
        // Across the row's middle, each pixel from [from] to [to] dp in from its end.
        fun across(from: Int, to: Int): List<Int> {
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            return ((bounds.right - dp(to)).roundToInt() until (bounds.right - dp(from)).roundToInt()).map { image.getPixel(it, bounds.center.y.roundToInt()) }
        }
        assertEquals(0, across(2, 80).count(::near))
        touch {
            down(Offset(width - 10f, height / 2f))
            // Past the touch slop first, then a third of the row.
            moveBy(Offset(-20f, 0f))
            moveBy(Offset(-width / 3f, 0f))
        }
        compose.waitForIdle()
        val beside = across(52, 80) + across(2, 20)
        assertTrue("no error color: ${beside.map { Integer.toHexString(it) }.distinct()}", beside.all(::near))
        assertTrue("no bin", across(24, 48).any { !near(it) })
    }

    private fun ink(area: Rect): Float {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val behind = Color(image.getPixel(area.left.roundToInt() + 1, area.top.roundToInt() + 1))
        return (area.top.roundToInt() until area.bottom.roundToInt()).maxOf { y ->
            (area.left.roundToInt() until area.right.roundToInt()).maxOf { x ->
                val pixel = Color(image.getPixel(x, y))
                abs(pixel.red - behind.red) + abs(pixel.green - behind.green) + abs(pixel.blue - behind.blue)
            }
        }
    }

    /** The label under a tool, below its icon. */
    private fun labelInk(description: String): Float {
        val bounds = compose.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot
        return ink(bounds.copy(top = bounds.top + bounds.height * 0.6f))
    }

    @Test
    fun aToolThatCantBeUsedYetIsFaded() {
        show(songList(3))
        val shuffle = string(R.string.shuffle_all_in, string(MusicService.YOUTUBE_MUSIC.labelRes))
        val ready = labelInk(shuffle)
        // While Play all finds the songs, Shuffle waits, and looks it.
        state = state.copy(queueProgress = 1 to 3)
        compose.waitForIdle()
        val waiting = labelInk(shuffle)
        assertTrue("$waiting against $ready", waiting < ready * 0.6f)
    }

    @Test
    fun theAppPickerSaysWhatItsFor() {
        // Over a screen with no card, so all there is of the song is the picker's.
        show(
            UiState(
                listening = true, showDestinationPicker = true, result = MusicMetadata("Pick me", "Band", artworkUrl = "cover-pick"),
                destinations = listOf(Destination.Service(MusicService.YOUTUBE_MUSIC), Destination.Service(MusicService.APPLE_MUSIC)),
                installed = setOf(MusicService.YOUTUBE_MUSIC)
            )
        )
        compose.onNodeWithText(string(R.string.picker_title)).fetchSemanticsNode()
        compose.onNodeWithText("Pick me", useUnmergedTree = true).fetchSemanticsNode()
        compose.onNodeWithText("${string(R.string.type_track)}, Band", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(covers.toString(), "cover-pick" in covers)

        state = state.copy(result = MusicMetadata("Pick me", "", artworkUrl = "cover-pick"))
        compose.waitForIdle()
        compose.onNodeWithText(string(R.string.type_track), useUnmergedTree = true).fetchSemanticsNode()
    }

    private val lostSong = NotFoundOffer(
        MusicMetadata("Lost song", "Band"), Destination.Service(MusicService.YOUTUBE_MUSIC),
        MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1"), "https://music.youtube.com/search?q=Lost"
    )

    @Test
    fun aSongMissingFromItsAppIsOfferedByThatAppsIconAndName() {
        show(UiState(listening = true, notFoundOffer = lostSong))
        compose.onNodeWithTag("destination-icon:YOUTUBE_MUSIC", useUnmergedTree = true).fetchSemanticsNode()
        compose.onNodeWithText("Lost song", useUnmergedTree = true).fetchSemanticsNode()
    }

    @Test
    fun aDialogOverTheScreenDrawnOutsideAnActivityStaysInTheScreen() {
        // As in the cover the floating lyrics draw over another app: a service's window, with no activity to open another over.
        compose.setContent {
            CompositionLocalProvider(LocalContext provides AppLanguage.words(app)) {
                CrosstuneTheme { CrosstuneScreen(UiState(listening = true, notFoundOffer = lostSong), ScreenActions()) }
            }
        }
        compose.onNodeWithText("Lost song", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(1, compose.onAllNodes(isRoot()).fetchSemanticsNodes().size)
    }

    @Test
    fun theAppsMenuListsThoseOnThePhoneThenMoreForTheRest() {
        show(
            song().copy(
                destinations = listOf(Destination.Service(MusicService.YOUTUBE_MUSIC), Destination.Service(MusicService.APPLE_MUSIC)),
                installed = setOf(MusicService.YOUTUBE_MUSIC)
            )
        )
        compose.onNodeWithTag(DEFAULT_MENU_TAG).performClick()
        compose.waitForIdle()
        val apple = string(MusicService.APPLE_MUSIC.labelRes)
        assertEquals(0, count(apple))
        compose.onNodeWithText(string(R.string.more_button)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(apple).fetchSemanticsNode()
    }

    @Test
    fun aMenuOfAppsIsShortOnlyWhenSomeAreLeftOut() {
        val music = Destination.Service(MusicService.YOUTUBE_MUSIC)
        val spotify = Destination.Service(MusicService.SPOTIFY)
        assertEquals(listOf(music), listOf(music, spotify).shortList(setOf(MusicService.YOUTUBE_MUSIC), null))
        // All of them on the phone, there's nothing for More to add.
        assertNull(listOf(music, spotify).shortList(setOf(MusicService.YOUTUBE_MUSIC, MusicService.SPOTIFY), null))
    }

    @Test
    fun aSiteWithNoIconOfItsOwnGetsItsFirstLetterOnATile() {
        compose.setContent {
            CrosstuneTheme {
                Column {
                    DestinationIcon(Destination.Alternative(Frontend.LIBRETUBE), installed = emptySet())
                    DestinationIcon(Destination.Alternative(Frontend.INVIDIOUS, "https://yewtu.be"), installed = emptySet())
                    DestinationIcon(Destination.Custom("z", "Zebra", "https://zebra.example/?q={query}"), installed = emptySet())
                }
            }
        }
        listOf("L", "I", "Z").forEach { compose.onNodeWithText(it, useUnmergedTree = true).fetchSemanticsNode() }
    }

    @Test
    fun anAppOnThePhoneShowsItsOwnIconNotTheServicesLogo() {
        // The phone's icon for the app, a plain green here.
        shadowOf(app.packageManager).setApplicationIcon(MusicService.YOUTUBE.packageName, ColorDrawable(android.graphics.Color.GREEN))
        compose.setContent {
            CrosstuneTheme { DestinationIcon(Destination.Service(MusicService.YOUTUBE), installed = setOf(MusicService.YOUTUBE), size = 48.dp) }
        }
        val icon = compose.onNodeWithTag("destination-icon:YOUTUBE", useUnmergedTree = true).captureToImage().asAndroidBitmap()
        // Green to its edge, where the service's logo would sit on a white tile with a margin.
        listOf(icon.width / 2, 3).forEach { x -> assertEquals(android.graphics.Color.GREEN, icon.getPixel(x, icon.height / 2)) }
    }

    @Test
    fun anErrorMessageStaysVisibleWhileFadingOut() {
        show(UiState(error = AppError.NETWORK))
        val message = string(AppError.NETWORK.messageRes)
        assertEquals(1, count(message))
        compose.mainClock.autoAdvance = false
        state = state.copy(error = null)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(40)
        assertEquals(1, count(message))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(0, count(message))
    }

    @Test
    fun resultArtworkShowsTheSourceServiceIconOnItsCorner() {
        show(song())
        val fromSpotify = string(R.string.from_service, string(MusicService.SPOTIFY.labelRes))
        compose.onNode(
            hasTestTag("destination-icon:SPOTIFY") and hasAnyAncestor(hasContentDescription(fromSpotify)),
            useUnmergedTree = true
        ).assertExists()
    }

    @Test
    fun mainButtonCrossfadesWhenItsActionChanges() {
        show(song().copy(playRightAway = true, defaultDestination = Destination.Service(MusicService.YOUTUBE_MUSIC)))
        val openYt = string(R.string.open_in_youtube_music)
        val openApple = string(R.string.open_in_apple_music)
        compose.onNode(hasContentDescription(openYt), useUnmergedTree = true).assertExists()
        compose.mainClock.autoAdvance = false
        state = state.copy(selectedDestination = Destination.Service(MusicService.APPLE_MUSIC))
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(40)
        assertTrue(compose.onAllNodes(hasContentDescription(openYt), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasContentDescription(openApple), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun moreToolsMenuDrawsALeadingIconBesideEachAction() {
        show(song())
        compose.onNode(hasContentDescription(string(R.string.more_button)) and hasClickAction()).performClick()
        compose.waitForIdle()
        val popupNode = compose.onNode(isPopup()).fetchSemanticsNode()
        val popup = compose.onNode(isPopup()).captureToImage().asAndroidBitmap()
        val copyItem = compose.onNodeWithText(string(R.string.copy_link_button), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val top = (copyItem.top - popupNode.boundsInRoot.top).roundToInt().coerceIn(0, popup.height - 1)
        val bottom = (copyItem.bottom - popupNode.boundsInRoot.top).roundToInt().coerceIn(top + 1, popup.height)
        val right = (copyItem.left - popupNode.boundsInRoot.left).roundToInt().coerceIn(1, popup.width)
        val bg = popup.getPixel(2, top)
        val drawn = (top until bottom).sumOf { y -> (0 until right).count { x -> popup.getPixel(x, y) != bg } }
        assertTrue("Expected leading icon pixels left of '${string(R.string.copy_link_button)}', got $drawn", drawn > 20)
    }

    @Test
    fun darkSystemBarsOnlyAppliesToLyricsWithVisualsAndNoPracticeOverlay() {
        val visualsOn = UiState(visuals = true)
        assertTrue(darkSystemBars(Screen.LYRICS, visualsOn))
        assertFalse(darkSystemBars(Screen.MAIN, visualsOn))
        assertFalse(darkSystemBars(Screen.SETTINGS, visualsOn))
        assertFalse(darkSystemBars(Screen.LYRICS, UiState(visuals = false)))
        assertFalse(darkSystemBars(Screen.LYRICS, visualsOn.copy(practice = Practice())))
    }
}
