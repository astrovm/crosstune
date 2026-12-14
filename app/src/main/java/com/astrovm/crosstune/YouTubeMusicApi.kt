package com.astrovm.crosstune

import org.json.JSONArray
import org.json.JSONObject

/** YouTube Music's own API, which its website and app ask. */
internal object YouTubeMusicApi {
    const val SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
    const val NEXT_URL = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
    const val BROWSE_URL = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
    const val SONGS = "EgWKAQIIAWoKEAoQAxAEEAkQBQ=="

    /** The website, which answers anyone. */
    const val WEB_CLIENT = "WEB_REMIX"
    const val WEB_CLIENT_VERSION = "1.20240101.01.00"

    /** The Android app: only it is given words timed. */
    const val APP_CLIENT = "ANDROID_MUSIC"
    const val APP_CLIENT_VERSION = "7.21.50"

    /** A request as [client] at [version] sends it, answered in [language] when there's one; what's asked is put in after. */
    fun body(client: String = WEB_CLIENT, version: String = WEB_CLIENT_VERSION, language: String? = "en"): JSONObject =
        JSONObject().put("context", JSONObject().put("client", JSONObject().put("clientName", client).put("clientVersion", version).putOpt("hl", language)))

    /** The result rows, which sit at varying depths depending on how the answer is sectioned. */
    fun rows(value: Any?): List<JSONObject> = when (value) {
        is JSONObject -> listOfNotNull(value.optJSONObject("musicResponsiveListItemRenderer")) +
            value.keys().asSequence().flatMap { rows(value.optJSONObject(it)) + rows(value.optJSONArray(it)) }.toList()
        is JSONArray -> (0 until value.length()).flatMap { rows(value.optJSONObject(it)) + rows(value.optJSONArray(it)) }
        else -> emptyList()
    }

    /** One recording named by initials, with the artist credited as a whole or as a linked collaborator. */
    fun initialVideo(result: JSONObject, title: String, artist: String): String? {
        val name = SongNames.normalize(title)
        val credit = SongNames.normalize(artist)
        return rows(result).mapNotNull { initialId(it, name, credit) }.distinct().singleOrNull()
    }

    private fun initialId(row: JSONObject, name: String, credit: String): String? {
        val columns = row.optJSONArray("flexColumns")
        fun text(at: Int) = columns?.optJSONObject(at)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
        if (SongNames.normalize(text(0).runsText()) != name) return null
        val credited = text(1)?.optJSONArray("runs").objects().takeWhile { it.optString("text") != " • " }
        val whole = SongNames.normalize(credited.joinToString("") { it.optString("text") }) == credit
        val linked = credited.any {
            SongNames.normalize(it.optString("text")) == credit &&
                it.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty().isNotBlank()
        }
        return if (whole || linked) row.optJSONObject("playlistItemData")?.optString("videoId")?.takeIf(String::isNotBlank) else null
    }
}
