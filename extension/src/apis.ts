// The public endpoints behind each service's own website or app that need no account, as the
// Crosstune app asks them (ServiceApis.kt, ExactMatcher.kt). None is an official API, so any of
// them may stop answering; whatever uses them then falls back to the service's search.

import pkg from "../package.json" with { type: "json" };
import { Unreachable, json, parseJson, type Fetcher, type Reply } from "./http.ts";
import { list, obj, objects, runsText, str, type Obj, listItems } from "./json.ts";
import type { MusicLink } from "./links.ts";
import { spotifyAlbum, spotifyItem } from "./parsers.ts";
import type { Metadata } from "./services.ts";

export const YOUTUBE_MUSIC_SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false";
export const YOUTUBE_MUSIC_NEXT_URL = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false";
export const YOUTUBE_MUSIC_BROWSE_URL = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false";
const YOUTUBE_PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
const YOUTUBE_MUSIC_CLIENT_VERSION = "1.20240101.01.00";
const YOUTUBE_CLIENT_VERSION = "2.20240101.00.00";

// Search filters as YouTube Music itself encodes them: the song, album and artist tabs.
export const YOUTUBE_MUSIC_SONGS = "EgWKAQIIAWoKEAoQAxAEEAkQBQ==";
export const YOUTUBE_MUSIC_ALBUMS = "EgWKAQIYAWoKEAoQAxAEEAkQBQ==";
export const YOUTUBE_MUSIC_ARTISTS = "EgWKAQIgAWoKEAoQAxAEEAkQBQ==";

/** Songs (ATV), official music videos (OMV) and label uploads; someone's upload and podcasts aren't music. */
const MUSIC_VIDEO_TYPES = new Set(["ATV", "OMV", "OFFICIAL_SOURCE_MUSIC"]);

const DEEZER_API = "https://api.deezer.com";
const TIDAL_API = "https://api.tidal.com/v1";
/** The token TIDAL's own web player asks its API with. */
const TIDAL_TOKEN = "CzET4vdadNUFQ5JU";
const SOUNDCLOUD_URL = "https://soundcloud.com/";
const SOUNDCLOUD_API = "https://api-v2.soundcloud.com";
const LISTENBRAINZ_SPOTIFY_IDS = "https://labs.api.listenbrainz.org/spotify-id-from-metadata/json";
const MUSICBRAINZ_API = "https://musicbrainz.org/ws/2";
/** How long MusicBrainz is left between two requests, as it takes one a second from one address, as in the app. */
export const MUSICBRAINZ_GAP_MS = 1_100;
/**
 * How long MusicBrainz is left alone when it's busy and doesn't say for how long, as in the app: it turns an address
 * away until it slows down. Chrome and Firefox let the extension read how long it asks only if MusicBrainz says it may.
 */
export const MUSICBRAINZ_BUSY_MS = 2_000;
/**
 * How long, at least, before each time a busy MusicBrainz is asked again, as in the app: asked for an artist's page, it
 * was busy for one lookup in three, still three times in a row when asked again after the one second it asks for, and
 * never with these, the slowest in 8.3 s.
 */
export const MUSICBRAINZ_AGAIN_AFTER_MS = [1_100, 2_200, 4_400];
/**
 * The longest a busy MusicBrainz is left alone for a date it names, as in the app: the date is taken against the
 * computer's clock, and one that's behind would turn a date half a minute off into hours with no MusicBrainz.
 */
export const MUSICBRAINZ_MAX_DATE_WAIT_MS = 60_000;
/**
 * The longest a busy MusicBrainz is left alone for a number of seconds it names, as in the app. Seconds don't hang on any
 * clock, so they're taken as said, up to an hour: a day or more is no wait a server means for one client, and an hour
 * is already longer than anyone waits on a link.
 */
export const MUSICBRAINZ_MAX_SECONDS_WAIT_MS = 3_600_000;
/**
 * MusicBrainz asks each caller to say who it is and where to reach whoever makes it, by the User-Agent. Firefox sends
 * this one; Chrome sends its own instead (Chromium 158, 2026-12-06), so each request's address names the extension and
 * its version too, as MUSICBRAINZ_CLIENT, the way MusicBrainz asks a client to name itself in the address.
 */
