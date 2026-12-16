// Turns each service's page, oEmbed or API answer into what the extension needs to know of an
// item. Ported from the app's MetadataParsers.kt; null when the answer is unusable. Left out:
// what only the app shows (covers, playlists) and loanword sounds, which need a
// romaji table.

import { findObject, list, num, obj, objects, runsText, str, musicVideoTypeIn, type Obj } from "./json.ts";
import { hasMusicTag, musicVideoSign, TAG_CLOSES, TAG_OPENS, trailingVideoNoiseRegex, withoutVideoNoise } from "./captions.ts";
import { same, withoutEditionTag } from "./names.ts";
import type { ItemType, Metadata } from "./services.ts";

const titleTagRegex = /<title[^>]*>([^<]*)<\/title>/i;
const tidalSuffixRegex = /(^|\s)on TIDAL$/;
const entityRegex = /&(#[0-9]+|#[xX][0-9A-Fa-f]+|[A-Za-z]+);/g;
const namedEntities: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: " " };

export function decodeEntities(text: string): string {
  return text.replace(entityRegex, (whole, entity: string) => {
    let codePoint: number;
    if (/^#x/i.test(entity)) codePoint = Number.parseInt(entity.slice(2), 16);
    else if (entity.startsWith("#")) codePoint = Number.parseInt(entity.slice(1), 10);
    else return namedEntities[entity.toLowerCase()] ?? whole;
    return Number.isInteger(codePoint) && codePoint >= 0 && codePoint <= 0x10ffff ? String.fromCodePoint(codePoint) : whole;
  });
}

function titleTag(html: string): string | undefined {
  const found = titleTagRegex.exec(html)?.[1];
  return found === undefined ? undefined : decodeEntities(found).trim();
}

function removeSuffix(text: string, suffix: string): string {
  return text.endsWith(suffix) ? text.slice(0, text.length - suffix.length) : text;
}

function removeSurrounding(text: string, mark: string): string {
  return text.length >= 2 * mark.length && text.startsWith(mark) && text.endsWith(mark) ? text.slice(mark.length, text.length - mark.length) : text;
}

/**
 * A Spotify item as its embed page has it. Spotify's own page names the item only to link previews
 * and bots, and shows a browser, the extension's included, an empty player; the embed page tells
 * anyone. A song says its artists and length, an album its artist under its name, and an artist or
 * a playlist only its name.
 */
export function spotify(html: string, type: ItemType): Metadata | null {
  return spotifyItem(html, type)?.metadata ?? null;
}

/** Only isMusicVideo says what the track itself is. An audio track can have a video too. */
export function spotifyItem(html: string, type: ItemType): { metadata: Metadata; isMusicVideo: boolean | undefined } | null {
  const data = /<script id="__NEXT_DATA__"[^>]*>([\s\S]*?)<\/script>/.exec(html)?.[1];
  if (data === undefined) return null;
  let entity: Obj | undefined;
  try {
    entity = obj(obj(obj(obj(obj(obj(JSON.parse(data))?.["props"])?.["pageProps"])?.["state"])?.["data"])?.["entity"]);
  } catch {
    return null;
  }
  const title = str(entity?.["name"]).trim();
  if (entity === undefined || title === "") return null;
  const artist =
    type === "track"
      ? list(entity["artists"])
          .map((artist) => str(obj(artist)?.["name"]).trim())
          .filter((name) => name !== "")
          .join(", ")
      : type === "album"
        ? str(entity["subtitle"]).trim()
        : "";
  const metadata: Metadata = { title, artist, type };
  const lengthMs = num(entity["duration"]);
  if (type === "track" && lengthMs > 0) metadata.lengthMs = lengthMs;
  if (type === "album") {
    const explicit = spotifyExplicit(entity["trackList"]);
    if (explicit !== undefined) metadata.explicit = explicit;
  }
  const video = entity["isMusicVideo"];
  return { metadata, isMusicVideo: typeof video === "boolean" ? video : undefined };
}

/** A Spotify track page can say "Artist · Album · Song · Year". Its embed only names the artists. */
export function spotifyAlbum(html: string): string {
  const description = /<meta property="og:description" content="([^"]*)"/i.exec(html)?.[1];
  const [, album, kind] = decodeEntities(str(description)).split(" · ");
  return kind === "Song" ? str(album).trim() : "";
}

