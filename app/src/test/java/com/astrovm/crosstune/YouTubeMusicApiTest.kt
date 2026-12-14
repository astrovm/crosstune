package com.astrovm.crosstune

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A song YouTube Music lists under its initials, found among the rows of a search. */
@RunWith(RobolectricTestRunner::class)
class YouTubeMusicApiTest {

    /** A search row titled [title], by [artist], for [videoId]. */
    private fun row(title: String, artist: String, videoId: String): String {
        fun column(runs: String) = """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[$runs]}}}"""
        return """{"musicResponsiveListItemRenderer":{"flexColumns":[${column("""{"text":"$title"}""")},""" +
            """${column("""{"text":"$artist"},{"text":" • "},{"text":"A release"}""")}],"playlistItemData":{"videoId":"$videoId"}}}"""
    }

    private fun search(vararg rows: String) = JSONObject("""{"contents":[${rows.joinToString(",")}]}""")

    @Test
    fun theOneRowWithTheInitialsAndArtistIsTheVideo() {
        // A row with another title is passed over.
        assertEquals("vid1", YouTubeMusicApi.initialVideo(search(row("Winter Tide", "Cloud Harbor", "vid0"), row("W X T", "Cloud Harbor", "vid1")), "W X T", "Cloud Harbor"))
        // The same video listed twice is still one.
        assertEquals("vid1", YouTubeMusicApi.initialVideo(search(row("W X T", "Cloud Harbor", "vid1"), row("W X T", "Cloud Harbor", "vid1")), "W X T", "Cloud Harbor"))
    }

    @Test
    fun twoVideosWithTheSameInitialsAndArtistAreNoAnswer() {
        assertNull(YouTubeMusicApi.initialVideo(search(row("W X T", "Cloud Harbor", "vid1"), row("W X T", "Cloud Harbor", "vid2")), "W X T", "Cloud Harbor"))
    }
}
