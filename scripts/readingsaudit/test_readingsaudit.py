import contextlib
import datetime
import fcntl
import hashlib
import http.client
import io
import json
import os
import re
import shlex
import signal
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import zipfile
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))

import readingsaudit


def entry(kanji, kana):
    """A JMdict entry as jmdict-simplified writes it: kanji [(text, tags)], kana [(text, tags, applies to)]."""
    return {"kanji": [{"text": text, "tags": tags} for text, tags in kanji],
            "kana": [{"text": text, "tags": tags, "appliesToKanji": applies} for text, tags, applies in kana]}


class ListedCandidates(unittest.TestCase):

    def test_includes_unambiguous_single_kanji_ru_forms(self):
        words = [
            entry([("奔る", [])], [("はしる", [], ["*"])]),
            entry([("溢るる", [])], [("あふるる", [], ["*"])]),
            entry([("云う", [])], [("いう", [], ["*"]), ("ゆう", [], ["*"])]),
            entry([("行く", [])], [("いく", [], ["*"])]),
        ]
        self.assertEqual({"奔る": "はしる", "溢るる": "あふるる"}, readingsaudit.listed_candidates(words))

    def test_keeps_words_of_two_kanji_read_one_way_only(self):
        words = [
            entry([("星空", [])], [("ほしぞら", [], ["*"])]),
            # Two readings, from one entry or from two: no way to tell which is sung.
            entry([("雨空", [])], [("あまぞら", [], ["*"]), ("あまぞら", [], ["*"]), ("うくう", [], ["*"])]),
            entry([("月夜", [])], [("つきよ", [], ["*"])]),
            entry([("月夜", [])], [("げつや", [], ["*"])]),
            # One kanji, or kana first, or a letter that isn't Japanese: not a word the app looks for.
            entry([("夢", [])], [("ゆめ", [], ["*"])]),
            entry([("お茶屋", [])], [("おちゃや", [], ["*"])]),
            entry([("Ｘ線写真", [])], [("エックスせんしゃしん", [], ["*"])]),
        ]
        self.assertEqual({"星空": "ほしぞら"}, readingsaudit.listed_candidates(words))

    def test_reads_katakana_as_hiragana_and_keeps_kana_written_after_the_kanji(self):
        words = [entry([("肉付く", [])], [("ニクヅク", [], ["*"])]), entry([("硝子窓", [])], [("ガラスまど", [], ["*"])])]
        self.assertEqual({"肉付く": "にくづく", "硝子窓": "がらすまど"}, readingsaudit.listed_candidates(words))

    def test_leaves_out_odd_forms_and_odd_kana(self):
        words = [
            # A form for search only is not how lyrics write the word.
            entry([("迚角", ["sK"])], [("とてかく", [], ["*"])]),
            # Rare kana don't count against the usual one; kana for another form don't count at all.
            entry([("上手", []), ("上手い", [])], [("じょうず", [], ["上手"]), ("じょうて", ["rk"], ["*"]), ("うまい", [], ["上手い"])]),
        ]
        self.assertEqual({"上手": "じょうず", "上手い": "うまい"}, readingsaudit.listed_candidates(words))


