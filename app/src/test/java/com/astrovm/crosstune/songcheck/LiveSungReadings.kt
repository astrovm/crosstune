package com.astrovm.crosstune.songcheck

import com.astrovm.crosstune.MusicMetadata
import com.astrovm.crosstune.Reader
import com.astrovm.crosstune.ReadingFix
import com.astrovm.crosstune.Readings
import com.astrovm.crosstune.Script
import com.astrovm.crosstune.SungReadings
import com.astrovm.crosstune.TestUniDic
import com.astrovm.crosstune.httpClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.MessageDigest

/**
 * Checks real UtaTen sung readings end to end through [SungReadings] and [Readings.corrected]
 * on fixed Japanese songs whose sung readings differ from dictionary defaults (for example,
 * 都会 read as まち in Wink's "愛が止まらない ～TURN IT INTO LOVE～"). Run by
 * `.github/workflows/live-sung-readings.yml` via `:app:songCheck -PsongcheckTest=...LiveSungReadings`.
 */
@RunWith(RobolectricTestRunner::class)
class LiveSungReadings {

    data class ExpectedReading(
        val line: Int,
        val kanji: String,
        val kana: String,
        val romanized: String,
    )

    data class SongCheckCase(
        val title: String,
        val artist: String,
        val lines: List<String>,
        val expected: List<ExpectedReading>,
    ) {
        val label: String get() = "$artist - $title"
    }

    data class CheckResult(
        val song: SongCheckCase,
        val outcomes: List<String>,
    ) {
        val passed: Boolean get() = outcomes.lastOrNull() == OK
    }

    data class Report(
        val status: String,
        val title: String,
        val body: String,
        val songsKey: String = "",
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("status", status)
            .put("title", title)
            .put("body", body)
            .apply { if (songsKey.isNotEmpty()) put("songsKey", songsKey) }
    }