const MUSICBRAINZ_AGENT = `Crosstune/${pkg.version} (https://github.com/astrovm/crosstune)`;
const MUSICBRAINZ_CLIENT = `crosstune.extension-${pkg.version}`;
/**
 * How many of an artist's recordings with an ISRC MusicBrainz is asked for; TIDAL is asked by the first few codes of those
 * credited to them alone.
 */
const MUSICBRAINZ_RECORDINGS = 10;
/**
 * The kinds of link MusicBrainz keeps an artist's own page on Spotify, Apple Music, iTunes, YouTube and YouTube Music
 * under, as on 2026-12-06, as in the app; other kinds, such as a fan's page, are someone else's.
 */
const MUSICBRAINZ_ARTIST_PAGES = new Set(["free streaming", "streaming", "purchase for download", "youtube", "youtube music"]);
const soundCloudScriptRegex = /<script crossorigin src="(https:\/\/a-v2\.sndcdn\.com\/assets\/[^"]+\.js)"/g;
const soundCloudIdRegex = /client_id:"([A-Za-z0-9]{32})"/;

/** A service turned a request down, e.g. with a key it no longer takes. */
export class ServiceRefused extends Unreachable {
  readonly code: number;
  constructor(code: number, host: string) {
    super(`${host} answered ${code}`);
    this.code = code;
  }
}

/** Deezer's errors for over its quota and for busy: any other question fails too, so they fail the lookup. */
const DEEZER_BUSY = new Set([4, 700]);
/** Deezer's error for no such thing, as an album taken down that its search still lists. */
const DEEZER_NO_DATA = 800;

/** Deezer answered its error [code] instead: busy, as over its quota (4, 700), no such thing (800), as an album taken down, or another. */
export class DeezerError extends Unreachable {
  readonly code: number | undefined;
  constructor(code: number | undefined) {
    super(`Deezer answered ${code}`);
    this.code = code;
  }

  get busy(): boolean {
    return this.code !== undefined && DEEZER_BUSY.has(this.code);
  }

  get noData(): boolean {
    return this.code === DEEZER_NO_DATA;
  }
}

function query(params: Record<string, string>): string {
  return new URLSearchParams(params).toString();
}

/**
 * Whose turn it is to ask MusicBrainz, and when the next request may go, by [now], a monotonic clock, so setting the
 * computer's clock back holds nothing up. One for the whole extension keeps it to MusicBrainz's one request a second;
 * MusicBrainz counts by address, so the app, or another computer, on the same network asks on top of it.
 */
export class MusicBrainzTurn {
  /** The last request asked for, which the next waits behind. */
  queue: Promise<unknown> = Promise.resolve();
  private nextAt = -Infinity;
  readonly now: () => number;

  constructor(now = (): number => performance.now()) {
    this.now = now;
  }

  /** How long until the next request may go. */
  get wait(): number {
    return Math.max(0, this.nextAt - this.now());
  }

  /** Leaves MusicBrainz alone for [ms] from now, or longer when it's already left alone for longer. */
  waitFor(ms: number): void {
    this.nextAt = Math.max(this.nextAt, this.now() + ms);
  }
}

const musicBrainzTurn = new MusicBrainzTurn();

/** A timer for [ms], cut short when [signal] gives up. */
function pauseFor(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise<void>((resolve) => {
    const done = (): void => {
      clearTimeout(timer);
      signal?.removeEventListener("abort", done);
      resolve();
    };
    const timer = setTimeout(done, ms);
    signal?.addEventListener("abort", done, { once: true });
  });
}

/** What [promise] gives, or Unreachable as soon as [signal] gives up waiting for it. */
function untilGivenUp<T>(promise: Promise<T>, signal: AbortSignal): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const stop = (): void => reject(new Unreachable("MusicBrainz took longer than the lookup had"));
    if (signal.aborted) stop();
    else signal.addEventListener("abort", stop, { once: true });
    promise.then(resolve, reject).finally(() => signal.removeEventListener("abort", stop));
  });
}

/**
 * How long, in ms, a Retry-After of [value] asks for: seconds, only digits, up to MUSICBRAINZ_MAX_SECONDS_WAIT_MS, or
 * an HTTP date, see httpDateMs, taken against [now], the time of day, up to MUSICBRAINZ_MAX_DATE_WAIT_MS, where one gone
 * by is no wait. None for anything else, read as not said, as in the app.
 */
