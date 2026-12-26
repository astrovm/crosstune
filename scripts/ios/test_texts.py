import json
import re
import tempfile
import unittest
from collections import defaultdict
from pathlib import Path

import texts


class TextsTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)

    def write(self, folder: str, **said: str) -> None:
        (self.folder / folder).mkdir()
        rows = "".join(f'<string name="{name}">{text}</string>' for name, text in said.items())
        (self.folder / folder / "strings.xml").write_text(f"<resources>{rows}</resources>")

    def make(self, *names: str) -> Path:
        listed, to = self.folder / "texts.txt", self.folder / "made" / "here"
        listed.write_text("\n".join(names) + "\n")
        texts.main(self.folder, listed, to)
        return to

    def said(self, file: Path) -> dict:
        strings = json.loads(file.read_text())["strings"]
        return {key: {tag: one["stringUnit"]["value"] for tag, one in text["localizations"].items()} for key, text in strings.items()}

    def test_a_text_is_read_without_androids_escapes(self):
        for said, read in {
            r"Couldn\'t": "Couldn't", r"a\nb": "a\nb", r"1\u00A0/\u00A02": "1\u00a0/\u00a02", '" quoted "': " quoted ",
            "\n  around\n": "around", r"a\\b": r"a\b", r"\"x\"": '"x"',
        }.items():
            self.assertEqual(texts.plain(said), read)

    def test_every_language_says_each_text(self):
        reasons = {"player_follow_allow": "See", "error_microphone": "Hear"}
        self.write("values", open_in="Open in %1$s", unused="Unused", **reasons)
        for folder in ["values-in", "values-pt", "values-zh-rCN", "values-zh-rTW", "values-es"]:
            self.write(folder, open_in=f"%1$s <b>{folder}</b>", **reasons)
        (self.folder / "values-night").mkdir()
        made = self.make("open_in")
        self.assertEqual(self.said(made / "Localizable.xcstrings"), {"open_in": {
            "en": "Open in %1$@", "es": "%1$@ values-es", "id": "%1$@ values-in", "pt-BR": "%1$@ values-pt",
            "zh-Hans": "%1$@ values-zh-rCN", "zh-Hant": "%1$@ values-zh-rTW",
        }})
        asks = self.said(made / "InfoPlist.xcstrings")
        self.assertEqual({key: said["es"] for key, said in asks.items()},
                         {"NSAppleMusicUsageDescription": "See", "NSMicrophoneUsageDescription": "Hear"})
        self.assertEqual((made / "Phrase.swift").read_text(),
                         "/// Something the app says, by its text in the Android app.\nenum Phrase: String, CaseIterable {\n"
                         "  /// Open in %1$s\n  case openIn = \"open_in\"\n}\n")

    def test_a_text_that_can_not_be_said_stops_it(self):
        self.write("values", count="%1$d songs", percent="100%", only="Here")
        self.write("values-es", count="%1$d", percent="100%")
        for name, why in {"count": "count has something other than names", "percent": "percent has something", "only": "only isn't in es"}.items():
            with self.assertRaisesRegex(SystemExit, why):
                self.make(name)


class AppTest(unittest.TestCase):
    """The app's own texts, from the Android app as it is."""

    def test_the_app_says_everything_in_sixteen_languages(self):
        with tempfile.TemporaryDirectory() as to:
            texts.main(texts.RESOURCES, texts.LIST, Path(to))
            for file in ["Localizable", "InfoPlist"]:
                strings = json.loads((Path(to) / f"{file}.xcstrings").read_text())["strings"]
                self.assertTrue(strings)
                self.assertEqual({tuple(sorted(text["localizations"])) for text in strings.values()}, {(
                    "de", "en", "es", "fr", "hi", "id", "it", "ja", "ko", "nl", "pl", "pt-BR", "ru", "tr", "zh-Hans", "zh-Hant",
                )})

    def test_the_app_says_each_of_them(self):
        app = "".join(
            file.read_text() for folder in ["App", "Share", "Shared"] for file in (texts.LIST.parent / folder).rglob("*.swift")
        )
        names = re.findall(r"case (\w+) =", texts.swift(texts.LIST.read_text().split(), defaultdict(str)))
        self.assertEqual([name for name in names if not re.search(rf"\.{name}\b", app)], [])

    def test_the_list_is_in_order_and_names_each_once(self):
        names = texts.LIST.read_text().split()
        self.assertEqual(names, sorted(set(names)))


if __name__ == "__main__":
    unittest.main()
