#!/usr/bin/env python3
"""Replay the songs collect.py kept through the real ExactMatcher, without the network.

    python3 scripts/matchcheck/replay.py prepare OUT       # OUT/replay.json: what each song is served, and which results are right
    python3 scripts/matchcheck/replay.py prepare OUT --apple-down --source-length
    python3 scripts/matchcheck/replay.py prepare OUT --require-answers  # fail if a search wasn't captured
    python3 scripts/matchcheck/replay.py prepare OUT --resume-queries  # finish an interrupted capture first
    python3 scripts/matchcheck/replay.py run OUT LABEL [--apple-down | --both]  # --both writes LABEL-up and LABEL-down
    python3 scripts/matchcheck/replay.py run OUT probe --both --probe
    python3 scripts/matchcheck/replay.py capture-queries OUT  # capture searches that differ from the app's
    python3 scripts/matchcheck/replay.py capture-proofs OUT  # capture candidate searches recorded by a probe run
    python3 scripts/matchcheck/replay.py table OUT LABEL [--against OTHER] [-v]

Each song is looked for on YouTube Music as a link from another service would ask for it: by its
US store name and artist. Apple's US search answers with its editions, Apple's lookups in the JP,
KR and TW stores with the names they give the same track ID, Deezer with what it found, and YouTube
Music with the songs and videos it gave. Four ways:
1. "names": the JP, KR and TW names served; "latin": not, as when a store has no other name.
2. "alone": no ChatGPT; "asked": ChatGPT picks a right result when it's shown one, and none otherwise.

When a collected query differs from the app's, a probe writes the app's exact query by song index
and stops before serving the wrong answers. Run capture-queries, then prepare and probe again. The
second probe can run the matcher and list the missing candidate searches and artist aliases. A run
without --probe refuses a mismatched query.

With --source-length a collected length is passed to the matcher. With --apple-down every Apple request fails.
A song result is right when one of its names is a name a store gives the song, by its artist, and
its album does not say it is a different take. A video
is right when it's named so, says no other version, and is the artist's; or names the artist, where
no song result and no video of the artist's is right, as someone else's lyrics video is no match where
the song is there. Every wrong open, and every video, is listed with -v, to be checked by eye.

Prepare with --apple-down to fail every Apple request rather than returning no results, and with
--source-length to pass the collected recording length as if the link supplied it. Localized song
searches use the kept response for that language. Replay lists any not kept in "missingLocalizations".

Run LABEL on another checkout, e.g. origin/main, with the same test file and gradle-box.sh, and
compare with --against. OUT stays out of git: it holds what the services answered.
"""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import unicodedata
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import analyze
import collect

# A name quoted or split off another way than title_names splits it: "Mr.Children 「しるし」 MUSIC VIDEO", "風のLONELY WAY/ Kiyotaka Sugiyama".
QUOTED = re.compile(r"[「」『』《》【】]|\s*/\s*")
YTM_VARIANTS = {
    "songs": (collect.YTM_SONGS, "en"),
    "videos": (collect.YTM_VIDEOS, "en"),
    **{f"songs-{language}": (collect.YTM_SONGS, language) for language in ("ja", "ko", "zh-TW")},
}


def raw_path(out, url, body):
    """Where collect.fetch kept the answer to url and body; None when it never got one, so nothing is asked."""
    key = hashlib.sha256((url + json.dumps(body, sort_keys=True)).encode()).hexdigest()[:24]
    path = os.path.join(out, "raw", key + ".json")
    return path if os.path.exists(path) else None


def ytm_path(out, query, params, language="en"):
    return raw_path(out, collect.YTM_SEARCH, collect.ytm_body(query, params, language))


# What YouTube adds to an artist's own channel's name, as ExactMatcher's CHANNEL_SUFFIXES: "Band - Topic", "BandVEVO".
CHANNEL_SUFFIXES = {"topic", "vevo", "official", "music", "tv"}
# Qobuz names the same artist both ways on this album: https://www.qobuz.com/us-en/album/kifak-inta-fairuz/mx9y215fx1z8a
ARTIST_ALIASES = {"fairouz": {"fairuz"}, "fairuz": {"fairouz"}}
# SongNames' leadingArticle, artistSeparator and conjunction, which split a credit into its artists. "feat", "ft" and
# "featuring" are whole words, so "FTISLAND" is no "ft" and "featuring" no "feat".
LEADING_ARTICLE = re.compile(r"^the\s+", re.IGNORECASE)
CREDIT_SEPARATOR = re.compile(r"\s*(?:,|&|\+|/|\bx\b|\b(?:featuring|feat|ft)(?=[.\s()\[\]]|$)\.?)\s*", re.IGNORECASE)
KNOWN_BAND = re.compile(r"\b(?:AC\s*/\s*DC|Simon\s*&\s*Garfunkel)\b", re.IGNORECASE)
LATER_NAME_JOIN = re.compile(r"(?<=[\s(\[【〔])(?:(?i:with|versus|vs\.?|con)|v\.)(?=\s)|×")
CONJUNCTION = re.compile(r"\s+(?:and|y|und|et)\s+", re.IGNORECASE)


def normalized(text):
    """SongNames.normalize: NFD, its marks dropped, lowercase, letters and digits only. Not analyze.normalize, whose NFKD
    makes a fullwidth ＹＯＡＳＯＢＩ YOASOBI, where the app keeps them apart."""
    folded = "".join(c for c in unicodedata.normalize("NFD", text) if not unicodedata.category(c).startswith("M"))
    return "".join(c for c in folded.lower() if unicodedata.category(c)[0] in "LN")


