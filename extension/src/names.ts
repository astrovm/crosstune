// How two services' names for one song are compared. Ported from the app's SongNames.kt, so the
// same two names are the same song here and there. Left out: what only the app's fallbacks need
// (loose matching for queues, kanji, names in another script, covers).

import { phoneWords, TAG_CLOSES, TAG_OPENS, videoCaptionWord, WORD_EDGE } from "./captions.ts";
import { str } from "./json.ts";

const leadingArticle = /^the\s+/i;
const artistSeparator = /[,&+\/]|\bx\b|\b(?:featuring|feat|ft)(?=[.\s()\[\]]|$)\.?/gi;
// Mask only the sign, so every index still points to the name as written.
const knownBand = /(?<![\p{L}\p{N}])(?:AC\s*\/\s*DC|Simon\s*&\s*Garfunkel)(?![\p{L}\p{N}])/giu;

function keepBands(credit: string): string {
  return credit.replace(knownBand, (band) => band.replace(/[&/]/g, "-"));
}

const marks = /\p{M}+/gu;
const lettersAndDigits = /[^\p{L}\p{N}]+/gu;
const wordSplit = /[^a-z0-9]+/;

/** "Zion and Lennox" and "Zion & Lennox" are two names, whichever language says so. */
const conjunction = /\s+(?:and|y|und|et)\s+/i;

// A letter in another script still belongs to the word, as in "Giftを".
const GUEST_WORD = `(?:feat|ft|featuring)${WORD_EDGE}`;
const guestMarkers = new RegExp(GUEST_WORD, "giu");
const guestAtStart = new RegExp(`^${GUEST_WORD}`, "iu");

/** A guest credited in the title, as "(feat. Emel)", which some services leave out. */
const featuring = new RegExp(
  String.raw`\s*[(（\[［【〔]\s*${GUEST_WORD}[^()（）\[\]［］【】〔〕]*[)）\]］】〕](?!\p{M})` +
    String.raw`|(?<![\p{Nd}\s])\s+(?:feat|ft|featuring)\.?\s+([^()（）\[\]［］【】〔〕]*?)(?=\s*[(（\[［【〔]|$)`,
  "giu",
);

const EDITION_WORDS = String.raw`original|(?:album|single|short|original|radio)\s+(?:version|edit|mix)`;
/** Stores often leave the M/V label off a song's name. It can sit between other tags. */
const videoMark = phoneWords(String.raw`(?<!\s)(?:\s*[(（\[［【〔]\s*M/V\s*[)）\]］】〕]|\s+M/V\b)`, "giu");
/** The song a film or show opens, ends or plays it in, or its soundtrack. */
const TIE_IN = String.raw`主[題题][曲歌]|挿入歌|插曲|片[頭头尾]曲|\bOST\b|\btheme\s+song\b`;
/**
 * A letter of a tag: none of a bracket, nor the dash before another part of the name. An em dash, or a run
 * of them as Chinese writes a dash, sets a part apart however it's spaced, "Song—Remastered 2011", as the
 * app reads an edition. One right after the bracket or the spaces that start the tag is a letter of it,
 * "（—2011 Remaster" or "（ — 2011 Remaster", as the app reads it once those spaces are read.
 */
const IN_TAG = String.raw`(?:(?!\s[-–]\s|\s—|(?<![\s(（\[［【〔])—)[^()（）\[\]［］【】〔〕])`;

/**
 * A trailing tag that names no other recording: "Remastered 2012" and "Mono" anywhere in it, a
 * whole "Album Version" or "Original", or what film or show it's the song of. "Live",
 * "Acoustic" or "Remix" are other recordings, so they stay.
 */
const editionTag = phoneWords(
  String.raw`(?:\s+[-–]\s+|\s*—+\s*|\s*[(（\[［【〔])\s*(?:${EDITION_WORDS}|${IN_TAG}*\b(?:remaster(?:ed|iz(?:ed|ado|ada))?|mono|stereo)\b${IN_TAG}*|${IN_TAG}*(?:${TIE_IN})${IN_TAG}*)\s*[)）\]］】〕]?$`,
);

/** Words in a tag that make it another recording, though it also says it's remastered or in mono. */
const OTHER_RECORDING = new Set(["live", "remix", "acoustic", "demo", "instrumental", "unplugged", "karaoke", "cover", "session", "sessions"]);

// A recording note belongs to the row even when only the album carries it. A compilation name like
// "Acoustic Covers Collection" or a song like "Live Forever" has no such note.
const TAG_DASHES = "-–—";

const LIVE_WORDS = new Set(["live", "vivo", "directo"]);
const LIVE_PAIRS = new Set(["envivo", "aovivo", "endirecto"]);
const LIVE_MARKS = ["ライブ", "ライヴ", "现场", "現場", "演唱会", "演唱會", "라이브"].map(normalize);
const LIVE_NOTE_WORDS = new Set([
  "at", "from", "in", "on", "version", "ver", "performance", "recording", "session", "sessions", "concert", "tour",
]);
const LIVE_ALBUM_LABELS = new Set([
  "live", "live ver", "live version", "en vivo", "ao vivo", "ライブ", "ライヴ", "ライブバージョン", "ライヴバージョン", "现场版", "現場版", "라이브", "라이브버전",
].map(normalize));

const UNPLUGGED_MARKS = ["unplugged", "アンプラグド", "언플러그드"].map(normalize);
const VERSION_ENDINGS = new Set(["version", "versions", "ver", "edit", "バージョン", "버전"].map(normalize));
const TAKE_PAIRS = new Set(["offvocal", "offvoice"]);
const TAKE_MARKS = [
  "リミックス", "리믹스", "混音", "カバー", "カヴァー", "翻唱", "커버", "歌ってみた", "演奏してみた", "弾いてみた", "叩いてみた",
  "カラオケ", "伴唱", "卡拉ok", "노래방", "伴奏", "伴奏版", "オフボーカル", "オフヴォーカル", "オフボ", "インスト", "纯音乐", "純音樂", "인스트",
].map(normalize);

function kinds(entries: ReadonlyArray<readonly [string, string]>): Map<string, string> {
  const map = new Map<string, string>();
  for (const [take, list] of entries) {
    for (const word of list.split(" ")) map.set(word, take);
  }
  return map;
}

const TAKE_VERSION_WORDS = kinds([
  ["karaoke", "karaoke ktv"],
  ["instrumental", "instrumental inst"],
  ["acoustic", "acoustic unplugged acustico acustica"],
  ["demo", "demo"],
  ["cover", "cover"],
  ["piano", "piano"],
  ["guitar", "guitar"],
  ["remix", "remix"],
  ["music_box", "orgel musicbox"],
  ["a_cappella", "acapella acappella cappella"],
  ["short", "short"],
]);
const OTHER_PAIRS = kinds([
  ["instrumental", "offvocal offvoice"],
  ["short", "tvsize tvedit tvver opsize edsize"],
]);
const OTHER_LAST_WORDS = new Set(["remix", "cover", "karaoke", "instrumental"]);
const TAKE_QUALIFIERS = new Set(["version", "ver", "edit", "edition"]);
const TAKE_ENDINGS = new Set([...OTHER_LAST_WORDS, "remixes", "covers", "instrumentals", "inst"]);
const SHOW_PLACES = new Set(["in", "at", "from", "live"]);
const LIVE_PRESENTATION_WORDS = "live vivo directo unplugged mtv session sessions concert tour ライブ 라이브";
const LIVE_VER_PREDECESSORS = new Set(["live", "vivo", "directo", "unplugged", "mtv", "session", "sessions", "concert", "tour"]);
const MIX_QUALIFIERS = new Set(["stereo", "mono"]);

