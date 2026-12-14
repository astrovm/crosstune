#!/usr/bin/env python3
"""Checks the readings (furigana) Crosstune shows on Japanese songs against how the songs are sung.

  python3 scripts/readingsaudit/readingsaudit.py songs     # the songs below, as SongCheck's songs.json
  python3 scripts/readingsaudit/readingsaudit.py run       # the app's lyrics, timing, chords and readings on each, through gradle-box, into this checkout's audit
  python3 scripts/readingsaudit/readingsaudit.py run --shared   # the same into the shared audit/ that `lines` reads and the golden file names: a new audit
  python3 scripts/readingsaudit/readingsaudit.py compare   # each word's reading against UtaTen's ruby; numbers, and the wrong ones by cause
  python3 scripts/readingsaudit/readingsaudit.py compare --words   # every wrong word too, with its song: for a person to read, not to publish
  python3 scripts/readingsaudit/readingsaudit.py compare --before before   # and what changed since a run kept in that folder: cp -r the audit `run` named before
  python3 scripts/readingsaudit/readingsaudit.py table     # remake the app's jmdict-readings.txt from jmdict.json, through gradle-box
  python3 scripts/readingsaudit/readingsaudit.py golden    # lock every reading right today into readings-golden.tsv, through gradle-box; a row already there stays
  python3 scripts/readingsaudit/readingsaudit.py golden --accept WORD KANA   # and drop the lock on WORD read as KANA, when that change is on purpose
  python3 scripts/readingsaudit/readingsaudit.py lines     # every audit line read whole by origin/main's code and HEAD's, as the app shows it; anything right that changes fails it. Before merging a readings change
  python3 scripts/readingsaudit/readingsaudit.py hole      # how many right readings the golden file guards on every wider stretch of their line, and how many a break on the whole line slips past; --golden FILE, again for more
  python3 scripts/readingsaudit/readingsaudit.py oldkana   # remake the app's kana and shifted-word tables from jmdict.json
  python3 scripts/readingsaudit/readingsaudit.py fetch     # put the newest jmdict-eng in the folder as jmdict.json; --tag TAG for another
  python3 scripts/readingsaudit/readingsaudit.py age       # fail when either file's JMdict is older than MAX_AGE_DAYS; the release runs it

`table --gradle "./gradlew --build-cache"` runs Gradle as given instead of through gradle-box, as the
JMdict workflow does on a runner. EDRDG's licence asks for a way to update JMdict's data regularly from
its newest version: the JMdict workflow runs fetch, table and oldkana each month.

Songs' words are people's, so everything goes in a cache, never in the repo: $READINGSAUDIT_DIR, or
/mnt/data/cache/crosstune-anime-readings, or ~/.cache/crosstune-anime-readings. Not the agent cache: its cleanup
deletes a folder left 3 days, and the golden file names the audit by its lines, so one made again is a new audit.
`run` looks each song's words up once (found/), and works the readings out again each time, so a
change to them is measured on the same words; UtaTen's pages are kept (http/) and asked a second apart.
What `run` writes depends on the checkout's code, so each checkout has its own audit, in audits/, named by the
checkout's folder: `golden`, `hole` and `compare` read that one, never another checkout's. `lines` reads the shared
audit/ instead, as the golden file names it by its hash and every checkout's `lines` must read the same lines;
`run --shared` makes it. A run writes a new folder in runs/ and puts it in place only once every song is in it, so a
run stopped part way leaves the audit it had. Putting it in place holds its lock alone, and a step that reads an
audit holds it shared, so no step reads part of one run and part of another. `run` also removes the audits of
checkouts whose folder runs have found missing for 14 days, and audit unused as long, a worktree moved or removed.
Each lines, golden, table and fetch run keeps its job in a folder of its own in runs/, removed after; a run
removes what a stopped one left there. Only the script writes in runs/: keep copies, like `before`, out of it.
The truth is UtaTen's ruby, the kana it writes over each kanji as it's sung, on the page the app
itself finds; a song UtaTen doesn't have has none, and isn't counted. `compare` wants `jmdict.json`
in the folder (jmdict-eng from github.com/scriptin/jmdict-simplified) to tell a word read another
way the dictionary knows from one sung as another word; without it, those two causes are one.
Four songs in old kana are read from their UtaTen pages, which keep the original spelling, and the
word sheet for おもひで is locked in the golden file as おもいで, with its romaji and empty ruby fields: the ruby over
the kanji around it lets `lines` check the romaji of its whole line.
Lines with no ruby are checked against Sudachi with its full dictionary instead, as weaker evidence,
when the folder has a venv with it: uv venv venv && VIRTUAL_ENV=venv uv pip install sudachipy sudachidict_full
"""
import argparse
import contextlib
import datetime
import fcntl
import hashlib
import http.client
import io
import itertools
import json
import os
import re
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def data_dir(mr=Path("/mnt/data/cache"), home=None):
    if os.environ.get("READINGSAUDIT_DIR"):
        return Path(os.environ["READINGSAUDIT_DIR"])
    return (mr if mr.is_dir() else (home or Path.home()) / ".cache") / "crosstune-anime-readings"


def agent_cache(mr=Path("/mnt/data/agent-cache"), home=None):
    """Where a folder that's thrown away after goes, such as main's checkout for `lines`: not next to the audit, so
    one a killed run leaves is deleted by the agent cache's cleanup, not kept for good."""
    folder = mr if mr.is_dir() else (home or Path.home()) / ".cache" / "agent-cache"
    folder.mkdir(parents=True, exist_ok=True)
    return folder


# Well-known songs, kanji-heavy, across decades: anime openings and endings, city pop, and the rest.
SONGS = {
    "anime": [
        ("残酷な天使のテーゼ", "高橋洋子"), ("魂のルフラン", "高橋洋子"), ("タッチ", "岩崎良美"), ("CHA-LA HEAD-CHA-LA", "影山ヒロノブ"),
        ("愛をとりもどせ!!", "クリスタルキング"), ("ムーンライト伝説", "DALI"), ("宇宙戦艦ヤマト", "ささきいさお"), ("銀河鉄道999", "ゴダイゴ"),
        ("炎のたからもの", "ボビー"), ("悲しみよこんにちは", "斉藤由貴"), ("微笑みの爆弾", "馬渡松子"), ("ゆずれない願い", "田村直美"),
        ("君をのせて", "井上あずみ"), ("風の谷のナウシカ", "安田成美"), ("もののけ姫", "米良美一"), ("いつも何度でも", "木村弓"),
        ("アンバランスなKissをして", "高橋ひろ"), ("Butter-Fly", "和田光司"), ("そばかす", "JUDY AND MARY"), ("1/3の純情な感情", "SIAM SHADE"),
        ("only my railgun", "fripSide"), ("紅蓮の弓矢", "Linked Horizon"), ("心臓を捧げよ!", "Linked Horizon"), ("紅蓮華", "LiSA"),
        ("炎", "LiSA"), ("残響散歌", "Aimer"), ("アイドル", "YOASOBI"), ("祝福", "YOASOBI"), ("KICK BACK", "米津玄師"),
        ("unravel", "TK from 凛として時雨"), ("シルエット", "KANA-BOON"), ("ブルーバード", "いきものがかり"), ("GO!!!", "FLOW"),
        ("遥か彼方", "ASIAN KUNG-FU GENERATION"), ("創聖のアクエリオン", "AKINO"), ("鳥の詩", "Lia"), ("secret base ～君がくれたもの～", "ZONE"),
        ("コネクト", "ClariS"), ("君の知らない物語", "supercell"), ("打上花火", "DAOKO × 米津玄師"), ("前前前世", "RADWIMPS"),
        ("SPECIALZ", "King Gnu"), ("青のすみか", "キタニタツヤ"), ("勇者", "YOASOBI"), ("晴る", "ヨルシカ"), ("オトノケ", "Creepy Nuts"),
        ("IRIS OUT", "米津玄師"), ("メリッサ", "ポルノグラフィティ"), ("めぐりあい", "井上大輔"), ("Get Wild", "TM NETWORK"),
        ("君が好きだと叫びたい", "BAAD"), ("世界が終るまでは…", "WANDS"), ("CAT'S EYE", "杏里"), ("さんぽ", "井上あずみ"),
    ],
    "citypop": [
        ("プラスティック・ラブ", "竹内まりや"), ("真夜中のドア〜stay with me", "松原みき"), ("夜空のイヤリング", "八神純子"),
        ("二人だけのセレモニー", "岡田有希子"), ("みずいろの雨", "八神純子"), ("RIDE ON TIME", "山下達郎"), ("クリスマス・イブ", "山下達郎"),
        ("SPARKLE", "山下達郎"), ("悲しみがとまらない", "杏里"), ("オリビアを聴きながら", "杏里"), ("都会", "大貫妙子"), ("4:00A.M.", "大貫妙子"),
        ("少女A", "中森明菜"), ("飾りじゃないのよ涙は", "中森明菜"), ("DESIRE -情熱-", "中森明菜"), ("September", "竹内まりや"),
        ("駅", "竹内まりや"), ("不思議なピーチパイ", "竹内まりや"), ("Mr.サマータイム", "サーカス"), ("Telephone Number", "大橋純子"),
        ("シルエット・ロマンス", "大橋純子"), ("恋人がサンタクロース", "松任谷由実"), ("中央フリーウェイ", "荒井由実"),
        ("やさしさに包まれたなら", "荒井由実"), ("ルージュの伝言", "荒井由実"), ("君は天然色", "大滝詠一"), ("恋するカレン", "大滝詠一"),
        ("Woman \"Wの悲劇\"より", "薬師丸ひろ子"), ("くちびるNetwork", "岡田有希子"), ("Midnight Pretenders", "亜蘭知子"),
    ],
    "other": [
        ("丸の内サディスティック", "椎名林檎"), ("ギブス", "椎名林檎"), ("本能", "椎名林檎"), ("Lemon", "米津玄師"), ("感電", "米津玄師"),
        ("夜に駆ける", "YOASOBI"), ("群青", "YOASOBI"), ("名もなき詩", "Mr.Children"), ("innocent world", "Mr.Children"),
        ("First Love", "宇多田ヒカル"), ("Automatic", "宇多田ヒカル"), ("花束を君に", "宇多田ヒカル"), ("川の流れのように", "美空ひばり"),
        ("愛燦燦", "美空ひばり"), ("津軽海峡・冬景色", "石川さゆり"), ("天城越え", "石川さゆり"), ("北国の春", "千昌夫"),
        ("千本桜", "黒うさP"), ("ロキ", "みきとP"), ("メルト", "ryo (supercell)"), ("砂の惑星", "ハチ"), ("マリーゴールド", "あいみょん"),
        ("裸の心", "あいみょん"), ("白日", "King Gnu"), ("Pretender", "Official髭男dism"), ("Subtitle", "Official髭男dism"),
        ("ドライフラワー", "優里"), ("うっせぇわ", "Ado"), ("唱", "Ado"), ("天体観測", "BUMP OF CHICKEN"), ("小さな恋のうた", "MONGOL800"),
        ("ハナミズキ", "一青窈"), ("涙そうそう", "夏川りみ"), ("さくら(独唱)", "森山直太朗"), ("世界に一つだけの花", "SMAP"),
        ("TSUNAMI", "サザンオールスターズ"), ("ロビンソン", "スピッツ"), ("春よ、来い", "松任谷由実"), ("雪の華", "中島美嘉"),
        ("ライラック", "Mrs. GREEN APPLE"), ("晩餐歌", "tuki."), ("アイネクライネ", "米津玄師"),
    ],
    # Use these UtaTen pages as the text as well as the ruby. Other services may write the kana in their modern form.
    "oldkana": [
        ("ふるさとの山に向ひて", "新井満", "jb10704025"),
        ("我れは梔子", "林原めぐみ", "ya16020389"),
        ("都会の夏の夜", "サンタラ", "yb16072004"),
        ("春さんゑ", "真壁寂室", "mi23083032"),
    ],
}


