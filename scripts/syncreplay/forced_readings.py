#!/usr/bin/env python3
"""Replay Issue #932 with the app's whisper.cpp model and native scorer.

Inputs: READINGSAUDIT_DIR, SYNCREPLAY_DIR and --binary (CMake target forced-readings).
Run prep for missing recordings with --prep, from the syncreplay Python environment.
The benchmark uses UtaTen only as truth, never as input to the scorer. It reports
counts by split and timing shift. It does not write or print songs' words.
"""
import argparse
import hashlib
import json
import math
import statistics
import subprocess
import sys
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import syncreplay as replay

sys.path.insert(0, str(replay.ROOT / "scripts" / "readingsaudit"))
import readingsaudit as audit

MANIFEST = Path(__file__).with_name("forced-readings.tsv")
TABLE = audit.TABLE.with_name("ambiguous-readings.txt")
READERS = ("builtIn", "uniDic")
SHIFTS = (0, -700, 700)
MARGIN = 9
PARTICLES = frozenset("のがをにはへとでもやだじなかよねさぞわっ")
ROWS = dict(zip("うくぐすつぬぶむるい", (
    "わいうえおっ", "かきくけこい", "がぎぐげごい", "さしすせそ", "たちつてとっ",
    "なにぬねのん", "ばびぶべぼん", "まみむめもん", "らりるれろっ", "くかけさいそ",
)))
E_I = frozenset("えけげせぜてでねへべぺめれいきぎしじちぢにひびぴみり")


def manifest():
    return [line.split("\t") for line in MANIFEST.read_text().splitlines() if line and not line.startswith("#")]


def held_out(recording):
    return int(hashlib.sha1(recording.encode(), usedforsecurity=False).hexdigest(), 16) % 3 == 0


def table(path=TABLE):
    by = defaultdict(list)
    for line in path.read_text().splitlines():
        if line.startswith("#") or not line:
            continue
        form, readings = line.split("\t")
        head = "".join(c for c in form if audit.is_han(c))
        by[head].extend((form[len(head):], r) for r in readings.split(","))
    return by


def fits(tail, after, reading):
    if not tail:
        return not after or not "ぁ" <= after[0] <= "ゖ" or after[0] in PARTICLES
    stem, end = tail[:-1], tail[-1]
    if not after.startswith(stem) or len(after) <= len(stem):
        return False
    if end == "る" and (reading[-2:-1] in E_I):
        return True
    return after[len(stem)] in ROWS.get(end, ())


def variants(text, span, shown, rows):
    start, end = span
    after = audit.hiragana(text[end:])
    alts = {audit.norm(reading.removesuffix(tail)) for tail, reading in rows.get(text[start:end], ()) if fits(tail, after, reading)}
    return sorted(alts | {shown}) if alts else []


def line_spans(starts):
    known = sorted(starts, key=starts.__getitem__)
    return {n: (starts[n], min(starts[n] + 10_000, starts[known[i + 1]] if i + 1 < len(known) else math.inf))
            for i, n in enumerate(known)}