const OTHER_MARKS: ReadonlyArray<readonly [string, string]> = [...kinds([
  ["karaoke", "カラオケ 伴唱 卡拉ok 노래방"],
  ["instrumental", "伴奏 オフボーカル オフヴォーカル オフボ インスト 纯音乐 純音樂 伴奏版 인스트"],
  ["acoustic", "弾き語り アコースティック アンプラグド 어쿠스틱"],
  ["cover", "歌ってみた 演奏してみた 弾いてみた 叩いてみた カバー カヴァー 翻唱 커버"],
  ["remix", "リミックス 리믹스 混音"],
  ["piano", "ピアノ"],
  ["guitar", "ギター"],
  ["music_box", "オルゴール"],
  ["a_cappella", "アカペラ"],
  ["medley", "メドレー"],
  ["practice", "練習"],
  ["short", "ショートバージョン ショートver ショートサイズ tvサイズ"],
])].map(([mark, take]) => [normalize(mark), take]);

const concertAlbum = /^(?:mtv unplugged\b|unplugged(?:$| in .)|live (?:at|in|from) )/u;

function isDigits(word: string): boolean {
  return /^\d+$/.test(word);
}

function dropLeadingDigits(list: string[]): string[] {
  const first = list.findIndex((word) => !isDigits(word));
  return first < 0 ? [] : list.slice(first);
}

function withoutQualifiers(list: string[], qualifiers: ReadonlySet<string>): string[] {
  const last = list.findLastIndex((word) => !qualifiers.has(word) && !isDigits(word));
  return list.slice(0, last + 1);
}

function writtenWords(title: string): string[] {
  return title.normalize("NFD").replace(marks, "").toLowerCase().split(lettersAndDigits).filter((word) => word !== "");
}

function afterSpacedDashes(name: string): string[] {
  const cuts: number[] = [];
  for (let at = 1; at < name.length - 1; at++) {
    if (TAG_DASHES.includes(name.charAt(at)) && /\s/.test(name.charAt(at - 1)) && /\s/.test(name.charAt(at + 1))) {
      cuts.push(at);
    }
  }
  return cuts.map((from, i) => name.slice(from, cuts[i + 1] ?? name.length));
}

function tagsOf(name: string): string[] {
  const tags: string[] = [];
  let depth = 0;
  let start = 0;
  for (let at = 0; at < name.length; at++) {
    const ch = name.charAt(at);
    if (TAG_OPENS.includes(ch)) {
      if (depth++ === 0) start = at + 1;
    } else if (TAG_CLOSES.includes(ch) && depth > 0) {
      if (--depth === 0) tags.push(name.slice(start, at));
    }
  }
  return [...tags, ...afterSpacedDashes(name)];
}

function scriptRuns(word: string): string[] {
  return Array.from(word.matchAll(/[a-z0-9]+|[^a-z0-9]+/g), ([run]) => run);
}

function endsInTake(list: string[]): boolean {
  const last = str(list.at(-1));
  const pair = list.slice(-2).join("");
  return TAKE_ENDINGS.has(last) || TAKE_PAIRS.has(pair) || TAKE_MARKS.some((mark) => last.endsWith(mark));
}

function unpluggedTag(tag: string): boolean {
  const list = dropLeadingDigits(writtenWords(tag).map(normalize).flatMap(scriptRuns));
  const first = list[0] ?? "";
  const mark = UNPLUGGED_MARKS.find((candidate) => first.startsWith(candidate));
  if (mark === undefined) return false;
  if (mark === "unplugged" && first !== "unplugged") return false;
  return !endsInTake(withoutQualifiers(list, VERSION_ENDINGS));
}

function allExcused(list: string[], target: string, ok: (before: string | undefined, after: string | undefined) => boolean): boolean {
  return list.every((word, i) => word !== target || ok(list[i - 1], list[i + 1]));
}

function isMixYear(word: string): boolean {
  return /^(?:19|20)\d\d$/.test(word);
}

function isExcusedVer(list: string[]): boolean {
  return allExcused(list, "ver", (before) => before !== undefined && (LIVE_VER_PREDECESSORS.has(before) || LIVE_MARKS.some((mark) => before.endsWith(mark))));
}

function isExcusedMix(list: string[]): boolean {
  return allExcused(list, "mix", (before) => before !== undefined && (MIX_QUALIFIERS.has(before) || isMixYear(before)));
}

function liveCutKinds(name: string): Set<string> {
  const cuts = new Set<string>();
  for (const tag of tagsOf(withoutGuestsIn(name, true, "guestNames", true).normalize("NFKC"))) {
    if (otherTakesOf(tag).has("short")) cuts.add("short");
    const list = writtenWords(tag).flatMap(scriptRuns);
    if (!isExcusedVer(list)) cuts.add("ver");
    if (!isExcusedMix(list)) cuts.add("mix");
  }
  return cuts;
}

function saysAnotherVersionThanLive(name: string): boolean {
  const narrow = name.normalize("NFKC");
  if (otherTakesOf(narrow).has("short")) return true;
  const list = writtenWords(narrow).flatMap(scriptRuns);
  const excused = [
    LIVE_PRESENTATION_WORDS,
    isExcusedVer(list) ? "ver" : "",
    allExcused(list, "acustico", (before, after) => before === "mtv" || after === "mtv") ? "acustico" : "",
    isExcusedMix(list) ? "mix" : "",
  ].join(" ");
  return saysAnotherVersion(name, excused, "");
}

function tagNamesUnpluggedShow(tag: string): boolean {
  if (saysAnotherVersionThanLive(tag)) return false;
  let open = -1;
  for (let i = 0; i < tag.length; i++) {
    if (TAG_OPENS.includes(tag.charAt(i))) {
      open = i;
      break;
    }
  }
  const head = open >= 0 ? tag.slice(0, open) : tag;
  const list = wordList(head);
  if (list.some((word, i) => (word === "acustico" && list[i + 1] === "mtv") || (word === "mtv" && list[i + 1] === "acustico"))) return true;
  const at = list.indexOf("unplugged");
  if (at < 0) return false;
  const before = list.slice(0, at);
  const validPrefix = before.length === 0 || (before.length === 1 && (before[0] === "mtv" || before[0] === "live"));
  const next = list[at + 1];
  return validPrefix && (next === undefined || SHOW_PLACES.has(next));
}

function trailingTake(list: string[]): string | undefined {
  const last = str(withoutQualifiers(list, TAKE_QUALIFIERS).at(-1));
  return OTHER_LAST_WORDS.has(last) ? last : undefined;
}

function lastTakeOf(list: string[], alreadyTake: boolean): string | undefined {
  const by = list.indexOf("by");
  const beforeBy = by >= 0 ? list.slice(0, by) : list;
  if (alreadyTake) return beforeBy.findLast((word) => OTHER_LAST_WORDS.has(word));
  return trailingTake(list) ?? trailingTake(beforeBy);
}

