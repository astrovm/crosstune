#!/usr/bin/env python3
"""Replay Issue #932 with the app's whisper.cpp model and native scorer.

Inputs: READINGSAUDIT_DIR, SYNCREPLAY_DIR and --binary (CMake target forced-readings).
Run prep for missing recordings with --prep, from the syncreplay Python environment.
The benchmark uses UtaTen only as truth, never as input to the scorer. It reports
counts by split and timing shift. It does not write or print songs' words.
"""
import argparse
import base64
import hashlib
import json
import math
import re
import statistics
import subprocess
import sys
import tempfile
from collections import Counter, defaultdict, deque
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import syncreplay as replay

sys.path.insert(0, str(replay.ROOT / "scripts" / "readingsaudit"))
import readingsaudit as audit

MANIFEST = Path(__file__).with_name("forced-readings.tsv")
READERS = ("builtIn", "uniDic")
SHIFTS = (0, -700, 700)
WINDOW_MS = 20_000
JVM_ENTRY = "com.astrovm.crosstune.ForcedReadingReplayKt"
APP = replay.ROOT / "app/src/main/java/com/astrovm/crosstune"
RESOURCES = replay.ROOT / "app/src/main/resources"
HARNESS = Path(__file__).with_name("ForcedReadingReplay.kt")


def manifest():
    return [line.split("\t") for line in MANIFEST.read_text().splitlines() if line and not line.startswith("#")]


def held_out(recording):
    return int(hashlib.sha1(recording.encode(), usedforsecurity=False).hexdigest(), 16) % 3 == 0


def lyric_readings(hearing):
    """Curated lyric substitutions from HeardReadings.kt, so the replay counts both fixes and breaks on them."""
    start = hearing.index("private val LYRIC_READINGS = listOf(")
    end = hearing.index(")", start)
    out = defaultdict(set)
    for match in re.finditer(r'"([^"\\]+)\\t([^"\\]+)"', hearing[start:end]):
        word, readings = match.groups()
        out[word].update(audit.hiragana(r) for r in readings.split(","))
    return out


def kotlin_source(readings, hearing, lyrics):
    """Compile the app's Android-free declarations. Fail if a moved declaration needs a new source."""
    def between(text, start, end):
        return text[text.index(start):text.index(end, text.index(start))]

    def line(text, start):
        return next(row for row in text.splitlines() if row.startswith(start))

    return "\n".join((
        "package com.astrovm.crosstune",
        "import java.text.Normalizer",
        between(readings, "internal enum class Reader", "/**\n * A word of a line:"),
        line(readings, "internal data class ReadingFix("),
        "internal object Readings {",
        between(readings, "    /** Each boundary in the dictionary's text", "    /** A mark at the end"),
        line(readings, "    fun isKana("),
        line(readings, "    fun isHan("),
        between(readings, "    /** Katakana as hiragana", "    /**\n     * Kana in Latin letters"),
        "}",
        between(lyrics, "internal data class LyricLine(", "/** Timed words,"),
        between(hearing, "internal const val READING_TIMING_MS", "/** A reading changes only"),
        between(hearing, "/** Queries for one", "/** Release transferred"),
        between(hearing, "internal data class ReadingQuery", "internal class HeardReadingStore"),
    ))


def kotlin_command(cache):
    paths = [APP / name for name in ("Readings.kt", "HeardReadings.kt", "SyncedLyrics.kt")]
    jars = replay.kotlin_jars()
    compiler = ":".join(map(str, jars))
    stdlib = next(str(jar) for jar in jars if jar.name.startswith("kotlin-stdlib-"))

    def build(classes):
        source = classes / "AppReadings.kt"
        source.write_text(kotlin_source(*(path.read_text() for path in paths)))
        subprocess.run(["java", "-cp", compiler, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-cp", stdlib, "-d", str(classes),
                        str(source), str(HARNESS)], check=True)
        source.unlink()

    classes = replay.compiled_cache(cache / "forced-classes", replay.kotlin_cache_key([*paths, HARNESS, Path(__file__)]), build)
    return ["java", "-cp", f"{classes}:{stdlib}:{RESOURCES}", JVM_ENTRY]


def pack(text):
    return base64.b64encode(text.encode()).decode()


def unpack(text):
    return base64.b64decode(text).decode()


def line_spans(starts):
    known = sorted(starts, key=starts.__getitem__)
    return {n: (starts[n], min(starts[n] + 10_000, starts[known[i + 1]] if i + 1 < len(known) else math.inf))
            for i, n in enumerate(known)}