def songs(folder):
    out = []
    for kind, listed in SONGS.items():
        for number, (title, artist, *page) in enumerate(listed, 1):
            song = {"id": f"{kind}-{number:02d}", "kind": kind, "title": title, "artist": artist}
            if page:
                song["utatenPage"] = page[0]
            out.append(song)
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "songs.json").write_text(json.dumps(out, ensure_ascii=False, indent=1))
    print(f"{len(out)} songs in {folder / 'songs.json'}: " + ", ".join(f"{k} {len(v)}" for k, v in SONGS.items()))


# Kanji forms and kana JMdict marks as rarely used, irregular, outdated or for search only: not how lyrics write or sing a word.
ODD_FORMS = {"iK", "oK", "sK"}
ODD_KANA = {"ik", "ok", "rk", "sk"}


def listed_candidates(words):
    """Unambiguous JMdict forms with two or more kanji, or one kanji followed by る or るる."""
    readings = defaultdict(set)
    for entry in words:
        for kanji in entry["kanji"]:
            form = kanji["text"]
            if set(kanji["tags"]) & ODD_FORMS:
                continue
            readings[form] |= {hiragana(k["text"]) for k in entry["kana"]
                               if ("*" in k["appliesToKanji"] or form in k["appliesToKanji"]) and not set(k["tags"]) & ODD_KANA}
    return {form: next(iter(kana)) for form, kana in sorted(readings.items())
            if len(kana) == 1 and is_han(form[0]) and (sum(map(is_han, form)) >= 2 or form[1:] in ("る", "るる"))
            and all(is_han(c) or "ぁ" <= c <= "ゖ" or "ァ" <= c <= "ヶ" or c == "ー" for c in form)}


JMDICT_URL = "https://www.edrdg.org/dokuwiki/doku.php?id=wiki_index.php_jmdict-edict_dictionary_project"
EDRDG_LICENCE_URL = "https://www.edrdg.org/edrdg/licence.html"
CC_BY_SA_URL = "https://creativecommons.org/licenses/by-sa/4.0/"


def table_header(date, version):
    """The table's header: where its words come from, their licence and how they were changed, as CC BY-SA 4.0 asks."""
    return [f"# JMdict {date}, by the Electronic Dictionary Research and Development Group, {JMDICT_URL}",
            f"# through jmdict-simplified {version}. Licensed under CC BY-SA 4.0, {CC_BY_SA_URL}",
            f"# as the Group's licence asks, {EDRDG_LICENCE_URL}",
            "# Changed: words it reads one way, with two or more kanji or one kanji followed by る or るる,",
            "# kept where Crosstune reads them otherwise.",
            "# Made by scripts/readingsaudit/readingsaudit.py table."]


def kana_lookup(entry, kana):
    """The usual written form, or the kana when JMdict normally writes it that way."""
    if any("uk" in sense.get("misc", []) for sense in entry.get("sense", [])):
        return kana["text"]
    forms = [k["text"] for k in entry["kanji"] if not set(k["tags"]) & ODD_FORMS
             and ("*" in kana["appliesToKanji"] or k["text"] in kana["appliesToKanji"])]
    common = [k["text"] for k in entry["kanji"] if k.get("common") and k["text"] in forms]
    return (common or forms or [kana["text"]])[0]


def small_kana(words):
    """Common kana words with a small kana, for the tokenizer's search."""
    found = defaultdict(set)
    for entry in words:
        for kana in entry["kana"]:
            text = kana["text"]
            if (kana.get("common") and any(c in "ゃゅょっぁぃぅぇぉゎ" for c in text[1:])
                    and all("ぁ" <= c <= "ゖ" for c in text) and not set(kana["tags"]) & ODD_KANA):
                found[text].add(kana_lookup(entry, kana))
    return {kana: next(iter(forms)) if len(forms) == 1 else kana for kana, forms in sorted(found.items())}


def kana_adjectives(words):
    """Kana adjectives and their written forms, offered to IPADIC before な."""
    found = defaultdict(set)
    for entry in words:
        if not any("adj-na" in s.get("partOfSpeech", []) and "uk" in s.get("misc", []) for s in entry.get("sense", [])):
            continue
        for kana in entry["kana"]:
            text = kana["text"]
            if not text or not all("ぁ" <= c <= "ゖ" for c in text) or set(kana["tags"]) & ODD_KANA:
                continue
            found[text].update(k["text"] for k in entry["kanji"]
                               if "*" in kana["appliesToKanji"] or k["text"] in kana["appliesToKanji"])
    return {kana: sorted(forms) for kana, forms in sorted(found.items()) if forms}


def shifted_nouns(words):
    """Common nouns and pronouns in -ae, with their common written form."""
    found = defaultdict(set)
    for entry in words:
        for kana in entry["kana"]:
            text = kana["text"]
            if not kana.get("common") or len(text) < 3 or text[-1] != "え" or text[-2] not in "あかがさざただなはばぱまやらわ":
                continue
            for kanji in entry["kanji"]:
                written = kanji["text"]
                if not kanji.get("common") or ("*" not in kana["appliesToKanji"] and written not in kana["appliesToKanji"]):
                    continue
                if any(set(s.get("partOfSpeech", [])) & {"n", "pn"} and
                       ("*" in s.get("appliesToKana", ["*"]) or text in s["appliesToKana"]) and
                       ("*" in s.get("appliesToKanji", ["*"]) or written in s["appliesToKanji"])
                       for s in entry.get("sense", [])):
                    found[text].add(written)
    return {kana: next(iter(forms)) for kana, forms in sorted(found.items()) if len(forms) == 1}