/** How many songs Spotify's embed page lists at most. */
const SPOTIFY_EMBED_SONGS = 100;

/**
 * Whether an album on Spotify's embed page is its explicit edition, by its songs: Spotify calls the album itself not
 * explicit even when it is, as DAMN.'s explicit edition, 13 of whose 14 songs it calls explicit. One explicit song says
 * it is. That none is says it isn't only when the page lists them all and says of each: it lists 100 at most (The
 * Complete Stevie Wonder's 579, 2026-12-06). The app also has the album page's count; a browser isn't given it.
 */
function spotifyExplicit(trackList: unknown): boolean | undefined {
  const said = list(trackList).map((song) => obj(song)?.["isExplicit"]);
  if (said.includes(true)) return true;
  const whole = said.length > 0 && said.length < SPOTIFY_EMBED_SONGS && said.every((explicit) => typeof explicit === "boolean");
  return whole ? false : undefined;
}

// Video titles often carry release noise such as "(Official Video)" or "[Lyrics]".
const bracketedSongRegex = /^(.*?)\s*[「『]([^」』]+)[」』].*$/;
/** A video title may end in "Lyrics", "- Lyrics |HD|", "HD" or "4K". */
const trailingQualityRegex = /(?<!\s)(?:(?:\s*[|\-–]\s*|\s+)lyrics?(?:\s*\|?\s*(?:hd|4k)\s*\|?)?|\s+(?:full\s+)?(?:hd|hq|4k))\s*$/i;
/** A subtitles tag and what follows it, "Song // Sub Español + Lyrics // Video Oficial". */
const subtitlesTagRegex = /\s*(?:\/\/|\|\|?)\s*sub\.?\s*(?:esp|español).*$/i;
/** A track number before "Artist - Song" on an album upload, "07 - Song - Artist" but not "2814 - Song". */
const trackNumberRegex = /^\d{1,2}\s*-\s+(?=.*\s-\s)/;
/** A zero-padded track number glued to the song, "06 Una señal". */
const paddedTrackRegex = /^0\d\s+/;
const danglingDashRegex = /\s+[-–]\s*$/;

/** A hyphen, or the en or em dash some apps write, each as wide. */
const spacedDash = / [-–—] /;
const gluedDash = /(?<=[\p{L}\p{N}.])[-–—]\s+(?=\S)/gu;

function creditDashes(title: string, openAscii: boolean): string {
  const opens: number[][] = Array.from({ length: TAG_OPENS.length }, () => []);
  const covered = new Int32Array(title.length);
  for (let at = 0; at < title.length; at++) {
    const ch = title.charAt(at);
    const open = TAG_OPENS.indexOf(ch);
    if (open >= 0) {
      opens[open]?.push(at);
    } else {
      const close = TAG_CLOSES.indexOf(ch);
      const start = close >= 0 ? opens[close]?.pop() : undefined;
      if (start !== undefined) {
        covered[start + 1] = (covered[start + 1] ?? 0) + 1;
        covered[at] = (covered[at] ?? 0) - 1;
      }
    }
  }
  let depth = 0;
  let asciiDepth = 0;
  return Array.from(covered, (change, at) => {
    const letter = title.charAt(at);
    depth += change;
    if (openAscii) {
      if (letter === "[" || letter === "(") asciiDepth++;
      else if (letter === "]" || letter === ")") asciiDepth = Math.max(0, asciiDepth - 1);
    }
    return (depth > 0 || asciiDepth > 0) && "-–—".includes(letter) ? "_" : letter;
  }).join("");
}