function retryAfterMs(value: string | undefined, now: number): number | undefined {
  if (value === undefined) return undefined;
  if (/^\s*\d+\s*$/.test(value)) return Math.min(Number(value) * 1_000, MUSICBRAINZ_MAX_SECONDS_WAIT_MS);
  const at = httpDateMs(value, now);
  return at === undefined ? undefined : Math.min(Math.max(0, at - now), MUSICBRAINZ_MAX_DATE_WAIT_MS);
}

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const MONTH = `(?<month>${MONTHS.join("|")})`;
const TIME = String.raw`(?<hour>[0-9]{2}):(?<minute>[0-9]{2}):(?<second>[0-9]{2})`;
/** HTTP's three forms of a date, as in the app: IMF-fixdate, RFC 850 and asctime, each with its weekday. */
const HTTP_DATES = [
  new RegExp(String.raw`^(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), (?<day>[0-9]{2}) ${MONTH} (?<year>[0-9]{4}) ${TIME} GMT$`),
  new RegExp(String.raw`^(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday), (?<day>[0-9]{2})-${MONTH}-(?<year>[0-9]{2}) ${TIME} GMT$`),
  new RegExp(String.raw`^(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) ${MONTH} (?<day>[ 0-9][0-9]) ${TIME} (?<year>[0-9]{4})$`),
];

/**
 * The time [value] names, in ms since 1970, when it's an HTTP date in one of HTTP_DATES' forms, and none for anything
 * else, as in the app: Date.parse takes most any date, as "Jan 1 2030" or one in another time zone. RFC 850's two-digit
 * year more than 50 years after [now]'s is the century before, as HTTP asks. The weekday isn't checked against the
 * date, as it says nothing the date doesn't.
 */
function httpDateMs(value: string, now: number): number | undefined {
  const fields = HTTP_DATES.map((form) => form.exec(value)).find((match) => match !== null)?.groups;
  if (fields === undefined) return undefined;
  const day = Number(fields["day"]);
  const hour = Number(fields["hour"]);
  const minute = Number(fields["minute"]);
  const second = Number(fields["second"]);
  const written = fields["year"] ?? "";
  const thisYear = new Date(now).getUTCFullYear();
  const inCentury = thisYear - (thisYear % 100) + Number(written);
  const year = written.length > 2 ? Number(written) : inCentury > thisYear + 50 ? inCentury - 100 : inCentury;
  const at = new Date(0);
  at.setUTCFullYear(year, MONTHS.indexOf(fields["month"] ?? ""), day);
  at.setUTCHours(hour, minute, second);
  // A field that isn't one rolls on, and then isn't what was written, or rolls on the one above it: 32 October to
  // November, 24:00 to the next day, 07:60 to 08:00, 07:28:60 to 07:29. So the day and the minute tell of each.
  return at.getUTCDate() === day && at.getUTCMinutes() === minute ? at.getTime() : undefined;
}

/**
 * The addresses MusicBrainz may keep for the artist [link] is, as it links an artist to their pages elsewhere: Apple
 * Music's under the link's storefront, the US's or the UK's, as editors add them from theirs, and in its older form.
 * None for another kind of link.
 */
export function musicBrainzPages(link: MusicLink): string[] {
  if (link.type !== "artist") return [];
  if (link.service === "spotify") return [`https://open.spotify.com/artist/${link.id}`];
  if (link.service === "youtubemusic") return [`https://music.youtube.com/channel/${link.id}`, `https://www.youtube.com/channel/${link.id}`];
  if (link.service !== "applemusic") return [];
  return [...new Set([link.region ?? "us", "us", "gb"])].flatMap((store) => [
    `https://music.apple.com/${store}/artist/${link.id}`,
    `https://itunes.apple.com/${store}/artist/id${link.id}`,
  ]);
}

export class Apis {
  private readonly fetcher: Fetcher;
  private readonly country: string;
  /** SoundCloud's key is read from its website's code once, and again if SoundCloud stops taking it. */
  private clientId: Promise<string> | undefined;