def common_split_words(words):
    """Common forms of verbs, to recognize a real verb in a shifted split."""
    return sorted({form["text"] for entry in words
                   if any(any(pos.startswith("v") for pos in sense.get("partOfSpeech", []))
                          for sense in entry.get("sense", []))
                   for form in entry["kana"] + entry["kanji"] if form.get("common")})


# The kana before an adjective's い that a shifted ending can change: ざ in うざい, said うぜえ, or む in さむい, said さみい.
SHIFTING_KANA = "かこがごさそざぞたとだどなのはほばぼぱぽまもらろわやよくぐすずつぬふぶぷむる"


def shifted_adjectives(words):
    """Colloquial and slang い adjectives JMdict writes in kana, which IPADIC can lack: うざい, ださい."""
    found = set()
    for entry in words:
        for sense in entry.get("sense", []):
            misc = set(sense.get("misc", []))
            if "adj-i" not in sense.get("partOfSpeech", []) or not misc & {"col", "sl"} or (entry["kanji"] and "uk" not in misc):
                continue
            for kana in entry["kana"]:
                text = kana["text"]
                if ("*" in sense.get("appliesToKana", ["*"]) or text in sense["appliesToKana"]) and len(text) >= 3 and \
                        text[-1] == "い" and text[-2] in SHIFTING_KANA and all("ぁ" <= c <= "ゖ" for c in text) and \
                        not set(kana["tags"]) & ODD_KANA:
                    found.add(text)
    return sorted(found)


def old_kana(words):
    """The words in kana a word in old kana may be today, {kana: lookup}, and the words in kana with ひ, ふ or ほ after their first kana.

    The first are JMdict's common words with い, う or お after their first kana, おもいで, but adjectives, each looked up as its usual form,
    思い出, or as its kana when it's usually written so or JMdict has more than one common word for it. The second are
    every word JMdict has that's written so today, おひる or くふう, not archaic: written there, it's no old spelling.
    """
    looked_up = defaultdict(set)
    modern = set()
    for entry in words:
        senses = entry.get("sense", [])
        archaic = bool(senses) and all(set(sense.get("misc", [])) & {"arch", "obs"} for sense in senses)
        for kana in entry["kana"]:
            text = kana["text"]
            if set(kana["tags"]) & ODD_KANA or not text or not all("ぁ" <= c <= "ゖ" for c in text):
                continue
            if any(c in "ひふほ" for c in text[1:]) and not archaic:
                modern.add(text)
            # An adjective's い was never ひ, 古い is ふるし: ふるひ is 降る日.
            adjective = any("adj-i" in sense.get("partOfSpeech", []) for sense in senses)
            if kana.get("common") and any(c in "いうお" for c in text[1:]) and not adjective:
                looked_up[text].add(kana_lookup(entry, kana))
    return {kana: next(iter(lookups)) if len(lookups) == 1 else kana for kana, lookups in sorted(looked_up.items())}, sorted(modern)


MEANING_SENSES = 3


def reading_meanings(words):
    """{written: {reading: glosses}} for written forms with two or more common readings that are different JMdict
    entries, different words, 印 いん a seal and 印 しるし a mark: each of its readings with the first gloss of each of
    its first [MEANING_SENSES] senses that hold for both, 日 にち "Sunday; day". A form read one word's ways, or with one
    common reading, is usually left out, as 重なる is: a translator gets it right from the form. Keep 上手 and
    一枚上手 for comparisons even though JMdict marks only じょうず common. A pair two entries share takes a
    common one first, then the first listed."""
    best = {}
    for order, entry in enumerate(words):
        for kanji in entry["kanji"]:
            written = kanji["text"]
            if set(kanji["tags"]) & ODD_FORMS:
                continue
            for kana in entry["kana"]:
                if set(kana["tags"]) & ODD_KANA or not ("*" in kana["appliesToKanji"] or written in kana["appliesToKanji"]):
                    continue
                senses = [s for s in entry.get("sense", []) if ("*" in s.get("appliesToKanji", ["*"]) or written in s["appliesToKanji"])
                          and ("*" in s.get("appliesToKana", ["*"]) or kana["text"] in s["appliesToKana"]) and s.get("gloss")]
                if not senses:
                    continue
                glosses = list(dict.fromkeys(s["gloss"][0]["text"] for s in senses[:MEANING_SENSES]))
                # Asked alone, these nouns came back as verbs: 店 became "almacenar" in Spanish.
                # A second gloss already gives context. Keep verbs and uncountable nouns as written.
                if (len(glosses) == 1 and glosses[0] in {"chill", "sign", "store"}
                        and {"n", "n-suf"}.intersection(senses[0].get("partOfSpeech", []))):
                    glosses[0] = "a " + glosses[0]
                key = (written, hiragana(kana["text"]))
                common = bool(kanji.get("common") and kana.get("common"))
                if key not in best or (not common, order) < (not best[key][0], best[key][1]):
                    best[key] = (common, order, glosses)
    found = defaultdict(dict)
    for (written, reading), picked in best.items():
        found[written][reading] = picked
    return {written: {reading: glosses for reading, (_, _, glosses) in sorted(readings.items())}
            for written, readings in sorted(found.items())
            if written in {"上手", "一枚上手"} or len({order for common, order, _ in readings.values() if common}) > 1}


def meanings_header(date, version):
    """jmdict-meanings.txt's header: where its words come from, their licence and how they were changed, as CC BY-SA 4.0 asks."""
    return [f"# JMdict {date}, by the Electronic Dictionary Research and Development Group, {JMDICT_URL}",
            f"# through jmdict-simplified {version}. Licensed under CC BY-SA 4.0, {CC_BY_SA_URL}",
            f"# as the Group's licence asks, {EDRDG_LICENCE_URL}",
            "# Changed: written forms with two or more common readings that are different words, plus 上手 and",
            f"# 一枚上手 for comparisons. Each reading has the first gloss of each of its first {MEANING_SENSES} senses,",
            "# tab-separated. A few lone nouns have an added article to keep a translator from reading them as verbs.",
            "# Made by scripts/readingsaudit/readingsaudit.py oldkana."]


def old_kana_header(date, version):
    """old-kana.txt's header: where its words come from, their licence and how they were changed, as CC BY-SA 4.0 asks."""
    return [f"# JMdict {date}, by the Electronic Dictionary Research and Development Group, {JMDICT_URL}",
            f"# through jmdict-simplified {version}. Licensed under CC BY-SA 4.0, {CC_BY_SA_URL}",
            f"# as the Group's licence asks, {EDRDG_LICENCE_URL}",
            "# Changed: only the common words in kana with い, う or お after their first kana, each with how it's looked up,",
            "# then the words in kana with ひ, ふ or ほ after their first kana, which are no old spelling,",
            "# + entries are common words with small kana, and ~ entries are kana adjectives with written forms, for search.",
            "# Made by scripts/readingsaudit/readingsaudit.py oldkana."]


def oldkana(folder):
    """Writes the app's kana and shifted-word tables from JMdict: see old_kana."""
    jmdict = json.loads((folder / "jmdict.json").read_text())
    no_downgrade(jmdict["dictDate"], OLD_KANA)
    no_downgrade(jmdict["dictDate"], OLD_KANA.with_name("shifted-words.txt"))
    no_downgrade(jmdict["dictDate"], OLD_KANA.with_name("common-split-words.txt"))
    ambiguous = OLD_KANA.with_name("ambiguous-readings.txt")
    no_downgrade(jmdict["dictDate"], ambiguous)
    no_downgrade(jmdict["dictDate"], OLD_KANA.with_name(MEANINGS))
    today, modern = old_kana(jmdict["words"])
    meanings = reading_meanings(jmdict["words"])
    rows = ["\t".join([written, reading, *glosses]) for written, readings in meanings.items() for reading, glosses in readings.items()]
    OLD_KANA.with_name(MEANINGS).write_text("\n".join(meanings_header(jmdict["dictDate"], jmdict["version"]) + rows) + "\n")
    header = old_kana_header(jmdict["dictDate"], jmdict["version"])
    small = small_kana(jmdict["words"])
    adjectives = kana_adjectives(jmdict["words"])
    shifted = shifted_nouns(jmdict["words"])
    shifted_adjective = shifted_adjectives(jmdict["words"])
    OLD_KANA.with_name("common-split-words.txt").write_text(
        "\n".join(header[:3] + ["# Changed: common verb forms, for shifted-word boundaries.",
                                "# Made by scripts/readingsaudit/readingsaudit.py oldkana."] +
                  common_split_words(jmdict["words"])) + "\n")
    OLD_KANA.with_name("shifted-words.txt").write_text("\n".join(header[:3] + ["# Common nouns and pronouns in -ae, with their common written form,",
                            "# then ~ colloquial and slang い adjectives in kana, for IPADIC, which lacks some.",
                            "# Made by scripts/readingsaudit/readingsaudit.py oldkana."] +
                            [f"{kana}\t{written}" for kana, written in shifted.items()] +
                            [f"~{kana}" for kana in shifted_adjective]) + "\n")
    OLD_KANA.write_text("\n".join(header + [f"{kana}\t{lookup}" for kana, lookup in today.items()] + modern
                                   + [f"+{kana}\t{lookup}" for kana, lookup in small.items()]
                                   + [f"~{kana}\t" + "\t".join(forms) for kana, forms in adjectives.items()]) + "\n")
    write_ambiguous(jmdict, ambiguous)
    print(f"{len(today)} words today and {len(modern)} modern words in {OLD_KANA}; {len(small)} small-kana words for search;"
          f" {len(meanings)} words read with other meanings in {MEANINGS}")


