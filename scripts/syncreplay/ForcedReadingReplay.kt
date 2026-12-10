// The production plan, without a phone. Only dictionary parts go in. UtaTen stays in Python
// so the answers can't protect the readings the experiment is trying to change.
package com.astrovm.crosstune

import java.util.Base64

private fun String.unpack() = String(Base64.getDecoder().decode(this), Charsets.UTF_8)
private fun String.pack() = Base64.getEncoder().encodeToString(toByteArray())
private const val WINDOW_MS = 20_000L

fun main(args: Array<String>) {
    val lines = mutableListOf<LyricLine>()
    val parts = mutableListOf<MutableList<Ruby>>()
    val starts = mutableListOf<Long>()
    val scores = mutableMapOf<Long, MutableMap<String, Float>>()
    System.`in`.bufferedReader().forEachLine { row ->
        val values = row.split('\t')
        when (values.first()) {
            "L" -> {
                lines += LyricLine(values[1].toLong(), values[3].unpack(), endMs = values[2].toLongOrNull())
                parts.add(mutableListOf())
            }
            "P" -> parts.last() += Ruby(values[1].unpack(), values[2].takeUnless { it == "-" }?.unpack(), Reader.of(values[3]))
            "W" -> starts += values[1].toLong()
            "S" -> scores.getOrPut(values[1].toLong()) { mutableMapOf() }[values[2].unpack()] = values[3].toFloat()
        }
    }
    val text = lines.map(LyricLine::text)
    val read = parts.map { LineReading(it, "", "") }
    val plan = HeardReadingPlan(text, read, emptyList(), emptyList(), AmbiguousReadings.bundled)
    var fixes = emptyList<HeardReading>()
    for (at in starts) {
        val window = plan.inWindow(lines, at, at + WINDOW_MS)
        if ("scores" in args) {
            println("W\t${at + WINDOW_MS}")
            if (window != null) fixes = plan.heard(ReadingScores(window, scores[at].orEmpty(), scores[-1].orEmpty()))
            for (fix in fixes) {
                // Python's audit counts code points, not UTF-16 code units.
                val start = text[fix.line].codePointCount(0, fix.start)
                println("F\t${fix.line}\t$start\t${fix.word.pack()}\t${fix.kana.pack()}")
            }
        } else if (window != null) {
            for (candidate in window.texts) println("Q\t$at\t${candidate.pack()}")
            for (reference in window.silence) println("Q\t-1\t${reference.pack()}")
        }
    }
}