# Unicode's grapheme rules (UAX #29) where a separator meets its neighbours, as NarrowText.breaksAt asks Java: a mark, a
# joiner, a tag or a skin tone joins the character before it, and a Prepend character, as the Arabic number sign, the one
# after it. Separators are ASCII, so the rules for Hangul, flags and emoji sequences never meet them.
SKIN_TONES = range(0x1F3FB, 0x1F400)
TAGS = range(0xE0020, 0xE0080)
PREPEND = {*range(0x0600, 0x0606), 0x06DD, 0x070F, 0x0890, 0x0891, 0x08E2, 0x0D4E, 0x110BD, 0x110CD, 0x111C2, 0x111C3,
           0x1193F, 0x11941, 0x11A3A, *range(0x11A84, 0x11A8A), 0x11D46, 0x11F02}


def breaks_at(text, place):
    """Whether place in text is between two characters as a person sees them."""
    if place in (0, len(text)):
        return True
    after = text[place]
    joins = unicodedata.category(after).startswith("M") or after in "\u200c\u200d" or ord(after) in SKIN_TONES or ord(after) in TAGS
    return not joins and ord(text[place - 1]) not in PREPEND


def separator_spans(credit):
    """Where SongNames.separatorsIn finds each separator between a credit's names: only between characters as a person
    sees them. An "x" or a sign with no name before it is part of the first name, "X JAPAN", where a guest's "feat",
    "ft" or "featuring" says a guest, "feat Corvo", and one with nothing after it, "&", names no one."""
    named = len(credit) - len(credit.lstrip())
    ended = len(credit.rstrip())
    spans = []
    # Keep positions in the credit unchanged while skipping the separator in a band's name.
    protected = KNOWN_BAND.sub(lambda band: band.group().replace("/", "-").replace("&", "-"), credit)
    for found in CREDIT_SEPARATOR.finditer(protected):
        if not (breaks_at(credit, found.start()) and breaks_at(credit, found.end())):
            continue
        if named < found.start() or sum(c.isalpha() for c in found.group()) > 1 or ended <= found.end():
            spans.append(found.span())
    return spans


def artist_names(credit):
    """SongNames.artistNames: each name in a credit, split at separator_spans."""
    spans = separator_spans(credit)
    starts = [0] + [end for _, end in spans]
    ends = [start for start, _ in spans] + [len(credit)]
    return [credit[start:end].strip() for start, end in zip(starts, ends) if credit[start:end].strip()]


# A letter in a circle or a box, as "ⓘ" or "🄸": Java's isAlphabetic counts these as letters, where Python's isalpha doesn't.
# The letters in a circle or a square that Java calls alphabetic and Python does not, as "ⓘ": Ⓐ to ⓩ, 🄰 to 🅉, 🅐 to 🅩 and
# 🅰 to 🆉. A letter in brackets, as "⒜" or "🄐", is none of these, so it is a sign in both.
LETTERS_IN_A_SHAPE = ((0x24B6, 0x24E9), (0x1F130, 0x1F149), (0x1F150, 0x1F169), (0x1F170, 0x1F189))


def is_sign(c):
    """SongNames.isSign: a character normalized drops that NFKC reads as letters or digits, as "™" or "℃"."""
    if ord(c) < 0x80 or c.isspace() or c.isalpha() or c.isdigit() or any(low <= ord(c) <= high for low, high in LETTERS_IN_A_SHAPE):
        return False
    return not normalized(c) and bool(normalized(unicodedata.normalize("NFKC", c)))


def narrow_name(text):
    """SongNames.narrowName: each sign a space, then NFKC, so a wide "ＡＣ／ＤＣ ＆ Guest" reads "AC/DC & Guest" and "Name™" "Name"."""
    return unicodedata.normalize("NFKC", "".join(" " if is_sign(c) else c for c in text))


def artist_name(name):
    """SongNames.artistName: a name without its article, normalized."""
    return normalized(LEADING_ARTICLE.sub("", name))


def whole_name(credit):
    """SongNames.wholeArtist: all of a credit as one name, read narrow_name, without the article, normalized."""
    return artist_name(narrow_name(credit))


def credited(credit, whole=None):
    """SongNames.artists: each artist in a credit read narrow_name, and the whole credit, without the article, normalized.
    With [whole], as SongNames.artists(credit, whole): the fewest names in a row that are all of it are one name,
    separators and all, so "AC / DC & Guest" and "ＡＣ／ＤＣ ＆ Guest" hold an "AC/DC", and "MAC/DC" none."""
    name = whole_name(whole or "")
    narrow = narrow_name(credit)
    written = narrow
    if KNOWN_BAND.search(narrow):
        narrow = LATER_NAME_JOIN.sub(",", narrow)
    if not name:
        names = [part for piece in artist_names(narrow) for part in CONJUNCTION.split(piece)]
        return {artist_name(n) for n in [*names, written]} - {""}
    cuts = separator_spans(narrow)
    starts = [0] + [end for _, end in cuts]
    ends = [start for start, _ in cuts] + [len(narrow)]
    names, at = [], 0
    while at < len(starts):
        last = next((i for i in range(at, len(starts)) if artist_name(narrow[starts[at]:ends[i]]) == name), None)
        names += CONJUNCTION.split(narrow[starts[at]:ends[at]].strip()) if last is None else [narrow[starts[at]:ends[last]]]
        at = (at if last is None else last) + 1
    return {artist_name(n) for n in [*names, written]} - {""}