def ambiguous_readings(words):
    """Common readings of forms with kanji then kana, only where the kanji can read more than one way."""
    by_head = defaultdict(lambda: defaultdict(set))
    for entry in words:
        for kanji in entry["kanji"]:
            form = kanji["text"]
            head = "".join(itertools.takewhile(is_han, form))
            tail = form[len(head):]
            if not head or not all("ぁ" <= c <= "ゖ" for c in tail) or set(kanji["tags"]) & ODD_FORMS:
                continue
            for reading in entry["kana"]:
                if not reading["common"] or set(reading["tags"]) & ODD_KANA:
                    continue
                if "*" not in reading["appliesToKanji"] and form not in reading["appliesToKanji"]:
                    continue
                kana = hiragana(reading["text"])
                if len(kana) > len(tail) and kana.endswith(tail):
                    by_head[head][tail].add(kana)
    return [f"{head}{tail}\t{','.join(sorted(kana))}" for head, forms in sorted(by_head.items())
            if len({r.removesuffix(tail) for tail, readings in forms.items() for r in readings}) >= 2
            for tail, kana in sorted(forms.items())]


def write_ambiguous(jmdict, path):
    header = table_header(jmdict["dictDate"], jmdict["version"])[:3]
    variants = ambiguous_readings(jmdict["words"])
    path.write_text("\n".join(header + [
        "# Changed: common readings of forms with kanji then kana, grouped by their kanji.",
        "# The forms here have two or more possible readings of their kanji across the group.",
        "# Made by scripts/readingsaudit/readingsaudit.py oldkana.",
    ] + variants) + "\n")


OLD_KANA = ROOT / "app/src/main/resources/com/astrovm/crosstune/old-kana.txt"
MEANINGS = "jmdict-meanings.txt"


def table(folder, gradle=None):
    """The candidates for the app's jmdict-readings.txt, for the test that keeps those the app reads otherwise."""
    jmdict = json.loads((folder / "jmdict.json").read_text())
    no_downgrade(jmdict["dictDate"], TABLE)
    candidates = listed_candidates(jmdict["words"])
    header = table_header(jmdict["dictDate"], jmdict["version"])
    # The list is this run's alone: two checkouts' tables at once would each read the other's.
    with job_folder(folder, "table") as job:
        (job / "listed.txt").write_text("\n".join(header + [f"{form}\t{kana}" for form, kana in candidates.items()]) + "\n")
        print(f"{len(candidates)} candidates for JmdictReadings")
        run(job, "com.astrovm.crosstune.songcheck.JmdictReadings", gradle)


# How Gradle runs unless --gradle says otherwise: in the build box, which keeps a machine's builds in turn.
GRADLE_BOX = ("scripts/gradle-box/gradle-box.sh", "--max-workers=2")


def songcheck(folder, test, gradle=None, root=ROOT, also=(), props=()):
    """Runs one songcheck test class through Gradle, gradle-box unless [gradle] says otherwise, on the audit folder, in
    the checkout at [root]: gradle-box builds the checkout its script is in. Then in each checkout of [also] too, in
    the same gradle-box run, so it waits in line once. [props] are more Gradle properties for the test. Its exit code."""
    # gradle-box mounts SONGCHECK_DIR, so the words stay out of the checkout.
    env = {**os.environ, "SONGCHECK_DIR": str(folder)}
    if gradle and also:
        raise SystemExit("Only gradle-box reads more than one checkout in one run: leave out --gradle")
    gradle = shlex.split(gradle) if gradle else [str(Path(root) / GRADLE_BOX[0]), *(f"--also={Path(tree).resolve()}" for tree in also), *GRADLE_BOX[1:]]
    command = ["nice", "-n", "10", *gradle, ":app:songCheck", f"-PsongcheckDir={folder}", f"-PsongcheckTest={test}", *props]
    child = subprocess.Popen(command, env=env, cwd=root)
    try:
        return child.wait()
    except BaseException:
        stop_child(child)
        raise


# How long gradle-box has to stop its container and give up its place in line once asked.
STOP_SECONDS = 60


def stop_child(child):
    """Asks [child] to stop with SIGTERM and waits for it, then kills it if it has not stopped in STOP_SECONDS.
    subprocess.call kills at once with SIGKILL, which no trap sees: gradle-box would then leave its container building
    and its ticket in the line. A build that does not stop within STOP_SECONDS of the SIGTERM gets that SIGKILL too, and
    leaves its container running until the next gradle-box build removes it (Issue #1408)."""
    child.terminate()
    try:
        child.wait(timeout=STOP_SECONDS)
    except subprocess.TimeoutExpired:
        child.kill()
        child.wait()


# The folder in the audit folder that holds the run folders. Only this script writes in it, so its sweep never takes
# a copy a person keeps in the audit folder, such as `cp -r audit before`.
RUNS = "runs"
# A run folder that no run holds is a stopped run's, but only once it is this old: between mkdtemp and its lock, a new
# one is held by no run yet.
STALE_SECONDS = 60 * 60


@contextlib.contextmanager
def job_folder(folder, name):
    """A new folder in [folder]/runs for one run's job and its answers, gone after, whatever happens. Each run has its
    own, as two lines runs, or two golden runs, at once would read and remove each other's."""
    runs = folder / RUNS
    runs.mkdir(exist_ok=True)
    job = Path(tempfile.mkdtemp(prefix=f"{name}-", dir=runs))
    held = os.open(job, os.O_RDONLY)
    try:
        # The lock lives until the run ends, however it ends, even by SIGKILL: a later run's sweep then knows the
        # folder is a stopped run's, and takes the songs' lines in it away.
        fcntl.flock(held, fcntl.LOCK_EX)
        sweep(runs)
        yield job
    finally:
        shutil.rmtree(job, ignore_errors=True)
        os.close(held)


