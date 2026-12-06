// The public endpoints behind each service's own website or app that need no account, as the
// Crosstune app asks them (ServiceApis.kt, ExactMatcher.kt). None is an official API, so any of
// them may stop answering; whatever uses them then falls back to the service's search.

import pkg from "../package.json" with { type: "json" };
import { Unreachable, json, parseJson, type Fetcher } from "./http.ts";
import { list, obj, objects, runsText, str, type Obj, listItems } from "./json.ts";
import type { MusicLink } from "./links.ts";
import { spotify } from "./parsers.ts";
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
/** MusicBrainz asks each caller to say who it is and where to reach whoever makes it. Chrome sends its own instead. */
const MUSICBRAINZ_AGENT = `Crosstune/${pkg.version} (https://github.com/astrovm/crosstune)`;
/** How many of an artist's recordings with an ISRC MusicBrainz is asked for; TIDAL is asked by the first few codes. */
const MUSICBRAINZ_RECORDINGS = 5;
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

/** Whose turn it is to ask MusicBrainz, and when it last was, shared by every lookup the extension makes. */
let musicBrainzTurn: Promise<unknown> = Promise.resolve();
let musicBrainzAskedAt = 0;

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

  private readonly pause: (ms: number) => Promise<void>;

  constructor(fetcher: Fetcher, country: string, pause = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms))) {
    this.fetcher = fetcher;
    this.country = country;
    this.pause = pause;
  }

  /** The storefront for Apple Music's search, or none when the country isn't known. */
  get appleCountry(): string | undefined {
    return this.country.length === 2 ? this.country : undefined;
  }

  /** Busy, or down, it's no answer, and says nothing about whether it has the song. */
  async getJson(url: string, headers?: Record<string, string>): Promise<unknown> {
    const reply = await this.fetcher(url, headers === undefined ? undefined : { headers });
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

  private async tidal(path: string, params: Record<string, string>): Promise<Obj[]> {
    const asked = query({ ...params, countryCode: this.country.length === 2 ? this.country : "US" });
    return objects(obj(await this.getJson(`${TIDAL_API}/${path}?${asked}`, { "x-tidal-token": TIDAL_TOKEN }))?.["items"]);
  }

  /** TIDAL's copies of the recording [isrc], one on each release it's on, the first 100 of them: TIDAL gives 10 unless asked. */
  async tidalTracksByIsrc(isrc: string): Promise<Obj[]> {
    return this.tidal("tracks", { isrc, limit: "100" });
  }

  /** TIDAL's albums with the barcode [upc]. */
  async tidalAlbumsByUpc(upc: string): Promise<Obj[]> {
    return this.tidal("albums", { upc });
  }

  // MusicBrainz, which people keep in order

  /** What MusicBrainz answers at [path], one request at a time and MUSICBRAINZ_GAP_MS apart; undefined for a 404. */
  private musicBrainz(path: string, params: [string, string][]): Promise<Obj | undefined> {
    const url = `${MUSICBRAINZ_API}/${path}?${new URLSearchParams([...params, ["fmt", "json"]]).toString()}`;
    const ask = musicBrainzTurn.then(async () => {
      await this.pause(Math.max(0, musicBrainzAskedAt + MUSICBRAINZ_GAP_MS - Date.now()));
      try {
        return obj(await this.getJson(url, { "User-Agent": MUSICBRAINZ_AGENT }));
      } catch (error) {
        if (error instanceof ServiceRefused && error.code === 404) return undefined;
        throw error;
      } finally {
        musicBrainzAskedAt = Date.now();
      }
    });
    musicBrainzTurn = ask.catch(() => undefined);
    return ask;
  }

  /**
   * ISRCs of the one artist MusicBrainz links to any of [pages], their pages on other services; none when it links
   * them to no one, or to more than one.
   */
  async musicBrainzArtistIsrcs(pages: string[]): Promise<string[]> {
    const asked = await this.musicBrainz("url", [...pages.map((page): [string, string] => ["resource", page]), ["inc", "artist-rels"]]);
    // Asked for one page, MusicBrainz answers that one, or 404; asked for more, a list of those it has.
    const urls = asked === undefined ? [] : "urls" in asked ? objects(asked["urls"]) : [asked];
    const ids = urls.flatMap((url) => objects(url["relations"])).map((relation) => str(obj(relation["artist"])?.["id"]));
    const [artist, ...others] = [...new Set(ids.filter((id) => id !== ""))];
    if (artist === undefined || others.length > 0) return [];
    const found = await this.musicBrainz("recording", [["query", `arid:${artist} AND isrc:*`], ["limit", String(MUSICBRAINZ_RECORDINGS)]]);
    const isrcs = objects(found?.["recordings"]).flatMap((recording) => list(recording["isrcs"]).map((isrc) => str(isrc).trim()));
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
    return list(obj(answer[0])?.["spotify_track_ids"]).map(str).filter((id) => id.trim() !== "");
  }

  /** A Spotify song's name, artist and length, from its embed page, which anyone can read; null when it's gone. */
  async spotifySong(id: string): Promise<{ metadata: Metadata; url: string } | null> {
    const url = `https://open.spotify.com/track/${id}`;
    const reply = await this.fetcher(spotifyEmbedUrl("track", id));
    if (!reply.ok) return null;
    const metadata = spotify(reply.text, "track");
    return metadata === null ? null : { metadata, url };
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