# What SongNames.withoutEditionTag cuts from a title, as it reads a name the same song's, in the patterns its comments give.
# Its tag readers know only "(" and "[" as brackets and "-" and "–" as dashes (TitleDelimiters.tagOpens): "（" and "【" open
# no tag to them. A guest, anywhere: "(feat. Cy)", or written out up to the next tag, " feat. Cy", though not "6 ft. Under"
# in a title, as a credit has no feet. A music video's mark, "(M/V)" or " M/V". And its editionTag, at the end: a remaster,
# mono or stereo, an album, single or radio version, edit or mix, or a film's or show's song, "(OST)"; not where the tag
# names another recording too, "(Live; 2013 Remaster)", nor where it's all the title.
GUEST_IN_BRACKETS = r"\s*[(\[]\s*(?:feat|ft|featuring)\b[^()\[\]]*[)\]]"
GUEST_WRITTEN_OUT = r"\s+(?:feat\.?|ft\.?|featuring)\s+[^()\[\]]*?(?=\s*[(\[]|$)"
TITLE_GUEST = re.compile(GUEST_IN_BRACKETS + r"|(?<!\d)" + GUEST_WRITTEN_OUT, re.IGNORECASE)
CREDIT_GUEST = re.compile(GUEST_IN_BRACKETS + "|" + GUEST_WRITTEN_OUT, re.IGNORECASE)
VIDEO_MARK = re.compile(r"\s*[(\[]\s*M/V\s*[)\]]|\s+M/V\b", re.IGNORECASE)
IN_TAG = r"(?:(?!\s[-–]\s)[^()\[\]])"
EDITION_TAG = re.compile(
    r"(?<!\s)(?:\s++[-–]\s++|\s*+[(\[]\s*+)(?=" + IN_TAG + r"*+\s*+[)\]]?$)" +
    r"(?:original|(?:album|single|short|original|radio)\s+(?:version|edit|mix)|" +
    IN_TAG + r"*\b(?:remaster(?:ed|iz(?:ed|ado|ada))?|mono|stereo)\b" + IN_TAG + "*+|" +
    IN_TAG + r"*(?:主[題题][曲歌]|挿入歌|插曲|片[頭头尾]曲|\bOST\b|\btheme\s+song\b)" + IN_TAG + r"*+)\s*+[)\]]?$", re.IGNORECASE)
# SongNames' OTHER_RECORDING: words that keep a remaster's tag, as it's another recording.
OTHER_RECORDING = {"live", "remix", "acoustic", "demo", "instrumental", "unplugged", "karaoke", "cover", "session", "sessions"}


def words(text):
    """SongNames.words: the words of a title in a to z and 0 to 9, without accents or case; kana and kanji make none."""
    folded = "".join(c for c in unicodedata.normalize("NFD", text) if not unicodedata.category(c).startswith("M")).lower()
    return {word for word in re.split(r"[^a-z0-9]+", folded) if word}


def without_edition_tag(title):
    """SongNames.withoutEditionTag: "Song - 2009 Remaster (feat. Cy)" is "Song". Each pass cuts the guests, the video marks
    and the tag at the end, until one cuts nothing; one that would leave nothing is undone."""
    name = title
    while True:
        cut = VIDEO_MARK.sub("", TITLE_GUEST.sub("", name))
        tag = EDITION_TAG.search(cut)
        if tag and words(tag.group()) & OTHER_RECORDING:
            return cut
        if tag:
            cut = cut[:tag.start()] + cut[tag.end():]
        if cut == name or not cut.strip():
            return name
        name = cut


def without_guests(credit):
    """SongNames.withoutGuests: a credit without its guests, wherever they are, "Band & Other" of "Band (feat. Guest) &
    Other"; one that's all guest leaves nothing."""
    return CREDIT_GUEST.sub("", narrow_name(credit))


def same_name(one, other):
    """SongNames.sameName: one name, whatever punctuation, spacing, accents or case; a name of marks only, as its marks."""
    name = normalized(one)
    return name == normalized(other) and (bool(name) or "".join(one.split()) == "".join(other.split()))


def same_version(title, name, album=""):
    """SongNames.sameVersion, as the matcher's first pass names a row the link's song: the same name, its edition tags
    aside, or, for a title that names its version, "Song (Live)", the same bare name with each of that version's words
    in the row's name or its album's. "Song (Extra)" isn't "Song"."""
    if same_name(without_edition_tag(title), without_edition_tag(name)):
        return True
    named = without_edition_tag(title).strip()
    bare = analyze.bare_title(named)
    if bare == named or not same_name(bare, analyze.bare_title(without_edition_tag(name))):
        return False
    version = words(named[len(bare):])
    return bool(version) and version <= words(name) | words(album)


# The scripts ExactMatcher.leadsInOneScript tells names apart by, as Unicode names them. A letter of none of these, as "ー",
# which Unicode counts as shared by kana, counts as no script, and a name with none is read as Latin.
SCRIPTS = {"LATIN", "CJK", "HIRAGANA", "KATAKANA", "HANGUL", "CYRILLIC", "GREEK", "ARABIC", "HEBREW", "THAI", "DEVANAGARI"}


def scripts(names):
    """The scripts [names] are written in, as ExactMatcher.leadsInOneScript reads them."""
    def script(letter):
        first = unicodedata.name(letter, "").replace("HALFWIDTH ", "").replace("FULLWIDTH ", "").split(" ")[0]
        return first if first in SCRIPTS else None
    return {s for name in names for s in ({script(c) for c in name if c.isalpha()} - {None} or {"LATIN"})}


def leads_in_one_script(one, other):
    """ExactMatcher.leadsInOneScript: some name of [one] and of [other] is in the same script, so they can be told apart."""
    ours, theirs = scripts(one), scripts(other)
    return not ours or not theirs or bool(ours & theirs)


def whole_credit(artist, credits):
    """ExactMatcher.wholeCredit: [artist] before its guests as one name, when one of [credits], of results that are the
    song, is all of it before theirs, as a row credited "AC/DC" says it's one band (Issue #1474). Else None, and for no
    artist. A guest's song credited to its lead alone, "Band" for "Band feat. Guest", is the lead's, not a part's."""
    lead = without_guests(artist)
    # SongNames.bandName also knows these groups when the service only returns a namesake.
    if KNOWN_BAND.fullmatch(LEADING_ARTICLE.sub("", lead.strip())):
        return lead.strip()
    whole = whole_name(lead)
    one = any(whole_name(without_guests(credit)) == whole for credit in credits)
    return lead if whole and one else None


def own_channel(uploader, credits, whole=None):
    """Whether a video's channel is the artist's own, as ExactMatcher.isOwnVideo tells: the whole channel name, without its
    article, is one of the artists in [credits], maybe with what YouTube adds to it, each read with [whole] as one name."""
    channel = artist_name(uploader)
    names = {name for credit in credits for name in credited(credit, whole)}
    return any(channel == a or (channel.startswith(a) and channel[len(a):] in CHANNEL_SUFFIXES) for a in names)


