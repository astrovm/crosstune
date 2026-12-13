// How two services' names for one song are compared. Ported from the app's SongNames.kt, so the
// same two names are the same song here and there. Left out: what only the app's fallbacks need
// (loose matching for queues, kanji, names in another script, covers).

import { str } from "./json.ts";

const leadingArticle = /^the\s+/i;
const artistSeparator = /\s*(?:,|&|\+|\/|\bx\b|\bfeat\.?|\bft\.?|\bfeaturing\b)\s*/i;
const marks = /\p{M}+/gu;
const lettersAndDigits = /[^\p{L}\p{N}]+/gu;
const wordSplit = /[^a-z0-9]+/;

/** "Zion and Lennox" and "Zion & Lennox" are two names, whichever language says so. */
const conjunction = /\s+(?:and|y|und|et)\s+/i;

/** A guest credited in the title, as "(feat. Emel)", which some services leave out. */
const featuring = /\s*[(（\[［]\s*(?:feat|ft|featuring)\b[^()（）\[\]［］]*[)）\]］](?!\p{M})|(?<![\p{Nd}\s])\s+(?:feat|ft|featuring)\.?\s+([^()（）\[\]［］]*?)(?=\s*[(（\[［]|$)/giu;

const EDITION_WORDS = String.raw`original|(?:album|single|short|original|radio)\s+(?:version|edit|mix)`;
/** The song a film or show opens, ends or plays it in, or its soundtrack. */
const TIE_IN = String.raw`主[題题][曲歌]|挿入歌|插曲|片[頭头尾]曲|\bOST\b|\btheme\s+song\b`;
/** A letter of a tag: none of a bracket, nor the dash before another part of the name. */
const IN_TAG = String.raw`(?:(?!\s[-–]\s)[^()\[\]])`;

/**
 * A trailing tag that names no other recording: "Remastered 2012" and "Mono" anywhere in it, a
 * whole "Album Version" or "Original", or what film or show it's the song of. "Live",
 * "Acoustic" or "Remix" are other recordings, so they stay.
 */
const editionTag = new RegExp(
  String.raw`(?:\s+[-–]\s+|\s*[(\[])\s*(?:${EDITION_WORDS}|${IN_TAG}*\b(?:remaster(?:ed|iz(?:ed|ado|ada))?|mono|stereo)\b${IN_TAG}*|${IN_TAG}*(?:${TIE_IN})${IN_TAG}*)\s*[)\]]?$`,
  "i",
);

/** Words in a tag that make it another recording, though it also says it's remastered or in mono. */
const OTHER_RECORDING = new Set(["live", "remix", "acoustic", "demo", "instrumental", "unplugged", "karaoke", "cover", "session", "sessions"]);

// A recording note belongs to the row even when only the album carries it. A compilation name like
// "Acoustic Covers Collection" or a song like "Live Forever" has no such note.
const recordingTags = /[(\[【〔]([^()\[\]【】〔〕]*)[)\]】〕]|\s[-–—]\s([^()\[\]【】〔〕]*?)(?=\s[-–—]\s|[(\[【〔]|$)/gu;
const recordings = [
  ["remix", /^(?:remix\b|リミックス|리믹스|混音)|\bremix(?:\s+(?:version|edit|ver))?$/u],
  ["karaoke", /^(?:karaoke\b|ktv\b|カラオケ|伴唱|卡拉ok|노래방)/u],
  ["instrumental", /^(?:(?:instrumental|inst|off\s+vocal)\b|伴奏|オフ・?[ボヴ]ーカル|インスト|纯音乐|純音樂|인스트)/u],
  ["acoustic", /^(?:acoustic\b|ac[uú]stic[oa]\b|弾き語り|アコースティック|어쿠스틱)/u],
  ["cover", /^(?:cover\b|カバー|カヴァー|翻唱|커버|歌ってみた)|\bcover$/u],
] as const;

const livePrefix = /^(?:live\b|en vivo\b|ao vivo\b|en directo\b|ライブ|ライヴ|라이브|現場|现场)\s*/u;
const unplugged = /^(?:(?:mtv )?unplugged\b|アンプラグド|언플러그드)/u;

const concertAlbum = /^(?:mtv unplugged\b|unplugged(?:$| in .)|live (?:at|in|from) )/u;
const liveAlbum = /^(?:live(?: ver(?:sion)?)?|en vivo|ao vivo|ライ[ブヴ](?:バージョン)?|現場版|现场版|라이브(?:버전)?)$/u;

function recordingNotes(name: string, song?: string): Set<string> {
  const notes = new Set<string>();
  const text = name.normalize("NFKC").toLowerCase();
  const album = text.trim();
  // "Live" on "Live" can be a single named after the song.
  let concert = song !== undefined && (concertAlbum.test(album) || (liveAlbum.test(album) && !same(album, bareTitle(song))));
  for (const match of text.matchAll(recordingTags)) {
    const label = match.slice(1).join("").trim();
    const tag = label.replace(livePrefix, "");
    const arrangement = tag.replace(unplugged, "").trim();
    const take = recordings.find(([, pattern]) => pattern.test(arrangement));
    if (take) notes.add(take[0]);
    else if (arrangement !== tag || (tag !== label && /^(?:$|at |from |in |ver\b|version\b|session\b)/u.test(tag))) concert = true;
  }
  // A live remix belongs to the remix. Unplugged on its own is a concert.
  if (concert && notes.size === 0) notes.add("live");
  return notes;
}

/** A row must say the take the source album names, even if both titles are plain. */
export function anotherAlbumTake(album: string, title: string, sourceAlbum?: string, candidate?: string): boolean {
  const onSource = recordingNotes(str(sourceAlbum), title);
  const requested = new Set([...recordingNotes(title), ...onSource]);
  const found = new Set([...recordingNotes(str(candidate)), ...recordingNotes(album, candidate ?? title)]);
  return requested.has("live") !== found.has("live") || [...found].some((take) => !requested.has(take)) || [...onSource].some((take) => !found.has(take));
}

/** A recording label can move from the album to the title, or from the title to the album. */
export function sameRecording(title: string, candidate: string, album: string, sourceAlbum?: string): boolean {
  if (anotherAlbumTake(album, title, sourceAlbum, candidate)) return false;
  const release = (name: string, song: string) => recordingNotes(name, song).has("live") ? name + " Live Unplugged" : name;
  return sameVersion(title, candidate, release(album, candidate)) ||
    (recordingNotes(str(sourceAlbum), title).size > 0 && sameVersion(candidate, title, release(str(sourceAlbum), title)));
}

/** What a name adds at its end, in brackets or after a dash: "(2018 Remix)", "[Live]", " - Remastered". */
const trailingTag = /(?:\s*[(\[][^()\[\]]*[)\]]|\s+[-–]\s+[^-–]*)$/;

/** Letters and digits only, no marks and no case: "Édition" and "Edition" are one word. */
export function normalize(text: string): string {
  return text.normalize("NFD").replace(marks, "").toLowerCase().replace(lettersAndDigits, "");
}

/** The words written in letters and digits: another script's are what the other title spells out. */
export function words(title: string): Set<string> {
  return new Set(title.normalize("NFD").replace(marks, "").toLowerCase().split(wordSplit).filter((word) => word !== ""));
}

/** Leave the recording labels intact, including ones that also say when it was remastered. */
export function withoutFeaturing(title: string, keepRecording = true): string {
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
    const suffix = keepRecording && dash !== null && recordingNotes(guest.slice(dash.index)).size !== 0 ? guest.length - dash.index : 0;
    from = original(match.index + match[0].length - suffix);
  }
  return kept + title.slice(from);
}

/**
 * "Song - Remastered 2012", "Song (2003 Remaster)" and "Song (feat. A)" are the song itself;
 * "Song (Live; 2013 Remaster)" and "Song - Stereo MC's Remix" are other recordings, so they keep
 * their tags.
 */
export function withoutEditionTag(title: string, keepRecording = true): string {
  let stripped = title;
  // "Song - 2012 Remaster (Mono)" has two, and a title that's only a tag is left as it is.
  for (;;) {
    const unfeatured = withoutFeaturing(stripped, keepRecording);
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
  const names = [...artistNames(credit).flatMap((name) => name.split(conjunction)), credit];
  return new Set(names.map((name) => normalize(name.replace(leadingArticle, ""))).filter((name) => name !== ""));
}

/** Each name in a credit, split on the separators services use between them. */
export function artistNames(credit: string): string[] {
  return credit.split(artistSeparator).map((name) => name.trim()).filter((name) => name !== "");
}

const leadGuestOpen = "([（［";
const leadGuestClose = ")]）］";
const leadSeparators = new Set([",", "，", "&", "＆", "+", "＋", "/", "／", ";", "；", "、"]);
const leadGuestStart = /^(?:featuring|feat|ft)(?:\.|\s)/i;
const leadWrittenGuest = /\s+(?:featuring|feat|ft)(?:\.\s*|\s+)(.*)$/i;
const leadWordJoin = /\s+(?:with|versus|vs\.?|con|×|x|and|y|und|et)\s+/i;

function withoutLeadGuests(credit: string): string {
  let result = "";
  let at = 0;
  while (at < credit.length) {
    if (result !== "") {
      const open = leadGuestOpen.indexOf(credit[at] ?? "");
      if (open >= 0) {
        const close = credit.indexOf(leadGuestClose[open] ?? "", at + 1);
        if (close >= 0) {
          const inside = credit.slice(at + 1, close).trim().normalize("NFKC");
          const marker = leadGuestStart.exec(inside);
          if (marker !== null && normalize(inside.slice(marker[0].length)) !== "") {
            at = close + 1;
            continue;
          }
        }
      }
    }
    result += credit[at];
    at++;
  }
  const trimmed = result.trim();
  const written = leadWrittenGuest.exec(trimmed);
  if (written !== null && written.index > 0 && normalize(written[1] ?? "") !== "") {
    return trimmed.slice(0, written.index).trim();
  }
  return trimmed;
}

/** The credit before its guests as one name, including signs such as the slash in AC/DC. */
export function wholeArtist(credit: string): string {
  return normalize(withoutLeadGuests(credit.normalize("NFKC")).replace(leadingArticle, ""));
}

/** A known name can span several parts of a credit, as in "AC / DC & Guest". */
export function creditsArtist(credit: string, whole: string): boolean {
  if (wholeArtist(credit) === whole) return true;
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
  for (let i = first + 1; i < last; i++) {
    if (leadSeparators.has(credit[i] ?? "")) return credit.slice(0, i).trim();
  }
  return credit;
}

function firstBeforeJoiner(credit: string): string {
  const match = leadWordJoin.exec(credit);
  return match !== null && match.index > 0 ? credit.slice(0, match.index).trim() : credit;
}

/** The first artist credited in [credit], when it names more than one; undefined when [credit] names one or none. */
export function leadArtist(credit: string): string | undefined {
  const trimmed = credit.trim();
  if (trimmed === "" || leadGuestStart.test(trimmed)) return undefined;
  const lead = firstBeforeJoiner(firstListArtist(withoutLeadGuests(trimmed)));
  if (lead === trimmed) return undefined;
  const key = normalize(lead);
  return key !== "" && key !== normalize(credit) ? lead : undefined;
}

/** The same name, whatever punctuation, spacing, accents or case write it. */
export function same(one: string, other: string): boolean {
  return normalize(withoutEditionTag(one)) === normalize(withoutEditionTag(other));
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
  if (bare === named || normalize(bare) !== normalize(bareTitle(withoutEditionTag(candidate)))) return false;
  // What the tags say, "(Remix)", has to be said there too.
  const version = words(named.slice(bare.length));
  if (version.size === 0) return false;
  const said = new Set([...words(candidate), ...words(album)]);
  return [...version].every((word) => said.has(word));
}


/** How much of a name has to be there for it to count as inside another: "Randy" in "Randy Nota Loca". */
const MIN_PARTIAL_ARTIST = 5;

/** Whether one credit names someone the other does, whole or, when long enough, as part of a name. */
function shareAnArtist(one: Set<string>, other: Set<string>): boolean {
  return [...one].some((candidate) =>
    [...other].some((wanted) => wanted === candidate || (Math.min(candidate.length, wanted.length) >= MIN_PARTIAL_ARTIST && (candidate.includes(wanted) || wanted.includes(candidate)))),
  );
}

/** Whether [name] is among [credit], where a credit that names no one counts for anyone. */
export function artistInside(name: string, credit: string): boolean {
  const theirs = artists(name);
  if (theirs.size === 0) return false;
  const ours = artists(credit);
  return ours.size === 0 || shareAnArtist(theirs, ours);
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
