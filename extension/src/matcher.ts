// Finds the same item in another service by its name, as the app's ExactMatcher does: the same
// name and one artist in common, so remixes, covers and deluxe editions don't win by rank.
// Any failure or uncertain match is "missing" or "failed", and the caller searches instead.

import {
  Apis,
  DeezerError,
  YOUTUBE_MUSIC_ALBUMS,
  YOUTUBE_MUSIC_ARTISTS,
  YOUTUBE_MUSIC_SONGS,
  columnText,
  soundCloudTrack,
  tidalTrack,
} from "./apis.ts";
import { Unreachable } from "./http.ts";
import { list, num, obj, objects, str, type Obj } from "./json.ts";
import { bandName, creditsArtist, sameRecording, sameVersion, shareArtist, wholeArtist } from "./names.ts";
import { serviceFor, searchQuery, type ItemType, type Metadata, type Service } from "./services.ts";

/** What looking for something came to: found, not there, or no answer, e.g. offline, which says neither. */
export type Match = { kind: "found"; url: string } | { kind: "missing" } | { kind: "failed" };

/** How long a lookup has, as in the app. */
export const LOOKUP_TIMEOUT_MS = 5_000;
/** How far another release of a song, e.g. a remaster or a video's, may be from its length. */
const SAME_LENGTH_MS = 8_000;
/** How many of the Spotify songs ListenBrainz knows by a name are read to find the one. */
const SPOTIFY_PAGES = 6;
/** How many of the recordings or albums Deezer finds by a name are looked up on TIDAL by their code, the likeliest first. */
const TIDAL_CODES = 3;
/** What firstFound takes only when none failed: TIDAL's album of the other edition, see editionRank. */
const RANK_IF_NONE_FAILED = 2;
/** A lookup of several copies makes its last call one of this many parts of the lookup's time before its limit, as in the app. */
const LAST_CALL_PARTS = 10;
/**
 * How many times the fans of each other artist of a name on Deezer the one taken for it must have, as in the app.
 * Measured live on 2026-11-30, the right one had at least 500 times each other's in Can, Yello, Ride and Lamb, and the
 * band Low 345 times the Low a reviewer saw listed first.
 */
const FANS_AHEAD = 100;
/**
 * The part of a TIDAL artist link's lookup time MusicBrainz has, from the lookup's start, waiting its turn included, so
 * what it gives still has the rest to be looked up on TIDAL, and MusicBrainz slow is TIDAL's search, not no answer.
 */
const MUSICBRAINZ_SHARE = 0.8;
/**
 * The part of a lookup's time MusicBrainz's answer has to come in first, over a song Deezer's artist search can't back,
 * as in the app: two requests a second apart, with the rest left for TIDAL.
 */
const LINK_FIRST_SHARE = 0.6;
/**
 * The part of a lookup's time a TIDAL artist whose link MusicBrainz may be asked about has, as in the app: 12 s of the 5.
 * A busy MusicBrainz, asked again after up to 7.7 s of waits, answered a link in 8.3 s at the slowest, measured from a
 * computer, and TIDAL is asked after it. The link still says first only within LINK_FIRST_SHARE of the lookup's time.
 */
const LINKED_ARTIST_SHARE = 12 / 5;

const YOUTUBE_MUSIC_WATCH_URL = "https://music.youtube.com/watch?v=";
const YOUTUBE_MUSIC_ALBUM_URL = "https://music.youtube.com/browse/";
const YOUTUBE_MUSIC_ARTIST_URL = "https://music.youtube.com/channel/";
const YOUTUBE_WATCH_URL = "https://www.youtube.com/watch?v=";

/**
 * Whether a lookup of [type] in [target] can say it isn't there, rather than that it couldn't
 * look. A playlist is someone's own and is never anywhere else; Spotify's search needs an
 * account, so only its songs are found, through ListenBrainz; YouTube can open the songs YouTube
 * Music finds but not its albums or artists. Amazon Music has no lookup at all.
 */
export function canMatchExactly(target: Service, type: ItemType): boolean {
  if (type === "playlist" || target === "amazonmusic") return false;
  return !((target === "spotify" || target === "youtube") && type !== "track");
}

function matches(metadata: Metadata, name: string, artist: string, album?: string): boolean {
  const named = album === undefined ? sameVersion(metadata.title, name) : sameRecording(metadata.title, name, album, metadata.album);
  if (!named) return false;
  if (metadata.type === "artist") return true;
  return shareArtist(metadata.artist, artist);
}

/** A known band, or a playable result naming the whole credit, rules out results by just part of it. */
function byWholeCredit<T>(metadata: Metadata, named: T[], artist: (row: T) => string, evidence: T[] = named): T[] {
  const whole = wholeArtist(metadata.artist);
  if (!bandName(metadata.artist) && !evidence.some((row) => wholeArtist(artist(row)) === whole)) return named;
  return named.filter((row) => creditsArtist(artist(row), whole));
}

function byLengthAndCredit<T>(metadata: Metadata, named: T[], lengthMs: (row: T) => number | undefined,
    artist?: (row: T) => string, opens: (row: T) => boolean = () => true): T[] {
  const ordered = asLongFirst(metadata, named, lengthMs);
  if (artist === undefined || metadata.type === "artist") return ordered;
  const playable = ordered.filter(opens);
  return byWholeCredit(metadata, playable, artist, playable.filter((row) => fitsLength(metadata.lengthMs, lengthMs(row))));
}

function fitsLength(wanted: number | undefined, found: number | undefined): boolean {
  return wanted === undefined || (found !== undefined && Math.abs(found - wanted) <= SAME_LENGTH_MS);
}

/** [named] with those as long as the song first, when its length is known, each in the order found. */
function asLongFirst<T>(metadata: Metadata, named: T[], lengthMs: (found: T) => number | undefined): T[] {
  const wanted = metadata.lengthMs;
  if (wanted === undefined) return named;
  const asLong = (found: T) => fitsLength(wanted, lengthMs(found));
  return [...named.filter(asLong), ...named.filter((found) => !asLong(found))];
}

/** This, when it's a link to [service]: an answer that has something else where its link goes has none. */
function linkTo(url: string, service: Service): string | null {
  return url !== "" && serviceFor(url) === service ? url : null;
}

