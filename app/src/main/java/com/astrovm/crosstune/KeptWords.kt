package com.astrovm.crosstune

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The saved Japanese sheet is reusable without ChatGPT only if the words and readings were finished without a rewrite. */
internal fun keptReadingsWithoutChatGpt(song: MusicMetadata, learning: Learning): String? {
    if (learning.script != Script.JAPANESE || learning.fromRomaji) return null
    if (learning.readingsUnfinished || learning.lines.isEmpty()) return null
    return listOf(LyricsFinder.cacheVersion(song), Readings.VERSION).toString()
}

/**
 * What was worked out for a song's words, kept so they show again at once, as they were left; on
 * disk too, as [json], so they still do after the app's been closed.
 */
internal data class KeptWords(
    val lyrics: String,
    val lines: List<LyricLine>,
    val synced: Boolean,
    val found: LyricsFinder.Lyrics.Found?,
    val foundLines: List<LyricLine>,
    val japanese: List<String>?,
    val syncPoints: List<SyncPoint>,
    val learning: Learning,
    /** What the words were worked out with, see [MainViewModel]'s madeWith. */
    val madeWith: String,
    val chords: ChordsState,
    /** How much of the song plays per ms of the words past [syncPoints], see [LyricsSync.adjust]. */
    val pace: Double = 1.0,
    /** The player can preview marked words once someone sang them. Null for older saved sheets. */
    val canPreview: Boolean? = null,
    /** Ruby from UtaTen can protect a word even when it agreed with the dictionary. */
    val humanReadings: List<ReadingFix> = emptyList(),
    /** A finished Japanese sheet can keep its readings when ChatGPT is switched off. */
    val withoutChatGpt: String? = null,
) {
    /** Whether [lines] are timed by the singing heard: words found with no timing, with lines timed since. */
    val timedByEar: Boolean get() = foundLines.isEmpty() && lines.isNotEmpty()

    /** The words found before any script restoration, which saved hearings are keyed under. */
    val sourceWords: String get() = if (found != null) found.words else lyrics

    /** The lines shown. */
    val wordLines: List<String> get() = linesShown(lines, lyrics)

    /** Only what shows them again: what's being asked of ChatGPT about the song is asked again. */
    fun json(): String = JSONObject()
        .put("lyrics", lyrics)
        .put("lines", lines.json(::lineJson))
        .put("synced", synced)
        .put("found", found?.let { JSONObject().put("words", it.words).put("lines", it.lines.json(::lineJson)).put("lengthMs", it.lengthMs).put("source", it.source).put("borrowed", it.timesBorrowed) })
        .put("foundLines", foundLines.json(::lineJson))
        .put("japanese", japanese?.json { it })
        .put("syncPoints", syncPoints.json { JSONArray().put(it.lineMs).put(it.songMs) })
        .put("script", learning.script?.name)
        .put("readings", learning.lines.json(::readingJson))
        .put("readingsUnfinished", learning.readingsUnfinished)
        .put("translations", learning.translations.json { it ?: JSONObject.NULL })
        .put("fromRomaji", learning.fromRomaji)
        .put("madeWith", madeWith)
        .put("chordsTried", chords.tried)
        .put("chords", chords.sheet?.let(::sheetJson))
        .put("chordsVersion", ChordFinder.CACHE_VERSION)
        .put("pace", pace)
        .put("canPreview", canPreview)
        .put("humanReadings", humanReadings.json { JSONArray().put(it.line).put(it.kanji).put(it.reading) })
        .put("withoutChatGpt", withoutChatGpt)
        .toString()

    companion object {
        /** The words kept as [json] wrote them; null when they can't be read, so they're worked out again. */
        fun from(json: String): KeptWords? = try {
            val kept = JSONObject(json)
            // Old restorations could put a line break inside a verse and move the following rows.
            KeptWords(
                kept.getString("lyrics"),
                kept.getJSONArray("lines").list(::line),
                kept.getBoolean("synced"),
                kept.optJSONObject("found")?.let {
                    val source = it.optString("source").ifEmpty { null }
                    LyricsFinder.Lyrics.Found(
                        it.getString("words"), it.getJSONArray("lines").list(::line), it.optLong("lengthMs", -1L).takeIf { ms -> ms > 0 }, source,
                        timesBorrowed = LyricsFinder.keptBorrowed(it, source)
                    )
                },
                kept.getJSONArray("foundLines").list(::line),
                kept.optJSONArray("japanese")?.list { array, index -> array.getString(index) },
                kept.getJSONArray("syncPoints").list { array, index -> array.getJSONArray(index).let { SyncPoint(it.getLong(0), it.getLong(1)) } },
                Learning(
                    script = if (kept.has("script")) Script.valueOf(kept.getString("script")) else null,
                    lines = kept.getJSONArray("readings").list(::reading),
                    // Kept before this was said, they may lack UtaTen's: read again once.
                    readingsUnfinished = kept.optBoolean("readingsUnfinished", true),
                    translations = kept.getJSONArray("translations").list { array, index -> if (array.isNull(index)) null else array.getString(index) },
                    fromRomaji = kept.getBoolean("fromRomaji")
                ),
                kept.getString("madeWith"),
                // A sheet read before sheets were read as they are now is looked up again, as ChordFinder's own kept ones are.
                if (kept.optInt("chordsVersion") == ChordFinder.CACHE_VERSION) {
                    ChordsState(tried = kept.getBoolean("chordsTried"), sheet = kept.optJSONObject("chords")?.let(::sheet))
                } else {
                    ChordsState()
                },
                // Kept before the pace was, they go on as timed.
                kept.optDouble("pace", 1.0),
                kept.opt("canPreview") as? Boolean,
                kept.optJSONArray("humanReadings")?.list { rows, i ->
                    rows.getJSONArray(i).let { ReadingFix(it.getInt(0), it.getString(1), it.getString(2), Reader.SUNG) }
                }.orEmpty(),
                kept.optString("withoutChatGpt").takeIf(String::isNotEmpty),
            ).takeUnless { it.japanese.orEmpty().any(String::hasLineBreak) }
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            // A script or chord site this version no longer has.
            null
        }

        private fun lineJson(line: LyricLine) = JSONObject()
            .put("time", line.timeMs)
            .put("text", line.text)
            .put("words", line.words.json { JSONArray().put(it.timeMs).put(it.text) })
            .put("end", line.endMs)

        private fun line(array: JSONArray, index: Int) = array.getJSONObject(index).let { line ->
            LyricLine(
                line.getLong("time"),
                line.getString("text"),
                line.getJSONArray("words").list { words, at -> words.getJSONArray(at).let { TimedWord(it.getLong(0), it.getString(1)) } },
                if (line.has("end")) line.getLong("end") else null
            )
        }

        private fun readingJson(reading: LineReading) = JSONObject()
            // What put a reading right, when something did, so a word says it again once the words show again.
            .put("parts", reading.parts.json { part -> JSONArray().put(part.text).put(part.reading ?: JSONObject.NULL).also { array -> part.by?.let { array.put(it.key) } } })
            .put("reading", reading.reading)
            .put("romanized", reading.romanized)
            .put("typed", reading.typed)

        private fun reading(array: JSONArray, index: Int) = array.getJSONObject(index).let { reading ->
            LineReading(
                // Kept over the kana among a word's kanji, as it once was, they're moved off them.
                Readings.rubied(reading.getJSONArray("parts").list { parts, at -> parts.getJSONArray(at).let { Ruby(it.getString(0), if (it.isNull(1)) null else it.getString(1), Reader.of(it.optString(2))) } }),
                reading.getString("reading"),
                reading.getString("romanized"),
                reading.getString("typed")
            )
        }

        private fun sheetJson(sheet: ChordSheet) = JSONObject()
            .put("lines", sheet.lines.json { line -> JSONObject().put("text", line.text).put("chords", line.chords.json { JSONArray().put(it.at).put(it.name) }) })
            .put("capo", sheet.capo)
            .put("site", sheet.site.name)
            .put("url", sheet.url)

        private fun sheet(sheet: JSONObject) = ChordSheet(
            sheet.getJSONArray("lines").list { lines, index ->
                lines.getJSONObject(index).let { line ->
                    SheetLine(line.getString("text"), line.getJSONArray("chords").list { chords, at -> chords.getJSONArray(at).let { Chord(it.getInt(0), it.getString(1)) } })
                }
            },
            sheet.getInt("capo"),
            ChordSite.valueOf(sheet.getString("site")),
            sheet.getString("url")
        )

        private fun <T> List<T>.json(each: (T) -> Any): JSONArray = JSONArray().also { array -> forEach { array.put(each(it)) } }

        private fun <T> JSONArray.list(each: (JSONArray, Int) -> T): List<T> = (0 until length()).map { each(this, it) }
    }
}

internal fun String.hasLineBreak() = '\n' in this || '\r' in this