def window(spans, target, shift):
    left = max(0, (spans[target][0] + shift - 2_000) // 1_000 * 1_000)
    present = [n for n, (start, end) in sorted(spans.items()) if start + shift >= left and end + shift <= left + 20_500]
    return left, present


def comparison(line, rows, wide):
    """What the two app dictionaries read, the competing candidates, and UtaTen's truth."""
    text = line["text"]
    units = audit.truth_units(text, line["truth"])
    readers = [{span: (word, audit.norm(shown), audit.norm(right), ok)
                for word, shown, right, ok, span in audit.compare_line(text, line[reader], units)} for reader in READERS]
    for span, (word, first, right, ok) in readers[0].items():
        if span not in readers[1]:
            continue
        _, second, _, other_ok = readers[1][span]
        broad = {audit.norm(kana) for kana in wide.get(word, ())} | {first, second}
        if len(broad) >= 2:
            yield span, right, ((ok, first, variants(text, span, first, rows)), (other_ok, second, variants(text, span, second, rows)))


def cases(lines, audit_lines, spans, rows, wide):
    occurs = defaultdict(list)
    for index, line in enumerate(lines):
        if index in spans:
            occurs[line].append(index)
    seen = set()
    for row in audit_lines:
        text = row["text"]
        if text not in occurs or text in seen or not row.get("truth"):
            continue
        seen.add(text)
        for span, truth, readers in comparison(row, rows, wide):
            yield text, span, truth, readers, occurs[text]


def queries(lines, examples, spans, shift):
    plans = defaultdict(dict)
    jobs = []
    for text, (start, end), truth, readers, occurs in examples:
        queries_by_reader = []
        for ok, shown, candidates in readers:
            refs = []
            if len(candidates) >= 2:
                forms = [text[:start] + c + text[end:] for c in candidates]
                plans[-1].update(dict.fromkeys(forms))
                for occurrence in occurs:
                    left, inside = window(spans, occurrence, shift)
                    if occurrence in inside:
                        texts = [" ".join(form if n == occurrence else lines[n] for n in inside) for form in forms]
                        plans[left].update(dict.fromkeys(texts))
                        refs.append((left, texts, forms))
            queries_by_reader.append((ok, shown, candidates, refs))
        jobs.append((truth, queries_by_reader))
    return plans, jobs


def winner(totals, candidates, margin=MARGIN):
    if len(totals) < 2 or not all(map(math.isfinite, totals)):
        return None
    first, second, *_ = sorted(range(len(totals)), key=totals.__getitem__, reverse=True)
    return candidates[first] if totals[first] - totals[second] >= margin else None


def results(jobs, scores):
    for truth, readers in jobs:
        for reader, (ok, shown, candidates, refs) in zip(READERS, readers, strict=True):
            occurrences = [[evidence(scores[left][form], scores[-1][prior]) for form, prior in zip(forms, priors, strict=True)]
                           for left, forms, priors in refs]
            picked = winner([sum(column) for column in zip(*occurrences, strict=True)], candidates)
            yield reader, "words"
            if not ok:
                yield reader, "wrong"
            if picked and picked != shown:
                yield reader, "breaks" if ok else "fixes" if picked == truth else "wrong to wrong"


def evidence(audio, silence):
    """The audio score plus half the score that only the audio adds."""
    return audio + 0.5 * (audio - silence)


def score(binary, model, pcm, plans, threads, gpu):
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


def measure(aid, recording, folder, args, by, wide):
    wave = replay.OUT / f"{recording}.wav"
    if not wave.is_file() or not (replay.OUT / f"{recording}.truth.jsonl").is_file():
        return None
    lines = [text for _, text in json.loads((replay.OUT / f"{recording}.lyrics.json").read_text()) if text.strip()]
    read = json.loads((folder / "audit" / f"{aid}.json").read_text())
    known = [json.loads(line) for line in (replay.OUT / f"{recording}.truth.jsonl").read_text().splitlines()]
    spans = line_spans({item["line"]: round(item["start"] * 1000) for item in known})
    examples = list(cases(lines, read["lines"], spans, by, wide))
    temp = replay.OUT / f"{recording}.visualizer.f32"
    replay.as_the_phone_hears(wave).astype("<f4", copy=False).tofile(temp)
    try:
        answer, costs = {}, []
        for shift in SHIFTS:
            plans, jobs = queries(lines, examples, spans, shift)
            output, timings = score(args.binary, args.model, temp, plans, args.threads, args.gpu)
            answer[shift] = Counter(results(jobs, output))
            costs.extend(ms / count for count, ms in timings if count)
        print(f"{aid}: {len(examples)} words in timed lines, {len(spans)} timed lines", flush=True)
        return answer, costs
    finally:
        temp.unlink()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--binary", type=Path, default=replay.ROOT / "build/sung-readings/host/forced-readings")
    parser.add_argument("--model", type=Path, default=replay.OUT / f"ggml-{replay.APP_MODEL}.bin")
    parser.add_argument("--threads", type=int, default=1)
    parser.add_argument("--jobs", type=int, default=1)
    parser.add_argument("--gpu", action="store_true")
    parser.add_argument("--prep", action="store_true")
    parser.add_argument("--song", action="append")
    args = parser.parse_args(argv)
    folder = audit.data_dir()
    inputs = [(aid, recording) for aid, recording in manifest() if not args.song or aid in args.song]
    if args.prep:
        with ThreadPoolExecutor(args.jobs) as pool:
            list(pool.map(lambda item: prep(*item, folder), inputs))
        return 0
    by, wide = table(), audit.load_jmdict(folder)
    if wide is None:
        parser.error("the audit needs jmdict.json to count the same baseline as Issue #932")
    sums, costs, counts = defaultdict(Counter), [], Counter()
    with ThreadPoolExecutor(args.jobs) as pool:
        done = pool.map(lambda item: measure(*item, folder, args, by, wide), inputs)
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
                  for key in ("words", "wrong", "fixes", "breaks", "wrong to wrong")))
    if costs:
        print(f"Median decoder time {statistics.median(costs):.1f} ms per candidate per window")
    print(f"Songs measured: {counts['tune']} tune, {counts['held']} held out")
    return int(counts.total() != len(inputs))


if __name__ == "__main__":
    sys.exit(main())