# How far a result may be from the collected recording's length and still be it: ExactMatcher's SAME_LENGTH_MS for a song
# result, and its PICKED_VIDEO_LENGTH_MS for a video, which may open or end with more.
SONG_LENGTH_MS = 8_000
VIDEO_LENGTH_MS = 45_000


# Words that identify a recording on a release, not stock words such as "version" or "mix".
RELEASE_TAKES = {"studio", "live", "karaoke", "instrumental", "remix", "acoustic", "unplugged", "demo", "cover"}
RELEASE_ALIASES = {"vivo": "live", "directo": "live", "acustico": "acoustic"}


def release_takes(name):
    """The takes [name] says by a word or a mark anywhere in it: for a song's note, which says nothing else."""
    words = {RELEASE_ALIASES.get(word, analyze.canon(word)) for word in analyze.latin_words(name)}
    marks = {word for mark, meanings in analyze.VERSION_MARKS.items() if analyze.mark_found(mark, name)
             for word in meanings}
    return (words | marks) & RELEASE_TAKES


def title_takes(name):
    bare = analyze.bare_title(name)
    return release_takes(name.strip()[len(bare):] or bare.partition(":")[2])


# Takes.kt's live notes, as ExactMatcher.liveAlbum reads an album: "Live Like Comets" names an album, "Hits (Live)" a take.
# Read with normalized and ordered_words, as the app reads them: accents off but widths kept, so "(ＬＩＶＥ)" is no live note.
LIVE_WORDS = ("live", "vivo", "directo")
LIVE_PAIRS = {"envivo", "aovivo", "endirecto"}
LIVE_NOTE_WORDS = {"at", "from", "in", "on", "version", "ver", "performance", "acoustic", "recording", "remix", "session", "sessions",
                   "concert", "tour"}
LIVE_MARKS = [normalized(m) for m in ("ライブ", "ライヴ", "现场", "現場", "演唱会", "演唱會", "라이브")]
BARE_LIVE_LABELS = set(LIVE_WORDS) | LIVE_PAIRS | {"livever", "liveversion"} | {
    mark + normalized(suffix) for mark in LIVE_MARKS for suffix in ("", "版", "バージョン", "버전")}
# Takes.namesOnlyLive: the labels that alone name a live album, as main read them.
LIVE_ALBUM_LABELS = {normalized(label) for label in (
    "live", "live ver", "live version", "en vivo", "ao vivo", "ライブ", "ライヴ", "ライブバージョン", "ライヴバージョン", "现场版", "現場版",
    "라이브", "라이브버전")}
LIVE_ALBUM_STARTS = ("live at ", "live in ", "live from ")
TAG_OPENS, TAG_CLOSES, TAG_DASHES = "([【〔（［", ")]】〕）］", "-–—"
SHOW_PLACES = {"in", "at", "from", "live"}
OTHER_VERSION_WORDS = {
    "cover", "covers", "covered", "karaoke", "remix", "mix", "instrumental", "inst", "acoustic", "acustico", "piano", "pianos",
    "guitar", "guitars", "bass", "drum", "drums", "chords", "tab", "tabs", "tutorial", "lesson", "practice", "reaction", "slowed",
    "reverb", "sped", "nightcore", "8d", "demo", "medley", "mashup", "amv", "mmd", "tribute", "ktv", "acapella", "acappella",
    "cappella", "capella", "8bit", "orgel", "musicbox",
}
OTHER_VERSION_MARKS = [normalized(m) for m in (
    "カラオケ", "弾き語り", "歌ってみた", "演奏してみた", "弾いてみた", "叩いてみた", "ピアノ", "ギター", "カバー", "メドレー", "練習",
    "オルゴール", "アカペラ", "翻唱", "伴奏", "伴唱", "卡拉ok", "커버", "노래방",
)]

def ordered_words(text):
    """SongNames.wordList: the Latin words and numbers in order, accents off, widths kept as the app keeps them."""
    folded = "".join(c for c in unicodedata.normalize("NFD", text) if not unicodedata.combining(c))
    return [w for w in re.split(r"[^a-z0-9]+", folded.lower()) if w]


def tags_of(name):
    """Takes.tagsOf: what's inside brackets, and what follows a dash set apart by spaces."""
    tags, depth, start = [], 0, 0
    for at, char in enumerate(name):
        if char in TAG_OPENS:
            if depth == 0:
                start = at + 1
            depth += 1
        elif char in TAG_CLOSES and depth > 0:
            depth -= 1
            if depth == 0:
                tags.append(name[start:at])
    cuts = [i for i in range(1, len(name) - 1) if name[i] in TAG_DASHES and name[i - 1].isspace() and name[i + 1].isspace()]
    return tags + [name[a:b] for a, b in zip(cuts, cuts[1:] + [len(name)])]


def is_live_tag(tag):
    """Takes.isLiveTag, with an unclear "Live ..." credit read as a credit."""
    words = ordered_words(tag)
    while words and words[0].isdigit():
        words.pop(0)
    first = words[0] if words else None
    clear = first in LIVE_WORDS and (first != "live" or len(words) == 1 or words[1] in LIVE_NOTE_WORDS or words[1].isdigit())
    letters = normalized(tag).lstrip("0123456789")
    return clear or "".join(words[:2]) in LIVE_PAIRS or any(letters.startswith(mark) for mark in LIVE_MARKS)


def live_at_end(title):
    """Takes.liveAtEnd: a bare live note after a colon, or between the last « and the » after it, or live before "ver" or "version"."""
    if ":" in title and normalized(title.rpartition(":")[2]) in BARE_LIVE_LABELS:
        return True
    quoted, closed, _ = title.rpartition("«")[2].partition("»")
    if "«" in title and closed and normalized(quoted) in BARE_LIVE_LABELS:
        return True
    words = title.split()
    return len(words) > 1 and words[-1].lower() in {"ver", "ver.", "version"} and words[-2].lower() in LIVE_WORDS