def sweep(runs):
    """Removes the run folders in [runs] that a stopped run left: no run holds them, and they are STALE_SECONDS old."""
    for old in runs.iterdir():
        try:
            held = os.open(old, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_NONBLOCK)
        except OSError:
            # Another sweep or its run took it away, or it is not a real folder (such as a symlink loop or FIFO).
            continue
        try:
            if time.time() - os.fstat(held).st_mtime < STALE_SECONDS:
                continue
            fcntl.flock(held, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            # A run that still lives, waiting in line in gradle-box.
            continue
        else:
            shutil.rmtree(old, ignore_errors=True)
        finally:
            os.close(held)


def exit_on_signals():
    """SIGTERM, SIGHUP and SIGINT end the command as an exit does, once. By default SIGTERM and SIGHUP end the process
    at once, so no `finally` runs and a run folder with the songs' lines stays. Once the first signal starts the exit,
    later ones do nothing, so a second signal arriving with the first or while gradle-box stops cannot cut cleanup
    short. A signal the command was started ignoring stays ignored: `nohup` ignores SIGHUP so a run goes on once its
    terminal closes, and a shell ignores SIGINT for `cmd &`."""
    stopping = False

    def stop(number, _frame):
        nonlocal stopping
        if stopping:
            return
        stopping = True
        raise SystemExit(128 + number)

    for number in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
        if signal.getsignal(number) != signal.SIG_IGN:
            signal.signal(number, stop)


# The audit `lines` reads, the one the golden file names. Each checkout's own are in AUDITS.
SHARED = "audit"
AUDITS = "audits"


def audit_of(folder, root=ROOT):
    """The audit the checkout at [root] writes with `run` and reads with `golden`, `hole` and `compare`: what `run`
    writes depends on the checkout's code, so another checkout's would give it readings its code did not read. Named
    by the checkout's folder, its name for a person and a hash of its path, so two checkouts never share one."""
    root = Path(root).resolve()
    return folder / AUDITS / f"{root.name}-{hashlib.sha256(str(root).encode()).hexdigest()[:12]}"


def no_audit(found):
    return SystemExit(f"no audit in {found}: make it with readingsaudit.py run{' --shared' if found.name == SHARED else ''}")


def lock_of(found):
    return found.with_name(f"{found.name}.lock")


def same_file(lock, path):
    try:
        held, named = os.fstat(lock.fileno()), os.stat(path)
    except FileNotFoundError:
        return False
    return (held.st_dev, held.st_ino) == (named.st_dev, named.st_ino)


@contextlib.contextmanager
def lock_held(path, kind, waiting=None):
    """Holds the lock file at [path] with [kind]: True once held. With no [waiting], False when another holds it;
    else [waiting] is called once, and this waits. drop_gone removes a lock file while it holds it, so a lock taken on
    a file no longer at [path] is let go and taken again on the one there now: two holders never hold two files."""
    said = False
    while True:
        with open(path, "a") as lock:
            try:
                fcntl.flock(lock, kind | fcntl.LOCK_NB)
            except BlockingIOError:
                if waiting is None:
                    yield False
                    return
                if not said:
                    said = True
                    waiting()
                fcntl.flock(lock, kind)
            if same_file(lock, path):
                yield True
                return


@contextlib.contextmanager
def audit_held(found, alone=False):
    """Holds the audit folder [found]: [alone] while `run` puts a new one in its place, else shared while a step reads
    it, so no step reads part of one run and part of another."""
    # A step that reads it says plainly that there is none, before the lock file would fail with a traceback.
    if not alone and not found.parent.is_dir():
        raise no_audit(found)
    found.parent.mkdir(parents=True, exist_ok=True)

    def waiting():
        print(f"Waiting for another audit to {'finish with' if alone else 'finish writing'} {found}",
              file=sys.stderr, flush=True)
    with lock_held(lock_of(found), fcntl.LOCK_EX if alone else fcntl.LOCK_SH, waiting):
        # Looked for once held: while a run swaps a new audit in, there is none for a moment.
        if not alone and not found.is_dir():
            raise no_audit(found)
        if not alone:
            # Read now: drop_gone leaves an audit that's in use.
            with contextlib.suppress(FileNotFoundError):
                os.utime(checkout_of(found))
        yield


# Next to each checkout's audit, the path of its checkout, so `run` can tell which checkouts are gone. Its time is
# when the audit was last made or read.
CHECKOUT = ".checkout"
# Next to it too, once a run finds the checkout's folder missing: its time is when one first did. A run that finds
# the folder there again removes it.
MISSING = ".missing"
# How long a checkout's folder must be missing, by MISSING, and its audit unused, before `run` removes the audit. A
# folder can be missing for a moment, as a worktree is renamed or a disk is not mounted yet: only one long gone is
# gone for good.
GONE_SECONDS = 14 * 24 * 60 * 60


def checkout_of(found):
    return found.with_name(f"{found.name}{CHECKOUT}")


def gone_for_good(named, now):
    """The checkout path in the marker [named] when that folder has been missing for GONE_SECONDS and the audit unused
    as long, else None. A folder missing now and not before is noted as missing from [now]; one there again is noted
    as not. Called with the audit's lock held, so no other run notes or clears the same checkout meanwhile."""
    missing = named.with_suffix(MISSING)
    try:
        checkout, used = named.read_text(), named.stat().st_mtime
    except FileNotFoundError:
        return None
    if Path(checkout).exists():
        missing.unlink(missing_ok=True)
        return None
    try:
        since = missing.stat().st_mtime
    except FileNotFoundError:
        # Made and dated through one open file, so the date can't land on a file another removed.
        note = os.open(missing, os.O_WRONLY | os.O_CREAT, 0o644)
        try:
            os.utime(note, (now, now))
        finally:
            os.close(note)
        return None
    return checkout if now - since >= GONE_SECONDS and now - used >= GONE_SECONDS else None


def worth_a_look(named):
    """Whether the checkout in the marker [named] is missing, or was: else drop_gone has nothing to note or remove,
    and leaves its lock alone."""
    try:
        return not Path(named.read_text()).exists() or named.with_suffix(MISSING).exists()
    except FileNotFoundError:
        return False


def drop_gone(folder, now=None):
    """Removes the audits of checkouts long gone, a worktree moved or removed: nothing else would, as the data folder
    is kept for good. One a step holds stays, so no step loses the audit it reads. Its lock file goes too, while held:
    lock_held lets go of a lock on a file no longer at its path, so no two hold two files. A problem with one checkout's
    audit is said, and the run goes on: removing old audits never stops one."""
    audits = folder / AUDITS
    if not audits.is_dir():
        return
    for named in sorted(audits.glob(f"*{CHECKOUT}")):
        found = named.with_suffix("")
        try:
            if not worth_a_look(named):
                continue
            with lock_held(lock_of(found), fcntl.LOCK_EX) as held:
                if not held:
                    continue
                checkout = gone_for_good(named, now or time.time())
                if checkout is None:
                    continue
                # The audit first: should it not all go, the marker and its note stay, and the next run tries again.
                # The marker before the note, so a prune stopped between them leaves no marker to count 14 days
                # again, only files drop_strays takes. The lock file last of all: once it is gone, a run can take a
                # new one at its path and make a new audit and marker there, so nothing of this checkout is touched
                # after it.
                if found.exists():
                    shutil.rmtree(found)
                named.unlink(missing_ok=True)
                named.with_suffix(MISSING).unlink(missing_ok=True)
                lock_of(found).unlink(missing_ok=True)
        except OSError as problem:
            print(f"Could not look at the audit in {found}: {problem}", file=sys.stderr)
            continue
        print(f"Removed the audit of {checkout}, a checkout missing for {GONE_SECONDS // 86400} days")
    drop_strays(audits)


def drop_strays(audits):
    """Removes the lock files and notes in [audits] that belong to no audit: neither its folder nor its marker is
    there. A prune stopped part way leaves them, and so does a step that waited on a lock its audit lost. Each lock is
    taken without waiting and removed while held, as drop_gone does; one held stays."""
    for stray in sorted({path.with_suffix("") for pattern in ("*.lock", f"*{MISSING}") for path in audits.glob(pattern)}):
        if stray.exists() or checkout_of(stray).exists():
            continue
        try:
            with lock_held(lock_of(stray), fcntl.LOCK_EX) as held:
                if not held or stray.exists() or checkout_of(stray).exists():
                    continue
                # The lock file last, as in drop_gone.
                checkout_of(stray).with_suffix(MISSING).unlink(missing_ok=True)
                lock_of(stray).unlink(missing_ok=True)
        except OSError as problem:
            print(f"Could not look at {lock_of(stray)}: {problem}", file=sys.stderr)


# What exit_on_signals turns into an exit: held back while an audit is swapped, so the swap is never cut in half.
STOPS = {signal.SIGTERM, signal.SIGHUP, signal.SIGINT}


def swap(new, dest, old):
    """Puts the audit [new] in place of [dest], moving the one there to [old]. A stop signal waits until both moves
    are done. Should the second move fail, the old audit goes back, so a step reads the audit it had."""
    blocked = signal.pthread_sigmask(signal.SIG_BLOCK, STOPS)
    try:
        moved = dest.exists()
        if moved:
            dest.rename(old)
        try:
            new.rename(dest)
        except BaseException:
            if moved:
                old.rename(dest)
            raise
    finally:
        signal.pthread_sigmask(signal.SIG_SETMASK, blocked)


AUDIT_TEST = "com.astrovm.crosstune.songcheck.ReadingsAudit"


def run(folder, test=AUDIT_TEST, gradle=None, shared=False, root=ROOT):
    """Runs [test] on the audit folder. ReadingsAudit writes a new audit for the checkout at [root], or the shared one,
    in a run folder first: it takes the place of the old one only once every song is in it."""
    if test != AUDIT_TEST:
        sys.exit(songcheck(folder, test, gradle))
    dest = folder / SHARED if shared else audit_of(folder, root)
    drop_gone(folder)
    with job_folder(folder, "audit") as job:
        new = job / SHARED
        code = songcheck(folder, test, gradle, root=root, props=(f"-PreadingsauditOut={new}",))
        if code != 0:
            sys.exit(code)
        wanted = {song["id"] for song in json.loads((folder / "songs.json").read_text())}
        wrote = {path.stem for path in new.glob("*.json")} if new.is_dir() else set()
        if wanted - wrote:
            raise SystemExit(f"ReadingsAudit wrote {len(wanted & wrote)} of {len(wanted)} songs; {dest} stays as it was")
        with audit_held(dest, alone=True):
            if not shared:
                checkout_of(dest).write_text(str(Path(root).resolve()))
            swap(new, dest, job / "old")
    print(f"audit in {dest}")


# ---- fetch and age ----

JMDICT_RELEASES = "https://api.github.com/repos/scriptin/jmdict-simplified/releases"
# All of jmdict-eng, not jmdict-eng-common: the tables need the words that aren't common too.
JMDICT_ASSET = re.compile(r"jmdict-eng-\d[^/]*\.json\.zip")


# jmdict-simplified's tags: its version, then when it was made. Nothing else reaches a URL or the workflow.
TAG_FORM = re.compile(r"\d+\.\d+\.\d+\+\d{14}")
# Seconds to wait on GitHub for each try.
TIMEOUT = 60
TRIES = 3
# The zip is about 12 MB and its JSON about 120 MB: room to grow, but no download or unzip without end.
MAX_ZIP_BYTES = 64 * 1024 * 1024
MAX_JSON_BYTES = 512 * 1024 * 1024


class CutOff(Exception):
    """An answer that ended before all of it came: tried again, like the network failing."""


def with_tries(what, call):
    """call(), tried again after 2 s and 4 s when the network or GitHub fails; a missing page fails at once.

    An answer cut off is tried again too: http.client's IncompleteRead, or CutOff from call() itself.
    """
    for attempt in range(1, TRIES + 1):
        try:
            return call()
        except urllib.error.HTTPError as error:
            # Its body is the answer's connection, left open unless closed here.
            error.close()
            if error.code < 500 and error.code != 429:
                raise SystemExit(f"{what}: {error.code} {error.reason}") from error
            failed = error
        except (urllib.error.URLError, OSError, http.client.HTTPException, CutOff) as error:
            failed = error
        if attempt == TRIES:
            raise SystemExit(f"{what}: failed {TRIES} tries. The last: {failed}")
        time.sleep(2 ** attempt)


def github_json(url, opener):
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "crosstune-readingsaudit"}
    # A runner's address shares GitHub's limit for anonymous calls with every other job on it.
    if os.environ.get("GH_TOKEN"):
        headers["Authorization"] = f"Bearer {os.environ['GH_TOKEN']}"

    def ask():
        with opener(urllib.request.Request(url, headers=headers), timeout=TIMEOUT) as answer:
            try:
                return json.load(answer)
            # JSONDecodeError, or UnicodeDecodeError when the cut falls inside a character: both are ValueErrors.
            except ValueError:
                # A connection that ends early, with no length given, reads as a body cut short.
                raise CutOff("its JSON is cut off or broken") from None
    return with_tries(url, ask)