  private readonly pause: (ms: number, signal?: AbortSignal) => Promise<void>;
  private readonly turn: MusicBrainzTurn;
  /** The time of day in ms, which a busy MusicBrainz may name as when to come back. */
  private readonly wallClock: () => number;

  constructor(fetcher: Fetcher, country: string, pause = pauseFor, turn = musicBrainzTurn, wallClock = (): number => Date.now()) {
    this.fetcher = fetcher;
    this.country = country;
    this.pause = pause;
    this.turn = turn;
    this.wallClock = wallClock;
  }

  /** Stop this lookup's requests when it ends. Even a late failure can otherwise start a new search. */
  forLookup(done: AbortSignal): Apis {
    const fetch: Fetcher = async (url, init) => {
      if (done.aborted) throw new Unreachable("The lookup has ended");
      const signal = init?.signal === undefined ? done : AbortSignal.any([done, init.signal]);
      return this.fetcher(url, { ...init, signal });
    };
    return new Apis(fetch, this.country, this.pause, this.turn, this.wallClock);
  }

  /** The storefront for Apple Music's search, or none when the country isn't known. */
  get appleCountry(): string | undefined {
    return this.country.length === 2 ? this.country : undefined;
  }

  /** Busy, or down, it's no answer, and says nothing about whether it has the song. */
  async getJson(url: string, headers?: Record<string, string>, signal?: AbortSignal): Promise<unknown> {
    const reply = await this.fetcher(url, { ...(headers === undefined ? {} : { headers }), ...(signal === undefined ? {} : { signal }) });
    if (!reply.ok) throw new ServiceRefused(reply.status, new URL(reply.url).hostname);
    return parseJson(reply);
  }

  async postJson(url: string, body: unknown): Promise<unknown> {
    const reply = await this.fetcher(url, json(body));
    if (!reply.ok) throw new ServiceRefused(reply.status, new URL(reply.url).hostname);
    return parseJson(reply);
  }

  // YouTube Music

  /** What YouTube Music's [url] answers about [key] [id]. */
  async youtubeMusic(url: string, key: "videoId" | "browseId", id: string): Promise<unknown> {
    return this.postJson(url, { context: { client: { clientName: "WEB_REMIX", clientVersion: YOUTUBE_MUSIC_CLIENT_VERSION, hl: "en" } }, [key]: id });
  }

  /** The rows of YouTube Music's search for [text], filtered by [params]. */
  async youtubeMusicSearch(text: string, params: string): Promise<Obj[]> {
    const answer = await this.postJson(YOUTUBE_MUSIC_SEARCH_URL, {
      context: { client: { clientName: "WEB_REMIX", clientVersion: YOUTUBE_MUSIC_CLIENT_VERSION, hl: "en" } },
      query: text,
      params,
    });
    return listItems(answer);
  }

  /**
   * Whether a YouTube video is music: a song or an official music video, as YouTube Music counts
   * them, or someone's own upload they put under Music, like a concert they filmed; not a tutorial
   * or a vlog. Null when it can't be told, e.g. offline.
   */
  async isMusicVideo(videoId: string): Promise<boolean | null> {
    try {
      const answer = await this.postJson(YOUTUBE_MUSIC_NEXT_URL, {
        context: { client: { clientName: "WEB_REMIX", clientVersion: YOUTUBE_MUSIC_CLIENT_VERSION } },
        videoId,
      });
      const type = /"musicVideoType":"MUSIC_VIDEO_TYPE_([A-Z_]+)"/.exec(JSON.stringify(answer))?.[1];
      if (type === undefined) return null;
      return MUSIC_VIDEO_TYPES.has(type) || (await this.uploadedAsMusic(videoId));
    } catch (error) {
      if (error instanceof Unreachable) return null;
      throw error;
    }
  }

  /** Whether whoever put the video up filed it under Music, as YouTube tells whoever plays it. */
  private async uploadedAsMusic(videoId: string): Promise<boolean> {
    const answer = await this.postJson(YOUTUBE_PLAYER_URL, {
      context: { client: { clientName: "WEB", clientVersion: YOUTUBE_CLIENT_VERSION } },
      videoId,
    });
    return str(obj(obj(obj(answer)?.["microformat"])?.["playerMicroformatRenderer"])?.["category"]) === "Music";
  }