/** Where "Artist - Song" splits, but not at a dash inside brackets: "NOFX [Reggae & Ska - 2014 Mixtape]" is one name. */
function artistSeparator(title: string, allowGlued = false): number {
  const spaced = creditDashes(title, true).search(spacedDash);
  if (!allowGlued || spaced > 0) return spaced;
  // Only a single "Artist- Song" split is unambiguous. By itself it does not identify a music video.
  const [first, second] = creditDashes(title, false).matchAll(gluedDash);
  return first && !second ? first.index : -1;
}

const japaneseLetter = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/u;

/**
 * The song, when the title says it all again in Japanese after it, artist and all: "Plastic Love
 * 竹内まりや - プラスティック・ラブ 1984" is "Plastic Love".
 */
export function beforeItInJapanese(title: string): string | null {
  const dash = artistSeparator(title);
  if (dash <= 0) return null;
  const first = [...title.slice(0, dash)];
  const artist = first.findIndex((letter) => japaneseLetter.test(letter));
  if (artist <= 0) return null;
  const rest = first.slice(artist);
  if (!rest.every((letter) => japaneseLetter.test(letter) || /\s/.test(letter) || letter === "・") || ![...title.slice(dash)].some((letter) => japaneseLetter.test(letter))) return null;
  const song = first.slice(0, artist).join("").trim();
  return /\p{L}/u.test(song) && !japaneseLetter.test(song) ? song : null;
}

/** A song from a video's title and channel, which often put "Artist - Song" in the title. */
export function youtubeVideo(title: string, channel: string): Metadata | null {
  let raw = withoutVideoNoise(title.replace(subtitlesTagRegex, "")).trim();
  // Removing one suffix can expose another: "Song Official Video HD" or "Song HD (Lyrics)".
  for (;;) {
    const previous = raw;
    raw = raw.replace(trailingQualityRegex, "").replace(trailingVideoNoiseRegex, "").replace(danglingDashRegex, "").trim();
    if (raw === previous) break;
  }
  raw = raw.replace(trackNumberRegex, "");
  if (raw === "") return null;
  const author = removeSuffix(removeSuffix(channel, " - Topic"), "VEVO").trim();
  // Japanese videos name the song in brackets after the artist, whatever follows them:
  // "YOASOBI「アイドル」 Official Music Video".
  const bracketed = bracketedSongRegex.exec(raw);
  if (bracketed !== null) {
    const artist = (bracketed[1] ?? "").trim();
    return { title: (bracketed[2] ?? "").trim(), artist: artist === "" ? author : artist, type: "track" };
  }
  // Topic channels title songs by name alone, so a dash there is part of it, e.g. "Song - Remastered 2011";
  // anywhere, a dash before only such a tag is.
  // A recording after a guest, "Song feat. A - Remix", has no artist separator either.
  // Read past a wide video label when checking for an edition. Keep the label on the displayed title.
  const read = withoutVideoNoise(raw, true);
  const untagged = withoutEditionTag(read, false);
  const tagOnly = untagged !== read && !spacedDash.test(untagged);
  const separator = channel.endsWith(" - Topic") || tagOnly ? -1 : artistSeparator(raw, true);
  if (separator <= 0) return { title: raw, artist: author, type: "track" };
  const left = raw.slice(0, separator).trim();
  const right = raw.slice(separator + (raw[separator] === " " ? 3 : 1)).trim();
  // "Song - Artist" when the artist is the channel and the left isn't: "Luz - Ciro y los Persas".
  if (author !== "" && same((right.split(" - ")[0] ?? "").trim(), author) && !same(left, author)) {
    return { title: left, artist: author, type: "track" };
  }
  const song = beforeItInJapanese(right) ?? right;
  return { title: removeSurrounding(song.replace(paddedTrackRegex, ""), '"').trim(), artist: left, type: "track" };
}

/**
 * A video that says it's music, read as its song: "Artist - Song", "Artist「Song」", a tag like
 * "(Official Video)", or a "- Topic" or VEVO channel. Any other video, e.g. "A New Approach To
 * An Ancient Linux Terminal Problem" by "Brodie Robertson", is no song.
 */
