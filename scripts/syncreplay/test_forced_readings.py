"""Tests of the synthetic inputs to the real-model readings replay."""
import unittest
from collections import Counter

import forced_readings as replay


class ForcedReadingsTest(unittest.TestCase):
    def test_original_recordings_still_split_nine_to_seven(self):
        songs = replay.manifest()
        self.assertEqual(16, len(songs))
        self.assertEqual(7, sum(replay.held_out(recording) for _, recording in songs))

    def test_nouns_and_verbs_only_compete_in_their_context(self):
        rows = {"開": [("", "かい"), ("く", "あく"), ("ける", "ひらける")]}
        self.assertEqual(["あ", "ひら"], replay.variants("開けた", (0, 1), "あ", rows))
        self.assertEqual(["あ", "かい"], replay.variants("開と書く", (0, 1), "あ", rows))
        self.assertEqual([], replay.variants("開っぽい", (0, 1), "かい", {}))

    def test_a_window_keeps_whole_lines_in_order_and_moves_with_their_timing(self):
        spans = replay.line_spans({0: 500, 1: 6200, 2: 20_400, 3: 24_400})
        self.assertEqual((4000, [1, 2]), replay.window(spans, 1, 0))
        self.assertEqual((3000, [1]), replay.window(spans, 1, -700))
        self.assertEqual((4000, [1]), replay.window(spans, 1, 700))

    def test_silence_discount_and_repeat_votes_pass_only_at_the_margin(self):
        lines = ["明日を", "風が吹く", "明日を"]
        spans = {0: (2000, 3000), 1: (4000, 5000), 2: (24_000, 25_000)}
        examples = [(lines[0], (0, 2), "あす", ((False, "あした", ["あした", "あす"]), (True, "あした", ["あした", "あす"])), [0, 2])]
        plans, jobs = replay.queries(lines, examples, spans, 0)
        self.assertEqual(["あしたを", "あすを"], list(plans[-1]))
        self.assertEqual(["あしたを 風が吹く", "あすを 風が吹く"], list(plans[0]))
        self.assertEqual(["あしたを", "あすを"], list(plans[22_000]))
        scores = {-1: dict(zip(plans[-1], [-10, -19], strict=True)),
                  0: dict(zip(plans[0], [-10, -10], strict=True)),
                  22_000: dict(zip(plans[22_000], [-10, -10], strict=True))}
        got = Counter(replay.results(jobs, scores))
        self.assertEqual(1, got["builtIn", "fixes"])
        self.assertEqual(1, got["uniDic", "breaks"])
        scores[22_000]["あすを"] = -10.01
        self.assertEqual(0, Counter(replay.results(jobs, scores))["builtIn", "fixes"])
        self.assertIsNone(replay.winner([0, float("nan")], ["あした", "あす"]))