  // Deezer

  /** What Deezer's API answers at [path]. */
  async deezer(path: string, params: Record<string, string> = {}): Promise<Obj | undefined> {
    const asked = Object.keys(params).length === 0 ? path : `${path}?${query(params)}`;
    const answer = obj(await this.getJson(`${DEEZER_API}/${asked}`));
    // Deezer answers trouble with an error, not with no results. A search's error fails the lookup. For one of a few
    // albums or songs, see firstFound in matcher.ts: over its quota or busy (4, 700) fails the lookup, no such thing (800), as an
    // album taken down, is none for that one, and any other, as a bad request (500), passes that one over.
    if (answer !== undefined && "error" in answer) {
      const code = obj(answer["error"])?.["code"];
      throw new DeezerError(typeof code === "number" ? code : undefined);
    }
    return answer;
  }

  /** What Deezer finds for [text] among its tracks, albums or artists. */
  async deezerSearch(kind: "track" | "album" | "artist", text: string): Promise<Obj[]> {
    return objects((await this.deezer(`search/${kind}`, { q: text, limit: "10" }))?.["data"]);
  }

  // TIDAL, whose search answers only a signed-in user, but whose lookups by ISRC and barcode answer anyone

  private async tidal(path: string, params: Record<string, string>, signal?: AbortSignal): Promise<Obj[]> {
    const asked = query({ ...params, countryCode: this.country.length === 2 ? this.country : "US" });
    return objects(obj(await this.getJson(`${TIDAL_API}/${path}?${asked}`, { "x-tidal-token": TIDAL_TOKEN }, signal))?.["items"]);
  }

  /**
   * TIDAL's copies of the recording [isrc], one on each release it's on, the first 100 of them: TIDAL gives 10 unless asked.
   * The request is given up once [signal] says no one waits for it.
   */
  async tidalTracksByIsrc(isrc: string, signal?: AbortSignal): Promise<Obj[]> {
    return this.tidal("tracks", { isrc, limit: "100" }, signal);
  }

  /** TIDAL's albums with the barcode [upc]. */
  async tidalAlbumsByUpc(upc: string): Promise<Obj[]> {
    return this.tidal("albums", { upc });
  }

  // MusicBrainz, which people keep in order

  /**
   * What MusicBrainz answers at [path], one request at a time, MUSICBRAINZ_GAP_MS apart, or longer when it says it's
   * busy; undefined for a 404. Given up on by [signal], it no longer waits, and when its turn comes, it isn't asked.
   */
  private musicBrainz(path: string, params: [string, string][], signal: AbortSignal): Promise<Obj | undefined> {
    const url = `${MUSICBRAINZ_API}/${path}?${new URLSearchParams([...params, ["fmt", "json"], ["client", MUSICBRAINZ_CLIENT]]).toString()}`;
    const ask = this.turn.queue.then(() => this.askMusicBrainz(url, signal));
    this.turn.queue = ask.catch(() => undefined);
    return untilGivenUp(ask, signal);
  }

  /**
   * A busy MusicBrainz is asked again after each of MUSICBRAINZ_AGAIN_AFTER_MS, or longer when it asks for longer, as in
   * the app: it turns an address away for a few seconds at a time. The turn is held all along, so other lookups wait theirs.
   */
  private async askMusicBrainz(url: string, signal: AbortSignal): Promise<Obj | undefined> {
    let reply = await this.askMusicBrainzOnce(url, signal);
    for (const again of MUSICBRAINZ_AGAIN_AFTER_MS) {
      if (reply.status !== 503) break;
      this.turn.waitFor(Math.max(this.musicBrainzBusyMs(reply), again));
      reply = await this.askMusicBrainzOnce(url, signal);
    }
    // The last time, only as long as MusicBrainz asks.
    if (reply.status === 503) this.turn.waitFor(this.musicBrainzBusyMs(reply));
    if (reply.status === 404) return undefined;
    if (!reply.ok) throw new ServiceRefused(reply.status, new URL(reply.url).hostname);
    return obj(parseJson(reply));
  }

