#!/usr/bin/env python3
"""Makes the iOS app's texts from the Android app's, in every language it has, so each is written and translated once.

  python3 scripts/ios/texts.py apps/ios/Generated

apps/ios/texts.txt lists those the app uses. It writes Localizable.xcstrings with them, Phrase.swift, which names each so a
wrong name doesn't compile, and InfoPlist.xcstrings, with why iOS says the app asks for something.
"""

import json
import re
import sys
from pathlib import Path
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]
RESOURCES = ROOT / "app" / "src" / "main" / "res"
LIST = ROOT / "apps" / "ios" / "texts.txt"
# Why the app asks for something, by its key in Info.plist.
REASONS = {"NSAppleMusicUsageDescription": "player_follow_allow", "NSMicrophoneUsageDescription": "error_microphone"}
# What Apple calls a language, where Android's folder has another name for it.
TAGS = {"in": "id", "pt": "pt-BR", "zh-rCN": "zh-Hans", "zh-rTW": "zh-Hant"}
ESCAPE = re.compile(r'\\u([0-9a-fA-F]{4})|\\(.)|"', re.DOTALL)
PLACE = re.compile(r"%(\d+)\$s")


def plain(said: str) -> str:
    """A text as it's read, without Android's escapes."""
    def letter(escape: re.Match) -> str:
        code, kept = escape.groups()
        if code:
            return chr(int(code, 16))
        return "\n" if kept == "n" else kept or ""
    return ESCAPE.sub(letter, said.strip())


def for_apple(name: str, said: str) -> str:
    """A text with the places for what it names as Apple writes them."""
    text = PLACE.sub(r"%\1$@", said)
    if "%" in re.sub(r"%\d+\$@", "", text):
        raise SystemExit(f"{name} has something other than names in it: {said}")
    return text


def languages(resources: Path) -> dict[str, dict[str, str]]:
    """The texts of each language by their names, the languages by their tags at Apple's."""
    found = {}
    for file in sorted(resources.glob("values*/strings.xml")):
        folder = file.parent.name.removeprefix("values").removeprefix("-")
        texts = ElementTree.parse(file).getroot().iter("string")
        found[TAGS.get(folder, folder) or "en"] = {text.get("name"): plain("".join(text.itertext())) for text in texts}
    return found


def catalog(names: dict[str, str], said: dict[str, dict[str, str]]) -> dict:
    """A string catalog of the texts `names` gives for each key, which every language must have."""
    strings = {}
    for key, name in sorted(names.items()):
        missing = [tag for tag, texts in said.items() if name not in texts]
        if missing:
            raise SystemExit(f"{name} isn't in {', '.join(missing)}")
        units = {tag: {"stringUnit": {"state": "translated", "value": for_apple(name, texts[name])}} for tag, texts in said.items()}
        strings[key] = {"extractionState": "manual", "localizations": units}
    return {"sourceLanguage": "en", "strings": strings, "version": "1.0"}


def swift(names: list[str], english: dict[str, str]) -> str:
    """The names as Swift's."""
    def camel(name: str) -> str:
        first, *rest = name.split("_")
        return first + "".join(word.capitalize() for word in rest)
    cases = [f"  /// {' '.join(english[name].split())}\n  case {camel(name)} = \"{name}\"\n" for name in names]
    return "/// Something the app says, by its text in the Android app.\nenum Phrase: String, CaseIterable {\n" + "".join(cases) + "}\n"


def main(resources: Path, listed: Path, to: Path) -> None:
    names = [name for name in listed.read_text().split("\n") if name]
    said = languages(resources)
    to.mkdir(parents=True, exist_ok=True)
    for file, of in {"Localizable": {name: name for name in names}, "InfoPlist": REASONS}.items():
        text = json.dumps(catalog(of, said), ensure_ascii=False, indent=2)
        (to / f"{file}.xcstrings").write_text(text + "\n")
    (to / "Phrase.swift").write_text(swift(names, said["en"]))


if __name__ == "__main__":
    main(RESOURCES, LIST, Path(sys.argv[1]))
