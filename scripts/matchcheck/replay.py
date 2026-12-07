#!/usr/bin/env python3
"""Replay the songs collect.py kept through the real ExactMatcher, without the network.

    python3 scripts/matchcheck/replay.py prepare OUT       # OUT/replay.json: what each song is served, and which results are right
    python3 scripts/matchcheck/replay.py prepare OUT --apple-down --source-length
    python3 scripts/matchcheck/replay.py prepare OUT --require-answers  # fail if a search wasn't captured
    python3 scripts/matchcheck/replay.py run OUT LABEL [--apple-down | --both]  # --both writes LABEL-up and LABEL-down
    python3 scripts/matchcheck/replay.py capture-proofs OUT  # capture candidate searches recorded by a probe run
    python3 scripts/matchcheck/replay.py table OUT LABEL [--against OTHER] [-v]

Each song is looked for on YouTube Music as a link from another service would ask for it: by its
US store name and artist. Apple's US search answers with its editions, Apple's lookups in the JP,
KR and TW stores with the names they give the same recording, Deezer with what it found, and YouTube
Music with the songs and videos it gave. Four ways:
1. "names": the JP, KR and TW names served; "latin": not, as when a store has no other name.
2. "alone": no ChatGPT; "asked": ChatGPT picks a right result when it's shown one, and none otherwise.

A collected length is passed to the matcher. With --apple-down every Apple request fails.
A song result is right when one of its names is a name a store gives the song, by its artist. A video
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


def raw_path(out, url, body):
    """Where collect.fetch kept the answer to url and body; None when it never got one, so nothing is asked."""
    key = hashlib.sha256((url + json.dumps(body, sort_keys=True)).encode()).hexdigest()[:24]
    path = os.path.join(out, "raw", key + ".json")
    return path if os.path.exists(path) else None


def ytm_path(out, query, params, language="en"):
    return raw_path(out, collect.YTM_SEARCH, {"context": {"client": collect.YTM_CLIENT | {"hl": language}}, "query": query, "params": params})


# What YouTube adds to an artist's own channel's name, as ExactMatcher's CHANNEL_SUFFIXES: "Band - Topic", "BandVEVO".
CHANNEL_SUFFIXES = {"topic", "vevo", "official", "music", "tv"}
# Qobuz names the same artist both ways on this album: https://www.qobuz.com/us-en/album/kifak-inta-fairuz/mx9y215fx1z8a
ARTIST_ALIASES = {"fairouz": {"fairuz"}, "fairuz": {"fairouz"}}
# SongNames' leadingArticle, artistSeparator and conjunction, which split a credit into its artists. "feat", "ft" and
# "featuring" are whole words, so "FTISLAND" is no "ft" and "featuring" no "feat".
LEADING_ARTICLE = re.compile(r"^the\s+", re.IGNORECASE)
CREDIT_SEPARATOR = re.compile(r"\s*(?:,|&|\+|/|\bx\b|\b(?:featuring|feat|ft)(?=[.\s()\[\]]|$)\.?)\s*", re.IGNORECASE)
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
    for found in CREDIT_SEPARATOR.finditer(credit):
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
LETTER_IN_A_SHAPE = re.compile(r"(?:NEGATIVE )?(?:CIRCLED|SQUARED) LATIN (?:CAPITAL|SMALL) LETTER ")


def is_sign(c):
    """SongNames.isSign: a character normalized drops that NFKC reads as letters or digits, as "™" or "℃"."""
    if ord(c) < 0x80 or c.isspace() or c.isalpha() or c.isdigit() or LETTER_IN_A_SHAPE.match(unicodedata.name(c, "")):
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
    if not name:
        names = [part for piece in artist_names(narrow) for part in CONJUNCTION.split(piece)]
        return {artist_name(n) for n in [*names, narrow]} - {""}
    cuts = separator_spans(narrow)
    starts = [0] + [end for _, end in cuts]
    ends = [start for start, _ in cuts] + [len(narrow)]
    names, at = [], 0
    while at < len(starts):
        last = next((i for i in range(at, len(starts)) if artist_name(narrow[starts[at]:ends[i]]) == name), None)
        names += CONJUNCTION.split(narrow[starts[at]:ends[at]].strip()) if last is None else [narrow[starts[at]:ends[last]]]
        at = (at if last is None else last) + 1
    return {artist_name(n) for n in [*names, narrow]} - {""}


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
    return CREDIT_GUEST.sub("", credit)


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


def as_long(row, song, tolerance):
    """Whether a result is as long as the song's recording, give or take [tolerance]; one that says no length may be."""
    wanted, length = song.get("lengthMs"), row.get("lengthMs")
    return not wanted or length is None or abs(length - wanted) <= tolerance