def says_live(name):
    """Takes.saysLive: a live note, never a name that is only a live word, as "Vivo" is."""
    title = name.strip()
    return live_at_end(title) or live_at_end(analyze.bare_title(title)) or any(is_live_tag(tag) for tag in tags_of(title))


def says_another_version_than_live(title):
    """Takes.saysAnotherVersionThanLive: a tag naming a non-live take (karaoke, remix, instrumental, ...)."""
    if words(title) & OTHER_VERSION_WORDS:
        return True
    letters = normalized(title)
    return any(mark in letters for mark in OTHER_VERSION_MARKS)


def names_unplugged_show(album, artist=""):
    """Takes.namesUnpluggedShow: an album named for an unplugged concert, by a tag or its whole name without [artist]."""
    written = unicodedata.normalize("NFKC", album)
    tags = tags_of(written)
    if any(says_another_version_than_live(tag) for tag in tags):
        return False
    for tag in tags:
        inner = tag
        for at, char in enumerate(tag):
            if char in TAG_OPENS:
                inner = tag[:at]
                break
        tag_words = ordered_words(inner)
        if "unplugged" in tag_words:
            at = tag_words.index("unplugged")
            if at + 1 == len(tag_words) or tag_words[at + 1] in SHOW_PLACES:
                return True
    narrow = narrow_name(artist)
    parts = [part for piece in CREDIT_SEPARATOR.split(narrow) if piece.strip() for part in CONJUNCTION.split(piece.strip())]
    credits = [ordered_words(c) for c in [artist, *parts]]
    name = ordered_words(analyze.bare_title(written))
    for credit in credits:
        if credit and name[:len(credit)] == credit:
            name = name[len(credit):]
        elif credit and name[-len(credit):] == credit:
            name = name[:-len(credit)]
    return name == ["unplugged"] or name[:2] == ["mtv", "unplugged"] or (name[:2] == ["unplugged", "in"] and len(name) > 2)


def live_album(name, title, artist=""):
    """ExactMatcher.liveAlbum: a live note, "Live at ...", an unplugged concert's name, or a live label alone, as "En Vivo",
    unless that is the song's own name, read narrowName, as a single "Live" on "Live" is, or "ＬＩＶＥ" or "Live™" on "Live"."""
    album = name.strip().lower()
    own = normalized(narrow_name(album)) == normalized(narrow_name(analyze.bare_title(title)))
    return says_live(album) or album.startswith(LIVE_ALBUM_STARTS) or names_unplugged_show(album, artist) or (
        normalized(album) in LIVE_ALBUM_LABELS and not own)


def album_takes(name, title, artist="", release=False):
    """The takes an album of the song [title] by [artist] says: live as ExactMatcher.liveAlbum reads it, or, for the link's
    own album ([release]), as liveRelease does, without its edition tag too; karaoke by the word anywhere; and another take
    only in a tag, so a film soundtrack named after a song with "Live" in it says none."""
    found_words = {RELEASE_ALIASES.get(word, analyze.canon(word)) for word in analyze.latin_words(name)}
    takes = {"studio", "karaoke"} & found_words
    unplugged = names_unplugged_show(name, artist) or (release and names_unplugged_show(without_edition_tag(name), artist))
    if live_album(name, title, artist) or (release and live_album(without_edition_tag(name), title, artist)):
        takes.add("live")
    skip = {"live", "studio"} | ({"unplugged"} if unplugged else set())
    return takes | {take for tag in tags_of(name) for take in release_takes(tag) - skip}


def as_long(row, song, tolerance):
    """Whether a result is as long as the song's recording, give or take [tolerance]; one that says no length may be."""
    wanted, length = song.get("lengthMs"), row.get("lengthMs")
    return not wanted or length is None or abs(length - wanted) <= tolerance


def part_numbers(title):
    """Both halves of a bilingual title can name the same part, as in "歌 Pt.2 - Song (Part 2)"."""
    return set(re.findall(r"(?<![a-z0-9])(?:pt|part)\.?\s*(\d+)\b", analyze.composed(title)))