function otherTakesOf(tag: string): Set<string> {
  const list = dropLeadingDigits(wordList(tag));
  const first = list[0];
  const pair = list.slice(0, 2).join("");
  const other = LIVE_WORDS.has(str(first)) ? list.slice(1)
    : LIVE_PAIRS.has(pair) ? list.slice(2)
    : list;
  const letters = normalize(tag).replace(/^\d+/, "");
  const liveMark = LIVE_MARKS.find((mark) => letters.startsWith(mark));
  const afterLive = liveMark !== undefined ? letters.slice(liveMark.length) : letters;
  const start = OTHER_MARKS.find(([mark]) => afterLive.startsWith(mark))?.[1]
    ?? TAKE_VERSION_WORDS.get(other[0] ?? "")
    ?? OTHER_PAIRS.get(other.slice(0, 2).join(""));
  const direct = lastTakeOf(other, start !== undefined) ?? start;
  const result = new Set<string>();
  if (direct !== undefined) result.add(direct);
  for (const nested of tagsOf(tag)) {
    for (const take of otherTakesOf(nested)) result.add(take);
  }
  return result;
}

function isLiveTag(tag: string): boolean {
  const list = dropLeadingDigits(wordList(tag));
  const [first, following] = list;
  if (LIVE_WORDS.has(str(first))) {
    if (first !== "live" || following === undefined) return true;
    if (LIVE_NOTE_WORDS.has(following) || isDigits(following) || otherTakesOf(tag).size > 0) return true;
  }
  if (LIVE_PAIRS.has(list.slice(0, 2).join(""))) return true;
  const letters = normalize(tag).replace(/^\d+/, "");
  return LIVE_MARKS.some((mark) => letters.startsWith(mark));
}

function takesInTags(name: string): Set<string> {
  const takes = new Set<string>();
  for (const tag of tagsOf(name.normalize("NFKC"))) {
    if (unpluggedTag(tag) || tagNamesUnpluggedShow(tag)) {
      takes.add("live");
      for (const nested of tagsOf(tag)) {
        for (const take of otherTakesOf(nested)) takes.add(take);
      }
    } else {
      for (const take of otherTakesOf(tag)) takes.add(take);
      if (isLiveTag(tag)) takes.add("live");
    }
  }
  return takes;
}

function looseTakes(title: string): Set<string> {
  const text = withoutFeaturing(title).normalize("NFKC");
  const list = wordList(text);
  const letters = normalize(text);
  const takes = new Set<string>();
  for (const word of list) {
    const take = TAKE_VERSION_WORDS.get(word);
    if (take !== undefined) takes.add(take);
  }
  // Each word after the first with the one before it: [at] counts from the second word.
  for (const [at, word] of list.slice(1).entries()) {
    const take = OTHER_PAIRS.get(`${list[at]}${word}`);
    if (take !== undefined) takes.add(take);
  }
  for (const [mark, take] of OTHER_MARKS) {
    if (letters.includes(mark)) takes.add(take);
  }
  return takes;
}

function titleNotes(title: string): Set<string> {
  const cleaned = withoutEditionTag(title);
  const tags = takesInTags(cleaned);
  if ([...tags].some((take) => take !== "live")) return tags;
  return new Set([...tags, ...looseTakes(cleaned)]);
}

function albumNotes(name: string, song: string): Set<string> {
  const narrow = name.normalize("NFKC");
  const album = narrow.toLowerCase().trim();
  // "Live" on "Live" can be a single named after the song.
  let concert = concertAlbum.test(album) || (LIVE_ALBUM_LABELS.has(normalize(narrow)) && !same(narrow, bareTitle(song)));
  const notes = new Set<string>();
  const cleaned = withoutEditionTag(narrow);
  for (const tag of tagsOf(cleaned)) {
    if (unpluggedTag(tag) || tagNamesUnpluggedShow(tag)) {
      concert = true;
      for (const nested of tagsOf(tag)) {
        for (const take of otherTakesOf(nested)) notes.add(take);
      }
    } else {
      for (const take of otherTakesOf(tag)) notes.add(take);
    }
  }
  if (!concert) {
    for (const tag of tagsOf(narrow)) {
      if (unpluggedTag(tag) || tagNamesUnpluggedShow(tag) || isLiveTag(tag)) concert = true;
    }
  }
  // A live remix belongs to the remix. Unplugged on its own is a concert.
  if (concert && notes.size === 0) notes.add("live");
  return notes;
}

/** A row must say the take the source album names, even if both titles are plain. */
export function anotherAlbumTake(album: string, title: string, sourceAlbum?: string, candidate?: string): boolean {
  const onSource = albumNotes(str(sourceAlbum), title);
  const requested = new Set([...titleNotes(title), ...onSource]);
  const found = new Set([...takesInTags(withoutEditionTag(str(candidate))), ...albumNotes(album, candidate ?? title)]);
  return requested.has("live") !== found.has("live") || [...found].some((take) => !requested.has(take)) || [...onSource].some((take) => !found.has(take));
}

/** A recording label can move from the album to the title, or from the title to the album. */
export function sameRecording(title: string, candidate: string, album: string, sourceAlbum?: string): boolean {
  if (anotherAlbumTake(album, title, sourceAlbum, candidate)) return false;
  const liveRequested = titleNotes(title).has("live") || albumNotes(str(sourceAlbum), title).has("live");
  if (liveRequested) {
    const sourceCuts = liveCutKinds(title);
    if ([...liveCutKinds(candidate)].some((cut) => !sourceCuts.has(cut))) return false;
  }
  const release = (name: string, song: string) => albumNotes(name, song).has("live") ? name + " Live Unplugged" : name;
  return sameVersion(title, candidate, release(album, candidate)) ||
    (albumNotes(str(sourceAlbum), title).size > 0 && sameVersion(candidate, title, release(str(sourceAlbum), title)));
}

const DASHES = "-–—";
const EM_DASH = "—";
const space = /\s/;

/** Whether [letter] is one of [set]: never what's read past either end of a name, "". */
function oneOf(set: string, letter: string): boolean {
  return letter !== "" && set.includes(letter);
}

/** Letters and digits only, no marks and no case: "Édition" and "Edition" are one word. */
export function normalize(text: string): string {
  return text.normalize("NFD").replace(marks, "").toLowerCase().replace(lettersAndDigits, "");
}

/** The words written in letters and digits, in order, as [words] reads them. */
function wordList(title: string): string[] {
  return title.normalize("NFD").replace(marks, "").toLowerCase().split(wordSplit).filter((word) => word !== "");
}

/** The words written in letters and digits: another script's are what the other title spells out. */
export function words(title: string): Set<string> {
  return new Set(wordList(title));
}

/**
 * A spaced dash ends a guest's name even when what follows is a subtitle, as in "Song feat. Rae - Part 1".
 * A wide bracket after the marker is part of the guest's name, "feat. 나비（NAVi）", unless it holds a take
 * or an edition, "Song ft. X（Remix）", as the app reads it.
 */
export function withoutFeaturing(title: string, keepSubtitle = true): string {
  return withoutGuestsIn(title, keepSubtitle, "guestNames");
}

/**
 * How [withoutGuestsIn] reads a guest's marker and brackets: in plain letters, with wide brackets as the app's guest
 * reader reads them; in plain letters, "ｆｔ．" as "ft."; or as written, so a marker is one only in plain letters.
 */