  private async askMusicBrainzOnce(url: string, signal: AbortSignal): Promise<Reply> {
    const given = (): Unreachable => new Unreachable("MusicBrainz's turn came after the lookup gave up");
    // Given up on while it waited in line: dropped, with no wait, as a pause given an aborted signal runs its whole time,
    // an hour when MusicBrainz asked for one.
    if (signal.aborted) throw given();
    await this.pause(this.turn.wait, signal);
    // Given up on while it waited for its turn.
    if (signal.aborted) throw given();
    try {
      return await this.fetcher(url, { headers: { "User-Agent": MUSICBRAINZ_AGENT }, signal });
    } finally {
      this.turn.waitFor(MUSICBRAINZ_GAP_MS);
    }
  }

  /** How long a busy MusicBrainz asks to be left alone in [reply], or MUSICBRAINZ_BUSY_MS when it doesn't say. */
  private musicBrainzBusyMs(reply: Reply): number {
    return retryAfterMs(reply.retryAfter, this.wallClock()) ?? MUSICBRAINZ_BUSY_MS;
  }

  /**
   * ISRCs of the recordings MusicBrainz credits to the one artist it keeps any of [pages] as the own page of, when
   * [named] takes their name; none when it keeps them as no one's, or as more than one's, or the artist is named otherwise.
   */
  async musicBrainzArtistIsrcs(pages: string[], named: (name: string) => boolean, signal: AbortSignal): Promise<string[]> {
    const asked = await this.musicBrainz("url", [...pages.map((page): [string, string] => ["resource", page]), ["inc", "artist-rels"]], signal);
    // Asked for one page, MusicBrainz answers that one, or 404; asked for more, a list of those it has.
    const urls = asked === undefined ? [] : "urls" in asked ? objects(asked["urls"]) : [asked];
    // Only a page MusicBrainz keeps as the artist's own, as their Spotify page or YouTube channel, and still theirs.
    const artists = new Map<string, Obj>();
    for (const relation of urls.flatMap((url) => objects(url["relations"]))) {
      const artist = obj(relation["artist"]);
      const id = str(artist?.["id"]).trim();
      if (artist !== undefined && id !== "" && MUSICBRAINZ_ARTIST_PAGES.has(str(relation["type"])) && relation["ended"] !== true) artists.set(id, artist);
    }
    const [only, ...others] = [...artists];
    if (only === undefined || others.length > 0 || !named(str(only[1]["name"]))) return [];
    const [id] = only;
    const found = await this.musicBrainz("recording", [["query", `arid:${id} AND isrc:*`], ["limit", String(MUSICBRAINZ_RECORDINGS)]], signal);
    // Only those credited to the artist alone: a song with another is often under the other's name on TIDAL.
    const alone = objects(found?.["recordings"]).filter((recording) => {
      const credit = objects(recording["artist-credit"]);
      return credit.length === 1 && str(obj(credit[0]?.["artist"])?.["id"]).trim() === id;
    });
    const isrcs = alone.flatMap((recording) => list(recording["isrcs"]).map((isrc) => str(isrc).trim()));
    return [...new Set(isrcs.filter((isrc) => isrc !== ""))];
  }

  // SoundCloud

  private soundCloudId(fresh: boolean): Promise<string> {
    if (!fresh && this.clientId !== undefined) return this.clientId;
    const reading = this.readSoundCloudId();
    this.clientId = reading;
    // A failed reading isn't kept, so the next lookup tries again.
    reading.catch(() => {
      if (this.clientId === reading) this.clientId = undefined;
    });
    return reading;
  }

  /** The key SoundCloud's website asks its API with, in one of the last scripts the page loads. */
  private async readSoundCloudId(): Promise<string> {
    const page = await this.fetcher(SOUNDCLOUD_URL);
    const scripts = [...page.text.matchAll(soundCloudScriptRegex)].map((match) => match[1] ?? "").reverse();
    for (const script of scripts) {
      const found = soundCloudIdRegex.exec((await this.fetcher(script)).text)?.[1];
      if (found !== undefined) return found;
    }
    throw new Unreachable("SoundCloud's key wasn't found");
  }