def app_input(lines, parts, spans, shift, length):
    rows = []
    for i, text in enumerate(lines):
        start, end = spans.get(i, (2**63 - 1, None))
        if end is not None:
            start, end = start + shift, end + shift
        rows.append(f"L\t{start}\t{end}\t{pack(text)}")
        for part, kana, *by in parts[i]:
            reading = "-" if kana is None else pack(kana)
            rows.append(f"P\t{pack(part)}\t{reading}\t{by[0] if by else ''}")
    rows.extend(f"W\t{at}" for at in range(0, length - WINDOW_MS + 1, WINDOW_MS))
    return "\n".join(rows) + "\n"


def app_output(command, request, *mode):
    return subprocess.run([*command, *mode], input=request, text=True, capture_output=True, check=True).stdout.splitlines()


def add_queries(plans, rows):
    for row in rows:
        _, at, text = row.split("\t")
        plans[int(at)][unpack(text)] = None


def score_input(scores, at):
    # The app receives Float values, whose string form expects uppercase NaN.
    return "".join(f"S\t{at}\t{pack(text)}\t{str(score).replace('nan', 'NaN')}\n" for text, score in scores[at].items())


def snapshots(rows):
    at, fixes = None, defaultdict(list)
    for row in rows:
        kind, *fields = row.split("\t")
        if kind == "W":
            if at is not None:
                yield at, fixes
            at, fixes = int(fields[0]), defaultdict(list)
        else:
            line, start, text, kana = fields
            fixes[int(line)].append((int(start), unpack(text), unpack(kana)))
    if at is not None:
        yield at, fixes


def reading_parts(parts, fixes):
    """The parts shown after the app's span fixes. Use its spans even when UtaTen split the words another way."""
    at, by_start = 0, {}
    for text, kana, *_ in parts:
        by_start[at] = at + len(text), text, kana
        at += len(text)
    for start, word, kana in fixes:
        end = start + len(word)
        for i in tuple(by_start):
            if start <= i < end:
                del by_start[i]
        by_start[start] = end, word, kana
    return [(text, kana) for _, text, kana in sorted(by_start.values())]


def audited_readings(text, units, parts, fixes):
    rendered = reading_parts(parts, fixes)
    compared = {span: (word, audit.norm(kana), right)
                for word, kana, _, right, span in audit.compare_line(text, rendered, units)}
    bounds = audit.spans(rendered)
    out = {}
    spans_seen = set()
    for start, end, _ in units:
        got = audit.reading_over(bounds, text, start, end)
        if got is None or got[:2] in spans_seen or got[:2] not in compared:
            continue
        spans_seen.add(got[:2])
        out[start, end] = compared[got[:2]]
    return out


def decisions(lines, parts, ruby, spans, wide, shown, length):
    tally = Counter()
    for index, text in enumerate(lines):
        if index not in spans or not ruby[index]:
            continue
        units = audit.truth_units(text, ruby[index])
        baseline = audited_readings(text, units, parts[index], ())
        scans = [(at, audited_readings(text, units, parts[index], fixes[index]) if fixes[index] else baseline)
                 for at, fixes in shown]
        for key, (word, before, was_right) in baseline.items():
            if len({audit.norm(kana) for kana in wide.get(word, ())} | {before}) < 2:
                continue
            tally["words"] += 1
            tally["wrong"] += not was_right
            final = scans[-1][1].get(key, (word, "", False)) if scans else baseline[key]
            tally["fixes"] += not was_right and final[2]
            broke = changed_wrong = False
            for i, (at, read) in enumerate(scans):
                _, kana, right = read.get(key, (word, "", False))
                if kana == before or right:
                    continue
                duration = (scans[i + 1][0] if i + 1 < len(scans) else length) - at
                tally["wrong ms"] += duration
                broke |= was_right
                changed_wrong |= not was_right
            tally["breaks"] += broke
            tally["wrong to wrong"] += changed_wrong
    return tally


def score(binary, model, pcm, plans, threads, gpu):
    if not plans:
        return {}, []
    requests = "".join("\t".join([str(at * 16 if at >= 0 else -1), *forms]) + "\n" for at, forms in plans.items())
    command = [str(binary), str(model), str(pcm), str(threads)] + (["gpu"] if gpu else [])
    decoded = subprocess.run(command, input=requests, capture_output=True, text=True, check=True).stdout.splitlines()
    scores, costs = {}, []
    for (at, forms), row in zip(plans.items(), decoded, strict=True):
        ms, *values = map(float, row.split("\t"))
        costs.append((len(forms), ms))
        scores[at] = dict(zip(forms, values, strict=True))
    return scores, costs


def prep(aid, recording, folder):
    found = json.loads((folder / "found" / f"{aid}.json").read_text())
    replay.OUT.mkdir(parents=True, exist_ok=True)
    # The first study used the audit's found lines, in this order.
    source = replay.OUT / f"{recording}.audit-input.json"
    source.write_text(json.dumps([[-1, line] for line in found["lines"]], ensure_ascii=False))
    (replay.OUT / f"{recording}.language").write_text("ja")
    replay.prep(argparse.Namespace(id=recording, lyrics=source))


