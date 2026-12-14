package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the screen state says is possible, from what it holds. */
class UiStateTest {
    private val song = MusicMetadata("Song", "Band")
    private val list = MusicMetadata("List", "", ItemType.PLAYLIST, tracks = listOf(song))

    @Test
    fun aListPlaysAllWhereItsAppTakesSongsOneByOneAndIsInstalledAndNotWhereThereIsNoApp() {
        val tidal = UiState(result = list, selectedDestination = Destination.Service(MusicService.TIDAL), installed = setOf(MusicService.TIDAL))
        assertTrue(tidal.canPlayAll)
        assertFalse(tidal.copy(installed = emptySet()).canPlayAll)
        // Opening in the browser, or at a template of the user's, there's no app to ask.
        assertFalse(tidal.copy(selectedDestination = Destination.Custom("x", "Mine", "https://example.com/?q={query}")).canPlayAll)
        // YouTube Music makes a queue of any list of videos, installed or not.
        assertTrue(tidal.copy(selectedDestination = Destination.Service(MusicService.YOUTUBE_MUSIC), installed = emptySet()).canPlayAll)
        assertFalse(tidal.copy(result = list.copy(tracks = emptyList())).canPlayAll)
        // An app that takes a list plays it as itself; of those that take none, TIDAL and Spotify play it one by one, and others aren't asked.
        assertFalse(tidal.copy(link = MusicLink(MusicService.TIDAL, ItemType.PLAYLIST, "1", "https://tidal.com/playlist/1")).canPlayAll)
        assertTrue(tidal.copy(selectedDestination = Destination.Service(MusicService.SPOTIFY), installed = setOf(MusicService.SPOTIFY)).canPlayAll)
        assertFalse(tidal.copy(selectedDestination = Destination.Service(MusicService.AMAZON_MUSIC), installed = setOf(MusicService.AMAZON_MUSIC)).canPlayAll)
        assertFalse(tidal.copy(selectedDestination = Destination.Service(MusicService.PRESTO_MUSIC), installed = setOf(MusicService.PRESTO_MUSIC)).canPlayAll)
    }

    @Test
    fun everyAppThatTakesAnAskedSongIsOfferedPlay() {
        for (service in listOf(MusicService.APPLE_MUSIC, MusicService.DEEZER, MusicService.AUDIOMACK, MusicService.YOUTUBE_MUSIC, MusicService.YOUTUBE)) {
            val state = UiState(
                result = song, lyricsFor = song,
                selectedDestination = Destination.Service(service), installed = setOf(service),
            )
            assertTrue(service.name, state.canPlayResult)
            assertTrue(service.name, state.canPlayFromLyrics)
        }
    }

    @Test
    fun aSongIsOfferedToPlayOnlyWhereItsAppPlaysOneAskedFor() {
        val youTubeMusic = UiState(result = song, selectedDestination = Destination.Service(MusicService.YOUTUBE_MUSIC), installed = setOf(MusicService.YOUTUBE_MUSIC))
        assertTrue(youTubeMusic.copy(phone = Phone.TV).canPlayResult)
        assertTrue(youTubeMusic.copy(selectedDestination = Destination.Service(MusicService.YOUTUBE_MUSIC, "app.morphe.android.apps.youtube.music")).canPlayResult)
        // Spotify takes no song asked for, but plays the one it's opened on: its own link, as a Spotify link is, not a search.
        val spotify = Destination.Service(MusicService.SPOTIFY)
        val inSpotify = youTubeMusic.copy(selectedDestination = spotify, installed = setOf(MusicService.SPOTIFY))
        assertTrue(inSpotify.canPlayResult)
        assertFalse(inSpotify.copy(destinationUrls = mapOf(spotify to PreparedLink("https://open.spotify.com/search/Song", exact = false, matchingEnabled = true))).canPlayResult)
        assertTrue(inSpotify.copy(destinationUrls = mapOf(spotify to PreparedLink("https://open.spotify.com/track/1", exact = true, matchingEnabled = true))).canPlayResult)
        // Bandcamp's app takes only a search, so asked to play it comes to the front on one and plays nothing.
        assertFalse(youTubeMusic.copy(selectedDestination = Destination.Service(MusicService.BANDCAMP), installed = setOf(MusicService.BANDCAMP)).canPlayResult)
        // Amazon Music has only a search too, and plays the artist's radio when asked.
        assertFalse(youTubeMusic.copy(selectedDestination = Destination.Service(MusicService.AMAZON_MUSIC), installed = setOf(MusicService.AMAZON_MUSIC)).canPlayResult)
        // Presto Music's app opens only on a search, with nothing played.
        assertFalse(youTubeMusic.copy(selectedDestination = Destination.Service(MusicService.PRESTO_MUSIC), installed = setOf(MusicService.PRESTO_MUSIC)).canPlayResult)
    }