  private async soundCloud(path: string, params: Record<string, string>): Promise<unknown> {
    const ask = async (fresh: boolean) => this.getJson(`${SOUNDCLOUD_API}/${path}?${query({ ...params, client_id: await this.soundCloudId(fresh) })}`);
    try {
      return await ask(false);
    } catch (refused) {
      // An old key is turned away; the website's code has the new one.
      if (!(refused instanceof ServiceRefused) || (refused.code !== 401 && refused.code !== 403)) throw refused;
      return ask(true);
    }
  }

  /** What SoundCloud finds for [text] among its "tracks", "albums" or "users". */
  async soundCloudSearch(kind: "tracks" | "albums" | "users", text: string): Promise<Obj[]> {
    return objects(obj(await this.soundCloud(`search/${kind}`, { q: text, limit: "10" }))?.["collection"]);
  }

  /** What the SoundCloud link [url] is, a track, a set or an account, as SoundCloud's API answers. */
  async soundCloudItem(url: string): Promise<Obj | undefined> {
    return obj(await this.soundCloud("resolve", { url }));
  }

  // Spotify, whose own search needs an account

  /**
   * The Spotify songs ListenBrainz knows by [title] and [artist], the likeliest first: a song's
   * releases, remasters and compilations, each its own song on Spotify.
   */
  async spotifyIds(title: string, artist: string): Promise<string[]> {
    const answer = await this.postJson(LISTENBRAINZ_SPOTIFY_IDS, [{ artist_name: artist, release_name: "", track_name: title }]);
    if (!Array.isArray(answer)) throw new Unreachable("Not a list");
    const ids = obj(answer[0])?.["spotify_track_ids"];
    if (!Array.isArray(ids)) throw new Unreachable("Missing Spotify track IDs");
    return ids.map(str).filter((id) => id.trim() !== "");
  }

  /** An album can distinguish two cuts of a song. A page that doesn't answer still leaves the track we know. */
  async withSpotifyAlbum(track: Metadata, url: string, signal: AbortSignal): Promise<Metadata> {
    try {
      const page = await this.fetcher(url, { signal });
      const album = page.ok ? spotifyAlbum(page.text) : "";
      if (album !== "") return { ...track, album };
    } catch (error) {
      if (!(error instanceof Unreachable)) throw error;
    }
    return track;
  }

  /** A Spotify song's name, artist and length, from its embed page, which anyone can read; null when it's gone. */
  async spotifySong(id: string): Promise<{ metadata: Metadata; url: string; isMusicVideo: boolean | undefined } | null> {
    const url = `https://open.spotify.com/track/${id}`;
    const reply = await this.fetcher(spotifyEmbedUrl("track", id));
    if (reply.status === 404 || reply.status === 410) return null;
    if (!reply.ok) throw new ServiceRefused(reply.status, new URL(reply.url).hostname);
    const item = spotifyItem(reply.text, "track");
    if (item === null) throw new Unreachable("Unreadable Spotify embed page");
    return { ...item, url };
  }
}

/** Where Spotify tells anyone what [id] is: its own page tells only link previews and bots, see [spotify]. */
export function spotifyEmbedUrl(type: string, id: string): string {
  return `https://open.spotify.com/embed/${type}/${id}`;
}

/** A SoundCloud upload, by the artist it credits, or else by whoever uploaded it. */
export function soundCloudTrack(item: Obj): Metadata | null {
  const title = str(item["title"]);
  if (title.trim() === "") return null;
  const credited = str(obj(item["publisher_metadata"])?.["artist"]);
  return { title, artist: credited.trim() !== "" ? credited : str(obj(item["user"])?.["username"]), type: "track" };
}

/** A TIDAL song, with its version, e.g. "Remix", as TIDAL shows it. */
export function tidalTrack(item: Obj): Metadata | null {
  const title = str(item["title"]);
  if (title.trim() === "") return null;
  const version = str(item["version"]);
  const names = objects(item["artists"]).map((artist) => str(artist["name"])).filter((name) => name.trim() !== "");
  const artist = names.length > 0 ? names.join(", ") : str(obj(item["artist"])?.["name"]);
  return { title: version.trim() !== "" && version !== "null" ? `${title} (${version})` : title, artist, type: "track" };
}

/** The text of one column of a YouTube Music search row. */
export function columnText(column: Obj): string {
  return runsText(obj(column["musicResponsiveListItemFlexColumnRenderer"])?.["text"]);
}
