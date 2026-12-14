// How two services' names for one song are compared. Ported from the app's SongNames.kt, so the
// same two names are the same song here and there. Left out: what only the app's fallbacks need
// (loose matching for queues, kanji, names in another script, covers).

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

/** A guest credited in the title, as "(feat. Emel)", which some services leave out. */
const featuring = /\s*[(（\[［【〔]\s*(?:feat|ft|featuring)\b[^()（）\[\]［］【】〔〕]*[)）\]］】〕](?!\p{M})|(?<![\p{Nd}\s])\s+(?:feat|ft|featuring)\.?\s+([^()（）\[\]［］【】〔〕]*?)(?=\s*[(（\[［【〔]|$)/giu;

const EDITION_WORDS = String.raw`original|(?:album|single|short|original|radio)\s+(?:version|edit|mix)`;
/** The song a film or show opens, ends or plays it in, or its soundtrack. */
const TIE_IN = String.raw`主[題题][曲歌]|挿入歌|插曲|片[頭头尾]曲|\bOST\b|\btheme\s+song\b`;
/** A letter of a tag: none of a bracket, nor the dash before another part of the name. */
const IN_TAG = String.raw`(?:(?!\s[-–—－]\s)[^()（）\[\]［］【】〔〕])`;

/**
 * A trailing tag that names no other recording: "Remastered 2012" and "Mono" anywhere in it, a
 * whole "Album Version" or "Original", or what film or show it's the song of. "Live",
 * "Acoustic" or "Remix" are other recordings, so they stay.
 */
const editionTag = new RegExp(
  String.raw`(?:\s+[-–—－]\s+|\s*[(（\[［【〔])\s*(?:${EDITION_WORDS}|${IN_TAG}*\b(?:remaster(?:ed|iz(?:ed|ado|ada))?|mono|stereo)\b${IN_TAG}*|${IN_TAG}*(?:${TIE_IN})${IN_TAG}*)\s*[)）\]］】〕]?$`,
  "i",
);

/** Words in a tag that make it another recording, though it also says it's remastered or in mono. */
const OTHER_RECORDING = new Set(["live", "remix", "acoustic", "demo", "instrumental", "unplugged", "karaoke", "cover", "session", "sessions"]);

// A recording note belongs to the row even when only the album carries it. A compilation name like
// "Acoustic Covers Collection" or a song like "Live Forever" has no such note.
const TAG_BRACKET_OPENS = "([【〔（［";
const TAG_BRACKET_CLOSES = ")]】〕）］";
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
const LIVE_PRESENTATION_WORDS = "live vivo directo ver unplugged mtv session sessions concert tour ライブ 라이브";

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
    if (TAG_BRACKET_OPENS.includes(ch)) {
      if (depth++ === 0) start = at + 1;
    } else if (TAG_BRACKET_CLOSES.includes(ch) && depth > 0) {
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

function saysAnotherVersionThanLive(tag: string): boolean {
  return saysAnotherVersion(tag, LIVE_PRESENTATION_WORDS, "");
}

function tagNamesUnpluggedShow(tag: string): boolean {
  if (saysAnotherVersionThanLive(tag)) return false;
  let open = -1;
  for (let i = 0; i < tag.length; i++) {
    if (TAG_BRACKET_OPENS.includes(tag.charAt(i))) {
      open = i;
      break;
    }
  }
  const head = open >= 0 ? tag.slice(0, open) : tag;
  const list = wordList(head);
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
  for (let i = 0; i + 1 < list.length; i++) {
    const take = OTHER_PAIRS.get((list[i] ?? "") + (list[i + 1] ?? ""));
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
  const release = (name: string, song: string) => albumNotes(name, song).has("live") ? name + " Live Unplugged" : name;
  return sameVersion(title, candidate, release(album, candidate)) ||
    (albumNotes(str(sourceAlbum), title).size > 0 && sameVersion(candidate, title, release(str(sourceAlbum), title)));
}

/** What a name adds at its end, in brackets or after a dash: "(2018 Remix)", "[Live]", " - Remastered". */
const trailingTag = /(?:[(（\[［【〔][^()（）\[\]［］【】〔〕]*[)）\]］】〕]|\s[-–—－]\s[^-–—－]*)$/;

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

/** A spaced dash ends a guest's name even when what follows is a subtitle, as in "Song feat. Rae - Part 1". */
export function withoutFeaturing(title: string, keepSubtitle = true): string {
  // Styled letters can occupy two positions in the title. Keep the original offsets of the words we read.
  const starts: number[] = [];
  const read = title.replace(/(?![a-z])[\p{L}．]/giu, (letter, at: number) => {
    const plain = letter.normalize("NFKC");
    if (plain.length !== 1) return letter;
    if (letter.length === 2) starts.push(at - starts.length);
    return plain;
  });
  let extra = 0;
  function original(at: number) {
    while ((starts[extra] ?? Infinity) < at) extra++;
    return at + extra;
  }
  let kept = "";
  let from = 0;
  for (const match of read.matchAll(featuring)) {
    kept += title.slice(from, original(match.index));
    const guest = str(match[1]);
    const dash = /\s+[-–—－]\s/u.exec(guest);
    let end = match.index + match[0].length;
    if (keepSubtitle && dash !== null) {
      const tag = guest.slice(dash.index);
      // A bracket can hide the edition from the end check, as in "ft. X - Remastered (Live)".
      if (end === read.length || !editionBeforeBracket(tag)) end -= tag.length;
    }
    from = original(end);
  }
  return kept + title.slice(from);
}

function editionBeforeBracket(tag: string): boolean {
  return editionTag.exec(tag)?.index === 0 && ![...words(tag)].some((word) => OTHER_RECORDING.has(word));
}

/**
 * "Song - Remastered 2012", "Song (2003 Remaster)" and "Song (feat. A)" are the song itself;
 * "Song (Live; 2013 Remaster)" and "Song - Stereo MC's Remix" are other recordings, so they keep
 * their tags.
 */
export function withoutEditionTag(title: string, keepSubtitle = true): string {
  let stripped = title;
  // "Song - 2012 Remaster (Mono)" has two, and a title that's only a tag is left as it is.
  for (;;) {
    const unfeatured = withoutFeaturing(stripped, keepSubtitle);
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

/** The name without what it adds in brackets or after a dash: "Song (2018 Remix) (2024 Remaster)" is "Song". */
export function bareTitle(title: string): string {
  let bare = title.trim();
  for (;;) {
    const shorter = bare.replace(trailingTag, "").trim();
    if (shorter === bare || shorter === "") return bare;
    bare = shorter;
  }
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