def right_ids(song, results, videos):
    """The videoIds of the song results and videos that are the song: named so, and as long as its recording, as a
    1:35 TV edit is no 4:56 recording, whatever its name."""
    # A capture groups tracks by artist and duration. A lookup gives the first matching ID in each store.
    regional = {}
    for track in song["native"]:
        if track.get("trackId") and track["trackId"] == song.get("id"):
            regional.setdefault(track["store"], track)
    titles = [song["title"], *(n["title"] for n in regional.values())]
    names = {analyze.normalize(t) for t in titles}
    bare = {analyze.bare(t) for t in titles}
    credits = [song["artist"], *(n["artist"] for n in regional.values())]
    # A translation can omit the number. The link itself says which part is wanted.
    source_numbers = part_numbers(song["title"])
    numbers = [source_numbers] if source_numbers else [part_numbers(title) for title in titles]
    source_title = title_takes(song["title"])
    source_release = album_takes(song.get("album", ""), song["title"], song.get("artist", ""), release=True) - ({"studio"} if source_title else set())
    source_takes = (source_title | source_release) or {"studio"}

    def fits_album(row):
        album = album_takes(row["details"][1], row["name"], row["details"][0]) if len(row["details"]) > 1 else set()
        # A plain compilation needn't name the take again, but an album that names a take must agree.
        if "studio" in album and title_takes(row["name"]):
            album -= {"studio"}
        return album <= source_takes

    def checked(row):
        return (
            (song.get("id"), row["id"]) in analyze.RIGHT_BY_AUDIO
            or (song["artist"], row["name"]) in analyze.RIGHT_BY_EYE
            or (song["artist"] == "Toshiki Kadomatsu" and (song["title"], row["name"]) in analyze.RIGHT_MEDLEYS)
        )

    def parts(row):
        return analyze.title_names(row["name"]) + [p for p in QUOTED.split(row["name"]) if p.strip()]

    def named(row):
        # Named as the link's own title, in one of the names the row's title holds.
        return any(analyze.normalize(n) in names or analyze.bare(n) in bare for n in parts(row))

    def says_another(row, *, video=False):
        # What the song's names say together is no other version: "(シングルver.)" for "(Single Version)", as the matcher has it.
        found = part_numbers(row["name"])
        # A plain "Song" can be the track on "Song (Part 2)". A video has no album column.
        if (source_numbers and not found and not video and len(row["details"]) > 1
                and same_name(row["details"][1], song["title"]) and same_name(row["name"], analyze.bare_title(song["title"]))):
            found = source_numbers
        return found not in numbers or analyze.says_another_version_of(row["name"], titles, song["artist"])

    # A result that is the song, credited to all of its artist, says the credit is one name, as the matcher reads it: then a
    # result by a part of it, "DC" for "AC/DC", is another's (Issue #1474). Only one the matcher would open says so: one
    # with something to play, named as the link's own title as same_version reads it and no other version of it, and as
    # long as it. A name a store gives, "別", or one with a tag the link's title hasn't, "Song (Extra)", isn't one the
    # matcher's first pass reads as the song's.
    evidence = [r["details"][0] for r in results if r["id"] and same_version(song["title"], r["name"], (r["details"][1:2] or [""])[0])
                and not says_another(r) and as_long(r, song, SONG_LENGTH_MS)]
    whole = whole_credit(song["artist"], evidence)
    wanted = {name for credit in credits for name in credited(credit, whole)}
    wanted |= {alias for artist in wanted for alias in ARTIST_ALIASES.get(artist, set())}
    leads = {name for credit in credits for name in credited(without_guests(credit))}
    leads |= {alias for artist in leads for alias in ARTIST_ALIASES.get(artist, set())}

    def shares_lead(credit):
        # As ExactMatcher.sharesLead, a guest alone cannot identify two different leads written in the same script.
        shared = credited(credit, whole) & wanted
        other = credited(without_guests(credit))
        return bool(shared) and (bool(shared & (leads | other)) or not leads_in_one_script(leads, other))

    def by_whole(row):
        # As ExactMatcher.byWholeCredit: a credit whose leads are in another script, "リード feat. Guest" for "Lead", may be
        # all of it written another way, so it stays.
        credit = row["details"][0]
        return whole is None or whole_name(whole) in credited(credit, whole) or not leads_in_one_script(credited(without_guests(credit)), {whole_name(whole)})

    # A checked recording can have another name, e.g. "(Directors Edit Version)" for "(Director's Edit Version)".
    ids = {r["id"] for r in results if r["id"] and fits_album(r) and as_long(r, song, SONG_LENGTH_MS) and (
        checked(r) or (named(r) and shares_lead(r["details"][0]) and by_whole(r) and not says_another(r)))}
    # A recording whose album says it is another take does not become right in the videos tab.
    different = {r["id"] for r in results if not fits_album(r)} - ids
    named_only = set()
    for v in videos:
        if (song.get("id"), v["id"]) in analyze.OTHER_VIDEOS:
            continue
        if not v["id"] or v["id"] in different or not named(v) or says_another(v, video=True) or not as_long(v, song, VIDEO_LENGTH_MS):
            continue
        if own_channel(v["details"][0], credits + ([] if whole else list(wanted)), whole):
            ids.add(v["id"])
        elif any(a in analyze.normalize(v["name"]) for a in wanted):
            named_only.add(v["id"])
    # A video someone else put up that only names the artist, e.g. a fan's lyrics video, is the song only where YouTube
    # Music has nothing of the artist's own: not where it has the song itself, or the artist's video of it.
    return sorted(ids or named_only)


def read_json(path):
    with open(path, encoding="utf-8") as kept:
        return json.load(kept)


def deezer_row(row):
    """Raw captures already have Deezer's artist object. The compact collector saves only its name."""
    artist = row.get("artist")
    return row if isinstance(artist, dict) else dict(row, artist={"name": artist})


def cached_deezer(out, path, query):
    params = urllib.parse.urlencode({"q": query, "limit": 10})
    kept = raw_path(out, f"https://api.deezer.com/{path}?{params}", None)
    answer = read_json(kept) if kept else None
    return answer.get("data") if isinstance(answer, dict) and "error" not in answer else None


def latin_queries(out, songs):
    """Add Latin-artist searches only when both services' actual answers were captured."""
    found = []
    for song in songs:
        if song.get("askedArtist", song["artist"]) == song["artist"]:
            continue
        query = f"{song['title']} {song['artist']}"
        if not ytm_path(out, query, collect.YTM_SONGS) or not ytm_path(out, query, collect.YTM_VIDEOS):
            continue
        tracks = cached_deezer(out, "search/track", query)
        artists = cached_deezer(out, "search/artist", song["artist"])
        if not isinstance(tracks, list) or not isinstance(artists, list):
            continue
        found.append(dict(song, askedArtist=song["artist"], query=query, deezer=tracks, deezerArtists=artists,
                          ytmSongs=True, ytmVideos=True, deezerAnswered=True, deezerArtistsAnswered=True))
    return found