/** What [target] has for [metadata], telling a song that isn't there from one that couldn't be looked for. */
export async function lookFor(target: Service, metadata: Metadata, apis: Apis, timeoutMs = LOOKUP_TIMEOUT_MS): Promise<Match> {
  if (!canMatchExactly(target, metadata.type)) return { kind: "missing" };
  let timer: ReturnType<typeof setTimeout> | undefined;
  const late = new Promise<null>((resolve) => {
    timer = setTimeout(() => resolve(null), tryMs(target, metadata, timeoutMs));
  });
  // What the lookup still asks, as MusicBrainz waiting its turn, is given up once it has an answer, or none in time.
  const done = new AbortController();
  try {
    const url = await Promise.race([lookUp(target, metadata, apis.forLookup(done.signal), timeoutMs, done.signal), late]);
    if (url === null) return { kind: "failed" };
    return url === undefined ? { kind: "missing" } : { kind: "found", url };
  } catch (error) {
    if (error instanceof Unreachable) return { kind: "failed" };
    throw error;
  } finally {
    clearTimeout(timer);
    done.abort();
  }
}

/** How long a lookup has: [timeoutMs], or LINKED_ARTIST_SHARE of it for a TIDAL artist whose link MusicBrainz may be asked about. */
function tryMs(target: Service, metadata: Metadata, timeoutMs: number): number {
  return target === "tidal" && metadata.type === "artist" && metadata.artistPages !== undefined ? timeoutMs * LINKED_ARTIST_SHARE : timeoutMs;
}

/** An abort after [ms], or once [done], timed by setTimeout like the lookup's own time. */
function abortAfter(ms: number, done: AbortSignal): AbortSignal {
  const after = new AbortController();
  const timer = setTimeout(() => after.abort(), ms);
  done.addEventListener("abort", () => clearTimeout(timer), { once: true });
  return AbortSignal.any([done, after.signal]);
}

async function lookUp(target: Service, metadata: Metadata, apis: Apis, timeoutMs: number, done: AbortSignal): Promise<string | undefined> {
  switch (target) {
    case "applemusic":
      return findOnAppleMusic(metadata, apis);
    case "deezer":
      return findOnDeezer(metadata, apis);
    case "tidal":
      return findOnTidal(metadata, apis, timeoutMs, done);
    case "spotify":
      return findOnSpotify(metadata, apis, timeoutMs);
    case "soundcloud":
      return findOnSoundCloud(metadata, apis);
    case "youtubemusic":
      return findOnYouTubeMusic(metadata, apis, YOUTUBE_MUSIC_WATCH_URL, timeoutMs, done);
    case "youtube":
      return findOnYouTubeMusic(metadata, apis, YOUTUBE_WATCH_URL, timeoutMs, done);
    case "amazonmusic":
      return undefined;
  }
}

async function findOnAppleMusic(metadata: Metadata, apis: Apis): Promise<string | undefined> {
  const [entity, nameKey, urlKey] =
    metadata.type === "track" ? (["song", "trackName", "trackViewUrl"] as const)
    : metadata.type === "album" ? (["album", "collectionName", "collectionViewUrl"] as const)
    : (["musicArtist", "artistName", "artistLinkUrl"] as const);
  const params = new URLSearchParams({ term: searchQuery(metadata), entity, limit: "10" });
  if (apis.appleCountry !== undefined) params.set("country", apis.appleCountry);
  const answer = await apis.getJson(`https://itunes.apple.com/search?${params}`);
  const named = objects(obj(answer)?.["results"]).filter((result) => {
    // Apple marks some albums in their name, e.g. "Name - Single", which the source doesn't.
    const name = str(result[nameKey]).replace(/ - (?:Single|EP)$/, "");
    return matches(metadata, name, str(result["artistName"]));
  });
  const found = byLengthAndCredit(metadata, named, (result) => num(result["trackTimeMillis"]),
    (row) => str(row["artistName"]), (row) => linkTo(str(row[urlKey]), "applemusic") !== null)[0];
  return found === undefined ? undefined : (linkTo(str(found[urlKey]), "applemusic") ?? undefined);
}

async function findOnDeezer(metadata: Metadata, apis: Apis): Promise<string | undefined> {
  const kind = metadata.type === "track" ? "track" : metadata.type === "album" ? "album" : "artist";
  const rows = await apis.deezerSearch(kind, searchQuery(metadata));
  const named = rows.filter((result) => {
    const name = str(result["title"]) || str(result["name"]);
    const artist = str(obj(result["artist"])?.["name"]) || name;
    return matches(metadata, name, artist);
  });
  const available = byLengthAndCredit(metadata, named, (result) => num(result["duration"]) * 1000,
    (row) => str(obj(row["artist"])?.["name"]), (row) => linkTo(str(row["link"]), "deezer") !== null);
  // Keep the same search window even if a later release names the right kind.
  const candidates = releaseKindFirst(available.slice(0, TIDAL_CODES), metadata);
  const ranked = editionFirst(candidates, metadata.type === "album" ? metadata.explicit : undefined).concat(available.slice(TIDAL_CODES));
  const codes: AlbumCodes = new Map();
  const found = await appleEdition(metadata, ranked, rows, apis, codes) ?? ranked.find((row) => codes.get(num(row["id"])) !== null);
  return found === undefined ? undefined : (linkTo(str(found["link"]), "deezer") ?? undefined);
}

/**
 * TIDAL's search answers only a signed-in user, but anyone can look up a recording there by its ISRC
 * and an album by its barcode, which Deezer's search gives. TIDAL's catalogue is the labels' own, so
 * what it has under them is the item itself. Not on Deezer, or under another code, it may still be
 * on TIDAL, so none found opens TIDAL's search.
 */
async function findOnTidal(metadata: Metadata, apis: Apis, timeoutMs: number, done: AbortSignal): Promise<string | undefined> {
  if (metadata.type === "track") return findSongOnTidal(metadata, apis, timeoutMs);
  if (metadata.type === "album") return findAlbumOnTidal(metadata, apis);
  return findArtistOnTidal(metadata, apis, done, timeoutMs);
}