export function musicVideo(title: string, channel: string): Metadata | null {
  const song = youtubeVideo(title, channel);
  if (song === null) return null;
  const says = channel.endsWith(" - Topic") || channel.endsWith("VEVO") || musicVideoSign.test(title) || bracketedSongRegex.test(title) ||
    artistSeparator(title) > 0 || hasMusicTag(title) || trailingVideoNoiseRegex.test(title);
  return says ? song : null;
}

/** No artist, or a compilation's many, as music stores and taggers name them in the app's languages. */
const noOneArtist = /^(?:<unknown>|various(?: artists?)?|v\.?\s?a\.?|v\/a|varios(?: artistas)?|vários artistas|verschiedene(?: interpreten| künstler)?|artistes (?:divers|variés)|artisti vari|diverse artiesten|różni wykonawcy|çeşitli sanatçılar|разные исполнители|विभिन्न कलाकार|berbagai artis|ヴァリアス・アーティスト|여러 아티스트|群星|羣星)$/i;

/** What a music player names as playing, as a song; when its artist names no one, the title may. */
export function playerSong(title: string, artist: string): Metadata | null {
  const song = noOneArtist.test(artist.trim()) ? youtubeVideo(title, "") : { title, artist, type: "track" as const };
  return song !== null && song.title.trim() !== "" && song.artist.trim() !== "" ? song : null;
}

/** YouTube oEmbed: "Artist - Song (Official Video)" by "ArtistVEVO", or "Song" by "Artist - Topic". */
export function youtube(answer: unknown): Metadata | null {
  const json = obj(answer);
  return youtubeVideo(str(json?.["title"]), str(json?.["author_name"]));
}

/**
 * Video [id] in YouTube Music's answer for it: a song, or a label's official video, is named as
 * its artist's channel names it, with a song's length; anyone else's upload is read from its
 * title, as a YouTube link's is.
 */
export function youtubeMusicVideo(answer: unknown, id: string): Metadata | null {
  const video = findObject(answer, (found) => {
    const renderer = obj(found["playlistPanelVideoRenderer"]);
    return renderer !== undefined && str(renderer["videoId"]) === id ? renderer : undefined;
  });
  if (video === undefined) return null;
  const title = runsText(video["title"]);
  if (title === "") return null;
  const channel = (runsText(video["longBylineText"]).split(" • ")[0] ?? "").trim();
  const type = musicVideoTypeIn(video);
  const song = type === "ATV";
  const named = type === "ATV" || type === "OMV" ? youtubeVideo(title, `${channel} - Topic`) : youtubeVideo(title, channel);
  if (named === null) return null;
  const parts = runsText(video["lengthText"]).split(":").map(Number);
  const lengthMs = song && parts.length >= 2 && parts.length <= 3 && parts.every(Number.isInteger) ? parts.reduce((total, part) => total * 60 + part, 0) * 1000 : undefined;
  return lengthMs === undefined ? named : { ...named, lengthMs };
}

/** An album's or an artist's page on YouTube Music, by its header: an album's title and its artist; an artist's name. */
export function youtubeMusicPage(answer: unknown, type: ItemType): Metadata | null {
  const header =
    findObject(answer, (found) => obj(found["musicResponsiveHeaderRenderer"]) ?? obj(found["musicDetailHeaderRenderer"])) ??
    findObject(answer, (found) => obj(found["musicImmersiveHeaderRenderer"]) ?? obj(found["musicVisualHeaderRenderer"]));
  if (header === undefined) return null;
  const title = runsText(header["title"]).trim();
  if (title === "") return null;
  if (type === "artist") return { title, artist: "", type: "artist" };
  return { title, artist: runsText(header["straplineTextOne"]).trim(), type: "album" };
}

/** iTunes Lookup API result for a song, album or artist. */
/** Apple's collectionExplicitness: the explicit edition, or a clean one, edited or never explicit. */
const APPLE_EXPLICITNESS: Partial<Record<string, boolean>> = { explicit: true, cleaned: false, notExplicit: false };