def checked_tag(tag):
    if not TAG_FORM.fullmatch(tag):
        raise SystemExit(f"{tag!r} isn't a jmdict-simplified release tag, like 3.6.2+20261109214828")
    return tag


def unzip_json(data, name, out):
    """Writes the zip's one JSON file to [out], if the zip says it is no bigger than MAX_JSON_BYTES.

    zipfile unzips no more than the size the zip gives, and fails on the CRC when the file is longer.
    """
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            members = [m for m in archive.infolist() if m.filename.endswith(".json")]
            if len(members) != 1:
                raise SystemExit(f"{name} holds {len(members)} JSON files, not one")
            if members[0].file_size > MAX_JSON_BYTES:
                raise SystemExit(f"{name} unzips to more than {MAX_JSON_BYTES} bytes")
            part = out.with_name(out.name + ".part")
            try:
                with archive.open(members[0]) as source, part.open("wb") as target:
                    shutil.copyfileobj(source, target)
            except BaseException:
                part.unlink(missing_ok=True)
                raise
            part.replace(out)
    except zipfile.BadZipFile as error:
        raise SystemExit(f"{name} doesn't unzip: {error}") from None


def fetch(folder, tag=None, opener=urllib.request.urlopen):
    """Puts jmdict-eng of the newest jmdict-simplified release, or of [tag], in the folder as jmdict.json.

    The file is taken by its release's tag, and must have the size and SHA-256 the release gives for it.
    """
    url = f"{JMDICT_RELEASES}/latest" if tag is None else f"{JMDICT_RELEASES}/tags/{urllib.parse.quote(checked_tag(tag), safe='')}"
    release = github_json(url, opener)
    tag = checked_tag(release["tag_name"])
    assets = [a for a in release["assets"] if JMDICT_ASSET.fullmatch(a["name"])]
    if len(assets) != 1:
        raise SystemExit(f"release {tag} has {len(assets)} jmdict-eng zips, not one: {[a['name'] for a in release['assets']]}")
    asset = assets[0]
    expected = asset.get("digest") or ""
    if not expected.startswith("sha256:"):
        raise SystemExit(f"release {tag} gives no SHA-256 for {asset['name']}, so it can't be checked")
    if asset["size"] > MAX_ZIP_BYTES:
        raise SystemExit(f"release {tag} says {asset['name']} is {asset['size']} bytes, bigger than {MAX_ZIP_BYTES}")
    download = asset["browser_download_url"]
    # Compared decoded, as the + in a tag may come written as it is or as %2B.
    pinned = f"https://github.com/scriptin/jmdict-simplified/releases/download/{tag}/"
    if not urllib.parse.unquote(download).startswith(pinned):
        raise SystemExit(f"{asset['name']} isn't under release {tag}: {download}")

    def get():
        request = urllib.request.Request(download, headers={"User-Agent": "crosstune-readingsaudit"})
        with opener(request, timeout=TIMEOUT) as answer:
            # One byte past the size is enough to know it's too long.
            data = answer.read(asset["size"] + 1)
        # A connection that ends early reads as a shorter file, not as an error. A release that gives a
        # size bigger than its file reads the same way, every time.
        if len(data) < asset["size"]:
            raise CutOff(f"got {len(data)} bytes, and release {tag} says {asset['name']} is {asset['size']}."
                         " Either the download was cut off, or the release gives a wrong size.")
        return data
    data = with_tries(download, get)
    if len(data) > asset["size"]:
        raise SystemExit(f"{asset['name']} is {len(data)} bytes or more, release {tag} says {asset['size']}")
    got = "sha256:" + hashlib.sha256(data).hexdigest()
    if got != expected:
        raise SystemExit(f"{asset['name']} has {got}, release {tag} says {expected}")
    folder.mkdir(parents=True, exist_ok=True)
    # Written by its own name, whatever path the zip gives it, first in a folder of this fetch's own: two fetches at
    # once would write one .part file. Then moved in whole.
    with job_folder(folder, "fetch") as job:
        unzip_json(data, asset["name"], job / "jmdict.json")
        (job / "jmdict.json").replace(folder / "jmdict.json")
    print(f"jmdict-simplified {tag}, {asset['name']}, {got}, in {folder / 'jmdict.json'}")
    # The workflow names the tag in its pull request; it has passed TAG_FORM, so it holds no newline.
    if os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a") as output:
            output.write(f"tag={tag}\n")
    return tag


TABLE = ROOT / "app/src/main/resources/com/astrovm/crosstune/jmdict-readings.txt"
# The JMdict workflow remakes the tables each month. Three months is three runs missed, or their pull
# requests left open: long enough for a month that needs a reading looked at by hand, short enough that
# the update the EDRDG licence asks for is a regular one.
MAX_AGE_DAYS = 90


def header_date(path):
    """The JMdict date in a table's first line, `# JMdict 2026-11-09, by ...`."""
    found = re.match(r"# JMdict (\d{4}-\d{2}-\d{2}),", path.read_text().split("\n", 1)[0])
    if not found:
        raise SystemExit(f"{path} has no JMdict date in its first line")
    try:
        return datetime.date.fromisoformat(found.group(1))
    except ValueError:
        raise SystemExit(f"{path} has a JMdict date that is no date: {found.group(1)}") from None


def no_downgrade(dict_date, committed):
    """Stops a remake from an older JMdict than [committed] has: the licence asks for the newest version."""
    if committed.exists() and datetime.date.fromisoformat(dict_date) < header_date(committed):
        raise SystemExit(f"JMdict {dict_date} is older than the {header_date(committed)} of {committed.name}."
                         " The EDRDG licence asks for its newest version, so a remake never goes back;"
                         " pick a newer jmdict-simplified release")


def age(paths, today, max_days=MAX_AGE_DAYS):
    """1 when a table's JMdict is more than [max_days] older than [today], else 0, with each one's age."""
    stale = False
    for path in paths:
        days = (today - header_date(path)).days
        print(f"{path.name}: JMdict {header_date(path)}, {days} days old")
        if days > max_days:
            stale = True
            print(f"{path.name} is older than {max_days} days. Merge the JMdict workflow's pull request,"
                  " or run that workflow (Actions → JMdict → Run workflow)")
    return 1 if stale else 0


# ---- compare ----

def hiragana(text):
    return "".join(chr(ord(c) - 0x60) if "ァ" <= c <= "ヶ" else c for c in text)


VOWEL_ROWS = {v: set(row) for v, row in {
    "あ": "あかがさざただなはばぱまやゃらわゎゕぁヷ", "い": "いきぎしじちぢにひびぴみりぃゐヸ", "う": "うくぐすずつづぬふぶぷむゆゅるぅゔ",
    "え": "えけげせぜてでねへべぺめれゖぇゑヹ", "お": "おこごそぞとどのほぼぽもよょろをぉヺ"}.items()}