type GuestReading = "guestNames" | "plain" | "written";

/** [title] without its guests, read as [reading] says. */
function withoutGuestsIn(title: string, keepSubtitle: boolean, reading: GuestReading, recordingNotes = false): string {
  // After the first pass, an edition cut can expose only a guest marked in the original spelling.
  const { letters, original } = reading === "written" ? { letters: title, original: (at: number) => at } : plainLetters(title);
  const read = reading === "guestNames" && /[（［）］]/.test(letters) ? guestBracketsOnly(letters, recordingNotes) : letters;
  let kept = "";
  let from = 0;
  featuring.lastIndex = 0;
  for (let match = featuring.exec(read); match !== null; match = featuring.exec(read)) {
    kept += title.slice(from, original(match.index));
    const guest = str(match[1]);
    const dash = /\s+[-–—－]\s/u.exec(guest);
    let end = match.index + match[0].length;
    if (keepSubtitle && dash !== null) {
      const tag = guest.slice(dash.index);
      // A bracket can hide the edition from the end check, as in "ft. X - Remastered (Live)".
      if (end === read.length || !editionBeforeBracket(guest.slice(dash.index + dash[0].length - 1))) end -= tag.length;
    }
    from = original(end);
    // What's left at a dash is read for guests again, "X ft. A - Hate (Video) ft. B", as the app reads it.
    featuring.lastIndex = end;
  }
  return kept + title.slice(from);
}

/** Letters, numbers and the three characters NFKC reads as a single full stop. */
const NOT_PLAIN = /(?![a-z0-9])[\p{L}\p{N}．﹒․]/giu;

interface PlainLetters {
  letters: string;
  /** Where in the title a place of [letters] is, asked from the start on: styled letters can take two places in it. */
  original: (at: number) => number;
}

/** [title] in plain letters, and where each of them is in [title], so the words read keep their places as written. */
function plainLetters(title: string): PlainLetters {
  const starts: number[] = [];
  const letters = title.replace(NOT_PLAIN, (letter, at: number) => {
    const plain = narrowLetter(letter);
    if (plain.length < letter.length) starts.push(at - starts.length);
    return plain;
  });
  let extra = 0;
  function original(at: number) {
    while ((starts[extra] ?? Infinity) < at) extra++;
    return at + extra;
  }
  return { letters, original };
}

/**
 * Whether [title] has a guest's marker, or the full stop after one, in styled or wide letters, "ｆｔ．" or "𝐟𝐞𝐚𝐭.", as the
 * app's withoutEditionTag looks for one: wherever a word ends on "feat", "ft" or "featuring".
 */
function marksGuestWide(title: string): boolean {
  const { letters, original } = plainLetters(title);
  for (const marker of letters.matchAll(guestMarkers)) {
    const at = original(marker.index);
    if (!title.startsWith(marker[0], at)) return true;
    const length = marker[0].length;
    if (letters.charAt(marker.index + length) === "." && title.charAt(at + length) !== ".") return true;
  }
  return false;
}

/** [title] without each guest read in plain letters, one inside another too, or all of [title] if that leaves none of it. */
function withoutPlainGuests(title: string, keepSubtitle: boolean): string {
  let kept = title;
  for (let cut = withoutGuestsIn(title, keepSubtitle, "plain"); cut !== kept; cut = withoutGuestsIn(kept, keepSubtitle, "plain")) kept = cut;
  return kept.trim() === "" ? title : kept;
}

const WIDE_OPENS = "（［";
const WIDE_CLOSES = "）］";
const GUEST_OPENS = "([【〔";
const GUEST_CLOSES = ")]】〕";
const GUEST_BRACKETS = GUEST_OPENS + GUEST_CLOSES + WIDE_OPENS + WIDE_CLOSES;
/** What a wide bracket of a guest's name is read as: no bracket, nor a space or a letter of a word. */
const NAME_BRACKET = "\uE000";

/**
 * [read] with each wide bracket that's part of a guest's name read as none: all but one that opens a guest,
 * "（feat. Guest）", and one outside every bracket that holds a take or an edition, "（Remix）", with the ones
 * that close them. Each letter is read for one bracket at most.
 */
function guestBracketsOnly(read: string, recordingNotes = false): string {
  const opened: boolean[] = [];
  // How many of the brackets the guest reader reads are open here: within one, a wide bracket is the guest's.
  let depth = 0;
  let kept = "";
  for (let at = 0; at < read.length; at++) {
    const letter = read.charAt(at);
    const kind = WIDE_OPENS.indexOf(letter);
    let shown = true;
    if (kind >= 0) {
      shown = opensGuest(read, at + 1) || (depth === 0 && namesRecordingIn(read, at, kind, recordingNotes));
      opened.push(shown);
    } else if (WIDE_CLOSES.includes(letter)) {
      shown = opened.pop() === true;
    }
    kept += shown ? letter : NAME_BRACKET;
    if (!shown) continue;
    if (kind >= 0 || GUEST_OPENS.includes(letter)) depth++;
    else if (depth > 0 && GUEST_BRACKETS.includes(letter)) depth--;
  }
  return kept;
}

/** Whether a guest marker starts at [from] in [read], or after the spaces there. */
function opensGuest(read: string, from: number): boolean {
  let at = from;
  // Past the end there's no letter, "", and so no space.
  while (space.test(read.charAt(at))) at++;
  return guestAtStart.test(read.slice(at, at + LONGEST_WORD));
}

/** The most letters [opensGuest] reads: "featuring" and the one after it. */
const LONGEST_WORD = 10;

const NON_LATIN_END = /(?=\p{L})\P{Script=Latin}$/u;

function isWideLiveCut(read: string, open: number, inner: string): boolean {
  if (isRecordingNote(inner)) return true;
  const list = writtenWords(inner.normalize("NFKC")).flatMap(scriptRuns);
  if (!isExcusedVer(list)) return true;
  return !isExcusedMix(list) && !NON_LATIN_END.test(read.slice(0, open).trimEnd());
}

/** Whether the wide bracket at [open], of [kind], holds a take or an edition up to its own close, with no bracket between. */
function namesRecordingIn(read: string, open: number, kind: number, recordingNotes = false): boolean {
  let close = open + 1;
  while (close < read.length && !GUEST_BRACKETS.includes(narrowLetter(read.charAt(close)))) close++;
  if (read.charAt(close) !== WIDE_CLOSES.charAt(kind)) return false;
  const inner = read.slice(open + 1, close);
  const tag = `(${inner})`;
  return saysTake(tag) || editionTag.exec(tag)?.index === 0 || (recordingNotes && isWideLiveCut(read, open, inner));
}

/** Like Android's NarrowText, read "﹙" as "(" but keep "⑴" whole. Expanding it would invent a pair of brackets. */
function narrowLetter(letter: string): string {
  const plain = letter.normalize("NFKC");
  return plain.length === 1 ? plain : letter;
}

/** Whether a tag says it's a take, as the app's takesInTags reads one without an unclear live. */
function saysTake(tag: string): boolean {
  return tagsOf(tag.normalize("NFKC")).some((each) => otherTakesOf(each).size > 0 || isLiveTag(each));
}