def right_ids(song, results, videos):
    """The videoIds of the song results and videos that are the song: named so, and as long as its recording, as a
    1:35 TV edit is no 4:56 recording, whatever its name."""
    native = {analyze.bare(n["title"]) for n in song["native"]} | {analyze.normalize(n["title"]) for n in song["native"]}
    wanted = analyze.artists(song["artist"]) | {a for n in song["native"] for a in analyze.artists(n["artist"])}
    wanted |= {alias for artist in wanted for alias in ARTIST_ALIASES.get(artist, set())}

    def by_eye(row):
        return (song["artist"], row["name"]) in analyze.RIGHT_BY_EYE or (
            song["artist"] == "Toshiki Kadomatsu" and (song["title"], row["name"]) in analyze.RIGHT_MEDLEYS)

    def parts(row):
        return analyze.title_names(row["name"]) + [p for p in QUOTED.split(row["name"]) if p.strip()]

    def titled(row):
        # Named as the link's own title, in one of the names the row's title holds.
        return any(analyze.normalize(n) == analyze.normalize(song["title"]) or analyze.bare(n) == analyze.bare(song["title"]) for n in parts(row))

    def named(row):
        return titled(row) or any(analyze.bare(n) in native or analyze.normalize(n) in native for n in parts(row))

    def says_another(row):
        # What the song's names say together is no other version: "(シングルver.)" for "(Single Version)", as the matcher has it.
        # The names the matcher is served: the first a store gave, as one lookup gives one.
        titles = [song["title"]] + list({n["store"]: n["title"] for n in reversed(song["native"])}.values())
        return analyze.says_another_version_of(row["name"], titles, song["artist"])

    # A result that is the song, credited to all of its artist, says the credit is one name, as the matcher reads it: then a
    # result by a part of it, "DC" for "AC/DC", is another's (Issue #1474). Only one the matcher would open says so: one
    # with something to play, named as the link's own title as same_version reads it and no other version of it, and as
    # long as it. A name a store gives, "別", or one with a tag the link's title hasn't, "Song (Extra)", isn't one the
    # matcher's first pass reads as the song's.
    evidence = [r["details"][0] for r in results if r["id"] and same_version(song["title"], r["name"], (r["details"][1:2] or [""])[0])
                and not says_another(r) and as_long(r, song, SONG_LENGTH_MS)]
    whole = whole_credit(song["artist"], evidence)

    def by_whole(row):
        # As ExactMatcher.byWholeCredit: a credit whose leads are in another script, "リード feat. Guest" for "Lead", may be
        # all of it written another way, so it stays.
        credit = row["details"][0]
        return whole is None or whole_name(whole) in credited(credit, whole) or not leads_in_one_script(credited(without_guests(credit)), {whole_name(whole)})

    # Checked by eye, it's the song, whatever its name says: "(Directors Edit Version)" for "(Director's Edit Version)".
    ids = {r["id"] for r in results if r["id"] and as_long(r, song, SONG_LENGTH_MS) and (
        by_eye(r) or (named(r) and analyze.artists(r["details"][0]) & wanted and by_whole(r) and not says_another(r)))}
    named_only = set()
    for v in videos:
        if not v["id"] or not named(v) or says_another(v) or not as_long(v, song, VIDEO_LENGTH_MS):
            continue
        if own_channel(v["details"][0], [song["artist"]] + [n["artist"] for n in song["native"]] + ([] if whole else list(wanted)), whole):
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
    replay = []
    for song in songs:
        query = song["query"]
        songs_path, videos_path = ytm_path(out, query, collect.YTM_SONGS), ytm_path(out, query, collect.YTM_VIDEOS)
        if require_answers and (not songs_path or not videos_path or not song.get("ytmSongs") or not song.get("ytmVideos") or not song.get("deezerAnswered") or not song.get("deezerArtistsAnswered")):
            raise ValueError(f"Missing YouTube Music or Deezer answer for {query}")
        results = analyze.rows(read_json(songs_path)) if songs_path else []
        videos = analyze.rows(read_json(videos_path)) if videos_path else []
        names = {r["id"]: f"{r['name']} | {' • '.join(r['details'])}" for r in results + videos if r["id"]}
        native = {}
        for n in song["native"]:
            native.setdefault(n["store"], {"trackId": song["id"], "trackName": n["title"], "artistName": n["artist"], "collectionName": n["album"], "trackTimeMillis": song["lengthMs"]})
        localized = {f"songs-{language}": os.path.relpath(path, out) for language in ("ja", "ko", "zh-TW")
                     if (path := ytm_path(out, query, collect.YTM_SONGS, language))}
        replay.append({
            "title": song["title"], "artist": song.get("askedArtist", song["artist"]), "lengthMs": song["lengthMs"], "query": query,
            "appleDown": apple_down, "sourceLengthMs": song["lengthMs"] if source_length else None,
            "us": [{"trackId": song["id"], "trackName": song["title"], "artistName": song["artist"], "collectionName": song["album"], "trackTimeMillis": ms}
                   for ms in (song["editionsMs"] or [song["lengthMs"]])],
            "native": native,
            "deezer": [deezer_row(row) for row in song.get("deezer", [])], "deezerArtists": song.get("deezerArtists", []),
            # Where in out, so a copy of the folder, as another task's or the build box's, still finds them.
            "songs": songs_path and os.path.relpath(songs_path, out), "videos": videos_path and os.path.relpath(videos_path, out),
            "right": right_ids(song, results, videos), "names": names,
            **localized,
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


def capture_proofs(out):
    """Capture the exact additional Apple searches the probe replay needed."""
    missing = read_json(os.path.join(out, "missing-proofs.json"))
    path = os.path.join(out, "candidate-proofs.json")
    proofs = read_json(path) if os.path.exists(path) else {}
    for key in missing:
        store, term = key.split("|", 1)
        if isinstance(proofs.get(key), list):
            continue
        query = urllib.parse.urlencode({"term": term, "entity": "song", "limit": 10, "country": store})
        answer = collect.fetch(out, "https://itunes.apple.com/search?" + query, pause=0.3)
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
    parser.add_argument("action", choices=("prepare", "run", "capture-proofs", "table"))
    parser.add_argument("out")
    parser.add_argument("label", nargs="?", default="head")
    parser.add_argument("--against")
    parser.add_argument("--source-length", action="store_true", help="use the collected length as the link's length")
    parser.add_argument("--apple-down", action="store_true", help="make Apple requests fail")
    parser.add_argument("--both", action="store_true", help="write LABEL-up and LABEL-down in one run")
    parser.add_argument("--require-answers", action="store_true", help="fail preparation if a YouTube Music answer is missing")
    parser.add_argument("--require-proofs", action="store_true", help="fail the replay if a candidate Apple search is missing")
    parser.add_argument("--probe", action="store_true", help="record all candidate searches without using saved proofs")
    parser.add_argument("--also-latin", action="store_true", help="add captured Latin-artist queries for the same songs")
    parser.add_argument("-v", "--verbose", action="store_true")
    args = parser.parse_args()
    if args.action == "prepare":
        prepare(args.out, args.require_answers, args.also_latin, apple_down=args.apple_down, source_length=args.source_length)
    elif args.action == "run":
        run(args.out, args.label, args.apple_down, args.both, args.require_proofs, args.probe)
    elif args.action == "capture-proofs":
        capture_proofs(args.out)
    else:
        table(args.out, args.label, args.against, args.verbose)


if __name__ == "__main__":
    main()