# What lyrics write for a long mark besides ー, as ReadingMeanings reads them: after a kana that is a letter, or after a long
# mark, and not between two words, where a 〜 is a range or decoration.
LONG_MARK_LOOKALIKES = "〜～~‐−－―ｰ"


def is_kana_letter(c):
    """A kana that is a letter, as the app's Readings.isKana(c) and c.isLetter(): not ・ ゠ ゛ ゜."""
    return ("ぁ" <= c <= "ゟ" or "゠" <= c <= "ヿ") and c.isalpha()


# ReadingMeanings.drawnOut accepts both spellings of a long o or e, with the more common spelling first.
SPELLED_AS = {"お": "うお", "え": "いえ"}


# Only expand half-width kana. Applying NFKC to the entire line would also rewrite unrelated letters and symbols.
WIDTH = {chr(code): unicodedata.normalize("NFKC", chr(code)) for code in range(ord("ｦ"), ord("ﾝ") + 1) if chr(code) != "ｰ"}
MARKS = dict.fromkeys("\u3099゛ﾞ", "\u3099") | dict.fromkeys("\u309a゜ﾟ", "\u309a")
VOICED_W = dict(zip("わゐゑを", "ヷヸヹヺ"))


def joined_kana(text):
    """Read only marks that form a kana. A separate mark otherwise still interrupts a long vowel."""
    out = []
    for c in text:
        if c in MARKS and out and is_kana_letter(out[-1]):
            pair = unicodedata.normalize("NFC", out[-1] + MARKS[c])
            if MARKS[c] == "\u3099" and out[-1] in VOICED_W:
                pair = VOICED_W[out[-1]]
            if len(pair) == 1:
                out[-1] = pair
                continue
        out.append(WIDTH.get(c, c))
    return "".join(out)


def long_marked(kana):
    """[kana] as hiragana, づ and ぢ as ず and じ, and each other long mark as ー where it follows a kana or a long mark."""
    out = []
    for c in hiragana(joined_kana(kana)).replace("づ", "ず").replace("ぢ", "じ"):
        out.append("ー" if c in LONG_MARK_LOOKALIKES and out and is_kana_letter(out[-1]) else c)
    return "".join(out)


def spelled(text, at, last, every_way):
    """Spell one letter as ReadingMeanings does. The last letter includes spaces and marks that norm drops.
    After ん, a space or ・ the mark stays ー. After っ it adds nothing. With every_way, try both long o or e spellings."""
    c = text[at]
    if c != "ー":
        return [c]
    if last == "っ":
        return [""]
    vowel = next((v for v, row in VOWEL_ROWS.items() if last in row), None)
    if vowel is None:
        return ["ー"]
    return list(SPELLED_AS.get(vowel, vowel)) if every_way else [vowel]


def norm(kana):
    """One spelling for reports. For comparison, same_kana accepts both spellings of long o and e."""
    text, last, out = long_marked(kana), "", []
    for at in range(len(text)):
        (said,) = spelled(text, at, last, False)
        last = said or last
        if said.isalnum():
            out.append(said)
    return "".join(out)


def following(text, at, last):
    """The next letters at this position and where to continue. A skipped space still breaks a long vowel."""
    while at < len(text):
        letters = spelled(text, at, last, True)
        at += 1
        if letters[0].isalnum():
            return at, letters
        last = letters[0] or last
    return at, []


def same_kana(a, b):
    """Walk both readings together. Only the previous shared letter can change the next long mark.
    Each spelling consumes the same number of letters, even where お or え gives two choices."""
    left, right = long_marked(a), long_marked(b)
    i = j = 0
    previous = {""}
    while previous:
        shared = set()
        for last in previous:
            ni, first = following(left, i, last)
            nj, second = following(right, j, last)
            if not first or not second:
                return first == second
            shared.update(c for c in first if c in second)
        i, j, previous = ni, nj, shared
    return False


def is_han(c):
    return "一" <= c <= "鿿" or "㐀" <= c <= "䶿" or c in "々〆ヶ"


def spans(parts):
    """[(start, end, reading)] of a line's parts, kana and the rest read as written."""
    at, out = 0, []
    for text, reading in parts:
        out.append((at, at + len(text), reading if reading is not None else text))
        at += len(text)
    return out


def truth_units(line, truth):
    """UtaTen's kanji in our line, in order: (start, end, readings it may mean)."""
    units, at = [], 0
    for text, reading in truth:
        if reading is None or not any(map(is_han, text)):
            continue
        found = line.find(text, at)
        if found < 0:
            continue
        after = line[found + len(text):]
        r = hiragana(reading)
        # Its kana may run on into those written after the kanji, ごし for 越 in 越し.
        options = {r} | {r[:k] for k in range(1, len(r)) if hiragana(after).startswith(r[k:])}
        units.append((found, found + len(text), options))
        at = found + len(text)
    return units


def reading_over(ours, line, start, end):
    """Our reading over line[start:end], widened to where our parts begin and end: (start, end, kana)."""
    over = [s for s in ours if s[1] > start and s[0] < end]
    if not over:
        return None
    return over[0][0], over[-1][1], "".join(s[2] for s in over)


def their_reading(line, stretch, unit, others, option):
    """UtaTen's reading over [stretch]: [option] for the kanji at [unit], the shortest of theirs for each of [others]
    inside it, and the line's own letters between."""
    (a, b), (start, end) = stretch, unit
    text, i = "", a
    while i < b:
        if i == start:
            text += option
            i = end
            continue
        other = next((u for u in others if u[0] == i), None)
        if other:
            text += min(other[2], key=len)
            i = other[1]
        else:
            text += line[i]
            i += 1
    return text


def compare_line(line, parts, units):
    """Each of UtaTen's kanji in the line: (word as written, ours, theirs, right?), over the stretch both split alike."""
    ours = spans(parts)
    out = []
    for start, end, options in units:
        got = reading_over(ours, line, start, end)
        if got is None:
            continue
        a, b, kana = got
        # Theirs over the same stretch: their reading for the kanji, the line's kana around it, and
        # any other of their kanji inside it; a kanji in it they don't read can't be compared.
        others = [u for u in units if u[0] >= a and u[1] <= b and u[0] != start]
        covered = {i for u in others for i in range(u[0], u[1])} | set(range(start, end))
        if any(is_han(line[i]) and i not in covered for i in range(a, b)):
            continue
        wanted = [their_reading(line, (a, b), (start, end), others, o) for o in options]
        right = any(same_kana(w, kana) for w in wanted)
        out.append((line[a:b], kana, max(wanted, key=len), right, (a, b)))
    return out


SUDACHI = """
import json, sys
from sudachipy import Dictionary
tokenizer = Dictionary(dict="full").create()
print(json.dumps([[[m.surface(), m.reading_form()] for m in tokenizer.tokenize(line)] for line in json.load(sys.stdin)], ensure_ascii=False))
"""


def sudachi(folder, lines):
    """Each line as Sudachi reads it, [[surface, reading]], or None without its venv."""
    python = folder / "venv/bin/python"
    if not python.exists() or not lines:
        return None
    answer = subprocess.run([str(python), "-I", "-c", SUDACHI], input=json.dumps(lines), capture_output=True, text=True, check=True)
    return json.loads(answer.stdout)


def load_jmdict(folder):
    path = folder / "jmdict.json"
    if not path.exists():
        return None
    words = defaultdict(set)
    for entry in json.loads(path.read_text())["words"]:
        kana = {hiragana(k["text"]) for k in entry["kana"]}
        for kanji in entry["kanji"]:
            text = kanji["text"]
            words[text] |= kana
            # The kanji of a word written with kana after them, 行く ゆく, read without those: 行 ゆ.
            stem = re.sub("[ぁ-ゖ]+$", "", text)
            tail = hiragana(text[len(stem):])
            stem_only = stem and all(map(is_han, stem))
            if tail and stem_only:
                words[stem] |= {k[:-len(tail)] for k in kana if k.endswith(tail) and len(k) > len(tail)}
    return words


def cause(word, shown, right, jmdict, line):
    """A first guess at why [shown] isn't [right], from the word and the dictionary; refined by hand."""
    kanji = "".join(c for c in word if is_han(c))
    if any(c.isdigit() for c in word) or re.search("[一二三四五六七八九十百千万]", kanji):
        return "numbers and counters"
    listed = jmdict.get(word) if jmdict is not None else None
    if listed is not None:
        if any(same_kana(right, k) for k in listed) and any(same_kana(shown, k) for k in listed):
            return "another reading of the same word"
        if any(same_kana(right, k) for k in listed):
            return "wrong reading, dictionary knows the right one"
    if jmdict is not None and not any(same_kana(right, k) for w in {word, kanji} for k in jmdict.get(w, ())):
        return "sung as another word (ruby only)"
    return "other"