/**
 * What [find] finds for the first of [candidates] it finds anything for, the likeliest first. They're all asked
 * at once, so the lookup takes as long as the slowest, not as all of them, but the likeliest found still wins
 * over one that answered sooner. One that fails, as TIDAL failing for one code, is passed over for the next;
 * but then none found is no answer, as the one that failed may have been it. Deezer without the thing asked,
 * as an album taken down, is none for that one; Deezer busy fails the rest, as it would fail them too.
 * The first one found sets the [shape] looked at: a later one of that shape, wherever it's listed, wins over it when
 * [rank] puts it lower, as the link's edition over the other one; of those it puts alike, the likeliest. One of another
 * shape after it isn't waited for. One at RANK_IF_NONE_FAILED is taken only when none waited for failed, nor [failed]
 * before them all, as that may have been the better one.
 */
async function firstFound<T, R>(
  candidates: T[],
  shape: (candidate: T) => string,
  rank: (found: R) => number,
  failed: unknown,
  find: (candidate: T) => Promise<R | undefined>,
): Promise<R | undefined> {
  // Each settles, so one that fails after the answer is known is no unhandled rejection.
  const tries = candidates.map((candidate) => ({
    shape: shape(candidate),
    answer: find(candidate).then((found) => ({ found }), (error: unknown) => ({ error })),
  }));
  let failure: unknown = failed;
  let best: { found: R; shape: string } | undefined;
  for (const [index, tried] of tries.entries()) {
    // One of another shape than the one found isn't waited for.
    if (best !== undefined && tried.shape !== best.shape) continue;
    const answer = await tried.answer;
    if ("error" in answer) {
      const { error } = answer;
      if (!(error instanceof Unreachable) || (error instanceof DeezerError && error.busy)) throw error;
      if (!(error instanceof DeezerError && error.noData)) failure ??= error;
    } else if (answer.found !== undefined && (best === undefined || rank(answer.found) < rank(best.found))) {
      best = { found: answer.found, shape: tried.shape };
    }
    if (best === undefined) continue;
    // Settled once it's what rank puts first, or none of its shape is left.
    const chosen = best;
    if (rank(chosen.found) > 0 && tries.slice(index + 1).some((later) => later.shape === chosen.shape)) continue;
    if (failure !== undefined && rank(chosen.found) >= RANK_IF_NONE_FAILED) throw failure;
    return chosen.found;
  }
  if (failure !== undefined) throw failure;
  return undefined;
}

/** [items] with TIDAL's most played first: a song is on its own album and on compilations, and its album's is played most. */
function mostPlayed(items: Obj[]): Obj[] {
  return [...items].sort((a, b) => num(b["popularity"]) - num(a["popularity"]));
}

/** Leave time to open the best match even when another page never answers. */
function lastCallAt(timeoutMs: number): number {
  return performance.now() + timeoutMs - timeoutMs / LAST_CALL_PARTS;
}

/**
 * Ask for each copy at once and keep the order of [codes]. Once a match is available, wait until
 * [lastCall] at most for a better one. TIDAL also limits this wait to half the lookup's time.
 */
async function copiesUnder<T>(
  codes: string[],
  lastCall: number,
  find: (code: string) => Promise<T[]>,
  waitMs = Infinity,
): Promise<{ found: T[]; failed: Unreachable | undefined }> {
  let cutOff = (): void => {};
  const late = new Promise<"late">((resolve) => {
    cutOff = () => resolve("late");
  });
  let timer: ReturnType<typeof setTimeout> | undefined;
  const asks = codes.map(async (code) => {
    const copies = await Promise.race([find(code), late]);
    if (copies === "late") throw new Unreachable(`Late answer for ${code}`);
    if (copies.length > 0) timer ??= setTimeout(cutOff, Math.min(waitMs, lastCall - performance.now()));
    return copies;
  });
  try {
    const answers = await Promise.allSettled(asks);
    let failed: Unreachable | undefined;
    const found = answers.flatMap((answer) => {
      if (answer.status === "fulfilled") return answer.value;
      if (!(answer.reason instanceof Unreachable)) throw answer.reason;
      failed ??= answer.reason;
      return [];
    });
    return { found, failed };
  } finally {
    clearTimeout(timer);
  }
}

function hasTidalId(item: Obj): boolean {
  const id = num(item["id"]);
  return id > 0 && Number.isSafeInteger(id);
}

/** Deezer can list the band's recording under one part of its name. Only TIDAL can confirm that code. */
function deezerArtist(row: Obj): string {
  return str(obj(row["artist"])?.["name"]);
}

function deezerCandidate(metadata: Metadata, row: Obj): boolean {
  const title = str(row["title"]);
  const artist = deezerArtist(row);
  if (matches(metadata, title, artist)) return true;
  const band = bandName(metadata.artist);
  return band !== undefined && sameVersion(metadata.title, title) && band.split(/[&/]/).some((part) => wholeArtist(part) === wholeArtist(artist));
}