def prepare(out, require_answers=False, also_latin=False, *, apple_down=False, source_length=False):
    with open(os.path.join(out, "songs.json"), encoding="utf-8") as kept:
        songs = json.load(kept)
    if also_latin:
        songs += latin_queries(out, songs)
    query_path = os.path.join(out, "app-queries.json")
    app_queries = read_json(query_path) if os.path.isfile(query_path) else {}
    replay = []
    for index, song in enumerate(songs):
        captured = song["query"]
        replacement = app_queries.get(str(index))
        if replacement is not None and replacement["captured"] != captured:
            raise ValueError(f"App query does not match index {index} in this corpus")
        query = replacement["app"] if replacement is not None else captured
        paths = {kind: ytm_path(out, query, *variant) for kind, variant in YTM_VARIANTS.items()}
        answers = {kind: read_json(paths[kind]) if paths[kind] else None for kind in ("songs", "videos")}
        if replacement is not None:
            tracks = cached_deezer(out, "search/track", query)
            local_answers = (read_json(path) for kind, path in paths.items() if kind not in answers and path)
            if (not all(paths.values()) or not all(ytm_answer(answer) for answer in (*answers.values(), *local_answers))
                    or not isinstance(tracks, list)):
                raise ValueError(f"Missing answers for the app search at index {index}: run replay.py capture-queries")
            answered = True
        else:
            tracks = song.get("deezer", [])
            answered = bool(paths["songs"] and paths["videos"] and song.get("ytmSongs") and song.get("ytmVideos") and song.get("deezerAnswered"))
        if require_answers and (not answered or not song.get("deezerArtistsAnswered")):
            raise ValueError(f"Missing YouTube Music or Deezer answer at index {index}")
        results = analyze.rows(answers["songs"]) if paths["songs"] else []
        videos = analyze.rows(answers["videos"]) if paths["videos"] else []
        names = {r["id"]: f"{r['name']} | {' • '.join(r['details'])}" for r in results + videos if r["id"]}
        native = {}
        # One store can list several tracks by the same artist of exactly the same length.
        # Old captures without regional IDs cannot answer a lookup by track ID.
        for n in song["native"]:
            if n.get("trackId"):
                native.setdefault(n["store"], []).append({"trackId": n["trackId"], "trackName": n["title"], "artistName": n["artist"],
                                                         "collectionName": n["album"], "trackTimeMillis": song["lengthMs"]})
        replay.append({
            "title": song["title"], "artist": song.get("askedArtist", song["artist"]), "lengthMs": song["lengthMs"], "query": query,
            "capturedQuery": captured,
            "appleDown": apple_down, "sourceLengthMs": song["lengthMs"] if source_length else None,
            "us": [{"trackId": song["id"] if ms == song["lengthMs"] else None, "trackName": song["title"], "artistId": song.get("artistId"),
                    "artistName": song["artist"], "collectionName": song["album"], "trackTimeMillis": ms}
                   for ms in (song["editionsMs"] or [song["lengthMs"]])],
            "native": native,
            "deezer": [deezer_row(row) for row in tracks], "deezerArtists": song.get("deezerArtists", []),
            # Where in out, so a copy of the folder, as another task's or the build box's, still finds them.
            **{kind: path and os.path.relpath(path, out) for kind, path in paths.items()},
            "right": right_ids(song, results, videos), "names": names,
        })
    with open(os.path.join(out, "replay.json"), "w", encoding="utf-8") as kept:
        json.dump(replay, kept, ensure_ascii=False)
    print(f"{len(replay)} songs, {sum(1 for s in replay if s['right'])} with a right result", file=sys.stderr)


def run(out, label, apple_down=False, both=False, require_proofs=False, probe=False):
    """MatchReplayTest in the checkout this is run in, which may be another, e.g. origin/main's, with the same test file
    and gradle-box.sh; run again each time, as Gradle doesn't see that what it's served changed."""
    root = subprocess.run(["git", "rev-parse", "--show-toplevel"], capture_output=True, text=True, check=True).stdout.strip()
    env = dict(os.environ, MATCHCHECK_DIR=os.path.abspath(out), MATCHCHECK_LABEL=label, MATCHCHECK_APPLE_DOWN="1" if apple_down else "0", MATCHCHECK_BOTH="1" if both else "0", MATCHCHECK_REQUIRE_PROOFS="1" if require_proofs else "0", MATCHCHECK_PROBE="1" if probe else "0", GRADLE_BOX_MEMORY=os.environ.get("GRADLE_BOX_MEMORY", "7"))
    subprocess.run(["nice", "-n", "10", os.path.join(root, "scripts/gradle-box/gradle-box.sh"), "--max-workers=2",
                    ":app:testDebugUnitTest", "--tests", "*MatchReplayTest", "--rerun"], cwd=root, env=env, check=True)


def ytm_answer(answer):
    return isinstance(answer, dict) and isinstance(answer.get("contents"), (dict, list))


def capture_queries(out):
    """Keep answers to the app's own searches, discovered by MatchReplayTest rather than guessed in Python."""
    queries = read_json(os.path.join(out, "app-queries.json"))
    for index, replacement in queries.items():
        query = replacement["app"]
        for params, language in YTM_VARIANTS.values():
            if not ytm_answer(collect.ytm(out, query, params, language)):
                raise ValueError(f"YouTube Music did not answer app search at index {index} ({language}, {params})")
        if not isinstance(collect.deezer(out, query), list):
            raise ValueError(f"Deezer did not answer app search at index {index}")
    print(f"{len(queries)} app searches captured", file=sys.stderr)


def capture_proofs(out):
    """Capture the additional Apple searches and regional artist lookups the probe replay needed."""
    missing = read_json(os.path.join(out, "missing-proofs.json"))
    path = os.path.join(out, "candidate-proofs.json")
    proofs = read_json(path) if os.path.exists(path) else {}
    for key in missing:
        store, term = key.split("|", 1)
        if isinstance(proofs.get(key), list):
            continue
        if store.startswith("artist:"):
            path_and_query = "lookup?" + urllib.parse.urlencode({"id": term, "country": store.removeprefix("artist:")})
        else:
            # OkHttp uses %20 for spaces. Apple can reject the same search when it uses +.
            path_and_query = "search?" + urllib.parse.urlencode({"term": term, "entity": "song", "limit": 10, "country": store}, quote_via=urllib.parse.quote)
        answer = collect.fetch(out, "https://itunes.apple.com/" + path_and_query, pause=0.3)
        if answer is None or not isinstance(answer.get("results"), list):
            raise ValueError(f"Apple did not answer candidate search {key}")
        proofs[key] = answer["results"]
        with open(path, "w", encoding="utf-8") as kept:
            json.dump(proofs, kept, ensure_ascii=False)
    print(f"{len(missing)} candidate searches, {len(proofs)} answers kept", file=sys.stderr)
    capture_aliases(out)