    @Test
    fun aMissingSongSharesItsOriginalLinkUnlessSearchingAnywayWasPicked() {
        val apple = Destination.Service(MusicService.APPLE_MUSIC)
        val original = "https://www.deezer.com/track/123"
        val search = "https://music.apple.com/us/search?term=Song"
        val link = checkNotNull(MusicLinks.linkFor(original))
        val ready = UiState(result = song, link = link, selectedDestination = apple)
        val missing = ready.copy(destinationUrls = mapOf(apple to PreparedLink(search, exact = false, matchingEnabled = true)))
        assertNull(ready.destinationUrl())
        assertEquals(original, missing.destinationUrl())
        assertEquals(original, missing.copy(notFoundAction = NotFoundAction.ORIGINAL).destinationUrl())
        assertEquals(search, missing.copy(notFoundAction = NotFoundAction.SEARCH).destinationUrl())
        assertEquals(search, missing.copy(link = link.copy(service = null)).destinationUrl())
    }

    @Test
    fun copyAndShareUseTheSameVideoAcrossYouTubeAppsOnlyForAShownSong() {
        val videoId = "video000000"
        val video = "https://www.youtube.com/watch?v=$videoId"
        val music = "https://music.youtube.com/watch?v=$videoId"
        val youtube = Destination.Service(MusicService.YOUTUBE)
        val youtubeMusic = Destination.Service(MusicService.YOUTUBE_MUSIC)
        val state = UiState(result = song, link = checkNotNull(MusicLinks.linkFor(video)), selectedDestination = youtubeMusic)
        assertEquals(music, state.destinationUrl())
        assertEquals(video, state.copy(link = MusicLinks.linkFor(music), selectedDestination = youtube).destinationUrl())
        assertNull(state.copy(link = null).destinationUrl())
        assertNull(state.copy(result = null).destinationUrl())
        assertNull(state.copy(result = list).destinationUrl())
    }

    @Test
    fun theWordsCanStartTheSongOnlyOnceTheyAreItsAndNotFollowedInAnAppYet() {
        val ready = UiState(
            result = song, lyricsFor = song,
            selectedDestination = Destination.Service(MusicService.TIDAL), installed = setOf(MusicService.TIDAL)
        )
        assertTrue(ready.canPlayFromLyrics)
        assertFalse(ready.copy(lyricsFor = null).canPlayFromLyrics)
        assertFalse(ready.copy(lyricsFor = song.copy(title = "Other")).canPlayFromLyrics)
        assertFalse(ready.copy(lyricsFor = song.copy(artist = "Other")).canPlayFromLyrics)
        assertFalse(ready.copy(isLoadingLyrics = true).canPlayFromLyrics)
        assertFalse(ready.copy(following = Following(PlaybackClock(0, 0), "Spotify", canSeek = true)).canPlayFromLyrics)
        // Followed, but in no app by name, it still can.
        assertTrue(ready.copy(following = Following(PlaybackClock(0, 0), null, canSeek = false)).canPlayFromLyrics)
    }