/** A song's own code comes first. Only a missing recording needs Deezer's search for other releases. */
async function findSongOnTidal(metadata: Metadata, apis: Apis, timeoutMs: number): Promise<string | undefined> {
  const lastCall = lastCallAt(timeoutMs);
  const whole = wholeArtist(metadata.artist);
  const artist = (item: Obj) => tidalTrack(item)?.artist ?? "";
  const duration = (item: Obj) => num(item["duration"]) * 1000;
  const asLong = (item: Obj) => fitsLength(metadata.lengthMs, duration(item));
  const sameEdition = (explicit: unknown) => metadata.explicit === undefined || typeof explicit !== "boolean" || explicit === metadata.explicit;
  const url = (item: Obj) => `https://tidal.com/browse/track/${num(item["id"])}`;
  const copies = async (isrc: string) => (await apis.tidalTracksByIsrc(isrc)).filter((item) => {
    // Only the requested recording can inherit the edition Deezer gave for that code.
    const returned = code(item["isrc"]);
    const checkCode = metadata.isrc !== undefined || metadata.explicit !== undefined;
    if (checkCode && returned !== "" && returned.toUpperCase() !== isrc.toUpperCase()) return false;
    if (!hasTidalId(item)) return false;
    const song = tidalTrack(item);
    return song !== null && matches(metadata, song.title, song.artist) && sameEdition(item["explicit"]);
  });
  let failed: Unreachable | undefined;
  const ownCode = metadata.isrc;
  if (ownCode !== undefined) {
    try {
      const own = (await copies(ownCode)).filter((item) => asLong(item) && creditsArtist(artist(item), whole));
      const found = mostPlayed(own)[0];
      if (found !== undefined) return url(found);
    } catch (error) {
      if (!(error instanceof Unreachable)) throw error;
      failed = error;
    }
  }

  const named = (await apis.deezerSearch("track", searchQuery(metadata))).filter((item) =>
    deezerCandidate(metadata, item) && sameEdition(item["explicit_lyrics"]) && code(item["isrc"]) !== "",
  );
  // A playable result credited to all of AC/DC rules out DC, even under another code. Without that
  // evidence, X/Y may be two artists and either name can open the song.
  const together = ownCode !== undefined || bandName(metadata.artist) !== undefined || named.some((item) => asLong(item) && wholeArtist(deezerArtist(item)) === whole);
  const first = (item: Obj) => !together || creditsArtist(deezerArtist(item), whole);
  const asked = new Set([ownCode]);
  const ask = async (rows: Obj[]) => {
    const codes = asLongFirst(metadata, rows, duration).map((item) => code(item["isrc"])).filter((isrc) => !asked.has(isrc));
    const next = [...new Set(codes)].slice(0, TIDAL_CODES);
    for (const isrc of next) asked.add(isrc);
    const answers = await copiesUnder(next, lastCall, copies, timeoutMs / 2);
    failed ??= answers.failed;
    return answers.found;
  };
  const found = await ask(named.filter(first));
  const byWhole = (item: Obj) => creditsArtist(artist(item), whole);
  // Another Deezer artist's code can still lead to the band's own release on TIDAL.
  if (together && !found.some((item) => asLong(item) && byWhole(item))) {
    found.push(...await ask(named.filter((item) => !first(item))));
  }
  const wholeOnTidal = found.some((item) => asLong(item) && wholeArtist(artist(item)) === whole);
  const kept = together || wholeOnTidal ? found.filter(byWhole) : found;
  const eligible = ownCode === undefined ? kept : kept.filter(asLong);
  const pick = byLengthAndCredit(metadata, mostPlayed(eligible), duration)[0];
  if (pick === undefined && failed !== undefined) throw failed;
  return pick === undefined ? undefined : url(pick);
}

/**
 * The album by the link's own barcode, as a Deezer album's, which is the edition itself, with no search. Else, or when
 * TIDAL has nothing, fails or has only the other edition under it, by the name, see tidalAlbumByName: a reissue may
 * still be there. The other edition under the link's own barcode opens over the name's; the link's barcode failing
 * counts as one more lookup that failed, so the name's other edition doesn't open after it.
 */
async function findAlbumOnTidal(metadata: Metadata, apis: Apis): Promise<string | undefined> {
  let own: Obj | undefined;
  let ownFailure: Unreachable | undefined;
  if (metadata.upc !== undefined) {
    try {
      own = await albumOnTidal(metadata, metadata.upc, apis, true);
    } catch (error) {
      if (!(error instanceof Unreachable)) throw error;
      ownFailure = error;
    }
  }
  const verified = (album: Obj | undefined) => (album !== undefined && editionRank(metadata, album) < RANK_IF_NONE_FAILED ? album : undefined);
  let found = verified(own);
  if (found === undefined) {
    const named = await tidalAlbumByName(metadata, apis, ownFailure);
    found = own === undefined ? named : (verified(named) ?? own);
  }
  return found === undefined ? undefined : `https://tidal.com/browse/album/${num(found["id"])}`;
}

/**
 * The album by the barcode of the first of Deezer's albums by the name that TIDAL has, the link's edition first, see
 * editionFirst: an explicit and a clean edition go by one name, and Deezer lists DAMN.'s explicit one first, which
 * opened for its clean link. TIDAL says which edition it has too, see editionRank, but only among albums of one shape
 * next to each other: a single of the album's name, or its deluxe edition, is another release, even of the link's
 * edition. Apple Music can name a single or EP, so try that kind and edition first, across song counts.
 * [failed] is a lookup that failed before, as of the link's own barcode.
 */
async function tidalAlbumByName(metadata: Metadata, apis: Apis, failed: Unreachable | undefined): Promise<Obj | undefined> {
  const results = await apis.deezerSearch("album", searchQuery(metadata));
  const named = results.filter((row) => deezerCandidate(metadata, row));
  const whole = wholeArtist(metadata.artist);
  const together = metadata.upc !== undefined || bandName(metadata.artist) !== undefined || named.some((row) => wholeArtist(deezerArtist(row)) === whole);
  const first = (row: Obj) => !together || creditsArtist(deezerArtist(row), whole);
  const asked = new Map<string, Promise<Obj | undefined>>();
  const under = async (album: Obj, codes: AlbumCodes, wanted = metadata) => {
    const id = num(album["id"]);
    const saved = codes.get(id);
    const upc = saved === undefined ? await barcode(id, apis) : saved;
    if (!upc) return undefined;
    const answer = asked.get(upc) ?? albumOnTidal(wanted, upc, apis, together);
    asked.set(upc, answer);
    return answer;
  };
  const search = async (rows: Obj[]) => {
    const candidates = editionFirst(releaseKindFirst(rows, metadata), metadata.explicit).slice(0, TIDAL_CODES);
    const codes: AlbumCodes = new Map();
    const preferred = await appleEdition(metadata, candidates, results, apis, codes);
    if (preferred !== undefined) {
      const wanted = candidates.includes(preferred) ? metadata : { ...metadata, title: str(preferred["title"]) };
      const release = await under(preferred, codes, wanted);
      if (release !== undefined && editionRank(metadata, release) === 0) return release;
    }
    return firstFound<Obj, Obj>(candidates, albumShape, (album) => editionRank(metadata, album), failed, (row) => under(row, codes));
  };
  return await search(named.filter(first)) ?? search(named.filter((row) => !first(row)));
}

// Deezer can open a release without a barcode (""). Only a removed album (null) must be skipped.
type AlbumCodes = Map<number, string | null>;

async function barcode(id: number, apis: Apis): Promise<string> {
  return code((await apis.deezer(`album/${id}`))?.["upc"]);
}