def checked_artist_aliases(name, answer):
    """Match the MusicBrainz parser: one exact artist and artist-name aliases, not search hints."""
    matches = []
    for artist in answer.get("artists", []):
        if not artist.get("id", "").strip():
            continue
        names = {artist.get("name", "")} | {a.get("name", "") for a in artist.get("aliases", []) if a.get("type") == "Artist name"}
        names.discard("")
        if any(normalized(n) == normalized(name) for n in names):
            matches.append(names)
    return sorted(matches[0]) if len(matches) == 1 else []


def capture_aliases(out):
    missing = read_json(os.path.join(out, "missing-aliases.json"))
    path = os.path.join(out, "artist-aliases.json")
    aliases = read_json(path) if os.path.exists(path) else {}
    for name in missing:
        if isinstance(aliases.get(name), list):
            continue
        quoted = name.replace('"', '').replace('\\', '')
        url = "https://musicbrainz.org/ws/2/artist?" + urllib.parse.urlencode({"query": f'artist:"{quoted}"', "limit": 10, "fmt": "json"})
        request = urllib.request.Request(url, headers={"User-Agent": "Crosstune/1 (https://github.com/astrovm/crosstune)", "Accept": "application/json"})
        for attempt in range(4):
            try:
                with urllib.request.urlopen(request, timeout=30) as response:
                    answer = json.load(response)
                break
            except (OSError, ValueError) as error:
                if attempt == 3:
                    raise ValueError(f"MusicBrainz did not answer artist search {name}: {error}") from error
                time.sleep(2 * (attempt + 1))
        if not isinstance(answer.get("artists"), list):
            raise ValueError(f"MusicBrainz did not answer artist search {name}")
        aliases[name] = checked_artist_aliases(name, answer)
        with open(path, "w", encoding="utf-8") as kept:
            json.dump(aliases, kept, ensure_ascii=False)
        time.sleep(1)
    print(f"{len(missing)} artist searches, {len(aliases)} answers kept", file=sys.stderr)


MODES = ("names, alone", "names, asked", "latin, alone", "latin, asked")


def verdicts(out, label):
    with open(os.path.join(out, "replay.json"), encoding="utf-8") as kept:
        replay = json.load(kept)
    with open(os.path.join(out, f"replay-{label}.json"), encoding="utf-8") as kept:
        found = json.load(kept)
    result = {}
    for mode in MODES:
        for index, song in enumerate(replay):
            url = found[mode][index]
            if url is None:
                verdict = "nothing"
            else:
                video = url.rsplit("v=", 1)[-1]
                verdict = "right" if video in song["right"] else "wrong"
            result[(mode, index)] = (verdict, song["names"].get(url.rsplit("v=", 1)[-1], url) if url else "")
    return replay, result


def table(out, label, against=None, verbose=False):
    replay, now = verdicts(out, label)
    shown = {name: read_json(os.path.join(out, f"replay-{name}.json")).get("shown", {}) for name in filter(None, (label, against))}
    other = verdicts(out, against)[1] if against else None
    for mode in MODES:
        counts = {}
        for index in range(len(replay)):
            key = (now[(mode, index)][0],) + ((other[(mode, index)][0],) if other else ())
            counts[key] = counts.get(key, 0) + 1
        print(f"\n{mode}, {len(replay)} songs\n")
        print(f"| {label} |" + (f" {against} |" if against else "") + " Songs |")
        print("|---|" + ("---|" if against else "") + "---|")
        for key, n in sorted(counts.items()):
            print("| " + " | ".join(key) + f" | {n} |")
        for index, song in enumerate(replay):
            verdict, row = now[(mode, index)]
            was = other[(mode, index)] if other else None
            if verbose and (verdict == "wrong" or (was and was[0] != verdict)):
                print(f"  {song['artist']} - {song['title']}: {label} {verdict} {row}" + (f"; {against} {was[0]} {was[1]}" if was else ""))
                for rows, picked in shown[label][mode][index]:
                    print(f"    shown {len(rows)}, picked {picked}: {rows[:3]}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("prepare", "run", "capture-queries", "capture-proofs", "table"))
    parser.add_argument("out")
    parser.add_argument("label", nargs="?", default="head")
    parser.add_argument("--against")
    parser.add_argument("--source-length", action="store_true", help="use the collected length as the link's length")
    parser.add_argument("--apple-down", action="store_true", help="make Apple requests fail")
    parser.add_argument("--both", action="store_true", help="write LABEL-up and LABEL-down in one run")
    parser.add_argument("--require-answers", action="store_true", help="fail preparation if a YouTube Music answer is missing")
    parser.add_argument("--resume-queries", action="store_true", help="complete any earlier app query capture before preparing")
    parser.add_argument("--require-proofs", action="store_true", help="fail the replay if a candidate Apple search is missing")
    parser.add_argument("--probe", action="store_true", help="record app query differences, or candidate searches without using saved proofs")
    parser.add_argument("--also-latin", action="store_true", help="add captured Latin-artist queries for the same songs")
    parser.add_argument("-v", "--verbose", action="store_true")
    args = parser.parse_args()
    if args.action == "prepare":
        if args.resume_queries and os.path.isfile(os.path.join(args.out, "app-queries.json")):
            capture_queries(args.out)
        prepare(args.out, args.require_answers, args.also_latin, apple_down=args.apple_down, source_length=args.source_length)
    elif args.action == "run":
        run(args.out, args.label, args.apple_down, args.both, args.require_proofs, args.probe)
    elif args.action == "capture-queries":
        capture_queries(args.out)
    elif args.action == "capture-proofs":
        capture_proofs(args.out)
    else:
        table(args.out, args.label, args.against, args.verbose)


if __name__ == "__main__":
    main()