class Table(unittest.TestCase):

    def test_writes_the_candidates_with_where_they_come_from_and_runs_the_test_that_keeps_them(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            jmdict = {"version": "9.9.9", "dictDate": "2000-01-01", "words": [entry([("星空", [])], [("ほしぞら", [], ["*"])])]}
            (folder / "jmdict.json").write_text(json.dumps(jmdict, ensure_ascii=False))
            listed = []

            def run(where, test, gradle):
                # In a folder of the run's own, which gradle-box mounts: two tables at once read each their own list.
                self.assertEqual(folder / "runs", where.parent)
                self.assertEqual(("com.astrovm.crosstune.songcheck.JmdictReadings", "./gradlew"), (test, gradle))
                listed.append((where / "listed.txt").read_text())
            # Another checkout's list, at the path every table once wrote, is not this run's.
            (folder / "listed.txt").write_text("他\tた\n")
            with mock.patch.object(readingsaudit, "run", side_effect=run), mock.patch("builtins.print"), \
                    mock.patch.object(readingsaudit, "TABLE", folder / "none.txt"):
                readingsaudit.table(folder, "./gradlew")
            self.assertEqual("他\tた\n", (folder / "listed.txt").read_text())
            self.assertEqual(["jmdict.json", "listed.txt", "runs"], left(folder))
            lines = listed[0].splitlines()
            self.assertEqual("星空\tほしぞら", lines[-1])
            header = "\n".join(line for line in lines if line.startswith("#"))
            self.assertTrue(lines[0].startswith("# JMdict 2000-01-01"))
            self.assertIn("jmdict-simplified 9.9.9", header)
            # Where the words come from, their licence and that they were changed, as CC BY-SA 4.0 asks.
            for said in ("Electronic Dictionary Research and Development Group", readingsaudit.JMDICT_URL, "CC BY-SA 4.0",
                         readingsaudit.CC_BY_SA_URL, readingsaudit.EDRDG_LICENCE_URL, "Changed:"):
                self.assertIn(said, header)

    def test_the_committed_table_has_the_header_a_remake_writes(self):
        table = (Path(__file__).resolve().parents[2] / "app/src/main/resources/com/astrovm/crosstune/jmdict-readings.txt").read_text()
        header = [line for line in table.splitlines() if line.startswith("#")]
        date, version = header[0].split()[2].rstrip(","), header[1].split()[3].rstrip(".")
        self.assertEqual(readingsaudit.table_header(date, version), header)


def word(kanji, kana, senses):
    """A JMdict entry for old_kana: kanji [(text, tags, common)], kana [(text, tags, common, applies to)], senses [(part of speech, misc)]."""
    return {"kanji": [{"text": text, "tags": tags, "common": common} for text, tags, common in kanji],
            "kana": [{"text": text, "tags": tags, "common": common, "appliesToKanji": applies} for text, tags, common, applies in kana],
            "sense": [{"partOfSpeech": pos, "misc": misc} for pos, misc in senses]}


class OldKana(unittest.TestCase):

    def test_common_split_words_exclude_uncommon_and_other_parts_of_speech(self):
        words = [
            word([("押す", [], True)], [("おす", [], True, ["*"])], [(["v5s"], [])]),
            word([], [("すげる", [], False, ["*"])], [(["v1"], [])]),
            word([], [("やばい", [], True, ["*"])], [(["adj-i"], [])]),
            word([], [("しかし", [], True, ["*"])], [(["conj"], [])]),
            word([], [("あめ", [], True, ["*"])], [(["n"], [])]),
            word([], [("わたし", [], True, ["*"])], [(["pn"], [])]),
            word([], [("ねがう", [], True, ["*"])], [(["n"], []), (["v5u"], [])]),
        ]
        self.assertEqual(["おす", "ねがう", "押す"], readingsaudit.common_split_words(words))

    def test_shifted_nouns_use_unambiguous_common_spellings(self):
        words = [
            word([("お前", [], True)], [("おまえ", [], True, ["*"])], [(["pn"], [])]),
            word([("手前", [], True)], [("てまえ", [], True, ["*"])], [(["n"], [])]),
            word([("別", [], True)], [("べつ", [], True, ["*"])], [(["n"], [])]),
            word([("名前", [], True)], [("なまえ", [], False, ["*"])], [(["n"], [])]),
        ]
        restricted = word([("名前", [], True)], [("なまえ", [], True, ["*"])], [(["n"], [])])
        restricted["sense"][0]["appliesToKana"] = ["なまい"]
        words.append(restricted)
        self.assertEqual({"おまえ": "お前", "てまえ": "手前"}, readingsaudit.shifted_nouns(words))

    def test_shifted_adjectives_are_colloquial_kana_adjectives_with_an_ending_that_shifts(self):
        colloquial = (["adj-i"], ["col"])
        words = [
            word([], [("うざい", [], False, ["*"])], [colloquial]),
            word([], [("やばい", [], True, ["*"])], [(["adj-i"], ["sl"])]),
            # Usually written in kana, though it has kanji.
            word([("蘞い", [], False)], [("えぐい", [], False, ["*"])], [(["adj-i"], ["uk", "col"])]),
            # Written in kanji, not colloquial, not an い adjective, too short, an ending that doesn't shift, or odd kana.
            word([("凄い", [], True)], [("すごい", [], True, ["*"])], [colloquial]),
            word([], [("あまい", [], True, ["*"])], [(["adj-i"], [])]),
            word([], [("ちょろ", [], False, ["*"])], [(["adj-na"], ["col"])]),
            word([], [("えい", [], False, ["*"])], [colloquial]),
            word([], [("あおい", [], False, ["*"])], [colloquial]),
            word([], [("いいい", [], False, ["*"])], [colloquial]),
            word([], [("ウザい", [], False, ["*"])], [colloquial]),
            word([], [("うぜい", ["ik"], False, ["*"])], [colloquial]),
        ]
        restricted = word([], [("ださい", [], False, ["*"]), ("だっさい", [], False, ["*"])], [colloquial])
        restricted["sense"][0]["appliesToKana"] = ["ださい"]
        words.append(restricted)
        self.assertEqual(["うざい", "えぐい", "ださい", "やばい"], readingsaudit.shifted_adjectives(words))

    def test_kana_adjectives_keep_each_applicable_spelling_for_the_tokenizer(self):
        words = [
            word([("在り来たり", [], False), ("在り来り", ["sK"], False)],
                 [("ありきたり", [], False, ["*"])], [(["adj-na"], ["uk"])]),
            word([("静か", [], True)], [("しずか", [], True, ["*"])], [(["adj-na"], [])]),
            word([("例", [], True)], [("れい", [], True, ["*"])], [(["n"], ["uk"])]),
            word([("別", [], False)], [("", [], False, ["*"]), ("abc", [], False, ["*"])], [(["adj-na"], ["uk"])]),
            word([("別", [], False)], [("べつ", ["rk"], False, ["*"]), ("ほか", [], False, ["違う"])], [(["adj-na"], ["uk"])]),
        ]
        self.assertEqual({"ありきたり": ["在り来たり", "在り来り"]}, readingsaudit.kana_adjectives(words))

    def test_lists_common_small_kana_words_for_search_without_changing_old_kana(self):
        words = [
            word([("電車", [], True)], [("でんしゃ", [], True, ["*"])], [(["n"], [])]),
            word([("日記", [], True)], [("にっき", [], True, ["*"])], [(["n"], [])]),
            word([("趣味", [], True)], [("しゅみ", [], True, ["*"])], [(["n"], [])]),
            word([("古い", [], True)], [("ふるい", [], True, ["*"])], [(["adj-i"], [])]),
            word([("妙", [], False)], [("みょう", [], False, ["*"])], [(["n"], [])]),
        ]
        self.assertEqual({"でんしゃ": "電車", "にっき": "日記", "しゅみ": "趣味"}, readingsaudit.small_kana(words))
        self.assertEqual(({}, []), readingsaudit.old_kana(words))

    def test_an_ambiguous_small_kana_word_keeps_its_kana_lookup(self):
        words = [
            word([("今日", [], True)], [("きょう", [], True, ["*"])], [(["n"], [])]),
            word([("京", [], True)], [("きょう", [], True, ["*"])], [(["n"], [])]),
        ]
        self.assertEqual({"きょう": "きょう"}, readingsaudit.small_kana(words))

    def test_names_each_common_word_with_i_or_u_by_its_usual_form(self):
        words = [
            word([("思い出", [], True), ("想い出", [], False)], [("おもいで", [], True, ["*"])], [(["n"], [])]),
            # Usually written in kana, or with no kanji: looked up as it is.
            word([("有難う", [], True)], [("ありがとう", [], True, ["*"])], [(["int"], ["uk"])]),
            word([], [("ちょうど", [], True, [])], [(["adv"], [])]),
            # No common form: the first one there is, but no form for search only.
            word([("迚", ["sK"], False), ("会う", [], False)], [("あう", [], True, ["*"])], [(["v5u"], [])]),
            # Two common words written so: no telling which, so the kana.
            word([("言う", [], True)], [("いう", [], True, ["*"])], [(["v5u"], [])]),
            word([("結う", [], True)], [("いう", [], True, ["*"])], [(["v5u"], [])]),
        ]
        today, _ = readingsaudit.old_kana(words)
        self.assertEqual({"おもいで": "思い出", "ありがとう": "ありがとう", "ちょうど": "ちょうど", "あう": "会う", "いう": "いう"}, today)

    def test_leaves_out_adjectives_rare_words_odd_kana_and_other_letters(self):
        words = [
            # 古い was ふるし, never ふるひ.
            word([("古い", [], True)], [("ふるい", [], True, ["*"])], [(["adj-i"], [])]),
            word([("会う", [], True)], [("あう", [], False, ["*"])], [(["v5u"], [])]),
            word([("言う", [], True)], [("ゆう", ["ik"], True, ["*"])], [(["v5u"], [])]),
            word([], [("ウイスキー", [], True, [])], [(["n"], [])]),
            # い or う first is no old ひ or ふ.
            word([("家", [], True)], [("いえ", [], True, ["*"])], [(["n"], [])]),
        ]
        self.assertEqual(({}, []), readingsaudit.old_kana(words))

    def test_lists_the_words_written_with_hi_or_fu_today_but_archaic_ones(self):
        words = [
            word([("工夫", [], True)], [("くふう", [], True, ["*"])], [(["n"], [])]),
            word([("お昼", [], True)], [("おひる", [], False, ["*"])], [(["n"], []), (["n"], ["arch"])]),
            word([("言ふ", [], False)], [("いふ", [], False, ["*"])], [(["v4h"], ["arch"])]),
            word([], [("ひと", ["ok"], False, [])], [(["n"], [])]),
        ]
        self.assertEqual(["おひる", "くふう"], readingsaudit.old_kana(words)[1])

    def test_includes_o_readings_and_protects_modern_ho(self):
        words = [
            word([("氷", [], True)], [("こおり", [], True, ["*"])], [(["n"], [])]),
            word([("徒歩", [], True)], [("とほ", [], False, ["*"])], [(["n"], [])]),
            word([], [("けほ", [], False, [])], [(["n"], ["arch"])]),
        ]
        today, modern = readingsaudit.old_kana(words)
        with self.subTest("modern reading"):
            self.assertEqual({"こおり": "氷"}, today)
        with self.subTest("current spelling"):
            self.assertEqual(["とほ"], modern)

    def test_writes_the_table_with_where_it_comes_from(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            words = [word([("思い出", [], True)], [("おもいで", [], True, ["*"])], [(["n"], [])]),
                     word([("工夫", [], True)], [("くふう", [], True, ["*"])], [(["n"], [])]),
                     word([("電車", [], True)], [("でんしゃ", [], True, ["*"])], [(["n"], [])])]
            (folder / "jmdict.json").write_text(json.dumps({"version": "9.9.9", "dictDate": "2000-01-01", "words": words}, ensure_ascii=False))
            out = folder / "old-kana.txt"
            # No file yet, so no date to keep to.
            with mock.patch.object(readingsaudit, "OLD_KANA", out), mock.patch("builtins.print") as said:
                readingsaudit.oldkana(folder)
            lines = out.read_text().splitlines()
            header = "\n".join(line for line in lines if line.startswith("#"))
            self.assertTrue(lines[0].startswith("# JMdict 2000-01-01"))
            # Where it's from, its license and that it's changed, as the Group's licence asks.
            for part in ("jmdict-simplified 9.9.9", "CC BY-SA 4.0", "Changed:", readingsaudit.JMDICT_URL,
                         "https://creativecommons.org/licenses/by-sa/4.0/", "https://www.edrdg.org/edrdg/licence.html"):
                self.assertIn(part, header)
            self.assertEqual(["おもいで\t思い出", "くふう\t工夫", "くふう", "+でんしゃ\t電車"], [line for line in lines if not line.startswith("#")])
            self.assertIn("2 words today and 1 modern words", said.call_args.args[0])

    def test_the_committed_table_has_the_header_a_remake_writes(self):
        header = [line for line in readingsaudit.OLD_KANA.read_text().splitlines() if line.startswith("#")]
        date, version = header[0].split()[2].rstrip(","), header[1].split()[3].rstrip(".")
        self.assertEqual(readingsaudit.old_kana_header(date, version), header)


def glossed(kanji, kana, senses):
    """A JMdict entry for reading_meanings: kanji [(text, tags, common)], kana [(text, tags, common, applies to)],
    senses [(glosses, applies to kanji, applies to kana)]."""
    return {"kanji": [{"text": text, "tags": tags, "common": common} for text, tags, common in kanji],
            "kana": [{"text": text, "tags": tags, "common": common, "appliesToKanji": applies} for text, tags, common, applies in kana],
            "sense": [{"gloss": [{"text": g} for g in glosses], "appliesToKanji": to_kanji, "appliesToKana": to_kana}
                      for glosses, to_kanji, to_kana in senses]}


class ReadingMeanings(unittest.TestCase):
    """Each reading of a written form whose readings are different words, with what it means (Issue #1452)."""

    def test_a_form_whose_common_readings_are_different_words_lists_each_with_the_first_gloss_of_its_first_senses(self):
        # 日 read にち is a Sunday, a day and a counter: the translator sees more than its first sense. Each sense's first gloss, the first 3.
        words = [glossed([("日", [], True)], [("にち", [], True, ["*"])],
                         [(["Sunday", "Sun."], ["*"], ["*"]), (["day"], ["*"], ["*"]), (["counter for days"], ["*"], ["*"]), (["Japan"], ["*"], ["*"])]),
                 glossed([("日", [], True)], [("ひ", [], True, ["*"])], [(["day"], ["*"], ["*"]), (["day"], ["*"], ["*"])])]
        # The same gloss twice is said once.
        self.assertEqual({"日": {"にち": ["Sunday", "day", "counter for days"], "ひ": ["day"]}}, readingsaudit.reading_meanings(words))

    def test_a_form_read_more_ways_in_one_entry_is_one_word_and_left_out(self):
        words = [glossed([("一昨日", [], True)], [("おととい", [], True, ["*"]), ("いっさくじつ", [], True, ["*"])],
                         [(["day before yesterday"], ["*"], ["*"])]),
                 glossed([("目印", [], True)], [("めじるし", [], True, ["*"])], [(["mark"], ["*"], ["*"])])]
        self.assertEqual({}, readingsaudit.reading_meanings(words))

    def test_a_form_with_one_common_reading_is_left_out_whatever_its_other_words(self):
        # 重なる: かさなる is common; a second word read otherwise is not. A translator gets 重なる right from the form.
        words = [glossed([("重なる", [], True)], [("かさなる", [], True, ["*"])], [(["to be piled up"], ["*"], ["*"])]),
                 glossed([("重なる", [], False)], [("おもなる", [], False, ["*"])], [(["to be main"], ["*"], ["*"])]),
                 glossed([("重なる", [], True)], [("じゅうなる", [], False, ["*"])], [(["rare"], ["*"], ["*"])])]
        self.assertEqual({}, readingsaudit.reading_meanings(words))
        # With a second common one, every reading is listed, the uncommon ones too.
        words.append(glossed([("重なる", [], True)], [("えなる", [], True, ["*"])], [(["made up"], ["*"], ["*"])]))
        self.assertEqual({"重なる": {"えなる": ["made up"], "おもなる": ["to be main"], "かさなる": ["to be piled up"], "じゅうなる": ["rare"]}},
                         readingsaudit.reading_meanings(words))

    def test_an_odd_kana_is_no_common_reading(self):
        # A common せい tagged as an irregular kana, ik, would make 生 a second common word; it isn't one.
        words = [glossed([("生", [], True)], [("なま", [], True, ["*"])], [(["raw"], ["*"], ["*"])]),
                 glossed([("生", [], True)], [("せい", ["ik"], True, ["*"])], [(["life"], ["*"], ["*"])])]
        self.assertEqual({}, readingsaudit.reading_meanings(words))
        # An odd form is no form either.
        words = [glossed([("生", ["sK"], True)], [("なま", [], True, ["*"])], [(["raw"], ["*"], ["*"])]),
                 glossed([("生", ["sK"], True)], [("せい", [], True, ["*"])], [(["life"], ["*"], ["*"])])]
        self.assertEqual({}, readingsaudit.reading_meanings(words))

    def test_a_reading_takes_the_senses_that_hold_for_it_and_its_form(self):
        words = [glossed([("生", [], True), ("生る", [], False)], [("なま", [], True, ["*"]), ("き", [], True, ["生る"])],
                         [(["only for the other"], ["*"], ["き"]), (["only written so"], ["生る"], ["*"]), ([], ["*"], ["*"]), (["raw"], ["*"], ["*"])]),
                 glossed([("生", [], True)], [("せい", [], True, ["*"])], [(["life"], ["*"], ["*"])])]
        # Not a kana written with another form, or a sense for another reading or form, or one with no gloss.
        self.assertEqual({"生": {"なま": ["raw"], "せい": ["life"]}}, readingsaudit.reading_meanings(words))

    def test_a_reading_two_entries_share_takes_the_common_one_then_the_first(self):
        words = [glossed([("方", [], False)], [("ほう", [], False, ["*"])], [(["uncommon"], ["*"], ["*"])]),
                 glossed([("方", [], True)], [("ほう", [], True, ["*"])], [(["direction"], ["*"], ["*"])]),
                 glossed([("方", [], True)], [("ほう", [], True, ["*"])], [(["later"], ["*"], ["*"])]),
                 glossed([("方", [], True)], [("カタ", [], True, ["*"])], [(["direction"], ["*"], ["*"]), (["person"], ["*"], ["*"])]),
                 glossed([("方", [], True)], [("に", [], True, ["*"])], [])]
        # A reading in katakana is listed in hiragana, as the app reads it; one with no sense at all is none.
        self.assertEqual({"方": {"かた": ["direction", "person"], "ほう": ["direction"]}}, readingsaudit.reading_meanings(words))

    def test_oldkana_writes_the_meanings_with_where_they_come_from(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            words = [glossed([("印", [], True)], [("いん", [], True, ["*"])], [(["stamp"], ["*"], ["*"]), (["seal"], ["*"], ["*"])]),
                     glossed([("印", [], True)], [("しるし", [], True, ["*"])], [(["mark"], ["*"], ["*"])])]
            (folder / "jmdict.json").write_text(json.dumps({"version": "9.9.9", "dictDate": "2000-01-01", "words": words}, ensure_ascii=False))
            with mock.patch.object(readingsaudit, "OLD_KANA", folder / "old-kana.txt"), mock.patch("builtins.print") as said:
                readingsaudit.oldkana(folder)
            lines = (folder / "jmdict-meanings.txt").read_text().splitlines()
            self.assertEqual(readingsaudit.meanings_header("2000-01-01", "9.9.9"), [line for line in lines if line.startswith("#")])
            self.assertEqual(["印\tいん\tstamp\tseal", "印\tしるし\tmark"], [line for line in lines if not line.startswith("#")])
            self.assertIn("1 words read with other meanings in jmdict-meanings.txt", said.call_args.args[0])

    def test_the_committed_meanings_are_from_the_release_the_last_remake_fetched(self):
        # One remake writes every table from one fetch: the meanings name the newest JMdict the other tables have, and
        # its version, word for word in a header a remake writes. A table made from another source fails here.
        others = [readingsaudit.TABLE, readingsaudit.OLD_KANA, readingsaudit.OLD_KANA.with_name("shifted-words.txt"),
                  readingsaudit.OLD_KANA.with_name("common-split-words.txt")]
        newest = max(others, key=readingsaudit.header_date)
        version = newest.read_text().splitlines()[1].split()[3].rstrip(".")
        header = [line for line in readingsaudit.OLD_KANA.with_name(readingsaudit.MEANINGS).read_text().splitlines() if line.startswith("#")]
        self.assertEqual(readingsaudit.meanings_header(readingsaudit.header_date(newest).isoformat(), version), header)

    def test_every_table_a_remake_writes_is_dated_by_the_jmdict_it_read_never_today(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            words = [glossed([("印", [], True)], [("いん", [], True, ["*"])], [(["seal"], ["*"], ["*"])]),
                     glossed([("印", [], True)], [("しるし", [], True, ["*"])], [(["mark"], ["*"], ["*"])])]
            (folder / "jmdict.json").write_text(json.dumps({"version": "9.9.9", "dictDate": "2000-01-01", "words": words}, ensure_ascii=False))
            today = mock.Mock(wraps=datetime.date)
            today.today.side_effect = AssertionError("a table's date is the JMdict's, not today's")
            with mock.patch.object(readingsaudit, "OLD_KANA", folder / "old-kana.txt"), mock.patch("builtins.print"), \
                    mock.patch.object(readingsaudit.datetime, "date", today):
                readingsaudit.oldkana(folder)
            for name in ("old-kana.txt", "shifted-words.txt", "common-split-words.txt", readingsaudit.MEANINGS):
                lines = (folder / name).read_text().splitlines()
                self.assertTrue(lines[0].startswith("# JMdict 2000-01-01, "), name)
                self.assertEqual("# through jmdict-simplified 9.9.9.", lines[1].split(" Licensed")[0], name)
            # The next remake from an older JMdict is refused for the meanings too.
            (folder / "jmdict.json").write_text(json.dumps({"version": "9.9.8", "dictDate": "1999-12-31", "words": words}, ensure_ascii=False))
            for name in ("old-kana.txt", "shifted-words.txt", "common-split-words.txt"):
                (folder / name).unlink()
            with mock.patch.object(readingsaudit, "OLD_KANA", folder / "old-kana.txt"), \
                    self.assertRaisesRegex(SystemExit, "older than the 2000-01-01 of jmdict-meanings.txt"):
                readingsaudit.oldkana(folder)


TAG = "9.9.9+20000101000000"
ZIP_NAME = f"jmdict-eng-{TAG}.json.zip"
DOWNLOAD = f"https://github.com/scriptin/jmdict-simplified/releases/download/9.9.9%2B20000101000000/{ZIP_NAME}"


def zipped(files):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as archive:
        for name, text in files.items():
            archive.writestr(name, text)
    return out.getvalue()


class Answer(io.BytesIO):
    """An HTTP answer that remembers how much was asked of it at most.

    An incomplete one fails to read as http.client does when the connection ends before the length it gave.
    """

    asked = None

    def __init__(self, body, incomplete=False):
        super().__init__(body)
        self.incomplete = incomplete

    def read(self, size=-1):
        self.asked = size
        if self.incomplete:
            raise http.client.IncompleteRead(b"", 10)
        return super().read(size)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


class FakeGitHub:
    """Answers the release API and the download the way GitHub does, from what each test gives it."""

    def __init__(self, data, assets=None, tag=TAG):
        self.data = data
        digest = "sha256:" + hashlib.sha256(data).hexdigest()
        self.release = {"tag_name": tag, "assets": assets if assets is not None else [
            {"name": f"jmdict-eng-common-{tag}.json.zip", "size": 1, "digest": "sha256:00",
             "browser_download_url": DOWNLOAD.replace("jmdict-eng-", "jmdict-eng-common-")},
            {"name": ZIP_NAME, "size": len(data), "digest": digest, "browser_download_url": DOWNLOAD},
        ]}
        self.asked = []
        self.timeouts = []
        # Errors to raise, one per call, before answering: the network failing a few times.
        self.failures = []
        # Answers to cut, one per call after the failures: "short" ends early with no error, as a
        # connection closed before the end does; "split" ends the same way, inside a character of
        # more than one byte; "incomplete" fails to read, as http.client says.
        self.cuts = []
        self.answers = []

    def __call__(self, request, timeout=None):
        self.asked.append(request)
        self.timeouts.append(timeout)
        if self.failures:
            raise self.failures.pop(0)
        body = json.dumps(self.release, ensure_ascii=False).encode() if request.full_url.startswith(readingsaudit.JMDICT_RELEASES) else self.data
        cut = self.cuts.pop(0) if self.cuts else None
        if cut == "short":
            body = body[:len(body) // 2]
        elif cut == "split":
            body = body[:body.index("語".encode()) + 1]
        answer = Answer(body, incomplete=cut == "incomplete")
        self.answers.append(answer)
        return answer


class Fetch(unittest.TestCase):

    def setUp(self):
        self.folder = Path(self.enterContext(tempfile.TemporaryDirectory())) / "data"
        self.enterContext(mock.patch("builtins.print"))
        self.enterContext(mock.patch.dict(os.environ, {"GH_TOKEN": "", "GITHUB_OUTPUT": ""}))
        self.waits = []
        self.enterContext(mock.patch.object(readingsaudit.time, "sleep", self.waits.append))

    def test_asks_with_a_timeout_and_tries_three_times_with_a_longer_wait_each_time(self):
        github = FakeGitHub(zipped({"jmdict-eng-9.9.9.json": "{}"}))
        github.failures = [urllib.error.URLError("no route"), TimeoutError("timed out")]
        readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual(4, len(github.asked))
        self.assertEqual([readingsaudit.TIMEOUT] * 4, github.timeouts)
        self.assertEqual([2, 4], self.waits)
        self.assertTrue((self.folder / "jmdict.json").exists())

    def test_gives_up_after_three_tries_and_says_why(self):
        github = FakeGitHub(zipped({"jmdict-eng-9.9.9.json": "{}"}))
        github.failures = [urllib.error.URLError("no route")] * 3
        with self.assertRaisesRegex(SystemExit, "3 tries.*no route"):
            readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual([2, 4], self.waits)

    def test_tries_again_on_a_server_error_but_not_on_a_missing_release(self):
        github = FakeGitHub(zipped({"jmdict-eng-9.9.9.json": "{}"}))
        github.failures = [urllib.error.HTTPError("u", 502, "Bad Gateway", None, None)]
        readingsaudit.fetch(self.folder, opener=github)
        github = FakeGitHub(zipped({"jmdict-eng-9.9.9.json": "{}"}))
        github.failures = [urllib.error.HTTPError("u", 404, "Not Found", None, None)]
        with self.assertRaisesRegex(SystemExit, "404"):
            readingsaudit.fetch(self.folder, "1.2.3+20000101000000", opener=github)
        self.assertEqual(1, len(github.asked))

    def test_tries_again_when_github_asks_to_wait(self):
        github = FakeGitHub(zipped({"jmdict-eng-9.9.9.json": "{}"}))
        busy = urllib.error.HTTPError("u", 429, "Too Many Requests", None, io.BytesIO(b"wait"))
        github.failures = [busy]
        readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual(3, len(github.asked))
        self.assertEqual([2], self.waits)
        # The connection of the answer it didn't use is closed.
        self.assertTrue(busy.fp.closed)

    def test_tries_again_when_an_answer_is_cut_off(self):
        data = zipped({"jmdict-eng-9.9.9.json": '{"dictDate": "2000-01-01"}'})
        # The release cut short, then its body that http.client finds incomplete, then the zip cut short.
        github = FakeGitHub(data)
        github.cuts = ["short", "incomplete", None, "short"]
        readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual(5, len(github.asked))
        self.assertEqual([2, 4, 2], self.waits)
        self.assertEqual('{"dictDate": "2000-01-01"}', (self.folder / "jmdict.json").read_text())

    def test_tries_again_when_the_release_is_cut_inside_a_character(self):
        data = zipped({"jmdict-eng-9.9.9.json": "{}"})
        github = FakeGitHub(data)
        github.release["body"] = "語"
        github.cuts = ["split"]
        readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual(3, len(github.asked))
        self.assertEqual([2], self.waits)

    def test_says_the_download_was_cut_off_or_the_release_gives_a_wrong_size(self):
        data = zipped({"jmdict-eng-9.9.9.json": "{}"})
        github = FakeGitHub(data)
        github.release["assets"][1]["size"] = len(data) + 1
        with self.assertRaises(SystemExit) as stop:
            readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual(
            f"{DOWNLOAD}: failed 3 tries. The last: got {len(data)} bytes, and release {TAG} says"
            f" {ZIP_NAME} is {len(data) + 1}. Either the download was cut off, or the release gives a wrong size.",
            stop.exception.code)
        self.assertFalse((self.folder / "jmdict.json").exists())

    def test_gives_up_on_answers_cut_off_three_times_and_says_why(self):
        data = zipped({"jmdict-eng-9.9.9.json": "{}"})
        for cuts, said in [
            (["short"] * 3, r"releases/latest: failed 3 tries\. The last: its JSON is cut off or broken"),
            (["incomplete"] * 3, r"releases/latest: failed 3 tries\. The last: IncompleteRead\(0 bytes read, 10 more expected\)"),
            ([None] + ["short"] * 3, rf"{re.escape(ZIP_NAME)}: failed 3 tries\. The last: got {len(data) // 2} bytes, and release {re.escape(TAG)} says {re.escape(ZIP_NAME)} is {len(data)}\."),
        ]:
            github = FakeGitHub(data)
            github.cuts = cuts
            with self.subTest(said), self.assertRaisesRegex(SystemExit, said) as stop:
                readingsaudit.fetch(self.folder, opener=github)
            self.assertIsInstance(stop.exception.code, str)
            self.assertFalse((self.folder / "jmdict.json").exists())

    def test_reads_no_more_of_the_download_than_one_byte_past_its_size(self):
        data = zipped({"jmdict-eng-9.9.9.json": "{}"})
        github = FakeGitHub(data + b"x" * 1000)
        github.release["assets"][1]["size"] = len(data)
        with self.assertRaisesRegex(SystemExit, f"is {len(data) + 1} bytes or more"):
            readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual(len(data) + 1, github.answers[1].asked)

    def test_takes_no_zip_bigger_than_the_cap(self):
        github = FakeGitHub(zipped({"jmdict-eng-9.9.9.json": "{}"}))
        github.release["assets"][1]["size"] = readingsaudit.MAX_ZIP_BYTES + 1
        with self.assertRaisesRegex(SystemExit, "bigger than"):
            readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual(1, len(github.asked))

    def test_unzips_no_more_than_the_cap_whatever_the_zip_says(self):
        github = FakeGitHub(zipped({"jmdict-eng-9.9.9.json": "x" * 100}))
        with mock.patch.object(readingsaudit, "MAX_JSON_BYTES", 99), self.assertRaisesRegex(SystemExit, "more than 99 bytes"):
            readingsaudit.fetch(self.folder, opener=github)
        self.assertFalse((self.folder / "jmdict.json").exists())
        # A zip that says its file is small but unzips to more is stopped, and nothing is kept.
        data = bytearray(zipped({"jmdict-eng-9.9.9.json": "x" * 100}))
        with zipfile.ZipFile(io.BytesIO(bytes(data))) as archive:
            info = archive.infolist()[0]
        # The size in the central directory, 4 bytes at offset 24 of its entry.
        central = data.rindex(b"PK\x01\x02")
        data[central + 24:central + 28] = (10).to_bytes(4, "little")
        github = FakeGitHub(bytes(data))
        with mock.patch.object(readingsaudit, "MAX_JSON_BYTES", 99), self.assertRaisesRegex(SystemExit, "doesn't unzip: Bad CRC"):
            readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual(100, info.file_size)
        self.assertFalse((self.folder / "jmdict.json").exists())
        self.assertEqual(["runs"], left(self.folder))

    def test_two_fetches_at_once_write_no_one_file(self):
        self.folder.mkdir()
        # Another fetch, still writing where every fetch once wrote.
        (self.folder / "jmdict.json.part").write_text("another fetch")
        readingsaudit.fetch(self.folder, opener=FakeGitHub(zipped({"jmdict-eng-9.9.9.json": '{"dictDate": "2000-01-01"}'})))
        self.assertEqual("another fetch", (self.folder / "jmdict.json.part").read_text())
        self.assertEqual('{"dictDate": "2000-01-01"}', (self.folder / "jmdict.json").read_text())
        self.assertEqual(["jmdict.json", "jmdict.json.part", "runs"], left(self.folder))

    def test_keeps_the_jmdict_json_it_had_when_unzipping_fails(self):
        self.folder.mkdir()
        (self.folder / "jmdict.json").write_text('{"dictDate": "1999-01-01"}')
        data = bytearray(zipped({"jmdict-eng-9.9.9.json": "x" * 100}))
        central = data.rindex(b"PK\x01\x02")
        data[central + 24:central + 28] = (10).to_bytes(4, "little")
        with self.assertRaisesRegex(SystemExit, "doesn't unzip: Bad CRC"):
            readingsaudit.fetch(self.folder, opener=FakeGitHub(bytes(data)))
        self.assertEqual('{"dictDate": "1999-01-01"}', (self.folder / "jmdict.json").read_text())
        self.assertEqual(["jmdict.json", "runs"], left(self.folder))

    def test_takes_only_a_tag_jmdict_simplified_names_its_releases_with(self):
        for tag in ("9.9.9+20000101000000,x", "9.9.9+20000101000000`x`", "latest", "9.9.9+2000"):
            with self.subTest(tag):
                with self.assertRaisesRegex(SystemExit, "isn't a jmdict-simplified release tag"):
                    readingsaudit.fetch(self.folder, opener=FakeGitHub(zipped({"a.json": "{}"}), tag=tag))
                github = FakeGitHub(zipped({"a.json": "{}"}))
                with self.assertRaisesRegex(SystemExit, "isn't a jmdict-simplified release tag"):
                    readingsaudit.fetch(self.folder, tag, opener=github)
                self.assertEqual([], github.asked)
        self.assertFalse((self.folder / "jmdict.json").exists())

    def test_names_the_tag_for_the_workflow(self):
        output = self.folder.parent / "output"
        output.write_text("before=1\n")
        with mock.patch.dict(os.environ, {"GITHUB_OUTPUT": str(output)}):
            readingsaudit.fetch(self.folder, opener=FakeGitHub(zipped({"a.json": "{}"})))
        self.assertEqual(f"before=1\ntag={TAG}\n", output.read_text())

    def test_puts_the_newest_jmdict_eng_in_the_folder_when_it_is_what_the_release_says(self):
        github = FakeGitHub(zipped({"jmdict-eng-9.9.9.json": '{"dictDate": "2000-01-01"}'}))
        self.assertEqual(TAG, readingsaudit.fetch(self.folder, opener=github))
        self.assertEqual('{"dictDate": "2000-01-01"}', (self.folder / "jmdict.json").read_text())
        self.assertEqual([f"{readingsaudit.JMDICT_RELEASES}/latest", DOWNLOAD], [r.full_url for r in github.asked])
        self.assertIsNone(github.asked[0].get_header("Authorization"))

    def test_asks_for_the_release_of_a_tag_with_the_runners_token(self):
        github = FakeGitHub(zipped({"jmdict-eng-9.9.9.json": "{}"}))
        with mock.patch.dict(os.environ, {"GH_TOKEN": "fake-token"}):
            readingsaudit.fetch(self.folder, TAG, opener=github)
        self.assertEqual(f"{readingsaudit.JMDICT_RELEASES}/tags/9.9.9%2B20000101000000", github.asked[0].full_url)
        self.assertEqual("Bearer fake-token", github.asked[0].get_header("Authorization"))
        # The token is GitHub's API's, never sent with the download.
        self.assertIsNone(github.asked[1].get_header("Authorization"))

    def test_keeps_nothing_that_is_not_what_the_release_says(self):
        data = zipped({"jmdict-eng-9.9.9.json": "{}"})
        asset = {"name": ZIP_NAME, "size": len(data), "digest": "sha256:" + hashlib.sha256(data).hexdigest(),
                 "browser_download_url": DOWNLOAD}
        for assets, said in [
            ([], "has 0 jmdict-eng zips"),
            ([asset, {**asset, "name": f"jmdict-eng-{TAG}-again.json.zip"}], "has 2 jmdict-eng zips"),
            ([{**asset, "digest": None}], "gives no SHA-256"),
            ([{k: v for k, v in asset.items() if k != "digest"}], "gives no SHA-256"),
            ([{**asset, "browser_download_url": DOWNLOAD.replace("20000101000000", "19990101000000")}], "isn't under release"),
            ([{**asset, "size": len(data) + 1}], f"got {len(data)} bytes, and release {re.escape(TAG)} says {re.escape(ZIP_NAME)} is {len(data) + 1}"),
            ([{**asset, "digest": "sha256:" + "0" * 64}], "has sha256:"),
        ]:
            with self.subTest(said), self.assertRaisesRegex(SystemExit, said):
                readingsaudit.fetch(self.folder, opener=FakeGitHub(data, assets))
            self.assertFalse((self.folder / "jmdict.json").exists())

    def test_takes_the_download_with_the_tags_plus_as_it_is_or_escaped(self):
        data = zipped({"jmdict-eng-9.9.9.json": "{}"})
        github = FakeGitHub(data)
        github.release["assets"][1]["browser_download_url"] = DOWNLOAD.replace("%2B", "+")
        readingsaudit.fetch(self.folder, opener=github)
        self.assertEqual(DOWNLOAD.replace("%2B", "+"), github.asked[1].full_url)

    def test_wants_one_json_file_in_the_zip(self):
        for files, count in [({"a.json": "{}", "b.json": "{}"}, 2), ({"README.md": ""}, 0)]:
            with self.subTest(count), self.assertRaisesRegex(SystemExit, f"holds {count} JSON files"):
                readingsaudit.fetch(self.folder, opener=FakeGitHub(zipped(files)))

    def test_writes_jmdict_json_whatever_path_the_zip_gives(self):
        readingsaudit.fetch(self.folder, opener=FakeGitHub(zipped({"../../escape.json": "{}"})))
        self.assertEqual(["jmdict.json"], [p.name for p in self.folder.parent.rglob("*.json")])


def dated(folder, name, date):
    path = folder / name
    path.write_text("\n".join(readingsaudit.table_header(date, "9.9.9") + ["星空\tほしぞら"]) + "\n")
    return path


class TheirReading(unittest.TestCase):
    def test_the_kanji_takes_the_option_another_kanji_its_shortest_reading_and_kana_stays(self):
        # 今日は日曜: the option for 日曜 at 3-5, UtaTen's shortest for 今日 at 0-2, and は as written.
        others = [(0, 2, ["こんにち", "きょう"])]
        self.assertEqual("きょうはにちよう", readingsaudit.their_reading("今日は日曜", (0, 5), (3, 5), others, "にちよう"))

    def test_the_stretch_starts_and_ends_where_it_says(self):
        self.assertEqual("はにち", readingsaudit.their_reading("今日は日曜", (2, 4), (3, 4), [], "にち"))

    def test_the_letters_after_the_kanji_follow_it(self):
        self.assertEqual("にちようは", readingsaudit.their_reading("日曜は", (0, 3), (0, 2), [], "にちよう"))


def left(folder):
    """Everything in [folder], deep, by its path in it."""
    return sorted(str(path.relative_to(folder)) for path in folder.rglob("*"))


def held_shared(folder):
    """True when a step holds the audit shared: another reader gets in, and `run` waits."""
    with open(folder / "audit.lock", "a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
            return True
        return False


class Compare(unittest.TestCase):
    def test_pinned_lyrics_are_compared_without_counting_unmeasured_timing_or_chords(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            found = folder / "audit"
            found.mkdir()
            ordinary = {"kind": "other", "title": "Title", "artist": "Artist", "lyrics": "found",
                        "script": "JAPANESE", "utaten": "ordinary", "timed": False, "lines": []}
            pinned = {**ordinary, "kind": "oldkana", "title": "Historical title", "utatenPage": "pinned"}
            for name, report in (("ordinary", ordinary), ("pinned", pinned)):
                (found / f"{name}.json").write_text(json.dumps(report))
            with mock.patch("builtins.print"):
                readingsaudit.compare(folder, words=False)
            self.assertEqual({"no timing": ["Title / Artist"], "no chords": ["Title / Artist"]},
                             json.loads((folder / "missing.json").read_text()))

    def test_reads_the_audit_while_no_run_writes_it(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            (folder / "audit").mkdir()
            (folder / "audit" / "a.json").write_text(json.dumps({"kind": "other", "title": "T", "artist": "A", "lyrics": "none"}))
            loads, held = json.loads, []

            def read(text):
                held.append(held_shared(folder))
                return loads(text)
            with mock.patch("builtins.print"), mock.patch.object(readingsaudit.json, "loads", side_effect=read):
                readingsaudit.compare(folder, words=False)
            self.assertEqual([True], held)


class Age(unittest.TestCase):

    def setUp(self):
        self.folder = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.said = self.enterContext(mock.patch("builtins.print"))

    def test_passes_up_to_the_age_and_fails_past_it_naming_the_old_file(self):
        fresh = dated(self.folder, "fresh.txt", "2000-03-01")
        old = dated(self.folder, "old.txt", "2000-01-01")
        self.assertEqual(0, readingsaudit.age([fresh, old], datetime.date(2000, 3, 31), max_days=90))
        self.assertEqual(1, readingsaudit.age([fresh, old], datetime.date(2000, 4, 1), max_days=90))
        said = [call.args[0] for call in self.said.call_args_list]
        self.assertIn("old.txt: JMdict 2000-01-01, 91 days old", said)
        self.assertTrue(any(line.startswith("old.txt is older than 90 days") for line in said))
        self.assertFalse(any(line.startswith("fresh.txt is older") for line in said))

    def test_a_table_with_a_date_that_is_not_one_stops_the_check_and_says_so(self):
        path = dated(self.folder, "bad.txt", "2026-13-45")
        with self.assertRaisesRegex(SystemExit, "bad.txt has a JMdict date that is no date: 2026-13-45"):
            readingsaudit.age([path], datetime.date(2000, 1, 1))

    def test_a_table_with_no_date_stops_the_check(self):
        path = self.folder / "undated.txt"
        path.write_text("星空\tほしぞら\n")
        with self.assertRaisesRegex(SystemExit, "no JMdict date"):
            readingsaudit.age([path], datetime.date(2000, 1, 1))

    def test_the_committed_tables_have_a_date_the_check_reads(self):
        for path in (readingsaudit.TABLE, readingsaudit.OLD_KANA):
            self.assertIsInstance(readingsaudit.header_date(path), datetime.date)


class NoDowngrade(unittest.TestCase):
    """A remake never goes back to an older JMdict than the committed lists: the licence asks for the newest."""

    def setUp(self):
        self.folder = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(mock.patch("builtins.print"))
        self.committed = dated(self.folder, "committed.txt", "2000-02-01")
        jmdict = {"version": "9.9.9", "dictDate": "2000-01-01", "words": [entry([("星空", [])], [("ほしぞら", [], ["*"])])]}
        (self.folder / "jmdict.json").write_text(json.dumps(jmdict, ensure_ascii=False))

    def test_table_stops_on_an_older_jmdict_and_says_why(self):
        with mock.patch.object(readingsaudit, "TABLE", self.committed), mock.patch.object(readingsaudit, "run") as run, \
                self.assertRaisesRegex(SystemExit, "JMdict 2000-01-01 is older than the 2000-02-01 of committed.txt"):
            readingsaudit.table(self.folder)
        run.assert_not_called()
        self.assertFalse((self.folder / "listed.txt").exists())

    def test_oldkana_stops_on_an_older_jmdict_and_writes_nothing(self):
        with mock.patch.object(readingsaudit, "OLD_KANA", self.committed), \
                self.assertRaisesRegex(SystemExit, "newest version"):
            readingsaudit.oldkana(self.folder)
        self.assertIn("2000-02-01", self.committed.read_text())

    def test_the_same_or_a_newer_jmdict_goes_on(self):
        dated(self.folder, "committed.txt", "2000-01-01")
        with mock.patch.object(readingsaudit, "OLD_KANA", self.committed):
            readingsaudit.oldkana(self.folder)
        self.assertTrue(self.committed.read_text().startswith("# JMdict 2000-01-01, "))


# Runs a command with SIGHUP and SIGINT as a terminal gives them, whatever the test runner ignores (nohup, cmd &): an
# ignored signal stays ignored across exec, and exit_on_signals() keeps it so. The command keeps this process's PID.
AS_FROM_A_TERMINAL = [sys.executable, "-c", (
    "import os, signal, sys\n"
    "for number in (signal.SIGHUP, signal.SIGINT):\n"
    "    signal.signal(number, signal.SIG_DFL)\n"
    "os.execvp(sys.argv[1], sys.argv[1:])\n")]


class RunFolders(unittest.TestCase):
    """Each run folder goes, however its run ends: it holds songs' lines."""

    def setUp(self):
        self.folder = Path(self.enterContext(tempfile.TemporaryDirectory()))

    def start(self):
        """Another process in a run folder of its own, waiting as a run waits in line in gradle-box: it and its folder."""
        code = ("import sys, time; from pathlib import Path; import readingsaudit as a\n"
                "with a.job_folder(Path(sys.argv[1]), 'lines') as job:\n"
                "    (job / 'lines-job.json').write_text('songs')\n"
                "    print(job, flush=True)\n"
                "    time.sleep(60)\n")
        process = subprocess.Popen([sys.executable, "-c", code, str(self.folder)], cwd=Path(__file__).parent,
                                   stdout=subprocess.PIPE, text=True)
        self.addCleanup(process.stdout.close)
        self.addCleanup(process.wait)
        self.addCleanup(process.kill)
        return process, Path(process.stdout.readline().strip())

    def old(self, path):
        past = time.time() - readingsaudit.STALE_SECONDS - 1
        os.utime(path, (past, past))

    def test_sigterm_and_sighup_end_the_command_as_an_exit_and_stop_gradle_box_first(self):
        (self.folder / "jmdict.json").write_text(json.dumps({"version": "9.9.9", "dictDate": "2999-01-01", "words": []}))
        marks = Path(self.enterContext(tempfile.TemporaryDirectory()))
        # Gradle-box as it runs the build: on TERM it passes the stop on to podman, which takes a while to stop, and waits
        # for it. SIGKILL would run no trap, and the child would go on. The child names itself before its first beat, in
        # one rename, so the test never reads a name not there yet.
        fake = marks / "gradle-box.sh"
        fake.write_text("""trap 'echo term > "$MARKS/term"; sleep 0.5; kill "$(cat "$MARKS/child")"; wait; echo stopped > "$MARKS/stopped"; exit 143' TERM
(echo "$BASHPID" > "$MARKS/child.new"; mv "$MARKS/child.new" "$MARKS/child"
 for i in $(seq 600); do echo beat >> "$MARKS/beat"; sleep 0.05; done) &
wait
""")
        for number in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
            with self.subTest(number):
                for mark in marks.glob("[bcst]*"):
                    mark.unlink()
                process = subprocess.Popen([*AS_FROM_A_TERMINAL, sys.executable, readingsaudit.__file__, "table", "--gradle",
                                            f"bash {shlex.quote(str(fake))}"],
                                           env={**os.environ, "READINGSAUDIT_DIR": str(self.folder), "MARKS": str(marks)},
                                           stdout=subprocess.DEVNULL)
                self.addCleanup(process.wait)
                self.addCleanup(process.kill)
                waited = time.monotonic() + 30
                while not ((marks / "child").exists() and (marks / "beat").exists()) and time.monotonic() < waited:
                    time.sleep(0.01)
                child = int((marks / "child").read_text())
                self.addCleanup(subprocess.run, ["kill", "-9", str(child)], stderr=subprocess.DEVNULL, check=False)
                self.assertTrue(list(self.folder.glob("runs/table-*/listed.txt")))
                process.send_signal(number)
                self.assertEqual(128 + number, process.wait(timeout=30))
                # The command ends only once gradle-box has stopped.
                self.assertTrue((marks / "stopped").exists())
                beats = (marks / "beat").read_text()
                time.sleep(0.3)
                # Nothing of the build goes on after the command ends.
                self.assertEqual(beats, (marks / "beat").read_text())
                self.assertEqual(["jmdict.json", "runs"], left(self.folder))

    def test_a_folder_sigkill_left_goes_at_the_next_run_and_a_live_ones_stays(self):
        killed, gone = self.start()
        killed.kill()
        killed.wait(timeout=30)
        # SIGKILL runs nothing: the folder stays until a later run's sweep.
        self.assertTrue((gone / "lines-job.json").exists())
        live, waiting = self.start()
        # Just made by mkdtemp, held by no run yet.
        new = self.folder / "runs" / "golden-abcd1234"
        new.mkdir()
        # The audit's own folders and files, and a copy a person keeps by a name like a run's, stay whatever their age.
        (self.folder / "audit").mkdir()
        (self.folder / "lines-job.json").write_text("{}")
        (self.folder / "table-20261130").mkdir()
        for path in (gone, waiting, self.folder / "audit", self.folder / "lines-job.json", self.folder / "table-20261130"):
            self.old(path)
        with readingsaudit.job_folder(self.folder, "golden") as job:
            self.assertEqual(sorted([waiting.name, new.name, job.name]), sorted(path.name for path in (self.folder / "runs").iterdir()))
            self.assertEqual(["audit", "lines-job.json", "runs", "table-20261130"], sorted(path.name for path in self.folder.iterdir()))
        self.assertTrue((waiting / "lines-job.json").exists())
        live.kill()

    def test_sweep_skips_a_symlink_loop_and_a_fifo(self):
        for kind in ("symlink loop", "fifo"):
            with self.subTest(kind), tempfile.TemporaryDirectory() as base:
                runs = Path(base) / readingsaudit.RUNS
                runs.mkdir()
                stale = runs / "lines-stale"
                stale.mkdir()
                self.old(stale)
                if kind == "symlink loop":
                    (runs / "loop-a").symlink_to(runs / "loop-b")
                    (runs / "loop-b").symlink_to(runs / "loop-a")
                    kept = ["loop-a", "loop-b"]
                else:
                    fifo = runs / "pipe"
                    os.mkfifo(fifo)
                    self.old(fifo)
                    kept = ["pipe"]
                # Run in a child with a timeout first so a FIFO regression fails instead of hanging the suite.
                code = "import sys; from pathlib import Path; import readingsaudit as a; a.sweep(Path(sys.argv[1]))"
                ran = subprocess.run([sys.executable, "-c", code, str(runs)], cwd=Path(__file__).parent,
                                     capture_output=True, text=True, timeout=5, check=False)
                self.assertEqual(0, ran.returncode, ran.stderr)
                self.assertEqual(kept, sorted(path.name for path in runs.iterdir()))
                # Also run in this process now that we know the FIFO does not block.
                stale.mkdir()
                self.old(stale)
                readingsaudit.sweep(runs)
                self.assertEqual(kept, sorted(path.name for path in runs.iterdir()))


class StopChild(unittest.TestCase):

    def start_ignoring_child(self, marks, stop_seconds):
        """Runs songcheck under exit_on_signals() on a child that ignores TERM until SIGKILL."""
        # Traps TERM instead of ignoring it so the child records when stop_child asked it to stop, while going on.
        fake = marks / "gradle-box.sh"
        fake.write_text("""trap 'echo term > "$MARKS/term"' TERM
echo "$$" > "$MARKS/child.new"; mv "$MARKS/child.new" "$MARKS/child"
for i in $(seq 600); do echo beat >> "$MARKS/beat"; sleep 0.05; done
""")
        # Started as from a terminal, so the SIGHUP and Ctrl+C checks still send them when the test runner ignores them
        # (nohup, cmd &), as exit_on_signals() keeps a signal ignored.
        driver = ("import sys; from pathlib import Path; import readingsaudit as a\n"
                  "a.exit_on_signals()\n"
                  f"a.STOP_SECONDS = {stop_seconds}\n"
                  "a.songcheck(Path(sys.argv[1]), 'Some.Test', gradle='bash ' + sys.argv[2])\n")
        process = subprocess.Popen([*AS_FROM_A_TERMINAL, sys.executable, "-c", driver, str(marks), str(fake)],
                                   cwd=Path(__file__).parent, env={**os.environ, "MARKS": str(marks)},
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.addCleanup(process.wait)
        self.addCleanup(process.kill)
        waited = time.monotonic() + 30
        while not (marks / "child").exists() and time.monotonic() < waited:
            time.sleep(0.01)
        child = int((marks / "child").read_text())
        self.addCleanup(subprocess.run, ["kill", "-9", str(child)], stderr=subprocess.DEVNULL, check=False)
        return process, child

    def test_two_signals_together_still_stop_and_kill_the_child(self):
        for pair in ((signal.SIGTERM, signal.SIGHUP), (signal.SIGTERM, signal.SIGINT)):
            with self.subTest(pair), tempfile.TemporaryDirectory() as marks:
                process, child = self.start_ignoring_child(Path(marks), stop_seconds=1.0)
                started = time.monotonic()
                process.send_signal(pair[0])
                process.send_signal(pair[1])
                self.assertIn(process.wait(timeout=30), (128 + pair[0], 128 + pair[1]))
                self.assertGreaterEqual(time.monotonic() - started, 1.0)
                with self.assertRaises(ProcessLookupError):
                    os.kill(child, 0)

    def test_two_more_signals_while_a_child_stops_keep_the_kill_and_the_first_exit(self):
        for first in (signal.SIGTERM, signal.SIGINT):
            with self.subTest(first), tempfile.TemporaryDirectory() as marks:
                marks = Path(marks)
                process, child = self.start_ignoring_child(marks, stop_seconds=2.0)
                started = time.monotonic()
                process.send_signal(first)
                # Wait until stop_child has sent TERM, so both later signals land early in the 2 s wait.
                waited = time.monotonic() + 10
                while not (marks / "term").exists() and time.monotonic() < waited:
                    time.sleep(0.01)
                self.assertTrue((marks / "term").exists())
                for number in (signal.SIGTERM, signal.SIGINT):
                    time.sleep(0.05)
                    process.send_signal(number)
                # The first exit goes on, once the child that ignored the SIGTERM is killed at the deadline.
                self.assertEqual(128 + first, process.wait(timeout=30))
                self.assertGreaterEqual(time.monotonic() - started, 2.0)
                with self.assertRaises(ProcessLookupError):
                    os.kill(child, 0)

    def test_a_signal_started_ignored_stays_ignored(self):
        numbers = (signal.SIGTERM, signal.SIGHUP, signal.SIGINT)
        for number in numbers:
            # None is a handler set from C, which Python can't put back: the default goes back instead.
            was = signal.getsignal(number)
            self.addCleanup(signal.signal, number, signal.SIG_DFL if was is None else was)
        # nohup's SIGHUP, a background job's SIGINT, or any of them, stays ignored; the others end the command as an exit.
        for ignored in numbers:
            with self.subTest(ignored):
                for number in numbers:
                    signal.signal(number, signal.SIG_IGN if number == ignored else signal.SIG_DFL)
                readingsaudit.exit_on_signals()
                for number in numbers:
                    if number == ignored:
                        self.assertEqual(signal.SIG_IGN, signal.getsignal(number))
                    else:
                        self.assertTrue(callable(signal.getsignal(number)))

    def test_a_run_under_nohup_goes_on_when_its_terminal_closes(self):
        driver = ("import time; import readingsaudit as a\n"
                  "a.exit_on_signals()\n"
                  "print('ready', flush=True)\n"
                  "time.sleep(30)\n")
        process = subprocess.Popen([*AS_FROM_A_TERMINAL, "nohup", sys.executable, "-c", driver], cwd=Path(__file__).parent,
                                   stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
        self.addCleanup(process.stdout.close)
        self.addCleanup(process.wait)
        self.addCleanup(process.kill)
        self.assertEqual("ready\n", process.stdout.readline())
        process.send_signal(signal.SIGHUP)
        with self.assertRaises(subprocess.TimeoutExpired):
            process.wait(timeout=0.5)
        process.send_signal(signal.SIGTERM)
        self.assertEqual(128 + signal.SIGTERM, process.wait(timeout=10))

    def test_a_child_that_does_not_stop_when_asked_is_killed(self):
        child = subprocess.Popen(["bash", "-c", "trap '' TERM; echo ready; sleep 30"], stdout=subprocess.PIPE, text=True)
        self.addCleanup(child.stdout.close)
        self.addCleanup(child.kill)
        self.assertEqual("ready\n", child.stdout.readline())
        with mock.patch.object(readingsaudit, "STOP_SECONDS", 0.2):
            readingsaudit.stop_child(child)
        self.assertEqual(-signal.SIGKILL, child.returncode)


class AuditLock(unittest.TestCase):
    """audit/ holds what one checkout's code read: a run writes it alone, and the steps that read it wait for that run."""

    def test_a_run_holds_the_audit_alone(self):
        with tempfile.TemporaryDirectory() as folder:
            folder, held = Path(folder), []

            def songcheck(where, test, gradle):
                with open(where / "audit.lock", "a") as lock:
                    try:
                        fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
                    except BlockingIOError:
                        held.append(test)
                return 0
            with mock.patch.object(readingsaudit, "songcheck", side_effect=songcheck), self.assertRaises(SystemExit):
                readingsaudit.run(folder)
            self.assertEqual([readingsaudit.AUDIT_TEST], held)

    def test_a_step_that_reads_the_audit_waits_for_the_run_that_writes_it_and_a_run_for_the_steps(self):
        for alone, other, waits in ((False, fcntl.LOCK_EX, "finish writing"), (True, fcntl.LOCK_SH, "finish with")):
            with self.subTest(alone=alone), tempfile.TemporaryDirectory() as folder:
                folder, said, done = Path(folder), io.StringIO(), []
                (folder / "audit").mkdir()

                def step(folder=folder, alone=alone, done=done):
                    with readingsaudit.audit_held(folder, alone=alone):
                        done.append(True)
                with open(folder / "audit.lock", "a") as held, contextlib.redirect_stderr(said):
                    fcntl.flock(held, other)
                    waiting = threading.Thread(target=step)
                    waiting.start()
                    waited = time.monotonic() + 30
                    while not said.getvalue() and time.monotonic() < waited:
                        time.sleep(0.01)
                    self.assertEqual(f"Waiting for another audit to {waits} {folder / 'audit'}\n", said.getvalue())
                    self.assertEqual([], done)
                waiting.join(timeout=30)
                self.assertEqual([True], done)

    def test_a_step_with_no_audit_says_so(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder) / "none"
            with self.assertRaises(SystemExit) as stop:
                readingsaudit.compare(folder, words=False)
            self.assertEqual(f"no audit in {folder / 'audit'}", stop.exception.code)


class Run(unittest.TestCase):

    def gradle_command(self, *args, **kwargs):
        with mock.patch.object(readingsaudit.subprocess, "Popen", **{"return_value.wait.return_value": 3}) as call, self.assertRaises(SystemExit) as stop:
            readingsaudit.run(Path("/fake/folder"), "Some.Test", *args, **kwargs)
        self.assertEqual(3, stop.exception.code)
        self.assertEqual("/fake/folder", call.call_args.kwargs["env"]["SONGCHECK_DIR"])
        return call.call_args.args[0]

    def test_runs_gradle_in_the_box_unless_told_another_way(self):
        tail = [":app:songCheck", "-PsongcheckDir=/fake/folder", "-PsongcheckTest=Some.Test"]
        box = str(readingsaudit.ROOT / "scripts/gradle-box/gradle-box.sh")
        self.assertEqual(["nice", "-n", "10", box, "--max-workers=2", *tail], self.gradle_command())
        self.assertEqual(["nice", "-n", "10", "./gradlew", "--build-cache", *tail], self.gradle_command("./gradlew --build-cache"))


class DataDir(unittest.TestCase):
    """The audit lives where the agent cache's 3-day cleanup can't delete it, as the golden file names it."""

    def test_the_variable_wins(self):
        with mock.patch.dict(os.environ, {"READINGSAUDIT_DIR": "/somewhere"}):
            self.assertEqual(readingsaudit.data_dir(), Path("/somewhere"))

    def test_mr_keeps_it_in_its_data_disk_cache(self):
        with tempfile.TemporaryDirectory() as mr, mock.patch.dict(os.environ, {"READINGSAUDIT_DIR": ""}):
            self.assertEqual(readingsaudit.data_dir(Path(mr)), Path(mr) / "crosstune-anime-readings")

    def test_elsewhere_it_is_in_the_home_cache_not_the_agent_cache(self):
        with tempfile.TemporaryDirectory() as home, mock.patch.dict(os.environ, {"READINGSAUDIT_DIR": ""}):
            got = readingsaudit.data_dir(Path(home) / "no-such-disk", Path(home))
        self.assertEqual(got, Path(home) / ".cache" / "crosstune-anime-readings")

    def test_on_mr_by_default_it_is_in_the_data_disk_cache_not_the_agent_cache(self):
        def on_mr(path):
            return path in (Path("/mnt/data/cache"), Path("/mnt/data/agent-cache"))
        with mock.patch.object(Path, "is_dir", on_mr), mock.patch.dict(os.environ, {"READINGSAUDIT_DIR": ""}):
            self.assertEqual(readingsaudit.data_dir(), Path("/mnt/data/cache/crosstune-anime-readings"))


class AgentCache(unittest.TestCase):
    """What's thrown away after, such as main's checkout for `lines`, goes where the cleanup deletes what's left."""

    def test_mr_uses_its_data_disk_agent_cache(self):
        def on_mr(path):
            return path == Path("/mnt/data/agent-cache")
        with mock.patch.object(Path, "is_dir", on_mr), mock.patch.object(Path, "mkdir") as made:
            self.assertEqual(readingsaudit.agent_cache(), Path("/mnt/data/agent-cache"))
        made.assert_called_once_with(parents=True, exist_ok=True)

    def test_elsewhere_it_is_made_in_the_home_cache(self):
        with tempfile.TemporaryDirectory() as home:
            got = readingsaudit.agent_cache(Path(home) / "no-such-disk", Path(home))
            self.assertTrue(got.is_dir())
        self.assertEqual(got, Path(home) / ".cache" / "agent-cache")


class Main(unittest.TestCase):

    def test_passes_each_step_its_options(self):
        with mock.patch.object(readingsaudit, "data_dir", return_value=Path("/fake")):
            with mock.patch.object(readingsaudit, "table") as table:
                readingsaudit.main(["table", "--gradle", "./gradlew"])
            table.assert_called_once_with(Path("/fake"), "./gradlew")
            with mock.patch.object(readingsaudit, "run") as run:
                readingsaudit.main(["run"])
            run.assert_called_once_with(Path("/fake"), gradle=None)
            with mock.patch.object(readingsaudit, "fetch") as fetch:
                readingsaudit.main(["fetch", "--tag", TAG])
            fetch.assert_called_once_with(Path("/fake"), TAG)
            with mock.patch.object(readingsaudit, "age", return_value=1) as age, self.assertRaises(SystemExit) as stop:
                readingsaudit.main(["age"])
            self.assertEqual(1, stop.exception.code)
            self.assertEqual([readingsaudit.TABLE, readingsaudit.OLD_KANA, readingsaudit.OLD_KANA.with_name("shifted-words.txt"),
                              readingsaudit.OLD_KANA.with_name("common-split-words.txt"), readingsaudit.OLD_KANA.with_name(readingsaudit.MEANINGS)],
                                 age.call_args.args[0])



if __name__ == "__main__":
    unittest.main()