/**
 * Check only releases tied with the first for kind and explicitness. A deluxe title outside
 * the normal matches can win with proof, but never participates in the fallback ranking.
 */
async function appleEdition(metadata: Metadata, rows: Obj[], results: Obj[], apis: Apis, codes: AlbumCodes): Promise<Obj | undefined> {
  const source = metadata.appleAlbum;
  const first = rows[0];
  if (source === undefined || metadata.explicit === undefined || first === undefined) return undefined;
  const kind = first["record_type"];
  if (typeof kind !== "string" || kind.trim() === "") return undefined;
  const titles = [`${metadata.title} (Deluxe)`, `${metadata.title} (Deluxe Edition)`];
  const deluxe = results.filter((row) => metadata.appleTracks !== undefined &&
    titles.includes(str(row["title"])) && deezerArtist(row) === metadata.artist && linkTo(str(row["link"]), "deezer") !== null);
  const tied = rows.concat(deluxe).slice(0, TIDAL_CODES).filter((row) =>
    row["record_type"] === kind && row["explicit_lyrics"] === metadata.explicit && num(row["id"]) > 0);
  const ids = [...new Set(tied.map((row) => num(row["id"])))];
  if (tied[0] !== first || ids.length < 2) return undefined;

  const details = new Map<number, Obj>();
  await Promise.all(ids.map(async (id) => {
    try {
      const album = await apis.deezer(`album/${id}`) ?? {};
      details.set(id, album);
      codes.set(id, code(album["upc"]));
    } catch (error) {
      if (!(error instanceof DeezerError && error.noData)) throw error;
      codes.set(id, null);
    }
  }));
  const barcodes = [...new Set(codes.values())].filter((value): value is string => value !== null && /^(?:[0-9]{8}|[0-9]{12,14})$/.test(value));
  if (barcodes.length < 2) return undefined;
  const answers = await Promise.all(barcodes.map(async (upc) => {
    const query = new URLSearchParams({ upc, country: source.country ?? "us" });
    const answer = obj(await apis.getJson(`https://itunes.apple.com/lookup?${query}`));
    if (answer === undefined) throw new Unreachable("Invalid Apple lookup response");
    return list(answer["results"]);
  }));
  // Every Misfits barcode returns the whole family, including the remaster. Only a
  // complete ordered track list that identifies one release can break that tie.
  const tracks = metadata.appleTracks;
  if (tracks !== undefined && answers.every((group) => group.length > 1 && objects(group).some((row) =>
    row["wrapperType"] === "collection" && str(row["collectionId"]) === source.id && row["trackCount"] === tracks.length))) {
    const matching = [...details].filter(([, album]) => {
      const songs = objects(obj(album["tracks"])?.["data"]);
      return barcodes.includes(code(album["upc"])) && album["nb_tracks"] === tracks.length && songs.length === tracks.length &&
        songs.every((song, i) => song["title"] === tracks[i]);
    }).map(([id]) => id);
    return matching.length === 1 ? tied.find((row) => num(row["id"]) === matching[0]) : undefined;
  }
  const collections = answers.map((results) => {
    const only = obj(results[0]);
    if (results.length !== 1 || only?.["wrapperType"] !== "collection") return "";
    const id = str(only["collectionId"]);
    return /^[1-9][0-9]*$/.test(id) ? id : "";
  });
  if (collections.includes("")) return undefined;
  const matches = barcodes.filter((_, index) => collections[index] === source.id);
  return matches.length === 1 ? tied.find((row) => codes.get(num(row["id"])) === matches[0]) : undefined;
}