def measure(aid, recording, folder, args, command, wide):
    wave = replay.OUT / f"{recording}.wav"
    if not wave.is_file() or not (replay.OUT / f"{recording}.truth.jsonl").is_file():
        return None
    lines = [text for _, text in json.loads((replay.OUT / f"{recording}.lyrics.json").read_text()) if text.strip()]
    read = json.loads((folder / "audit" / f"{aid}.json").read_text())
    known = [json.loads(line) for line in (replay.OUT / f"{recording}.truth.jsonl").read_text().splitlines()]
    spans = line_spans({item["line"]: round(item["start"] * 1000) for item in known})
    by_text = defaultdict(deque)
    for row in read["lines"]:
        by_text[row["text"]].append(row)
    occurrences = [by_text[text].popleft() if by_text[text] else {} for text in lines]
    ruby = [row.get("truth") for row in occurrences]
    sound = replay.as_the_phone_hears(wave).astype("<f4", copy=False)
    length = len(sound) // 16
    with tempfile.TemporaryDirectory(dir=args.scratch) as temp:
        pcm = Path(temp) / "audio.f32"
        sound.tofile(pcm)
        plans, requests = defaultdict(dict), {}
        for reader in READERS:
            parts = [row.get(reader, [(text, None)]) for text, row in zip(lines, occurrences, strict=True)]
            for shift in SHIFTS:
                request = app_input(lines, parts, spans, shift, length)
                requests[shift, reader] = parts, request
                add_queries(plans, app_output(command, request))
        scores, timings = score(args.binary, args.model, pcm, plans, args.threads, args.gpu)
    # Each row reflects the entire set of fixes the app would show after that window.
    all_scores = "".join(score_input(scores, at) for at in scores)
    answer = defaultdict(Counter)
    for (shift, reader), (parts, request) in requests.items():
        shown = list(snapshots(app_output(command, request + all_scores, "scores")))
        tally = decisions(lines, parts, ruby, spans, wide, shown, length)
        answer[shift].update({(reader, key): value for key, value in tally.items()})
    print(f"{aid}: {len(spans)} timed lines, {len(plans)} batches", flush=True)
    return answer, [ms / count for count, ms in timings if count]


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--binary", type=Path, default=replay.ROOT / "build/sung-readings/host/forced-readings")
    parser.add_argument("--model", type=Path, default=replay.OUT / f"ggml-{replay.APP_MODEL}.bin")
    parser.add_argument("--threads", type=int, default=1)
    parser.add_argument("--jobs", type=int, default=1)
    parser.add_argument("--gpu", action="store_true")
    parser.add_argument("--prep", action="store_true")
    parser.add_argument("--song", action="append")
    parser.add_argument("--scratch", type=Path, default=replay.ROOT / "build/forced-replay")
    args = parser.parse_args(argv)
    folder = audit.data_dir()
    inputs = [(aid, recording) for aid, recording in manifest() if not args.song or aid in args.song]
    if args.prep:
        with ThreadPoolExecutor(args.jobs) as pool:
            list(pool.map(lambda item: prep(*item, folder), inputs))
        return 0
    wide = audit.load_jmdict(folder)
    if wide is None:
        parser.error("the audit needs jmdict.json to count the same baseline as Issue #932")
    for word, readings in lyric_readings((APP / "HeardReadings.kt").read_text()).items():
        wide[word].update(readings)
    args.scratch.mkdir(parents=True, exist_ok=True)
    command = kotlin_command(args.scratch)
    sums, costs, counts = defaultdict(Counter), [], Counter()
    with ThreadPoolExecutor(args.jobs) as pool:
        done = pool.map(lambda item: measure(*item, folder, args, command, wide), inputs)
        for (aid, recording), result in zip(inputs, done, strict=True):
            if result is None:
                print(f"{aid}: missing audio or timing")
                continue
            tally, times = result
            split = "held" if held_out(recording) else "tune"
            counts[split] += 1
            costs.extend(times)
            for shift, result in tally.items():
                sums[shift, "all"].update(result)
                sums[shift, split].update(result)
    for (shift, split), tally in sorted(sums.items()):
        for reader in READERS:
            print(shift, split, reader, ", ".join(f"{key} {tally[reader, key]}"
                  for key in ("words", "wrong", "fixes", "breaks", "wrong to wrong", "wrong ms")))
    if costs:
        print(f"Median decoder time {statistics.median(costs):.1f} ms per candidate per window")
    print(f"Songs measured: {counts['tune']} tune, {counts['held']} held out")
    return int(counts.total() != len(inputs))


if __name__ == "__main__":
    sys.exit(main())