export function appleMusic(answer: unknown, type: ItemType): Metadata | null {
  const [result, ...songs] = objects(obj(answer)?.["results"]);
  if (result === undefined) return null;
  const artist = str(result["artistName"]);
  let found: Metadata;
  if (type === "track") {
    const length = num(result["trackTimeMillis"]);
    found = { title: str(result["trackName"]), artist, type, ...(length > 0 ? { lengthMs: length } : {}) };
    const album = str(result["collectionName"]).trim();
    if (album !== "") found.album = album;
  } else if (type === "album") {
    const name = str(result["collectionName"]);
    found = { title: removeSuffix(removeSuffix(name, " - Single"), " - EP"), artist, type };
    if (name.endsWith(" - Single")) found.releaseType = "single";
    if (name.endsWith(" - EP")) found.releaseType = "ep";
    const tracks = songs.filter((row) => row["wrapperType"] === "track").map((row) => str(row["trackName"]));
    if (tracks.length > 0) found.appleTracks = tracks;
    const explicit = APPLE_EXPLICITNESS[str(result["collectionExplicitness"])];
    if (explicit !== undefined) found.explicit = explicit;
  } else {
    found = { title: artist, artist: "", type };
  }
  return found.title.trim() === "" ? null : found;
}

/**
 * A Deezer song's name, with its version in brackets, as other services write it: Deezer joins
 * them with a space, "Matador Remasterizado 2008", which reads as one name.
 */
export function deezerTitle(song: Obj): string {
  const title = str(song["title"]);
  const name = str(song["title_short"]);
  const version = str(song["title_version"]).trim();
  return version !== "" && !"([".includes(version.charAt(0)) && title === `${name} ${version}` ? `${name} (${version})` : title;
}

/** Deezer API object; errors come back as {"error": {...}} with HTTP 200. */
export function deezer(answer: unknown, type: ItemType): Metadata | null {
  const json = obj(answer);
  if (json === undefined || "error" in json) return null;
  const title = deezerTitle(json) || str(json["name"]);
  const artist = type === "track" || type === "album" ? str(obj(json["artist"])?.["name"]) : "";
  const length = num(json["duration"]);
  if (title.trim() === "") return null;
  const found: Metadata = { title, artist, type };
  if (type === "track" || type === "album") {
    if (typeof json["explicit_lyrics"] === "boolean") found.explicit = json["explicit_lyrics"];
    // Only text keeps a barcode's leading zeros.
    const key = type === "track" ? "isrc" : "upc";
    const value = json[key];
    if (typeof value === "string" && value.trim() !== "") found[key] = value.trim();
  }
  if (type === "track") {
    const album = str(obj(json["album"])?.["title"]).trim();
    if (album !== "") found.album = album;
    if (length > 0) found.lengthMs = length * 1000;
  }
  return found;
}

function splitBy(text: string, separator: string, type: ItemType): Metadata {
  const index = text.lastIndexOf(separator);
  return index > 0
    ? { title: text.slice(0, index).trim(), artist: text.slice(index + separator.length).trim(), type }
    : { title: text, artist: "", type };
}

/** TIDAL pages title themselves "Name by Artist on TIDAL" or "Name on TIDAL". */
export function tidal(html: string, type: ItemType): Metadata | null {
  const title = (titleTag(html) ?? "").replace(tidalSuffixRegex, "").trim();
  if (title === "") return null;
  // Only songs and albums name an artist; "Death by Stereo" is an artist, not "Death" by "Stereo".
  return type === "track" || type === "album" ? splitBy(title, " by ", type) : { title, artist: "", type };
}

/** SoundCloud oEmbed: tracks and sets are "Name by Artist", artists are just the name. */
export function soundCloud(answer: unknown, type: ItemType): Metadata | null {
  const json = obj(answer);
  const title = str(json?.["title"]).trim();
  if (title === "") return null;
  const author = str(json?.["author_name"]).trim();
  if (type === "artist") return { title: author === "" ? title : author, artist: "", type };
  const byAuthor = ` by ${author}`;
  return author !== "" && title.endsWith(byAuthor) ? { title: removeSuffix(title, byAuthor), artist: author, type } : { title, artist: author, type };
}