/**
 * Whether [tag], what follows a guest's dash, is an edition and the last tag before a bracket. Any dash
 * reads as a hyphen there, "ft. X － Album Version (Live)", so a second one between spaces starts another tag, as in
 * the app: an edition's letters never read past one.
 */
function editionBeforeBracket(tag: string): boolean {
  return editionTag.exec(` -${tag.replace(/[—－]/gu, "-")}`)?.index === 0 && ![...words(tag)].some((word) => OTHER_RECORDING.has(word));
}

/**
 * "Song - Remastered 2012", "Song (2003 Remaster)" and "Song (feat. A)" are the song itself;
 * "Song (Live; 2013 Remaster)" and "Song - Stereo MC's Remix" are other recordings, so they keep
 * their tags.
 */
export function withoutEditionTag(title: string, keepSubtitle = true): string {
  // As the app reads it, a guest marked in styled or wide letters, "Song ｆｔ． A", goes before any tag. What's left is
  // read as written, so a tag cut later leaves such a guest, "Song ｆｔ． A —Remastered）", and frees one in plain letters.
  let stripped = marksGuestWide(title) ? withoutPlainGuests(title, keepSubtitle) : title;
  // "Song - 2012 Remaster (Mono)" has two, and a title that's only a tag is left as it is.
  for (;;) {
    // As the app reads it, a wide bracket here is read as a bracket: "Song feat. 나비（NAVi）" keeps "（NAVi）".
    const unfeatured = withoutGuestsIn(stripped, keepSubtitle, "written").replace(videoMark, "");
    const tag = editionTag.exec(unfeatured)?.[0] ?? "";
    if ([...words(tag)].some((word) => OTHER_RECORDING.has(word))) return unfeatured;
    const shorter = unfeatured.replace(editionTag, "");
    if (shorter === stripped || shorter.trim() === "") return stripped;
    stripped = shorter;
  }
}

/**
 * "A & B feat. C" is credited as just "A" on some services, so each name counts on its own, and
 * "The" doesn't count. The whole credit counts too, for a name that holds a separator: "125, Rue
 * Montmartre" is one artist, not a "125" and a "Rue Montmartre".
 */
export function artists(credit: string): Set<string> {
  credit = credit.normalize("NFKC");
  const list = keepBands(credit) === credit ? credit : asList(credit);
  const names = [...artistNames(list).flatMap((name) => name.split(conjunction)), credit];
  return new Set(names.map((name) => normalize(name.replace(leadingArticle, ""))).filter((name) => name !== ""));
}

/** Each name in a credit, split on the separators services use between them. */
export function artistNames(credit: string): string[] {
  const names: string[] = [];
  let start = 0;
  const first = credit.search(/\S/);
  for (const match of keepBands(credit).matchAll(artistSeparator)) {
    if (match.index === first && match[0].length === 1 && credit.slice(first + 1).trim() !== "") continue;
    const name = credit.slice(start, match.index).trim();
    if (name !== "") names.push(name);
    start = match.index + match[0].length;
  }
  const last = credit.slice(start).trim();
  if (last !== "") names.push(last);
  return names;
}