    @Test
    fun someLinksAreNotAllowedWhenCrosstuneOwnLinksAreOffOrAHostIsUnapproved() {
        val spotify = setOf(MusicService.SPOTIFY)
        assertFalse(UiState().someLinksNotAllowed)
        // Its own links off matters only for links it opens at all.
        assertFalse(UiState(ownLinksOff = true).someLinksNotAllowed)
        assertTrue(UiState(ownLinksOff = true, intercepted = spotify).someLinksNotAllowed)
        // Android 12 can say which hosts aren't allowed; before it, nothing is said.
        assertFalse(UiState(intercepted = spotify, unapprovedHosts = null).someLinksNotAllowed)
        assertFalse(UiState(intercepted = spotify, unapprovedHosts = mapOf(MusicService.SPOTIFY to emptyList())).someLinksNotAllowed)
        assertFalse(UiState(intercepted = spotify, unapprovedHosts = mapOf(MusicService.DEEZER to listOf("deezer.com"))).someLinksNotAllowed)
        assertTrue(UiState(intercepted = spotify, unapprovedHosts = mapOf(MusicService.SPOTIFY to listOf("open.spotify.com"))).someLinksNotAllowed)
    }

    private val reading = LineReading(listOf(Ruby("夜", "よる")), "よる", "yoru", typed = "yoru!")
    private val silent = LineReading(listOf(Ruby("…")), "…", "")

    @Test
    fun wordsShowAsKanaOrLatinOnlyWhereThereIsSuchAReadingAndTheScriptHasKana() {
        val learning = Learning(script = Script.JAPANESE, lines = listOf(reading, silent), wordsAs = WordsAs.KANA)
        assertEquals("よる", learning.insteadOf(0))
        assertEquals("yoru", learning.copy(wordsAs = WordsAs.LATIN).insteadOf(0))
        assertEquals("yoru!", learning.copy(wordsAs = WordsAs.LATIN, romajiTyped = true).insteadOf(0))
        // A line whose Latin letters are blank, or with no reading yet, shows as written.
        assertNull(learning.copy(wordsAs = WordsAs.LATIN).insteadOf(1))
        assertNull(learning.insteadOf(2))
        assertNull(learning.copy(wordsAs = WordsAs.WRITTEN).insteadOf(0))
        // Only Japanese has kana: the others show as written.
        assertEquals(WordsAs.WRITTEN, learning.copy(script = Script.KOREAN).showsAs)
        assertNull(learning.copy(script = Script.KOREAN).insteadOf(0))
        assertEquals("yoru", learning.copy(script = Script.KOREAN, wordsAs = WordsAs.LATIN).insteadOf(0))
    }

    @Test
    fun inKanaOnlyTheKanjiChangeAndKatakanaStaysAsWritten() {
        val door = LineReading(listOf(Ruby("胸", "むね"), Ruby("のドアを"), Ruby("叩", "たた"), Ruby("いても")), "むねのどあをたたいても", "mune no doa o tataite mo")
        assertEquals("むねのドアをたたいても", Learning(script = Script.JAPANESE, lines = listOf(door), wordsAs = WordsAs.KANA).insteadOf(0))
        // Not in parts, it's the reading as it is.
        assertEquals("よる", LineReading(emptyList(), "よる", "yoru").kana)
        // Switched on, katakana is written in hiragana too; the long vowel mark stays.
        assertEquals("むねのどあをたたいても", Learning(script = Script.JAPANESE, lines = listOf(door), wordsAs = WordsAs.KANA, katakanaAsHiragana = true).insteadOf(0))
        assertEquals("らーめんとゔぁいおりん", "ラーメンとヴァイオリン".inHiragana(true))
        assertEquals("ラーメン", "ラーメン".inHiragana(false))
        // From small a to small ke, the katakana with a hiragana; ヷ and ゠ past them have none.
        assertEquals("ぁゖヷ゠", "ァヶヷ゠".inHiragana(true))
    }
}