/** An ISRC or barcode Deezer gives, without the spaces around it, as TIDAL finds none with them; only as text, which keeps its leading zeros. */
function code(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

/** TIDAL's album under the barcode [upc] that's the album by its name and artist: of the link's edition first, then the most played. */
async function albumOnTidal(metadata: Metadata, upc: string, apis: Apis, together: boolean): Promise<Obj | undefined> {
  const credit = (item: Obj) => objects(item["artists"]).map((artist) => str(artist["name"])).join(", ");
  // TIDAL can add a leading zero to a UPC. A different barcode rules out the result even if it is more popular.
  const albums = mostPlayed(await apis.tidalAlbumsByUpc(upc)).filter((item) => {
    const returned = item["upc"];
    const listed = typeof returned === "number" ? String(returned) : code(returned);
    return (listed === "" || listed.replace(/^0+/, "") === upc.replace(/^0+/, "")) &&
      hasTidalId(item) && matches(metadata, str(item["title"]), credit(item));
  });
  const named = together ? albums.filter((item) => creditsArtist(credit(item), wholeArtist(metadata.artist))) : byWholeCredit(metadata, albums, credit);
  // A stable sort, so each rank keeps the most played first.
  return named.sort((a, b) => editionRank(metadata, a) - editionRank(metadata, b))[0];
}

/**
 * How sure TIDAL's [album] is the link's edition: 0 when TIDAL says it is, or the link doesn't say; 1 when TIDAL doesn't
 * say; 2 when TIDAL says it's the other one, which opens only when nothing better is found.
 */
function editionRank(metadata: Metadata, album: Obj): number {
  const explicit = album["explicit"];
  if (metadata.explicit === undefined || explicit === metadata.explicit) return 0;
  return typeof explicit === "boolean" ? RANK_IF_NONE_FAILED : 1;
}

/** Apple names the kind and edition, even when two singles have different numbers of songs. */
function releaseKindFirst(albums: Obj[], metadata: Metadata): Obj[] {
  const kind = metadata.releaseType;
  if (kind === undefined) return albums;
  const rank = (album: Obj) => {
    if (album["record_type"] !== kind) return 2;
    return Number(metadata.explicit !== undefined && album["explicit_lyrics"] !== metadata.explicit);
  };
  return [...albums].sort((a, b) => rank(a) - rank(b));
}

/**
 * Deezer's [albums] of the link's edition first, when it says which, explicit or clean, else as they are. Only among
 * albums of one shape, see albumShape, listed next to each other, as an album's two editions are, so no other release
 * moves: a two-song single of the name that says it's the link's edition isn't the album, nor is a deluxe edition
 * listed after the album.
 */
function editionFirst(albums: Obj[], explicit: boolean | undefined): Obj[] {
  if (explicit === undefined) return albums;
  const runs: Obj[][] = [];
  for (const album of albums) {
    const run = runs.at(-1);
    if (run !== undefined && albumShape(run.at(-1) ?? album) === albumShape(album)) run.push(album);
    else runs.push([album]);
  }
  // A stable sort, so each edition keeps Deezer's order.
  return runs.flatMap((run) => run.sort((a, b) => Number(a["explicit_lyrics"] !== explicit) - Number(b["explicit_lyrics"] !== explicit)));
}

/** A Deezer album's shape: the kind of release, as album or single, and how many songs, which two editions of one album share. */
function albumShape(album: Obj): string {
  return `${str(album["record_type"])}\u0000${num(album["nb_tracks"])}`;
}

/**
 * Some of the artist's songs' ISRCs, by Deezer, as in the app. A Deezer artist's link gives one by the link's own artist,
 * with no search by the name. Else Deezer's artist of the name is the one likeliestArtist takes, of those its artist search
 * lists, and the code is that artist's first song among those Deezer finds by the name, or else, as a name like "Can"
 * finds others' songs, their most played. The first song found of the name may be a far less known artist's, so it alone
 * doesn't say who. A song by one of the name the artist search doesn't list leaves that one's fans untold, so neither
 * search says who, and the link may, see linkedArtistOnTidal. With the artist search failing or finding no one, the songs
 * say who, as long as they're all by the same one, but not backed; with it failing and them not all by one, it's no answer.
 */
async function deezerArtistIsrcs(metadata: Metadata, apis: Apis): Promise<ArtistCodes> {
  let artistId = metadata.deezerId;
  let backed = true;
  if (artistId === undefined) {
    const [songs, listed] = await Promise.all([
      apis.deezerSearch("track", searchQuery(metadata)),
      apis.deezerSearch("artist", searchQuery(metadata)).then(
        (found) => ({ found }),
        (error: unknown) => ({ error }),
      ),
    ]);
    if ("error" in listed && !(listed.error instanceof Unreachable)) throw listed.error;
    const sungBy = songArtists(metadata, songs);
    const artists = "found" in listed ? listed.found.filter((result) => matches(metadata, str(result["name"]), "")) : [];
    const listsThem = sungBy.every((sung) => artists.some((artist) => num(artist["id"]) === num(sung["id"])));
    backed = artists.length > 0;
    const candidates = backed ? (listsThem ? artists : []) : sungBy;
    const sung = sungBy[0];
    const artist = likeliestArtist(candidates, sung === undefined ? undefined : num(sung["id"]));
    if (artist === undefined) {
      if ("error" in listed) throw listed.error;
      return { isrcs: [], backed };
    }
    const id = num(artist["id"]);
    const song = songs.find((result) => {
      const by = obj(result["artist"]);
      return by !== undefined && num(by["id"]) === id && str(result["isrc"]).trim() !== "";
    });
    if (song !== undefined) return { isrcs: [str(song["isrc"]).trim()], backed };
    artistId = String(id);
  }
  const top = objects((await apis.deezer(`artist/${artistId}/top`, { limit: "1" }))?.["data"])[0];
  const isrc = top === undefined ? await albumSongIsrc(artistId, apis) : str((await apis.deezer(`track/${num(top["id"])}`))?.["isrc"]).trim();
  return { isrcs: isrc === "" ? [] : [isrc], backed };
}

/** Codes of an artist's songs, backed when more than Deezer's song search alone says whose they are. */
interface ArtistCodes {
  isrcs: string[];
  backed: boolean;
}

/**
 * The TIDAL artist whose pages elsewhere the link names, as MusicBrainz knows them, for one Deezer doesn't settle, as Love,
 * Arthur Lee's band, whom Deezer's search never lists: the one artist of the name TIDAL credits on each of the first
 * recordings MusicBrainz credits to them alone that TIDAL has, as in the app. Two of the name on them all, as on a song by
 * two Loves, is none. MusicBrainz busy, as it often is, or slower than [signal] allows, is none too, so TIDAL's search
 * opens, as it did before MusicBrainz was asked; TIDAL not answering is no answer.
 */
async function linkedArtistOnTidal(metadata: Metadata, apis: Apis, signal: AbortSignal, tidal: AbortSignal): Promise<number | undefined> {
  if (metadata.artistPages === undefined) return undefined;
  let isrcs: string[];
  try {
    isrcs = await apis.musicBrainzArtistIsrcs(metadata.artistPages, (name) => matches(metadata, name, ""), signal);
  } catch (error) {
    if (error instanceof Unreachable) return undefined;
    throw error;
  }
  const answers = await Promise.allSettled(isrcs.slice(0, TIDAL_CODES).map((isrc) => namedOnTidal(metadata, isrc, apis, tidal)));
  const failures = answers.flatMap((answer) => (answer.status === "rejected" ? [answer.reason as unknown] : []));
  // A failure that isn't the network's or a service's is a bug, not an answer to pass over.
  const bug = failures.find((error) => !(error instanceof Unreachable));
  if (bug !== undefined) throw bug;
  const named = answers.flatMap((answer) => (answer.status === "fulfilled" && answer.value.length > 0 ? [new Set(answer.value)] : []));
  if (named.length === 0 && failures.length > 0) throw failures[0];
  const [first, ...rest] = named;
  const common = [...(first ?? [])].filter((id) => rest.every((ids) => ids.has(id)));
  return common.length === 1 ? common[0] : undefined;
}

/** The ids of the artists of [metadata]'s name TIDAL credits on its copies of the recording [isrc], the most played copy's first. */
async function namedOnTidal(metadata: Metadata, isrc: string, apis: Apis, signal: AbortSignal): Promise<number[]> {
  const credited = mostPlayed(await apis.tidalTracksByIsrc(isrc, signal)).flatMap((item) => objects(item["artists"]));
  return [...new Set(credited.filter((artist) => matches(metadata, str(artist["name"]), "")).map((artist) => num(artist["id"])))];
}

/**
 * The first song of the first album Deezer lists for the artist, or blank, for one it lists no most played songs of, as the
 * band Low asked from Argentina (2026-11-30), though their albums were all there. An album's songs come with their ISRC.
 */
async function albumSongIsrc(artistId: string, apis: Apis): Promise<string> {
  const album = objects((await apis.deezer(`artist/${artistId}/albums`, { limit: "1" }))?.["data"])[0];
  if (album === undefined) return "";
  return str(objects((await apis.deezer(`album/${num(album["id"])}/tracks`, { limit: "1" }))?.["data"])[0]?.["isrc"]).trim();
}

/**
 * The artists of [metadata]'s name credited on Deezer's [songs], each once, in the order found. Their fans are untold
 * there, so likeliestArtist takes one of them only when they're all the same artist.
 */
function songArtists(metadata: Metadata, songs: Obj[]): Obj[] {
  const artists = new Map<number, Obj>();
  for (const song of songs) {
    const artist = obj(song["artist"]);
    if (artist !== undefined && matches(metadata, str(artist["name"]), "") && !artists.has(num(artist["id"]))) artists.set(num(artist["id"]), artist);
  }
  return [...artists.values()];
}

/**
 * The one of Deezer's [artists] of a name to take: the only one, or the one with at least FANS_AHEAD times the fans of
 * each other, as Deezer doesn't list the likeliest first, as two Lows. A link to the far less known one is far rarer,
 * though it then opens the famous one. Closer, it's the one with the most fans only when the first song of the name
 * Deezer finds is theirs too, by the artist [sung]: two signs agreeing, as for Live, who had 52 times the fans of Liv.E,
 * whose name reads the same, on 2026-12-06. Else, or with anyone's fans untold, it's none.
 */
function likeliestArtist(artists: Obj[], sung: number | undefined): Obj | undefined {
  if (artists.length < 2) return artists[0];
  const ranked: [Obj, number][] = [];
  for (const artist of artists) {
    const fans = artist["nb_fan"];
    if (typeof fans !== "number") return undefined;
    ranked.push([artist, fans]);
  }
  ranked.sort((a, b) => b[1] - a[1]);
  const [first, second] = ranked;
  if (first === undefined || second === undefined || first[1] <= second[1]) return undefined;
  return first[1] >= FANS_AHEAD * second[1] || num(first[0]["id"]) === sung ? first[0] : undefined;
}

/**
 * An artist by their songs on TIDAL, as in the app. Deezer's searches say who first, see deezerArtistIsrcs, and the first
 * artist of the name TIDAL credits on its most played copy of their song is them. With none found that way, as for an
 * artist Deezer doesn't list or one whose songs TIDAL credits to no one of the name, the link may still say who, see
 * linkedArtistOnTidal, with MusicBrainz given up on past its share of the lookup's time. When Deezer's artist search can't back
 * its song search, failing or finding no one, the link and the songs are asked at once, and the link says first when it
 * names someone within LINK_FIRST_SHARE of the lookup's time, from its start, so the songs still have the rest to say
 * in; else the songs say, with TIDAL already asked, and the link only when they name no one. Each side's requests are
 * given up once the lookup is [done], which is as soon as one side says, so the side not taken stops asking. Deezer
 * failing is no answer only when the link doesn't settle it either.
 */
async function findArtistOnTidal(metadata: Metadata, apis: Apis, done: AbortSignal, timeoutMs: number): Promise<string | undefined> {
  // On a steady clock: the computer's time of day can be set back or on while the lookup runs.
  const linkFirstUntil = performance.now() + timeoutMs * LINK_FIRST_SHARE;
  // MusicBrainz is only asked for an artist with a link, which has LINKED_ARTIST_SHARE of the lookup's time.
  const musicBrainz = abortAfter(timeoutMs * LINKED_ARTIST_SHARE * MUSICBRAINZ_SHARE, done);
  const failures: unknown[] = [];
  // A failure that isn't the network's or a service's is a bug, not an answer to pass over.
  const kept = <T>(promise: Promise<T>): Promise<T | undefined> =>
    promise.catch((error: unknown) => {
      if (!(error instanceof Unreachable)) throw error;
      failures.push(error);
      return undefined;
    });
  const codes = await kept(deezerArtistIsrcs(metadata, apis));
  let linked: Promise<number | undefined> | undefined;
  const link = (): Promise<number | undefined> => (linked ??= kept(linkedArtistOnTidal(metadata, apis, musicBrainz, done)));
  const unbacked = codes?.backed === false;
  if (unbacked) void link().catch(() => undefined);
  // One artist's songs: all of one shape and ranked alike, so the likeliest named on TIDAL wins.
  const sung = kept(firstFound((codes?.isrcs ?? []).slice(0, TIDAL_CODES), () => "", () => 0, undefined, async (isrc) => (await namedOnTidal(metadata, isrc, apis, done))[0]));
  void sung.catch(() => undefined);
  const first = unbacked ? await within(link(), linkFirstUntil - performance.now()) : undefined;
  const found = first ?? (await sung) ?? (await link());
  if (found === undefined && failures.length > 0) throw failures[0];
  return found === undefined ? undefined : `https://tidal.com/browse/artist/${found}`;
}

/** What [promise] gives within [ms], or none. */
async function within<T>(promise: Promise<T>, ms: number): Promise<T | undefined> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    const late = new Promise<undefined>((resolve) => {
      timer = setTimeout(() => resolve(undefined), ms);
    });
    return await Promise.race([promise, late]);
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Spotify's search needs an account, but ListenBrainz knows which Spotify songs go by a name, and
 * each song's own page says its name, artist and length, so the one that's this song is picked
 * from the first few. Only songs: ListenBrainz knows no albums or artists.
 */
async function findOnSpotify(metadata: Metadata, apis: Apis, timeoutMs: number): Promise<string | undefined> {
  const lastCall = lastCallAt(timeoutMs);
  const ids = (await apis.spotifyIds(metadata.title, metadata.artist)).slice(0, SPOTIFY_PAGES);
  const { found: named, failed } = await copiesUnder(ids, lastCall, async (id) => {
    const song = await apis.spotifySong(id);
    return song !== null && matches(metadata, song.metadata.title, song.metadata.artist) ? [song] : [];
  });
  if (named.length === 0 && failed !== undefined) throw failed;

  const close = named.filter((song) => fitsLength(metadata.lengthMs, song.metadata.lengthMs));
  const best = byWholeCredit(metadata, close.length > 0 ? close : named, (song) => song.metadata.artist, close);
  // Keep ListenBrainz order unless Spotify confirms both the video and its audio alternative.
  const first = best[0];
  if (first?.isMusicVideo === true) return best.find((song) => song.isMusicVideo === false)?.url ?? first.url;
  return first?.url;
}

/**
 * Anyone can upload to SoundCloud under any name, so a song or album counts only when it's the
 * artist's own, or a verified account's, and an artist only when verified.
 */
async function findOnSoundCloud(metadata: Metadata, apis: Apis): Promise<string | undefined> {
  const band = bandName(metadata.artist);
  const owned = (user: Obj | undefined) => user !== undefined && (user["verified"] === true ||
    (band ? creditsArtist(str(user["username"]), wholeArtist(band)) : shareArtist(metadata.artist, str(user["username"]))));
  const link = (row: Obj) => linkTo(str(row["permalink_url"]), "soundcloud");
  const query = searchQuery(metadata);
  if (metadata.type === "artist") {
    const artist = (await apis.soundCloudSearch("users", query)).find((result) =>
      result["verified"] === true && sameVersion(metadata.title, str(result["username"])));
    return artist === undefined ? undefined : (link(artist) ?? undefined);
  }
  const tracks = metadata.type === "track";
  const rows = await apis.soundCloudSearch(tracks ? "tracks" : "albums", query);
  const named = rows.flatMap((row) => {
    // SoundCloud gives milliseconds. Older uploads can omit the duration.
    const duration = num(row["duration"]);
    if (tracks && duration > 0 && !fitsLength(metadata.lengthMs, duration)) return [];
    const user = obj(row["user"]);
    const song = tracks ? soundCloudTrack(row) : { title: str(row["title"]), artist: str(user?.["username"]) };
    const url = link(row);
    return song !== null && url !== null && matches(metadata, song.title, song.artist) && owned(user) ? [{ url, artist: song.artist }] : [];
  });
  return byWholeCredit(metadata, named, (item) => item.artist)[0]?.url;
}

/** "4:46" or "1:02:03" as milliseconds, or undefined for anything else. */
function lengthMsOf(text: string): number | undefined {
  const parts = text.trim().split(":");
  if (parts.length < 2 || parts.length > 3) return undefined;
  const numbers = parts.map((part) => (/^\d+$/.test(part.trim()) ? Number(part) : Number.NaN));
  return numbers.some(Number.isNaN) ? undefined : numbers.reduce((total, part) => total * 60 + part, 0) * 1000;
}

/**
 * YouTube Music's search, filtered to songs, albums or artists. Songs are also watchable on
 * YouTube itself, which has no such filter, so [watchUrl] picks the site the video id opens on.
 */
async function findOnYouTubeMusic(metadata: Metadata, apis: Apis, watchUrl: string, timeoutMs: number, done: AbortSignal): Promise<string | undefined> {
  const isSong = metadata.type === "track";
  const params = isSong ? YOUTUBE_MUSIC_SONGS : metadata.type === "album" ? YOUTUBE_MUSIC_ALBUMS : YOUTUBE_MUSIC_ARTISTS;
  // The album helps choose among the answers, but the search only needs the title and artist. Asking in
  // turn let a slow Spotify page use up the tab's eight seconds. Give that page half the lookup time.
  const [items, track] = await Promise.all([
    apis.youtubeMusicSearch(searchQuery(metadata), params),
    metadata.spotifyTrackUrl === undefined ? metadata : apis.withSpotifyAlbum(metadata, metadata.spotifyTrackUrl, abortAfter(timeoutMs / 2, done)),
  ]);
  return rankYouTubeMusic(youtubeMusicMatches(items, track, watchUrl), metadata)[0]?.url;
}

type MusicMatch = { url: string; artist: string; lengthMs: number | undefined };

/** Retain only matched credits, links and durations so a late clock can rank them without another search. */
export async function youtubeMusicVideoFor(metadata: Metadata, apis: Apis) {
  const items = await apis.youtubeMusicSearch(searchQuery(metadata), YOUTUBE_MUSIC_SONGS);
  const matches = youtubeMusicMatches(items, metadata, YOUTUBE_MUSIC_WATCH_URL);
  return (lengthMs: number | undefined) =>
    rankYouTubeMusic(matches, { ...metadata, lengthMs })[0]?.url.slice(YOUTUBE_MUSIC_WATCH_URL.length);
}

function youtubeMusicMatches(items: Obj[], track: Metadata, watchUrl: string) {
  const isSong = track.type === "track";
  const found: MusicMatch[] = [];
  for (const item of items) {
    const columns = objects(item["flexColumns"]).map(columnText);
    const name = columns[0] ?? "";
    // The second line is "Artist • Album • 4:46" for songs and "Album • Artist • 2012" for albums.
    const details = (columns[1] ?? "").split(" • ");
    const artist = isSong ? (details[0] ?? "") : (details[1] ?? "");
    // A song's album may say what version it is, "Song" on "… Remix".
    const album = isSong ? str(details[1]) : undefined;
    if (!matches(track, name, artist, album)) continue;
    let url: string | undefined;
    if (isSong) {
      const id = str(obj(item["playlistItemData"])?.["videoId"]);
      url = id === "" ? undefined : watchUrl + id;
    } else {
      const id = str(obj(obj(item["navigationEndpoint"])?.["browseEndpoint"])?.["browseId"]);
      url = id === "" ? undefined : (track.type === "album" ? YOUTUBE_MUSIC_ALBUM_URL : YOUTUBE_MUSIC_ARTIST_URL) + id;
    }
    if (url !== undefined) found.push({ url, artist, lengthMs: lengthMsOf(str(details.at(-1))) });
  }
  return found;
}

function rankYouTubeMusic(found: MusicMatch[], metadata: Metadata) {
  const isSong = metadata.type === "track";
  // A radio edit may find only the album track. A row over twice as long needs more than a matching name.
  const wanted = metadata.lengthMs;
  const eligible = isSong && wanted ? found.filter(({ lengthMs }) => (lengthMs ?? wanted) - wanted <= Math.max(wanted, SAME_LENGTH_MS)) : found;
  return byLengthAndCredit(metadata, eligible, (row) => row.lengthMs, (row) => row.artist);
}