def checked(audit):
    """Each word UtaTen reads in each song's lines, by reader: whether ours is right, and what it is."""
    out = {}
    for path in sorted(audit.glob("*.json")):
        song = json.loads(path.read_text())
        for line in song.get("lines") or []:
            if not line.get("truth"):
                continue
            units = truth_units(line["text"], line["truth"])
            for reader in ("builtIn", "uniDic", "shown"):
                for word, shown, right, ok, at in compare_line(line["text"], line[reader], units):
                    out[(reader, song["id"], line["text"], at)] = (ok, word, norm(shown), norm(right))
    return out


def changed(folder, found, before):
    """Words right before and wrong now, and the other way, by reader, from the run kept in [before]."""
    old, new = checked(folder / before / "."), checked(found)
    for reader in ("builtIn", "uniDic", "shown"):
        keys = [k for k in new if k[0] == reader and k in old]
        broke = [new[k] for k in keys if old[k][0] and not new[k][0]]
        mended = [new[k] for k in keys if not old[k][0] and new[k][0]]
        print(f"{reader}: {len(mended)} wrong before and right now, {len(broke)} right before and wrong now, of {len(keys)} words in both")
        for _, word, shown, right in broke:
            print(f"  now wrong: {word} {shown}→{right}")


def compare(folder, words, before=None, root=ROOT):
    found = audit_of(folder, root)
    with audit_held(found):
        if before:
            changed(folder, found, before)
        reports = [json.loads(path.read_text()) for path in sorted(found.glob("*.json"))]
    jmdict = load_jmdict(folder)
    totals = defaultdict(Counter)
    wrong = defaultdict(list)
    found = defaultdict(Counter)
    missing = defaultdict(list)
    unruled = []
    for song in reports:
        kind = song["kind"]
        found[kind]["songs"] += 1
        name = f"{song['title']} / {song['artist']}"
        if song.get("lyrics") != "found":
            missing["no lyrics"].append(name)
            found[kind]["no lyrics"] += 1
            continue
        # Pinned references only measure the readings of the text UtaTen gives us.
        if not song.get("utatenPage"):
            if not song.get("timed"):
                missing["no timing"].append(name)
                found[kind]["no timing"] += 1
            if song.get("chords") != "found":
                missing["no chords"].append(name)
                found[kind]["no chords"] += 1
        if song.get("script") != "JAPANESE":
            found[kind]["not Japanese"] += 1
            continue
        if not song.get("utaten"):
            missing["no UtaTen page found by the app"].append(name)
            found[kind]["no UtaTen"] += 1
        # A chorus sung again is counted once.
        seen = set()
        for line in song["lines"]:
            if line["text"] in seen:
                continue
            seen.add(line["text"])
            if not line.get("truth"):
                # A line that gives its readings in brackets, 瞬間（とき）, is read as it says, which no analyzer knows.
                if any(map(is_han, line["text"])) and not re.search("[（(][ぁ-ゖァ-ヺー]+[）)]", line["text"]):
                    unruled.append((kind, name, line))
                continue
            units = truth_units(line["text"], line["truth"])
            for reader in ("builtIn", "uniDic", "shown"):
                for word, shown, right, ok, _ in compare_line(line["text"], line[reader], units):
                    totals[(kind, reader)]["words"] += 1
                    if not ok:
                        totals[(kind, reader)]["wrong"] += 1
                        wrong[reader].append({"word": word, "shown": shown, "right": right, "song": name, "line": line["text"],
                                              "cause": cause(word, shown, right, jmdict, line["text"])})
    read = sudachi(folder, [line["text"] for _, _, line in unruled]) or []
    for (kind, name, line), theirs in zip(unruled, read):
        units, at = [], 0
        for surface, reading in theirs:
            if any(map(is_han, surface)) and reading:
                units.append((at, at + len(surface), {hiragana(reading)}))
            at += len(surface)
        for word, shown, right, ok, _ in compare_line(line["text"], line["shown"], units):
            totals[(kind, "sudachi")]["words"] += 1
            if not ok:
                totals[(kind, "sudachi")]["wrong"] += 1
                wrong["sudachi"].append({"word": word, "shown": shown, "right": right, "song": name, "line": line["text"],
                                         "cause": cause(word, shown, right, jmdict, line["text"])})
    print("songs per kind:", {k: dict(v) for k, v in found.items()})
    for reader in ("builtIn", "uniDic", "shown", "sudachi"):
        words_all = sum(totals[(k, reader)]["words"] for k in SONGS)
        wrong_all = sum(totals[(k, reader)]["wrong"] for k in SONGS)
        per = ", ".join(f"{k} {totals[(k, reader)]['wrong']}/{totals[(k, reader)]['words']}" for k in SONGS)
        print(f"{reader}: {wrong_all} wrong of {words_all} words ({per})")
    for reader in ("builtIn", "uniDic", "shown", "sudachi"):
        print(f"\n== {reader}: by cause")
        by_cause = defaultdict(Counter)
        for w in wrong[reader]:
            by_cause[w["cause"]][(w["word"], norm(w["shown"]), norm(w["right"]))] += 1
        for name, counted in sorted(by_cause.items(), key=lambda kv: -sum(kv[1].values())):
            print(f"{name}: {sum(counted.values())}  " + "  ".join(f"{w} {s}→{r}" + (f"×{n}" if n > 1 else "") for (w, s, r), n in counted.most_common(8)))
    (folder / "wrong.json").write_text(json.dumps(wrong, ensure_ascii=False, indent=1))
    (folder / "missing.json").write_text(json.dumps(missing, ensure_ascii=False, indent=1))
    print(f"\n{folder / 'wrong.json'}, {folder / 'missing.json'}")
    print({k: len(v) for k, v in missing.items()})
    if words:
        for w in wrong["shown"]:
            print(f"{w['cause']} | {w['word']} {norm(w['shown'])}→{norm(w['right'])} | {w['song']} | {w['line']}")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("step", choices=["songs", "run", "compare", "table", "oldkana", "fetch", "age", "golden", "hole", "lines"])
    parser.add_argument("--words", action="store_true", help="compare: list every wrong word shown, with its song and line")
    parser.add_argument("--before", help="compare: a folder in the data folder with a copy of an earlier run's audit, to count what changed")
    parser.add_argument("--gradle", help="run, table: the Gradle command, instead of gradle-box")
    parser.add_argument("--shared", action="store_true", help="run: write the shared audit lines reads, a new audit, instead of this checkout's")
    parser.add_argument("--tag", help="fetch: this jmdict-simplified release instead of the newest")
    parser.add_argument("--accept", action="append", nargs=2, default=[], metavar=("WORD", "KANA"),
                        help="golden, lines: drop the lock on WORD read as KANA, when the app now reads it otherwise on purpose")
    parser.add_argument("--base", default="origin/main", help="lines: the commit to read the lines with first")
    parser.add_argument("--accept-romaji", action="store_true", help="lines: the romaji of lines read right changes, on purpose")
    parser.add_argument("--new-audit", action="store_true", help="lines: the audit folder is new, on purpose: name it in the golden file, and say golden: new audit in the body")
    parser.add_argument("--out", type=Path, help="golden: write the file here instead of the one in the repo")
    parser.add_argument("--width", type=int, help="golden: the letters of context each row holds on each side of its stable stretch")
    parser.add_argument("--union-share", type=float, help="golden: the most of a song's lines the rows may spell together, from 0 to 1")
    parser.add_argument("--golden", action="append", type=Path, default=[], metavar="FILE",
                        help="hole: a golden file to measure, instead of the one in the repo; again for more")
    args = parser.parse_args(argv)
    folder = data_dir()
    if args.step == "songs":
        songs(folder)
    elif args.step == "run":
        run(folder, gradle=args.gradle, shared=args.shared)
    elif args.step == "table":
        table(folder, args.gradle)
    elif args.step == "oldkana":
        oldkana(folder)
    elif args.step == "fetch":
        fetch(folder, args.tag)
    elif args.step == "age":
        sys.exit(age([TABLE, OLD_KANA, *(OLD_KANA.with_name(name) for name in (
            "shifted-words.txt", "common-split-words.txt", "ambiguous-readings.txt", MEANINGS,
        ))], datetime.date.today()))
    elif args.step == "lines":
        # wholelines.py reads this module's audit too.
        import wholelines
        sys.exit(wholelines.lines(folder, args.accept, args.base, new_audit=args.new_audit, accept_romaji=args.accept_romaji))
    elif args.step in ("golden", "hole"):
        # golden.py reads this module's audit, so it is loaded only here.
        import golden
        sys.exit(golden.golden(folder, args.out or golden.GOLDEN_FILE, args.accept,
                                width=golden.CONTEXT if args.width is None else args.width,
                                union_share=golden.UNION_SHARE if args.union_share is None else args.union_share) if args.step == "golden"
                 else golden.hole(folder, args.golden or [golden.GOLDEN_FILE]))
    else:
        compare(folder, args.words, args.before)


if __name__ == "__main__":
    exit_on_signals()
    main()