const leadGuestOpen = "([（［";
const leadGuestClose = ")]）］";
const leadSeparators = new Set([",", "，", "&", "＆", "+", "＋", "/", "／", ";", "；", "、"]);
const leadGuestStart = /^(?:featuring|feat|ft)(?:\.|\s)/i;
const leadWrittenGuest = /\s+(?:featuring|feat|ft)(?:\.\s*|\s+)(.*)$/i;
// A capital V. can be a middle initial. A multiplication sign needs no spaces.
const laterNameJoin = /(?<=[\s(\[【〔])(?:with|versus|vs\.?|con|v\.)(?=\s)|×/gi;
const leadWordJoin = /(?<=[\s(\[【〔])(?:with|versus|vs\.?|con|v\.|x|and|y|und|et)(?=\s)|×/gi;

function asList(credit: string): string {
  const first = credit.search(/\S/);
  return credit.replace(laterNameJoin, (join: string, index: number) => index <= first || join === "V." ? join : ",");
}

// A leading parenthesized artist can be the name of the act itself. Keep it for
// service lookups. When comparing partial names, a guest alone cannot prove a lead.
function withoutLeadGuests(credit: string, keepFirst = true): string {
  let result = "";
  let at = 0;
  while (at < credit.length) {
    const open = leadGuestOpen.indexOf(credit.charAt(at));
    if (open >= 0 && (!keepFirst || result !== "")) {
      const close = credit.indexOf(leadGuestClose.charAt(open), at + 1);
      if (close >= 0) {
        const inside = credit.slice(at + 1, close).trim();
        const marker = leadGuestStart.exec(inside);
        if (marker !== null && normalize(inside.slice(marker[0].length)) !== "") {
          at = close + 1;
          continue;
        }
      }
    }
    result += credit[at];
    at++;
  }
  const rest = result.trim();
  const written = leadWrittenGuest.exec(rest);
  if (written !== null && normalize(str(written[1])) !== "") return rest.slice(0, written.index);
  return rest;
}

function withoutGuests(credit: string): string {
  const trimmed = credit.normalize("NFKC").trim();
  if (leadGuestStart.test(trimmed)) return "";
  const rest = withoutLeadGuests(trimmed, false);
  return leadGuestStart.test(rest) ? "" : rest;
}

/** A service can credit just the guest. Where both list several artists, a shared guest cannot identify the lead. */
export function shareArtist(one: string, other: string): boolean {
  const ours = artists(one);
  const theirs = artists(other);
  if (ours.size === 1 || theirs.size === 1) return [...theirs].some((name) => ours.has(name));
  const leads = artists(withoutLeadGuests(one.normalize("NFKC")));
  return [...artists(withoutLeadGuests(other.normalize("NFKC")))].some((name) => leads.has(name));
}

/** The credit before its guests as one name, including signs such as the slash in AC/DC. */
export function wholeArtist(credit: string): string {
  return normalize(withoutLeadGuests(credit.normalize("NFKC")).replace(leadingArticle, ""));
}

/** Known groups keep their punctuation even when the service has no result by the group. */
export function bandName(credit: string): string | undefined {
  const lead = withoutLeadGuests(credit.normalize("NFKC"));
  const name = lead.replace(leadingArticle, "");
  return name.match(knownBand)?.[0] === name ? lead : undefined;
}

/** A known name can span several parts of a credit, as in "AC / DC & Guest". */
export function creditsArtist(credit: string, whole: string): boolean {
  if (wholeArtist(credit) === whole || artists(credit).has(whole)) return true;
  const parts = artistNames(withoutLeadGuests(credit.normalize("NFKC")));
  for (let start = 0; start < parts.length; start++) {
    let name = "";
    for (let end = start; end < parts.length; end++) {
      const part = parts[end] ?? "";
      name += normalize(start === end ? part.replace(leadingArticle, "") : part);
      if (name === whole) return true;
      if (!whole.startsWith(name)) break;
    }
  }
  return false;
}

function firstListArtist(credit: string): string {
  const isContent = (ch: string) => ch.trim() !== "" && !leadSeparators.has(ch);
  let first = -1;
  let last = -1;
  for (let i = 0; i < credit.length; i++) {
    if (isContent(credit[i] ?? "")) {
      if (first < 0) first = i;
      last = i;
    }
  }
  if (first < 0) return credit;
  const protectedName = keepBands(credit);
  for (let i = first + 1; i < last; i++) {
    if (leadSeparators.has(protectedName.charAt(i))) return credit.slice(0, i).trim();
  }
  return credit;
}

function firstBeforeJoiner(credit: string): string {
  const first = credit.search(/\S/);
  for (const match of credit.matchAll(leadWordJoin)) {
    if (match.index > first && match[0] !== "V.") {
      return credit.slice(0, match.index).replace(/[\s(\[【〔]+$/, "");
    }
  }
  return credit;
}

// A punctuation-only first name cannot be used for a retry or a partial match.
function firstCredit(credit: string): string {
  return firstBeforeJoiner(firstListArtist(withoutLeadGuests(credit)));
}

/** The first artist credited in [credit], when it names more than one; undefined when [credit] names one or none. */
export function leadArtist(credit: string): string | undefined {
  const trimmed = credit.normalize("NFKC").trim();
  if (trimmed === "" || leadGuestStart.test(trimmed)) return undefined;
  const lead = firstCredit(trimmed);
  if (lead === trimmed) return undefined;
  const key = normalize(lead);
  return key !== "" && key !== normalize(credit) ? lead : undefined;
}

/** When the title itself is only signs, they distinguish "÷ (Deluxe)" from "+ (Deluxe)". */
function titleKey(title: string): string {
  const bare = bareTitle(title);
  const signs = normalize(bare) === "" ? bare.replace(/\s/g, "") : "";
  return signs + normalize(title);
}

/** The same name, whatever punctuation, spacing, accents or case write it. */
export function same(one: string, other: string): boolean {
  return titleKey(withoutEditionTag(one)) === titleKey(withoutEditionTag(other));
}

/**
 * The name without what it adds in brackets or after a dash: "Song (2018 Remix) (2024 Remaster)" is "Song".
 * A dash sets a tag apart between spaces, and an em dash also unspaced where a note of the recording or an
 * edition follows it, "Song—Live", as the app reads it: it joins two words otherwise, "Love—Hate". Each tag goes in turn,
 * read from where each bracket and dash before a place is, so a long name is read once.
 */
export function bareTitle(title: string): string {
  const text = title.trim();
  const marks = trailingMarks(text);
  let end = text.length;
  for (;;) {
    const start = tagStart(text, marks, end);
    if (start === undefined) break;
    const kept = spacesStart(text, start);
    if (kept === 0) break;
    end = kept;
  }
  return text.slice(0, end);
}

interface TrailingMarks {
  /** The last bracket before each place, or -1. */
  bracket: Int32Array;
  /** The last dash before each place, an em dash that joins words aside, or -1. */
  dash: Int32Array;
}

function trailingMarks(text: string): TrailingMarks {
  // What an em dash sets apart is read up to the next dash or bracket that opens, so each letter is read for one at most.
  const tagDashes = new Uint8Array(text.length);
  let stop = text.length;
  for (let at = text.length - 1; at >= 0; at--) {
    const letter = text.charAt(at);
    if (oneOf(DASHES, letter) && !joinsWords(text, at, stop)) tagDashes[at] = 1;
    if (oneOf(DASHES, letter) || oneOf(TAG_OPENS, letter)) stop = at;
  }
  const marks = { bracket: new Int32Array(text.length + 1), dash: new Int32Array(text.length + 1) };
  let bracket = -1;
  let dash = -1;
  for (let at = 0; at < text.length; at++) {
    marks.bracket[at] = bracket;
    marks.dash[at] = dash;
    const letter = text.charAt(at);
    if (oneOf(TAG_OPENS, letter) || oneOf(TAG_CLOSES, letter)) bracket = at;
    if (tagDashes[at] === 1) dash = at;
  }
  marks.bracket[text.length] = bracket;
  marks.dash[text.length] = dash;
  return marks;
}

/** The mark [marks] keeps for [place]: each place up to the end of the name has one, so the read is always a number. */
function markAt(marks: Int32Array, place: number): number {
  return Number(marks[place]);
}

/** Whether the dash at [at] is an em dash that joins two words: unspaced on a side, with no note or edition up to [stop]. */
function joinsWords(text: string, at: number, stop: number): boolean {
  if (text.charAt(at) !== EM_DASH) return false;
  const spaced = space.test(text.charAt(at - 1)) && space.test(text.charAt(at + 1));
  return !spaced && !namesRecording(text.slice(at + 1, stop));
}

/** Whether [text], after a dash, says which recording it is, as the app reads a note: "Live at Wembley", or an edition. */
function namesRecording(text: string): boolean {
  return isRecordingNote(text) || editionTag.test(` - ${text}`);
}

/**
 * Words a note of a recording is made of, as the app's RecordingNotes reads them: a version word, "Live" or "Remix",
 * a word of how it's released, "Remastered" or "Video", or a mark another script writes them with, "ライブ".
 */
const NOTE_MARKS = new Set([
  ...["cover", "covers", "covered", "karaoke", "unplugged", "mtv", "session", "sessions", "concert", "tour", "remix", "mix",
    "instrumental", "inst", "acoustic", "acustico", "piano", "pianos", "guitar", "guitars", "bass", "drum", "drums", "chords", "tab",
    "tabs", "tutorial", "lesson", "practice", "reaction", "slowed", "reverb", "sped", "nightcore", "8d", "demo", "medley", "mashup",
    "amv", "mmd", "ver", "tribute", "ktv", "acapella", "acappella", "cappella", "capella", "8bit", "orgel", "musicbox",
    "live", "vivo", "directo", "part", "pt", "reprise", "interlude", "extended", "explicit", "clean", "original", "album", "single",
    "radio", "mono", "stereo", "remaster", "remastered", "recorded", "stripped", "vip", "mv", "version", "audio", "video",
    "visualizer", "visualiser", "official", "lyric", "lyrics", "animated", "hd", "hq", "4k"],
  ...["カラオケ", "弾き語り", "歌ってみた", "演奏してみた", "弾いてみた", "叩いてみた", "ピアノ", "ギター", "カバー", "メドレー", "練習",
    "オルゴール", "アカペラ", "翻唱", "伴奏", "伴唱", "卡拉ok", "커버", "노래방", "ライブ", "라이브"],
].map(normalize));
/** Words a note may also have once it starts with a mark, "Live at Wembley" or "Off Vocal Version". */
const NOTE_QUALIFIERS = new Set([
  "a", "en", "ao", "re", "at", "in", "of", "by", "from", "the", "and", "to", "with", "version", "ver", "edit", "record", "original",
  "album", "single", "short", "radio", "recorded", "stripped", "alternate", "extended", "take", "s", "up", "off", "vocal", "full",
  "music", "clip", "club", "studio", "acustica", "akustik",
]);
/** A word after a note's first that says where it was played, "Live at Wembley": what follows needs no mark. */
const NOTE_PLACES = new Set(["at", "in", "from", "by", "of"]);
/** What a note made of a descriptor ends on, "Club Mix" or "Alternate Take". */
const NOTE_ENDS = new Set(["version", "ver", "mix", "take", "edit", "recorded"]);
const NOTE_DESCRIPTORS = new Set(["alternate", "akustik", "acustica", "club", "studio"]);
/** How a note credits the song's own singer before naming them, "originally by Q". */
const NOTE_CREDITS = ["in the style of", "made famous by", "originally performed by", "originally by", "made popular by", "cover of"]
  .map((credit) => credit.split(" "));
/** The marks a word may be made of with digits, "カバーlive" or "live2", by their first letter. */
const NOTE_MARK_STARTS = new Map<string, string[]>();
for (const mark of NOTE_MARKS) NOTE_MARK_STARTS.set(mark.charAt(0), [...NOTE_MARK_STARTS.get(mark.charAt(0)) ?? [], mark]);

/** A word of a note: letters and digits, with the marks written on them. */
const NOTE_WORD = /[\p{L}\p{N}][\p{L}\p{N}\p{M}]*/gu;
/** What a note in a language ends on, "Spanish Version", once the digits after it go. */
const VERSION_LABELS = new Set(["version", "ver"]);

/**
 * Whether [text] is a note of a recording, as the app reads one written out: a mark first, or after a year or the word
 * it goes with ("en vivo", "a cappella"), then only marks, digits and qualifiers, or a place, "Live at Wembley". Or a
 * credit, "originally by Q" or where it's from, quoted, "From "Movie"", or a version, "Club Mix", "Taylor's Version" or
 * "Spanish Version".
 */
function isRecordingNote(text: string): boolean {
  const found = [...text.matchAll(NOTE_WORD)];
  const tokens = found.map((token) => normalize(token[0]));
  const lead = noteLead(tokens);
  // A place needs nothing after it: as the last word, it's known like every word before it.
  if (lead >= 0 && (tokens.every(knownNoteWord) || NOTE_PLACES.has(str(tokens[lead + 1])))) return true;
  if (NOTE_CREDITS.some((credit) => credit.length < tokens.length && credit.every((word, at) => tokens[at] === word))) return true;
  if (tokens[0] === "from" && /['"]/.test(text)) return true;
  const ending = tokens.findLastIndex((token) => !allDigits(token));
  return describesVersion(text, found, tokens, ending) || isLanguageVersion(tokens, ending);
}

function knownNoteWord(token: string): boolean {
  return isNoteMark(token) || allDigits(token) || NOTE_QUALIFIERS.has(token);
}

/** Whether [tokens], read from [found] in [text], end at [ending] on a version a descriptor or their first word says. */
function describesVersion(text: string, found: RegExpExecArray[], tokens: string[], ending: number): boolean {
  if (ending <= 0 || !NOTE_ENDS.has(str(tokens[ending]))) return false;
  // A descriptor and what it ends on, with only known words: "Club Mix", "Alternate Take 2".
  if (NOTE_DESCRIPTORS.has(str(tokens[0])) && tokens.every(knownNoteWord)) return true;
  // "Taylor's Version": a version its first word owns, with only known words after.
  const owner = found.findLastIndex((match, at) => at <= ending && tokens[at] === "s" && "'’".includes(text.charAt(match.index - 1)));
  return owner === 1 && tokens.slice(2).every(knownNoteWord);
}

/** Whether [tokens] start with a language and end at [ending] on its version, with only languages and known words between. */
function isLanguageVersion(tokens: string[], ending: number): boolean {
  if (ending <= 0 || !VERSION_LABELS.has(withoutDigitsAtEnd(str(tokens[ending])))) return false;
  const languages = noteLanguages();
  return languages.has(str(tokens[0])) && tokens.every((token) => knownNoteWord(token) || languages.has(token));
}

/** Whether [word] is a language's version written as one word, "SpanishVersion". */
function isLanguageVersionWord(word: string): boolean {
  const label = withoutDigitsAtEnd(word);
  return label.endsWith("version") && noteLanguages().has(label.slice(0, -"version".length));
}

function withoutDigitsAtEnd(word: string): string {
  const letters = [...word];
  while (/\p{Nd}/u.test(str(letters.at(-1)))) letters.pop();
  return letters.join("");
}

let languageWords: Set<string> | undefined;

/** The words of each language's name, in English and in its own, "spanish" and "espanol": read once, when a note needs them. */
function noteLanguages(): Set<string> {
  languageWords ??= namedLanguageWords();
  return languageWords;
}

/** The words of the name of each language with a two-letter code, as the app reads ISO's: the runtime names them, so no list is kept. */
function namedLanguageWords(): Set<string> {
  const english = new Intl.DisplayNames(["en"], { type: "language", fallback: "none" });
  const letters = "abcdefghijklmnopqrstuvwxyz";
  const words = new Set<string>();
  for (const first of letters) {
    for (const second of letters) {
      const code = first + second;
      const name = english.of(code);
      if (name === undefined) continue;
      const own = str(new Intl.DisplayNames([code], { type: "language", fallback: "none" }).of(code));
      for (const match of `${name} ${own}`.matchAll(NOTE_WORD)) words.add(normalize(match[0]));
    }
  }
  return words;
}

function allDigits(word: string): boolean {
  return /^\p{Nd}+$/u.test(word);
}

/** Where [tokens]' note starts: its first, a mark, or a mark after a year or the word it goes with. -1 where none. */
function noteLead(tokens: string[]): number {
  const [first = "", next = ""] = tokens;
  if (isNoteMark(first)) return 0;
  const paired = (first === "en" || first === "ao") && next === "vivo" || first === "a" && (next === "cappella" || next === "capella") ||
    first === "re" && next === "recorded" || first === "music" && next === "video";
  return (/^\p{Nd}{4}$/u.test(first) || paired) && isNoteMark(next) ? 1 : -1;
}

/** A digit right where it's looked for, all of it: one written as "𝟐" takes two places. */
const DIGIT_AT = /\p{Nd}/uy;

/** Whether [word] is a mark, a caption's word, "Letra", marks and digits written together, "カバーlive", or a language's version, "SpanishVersion". */
function isNoteMark(word: string): boolean {
  if (word === "" || allDigits(word)) return false;
  if (NOTE_MARKS.has(word) || videoCaptionWord(word)) return true;
  if (!NOTE_MARK_STARTS.has(word.charAt(0))) return isLanguageVersionWord(word);
  const reached = new Uint8Array(word.length + 1);
  reached[0] = 1;
  for (let at = 0; at < word.length; at++) {
    if (reached[at] !== 1) continue;
    DIGIT_AT.lastIndex = at;
    if (DIGIT_AT.test(word)) reached[DIGIT_AT.lastIndex] = 1;
    for (const mark of NOTE_MARK_STARTS.get(word.charAt(at)) ?? []) if (word.startsWith(mark, at)) reached[at + mark.length] = 1;
  }
  return reached[word.length] === 1 || isLanguageVersionWord(word);
}

/** Where the last tag in the name up to [end] starts, with the spaces before it: in brackets, or after a dash. */
function tagStart(text: string, marks: TrailingMarks, end: number): number | undefined {
  const open = oneOf(TAG_CLOSES, text.charAt(end - 1)) ? markAt(marks.bracket, end - 1) : -1;
  const inBrackets = oneOf(TAG_OPENS, text.charAt(open)) ? spacesStart(text, open) : Infinity;
  const dash = markAt(marks.dash, end);
  // An em dash needs no spaces, only something after it.
  const after = dash < end - 1 ? text.charAt(dash + 1) : "";
  const setsApart = dash > 0 && (space.test(text.charAt(dash - 1)) && space.test(after) || text.charAt(dash) === EM_DASH && after !== "");
  const afterDash = setsApart ? spacesStart(text, emDashesStart(text, dash)) : Infinity;
  if (afterDash < inBrackets) return afterDash;
  return inBrackets < Infinity ? inBrackets : undefined;
}

/** Where the run of spaces that ends at [at] starts. */
function spacesStart(text: string, at: number): number {
  let start = at;
  while (start > 0 && space.test(text.charAt(start - 1))) start--;
  return start;
}

/** The first of the em dashes that end at [dash], one after another, as Chinese writes a dash: "——". */
function emDashesStart(text: string, dash: number): number {
  let first = dash;
  while (first > 0 && text.charAt(first - 1) === EM_DASH) first--;
  return first;
}

/**
 * [candidate] is the recording [title] names, also when it says what version that is other than in
 * its name: "Song (Remix)" is "Song (2022 Remix)", or "Song" on the album "NEVER ENDING SUMMER
 * REMIX". The original "Song", on an album that doesn't say so, is another.
 */
export function sameVersion(title: string, candidate: string, album = ""): boolean {
  if (same(title, candidate)) return true;
  const named = withoutEditionTag(title).trim();
  const bare = bareTitle(named);
  const song = withoutEditionTag(candidate);
  if (titleKey(bare) !== titleKey(bareTitle(song))) return false;
  // What the tags say, "(Remix)", has to be said there too.
  const version = writtenWords(named.slice(bare.length));
  if (version.length === 0) return false;
  const track = writtenWords(candidate);
  const said = new Set([...track, ...writtenWords(album)]);
  if (!version.every((word) => said.has(word))) return false;
  // "Song" on "Song (Part 2)" can leave the part to the album. "Hits 1" cannot change a track's part.
  const parts = new Set(numberedParts(track));
  return numberedParts(version).every((part) => parts.has(part)) || (titleKey(bare) === titleKey(song) && same(named, album));
}

function numberedParts(words: string[]): string[] {
  return words.flatMap((number, i) => {
    const label = words[i - 1];
    return label === "pt" || label === "part" ? [`${label} ${number}`] : [];
  });
}

/** How much of a name has to be there for it to count as inside another: "Randy" in "Randy Nota Loca". */
const MIN_PARTIAL_ARTIST = 5;

/** Exact names count anywhere in the credit. Only the first can stand for a longer name. */
function listed(credit: string): Set<string> {
  const narrow = credit.normalize("NFKC");
  const names = artists(narrow);
  for (const name of artistNames(asList(narrow))) {
    for (const part of name.split(conjunction)) {
      const key = normalize(part.replace(leadingArticle, ""));
      if (key !== "") names.add(key);
    }
  }
  return names;
}

/** Whether [name] is among [credit], where a credit that names no one counts for anyone. */
export function artistInside(name: string, credit: string): boolean {
  const theirs = listed(name);
  if (theirs.size === 0) return false;
  const ours = listed(credit);
  if (ours.size === 0 || [...theirs].some((key) => ours.has(key))) return true;
  const guestlessName = withoutGuests(name);
  const guestlessCredit = withoutGuests(credit);
  const wholeName = normalize(guestlessName.replace(leadingArticle, ""));
  const wholeCredit = normalize(guestlessCredit.replace(leadingArticle, ""));
  if (wholeName !== "" && (ours.has(wholeName) || wholeName === wholeCredit)) return true;
  if (theirs.has(wholeCredit)) return true;
  const a = firstCredit(guestlessName);
  const b = firstCredit(guestlessCredit);
  if (bandName(a) || bandName(b)) return false;
  const first = normalize(a.replace(leadingArticle, ""));
  const other = normalize(b.replace(leadingArticle, ""));
  if (first === "" || other === "") return false;
  return partialArtist(first, wholeName, other) || partialArtist(other, wholeCredit, first);
}

function partialArtist(lead: string, whole: string, other: string): boolean {
  return [lead, whole].some((s) => s.length >= MIN_PARTIAL_ARTIST && other.includes(s));
}

const guestCredit = /[(\[]\s*(?:feat|ft|featuring)\b\.?\s*([^()\[\]]*)[)\]]/gi;

/** [artist], and whoever [title] credits as a guest: LRCLIB may list the song under them. */
export function withGuests(artist: string, title: string): string {
  return [artist, ...[...title.matchAll(guestCredit)].map((guest) => (guest[1] ?? "").trim())].join(" feat. ");
}

/**
 * One holds every word of the other, so "Love Me Do" is never "Love Me Tender". A single word has to
 * be the whole of the other: on its own it says too little.
 */
export function wordsMatch(one: string, other: string): boolean {
  if (normalize(one) !== "" && same(one, other)) return true;
  const ours = words(withoutEditionTag(one));
  const theirs = words(withoutEditionTag(other));
  const [shorter, longer] = ours.size <= theirs.size ? [ours, theirs] : [theirs, ours];
  if (shorter.size === 0 || (shorter.size < 2 && shorter.size !== longer.size)) return false;
  return [...shorter].every((word) => longer.has(word));
}

/** Words a video's title has when it's another version of the song, or not the song at all. */
const VERSION_WORDS = new Set([
  "cover", "covers", "covered", "karaoke", "live", "unplugged", "mtv", "vivo", "directo", "session", "sessions",
  "concert", "tour", "remix", "mix", "instrumental", "inst", "acoustic", "acustico", "piano", "guitar",
  "bass", "drum", "drums", "chords", "tab", "tabs", "tutorial", "lesson", "practice", "reaction", "slowed",
  "reverb", "sped", "nightcore", "8d", "demo", "medley", "mashup", "amv", "mmd", "ver", "tribute", "ktv",
  "acapella", "acappella", "cappella", "capella", "8bit", "orgel", "musicbox",
]);

/** The same, as other scripts write them, found anywhere in a title. */
const VERSION_MARKS = [
  "カラオケ", "ライブ", "弾き語り", "歌ってみた", "演奏してみた", "弾いてみた", "叩いてみた", "ピアノ", "ギター",
  "カバー", "メドレー", "練習", "オルゴール", "アカペラ", "翻唱", "伴奏", "伴唱", "卡拉ok", "커버", "라이브", "노래방",
].map(normalize);

/**
 * [name] says it's another version of [title] by [artist]: a cover, karaoke, live, a remix… unless
 * the song's own name says so, "Bzrp Music Sessions" or "Little Mix".
 */
export function saysAnotherVersion(name: string, title: string, artist: string): boolean {
  const own = new Set([...words(title), ...words(artist)]);
  if ([...words(name)].some((word) => !own.has(word) && VERSION_WORDS.has(word))) return true;
  const letters = normalize(name);
  return VERSION_MARKS.some((mark) => letters.includes(mark) && !normalize(title).includes(mark) && !normalize(artist).includes(mark));
}

/** How many letters to change to make [one] into [other]. */
export function distance(one: string, other: string): number {
  let previous = Array.from({ length: other.length + 1 }, (_, j) => j);
  for (let i = 0; i < one.length; i++) {
    const row = [i + 1];
    for (let j = 0; j < other.length; j++) {
      row.push(Math.min((previous[j + 1] ?? 0) + 1, (row[j] ?? 0) + 1, (previous[j] ?? 0) + (one[i] === other[j] ? 0 : 1)));
    }
    previous = row;
  }
  return previous[other.length] ?? 0;
}