    @Test
    fun checkLive() = runBlocking {
        Readings.uniDic = TestUniDic.tokenizer
        val dir = File(System.getProperty("songcheck.dir") ?: "build/live-sung-readings").apply { mkdirs() }
        // Default to failing on regression locally, matching extension/scripts/live-check.ts; only DRY_RUN=false turns it off.
        val dryRun = (System.getProperty("live.dryRun") ?: System.getenv("DRY_RUN")) != "false"
        val runUrl = System.getenv("RUN_URL")?.takeIf(String::isNotBlank)
        val client = httpClient().newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val started = System.currentTimeMillis()
            try {
                chain.proceed(request).also { response ->
                    println("live-sung-readings http ${response.code} ${request.url.encodedPath} (${System.currentTimeMillis() - started} ms)")
                }
            } catch (e: Exception) {
                println("live-sung-readings http FAIL ${request.url.encodedPath} (${System.currentTimeMillis() - started} ms): ${e::class.simpleName}: ${e.message}")
                throw e
            }
        }.build()
        val sung = SungReadings(client)
        val results = runChecks(
            songs = SONGS,
            check = { checkSong(sung, it) },
            pause = { delay(it) },
            onAttempt = { song, outcome, attempt -> println("live-sung-readings attempt=$attempt ${song.label}: $outcome") },
        )
        val report = summarize(results, runUrl = runUrl)
        File(dir, "report.json").writeText(report.toJson().toString())
        println("live-sung-readings status=${report.status}")
        if (dryRun && report.status != HEALTHY) {
            fail(report.body)
        }
    }

    internal companion object {
        const val OK = "ok"
        const val HEALTHY = "healthy"
        const val REGRESSION = "regression"
        const val RETRIES = 2
        const val RETRY_PAUSE_MS = 60_000L
        const val ISSUE_TITLE = "Live sung readings lost UtaTen readings"
        const val ISSUE_MARKER = "<!-- crosstune-live-sung-readings -->"
        const val KEY_PREFIX = "<!-- crosstune-live-sung-readings-key: "

        val SONGS: List<SongCheckCase> = listOf(
            SongCheckCase(
                title = "愛が止まらない ～TURN IT INTO LOVE～",
                artist = "Wink",
                lines = listOf(
                    "Car Radio流れる せつなすぎるバラードが",
                    "友達のライン こわしたの",
                    "彼女の存在なら 初めから百も承知よ",
                    "都会のりんかくが 葡萄色に変わるまでに",
                    "あなたに本気を 感染したい",
                ),
                expected = listOf(
                    ExpectedReading(line = 2, kanji = "存在", kana = "こと", romanized = "koto"),
                    ExpectedReading(line = 3, kanji = "都会", kana = "まち", romanized = "machi no"),
                    ExpectedReading(line = 4, kanji = "感染", kana = "うつ", romanized = "utsu"),
                ),
            ),
            SongCheckCase(
                title = "残酷な天使のテーゼ",
                artist = "高橋洋子",
                lines = listOf(
                    "残酷な天使のように",
                    "少年よ 神話になれ",
                    "蒼い風がいま",
                    "この宇宙を抱いて輝く",
                ),
                expected = listOf(
                    ExpectedReading(line = 3, kanji = "宇宙", kana = "そら", romanized = "sora"),
                ),
            ),
            SongCheckCase(
                title = "夜に駆ける",
                artist = "YOASOBI",
                lines = listOf(
                    "沈むように溶けてゆくように",
                    "二人だけの空が広がる夜に",
                    "その一言で全てが分かった",
                    "寂しい目をしてたんだ",
                ),
                expected = listOf(
                    ExpectedReading(line = 3, kanji = "寂", kana = "さみ", romanized = "samishii"),
                ),
            ),
        )

        /** Checks one song through [SungReadings.of] and [Readings.corrected], returning [OK] or a fixed failure label. */
        internal suspend fun checkSong(sung: SungReadings, song: SongCheckCase): String {
            val read = Readings.of(song.lines, Script.JAPANESE)
            val fixes = sung.of(MusicMetadata(song.title, song.artist), song.lines, read)
                ?: return "no answer"
            if (fixes.isEmpty()) return "no readings"
            val corrected = Readings.corrected(read, fixes)
            val missing = song.expected.filter { exp ->
                val hasFix = ReadingFix(exp.line, exp.kanji, exp.kana, Reader.SUNG) in fixes
                val line = corrected.getOrNull(exp.line)
                val shownOk = line != null && exp.kana in line.reading && exp.romanized in line.romanized.lowercase()
                !hasFix || !shownOk
            }
            if (missing.isEmpty()) return OK
            return "missing " + missing.joinToString(", ") { "${it.kanji}->${it.kana}" }
        }

        /** Runs [check] across [songs], retrying only failing songs up to [retries] times with [pauseMs] between rounds. */
        internal suspend fun runChecks(
            songs: List<SongCheckCase>,
            check: suspend (SongCheckCase) -> String,
            pause: suspend (Long) -> Unit,
            retries: Int = RETRIES,
            pauseMs: Long = RETRY_PAUSE_MS,
            onAttempt: (SongCheckCase, String, Int) -> Unit = { _, _, _ -> },
        ): List<CheckResult> {
            val outcomes = songs.map { mutableListOf<String>() }
            for (attempt in 1..(retries + 1)) {
                for (index in songs.indices) {
                    if (outcomes[index].lastOrNull() == OK) continue
                    val outcome = check(songs[index])
                    outcomes[index] += outcome
                    onAttempt(songs[index], outcome, attempt)
                }
                if (attempt <= retries && outcomes.any { it.lastOrNull() != OK }) {
                    pause(pauseMs)
                } else {
                    break
                }
            }
            return songs.zip(outcomes, ::CheckResult)
        }

        /** Turns per-song outcomes into a structured report for the workflow's issue step. */
        internal fun summarize(results: List<CheckResult>, attempts: Int = RETRIES + 1, runUrl: String? = null): Report {
            val failed = results.filterNot(CheckResult::passed)
            val total = results.size
            if (failed.isEmpty()) {
                val suffix = runUrl?.let { " ($it)" }.orEmpty()
                return Report(
                    status = HEALTHY,
                    title = ISSUE_TITLE,
                    body = "All $total fixed Japanese songs returned their expected UtaTen sung readings again$suffix. Closing the live sung readings issue.",
                )
            }
            val songsKey = keyFor(failed.map(CheckResult::song))
            val lines = buildList {
                add(ISSUE_MARKER)
                add("$KEY_PREFIX$songsKey -->")
                add("${failed.size} of $total fixed Japanese songs did not return their expected UtaTen sung readings after $attempts attempts:")
                add("")
                failed.forEach { result ->
                    add("- ${result.song.label}: ${result.outcomes.joinToString(", ")}.")
                }
                if (runUrl != null) {
                    add("")
                    add("Workflow run: $runUrl")
                }
                add("")
                add("To reproduce from the repository root:")
                add("")
                add("```sh")
                add("scripts/gradle-box/gradle-box.sh :app:songCheck -PsongcheckTest=com.astrovm.crosstune.songcheck.LiveSungReadings")
                add("```")
            }
            return Report(
                status = REGRESSION,
                title = ISSUE_TITLE,
                body = lines.joinToString("\n"),
                songsKey = songsKey,
            )
        }

        /** Stable SHA-256 hex digest of the sorted failing song pairs so issue comments fire only when the failing set changes. */
        internal fun keyFor(songs: List<SongCheckCase>): String {
            val sorted = songs.map { JSONArray().put(it.artist).put(it.title).toString() }.sorted()
            val payload = JSONArray(sorted).toString()
            return MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }
}
