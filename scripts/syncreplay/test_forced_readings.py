"""Tests of the offline harness around the app's actual reading plan."""
import unittest

import forced_readings as replay


class ForcedReadingsTest(unittest.TestCase):
    def test_original_recordings_still_split_nine_to_seven(self):
        songs = replay.manifest()
        self.assertEqual(16, len(songs))
        self.assertEqual(7, sum(replay.held_out(recording) for _, recording in songs))

    def test_only_dictionary_parts_go_to_the_app_and_windows_match_playback_order(self):
        lines = ["明日を", "青い空"]
        parts = [[("明日", "あした"), ("を", None)], [("青", "あお"), ("い空", None)]]
        spans = {0: (1_000, 2_000)}
        request = replay.app_input(lines, parts, spans, 700, 59_999)
        self.assertEqual(
            [f"L\t1700\t2700\t{replay.pack(lines[0])}",
             f"P\t{replay.pack('明日')}\t{replay.pack('あした')}\t",
             f"P\t{replay.pack('を')}\t-\t",
             f"L\t{2**63 - 1}\tNone\t{replay.pack(lines[1])}",
             f"P\t{replay.pack('青')}\t{replay.pack('あお')}\t",
             f"P\t{replay.pack('い空')}\t-\t",
             "W\t0", "W\t20000"],
            request.splitlines(),
        )

    def test_a_wrong_reading_that_was_withdrawn_still_counts_as_a_break(self):
        rows = ["W\t20000", f"F\t0\t0\t{replay.pack('明日')}\t{replay.pack('あす')}", "W\t40000"]
        shown = list(replay.snapshots(rows))
        parts = [[("明日", "あした"), ("を", None)]]
        truth = [[["明日", "あした"], ["を", None]]]
        tally = replay.decisions(["明日を"], parts, truth, {0: (1000, 2000)}, {"明日": ["あした", "あす"]}, shown, 45000)
        self.assertEqual(1, tally["words"])
        self.assertEqual(1, tally["breaks"])
        self.assertEqual(0, tally["fixes"])
        self.assertEqual(20000, tally["wrong ms"])

    def test_repeated_words_count_each_occurrences_own_reference(self):
        rows = ["W\t20000", f"F\t0\t0\t{replay.pack('明日')}\t{replay.pack('あす')}",
                f"F\t1\t0\t{replay.pack('明日')}\t{replay.pack('あす')}"]
        shown = list(replay.snapshots(rows))
        parts = [[("明日", "あした"), ("を", None)]] * 2
        truth = [[['明日', 'あす'], ['を', None]], [['明日', 'あした'], ['を', None]]]
        tally = replay.decisions(["明日を"] * 2, parts, truth, {0: (1000, 2000), 1: (5000, 6000)},
                                 {"明日": ["あした", "あす"]}, shown, 45000)
        self.assertEqual(2, tally["words"])
        self.assertEqual(1, tally["fixes"])
        self.assertEqual(1, tally["breaks"])

    def test_lyric_readings_extracts_curated_substitutions_and_kotlin_source_compiles(self):
        hearing = (replay.APP / "HeardReadings.kt").read_text()
        curated = replay.lyric_readings(hearing)
        self.assertEqual({"とかい", "まち"}, curated["都会"])
        self.assertEqual({"いのち", "せいめい"}, curated["生命"])
        self.assertEqual({"じかん", "とき"}, curated["時間"])
        self.assertEqual({"からだじゅう", "しんたいじゅう"}, curated["身体中"])
        self.assertEqual({"じゅういろ", "といろ"}, curated["十色"])
        source = replay.kotlin_source(
            (replay.APP / "Readings.kt").read_text(),
            hearing,
            (replay.APP / "SyncedLyrics.kt").read_text(),
        )
        self.assertIn("fun joinedKana(", source)
        self.assertNotIn("AtomicReference", source)
        self.assertEqual(1, source.count("private const val KATAKANA_TO_HIRAGANA"))
