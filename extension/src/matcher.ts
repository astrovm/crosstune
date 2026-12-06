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
import { num, obj, objects, str, type Obj } from "./json.ts";
import { artists, sameVersion } from "./names.ts";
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
/** How many ranks there are, see editionRank. */
const RANKS = RANK_IF_NONE_FAILED + 1;
/** A lookup of TIDAL's codes makes its last call one of this many parts of the lookup's time before its limit, as in the app. */
const LAST_CALL_PARTS = 10;
/**
 * How many times the fans of each other artist of a name on Deezer the one taken for it must have, as in the app.
 * Measured live on 2026-11-30, the right one had at least 500 times each other's in Can, Yello, Ride and Lamb, and the
 * band Low 345 times the Low a reviewer saw listed first.
 */
const FANS_AHEAD = 100;

const YOUTUBE_MUSIC_WATCH_URL = "https://music.youtube.com/watch?v=";
const YOUTUBE_MUSIC_ALBUM_URL = "https://music.youtube.com/browse/";
const YOUTUBE_MUSIC_ARTIST_URL = "https://music.youtube.com/channel/";
const YOUTUBE_WATCH_URL = "https://www.youtube.com/watch?v=";

/**
 * Whether a lookup of [type] in [target] can say it isn't there, rather than that it couldn't
 * look. A playlist is someone's own and is never anywhere else; Spotify's search needs an
 * account, so only its songs are found, through ListenBrainz; Amazon Music's pages show nothing
 * without JavaScript, so it has no lookup at all.
 */
export function canMatchExactly(target: Service, type: ItemType): boolean {
  if (type === "playlist" || target === "amazonmusic") return false;
  return !(target === "spotify" && type !== "track");
}

/** Whether [name] is one of [metadata]'s artists, e.g. the account an upload is on. */
function sameArtist(metadata: Metadata, name: string): boolean {
  const wanted = artists(metadata.artist);
  return [...artists(name)].some((artist) => wanted.has(artist));
}

function matches(metadata: Metadata, name: string, artist: string, album = ""): boolean {
  if (!sameVersion(metadata.title, name, album)) return false;
  if (metadata.type === "artist") return true;
  return sameArtist(metadata, artist);
}

/**
 * The first of [named], what a search found under the song's name, that's as long as the song,
 * when its length is known, as the same name is often on an edit or another mix of it; or else
 * the first.
 */
function asLongAs<T>(metadata: Metadata, named: T[], lengthMs: (found: T) => number | undefined): T | undefined {
  return asLongFirst(metadata, named, lengthMs)[0];
}

/** [named] with those as long as the song first, when its length is known, each in the order found. */
function asLongFirst<T>(metadata: Metadata, named: T[], lengthMs: (found: T) => number | undefined): T[] {
  const wanted = metadata.lengthMs;
  if (wanted === undefined) return named;
  const asLong = (found: T): boolean => {
    const length = lengthMs(found);
    return length !== undefined && Math.abs(length - wanted) <= SAME_LENGTH_MS;
  };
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
    timer = setTimeout(() => resolve(null), timeoutMs);
  });
  try {
    const url = await Promise.race([lookUp(target, metadata, apis, timeoutMs), late]);
    if (url === null) return { kind: "failed" };
    return url === undefined ? { kind: "missing" } : { kind: "found", url };
  } catch (error) {
    if (error instanceof Unreachable) return { kind: "failed" };
    throw error;
  } finally {
    clearTimeout(timer);
  }
}

async function lookUp(target: Service, metadata: Metadata, apis: Apis, timeoutMs: number): Promise<string | undefined> {
  switch (target) {
    case "applemusic":
      return findOnAppleMusic(metadata, apis);
    case "deezer":
      return findOnDeezer(metadata, apis);
    case "tidal":
      return findOnTidal(metadata, apis, timeoutMs);
    case "spotify":
      return findOnSpotify(metadata, apis);
    case "soundcloud":
      return findOnSoundCloud(metadata, apis);
    case "youtubemusic":
      return findOnYouTubeMusic(metadata, apis, YOUTUBE_MUSIC_WATCH_URL);
    case "youtube":
      return findOnYouTubeMusic(metadata, apis, YOUTUBE_WATCH_URL);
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
  const found = asLongAs(metadata, named, (result) => num(result["trackTimeMillis"]));
  return found === undefined ? undefined : (linkTo(str(found[urlKey]), "applemusic") ?? undefined);
}

async function findOnDeezer(metadata: Metadata, apis: Apis): Promise<string | undefined> {
  const kind = metadata.type === "track" ? "track" : metadata.type === "album" ? "album" : "artist";
  const named = (await apis.deezerSearch(kind, searchQuery(metadata))).filter((result) => {
    const name = str(result["title"]) || str(result["name"]);
    const artist = str(obj(result["artist"])?.["name"]) || name;
    return matches(metadata, name, artist);
  });
  const found = asLongAs(metadata, named, (result) => num(result["duration"]) * 1000);
  return found === undefined ? undefined : (linkTo(str(found["link"]), "deezer") ?? undefined);
}

/**
 * TIDAL's search answers only a signed-in user, but anyone can look up a recording there by its ISRC
 * and an album by its barcode, which Deezer's search gives. TIDAL's catalogue is the labels' own, so
 * what it has under them is the item itself. Not on Deezer, or under another code, it may still be
 * on TIDAL, so none found opens TIDAL's search.
 */
async function findOnTidal(metadata: Metadata, apis: Apis, timeoutMs: number): Promise<string | undefined> {
  if (metadata.type === "track") return findSongOnTidal(metadata, apis, timeoutMs);
  if (metadata.type === "album") return findAlbumOnTidal(metadata, apis);
  return findArtistOnTidal(metadata, apis);
}

/**
 * What [find] finds for the first of [candidates] it finds anything for, the likeliest first. They're all asked
 * at once, so the lookup takes as long as the slowest, not as all of them, but the likeliest found still wins
 * over one that answered sooner. One that fails, as TIDAL failing for one code, is passed over for the next;
 * but then none found is no answer, as the one that failed may have been it. Deezer without the thing asked,
 * as an album taken down, is none for that one; Deezer busy fails the rest, as it would fail them too.
 * One that [rank] puts above 0 is passed over for a later one of the same [shape] next to it that it puts lower; of
 * those it puts alike, the likeliest wins. One at RANK_IF_NONE_FAILED is taken only when none before it failed, nor
 * [failed] before them all, as that may have been the better one.
 */
async function firstFound<T, R>(
  candidates: T[],
  shape: (candidate: T) => string,
  rank: (found: R) => number,
  failed: unknown,
  find: (candidate: T) => Promise<R | undefined>,
): Promise<R | undefined> {
  // Each settles, so one that fails after the answer is known is no unhandled rejection.
  const tries = candidates.map((candidate) => find(candidate).then((found) => ({ found }), (error: unknown) => ({ error })));
  // Each candidate's place: how often the shape changed before it. One found stands by its place, then its rank.
  const places: number[] = [];
  candidates.forEach((candidate, index) => {
    const previous = candidates[index - 1];
    places.push(previous === undefined ? 0 : (places[index - 1] ?? 0) + Number(shape(previous) !== shape(candidate)));
  });
  const standing = (found: { found: R; index: number }) => (places[found.index] ?? 0) * RANKS + rank(found.found);
  let failure: unknown = failed;
  let best: { found: R; index: number } | undefined;
  for (const [index, tried] of tries.entries()) {
    const answer = await tried;
    if ("error" in answer) {
      const { error } = answer;
      if (!(error instanceof Unreachable) || (error instanceof DeezerError && error.busy)) throw error;
      if (!(error instanceof DeezerError && error.noData)) failure ??= error;
    } else if (answer.found !== undefined) {
      const found = { found: answer.found, index };
      if (best === undefined || standing(found) < standing(best)) best = found;
    }
    if (best === undefined) continue;
    // Settled when none still asked can stand lower: there's none, or the next is of another shape.
    const next = places[index + 1];
    if (next === undefined || next * RANKS >= standing(best)) {
      if (failure !== undefined && rank(best.found) >= RANK_IF_NONE_FAILED) throw failure;
      return best.found;
    }
  }
  if (failure !== undefined) throw failure;
  return undefined;
}

/** [items] with TIDAL's most played first: a song is on its own album and on compilations, and its album's is played most. */
function mostPlayed(items: Obj[]): Obj[] {
  return [...items].sort((a, b) => num(b["popularity"]) - num(a["popularity"]));
}

/**
 * What TIDAL has under each of [codes], all asked at once. Until one finds a copy, all are waited for, so only the lookup's own
 * time limit, [timeoutMs], cuts a slow one off, as on a slow network. Once one has found a copy, the rest have half the lookup's
 * time to find a more played one, but never past the lookup's [lastCall] (a Date.now() time), so what was found opens before
 * the lookup gives up. Then they're cut off and count as failed.
 */
async function copiesUnder(
  codes: string[],
  timeoutMs: number,
  lastCall: number,
  find: (code: string) => Promise<Obj[]>,
): Promise<PromiseSettledResult<Obj[]>[]> {
  let cutOff = (): void => {};
  const late = new Promise<"late">((resolve) => {
    cutOff = () => resolve("late");
  });
  let timer: ReturnType<typeof setTimeout> | undefined;
  const asks = codes.map(async (code) => {
    const copies = await Promise.race([find(code), late]);
    if (copies === "late") throw new Unreachable(`TIDAL was late for ${code}`);
    if (copies.length > 0) timer ??= setTimeout(cutOff, Math.min(timeoutMs / 2, lastCall - Date.now()));
    return copies;
  });
  try {
    return await Promise.allSettled(asks);
  } finally {
    clearTimeout(timer);
  }
}

/**
 * The most played of TIDAL's copies of the song as long as the link, under any of the likeliest codes. A song is on its own
 * album and on compilations, each perhaps under a code of its own, and Deezer may list a compilation's first, as it does
 * for some songs asked from Argentina: TIDAL had only that compilation under its code, so the first code alone opened it.
 * The codes are asked at once, see copiesUnder for how long each is waited for. This is the first thing lookFor does for a
 * TIDAL song, so its start is the lookup's, and its last call is a tenth of [timeoutMs] before the lookup's own limit.
 */
async function findSongOnTidal(metadata: Metadata, apis: Apis, timeoutMs: number): Promise<string | undefined> {
  const lastCall = Date.now() + timeoutMs - timeoutMs / LAST_CALL_PARTS;
  const named = (await apis.deezerSearch("track", searchQuery(metadata))).filter((result) =>
    matches(metadata, str(result["title"]), str(obj(result["artist"])?.["name"])),
  );
  const codes = asLongFirst(metadata, named, (result) => num(result["duration"]) * 1000).map((result) => str(result["isrc"]).trim());
  const answers = await copiesUnder([...new Set(codes.filter((code) => code !== ""))].slice(0, TIDAL_CODES), timeoutMs, lastCall, async (isrc) =>
    (await apis.tidalTracksByIsrc(isrc)).filter((item) => {
      const song = tidalTrack(item);
      return song !== null && matches(metadata, song.title, song.artist);
    }),
  );
  const failures = answers.flatMap((answer) => (answer.status === "rejected" ? [answer.reason as unknown] : []));
  // A failure that isn't the network's or a service's is a bug, not an answer to pass over.
  const bug = failures.find((error) => !(error instanceof Unreachable));
  if (bug !== undefined) throw bug;
  const copies = answers.flatMap((answer) => (answer.status === "fulfilled" ? answer.value : []));
  // None found after one failed is no answer, not "not there", as the one that failed may have been it.
  if (copies.length === 0 && failures.length > 0) throw failures[0];
  const found = asLongAs(metadata, mostPlayed(copies), (item) => num(item["duration"]) * 1000);
  return found === undefined ? undefined : `https://tidal.com/browse/track/${num(found["id"])}`;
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
      own = await albumOnTidal(metadata, metadata.upc, apis);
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
 * edition. [failed] is a lookup that failed before, as of the link's own barcode. Unlike the app, the extension doesn't
 * know how many songs the link's album has, so Deezer's order across shapes stays.
 */
async function tidalAlbumByName(metadata: Metadata, apis: Apis, failed: Unreachable | undefined): Promise<Obj | undefined> {
  const named = (await apis.deezerSearch("album", searchQuery(metadata))).filter((result) =>
    matches(metadata, str(result["title"]), str(obj(result["artist"])?.["name"])),
  );
  return firstFound(editionFirst(named, metadata.explicit).slice(0, TIDAL_CODES), albumShape, (album) => editionRank(metadata, album), failed, async (album) => {
    const upc = code((await apis.deezer(`album/${num(album["id"])}`))?.["upc"]);
    return upc === "" ? undefined : albumOnTidal(metadata, upc, apis);
  });
}

/** A barcode Deezer gives, without the spaces around it, as TIDAL finds none with them; only as text, which keeps its leading zeros. */
function code(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

/** TIDAL's album under the barcode [upc] that's the album by its name and artist: of the link's edition first, then the most played. */
async function albumOnTidal(metadata: Metadata, upc: string, apis: Apis): Promise<Obj | undefined> {
  const named = mostPlayed(await apis.tidalAlbumsByUpc(upc)).filter((item) =>
    matches(metadata, str(item["title"]), objects(item["artists"]).map((artist) => str(artist["name"])).join(", ")),
  );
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
 * One of the artist's songs' ISRC, or blank. A Deezer artist's link gives it by the link's own artist, with no search
 * by the name. Else it's the first of Deezer's songs found by the name that's theirs, or else, as a name like "Can"
 * finds others' songs, the most played song of Deezer's artist of that name, see likeliestArtist.
 */
async function artistIsrc(metadata: Metadata, apis: Apis): Promise<string> {
  let artistId = metadata.deezerId;
  if (artistId === undefined) {
    const song = (await apis.deezerSearch("track", searchQuery(metadata))).find(
      (result) => str(result["isrc"]).trim() !== "" && matches(metadata, str(obj(result["artist"])?.["name"]), ""),
    );
    if (song !== undefined) return str(song["isrc"]).trim();
    const artist = likeliestArtist(
      (await apis.deezerSearch("artist", searchQuery(metadata))).filter((result) => matches(metadata, str(result["name"]), "")),
    );
    if (artist === undefined) return "";
    artistId = String(num(artist["id"]));
  }
  const top = objects((await apis.deezer(`artist/${artistId}/top`, { limit: "1" }))?.["data"])[0];
  if (top === undefined) return albumSongIsrc(artistId, apis);
  return str((await apis.deezer(`track/${num(top["id"])}`))?.["isrc"]).trim();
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
 * The one of Deezer's [artists] of a name to take: the only one, or the one with at least FANS_AHEAD times the fans of
 * each other, as Deezer doesn't list the likeliest first, as two Lows. A link to the far less known one is far rarer,
 * though it then opens the famous one. Closer, or with anyone's fans untold, it's none, so TIDAL's search opens.
 */
function likeliestArtist(artists: Obj[]): Obj | undefined {
  if (artists.length < 2) return artists[0];
  const ranked: [Obj, number][] = [];
  for (const artist of artists) {
    const fans = artist["nb_fan"];
    if (typeof fans !== "number") return undefined;
    ranked.push([artist, fans]);
  }
  ranked.sort((a, b) => b[1] - a[1]);
  const [first, second] = ranked;
  return first !== undefined && second !== undefined && first[1] > second[1] && first[1] >= FANS_AHEAD * second[1] ? first[0] : undefined;
}

/** An artist by one of their songs: the first artist of that name credited on TIDAL's copies of it, most played first. */
async function findArtistOnTidal(metadata: Metadata, apis: Apis): Promise<string | undefined> {
  const isrc = await artistIsrc(metadata, apis);
  if (isrc === "") return undefined;
  for (const item of mostPlayed(await apis.tidalTracksByIsrc(isrc))) {
    const artist = objects(item["artists"]).find((credited) => matches(metadata, str(credited["name"]), ""));
    if (artist !== undefined) return `https://tidal.com/browse/artist/${num(artist["id"])}`;
  }
  return undefined;
}

/**
 * Spotify's search needs an account, but ListenBrainz knows which Spotify songs go by a name, and
 * each song's own page says its name, artist and length, so the one that's this song is picked
 * from the first few. Only songs: ListenBrainz knows no albums or artists.
 */
async function findOnSpotify(metadata: Metadata, apis: Apis): Promise<string | undefined> {
  const ids = (await apis.spotifyIds(metadata.title, metadata.artist)).slice(0, SPOTIFY_PAGES);
  const songs = (await Promise.all(ids.map((id) => apis.spotifySong(id)))).filter((song) => song !== null);
  const named = songs.filter((song) => matches(metadata, song.metadata.title, song.metadata.artist));
  return asLongAs(metadata, named, (song) => song.metadata.lengthMs)?.url;
}

/**
 * Anyone can upload to SoundCloud under any name, so a song or album counts only when it's the
 * artist's own, or a verified account's, and an artist only when verified.
 */
async function findOnSoundCloud(metadata: Metadata, apis: Apis): Promise<string | undefined> {
  const owned = (user: Obj | undefined) => user !== undefined && (user["verified"] === true || sameArtist(metadata, str(user["username"])));
  let found: Obj | undefined;
  if (metadata.type === "track") {
    found = (await apis.soundCloudSearch("tracks", searchQuery(metadata))).find((result) => {
      const song = soundCloudTrack(result);
      return song !== null && matches(metadata, song.title, song.artist) && owned(obj(result["user"]));
    });
  } else if (metadata.type === "album") {
    found = (await apis.soundCloudSearch("albums", searchQuery(metadata))).find((result) => {
      const user = obj(result["user"]);
      return matches(metadata, str(result["title"]), str(user?.["username"])) && owned(user);
    });
  } else {
    found = (await apis.soundCloudSearch("users", searchQuery(metadata))).find((result) => result["verified"] === true && matches(metadata, str(result["username"]), ""));
  }
  return found === undefined ? undefined : (linkTo(str(found["permalink_url"]), "soundcloud") ?? undefined);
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
async function findOnYouTubeMusic(metadata: Metadata, apis: Apis, watchUrl: string): Promise<string | undefined> {
  const isSong = metadata.type === "track";
  const params = isSong ? YOUTUBE_MUSIC_SONGS : metadata.type === "album" ? YOUTUBE_MUSIC_ALBUMS : YOUTUBE_MUSIC_ARTISTS;
  // Only songs play on YouTube itself, and it would just be a search for the rest.
  if (!isSong && watchUrl === YOUTUBE_WATCH_URL) return undefined;
  const items = await apis.youtubeMusicSearch(searchQuery(metadata), params);
  const found: { url: string; lengthMs: number | undefined }[] = [];
  for (const item of items) {
    const columns = objects(item["flexColumns"]).map(columnText);
    const name = columns[0] ?? "";
    // The second line is "Artist • Album • 4:46" for songs and "Album • Artist • 2012" for albums.
    const details = (columns[1] ?? "").split(" • ");
    const artist = isSong ? (details[0] ?? "") : (details[1] ?? "");
    // A song's album may say what version it is, "Song" on "… Remix".
    const album = isSong ? (details[1] ?? "") : "";
    if (!matches(metadata, name, artist === "" ? name : artist, album)) continue;
    let url: string | undefined;
    if (isSong) {
      const id = str(obj(item["playlistItemData"])?.["videoId"]);
      url = id === "" ? undefined : watchUrl + id;
    } else {
      const id = str(obj(obj(item["navigationEndpoint"])?.["browseEndpoint"])?.["browseId"]);
      url = id === "" ? undefined : (metadata.type === "album" ? YOUTUBE_MUSIC_ALBUM_URL : YOUTUBE_MUSIC_ARTIST_URL) + id;
    }
    if (url !== undefined) found.push({ url, lengthMs: lengthMsOf(details[details.length - 1] ?? "") });
  }
  // An exact match anywhere in the results beats a close one at the top.
  return asLongAs(metadata, found, (row) => row.lengthMs)?.url;
}
